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
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.timing.family.Corner;

/**
 * Tests the optional fields of the clock class rules, the tile type and the device name, and that clock data
 * without them classifies as before.
 */
public class TestClockClassRules {

    /**
     * A clock data tree with a multiplexer class and a line class, with or without a rule on a tile type, and with or
     * without a rule on a device name (for the nodes whose intent matches deviceIntent, class CLK_KEYED).
     */
    private static Map<String, Object> tree(boolean tileRule, String deviceIntent, String deviceRegex) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("family", "versal_gen1");
        t.put("version", 2.0);
        t.put("speedRef", "2MP");
        List<Object> classes = new ArrayList<>(Arrays.asList("CLK_GCLK_MUX", "CLK_GCLK", "CLK_VDISTR_LVL1"));
        List<Object> rules = new ArrayList<>();
        if (tileRule) {
            classes.add("CLK_GCLK_MUX_VNOC");
            rules.add(rule("^NODE_GLOBAL_", "CMT_MUX_[0-9]+TO[0-9]+_", "^CLK_REBUF_VERT_VNOC_", null, "CLK_GCLK_MUX_VNOC"));
        }
        if (deviceRegex != null) {
            classes.add("CLK_KEYED");
            rules.add(rule(deviceIntent, "", null, deviceRegex, "CLK_KEYED"));
        }
        rules.add(rule("^NODE_GLOBAL_", "CMT_MUX", null, null, "CLK_{K}_MUX"));
        rules.add(rule("^NODE_GLOBAL_", ".", null, null, "CLK_{K}"));
        t.put("clockClasses", classes);
        t.put("classRules", rules);
        Map<String, Object> corners = new LinkedHashMap<>();
        for (Corner c : Corner.values()) {
            Map<String, Object> cc = new LinkedHashMap<>();
            cc.put("base", map("CLK_GCLK_MUX", 50.0, "CLK_GCLK_MUX_VNOC", 76.0, "CLK_VDISTR_LVL1", 23.0, "CLK_KEYED", 54.0));
            cc.put("tapY", map("CLK_VDISTR_LVL1", 1.2, "CLK_KEYED", 1.5));
            corners.put(c.name(), cc);
        }
        t.put("clockCorners", corners);
        return t;
    }

    private static Map<String, Object> rule(String intent, String wire, String tile, String device, String cls) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("intent", intent);
        r.put("wire", wire);
        if (tile != null) {
            r.put("tile", tile);
        }
        if (device != null) {
            r.put("device", device);
        }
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

    private static ClockData data(Map<String, Object> tree) {
        return ClockData.fromTree(tree, "2MP", "test");
    }

    @Test
    public void testTileTypeRule() {
        ClockNodeClassifier plain = data(tree(false, null, null)).getClassifier();
        ClockNodeClassifier split = data(tree(true, null, null)).getClassifier();
        String wire = "CLK_CMT_MUX_4TO1_0_CLK_OUT";
        // Without a tile type field a rule holds in every tile, as before
        for (String tile : new String[]{null, "CLK_REBUF_VERT_VNOC_BAO_TILE", "CLKE2_REBUF_VERT_EDGE_AOO_TILE"}) {
            Assertions.assertEquals("CLK_GCLK_MUX", plain.classify(IntentCode.NODE_GLOBAL_GCLK, wire, tile));
        }
        Assertions.assertEquals("CLK_GCLK_MUX", plain.classify(IntentCode.NODE_GLOBAL_GCLK, wire));
        // With it: the multiplexers of the matching tile types only; an unknown tile type does not match
        Assertions.assertEquals("CLK_GCLK_MUX_VNOC",
                split.classify(IntentCode.NODE_GLOBAL_GCLK, wire, "CLK_REBUF_VERT_VNOC_BAO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX",
                split.classify(IntentCode.NODE_GLOBAL_GCLK, wire, "CLKE2_REBUF_VERT_EDGE_AOO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX", split.classify(IntentCode.NODE_GLOBAL_GCLK, wire));
        Assertions.assertEquals("CLK_GCLK_MUX",
                split.classify(IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_2_ENC_1_CLK_OUT", "CLK_REBUF_VERT_VNOC_BAO_TILE"));
        Assertions.assertEquals("CLK_GCLK", split.classify(IntentCode.NODE_GLOBAL_GCLK, "GCLK_B_0", "CLK_REBUF_VERT_VNOC_BAO_TILE"));
    }

    @Test
    public void testDeviceRule() {
        ClockNodeClassifier plain = data(tree(true, null, null)).getClassifier();
        ClockNodeClassifier keyed = data(tree(true, "^NODE_GLOBAL_VDISTR_LVL1$", "^xcvp1902$")).getClassifier();
        Assertions.assertFalse(plain.hasDeviceScopedRules());
        Assertions.assertTrue(keyed.hasDeviceScopedRules());
        IntentCode lvl1 = IntentCode.NODE_GLOBAL_VDISTR_LVL1;
        String line = "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV1_3";
        String mux = "CLK_CMT_MUX_4TO1_0_CLK_OUT";
        String tile = "CLK_REBUF_VERT_VNOC_BAO_TILE";
        Assertions.assertEquals("CLK_KEYED", keyed.classify(lvl1, line, tile, "xcvp1902"));
        Assertions.assertEquals("CLK_KEYED", keyed.classify(lvl1, line, null, "xcvp1902"));
        // Other devices and an unknown device: the rules that follow
        for (String device : new String[]{"xcvp1402", "xcvp19020", "axcvp1902", null}) {
            Assertions.assertEquals("CLK_VDISTR_LVL1", keyed.classify(lvl1, line, tile, device), device);
        }
        Assertions.assertEquals("CLK_VDISTR_LVL1", keyed.classify(lvl1, line, tile));
        Assertions.assertEquals("CLK_VDISTR_LVL1", keyed.classify(lvl1, line));
        // Nodes of other intents on the device are not affected
        Assertions.assertEquals("CLK_GCLK_MUX_VNOC", keyed.classify(IntentCode.NODE_GLOBAL_GCLK, mux, tile, "xcvp1902"));
        Assertions.assertEquals("CLK_GCLK_MUX", keyed.classify(IntentCode.NODE_GLOBAL_GCLK, mux, null, "xcvp1902"));
        // Without a device field the device name changes nothing
        for (String device : new String[]{"xcvp1902", "xcvp1402", null}) {
            Assertions.assertEquals(plain.classify(lvl1, line, tile), plain.classify(lvl1, line, tile, device));
            Assertions.assertEquals(plain.classify(IntentCode.NODE_GLOBAL_GCLK, mux, tile),
                    plain.classify(IntentCode.NODE_GLOBAL_GCLK, mux, tile, device));
        }
    }

    /** Two nodes, one per device, with the same base wire (index and name) of a tile of the same type */
    private static Node[] sameBaseWire(Device a, Device b, TileTypeEnum type) {
        Tile ta = a.getArbitraryTileOfType(type);
        Tile tb = b.getArbitraryTileOfType(type);
        for (int w = 0; w < ta.getWireCount(); w++) {
            Node na = Node.getNode(ta, w);
            Node nb = Node.getNode(tb, w);
            if (na != null && nb != null && na.getTile().equals(ta) && nb.getTile().equals(tb) && na.getWireIndex() == w
                    && nb.getWireIndex() == w && na.getWireName().equals(nb.getWireName())
                    && na.getIntentCode().name().startsWith("NODE_")) {
                return new Node[]{na, nb};
            }
        }
        return Assertions.fail("no base wire of " + type + " in both " + a.getName() + " and " + b.getName());
    }

    @Test
    public void testDeviceRuleOnNodesOfTwoDevices() {
        Device a = Device.getDevice("xcvc1902");
        Device b = Device.getDevice("xcve2302");
        Node[] n = sameBaseWire(a, b, TileTypeEnum.INT);
        ClockNodeDelayModel keyed = data(tree(false, "^NODE_", "^" + a.getName() + "$")).createNodeDelayModel();
        int k = keyed.getParams().getClassIndex("CLK_KEYED");
        Assertions.assertTrue(k >= 0);
        // The class of a base wire is cached per tile type and, as the data has a device rule, per device: the same
        // wire of the same tile type keeps its class on each device, in either order
        for (int i = 0; i < 2; i++) {
            Assertions.assertEquals(k, keyed.getClassIndex(n[0]));
            Assertions.assertNotEquals(k, keyed.getClassIndex(n[1]));
        }
        ClockNodeDelayModel other = data(tree(false, "^NODE_", "^" + a.getName() + "$")).createNodeDelayModel();
        Assertions.assertNotEquals(k, other.getClassIndex(n[1]));
        Assertions.assertEquals(k, other.getClassIndex(n[0]));
        // Without the device rule both get the same class
        ClockNodeDelayModel plain = data(tree(false, null, null)).createNodeDelayModel();
        Assertions.assertEquals(plain.getClassIndex(n[0]), plain.getClassIndex(n[1]));
    }

    /**
     * The clock data of the families whose files have neither field: no class rule depends on the tile type or on
     * the device.
     */
    @ParameterizedTest
    @CsvSource({
            "ultrascaleplus,2",
            "ultrascaleplus,1L",
            "versal_gen2,2MP",
            "versal_gen2,1LXP"
    })
    public void testDataWithoutTheNewFieldsUnchanged(String family, String grade) {
        ClockData d = ClockData.get(family, grade);
        Object[][] samples = {
            {IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_4TO1_0_CLK_OUT"},
            {IntentCode.NODE_GLOBAL_BUFG, "CLK_CMT_MUX_16_ENC_1_CLK_OUT"},
            {IntentCode.NODE_GLOBAL_VDISTR_LVL1, "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV1_3"},
            {IntentCode.NODE_GLOBAL_HDISTR, "CLK_BUFCE_ROW_FSR_0_CLK_OUT"},
            {IntentCode.NODE_GLOBAL_LEAF, "CLK_LEAF_SITES_15_CLK_LEAF"},
            {IntentCode.INTENT_DEFAULT, "CLK_LEAF_SITES_15_CLK_IN"},
            {IntentCode.NODE_SINGLE, "EE1_E_BEG0"},
        };
        ClockNodeClassifier cl = d.getClassifier();
        Assertions.assertFalse(cl.hasDeviceScopedRules());
        for (Object[] s : samples) {
            String before = cl.classify((IntentCode) s[0], (String) s[1]);
            for (String tile : new String[]{"CLK_REBUF_VERT_VNOC_BAO_TILE", "INT", "CLEM"}) {
                for (String device : new String[]{null, "xcvu3p", "xc2ve3858", "xcvp1902"}) {
                    Assertions.assertEquals(before, cl.classify((IntentCode) s[0], (String) s[1], tile, device));
                }
            }
        }
    }
}
