/*
 *
 * Copyright (c) 2018-2022, Xilinx, Inc.
 * Copyright (c) 2022-2025, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.router;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.Wire;
import com.xilinx.rapidwright.rwroute.GlobalSignalRouting;
import com.xilinx.rapidwright.rwroute.NodeStatus;
import com.xilinx.rapidwright.util.Pair;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Queue;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A collection of utility methods for routing clocks on
 * the UltraScale architecture.
 *
 * Created on: Feb 1, 2018
 */
public class UltraScaleClockRouting {

    public static RouteNode routeBUFGToNearestRoutingTrack(Net clk) {
        return routeBUFGToNearestRoutingTrack(clk, null);
    }

    /**
     * Checks whether the node of a wire is used by another net.
     * @param w The wire.
     * @param getNodeStatus Lambda giving the status of a node, or null if every node is available.
     * @return true, if the wire's node is unavailable.
     */
    private static boolean isUnavailable(Wire w, Function<Node, NodeStatus> getNodeStatus) {
        if (getNodeStatus == null) {
            return false;
        }
        Node node = Node.getNode(w.getTile(), w.getWireIndex());
        return node != null && getNodeStatus.apply(node) == NodeStatus.UNAVAILABLE;
    }

    /**
     * Routes a clock buffer's output to the nearest horizontal routing track.
     * @param clk The clock net, whose source is the buffer output.
     * @param getNodeStatus Lambda giving the status of a node, to avoid nodes used by other nets (e.g. the
     *                      tracks of another clock driven from the same clock buffer muxes), or null.
     * @return The routing track reached, or null.
     */
    public static RouteNode routeBUFGToNearestRoutingTrack(Net clk, Function<Node, NodeStatus> getNodeStatus) {
        Queue<RouteNode> q = new LinkedList<>();
        q.add(new RouteNode(clk.getSource()));
        int watchDog = 300;
        while (!q.isEmpty()) {
            RouteNode curr = q.poll();
            IntentCode c = curr.getIntentCode();
            if (c == IntentCode.NODE_GLOBAL_HROUTE) {
                clk.getPIPs().addAll(curr.getPIPsBackToSource());
                return curr;
            }
            for (Wire w : curr.getWireConnections()) {
                if (isUnavailable(w, getNodeStatus)) continue;
                q.add(new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1));
            }
            if (watchDog-- == 0) break;
        }
        return null;
    }

    /** Maximum number of routing tracks tried by {@link #routeBUFGToVerticalDistributionLines}. */
    private static final int MAX_ROUTING_TRACK_ATTEMPTS = 24;

    /**
     * Routes a clock buffer's output onto a routing track, along it to the centroid clock region, then onto the
     * vertical routing tracks going down into the centroid and up into the clock region above it (each if needed), and
     * from each of these onto a vertical distribution track. Routing tracks keep their index, so the track nearest
     * to the buffer can be blocked further on by another clock: a track is only accepted once all of these have
     * been reached, otherwise its PIPs are removed and the next track is tried.
     * @param clk The clock net, whose source is the buffer output.
     * @param centroid The centroid clock region.
     * @param aboveCentroid The clock region above the centroid, or null if no clock region above the centroid
     *                      is to be reached.
     * @param down True if the centroid and the clock regions below it are to be reached.
     * @param getNodeStatus Lambda giving the status of a node, to avoid nodes used by other nets, or null.
     * @return The vertical distribution tracks reached going down and going up (the former null if down is false,
     * the latter null if aboveCentroid is null), or null if they could not be reached.
     */
    public static Pair<RouteNode, RouteNode> routeBUFGToVerticalDistributionLines(Net clk, ClockRegion centroid,
                                                                                  ClockRegion aboveCentroid,
                                                                                  boolean down,
                                                                                  Function<Node, NodeStatus> getNodeStatus) {
        return routeBUFGToVerticalDistributionLines(clk, centroid, getNodeStatus, (centroidHRouteNode, status) -> {
            RouteNode distLineUp = null;
            if (aboveCentroid != null) {
                RouteNode vrouteUp = routeToCentroid(clk, centroidHRouteNode, aboveCentroid, true, false, status);
                distLineUp = (vrouteUp == null) ? null :
                        transitionCentroidToVerticalDistributionLine(clk, vrouteUp, false, status);
                if (distLineUp == null) {
                    return null;
                }
            }
            RouteNode distLineDown = null;
            if (down) {
                RouteNode vrouteDown = routeToCentroid(clk, centroidHRouteNode, centroid, true, false, status);
                distLineDown = (vrouteDown == null) ? null :
                        transitionCentroidToVerticalDistributionLine(clk, vrouteDown, true, status);
                if (distLineDown == null) {
                    return null;
                }
            }
            return new Pair<>(distLineDown, distLineUp);
        }, (downUp, status) -> true);
    }

    /**
     * Same as {@link #routeBUFGToVerticalDistributionLines(Net, ClockRegion, ClockRegion, boolean, Function)},
     * except that the vertical distribution tracks are reached from the routing track in the centroid clock region
     * by the given function, and that a track is only accepted once the given function also succeeded in routing
     * on from the vertical distribution tracks reached (e.g. to the horizontal distribution tracks of the clock
     * regions to reach, which also keep the track's index).
     * @param toVerticalDistribution Routes from the routing track reached in the centroid clock region onto the
     *                               vertical distribution tracks, with the given node status lambda, adding the
     *                               PIPs to the clock net; returns the tracks reached (going down, going up), or
     *                               null if it could not, to try the next track.
     * @param distribute Routes on from the vertical distribution tracks reached (going down, going up), with the
     *                   given node status lambda (which also excludes the tracks already given up), adding the
     *                   PIPs to the clock net; returns false if it could not, to try the next track.
     */
    private static Pair<RouteNode, RouteNode> routeBUFGToVerticalDistributionLines(Net clk, ClockRegion centroid,
            Function<Node, NodeStatus> getNodeStatus,
            BiFunction<RouteNode, Function<Node, NodeStatus>, Pair<RouteNode, RouteNode>> toVerticalDistribution,
            BiPredicate<Pair<RouteNode, RouteNode>, Function<Node, NodeStatus>> distribute) {
        List<PIP> pipsBefore = new ArrayList<>(clk.getPIPs());
        Set<Node> blockedTracks = new HashSet<>();
        Function<Node, NodeStatus> status = (n) -> blockedTracks.contains(n) ? NodeStatus.UNAVAILABLE :
                (getNodeStatus == null ? NodeStatus.AVAILABLE : getNodeStatus.apply(n));
        for (int attempt = 0; attempt < MAX_ROUTING_TRACK_ATTEMPTS; attempt++) {
            RouteNode clkRoutingLine = routeBUFGToNearestRoutingTrack(clk, status);
            if (clkRoutingLine == null) {
                break;
            }
            Node track = Node.getNode(clkRoutingLine.getTile(), clkRoutingLine.getWire());
            RouteNode centroidHRouteNode = routeToCentroid(clk, clkRoutingLine, centroid, true, true, status);
            if (centroidHRouteNode != null) {
                Pair<RouteNode, RouteNode> downUp = toVerticalDistribution.apply(centroidHRouteNode, status);
                if (downUp != null && distribute.test(downUp, status)) {
                    return downUp;
                }
            }
            clk.setPIPs(new ArrayList<>(pipsBefore));
            if (track == null) {
                break;
            }
            blockedTracks.add(track);
        }
        return null;
    }

    /**
     * Routes a clock buffer's output through a clock root in the given clock region and the horizontal distribution
     * tracks of the given clock regions to the given leaf clock buffers (LCBs). At the clock root, the routing
     * track turns onto the vertical distribution track going up from the root's clock region, which drives the
     * clock regions of the root's row as well as those above (as Vivado does), and only if there are clock regions
     * below the root's row, onto the vertical distribution track going down to them. A routing track is only
     * accepted once all of these have been reached (the distribution tracks keep the track's index, so they can be
     * used by another clock in some of the clock regions), otherwise its PIPs are removed and the next track is
     * tried.
     * @param clk The clock net, whose source is the buffer output.
     * @param root The clock region of the clock root.
     * @param upClockRegions The clock regions to reach in the root's row and above it.
     * @param downClockRegions The clock regions to reach below the root's row.
     * @param lcbTargets The LCBs to reach, in these clock regions.
     * @param getNodeStatus Lambda giving the status of a node, to avoid nodes used by other nets, or null.
     * @return true, if the LCBs were reached, false otherwise (no PIPs added).
     */
    public static boolean routeBUFGToLCBs(Net clk, ClockRegion root, Collection<ClockRegion> upClockRegions,
                                          Collection<ClockRegion> downClockRegions, Set<RouteNode> lcbTargets,
                                          Function<Node, NodeStatus> getNodeStatus) {
        boolean routeUp = !upClockRegions.isEmpty();
        boolean routeDown = !downClockRegions.isEmpty();
        Pair<RouteNode, RouteNode> downUp = routeBUFGToVerticalDistributionLines(clk, root, getNodeStatus,
                (centroidHRouteNode, status) -> {
                    // Both distribution tracks are reached from the vertical routing track into the root's clock
                    // region: going up from the root's row, or going down from the row below it. A distribution
                    // track going down from the root's row would not reach the root's row, nor would one going up
                    // from the row above it: the row of the root is driven from the track going up
                    RouteNode vroute = routeToCentroid(clk, centroidHRouteNode, root, true, false, status);
                    if (vroute == null) {
                        return null;
                    }
                    RouteNode distLineUp = null;
                    if (routeUp) {
                        distLineUp = transitionCentroidToVerticalDistributionLine(clk, vroute, false, status);
                        if (distLineUp == null) {
                            return null;
                        }
                    }
                    RouteNode distLineDown = null;
                    if (routeDown) {
                        distLineDown = transitionCentroidToVerticalDistributionLine(clk, vroute, true, status);
                        if (distLineDown == null) {
                            return null;
                        }
                    }
                    return new Pair<>(distLineDown, distLineUp);
                }, (distLinesDownUp, status) -> {
                    List<RouteNode> distLines = new ArrayList<>();
                    if (routeUp) {
                        List<RouteNode> upLines = routeVerticalDistributionToHorizontalDistributionLines(clk,
                                distLinesDownUp.getSecond(), upClockRegions, status);
                        if (upLines == null) {
                            return false;
                        }
                        distLines.addAll(upLines);
                    }
                    if (routeDown) {
                        List<RouteNode> downLines = routeVerticalDistributionToHorizontalDistributionLines(clk,
                                distLinesDownUp.getFirst(), downClockRegions, status);
                        if (downLines == null) {
                            return false;
                        }
                        distLines.addAll(downLines);
                    }
                    return routeToLCBs(clk, getStartingPoints(distLines), lcbTargets, status, false);
                });
        return downUp != null;
    }
    /**
     * Routes a clock from a routing track to a transition point called the centroid
     * where the clock fans out and transitions from clock routing tracks to clock distribution
     * tracks
     * @param clk The current clock net to contribute routing
     * @param clkRoutingLine The intermediate start point of the clock route
     * @param centroid ClockRegion/FSR considered to be the centroid target
     */
    public static RouteNode routeToCentroid(Net clk, RouteNode clkRoutingLine, ClockRegion centroid) {
        return routeToCentroid(clk, clkRoutingLine, centroid, false, false);
    }
    /**
     * Routes a clock from a routing track to a transition point where the clock.
     * fans out and transitions from clock routing tracks to clock distribution.
     * @param clk The current clock net to contribute routing.
     * @param startingRouteNode The intermediate start point of the clock route.
     * @param clockRegion The center clock region or the clock region that is one row above or below the center.
     * @param adjusted A flag to guard the default functionality when routing to centroid clock region.
     * @param findCentroidHroute The flag to indicate the returned RouteNode should be HROUTE in the center or VROUTE going up or down.
     */
    public static RouteNode routeToCentroid(Net clk, RouteNode startingRouteNode, ClockRegion clockRegion, boolean adjusted, boolean findCentroidHroute) {
        return routeToCentroid(clk, startingRouteNode, clockRegion, adjusted, findCentroidHroute, null);
    }

    /**
     * Routes a clock from a routing track to a transition point where the clock.
     * fans out and transitions from clock routing tracks to clock distribution.
     * @param clk The current clock net to contribute routing.
     * @param startingRouteNode The intermediate start point of the clock route.
     * @param clockRegion The center clock region or the clock region that is one row above or below the center.
     * @param adjusted A flag to guard the default functionality when routing to centroid clock region.
     * @param findCentroidHroute The flag to indicate the returned RouteNode should be HROUTE in the center or VROUTE going up or down.
     * @param getNodeStatus Lambda giving the status of a node, to avoid nodes used by other nets, or null.
     */
    public static RouteNode routeToCentroid(Net clk, RouteNode startingRouteNode, ClockRegion clockRegion, boolean adjusted,
                                            boolean findCentroidHroute, Function<Node, NodeStatus> getNodeStatus) {
        Queue<RouteNode> q = RouteNode.createPriorityQueue();
        HashSet<RouteNode> visited = new HashSet<>();
        startingRouteNode.setParent(null);
        q.add(startingRouteNode);
        Tile approxTarget = clockRegion.getApproximateCenter();
        int watchDog = 10000;

        RouteNode centroidHRouteNode;

        while (!q.isEmpty()) {
            RouteNode curr = q.poll();
            visited.add(curr);

            for (Wire w : curr.getWireConnections()) {
                RouteNode parent = curr.getParent();
                if (parent != null) {
                    if (parent.getIntentCode() == IntentCode.NODE_GLOBAL_VROUTE &&
                            w.getIntentCode() == IntentCode.NODE_GLOBAL_HROUTE) {
                        // Disallow ability to go from VROUTE back to HROUTE
                        continue;
                    }
                    if (w.getIntentCode()     == IntentCode.NODE_GLOBAL_VDISTR &&
                       curr.getIntentCode()   == IntentCode.NODE_GLOBAL_VROUTE &&
                       parent.getIntentCode() == IntentCode.NODE_GLOBAL_VROUTE &&
                       clockRegion.equals(w.getTile().getClockRegion()) &&
                       clockRegion.equals(curr.getTile().getClockRegion()) &&
                       clockRegion.equals(parent.getTile().getClockRegion()) &&
                       parent.getWireName().contains("BOT") &&
                       // Do not stop at a distribution track used by another net
                       !isUnavailable(w, getNodeStatus)) {
                        if (adjusted) {
                            if (findCentroidHroute) {
                                centroidHRouteNode = curr.getParent();
                                while (centroidHRouteNode.getIntentCode() != IntentCode.NODE_GLOBAL_HROUTE) {
                                    centroidHRouteNode = centroidHRouteNode.getParent();
                                }
                                clk.getPIPs().addAll(centroidHRouteNode.getPIPsBackToSource());
                                return centroidHRouteNode;
                            }
                            // assign PIPs based on which RouteNode returned, instead of curr
                            clk.getPIPs().addAll(parent.getPIPsBackToSource());
                            return parent;
                        } else {
                            clk.getPIPs().addAll(curr.getPIPsBackToSource());
                            return curr;
                        }
                    }
                }

                // Only using routing lines to get to centroid
                if (!w.getIntentCode().isUltraScaleClockRouting()) continue;
                if (isUnavailable(w, getNodeStatus)) continue;
                if (adjusted && !findCentroidHroute && w.getIntentCode() == IntentCode.NODE_GLOBAL_HROUTE) {
                    continue;
                }
                RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                if (visited.contains(rn)) continue;
                rn.setCost(rn.getTile().getManhattanDistance(approxTarget));
                q.add(rn);
            }
            if (watchDog-- == 0) {
                throw new RuntimeException("ERROR: Could not route from " + startingRouteNode + " to clock region " + clockRegion);
            }
        }
        return null;
    }

    /**
     * Routes a clock from a routing track to a given transition point called the centroid
     * @param clk The clock net to be routed
     * @param startingRouteNode The starting routing track
     * @param centroid The given centroid node
     * @return The centroid as a route node, whose parents lead back to the starting node, or null if it cannot be
     * reached.
     */
    public static RouteNode routeToCentroidNode(Net clk, RouteNode startingRouteNode, Node centroid) {
        Queue<RouteNode> q = RouteNode.createPriorityQueue();
        HashSet<RouteNode> visited = new HashSet<>();

        startingRouteNode.setParent(null);
        q.add(startingRouteNode);
        Tile tileTarget = centroid.getTile();

        int watchDog = 10000;
        while (!q.isEmpty()) {
            RouteNode curr = q.poll();
            visited.add(curr);

            for (Wire w : curr.getWireConnections()) {
                // Only using clk routing network to reach centroid
                if (!w.getIntentCode().isUltraScaleClocking()) continue;

                if (w.getWireName().equals(centroid.getWireName())
                        && w.getTile().equals(centroid.getTile())) {
                    // curr is not the target, build the target
                    RouteNode routeNodeTarget = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                    clk.getPIPs().addAll(routeNodeTarget.getPIPsBackToSource());
                    return routeNodeTarget;
                }

                RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                if (visited.contains(rn)) continue;
                // using column & row based distance is more accurate than tile x/y coordinate based distance
                int md = Math.abs(rn.getTile().getColumn() - tileTarget.getColumn()) + Math.abs(rn.getTile().getRow() - tileTarget.getRow());
                rn.setCost(md);
                q.add(rn);
            }
            if (watchDog-- == 0) {
                throw new RuntimeException("ERROR: Could not route from " + startingRouteNode + "\n       to the given centroid: " + centroid
                                            + ".\n       Please check if BUFGCE is correctly placed in line with the reference.");
            }
        }
        return null;
    }

    /**
     * Routes the centroid route track to a vertical distribution track to realize
     * the centroid and root of the clock.
     * @param clk Clock net to route
     * @param centroidRouteLine The current routing track found in the centroid
     * @return The vertical distribution track for the centroid clock region
     */
    public static RouteNode transitionCentroidToDistributionLine(Net clk, RouteNode centroidRouteLine) {
        centroidRouteLine.setParent(null);
        if (centroidRouteLine.getIntentCode() == IntentCode.NODE_GLOBAL_VDISTR) {
            return centroidRouteLine;
        }
        ClockRegion currCR = centroidRouteLine.getTile().getClockRegion();
        return transitionCentroidToDistributionLine(clk, centroidRouteLine, currCR);
    }

    public static RouteNode transitionCentroidToVerticalDistributionLine(Net clk, RouteNode centroidRouteLine, boolean down) {
        return transitionCentroidToVerticalDistributionLine(clk, centroidRouteLine, down, null);
    }

    public static RouteNode transitionCentroidToVerticalDistributionLine(Net clk, RouteNode centroidRouteLine, boolean down,
                                                                         Function<Node, NodeStatus> getNodeStatus) {
        centroidRouteLine.setParent(null);
        if (centroidRouteLine.getIntentCode() == IntentCode.NODE_GLOBAL_VDISTR) {
            return centroidRouteLine;
        }

        ClockRegion currCR = centroidRouteLine.getTile().getClockRegion();
        if (down && currCR.getRow() > 0) {
            currCR = currCR.getNeighborClockRegion(-1, 0);
        }
        return transitionCentroidToDistributionLine(clk, centroidRouteLine, currCR, getNodeStatus);
    }

    public static RouteNode transitionCentroidToDistributionLine(Net clk, RouteNode centroidRouteLine, ClockRegion cr) {
        return transitionCentroidToDistributionLine(clk, centroidRouteLine, cr, null);
    }

    public static RouteNode transitionCentroidToDistributionLine(Net clk, RouteNode centroidRouteLine, ClockRegion cr,
                                                                 Function<Node, NodeStatus> getNodeStatus) {
        Queue<RouteNode> q = new LinkedList<>();
        q.add(centroidRouteLine);
        int watchDog = 1000;
        while (!q.isEmpty()) {
            RouteNode curr = q.poll();
            IntentCode c = curr.getIntentCode();
            if (curr.getTile().getClockRegion().equals(cr) && c == IntentCode.NODE_GLOBAL_VDISTR) {
                clk.getPIPs().addAll(curr.getPIPsBackToSource());
                return curr;
            }
            for (Wire w : curr.getWireConnections()) {
                // Stay in this clock region to transition from
                if (!cr.equals(w.getTile().getClockRegion())) continue;
                if (!w.getIntentCode().isUltraScaleClocking()) continue;
                if (isUnavailable(w, getNodeStatus)) continue;
                q.add(new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1));
            }
            if (watchDog-- == 0) break;
        }
        return null;
    }

    /**
     * Routes the vertical distribution path and generates a map between each target clock region and the vertical distribution line to
     * start from.
     * @param clk The clock net.
     * @param centroidDistNode Starting point vertical distribution line
     * @param clockRegions The target clock regions.
     * @return A map of target clock regions and their respective vertical distribution lines
     */
    public static Map<ClockRegion, RouteNode> routeCentroidToVerticalDistributionLines(Net clk,
                                                                                       RouteNode centroidDistNode,
                                                                                       Collection<ClockRegion> clockRegions,
                                                                                       Function<Node, NodeStatus> getNodeStatus) {
        return routeCentroidToVerticalDistributionLines(clk, centroidDistNode, clockRegions, getNodeStatus, true);
    }

    private static Map<ClockRegion, RouteNode> routeCentroidToVerticalDistributionLines(Net clk,
                                                                                        RouteNode centroidDistNode,
                                                                                        Collection<ClockRegion> clockRegions,
                                                                                        Function<Node, NodeStatus> getNodeStatus,
                                                                                        boolean throwIfUnroutable) {
        Map<ClockRegion, RouteNode> crToVdist = new HashMap<>();
        centroidDistNode.setParent(null);
        Queue<RouteNode> q = RouteNode.createPriorityQueue();
        HashSet<RouteNode> visited = new HashSet<>();
        Set<PIP> allPIPs = new HashSet<>();
        Set<RouteNode> startingPoints = new HashSet<>();
        startingPoints.add(centroidDistNode);
        assert(centroidDistNode.getParent() == null);
        // The clock regions of a row share its horizontal distribution (driven through the row
        // buffers of the vertical distribution column): feed them all from the same vertical
        // distribution node, as a second one (e.g. the segment that an earlier route continues
        // down or up through) would drive the same row buffer from another input
        Map<Integer, RouteNode> rowToVdist = new HashMap<>();
        nextClockRegion: for (ClockRegion cr : clockRegions) {
            RouteNode rowVdist = rowToVdist.get(cr.getRow());
            if (rowVdist != null) {
                crToVdist.put(cr, rowVdist);
                continue;
            }
            q.clear();
            visited.clear();
            q.addAll(startingPoints);
            Tile crTarget = cr.getApproximateCenter();
            while (!q.isEmpty()) {
                RouteNode curr = q.poll();
                visited.add(curr);
                IntentCode c = curr.getIntentCode();
                ClockRegion currCR = curr.getTile().getClockRegion();
                if (currCR != null && cr.getRow() == currCR.getRow() && c == IntentCode.NODE_GLOBAL_VDISTR) {
                    // Only consider base wires
                    Node currNode = Node.getNode(curr);
                    if (getNodeStatus.apply(currNode) == NodeStatus.INUSE) {
                        startingPoints.add(curr);
                    } else {
                        List<PIP> pips = curr.getPIPsBackToSource();
                        allPIPs.addAll(pips);
                        for (PIP p : pips) {
                            startingPoints.add(p.getStartRouteNode());
                            startingPoints.add(p.getEndRouteNode());
                        }
                    }
                    RouteNode currBase = new RouteNode(currNode);
                    currBase.setParent(null);
                    crToVdist.put(cr, currBase);
                    rowToVdist.put(cr.getRow(), currBase);
                    continue nextClockRegion;
                }
                for (Wire w : curr.getWireConnections()) {
                    if (w.getIntentCode() != IntentCode.NODE_GLOBAL_VDISTR) continue;
                    if (isUnavailable(w, getNodeStatus)) continue;
                    RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                    if (visited.contains(rn)) continue;
                    rn.setCost(w.getTile().getManhattanDistance(crTarget));
                    q.add(rn);
                }
            }
            if (!throwIfUnroutable) {
                return null;
            }
            throw new RuntimeException("ERROR: Couldn't route to distribution line in clock region " + cr);
        }
        clk.getPIPs().addAll(allPIPs);
        centroidDistNode.setParent(null);
        return crToVdist;
    }

    /**
     * Routes from a vertical distribution centroid to destination horizontal distribution lines
     * in the clock regions provided.
     * @param clk The current clock net
     * @param crMap A map that provides a RouteNode reference for each ClockRegion
     * @return The List of nodes from the centroid to the horizontal distribution line.
     */
    public static List<RouteNode> routeVerticalToHorizontalDistributionLines(Net clk,
                                                                             Map<ClockRegion,RouteNode> crMap,
                                                                             Function<Node, NodeStatus> getNodeStatus) {
        return routeVerticalToHorizontalDistributionLines(clk, crMap, getNodeStatus, true);
    }

    private static List<RouteNode> routeVerticalToHorizontalDistributionLines(Net clk,
                                                                              Map<ClockRegion,RouteNode> crMap,
                                                                              Function<Node, NodeStatus> getNodeStatus,
                                                                              boolean throwIfUnroutable) {
        List<RouteNode> distLines = new ArrayList<>();
        Queue<RouteNode> q = new LinkedList<>();
        Set<PIP> allPIPs = new HashSet<>();
        // Nodes already driven by this clock, so that a path joining the existing routing does not
        // drive a node a second time
        Set<Node> driven = new HashSet<>();
        for (PIP pip : clk.getPIPs()) {
            driven.add(pip.isReversed() ? pip.getStartNode() : pip.getEndNode());
        }
        // Wires already queued for the current clock region: clock distribution wires are linked both ways, so
        // without this an unreachable target would be searched for indefinitely
        Set<RouteNode> visited = new HashSet<>();
        nextClockRegion: for (Entry<ClockRegion,RouteNode> e : crMap.entrySet()) {
            q.clear();
            visited.clear();
            RouteNode vertDistLine = e.getValue();
            assert(vertDistLine.getParent() == null);
            q.add(vertDistLine);
            visited.add(vertDistLine);
            ClockRegion targetCR = e.getKey();
            while (!q.isEmpty()) {
                RouteNode curr = q.poll();
                IntentCode c = curr.getIntentCode();
                if (targetCR.equals(curr.getTile().getClockRegion()) && c == IntentCode.NODE_GLOBAL_HDISTR) {
                    List<PIP> pips = curr.getPIPsBackToSource();
                    for (PIP pip : pips) {
                        if (!driven.add(pip.isReversed() ? pip.getStartNode() : pip.getEndNode())) {
                            // Reached the routing of an earlier clock region: branch off it
                            break;
                        }
                        allPIPs.add(pip);
                        NodeStatus status = getNodeStatus.apply(pip.getStartNode());
                        if (status == NodeStatus.INUSE) {
                            break;
                        }
                        assert(status == NodeStatus.AVAILABLE);
                    }
                    curr.setParent(null);
                    distLines.add(curr);
                    continue nextClockRegion;
                }
                for (Wire w : curr.getWireConnections()) {
                    if (!w.getIntentCode().isUltraScaleClocking()) continue;
                    if (isUnavailable(w, getNodeStatus)) continue;
                    RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                    if (!visited.add(rn)) continue;
                    q.add(rn);
                }
            }
            if (!throwIfUnroutable) {
                return null;
            }
            throw new RuntimeException("ERROR: Couldn't route to distribution line in clock region " + targetCR);
        }
        clk.getPIPs().addAll(allPIPs);
        return distLines;
    }

    /**
     * Routes from distribution lines to the leaf clock buffers (LCBs)
     * @param clk The current clock net
     * @param lcbTargets The target LCB nodes to route the clock
     */
    public static void routeDistributionToLCBs(Net clk, List<RouteNode> distLines, Set<RouteNode> lcbTargets) {
        Map<ClockRegion, Set<RouteNode>> startingPoints = getStartingPoints(distLines);
        routeToLCBs(clk, startingPoints, lcbTargets);
    }

    public static Map<ClockRegion, Set<RouteNode>> getStartingPoints(List<RouteNode> distLines) {
        Map<ClockRegion, Set<RouteNode>> startingPoints = new HashMap<>();
        for (RouteNode rn : distLines) {
            ClockRegion cr = rn.getTile().getClockRegion();
            startingPoints.computeIfAbsent(cr, k -> new HashSet<>())
                    .add(rn);
        }
        return startingPoints;
    }

    public static void routeToLCBs(Net clk, Map<ClockRegion, Set<RouteNode>> startingPoints, Set<RouteNode> lcbTargets) {
        routeToLCBs(clk, startingPoints, lcbTargets, null, true);
    }

    private static boolean routeToLCBs(Net clk, Map<ClockRegion, Set<RouteNode>> startingPoints, Set<RouteNode> lcbTargets,
                                       Function<Node, NodeStatus> getNodeStatus, boolean throwIfUnroutable) {
        Queue<RouteNode> q = RouteNode.createPriorityQueue();
        Set<PIP> allPIPs = new HashSet<>();
        HashSet<RouteNode> visited = new HashSet<>();

        nextLCB: for (RouteNode lcb : lcbTargets) {
            q.clear();
            visited.clear();
            ClockRegion currCR = lcb.getTile().getClockRegion();
            Set<RouteNode> starts = startingPoints.getOrDefault(currCR, Collections.emptySet());
            for (RouteNode rn : starts) {
                assert(rn.getParent() == null);
            }
            q.addAll(starts);
            while (!q.isEmpty()) {
                RouteNode curr = q.poll();
                visited.add(curr);
                if (lcb.equals(curr)) {
                    List<PIP> pips = curr.getPIPsBackToSource();
                    allPIPs.addAll(pips);

                    Set<RouteNode> s = startingPoints.get(currCR);
                    for (PIP p : pips) {
                        s.add(new RouteNode(p.getTile(),p.getStartWireIndex()));
                        s.add(new RouteNode(p.getTile(),p.getEndWireIndex()));
                    }
                    continue nextLCB;
                }
                for (Wire w : curr.getWireConnections()) {
                    // Stay in this clock region
                    if (!currCR.equals(w.getTile().getClockRegion())) continue;
                    if (!w.getIntentCode().isUltraScaleClocking()) {
                        // Final node will not be clocking intent code
                        SitePin p = w.getSitePin();
                        if (p == null) continue;
                        if (p.getSite().getSiteTypeEnum() != SiteTypeEnum.BUFCE_LEAF) continue;
                    }
                    if (isUnavailable(w, getNodeStatus)) continue;
                    RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1);
                    if (visited.contains(rn)) continue;
                    if (rn.getWireName().endsWith("_CLK_CASC_OUT")) continue;
                    rn.setCost(rn.getManhattanDistance(lcb));
                    q.add(rn);
                }
            }
            if (!throwIfUnroutable) {
                return false;
            }
            throw new RuntimeException("ERROR: Couldn't route to leaf clock buffer " + lcb);
        }
        clk.getPIPs().addAll(allPIPs);
        return true;
    }

    /**
     * @param clk
     * @param lcbMappings
     * @param getNodeStatus Lambda for indicating the status of a Node: available, in-use (preserved
     *                      for same net as we're routing), or unavailable (preserved for other net).
     */
    public static void routeLCBsToSinks(Net clk, Map<RouteNode, List<SitePinInst>> lcbMappings,
                                        Function<Node, NodeStatus> getNodeStatus) {
        Design design = clk.getDesign();
        Set<Wire> used = new HashSet<>();
        Set<Wire> visited = new HashSet<>();
        Queue<RouteNode> q = new LinkedList<>();

        Predicate<Node> isNodeUnavailable = (node) -> getNodeStatus.apply(node) == NodeStatus.UNAVAILABLE;

        for (Entry<RouteNode,List<SitePinInst>> e : lcbMappings.entrySet()) {
            Set<PIP> currPIPs = new HashSet<>();
            RouteNode lcb = e.getKey();
            assert(lcb.getParent() == null);

            nextPin: for (SitePinInst sink : e.getValue()) {
                RouteNode target = sink.getRouteNode();
                q.clear();
                q.add(lcb);

                while (!q.isEmpty()) {
                    RouteNode curr = q.poll();
                    if (target.equals(curr)) {
                        boolean inuse = false;
                        for (PIP pip : curr.getPIPsBackToSource()) {
                            if (inuse) {
                                assert(getNodeStatus.apply(pip.getStartNode()) == NodeStatus.INUSE);
                                continue;
                            }
                            currPIPs.add(pip);
                            NodeStatus status = getNodeStatus.apply(pip.getStartNode());
                            if (status == NodeStatus.INUSE) {
                                // break;
                                inuse = true;
                                continue;
                            }
                            assert(status == NodeStatus.AVAILABLE);
                        }
                        sink.setRouted(true);
                        visited.clear();
                        continue nextPin;
                    }
                    for (Wire w : curr.getWireConnections()) {
                        if (!visited.add(w)) continue;
                        if (used.contains(w)) continue;
                        // No route-thrus (e.g. through a LUT), except through an unused site of the tile of the
                        // sink pin: some sink pins are only reached from their INT tile that way (e.g. the
                        // CLB2PHY_FIFO_CLK input of an UltraScale+ BITSLICE_RX_TX, through a site of its
                        // XIPHY_BYTE tile), as Vivado routes them
                        if (w.isRouteThru() && (w.getTile() != target.getTile() ||
                                !RouteThruHelper.isRouteThruPIPAvailable(design, new Wire(curr.getTile(), curr.getWire()), w))) {
                            continue;
                        }
                        if (isNodeUnavailable.test(w.getNode())) continue;
                        q.add(new RouteNode(w.getTile(), w.getWireIndex(), curr, curr.getLevel()+1));
                    }
                }
                throw new RuntimeException("ERROR: Couldn't route LCB " + e.getKey() + " to Pin " + sink);
            }

            List<PIP> clkPIPs = clk.getPIPs();
            for (PIP p : currPIPs) {
                used.add(new Wire(p.getTile(),p.getStartWireIndex()));
                used.add(new Wire(p.getTile(),p.getEndWireIndex()));
                clkPIPs.add(p);
            }
        }
    }

    /**
     * Routes from a GLOBAL_VERTICAL_ROUTE to horizontal distribution lines.
     * @param clk The clock net to be routed.
     * @param vroute The node to start the route.
     * @param clockRegions Target clock regions.
     * @param down To indicate if it is routing to the group of top clock regions.
     * @return A list of RouteNodes indicating the reached horizontal distribution lines.
     */
    public static List<RouteNode> routeToHorizontalDistributionLines(Net clk,
                                                                     RouteNode vroute,
                                                                     Collection<ClockRegion> clockRegions,
                                                                     boolean down,
                                                                     Function<Node, NodeStatus> getNodeStatus) {
        RouteNode centroidDistNode = UltraScaleClockRouting.transitionCentroidToVerticalDistributionLine(clk, vroute, down,
                getNodeStatus);
        if (centroidDistNode == null) return null;

        Map<ClockRegion, RouteNode> vertDistLines = routeCentroidToVerticalDistributionLines(clk, centroidDistNode, clockRegions, getNodeStatus);

        return routeVerticalToHorizontalDistributionLines(clk, vertDistLines, getNodeStatus);
    }

    /**
     * Routes from a vertical distribution track to the horizontal distribution tracks of the given clock regions.
     * @return The horizontal distribution tracks reached, or null if one could not be reached (no PIPs added).
     */
    private static List<RouteNode> routeVerticalDistributionToHorizontalDistributionLines(Net clk, RouteNode vdistr,
            Collection<ClockRegion> clockRegions, Function<Node, NodeStatus> getNodeStatus) {
        List<PIP> pipsBefore = new ArrayList<>(clk.getPIPs());
        Map<ClockRegion, RouteNode> vertDistLines = routeCentroidToVerticalDistributionLines(clk, vdistr, clockRegions,
                getNodeStatus, false);
        List<RouteNode> distLines = (vertDistLines == null) ? null :
                routeVerticalToHorizontalDistributionLines(clk, vertDistLines, getNodeStatus, false);
        if (distLines == null) {
            clk.setPIPs(pipsBefore);
        }
        return distLines;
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
        // Assume all existing site pins are already routed
        Set<SitePinInst> existingPins = new HashSet<>(clkNet.getSinkPins());

        // Find any missing site pins, to be used as target, routable sinks
        DesignTools.createMissingSitePinInsts(design, clkNet);

        List<SitePinInst> createdPins = new ArrayList<>(clkNet.getSinkPins());
        createdPins.removeAll(existingPins);

        if (createdPins.isEmpty())
            return;

        incrementalClockRouter(clkNet, createdPins, getNodeStatus);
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
        // Find all horizontal distribution lines to be used as starting points and create a map
        // lookup by clock region
        Map<ClockRegion,Set<RouteNode>> startingPoints = new HashMap<>();
        Set<Node> vroutesUp = new HashSet<>();
        Set<Node> vroutesDown = new HashSet<>();
        int centroidY = -1;
        for (PIP p : clkNet.getPIPs()) {
            Node startNode = p.getStartNode();
            Node endNode = p.getEndNode();
            for (Node node : new Node[] {startNode, endNode}) {
                if (node == null) continue;
                IntentCode ic = node.getIntentCode();
                if (ic == IntentCode.NODE_GLOBAL_HDISTR) {
                    for (Wire w : node.getAllWiresInNode()) {
                        RouteNode rn = new RouteNode(w.getTile(), w.getWireIndex());
                        ClockRegion cr = w.getTile().getClockRegion();
                        if (cr != null) {
                            assert(rn.getParent() == null);
                            startingPoints.computeIfAbsent(cr, n -> new HashSet<>())
                                    .add(rn);
                        }
                    }
                } else if (node == startNode && endNode.getIntentCode() == IntentCode.NODE_GLOBAL_VDISTR) {
                    if (ic == IntentCode.NODE_GLOBAL_VROUTE || ic == IntentCode.NODE_GLOBAL_HROUTE) {
                        // Centroid lays where {HROUTE, VROUTE} -> VDISTR
                        assert(centroidY == -1);
                        centroidY = p.getTile().getTileYCoordinate();
                    } else {
                        Tile startTile = startNode.getTile();
                        Tile endTile = endNode.getTile();
                        if (endTile == startTile) {
                            for (Wire w : endNode.getAllWiresInNode()) {
                                if (w.getTile() != endTile) {
                                    endTile = w.getTile();
                                    break;
                                }
                            }
                        }

                        int startTileY = startTile.getTileYCoordinate();
                        int endTileY = endTile.getTileYCoordinate();
                        if (endTileY > startTileY) {
                            vroutesUp.add(endNode);
                        } else if (endTileY < startTileY) {
                            vroutesDown.add(endNode);
                        }
                    }
                }
            }
        }
        assert(centroidY != -1);

        Node currNode = null;
        int currDelta = Integer.MAX_VALUE;
        for (Node node : vroutesUp) {
            int delta = node.getTile().getTileYCoordinate() - centroidY;
            assert(delta >= 0);
            if (delta < currDelta) {
                currDelta = delta;
                currNode = node;
            }
        }
        RouteNode vrouteUp = currNode != null ? new RouteNode(currNode.getTile(), currNode.getWireIndex()) : null;

        currNode = null;
        currDelta = Integer.MAX_VALUE;
        for (Node node : vroutesDown) {
            int delta = centroidY - node.getTile().getTileYCoordinate();
            assert(delta >= 0);
            if (delta < currDelta) {
                currDelta = delta;
                currNode = node;
            }
        }
        RouteNode vrouteDown = currNode != null ? new RouteNode(currNode.getTile(), currNode.getWireIndex()) : null;

        // Find the target leaf clock buffers (LCBs), route from horizontal dist lines to those
        Map<RouteNode, List<SitePinInst>> lcbMappings = GlobalSignalRouting.getLCBPinMappings(clkPins, getNodeStatus);

        final int finalCentroidY = centroidY;
        Set<ClockRegion> newUpClockRegions = new HashSet<>();
        Set<ClockRegion> newDownClockRegions = new HashSet<>();
        for (Map.Entry<RouteNode, List<SitePinInst>> e : lcbMappings.entrySet()) {
            RouteNode lcb = e.getKey();
            ClockRegion currCR = lcb.getTile().getClockRegion();
            startingPoints.computeIfAbsent(currCR, n -> {
                if (currCR.getUpperLeft().getTileYCoordinate() > finalCentroidY) {
                    newUpClockRegions.add(currCR);
                } else {
                    newDownClockRegions.add(currCR);
                }
                return new HashSet<>();
            });
        }
        if (!newUpClockRegions.isEmpty()) {
            List<RouteNode> upLines = UltraScaleClockRouting.routeToHorizontalDistributionLines(clkNet,
                    vrouteUp,
                    newUpClockRegions,
                    false,
                    getNodeStatus);
            if (upLines != null) {
                for (RouteNode rnode : upLines) {
                    rnode.setParent(null);
                    startingPoints.get(rnode.getTile().getClockRegion()).add(rnode);
                }
            }
        }
        if (!newDownClockRegions.isEmpty()) {
            List<RouteNode> downLines = UltraScaleClockRouting.routeToHorizontalDistributionLines(clkNet,
                    vrouteDown,
                    newDownClockRegions,
                    true,
                    getNodeStatus);
            if (downLines != null) {
                for (RouteNode rnode : downLines) {
                    rnode.setParent(null);
                    startingPoints.get(rnode.getTile().getClockRegion()).add(rnode);
                }
            }
        }

        UltraScaleClockRouting.routeToLCBs(clkNet, startingPoints, lcbMappings.keySet());

        // Last mile routing from LCBs to SLICEs
        UltraScaleClockRouting.routeLCBsToSinks(clkNet, lcbMappings, getNodeStatus);

        // Remove duplicates
        Set<PIP> uniquePIPs = new HashSet<>(clkNet.getPIPs());
        clkNet.setPIPs(uniquePIPs);
    }
}
