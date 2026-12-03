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

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Tests the intoMux term of the clock node classes ({@link ClockData.Term#INTO_MUX}): the delay a node adds when the
 * node it drives is a multiplexer, and that clock data without it times every node and edge as before.
 */
public class TestClockIntoMuxTerm {

    private static final float[] INTO_MUX = {-34f, -29f, -20f, -23f};

    /**
     * A clock data tree with the multiplexer class CLK_GCLK_MUX and a class per other global intent (CLK_{K}), each
     * with a base delay and a tap Y term; with intoMux, the class lineClass has the term INTO_MUX.
     */
    private static Map<String, Object> tree(String lineClass, boolean intoMux) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("family", "versal_gen1");
        t.put("version", 2.0);
        t.put("speedRef", "2MP");
        List<Object> classes = new ArrayList<>(Arrays.asList("CLK_GCLK_MUX", lineClass));
        List<Object> rules = new ArrayList<>();
        rules.add(rule("^NODE_GLOBAL_", "CMT_MUX", "CLK_{K}_MUX"));
        rules.add(rule("^NODE_GLOBAL_", ".", "CLK_{K}"));
        t.put("clockClasses", classes);
        t.put("classRules", rules);
        Map<String, Object> corners = new LinkedHashMap<>();
        for (Corner c : Corner.values()) {
            Map<String, Object> cc = new LinkedHashMap<>();
            cc.put("base", map("CLK_GCLK_MUX", 35.0, lineClass, 72.0));
            cc.put("tapY", map("CLK_GCLK_MUX", 0.0, lineClass, 1.4));
            if (intoMux) {
                cc.put("intoMux", map(lineClass, (double) INTO_MUX[c.ordinal()]));
            }
            corners.put(c.name(), cc);
        }
        t.put("clockCorners", corners);
        return t;
    }

    private static Map<String, Object> rule(String intent, String wire, String cls) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("intent", intent);
        r.put("wire", wire);
        r.put("class", cls);
        return r;
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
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

    private static boolean isGlobal(Node n) {
        return n != null && n.getIntentCode().name().startsWith("NODE_GLOBAL_");
    }

    @Test
    public void testIntoMuxTerm() {
        Device device = Device.getDevice("xcvc1902");
        // A PIP from a global node that is not a multiplexer into a multiplexer of the GCLK intent, and a PIP from a
        // node of the same intent into a node that is not one
        PIP intoMux = null;
        PIP other = null;
        Map<IntentCode, PIP> others = new LinkedHashMap<>();
        for (PIP pip : clockPips(device, 2_000_000)) {
            Node from = pip.getStartNode();
            Node to = pip.getEndNode();
            if (!isGlobal(from) || !isGlobal(to) || from.getWireName().contains("CMT_MUX")) continue;
            if (!to.getWireName().contains("CMT_MUX")) {
                others.putIfAbsent(from.getIntentCode(), pip);
            } else if (to.getIntentCode() == IntentCode.NODE_GLOBAL_GCLK && intoMux == null) {
                intoMux = pip;
            }
            if (intoMux != null && others.containsKey(intoMux.getStartNode().getIntentCode())) {
                other = others.get(intoMux.getStartNode().getIntentCode());
                break;
            }
        }
        Assertions.assertNotNull(intoMux, "no PIP into a multiplexer");
        Assertions.assertNotNull(other, "no PIP into another node");
        String lineClass = "CLK_" + intoMux.getStartNode().getIntentCode().name().substring("NODE_GLOBAL_".length());
        ClockNodeDelayModel without = ClockData.fromTree(tree(lineClass, false), "2MP", "test").createNodeDelayModel();
        ClockNodeDelayModel with = ClockData.fromTree(tree(lineClass, true), "2MP", "test").createNodeDelayModel();
        Assertions.assertTrue(with.getParams().isMuxClass(with.getClassIndex(intoMux.getEndNode())));
        int otherEnd = with.getClassIndex(other.getEndNode());
        Assertions.assertFalse(otherEnd >= 0 && with.getParams().isMuxClass(otherEnd));
        Assertions.assertEquals(with.getParams().getClassIndex(lineClass), with.getClassIndex(intoMux.getStartNode()));
        Assertions.assertEquals(with.getParams().getClassIndex(lineClass), with.getClassIndex(other.getStartNode()));
        float[] a = new float[ClockDelayParams.NUM_CORNERS];
        float[] b = new float[ClockDelayParams.NUM_CORNERS];
        for (int dy : new int[]{0, 40}) {
            // Into the multiplexer: the term (here negative) on top of the tap terms
            without.getLeaveDelays(intoMux.getStartNode(), 0, dy, intoMux, a);
            with.getLeaveDelays(intoMux.getStartNode(), 0, dy, intoMux, b);
            for (int c = 0; c < a.length; c++) {
                Assertions.assertEquals(1.4f * dy, a[c], 1e-4f);
                Assertions.assertEquals(a[c] + INTO_MUX[c], b[c], 1e-4f);
            }
            // Into another node, and towards a load's site (no PIP): unchanged
            without.getLeaveDelays(other.getStartNode(), 0, dy, other, a);
            with.getLeaveDelays(other.getStartNode(), 0, dy, other, b);
            Assertions.assertArrayEquals(a, b);
            without.getLeaveDelays(intoMux.getStartNode(), 0, dy, null, a);
            with.getLeaveDelays(intoMux.getStartNode(), 0, dy, null, b);
            Assertions.assertArrayEquals(a, b);
        }
        // The term is a leave term: the node's own delay does not change
        without.getDelays(intoMux.getStartNode(), 1, a);
        with.getDelays(intoMux.getStartNode(), 1, b);
        Assertions.assertArrayEquals(a, b);
        // A class without the term pays nothing into a multiplexer
        Assertions.assertFalse(with.getParams().dependsOnIntoMux(with.getParams().getClassIndex("CLK_GCLK_MUX")));
        Assertions.assertTrue(with.getParams().dependsOnIntoMux(with.getParams().getClassIndex(lineClass)));
    }

    /** A deep copy of a data tree without its intoMux terms (none in data that has no such term) */
    @SuppressWarnings("unchecked")
    private static Object withoutIntoMux(Object o) {
        if (o instanceof Map) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) o).entrySet()) {
                if (!e.getKey().equals("intoMux")) {
                    m.put(e.getKey(), withoutIntoMux(e.getValue()));
                }
            }
            return m;
        }
        if (o instanceof List) {
            List<Object> l = new ArrayList<>();
            for (Object x : (List<Object>) o) {
                l.add(withoutIntoMux(x));
            }
            return l;
        }
        return o;
    }

    /**
     * Clock data without the intoMux term times every edge as before: on clock PIPs of a device, the delay of the way
     * a node is left is its tap terms and its delay tap, whatever node the PIP enters. The shipped data of each family
     * is used with any intoMux term removed.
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
    public void testDataWithoutIntoMuxUnchanged(String family, String grade, String deviceName) {
        Map<String, Object> tree = (Map<String, Object>) withoutIntoMux(ClockData.getTree(family));
        ClockData d = ClockData.fromTree(tree, grade, "test");
        ClockDelayParams p = d.getParams();
        for (int k = 0; k < p.getClassNames().size(); k++) {
            Assertions.assertFalse(p.dependsOnIntoMux(k), p.getClassNames().get(k));
        }
        ClockNodeDelayModel model = d.createNodeDelayModel();
        Device device = Device.getDevice(deviceName);
        float[] leave = new float[ClockDelayParams.NUM_CORNERS];
        int edges = 0;
        int intoMuxEdges = 0;
        for (PIP pip : clockPips(device, 200_000)) {
            Node from = pip.getStartNode();
            Node to = pip.getEndNode();
            if (from == null || to == null) continue;
            int cls = model.getClassIndex(from);
            if (cls < 0) continue;
            int toCls = model.getClassIndex(to);
            if (toCls >= 0 && p.isMuxClass(toCls)) {
                intoMuxEdges++;
            }
            int dx = Math.abs(pip.getTile().getTileXCoordinate() - from.getTile().getTileXCoordinate());
            int dy = Math.abs(pip.getTile().getTileYCoordinate() - from.getTile().getTileYCoordinate());
            model.getLeaveDelays(from, dx, dy, pip, leave);
            int table = p.getDelayTapTable(from.getWireName());
            for (int c = 0; c < leave.length; c++) {
                float expected = (p.dependsOnLeave(cls) ? p.getLeaveDelay(cls, c, dx, dy) : 0f)
                        + (pip.getDelayIndex() > 0 && table >= 0 ? p.getDelayTapDelay(table, c, pip.getDelayIndex()) : 0f);
                Assertions.assertEquals(expected, leave[c], 0f, from + " -> " + to);
            }
            edges++;
        }
        Assertions.assertTrue(edges > 0, "no clock edge sampled on " + deviceName);
        if (family.equals("versal_gen1")) {
            // The gen1 classes have multiplexers: edges into them were sampled
            Assertions.assertTrue(intoMuxEdges > 0, "no edge into a multiplexer on " + deviceName);
        }
    }
}
