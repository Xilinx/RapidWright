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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.SiteTypeEnum;

/**
 * Checks the speed grade factors of the UltraScale+ interconnect model at the minimum corners against reference delays:
 * the connection delays of fixed routed connections on the empty xcvu3p, at the reference grade (-2) and at the grades
 * with per-class factors, as reported by the vendor timer. The model is fitted to reproduce each grade's change
 * from -2 (the error of the -2 model itself is not part of the grade factors), so the check compares changes.
 */
public class TestClassSpeedScaleReference {

    // BEGIN REFERENCE DATA
    /**
     * Routed connections of single-sink nets between slices on xcvu3p (50 connections of 3 to 26 nodes): source site,
     * site type and pin, sink site, site type and pin, then the nodes of the route from the source to the sink.
     */
    private static final String[] PATHS = {
        "SLICE_X68Y165 SLICEM D_O SLICE_X68Y165 SLICEM H3 CLEM_X45Y165/CLE_CLE_M_SITE_0_D_O"
            + " INT_X45Y165/INT_NODE_IMUX_45_INT_OUT0 INT_X45Y165/IMUX_W33",
        "SLICE_X94Y116 SLICEL F_O SLICE_X94Y116 SLICEL H6 CLEL_R_X60Y116/CLE_CLE_L_SITE_0_F_O"
            + " INT_X60Y116/INT_NODE_IMUX_21_INT_OUT0 INT_X60Y116/IMUX_E47",
        "SLICE_X42Y182 SLICEM FQ SLICE_X42Y182 SLICEM C2 CLEM_X28Y182/CLE_CLE_M_SITE_0_FQ"
            + " INT_X28Y182/INT_NODE_IMUX_51_INT_OUT0 INT_X28Y182/IMUX_W12",
        "SLICE_X153Y90 SLICEM FQ SLICE_X153Y90 SLICEM H5 CLEM_X97Y90/CLE_CLE_M_SITE_0_FQ"
            + " INT_X97Y90/INT_NODE_IMUX_51_INT_OUT0 INT_X97Y90/IMUX_W39",
        "SLICE_X133Y182 SLICEM DQ SLICE_X133Y182 SLICEM D4 CLEM_X85Y182/CLE_CLE_M_SITE_0_DQ"
            + " INT_X85Y182/INT_NODE_IMUX_38_INT_OUT0 INT_X85Y182/IMUX_W29",
        "SLICE_X102Y147 SLICEM DQ SLICE_X102Y147 SLICEM C4 CLEM_X66Y147/CLE_CLE_M_SITE_0_DQ"
            + " INT_X66Y147/INT_NODE_IMUX_38_INT_OUT0 INT_X66Y147/IMUX_W28",
        "SLICE_X151Y110 SLICEL G_O SLICE_X151Y110 SLICEL A2 CLEL_R_X95Y110/CLE_CLE_L_SITE_0_G_O"
            + " INT_X95Y110/INT_NODE_IMUX_17_INT_OUT1 INT_X95Y110/IMUX_E8",
        "SLICE_X148Y191 SLICEM G_O SLICE_X148Y191 SLICEM C2 CLEM_X94Y191/CLE_CLE_M_SITE_0_G_O"
            + " INT_X94Y191/INT_NODE_IMUX_49_INT_OUT0 INT_X94Y191/IMUX_W12",
        "SLICE_X24Y121 SLICEM H_O SLICE_X24Y121 SLICEM F4 CLEM_X16Y121/CLE_CLE_M_SITE_0_H_O"
            + " INT_X16Y121/INT_NODE_IMUX_58_INT_OUT0 INT_X16Y121/IMUX_W45",
        "SLICE_X52Y36 SLICEL HQ SLICE_X52Y36 SLICEL C2 CLEL_R_X34Y36/CLE_CLE_L_SITE_0_HQ"
            + " INT_X34Y36/INT_NODE_IMUX_24_INT_OUT1 INT_X34Y36/IMUX_E12",
        "SLICE_X7Y30 SLICEL FQ2 SLICE_X7Y30 SLICEL F4 CLEL_R_X4Y30/CLE_CLE_L_SITE_0_FQ2"
            + " INT_X4Y30/INT_NODE_SDQ_44_INT_OUT0 INT_X4Y30/NN1_E_BEG0 INT_X4Y31/INODE_E_1_FT1 INT_X4Y30/IMUX_E45",
        "SLICE_X23Y232 SLICEL FQ2 SLICE_X23Y232 SLICEL E1 CLEL_R_X15Y232/CLE_CLE_L_SITE_0_FQ2"
            + " INT_X15Y232/INT_NODE_SDQ_2_INT_OUT0 INT_X15Y232/INT_INT_SDQ_72_INT_OUT0"
            + " INT_X15Y232/INT_NODE_GLOBAL_11_INT_OUT1 INT_X15Y232/INT_NODE_IMUX_11_INT_OUT0 INT_X15Y232/IMUX_E2",
        "SLICE_X131Y17 SLICEM B_O SLICE_X131Y17 SLICEM C5 CLEM_X84Y17/CLE_CLE_M_SITE_0_B_O"
            + " INT_X84Y17/INT_NODE_IMUX_40_INT_OUT1 INT_X84Y17/BYPASS_W5 INT_X84Y17/INT_NODE_IMUX_48_INT_OUT1"
            + " INT_X84Y17/IMUX_W30",
        "SLICE_X132Y298 SLICEL GMUX SLICE_X132Y298 SLICEL D5 CLEL_R_X84Y298/CLE_CLE_L_SITE_0_GMUX"
            + " INT_X84Y298/INT_NODE_SDQ_15_INT_OUT0 INT_X84Y298/INT_INT_SDQ_73_INT_OUT0"
            + " INT_X84Y298/INT_NODE_GLOBAL_1_INT_OUT1 INT_X84Y298/INT_NODE_IMUX_5_INT_OUT0 INT_X84Y298/IMUX_E31",
        "SLICE_X51Y66 SLICEM EQ SLICE_X51Y66 SLICEM D6 CLEM_X34Y66/CLE_CLE_M_SITE_0_EQ INT_X34Y66/SDQNODE_W_93_FT0"
            + " INT_X34Y67/SS1_W_BEG0 INT_X34Y66/INT_NODE_IMUX_54_INT_OUT0 INT_X34Y66/IMUX_W21",
        "SLICE_X52Y65 SLICEL EMUX SLICE_X52Y66 SLICEL E5 CLEL_R_X34Y65/CLE_CLE_L_SITE_0_EMUX"
            + " INT_X34Y65/INT_NODE_SDQ_38_INT_OUT0 INT_X34Y65/NN1_E_BEG6 INT_X34Y66/INT_NODE_IMUX_20_INT_OUT0"
            + " INT_X34Y66/IMUX_E42",
        "SLICE_X125Y148 SLICEM DQ SLICE_X125Y148 SLICEM G3 CLEM_X81Y148/CLE_CLE_M_SITE_0_DQ"
            + " INT_X81Y148/INT_NODE_IMUX_38_INT_OUT1 INT_X81Y148/BYPASS_W3 INT_X81Y148/INT_NODE_IMUX_42_INT_OUT0"
            + " INT_X81Y148/IMUX_W32",
        "SLICE_X64Y220 SLICEM H_O SLICE_X64Y220 SLICEM GX CLEM_X42Y220/CLE_CLE_M_SITE_0_H_O"
            + " INT_X42Y220/INT_NODE_SDQ_88_INT_OUT0 INT_X42Y220/INT_INT_SDQ_63_INT_OUT1"
            + " INT_X42Y220/INT_NODE_GLOBAL_8_INT_OUT0 INT_X42Y220/INT_NODE_IMUX_52_INT_OUT1 INT_X42Y220/BYPASS_W10",
        "SLICE_X74Y4 SLICEM GQ2 SLICE_X74Y4 SLICEM B3 CLEM_X48Y4/CLE_CLE_M_SITE_0_GQ2"
            + " INT_X48Y4/INT_NODE_SDQ_63_INT_OUT0 INT_X48Y4/INT_INT_SDQ_61_INT_OUT1"
            + " INT_X48Y4/INT_NODE_GLOBAL_15_INT_OUT0 INT_X48Y4/INT_NODE_IMUX_33_INT_OUT0 INT_X48Y4/IMUX_W25",
        "SLICE_X143Y252 SLICEL D_O SLICE_X143Y252 SLICEL F_I CLEL_R_X91Y252/CLE_CLE_L_SITE_0_D_O"
            + " INT_X91Y252/INT_NODE_IMUX_13_INT_OUT0 INT_X91Y252/BYPASS_E9 INT_X91Y252/INT_NODE_IMUX_25_INT_OUT1"
            + " INT_X91Y252/BOUNCE_E_13_FT0",
        "SLICE_X124Y37 SLICEL CMUX SLICE_X124Y37 SLICEL F3 CLEL_R_X80Y37/CLE_CLE_L_SITE_0_CMUX"
            + " INT_X80Y37/INT_NODE_SDQ_42_INT_OUT1 INT_X80Y37/WW1_E_7_FT0 INT_X80Y37/INT_NODE_SDQ_95_INT_OUT0"
            + " INT_X80Y37/INT_INT_SDQ_7_INT_OUT0 INT_X80Y37/INT_NODE_IMUX_27_INT_OUT1 INT_X80Y37/IMUX_E41",
        "SLICE_X34Y142 SLICEL GQ2 SLICE_X34Y142 SLICEL G1 CLEL_R_X22Y142/CLE_CLE_L_SITE_0_GQ2"
            + " INT_X22Y142/INT_NODE_SDQ_15_INT_OUT1 INT_X22Y142/SS1_E_BEG3 INT_X22Y141/INT_NODE_IMUX_8_INT_OUT0"
            + " INT_X22Y141/BYPASS_E9 INT_X22Y141/INODE_E_54_FT0 INT_X22Y142/IMUX_E0",
        "SLICE_X115Y94 SLICEL F_O SLICE_X112Y95 SLICEL C2 CLEL_R_X74Y94/CLE_CLE_L_SITE_0_F_O"
            + " INT_X74Y94/INT_NODE_SDQ_35_INT_OUT1 INT_X74Y94/NN2_E_BEG6 INT_X74Y96/INT_NODE_SDQ_39_INT_OUT0"
            + " INT_X74Y96/WW4_E_BEG6 INT_X72Y96/INT_NODE_SDQ_38_INT_OUT0 INT_X72Y96/SS1_E_BEG6"
            + " INT_X72Y95/INT_NODE_IMUX_24_INT_OUT1 INT_X72Y95/IMUX_E12",
        "SLICE_X157Y202 SLICEL GQ2 SLICE_X157Y202 SLICEL F2 CLEL_R_X100Y202/CLE_CLE_L_SITE_0_GQ2"
            + " INT_X100Y202/INT_NODE_SDQ_13_INT_OUT1 INT_X100Y202/WW2_E_BEG3 INT_X99Y202/INT_NODE_SDQ_16_INT_OUT0"
            + " INT_X99Y202/EE2_E_BEG3 INT_X100Y202/INT_NODE_IMUX_8_INT_OUT1 INT_X100Y202/IMUX_E5",
        "SLICE_X85Y20 SLICEL BQ2 SLICE_X85Y20 SLICEL G6 CLEL_R_X54Y20/CLE_CLE_L_SITE_0_BQ2"
            + " INT_X54Y20/INT_NODE_SDQ_26_INT_OUT0 INT_X54Y20/NN1_E_BEG4 INT_X54Y21/INT_NODE_IMUX_13_INT_OUT1"
            + " INT_X54Y21/BYPASS_E6 INT_X54Y21/INODE_E_9_FT1 INT_X54Y20/IMUX_E46",
        "SLICE_X68Y34 SLICEM AQ2 SLICE_X68Y34 SLICEM G4 CLEM_X45Y34/CLE_CLE_M_SITE_0_AQ2"
            + " INT_X45Y34/INT_NODE_SDQ_79_INT_OUT1 INT_X45Y34/EE2_W_BEG6 INT_X46Y34/INT_NODE_SDQ_84_INT_OUT0"
            + " INT_X46Y34/WW2_W_BEG6 INT_X45Y34/INT_NODE_IMUX_52_INT_OUT1 INT_X45Y34/IMUX_W36",
        "SLICE_X101Y12 SLICEL HQ SLICE_X101Y12 SLICEL F6 CLEL_R_X65Y12/CLE_CLE_L_SITE_0_HQ"
            + " INT_X65Y12/INT_NODE_SDQ_37_INT_OUT0 INT_X65Y12/EE2_E_BEG6 INT_X66Y12/INT_NODE_SDQ_36_INT_OUT0"
            + " INT_X66Y12/WW2_E_BEG6 INT_X65Y12/INT_NODE_IMUX_20_INT_OUT1 INT_X65Y12/IMUX_E35",
        "SLICE_X120Y198 SLICEL GQ2 SLICE_X120Y198 SLICEL H4 CLEL_R_X77Y198/CLE_CLE_L_SITE_0_GQ2"
            + " INT_X77Y198/INT_NODE_SDQ_13_INT_OUT0 INT_X77Y198/WW4_E_BEG2 INT_X75Y198/INT_NODE_SDQ_12_INT_OUT0"
            + " INT_X75Y198/EE4_E_BEG2 INT_X77Y198/INT_NODE_GLOBAL_15_INT_OUT1 INT_X77Y198/INT_NODE_IMUX_23_INT_OUT1"
            + " INT_X77Y198/IMUX_E37",
        "SLICE_X134Y178 SLICEL E_O SLICE_X134Y178 SLICEL F2 CLEL_R_X85Y178/CLE_CLE_L_SITE_0_E_O"
            + " INT_X85Y178/INT_NODE_SDQ_10_INT_OUT0 INT_X85Y178/EE2_E_BEG2 INT_X86Y178/INT_NODE_SDQ_9_INT_OUT0"
            + " INT_X86Y178/WW2_E_BEG2 INT_X85Y178/INT_NODE_IMUX_3_INT_OUT0 INT_X85Y178/IMUX_E5",
        "SLICE_X54Y14 SLICEL FQ SLICE_X56Y14 SLICEM H6 CLEL_R_X35Y14/CLE_CLE_L_SITE_0_FQ"
            + " INT_X35Y14/INT_NODE_SDQ_30_INT_OUT1 INT_X35Y14/EE1_E_BEG5 INT_X36Y14/INT_NODE_SDQ_79_INT_OUT1"
            + " INT_X36Y14/EE2_W_BEG6 INT_X37Y14/INT_NODE_IMUX_56_INT_OUT0 INT_X37Y14/IMUX_W47",
        "SLICE_X69Y121 SLICEL BQ2 SLICE_X69Y121 SLICEL G_I CLEL_R_X45Y121/CLE_CLE_L_SITE_0_BQ2"
            + " INT_X45Y121/INT_NODE_SDQ_28_INT_OUT0 INT_X45Y121/SS2_E_BEG4 INT_X45Y119/INT_NODE_SDQ_24_INT_OUT0"
            + " INT_X45Y119/EE2_E_BEG4 INT_X46Y119/INT_NODE_SDQ_23_INT_OUT1 INT_X46Y119/NN2_E_BEG4"
            + " INT_X46Y121/INT_NODE_SDQ_26_INT_OUT1 INT_X46Y121/WW2_E_BEG5 INT_X45Y121/INT_NODE_IMUX_18_INT_OUT0"
            + " INT_X45Y121/BYPASS_E14",
        "SLICE_X129Y91 SLICEM DQ SLICE_X127Y91 SLICEM EX CLEM_X83Y91/CLE_CLE_M_SITE_0_DQ"
            + " INT_X83Y91/INT_NODE_SDQ_61_INT_OUT0 INT_X83Y91/WW4_W_BEG2 INT_X81Y91/INT_NODE_SDQ_60_INT_OUT0"
            + " INT_X81Y91/EE4_W_BEG2 INT_X83Y91/INT_NODE_SDQ_57_INT_OUT0 INT_X83Y91/WW2_W_BEG2"
            + " INT_X82Y91/INT_NODE_IMUX_35_INT_OUT0 INT_X82Y91/BYPASS_W5 INT_X82Y91/INT_NODE_IMUX_47_INT_OUT1"
            + " INT_X82Y91/BYPASS_W8",
        "SLICE_X112Y236 SLICEL EQ2 SLICE_X112Y236 SLICEL FX CLEL_R_X72Y236/CLE_CLE_L_SITE_0_EQ2"
            + " INT_X72Y236/INT_NODE_SDQ_5_INT_OUT1 INT_X72Y236/EE2_E_BEG2 INT_X73Y236/INT_NODE_SDQ_9_INT_OUT1"
            + " INT_X73Y236/NN2_E_BEG2 INT_X73Y238/INT_NODE_SDQ_13_INT_OUT1 INT_X73Y238/WW2_E_BEG3"
            + " INT_X72Y238/INT_NODE_SDQ_16_INT_OUT1 INT_X72Y238/SS2_E_BEG3 INT_X72Y236/INT_NODE_IMUX_13_INT_OUT0"
            + " INT_X72Y236/BYPASS_E9",
        "SLICE_X20Y13 SLICEL EQ2 SLICE_X20Y13 SLICEL FX CLEL_R_X13Y13/CLE_CLE_L_SITE_0_EQ2"
            + " INT_X13Y13/INT_NODE_SDQ_7_INT_OUT0 INT_X13Y13/SS2_E_BEG1 INT_X13Y11/INT_NODE_SDQ_6_INT_OUT1"
            + " INT_X13Y11/EE2_E_BEG2 INT_X14Y11/INT_NODE_SDQ_9_INT_OUT1 INT_X14Y11/NN2_E_BEG2"
            + " INT_X14Y13/INT_NODE_SDQ_13_INT_OUT1 INT_X14Y13/WW2_E_BEG3 INT_X13Y13/INT_NODE_IMUX_10_INT_OUT0"
            + " INT_X13Y13/BYPASS_E9",
        "SLICE_X11Y269 SLICEM AQ2 SLICE_X15Y267 SLICEL G5 CLEM_X7Y269/CLE_CLE_M_SITE_0_AQ2"
            + " INT_X7Y269/INT_NODE_SDQ_79_INT_OUT0 INT_X7Y269/EE4_W_BEG5 INT_X9Y269/INT_NODE_SDQ_79_INT_OUT0"
            + " INT_X9Y269/SS1_W_BEG5 INT_X9Y268/INT_NODE_SDQ_76_INT_OUT0 INT_X9Y268/INT_INT_SDQ_62_INT_OUT1"
            + " INT_X9Y268/INT_NODE_SDQ_27_INT_OUT1 INT_X9Y268/EE2_E_BEG5 INT_X10Y268/INT_NODE_SDQ_27_INT_OUT1"
            + " INT_X10Y268/SS1_E_BEG5 INT_X10Y267/INT_NODE_IMUX_17_INT_OUT0 INT_X10Y267/IMUX_E38",
        "SLICE_X141Y135 SLICEM GQ SLICE_X142Y130 SLICEM E6 CLEM_X90Y135/CLE_CLE_M_SITE_0_GQ"
            + " INT_X90Y135/INT_NODE_SDQ_73_INT_OUT1 INT_X90Y135/WW2_W_BEG5 INT_X89Y135/INT_NODE_SDQ_77_INT_OUT1"
            + " INT_X89Y135/SS2_W_BEG5 INT_X89Y133/INT_NODE_SDQ_80_INT_OUT0 INT_X89Y133/EE4_W_BEG5"
            + " INT_X91Y133/INT_NODE_SDQ_79_INT_OUT0 INT_X91Y133/SS1_W_BEG5 INT_X91Y132/INT_NODE_SDQ_76_INT_OUT1"
            + " INT_X91Y132/SS2_W_BEG5 INT_X91Y130/INT_NODE_IMUX_52_INT_OUT1 INT_X91Y130/IMUX_W34",
        "SLICE_X128Y89 SLICEL EQ SLICE_X115Y90 SLICEL E_I CLEL_R_X82Y89/CLE_CLE_L_SITE_0_EQ"
            + " INT_X82Y89/INT_NODE_SDQ_46_INT_OUT0 INT_X82Y89/WW4_E_BEG7 INT_X80Y89/WW12_BEG7"
            + " INT_X74Y89/INT_NODE_SDQ_40_INT_OUT0 INT_X74Y89/INT_INT_SDQ_75_INT_OUT0"
            + " INT_X74Y89/INT_NODE_SDQ_86_INT_OUT0 INT_X74Y89/NN1_W_BEG6 INT_X74Y90/INT_NODE_SDQ_83_INT_OUT0"
            + " INT_X74Y90/INT_INT_SDQ_6_INT_OUT0 INT_X74Y90/INT_NODE_IMUX_19_INT_OUT0 INT_X74Y90/BYPASS_E12",
        "SLICE_X155Y137 SLICEL DQ2 SLICE_X155Y137 SLICEL FX CLEL_R_X98Y137/CLE_CLE_L_SITE_0_DQ2"
            + " INT_X98Y137/INT_NODE_SDQ_39_INT_OUT0 INT_X98Y137/EE4_E_BEG6 INT_X100Y137/INT_NODE_SDQ_36_INT_OUT0"
            + " INT_X100Y137/WW2_E_BEG6 INT_X99Y137/INT_NODE_SDQ_34_INT_OUT1 INT_X99Y137/WW2_E_BEG6"
            + " INT_X98Y137/INT_NODE_SDQ_34_INT_OUT0 INT_X98Y137/INT_INT_SDQ_34_INT_OUT1"
            + " INT_X98Y137/INT_NODE_SDQ_82_INT_OUT0 INT_X98Y137/INT_INT_SDQ_6_INT_OUT0"
            + " INT_X98Y137/INT_NODE_IMUX_19_INT_OUT1 INT_X98Y137/BYPASS_E9",
        "SLICE_X36Y24 SLICEM AQ2 SLICE_X36Y24 SLICEM AX CLEM_X24Y24/CLE_CLE_M_SITE_0_AQ2"
            + " INT_X24Y24/INT_NODE_SDQ_82_INT_OUT1 INT_X24Y24/WW4_W_BEG6 INT_X22Y24/WW12_BEG6"
            + " INT_X16Y24/INT_NODE_SDQ_89_INT_OUT1 INT_X16Y24/EE4_W_BEG7 INT_X18Y24/EE12_BEG7"
            + " INT_X24Y24/SDQNODE_W_95_FT0 INT_X24Y25/SS1_W_BEG0 INT_X24Y24/INODE_W_5_FT1 INT_X24Y24/BOUNCE_W_0_FT1",
        "SLICE_X93Y251 SLICEM AQ2 SLICE_X93Y251 SLICEM C2 CLEM_X60Y251/CLE_CLE_M_SITE_0_AQ2"
            + " INT_X60Y251/INT_NODE_SDQ_79_INT_OUT0 INT_X60Y251/NN1_W_BEG5 INT_X60Y252/INT_NODE_SDQ_78_INT_OUT1"
            + " INT_X60Y252/WW1_W_BEG5 INT_X59Y252/INT_NODE_SDQ_34_INT_OUT0 INT_X59Y252/EE1_E_BEG5"
            + " INT_X60Y252/INT_NODE_SDQ_79_INT_OUT0 INT_X60Y252/SS1_W_BEG5 INT_X60Y251/INT_NODE_IMUX_49_INT_OUT0"
            + " INT_X60Y251/IMUX_W12",
        "SLICE_X13Y121 SLICEM AQ SLICE_X22Y122 SLICEM E2 CLEM_X9Y121/CLE_CLE_M_SITE_0_AQ"
            + " INT_X9Y121/INT_NODE_SDQ_65_INT_OUT0 INT_X9Y121/NN1_W_BEG3 INT_X9Y122/INT_NODE_SDQ_65_INT_OUT0"
            + " INT_X9Y122/EE2_W_BEG3 INT_X10Y122/INT_NODE_SDQ_62_INT_OUT1 INT_X10Y122/EE4_W_BEG3"
            + " INT_X12Y122/EE12_BEG3 INT_X18Y122/INT_NODE_SDQ_67_INT_OUT0 INT_X18Y122/WW4_W_BEG3"
            + " INT_X16Y122/INT_NODE_SDQ_64_INT_OUT0 INT_X16Y122/WW2_W_BEG3 INT_X15Y122/INT_NODE_IMUX_41_INT_OUT1"
            + " INT_X15Y122/IMUX_W4",
        "SLICE_X71Y161 SLICEL A_O SLICE_X97Y106 SLICEM D6 CLEL_R_X46Y161/CLE_CLE_L_SITE_0_A_O"
            + " INT_X46Y161/INT_NODE_SDQ_22_INT_OUT1 INT_X46Y161/SS4_E_BEG1 INT_X46Y157/INT_NODE_SDQ_2_INT_OUT1"
            + " INT_X46Y157/EE4_E_BEG1 INT_X48Y157/INT_NODE_SDQ_5_INT_OUT1 INT_X48Y157/SS4_E_BEG2"
            + " INT_X48Y153/EE12_BEG1 INT_X54Y153/SS12_BEG1 INT_X54Y141/SS12_BEG1 INT_X54Y129/INT_NODE_SDQ_5_INT_OUT0"
            + " INT_X54Y129/WW4_E_BEG1 INT_X52Y129/SS12_BEG0 INT_X52Y117/SS12_BEG1 INT_X52Y105/EE12_BEG1"
            + " INT_X58Y105/EE12_BEG2 INT_X64Y105/INT_NODE_SDQ_8_INT_OUT0 INT_X64Y105/INT_INT_SDQ_32_INT_OUT1"
            + " INT_X64Y105/INT_NODE_SDQ_55_INT_OUT1 INT_X64Y105/WW2_W_BEG2 INT_X63Y105/INT_NODE_SDQ_55_INT_OUT1"
            + " INT_X63Y105/NN1_W_BEG2 INT_X63Y106/INT_NODE_IMUX_36_INT_OUT1 INT_X63Y106/IMUX_W21",
        "SLICE_X127Y230 SLICEM B_O SLICE_X131Y252 SLICEM G4 CLEM_X82Y230/CLE_CLE_M_SITE_0_B_O"
            + " INT_X82Y230/INT_NODE_SDQ_64_INT_OUT0 INT_X82Y230/NN4_W_BEG2 INT_X82Y234/INT_NODE_SDQ_61_INT_OUT1"
            + " INT_X82Y234/NN1_W_BEG3 INT_X82Y235/INT_NODE_SDQ_65_INT_OUT1 INT_X82Y235/NN4_W_BEG3"
            + " INT_X82Y239/INT_NODE_SDQ_69_INT_OUT1 INT_X82Y239/EE4_W_BEG4 INT_X84Y239/NN12_BEG4"
            + " INT_X84Y251/INT_NODE_SDQ_73_INT_OUT0 INT_X84Y251/NN1_W_BEG4 INT_X84Y252/INT_NODE_IMUX_44_INT_OUT0"
            + " INT_X84Y252/IMUX_W36",
        "SLICE_X135Y62 SLICEM FQ2 SLICE_X122Y95 SLICEL H5 CLEM_X86Y62/CLE_CLE_M_SITE_0_FQ2"
            + " INT_X86Y62/INT_NODE_SDQ_92_INT_OUT1 INT_X86Y62/NN4_W_BEG0 INT_X86Y66/WW12_BEG0 INT_X80Y66/NN12_BEG1"
            + " INT_X80Y78/NN12_BEG1 INT_X80Y90/SDQNODE_E_2_FT1 INT_X80Y89/NN4_E_BEG7 INT_X80Y94/SDQNODE_E_0_FT1"
            + " INT_X80Y93/NN2_E_BEG7 INT_X80Y95/INT_NODE_SDQ_43_INT_OUT0 INT_X80Y95/WW2_E_BEG7"
            + " INT_X79Y95/INT_NODE_IMUX_26_INT_OUT1 INT_X79Y95/IMUX_E39",
        "SLICE_X134Y272 SLICEL BQ SLICE_X134Y185 SLICEL G3 CLEL_R_X85Y272/CLE_CLE_L_SITE_0_BQ"
            + " INT_X85Y272/INT_NODE_SDQ_6_INT_OUT0 INT_X85Y272/WW4_E_BEG1 INT_X83Y272/SS12_BEG0 INT_X83Y260/SS12_BEG0"
            + " INT_X83Y248/SS12_BEG1 INT_X83Y236/SS12_BEG0 INT_X83Y224/SS12_BEG0 INT_X83Y212/SS12_BEG1"
            + " INT_X83Y200/INT_NODE_SDQ_6_INT_OUT1 INT_X83Y200/SS4_E_BEG2 INT_X83Y196/INT_NODE_SDQ_6_INT_OUT1"
            + " INT_X83Y196/SS4_E_BEG2 INT_X83Y192/INT_NODE_SDQ_6_INT_OUT0 INT_X83Y192/SS2_E_BEG1"
            + " INT_X83Y190/INT_NODE_SDQ_6_INT_OUT1 INT_X83Y190/SS4_E_BEG2 INT_X83Y186/INT_NODE_SDQ_6_INT_OUT0"
            + " INT_X83Y186/SS1_E_BEG1 INT_X83Y185/INT_NODE_SDQ_2_INT_OUT1 INT_X83Y185/EE4_E_BEG1"
            + " INT_X85Y185/INT_NODE_GLOBAL_13_INT_OUT1 INT_X85Y185/INT_NODE_IMUX_20_INT_OUT1 INT_X85Y185/BYPASS_E10"
            + " INT_X85Y185/INT_NODE_IMUX_8_INT_OUT0 INT_X85Y185/IMUX_E32",
        "SLICE_X116Y261 SLICEM CQ SLICE_X88Y239 SLICEM G4 CLEM_X75Y261/CLE_CLE_M_SITE_0_CQ"
            + " INT_X75Y261/INT_NODE_SDQ_81_INT_OUT1 INT_X75Y261/SS4_W_BEG1 INT_X75Y257/WW12_BEG1"
            + " INT_X69Y257/WW12_BEG1 INT_X63Y257/WW12_BEG1 INT_X57Y257/SS12_BEG0 INT_X57Y245/INT_NODE_SDQ_54_INT_OUT1"
            + " INT_X57Y245/SS4_W_BEG2 INT_X57Y241/INT_NODE_SDQ_54_INT_OUT0 INT_X57Y241/SS2_W_BEG1"
            + " INT_X57Y239/INT_NODE_IMUX_34_INT_OUT1 INT_X57Y239/BYPASS_W3 INT_X57Y239/INT_NODE_IMUX_44_INT_OUT0"
            + " INT_X57Y239/IMUX_W36",
        "SLICE_X154Y93 SLICEL GQ SLICE_X158Y64 SLICEM AX CLEL_R_X97Y93/CLE_CLE_L_SITE_0_GQ"
            + " INT_X97Y93/INT_NODE_SDQ_24_INT_OUT0 INT_X97Y93/SS4_E_BEG4 INT_X97Y89/SS12_BEG3 INT_X97Y77/EE12_BEG3"
            + " INT_X103Y77/INT_NODE_SDQ_67_INT_OUT0 INT_X103Y77/SS2_W_BEG3 INT_X103Y75/INT_NODE_SDQ_67_INT_OUT0"
            + " INT_X103Y75/WW4_W_BEG3 INT_X101Y75/SS12_BEG2 INT_X101Y63/INT_NODE_SDQ_66_INT_OUT0"
            + " INT_X101Y63/NN1_W_BEG3 INT_X101Y64/INT_NODE_IMUX_41_INT_OUT1 INT_X101Y64/BYPASS_W4"
            + " INT_X101Y64/INODE_W_1_FT1 INT_X101Y64/BOUNCE_W_0_FT1",
        "SLICE_X15Y102 SLICEL CMUX SLICE_X39Y110 SLICEL H5 CLEL_R_X10Y102/CLE_CLE_L_SITE_0_CMUX"
            + " INT_X10Y102/INT_NODE_SDQ_42_INT_OUT1 INT_X10Y102/NN2_E_BEG7 INT_X10Y104/INT_NODE_SDQ_43_INT_OUT1"
            + " INT_X10Y104/NN4_E_BEG7 INT_X10Y109/EE12_BEG0 INT_X16Y109/EE12_BEG0 INT_X22Y108/EE12_BEG7"
            + " INT_X28Y108/INT_NODE_SDQ_94_INT_OUT0 INT_X28Y108/WW4_W_BEG7 INT_X26Y108/INT_NODE_SDQ_90_INT_OUT1"
            + " INT_X26Y108/NN2_W_BEG7 INT_X26Y110/INT_NODE_SDQ_91_INT_OUT0 INT_X26Y110/EE2_W_BEG7"
            + " INT_X27Y110/INT_NODE_SDQ_88_INT_OUT0 INT_X27Y110/WW1_W_BEG6 INT_X26Y110/INT_NODE_IMUX_24_INT_OUT1"
            + " INT_X26Y110/IMUX_E39",
        "SLICE_X53Y135 SLICEM G_O SLICE_X54Y143 SLICEL B5 CLEM_X35Y135/CLE_CLE_M_SITE_0_G_O"
            + " INT_X35Y135/INT_NODE_SDQ_75_INT_OUT0 INT_X35Y135/NN2_W_BEG4 INT_X35Y137/INT_NODE_SDQ_74_INT_OUT0"
            + " INT_X35Y137/NN1_W_BEG4 INT_X35Y138/INT_NODE_SDQ_69_INT_OUT0 INT_X35Y138/NN2_W_BEG3"
            + " INT_X35Y140/INT_NODE_SDQ_65_INT_OUT0 INT_X35Y140/NN1_W_BEG3 INT_X35Y141/INT_NODE_SDQ_65_INT_OUT1"
            + " INT_X35Y141/NN2_W_BEG3 INT_X35Y143/INT_NODE_SDQ_65_INT_OUT1 INT_X35Y143/INT_INT_SDQ_5_INT_OUT0"
            + " INT_X35Y143/INT_NODE_IMUX_10_INT_OUT1 INT_X35Y143/IMUX_E27",
        "SLICE_X16Y83 SLICEM GQ SLICE_X22Y102 SLICEM C1 CLEM_X11Y83/CLE_CLE_M_SITE_0_GQ"
            + " INT_X11Y83/INT_NODE_SDQ_71_INT_OUT1 INT_X11Y83/EE4_W_BEG4 INT_X13Y83/NN12_BEG4"
            + " INT_X13Y95/INT_NODE_SDQ_73_INT_OUT0 INT_X13Y95/EE4_W_BEG4 INT_X15Y95/INT_NODE_SDQ_71_INT_OUT0"
            + " INT_X15Y95/NN4_W_BEG3 INT_X15Y99/INT_NODE_SDQ_69_INT_OUT1 INT_X15Y99/NN2_W_BEG4"
            + " INT_X15Y101/INT_NODE_SDQ_74_INT_OUT0 INT_X15Y101/NN1_W_BEG4 INT_X15Y102/INT_NODE_IMUX_44_INT_OUT1"
            + " INT_X15Y102/IMUX_W6",
    };

    /** The grades of the reference delays, in the order of {@link #SLOW_MIN} and {@link #FAST_MIN} */
    private static final String[] GRADES = {"1", "2", "2LV", "3"};

    /** Reference connection delays (ps) of {@link #PATHS} at SLOW_MIN for the grades in {@link #GRADES} */
    private static final int[][] SLOW_MIN = {
        {39, 32, 40, 32}, {34, 28, 35, 28}, {50, 41, 52, 38}, {45, 38, 48, 35}, {41, 35, 45, 33}, {41, 35, 45, 33},
        {41, 35, 43, 34}, {47, 39, 49, 36}, {36, 30, 38, 29}, {43, 36, 45, 35}, {62, 60, 73, 58}, {100, 96, 128, 88},
        {65, 61, 77, 53}, {88, 86, 112, 79}, {72, 65, 81, 63}, {61, 58, 69, 58}, {67, 63, 81, 55}, {101, 102, 140, 91},
        {96, 91, 116, 83}, {65, 62, 80, 51}, {90, 86, 97, 83}, {98, 96, 122, 88}, {188, 183, 195, 172},
        {447, 434, 421, 431}, {81, 80, 106, 74}, {107, 104, 114, 100}, {102, 100, 116, 97}, {185, 178, 210, 167},
        {113, 110, 124, 106}, {396, 379, 421, 378}, {175, 172, 189, 163}, {219, 215, 265, 203}, {175, 178, 196, 166},
        {180, 180, 198, 162}, {361, 345, 371, 336}, {232, 228, 235, 204}, {313, 311, 351, 299}, {531, 530, 561, 525},
        {414, 403, 440, 394}, {186, 180, 191, 170}, {378, 368, 388, 347}, {907, 882, 963, 844}, {310, 295, 321, 265},
        {439, 425, 486, 405}, {757, 736, 843, 674}, {853, 814, 874, 794}, {597, 579, 645, 550}, {578, 558, 597, 539},
        {225, 227, 235, 199}, {351, 339, 370, 331},
    };

    /** Reference connection delays (ps) of {@link #PATHS} at FAST_MIN for the grades in {@link #GRADES} */
    private static final int[][] FAST_MIN = {
        {25, 25, 25, 25}, {21, 21, 21, 21}, {30, 30, 30, 30}, {28, 28, 28, 28}, {27, 27, 27, 27}, {27, 27, 27, 27},
        {27, 27, 27, 27}, {29, 29, 29, 29}, {24, 24, 24, 24}, {28, 28, 28, 28}, {49, 49, 49, 49}, {82, 82, 83, 82},
        {44, 44, 48, 44}, {72, 72, 73, 72}, {54, 54, 54, 54}, {48, 48, 48, 48}, {48, 48, 50, 48}, {87, 87, 87, 87},
        {77, 77, 78, 77}, {47, 47, 50, 47}, {68, 68, 61, 68}, {79, 79, 81, 79}, {138, 138, 128, 138},
        {320, 320, 282, 320}, {68, 68, 70, 68}, {78, 78, 68, 78}, {80, 80, 68, 80}, {136, 136, 120, 136},
        {81, 81, 73, 81}, {280, 280, 290, 280}, {133, 133, 108, 133}, {165, 165, 166, 165}, {141, 141, 116, 141},
        {142, 142, 115, 142}, {255, 255, 226, 255}, {168, 168, 137, 168}, {231, 231, 220, 231}, {394, 394, 378, 394},
        {301, 301, 307, 301}, {137, 137, 112, 137}, {272, 272, 250, 272}, {666, 666, 632, 666}, {224, 224, 200, 224},
        {330, 330, 302, 330}, {574, 574, 508, 574}, {591, 591, 581, 591}, {437, 437, 425, 437}, {415, 415, 399, 415},
        {169, 169, 129, 169}, {252, 252, 236, 252},
    };
    // END REFERENCE DATA

    /** A connection: its two site pins and the nodes of its route from the source */
    private static final class Path {
        final SitePinInst source;
        final SitePinInst sink;
        final List<Node> nodes = new ArrayList<>();

        Path(Design design, Map<String, SiteInst> siteInsts, String spec) {
            String[] f = spec.split(" ");
            Net net = design.createNet("path" + design.getNets().size());
            source = net.createPin(f[2], siteInst(design, siteInsts, f[0], f[1]));
            sink = net.createPin(f[5], siteInst(design, siteInsts, f[3], f[4]));
            Device device = design.getDevice();
            for (int i = 6; i < f.length; i++) {
                Node node = device.getNode(f[i]);
                Assertions.assertNotNull(node, f[i]);
                nodes.add(node);
            }
        }

        private static SiteInst siteInst(Design design, Map<String, SiteInst> siteInsts, String site, String type) {
            return siteInsts.computeIfAbsent(site, s -> design.createSiteInst(s, SiteTypeEnum.valueOf(type),
                    design.getDevice().getSite(s)));
        }

        /** The model's delay of the connection: pins, the charged node delays, transitions and fanout per branch */
        float delay(ClassBasedDelayEstimator est) {
            float d = est.getPinDelay(source, sink);
            Node driver = null;
            for (Node node : nodes) {
                if (est.isDelayCharged(node)) {
                    d += est.getDelayOf(node);
                }
                if (driver != null) {
                    d += est.getExtraDelay(driver, node) + est.getFanoutDelay(driver, 1);
                }
                driver = node;
            }
            return d;
        }
    }

    /**
     * Mean absolute error (ps) of the model's change from -2 against the reference's, over {@link #PATHS}, for one grade
     * and corner, with the given parameters
     */
    private static float meanError(Device device, TimingFamily family, InterconnectParams params, List<Path> paths,
                                   int[][] reference, String grade, String label) {
        ClassBasedDelayEstimator ref = family.createDelayEstimator(device, params, SpeedGrade.of("2"), true);
        ClassBasedDelayEstimator est = family.createDelayEstimator(device, params, SpeedGrade.of(grade), true);
        int g = java.util.Arrays.asList(GRADES).indexOf(grade);
        int r = java.util.Arrays.asList(GRADES).indexOf("2");
        float sum = 0;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            float model = paths.get(i).delay(est) - paths.get(i).delay(ref);
            float measured = reference[i][g] - reference[i][r];
            sum += Math.abs(model - measured);
            sb.append(String.format(Locale.ROOT, " %.0f/%.0f", model, measured));
        }
        float mean = sum / paths.size();
        System.out.printf(Locale.ROOT, "CLASS_SPEED_REF %s -%s %s mean |error| %.2f ps; model/reference change per path:%s%n",
                params.getCorner(), grade, label, mean, sb);
        return mean;
    }

    /**
     * At the grades whose minimum-corner delays do not scale in proportion across node classes, the per-class factors
     * follow the reference's change from -2 more closely than the grade's single factor, on connections of all lengths
     */
    @Test
    public void testClassSpeedScalesAgainstReference() {
        Device device = Device.getDevice("xcvu3p");
        TimingFamily family = TimingFamilies.of(device);
        Design design = new Design("ref", "xcvu3p-ffvc1517-2-e");
        Map<String, SiteInst> siteInsts = new HashMap<>();
        List<Path> paths = new ArrayList<>();
        for (String spec : PATHS) {
            paths.add(new Path(design, siteInsts, spec));
        }
        Object[][] cases = {{Corner.SLOW_MIN, "3", SLOW_MIN}, {Corner.SLOW_MIN, "1", SLOW_MIN},
                {Corner.SLOW_MIN, "2LV", SLOW_MIN}, {Corner.FAST_MIN, "2LV", FAST_MIN}};
        float[][] errors = new float[cases.length][];
        for (int k = 0; k < cases.length; k++) {
            Corner corner = (Corner) cases[k][0];
            String grade = (String) cases[k][1];
            InterconnectParams params = ((ClassBasedDelayEstimator) family.createDelayEstimator(device, null, corner,
                    true)).getParams();
            Assertions.assertNotNull(params.getClassSpeedScales(grade), corner + " -" + grade);
            InterconnectParams scalar = params.toBuilder("single factor")
                    .setClassSpeedScales(new String[0], new float[0][]).build();
            errors[k] = new float[]{meanError(device, family, params, paths, (int[][]) cases[k][2], grade, "per-class"),
                    meanError(device, family, scalar, paths, (int[][]) cases[k][2], grade, "single")};
        }
        for (int k = 0; k < cases.length; k++) {
            String what = cases[k][0] + " -" + cases[k][1] + ": " + errors[k][0] + " vs " + errors[k][1];
            Assertions.assertTrue(errors[k][0] < errors[k][1], what);
            // Within a few picoseconds on average; the changes at -2LV are large (up to about 100 ps on long paths)
            Assertions.assertTrue(errors[k][0] < 8f, what);
        }
    }
}
