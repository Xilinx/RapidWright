/*
 * Copyright (c) 2024, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Wenhao Lin, AMD Research and Advanced Development.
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

package com.xilinx.rapidwright.router;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.PriorityQueue;
import java.util.Queue;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.edif.EDIFPropertyValue;
import com.xilinx.rapidwright.rwroute.GlobalSignalRouting;
import com.xilinx.rapidwright.rwroute.NodeStatus;
import com.xilinx.rapidwright.rwroute.RouterHelper;
import com.xilinx.rapidwright.rwroute.RouterHelper.NodeWithPrev;
import com.xilinx.rapidwright.router.VTreeType;
import com.xilinx.rapidwright.util.FileTools;
import com.xilinx.rapidwright.util.Pair;
import com.xilinx.rapidwright.util.Utils;

/**
 * A collection of utility methods for routing clocks on
 * the Versal architecture.
 *
 * Created on: Nov 1, 2024
 */
public class VersalClockRouting {

    public static final String USER_CLOCK_VTREE_TYPE = "USER_CLOCK_VTREE_TYPE";

    private static final EnumSet<IntentCode> hRouteTypes;
    private static final EnumSet<IntentCode> vRouteTypes;
    private static final EnumSet<IntentCode> allRouteTypes;
    
    private static Map<String, Map<Integer, VersalClockTree>> vdistrTrees;
    
    static {
        hRouteTypes = EnumSet.of(
                IntentCode.NODE_GLOBAL_HROUTE,
                IntentCode.NODE_GLOBAL_HROUTE_HSR, 
                IntentCode.NODE_GLOBAL_HROUTE_MED, 
                IntentCode.NODE_GLOBAL_HROUTE_SLOW); 
        vRouteTypes = EnumSet.of(IntentCode.NODE_GLOBAL_VROUTE);
        allRouteTypes = EnumSet.of(
                IntentCode.NODE_GLOBAL_VROUTE, 
                IntentCode.NODE_GLOBAL_HROUTE,
                IntentCode.NODE_GLOBAL_HROUTE_HSR, 
                IntentCode.NODE_GLOBAL_HROUTE_MED,
                IntentCode.NODE_GLOBAL_HROUTE_SLOW);
    }
    
    public static class NodeWithPrevAndCost extends NodeWithPrev implements Comparable<NodeWithPrevAndCost> {
        private static final long serialVersionUID = 2103669135320260630L;
        protected int cost;
        protected int depth;
        public NodeWithPrevAndCost(Node node) {
            super(node);
            setCost(0);
            setDepth(1);
        }
        public NodeWithPrevAndCost(Node node, NodeWithPrev prev, int cost) {
            super(node, prev);
            setCost(cost);
            int depth = 1;
            NodeWithPrev curr = prev;
            while (curr.getPrev() != null) {
                depth++;
                curr = curr.getPrev();
            }
            setDepth(depth);
        }

        public NodeWithPrevAndCost(Node node, NodeWithPrevAndCost prev, int cost) {
            super(node, prev);
            setCost(cost);
            setDepth((prev == null ? 0 : prev.depth) + 1);
        }

        public void setCost(int cost) {
            this.cost = cost;
        }

        public void setDepth(int depth) {
            this.depth = depth;
        }

        @Override
        public int compareTo(NodeWithPrevAndCost that) {
            return Integer.compare(this.cost, that.cost);
        }
    }

    public static Node routeBUFGToNearestRoutingTrack(Net clk, Function<Node, NodeStatus> getNodeStatus) {
        Queue<NodeWithPrev> q = new ArrayDeque<>();
        q.add(new NodeWithPrev(clk.getSource().getConnectedNode()));
        int watchDog = 300;
        while (!q.isEmpty()) {
            NodeWithPrev curr = q.poll();
            if (getNodeStatus.apply(curr) != NodeStatus.AVAILABLE) {
                continue;
            }
            
            IntentCode c = curr.getIntentCode();
            if (c == IntentCode.NODE_GLOBAL_HROUTE_HSR || c == IntentCode.NODE_GLOBAL_HROUTE) {
                List<Node> path = curr.getPrevPath();
                clk.getPIPs().addAll(RouterHelper.getPIPsFromNodes(path));
                return curr;
            }
            for (Node downhill: curr.getAllDownhillNodes()) {
                q.add(new NodeWithPrev(downhill, curr));
            }
            if (watchDog-- == 0) {
                break;
            }
        }
        return null;
    }

    private static final String VROUTE = "VROUTE";
    
    public static Integer getRoutingTrackIndex(Node node) {
        if (node.getIntentCode() == IntentCode.NODE_GLOBAL_VROUTE) {
            String wireName = node.getWireName();
            return Integer.parseInt(wireName.substring(wireName.indexOf(VROUTE) + VROUTE.length()));
        }
        return null;
    }
    
    private static boolean isCentroidCandidateAvailable(Node node, Set<Integer> unavailableTracks) {
        Integer idx = getRoutingTrackIndex(node);
        if (idx == null) return false;
        return !unavailableTracks.contains(idx);
    }
    
    /**
     * Routes a clock from a routing track to a transition point where the clock.
     * fans out and transitions from clock routing tracks to clock distribution.
     * 
     * @param clk                The current clock net to contribute routing.
     * @param startingNode       The intermediate start point of the clock route.
     * @param targetCR        The center clock region or the clock region that is
     *                           one row above or below the center.
     * @param findCentroidHroute The flag to indicate the returned Node should be
     *                           HROUTE in the center or VROUTE going up or down.
     * @param getNodeStatus      Function to call to check if a node is available
     * @param unavailableTracks  Routing tracks that are used by other clocks.
     * @return The node reached, or null if the center cannot be reached.
     */
    public static Node routeToCentroid(Net clk, Node startingNode, ClockRegion targetCR,
            boolean findCentroidHroute, Function<Node, NodeStatus> getNodeStatus,
            Set<Integer> unavailableTracks) {
        Queue<NodeWithPrevAndCost> q = new PriorityQueue<>();
        q.add(new NodeWithPrevAndCost(startingNode));
        int watchDog = 10000;
        Set<Node> visited = new HashSet<>();
        Tile crApproxCenterTile = targetCR.getApproximateCenter();
        EnumSet<IntentCode> targetCodes = findCentroidHroute ? allRouteTypes : vRouteTypes;
        
        // In Vivado solutions, we can always find the pattern:
        // ... -> NODE_GLOBAL_GCLK -> NODE_GLOBAL_VROUTE -> NODE_GLOBAL_VDISTR_LVL2 -> ...
        // and this is how we locate the VROUTE node

        while (!q.isEmpty()) {
            NodeWithPrevAndCost curr = q.poll();
            NodeWithPrev parent = curr.getPrev();
            if (parent != null) {
                IntentCode parentIntentCode = parent.getIntentCode();
                IntentCode currIntentCode = curr.getIntentCode();
                if (vRouteTypes.contains(parentIntentCode) && hRouteTypes.contains(currIntentCode)) {
                    // Disallow ability to go from VROUTE back to HROUTE
                    continue;
                }
            }
            if (getNodeStatus.apply(curr) != NodeStatus.AVAILABLE) {
                continue;
            }

            for (Node downhill : curr.getAllDownhillNodes()) {
                IntentCode downhillIntentCode = downhill.getIntentCode();
                // Only using routing lines to get to centroid
                if (!downhillIntentCode.isVersalClocking()) {
                    continue;
                }

                if (targetCR.equals(downhill.getTile().getClockRegion())
                        && downhillIntentCode == IntentCode.NODE_GLOBAL_VDISTR) {
                    NodeWithPrev centroid = curr;
                    while (!targetCodes.contains(centroid.getIntentCode())) {
                        centroid = centroid.getPrev();
                    }
                    if (isCentroidCandidateAvailable(centroid, unavailableTracks)) {
                        List<Node> path = centroid.getPrevPath();
                        clk.getPIPs().addAll(RouterHelper.getPIPsFromNodes(path));
                        return centroid;
                    }
                }

                if (!findCentroidHroute && hRouteTypes.contains(downhillIntentCode)) {
                    continue;
                }
                if (!visited.add(downhill)) {
                    continue;
                }

                int cost = downhill.getTile().getManhattanDistance(crApproxCenterTile);
                q.add(new NodeWithPrevAndCost(downhill, curr, cost));
            }
            if (watchDog-- == 0) {
                return null;
            }
        }

        return null;
    }

    public static Map<ClockRegion, Node> routeVrouteToVerticalDistributionLines(Net clk,
                                                                                Node vroute,
                                                                                Collection<ClockRegion> clockRegions,
                                                                                Function<Node, NodeStatus> getNodeStatus) {
        Map<ClockRegion, Node> crToVdist = new HashMap<>();
        Queue<NodeWithPrevAndCost> q = new PriorityQueue<>();
        Set<Node> visited = new HashSet<>();
        Set<PIP> allPIPs = new HashSet<>();

        Set<IntentCode> allowedIntentCodes = EnumSet.of(
                IntentCode.NODE_GLOBAL_VDISTR,
                IntentCode.NODE_GLOBAL_VDISTR_LVL1, 
                IntentCode.NODE_GLOBAL_VDISTR_LVL2,
                IntentCode.NODE_GLOBAL_VDISTR_LVL21,
                IntentCode.NODE_GLOBAL_VDISTR_LVL3, 
                IntentCode.NODE_GLOBAL_VDISTR_SHARED,
                IntentCode.NODE_GLOBAL_GCLK);

        // The VROUTE node is the precursor to the clock root, technically the first
        // VDISTR node is the center point. If we have more than one VROUTE->VDISTR
        // transition we end up with multiple clock roots
        NodeWithPrevAndCost clockRootNode = new NodeWithPrevAndCost(vroute);

        // Identify top and bottom clock region spine targets
        int minY = Integer.MAX_VALUE;
        int maxY = 0;
        int x = vroute.getTile().getClockRegion().getInstanceX();
        Device device = clk.getDesign().getDevice();
        for (ClockRegion cr : clockRegions) {
            minY = Math.min(minY, cr.getInstanceY());
            maxY = Math.max(maxY, cr.getInstanceY());
        }
        List<ClockRegion> verticalSpineCRs = new ArrayList<>();
        for (int i = minY; i <= maxY; i++) {
            verticalSpineCRs.add(device.getClockRegion(i, x));
        }

        VersalClockTree clkTree = getVersalClockTree(clk, device, minY, maxY);
        assert (clkTree != null);
        if (clkTree == null) {
            System.err.println("ERROR: No clock tree found for " + device + " Y" + minY + "-Y" + maxY
                    + " while routing clock " + clk + ", skew will be suboptimal.");
        }

        // The vertical distribution trees may not provide a path for every clock region of
        // the range (e.g. for some clock region rows of multi-SLR devices): route those clock
        // regions after the others, straight to a vertical distribution line of their own, and
        // from any node of the distribution routed so far below the clock root
        Map<ClockRegion, List<Pair<IntentCode, ClockRegion>>> distrPaths = new HashMap<>();
        List<ClockRegion> spineCRsWithoutPath = new ArrayList<>();
        // Only route to the vertical distribution lines of the clock region rows with sinks:
        // those of the other rows would be left dangling
        Set<Integer> rowsWithSinks = new HashSet<>();
        for (ClockRegion cr : clockRegions) {
            rowsWithSinks.add(cr.getInstanceY());
        }
        for (ClockRegion cr : verticalSpineCRs) {
            if (!rowsWithSinks.contains(cr.getInstanceY())) {
                continue;
            }
            List<Pair<IntentCode, ClockRegion>> distrPath = getVDistrPath(clkTree, cr);
            if (distrPath.isEmpty()) {
                distrPath = getVDistrPath(null, cr);
                spineCRsWithoutPath.add(cr);
            }
            distrPaths.put(cr, distrPath);
        }
        List<ClockRegion> spineCRsInRoutingOrder = new ArrayList<>(distrPaths.keySet());
        spineCRsInRoutingOrder.sort(Comparator.comparingInt(ClockRegion::getInstanceY));
        spineCRsInRoutingOrder.removeAll(spineCRsWithoutPath);
        spineCRsInRoutingOrder.addAll(spineCRsWithoutPath);
        Set<Node> distrNodes = new HashSet<>();

        for (ClockRegion cr : spineCRsInRoutingOrder) {
            q.clear();
            visited.clear();
            if (spineCRsWithoutPath.contains(cr) && !distrNodes.isEmpty()) {
                // Branch off the vertical distribution already routed, below the clock root: starting from the
                // VROUTE again could transition onto the vertical distribution a second time
                for (Node n : distrNodes) {
                    if (!n.equals(vroute)) {
                        q.add(new NodeWithPrevAndCost(n));
                    }
                }
            } else {
                q.add(clockRootNode);
            }

            List<Pair<IntentCode, ClockRegion>> distrPath = distrPaths.get(cr);
            nextDistrLevel: for (Pair<IntentCode, ClockRegion> target : distrPath) {
                IntentCode targetIC = target.getFirst();
                ClockRegion targetCR = target.getSecond();
                Tile crApproxCenterTile = targetCR.getApproximateCenter();
                
                while (!q.isEmpty()) {
                    NodeWithPrevAndCost curr = q.poll();
                    if (getNodeStatus.apply(curr) != NodeStatus.AVAILABLE) {
                        continue;
                    }
                    IntentCode currIC = curr.getIntentCode();
                    ClockRegion currCR = curr.getTile().getClockRegion();
                    if (currCR != null && targetCR == currCR && currIC == targetIC && drivesDistribution(curr)) {
                        q.clear();
                        visited.clear();
                        q.add(curr);
                        List<Node> path = curr.getPrevPath();
                        allPIPs.addAll(RouterHelper.getPIPsFromNodes(path));
                        distrNodes.addAll(path);
                        if (targetIC == IntentCode.NODE_GLOBAL_VDISTR) {
                            crToVdist.put(cr, curr);
                        }
                        continue nextDistrLevel;
                    }
    
                    for (Node downhill : curr.getAllDownhillNodes()) {
                        if (!allowedIntentCodes.contains(downhill.getIntentCode())) {
                            continue;
                        }
                        if (!visited.add(downhill)) {
                            continue;
                        }
                        int cost = downhill.getTile().getManhattanDistance(crApproxCenterTile) + (curr.depth * 100);
                        q.add(new NodeWithPrevAndCost(downhill, curr, cost));
                    }
                }
                throw new RuntimeException("ERROR: Couldn't route to distribution line in clock region " + cr);
            }
        }
        clk.getPIPs().addAll(allPIPs);

        // Propagate all vdist nodes as sources for other non-spine CRs
        for (ClockRegion cr : clockRegions) {
            if (!crToVdist.containsKey(cr)) {
                ClockRegion correspondingCR = device.getClockRegion(cr.getRow(), x);
                Node vNode = crToVdist.get(correspondingCR);
                if (vNode == null) {
                    throw new RuntimeException("ERROR: No vertical distribution line routed in clock region "
                            + correspondingCR + " for clock region " + cr + " of clock " + clk);
                }
                crToVdist.put(cr, vNode);
            }
        }
        // Remove any spine CRs that don't have sinks
        for (ClockRegion cr : verticalSpineCRs) {
            if (!clockRegions.contains(cr)) {
                crToVdist.remove(cr);
            }
        }

        return crToVdist;
    }

    /**
     * Checks if a vertical distribution node can continue the clock tree, i.e. it
     * drives at least one node. This excludes dead ends such as
     * CLK_REBUF_VERT_VNOC_TOP_COA_TILE_X69Y327/CLK_CMT_DRVR_TRI_1_CLK_OUT_B on
     * xcvc1902, a GLOBAL_VDISTR node in the top clock region row without any
     * downhill node, which would otherwise be picked as the vertical distribution
     * line of that row.
     * @param node The vertical distribution node.
     * @return True if the node drives at least one node.
     */
    private static boolean drivesDistribution(Node node) {
        return !node.getAllDownhillNodes().isEmpty();
    }

    private static List<Pair<IntentCode, ClockRegion>> getVDistrPath(VersalClockTree clkTree,
            ClockRegion target) {
        return clkTree == null ? Arrays.asList(new Pair<>(IntentCode.NODE_GLOBAL_VDISTR, target))
                : clkTree.getClockRegionVDistrPath(target);
    }

    /**
     * For each target clock region, route from the provided vertical distribution line to a
     * horizontal distribution line that has a GLOBAL_GLK child node in this clock region.
     * This simulates the behavior of Vivado.
     * @param clk The current clock net
     * @param crMap A map of target clock regions and their respective vertical distribution lines
     * @return The map of target clock regions and their respective horizontal distribution lines.
     */
    public static Map<ClockRegion, Node> routeVerticalToHorizontalDistributionLines(Net clk,
                                                                                    Map<ClockRegion, Node> crMap,
                                                                                    Function<Node, NodeStatus> getNodeStatus) {
        Map<ClockRegion, Node> distLines = new HashMap<>();
        Queue<NodeWithPrev> q = new ArrayDeque<>();
        Set<PIP> allPIPs = new HashSet<>();
        Set<Node> visited = new HashSet<>();
        nextClockRegion: for (Entry<ClockRegion,Node> e : crMap.entrySet()) {
            q.clear();
            Node vertDistLine = e.getValue();
            q.add(new NodeWithPrev(vertDistLine));
            ClockRegion targetCR = e.getKey();
            visited.clear();
            visited.add(vertDistLine);
            
            while (!q.isEmpty()) {
                NodeWithPrev curr = q.poll();
                if (getNodeStatus.apply(curr) != NodeStatus.AVAILABLE) {
                    continue;
                }
                NodeWithPrev parent = curr.getPrev();
                if (targetCR.equals(curr.getTile().getClockRegion()) &&
                    curr.getIntentCode() == IntentCode.NODE_GLOBAL_GCLK &&
                    parent.getIntentCode() == IntentCode.NODE_GLOBAL_HDISTR_LOCAL) {
                    List<Node> path = curr.getPrevPath();
                    for (int i = 1; i < path.size(); i++) {
                        Node node = path.get(i);
                        if (i > 1) {
                            allPIPs.add(PIP.getArbitraryPIP(node, path.get(i-1)));
                        }
                    }
                    distLines.put(targetCR, parent);
                    continue nextClockRegion;
                }

                for (Node downhill: curr.getAllDownhillNodes()) {
                    IntentCode intentCode = downhill.getIntentCode();
                    if (intentCode != IntentCode.NODE_PINFEED && !intentCode.isVersalClocking()) {
                        continue;
                    }
                    if (!visited.add(downhill)) {
                        continue;
                    }
                    q.add(new NodeWithPrev(downhill, curr));
                }
            }
            throw new RuntimeException("ERROR: Couldn't route to distribution line in clock region " + targetCR);
        }
        clk.getPIPs().addAll(allPIPs);
        return distLines;
    }

    /**
     * Routes from distribution lines to the leaf clock buffers (LCBs)
     * @param clk The current clock net
     * @param distLines A map of target clock regions and their respective horizontal distribution lines
     * @param lcbTargets The target LCB nodes to route the clock
     */
    public static void routeDistributionToLCBs(Net clk, Map<ClockRegion, Node> distLines,
            Map<Node, List<SitePinInst>> lcbTargets, Function<Node, NodeStatus> getNodeStatus) {
        Map<ClockRegion, Set<NodeWithPrevAndCost>> startingPoints = getStartingPoints(distLines);
        routeToLCBs(clk, startingPoints, lcbTargets, getNodeStatus);
    }

    public static Map<ClockRegion, Set<NodeWithPrevAndCost>> getStartingPoints(Map<ClockRegion, Node> distLines) {
        Map<ClockRegion, Set<NodeWithPrevAndCost>> startingPoints = new HashMap<>();
        for (Entry<ClockRegion, Node> e : distLines.entrySet()) {
            ClockRegion cr = e.getKey();
            Node distLine = e.getValue();
            startingPoints.computeIfAbsent(cr, k -> new HashSet<>())
                    .add(new NodeWithPrevAndCost(distLine));
        }
        return startingPoints;
    }

    public static void routeToLCBs(Net clk, Map<ClockRegion, Set<NodeWithPrevAndCost>> startingPoints,
            Map<Node, List<SitePinInst>> lcbTargets, Function<Node, NodeStatus> getNodeStatus) {
        Queue<NodeWithPrevAndCost> q = new PriorityQueue<>();
        Set<PIP> allPIPs = new HashSet<>();
        Set<Node> visited = new HashSet<>();

        nextLCB: for (Entry<Node, List<SitePinInst>> e : lcbTargets.entrySet()) {
            Node lcb = e.getKey();
            q.clear();
            visited.clear();
            Tile lcbTile = lcb.getTile();
            ClockRegion currCR = lcbTile.getClockRegion();
            Set<NodeWithPrevAndCost> starts = startingPoints.getOrDefault(currCR, Collections.emptySet());
            for (NodeWithPrev n : starts) {
                assert(n.getPrev() == null);
            }
            q.addAll(starts);
            while (!q.isEmpty()) {
                NodeWithPrevAndCost curr = q.poll();
                if (getNodeStatus.apply(curr) != NodeStatus.AVAILABLE) {
                    continue;
                }  

                if (lcb.equals(curr)) {
                    List<Node> path = curr.getPrevPath();
                    allPIPs.addAll(RouterHelper.getPIPsFromNodes(path));

                    Set<NodeWithPrevAndCost> s = startingPoints.get(currCR);
                    for (Node n : path) {
                        s.add(new NodeWithPrevAndCost(n));
                    }

                    for (SitePinInst sink : e.getValue()) {
                        sink.setRouted(true);
                    }

                    continue nextLCB;
                }
                for (Node downhill : curr.getAllDownhillNodes()) {
                    // Stay in this clock region
                    if (!currCR.equals(downhill.getTile().getClockRegion())) {
                        continue;
                    }
                    IntentCode intentCode = downhill.getIntentCode();
                    if (intentCode != IntentCode.NODE_PINFEED && !intentCode.isVersalClocking()) {
                        continue;
                    }
                    if (downhill.getWireName().endsWith("_I_CASC_PIN") || downhill.getWireName().endsWith("_CLR_B_PIN")) {
                        continue;
                    }
                    if (!visited.add(downhill)) {
                        continue;
                    }
                    int cost = downhill.getTile().getManhattanDistance(lcbTile) + curr.depth;
                    q.add(new NodeWithPrevAndCost(downhill, curr, cost));
                }
            }
            throw new RuntimeException("ERROR: Couldn't route to leaf clock buffer " + lcb);
        }
        clk.getPIPs().addAll(allPIPs);
    }

    /**
     * Routes from a GLOBAL_VERTICAL_ROUTE to horizontal distribution lines.
     * @param clk The clock net to be routed.
     * @param vroute The node to start the route.
     * @param clockRegions Target clock regions.
     * @param down To indicate if it is routing to the group of top clock regions.
     * @return The map of target clock regions and their respective horizontal distribution lines.
     */
    public static Map<ClockRegion, Node> routeToHorizontalDistributionLines(Net clk,
                                                                            Node vroute,
                                                                            Collection<ClockRegion> clockRegions,
                                                                            boolean down,
                                                                            Function<Node, NodeStatus> getNodeStatus) {
        // First step: map each clock region to a VDISTR node. 
        // The clock region of this VDISTR node should be in the same column of the centroid (X) and the same row of the target clock region (Y). 
        Map<ClockRegion, Node> vertDistLines = routeVrouteToVerticalDistributionLines(clk, vroute, clockRegions, getNodeStatus);

        // Second step: start from the VDISTR node and try to find a HDISTR node in the target clock region.
        return routeVerticalToHorizontalDistributionLines(clk, vertDistLines, getNodeStatus);
    }

    /**
     * Routes a partially routed clock.
     * It will examine the clock net for SitePinInsts and assumes any present are already routed. It
     * then invokes {@link DesignTools#createMissingSitePinInsts(Design, Net)} to discover those not
     * yet routed.
     * @param design  The current design
     * @param clkNet The partially routed clock net to make fully routed
     * @param getNodeStatus Lambda for indicating the status of a Node: available, in-use (preserved
     *                      for same net as we're routing), or unavailable (preserved for other net).
     */
    public static void incrementalClockRouter(Design design,
                                              Net clkNet,
                                              Function<Node,NodeStatus> getNodeStatus) {
        // TODO:
        throw new RuntimeException("ERROR: Incremental clock routing not yet supported for Versal devices.");
    }

    /**
     * Routes a list of unrouted pins from a partially routed clock.
     * @param clkNet The partially routed clock net to make fully routed
     * @param clkPins A list of unrouted pins on the clock net to route
     * @param getNodeStatus Lambda for indicating the status of a Node: available, in-use (preserved
     *                      for same net as we're routing), or unavailable (preserved for other net).
     */
    public static void incrementalClockRouter(Net clkNet,
                                              List<SitePinInst> clkPins,
                                              Function<Node,NodeStatus> getNodeStatus) {
        // TODO:
        throw new RuntimeException("ERROR: Incremental clock routing not yet supported for Versal devices.");
    }

    public static Map<Node, List<SitePinInst>> routeLCBsToSinks(Net clk,
                                                                Function<Node,NodeStatus> getNodeStatus) {
        Map<Node, List<SitePinInst>> lcbMappings = new HashMap<>();
        Set<IntentCode> allowedIntentCodes = EnumSet.of(
            IntentCode.NODE_CLE_CNODE,
            IntentCode.NODE_INTF_CNODE,
            IntentCode.NODE_INODE,
            IntentCode.NODE_PINBOUNCE,
            IntentCode.NODE_CLE_BNODE,
            IntentCode.NODE_INTF_BNODE,
            IntentCode.NODE_IMUX,
            IntentCode.NODE_CLE_CTRL,
            IntentCode.NODE_INTF_CTRL,
            IntentCode.NODE_IRI,
            IntentCode.NODE_PINFEED,
            IntentCode.NODE_GLOBAL_LEAF,
            IntentCode.NODE_DEDICATED
        );
        Set<Node> visited = new HashSet<>();
        Queue<NodeWithPrev> q = new ArrayDeque<>();
        Predicate<Node> isNodeUnavailable = (node) -> getNodeStatus.apply(node) == NodeStatus.UNAVAILABLE;
        Design design = clk.getDesign();
        RouteThruHelper routeThruHelper = new RouteThruHelper(design.getDevice());

        nextPin: for (SitePinInst p: clk.getPins()) {
            if (p.isOutPin() || p.isRouted() || Utils.isIOB(p.getSiteInst())) {
                continue;
            }
            boolean deskewFeedback = false;
            if (isDrivenByGlobalClockNode(p)) {
                if (!isDeskewFeedbackPin(p)) {
                    continue;
                }
                deskewFeedback = true;
            }
            NodeWithPrev sink = new NodeWithPrev(p.getConnectedNode());
            ClockRegion cr = getSinkClockRegion(sink);
            boolean crossCRSink = Utils.isPS(p.getSiteInst()) || Utils.isNOC(p.getSiteInst());
            Set<IntentCode> intentCodes = allowedIntentCodes;
            if (deskewFeedback) {
                // Search from the feedback mux driving the pin, through the nodes from a leaf clock buffer of the
                // fabric next to it only (which can be in another clock region than the pin)
                List<Node> uphill = sink.getAllUphillNodes();
                if (uphill.size() != 1 || isNodeUnavailable.test(uphill.get(0))) {
                    // Left to routeNonLCBPins()
                    continue;
                }
                sink = new NodeWithPrev(uphill.get(0), sink);
                crossCRSink = true;
                intentCodes = DESKEW_FEEDBACK_INTENT_CODES;
            }
            q.clear();
            q.add(sink);

            while (!q.isEmpty()) {
                NodeWithPrev curr = q.poll();
                for (Node uphill : curr.getAllUphillNodes()) {
                    if (!crossCRSink && !uphill.getTile().getClockRegion().equals(cr)) {
                        continue;
                    }
                    IntentCode uphillIntentCode = uphill.getIntentCode();
                    if (!intentCodes.contains(uphillIntentCode)) {
                        continue;
                    }
                    if (deskewFeedback && curr.getIntentCode() == IntentCode.NODE_IRI
                            && routeThruHelper.isRouteThru(uphill, curr)
                            && !GlobalSignalRouting.isRouteThruAvailable(design, clk, uphill, curr)) {
                        // The IRI routethru of the leaf path is not free (its site is used by another net or a
                        // cell); checked before visiting, as another routethru from the same node may be free
                        continue;
                    }
                    if (!visited.add(uphill)) {
                        continue;
                    }
                    if (routeThruHelper.isRouteThru(uphill, curr) && curr.getIntentCode() != IntentCode.NODE_IRI
                            && !isRouteThruToDedicatedNodeAvailable(design, uphill, curr)) {
                        continue;
                    }
                    if (isNodeUnavailable.test(uphill)) {
                        continue;
                    }
                    NodeWithPrev node = new NodeWithPrev(uphill, curr);
                    if (uphillIntentCode == IntentCode.NODE_GLOBAL_LEAF) {
                        List<Node> path = node.getPrevPath();
                        boolean srcToSinkOrder = true;
                        clk.getPIPs().addAll(RouterHelper.getPIPsFromNodes(path, srcToSinkOrder));
                        lcbMappings.computeIfAbsent(uphill, (k) -> new ArrayList<>()).add(p);
                        visited.clear();
                        continue nextPin;
                    }
                    q.add(node);
                }
            }
            if (deskewFeedback) {
                // No leaf clock buffer available: left to routeNonLCBPins()
                visited.clear();
                continue;
            }
            throw new RuntimeException("ERROR: Couldn't route pin " + sink + " to any LCB");
        }

        return lcbMappings;
    }

    /**
     * Gets the clock region whose leaf clock buffers (LCBs) can reach a clock sink: that of the
     * sink's node, unless all the nodes driving it are in another clock region (the clock region
     * of the interface tile through which a hard block is reached, e.g. that of the DCLK input of
     * a CMT_DPLL or CMT_MMCM site on xcvc1902, which is in the clock region row below).
     * @param sinkNode The node of the sink pin.
     * @return The clock region of the LCBs to search for.
     */
    private static ClockRegion getSinkClockRegion(Node sinkNode) {
        ClockRegion cr = sinkNode.getTile().getClockRegion();
        ClockRegion uphillCR = null;
        for (Node uphill : sinkNode.getAllUphillNodes()) {
            ClockRegion ucr = uphill.getTile().getClockRegion();
            if (ucr == null || ucr.equals(cr) || (uphillCR != null && !uphillCR.equals(ucr))) {
                return cr;
            }
            uphillCR = ucr;
        }
        return uphillCR == null ? cr : uphillCR;
    }

    /**
     * Checks if a routethru onto a dedicated node can be used to reach a clock sink from a leaf
     * clock buffer, as Vivado does: e.g. the APB3CLK input of a GTY_QUAD site on xcvc1902 is only
     * reached through the APB3CLK routethru of the neighboring XPIPE_QUAD site.
     * @param design The design.
     * @param head The routethru's start node.
     * @param tail The routethru's end node.
     * @return True if the tail is a dedicated node and the routethru is free.
     */
    private static boolean isRouteThruToDedicatedNodeAvailable(Design design, Node head, Node tail) {
        if (tail.getIntentCode() != IntentCode.NODE_DEDICATED) {
            return false;
        }
        PIP routethru = PIP.getArbitraryPIP(head, tail);
        return routethru != null && RouteThruHelper.isRouteThruPIPAvailable(design, routethru);
    }

    /**
     * Checks if a sink pin of a clock net is driven only by global clock (GCLK)
     * nodes rather than through a leaf clock buffer (LCB). This is the case for the
     * inputs of clock buffers (e.g. a BUFGCE cascaded from another BUFGCE), which
     * must be reached directly from the clock tree (e.g. through a horizontal
     * distribution track of the clock buffer row) instead of from an LCB.
     * @param p The sink pin.
     * @return True if all nodes driving the pin's node are global clock nodes.
     */
    public static boolean isDrivenByGlobalClockNode(SitePinInst p) {
        Node node = p.getConnectedNode();
        if (node == null) {
            return false;
        }
        List<Node> uphill = node.getAllUphillNodes();
        if (uphill.isEmpty()) {
            return false;
        }
        for (Node n : uphill) {
            if (n.getIntentCode() != IntentCode.NODE_GLOBAL_GCLK) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if a sink pin of a clock net is a deskew feedback input (CLKFB1_DESKEW or
     * CLKFB2_DESKEW) of an XPLL. Under digital deskew, the XPLL aligns its output clock by
     * the delay of the clock net to this input, which must therefore be about the insertion
     * delay of the other loads of the clock: as Vivado does, the input is routed as a leaf of
     * the clock tree, from a leaf clock buffer (LCB) of the fabric next to the XPLL through the
     * IRI clock input of an interface tile and the feedback mux of the clock tile, rather than
     * through the shorter path from the clock distribution into that mux.
     * @param p The sink pin.
     * @return True if the pin is the deskew feedback input of an XPLL.
     */
    public static boolean isDeskewFeedbackPin(SitePinInst p) {
        if (p.isOutPin() || p.getSiteTypeEnum() != SiteTypeEnum.XPLL) {
            return false;
        }
        String name = p.getName();
        return name.equals("CLKFB1_DESKEW") || name.equals("CLKFB2_DESKEW");
    }

    /**
     * Intent codes of the nodes from a leaf clock buffer to the feedback mux of an XPLL deskew
     * feedback input (see {@link #isDeskewFeedbackPin(SitePinInst)}).
     */
    private static final Set<IntentCode> DESKEW_FEEDBACK_INTENT_CODES = EnumSet.of(
            IntentCode.NODE_IRI,
            IntentCode.NODE_PINFEED,
            IntentCode.NODE_CLE_CTRL,
            IntentCode.NODE_INTF_CTRL,
            IntentCode.NODE_CLE_CNODE,
            IntentCode.NODE_INTF_CNODE,
            IntentCode.NODE_GLOBAL_LEAF);

    /**
     * Intent codes of the nodes that routes to pins driven by global clock nodes
     * may use (see {@link #isDrivenByGlobalClockNode(SitePinInst)}).
     */
    private static final Set<IntentCode> GLOBAL_CLOCK_SINK_INTENT_CODES = EnumSet.of(
            IntentCode.NODE_GLOBAL_BUFG,
            IntentCode.NODE_GLOBAL_GCLK,
            IntentCode.NODE_GLOBAL_HROUTE,
            IntentCode.NODE_GLOBAL_HROUTE_HSR,
            IntentCode.NODE_GLOBAL_VROUTE,
            IntentCode.NODE_GLOBAL_HDISTR,
            IntentCode.NODE_GLOBAL_HDISTR_HSR,
            IntentCode.NODE_GLOBAL_VDISTR,
            IntentCode.NODE_GLOBAL_VDISTR_LVL1,
            IntentCode.NODE_GLOBAL_VDISTR_LVL2);

    public static void routeNonLCBPins(Net clk, List<SitePinInst> sinks,
            Function<Node, NodeStatus> getNodeStatus) {
        Set<Node> visited = new HashSet<>();
        Queue<NodeWithPrevAndCost> q = new PriorityQueue<>();
        Set<PIP> allPIPs = new HashSet<>(clk.getPIPs());
        nextPin: for (SitePinInst p : sinks) {
            q.clear();
            visited.clear();
            // Clock buffer inputs may only be reached through the dedicated global clock routing
            boolean globalClockOnly = isDrivenByGlobalClockNode(p);
            NodeWithPrev sink = new NodeWithPrev(p.getConnectedNode());
            List<Node> uphill = sink.getAllUphillNodes();
            boolean sinkOneHopLater = false;
            if (uphill.size() == 1) {
                sink = new NodeWithPrev(uphill.get(0));
                sinkOneHopLater = true;
            }
            for (PIP pip : allPIPs) {
                int cost = pip.getTile().getManhattanDistance(sink.getTile());
                q.add(new NodeWithPrevAndCost(pip.getEndNode(), null, cost));
            }
            // Also start from the clock source, in case the net has no PIPs yet
            // (e.g. when it only drives the input of another clock buffer)
            Node srcNode = clk.getSource().getConnectedNode();
            q.add(new NodeWithPrevAndCost(srcNode, null, srcNode.getTile().getManhattanDistance(sink.getTile())));

            while (!q.isEmpty()) {
                NodeWithPrevAndCost curr = q.poll();
                // Only block nodes used by other nets; nodes that are INUSE (already
                // preserved/used by this same clock net) must remain traversable so
                // that sinks projecting onto such a node -- e.g. an off-chip clock
                // output whose dedicated uphill node was preserved by this net -- can
                // still be reached. This mirrors routeLCBsToSinks(), which similarly
                // treats only UNAVAILABLE as blocking.
                if (getNodeStatus.apply(curr) == NodeStatus.UNAVAILABLE) {
                    continue;
                }
                visited.add(curr);
                if (sink.equals(curr)) {
                    if (sinkOneHopLater) {
                        curr = new NodeWithPrevAndCost(p.getConnectedNode(), curr, curr.cost + 1);
                    }
                    List<Node> path = curr.getPrevPath();
                    allPIPs.addAll(RouterHelper.getPIPsFromNodes(path));
                    p.setRouted(true);
                    continue nextPin;
                }

                for (Node downhill : curr.getAllDownhillNodes()) {
                    if (globalClockOnly && !GLOBAL_CLOCK_SINK_INTENT_CODES.contains(downhill.getIntentCode())) {
                        continue;
                    }
                    if (!visited.add(downhill)) {
                        continue;
                    }
                    int cost = downhill.getTile().getManhattanDistance(sink.getTile()) + curr.depth;
                    q.add(new NodeWithPrevAndCost(downhill, curr, cost));
                }
            }

            System.out.println("CRITICAL WARNING: Unroutable pin " + p.getSitePinName() + " on clock net " + clk);
        }
        clk.getPIPs().addAll(allPIPs);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Map<Integer, VersalClockTree>> readVersalVDistrTrees() {
        InputStream is = FileTools.getRapidWrightResourceInputStream(FileTools.VERSAL_VDISTR_TREES_FILE_NAME);
        return (Map<String, Map<Integer, VersalClockTree>>) FileTools.readObjectFromKryoFile(is);
    }

    public static void writeVersalVDistrTreesFile() {
        String fileName = FileTools.getRapidWrightResourceFileName(FileTools.VERSAL_VDISTR_TREES_FILE_NAME);
        if (vdistrTrees == null) {
            throw new RuntimeException("ERROR: Cannot write file '" + fileName + "', source map is null.");
        }
        FileTools.writeObjectToKryoFile(fileName, vdistrTrees);
    }

    public static VersalClockTree getVersalClockTree(Device device, int minY, int maxY) {
        return getVersalClockTree(device, minY, maxY, VTreeType.BALANCED);
    }

    public static VersalClockTree getVersalClockTree(Device device, int minY, int maxY, VTreeType vtreeType) {
        Map<Integer, VersalClockTree> map = getDeviceVDistrTrees(device.getName());
        return map == null ? null : map.get(VersalClockTree.getMinMaxYRangeKey(minY, maxY, vtreeType));
    }

    public static VersalClockTree getVersalClockTree(Net clk, Device device, int minY, int maxY) {
        return getVersalClockTree(device, minY, maxY, getUserClockVTreeType(clk));
    }

    private static Map<Integer, VersalClockTree> getDeviceVDistrTrees(String deviceName) {
        if (vdistrTrees == null) {
            vdistrTrees = readVersalVDistrTrees();
        }
        return vdistrTrees.get(deviceName);
    }

    /**
     * Given a range of occupied clock region Y coordinates, get the preferred clock
     * root Y coordinate.
     * 
     * @param device The current device to target.
     * @param minY   The smallest Y coordinate of the clock region range.
     * @param maxY   The largest Y coordinate of the clock region range.
     * @return The preferred clock region Y coordinate for the given range or null
     *         if none could be found.
     */
    public static Integer getPreferredClockRootYCoord(Device device, int minY, int maxY) {
        VersalClockTree clkTree = getVersalClockTree(device, minY, maxY);
        return clkTree == null ? null : clkTree.getPreferredClockRootYCoord();
    }

    public static Integer getPreferredClockRootYCoord(Device device, int minY, int maxY, VTreeType vtreeType) {
        VersalClockTree clkTree = getVersalClockTree(device, minY, maxY, vtreeType);
        return clkTree == null ? null : clkTree.getPreferredClockRootYCoord();
    }

    public static Integer getPreferredClockRootYCoord(Net clk, Device device, int minY, int maxY) {
        return getPreferredClockRootYCoord(device, minY, maxY, getUserClockVTreeType(clk));
    }

    public static VTreeType getUserClockVTreeType(Net clk) {
        if (clk == null || clk.getLogicalNet() == null) {
            return VTreeType.BALANCED;
        }
        EDIFPropertyValue prop = clk.getLogicalNet().getProperty(USER_CLOCK_VTREE_TYPE);
        return prop == null ? VTreeType.BALANCED : VTreeType.fromVivadoName(prop.getValue());
    }
}
