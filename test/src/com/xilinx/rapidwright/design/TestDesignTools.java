/*
 * Copyright (c) 2021-2022, Xilinx, Inc.
 * Copyright (c) 2022-2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Xilinx Research Labs.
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

package com.xilinx.rapidwright.design;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.xilinx.rapidwright.design.blocks.PBlock;
import com.xilinx.rapidwright.design.blocks.UtilizationType;
import com.xilinx.rapidwright.device.BEL;
import com.xilinx.rapidwright.device.BELClass;
import com.xilinx.rapidwright.device.BELPin;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePIP;
import com.xilinx.rapidwright.device.SiteTypeEnum;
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
import com.xilinx.rapidwright.rwroute.RouterHelper;
import com.xilinx.rapidwright.support.ChangeTrackingAssertions;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.tests.CodePerfTracker;
import com.xilinx.rapidwright.util.Pair;

public class TestDesignTools {

    private Pair<String,String> inputSiteWire1 = new Pair<>("SLICE_X16Y238","A2");

    private Pair<String,String> inputSiteWire2 = new Pair<>("SLICE_X13Y237","F5");

    private Map<Pair<String,String>,String> mimicInContextInputPortNetSiteRouting(Design design) {
        Map<Pair<String,String>,String> initialState = new HashMap<>();

        for (Pair<String,String> siteWire : Arrays.asList(inputSiteWire1, inputSiteWire2)) {
            SiteInst i = design.getSiteInstFromSiteName(siteWire.getFirst());
            Net net = i.getNetFromSiteWire(siteWire.getSecond());
            initialState.put(siteWire, net.getName());
            BELPin pin = i.getSiteWirePins(siteWire.getSecond())[0];
            i.unrouteIntraSiteNet(pin, pin);
            i.routeIntraSiteNet(design.getVccNet(), pin, pin);
        }

        return initialState;
    }

    @Test
    public void testResolveSiteRoutingFromInContextPorts() {
        String dcpPath = RapidWrightDCP.getString("picoblaze_ooc_X10Y235.dcp");
        Design design = Design.readCheckpoint(dcpPath, CodePerfTracker.SILENT);

        // Convert DCP to introduce test scenario
        Map<Pair<String,String>,String> initialSiteRoutes = mimicInContextInputPortNetSiteRouting(design);

        DesignTools.resolveSiteRoutingFromInContextPorts(design);

        for (Entry<Pair<String,String>,String> e : initialSiteRoutes.entrySet()) {
            SiteInst i = design.getSiteInstFromSiteName(e.getKey().getFirst());
            Net net = i.getNetFromSiteWire(e.getKey().getSecond());
            Assertions.assertEquals(net.getName(), e.getValue());
        }
    }

    @Test
    public void testCopyImplementationRouteThruVCCPinCheck() {
        String dcpPath = RapidWrightDCP.getString("bnn.dcp");
        Design srcDesign = Design.readCheckpoint(dcpPath);
        Design dstDesign = Design.readCheckpoint(dcpPath, true);
        DesignTools.copyImplementation(srcDesign, dstDesign, "bd_0_i/hls_inst/inst");

        SiteInst srcSiteInst = srcDesign.getSiteInstFromSiteName("SLICE_X73Y155");
        SiteInst dstSiteInst = dstDesign.getSiteInstFromSiteName(srcSiteInst.getSiteName());
        List<Pair<String,Boolean>> routeThrus = new ArrayList<>();
        routeThrus.add(new Pair<>("A6LUT", true)); // It has VCC pin
        routeThrus.add(new Pair<>("B6LUT", false)); // It does not have a VCC pin

        for (Pair<String, Boolean> routeThru : routeThrus) {
            Cell rtCell = dstSiteInst.getCell(routeThru.getFirst());
            Assertions.assertTrue(rtCell.isRoutethru());
            String siteWireName = rtCell.getBEL().getPin("A6").getSiteWireName();

            Assertions.assertEquals(srcSiteInst.getNetFromSiteWire(siteWireName).getName(),
                                    dstSiteInst.getNetFromSiteWire(siteWireName).getName());

            if (routeThru.getSecond()) {
                Assertions.assertEquals(dstSiteInst.getNetFromSiteWire(siteWireName),
                                        dstDesign.getVccNet());
            } else {
                Assertions.assertNotEquals(dstSiteInst.getNetFromSiteWire(siteWireName),
                                        dstDesign.getVccNet());
            }
        }
    }

    private void testCopyImplementationHelper(boolean keepStaticRouting, HashMap<String, Integer> numPIPs) {
        String dcpPath = RapidWrightDCP.getString("testCopyImplementation.dcp");
        String srcCellName = "clock_isolation";

        Design src = Design.readCheckpoint(dcpPath);

        DesignTools.createPossiblePinsToStaticNets(src);

        List<EDIFHierCellInst> srcCell = src.getNetlist().findCellInsts("*"+ srcCellName);
        String cellName = srcCell.get(0).getFullHierarchicalInstName();
        EDIFNetlist srcCellNetlist = EDIFTools.createNewNetlist(src.getNetlist().getHierCellInstFromName(cellName).getInst());
        EDIFTools.ensureCorrectPartInEDIF(srcCellNetlist, src.getPartName());
        Design d2 = new Design(srcCellNetlist);
        d2.setAutoIOBuffers(false);
        d2.setDesignOutOfContext(true);

        Map<String, String> cellMap = Collections.singletonMap(cellName, "");
        DesignTools.copyImplementation(src, d2,  keepStaticRouting, true, true, true, cellMap);

        Net vccNet = d2.getVccNet();
        Assertions.assertEquals(numPIPs.get(vccNet.getName()), vccNet.getPIPs().size());
        Net gndNet = d2.getGndNet();
        Assertions.assertEquals(numPIPs.get(gndNet.getName()), gndNet.getPIPs().size());
    }

    @Test
    public void testCopyImplementationWithCopyStaticNets() {
        boolean keepStaticRouting = true;
        HashMap<String, Integer> numPIPs = new HashMap<String, Integer>()
        {{
            put(Net.GND_NET,  201);
            put(Net.VCC_NET,  601);
        }};

        testCopyImplementationHelper(keepStaticRouting, numPIPs);
    }

    @Test
    public void testCopyImplementation() {
        boolean keepStaticRouting = false;
        HashMap<String, Integer> numPIPs = new HashMap<String, Integer>()
        {{
            put(Net.GND_NET,  0);
            put(Net.VCC_NET,  0);
        }};

        testCopyImplementationHelper(keepStaticRouting, numPIPs);
    }

    /**
     * Creates a design whose top cell has the ports I and O connected to an instance "sub" of a
     * new, empty cell that has the same two ports.
     */
    private static Design createDesignWithSubInst(String part, String subCellName) {
        Design design = new Design("top", part);
        EDIFCell top = design.getTopEDIFCell();
        EDIFCell subCell = new EDIFCell(design.getNetlist().getWorkLibrary(), subCellName);
        EDIFPort subIn = subCell.createPort("I", EDIFDirection.INPUT, 1);
        EDIFPort subOut = subCell.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCellInst subInst = top.createChildCellInst("sub", subCell);
        EDIFNet topIn = top.createNet("I");
        topIn.createPortInst(top.createPort("I", EDIFDirection.INPUT, 1));
        topIn.createPortInst(subIn, subInst);
        EDIFNet topOut = top.createNet("O");
        topOut.createPortInst(top.createPort("O", EDIFDirection.OUTPUT, 1));
        topOut.createPortInst(subOut, subInst);
        return design;
    }

    /**
     * Creates a source design for copyImplementation() where "sub" holds two chained LUT1s placed
     * on the A6LUT and B6LUT of the given site, so that the net between them ("sub/mid") leaves
     * the site through A_O.
     */
    private static Design createCopyImplementationSrc(String part, String siteName) {
        Design src = createDesignWithSubInst(part, "sub_mod");
        EDIFCell subCell = src.getTopEDIFCell().getCellInst("sub").getCellType();
        EDIFCell lut1 = src.getNetlist().getHDIPrimitive(Unisim.LUT1);
        EDIFCellInst lut0Inst = subCell.createChildCellInst("lut0", lut1);
        EDIFCellInst lut1Inst = subCell.createChildCellInst("lut1", lut1);
        EDIFNet subInNet = subCell.createNet("I");
        subInNet.createPortInst(subCell.getPort("I"));
        subInNet.createPortInst("I0", lut0Inst);
        EDIFNet subMidNet = subCell.createNet("mid");
        subMidNet.createPortInst("O", lut0Inst);
        subMidNet.createPortInst("I0", lut1Inst);
        EDIFNet subOutNet = subCell.createNet("O");
        subOutNet.createPortInst("O", lut1Inst);
        subOutNet.createPortInst(subCell.getPort("O"));

        Site site = src.getDevice().getSite(siteName);
        src.placeCell(src.createCell("sub/lut0", lut0Inst), site, site.getBEL("A6LUT"));
        src.placeCell(src.createCell("sub/lut1", lut1Inst), site, site.getBEL("B6LUT"));
        src.routeSites();
        return src;
    }

    /**
     * Adds a routed GND output pin on an empty site. Reading the design back from a DCP turns it
     * into a STATIC_SOURCE SiteInst.
     */
    private static void addRoutedGndSourcePin(Design design, String siteName, String pinName) {
        Site site = design.getDevice().getSite(siteName);
        SiteInst siteInst = new SiteInst(SiteInst.STATIC_SOURCE + "_" + siteName, site.getSiteTypeEnum());
        siteInst.place(site);
        SitePinInst pin = design.getGndNet().createPin(pinName, siteInst);
        design.getGndNet().addPIP(pin.getConnectedNode().getAllDownhillPIPs().get(0));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            // Not a pin of the copied implementation. Without eviction, the copied cells are
            // placed on the STATIC_SOURCE and silently missing from a written checkpoint.
            "H_O",
            // Also the source pin of the copied net "sub/mid". Without eviction, creating that
            // pin fails as the STATIC_SOURCE already has one of the same name.
            "A_O"
    })
    public void testCopyImplementationEvictsStaticSource(String staticSourcePin, @TempDir Path tempDir) {
        final String part = "xcvu3p";
        final String contestedSiteName = "SLICE_X0Y0";
        final String unrelatedSiteName = "SLICE_X2Y0";
        final String copiedNetName = "sub/mid";
        final String copiedNetSrcPin = "A_O";

        // Source design with a hierarchical instance "sub" placing two cells on contestedSiteName
        Design src = createCopyImplementationSrc(part, contestedSiteName);
        SitePinInst srcPin = src.getSiteInstFromSiteName(contestedSiteName).getSitePinInst(copiedNetSrcPin);
        Assertions.assertNotNull(srcPin);
        Assertions.assertEquals(copiedNetName, srcPin.getNet().getName());

        // Destination design with a matching hierarchical instance "sub" and a DCP-loaded
        // STATIC_SOURCE SiteInst occupying contestedSiteName (plus an unrelated STATIC_SOURCE)
        Design dstInit = createDesignWithSubInst(part, "sub_mod_old");
        addRoutedGndSourcePin(dstInit, contestedSiteName, staticSourcePin);
        addRoutedGndSourcePin(dstInit, unrelatedSiteName, "A_O");

        Path dstInDcp = tempDir.resolve("dst_in.dcp");
        dstInit.writeCheckpoint(dstInDcp);
        Design dst = Design.readCheckpoint(dstInDcp, CodePerfTracker.SILENT);

        SiteInst evicted = dst.getSiteInstFromSiteName(contestedSiteName);
        Assertions.assertNotNull(evicted);
        Assertions.assertTrue(evicted.getName().startsWith(SiteInst.STATIC_SOURCE));
        Assertions.assertFalse(dst.getSiteInsts().contains(evicted));
        SitePinInst evictedPin = evicted.getSitePinInst(staticSourcePin);
        Assertions.assertNotNull(evictedPin);

        SiteInst unrelated = dst.getSiteInstFromSiteName(unrelatedSiteName);
        Assertions.assertNotNull(unrelated);
        Assertions.assertTrue(unrelated.getName().startsWith(SiteInst.STATIC_SOURCE));

        DesignTools.copyImplementation(src, dst, "sub");

        // Evicted STATIC_SOURCE must be removed and replaced by a real SiteInst in dst.getSiteInsts()
        SiteInst replaced = dst.getSiteInstFromSiteName(contestedSiteName);
        Assertions.assertNotNull(replaced);
        Assertions.assertNotSame(evicted, replaced);
        Assertions.assertEquals(contestedSiteName, replaced.getName());
        Assertions.assertTrue(dst.getSiteInsts().contains(replaced));
        Assertions.assertNull(evicted.getDesign());
        Assertions.assertNull(evictedPin.getNet());
        Assertions.assertFalse(dst.getGndNet().getPins().contains(evictedPin));

        // The copied net gets its source pin on the real SiteInst, whether or not the evicted
        // STATIC_SOURCE had a pin of the same name
        SitePinInst copiedPin = replaced.getSitePinInst(copiedNetSrcPin);
        Assertions.assertNotNull(copiedPin);
        Assertions.assertNotSame(evictedPin, copiedPin);
        Assertions.assertSame(dst.getNet(copiedNetName), copiedPin.getNet());

        // A STATIC_SOURCE on a site that no copied cell uses is not evicted and keeps its pin.
        // The static nets themselves are unrouted when "sub" is made a black box for the copy.
        Assertions.assertSame(unrelated, dst.getSiteInstFromSiteName(unrelatedSiteName));
        Assertions.assertTrue(dst.getGndNet().getPins().contains(unrelated.getSitePinInst("A_O")));
        Assertions.assertFalse(dst.getGndNet().hasPIPs());

        // Both copied cells must be placed and survive checkpoint round-trip
        Assertions.assertSame(replaced, dst.getCell("sub/lut0").getSiteInst());
        Assertions.assertSame(replaced, dst.getCell("sub/lut1").getSiteInst());

        Path dstOutDcp = tempDir.resolve("dst_out.dcp");
        dst.writeCheckpoint(dstOutDcp);
        Design reloaded = Design.readCheckpoint(dstOutDcp, CodePerfTracker.SILENT);
        Cell reloadedLut0 = reloaded.getCell("sub/lut0");
        Cell reloadedLut1 = reloaded.getCell("sub/lut1");
        Assertions.assertNotNull(reloadedLut0);
        Assertions.assertNotNull(reloadedLut1);
        Assertions.assertTrue(reloadedLut0.isPlaced());
        Assertions.assertTrue(reloadedLut1.isPlaced());
        Assertions.assertEquals(contestedSiteName, reloadedLut0.getSiteName());
        Assertions.assertEquals(contestedSiteName, reloadedLut1.getSiteName());
    }

    @Test
    public void testCopyImplementationSiteInstNameCollision() {
        final String part = "xcvu3p";
        final String siteName = "SLICE_X0Y0";
        final String otherSiteName = "SLICE_X1Y0";

        Design src = createCopyImplementationSrc(part, siteName);
        Design dst = createDesignWithSubInst(part, "sub_mod_old");
        // The name of the SiteInst the cells are copied from is already used on another site
        Site otherSite = dst.getDevice().getSite(otherSiteName);
        Assertions.assertNotNull(dst.createSiteInst(siteName, otherSite.getSiteTypeEnum(), otherSite));

        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.copyImplementation(src, dst, "sub"));
        Assertions.assertNotNull(e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("already has a SiteInst with that name on site "
                + otherSiteName), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"picoblaze_ooc_X10Y235.dcp",
                            "picoblaze_partial.dcp",        // contains a routed clock net, with (many) bidir PIPs
    })
    public void testBatchRemoveSitePins(String path) {
        Design design = RapidWrightDCP.loadDCP(path);

        SiteInst si = design.getSiteInstFromSiteName("SLICE_X14Y238");
        Assertions.assertNotNull(si);

        Map<Net, Set<SitePinInst>> deferredRemovals = new HashMap<>();
        for (SitePinInst spi : si.getSitePinInsts()) {
            Net net = spi.getNet();
            Assertions.assertNotNull(net);
            deferredRemovals.computeIfAbsent(net, ($) -> new HashSet<>()).add(spi);
        }

        DesignTools.batchRemoveSitePins(deferredRemovals, true);

        Assertions.assertTrue(si.getSitePinInstMap().isEmpty());

        Map<String, Net> netSiteWireMap = si.getSiteWireToNetMap();
        for (Map.Entry<Net, Set<SitePinInst>> e : deferredRemovals.entrySet()) {
            for (SitePinInst spi : e.getValue()) {
                Assertions.assertFalse(netSiteWireMap.containsKey(spi.getSiteWireName()));
            }
        }
    }

    @Test
    public void testCreateMissingSitePinInstsInPins() {
        String dcpPath = RapidWrightDCP.getString("picoblaze_partial.dcp");
        Design design = Design.readCheckpoint(dcpPath);
        DesignTools.makePhysNetNamesConsistent(design);
        DesignTools.createMissingSitePinInsts(design);

        final Set<String> dualOutputNets = new HashSet<String>() {{
            add("picoblaze_2_25/processor/alu_result_0");
            add("picoblaze_2_25/processor/alu_result_2");
            add("picoblaze_0_43/processor/E[0]");
        }};

        final Set<String> possibleDualOutputNets = new HashSet<String>() {{
            add("picoblaze_2_25/processor/alu_result_1");
            add("picoblaze_8_43/processor/pc_move_is_valid");
        }};

        for (Net net : design.getNets()) {
            Collection<SitePinInst> pins = net.getPins();
            SitePinInst source = net.getSource();
            if (source != null) {
                Assertions.assertTrue(pins.contains(source));
            }
            SitePinInst altSource = net.getAlternateSource();
            if (altSource != null) {
                Assertions.assertTrue(pins.contains(altSource));
            }

            if (dualOutputNets.contains(net.getName())) {
                Assertions.assertNotNull(source);
                Assertions.assertNotNull(altSource);
            } else if (possibleDualOutputNets.contains(net.getName())) {
                Assertions.assertNotNull(source);
                Assertions.assertNull(altSource);
                altSource = DesignTools.getLegalAlternativeOutputPin(net);
                Assertions.assertNotNull(altSource);
                Assertions.assertNotEquals(altSource, source);
            }
        }
    }

    @Test
    public void testCreateMissingSitePinInstsMultiPinMap() {
        String dcpPath = RapidWrightDCP.getString("bnn.dcp");
        Design design = Design.readCheckpoint(dcpPath);
        DesignTools.createMissingSitePinInsts(design);

        Net net = design.getNet("bd_0_i/hls_inst/inst/grp_bin_conv_fu_485/grp_process_word_fu_2716/grp_conv_word_fu_523/conv_out_buffer_V_address0[1]");
        // Net connects to logical pins that map onto more than one physical pin
        // (H2 and [^H]2); make sure those non H2 pins are present
        String[] pins = new String[]{
                "SLICE_X81Y218/A2",
                "SLICE_X81Y218/B2",
                "SLICE_X81Y218/C2",
                "SLICE_X81Y218/D2",
                "SLICE_X81Y218/E2",
                "SLICE_X81Y218/F2",
                "SLICE_X81Y218/G2",

                "SLICE_X81Y218/H2"
        };

        Set<SitePinInst> netPins = new HashSet<>(net.getPins());
        for (String pin : pins) {
            String[] split = pin.split("/");
            SiteInst si = design.getSiteInstFromSiteName(split[0]);
            SitePinInst spi = si.getSitePinInst(split[1]);
            Assertions.assertNotNull(spi);
            Assertions.assertTrue(netPins.contains(spi));
        }
    }

    @Test
    public void testCreateMissingSitePinInstsNoConnectedNode() {
        Device device = Device.getDevice("xcvu3p");
        Design design = new Design("testDesign", device.getName());
        Cell cell = design.createAndPlaceCell("cell", Unisim.INBUF, "IOB_X0Y116/INBUF");

        EDIFCell topCell = design.getNetlist().getTopCell();
        EDIFPort pi = topCell.createPort("pi", EDIFDirection.INPUT, 1);
        EDIFNet edifNet = topCell.createNet("net");
        edifNet.createPortInst(pi);
        EDIFPortInst pad = edifNet.createPortInst("PAD", cell);

        Net net = design.createNet(edifNet.getName());
        BELPin bp = cell.getBELPin(pad);
        cell.getSiteInst().routeIntraSiteNet(net, bp, bp);
        DesignTools.createMissingSitePinInsts(design, net);

        Assertions.assertTrue(net.getPins().isEmpty());
    }

    /**
     * A net whose logical pins are known, but where one of those pins has no Cell behind it
     * (here, under a black box; equally, inside encrypted IP) must still have that pin
     * discovered by walking the site wires the net occupies.
     */
    @Test
    public void testCreateMissingSitePinInstsWithSomeBlackBoxSinks() {
        Device device = Device.getDevice("xcvu3p");
        Design design = new Design("testDesign", device.getName());
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell topCell = netlist.getTopCell();

        // Source is an ordinary placed cell that both netlist and design know about
        Cell lut = design.createAndPlaceCell("lut", Unisim.LUT1, "SLICE_X0Y0/A6LUT");

        // Sink is inside a black box: the netlist knows of the pin, but no Cell backs it
        EDIFCell bbCell = new EDIFCell(netlist.getWorkLibrary(), "bbCellType");
        bbCell.createPort("I", EDIFDirection.INPUT, 1);
        EDIFCellInst bb = bbCell.createCellInst("bb", topCell);

        EDIFNet edifNet = topCell.createNet("net");
        edifNet.createPortInst("O", lut.getEDIFCellInst());
        edifNet.createPortInst("I", bb);

        Net net = design.createNet(edifNet.getName());

        // Intra-site routing at the source, as a placed DCP would have it
        SiteInst srcSiteInst = lut.getSiteInst();
        srcSiteInst.routeIntraSiteNet(net, lut.getBEL().getPin("O6"), srcSiteInst.getBELPin("A_O", "A_O"));

        // ... and at the sink inside the black box, where no Cell remains to describe it
        SiteInst sinkSiteInst = design.createSiteInst(device.getSite("SLICE_X1Y0"));
        BELPin a1 = sinkSiteInst.getBELPin("A1", "A1");
        sinkSiteInst.routeIntraSiteNet(net, a1, a1);

        // The netlist does know both pins; it is the black box pin's Cell that is missing
        Assertions.assertEquals(2, netlist.getPhysicalPins(net).size());
        Assertions.assertNotNull(design.getCell("lut"));
        Assertions.assertNull(design.getCell("bb"));

        List<SitePinInst> newPins = DesignTools.createMissingSitePinInsts(design, net);
        Assertions.assertEquals("[OUT SLICE_X0Y0.A_O, IN SLICE_X1Y0.A1]", newPins.toString());
        // The site wire walk must not duplicate the pin the logical walk already created
        Assertions.assertEquals(2, net.getPins().size());
    }

    @Test
    public void testCreateMissingSitePinInstsInout() {
        Design design = RapidWrightDCP.loadDCP("inout.dcp");
        {
            Net i = design.getNet("i");
            Assertions.assertEquals(0, i.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, i).toString());

            Net o = design.getNet("o");
            Assertions.assertEquals(0, o.getPins().size());
            // Fully intra-site (OBUF to PAD)
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, o).toString());
        }
        {
            Net i = design.getNet("i2_p");
            // PAD to DIFFINBUF
            Assertions.assertEquals(2, i.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, i).toString());

            i = design.getNet("i2_n");
            // PAD to DIFFINBUF
            Assertions.assertEquals(2, i.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, i).toString());

            Assertions.assertNull(design.getNet("o2_p"));
            Assertions.assertNull(design.getNet("o2_n"));

            Net o = design.getNet("ob/O");
            // Fully intra-site (OBUF to PAD)
            Assertions.assertEquals(0, o.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, o).toString());

            o = design.getNet("ob/OB");

            // Fully intra-site (OBUF to PAD)
            Assertions.assertEquals(0, o.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, o).toString());

            o = design.getNet("ob/I_B");
            // OUTINV to OBUF
            Assertions.assertEquals(2, o.getPins().size());
            Assertions.assertEquals("[]", DesignTools.createMissingSitePinInsts(design, o).toString());
        }
    }

    @Test
    public void testBlackBoxCreation() {
        Design design = RapidWrightDCP.loadDCP("bnn.dcp");
        String hierCellName = "bd_0_i/hls_inst/inst/dmem_V_U";
        List<EDIFHierCellInst> leafCells = design.getNetlist().getAllLeafDescendants(hierCellName);
        Set<String> placedCellsInBlackBox = new HashSet<>();
        for (EDIFHierCellInst inst : leafCells) {
            String name = inst.getFullHierarchicalInstName();
            Cell cell = design.getCell(name);
            if (cell != null && cell.isPlaced()) {
                placedCellsInBlackBox.add(name);
            }
        }
        Set<String> allOtherPlacedCells = new HashSet<>();
        for (Cell cell : design.getCells()) {
            if (placedCellsInBlackBox.contains(cell.getName())) continue;
            allOtherPlacedCells.add(cell.getName());
        }

        DesignTools.makeBlackBox(design, hierCellName);
        Assertions.assertTrue(design.getNetlist().getCellInstFromHierName(hierCellName).isBlackBox());
        for (String cellName : placedCellsInBlackBox) {
            Assertions.assertNull(design.getCell(cellName));
        }
        for (String cellName : allOtherPlacedCells) {
            Assertions.assertNotNull(design.getCell(cellName));
        }
    }

    @Test
    public void testBlackBoxCreationUnplaced() {
        Design design = RapidWrightDCP.loadDCP("bnn.dcp");
        String hierCellName = "bd_0_i/hls_inst/inst/dmem_V_U";

        design.unplaceDesign();

        List<EDIFHierCellInst> leafCells = design.getNetlist().getAllLeafDescendants(hierCellName);
        Set<String> cellsInBlackBox = new HashSet<>();
        for (EDIFHierCellInst inst : leafCells) {
            String name = inst.getFullHierarchicalInstName();
            Cell cell = design.getCell(name);
            if (cell != null) {
                cellsInBlackBox.add(name);
            }
        }
        Set<String> allOtherCells = new HashSet<>();
        for (Cell cell : design.getCells()) {
            if (cellsInBlackBox.contains(cell.getName()))
                continue;
            allOtherCells.add(cell.getName());
        }

        DesignTools.makeBlackBox(design, hierCellName);
        Assertions.assertTrue(design.getNetlist().getCellInstFromHierName(hierCellName).isBlackBox());
        for (String cellName : cellsInBlackBox) {
            Assertions.assertNull(design.getCell(cellName));
        }
        for (String cellName : allOtherCells) {
            Assertions.assertNotNull(design.getCell(cellName));
        }
    }

    @Test
    public void testPopulateBlackBox() {
        Design design = RapidWrightDCP.loadDCP("hwct.dcp");
        Design circuit = RapidWrightDCP.loadDCP("hwct_pr1.dcp");
        String hierCellName = "hw_contract_pr1";
        EDIFCellInst inst = design.getNetlist().getCellInstFromHierName(hierCellName);
        Assertions.assertTrue(inst.isBlackBox());
        Assertions.assertTrue(inst.getCellType().getCellInsts().isEmpty());

        // The name each of the circuit's nets is expected to arrive under, before any merging
        Set<String> circuitNets = new HashSet<>();
        for (Net net : circuit.getNets()) {
            if (net.isStaticNet() || net.isUsedNet()) {
                continue;
            }
            circuitNets.add(hierCellName + EDIFTools.EDIF_HIER_SEP + net.getName());
        }

        // Each net's pin and PIP counts, so that what the call changed can be told apart afterwards
        Map<String, String> before = new HashMap<>();
        for (Net net : design.getNets()) {
            before.put(net.getName(), net.getPins().size() + "/" + net.getPIPs().size());
        }
        populateBlackBox(design, hierCellName, circuit, false);

        Assertions.assertFalse(inst.getCellType().getCellInsts().isEmpty());

        // The wrapper checks that every net reported is still in the design. The other half of the
        // contract is that nothing changed that went unreported
        for (Net net : design.getNets()) {
            if (design.getModifiedNets().contains(net)) {
                continue;
            }
            String was = before.get(net.getName());
            Assertions.assertNotNull(was, net.getName() + " appeared without being reported");
            Assertions.assertEquals(was, net.getPins().size() + "/" + net.getPIPs().size(),
                    net.getName() + " changed without being reported");
        }

        // A net the circuit brought in on one of its inputs is merged onto the shell's net there,
        // and so loses its prefixed name, while the others keep theirs -- both must happen, or the
        // two halves of the check above could be passing vacuously
        int merged = 0;
        for (String netName : circuitNets) {
            if (design.getNet(netName) == null) {
                merged++;
            }
        }
        Assertions.assertTrue(merged > 0, "no boundary crossing was merged");
        Assertions.assertTrue(merged < circuitNets.size(), "every net was merged away");
    }

    /**
     * The bookkeeping populateBlackBox() owes the design beyond the placement and routing itself:
     * the hierarchy each merged cell and net resolves to, and the record of what changed that an
     * incremental bitstream is written from. None of it is visible in the design's placement or
     * routing, and any of it being wrong shows up only at write_bitstream time.
     */
    @Test
    public void testPopulateBlackBoxBookkeeping() {
        Design design = RapidWrightDCP.loadDCP("hwct.dcp");
        Design circuit = RapidWrightDCP.loadDCP("hwct_pr1.dcp");
        String hierCellName = "hw_contract_pr1";
        String cellPrefix = hierCellName + EDIFTools.EDIF_HIER_SEP;

        // Only a design that is tracking its changes records them, and only one that is also
        // copying its original site instances snapshots those, so ask for both
        design.setTrackingChanges(true);
        design.setCopyingOriginalSiteInsts(true);

        // The site instances the circuit brings, captured before the call moves them across
        Set<SiteInst> incoming = new HashSet<>(circuit.getSiteInsts());
        Assertions.assertFalse(incoming.isEmpty());

        // Cell and Net both resolve their place in the hierarchy lazily and keep the answer. Ask
        // every one of them for it now, while they still belong to the circuit, so that they cross
        // over holding the circuit's hierarchy rather than nothing at all -- which is the state any
        // caller that has so much as inspected the circuit hands populateBlackBox, and the only
        // state in which a cache left behind by the merge can be told apart from an empty one
        for (SiteInst si : incoming) {
            for (Cell c : si.getCells()) {
                c.getEDIFHierCellInst();
            }
        }
        for (Net net : circuit.getNets()) {
            net.getLogicalHierNet();
        }

        populateBlackBox(design, hierCellName, circuit, false);

        EDIFNetlist netlist = design.getNetlist();

        // Every merged cell must resolve through the netlist it now lives in. Cell caches this
        // lazily, so a cell that arrived with the cache already populated would still be holding
        // the cell instances of the circuit's own netlist
        int cellsChecked = 0;
        for (Cell c : design.getCells()) {
            if (!c.getName().startsWith(cellPrefix)) {
                continue;
            }
            Assertions.assertEquals(netlist.getHierCellInstFromName(c.getName()),
                    c.getEDIFHierCellInst(), c.getName());
            cellsChecked++;
        }
        Assertions.assertTrue(cellsChecked > 0, "no cell was merged in");

        // ... and the same for every net that kept its prefixed name, which Net also caches lazily
        int netsChecked = 0;
        for (Net net : design.getNets()) {
            if (!net.getName().startsWith(cellPrefix)) {
                continue;
            }
            EDIFHierNet hierNet = net.getLogicalHierNet();
            Assertions.assertNotNull(hierNet, net.getName());
            Assertions.assertEquals(netlist.getHierNetFromName(net.getName()), hierNet,
                    net.getName());
            // A net the merge brought in is a change to the design, and an incremental write of it
            // has no other way to know that
            Assertions.assertTrue(design.getModifiedNets().contains(net), net.getName());
            netsChecked++;
        }
        Assertions.assertTrue(netsChecked > 0, "no net kept its prefixed name");

        // Likewise for the site instances: all of them are new to this design. Each also needs what
        // its site is changing from, so that everything it holds counts as a difference. The sites
        // were free -- this pair of checkpoints leaves no static source in the way -- so the
        // originals are empty
        Map<String, SiteInst> originals = design.getOriginalSiteInsts();
        for (SiteInst si : incoming) {
            Assertions.assertTrue(design.getModifiedSiteInsts().contains(si), si.getName());
            Assertions.assertSame(Design.EMPTY_ORIGINAL_SITE_INST, originals.get(si.getSiteName()),
                    si.getName());
        }
    }

    /**
     * A black box may evict a static source from a site it wants, and populateBlackBox() installs
     * the circuit's own site instance there in its place. The evicted one is then gone from the
     * design, and must not be left in getModifiedSiteInsts() alongside the live site instance that
     * replaced it -- including once its pins are taken, which used to mark it again on the way out.
     *
     * Two entries for one site mean two writers of that site's configuration bits, and which of
     * them lands last depends on the iteration order of the modified set. That order changes as the
     * set grows and rehashes, so the bitstream a design produces can turn on how many unrelated
     * sites happen to be marked -- which is how this was found: one bit in one slice flipped when
     * the modified set crossed 6144 entries.
     */
    @Test
    public void testPopulateBlackBoxUntracksEvictedSiteInsts() {
        Design design = RapidWrightDCP.loadDCP("hwct.dcp");
        Design circuit = RapidWrightDCP.loadDCP("hwct_pr1.dcp");
        String hierCellName = "hw_contract_pr1";

        // Stand a static source on a site the circuit is about to take, as a static router leaves
        // one on a site it found free. This pair of checkpoints does not collide on its own, so
        // the one case populateBlackBox() is allowed to evict has to be set up here
        Site contested = null;
        for (SiteInst incoming : circuit.getSiteInsts()) {
            if (design.getSiteInstFromSite(incoming.getSite()) == null) {
                contested = incoming.getSite();
                break;
            }
        }
        Assertions.assertNotNull(contested);

        design.setTrackingChanges(true);
        design.setCopyingOriginalSiteInsts(true);

        SiteInst evicted = design.createSiteInst(
                SiteInst.STATIC_SOURCE + "_" + contested.getName(),
                contested.getSiteTypeEnum(), contested);
        Assertions.assertSame(evicted, design.getSiteInstFromSite(contested));

        // A static source drives GND out of the site, and taking that pin away is what marks it in
        // the change tracking again, as it goes
        String outPin = null;
        for (int i = 0; i < contested.getSitePinCount() && outPin == null; i++) {
            if (contested.isOutputPin(i)) {
                outPin = contested.getPinName(i);
            }
        }
        Assertions.assertNotNull(outPin);
        design.getGndNet().createPin(outPin, evicted);

        // Creating it under tracking is what puts it in the modified set in the first place
        Assertions.assertTrue(design.getModifiedSiteInsts().contains(evicted));

        populateBlackBox(design, hierCellName, circuit, false);

        // It has left the design, and nothing the design has stopped holding may still be tracked
        // as modified
        SiteInst arriving = design.getSiteInstFromSite(contested);
        Assertions.assertNotSame(evicted, arriving);
        Assertions.assertNull(evicted.getDesign());
        Assertions.assertFalse(design.getSiteInsts().contains(evicted));
        Assertions.assertFalse(design.getModifiedSiteInsts().contains(evicted));

        // The site instance that took the site changes from what the site held before tracking
        // began, which was nothing, the static source having been stood there since
        Assertions.assertTrue(design.getModifiedSiteInsts().contains(arriving));
        Assertions.assertSame(Design.EMPTY_ORIGINAL_SITE_INST,
                design.getOriginalSiteInsts().get(contested.getName()));

        // The invariant that actually matters to whoever walks the modified set: one entry per site,
        // and that being the site instance the design holds there
        ChangeTrackingAssertions.assertModifiedAreInDesign(design);
    }

    /**
     * A net that a circuit's pins are merged onto, while it keeps its own routing, gains pins and
     * not one PIP. Only a change to a net's routing marks it, so nothing records that the net
     * changed -- yet an incremental bitstream has to route those new pins, and has no other way to
     * learn of them. The design clock is the extreme case: it gains hundreds of pins, and its
     * thousands of PIPs are untouched.
     */
    @Test
    public void testPopulateBlackBoxMarksNetsThatOnlyGainPins() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();

        EDIFCellInst bb = createBlackBox(top, "bb", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", bb);
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        PIP inPIP = addTestRouting(inNet, 1);

        // The net on the box's output carries a sink and no routing of its own, so merging it onto
        // the input's net moves a pin across and not one PIP
        EDIFNet out = top.createNet("out");
        out.createPortInst("O", bb);
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);
        Assertions.assertTrue(outNet.getPIPs().isEmpty());

        design.setTrackingChanges(true);
        design.setCopyingOriginalNetsRouting(true);

        int pinsBefore = inNet.getPins().size();

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet wire = circuitTop.createNet("wire");
        wire.createPortInst(circuitTop.getPort("I"));
        wire.createPortInst(circuitTop.getPort("O"));
        circuit.createNet("wire");

        populateBlackBox(design, "bb", circuit, true);

        // The sink moved across, and the input's own routing is all the routing there is
        Assertions.assertSame(inNet, sinkPin.getNet());
        Assertions.assertTrue(inNet.getPins().size() > pinsBefore);
        Assertions.assertEquals(Arrays.asList(inPIP), inNet.getPIPs());

        Assertions.assertTrue(design.getModifiedNets().contains(inNet),
                "the net gained a pin and no PIP, and is not recorded as modified");
    }

    /**
     * A routethru cell carries the name of the cell it serves, and so may an alternate pin mapping.
     * Both are given the black box's prefix once, whichever order the site's cells come in, and
     * whether or not renaming the cell they serve already renamed them.
     */
    @Test
    public void testPopulateBlackBoxRoutethruNames() {
        Design design = new Design("shell", "xcvu3p");
        createBlackBox(design.getTopEDIFCell(), "bb", EDIFDirection.INPUT);

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        Cell lut = circuit.createAndPlaceCell(circuit.getTopEDIFCell(), "lut", Unisim.LUT1,
                "SLICE_X5Y0/A6LUT");
        SiteInst si = lut.getSiteInst();
        // Placed as the checkpoint reader places them, on either side of the LUT in the site
        List<Cell> routethrus = new ArrayList<>();
        for (String belName : new String[] {"A5LUT", "B6LUT"}) {
            BEL bel = si.getBEL(belName);
            Cell rt = new Cell("lut", bel);
            rt.setRoutethru(true);
            rt.setSiteInst(si);
            rt.addAltPinMapping("A1", new AltPinMapping("I0", "lut", "LUT1"));
            si.getCellMap().put(bel.getName(), rt);
            routethrus.add(rt);
        }

        populateBlackBox(design, "bb", circuit, false);

        Assertions.assertSame(lut, design.getCell("bb/lut"));
        for (Cell rt : routethrus) {
            Assertions.assertEquals("bb/lut", rt.getName());
            Assertions.assertEquals("bb/lut", rt.getAltPinMappings().get("A1").getAltCellName());
        }
    }

    /**
     * A circuit may hold a cell whose original name is another cell's new name: "lut" and "bb/lut",
     * filling the black box "bb". A routethru carrying "bb/lut" serves the cell renamed to
     * "bb/bb/lut", even though "bb/lut" is by then the other cell's new name. (Renaming "lut" first
     * collides with "bb/lut", so the cells are placed for "bb/lut" to be renamed first.)
     */
    @Test
    public void testPopulateBlackBoxRoutethruNamedAfterNewName() {
        for (String[] bels : new String[][] {{"A6LUT", "B6LUT"}, {"B6LUT", "A6LUT"}}) {
            Design design = new Design("shell", "xcvu3p");
            createBlackBox(design.getTopEDIFCell(), "bb", EDIFDirection.INPUT);

            Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
            EDIFCell circuitTop = circuit.getTopEDIFCell();
            EDIFCell innerType = new EDIFCell(circuitTop.getLibrary(), "innerType");
            innerType.createCellInst("bb", circuitTop);
            Cell lut = circuit.createAndPlaceCell(circuitTop, "lut", Unisim.LUT1, "SLICE_X5Y0/" + bels[0]);
            Cell inner = circuit.createAndPlaceCell(innerType, "bb/lut", Unisim.LUT1, "SLICE_X5Y0/" + bels[1]);
            SiteInst si = lut.getSiteInst();
            Cell firstCell = null;
            for (Cell c : si.getCells()) {
                firstCell = c;
                break;
            }
            if (firstCell != inner) {
                continue;
            }
            BEL bel = si.getBEL(bels[1].replace('6', '5'));
            Cell rt = new Cell("bb/lut", bel);
            rt.setRoutethru(true);
            rt.setSiteInst(si);
            rt.addAltPinMapping("A1", new AltPinMapping("I0", "bb/lut", "LUT1"));
            si.getCellMap().put(bel.getName(), rt);

            populateBlackBox(design, "bb", circuit, false);

            Assertions.assertSame(lut, design.getCell("bb/lut"));
            Assertions.assertSame(inner, design.getCell("bb/bb/lut"));
            Assertions.assertEquals("bb/bb/lut", rt.getName());
            Assertions.assertEquals("bb/bb/lut", rt.getAltPinMappings().get("A1").getAltCellName());
            return;
        }
        Assertions.fail("No placement has \"bb/lut\" renamed first");
    }

    /**
     * A net merged onto another is deleted from the design, but the change tracking keeps it, so
     * getModifiedNets() ends up holding nets getNets() does not. Whoever walks the modified set --
     * an incremental bitstream writer, for one -- then reads a net that no longer exists. What it
     * was routed with belongs in the original state, so that those PIPs are still turned off.
     */
    @Test
    public void testPopulateBlackBoxUntracksMergedAwayNets() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();

        EDIFCellInst bb = createBlackBox(top, "bb", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", bb);
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        addTestRouting(inNet, 1);

        // Routed, so that what it was routed with has somewhere to go once it is deleted
        EDIFNet out = top.createNet("out");
        out.createPortInst("O", bb);
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);
        PIP outPIP = addTestRouting(outNet, 0, sinkPin);

        design.setTrackingChanges(true);
        design.setCopyingOriginalNetsRouting(true);

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet wire = circuitTop.createNet("wire");
        wire.createPortInst(circuitTop.getPort("I"));
        wire.createPortInst(circuitTop.getPort("O"));
        circuit.createNet("wire");

        populateBlackBox(design, "bb", circuit, true);

        // 'out' was merged onto 'in', so the design has stopped holding it
        Assertions.assertNull(design.getNet("out"));

        Assertions.assertFalse(design.getModifiedNets().contains(outNet),
                "a net the design no longer holds is still recorded as modified");

        for (Net net : design.getModifiedNets()) {
            Assertions.assertSame(net, design.getNet(net.getName()),
                    "modified net is no longer the one the design holds: " + net.getName());
        }

        // What it was routed with has to be in the original state, or an incremental bitstream
        // leaves those PIPs turned on with nothing owning them
        List<PIP> original = design.getOriginalNetRouting().get("out");
        Assertions.assertNotNull(original, "the deleted net's routing is not in the original state");
        Assertions.assertTrue(original.contains(outPIP), original.toString());
    }

    /**
     * Creates a black box instance in the given cell, with a single-bit port for each direction
     * given, named 'I' for an input and 'O' for an output.
     */
    private static EDIFCellInst createBlackBox(EDIFCell parent, String name,
            EDIFDirection... directions) {
        EDIFCell type = new EDIFCell(parent.getLibrary(), name + "Type");
        for (EDIFDirection direction : directions) {
            type.createPort(direction == EDIFDirection.INPUT ? "I" : "O", direction, 1);
        }
        EDIFCellInst inst = type.createCellInst(name, parent);
        inst.addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        return inst;
    }

    /**
     * Creates a circuit to fill a black box with: an empty design whose top cell has its ports
     * named as {@link #createBlackBox} names them.
     */
    private static Design createCircuit(String name, EDIFDirection... directions) {
        Design circuit = new Design(name, "xcvu3p");
        EDIFCell top = circuit.getTopEDIFCell();
        for (EDIFDirection direction : directions) {
            top.createPort(direction == EDIFDirection.INPUT ? "I" : "O", direction, 1);
        }
        return circuit;
    }

    /**
     * Places a LUT in the given cell that drives a net, logically and, if a physical net is given,
     * physically.
     */
    private static void addSourceLUT(Design design, EDIFCell parent, String name, String site,
            EDIFNet logical, Net physical) {
        Cell lut = design.createAndPlaceCell(parent, name, Unisim.LUT1, site + "/A6LUT");
        logical.createPortInst("O", lut.getEDIFCellInst());
        if (physical != null) {
            physical.createPin("A_O", lut.getSiteInst());
        }
    }

    /**
     * Places a LUT in the given cell that reads a net, logically and physically.
     *
     * @return The LUT's input pin on the physical net.
     */
    private static SitePinInst addSinkLUT(Design design, EDIFCell parent, String name, String site,
            EDIFNet logical, Net physical) {
        Cell lut = design.createAndPlaceCell(parent, name, Unisim.LUT1, site + "/A6LUT");
        logical.createPortInst("I0", lut.getEDIFCellInst());
        return physical.createPin("A1", lut.getSiteInst());
    }

    /**
     * Routes a net as far as a test needs: gives it a PIP -- any will do, so long as different
     * indices give different ones -- and marks the given sink pins routed.
     *
     * @return The PIP.
     */
    private static PIP addTestRouting(Net net, int index, SitePinInst... sinks) {
        PIP pip = net.getDesign().getDevice().getTile("INT_X0Y0").getPIPs().get(index);
        net.addPIP(pip);
        for (SitePinInst sink : sinks) {
            sink.setRouted(true);
        }
        return pip;
    }

    /**
     * Calls populateBlackBox() with the design tracking its changes, so that what it changed is in
     * Design#getModifiedNets() for the caller to read. Then asserts what holds for every call: that
     * it left the design's parent net map unbuilt, since it drops the map once it has changed the
     * netlist and must not build it again; that every net and site instance recorded is one the
     * design still holds, since a merge deletes the net it merges away and an eviction removes the
     * site instance it evicts, and neither may be left in the record; and that every net recorded
     * is named after its source, so is its own parent net, but for one on a signal that nothing
     * drives, which has none.
     */
    private static void populateBlackBox(Design design, Map<String, Design> blackBoxes,
            boolean keepBoundaryRouting) {
        design.setTrackingChanges(true);
        DesignTools.populateBlackBox(design, blackBoxes, keepBoundaryRouting);
        EDIFNetlist netlist = design.getNetlist();
        Assertions.assertFalse(netlist.isParentNetMapBuilt());
        ChangeTrackingAssertions.assertModifiedAreInDesign(design);
        // Checked only now, since asking for a parent builds the map
        for (Net net : design.getModifiedNets()) {
            if (net.isStaticNet()) continue;
            EDIFHierNet hierNet = netlist.getHierNetFromName(net.getName());
            Assertions.assertNotNull(hierNet, net.getName());
            EDIFHierNet parent = netlist.getParentNet(hierNet);
            Assertions.assertTrue(parent == null || parent.equals(hierNet),
                    net.getName() + " is an alias of " + parent);
        }
    }

    private static void populateBlackBox(Design design, String hierarchicalCellName,
            Design cell, boolean keepBoundaryRouting) {
        populateBlackBox(design, Collections.singletonMap(hierarchicalCellName, cell),
                keepBoundaryRouting);
    }

    /**
     * Asserts the name of the net that owns a logical net.
     */
    private static void assertParentNet(EDIFNetlist netlist, String net, String parent) {
        Assertions.assertEquals(parent,
                netlist.getParentNet(netlist.getHierNetFromName(net)).getHierarchicalNetName());
    }

    /**
     * Asserts that a net's routing was kept -- it holds exactly the given PIPs, in the order a
     * merge leaves them, and any sink pins given are still marked routed -- or else discarded,
     * leaving neither.
     */
    private static void assertRouting(boolean kept, Net net, List<PIP> pips,
            SitePinInst... sinks) {
        Assertions.assertEquals(kept ? pips : Collections.emptyList(), net.getPIPs());
        for (SitePinInst sink : sinks) {
            Assertions.assertEquals(kept, sink.isRouted());
        }
    }

    private static void assertRouting(boolean kept, Net net, PIP pip, SitePinInst... sinks) {
        assertRouting(kept, net, Collections.singletonList(pip), sinks);
    }

    /**
     * A black box inout can be filled by a circuit port that has been resolved to an input or
     * output, which Vivado accepts. The instance takes on the circuit's directions, and each signal
     * must end up on the net of its source. Here a LUT inside the circuit drives the output, so
     * guessing from the circuit's contents would give the same answer as reading its directions;
     * the pass-through test below is one where only the directions give the right answer.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxResolvedInouts(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCell bbType = new EDIFCell(top.getLibrary(), "bbType");
        bbType.createPort("I", EDIFDirection.INOUT, 1);
        bbType.createPort("O", EDIFDirection.INOUT, 1);
        EDIFCellInst bb = bbType.createCellInst("bb", top);
        bb.addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", bb);
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        EDIFNet out = top.createNet("out");
        out.createPortInst("O", bb);
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);

        // The circuit: a LUT from I to O
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        Net circuitInNet = circuit.createNet("I");
        SitePinInst lutIn = addSinkLUT(circuit, circuitTop, "lut", "SLICE_X1Y0", circuitIn, circuitInNet);
        EDIFNet circuitOut = circuitTop.createNet("lut_O");
        circuitOut.createPortInst(circuitTop.getPort("O"));
        circuitOut.createPortInst("O", circuitTop.getCellInst("lut"));
        Net circuitOutNet = circuit.createNet("lut_O");
        SitePinInst lutOut = circuitOutNet.createPin("A_O", lutIn.getSiteInst());

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        Assertions.assertEquals(EDIFDirection.INPUT, bb.getPortInst("I").getDirection());
        Assertions.assertEquals(EDIFDirection.OUTPUT, bb.getPortInst("O").getDirection());
        // The shell drives the input and the circuit the output
        Assertions.assertSame(inNet, lutIn.getNet());
        Assertions.assertSame(design.getNet("bb/lut_O"), lutOut.getNet());
        Assertions.assertSame(lutOut.getNet(), sinkPin.getNet());
        Assertions.assertNull(design.getNet("out"));
        assertParentNet(netlist, "out", "bb/lut_O");
    }

    /**
     * A signal straight through a circuit is driven by another of the circuit's inputs rather than
     * by anything inside it, so only the circuit's resolved directions can tell which of the black
     * box's inouts is the input.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxResolvedInoutPassThrough(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCell bbType = new EDIFCell(top.getLibrary(), "bbType");
        bbType.createPort("I", EDIFDirection.INOUT, 1);
        bbType.createPort("O", EDIFDirection.INOUT, 1);
        EDIFCellInst bb = bbType.createCellInst("bb", top);
        bb.addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", bb);
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        PIP inPIP = addTestRouting(inNet, 1);
        EDIFNet out = top.createNet("out");
        out.createPortInst("O", bb);
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);
        PIP outPIP = addTestRouting(outNet, 0, sinkPin);

        // The circuit: nothing but a wire from I to O
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet wire = circuitTop.createNet("wire");
        wire.createPortInst(circuitTop.getPort("I"));
        wire.createPortInst(circuitTop.getPort("O"));
        circuit.createNet("wire");

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        Assertions.assertEquals(EDIFDirection.INPUT, bb.getPortInst("I").getDirection());
        Assertions.assertEquals(EDIFDirection.OUTPUT, bb.getPortInst("O").getDirection());
        // The output's sinks move onto the input's net, just as for a black box with an input and
        // an output
        assertParentNet(netlist, "out", "in");
        Assertions.assertSame(inNet, sinkPin.getNet());
        Assertions.assertNull(design.getNet("out"));
        Assertions.assertNull(design.getNet("bb/wire"));
        assertRouting(keepBoundaryRouting, inNet, Arrays.asList(inPIP, outPIP), sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(inNet));
    }

    /**
     * The usual case: a black box inout wired to a device pin, a top-level inout port of the shell,
     * which is the signal's source in the shell unless something else drives it. The circuit may
     * resolve the port to an input, which reads the pin, or to an output, which drives it -- or
     * leave that output unconnected inside, so nothing is merged.
     */
    @ParameterizedTest
    @CsvSource({
        "false, INPUT",
        "true, INPUT",
        "false, OUTPUT",
        "true, OUTPUT",
        "false, UNCONNECTED",
        "true, UNCONNECTED"
    })
    public void testPopulateBlackBoxResolvedInoutPad(boolean keepBoundaryRouting, String resolved) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCell bbType = new EDIFCell(top.getLibrary(), "bbType");
        bbType.createPort("IO", EDIFDirection.INOUT, 1);
        EDIFCellInst bb = bbType.createCellInst("bb", top);
        bb.addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        EDIFNet pad = top.createNet("pad");
        pad.createPortInst(top.createPort("PAD", EDIFDirection.INOUT, 1));
        pad.createPortInst("IO", bb);
        Net padNet = design.createNet("pad");
        PIP padPIP = addTestRouting(padNet, 0);
        assertParentNet(netlist, "pad", "pad");

        boolean output = !resolved.equals("INPUT");
        Design circuit = new Design("circuit", "xcvu3p");
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        circuitTop.createPort("IO", output ? EDIFDirection.OUTPUT : EDIFDirection.INPUT, 1);
        Net circuitNet = null;
        SitePinInst lutPin = null;
        if (resolved.equals("INPUT")) {
            EDIFNet io = circuitTop.createNet("IO");
            io.createPortInst(circuitTop.getPort("IO"));
            circuitNet = circuit.createNet("IO");
            lutPin = addSinkLUT(circuit, circuitTop, "lut", "SLICE_X1Y0", io, circuitNet);
        } else if (resolved.equals("OUTPUT")) {
            EDIFNet o = circuitTop.createNet("lut_O");
            o.createPortInst(circuitTop.getPort("IO"));
            circuitNet = circuit.createNet("lut_O");
            addSourceLUT(circuit, circuitTop, "lut", "SLICE_X1Y0", o, circuitNet);
            lutPin = circuitNet.getPins().get(0);
        }

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        Assertions.assertEquals(output ? EDIFDirection.OUTPUT : EDIFDirection.INPUT,
                bb.getPortInst("IO").getDirection());
        switch (resolved) {
            case "INPUT":
                // The pin drives the circuit's net, which is merged onto the shell's
                assertParentNet(netlist, "bb/IO", "pad");
                Assertions.assertSame(padNet, lutPin.getNet());
                Assertions.assertNull(design.getNet("bb/IO"));
                assertRouting(keepBoundaryRouting, padNet, padPIP);
                break;
            case "OUTPUT":
                // The circuit drives the pin, so the shell's net is merged onto the circuit's
                assertParentNet(netlist, "pad", "bb/lut_O");
                Assertions.assertSame(circuitNet, design.getNet("bb/lut_O"));
                Assertions.assertSame(circuitNet, lutPin.getNet());
                Assertions.assertNull(design.getNet("pad"));
                assertRouting(keepBoundaryRouting, circuitNet, padPIP);
                break;
            default:
                // An output the circuit leaves unconnected, as for a black box output
                Assertions.assertSame(padNet, design.getNet("pad"));
                assertRouting(keepBoundaryRouting, padNet, padPIP);
                break;
        }
    }

    /**
     * A black box inout that nothing else in the shell drives -- here inside cell 'sub', on a
     * signal leading up to the top-level net 'y' -- has no source in the shell to name the shell's
     * physical net after, so the net may be held under any of the signal's names. Once the circuit
     * resolves the port to an output, that net must still be merged onto the circuit's, whichever
     * name it is held under, rather than left split from it.
     */
    @ParameterizedTest
    @CsvSource({
        "false, y",
        "true, y",
        "false, sub/x",
        "true, sub/x"
    })
    public void testPopulateBlackBoxResolvedInoutNoShellSource(boolean keepBoundaryRouting,
            String heldAs) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCell subType = new EDIFCell(top.getLibrary(), "subType");
        subType.createPort("P", EDIFDirection.INOUT, 1);
        EDIFCellInst sub = subType.createCellInst("sub", top);
        EDIFCell bbType = new EDIFCell(top.getLibrary(), "bbType");
        bbType.createPort("IO", EDIFDirection.INOUT, 1);
        EDIFCellInst bb = bbType.createCellInst("bb", subType);
        bb.addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        EDIFNet x = subType.createNet("x");
        x.createPortInst(subType.getPort("P"));
        x.createPortInst("IO", bb);
        EDIFNet y = top.createNet("y");
        y.createPortInst("P", sub);
        Net shellNet = design.createNet(heldAs);
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", y, shellNet);
        PIP shellPIP = addTestRouting(shellNet, 0, sinkPin);
        Assertions.assertNull(netlist.getParentNet(netlist.getHierNetFromName("y")));

        // The circuit: a LUT driving IO, resolved to an output
        Design circuit = new Design("circuit", "xcvu3p");
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        circuitTop.createPort("IO", EDIFDirection.OUTPUT, 1);
        EDIFNet o = circuitTop.createNet("lut_O");
        o.createPortInst(circuitTop.getPort("IO"));
        Net circuitNet = circuit.createNet("lut_O");
        addSourceLUT(circuit, circuitTop, "lut", "SLICE_X1Y0", o, circuitNet);

        populateBlackBox(design, "sub/bb", circuit, keepBoundaryRouting);

        assertParentNet(netlist, "y", "sub/bb/lut_O");
        Assertions.assertSame(circuitNet, design.getNet("sub/bb/lut_O"));
        Assertions.assertSame(circuitNet, sinkPin.getNet());
        Assertions.assertNull(design.getNet(heldAs));
        assertRouting(keepBoundaryRouting, circuitNet, shellPIP, sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(circuitNet));
    }

    @Test
    public void testPopulateBlackBoxInterfaceMismatch() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        createBlackBox(top, "bb", EDIFDirection.INPUT, EDIFDirection.OUTPUT);

        // A circuit's output cannot fill a black box's input, while an inout is only accepted on
        // the black box's side
        Design circuit = createCircuit("circuit", EDIFDirection.OUTPUT);
        circuit.getTopEDIFCell().createPort("I", EDIFDirection.INOUT, 1);
        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(design, "bb", circuit));
        Assertions.assertTrue(e.getMessage().contains("different port signature"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("port I mismatch"), e.getMessage());
        Assertions.assertFalse(e.getMessage().contains("port O mismatch"), e.getMessage());

        // Ports that are missing on either side are each listed
        Design other = createCircuit("other", EDIFDirection.INPUT);
        other.getTopEDIFCell().createPort("X", EDIFDirection.OUTPUT, 1);
        e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(design, "bb", other));
        Assertions.assertTrue(e.getMessage().contains("port X doesn't exist on bbType"), e.getMessage());
        Assertions.assertTrue(e.getMessage().contains("port O is missing on other"), e.getMessage());
        Assertions.assertFalse(e.getMessage().contains("port I "), e.getMessage());

        // A black box inout is only resolved by an input or output
        Design inouts = new Design("inouts", "xcvu3p");
        EDIFCell inoutsTop = inouts.getTopEDIFCell();
        EDIFCell inoutType = new EDIFCell(inoutsTop.getLibrary(), "inoutType");
        inoutType.createPort("IO", EDIFDirection.INOUT, 1);
        inoutType.createCellInst("bb", inoutsTop).addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        Design internal = new Design("internal", "xcvu3p");
        internal.getTopEDIFCell().createPort("IO", EDIFDirection.INTERNAL, 1);
        e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(inouts, "bb", internal));
        Assertions.assertTrue(e.getMessage().contains("port IO mismatch"), e.getMessage());

        // A width mismatch on a bus whose name doesn't give its width away is shown
        Design buses = new Design("buses", "xcvu3p");
        EDIFCell busesTop = buses.getTopEDIFCell();
        EDIFCell busType = new EDIFCell(busesTop.getLibrary(), "busType");
        busType.createPort("D[7:0]", EDIFDirection.INPUT, 8);
        busType.createCellInst("bb", busesTop).addProperty(EDIFCellInst.BLACK_BOX_PROP, true);
        Design narrow = new Design("narrow", "xcvu3p");
        narrow.getTopEDIFCell().createPort("D[7:0]", EDIFDirection.INPUT, 4);
        e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(buses, "bb", narrow));
        Assertions.assertTrue(e.getMessage().contains("D[7:0] INPUT width 8 on busType, "
                + "D[7:0] INPUT width 4 on narrow"), e.getMessage());
    }

    /**
     * A circuit that connects an input straight through to an output makes the shell's net on
     * that output an alias of the one on that input. Both sit outside the black box, so they are
     * not told apart by which side of the boundary they are on, but they must still be merged:
     * otherwise the output's sinks are left on a net with no source.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxPassThrough(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCellInst bb = createBlackBox(top, "bb", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", bb);
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        PIP inPIP = addTestRouting(inNet, 1);
        EDIFNet out = top.createNet("out");
        out.createPortInst("O", bb);
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);
        PIP outPIP = addTestRouting(outNet, 0, sinkPin);

        // Each net is already named after its source -- the black box output, in the case of 'out'
        assertParentNet(netlist, "in", "in");
        assertParentNet(netlist, "out", "out");

        // The circuit: nothing but a wire from I to O
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet wire = circuitTop.createNet("wire");
        wire.createPortInst(circuitTop.getPort("I"));
        wire.createPortInst(circuitTop.getPort("O"));
        // ... held as a physical net with nothing on it
        circuit.createNet("wire");

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        // That empty net, with nothing to move, is not left behind as an alias of 'in'
        Assertions.assertNull(design.getNet("bb/wire"));

        // The output's sinks move onto the input's net. If the routing is kept, the output's goes
        // with them, joining the input's own; if not, neither is left
        assertParentNet(netlist, "out", "in");
        Assertions.assertSame(inNet, sinkPin.getNet());
        Assertions.assertNull(design.getNet("out"));
        assertRouting(keepBoundaryRouting, inNet, Arrays.asList(inPIP, outPIP), sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(inNet));
    }

    /**
     * The shell and the circuit can each hold the routing of a signal up to the black box port, so
     * that the same PIPs are on both nets. Merged, with the routing kept, the net must hold each
     * PIP once.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxSharedBoundaryPIPs(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);
        PIP shared = addTestRouting(inNet, 0);

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        Net circuitInNet = circuit.createNet("I");
        SitePinInst sinkPin = addSinkLUT(circuit, circuitTop, "lut", "SLICE_X1Y0", circuitIn,
                circuitInNet);
        // The circuit's checkpoint has the shell's routing up to the port as well as its own
        circuitInNet.addPIP(shared);
        PIP own = addTestRouting(circuitInNet, 1, sinkPin);

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        Assertions.assertSame(inNet, sinkPin.getNet());
        assertRouting(keepBoundaryRouting, inNet, Arrays.asList(shared, own), sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(inNet));
    }

    /**
     * An unused input has no physical net in the circuit, but its shell routing must still respect
     * keepBoundaryRouting. The physical owner can be above the box's enclosing cell. An input
     * merely tied to a constant, on the other hand, must leave the design's GND or VCC net alone,
     * whatever its logical name.
     */
    @ParameterizedTest
    @CsvSource({
        "false, false, WIRE",
        "true, false, WIRE",
        "false, true, WIRE",
        "true, true, WIRE",
        "false, false, GND",
        "true, false, GND",
        "false, true, GND",
        "true, true, GND",
        "false, false, VCC",
        "true, false, VCC",
        "false, true, VCC",
        "true, true, VCC"
    })
    public void testPopulateBlackBoxUnusedInput(boolean keepBoundaryRouting, boolean nested,
            NetType type) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet owner;
        Net physical;
        if (type == NetType.WIRE) {
            owner = top.createNet("inputOwner");
            physical = design.createNet("inputOwner");
            addSourceLUT(design, top, "src", "SLICE_X0Y0", owner, physical);
        } else {
            owner = EDIFTools.getStaticNet(type, top, netlist, "inputOwner");
            physical = design.getStaticNet(type);
        }
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", owner, physical);
        PIP pip = addTestRouting(physical, 0, sinkPin);
        Net unrelated = design.createNet("unrelated");
        PIP unrelatedPIP = addTestRouting(unrelated, 1);

        EDIFCell parent = top;
        EDIFNet connection = owner;
        String boxName = "bb";
        if (nested) {
            parent = new EDIFCell(netlist.getWorkLibrary(), "outerType");
            parent.createPort("I", EDIFDirection.INPUT, 1);
            EDIFCellInst outer = parent.createCellInst("outer", top);
            owner.createPortInst("I", outer);
            connection = parent.createNet("inputAlias");
            connection.createPortInst(parent.getPort("I"));
            boxName = "outer/bb";
        }
        EDIFCellInst box = createBlackBox(parent, "bb", EDIFDirection.INPUT);
        connection.createPortInst("I", box);

        if (nested) {
            // The box's input reaches its owner only through the enclosing cell's port
            EDIFHierCellInst parentInst = netlist.getHierCellInstFromName(boxName).getParent();
            Assertions.assertEquals(owner,
                    netlist.getParentNet(new EDIFHierNet(parentInst, connection)).getNet());
        }

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        populateBlackBox(design, boxName, circuit, keepBoundaryRouting);

        boolean discarded = !keepBoundaryRouting && type == NetType.WIRE;
        assertRouting(!discarded, physical, pip, sinkPin);
        // Only a signal net is checked for being reported, the design's static nets being liable to
        // be reported for other reasons
        if (type == NetType.WIRE) {
            Assertions.assertEquals(discarded, design.getModifiedNets().contains(physical));
        }
        assertRouting(true, unrelated, unrelatedPIP);
        Assertions.assertFalse(design.getModifiedNets().contains(unrelated));
    }

    /**
     * A circuit's BEL attributes are moved into the design, each onto the net it is on there: the
     * circuit's own nets as renamed, the design's static net for a static one, and for a net on a
     * port, the net it was merged onto.
     */
    @Test
    public void testPopulateBlackBoxBELAttrs() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);

        // The circuit: I into a LUT, which drives another
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        Net circuitInNet = circuit.createNet("I");
        SitePinInst lutIn = addSinkLUT(circuit, circuitTop, "lut0", "SLICE_X1Y0", circuitIn, circuitInNet);
        EDIFNet x = circuitTop.createNet("x");
        Net xNet = circuit.createNet("x");
        x.createPortInst("O", circuitTop.getCellInst("lut0"));
        xNet.createPin("A_O", lutIn.getSiteInst());
        addSinkLUT(circuit, circuitTop, "lut1", "SLICE_X2Y0", x, xNet);

        Site site = lutIn.getSiteInst().getSite();
        BEL bel = site.getBEL("A6LUT");
        circuit.addBELAttr(circuitInNet, site, site.getSiteTypeEnum(), bel, "ON_PORT", "1");
        circuit.addBELAttr(xNet, site, site.getSiteTypeEnum(), bel, "INTERNAL", "2");
        circuit.addBELAttr(circuit.getGndNet(), site, site.getSiteTypeEnum(), bel, "STATIC", "3");
        circuit.addBELAttr(null, site, site.getSiteTypeEnum(), site.getBEL("B6LUT"), "NO_NET", "4");

        populateBlackBox(design, "bb", circuit, false);

        SiteConfig siteConfig = design.getBELAttrs().get(site);
        Assertions.assertNotNull(siteConfig);
        Assertions.assertSame(inNet, siteConfig.getBELAttribute(bel, "ON_PORT").getNet());
        Assertions.assertSame(xNet, siteConfig.getBELAttribute(bel, "INTERNAL").getNet());
        Assertions.assertEquals("bb/x", xNet.getName());
        Assertions.assertSame(design.getGndNet(), siteConfig.getBELAttribute(bel, "STATIC").getNet());
        BELAttr noNet = siteConfig.getBELAttribute(site.getBEL("B6LUT"), "NO_NET");
        Assertions.assertNull(noNet.getNet());
        Assertions.assertEquals("4", noNet.getValue());
    }

    /**
     * A net on a port with nothing on it is removed, not merged, and its parent may have no
     * physical net to take a BEL attribute on it. The attribute is then left with no net rather
     * than the one removed -- unless another port's net has since become the parent's, in which
     * case it goes onto that one, whichever port was reached first. The ports are reached in the
     * same order each time, so it is the boxes the circuits fill that are swapped.
     */
    @ParameterizedTest
    @CsvSource({
        "bb0, ",
        "bb0, bb1",
        "bb1, bb0",
    })
    public void testPopulateBlackBoxBELAttrsOnRemovedNet(String emptyBox, String readerBox) {
        // The shell: 'in', held as no physical net, into two black boxes
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb0", EDIFDirection.INPUT));
        in.createPortInst("I", createBlackBox(top, "bb1", EDIFDirection.INPUT));
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, null);

        // The first circuit holds its input as a physical net with nothing on it, but for a BEL
        // attribute
        Design empty = createCircuit("empty", EDIFDirection.INPUT);
        EDIFCell emptyTop = empty.getTopEDIFCell();
        emptyTop.createNet("I").createPortInst(emptyTop.getPort("I"));
        Net emptyNet = empty.createNet("I");
        Site site = design.getDevice().getSite("SLICE_X1Y0");
        BEL bel = site.getBEL("A6LUT");
        empty.addBELAttr(emptyNet, site, site.getSiteTypeEnum(), bel, "ON_PORT", "1");

        // The second reads its input with a LUT
        Design reader = createCircuit("reader", EDIFDirection.INPUT);
        EDIFCell readerTop = reader.getTopEDIFCell();
        EDIFNet readerIn = readerTop.createNet("I");
        readerIn.createPortInst(readerTop.getPort("I"));
        addSinkLUT(reader, readerTop, "lut", "SLICE_X2Y0", readerIn, reader.createNet("I"));

        Map<String, Design> blackBoxes = new HashMap<>();
        blackBoxes.put(emptyBox, empty);
        if (readerBox != null) {
            blackBoxes.put(readerBox, reader);
        }
        populateBlackBox(design, blackBoxes, false);

        Assertions.assertNull(design.getNet(emptyBox + "/I"));
        Net inNet = design.getNet("in");
        Assertions.assertEquals(readerBox != null, inNet != null);
        BELAttr attr = design.getBELAttrs().get(site).getBELAttribute(bel, "ON_PORT");
        Assertions.assertSame(inNet, attr.getNet());
        Assertions.assertEquals("1", attr.getValue());
    }

    /**
     * A circuit written against an abstract shell can hold attributes on the boundary of another
     * black box being filled, naming a net under it, such as a clock delay on a flip-flop that
     * captures a signal crossing into that box. That box's own circuit decides there, as in
     * link_design, whichever order the black boxes are filled in.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxBELAttrsOnOtherBox(boolean otherFirst) {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb0", EDIFDirection.INPUT));
        in.createPortInst("I", createBlackBox(top, "bb1", EDIFDirection.INPUT));
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, null);

        Site site = design.getDevice().getSite("SLICE_X2Y0");
        BEL bel = site.getBEL("AFF");
        Map<String, Design> circuits = new HashMap<>();
        for (String box : new String[] {"bb0", "bb1"}) {
            Design circuit = createCircuit("c_" + box, EDIFDirection.INPUT);
            EDIFCell circuitTop = circuit.getTopEDIFCell();
            circuitTop.createNet("I").createPortInst(circuitTop.getPort("I"));
            circuits.put(box, circuit);
        }
        // The first circuit's view of a net under the second box, named as in the full design
        Net otherNet = new Net("bb1/clk");
        circuits.get("bb0").addNet(otherNet);
        circuits.get("bb0").addBELAttr(otherNet, site, site.getSiteTypeEnum(), bel, "CLK_DLY_VAL", "4'h0");

        Map<String, Design> blackBoxes = new LinkedHashMap<>();
        for (String box : otherFirst ? new String[] {"bb1", "bb0"} : new String[] {"bb0", "bb1"}) {
            blackBoxes.put(box, circuits.get(box));
        }
        populateBlackBox(design, blackBoxes, false);

        SiteConfig siteConfig = design.getBELAttrs() == null ? null : design.getBELAttrs().get(site);
        Assertions.assertTrue(siteConfig == null || siteConfig.getBELAttribute(bel, "CLK_DLY_VAL") == null);
    }

    /**
     * A circuit's own net on an input port can be renamed to its parent's name, which is under
     * another black box when that box drives the signal and has no physical net for it. A BEL
     * attribute on that net is still the circuit's own and is kept, whichever order the black
     * boxes are filled in: only a net the circuit names under another box itself is left to that
     * box's circuit.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxBELAttrsOnNetRenamedUnderOtherBox(boolean driverFirst) {
        // The shell: s, held as no physical net, from bb1's output into bb0's input
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet s = top.createNet("s");
        s.createPortInst("O", createBlackBox(top, "bb1", EDIFDirection.OUTPUT));
        s.createPortInst("I", createBlackBox(top, "bb0", EDIFDirection.INPUT));

        // bb1's circuit drives O from a LUT, with no physical net
        Design driver = createCircuit("driver", EDIFDirection.OUTPUT);
        EDIFCell driverTop = driver.getTopEDIFCell();
        EDIFNet o = driverTop.createNet("O");
        o.createPortInst(driverTop.getPort("O"));
        addSourceLUT(driver, driverTop, "lut", "SLICE_X0Y0", o, null);

        // bb0's circuit reads I with a LUT, with a BEL attribute on its physical net
        Design reader = createCircuit("reader", EDIFDirection.INPUT);
        EDIFCell readerTop = reader.getTopEDIFCell();
        EDIFNet in = readerTop.createNet("I");
        in.createPortInst(readerTop.getPort("I"));
        Net inNet = reader.createNet("I");
        SitePinInst pin = addSinkLUT(reader, readerTop, "lut", "SLICE_X1Y0", in, inNet);
        Site site = pin.getSiteInst().getSite();
        BEL bel = site.getBEL("A6LUT");
        reader.addBELAttr(inNet, site, site.getSiteTypeEnum(), bel, "ON_PORT", "1");

        Map<String, Design> blackBoxes = new LinkedHashMap<>();
        for (String box : driverFirst ? new String[] {"bb1", "bb0"} : new String[] {"bb0", "bb1"}) {
            blackBoxes.put(box, box.equals("bb1") ? driver : reader);
        }
        populateBlackBox(design, blackBoxes, false);

        Assertions.assertSame(inNet, design.getNet("bb1/O"));
        SiteConfig siteConfig = design.getBELAttrs() == null ? null : design.getBELAttrs().get(site);
        BELAttr attr = siteConfig == null ? null : siteConfig.getBELAttribute(bel, "ON_PORT");
        Assertions.assertNotNull(attr);
        Assertions.assertSame(inNet, attr.getNet());
    }

    /**
     * A BEL attribute can be on a context net, one of the empty nets named as in the full design
     * that are dropped rather than moved in, as the reader creates one for a net named so. The
     * attribute goes onto the design's net of that name instead: a copy of the circuit's own net
     * with the black box's prefix becomes that net, and a copy of a shell's net the shell's. A net
     * of a name the design does not have is left as it was, still written out under that name.
     */
    @Test
    public void testPopulateBlackBoxBELAttrsOnContextNets() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, design.createNet("in"));
        Net shellClock = design.createNet("shell_clk");

        Design circuit = createContextNetCircuit("bb", 1);
        Net xNet = circuit.getNet("x");
        Net unknown = new Net("unknown");
        circuit.addNet(unknown);
        Site site = circuit.getSiteInstFromSiteName("SLICE_X1Y0").getSite();
        BEL bel = site.getBEL("A6LUT");
        circuit.addBELAttr(circuit.getNet("bb/x"), site, site.getSiteTypeEnum(), bel, "COPY", "1");
        circuit.addBELAttr(circuit.getNet("shell_clk"), site, site.getSiteTypeEnum(), bel, "SHELL",
                "2");
        circuit.addBELAttr(unknown, site, site.getSiteTypeEnum(), bel, "UNKNOWN", "3");

        populateBlackBox(design, "bb", circuit, false);

        SiteConfig siteConfig = design.getBELAttrs().get(site);
        Assertions.assertSame(xNet, design.getNet("bb/x"));
        Assertions.assertSame(xNet, siteConfig.getBELAttribute(bel, "COPY").getNet());
        Assertions.assertSame(shellClock, siteConfig.getBELAttribute(bel, "SHELL").getNet());
        Assertions.assertNull(design.getNet("unknown"));
        Assertions.assertSame(unknown, siteConfig.getBELAttribute(bel, "UNKNOWN").getNet());
    }

    /**
     * Circuits written against an abstract shell hold the shell's BEL attributes as well, and on a
     * site shared with the shell -- a GCLK_DELAY on a clock spine, say -- each names the net it saw
     * there. As Vivado's link_design does, the attribute is taken from the circuit that names a net
     * of its own, whichever order the black boxes are filled in, and is otherwise left as the shell
     * has it. A net on a circuit's input port is not its own: it is merged onto the shell's.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxBELAttrsSharedWithShell(boolean ownerFirst) {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, design.createNet("in"));
        Net shellClock = design.createNet("shell_clk");
        Site site = design.getDevice().getSite("SLICE_X10Y0");
        BEL bel = site.getBEL("A6LUT");
        design.addBELAttr(shellClock, site, site.getSiteTypeEnum(), bel, "SHARED", "1");
        design.addBELAttr(shellClock, site, site.getSiteTypeEnum(), bel, "SHELL_ONLY", "2");
        design.addBELAttr(shellClock, site, site.getSiteTypeEnum(), bel, "VIA_PORT", "3");

        // For SHARED, bb0 names the shell's clock, through its copy of it; for VIA_PORT, its input
        // port's net. bb1 names the copy of its own net x for both
        Map<String, Design> circuits = new LinkedHashMap<>();
        for (String box : ownerFirst ? new String[] {"bb1", "bb0"} : new String[] {"bb0", "bb1"}) {
            in.createPortInst("I", createBlackBox(top, box, EDIFDirection.INPUT));
            Design circuit = createContextNetCircuit(box, box.equals("bb0") ? 1 : 3);
            Net named = circuit.getNet(box.equals("bb0") ? "shell_clk" : box + "/x");
            circuit.addBELAttr(named, site, site.getSiteTypeEnum(), bel, "SHARED", "1");
            circuit.addBELAttr(circuit.getNet("shell_clk"), site, site.getSiteTypeEnum(), bel,
                    "SHELL_ONLY", "2");
            Net viaPort = circuit.getNet(box.equals("bb0") ? "I" : box + "/x");
            circuit.addBELAttr(viaPort, site, site.getSiteTypeEnum(), bel, "VIA_PORT", "3");
            circuits.put(box, circuit);
        }
        Net ownNet = circuits.get("bb1").getNet("x");

        populateBlackBox(design, circuits, false);

        SiteConfig siteConfig = design.getBELAttrs().get(site);
        Assertions.assertSame(ownNet, design.getNet("bb1/x"));
        Assertions.assertSame(ownNet, siteConfig.getBELAttribute(bel, "SHARED").getNet());
        Assertions.assertSame(shellClock, siteConfig.getBELAttribute(bel, "SHELL_ONLY").getNet());
        Assertions.assertSame(ownNet, siteConfig.getBELAttribute(bel, "VIA_PORT").getNet());
    }

    /**
     * An output the circuit does not drive brings in no physical net to merge, but its shell
     * routing must still respect keepBoundaryRouting. A circuit that is nothing but ports is still
     * a leaf to the parent net map, so the net owns itself; one with contents leaves the net with
     * no owner at all. Both must be handled.
     */
    @ParameterizedTest
    @CsvSource({
        "false, false",
        "true, false",
        "false, true",
        "true, true"
    })
    public void testPopulateBlackBoxUndrivenOutput(boolean keepBoundaryRouting,
            boolean hasContents) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFNet out = top.createNet("out");
        out.createPortInst("O", createBlackBox(top, "bb", EDIFDirection.OUTPUT));
        Net outNet = design.createNet("out");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", out, outNet);
        PIP pip = addTestRouting(outNet, 0, sinkPin);

        Design circuit = createCircuit("circuit", EDIFDirection.OUTPUT);
        if (hasContents) {
            circuit.getTopEDIFCell().createNet("unconnected");
        }
        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        if (hasContents) {
            Assertions.assertNull(netlist.getParentNet(netlist.getHierNetFromName("out")));
        } else {
            assertParentNet(netlist, "out", "out");
        }
        Assertions.assertSame(outNet, design.getNet("out"));
        assertRouting(keepBoundaryRouting, outNet, pip, sinkPin);
        Assertions.assertEquals(!keepBoundaryRouting, design.getModifiedNets().contains(outNet));
    }

    /**
     * A black box input driven from another black box in the same batch has its owner inside that
     * other box, whose physical nets may not have been inserted yet when this box's ports are seen.
     * Whichever order the boxes are filled in, the shell's net between them must end up merged onto
     * that owner, and its routing kept or discarded as asked.
     */
    @ParameterizedTest
    @CsvSource({
        "false, false",
        "true, false",
        "false, true",
        "true, true"
    })
    public void testPopulateBlackBoxBatchOwnerInOtherBox(boolean keepBoundaryRouting,
            boolean drivenFirst) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        // Box 'a' drives box 'b', whose input is unused, and a sink outside both
        EDIFNet ab = top.createNet("ab");
        ab.createPortInst("O", createBlackBox(top, "a", EDIFDirection.OUTPUT));
        ab.createPortInst("I", createBlackBox(top, "b", EDIFDirection.INPUT));
        Net abNet = design.createNet("ab");
        SitePinInst sinkPin = addSinkLUT(design, top, "sink", "SLICE_X2Y0", ab, abNet);
        PIP abPIP = addTestRouting(abNet, 0, sinkPin);

        // The circuit for 'a': a LUT driving O
        Design circuitA = createCircuit("a", EDIFDirection.OUTPUT);
        EDIFCell aTop = circuitA.getTopEDIFCell();
        EDIFNet o = aTop.createNet("o");
        o.createPortInst(aTop.getPort("O"));
        Net oNet = circuitA.createNet("o");
        addSourceLUT(circuitA, aTop, "lut", "SLICE_X0Y0", o, oNet);
        PIP oPIP = addTestRouting(oNet, 1);

        // The circuit for 'b': an input it does not use
        Design circuitB = createCircuit("b", EDIFDirection.INPUT);

        Map<String, Design> blackBoxes = new LinkedHashMap<>();
        if (drivenFirst) {
            blackBoxes.put("b", circuitB);
            blackBoxes.put("a", circuitA);
        } else {
            blackBoxes.put("a", circuitA);
            blackBoxes.put("b", circuitB);
        }
        populateBlackBox(design, blackBoxes, keepBoundaryRouting);

        // The shell's net is merged onto the circuit's. If the routing is kept, the shell's goes
        // with it, joining the circuit's own; if not, neither is left
        assertParentNet(netlist, "ab", "a/o");
        Assertions.assertNull(design.getNet("ab"));
        Assertions.assertSame(oNet, sinkPin.getNet());
        assertRouting(keepBoundaryRouting, oNet, Arrays.asList(oPIP, abPIP), sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(oNet));
    }

    /**
     * A circuit may hold the physical net on one of its ports under an alias deeper in its own
     * hierarchy, rather than under the port's net. populateBlackBox() requires its inputs to have
     * been made consistent, which renames such a net after its source; once that is done, the net
     * must be merged onto the shell's net on the port. An alias inside the circuit that never
     * reaches a port, on the other hand, must be left with its pins and routing.
     * <pre>
     *  shell             | bb (the circuit)       | bb/child
     *  ------------------+------------------------+----------------------------------------
     *  src.O             |                        |
     *    [shellInput] ---+-> I -- (in) -----------+-> I -- [inputAlias] ----> lut.I0
     *                    |                        |
     *                    | internalSrc.O          |
     *                    |   -- (internal) -------+-> J -- [internalAlias] -> internalSnk.I0
     *
     *  [net] is held as a physical net, (net) is logical only. Making the circuit consistent
     *  renames [inputAlias] and [internalAlias] after (in) and (internal); the first must then end
     *  up merged onto [shellInput], and the second keep its pins and routing.
     * </pre>
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxPortNetNamedInChild(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        // The shell: a LUT driving the black box's input on 'shellInput'
        EDIFNet shellInput = top.createNet("shellInput");
        shellInput.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        Net shellNet = design.createNet("shellInput");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", shellInput, shellNet);

        // The circuit: its input I reaches a LUT inside 'child' through child.I, as
        // child/inputAlias. Separately, a LUT at its top level drives one inside 'child' through
        // child.J, as child/internalAlias, which never goes near a port of the circuit
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFNetlist circuitNetlist = circuit.getNetlist();
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFCell childType = new EDIFCell(circuitNetlist.getWorkLibrary(), "childType");
        childType.createPort("I", EDIFDirection.INPUT, 1);
        childType.createPort("J", EDIFDirection.INPUT, 1);
        EDIFCellInst child = childType.createCellInst("child", circuitTop);

        EDIFNet in = circuitTop.createNet("in");
        in.createPortInst(circuitTop.getPort("I"));
        in.createPortInst("I", child);
        EDIFNet inputAlias = childType.createNet("inputAlias");
        inputAlias.createPortInst(childType.getPort("I"));

        EDIFNet internal = circuitTop.createNet("internal");
        internal.createPortInst("J", child);
        addSourceLUT(circuit, circuitTop, "internalSrc", "SLICE_X4Y0", internal, null);
        EDIFNet internalAlias = childType.createNet("internalAlias");
        internalAlias.createPortInst(childType.getPort("J"));

        // Each sink's physical net is named after the alias inside 'child', not after its source
        Net inputAliasNet = circuit.createNet("child/inputAlias");
        SitePinInst sinkPin = addSinkLUT(circuit, childType, "child/lut", "SLICE_X2Y0", inputAlias,
                inputAliasNet);
        PIP inputAliasPIP = addTestRouting(inputAliasNet, 1, sinkPin);
        Net internalAliasNet = circuit.createNet("child/internalAlias");
        SitePinInst internalSinkPin = addSinkLUT(circuit, childType, "child/internalSnk",
                "SLICE_X6Y0", internalAlias, internalAliasNet);
        PIP internalPIP = addTestRouting(internalAliasNet, 0, internalSinkPin);
        assertParentNet(circuitNetlist, "child/inputAlias", "in");

        // As populateBlackBox() requires
        DesignTools.makePhysNetNamesConsistent(circuit);
        Assertions.assertEquals("in", inputAliasNet.getName());
        Assertions.assertEquals("internal", internalAliasNet.getName());

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        // The net on the port is merged onto the shell's net, along with its routing if kept
        assertParentNet(netlist, "bb/child/inputAlias", "shellInput");
        Assertions.assertSame(shellNet, sinkPin.getNet());
        Assertions.assertNull(design.getNet("bb/in"));
        assertRouting(keepBoundaryRouting, shellNet, inputAliasPIP, sinkPin);
        Assertions.assertTrue(design.getModifiedNets().contains(shellNet));

        // The net that never reaches a port keeps its pins and routing
        Assertions.assertSame(internalAliasNet, design.getNet("bb/internal"));
        Assertions.assertEquals(Collections.singletonList(internalSinkPin),
                internalAliasNet.getPins());
        assertRouting(true, internalAliasNet, internalPIP, internalSinkPin);
    }

    /**
     * Besides its GND and VCC nets, a circuit can hold further static nets, with hierarchical
     * names such as ".../<const0>". Their site routing and pins must end up on the design's static
     * net, as those of the circuit's own GND and VCC nets do, and they must not be left in the
     * site routing as nets the design does not have. Cover both canonical and extra static nets,
     * including wires without site pins and the moved pins' references back to their net.
     */
    @ParameterizedTest
    @CsvSource({"GND, true", "GND, false", "VCC, true", "VCC, false"})
    public void testPopulateBlackBoxStaticNets(NetType type, boolean extraStaticNet) {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);

        // The circuit: I into a LUT, and another LUT whose input is tied to a constant
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        addSinkLUT(circuit, circuitTop, "lut0", "SLICE_X1Y0", circuitIn, circuit.createNet("I"));
        EDIFNet constant = EDIFTools.getStaticNet(type, circuitTop, circuit.getNetlist());
        Net circuitStatic = circuit.getStaticNet(type);
        if (extraStaticNet) {
            circuitStatic = new Net("lut1/<const>", type);
            circuit.addNet(circuitStatic);
        }
        SitePinInst constPin = addSinkLUT(circuit, circuitTop, "lut1", "SLICE_X2Y0",
                constant, circuitStatic);
        SiteInst si = constPin.getSiteInst();
        BELPin a1 = si.getBEL("A6LUT").getPin("A1");
        Assertions.assertTrue(si.routeIntraSiteNet(circuitStatic, a1, a1));
        Assertions.assertSame(circuitStatic, si.getNetFromSiteWire(a1.getSiteWireName()));
        // A wire without a SitePinInst cannot be repaired merely by moving the pins.
        BELPin a2 = si.getBEL("A6LUT").getPin("A2");
        Assertions.assertNull(si.getSitePinInst("A2"));
        Assertions.assertTrue(si.routeIntraSiteNet(circuitStatic, a2, a2));
        Net staticNet = design.getStaticNet(type);
        PIP circuitPIP = addTestRouting(circuitStatic, 0, constPin);
        PIP designPIP = addTestRouting(staticNet, 1);

        populateBlackBox(design, "bb", circuit, false);

        Assertions.assertSame(staticNet, design.getStaticNet(type));
        Assertions.assertSame(staticNet, si.getNetFromSiteWire(a1.getSiteWireName()));
        Assertions.assertSame(staticNet, si.getNetFromSiteWire(a2.getSiteWireName()));
        Assertions.assertFalse(circuitStatic.getSiteInsts().contains(si));
        Assertions.assertTrue(staticNet.getPins().contains(constPin));
        Assertions.assertSame(staticNet, constPin.getNet());
        Assertions.assertTrue(constPin.isRouted());
        Assertions.assertEquals(new HashSet<>(Arrays.asList(circuitPIP, designPIP)),
                new HashSet<>(staticNet.getPIPs()));
        if (extraStaticNet) {
            Assertions.assertNull(design.getNet(circuitStatic.getName()));
        } else {
            Assertions.assertSame(staticNet, design.getNet(circuitStatic.getName()));
        }
        Assertions.assertNull(design.getNet("bb/" + circuitStatic.getName()));
        // The circuit's static net is detached, so nothing is left referring to it
        Assertions.assertNull(circuitStatic.getDesign());
        Assertions.assertNull(circuit.getNet(circuitStatic.getName()));
        Assertions.assertTrue(circuitStatic.getSiteInsts().isEmpty());
    }

    /**
     * A shell that feeds a black box output straight back into one of its inputs makes the
     * circuit's net on that input an alias of the one on that output. Both are inside the black
     * box, but they must still be merged: otherwise the input's sinks are left on a net with no
     * source.
     */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testPopulateBlackBoxFeedback(boolean keepBoundaryRouting) {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();

        EDIFCellInst bb = createBlackBox(top, "bb", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFNet loop = top.createNet("loop");
        loop.createPortInst("O", bb);
        loop.createPortInst("I", bb);

        // The shell's net on the loop, holding a stretch of routing so that it is worth merging
        // whether or not that routing is kept
        Net loopNet = design.createNet("loop");
        PIP loopPIP = addTestRouting(loopNet, 0);

        // The circuit: one LUT driving O, and another reading I
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT, EDIFDirection.OUTPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet o = circuitTop.createNet("o");
        o.createPortInst(circuitTop.getPort("O"));
        Net oNet = circuit.createNet("o");
        addSourceLUT(circuit, circuitTop, "src", "SLICE_X0Y0", o, oNet);
        EDIFNet i = circuitTop.createNet("i");
        i.createPortInst(circuitTop.getPort("I"));
        Net iNet = circuit.createNet("i");
        SitePinInst sinkPin = addSinkLUT(circuit, circuitTop, "sink", "SLICE_X2Y0", i, iNet);

        populateBlackBox(design, "bb", circuit, keepBoundaryRouting);

        assertParentNet(netlist, "bb/i", "bb/o");
        Assertions.assertSame(oNet, sinkPin.getNet());
        Assertions.assertNull(design.getNet("bb/i"));

        // The shell's net is merged onto the same owner, taking its routing only if that is kept
        assertParentNet(netlist, "loop", "bb/o");
        Assertions.assertNull(design.getNet("loop"));
        assertRouting(keepBoundaryRouting, oNet, loopPIP);

        Assertions.assertTrue(design.getModifiedNets().contains(oNet));
    }

    /**
     * Creates a circuit for black box {@code box}, as a checkpoint written in the context of a
     * shell holds it: I into a LUT, which drives another over x; y, which has a logical net but no
     * pins yet; and two empty nets with no logical net, named as in the full design -- a copy of x
     * with the black box's prefix, and a clock of the shell. The LUTs are placed in the given
     * column of slices and the one after it.
     */
    private static Design createContextNetCircuit(String box, int column) {
        Design circuit = createCircuit(box + "_circuit", EDIFDirection.INPUT);
        EDIFCell top = circuit.getTopEDIFCell();
        EDIFNet in = top.createNet("I");
        in.createPortInst(top.getPort("I"));
        String site = "SLICE_X" + column + "Y0";
        addSinkLUT(circuit, top, "lut0", site, in, circuit.createNet("I"));
        EDIFNet x = top.createNet("x");
        Net xNet = circuit.createNet("x");
        x.createPortInst("O", top.getCellInst("lut0"));
        xNet.createPin("A_O", circuit.getSiteInstFromSiteName(site));
        addSinkLUT(circuit, top, "lut1", "SLICE_X" + (column + 1) + "Y0", x, xNet);
        top.createNet("y").createPortInst("O", top.getCellInst("lut1"));
        circuit.createNet("y");
        circuit.addNet(new Net(box + "/x"));
        circuit.addNet(new Net("shell_clk"));
        return circuit;
    }

    /**
     * A circuit's checkpoint written in the context of a shell can carry empty physical nets with
     * no logical net in the circuit, named as in the full design: here, a copy of one of its own
     * nets with the black box's prefix, and a clock of the shell. They must not stop the circuit's
     * real net from taking its prefixed name, nor be moved into the design, and are taken out of
     * the circuit. An empty physical net that does have a logical net is one of the circuit's own,
     * so is moved in all the same. Two boxes are filled in one call, each circuit with its own.
     */
    @Test
    public void testPopulateBlackBoxDropsContextNets() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, design.createNet("in"));
        Map<String, Design> circuits = new LinkedHashMap<>();
        for (String box : new String[] {"bb0", "bb1"}) {
            in.createPortInst("I", createBlackBox(top, box, EDIFDirection.INPUT));
            circuits.put(box, createContextNetCircuit(box, 1 + 2 * circuits.size()));
        }
        // Nets compare by name, so each circuit's are kept to be looked for by identity
        Map<String, Net> nets = new HashMap<>();
        for (Entry<String, Design> e : circuits.entrySet()) {
            String box = e.getKey();
            for (String name : new String[] {"x", "y", box + "/x", "shell_clk"}) {
                nets.put(box + ":" + name, e.getValue().getNet(name));
            }
            EDIFNetlist circuitNetlist = e.getValue().getNetlist();
            Assertions.assertNull(circuitNetlist.getHierNetFromName(box + "/x"));
            Assertions.assertNull(circuitNetlist.getHierNetFromName("shell_clk"));
        }

        populateBlackBox(design, circuits, false);

        Set<Net> modified = design.getModifiedNets();
        for (Entry<String, Design> e : circuits.entrySet()) {
            String box = e.getKey();
            Net xNet = nets.get(box + ":x");
            Assertions.assertSame(xNet, design.getNet(box + "/x"));
            Assertions.assertEquals(2, xNet.getPins().size());
            Assertions.assertTrue(modified.contains(xNet));
            Net yNet = nets.get(box + ":y");
            Assertions.assertSame(yNet, design.getNet(box + "/y"));
            Assertions.assertTrue(modified.contains(yNet));

            Net prefixed = nets.get(box + ":" + box + "/x");
            Net clock = nets.get(box + ":shell_clk");
            Assertions.assertNull(design.getNet(box + "/" + box + "/x"));
            Assertions.assertNull(design.getNet(box + "/shell_clk"));
            Assertions.assertTrue(modified.stream().noneMatch(n -> n == prefixed || n == clock));
            Design circuit = e.getValue();
            Assertions.assertNull(circuit.getNet("shell_clk"));
            Assertions.assertNotSame(prefixed, circuit.getNet(box + "/x"));
        }
    }

    /**
     * A net inside an encrypted cell has no logical net in the circuit's netlist either, since the
     * cell's contents are not in it, but is one of the circuit's own: even with nothing on it, it
     * is moved in rather than dropped as a context net.
     */
    @Test
    public void testPopulateBlackBoxKeepsEncryptedCellNets() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, design.createNet("in"));

        // An encrypted cell is held in the netlist as a cell with ports and no contents
        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFNetlist circuitNetlist = circuit.getNetlist();
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        EDIFCell encrypted = new EDIFCell(circuitNetlist.getWorkLibrary(), "encrypted");
        encrypted.createPort("I", EDIFDirection.INPUT, 1);
        circuitIn.createPortInst("I", encrypted.createCellInst("enc", circuitTop));
        circuitNetlist.setEncryptedCells(Collections.singletonList("encrypted.edn"));
        Assertions.assertTrue(circuitNetlist.hasEncryptedCells());
        Net inside = new Net("enc/n");
        circuit.addNet(inside);
        Assertions.assertNull(inside.getLogicalHierNet());

        // Called directly, since the helper expects every net it records to have a logical net
        DesignTools.populateBlackBox(design, Collections.singletonMap("bb", circuit), false);

        Assertions.assertFalse(design.getNetlist().isParentNetMapBuilt());
        Assertions.assertSame(inside, design.getNet("bb/enc/n"));
    }

    /**
     * A net that already carries the black box's prefix and has no logical net, but has routing,
     * cannot be dropped as a context net, and moved in it would take the name meant for one of
     * the circuit's own nets. It is rejected before anything is modified.
     */
    @Test
    public void testPopulateBlackBoxRejectsRoutedContextNet() {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        EDIFCellInst bb = createBlackBox(top, "bb", EDIFDirection.INPUT);
        in.createPortInst("I", bb);
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, design.createNet("in"));

        Design circuit = createContextNetCircuit("bb", 1);
        Net prefixed = circuit.getNet("bb/x");
        addTestRouting(prefixed, 0);

        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(design, Collections.singletonMap("bb", circuit),
                        false));
        Assertions.assertTrue(e.getMessage().startsWith("ERROR: The net 'bb/x' in the circuit for"
                + " black box 'bb'"), e.getMessage());
        Assertions.assertTrue(bb.isBlackBox());
        Assertions.assertSame(prefixed, circuit.getNet("bb/x"));
        Assertions.assertNotNull(circuit.getNet("x"));
        Assertions.assertNotNull(circuit.getNet("shell_clk"));
    }

    /**
     * In a netlist that is not uniquified, two hierarchical names can lead to the same black box
     * instance, which cannot be filled with two different circuits.
     */
    @Test
    public void testPopulateBlackBoxSameInstanceTwice() {
        Design design = new Design("shell", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell parentType = new EDIFCell(netlist.getWorkLibrary(), "parentType");
        createBlackBox(parentType, "bb", EDIFDirection.INPUT);
        parentType.createCellInst("u0", design.getTopEDIFCell());
        parentType.createCellInst("u1", design.getTopEDIFCell());

        Map<String, Design> blackBoxes = new LinkedHashMap<>();
        blackBoxes.put("u0/bb", createCircuit("c0", EDIFDirection.INPUT));
        blackBoxes.put("u1/bb", createCircuit("c1", EDIFDirection.INPUT));
        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> DesignTools.populateBlackBox(design, blackBoxes, false));
        Assertions.assertEquals("ERROR: Black boxes 'u0/bb' and 'u1/bb' are the same cell"
                + " instance.", e.getMessage());
    }

    /**
     * A static shell can hold site instances in a reconfigurable partition's region that do nothing
     * but lock the site's BELs, with placeholder cells. A circuit filling the black box has its own
     * site instances on those sites, which must take their place. A site instance holding anything
     * else, such as another cell or site routing without a net, or nothing at all, is still an overlap.
     * The circuit's site instance is usually named after the site, as the locked one is, but need not
     * be ("onlyLockedRenamed"): what the site changes from goes with the site, not the name.
     */
    @ParameterizedTest
    @ValueSource(strings = {"onlyLocked", "onlyLockedRenamed", "otherCell", "nullNetSitePIP", "empty"})
    public void testPopulateBlackBoxReplacesLockedSites(String shellSite) {
        Design design = new Design("shell", "xcvu3p");
        EDIFCell top = design.getTopEDIFCell();
        EDIFNet in = top.createNet("in");
        in.createPortInst("I", createBlackBox(top, "bb", EDIFDirection.INPUT));
        Net inNet = design.createNet("in");
        addSourceLUT(design, top, "src", "SLICE_X0Y0", in, inNet);

        Site site = design.getDevice().getSite("SLICE_X1Y0");
        SiteInst locked = design.createSiteInst(site);
        Assertions.assertEquals(site.getName(), locked.getName());
        if (!shellSite.equals("empty")) {
            for (String belName : new String[] {"A6LUT", "B6LUT", "AFF"}) {
                locked.addCell(new Cell(Cell.LOCKED, locked.getBEL(belName)));
            }
        }
        if (shellSite.equals("otherCell")) {
            design.createAndPlaceCell(top, "other", Unisim.LUT1, site.getName() + "/C6LUT");
        } else if (shellSite.equals("nullNetSitePIP")) {
            locked.addSitePIP("FFMUXA1", "D6");
            Assertions.assertTrue(locked.getSiteWireToNetMap().isEmpty());
        }
        // The shell is as it was read: from here on, changes to it are tracked
        design.setTrackingChanges(true);
        design.setCopyingOriginalSiteInsts(true);

        Design circuit = createCircuit("circuit", EDIFDirection.INPUT);
        EDIFCell circuitTop = circuit.getTopEDIFCell();
        EDIFNet circuitIn = circuitTop.createNet("I");
        circuitIn.createPortInst(circuitTop.getPort("I"));
        boolean renamed = shellSite.equals("onlyLockedRenamed");
        if (renamed) {
            circuit.createSiteInst("incoming", site.getSiteTypeEnum(), site);
        }
        SitePinInst lutIn = addSinkLUT(circuit, circuitTop, "lut", site.getName(), circuitIn,
                circuit.createNet("I"));
        SiteInst incoming = lutIn.getSiteInst();
        Assertions.assertEquals(renamed ? "incoming" : site.getName(), incoming.getName());
        for (String belName : new String[] {"B6LUT", "AFF"}) {
            incoming.addCell(new Cell(Cell.LOCKED, incoming.getBEL(belName)));
        }

        if (!shellSite.startsWith("onlyLocked")) {
            RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                    () -> DesignTools.populateBlackBox(design, "bb", circuit));
            Assertions.assertTrue(e.getMessage().startsWith("ERROR: Site overlap at SLICE_X1Y0"),
                    e.getMessage());
            return;
        }

        // Also asserts that every modified site instance is the one the design holds on its site,
        // so that the locked one is not left in the modified set: as SiteInsts compare by name, it
        // would otherwise stand in for the incoming one when the two share a name
        populateBlackBox(design, "bb", circuit, false);

        Assertions.assertSame(incoming, design.getSiteInstFromSite(site));
        Assertions.assertSame(incoming, design.getSiteInst(incoming.getName()));
        if (renamed) {
            Assertions.assertNull(design.getSiteInst(locked.getName()));
        }
        Assertions.assertNull(locked.getDesign());
        Assertions.assertTrue(design.getModifiedSiteInsts().contains(incoming));
        Assertions.assertNotNull(design.getCell("bb/lut"));
        Assertions.assertSame(inNet, lutIn.getNet());

        // What the site changes from is the locked site instance it held, recorded under the site
        // whatever the incoming site instance is called
        SiteInst original = design.getOriginalSiteInsts().get(site.getName());
        Assertions.assertNotNull(original);
        Assertions.assertNotSame(Design.EMPTY_ORIGINAL_SITE_INST, original);
        Assertions.assertSame(site, original.getSite());
        Assertions.assertEquals(3, original.getCells().size());
        for (Cell c : original.getCells()) {
            Assertions.assertEquals(Cell.LOCKED, c.getName());
        }
        if (renamed) {
            Assertions.assertNull(design.getOriginalSiteInsts().get(incoming.getName()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DX", "D_I"})
    public void testGetTrimmablePIPsFromPins(String pinName) {
        Design design = new Design("top", "xcau10p");
        Device device = design.getDevice();
        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X24Y92/INT.LOGIC_OUTS_E27->INT_NODE_SDQ_41_INT_OUT1",            // Output pin
                "INT_X24Y92/INT.INT_NODE_SDQ_41_INT_OUT1->>SS1_E_BEG7",
                "INT_X24Y91/INT.SS1_E_END7->>INT_NODE_IMUX_25_INT_OUT1",
                "INT_X24Y91/INT.INT_NODE_IMUX_25_INT_OUT1->>BOUNCE_E_13_FT0",
                "INT_X24Y92/INT.BOUNCE_E_BLN_13_FT1->>INT_NODE_IMUX_30_INT_OUT0",
                "INT_X24Y92/INT.INT_NODE_IMUX_30_INT_OUT0->>BYPASS_E4",
                "INT_X24Y92/INT.BYPASS_E4->>INT_NODE_IMUX_0_INT_OUT0",
                "INT_X24Y92/INT.INT_NODE_IMUX_0_INT_OUT0->>BYPASS_E3",                // DX input pin
                "INT_X24Y92/INT.BYPASS_E3->>INT_NODE_IMUX_12_INT_OUT1",
                "INT_X24Y92/INT.INT_NODE_IMUX_12_INT_OUT1->>BYPASS_E7",               // D_I input pin
        });

        SiteInst si = design.createSiteInst("SLICE_X38Y92");
        net.createPin("DQ2", si);
        net.createPin("D_I", si);
        net.createPin("DX", si);
        SitePinInst pin = si.getSitePinInst(pinName);
        Assertions.assertNotNull(pin);

        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, Arrays.asList(pin));
        if (pinName.equals("DX")) {
            Assertions.assertTrue(trimmable.isEmpty());
        } else if (pinName.equals("D_I")) {
            Assertions.assertEquals(2, trimmable.size());
            Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                    device.getPIP("INT_X24Y92/INT.BYPASS_E3->>INT_NODE_IMUX_12_INT_OUT1"),
                    device.getPIP("INT_X24Y92/INT.INT_NODE_IMUX_12_INT_OUT1->>BYPASS_E7")
            )));
        } else {
            Assertions.fail();
        }
    }

    @Test
    public void testGetTrimmablePIPsFromPinsOffRoute() {
        Design design = new Design("top", "xcau10p");
        Device device = design.getDevice();
        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X24Y92/INT.LOGIC_OUTS_E27->INT_NODE_SDQ_41_INT_OUT1",            // Output pin
                "INT_X24Y92/INT.INT_NODE_SDQ_41_INT_OUT1->>SS1_E_BEG7",
                "INT_X24Y91/INT.SS1_E_END7->>INT_NODE_IMUX_25_INT_OUT1",
                "INT_X24Y91/INT.INT_NODE_IMUX_25_INT_OUT1->>BOUNCE_E_13_FT0",
                "INT_X24Y92/INT.BOUNCE_E_BLN_13_FT1->>INT_NODE_IMUX_30_INT_OUT0",
                "INT_X24Y92/INT.INT_NODE_IMUX_30_INT_OUT0->>BYPASS_E4",
                "INT_X24Y92/INT.BYPASS_E4->>INT_NODE_IMUX_0_INT_OUT0",
                "INT_X24Y92/INT.INT_NODE_IMUX_0_INT_OUT0->>BYPASS_E3",                // DX input pin
                "INT_X24Y92/INT.BYPASS_E3->>INT_NODE_IMUX_12_INT_OUT1",
                "INT_X24Y92/INT.INT_NODE_IMUX_12_INT_OUT1->>BYPASS_E7",               // D_I input pin
        });

        SiteInst si = design.createSiteInst("SLICE_X38Y92");
        net.createPin("DQ2", si);
        SitePinInst dI = net.createPin("D_I", si);
        net.createPin("DX", si);
        // Sinks whose nodes no PIP of the net starts or ends at
        SitePinInst a1 = net.createPin("A1", si);
        SitePinInst b1 = net.createPin("B1", si);
        for (PIP pip : net.getPIPs()) {
            for (SitePinInst p : Arrays.asList(a1, b1)) {
                Assertions.assertNotEquals(p.getConnectedNode(), pip.getStartNode());
                Assertions.assertNotEquals(p.getConnectedNode(), pip.getEndNode());
            }
        }

        Assertions.assertTrue(DesignTools.getTrimmablePIPsFromPins(net, Arrays.asList(a1, b1)).isEmpty());

        // Together with a routed sink, only that sink's PIPs are trimmable
        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, Arrays.asList(a1, dI));
        Assertions.assertEquals(2, trimmable.size());
        Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                device.getPIP("INT_X24Y92/INT.BYPASS_E3->>INT_NODE_IMUX_12_INT_OUT1"),
                device.getPIP("INT_X24Y92/INT.INT_NODE_IMUX_12_INT_OUT1->>BYPASS_E7")
        )));

        // Removing such a sink (preserving the other routes) leaves the routing as it is
        List<PIP> before = new ArrayList<>(net.getPIPs());
        a1.setRouted(true);
        net.removePin(a1, true);
        Assertions.assertEquals(before, net.getPIPs());
        Assertions.assertFalse(a1.isRouted());
        Assertions.assertNull(a1.getNet());
    }

    @Test
    public void testCreateMissingSitePinInstsAlias() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        Net net = design.getNet("input_port_b[4]");
        Assertions.assertEquals(0, net.getSinkPins().size());

        SiteInst si = design.getSiteInstFromSiteName("SLICE_X15Y235");
        Assertions.assertEquals(net, si.getNetFromSiteWire("C1"));

        // Force intra-site routing to use net alias
        Net alias = design.createNet("processor/input_port_b[4]");
        Assertions.assertNotNull(alias);
        Assertions.assertNotNull(alias.getLogicalHierNet());
        BELPin c1 = si.getBELPin("C1", "C1");
        si.routeIntraSiteNet(alias, c1, c1);
        Assertions.assertEquals(alias, si.getNetFromSiteWire("C1"));

        DesignTools.makePhysNetNamesConsistent(design);

        // Only one site pin since it's an out-of-context hierarchical port
        Assertions.assertEquals("[IN SLICE_X15Y235.C1]", DesignTools.createMissingSitePinInsts(design, net).toString());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testGetTrimmablePIPsFromPinsBidir(boolean unrouteAll) {
        Design design = new Design("test", "xcvu19p-fsva3824-1-e");
        Device device = design.getDevice();

        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X102Y428/INT.LOGIC_OUTS_W30->>INT_NODE_IMUX_60_INT_OUT1",  // EQ output
                "INT_X102Y428/INT.INT_NODE_IMUX_60_INT_OUT1->>BYPASS_W14",
                "INT_X102Y428/INT.INT_NODE_IMUX_50_INT_OUT0<<->>BYPASS_W14",    // (reversed PIP)
                "INT_X102Y428/INT.INT_NODE_IMUX_50_INT_OUT0->>BOUNCE_W_13_FT0",
                "INT_X102Y429/INT.BOUNCE_W_BLN_13_FT1->>INT_NODE_IMUX_62_INT_OUT0",
                "INT_X102Y429/INT.INT_NODE_IMUX_62_INT_OUT0->>BYPASS_W5",       // B_I input
                "INT_X102Y428/INT.BYPASS_W14->>INT_NODE_IMUX_49_INT_OUT1",
                "INT_X102Y428/INT.INT_NODE_IMUX_49_INT_OUT1->>BYPASS_W8",       // EX input
                "INT_X102Y428/INT.LOGIC_OUTS_W30->>INODE_W_60_FT0",
                "INT_X102Y429/INT.INODE_W_BLN_60_FT1->>IMUX_W2",                // E1 input
        });

        for (PIP pip : net.getPIPs()) {
            if (pip.toString().equals("INT_X102Y428/INT.INT_NODE_IMUX_50_INT_OUT0<<->>BYPASS_W14"))
                pip.setIsReversed(true);
        }

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X196Y428"));
        SitePinInst EQ = net.createPin("EQ", si);
        EQ.setRouted(true);
        SitePinInst EX = net.createPin("EX", si);
        EX.setRouted(true);

        si = design.createSiteInst(design.getDevice().getSite("SLICE_X196Y429"));
        SitePinInst B_I = net.createPin("B_I", si);
        B_I.setRouted(true);
        SitePinInst E1 = net.createPin("E1", si);
        E1.setRouted(true);

        List<SitePinInst> pinsToUnroute = new ArrayList<>(3);
        pinsToUnroute.add(B_I);
        pinsToUnroute.add(E1);
        if (unrouteAll)
            pinsToUnroute.add(EX);
        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, pinsToUnroute);
        if (unrouteAll) {
            Assertions.assertEquals(net.getPIPs().size(), trimmable.size());
        } else {
            Assertions.assertEquals(6, trimmable.size());
            Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                    device.getPIP("INT_X102Y428/INT.LOGIC_OUTS_W30->>INODE_W_60_FT0"),
                    device.getPIP("INT_X102Y429/INT.INODE_W_BLN_60_FT1->>IMUX_W2"),
                    device.getPIP("INT_X102Y429/INT.INT_NODE_IMUX_62_INT_OUT0->>BYPASS_W5"),
                    device.getPIP("INT_X102Y428/INT.INT_NODE_IMUX_50_INT_OUT0<<->>BYPASS_W14"),
                    device.getPIP("INT_X102Y428/INT.INT_NODE_IMUX_50_INT_OUT0->>BOUNCE_W_13_FT0"),
                    device.getPIP("INT_X102Y429/INT.BOUNCE_W_BLN_13_FT1->>INT_NODE_IMUX_62_INT_OUT0")
            )));
        }
    }

    @Test
    public void testGetTrimmablePIPsFromPinsBidirEndNode() {
        Design design = new Design("test", "xcvu19p-fsva3824-1-e");
        Device device = design.getDevice();

        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X126Y235/INT.LOGIC_OUTS_W27->INT_NODE_SDQ_87_INT_OUT0",    // DQ2 output
                "INT_X126Y235/INT.INT_NODE_SDQ_87_INT_OUT0->>EE4_W_BEG6",
                "INT_X128Y235/INT.EE4_W_END6->INT_NODE_SDQ_84_INT_OUT1",
                "INT_X128Y235/INT.INT_NODE_SDQ_84_INT_OUT1->>SS2_W_BEG6",
                "INT_X128Y233/INT.SS2_W_END6->INT_NODE_SDQ_85_INT_OUT0",
                "INT_X128Y233/INT.INT_NODE_SDQ_85_INT_OUT0->>WW2_W_BEG6",
                "INT_X127Y233/INT.WW2_W_END6->INT_NODE_SDQ_82_INT_OUT0",
                "INT_X127Y233/INT.INT_NODE_SDQ_82_INT_OUT0->>NN2_W_BEG5",
                "INT_X127Y235/INT.NN2_W_END5->INT_NODE_SDQ_78_INT_OUT0",
                "INT_X127Y235/INT.INT_NODE_SDQ_78_INT_OUT0->>WW2_W_BEG5",
                "INT_X126Y235/INT.WW2_W_END5->>INT_NODE_IMUX_49_INT_OUT1",
                "INT_X126Y235/INT.INT_NODE_IMUX_49_INT_OUT1->>BYPASS_W8",       // EX input
                "INT_X126Y235/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8",     // (reversed PIP)
                "INT_X126Y235/INT.INT_NODE_IMUX_37_INT_OUT0->>BYPASS_W7"        // D_I input
        });

        for (PIP pip : net.getPIPs()) {
            if (pip.toString().equals("INT_X126Y235/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"))
                pip.setIsReversed(true);
        }

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X242Y235"));
        SitePinInst DQ2 = net.createPin("DQ2", si);
        DQ2.setRouted(true);
        SitePinInst EX = net.createPin("EX", si);
        EX.setRouted(true);
        SitePinInst D_I = net.createPin("D_I", si);
        D_I.setRouted(true);

        List<SitePinInst> pinsToUnroute = new ArrayList<>(3);
        pinsToUnroute.add(D_I);
        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, pinsToUnroute);
        Assertions.assertEquals(2, trimmable.size());
        Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                device.getPIP("INT_X126Y235/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"),
                device.getPIP("INT_X126Y235/INT.INT_NODE_IMUX_37_INT_OUT0->>BYPASS_W7")
        )));
    }

    @Test
    public void testGetTrimmablePIPsFromPinsBidirSinkNode() {
        Design design = new Design("test", "xcvu19p-fsva3824-1-e");
        Device device = design.getDevice();

        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X115Y444/INT.LOGIC_OUTS_W30->INT_NODE_SDQ_91_INT_OUT1",                    // EQ
                "INT_X115Y444/INT.INT_NODE_SDQ_91_INT_OUT1->>INT_INT_SDQ_7_INT_OUT0",
                "INT_X115Y444/INT.INT_INT_SDQ_7_INT_OUT0->>INT_NODE_GLOBAL_10_INT_OUT0",
                "INT_X115Y444/INT.INT_NODE_GLOBAL_10_INT_OUT0->>INT_NODE_IMUX_59_INT_OUT1",
                "INT_X115Y444/INT.INT_NODE_IMUX_59_INT_OUT1->>BOUNCE_W_13_FT0",                 // F_I
                "INT_X115Y444/INT.LOGIC_OUTS_W30->INT_NODE_SDQ_91_INT_OUT0",
                "INT_X115Y444/INT.INT_NODE_SDQ_91_INT_OUT0->>EE2_W_BEG7",
                "INT_X116Y444/INT.EE2_W_END7->INT_NODE_SDQ_88_INT_OUT0",
                "INT_X116Y444/INT.INT_NODE_SDQ_88_INT_OUT0->>WW1_W_BEG6",
                "INT_X115Y444/INT.WW1_W_END6->INT_NODE_SDQ_38_INT_OUT1",
                "INT_X115Y444/INT.INT_NODE_SDQ_38_INT_OUT1->>INT_INT_SDQ_75_INT_OUT0",
                "INT_X115Y444/INT.INT_INT_SDQ_75_INT_OUT0->>INT_NODE_GLOBAL_9_INT_OUT0",
                "INT_X115Y444/INT.INT_NODE_GLOBAL_9_INT_OUT0->>INT_NODE_IMUX_37_INT_OUT0",
                "INT_X115Y444/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"                      // EX
        });

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X220Y444"));
        SitePinInst DQ2 = net.createPin("EQ", si);
        DQ2.setRouted(true);
        SitePinInst F_I = net.createPin("F_I", si);
        F_I.setRouted(true);
        SitePinInst EX = net.createPin("EX", si);
        EX.setRouted(true);

        List<SitePinInst> pinsToUnroute = new ArrayList<>(3);
        pinsToUnroute.add(EX);
        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, pinsToUnroute);
        Assertions.assertEquals(9, trimmable.size());
        Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                device.getPIP("INT_X115Y444/INT.LOGIC_OUTS_W30->INT_NODE_SDQ_91_INT_OUT0"),
                device.getPIP("INT_X115Y444/INT.INT_NODE_SDQ_91_INT_OUT0->>EE2_W_BEG7"),
                device.getPIP("INT_X116Y444/INT.EE2_W_END7->INT_NODE_SDQ_88_INT_OUT0"),
                device.getPIP("INT_X116Y444/INT.INT_NODE_SDQ_88_INT_OUT0->>WW1_W_BEG6"),
                device.getPIP("INT_X115Y444/INT.WW1_W_END6->INT_NODE_SDQ_38_INT_OUT1"),
                device.getPIP("INT_X115Y444/INT.INT_NODE_SDQ_38_INT_OUT1->>INT_INT_SDQ_75_INT_OUT0"),
                device.getPIP("INT_X115Y444/INT.INT_INT_SDQ_75_INT_OUT0->>INT_NODE_GLOBAL_9_INT_OUT0"),
                device.getPIP("INT_X115Y444/INT.INT_NODE_GLOBAL_9_INT_OUT0->>INT_NODE_IMUX_37_INT_OUT0"),
                device.getPIP("INT_X115Y444/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8")
        )));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testGetTrimmablePIPsFromPinsBidirBounceNode(boolean createBounceSink) {
        Design design = new Design("test", "xcvu19p-fsva3824-1-e");
        Device device = design.getDevice();

        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X196Y535/INT.LOGIC_OUTS_E10->INT_NODE_SDQ_12_INT_OUT1",                    // DQ
                "INT_X196Y535/INT.INT_NODE_SDQ_12_INT_OUT1->>INT_INT_SDQ_73_INT_OUT0",
                "INT_X196Y535/INT.INT_INT_SDQ_73_INT_OUT0->>INT_NODE_GLOBAL_1_INT_OUT1",
                "INT_X196Y535/INT.INT_NODE_GLOBAL_1_INT_OUT1->>INT_NODE_IMUX_5_INT_OUT0",
                "INT_X196Y535/INT.INT_NODE_IMUX_5_INT_OUT0<<->>BYPASS_E8",                      // bounce (EX)
                "INT_X196Y535/INT.BYPASS_E8->>INT_NODE_IMUX_4_INT_OUT1",
                "INT_X196Y535/INT.INT_NODE_IMUX_4_INT_OUT1->>BYPASS_E3",                        // DX
                "INT_X196Y535/INT.INT_NODE_IMUX_5_INT_OUT0->>BYPASS_E7",                        // D_I
        });

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X376Y535"));
        SitePinInst DQ = net.createPin("DQ", si);
        DQ.setRouted(true);
        SitePinInst DX = net.createPin("DX", si);
        DX.setRouted(true);
        SitePinInst D_I = net.createPin("D_I", si);
        D_I.setRouted(true);
        if (createBounceSink) {
            SitePinInst EX = net.createPin("EX", si);
            EX.setRouted(true);
        }

        List<SitePinInst> pinsToUnroute = new ArrayList<>();
        pinsToUnroute.add(DX);
        Set<PIP> trimmable = DesignTools.getTrimmablePIPsFromPins(net, pinsToUnroute);
        if (createBounceSink) {
            Assertions.assertEquals(2, trimmable.size());
            Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                    device.getPIP("INT_X196Y535/INT.BYPASS_E8->>INT_NODE_IMUX_4_INT_OUT1"),
                    device.getPIP("INT_X196Y535/INT.INT_NODE_IMUX_4_INT_OUT1->>BYPASS_E3")
            )));
        } else {
            Assertions.assertEquals(3, trimmable.size());
            Assertions.assertTrue(trimmable.containsAll(Arrays.asList(
                    device.getPIP("INT_X196Y535/INT.INT_NODE_IMUX_5_INT_OUT0<<->>BYPASS_E8"),
                    device.getPIP("INT_X196Y535/INT.BYPASS_E8->>INT_NODE_IMUX_4_INT_OUT1"),
                    device.getPIP("INT_X196Y535/INT.INT_NODE_IMUX_4_INT_OUT1->>BYPASS_E3")
            )));
        }
    }

    @Test
    public void testUnrouteSourcePinBidir() {
        Design design = new Design("test", "xcvu19p-fsva3824-1-e");

        Net net = TestDesignHelper.createTestNet(design, "net", new String[]{
                "INT_X193Y606/INT.LOGIC_OUTS_W27->INT_NODE_SDQ_87_INT_OUT0",
                "INT_X193Y606/INT.INT_NODE_SDQ_87_INT_OUT0->>NN1_W_BEG6",
                "INT_X193Y607/INT.NN1_W_END6->INT_NODE_SDQ_83_INT_OUT0",
                "INT_X193Y607/INT.INT_NODE_SDQ_83_INT_OUT0->>WW1_W_BEG5",
                "INT_X192Y607/INT.WW1_W_END5->INT_NODE_SDQ_34_INT_OUT0",
                "INT_X192Y607/INT.INT_NODE_SDQ_34_INT_OUT0->>EE1_E_BEG5",
                "INT_X193Y607/INT.EE1_E_END5->INT_NODE_SDQ_79_INT_OUT0",
                "INT_X193Y607/INT.INT_NODE_SDQ_79_INT_OUT0->>SS1_W_BEG5",
                "INT_X193Y606/INT.SS1_W_END5->>INT_NODE_IMUX_49_INT_OUT1",
                "INT_X193Y606/INT.INT_NODE_IMUX_49_INT_OUT1->>BYPASS_W8",
                "INT_X193Y606/INT.BYPASS_W8->>INT_NODE_IMUX_36_INT_OUT1",
                "INT_X193Y606/INT.INT_NODE_IMUX_36_INT_OUT1->>BYPASS_W3",       // DX
                "INT_X193Y606/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8",     // (reversed PIP)
                "INT_X193Y606/INT.INT_NODE_IMUX_37_INT_OUT0->>BYPASS_W7",       // D_I
        });

        for (PIP pip : net.getPIPs()) {
            if (pip.toString().equals("INT_X193Y606/INT.INT_NODE_IMUX_37_INT_OUT0<<->>BYPASS_W8"))
                pip.setIsReversed(true);
        }

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X369Y606"));
        SitePinInst DQ2 = net.createPin("DQ2", si);
        DQ2.setRouted(true);
        SitePinInst DX = net.createPin("DX", si);
        DX.setRouted(true);
        SitePinInst D_I = net.createPin("D_I", si);
        D_I.setRouted(true);

        DesignTools.unrouteSourcePin(DQ2);
        Assertions.assertTrue(net.getPIPs().isEmpty());
    }

    private void removeSourcePinHelper(boolean useUnroutePins, SitePinInst spi, int expectedPIPs) {
        if (useUnroutePins) {
            DesignTools.unroutePins(spi.getNet(), Arrays.asList(spi));
        } else {
            Assertions.assertEquals(expectedPIPs, DesignTools.unrouteSourcePin(spi).size());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testRemoveSourcePin(boolean useUnroutePins) {
        Design design = new Design("test", Device.KCU105);

        // Net with one source (AQ2) and two sinks (A_I & FX) and a stub (INT_NODE_IMUX_71_INT_OUT)
        Net net1 = TestDesignHelper.createTestNet(design, "net1", new String[]{
                // Translocated from example in
                // https://github.com/Xilinx/RapidWright/pull/475#issuecomment-1188337848
                "INT_X63Y21/INT.LOGIC_OUTS_E12->>INT_NODE_SINGLE_DOUBLE_76_INT_OUT",
                "INT_X63Y21/INT.INT_NODE_SINGLE_DOUBLE_76_INT_OUT->>SS2_E_BEG3",
                "INT_X63Y19/INT.SS2_E_END3->>INT_NODE_IMUX_71_INT_OUT",
                "INT_X63Y19/INT.SS2_E_END3->>INT_NODE_SINGLE_DOUBLE_109_INT_OUT",
                "INT_X63Y19/INT.INT_NODE_SINGLE_DOUBLE_109_INT_OUT->>WW2_E_BEG4",
                "INT_X62Y19/INT.WW2_E_END4->>INT_NODE_SINGLE_DOUBLE_47_INT_OUT",
                "INT_X62Y19/INT.INT_NODE_SINGLE_DOUBLE_47_INT_OUT->>NN2_E_BEG4",
                "INT_X62Y21/INT.NN2_E_END4->>INT_NODE_SINGLE_DOUBLE_1_INT_OUT",
                "INT_X62Y21/INT.INT_NODE_SINGLE_DOUBLE_1_INT_OUT->>EE2_E_BEG5",
                "INT_X63Y21/INT.EE2_E_END5->>INT_NODE_IMUX_16_INT_OUT",
                "INT_X63Y21/INT.INT_NODE_IMUX_16_INT_OUT->>BOUNCE_E_14_FTN",
                "INT_X63Y21/INT.INT_NODE_IMUX_16_INT_OUT->>BYPASS_E13"
        });

        SiteInst si = design.createSiteInst(design.getDevice().getSite("SLICE_X97Y21"));
        net1.createPin("AQ2", si).setRouted(true);
        net1.createPin("A_I", si).setRouted(true);
        net1.createPin("FX", si).setRouted(true);

        removeSourcePinHelper(useUnroutePins, net1.getSource(), 12);
        Assertions.assertEquals(0, net1.getPIPs().size());
        for (SitePinInst pin : net1.getPins()) {
            Assertions.assertFalse(pin.isRouted());
        }


        // Net with one output (HMUX) and one input (SRST_B2)
        Net net2 = TestDesignHelper.createTestNet(design, "net2", new String[]{
            "INT_X42Y158/INT.LOGIC_OUTS_E16->>INT_NODE_SINGLE_DOUBLE_46_INT_OUT",
            "INT_X42Y158/INT.INT_NODE_SINGLE_DOUBLE_46_INT_OUT->>INT_INT_SINGLE_51_INT_OUT",
            "INT_X42Y158/INT.INT_INT_SINGLE_51_INT_OUT->>INT_NODE_GLOBAL_3_OUT1",
            "INT_X42Y158/INT.INT_NODE_GLOBAL_3_OUT1->>CTRL_W_B7"
        });

        si = design.createSiteInst(design.getDevice().getSite("SLICE_X65Y158"));
        net2.createPin("HMUX", si).setRouted(true);
        si = design.createSiteInst(design.getDevice().getSite("SLICE_X64Y158"));
        net2.createPin("SRST_B2", si).setRouted(true);

        removeSourcePinHelper(useUnroutePins, net2.getSource(), 4);
        Assertions.assertEquals(0, net2.getPIPs().size());
        for (SitePinInst pin : net2.getPins()) {
            Assertions.assertFalse(pin.isRouted());
        }

        net2.removePin(net2.getSource());
        net2.removePin(net2.getPins().get(0));
        design.removeSiteInst(design.getSiteInstFromSiteName("SLICE_X65Y158"));
        design.removeSiteInst(design.getSiteInstFromSiteName("SLICE_X64Y158"));


        // Net with two outputs (HMUX primary and H_O alternate) and two sinks (SRST_B2 & B2)
        Net net3 = TestDesignHelper.createTestNet(design, "net3", new String[]{
            // SLICE_X65Y158/HMUX-> SLICE_X64Y158/SRST_B2
            "INT_X42Y158/INT.LOGIC_OUTS_E16->>INT_NODE_SINGLE_DOUBLE_46_INT_OUT",
            "INT_X42Y158/INT.INT_NODE_SINGLE_DOUBLE_46_INT_OUT->>INT_INT_SINGLE_51_INT_OUT",
            "INT_X42Y158/INT.INT_INT_SINGLE_51_INT_OUT->>INT_NODE_GLOBAL_3_OUT1",
            "INT_X42Y158/INT.INT_NODE_GLOBAL_3_OUT1->>CTRL_W_B7",
            // Adding dual output net
            // SLICE_X65Y158/H_O-> SLICE_X64Y158/B2
            "INT_X42Y158/INT.LOGIC_OUTS_E29->>INT_NODE_QUAD_LONG_5_INT_OUT",
            "INT_X42Y158/INT.INT_NODE_QUAD_LONG_5_INT_OUT->>NN16_BEG3",
            "INT_X42Y174/INT.NN16_END3->>INT_NODE_QUAD_LONG_53_INT_OUT",
            "INT_X42Y174/INT.INT_NODE_QUAD_LONG_53_INT_OUT->>WW4_BEG14",
            "INT_X40Y174/INT.WW4_END14->>INT_NODE_QUAD_LONG_117_INT_OUT",
            "INT_X40Y174/INT.INT_NODE_QUAD_LONG_117_INT_OUT->>SS16_BEG3",
            "INT_X40Y158/INT.SS16_END3->>INT_NODE_QUAD_LONG_84_INT_OUT",
            "INT_X40Y158/INT.INT_NODE_QUAD_LONG_84_INT_OUT->>EE4_BEG12",
            "INT_X42Y158/INT.EE4_END12->>INT_NODE_GLOBAL_8_OUT1",
            "INT_X42Y158/INT.INT_NODE_GLOBAL_8_OUT1->>INT_NODE_IMUX_61_INT_OUT",
            "INT_X42Y158/INT.INT_NODE_IMUX_61_INT_OUT->>IMUX_W0",
        });

        si = design.createSiteInst(design.getDevice().getSite("SLICE_X65Y158"));
        SitePinInst src = net3.createPin("HMUX", si);
        src.setRouted(true);
        SitePinInst altSrc = net3.createPin("H_O", si);
        altSrc.setRouted(true);
        Assertions.assertNotNull(net3.getAlternateSource());
        Assertions.assertEquals("H_O", net3.getAlternateSource().getName());
        si = design.createSiteInst(design.getDevice().getSite("SLICE_X64Y158"));
        SitePinInst snk = net3.createPin("SRST_B2", si);
        snk.setRouted(true);
        SitePinInst altSnk = net3.createPin("B2", si);
        altSnk.setRouted(true);

        // Unroute just the H_O alternate source
        removeSourcePinHelper(useUnroutePins, net3.getAlternateSource(), 11);
        Assertions.assertEquals(4, net3.getPIPs().size());
        Assertions.assertTrue(src.isRouted());
        Assertions.assertFalse(altSrc.isRouted());
        Assertions.assertTrue(snk.isRouted());
        Assertions.assertFalse(altSnk.isRouted());
    }

    @ParameterizedTest
    @CsvSource({
            "true,false",
            "false,true",
            "true,true",
    })
    void testCreateA1A6ToStaticNetsFracturedLUT(boolean createLUT6, boolean createLUT5) {
        Design design = new Design("test", Device.KCU105);

        if (createLUT6) {
            Cell cell = design.createAndPlaceCell("lut6",
                    (createLUT5) ? Unisim.LUT5 : Unisim.LUT6,
                    "SLICE_X0Y0/A6LUT");
            if (createLUT5) {
                // Remove default pin mapping onto A6, move to A1 instead
                String logicalPin = cell.removePinMapping("A6");
                cell.addPinMapping("A1", logicalPin);
            }
        }
        if (createLUT5) {
            Cell cell = design.createAndPlaceCell("lut5", Unisim.LUT5, "SLICE_X0Y0/A5LUT");
            Assertions.assertNull(cell.getLogicalPinMapping("A6"));
            // Set A6 sitewire to VCC
            SiteInst si = cell.getSiteInst();
            BELPin belPin = si.getBELPin("A6", "A6");
            si.routeIntraSiteNet(design.getVccNet(), belPin, belPin);
        }

        DesignTools.createA1A6ToStaticNets(design);

        if (createLUT5) {
            Assertions.assertEquals("[IN SLICE_X0Y0.A6]", design.getVccNet().getPins().toString());
        } else {
            Assertions.assertTrue(design.getVccNet().getPins().isEmpty());
        }
    }

    @Test
    public void testCreateA1A6ToStaticNetsVcc() {
        String dcpPath = RapidWrightDCP.getString("bnn.dcp");
        Design design = Design.readCheckpoint(dcpPath);
        DesignTools.createA1A6ToStaticNets(design);

        String[] pins = new String[]{
                // 5LUT used as a static source
                "SLICE_X79Y169/A6",
                "SLICE_X73Y164/A6",
                "SLICE_X82Y161/A6",
                "SLICE_X79Y159/A6",
                "SLICE_X76Y156/A6",
                "SLICE_X73Y155/A6",
                "SLICE_X83Y153/A6",
                "SLICE_X77Y150/A6",
                "SLICE_X79Y145/A6",
                "SLICE_X78Y145/A6",

                // Tied to VCC because RAMS32
                "SLICE_X87Y203/H6",
                "SLICE_X87Y202/H6"
        };

        Set<SitePinInst> vccPins = new HashSet<>(design.getVccNet().getPins());
        for (String pin : pins) {
            String[] split = pin.split("/");
            SiteInst si = design.getSiteInstFromSiteName(split[0]);
            SitePinInst spi = si.getSitePinInst(split[1]);
            Assertions.assertNotNull(spi);
            Assertions.assertTrue(vccPins.contains(spi));
        }
    }

    @Test
    public void testCreateA1A6ToStaticNetsGnd() {
        String dcpPath = RapidWrightDCP.getString("optical-flow.dcp");
        Design design = Design.readCheckpoint(dcpPath);
        DesignTools.createA1A6ToStaticNets(design);

        String[] pins = new String[]{
                // SRLC32E transformed to SRL16E
                "SLICE_X68Y164/A6",
                "SLICE_X68Y164/D6",
                "SLICE_X68Y163/A6",
                "SLICE_X68Y163/D6",
                "SLICE_X68Y162/A6",
                "SLICE_X68Y162/D6",
                "SLICE_X68Y161/A6",
                "SLICE_X68Y161/D6",
                "SLICE_X68Y160/A6",
                "SLICE_X68Y160/D6",
        };

        Set<SitePinInst> gndPins = new HashSet<>(design.getGndNet().getPins());
        for (String pin : pins) {
            String[] split = pin.split("/");
            SiteInst si = design.getSiteInstFromSiteName(split[0]);
            SitePinInst spi = si.getSitePinInst(split[1]);
            Assertions.assertNotNull(spi);
            Assertions.assertTrue(gndPins.contains(spi));
        }
    }

    @Test
    public void testResolveNetNameFromSiteWireWithoutNetlist() {
        Design design = new Design(); // This constructor does not create a netlist
        design.setPartName(Device.KCU105);

        Site site = design.getDevice().getSite("SLICE_X0Y0");
        SiteInst si = design.createSiteInst(site);
        Assertions.assertNull(DesignTools.resolveNetNameFromSiteWire(si, site.getSiteWireIndex("A1")));

        Net net = new Net("net");
        BELPin bp = si.getBELPin("A1", "A1");
        si.routeIntraSiteNet(net, bp, bp);
        Assertions.assertEquals("net", DesignTools.resolveNetNameFromSiteWire(si, site.getSiteWireIndex("A1")));
    }

    @Test
    public void testIsNetDrivenByHierPort() {
        String dcpPath = RapidWrightDCP.getString("bnn.dcp");
        Design design = Design.readCheckpoint(dcpPath);

        // These nets contain [A-H](X|_I) sink pins which must be identified
        // by any router lest their corresponding nodes are claimed by other
        // nets (nonHierPortNets below!)
        String[] hierPortNets = new String[]{
                "dmem_mode_V[0]",
                "n_inputs_V[13]",
                "n_inputs_V[1]",
                "n_inputs_V[3]",
                "n_inputs_V[5]",
                "n_inputs_V[7]",
                "n_inputs_V[9]",
        };

        for (String name : hierPortNets) {
            Net net = design.getNet(name);
            Assertions.assertNotNull(net);
            Assertions.assertTrue(DesignTools.isNetDrivenByHierPort(net));
        }

        String[] nonHierPortNets = new String[]{
                "bd_0_i/hls_inst/inst/ap_CS_fsm_state12",
                "bd_0_i/hls_inst/inst/grp_bin_conv_fu_485/zext_ln180_41_fu_4196_p1[3]",
                "bd_0_i/hls_inst/inst/p_0882_0_reg_394_reg[2]",
                "bd_0_i/hls_inst/inst/p_0882_0_reg_394_reg[4]",
                "bd_0_i/hls_inst/inst/zext_ln544_12_cast_fu_1208_p4[6]",
                "bd_0_i/hls_inst/inst/zext_ln879_1_reg_1396",
        };

        for (String name : nonHierPortNets) {
            Net net = design.getNet(name);
            Assertions.assertNotNull(net);
            Assertions.assertFalse(DesignTools.isNetDrivenByHierPort(net));
        }
    }

    @Test
    public void testGetPortInstsFromSitePinInstLutRoutethru() {
        Device device = Device.getDevice("xcvu3p");
        Design design = new Design("design", device.getName());

        Cell ff1 = design.createAndPlaceCell("ff1", Unisim.FDRE, "SLICE_X0Y0/AFF");
        Cell ff2 = design.createAndPlaceCell("ff2", Unisim.FDRE, "SLICE_X0Y0/AFF2");
        SiteInst si = ff1.getSiteInst();
        Net net = design.createNet("net");
        SitePinInst spi = net.createPin("A6", si);
        new EDIFPortInst(ff1.getEDIFCellInst().getPort("D"), null, ff1.getEDIFCellInst());
        new EDIFPortInst(ff2.getEDIFCellInst().getPort("D"), null, ff2.getEDIFCellInst());

        // Routethru LUT to reach both flops
        Assertions.assertTrue(si.routeIntraSiteNet(net, spi.getBELPin(), ff1.getBEL().getPin("D")));
        Assertions.assertTrue(si.routeIntraSiteNet(net, spi.getBELPin(), ff2.getBEL().getPin("D")));

        Assertions.assertEquals("[ff1/D, ff2/D]",
                DesignTools.getPortInstsFromSitePinInst(spi).toString());
    }

    @Test
    public void testGetPortInstsFromSitePinInstUnconnectedLogicalPin() {
        Device device = Device.getDevice("xcvu3p");
        Design design = new Design("design", device.getName());

        Cell ff1 = design.createAndPlaceCell("ff1", Unisim.FDRE, "SLICE_X0Y0/AFF");
        Cell ff2 = design.createAndPlaceCell("ff2", Unisim.FDRE, "SLICE_X0Y0/AFF2");
        SiteInst si = ff1.getSiteInst();
        Net net = design.createNet("net");
        SitePinInst spi = net.createPin("A6", si);
        new EDIFPortInst(ff1.getEDIFCellInst().getPort("D"), null, ff1.getEDIFCellInst());
        // ff2's D is mapped to its BEL pin but has no port instance in the netlist
        Assertions.assertNotNull(ff2.getPhysicalPinMapping("D"));
        Assertions.assertNull(ff2.getEDIFCellInst().getPortInst("D"));

        Assertions.assertTrue(si.routeIntraSiteNet(net, spi.getBELPin(), ff1.getBEL().getPin("D")));
        Assertions.assertTrue(si.routeIntraSiteNet(net, spi.getBELPin(), ff2.getBEL().getPin("D")));

        Assertions.assertEquals("[ff1/D]", DesignTools.getPortInstsFromSitePinInst(spi).toString());
    }

    @Test
    public void testCalculateUtilization() {
        Design design = RapidWrightDCP.loadDCP("bnn.dcp");

        for (Entry<UtilizationType, Integer> e : DesignTools.calculateUtilization(design).entrySet()) {
            switch (e.getKey()) {
            case CLB_LUTS:
                Assertions.assertEquals(3097, e.getValue());
                break;
            case CLB_REGS:
                Assertions.assertEquals(2754, e.getValue());
                break;
            case CARRY8S:
                Assertions.assertEquals(113, e.getValue());
                break;
            case LUTS_AS_LOGIC:
                Assertions.assertEquals(3055, e.getValue());
                break;
            case LUTS_AS_MEMORY:
                Assertions.assertEquals(42, e.getValue());
                break;
            case DSPS:
                Assertions.assertEquals(4, e.getValue());
                break;
            default:
            }
        }

        PBlock pblock = new PBlock(design.getDevice(), "SLICE_X78Y145:SLICE_X80Y149 DSP48E2_X9Y58:DSP48E2_X9Y59");
        for (Entry<UtilizationType, Integer> e : DesignTools.calculateUtilization(design, pblock).entrySet()) {
            switch (e.getKey()) {
            case CLB_LUTS:
                Assertions.assertEquals(13, e.getValue());
                break;
            case CLB_REGS:
                Assertions.assertEquals(30, e.getValue());
                break;
            case CARRY8S:
                Assertions.assertEquals(4, e.getValue());
                break;
            case LUTS_AS_LOGIC:
                Assertions.assertEquals(13, e.getValue());
                break;
            case LUTS_AS_MEMORY:
                Assertions.assertEquals(0, e.getValue());
                break;
            case DSPS:
                Assertions.assertEquals(1, e.getValue());
                break;
            default:
            }
        }
    }

    @ParameterizedTest
    @CsvSource({
            // US+
            Device.AWS_F1+",SLICE_X0Y0/AFF,FDRE,true",
            Device.AWS_F1+",SLICE_X0Y0/AFF2,FDSE,false",
            Device.AWS_F1+",SLICE_X1Y1/HFF,FDPE,true",
            Device.AWS_F1+",SLICE_X1Y1/HFF2,FDCE,false",
            Device.AWS_F1+",SLICE_X0Y0/AFF,LDCE,true",
            Device.AWS_F1+",SLICE_X0Y0/AFF2,LDPE,false",
            Device.AWS_F1+",SLICE_X1Y1/HFF,LDPE,true",
            Device.AWS_F1+",SLICE_X1Y1/HFF2,LDCE,false",
            // US
            Device.KCU105+",SLICE_X0Y0/AFF,FDRE,true",
            Device.KCU105+",SLICE_X0Y0/AFF2,FDSE,false",
            Device.KCU105+",SLICE_X1Y1/HFF,FDPE,true",
            Device.KCU105+",SLICE_X1Y1/HFF2,FDCE,false",
            // Series7
            Device.PYNQ_Z1+",SLICE_X0Y0/AFF,FDRE,true",
            Device.PYNQ_Z1+",SLICE_X0Y0/A5FF,FDSE,false",
            Device.PYNQ_Z1+",SLICE_X1Y1/DFF,FDPE,true",
            Device.PYNQ_Z1+",SLICE_X1Y1/D5FF,FDCE,false",
            // Versal
            "xcvc1902,SLICE_X40Y0/AFF,FDRE,false",
            "xcvc1902,SLICE_X40Y0/DFF2,FDSE,false",
            "xcvc1902,SLICE_X40Y0/EFF,FDPE,false",
            "xcvc1902,SLICE_X40Y0/HFF2,FDCE,false",
            "xcvp1002,SLICE_X40Y0/AFF,FDRE,false",
            "xcvp1002,SLICE_X40Y0/DFF2,FDSE,false",
            "xcvp1002,SLICE_X40Y0/EFF,FDPE,false",
            "xcvp1002,SLICE_X40Y0/HFF2,FDCE,false",
    })
    public void testCreateCeSrRstPinsToVCC(String deviceName, String location, String unisimName, boolean connectSrToGnd) {
        Design design = new Design("test", deviceName);
        Cell c = design.createAndPlaceCell("ff", Unisim.valueOf(unisimName), location);
        SiteInst si = c.getSiteInst();

        BEL bel = c.getBEL();
        BELPin ce = bel.getPin("CE");
        Assertions.assertNull(si.getNetFromSiteWire(ce.getSiteWireName()));

        BELPin sr = bel.getPin("SR");
        Assertions.assertNull(si.getNetFromSiteWire(sr.getSiteWireName()));
        if (connectSrToGnd) {
            Net gnd = design.getGndNet();
            Assertions.assertTrue(si.routeIntraSiteNet(gnd, sr, sr));
        }

        DesignTools.createCeSrRstPinsToVCC(design);

        Series series = design.getDevice().getSeries();
        Map<String, Pair<String, String>> pinMapping = DesignTools.belTypeSitePinNameMapping.get(series);
        Pair<String, String> sitePinNames = pinMapping.get(bel.getName());
        String ceSitePinName = sitePinNames.getFirst();
        String srSitePinName = sitePinNames.getSecond();

        Net vcc = design.getVccNet();
        SitePinInst ceSpi = si.getSitePinInst(ceSitePinName);
        if (series == Series.Series7) {
            // Series7 have {CE,SR}USEDMUX which is used to supply VCC and GND respectively from inside the site
            Assertions.assertNull(ceSpi);
        } else {
            Assertions.assertNotNull(ceSpi);
            Assertions.assertEquals(vcc, ceSpi.getNet());
        }

        SitePinInst srSpi = si.getSitePinInst(srSitePinName);
        if (series == Series.Series7) {
            // Series7 have {CE,SR}USEDMUX which is used to supply VCC and GND respectively from inside the site
            Assertions.assertNull(srSpi);
        } else {
            Assertions.assertNotNull(srSpi);
            Assertions.assertEquals(vcc, srSpi.getNet());
        }
    }

    @Test
    public void testCreateCeSrRstPinsToVCCUnplacedCell() {
        Design design = new Design("test", "xcvu3p");
        Cell placed = design.createAndPlaceCell("ff", Unisim.FDRE, "SLICE_X0Y0/AFF");
        // A flip-flop (and a block RAM) in the design but not placed: nothing to tie, no failure
        Cell unplaced = design.createCell("ff_unplaced", Unisim.FDRE);
        design.createCell("ram_unplaced", Unisim.RAMB36E2);
        Assertions.assertNull(unplaced.getSiteInst());
        Assertions.assertTrue(design.getCells().contains(unplaced));

        DesignTools.createPossiblePinsToStaticNets(design);

        Pair<String, String> sitePinNames = DesignTools.belTypeSitePinNameMapping.get(Series.UltraScalePlus)
                .get(placed.getBEL().getBELType());
        SiteInst si = placed.getSiteInst();
        Assertions.assertEquals(design.getVccNet(), si.getSitePinInst(sitePinNames.getFirst()).getNet());
        Assertions.assertEquals(design.getVccNet(), si.getSitePinInst(sitePinNames.getSecond()).getNet());
    }

    @Test
    public void testCreateCeSrRstPinsToVCCLaguna() {
        Device device = Device.getDevice("xcvu5p");
        Design design = new Design("testDesign", device.getName());
        design.createAndPlaceCell("cell", Unisim.FDRE, "LAGUNA_X7Y341/RX_REG0");

        DesignTools.createCeSrRstPinsToVCC(design);
    }

    @Test
    public void testCalculateUtilization7Series() {
        Device device = Device.getDevice("xc7z020");
        Design design = new Design("testDesign", device.getName());

        design.createAndPlaceCell("ram18_1", Unisim.RAMB18E1, "RAMB18_X1Y17/RAMB18E1");
        design.createAndPlaceCell("ram18_2", Unisim.RAMB18E1, "RAMB18_X2Y21/RAMB18E1");
        design.createAndPlaceCell("ram36_1", Unisim.RAMB36E1, "RAMB36_X1Y7/RAMB36E1");
        // design.createAndPlaceCell("ram36_2", Unisim.RAMB36E1, "RAMB36_X2Y12/RAMBFIFO36E1");

        Map<UtilizationType, Integer> util = DesignTools.calculateUtilization(design);
        Assertions.assertEquals(2, util.get(UtilizationType.RAMB18S));
        Assertions.assertEquals(1, util.get(UtilizationType.RAMB36S_FIFOS));
    }

    @Test
    public void testCalculateUtilizationUltraScale() {
        Design design = new Design("testDesign", Device.KCU105);

        design.createAndPlaceCell("ram18_1", Unisim.RAMB18E2, "RAMB18_X1Y0/RAMB18E2_L");
        design.createAndPlaceCell("ram18_2", Unisim.RAMB18E2, "RAMB18_X1Y1/RAMB18E2_U");
        design.createAndPlaceCell("ram36_1", Unisim.RAMB36E2, "RAMB36_X1Y0/RAMB36E2");

        Map<UtilizationType, Integer> util = DesignTools.calculateUtilization(design);
        Assertions.assertEquals(2, util.get(UtilizationType.RAMB18S));
        Assertions.assertEquals(1, util.get(UtilizationType.RAMB36S_FIFOS));
    }

    @Test
    public void testCalculateUtilizationUltraScalePlus() {
        Design design = new Design("testDesign", Device.AWS_F1);

        design.createAndPlaceCell("ram18_1", Unisim.RAMB18E2, "RAMB18_X1Y0/RAMB18E2_L");
        design.createAndPlaceCell("ram18_2", Unisim.RAMB18E2, "RAMB18_X1Y1/RAMB18E2_U");
        design.createAndPlaceCell("ram36_1", Unisim.RAMB36E2, "RAMB36_X1Y0/RAMB36E2");

        Map<UtilizationType, Integer> util = DesignTools.calculateUtilization(design);
        Assertions.assertEquals(2, util.get(UtilizationType.RAMB18S));
        Assertions.assertEquals(1, util.get(UtilizationType.RAMB36S_FIFOS));
    }

    @Test
    public void testCalculateUtilizationVersal() {
        Device device = Device.getDevice("xcvp1002");
        Design design = new Design("testDesign", device.getName());

        design.createAndPlaceCell("ram18_1", Unisim.RAMB18E5_INT, "RAMB18_X1Y0/RAMB18_L");
        design.createAndPlaceCell("ram18_2", Unisim.RAMB18E5_INT, "RAMB18_X1Y1/RAMB18_U");
        design.createAndPlaceCell("ram36_1", Unisim.RAMB36E5_INT, "RAMB36_X2Y11/RAMB36");

        Map<UtilizationType, Integer> util = DesignTools.calculateUtilization(design);
        Assertions.assertEquals(2, util.get(UtilizationType.RAMB18S));
        Assertions.assertEquals(1, util.get(UtilizationType.RAMB36S_FIFOS));
    }

    @ParameterizedTest
    @CsvSource({
            // US+
            Device.AWS_F1+",RAMB36_X0Y0/RAMB36E2,RAMB36E2,RSTREGBU,",
            Device.AWS_F1+",RAMB36_X0Y0/RAMB36E2,RAMB36E2,RSTREGBL,",
            Device.AWS_F1+",RAMB18_X0Y1/RAMB18E2_U,RAMB18E2,RSTREGBU,RSTREGBL",
            Device.AWS_F1+",RAMB18_X0Y0/RAMB18E2_L,RAMB18E2,RSTREGBL,RSTREGBU",
            // US
            Device.KCU105+",RAMB36_X0Y0/RAMB36E2,RAMB36E2,RSTREGBU_X,",
            Device.KCU105+",RAMB36_X0Y0/RAMB36E2,RAMB36E2,RSTREGBL_X,",
            Device.KCU105+",RAMB18_X0Y1/RAMB18E2_U,RAMB18E2,RSTREGBU_X,RSTREGBL_X",
            Device.KCU105+",RAMB18_X0Y0/RAMB18E2_L,RAMB18E2,RSTREGBL_X,RSTREGBU_X",
    })
    public void testCreateCeSrRstPinsToVccRAMB(String deviceName, String location, String unisimName, String sitePinNameVcc, String sitePinNameNotPresent) {
        Design design = new Design("test", deviceName);
        Cell c = design.createAndPlaceCell("ram", Unisim.valueOf(unisimName), location);

        DesignTools.createCeSrRstPinsToVCC(design);

        SiteInst si = c.getSiteInst();
        SitePinInst spi = si.getSitePinInst(sitePinNameVcc);
        Assertions.assertNotNull(spi);
        Net vcc = design.getVccNet();
        Assertions.assertEquals(vcc, spi.getNet());
        Assertions.assertNotNull(spi.getConnectedNode());

        if (sitePinNameNotPresent != null) {
            spi = si.getSitePinInst(sitePinNameNotPresent);
            Assertions.assertNull(spi);
        }
    }

    @Test
    public void testMakePhysNetNamesConsistentLogicalVccGnd() {
        Design design = RapidWrightDCP.loadDCP("bug701.dcp");

        // Design has no GLOBAL_LOGIC{0,1}
        Assertions.assertNull(design.getNet(Net.VCC_NET));
        Assertions.assertNull(design.getNet(Net.GND_NET));

        DesignTools.makePhysNetNamesConsistent(design);

        // Check those nets were created and all sitewires
        // were switched over correctly
        Net vcc = design.getNet(Net.VCC_NET);
        Assertions.assertNotNull(vcc);
        Assertions.assertEquals(1, vcc.getSiteInsts().size());
        int numSitewires = 0;
        for (SiteInst si : vcc.getSiteInsts()) {
            numSitewires += si.getSiteWiresFromNet(vcc).size();
        }
        Assertions.assertEquals(1, numSitewires);

        Net gnd = design.getNet(Net.GND_NET);
        Assertions.assertNotNull(gnd);
        Assertions.assertEquals(4, gnd.getSiteInsts().size());
        numSitewires = 0;
        for (SiteInst si : gnd.getSiteInsts()) {
            numSitewires += si.getSiteWiresFromNet(gnd).size();
        }
        Assertions.assertEquals(31, numSitewires);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testMakePhysNetNamesConsistentStaticNets(boolean gnd) {
        Design design = new Design("design", Device.AWS_F1);
        Net staticNet = gnd ? design.getGndNet() : design.getVccNet();

        Net anotherStaticNet = design.createNet("anotherStaticNet");
        anotherStaticNet.setType(staticNet.getType());

        Cell cell = design.createAndPlaceCell("cell", Unisim.LUT1, "SLICE_X0Y0/A6LUT");
        SitePinInst spi = anotherStaticNet.connect(cell, "I0");

        Assertions.assertEquals(0, staticNet.getPins().size());
        Assertions.assertEquals(Arrays.asList(spi), anotherStaticNet.getPins());

        DesignTools.makePhysNetNamesConsistent(design);

        Assertions.assertNull(design.getNet(anotherStaticNet.getName()));
        Assertions.assertEquals(Arrays.asList(spi), staticNet.getPins());
    }

    /**
     * A design with a top-level net "a", driven by the LUT "src" into the port "I" of the instance
     * "inst", where it continues as "in_i" into the LUT "inst/sink". The physical net carrying it,
     * named as given, is on the site wires of the output of "src" and of the input of "inst/sink",
     * as when the cells were moved into this hierarchy and the net kept its old name.
     */
    private static Design createDesignWithStaleNetName(String physNetName) {
        Design design = new Design("top", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();
        EDIFCell instType = new EDIFCell(netlist.getWorkLibrary(), "instType");
        instType.createPort("I", EDIFDirection.INPUT, 1);
        EDIFCellInst inst = top.createChildCellInst("inst", instType);

        Cell src = design.createAndPlaceCell(top, "src", Unisim.LUT1, "SLICE_X0Y0/A6LUT");
        Cell sink = design.createAndPlaceCell(instType, "inst/sink", Unisim.LUT1, "SLICE_X1Y0/A6LUT");
        EDIFNet a = top.createNet("a");
        a.createPortInst("O", src.getEDIFCellInst());
        a.createPortInst("I", inst);
        EDIFNet inI = instType.createNet("in_i");
        inI.createPortInst(instType.getPort("I"));
        inI.createPortInst("I0", sink.getEDIFCellInst());

        Net net = new Net(physNetName);
        design.addNet(net);
        routeLogicalPin(src, "O", net);
        routeLogicalPin(sink, "I0", net);
        return design;
    }

    private static BELPin getBELPinOfLogicalPin(Cell cell, String logicalPin) {
        return cell.getBEL().getPin(cell.getPhysicalPinMapping(logicalPin));
    }

    /** Routes a physical net to the site wire of a cell's logical pin, instead of any net there */
    private static void routeLogicalPin(Cell cell, String logicalPin, Net net) {
        BELPin pin = getBELPinOfLogicalPin(cell, logicalPin);
        cell.getSiteInst().unrouteIntraSiteNet(pin, pin);
        Assertions.assertTrue(cell.getSiteInst().routeIntraSiteNet(net, pin, pin));
    }

    private static Net getNetOnLogicalPin(Cell cell, String logicalPin) {
        return cell.getSiteInst().getNetFromSiteWire(getBELPinOfLogicalPin(cell, logicalPin).getSiteWireName());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testMakePhysNetNamesConsistentFromCellPins(boolean fromCellPins) {
        // "old/a" is not a logical net; the cell pins on its site wires are on "a" and its alias "inst/in_i"
        Design design = createDesignWithStaleNetName("old/a");
        Net net = design.getNet("old/a");
        DesignTools.makePhysNetNamesConsistent(design, fromCellPins);
        if (fromCellPins) {
            Assertions.assertSame(net, design.getNet("a"));
            Assertions.assertNull(design.getNet("old/a"));
        } else {
            Assertions.assertSame(net, design.getNet("old/a"));
            Assertions.assertNull(design.getNet("a"));
        }
        Assertions.assertSame(net, getNetOnLogicalPin(design.getCell("src"), "O"));
        Assertions.assertSame(net, getNetOnLogicalPin(design.getCell("inst/sink"), "I0"));
    }

    @Test
    public void testMakePhysNetNamesConsistentFromCellPinsMerge() {
        // The input side carries a stale name, and the parent already has its own physical net
        Design design = createDesignWithStaleNetName("a");
        Net stale = new Net("old/in_i");
        design.addNet(stale);
        Cell sink = design.getCell("inst/sink");
        routeLogicalPin(sink, "I0", stale);
        // Its routing and its BEL attributes go with it
        PIP pip = design.getDevice().getTile("INT_X0Y0").getPIPs().get(0);
        stale.addPIP(pip);
        SiteInst si = sink.getSiteInst();
        design.addBELAttr(stale, si.getSite(), si.getSiteTypeEnum(), sink.getBEL(), "ATTR", "VALUE");
        BELAttr attr = design.getBELAttrs().get(si.getSite()).getBELAttribute(sink.getBEL(), "ATTR");

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertNull(design.getNet("old/in_i"));
        Assertions.assertSame(design.getNet("a"), getNetOnLogicalPin(sink, "I0"));
        Assertions.assertEquals(Arrays.asList(pip), design.getNet("a").getPIPs());
        Assertions.assertSame(design.getNet("a"), attr.getNet());
    }

    @Test
    public void testMakePhysNetNamesConsistentFromCellPinsAliasWithSource() {
        // "a" has no physical net yet. The stale "old/a" and the alias "inst/in_i" each have a source:
        // the alias takes the parent's name first, so "old/a" is left alone rather than giving "a" two
        Design design = createDesignWithStaleNetName("old/a");
        Net stale = design.getNet("old/a");
        Cell src = design.getCell("src");
        stale.createPin("A_O", src.getSiteInst());
        Cell other = design.createAndPlaceCell(design.getTopEDIFCell(), "other", Unisim.LUT1,
                "SLICE_X2Y0/A6LUT");
        Net alias = new Net("inst/in_i");
        design.addNet(alias);
        SitePinInst aliasSource = alias.createPin("A_O", other.getSiteInst());

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertSame(alias, design.getNet("a"));
        Assertions.assertSame(aliasSource, alias.getSource());
        Assertions.assertNull(alias.getAlternateSource());
        Assertions.assertSame(stale, design.getNet("old/a"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testMakePhysNetNamesConsistentFromCellPinsDisagree(boolean constants) {
        // A stale net on the inputs of a LUT that are on two different parents (the signals "a" and
        // "b", or GND and VCC) cannot be named after either, so it is left as it is
        Design design = new Design("top", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();
        Cell lut = design.createAndPlaceCell(top, "lut", Unisim.LUT2, "SLICE_X0Y0/A6LUT");
        if (constants) {
            EDIFTools.getStaticNet(NetType.GND, top, netlist).createPortInst("I0", lut.getEDIFCellInst());
            EDIFTools.getStaticNet(NetType.VCC, top, netlist).createPortInst("I1", lut.getEDIFCellInst());
        } else {
            for (String name : new String[] {"a", "b"}) {
                Cell src = design.createAndPlaceCell(top, "src_" + name, Unisim.LUT1,
                        "SLICE_X1Y0/" + (name.equals("a") ? "A6LUT" : "B6LUT"));
                EDIFNet n = top.createNet(name);
                n.createPortInst("O", src.getEDIFCellInst());
                n.createPortInst(name.equals("a") ? "I0" : "I1", lut.getEDIFCellInst());
            }
        }
        Net net = new Net("old/x");
        design.addNet(net);
        routeLogicalPin(lut, "I0", net);
        routeLogicalPin(lut, "I1", net);
        PIP pip = design.getDevice().getTile("INT_X0Y0").getPIPs().get(0);
        net.addPIP(pip);

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertSame(net, design.getNet("old/x"));
        Assertions.assertSame(net, getNetOnLogicalPin(lut, "I0"));
        Assertions.assertSame(net, getNetOnLogicalPin(lut, "I1"));
        Assertions.assertEquals(Arrays.asList(pip), net.getPIPs());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testMakePhysNetNamesConsistentFromCellPinsConstant(boolean twoConstantNets) {
        // LUT inputs tied to logical GND (two GND nets with their own GND cells, if asked), on a signal
        // net named after a constant net that no longer exists
        Design design = new Design("top", "xcvu3p");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = design.getTopEDIFCell();
        Cell lut = design.createAndPlaceCell(top, "lut", Unisim.LUT2, "SLICE_X0Y0/A6LUT");
        EDIFNet gnd = EDIFTools.getStaticNet(NetType.GND, top, netlist);
        gnd.createPortInst("I0", lut.getEDIFCellInst());
        if (twoConstantNets) {
            EDIFCellInst gnd2 = top.createChildCellInst("GND_2", top.getCellInst("GND").getCellType());
            EDIFNet const2 = top.createNet("const_GND_2");
            const2.createPortInst("G", gnd2);
            const2.createPortInst("I1", lut.getEDIFCellInst());
        } else {
            gnd.createPortInst("I1", lut.getEDIFCellInst());
        }
        Net net = new Net("old/ZERO");
        design.addNet(net);
        routeLogicalPin(lut, "I0", net);
        routeLogicalPin(lut, "I1", net);

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertNull(design.getNet("old/ZERO"));
        Assertions.assertSame(design.getGndNet(), getNetOnLogicalPin(lut, "I0"));
        Assertions.assertSame(design.getGndNet(), getNetOnLogicalPin(lut, "I1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bb/inner", "src/O"})
    public void testMakePhysNetNamesConsistentFromCellPinsInsideLeafCell(String physNetName) {
        // A name inside a black box ("bb") or a primitive ("src"): Vivado
        // resolves it inside the cell, which the netlist cannot, so it is left alone
        Design design = createDesignWithStaleNetName("a");
        EDIFCell top = design.getTopEDIFCell();
        EDIFCell bbType = new EDIFCell(top.getLibrary(), "bbType");
        bbType.createPort("O", EDIFDirection.OUTPUT, 1);
        top.createChildCellInst("bb", bbType);
        Net net = new Net(physNetName);
        design.addNet(net);
        Cell sink = design.getCell("inst/sink");
        routeLogicalPin(sink, "I0", net);

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertSame(net, design.getNet(physNetName));
        Assertions.assertSame(net, getNetOnLogicalPin(sink, "I0"));
    }

    @Test
    public void testMakePhysNetNamesConsistentFromCellPinsNoEvidence() {
        // A net on no cell pin gives nothing to go by, so is left alone
        Design design = createDesignWithStaleNetName("a");
        Net unknown = new Net("old/unknown");
        design.addNet(unknown);
        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertSame(unknown, design.getNet("old/unknown"));
    }

    @Test
    public void testMakePhysNetNamesConsistentFromCellPinsTwoSources() {
        // The parent's physical net and the stale net each have a source pin
        Design design = createDesignWithStaleNetName("a");
        Net a = design.getNet("a");
        a.createPin("A_O", design.getCell("src").getSiteInst());
        Net stale = new Net("old/in_i");
        design.addNet(stale);
        stale.createPin("A_O", design.createSiteInst("SLICE_X2Y0"));
        Cell sink = design.getCell("inst/sink");
        routeLogicalPin(sink, "I0", stale);
        Assertions.assertNotNull(a.getSource());
        Assertions.assertNotNull(stale.getSource());

        DesignTools.makePhysNetNamesConsistent(design, true);
        Assertions.assertSame(stale, design.getNet("old/in_i"));
        Assertions.assertSame(stale, getNetOnLogicalPin(sink, "I0"));
    }

    @Test
    public void testPlaceCell() {
        //test a design that already contains a Carry4 cell
        Design d0 = RapidWrightDCP.loadDCP("bug709.dcp");
        //test a blank design
        Design d1 = new Design("blankDesign", d0.getPartName());

        Design designs[] = {d0, d1};

        for(Design d : designs) {
            // Test placing a cell created from a Unisim
            Cell c0 = d.createCell("cell0", Unisim.CARRY4);
            // Test placing a cell created from a EDIFCELL reference
            EDIFCell ec = Design.getUnisimCell(Unisim.CARRY4);
            Cell c1 = d.createCell("cell1", ec);

            Cell cells[] = {c0, c1};

            for(Cell c : cells) {
                DesignTools.placeCell(c, d);
                Assertions.assertFalse(c.getUsedPhysicalPins().isEmpty());
                Assertions.assertNotNull(c.getBEL());
                Assertions.assertNotNull(c.getSiteInst());
            }
        }
    }

    @Test
    public void testUnrouteCellPinSiteRouting() {
        Design design = new Design("test", Device.KCU105);

        // Test internal routing removal - no sitepips
        Cell lut0 = design.createAndPlaceCell("lut0", Unisim.LUT5, "SLICE_X0Y0/C6LUT");
        Cell f7mux0 = design.createAndPlaceCell("f7mux0", Unisim.MUXF7, "SLICE_X0Y0/F7MUX_CD");
        SiteInst si0 = lut0.getSiteInst();
        Net net0 = design.createNet("O");
        net0.connect(lut0, "O");
        net0.getLogicalNet().createPortInst("I1", f7mux0);
        si0.routeIntraSiteNet(net0, lut0.getBEL().getPin("O6"), f7mux0.getBEL().getPin("1"));
        Assertions.assertEquals(net0, si0.getNetFromSiteWire("C_O"));

        DesignTools.unrouteCellPinSiteRouting(lut0, "O");
        Assertions.assertNull(si0.getNetFromSiteWire("C_O"));

        DesignTools.unrouteCellPinSiteRouting(f7mux0, "I1");
        Assertions.assertNull(si0.getNetFromSiteWire("C_O"));

        // Test internal routing removal - with sitepips
        Cell lut1 = design.createAndPlaceCell("lut1", Unisim.LUT6, "SLICE_X0Y1/B6LUT");
        Cell ff1 = design.createAndPlaceCell("ff1", Unisim.FDRE, "SLICE_X0Y1/BFF");
        SiteInst si1 = lut1.getSiteInst();
        Net net1 = design.createNet("O1");
        net1.connect(lut1, "O");
        net1.connect(ff1, "D");
        si1.routeIntraSiteNet(net1, lut1.getBEL().getPin("O6"), ff1.getBEL().getPin("D"));
        Assertions.assertEquals(net1, si1.getNetFromSiteWire("B_O"));
        Assertions.assertEquals(net1, si1.getNetFromSiteWire("FFMUXB1_OUT1"));
        Assertions.assertEquals("D6", si1.getUsedSitePIP("FFMUXB1").getInputPinName());

        DesignTools.unrouteCellPinSiteRouting(lut1, "O");
        Assertions.assertNull(si1.getNetFromSiteWire("B_O"));
        Assertions.assertNull(si1.getNetFromSiteWire("FFMUXB1_OUT1"));
        Assertions.assertNull(si1.getUsedSitePIP("FFMUXB1"));

        DesignTools.unrouteCellPinSiteRouting(f7mux0, "I1");
        Assertions.assertNull(si1.getNetFromSiteWire("B_O"));
        Assertions.assertNull(si1.getNetFromSiteWire("FFMUXB2_OUT2"));
        Assertions.assertNull(si1.getUsedSitePIP("FFMUXB2"));

        // Test internal routing removal - routethru
        Cell carry2 = design.createAndPlaceCell("carry2", Unisim.CARRY8, "SLICE_X0Y2/CARRY8");
        SiteInst si2 = carry2.getSiteInst();
        Net net2 = design.createNet("some_source");
        net2.getLogicalNet().createPortInst("DI[0]", carry2);
        si2.routeIntraSiteNet(net2, si2.getBELPin("A2", "A2"), carry2.getBEL().getPin("DI0"));
        net2.createPin("A2", si2);

        Assertions.assertTrue(si2.getCell("A5LUT").isRoutethru());
        Assertions.assertEquals(net2, si2.getNetFromSiteWire("A2"));
        Assertions.assertEquals(net2, si2.getNetFromSiteWire("A5LUT_O5"));

        DesignTools.unrouteCellPinSiteRouting(carry2, "DI[0]");

        Assertions.assertNull(si2.getCell("A5LUT"));
        Assertions.assertNull(si2.getNetFromSiteWire("A2"));
        Assertions.assertNull(si2.getNetFromSiteWire("A5LUT_O5"));

        // Test internal routing removal - routethru with fanout
        Cell carry3 = design.createAndPlaceCell("carry3", Unisim.CARRY8, "SLICE_X0Y3/CARRY8");
        Cell lut3 = design.createAndPlaceCell("lut3", Unisim.LUT6, "SLICE_X0Y3/A6LUT");
        lut3.addPinMapping("A2", "I2");
        SiteInst si3 = carry3.getSiteInst();
        Net net3 = design.createNet("some_source2");
        net3.getLogicalNet().createPortInst("DI[0]", carry3);
        si3.routeIntraSiteNet(net3, si3.getBELPin("A2", "A2"), carry3.getBEL().getPin("DI0"));
        net3.connect(lut3, "I2");

        Assertions.assertEquals(net3, si3.getSitePinInst("A2").getNet());
        Assertions.assertTrue(si3.getCell("A5LUT").isRoutethru());
        Assertions.assertEquals(net3, si3.getNetFromSiteWire("A2"));
        Assertions.assertEquals(net3, si3.getNetFromSiteWire("A5LUT_O5"));

        DesignTools.unrouteCellPinSiteRouting(carry3, "DI[0]");

        Assertions.assertNull(si3.getCell("A5LUT"));
        Assertions.assertEquals(net3, si3.getNetFromSiteWire("A2"));
        Assertions.assertNull(si3.getNetFromSiteWire("A5LUT_O5"));

        // Test internal routing removal - fanout
        Cell carry4 = design.createAndPlaceCell("carry4", Unisim.CARRY8, "SLICE_X0Y4/CARRY8");
        Cell lut4 = design.createAndPlaceCell("lut4", Unisim.LUT6, "SLICE_X0Y4/B6LUT");
        Cell ff4 = design.createAndPlaceCell("ff4", Unisim.FDRE, "SLICE_X0Y4/BFF");
        SiteInst si4 = lut4.getSiteInst();
        Net net4 = design.createNet("O4");
        net4.connect(lut4, "O");
        net4.connect(ff4, "D");
        carry4.addPinMapping("S1", "S[1]");
        net4.getLogicalNet().createPortInst("S[1]", carry4);

        si4.routeIntraSiteNet(net4, lut4.getBEL().getPin("O6"), ff4.getBEL().getPin("D"));

        Assertions.assertEquals(net4, si4.getNetFromSiteWire("B_O"));
        Assertions.assertEquals(net4, si4.getNetFromSiteWire("FFMUXB1_OUT1"));
        Assertions.assertEquals("D6", si4.getUsedSitePIP("FFMUXB1").getInputPinName());

        DesignTools.unrouteCellPinSiteRouting(ff4, "D");

        Assertions.assertNull(si4.getNetFromSiteWire("FFMUXB1_OUT1"));
        Assertions.assertNull(si4.getUsedSitePIP("FFMUXB1"));
        Assertions.assertEquals(net4, si4.getNetFromSiteWire("B_O"));

        DesignTools.unrouteCellPinSiteRouting(carry4, "S[1]");

        Assertions.assertNull(si4.getNetFromSiteWire("FFMUXB1_OUT1"));
        Assertions.assertNull(si4.getUsedSitePIP("FFMUXB1"));
        Assertions.assertNull(si4.getNetFromSiteWire("B_O"));

        // Test false connection when logical pin is not connected
        Cell carry5 = design.createAndPlaceCell("carry5", Unisim.CARRY8, "SLICE_X0Y5/CARRY8");
        Cell lut5 = design.createAndPlaceCell("lut5", Unisim.LUT1, "SLICE_X0Y5/D6LUT");
        Net net5 = design.createNet("lut5_output");
        net5.connect(lut5, "O");

        Assertions.assertEquals(net5, carry5.getSiteInst().getNetFromSiteWire("D_O"));
        List<SitePinInst> pinsToRemove = DesignTools.unrouteCellPinSiteRouting(carry5, "S[3]");
        Assertions.assertEquals(0, pinsToRemove.size());
    }

    @Test
    public void testUpdatePinsIsRouted() {
        String dcpPath = RapidWrightDCP.getString("picoblaze_ooc_X10Y235.dcp");
        Design design = Design.readCheckpoint(dcpPath);

        for (Net net : design.getNets()) {
            for (SitePinInst spi : net.getPins()) {
                Assertions.assertFalse(spi.isRouted());
            }
            DesignTools.updatePinsIsRouted(net);
            for (SitePinInst spi : net.getPins()) {
                Assertions.assertTrue(spi.isOutPin() || spi.isRouted());
            }
        }
    }

    @Test
    public void testUpdatePinsIsRoutedLoop() {
        Design design = new Design("top", "xcvu3p");

        Net net = design.createNet("net");
        SiteInst si = design.createSiteInst("SLICE_X13Y235");
        net.createPin("A_O", si);
        SitePinInst sinkSpi = net.createPin("AX", si);

        String nodesPath =
                // find_routing_path -from [get_site_pins SLICE_X13Y235/A_O] -to [get_site_pins SLICE_X13Y235/AX]
                "CLEM_X9Y235/CLE_CLE_M_SITE_0_A_O INT_X9Y235/INODE_W_1_FT1 INT_X9Y235/BOUNCE_W_0_FT1 " +
                // find_routing_path -from [get_site_pins SLICE_X13Y235/AX] -to [get_nodes INT_X9Y235/INODE_E_1_FT1]
                "INT_X9Y235/BOUNCE_W_0_FT1 INT_X9Y234/INT_NODE_IMUX_55_INT_OUT1 INT_X9Y234/BYPASS_W10 INT_X9Y234/INT_NODE_IMUX_40_INT_OUT0 INT_X9Y234/BYPASS_W9 INT_X9Y234/INODE_W_54_FT0 INT_X9Y235/BYPASS_W1 INT_X9Y235/INT_NODE_IMUX_39_INT_OUT1 INT_X9Y235/BYPASS_W4 INT_X9Y235/INODE_W_1_FT1";
                // ^^^^^^^^^^^^^^^^^^^^^^^^^ duplicate (will get skipped below)

        Device device = design.getDevice();
        List<Node> nodes = Arrays.stream(nodesPath.split(" ")).map(device::getNode).collect(Collectors.toList());
        Node startNode = nodes.get(0);
        for (Node endNode : nodes.subList(1, nodes.size())) {
            if (!startNode.equals(endNode)) {
                PIP pip = PIP.getArbitraryPIP(startNode, endNode);
                net.addPIP(pip);
            } else {
                // Skip duplicated nodes
            }
            startNode = endNode;
        }

        int numUnroutedPins = DesignTools.updatePinsIsRouted(net);
        Assertions.assertEquals(0, numUnroutedPins);
        Assertions.assertTrue(sinkSpi.isRouted());
    }

    @Test
    public void testGetConnectionPIPsBiDir() {
        Design design = new Design("cw305_top", "xc7a100tftg256-2");
        Device device = design.getDevice();

        Net net = com.xilinx.rapidwright.util.CodeGenerator.createTestNet(design, "net", new String[] {
                "CLBLM_L_X26Y155/CLBLM_L.CLBLM_L_BQ->CLBLM_LOGIC_OUTS1", "INT_L_X26Y155/INT_L.LOGIC_OUTS_L1->>IMUX_L11",
                "CLBLM_L_X26Y155/CLBLM_L.CLBLM_IMUX11->CLBLM_M_A4", "INT_L_X26Y155/INT_L.LOGIC_OUTS_L1->>IMUX_L27",
                "CLBLM_L_X26Y155/CLBLM_L.CLBLM_IMUX27->CLBLM_M_B4", "INT_L_X26Y155/INT_L.LOGIC_OUTS_L1->>SR1BEG2",
                "INT_L_X26Y154/INT_L.SR1END2->>ER1BEG3", "INT_R_X27Y154/INT_R.ER1END3->>LH0",
                "INT_R_X15Y154/INT_R.LV0<<->>LH12", "INT_R_X15Y172/INT_R.LV18->>NE6BEG3",
                "INT_R_X17Y176/INT_R.NE6END3->>SL1BEG3", "INT_R_X17Y175/INT_R.SL1END3->>IMUX22",
                "CLBLL_R_X17Y175/CLBLL_R.CLBLL_IMUX22->CLBLL_LL_C3", "INT_L_X26Y155/INT_L.LOGIC_OUTS_L1->>NN6BEG1",
                "INT_L_X26Y161/INT_L.NN6END1->>NW6BEG1", "INT_L_X24Y165/INT_L.NW6END1->>NW6BEG1",
                "INT_L_X22Y169/INT_L.NW6END1->>NW6BEG1", "INT_L_X20Y173/INT_L.NW6END1->>WW2BEG0",
                "INT_L_X18Y173/INT_L.WW2END0->>NW2BEG1", "INT_R_X17Y174/INT_R.NW2END1->>IMUX42",
                "CLBLL_R_X17Y174/CLBLL_R.CLBLL_IMUX42->CLBLL_L_D6", "INT_L_X18Y173/INT_L.WW2END0->>WR1BEG2",
                "INT_R_X17Y173/INT_R.WR1END2->>IMUX13", "CLBLL_R_X17Y173/CLBLL_R.CLBLL_IMUX13->CLBLL_L_B6",
                "INT_R_X17Y173/INT_R.WR1END2->>NW2BEG2", "INT_L_X16Y174/INT_L.NW2END2->>NL1BEG1",
                "INT_L_X16Y175/INT_L.NL1END1->>IMUX_L26", "CLBLL_L_X16Y175/CLBLL_L.CLBLL_IMUX26->CLBLL_L_B4",
                "INT_L_X16Y174/INT_L.NW2END2->>IMUX_L20", "CLBLL_L_X16Y174/CLBLL_L.CLBLL_IMUX20->CLBLL_L_C2",
                "INT_L_X20Y173/INT_L.NW6END1->>NW2BEG1", "INT_R_X19Y174/INT_R.NW2END1->>FAN_ALT2",
                "INT_R_X19Y174/INT_R.FAN_ALT2->>FAN_BOUNCE2", "INT_R_X19Y174/INT_R.FAN_BOUNCE2->>IMUX0",
                "CLBLL_R_X19Y174/CLBLL_R.CLBLL_IMUX0->CLBLL_L_A3", "INT_R_X19Y174/INT_R.NW2END1->>IMUX33",
                "CLBLL_R_X19Y174/CLBLL_R.CLBLL_IMUX33->CLBLL_L_C1", "INT_R_X19Y174/INT_R.NW2END1->>IMUX41",
                "CLBLL_R_X19Y174/CLBLL_R.CLBLL_IMUX41->CLBLL_L_D1" });
        SiteInst si1 = design.createSiteInst(device.getSite("SLICE_X43Y155"));
        net.createPin("BQ", si1);
        SiteInst si2 = design.createSiteInst(device.getSite("SLICE_X26Y175"));
        net.createPin("C3", si2);

        List<PIP> pips = DesignTools.getConnectionPIPs(si2.getSitePinInst("C3"));
        Assertions.assertNotNull(pips);
        Assertions.assertEquals(9, pips.size());
    }

    @Test
    public void testGetConnectedCells() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X15Y238");
        {
            SitePinInst spi = si.getSitePinInst("E3");
            Assertions.assertEquals("[processor/data_path_loop[4].arith_logical_lut/LUT5(BEL: E5LUT), processor/data_path_loop[4].arith_logical_lut/LUT6(BEL: E6LUT)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("E6");
            Assertions.assertEquals("[processor/data_path_loop[4].arith_logical_lut/LUT6(BEL: E6LUT)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("D_I");
            Assertions.assertEquals("[output_port_z_reg[4](BEL: DFF2)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("CKEN2");
            Assertions.assertEquals("[output_port_z_reg[4](BEL: DFF2)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            DesignTools.createMissingSitePinInsts(design, design.getNet("clk"));
            SitePinInst spi = si.getSitePinInst("CLK2");
            Assertions.assertEquals("[output_port_z_reg[0](BEL: HFF2), output_port_z_reg[1](BEL: GFF2), output_port_z_reg[2](BEL: FFF2), " +
                    "processor/data_path_loop[4].arith_logical_flop(BEL: EFF), processor/data_path_loop[5].arith_logical_flop(BEL: FFF), " +
                    "processor/data_path_loop[6].arith_logical_flop(BEL: GFF), processor/data_path_loop[7].arith_logical_flop(BEL: HFF)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }

        si = design.getSiteInstFromSiteName("SLICE_X15Y239");
        // Only D5LUT is present
        {
            // Connected to VCC
            SitePinInst spi = si.getSitePinInst("D6");
            Assertions.assertEquals("[]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("D5");
            Assertions.assertEquals("[processor/output_port_z[7]_i_1(BEL: D5LUT)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
    }

    @Test
    public void testGetConnectedBELPins() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X15Y238");
        {
            SitePinInst spi = si.getSitePinInst("E3");
            Assertions.assertEquals("[E5LUT.A3, E6LUT.A3]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("E6");
            Assertions.assertEquals("[E6LUT.A6]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("D_I");
            Assertions.assertEquals("[DFF2.D]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("CKEN2");
            Assertions.assertEquals("[DFF2.CE]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            DesignTools.createMissingSitePinInsts(design, design.getNet("clk"));
            SitePinInst spi = si.getSitePinInst("CLK2");
            Assertions.assertNull(si.getCell("EFF2"));
            Assertions.assertEquals("[EFF.CLK, FFF.CLK, FFF2.CLK, GFF.CLK, GFF2.CLK, HFF.CLK, HFF2.CLK]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
    }

    @Test
    public void testGetConnectedCellsVersal() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X140Y3");
        {
            SitePinInst spi = si.getSitePinInst("F6");
            Assertions.assertEquals("[processor/address_loop[5].upper_pc.high_int_vector.pc_lut(BEL: F6LUT)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("D3");
            Assertions.assertEquals("[processor/init_zero_muxcy_CARRY4_CARRY8_LUT6CY_3/LUTCY1_INST(BEL: D5LUT), processor/init_zero_muxcy_CARRY4_CARRY8_LUT6CY_3/LUTCY2_INST(BEL: D6LUT)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("EX");
            Assertions.assertEquals("[processor/carry_flag_flop(BEL: EFF)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("CKEN2");
            Assertions.assertEquals("[processor/zero_flag_flop(BEL: DFF2)]",
                    DesignTools.getConnectedCells(spi).stream().map(Cell::toString).sorted().collect(Collectors.toList()).toString());
        }
        // This design has no intra-site routing for CLK so this test
        // does not check for connected cells as done in other tests
    }

    @Test
    public void testGetConnectedBELPinsVersal() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        SiteInst si = design.getSiteInstFromSiteName("SLICE_X140Y3");
        {
            SitePinInst spi = si.getSitePinInst("F6");
            Assertions.assertEquals("[F6LUT.A6]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("D3");
            Assertions.assertEquals("[D5LUT.A3, D6LUT.A3]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("EX");
            Assertions.assertEquals("[EFF.D]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        {
            SitePinInst spi = si.getSitePinInst("CKEN2");
            Assertions.assertEquals("[DFF2.CE]",
                    DesignTools.getConnectedBELPins(spi).stream().map(BELPin::toString).sorted().collect(Collectors.toList()).toString());
        }
        // This design has no intra-site routing for CLK so this test
        // does not check for connected cells as done in other tests
    }

    @ParameterizedTest
    @CsvSource({
            // Cell pin placed onto a D6LUT/O6 -- its net does exit the site
            "processor/address_loop[8].output_data.pc_vector_mux_lut/LUT6/O,D_O",
            // Cell pin placed onto a D5LUT/O5 -- its net does exit the site
            "processor/address_loop[8].output_data.pc_vector_mux_lut/LUT5/O,DMUX",

            // Cell pin placed onto a E6LUT/O6 -- its net does not exit the site
            // but can if it wishes to
            "processor/stack_loop[4].upper_stack.stack_pointer_lut/LUT6/O,E_O",

            // Cell pin placed onto a D5LUT/O5 -- its net does not exit the site
            "processor/stack_loop[3].upper_stack.stack_pointer_lut/LUT5/O,null",
            // Cell pin placed onto a E5LUT/O5 -- its net does not exit the site
            "processor/stack_loop[4].upper_stack.stack_pointer_lut/LUT5/O,null",

    })
    void testGetRoutedSitePin(String hierPortInstName, String expected) {
        Design d = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist netlist = d.getNetlist();
        EDIFHierPortInst ehpi = netlist.getHierPortInstFromName(hierPortInstName);
        Cell cell = ehpi.getPhysicalCell(d);
        Net net = d.getNet(ehpi.getHierarchicalNetName());
        String sitePinName = DesignTools.getRoutedSitePin(cell, net, ehpi.getPortInst().getName());
        Assertions.assertEquals(expected, sitePinName == null ? "null" : sitePinName);
    }

    @Test
    public void testUnrouteCellPinSiteRoutingBRAMClkPins() {
        Design d = RapidWrightDCP.loadDCP("microblazeAndILA_3pblocks.dcp");
        Cell c = d.getCell(
                "base_mb_i/microblaze_0_local_memory/lmb_bram/U0/inst_blk_mem_gen/gnbram.gnative_mem_map_bmg.native_mem_map_blk_mem_gen/valid.cstr/ramloop[5].ram.r/prim_noinit.ram/DEVICE_8SERIES.WITH_BMM_INFO.TRUE_DP.SIMPLE_PRIM36.SERIES8_TDP_SP36_NO_ECC_ATTR.ram");

        List<SitePinInst> unrouted = DesignTools.unrouteCellPinSiteRouting(c, "CLKARDCLK");
        Assertions.assertEquals(2, unrouted.size());
        for (SitePinInst p : unrouted) {
            Assertions.assertTrue(p.getName().equals("CLKAU_X") || p.getName().equals("CLKAL_X"));
        }
    }

    @ParameterizedTest
    @CsvSource({
            // Versal
            "xcvp1202,SLICE_X64Y105,AND2B1L",
            "xcvp1202,SLICE_X64Y105,OR2L",

            // US+
            "xcvu3p,SLICE_X0Y0,AND2B1L",
            "xcvu3p,SLICE_X0Y0,OR2L"
    })
    public void testCreateCeClkOfRoutethruFFToVCC(String deviceName, String siteName, String unisimName) {
        Design design = new Design("testCreateCeClkOfRoutethruFFToVCC", deviceName);
        Cell cell = design.createAndPlaceCell("ff", Unisim.valueOf(unisimName), siteName + "/AFF");

        Assertions.assertTrue(design.getNets().isEmpty());

        DesignTools.createCeClkOfRoutethruFFToVCC(design);

        SiteInst si = cell.getSiteInst();
        SitePinInst ceSpi = si.getSitePinInst("CKEN1");
        Assertions.assertTrue(ceSpi.getNet().isVCCNet());

        boolean isVersal = design.getSeries() == Series.Versal;
        SitePinInst clkSpi = si.getSitePinInst(isVersal ? "CLK" : "CLK1");
        Assertions.assertTrue(clkSpi.getNet().isVCCNet());
        if (isVersal) {
            Assertions.assertTrue(si.getNetFromSiteWire("FF_CLK_MOD_CLK_OUT").isGNDNet());
        }
    }

    /**
     * Two flip-flop-site gates in one Versal SLICE: routing the CE of the first one through the
     * CE IMR adds a routethru cell to the site, which must not break the iteration over its cells.
     */
    @Test
    public void testCreateCeClkOfRoutethruFFToVCCTwoCellsInSite() {
        Design design = new Design("testCreateCeClkOfRoutethruFFToVCCTwoCellsInSite", "xcvp1202");
        Cell and = design.createAndPlaceCell("and", Unisim.AND2B1L, "SLICE_X64Y105/AFF");
        Cell or = design.createAndPlaceCell("or", Unisim.OR2L, "SLICE_X64Y105/BFF");

        DesignTools.createCeClkOfRoutethruFFToVCC(design);

        SiteInst si = and.getSiteInst();
        Assertions.assertSame(si, or.getSiteInst());
        Assertions.assertTrue(si.getSitePinInst("CKEN1").getNet().isVCCNet());
        Assertions.assertTrue(si.getSitePinInst("CLK").getNet().isVCCNet());
        Assertions.assertTrue(si.getNetFromSiteWire("FF_CLK_MOD_CLK_OUT").isGNDNet());
    }

    @Test
    public void testFullyUnplaceCell() {
        Design d = RapidWrightDCP.loadDCP("microblazeAndILA_3pblocks.dcp");

        // Placed on a B5LUT where the B6LUT is unoccupied
        Cell c = d.getCell("base_mb_i/mdm_1/U0/MDM_Core_I1/JTAG_CONTROL_I/Use_Serial_Unified_Completion.count[2]_i_1");
        
        // Manufacturing a scenario where the A6 input pin is not there, seen in another design
        SiteInst si = c.getSiteInst();
        SitePinInst spi = si.getSitePinInst("B6");
        Assertions.assertTrue(spi.getNet().isVCCNet());
        spi.getNet().removePin(spi, true);
        si.removePin(spi);
        
        DesignTools.fullyUnplaceCell(c, null);
        
        Assertions.assertFalse(c.isPlaced());
        Assertions.assertNull(c.getBEL());
    }

    @Test
    public void testFullyUnplaceCellDrivingCellInSite() {
        // A LUT driving a flip-flop in its site through the site routing: unplacing the LUT removes
        // its site routing to the flip-flop too (else Vivado places the LUT there again)
        Design d = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        Cell lut = null;
        BELPin ffD = null;
        for (Cell c : d.getCells()) {
            if (!c.isPlaced() || c.isRoutethru() || !c.getBEL().isLUT() || !c.getBELName().endsWith("6LUT")) {
                continue;
            }
            SiteInst si = c.getSiteInst();
            BELPin o6 = c.getBEL().getPin("O6");
            Net net = si.getNetFromSiteWire(o6.getSiteWireName());
            if (net == null) {
                continue;
            }
            for (BELPin p : si.getSiteWirePins(o6.getSiteWireName())) {
                SitePIP pip = p.getBEL().getBELClass() == BELClass.RBEL ? si.getUsedSitePIP(p) : null;
                if (pip == null) {
                    continue;
                }
                for (BELPin q : si.getSiteWirePins(pip.getOutputPin().getSiteWireName())) {
                    if (q.getBEL().isFF() && q.getName().equals("D") && si.getCell(q.getBEL()) != null) {
                        lut = c;
                        ffD = q;
                    }
                }
            }
            if (lut != null) {
                break;
            }
        }
        Assertions.assertNotNull(lut);
        SiteInst si = lut.getSiteInst();
        String o6Wire = lut.getBEL().getPin("O6").getSiteWireName();

        DesignTools.fullyUnplaceCell(lut, null);

        Assertions.assertFalse(lut.isPlaced());
        Assertions.assertNull(si.getNetFromSiteWire(o6Wire));
        Assertions.assertNull(si.getNetFromSiteWire(ffD.getSiteWireName()));
    }

    @Test
    public void testFullyUnplaceCellDrivingCellInSiteThroughRoutethru() {
        // A LUT driving a MUXF8 in its site through a routethru of the F7 mux, and a site pin:
        // unplacing the LUT removes its site routing up to the MUXF8, the routethru and the site pin
        Design d = new Design("testFullyUnplaceCellDrivingCellInSiteThroughRoutethru", Device.KCU105);
        Cell muxf8 = d.createAndPlaceCell("muxf8", Unisim.MUXF8, "SLICE_X32Y73/F8MUX_TOP");
        Cell lut = d.createAndPlaceCell("lut", Unisim.LUT1, "SLICE_X32Y73/E6LUT");
        SiteInst si = lut.getSiteInst();
        Net net = d.createNet("lut_out");
        net.getLogicalNet().createPortInst("O", lut.getEDIFCellInst());
        net.getLogicalNet().createPortInst("I1", muxf8.getEDIFCellInst());
        Assertions.assertTrue(si.routeIntraSiteNet(net, lut.getBEL().getPin("O6"), si.getBELPin("F8MUX_TOP", "1")));
        Assertions.assertTrue(si.getCell("F7MUX_EF").isRoutethru());
        // (the LUT also drives a load outside of the site, from the site pin on the same site wire)
        SitePinInst out = net.createPin("E_O", si);

        DesignTools.fullyUnplaceCell(lut, null);

        Assertions.assertFalse(lut.isPlaced());
        Assertions.assertNull(si.getCell("F7MUX_EF"));
        Assertions.assertFalse(net.getPins().contains(out));
        for (String siteWire : new String[]{"E_O", "F7MUX_EF_OUT"}) {
            Assertions.assertNull(si.getNetFromSiteWire(siteWire), siteWire);
        }
    }

    @Test
    public void testFullyUnplaceCellAlternateSiteType() {
        // A block RAM placed on a site as an alternate type (RAMB36E1 on a RAMBFIFO36E1 site): its
        // site port BEL pins are named as in the alternate type
        Design d = RapidWrightDCP.loadDCP("bug709.dcp");
        Cell ram = d.getCell("video_mem/ram_video_reg");
        SiteInst si = ram.getSiteInst();
        Assertions.assertNotEquals(si.getSite().getSiteTypeEnum(), si.getSiteTypeEnum());

        DesignTools.fullyUnplaceCell(ram, null);

        Assertions.assertFalse(ram.isPlaced());
    }

    /**
     * A Versal XPHY cell without a logical cell (as for one inside encrypted IP) is skipped, rather than throwing a
     * NullPointerException.
     */
    @Test
    public void testUpdateVersalXPHYPinsForDMCWithoutLogicalCell() {
        Design design = new Design("test", "xcvc1902-vsva2197-2MP-e-S");
        Site site = design.getDevice().getAllSitesOfType(SiteTypeEnum.XPHY)[0];
        Cell cell = design.createAndPlaceCell("xphy", Unisim.XPHY, site.getName() + "/XPHY");
        Assertions.assertNotNull(cell.getEDIFHierCellInst());
        // No logical cell, as for a cell inside encrypted IP
        design.getTopEDIFCell().removeCellInst("xphy");
        cell.setEDIFHierCellInst(null);
        cell.setType("XPHY");
        Assertions.assertNull(cell.getEDIFHierCellInst());
        Assertions.assertEquals("XPHY", cell.getType());

        DesignTools.updateVersalXPHYPinsForDMC(design);

        Assertions.assertSame(cell, design.getCell("xphy"));
        Assertions.assertTrue(cell.isPlaced());
    }

    /** A site pin that is hard-wired to a constant is routed by its node alone, as a PIP with only a start node. */
    @Test
    public void testSingleNodeRoute() {
        String part = "xcsu200p-nbva1089-1-e";
        String pinName = "CLB2PHY_CTRL_DLY_TEST_IN";
        Design src = createDesignWithSubInst(part, "sub_mod");
        EDIFCell subCell = src.getTopEDIFCell().getCellInst("sub").getCellType();
        EDIFCellInst inst = subCell.createChildCellInst("phy", src.getNetlist().getHDIPrimitive(Unisim.XP5PHY_HS));
        EDIFTools.getStaticNet(NetType.GND, subCell, src.getNetlist()).createPortInst(pinName, inst);
        Site site = src.getDevice().getSite("X5PHY_HS_X0Y15");
        Cell phy = src.createCell("sub/phy", inst);
        Assertions.assertTrue(src.placeCell(phy, site, site.getBEL("XP5PHY_HS"),
                Collections.singletonMap(pinName, pinName)));
        Net gnd = src.getGndNet();
        phy.getSiteInst().routeIntraSiteNet(gnd, site.getBEL(pinName).getPins()[0], phy.getBEL().getPin(pinName));
        SitePinInst pin = phy.getSiteInst().getSitePinInst(pinName);
        if (pin == null) {
            pin = gnd.createPin(pinName, phy.getSiteInst());
        }
        Node node = pin.getConnectedNode();
        PIP route = new PIP(node.getTile(), node.getWireIndex(), PIP.NULL_END_WIRE_IDX);
        gnd.addPIP(route);
        Assertions.assertTrue(NetTools.isSingleNodeRoute(gnd.getPIPs(), gnd.getPIPs().size() - 1));
        Assertions.assertFalse(RouterHelper.getNodesOfNet(gnd).contains(null));
        Assertions.assertEquals(0, DesignTools.updatePinsIsRouted(gnd));
        Assertions.assertTrue(pin.isRouted());

        Design dst = createDesignWithSubInst(part, "sub_mod_old");
        DesignTools.copyImplementation(src, dst, true, false, false, false, Collections.singletonMap("sub", "sub"));
        Assertions.assertEquals(Collections.singletonList(route), dst.getGndNet().getPIPs());

        DesignTools.unroutePins(gnd, Collections.singletonList(pin));
        Assertions.assertFalse(gnd.hasPIPs());
    }
}
