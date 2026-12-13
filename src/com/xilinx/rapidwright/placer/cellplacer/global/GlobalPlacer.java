/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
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

package com.xilinx.rapidwright.placer.cellplacer.global;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import com.xilinx.rapidwright.placer.cellplacer.db.Fabric;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementDatabase;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementStage;
import com.xilinx.rapidwright.placer.cellplacer.db.Positions;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;

/**
 * Adapts {@link GlobalPlacementEngine} to an FPGA fabric. Each tile row with free slices is a
 * placement row whose sites are those slices (one row per lane), a cell is one
 * slice wide and occupies one BEL, and each resource type
 * is a cell group of its own.
 */
public final class GlobalPlacer implements PlacementStage {

    /** Cells and slices are one tile wide and high, so pins sit at the center */
    private static final double PIN_OFFSET = 0.5;

    /**
     * Width of a density bin in tile columns. A design fills a small part of the
     * device, so sizing bins from the cell count would make them far too coarse.
     */
    private static final int COLUMNS_PER_BIN = 10;

    private final GlobalPlacerOptions options;

    private final GlobalPlacerObserver observer;

    public GlobalPlacer(GlobalPlacerOptions options, GlobalPlacerObserver observer) {
        this.options = options;
        this.observer = observer;
    }

    /**
     * Fills at most 70% of the BELs, which routed shorter than denser settings on
     * the test designs. The engine's final refinement on a finer grid is off: bins
     * narrower than the spacing of slice columns have no capacity, so it threw
     * cells out of them and across the device.
     */
    public static GlobalPlacerOptions defaultOptions() {
        return new GlobalPlacerOptions().densityLimit(0.7).refinement(0, 1);
    }

    @Override
    public String getName() {
        return "Global placement";
    }

    @Override
    public boolean reportsOwnProgress() {
        return true;
    }

    @Override
    public Positions run(PlacementDatabase database) {
        database.setGlobalPositions(place(database.getNetlist(), database.getFabric()));
        return database.getGlobalPositions();
    }

    private Positions place(PlacementNetlist problem, Fabric fabric) {
        Positions initial = problem.getInitialPositions();
        EngineNetlist.Builder netlist = EngineNetlist.builder();
        double height = 1.0 / fabric.getLanes();
        for (int v = 0; v < problem.getNumVertices(); v++) {
            netlist.addVertex(initial.getX(v), initial.getY(v), problem.isMovable(v));
        }
        for (int e = 0; e < problem.getNumNets(); e++) {
            int[] cells = problem.getNet(e);
            double[] offsetX = new double[cells.length];
            double[] offsetY = new double[cells.length];
            Arrays.fill(offsetX, PIN_OFFSET);
            Arrays.fill(offsetY, PIN_OFFSET * height);
            netlist.addNet(cells, offsetX, offsetY, 1.0);
        }

        int n = problem.getNumMovable();
        double[] widths = new double[n];
        double[] heights = new double[n];
        double[] area = new double[n];
        Arrays.fill(widths, 1.0);
        Arrays.fill(heights, height);
        for (int v = 0; v < n; v++) {
            area[v] = height / ResourceType.BELS_PER_SLICE;
        }
        EngineDesign design = new EngineDesign(netlist.build(), widths, heights, area,
                new Box(0, 0, fabric.getColumns(), fabric.getRows()),
                createGroups(problem, fabric),
                Math.max(16, Math.min(fabric.getColumns() / COLUMNS_PER_BIN, 256)));
        double[][] result = new GlobalPlacementEngine(design, options, observer).place();

        double[] x = initial.copyX();
        double[] y = initial.copyY();
        System.arraycopy(result[0], 0, x, 0, n);
        System.arraycopy(result[1], 0, y, 0, n);
        return new Positions(x, y);
    }

    private List<CellGroup> createGroups(PlacementNetlist problem, Fabric fabric) {
        List<Row> rows = createRows(fabric);
        List<CellGroup> groups = new ArrayList<>();
        for (ResourceType type : ResourceType.values()) {
            int[] cells = IntStream.range(0, problem.getNumMovable())
                    .filter(v -> problem.getType(v) == type).toArray();
            if (cells.length > 0) {
                groups.add(new CellGroup(cells, rows, Collections.emptyList()));
            }
        }
        return groups;
    }

    /** Merges horizontally adjacent slice columns of each row into spans. */
    private static List<Row> createRows(Fabric fabric) {
        int lanes = fabric.getLanes();
        int[][] siteAt = fabric.createSiteGrid();
        List<Row> rows = new ArrayList<>();
        for (int row = 0; row < fabric.getRows() * lanes; row++) {
            List<double[]> spans = new ArrayList<>();
            for (int column = 0; column < siteAt.length; column++) {
                if (siteAt[column][row] < 0) {
                    continue;
                }
                int start = column;
                while (column + 1 < siteAt.length && siteAt[column + 1][row] >= 0) {
                    column++;
                }
                spans.add(new double[] {start, column + 1});
            }
            if (!spans.isEmpty()) {
                rows.add(new Row((double) row / lanes, 1.0 / lanes, 1.0, spans));
            }
        }
        return rows;
    }
}
