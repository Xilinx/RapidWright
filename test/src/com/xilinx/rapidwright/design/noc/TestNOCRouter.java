/*
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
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
package com.xilinx.rapidwright.design.noc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SiteTypeEnum;

public class TestNOCRouter {

    private static void addBidirSwitchLink(NOCRouter.NocGraph g,
                                           String siteA, SiteTypeEnum typeA, String portA,
                                           String siteB, SiteTypeEnum typeB, String portB) {
        g.addLink(siteA, typeA, portA + "_out", siteB, typeB, portB + "_in");
        g.addLink(siteB, typeB, portB + "_out", siteA, typeA, portA + "_in");
    }

    private static void addMasterLink(NOCRouter.NocGraph g,
                                      String nmuSite, SiteTypeEnum nmuType,
                                      String swSite, SiteTypeEnum swType, String swPort) {
        g.addLink(nmuSite, nmuType, "req_out", swSite, swType, swPort + "_in");
        g.addLink(swSite, swType, swPort + "_out", nmuSite, nmuType, "resp_in");
    }

    private static void addSlaveLink(NOCRouter.NocGraph g,
                                     String nsuSite, SiteTypeEnum nsuType,
                                     String swSite, SiteTypeEnum swType, String swPort) {
        g.addLink(swSite, swType, swPort + "_out", nsuSite, nsuType, "req");
        g.addLink(nsuSite, nsuType, "resp", swSite, swType, swPort + "_in");
    }

    private static void addDdrPortLink(NOCRouter.NocGraph g,
                                       String ddrSite, SiteTypeEnum ddrType, int ddrPort,
                                       String swSite, SiteTypeEnum swType, String swPort) {
        g.addLink(swSite, swType, swPort + "_out", ddrSite, ddrType, "Port" + ddrPort + "_req");
        g.addLink(ddrSite, ddrType, "Port" + ddrPort + "_resp", swSite, swType, swPort + "_in");
    }

    private static void assertRoutingTableConsistentAndDeadlockFree(NOCDesign noc) {
        assertRoutingTableConsistentAndDeadlockFree(noc, true);
    }

    private static void assertRoutingTableConsistentAndDeadlockFree(NOCDesign noc, boolean requireAllRouted) {
        // 1. Every switch forwards to at most one outPort per destination endpoint.
        Map<String, String> switchDestToOut = new HashMap<String, String>();
        // 2. Per-VC Channel Dependency Graph (CDG) must be a DAG.
        Map<Integer, Map<String, Set<String>>> cdgByVc = new HashMap<Integer, Map<String, Set<String>>>();

        for (NOCConnection conn : noc.getAllConnections()) {
            if (requireAllRouted) {
                Assertions.assertTrue(conn.isRouted());
            } else if (!conn.isRouted()) {
                continue;
            }
            for (NOCChannel ch : conn.getChannels().values()) {
                List<String> path = ch.getChannelPath();
                Assertions.assertNotNull(path);
                Assertions.assertTrue(path.size() >= 2 && (path.size() % 2) == 0);
                String destEndpoint = path.get(path.size() - 1);
                Map<String, Set<String>> cdg = cdgByVc.computeIfAbsent(
                        Integer.valueOf(ch.getVc()), k -> new HashMap<String, Set<String>>());

                String prevEdge = null;
                for (int i = 0; i < path.size(); i += 2) {
                    String srcPin = path.get(i);
                    String dstPin = path.get(i + 1);
                    String edge = srcPin + "->" + dstPin;
                    if (prevEdge != null) {
                        cdg.computeIfAbsent(prevEdge, k -> new HashSet<String>()).add(edge);
                        String swSite = srcPin.substring(0, srcPin.indexOf('/'));
                        String outPort = srcPin.substring(srcPin.indexOf('/') + 1);
                        String key = swSite + "|" + destEndpoint;
                        String existing = switchDestToOut.get(key);
                        if (existing != null) {
                            Assertions.assertEquals(existing, outPort,
                                    "Switch routing table conflict at " + key);
                        } else {
                            switchDestToOut.put(key, outPort);
                        }
                    }
                    prevEdge = edge;
                }
            }
        }

        // Cycle check via 3-color DFS per VC.
        for (Map.Entry<Integer, Map<String, Set<String>>> e : cdgByVc.entrySet()) {
            Map<String, Set<String>> adj = e.getValue();
            Map<String, Integer> color = new HashMap<String, Integer>();
            for (String node : adj.keySet()) {
                if (!color.containsKey(node)) {
                    Assertions.assertFalse(hasCycleDfs(node, adj, color),
                            "Deadlock cycle detected in CDG for VC " + e.getKey());
                }
            }
        }
    }

    private static boolean hasCycleDfs(String u, Map<String, Set<String>> adj, Map<String, Integer> color) {
        color.put(u, Integer.valueOf(1));
        Set<String> nexts = adj.get(u);
        if (nexts != null) {
            for (String v : nexts) {
                Integer c = color.get(v);
                if (c != null && c.intValue() == 1) {
                    return true;
                }
                if (c == null && hasCycleDfs(v, adj, color)) {
                    return true;
                }
            }
        }
        color.put(u, Integer.valueOf(2));
        return false;
    }

    @Test
    public void testPinMappingAndTurnRules() {
        Assertions.assertEquals("req_out", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NMU512, "TO_NOC", false));
        Assertions.assertEquals("resp_in", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NMU512, "FROM_NOC", true));
        Assertions.assertEquals("req", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NSU512, "FROM_NOC", true));
        Assertions.assertEquals("resp", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NSU512, "TO_NOC", false));
        Assertions.assertEquals("Port0_req", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.DDRMC5E, "FROM_NOC_0", true));
        Assertions.assertEquals("Port1_resp", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.DDRMC5E, "TO_NOC_1", false));
        Assertions.assertEquals("port3_in", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NPS5555, "IN_3", true));
        Assertions.assertEquals("port5_out", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_NPS6X, "OUT_5", false));
        Assertions.assertEquals("portSideA0_in", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_XBR4X2, "IN_DMC_0", true));
        Assertions.assertEquals("portSideB2_out", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC2_XBR4X2, "OUT_2", false));
        Assertions.assertEquals("port0_in", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC_NCRB, "IN0_NOC_VALID_0", true));
        Assertions.assertEquals("port1_out", NOCRouter.mapDevicePinToNocPort(SiteTypeEnum.NOC_NPS5555, "OUT_1_NOC_VALID_0", false));

        // U-turns are forbidden on NPS switches
        Assertions.assertFalse(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_NPS5555, "port1_in", "port1_out"));
        Assertions.assertTrue(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_NPS5555, "port1_in", "port2_out"));

        // NCRB / NIDB are straight-through per lane
        Assertions.assertTrue(NOCRouter.isValidTurn(SiteTypeEnum.NOC_NCRB, "port0_in", "port0_out"));
        Assertions.assertFalse(NOCRouter.isValidTurn(SiteTypeEnum.NOC_NCRB, "port0_in", "port1_out"));
        Assertions.assertTrue(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_NIDBH, "port1_in", "port1_out"));
        Assertions.assertFalse(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_NIDBH, "port1_in", "port0_out"));

        // XBR4X2 bridges SideA <-> SideB only
        Assertions.assertTrue(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_XBR4X2, "portSideB3_in", "portSideA0_out"));
        Assertions.assertTrue(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_XBR4X2, "portSideA1_in", "portSideB0_out"));
        Assertions.assertFalse(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_XBR4X2, "portSideB0_in", "portSideB1_out"));
        Assertions.assertFalse(NOCRouter.isValidTurn(SiteTypeEnum.NOC2_XBR4X2, "portSideA0_in", "portSideA1_out"));
    }

    @Test
    public void testSyntheticRingRoutingDeadlockFreeAndTableConsistent() {
        // 2x2 switch ring: SW00 -- SW10 -- SW11 -- SW01 -- SW00
        NOCRouter.NocGraph g = new NOCRouter.NocGraph();
        addBidirSwitchLink(g, "NOC2_NPS5555_X0Y0", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_NPS5555_X1Y0", SiteTypeEnum.NOC2_NPS5555, "port0");
        addBidirSwitchLink(g, "NOC2_NPS5555_X1Y0", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_NPS5555_X1Y1", SiteTypeEnum.NOC2_NPS5555, "port0");
        addBidirSwitchLink(g, "NOC2_NPS5555_X1Y1", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_NPS5555_X0Y1", SiteTypeEnum.NOC2_NPS5555, "port0");
        addBidirSwitchLink(g, "NOC2_NPS5555_X0Y1", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_NPS5555_X0Y0", SiteTypeEnum.NOC2_NPS5555, "port0");

        String[] swNames = {"NOC2_NPS5555_X0Y0", "NOC2_NPS5555_X1Y0", "NOC2_NPS5555_X1Y1", "NOC2_NPS5555_X0Y1"};
        NOCDesign noc = new NOCDesign();
        noc.setFrequency(1000);

        List<NOCMaster> masters = new ArrayList<NOCMaster>();
        List<NOCSlave> slaves = new ArrayList<NOCSlave>();
        for (int i = 0; i < 4; i++) {
            String nmuSite = "NOC2_NMU512_X" + i + "Y0";
            String nsuSite = "NOC2_NSU512_X" + i + "Y0";
            addMasterLink(g, nmuSite, SiteTypeEnum.NOC2_NMU512, swNames[i], SiteTypeEnum.NOC2_NPS5555, "port2");
            addSlaveLink(g, nsuSite, SiteTypeEnum.NOC2_NSU512, swNames[i], SiteTypeEnum.NOC2_NPS5555, "port3");

            NOCMaster m = new NOCMaster();
            m.setName("M" + i);
            m.setComponentType(ComponentType.PL_NMU_2);
            m.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
            m.setAxiDataWidth(512);
            m.setReadTC(TrafficClass.BEST_EFFORT);
            m.setWriteTC(TrafficClass.BEST_EFFORT);
            m.setLocation(nmuSite);
            noc.addClient(m);
            masters.add(m);

            NOCSlave s = new NOCSlave();
            s.setName("S" + i);
            s.setComponentType(ComponentType.PL_NSU_2);
            s.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
            s.setAxiDataWidth(512);
            s.setLocation(nsuSite);
            noc.addClient(s);
            slaves.add(s);
        }

        // All-to-all connections around the ring (16 connections * 4 channels = 64 channels)
        for (NOCMaster m : masters) {
            for (NOCSlave s : slaves) {
                NOCConnection conn = new NOCConnection();
                conn.setSource(m);
                conn.setDest(s);
                conn.setPort("PORT0");
                conn.setCommType(CommunicationType.MEMORY_MAPPED_FULL);
                conn.setReadBandwidth(500);
                conn.setWriteBandwidth(500);
                conn.setReadLatency(300);
                conn.setWriteLatency(300);
                conn.setReadAverageBurst(16);
                conn.setWriteAverageBurst(16);
                noc.addConnection(conn);
            }
        }

        NOCRouter.Result res = NOCRouter.routeWithGraph(noc, g);
        Assertions.assertTrue(res.routed);
        Assertions.assertEquals(SolutionType.OPTIMAL, res.solutionType);
        Assertions.assertEquals(16, res.connectionsRouted);
        Assertions.assertEquals(64, res.channelsRouted);
        Assertions.assertEquals(0, res.unroutedChannels);
        assertRoutingTableConsistentAndDeadlockFree(noc);

        // Verify unique DestIDs across all 8 endpoints
        Set<Integer> destIds = new HashSet<Integer>();
        for (NOCClient c : noc.getClients().values()) {
            Assertions.assertTrue(destIds.add(Integer.valueOf(c.getDestID())),
                    "Duplicate DestId " + c.getDestID());
        }
        Assertions.assertEquals(8, destIds.size());
    }

    @Test
    public void testSyntheticCrossbarAndDdrPortsWithLaneSpreading() {
        // Two NMUs on NPS6X_Y2 -> parallel lanes (port4/port5) -> NPS6X_Y1 -> NPS5555 -> XBR4X2 -> DDRMC5E (PORT0 & PORT1)
        NOCRouter.NocGraph g = new NOCRouter.NocGraph();
        addMasterLink(g, "NOC2_NMU512_X0Y2", SiteTypeEnum.NOC2_NMU512, "NOC2_NPS6X_X0Y2", SiteTypeEnum.NOC2_NPS6X, "port0");
        addMasterLink(g, "NOC2_NMU512_X0Y1", SiteTypeEnum.NOC2_NMU512, "NOC2_NPS6X_X0Y1", SiteTypeEnum.NOC2_NPS6X, "port0");

        // Two parallel vertical links between NPS6X_X0Y2 and NPS6X_X0Y1
        addBidirSwitchLink(g, "NOC2_NPS6X_X0Y2", SiteTypeEnum.NOC2_NPS6X, "port4",
                "NOC2_NPS6X_X0Y1", SiteTypeEnum.NOC2_NPS6X, "port1");
        addBidirSwitchLink(g, "NOC2_NPS6X_X0Y2", SiteTypeEnum.NOC2_NPS6X, "port5",
                "NOC2_NPS6X_X0Y1", SiteTypeEnum.NOC2_NPS6X, "port2");

        // NPS6X_X0Y1 -> two NPS5555 switches -> XBR4X2 SideB0/SideB1 -> SideA0/SideA1 -> DDRMC5E
        addBidirSwitchLink(g, "NOC2_NPS6X_X0Y1", SiteTypeEnum.NOC2_NPS6X, "port4",
                "NOC2_NPS5555_X0Y0", SiteTypeEnum.NOC2_NPS5555, "port0");
        addBidirSwitchLink(g, "NOC2_NPS6X_X0Y1", SiteTypeEnum.NOC2_NPS6X, "port5",
                "NOC2_NPS5555_X1Y0", SiteTypeEnum.NOC2_NPS5555, "port0");
        addBidirSwitchLink(g, "NOC2_NPS5555_X0Y0", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_XBR4X2_X0Y0", SiteTypeEnum.NOC2_XBR4X2, "portSideB0");
        addBidirSwitchLink(g, "NOC2_NPS5555_X1Y0", SiteTypeEnum.NOC2_NPS5555, "port1",
                "NOC2_XBR4X2_X0Y0", SiteTypeEnum.NOC2_XBR4X2, "portSideB1");
        addDdrPortLink(g, "DDRMC5E_X0Y0", SiteTypeEnum.DDRMC5E, 0,
                "NOC2_XBR4X2_X0Y0", SiteTypeEnum.NOC2_XBR4X2, "portSideA0");
        addDdrPortLink(g, "DDRMC5E_X0Y0", SiteTypeEnum.DDRMC5E, 1,
                "NOC2_XBR4X2_X0Y0", SiteTypeEnum.NOC2_XBR4X2, "portSideA1");

        NOCDesign noc = new NOCDesign();
        noc.setFrequency(1000);

        NOCMaster m0 = new NOCMaster();
        m0.setName("nmu0");
        m0.setComponentType(ComponentType.PL_NMU_2);
        m0.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        m0.setAxiDataWidth(512);
        m0.setReadTC(TrafficClass.BEST_EFFORT);
        m0.setWriteTC(TrafficClass.BEST_EFFORT);
        m0.setLocation("NOC2_NMU512_X0Y2");
        noc.addClient(m0);

        NOCMaster m1 = new NOCMaster();
        m1.setName("nmu1");
        m1.setComponentType(ComponentType.PL_NMU_2);
        m1.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        m1.setAxiDataWidth(512);
        m1.setReadTC(TrafficClass.LOW_LATENCY);
        m1.setWriteTC(TrafficClass.LOW_LATENCY);
        m1.setLocation("NOC2_NMU512_X0Y1");
        noc.addClient(m1);

        NOCSlave ddr = new NOCSlave();
        ddr.setName("mc0");
        ddr.setComponentType(ComponentType.DDR5E);
        ddr.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        ddr.setPorts(new ArrayList<String>(Arrays.asList("PORT0", "PORT1")));
        ddr.setLocation("DDRMC5E_X0Y0");
        noc.addClient(ddr);

        // Connection 1: MM_ReadWrite to PORT0 (high read BW = 10000 MB/s)
        NOCConnection c0 = new NOCConnection();
        c0.setSource(m0);
        c0.setDest(ddr);
        c0.setPort("PORT0");
        c0.setCommType(CommunicationType.MEMORY_MAPPED_FULL);
        c0.setReadBandwidth(10000);
        c0.setWriteBandwidth(1000);
        c0.setReadLatency(300);
        c0.setWriteLatency(300);
        c0.setReadAverageBurst(64);
        c0.setWriteAverageBurst(16);
        noc.addConnection(c0);

        // Connection 2: MM_ReadOnly to PORT1 (high read BW = 10000 MB/s)
        NOCConnection c1 = new NOCConnection();
        c1.setSource(m1);
        c1.setDest(ddr);
        c1.setPort("PORT1");
        c1.setCommType(CommunicationType.MEMORY_MAPPED_READ);
        c1.setReadBandwidth(10000);
        c1.setWriteBandwidth(0);
        c1.setReadLatency(300);
        c1.setWriteLatency(300);
        c1.setReadAverageBurst(64);
        c1.setWriteAverageBurst(16);
        noc.addConnection(c1);

        NOCRouter.Result res = NOCRouter.routeWithGraph(noc, g);
        Assertions.assertTrue(res.routed);
        Assertions.assertEquals(SolutionType.OPTIMAL, res.solutionType);
        Assertions.assertEquals(2, res.connectionsRouted);
        Assertions.assertEquals(6, res.channelsRouted); // 4 (MM_ReadWrite) + 2 (MM_ReadOnly)
        Assertions.assertTrue(res.maxLinkUtilization <= 1.0,
                "Expected lane spreading to keep utilization <= 1.0, got " + res.maxLinkUtilization);
        assertRoutingTableConsistentAndDeadlockFree(noc);

        // Verify distinct DestIds for PORT0 and PORT1
        Assertions.assertNotEquals(ddr.getPortDestID("PORT0"), ddr.getPortDestID("PORT1"));
        // Verify LL uses VC 0/2 while BE uses VC 4/6 for READ_REQ/READ
        Assertions.assertEquals(4, c0.getChannels().get(ChannelType.READ_REQUEST).getVc());
        Assertions.assertEquals(6, c0.getChannels().get(ChannelType.READ).getVc());
        Assertions.assertEquals(0, c1.getChannels().get(ChannelType.READ_REQUEST).getVc());
        Assertions.assertEquals(2, c1.getChannels().get(ChannelType.READ).getVc());
    }

    @Test
    public void testRealGen2DeviceGraphAndRoundTrip() {
        Design d = new Design("noc2_router_test", "xc2ve3858");
        Device dev = d.getDevice();
        NOCRouter.NocGraph graph = NOCRouter.buildGraph(dev);
        Assertions.assertFalse(graph.links.isEmpty(), "Expected physical NoC2 links on xc2ve3858");

        Site nmuSite = firstConnectedSite(dev, SiteTypeEnum.NOC2_NMU512, graph);
        Site nsuSite = firstConnectedSite(dev, SiteTypeEnum.NOC2_NSU512, graph);
        Site ddrSite = firstConnectedSite(dev, SiteTypeEnum.DDRMC5E, graph);
        Assertions.assertNotNull(nmuSite);
        Assertions.assertNotNull(nsuSite);
        Assertions.assertNotNull(ddrSite);

        NOCDesign noc = new NOCDesign(d);
        d.setNOCDesign(noc);
        noc.setFrequency(1000);

        NOCMaster nmu = new NOCMaster();
        nmu.setName("top/nmu0");
        nmu.setComponentType(ComponentType.PL_NMU_2);
        nmu.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        nmu.setAxiDataWidth(512);
        nmu.setReadTC(TrafficClass.BEST_EFFORT);
        nmu.setWriteTC(TrafficClass.BEST_EFFORT);
        nmu.setLocation(nmuSite.getName());
        noc.addClient(nmu);

        NOCSlave nsu = new NOCSlave();
        nsu.setName("top/nsu0");
        nsu.setComponentType(ComponentType.PL_NSU_2);
        nsu.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        nsu.setAxiDataWidth(128);
        nsu.setLocation(nsuSite.getName());
        noc.addClient(nsu);

        NOCSlave ddr = new NOCSlave();
        ddr.setName("top/ddr0");
        ddr.setComponentType(ComponentType.DDR5E);
        ddr.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        ddr.setPorts(new ArrayList<String>(Arrays.asList("PORT0", "PORT1")));
        ddr.setMemParams(new TreeMap<String, String>());
        ddr.setLocation(ddrSite.getName());
        noc.addClient(ddr);

        for (String port : new String[] {"PORT0", "PORT1"}) {
            NOCConnection c = new NOCConnection();
            c.setSource(nmu);
            c.setDest(ddr);
            c.setPort(port);
            c.setCommType(CommunicationType.MEMORY_MAPPED_FULL);
            c.setReadBandwidth(2000);
            c.setWriteBandwidth(1000);
            c.setReadLatency(300);
            c.setWriteLatency(300);
            c.setReadAverageBurst(64);
            c.setWriteAverageBurst(16);
            noc.addConnection(c);
        }
        NOCConnection cNsu = new NOCConnection();
        cNsu.setSource(nmu);
        cNsu.setDest(nsu);
        cNsu.setPort("PORT0");
        cNsu.setCommType(CommunicationType.MEMORY_MAPPED_FULL);
        cNsu.setReadBandwidth(500);
        cNsu.setWriteBandwidth(500);
        cNsu.setReadLatency(300);
        cNsu.setWriteLatency(300);
        cNsu.setReadAverageBurst(4);
        cNsu.setWriteAverageBurst(4);
        noc.addConnection(cNsu);

        Assertions.assertTrue(NOCRouter.needsRouting(d));
        NOCRouter.Result res = NOCRouter.routeWithGraph(noc, graph);
        Assertions.assertTrue(res.routed);
        Assertions.assertEquals(SolutionType.OPTIMAL, res.solutionType);
        Assertions.assertEquals(3, res.connectionsRouted);
        Assertions.assertEquals(12, res.channelsRouted);
        Assertions.assertEquals(0, res.unroutedChannels);
        assertRoutingTableConsistentAndDeadlockFree(noc);
        Assertions.assertFalse(NOCRouter.needsRouting(d));

        // Verify NCR JSON serialization and reload
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        noc.writeSolution(out);
        JSONObject solJson = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        Assertions.assertEquals("OPTIMAL", solJson.getString("SolutionType"));
        Assertions.assertEquals(3, solJson.getJSONArray("Paths").length());
        JSONArray comps = solJson.getJSONArray("Components");
        Assertions.assertTrue(comps.length() > 10);

        // Reload into a fresh NOCDesign with the same traffic
        ByteArrayOutputStream trafficOut = new ByteArrayOutputStream();
        noc.writeTraffic(trafficOut);
        NOCDesign reloaded = new NOCDesign(d);
        reloaded.loadTraffic(new ByteArrayInputStream(trafficOut.toByteArray()));
        reloaded.loadSolution(new ByteArrayInputStream(out.toByteArray()));
        Assertions.assertEquals(SolutionType.OPTIMAL, reloaded.getSolutionType());
        Assertions.assertEquals(3, reloaded.getAllConnections().size());
        for (NOCConnection conn : reloaded.getAllConnections()) {
            Assertions.assertTrue(conn.isRouted());
            Assertions.assertEquals(4, conn.getChannels().size());
        }
    }

    @Test
    public void testHighIdPackingOver64Endpoints() {
        NOCRouter.NocGraph g = new NOCRouter.NocGraph();
        NOCDesign noc = new NOCDesign();
        noc.setFrequency(1000);
        // Create 80 endpoints across 20 switches (4 endpoints per switch)
        for (int sw = 0; sw < 20; sw++) {
            String swName = String.format("NOC2_NPS5555_X%02dY0", sw);
            if (sw > 0) {
                String prevSw = String.format("NOC2_NPS5555_X%02dY0", sw - 1);
                addBidirSwitchLink(g, prevSw, SiteTypeEnum.NOC2_NPS5555, "port1",
                        swName, SiteTypeEnum.NOC2_NPS5555, "port0");
            }
            for (int k = 0; k < 2; k++) {
                String mSite = String.format("NOC2_NMU512_X%02dY%d", sw, k);
                String sSite = String.format("NOC2_NSU512_X%02dY%d", sw, k);
                addMasterLink(g, mSite, SiteTypeEnum.NOC2_NMU512, swName, SiteTypeEnum.NOC2_NPS5555, "port2");
                addSlaveLink(g, sSite, SiteTypeEnum.NOC2_NSU512, swName, SiteTypeEnum.NOC2_NPS5555, "port3");
                NOCMaster m = new NOCMaster();
                m.setName("M_" + sw + "_" + k);
                m.setComponentType(ComponentType.PL_NMU_2);
                m.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
                m.setAxiDataWidth(128);
                m.setReadTC(TrafficClass.BEST_EFFORT);
                m.setWriteTC(TrafficClass.BEST_EFFORT);
                m.setLocation(mSite);
                noc.addClient(m);

                NOCSlave s = new NOCSlave();
                s.setName("S_" + sw + "_" + k);
                s.setComponentType(ComponentType.PL_NSU_2);
                s.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
                s.setAxiDataWidth(128);
                s.setLocation(sSite);
                noc.addClient(s);
            }
        }
        NOCConnection c = new NOCConnection();
        c.setSource(noc.getMasterClients().get("M_0_0"));
        c.setDest(noc.getSlaveClients().get("S_19_1"));
        c.setPort("PORT0");
        c.setCommType(CommunicationType.STREAM);
        c.setWriteBandwidth(100);
        c.setWriteLatency(300);
        c.setWriteAverageBurst(4);
        noc.addConnection(c);

        NOCRouter.Result res = NOCRouter.routeWithGraph(noc, g);
        Assertions.assertTrue(res.routed);
        Assertions.assertEquals(1, res.channelsRouted);

        Set<Integer> ids = new HashSet<Integer>();
        for (NOCClient cl : noc.getClients().values()) {
            int id = cl.getDestID();
            Assertions.assertTrue(id >= 0 && id <= 4095, "DestId out of 12-bit range: " + id);
            Assertions.assertTrue(ids.add(Integer.valueOf(id)), "Duplicate DestId: " + id);
        }
        Assertions.assertEquals(80, ids.size());
    }

    @Test
    public void testBandwidthPackingDeadlockValidationLocksAndUnresolved() {
        // 1. Sub-flit AXI bandwidth packing and payload-byte normalization:
        //    (a) 32-bit x 4-beat = 16 payload bytes = 1x 128-bit data flit
        NOCMaster m32 = new NOCMaster();
        m32.setName("m32");
        m32.setAxiDataWidth(32);
        NOCConnection bwConn = new NOCConnection();
        bwConn.setSource(m32);
        bwConn.setWriteBandwidth(400);
        bwConn.setWriteAverageBurst(4);
        bwConn.setReadBandwidth(400);
        bwConn.setReadAverageBurst(4);
        Assertions.assertEquals(800, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE));
        Assertions.assertEquals(400, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE_RESPONSE));
        Assertions.assertEquals(400, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ));
        Assertions.assertEquals(400, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ_REQUEST));
        //    (b) 32-bit x 1-beat = 4 payload bytes carried in 16-byte flits -> 4x overhead
        bwConn.setWriteAverageBurst(1);
        bwConn.setReadAverageBurst(1);
        Assertions.assertEquals(3200, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE));
        Assertions.assertEquals(1600, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE_RESPONSE));
        Assertions.assertEquals(1600, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ));
        Assertions.assertEquals(1600, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ_REQUEST));
        //    (c) 512-bit x 5-beat = 320 payload bytes = 20 data flits -> ceil(20/16) = 2 packets
        m32.setAxiDataWidth(512);
        bwConn.setWriteBandwidth(3200);
        bwConn.setWriteAverageBurst(5);
        bwConn.setReadBandwidth(3200);
        bwConn.setReadAverageBurst(5);
        Assertions.assertEquals(3520, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE));
        Assertions.assertEquals(320, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.WRITE_RESPONSE));
        Assertions.assertEquals(3200, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ));
        Assertions.assertEquals(320, NOCRouter.computeChannelRequiredBW(bwConn, ChannelType.READ_REQUEST));

        // 2. Directed 4-switch ring where 4th demand can only close a CDG cycle:
        //    fallback must reject the cycle rather than returning OPTIMAL with a cyclic CDG.
        NOCRouter.NocGraph ring = new NOCRouter.NocGraph();
        String[] sws = {"NOC2_NPS5555_X0Y0", "NOC2_NPS5555_X1Y0", "NOC2_NPS5555_X1Y1", "NOC2_NPS5555_X0Y1"};
        for (int i = 0; i < 4; i++) {
            ring.addLink(sws[i], SiteTypeEnum.NOC2_NPS5555, "port1_out",
                    sws[(i + 1) % 4], SiteTypeEnum.NOC2_NPS5555, "port0_in");
            String mSite = "NOC2_NMU512_X" + i + "Y0";
            String sSite = "NOC2_NSU512_X" + i + "Y0";
            ring.addLink(mSite, SiteTypeEnum.NOC2_NMU512, "req_out",
                    sws[i], SiteTypeEnum.NOC2_NPS5555, "port2_in");
            ring.addLink(sws[i], SiteTypeEnum.NOC2_NPS5555, "port3_out",
                    sSite, SiteTypeEnum.NOC2_NSU512, "req");
        }
        NOCDesign ringNoc = new NOCDesign();
        ringNoc.setFrequency(1000);
        for (int i = 0; i < 4; i++) {
            NOCMaster m = new NOCMaster();
            m.setName("RM" + i);
            m.setComponentType(ComponentType.PL_NMU_2);
            m.setProtocol(ProtocolType.AXI_STREAM);
            m.setAxiDataWidth(128);
            m.setWriteTC(TrafficClass.BEST_EFFORT);
            m.setLocation("NOC2_NMU512_X" + i + "Y0");
            ringNoc.addClient(m);
            NOCSlave s = new NOCSlave();
            s.setName("RS" + i);
            s.setComponentType(ComponentType.PL_NSU_2);
            s.setProtocol(ProtocolType.AXI_STREAM);
            s.setAxiDataWidth(128);
            s.setLocation("NOC2_NSU512_X" + i + "Y0");
            ringNoc.addClient(s);
        }
        for (int i = 0; i < 4; i++) {
            NOCConnection c = new NOCConnection();
            c.setSource(ringNoc.getMasterClients().get("RM" + i));
            c.setDest(ringNoc.getSlaveClients().get("RS" + ((i + 2) % 4)));
            c.setPort("PORT0");
            c.setCommType(CommunicationType.STREAM);
            c.setWriteBandwidth(100);
            c.setWriteLatency(300);
            c.setWriteAverageBurst(4);
            ringNoc.addConnection(c);
        }
        NOCRouter.Result ringRes = NOCRouter.routeWithGraph(ringNoc, ring);
        Assertions.assertFalse(ringRes.routed);
        Assertions.assertEquals(SolutionType.NO_SOLUTION, ringRes.solutionType);
        Assertions.assertEquals(1, ringRes.unroutedChannels);
        assertRoutingTableConsistentAndDeadlockFree(ringNoc, false);

        // 3. Unresolved endpoint location must fail with NO_SOLUTION (not silently OPTIMAL).
        NOCDesign unresNoc = new NOCDesign();
        unresNoc.setFrequency(1000);
        NOCMaster um = new NOCMaster();
        um.setName("UM");
        um.setComponentType(ComponentType.PL_NMU_2);
        um.setProtocol(ProtocolType.AXI_STREAM);
        um.setAxiDataWidth(128);
        um.setWriteTC(TrafficClass.BEST_EFFORT);
        um.setLocation(null);
        unresNoc.addClient(um);
        NOCSlave us = new NOCSlave();
        us.setName("US");
        us.setComponentType(ComponentType.PL_NSU_2);
        us.setProtocol(ProtocolType.AXI_STREAM);
        us.setAxiDataWidth(128);
        us.setLocation("NOC2_NSU512_X0Y0");
        unresNoc.addClient(us);
        NOCConnection uc = new NOCConnection();
        uc.setSource(um);
        uc.setDest(us);
        uc.setPort("PORT0");
        uc.setCommType(CommunicationType.STREAM);
        uc.setWriteBandwidth(100);
        uc.setWriteAverageBurst(4);
        unresNoc.addConnection(uc);
        NOCRouter.Result unresRes = NOCRouter.routeWithGraph(unresNoc, ring);
        Assertions.assertFalse(unresRes.routed);
        Assertions.assertEquals(SolutionType.NO_SOLUTION, unresRes.solutionType);
        Assertions.assertEquals(1, unresRes.unroutedChannels);

        // 4. Locked DestIDs and locked paths are preserved across re-routing, and DEADLOCKS /
        //    stale endpoint paths trigger needsRouting().
        NOCDesign lockNoc = new NOCDesign();
        lockNoc.setFrequency(1000);
        NOCMaster lm = new NOCMaster();
        lm.setName("LM");
        lm.setComponentType(ComponentType.PL_NMU_2);
        lm.setProtocol(ProtocolType.AXI_STREAM);
        lm.setAxiDataWidth(128);
        lm.setWriteTC(TrafficClass.BEST_EFFORT);
        lm.setLocation("NOC2_NMU512_X0Y0");
        lm.setDestID(0x240);
        lockNoc.addClient(lm);
        NOCSlave ls = new NOCSlave();
        ls.setName("LS");
        ls.setComponentType(ComponentType.PL_NSU_2);
        ls.setProtocol(ProtocolType.AXI_STREAM);
        ls.setAxiDataWidth(128);
        ls.setLocation("NOC2_NSU512_X1Y0");
        ls.setDestID(0x380);
        lockNoc.addClient(ls);
        NOCConnection lc = new NOCConnection();
        lc.setSource(lm);
        lc.setDest(ls);
        lc.setPort("PORT0");
        lc.setCommType(CommunicationType.STREAM);
        lc.setWriteBandwidth(100);
        lc.setWriteAverageBurst(4);
        lockNoc.addConnection(lc);
        lockNoc.setAllDestIDsLocked(true);
        NOCRouter.Result lockRes1 = NOCRouter.routeWithGraph(lockNoc, ring);
        Assertions.assertTrue(lockRes1.routed);
        Assertions.assertEquals(0x240, lm.getDestID());
        Assertions.assertEquals(0x380, ls.getDestID());
        List<String> lockedPath = new ArrayList<String>(
                lc.getChannels().get(ChannelType.WRITE).getChannelPath());
        lc.setPathLocked(true);
        NOCRouter.Result lockRes2 = NOCRouter.routeWithGraph(lockNoc, ring);
        Assertions.assertTrue(lockRes2.routed);
        Assertions.assertEquals(lockedPath, lc.getChannels().get(ChannelType.WRITE).getChannelPath());

        Design dummy = new Design("needs_routing_check", "xc2ve3858");
        dummy.setNOCDesign(lockNoc);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
        lockNoc.setSolutionType(SolutionType.DEADLOCKS);
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        lockNoc.setSolutionType(SolutionType.OPTIMAL);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
        // Stale path after client relocation
        ls.setLocation("NOC2_NSU512_X2Y0");
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        ls.setLocation("NOC2_NSU512_X1Y0");
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));

        // 5. Locked VC outside the channel's legal VC pair must fail routing (not accept or rewrite).
        lc.getChannels().get(ChannelType.WRITE).setVc(0); // VC 0 belongs to READ_REQUEST, not WRITE {1,5}
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        NOCRouter.Result badLockedVc = NOCRouter.routeWithGraph(lockNoc, ring);
        Assertions.assertFalse(badLockedVc.routed);
        Assertions.assertEquals(SolutionType.NO_SOLUTION, badLockedVc.solutionType);
        Assertions.assertEquals(1, badLockedVc.unroutedChannels);
        // Re-route unlocked and verify requirement/VC changes trigger needsRouting().
        lc.setPathLocked(false);
        NOCRouter.Result rerouted = NOCRouter.routeWithGraph(lockNoc, ring);
        Assertions.assertTrue(rerouted.routed);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
        lc.setWriteBandwidth(200);
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        lc.setWriteBandwidth(100);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
        lc.setWriteLatency(50);
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        lc.setWriteLatency(0);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
        lm.setWriteTC(TrafficClass.LOW_LATENCY);
        Assertions.assertTrue(NOCRouter.needsRouting(dummy));
        lm.setWriteTC(TrafficClass.BEST_EFFORT);
        Assertions.assertFalse(NOCRouter.needsRouting(dummy));
    }

    @Test
    public void testLatencyTargetsAndHbmMcPorts() {
        // 1. Latency-aware route selection and optimality classification:
        //    Short path through 1 switch (10 + 2 = 12 cycles) vs long path through 3 switches (10 + 6 = 16 cycles).
        NOCRouter.NocGraph g = new NOCRouter.NocGraph();
        String m = "NOC2_NMU512_X0Y0";
        String mBg = "NOC2_NMU512_X1Y0";
        String s = "NOC2_NSU512_X0Y0";
        String sBg = "NOC2_NSU512_X1Y0";
        String swSrc = "NOC2_NPS5555_X0Y0";
        String swShort = "NOC2_NPS5555_X1Y0";
        String swL1 = "NOC2_NPS5555_X0Y1";
        String swL2 = "NOC2_NPS5555_X1Y1";
        String swDst = "NOC2_NPS5555_X2Y0";

        g.addLink(m, SiteTypeEnum.NOC2_NMU512, "req_out", swSrc, SiteTypeEnum.NOC2_NPS5555, "port0_in");
        g.addLink(mBg, SiteTypeEnum.NOC2_NMU512, "req_out", swShort, SiteTypeEnum.NOC2_NPS5555, "port0_in");
        // Short branch: swSrc -> swShort -> swDst (3 switches = 16 cycles)
        g.addLink(swSrc, SiteTypeEnum.NOC2_NPS5555, "port1_out", swShort, SiteTypeEnum.NOC2_NPS5555, "port1_in");
        g.addLink(swShort, SiteTypeEnum.NOC2_NPS5555, "port2_out", swDst, SiteTypeEnum.NOC2_NPS5555, "port0_in");
        g.addLink(swDst, SiteTypeEnum.NOC2_NPS5555, "port3_out", sBg, SiteTypeEnum.NOC2_NSU512, "req");
        // Longer uncongested branch: swSrc -> swL1 -> swL2 -> swDst (4 switches = 18 cycles)
        g.addLink(swSrc, SiteTypeEnum.NOC2_NPS5555, "port2_out", swL1, SiteTypeEnum.NOC2_NPS5555, "port0_in");
        g.addLink(swL1, SiteTypeEnum.NOC2_NPS5555, "port1_out", swL2, SiteTypeEnum.NOC2_NPS5555, "port0_in");
        g.addLink(swL2, SiteTypeEnum.NOC2_NPS5555, "port1_out", swDst, SiteTypeEnum.NOC2_NPS5555, "port1_in");
        g.addLink(swDst, SiteTypeEnum.NOC2_NPS5555, "port2_out", s, SiteTypeEnum.NOC2_NSU512, "req");

        NOCDesign noc = new NOCDesign();
        noc.setFrequency(1000); // 16000 MB/s per link
        NOCMaster m0 = new NOCMaster();
        m0.setName("M0");
        m0.setComponentType(ComponentType.PL_NMU_2);
        m0.setProtocol(ProtocolType.AXI_STREAM);
        m0.setAxiDataWidth(128);
        m0.setWriteTC(TrafficClass.LOW_LATENCY);
        m0.setLocation(m);
        noc.addClient(m0);

        NOCSlave s0 = new NOCSlave();
        s0.setName("S0");
        s0.setComponentType(ComponentType.PL_NSU_2);
        s0.setProtocol(ProtocolType.AXI_STREAM);
        s0.setAxiDataWidth(128);
        s0.setLocation(s);
        noc.addClient(s0);

        // Background heavy load (~90% utilization) on swShort -> swDst so unconstrained routing prefers the 18-cycle detour.
        NOCMaster m1 = new NOCMaster();
        m1.setName("M1");
        m1.setComponentType(ComponentType.PL_NMU_2);
        m1.setProtocol(ProtocolType.AXI_STREAM);
        m1.setAxiDataWidth(128);
        m1.setWriteTC(TrafficClass.BEST_EFFORT);
        m1.setLocation(mBg);
        noc.addClient(m1);

        NOCSlave s1 = new NOCSlave();
        s1.setName("S1");
        s1.setComponentType(ComponentType.PL_NSU_2);
        s1.setProtocol(ProtocolType.AXI_STREAM);
        s1.setAxiDataWidth(128);
        s1.setLocation(sBg);
        noc.addClient(s1);

        NOCConnection cBg = new NOCConnection();
        cBg.setSource(m1);
        cBg.setDest(s1);
        cBg.setPort("PORT0");
        cBg.setCommType(CommunicationType.STREAM);
        cBg.setWriteBandwidth(14000);
        cBg.setWriteAverageBurst(16);
        noc.addConnection(cBg);

        NOCConnection cLat = new NOCConnection();
        cLat.setSource(m0);
        cLat.setDest(s0);
        cLat.setPort("PORT0");
        cLat.setCommType(CommunicationType.STREAM);
        cLat.setWriteBandwidth(100);
        cLat.setWriteAverageBurst(16);
        // Tight latency target (16 cycles) excludes the 18-cycle long path and selects the 16-cycle short path.
        cLat.setWriteLatency(16);
        noc.addConnection(cLat);

        NOCRouter.Result latMetRes = NOCRouter.routeWithGraph(noc, g);
        Assertions.assertTrue(latMetRes.routed);
        Assertions.assertEquals(SolutionType.OPTIMAL, latMetRes.solutionType);
        Assertions.assertEquals(16, cLat.getChannels().get(ChannelType.WRITE).getEstimatedLatency());

        // Unsatisfiable latency target (5 cycles < 16 minimum) must classify as SUBOPTIMAL, not OPTIMAL.
        cLat.setWriteLatency(5);
        NOCRouter.Result latMissRes = NOCRouter.routeWithGraph(noc, g);
        Assertions.assertTrue(latMissRes.routed);
        Assertions.assertEquals(SolutionType.SUBOPTIMAL, latMissRes.solutionType);

        // 2. HBMMC multi-port memory controller uses Port<n>_req / Port<n>_resp consistently.
        NOCRouter.NocGraph hbmGraph = new NOCRouter.NocGraph();
        String hbmM = "NOC_NMU_HBM2E_X0Y0";
        String hbmSw = "NOC_NPS5555_X0Y0";
        String hbmMc = "HBM_MC_X0Y0";
        hbmGraph.addLink(hbmM, SiteTypeEnum.NOC_NMU_HBM2E, "req_out", hbmSw, SiteTypeEnum.NOC_NPS5555, "port0_in");
        hbmGraph.addLink(hbmSw, SiteTypeEnum.NOC_NPS5555, "port1_out", hbmMc, SiteTypeEnum.HBM_MC, "Port2_req");
        hbmGraph.addLink(hbmMc, SiteTypeEnum.HBM_MC, "Port2_resp", hbmSw, SiteTypeEnum.NOC_NPS5555, "port1_in");
        hbmGraph.addLink(hbmSw, SiteTypeEnum.NOC_NPS5555, "port0_out", hbmM, SiteTypeEnum.NOC_NMU_HBM2E, "resp_in");

        NOCDesign hbmNoc = new NOCDesign();
        hbmNoc.setFrequency(1000);
        NOCMaster hm = new NOCMaster();
        hm.setName("HM0");
        hm.setComponentType(ComponentType.HBM_NMU);
        hm.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        hm.setAxiDataWidth(256);
        hm.setReadTC(TrafficClass.LOW_LATENCY);
        hm.setWriteTC(TrafficClass.BEST_EFFORT);
        hm.setLocation(hbmM);
        hbmNoc.addClient(hm);

        NOCSlave hs = new NOCSlave();
        hs.setName("HBM0");
        hs.setComponentType(ComponentType.HBMMC);
        hs.setProtocol(ProtocolType.AXI_MEMORY_MAPPED);
        hs.setAxiDataWidth(256);
        hs.setLocation(hbmMc);
        hs.addPort("PORT2");
        hbmNoc.addClient(hs);

        NOCConnection hc = new NOCConnection();
        hc.setSource(hm);
        hc.setDest(hs);
        hc.setPort("PORT2");
        hc.setCommType(CommunicationType.MEMORY_MAPPED_FULL);
        hc.setReadBandwidth(800);
        hc.setWriteBandwidth(800);
        hc.setReadAverageBurst(4);
        hc.setWriteAverageBurst(4);
        hc.setReadLatency(300);
        hc.setWriteLatency(300);
        hbmNoc.addConnection(hc);

        NOCRouter.Result hbmRes = NOCRouter.routeWithGraph(hbmNoc, hbmGraph);
        Assertions.assertTrue(hbmRes.routed);
        Assertions.assertEquals(SolutionType.OPTIMAL, hbmRes.solutionType);
        Assertions.assertEquals(4, hbmRes.channelsRouted);
        Assertions.assertEquals("HBM_MC_X0Y0/Port2_req",
                hc.getChannels().get(ChannelType.WRITE).getChannelPath().get(
                        hc.getChannels().get(ChannelType.WRITE).getChannelPath().size() - 1));
        Assertions.assertEquals("HBM_MC_X0Y0/Port2_resp",
                hc.getChannels().get(ChannelType.READ).getChannelPath().get(0));
        Design hbmDesign = new Design("hbm_check", "xcvp1902");
        hbmDesign.setNOCDesign(hbmNoc);
        Assertions.assertFalse(NOCRouter.needsRouting(hbmDesign));

        // 3. The solution has the destination ID of each port of the HBMMC, also after it is read and written again.
        hs.addPort("PORT0");
        hs.setPortDestID("PORT0", 64);
        hs.setPortDestID("PORT2", 2304);
        List<String> expected = Arrays.asList("0:64", "1:0", "2:2304", "3:0");
        ByteArrayOutputStream traffic = new ByteArrayOutputStream();
        hbmNoc.writeTraffic(traffic);
        JSONObject json = new JSONObject(new String(traffic.toByteArray(), StandardCharsets.UTF_8));
        for (int i = 0; i < json.getJSONArray("LogicalInstances").length(); i++) {
            JSONObject client = json.getJSONArray("LogicalInstances").getJSONObject(i);
            if (client.getString("Name").equals("HBM0")) {
                client.put("MemoryParams", new JSONObject("{\"HBM_NUM_CHNL\": \"1\", \"StackNumber\": \"0\"}"));
                client.put("InterleaveSize", 256);
            }
        }
        ByteArrayOutputStream solution = new ByteArrayOutputStream();
        hbmNoc.writeSolution(solution);
        Assertions.assertEquals(expected, portDestIDs(solution, hbmMc));
        NOCDesign reloaded = new NOCDesign();
        reloaded.loadTraffic(new ByteArrayInputStream(json.toString().getBytes(StandardCharsets.UTF_8)));
        reloaded.loadSolution(new ByteArrayInputStream(solution.toByteArray()));
        // (the ports and parameters of an HBMMC are written back as those of a DDRMC are)
        traffic.reset();
        reloaded.writeTraffic(traffic);
        JSONObject again = new JSONObject(new String(traffic.toByteArray(), StandardCharsets.UTF_8));
        Assertions.assertEquals(clientsByName(json), clientsByName(again));
        NOCSlave hbm = reloaded.getSlaveClients().get("HBM0");
        Assertions.assertEquals(64, hbm.getPortDestID("PORT0"));
        Assertions.assertEquals(2304, hbm.getPortDestID("PORT2"));
        solution.reset();
        reloaded.writeSolution(solution);
        Assertions.assertEquals(expected, portDestIDs(solution, hbmMc));

        // 4. A copy of the HBMMC only differs in its name
        reloaded.copyClient(hbm, "HBM0_copy");
        traffic.reset();
        reloaded.writeTraffic(traffic);
        Map<String, Map<String, Object>> clients = clientsByName(
                new JSONObject(new String(traffic.toByteArray(), StandardCharsets.UTF_8)));
        Map<String, Object> copy = clients.get("HBM0_copy");
        Assertions.assertEquals(256, copy.get("InterleaveSize"));
        copy.put("Name", "HBM0");
        Assertions.assertEquals(clients.get("HBM0"), copy);
    }

    private static Map<String, Map<String, Object>> clientsByName(JSONObject traffic) {
        Map<String, Map<String, Object>> clients = new HashMap<>();
        for (Object client : traffic.getJSONArray("LogicalInstances")) {
            clients.put(((JSONObject) client).getString("Name"), ((JSONObject) client).toMap());
        }
        return clients;
    }

    /** The "port index:destination ID" of each component of a solution at a site */
    private static List<String> portDestIDs(ByteArrayOutputStream solution, String site) {
        JSONArray components = new JSONObject(new String(solution.toByteArray(), StandardCharsets.UTF_8))
                .getJSONArray("Components");
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < components.length(); i++) {
            JSONObject c = components.getJSONObject(i);
            if (c.getString("Name").equals(site)) ids.add(c.getInt("PortIndex") + ":" + c.getInt("DestId"));
        }
        return ids;
    }

    private static Site firstConnectedSite(Device dev, SiteTypeEnum type, NOCRouter.NocGraph graph) {
        for (Site s : dev.getAllSitesOfType(type)) {
            if (graph.siteTypes.containsKey(s.getName())) {
                return s;
            }
        }
        return null;
    }
}
