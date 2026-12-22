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



package com.xilinx.rapidwright.placer.cellplacer;

import java.nio.file.Paths;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB.PlaceStage;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.detail.DetailedPlaceOptions;
import com.xilinx.rapidwright.placer.cellplacer.detail.DetailedPlacer;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceOptions;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlacer;
import com.xilinx.rapidwright.placer.cellplacer.io.DesignAdapter;
import com.xilinx.rapidwright.placer.cellplacer.legalize.LegalizeOptions;
import com.xilinx.rapidwright.placer.cellplacer.legalize.Legalizer;
import com.xilinx.rapidwright.placer.cellplacer.report.FlowLog;
import com.xilinx.rapidwright.placer.cellplacer.report.FlowLog.ConsoleProgress;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceAnimation;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceListener;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceListener.Stage;

/**
 * Experimental placer for the LUTs and flip-flops of a placed UltraScale+ or
 * Versal design: reads the design, runs global placement, legalization and
 * detailed placement on one database, and writes the result back.
 *
 * Packing is not done yet: a slice gets at most one LUT and one flip-flop per
 * letter and one control set, so wirelength is longer than a packing placer's.
 * <p>
 * Only slices that hold nothing but LUTs and flip-flops are re-placed. The
 * output is not routed and timing is not considered.
 */
public final class CellPlacer {

    /**
     * For developing the placer only: set this environment variable to 1 to leave the
     * design unchanged and to write no DCP, which saves the slow routing of the sites.
     */
    public static final String RW_CELLPLACER_SKIP_WRITE = "RW_CELLPLACER_SKIP_WRITE";

    private final GlobalPlaceOptions globalOptions;

    private final LegalizeOptions legalizeOptions;

    private final DetailedPlaceOptions detailOptions;

    private final PlaceListener listener;

    public CellPlacer() {
        this((stage, step, hpwl, overflow, x, y) -> { });
    }

    /** @param listener Told of every global placement iteration and later stage */
    public CellPlacer(PlaceListener listener) {
        this(new GlobalPlaceOptions(), new LegalizeOptions(), new DetailedPlaceOptions(), listener);
    }

    public CellPlacer(GlobalPlaceOptions globalOptions, LegalizeOptions legalizeOptions,
            DetailedPlaceOptions detailOptions, PlaceListener listener) {
        this.globalOptions = Objects.requireNonNull(globalOptions);
        this.legalizeOptions = Objects.requireNonNull(legalizeOptions);
        this.detailOptions = Objects.requireNonNull(detailOptions);
        this.listener = Objects.requireNonNull(listener);
    }

    /** Re-places the design in place. All of its routing is removed. */
    public PlaceReport place(Design design) {
        FlowLog log = new FlowLog(listener);
        log.begin("load", "Loading the Placement Database");
        DesignAdapter adapter = new DesignAdapter(design);
        PlaceDB database = adapter.read();
        PlaceNetlist netlist = database.getNetlist();
        double input = netlist.getHPWL(netlist.getInitialPositions());
        listener.begin(netlist);
        listener.log("part " + design.getPartName());
        log.design(database);
        listener.log(String.format("HPWL of the input placement %.6e", input));
        log.end("load", input);

        log.begin("global", "Global Placement");
        log.options(globalOptions);
        double global = run(new GlobalPlacer(globalOptions, listener), database);
        log.end("global placement", global);

        log.begin("legalize", "Legalization");
        log.options(legalizeOptions);
        double legal = run(new Legalizer(legalizeOptions), database);
        report(Stage.LEGALIZED, legal, database);
        log.movement(netlist, database.getGlobalPositions(), database.getPlacedPositions());
        log.end("legalization", legal);

        log.begin("detail", "Detailed Placement");
        log.options(detailOptions);
        CellPositions legalized = database.getPlacedPositions();
        double detail = run(new DetailedPlacer(detailOptions, listener::log), database);
        report(Stage.DETAILED, detail, database);
        log.movement(netlist, legalized, database.getPlacedPositions());
        log.end("detailed placement", detail);

        if (!isWriteSkipped()) {
            log.begin("write", "Writing the Placement into the Design");
            adapter.write(database);
            listener.log("Wrote the placement into the design");
            log.end("write", Double.NaN);
        }
        log.summary();
        return new PlaceReport(netlist.getNumMovable(), input, global, legal, detail);
    }

    /** @return The wirelength once the stage is done */
    private static double run(PlaceStage stage, PlaceDB database) {
        return database.getNetlist().getHPWL(stage.run(database));
    }

    /** Tells the listener where a stage without iterations of its own put the cells. */
    private void report(Stage stage, double hpwl, PlaceDB database) {
        CellPositions positions = database.getPlacedPositions();
        int movable = database.getNetlist().getNumMovable();
        listener.update(stage, 0, hpwl, 0, Arrays.copyOf(positions.copyX(), movable),
                Arrays.copyOf(positions.copyY(), movable));
    }

    public static void main(String[] args) {
        List<String> options = new ArrayList<>(Arrays.asList(args));
        String gif = removeOption(options, "--gif");
        if (options.size() != 2) {
            System.out.println("USAGE: <placed input.dcp> <output.dcp> [--gif <file>]");
            return;
        }
        PlaceListener progress = new ConsoleProgress();
        PlaceAnimation animation = gif == null ? null : new PlaceAnimation();
        PlaceListener listener =
                animation == null ? progress : animation.andThen(progress);
        listener.beginStep("setup", "Cell Placer");
        listener.log("RapidWright cell placer, started " + ZonedDateTime.now()
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z")));
        listener.log(FlowLog.machine());
        listener.log("input " + options.get(0));
        listener.log("output "
                + (isWriteSkipped() ? "none, " + RW_CELLPLACER_SKIP_WRITE + " is set"
                        : options.get(1))
                + (gif == null ? "" : ", animation " + gif));
        Design design = Design.readCheckpoint(Paths.get(options.get(0)));
        new CellPlacer(listener).place(design);
        if (!isWriteSkipped()) {
            design.writeCheckpoint(options.get(1));
            listener.log("Wrote " + options.get(1));
        }
        if (animation != null) {
            animation.write(Paths.get(gif));
        }
    }

    private static boolean isWriteSkipped() {
        return "1".equals(System.getenv(RW_CELLPLACER_SKIP_WRITE));
    }

    private static String removeOption(List<String> options, String name) {
        int i = options.indexOf(name);
        if (i < 0 || i + 1 >= options.size()) {
            return null;
        }
        String value = options.remove(i + 1);
        options.remove(i);
        return value;
    }

    /** Summary of a placement run. Wirelengths are HPWL in tile units. */
    public static final class PlaceReport {

        private final int numMovableCells;

        private final double inputHPWL;

        private final double globalHPWL;

        private final double legalHPWL;

        private final double detailedHPWL;

        public PlaceReport(int numMovableCells, double inputHPWL, double globalHPWL,
                double legalHPWL,
                double detailedHPWL) {
            this.numMovableCells = numMovableCells;
            this.inputHPWL = inputHPWL;
            this.globalHPWL = globalHPWL;
            this.legalHPWL = legalHPWL;
            this.detailedHPWL = detailedHPWL;
        }

        public int getNumMovableCells() {
            return numMovableCells;
        }

        /** Wirelength of the incoming placement */
        public double getInputHPWL() {
            return inputHPWL;
        }

        public double getGlobalHPWL() {
            return globalHPWL;
        }

        public double getLegalHPWL() {
            return legalHPWL;
        }

        /** Wirelength of the result, after detailed placement */
        public double getDetailedHPWL() {
            return detailedHPWL;
        }

        @Override
        public String toString() {
            return String.format("%d cells placed, HPWL: input %.4e, global %.4e, legalized %.4e, "
                    + "detailed %.4e", numMovableCells, inputHPWL, globalHPWL, legalHPWL,
                    detailedHPWL);
        }
    }
}
