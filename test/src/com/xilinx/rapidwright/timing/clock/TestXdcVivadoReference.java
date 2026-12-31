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

package com.xilinx.rapidwright.timing.clock;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.xilinx.rapidwright.design.ConstraintGroup;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.xdc.XdcInterpreter;
import com.xilinx.rapidwright.design.xdc.XdcObject;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFTools;
import com.xilinx.rapidwright.support.RapidWrightDCP;

/**
 * The object queries of the XDC reader compared with Vivado's. The expected objects (in
 * verilog_ethernet_vivado_queries.txt) are the names of the objects that Vivado 2026.1 returns for the listed queries
 * on the public design verilog_ethernet.dcp of RapidWrightDCP, as printed by xdc_queries.tcl (both files in the test
 * resources of this package), and on a small design with a flattened hierarchy; a query that Vivado rejects must not be
 * applied by the reader either.
 * <p>
 * Intended differences:
 * <ul>
 * <li>Properties that Vivado computes (PRIMITIVE_LEVEL) are not supported: a filter using them matches no object,
 * with a warning.</li>
 * <li>The clock network does not derive the clock of an MMCM's feedback output (Vivado's mmcm_clkfb), which clocks
 * no register.</li>
 * </ul>
 */
public class TestXdcVivadoReference {

    private static final String DESIGN = "verilog_ethernet.dcp";

    /** The clocks Vivado derives that the clock network does not (see the class description) */
    private static final List<String> NOT_DERIVED = Collections.singletonList("mmcm_clkfb");

    /** A query and Vivado's result: the sorted names, or their number and MD5, or null for an error */
    private static final class Query {
        final String query;
        final int count;
        final List<String> names;
        final String md5;

        Query(String query, String result) {
            this.query = query;
            if (result == null) {
                count = -1;
                names = null;
                md5 = null;
                return;
            }
            String[] f = result.split(" ");
            count = Integer.parseInt(f[0]);
            if (f.length == 2 && f[1].startsWith("md5:")) {
                names = null;
                md5 = f[1].substring(4);
            } else {
                names = Arrays.asList(f).subList(1, f.length);
                md5 = null;
                Assertions.assertEquals(count, names.size(), query);
            }
        }
    }

    /** The commands of the reference file: queries, and the current_instance commands as text */
    private static List<Object> readReference(String file) throws IOException {
        List<Object> out = new ArrayList<>();
        try (InputStream in = TestXdcVivadoReference.class.getResourceAsStream(file);
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String query = null;
            for (String line; (line = r.readLine()) != null; ) {
                if (line.startsWith("S ")) {
                    out.add(line.substring(2));
                } else if (line.startsWith("Q ")) {
                    query = line.substring(2);
                } else if (line.startsWith("R ")) {
                    out.add(new Query(query, line.substring(2)));
                } else if (line.startsWith("E")) {
                    out.add(new Query(query, null));
                }
            }
        }
        return out;
    }

    private static String md5(List<String> sortedNames) throws NoSuchAlgorithmException {
        byte[] d = MessageDigest.getInstance("MD5").digest(String.join("\n", sortedNames)
                .getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    @Test
    public void testQueriesMatchVivado() throws Exception {
        Assumptions.assumeTrue(Files.exists(RapidWrightDCP.getPath(DESIGN)), DESIGN + " not available");
        Design d = RapidWrightDCP.loadDCP(DESIGN);
        // The clock queries resolve against the clocks of the design's constraints
        List<String> xdc = new ArrayList<>();
        for (ConstraintGroup g : new ConstraintGroup[]{ConstraintGroup.EARLY, ConstraintGroup.NORMAL,
                ConstraintGroup.LATE}) {
            List<String> c = d.getXDCConstraints(g);
            if (c != null) {
                xdc.addAll(c);
            }
        }
        ClockNetwork cn = ClockNetwork.build(d, TimingConstraints.fromDesign(d));
        Assertions.assertEquals(436, check(d.getNetlist(), xdc, cn, "verilog_ethernet_vivado_queries.txt"));
    }

    /** Names with a '/' in them, from a hierarchy that was flattened */
    @Test
    public void testQueriesMatchVivadoFlattened(@TempDir Path dir) throws Exception {
        Path edif = dir.resolve("flattened_hierarchy.edf");
        try (InputStream in = TestXdcVivadoReference.class.getResourceAsStream("flattened_hierarchy.edf")) {
            Files.copy(in, edif);
        }
        Assertions.assertEquals(80, check(EDIFTools.readEdifFile(edif), Collections.emptyList(), null,
                "flattened_vivado_queries.txt"));
    }

    /** Runs the queries of a reference file and compares their results, returning their number. */
    private static int check(EDIFNetlist netlist, List<String> xdc, ClockNetwork cn, String file) throws Exception {
        // The design's constraints first, so that the queries come after every clock definition, then one "probe"
        // command per query
        List<Object> reference = readReference(file);
        Map<Integer, Object> results = new HashMap<>();
        Map<String, Integer> warnings = new LinkedHashMap<>();
        XdcInterpreter interp = new XdcInterpreter(netlist, warnings, new XdcInterpreter.Handler() {
            @Override
            public boolean reads(String command, String property) {
                return command.equals("probe");
            }

            @Override
            public void handle(XdcInterpreter.Command command) {
                List<Object> args = command.evaluate();
                if (args != null) results.put(command.getIndex(), args.get(0));
            }
        });
        interp.read(xdc);
        int first = interp.getCommandIndex();
        List<String> script = new ArrayList<>();
        for (Object o : reference) {
            script.add(o instanceof Query ? "probe [" + ((Query) o).query + "]" : (String) o);
        }
        interp.read(script);

        int checked = 0;
        for (int i = 0; i < reference.size(); i++) {
            if (!(reference.get(i) instanceof Query)) continue;
            Query q = (Query) reference.get(i);
            Object result = results.get(first + i);
            checked++;
            if (q.count < 0) {
                // Vivado rejects the query: the command using it is not applied
                Assertions.assertNull(result, q.query);
                continue;
            }
            Assertions.assertNotNull(result, q.query + " not applied: " + warnings);
            List<String> actual = new ArrayList<>();
            List<String> expected = q.names == null ? null : new ArrayList<>(q.names);
            for (Object o : result instanceof List ? (List<?>) result : XdcInterpreter.splitList((String) result)) {
                if (o instanceof XdcObject && ((XdcObject) o).getKind() == XdcObject.Kind.CLOCK) {
                    for (int id : cn.resolveClocks(Collections.singletonList((XdcObject) o))) {
                        actual.add(cn.getClock(id).getName());
                    }
                    expected.removeAll(NOT_DERIVED);
                } else {
                    actual.add(XdcInterpreter.toText(o));
                }
            }
            Collections.sort(actual);
            if (q.query.contains("PRIMITIVE_LEVEL")) {
                Assertions.assertEquals(Collections.emptyList(), actual, q.query);
                Assertions.assertTrue(warnings.containsKey(
                        "-filter property PRIMITIVE_LEVEL not in the netlist (no object has it)"));
            } else if (q.md5 != null) {
                Assertions.assertEquals(q.count, actual.size(), q.query);
                Assertions.assertEquals(q.md5, md5(actual), q.query);
            } else {
                Assertions.assertEquals(expected, actual, q.query);
            }
        }
        return checked;
    }
}
