/*
 *
 * Copyright (c) 2021 Ghent University.
 * Copyright (c) 2022-2025, Advanced Micro Devices, Inc.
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetTools;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.router.UltraScaleClockRouting;
import com.xilinx.rapidwright.tests.CodePerfTracker;
import com.xilinx.rapidwright.timing.TimingManager;
import com.xilinx.rapidwright.timing.delayestimator.DelayEstimator;
import com.xilinx.rapidwright.util.Pair;

/**
 * A class extending {@link RWRoute} for partial routing.
 * In partial routing mode, nets that are already fully- or partially- routed
 * will be preserved and only the unrouted connections (as specified by the
 * pinsToRoute parameter in the constructor) are tackled.
 * Enabling soft preserve allows preserved routing that may be the cause of any
 * unroutable connections to be ripped up and re-routed.
 */
public class PartialRouter extends RWRoute {

    protected final boolean softPreserve;

    protected Set<NetWrapper> partiallyPreservedNets;

    protected Map<Net, List<SitePinInst>> netToPins;

    /** Connections whose routing was recovered from their net's existing routing (see setPIPsOfNets()) */
    protected Set<Connection> recoveredConnections;

    protected static class RouteNodeGraphPartial extends RouteNodeGraph {

        public RouteNodeGraphPartial(Design design, RWRouteConfig config) {
            super(design, config);
        }

        @Override
        protected boolean isExcluded(RouteNode parent, Node child) {
            // Routing part of an existing (preserved) route are never excluded
            if (isPartOfExistingRoute(this, parent, child)) {
                return false;
            }
            return super.isExcluded(parent, child);
        }
    }

    protected static class RouteNodeGraphPartialTimingDriven extends RouteNodeGraphTimingDriven {
        public RouteNodeGraphPartialTimingDriven(Design design,
                                                 RWRouteConfig config,
                                                 DelayEstimator delayEstimator) {
            super(design, config, delayEstimator);
        }

        @Override
        protected boolean isExcluded(RouteNode parent, Node child) {
            if (isPartOfExistingRoute(this, parent, child)) {
                return false;
            }
            return super.isExcluded(parent, child);
        }
    }

    public PartialRouter(Design design, RWRouteConfig config, Collection<SitePinInst> pinsToRoute, boolean softPreserve) {
        super(design, config);
        this.softPreserve = softPreserve;
        partiallyPreservedNets = new HashSet<>();
        recoveredConnections = new HashSet<>();
        netToPins = pinsToRoute.stream()
                .filter((spi) -> !spi.isOutPin())
                .collect(Collectors.groupingBy(SitePinInst::getNet));
    }

    public PartialRouter(Design design, RWRouteConfig config, Collection<SitePinInst> pinsToRoute) {
        this(design, config, pinsToRoute, false);
    }

    @Override
    protected void preprocess() {
        // By default, preprocessing is expected to be performed manually and added to pinsToRoute
        // ahead of constructing this PartialRouter class.
        // Preprocessing can be invoked manually with preprocess(Design), as done by
        // routeDesignWithUserDefinedArguments() which needs to infer pinsToRoute.
    }

    /**
     * Gets the nets to time: all nets if the router knobs say so (see
     * {@link com.xilinx.rapidwright.timing.family.RouterKnobs#isTimeAllNetsInPartialRouting()}); else those with pins
     * to route, and those that never leave their site (no sink site pins,
     * e.g. a LUT driving the flop beside it), which are never routed but lie on the timing paths of routed
     * connections (without them, such paths would stop at, or restart from, the intra-site net). Only the latter in
     * the sites of the former's pins are taken: any other is cut off from those paths by nets that are not timed.
     */
    @Override
    protected Collection<Net> getTimingNets() {
        if (routerKnobs.isTimeAllNetsInPartialRouting()) {
            // Time all nets, so that timing paths through preserved and intra-site nets stay whole
            return design.getNets();
        }
        Set<Net> timingNets = new LinkedHashSet<>(netToPins.keySet());
        Set<SiteInst> siteInsts = new LinkedHashSet<>();
        for (Net net : netToPins.keySet()) {
            for (SitePinInst spi : net.getPins()) {
                siteInsts.add(spi.getSiteInst());
            }
        }
        for (SiteInst si : siteInsts) {
            for (Net net : si.getNetToSiteWiresMap().keySet()) {
                if (net.getSinkPins().isEmpty()) {
                    timingNets.add(net);
                }
            }
        }
        return timingNets;
    }

    /**
     * Checks whether this arc is part of an existing route.
     * For Nets containing at least one Connection to be routed, all fully routed
     * Connections and their associated Nodes (if any) are preserved. Any such
     * Nodes can (and are encouraged) to be used as part of routing such incomplete
     * Connections. In these cases, the RouteNode.prev member is used to restrict
     * incoming arcs to just the RouteNode already used by the Net; this method
     * detects this case and allows the preserved state to be masked.
     * @param start Start Node of arc.
     * @param end End Node of arc.
     * @return True if arc is part of an existing route.
     */
    protected static boolean isPartOfExistingRoute(RouteNodeGraph routingGraph, RouteNode start, Node end) {
        // End node can only be part of existing route if it is in the graph already
        RouteNode endRnode = routingGraph.getNode(end);
        if (endRnode == null) {
            return false;
        }

        // Presence of a prev pointer means that:
        //   (a) end node has been visited before
        //   (b) only that arc is allowed to enter this end node
        // Note that this must not depend on whether either node has been visited by the current search: the result
        // decides whether end is one of start's children, which RouteNode.getChildren() computes once and caches for
        // every later search (and may compute outside of any search, e.g. for estimateDelayOfConnections(), when no
        // node has been visited and so every node appears to have been visited by the same, non-existent, search),
        // and whether start can drive end when end is a sink, which RWRoute.isPushableSinkDriver() asks (through
        // RouteNodeGraph.isExcluded(), uncached) during a search, in either mode.
        // A node already visited by the current search is skipped by exploreAndExpand() anyway.
        RouteNode prev = endRnode.getPrev();
        if (prev != null) {
            if (prev == start && routingGraph.isPreserved(end)) {
                // Arc matches start node and end node is preserved
                // This implies that both start and end nodes must be preserved for the same net
                // (which assumedly is the net we're currently routing, and is asserted upstream)
                assert(routingGraph.getPreservedNet(start) == routingGraph.getPreservedNet(end));
                return true;
            }
        }

        // No presence means that it cannot be a preserved node belonging to the current net's routing
        return false;
    }

    @Override
    protected RouteNodeGraph createRouteNodeGraph() {
        if (config.isTimingDriven()) {
            /* An instantiated delay estimator that is used to calculate delay of routing resources */
            DelayEstimator estimator = DelayEstimator.create(design, config.isUseUTurnNodes());
            return new RouteNodeGraphPartialTimingDriven(design, config, estimator);
        } else {
            return new RouteNodeGraphPartial(design, config);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected TimingManager createTimingManager(com.xilinx.rapidwright.timing.ClkRouteTiming clkTiming,
                                                Collection<Net> timingNets) {
        // Unless all nets are timed (see getTimingNets())
        final boolean isPartialRouting = !routerKnobs.isTimeAllNetsInPartialRouting();
        return new TimingManager(design, routerTimer, config, timingNets, isPartialRouting,
                routingGraph.getDelayEstimator());
    }

    @Override
    protected int getNumIndirectConnectionPins() {
        int totalSitePins = 0;
        for (Connection connection : indirectConnections) {
            totalSitePins += (connection.isRouted() && !connection.isCongested()) ? 0 : 1;
        }
        return totalSitePins;
    }

    @Override
    protected int getNumConnectionsCrossingSLRs() {
        int numCrossingSLRs = 0;
        for (Connection c : indirectConnections) {
            numCrossingSLRs += (!c.isCrossSLR() || (c.isRouted() && !c.isCongested())) ? 0 : 1;
        }
        return numCrossingSLRs;
    }

    @Override
    protected void routeGlobalClkNets() {
        Map<Integer, Set<ClockRegion>> usedRoutingTracks = new HashMap<>();
        if (clkNets.isEmpty())
            return;

        for (Net clk : getClkNetsInRoutingOrder()) {
            List<SitePinInst> clkPins = netToPins.get(clk);
            if (clkPins == null || clkPins.isEmpty()) {
                continue;
            }

            if (!clk.hasPIPs()) {
                super.routeGlobalClkNet(clk, usedRoutingTracks);
            } else {
                System.out.println("INFO: Routing " + clkPins.size() + " pins of clock " + clk + " (non timing-driven)");
                Function<Node, NodeStatus> gns = (node) -> getGlobalRoutingNodeStatus(clk, node);
                UltraScaleClockRouting.incrementalClockRouter(clk, clkPins, gns);
                preserveNet(clk, false);
            }
        }
    }

    @Override
    protected Set<Net> ensureSinkRoutability() {
        // With all routingGraph.preserveAsync() calls having completed,
        // now check that no sinks are preserved by another net
        // (e.g. a pin was moved from one net to the other, but
        // its old routing was not ripped up and got preserved)
        // if so, unpreserve that blocking net
        Set<Net> unpreserveNets = new HashSet<>();
        for (Connection connection : indirectConnections) {
            if (connection.hasAltSinks()) {
                // Skip connections that have alternate sinks
                continue;
            }
            Net net = connection.getNet();
            Net preservedNet;
            assert((preservedNet = routingGraph.getPreservedNet(connection.getSourceRnode())) == null || preservedNet == net);

            RouteNode sinkRnode = connection.getSinkRnode();
            assert(sinkRnode.getType().isAnyExclusiveSink());
            preservedNet = routingGraph.getPreservedNet(sinkRnode);
            if (preservedNet != null && preservedNet != net) {
                if (preservedNet.isStaticNet()) {
                    System.err.println("ERROR: Unable to unpreserve " + preservedNet + " to allow " + connection.getSink().getSitePinName() + " to be reached. Expect unrouteable connection.");
                    continue;
                }
                unpreserveNets.add(preservedNet);
            }
        }

        if (!unpreserveNets.isEmpty()) {
            System.out.println("INFO: Unpreserving " + unpreserveNets.size() + " nets to ensure sink routability");
            for (Net net : unpreserveNets) {
                System.out.println("\t" + net);
                assert(!net.isStaticNet());
                NetWrapper netWrapper = unpreserveNet(net);
                for (Connection connection : netWrapper.getConnections()) {
                    List<RouteNode> rnodes = connection.getRnodes();
                    if (rnodes.size() < 3) {
                        continue;
                    }
                    // Look for overused exclusive sinks within
                    // this connection's used nodes (except for the first and last used node,
                    // corresponding to source and sink)
                    for (RouteNode rnode : rnodes.subList(1, rnodes.size() - 1)) {
                        if (!rnode.getType().isAnyExclusiveSink() || !rnode.isOverUsed()) {
                            continue;
                        }

                        // If an overused exclusive sink is found -- it must also be used
                        // by the net to which that sink belongs to, so rip up this connection's
                        // routing
                        ripUp(connection);
                        connection.resetRoute();
                        connection.setRouted(false);
                        break;
                    }
                }
            }
        }
        return unpreserveNets;
    }

    @Override
    protected void addGlobalClkRoutingTargets(Net clk) {
        if (!clk.hasPIPs()) {
            super.addGlobalClkRoutingTargets(clk);
        } else {
            preserveNet(clk, true);
            numPreservedClks++;

            List<SitePinInst> clkPins = netToPins.get(clk);
            if (clkPins != null && !clkPins.isEmpty()) {
                clkNets.add(clk);
                numPreservedRoutableNets++;
            } else {
                numNotNeedingRoutingNets++;
            }
        }
    }

    @Override
    protected void addStaticNetRoutingTargets(Net staticNet) {
        if (staticNet.hasPIPs()) {
            // Preserve only the static net's PIPs and its output pins; its input pins will be
            // preserved by routeStaticNets()
            List<SitePinInst> outputPins = new ArrayList<>();
            for (SitePinInst spi : staticNet.getPins()) {
                if (!spi.isOutPin()) {
                    continue;
                }
                outputPins.add(spi);
            }
            routingGraph.preserveAsync(staticNet, outputPins);
            numPreservedStaticNets++;
        }

        List<SitePinInst> staticPins = netToPins.get(staticNet);
        if (staticPins == null || staticPins.isEmpty()) {
            if (staticNet.hasPIPs()) {
                numPreservedRoutableNets++;
            } else {
                numNotNeedingRoutingNets++;
            }
            return;
        }

        staticNetAndRoutingTargets.put(staticNet, staticPins);
    }

    @Override
    protected void preserveNet(Net net, boolean async) {
        List<SitePinInst> pinsToRoute = null;
        if (!net.isStaticNet()) {
            // For signal nets, only preserve those pins that are not to be routed
            // All sink pins must be preserved for static nets since the static router does not resolve conflicts
            pinsToRoute = netToPins.get(net);
        }
        List<SitePinInst> pinsToPreserve;
        if (pinsToRoute == null) {
            pinsToPreserve = net.getPins();
        } else {
            pinsToPreserve = new ArrayList<>();
            Set<SitePinInst> pinsToRouteSet = new HashSet<>(pinsToRoute);
            for (SitePinInst spi : net.getPins()) {
                if (!pinsToRouteSet.contains(spi)) {
                    pinsToPreserve.add(spi);
                }
            }
        }
        if (async) {
            routingGraph.preserveAsync(net, pinsToPreserve);
        } else {
            routingGraph.preserve(net, pinsToPreserve);
        }
    }

    /**
     * Recovers those arcs of a net's routing that Vivado has fixed in place, ahead of
     * setPrevBetweenProjectedPins(). Does nothing by default, since only PartialDFXRouter makes
     * use of such arcs.
     * @param net The net to examine.
     */
    protected void setPrevOnFixedArcs(Net net) {
    }

    /**
     * Recovers those arcs of a net's routing that lie between the nodes its connections were
     * projected onto. Each subtree of the net's routing is walked from its root; the walk only
     * begins collecting once a source node (that of any connection, or the net's alternate
     * source) is encountered, and an arc is only collected if a sink node (that of any
     * connection, or any of its alternate sinks) lies at or below it. Arcs outside that span --
     * those of the projection tails at either end, and those of any branch reaching no sink --
     * are of no use to the router, since assignNodesToConnections() recovers both tails
     * separately.
     * Each such arc has a RouteNode created for both of its nodes, and the previous pointer of
     * the driven node set to the driver.
     * @param netWrapper The wrapper holding the net's connections.
     */
    private void setPrevBetweenProjectedPins(NetWrapper netWrapper) {
        Net net = netWrapper.getNet();
        // Recover the arcs Vivado has fixed in place first, since the walk below must not
        // overwrite the previous pointers they carry
        setPrevOnFixedArcs(net);
        // The nodes at which the walk becomes active, and those at which it terminates
        Set<Node> sourceNodes = new HashSet<>();
        Set<Node> sinkNodes = new HashSet<>();
        for (Connection connection : netWrapper.getConnections()) {
            if (connection.isDirect()) {
                continue;
            }
            sourceNodes.add(connection.getSourceRnode());
            sinkNodes.add(connection.getSinkRnode());
            sinkNodes.addAll(connection.getAltSinkRnodes());
        }

        SitePinInst altSource = net.getAlternateSource();
        Node altSourceNode = (altSource != null) ? altSource.getConnectedNode() : null;
        for (NetTools.NodeTree root : NetTools.getNodeTrees(net)) {
            if (root.equals(altSourceNode) && !root.fanouts.isEmpty()) {
                // Part of this net is routed from its alternate source, so activate the walk
                // there -- but at the node that source projects onto, not at the pin node itself:
                // the arcs of that projection tail are no part of any connection, and a prev
                // pointer on the projected node would send saveRouting()'s backtracking (which
                // stops only at a null prev, not at the connection's source) past that source.
                if (netWrapper.getOrCreateAlternateSource(routingGraph) != null) {
                    // Must precede the walk of this very subtree, since on architectures where an
                    // output pin projects onto its own node this node is that very root
                    sourceNodes.add(netWrapper.getAltSourceRnode());
                }
            }

            setPrevOnPathsToSinks(root, sourceNodes.contains(root), sourceNodes, sinkNodes);
        }
    }

    /**
     * Recursively sets the previous pointer on every arc of the given subtree that lies on a path
     * down to a sink node, once the walk has been activated by a source node.
     * @param node Root of the subtree to descend.
     * @param active True if a source node has already been reached at or above this node.
     * @param sourceNodes The nodes at which the walk becomes active.
     * @param sinkNodes The nodes at which the walk terminates.
     * @return True if this node is a sink, or if a sink lies below it.
     */
    private boolean setPrevOnPathsToSinks(NetTools.NodeTree node,
                                          boolean active,
                                          Set<Node> sourceNodes,
                                          Set<Node> sinkNodes) {
        // PartialRouter assumes that nets are not multiply driven, so this routing is a forest:
        // every node is reached exactly once and no visited set is necessary
        boolean onPathToSink = sinkNodes.contains(node);
        for (NetTools.NodeTree fanout : node.fanouts) {
            assert(!fanout.multiplyDriven);
            // A source activates the walk on arrival, so that the arcs below it are collected
            boolean fanoutActive = active || sourceNodes.contains(fanout);
            boolean fanoutOnPathToSink = setPrevOnPathsToSinks(fanout, fanoutActive, sourceNodes, sinkNodes);
            onPathToSink |= fanoutOnPathToSink;

            // Note that a sink is not necessarily a leaf -- routing carries on through a
            // NODE_PINBOUNCE sink when the net bounces off that pin to reach another sink below
            // it, and every node on that continuation needs a prev pointer too, or
            // finishRouteConnection() could not recover the branch and the connection would be
            // re-routed into its own preserved sink node
            if (active && fanoutOnPathToSink) {
                RouteNode rstart = routingGraph.getOrCreate(node);
                RouteNode rend = routingGraph.getOrCreate(fanout);
                if (rend.isArcLocked()) {
                    // setPrevOnFixedArcs() got here first, and must agree
                    assert(rend.getPrev() == rstart);
                } else {
                    assert(rend.getPrev() == null);
                    rend.setPrev(rstart);
                }
            }
        }
        return onPathToSink;
    }

    @Override
    protected void addNetConnectionToRoutingTargets(Net net) {
        List<SitePinInst> pinsToRoute = netToPins.get(net);
        if (pinsToRoute != null) {
            assert(!pinsToRoute.isEmpty());

            NetWrapper netWrapper = createNetWrapperAndConnections(net);

            List<SitePinInst> sinkPins = net.getSinkPins();
            boolean partiallyPreserved = (pinsToRoute.size() < sinkPins.size());
            if (partiallyPreserved) {
                partiallyPreservedNets.add(netWrapper);
            }

            if (net.hasPIPs()) {
                // Create all nodes between the projected source and sink nodes of this net's
                // connections and set their previous pointer so that:
                // (a) the routing for each connection can be recovered by
                //      finishRouteConnection()
                // (b) RouteNode.setChildren() will know to only allow this incoming
                //     arc on these nodes
                setPrevBetweenProjectedPins(netWrapper);

                // Use the prev pointers to attempt to recover routing for all indirect connections
                for (Connection connection : netWrapper.getConnections()) {
                    if (connection.isDirect()) {
                        continue;
                    }

                    RouteNode sinkRnode = connection.getSinkRnode();
                    finishRouteConnection(connection, sinkRnode);
                    if (connection.isRouted()) {
                        recoveredConnections.add(connection);
                    }
                }
            }
        }

        if (net.hasPIPs()) {
            preserveNet(net, true);
            numPreservedWire++;
            numPreservedRoutableNets++;
        }
    }

    @Override
    protected boolean saveRouting(Connection connection, RouteNode rnode) {
        if (super.saveRouting(connection, rnode)) {
            return true;
        }

        List<RouteNode> rnodes = connection.getRnodes();
        RouteNode sourceRnode = rnodes.get(rnodes.size() - 1);
        assert(sourceRnode != connection.getSourceRnode()); // Would have returned already
        if (sourceRnode == rnode) {
            // No back-tracking beyond the first node
            assert(rnodes.size() == 1);
            return false;
        }
        assert(rnodes.size() > 1);

        // Check if alternate source exists (without creating one if it doesn't)
        if (connection.getNet().getAlternateSource() != null) {
            Pair<SitePinInst,RouteNode> altSourceAndRnode = connection.getOrCreateAlternateSource(routingGraph);
            assert(altSourceAndRnode != null);
            RouteNode altSourceRnode = altSourceAndRnode.getSecond();
            if (sourceRnode == altSourceRnode) {
                // We backtracked to the alternate source
                SitePinInst altSource = altSourceAndRnode.getFirst();
                connection.setSource(altSource);
                connection.setSourceRnode(altSourceRnode);
                return true;
            }
        }
        return false;
    }

    @Override
    protected void finishRouteConnection(Connection connection, RouteNode rnode) {
        super.finishRouteConnection(connection, rnode);

        if (!connection.isRouted()) {
            connection.resetRoute();
        }
    }

    /**
     * As {@link RWRoute#setPIPsOfNets()}, which sets each net's PIPs from its connections' routing alone, and so drops
     * the existing routing of any connection that was routed before (recovered from its net's routing) but could not
     * be routed again: warns of each such sink.
     */
    @Override
    protected void setPIPsOfNets() {
        super.setPIPsOfNets();

        int lost = 0;
        for (Connection connection : recoveredConnections) {
            if (!connection.isRouted()) {
                System.out.println("WARNING: Sink " + connection.getSink() + " of net " + connection.getNet() +
                        " was routed before but is not now; its existing routing has been removed");
                lost++;
            }
        }
        if (lost > 0) {
            System.out.println("WARNING: " + lost + " sinks that were routed before are not now");
        }
    }

    /**
     * Return preserved nets that are using resources immediately downhill of the source and
     * immediately uphill of the sink of the connection.
     * @param connection The connection in question.
     * @return Collection of nets.
     */
    protected Collection<Net> pickNetsToUnpreserve(Connection connection) {
        Set<Net> unpreserveNets = new HashSet<>();

        RouteNode sourceRnode = connection.getSourceRnode();
        RouteNode sinkRnode = connection.getSinkRnode();

        List<Node> candidateNodes = new ArrayList<>();
        // Consider the cases of [A-H](X|_I) site pins which are accessed through a bounce node,
        // meaning this connection may be unroutable because another net is preserving this node
        candidateNodes.add(sinkRnode);
        // Find those reserved signals that are using uphill nodes of the target pin node
        candidateNodes.addAll(sinkRnode.getAllUphillNodes());
        // Find those preserved nets that are using downhill nodes of the source pin node
        candidateNodes.addAll(sourceRnode.getAllDownhillNodes());

        for(Node node : candidateNodes) {
            Net toRoute = routingGraph.getPreservedNet(node);
            if(toRoute == null) continue;
            if(toRoute.isClockNet() || toRoute.isStaticNet()) continue;
            unpreserveNets.add(toRoute);
        }

        unpreserveNets.removeIf((net) -> {
            NetWrapper netWrapper = nets.get(net);
            if (netWrapper == null)
                return false;
            if (partiallyPreservedNets.contains(netWrapper))
                return false;
            // Net already seen and is fully unpreserved
            return true;
        });

        return unpreserveNets;
    }

    /**
     * Unpreserves nets to release routing resource to resolve congestion that blocks the
     * routablity of a connection.
     * The {@link #pickNetsToUnpreserve} method is called to get which nets are to be
     * unpreserved and its resources released for consideration by others.
     * @param connection The connection in question.
     * @return The number of unrouted nets.
     */
    protected int unpreserveNetsAndReleaseResources(Connection connection) {
        Collection<Net> unpreserveNets = pickNetsToUnpreserve(connection);
        if (unpreserveNets.isEmpty()) {
            return 0;
        }

        System.out.println("INFO: Unpreserving " + unpreserveNets.size() + " nets due to unroutable connection");
        for (Net net : unpreserveNets) {
            System.out.println("\t" + net);
            unpreserveNet(net);
        }

        return unpreserveNets.size();
    }

    protected NetWrapper unpreserveNet(Net net) {
        assert(!net.getName().equals(Net.Z_NET));

        Set<Node> nodes = new HashSet<>();
        NetWrapper netWrapper = nets.get(net);
        if (netWrapper != null) {
            // Net already exists -- any unrouted connection will cause the
            // net to exist, but already routed connections will already have
            // been preserved

            boolean removed = partiallyPreservedNets.remove(netWrapper);
            assert(removed);

            // Collect all nodes used by this net. Note that every one of them was preserved by
            // preserveNet(), including those outside the span covered by
            // setPrevBetweenProjectedPins() -- the projection tails at either end, and any branch
            // continuing beyond a sink -- for which no RouteNode will have been created; all of
            // them must be released here for preserving and unpreserving to stay symmetric
            for (PIP pip : net.getPIPs()) {
                Node start = (pip.isReversed()) ? pip.getEndNode() : pip.getStartNode();
                Node end = (pip.isReversed()) ? pip.getStartNode() : pip.getEndNode();

                if (pip.isPIPFixed()) {
                    // Do not unpreserve locked nodes
                    continue;
                }

                boolean startAdded = nodes.add(start);
                boolean startPreserved = routingGraph.unpreserve(start);
                assert(startAdded == startPreserved);
                if (end == null) {
                    // A PIP with only a start node (see preserveNet())
                    continue;
                }

                boolean endAdded = nodes.add(end);
                boolean endPreserved = routingGraph.unpreserve(end);
                assert(endAdded == endPreserved);

                // Check the prev pointer is consistent with PIP, for those arcs inside the
                // projected source-to-sink span that setPrevBetweenProjectedPins() set one for;
                // no RouteNode exists for the nodes outside it
                RouteNode rend = routingGraph.getNode(end);
                assert(rend == null || rend.getPrev() == routingGraph.getNode(start));
            }
        } else {
            // Net needs to be created
            netWrapper = createNetWrapperAndConnections(net);

            // Collect all nodes used by this net, releasing everything preserveNet() preserved
            for (PIP pip : net.getPIPs()) {
                Node start = (pip.isReversed()) ? pip.getEndNode() : pip.getStartNode();
                Node end = (pip.isReversed()) ? pip.getStartNode() : pip.getEndNode();

                if (pip.isPIPFixed()) {
                    // Do not unpreserve locked nodes
                    assert(end == null || routingGraph.getNode(end) == null);
                    continue;
                }

                boolean startAdded = nodes.add(start);
                boolean startPreserved = routingGraph.unpreserve(start);
                assert(startAdded == startPreserved);
                if (end == null) {
                    // A PIP with only a start node (see preserveNet())
                    continue;
                }

                boolean endAdded = nodes.add(end);
                boolean endPreserved = routingGraph.unpreserve(end);
                assert(endAdded == endPreserved);
            }

            // Only those nodes between the projected source and sink nodes of this net's
            // connections are of use to the router, so create just those and set their previous
            // pointer according to the PIP
            setPrevBetweenProjectedPins(netWrapper);

            // Try and use prev pointers to recover the routing for each indirect connection; direct
            // connections (e.g. those through dedicated resources) are routed by routeDirectConnections()
            for (Connection connection : netWrapper.getConnections()) {
                if (connection.isDirect()) {
                    continue;
                }
                RouteNode sourceRnode = connection.getSourceRnode();
                RouteNode sinkRnode = connection.getSinkRnode();
                assert(sourceRnode.getType() == RouteNodeType.EXCLUSIVE_SOURCE);
                assert(sinkRnode.getType().isAnyExclusiveSink());

                finishRouteConnection(connection, sinkRnode);
            }

            netToPins.put(net, net.getSinkPins());

            // Map this net's new connections to their edges in the timing graph. With the router knobs that time all
            // nets in partial routing (see getTimingNets()), it has the edges of every net; otherwise only those of the
            // nets being routed and intra-site nets, so a net unpreserved here has none, and its connections stay
            // untimed (criticality 0)
            if (timingManager != null) {
                timingManager.setTimingEdgesOfConnections(netWrapper.getConnections());
                for (Connection netnewConnection : netWrapper.getConnections()) {
                    if (netnewConnection.isDirect()) {
                        continue;
                    }
                    timingManager.setRouteDelay(netnewConnection, netnewConnection.getRouteDelay(delayEstimator));
                }
            }
        }

        for (Node node : nodes) {
            // Check already unpreserved above
            assert(!routingGraph.isPreserved(node));

            // Each node should be added as a child to all of its parents
            // that already exist
            for (Node uphill : node.getAllUphillNodes()) {
                RouteNode parent = routingGraph.getNode(uphill);
                if (parent == null)
                    continue;

                // Reset its list of children so that they may be regenerated to include the
                // newly unpreserved node
                parent.resetChildren();
            }
        }

        numPreservedWire--;
        numPreservedRoutableNets--;
        return netWrapper;
    }

    @Override
    protected boolean handleUnroutableConnection(Connection connection) {
        enlargeBoundingBox(connection);
        if (routeIteration == 1 && swapOutputPin(connection)) {
            return true;
        }
        if (softPreserve && (
                // First iteration, without alternate source
                (routeIteration == 1 && connection.getNet().getAlternateSource() == null) ||
                // Second iteration, with alternate source
                (routeIteration == 2 && connection.getNet().getAlternateSource() != null))
        ) {
             int netsUnpreserved = unpreserveNetsAndReleaseResources(connection);
             if (netsUnpreserved > 0) {
                 return true;
             }
        }
        abandonConnectionIfUnroutable(connection);
        return false;
    }

    /**
     * Partially routes all unrouted sinks in a {@link Design} instance; fully-routed sinks will have their routing preserved.
     * @param design The {@link Design} instance to be routed.
     * @param args An array of string arguments, can be null.
     * If null, the design will be routed in the full timing-driven routing mode with default a {@link RWRouteConfig} instance.
     * The "--softPreserve" argument, if present, is consumed here (and not forwarded to {@link RWRouteConfig})
     * to allow routed nets to be unrouted and subsequently rerouted in order to improve routability.
     * For more options of the configuration, please refer to the {@link RWRouteConfig} class.
     * @return Routed design.
     */
    public static Design routeDesignWithUserDefinedArguments(Design design, String[] args) {
        boolean softPreserve = false;
        if (args != null) {
            // Splice out every occurrence, since RWRouteConfig would not recognize this argument.
            // No copying occurs when absent (the common case)
            for (int i = 0; i < args.length; i++) {
                if (!args[i].equals("--softPreserve")) {
                    continue;
                }
                softPreserve = true;
                String[] filtered = new String[args.length - 1];
                System.arraycopy(args, 0, filtered, 0, i);
                System.arraycopy(args, i + 1, filtered, i, filtered.length - i);
                args = filtered;
                i--;
            }
        }
        List<SitePinInst> pinsToRoute = null;

        // Uses the default configuration if basic usage only.
        return routeDesignWithUserDefinedArguments(design, args, pinsToRoute, softPreserve);
    }

    /**
     * Partially routes all given sinks in a {@link Design} instance; fully-routed sinks will have their routing preserved
     * if "softPreserve" is false, otherwise such sinks may be lazily-rerouted when attempting to route other congested sinks.
     * @param design The {@link Design} instance to be routed.
     * @param args An array of string arguments, can be null.
     * If null, the design will be routed in the full timing-driven routing mode with default a {@link RWRouteConfig} instance.
     * For more options of the configuration, please refer to the {@link RWRouteConfig} class.
     * @param pinsToRoute Collection of {@link SitePinInst}-s to be routed. If null, route all unrouted pins in the design.
     * @param softPreserve Allow routed nets to be unrouted and subsequently rerouted in order to improve routability.
     * @return Routed design.
     */
    public static Design routeDesignWithUserDefinedArguments(Design design,
                                                             String[] args,
                                                             Collection<SitePinInst> pinsToRoute,
                                                             boolean softPreserve) {
        // Instantiates a RWRouteConfig Object and parses the arguments.
        // Uses the default configuration if basic usage only.
        RWRouteConfig config = new RWRouteConfig(args);
        if (pinsToRoute == null) {
            preprocess(design);
            pinsToRoute = getUnroutedPins(design);
        }

        return routeDesign(new PartialRouter(design, config, pinsToRoute, softPreserve));
    }

    /**
     * Return all SitePinInst objects belonging to fully unrouted nets (containing no routing PIPs).
     * @param design The {@link Design} instance to be examined.
     * @return A list of unrouted SitePinInst objects.
     */
    public static List<SitePinInst> getUnroutedPins(Design design) {
        List<SitePinInst> pinsToRoute = new ArrayList<>();
        for (Net net : design.getNets()) {
            if (net.getSource() == null && !net.isStaticNet()) {
                // Source-less nets may exist since this is an out-of-context design
                continue;
            }
            for (SitePinInst spi : net.getPins()) {
                if (spi.isRouted() || spi.isOutPin()) {
                    continue;
                }
                pinsToRoute.add(spi);
            }
        }
        return pinsToRoute;
    }

    /**
     * Calls {@link RWRoute#preprocess(Design)} to preprocess the design, and furthermore
     * update the SitePinInst.isRouted() result for all pins in the design.
     * @param design Design to preprocess
     */
    public static void preprocess(Design design) {
        RWRoute.preprocess(design);
        DesignTools.updatePinsIsRouted(design);
    }

    /**
     * Routes a design in the partial non-timing-driven routing mode.
     * @param design The {@link Design} instance to be routed.
     * @param pinsToRoute Collection of {@link SitePinInst}-s to be routed. If null, route all unrouted pins in the design.
     */
    public static Design routeDesignPartialNonTimingDriven(Design design, Collection<SitePinInst> pinsToRoute) {
        boolean softPreserve = false;
        return routeDesignPartialNonTimingDriven(design, pinsToRoute, softPreserve);
    }

    /**
     * Routes a design in the partial non-timing-driven routing mode.
     * @param design The {@link Design} instance to be routed.
     * @param pinsToRoute Collection of {@link SitePinInst}-s to be routed. If null, route all unrouted pins in the design.
     * @param softPreserve Allow routed nets to be unrouted and subsequently rerouted in order to improve routability.
     */
    public static Design routeDesignPartialNonTimingDriven(Design design, Collection<SitePinInst> pinsToRoute, boolean softPreserve) {
        return routeDesignWithUserDefinedArguments(design, new String[] {
                "--fixBoundingBox",
                // use U-turn nodes
                // Pros: maximum routability
                // Con: might result in delay optimism and a slight increase in runtime
                "--useUTurnNodes",
                "--nonTimingDriven",
                "--verbose"},
                pinsToRoute, softPreserve);
    }

    /**
     * Routes a design in the partial timing-driven routing mode.
     * @param design The {@link Design} instance to be routed.
     * @param pinsToRoute Collection of {@link SitePinInst}-s to be routed. If null, route all unrouted pins in the design.
     * @param softPreserve Allow routed nets to be unrouted and subsequently rerouted in order to improve routability.
     */
    public static Design routeDesignPartialTimingDriven(Design design, Collection<SitePinInst> pinsToRoute, boolean softPreserve) {
        return routeDesignWithUserDefinedArguments(design, new String[] {
                "--fixBoundingBox",
                // use U-turn nodes
                // Pros: maximum routability
                // Con: might result in delay optimism and a slight increase in runtime
                "--useUTurnNodes",
                "--verbose"},
                pinsToRoute, softPreserve);
    }

    /**
     * The main interface of {@link PartialRouter} that reads in a {@link Design} checkpoint,
     * and parses the arguments for the {@link RWRouteConfig} object of the router.
     * Specifically, only unrouted sinks will be tackled; all routed sinks will have their routing preserved
     * and not be re-routed.
     * @param args An array of strings that are used to create a {@link RWRouteConfig} object for the router.
     */
    public static void main(String[] args) {
        if (args.length < 2) {
            System.out.println("USAGE: <input.dcp> <output.dcp> [--softPreserve]");
            return;
        }
        // Reads the output directory and set the output design checkpoint file name
        String routedDCPfileName = args[1];

        CodePerfTracker t = new CodePerfTracker("PartialRouter", true);

        // Reads in a design checkpoint and routes it
        String[] rwrouteArgs = Arrays.copyOfRange(args, 2, args.length);
        Design routed = routeDesignWithUserDefinedArguments(Design.readCheckpoint(args[0]), rwrouteArgs);

        // Writes out the routed design checkpoint
        routed.writeCheckpoint(routedDCPfileName,t);
        System.out.println("\nINFO: Wrote routed design\n " + routedDCPfileName + "\n");
    }
}
