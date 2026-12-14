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


package com.xilinx.rapidwright.placer.cellplacer.global;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceDB.PlaceStage;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Box;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.CellGroup;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.GlobalPlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.global.GlobalPlaceData.Row;
import com.xilinx.rapidwright.placer.cellplacer.global.LinearSystemSolver.LinearSystemBuilder;
import com.xilinx.rapidwright.placer.cellplacer.report.PlaceListener;

/**
 * Global placement. {@link GlobalPlaceFlowMgr} alternates two steps: a lower
 * bound that minimizes wirelength ({@link LinearSystemBuilder} solved by
 * {@link LinearSystemSolver}), and an upper bound that removes overfilled
 * areas ({@link LookAheadLegalizer}, look-ahead legalization).
 * <p>
 * This class adapts the loop to an FPGA fabric. Each tile row with free slices is
 * a placement row whose sites are those slices (one row per lane), a cell is one
 * slice wide and occupies one BEL, and each resource type is a cell group of its
 * own.
 */
public final class GlobalPlacer implements PlaceStage {

    /** Cells and slices are one tile wide and high, so pins sit at the center */
    private static final double PIN_OFFSET = 0.5;

    private final GlobalPlaceOptions options;

    private final PlaceListener listener;

    public GlobalPlacer(GlobalPlaceOptions options, PlaceListener listener) {
        this.options = options;
        this.listener = listener;
    }

    @Override
    public CellPositions run(PlaceDB database) {
        database.setGlobalPositions(place(database.getNetlist(), database.getFabric()));
        return database.getGlobalPositions();
    }

    private CellPositions place(PlaceNetlist problem, SliceFabric fabric) {
        CellPositions initial = problem.getInitialPositions();
        GlobalPlaceNetlist.Builder netlist = GlobalPlaceNetlist.builder();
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
        GlobalPlaceData design = new GlobalPlaceData(netlist.build(), widths, heights, area,
                new Box(0, 0, fabric.getColumns(), fabric.getRows()),
                createGroups(problem, fabric),
                Math.max(16, Math.min(fabric.getColumns() / options.columnsPerBin, 256)));
        double[][] result = new GlobalPlaceFlowMgr(design, options, listener).place();

        double[] x = initial.copyX();
        double[] y = initial.copyY();
        System.arraycopy(result[0], 0, x, 0, n);
        System.arraycopy(result[1], 0, y, 0, n);
        return new CellPositions(x, y);
    }

    private List<CellGroup> createGroups(PlaceNetlist problem, SliceFabric fabric) {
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
    private static List<Row> createRows(SliceFabric fabric) {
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
