/*
 *
 * Copyright (c) 2021 Ghent University.
 * Copyright (c) 2022-2024, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Yun Zhou, Ghent University.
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Queue;
import java.util.Set;
import java.util.function.Function;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.design.tools.LUTTools;
import com.xilinx.rapidwright.device.BELPin;
import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.device.Wire;
import com.xilinx.rapidwright.placer.blockplacer.Point;
import com.xilinx.rapidwright.placer.blockplacer.SmallestEnclosingCircle;
import com.xilinx.rapidwright.router.RouteNode;
import com.xilinx.rapidwright.router.RouteThruHelper;
import com.xilinx.rapidwright.router.UltraScaleClockRouting;
import com.xilinx.rapidwright.router.VersalClockRouting;
import com.xilinx.rapidwright.util.Pair;
import com.xilinx.rapidwright.util.Utils;

/**
 * A collection of methods for routing global signals, i.e. GLOBAL_CLOCK, VCC and GND.
 * Adapted from RapidWright APIs.
 */
public class GlobalSignalRouting {
    private static final HashSet<String> lutOutputPinNames;
    static {
        lutOutputPinNames = new HashSet<>();
        for (String cle : new String[]{"L", "M"}) {
            for (char pin : LUTTools.lutLetters) {
                // UltraScale/UltraScale+
                lutOutputPinNames.add("CLE_CLE_" + cle + "_SITE_0_" + pin + "_O");
                lutOutputPinNames.add("CLE_CLE_" + cle + "_SITE_0_" + pin + "MUX");
                // Versal
                for (int siteIndex = 0; siteIndex < 2; siteIndex++) {
                    lutOutputPinNames.add("CLE_SLICE" + cle + "_TOP_" + siteIndex + "_" + pin + "_O_PIN");
                    lutOutputPinNames.add("CLE_SLICE" + cle + "_TOP_" + siteIndex + "_" + pin + "Q_PIN");
                    // Q2 pin cannot be used otherwise leads to "Invalid Programming for Site"
                }
            }
        }
    }

    /**
     * Routes a clk enable net with input data.
     * @param clk The net to be routed.
     * @param routesToSinkINTTiles A map storing routes from CLK_OUT to different INT tiles that
     * connect to sink pins of a global clock net.
     * @param device The target device needed to get routing path representation with nodes from names.
     * @param getNodeStatus Lambda for indicating the status of a Node: available, in-use (preserved
     *                      for same net as we're routing), or unavailable (preserved for other net).
     */
    public static void routeClkWithPartialRoutes(Net clk,
                                                 Map<String, List<String>> routesToSinkINTTiles,
                                                 Device device,
                                                 Function<Node, NodeStatus> getNodeStatus) {
        Map<String, List<Node>> dstINTtilePaths = getListOfNodesFromRoutes(device, routesToSinkINTTiles);
        // Not import path after HDSTR
        Set<PIP> clkPIPs = new HashSet<>();
        Map<String, RouteNode> horDistributionLines = new HashMap<>();

        for (List<Node> nodes : dstINTtilePaths.values()) {
            clkPIPs.addAll(RouterHelper.getPIPsFromNodes(nodes));

            Node hDistr = nodes.get(nodes.size() - 1);
            RouteNode hdistr = new RouteNode(hDistr);
            horDistributionLines.put(getDominateClockRegionOfNode(hDistr), hdistr);
        }
        clk.setPIPs(clkPIPs);

        Map<RouteNode, List<SitePinInst>> lcbMappings = getLCBPinMappings(clk.getPins(), getNodeStatus);

        UltraScaleClockRouting.routeToLCBs(clk, getStartingPoint(horDistributionLines, device), lcbMappings.keySet());

        // route LCBs to sink pins
        UltraScaleClockRouting.routeLCBsToSinks(clk, lcbMappings, getNodeStatus);

        Set<PIP> clkPIPsWithoutDuplication = new HashSet<>(clk.getPIPs());
        clk.setPIPs(clkPIPsWithoutDuplication);
    }

    private static Map<ClockRegion, Set<RouteNode>> getStartingPoint(Map<String, RouteNode> crDistLines, Device dev) {
        Map<ClockRegion, Set<RouteNode>> startingPoints = new HashMap<>();
        for (Entry<String, RouteNode> crRouteNode : crDistLines.entrySet()) {
            String crName = crRouteNode.getKey();
            ClockRegion cr = dev.getClockRegion(crName);
            startingPoints.computeIfAbsent(cr, (k) -> new HashSet<>()).add(crRouteNode.getValue());
        }
        return startingPoints;
    }

    private static String getDominateClockRegionOfNode(Node node) {
        // This is needed because a HDISTR for clock region X3Y2 can have a base tile in clock region X2Y2,
        // observed with clock routing of the optical-flow design.
        Map<String, Integer> crCounts = new HashMap<>();
        for (Wire wire : node.getAllWiresInNode()) {
            ClockRegion cr = wire.getTile().getClockRegion();
            if (cr == null) {
                continue;
            }
            crCounts.merge(cr.getName(), 1, Integer::sum);
        }

        String dominate = null;
        int max = 0;
        for (Entry<String, Integer> crCount : crCounts.entrySet()) {
            String cr = crCount.getKey();
            Integer count = crCount.getValue();
            if (count > max) {
                max = count;
                dominate = cr;
            }
        }

        return dominate;
    }

    /**
     * Gets a list of nodes for each destination, e.g. each clock region or sink INT tile, based on a list of the node names.
     * @param device The target device.
     * @param routes The given routes consisting of node names.
     * @return A map storing a list of nodes for each destination.
     */
    private static Map<String, List<Node>> getListOfNodesFromRoutes(Device device, Map<String, List<String>> routes) {
        Map<String, List<Node>> dstPaths = new HashMap<>();
        for (Entry<String, List<String>> dstRoute : routes.entrySet()) {
            String dst = dstRoute.getKey();
            List<Node> pathNodes = new ArrayList<>();
            for (String nodeName : dstRoute.getValue()) {
                Node node = Node.getNode(nodeName, device);
                if (node != null) {
                    pathNodes.add(node);
                } else {
                    System.err.println("ERROR: Null Node found under name: " + nodeName);
                }
            }
            dstPaths.put(dst, pathNodes);
        }
        return dstPaths;
    }

    /**
     * Routes a clock net by dividing the target clock regions into two groups and
     * routes to the two groups with different centroid nodes.
     * 
     * @param clk           The clock to be routed.
     * @param device        The design device.
     * @param getNodeStatus Lambda for indicating the status of a Node: available,
     *                      in-use (preserved for same net as we're routing), or
     *                      unavailable (preserved for other net).
     * @param usedRoutingTracks A map to keep track of which routing tracks have
     *                      already been used for each clock region.
     */
    public static void symmetricClkRouting(Net clk, Device device,
            Function<Node, NodeStatus> getNodeStatus,
            Map<Integer, Set<ClockRegion>> usedRoutingTracks) {
        switch (device.getSeries()) {
            case UltraScale:
            case UltraScalePlus:
                symmetricClockRoutingUltraScales(clk, device, getNodeStatus);
                break;
            case Versal:
                symmetricClockRoutingVersal(clk, device, getNodeStatus, usedRoutingTracks);
                break;
            default:
                throw new RuntimeException("ERROR: GlobalSignalRouting.symmetricClkRouting() does not support the " + device.getSeries() + " series.");
        }

        Set<PIP> clkPIPsWithoutDuplication = new HashSet<>(clk.getPIPs());
        clk.setPIPs(clkPIPsWithoutDuplication);
    }

    private static void symmetricClockRoutingUltraScales(Net clk, Device device, Function<Node, NodeStatus> getNodeStatus) {
        // Clock routing on UltraScale/UltraScale+ devices
        assert(device.getSeries() == Series.UltraScale || device.getSeries() == Series.UltraScalePlus);

        // Sinks not fed from an INT tile (e.g. the CLKIN1 or CLKFBIN input of an MMCM, reached from the horizontal
        // distribution through the clock muxes of its CMT tile) are not reached through a leaf clock buffer:
        // they are routed from the clock tree of the other sinks, or straight from the source if there are none
        List<SitePinInst> lcbPins = new ArrayList<>();
        List<SitePinInst> distributionPins = new ArrayList<>();
        for (SitePinInst p : clk.getPins()) {
            if (p.isOutPin()) continue;
            if (RouterHelper.projectInputPinToINTNode(p) == null) {
                distributionPins.add(p);
            } else {
                lcbPins.add(p);
            }
        }
        if (lcbPins.isEmpty() && !distributionPins.isEmpty()) {
            VersalClockRouting.routeNonLCBPins(clk, distributionPins, getNodeStatus);
            return;
        }

        Set<ClockRegion> clockRegions = getFabricClockRegionsOfPins(lcbPins).getFirst();

        Map<RouteNode, List<SitePinInst>> lcbMappings = getLCBPinMappings(lcbPins, getNodeStatus);

        ClockRegion centroid = findCentroid(clk, device);
        // Route through a clock root in the centroid clock region and the horizontal distribution tracks of the
        // sinks' clock regions to the leaf clock buffers, avoiding the tracks of clocks already routed (e.g. when
        // two clock buffers share the muxes onto the routing tracks, as the BUFGCE_HDIOs of a RCLK_HDIO tile do).
        // There is no downward branch when no leaf clock buffer sink is at or below the clock root, which the
        // sinks routed from the distribution (e.g. MMCM inputs) can leave. Should the centroid not be reachable
        // from the clock buffer (the routing tracks turn from horizontal to vertical only once, and some clock
        // regions have no clock routing) or all its tracks be blocked, try the nearest other clock regions
        boolean routed = false;
        for (ClockRegion root : getClockRootCandidates(centroid)) {
            List<ClockRegion> upClockRegions = new ArrayList<>();
            List<ClockRegion> downClockRegions = new ArrayList<>();
            // divides clock regions into two groups
            divideClockRegions(clockRegions, root, upClockRegions, downClockRegions);
            routed = UltraScaleClockRouting.routeBUFGToLCBs(clk, root, upClockRegions, downClockRegions,
                    lcbMappings.keySet(), getNodeStatus);
            if (routed) {
                break;
            }
        }
        if (!routed) {
            throw new RuntimeException("ERROR: Unable to route clock " + clk + " to its centroid clock region " + centroid);
        }

        UltraScaleClockRouting.routeLCBsToSinks(clk, lcbMappings, getNodeStatus);

        if (!distributionPins.isEmpty()) {
            VersalClockRouting.routeNonLCBPins(clk, distributionPins, getNodeStatus);
        }
    }

    private static void symmetricClockRoutingVersal(Net clk, Device device,
            Function<Node, NodeStatus> getNodeStatus,
            Map<Integer, Set<ClockRegion>> usedRoutingTracks) {
        // Clock routing on Versal devices
        assert(device.getSeries() == Series.Versal);

        Pair<Set<ClockRegion>, List<SitePinInst>> usedCRsAndNonLCBPinsTuple = getFabricClockRegionsOfNet(clk);
        // NOC and PS clock pins can be driven by LCBs in neighboring clock regions.
        // Use the actual selected LCBs as distribution targets instead of a superset
        // of possible neighboring regions.
        Map<Node, List<SitePinInst>> lcbMappings = VersalClockRouting.routeLCBsToSinks(clk, getNodeStatus);
        // XPLL deskew feedback inputs that were given a leaf clock buffer are routed as leaves of the
        // clock tree, not from the clock distribution
        List<SitePinInst> nonLCBPins = usedCRsAndNonLCBPinsTuple.getSecond();
        nonLCBPins.removeIf((p) -> VersalClockRouting.isDeskewFeedbackPin(p)
                && lcbMappings.values().stream().anyMatch((pins) -> pins.contains(p)));
        Set<ClockRegion> usedClockRegions = getClockRegionsOfNodes(lcbMappings.keySet());
        if (usedClockRegions.isEmpty()) {
            usedClockRegions = usedCRsAndNonLCBPinsTuple.getFirst();
        }
        if (usedClockRegions.isEmpty()) {
            // No sinks reached through leaf clock buffers (e.g. a clock buffer only driving
            // the input of another clock buffer): no clock tree needed, route straight from the source
            VersalClockRouting.routeNonLCBPins(clk, nonLCBPins, getNodeStatus);
            return;
        }
        SitePinInst source = clk.getSource();
        SiteTypeEnum sourceTypeEnum = source.getSiteTypeEnum();
        if (sourceTypeEnum == SiteTypeEnum.BUFGCTRL || sourceTypeEnum == SiteTypeEnum.BUFGCE_DIV) {
            // BUFGCTRL and BUFGCE_DIV sites are in the same clock tiles as the BUFGCE sites and their
            // outputs reach the horizontal routing tracks in the same way: route them as BUFGCE sources
            sourceTypeEnum = SiteTypeEnum.BUFGCE;
        }
        // In US/US+ clock routing, we use two VROUTE nodes to reach the clock regions above and below the centroid.
        // However, we can see that Vivado only uses one VROUTE node in the centroid clock region for Versal clock routing,
        // and reach the above and below clock regions by VDISTR nodes.

        // Identify invalid tracks to use by looking at used tracks and checking for
        // overlapping clock regions
        Set<Integer> unavailableTracks = new HashSet<Integer>();
        if (usedRoutingTracks != null) {
            for (ClockRegion cr : usedClockRegions) {
                for (Entry<Integer, Set<ClockRegion>> e : usedRoutingTracks.entrySet()) {
                    if (e.getValue().contains(cr)) {
                        unavailableTracks.add(e.getKey());
                    }
                }
            }
        }

        ClockRegion centroid = findCentroid(clk, device);
        Node centroidHRouteNode;

        if (sourceTypeEnum == SiteTypeEnum.BUFG_FABRIC) {
            // These source sites are located in the middle of the device. The path from the output pin to VROUTE matches the following pattern:
            // NODE_GLOBAL_BUFG (the output node with a suffix "_O") ->
            // NODE_GLOBAL_BUFG (has a suffix "_O_PIN") ->
            // NODE_GLOBAL_GCLK ->
            // NODE_GLOBAL_VROUTE (located in the same clock region of the source site)

            // Notice that Vivado always uses the above VROUTE node, there is no need to find a centroid clock region to route to.
            centroidHRouteNode = source.getConnectedNode();
        } else if (sourceTypeEnum == SiteTypeEnum.BUFGCE || sourceTypeEnum == SiteTypeEnum.BUFG_GT) {
            // Assume that these source sites are located in the bottom of the device (Y=0).
            // The path from the output pin to VROUTE matches the following pattern:
            //   NODE_GLOBAL_BUFG -> NODE_GLOBAL_BUFG -> NODE_GLOBAL_GCLK ->  NODE_GLOBAL_HROUTE_HSR -> NODE_GLOBAL_VROUTE
            // which is similar to US/US+ clock routing.
            // Notice that we have to quickly reach a NODE_GLOBAL_HROUTE_HSR node, and if we allow the Y coordinate of centroid to be bigger than 1,
            // we may fail to do so. Thus, we need to force the Y-coordinate of centroid to be 1.
            // BUFG_GT sites (in the GT columns, at the left and right edges of the device) are
            // similar: NODE_GLOBAL_BUFG -> NODE_GLOBAL_BUFG -> NODE_GLOBAL_GCLK -> NODE_GLOBAL_HROUTE,
            // from which the horizontal routing tracks lead to the centroid
            Node clkRoutingLine = VersalClockRouting.routeBUFGToNearestRoutingTrack(clk, getNodeStatus);// first HROUTE
            Pair<Node, ClockRegion> result = findCentroid(clk, clkRoutingLine, centroid, true,
                    getNodeStatus, unavailableTracks, usedClockRegions);
            centroidHRouteNode = result.getFirst();
            centroid = result.getSecond();
        } else if (sourceTypeEnum == SiteTypeEnum.BUFG_PS) {
            // These source sites are located in the middle of the device. The path from the
            // output pin to HROUTE matches the following pattern:
            // NODE_GLOBAL_BUFG (has a suffix "_O_PIN") ->
            // NODE_GLOBAL_BUFG (the output node with a suffix "_O") ->
            // NODE_GLOBAL_HROUTE (located in the same clock region)
            centroidHRouteNode = VersalClockRouting.routeBUFGToNearestRoutingTrack(clk, getNodeStatus);// first HROUTE
        } else {
            throw new RuntimeException("ERROR: Routing clock net with source type " + sourceTypeEnum + " not supported.");
        }

        // If the source and centroid are in the same row, we do not need to traverse vertical routing tracks
        boolean noVrouteNeeded = centroidHRouteNode.getTile().getClockRegion().getRow() == centroid.getRow();

        Pair<Node, ClockRegion> centroidResult = findCentroid(clk, centroidHRouteNode, centroid,
                noVrouteNeeded, getNodeStatus, unavailableTracks,
                usedClockRegions);
        Node vroute = centroidResult.getFirst();
        centroid = centroidResult.getSecond();
        
        // Attach the CLOCK_ROOT property <CLOCK_REGION>:<NODE>
        clk.getLogicalNet().addProperty("CLOCK_ROOT", centroid.toString() + ":" + vroute.toString());
        // We will only support balanced for now
        clk.getLogicalNet().addProperty("CLOCK_VTREE_TYPE", "balanced");

        Map<ClockRegion, Node> upDownDistLines = VersalClockRouting
                .routeToHorizontalDistributionLines(clk, vroute, usedClockRegions,
                        false, getNodeStatus);

        // Route non-LCB driven pins (such as driving clocks off chip via an IOB)
        VersalClockRouting.routeNonLCBPins(clk, nonLCBPins, getNodeStatus);

        VersalClockRouting.routeDistributionToLCBs(clk, upDownDistLines, lcbMappings, getNodeStatus);

        // Populate used routing track for any other clocks being routed
        if (usedRoutingTracks != null) {
            Integer track = VersalClockRouting.getRoutingTrackIndex(vroute);
            if (track == null) {
                System.err.println("WARNING: Unable to identify clock track for " + clk);
            } else {
                clk.getLogicalNet().addProperty("CLOCK_TRACK", track);
                // Clocks whose clock regions do not overlap may share a track (see unavailableTracks
                // above): keep the clock regions of all the clocks using it
                Set<ClockRegion> trackClockRegions = usedRoutingTracks.computeIfAbsent(track,
                        (k) -> new HashSet<>());
                assert (Collections.disjoint(trackClockRegions, usedClockRegions));
                trackClockRegions.addAll(usedClockRegions);
            }
        }
    }

    /**
     * Iteratively attempts to find a viable centroid based on architecture and
     * availability.
     * 
     * @param clk               The clock net being routed
     * @param start             The start node to search for a centroid
     * @param origCentroid      This is the pre-calculated centroid based on the
     *                          placed clock loads.
     * @param noVrouteNeeded    Pass thru flag for routeToCentroid that doesn't
     *                          require passing through a VROUTE.
     * @param getNodeStatus     Function to identify nodes availability for use.
     * @param unavailableTracks Tracks that are used by other clocks already routed.
     *                          When chosing a centroid, we also pick a track that
     *                          will persist for the rest of the clock tree. We need
     *                          to pre-emptively avoid clock tracks that have
     *                          already been used in the same clock region foot
     *                          print of this clock net.
     * @return The routing node found and the clock region of the centroid.
     */
    private static Pair<Node, ClockRegion> findCentroid(Net clk, Node start, ClockRegion origCentroid, 
            boolean noVrouteNeeded, Function<Node, NodeStatus> getNodeStatus, Set<Integer> unavailableTracks,
            Set<ClockRegion> clockRegions) {
        Node vroute = null;
        int currIdx = 0;
        
        int minY = Integer.MAX_VALUE;
        int maxY = 0;
        for (ClockRegion cr : clockRegions) {
            minY = Math.min(minY, cr.getInstanceY());
            maxY = Math.max(maxY, cr.getInstanceY());
        }
        Device device = origCentroid.getDevice();
        // Clock roots on Versal appear to only be possible on odd-numbered columns
        int clkRootXCoord = origCentroid.getColumn() % 2 == 0 ? origCentroid.getInstanceX() + 1
                : origCentroid.getInstanceX();
        Integer preferredYCoord = VersalClockRouting.getPreferredClockRootYCoord(clk, device, minY, maxY);
        int clkRootYCoord = preferredYCoord == null ? origCentroid.getInstanceY() : preferredYCoord;

        // If the current column doesn't work, try neighboring ones on both sides
        List<Integer> colOffsets = Arrays.asList(0, -2, 2, -4, 4, -6, 6);

        ClockRegion proposedClkRoot = null;
        
        do {
            proposedClkRoot = device.getClockRegion(clkRootYCoord,
                    clkRootXCoord + colOffsets.get(currIdx));
            if (proposedClkRoot != null && proposedClkRoot.getApproximateCenter() != null) {
                vroute = VersalClockRouting.routeToCentroid(clk, start, proposedClkRoot,
                        noVrouteNeeded,
                        getNodeStatus, unavailableTracks);
            }
            // If we weren't successful, loop around and try neighbors
            currIdx++;
        } while (vroute == null && currIdx < colOffsets.size());
        if (vroute == null) {
            throw new RuntimeException("ERROR: Unable to find a centroid CR for clock " + clk);
        }
        assert (proposedClkRoot != null);
        return new Pair<Node, ClockRegion>(vroute, proposedClkRoot);
    }

    private static Set<ClockRegion> getClockRegionsOfNodes(Set<Node> nodes) {
        Set<ClockRegion> clockRegions = new HashSet<>();
        for (Node node : nodes) {
            clockRegions.add(node.getTile().getClockRegion());
        }
        return clockRegions;
    }

    /**
     * Evaluates all possible centroid column offset indices for a given candidate.
     * This is used in conjunction with iterative centroid exploration.
     * 
     * @param candidateCentroid The pre-selected centroid based on the placed loads
     *                          on the clock net.
     * @return The list of column index offsets sorted by lowest absolute value
     *         (starting with 0).
     */
    private static List<Integer> getOtherRowCentroidCandidates(ClockRegion candidateCentroid) {
        int columns = candidateCentroid.getDevice().getNumOfClockRegionsColumns();
        int candidateIdx = candidateCentroid.getColumn();
        List<Integer> rowOffsets = new ArrayList<>();
        for (int i=0; i < columns; i++) {
            rowOffsets.add(i - candidateIdx);
        }
        Collections.sort(rowOffsets, (a,b) -> Integer.compare(Math.abs(a), Math.abs(b)));
        return rowOffsets;
    }
    
    /**
     * Gets clock regions of a net's sink pins.
     * @param clk The net in question.
     * @return A list of clock regions of the net's sink pins.
     */
    private static Pair<Set<ClockRegion>, List<SitePinInst>> getFabricClockRegionsOfNet(Net clk) {
        return getFabricClockRegionsOfPins(clk.getPins());
    }

    private static Pair<Set<ClockRegion>, List<SitePinInst>> getFabricClockRegionsOfPins(List<SitePinInst> pins) {
        Set<ClockRegion> clockRegions = new HashSet<>();
        List<SitePinInst> offFabricClkSinks = new ArrayList<>();
        for (SitePinInst pin : pins) {
            if (pin.isOutPin()) continue;
            Tile t = pin.getTile();
            ClockRegion cr = t.getClockRegion();
            SiteInst si = pin.getSiteInst();
            if (Utils.isIOB(si)) {
                offFabricClkSinks.add(pin);
            } else if (t.getDevice().getSeries() == Series.Versal && VersalClockRouting.isDrivenByGlobalClockNode(pin)) {
                // Clock buffer inputs (e.g. BUFGCE cascades) are reached directly from the
                // clock tree, not through a leaf clock buffer of their clock region
                offFabricClkSinks.add(pin);
            } else if (Utils.isPS(si)) {
                if (cr == null) {
                    // The PS8 tile of an UltraScale+ device is outside the clock regions: its clock inputs are
                    // reached through a leaf clock buffer of the clock region of their INT tile
                    cr = getClockRegionOfSink(pin);
                    if (cr != null) clockRegions.add(cr);
                } else {
                    // PS clock input will be driven by East CR neighbor
                    clockRegions.add(cr.getNeighborClockRegion(0, 1));
                }
            } else if (Utils.isNOC(si)) {
                // NOC sites might also need to look at neighbors for LCB 
                clockRegions.add(cr);
                for (int dx : new int[] {1, -1}) {
                    ClockRegion neighbor = cr.getNeighborClockRegion(0, dx);
                    if (neighbor != null) clockRegions.add(neighbor);
                }
            } else {
                clockRegions.add(cr);
            }
        }
        return new Pair<>(clockRegions, offFabricClkSinks);
    }

    /**
     * Divides the clock regions of a clock into those in the row of its clock root and above it, driven from the
     * vertical distribution track going up from the root, and those below it, driven from the one going down.
     */
    private static void divideClockRegions(Set<ClockRegion> clockRegions, ClockRegion centroid, List<ClockRegion> upClockRegions,
            List<ClockRegion> downClockRegions) {
        for (ClockRegion cr : clockRegions) {
            if (cr.getInstanceY() >= centroid.getInstanceY()) {
                upClockRegions.add(cr);
            } else {
                downClockRegions.add(cr);
            }
        }
    }

    /**
     * Maps each sink SitePinInsts of a clock net to a leaf clock buffer node.
     * @param clkPins List of clock pins in question.
     * @return A map between leaf clock buffer nodes and sink SitePinInsts.
     */
    public static Map<RouteNode, List<SitePinInst>> getLCBPinMappings(List<SitePinInst> clkPins,
                                                                      Function<Node,NodeStatus> getNodeStatus) {
        Map<RouteNode, List<SitePinInst>> lcbMappings = new HashMap<>();
        List<Node> lcbCandidates = new ArrayList<>();
        Set<Node> usedLcbs = new HashSet<>();
        for (SitePinInst p : clkPins) {
            if (p.isOutPin()) continue;
            assert(lcbCandidates.isEmpty());
            Node intNode = RouterHelper.projectInputPinToINTNode(p);
            if (intNode == null) {
                throw new RuntimeException("Unable to get INT tile for pin " + p);
            }

            outer: for (Node prev : intNode.getAllUphillNodes()) {
                NodeStatus prevNodeStatus = getNodeStatus.apply(prev);
                if (prevNodeStatus == NodeStatus.UNAVAILABLE) {
                    continue;
                }

                for (Node prevPrev : prev.getAllUphillNodes()) {
                    if (prevPrev.getIntentCode() != IntentCode.NODE_GLOBAL_LEAF) {
                        continue;
                    }

                    NodeStatus prevPrevNodeStatus = getNodeStatus.apply(prevPrev);
                    if (prevPrevNodeStatus == NodeStatus.UNAVAILABLE) {
                        continue;
                    }

                    if (usedLcbs.contains(prevPrev) || prevPrevNodeStatus == NodeStatus.INUSE) {
                        lcbCandidates.clear();
                        lcbCandidates.add(prevPrev);
                        break outer;
                    }

                    assert(prevPrevNodeStatus == NodeStatus.AVAILABLE);
                    lcbCandidates.add(prevPrev);
                }
            }

            if (lcbCandidates.isEmpty()) {
                throw new RuntimeException("ERROR: No mapped LCB to SitePinInst " + p);
            }
            Node n = lcbCandidates.get(0);
            RouteNode rn = new RouteNode(n.getTile(), n.getWireIndex());
            lcbMappings.computeIfAbsent(rn, (k) -> new ArrayList<>()).add(p);
            usedLcbs.add(n);
            lcbCandidates.clear();
        }

        return lcbMappings;
    }

    private static final int MIN_CR_HEIGHT_FOR_CENTROID_ELIGIBILITY = 40;

    private static boolean centroidEligible(ClockRegion candidate) {
        // Check if we can use this clock region
        Tile lowerLeft = candidate.getLowerLeft();
        Tile upperLeft = candidate.getUpperLeft();
        int tileHeight = 0;
        if (lowerLeft != null && upperLeft != null) {
            tileHeight = Math.abs(lowerLeft.getRow() - upperLeft.getRow());
        }
        return tileHeight > MIN_CR_HEIGHT_FOR_CENTROID_ELIGIBILITY;
    }

    /** Maximum number of clock regions tried as the clock root of an UltraScale clock. */
    private static final int MAX_CLOCK_ROOT_CANDIDATES = 9;

    /**
     * Gets the clock regions to try as the clock root of an UltraScale clock: the centroid clock region first,
     * then the nearest other clock regions eligible as a centroid (fewest rows away first, as the root's row
     * splits the clock tree into its upper and lower halves).
     * @param centroid The centroid clock region.
     * @return The clock regions to try, in order.
     */
    private static List<ClockRegion> getClockRootCandidates(ClockRegion centroid) {
        Device device = centroid.getDevice();
        List<ClockRegion> candidates = new ArrayList<>();
        for (int row = 0; row < device.getNumOfClockRegionRows(); row++) {
            for (int col = 0; col < device.getNumOfClockRegionsColumns(); col++) {
                ClockRegion cr = device.getClockRegion(row, col);
                if (cr != null && cr != centroid && cr.getApproximateCenter() != null && centroidEligible(cr)) {
                    candidates.add(cr);
                }
            }
        }
        candidates.sort(Comparator.comparingInt((ClockRegion cr) -> Math.abs(cr.getRow() - centroid.getRow())
                        + Math.abs(cr.getColumn() - centroid.getColumn()))
                .thenComparingInt((cr) -> Math.abs(cr.getRow() - centroid.getRow())));
        candidates.add(0, centroid);
        return candidates.subList(0, Math.min(candidates.size(), MAX_CLOCK_ROOT_CANDIDATES));
    }

    /**
     * Gets the clock region of a sink pin: that of its tile or, for a tile outside the clock regions (e.g. the PS8
     * tile of an UltraScale+ device), that of the INT tile through which it is reached.
     * @param pin The sink pin.
     * @return The clock region of the sink pin, or null if there is none.
     */
    private static ClockRegion getClockRegionOfSink(SitePinInst pin) {
        ClockRegion cr = pin.getTile().getClockRegion();
        if (cr == null) {
            Node intNode = RouterHelper.projectInputPinToINTNode(pin);
            if (intNode != null) {
                cr = intNode.getTile().getClockRegion();
            }
        }
        return cr;
    }

    /**
     * Finds the centroid clock region of a clock net.
     * @param clk The clock net of a design.
     * @param device The device of the design.
     * @return The centroid clock region of a clock net.
     */
    private static ClockRegion findCentroid(Net clk, Device device) {
        HashSet<Point> sitePinInstTilePoints = new HashSet<>();
        for (SitePinInst spi : clk.getPins()) {
            if (spi.isOutPin()) continue;
            ClockRegion c = getClockRegionOfSink(spi);
            if (c == null) continue;
            sitePinInstTilePoints.add(new Point(c.getColumn(),c.getRow()));
        }
        Point center = SmallestEnclosingCircle.getCenterPoint(sitePinInstTilePoints);
        ClockRegion centroid = device.getClockRegion(center.y, center.x);
        // Check if we can use this clock region
        if (!centroidEligible(centroid)) {
            // Snap to the closest legal clock region
            if (centroid.getRow() == 0) {
                centroid = centroid.getNeighborClockRegion(1, 0);
            } else if (centroid.getRow() == device.getNumOfClockRegionRows() - 1) {
                centroid = centroid.getNeighborClockRegion(-1, 0);
            }
        }

        return centroid;
    }

    /**
     * Routes pins from a static net (GND or VCC).
     * @param pins A list of static pins to be routed (must all be on the same net).
     * @param getNodeState Lambda to get a node's status (available, unavailable, already in-use).
     * @param design The {@link Design} instance to use.
     * @param routeThruHelper The {@link RouteThruHelper} instance to use.
     */
    public static void routeStaticNet(List<SitePinInst> pins,
                                      Function<Node,NodeStatus> getNodeState,
                                      Design design, RouteThruHelper routeThruHelper) {
        Queue<Node> q = new ArrayDeque<>();
        Set<Node> usedRoutingNodes = new HashSet<>();
        Map<Node, Node> nextNode = new HashMap<>();
        List<Node> pathNodes = new ArrayList<>();
        List<SitePin> sitePinsToCreate = new ArrayList<>();
        final Node INVALID_NODE = new Node(null, Integer.MAX_VALUE);
        assert(INVALID_NODE.isInvalidNode());

        // VCC wires are not expected to leave its tile
        EnumSet<IntentCode> assertIntentCodeOfPoppedNodesOnVcc;
        Series series = design.getDevice().getSeries();
        assertIntentCodeOfPoppedNodesOnVcc = EnumSet.of(
                IntentCode.NODE_PINFEED,
                IntentCode.NODE_PINBOUNCE,
                IntentCode.INTENT_DEFAULT,
                IntentCode.NODE_GLOBAL_GCLK // e.g. MMCM_CLKIN2, MMCM_CLKFBIN
        );
        boolean isVersal = false;
        if (series == Series.UltraScale) {
            // On UltraScale, certain site pins (e.g. SLICE/CKEN_B1[1-4], SLICE/SRST_B[12])
            // do not have an uphill PIP to VCC_WIRE (instead they have one to GND_WIRE, which
            // Vivado itself chooses not to use)

            // INT_NODE_GLOBAL_\d+_OUT[01], uphill of CTRL_[EW]_B[0-9]
            // corresponding to CKEN_B[1-4] and SRST_B[12] site pins
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_LOCAL);
            // INT_INT_SINGLE_\d+_INT_OUT uphill of INT_NODE_GLOBAL_\d+_OUT[01]
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_SINGLE);
        } else if (series == Series.UltraScalePlus) {
            // No new intent codes
        } else if (series == Series.Versal) {
            isVersal = true;
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_IMUX);
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_CLE_CTRL);
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_INTF_CTRL);
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_IRI);
            assertIntentCodeOfPoppedNodesOnVcc.add(IntentCode.NODE_OPTDELAY); // e.g. INTF_PSS_TL_TILE_X15Y56/IF_COE_IMUX93 on vp1202
        } else {
            throw new RuntimeException("ERROR: Unsupported series " + series);
        }

        // Collect all node-sink pairs to be routed
        Net currNet = null;
        Map<Node,SitePinInst> nodeToRouteToSink = new HashMap<>();
        for (SitePinInst sink : pins) {
            if (currNet == null) {
                currNet = sink.getNet();
                assert(currNet != null);
            } else {
                assert(currNet == sink.getNet());
            }
            assert(!sink.isOutPin());
            if (isVersal && currNet.isGNDNet() && sink.getSiteTypeEnum() == SiteTypeEnum.XPLL
                    && sink.getName().equals("PWRDWN")) {
                // The PWRDWN pin does not need to be routed to GND
                sink.setRouted(true);
            }

            if (sink.isRouted()) {
                continue;
            }

            Node node = sink.getConnectedNode();
            if (getNodeState.apply(node) != NodeStatus.INUSE) {
                throw new RuntimeException("ERROR: Site pin " + sink + " is not available for net " + currNet);
            } else if (node.getIntentCode() == IntentCode.NODE_DEDICATED
                    && !(Utils.isIOB(sink.getSiteInst()) && RouterHelper.projectInputPinToINTNode(sink) != null)) {
                // Skip dedicated nodes that don't reach the INT tile
                // e.g. XPIO_NIBBLE_SC_5_X0Y0/XPIO_IOBPAIR_5_IBUF_DISABLE_M_PIN on vp1202
                // (except IO buffer inputs that do, e.g. the OP_M/OP_S input of an XPIO output
                // buffer with a constant input, reached through site routethrus below)
                assert(isVersal);
                continue;
            }
            nodeToRouteToSink.put(node, sink);
        }

        // Sort them by their tile, ensuring that sinks in the same tile are routed in sequence
        // to maximize sharing
        List<Node> nodesToRoute = new ArrayList<>(nodeToRouteToSink.keySet());
        nodesToRoute.sort(Comparator.comparing((n) -> n.getTile().getUniqueAddress()));

        NetType netType = currNet.getType();
        for (Node node : nodesToRoute) {
            int watchdog = 20000;
            SitePinInst sink = nodeToRouteToSink.get(node);
            if (usedRoutingNodes.contains(node)) {
                sink.setRouted(true);
            } else {
                assert(nextNode.isEmpty());
                // Use an invalid node as the sink's prev node, as that's what we'll be looking for
                // during trace-back. This is necessary because `null` cannot be used since `null`
                // is what Map uses internally to indicate key is not present.
                nextNode.put(node, INVALID_NODE);
                // The input of an IO buffer (e.g. an output buffer with a constant input) is reached
                // through site routethrus onto dedicated nodes and other non-INT nodes
                boolean ioSink = Utils.isIOB(sink.getSiteInst());
                boolean dedicatedSink = node.getIntentCode() == IntentCode.NODE_DEDICATED;
                assert(q.isEmpty());
                q.add(node);
                search: while ((node = q.poll()) != null) {
                    assert(!usedRoutingNodes.contains(node));
                    assert(!node.isTied());
                    IntentCode intentCode = node.getIntentCode();
                    assert(netType != NetType.VCC || ioSink || assertIntentCodeOfPoppedNodesOnVcc.contains(intentCode));

                    SitePin sitePin = getStaticSourceSitePin(design, node, netType);
                    if (sitePin != null) {
                        // Unused LUT source found, terminate search
                        sitePinsToCreate.add(sitePin);
                        break;
                    }

                    TileTypeEnum tileTypeEnum = node.getTile().getTileTypeEnum();
                    // On Versal, only allow IRI routethrus on BLI_CLE_BOT_CORE* tile types
                    boolean notIriRoutethru = !isVersal ||
                            (intentCode != IntentCode.NODE_IRI &&
                            tileTypeEnum != TileTypeEnum.BLI_CLE_BOT_CORE &&
                            tileTypeEnum != TileTypeEnum.BLI_CLE_BOT_CORE_MY);
                    for (Node uphillNode : node.getAllUphillNodes()) {
                        if (routeThruHelper.isRouteThru(uphillNode, node)) {
                            if (notIriRoutethru) {
                                // An IO buffer input is reached from the fabric through routethrus onto
                                // dedicated nodes (e.g. Versal XPIO OP_M/OP_S: XPHY D*->O0*, OPFF D1->Q;
                                // UltraScale+ HPIO OP: XIPHY bitslice TX): allow those if the site is free
                                if (!ioSink || intentCode != IntentCode.NODE_DEDICATED ||
                                        !isRouteThruAvailable(design, currNet, uphillNode, node)) {
                                    continue;
                                }
                            } else if (!isRouteThruAvailable(design, currNet, uphillNode, node)) {
                                // IRI routethrus are allowed, but only through a free site
                                continue;
                            }
                        }

                        IntentCode uphillIntentCode = uphillNode.getIntentCode();
                        switch(uphillIntentCode) {
                            case NODE_GLOBAL_VDISTR:
                            case NODE_GLOBAL_HROUTE:
                            case NODE_GLOBAL_HDISTR:
                            case NODE_HLONG:
                            case NODE_VLONG:
                            case NODE_GLOBAL_VROUTE:
                            case NODE_GLOBAL_LEAF:
                            case NODE_GLOBAL_BUFG:
                                continue;
                            // Versal
                            case NODE_HLONG6:
                            case NODE_HLONG10:
                            case NODE_VLONG7:
                            case NODE_VLONG12:
                                continue;
                            case NODE_CLE_CNODE:
                                // Only allow PIPs from NODE_{CLE,INTF}_CNODE to NODE_{CLE,INTF}_CTRL intent codes
                                // (NODE_CLE_NODEs can also be used to re-enter the INT tile --- do not allow this
                                // so that these precious resources are not consumed by the static router thereby
                                // blocking the signal router from using them)
                                if (intentCode != IntentCode.NODE_CLE_CTRL) {
                                    continue;
                                }
                                break;
                            case NODE_INTF_CNODE:
                                if (intentCode != IntentCode.NODE_INTF_CTRL) {
                                    continue;
                                }
                                break;

                            // VCC net should never need to use S/D/Q nodes ...
                            case NODE_SINGLE:
                            case NODE_DOUBLE:
                            case NODE_HQUAD:
                            case NODE_VQUAD:
                            // Versal
                            case NODE_HSINGLE:
                            case NODE_VSINGLE:
                            case NODE_HDOUBLE:
                            case NODE_VDOUBLE:
                                if (netType == NetType.VCC) {
                                    assert(series == Series.UltraScale);
                                    if (uphillIntentCode == IntentCode.NODE_SINGLE) {
                                        // ... except for UltraScale where certain site pins have no direct connection to VCC_WIRE
                                        // and even then, only consider INT_INT_SINGLE_\d+_INT_OUT "singles" that stay within the
                                        // same tile
                                        if (uphillNode.getAllWiresInNode().length > 1) {
                                            continue;
                                        }
                                        assert(uphillNode.getWireName().matches("INT_INT_SINGLE_\\d+_INT_OUT"));
                                        break;
                                    }
                                    continue;
                                }
                                break;
                        }

                        if (nextNode.putIfAbsent(uphillNode, node) != null) {
                            // Uphill node has already been visited
                            continue;
                        }

                        if (usedRoutingNodes.contains(uphillNode)) {
                            // uphillNode is known to be already part of this net's routing
                            node = uphillNode;
                            break search;
                        }

                        boolean tiedToVcc = uphillNode.isTiedToVcc();
                        boolean tiedToGnd = uphillNode.isTiedToGnd();
                        if (tiedToVcc || tiedToGnd) {
                            if ((netType == NetType.VCC && tiedToVcc) ||
                                (netType == NetType.GND && tiedToGnd)) {
                                // We've found the correct new VCC/GND source so terminate the search here
                                node = uphillNode;
                                break search;
                            }
                            // Wrong VCC/GND source, do not put in queue
                            continue;
                        }

                        NodeStatus status = getNodeState.apply(uphillNode);
                        if (status == NodeStatus.UNAVAILABLE) {
                            continue;
                        }
                        if (status == NodeStatus.INUSE) {
                            // uphillNode is just discovered to be already part of this net's routing
                            SitePinInst uphillSink = nodeToRouteToSink.get(uphillNode);
                            if (uphillSink == null || uphillSink.isRouted()) {
                                // uphillNode is not a sink to be routed, or is one that's already been routed, terminate
                                node = uphillNode;
                                break search;
                            }
                        }

                        q.add(uphillNode);
                    }
                    watchdog--;
                    if (watchdog < 0) {
                        node = null;
                        break;
                    }
                }
                if (node == null) {
                    if (!dedicatedSink) {
                        System.err.println("ERROR: Failed to route " + currNet.getName() + " pin " + sink);
                    }
                    // (else: a dedicated IO pin that the projection reached but routing does not,
                    // e.g. an XPIO IBUF_DISABLE_M: left unrouted, as dedicated pins always were)
                } else {
                    // trace forward for a complete path
                    do {
                        usedRoutingNodes.add(node);
                        pathNodes.add(node);
                        node = nextNode.get(node);
                    } while (node != INVALID_NODE);

                    // Note that the static net router goes backward from sinks to sources,
                    // requiring the srcToSinkOrder parameter to be set to true below
                    for (PIP pip : RouterHelper.getPIPsFromNodes(pathNodes, true)) {
                        currNet.addPIP(pip);
                    }

                    pathNodes.clear();
                    sink.setRouted(true);
                }
                assert(pathNodes.isEmpty());
                q.clear();
                nextNode.clear();
            }
        }

        assert(sitePinsToCreate.stream().distinct().count() == sitePinsToCreate.size());
        Set<SitePinInst> netPins = null;
        for (SitePin sitePin : sitePinsToCreate) {
            Site site = sitePin.getSite();
            SiteInst si = design.getSiteInstFromSite(site);
            String pinName = sitePin.getPinName();
            if (si == null) {
                // Create a dummy TIEOFF SiteInst
                String name = SiteInst.STATIC_SOURCE + "_" + site.getName();
                si = new SiteInst(name, site.getSiteTypeEnum());
                si.place(site);
                // Ensure it is not attached to the design
                assert (si.getDesign() == null);
            } else {
                SitePinInst spi = si.getSitePinInst(pinName);
                if (spi != null) {
                    if (spi.getNet() == currNet) {
                        if (netPins == null) {
                            netPins = new HashSet<>(currNet.getPins());
                        }
                        if (!netPins.contains(spi)) {
                            // A source pin left on its site by a routed design whose static net had
                            // its output pins removed before routing (see RWRoute.addStaticNetRoutingTargets()):
                            // add it back to the net
                            currNet.addPin(spi, false);
                        }
                        spi.setRouted(true);
                        continue;
                    }
                    throw new RuntimeException("ERROR: Site pin " + spi.getSitePinName() + " cannot be attached to " +
                            "net '" + currNet.getName() + "' as it's already connected to " +
                            "net '" + spi.getNet().getName() + "'");
                }
            }
            SitePinInst spi = new SitePinInst(pinName, si);
            boolean updateSiteRouting = false;
            currNet.addPin(spi, updateSiteRouting);
            spi.setRouted(true);
        }
    }

    /**
     * Checks if a routethru PIP (e.g. through an XPIO site, or an IRI_QUAD or BLI site on Versal) is free for
     * a net: neither of its site pins is used by another net and no cell occupies a BEL driven by its input
     * pin. Unlike {@link RouteThruHelper#isRouteThruPIPAvailable(Design, PIP)}, the site wires of a routethru
     * that the net itself used (which unrouting the net leaves in place) and <LOCKED> placeholder cells (which
     * mark the BELs of a routethru in a routed design and remain after unrouting) do not block it.
     * @param design The design.
     * @param net The net to be routed through the routethru.
     * @param head The routethru's start node.
     * @param tail The routethru's end node.
     * @return True if the routethru can be used.
     */
    public static boolean isRouteThruAvailable(Design design, Net net, Node head, Node tail) {
        SitePin inPin = head.getSitePin();
        SitePin outPin = tail.getSitePin();
        if (inPin == null || outPin == null) {
            return false;
        }
        SiteInst si = design.getSiteInstFromSite(inPin.getSite());
        if (si == null) {
            return true;
        }
        for (SitePin sitePin : Arrays.asList(inPin, outPin)) {
            Net siteWireNet = si.getNetFromSiteWire(sitePin.getBELPin().getSiteWireName());
            if (siteWireNet != null && siteWireNet != net) {
                return false;
            }
        }
        for (BELPin sink : inPin.getBELPin().getSiteConns()) {
            Cell cell = si.getCell(sink.getBEL());
            if (cell != null && !cell.getName().equals(Cell.LOCKED)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Determines if the given {@link Node} instance can serve as our source.
     * @param design The {@link Design} instance to use.
     * @param node The {@link Node} instance in question.
     * @param type The net type to designate the static source type.
     * @return {@link SitePin} if a valid source is found, null otherwise.
     */
    static SitePin getStaticSourceSitePin(Design design,
                                                  Node node,
                                                  NetType type) {
        if (node.getIntentCode() != IntentCode.NODE_CLE_OUTPUT) {
            return null;
        }

        // Look for unused LUT Outputs ([A-H]_O, [A-H]MUX)
        String wireName = node.getWireName();
        if (!lutOutputPinNames.contains(wireName)) {
            return null;
        }

        Tile tile = node.getTile();
        assert(Utils.isCLB(tile.getTileTypeEnum()));
        Site[] sites = tile.getSites();
        boolean isVersal = design.getDevice().getSeries() == Series.Versal;
        int siteIndex;
        if (isVersal) {
            assert(sites.length == 2);
            // Site index is in wire name: e.g. CLE_SLICEL_TOP_0_A_O_PIN
            siteIndex = wireName.charAt(15) - '0';
        } else {
            assert(sites.length == 1);
            siteIndex = 0;
        }
        Site slice = sites[siteIndex];
        SiteInst si = design.getSiteInstFromSite(slice);

        String sitePinName;
        if (isVersal) {
            sitePinName = wireName.substring(17, wireName.length() - 4);

            if (si != null && !isVersalSliceOutputFree(si, sitePinName)) {
                return null;
            }
        } else {
            if (wireName.endsWith("_O")) {
                sitePinName = wireName.substring(wireName.length() - 3);
            } else if (wireName.endsWith("MUX")) {
                sitePinName = wireName.substring(wireName.length() - 4);

                if (si != null) {
                    char lutLetter = sitePinName.charAt(0);
                    Net o6Net = si.getNetFromSiteWire(lutLetter + "_O");
                    if (o6Net != null && o6Net.getType() != type) {
                        // 6LUT is occupied; play it safe and do not consider fracturing as that can require modifying the intra-site routing
                        return null;
                    }

                    Net o5Net = si.getNetFromSiteWire(lutLetter + "5LUT_O5");
                    if (o5Net != null && o5Net.getType() != type) {
                        // 5LUT is occupied
                        return null;
                    }
                }
            } else {
                throw new RuntimeException(wireName);
            }
        }

        if (si != null) {
            Net sitePinNet = si.getNetFromSiteWire(sitePinName);
            if (sitePinNet != null && sitePinNet.getType() != type) {
                return null;
            }
        }

        return new SitePin(slice, sitePinName);
    }

    /**
     * Determines if a Versal SLICEL/SLICEM output pin ([A-H]_O or [A-H]Q) can be driven by a
     * constant without disturbing the logic already placed in its slice.
     * The [A-H]_O pin is driven by the 6LUT's O6 output; it is not free if either LUT of that
     * letter is used (a used 5LUT needs A6 to be high, so O6 is not a free constant).
     * The [A-H]Q pin is driven by OUTMUX[A-H]1, which selects either the flip-flop's Q output
     * or the output of FFMUX[A-H]1; it is additionally not free if that flip-flop or mux is used.
     * @param si The SiteInst of the slice.
     * @param sitePinName The name of the site pin: [A-H]_O or [A-H]Q.
     * @return True if no LUT, flip-flop or intra-site wire behind this site pin is in use.
     */
    private static boolean isVersalSliceOutputFree(SiteInst si, String sitePinName) {
        char letter = sitePinName.charAt(0);
        if (si.getCell(letter + "6LUT") != null || si.getCell(letter + "5LUT") != null) {
            return false;
        }
        if (isSiteWireUsed(si, letter + "5LUT_O5") || isSiteWireUsed(si, letter + "6LUT_O5")) {
            return false;
        }
        if (sitePinName.endsWith("Q")) {
            if (si.getCell(letter + "FF") != null) {
                return false;
            }
            if (isSiteWireUsed(si, letter + "_O") ||
                    isSiteWireUsed(si, "FFMUX" + letter + "1_OUT1") ||
                    isSiteWireUsed(si, letter + "FF_Q")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSiteWireUsed(SiteInst si, String siteWireName) {
        Net net = si.getNetFromSiteWire(siteWireName);
        // Vivado marks site wires of unused elements in a used site (e.g. the Q output of
        // an empty flip-flop) with GLOBAL_USEDNET; these do not carry a signal
        return net != null && !net.isUsedNet();
    }
}
