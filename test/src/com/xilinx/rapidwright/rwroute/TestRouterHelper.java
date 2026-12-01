/*
 * Copyright (c) 2023-2025, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.rwroute;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.design.TestDesignHelper;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.design.tools.LUTTools;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFPortInst;
import com.xilinx.rapidwright.edif.EDIFTools;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.support.rwroute.RouterHelperSupport;
import com.xilinx.rapidwright.timing.delayestimator.DelayEstimator;
import com.xilinx.rapidwright.timing.family.Corner;
import com.xilinx.rapidwright.timing.sta.FamilyArcProvider;
import com.xilinx.rapidwright.util.Pair;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public class TestRouterHelper {
    @ParameterizedTest
    @CsvSource({
            "xcvu3p,SLICE_X0Y0,COUT,null",
            "xcvu3p,SLICE_X0Y299,COUT,null",
            "xcvu3p,SLICE_X0Y0,A_O,CLEL_R_X0Y0/CLE_CLE_L_SITE_0_A_O",
            "xcvu3p,GTYE4_CHANNEL_X0Y12,TXOUTCLK_INT,null",
            "xcvu3p,IOB_X1Y95,I,INT_INTF_L_IO_X72Y109/LOGIC_OUTS_R23",
            "xcvu3p,IOB_X1Y80,I,INT_INTF_L_IO_X72Y92/LOGIC_OUTS_R22",
            "xcvu3p,IOB_X1Y179,I,INT_INTF_L_CMT_X72Y208/LOGIC_OUTS_R18",
            "xcvu3p,IOB_X1Y75,I,INT_INTF_L_CMT_X72Y88/LOGIC_OUTS_R18",
            "xcvu3p,IOB_X1Y184,I,INT_INTF_L_IO_X72Y212/LOGIC_OUTS_R22",
            "xcvu3p,MMCM_X0Y0,LOCKED,INT_INTF_L_IO_X36Y54/LOGIC_OUTS_R0",
            "xcvp1002,MMCM_X2Y0,LOCKED,BLI_CLE_BOT_CORE_X27Y0/LOGIC_OUTS_D23"
    })
    public void testProjectOutputPinToINTNode(String partName, String siteName, String pinName, String nodeAsString) {
        Design design = new Design("design", partName);
        SiteInst si = design.createSiteInst(siteName);
        SitePinInst spi = new SitePinInst(pinName, si);
        Assertions.assertEquals(nodeAsString, String.valueOf(RouterHelper.projectOutputPinToINTNode(spi)));
    }

    @ParameterizedTest
    @CsvSource({
            "xcvu3p,MMCM_X0Y0,PSEN,INT_X36Y56/IMUX_W0",
            "xcvu3p,BUFGCE_X0Y58,CLK_IN,INT_X36Y151/IMUX_W34",
            // CLK_IN is also fed by many MMCM/PLL outputs and clock routing tracks of its CMT tile
            "xcku9p-ffve900-2-e,BUFGCE_X0Y72,CLK_IN,INT_X65Y211/IMUX_E24",
            "xcvp1002,MMCM_X2Y0,PSEN,INT_X27Y0/IMUX_B_W24"
    })
    public void testProjectInputPinToINTNode(String partName, String siteName, String pinName, String nodeAsString) {
        Design design = new Design("design", partName);
        SiteInst si = design.createSiteInst(siteName);
        SitePinInst spi = new SitePinInst(pinName, si);
        Assertions.assertEquals(nodeAsString, String.valueOf(RouterHelper.projectInputPinToINTNode(spi)));
    }

    /**
     * The OUTB_B_IN input of a slave IOB is fed only by the OUTB_B output of its master (e.g. the inverted output of
     * a differential output buffer). That output pin's node is also reachable through a routethru of the master site
     * (from its OP input, itself fed from the fabric through a bitslice routethru), so while the master's OUTB_B is
     * not in use the input still projects onto that fabric node; once it is in use, the input is fed by it directly
     * and must not project onto an INT tile node at all.
     */
    @ParameterizedTest
    @CsvSource({
            "true,null",
            "false,INT_X36Y271/IMUX_W16"
    })
    public void testProjectInputPinToINTNodeFromUsedSiteOutput(boolean masterOutputUsed, String nodeAsString) {
        Design design = new Design("design", "xcvu3p");
        SiteInst master = design.createSiteInst("IOB_X0Y234");
        SiteInst slave = design.createSiteInst("IOB_X0Y235");
        Net net = design.createNet("outb");
        if (masterOutputUsed) {
            net.createPin("OUTB_B", master);
        }
        SitePinInst sink = net.createPin("OUTB_B_IN", slave);
        Assertions.assertEquals(nodeAsString, String.valueOf(RouterHelper.projectInputPinToINTNode(sink)));
        // The master's own OP input (fed from the fabric through a bitslice routethru) still projects
        SitePinInst op = design.createNet("op").createPin("OP", master);
        Assertions.assertEquals("INT_X36Y271/IMUX_W16", String.valueOf(RouterHelper.projectInputPinToINTNode(op)));
    }

    @ParameterizedTest
    @MethodSource
    public void testInvertPossibleGndPinsToVccPins(String partName, String siteName, List<String> pinNamesAndInverted) {
        Design design = new Design("design", partName);
        SiteInst si = design.createSiteInst(siteName);
        Map<SitePinInst, Boolean> expectedResult = new HashMap<>(pinNamesAndInverted.size());
        Net gndNet = design.getGndNet();
        for (String pinNameAndInverted : pinNamesAndInverted) {
            String[] split = pinNameAndInverted.split(",", 2);
            String pinName = split[0];
            Boolean inverted = Boolean.parseBoolean(split[1]);
            SitePinInst spi = new SitePinInst(pinName, si);
            gndNet.addPin(spi);
            expectedResult.put(spi, inverted);
        }

        RouterHelper.invertPossibleGndPinsToVccPins(design, gndNet.getPins());

        Net vccNet = design.getVccNet();
        for (Map.Entry<SitePinInst, Boolean> e : expectedResult.entrySet()) {
            SitePinInst spi = e.getKey();
            boolean expectVcc = e.getValue();
            Assertions.assertSame(expectVcc ? vccNet : gndNet, spi.getNet());
        }
    }

    public static Stream<Arguments> testInvertPossibleGndPinsToVccPins() {
        return Stream.of(
                Arguments.of("xcvu3p", "RAMB36_X0Y0", Arrays.asList(
                        "ENAL,true",
                        "ENAU,true",
                        "ENBL,true",
                        "ENBU,true",
                        "RSTFIFO,true",
                        "RSTRAMAL,true",
                        "RSTRAMAU,true",
                        "RSTRAMBL,true",
                        "RSTRAMBU,true",
                        "RSTREGAL,true",
                        "RSTREGAU,true",
                        "RSTREGBL,true",
                        "RSTREGBU,true",

                        "CLKAL,false",
                        "CLKAU,false",
                        "CLKBL,false",
                        "CLKBU,false",
                        "ADDRENAL,false",
                        "ADDRENAU,false",
                        "REGCEAL,false",
                        "REGCEAU,false"
                        )),
                Arguments.of("xcvu3p", "DSP48E2_X0Y0", Arrays.asList(
                        "ALUMODE0,true",
                        "ALUMODE1,true",
                        "ALUMODE2,true",
                        "ALUMODE3,true",
                        "CARRYIN,true",
                        "CLK,true",
                        "INMODE0,true",
                        "INMODE1,true",
                        "INMODE2,true",
                        "INMODE3,true",
                        "INMODE4,true",
                        "OPMODE0,true",
                        "OPMODE1,true",
                        "OPMODE2,true",
                        "OPMODE3,true",
                        "OPMODE4,true",
                        "OPMODE5,true",
                        "OPMODE6,true",
                        "OPMODE7,true",
                        "OPMODE8,true",
                        "RSTA,true",
                        "RSTALLCARRYIN,true",
                        "RSTALUMODE,true",
                        "RSTB,true",
                        "RSTC,true",
                        "RSTCTRL,true",
                        "RSTD,true",
                        "RSTINMODE,true",
                        "RSTM,true",
                        "RSTP,true",

                        "CEINMODE,false",
                        "CED,false",
                        "CEAD,false"
                )),
                Arguments.of("xcvu3p", "URAM288_X0Y0", Arrays.asList(
                        "CLK,true",
                        "EN_A,true",
                        "EN_B,true",
                        "RDB_WR_A,true",
                        "RDB_WR_B,true",
                        "RST_A,true",
                        "RST_B,true",

                        "SLEEP,false",
                        "ADDR_A0,false",
                        "ADDR_A1,false",
                        "ADDR_A2,false"
                )),
                Arguments.of("xcvu3p", "SLICE_X1Y0", Arrays.asList(
                        "CLK1,true",
                        "CLK2,true",
                        "SRST1,true",
                        "SRST2,true",
                        "LCLK,true",

                        "CKEN1,false",
                        "CKEN2,false",
                        "CKEN3,false",
                        "CKEN4,false",
                        "WCKEN,false",
                        "CIN,false"
                ))
        );
    }

    @Test
    public void testProjectOutputPinToINTNodeBitslice() {
        Design d = new Design("test", "xcvu19p-fsva3824-1-e");

        String[] testSites = { "SLICE_X0Y1199", "SLICE_X1Y1199" };
        for (String siteName : testSites) {
            SiteInst si = d.createSiteInst(siteName);
            for (String pinName : si.getSitePinNames()) {
                SitePinInst pin = new SitePinInst(pinName, si);
                // Only test output pins to project
                if (!pin.isOutPin() || pin.getName().equals("COUT")) {
                    continue;
                }

                Node intNode = RouterHelper.projectOutputPinToINTNode(pin);
                Assertions.assertNotNull(intNode);
            }
        }

        SiteInst si = d.createSiteInst(d.getDevice().getSite("BITSLICE_RX_TX_X1Y78"));
        SitePinInst p = new SitePinInst("TX_T_OUT", si);
        Node intNode = RouterHelper.projectOutputPinToINTNode(p);

        Assertions.assertEquals(intNode.toString(), "INT_INTF_L_CMT_X182Y90/LOGIC_OUTS_R19");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testInvertPossibleGndPinsToVccPinsLutInput(boolean invertLutInputs) {
        Design design = new Design("design", "xcvu3p");
        Cell cell = design.createAndPlaceCell("lut", Unisim.LUT1, "SLICE_X0Y0/A6LUT");
        LUTTools.configureLUT(cell, "O=~I0");
        Assertions.assertEquals("O=!I0", LUTTools.getLUTEquation(cell));

        Net gndNet = design.getGndNet();
        SitePinInst spi = gndNet.connect(cell, "I0");

        EDIFCellInst eci = cell.getEDIFCellInst();
        EDIFPortInst epi = eci.getPortInst("I0");
        Assertions.assertTrue(epi.getNet().isGND());

        // Check A6 was inverted, and it was moved off gndNet
        Set<SitePinInst> invertedPins = RouterHelper.invertPossibleGndPinsToVccPins(design, gndNet.getPins(), invertLutInputs);
        if (invertLutInputs) {
            Assertions.assertEquals("[" + spi + "]", invertedPins.toString());
        } else {
            Assertions.assertTrue(invertedPins.isEmpty());
        }
        Assertions.assertEquals(invertLutInputs, gndNet.getPins().isEmpty());

        Net targetNet = invertLutInputs ? design.getVccNet() : design.getGndNet();
        Net sourceNet = !invertLutInputs ? design.getVccNet() : design.getGndNet();
        Assertions.assertEquals("[" + spi + "]", targetNet.getPins().toString());
        Assertions.assertTrue(sourceNet.getPins().isEmpty());
        if (invertLutInputs) {
            // Must have moved onto vccNet, and the LUT mask inverted
            Assertions.assertEquals("O=I0", LUTTools.getLUTEquation(cell));

            // Check logical connection too
            Assertions.assertTrue(epi.getNet().isVCC());

            // Now undo this optimization by going from VCC pin back to GND pin
            RouterHelperSupport.invertVccLutPinsToGndPins(design, invertedPins);

            // Check that pin is back on the original VCC net
            Assertions.assertTrue(targetNet.getPins().isEmpty());
            Assertions.assertEquals("[" + spi + "]", sourceNet.getPins().toString());
        }

        // Check that LUT equation is back to normal
        Assertions.assertEquals("O=!I0", LUTTools.getLUTEquation(cell));
        Assertions.assertTrue(spi.getNet().isGNDNet());
        Assertions.assertTrue(epi.getNet().isGND());
    }

    @ParameterizedTest
    @CsvSource({"" +
            "false,false",
            "false,true",
            "true,false",
            "true,true"
    })
    public void testInvertPossibleGndPinsToVccPinsLutInputOnlyIfFlattenedAndUniquified(boolean flatten, boolean uniquify) {
        Design design = RapidWrightDCP.loadDCP("picoblaze4_ooc_X6Y60_X6Y65_X10Y60_X10Y65.dcp");

        Assertions.assertEquals(1, design.getModules().size());
        Assertions.assertEquals(4, design.getModuleInsts().size());

        if (flatten) {
            // Since ModuleInst-s (and indeed Vivado's write_edif) can create folded netlists,
            // completely flatten the design (required for ModuleInst designs) as well as uniqueify
            // all leaf cells so that modifying a LUT's INIT mask does not inadvertently modify
            // masks for other leaf cells
            design.flattenDesign();

            Assertions.assertEquals(0, design.getModules().size());
            Assertions.assertEquals(0, design.getModuleInsts().size());
        } else {
            // Not flattening nor uniquifying means that less/no opportunities exist for making
            // GND -> VCC transformations as they are only applied to uniquified LUTs.
            // It's assumed/expected that Vivado will pick up at least one error when RWRoute
            // incorrectly inverts a non-uniquified LUT
        }

        if (uniquify) {
            Boolean result = EDIFTools.uniqueifyNetlist(design);
            if (!flatten && uniquify) {
                // Cannot uniqueify without flattening -- skip test if this is the case
                Assumptions.assumeTrue(result != null);
            }
            Assertions.assertTrue(result);
        }

        RWRoute.preprocess(design);

        Net gndNet = design.getGndNet();
        List<SitePinInst> gndLutPins = new ArrayList<>();
        for (SitePinInst spi : gndNet.getPins()) {
            if (!spi.isLUTInputPin()) {
                continue;
            }
            gndLutPins.add(spi);
        }
        Assertions.assertFalse(gndLutPins.isEmpty());

        Set<SitePinInst> invertedPins = RouterHelper.invertPossibleGndPinsToVccPins(design, gndLutPins);

        // If not flattening/uniquifying, there must be no inverted pins
        Assertions.assertEquals(!flatten || !uniquify, invertedPins.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "xcvp1002,XPIO_NIBBLE_SC_1_X9Y0/XPIO_IOBPAIR_5_RXOUT_M_PIN,CMT_MMCM_X11Y0/CMT_MMCM_TOP_0_CLKIN1_PIN",
            "xcvp1002,CMT_MMCM_X11Y0/CMT_MMCM_TOP_0_CLKOUT0_PIN,CLK_REBUF_BUFGS_HSR_CORE_X8Y0/CLK_BUFGCE_59_I_PIN",
    })
    public void testFindPathBetweenNodes(String partName, String sourceNodeName, String sinkNodeName) {
        Device device = Device.getDevice(partName);
        Node sourceNode = device.getNode(sourceNodeName);
        Node sinkNode = device.getNode(sinkNodeName);

        List<Node> path = RouterHelper.findPathBetweenNodes(sourceNode, sinkNode);
        Assertions.assertTrue(path.size() > 2);
    }

    @Test
    public void testFindPathBetweenAdjacentNodesIsModifiable() {
        // A direct connection between adjacent nodes; RouteFixer clears and rebuilds the nodes of
        // every connection of a net that it fixes
        Device device = Device.getDevice("xcvp1002");
        Node sourceNode = device.getNode("CMT_MMCM_X11Y0/CMT_MMCM_TOP_0_CLKOUT0_PIN");
        Node sinkNode = sourceNode.getAllDownhillNodes().get(0);

        List<Node> path = RouterHelper.findPathBetweenNodes(sourceNode, sinkNode);
        Assertions.assertEquals(Arrays.asList(sinkNode, sourceNode), path);
        path.clear();
        path.add(sinkNode);
        Assertions.assertEquals(1, path.size());
    }

    /**
     * Checks that {@link RouterHelper#getSourceToSinkINTNodeDelays} accumulates delay in
     * source-to-sink order, rather than in {@link Net#getPIPs()} order which
     * {@link Net#setPIPs(Set)} leaves unspecified, and that it follows bidirectional PIPs in the
     * direction that {@link PIP#isReversed()} gives rather than the direction the device declares.
     */
    @ParameterizedTest
    @CsvSource({
            // Sink pin, the INT tile node it projects to, its expected delay (the fitted UltraScale+ model at
            // SLOW_MAX: e.g. for B3, the delays of the seven nodes from the source's to it and the fanout
            // delays that they incur where the net branches), and whether to reverse the order that the
            // net's PIPs are given in
            "B3,INT_X54Y135/IMUX_W25,158,false",
            "B3,INT_X54Y135/IMUX_W25,158,true",
            "D5,INT_X54Y135/IMUX_W31,158,false",
            "D5,INT_X54Y135/IMUX_W31,158,true",
            "H3,INT_X54Y135/IMUX_W33,158,false",
            "H3,INT_X54Y135/IMUX_W33,158,true",
            // A1 is the only sink reached through the reversed PIP below; walking that PIP in the
            // direction the device declares for it instead cuts A1 off from the two nodes ahead of it
            // (part of its 203 ps)
            "A1,INT_X54Y136/IMUX_W10,203,false",
            "A1,INT_X54Y136/IMUX_W10,203,true"
    })
    public void testGetSourceToSinkINTNodeDelays(String sinkPinName, String sinkNodeName,
                                                 short expectedDelay, boolean reversePipOrder) {
        Design design = new Design("design", "xcvu3p");
        Device device = design.getDevice();

        // A net taken from a Vivado-routed design, listed here in topological order, that fans out
        // to four sinks and that uses one bidirectional PIP in the reverse of the direction that
        // the device declares for it
        String[] pips = new String[]{
                "INT_X54Y135/INT.LOGIC_OUTS_W30->>INT_NODE_IMUX_60_INT_OUT1",
                "INT_X54Y135/INT.INT_NODE_IMUX_60_INT_OUT1->>BYPASS_W14",
                "INT_X54Y135/INT.BYPASS_W14->>INT_NODE_IMUX_50_INT_OUT1",
                "INT_X54Y135/INT.INT_NODE_IMUX_50_INT_OUT1->>BYPASS_W10",
                "INT_X54Y135/INT.BYPASS_W10->>INT_NODE_IMUX_41_INT_OUT1",
                "INT_X54Y135/INT.INT_NODE_IMUX_41_INT_OUT1->>IMUX_W25",
                "INT_X54Y135/INT.BYPASS_W10->>INT_NODE_IMUX_41_INT_OUT0",
                "INT_X54Y135/INT.INT_NODE_IMUX_41_INT_OUT0->>IMUX_W31",
                "INT_X54Y135/INT.BYPASS_W10->>INT_NODE_IMUX_40_INT_OUT0",
                "INT_X54Y135/INT.INT_NODE_IMUX_40_INT_OUT0->>IMUX_W33",
                "INT_X54Y135/INT.INT_NODE_IMUX_50_INT_OUT0<<->>BYPASS_W14",
                "INT_X54Y135/INT.INT_NODE_IMUX_50_INT_OUT0->>BOUNCE_W_13_FT0",
                "INT_X54Y136/INT.BOUNCE_W_BLN_13_FT1->>INT_NODE_IMUX_62_INT_OUT0",
                "INT_X54Y136/INT.INT_NODE_IMUX_62_INT_OUT0->>BYPASS_W5",
                "INT_X54Y136/INT.BYPASS_W5->>INT_NODE_IMUX_48_INT_OUT0",
                "INT_X54Y136/INT.INT_NODE_IMUX_48_INT_OUT0->>IMUX_W10"
        };
        if (reversePipOrder) {
            // Any permutation must give the same result; reversing puts every PIP ahead of its driver
            Collections.reverse(Arrays.asList(pips));
        }
        Net net = TestDesignHelper.createTestNet(design, "net", pips);

        // PIP.toString() does not capture that a bidirectional PIP is used in reverse
        for (PIP pip : net.getPIPs()) {
            if (pip.toString().equals("INT_X54Y135/INT.INT_NODE_IMUX_50_INT_OUT0<<->>BYPASS_W14")) {
                pip.setIsReversed(true);
            }
        }

        SiteInst si135 = design.createSiteInst("SLICE_X84Y135");
        SiteInst si136 = design.createSiteInst("SLICE_X84Y136");
        net.createPin("EQ", si135);
        for (String pinName : new String[]{"B3", "D5", "H3"}) {
            net.createPin(pinName, si135);
        }
        net.createPin("A1", si136);

        DelayEstimator estimator = DelayEstimator.create(device, false);
        Map<SitePinInst, Pair<Node,Short>> sinkNodeDelays = RouterHelper.getSourceToSinkINTNodeDelays(net, estimator);
        Assertions.assertEquals(net.getSinkPins().size(), sinkNodeDelays.size());

        SitePinInst sink = null;
        for (SitePinInst p : sinkNodeDelays.keySet()) {
            if (p.getName().equals(sinkPinName)) {
                sink = p;
                break;
            }
        }
        Assertions.assertNotNull(sink);
        Pair<Node,Short> nodeDelay = sinkNodeDelays.get(sink);
        Assertions.assertEquals(sinkNodeName, nodeDelay.getFirst().toString());
        Assertions.assertEquals(expectedDelay, (short) nodeDelay.getSecond());

        // With the pin delay, that is the route delay that the timing analysis charges this connection (the node
        // of a slice input pin is its INT tile node), up to the rounding
        FamilyArcProvider provider = new FamilyArcProvider(design, estimator, Corner.SLOW_MAX, estimator,
                Corner.SLOW_MAX);
        float routeDelay = provider.getRoutedDelays(net, net.getSource(), sink)[0];
        Assertions.assertEquals(routeDelay - estimator.getPinDelay(net.getSource(), sink), nodeDelay.getSecond(),
                0.51f);
    }

    /**
     * Sinks without a complete source-to-sink path on a partially routed net are omitted
     * so that callers can estimate their delays.
     */
    @Test
    public void testGetSourceToSinkINTNodeDelaysOnPartiallyRoutedNet() {
        Design design = new Design("partially_routed_net", "xcvu3p");
        Device device = design.getDevice();
        Net net = design.createNet("net");
        SitePinInst source = net.createPin("EQ", design.createSiteInst("SLICE_X84Y135"));
        SitePinInst sink = net.createPin("A1", design.createSiteInst("SLICE_X84Y136"));
        PIP sinkPip = device.getPIP("INT_X54Y136/INT.INT_NODE_IMUX_48_INT_OUT0->>IMUX_W10");
        net.setPIPs(Collections.singletonList(sinkPip));

        // This partially routed net has a PIP reaching the sink but no path from the source.
        Assertions.assertEquals(sink.getConnectedNode(), sinkPip.getEndNode());
        Assertions.assertNotEquals(source.getConnectedNode(), sinkPip.getStartNode());

        DelayEstimator estimator = DelayEstimator.create(device, false);
        Map<SitePinInst, Pair<Node, Short>> sinkNodeDelays =
                RouterHelper.getSourceToSinkINTNodeDelays(net, estimator);
        Assertions.assertFalse(sinkNodeDelays.containsKey(sink),
                "An unreachable sink on a partially routed net must not have a routed delay");
    }

    /**
     * A constant source has no route delay that this model describes, so rather than return one
     * (the sink pinfeed delay, which is all that a static net's routing would accumulate) a static
     * net is rejected outright.
     */
    @Test
    public void testGetSourceToSinkINTNodeDelaysRejectsStaticNet() {
        Design design = new Design("static_sink_delay", "xcvu3p");
        Net net = design.getVccNet();
        SiteInst site = design.createSiteInst("SLICE_X84Y136");
        net.createPin("A1", site);
        net.setPIPs(Collections.singletonList(design.getDevice().getPIP("INT_X54Y136/INT.VCC_WIRE->>IMUX_W10")));

        DelayEstimator estimator = DelayEstimator.create(design.getDevice(), false);
        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> RouterHelper.getSourceToSinkINTNodeDelays(net, estimator));
        Assertions.assertEquals("ERROR: Cannot compute route delays of static net " + net.getName(),
                e.getMessage());
    }

    /**
     * A direct connection (e.g. COUT -> CIN) projects onto no INT tile node, so the sink's own
     * node stands in for one. When its PIP is present the sink is reached and reported with the
     * delay of its dedicated route, which is that of the source's node; when it is absent the sink
     * is unreached and omitted, leaving a caller free to estimate a delay for it.
     */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testGetSourceToSinkINTNodeDelaysOnDirectConnection(boolean routed) {
        Design design = new Design("direct_connection", "xcvu3p");
        Device device = design.getDevice();
        Net net = design.createNet("carry");
        SitePinInst source = net.createPin("COUT", design.createSiteInst("SLICE_X84Y135"));
        SitePinInst sink = net.createPin("CIN", design.createSiteInst("SLICE_X84Y136"));
        PIP directPip = device.getPIP("CLEM_X54Y136/CLEM.CLE_CLE_M_SITE_0_CIN->CLE_CLE_M_SITE_0_CIN_PIN");
        Assertions.assertEquals(source.getConnectedNode(), directPip.getStartNode());
        Assertions.assertEquals(sink.getConnectedNode(), directPip.getEndNode());
        // A direct connection is exactly one that does not project onto an INT tile node
        Assertions.assertNull(RouterHelper.projectInputPinToINTNode(sink));
        if (routed) {
            net.setPIPs(Collections.singletonList(directPip));
        }

        DelayEstimator estimator = DelayEstimator.create(device, false);
        Map<SitePinInst, Pair<Node, Short>> sinkNodeDelays =
                RouterHelper.getSourceToSinkINTNodeDelays(net, estimator);

        Pair<Node, Short> sinkNodeDelay = sinkNodeDelays.get(sink);
        if (routed) {
            Assertions.assertNotNull(sinkNodeDelay,
                    "A routed direct connection must be reported as reached");
            // No INT tile node is walked through, so the sink node stands in for its INT node
            Assertions.assertEquals(sink.getConnectedNode(), sinkNodeDelay.getFirst());
            Assertions.assertEquals(RouterHelper.computeNodeDelay(estimator, source.getConnectedNode()),
                    sinkNodeDelay.getSecond().shortValue());
        } else {
            Assertions.assertNull(sinkNodeDelay,
                    "An unrouted direct connection must not have a routed delay");
        }
    }

    /**
     * A delay estimator that charges no delay to super long lines, as one that does not model SLR crossings.
     */
    private static DelayEstimator withoutSllDelays(DelayEstimator e) {
        return new DelayEstimator() {
            @Override
            public short getDelayOf(Node node) {
                return e.getDelayOf(node);
            }

            @Override
            public boolean isDelayCharged(Node node) {
                IntentCode ic = node.getIntentCode();
                return ic != IntentCode.NODE_LAGUNA_DATA && ic != IntentCode.NODE_SLL_DATA && e.isDelayCharged(node);
            }

            @Override
            public short getExtraDelay(Node parent, Node child) {
                return e.getExtraDelay(parent, child);
            }

            @Override
            public float getLookaheadDelayPerTileX() {
                return e.getLookaheadDelayPerTileX();
            }

            @Override
            public float getLookaheadDelayPerTileY() {
                return e.getLookaheadDelayPerTileY();
            }

            @Override
            public short getPreRouteBaseDelay() {
                return e.getPreRouteBaseDelay();
            }
        };
    }

    /**
     * Tests that a super long line that the delay estimator does not time gets no delay of 0 anywhere: both the
     * delay that the timing report computes and the creation of its timing-driven routing node throw.
     */
    @Test
    public void testSuperLongLineWithoutDelay() {
        Design design = new Design("top", "xcvu9p-flga2104-2L-e");
        Device device = design.getDevice();
        DelayEstimator fitted = DelayEstimator.create(device, false);
        DelayEstimator untimed = withoutSllDelays(fitted);
        Node sll = null;
        for (Tile tile : device.getAllTiles()) {
            for (int w = 0; w < tile.getWireCount() && sll == null; w++) {
                if (tile.getWireIntentCode(w) == IntentCode.NODE_LAGUNA_DATA) {
                    sll = Node.getNode(tile, w);
                }
            }
            if (sll != null) {
                break;
            }
        }
        Assertions.assertNotNull(sll);
        // The fitted model times it
        Assertions.assertTrue(fitted.isDelayCharged(sll));
        Assertions.assertTrue(RouterHelper.computeNodeDelay(fitted, sll) > 0);
        Assertions.assertFalse(untimed.isDelayCharged(sll));
        final Node node = sll;
        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> RouterHelper.computeNodeDelay(untimed, node));
        Assertions.assertTrue(e.getMessage().startsWith("ERROR: No delay is modelled for super long line"));
        RouteNodeGraphTimingDriven graph = new RouteNodeGraphTimingDriven(design,
                new RWRouteConfig(new String[] {}), untimed);
        e = Assertions.assertThrows(RuntimeException.class, () -> graph.getOrCreate(node));
        Assertions.assertTrue(e.getMessage().startsWith("ERROR: No delay is modelled for super long line"));
    }
}
