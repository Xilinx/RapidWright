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
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;

import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.CellPositions;
import com.xilinx.rapidwright.placer.cellplacer.db.PlaceNetlist.ResourceType;

/**
 * Records a placement run and renders it as an animated GIF: one view of the
 * cells, in which the linear solve (LSS) and lookahead legalization (LAL) of
 * each iteration take turns, above the convergence of their wirelength.
 */
public final class PlaceAnimation implements PlaceListener {

    private static final int VIEW = 760;

    private static final int GAP = 16;

    private static final int TOP = 56;

    private static final int PLOT = 170;

    private static final int WIDTH = VIEW + 2 * GAP;

    private static final int HEIGHT = TOP + VIEW + PLOT + 2 * GAP;

    /** Images per recorded placement, the cells gliding from the one before */
    private static final int STEPS = 5;

    /** Delay of those images, in hundredths of a second */
    private static final int STEP_DELAY = 4;

    private static final Color BACKGROUND = Color.WHITE;

    private static final Color TEXT = new Color(30, 30, 30);

    private static final Color BORDER = new Color(190, 190, 190);

    private static final Color FIXED = new Color(150, 150, 150);

    private static final Color LUT = new Color(31, 119, 180);

    private static final Color FF = new Color(230, 110, 20);

    private static final Color LOWER = new Color(40, 140, 60);

    private static final Color UPPER = new Color(190, 40, 50);

    private PlaceNetlist netlist;

    private final List<Frame> frames = new ArrayList<>();

    /** {LSS, LAL} wirelength of every iteration */
    private final List<double[]> bounds = new ArrayList<>();

    private double lowerWirelength;

    @Override
    public void begin(PlaceNetlist placementNetlist) {
        netlist = placementNetlist;
        frames.clear();
        bounds.clear();
    }

    @Override
    public void update(Stage stage, int step, double hpwl, double overflow, double[] x,
            double[] y) {
        switch (stage) {
        case INITIAL:
            add("Initial quadratic placement, round " + step, x, y, hpwl, 15);
            break;
        case LOWER_BOUND:
            lowerWirelength = hpwl;
            // The curves reach this iteration once its upper bound follows
            add("Iteration " + step + ": linear solve (LSS)", x, y, hpwl, STEP_DELAY,
                    bounds.size() + 1);
            break;
        case UPPER_BOUND:
            bounds.add(new double[] {lowerWirelength, hpwl});
            break;
        case LEGALIZED:
            add("Legalized", x, y, hpwl, 150);
            break;
        case DETAILED:
            add("Detailed placement", x, y, hpwl, 150);
            break;
        default:
            break;
        }
    }

    public void write(Path path) {
        if (frames.isEmpty()) {
            throw new IllegalStateException("ERROR: No placement was recorded");
        }
        double[] view = view();
        IndexColorModel palette = palette();
        try (GifWriter gif = new GifWriter(path)) {
            for (int i = 0; i < frames.size(); i++) {
                Frame frame = frames.get(i);
                for (int k = 1; i > 0 && k < STEPS; k++) {
                    Frame between = frame.between(frames.get(i - 1), (float) k / STEPS);
                    gif.add(render(between, view, palette), STEP_DELAY);
                }
                int delay = i == frames.size() - 1 ? 400 : frame.delay;
                gif.add(render(frame, view, palette), delay);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("ERROR: Could not write " + path, e);
        }
    }

    private void add(String title, double[] x, double[] y, double hpwl, int delay) {
        add(title, x, y, hpwl, delay, bounds.size());
    }

    /** @param iterations How many iterations the curves show with this placement */
    private void add(String title, double[] x, double[] y, double hpwl, int delay,
            int iterations) {
        frames.add(new Frame(String.format("%s: HPWL %.3e", title, hpwl), x, y, iterations,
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
            for (int i = 1; i < Math.min(shown, bounds.size()); i++) {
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
            this(title, toFloats(x), toFloats(y), iterations, delay);
        }

        private Frame(String title, float[] x, float[] y, int iterations, int delay) {
            this.title = title;
            this.x = x;
            this.y = y;
            this.iterations = iterations;
            this.delay = delay;
        }

        /** @return This frame with the cells part of the way from the previous one */
        Frame between(Frame previous, float part) {
            return new Frame(title, mix(previous.x, x, part), mix(previous.y, y, part),
                    iterations, delay);
        }

        private static float[] mix(float[] from, float[] to, float part) {
            float[] result = new float[to.length];
            for (int i = 0; i < to.length; i++) {
                result[i] = from[i] + part * (to[i] - from[i]);
            }
            return result;
        }

        private static float[] toFloats(double[] values) {
            float[] result = new float[values.length];
            for (int i = 0; i < values.length; i++) {
                result[i] = (float) values[i];
            }
            return result;
        }
    }

    /** Writes a looping animated GIF, one frame at a time. */
    static final class GifWriter implements AutoCloseable {

        private final OutputStream file;

        private final ImageOutputStream stream;

        private final ImageWriter writer;

        private boolean first = true;

        GifWriter(Path path) throws IOException {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersBySuffix("gif");
            writer = writers.next();
            file = Files.newOutputStream(path);
            stream = ImageIO.createImageOutputStream(file);
            writer.setOutput(stream);
            writer.prepareWriteSequence(null);
        }

        /**
         * @param frame An indexed image whose palette size is a power of two
         * @param delay Time to show the frame, in hundredths of a second
         */
        void add(BufferedImage frame, int delay) throws IOException {
            IIOMetadata metadata = writer.getDefaultImageMetadata(
                    ImageTypeSpecifier.createFromRenderedImage(frame), null);
            String format = metadata.getNativeMetadataFormatName();
            IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);
            IIOMetadataNode control = child(root, "GraphicControlExtension");
            control.setAttribute("disposalMethod", "none");
            control.setAttribute("userInputFlag", "FALSE");
            control.setAttribute("transparentColorFlag", "FALSE");
            control.setAttribute("delayTime", Integer.toString(delay));
            control.setAttribute("transparentColorIndex", "0");
            if (first) {
                IIOMetadataNode loop = new IIOMetadataNode("ApplicationExtension");
                loop.setAttribute("applicationID", "NETSCAPE");
                loop.setAttribute("authenticationCode", "2.0");
                loop.setUserObject(new byte[] {1, 0, 0});
                child(root, "ApplicationExtensions").appendChild(loop);
                first = false;
            }
            // The writer would otherwise store its default palette, not that of the frame
            IndexColorModel colors = (IndexColorModel) frame.getColorModel();
            IIOMetadataNode table = child(root, "LocalColorTable");
            while (table.hasChildNodes()) {
                table.removeChild(table.getFirstChild());
            }
            table.setAttribute("sizeOfLocalColorTable", Integer.toString(colors.getMapSize()));
            table.setAttribute("sortFlag", "FALSE");
            for (int i = 0; i < colors.getMapSize(); i++) {
                IIOMetadataNode entry = new IIOMetadataNode("ColorTableEntry");
                entry.setAttribute("index", Integer.toString(i));
                entry.setAttribute("red", Integer.toString(colors.getRed(i)));
                entry.setAttribute("green", Integer.toString(colors.getGreen(i)));
                entry.setAttribute("blue", Integer.toString(colors.getBlue(i)));
                table.appendChild(entry);
            }
            metadata.setFromTree(format, root);
            writer.writeToSequence(new IIOImage(frame, null, metadata), null);
        }

        private static IIOMetadataNode child(IIOMetadataNode parent, String name) {
            for (int i = 0; i < parent.getLength(); i++) {
                if (parent.item(i).getNodeName().equals(name)) {
                    return (IIOMetadataNode) parent.item(i);
                }
            }
            IIOMetadataNode node = new IIOMetadataNode(name);
            parent.appendChild(node);
            return node;
        }

        @Override
        public void close() throws IOException {
            writer.endWriteSequence();
            writer.dispose();
            stream.close();
            file.close();
        }
    }
}
