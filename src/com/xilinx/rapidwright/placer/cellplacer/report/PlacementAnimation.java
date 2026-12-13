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

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.xilinx.rapidwright.placer.cellplacer.db.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlacementNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.ResourceType;
import com.xilinx.rapidwright.placer.cellplacer.db.SliceFabric;

/**
 * Records a placement run and renders it as an animated GIF: one view of the
 * cells, in which the linear solve (LSS) and lookahead legalization (LAL) of
 * each iteration take turns, above the convergence of their wirelength.
 */
public final class PlacementAnimation implements PlacementListener {

    private static final int VIEW = 760;

    private static final int GAP = 16;

    private static final int TOP = 56;

    private static final int PLOT = 170;

    private static final int WIDTH = VIEW + 2 * GAP;

    private static final int HEIGHT = TOP + VIEW + PLOT + 2 * GAP;

    /** Every iteration is shown up to this one, later ones every few */
    private static final int EVERY_ITERATION_UNTIL = 10;

    private static final int LATER_STRIDE = 5;

    private static final Color BACKGROUND = Color.WHITE;

    private static final Color TEXT = new Color(30, 30, 30);

    private static final Color BORDER = new Color(190, 190, 190);

    private static final Color FIXED = new Color(150, 150, 150);

    private static final Color LUT = new Color(31, 119, 180);

    private static final Color FF = new Color(230, 110, 20);

    private static final Color LOWER = new Color(40, 140, 60);

    private static final Color UPPER = new Color(190, 40, 50);

    private PlacementNetlist netlist;

    private final List<Frame> frames = new ArrayList<>();

    /** {LSS, LAL} wirelength of every iteration */
    private final List<double[]> bounds = new ArrayList<>();

    private double lowerWirelength;

    @Override
    public void begin(PlacementNetlist placementNetlist, SliceFabric fabric) {
        netlist = placementNetlist;
        frames.clear();
        bounds.clear();
    }

    @Override
    public void accept(Stage stage, int step, double hpwl, double overflow, double[] x,
            double[] y) {
        boolean shown = step <= EVERY_ITERATION_UNTIL || step % LATER_STRIDE == 0;
        switch (stage) {
        case INITIAL:
            add("Initial quadratic placement, round " + step, x, y, hpwl, 15);
            break;
        case LOWER_BOUND:
            lowerWirelength = hpwl;
            if (shown) {
                add("Iteration " + step + ": linear solve (LSS)", x, y, hpwl, 25);
            }
            break;
        case UPPER_BOUND:
            bounds.add(new double[] {lowerWirelength, hpwl});
            if (shown) {
                add("Iteration " + step + ": lookahead legalization (LAL)", x, y, hpwl, 25);
            }
            break;
        default:
            break;
        }
    }

    @Override
    public void placed(String stage, CellPositions positions, double hpwl) {
        double[] x = new double[netlist.getNumMovable()];
        double[] y = new double[netlist.getNumMovable()];
        for (int v = 0; v < x.length; v++) {
            x[v] = positions.getX(v);
            y[v] = positions.getY(v);
        }
        add(stage, x, y, hpwl, 150);
    }

    public void write(Path path) {
        if (frames.isEmpty()) {
            throw new IllegalStateException("ERROR: No placement was recorded");
        }
        double[] view = view();
        IndexColorModel palette = palette();
        try (GifWriter gif = new GifWriter(path)) {
            for (int i = 0; i < frames.size(); i++) {
                int delay = i == frames.size() - 1 ? 400 : frames.get(i).delay;
                gif.add(render(frames.get(i), view, palette), delay);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("ERROR: Could not write " + path, e);
        }
    }

    private void add(String title, double[] x, double[] y, double hpwl, int delay) {
        frames.add(new Frame(String.format("%s: HPWL %.3e", title, hpwl), x, y, bounds.size(),
                delay));
    }

    /** The part of the device that the cells end up using: {xl, yl, xh, yh}. */
    private double[] view() {
        CellPositions initial = netlist.getInitialPositions();
        double[] view = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE,
                -Double.MAX_VALUE};
        for (int v = 0; v < netlist.getNumVertices(); v++) {
            include(view, initial.getX(v), initial.getY(v));
        }
        Frame last = frames.get(frames.size() - 1);
        for (int v = 0; v < last.x.length; v++) {
            include(view, last.x[v], last.y[v]);
        }
        view[2] += 1;
        view[3] += 1;
        return view;
    }

    private static void include(double[] view, double x, double y) {
        view[0] = Math.min(view[0], x);
        view[1] = Math.min(view[1], y);
        view[2] = Math.max(view[2], x);
        view[3] = Math.max(view[3], y);
    }

    private static IndexColorModel palette() {
        Color[] colors = {BACKGROUND, TEXT, BORDER, FIXED, LUT, FF, LOWER, UPPER};
        byte[] red = new byte[colors.length];
        byte[] green = new byte[colors.length];
        byte[] blue = new byte[colors.length];
        for (int i = 0; i < colors.length; i++) {
            red[i] = (byte) colors[i].getRed();
            green[i] = (byte) colors[i].getGreen();
            blue[i] = (byte) colors[i].getBlue();
        }
        return new IndexColorModel(3, colors.length, red, green, blue);
    }

    private BufferedImage render(Frame frame, double[] view, IndexColorModel palette) {
        BufferedImage image =
                new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, palette);
        Graphics2D g = image.createGraphics();
        g.setColor(BACKGROUND);
        g.fillRect(0, 0, WIDTH, HEIGHT);
        g.setColor(TEXT);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
        g.drawString(frame.title, GAP, 22);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        legend(g, LUT, "LUT", GAP);
        legend(g, FF, "FF", GAP + 60);
        legend(g, FIXED, "fixed", GAP + 110);
        cells(g, frame, view);
        plot(g, frame.iterations);
        g.dispose();
        return image;
    }

    private static void legend(Graphics2D g, Color color, String name, int left) {
        g.setColor(color);
        g.fillRect(left, TOP - 18, 10, 10);
        g.drawString(name, left + 14, TOP - 8);
    }

    private void cells(Graphics2D g, Frame frame, double[] view) {
        g.setColor(BORDER);
        g.drawRect(GAP, TOP, VIEW, VIEW);
        double sx = (VIEW - 4) / (view[2] - view[0]);
        double sy = (VIEW - 4) / (view[3] - view[1]);
        g.setColor(FIXED);
        CellPositions initial = netlist.getInitialPositions();
        for (int v = netlist.getNumMovable(); v < netlist.getNumVertices(); v++) {
            dot(g, initial.getX(v), initial.getY(v), view, sx, sy);
        }
        for (ResourceType type : ResourceType.values()) {
            g.setColor(type == ResourceType.LUT ? LUT : FF);
            for (int v = 0; v < frame.x.length; v++) {
                if (netlist.getType(v) == type) {
                    dot(g, frame.x[v], frame.y[v], view, sx, sy);
                }
            }
        }
    }

    private static void dot(Graphics2D g, double x, double y, double[] view, double sx,
            double sy) {
        g.fillRect(GAP + 1 + (int) ((x + 0.5 - view[0]) * sx),
                TOP + 1 + (int) ((y + 0.5 - view[1]) * sy), 2, 2);
    }

    /** Both bounds over the iterations done so far. */
    private void plot(Graphics2D g, int shown) {
        int top = TOP + VIEW + GAP;
        int left = GAP + 70;
        int width = WIDTH - left - GAP;
        int height = PLOT - 20;
        g.setColor(BORDER);
        g.drawRect(left, top, width, height);
        if (bounds.isEmpty()) {
            return;
        }
        double max = bounds.stream().mapToDouble(b -> b[1]).max().getAsDouble() * 1.05;
        double min = bounds.stream().mapToDouble(b -> b[0]).min().getAsDouble() * 0.9;
        g.setColor(TEXT);
        g.drawString(String.format("%.2e", max), GAP, top + 10);
        g.drawString(String.format("%.2e", min), GAP, top + height);
        g.drawString("HPWL", GAP, top + height / 2);
        g.drawString("iteration", left + width / 2, top + height + 16);
        g.setStroke(new BasicStroke(2));
        for (int series = 0; series < 2; series++) {
            g.setColor(series == 0 ? LOWER : UPPER);
            g.drawString(series == 0 ? "LSS" : "LAL", left + width - 40,
                    series == 0 ? top + 32 : top + 16);
            for (int i = 1; i < shown; i++) {
                int x0 = left + (i - 1) * width / Math.max(1, bounds.size() - 1);
                int x1 = left + i * width / Math.max(1, bounds.size() - 1);
                int y0 = top + (int) ((max - bounds.get(i - 1)[series]) / (max - min) * height);
                int y1 = top + (int) ((max - bounds.get(i)[series]) / (max - min) * height);
                g.drawLine(x0, y0, x1, y1);
            }
        }
    }

    private static final class Frame {

        private final String title;

        private final float[] x;

        private final float[] y;

        private final int iterations;

        private final int delay;

        Frame(String title, double[] x, double[] y, int iterations, int delay) {
            this.title = title;
            this.x = toFloats(x);
            this.y = toFloats(y);
            this.iterations = iterations;
            this.delay = delay;
        }

        private static float[] toFloats(double[] values) {
            float[] result = new float[values.length];
            for (int i = 0; i < values.length; i++) {
                result[i] = (float) values[i];
            }
            return result;
        }
    }
}
