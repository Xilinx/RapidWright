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
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;

/**
 * The entry of a Versal gen1 clock route into a clock generator input: the generator input multiplexer
 * (CLK_GCLK_MUX_ENC), the generator input node (CLK_GCLK, e.g. PLL0_CLKIN) and the input pin node. With the HSR
 * distribution nodes timed by their class (CLK_HDISTR_HSR), the XPLL CLKIN route correction (a load pin delta of
 * 83-151 ps that stood in for them) is gone, and the multiplexer entered from an HSR distribution node and leaving into a
 * generator input has an entering-edge term (it drives a short local input instead of a horizontal route).
 */
public class TestVersalClockGeneratorInput {

    private static final String ENC = "CLK_GCLK_MUX_ENC";
    private static final String HSR = "CLK_HDISTR_HSR";
    private static final String GCLK = "CLK_GCLK";
    private static final String PIN = "CLK_PINFEED_PIN";

    /** The entering-edge line HSR -> ENC -> CLK_GCLK of the shipped data, ps before the route scale (SM, SN, FN, FM) */
    private static final float[] LINE = {-5.361f, -13.957f, -14.618f, -8.874f};
    /** The XPLL CLKIN route correction of the data before (SM, SN, FN, FM), ps */
    private static final float[] OLD_XPLL_DELTA = {148.0f, 151.4f, 83.2f, 91.9f};

    /**
     * Vendor timer delays on clock routes into XPLL CLKIN (median per device and grade), ps, corners SLOW_MAX, SLOW_MIN,
     * FAST_MIN, FAST_MAX: ENTRY = from the generator input node's input to the CLKIN site pin (the input node and the
     * pin node), ENC = the generator input multiplexer entered from an HSR distribution node.
     */
    private static final Object[][] SAMPLES = {
            {"xcv80", "2MHP", "ENTRY", 201.0f, 177.0f, 108.0f, 135.0f},
            {"xcv80", "2MHP", "ENC", 97.0f, 85.0f, 53.0f, 65.0f},
            {"xcvc1902", "1LP", "ENTRY", 218.0f, 188.0f, 111.0f, 139.0f},
            {"xcvc1902", "1LP", "ENC", 117.0f, 102.0f, 62.0f, 78.0f},
            {"xcvc1902", "2MP", "ENTRY", 207.0f, 182.0f, 111.0f, 139.0f},
            {"xcvc1902", "2MP", "ENC", 114.0f, 100.0f, 62.0f, 78.0f},
            {"xcvp1202", "1LP", "ENTRY", 210.0f, 183.0f, 108.0f, 135.0f},
            {"xcvp1202", "1LP", "ENC", 100.0f, 87.0f, 53.0f, 65.0f},
            {"xcvp1202", "2MP", "ENTRY", 201.0f, 177.0f, 108.0f, 135.0f},
            {"xcvp1202", "2MP", "ENC", 97.0f, 85.0f, 53.0f, 65.0f},
            {"xcvp1402", "2MP", "ENTRY", 197.0f, 165.0f, 101.0f, 132.0f},
            {"xcvp1402", "2MP", "ENC", 109.0f, 90.0f, 57.0f, 74.0f},
            {"xcvp1902", "1LP", "ENTRY", 231.0f, 176.0f, 108.0f, 155.0f},
            {"xcvp1902", "1LP", "ENC", 121.0f, 92.0f, 58.0f, 81.0f},
            {"xcvp1902", "2MP", "ENTRY", 221.0f, 170.0f, 108.0f, 155.0f},
            {"xcvp1902", "2MP", "ENC", 116.0f, 89.0f, 58.0f, 81.0f},
            {"xcvp2802", "2MP", "ENTRY", 201.0f, 177.0f, 108.0f, 135.0f},
            {"xcvp2802", "2MP", "ENC", 97.0f, 85.0f, 53.0f, 65.0f},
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
    public void testNoXpllClkinRouteCorrection() {
        for (String grade : grades()) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            Assertions.assertNull(p.getLoadPinDelta("XPLL.CLKIN"), grade);
            // The other load pin deltas stay (e.g. the XPHY PLL clock input)
            float[] xphy = p.getLoadPinDelta("XPHY.PLL0_CLK");
            Assertions.assertNotNull(xphy, grade);
            Assertions.assertEquals(-10.2f, xphy[0], 1e-3f, grade);
        }
    }

    @Test
    public void testEnteringEdgeLine() {
        for (String grade : grades()) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int enc = p.getClassIndex(ENC);
            int hsr = p.getClassIndex(HSR);
            int gclk = p.getClassIndex(GCLK);
            Assertions.assertTrue(enc >= 0 && hsr >= 0 && gclk >= 0, grade);
            for (int dir : new int[]{ClockDelayParams.IN_EDGE_LOC, ClockDelayParams.IN_EDGE_UP, ClockDelayParams.IN_EDGE_DN}) {
                float[] s = p.getInEdgeSums(enc, hsr, dir, gclk);
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    Assertions.assertEquals(LINE[c], s[c], 1e-3f, grade + " " + dir + " " + c);
                    Assertions.assertEquals(LINE[c] * p.getRouteScale(c), p.getInEdgeDelay(enc, c, hsr, dir, gclk), 1e-3f);
                    // The multiplexer's whole delay on this edge stays positive
                    Assertions.assertTrue(p.getClassDelay(enc, c, 0, 0, 0, 0, 1) + p.getInEdgeDelay(enc, c, hsr, dir, gclk) > 0f);
                }
                // Not into another multiplexer, and not from a node of no class
                float[] other = p.getInEdgeSums(enc, hsr, dir, enc);
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    Assertions.assertEquals(0f, other[c], 1e-6f);
                }
                Assertions.assertNull(p.getInEdgeSums(enc, -1, dir, gclk));
            }
        }
    }

    /**
     * Each sample is timed closer to the vendor timer than with the data before (the route correction on the entry, no
     * entering-edge term on the multiplexer), at every corner; the entry within 30 % of its delay at the reference grades.
     */
    @Test
    public void testSamples() {
        for (Object[] s : SAMPLES) {
            String grade = (String) s[1], kind = (String) s[2];
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int enc = p.getClassIndex(ENC);
            int gclk = p.getClassIndex(GCLK);
            int pin = p.getClassIndex(PIN);
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                float vendor = (float) s[3 + c];
                float model, before;
                if (kind.equals("ENTRY")) {
                    model = p.getClassDelay(gclk, c, 0, 0, 0, 0, 1) + p.getClassDelay(pin, c, 0, 0, 0, 0, 1);
                    before = model + OLD_XPLL_DELTA[c];
                } else {
                    before = p.getClassDelay(enc, c, 0, 0, 0, 0, 1);
                    model = before + LINE[c] * p.getRouteScale(c);
                }
                String what = s[0] + " " + grade + " " + kind + " corner " + c + ": " + model + " (before " + before + ") vs "
                        + vendor;
                Assertions.assertTrue(Math.abs(model - vendor) < Math.abs(before - vendor), what);
                if (kind.equals("ENTRY") && grade.startsWith("2M")) {
                    Assertions.assertTrue(Math.abs(model - vendor) <= 0.30f * vendor, what);
                }
            }
        }
    }

    /**
     * Every generator input node of the XPLLs of the device (PLL#_CLKIN): the multiplexers driving it get the line when
     * entered from an HSR distribution node, and nothing from it otherwise.
     */
    @ParameterizedTest
    @ValueSource(strings = {"xcvc1902", "xcvp1202"})
    public void testGeneratorInputsOnDevice(String deviceName) {
        Device device = Device.getDevice(deviceName);
        ClockNodeDelayModel m = ClockData.get("versal_gen1", "2MP").createNodeDelayModel();
        ClockDelayParams p = m.getParams();
        float[] with = new float[ClockDelayParams.NUM_CORNERS];
        float[] without = new float[ClockDelayParams.NUM_CORNERS];
        int inputs = 0, triples = 0;
        for (Tile tile : device.getAllTiles()) {
            if (!tile.getTileTypeEnum().name().equals("CLK_PLL_AND_PHY")) continue;
            for (int w = 0; w < tile.getWireCount(); w++) {
                if (!tile.getWireName(w).matches("PLL\\d+_CLKIN")) continue;
                Node in = Node.getNode(tile, w);
                if (in == null || !in.getTile().equals(tile) || in.getWireIndex() != w) continue;
                Assertions.assertEquals(GCLK, p.getClassNames().get(m.getClassIndex(in)), in.toString());
                inputs++;
                for (PIP pip : in.getAllUphillPIPs()) {
                    Node mux = pip.getStartNode();
                    if (mux == null || pip.isReversed() || mux.equals(in)) continue;
                    int k = m.getClassIndex(mux);
                    if (k < 0 || !p.getClassNames().get(k).equals(ENC)) continue;
                    for (PIP up : mux.getAllUphillPIPs()) {
                        Node driver = up.getStartNode();
                        if (driver == null || up.isReversed() || driver.equals(mux)) continue;
                        int dk = m.getClassIndex(driver);
                        m.getLeaveDelays(k, mux, 0, 0, false, pip, in, driver, 0, with);
                        m.getLeaveDelays(k, mux, 0, 0, false, pip, in, null, 0, without);
                        boolean hsr = dk >= 0 && p.getClassNames().get(dk).equals(HSR);
                        for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                            float expected = hsr ? LINE[c] * p.getRouteScale(c) : with[c] - without[c];
                            Assertions.assertEquals(expected, with[c] - without[c], 1e-3f, driver + " -> " + mux + " -> " + in);
                        }
                        if (hsr) triples++;
                    }
                }
            }
        }
        Assertions.assertTrue(inputs > 0, deviceName + " generator inputs " + inputs);
        Assertions.assertTrue(triples > 0, deviceName + " HSR -> multiplexer -> generator input edges " + triples);
    }
}
