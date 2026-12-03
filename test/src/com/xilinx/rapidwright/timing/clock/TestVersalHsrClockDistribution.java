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

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.timing.clock.ClockData.Term;

/**
 * The Versal gen1 clock node class CLK_HDISTR_HSR: the horizontal clock distribution of the HSR rows
 * (NODE_GLOBAL_HDISTR_HSR), which carries the clock routes into the clock generator inputs (XPLL, MMCM, DPLL) and
 * the clock buffers of those rows. The default rule names these nodes CLK_HDISTR_HSR; the data has the class with a
 * base delay and an into-multiplexer term (the clock generator input multiplexer it drives), so that they are no
 * longer timed at 0 ps.
 */
public class TestVersalHsrClockDistribution {

    private static final String HSR = "CLK_HDISTR_HSR";

    /** The class terms of the shipped data, ps at the reference grade (SLOW_MAX, SLOW_MIN, FAST_MIN, FAST_MAX) */
    private static final float[] BASE = {107.219f, 74.428f, 55.757f, 86.149f};
    private static final float[] INTO_MUX = {293.236f, 229.783f, 146.131f, 191.271f};

    /**
     * Vendor timer delays of HSR distribution nodes on clock routes into the clock generator inputs (median per device,
     * grade and kind of the node driven: MUX = the generator input multiplexer, HSR = the next HSR node, OTHER = any
     * other clock node), ps, corners SLOW_MAX, SLOW_MIN, FAST_MIN, FAST_MAX; the column after the kind is the number
     * of nodes behind the median.
     */
    private static final Object[][] SAMPLES = {
            {"xcv80", "2MHP", "HSR", 685, 98.0f, 81.0f, 58.0f, 76.0f},
            {"xcv80", "2MHP", "MUX", 104, 436.0f, 367.0f, 268.0f, 335.0f},
            {"xcv80", "2MHP", "OTHER", 97, 229.0f, 191.0f, 142.0f, 176.0f},
            {"xcvc1902", "1LP", "HSR", 661, 115.0f, 92.0f, 63.0f, 89.0f},
            {"xcvc1902", "1LP", "MUX", 100, 435.0f, 373.0f, 225.0f, 281.0f},
            {"xcvc1902", "2MP", "HSR", 661, 110.0f, 88.0f, 63.0f, 89.0f},
            {"xcvc1902", "2MP", "MUX", 100, 416.0f, 362.0f, 225.0f, 281.0f},
            {"xcvc1902", "2MP", "OTHER", 83, 213.0f, 176.0f, 129.0f, 161.0f},
            {"xcve2302", "2MP", "HSR", 78, 97.0f, 79.0f, 48.0f, 73.0f},
            {"xcve2302", "2MP", "MUX", 32, 470.0f, 346.0f, 216.0f, 327.0f},
            {"xcvp1002", "2MP", "HSR", 217, 87.0f, 59.0f, 44.0f, 72.0f},
            {"xcvp1002", "2MP", "MUX", 56, 497.0f, 318.0f, 205.0f, 356.0f},
            {"xcvp1202", "1LP", "HSR", 706, 104.0f, 89.0f, 58.0f, 76.0f},
            {"xcvp1202", "1LP", "MUX", 104, 463.0f, 409.0f, 268.0f, 337.0f},
            {"xcvp1202", "2MP", "HSR", 706, 98.0f, 81.0f, 58.0f, 76.0f},
            {"xcvp1202", "2MP", "MUX", 104, 436.0f, 368.0f, 268.0f, 337.0f},
            {"xcvp1402", "1LP", "HSR", 341, 104.0f, 83.0f, 51.0f, 73.0f},
            {"xcvp1402", "1LP", "MUX", 72, 448.0f, 397.0f, 234.0f, 302.0f},
            {"xcvp1402", "2MP", "HSR", 341, 98.0f, 82.0f, 51.0f, 73.0f},
            {"xcvp1402", "2MP", "MUX", 72, 434.0f, 379.0f, 234.0f, 302.0f},
            {"xcvp1902", "1LP", "HSR", 2409, 100.0f, 69.0f, 48.0f, 75.0f},
            {"xcvp1902", "1LP", "MUX", 384, 519.0f, 390.0f, 251.0f, 374.0f},
            {"xcvp1902", "2MP", "HSR", 2409, 96.0f, 65.0f, 48.0f, 75.0f},
            {"xcvp1902", "2MP", "MUX", 384, 505.0f, 380.0f, 251.0f, 374.0f},
            {"xcvp1902", "2MP", "OTHER", 309, 204.0f, 152.0f, 112.0f, 166.0f},
            {"xcvr1602", "2MP", "HSR", 186, 106.0f, 68.0f, 48.0f, 81.0f},
    };

    @SuppressWarnings("unchecked")
    private static Set<String> grades() {
        Set<String> grades = new TreeSet<>(((Map<String, Object>) ClockData.getTree("versal_gen1")
                .getOrDefault("speedScalesByCorner", new TreeMap<>())).keySet());
        grades.add("2MP");
        grades.add("1LP");
        return grades;
    }

    @Test
    public void testClassOfTheHsrDistribution() {
        for (String grade : grades()) {
            ClockData data = ClockData.get("versal_gen1", grade);
            Assertions.assertEquals(HSR, data.getClassifier().classify(IntentCode.NODE_GLOBAL_HDISTR_HSR, "CLK_HDISTR_1_13",
                    "CLK_REBUF_BUFGS_HSR_CORE"), grade);
            Assertions.assertEquals(HSR, data.getClassifier().classify(IntentCode.NODE_GLOBAL_HDISTR_HSR, "CLK_HDISTR13",
                    "CLK_VERT_TO_HSR_VNOC_OCO_TILE"), grade);
            ClockDelayParams p = data.getParams();
            int k = p.getClassIndex(HSR);
            Assertions.assertTrue(k >= 0, grade);
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                for (Term t : Term.values()) {
                    float expected = t == Term.BASE ? BASE[c] : t == Term.INTO_MUX ? INTO_MUX[c] : 0f;
                    Assertions.assertEquals(expected, p.getClassTerm(k, c, t), 1e-3f, grade + " " + c + " " + t);
                }
                // The base delay of a node of any span (no span term), scaled with the route; positive
                for (int length = 0; length <= 20; length += 5) {
                    Assertions.assertEquals(BASE[c] * p.getRouteScale(c), p.getClassDelay(k, c, length, 1, 1, 0, 1), 1e-3f);
                }
                Assertions.assertTrue(p.getClassDelay(k, c, 0, 0, 0, 0, 1) > 0f, grade + " " + c);
                Assertions.assertEquals(0f, p.getLeaveDelay(k, c, 13, 0), 1e-6f);
            }
        }
    }

    /**
     * Each sample (median per device, grade and kind) is timed closer to the vendor timer than at 0 ps (the data
     * before the class), at every corner; the nodes into the generator input multiplexer and into the next HSR node
     * within 55 % of its delay, within 30 % at the reference grades; the nodes into another clock node below it.
     */
    @Test
    public void testSamples() {
        for (Object[] s : SAMPLES) {
            String grade = (String) s[1], kind = (String) s[2];
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                float model = p.getRouteScale(c) * (BASE[c] + (kind.equals("MUX") ? INTO_MUX[c] : 0f));
                float vendor = (float) s[4 + c];
                String what = s[0] + " " + grade + " " + kind + " corner " + c + ": " + model + " vs " + vendor;
                Assertions.assertTrue(Math.abs(model - vendor) < vendor, what);
                if (kind.equals("OTHER")) {
                    // A node left into a clock node other than a multiplexer has the base delay only (about half)
                    Assertions.assertTrue(model < vendor, what);
                    continue;
                }
                Assertions.assertTrue(Math.abs(model - vendor) <= 0.55f * vendor, what);
                if (grade.startsWith("2M")) {
                    Assertions.assertTrue(Math.abs(model - vendor) <= 0.30f * vendor, what);
                }
            }
        }
    }

    /** Every HSR distribution node of the device is of the class, at every grade of the data */
    @ParameterizedTest
    @ValueSource(strings = {"xcvc1902", "xcvp1202"})
    public void testHsrNodesOnDevice(String deviceName) {
        Device device = Device.getDevice(deviceName);
        Map<String, ClockNodeDelayModel> models = new TreeMap<>();
        for (String grade : grades()) {
            models.put(grade, ClockData.get("versal_gen1", grade).createNodeDelayModel());
        }
        int n = 0, muxEdges = 0;
        float[] out = new float[ClockDelayParams.NUM_CORNERS];
        for (Tile tile : device.getAllTiles()) {
            if (!tile.getTileTypeEnum().name().contains("HSR")) continue;
            for (int w = 0; w < tile.getWireCount(); w++) {
                if (tile.getWireIntentCode(w) != IntentCode.NODE_GLOBAL_HDISTR_HSR) continue;
                Node node = Node.getNode(tile, w);
                if (node == null || !node.getTile().equals(tile) || node.getWireIndex() != w) continue;
                for (Map.Entry<String, ClockNodeDelayModel> e : models.entrySet()) {
                    ClockNodeDelayModel m = e.getValue();
                    int k = m.getClassIndex(node);
                    Assertions.assertTrue(k >= 0, e.getKey() + " " + node);
                    Assertions.assertEquals(HSR, m.getParams().getClassNames().get(k), node.toString());
                }
                // Left into a clock generator input multiplexer: the into-multiplexer term; into anything else: 0
                ClockNodeDelayModel m = models.get("2MP");
                for (PIP pip : node.getAllDownhillPIPs()) {
                    Node end = pip.getEndNode();
                    if (end == null || pip.isReversed() || end.equals(node)) continue;
                    int k = m.getClassIndex(end);
                    boolean mux = k >= 0 && m.getParams().getClassNames().get(k).startsWith("CLK_GCLK_MUX");
                    m.getLeaveDelays(node, 0, 0, pip, out);
                    for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                        float expected = mux ? INTO_MUX[c] * m.getParams().getRouteScale(c) : 0f;
                        Assertions.assertEquals(expected, out[c], 1e-3f, node + " -> " + end);
                    }
                    if (mux) muxEdges++;
                }
                n++;
            }
        }
        Assertions.assertTrue(n > 100, deviceName + " HSR nodes " + n);
        Assertions.assertTrue(muxEdges > 0, deviceName + " HSR nodes into a multiplexer " + muxEdges);
    }
}
