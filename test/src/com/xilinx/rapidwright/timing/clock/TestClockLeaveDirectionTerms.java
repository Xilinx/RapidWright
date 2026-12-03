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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.device.Wire;
import com.xilinx.rapidwright.timing.clock.ClockData.Term;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Tests the leave terms of the clock node classes for the direction of the tap and the end a node is entered at
 * ({@link Term#TAP_Y_DOWN}, {@link Term#ENTER_HIGH}, {@link Term#TAP_Y_DOWN_LEN}, {@link Term#ENTER_HIGH_LEN}), that
 * clock data without them times every edge as before, and that the multiplexer term of a reversed PIP looks at the
 * node the PIP enters in the direction of the route.
 */
public class TestClockLeaveDirectionTerms {

    private static final String[] KEYS = {"tapYDown", "enterHigh", "tapYDownLen", "enterHighLen"};

    private static final float TAP_Y = 1.25f;
    private static final float TAP_Y_DOWN = -0.5f;
    private static final float ENTER_HIGH = 30f;
    private static final float TAP_Y_DOWN_LEN = 0.004f;
    private static final float ENTER_HIGH_LEN = -0.125f;

    /** The terms of the parameters, read back, at a corner */
    private static float term(ClockDelayParams p, String cls, Corner c, Term t) {
        return p.getClassTerm(p.getClassIndex(cls), c.ordinal(), t);
    }

    @Test
    public void testLeaveDelayOfTheTerms() {
        ClockDelayParams p = new ClockDelayParams();
        p.setClassTerm("L", Corner.SLOW_MAX, Term.TAP_Y, TAP_Y);
        p.setClassTerm("L", Corner.SLOW_MAX, Term.TAP_X, 2f);
        p.setClassTerm("L", Corner.SLOW_MAX, Term.TAP_Y_DOWN, TAP_Y_DOWN);
        p.setClassTerm("L", Corner.SLOW_MAX, Term.ENTER_HIGH, ENTER_HIGH);
        p.setClassTerm("L", Corner.SLOW_MAX, Term.TAP_Y_DOWN_LEN, TAP_Y_DOWN_LEN);
        p.setClassTerm("L", Corner.SLOW_MAX, Term.ENTER_HIGH_LEN, ENTER_HIGH_LEN);
        p.setClassTerm("D", Corner.FAST_MIN, Term.TAP_Y_DOWN, TAP_Y_DOWN);
        p.setClassTerm("T", Corner.SLOW_MIN, Term.TAP_Y, TAP_Y);
        p.setRouteScale(Corner.SLOW_MAX, 1.5f);
        int l = p.getClassIndex("L");
        int d = p.getClassIndex("D");
        int t = p.getClassIndex("T");
        int sm = Corner.SLOW_MAX.ordinal();
        int len = 96;
        // Up, entered low: the tap terms only, as the leave delay without direction
        Assertions.assertEquals(1.5f * (2f * 3 + TAP_Y * 10), p.getLeaveDelay(l, sm, 3, 10, false, len), 1e-3f);
        Assertions.assertEquals(p.getLeaveDelay(l, sm, 3, 10), p.getLeaveDelay(l, sm, 3, 10, false, len), 0f);
        // Down: the down terms on |dy|
        Assertions.assertEquals(1.5f * (2f * 3 + TAP_Y * 10 + (TAP_Y_DOWN + TAP_Y_DOWN_LEN * len) * 10),
                p.getLeaveDelay(l, sm, 3, -10, false, len), 1e-3f);
        // Entered at the highest tile, up, down and at tap 0
        Assertions.assertEquals(1.5f * (TAP_Y * 10 + ENTER_HIGH + ENTER_HIGH_LEN * len),
                p.getLeaveDelay(l, sm, 0, 10, true, len), 1e-3f);
        Assertions.assertEquals(1.5f * (TAP_Y * 10 + (TAP_Y_DOWN + TAP_Y_DOWN_LEN * len) * 10 + ENTER_HIGH
                + ENTER_HIGH_LEN * len), p.getLeaveDelay(l, sm, 0, -10, true, len), 1e-3f);
        Assertions.assertEquals(1.5f * (ENTER_HIGH + ENTER_HIGH_LEN * len), p.getLeaveDelay(l, sm, 0, 0, true, len),
                1e-3f);
        // The length scales only the two length terms
        Assertions.assertEquals(1.5f * (TAP_Y * 10 + TAP_Y_DOWN * 10 + ENTER_HIGH),
                p.getLeaveDelay(l, sm, 0, -10, true, 0), 1e-3f);
        // Other corners have none of the terms
        Assertions.assertEquals(0f, p.getLeaveDelay(l, Corner.FAST_MAX.ordinal(), 3, -10, true, len), 0f);
        // What the classes depend on
        Assertions.assertTrue(p.dependsOnDirection(l));
        Assertions.assertTrue(p.dependsOnEntryEnd(l));
        Assertions.assertTrue(p.dependsOnLengthWhenLeft(l));
        Assertions.assertTrue(p.dependsOnDirection(d));
        Assertions.assertFalse(p.dependsOnEntryEnd(d));
        Assertions.assertFalse(p.dependsOnLengthWhenLeft(d));
        Assertions.assertFalse(p.dependsOnLeave(d));
        Assertions.assertFalse(p.dependsOnDirection(t));
        Assertions.assertTrue(p.dependsOnLeave(t));
        Assertions.assertEquals(TAP_Y * 7, p.getLeaveDelay(t, Corner.SLOW_MIN.ordinal(), 0, -7, true, len), 1e-3f);
        // What a class depends on follows the terms set and the classes added after it was first asked for
        p.setClassTerm("T", Corner.FAST_MAX, Term.ENTER_HIGH_LEN, ENTER_HIGH_LEN);
        Assertions.assertTrue(p.dependsOnDirection(t));
        Assertions.assertTrue(p.dependsOnEntryEnd(t));
        Assertions.assertTrue(p.dependsOnLengthWhenLeft(t));
        Assertions.assertFalse(p.dependsOnEntryEnd(d));
        int added = p.addClass("N");
        Assertions.assertFalse(p.dependsOnDirection(added));
        Assertions.assertFalse(p.dependsOnLeave(added));
        p.setClassTerm("T", Corner.FAST_MAX, Term.ENTER_HIGH_LEN, 0f);
        Assertions.assertFalse(p.dependsOnDirection(t));
        Assertions.assertTrue(p.dependsOnLeave(t));
    }

    /**
     * A clock data tree with the multiplexer class CLK_GCLK_MUX and a class per other global intent (CLK_{K}); the
     * class lineClass has a base delay, a tap Y term and the four terms of the tap direction and entry end; the
     * classes intoMuxClasses have an intoMux term, 18 ps for the multiplexer class and -34 ps for the others.
     */
    private static Map<String, Object> tree(String lineClass, String... intoMuxClasses) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("family", "versal_gen1");
        t.put("version", 2.0);
        t.put("speedRef", "2MP");
        t.put("clockClasses", new ArrayList<>(Arrays.asList("CLK_GCLK_MUX", lineClass)));
        List<Object> rules = new ArrayList<>();
        rules.add(map("intent", "^NODE_GLOBAL_", "wire", "CMT_MUX", "class", "CLK_{K}_MUX"));
        rules.add(map("intent", "^NODE_GLOBAL_", "wire", ".", "class", "CLK_{K}"));
        t.put("classRules", rules);
        Map<String, Object> corners = new LinkedHashMap<>();
        for (Corner c : Corner.values()) {
            Map<String, Object> cc = new LinkedHashMap<>();
            cc.put("base", map("CLK_GCLK_MUX", 35.0, lineClass, 72.0));
            cc.put("tapY", map(lineClass, (double) TAP_Y));
            cc.put("tapYDown", map(lineClass, (double) TAP_Y_DOWN));
            cc.put("enterHigh", map(lineClass, (double) ENTER_HIGH));
            cc.put("tapYDownLen", map(lineClass, (double) TAP_Y_DOWN_LEN));
            cc.put("enterHighLen", map(lineClass, (double) ENTER_HIGH_LEN));
            if (intoMuxClasses.length > 0) {
                Map<String, Object> m = new LinkedHashMap<>();
                for (String k : intoMuxClasses) {
                    m.put(k, k.equals("CLK_GCLK_MUX") ? 18.0 : -34.0);
                }
                cc.put("intoMux", m);
            }
            corners.put(c.name(), cc);
        }
        t.put("clockCorners", corners);
        return t;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    @Test
    public void testTermsReadFromData() {
        ClockDelayParams p = ClockData.fromTree(tree("CLK_VDISTR_LVL21"), "2MP", "test").getParams();
        for (Corner c : Corner.values()) {
            Assertions.assertEquals(TAP_Y_DOWN, term(p, "CLK_VDISTR_LVL21", c, Term.TAP_Y_DOWN), 0f);
            Assertions.assertEquals(ENTER_HIGH, term(p, "CLK_VDISTR_LVL21", c, Term.ENTER_HIGH), 0f);
            Assertions.assertEquals(TAP_Y_DOWN_LEN, term(p, "CLK_VDISTR_LVL21", c, Term.TAP_Y_DOWN_LEN), 0f);
            Assertions.assertEquals(ENTER_HIGH_LEN, term(p, "CLK_VDISTR_LVL21", c, Term.ENTER_HIGH_LEN), 0f);
            Assertions.assertEquals(0f, term(p, "CLK_GCLK_MUX", c, Term.TAP_Y_DOWN), 0f);
        }
        Assertions.assertTrue(p.dependsOnDirection(p.getClassIndex("CLK_VDISTR_LVL21")));
        Assertions.assertFalse(p.dependsOnDirection(p.getClassIndex("CLK_GCLK_MUX")));
    }

    /** A deep copy of a data tree without the keys of the four terms (none in data that has no such term) */
    @SuppressWarnings("unchecked")
    private static Object withoutKeys(Object o) {
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                if (!Arrays.asList(KEYS).contains(e.getKey())) {
                    m.put(e.getKey(), withoutKeys(e.getValue()));
                }
            }
            return m;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<Object>) o) {
                l.add(withoutKeys(x));
            }
            return l;
        }
        return o;
    }

    /** The PIPs of a device's tiles whose type names contain CLK, up to a number of PIPs */
    private static List<PIP> clockPips(Device device, int max) {
        List<PIP> pips = new ArrayList<>();
        for (Tile tile : device.getAllTiles()) {
            if (!tile.getTileTypeEnum().name().contains("CLK")) continue;
            for (PIP pip : tile.getPIPs()) {
                if (pips.size() >= max) return pips;
                pips.add(pip);
            }
        }
        return pips;
    }

    /**
     * Clock data without the four terms times every edge as before: on clock PIPs of a device, the delay of the way a
     * node is left, given the direction of the tap and the end it is entered at, is its tap terms on |dy|, its intoMux
     * term and its delay tap, whichever the direction and end. The shipped data of each family is used with any of
     * the four terms removed.
     */
    @ParameterizedTest
    @CsvSource({
            "ultrascaleplus,2,xcau10p",
            "ultrascaleplus,1L,xcau10p",
            "versal_gen1,2MP,xcvc1902",
            "versal_gen1,1LP,xcvc1902",
            "versal_gen2,2MP,xc2ve3358",
            "versal_gen2,1LXP,xc2ve3358"
    })
    @SuppressWarnings("unchecked")
    public void testDataWithoutTermsUnchanged(String family, String grade, String deviceName) {
        Map<String, Object> tree = (Map<String, Object>) withoutKeys(ClockData.getTree(family));
        ClockData d = ClockData.fromTree(tree, grade, "test");
        ClockDelayParams p = d.getParams();
        for (int k = 0; k < p.getClassNames().size(); k++) {
            Assertions.assertFalse(p.dependsOnDirection(k), p.getClassNames().get(k));
        }
        ClockNodeDelayModel model = d.createNodeDelayModel();
        Device device = Device.getDevice(deviceName);
        float[] leave = new float[ClockDelayParams.NUM_CORNERS];
        float[] before = new float[ClockDelayParams.NUM_CORNERS];
        int edges = 0;
        for (PIP pip : clockPips(device, 200_000)) {
            Node from = pip.getStartNode();
            Node to = pip.getEndNode();
            if (from == null || to == null) continue;
            int cls = model.getClassIndex(from);
            if (cls < 0) continue;
            Assertions.assertFalse(model.isEnteredAtHighEnd(from, pip.getTile()));
            int dx = Math.abs(pip.getTile().getTileXCoordinate() - from.getTile().getTileXCoordinate());
            int dy = pip.getTile().getTileYCoordinate() - from.getTile().getTileYCoordinate();
            model.getLeaveDelays(from, dx, Math.abs(dy), pip, before);
            int table = p.getDelayTapTable(from.getWireName());
            int toCls = model.getClassIndex(to);
            boolean intoMux = toCls >= 0 && p.isMuxClass(toCls);
            for (int signedDy : new int[]{dy, -dy}) {
                for (boolean high : new boolean[]{false, true}) {
                    model.getLeaveDelays(from, dx, signedDy, high, pip, leave);
                    for (int c = 0; c < leave.length; c++) {
                        float expected = (p.dependsOnLeave(cls) ? p.getLeaveDelay(cls, c, dx, Math.abs(dy)) : 0f)
                                + (intoMux ? p.getIntoMuxDelay(cls, c) : 0f)
                                + (pip.getDelayIndex() > 0 && table >= 0
                                    ? p.getDelayTapDelay(table, c, pip.getDelayIndex()) : 0f);
                        Assertions.assertEquals(expected, leave[c], 0f, from + " -> " + to);
                        Assertions.assertEquals(before[c], leave[c], 0f, from + " -> " + to);
                    }
                }
            }
            edges++;
        }
        Assertions.assertTrue(edges > 0, "no clock edge sampled on " + deviceName);
    }

    /** The lowest and highest tile Y coordinates of a node's wires */
    private static int[] yRange(Node node) {
        int y0 = Integer.MAX_VALUE;
        int y1 = Integer.MIN_VALUE;
        for (Wire w : node.getAllWiresInNode()) {
            y0 = Math.min(y0, w.getTile().getTileYCoordinate());
            y1 = Math.max(y1, w.getTile().getTileYCoordinate());
        }
        return new int[]{y0, y1};
    }

    /**
     * The entry end and the tap direction on the lines between the first two levels of the vertical clock
     * distribution of a device: a line is entered at its highest tile only when the PIP entering it is in that tile;
     * lines are entered both at their highest and at their lowest tile; and on a route of an entering and a leaving
     * PIP, the delay the line adds by the way it is left is that of its class's terms with the signed tap between the
     * two PIPs, the entry end and the line's length.
     */
    @Test
    public void testEntryEndAndDirectionOnLineNodes() {
        Device device = Device.getDevice("xcvp1202");
        String lineClass = "CLK_VDISTR_LVL21";
        ClockNodeDelayModel model = ClockData.fromTree(tree(lineClass), "2MP", "test").createNodeDelayModel();
        int cls = model.getParams().getClassIndex(lineClass);
        Map<TileTypeEnum, Boolean> scan = new HashMap<>();
        Set<Node> seen = new HashSet<>();
        float[] own = new float[ClockDelayParams.NUM_CORNERS];
        float[] got = new float[ClockDelayParams.NUM_CORNERS];
        int lines = 0;
        int enteredHigh = 0;
        int enteredLow = 0;
        int down = 0;
        int up = 0;
        int routes = 0;
        for (Tile tile : device.getAllTiles()) {
            Boolean s = scan.get(tile.getTileTypeEnum());
            if (s == null) {
                s = false;
                for (int w = 0; w < tile.getWireCount() && !s; w++) {
                    s = tile.getWireIntentCode(w) == IntentCode.NODE_GLOBAL_VDISTR_LVL21;
                }
                scan.put(tile.getTileTypeEnum(), s);
            }
            if (!s) continue;
            for (int w = 0; w < tile.getWireCount(); w++) {
                if (tile.getWireIntentCode(w) != IntentCode.NODE_GLOBAL_VDISTR_LVL21) continue;
                Node line = Node.getNode(tile, w);
                if (line == null || !line.getTile().equals(tile) || line.getWireIndex() != w || !seen.add(line)) {
                    continue;
                }
                Assertions.assertEquals(cls, model.getClassIndex(line), line.toString());
                int[] y = yRange(line);
                int length = ClockNodeDelayModel.getSpan(line)[0];
                lines++;
                for (PIP in : line.getAllUphillPIPs()) {
                    if (!line.equals(in.getEndNode())) continue;
                    int yIn = in.getTile().getTileYCoordinate();
                    boolean high = model.isEnteredAtHighEnd(line, in.getTile());
                    Assertions.assertEquals(y[0] < y[1] && yIn == y[1], high, in.toString());
                    if (high) {
                        enteredHigh++;
                    } else if (yIn == y[0]) {
                        enteredLow++;
                    }
                    if (lines > 20) continue;
                    for (PIP out : line.getAllDownhillPIPs()) {
                        Node child = out.getEndNode();
                        if (!line.equals(out.getStartNode()) || child == null || child.equals(in.getStartNode())) {
                            continue;
                        }
                        Net net = new Net("clk");
                        net.addPIP(in);
                        net.addPIP(out);
                        ClockRoute route = new ClockRoute(net, model, null);
                        route.getNodeDelays(child, got);
                        model.getDelays(child, 0, own);
                        int dy = out.getTile().getTileYCoordinate() - yIn;
                        int dx = Math.abs(out.getTile().getTileXCoordinate() - in.getTile().getTileXCoordinate());
                        float leave = TAP_Y * Math.abs(dy)
                                + (dy < 0 ? (TAP_Y_DOWN + TAP_Y_DOWN_LEN * length) * -dy : 0f)
                                + (high ? ENTER_HIGH + ENTER_HIGH_LEN * length : 0f);
                        Assertions.assertEquals(0f, model.getParams().getClassTerm(cls, 0, Term.TAP_X) * dx, 0f);
                        for (int c = 0; c < got.length; c++) {
                            Assertions.assertEquals(own[c] + leave, got[c], 1e-3f, in + " -> " + out);
                        }
                        if (dy < 0) {
                            down++;
                        } else if (dy > 0) {
                            up++;
                        }
                        routes++;
                    }
                }
            }
        }
        String counts = "lines " + lines + ", entered high " + enteredHigh + ", low " + enteredLow + ", routes "
                + routes + " (down " + down + ", up " + up + ")";
        Assertions.assertTrue(lines > 0, counts);
        Assertions.assertTrue(enteredHigh > 0, counts);
        Assertions.assertTrue(enteredLow > 0, counts);
        Assertions.assertTrue(down > 0, counts);
        Assertions.assertTrue(up > 0, counts);
        System.out.println("TestClockLeaveDirectionTerms xcvp1202 " + counts);
        Device.releaseDeviceReferences();
    }

    private static boolean isGlobal(Node n) {
        return n != null && n.getIntentCode().name().startsWith("NODE_GLOBAL_");
    }

    private static boolean isMuxWire(Node n) {
        return n.getWireName().contains("CMT_MUX");
    }

    /**
     * A reversed PIP leaves the node at its end and enters the node at its start: the intoMux term looks at the class
     * of the node the PIP enters in the direction of the route.
     */
    @Test
    public void testIntoMuxOfReversedPip() {
        Device device = Device.getDevice("xcvc1902");
        // A PIP from a global node that is not a multiplexer into a multiplexer of the GCLK intent, and one from such a
        // multiplexer into a global node that is not one
        PIP lineIntoMux = null;
        PIP muxIntoLine = null;
        for (PIP pip : clockPips(device, 2_000_000)) {
            Node from = pip.getStartNode();
            Node to = pip.getEndNode();
            if (!isGlobal(from) || !isGlobal(to)) continue;
            if (lineIntoMux == null && !isMuxWire(from) && isMuxWire(to)
                    && to.getIntentCode() == IntentCode.NODE_GLOBAL_GCLK) {
                lineIntoMux = pip;
            } else if (muxIntoLine == null && isMuxWire(from) && !isMuxWire(to)
                    && from.getIntentCode() == IntentCode.NODE_GLOBAL_GCLK) {
                muxIntoLine = pip;
            }
            if (lineIntoMux != null && muxIntoLine != null) break;
        }
        Assertions.assertNotNull(lineIntoMux, "no PIP into a multiplexer");
        Assertions.assertNotNull(muxIntoLine, "no PIP out of a multiplexer into another node");
        String lineClass = classOf(lineIntoMux.getStartNode());
        String otherClass = classOf(muxIntoLine.getEndNode());
        ClockNodeDelayModel without = ClockData.fromTree(tree(lineClass), "2MP", "test").createNodeDelayModel();
        ClockNodeDelayModel with = ClockData.fromTree(tree(lineClass, "CLK_GCLK_MUX", lineClass, otherClass), "2MP",
                "test").createNodeDelayModel();
        ClockDelayParams p = with.getParams();
        int mux = p.getClassIndex("CLK_GCLK_MUX");
        int line = p.getClassIndex(lineClass);
        int other = p.getClassIndex(otherClass);
        Assertions.assertEquals(mux, with.getClassIndex(lineIntoMux.getEndNode()));
        Assertions.assertEquals(mux, with.getClassIndex(muxIntoLine.getStartNode()));
        Assertions.assertEquals(line, with.getClassIndex(lineIntoMux.getStartNode()));
        Assertions.assertEquals(other, with.getClassIndex(muxIntoLine.getEndNode()));
        Assertions.assertFalse(p.isMuxClass(other));
        float[] a = new float[ClockDelayParams.NUM_CORNERS];
        float[] b = new float[ClockDelayParams.NUM_CORNERS];
        // Forward: the line into the multiplexer pays its term, the multiplexer into the other node does not
        without.getLeaveDelays(lineIntoMux.getStartNode(), 0, 0, lineIntoMux, a);
        with.getLeaveDelays(lineIntoMux.getStartNode(), 0, 0, lineIntoMux, b);
        for (int c = 0; c < a.length; c++) {
            Assertions.assertEquals(a[c] + p.getIntoMuxDelay(line, c), b[c], 1e-3f);
        }
        without.getLeaveDelays(muxIntoLine.getStartNode(), 0, 0, muxIntoLine, a);
        with.getLeaveDelays(muxIntoLine.getStartNode(), 0, 0, muxIntoLine, b);
        Assertions.assertArrayEquals(a, b);
        // Reversed, the line's PIP leaves the multiplexer (its end node) into the line (its start node): no term,
        // although the multiplexer has one and the PIP's end node is a multiplexer
        PIP reversed = new PIP(lineIntoMux);
        reversed.setIsReversed(true);
        Assertions.assertTrue(reversed.isReversed());
        Assertions.assertEquals(lineIntoMux.getEndNode(), reversed.getEndNode());
        without.getLeaveDelays(reversed.getEndNode(), 0, 0, reversed, a);
        with.getLeaveDelays(reversed.getEndNode(), 0, 0, reversed, b);
        Assertions.assertArrayEquals(a, b);
        // Reversed, the multiplexer's PIP leaves the other node (its end node) into the multiplexer (its start
        // node): the other node's term
        reversed = new PIP(muxIntoLine);
        reversed.setIsReversed(true);
        without.getLeaveDelays(reversed.getEndNode(), 0, 0, reversed, a);
        with.getLeaveDelays(reversed.getEndNode(), 0, 0, reversed, b);
        for (int c = 0; c < a.length; c++) {
            Assertions.assertEquals(a[c] + p.getIntoMuxDelay(other, c), b[c], 1e-3f);
        }
        Device.releaseDeviceReferences();
    }

    /** The class name the trees' second rule gives a global node that is not a multiplexer */
    private static String classOf(Node n) {
        return "CLK_" + n.getIntentCode().name().substring("NODE_GLOBAL_".length());
    }
}
