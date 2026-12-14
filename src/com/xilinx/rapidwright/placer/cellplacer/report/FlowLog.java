/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Coherent Ho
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



package com.xilinx.rapidwright.placer.cellplacer.report;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.sun.management.OperatingSystemMXBean;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.util.MessageGenerator;
import com.xilinx.rapidwright.util.ParallelismTools;

/**
 * Writes what the placement flow did to the listener: the design, the options,
 * how far each stage moved the cells and, at the end, the wirelength and time of
 * every step.
 */
public final class FlowLog {

    /** A finished step of the flow */
    private static final class Step {

        private final String name;

        private final double hpwl;

        private final double wall;

        private final double cpu;

        Step(String name, double hpwl, double wall, double cpu) {
            this.name = name;
            this.hpwl = hpwl;
            this.wall = wall;
            this.cpu = cpu;
        }
    }

    private static final int OPTIONS_LINE = 90;

    private final PlaceListener listener;

    private final List<Step> steps = new ArrayList<>();

    private long wallStart;

    private long cpuStart;

    public FlowLog(PlaceListener listener) {
        this.listener = listener;
    }

    private static long cpuTime() {
        return ((OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getProcessCpuTime();
    }

    public void begin(String step, String title) {
        listener.beginStep(step, title);
        wallStart = System.nanoTime();
        cpuStart = cpuTime();
    }

    /** @param hpwl Wirelength the step ends with, or NaN if it places nothing */
    public void end(String name, double hpwl) {
        Step step = new Step(name, hpwl, (System.nanoTime() - wallStart) / 1e9,
                (cpuTime() - cpuStart) / 1e9);
        steps.add(step);
        listener.log(String.format("finished in %.3fs wall, %.3fs cpu, %.1f cores busy",
                step.wall, step.cpu, busy(step.wall, step.cpu)));
    }

    /** @return How many cores worked at once on average, garbage collection included */
    private static double busy(double wall, double cpu) {
        return cpu / Math.max(wall, 1e-9);
    }

    /** @return The machine the placer runs on */
    public static String machine() {
        Runtime runtime = Runtime.getRuntime();
        String threads = ParallelismTools.getParallel()
                ? ParallelismTools.maxParallelism() + " placer threads"
                : "parallel processing off (RW_PARALLEL)";
        return String.format("%s, Java %s, %d cores, %s, %.1f GiB maximum heap",
                System.getProperty("os.name"), System.getProperty("java.version"),
                runtime.availableProcessors(), threads, runtime.maxMemory() / 0x1p30);
    }

    /** Lists the public fields of an options object, a few to a line. */
    public void options(Object options) {
        StringBuilder line = new StringBuilder("options:");
        for (Field field : options.getClass().getFields()) {
            if (Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            String option;
            try {
                option = " " + field.getName() + "=" + field.get(options);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
            if (line.length() + option.length() > OPTIONS_LINE) {
                listener.log(line.toString());
                line = new StringBuilder("        ");
            }
            line.append(option);
        }
        listener.log(line.toString());
    }

    /** Describes what there is to place, and how full the slices will be. */
    public void design(PlaceDB database) {
        PlaceNetlist netlist = database.getNetlist();
        int movable = netlist.getNumMovable();
        int[] flipFlops = IntStream.range(0, movable)
                .filter(cell -> netlist.getType(cell) == ResourceType.FF)
                .toArray();
        int[] sizes = IntStream.of(flipFlops)
                .map(database.getRules()::getControlSet)
                .boxed()
                .collect(Collectors.toMap(set -> set, set -> 1, Integer::sum))
                .values().stream().mapToInt(Integer::intValue).toArray();
        int luts = movable - flipFlops.length;
        long pins = 0;
        int largest = 0;
        for (int net = 0; net < netlist.getNumNets(); net++) {
            pins += netlist.getNet(net).length;
            largest = Math.max(largest, netlist.getNet(net).length);
        }
        int slices = database.getFabric().getSites().size();
        double bels = (double) slices * ResourceType.BELS_PER_SLICE;
        int perSlice = ResourceType.BELS_PER_SLICE;
        int controlSetSlices = IntStream.of(sizes).map(n -> (n + perSlice - 1) / perSlice).sum();

        listener.log(new LogTable("measure", "value")
                .add("cells to place", movable)
                .add("LUTs / flip-flops", luts + " / " + flipFlops.length)
                .add("control sets", sizes.length)
                .add("fixed cells", netlist.getNumVertices() - movable)
                .add("nets / pins", netlist.getNumNets() + " / " + pins)
                .add("pins per net (mean / max)", String.format("%.2f / %d",
                        (double) pins / Math.max(1, netlist.getNumNets()), largest))
                .add("free slices", slices)
                .add("LUT BELs used", percent(luts / bels))
                .add("flip-flop BELs used", percent(flipFlops.length / bels))
                .add("slices needed by control sets", percent((double) controlSetSlices / slices))
                .toString());
    }

    private static String percent(double fraction) {
        return String.format("%.1f%%", 100 * fraction);
    }

    /** How far a stage moved the cells from where the one before had them */
    public void movement(PlaceNetlist netlist, CellPositions from, CellPositions to) {
        double total = 0;
        double largest = 0;
        for (int cell = 0; cell < netlist.getNumMovable(); cell++) {
            double distance = Math.abs(to.getX(cell) - from.getX(cell))
                    + Math.abs(to.getY(cell) - from.getY(cell));
            total += distance;
            largest = Math.max(largest, distance);
        }
        listener.log(String.format("cells moved %.2f tiles on average, %.0f at most; HPWL %.6e",
                total / Math.max(1, netlist.getNumMovable()), largest, netlist.getHPWL(to)));
    }

    private static String change(double before, double after) {
        return String.format("%+.2f%%", 100 * (after - before) / before);
    }

    /** The time of every step, and the wirelength after those that place. */
    public void summary() {
        listener.beginStep("summary", "Placement Summary");
        LogTable table = new LogTable("stage", "HPWL", "change", "wall", "cpu",
                "cores busy");
        double wall = 0;
        double cpu = 0;
        double previous = Double.NaN;
        for (Step step : steps) {
            boolean places = !Double.isNaN(step.hpwl);
            table.add(step.name, places ? String.format("%.6e", step.hpwl) : "",
                    places && !Double.isNaN(previous) ? change(previous, step.hpwl) : "",
                    String.format("%.3fs", step.wall), String.format("%.3fs", step.cpu),
                    String.format("%.1f", busy(step.wall, step.cpu)));
            previous = places ? step.hpwl : previous;
            wall += step.wall;
            cpu += step.cpu;
        }
        table.add("total", "", "", String.format("%.3fs", wall), String.format("%.3fs", cpu),
                String.format("%.1f", busy(wall, cpu)));
        listener.log(table.toString());
        long peak = ManagementFactory.getMemoryPoolMXBeans().stream()
                .map(MemoryPoolMXBean::getPeakUsage).mapToLong(usage -> usage.getUsed()).sum();
        listener.log(String.format("Placement completed successfully! %.3fs wall, %.3fs cpu, "
                + "peak memory %.0f MiB", wall, cpu, peak / 0x1p20));
    }

    /**
     * An ASCII table for the log, either complete or printed row by row: then the
     * columns are as wide as their headers, or as wide as asked for.
     */
    public static final class LogTable {

        private final String[] header;

        private final int[] widths;

        private final List<String[]> rows = new ArrayList<>();

        public LogTable(String... header) {
            this.header = header;
            widths = new int[header.length];
            widen(header);
        }

        /** Makes every column at least this wide, for rows that come later. */
        public LogTable minWidth(int width) {
            for (int i = 0; i < widths.length; i++) {
                widths[i] = Math.max(widths[i], width);
            }
            return this;
        }

        public LogTable add(Object... cells) {
            String[] row = new String[cells.length];
            for (int i = 0; i < cells.length; i++) {
                row[i] = String.valueOf(cells[i]);
            }
            widen(row);
            rows.add(row);
            return this;
        }

        private void widen(String[] cells) {
            for (int i = 0; i < cells.length; i++) {
                widths[i] = Math.max(widths[i], cells[i].length());
            }
        }

        /** @return The line between the parts of the table */
        public String rule() {
            StringBuilder line = new StringBuilder("+");
            for (int width : widths) {
                for (int i = 0; i < width + 2; i++) {
                    line.append('-');
                }
                line.append('+');
            }
            return line.toString();
        }

        /** @return The column names between two rules */
        public String header() {
            return rule() + "\n" + row((Object[]) header) + "\n" + rule();
        }

        /** @return One line of the table, numbers aligned to the right */
        public String row(Object... cells) {
            StringBuilder line = new StringBuilder("|");
            for (int i = 0; i < cells.length; i++) {
                String cell = String.valueOf(cells[i]);
                boolean number = cell.matches("[+-]?[0-9][0-9.eE+%x-]*s?");
                String left = " %-" + widths[i] + "s |";
                line.append(String.format(number ? " %" + widths[i] + "s |" : left, cell));
            }
            return line.toString();
        }

        @Override
        public String toString() {
            StringBuilder table = new StringBuilder(header());
            for (String[] row : rows) {
                table.append('\n').append(row((Object[]) row));
            }
            return table.append('\n').append(rule()).toString();
        }
    }

    /**
     * Prints the log of a placement run: a RapidWright header for every step, whose
     * name then prefixes its lines. Tables are printed as they are.
     */
    public static final class ConsoleProgress implements PlaceListener {

        private String step = "placer";

        @Override
        public void beginStep(String name, String title) {
            step = name;
            MessageGenerator.printHeader(title);
        }

        @Override
        public void log(String line) {
            boolean table = line.startsWith("+") || line.startsWith("|");
            System.out.println(table ? line : "[" + step + "] " + line);
        }

        /** The console shows the log only; snapshots are for drawing */
        @Override
        public void update(Stage stage, int step, double hpwl, double overflow, double[] x,
                double[] y) {
        }
    }
}
