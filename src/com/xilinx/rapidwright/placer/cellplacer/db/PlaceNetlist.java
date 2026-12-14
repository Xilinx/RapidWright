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



package com.xilinx.rapidwright.placer.cellplacer.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import com.xilinx.rapidwright.design.Cell;

/**
 * Immutable placement hypergraph. Vertices [0, numMovable) are movable, the
 * rest are fixed anchors. Built with {@link Builder}.
 */
public final class PlaceNetlist {

    private final List<ResourceType> types;

    private final CellPositions initial;

    private final int[][] nets;

    private PlaceNetlist(List<ResourceType> types, CellPositions initial, int[][] nets) {
        this.types = types;
        this.initial = initial;
        this.nets = nets;
    }

    public static Builder builder() {
        return new Builder();
    }

    public int getNumMovable() {
        return types.size();
    }

    public int getNumVertices() {
        return initial.size();
    }

    public boolean isMovable(int vertex) {
        return vertex < types.size();
    }

    public ResourceType getType(int movableVertex) {
        return types.get(movableVertex);
    }

    public CellPositions getInitialPositions() {
        return initial;
    }

    public int getNumNets() {
        return nets.length;
    }

    /** @return The vertices of a net. Callers must not modify the array. */
    public int[] getNet(int net) {
        return nets[net];
    }

    /** Half-perimeter wirelength of all nets. */
    public double getHPWL(CellPositions positions) {
        double total = 0;
        for (int[] net : nets) {
            double minX = positions.getX(net[0]);
            double maxX = minX;
            double minY = positions.getY(net[0]);
            double maxY = minY;
            for (int v : net) {
                minX = Math.min(minX, positions.getX(v));
                maxX = Math.max(maxX, positions.getX(v));
                minY = Math.min(minY, positions.getY(v));
                maxY = Math.max(maxY, positions.getY(v));
            }
            total += maxX - minX + maxY - minY;
        }
        return total;
    }

    /** Collects vertices and connections. All movable vertices are added first. */
    public static final class Builder {

        private final List<ResourceType> types = new ArrayList<>();

        private final List<double[]> locations = new ArrayList<>();

        private final Map<String, List<Integer>> pins = new LinkedHashMap<>();

        private int maxFanout = Integer.MAX_VALUE;

        public int addMovable(ResourceType type, double x, double y) {
            if (types.size() != locations.size()) {
                throw new IllegalStateException("Movable vertices must precede fixed ones");
            }
            types.add(Objects.requireNonNull(type));
            return addFixed(x, y);
        }

        public int addFixed(double x, double y) {
            locations.add(new double[] {x, y});
            return locations.size() - 1;
        }

        public Builder connect(String net, int vertex) {
            pins.computeIfAbsent(net, k -> new ArrayList<>()).add(vertex);
            return this;
        }

        /** Nets wider than this (clocks, resets, constants) are ignored. */
        public Builder maxFanout(int fanout) {
            maxFanout = fanout;
            return this;
        }

        public PlaceNetlist build() {
            CellPositions initial = new CellPositions(
                    locations.stream().mapToDouble(p -> p[0]).toArray(),
                    locations.stream().mapToDouble(p -> p[1]).toArray());
            int[][] nets = pins.values().stream()
                    .map(list -> list.stream().mapToInt(Integer::intValue).sorted().distinct()
                            .toArray())
                    .filter(net -> net.length >= 2 && net.length <= maxFanout)
                    .toArray(int[][]::new);
            return new PlaceNetlist(new ArrayList<>(types), initial, nets);
        }
    }

    @Override
    public String toString() {
        return getNumMovable() + " movable, " + (getNumVertices() - getNumMovable()) + " fixed, "
                + nets.length + " nets";
    }

    /** Coordinates of every vertex of a problem, in tile column and row units. */
    public static final class CellPositions {

        private final double[] x;

        private final double[] y;

        public CellPositions(double[] x, double[] y) {
            this.x = x;
            this.y = y;
        }

        public int size() {
            return x.length;
        }

        public double getX(int vertex) {
            return x[vertex];
        }

        public double getY(int vertex) {
            return y[vertex];
        }

        /** @return A mutable copy of the columns */
        public double[] copyX() {
            return x.clone();
        }

        /** @return A mutable copy of the rows */
        public double[] copyY() {
            return y.clone();
        }
    }

    /**
     * Slice resources the placer can move. A slice has eight letters (A-H), and the
     * placer uses one BEL of each type per letter, so a BEL index is a letter.
     */
    public enum ResourceType {
        LUT("6LUT"),
        FF("FF");

        /** BELs of one type that the placer uses in a slice */
        public static final int BELS_PER_SLICE = 8;

        private final String belSuffix;

        ResourceType(String belSuffix) {
            this.belSuffix = belSuffix;
        }

        public String getBELName(int bel) {
            return (char) ('A' + bel) + belSuffix;
        }

        public static Optional<ResourceType> of(Cell cell) {
            String type = cell.getType();
            if (type.length() == 4 && type.startsWith("LUT")) {
                return Optional.of(LUT);
            }
            switch (type) {
            case "FDRE":
            case "FDSE":
            case "FDCE":
            case "FDPE":
                return Optional.of(FF);
            default:
                return Optional.empty();
            }
        }
    }
}
