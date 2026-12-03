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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.timing.clock.ClockData.Term;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Tests the entering-edge term of the clock node classes ({@link ClockData#IN_EDGE_PREFIX}): the sum of its lines by
 * the classes of the node driving a node and of the node it drives and the direction of the edge into it, the lines
 * read from clock data and its grade groups, the direction on routes of real devices, and that clock data without
 * such lines times every edge as before.
 */
public class TestClockInEdgeTerm {

    /** The values of the test lines (any driver, any driven node) by direction: loc, up, dn */
    private static final float LOC = 3f;
    private static final float UP = 5f;
    private static final float DN = 7f;

    private static final List<Object> NO_RULES = new ArrayList<>();

    @Test
    public void testDelayOfTheLines() {
        ClockDelayParams p = new ClockDelayParams();
        p.setClassTerm("M", Corner.SLOW_MAX, Term.BASE, 20f);
        int a = p.addClass("A");
        int b = p.addClass("B");
        int c = p.addClass("C_GT");
        p.setInEdgeTerm("M", Corner.SLOW_MAX, "inEdge:^A$:up:^B$", 4f);
        p.setInEdgeTerm("M", Corner.SLOW_MAX, "inEdge:^A$:dn:^B$", -2f);
        p.setInEdgeTerm("M", Corner.FAST_MIN, "inEdge:^(CLK_)?C(_GT)?$:loc:^B$", 1.5f);
        p.setRouteScale(Corner.SLOW_MAX, 1.5f);
        int m = p.getClassIndex("M");
        int sm = Corner.SLOW_MAX.ordinal();
        int fn = Corner.FAST_MIN.ordinal();
        Assertions.assertEquals(3, p.getInEdgeLineCount(m));
        Assertions.assertEquals(0, p.getInEdgeLineCount(a));
        Assertions.assertTrue(p.dependsOnInEdge(m));
        Assertions.assertFalse(p.dependsOnInEdge(a));
        // The line of the driver class, direction and driven class, scaled with the route
        Assertions.assertEquals(6f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_UP, b), 1e-6f);
        Assertions.assertEquals(-3f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_DN, b), 1e-6f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_LOC, b), 0f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_UP, a), 0f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, b, ClockDelayParams.IN_EDGE_UP, b), 0f);
        Assertions.assertEquals(1.5f, p.getInEdgeDelay(m, fn, c, ClockDelayParams.IN_EDGE_LOC, b), 1e-6f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, c, ClockDelayParams.IN_EDGE_LOC, b), 0f);
        // A driver or driven node without a class: no line
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, -1, ClockDelayParams.IN_EDGE_UP, b), 0f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_UP, -1), 0f);
        Assertions.assertEquals(0f, p.getInEdgeDelay(m, sm, -2, ClockDelayParams.IN_EDGE_UP, b), 0f);
        // A class without lines
        Assertions.assertEquals(0f, p.getInEdgeDelay(a, sm, a, ClockDelayParams.IN_EDGE_UP, b), 0f);
        // A new value of a line replaces the earlier one
        p.setInEdgeTerm("M", Corner.SLOW_MAX, "inEdge:^A$:up:^B$", 8f);
        Assertions.assertEquals(12f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_UP, b), 1e-6f);
        Assertions.assertEquals(3, p.getInEdgeLineCount(m));
        // Lines whose patterns both match are summed
        p.setInEdgeTerm("M", Corner.SLOW_MAX, "inEdge:.:up:.", 1f);
        Assertions.assertEquals(13.5f, p.getInEdgeDelay(m, sm, a, ClockDelayParams.IN_EDGE_UP, b), 1e-6f);
        // Keys not of the form
        for (String bad : new String[]{"inEdge:^A$:left:^B$", "inEdge:^A$:up", "inEdge:^A$:up:^B$:x", "inEdge::"}) {
            Assertions.assertThrows(IllegalArgumentException.class, () -> p.setInEdgeTerm("M", Corner.SLOW_MAX, bad,
                    1f), bad);
        }
        // A class depends on the term from its first line other than 0, also when set after it was asked for
        p.setInEdgeTerm("A", Corner.FAST_MAX, "inEdge:.:loc:.", 0f);
        Assertions.assertFalse(p.dependsOnInEdge(a));
        p.setInEdgeTerm("A", Corner.FAST_MAX, "inEdge:.:loc:.", 2f);
        Assertions.assertTrue(p.dependsOnInEdge(a));
        Assertions.assertEquals(2f, p.getInEdgeDelay(a, Corner.FAST_MAX.ordinal(), b, ClockDelayParams.IN_EDGE_LOC, m),
                1e-6f);
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    /** Clock corners with a base term and one entering-edge line of the class CLK_GCLK_MUX, value v + corner ordinal */
    private static Map<String, Object> corners(double v) {
        Map<String, Object> corners = new LinkedHashMap<>();
        for (Corner c : Corner.values()) {
            corners.put(c.name(), map("base", map("CLK_GCLK_MUX", 35.0, "CLK_VDISTR", 60.0),
                    "inEdge:^CLK_VDISTR$:up:^CLK_VDISTR$", map("CLK_GCLK_MUX", v + c.ordinal())));
        }
        return corners;
    }

    /**
     * The lines are read from the clock corners of the data, by class and corner; a grade group has its own lines,
     * the grades without a group take those of the reference corners.
     */
    @Test
    public void testLinesReadFromData() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("family", "versal_gen1");
        t.put("version", 2.0);
        t.put("speedRef", "2MP");
        t.put("clockClasses", new ArrayList<>(Arrays.asList("CLK_GCLK_MUX", "CLK_VDISTR")));
        t.put("classRules", new ArrayList<>(Arrays.asList(
                map("intent", "^NODE_GLOBAL_", "wire", "CMT_MUX", "class", "CLK_{K}_MUX"),
                map("intent", "^NODE_GLOBAL_", "wire", ".", "class", "CLK_{K}"))));
        Map<String, Object> scales = new LinkedHashMap<>();
        for (String g : new String[]{"2MP", "1LP", "2MHP"}) {
            Map<String, Object> s = new LinkedHashMap<>();
            for (Corner c : Corner.values()) {
                s.put(c.name(), g.equals("1LP") ? 1.25 : 1.0);
            }
            scales.put(g, s);
        }
        t.put("speedScalesByCorner", scales);
        t.put("clockCorners", corners(2.0));
        t.put("gradeGroups", new ArrayList<>(Arrays.asList(map("gradeRegex", "^1LP$", "clockCorners", corners(10.0)))));
        for (String grade : new String[]{"2MP", "1LP", "2MHP"}) {
            ClockDelayParams p = ClockData.fromTree(t, grade, "test").getParams();
            int mux = p.getClassIndex("CLK_GCLK_MUX");
            int line = p.getClassIndex("CLK_VDISTR");
            Assertions.assertEquals(1, p.getInEdgeLineCount(mux), grade);
            Assertions.assertTrue(p.dependsOnInEdge(mux), grade);
            Assertions.assertFalse(p.dependsOnInEdge(line), grade);
            boolean group = grade.equals("1LP");
            for (Corner c : Corner.values()) {
                float v = (group ? 10f : 2f) + c.ordinal();
                Assertions.assertEquals(v * (group ? 1.25f : 1f),
                        p.getInEdgeDelay(mux, c.ordinal(), line, ClockDelayParams.IN_EDGE_UP, line), 1e-5f, grade);
                Assertions.assertEquals(0f,
                        p.getInEdgeDelay(mux, c.ordinal(), line, ClockDelayParams.IN_EDGE_DN, line), 0f, grade);
                Assertions.assertEquals(35f * (group ? 1.25f : 1f), p.getClassDelay(mux, c.ordinal(), 0, 0, 0, 0, 1),
                        1e-4f, grade);
            }
        }
    }

    /**
     * A deep copy of a data tree without any entering-edge line, and, if lines are given, with them added to every
     * multiplexer class (name starting with CLK_GCLK_MUX) at every corner of the reference corners and of each grade
     * group; rules are inserted before the tree's first class rule.
     */
    @SuppressWarnings("unchecked")
    private static Object copy(Object o, Map<String, Float> lines, List<String> muxClasses) {
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            boolean corner = false;
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                if (e.getKey().startsWith(ClockData.IN_EDGE_PREFIX)) {
                    corner = true;
                    continue;
                }
                corner |= e.getKey().equals("base");
                m.put(e.getKey(), copy(e.getValue(), lines, muxClasses));
            }
            if (corner) {
                for (Map.Entry<String, Float> l : lines.entrySet()) {
                    Map<String, Object> byClass = new LinkedHashMap<>();
                    for (String mux : muxClasses) {
                        byClass.put(mux, (double) l.getValue());
                    }
                    m.put(l.getKey(), byClass);
                }
            }
            return m;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<Object>) o) {
                l.add(copy(x, lines, muxClasses));
            }
            return l;
        }
        return o;
    }

    /** The shipped clock data tree of a family without entering-edge lines, with lines and leading class rules */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> tree(String family, Map<String, Float> lines, List<Object> rules) {
        Map<String, Object> shipped = ClockData.getTree(family);
        List<String> mux = new ArrayList<>();
        for (Object n : (List<Object>) shipped.get("clockClasses")) {
            if (String.valueOf(n).startsWith(ClockDelayParams.MUX_CLASS_PREFIX)) {
                mux.add(String.valueOf(n));
            }
        }
        Map<String, Object> t = (Map<String, Object>) copy(shipped, lines, mux);
        List<Object> r = new ArrayList<>(rules);
        r.addAll((List<Object>) t.get("classRules"));
        t.put("classRules", r);
        return t;
    }

    private static Map<String, Float> anyLines() {
        Map<String, Float> lines = new LinkedHashMap<>();
        lines.put("inEdge:.:loc:.", LOC);
        lines.put("inEdge:.:up:.", UP);
        lines.put("inEdge:.:dn:.", DN);
        return lines;
    }

    private static int tileY(Tile t) {
        return t.getTileYCoordinate();
    }

    /** The delays of the node a route's last PIP enters: its own and those its driver adds by the way it is left */
    private static float[] lastNodeDelays(ClockNodeDelayModel model, PIP... pips) {
        Net net = new Net("clk");
        for (PIP pip : pips) {
            net.addPIP(pip);
        }
        float[] out = new float[ClockDelayParams.NUM_CORNERS];
        new ClockRoute(net, model, null).getNodeDelays(pips[pips.length - 1].getEndNode(), out);
        return out;
    }

    /** Asserts that the delays with the test lines are those without them plus a line's value, scaled */
    private static void assertTerm(ClockDelayParams p, float[] without, float[] with, float value, String what) {
        for (int c = 0; c < with.length; c++) {
            Assertions.assertEquals(without[c] + value * p.getRouteScale(c), with[c], 1e-3f, what);
        }
    }

    /**
     * On hand-made routes of a device's multiplexers (S -> X -> Y, X of a multiplexer class): the direction of the
     * edge into X from the tile S is entered at (loc, up, dn), S as the route's source (its own tile), X as the route's
     * source (no term), and S of no class (no term). The shipped data's classes and terms, with lines of any driver
     * and any driven class added to every multiplexer class, against the same data without them.
     */
    @ParameterizedTest
    @CsvSource({"xcvp1902", "xcvp1402"})
    @SuppressWarnings("unchecked")
    public void testDirectionOnRoutes(String deviceName) {
        Device device = Device.getDevice(deviceName);
        ClockNodeDelayModel without = ClockData.fromTree(tree("versal_gen1", new LinkedHashMap<>(), NO_RULES), "2MP",
                "test").createNodeDelayModel();
        ClockNodeDelayModel with = ClockData.fromTree(tree("versal_gen1", anyLines(), NO_RULES), "2MP", "test")
                .createNodeDelayModel();
        ClockDelayParams p = with.getParams();
        float[] byDir = {DN, LOC, UP};
        PIP[][] found = new PIP[3][];
        scan:
        for (Tile tile : device.getAllTiles()) {
            if (!tile.getTileTypeEnum().name().contains("CLK")) continue;
            for (PIP px : tile.getPIPs()) {
                Node s = px.getStartNode();
                Node x = px.getEndNode();
                if (s == null || x == null || s.equals(x)) continue;
                int xc = with.getClassIndex(x);
                if (xc < 0 || !p.isMuxClass(xc) || with.getClassIndex(s) < 0) continue;
                Assertions.assertTrue(with.dependsOnInEdge(x));
                Assertions.assertFalse(without.dependsOnInEdge(x));
                PIP py = null;
                for (PIP d : x.getAllDownhillPIPs()) {
                    Node y = d.getEndNode();
                    if (x.equals(d.getStartNode()) && y != null && !y.equals(s) && with.getClassIndex(y) >= 0) {
                        py = d;
                        break;
                    }
                }
                if (py == null) continue;
                for (PIP ps : s.getAllUphillPIPs()) {
                    if (!s.equals(ps.getEndNode()) || ps.getStartNode() == null || ps.getStartNode().equals(x)) {
                        continue;
                    }
                    int dir = Integer.signum(tileY(px.getTile()) - tileY(ps.getTile()));
                    if (found[dir + 1] == null) {
                        found[dir + 1] = new PIP[]{ps, px, py};
                    }
                }
                if (found[0] != null && found[1] != null && found[2] != null) break scan;
            }
        }
        String[] names = {"dn", "loc", "up"};
        for (int k = 0; k < 3; k++) {
            Assertions.assertNotNull(found[k], "no multiplexer entered " + names[k] + " on " + deviceName);
            PIP[] r = found[k];
            String what = deviceName + " " + names[k] + " " + Arrays.toString(r);
            // S entered by its PIP: the direction of the edge into X from that PIP's tile
            assertTerm(p, lastNodeDelays(without, r), lastNodeDelays(with, r), byDir[k], what);
            // S as the route's source: from S's own tile
            int dir = Integer.signum(tileY(r[1].getTile()) - tileY(r[0].getEndNode().getTile()));
            assertTerm(p, lastNodeDelays(without, r[1], r[2]), lastNodeDelays(with, r[1], r[2]), byDir[dir + 1],
                    what + " (driver as the source)");
            // X as the route's source: no driver, no term
            Assertions.assertArrayEquals(lastNodeDelays(without, r[2]), lastNodeDelays(with, r[2]), what);
            // The classes of the route's nodes, for the log
            System.out.println("TestClockInEdgeTerm " + what + ": driver class "
                    + p.getClassNames().get(with.getClassIndex(r[1].getStartNode())) + ", mux class "
                    + p.getClassNames().get(with.getClassIndex(r[1].getEndNode())) + ", driven class "
                    + p.getClassNames().get(with.getClassIndex(r[2].getEndNode())));
        }
        // A driver of no class (a class name the data does not have): no term
        Node s = found[1][0].getEndNode();
        Map<String, Object> rule = new LinkedHashMap<>();
        rule.put("intent", ".");
        rule.put("wire", "^" + Pattern.quote(s.getWireName()) + "$");
        rule.put("tile", "^" + Pattern.quote(s.getTile().getTileTypeEnum().name()) + "$");
        rule.put("class", "CLK_TEST_NO_CLASS");
        List<Object> rules = new ArrayList<>(Arrays.asList(rule));
        ClockNodeDelayModel withoutClass = ClockData.fromTree(tree("versal_gen1", new LinkedHashMap<>(), rules), "2MP",
                "test").createNodeDelayModel();
        ClockNodeDelayModel withClass = ClockData.fromTree(tree("versal_gen1", anyLines(), rules), "2MP", "test")
                .createNodeDelayModel();
        Assertions.assertTrue(withClass.getClassIndex(s) < 0);
        Assertions.assertArrayEquals(lastNodeDelays(withoutClass, found[1]), lastNodeDelays(withClass, found[1]));
        Device.releaseDeviceReferences();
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
     * Clock data without entering-edge lines times every edge as before: no class depends on them, and on clock
     * PIPs of a device the delay of the way a node is left with its driver and any direction of the edge into it is
     * that without them, to the bit. The shipped data of each family is used with any such line removed.
     */
    @ParameterizedTest
    @CsvSource({
            "ultrascaleplus,2,xcau10p",
            "versal_gen1,2MP,xcvc1902",
            "versal_gen1,1LP,xcvc1902",
            "versal_gen2,2MP,xc2ve3358"
    })
    @SuppressWarnings("unchecked")
    public void testDataWithoutLinesUnchanged(String family, String grade, String deviceName) {
        ClockData d = ClockData.fromTree(tree(family, new LinkedHashMap<>(), NO_RULES), grade, "test");
        ClockDelayParams p = d.getParams();
        for (int k = 0; k < p.getClassNames().size(); k++) {
            Assertions.assertFalse(p.dependsOnInEdge(k), p.getClassNames().get(k));
            Assertions.assertEquals(0, p.getInEdgeLineCount(k), p.getClassNames().get(k));
        }
        ClockNodeDelayModel model = d.createNodeDelayModel();
        Device device = Device.getDevice(deviceName);
        float[] a = new float[ClockDelayParams.NUM_CORNERS];
        float[] b = new float[ClockDelayParams.NUM_CORNERS];
        int edges = 0;
        for (PIP leaving : clockPips(device, 100_000)) {
            Node x = leaving.getStartNode();
            if (x == null || leaving.getEndNode() == null || model.getClassIndex(x) < 0) continue;
            Node driver = null;
            for (PIP in : x.getAllUphillPIPs()) {
                if (x.equals(in.getEndNode()) && in.getStartNode() != null) {
                    driver = in.getStartNode();
                    break;
                }
            }
            if (driver == null) continue;
            int dy = leaving.getTile().getTileYCoordinate() - x.getTile().getTileYCoordinate();
            model.getLeaveDelays(x, 1, dy, false, leaving, a);
            for (int dir = -1; dir <= 1; dir++) {
                model.getLeaveDelays(x, 1, dy, false, leaving, driver, dir, b);
                Assertions.assertArrayEquals(a, b, x + " -> " + leaving.getEndNode());
            }
            edges++;
        }
        Assertions.assertTrue(edges > 0, "no clock edge sampled on " + deviceName);
        Device.releaseDeviceReferences();
    }
}
