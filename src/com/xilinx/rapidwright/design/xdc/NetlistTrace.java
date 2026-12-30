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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.xilinx.rapidwright.design.xdc.XdcObject.Kind;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.timing.clock.ClockNetwork;

/**
 * The all_fanin and all_fanout queries: the timing startpoints in the fan-in, or endpoints in the fanout, of objects,
 * traced through the leaf cells of the netlist.
 */
final class NetlistTrace {
    static final String[] FLAGS = {"-flat", "-startpoints_only", "-endpoints_only", "-only_cells", "-quiet",
        "-verbose"};
    static final String[] VALUED = {"-from", "-to", "-levels", "-pin_levels", "-trace_arcs"};

    private final NetlistIndex index;

    NetlistTrace(NetlistIndex index) {
        this.index = index;
    }

    List<XdcObject> trace(XdcQuery q, XdcOptions o) {
        boolean in = q.command.equals("all_fanin");
        String ends = in ? "-startpoints_only" : "-endpoints_only";
        if (!o.has("-flat") || !o.has(ends) || o.has("-trace_arcs") || !isZero(o.get("-levels"))
                || !isZero(o.get("-pin_levels"))) {
            throw XdcQueries.unsupported(q, "without -flat and " + ends + ", or with -levels, -pin_levels or"
                    + " -trace_arcs");
        }
        List<Object> of = new ArrayList<>(o.getPositional());
        if (o.has(in ? "-to" : "-from")) of.add(0, o.get(in ? "-to" : "-from"));
        List<XdcObject> objects = new ArrayList<>();
        for (Object x : of) {
            if (!XdcInterpreter.toText(x).trim().isEmpty()) {
                objects.addAll(in ? XdcQueries.objects(q, x, Kind.PIN, Kind.NET)
                        : XdcQueries.objects(q, x, Kind.PIN, Kind.NET, Kind.PORT));
            }
        }
        if (index == null) throw XdcQueries.unsupported(q, "without a netlist");
        return in ? fanin(q, objects, o.has("-only_cells")) : fanout(q, objects, o.has("-only_cells"));
    }

    /** Whether an option value is absent (null) or the number 0 */
    private static boolean isZero(Object v) {
        String s = v == null ? "0" : XdcInterpreter.toText(v).trim();
        return XdcOptions.isNumber(s) && Double.parseDouble(s) == 0;
    }

    /**
     * all_fanin -flat -startpoints_only [-only_cells] sinks: the timing startpoints in the transitive fan-in of the
     * sink pins or nets, across the hierarchy (UG835). The fan-in is traced backward through the leaf cells of the
     * netlist: a combinational cell with one output is crossed through all its inputs; a sequential cell (a primitive
     * with a clock input, see {@link CellTypes#isSequential}) is a startpoint, given as its clock input pins
     * ({@link CellTypes#isClockInput}); a clock generator (MMCM, PLL) is a startpoint, given as its output pin; a
     * top-level input port is a startpoint; constants end a branch. With -only_cells the startpoint cells are returned
     * (ports are not). The other forms (without -flat or -startpoints_only, -levels or -pin_levels other than 0,
     * -trace_arcs, sinks other than pins and nets) and a fan-in through a combinational cell with several outputs
     * (which may depend on different inputs, e.g. a carry chain) are not supported: the command using it is not
     * applied.
     */
    private static List<XdcObject> fanin(XdcQuery q, List<XdcObject> objects, boolean onlyCells) {
        ArrayDeque<EDIFHierNet> work = new ArrayDeque<>();
        for (XdcObject x : objects) {
            EDIFHierNet net = x.getKind() == Kind.NET ? x.getNet()
                    : x.getPin() == null ? null : x.getPin().getHierarchicalNet();
            if (net != null) work.add(net);
        }
        Set<EDIFHierNet> seenNets = new HashSet<>();
        Set<EDIFHierCellInst> seenCells = new HashSet<>();
        Set<String> seenPorts = new HashSet<>();
        Set<EDIFHierPortInst> seenGeneratorPins = new HashSet<>();
        List<XdcObject> out = new ArrayList<>();
        while (!work.isEmpty()) {
            EDIFHierNet net = work.poll();
            if (!seenNets.add(net)) continue;
            List<EDIFHierPortInst> sources;
            try {
                // The leaf cell output pins and top-level input ports driving the net
                sources = net.getLeafHierPortInsts(true, false, true);
            } catch (RuntimeException e) {
                throw XdcQueries.unsupported(q, "through a net with several drivers");
            }
            for (EDIFHierPortInst src : sources) {
                if (src.getPortInst().getCellInst() == null) {
                    if (!onlyCells && seenPorts.add(src.getPortInst().getName())) {
                        out.add(XdcObject.port(src.getPortInst().getName(), src.getPortInst().getPort()));
                    }
                    continue;
                }
                EDIFCell type = src.getCellType();
                if (type.getName().equals("GND") || type.getName().equals("VCC")) continue;
                EDIFHierCellInst drv = src.getFullHierarchicalInst();
                if (ClockNetwork.isGenerator(type.getName())) {
                    if (onlyCells ? seenCells.add(drv) : seenGeneratorPins.add(src)) {
                        out.add(onlyCells ? XdcObject.ofCell(drv) : XdcObject.ofPin(src));
                    }
                } else if (CellTypes.isSequential(type)) {
                    if (!seenCells.add(drv)) continue;
                    if (onlyCells) {
                        out.add(XdcObject.ofCell(drv));
                        continue;
                    }
                    for (EDIFPortInst pi : drv.getInst().getPortInsts()) {
                        if (CellTypes.isClockInput(pi.getPort())) {
                            out.add(XdcObject.ofPin(new EDIFHierPortInst(drv.getParent(), pi)));
                        }
                    }
                } else if (seenCells.add(drv)) {
                    if (CellTypes.numOutputBits(type) > 1) {
                        // Its outputs may depend on different inputs (e.g. the bits of a carry chain): crossing all
                        // its inputs could return startpoints that are not in the fan-in
                        throw XdcQueries.unsupported(q, "through a combinational cell with several outputs");
                    }
                    for (EDIFPortInst pi : drv.getInst().getPortInsts()) {
                        EDIFHierNet in = pi.isInput() ? new EDIFHierPortInst(drv.getParent(), pi).getHierarchicalNet()
                                : null;
                        if (in != null) work.add(in);
                    }
                }
            }
        }
        return out;
    }

    /**
     * all_fanout -flat -endpoints_only [-only_cells] [-from] sources: the timing endpoints in the transitive fanout
     * of the source pins, ports or nets, across the hierarchy, those below the current instance (UG835; the cases
     * below as Vivado 2026.1 returns them). The fanout is traced forward through the leaf cells of the netlist: an
     * input pin of a sequential cell (see {@link CellTypes#isSequential}) or of a latch is an endpoint, but the read
     * address of a distributed RAM (RADR), which is crossed to the output as the inputs of a combinational cell with
     * one output are; a top-level output port is an endpoint. Of the sources, a hierarchical pin stands for the part of
     * its net that the signal reaches through it (the loads inside the instance of an input pin, those outside of
     * an output pin), an output pin of a leaf cell and a top-level input port for their net, a clock pin of a
     * sequential cell for the output it launches, another input pin of a leaf cell for itself, and a net for the
     * pins on it at its level of the hierarchy. With -only_cells the endpoint cells are returned (ports are not).
     * The other forms (without -flat or -endpoints_only, -levels or -pin_levels other than 0, -trace_arcs, sources
     * other than pins, ports and nets) and a fanout that reaches a combinational cell with several outputs (which
     * may not all depend on the input reached, e.g. a carry chain), a clock generator, an address pin of a
     * single-port distributed RAM or of a shift register (an endpoint that is also read through the cell), or that
     * starts at a clock pin of a cell with several outputs, are not supported: the command using it is not applied.
     */
    private List<XdcObject> fanout(XdcQuery q, List<XdcObject> objects, boolean onlyCells) {
        Fanout f = new Fanout();
        for (XdcObject x : objects) {
            if (x.getKind() == Kind.PIN) {
                if (x.getPin() != null) f.addPin(x.getPin());
            } else if (x.getKind() == Kind.NET) {
                if (x.getNet() != null) f.addNet(x.getNet());
            } else {
                EDIFNet net = index.top.inst.getCellType().getInternalNet(x.getName());
                if (net != null && x.port != null && x.port.isInput()) {
                    f.addDownstream(new EDIFHierNet(index.top.hier(), net));
                }
            }
        }
        f.trace();
        if (f.unsupported != null) throw XdcQueries.unsupported(q, f.unsupported);
        String prefix = q.scope.nameOf("");
        List<XdcObject> out = new ArrayList<>();
        Set<EDIFHierCellInst> seenCells = new HashSet<>();
        for (EDIFHierPortInst p : f.endpoints) {
            if (p.getPortInst().getCellInst() == null) {
                if (!onlyCells && prefix.isEmpty()) {
                    out.add(XdcObject.port(p.getPortInst().getName(), p.getPortInst().getPort()));
                }
                continue;
            }
            XdcObject pin = XdcObject.ofPin(p);
            if (!pin.getName().startsWith(prefix)) continue;
            if (!onlyCells) {
                out.add(pin);
            } else if (seenCells.add(p.getFullHierarchicalInst())) {
                out.add(XdcObject.ofCell(p.getFullHierarchicalInst()));
            }
        }
        return out;
    }

    /** The forward trace of {@link #fanout} */
    private static final class Fanout {
        /** The leaf input pins reached, to classify */
        final ArrayDeque<EDIFHierPortInst> work = new ArrayDeque<>();
        final Set<EDIFHierPortInst> seenPins = new HashSet<>();
        final Set<EDIFHierNet> seenNets = new HashSet<>();
        /** The endpoints: input pins of leaf cells and top-level output ports, in the order reached */
        final List<EDIFHierPortInst> endpoints = new ArrayList<>();
        /** What the trace met that is not supported, or null */
        String unsupported;

        /** A source pin */
        void addPin(EDIFHierPortInst pin) {
            EDIFCellInst ci = pin.getPortInst().getCellInst();
            if (ci == null) {
                return;
            }
            if (!ci.getCellType().isLeafCellOrBlackBox()) {
                addDownstream(pin.isInput() ? pin.getInternalNet() : pin.isOutput() ? pin.getHierarchicalNet() : null);
            } else if (pin.isOutput()) {
                addDownstream(pin.getHierarchicalNet());
            } else if (pin.isInput() && isClock(pin)) {
                // A clock pin given as a source: the fanout of the output it launches
                if (CellTypes.numOutputBits(ci.getCellType()) > 1) {
                    unsupported = "from a clock pin of a cell with several outputs";
                } else {
                    addOutputs(pin);
                }
            } else if (pin.isInput()) {
                work.add(pin);
            }
        }

        /** A source net: as Vivado, the pins on the net at its level of the hierarchy, as sources */
        void addNet(EDIFHierNet net) {
            EDIFHierCellInst inst = net.getHierarchicalInst();
            for (EDIFPortInst pi : net.getNet().getPortInsts()) {
                if (pi.getCellInst() == null) {
                    if (pi.isOutput()) leave(inst, pi);
                } else if (pi.isInput()) {
                    addPin(new EDIFHierPortInst(inst, pi));
                }
            }
        }

        private static boolean isClock(EDIFHierPortInst pin) {
            EDIFCell type = pin.getCellType();
            return ClockNetwork.isLatch(type.getName()) ? pin.getPortInst().getName().equals("G")
                    : CellTypes.isSequential(type) && CellTypes.isClockInput(pin.getPortInst().getPort());
        }

        /** The nets that the output pins of the cell of a pin drive */
        private void addOutputs(EDIFHierPortInst pin) {
            for (EDIFPortInst pi : pin.getPortInst().getCellInst().getPortInsts()) {
                if (pi.isOutput()) {
                    addDownstream(new EDIFHierPortInst(pin.getHierarchicalInst(), pi).getHierarchicalNet());
                }
            }
        }

        /** A net leaving its cell through an output port: a top-level output port, else the net outside */
        private void leave(EDIFHierCellInst inst, EDIFPortInst port) {
            if (inst.isTopLevelInst()) {
                EDIFHierPortInst hp = new EDIFHierPortInst(inst, port);
                if (seenPins.add(hp)) endpoints.add(hp);
                return;
            }
            EDIFPortInst outer = inst.getInst().getPortInst(port.getName());
            if (outer != null && outer.getNet() != null) {
                addDownstream(new EDIFHierNet(inst.getParent(), outer.getNet()));
            }
        }

        /**
         * The loads that a signal on a net (at its level of the hierarchy) reaches going on in its direction: the
         * leaf input pins on it, those inside the hierarchical cells it enters, and those of the nets it leaves its
         * cell to through an output port.
         */
        void addDownstream(EDIFHierNet net) {
            if (net == null || net.getNet() == null || !seenNets.add(net)) return;
            EDIFHierCellInst inst = net.getHierarchicalInst();
            for (EDIFPortInst pi : net.getNet().getPortInsts()) {
                EDIFCellInst ci = pi.getCellInst();
                if (ci == null) {
                    if (pi.isOutput()) leave(inst, pi);
                } else if (!pi.isInput()) {
                    continue;
                } else if (ci.getCellType().isLeafCellOrBlackBox()) {
                    work.add(new EDIFHierPortInst(inst, pi));
                } else {
                    addDownstream(new EDIFHierPortInst(inst, pi).getInternalNet());
                }
            }
        }

        /** Classifies the pins reached: endpoints, or crossed to the outputs of their cells. */
        void trace() {
            while (!work.isEmpty() && unsupported == null) {
                EDIFHierPortInst pin = work.poll();
                if (!seenPins.add(pin)) continue;
                EDIFCell type = pin.getCellType();
                String typeName = type.getName();
                if (typeName.equals("GND") || typeName.equals("VCC")) continue;
                if (ClockNetwork.isGenerator(typeName)) {
                    unsupported = "through a clock generator";
                } else if (CellTypes.isSequential(type) || ClockNetwork.isLatch(typeName)) {
                    String port = pin.getPortInst().getPort().getBusName();
                    if (!isMemory(type) || isClock(pin) || isWriteInput(port)) {
                        endpoints.add(pin);
                    } else if (port.startsWith("RADR")) {
                        addOutputs(pin);
                    } else {
                        unsupported = "to an address pin of a single-port distributed RAM or of a shift register";
                    }
                } else if (CellTypes.numOutputBits(type) > 1) {
                    unsupported = "through a combinational cell with several outputs";
                } else {
                    addOutputs(pin);
                }
            }
        }

        /** Whether a cell type is a distributed RAM or a shift register, whose address is read without a clock */
        private static boolean isMemory(EDIFCell type) {
            String t = CellTypes.primitiveType(type);
            return t.equals("CLB.dram") || t.equals("CLB.LUTRAM") || t.equals("CLB.SRL");
        }

        /** Whether an input of a distributed RAM or a shift register is written with its clock only */
        private static boolean isWriteInput(String port) {
            return port.equals("I") || port.equals("D") || port.equals("WE") || port.equals("CE")
                    || port.startsWith("DI") || port.startsWith("WADR");
        }
    }
}
