/*
 * Copyright (c) 2024, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Eddie Hung, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.util;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.CellPinStaticDefaults;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.design.tools.LUTTools;
import com.xilinx.rapidwright.device.BELPin;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.eco.ECOTools;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFDirection;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFPort;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFTools;
import com.xilinx.rapidwright.rwroute.RWRoute;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.util.ReportRouteStatusResult.NetRouteStatus;
import com.xilinx.rapidwright.util.routestatus.RouteStatusMutator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class TestReportRouteStatus {
    @Test
    public void testReportRouteStatusMain() {
        String path = RapidWrightDCP.getString("picoblaze_ooc_X10Y235.dcp");
        ReportRouteStatus.main(new String[]{path});
    }

    @Test
    public void testReportRouteStatus() {
        Design design = RapidWrightDCP.loadDCP("optical-flow.dcp");
        DesignTools.makePhysNetNamesConsistent(design);
        DesignTools.createMissingSitePinInsts(design);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design);
        Assertions.assertEquals(185994, rrs.logicalNets);
        Assertions.assertEquals(58865, rrs.routableNets);
        Assertions.assertEquals(58865, rrs.unroutedNets);
        Assertions.assertEquals(0, rrs.netsWithRoutingErrors);

        if (FileTools.isVivadoOnPath()) {
            rrs = VivadoTools.reportRouteStatus(design);
            Assertions.assertEquals(185994, rrs.logicalNets);
            Assertions.assertEquals(58865, rrs.routableNets);
            Assertions.assertEquals(58865, rrs.unroutedNets);
            Assertions.assertEquals(0, rrs.netsWithRoutingErrors);
        }
    }

    @Test
    public void testReportRouteStatusNoPins() {
        Design design = new Design("testReportRouteStatusNoPins", "xcvu3p");
        design.createNet("net_with_no_pins");
        Net vcc = design.getVccNet(); // Causes a net to be created
        Net gnd = design.getGndNet(); // Causes a net to be created
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design);
        Assertions.assertEquals(0, rrs.logicalNets);
        Assertions.assertEquals(0, rrs.routableNets);
        Assertions.assertEquals(0, rrs.unroutedNets);
        Assertions.assertEquals(0, rrs.netsWithRoutingErrors);
        EDIFNetlist netlist = design.getNetlist();
        EDIFTools.getStaticNet(vcc.getType(), netlist.getTopHierCellInst(), netlist);
        EDIFTools.getStaticNet(gnd.getType(), netlist.getTopHierCellInst(), netlist);

        if (FileTools.isVivadoOnPath()) {
            rrs = VivadoTools.reportRouteStatus(design);
            Assertions.assertEquals(0, rrs.logicalNets);
            Assertions.assertEquals(0, rrs.routableNets);
            Assertions.assertEquals(0, rrs.unroutedNets);
            Assertions.assertEquals(0, rrs.netsWithRoutingErrors);
        }
    }

    /** The summary printed by Vivado 2026.1's report_route_status for picoblaze_ooc_X10Y235.dcp */
    private static final String PICOBLAZE_OOC_X10Y235_SUMMARY =
            "Design Route Status\n" +
            "                                               :      # nets :\n" +
            "   ------------------------------------------- : ----------- :\n" +
            "   # of logical nets.......................... :         407 :\n" +
            "       # of nets not needing routing.......... :         212 :\n" +
            "           # of internally routed nets........ :         119 :\n" +
            "           # of nets with no loads............ :          27 :\n" +
            "           # of implicitly routed ports....... :          66 :\n" +
            "       # of routable nets..................... :         195 :\n" +
            "           # of nets with explicit gaps....... :           1 :\n" +
            "           # of fully routed nets............. :         195 :\n" +
            "       # of nets with routing errors.......... :           0 :\n" +
            "   ------------------------------------------- : ----------- :";

    /**
     * Designs with the summary printed by Vivado 2026.1's report_route_status, and the statuses
     * (from report_route_status -list_all_nets) of some of their nets.
     */
    public static Stream<Arguments> testReportRouteStatusDesigns() {
        return Stream.of(
                Arguments.of("picoblaze_ooc_X10Y235.dcp", PICOBLAZE_OOC_X10Y235_SUMMARY,
                        new String[]{"clk=GAPS,HIERPORT,HAS_ROUTING",
                                "input_port_a[0]=HIERPORT",
                                "output_port_w[0]=HIERPORT,NOLOADS",
                                "output_port_w[1]=HIERPORT,NOLOADS",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("bug635.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           2 :\n" +
                        "       # of nets not needing routing.......... :           0 :\n" +
                        "       # of routable nets..................... :           2 :\n" +
                        "           # of fully routed nets............. :           2 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("bug709.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :         534 :\n" +
                        "       # of nets not needing routing.......... :         120 :\n" +
                        "           # of internally routed nets........ :         120 :\n" +
                        "       # of routable nets..................... :         414 :\n" +
                        "           # of fully routed nets............. :         414 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("design_with_backslash_2022.1.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           5 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of implicitly routed ports....... :           4 :\n" +
                        "       # of routable nets..................... :           1 :\n" +
                        "           # of fully routed nets............. :           1 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"a=HIERPORT",
                                "b=HIERPORT"}),
                Arguments.of("ramb18.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          96 :\n" +
                        "       # of nets not needing routing.......... :          47 :\n" +
                        "           # of internally routed nets........ :          47 :\n" +
                        "       # of routable nets..................... :          49 :\n" +
                        "           # of fully routed nets............. :          49 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("reduce_or_routed_7overlaps.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :         524 :\n" +
                        "       # of nets not needing routing.......... :         264 :\n" +
                        "           # of internally routed nets........ :          44 :\n" +
                        "           # of implicitly routed ports....... :         220 :\n" +
                        "       # of routable nets..................... :         260 :\n" +
                        "           # of fully routed nets............. :         252 :\n" +
                        "       # of nets with routing errors.......... :           8 :\n" +
                        "           # of nets with resource conflicts.. :           8 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"clk=HIERPORT",
                                "clken=HIERPORT",
                                "pipe_reg_n_0_[0][148]=CONFLICTS,HAS_ROUTING",
                                "pipe_reg_n_0_[0][150]=CONFLICTS,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of fully routed nets............. :           4 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_pip.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          21 :\n" +
                        "       # of nets not needing routing.......... :          10 :\n" +
                        "           # of internally routed nets........ :          10 :\n" +
                        "       # of routable nets..................... :          11 :\n" +
                        "           # of fully routed nets............. :          11 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("inout.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          13 :\n" +
                        "       # of nets not needing routing.......... :           5 :\n" +
                        "           # of internally routed nets........ :           5 :\n" +
                        "       # of routable nets..................... :           8 :\n" +
                        "           # of fully routed nets............. :           8 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=INTRASITE"}),
                Arguments.of("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        1505 :\n" +
                        "       # of nets with no placed pins.......... :           1 :\n" +
                        "       # of nets not needing routing.......... :         697 :\n" +
                        "           # of internally routed nets........ :         476 :\n" +
                        "           # of nets with no loads............ :         188 :\n" +
                        "           # of implicitly routed ports....... :          33 :\n" +
                        "       # of routable nets..................... :         805 :\n" +
                        "           # of unrouted nets................. :          33 :\n" +
                        "           # of fully routed nets............. :         772 :\n" +
                        "       # of nets with routing errors.......... :           2 :\n" +
                        "           # of nets with some unplaced pins.. :           2 :\n" +
                        "           # of nets with some unrouted pins.. :           2 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC1=UNPLACED_ALL,UNPLACED,PARTIAL",
                                "clk=UNPLACED_ALL,UNPLACED,PARTIAL",
                                "GLOBAL_LOGIC0=UNROUTED",
                                "picoblaze_0_12/output_port_y[0]=UNROUTED",
                                "picoblaze_0_13/output_port_z[0]=HIERPORT,NOLOADS",
                                "picoblaze_0_13/output_port_z[1]=HIERPORT,NOLOADS",
                                "picoblaze_0_12/output_port_w[0]=NOLOADS",
                                "picoblaze_0_12/output_port_w[1]=NOLOADS"}),
                Arguments.of("bug701.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :         104 :\n" +
                        "       # of nets not needing routing.......... :          67 :\n" +
                        "           # of internally routed nets........ :          64 :\n" +
                        "       # of routable nets..................... :          37 :\n" +
                        "           # of unrouted nets................. :          34 :\n" +
                        "           # of fully routed nets............. :           3 :\n" +
                        "       # of nets with routing errors.......... :           3 :\n" +
                        "           # of nets with no driver........... :           3 :\n" +
                        "           # of nets with some unrouted pins.. :           3 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=UNROUTED",
                                "GLOBAL_LOGIC1=UNROUTED",
                                "adder/ce=PARTIAL,NODRIVER",
                                "adder/clk=PARTIAL,NODRIVER"}),
                Arguments.of("gnl_2_4_3_1.3_gnl_3000_07_3_80_80_placed.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        4738 :\n" +
                        "       # of nets not needing routing.......... :        4736 :\n" +
                        "           # of internally routed nets........ :        1656 :\n" +
                        "           # of nets with no loads............ :        2962 :\n" +
                        "           # of implicitly routed ports....... :         118 :\n" +
                        "       # of routable nets..................... :           2 :\n" +
                        "           # of unrouted nets................. :           2 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=UNROUTED",
                                "GLOBAL_LOGIC1=UNROUTED",
                                "clk=HIERPORT",
                                "op[0]=HIERPORT,NOLOADS",
                                "LUT6_2_10/O5=NOLOADS",
                                "LUT6_2_10/O6=NOLOADS"}),
                Arguments.of("hwct_pr1.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        2060 :\n" +
                        "       # of nets not needing routing.......... :        1125 :\n" +
                        "           # of internally routed nets........ :         571 :\n" +
                        "           # of nets with no loads............ :          40 :\n" +
                        "           # of implicitly routed ports....... :         514 :\n" +
                        "       # of routable nets..................... :         935 :\n" +
                        "           # of nets with fixed routing....... :         930 :\n" +
                        "           # of unrouted nets................. :           5 :\n" +
                        "           # of fully routed nets............. :         930 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"M_AXIS_rp_2_s_0_tready=HIERPORT",
                                "M_AXIS_rp_2_s_1_tready=HIERPORT",
                                "GLOBAL_LOGIC0=LOCKED_NODES,HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=LOCKED_NODES,HAS_ROUTING,ROUTED",
                                "clock_isolation/decouple_status_sync_s/inst/xsingle/syncstages_ff[3]=HIERPORT,NOLOADS",
                                "dfx_decoupler/U0/rp_in_0_TVALID=HIERPORT,NOLOADS"}),
                Arguments.of("microblazeAndILA_3pblocks.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        8682 :\n" +
                        "       # of nets not needing routing.......... :        3680 :\n" +
                        "           # of internally routed nets........ :        3591 :\n" +
                        "           # of nets with no loads............ :          89 :\n" +
                        "       # of routable nets..................... :        5002 :\n" +
                        "           # of fully routed nets............. :        5002 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_inst/s_bscan_tms=NOLOADS",
                                "dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_switch/m_bscan_capture[0]=NOLOADS",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("picoblaze_partial.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :      147009 :\n" +
                        "       # of nets not needing routing.......... :       58434 :\n" +
                        "           # of internally routed nets........ :       47124 :\n" +
                        "           # of nets with no loads............ :       11132 :\n" +
                        "           # of implicitly routed ports....... :         178 :\n" +
                        "       # of routable nets..................... :       88575 :\n" +
                        "           # of unrouted nets................. :       12144 :\n" +
                        "           # of fully routed nets............. :       76431 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"picoblaze_0_12/output_port_y[0]=UNROUTED",
                                "picoblaze_0_12/output_port_y[1]=UNROUTED",
                                "clkin=HIERPORT",
                                "picoblaze_0_47/output_port_z[0]=HIERPORT,NOLOADS",
                                "picoblaze_0_12/output_port_w[0]=NOLOADS",
                                "picoblaze_0_12/output_port_w[1]=NOLOADS",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("bnn.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :       11338 :\n" +
                        "       # of nets not needing routing.......... :        5454 :\n" +
                        "           # of internally routed nets........ :        4585 :\n" +
                        "           # of nets with no loads............ :         590 :\n" +
                        "           # of implicitly routed ports....... :         279 :\n" +
                        "       # of routable nets..................... :        5884 :\n" +
                        "           # of unrouted nets................. :        5884 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=UNROUTED",
                                "GLOBAL_LOGIC1=UNROUTED",
                                "ap_clk=HIERPORT",
                                "ap_ctrl_start=HIERPORT",
                                "bd_0_i/hls_inst/inst/add_ln838_reg_1562_reg/ACOUT[0]=NOLOADS",
                                "bd_0_i/hls_inst/inst/add_ln838_reg_1562_reg/ACOUT[10]=NOLOADS"}),
                // (the clock reaches the flip-flops of Versal slices through FF_CLK_MOD, whose site
                // PIPs are not stored)
                Arguments.of("versal_slr_crossing.dcp",
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :       44332 :\n" +
                        "       # of nets not needing routing.......... :       42321 :\n" +
                        "           # of internally routed nets........ :       34112 :\n" +
                        "           # of nets with no loads............ :        7968 :\n" +
                        "           # of implicitly routed ports....... :         241 :\n" +
                        "       # of routable nets..................... :        2011 :\n" +
                        "           # of fully routed nets............. :        2011 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"clk=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"})
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    public void testReportRouteStatusDesigns(String dcp, String vivadoSummary, String[] netStatuses) {
        Design design = RapidWrightDCP.loadDCP(dcp);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(vivadoSummary, rrs.toString());
        // The summary only is the same
        Assertions.assertEquals(vivadoSummary, ReportRouteStatus.reportRouteStatus(design).toString());
        assertNetStatuses(rrs, netStatuses);
    }

    /**
     * Designs with seeded mutations (see {@link RouteStatusMutator}), with the summary printed by
     * Vivado 2026.1's report_route_status for the mutated design, and the statuses of some nets.
     */
    public static Stream<Arguments> testReportRouteStatusMutated() {
        return Stream.of(
                // A net with two drivers: Vivado reports the other driver's pin as unrouted (and
                // conflicting with the net it was taken from), not the net as multiply driven
                Arguments.of("routethru_pip.dcp", "multidriver:1", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          21 :\n" +
                        "       # of nets not needing routing.......... :          11 :\n" +
                        "           # of internally routed nets........ :          10 :\n" +
                        "       # of routable nets..................... :          10 :\n" +
                        "           # of fully routed nets............. :           9 :\n" +
                        "       # of nets with routing errors.......... :           2 :\n" +
                        "           # of nets with no driver........... :           1 :\n" +
                        "           # of nets with some unrouted pins.. :           1 :\n" +
                        "           # of nets with resource conflicts.. :           2 :\n" +
                        "           # of nets with antennas/islands.... :           1 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"S_IBUF[0]=PARTIAL,CONFLICTS,HAS_ROUTING",
                                "S_IBUF[2]=CONFLICTS,ANTENNAS,NODRIVER,HAS_ROUTING"}),
                Arguments.of("routethru_luts.dcp", "unroute:0.1", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of unrouted nets................. :           1 :\n" +
                        "           # of fully routed nets............. :           3 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[1]=UNROUTED",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp", "conflict:5", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of fully routed nets............. :           1 :\n" +
                        "       # of nets with routing errors.......... :           3 :\n" +
                        "           # of nets with resource conflicts.. :           3 :\n" +
                        "           # of nets with antennas/islands.... :           2 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[0]=CONFLICTS,ANTENNAS,HAS_ROUTING",
                                "i_IBUF[1]=CONFLICTS,HAS_ROUTING",
                                "i_IBUF[2]=CONFLICTS,ANTENNAS,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp", "removepip:0.1", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of fully routed nets............. :           3 :\n" +
                        "       # of nets with routing errors.......... :           1 :\n" +
                        "           # of nets with antennas/islands.... :           1 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[1]=ANTENNAS,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp", "antenna:0.05", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of fully routed nets............. :           3 :\n" +
                        "       # of nets with routing errors.......... :           1 :\n" +
                        "           # of nets with antennas/islands.... :           1 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[1]=ANTENNAS,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp", "nodriver:3", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           7 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           1 :\n" +
                        "           # of fully routed nets............. :           1 :\n" +
                        "       # of nets with routing errors.......... :           3 :\n" +
                        "           # of nets with no driver........... :           3 :\n" +
                        "           # of nets with antennas/islands.... :           3 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[0]=ANTENNAS,NODRIVER,HAS_ROUTING",
                                "i_IBUF[1]=ANTENNAS,NODRIVER,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("routethru_luts.dcp", "noloads:3", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :           8 :\n" +
                        "       # of nets not needing routing.......... :           4 :\n" +
                        "           # of internally routed nets........ :           4 :\n" +
                        "       # of routable nets..................... :           4 :\n" +
                        "           # of fully routed nets............. :           1 :\n" +
                        "       # of nets with routing errors.......... :           3 :\n" +
                        "           # of nets with antennas/islands.... :           3 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"i_IBUF[0]=ANTENNAS,HAS_ROUTING",
                                "i_IBUF[1]=ANTENNAS,HAS_ROUTING",
                                "GLOBAL_LOGIC0=INTRASITE",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("ramb18.dcp", "unroutesinks:0.2", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          96 :\n" +
                        "       # of nets not needing routing.......... :          47 :\n" +
                        "           # of internally routed nets........ :          47 :\n" +
                        "       # of routable nets..................... :          49 :\n" +
                        "           # of fully routed nets............. :          48 :\n" +
                        "       # of nets with routing errors.......... :           1 :\n" +
                        "           # of nets with some unrouted pins.. :           1 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"clk_IBUF=PARTIAL,HAS_ROUTING",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("ramb18.dcp", "lock:0.2", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          96 :\n" +
                        "       # of nets not needing routing.......... :          47 :\n" +
                        "           # of internally routed nets........ :          47 :\n" +
                        "       # of routable nets..................... :          49 :\n" +
                        "           # of nets with fixed routing....... :          10 :\n" +
                        "           # of fully routed nets............. :          49 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"addr_IBUF[1]=LOCKED_NODES,HAS_ROUTING,ROUTED",
                                "addr_IBUF[2]=LOCKED_NODES,HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                Arguments.of("ramb18.dcp", "unroutesource:0.05", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :          96 :\n" +
                        "       # of nets not needing routing.......... :          47 :\n" +
                        "           # of internally routed nets........ :          47 :\n" +
                        "       # of routable nets..................... :          49 :\n" +
                        "           # of unrouted nets................. :           3 :\n" +
                        "           # of fully routed nets............. :          46 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"addr_IBUF[1]=UNROUTED",
                                "addr_IBUF[4]=UNROUTED",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"}),
                // (removing the physical nets of block RAM pins leaves invalid site programming in
                // 7-series block RAM sites, and nets without a physical net to slice loads have none)
                Arguments.of("bug709.dcp", "removenet:0.05", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :         534 :\n" +
                        "       # of nets not needing routing.......... :         141 :\n" +
                        "           # of internally routed nets........ :         120 :\n" +
                        "           # of nets with no loads............ :          21 :\n" +
                        "       # of routable nets..................... :         393 :\n" +
                        "           # of fully routed nets............. :         338 :\n" +
                        "       # of nets with routing errors.......... :          64 :\n" +
                        "           # of nets with some unrouted pins.. :          29 :\n" +
                        "           # of nets with resource conflicts.. :          64 :\n" +
                        "           # of nets with antennas/islands.... :          53 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"addr_read[0]=CONFLICTS,ANTENNAS,HAS_ROUTING",
                                "addr_write[0]=PARTIAL,CONFLICTS,ANTENNAS,HAS_ROUTING",
                                "doutb[0]=PARTIAL,CONFLICTS,ANTENNAS,HAS_ROUTING",
                                "doutb[2]=CONFLICTS,NOLOADS",
                                "vcnt[8]_i_1_n_0=NOLOADS",
                                "GLOBAL_LOGIC0=CONFLICTS,HAS_ROUTING",
                                "GLOBAL_LOGIC1=CONFLICTS,HAS_ROUTING"}),
                Arguments.of("microblazeAndILA_3pblocks.dcp", "removenet:0.05", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        8682 :\n" +
                        "       # of nets not needing routing.......... :        3922 :\n" +
                        "           # of internally routed nets........ :        3672 :\n" +
                        "           # of nets with no loads............ :         250 :\n" +
                        "       # of routable nets..................... :        4760 :\n" +
                        "           # of unrouted nets................. :           8 :\n" +
                        "           # of fully routed nets............. :        4751 :\n" +
                        "       # of nets with routing errors.......... :           1 :\n" +
                        "           # of nets with some unrouted pins.. :           1 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"base_mb_i/axi_gpio_0/U0/AXI_LITE_IPIF_I/I_SLAVE_ATTACHMENT/start2=UNROUTED",
                                "base_mb_i/axi_uartlite_0/U0/AXI_LITE_IPIF_I/I_SLAVE_ATTACHMENT/start2=UNROUTED",
                                "GLOBAL_LOGIC1=PARTIAL,HAS_ROUTING",
                                "base_mb_i/axi_gpio_0/U0/AXI_LITE_IPIF_I/I_SLAVE_ATTACHMENT/bus2ip_addr[6]=NOLOADS",
                                "base_mb_i/axi_gpio_0/U0/AXI_LITE_IPIF_I/I_SLAVE_ATTACHMENT/s_axi_rdata[7]=NOLOADS",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED"}),
                Arguments.of("microblazeAndILA_3pblocks.dcp", "unroutestatic:0.3", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        8682 :\n" +
                        "       # of nets not needing routing.......... :        3680 :\n" +
                        "           # of internally routed nets........ :        3591 :\n" +
                        "           # of nets with no loads............ :          89 :\n" +
                        "       # of routable nets..................... :        5002 :\n" +
                        "           # of fully routed nets............. :        5000 :\n" +
                        "       # of nets with routing errors.......... :           2 :\n" +
                        "           # of nets with some unrouted pins.. :           2 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=PARTIAL,HAS_ROUTING",
                                "GLOBAL_LOGIC1=PARTIAL,HAS_ROUTING",
                                "dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_inst/s_bscan_tms=NOLOADS",
                                "dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_switch/m_bscan_capture[0]=NOLOADS"}),
                Arguments.of("microblazeAndILA_3pblocks.dcp", "unplacedesign", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        8682 :\n" +
                        "       # of nets with no placed pins.......... :        6733 :\n" +
                        "       # of nets not needing routing.......... :        1949 :\n" +
                        "           # of internally routed nets........ :        1949 :\n" +
                        "       # of routable nets..................... :           0 :\n" +
                        "       # of nets with routing errors.......... :           0 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"GLOBAL_LOGIC0=UNPLACED_ALL",
                                "GLOBAL_LOGIC1=UNPLACED_ALL"}),
                Arguments.of("microblazeAndILA_3pblocks.dcp", "noloads:3", 1L,
                        "Design Route Status\n" +
                        "                                               :      # nets :\n" +
                        "   ------------------------------------------- : ----------- :\n" +
                        "   # of logical nets.......................... :        8682 :\n" +
                        "       # of nets not needing routing.......... :        3680 :\n" +
                        "           # of internally routed nets........ :        3591 :\n" +
                        "           # of nets with no loads............ :          89 :\n" +
                        "       # of routable nets..................... :        5002 :\n" +
                        "           # of fully routed nets............. :        4999 :\n" +
                        "       # of nets with routing errors.......... :           3 :\n" +
                        "           # of nets with antennas/islands.... :           3 :\n" +
                        "   ------------------------------------------- : ----------- :",
                        new String[]{"base_mb_i/mdm_1/U0/Use_E2.BSCAN_I/Ext_JTAG_UPDATE=ANTENNAS,HAS_ROUTING",
                                "base_mb_i/microblaze_0/U0/MicroBlaze_Core_I/Performance.Core/wb_dlmb_valid_read_data[13]=ANTENNAS,HAS_ROUTING",
                                "dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_inst/s_bscan_tms=NOLOADS",
                                "dbg_hub/inst/BSCANID.u_xsdbm_id/SWITCH_N_EXT_BSCAN.bscan_switch/m_bscan_capture[0]=NOLOADS",
                                "GLOBAL_LOGIC0=HAS_ROUTING,ROUTED",
                                "GLOBAL_LOGIC1=HAS_ROUTING,ROUTED"})
        );
    }

    @ParameterizedTest(name = "{0} {1}")
    @MethodSource
    public void testReportRouteStatusMutated(String dcp, String mutation, long seed, String vivadoSummary,
                                                   String[] netStatuses) {
        Design design = RapidWrightDCP.loadDCP(dcp);
        new RouteStatusMutator(design, seed).apply(mutation);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(vivadoSummary, rrs.toString());
        assertNetStatuses(rrs, netStatuses);
    }

    @Test
    public void testReportRouteStatusRemovedSinkPinsRoundTrip(@TempDir Path tempDir) {
        // Removing sink pins leaves invalid site programming in 7-series block RAM sites; a net left
        // without site pins or routing, driven from such a site, has no loads where its other loads
        // have no site routing of it (as written to, and read back from, a checkpoint)
        Design design = RapidWrightDCP.loadDCP("bug709.dcp");
        new RouteStatusMutator(design, 1).apply("removesinkpin:0.05");
        Path dcp = tempDir.resolve("bug709_removesinkpin.dcp");
        design.writeCheckpoint(dcp);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(Design.readCheckpoint(dcp), true);
        Assertions.assertEquals("Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :         534 :\n" +
                "       # of nets not needing routing.......... :         121 :\n" +
                "           # of internally routed nets........ :         120 :\n" +
                "           # of nets with no loads............ :           1 :\n" +
                "       # of routable nets..................... :         413 :\n" +
                "           # of unrouted nets................. :          12 :\n" +
                "           # of fully routed nets............. :         338 :\n" +
                "       # of nets with routing errors.......... :          64 :\n" +
                "           # of nets with some unrouted pins.. :          37 :\n" +
                "           # of nets with resource conflicts.. :          64 :\n" +
                "           # of nets with antennas/islands.... :          53 :\n" +
                "   ------------------------------------------- : ----------- :", rrs.toString());
        assertNetStatuses(rrs, new String[]{"doutb[2]=CONFLICTS,NOLOADS",
                "addr_read[11]=PARTIAL,CONFLICTS",
                "color[1]=PARTIAL,CONFLICTS",
                "GLOBAL_LOGIC0=CONFLICTS,HAS_ROUTING",
                "GLOBAL_LOGIC1=CONFLICTS,HAS_ROUTING"});
    }

    /**
     * A 7-series block RAM site whose programming is invalid (a pin on a signal net without site
     * routing) conflicts with the nets of all its pins, including VCC where its pins are tied to VCC
     * through the output port of a hierarchical cell (Vivado 2026.1 reports both the same).
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testReportRouteStatusInvalidSiteTiedThroughPort(boolean throughPort) {
        Design design = RapidWrightDCP.loadDCP("bug709.dcp");
        Cell ram = design.getCell("video_mem/ram_video_reg");
        SiteInst si = ram.getSiteInst();
        BELPin pin = ram.getBEL().getPin("ADDRARDADDRL10");
        Assertions.assertEquals("addr_write[8]", si.getNetFromSiteWire(pin.getSiteWireName()).getName());
        si.unrouteIntraSiteNet(pin, pin);
        if (throughPort) {
            // Tie the block RAM's VCC pins to the output of a hierarchical cell tied to VCC inside
            EDIFNetlist netlist = design.getNetlist();
            EDIFCell top = netlist.getTopCell();
            EDIFCell tie = new EDIFCell(netlist.getWorkLibrary(), "vcc_tie");
            tie.createPort("O", EDIFDirection.OUTPUT, 1);
            EDIFCellInst tieInst = tie.createCellInst("vcc_tie", top);
            EDIFTools.getStaticNet(NetType.VCC, netlist.getHierCellInstFromName("vcc_tie"), netlist)
                    .getNet().createPortInst("O", tie);
            EDIFNet tied = top.createNet("vcc_tie_o");
            tied.createPortInst("O", tieInst);
            int moved = 0;
            for (EDIFPortInst epi : new ArrayList<>(ram.getEDIFCellInst().getPortInsts())) {
                if (epi.getNet() != null && epi.getNet().isVCC()) {
                    epi.getNet().removePortInst(epi);
                    tied.addPortInst(epi);
                    moved++;
                }
            }
            Assertions.assertEquals(13, moved);
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals("Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :         534 :\n" +
                "       # of nets not needing routing.......... :         120 :\n" +
                "           # of internally routed nets........ :         120 :\n" +
                "       # of routable nets..................... :         414 :\n" +
                "           # of fully routed nets............. :         378 :\n" +
                "       # of nets with routing errors.......... :          36 :\n" +
                "           # of nets with some unrouted pins.. :          16 :\n" +
                "           # of nets with resource conflicts.. :          36 :\n" +
                "           # of nets with antennas/islands.... :          34 :\n" +
                "   ------------------------------------------- : ----------- :", rrs.toString());
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC0=CONFLICTS,HAS_ROUTING",
                "GLOBAL_LOGIC1=CONFLICTS,HAS_ROUTING"});
    }

    /**
     * GND tied off at the reset inverter of a Versal slice (the site routing of GND ends at its site
     * pin, without routing) needs no routing: Vivado 2026.1 reports it as internally routed. (The
     * design of TestECOTools.testConnectNetWithoutSource().)
     */
    @Test
    public void testReportRouteStatusGroundTiedAtInverter() {
        Design design = new Design("clock_gating_test", "vp1202");
        EDIFCell top = design.getTopEDIFCell();
        Net clk = design.createNet("clk");
        clk.getLogicalNet().createPortInst(top.createPort("clk", EDIFDirection.INPUT, 1));
        Net gate = design.createNet("gate");
        gate.getLogicalNet().createPortInst(top.createPort("gate", EDIFDirection.INPUT, 1));
        Cell clkIBUF = design.createAndPlaceCell(top, "clkIBUF", Unisim.IBUF, "IOB_X29Y0/IOB_M");
        ECOTools.connectNet(design, clkIBUF, "I", clk);
        Cell gateIBUF = design.createAndPlaceCell(top, "gateIBUF", Unisim.IBUF, "IOB_X29Y1/IOB_M");
        ECOTools.connectNet(design, gateIBUF, "I", gate);
        Net clkBUF = design.createNet("clkBUF");
        ECOTools.connectNet(design, clkIBUF, "O", clkBUF);
        Net gateBUF = design.createNet("gateBUF");
        ECOTools.connectNet(design, gateIBUF, "O", gateBUF);
        Cell lut = design.createAndPlaceCell("lut", Unisim.LUT2, "SLICE_X86Y67/C6LUT");
        LUTTools.configureLUT(lut, "O=I1 & I0");
        Net gatedClk = design.createNet("gated_clk");
        ECOTools.connectNet(design, lut, "O", gatedClk);
        ECOTools.connectNet(design, lut, "I0", clkBUF);
        ECOTools.connectNet(design, lut, "I1", gateBUF);
        for (String ff : new String[]{"ff1", "ff2"}) {
            Cell cell = design.createAndPlaceCell(ff, Unisim.FDRE, "SLICE_X86Y67/" + (ff.equals("ff1") ? "CFF2" : "DFF2"));
            ECOTools.connectNet(design, cell, "C", gatedClk);
            Net feedback = design.createNet(ff + "_feedback");
            ECOTools.connectNet(design, cell, "D", feedback);
            ECOTools.connectNet(design, cell, "Q", feedback);
            ECOTools.connectNet(design, cell, "CE", design.getVccNet());
            ECOTools.connectNet(design, cell, "R", design.getGndNet());
        }
        RWRoute.routeDesignFullNonTimingDriven(design);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals("Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :           9 :\n" +
                "       # of nets not needing routing.......... :           3 :\n" +
                "           # of internally routed nets........ :           3 :\n" +
                "       # of routable nets..................... :           6 :\n" +
                "           # of fully routed nets............. :           6 :\n" +
                "       # of nets with routing errors.......... :           0 :\n" +
                "   ------------------------------------------- : ----------- :", rrs.toString());
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC0=INTRASITE"});

        // Nor does GND need routing if it is also on a pin that only a dedicated connection leads to
        addTiedBlock(design, design.getGndNet(), Unisim.DSP_CPLX_STAGE0, "DSP58_CPLX_X0Y165", "CONJ_DSP_L_IN", true);
        rrs = ReportRouteStatus.reportRouteStatus(design, true);
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC0=INTRASITE"});
    }

    /**
     * A LUT pair of a Versal slice used as two LUT5s (the output of the 6LUT on O5): Vivado 2026.1
     * finds the site programming invalid if the cell of the 6LUT has inputs on both A5 and A6, with or
     * without a cell in the 5LUT. All the nets with pins in the slice then conflict, and the routing
     * into (or out of) it leads nowhere. An input of the 6LUT cell tied to VCC or GND (on A5, A6 or
     * both) is not an input on that pin: the pair is then valid.
     */
    @ParameterizedTest(name = "6LUT {0} -> {1}, 5LUT cell {2}, ties {3}")
    @CsvSource({
            // Valid
            "'A1,A6', O5, true, '', 11, 9, 0, 0",
            "'A1,A5', O5, true, '', 11, 9, 0, 0",
            "'A1,A5,A6', O6, true, '', 11, 9, 0, 0",
            "'A1,A5,A6', O5, true, 'A5=VCC,A6=VCC', 11, 9, 0, 0",
            "'A1,A5,A6', O5, true, 'A5=GND,A6=GND', 11, 9, 0, 0",
            "'A1,A5,A6', O5, true, 'A5=VCC', 11, 9, 0, 0",
            "'A1,A5,A6', O5, true, 'A6=GND', 11, 9, 0, 0",
            // Invalid
            "'A1,A5,A6', O5, true, '', 11, 2, 7, 2",
            "'A1,A5,A6', O5, false, '', 10, 4, 4, 1",
    })
    public void testReportRouteStatusInvalidVersalLutPair(String lut6Inputs, String lut6Output, boolean lut5Cell,
                                                          String lut6Ties, int logicalNets, int fullyRouted,
                                                          int errors, int partial) {
        Design design = new Design("dual_lut5", "vp1202");
        EDIFCell top = design.getTopEDIFCell();
        Net clk = design.createNet("clk");
        clk.getLogicalNet().createPortInst(top.createPort("clk", EDIFDirection.INPUT, 1));
        Cell clkIBUF = design.createAndPlaceCell(top, "clkIBUF", Unisim.IBUF, "IOB_X29Y0/IOB_M");
        ECOTools.connectNet(design, clkIBUF, "I", clk);
        Net clkBUF = design.createNet("clkBUF");
        ECOTools.connectNet(design, clkIBUF, "O", clkBUF);
        List<Net> inputs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            Cell src = design.createAndPlaceCell("src" + i, Unisim.FDRE, "SLICE_X86Y66/" + "ABCDE".charAt(i) + "FF");
            Net in = design.createNet("in" + i);
            ECOTools.connectNet(design, src, "Q", in);
            ECOTools.connectNet(design, src, "D", in);
            connectClockEnableReset(design, src, clkBUF);
            inputs.add(in);
        }
        String[] lut6Pins = lut6Inputs.split(",");
        Cell lut6 = design.createAndPlaceCell("lut6", Unisim.valueOf("LUT" + lut6Pins.length), "SLICE_X86Y67/C6LUT");
        LUTTools.configureLUT(lut6, lut6Pins.length == 2 ? "O=I1 & I0" : "O=I2 & I1 & I0");
        for (String pin : new ArrayList<>(lut6.getPinMappingsP2L().keySet())) {
            lut6.removePinMapping(pin);
        }
        for (int i = 0; i < lut6Pins.length; i++) {
            lut6.addPinMapping(lut6Pins[i], "I" + i);
        }
        lut6.addPinMapping(lut6Output, "O");
        List<Cell> luts = new ArrayList<>(Arrays.asList(lut6));
        if (lut5Cell) {
            Cell lut5 = design.createAndPlaceCell("lut5", Unisim.LUT2, "SLICE_X86Y67/C5LUT");
            LUTTools.configureLUT(lut5, "O=I1 | I0");
            for (String pin : new ArrayList<>(lut5.getPinMappingsP2L().keySet())) {
                lut5.removePinMapping(pin);
            }
            lut5.addPinMapping("A2", "I0");
            lut5.addPinMapping("A3", "I1");
            lut5.addPinMapping("O5", "O");
            luts.add(lut5);
        }
        List<String> ties = Arrays.asList(lut6Ties.split(","));
        for (int i = 0; i < lut6Pins.length; i++) {
            Net net = inputs.get(i);
            if (ties.contains(lut6Pins[i] + "=VCC")) {
                net = design.getVccNet();
            } else if (ties.contains(lut6Pins[i] + "=GND")) {
                net = design.getGndNet();
            }
            ECOTools.connectNet(design, lut6, "I" + i, net);
        }
        if (lut5Cell) {
            ECOTools.connectNet(design, luts.get(1), "I0", inputs.get(3));
            ECOTools.connectNet(design, luts.get(1), "I1", inputs.get(4));
        }
        for (int i = 0; i < luts.size(); i++) {
            Cell ff = design.createAndPlaceCell("ff" + i, Unisim.FDRE, "SLICE_X86Y68/" + "AB".charAt(i) + "FF");
            Net out = design.createNet(luts.get(i).getName() + "_O");
            ECOTools.connectNet(design, luts.get(i), "O", out);
            ECOTools.connectNet(design, ff, "D", out);
            connectClockEnableReset(design, ff, clkBUF);
        }
        RWRoute.routeDesignFullNonTimingDriven(design);

        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(logicalNets, rrs.logicalNets);
        Assertions.assertEquals(logicalNets - 2, rrs.routableNets);
        Assertions.assertEquals(fullyRouted, rrs.fullyRoutedNets);
        Assertions.assertEquals(errors, rrs.netsWithRoutingErrors);
        Assertions.assertEquals(errors, rrs.netsWithResourceConflicts);
        Assertions.assertEquals(errors, rrs.netsWithAntennasOrIslands);
        Assertions.assertEquals(partial, rrs.netsWithSomeUnroutedPins);
        if (errors > 0) {
            // (the inputs of the slice, its outputs, but not the nets of the other slices only)
            assertNetStatuses(rrs, new String[]{"in0=CONFLICTS,ANTENNAS,HAS_ROUTING",
                    "lut6_O=PARTIAL,CONFLICTS,ANTENNAS,HAS_ROUTING",
                    "clkBUF=HAS_ROUTING,ROUTED"});
        }
    }

    /**
     * Vivado ties the unconnected input ports of a macro primitive (here a DSP58, unplaced) to their
     * default constants when it expands it, which makes GND and VCC logical nets (with no placed
     * pins, as the macro). It leaves the unconnected pins of other primitives (here a flip-flop's)
     * unconnected. (Vivado 2026.1's counts) A DSP58 left collapsed (not expanded by the test) is
     * expanded by the report, although none of its cells is placed.
     */
    @ParameterizedTest(name = "DSP58 {0} (expanded {1}), FDRE {2}")
    @CsvSource({"true, true, false, 1316", "true, false, false, 1316", "false, false, true, 0",
            "true, true, true, 1316"})
    public void testReportRouteStatusUnconnectedMacroPorts(boolean dsp, boolean expand, boolean ff,
            int logicalNets) {
        Design design = new Design("macro_tie", "xcvp1202-vsva2785-2MHP-e-S");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();
        if (dsp) {
            top.createChildCellInst("dsp", netlist.getHDIPrimitive(Unisim.DSP58));
            if (expand) {
                netlist.expandMacroUnisims(design.getSeries());
            }
        }
        if (ff) {
            top.createChildCellInst("ff", netlist.getHDIPrimitive(Unisim.FDRE));
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(logicalNets, rrs.logicalNets);
        // (GND and VCC included)
        Assertions.assertEquals(logicalNets, rrs.netsWithNoPlacedPins);
        Assertions.assertEquals(0, rrs.netsNotNeedingRouting);
        Assertions.assertEquals(0, rrs.routableNets);
        if (dsp) {
            assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC0=UNPLACED_ALL", "GLOBAL_LOGIC1=UNPLACED_ALL"});
            Assertions.assertFalse(top.getCellInst("dsp").getCellType().isLeafCellOrBlackBox());
        }
    }

    /**
     * Nets without a driver or routing, each with its loads in one site, are internally routed (not
     * errors), unless a site pin leads to a load: through their site routing (from a bypass or LUT
     * input pin), or from the placement alone for a clock enable or set/reset pin. Those have no
     * driver; loads in different sites are also partially routed. (The summary and statuses of Vivado
     * 2026.1's report_route_status -list_all_nets for the checkpoint written from this design.)
     */
    @Test
    public void testReportRouteStatusUndrivenLoadsInOneSite() {
        Design design = createUndrivenLoadsDesign();
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals("Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :           8 :\n" +
                "       # of nets not needing routing.......... :           8 :\n" +
                "           # of internally routed nets........ :           4 :\n" +
                "       # of routable nets..................... :           0 :\n" +
                "       # of nets with routing errors.......... :           4 :\n" +
                "           # of nets with no driver........... :           4 :\n" +
                "           # of nets with some unrouted pins.. :           1 :\n" +
                "   ------------------------------------------- : ----------- :", rrs.toString());
        assertNetStatuses(rrs, new String[]{"ff_d=INTRASITE",
                "ff_d_twice=INTRASITE",
                "ff_clk=INTRASITE",
                "lut_input=INTRASITE",
                "ff_d_bypass=NODRIVER",
                "lut_input_site_routed=NODRIVER",
                "ff_ce=NODRIVER",
                "ff_d_two_sites=PARTIAL,NODRIVER"});
    }

    private static Design createUndrivenLoadsDesign() {
        Design design = new Design("undriven_loads", "xcvu3p-ffvc1517-2-e");
        // (the site routing of each load: from a site pin, of its BEL pin only, or none)
        connectUndrivenLoad(design, "ff_d", Unisim.FDRE, "SLICE_X10Y10/AFF", "D", "bel");
        connectUndrivenLoad(design, "ff_d_twice", Unisim.FDRE, "SLICE_X10Y11/AFF", "D", "bel");
        connectUndrivenLoad(design, "ff_d_twice", Unisim.FDRE, "SLICE_X10Y11/BFF", "D", "bel");
        connectUndrivenLoad(design, "ff_clk", Unisim.FDRE, "SLICE_X10Y12/AFF", "C", "bel");
        connectUndrivenLoad(design, "lut_input", Unisim.LUT1, "SLICE_X10Y13/A6LUT", "I0", "none");
        connectUndrivenLoad(design, "ff_d_bypass", Unisim.FDRE, "SLICE_X10Y14/AFF", "D", "sitepin");
        connectUndrivenLoad(design, "lut_input_site_routed", Unisim.LUT1, "SLICE_X10Y15/A6LUT", "I0", "bel");
        connectUndrivenLoad(design, "ff_ce", Unisim.FDRE, "SLICE_X10Y16/AFF", "CE", "none");
        connectUndrivenLoad(design, "ff_d_two_sites", Unisim.FDRE, "SLICE_X10Y17/AFF", "D", "bel");
        connectUndrivenLoad(design, "ff_d_two_sites", Unisim.FDRE, "SLICE_X10Y18/AFF", "D", "bel");
        return design;
    }

    private static void connectUndrivenLoad(Design design, String netName, Unisim type, String siteBel, String pin,
                                            String siteRouting) {
        Net net = design.getNet(netName);
        if (net == null) {
            net = design.createNet(netName);
        }
        Cell cell = design.createAndPlaceCell(netName + "_" + siteBel.replace('/', '_'), type, siteBel);
        net.getLogicalNet().createPortInst(pin, cell);
        SiteInst si = cell.getSiteInst();
        BELPin belPin = cell.getBEL().getPin(cell.getPhysicalPinMapping(pin));
        if (siteRouting.equals("sitepin")) {
            String sitePin = cell.getCorrespondingSitePinName(pin);
            Assertions.assertTrue(si.routeIntraSiteNet(net, si.getSite().getBEL(sitePin).getPin(sitePin), belPin));
        } else if (siteRouting.equals("bel")) {
            si.routeIntraSiteNet(net, belPin, belPin);
        }
    }

    /**
     * A net whose driver has a physical pin, but none of its loads (e.g. byte write enables that the data
     * width of a memory leaves unused), has no loads, wherever and however many they are. It is
     * internally routed if a load in the site of the driver has one, or if the driver has none either.
     * (The statuses of these nets in Vivado 2026.2 for the checkpoint written from this design.)
     */
    @Test
    public void testReportRouteStatusUnmappedLoads() {
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(createUnmappedLoadsDesign(), true);
        Assertions.assertEquals(4, rrs.netsWithNoLoads);
        Assertions.assertEquals(2, rrs.internallyRoutedNets);
        Assertions.assertEquals(0, rrs.netsWithRoutingErrors);
        assertNetStatuses(rrs, new String[]{"bram_we=NOLOADS",
                "uram_bwe=NOLOADS",
                "ff_other_site=NOLOADS",
                "ff_same_site=NOLOADS",
                "one_mapped=INTRASITE",
                "unmapped_driver=INTRASITE"});
    }

    private static Design createUnmappedLoadsDesign() {
        Design design = new Design("unmapped_loads", "xcvu3p-ffvc1517-2-e");
        createUnmappedLoadsDriver(design, "bram_we", Unisim.FDRE, "SLICE_X10Y10/AFF", "Q");
        design.createSiteInst("RAMB36_X1Y59", SiteTypeEnum.RAMB36, design.getDevice().getSite("RAMB36_X1Y59"));
        connectUnmappedLoad(design, "bram_we", Unisim.RAMB36E2, "RAMB36_X1Y59/RAMB36E2", "WEBWE[6]");
        connectUnmappedLoad(design, "bram_we", Unisim.RAMB36E2, "RAMB36_X1Y59/RAMB36E2", "WEBWE[7]");
        createUnmappedLoadsDriver(design, "uram_bwe", Unisim.FDRE, "SLICE_X10Y11/AFF", "Q");
        connectUnmappedLoad(design, "uram_bwe", Unisim.URAM288, "URAM288_X0Y0/URAM_288K_INST", "BWE_A[0]");
        connectUnmappedLoad(design, "uram_bwe", Unisim.URAM288, "URAM288_X0Y4/URAM_288K_INST", "BWE_A[0]");
        createUnmappedLoadsDriver(design, "ff_other_site", Unisim.FDRE, "SLICE_X10Y12/AFF", "Q");
        connectUnmappedLoad(design, "ff_other_site", Unisim.FDRE, "SLICE_X10Y13/AFF", "D");
        createUnmappedLoadsDriver(design, "ff_same_site", Unisim.FDRE, "SLICE_X10Y14/AFF", "Q");
        connectUnmappedLoad(design, "ff_same_site", Unisim.FDRE, "SLICE_X10Y14/BFF", "D");
        // Another load is connected inside the site of the driver
        Net local = createUnmappedLoadsDriver(design, "one_mapped", Unisim.LUT1, "SLICE_X10Y15/A6LUT", "O");
        Cell ff = design.createAndPlaceCell("one_mapped_ff", Unisim.FDRE, "SLICE_X10Y15/AFF");
        local.getLogicalNet().createPortInst("D", ff);
        BELPin lutOutput = design.getCell("one_mapped_DRIVER").getBEL().getPin("O6");
        Assertions.assertTrue(ff.getSiteInst().routeIntraSiteNet(local, lutOutput, ff.getBEL().getPin("D")));
        connectUnmappedLoad(design, "one_mapped", Unisim.FDRE, "SLICE_X10Y16/AFF", "D");
        // The driver has no physical pin either
        createUnmappedLoadsDriver(design, "unmapped_driver", Unisim.FDRE, "SLICE_X10Y17/AFF", "Q");
        design.getCell("unmapped_driver_DRIVER").removePinMapping("Q");
        connectUnmappedLoad(design, "unmapped_driver", Unisim.URAM288, "URAM288_X0Y8/URAM_288K_INST", "BWE_A[0]");
        connectUnmappedLoad(design, "unmapped_driver", Unisim.URAM288, "URAM288_X0Y8/URAM_288K_INST", "BWE_A[1]");
        return design;
    }

    private static Net createUnmappedLoadsDriver(Design design, String netName, Unisim type, String siteBel, String pin) {
        Net net = design.createNet(netName);
        net.getLogicalNet().createPortInst(pin, design.createAndPlaceCell(netName + "_DRIVER", type, siteBel));
        return net;
    }

    private static void connectUnmappedLoad(Design design, String netName, Unisim type, String siteBel, String pin) {
        String name = netName + "_" + siteBel.replace('/', '_');
        Cell cell = design.getCell(name);
        if (cell == null) {
            Site site = design.getDevice().getSite(siteBel.substring(0, siteBel.indexOf('/')));
            SiteInst si = design.getSiteInstFromSite(site);
            String bel = siteBel.substring(siteBel.indexOf('/') + 1);
            cell = design.createCell(name, type);
            Assertions.assertTrue(design.placeCell(cell, site, si == null ? site.getBEL(bel) : si.getBEL(bel)));
        }
        design.getNet(netName).getLogicalNet().createPortInst(pin, cell);
        Set<String> physPins = cell.getAllPhysicalPinMappings(pin);
        if (physPins != null) {
            for (String physPin : new ArrayList<>(physPins)) {
                cell.removePinMapping(physPin);
            }
        }
    }

    private static void connectClockEnableReset(Design design, Cell ff, Net clk) {
        ECOTools.connectNet(design, ff, "C", clk);
        ECOTools.connectNet(design, ff, "CE", design.getVccNet());
        ECOTools.connectNet(design, ff, "R", design.getGndNet());
    }

    private static void assertNetStatuses(ReportRouteStatusResult rrs, String[] netStatuses) {
        Map<String, EnumSet<NetRouteStatus>> statuses = rrs.getNetStatuses();
        for (String netStatus : netStatuses) {
            String net = netStatus.substring(0, netStatus.lastIndexOf('='));
            EnumSet<NetRouteStatus> expected = EnumSet.noneOf(NetRouteStatus.class);
            for (String s : netStatus.substring(net.length() + 1).split(",")) {
                expected.add(NetRouteStatus.valueOf(s));
            }
            Assertions.assertEquals(expected, statuses.getOrDefault(net, EnumSet.noneOf(NetRouteStatus.class)), net);
        }
    }

    @Test
    public void testReportRouteStatusParse() {
        // The summary printed by Vivado parses back to the same counts
        String vivado = PICOBLAZE_OOC_X10Y235_SUMMARY;
        ReportRouteStatusResult rrs = new ReportRouteStatusResult(Arrays.asList(vivado.split("\n")));
        Assertions.assertEquals(407, rrs.logicalNets);
        Assertions.assertEquals(66, rrs.implicitlyRoutedPorts);
        Assertions.assertEquals(1, rrs.netsWithExplicitGaps);
        Assertions.assertNull(rrs.netsByStatus);
        Assertions.assertEquals(vivado, rrs.toString());
    }

    @Test
    public void testReportRouteStatusUnplacedNotFullyRouted() {
        Design design = RapidWrightDCP.loadDCP("routethru_luts.dcp");
        design.unplaceDesign();
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design);
        Assertions.assertTrue(rrs.netsWithNoPlacedPins > 0);
        Assertions.assertFalse(rrs.isFullyRouted());
    }

    @Test
    public void testReportRouteStatusRoutingOnAlias() {
        // Nets whose routing is stored under the name of another of their segments only: Vivado
        // uses that routing
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        for (int i = 0; i < 5; i++) {
            Net net = design.getNet("picoblaze_0_12/in_port[" + i + "]");
            Net alias = design.createNet("picoblaze_0_12/processor/Q[" + i + "]");
            alias.setPIPs(new ArrayList<>(net.getPIPs()));
            net.setPIPs(new ArrayList<>());
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :        1505 :\n" +
                "       # of nets with no placed pins.......... :           1 :\n" +
                "       # of nets not needing routing.......... :         697 :\n" +
                "           # of internally routed nets........ :         476 :\n" +
                "           # of nets with no loads............ :         188 :\n" +
                "           # of implicitly routed ports....... :          33 :\n" +
                "       # of routable nets..................... :         805 :\n" +
                "           # of unrouted nets................. :          33 :\n" +
                "           # of fully routed nets............. :         772 :\n" +
                "       # of nets with routing errors.......... :           2 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           2 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/in_port[0]=HAS_ROUTING,ROUTED"});
    }

    @Test
    public void testReportRouteStatusRemovedBidirectionalPIPs() {
        // Bidirectional PIPs that are not stored with a net do not connect its routing (unlike
        // those joining global clock routing)
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        String[][] removed = {
                {"picoblaze_1_12/processor/data_path_loop[0].output_data.sy_kk_mux_lut/O5",
                        "INT_X11Y62/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"},
                {"picoblaze_0_13/processor/data_path_loop[0].lsb_shift_rotate.shift_rotate_lut/O5",
                        "INT_X5Y65/INT.INT_NODE_IMUX_5_INT_OUT0<<->>BYPASS_E8"},
                {"picoblaze_0_12/processor/active_interrupt_lut/O5",
                        "INT_X5Y64/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"},
                {"picoblaze_1_13/processor/active_interrupt_lut/O5",
                        "INT_X9Y69/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"},
                {"picoblaze_0_12/processor/data_path_loop[0].second_operand.out_port_lut/O6",
                        "INT_X6Y64/INT.INT_NODE_IMUX_18_INT_OUT0<<->>BYPASS_E14"}};
        for (String[] netPIP : removed) {
            Net net = design.getNet(netPIP[0]);
            PIP pip = net.getPIPs().stream().filter((p) -> p.toString().equals(netPIP[1])).findFirst().get();
            Assertions.assertTrue(pip.isBidirectional());
            net.removePIP(pip);
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :        1505 :\n" +
                "       # of nets with no placed pins.......... :           1 :\n" +
                "       # of nets not needing routing.......... :         697 :\n" +
                "           # of internally routed nets........ :         476 :\n" +
                "           # of nets with no loads............ :         188 :\n" +
                "           # of implicitly routed ports....... :          33 :\n" +
                "       # of routable nets..................... :         805 :\n" +
                "           # of unrouted nets................. :          33 :\n" +
                "           # of fully routed nets............. :         767 :\n" +
                "       # of nets with routing errors.......... :           7 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           6 :\n" +
                "           # of nets with antennas/islands.... :           5 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{
                // (a reversed PIP)
                "picoblaze_1_12/processor/data_path_loop[0].output_data.sy_kk_mux_lut/O5=ANTENNAS,HAS_ROUTING",
                "picoblaze_0_12/processor/active_interrupt_lut/O5=PARTIAL,ANTENNAS,HAS_ROUTING"});
    }

    /**
     * An input of a LUT tied to GND, with its routing and site pin removed: with its site routing
     * kept, it is an unrouted load of GND, whether tied in its parent cell or (through a port of that
     * cell) further up. Without site routing, it is not a load.
     */
    @ParameterizedTest(name = "hierarchical={0} keepSiteRouting={1}")
    @CsvSource({"false,true", "true,true", "false,false", "true,false"})
    public void testReportRouteStatusUnroutedStaticTie(boolean hierarchical, boolean keepSiteRouting) {
        Design design = RapidWrightDCP.loadDCP("microblazeAndILA_3pblocks.dcp");
        Cell cell = design.getCell("u_ila_0/inst/i_0");
        Net gnd = design.getGndNet();
        SiteInst si = cell.getSiteInst();
        BELPin lutPin = cell.getBEL().getPin("A6");
        BELPin sitePort = null;
        for (BELPin p : si.getSiteWirePins(lutPin.getSiteWireIndex())) {
            if (p.isSitePort()) {
                sitePort = p;
            }
        }
        SitePinInst spi = si.getSitePinInst(sitePort.getName());
        Assertions.assertSame(gnd, spi.getNet());
        if (hierarchical) {
            // Tie the LUT input to GND through a new input port of its parent cell
            EDIFHierCellInst parent = cell.getEDIFHierCellInst().getParent();
            EDIFPort port = parent.getCellType().createPort("tie", EDIFDirection.INPUT, 1);
            EDIFNet inner = parent.getCellType().createNet("tie");
            inner.createPortInst(port);
            EDIFPortInst input = cell.getEDIFCellInst().getPortInst("I0");
            Assertions.assertTrue(input.getNet().isGND());
            input.getNet().removePortInst(input);
            inner.addPortInst(input);
            EDIFTools.getStaticNet(NetType.GND, parent.getParent(), design.getNetlist()).getNet()
                    .createPortInst(port, parent.getInst());
        }
        DesignTools.unroutePins(gnd, Collections.singletonList(spi));
        List<PIP> pips = new ArrayList<>(gnd.getPIPs());
        gnd.removePin(spi);
        si.removePin(spi);
        gnd.setPIPs(pips);
        if (keepSiteRouting) {
            si.routeIntraSiteNet(gnd, sitePort, lutPin);
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :        8682 :\n" +
                "       # of nets not needing routing.......... :        3680 :\n" +
                "           # of internally routed nets........ :        3591 :\n" +
                "           # of nets with no loads............ :          89 :\n" +
                "       # of routable nets..................... :        5002 :\n" +
                (keepSiteRouting
                ? "           # of fully routed nets............. :        5001 :\n" +
                  "       # of nets with routing errors.......... :           1 :\n" +
                  "           # of nets with some unrouted pins.. :           1 :\n"
                : "           # of fully routed nets............. :        5002 :\n" +
                  "       # of nets with routing errors.......... :           0 :\n") +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC0=" + (keepSiteRouting ? "PARTIAL," : "") + "HAS_ROUTING"
                + (keepSiteRouting ? "" : ",ROUTED")});
    }

    /**
     * A PIP stored twice in a net: Vivado gets its end node twice in the route tree, the second time
     * as a leaf. That is a conflict, and an antenna unless the node is a load site pin.
     */
    @ParameterizedTest(name = "toLoad={0}")
    @ValueSource(booleans = {false, true})
    public void testReportRouteStatusDuplicatePIP(boolean toLoad) {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        String[][] duplicated = toLoad
                ? new String[][]{{"picoblaze_0_12/in_port[0]", "INT_X6Y64/INT.INT_NODE_IMUX_13_INT_OUT0->>IMUX_E33"},
                        {"picoblaze_0_12/in_port[1]", "INT_X7Y64/INT.INT_NODE_IMUX_37_INT_OUT1->>IMUX_W23"},
                        {"picoblaze_0_12/in_port[5]", "INT_X7Y60/INT.INODE_W_5_FT1->>IMUX_W0"}}
                : new String[][]{{"picoblaze_0_12/in_port[0]", "INT_X7Y63/INT.LOGIC_OUTS_W14->INT_NODE_SDQ_65_INT_OUT0"},
                        {"picoblaze_0_12/in_port[1]", "INT_X6Y60/INT.LOGIC_OUTS_E10->INT_NODE_SDQ_12_INT_OUT1"},
                        {"picoblaze_0_12/in_port[5]", "INT_X6Y60/INT.LOGIC_OUTS_E6->INT_NODE_SDQ_4_INT_OUT0"}};
        for (String[] netPIP : duplicated) {
            Net net = design.getNet(netPIP[0]);
            PIP pip = net.getPIPs().stream().filter((p) -> p.toString().equals(netPIP[1])).findFirst().get();
            net.addPIP(new PIP(pip));
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :        1505 :\n" +
                "       # of nets with no placed pins.......... :           1 :\n" +
                "       # of nets not needing routing.......... :         697 :\n" +
                "           # of internally routed nets........ :         476 :\n" +
                "           # of nets with no loads............ :         188 :\n" +
                "           # of implicitly routed ports....... :          33 :\n" +
                "       # of routable nets..................... :         805 :\n" +
                "           # of unrouted nets................. :          33 :\n" +
                "           # of fully routed nets............. :         769 :\n" +
                "       # of nets with routing errors.......... :           5 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           2 :\n" +
                "           # of nets with resource conflicts.. :           3 :\n" +
                (toLoad ? "" : "           # of nets with antennas/islands.... :           3 :\n") +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/in_port[0]=CONFLICTS," + (toLoad ? "" : "ANTENNAS,") + "HAS_ROUTING"});
    }

    /** The summary of picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp up to its routable nets (Vivado 2026.1) */
    private static final String PICOBLAZE4_SUMMARY_HEAD =
            "Design Route Status\n" +
            "                                               :      # nets :\n" +
            "   ------------------------------------------- : ----------- :\n" +
            "   # of logical nets.......................... :        1505 :\n" +
            "       # of nets with no placed pins.......... :           1 :\n" +
            "       # of nets not needing routing.......... :         697 :\n" +
            "           # of internally routed nets........ :         476 :\n" +
            "           # of nets with no loads............ :         188 :\n" +
            "           # of implicitly routed ports....... :          33 :\n" +
            "       # of routable nets..................... :         805 :\n" +
            "           # of unrouted nets................. :          33 :\n";

    /** The summary of microblazeAndILA_3pblocks.dcp up to its routable nets (Vivado 2026.1) */
    private static final String MICROBLAZE_SUMMARY_HEAD =
            "Design Route Status\n" +
            "                                               :      # nets :\n" +
            "   ------------------------------------------- : ----------- :\n" +
            "   # of logical nets.......................... :        8682 :\n" +
            "       # of nets not needing routing.......... :        3680 :\n" +
            "           # of internally routed nets........ :        3591 :\n" +
            "           # of nets with no loads............ :          89 :\n" +
            "       # of routable nets..................... :        5002 :\n";

    /**
     * The clock enable and set/reset site pins of UltraScale(+) slices whose flip-flops do not use them
     * are tied to VCC through routing, without a site pin or site routing. Without that routing,
     * Vivado lists the pin's node as an unrouted node of VCC (here INT_X9Y236/CTRL_W0, and
     * INT_X9Y94/CTRL_E_B1, whose routing is left as an antenna).
     */
    @ParameterizedTest(name = "{0}")
    @CsvSource({
            "picoblaze_ooc_X10Y235.dcp, INT_X9Y236/INT.VCC_WIRE->>CTRL_W0",
            "microblazeAndILA_3pblocks.dcp, INT_X9Y94/INT.INT_NODE_GLOBAL_7_OUT1->>CTRL_E_B1"})
    public void testReportRouteStatusMissingSliceControlTie(String dcp, String tie) {
        Design design = RapidWrightDCP.loadDCP(dcp);
        Assertions.assertTrue(design.getVccNet().getPIPs().removeIf((p) -> p.toString().equals(tie)));
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        boolean picoblaze = dcp.startsWith("picoblaze");
        Assertions.assertEquals(picoblaze
                ? "Design Route Status\n" +
                  "                                               :      # nets :\n" +
                  "   ------------------------------------------- : ----------- :\n" +
                  "   # of logical nets.......................... :         407 :\n" +
                  "       # of nets not needing routing.......... :         212 :\n" +
                  "           # of internally routed nets........ :         119 :\n" +
                  "           # of nets with no loads............ :          27 :\n" +
                  "           # of implicitly routed ports....... :          66 :\n" +
                  "       # of routable nets..................... :         195 :\n" +
                  "           # of nets with explicit gaps....... :           1 :\n" +
                  "           # of fully routed nets............. :         194 :\n" +
                  "       # of nets with routing errors.......... :           1 :\n" +
                  "           # of nets with some unrouted pins.. :           1 :\n" +
                  "   ------------------------------------------- : ----------- :"
                : MICROBLAZE_SUMMARY_HEAD +
                  "           # of fully routed nets............. :        5001 :\n" +
                  "       # of nets with routing errors.......... :           1 :\n" +
                  "           # of nets with some unrouted pins.. :           1 :\n" +
                  "           # of nets with antennas/islands.... :           1 :\n" +
                  "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC1=PARTIAL," + (picoblaze ? "" : "ANTENNAS,") + "HAS_ROUTING"});
    }

    /**
     * A site pin that VCC ties through routing (without a site pin or site routing of VCC) driven
     * twice: a conflict of VCC with itself, but not an antenna, as the pin is a load.
     */
    @Test
    public void testReportRouteStatusStaticTieDrivenTwice() {
        Design design = RapidWrightDCP.loadDCP("microblazeAndILA_3pblocks.dcp");
        Net vcc = design.getVccNet();
        for (String pip : new String[]{"INT_X8Y94/INT.VCC_WIRE->>EE2_E_BEG0", "INT_X9Y94/INT.EE2_E_END0->>INT_NODE_GLOBAL_11_OUT0",
                "INT_X9Y94/INT.INT_NODE_GLOBAL_11_OUT0->>CTRL_E_B1"}) {
            vcc.addPIP(design.getDevice().getPIP(pip));
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(MICROBLAZE_SUMMARY_HEAD +
                "           # of fully routed nets............. :        5001 :\n" +
                "       # of nets with routing errors.......... :           1 :\n" +
                "           # of nets with resource conflicts.. :           1 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"GLOBAL_LOGIC1=CONFLICTS,HAS_ROUTING"});
    }

    /**
     * Output site pins of a net whose site wires are not driven by the net: here the HMUX output,
     * whose OUTMUXH selects the O6 output of the net's LUT, once that output (and the H_O pin) has no
     * site routing of the net. Vivado reports the routing from both pins as antennas, and the net as
     * partially routed.
     */
    @Test
    public void testReportRouteStatusUndrivenOutputSitePin() {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X10Y64");
        BELPin o6 = si.getBEL("H6LUT").getPin("O6");
        si.unrouteIntraSiteNet(o6, o6);
        Assertions.assertNull(si.getNetFromSiteWire("H_O"));
        Assertions.assertNotNull(si.getUsedSitePIP(si.getBEL("OUTMUXH")));
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(PICOBLAZE4_SUMMARY_HEAD +
                "           # of fully routed nets............. :         771 :\n" +
                "       # of nets with routing errors.......... :           3 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           3 :\n" +
                "           # of nets with antennas/islands.... :           1 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/processor/alu_result_0=PARTIAL,ANTENNAS,HAS_ROUTING"});
    }

    /**
     * A net whose LUT drives both its G_O and GMUX outputs through site routing, with routing from
     * G_O only, is fully routed (to Vivado, neither pin is the source), also where GMUX is the
     * source of the net in RapidWright and G_O its alternate source.
     */
    @Test
    public void testReportRouteStatusRoutedFromAlternateSource() {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        Net net = design.getNet("picoblaze_0_12/processor/alu_result_2");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X10Y62");
        SitePinInst routed = net.getSource();
        Assertions.assertEquals("G_O", routed.getName());
        Assertions.assertEquals(net, si.getNetFromSiteWire("GMUX"));
        SitePinInst gmux = net.createPin("GMUX", si);
        net.getAlternateSources().remove(gmux);
        net.setSource(gmux);
        net.setAlternateSource(routed);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(PICOBLAZE4_SUMMARY_HEAD +
                "           # of fully routed nets............. :         772 :\n" +
                "       # of nets with routing errors.......... :           2 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           2 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/processor/alu_result_2=HAS_ROUTING,ROUTED"});
    }

    /**
     * Routing to an input site pin of a net (with a SitePinInst, with or without site routing of the
     * net) whose site routing reaches no placed cell is an antenna, even where all loads of the net
     * are routed (Vivado reports both the same).
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testReportRouteStatusRoutingToStaleSitePin(boolean siteRouted) {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        Net net = design.getNet("picoblaze_0_12/processor/alu_result_3");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X8Y60");
        Assertions.assertNull(si.getCell("E6LUT"));
        net.addPIP(design.getDevice().getPIP("INT_X5Y60/INT.INT_NODE_IMUX_32_INT_OUT0->>IMUX_W2"));
        BELPin e1 = si.getBEL("E1").getPin("E1");
        si.routeIntraSiteNet(net, e1, e1);
        net.createPin("E1", si);
        if (!siteRouted) {
            si.unrouteIntraSiteNet(e1, e1);
            Assertions.assertNull(si.getNetFromSiteWire("E1"));
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(PICOBLAZE4_SUMMARY_HEAD +
                "           # of fully routed nets............. :         771 :\n" +
                "       # of nets with routing errors.......... :           3 :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           2 :\n" +
                "           # of nets with antennas/islands.... :           1 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/processor/alu_result_3=ANTENNAS,HAS_ROUTING"});
    }

    /**
     * An input site pin whose site routing, of an alias of a net (a physical net named after another
     * of its segments, here without routing), reaches no placed cell is no load of the net either:
     * routing of the net to it is an antenna, and without routing to it the net is fully routed
     * (Vivado 2025.2 reports both the same).
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testReportRouteStatusStaleSitePinOfAlias(boolean routedTo) {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");
        Net net = design.getNet("picoblaze_0_12/in_port[0]");
        Net alias = design.createNet("picoblaze_0_12/processor/Q[0]");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X10Y64");
        Assertions.assertNull(si.getCell("B6LUT"));
        Assertions.assertNull(si.getCell("B5LUT"));
        BELPin b2 = si.getBEL("B2").getPin("B2");
        si.routeIntraSiteNet(alias, b2, b2);
        if (routedTo) {
            net.addPIP(design.getDevice().getPIP("INT_X6Y64/INT.INT_NODE_IMUX_13_INT_OUT0->>IMUX_E9"));
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(PICOBLAZE4_SUMMARY_HEAD +
                "           # of fully routed nets............. :         " + (routedTo ? 771 : 772) + " :\n" +
                "       # of nets with routing errors.......... :           " + (routedTo ? 3 : 2) + " :\n" +
                "           # of nets with some unplaced pins.. :           2 :\n" +
                "           # of nets with some unrouted pins.. :           2 :\n" +
                (routedTo ? "           # of nets with antennas/islands.... :           1 :\n" : "") +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"picoblaze_0_12/in_port[0]="
                + (routedTo ? "ANTENNAS,HAS_ROUTING" : "HAS_ROUTING,ROUTED")});
    }

    /**
     * Writing a checkpoint leaves the macro primitives of the netlist expanded, and the route status
     * the same. With the macros then collapsed in memory, while the placed cells are those of their
     * expansion (also of nested macros, e.g. DSP58C inside DSP58), the route status is still the same,
     * and the report leaves the macros expanded again, in place.
     */
    @ParameterizedTest
    @CsvSource({"microblazeAndILA_3pblocks.dcp, RAM32M", "versal_slr_crossing.dcp, DSP58"})
    public void testReportRouteStatusAfterWriteCheckpoint(String dcp, String macro, @TempDir Path tempDir) {
        Design design = RapidWrightDCP.loadDCP(dcp);
        ReportRouteStatusResult before = ReportRouteStatus.reportRouteStatus(design, true);
        design.writeCheckpoint(tempDir.resolve(dcp));
        EDIFCell cell = design.getNetlist().getHDIPrimitivesLibrary().getCell(macro);
        Assertions.assertTrue(cell != null && !cell.isLeafCellOrBlackBox());
        // The physical pins found for a net are kept until the netlist changes
        EDIFHierNet net = design.getNetlist().getPhysicalNetPinMap().keySet().iterator().next();
        List<EDIFHierPortInst> pins = design.getNetlist().getPhysicalPins(net);
        ReportRouteStatusResult afterWrite = ReportRouteStatus.reportRouteStatus(design, true);
        // (with no macro collapsed, the netlist is left alone: what was found for it is kept)
        Assertions.assertSame(pins, design.getNetlist().getPhysicalPins(net));
        Assertions.assertEquals(before.toString(), afterWrite.toString());
        Assertions.assertEquals(before.netsByStatus, afterWrite.netsByStatus);

        design.getNetlist().collapseMacroUnisims(design.getSeries());
        cell = design.getNetlist().getHDIPrimitivesLibrary().getCell(macro);
        Assertions.assertTrue(cell != null && cell.isLeafCellOrBlackBox());
        ReportRouteStatusResult collapsed = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(before.toString(), collapsed.toString());
        Assertions.assertEquals(before.netsByStatus, collapsed.netsByStatus);
        // (the library holds the same cell, expanded)
        Assertions.assertSame(cell, design.getNetlist().getHDIPrimitivesLibrary().getCell(macro));
        Assertions.assertFalse(cell.isLeafCellOrBlackBox());
    }

    /**
     * A netlist without a primitives library is reported without adding one.
     */
    @Test
    public void testReportRouteStatusAddsNoPrimitivesLibrary() {
        Design design = new Design("design", "xcvc1902-vsvd1760-2MP-e-S");
        EDIFNetlist netlist = design.getNetlist();
        netlist.removeLibrary(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME);
        ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertNull(netlist.getLibrary(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME));
    }

    /**
     * A netlist with a collapsed macro (RAM32X1D, as collapseMacroUnisims() leaves it) and an expanded
     * one (RAM64X1D): the report expands the collapsed one, in place, and leaves the expanded one as
     * it was.
     */
    @Test
    public void testReportRouteStatusCollapsedAndExpandedMacros() {
        Design design = new Design("design", "xcvc1902-vsvd1760-2MP-e-S");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();
        top.createChildCellInst("ram64", netlist.getHDIPrimitive(Unisim.RAM64X1D));
        top.createChildCellInst("ram32", netlist.getHDIPrimitive(Unisim.RAM32X1D));
        netlist.expandMacroUnisims(design.getSeries());
        Cell ram64 = design.createAndPlaceCell("ram64/DP/RAMD64_INST", Unisim.LUT6, "SLICE_X235Y138/B6LUT");
        ram64.setType(Unisim.RAM64X1D.name());
        Cell ram32 = design.createAndPlaceCell("ram32/DP", Unisim.LUT6, "SLICE_X235Y139/B6LUT");
        ram32.setType(Unisim.RAM32X1D.name());
        ReportRouteStatusResult expanded = ReportRouteStatus.reportRouteStatus(design, true);

        EDIFCell ram32Cell = netlist.getHDIPrimitivesLibrary().getCell(Unisim.RAM32X1D.name());
        ram32Cell.makePrimitive();
        EDIFCell ram64Cell = netlist.getHDIPrimitivesLibrary().getCell(Unisim.RAM64X1D.name());
        List<EDIFCell> prims = new ArrayList<>(netlist.getHDIPrimitivesLibrary().getCells());
        int ram64Insts = ram64Cell.getCellInsts().size();
        int ram64Nets = ram64Cell.getNets().size();

        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(expanded.toString(), rrs.toString());
        Assertions.assertEquals(expanded.netsByStatus, rrs.netsByStatus);

        Assertions.assertEquals(prims.size(), netlist.getHDIPrimitivesLibrary().getCells().size());
        for (EDIFCell cell : prims) {
            Assertions.assertSame(cell, netlist.getHDIPrimitivesLibrary().getCell(cell.getName()));
        }
        Assertions.assertFalse(ram32Cell.isLeafCellOrBlackBox());
        Assertions.assertSame(ram32Cell, top.getCellInst("ram32").getCellType());
        Assertions.assertSame(ram64Cell, top.getCellInst("ram64").getCellType());
        Assertions.assertFalse(ram64Cell.isLeafCellOrBlackBox());
        Assertions.assertEquals(ram64Insts, ram64Cell.getCellInsts().size());
        Assertions.assertEquals(ram64Nets, ram64Cell.getNets().size());
    }

    /**
     * A netlist with nets but no primitives (here a wire from an input to an output port, or a
     * black box between them): Vivado lists GLOBAL_LOGIC0 as internally routed, without counting it.
     */
    @ParameterizedTest(name = "blackBox={0}")
    @ValueSource(booleans = {false, true})
    public void testReportRouteStatusNoPrimitives(boolean blackBox) {
        Design design = new Design("top", "xck26-sfvc784-2LV-c");
        design.setAutoIOBuffers(false);
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();
        EDIFPort in = top.createPort("in", EDIFDirection.INPUT, 1);
        EDIFPort out = top.createPort("out", EDIFDirection.OUTPUT, 1);
        EDIFNet inNet = top.createNet("in");
        inNet.createPortInst(in);
        if (blackBox) {
            EDIFCell bb = new EDIFCell(netlist.getWorkLibrary(), "black_box");
            bb.createPort("I", EDIFDirection.INPUT, 1);
            bb.createPort("O", EDIFDirection.OUTPUT, 1);
            EDIFCellInst inst = bb.createCellInst("bb", top);
            inNet.createPortInst("I", inst);
            EDIFNet outNet = top.createNet("out");
            outNet.createPortInst("O", inst);
            outNet.createPortInst(out);
        } else {
            inNet.createPortInst(out);
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                (blackBox
                ? "   # of logical nets.......................... :           2 :\n" +
                  "       # of nets not needing routing.......... :           2 :\n" +
                  "           # of internally routed nets........ :           1 :\n" +
                  "           # of implicitly routed ports....... :           1 :\n"
                : "   # of logical nets.......................... :           1 :\n" +
                  "       # of nets not needing routing.......... :           1 :\n" +
                  "           # of internally routed nets........ :           1 :\n") +
                "       # of routable nets..................... :           0 :\n" +
                "       # of nets with routing errors.......... :           0 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, blackBox
                ? new String[]{"GLOBAL_LOGIC0=INTRASITE", "in=INTRASITE", "out=HIERPORT"}
                : new String[]{"GLOBAL_LOGIC0=INTRASITE", "in=INTRASITE"});
    }

    @Test
    public void testReportRouteStatusBlackBoxNoLoads() {
        // A net driven by a black box only, without loads, has no loads (not internally routed)
        Design design = RapidWrightDCP.loadDCP("design_with_backslash_2022.1.dcp");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();
        EDIFCell bb = new EDIFCell(netlist.getWorkLibrary(), "black_box");
        bb.createPort("I", EDIFDirection.INPUT, 1);
        bb.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCellInst inst = bb.createCellInst("bb", top);
        EDIFNet noLoad = top.createNet("bb_noload");
        noLoad.createPortInst("O", inst);
        top.getNets().stream().filter((n) -> !n.isGND() && !n.isVCC() && n.getPortInsts().size() > 1 && n != noLoad)
                .findFirst().get().createPortInst("I", inst);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        Assertions.assertEquals(
                "Design Route Status\n" +
                "                                               :      # nets :\n" +
                "   ------------------------------------------- : ----------- :\n" +
                "   # of logical nets.......................... :           6 :\n" +
                "       # of nets not needing routing.......... :           5 :\n" +
                "           # of nets with no loads............ :           1 :\n" +
                "           # of implicitly routed ports....... :           4 :\n" +
                "       # of routable nets..................... :           1 :\n" +
                "           # of fully routed nets............. :           1 :\n" +
                "       # of nets with routing errors.......... :           0 :\n" +
                "   ------------------------------------------- : ----------- :",
                rrs.toString());
        assertNetStatuses(rrs, new String[]{"bb_noload=NOLOADS", "o=HIERPORT,NOLOADS"});
    }

    /**
     * Route trees that are a single node without a PIP: they route a site pin that is hard-wired to a
     * constant, whatever the net, and are islands at other pins (unless some pin has no node at all).
     * The expected statuses are those that Vivado reports for these designs.
     * @param netName The net tested, with a source, a routable sink and a hard-wired one.
     * @param source How the source of the net is routed: by PIPs, by its node alone, or not. OUTPUT is
     * by PIPs with the node of an unused output site pin as well.
     * @param sink How its routable sink is routed.
     * @param hardWired How its hard-wired sink is routed. OTHER is by its node, but it is not a pin of the net.
     */
    @ParameterizedTest
    @CsvSource({
            "GLOBAL_LOGIC0, PIPS, PIPS, NONE, PARTIAL",
            "GLOBAL_LOGIC0, PIPS, PIPS, NODE, ROUTED",
            "GLOBAL_LOGIC0, PIPS, NODE, NODE, ANTENNAS",
            "GLOBAL_LOGIC0, PIPS, NONE, NODE, PARTIAL",
            "GLOBAL_LOGIC0, PIPS, NODE, NONE, PARTIAL",
            "GLOBAL_LOGIC0, OUTPUT, PIPS, NODE, ANTENNAS",
            "GLOBAL_LOGIC0, OUTPUT, PIPS, NONE, PARTIAL",
            "GLOBAL_LOGIC0, PIPS, PIPS, OTHER, ROUTED",
            "GLOBAL_LOGIC1, PIPS, PIPS, NONE, PARTIAL",
            "GLOBAL_LOGIC1, PIPS, PIPS, NODE, ROUTED",
            "GLOBAL_LOGIC1, PIPS, PIPS, OTHER, ROUTED",
            "sig, PIPS, PIPS, NONE, PARTIAL",
            "sig, PIPS, PIPS, NODE, ROUTED",
            "sig, PIPS, PIPS, OTHER, ANTENNAS",
            "sig, NONE, NODE, NODE, PARTIAL",
            "sig, NODE, NODE, NODE, ANTENNAS",
            "sig, NODE, NODE, NONE, PARTIAL",
            "sig, NODE, NONE, NONE, PARTIAL",
    })
    public void testReportRouteStatusSingleNodeRoutes(String netName, String source, String sink, String hardWired,
                                                      NetRouteStatus expected) {
        Design design = createRoutedDesign(netName);
        Cell load = design.getCell("load");
        Net net = design.getNet(netName);

        // An input that is tied to GND in the device, without any PIP to route it with
        String pinName = "CLB2PHY_CTRL_DLY_TEST_IN";
        Site site = design.getDevice().getSite("X5PHY_HS_X0Y15");
        Cell phy = design.createCell("phy", Unisim.XP5PHY_HS);
        Assertions.assertTrue(design.placeCell(phy, site, site.getBEL("XP5PHY_HS"),
                Collections.singletonMap(pinName, pinName)));
        if (!hardWired.equals("OTHER")) {
            EDIFNet logicalNet = net.isStaticNet()
                    ? EDIFTools.getStaticNet(net.getType(), design.getTopEDIFCell(), design.getNetlist())
                    : net.getLogicalNet();
            logicalNet.createPortInst(pinName, phy);
            phy.getSiteInst().routeIntraSiteNet(net, site.getBEL(pinName).getPins()[0], phy.getBEL().getPin(pinName));
        }
        Node hardWiredNode = site.getConnectedNode(pinName);
        Assertions.assertTrue(hardWiredNode.isTiedToGnd());
        Assertions.assertTrue(hardWiredNode.getAllUphillPIPs().isEmpty());

        SitePinInst loadPin = load.getSitePinFromLogicalPin("D", null);
        if (source.equals("OUTPUT")) {
            addSingleNodeRoute(net, design.getDevice().getSite("SLICE_X42Y110").getConnectedNode("H_O"));
        } else if (!source.equals("PIPS")) {
            net.unroute();
        } else if (!sink.equals("PIPS")) {
            DesignTools.unroutePins(net, Collections.singletonList(loadPin));
        }
        if (source.equals("NODE")) {
            addSingleNodeRoute(net, net.getSource().getConnectedNode());
        }
        if (sink.equals("NODE")) {
            addSingleNodeRoute(net, loadPin.getConnectedNode());
        }
        if (!hardWired.equals("NONE")) {
            addSingleNodeRoute(net, hardWiredNode);
        }

        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        for (NetRouteStatus status : EnumSet.of(NetRouteStatus.ROUTED, NetRouteStatus.PARTIAL, NetRouteStatus.ANTENNAS,
                NetRouteStatus.GAPS, NetRouteStatus.CONFLICTS)) {
            Assertions.assertEquals(status == expected, rrs.netsByStatus.get(status).contains(netName), status.toString());
        }
        Assertions.assertEquals(expected == NetRouteStatus.ROUTED ? 0 : 1, rrs.netsWithRoutingErrors);
    }

    /**
     * Inputs of hard blocks on GND or VCC, with ("site routed") or without site routing. Those without
     * site routing need no routing, unless Vivado completes the site routing of their cell. Neither do
     * those that only a dedicated connection leads to, except on a few site types. The statuses are those
     * that Vivado gives.
     */
    @ParameterizedTest
    @CsvSource({
            // Without site routing: inputs tied in the device, reached by general routing, and dedicated
            "GND,LPDDRMC,LPDDRMC_X0Y1,BSCAN_CFG2IOB_PUDC_B_IABUT,false,false,INTRASITE",
            "VCC,LPDDRMC,LPDDRMC_X0Y1,BSCAN_CFG2IOB_PUDC_B_IABUT,false,false,INTRASITE",
            "GND,LPDDRMC,LPDDRMC_X0Y1,AXI0_ARADDR_10_NIB0_CLB2PHY_DLYCTL_EN_VTC,false,false,INTRASITE",
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,CLB2PHY_CTRL_DLY_TEST_IN,false,false,INTRASITE",
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15 X5PHY_HS_X0Y17,CLB2PHY_CTRL_DLY_TEST_IN,false,false,INTRASITE",
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,CLB2PHY_CTRL_DLY_TEST_IN,false,true,ROUTED",
            // A cell with inputs that are tied to a constant if unconnected
            "GND,XP5PHY_LS,X5PHY_LS_X0Y21,PHY2PHY_BISC_STOP_IN,false,false,UNROUTED",
            // Site routed: only reached by dedicated connections
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,CLK_FROM_EXT,true,false,INTRASITE",
            "VCC,XP5PHY_HS,X5PHY_HS_X0Y15,CLK_FROM_EXT,true,false,INTRASITE",
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,CLK_FROM_EXT,true,true,ROUTED",
            "VCC,XP5PHY_HS,X5PHY_HS_X0Y15,CLK_FROM_EXT,true,true,ROUTED",
            "VCC,DSP_CPLX_STAGE0,DSP58_CPLX_X3Y163,CONJ_DSP_L_IN,true,false,INTRASITE",
            "GND,LOOKAHEAD8,SLICE_X100Y100,CIN,true,false,INTRASITE",
            "VCC,LOOKAHEAD8,SLICE_X100Y100,CIN,true,false,INTRASITE",
            // The exceptions
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,NDQS_GT_IN,true,false,UNROUTED",
            "GND,XP5PHY_HS,X5PHY_HS_X0Y15,NDQS_GT_IN,true,true,PARTIAL",
            "GND,LPDDRMC,LPDDRMC_X0Y1,IF_DMC2PHY_RIU_0_RIU2DMC_VALID,true,true,PARTIAL",
            "GND,XP5PHY_LS,X5PHY_LS_X0Y21,PHY2PHY_BISC_STOP_IN,true,true,PARTIAL",
    })
    public void testReportRouteStatusHardBlockTies(String constant, Unisim type, String sites, String pinName,
                                                   boolean siteRouted, boolean routed, NetRouteStatus expected) {
        Design design = createHardBlockTies(constant, type, sites, pinName, siteRouted, routed);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        String netName = constant.equals("GND") ? Net.GND_NET : Net.VCC_NET;
        for (NetRouteStatus status : EnumSet.of(NetRouteStatus.ROUTED, NetRouteStatus.PARTIAL, NetRouteStatus.INTRASITE,
                NetRouteStatus.UNROUTED, NetRouteStatus.ANTENNAS, NetRouteStatus.CONFLICTS)) {
            Assertions.assertEquals(status == expected, rrs.netsByStatus.get(status).contains(netName), status.toString());
        }
    }

    /** Ties an input of hard blocks to a constant, alone or in a small routed design. */
    static Design createHardBlockTies(String constant, Unisim type, String sites, String pinName, boolean siteRouted,
                                      boolean routed) {
        String netName = constant.equals("GND") ? Net.GND_NET : Net.VCC_NET;
        boolean versal = type == Unisim.DSP_CPLX_STAGE0 || type == Unisim.LOOKAHEAD8;
        Design design = routed ? createRoutedDesign(netName)
                : new Design("hard_block_ties", versal ? "xcvc1902-vsvd1760-2MP-e-S" : "xcsu200p-nbva1089-1-e");
        for (String siteName : sites.split(" ")) {
            addTiedBlock(design, getStaticNet(design, netName), type, siteName, pinName, siteRouted);
        }
        return design;
    }

    /** Adds a cell with one input on GND or VCC. */
    private static void addTiedBlock(Design design, Net net, Unisim type, String siteName, String pinName,
                                     boolean siteRouted) {
        Site site = design.getDevice().getSite(siteName);
        Cell cell = design.createCell("block_" + siteName, type);
        Assertions.assertTrue(design.placeCell(cell, site, site.getBEL(type.name()),
                Collections.singletonMap(pinName, pinName)));
        EDIFTools.getStaticNet(net.getType(), design.getTopEDIFCell(), design.getNetlist()).createPortInst(pinName, cell);
        if (siteRouted) {
            BELPin pin = cell.getBEL().getPin(pinName);
            Assertions.assertTrue(cell.getSiteInst().routeIntraSiteNet(net,
                    site.getBEL(pin.getConnectedSitePinName()).getPins()[0], pin));
        }
    }

    /**
     * Placed cells with unconnected inputs, and with inputs on GND or VCC without site routing. Vivado ties
     * inputs with a library default when it opens the design, and wants these ties routed. The statuses are
     * those that Vivado gives.
     */
    @ParameterizedTest
    @CsvSource({
            // Only placed, next to routing of the constant: the default at the site pin, VCC if inverted
            "xcsu200p-nbva1089-1-e,GND,DSP_M_DATA,DSP48E2_X0Y10/DSP_M_DATA,'',true,PARTIAL",
            "xcsu200p-nbva1089-1-e,VCC,DSP_M_DATA,DSP48E2_X0Y10/DSP_M_DATA,'',true,PARTIAL",
            "xcsu200p-nbva1089-1-e,GND,FDRE,SLICE_X50Y50/AFF,'',true,ROUTED",
            "xcsu200p-nbva1089-1-e,VCC,FDRE,SLICE_X50Y50/AFF,'',true,PARTIAL",
            "xcsu200p-nbva1089-1-e,GND,LUT6,SLICE_X50Y50/A6LUT,'',true,ROUTED",
            "xcsu200p-nbva1089-1-e,GND,CARRY8,SLICE_X50Y50/CARRY8,'',true,ROUTED",
            // An input on GND or VCC in a slice
            "xcsu200p-nbva1089-1-e,GND,LUT1,SLICE_X50Y50/A6LUT,I0,false,INTRASITE",
            "xcsu200p-nbva1089-1-e,GND,LUT2,SLICE_X50Y50/A6LUT,I0 I1,false,INTRASITE",
            "xcsu200p-nbva1089-1-e,GND,LUT2,SLICE_X50Y50/A6LUT,I0,false,UNROUTED",
            "xcsu200p-nbva1089-1-e,GND,FDRE,SLICE_X50Y50/AFF,D,false,INTRASITE",
            "xcsu200p-nbva1089-1-e,GND,FDRE,SLICE_X50Y50/AFF,R,false,UNROUTED",
            "xcsu200p-nbva1089-1-e,VCC,FDRE,SLICE_X50Y50/AFF,D,false,UNROUTED",
            "xcsu200p-nbva1089-1-e,GND,CARRY8,SLICE_X50Y50/CARRY8,DI[0],false,INTRASITE",
            "xcvc1902-vsvd1760-2MP-e-S,GND,LUT1,SLICE_X100Y100/A6LUT,I0,false,INTRASITE",
            "xcvc1902-vsvd1760-2MP-e-S,VCC,LUT1,SLICE_X100Y100/A6LUT,I0,false,INTRASITE",
            "xcvc1902-vsvd1760-2MP-e-S,VCC,LUT2,SLICE_X100Y100/A6LUT,I0,false,UNROUTED",
            "xcvc1902-vsvd1760-2MP-e-S,GND,FDRE,SLICE_X100Y100/AFF,D,false,INTRASITE",
            "xcvc1902-vsvd1760-2MP-e-S,GND,FDRE,SLICE_X100Y100/AFF,R,false,UNROUTED",
            "xcvc1902-vsvd1760-2MP-e-S,VCC,FDRE,SLICE_X100Y100/AFF,D,false,UNROUTED",
    })
    public void testReportRouteStatusLibraryTies(String part, String constant, Unisim type, String bel, String pins,
                                                 boolean routed, NetRouteStatus expected) {
        Design design = createLibraryTies(part, constant, type, bel, pins, routed);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        String netName = constant.equals("GND") ? Net.GND_NET : Net.VCC_NET;
        assertNetStatuses(rrs, new String[]{netName + (routed ? "=HAS_ROUTING," : "=") + expected});
    }

    /** Site routing of the library default to unconnected inputs is no tie, if no routing leads to the site pins. */
    @ParameterizedTest
    @CsvSource({
            "GND,BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,PARTIAL",
            "VCC,BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,PARTIAL",
            "GND,BUFGCE,BUFGCE_HDIO_X3Y7/BUFCE,ROUTED",
            "VCC,BUFGCE,BUFGCE_HDIO_X3Y7/BUFCE,PARTIAL",
            "GND,FDRE,SLICE_X50Y50/AFF,ROUTED",
            "VCC,FDRE,SLICE_X50Y50/AFF,PARTIAL",
    })
    public void testReportRouteStatusSiteRoutedLibraryTies(String constant, Unisim type, String bel, NetRouteStatus expected) {
        Design design = createLibraryTies("xcsu200p-nbva1089-1-e", constant, type, bel, "", true);
        Cell cell = design.getCell("tied");
        SiteInst si = cell.getSiteInst();
        for (Map.Entry<String, NetType> e : CellPinStaticDefaults.getCellPinDefaultsMap().get(design.getSeries()).get(type).entrySet()) {
            String physPin = cell.getPhysicalPinMapping(e.getKey());
            BELPin belPin = cell.getBEL().getPin(physPin == null ? e.getKey() : physPin);
            // (all of these inputs are on VCC at the site pin, and inverted for GND)
            BELPin source = belPin.getSourcePin();
            if (e.getValue() == NetType.GND) {
                BELPin inverting = source.getBEL().getInvertingPin();
                Assertions.assertTrue(si.routeIntraSiteNet(design.getVccNet(), inverting.getSourcePin(), inverting), e.getKey());
                si.addSitePIP(source.getBELName(), inverting.getName());
                Assertions.assertTrue(si.routeIntraSiteNet(design.getGndNet(), source, belPin), e.getKey());
            } else {
                BELPin sitePin = source.isSitePort() ? source : source.getBEL().getNonInvertingPin().getSourcePin();
                Assertions.assertTrue(si.routeIntraSiteNet(design.getVccNet(), sitePin, belPin), e.getKey());
            }
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        String netName = constant.equals("GND") ? Net.GND_NET : Net.VCC_NET;
        assertNetStatuses(rrs, new String[]{netName + "=HAS_ROUTING," + expected});
    }

    /**
     * A clock buffer alone in a design, with the given ones of its unconnected inputs routed (all from VCC, inverted
     * in the site for GND). Vivado connects all of them in the netlist, so that it reports GND and VCC even if they
     * have no other loads. The statuses are those that Vivado gives.
     */
    @ParameterizedTest
    @CsvSource({
            "BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,CE CLR,INTRASITE,'HAS_ROUTING,ROUTED'",
            "BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,CLR,INTRASITE,'HAS_ROUTING,PARTIAL'",
            "BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,CE,UNROUTED,'HAS_ROUTING,PARTIAL'",
            "BUFGCE_DIV,BUFGCE_DIV_X0Y15/BUFGCE_DIV,'',UNROUTED,UNROUTED",
            "BUFGCE,BUFGCE_HDIO_X3Y7/BUFCE,CE,,'HAS_ROUTING,ROUTED'",
            "BUFGCE,BUFGCE_HDIO_X3Y7/BUFCE,'',,UNROUTED",
            // (the clocks of block RAMs are connected to VCC)
            "RAMB36E2,RAMB36_X3Y47/RAMB36E2,'',,UNROUTED",
    })
    public void testReportRouteStatusRoutedClockBufferDefaults(Unisim type, String bel, String routedPins, String gnd,
                                                               String vcc) {
        Design design = new Design("clock_buffer", "xcsu200p-nbva1089-1-e");
        Cell cell = design.createAndPlaceCell("buffer", type, bel);
        SiteInst si = cell.getSiteInst();
        for (String pin : routedPins.isEmpty() ? new String[0] : routedPins.split(" ")) {
            String physPin = cell.getPhysicalPinMapping(pin);
            BELPin belPin = cell.getBEL().getPin(physPin == null ? pin : physPin);
            BELPin sitePin = belPin.getSourcePin().getBEL().getNonInvertingPin().getSourcePin();
            Assertions.assertTrue(si.routeIntraSiteNet(design.getVccNet(), sitePin, belPin), pin);
            design.getVccNet().createPin(sitePin.getBELName(), si);
        }
        if (!routedPins.isEmpty()) {
            RWRoute.routeDesignFullNonTimingDriven(design);
        }
        Map<String, EnumSet<NetRouteStatus>> statuses = ReportRouteStatus.reportRouteStatus(design, true).getNetStatuses();
        for (String[] e : new String[][]{{Net.GND_NET, gnd}, {Net.VCC_NET, vcc}}) {
            EnumSet<NetRouteStatus> expected = (e[1] == null) ? null : Arrays.stream(e[1].split(","))
                    .map(NetRouteStatus::valueOf).collect(Collectors.toCollection(() -> EnumSet.noneOf(NetRouteStatus.class)));
            Assertions.assertEquals(expected, statuses.get(e[0]), e[0]);
        }
    }

    /** VCC on a LUT needs no routing, unless the design has a flip-flop (except in 7-series) or a 5-input LUT. */
    @ParameterizedTest
    @CsvSource({
            "xcsu200p-nbva1089-1-e,SLICE_X50Y50,SLICE_X50Y60,UNROUTED",
            "xcvc1902-vsvd1760-2MP-e-S,SLICE_X100Y100,SLICE_X110Y110,UNROUTED",
            "xc7k70tfbg676-1,SLICE_X50Y50,SLICE_X50Y60,INTRASITE",
    })
    public void testReportRouteStatusVccInSlices(String part, String lutSite, String otherSite, NetRouteStatus withFlipFlop) {
        Design design = createLibraryTies(part, "VCC", Unisim.LUT1, lutSite + "/A6LUT", "I0", false);
        assertNetStatuses(ReportRouteStatus.reportRouteStatus(design, true), new String[]{Net.VCC_NET + "=INTRASITE"});
        Cell ff = design.createAndPlaceCell("ff", Unisim.FDRE, otherSite + "/AFF");
        EDIFNet signal = design.createNet("signal").getLogicalNet();
        for (String pin : new String[]{"C", "CE", "D", "R", "Q"}) {
            signal.createPortInst(pin, ff);
        }
        assertNetStatuses(ReportRouteStatus.reportRouteStatus(design, true), new String[]{Net.VCC_NET + "=" + withFlipFlop});
        design.removeCell(ff);
        design.createAndPlaceCell("lut5", Unisim.LUT1, otherSite + "/A5LUT");
        assertNetStatuses(ReportRouteStatus.reportRouteStatus(design, true), new String[]{Net.VCC_NET + "=UNROUTED"});
    }

    /**
     * Inputs that are marked as disconnected on purpose, as in an abstract shell, need no routing. (Vivado reports so
     * for the abstract shells that it writes, but it ties these inputs in a design made like this one.)
     */
    @Test
    public void testReportRouteStatusAbstractShell() {
        Design design = createLibraryTies("xcsu200p-nbva1089-1-e", "VCC", Unisim.FDRE, "SLICE_X50Y50/AFF", "", true);
        for (String pin : new String[]{"CE", "R"}) {
            ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
            assertNetStatuses(rrs, new String[]{Net.VCC_NET + "=HAS_ROUTING,PARTIAL"});
            design.getCell("tied").getEDIFCellInst().addProperty("PinAttr:" + pin + ":KEEP_PRSHELL_DISCONNECT", true);
        }
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        assertNetStatuses(rrs, new String[]{Net.VCC_NET + "=HAS_ROUTING,ROUTED"});

        design = createLibraryTies("xcsu200p-nbva1089-1-e", "GND", Unisim.LUT2, "SLICE_X50Y50/A6LUT", "I0", false);
        design.getCell("tied").getEDIFCellInst().addProperty("PinAttr:I1:KEEP_PRSHELL_DISCONNECT", true);
        assertNetStatuses(ReportRouteStatus.reportRouteStatus(design, true), new String[]{Net.GND_NET + "=INTRASITE"});
    }

    /** Places a cell with some inputs on a constant (without site routing), alone or in a small routed design. */
    static Design createLibraryTies(String part, String constant, Unisim type, String bel, String pins, boolean routed) {
        String netName = constant.equals("GND") ? Net.GND_NET : Net.VCC_NET;
        Design design = routed ? createRoutedDesign(netName) : new Design("library_ties", part);
        Assertions.assertEquals(part, design.getPartName());
        Cell cell = design.createAndPlaceCell("tied", type, bel);
        EDIFNet net = EDIFTools.getStaticNet(NetType.valueOf(constant), design.getTopEDIFCell(), design.getNetlist());
        for (String pin : pins.isEmpty() ? new String[0] : pins.split(" ")) {
            EDIFPort port = cell.getEDIFCellInst().getPort(EDIFTools.getRootBusName(pin));
            net.createPortInst(port, port.isBus() ? port.getPortIndexFromNameIndex(EDIFTools.getPortIndexFromName(pin)) : -1,
                    cell.getEDIFCellInst());
        }
        return design;
    }

    /** A constant on a placed top level output port, without a buffer or routing: Vivado reports it as unrouted. */
    @ParameterizedTest
    @CsvSource({"GND,GLOBAL_LOGIC0", "VCC,GLOBAL_LOGIC1"})
    public void testReportRouteStatusConstantOnPlacedPort(NetType constant, String netName) {
        Design design = createConstantOnPlacedPort(constant);
        ReportRouteStatusResult rrs = ReportRouteStatus.reportRouteStatus(design, true);
        assertNetStatuses(rrs, new String[]{netName + "=UNROUTED"});
    }

    static Design createConstantOnPlacedPort(NetType constant) {
        Design design = new Design("constant_on_port", "xcvu3p-ffvc1517-2-e");
        EDIFPort port = design.getTopEDIFCell().createPort("o", EDIFDirection.OUTPUT, 1);
        EDIFTools.getStaticNet(constant, design.getTopEDIFCell(), design.getNetlist()).createPortInst(port);
        SiteInst si = design.createSiteInst("IOB_X0Y130");
        Cell portCell = new Cell("o", si.getBEL("PAD"));
        portCell.setType(Cell.PORT_TYPE);
        si.addCell(portCell);
        return design;
    }

    /**
     * Creates a small routed design, with a flip-flop named "load" whose D input is on the given net: GND,
     * VCC, or "sig" (the output of another flip-flop).
     */
    private static Design createRoutedDesign(String netName) {
        Design design = new Design("routed", "xcsu200p-nbva1089-1-e");
        Cell lut = design.createAndPlaceCell("lut", Unisim.LUT1, "SLICE_X40Y100/A6LUT");
        LUTTools.configureLUT(lut, "O=I0");
        Cell src = design.createAndPlaceCell("src", Unisim.FDRE, "SLICE_X40Y101/AFF");
        Cell load = design.createAndPlaceCell("load", Unisim.FDRE, "SLICE_X42Y100/AFF");
        Net clk = design.createNet("clk");
        Net sig = design.createNet("sig");
        Net net = netName.equals(sig.getName()) ? sig : getStaticNet(design, netName);
        ECOTools.connectNet(design, src, "Q", sig);
        Net lutIn = design.createNet("lut_in");
        ECOTools.connectNet(design, load, "Q", lutIn);
        ECOTools.connectNet(design, lut, "I0", lutIn);
        ECOTools.connectNet(design, lut, "O", clk);
        for (Cell ff : new Cell[]{src, load}) {
            ECOTools.connectNet(design, ff, "C", clk);
            ECOTools.connectNet(design, ff, "CE", design.getVccNet());
            ECOTools.connectNet(design, ff, "R", design.getGndNet());
        }
        ECOTools.connectNet(design, src, "D", design.getGndNet());
        ECOTools.connectNet(design, load, "D", net);
        RWRoute.routeDesignFullNonTimingDriven(design);
        return design;
    }

    private static Net getStaticNet(Design design, String netName) {
        return netName.equals(Net.GND_NET) ? design.getGndNet() : design.getVccNet();
    }

    private static void addSingleNodeRoute(Net net, Node node) {
        net.addPIP(new PIP(node.getTile(), node.getWireIndex(), PIP.NULL_END_WIRE_IDX));
    }
}
