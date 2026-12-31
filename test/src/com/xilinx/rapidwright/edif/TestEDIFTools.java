
/*
 * Copyright (c) 2022, Xilinx, Inc.
 * Copyright (c) 2022, 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Jakob Wenzel, Xilinx Research Labs.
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

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.eco.ECOTools;
import com.xilinx.rapidwright.support.RapidWrightDCP;
import com.xilinx.rapidwright.util.FileTools;
import com.xilinx.rapidwright.util.Params;
import com.xilinx.rapidwright.util.VivadoToolsHelper;

public class TestEDIFTools {

    public static final String UNIQUE_SUFFIX = "TestEDIFToolsWasHere";

    public static final String TEST_SRC = "base_mb_i/microblaze_0/U0/"
            + "MicroBlaze_Core_I/Performance.Core/Data_Flow_I/Data_Flow_Logic_I/Gen_Bits[22]."
            + "MEM_EX_Result_Inst/Using_FPGA.Native/Q";
    public static final String TEST_SNK = "u_ila_0/inst/PROBE_PIPE.shift_probes_reg[0][7]/D";
    public static final String TEST_SNK2 = "u_ila_0/inst/PROBE_PIPE.shift_probes_reg[0][8]/D";

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    public void testConnectPortInstsThruHier(boolean netToPin) {
        Design d = Design.readCheckpoint(RapidWrightDCP.getPath("microblazeAndILA_3pblocks.dcp"), true);
        EDIFNetlist netlist = d.getNetlist();

        EDIFHierPortInst srcPortInst = netlist.getHierPortInstFromName(TEST_SRC);
        EDIFHierPortInst snkPortInst = netlist.getHierPortInstFromName(TEST_SNK);

        // Disconnect sink in anticipation of connecting to another net
        snkPortInst.getNet().removePortInst(snkPortInst.getPortInst());

        if (netToPin) {
            EDIFTools.connectPortInstsThruHier(srcPortInst.getHierarchicalNet(), snkPortInst, UNIQUE_SUFFIX);
        } else {
            EDIFTools.connectPortInstsThruHier(srcPortInst, snkPortInst, UNIQUE_SUFFIX);
        }

        List<EDIFHierNet> netAliases = netlist.getNetAliases(srcPortInst.getHierarchicalNet());
        Assertions.assertEquals(netAliases.size(), 16);
        boolean containsSnkNet = false;
        for (EDIFHierNet net : netAliases) {
            if (net.getHierarchicalNetName().equals(snkPortInst.getHierarchicalNetName())) {
                containsSnkNet = true;
            }
        }
        Assertions.assertTrue(containsSnkNet);


        List<EDIFHierPortInst> portInsts = netlist.getPhysicalPins(srcPortInst.getHierarchicalNet());
        Assertions.assertEquals(portInsts.size(), 6);
        boolean containsSnk = false;
        for (EDIFHierPortInst sink : portInsts) {
            if (sink.toString().equals(snkPortInst.toString())) {
                containsSnk = true;
            }
        }
        Assertions.assertTrue(containsSnk);

        // Now check if it will reuse ports already created

        // Disconnect sink in anticipation of connecting to another net
        EDIFHierPortInst snkPortInst2 = netlist.getHierPortInstFromName(TEST_SNK2);
        snkPortInst2.getNet().removePortInst(snkPortInst2.getPortInst());

        // Count number of ports prior to connection to ensure no additional ports were
        // created
        List<Integer> portCounts = new ArrayList<>();
        List<EDIFCellInst> insts = snkPortInst2.getFullHierarchicalInst().getFullHierarchy();
        for (EDIFCellInst i : insts) {
            portCounts.add(i.getCellPorts().size());
        }

        if (netToPin) {
            EDIFTools.connectPortInstsThruHier(srcPortInst.getHierarchicalNet(), snkPortInst2,
                    UNIQUE_SUFFIX);
        } else {
            EDIFTools.connectPortInstsThruHier(srcPortInst, snkPortInst2, UNIQUE_SUFFIX);
        }

        // Ensure no additional ports were created
        for (int i = 0; i < insts.size(); i++) {
            EDIFCellInst inst = insts.get(i);
            Assertions.assertEquals(portCounts.get(i), inst.getCellPorts().size());
        }

        Assertions.assertEquals(snkPortInst.getNet(), snkPortInst2.getNet());
    }

    @Test
    public void testConnectPortInstsThruHierNet() {
        Design d = Design.readCheckpoint(RapidWrightDCP.getPath("bnn.dcp"), true);
        EDIFNetlist netlist = d.getNetlist();
        boolean includeSrcs = true;
        boolean includeSnks = false;

        // Test connecting a source in a low hierarchical cell to a unconnected net in at the root
        //   [pin] 'bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[5]/Q' --> 
        //   [net] 'test_net'
        String netName = "test_net";
        d.getTopEDIFCell().createNet(netName);
        EDIFHierNet net = netlist.getHierNetFromName(netName);
        EDIFHierPortInst pin = netlist.getHierPortInstFromName("bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[5]/Q");
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        EDIFTools.connectPortInstsThruHier(net, pin, "test_connect");
        Assertions.assertEquals(1, net.getNet().getPortInsts().size());
        List<EDIFHierPortInst> leafPins = net.getLeafHierPortInsts(includeSrcs, includeSnks);
        Assertions.assertEquals(1, leafPins.size());
        Assertions.assertEquals(pin.toString(), leafPins.get(0).toString());
        // Needed to punch a new port ...
        Assertions.assertEquals(3, pin.getNet().getPortInsts().size());
        Assertions.assertTrue(pin.getHierarchicalNet().getPortInsts().stream().anyMatch(
                // ... upwards from the pin
                ehpi -> ehpi.toString().equals("bd_0_i/hls_inst/inst/test_connect")
        ));


        // Test connecting a source in a low hierarchical cell to an unconnected net in another (separate) low hierarchical cell
        //   [pin] 'bd_0_i/hls_inst/inst/grp_bin_dense_fu_523/ram_reg_bram_0_i_6__4/O' -->
        //   [net] 'bd_0_i/hls_inst/inst/wt_mem_V_U/top_wt_mem_V_ram_U/test_net2'
        netName = "test_net2";
        EDIFHierCellInst targetInst = netlist.getHierCellInstFromName("bd_0_i/hls_inst/inst/wt_mem_V_U/top_wt_mem_V_ram_U");
        targetInst.getCellType().createNet(netName);
        net = targetInst.getNet(netName);
        pin = netlist.getHierPortInstFromName("bd_0_i/hls_inst/inst/grp_bin_dense_fu_523/ram_reg_bram_0_i_6__4/O");
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        EDIFTools.connectPortInstsThruHier(net, pin, "test_connect2");
        Assertions.assertEquals(1, net.getNet().getPortInsts().size());
        leafPins = net.getLeafHierPortInsts(includeSrcs, includeSnks);
        Assertions.assertEquals(1, leafPins.size());
        Assertions.assertEquals(pin.toString(), leafPins.get(0).toString());
        // Re-used the existing port
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());

        includeSrcs = false;
        includeSnks = true;

        // Test connecting a sink in a low hierarchical cell to a unconnected net in at the root
        //   [net] 'test_net3' -->
        //   [pin] 'bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[5]/D'
        netName = "test_net3";
        d.getTopEDIFCell().createNet(netName);
        net = netlist.getHierNetFromName(netName);
        Assertions.assertEquals(0, net.getNet().getPortInsts().size());
        pin = netlist.getHierPortInstFromName("bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[5]/D");
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        ECOTools.disconnectNet(d, pin);
        Assertions.assertNull(pin.getNet());
        EDIFTools.connectPortInstsThruHier(net, pin, "test_connect3");
        // Needed to punch a new port
        Assertions.assertEquals(1, net.getNet().getPortInsts().size());
        Assertions.assertTrue(net.getPortInsts().stream().anyMatch(
                // ... downwards from the net
                ehpi -> ehpi.toString().equals("bd_0_i/test_connect3")
        ));


        leafPins = net.getLeafHierPortInsts(includeSrcs, includeSnks);
        Assertions.assertEquals(1, leafPins.size());
        Assertions.assertEquals(pin.toString(), leafPins.get(0).toString());

        // Needed to punch a new port
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        Assertions.assertTrue(pin.getHierarchicalNet().getPortInsts().stream().anyMatch(
                // ... upwards from the pin
                ehpi -> ehpi.toString().equals("bd_0_i/hls_inst/inst/test_connect3")
        ));

        // Test connecting a sink in a low hierarchical cell to an unconnected net in
        // another (separate) low hierarchical cell
        //   [net] 'bd_0_i/hls_inst/inst/wt_mem_V_U/top_wt_mem_V_ram_U/test_net4' -->
        //   [pin] 'bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[4]/D'
        netName = "test_net4";
        targetInst.getCellType().createNet(netName);
        net = targetInst.getNet(netName);
        Assertions.assertEquals(0, net.getNet().getPortInsts().size());
        pin = netlist.getHierPortInstFromName("bd_0_i/hls_inst/inst/add_ln180_1_reg_1471_reg[4]/D");
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        ECOTools.disconnectNet(d, pin);
        Assertions.assertNull(pin.getNet());
        EDIFTools.connectPortInstsThruHier(net, pin, "test_connect4");
        // Needed to punch a new port
        Assertions.assertEquals(1, net.getNet().getPortInsts().size());
        Assertions.assertTrue(net.getPortInsts().stream().anyMatch(
                // ... upwards from the net
                ehpi -> ehpi.toString().equals("bd_0_i/hls_inst/inst/wt_mem_V_U/top_wt_mem_V_ram_U/test_connect4")
        ));

        leafPins = net.getLeafHierPortInsts(includeSrcs, includeSnks);
        Assertions.assertEquals(1, leafPins.size());
        Assertions.assertEquals(pin.toString(), leafPins.get(0).toString());

        // Needed to punch a new port
        Assertions.assertEquals(2, pin.getNet().getPortInsts().size());
        Assertions.assertTrue(pin.getHierarchicalNet().getPortInsts().stream().anyMatch(
                // ... downwards from the pin
                ehpi -> ehpi.toString().equals("bd_0_i/hls_inst/inst/wt_mem_V_U/test_connect4")
        ));
    }
    
    
    @Test
    public void testCreateNewNetlist() {
        Design d = Design.readCheckpoint(RapidWrightDCP.getPath("bnn.dcp"), true);
        EDIFHierCellInst inst = d.getNetlist().getHierCellInstFromName("bd_0_i/hls_inst/inst/dmem_V_U");

        EDIFNetlist newNetlist = EDIFTools.createNewNetlist(inst.getInst());
        EDIFTools.ensureCorrectPartInEDIF(newNetlist, d.getPartName());
        Design d2 = new Design(newNetlist);
        d2.setAutoIOBuffers(false);
        d2.setDesignOutOfContext(true);

        List<EDIFHierCellInst> goldChildren = d.getNetlist().getAllLeafDescendants(inst);
        List<EDIFHierCellInst> testChildren = d2.getNetlist().getAllLeafDescendants("");

        Assertions.assertEquals(goldChildren.size(), testChildren.size());
    }

    @Test
    void testRename() {
        //This test string contains multi-byte characters. We cannot encode it directly as a string here, because
        //source code encoding varies between platforms.
        byte[] special = new byte[]{
                (byte)0x65, (byte)0x6d, (byte)0x6f, (byte)0x6a, (byte)0x69, (byte)0x5f, (byte)0xf0,
                (byte)0x9f, (byte)0x98, (byte)0x8b, (byte)0xf0, (byte)0x9f, (byte)0x8e, (byte)0x9b,
                (byte)0xef, (byte)0xb8, (byte)0x8f
        };
        String unicodeStr = new String(special, StandardCharsets.UTF_8);
        Assertions.assertEquals("emoji______", EDIFTools.makeNameEDIFCompatible(unicodeStr));
        Assertions.assertEquals("&_", EDIFTools.makeNameEDIFCompatible(" "));
    }

    @Test
    public void testUniqueifyNetlist() {
        final EDIFNetlist netlist = EDIFTools.createNewNetlist("test");
        Design design = new Design("test", Device.PYNQ_Z1);
        design.setNetlist(netlist);

        EDIFCell top = netlist.getTopCell();
        EDIFCell foo = new EDIFCell(netlist.getWorkLibrary(), "foo");
        EDIFCell bar = new EDIFCell(netlist.getWorkLibrary(), "bar");
        EDIFCell baz = new EDIFCell(netlist.getWorkLibrary(), "baz");

        bar.createChildCellInst("baz1", baz);
        bar.createChildCellInst("baz2", baz);

        foo.createChildCellInst("bar1", bar);
        foo.createChildCellInst("bar2", bar);

        top.createChildCellInst("foo1", foo);
        top.createChildCellInst("foo2", foo);

        Assertions.assertTrue(EDIFTools.uniqueifyNetlist(design));

        for (Entry<EDIFLibrary, Map<EDIFCell, List<EDIFHierCellInst>>> e :
                                            EDIFTools.createCellInstanceMap(netlist).entrySet()) {
            if (e.getKey().isHDIPrimitivesLibrary()) continue;
            for (Entry<EDIFCell, List<EDIFHierCellInst>> e2 : e.getValue().entrySet()) {
                Assertions.assertEquals(e2.getValue().size(), 1);
            }
        }

        Assertions.assertFalse(EDIFTools.uniqueifyNetlist(design));
    }

    @Test
    public void testCreateUniqueNet() {
        Design design = new Design("test", Device.AWS_F1);
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();

        String netName = "foo";
        Assertions.assertEquals(netName, EDIFTools.createUniqueNet(top, netName).getName());

        String newNet1 = EDIFTools.createUniqueNet(top, netName).getName();
        Assertions.assertNotEquals(newNet1, netName);
        Assertions.assertTrue(newNet1.matches(netName + "_rw_created\\d+"));
        String newNet2 = EDIFTools.createUniqueNet(top, netName).getName();
        Assertions.assertNotEquals(newNet2, netName);
        Assertions.assertNotEquals(newNet2, newNet1);
        Assertions.assertTrue(newNet2.matches(netName + "_rw_created\\d+"));

        // Check that creating a net with the same name as an existing port is allowed.
        String portName = "bar";
        top.createPort(portName, EDIFDirection.INPUT, 1);
        Assertions.assertEquals(portName, EDIFTools.createUniqueNet(top, portName).getName());

        // Canary to check that creating a net with the same name as the root name of an existing bus net
        // -- designating by the existence of at least one bus[\d+] -- is allowed.
        // (Even though doing so may cause Vivado an issue.)
        String busNetName = "baz";
        top.createNet(busNetName + "[999]");
        Assertions.assertEquals(busNetName, EDIFTools.createUniqueNet(top, busNetName).getName());
    }

    @Test
    public void testCreateUniquePort() {
        Design design = new Design("test", Device.AWS_F1);
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell top = netlist.getTopCell();

        // Single-bit port
        String portName = "foo";
        Assertions.assertEquals(portName, EDIFTools.createUniquePort(top, portName, EDIFDirection.INPUT, 1).getName());

        // Multi-bit bus port
        int busPortWidth = 16;
        String busPortBaseName = "bar";
        String busPortName = busPortBaseName + "[" + (busPortWidth-1) + ":0]";
        Assertions.assertEquals(busPortName, EDIFTools.createUniquePort(top, busPortName, EDIFDirection.INPUT, 16).getName());

        // Check that creating a new port with the same basename as a port gets uniquified
        String slicedPortName = busPortBaseName + "[17]";
        String newPort1 = EDIFTools.createUniquePort(top, slicedPortName, EDIFDirection.INPUT, 1).getName();
        Assertions.assertNotEquals(newPort1, slicedPortName);
        Assertions.assertTrue(newPort1.matches(Pattern.quote(slicedPortName) + "_rw_created\\d+"));
        String newPort2 = EDIFTools.createUniquePort(top, slicedPortName, EDIFDirection.OUTPUT, 1).getName();
        Assertions.assertNotEquals(newPort2, slicedPortName);
        Assertions.assertNotEquals(newPort2, newPort1);
        Assertions.assertTrue(newPort2.matches(Pattern.quote(slicedPortName) + "_rw_created\\d+"));
    }

    @Test
    public void testCreateFlatNetlist() {
        Design d = RapidWrightDCP.loadDCP("picoblaze_2022.2.dcp");
        int leaves = d.getNetlist().getAllLeafHierCellInstances().size();
        EDIFNetlist flatNetlist = EDIFTools.createFlatNetlist(d.getNetlist(), d.getPartName());
        Assertions.assertTrue(flatNetlist.getHierCellInstFromName("your_program").getCellType().isLeafCellOrBlackBox());
        Assertions.assertEquals(445, flatNetlist.getAllLeafHierCellInstances().size());
        // The flat top cell instantiates primitives (with macros as primitives) and black boxes
        Collection<EDIFCellInst> flatInsts = flatNetlist.getTopCell().getCellInsts();
        Assertions.assertEquals(321, flatInsts.stream()
                .filter(i -> i.getCellType().getLibrary().isHDIPrimitivesLibrary()).count());
        Assertions.assertEquals(322, flatInsts.size());
        // The netlist that was flattened keeps its macros expanded
        Assertions.assertEquals(leaves, d.getNetlist().getAllLeafHierCellInstances().size());
    }

    @ParameterizedTest
    @CsvSource({"source,false", "source,true", "VCC,false", "VCC,true", "GND,false", "GND,true"})
    public void testCreateFlatNetlistScalarOutput(String sourceType, boolean hierarchical) {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top", false);
        EDIFCell top = netlist.getTopCell();
        EDIFPort output = top.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCell source = new EDIFCell(sourceType.equals("source")
                ? netlist.getWorkLibrary() : netlist.getHDIPrimitivesLibrary(), sourceType);
        String sourcePort = sourceType.equals("VCC") ? "P" : sourceType.equals("GND") ? "G" : "O";
        source.createPort(sourcePort, EDIFDirection.OUTPUT, 1);

        EDIFCell parent = top;
        EDIFNet net = top.createNet("outside");
        net.createPortInst(output);
        if (hierarchical) {
            parent = new EDIFCell(netlist.getWorkLibrary(), "module");
            parent.createPort("O", EDIFDirection.OUTPUT, 1);
            EDIFCellInst mid = top.createChildCellInst("mid", parent);
            net.createPortInst("O", mid);
            net = parent.createNet("inside");
            net.createPortInst(parent.getPort("O"));
        }
        EDIFCellInst driver = parent.createChildCellInst("g", source);
        net.createPortInst(sourcePort, driver);

        EDIFNetlist flatNetlist = EDIFTools.createFlatNetlist(netlist, "xc7a35tcpg236-1");
        EDIFCell flatTop = flatNetlist.getTopCell();
        EDIFNet flatOutput = flatTop.getPort("O").getInternalNet();
        String driverName = sourceType.equals("source") ? (hierarchical ? "mid/g" : "g") : sourceType;
        EDIFPortInst flatDriver = flatTop.getCellInst(driverName).getPortInst(sourcePort);
        Assertions.assertNotNull(flatOutput);
        Assertions.assertSame(flatDriver.getNet(), flatOutput);
        Assertions.assertEquals(2, flatOutput.getPortInsts().size());
    }

    /**
     * In the provided directory, it will create 3 files: (1) <name>.dcp, (2)
     * <name>.edf, (3) dummy.edn. This is to simulate a DCP that contains encrypted
     * cells.
     * 
     * @param dir         Destination directory to write the three files
     * @param testDCPName Name of the test DCP to read from the RapidWrightDCP
     *                    directory.
     * @return The path to the resulting DCP.
     */
    public static Path createEncryptedDCPExample(Path dir, String testDCPName, String cellName) {
        Path dcp = RapidWrightDCP.getPath(testDCPName);
        Design tmp = Design.readCheckpoint(dcp, true);
        Path edf = dir.resolve(testDCPName.replace(".dcp", ".edf"));
        tmp.getNetlist().exportEDIF(edf);
        String dummyEDN = cellName + ".edn";
        Path copyDCP = dir.resolve(testDCPName);
        FileTools.copyFile(dcp.toString(), copyDCP.toString());
        FileTools.writeStringToTextFile("Dummy EDN", dir.resolve(dummyEDN).toString());
        return copyDCP;
    }

    public static final String PICOBLAZE_BB_CELLNAME = "ram_4096x8_bb";

    @Test
    public void testCopyEDNOnDCPWrite(@TempDir Path dir) {
        Path srcDir = dir.resolve("src");
        FileTools.makeDir(srcDir.toString());
        Path dcp = createEncryptedDCPExample(srcDir, "picoblaze_2022.2.dcp", PICOBLAZE_BB_CELLNAME);
        Path edf = srcDir.resolve(dcp.getFileName().toString().replace(".dcp", ".edf"));
        Path edn = srcDir.resolve(PICOBLAZE_BB_CELLNAME + ".edn");

        Design d = Design.readCheckpoint(dcp, edf);

        Assertions.assertEquals(1, d.getNetlist().getEncryptedCells().size());

        Params.RW_COPY_EDNS_ON_DCP_WRITE = true;

        d.writeCheckpoint(dir.resolve(dcp.getFileName()));
        Assertions.assertTrue(Files.exists(dir.resolve(edn.getFileName())));

        Path tclLoadScript = dir
                .resolve(dcp.getFileName().toString().replace(".dcp", EDIFTools.LOAD_TCL_SUFFIX));
        Assertions.assertTrue(Files.exists(tclLoadScript));

        boolean hasDummyEDN = false;
        for (String line : FileTools.getLinesFromTextFile(tclLoadScript.toString())) {
            if (line.contains("read_edif") && line.contains(edn.getFileName().toString())) {
                hasDummyEDN = true;
                break;
            }
        }
        Assertions.assertTrue(hasDummyEDN);

    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    public void testTclLoadScriptLinksOutOfContext(boolean outOfContext, @TempDir Path dir) {
        EDIFNetlist netlist = EDIFTools.createNewNetlist("top");
        List<String> encryptedCells = new ArrayList<>();
        encryptedCells.add(dir.resolve("encrypted.edn").toString());
        netlist.addEncryptedCells(encryptedCells);
        Path dcp = dir.resolve("top.dcp");

        EDIFTools.writeTclLoadScriptForPartialEncryptedDesigns(netlist, dcp, "xcvu3p-ffvc1517-2-e", outOfContext);

        List<String> lines = FileTools.getLinesFromTextFile(
                dir.resolve("top" + EDIFTools.LOAD_TCL_SUFFIX).toString());
        Assertions.assertEquals("link_design -part xcvu3p-ffvc1517-2-e" + (outOfContext ? " -mode out_of_context" : ""),
                lines.get(lines.size() - 1));
    }

    @Test
    public void testEnsurePreservedInterfaceVivado(@TempDir Path dir) {
        Design design = RapidWrightDCP.loadDCP("bnn.dcp");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell topCell = netlist.getTopCell();

        topCell.renamePort("dmem_i_V_ce0", "test_port[0]");
        topCell.renamePort("kh_i_V_ce0", "test_port[1]");
        topCell.renamePort("wt_i_V_ce0", "test_port[2]");

        VivadoToolsHelper.assertPortCountAfterRoundTripInVivado(design, dir, false);
        EDIFTools.ensurePreservedInterfaceVivado(design.getNetlist());
        VivadoToolsHelper.assertPortCountAfterRoundTripInVivado(design, dir, true);
    }

    @Test
    public void testRemoveVivadoBusPreventionAnnotations(@TempDir Path dir) {
        Design design = RapidWrightDCP.loadDCP("bnn.dcp");
        EDIFNetlist netlist = design.getNetlist();
        EDIFCell topCell = netlist.getTopCell();

        topCell.renamePort("dmem_i_V_ce0", EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE + "test_port[0]");
        topCell.renamePort("kh_i_V_ce0", EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE + "test_port[1]");
        topCell.renamePort("wt_i_V_ce0", EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE + "test_port[2]");

        EDIFTools.removeVivadoBusPreventionAnnotations(design.getNetlist());
        EDIFPort testPort0 = topCell.getPort("test_port[0]");
        Assertions.assertNotNull(testPort0);
        Assertions.assertFalse(testPort0.getName().startsWith(EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE));
        EDIFPort testPort1 = topCell.getPort("test_port[1]");
        Assertions.assertNotNull(testPort1);
        Assertions.assertFalse(testPort1.getName().startsWith(EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE));
        EDIFPort testPort2 = topCell.getPort("test_port[2]");
        Assertions.assertNotNull(testPort2);
        Assertions.assertFalse(testPort2.getName().startsWith(EDIFTools.VIVADO_PRESERVE_PORT_INTERFACE));
    }

    @SuppressWarnings("unchecked")
    @Test
    public void testWriteEDIFFilterUnrelatedEDNFiles(@TempDir Path dir)
            throws NoSuchFieldException, SecurityException, IllegalArgumentException,
            IllegalAccessException {
        String name = "picoblaze_ooc_X10Y235.dcp";
        Path dcp = dir.resolve(name);
        Path edf = dir.resolve(name.replace(".dcp", ".edf"));
        Path edn = dir.resolve("fake.edn");
        Design d = RapidWrightDCP.loadDCP(name);
        d.writeCheckpoint(dcp);
        // All our test DCPs have unencrypted EDIF inside, we need to create an external
        // one
        d.getNetlist().exportEDIF(edf);
        FileTools.writeStringToTextFile("Fake EDIF", edn.toString());

        // We need to read an external EDIF in order to trigger the .edn search
        // When provided with an external EDIF, RapidWright will look for encrypted cells in the same directory as the 
        // .edn file, keeping a record of possible encrypted cells as it goes.  
        d = Design.readCheckpoint(dcp, edf);

        {
            Field encCellsList = EDIFNetlist.class.getDeclaredField("encryptedCells");
            encCellsList.setAccessible(true);
            Assertions.assertEquals(1, ((List<String>) encCellsList.get(d.getNetlist())).size());
        }

        String outputName = "test";
        Path loadScript = dir.resolve(outputName + EDIFTools.LOAD_TCL_SUFFIX);
        d.writeCheckpoint(dir.resolve(outputName + ".dcp"));
        Assertions.assertFalse(Files.exists(loadScript));
    }

    @Test
    public void testGetUnambiguousHierarchicalNetName() {
        EDIFNetlist nl = EDIFTools.createNewNetlist("top");
        EDIFLibrary prims = nl.getHDIPrimitivesLibrary();
        EDIFCell lut1 = new EDIFCell(prims, "LUT1");
        lut1.createPort("I0", EDIFDirection.INPUT, 1);
        lut1.createPort("O", EDIFDirection.OUTPUT, 1);
        EDIFCell fdre = new EDIFCell(prims, "FDRE");
        fdre.createPort("D", EDIFDirection.INPUT, 1);
        fdre.createPort("Q", EDIFDirection.OUTPUT, 1);

        EDIFLibrary work = nl.getWorkLibrary();
        EDIFCell leaf = new EDIFCell(work, "leaf_cell");
        EDIFPort leafSig = leaf.createPort("sig[2:0]", EDIFDirection.INPUT, 3);
        EDIFCellInst ff0 = leaf.createChildCellInst("ff0", fdre);
        EDIFCellInst ff1 = leaf.createChildCellInst("ff1", fdre);
        EDIFCellInst ff2 = leaf.createChildCellInst("ff2", fdre);
        EDIFNet leafNet0 = leaf.createNet("sig[0]");
        leafNet0.createPortInst(leafSig, 2);
        leafNet0.createPortInst("D", ff0);
        EDIFNet leafNet1 = leaf.createNet("sig[1]");
        leafNet1.createPortInst(leafSig, 1);
        leafNet1.createPortInst("D", ff1);
        EDIFNet leafNet2 = leaf.createNet("sig[2]");
        leafNet2.createPortInst(leafSig, 0);
        leafNet2.createPortInst("D", ff2);

        EDIFCell mid = new EDIFCell(work, "mid_cell");
        EDIFPort midP = mid.createPort("p[2:0]", EDIFDirection.INPUT, 3);
        EDIFCellInst uLeaf = mid.createChildCellInst("u_leaf", leaf);
        EDIFNet midNet0 = mid.createNet("p[0]");
        midNet0.createPortInst(midP, 2);
        midNet0.createPortInst(leafSig, 2, uLeaf);
        EDIFNet midNet1 = mid.createNet("p[1]");
        midNet1.createPortInst(midP, 1);
        midNet1.createPortInst(leafSig, 1, uLeaf);
        EDIFNet midNet2 = mid.createNet("p[2]");
        midNet2.createPortInst(midP, 0);
        midNet2.createPortInst(leafSig, 0, uLeaf);

        EDIFCell top = nl.getTopCell();
        EDIFCellInst uMid = top.createChildCellInst("u_mid", mid);
        EDIFCellInst drv0 = top.createChildCellInst("drv0", lut1);
        EDIFCellInst drv1 = top.createChildCellInst("drv1", lut1);
        EDIFCellInst drv2 = top.createChildCellInst("drv2", lut1);
        EDIFCellInst drv3 = top.createChildCellInst("drv3", lut1);

        // Net 0: local name in top contains '/' and matches unrelated descendant u_mid/u_leaf/sig[1]
        EDIFNet topNet0 = top.createNet("u_mid/u_leaf/sig[1]");
        topNet0.createPortInst("O", drv0);
        topNet0.createPortInst(midP, 2, uMid);

        // Net 1: local name in top contains '/' but does NOT collide with any descendant net
        EDIFNet topNet1 = top.createNet("u_mid/u_leaf/sig[4]");
        topNet1.createPortInst("O", drv1);
        topNet1.createPortInst(midP, 1, uMid);

        // Net 2: local name in top contains '/' and matches descendant u_mid/u_leaf/sig[2],
        // which is an alias of the SAME physical net (not shadowed)
        EDIFNet topNet2 = top.createNet("u_mid/u_leaf/sig[2]");
        topNet2.createPortInst("O", drv2);
        topNet2.createPortInst(midP, 0, uMid);

        // Net 3: plain net without embedded '/'
        EDIFNet topNet3 = top.createNet("plain_net");
        topNet3.createPortInst("O", drv3);

        EDIFHierCellInst topHier = nl.getTopHierCellInst();
        EDIFHierNet hNet0 = new EDIFHierNet(topHier, topNet0);
        EDIFHierNet hNet1 = new EDIFHierNet(topHier, topNet1);
        EDIFHierNet hNet2 = new EDIFHierNet(topHier, topNet2);
        EDIFHierNet hNet3 = new EDIFHierNet(topHier, topNet3);

        Assertions.assertTrue(EDIFTools.hasEmbeddedHierSep(hNet0));
        Assertions.assertTrue(EDIFTools.hasEmbeddedHierSep(hNet1));
        Assertions.assertTrue(EDIFTools.hasEmbeddedHierSep(hNet2));
        Assertions.assertFalse(EDIFTools.hasEmbeddedHierSep(hNet3));

        // Confirm raw flat name for hNet0 is indeed shadowed by hNet1's child net
        EDIFHierNet rawResolved0 = nl.getHierNetFromName(hNet0.getHierarchicalNetName());
        Assertions.assertEquals(hNet1, nl.getParentNet(rawResolved0));

        // Shadowed net chooses the shallowest unambiguous alias ("u_mid/p[0]") and round-trips to hNet0
        String safe0 = EDIFTools.getUnambiguousHierarchicalNetName(nl, hNet0);
        Assertions.assertEquals("u_mid/p[0]", safe0);
        Assertions.assertEquals(hNet0, nl.getParentNet(nl.getHierNetFromName(safe0)));

        // Non-colliding embedded-slash net keeps its canonical name
        Assertions.assertEquals("u_mid/u_leaf/sig[4]",
                EDIFTools.getUnambiguousHierarchicalNetName(nl, hNet1));

        // Same-equivalence-class descendant match keeps its canonical name
        Assertions.assertEquals("u_mid/u_leaf/sig[2]",
                EDIFTools.getUnambiguousHierarchicalNetName(nl, hNet2));

        // Plain net fast path keeps its name
        Assertions.assertEquals("plain_net",
                EDIFTools.getUnambiguousHierarchicalNetName(nl, hNet3));

        // Verify EDIFTools.getPhysicalNet prefers the unambiguous alias even when an unrelated
        // physical net exists under the shadowed raw flat name.
        Design design = new Design("shadow_lookup_test", Device.AWS_F1);
        design.setNetlist(nl);
        com.xilinx.rapidwright.design.Net phys0 = design.createNet(safe0);
        phys0.setLogicalHierNet(hNet0);
        com.xilinx.rapidwright.design.Net physShadowing = design.createNet(hNet0.getHierarchicalNetName());
        physShadowing.setLogicalHierNet(hNet1);
        Assertions.assertSame(phys0, EDIFTools.getPhysicalNet(design, hNet0));
        // If phys0 is absent, do NOT return the unrelated shadowing net for hNet0
        design.removeNet(phys0);
        Assertions.assertNull(EDIFTools.getPhysicalNet(design, hNet0));

        // No-alternative-alias collision: a top-level local-only net named "u_mid/p[0]"
        // collides with descendant net u_mid/p[0] and has no alternate alias; getPhysicalNet
        // must still reject the unrelated child physical net rather than returning it.
        EDIFNet localShadowed = top.createNet("u_mid/p[0]");
        EDIFHierNet hLocalShadowed = new EDIFHierNet(topHier, localShadowed);
        Assertions.assertEquals("u_mid/p[0]", EDIFTools.getUnambiguousHierarchicalNetName(nl, hLocalShadowed));
        com.xilinx.rapidwright.design.Net physChild = design.createNet("u_mid/p[0]");
        physChild.setLogicalHierNet(hNet0);
        Assertions.assertNull(EDIFTools.getPhysicalNet(design, hLocalShadowed));

        // Reverse collision on the no-separator fast path: descendant u_mid's net "p[0]" has no
        // embedded separator, yet must NOT return a physical net named "u_mid/p[0]" owned by the
        // unrelated top-level net of that name.
        EDIFHierNet hMidP0 = new EDIFHierNet(topHier.getChild(uMid), midNet0);
        Assertions.assertFalse(EDIFTools.hasEmbeddedHierSep(hMidP0));
        Assertions.assertSame(physChild, EDIFTools.getPhysicalNet(design, hMidP0));
        physChild.setLogicalHierNet(hLocalShadowed);
        Assertions.assertNull(EDIFTools.getPhysicalNet(design, hMidP0));

        // Relative hierarchy whose first instance embeds '/' must be detected by hasEmbeddedHierSep.
        EDIFCell relCell = new EDIFCell(work, "rel_cell");
        EDIFNet relNet = relCell.createNet("sig");
        EDIFCellInst relInst = top.createChildCellInst("a/b", relCell);
        EDIFHierCellInst relHier = EDIFHierCellInst.createRelative(relInst);
        Assertions.assertFalse(relHier.isAbsolute());
        Assertions.assertTrue(EDIFTools.hasEmbeddedHierSep(new EDIFHierNet(relHier, relNet)));
    }
}
