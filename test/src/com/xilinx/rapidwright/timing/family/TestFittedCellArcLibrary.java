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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.timing.ultrascaleplus.UltraScalePlusTimingFamily;
import com.xilinx.rapidwright.timing.versal.VersalTimingFamily;

/**
 * Checks the lookups of {@link FittedCellArcLibrary} against expected results (fitted_arc_vectors.txt, generated
 * together with the fitted data).
 */
public class TestFittedCellArcLibrary {

    /** Cell types whose arcs are given per configuration with values per speed grade group */
    private static final Set<String> CONFIG_KEYED = new HashSet<>(Arrays.asList("URAM288", "URAM288_BASE", "URAM288E5"));

    private static FittedCellArcLibrary library(String family) {
        switch (family) {
            case "usplus":
                return UltraScalePlusTimingFamily.getInstance().getFittedCellArcs(null);
            case "versal_gen1":
                return VersalTimingFamily.getFittedCellArcs(VersalTimingFamily.Generation.GEN1);
            default:
                return VersalTimingFamily.getFittedCellArcs(VersalTimingFamily.Generation.GEN2);
        }
    }

    private static String nul(String s) {
        return s.equals("-") ? null : s;
    }

    private static String tenths(float[] d) {
        if (d == null) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i++) {
            sb.append(i == 0 ? "" : ",").append(Math.round(d[i] * 10));
        }
        return sb.toString();
    }

    @Test
    public void testAgainstReferenceModel() throws IOException {
        int lookups = 0;
        int configs = 0;
        int factors = 0;
        int categories = 0;
        int graded = 0;
        try (InputStream in = TestFittedCellArcLibrary.class.getResourceAsStream("fitted_arc_vectors.txt");
             BufferedReader br = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            FittedCellArcLibrary lib = null;
            String family = null;
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("#")) continue;
                String[] t = line.split("\t", -1);
                switch (t[0]) {
                    case "F":
                        family = t[1];
                        lib = library(family);
                        break;
                    case "L": {
                        if (CONFIG_KEYED.contains(t[1])) {
                            // Replaced by the arcs per configuration (see testHardBlockArcsAtEachSpeedGrade)
                            break;
                        }
                        Map<String, String> attrs = new HashMap<>();
                        if (!t[9].equals("-")) {
                            // Properties as KEY=VALUE, separated by semicolons
                            for (String kv : t[9].split(";")) {
                                String[] p = kv.split("=", 2);
                                attrs.put(p[0], p[1]);
                            }
                        }
                        FittedCellArcLibrary.Result r = lib.lookup(t[1], t[2], t[3],
                                FittedCellArcLibrary.Role.valueOf(t[4]), t[5], Integer.parseInt(t[6]), t[7],
                                Integer.parseInt(t[8]), attrs, nul(t[10]), nul(t[11]));
                        Assertions.assertEquals(t[12], r.getStatus().name(), family + " " + line);
                        Assertions.assertEquals(t[13], tenths(r.getDelays()), family + " " + line);
                        // Every grade's view finds the same arc; an arc with values of the grade's group (checks and
                        // clock-to-out) has them at the minimum corners only, its maximum corners are these
                        for (List<String> group : lib.getSpeedGradeGroups()) {
                            FittedCellArcLibrary view = lib.forSpeedGrade(group.get(0));
                            FittedCellArcLibrary.Result g = view.lookup(t[1], t[2], t[3],
                                    FittedCellArcLibrary.Role.valueOf(t[4]), t[5], Integer.parseInt(t[6]), t[7],
                                    Integer.parseInt(t[8]), attrs, nul(t[10]), nul(t[11]));
                            String where = family + " -" + group.get(0) + " " + line;
                            Assertions.assertEquals(t[12], g.getStatus().name(), where);
                            if (r.getArc() == null || g.getArc() == r.getArc()) {
                                Assertions.assertSame(r.getArc(), g.getArc(), where);
                                Assertions.assertEquals(t[13], tenths(g.getDelays()), where);
                                continue;
                            }
                            Assertions.assertSame(view.getViewArc(r.getArc()), g.getArc(), where);
                            Assertions.assertEquals(MIN_CORNERS, g.getArc().getOwnCorners(), where);
                            String[] want = t[13].split(",");
                            String[] got = tenths(g.getDelays()).split(",");
                            for (Corner corner : new Corner[]{Corner.SLOW_MAX, Corner.FAST_MAX}) {
                                int c = FittedCellArcLibrary.getDataIndex(corner);
                                Assertions.assertEquals(want[c], got[c], where);
                            }
                            graded++;
                        }
                        lookups++;
                        break;
                    }
                    case "C": {
                        FittedCellArcLibrary.ConfigResult r = lib.config(t[1], t[2], t[3], t[4].equals("-") ? "" : t[4]);
                        Assertions.assertEquals(t[5], r.getStatus().name(), family + " " + line);
                        Assertions.assertEquals(t[6], tenths(r.getDelays()), family + " " + line);
                        configs++;
                        break;
                    }
                    case "S": {
                        float f = lib.getSpeedFactor(t[1], nul(t[2]), t[3], FittedCellArcLibrary.Role.valueOf(t[4]),
                                Integer.parseInt(t[5]));
                        if (t[2].equals("-")) {
                            f = lib.getSpeedFactor(t[1], null, t[3], null, Integer.parseInt(t[5]));
                        }
                        Assertions.assertEquals(Long.parseLong(t[6]), Math.round(f * 1e6), family + " " + line);
                        factors++;
                        break;
                    }
                    case "D": {
                        float f = lib.getDeviceFactor(t[1], t[2], FittedCellArcLibrary.Role.valueOf(t[3]),
                                Integer.parseInt(t[4]));
                        Assertions.assertEquals(Long.parseLong(t[5]), Math.round(f * 1e6), family + " " + line);
                        factors++;
                        break;
                    }
                    case "G":
                        Assertions.assertEquals(t[3], FittedCellArcLibrary.getCategory(t[1], t[2]), line);
                        categories++;
                        break;
                    default:
                        Assertions.fail(line);
                }
            }
        }
        Assertions.assertTrue(lookups > 1000);
        Assertions.assertTrue(configs > 500);
        Assertions.assertTrue(factors > 300);
        Assertions.assertTrue(categories > 100);
        Assertions.assertTrue(graded > 0, "graded " + graded);
    }

    @Test
    public void testSizes() {
        // UltraScale+ and Versal gen1: the fitted arcs, less those of the UltraRAM keys given per configuration, plus the
        // hard-block and UltraRAM arcs with values per speed grade group (Versal gen1: and the XPHY CTRL_CLK -> CNTVALUEOUT arc)
        Assertions.assertAll(
                () -> Assertions.assertEquals(1867 - 115 + 6743, library("usplus").getNumArcs(), "usplus"),
                () -> Assertions.assertEquals(2095, library("usplus").getNumConfigDelays(), "usplus"),
                () -> Assertions.assertEquals(3477 - 48 + 6664 + 1, library("versal_gen1").getNumArcs(), "versal_gen1"),
                () -> Assertions.assertEquals(3066, library("versal_gen2").getNumArcs(), "versal_gen2"));
        Assertions.assertEquals("2", library("usplus").getSpeedRef());
        Assertions.assertEquals("2MP", library("versal_gen1").getSpeedRef());
        Assertions.assertEquals(Arrays.asList(Arrays.asList("2", "2L"), Arrays.asList("1"), Arrays.asList("1L"),
                Arrays.asList("1LV"), Arrays.asList("2LV"), Arrays.asList("3")),
                library("usplus").getSpeedGradeGroups());
        Assertions.assertEquals(Arrays.asList(Arrays.asList("2MP"), Arrays.asList("1LHP"), Arrays.asList("1LP"),
                Arrays.asList("1MP"), Arrays.asList("2LHP"), Arrays.asList("2LP"), Arrays.asList("2MHP"),
                Arrays.asList("3HP")), library("versal_gen1").getSpeedGradeGroups());
        Assertions.assertTrue(library("versal_gen2").getSpeedGradeGroups().isEmpty());
    }

    /** The families whose data has arcs with values per speed grade group */
    private static final String[] GRADED_FAMILIES = {"usplus", "versal_gen1"};

    /**
     * Lower bounds of {@link #testGradedArcsAtEverySpeedGrade()}: the full list of expected lookups generated with the
     * data, of which {@link #USPLUS_SAMPLE} and {@link #VERSAL_GEN1_SAMPLE} are a sample, was checked to be among the
     * lookups of the walk. These are the distinct arcs of the reference data with values per group, the distinct
     * lookups and the distinct arcs with a property of any value that it had.
     */
    private static final int EXISTING_USPLUS = 158;
    private static final int EXISTING_GEN1 = 315;
    private static final int LOOKUPS_USPLUS = 1250;
    private static final int LOOKUPS_GEN1 = 2332;
    private static final int OPEN_USPLUS = 22;
    private static final int OPEN_GEN1 = 6;

    /**
     * Expected lookups of arcs with values per speed grade group, generated together with the data: a sample of them,
     * the first of every line kind and role, the first of every line kind and speed grade group and the first with a
     * property of any value (in the order in which they were generated). Columns are separated by spaces:
     * <ul>
     * <li>V grade group cell site bel role from fromBit to toBit values: an added (hard-block) arc;</li>
     * <li>C grade group cell site bel role from fromBit to toBit configuration values: an arc per configuration
     * (properties A=v;B=w, - for none; ~ for a property a placed cell may have any value of);</li>
     * <li>E grade group cell site bel role from fromBit to toBit logicalFrom logicalTo configuration minValues: an arc
     * of the reference data with values of the group at the minimum corners (SLOW_MIN,FAST_MIN), looked up as a cell
     * of that configuration would be.</li>
     * </ul>
     * Values are the delays scaled to the grade in tenths of a ps, at SLOW_MIN,SLOW_MAX,FAST_MIN,FAST_MAX for V and C.
     */
    private static final String[] USPLUS_SAMPLE = {
        "V 1 1 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,51000,4650,51000",
        "V 1 1 BSCANE2 CONFIG_SITE BSCAN1 COMB INTERNAL_TCK -1 DRCK -1 4650,43000,4650,43000",
        "V 1 1 BSCANE2 CONFIG_SITE BSCAN1 HOLD INTERNAL_TCK -1 TDO -1 10000,9300,10000,9300",
        "V 1 1 BSCANE2 CONFIG_SITE BSCAN1 SETUP INTERNAL_TCK -1 TDO -1 0,0,0,0",
        "V 1 1 CMACE4 CMACE4 CMACE4 RECOVERY RX_CLK -1 CTL_CAUI4_MODE -1 5100,5540,2580,2940",
        "V 1 1 CMACE4 CMACE4 CMACE4 REMOVAL RX_CLK -1 CTL_CAUI4_MODE -1 1730,1600,1440,1270",
        "V 1 1 SYSMONE4 SYSMONE4 SYSMONE4 SET_CLR RESET -1 ADC_DATA 0 7290,11260,4440,6410",
        "V 1L 2 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,51000,4650,51000",
        "V 1LV 3 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,56000,4650,56000",
        "V 2 0 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,51000,4650,51000",
        "V 2LV 4 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,56000,4650,56000",
        "V 3 5 BSCANE2 CONFIG_SITE BSCAN1 CLK_TO_Q INTERNAL_TCK -1 CAPTURE -1 4650,51000,4650,51000",
        "C 1 1 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_B -1 - 2560,3650,1800,2370",
        "C 1 1 URAM288 URAM288 URAM_288K_INST HOLD CLK -1 SLEEP -1 - -860,-950,-670,-740",
        "C 1 1 URAM288 URAM288 URAM_288K_INST SETUP CLK -1 SLEEP -1 - 5250,5480,3250,3360",
        "C 1 1 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 DBITERR_A -1"
                + " CASCADE_ORDER_A=~;EN_ECC_RD_A=~;OREG_A=FALSE;OREG_ECC_A=FALSE 2620,6900,1330,4610",
        "C 1L 2 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_B -1 - 2560,3650,1800,2370",
        "C 1LV 3 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_A -1 OREG_A=FALSE;OREG_ECC_A=FALSE"
                + " 3130,4890,1780,2390",
        "C 2 0 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_B -1 - 2490,3440,1800,2370",
        "C 2 0 URAM288 URAM288 URAM_288K_INST COMB EN_B -1 CAS_OUT_EN_B -1 CASCADE_ORDER_B=FIRST;IREG_PRE_B=~"
                + " 820,2150,610,1560",
        "C 2LV 4 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_A -1 OREG_A=FALSE;OREG_ECC_A=FALSE"
                + " 3130,4660,1780,2390",
        "C 3 5 URAM288 URAM288 URAM_288K_INST CLK_TO_Q CLK -1 RDACCESS_B -1 - 2300,3150,1800,2370",
        "E 1LV 3 DSP_ALU DSP48E2 DSP_ALU CLK_TO_Q CLK -1 ALUMODE10 -1 CLK ALUMODE10"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 3110,1600",
        "E 2LV 4 DSP_ALU DSP48E2 DSP_ALU CLK_TO_Q CLK -1 ALUMODE10 -1 CLK ALUMODE10"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 3110,1600",
        "E 3 5 DSP_ALU DSP48E2 DSP_ALU CLK_TO_Q CLK -1 ALUMODE10 -1 CLK ALUMODE10"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 1890,1430",
        "E 1LV 3 DSP_ALU DSP48E2 DSP_ALU HOLD CLK -1 CEALUMODE -1 CLK CEALUMODE"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 -1010,-520",
        "E 1 1 DSP_ALU DSP48E2 DSP_ALU SETUP CLK -1 CEALUMODE -1 CLK CEALUMODE"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 1600,920",
        "E 1L 2 DSP_ALU DSP48E2 DSP_ALU SETUP CLK -1 CEALUMODE -1 CLK CEALUMODE"
                + " ALUMODEREG=1;CARRYINREG=1;CARRYINSELREG=1;OPMODEREG=1 1600,920",
    };

    /** See {@link #USPLUS_SAMPLE} */
    private static final String[] VERSAL_GEN1_SAMPLE = {
        "V 1LHP 1 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 1000,940,980,930",
        "V 1LHP 1 BUFGCTRL BUFGCTRL BUFGCTRL SETUP I0 -1 CE0 -1 500,650,490,600",
        "V 1LHP 1 CPM5 CPM5 CPM5 CLK_TO_Q CPM5DPLL0INT_CLKIN -1 IFCPM5PLAXI0WDATA 0 2400,8860,2300,7360",
        "V 1LHP 1 CPM5 CPM5 CPM5 COMB CPM5DPLL0INT_CLKIN -1 CPM5RCLK0INT0 -1 16670,16670,11510,11510",
        "V 1LHP 1 CPM5 CPM5 CPM5 SET_CLR IFDPLL0PLTSTPWRDWN -1 IFDPLL0PLTSTLOCKED -1 64000,67000,51880,54460",
        "V 1LHP 1 DCMAC DCMAC DCMAC RECOVERY APB3_CLK -1 APB3_PRESET -1 -370,-130,-370,-310",
        "V 1LHP 1 DCMAC DCMAC DCMAC REMOVAL APB3_CLK -1 APB3_PRESET -1 1470,1400,1320,1180",
        "V 1LP 2 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 1000,940,980,930",
        "V 1MP 3 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 1000,950,950,900",
        "V 2LHP 4 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 980,920,980,930",
        "V 2LP 5 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 980,920,980,930",
        "V 2MHP 6 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 970,910,950,900",
        "V 2MP 0 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 970,910,950,900",
        "V 3HP 7 BUFGCTRL BUFGCTRL BUFGCTRL HOLD I0 -1 CE0 -1 940,900,920,890",
        // the XPHY delay-control clock-to-out, a value per bit: the smallest and largest bit at FAST_MIN, grades whose
        // values differ from the reference grade's at the slow corners (-1LHP, -1MP) or at every corner (-3HP)
        "V 2MP 0 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 0 3630,4830,2520,3660",
        "V 2MP 0 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 9 3390,4970,2410,3790",
        "V 2MP 0 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 28 3990,5200,2860,4110",
        "V 2MP 0 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 53 3490,4640,2490,3540",
        "V 1LHP 1 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 9 3380,5380,2410,3790",
        "V 1MP 3 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 53 3480,5060,2490,3540",
        "V 2LHP 4 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 28 3990,5200,2860,4110",
        "V 3HP 7 XPHY XPHY XPHY CLK_TO_Q CTRL_CLK -1 CNTVALUEOUT 0 3170,4160,2330,3380",
        "C 1LHP 1 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 2290,4120,1480,2360",
        "C 1LHP 1 URAM288E5 URAM288 URAM288 HOLD CLK -1 SLEEP -1 - -1150,-1850,-400,-580",
        "C 1LHP 1 URAM288E5 URAM288 URAM288 SETUP CLK -1 SLEEP -1 - 4420,5150,2540,2920",
        "C 1LHP 1 URAM288E5 URAM288 URAM288 COMB CAS_IN_DBITERR_A -1 CAS_OUT_DBITERR_A -1"
                + " CASCADE_ORDER_DATA_A=MIDDLE;REG_CAS_A=FALSE 1930,2950,1250,1970",
        "C 1LHP 1 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 DBITERR_B -1"
                + " CASCADE_ORDER_DATA_B=LAST;EN_ECC_RD_B=FALSE;OREG_B=~;OREG_ECC_B=FALSE 2650,6740,1690,4020",
        "C 1LP 2 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 2290,4120,1480,2360",
        "C 1MP 3 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 1800,3030,1090,2040",
        "C 2LHP 4 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 2240,3740,1480,2360",
        "C 2LP 5 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 2240,3740,1480,2360",
        "C 2MHP 6 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 1850,2790,1090,2040",
        "C 2MP 0 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 1850,2790,1090,2040",
        "C 3HP 7 URAM288E5 URAM288 URAM288 CLK_TO_Q CLK -1 RDACCESS_A -1 - 1560,2400,1030,1890",
        "E 1LHP 1 FDCE SLICEL AFF SETUP CLK -1 D -1 C D - -5,0",
        "E 1LP 2 FDCE SLICEL AFF SETUP CLK -1 D -1 C D - -5,0",
        "E 2LHP 4 FDCE SLICEL AFF SETUP CLK -1 D -1 C D - -55,0",
        "E 2LP 5 FDCE SLICEL AFF SETUP CLK -1 D -1 C D - -55,0",
        "E 1LHP 1 FDCE BLI_A_GRP0 A_GRP0_CTRL_OFF0 CLK_TO_Q C -1 Q -1 C Q - 2080,1210",
        "E 1LHP 1 FDCE IRI_QUAD_EVEN IMUX0_IMR HOLD C -1 D -1 C D - 4060,2540",
        "E 1MP 3 FDCE IRI_QUAD_EVEN IMUX0_IMR HOLD C -1 D -1 C D - 3010,2190",
        "E 3HP 7 FDCE IRI_QUAD_EVEN IMUX0_IMR HOLD C -1 D -1 C D - 2450,1950",
    };

    /** The group of each grade of the speed grade groups of a library */
    private static Map<String, Integer> groupOf(FittedCellArcLibrary lib) {
        Map<String, Integer> groupOf = new HashMap<>();
        List<List<String>> groups = lib.getSpeedGradeGroups();
        for (int g = 0; g < groups.size(); g++) {
            for (String grade : groups.get(g)) {
                groupOf.put(grade, g);
            }
        }
        return groupOf;
    }

    /** Properties as A=v;B=w, - for none */
    private static Map<String, String> properties(String s) {
        Map<String, String> attrs = new HashMap<>();
        if (!s.equals("-")) {
            for (String kv : s.split(";")) {
                String[] p = kv.split("=", 2);
                attrs.put(p[0], p[1]);
            }
        }
        return attrs;
    }

    /**
     * Checks a sample of the expected lookups of the arcs that have values per speed grade group (see
     * {@link #USPLUS_SAMPLE}): at the speed grade of each, the view of the grade (see
     * {@link FittedCellArcLibrary#forSpeedGrade}) finds the arc, and its scaled delays are the grade's values; a
     * grade without values uses the reference grade's values times the speed grade factors.
     * {@link #testGradedArcsAtEverySpeedGrade()} checks every arc with grade values at every grade.
     */
    @Test
    public void testHardBlockArcsAtEachSpeedGrade() {
        for (String family : GRADED_FAMILIES) {
            FittedCellArcLibrary lib = library(family);
            Map<String, Integer> groupOf = groupOf(lib);
            Set<Integer> groupsSeen = new HashSet<>();
            Set<String> kindsSeen = new HashSet<>();
            for (String line : family.equals("usplus") ? USPLUS_SAMPLE : VERSAL_GEN1_SAMPLE) {
                String[] t = line.split(" ");
                String where = family + " " + line;
                String kind = t[0];
                String grade = t[1];
                int group = Integer.parseInt(t[2]);
                Assertions.assertEquals(group, groupOf.get(grade), where);
                FittedCellArcLibrary view = lib.forSpeedGrade(grade);
                FittedCellArcLibrary.Role role = FittedCellArcLibrary.Role.valueOf(t[6]);
                Map<String, String> attrs = kind.equals("V") ? null
                        : properties(t[kind.equals("C") ? 11 : 13]);
                String logicalFrom = kind.equals("E") ? t[11] : null;
                String logicalTo = kind.equals("E") ? t[12] : null;
                FittedCellArcLibrary.Result r = view.lookup(t[3], nul(t[5]), nul(t[4]), role, t[7],
                        Integer.parseInt(t[8]), t[9], Integer.parseInt(t[10]), attrs, logicalFrom, logicalTo);
                Assertions.assertNotNull(r.getArc(), where);
                Assertions.assertEquals(group, r.getArc().getSpeedGradeGroup(), where);
                String category = FittedCellArcLibrary.getCategory(t[3], nul(t[4]));
                int[] corners = kind.equals("E")
                        ? new int[]{FittedCellArcLibrary.getDataIndex(Corner.SLOW_MIN),
                                FittedCellArcLibrary.getDataIndex(Corner.FAST_MIN)}
                        : new int[]{0, 1, 2, 3};
                StringBuilder sb = new StringBuilder();
                for (int c : corners) {
                    float v = view.scale(r.getDelays()[c], null, grade, t[3], r.getArc(), category, role, c);
                    sb.append(sb.length() > 0 ? "," : "").append(Math.round(v * 10));
                }
                Assertions.assertEquals(t[t.length - 1], sb.toString(), where);
                switch (kind) {
                    case "V":
                        break;
                    case "C": {
                        Assertions.assertEquals(0, r.getMismatch(), where);
                        // A placed cell has one of the property's values where the extracted value set has '~':
                        // every combination of them finds an arc of its own configuration, or none where the arc
                        // does not exist
                        List<String> open = new ArrayList<>();
                        int combinations = 1;
                        for (Map.Entry<String, String> a : attrs.entrySet()) {
                            if (a.getValue().equals("~")) {
                                open.add(a.getKey());
                                combinations *= placedValues(a.getKey()).length;
                            }
                        }
                        for (int q = 0; !open.isEmpty() && q < combinations; q++) {
                            Map<String, String> placed = new HashMap<>(attrs);
                            int rest = q;
                            for (String key : open) {
                                String[] values = placedValues(key);
                                placed.put(key, values[rest % values.length]);
                                rest /= values.length;
                            }
                            FittedCellArcLibrary.Result p = view.lookup(t[3], nul(t[5]), nul(t[4]), role, t[7],
                                    Integer.parseInt(t[8]), t[9], Integer.parseInt(t[10]), placed, null, null);
                            Assertions.assertTrue(p.getArc() == null || p.getMismatch() == 0, where + " " + placed);
                        }
                        break;
                    }
                    case "E":
                        Assertions.assertTrue(role.isCheck() || role == FittedCellArcLibrary.Role.CLK_TO_Q, where);
                        Assertions.assertEquals(MIN_CORNERS, r.getArc().getOwnCorners(), where);
                        break;
                    default:
                        Assertions.fail(where);
                }
                groupsSeen.add(group);
                kindsSeen.add(kind);
                if (attrs != null && attrs.containsValue("~")) {
                    kindsSeen.add("~");
                }
            }
            Assertions.assertEquals(lib.getSpeedGradeGroups().size(), groupsSeen.size(), family + " " + groupsSeen);
            // every line kind, and a configuration with a property of any value
            Assertions.assertEquals(new HashSet<>(Arrays.asList("V", "C", "E", "~")), kindsSeen, family);
        }
        // Versal gen1 -2HP has no values of its own: the reference grade's values times the grade's factors
        FittedCellArcLibrary gen1 = library("versal_gen1");
        int max = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        FittedCellArcLibrary.Result ref = gen1.lookup("CPM5", "CPM5", "CPM5", FittedCellArcLibrary.Role.SETUP,
                "CPM5DPLL0INT_CLKIN", -1, "IFCPM5PLAXI0RDATA", 0, null, null, null);
        Assertions.assertNotNull(ref.getArc());
        Assertions.assertEquals(0, ref.getArc().getSpeedGradeGroup());
        FittedCellArcLibrary.Result hp = gen1.forSpeedGrade("2HP").lookup("CPM5", "CPM5", "CPM5",
                FittedCellArcLibrary.Role.SETUP, "CPM5DPLL0INT_CLKIN", -1, "IFCPM5PLAXI0RDATA", 0, null, null, null);
        Assertions.assertSame(ref.getArc(), hp.getArc());
        String category = FittedCellArcLibrary.getCategory("CPM5", "CPM5");
        float factor = gen1.getSpeedFactor("2HP", "CPM5", hp.getArc(), category, FittedCellArcLibrary.Role.SETUP, max);
        Assertions.assertEquals(gen1.getSpeedFactor("2HP", "CPM5", category, FittedCellArcLibrary.Role.SETUP, max),
                factor);
        Assertions.assertEquals(hp.getDelays()[max] * factor, gen1.scale(hp.getDelays()[max], null, "2HP", "CPM5",
                hp.getArc(), category, FittedCellArcLibrary.Role.SETUP, max), 1e-3f);
        // At -3HP the same arc has the values of its group, without a factor
        FittedCellArcLibrary.Result three = gen1.forSpeedGrade("3HP").lookup("CPM5", "CPM5", "CPM5",
                FittedCellArcLibrary.Role.SETUP, "CPM5DPLL0INT_CLKIN", -1, "IFCPM5PLAXI0RDATA", 0, null, null, null);
        Assertions.assertEquals(7, three.getArc().getSpeedGradeGroup());
        Assertions.assertEquals(1f, gen1.getSpeedFactor("3HP", "CPM5", three.getArc(), category,
                FittedCellArcLibrary.Role.SETUP, max));
        // Cells the data does not have are still missing at every grade
        for (String grade : new String[]{null, "2MP", "3HP", "2HP"}) {
            Assertions.assertEquals(FittedCellArcLibrary.Status.MISSING, gen1.forSpeedGrade(grade).lookup("NOPE", "X",
                    "PCIE50E5", FittedCellArcLibrary.Role.COMB, "A", 0, "P", 0, null, null, null).getStatus());
        }
    }

    /** The configuration of an arc as the properties of a cell, without the pseudo properties @from and @to */
    private static Map<String, String> ownProperties(FittedCellArcLibrary.Arc a) {
        Map<String, String> attrs = new HashMap<>();
        for (int i = 0; i < a.cfgKeys.length; i++) {
            if (!a.cfgKeys[i].startsWith("@")) {
                attrs.put(a.cfgKeys[i], a.cfgValues[i]);
            }
        }
        return attrs;
    }

    /** The value of a configuration key of an arc, null if the arc does not depend on it */
    private static String ownValue(FittedCellArcLibrary.Arc a, String key) {
        for (int i = 0; i < a.cfgKeys.length; i++) {
            if (a.cfgKeys[i].equals(key)) {
                return a.cfgValues[i];
            }
        }
        return null;
    }

    /** Looks an arc up as a cell of the given properties on the arc's BEL and site would, at a pair of bits */
    private static FittedCellArcLibrary.Result lookupAs(FittedCellArcLibrary view, FittedCellArcLibrary.Arc a,
                                                        Map<String, String> attrs, int fromBit, int toBit) {
        String logicalFrom = ownValue(a, "@from");
        String logicalTo = ownValue(a, "@to");
        if (logicalFrom == null && logicalTo != null) {
            // the pseudo properties apply when a logical from pin is given
            logicalFrom = FittedCellArcLibrary.NONE;
        }
        return view.lookup(a.getCellType(), a.getBEL(), a.getSiteType(), a.getRole(), a.getFrom(), fromBit, a.getTo(),
                toBit, attrs, logicalFrom, logicalTo);
    }

    /** The pairs of from and to bits an arc has values of: (-1, -1) and those of its per-bit values */
    private static List<int[]> bitPairs(FittedCellArcLibrary.Arc a) {
        List<int[]> pairs = new ArrayList<>();
        pairs.add(new int[]{-1, -1});
        if (a.rowKeys != null) {
            for (long key : a.rowKeys) {
                if (a.dependsOnFromBit() && a.dependsOnToBit()) {
                    pairs.add(new int[]{(int) (key >> 32), (int) key});
                } else if (a.dependsOnToBit()) {
                    pairs.add(new int[]{-1, (int) key});
                } else {
                    pairs.add(new int[]{(int) key, -1});
                }
            }
        }
        return pairs;
    }

    /** What {@link #walk(String)} visited */
    private static final class Walk {
        /** The arcs with grade values; of them, those with values of the reference group at all corners or at none */
        int arcs;
        int added;
        int existing;
        int other;
        /** The arcs with values of each group */
        int[] arcsWithValues;
        /** The lookups (an arc, a grade, a pair of bits); of them, those that found the arc of the grade's group */
        int lookups;
        int groupLookups;
        /** The lookups that found another arc than the one looked up */
        int shadowed;
        /**
         * The arcs of a group whose corners are not those of their kind: all corners for an added arc, the minimum
         * corners of a check or clock-to-out arc for an arc of the reference data
         */
        int otherCorners;
        /** The lookups of a placed value of a property an UltraRAM arc does not depend on */
        int placed;
        /**
         * The arcs with a property of any value ('~': a placed cell has one of its values); the lookups of each
         * combination of placed values of those properties, and of them those that found no arc, or an arc of another
         * configuration
         */
        int openArcs;
        int openLookups;
        int openNone;
        int openMismatch;
        /** The grades of the speed grade factors without values of their own */
        Set<String> withoutValues = new TreeSet<>();
        /** The first arc counted in otherCorners, shadowed or openMismatch */
        String firstProblem;

        void problem(String where) {
            if (firstProblem == null) {
                firstProblem = where;
            }
        }

        @Override
        public String toString() {
            return "arcs " + arcs + " added " + added + " existing " + existing + " other " + other
                    + " arcsWithValues " + Arrays.toString(arcsWithValues) + " lookups " + lookups + " groupLookups "
                    + groupLookups + " shadowed " + shadowed + " otherCorners " + otherCorners + " placed " + placed
                    + " openArcs " + openArcs + " openLookups " + openLookups + " openNone " + openNone
                    + " openMismatch " + openMismatch + " withoutValues " + withoutValues + " firstProblem "
                    + firstProblem;
        }
    }

    /**
     * Looks every arc with grade values of a family's data up at every speed grade of the data, as a cell of the arc's
     * own configuration on its BEL and site would be, without bits and at the bits of each of its per-bit values, and
     * checks what the view of the grade (see {@link FittedCellArcLibrary#forSpeedGrade}) gives: the arc of the grade's
     * group if the arc has values of that group, else the arc itself; at the corners the found arc owns at that grade
     * its delays without a speed grade factor; at its other corners the reference grade's delays times the factors.
     */
    private static Walk walk(String family) {
        FittedCellArcLibrary lib = library(family);
        List<List<String>> groups = lib.getSpeedGradeGroups();
        Map<String, Integer> groupOf = groupOf(lib);
        Walk w = new Walk();
        w.arcsWithValues = new int[groups.size()];
        List<String> grades = new ArrayList<>();
        for (List<String> group : groups) {
            grades.addAll(group);
        }
        for (String grade : lib.getSpeedGrades()) {
            if (!groupOf.containsKey(grade)) {
                w.withoutValues.add(grade);
                grades.add(grade);
                Assertions.assertTrue(lib.hasSpeedGrade(grade), grade);
                Assertions.assertSame(lib, lib.forSpeedGrade(grade), grade);
            }
        }
        for (String grade : groups.get(0)) {
            Assertions.assertSame(lib, lib.forSpeedGrade(grade), grade);
        }
        for (FittedCellArcLibrary.Arc a : lib.getGradedArcs()) {
            String where = family + " " + a.getCellType() + " " + a.getBEL() + " " + a.getSiteType() + " "
                    + a.getRole() + " " + a.getFrom() + " " + a.getTo() + " " + Arrays.toString(a.cfgKeys) + "="
                    + Arrays.toString(a.cfgValues);
            Assertions.assertNotNull(a.getCellType(), where);
            Assertions.assertEquals(0, a.getSpeedGradeGroup(), where);
            w.arcs++;
            boolean existing = a.getOwnCorners() == 0;
            if (a.getOwnCorners() == ALL_CORNERS) {
                w.added++;
            } else if (existing) {
                w.existing++;
            } else {
                w.other++;
            }
            Map<String, String> attrs = ownProperties(a);
            List<int[]> bits = bitPairs(a);
            String cell = a.getCellType();
            FittedCellArcLibrary.Role role = a.getRole();
            String category = FittedCellArcLibrary.getCategory(cell, a.getSiteType());
            w.arcsWithValues[0]++;
            for (String grade : grades) {
                Integer g = groupOf.get(grade);
                FittedCellArcLibrary view = lib.forSpeedGrade(grade);
                FittedCellArcLibrary.Arc own = view.getViewArc(a);
                // whether the arc found has the values of the grade's group (at the corners it owns)
                boolean ofGroup = g != null && g == 0;
                if (own != a) {
                    Assertions.assertEquals((int) g, own.getSpeedGradeGroup(), where + " -" + grade);
                    // an arc of the reference data has values of other groups at the minimum corners, for checks and
                    // clock-to-out only; an added arc at every corner
                    boolean kindCorners = existing
                            ? own.getOwnCorners() == MIN_CORNERS
                                    && (role.isCheck() || role == FittedCellArcLibrary.Role.CLK_TO_Q)
                            : own.getOwnCorners() == ALL_CORNERS;
                    if (!kindCorners) {
                        w.problem(where + " -" + grade + " corners " + own.getOwnCorners());
                        w.otherCorners++;
                    }
                    if (grade.equals(groups.get(g).get(0))) {
                        w.arcsWithValues[g]++;
                    }
                    ofGroup = true;
                }
                for (int[] b : bits) {
                    String at = where + " -" + grade + " bits " + b[0] + " " + b[1];
                    FittedCellArcLibrary.Result r = lookupAs(view, a, attrs, b[0], b[1]);
                    w.lookups++;
                    if (r.getArc() != own) {
                        w.problem(at + " found another arc");
                        w.shadowed++;
                        continue;
                    }
                    Assertions.assertEquals(FittedCellArcLibrary.Status.EXACT, r.getStatus(), at);
                    Assertions.assertEquals(0, r.getMismatch(), at);
                    if (own != a) {
                        w.groupLookups++;
                    }
                    float[] ref = a.getDelays(b[0], b[1]);
                    float[] d = r.getDelays();
                    for (int c = 0; c < d.length; c++) {
                        float scaled = view.scale(d[c], null, grade, cell, own, category, role, c);
                        if (ofGroup && (own.getOwnCorners() >> c & 1) != 0) {
                            // the grade's own value, without a speed grade factor
                            Assertions.assertEquals(d[c], scaled, at + " corner " + c);
                        } else {
                            // the reference grade's value times the factors of the grade
                            Assertions.assertEquals(ref[c], d[c], at + " corner " + c);
                            Assertions.assertEquals(lib.scale(ref[c], null, grade, cell, a, category, role, c), scaled,
                                    at + " corner " + c);
                        }
                    }
                }
            }
            // A placed cell has one of the property's values where the extracted value set has '~': every combination
            // of them finds an arc of its own configuration, or none where the arc does not exist
            List<String> open = new ArrayList<>();
            int combinations = 1;
            for (Map.Entry<String, String> e : attrs.entrySet()) {
                if (e.getValue().equals("~")) {
                    open.add(e.getKey());
                    combinations *= placedValues(e.getKey()).length;
                }
            }
            if (!open.isEmpty()) {
                w.openArcs++;
            }
            for (int q = 0; !open.isEmpty() && q < combinations; q++) {
                Map<String, String> placed = new HashMap<>(attrs);
                int rest = q;
                for (String key : open) {
                    String[] values = placedValues(key);
                    placed.put(key, values[rest % values.length]);
                    rest /= values.length;
                }
                FittedCellArcLibrary.Result p = lookupAs(lib, a, placed, -1, -1);
                w.openLookups++;
                if (p.getArc() == null) {
                    w.openNone++;
                } else if (p.getMismatch() != 0) {
                    w.problem(where + " " + placed + " mismatch " + p.getMismatch());
                    w.openMismatch++;
                }
            }
            if (CONFIG_KEYED.contains(cell)) {
                // A placed cell has a value for every property: one the arc does not depend on finds an arc of its
                // own configuration
                for (String key : lib.getConfigKeys(cell)) {
                    if (key.startsWith("@") || attrs.containsKey(key)) {
                        continue;
                    }
                    for (String value : placedValues(key)) {
                        Map<String, String> placed = new HashMap<>(attrs);
                        placed.put(key, value);
                        FittedCellArcLibrary.Result p = lookupAs(lib, a, placed, -1, -1);
                        Assertions.assertNotNull(p.getArc(), where + " " + placed);
                        Assertions.assertEquals(0, p.getMismatch(), where + " " + placed);
                        w.placed++;
                    }
                }
            }
        }
        return w;
    }

    /**
     * Checks every arc with values per speed grade group at every speed grade (see {@link #walk(String)}), so that the
     * lookups of the data, not only of a sample, are checked; the checksums of the data (see TestTimingData) pin the
     * values themselves.
     */
    @Test
    public void testGradedArcsAtEverySpeedGrade() {
        for (String family : GRADED_FAMILIES) {
            Walk w = walk(family);
            String where = family + " " + w;
            boolean usplus = family.equals("usplus");
            // the added arcs of testSizes, with values of the reference group at every corner
            Assertions.assertEquals(usplus ? 6743 : 6664 + 1, w.added, where);
            // arcs of the reference data with values of other groups at the minimum corners
            Assertions.assertTrue(w.existing >= (usplus ? EXISTING_USPLUS : EXISTING_GEN1), where);
            Assertions.assertEquals(w.arcs, w.added + w.existing, where);
            Assertions.assertEquals(0, w.other, where);
            Assertions.assertEquals(0, w.otherCorners, where);
            Assertions.assertEquals(0, w.shadowed, where);
            for (int n : w.arcsWithValues) {
                Assertions.assertTrue(n > 0, where);
            }
            Assertions.assertTrue(w.lookups >= (usplus ? LOOKUPS_USPLUS : LOOKUPS_GEN1), where);
            Assertions.assertTrue(w.placed > 0, where);
            // the arcs with a property of any value, and their placed values
            Assertions.assertTrue(w.openArcs >= (usplus ? OPEN_USPLUS : OPEN_GEN1), where);
            Assertions.assertTrue(w.openLookups > w.openArcs, where);
            Assertions.assertEquals(0, w.openMismatch, where);
            Assertions.assertEquals(usplus ? Collections.emptySet() : new TreeSet<>(Arrays.asList("2HP", "2LLI")),
                    w.withoutValues, where);
        }
    }

    /** The values a placed UltraRAM cell can have for a configuration property */
    private static String[] placedValues(String property) {
        if (property.startsWith("CASCADE_ORDER")) return new String[]{"NONE", "FIRST", "MIDDLE", "LAST"};
        if (property.startsWith("RST_MODE")) return new String[]{"SYNC", "ASYNC"};
        return new String[]{"TRUE", "FALSE"};
    }

    /** The corner mask of the two minimum corners */
    private static final int MIN_CORNERS = 1 << FittedCellArcLibrary.getDataIndex(Corner.SLOW_MIN)
            | 1 << FittedCellArcLibrary.getDataIndex(Corner.FAST_MIN);
    /** The corner mask of the four corners */
    private static final int ALL_CORNERS = 0xF;

    /**
     * Walks every arc with grade values at every speed grade of the data: an arc of the reference data that has values
     * of a group (an existing arc) has them at the minimum corners only and only for checks and clock-to-out arcs, and
     * at the maximum corners its delays, scaled to the grade, are those of the reference data scaled by the speed grade
     * factors (the delays without grade values); at the reference grade every arc is the reference data's.
     */
    @Test
    public void testExistingArcsKeepMaxCorners() {
        for (String family : new String[]{"usplus", "versal_gen1"}) {
            FittedCellArcLibrary lib = library(family);
            Assertions.assertSame(lib, lib.forSpeedGrade(null));
            Assertions.assertSame(lib, lib.forSpeedGrade(lib.getSpeedRef()));
            int existing = 0;
            int added = 0;
            for (String grade : lib.getSpeedGrades()) {
                FittedCellArcLibrary view = lib.forSpeedGrade(grade);
                for (FittedCellArcLibrary.Arc a : lib.getGradedArcs()) {
                    FittedCellArcLibrary.Arc own = view.getViewArc(a);
                    if (own == a) {
                        continue;
                    }
                    if (own.getOwnCorners() == ALL_CORNERS) {
                        added++;
                        continue;
                    }
                    existing++;
                    String where = family + " " + grade + " " + a.getCellType() + " " + a.getRole() + " " + a.getFrom()
                            + " " + a.getTo();
                    Assertions.assertEquals(MIN_CORNERS, own.getOwnCorners(), where);
                    Assertions.assertTrue(a.getRole().isCheck() || a.getRole() == FittedCellArcLibrary.Role.CLK_TO_Q,
                            where);
                    String category = FittedCellArcLibrary.getCategory(a.getCellType(), a.getSiteType());
                    for (Corner corner : new Corner[]{Corner.SLOW_MAX, Corner.FAST_MAX}) {
                        int c = FittedCellArcLibrary.getDataIndex(corner);
                        Assertions.assertEquals(a.getDelays(-1, -1)[c], own.getDelays(-1, -1)[c], where);
                        Assertions.assertEquals(
                                lib.scale(a.getDelays(-1, -1)[c], null, grade, a.getCellType(), a, category,
                                        a.getRole(), c),
                                view.scale(own.getDelays(-1, -1)[c], null, grade, a.getCellType(), own, category,
                                        a.getRole(), c), where);
                        if (a.rowKeys != null) {
                            for (long key : a.rowKeys) {
                                Assertions.assertEquals(a.bits.get(key)[c], own.bits.get(key)[c], where + " " + key);
                            }
                        }
                    }
                }
            }
            Assertions.assertTrue(existing > 100, family + " " + existing);
            Assertions.assertTrue(added > 1000, family + " " + added);
        }
    }

    /**
     * The UltraRAM cascades are modelled in part: the clock-to-out of the cascade outputs and the checks of the cascade
     * inputs are in the data, and so are the pass-through arcs of the single-bit cascade inputs (the ECC flags); the
     * pass-through arcs of the cascade buses (a bit of a cascade data input to the same bit of the cascade or data
     * output) are not yet, because they connect each bit only to the same bit.
     */
    @Test
    public void testUltraRamCascadeArcs() {
        for (String[] t : new String[][]{{"usplus", "URAM288"}, {"versal_gen1", "URAM288E5"}}) {
            FittedCellArcLibrary lib = library(t[0]);
            boolean clockToCascade = false;
            boolean cascadeCheck = false;
            for (FittedCellArcLibrary.ArcKey k : lib.getArcKeys(t[1])) {
                if (k.getRole() == FittedCellArcLibrary.Role.CLK_TO_Q && k.getTo().equals("CAS_OUT_DOUT_A")) {
                    clockToCascade = true;
                }
                if (k.getRole() == FittedCellArcLibrary.Role.SETUP && k.getTo().startsWith("CAS_IN_")) {
                    cascadeCheck = true;
                }
                // no pass-through arc of the cascade data bus yet (a follow-up has to change this knowingly)
                Assertions.assertFalse(k.getRole() == FittedCellArcLibrary.Role.COMB
                        && k.getFrom().startsWith("CAS_IN_DOUT") && (k.getTo().startsWith("CAS_OUT_DOUT")
                        || k.getTo().startsWith("DOUT")), t[1] + " " + k.getFrom() + " " + k.getTo());
            }
            Assertions.assertTrue(clockToCascade, t[1]);
            Assertions.assertTrue(cascadeCheck, t[1]);
        }
    }

    /**
     * Versal gen1 XPHY: the clock-to-out of the delay-control count CTRL_CLK -> CNTVALUEOUT[0..53] is one arc with a value
     * per bit and no configuration key (no cell property changes it), found at every speed grade; its values are pinned
     * by rows of {@link #VERSAL_GEN1_SAMPLE}.
     */
    @Test
    public void testXphyDelayControlClockToOut() {
        FittedCellArcLibrary lib = library("versal_gen1");
        Map<String, Integer> groupOf = groupOf(lib);
        Set<Long> allBits = new HashSet<>();
        for (long bit = 0; bit < 54; bit++) {
            allBits.add(bit);
        }
        for (String grade : lib.getSpeedGrades()) {
            String where = "-" + grade;
            FittedCellArcLibrary.Result r = lib.forSpeedGrade(grade).lookup("XPHY", "XPHY", "XPHY",
                    FittedCellArcLibrary.Role.CLK_TO_Q, "CTRL_CLK", -1, "CNTVALUEOUT", 0, null, null, null);
            Assertions.assertNotNull(r.getArc(), where);
            Assertions.assertEquals(FittedCellArcLibrary.Status.EXACT, r.getStatus(), where);
            Assertions.assertEquals(0, r.getMismatch(), where);
            Assertions.assertEquals(0, r.getArc().cfgKeys.length, where);
            // a grade without values of its own uses the reference group's arc (times the grade's factors)
            Assertions.assertEquals(groupOf.getOrDefault(grade, 0).intValue(), r.getArc().getSpeedGradeGroup(), where);
            // values by the to bit: rows of bits 0..53 only; a bit without a row has the arc's own value (the data leaves
            // out the rows equal to it)
            Assertions.assertTrue(r.getArc().dependsOnToBit() && !r.getArc().dependsOnFromBit(), where);
            Assertions.assertFalse(r.getArc().bits.isEmpty(), where);
            Assertions.assertTrue(allBits.containsAll(r.getArc().bits.keySet()), where + " " + r.getArc().bits.keySet());
        }
    }

    @Test
    public void testGatedArcs() {
        // Versal LOOKAHEAD8: the carry input CYB only reaches COUTB while the group's lookahead is off
        FittedCellArcLibrary lib = library("versal_gen1");
        Map<String, String> attrs = new HashMap<>();
        attrs.put("LOOKB", "FALSE");
        attrs.put("LOOKD", "TRUE");
        attrs.put("LOOKF", "TRUE");
        attrs.put("LOOKH", "TRUE");
        FittedCellArcLibrary.Result r = lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB,
                "CYB", -1, "COUTB", -1, attrs, "CYB", "COUTB");
        Assertions.assertNotNull(r.getArc());
        Assertions.assertTrue(r.getDelays()[FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX)] > 0);
        attrs.put("LOOKB", "TRUE");
        r = lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB, "CYB", -1, "COUTB", -1,
                attrs, "CYB", "COUTB");
        Assertions.assertEquals(FittedCellArcLibrary.Status.GATED, r.getStatus());
        Assertions.assertNull(r.getArc());
        // A gate value never seen without the arc (here an unset property) keeps the nearest arc
        attrs.remove("LOOKB");
        r = lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB, "CYB", -1, "COUTB", -1,
                attrs, "CYB", "COUTB");
        Assertions.assertEquals(FittedCellArcLibrary.Status.NEAREST, r.getStatus());
        Assertions.assertNotNull(r.getArc());
        attrs.put("LOOKB", "MAYBE");
        Assertions.assertNotNull(lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB, "CYB",
                -1, "COUTB", -1, attrs, "CYB", "COUTB").getArc());
        // DSP58 output register: no ALU_OUT -> PCOUT path through a DSP whose P is registered
        Map<String, String> p = new HashMap<>();
        p.put("PREG", "1");
        Assertions.assertEquals(FittedCellArcLibrary.Status.GATED, lib.lookup("DSP_OUTPUT58", "DSP_OUTPUT", "DSP58",
                FittedCellArcLibrary.Role.COMB, "ALU_OUT", 0, "PCOUT", 0, p, null, null).getStatus());
        p.put("PREG", "0");
        Assertions.assertNotNull(lib.lookup("DSP_OUTPUT58", "DSP_OUTPUT", "DSP58", FittedCellArcLibrary.Role.COMB,
                "ALU_OUT", 0, "PCOUT", 0, p, null, null).getArc());
        // UltraScale+ DSP48E2: a registered A input has a setup check and no combinational arc, and vice versa
        FittedCellArcLibrary us = library("usplus");
        Map<String, String> dsp = new HashMap<>();
        dsp.put("AREG", "1");
        Assertions.assertNotNull(us.lookup("DSP_A_B_DATA", "DSP_A_B_DATA", "DSP48E2", FittedCellArcLibrary.Role.SETUP,
                "CLK", -1, "A", 0, dsp, null, null).getArc());
        Assertions.assertEquals(FittedCellArcLibrary.Status.GATED, us.lookup("DSP_A_B_DATA", "DSP_A_B_DATA", "DSP48E2",
                FittedCellArcLibrary.Role.COMB, "A", 0, "A2_DATA", 0, dsp, null, null).getStatus());
        dsp.put("AREG", "0");
        Assertions.assertNotNull(us.lookup("DSP_A_B_DATA", "DSP_A_B_DATA", "DSP48E2", FittedCellArcLibrary.Role.COMB,
                "A", 0, "A2_DATA", 0, dsp, null, null).getArc());
        Assertions.assertEquals(FittedCellArcLibrary.Status.GATED, us.lookup("DSP_A_B_DATA", "DSP_A_B_DATA", "DSP48E2",
                FittedCellArcLibrary.Role.SETUP, "CLK", -1, "A", 0, dsp, null, null).getStatus());
    }

    @Test
    public void testArcSpeedFactors() {
        // Versal LOOKAHEAD8: the lookahead arcs to COUTH slow down less from -2MP to -2HP than the cell's other arcs,
        // so they have their own speed grade factors
        FittedCellArcLibrary lib = library("versal_gen1");
        int max = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        FittedCellArcLibrary.Result r = lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB,
                "PROPB", -1, "COUTH", -1, new HashMap<>(), "PROPB", "COUTH");
        FittedCellArcLibrary.Arc arc = r.getArc();
        Assertions.assertNotNull(arc);
        Assertions.assertEquals("LOOKAHEAD8:PROPB:COUTH", FittedCellArcLibrary.getArcScaleKey(arc));
        float cellFactor = lib.getSpeedFactor("2HP", "LOOKAHEAD8", "carry", FittedCellArcLibrary.Role.COMB, max);
        float arcFactor = lib.getSpeedFactor("2HP", "LOOKAHEAD8", arc, "carry", FittedCellArcLibrary.Role.COMB, max);
        Assertions.assertTrue(arcFactor > cellFactor + 0.03f, arcFactor + " " + cellFactor);
        // About 171 ps at -2HP (the reference data), not about 162 ps (the cell type's factor)
        float d = lib.scale(r.getDelays()[max], "xcvp1002", "2HP", "LOOKAHEAD8", arc, "carry",
                FittedCellArcLibrary.Role.COMB, max);
        Assertions.assertEquals(171f, d, 1f);
        Assertions.assertEquals(r.getDelays()[max] * cellFactor, lib.scale(r.getDelays()[max], "xcvp1002", "2HP",
                "LOOKAHEAD8", "carry", FittedCellArcLibrary.Role.COMB, max), 1e-3f);
        // The reference grade has no factors, for arcs either
        Assertions.assertEquals(1f, lib.getSpeedFactor("2MP", "LOOKAHEAD8", arc, "carry",
                FittedCellArcLibrary.Role.COMB, max));
        Assertions.assertEquals(1f, lib.getSpeedFactor(null, "LOOKAHEAD8", arc, "carry",
                FittedCellArcLibrary.Role.COMB, max));
        // An arc that scales like its cell type has no factor of its own and takes the cell type's
        FittedCellArcLibrary.Arc cin = lib.lookup("LOOKAHEAD8", "LOOKAHEAD8", "SLICEL", FittedCellArcLibrary.Role.COMB,
                "CIN", -1, "COUTF", -1, new HashMap<>(), "CIN", "COUTF").getArc();
        Assertions.assertNotNull(cin);
        Assertions.assertEquals(cellFactor, lib.getSpeedFactor("2HP", "LOOKAHEAD8", cin, "carry",
                FittedCellArcLibrary.Role.COMB, max));
        // LUT arcs are shared by the LUT cell types: their key has the wildcard cell type
        FittedCellArcLibrary.Arc lut = library("usplus").lookup("LUT6", "A6LUT", "SLICEL",
                FittedCellArcLibrary.Role.COMB, "A1", -1, "O6", -1, null, "I0", "O").getArc();
        Assertions.assertEquals("*:A1:O6", FittedCellArcLibrary.getArcScaleKey(lut));
    }

    @Test
    public void testConfigSpeedFactors() {
        // UltraScale+ configuration delays do not all scale like the grade's factor of the configuration delays:
        // the connection from a LUT output to the carry chain's S input is slower at -3 than at -2
        FittedCellArcLibrary lib = library("usplus");
        int max = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        FittedCellArcLibrary.ConfigResult r = lib.config("SLICEL", "A6LUT/O6", "CARRY8/S0", "");
        Assertions.assertEquals(FittedCellArcLibrary.ConfigStatus.EXACT, r.getStatus());
        Assertions.assertEquals("config:SLICEL:A6LUT/O6:CARRY8/S0",
                FittedCellArcLibrary.getConfigScaleKey("SLICEL", "A6LUT/O6", "CARRY8/S0"));
        float category = lib.getSpeedFactor("3", null, "config", null, max);
        Assertions.assertTrue(category < 1f, Float.toString(category));
        Assertions.assertTrue(lib.getConfigSpeedFactor("3", r, max) > 1f);
        // About 13 ps at -3 (the reference data), not about 8 ps (the factor of all configuration delays)
        Assertions.assertEquals(13f, lib.scaleConfig(r, "xcvu3p", "3", max), 1f);
        // The reference grade has no factors
        Assertions.assertEquals(r.getDelays()[max], lib.scaleConfig(r, "xcvu3p", null, max), 1e-3f);
        Assertions.assertEquals(r.getDelays()[max], lib.scaleConfig(r, "xcvu3p", "2", max), 1e-3f);
        // An entry without factors of its own (here the default of a site pin) takes those of all configuration
        // delays
        FittedCellArcLibrary.ConfigResult def = lib.config("SLICEL", "NONE/O", "AMUX", "");
        Assertions.assertEquals(FittedCellArcLibrary.ConfigStatus.DEFAULT, def.getStatus());
        Assertions.assertEquals(category, lib.getConfigSpeedFactor("3", def, max));
        Assertions.assertEquals(def.getDelays()[max] * category, lib.scaleConfig(def, "xcvu3p", "3", max), 1e-3f);
    }

    @Test
    public void testCarryOutputLeavingTheSlice() {
        // UltraScale+ CARRY8: the arcs into CO[7] are about 7 ps slower (slow corners) when the slice's output or
        // flip-flop input mux takes CO7 than when CO7 only drives the next CARRY8. The configuration delays from CO7
        // to the mux outputs carry the difference; the delay to the cascade output does not.
        FittedCellArcLibrary lib = library("usplus");
        int max = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        int min = FittedCellArcLibrary.getDataIndex(Corner.FAST_MIN);
        for (String site : new String[]{"SLICEL", "SLICEM"}) {
            Assertions.assertEquals(21f, lib.config(site, "CARRY8/CO7", "COUT", "").getDelays()[max], 0.05f);
            Assertions.assertEquals(57f, lib.config(site, "CARRY8/CO7", "HMUX", "").getDelays()[max], 0.05f);
            Assertions.assertEquals(51f, lib.config(site, "CARRY8/CO7", "HFF/D", "").getDelays()[max], 0.05f);
            // The fast corner has no such difference
            Assertions.assertEquals(16f, lib.config(site, "CARRY8/CO7", "HMUX", "").getDelays()[min], 0.05f);
        }
    }

    @Test
    public void testInternalClockArcs() {
        // RFDC: the fabric data ports are launched by the internal fabric clock
        FittedCellArcLibrary us = library("usplus");
        Assertions.assertNotNull(us.lookup("HSADC", "HSADC", "HSADC", FittedCellArcLibrary.Role.CLK_TO_Q,
                "INTERNAL_FABRIC_CLK0", -1, "DATA_ADC0", 0, null, null, null).getArc());
    }

    @Test
    public void testLookupBasics() {
        FittedCellArcLibrary lib = library("usplus");
        // A LUT's arcs depend on its BEL and physical pins only
        FittedCellArcLibrary.Result r = lib.lookup("LUT6", "A6LUT", "SLICEL", FittedCellArcLibrary.Role.COMB,
                "A1", -1, "O6", -1, null, "I0", "O");
        Assertions.assertEquals(FittedCellArcLibrary.Status.EXACT, r.getStatus());
        Assertions.assertTrue(r.getDelays()[FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX)] > 0);
        Assertions.assertTrue(r.getDelays()[FittedCellArcLibrary.getDataIndex(Corner.FAST_MIN)]
                < r.getDelays()[FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX)]);
        Assertions.assertTrue(lib.lookup("LUT6", "A6LUT", "SLICEL", FittedCellArcLibrary.Role.COMB, "A1", -1, "O6",
                -1, null, null, null).getArc() == r.getArc());
        Assertions.assertEquals(FittedCellArcLibrary.Status.MISSING, lib.lookup("NOPE", "X", "DSP48E2",
                FittedCellArcLibrary.Role.COMB, "A", 0, "P", 0, null, null, null).getStatus());
        // The reference grade has no factors; fast corners do not depend on the grade on UltraScale+
        Assertions.assertEquals(1f, lib.getSpeedFactor("2", "LUT6", "lut", FittedCellArcLibrary.Role.COMB, 1));
        Assertions.assertTrue(lib.getSpeedFactor("1", "LUT6", "lut", FittedCellArcLibrary.Role.COMB,
                FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX)) > 1.1f);
        Assertions.assertEquals(1f, lib.getSpeedFactor("1", "LUT6", "lut", FittedCellArcLibrary.Role.COMB,
                FittedCellArcLibrary.getDataIndex(Corner.FAST_MIN)));
        Assertions.assertEquals("dsp", FittedCellArcLibrary.getCategory("DSP_ALU", "DSP48E2"));
        Assertions.assertEquals("DOUTADOUT", FittedCellArcLibrary.stripBus("DOUTADOUT12"));
        Assertions.assertEquals("DSP/A", FittedCellArcLibrary.normalizeConfigPin("DSP48E2", "DSP/A[3]"));
        Assertions.assertEquals("A1", FittedCellArcLibrary.normalizeConfigPin("SLICEL", "A1"));
    }

    private static final String[] GRADE_STRINGS = {"CELLA", "CELLB", "CLK", "Q", "2", "2L", "3", "other"};

    /**
     * Cell arc data of two clock-to-out arcs: CELLA's with values of the reference grade 2 (speed grade 3 scales
     * category other by 1.5) and, for the grade group {3}, values of its own at the minimum corners only; CELLB's,
     * with per-bit values, with values of the grade groups {2, 2L} and {3} at every corner.
     */
    private static int[] gradeData(boolean graded) {
        List<Integer> ints = new ArrayList<>(Arrays.asList(
                graded ? 0x41524334 : 0x41524333,
                // speed grade factors: grade 3, category other x1.5; no device factors
                1, 6, 1, 7, 15000, 15000, 15000, 15000,
                0,
                2,
                // CELLA CLK -> Q
                1, 0, 0, 1, 2, 3, 0, 0, 100, 200, 50, 80, 0,
                // CELLB CLK -> Q, by to bit: bits 0 and 3
                2, 0, 0, 1, 2, 3, 0, 0, 1000, 2000, 500, 800, 1, 2, 1, 10, 10, 10, 10, 3, -10, 0, 0, 0,
                // no configuration delays
                0));
        if (graded) {
            ints.addAll(Arrays.asList(
                    // groups {2, 2L} and {3}
                    2, 2, 4, 5, 1, 6,
                    // two arcs with grade values; per arc: index difference, other groups x 16 + group 0's corner
                    // mask, then per group: index x 16 + corner mask, the differences at those corners
                    2,
                    // CELLA (arc 0): group 0 owns no corner (factors scale it), group 1 owns the minimum corners
                    // (SLOW_MIN, FAST_MIN: mask 5)
                    1, 16, 21, 20, 10,
                    // CELLB (arc 1): every corner; group 1, its delays and those of its two bits
                    1, 31, 31, 100, 200, 50, 80, 5, 5, 5, 5, 0, 0, 0, 0));
        }
        int[] a = new int[ints.size()];
        for (int i = 0; i < a.length; i++) {
            a[i] = ints.get(i);
        }
        return a;
    }

    private static float[] delays(FittedCellArcLibrary lib, String cell, int toBit) {
        return lib.lookup(cell, "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1, "Q", toBit, null, null,
                null).getDelays();
    }

    @Test
    public void testGradeValues() {
        FittedCellArcLibrary lib = FittedCellArcLibrary.decode("test cellarcs v2", 0, "2", GRADE_STRINGS,
                gradeData(true));
        Assertions.assertEquals(2, lib.getNumArcs());
        Assertions.assertEquals(Arrays.asList(Arrays.asList("2", "2L"), Arrays.asList("3")), lib.getSpeedGradeGroups());
        Assertions.assertEquals(new HashSet<>(Arrays.asList("2", "2L", "3")), lib.getSpeedGrades());
        // The library itself: group 0's values
        Assertions.assertArrayEquals(new float[]{100f, 200f, 50f, 80f}, delays(lib, "CELLB", -1));
        Assertions.assertArrayEquals(new float[]{101f, 201f, 51f, 81f}, delays(lib, "CELLB", 0));
        Assertions.assertArrayEquals(new float[]{99f, 200f, 50f, 80f}, delays(lib, "CELLB", 3));
        Assertions.assertArrayEquals(new float[]{100f, 200f, 50f, 80f}, delays(lib, "CELLB", 5));
        // The reference group and grades of no group are the library itself
        Assertions.assertSame(lib, lib.forSpeedGrade(null));
        Assertions.assertSame(lib, lib.forSpeedGrade("2"));
        Assertions.assertSame(lib, lib.forSpeedGrade("2L"));
        Assertions.assertSame(lib, lib.forSpeedGrade("1"));
        // The view of grade 3: CELLB's values of group 1, CELLA's of the reference grade
        FittedCellArcLibrary three = lib.forSpeedGrade("3");
        Assertions.assertSame(three, lib.forSpeedGrade("3"));
        Assertions.assertSame(three, three.forSpeedGrade("3"));
        Assertions.assertSame(lib, three.forSpeedGrade("2"));
        Assertions.assertArrayEquals(new float[]{110f, 220f, 55f, 88f}, delays(three, "CELLB", -1));
        Assertions.assertArrayEquals(new float[]{101.5f, 201.5f, 51.5f, 81.5f}, delays(three, "CELLB", 0));
        Assertions.assertArrayEquals(new float[]{99f, 200f, 50f, 80f}, delays(three, "CELLB", 3));
        Assertions.assertArrayEquals(new float[]{110f, 220f, 55f, 88f}, delays(three, "CELLB", 5));
        // CELLA: group 1's values at the minimum corners, the reference grade's at the maximum corners
        Assertions.assertArrayEquals(new float[]{12f, 20f, 6f, 8f}, delays(three, "CELLA", -1));
        Assertions.assertArrayEquals(new float[]{10f, 20f, 5f, 8f}, delays(lib, "CELLA", -1));
        // Scaling: an arc with the values of the grade has no speed grade factor at its own corners; at its other
        // corners, and other arcs, keep theirs
        int slowMax = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        int slowMin = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MIN);
        FittedCellArcLibrary.Result b3 = three.lookup("CELLB", "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1,
                "Q", 0, null, null, null);
        Assertions.assertEquals(1, b3.getArc().getSpeedGradeGroup());
        Assertions.assertEquals(201.5f, three.scale(b3.getDelays()[slowMax], "d", "3", "CELLB", b3.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMax));
        FittedCellArcLibrary.Result a3 = three.lookup("CELLA", "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1,
                "Q", -1, null, null, null);
        Assertions.assertEquals(1, a3.getArc().getSpeedGradeGroup());
        Assertions.assertEquals(5, a3.getArc().getOwnCorners());
        Assertions.assertEquals(30f, three.scale(a3.getDelays()[slowMax], "d", "3", "CELLA", a3.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMax));
        Assertions.assertEquals(12f, three.scale(a3.getDelays()[slowMin], "d", "3", "CELLA", a3.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMin));
        // The library's own arc of CELLA owns no corner: the factors scale it at every grade, as without grade values
        FittedCellArcLibrary.Result a0 = lib.lookup("CELLA", "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1,
                "Q", -1, null, null, null);
        Assertions.assertEquals(0, a0.getArc().getSpeedGradeGroup());
        Assertions.assertEquals(0, a0.getArc().getOwnCorners());
        Assertions.assertEquals(15f, lib.scale(a0.getDelays()[slowMin], "d", "3", "CELLA", a0.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMin));
        // The library's own arc of CELLB: exact at the grades of group 0, scaled by the factors at grade 3
        FittedCellArcLibrary.Result b0 = lib.lookup("CELLB", "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1,
                "Q", -1, null, null, null);
        Assertions.assertEquals(0, b0.getArc().getSpeedGradeGroup());
        Assertions.assertEquals(200f, lib.scale(200f, "d", "2L", "CELLB", b0.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMax));
        Assertions.assertEquals(300f, lib.scale(200f, "d", "3", "CELLB", b0.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMax));
        // Unknown cells are missing in every view
        Assertions.assertEquals(FittedCellArcLibrary.Status.MISSING, three.lookup("CELLC", "B", "S",
                FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1, "Q", -1, null, null, null).getStatus());
        // The text has the groups and the grade values
        StringWriter text = new StringWriter();
        lib.writeText(new PrintWriter(text));
        List<String> lines = Arrays.asList(text.toString().split("\\R"));
        Assertions.assertTrue(lines.contains("speedGradeGroup 1 3"), text.toString());
        Assertions.assertTrue(lines.contains("arc CELLB CLK_TO_Q CLK Q bel=* site=* 100 200 50 80 group 0"), text.toString());
        Assertions.assertTrue(lines.contains("  group 1 110 220 55 88"), text.toString());
        Assertions.assertTrue(lines.contains("arc CELLA CLK_TO_Q CLK Q bel=* site=* 10 20 5 8 group 0 corners none"),
                text.toString());
        Assertions.assertTrue(lines.contains("  group 1 12 20 6 8 corners 0 2"), text.toString());
        Assertions.assertTrue(lines.contains("    bit to=0 101.5 201.5 51.5 81.5"), text.toString());
    }

    @Test
    public void testDataWithoutGradeValues() {
        // The same arcs without grade values: every arc is scaled by the factors, as before
        FittedCellArcLibrary lib = FittedCellArcLibrary.decode("test cellarcs v1", 0, "2", GRADE_STRINGS,
                gradeData(false));
        Assertions.assertTrue(lib.getSpeedGradeGroups().isEmpty());
        Assertions.assertSame(lib, lib.forSpeedGrade("3"));
        FittedCellArcLibrary.Result b = lib.lookup("CELLB", "B", "S", FittedCellArcLibrary.Role.CLK_TO_Q, "CLK", -1,
                "Q", 0, null, null, null);
        Assertions.assertEquals(-1, b.getArc().getSpeedGradeGroup());
        int slowMax = FittedCellArcLibrary.getDataIndex(Corner.SLOW_MAX);
        Assertions.assertEquals(301.5f, lib.scale(b.getDelays()[slowMax], "d", "3", "CELLB", b.getArc(), "other",
                FittedCellArcLibrary.Role.CLK_TO_Q, slowMax));
        // Grade values in data without grade values, or the reference grade outside group 0, are refused
        int[] ints = gradeData(true);
        int[] old = ints.clone();
        old[0] = 0x41524333;
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> FittedCellArcLibrary.decode("test", 0, "2", GRADE_STRINGS, old));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> FittedCellArcLibrary.decode("test", 0, "3", GRADE_STRINGS, ints));
    }
}
