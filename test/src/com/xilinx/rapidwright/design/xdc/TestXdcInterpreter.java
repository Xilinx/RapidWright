/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Advanced Micro Devices, Inc.
 *
 * This file is part of RapidWright.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.xilinx.rapidwright.design.xdc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ForkJoinPool;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFDirection;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFTools;

/**
 * The object queries of the XDC reader: one test per query form on a hierarchical netlist, and the same results
 * whatever the parallelism of the index of the netlist.
 */
public class TestXdcInterpreter {

    /** Groups and flip-flops per group of the large block: more cells than the parallel scan threshold */
    private static final int GROUPS = 40;
    private static final int FLOPS = 512;

    /**
     * top: leaf flip-flops r0, u0x; u0, u1 (blk: r0, r1, d_reg[0], sub); u2 (blk2: r0, sub); sub (inner: q_reg and a
     * flip-flop whose local name contains '/', flat/x_reg); big (GROUPS groups g&lt;i&gt; of FLOPS flip-flops
     * f&lt;j&gt;_reg). In every cell, all clock pins are on a net clk and all data pins on a net dn.
     */
    static EDIFNetlist hierNetlist() {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell fdre = Design.getUnisimCell(Unisim.FDRE);
        EDIFTools.ensureCellInLibraries(netlist, fdre);
        EDIFCell inner = new EDIFCell(netlist.getWorkLibrary(), "inner");
        flops(inner, fdre, "q_reg", "flat/x_reg");
        EDIFCell blk = new EDIFCell(netlist.getWorkLibrary(), "blk");
        flops(blk, fdre, "r0", "r1", "d_reg[0]");
        blk.createChildCellInst("sub", inner);
        EDIFCell blk2 = new EDIFCell(netlist.getWorkLibrary(), "blk2");
        flops(blk2, fdre, "r0");
        blk2.createChildCellInst("sub", inner);
        EDIFCell group = new EDIFCell(netlist.getWorkLibrary(), "group");
        String[] names = new String[FLOPS];
        for (int j = 0; j < FLOPS; j++) {
            names[j] = "f" + j + "_reg";
        }
        flops(group, fdre, names);
        EDIFCell bank = new EDIFCell(netlist.getWorkLibrary(), "bank");
        for (int i = 0; i < GROUPS; i++) {
            bank.createChildCellInst("g" + i, group);
        }
        EDIFCell top = netlist.getTopCell();
        flops(top, fdre, "r0", "u0x");
        top.createChildCellInst("u0", blk);
        top.createChildCellInst("u1", blk);
        top.createChildCellInst("u2", blk2);
        top.createChildCellInst("big", bank);
        return netlist;
    }

    private static void flops(EDIFCell parent, EDIFCell fdre, String... names) {
        EDIFNet clk = parent.createNet("clk");
        EDIFNet dn = parent.createNet("dn");
        for (String name : names) {
            EDIFCellInst ci = parent.createChildCellInst(name, fdre);
            clk.createPortInst("C", ci);
            dn.createPortInst("D", ci);
        }
    }

    /** The names of the objects each "probe" command of a script gets, and the warnings */
    private static final class Probe implements XdcInterpreter.Handler {
        final List<List<String>> results = new ArrayList<>();
        final Map<String, Integer> warnings = new LinkedHashMap<>();

        Probe(EDIFNetlist netlist, String... lines) {
            new XdcInterpreter(netlist, warnings, this).read(Arrays.asList(lines));
        }

        @Override
        public boolean reads(String command, String property) {
            return command.equals("probe");
        }

        @Override
        public void handle(XdcInterpreter.Command command) {
            List<Object> args = command.evaluate();
            if (!command.getName().equals("probe") || args == null) return;
            List<String> names = new ArrayList<>();
            for (Object o : args.get(0) instanceof List ? (List<?>) args.get(0) : args) {
                names.add(XdcInterpreter.toText(o));
            }
            results.add(names);
        }
    }

    private static List<String> sorted(List<String> l) {
        List<String> s = new ArrayList<>(l);
        Collections.sort(s);
        return s;
    }

    private static void assertNames(List<String> actual, String... expected) {
        List<String> e = new ArrayList<>(Arrays.asList(expected));
        Collections.sort(e);
        Assertions.assertEquals(e, sorted(actual));
    }

    /** One query per line, as "probe [query]", with current_instance lines in between */
    private static final String[] QUERIES = {
            // 0-6: get_cells -hierarchical, by local name (a pattern with '/' matches local names with '/' only)
            "probe [get_cells -hierarchical r0]",
            "probe [get_cells -hierarchical sub/q_reg]",
            "probe [get_cells -hierarchical flat/x_reg]",
            "probe [get_cells -hierarchical flat/x_re?]",
            "probe [get_cells -hierarchical {d_reg[0]}]",
            "probe [get_cells -hierarchical u*]",
            "probe [get_cells -hierarchical *x_reg]",
            // 7-8: get_cells, levels relative to the current instance
            "probe [get_cells u*/r?]",
            "probe [get_cells u0/sub/flat/x_re?]",
            // 9-11: -regexp, -nocase
            "probe [get_cells -regexp {u[01]/r.}]",
            "probe [get_cells -hierarchical -regexp {u[01]/r.}]",
            "probe [get_cells -hierarchical -regexp -nocase {U0/R.}]",
            // 12-14: -filter with a required NAME glob (name index), and without (parallel filter of all cells)
            "probe [get_cells -hierarchical -filter {NAME =~ u*/sub/*}]",
            "probe [get_cells -hierarchical -filter {NAME =~ big/g1*/f1_reg && REF_NAME == FDRE}]",
            "probe [get_cells -hierarchical -filter {REF_NAME == FDRE || NAME =~ u0*}]",
            // 15-19: get_pins
            "probe [get_pins -hierarchical */C]",
            "probe [get_pins -hierarchical -filter {NAME =~ u0/*/D}]",
            "probe [get_pins u0/r0/C]",
            "probe [get_pins -hierarchical -regexp {.*sub/q_reg/D}]",
            "probe [get_pins -hierarchical -regexp -nocase {.*SUB/Q_REG/d}]",
            // 20-21: get_nets
            "probe [get_nets -hierarchical clk]",
            "probe [get_nets -hierarchical -regexp {u0/.*}]",
            // 22-27: below a current instance that is not the top
            "current_instance u0",
            "probe [get_cells -hierarchical r*]",
            "probe [get_cells sub/q_reg]",
            "probe [get_pins -hierarchical */D]",
            "probe [get_nets -hierarchical *]",
            "probe [get_cells -hierarchical -filter {NAME =~ *x_reg}]",
            "probe [get_cells -hierarchical -regexp {sub/.*}]",
            // 28-29 (current_instance is relative to the current instance)
            "current_instance ../big/g3",
            "probe [get_cells -hierarchical f1?_reg]",
            "probe [get_cells -hierarchical *]",
            "current_instance",
            // 30: the first query again, at the top
            "probe [get_cells -hierarchical r0]",
    };

    /** Flip-flops of the netlist */
    private static final int ALL_FLOPS = 2 + 2 * 5 + 3 + GROUPS * FLOPS;

    private static void checkResults(List<List<String>> r) {
        Assertions.assertEquals(31, r.size());
        assertNames(r.get(0), "r0", "u1/r0", "u2/r0", "u0/r0");
        // As in Vivado, a -hierarchical pattern does not match a path across levels
        assertNames(r.get(1));
        // A literal local name with '/'
        assertNames(r.get(2), "u0/sub/flat/x_reg", "u1/sub/flat/x_reg", "u2/sub/flat/x_reg");
        assertNames(r.get(3), "u0/sub/flat/x_reg", "u1/sub/flat/x_reg", "u2/sub/flat/x_reg");
        // Brackets are literal
        assertNames(r.get(4), "u0/d_reg[0]", "u1/d_reg[0]");
        assertNames(r.get(5), "u0", "u1", "u2", "u0x");
        assertNames(r.get(6), "u0/sub/flat/x_reg", "u1/sub/flat/x_reg", "u2/sub/flat/x_reg");
        assertNames(r.get(7), "u0/r0", "u0/r1", "u1/r0", "u1/r1", "u2/r0");
        assertNames(r.get(8), "u0/sub/flat/x_reg");
        // Without -hierarchical, -regexp matches level by level too
        assertNames(r.get(9), "u0/r0", "u0/r1", "u1/r0", "u1/r1");
        assertNames(r.get(10), "u1/r0", "u0/r0", "u1/r1", "u0/r1");
        assertNames(r.get(11), "u0/r0", "u0/r1");
        assertNames(r.get(12), "u1/sub/flat/x_reg", "u2/sub/flat/x_reg", "u0/sub/flat/x_reg", "u1/sub/q_reg",
                "u2/sub/q_reg", "u0/sub/q_reg");
        List<String> g = new ArrayList<>();
        for (int i = 0; i < GROUPS; i++) {
            if (("g" + i).startsWith("g1")) {
                g.add("big/g" + i + "/f1_reg");
            }
        }
        assertNames(r.get(13), g.toArray(new String[0]));
        // All flip-flops, and the hierarchical cells u0 and u0/sub
        Assertions.assertEquals(ALL_FLOPS + 2, r.get(14).size());
        Assertions.assertTrue(r.get(14).contains("u0/sub") && r.get(14).contains("big/g39/f511_reg"));
        Assertions.assertEquals(ALL_FLOPS, r.get(15).size());
        assertNames(r.get(16), "u0/r0/D", "u0/r1/D", "u0/d_reg[0]/D", "u0/sub/flat/x_reg/D", "u0/sub/q_reg/D");
        assertNames(r.get(17), "u0/r0/C");
        assertNames(r.get(18), "u0/sub/q_reg/D", "u1/sub/q_reg/D", "u2/sub/q_reg/D");
        assertNames(r.get(19), "u0/sub/q_reg/D", "u1/sub/q_reg/D", "u2/sub/q_reg/D");
        // clk of the top, u0, u1, u2, their subs and the groups
        Assertions.assertEquals(1 + 3 + 3 + GROUPS, r.get(20).size());
        assertNames(r.get(21), "u0/clk", "u0/dn", "u0/sub/clk", "u0/sub/dn");
        // current_instance u0
        assertNames(r.get(22), "u0/r0", "u0/r1");
        assertNames(r.get(23), "u0/sub/q_reg");
        assertNames(r.get(24), "u0/r0/D", "u0/r1/D", "u0/d_reg[0]/D", "u0/sub/q_reg/D", "u0/sub/flat/x_reg/D");
        assertNames(r.get(25), "u0/clk", "u0/dn", "u0/sub/clk", "u0/sub/dn");
        assertNames(r.get(26), "u0/sub/flat/x_reg");
        assertNames(r.get(27), "u0/sub/q_reg", "u0/sub/flat/x_reg");
        // current_instance big/g3
        Assertions.assertEquals(10, r.get(28).size());
        Assertions.assertTrue(r.get(28).contains("big/g3/f15_reg"));
        Assertions.assertEquals(FLOPS, r.get(29).size());
        // The query cache keys on the current instance: the first query at the top again
        Assertions.assertEquals(r.get(0), r.get(30));
    }

    @Test
    public void testQueryForms() {
        EDIFNetlist netlist = hierNetlist();
        Probe p = new Probe(netlist, QUERIES);
        checkResults(p.results);
        Assertions.assertTrue(p.warnings.isEmpty(), p.warnings.toString());
    }

    /**
     * The index and the scans run in the pool of the caller: the same results, in the same order, at 1 to N threads.
     * The timeout makes a hang in a pool of one thread a failure.
     */
    @Test
    @Timeout(120)
    public void testParallelismIndependent() throws Exception {
        EDIFNetlist netlist = hierNetlist();
        List<List<List<String>>> runs = new ArrayList<>();
        for (int threads : new int[]{1, 2, 8}) {
            ForkJoinPool pool = new ForkJoinPool(threads);
            try {
                runs.add(pool.submit(() -> new Probe(netlist, QUERIES).results).get());
            } finally {
                pool.shutdown();
            }
        }
        checkResults(runs.get(0));
        Assertions.assertEquals(runs.get(0), runs.get(1));
        Assertions.assertEquals(runs.get(0), runs.get(2));
        // And as the caller's thread runs them (common pool)
        Assertions.assertEquals(runs.get(0), new Probe(netlist, QUERIES).results);
    }

    /**
     * A repeated query gives the same objects (or error) and repeats the warnings of the first evaluation; a query
     * with an unknown option is an error, as in Vivado
     */
    @Test
    public void testQueryCacheRepeatsWarnings() {
        EDIFNetlist netlist = hierNetlist();
        Probe p = new Probe(netlist,
                "probe [get_cells -hierarchical -bogus r0]",
                "probe [get_cells -hierarchical -bogus r0]",
                "probe [get_cells -hierarchical -filter {NOSUCH == x} r0]",
                "probe [get_cells -hierarchical -filter {NOSUCH == x} r0]",
                "probe [get_cells r0]",
                "current_instance u2",
                "probe [get_cells r0]");
        Assertions.assertEquals(2, p.warnings.get("get_cells with an unknown or ambiguous option -bogus (not valid)"));
        Assertions.assertEquals(2, p.warnings.get("probe with an object query that is not valid (ignored)"));
        Assertions.assertEquals(2, p.warnings.get("-filter property NOSUCH not in the netlist (no object has it)"));
        Assertions.assertEquals(4, p.results.size());
        assertNames(p.results.get(0));
        Assertions.assertEquals(p.results.get(0), p.results.get(1));
        assertNames(p.results.get(2), "r0");
        assertNames(p.results.get(3), "u2/r0");
    }

    /** Literal names, -nocase without -regexp and patterns that match nothing */
    @Test
    public void testLiteralNames() {
        EDIFNetlist netlist = hierNetlist();
        Probe p = new Probe(netlist,
                "probe [get_cells u0/sub]",
                "probe [get_cells u0/nosuch]",
                "probe [get_cells -hierarchical nosuch*]",
                "probe [get_cells u0/sub/flat/x_reg]",
                "probe [get_pins -hierarchical {d_reg[0]/C}]",
                "probe [get_nets u0/sub/clk]");
        assertNames(p.results.get(0), "u0/sub");
        assertNames(p.results.get(1));
        assertNames(p.results.get(2));
        assertNames(p.results.get(3), "u0/sub/flat/x_reg");
        assertNames(p.results.get(4), "u0/d_reg[0]/C", "u1/d_reg[0]/C");
        assertNames(p.results.get(5), "u0/sub/clk");
    }

    /**
     * A bus name stands for the bits of the bus, as in Vivado: get_pins of a leaf cell's bus (CARRY8 S[7:0], O[7:0],
     * bits 7..4 connected) or of a hierarchical cell's bus port gives its bit pins, connected or not
     */
    @Test
    public void testBusNamePins() {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell carry8 = Design.getUnisimCell(Unisim.CARRY8);
        EDIFTools.ensureCellInLibraries(netlist, carry8);
        EDIFCell ip = new EDIFCell(netlist.getWorkLibrary(), "ip");
        ip.createPort("st[3:0]", EDIFDirection.INPUT, 4);
        ip.createPort("en", EDIFDirection.INPUT, 1);
        EDIFCell top = netlist.getTopCell();
        EDIFCellInst c0 = top.createChildCellInst("c0", carry8);
        EDIFCellInst u = top.createChildCellInst("u_ip", ip);
        for (int i = 0; i < 4; i++) {
            EDIFNet n = top.createNet("s" + i);
            n.createPortInst("S", i, c0);
            n.createPortInst("st", i, u);
            top.createNet("o" + i).createPortInst("O", i, c0);
        }
        top.createNet("ci").createPortInst("CI", c0);
        top.createNet("en").createPortInst("en", u);
        Probe p = new Probe(netlist,
                "probe [get_pins c0/S]",
                "probe [get_pins u_ip/st]",
                "probe [get_pins {c0/S[5]}]",
                "probe [get_pins c0/CI]",
                "probe [get_pins c?/O]",
                "probe [get_pins -hierarchical */st]",
                "probe [get_pins c0/D]",
                "probe [get_pins u_ip/en]");
        String[] bits = new String[8];
        for (int i = 0; i < 8; i++) bits[i] = "c0/S[" + i + "]";
        assertNames(p.results.get(0), bits);
        assertNames(p.results.get(1), "u_ip/st[0]", "u_ip/st[1]", "u_ip/st[2]", "u_ip/st[3]");
        assertNames(p.results.get(2), "c0/S[5]");
        assertNames(p.results.get(3), "c0/CI");
        for (int i = 0; i < 8; i++) bits[i] = "c0/O[" + i + "]";
        assertNames(p.results.get(4), bits);
        assertNames(p.results.get(5), "u_ip/st[0]", "u_ip/st[1]", "u_ip/st[2]", "u_ip/st[3]");
        assertNames(p.results.get(6));
        assertNames(p.results.get(7), "u_ip/en");
    }

    /**
     * As in Vivado, a -hierarchical pattern is compared to the local names of the cells, pins' cells and nets at every
     * level: a pattern with '/' only matches local names that contain '/' (flattened hierarchy), not a path
     */
    @Test
    public void testHierarchicalPatternsMatchLocalNames() {
        Probe p = new Probe(hierNetlist(),
                "probe [get_cells -hierarchical u0/*]",
                "probe [get_cells -hierarchical */q_reg]",
                "probe [get_cells -hierarchical *x_reg]",
                "probe [get_pins -hierarchical u0/r0/C]",
                "probe [get_pins -hierarchical flat/x_reg/D]",
                "probe [get_nets -hierarchical u0/clk]",
                "probe [get_nets -hierarchical {sub/*}]",
                "current_instance u0",
                "probe [get_nets -hierarchical clk]");
        assertNames(p.results.get(0));
        assertNames(p.results.get(1));
        assertNames(p.results.get(2), "u0/sub/flat/x_reg", "u1/sub/flat/x_reg", "u2/sub/flat/x_reg");
        assertNames(p.results.get(3));
        assertNames(p.results.get(4), "u0/sub/flat/x_reg/D", "u1/sub/flat/x_reg/D", "u2/sub/flat/x_reg/D");
        assertNames(p.results.get(5));
        assertNames(p.results.get(6));
        assertNames(p.results.get(7), "u0/clk", "u0/sub/clk");
        Assertions.assertTrue(p.warnings.isEmpty(), p.warnings.toString());
    }

    /**
     * A query without a pattern argument matches all objects (get_nets and get_pins too); a pattern argument that
     * holds no pattern (an empty string or object list) matches none, as in Vivado
     */
    @Test
    public void testDefaultAndEmptyPatterns() {
        Probe p = new Probe(hierNetlist(),
                "probe [get_nets]",
                "probe [get_pins]",
                "probe [get_pins *]",
                "probe [get_cells -hierarchical {}]",
                "probe [get_cells [get_cells nosuch]]",
                "probe [get_ports {}]",
                "probe [get_nets -hierarchical -filter {NAME =~ u0/*clk}]",
                "current_instance u0",
                "probe [get_pins]");
        assertNames(p.results.get(0), "clk", "dn");
        List<String> topPins = new ArrayList<>();
        for (String c : new String[]{"r0", "u0x"}) {
            for (String pin : new String[]{"C", "CE", "D", "Q", "R"}) topPins.add(c + "/" + pin);
        }
        assertNames(p.results.get(1), topPins.toArray(new String[0]));
        Assertions.assertEquals(p.results.get(1), p.results.get(2));
        for (int i = 3; i <= 5; i++) {
            assertNames(p.results.get(i));
        }
        assertNames(p.results.get(6), "u0/clk", "u0/sub/clk");
        // (the hierarchical cell u0/sub has no pins)
        Assertions.assertEquals(15, p.results.get(7).size());
        Assertions.assertTrue(p.results.get(7).contains("u0/d_reg[0]/CE"));
    }

    /**
     * current_instance is relative to the current instance (UG835), ".." going up; an instance that does not exist
     * leaves it unchanged, as in Vivado
     */
    @Test
    public void testCurrentInstanceRelative() {
        Probe p = new Probe(hierNetlist(),
                "current_instance u0",
                "current_instance sub",
                "probe [get_cells q_reg]",
                "current_instance ..",
                "probe [get_cells r?]",
                "current_instance ../u2/sub",
                "probe [get_cells q_reg]",
                "current_instance nosuch",
                "probe [get_cells q_reg]",
                "current_instance",
                "current_instance /u1",
                "probe [get_cells r0]");
        assertNames(p.results.get(0), "u0/sub/q_reg");
        assertNames(p.results.get(1), "u0/r0", "u0/r1");
        assertNames(p.results.get(2), "u2/sub/q_reg");
        assertNames(p.results.get(3), "u2/sub/q_reg");
        assertNames(p.results.get(4), "r0");
        Assertions.assertEquals(2, p.warnings.get("current_instance of a cell that is not found (unchanged)"));
    }

    /** A filter that names the instance the cells are in finds what searching all of the netlist does */
    @Test
    public void testCellsOfParent() {
        List<String> lines = new ArrayList<>();
        for (String instance : new String[]{"", "u0", "u0/sub"}) {
            if (!instance.isEmpty()) lines.add("current_instance -quiet; current_instance " + instance);
            for (String pattern : new String[]{"", "*", "r?", "*x_reg", "flat/x_reg", "nosuch", "-regexp {.*/r[01]}",
                    "-regexp {.*q_reg}", "-regexp {(sub/)?flat/.*}", "-regexp -nocase {.*/F1._REG}"}) {
                for (String parent : new String[]{"u0", "u1/sub", "u0/sub", "big/g3", "u0/sub/", "u?", "r0", "nosuch",
                        "\"\""}) {
                    String get = "probe [get_cells -quiet -hierarchical " + pattern + " -filter {";
                    lines.add(get + "PARENT == " + parent + "}]");
                    lines.add(get + "REF_NAME == FDRE && PARENT == " + parent + "}]");
                    // (either of two is not known to name one instance)
                    lines.add(get + "PARENT == " + parent + " || PARENT == " + parent + "}]");
                }
            }
        }
        Probe p = new Probe(hierNetlist(), lines.toArray(new String[0]));
        int found = 0;
        for (int i = 0; i < p.results.size(); i += 3) {
            List<String> all = p.results.get(i + 2);
            Assertions.assertEquals(all, p.results.get(i));
            List<String> flops = new ArrayList<>(all);
            flops.removeAll(Arrays.asList("u0", "u1", "u2", "big", "u0/sub", "u1/sub", "u2/sub"));
            Assertions.assertEquals(flops, p.results.get(i + 1));
            if (!all.isEmpty()) found++;
        }
        Assertions.assertEquals(3 * 3 * 10 * 9, p.results.size());
        Assertions.assertTrue(found > 30, found + " queries with results");
        assertNames(p.results.get(0), "u0/r0", "u0/r1", "u0/d_reg[0]", "u0/sub");

        // An instance of a flattened hierarchy beside the current instance, not in it
        EDIFNetlist netlist = hierNetlist();
        netlist.getTopCell().createChildCellInst("u0/v", netlist.getTopCell().getCellInst("u2").getCellType());
        p = new Probe(netlist,
                "probe [get_cells -hierarchical r0 -filter {PARENT == u0/v}]",
                "current_instance u0",
                "probe [get_cells -hierarchical r0 -filter {PARENT == u0/v}]",
                "probe [get_cells -hierarchical -regexp {.*r0} -filter {PARENT == u0/v}]");
        assertNames(p.results.get(0), "u0/v/r0");
        assertNames(p.results.get(1));
        assertNames(p.results.get(2));
    }

    /**
     * -filter: a trailing token or an unbalanced parenthesis is a syntax error; == is case-sensitive; a property that
     * no cell of the netlist has (e.g. one that Vivado computes) matches nothing, also when negated; all as in Vivado
     */
    @Test
    public void testFilterErrors() {
        Probe p = new Probe(hierNetlist(),
                "probe [get_cells -hierarchical -filter {REF_NAME == FDRE garbage}]",
                "probe [get_cells -hierarchical -filter {(REF_NAME == FDRE}]",
                "probe [get_cells -hierarchical -filter {REF_NAME == FDRE)}]",
                "probe [get_cells -hierarchical -filter {REF_NAME == fdre}]",
                "probe [get_cells -hierarchical -filter {PRIMITIVE_LEVEL != INTERNAL}]",
                "probe [get_cells -hierarchical -filter {IS_SEQUENTIAL && CLASS != cell}]",
                "probe [get_cells -hierarchical -filter {NAME =~ u0/* && !NOSUCH_PROP}]",
                "probe [get_cells -hierarchical -filter {NAME =~ u0/* && !(REF_NAME == x)}]",
                "probe [get_cells u0/* -filter {ref_name == blk2 || REF_NAME == inner}]");
        // A syntax error (also a '!' that is not before a property) is an error of the query: the command using it is
        // not applied
        Assertions.assertEquals(5, p.results.size());
        for (int i = 0; i < 4; i++) {
            assertNames(p.results.get(i));
        }
        assertNames(p.results.get(4), "u0/sub");
        Assertions.assertEquals(4, p.warnings.get("get_cells -filter with a syntax error (not valid)"));
        Assertions.assertEquals(4, p.warnings.get("probe with an object query that is not valid (ignored)"));
        Assertions.assertEquals(1, p.warnings.get("-filter property PRIMITIVE_LEVEL not in the netlist (no object has it)"));
        Assertions.assertEquals(1, p.warnings.get("-filter property CLASS not in the netlist (no object has it)"));
        Assertions.assertEquals(1, p.warnings.get("-filter property NOSUCH_PROP not in the netlist (no object has it)"));
    }

    /**
     * The pins of a net: those on the net itself (of the cells at its level, leaf or hierarchical), or with -leaf
     * the leaf pins of the whole net across the hierarchy, as in Vivado
     */
    @Test
    public void testPinsOfNets() {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell fdre = Design.getUnisimCell(Unisim.FDRE);
        EDIFTools.ensureCellInLibraries(netlist, fdre);
        EDIFCell blk = new EDIFCell(netlist.getWorkLibrary(), "blk");
        blk.createPort("ck", EDIFDirection.INPUT, 1);
        EDIFNet inner = blk.createNet("ck");
        inner.createPortInst(blk.getPort("ck"));
        inner.createPortInst("C", blk.createChildCellInst("q_reg", fdre));
        EDIFCell top = netlist.getTopCell();
        EDIFNet clk = top.createNet("clk");
        clk.createPortInst("C", top.createChildCellInst("r0", fdre));
        clk.createPortInst("ck", top.createChildCellInst("u0", blk));
        Probe p = new Probe(netlist,
                "probe [get_pins -of_objects [get_nets clk]]",
                "probe [get_pins -leaf -of_objects [get_nets clk]]");
        assertNames(p.results.get(0), "r0/C", "u0/ck");
        assertNames(p.results.get(1), "r0/C", "u0/q_reg/C");
    }

    /**
     * Vivado's names of processing system clock pins (PMCRCLKCLKINT[i] for the netlist's PMCRCLKCLK[i]) apply to
     * literal pin names of processing system primitives only, never to patterns or negated filters
     */
    @Test
    public void testPinAlias() {
        EDIFNetlist netlist = hierNetlist();
        EDIFCell ps = new EDIFCell(netlist.getHDIPrimitivesLibrary(), "PS9");
        ps.createPort("PMCRCLKCLK[1:0]", EDIFDirection.OUTPUT, 2);
        EDIFCellInst psInst = netlist.getTopCell().createChildCellInst("ps", ps);
        for (int i = 0; i < 2; i++) {
            netlist.getTopCell().createNet("pmc" + i).createPortInst("PMCRCLKCLK", i, psInst);
        }
        Probe p = new Probe(netlist,
                "probe [get_pins {ps/PMCRCLKCLKINT[0]}]",
                "probe [get_pins {ps/PMCRCLKCLKINT[*]}]",
                "probe [get_pins -of_objects [get_cells ps] -filter {REF_PIN_NAME == PMCRCLKCLKINT[1]}]",
                "probe [get_pins u0/r0/CINT]",
                "probe [get_pins u0/r0/*INT]",
                "probe [get_pins -hierarchical *INT]",
                "probe [get_pins {ps/*INT[0]}]",
                "probe [get_pins -of_objects [get_cells u0/r0] -filter {REF_PIN_NAME =~ *INT}]",
                "probe [get_pins -of_objects [get_cells u0/r0] -filter {REF_PIN_NAME != CINT}]",
                "probe [get_pins -hierarchical {ps/PMCRCLKCLKINT[0]}]");
        assertNames(p.results.get(0), "ps/PMCRCLKCLK[0]");
        assertNames(p.results.get(1), "ps/PMCRCLKCLK[0]", "ps/PMCRCLKCLK[1]");
        assertNames(p.results.get(2), "ps/PMCRCLKCLK[1]");
        for (int i = 3; i <= 7; i++) {
            assertNames(p.results.get(i));
        }
        assertNames(p.results.get(8), "u0/r0/C", "u0/r0/CE", "u0/r0/D", "u0/r0/Q", "u0/r0/R");
        assertNames(p.results.get(9), "ps/PMCRCLKCLK[0]");
    }

    @Test
    public void testTclWordsAndVariables() {
        Probe p = new Probe(hierNetlist(), "set l {u0 u1}\nprobe {*}$l", "probe {*}{a {b c}}", "probe {*}",
                "proc p {} {global x; set x 5; q}", "proc q {} {global x; incr x}", "set x 1", "p", "probe $x",
                "foreach {} {x} {}", "probe [get_cells -regexp {u0\nu1}]", "probe [get_cells -regexp u0 u1]", "probe end",
                "{*}{probe f}", "set ::z 7", "proc r {} {global a; set a(1) $::z; set ::a(2) 8}", "r", "probe \"$a(1) $a(2)\"");
        Assertions.assertEquals(Arrays.asList(Arrays.asList("u0", "u1"), Arrays.asList("a", "b c"), Arrays.asList("*"),
                Arrays.asList("6"), Arrays.asList("u0", "u1"), Arrays.asList("end"), Arrays.asList("f"),
                Arrays.asList("7 8")), p.results);
        Assertions.assertEquals(3, p.warnings.size(), p.warnings.toString());
    }

    /** The values of Tcl commands as tclsh 8.6 gives them, null for those that are not valid */
    @Test
    public void testTclValues() {
        String[][] values = {
            // An integer with a leading 0 is octal, if it can be, and ** is evaluated from right to left
            {"expr {010 / 2}", "4"}, {"expr {08}", null}, {"expr {08.5 + 1}", "9.5"}, {"expr {\"08\" == 8}", "0"},
            {"expr {0x1F + 0b11 + 0o17}", "49"}, {"expr {-010}", "-8"}, {"incr n 010", "8"}, {"expr {007}", "7"},
            {"expr {2 ** 3 ** 2}", "512"}, {"expr {2 * 3 ** 2}", "18"}, {"expr {-2 ** 2}", "4"}, {"expr {2 ** -1}", "0"},
            {"expr {(-1) ** -3}", "-1"}, {"expr {3 ** 39}", "4052555153018976267"}, {"expr {(-8) ** 0.5}", null},
            {"expr {0 ** -1}", null}, {"expr {10 - 3 - 2}", "5"}, {"expr {round(-2.5)}", "-3"}, {"expr {+ \"a\"}", null},
            {"expr {0x1e+2}", "32"}, {"expr {1e+2}", "100.0"}, {"expr {round(9007199254740993)}", "9007199254740993"},
            {"expr {\"2026.10\" eq 2026.10}", "1"}, {"expr {\"010\"}", "8"}, {"expr {1 / 3.0 > 0.33}", "1"},
            // The index of an element of an array
            {"set p(clk) 10; set k clk; set r $p($k)", "10"}, {"set p(clk) 10; set r x$p([string tolower CLK])y", "x10y"},
            {"set p(a,b) 3; set i a; set j b; set r $p($i,$j)", "3"}, {"set {p(a b)} 3; set r $p(a b)", "3"},
            {"set p(1) 2; set p(2) z; set i 1; set r $p($p($i))", "z"}, {"set p(a) 5; set k a; expr {$p($k) * 2}", "10"},
            {"set p(a\\ b) 5; set r $p(a\\ b)", "5"}, {"set p(a) 5; set k b; set r $p($k)", null}, {"set a 1; set r $a(", null},
            {"set p(x) 1; info exists p", "1"}, {"info exists p", "0"},
            {"lsort -dictionary {r2 r10}", "r2 r10"}, {"lsort {r2 r10}", "r10 r2"}, {"lsort -dictionary {B a C b}", "a B b C"},
            {"lsort -dictionary {x1 x01 x001 x0 x00}", "x0 x00 x1 x01 x001"}, {"lsort -dict -decreasing {r2 r10 R2}", "r10 r2 R2"},
            {"lsort -dictionary {u/r10/x u/r2/y u/r2/x a_b a-b aB a1}", "a-b a1 a_b aB u/r2/x u/r2/y u/r10/x"},
            {"lsort -integer {010 9 2}", "2 010 9"}, {"lsort -integer {1.5 2}", null}, {"lsort -real {1.5 1.25 10}", "1.25 1.5 10"},
            {"lsort -integer -unique {1 01 2}", "01 2"}, {"lsort -decreasing -increasing {b a}", "a b"},
            {"lsort -integer {-2 1}", "-2 1"}, {"lsort {-ascii}", "-ascii"}, {"lsort -integer {bad}", null},
            {"lsort -integer -unique {9007199254740993 9007199254740992}", "9007199254740992 9007199254740993"},
            {"lsort -real -unique {0.0 -0.0}", "-0.0"}, {"join {a b} : extra", null},
            {"join {{} clk} /", "/clk"}, {"join {{} {} {}} ,", ",,"}, {"join {a b}", "a b"}, {"join {} /", ""}, {"split {} .", ""},
            {"join [split /a/b /] :", ":a:b"},
            {"string compare -nocase CLK clk", "0"}, {"string compare CLK clk", "-1"}, {"string compare -length 2 abc abd", "0"},
            {"string equal -nocase -length 2 ABc abd", "1"}, {"string equal -length 3 abc abd", "0"}, {"string match a", null},
            {"string equal -length 1.5 abc axc", null},
            {"string match {[a-z]*} clk", "1"}, {"string match {[a-z]*} CLK", "0"}, {"string match -nocase {[a-z]*} CLK", "1"},
            {"string match {clk[0-9]} clk5", "1"}, {"string match {clk[0-9]} clk55", "0"}, {"string match {q\\[0\\]} {q[0]}", "1"},
            {"string match {q[0]} {q[0]}", "0"}, {"string match {*[0-9]_?} a1b2_c", "1"}, {"string match {a*c*e} abcdf", "0"},
            {"string match {[c-a]} b", "1"}, {"string match {[^a]} b", "0"}, {"string match {[a} a", "1"}, {"string match a\\\\ a", "0"},
            {"proc f {} {string toupper x}; f", "X"}, {"proc f {} {if 1 {set r in} else {set r out}}; f", "in"},
            {"proc f {} {foreach i {1 2} {set r $i}}; f", ""}, {"proc f {a} {return $a}; f 1 2", null},
            {"proc f {{args x}} {set args}; f a b", "a b"}, {"proc f {} {report_x -return_string}; string length [f]", null},
            {"proc f {n} {if {$n <= 1} {return 1}; expr {$n * [f [expr {$n - 1}]]}}; f 5", "120"},
            // (not supported: neither is what a procedure that ends with it gives)
            {"lreverse {a b}", null}, {"proc f {} {lreverse {a b}}; f", null}, {"string first a banana 2", null}};
        for (String[] v : values) {
            Probe p = new Probe(null, "probe [" + v[0] + "]");
            Assertions.assertEquals(v[1], p.results.isEmpty() ? null : String.join(" ", p.results.get(0)), v[0]);
            Assertions.assertEquals(v[1] == null, p.warnings.keySet().stream().anyMatch(w -> w.startsWith("probe with")), v[0]);
        }
    }

    /** A procedure gives the objects of the query that is its last command, and the commands in it are applied. */
    @Test
    public void testObjectsOfProcedures() {
        Probe p = new Probe(hierNetlist(), "proc regs {} {get_cells u0/r0}", "probe [regs]",
                "proc of {inst} {if {$inst eq \"u1\"} {get_cells $inst/r*} else {filter [get_cells $inst/r*] {NAME =~ *1}}}",
                "probe [of u1]", "probe [of u0]", "proc pins {} {probe in; get_pins -of_objects [regs]}",
                "probe [get_pins [pins] -filter {REF_PIN_NAME == C}]", "proc c {} {create_clock -name c -period 5 [get_ports p]}",
                "probe [c]", "pins", "proc none {} {set_x 1}", "probe [llength [none]]");
        Assertions.assertEquals(Arrays.asList(Arrays.asList("u0/r0"), Arrays.asList("u1/r0", "u1/r1"), Arrays.asList("u0/r1"),
                Arrays.asList("in"), Arrays.asList("u0/r0/C"), Arrays.asList("c"), Arrays.asList("in"), Arrays.asList("0")),
                p.results);
    }

    /**
     * Of several objects with the same full name, a query gives the one in the instance with the shortest name, as
     * Vivado does (the expected answers are its), also after others were looked for.
     */
    @Test
    public void testNamesOfSeveralObjects() {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell fdre = Design.getUnisimCell(Unisim.FDRE);
        EDIFCell fdce = Design.getUnisimCell(Unisim.FDCE);
        EDIFTools.ensureCellInLibraries(netlist, fdre);
        EDIFTools.ensureCellInLibraries(netlist, fdce);
        // u (with r_reg, c_reg, and v with x_reg, p_reg) and what a flattened hierarchy has beside it: u/r_reg and u/v
        // (with x_reg, y_reg). FDCEs are in u, FDREs beside it, and nets are named as the cells but with _n for _reg.
        EDIFCell inV = new EDIFCell(netlist.getWorkLibrary(), "inV");
        EDIFCell besideV = new EDIFCell(netlist.getWorkLibrary(), "besideV");
        EDIFCell inU = new EDIFCell(netlist.getWorkLibrary(), "inU");
        flopsWithNets(inV, fdce, "x", "p");
        flopsWithNets(besideV, fdre, "x", "y");
        flopsWithNets(inU, fdce, "r", "c", "v/x");
        inU.createChildCellInst("v", inV);
        flopsWithNets(netlist.getTopCell(), fdre, "u/r", "u/v/x", "u/v/z");
        netlist.getTopCell().createChildCellInst("u", inU);
        netlist.getTopCell().createChildCellInst("u/v", besideV);
        String[][] expected = {{"u/r_reg", "FDCE"}, {"u/c_reg", "FDCE"}, {"u/v/x_reg", "FDCE"}, {"u/v/p_reg", "FDCE"},
            {"u/v/y_reg", "FDRE"}, {"u/v/z_reg", "FDRE"}, {"u/v", "inV"}};
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < expected.length; i++) {
            // (each one first, and after each of the others)
            for (int j = 0; j < expected.length; j++) {
                for (int k : new int[]{i, j}) {
                    String name = expected[k][0];
                    lines.add("probe [get_cells " + name + " -filter {REF_NAME == " + expected[k][1] + "}]");
                    if (!name.endsWith("_reg")) continue;
                    String net = name.replace("_reg", "_n");
                    lines.add("probe [get_cells -of_objects [get_nets " + net + "] -filter {REF_NAME == " + expected[k][1] + "}]");
                    lines.add("probe [get_cells -of_objects [get_pins " + name + "/C] -filter {REF_NAME == " + expected[k][1] + "}]");
                }
            }
            Probe p = new Probe(netlist, lines.toArray(new String[0]));
            Assertions.assertEquals(lines.size(), p.results.size());
            for (int k = 0; k < lines.size(); k++) {
                String name = lines.get(k).replaceAll(".*(u/[\\w/]*).*", "$1").replace("_n", "_reg").replaceAll("/C$", "");
                Assertions.assertEquals(Arrays.asList(name), p.results.get(k), lines.get(k));
            }
            lines.clear();
        }
        Probe p = new Probe(netlist, "probe [get_cells u/v/y_reg]", "current_instance u/v", "probe [get_cells p_reg]",
                "probe [get_cells y_reg]", "current_instance", "current_instance u", "probe [get_cells v/y_reg]",
                "probe [get_cells v/x_reg -filter {PARENT == u/v}]", "current_instance",
                "current_instance [get_cells u/v -filter {REF_NAME == inV}]", "probe [get_cells p_reg]", "current_instance",
                // (the pin and the PARENT of a name may be of the other object)
                "probe [get_cells -of_objects [get_pins u/r_reg/R] -filter {REF_NAME == FDRE}]",
                "probe [get_cells -hierarchical *_reg -filter {PARENT == u/v && REF_NAME == FDRE}]",
                "probe [get_cells -hierarchical *_reg -filter {PARENT == u/v && REF_NAME == FDCE}]");
        Assertions.assertEquals(Arrays.asList(Arrays.asList("u/v/y_reg"), Arrays.asList("u/v/p_reg"), Arrays.asList(),
                Arrays.asList(), Arrays.asList("u/v/x_reg"), Arrays.asList("u/v/p_reg"), Arrays.asList("u/r_reg"),
                Arrays.asList("u/v/y_reg", "u/v/x_reg"), Arrays.asList("u/v/p_reg", "u/v/x_reg")), p.results);
    }

    private static void flopsWithNets(EDIFCell parent, EDIFCell type, String... names) {
        for (String name : names) {
            parent.createNet(name + "_n").createPortInst("Q", parent.createChildCellInst(name + "_reg", type));
        }
    }

    /** What a list has of a query: its objects after concat and lappend to it, else one element */
    @Test
    public void testListElements() {
        Probe p = new Probe(hierNetlist(), "set l [get_cells u0/r*]", "lappend l [get_cells u1/r*]", "probe [llength $l]",
                "probe [lindex $l 1]", "probe [llength [lindex $l 2]]", "probe [llength [concat $l [get_cells u?]]]",
                "probe [llength [list $l [get_cells u?]]]", "probe $l", "probe [expr {1 << 3}]", "probe [expr {1 << -1}]",
                "probe [expr {3 << 62}]", "probe [get_cells -regexp {(u)0\\10}]");
        Assertions.assertEquals(Arrays.asList(Arrays.asList("3"), Arrays.asList("u0/r1"), Arrays.asList("2"), Arrays.asList("6"),
                Arrays.asList("2"), Arrays.asList("u0/r0", "u0/r1", "u1/r0", "u1/r1"), Arrays.asList("8")), p.results);
        Assertions.assertEquals(6, p.warnings.values().stream().mapToInt(i -> i).sum(), p.warnings.toString());
    }

    /** [list ...] of object queries is one list of the objects; an unquoted [*] in a name is a bus index */
    @Test
    public void testListAndUnquotedBusIndex() {
        Probe p = new Probe(hierNetlist(),
                "probe [list [get_cells u0/r0] [get_cells u1/r0]]",
                "probe [get_pins -of_objects [list [get_cells u0/r0] [get_cells u1/r1]] -filter {REF_PIN_NAME == C}]",
                "probe [get_cells u0/d_reg[*]]",
                "probe [get_cells u1/d_reg[0]]");
        assertNames(p.results.get(0), "u0/r0", "u1/r0");
        assertNames(p.results.get(1), "u0/r0/C", "u1/r1/C");
        assertNames(p.results.get(2), "u0/d_reg[0]");
        assertNames(p.results.get(3), "u1/d_reg[0]");
        Assertions.assertTrue(p.warnings.isEmpty(), p.warnings.toString());
    }

    /**
     * A query that Vivado rejects (a pattern with -of_objects, -nocase without -regexp) or that uses an undefined
     * variable or an unsupported command makes the command using it not applied, with a warning
     */
    @Test
    public void testInvalidQueriesDropTheCommand() {
        Probe p = new Probe(hierNetlist(),
                "probe [get_cells -of_objects [get_pins u0/r0/C] r*]",
                "probe [get_pins -of_objects [get_cells u0/r0] C]",
                "probe [get_cells -nocase U0]",
                "probe [get_cells -hierarchical $undefined]",
                "probe [get_cells -hierarchical [lindex $regs 0]]",
                "probe [get_cells -hierarchical [get_pblocks]]",
                "probe [get_cells -hierarchical [get_cells $undefined; get_cells *]]",
                "probe [get_cells \"u0/$undefined\"]",
                "set x [get_cells $undefined]",
                "probe [get_cells $x]",
                "probe [get_cells -regexp -nocase U0]");
        Assertions.assertEquals(1, p.results.size());
        assertNames(p.results.get(0), "u0");
        Assertions.assertEquals(3, p.warnings.get("probe with an object query that is not valid (ignored)"));
        Assertions.assertEquals(1, p.warnings.get("get_cells -of_objects with a pattern (not valid)"));
        Assertions.assertEquals(1, p.warnings.get("get_pins -of_objects with a pattern (not valid)"));
        Assertions.assertEquals(1, p.warnings.get("get_cells -nocase without -regexp (not valid)"));
        Assertions.assertEquals(5, p.warnings.get("probe with an undefined Tcl variable (ignored)"));
        Assertions.assertEquals(1, p.warnings.get("set with an undefined Tcl variable (ignored)"));
        Assertions.assertEquals(1, p.warnings.get("probe with an unsupported nested command (ignored)"));
        Assertions.assertEquals(1, p.warnings.get("unsupported nested command get_pblocks"));
    }

    /** The properties that the netlist holds of cells and nets, whichever case their names have, in all instances */
    @Test
    public void testPropertiesOfTheNetlist() {
        EDIFNetlist netlist = hierNetlist();
        EDIFCell inner = netlist.getCell("inner");
        inner.getNet("clk").addProperty("tig", "TRUE");
        inner.getCellInst("q_reg").addProperty("ASYNC_REG", "TRUE");
        netlist.getTopCell().getNet("dn").addProperty("OTHER", "1");
        Probe p = new Probe(netlist,
                "probe [get_nets -hierarchical -filter {TIG == TRUE}]",
                "probe [get_nets -hierarchical -filter {TIG != TRUE && NAME =~ u0/*}]",
                "probe [get_nets -hierarchical -filter {TIG == TRUE && PARENT_CELL == u1/sub}]",
                "probe [get_nets -hierarchical -filter {tig || OTHER == 1}]",
                "probe [get_cells -hierarchical -filter {ASYNC_REG == 1}]",
                "probe [get_cells -hierarchical -filter {ASYNC_REG && NAME =~ u2/*}]",
                "probe [filter [get_nets u0/sub/*] {TIG}]");
        assertNames(p.results.get(0), "u0/sub/clk", "u1/sub/clk", "u2/sub/clk");
        assertNames(p.results.get(1), "u0/clk", "u0/dn", "u0/sub/dn");
        assertNames(p.results.get(2), "u1/sub/clk");
        assertNames(p.results.get(3), "u0/sub/clk", "u1/sub/clk", "u2/sub/clk", "dn");
        assertNames(p.results.get(4), "u0/sub/q_reg", "u1/sub/q_reg", "u2/sub/q_reg");
        assertNames(p.results.get(5), "u2/sub/q_reg");
        assertNames(p.results.get(6), "u0/sub/clk");
        Assertions.assertTrue(p.warnings.isEmpty(), p.warnings.toString());
    }

    /** Names that a filter gives alternatives of are searched for at once: what testing each object gives */
    @Test
    public void testFilterAlternativeNames() {
        String[] filters = {"NAME =~ u0/*/q_reg || NAME =~ */g7/f1?_reg || NAME == r0",
                "NAME =~ *r0 && REF_NAME == FDRE || NAME =~ u1/*1", "(NAME =~ */sub || NAME =~ u*) && IS_PRIMITIVE == 0",
                "NAME =~ u0/r0 || SCOPED_NAME =~ r1", "NAME =~ u0/r0 || REF_NAME == inner",
                "NAME =~ */*0/C || NAME =~ */d_reg*/D || NAME =~ */nosuch"};
        for (String kind : new String[]{"get_cells", "get_pins"}) {
            for (String in : new String[]{"", "u0"}) {
                for (String filter : filters) {
                    Probe p = new Probe(hierNetlist(), "current_instance " + in,
                            "probe [" + kind + " -hierarchical -filter {" + filter + "}]",
                            "probe [filter [" + kind + " -hierarchical *] {" + filter + "}]");
                    Assertions.assertEquals(p.results.get(1), p.results.get(0), kind + " " + filter);
                    if (kind.equals("get_cells") == !filter.contains("/C")) Assertions.assertFalse(p.results.get(0).isEmpty());
                }
            }
        }
    }

    /** Look-around in a regular expression matches what it does in Java's. */
    @Test
    public void testRegexpLookAround() {
        String[] patterns = {".*/(?!r0|d_reg).*", "(?!u0/).*r[01](/C)?", ".*/r(?=0).*", ".*(?<!sub)/[qr].*"};
        for (String query : new String[]{"get_cells", "get_pins", "get_nets"}) {
            for (String in : new String[]{"", "u0"}) {
                String prefix = in.isEmpty() ? "" : in + "/";
                for (String pattern : patterns) {
                    Probe p = new Probe(hierNetlist(), "current_instance " + in,
                            "probe [" + query + " -hierarchical -regexp {" + pattern + "}]",
                            "probe [" + query + " -hierarchical -regexp -filter {SCOPED_NAME =~ \"" + pattern + "\"} .*]",
                            "probe [" + query + " -hierarchical *]");
                    List<String> expected = new ArrayList<>();
                    for (String name : p.results.get(2)) {
                        if (name.substring(prefix.length()).matches(pattern)) expected.add(name);
                    }
                    Assertions.assertEquals(expected, p.results.get(0), query + " " + pattern);
                    Assertions.assertEquals(expected, p.results.get(1), query + " " + pattern);
                }
            }
        }
        EDIFNetlist netlist = hierNetlist();
        netlist.getTopCell().createPort("ck", EDIFDirection.INPUT, 1);
        netlist.getTopCell().createPort("data[1:0]", EDIFDirection.INPUT, 2);
        Probe p = new Probe(netlist, "probe [get_cells -regexp {u0/(?!r0|d_|sub).*}]", "probe [get_cells -regexp {(?!u).*}]",
                "probe [get_ports -regexp {(?!ck).*}]", "probe [get_ports -regexp {(?!x).*ta}]");
        assertNames(p.results.get(0), "u0/r1");
        assertNames(p.results.get(1), "big", "r0");
        assertNames(p.results.get(2), "data[0]", "data[1]");
        assertNames(p.results.get(3), "data[0]", "data[1]");
        Assertions.assertTrue(p.warnings.isEmpty());
    }

    /** Pins of wide buses: by bus name, bit and wildcards, with a descending and an ascending range */
    @Test
    public void testWideBusPins() {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell ip = new EDIFCell(netlist.getWorkLibrary(), "ip");
        ip.createPort("data_in[299:0]", EDIFDirection.INPUT, 300);
        ip.createPort("up[4:15]", EDIFDirection.INPUT, 12);
        ip.createChildCellInst("r", Design.getUnisimCell(Unisim.FDRE));
        netlist.getTopCell().createChildCellInst("u_ip", ip);
        Probe p = new Probe(netlist,
                "probe [get_pins {u_ip/data_in[29?]}]",
                "probe [get_pins -hierarchical {*_in[12]}]",
                "probe [get_pins -hierarchical {*/data_in[*]}]",
                "probe [get_pins -hierarchical */*_in]",
                "probe [get_pins {u_ip/up[15]}]",
                "probe [get_pins {u_ip/up[3]}]",
                "probe [get_pins -hierarchical {*[4]}]",
                "probe [get_pins -hierarchical *n/C]",
                "probe [get_pins {u_ip/data_in[012]}]");
        List<String> bits = new ArrayList<>();
        for (int i = 0; i < 300; i++) bits.add("u_ip/data_in[" + i + "]");
        Assertions.assertEquals(sorted(bits.subList(290, 300)), sorted(p.results.get(0)));
        assertNames(p.results.get(1), "u_ip/data_in[12]");
        Assertions.assertEquals(sorted(bits), sorted(p.results.get(2)));
        Assertions.assertEquals(sorted(bits), sorted(p.results.get(3)));
        assertNames(p.results.get(4), "u_ip/up[15]");
        assertNames(p.results.get(5));
        assertNames(p.results.get(6), "u_ip/data_in[4]", "u_ip/up[4]");
        assertNames(p.results.get(7));
        assertNames(p.results.get(8));
    }

    /** The current instance can be a black box (as an encrypted IP is), but not a primitive */
    @Test
    public void testCurrentInstanceWithoutCells() {
        EDIFNetlist netlist = hierNetlist();
        netlist.getTopCell().createChildCellInst("box", new EDIFCell(netlist.getWorkLibrary(), "box"));
        Probe p = new Probe(netlist, "current_instance u0", "current_instance r0", "probe [get_cells r?]",
                "current_instance [get_cells r1]", "probe [get_cells r?]", "current_instance -quiet",
                "current_instance box", "probe [get_cells r0]", "probe [get_cells -hierarchical *]");
        assertNames(p.results.get(0), "u0/r0", "u0/r1");
        assertNames(p.results.get(1), "u0/r0", "u0/r1");
        assertNames(p.results.get(2));
        assertNames(p.results.get(3));
    }

    /** A backslash at the end of a line continues the command, unless another one escapes it */
    @Test
    public void testContinuedLines() {
        List<String> lines = new ArrayList<>(Arrays.asList("probe [list a \\", "  b \\\\ c \\", "", "]",
                "probe d\\\\", "probe e", "probe {f \\", "  g}", "probe [list \\"));
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 100000; i++) {
            many.add("x" + i);
            lines.add("  x" + i + " \\");
        }
        lines.add("]");
        lines.add("probe h \\");
        Probe p = new Probe(null, lines.toArray(new String[0]));
        Assertions.assertEquals(Arrays.asList("a", "b", "\\", "c"), p.results.get(0));
        Assertions.assertEquals(Arrays.asList("d\\"), p.results.get(1));
        Assertions.assertEquals(Arrays.asList("e"), p.results.get(2));
        Assertions.assertEquals(Arrays.asList("f  g"), p.results.get(3));
        Assertions.assertEquals(many, p.results.get(4));
        Assertions.assertEquals(Arrays.asList("h"), p.results.get(5));
        Assertions.assertEquals(6, p.results.size());
    }

    /** A quoted word over several lines, the first of which fills the buffer; the numbers of lines */
    @Test
    @Timeout(60)
    public void testLinesOfCommands() {
        String name = String.join("", Collections.nCopies(1015, "a"));
        Probe p = new Probe(null, "probe \"" + name, "\"");
        Assertions.assertEquals(Arrays.asList(name + "\n"), p.results.get(0));
        List<String> lines = new ArrayList<>(Collections.nCopies(200000, "other; \\"));
        lines.add("other");
        List<Integer> found = new ArrayList<>();
        new XdcInterpreter((EDIFNetlist) null, new LinkedHashMap<>(), new XdcInterpreter.Handler() {
            @Override
            public boolean reads(String command, String property) {
                return false;
            }

            @Override
            public void handle(XdcInterpreter.Command command) {
                found.add(command.getLine());
            }
        }).read(lines);
        Assertions.assertEquals(lines.size(), found.size());
        for (int i = 0; i < found.size(); i++) Assertions.assertEquals(i + 1, found.get(i));
    }

    /** A comment continued over many lines (as a disabled part of a generated file) is read in linear time */
    @Test
    @Timeout(60)
    public void testLongComment() {
        String[] lines = new String[300_002];
        Arrays.fill(lines, "set_false_path -from [get_cells u0/r0] -to [get_cells u1/r0] \\");
        lines[0] = "# off \\";
        lines[lines.length - 2] = "the end";
        lines[lines.length - 1] = "probe [get_cells r0]";
        Probe p = new Probe(hierNetlist(), lines);
        Assertions.assertEquals(1, p.results.size());
        assertNames(p.results.get(0), "r0");
        Assertions.assertTrue(p.warnings.isEmpty(), p.warnings.toString());
    }
}
