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

package com.xilinx.rapidwright.timing.family;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.PartNameTools;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.timing.ultrascaleplus.UltraScalePlusTimingFamily;
import com.xilinx.rapidwright.timing.versal.VersalTimingFamily;
import com.xilinx.rapidwright.util.FileTools;

/**
 * Checks the timing data files (see {@link TimingData}).
 */
public class TestTimingData {

    private static void checkChecksums(String name, long interconnect, long cellArcs, long clock) {
        TimingData data = TimingData.get(name);
        Assertions.assertEquals(new HashSet<>(Arrays.asList(TimingData.INTERCONNECT, TimingData.CELL_ARCS,
                TimingData.CLOCK)), new HashSet<>(data.getSectionNames()), name);
        Assertions.assertEquals(Long.toHexString(interconnect),
                Long.toHexString(data.getChecksum(TimingData.INTERCONNECT)), name);
        Assertions.assertEquals(Long.toHexString(cellArcs), Long.toHexString(data.getChecksum(TimingData.CELL_ARCS)),
                name);
        Assertions.assertEquals(Long.toHexString(clock), Long.toHexString(data.getChecksum(TimingData.CLOCK)), name);
    }

    /**
     * The checksums of the data of each section of the timing data files, which change with the data only (not
     * with the format of the files): a change of the data shows here.
     */
    @Test
    public void testChecksums() {
        Assertions.assertAll(
                () -> checkChecksums("ultrascaleplus", 0xfc641f458e1a9e83L, 0xca081f83f7c2580bL, 0x0efd6076d3c6b9bcL),
                () -> checkChecksums("versal_gen1", 0xa077934ba68e339bL, 0xf73555af783aaae0L, 0x792584383cbbf0f7L),
                () -> checkChecksums("versal_gen2", 0x84dcb322dfced79aL, 0xb5e0e2bff21382edL, 0x87596191ac44bf4cL));
    }

    @Test
    public void testDataSets() {
        Assertions.assertEquals(Arrays.asList("ultrascaleplus", "versal_gen1", "versal_gen2"), TimingData.getNames());
        Assertions.assertEquals(String.join(File.separator, "data", "timing", "versal", "versal_gen1_timing.dat"),
                TimingData.getFileName("versal_gen1"));
        Assertions.assertEquals(String.join(File.separator, "data", "timing", "ultrascaleplus",
                "ultrascaleplus_timing.dat"), TimingData.getFileName(UltraScalePlusTimingFamily.DATA_NAME));
        Assertions.assertThrows(IllegalArgumentException.class, () -> TimingData.getFileName("series7"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> TimingData.get("series7"));
        for (String fileName : TimingData.getFileNames()) {
            // Timing data files are data files of the release, downloaded on demand like the device files
            Assertions.assertNotNull(FileTools.getCurrentDataVersion(fileName), fileName);
        }
        Assertions.assertEquals("ultrascaleplus", TimingData.getName(PartNameTools.getPart("xcvu3p")));
        Assertions.assertEquals("versal_gen1", TimingData.getName(PartNameTools.getPart("xcvc1902")));
        Assertions.assertEquals("versal_gen2", TimingData.getName(PartNameTools.getPart("xc2ve3858")));
        // No timing data for the series without a timing model
        Assertions.assertNull(TimingData.getName(PartNameTools.getPart(Device.KCU105)));
        Assertions.assertNull(TimingData.getName(PartNameTools.getPart("xc7a35t")));
        TimingData data = TimingData.get(PartNameTools.getPart("xcvc1902"));
        Assertions.assertSame(TimingData.get("versal_gen1"), data);
        Assertions.assertSame(data, VersalTimingFamily.getTimingData(VersalTimingFamily.Generation.GEN1));
        Assertions.assertEquals("versal_gen1 interconnect v3", data.getDataVersion(TimingData.INTERCONNECT));
        Assertions.assertFalse(data.getProvenance(TimingData.CELL_ARCS).isEmpty());
        Assertions.assertThrows(IllegalArgumentException.class, () -> data.getChecksum("other"));
        // The data of a set is read once
        Assertions.assertSame(data.getInterconnectParams(Corner.FAST_MIN), data.getInterconnectParams(Corner.FAST_MIN));
        Assertions.assertSame(data.getFittedCellArcs(), data.getFittedCellArcs());
        Assertions.assertEquals(data.getChecksum(TimingData.CELL_ARCS), data.getFittedCellArcs().getDataChecksum());
        Assertions.assertNotNull(data.getClockSection());
    }

    @Test
    public void testDataChecksum() {
        // FNV-1a test vectors
        Assertions.assertEquals(0xcbf29ce484222325L, new DataChecksum().getValue());
        Assertions.assertEquals(0xaf63dc4c8601ec8cL, new DataChecksum().addByte('a').getValue());
        // A String adds a terminating 0 byte
        Assertions.assertEquals(new DataChecksum().addByte('a').addByte(0).getValue(), new DataChecksum().add("a").getValue());
    }

    @Test
    public void testUltraScalePlusSpeedScales() {
        // Interconnect factors of -3 and -2LV at the slow corner: the route delays of the critical connections of
        // routed designs re-timed at these grades and at -2 (timing data matching Vivado 2026.1 report_timing)
        InterconnectParams p = UltraScalePlusTimingFamily.getInterconnectParams(Corner.SLOW_MAX);
        Assertions.assertEquals(1f, p.getSpeedScale("2"));
        Assertions.assertEquals(0.961f, p.getSpeedScale("3"));
        Assertions.assertEquals(1.138f, p.getSpeedScale("2LV"));
        // -2LVI inherits the factor of -2LV
        Assertions.assertEquals(p.getSpeedScale("2LV"), p.getSpeedScale("2LVI"));
        // The other grades and corners keep their factors
        Assertions.assertEquals(1.126f, p.getSpeedScale("1"));
        Assertions.assertEquals(0.952f, UltraScalePlusTimingFamily.getInterconnectParams(Corner.SLOW_MIN).getSpeedScale("3"));
        // UltraScale+ fanout delays scale like the other route delays
        Assertions.assertEquals(p.getSpeedScale("3"), p.getFanoutSpeedScale("3"));
    }

    /**
     * The per-class interconnect factors of UltraScale+: only at the minimum corners and only for the grades whose
     * minimum-corner delays do not scale in proportion across node classes (-3 and -1 at SLOW_MIN, -2LV and -1LV at both
     * minimum corners), with -1L, -1M, -1Q and -2LVI as -1 and -2LV; the maximum corners and -2 / -2L keep one factor.
     */
    @Test
    public void testUltraScalePlusClassSpeedScales() {
        for (Corner c : new Corner[]{Corner.SLOW_MAX, Corner.FAST_MAX}) {
            Assertions.assertFalse(UltraScalePlusTimingFamily.getInterconnectParams(c).hasClassSpeedScales(), c.name());
        }
        InterconnectParams sn = UltraScalePlusTimingFamily.getInterconnectParams(Corner.SLOW_MIN);
        InterconnectParams fn = UltraScalePlusTimingFamily.getInterconnectParams(Corner.FAST_MIN);
        for (String g : new String[]{"3", "1", "1L", "1M", "1Q", "2LV", "2LVI", "1LV"}) {
            Assertions.assertNotNull(sn.getClassSpeedScales(g), g);
        }
        for (String g : new String[]{"2", "2L"}) {
            Assertions.assertNull(sn.getClassSpeedScales(g), g);
            Assertions.assertNull(fn.getClassSpeedScales(g), g);
        }
        for (String g : new String[]{"3", "1", "1L"}) {
            Assertions.assertNull(fn.getClassSpeedScales(g), g);
        }
        Assertions.assertArrayEquals(sn.getClassSpeedScales("1"), sn.getClassSpeedScales("1L"));
        Assertions.assertArrayEquals(sn.getClassSpeedScales("2LV"), sn.getClassSpeedScales("2LVI"));
        Assertions.assertArrayEquals(fn.getClassSpeedScales("2LV"), fn.getClassSpeedScales("2LVI"));
        // At -3 the local nodes gain more than the long wires: a bypass entry more than a LUT entry
        float[] f3 = sn.getClassSpeedScales("3");
        int bypass = sn.getNodeClassNames().indexOf("BYPASS");
        int imux = sn.getNodeClassNames().indexOf("IMUX");
        Assertions.assertTrue(f3[bypass] < f3[imux] - 0.2f, f3[bypass] + " " + f3[imux]);
        // The single factors of the grades are unchanged
        Assertions.assertEquals(0.952f, sn.getSpeedScale("3"));
        Assertions.assertEquals(1.048f, sn.getSpeedScale("1"));
    }

    @Test
    public void testVersalData() {
        for (VersalTimingFamily.Generation gen : VersalTimingFamily.Generation.values()) {
            InterconnectParams params = VersalTimingFamily.getInterconnectParams(gen, Corner.SLOW_MAX);
            Assertions.assertEquals(Corner.SLOW_MAX, params.getCorner());
            Assertions.assertEquals(1f, params.getSpeedScale("-2MP"));
            Assertions.assertTrue(params.getAdmissibleLookaheadPerTileX() > 0);
            Assertions.assertTrue(params.getAdmissibleLookaheadPerTileX() < params.getLookaheadPerTileX());
            for (Corner corner : Corner.values()) {
                InterconnectParams p = VersalTimingFamily.getInterconnectParams(gen, corner);
                Assertions.assertEquals(corner, p.getCorner());
                Assertions.assertEquals(params.getNumNodeClasses(), p.getNumNodeClasses());
                // Only the first generation has pin deltas (see testVersalNocPinDeltas)
                Assertions.assertEquals(gen == VersalTimingFamily.Generation.GEN1, p.hasPinDeltas());
            }
            // Fast corners depend less on the speed grade
            Assertions.assertTrue(VersalTimingFamily.getInterconnectParams(gen, Corner.FAST_MIN).getSpeedScale("1LP")
                    < params.getSpeedScale("1LP"));
        }
        Assertions.assertEquals(1.192f, VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1,
                Corner.SLOW_MAX).getSpeedScale("1LP"));
        Assertions.assertEquals(1.123f, VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1,
                Corner.FAST_MIN).getSpeedScale("1LP"));
        Assertions.assertEquals(1.08f, VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1,
                Corner.SLOW_MAX).getFanoutSpeedScale("2HP"));
        Assertions.assertEquals(1.0199f, VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1,
                Corner.SLOW_MAX).getDeviceScale("xcvc1902"));
        Assertions.assertEquals(1.0047f, VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1,
                Corner.SLOW_MIN).getDeviceScale("xcvc1902"));
    }

    /**
     * The Versal gen1 pin deltas: those of the AXI pins of the NoC master unit of the HBM interface, at every corner,
     * larger for the pins the unit takes in than for those it drives, and for its handshake inputs than for its buses.
     * (Before the device factor: see TestVersalDelayEstimator.testNocHbmUnitPinDelays for the delays on a device.)
     */
    @Test
    public void testVersalNocPinDeltas() {
        float[][] expected = {
            // corner: bus input, AWVALID input, output
            {425.3f, 538.2f, 266.1f},
            {286.4f, 379.9f, 165.8f},
            {200.1f, 254.1f, 122.0f},
            {294.8f, 357.4f, 194.6f},
        };
        Corner[] corners = {Corner.SLOW_MAX, Corner.SLOW_MIN, Corner.FAST_MIN, Corner.FAST_MAX};
        for (int i = 0; i < corners.length; i++) {
            InterconnectParams p = VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1, corners[i]);
            Assertions.assertEquals(expected[i][0], p.getSinkPinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_AWADDR_7_"), 1e-3f);
            Assertions.assertEquals(expected[i][0], p.getSinkPinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_WDATA_100_"), 1e-3f);
            Assertions.assertEquals(expected[i][1], p.getSinkPinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_AWVALID"), 1e-3f);
            Assertions.assertEquals(expected[i][2], p.getSourcePinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_RDATA_3_"), 1e-3f);
            Assertions.assertEquals(expected[i][2], p.getSourcePinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_AWREADY"), 1e-3f);
            // A pin has a delta in its own direction only, and the clock pin and slices have none
            Assertions.assertEquals(0f, p.getSourcePinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_AWVALID"));
            Assertions.assertEquals(0f, p.getSinkPinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "IF_NOC_AXI_TOP_AWREADY"));
            Assertions.assertEquals(0f, p.getSinkPinDelta(SiteTypeEnum.NOC_NMU_HBM2E, "CLK"));
            Assertions.assertEquals(0f, p.getSinkPinDelta(SiteTypeEnum.SLICEL, "A1"));
        }
    }

    /**
     * The Versal gen1 pin deltas of hard-block site pins: the delay of the hard-block nodes between such a pin and
     * the interconnect, per site type, pin and corner (here a few XPHY and AI engine interface pins); over the whole
     * data, at every corner, deltas that are never negative and none for slices. The outputs of the first AI engine
     * interface (AIE_PL) have none: their deltas made one device worse.
     */
    @Test
    public void testVersalHardBlockPinDeltas() {
        Corner[] corners = {Corner.SLOW_MAX, Corner.SLOW_MIN, Corner.FAST_MAX, Corner.FAST_MIN};
        float[][] expected = {
            // corner: XPHY CNTVALUEOUT_0_, CNTVALUEOUT_8_, PHY_RDY, Q0_0_ (sources), CNTVALUEIN_0_ (sink),
            // AI engine-ML interface M_TDATA_0_0_ (source), AI engine interface S_TDATA_0_0_ (sink)
            {803.0f, 855.0f, 503.0f, 656.0f, 840.0f, 294.3f, 419.6f},
            {599.0f, 618.0f, 365.0f, 451.7f, 636.2f, 257.5f, 354.3f},
            {592.0f, 627.0f, 380.0f, 485.0f, 594.5f, 265.6f, 352.9f},
            {398.0f, 422.0f, 242.0f, 304.0f, 412.0f, 176.8f, 242.0f},
        };
        for (int i = 0; i < corners.length; i++) {
            InterconnectParams p = VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1, corners[i]);
            Assertions.assertEquals(expected[i][0], p.getSourcePinDelta(SiteTypeEnum.XPHY, "CNTVALUEOUT_0_"), 1e-3f);
            Assertions.assertEquals(expected[i][1], p.getSourcePinDelta(SiteTypeEnum.XPHY, "CNTVALUEOUT_8_"), 1e-3f);
            Assertions.assertEquals(expected[i][2], p.getSourcePinDelta(SiteTypeEnum.XPHY, "PHY_RDY"), 1e-3f);
            Assertions.assertEquals(expected[i][3], p.getSourcePinDelta(SiteTypeEnum.XPHY, "Q0_0_"), 1e-3f);
            Assertions.assertEquals(expected[i][4], p.getSinkPinDelta(SiteTypeEnum.XPHY, "CNTVALUEIN_0_"), 1e-3f);
            Assertions.assertEquals(expected[i][5], p.getSourcePinDelta(SiteTypeEnum.AIE_ML_PL, "M_TDATA_0_0_"), 1e-3f);
            Assertions.assertEquals(expected[i][6], p.getSinkPinDelta(SiteTypeEnum.AIE_PL, "S_TDATA_0_0_"), 1e-3f);
            Assertions.assertEquals(0f, p.getSourcePinDelta(SiteTypeEnum.AIE_PL, "M_TDATA_0_0_"));
            // An output pin has no sink delta, an input pin no source delta
            Assertions.assertEquals(0f, p.getSinkPinDelta(SiteTypeEnum.XPHY, "CNTVALUEOUT_0_"));
            Assertions.assertEquals(0f, p.getSourcePinDelta(SiteTypeEnum.XPHY, "CNTVALUEIN_0_"));
            int pins = 0;
            for (Map<SiteTypeEnum, Map<String, Float>> deltas : Arrays.asList(p.getSourcePinDeltas(), p.getSinkPinDeltas())) {
                Assertions.assertFalse(deltas.containsKey(SiteTypeEnum.SLICEL));
                Assertions.assertFalse(deltas.containsKey(SiteTypeEnum.SLICEM));
                for (Map.Entry<SiteTypeEnum, Map<String, Float>> e : deltas.entrySet()) {
                    for (Map.Entry<String, Float> d : e.getValue().entrySet()) {
                        Assertions.assertTrue(d.getValue() > 0, e.getKey() + "." + d.getKey() + " " + d.getValue());
                        pins++;
                    }
                }
            }
            // About 22,200 source and 1,700 sink pins of the hard-block site types
            Assertions.assertTrue(pins > 23000, corners[i] + " " + pins);
        }
    }

    /**
     * The Versal gen1 direct pin pairs: the pairs of site types between whose pins a connection that does not enter
     * the interconnect takes no pin delta (see TestVersalDelayEstimator.testDirectPinConnectionsTakeNoPinDelays), the
     * same at every corner; none involves the NoC HBM unit, whose pin deltas apply as before. The other data sets have
     * none.
     */
    @Test
    public void testVersalDirectPinPairs() {
        Map<SiteTypeEnum, Set<SiteTypeEnum>> expected = new TreeMap<>();
        for (String pair : DIRECT_PIN_PAIRS) {
            String[] p = pair.split(">");
            expected.computeIfAbsent(SiteTypeEnum.valueOf(p[0]), k -> new TreeSet<>()).add(SiteTypeEnum.valueOf(p[1]));
        }
        for (Corner corner : Corner.values()) {
            InterconnectParams p = VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN1, corner);
            Assertions.assertTrue(p.hasDirectPinPairs(), corner.toString());
            Map<SiteTypeEnum, Set<SiteTypeEnum>> actual = new TreeMap<>();
            for (Map.Entry<SiteTypeEnum, Set<SiteTypeEnum>> e : p.getDirectPinPairs().entrySet()) {
                actual.put(e.getKey(), new TreeSet<>(e.getValue()));
                Assertions.assertNotEquals(SiteTypeEnum.NOC_NMU_HBM2E, e.getKey());
                Assertions.assertFalse(e.getValue().contains(SiteTypeEnum.NOC_NMU_HBM2E));
            }
            Assertions.assertEquals(expected, actual, corner.toString());
            Assertions.assertFalse(VersalTimingFamily.getInterconnectParams(VersalTimingFamily.Generation.GEN2, corner)
                    .hasDirectPinPairs(), corner.toString());
        }
        Assertions.assertFalse(UltraScalePlusTimingFamily.getInterconnectParams(Corner.SLOW_MAX).hasDirectPinPairs());
    }

    /** The direct pin pairs of the Versal gen1 data, SOURCE&gt;SINK site types */
    private static final String[] DIRECT_PIN_PAIRS = {
        "XPHY>XPIOLOGIC", "XPIOLOGIC>XPHY", "XPIOB>XPHY", "XPIOB>XPIOLOGIC", "XPHY>XPIOB", "XPHY>XPIO_VREF",
        "HDIOLOGIC>HDIOB", "GTYP_QUAD>GTYP_REFCLK",
        "BLI_D_GRP4>AIE_PL", "BLI_D_GRP5>AIE_PL", "BLI_D_GRP6>AIE_PL", "BLI_D_GRP7>AIE_PL",
        "BLI_D_GRP4>AIE_ML_PL", "BLI_D_GRP5>AIE_ML_PL", "BLI_D_GRP6>AIE_ML_PL", "BLI_D_GRP7>AIE_ML_PL",
        "BLI_D_GRP4>XPHY", "BLI_D_GRP6>XPHY", "BLI_D_GRP7>XPHY", "BLI_D_GRP6>DDRMC", "BLI_D_GRP7>DDRMC",
        "AIE_PLL>BLI_D_GRP6", "AIE_PLL>BLI_D_GRP5",
        "AIE_INTF_B_TEST>BLI_C_GRP1", "AIE_INTF_B_TEST>BLI_D_GRP4", "AIE_INTF_B_TEST>BLI_D_GRP5",
        "BLI_A_GRP0>AIE_PL", "BLI_A_GRP2>AIE_PL", "BLI_B_GRP0>AIE_PL", "BLI_B_GRP2>AIE_PL", "BLI_C_GRP0>AIE_PL",
        "BLI_C_GRP2>AIE_PL",
        "AIE_ML_PL>BLI_A_GRP0", "AIE_ML_PL>BLI_A_GRP1", "AIE_ML_PL>BLI_B_GRP0", "AIE_ML_PL>BLI_B_GRP1",
        "AIE_ML_PL>BLI_C_GRP0", "AIE_ML_PL>BLI_C_GRP1", "AIE_ML_PL>BLI_D_GRP4", "AIE_ML_PL>BLI_D_GRP5",
        "AIE_ML_PL>BLI_D_GRP6", "AIE_ML_PL>BLI_D_GRP7",
        "DDRMC>XPIOB", "XPIOB>DDRMC", "GCLK_DELAY_SSIT>GCLK_DELAY_SSIT", "GTYP_QUAD>CPM5", "XPIOLOGIC>XPIOB",
    };

    @Test
    public void testNoTimingFolderUnpacked() {
        for (String folder : FileTools.UNPACK_FOLDERS) {
            Assertions.assertFalse(folder.startsWith("timing"), folder);
        }
    }
}
