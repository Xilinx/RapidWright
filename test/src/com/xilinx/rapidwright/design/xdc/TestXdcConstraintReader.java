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
import java.util.List;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.ConstraintGroup;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.timing.clock.TimingConstraints;

/** Which constraints are read as such, and the text of the others: one test per kind of command. */
public class TestXdcConstraintReader {
    private final EDIFNetlist netlist = TestXdcInterpreter.hierNetlist();

    private static List<String> read(EDIFNetlist netlist, String xdc) {
        XDCConstraints c = XDCParser.parseXDC(null, Arrays.asList(xdc.split("\n")), netlist);
        return c.getAllAsXdc().collect(Collectors.toList());
    }

    /** Checks what an XDC file gives with the netlist, and that this is read as itself again. */
    private void check(String xdc, String... expected) {
        List<String> actual = read(netlist, xdc);
        Assertions.assertEquals(Arrays.asList(expected), actual);
        Assertions.assertEquals(actual, read(netlist, String.join("\n", actual)));
    }

    private void checkKept(String... xdc) {
        for (String s : xdc) {
            check(s, s);
            Assertions.assertEquals(Arrays.asList(s), read(null, s));
        }
    }

    @Test
    public void testOtherCommands() {
        check("set x 5\nsome_command -opt $x [get_cells u0/r*] {a b}", "some_command -opt 5 [get_cells {u0/r0 u0/r1}] {a b}");
        checkKept("set_msg_config -id {[Common 17-55]} -new_severity Warning",
                "set_false_path -to [list [get_cells u0/r0] [get_pins u1/r0/D]]");
        check("x \"{[get_nodes n]\" [get_nodes a\\]b[get_nodes c]]", "x \"\\{[get_nodes n]\" [get_nodes a\\]b[get_nodes c]]");
        // The netlist does not say what these ask for
        checkKept("set_false_path -to [get_cells -hier -filter {SLACK < 0}]",
                "set_false_path -to [get_cells -hier -filter {LOC == A}]", "set_false_path -from [get_clocks {c*}]");
        RuntimeException e = Assertions.assertThrows(RuntimeException.class, () -> read(netlist, "\nset_x $undefined"));
        Assertions.assertEquals("set_x with undefined Tcl variable undefined in line 2", e.getMessage());
    }

    @Test
    public void testClocks() {
        check("create_clock -name c -period 10 -waveform {0 5} [get_ports p]",
                "create_clock -period 10.000 -name c [get_ports p]");
        check("create_clock -period 10 -waveform {2 5} [get_ports p]",
                "create_clock -period 10.000 -waveform {2 5} -name p [get_ports p]");
        check("create_clock -name {core clk} -period 10 [get_ports {{p in}}]",
                "create_clock -period 10.000 -name {core clk} [get_ports [list {p in}]]");
        // A clock replaces those before it, also one that is kept as a command
        String[] added = {"create_clock -period 10.000 -name a [get_ports p]",
            "create_clock -add -name b -period 5 [get_ports p]", "create_clock -name c -period 4 [get_ports p]"};
        check(String.join("\n", added), added);
        // ... whose ports may be known only as text, or not at all
        for (String first : new String[]{"create_clock -name a -period 5 p", "create_clock -name a -bad 5 [get_ports p]",
                "create_clock -name a -period 5 [get_ports -filter {A == B}]", "create_clock -name a -period 5 [lindex $l 0]",
                "create_clock -name a -period 5 [get_ports {p*}]", "create_clock -name a -add -period 5 [get_ports p[0]]"}) {
            String set = first.contains("$l") ? "set l [get_clocks]\n" : "";
            String kept = first.replace("$l", "[get_clocks]");
            check(set + first + "\ncreate_clock -name c -period 4 [get_ports p]", kept,
                    "create_clock -name c -period 4 [get_ports p]");
        }
        // The ports of an instance are not all ports
        String[] scoped = {"create_clock -period 4.000 -name c [get_ports p]", "current_instance u0",
            "create_clock -period 5 [get_ports -scoped_to_current_instance clk]", "current_instance"};
        check(scoped[1] + "\n" + scoped[2] + "\n" + scoped[3] + "\n" + scoped[0], scoped);
        // (without a netlist, it can be any)
        String[] byName = {scoped[2], "create_clock -period 10 [get_ports p]"};
        Assertions.assertEquals(Arrays.asList(byName), read(null, String.join("\n", byName)));
        check("create_clock -name a -period 5 [get_pins -filter {A == B}]\ncreate_clock -name c -period 4 [get_ports p]",
                "create_clock -period 4.000 -name c [get_ports p]", "create_clock -name a -period 5 [get_pins -filter {A == B}]");
        checkKept("create_clock -name c -period 10 [get_pins u0/r0/Q]",
                "create_generated_clock -name g -source [get_ports p] -divide_by 2 [get_pins u0/r0/Q]");
    }

    @Test
    public void testPBlocks() {
        check("add_cells_to_pblock [create_pblock pb] [get_cells u0]", "create_pblock pb",
                "add_cells_to_pblock [get_pblocks pb] [get_cells {u0}]");
        // (what a search finds inside of another cell it finds is in the pblock with that one)
        check("create_pblock pb\nadd_cells_to_pblock pb [get_cells -hier -filter {NAME =~ u*}]", "create_pblock pb",
                "add_cells_to_pblock [get_pblocks pb] [get_cells {u0 u0x u1 u2}]");
        check("create_pblock pb\nadd_cells_to_pblock pb [get_cells -hier -filter {NAME =~ u0/r* || NAME == u1}]",
                "create_pblock pb", "add_cells_to_pblock [get_pblocks pb] [get_cells {u0/r0 u0/r1 u1}]");
        check("create_pblock pb\nadd_cells_to_pblock pb [get_cells {u0 u0/r0}]", "create_pblock pb",
                "add_cells_to_pblock [get_pblocks pb] [get_cells {u0 u0/r0}]");
        // (the range is kept as text without a device)
        check("create_pblock pb\nadd_cells_to_pblock pb [get_cells u0]\nadd_cells_to_pblock pb -top\n"
                        + "resize_pblock pb -add {SLICE_X0Y0:SLICE_X3Y3}\n"
                        + "set_property CONTAIN_ROUTING true [get_pblocks pb]\nset_property SNAPPING_MODE ON [get_pblocks pb]",
                "create_pblock pb", "set_property CONTAIN_ROUTING 1 [get_pblocks pb]",
                "add_cells_to_pblock [get_pblocks pb] -top", "resize_pblock pb -add SLICE_X0Y0:SLICE_X3Y3",
                "set_property SNAPPING_MODE ON [get_pblocks pb]");
    }

    @Test
    public void testProperties() {
        check("set_property -dict {LOC A1 IOSTANDARD LVCMOS18 SLEW FAST} [get_ports p]", "set_property PACKAGE_PIN A1 "
                + "[get_ports p]", "set_property IOSTANDARD LVCMOS18 [get_ports p]", "set_property SLEW FAST [get_ports p]");
        check("set_property LOC SLICE_X1Y1 [get_cells -hier -filter {NAME =~ u0/r?}]",
                "set_property LOC SLICE_X1Y1 [get_cells {u0/r0}]", "set_property LOC SLICE_X1Y1 [get_cells {u0/r1}]");
        check("set_property MARK_DEBUG true [get_nets u0/clk]", "set_property MARK_DEBUG true [get_nets {u0/clk}]");
        // Queries in the value stay commands
        checkKept("set_property FIXED_ROUTE \"{ [get_nodes A/B] [get_nodes C/D] }\" [get_nets u0/dn]");
    }

    /** Control commands are run if the netlist has what they ask for, else they are kept with their scripts. */
    @Test
    public void testControl() {
        checkKept("if {[llength [get_clocks c]]} {set_false_path -to [get_clocks c]}",
                "foreach c [get_clocks] {set_false_path -from $c}");
        String condition = "if {[llength [get_cells u0]] == 1} {set_false_path -to [get_cells u0/r0]} else {puts no}";
        check(condition, "set_false_path -to [get_cells u0/r0]");
        Assertions.assertEquals(Arrays.asList(condition), read(null, condition));
        check("set d 3\nforeach c [get_clocks] {set_max_delay $d -from $c}",
                "foreach c [get_clocks] {set_max_delay 3 -from $c}");
        check("set n {a b}\nset m d\nif {[llength [get_clocks c]] || $m eq \"d\"} {x \"pre$n\" $m}",
                "if {[llength [get_clocks c]] || [join {d}] eq \"d\"} {x \"pre[join {{a b}}]\" d}");
        check("foreach c {u0 u1} {set_false_path -to [get_cells $c/r0]}", "set_false_path -to [get_cells u0/r0]",
                "set_false_path -to [get_cells u1/r0]");
    }

    /** A command that is kept changes variables only when the text is read: those after it use their values then. */
    @Test
    public void testVariablesOfKeptCommands() {
        check("set i 0\nset d 3\nforeach c [get_clocks] {incr i; x $c $i $d}\ny $i\nincr i\ny \"$i $d\"\nset i 7\ny $i",
                "set i 0", "foreach c [get_clocks] {incr i; x $c $i 3}", "y [set i]", "incr i", "y \"[set i] 3\"", "y 7");
        check("set a(u) 1\nset a(v) 2\nforeach c [get_clocks] {x $a(u) $c}\nforeach c [get_clocks] {x $a($c)}\ny $a(v)",
                "foreach c [get_clocks] {x 1 $c}", "set a(u) 1", "set a(v) 2", "foreach c [get_clocks] {x $a($c)}",
                "y [set a(v)]");
        check("proc f {c} {global g; x $c $g}\nset g 5\nforeach c [get_clocks] {f $c}\nf 3",
                "proc f c {global g; x $c $g}", "set g 5", "foreach c [get_clocks] {f $c}", "x 3 [set g]");
        check("set l [get_clocks {c*}]\nlappend l d\nx [llength $l]", "x [llength [concat [get_clocks {c*}] {d}]]");
        // (each variable has the value from before what it is made of is changed)
        check("foreach c [get_clocks] {set v $c}\nset w $v\nset v 5\nforeach c [get_clocks] {set v $c}\ny $w $v",
                "foreach c [get_clocks] {set v $c}", "set w [set v]", "set v 5", "foreach c [get_clocks] {set v $c}",
                "y [set w] [set v]");
        check("foreach c [get_clocks] {set v $c}\nunset v\nforeach c [get_clocks] {if {[info exists v]} {x $c}}",
                "foreach c [get_clocks] {set v $c}", "unset -nocomplain v",
                "foreach c [get_clocks] {if {[info exists v]} {x $c}}");
        check("foreach c [get_clocks] {set v $c}\nset w $v\nunset v\nforeach c [get_clocks] {set v $c}\ny $w",
                "foreach c [get_clocks] {set v $c}", "set w [set v]", "unset -nocomplain v",
                "foreach c [get_clocks] {set v $c}", "y [set w]");
        checkKept("foreach c [get_clocks] {puts \"current_instance: $c\"; set_false_path -from $c}",
                "set_false_path -to [lindex [lreverse [list [get_ports {a b}] [get_ports {c d}]]] 0]",
                "foreach c [get_clocks] {set_false_path -from $c -to [get_ports current_instance_status]}");
        check("proc g {c} {x $c}\nproc f {c} {g $c}\nforeach c [get_clocks] {f $c}",
                "proc f c {g $c}", "proc g c {x $c}", "foreach c [get_clocks] {f $c}");
        // The value of a procedure is that of its last command, whether the netlist has it or not
        check("proc regs {n} {get_cells $n/r0}\nset_false_path -to [regs u0]", "set_false_path -to [get_cells u0/r0]");
        check("proc c {} {puts x; get_clocks {c*}}\nset_false_path -to [c]", "set_false_path -to [get_clocks {c*}]");
        check("proc n {} {llength [get_clocks]}\nx [n]", "x [llength [get_clocks]]");
        check("proc f {} {set_false_path -to [get_cells u0/r0]}\nf", "set_false_path -to [get_cells u0/r0]");
        check("set p(clk) 10\nset k clk\ncreate_clock -name c -period $p($k) [get_ports p]",
                "create_clock -period 10.000 -name c [get_ports p]");
        Assertions.assertThrows(RuntimeException.class,
                () -> read(netlist, "proc f {} {if {[llength [get_clocks]]} {get_cells u0/r0}}\nx [f]"));
        // What the condition of one that is kept did is not done twice
        check("set i 0\nwhile {[incr i] < 3 || [llength [get_clocks]]} {x $i}\ny $i", "x 1", "x 2", "set i 2",
                "while {[incr i] < 3 || [llength [get_clocks]]} {x $i}", "y [set i]");
        for (String s : new String[]{"for {set i 0} {$i < 2 || [llength [get_clocks]]} {incr i} {x $i}",
                "if {[llength [get_clocks]]} {current_instance u0}", "foreach c [get_clocks] {set $c 1}"}) {
            Assertions.assertThrows(RuntimeException.class, () -> read(netlist, s));
        }
    }

    /** The names of objects in a word with a command in it are quoted as well. */
    @Test
    public void testObjectsInWords() {
        netlist.getTopCell().createChildCellInst("a$b", netlist.getCell("inner"));
        check("x \"[get_cells a\\$b]/c [get_clocks d]\"", "x \"a\\$b/c [get_clocks d]\"");
        check("x [get_cells a\\$b]/[get_clocks d]", "x a\\$b/[get_clocks d]");
        check("set v \"[get_clocks d] e\"\nx \"f $v\"\nif {[llength [get_clocks]]} {x \"$v\"}",
                "x \"f [get_clocks d] e\"", "if {[llength [get_clocks]]} {x \"[join [list \"[get_clocks d] e\"]]\"}");
        // What is outside of the current instance is asked for outside of it
        XDCConstraints c = XDCParser.parseXDC(null, Arrays.asList("current_instance u0",
                "x \"a [get_pins -filter {A == B} -of_objects [get_cells sub]] b\""), netlist);
        c = c.duplicateWithReplacedCellNames(n -> n.replace("u0/", "u1/"));
        Assertions.assertEquals(Arrays.asList("set rw_xdc_obj_0 [get_cells u1/sub]", "current_instance u0",
                "x \"a [get_pins -filter {A == B} -of_objects $rw_xdc_obj_0] b\""), c.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testCurrentInstance() {
        String[] xdc = {"current_instance u0", "set_false_path -to [get_cells r0]", "current_instance",
            "set_false_path -to [get_cells r0]"};
        check(String.join("\n", xdc), xdc);
    }

    /** Each XDC file of a design starts in the top cell, also if the one before it ends in another one. */
    @Test
    public void testFilesOfDesign() {
        Design design = new Design("top", Device.KCU105);
        design.setNetlist(netlist);
        String xdc = "set_false_path -to [get_cells r0]";
        design.setXDCConstraints(Arrays.asList("current_instance u0", xdc), ConstraintGroup.EARLY);
        design.setXDCConstraints(Arrays.asList(xdc, "current_instance u1"), ConstraintGroup.NORMAL);
        design.setXDCConstraints(Arrays.asList(xdc), ConstraintGroup.LATE);
        XDCConstraints shared = new XDCConstraints();
        TimingConstraints timing = TimingConstraints.fromDesign(design,
                XDCParser.getHandler(shared, design.getDevice(), netlist));
        List<String> cells = new ArrayList<>();
        for (TimingConstraints.PathExceptionDef e : timing.getExceptions()) cells.add(e.to.get(0).getName());
        Assertions.assertEquals(Arrays.asList("u0/r0", "r0", "r0"), cells);
        Assertions.assertEquals(Arrays.asList("current_instance u0", xdc, "current_instance -quiet", xdc,
                "current_instance u1", "current_instance -quiet", xdc),
                shared.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testUnsupportedInKeptCommands() {
        checkKept("foreach c [get_clocks] {puts \"note; current_instance: $c\"}");
        for (String s : new String[]{"foreach c [get_clocks] {\"current_instance\" u0}",
                "foreach c [get_clocks] {x $c; current_instance u0}",
                "set v a\nforeach c [get_clocks] {set v $c}\neval [list list $v] [unset v]"}) {
            Assertions.assertThrows(RuntimeException.class, () -> read(netlist, s), s);
        }
        check("set_false_path -to [lindex [lreverse [concat [list [get_ports {a b}]] [list [get_ports {c d}]]]] 0]",
                "set_false_path -to [lindex [lreverse [list [get_ports {a b}] [get_ports {c d}]]] 0]");
    }

    /** One read for two models gives what a read for each of them does. */
    @Test
    public void testSharedRead() {
        List<String> xdc = Arrays.asList("create_clock -name c -period 10 [get_ports p]",
                "set_false_path -from [get_pins u?/r0/C] -to [get_cells -hier d_reg*]", "set_property A 1 [get_cells u0]",
                "foreach c [get_clocks] {set_false_path -from $c}", "set_false_path -from [lindex [get_clocks] 0]",
                "foreach s [get_sites] {set_false_path -to $s}",
                // Each has its own values of the variables
                "set i 0", "foreach c [get_cells -filter {A == B || NAME == r0}] {set i 1}", "set_max_delay $i -to [get_cells r0]",
                "if {[catch {set j [llength [get_clocks]]}]} {set_false_path -to [get_cells u1]}", "current_instance u0",
                "set_false_path -to [get_cells -quiet r0]");
        XDCConstraints shared = new XDCConstraints();
        TimingConstraints timing = TimingConstraints.parse(netlist, xdc, XDCParser.getHandler(shared, null, netlist));
        TimingConstraints alone = TimingConstraints.parse(netlist, xdc);
        Assertions.assertEquals(read(netlist, String.join("\n", xdc)), shared.getAllAsXdc().collect(Collectors.toList()));
        Assertions.assertEquals(alone.getClocks().toString(), timing.getClocks().toString());
        Assertions.assertEquals(5, timing.getExceptions().size());
        Assertions.assertEquals(alone.getExceptions().get(0).from.toString(),
                timing.getExceptions().get(0).from.toString());
        Assertions.assertEquals(alone.getWarnings(), timing.getWarnings());
    }
}
