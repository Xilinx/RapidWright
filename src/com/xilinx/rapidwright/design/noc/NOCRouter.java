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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.device.SiteTypeEnum;

/**
 * Computes a hardware-legal Network-on-Chip (NoC / NoC2) routing solution for a
 * placed Versal {@link Design} directly from the physical {@link Device} switch
 * topology and {@link NOCDesign} traffic specification.
 *
 * <p>The router extracts the physical inter-site NoC graph from {@link Device},
 * synchronizes {@link NOCClient} locations with placed cells, assigns unique
 * 12-bit destination IDs, assigns valid virtual channels, and routes all
 * required AXI/stream channels with congestion-aware shortest paths that
 * enforce switch routing-table consistency and acyclic per-VC channel
 * dependency graphs (deadlock freedom).
 *
 * @since 2026.2.0
 */
public final class NOCRouter {

    /** Number of bytes transferred per 128-bit NoC flit. */
    private static final int FLIT_BYTES = 16;
    /** Maximum number of data flits per NoC packet. */
    private static final int MAX_FLITS_PER_PACKET = 16;
    /** Default NoC clock frequency in MHz if unspecified. */
    private static final int DEFAULT_NOC_FREQ_MHZ = 1000;
    /** Base endpoint transit latency (NMU + NSU/MC interface) in NoC cycles. */
    private static final int ENDPOINT_BASE_LATENCY = 10;
    /** Maximum number of 6-bit High destination ID partitions (0..63). */
    private static final int MAX_HIGH_IDS = 64;
    /** Maximum number of 6-bit Mid+Low sub-IDs per High ID (0..63). */
    private static final int MAX_LOW_IDS = 64;
    /** Number of virtual channels (0..7). */
    private static final int NUM_VCS = 8;
    /** Maximum downhill node BFS hops when tracing inter-site NoC links. */
    private static final int MAX_DEVICE_TRACE_HOPS = 3;

    private static final Set<SiteTypeEnum> NOC_ENDPOINT_SITE_TYPES = EnumSet.of(
            // Versal Gen 1
            SiteTypeEnum.NOC_NMU128,
            SiteTypeEnum.NOC_NMU512,
            SiteTypeEnum.NOC_NMU_HBM2E,
            SiteTypeEnum.NOC_NSU128,
            SiteTypeEnum.NOC_NSU512,
            SiteTypeEnum.DDRMC,
            SiteTypeEnum.LPDDRMC,
            SiteTypeEnum.HBM_MC,
            // Versal Gen 2 (NoC2)
            SiteTypeEnum.NOC2_NMU128,
            SiteTypeEnum.NOC2_NMU256,
            SiteTypeEnum.NOC2_NMU512,
            SiteTypeEnum.NOC2_NSU128,
            SiteTypeEnum.NOC2_NSU256,
            SiteTypeEnum.NOC2_NSU512,
            SiteTypeEnum.DDRMC5,
            SiteTypeEnum.DDRMC5C,
            SiteTypeEnum.DDRMC5E,
            SiteTypeEnum.DDRMC5X
    );

    private static final Set<SiteTypeEnum> NOC_SWITCH_SITE_TYPES = EnumSet.of(
            // Versal Gen 1
            SiteTypeEnum.NOC_NPS5555,
            SiteTypeEnum.NOC_NPS_VNOC,
            SiteTypeEnum.NOC_NPS4,
            SiteTypeEnum.NOC_NPS6,
            SiteTypeEnum.NOC_NPS7575,
            SiteTypeEnum.NOC_NCRB,
            SiteTypeEnum.NOC_NCRB_SSIT,
            SiteTypeEnum.NOC_NIDB,
            SiteTypeEnum.NOC_NPP_RPTR,
            // Versal Gen 2 (NoC2)
            SiteTypeEnum.NOC2_NPS5555,
            SiteTypeEnum.NOC2_NPS6X,
            SiteTypeEnum.NOC2_NPS7575,
            SiteTypeEnum.NOC2_XBR4X2,
            SiteTypeEnum.NOC2_XBR2X4,
            SiteTypeEnum.NOC2_NIDBH,
            SiteTypeEnum.NOC2_NIDBV
    );

    private static final Set<SiteTypeEnum> PASSTHROUGH_SITE_TYPES = EnumSet.of(
            SiteTypeEnum.NOC_NCRB,
            SiteTypeEnum.NOC_NCRB_SSIT,
            SiteTypeEnum.NOC_NPP_RPTR,
            SiteTypeEnum.NOC_NIDB,
            SiteTypeEnum.NOC2_NIDBH,
            SiteTypeEnum.NOC2_NIDBV
    );

    private static final Set<SiteTypeEnum> CROSSBAR_SITE_TYPES = EnumSet.of(
            SiteTypeEnum.NOC2_XBR4X2,
            SiteTypeEnum.NOC2_XBR2X4,
            SiteTypeEnum.NOC_NPS4
    );

    private static final ChannelType[] CANONICAL_CHANNEL_ORDER = new ChannelType[] {
            ChannelType.WRITE,
            ChannelType.WRITE_RESPONSE,
            ChannelType.READ,
            ChannelType.READ_REQUEST
    };

    private NOCRouter() {
    }

    /**
     * Summary metrics returned by {@link NOCRouter#route(Design)} and
     * {@link NOCRouter#routeIfNeeded(Design)}.
     */
    public static final class Result {
        public final boolean routed;
        public final SolutionType solutionType;
        public final int connectionsRouted;
        public final int channelsRouted;
        public final int unroutedChannels;
        public final double maxLinkUtilization;
        public final double runtimeSeconds;

        public Result(boolean routed, SolutionType solutionType, int connectionsRouted,
                      int channelsRouted, int unroutedChannels, double maxLinkUtilization,
                      double runtimeSeconds) {
            this.routed = routed;
            this.solutionType = solutionType;
            this.connectionsRouted = connectionsRouted;
            this.channelsRouted = channelsRouted;
            this.unroutedChannels = unroutedChannels;
            this.maxLinkUtilization = maxLinkUtilization;
            this.runtimeSeconds = runtimeSeconds;
        }
    }

    /**
     * Directed physical NoC link between two sites.
     */
    static final class Link {
        final int id;
        final String srcSite;
        final SiteTypeEnum srcType;
        final String srcPort;
        final String dstSite;
        final SiteTypeEnum dstType;
        final String dstPort;

        Link(int id, String srcSite, SiteTypeEnum srcType, String srcPort,
             String dstSite, SiteTypeEnum dstType, String dstPort) {
            this.id = id;
            this.srcSite = srcSite;
            this.srcType = srcType;
            this.srcPort = srcPort;
            this.dstSite = dstSite;
            this.dstType = dstType;
            this.dstPort = dstPort;
        }

        @Override
        public String toString() {
            return srcSite + "/" + srcPort + " -> " + dstSite + "/" + dstPort;
        }
    }

    /**
     * Physical NoC switch and endpoint connectivity graph.
     */
    static final class NocGraph {
        final List<Link> links = new ArrayList<Link>();
        final Map<String, SiteTypeEnum> siteTypes = new HashMap<String, SiteTypeEnum>();
        final Map<String, List<Link>> outLinks = new HashMap<String, List<Link>>();
        final Map<String, List<Link>> inLinks = new HashMap<String, List<Link>>();
        private final Set<String> seenEdges = new HashSet<String>();

        void addSite(String siteName, SiteTypeEnum type) {
            if (!siteTypes.containsKey(siteName)) {
                siteTypes.put(siteName, type);
            }
        }

        void addLink(String srcSite, SiteTypeEnum srcType, String srcPort,
                     String dstSite, SiteTypeEnum dstType, String dstPort) {
            String key = srcSite + "|" + srcPort + "|" + dstSite + "|" + dstPort;
            if (!seenEdges.add(key)) {
                return;
            }
            addSite(srcSite, srcType);
            addSite(dstSite, dstType);
            Link link = new Link(links.size(), srcSite, srcType, srcPort, dstSite, dstType, dstPort);
            links.add(link);
            outLinks.computeIfAbsent(srcSite, k -> new ArrayList<Link>()).add(link);
            inLinks.computeIfAbsent(dstSite, k -> new ArrayList<Link>()).add(link);
        }

        List<Link> getOutLinks(String site) {
            List<Link> list = outLinks.get(site);
            return list != null ? list : Collections.<Link>emptyList();
        }

        List<Link> getInLinks(String site) {
            List<Link> list = inLinks.get(site);
            return list != null ? list : Collections.<Link>emptyList();
        }
    }

    /**
     * Checks whether the design's {@link NOCDesign} requires NoC routing (for
     * example, when no solution exists yet, any connection is unrouted, or any
     * NoC client was placed/moved to a different site).
     *
     * @param design The design to inspect.
     * @return True if {@link #route(Design)} should be run to produce a valid solution.
     */
    public static boolean needsRouting(Design design) {
        if (design == null) {
            return false;
        }
        NOCDesign noc = design.getNOCDesign();
        if (noc == null || noc.getAllConnections().isEmpty()) {
            return false;
        }
        if (!noc.isRouted() || (noc.getSolutionType() != SolutionType.OPTIMAL
                && noc.getSolutionType() != SolutionType.SUBOPTIMAL)) {
            return true;
        }
        for (NOCClient client : noc.getClients().values()) {
            if (client.isVirtual()) {
                continue;
            }
            String placedSite = resolvePlacedSite(design, client);
            if (placedSite == null) {
                continue;
            }
            if (client.getLocation() == null || !placedSite.equals(client.getLocation())) {
                return true;
            }
        }
        for (NOCConnection conn : noc.getAllConnections()) {
            NOCMaster src = conn.getSource();
            NOCSlave dst = conn.getDest();
            if (src == null || dst == null || src.isVirtual() || dst.isVirtual()) {
                continue;
            }
            if (src.getLocation() == null || dst.getLocation() == null) {
                return true;
            }
            if (!conn.isRouted()) {
                return true;
            }
            boolean multiPortMem = isMultiPortMemoryController(dst);
            int memPortIdx = multiPortMem ? parsePortIndex(conn.getPort()) : -1;
            List<ChannelType> reqChs = requiredChannels(conn.getCommType());
            if (conn.getChannels() == null || conn.getChannels().size() != reqChs.size()) {
                return true;
            }
            for (ChannelType ch : reqChs) {
                NOCChannel routedCh = conn.getChannels().get(ch);
                if (routedCh == null || routedCh.getChannelPath() == null
                        || routedCh.getChannelPath().size() < 2) {
                    return true;
                }
                boolean isForward = (ch == ChannelType.WRITE || ch == ChannelType.READ_REQUEST);
                boolean isRead = (ch == ChannelType.READ || ch == ChannelType.READ_REQUEST);
                String expStart = (isForward ? src.getLocation() : dst.getLocation()) + "/"
                        + (isForward ? "req_out"
                                : (multiPortMem ? ("Port" + memPortIdx + "_resp") : "resp"));
                String expEnd = (isForward ? dst.getLocation() : src.getLocation()) + "/"
                        + (isForward
                                ? (multiPortMem ? ("Port" + memPortIdx + "_req") : "req")
                                : "resp_in");
                List<String> chPath = routedCh.getChannelPath();
                if (!expStart.equals(chPath.get(0)) || !expEnd.equals(chPath.get(chPath.size() - 1))) {
                    return true;
                }
                if (!isLegalVcForChannel(ch, routedCh.getVc())) {
                    return true;
                }
                if (!conn.isPathLocked()) {
                    TrafficClass tc = isRead ? src.getReadTC() : src.getWriteTC();
                    if (routedCh.getVc() != assignVC(ch, tc)) {
                        return true;
                    }
                }
                int expReqBW = computeChannelRequiredBW(conn, ch);
                if (routedCh.getRequiredBandwidth() != expReqBW) {
                    return true;
                }
                int expReqLat = isRead ? conn.getReadLatency() : conn.getWriteLatency();
                if (routedCh.getRequiredLatency() != expReqLat) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Routes the design's NoC solution if {@link #needsRouting(Design)} returns true.
     *
     * @param design The placed design.
     * @return Routing summary metrics.
     */
    public static Result routeIfNeeded(Design design) {
        if (!needsRouting(design)) {
            NOCDesign noc = design != null ? design.getNOCDesign() : null;
            SolutionType st = noc != null ? noc.getSolutionType() : SolutionType.NO_SOLUTION;
            return new Result(false, st, 0, 0, 0, 0.0, 0.0);
        }
        return route(design);
    }

    /**
     * Synchronizes NoC client placement from the design, builds the physical
     * NoC topology from {@link Design#getDevice()}, and routes all connections
     * in {@link Design#getNOCDesign()}.
     *
     * @param design The placed design containing a {@link NOCDesign}.
     * @return Routing summary metrics.
     */
    public static Result route(Design design) {
        long t0 = System.nanoTime();
        if (design == null || design.getNOCDesign() == null) {
            return new Result(false, SolutionType.NO_SOLUTION, 0, 0, 0, 0.0, 0.0);
        }
        NOCDesign noc = design.getNOCDesign();
        if (noc.getAllConnections().isEmpty()) {
            return new Result(false, noc.getSolutionType(), 0, 0, 0, 0.0, 0.0);
        }

        // 1. Synchronize NOCClient site locations from placed design cells.
        for (NOCClient client : noc.getClients().values()) {
            if (client.isVirtual()) {
                continue;
            }
            String placedSite = resolvePlacedSite(design, client);
            if (placedSite != null) {
                client.setLocation(placedSite);
            }
        }

        // 2. Build physical NoC graph from Device.
        NocGraph graph = buildGraph(design.getDevice());
        Result inner = routeWithGraph(noc, graph);
        double elapsed = (System.nanoTime() - t0) * 1e-9;
        return new Result(inner.routed, inner.solutionType, inner.connectionsRouted,
                inner.channelsRouted, inner.unroutedChannels, inner.maxLinkUtilization, elapsed);
    }

    private static String resolvePlacedSite(Design design, NOCClient client) {
        Cell cell = design.getCell(client.getName());
        if (cell != null && cell.getSite() != null) {
            return cell.getSiteName();
        }
        return null;
    }

    /**
     * Extracts the physical NoC switch and endpoint connectivity graph from a
     * RapidWright {@link Device}.
     *
     * @param device The target Versal device.
     * @return Directed physical NoC graph.
     */
    static NocGraph buildGraph(Device device) {
        NocGraph graph = new NocGraph();
        if (device == null) {
            return graph;
        }
        List<Site> nocSites = new ArrayList<Site>();
        for (SiteTypeEnum type : NOC_ENDPOINT_SITE_TYPES) {
            Site[] sites = device.getAllSitesOfType(type);
            if (sites != null) {
                for (Site s : sites) {
                    nocSites.add(s);
                }
            }
        }
        for (SiteTypeEnum type : NOC_SWITCH_SITE_TYPES) {
            Site[] sites = device.getAllSitesOfType(type);
            if (sites != null) {
                for (Site s : sites) {
                    nocSites.add(s);
                }
            }
        }
        // Sort deterministically by site name so link IDs and tie-breaking are reproducible.
        Collections.sort(nocSites, new Comparator<Site>() {
            @Override
            public int compare(Site a, Site b) {
                return a.getName().compareTo(b.getName());
            }
        });

        for (Site src : nocSites) {
            SiteTypeEnum srcType = src.getSiteTypeEnum();
            int pinCount = src.getSitePinCount();
            for (int p = 0; p < pinCount; p++) {
                String outPinName = src.getPinName(p);
                if (src.isInputPin(outPinName) || !isQualifiedOutputPin(outPinName)) {
                    continue;
                }
                String srcNocPort = mapDevicePinToNocPort(srcType, outPinName, false);
                if (srcNocPort == null) {
                    continue;
                }
                Node startNode = src.getConnectedNode(outPinName);
                if (startNode == null) {
                    continue;
                }
                traceDownhillToNocInputPins(src, srcType, srcNocPort, startNode, graph);
            }
        }
        return graph;
    }

    private static void traceDownhillToNocInputPins(Site src, SiteTypeEnum srcType, String srcNocPort,
                                                    Node startNode, NocGraph graph) {
        Queue<Node> queue = new ArrayDeque<Node>();
        Map<Node, Integer> dist = new HashMap<Node, Integer>();
        queue.add(startNode);
        dist.put(startNode, Integer.valueOf(0));

        while (!queue.isEmpty()) {
            Node cur = queue.poll();
            int d = dist.get(cur).intValue();
            SitePin sp = cur.getSitePin();
            if (sp != null && sp.isInput()) {
                Site dst = sp.getSite();
                SiteTypeEnum dstType = dst.getSiteTypeEnum();
                if (!dst.equals(src) && isNocOrMemSiteType(dstType)) {
                    String dstNocPort = mapDevicePinToNocPort(dstType, sp.getPinName(), true);
                    if (dstNocPort != null) {
                        graph.addLink(src.getName(), srcType, srcNocPort,
                                dst.getName(), dstType, dstNocPort);
                    }
                    continue;
                }
            }
            if (d >= MAX_DEVICE_TRACE_HOPS) {
                continue;
            }
            for (Node next : cur.getAllDownhillNodes()) {
                if (!dist.containsKey(next)) {
                    dist.put(next, Integer.valueOf(d + 1));
                    queue.add(next);
                }
            }
        }
    }

    private static boolean isNocOrMemSiteType(SiteTypeEnum type) {
        return NOC_ENDPOINT_SITE_TYPES.contains(type) || NOC_SWITCH_SITE_TYPES.contains(type);
    }

    static boolean isSwitchSiteType(SiteTypeEnum type) {
        return type != null && NOC_SWITCH_SITE_TYPES.contains(type);
    }

    private static boolean isPassthroughSwitch(SiteTypeEnum type) {
        return type != null && PASSTHROUGH_SITE_TYPES.contains(type);
    }

    private static boolean isQualifiedOutputPin(String pinName) {
        return pinName.equals("TO_NOC")
                || pinName.startsWith("TO_NOC_")
                || pinName.startsWith("OUT_")
                || pinName.equals("OUT")
                || pinName.startsWith("NIDB_OUT")
                || pinName.equals("NPS_OUT")
                || pinName.startsWith("CRYPTO_OUT")
                || pinName.contains("NOC_VALID_0")
                || pinName.contains("DW0_DATA_0")
                || pinName.equals("RX")
                || pinName.equals("TX");
    }

    /**
     * Maps a physical device site pin name to the corresponding NoC model port
     * name expected in NCR JSON {@code Connections}.
     */
    static String mapDevicePinToNocPort(SiteTypeEnum type, String pinName, boolean isInput) {
        if (type == null || pinName == null) {
            return null;
        }
        String typeName = type.name();

        // NMU endpoints
        if (typeName.contains("_NMU")) {
            if (!isInput && (pinName.equals("TO_NOC") || pinName.equals("OUT")
                    || pinName.contains("OUT"))) {
                return "req_out";
            }
            if (isInput && (pinName.equals("FROM_NOC") || pinName.equals("IN")
                    || pinName.contains("IN"))) {
                return "resp_in";
            }
            return null;
        }

        // NSU endpoints
        if (typeName.contains("_NSU")) {
            if (isInput && (pinName.equals("FROM_NOC") || pinName.equals("IN")
                    || pinName.contains("IN"))) {
                return "req";
            }
            if (!isInput && (pinName.equals("TO_NOC") || pinName.equals("OUT")
                    || pinName.contains("OUT"))) {
                return "resp";
            }
            return null;
        }

        // DDRMC / DDRMC5* / HBM_MC memory controllers
        if (typeName.startsWith("DDRMC") || typeName.equals("LPDDRMC") || typeName.equals("HBM_MC")) {
            int idx = extractTrailingOrEmbeddedPortIndex(pinName, isInput ? "IN" : "OUT",
                    isInput ? "FROM_NOC_" : "TO_NOC_");
            if (idx >= 0) {
                return isInput ? ("Port" + idx + "_req") : ("Port" + idx + "_resp");
            }
            return null;
        }

        // Crossbar switches (XBR4X2, XBR2X4)
        if (type == SiteTypeEnum.NOC2_XBR4X2 || type == SiteTypeEnum.NOC2_XBR2X4) {
            if (isInput) {
                if (pinName.startsWith("IN_DMC_")) {
                    return "portSideA" + pinName.substring("IN_DMC_".length()) + "_in";
                }
                if (pinName.equals("IN_NMU")) {
                    return "portSideA0_in";
                }
                if (pinName.equals("IN_NSU")) {
                    return "portSideA1_in";
                }
                if (pinName.startsWith("IN_")) {
                    return "portSideB" + pinName.substring("IN_".length()) + "_in";
                }
            } else {
                if (pinName.startsWith("OUT_DMC_")) {
                    return "portSideA" + pinName.substring("OUT_DMC_".length()) + "_out";
                }
                if (pinName.equals("OUT_NMU")) {
                    return "portSideA0_out";
                }
                if (pinName.equals("OUT_NSU")) {
                    return "portSideA1_out";
                }
                if (pinName.startsWith("OUT_")) {
                    return "portSideB" + pinName.substring("OUT_".length()) + "_out";
                }
            }
            return null;
        }

        // Gen 1 4x4 crossbar (NOC_NPS4)
        if (type == SiteTypeEnum.NOC_NPS4) {
            if (isInput) {
                if (pinName.startsWith("IN_REQ_")) {
                    return "portSideA" + pinName.substring("IN_REQ_".length()) + "_in";
                }
                if (pinName.startsWith("IN_RESP_")) {
                    return "portSideB" + pinName.substring("IN_RESP_".length()) + "_in";
                }
            } else {
                if (pinName.startsWith("OUT_REQ_")) {
                    return "portSideA" + pinName.substring("OUT_REQ_".length()) + "_out";
                }
                if (pinName.startsWith("OUT_RESP_")) {
                    return "portSideB" + pinName.substring("OUT_RESP_".length()) + "_out";
                }
            }
            return null;
        }

        // Standard switches, clock-retiming buffers, repeaters, and inter-die bridges
        if (isSwitchSiteType(type)) {
            if (isInput) {
                if (pinName.equals("IN_LEFT") || pinName.equals("RX")) {
                    return "port0_in";
                }
                if (pinName.equals("IN_RIGHT")) {
                    return "port1_in";
                }
                int idx = extractTrailingOrEmbeddedPortIndex(pinName, "IN", "NIDB_IN_");
                if (idx >= 0) {
                    return "port" + idx + "_in";
                }
            } else {
                if (pinName.equals("OUT_LEFT") || pinName.equals("TX")) {
                    return "port0_out";
                }
                if (pinName.equals("OUT_RIGHT")) {
                    return "port1_out";
                }
                int idx = extractTrailingOrEmbeddedPortIndex(pinName, "OUT", "NIDB_OUT_");
                if (idx >= 0) {
                    return "port" + idx + "_out";
                }
            }
        }
        return null;
    }

    private static int extractTrailingOrEmbeddedPortIndex(String pinName, String dirToken, String altPrefix) {
        if (altPrefix != null && pinName.startsWith(altPrefix)) {
            return parseLeadingDigit(pinName, altPrefix.length());
        }
        String underPrefix = dirToken + "_";
        if (pinName.startsWith(underPrefix)) {
            return parseLeadingDigit(pinName, underPrefix.length());
        }
        int pos = pinName.indexOf(dirToken);
        while (pos >= 0) {
            int idxPos = pos + dirToken.length();
            if (idxPos < pinName.length() && pinName.charAt(idxPos) == '_') {
                idxPos++;
            }
            int val = parseLeadingDigit(pinName, idxPos);
            if (val >= 0) {
                return val;
            }
            pos = pinName.indexOf(dirToken, pos + 1);
        }
        return -1;
    }

    private static int parseLeadingDigit(String s, int start) {
        if (start >= s.length()) {
            return -1;
        }
        char c = s.charAt(start);
        if (c < '0' || c > '9') {
            return -1;
        }
        int end = start + 1;
        while (end < s.length() && s.charAt(end) >= '0' && s.charAt(end) <= '9') {
            end++;
        }
        try {
            return Integer.parseInt(s.substring(start, end));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Checks whether a packet entering a transit switch on {@code inPort} may
     * legally exit on {@code outPort}.
     */
    static boolean isValidTurn(SiteTypeEnum switchType, String inPort, String outPort) {
        if (!isSwitchSiteType(switchType) || inPort == null || outPort == null) {
            return false;
        }
        String inBase = stripDirectionSuffix(inPort);
        String outBase = stripDirectionSuffix(outPort);

        if (isPassthroughSwitch(switchType)) {
            // NCRB, NIDB, and RPTR are straight-through per lane (port0->port0, port1->port1).
            return inBase.equals(outBase);
        }

        // Disallow U-turns back out the exact same port.
        if (inBase.equals(outBase)) {
            return false;
        }

        if (CROSSBAR_SITE_TYPES.contains(switchType)) {
            // Crossbars only bridge SideA <-> SideB, never SideA->SideA or SideB->SideB.
            boolean inA = inPort.startsWith("portSideA");
            boolean outA = outPort.startsWith("portSideA");
            boolean inB = inPort.startsWith("portSideB");
            boolean outB = outPort.startsWith("portSideB");
            return (inA && outB) || (inB && outA);
        }

        return true;
    }

    private static String stripDirectionSuffix(String portName) {
        if (portName.endsWith("_in")) {
            return portName.substring(0, portName.length() - 3);
        }
        if (portName.endsWith("_out")) {
            return portName.substring(0, portName.length() - 4);
        }
        return portName;
    }

    static int switchLatency(SiteTypeEnum type) {
        if (type == null || !isSwitchSiteType(type)) {
            return 0;
        }
        if (type == SiteTypeEnum.NOC_NIDB || type == SiteTypeEnum.NOC2_NIDBH
                || type == SiteTypeEnum.NOC2_NIDBV) {
            return 12;
        }
        if (type == SiteTypeEnum.NOC_NCRB || type == SiteTypeEnum.NOC_NCRB_SSIT) {
            return 5;
        }
        return 2;
    }

    private static final class Endpoint {
        final NOCClient client;
        final String site;
        final String portName; // null for non-DDR, "PORT0"/"PORT1"/... for DDR
        final int portIndex;   // -1 for non-DDR, 0..3 for DDR
        int destId;

        Endpoint(NOCClient client, String site, String portName, int portIndex) {
            this.client = client;
            this.site = site;
            this.portName = portName;
            this.portIndex = portIndex;
        }

        String destKey() {
            if (portIndex >= 0) {
                return site + "/Port" + portIndex + "_req";
            }
            return (client instanceof NOCMaster) ? (site + "/resp_in") : (site + "/req");
        }
    }

    private static final class ChannelDemand {
        final NOCConnection conn;
        final ChannelType channelType;
        final int vc;
        final String startSite;
        final String startPort;
        final String endSite;
        final String endPort;
        final String destKey;
        final int destHighId;
        final int requiredBW;
        final int requiredLatency;
        final boolean locked;
        List<Link> routedPath;

        ChannelDemand(NOCConnection conn, ChannelType channelType, int vc,
                      String startSite, String startPort,
                      String endSite, String endPort,
                      int destHighId, int requiredBW, int requiredLatency, boolean locked) {
            this.conn = conn;
            this.channelType = channelType;
            this.vc = vc;
            this.startSite = startSite;
            this.startPort = startPort;
            this.endSite = endSite;
            this.endPort = endPort;
            this.destKey = endSite + "/" + endPort;
            this.destHighId = destHighId;
            this.requiredBW = requiredBW;
            this.requiredLatency = requiredLatency;
            this.locked = locked;
        }
    }

    /**
     * Routes a {@link NOCDesign} over a provided {@link NocGraph}.
     * Package-private for unit testing with synthetic topologies.
     */
    static Result routeWithGraph(NOCDesign noc, NocGraph graph) {
        long t0 = System.nanoTime();
        int nocFreqMHz = noc.getFrequency() > 0 ? noc.getFrequency() : DEFAULT_NOC_FREQ_MHZ;
        double linkCapacityMBps = (double) nocFreqMHz * FLIT_BYTES;

        // 1. Collect all active placed endpoints and assign/preserve 12-bit destination IDs.
        Map<String, Endpoint> endpointByDestKey = assignDestIds(noc, graph);

        // 2. Build channel demands for all non-virtual connections.
        List<ChannelDemand> lockedDemands = new ArrayList<ChannelDemand>();
        List<ChannelDemand> unlockedDemands = new ArrayList<ChannelDemand>();
        List<NOCConnection> routableConns = new ArrayList<NOCConnection>();
        int unroutedChannels = 0;
        for (NOCConnection conn : noc.getAllConnections()) {
            NOCMaster src = conn.getSource();
            NOCSlave dst = conn.getDest();
            if (src == null || dst == null || src.isVirtual() || dst.isVirtual()) {
                continue;
            }
            List<ChannelType> reqChs = requiredChannels(conn.getCommType());
            if (src.getLocation() == null || dst.getLocation() == null) {
                // Required connection has unresolved endpoint placement: clear stale state and fail.
                conn.setChannels(new LinkedHashMap<ChannelType, NOCChannel>());
                conn.setRouted(false);
                unroutedChannels += reqChs.size();
                continue;
            }
            routableConns.add(conn);
            boolean multiPortMem = isMultiPortMemoryController(dst);
            int memPortIdx = multiPortMem ? parsePortIndex(conn.getPort()) : -1;
            boolean pathLocked = conn.isPathLocked();
            for (ChannelType ch : reqChs) {
                boolean isForward = (ch == ChannelType.WRITE || ch == ChannelType.READ_REQUEST);
                boolean isRead = (ch == ChannelType.READ || ch == ChannelType.READ_REQUEST);
                String startSite = isForward ? src.getLocation() : dst.getLocation();
                String endSite = isForward ? dst.getLocation() : src.getLocation();
                String startPort = isForward ? "req_out"
                        : (multiPortMem ? ("Port" + memPortIdx + "_resp") : "resp");
                String endPort = isForward
                        ? (multiPortMem ? ("Port" + memPortIdx + "_req") : "req")
                        : "resp_in";
                TrafficClass tc = isRead ? src.getReadTC() : src.getWriteTC();
                NOCChannel existingCh = pathLocked ? conn.getChannels().get(ch) : null;
                boolean lockedVcInvalid = false;
                int vc;
                if (pathLocked) {
                    if (existingCh != null && isLegalVcForChannel(ch, existingCh.getVc())) {
                        vc = existingCh.getVc();
                    } else {
                        vc = assignVC(ch, tc);
                        lockedVcInvalid = true;
                    }
                } else {
                    vc = assignVC(ch, tc);
                }
                int reqBW = computeChannelRequiredBW(conn, ch);
                int reqLat = isRead ? conn.getReadLatency() : conn.getWriteLatency();
                String destKey = endSite + "/" + endPort;
                Endpoint ep = endpointByDestKey.get(destKey);
                int destHighId = (ep != null) ? ((ep.destId >> 6) & 0x3F) : 0;
                ChannelDemand demand = new ChannelDemand(conn, ch, vc, startSite, startPort,
                        endSite, endPort, destHighId, reqBW, reqLat, pathLocked);
                if (pathLocked) {
                    demand.routedPath = lockedVcInvalid
                            ? null
                            : resolveExistingChannelPath(existingCh, demand, graph);
                    lockedDemands.add(demand);
                } else {
                    unlockedDemands.add(demand);
                }
            }
        }

        // Route heaviest bandwidth unlocked channels first, with deterministic tie-breaking.
        Collections.sort(unlockedDemands, new Comparator<ChannelDemand>() {
            @Override
            public int compare(ChannelDemand a, ChannelDemand b) {
                int cmp = Integer.compare(b.requiredBW, a.requiredBW);
                if (cmp != 0) return cmp;
                cmp = a.startSite.compareTo(b.startSite);
                if (cmp != 0) return cmp;
                cmp = a.destKey.compareTo(b.destKey);
                if (cmp != 0) return cmp;
                return a.channelType.compareTo(b.channelType);
            }
        });

        boolean sharedHighIds = hasSharedHighIds(endpointByDestKey);
        double[] linkLoad = new double[graph.links.size()];
        // Switch routing table commitments: switchSite -> (tableKey -> committed outPort).
        Map<String, Map<String, String>> committedOutPort = new HashMap<String, Map<String, String>>();
        // Per-VC Channel Dependency Graph (CDG): vc -> (linkId -> set of downstream linkIds).
        @SuppressWarnings("unchecked")
        Map<Integer, Set<Integer>>[] cdg = new Map[NUM_VCS];
        for (int v = 0; v < NUM_VCS; v++) {
            cdg[v] = new HashMap<Integer, Set<Integer>>();
        }

        List<ChannelDemand> routedDemands = new ArrayList<ChannelDemand>(
                lockedDemands.size() + unlockedDemands.size());
        // Seed and validate locked paths first; never silently overwrite locked paths.
        for (ChannelDemand demand : lockedDemands) {
            if (demand.routedPath == null
                    || !isPathConsistentWithTable(demand, demand.routedPath, graph, committedOutPort, sharedHighIds)
                    || findCycleClosingTurn(demand.routedPath, cdg[demand.vc]) != null) {
                demand.routedPath = null;
                unroutedChannels++;
                continue;
            }
            routedDemands.add(demand);
            commitPath(demand, demand.routedPath, graph, linkLoad, committedOutPort, cdg[demand.vc], sharedHighIds);
        }

        for (ChannelDemand demand : unlockedDemands) {
            List<Link> path = routeSingleChannel(demand, graph, linkLoad, linkCapacityMBps,
                    committedOutPort, cdg[demand.vc], sharedHighIds);
            if (path == null) {
                // Fallback: rip up unlocked commitments for this destination key and build a
                // CDG-validated destination-rooted tree covering all demands targeting it.
                path = ripUpAndRouteWithDestTree(demand, routedDemands, graph, linkLoad,
                        linkCapacityMBps, committedOutPort, cdg, sharedHighIds);
            }
            if (path == null) {
                unroutedChannels++;
                continue;
            }
            demand.routedPath = path;
            routedDemands.add(demand);
            commitPath(demand, path, graph, linkLoad, committedOutPort, cdg[demand.vc], sharedHighIds);
        }

        List<ChannelDemand> demands = new ArrayList<ChannelDemand>(
                lockedDemands.size() + unlockedDemands.size());
        demands.addAll(lockedDemands);
        demands.addAll(unlockedDemands);

        // Compute max link utilization.
        double maxUtil = 0.0;
        for (double load : linkLoad) {
            double u = load / linkCapacityMBps;
            if (u > maxUtil) {
                maxUtil = u;
            }
        }

        // 3. Populate NOCConnection and NOCChannel solution objects.
        Map<NOCConnection, Map<ChannelType, ChannelDemand>> byConn =
                new HashMap<NOCConnection, Map<ChannelType, ChannelDemand>>();
        for (ChannelDemand d : demands) {
            byConn.computeIfAbsent(d.conn, k -> new HashMap<ChannelType, ChannelDemand>())
                    .put(d.channelType, d);
        }

        int connectionsRouted = 0;
        int channelsRouted = 0;
        boolean latencyMet = true;
        for (NOCConnection conn : routableConns) {
            Map<ChannelType, ChannelDemand> chMap = byConn.get(conn);
            Map<ChannelType, NOCChannel> orderedChannels = new LinkedHashMap<ChannelType, NOCChannel>();
            boolean allChRouted = true;
            double worstReadUtil = 1.0;
            double worstWriteUtil = 1.0;

            for (ChannelType chType : CANONICAL_CHANNEL_ORDER) {
                ChannelDemand d = chMap != null ? chMap.get(chType) : null;
                if (d == null) {
                    continue;
                }
                if (d.routedPath == null || d.routedPath.isEmpty()) {
                    allChRouted = false;
                    continue;
                }
                double pathMaxUtil = 1.0;
                int switchLatSum = 0;
                ArrayList<String> channelPath = new ArrayList<String>(d.routedPath.size() * 2);
                for (int i = 0; i < d.routedPath.size(); i++) {
                    Link link = d.routedPath.get(i);
                    channelPath.add(link.srcSite + "/" + link.srcPort);
                    channelPath.add(link.dstSite + "/" + link.dstPort);
                    double u = linkLoad[link.id] / linkCapacityMBps;
                    if (u > pathMaxUtil) {
                        pathMaxUtil = u;
                    }
                    if (i < d.routedPath.size() - 1) {
                        switchLatSum += switchLatency(link.dstType);
                    }
                }
                int achievedBW = (pathMaxUtil <= 1.0)
                        ? d.requiredBW
                        : Math.max(1, (int) Math.floor(d.requiredBW / pathMaxUtil));
                int achievedLat = ENDPOINT_BASE_LATENCY + switchLatSum;
                if (d.requiredLatency > 0 && achievedLat > d.requiredLatency) {
                    latencyMet = false;
                }

                NOCChannel nocCh = new NOCChannel();
                nocCh.setChannelType(chType);
                nocCh.setVc(d.vc);
                nocCh.setRequiredBandwidth(d.requiredBW);
                nocCh.setEstimatedBandwidth(achievedBW);
                nocCh.setRequiredLatency(d.requiredLatency);
                nocCh.setEstimatedLatency(achievedLat);
                nocCh.setChannelPath(channelPath);
                orderedChannels.put(chType, nocCh);
                channelsRouted++;

                if (chType == ChannelType.READ || chType == ChannelType.READ_REQUEST) {
                    if (pathMaxUtil > worstReadUtil) worstReadUtil = pathMaxUtil;
                } else {
                    if (pathMaxUtil > worstWriteUtil) worstWriteUtil = pathMaxUtil;
                }
            }

            conn.setChannels(orderedChannels);
            conn.setRouted(allChRouted && !orderedChannels.isEmpty());
            conn.setEstimatedReadBandwidth(worstReadUtil <= 1.0
                    ? conn.getReadBandwidth()
                    : (int) Math.floor(conn.getReadBandwidth() / worstReadUtil));
            conn.setEstimatedWriteBandwidth(worstWriteUtil <= 1.0
                    ? conn.getWriteBandwidth()
                    : (int) Math.floor(conn.getWriteBandwidth() / worstWriteUtil));
            if (conn.isRouted()) {
                connectionsRouted++;
            }
        }

        noc.resetLoadedSolutionState();
        SolutionType solType;
        if (unroutedChannels > 0) {
            solType = SolutionType.NO_SOLUTION;
        } else if (maxUtil <= 1.0 && latencyMet) {
            solType = SolutionType.OPTIMAL;
        } else {
            solType = SolutionType.SUBOPTIMAL;
        }
        noc.setSolutionType(solType);
        noc.setIsRouted(solType != SolutionType.NO_SOLUTION);

        double elapsed = (System.nanoTime() - t0) * 1e-9;
        return new Result(solType != SolutionType.NO_SOLUTION, solType,
                connectionsRouted, channelsRouted, unroutedChannels, maxUtil, elapsed);
    }

    private static Map<String, Endpoint> assignDestIds(NOCDesign noc, NocGraph graph) {
        List<Endpoint> endpoints = new ArrayList<Endpoint>();
        List<NOCClient> clients = new ArrayList<NOCClient>(noc.getClients().values());
        Collections.sort(clients, new Comparator<NOCClient>() {
            @Override
            public int compare(NOCClient a, NOCClient b) {
                String la = a.getLocation() != null ? a.getLocation() : "";
                String lb = b.getLocation() != null ? b.getLocation() : "";
                int cmp = la.compareTo(lb);
                return cmp != 0 ? cmp : a.getName().compareTo(b.getName());
            }
        });

        for (NOCClient c : clients) {
            if (c.isVirtual() || c.getLocation() == null) {
                continue;
            }
            if (isMultiPortMemoryController(c) && c instanceof NOCSlave) {
                NOCSlave slave = (NOCSlave) c;
                List<String> ports = new ArrayList<String>(slave.getPorts());
                Collections.sort(ports);
                for (String portName : ports) {
                    int idx = parsePortIndex(portName);
                    endpoints.add(new Endpoint(c, c.getLocation(), portName, idx));
                }
            } else {
                endpoints.add(new Endpoint(c, c.getLocation(), null, -1));
            }
        }

        if (noc.areDestIDsLocked()) {
            // Preserve existing locked DestIDs; only assign fresh unused IDs to endpoints
            // without a previously assigned unique ID.
            Set<Integer> usedIds = new HashSet<Integer>();
            List<Endpoint> unassigned = new ArrayList<Endpoint>();
            for (Endpoint ep : endpoints) {
                Integer existing = getExistingDestId(ep);
                if (existing != null && existing.intValue() >= 0 && existing.intValue() <= 0xFFF
                        && usedIds.add(existing)) {
                    ep.destId = existing.intValue();
                } else {
                    unassigned.add(ep);
                }
            }
            int nextHigh = 0;
            int nextSeq = 0;
            for (Endpoint ep : unassigned) {
                int chosen = -1;
                while (nextHigh < MAX_HIGH_IDS) {
                    int cand = (nextHigh++ << 6);
                    if (usedIds.add(Integer.valueOf(cand))) {
                        chosen = cand;
                        break;
                    }
                }
                if (chosen < 0) {
                    while (nextSeq <= 0xFFF) {
                        int cand = nextSeq++;
                        if (usedIds.add(Integer.valueOf(cand))) {
                            chosen = cand;
                            break;
                        }
                    }
                }
                ep.destId = Math.max(0, chosen);
            }
        } else if (endpoints.size() <= MAX_HIGH_IDS) {
            // Up to 64 active endpoints: give every endpoint its own unique 6-bit High ID (idx << 6).
            for (int i = 0; i < endpoints.size(); i++) {
                endpoints.get(i).destId = (i << 6);
            }
        } else {
            // > 64 endpoints: group endpoints attached to the same local switch under a shared High ID.
            Map<String, List<Endpoint>> groups = new TreeMap<String, List<Endpoint>>();
            for (Endpoint ep : endpoints) {
                String anchor = findAttachedSwitchName(ep.site, graph);
                groups.computeIfAbsent(anchor, k -> new ArrayList<Endpoint>()).add(ep);
            }
            List<List<Endpoint>> buckets = new ArrayList<List<Endpoint>>();
            for (List<Endpoint> g : groups.values()) {
                for (int off = 0; off < g.size(); off += MAX_LOW_IDS) {
                    buckets.add(new ArrayList<Endpoint>(
                            g.subList(off, Math.min(off + MAX_LOW_IDS, g.size()))));
                }
            }
            // Merge smallest adjacent buckets if more than 64 groups exist.
            while (buckets.size() > MAX_HIGH_IDS) {
                int bestIdx = 0;
                int bestSum = Integer.MAX_VALUE;
                for (int i = 0; i < buckets.size() - 1; i++) {
                    int sum = buckets.get(i).size() + buckets.get(i + 1).size();
                    if (sum <= MAX_LOW_IDS && sum < bestSum) {
                        bestSum = sum;
                        bestIdx = i;
                    }
                }
                if (bestSum == Integer.MAX_VALUE) {
                    // Fallback: assign sequential 12-bit IDs across the 4096-ID space.
                    for (int i = 0; i < endpoints.size(); i++) {
                        endpoints.get(i).destId = i & 0xFFF;
                    }
                    buckets.clear();
                    break;
                }
                buckets.get(bestIdx).addAll(buckets.get(bestIdx + 1));
                buckets.remove(bestIdx + 1);
            }
            for (int high = 0; high < buckets.size(); high++) {
                List<Endpoint> bucket = buckets.get(high);
                for (int low = 0; low < bucket.size(); low++) {
                    bucket.get(low).destId = ((high & 0x3F) << 6) | (low & 0x3F);
                }
            }
        }

        Map<String, Endpoint> byDestKey = new HashMap<String, Endpoint>();
        for (Endpoint ep : endpoints) {
            if (ep.portIndex >= 0 && ep.client instanceof NOCSlave) {
                NOCSlave slave = (NOCSlave) ep.client;
                slave.setPortDestID(ep.portName, ep.destId);
                if (ep.portIndex == 0 || slave.getDestID() == 0) {
                    slave.setDestID(ep.destId);
                }
            } else {
                ep.client.setDestID(ep.destId);
            }
            byDestKey.put(ep.destKey(), ep);
        }
        return byDestKey;
    }

    private static String findAttachedSwitchName(String endpointSite, NocGraph graph) {
        for (Link link : graph.getInLinks(endpointSite)) {
            if (isSwitchSiteType(link.srcType)) {
                return link.srcSite;
            }
        }
        for (Link link : graph.getOutLinks(endpointSite)) {
            if (isSwitchSiteType(link.dstType)) {
                return link.dstSite;
            }
        }
        return endpointSite;
    }

    private static String routingTableKey(String switchSite, ChannelDemand demand,
                                          NocGraph graph, boolean sharedHighIds) {
        if (!sharedHighIds) {
            return demand.destKey;
        }
        // When High IDs are shared across >64 endpoints, only switches directly adjacent to the
        // destination differentiate by Mid/Low bits; remote switches route uniformly by High ID.
        for (Link link : graph.getOutLinks(switchSite)) {
            if (link.dstSite.equals(demand.endSite)) {
                return demand.destKey;
            }
        }
        return "H:" + demand.destHighId;
    }

    private static final class SearchNode implements Comparable<SearchNode> {
        final int linkId;
        final double cost;
        final int switchLat;

        SearchNode(int linkId, double cost) {
            this(linkId, cost, 0);
        }

        SearchNode(int linkId, double cost, int switchLat) {
            this.linkId = linkId;
            this.cost = cost;
            this.switchLat = switchLat;
        }

        @Override
        public int compareTo(SearchNode other) {
            int cmp = Double.compare(this.cost, other.cost);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(this.switchLat, other.switchLat);
            return cmp != 0 ? cmp : Integer.compare(this.linkId, other.linkId);
        }
    }

    private static List<Link> routeSingleChannel(
            ChannelDemand demand,
            NocGraph graph,
            double[] linkLoad,
            double linkCapacityMBps,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>> vcCdg,
            boolean sharedHighIds) {

        if (demand.requiredLatency > 0) {
            List<Link> bounded = routeSingleChannelWithBudget(demand, graph, linkLoad, linkCapacityMBps,
                    committedOutPort, vcCdg, sharedHighIds, demand.requiredLatency, false);
            if (bounded != null) {
                return bounded;
            }
            List<Link> minLat = routeSingleChannelWithBudget(demand, graph, linkLoad, linkCapacityMBps,
                    committedOutPort, vcCdg, sharedHighIds, demand.requiredLatency, true);
            if (minLat != null) {
                return minLat;
            }
        }
        return routeSingleChannelWithBudget(demand, graph, linkLoad, linkCapacityMBps,
                committedOutPort, vcCdg, sharedHighIds, 0, false);
    }

    private static List<Link> routeSingleChannelWithBudget(
            ChannelDemand demand,
            NocGraph graph,
            double[] linkLoad,
            double linkCapacityMBps,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>> vcCdg,
            boolean sharedHighIds,
            int maxLatency,
            boolean latencyOnly) {

        Set<Long> forbiddenTurns = new HashSet<Long>();
        for (int attempt = 0; attempt < 8; attempt++) {
            List<Link> path = runLinkDijkstra(demand, graph, linkLoad, linkCapacityMBps,
                    committedOutPort, vcCdg, forbiddenTurns, sharedHighIds, maxLatency, latencyOnly);
            if (path == null) {
                return null;
            }
            Long cycleTurn = findCycleClosingTurn(path, vcCdg);
            if (cycleTurn == null) {
                return path;
            }
            forbiddenTurns.add(cycleTurn);
        }
        return null;
    }

    private static List<Link> runLinkDijkstra(
            ChannelDemand demand,
            NocGraph graph,
            double[] linkLoad,
            double linkCapacityMBps,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>> vcCdg,
            Set<Long> forbiddenTurns,
            boolean sharedHighIds,
            int maxLatency,
            boolean latencyOnly) {

        int numLinks = graph.links.size();
        if (numLinks == 0) {
            return null;
        }
        double[] bestDist = new double[numLinks];
        int[] prevLink = new int[numLinks];
        Arrays.fill(bestDist, Double.POSITIVE_INFINITY);
        Arrays.fill(prevLink, -1);

        PriorityQueue<SearchNode> pq = new PriorityQueue<SearchNode>();
        for (Link link : graph.getOutLinks(demand.startSite)) {
            if (!link.srcPort.equals(demand.startPort)) {
                continue;
            }
            int initLat = isSwitchSiteType(link.dstType) ? switchLatency(link.dstType) : 0;
            if (maxLatency > 0 && ENDPOINT_BASE_LATENCY + initLat > maxLatency) {
                continue;
            }
            double cost = latencyOnly
                    ? (double) initLat
                    : linkCost(link, demand.requiredBW, linkLoad[link.id], linkCapacityMBps);
            if (cost < bestDist[link.id]) {
                bestDist[link.id] = cost;
                prevLink[link.id] = -1;
                pq.add(new SearchNode(link.id, cost, initLat));
            }
        }

        int goalLinkId = -1;
        while (!pq.isEmpty()) {
            SearchNode cur = pq.poll();
            if (cur.cost > bestDist[cur.linkId]) {
                continue;
            }
            Link inLink = graph.links.get(cur.linkId);
            if (inLink.dstSite.equals(demand.endSite) && inLink.dstPort.equals(demand.endPort)) {
                goalLinkId = cur.linkId;
                break;
            }
            // Only transit through switches, never through another endpoint.
            if (!isSwitchSiteType(inLink.dstType)) {
                continue;
            }

            String sw = inLink.dstSite;
            String committed = null;
            if (!isPassthroughSwitch(inLink.dstType)) {
                Map<String, String> swTable = committedOutPort.get(sw);
                if (swTable != null) {
                    committed = swTable.get(routingTableKey(sw, demand, graph, sharedHighIds));
                }
            }

            for (Link outLink : graph.getOutLinks(sw)) {
                if (committed != null && !outLink.srcPort.equals(committed)) {
                    continue;
                }
                if (!isValidTurn(inLink.dstType, inLink.dstPort, outLink.srcPort)) {
                    continue;
                }
                long tKey = turnKey(inLink.id, outLink.id);
                if (forbiddenTurns.contains(tKey)) {
                    continue;
                }
                if (canReach(vcCdg, outLink.id, inLink.id)) {
                    continue;
                }
                int hopLat = isSwitchSiteType(outLink.dstType) ? switchLatency(outLink.dstType) : 0;
                int nextLat = cur.switchLat + hopLat;
                if (maxLatency > 0 && ENDPOINT_BASE_LATENCY + nextLat > maxLatency) {
                    continue;
                }
                double stepCost = latencyOnly
                        ? (double) hopLat
                        : linkCost(outLink, demand.requiredBW, linkLoad[outLink.id], linkCapacityMBps);
                double nextCost = cur.cost + stepCost;
                if (nextCost < bestDist[outLink.id]) {
                    bestDist[outLink.id] = nextCost;
                    prevLink[outLink.id] = inLink.id;
                    pq.add(new SearchNode(outLink.id, nextCost, nextLat));
                }
            }
        }

        if (goalLinkId < 0) {
            return null;
        }

        ArrayList<Link> rev = new ArrayList<Link>();
        Set<String> visitedSites = new HashSet<String>();
        for (int lid = goalLinkId; lid >= 0; lid = prevLink[lid]) {
            Link link = graph.links.get(lid);
            rev.add(link);
            // Guard against any site revisit within a single path.
            if (!visitedSites.add(link.dstSite)) {
                return null;
            }
        }
        Collections.reverse(rev);
        return rev;
    }

    private static double linkCost(Link link, int reqBW, double curLoad, double capacityMBps) {
        double base = Math.max(1.0, (double) switchLatency(link.dstType));
        double util = (curLoad + reqBW) / capacityMBps;
        double congestion = (util <= 1.0) ? (4.0 * util * util) : (1000.0 * util * util);
        return base + congestion;
    }

    private static long turnKey(int inLinkId, int outLinkId) {
        return (((long) inLinkId) << 32) | (outLinkId & 0xFFFFFFFFL);
    }

    private static boolean canReach(Map<Integer, Set<Integer>> cdg, int startLinkId, int targetLinkId) {
        if (startLinkId == targetLinkId) {
            return true;
        }
        Set<Integer> first = cdg.get(Integer.valueOf(startLinkId));
        if (first == null || first.isEmpty()) {
            return false;
        }
        Queue<Integer> queue = new ArrayDeque<Integer>();
        Set<Integer> visited = new HashSet<Integer>();
        Integer startObj = Integer.valueOf(startLinkId);
        queue.add(startObj);
        visited.add(startObj);
        while (!queue.isEmpty()) {
            Integer cur = queue.poll();
            Set<Integer> nexts = cdg.get(cur);
            if (nexts == null) {
                continue;
            }
            for (Integer nxt : nexts) {
                if (nxt.intValue() == targetLinkId) {
                    return true;
                }
                if (visited.add(nxt)) {
                    queue.add(nxt);
                }
            }
        }
        return false;
    }

    /**
     * Verifies that adding all turns of {@code path} simultaneously to {@code vcCdg}
     * does not introduce a cycle. Returns the first cycle-closing turn key if a
     * cycle would be formed, or {@code null} if acyclic.
     */
    private static Long findCycleClosingTurn(List<Link> path, Map<Integer, Set<Integer>> vcCdg) {
        if (path.size() < 2) {
            return null;
        }
        List<int[]> added = new ArrayList<int[]>(path.size() - 1);
        Long badTurn = null;
        for (int i = 0; i < path.size() - 1; i++) {
            int u = path.get(i).id;
            int v = path.get(i + 1).id;
            if (canReach(vcCdg, v, u)) {
                badTurn = Long.valueOf(turnKey(u, v));
                break;
            }
            Set<Integer> adj = vcCdg.computeIfAbsent(Integer.valueOf(u), k -> new HashSet<Integer>());
            if (adj.add(Integer.valueOf(v))) {
                added.add(new int[] {u, v});
            }
        }
        // Roll back tentative additions (commitPath performs the permanent update).
        for (int[] edge : added) {
            Set<Integer> adj = vcCdg.get(Integer.valueOf(edge[0]));
            if (adj != null) {
                adj.remove(Integer.valueOf(edge[1]));
            }
        }
        return badTurn;
    }

    private static void commitPath(
            ChannelDemand demand,
            List<Link> path,
            NocGraph graph,
            double[] linkLoad,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>> vcCdg,
            boolean sharedHighIds) {

        for (int i = 0; i < path.size(); i++) {
            Link link = path.get(i);
            linkLoad[link.id] += demand.requiredBW;
            if (i < path.size() - 1) {
                Link next = path.get(i + 1);
                String sw = link.dstSite;
                if (isSwitchSiteType(link.dstType) && !isPassthroughSwitch(link.dstType)) {
                    String tKey = routingTableKey(sw, demand, graph, sharedHighIds);
                    committedOutPort.computeIfAbsent(sw, k -> new HashMap<String, String>())
                            .put(tKey, next.srcPort);
                }
                vcCdg.computeIfAbsent(Integer.valueOf(link.id), k -> new HashSet<Integer>())
                        .add(Integer.valueOf(next.id));
            }
        }
    }

    /**
     * Fallback when an earlier forward-routed commitment blocks a new demand to
     * the same destination: rips up demands for that destination, builds a
     * single reverse shortest-path tree rooted at the destination, and re-commits.
     */
    private static List<Link> ripUpAndRouteWithDestTree(
            ChannelDemand failingDemand,
            List<ChannelDemand> routedDemands,
            NocGraph graph,
            double[] linkLoad,
            double linkCapacityMBps,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>>[] cdg,
            boolean sharedHighIds) {

        // Identify all already-routed UNLOCKED demands targeting the same destination (or High ID).
        List<ChannelDemand> ripped = new ArrayList<ChannelDemand>();
        List<ChannelDemand> kept = new ArrayList<ChannelDemand>();
        for (ChannelDemand d : routedDemands) {
            boolean sameDest = sharedHighIds
                    ? (d.destHighId == failingDemand.destHighId)
                    : d.destKey.equals(failingDemand.destKey);
            if (sameDest && !d.locked) {
                ripped.add(d);
            } else {
                kept.add(d);
            }
        }

        List<List<Link>> origPaths = new ArrayList<List<Link>>(ripped.size());
        for (ChannelDemand d : ripped) {
            origPaths.add(d.routedPath);
        }

        // Rebuild linkLoad, committedOutPort, and cdg from kept demands only.
        rebuildState(kept, graph, linkLoad, committedOutPort, cdg, sharedHighIds);

        // Build reverse shortest-path tree from (failingDemand.endSite, failingDemand.endPort).
        Map<Integer, Integer> nextLinkInTree = buildReverseDestTree(
                failingDemand.endSite, failingDemand.endPort, graph, linkLoad, linkCapacityMBps);

        List<Link> newPath = extractTreePath(failingDemand, graph, nextLinkInTree);
        if (newPath == null
                || !isPathConsistentWithTable(failingDemand, newPath, graph, committedOutPort, sharedHighIds)
                || findCycleClosingTurn(newPath, cdg[failingDemand.vc]) != null) {
            restoreRippedState(kept, ripped, origPaths, graph, linkLoad, committedOutPort, cdg, sharedHighIds);
            return null;
        }

        // Tentatively commit newPath so ripped demands validate against it too.
        commitPath(failingDemand, newPath, graph, linkLoad, committedOutPort, cdg[failingDemand.vc], sharedHighIds);

        // Re-route and validate every ripped demand transactionally.
        List<List<Link>> replacementPaths = new ArrayList<List<Link>>(ripped.size());
        for (ChannelDemand d : ripped) {
            List<Link> p = d.destKey.equals(failingDemand.destKey)
                    ? extractTreePath(d, graph, nextLinkInTree)
                    : routeSingleChannel(d, graph, linkLoad, linkCapacityMBps,
                            committedOutPort, cdg[d.vc], sharedHighIds);
            if (p == null
                    || !isPathConsistentWithTable(d, p, graph, committedOutPort, sharedHighIds)
                    || findCycleClosingTurn(p, cdg[d.vc]) != null) {
                restoreRippedState(kept, ripped, origPaths, graph, linkLoad, committedOutPort, cdg, sharedHighIds);
                return null;
            }
            replacementPaths.add(p);
            commitPath(d, p, graph, linkLoad, committedOutPort, cdg[d.vc], sharedHighIds);
        }

        // All replacement paths validated cleanly: install them and leave state ready for
        // the caller's commitPath(failingDemand, newPath, ...) without double-counting.
        for (int i = 0; i < ripped.size(); i++) {
            ripped.get(i).routedPath = replacementPaths.get(i);
        }
        rebuildState(kept, graph, linkLoad, committedOutPort, cdg, sharedHighIds);
        for (ChannelDemand d : ripped) {
            commitPath(d, d.routedPath, graph, linkLoad, committedOutPort, cdg[d.vc], sharedHighIds);
        }
        return newPath;
    }

    private static void rebuildState(
            List<ChannelDemand> demands,
            NocGraph graph,
            double[] linkLoad,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>>[] cdg,
            boolean sharedHighIds) {
        Arrays.fill(linkLoad, 0.0);
        committedOutPort.clear();
        for (int v = 0; v < NUM_VCS; v++) {
            cdg[v].clear();
        }
        for (ChannelDemand d : demands) {
            commitPath(d, d.routedPath, graph, linkLoad, committedOutPort, cdg[d.vc], sharedHighIds);
        }
    }

    private static void restoreRippedState(
            List<ChannelDemand> kept,
            List<ChannelDemand> ripped,
            List<List<Link>> origPaths,
            NocGraph graph,
            double[] linkLoad,
            Map<String, Map<String, String>> committedOutPort,
            Map<Integer, Set<Integer>>[] cdg,
            boolean sharedHighIds) {
        rebuildState(kept, graph, linkLoad, committedOutPort, cdg, sharedHighIds);
        for (int i = 0; i < ripped.size(); i++) {
            ChannelDemand d = ripped.get(i);
            d.routedPath = origPaths.get(i);
            commitPath(d, d.routedPath, graph, linkLoad, committedOutPort, cdg[d.vc], sharedHighIds);
        }
    }

    private static boolean isPathConsistentWithTable(
            ChannelDemand demand,
            List<Link> path,
            NocGraph graph,
            Map<String, Map<String, String>> committedOutPort,
            boolean sharedHighIds) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        Map<String, String> localCommit = new HashMap<String, String>();
        for (int i = 0; i < path.size() - 1; i++) {
            Link link = path.get(i);
            Link next = path.get(i + 1);
            if (!link.dstSite.equals(next.srcSite)
                    || !isValidTurn(link.dstType, link.dstPort, next.srcPort)) {
                return false;
            }
            String sw = link.dstSite;
            if (isSwitchSiteType(link.dstType) && !isPassthroughSwitch(link.dstType)) {
                String tKey = routingTableKey(sw, demand, graph, sharedHighIds);
                Map<String, String> swTable = committedOutPort.get(sw);
                if (swTable != null) {
                    String existing = swTable.get(tKey);
                    if (existing != null && !existing.equals(next.srcPort)) {
                        return false;
                    }
                }
                String local = localCommit.get(sw + "|" + tKey);
                if (local != null && !local.equals(next.srcPort)) {
                    return false;
                }
                localCommit.put(sw + "|" + tKey, next.srcPort);
            }
        }
        return true;
    }

    private static List<Link> resolveExistingChannelPath(
            NOCChannel existingCh, ChannelDemand demand, NocGraph graph) {
        if (existingCh == null || existingCh.getChannelPath() == null) {
            return null;
        }
        List<String> nodes = existingCh.getChannelPath();
        if (nodes.size() < 2 || (nodes.size() & 1) != 0) {
            return null;
        }
        String expStart = demand.startSite + "/" + demand.startPort;
        String expEnd = demand.endSite + "/" + demand.endPort;
        if (!expStart.equals(nodes.get(0)) || !expEnd.equals(nodes.get(nodes.size() - 1))) {
            return null;
        }
        List<Link> links = new ArrayList<Link>(nodes.size() / 2);
        for (int i = 0; i < nodes.size(); i += 2) {
            String srcSpec = nodes.get(i);
            String dstSpec = nodes.get(i + 1);
            int sSlash = srcSpec.indexOf('/');
            int dSlash = dstSpec.indexOf('/');
            if (sSlash <= 0 || dSlash <= 0) {
                return null;
            }
            String srcSite = srcSpec.substring(0, sSlash);
            String srcPort = srcSpec.substring(sSlash + 1);
            String dstSite = dstSpec.substring(0, dSlash);
            String dstPort = dstSpec.substring(dSlash + 1);
            Link matched = null;
            for (Link cand : graph.getOutLinks(srcSite)) {
                if (cand.srcPort.equals(srcPort) && cand.dstSite.equals(dstSite)
                        && cand.dstPort.equals(dstPort)) {
                    matched = cand;
                    break;
                }
            }
            if (matched == null) {
                return null;
            }
            links.add(matched);
        }
        return links;
    }

    private static Integer getExistingDestId(Endpoint ep) {
        if (ep.portIndex >= 0 && ep.client instanceof NOCSlave) {
            NOCSlave slave = (NOCSlave) ep.client;
            return slave.getPortDestIDMap().get(ep.portName);
        }
        return Integer.valueOf(ep.client.getDestID());
    }

    private static boolean hasSharedHighIds(Map<String, Endpoint> endpointByDestKey) {
        Set<Integer> seenHigh = new HashSet<Integer>();
        for (Endpoint ep : endpointByDestKey.values()) {
            int high = (ep.destId >> 6) & 0x3F;
            if (!seenHigh.add(Integer.valueOf(high))) {
                return true;
            }
        }
        return false;
    }

    private static Map<Integer, Integer> buildReverseDestTree(
            String endSite, String endPort, NocGraph graph,
            double[] linkLoad, double linkCapacityMBps) {

        int numLinks = graph.links.size();
        double[] bestDist = new double[numLinks];
        Arrays.fill(bestDist, Double.POSITIVE_INFINITY);
        Map<Integer, Integer> nextLink = new HashMap<Integer, Integer>();
        Map<String, String> lockedSwitchOutPort = new HashMap<String, String>();

        PriorityQueue<SearchNode> pq = new PriorityQueue<SearchNode>();
        for (Link link : graph.getInLinks(endSite)) {
            if (!link.dstPort.equals(endPort)) {
                continue;
            }
            double cost = linkCost(link, 0, linkLoad[link.id], linkCapacityMBps);
            bestDist[link.id] = cost;
            nextLink.put(Integer.valueOf(link.id), Integer.valueOf(-1));
            pq.add(new SearchNode(link.id, cost));
        }

        while (!pq.isEmpty()) {
            SearchNode cur = pq.poll();
            if (cur.cost > bestDist[cur.linkId]) {
                continue;
            }
            Link outLink = graph.links.get(cur.linkId);
            String sw = outLink.srcSite;
            if (!isSwitchSiteType(outLink.srcType)) {
                continue;
            }
            if (!isPassthroughSwitch(outLink.srcType)) {
                String existingOut = lockedSwitchOutPort.get(sw);
                if (existingOut != null && !existingOut.equals(outLink.srcPort)) {
                    continue;
                }
                lockedSwitchOutPort.put(sw, outLink.srcPort);
            }
            for (Link inLink : graph.getInLinks(sw)) {
                if (!isValidTurn(outLink.srcType, inLink.dstPort, outLink.srcPort)) {
                    continue;
                }
                double nextCost = cur.cost + linkCost(inLink, 0, linkLoad[inLink.id], linkCapacityMBps);
                if (nextCost < bestDist[inLink.id]) {
                    bestDist[inLink.id] = nextCost;
                    nextLink.put(Integer.valueOf(inLink.id), Integer.valueOf(outLink.id));
                    pq.add(new SearchNode(inLink.id, nextCost));
                }
            }
        }
        return nextLink;
    }

    private static List<Link> extractTreePath(ChannelDemand demand, NocGraph graph,
                                              Map<Integer, Integer> nextLinkInTree) {
        for (Link startLink : graph.getOutLinks(demand.startSite)) {
            if (!startLink.srcPort.equals(demand.startPort)) {
                continue;
            }
            if (!nextLinkInTree.containsKey(Integer.valueOf(startLink.id))) {
                continue;
            }
            ArrayList<Link> path = new ArrayList<Link>();
            Set<Integer> seen = new HashSet<Integer>();
            int curId = startLink.id;
            while (curId >= 0) {
                if (!seen.add(Integer.valueOf(curId))) {
                    return null;
                }
                Link link = graph.links.get(curId);
                path.add(link);
                Integer nxt = nextLinkInTree.get(Integer.valueOf(curId));
                if (nxt == null) {
                    return null;
                }
                curId = nxt.intValue();
            }
            Link last = path.get(path.size() - 1);
            if (last.dstSite.equals(demand.endSite) && last.dstPort.equals(demand.endPort)) {
                return path;
            }
        }
        return null;
    }

    static List<ChannelType> requiredChannels(CommunicationType commType) {
        if (commType == null) {
            return Arrays.asList(CANONICAL_CHANNEL_ORDER);
        }
        switch (commType) {
            case MEMORY_MAPPED_FULL:
                return Arrays.asList(ChannelType.WRITE, ChannelType.WRITE_RESPONSE,
                        ChannelType.READ, ChannelType.READ_REQUEST);
            case MEMORY_MAPPED_READ:
                return Arrays.asList(ChannelType.READ, ChannelType.READ_REQUEST);
            case MEMORY_MAPPED_WRITE:
                return Arrays.asList(ChannelType.WRITE, ChannelType.WRITE_RESPONSE);
            case STREAM:
                return Collections.singletonList(ChannelType.WRITE);
            default:
                return Arrays.asList(CANONICAL_CHANNEL_ORDER);
        }
    }

    /**
     * Assigns a hardware-legal Versal virtual channel index (0..7) for the
     * given channel type and traffic class. Each of the four channel types maps
     * to a disjoint pair of virtual channels to avoid protocol-level deadlock:
     * READ_REQ={0,4}, WRITE={1,5}, READ={2,6}, WRITE_RESP={3,7}.
     */
    static int assignVC(ChannelType channelType, TrafficClass trafficClass) {
        boolean highPriority = (trafficClass == TrafficClass.LOW_LATENCY
                || trafficClass == TrafficClass.ISOCHRONOUS);
        switch (channelType) {
            case READ_REQUEST:
                return highPriority ? 0 : 4;
            case WRITE:
                return highPriority ? 5 : 1;
            case READ:
                return highPriority ? 2 : 6;
            case WRITE_RESPONSE:
                return highPriority ? 7 : 3;
            default:
                return 0;
        }
    }

    private static boolean isMultiPortMemoryController(NOCClient client) {
        return client != null
                && (client.isDDRC() || client.getComponentType() == ComponentType.HBMMC);
    }

    /**
     * Checks whether {@code vc} belongs to the hardware-legal virtual channel pair for
     * {@code channelType}: READ_REQUEST={0,4}, WRITE={1,5}, READ={2,6}, WRITE_RESPONSE={3,7}.
     */
    static boolean isLegalVcForChannel(ChannelType channelType, int vc) {
        if (channelType == null) {
            return false;
        }
        switch (channelType) {
            case READ_REQUEST:
                return vc == 0 || vc == 4;
            case WRITE:
                return vc == 1 || vc == 5;
            case READ:
                return vc == 2 || vc == 6;
            case WRITE_RESPONSE:
                return vc == 3 || vc == 7;
            default:
                return false;
        }
    }

    /**
     * Computes required NoC channel bandwidth in MB/s from the AXI connection
     * bandwidth, average burst length, and master AXI data width.
     *
     * <p>Transmitted NoC flit bytes (including partially filled final flits and
     * ceiling packet header/response/request flits) are normalized by actual useful
     * AXI payload bytes per burst across all four channel types.
     */
    static int computeChannelRequiredBW(NOCConnection conn, ChannelType channelType) {
        int axiWidth = conn.getSource().getAxiDataWidth();
        long widthBits = axiWidth > 0 ? axiWidth : 128L;
        switch (channelType) {
            case WRITE: {
                int bw = conn.getWriteBandwidth();
                if (bw <= 0) return 0;
                int burst = Math.max(1, conn.getWriteAverageBurst());
                double payloadBytes = (double) burst * widthBits / 8.0;
                long dataFlits = Math.max(1L, ((long) burst * widthBits + 127L) / 128L);
                long numPackets = (dataFlits + MAX_FLITS_PER_PACKET - 1L) / MAX_FLITS_PER_PACKET;
                double txBytes = (double) (dataFlits + numPackets) * FLIT_BYTES;
                return Math.max(1, (int) Math.round(bw * txBytes / payloadBytes));
            }
            case WRITE_RESPONSE: {
                int bw = conn.getWriteBandwidth();
                if (bw <= 0) return 0;
                int burst = Math.max(1, conn.getWriteAverageBurst());
                double payloadBytes = (double) burst * widthBits / 8.0;
                long dataFlits = Math.max(1L, ((long) burst * widthBits + 127L) / 128L);
                long numPackets = (dataFlits + MAX_FLITS_PER_PACKET - 1L) / MAX_FLITS_PER_PACKET;
                double txBytes = (double) numPackets * FLIT_BYTES;
                return Math.max(1, (int) Math.round(bw * txBytes / payloadBytes));
            }
            case READ: {
                int bw = conn.getReadBandwidth();
                if (bw <= 0) return 0;
                int burst = Math.max(1, conn.getReadAverageBurst());
                double payloadBytes = (double) burst * widthBits / 8.0;
                long dataFlits = Math.max(1L, ((long) burst * widthBits + 127L) / 128L);
                double txBytes = (double) dataFlits * FLIT_BYTES;
                return Math.max(1, (int) Math.round(bw * txBytes / payloadBytes));
            }
            case READ_REQUEST: {
                int bw = conn.getReadBandwidth();
                if (bw <= 0) return 0;
                int burst = Math.max(1, conn.getReadAverageBurst());
                double payloadBytes = (double) burst * widthBits / 8.0;
                long dataFlits = Math.max(1L, ((long) burst * widthBits + 127L) / 128L);
                long numPackets = (dataFlits + MAX_FLITS_PER_PACKET - 1L) / MAX_FLITS_PER_PACKET;
                double txBytes = (double) numPackets * FLIT_BYTES;
                return Math.max(1, (int) Math.round(bw * txBytes / payloadBytes));
            }
            default:
                return 0;
        }
    }

    private static int parsePortIndex(String portName) {
        if (portName == null || !portName.startsWith(NOCJSONUtil.JSON_FIELD_PORT_PREFIX)) {
            return 0;
        }
        try {
            return Integer.parseInt(portName.substring(NOCJSONUtil.JSON_FIELD_PORT_PREFIX.length()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
