/*
 * Copyright (c) 2021-2022, Xilinx, Inc.
 * Copyright (c) 2022-2023, 2026, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.edif;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IOStandard;
import com.xilinx.rapidwright.device.Part;
import com.xilinx.rapidwright.device.PartNameTools;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.edif.compare.EDIFNetlistComparator;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.util.FileTools;

class TestEDIFNetlist {

    private static final String PART_NAME = Device.KCU105;

    private static final String TEST_MACRO = "IOBUFDS_INTERMDISABLE";

    private Design createSampleMacroDesign(String macro, Part part) {
        String designName = TEST_MACRO +"_design";
        final EDIFNetlist netlist = EDIFTools.createNewNetlist(designName);
        final Design design = new Design(designName, part.getName());
        design.setNetlist(netlist);

        final EDIFCell prototypeMacro = Design.getMacroPrimitives(part.getSeries()).getCell(macro);

        EDIFCell macroCell = new EDIFCell(netlist.getHDIPrimitivesLibrary(), prototypeMacro);

        macroCell.createCellInst("test" + macro, netlist.getTopCell());

        return design;
    }

    private Design createSamplePrimitiveDesign(String prim, Part part) {
        String designName = prim +"_design";
        final EDIFNetlist netlist = EDIFTools.createNewNetlist(designName);
        final Design design = new Design(designName, part.getName());
        design.setNetlist(netlist);

        final EDIFCell prototypePrim = Design.getPrimitivesLibrary().getCell(prim);

        EDIFCell primCell = new EDIFCell(netlist.getHDIPrimitivesLibrary(), prototypePrim, prim);

        primCell.createCellInst("test" + prim, netlist.getTopCell());

        return design;
    }

    @Test
    void testAddTclLoadEncryptedCells(@TempDir Path tempDir) {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        new EDIFCell(netlist.getWorkLibrary(), "encrypted");
        String edn = tempDir.resolve("edns").resolve("encrypted.edn").toString();
        netlist.setEncryptedCells(new ArrayList<>(Arrays.asList(edn)));
        Path dcp = tempDir.resolve("top.dcp");
        EDIFTools.writeTclLoadScriptForPartialEncryptedDesigns(netlist, dcp, PART_NAME);
        Path tclPath = FileTools.replaceExtension(dcp, EDIFTools.LOAD_TCL_SUFFIX);

        EDIFNetlist loaded = EDIFTools.createNewNetlist("top");
        new EDIFCell(loaded.getWorkLibrary(), "encrypted");
        loaded.addTclLoadEncryptedCells(tclPath);
        Assertions.assertEquals(Arrays.asList(edn), loaded.getEncryptedCells());

        // Reading the script again (as when it was also read with the netlist) adds nothing
        loaded.addTclLoadEncryptedCells(tclPath);
        Assertions.assertEquals(Arrays.asList(edn), loaded.getEncryptedCells());
    }

    @Test
    void testMacroExpansionException(@TempDir Path tempDir) {
        final Part part = PartNameTools.getPart(PART_NAME);
        Design testDesign = createSampleMacroDesign(TEST_MACRO, part);
        final Path outputDCP = tempDir.resolve(testDesign.getName() + ".dcp");
        testDesign.writeCheckpoint(outputDCP);

        Design loadAgain = Design.readCheckpoint(outputDCP);
        Assertions.assertTrue(loadAgain.getNetlist().getHDIPrimitivesLibrary().containsCell("OBUFTDS"));

        Design testDesign2 = createSamplePrimitiveDesign("OBUFDS", part);
        EDIFNetlist testNetlist2 = testDesign2.getNetlist();

        testNetlist2.expandMacroUnisims(part.getSeries());

        Assertions.assertTrue(testNetlist2.getHDIPrimitivesLibrary().containsCell("OBUFDS_DUAL_BUF"));

        testNetlist2.collapseMacroUnisims(part.getSeries());

        Assertions.assertTrue(testNetlist2.getHDIPrimitivesLibrary().containsCell("OBUFDS"));
        Assertions.assertFalse(testNetlist2.getHDIPrimitivesLibrary().containsCell("OBUFDS_DUAL_BUF"));
        testDesign2.getTopEDIFCell().getCellInst("testOBUFDS").addProperty("IOStandard", IOStandard.LVCMOS12.name());

        testNetlist2.expandMacroUnisims(part.getSeries());

        Assertions.assertTrue(testNetlist2.getHDIPrimitivesLibrary().containsCell("OBUFDS"));
        Assertions.assertFalse(testNetlist2.getHDIPrimitivesLibrary().containsCell("OBUFDS_DUAL_BUF"));
    }

    @Test
    void testMacroExpansionWithAndWithoutException() {
        final Part part = PartNameTools.getPart(PART_NAME);
        Design testDesign = createSamplePrimitiveDesign("OBUFDS", part);

        EDIFNetlist testNetlist = testDesign.getNetlist();
        testNetlist.setDevice(testDesign.getDevice());

        EDIFCellInst wontBeExpanded = testDesign.getTopEDIFCell().getCellInst("testOBUFDS");
        wontBeExpanded.addProperty("IOStandard", IOStandard.LVCMOS12.name());
        EDIFCellInst willBeExpanded = testNetlist.getTopCell().createChildCellInst("willBeExpanded", testNetlist.getHDIPrimitive(Unisim.OBUFDS));

        testNetlist.expandMacroUnisims(part.getSeries());

        EDIFCell obufdsCell = testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS");
        EDIFCell obufdsDualBufCell = testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS_DUAL_BUF");

        Assertions.assertSame(obufdsCell, wontBeExpanded.getCellType());
        Assertions.assertSame(obufdsDualBufCell, willBeExpanded.getCellType());

        testNetlist.collapseMacroUnisims(part.getSeries());

        Assertions.assertSame(obufdsCell, testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS"));
        Assertions.assertFalse(testNetlist.getHDIPrimitivesLibrary().containsCell("OBUFDS_DUAL_BUF"));

        Assertions.assertSame(obufdsCell, wontBeExpanded.getCellType());
        Assertions.assertSame(obufdsCell, willBeExpanded.getCellType());

        testNetlist.expandMacroUnisims(part.getSeries());

        // Primitives are expanded in place, while the macro that collapsing removed is added anew
        Assertions.assertSame(obufdsCell, testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS"));
        Assertions.assertNotSame(obufdsDualBufCell, testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS_DUAL_BUF"));
        Assertions.assertSame(obufdsCell, wontBeExpanded.getCellType());
        Assertions.assertSame(testNetlist.getHDIPrimitivesLibrary().getCell("OBUFDS_DUAL_BUF"),
                willBeExpanded.getCellType());
    }

    @ParameterizedTest
    @CsvSource({
        // Two single ended buffers
        "xc7vx485tffg1157-1, DIFF_SSTL15_T_DCI, true",
        "xc7vx485tffg1157-1, DIFF_HSTL_II_DCI_18, true",
        "xcku035-fbva676-1-c, DIFF_POD12_DCI, true",
        "xczu3eg-sbva484-1-e, DIFF_SSTL12, true",
        "xcsu200p-nbva1089-1-e, MIPI_DPHY, true",
        "xcsu200p-nbva1089-1-e, LVDS15, true",
        "xcsu200p-nbva1089-1-e, DIFF_LVSTL06_12, true",
        // One differential buffer
        "xc7vx485tffg1157-1, LVDS, false",
        "xcku035-fbva676-1-c, LVDS_25, false",
        "xczu3eg-sbva484-1-e, SUB_LVDS, false",
        "xczu3eg-sbva484-1-e, MIPI_DPHY_DCI, false",
    })
    void testMacroExpansionByIOStandard(String partName, IOStandard ioStandard, boolean dualBuf) {
        Part part = PartNameTools.getPart(partName);
        for (String prim : new String[] {"OBUFDS", "OBUFTDS", "OBUFTDS_DCIEN"}) {
            Design design = createSamplePrimitiveDesign(prim, part);
            EDIFNetlist netlist = design.getNetlist();
            EDIFCellInst inst = netlist.getTopCell().getCellInst("test" + prim);
            inst.addProperty("IOStandard", ioStandard.name());

            netlist.expandMacroUnisims(part.getSeries());
            Assertions.assertEquals(dualBuf ? prim + "_DUAL_BUF" : prim, inst.getCellName());

            netlist.collapseMacroUnisims(part.getSeries());
            Assertions.assertEquals(prim, inst.getCellName());
        }
    }

    @Test
    void testMacroExpansionPortParents() {
        final Part part = PartNameTools.getPart(Device.KCU105);
        Design testDesign = createSamplePrimitiveDesign("OBUFDS", part);

        EDIFCell cell = testDesign.getNetlist().getHDIPrimitivesLibrary().getCell("OBUFDS");
        for (EDIFPort p : cell.getPorts()) {
            Assertions.assertSame(p.getParentCell(), cell);
        }

        testDesign.getNetlist().expandMacroUnisims(part.getSeries());

        EDIFCell expandedCell = testDesign.getNetlist().getHDIPrimitivesLibrary().getCell("OBUFDS_DUAL_BUF");
        Assertions.assertNotNull(expandedCell);
        for (EDIFPort p : expandedCell.getPorts()) {
            Assertions.assertSame(p.getParentCell(), expandedCell);
        }

        testDesign.getNetlist().collapseMacroUnisims(part.getSeries());

        EDIFCell collapsedCell = testDesign.getNetlist().getHDIPrimitivesLibrary().getCell("OBUFDS");
        Assertions.assertNotNull(collapsedCell);
        for (EDIFPort p : collapsedCell.getPorts()) {
            Assertions.assertEquals(p.getParentCell(), collapsedCell);
        }
    }

    @Test
    void testMacroExpansionInstanceTypes() {
        final Part part = PartNameTools.getPart(Device.AWS_F1);
        String macroName = "DSP48E2";
        Design testDesign = createSamplePrimitiveDesign(macroName, part);
        EDIFNetlist testNetlist = testDesign.getNetlist();
        EDIFLibrary netlistPrimLibrary = testNetlist.getHDIPrimitivesLibrary();

        EDIFCell cell = netlistPrimLibrary.getCell(macroName);
        Assertions.assertTrue(cell.getCellInsts().isEmpty());

        // Singleton libraries
        EDIFLibrary macroLibrary = Design.getMacroPrimitives(part.getSeries());
        EDIFLibrary primLibrary = Design.getPrimitivesLibrary();
        // Netlist should have its own copy of the singleton library
        Assertions.assertNotSame(netlistPrimLibrary, primLibrary);

        EDIFCell macroCell = macroLibrary.getCell(macroName);
        Assertions.assertNotSame(macroCell, cell);
        Assertions.assertEquals(8, macroCell.getCellInsts().size());

        testNetlist.expandMacroUnisims(part.getSeries());

        // Expanded cell must be the same cell as before, expanded in place with a copy
        // of the contents of the macro library's cell
        EDIFCell expandedCell = netlistPrimLibrary.getCell(macroName);
        Assertions.assertSame(expandedCell, cell);
        Assertions.assertNotSame(expandedCell, macroCell);
        Assertions.assertEquals(8, expandedCell.getCellInsts().size());
        for (EDIFCellInst eci : expandedCell.getCellInsts()) {
            // Its instances should also refer to netlist's primitive library copy
            Assertions.assertSame(netlistPrimLibrary, eci.getCellType().getLibrary());
        }

        // Check that original macro cell wasn't inadvertently modified
        for (EDIFCellInst eci : macroCell.getCellInsts()) {
            Assertions.assertNotSame(netlistPrimLibrary, eci.getCellType().getLibrary());
        }

        testNetlist.collapseMacroUnisims(part.getSeries());

        EDIFCell collapsedCell = netlistPrimLibrary.getCell(macroName);
        Assertions.assertSame(collapsedCell, cell);
        Assertions.assertTrue(collapsedCell.getCellInsts().isEmpty());

        // Check original macro cell wasn't affected
        Assertions.assertEquals(8, macroCell.getCellInsts().size());
        for (EDIFCellInst eci : macroCell.getCellInsts()) {
            Assertions.assertNotSame(netlistPrimLibrary, eci.getCellType().getLibrary());
        }
    }

    @Test
    public void testTrackChanges() {
        Design d = Design.readCheckpoint(RapidWrightDCP.getPath("microblazeAndILA_3pblocks.dcp"), true);
        EDIFNetlist netlist = d.getNetlist();

        EDIFHierPortInst srcPortInst = netlist.getHierPortInstFromName(TestEDIFTools.TEST_SRC);
        EDIFHierPortInst snkPortInst = netlist.getHierPortInstFromName(TestEDIFTools.TEST_SNK);

        // Disconnect sink in anticipation of connecting to another net
        snkPortInst.getNet().removePortInst(snkPortInst.getPortInst());

        netlist.setTrackCellChanges(true);

        EDIFTools.connectPortInstsThruHier(srcPortInst, snkPortInst, TestEDIFTools.UNIQUE_SUFFIX);

        Map<EDIFCell,List<EDIFChange>> modifiedCells = netlist.getModifiedCells();

        Assertions.assertEquals(modifiedCells.size(), 8);

        Set<EDIFCell> potentiallyModifiedCells = new HashSet<>();
        for (EDIFHierNet logNets : netlist.getNetAliases(srcPortInst.getHierarchicalNet())) {
            potentiallyModifiedCells.add(logNets.getParentInst().getCellType());
        }

        for (EDIFCell modifiedCell : modifiedCells.keySet()) {
            Assertions.assertTrue(potentiallyModifiedCells.contains(modifiedCell));
        }
    }

    @Test
    public void testGetHier() {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");

        EDIFCell top = netlist.getTopCell();
        EDIFCell lut2 = Design.getPrimitivesLibrary().getCell("LUT2");
        top.createChildCellInst("fred", lut2);
        top.createChildCellInst("fred/barney", lut2);

        Assertions.assertNotNull(netlist.getHierCellInstFromName("fred"));
        Assertions.assertNotNull(netlist.getHierCellInstFromName("fred/barney"));

        EDIFCell hierCell = new EDIFCell(netlist.getWorkLibrary(), "flintstones");
        top.createChildCellInst("flintstones", hierCell);
        hierCell.createChildCellInst("wilma", lut2);
        hierCell.createChildCellInst("wilma/betty", lut2);

        Assertions.assertNotNull(netlist.getHierCellInstFromName("flintstones/wilma"));
        Assertions.assertNotNull(netlist.getHierCellInstFromName("flintstones/wilma/betty"));
    }

    @Test
    public void testCopyCellsAndSubCells() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist srcNetlist = design.getNetlist();

        EDIFNetlist dstNetlist = EDIFTools.createNewNetlist("dstNetlist");
        dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell());
        for (EDIFLibrary srcLib : srcNetlist.getLibraries()) {
            if (srcLib.isHDIPrimitivesLibrary())
                continue;
            EDIFLibrary dstLib = dstNetlist.getLibrary(srcLib.getName());
            Assertions.assertEquals(srcLib, dstLib);
            for (EDIFCell srcCell : srcLib.getCells()) {
                EDIFCell dstCell = dstLib.getCell(srcCell.getName());
                // Check contents are equal, but not pointers
                Assertions.assertEquals(srcCell, dstCell);
                Assertions.assertTrue(srcCell != dstCell);
                Assertions.assertTrue(srcCell.getLibrary().getNetlist() == srcNetlist);
                Assertions.assertTrue(dstCell.getLibrary().getNetlist() == dstNetlist);
                for (EDIFCellInst srcInst : srcCell.getCellInsts()) {
                    EDIFCellInst dstInst = dstCell.getCellInst(srcInst.getName());
                    Assertions.assertEquals(srcInst, dstInst);
                    Assertions.assertTrue(srcInst != dstInst);
                    Assertions.assertTrue(srcInst.getCellType().getLibrary().getNetlist() == srcNetlist);
                    Assertions.assertTrue(dstInst.getCellType().getLibrary().getNetlist() == dstNetlist);
                }
            }
        }
    }

    @Test
    public void testCopyCellsAndSubCellsCollision() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist srcNetlist = design.getNetlist();

        EDIFNetlist dstNetlist = EDIFTools.createNewNetlist("dstNetlist");
        dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell());

        RuntimeException e = Assertions.assertThrows(RuntimeException.class,
                () -> dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell(),
                        /* uniquifyCollisions= */false));
        Assertions.assertEquals("ERROR: Destination netlist already contains EDIFCell named 'picoblaze_top' in library 'work'",
                e.getMessage());

        Assertions.assertEquals(dstNetlist.getHDIPrimitivesLibrary().getCellMap().size(),
                srcNetlist.getHDIPrimitivesLibrary().getCellMap().size());
        Assertions.assertEquals(dstNetlist.getWorkLibrary().getCellMap().size() - 1,
                srcNetlist.getWorkLibrary().getCellMap().size());

        dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell(), /* uniquifyCollisions= */true);

        Assertions.assertEquals(dstNetlist.getHDIPrimitivesLibrary().getCellMap().size(),
                srcNetlist.getHDIPrimitivesLibrary().getCellMap().size());
        Assertions.assertEquals(dstNetlist.getWorkLibrary().getCellMap().size() - 1,
                2 * srcNetlist.getWorkLibrary().getCellMap().size());

        dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell(), /* uniquifyCollisions= */true);

        Assertions.assertEquals(dstNetlist.getHDIPrimitivesLibrary().getCellMap().size(),
                srcNetlist.getHDIPrimitivesLibrary().getCellMap().size());
        Assertions.assertEquals(dstNetlist.getWorkLibrary().getCellMap().size() - 1,
                3 * srcNetlist.getWorkLibrary().getCellMap().size());

    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testCopyCellsAndSubCellsIntoLibrary(boolean existing) {
        EDIFDesign srcDesign = new EDIFDesign();
        EDIFNetlist srcNetlist = EDIFTools.createNewNetlist("srcNetlist");
        srcNetlist.setDesign(srcDesign);
        EDIFLibrary srcLibrary = srcNetlist.addLibrary(new EDIFLibrary("srcLibrary"));
        EDIFCell srcCell = new EDIFCell(srcLibrary, "srcCell");
        srcDesign.setTopCell(srcCell);

        EDIFNetlist dstNetlist = EDIFTools.createNewNetlist("dstNetlist");
        EDIFLibrary dstLibraryBefore = null;
        if (existing) {
            dstLibraryBefore = dstNetlist.addLibrary(new EDIFLibrary(srcLibrary.getName()));
        }

        dstNetlist.copyCellAndSubCells(srcNetlist.getTopCell());

        EDIFLibrary dstLibraryAfter = dstNetlist.getLibrary(srcLibrary.getName());
        Assertions.assertNotNull(dstLibraryAfter);
        if (existing) {
            Assertions.assertTrue(dstLibraryBefore == dstLibraryAfter);
        }
        Assertions.assertFalse(srcLibrary == dstLibraryAfter);

        EDIFCell dstCell = dstLibraryAfter.getCell(srcCell.getName());
        Assertions.assertNotNull(dstCell);
        // Copy really makes a copy of the source cell
        Assertions.assertFalse(srcCell == dstCell);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testMigrateCellsAndSubCellsIntoLibrary(boolean existing) {
        EDIFDesign srcDesign = new EDIFDesign();
        EDIFNetlist srcNetlist = EDIFTools.createNewNetlist("srcNetlist");
        srcNetlist.setDesign(srcDesign);
        EDIFLibrary srcLibrary = srcNetlist.addLibrary(new EDIFLibrary("srcLibrary"));
        EDIFCell srcCell = new EDIFCell(srcLibrary, "srcCell");
        srcDesign.setTopCell(srcCell);

        EDIFNetlist dstNetlist = EDIFTools.createNewNetlist("dstNetlist");
        EDIFLibrary dstLibraryBefore = null;
        if (existing) {
            dstLibraryBefore = dstNetlist.addLibrary(new EDIFLibrary(srcLibrary.getName()));
        }

        dstNetlist.migrateCellAndSubCells(srcNetlist.getTopCell());

        EDIFLibrary dstLibraryAfter = dstNetlist.getLibrary(srcLibrary.getName());
        Assertions.assertNotNull(dstLibraryAfter);
        if (existing) {
            Assertions.assertTrue(dstLibraryBefore == dstLibraryAfter);
        }
        Assertions.assertFalse(srcLibrary == dstLibraryAfter);

        EDIFCell dstCell = dstLibraryAfter.getCell(srcCell.getName());
        Assertions.assertNotNull(dstCell);
        // Migration re-uses the same cell
        Assertions.assertTrue(srcCell == dstCell);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testMigrateCellsAndSubCells(boolean uniquify) {
        EDIFNetlist dstNetlist = EDIFTools.createNewNetlist("dstNetlist");
        final String srcLibraryName = "srcLibrary";
        final String srcCellName = "srcCell";
        for (int i = 0; i < 3; i++) {
            EDIFDesign srcDesign = new EDIFDesign();
            EDIFNetlist srcNetlist = EDIFTools.createNewNetlist("srcNetlist");
            srcNetlist.setDesign(srcDesign);
            EDIFLibrary srcLibrary = srcNetlist.addLibrary(new EDIFLibrary(srcLibraryName));
            EDIFCell srcCell = new EDIFCell(srcLibrary, srcCellName);
            srcDesign.setTopCell(srcCell);

            dstNetlist.migrateCellAndSubCells(srcNetlist.getTopCell(), uniquify);
        }

        EDIFLibrary dstLibrary = dstNetlist.getLibrary(srcLibraryName);
        Assertions.assertNotNull(dstLibrary);
        Assertions.assertNotNull(dstLibrary.getCell(srcCellName));
        if (uniquify) {
            Assertions.assertNotNull(dstLibrary.getCell(srcCellName + "_parameterized0"));
            Assertions.assertNotNull(dstLibrary.getCell(srcCellName + "_parameterized1"));
            Assertions.assertEquals(dstLibrary.getCells().size(), 3);
        } else {
            Assertions.assertEquals(dstLibrary.getCells().size(), 1);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testExportEDIFLibraryOrder(boolean stable, @TempDir Path path) throws IOException {
        final EDIFNetlist origNetlist = EDIFTools.createNewNetlist("test");
        EDIFCell top = origNetlist.getTopCell();

        // A library added after the work library (and sorting after it by name), holding a cell
        // instantiated by the work library's top cell, as when cells are merged in from another netlist
        EDIFLibrary otherLib = origNetlist.addLibrary(new EDIFLibrary("z_lib"));
        EDIFCell sub = new EDIFCell(otherLib, "sub");
        EDIFPort subPort = sub.createPort("I", EDIFDirection.INPUT, 1);
        EDIFCellInst subInst = top.createChildCellInst("sub_inst", sub);
        EDIFPort topPort = top.createPort("I", EDIFDirection.INPUT, 1);
        EDIFNet net = top.createNet("I");
        net.createPortInst(topPort);
        net.createPortInst(subPort, subInst);

        // A library that nothing depends upon, added last
        EDIFLibrary unusedLib = origNetlist.addLibrary(new EDIFLibrary("a_lib"));
        new EDIFCell(unusedLib, "unused");

        Path tempFile = path.resolve("test.edf");
        origNetlist.exportEDIF(tempFile, stable);

        // A cell's library must be written before any instance of it
        String edif = new String(Files.readAllBytes(tempFile));
        int otherLibIdx = edif.indexOf("(Library z_lib");
        int workLibIdx = edif.indexOf("(Library " + EDIFTools.EDIF_LIBRARY_WORK_NAME);
        int unusedLibIdx = edif.indexOf("(Library a_lib");
        Assertions.assertTrue(otherLibIdx >= 0 && workLibIdx >= 0 && unusedLibIdx >= 0);
        Assertions.assertTrue(otherLibIdx < workLibIdx);
        if (stable) {
            // Libraries without dependencies between them are written in name order
            Assertions.assertTrue(unusedLibIdx < otherLibIdx);
        }

        EDIFNetlist testNetlist = EDIFTools.readEdifFile(tempFile);
        EDIFNetlistComparator comparer = new EDIFNetlistComparator();
        Assertions.assertEquals(0, comparer.compareNetlists(origNetlist, testNetlist));
    }

    private static EDIFNetlist createNetlistWithLibraries(String... libNames) {
        EDIFNetlist netlist = new EDIFNetlist("test");
        netlist.getHDIPrimitivesLibrary();
        for (String libName : libNames) {
            netlist.addLibrary(new EDIFLibrary(libName));
        }
        return netlist;
    }

    private static List<String> getLibraryNamesInExportOrder(EDIFNetlist netlist, boolean stable) {
        return netlist.getLibrariesInExportOrder(stable).stream()
                .map(EDIFLibrary::getName)
                .collect(Collectors.toList());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLibrariesInExportOrderTieBreak(boolean stable) {
        EDIFNetlist netlist = createNetlistWithLibraries("z", "b", "a");
        EDIFCell leaf = new EDIFCell(netlist.getLibrary("a"), "leaf");
        new EDIFCell(netlist.getLibrary("b"), "top").createChildCellInst("leaf_i", leaf);
        new EDIFCell(netlist.getLibrary("z"), "unused");

        // Once a is written, b is ready and must be chosen before z by name (if stable) or
        // after z by order added
        List<String> expected = stable
                ? Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "a", "b", "z")
                : Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "z", "a", "b");
        Assertions.assertEquals(expected, getLibraryNamesInExportOrder(netlist, stable));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLibrariesInExportOrderCellNameCollision(boolean stable, @TempDir Path path) {
        EDIFNetlist netlist = createNetlistWithLibraries("a", "b", "c");
        EDIFCell leaf = new EDIFCell(netlist.getLibrary("a"), "leaf");
        EDIFCell shared = new EDIFCell(netlist.getLibrary("b"), "shared");
        shared.createChildCellInst("leaf_i", leaf);
        // c has its own cell named 'shared', but instantiates b's
        new EDIFCell(netlist.getLibrary("c"), "shared");
        EDIFCell top = new EDIFCell(netlist.getLibrary("c"), "top");
        top.createChildCellInst("shared_i", shared);
        EDIFDesign design = new EDIFDesign("test");
        design.setTopCell(top);
        netlist.setDesign(design);

        EDIFLibrary c = netlist.getLibrary("c");
        Assertions.assertEquals(Arrays.asList(shared), c.getExternallyReferencedCells());
        Assertions.assertEquals(new HashSet<>(Arrays.asList(netlist.getLibrary("b"))),
                new HashSet<>(c.getExternallyReferencedLibraries()));

        List<String> expected = Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "a", "b", "c");
        Assertions.assertEquals(expected, getLibraryNamesInExportOrder(netlist, stable));

        Path tempFile = path.resolve("test.edf");
        netlist.exportEDIF(tempFile, stable);
        EDIFNetlist testNetlist = EDIFTools.readEdifFile(tempFile);
        EDIFNetlistComparator comparer = new EDIFNetlistComparator();
        Assertions.assertEquals(0, comparer.compareNetlists(netlist, testNetlist));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLibrariesInExportOrderAbsentLibrary(boolean stable) {
        EDIFNetlist netlist = createNetlistWithLibraries("z", "a");
        EDIFCell leaf = new EDIFCell(netlist.getLibrary("z"), "leaf");
        EDIFCell top = new EDIFCell(netlist.getLibrary("a"), "top");
        top.createChildCellInst("leaf_i", leaf);
        // A library that is not part of the netlist cannot be waited for
        EDIFCell absent = new EDIFCell(new EDIFLibrary("absent"), "absent");
        top.createChildCellInst("absent_i", absent);

        List<String> expected = Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "z", "a");
        Assertions.assertEquals(expected, getLibraryNamesInExportOrder(netlist, stable));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLibrariesInExportOrderManyInstances(boolean stable) {
        EDIFNetlist netlist = createNetlistWithLibraries("c", "b", "a");
        EDIFCell aLeaf = new EDIFCell(netlist.getLibrary("a"), "a_leaf");
        EDIFCell bLeaf = new EDIFCell(netlist.getLibrary("b"), "b_leaf");
        // Enough instances that c's cells are split between several dependency tasks, with
        // each dependency found by a different task
        EDIFCell wideA = new EDIFCell(netlist.getLibrary("c"), "wide_a");
        EDIFCell wideB = new EDIFCell(netlist.getLibrary("c"), "wide_b");
        for (int i = 0; i < 100000; i++) {
            wideA.createChildCellInst("a_leaf_" + i, aLeaf);
            wideB.createChildCellInst("b_leaf_" + i, bLeaf);
        }

        List<String> expected = stable
                ? Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "a", "b", "c")
                : Arrays.asList(EDIFTools.EDIF_LIBRARY_HDI_PRIMITIVES_NAME, "b", "a", "c");
        Assertions.assertEquals(expected, getLibraryNamesInExportOrder(netlist, stable));
    }

    private static EDIFNetlist createNetlistWithLibraryCycle() {
        // b depends on a, while c and d depend on each other
        EDIFNetlist netlist = createNetlistWithLibraries("a", "b", "c", "d");
        EDIFCell leaf = new EDIFCell(netlist.getLibrary("a"), "a_leaf");
        new EDIFCell(netlist.getLibrary("b"), "ready").createChildCellInst("leaf_i", leaf);
        EDIFCell cLeaf = new EDIFCell(netlist.getLibrary("c"), "c_leaf");
        EDIFCell dLeaf = new EDIFCell(netlist.getLibrary("d"), "d_leaf");
        new EDIFCell(netlist.getLibrary("c"), "c_parent").createChildCellInst("d_i", dLeaf);
        new EDIFCell(netlist.getLibrary("d"), "d_parent").createChildCellInst("c_i", cLeaf);
        return netlist;
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testLibrariesInExportOrderCycle(boolean stable) {
        EDIFNetlist netlist = createNetlistWithLibraryCycle();
        RuntimeException e = Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> Assertions.assertThrows(RuntimeException.class,
                        () -> netlist.getLibrariesInExportOrder(stable)));
        Assertions.assertTrue(e.getMessage().contains("Circular dependency"));
        Assertions.assertTrue(e.getMessage().contains("[c, d]"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testExportEDIFLibraryCycle(boolean stable, @TempDir Path path) throws IOException {
        EDIFNetlist netlist = createNetlistWithLibraryCycle();
        Path tempFile = path.resolve("test.edf");
        // Libraries that cannot be ordered are still written, after those that can
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(10),
                () -> netlist.exportEDIF(tempFile, stable));

        String edif = new String(Files.readAllBytes(tempFile));
        int prevIdx = -1;
        for (String libName : Arrays.asList("a", "b", "c", "d")) {
            int idx = edif.indexOf("(Library " + libName + "\n");
            Assertions.assertTrue(idx > prevIdx);
            prevIdx = idx;
        }
    }

    @Test
    public void testBussedPortNamingCollision(@TempDir Path path) {
        final EDIFNetlist origNetlist = EDIFTools.createNewNetlist("test");

        EDIFCell top = origNetlist.getTopCell();

        EDIFCellInst ff = top.createChildCellInst("ff", Design.getPrimitivesLibrary().getCell("FDRE"));
        origNetlist.getHDIPrimitivesLibrary().addCell(ff.getCellType());

        String portName = "unfortunate_name";

        // Create two ports, one single-bit and another bussed with the same root name
        EDIFPort port0 = top.createPort(portName, EDIFDirection.INOUT, 1);
        EDIFPort port1 = top.createPort(portName + "[1:0]", EDIFDirection.INOUT, 2);

        EDIFNet net0 = top.createNet("net0");
        net0.createPortInst(port0);
        net0.createPortInst("D", ff);

        EDIFNet net1 = top.createNet("net1");
        net1.createPortInst(port1, 1);
        net1.createPortInst("R", ff);

        Path tempFile = path.resolve("test.edf");
        origNetlist.exportEDIF(tempFile);

        // Check using EDIFNetlistComparator
        EDIFNetlist testNetlist = EDIFTools.readEdifFile(tempFile);
        EDIFNetlistComparator comparer = new EDIFNetlistComparator();
        Assertions.assertEquals(0, comparer.compareNetlists(origNetlist, testNetlist));

        // Perform explicit check of port widths
        EDIFCell testTopCell = testNetlist.getTopCell();
        EDIFPort testPort0 = testTopCell.getNet(net0.getName()).getPortInst(null, portName).getPort();
        Assertions.assertEquals(port0.getWidth(), testPort0.getWidth());
        EDIFPort testPort1 = testTopCell.getNet(net1.getName()).getPortInst(null, portName + "[0]").getPort();
        Assertions.assertEquals(port1.getWidth(), testPort1.getWidth());
    }

    @Test
    public void testBussedPortReNamingCollision(@TempDir Path path) {
        final EDIFNetlist origNetlist = EDIFTools.createNewNetlist("test");

        EDIFCell top = origNetlist.getTopCell();

        EDIFCellInst ff = top.createChildCellInst("ff", Design.getPrimitivesLibrary().getCell("FDRE"));
        origNetlist.getHDIPrimitivesLibrary().addCell(ff.getCellType());

        String portName = "unfortunate_name";

        // Create two bussed ports with a common root name, one having a trailing '_' underscore
        EDIFPort port0 = top.createPort(portName + "[2:0]", EDIFDirection.INOUT, 3);
        EDIFPort port1 = top.createPort(portName + "_[1:0]", EDIFDirection.INOUT, 2);
        // And for good measure, throw in a single-bit port too with the same root
        EDIFPort port2 = top.createPort(portName, EDIFDirection.INOUT, 1);

        EDIFNet net0 = top.createNet("net0");
        net0.createPortInst(port0, 0);
        net0.createPortInst("D", ff);

        EDIFNet net1 = top.createNet("net1");
        net1.createPortInst(port1, 1);
        net1.createPortInst("R", ff);
        
        EDIFNet net2 = top.createNet("net2");
        net2.createPortInst(port2);
        net2.createPortInst("Q", ff);

        Path tempFile = path.resolve("test.edf");
        origNetlist.exportEDIF(tempFile);

        // Check using EDIFNetlistComparator
        EDIFNetlist testNetlist = EDIFTools.readEdifFile(tempFile);
        EDIFNetlistComparator comparer = new EDIFNetlistComparator();
        Assertions.assertEquals(0, comparer.compareNetlists(origNetlist, testNetlist));
    }

    @Test
    public void testFindParentNet() {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist netlist = design.getNetlist();
        List<EDIFHierNet> nets = new ArrayList<>();
        List<EDIFHierCellInst> insts = new ArrayList<>(netlist.getAllDescendants("", null, false));
        insts.add(netlist.getTopHierCellInst());
        for (EDIFHierCellInst inst : insts) {
            for (EDIFNet net : inst.getCellType().getNets()) {
                nets.add(inst.getNet(net.getName()));
            }
        }

        // Looking up parent nets does not find those of all nets of the netlist at once
        netlist.resetParentNetMap();
        Map<EDIFHierNet, EDIFHierNet> found = new HashMap<>();
        for (EDIFHierNet net : nets) {
            found.put(net, netlist.findParentNet(net));
        }
        Assertions.assertFalse(netlist.isParentNetMapBuilt());

        // Nor do the aliases and the physical pins of a net
        EDIFHierNet seed = nets.stream().map(found::get).filter(n -> n != null).findFirst().get();
        Assertions.assertTrue(netlist.getNetAliases(seed).contains(seed));
        Assertions.assertFalse(netlist.getPhysicalPins(seed).isEmpty());
        Assertions.assertFalse(netlist.getPhysicalGndPins().isEmpty());
        Assertions.assertFalse(netlist.getPhysicalVccPins().isEmpty());
        Assertions.assertFalse(netlist.isParentNetMapBuilt());

        netlist.resetParentNetMap();
        int withParent = 0;
        for (EDIFHierNet net : nets) {
            EDIFHierNet parent = netlist.getParentNet(net);
            Assertions.assertEquals(parent, found.get(net), net.toString());
            Assertions.assertEquals(parent, netlist.getParentNetMap().get(net), net.toString());
            if (parent != null) withParent++;
        }
        Assertions.assertTrue(withParent > 1000);
        Assertions.assertFalse(netlist.isParentNetMapBuilt());

        // Only iterating over the map (or asking for its size) does, until the netlist changes
        Assertions.assertEquals(withParent, netlist.getParentNetMap().size());
        Assertions.assertTrue(netlist.isParentNetMapBuilt());
        for (Map.Entry<EDIFHierNet, EDIFHierNet> e : netlist.getParentNetMap().entrySet()) {
            Assertions.assertEquals(found.get(e.getKey()), e.getValue(), e.getKey().toString());
        }
        Assertions.assertEquals(netlist.getParentNet(nets.get(0)), netlist.findParentNet(nets.get(0)));
        netlist.getTopCell().createNet("testFindParentNet_net");
        Assertions.assertFalse(netlist.isParentNetMapBuilt());
        Assertions.assertEquals(withParent, netlist.getParentNetMap().size());
    }

    /**
     * Builds a netlist with a net 'wire' in instance 'u' that is connected to a leaf cell input
     * and, through ports of 'u', to one top-level port per entry of topPortDirections (each on its
     * own top-level net 'n0', 'n1', ...), and is driven by the given number of leaf cell outputs.
     * Checks that the parent net of every alias of 'u/wire' is the expected one ("none" for no
     * parent, "throws" for multiple sources), looked up from any alias before or after finding the
     * parent nets of all nets of the netlist.
     */
    @ParameterizedTest
    @CsvSource({
            "'INOUT INOUT', 1, u/wire",
            "'INPUT INOUT', 0, n0",
            "'INOUT INPUT', 0, n1",
            "'INOUT', 1, u/wire",
            "'INOUT', 0, n0",
            "'OUTPUT', 0, none",
            "'INOUT INOUT', 0, throws",
            "'INPUT INPUT', 0, throws",
            "'', 2, throws",
    })
    public void testFindParentNetSources(String topPortDirections, int leafDrivers, String expected) {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        EDIFCell top = netlist.getTopCell();
        EDIFCell child = new EDIFCell(netlist.getWorkLibrary(), "child");
        EDIFNet wire = child.createNet("wire");
        EDIFCellInst u = top.createChildCellInst("u", child);
        String[] directions = topPortDirections.isEmpty() ? new String[0] : topPortDirections.split(" ");
        for (int i = 0; i < directions.length; i++) {
            EDIFDirection dir = EDIFDirection.valueOf(directions[i]);
            EDIFPort childPort = child.createPort("p" + i, dir, 1);
            wire.createPortInst(childPort);
            EDIFNet net = top.createNet("n" + i);
            net.createPortInst(top.createPort("io" + i, dir, 1));
            net.createPortInst(childPort, u);
        }
        EDIFCell driver = new EDIFCell(netlist.getWorkLibrary(), "driver");
        EDIFPort o = driver.createPort("O", EDIFDirection.OUTPUT, 1);
        for (int i = 0; i < leafDrivers; i++) {
            wire.createPortInst(o, child.createChildCellInst("d" + i, driver));
        }
        EDIFCell sink = new EDIFCell(netlist.getWorkLibrary(), "sink");
        wire.createPortInst(sink.createPort("I", EDIFDirection.INPUT, 1), child.createChildCellInst("s", sink));

        List<EDIFHierNet> aliases = new ArrayList<>();
        aliases.add(netlist.getHierNetFromName("u/wire"));
        for (int i = 0; i < directions.length; i++) {
            aliases.add(netlist.getHierNetFromName("n" + i));
        }

        if (expected.equals("throws")) {
            for (EDIFHierNet alias : aliases) {
                netlist.resetParentNetMap();
                Assertions.assertThrows(RuntimeException.class, () -> netlist.findParentNet(alias), alias.toString());
                Assertions.assertFalse(netlist.isParentNetMapBuilt());
                netlist.resetParentNetMap();
                Assertions.assertThrows(RuntimeException.class, () -> netlist.getParentNet(alias), alias.toString());
                Assertions.assertThrows(RuntimeException.class, () -> netlist.getParentNetMap().size());
            }
            return;
        }

        EDIFHierNet expectedParent = expected.equals("none") ? null : netlist.getHierNetFromName(expected);
        // Starting from each alias, before and after finding the parent nets of all nets
        for (EDIFHierNet start : aliases) {
            netlist.resetParentNetMap();
            for (EDIFHierNet alias : aliases) {
                Assertions.assertEquals(expectedParent, netlist.findParentNet(alias), alias.toString());
            }
            Assertions.assertFalse(netlist.isParentNetMapBuilt());
            Assertions.assertEquals(expectedParent, netlist.getParentNet(start), start.toString());
            Assertions.assertFalse(netlist.isParentNetMapBuilt());
            // With the parent nets of all nets found
            Assertions.assertEquals(expectedParent == null ? 0 : aliases.size(), netlist.getParentNetMap().size());
            Assertions.assertTrue(netlist.isParentNetMapBuilt());
            for (EDIFHierNet alias : aliases) {
                Assertions.assertEquals(expectedParent, netlist.getParentNet(alias), alias.toString());
                Assertions.assertEquals(expectedParent, netlist.findParentNet(alias), alias.toString());
                Assertions.assertEquals(expectedParent, netlist.getParentNetMap().get(alias), alias.toString());
            }
        }
    }

    @Test
    public void testGetIOStandard() {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        netlist.setDevice(Device.getDevice(Device.AWS_F1));

        EDIFCell top = netlist.getTopCell();
        EDIFPort port = top.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCellInst obufds = top.createChildCellInst("obuf", Design.getPrimitivesLibrary().getCell("OBUFDS"));
        EDIFNet net = top.createNet("O");
        new EDIFPortInst(port, net);
        new EDIFPortInst(obufds.getPort("O"), net, obufds);
        Assertions.assertEquals("[string(DEFAULT)]", netlist.getIOStandards(obufds).toString());

        // Previous call to netlist.getIOStandard() will have initialized this map,
        // clear it here so that it gets re-initialized
        netlist.resetCellInstIOStandardFallbackMap();

        // Test that top-level-port's connected net property is propagated
        net.addProperty(EDIFNetlist.IOSTANDARD_PROP, "LVDS");
        Assertions.assertEquals("[string(LVDS)]", netlist.getIOStandards(obufds).toString());

        // Test that cell inst takes priority
        obufds.addProperty(EDIFNetlist.IOSTANDARD_PROP, "DIFF_SSTL12_DCI");
        Assertions.assertEquals("[string(DIFF_SSTL12_DCI)]", netlist.getIOStandards(obufds).toString());
    }

    @Test
    public void testGetIOStandardCellDefaultGetsOverriddenByNet() {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        netlist.setDevice(Device.getDevice(Device.AWS_F1));

        EDIFCell top = netlist.getTopCell();
        EDIFPort port = top.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCellInst obufds = top.createChildCellInst("obuf", Design.getPrimitivesLibrary().getCell("OBUFDS"));
        EDIFNet net = top.createNet("O");
        new EDIFPortInst(port, net);
        new EDIFPortInst(obufds.getPort("O"), net, obufds);

        // Explicitly attach DEFAULT property to the cell
        obufds.addProperty(EDIFNetlist.IOSTANDARD_PROP, EDIFNetlist.DEFAULT_PROP_VALUE.getValue());

        // Test that top-level-port's connected net property is propagated
        net.addProperty(EDIFNetlist.IOSTANDARD_PROP, "LVDS");

        // Test that net gets priority
        Assertions.assertEquals("[string(LVDS)]", netlist.getIOStandards(obufds).toString());
    }

    @ParameterizedTest
    @CsvSource({
            "LVDS,OBUFDS",
            "BLVDS_25,OBUFDS_DUAL_BUF"
    })
    public void testExpandMacroUnisimsExceptionWithFallbackIOStandard(String standard, String cellType) {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        netlist.setDevice(Device.getDevice(Device.AWS_F1));

        EDIFCell top = netlist.getTopCell();
        EDIFPort port = top.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCellInst obufds = top.createChildCellInst("obuf", netlist.getHDIPrimitive(Unisim.OBUFDS));
        netlist.getHDIPrimitivesLibrary().addCell(obufds.getCellType());
        EDIFNet net = top.createNet("O");
        new EDIFPortInst(port, net);
        new EDIFPortInst(obufds.getPort("O"), net, obufds);

        // Set IOStandard only on top-level-port's connected net
        net.addProperty(EDIFNetlist.IOSTANDARD_PROP, standard);

        netlist.expandMacroUnisims(Series.UltraScalePlus);
        Assertions.assertEquals(cellType, obufds.getCellType().getName());
    }

    @Test
    public void testMultiLevelMacroExpansion() {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        netlist.setDevice(Device.getDevice(Device.AWS_F1));

        EDIFCell top = netlist.getTopCell();

        EDIFCellInst iobufdse3 = top.createChildCellInst("IOBUFDSE3_expandme",
                netlist.getHDIPrimitive(Unisim.IOBUFDSE3));
        netlist.getHDIPrimitivesLibrary().addCell(iobufdse3.getCellType());

        netlist.expandMacroUnisims(Series.UltraScalePlus);

        EDIFCellInst childInst = iobufdse3.getCellType().getCellInst("OBUFTDS");
        Assertions.assertEquals(childInst.getCellType().getName(), "OBUFTDS_DCIEN_DUAL_BUF");
        Assertions.assertEquals(childInst.getCellType().getCellInsts().size(), 3);
    }

    @ParameterizedTest
    @CsvSource({
            "RAM32X1S,1'b0",
    })
    public void testRAM32X1SExpansion(String unisim, String expected) {
        EDIFNetlist n = EDIFTools.createNewNetlist("test");

        // A shallow copy of the unisim cell, which shares its ports
        EDIFCell unisimCell = Design.getUnisimCell(Unisim.valueOf(unisim));
        EDIFCell macro = n.getHDIPrimitivesLibrary().addCell(unisimCell);
        EDIFCellInst macroInst = n.getTopCell().createChildCellInst("inst", macro);
        EDIFPortInst o = n.getTopCell().createNet("o").createPortInst("O", macroInst);
        Assertions.assertSame(unisimCell, o.getPort().getParentCell());

        Assertions.assertNull(n.getCellInstFromHierName("inst/SP"));

        n.expandMacroUnisims(Series.Series7);
        EDIFCellInst inst = n.getCellInstFromHierName("inst/SP");
        Assertions.assertNotNull(inst);
        Assertions.assertEquals(expected, inst.getProperty("IS_CLK_INVERTED").getValue());

        // The macro is expanded with ports of its own, which its instance refers to
        Assertions.assertSame(macro, macroInst.getCellType());
        for (EDIFPort port : macro.getPorts()) {
            Assertions.assertSame(macro, port.getParentCell(), port.getName());
        }
        Assertions.assertSame(macro.getPort("O"), o.getPort());
        Assertions.assertNotNull(macro.getPort("O").getInternalNet());
        Assertions.assertSame(macro.getPort("O").getInternalNet(), o.getInternalNet());

        // The unisim cell is left as it was
        Assertions.assertTrue(unisimCell.isLeafCellOrBlackBox());
        Assertions.assertTrue(unisimCell.getInternalNetMap().isEmpty());
        for (EDIFPort port : unisimCell.getPorts()) {
            Assertions.assertSame(unisimCell, port.getParentCell(), port.getName());
        }
        Assertions.assertEquals(macro.getPorts().size(), unisimCell.getPorts().size());
    }

    @ParameterizedTest
    @CsvSource({
            "RAM32X1S_1",
            "RAM16X1S",
            "RAM16X1S_1",
    })
    public void testUnsupportedMacroExpansionAndProperty(String unisim) {
        EDIFNetlist n = EDIFTools.createNewNetlist("test");

        EDIFCell macro = n.getHDIPrimitivesLibrary().addCell(Design.getUnisimCell(Unisim.valueOf(unisim)));
        EDIFCellInst inst = n.getTopCell().createChildCellInst("inst", macro);

        Assertions.assertEquals(0, inst.getCellType().getCellInsts().size());

        n.expandMacroUnisims(Series.Series7);

        // Assert no expansion/retargeting occurred for unsupported macros
        Assertions.assertEquals(0, inst.getCellType().getCellInsts().size());

        // Assert no property exists on unsupported macros either
        Assertions.assertNull(inst.getProperty("IS_CLK_INVERTED"));
    }

    @Test
    public void testGetPhysicalPinsInout() {
        Design design = RapidWrightDCP.loadDCP("inout.dcp");
        EDIFNetlist netlist = design.getNetlist();

        {
            Assertions.assertEquals("[i_IBUF_inst/INBUF_INST/PAD]", netlist.getPhysicalPins("i").toString());
            Assertions.assertEquals(null, netlist.getPhysicalPins("i_IBUF"));
            Assertions.assertEquals("[o_OBUF_inst/O]", netlist.getPhysicalPins("o").toString());
            Assertions.assertEquals(null, netlist.getPhysicalPins("o_IBUF"));
        }
        {
            Assertions.assertEquals("[ib/DIFFINBUF_INST/DIFF_IN_P]", netlist.getPhysicalPins("i2_p").toString());
            Assertions.assertEquals("[ib/DIFFINBUF_INST/DIFF_IN_N]", netlist.getPhysicalPins("i2_n").toString());
            Assertions.assertEquals(null, netlist.getPhysicalPins("o2_p"));
            Assertions.assertEquals("[ob/N/O]", netlist.getPhysicalPins("ob/OB").toString());
            Assertions.assertEquals(null, netlist.getPhysicalPins("o2_n"));
            Assertions.assertEquals("[ob/P/O]", netlist.getPhysicalPins("ob/O").toString());
        }
    }

    @Test
    public void testExpandMacroUnisimsWithoutPartName() {
        EDIFNetlist netlist = new EDIFNetlist("test");
        netlist.setDesign(new EDIFDesign("top"));
        // A netlist whose design carries no PART property has nothing to expand
        // against, and must report that rather than dereferencing a null part name
        Assertions.assertFalse(netlist.expandMacroUnisims());
    }

    @Test
    public void testExpandMacroUnisimsWithUnknownPartName() {
        EDIFNetlist netlist = new EDIFNetlist("test");
        EDIFDesign design = new EDIFDesign("top");
        netlist.setDesign(design);
        design.addProperty(EDIFTools.EDIF_PART_PROP, "xcNotARealPart");
        // PartNameTools.getPart() throws for an unidentifiable part; the documented
        // contract here is to return false instead
        Assertions.assertFalse(netlist.expandMacroUnisims());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testRemoveUnusedCells(boolean allWorkLibraries) {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        EDIFLibrary work = netlist.getWorkLibrary();
        EDIFLibrary other = netlist.addLibrary(new EDIFLibrary("other"));
        EDIFCell top = netlist.getTopCell();

        // top instantiates a twice; a instantiates b and the leaf (black box) f; b instantiates d,
        // from the other library. c and e are not instantiated anywhere
        EDIFCell a = new EDIFCell(work, "a");
        EDIFCell b = new EDIFCell(work, "b");
        EDIFCell c = new EDIFCell(work, "c");
        EDIFCell f = new EDIFCell(work, "f");
        EDIFCell d = new EDIFCell(other, "d");
        EDIFCell e = new EDIFCell(other, "e");
        top.createChildCellInst("a0", a);
        top.createChildCellInst("a1", a);
        a.createChildCellInst("b", b);
        a.createChildCellInst("f", f);
        b.createChildCellInst("d", d);
        // An unused cell can still instantiate used ones
        c.createChildCellInst("b", b);

        if (allWorkLibraries) {
            netlist.removeUnusedCellsFromAllWorkLibraries();
        } else {
            netlist.removeUnusedCellsFromWorkLibrary();
        }

        for (EDIFCell cell : new EDIFCell[] {top, a, b, f}) {
            Assertions.assertSame(cell, work.getCell(cell.getName()));
        }
        Assertions.assertNull(work.getCell("c"));
        Assertions.assertSame(d, other.getCell("d"));
        // Only the work library is cleaned up otherwise
        Assertions.assertEquals(allWorkLibraries ? null : e, other.getCell("e"));
    }

    /**
     * Parent nets and physical pins are found when first asked for. Threads that ask for them at
     * the same time, starting with nothing found, must all get the same ones.
     */
    @Test
    public void testParentNetMapsConcurrentFirstUse() throws Exception {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist netlist = design.getNetlist();
        Map<EDIFHierNet, EDIFHierNet> expectedParents = new HashMap<>(netlist.getParentNetMap());
        Map<EDIFHierNet, List<EDIFHierPortInst>> expectedPins = new HashMap<>(netlist.getPhysicalNetPinMap());
        List<EDIFHierNet> aliases = new ArrayList<>(expectedParents.keySet());
        Assertions.assertFalse(aliases.isEmpty());

        final int numThreads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(numThreads);
        try {
            for (int iteration = 0; iteration < 20; iteration++) {
                netlist.resetParentNetMap();
                CountDownLatch ready = new CountDownLatch(numThreads);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Integer>> futures = new ArrayList<>();
                for (int t = 0; t < numThreads; t++) {
                    // Each thread starts at a different net; half of them use the physical pin map first
                    final int offset = t * aliases.size() / numThreads;
                    final boolean pinsFirst = (t % 2) == 1;
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        int mismatches = 0;
                        for (int i = 0; i < aliases.size(); i++) {
                            EDIFHierNet alias = aliases.get((offset + i) % aliases.size());
                            EDIFHierNet expectedParent = expectedParents.get(alias);
                            if (pinsFirst && expectedParent != null) {
                                if (!Objects.equals(expectedPins.get(expectedParent), netlist.getPhysicalPins(expectedParent))) {
                                    mismatches++;
                                }
                            }
                            if (!Objects.equals(expectedParent, netlist.getParentNet(alias))) {
                                mismatches++;
                            }
                        }
                        return mismatches;
                    }));
                }
                ready.await();
                start.countDown();
                for (Future<Integer> f : futures) {
                    Assertions.assertEquals(0, f.get(60, TimeUnit.SECONDS), "iteration " + iteration);
                }
                Assertions.assertEquals(expectedParents, netlist.getParentNetMap());
                Assertions.assertEquals(expectedPins, netlist.getPhysicalNetPinMap());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Threads asking for the aliases, the physical pins and the static pins of nets at the same
     * time, starting with nothing found, must all get the complete ones, without the parent nets
     * of all nets of the netlist being found.
     */
    @Test
    public void testNetAliasesConcurrentWithPhysicalPinReaders() throws Exception {
        Design design = RapidWrightDCP.loadDCP("picoblaze_ooc_X10Y235.dcp");
        EDIFNetlist netlist = design.getNetlist();
        Map<EDIFHierNet, EDIFHierNet> expectedParents = new HashMap<>(netlist.getParentNetMap());
        Map<EDIFHierNet, List<EDIFHierPortInst>> expectedPins = new HashMap<>(netlist.getPhysicalNetPinMap());
        List<EDIFHierPortInst> expectedGndPins = new ArrayList<>(netlist.getPhysicalGndPins());
        List<EDIFHierPortInst> expectedVccPins = new ArrayList<>(netlist.getPhysicalVccPins());
        Assertions.assertFalse(expectedGndPins.isEmpty());
        Assertions.assertFalse(expectedVccPins.isEmpty());
        List<EDIFHierNet> aliases = new ArrayList<>(expectedParents.keySet());
        Map<EDIFHierNet, Set<EDIFHierNet>> expectedAliases = new HashMap<>();
        expectedParents.forEach((alias, parent) -> expectedAliases.computeIfAbsent(parent, p -> new HashSet<>()).add(alias));

        final int numWriters = 4;
        final int numReaders = 4;
        ExecutorService pool = Executors.newFixedThreadPool(numWriters + numReaders);
        try {
            for (int iteration = 0; iteration < 20; iteration++) {
                netlist.resetParentNetMap();
                AtomicInteger writersLeft = new AtomicInteger(numWriters);
                CountDownLatch ready = new CountDownLatch(numWriters + numReaders);
                CountDownLatch start = new CountDownLatch(1);
                List<Future<Integer>> futures = new ArrayList<>();
                for (int t = 0; t < numWriters; t++) {
                    final int offset = t * aliases.size() / numWriters;
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        int mismatches = 0;
                        try {
                            for (int i = 0; i < aliases.size(); i++) {
                                EDIFHierNet alias = aliases.get((offset + i) % aliases.size());
                                if (!expectedAliases.get(expectedParents.get(alias)).equals(
                                        new HashSet<>(netlist.getNetAliases(alias)))) {
                                    mismatches++;
                                }
                            }
                        } finally {
                            writersLeft.decrementAndGet();
                        }
                        return mismatches;
                    }));
                }
                for (int t = 0; t < numReaders; t++) {
                    final int offset = t * aliases.size() / numReaders;
                    futures.add(pool.submit(() -> {
                        ready.countDown();
                        start.await();
                        int mismatches = 0;
                        boolean writing;
                        do {
                            writing = writersLeft.get() > 0;
                            for (int i = 0; i < aliases.size(); i++) {
                                EDIFHierNet alias = aliases.get((offset + i) % aliases.size());
                                EDIFHierNet parent = expectedParents.get(alias);
                                if (!expectedPins.get(parent).equals(netlist.getPhysicalPins(parent))) {
                                    mismatches++;
                                }
                                if (!alias.equals(parent) && netlist.getPhysicalPins(alias) != null) {
                                    mismatches++;
                                }
                            }
                            if (!expectedGndPins.equals(netlist.getPhysicalGndPins())
                                    || !expectedVccPins.equals(netlist.getPhysicalVccPins())) {
                                mismatches++;
                            }
                        } while (writing);
                        return mismatches;
                    }));
                }
                ready.await();
                start.countDown();
                for (Future<Integer> f : futures) {
                    Assertions.assertEquals(0, f.get(60, TimeUnit.SECONDS), "iteration " + iteration);
                }
                Assertions.assertFalse(netlist.isParentNetMapBuilt());
                Assertions.assertEquals(expectedPins, new HashMap<>(netlist.getPhysicalNetPinMap()));
                Assertions.assertTrue(netlist.isParentNetMapBuilt());
                Assertions.assertEquals(expectedGndPins, netlist.getPhysicalGndPins());
                Assertions.assertEquals(expectedVccPins, netlist.getPhysicalVccPins());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
