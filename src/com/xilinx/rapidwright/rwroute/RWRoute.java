/*
 *
 * Copyright (c) 2021 Ghent University.
 * Copyright (c) 2022-2026, Advanced Micro Devices, Inc.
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
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import com.xilinx.rapidwright.design.Cell;
import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.DesignTools;
import com.xilinx.rapidwright.design.Net;
import com.xilinx.rapidwright.design.NetTools;
import com.xilinx.rapidwright.design.NetType;
import com.xilinx.rapidwright.design.SiteInst;
import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.design.tools.LUTTools;
import com.xilinx.rapidwright.device.BEL;
import com.xilinx.rapidwright.device.ClockRegion;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Part;
import com.xilinx.rapidwright.device.Series;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.interchange.Interchange;
import com.xilinx.rapidwright.router.RouteThruHelper;
import com.xilinx.rapidwright.tests.CodePerfTracker;
import com.xilinx.rapidwright.timing.TimingManager;
import com.xilinx.rapidwright.timing.delayestimator.DelayEstimator;
import com.xilinx.rapidwright.timing.family.RouterKnobs;
import com.xilinx.rapidwright.timing.family.SlrModel;
import com.xilinx.rapidwright.timing.family.TimingFamilies;
import com.xilinx.rapidwright.util.MessageGenerator;
import com.xilinx.rapidwright.util.Pair;
import com.xilinx.rapidwright.util.RuntimeTracker;
import com.xilinx.rapidwright.util.RuntimeTrackerTree;
import com.xilinx.rapidwright.util.Utils;

/**
 * RWRoute class provides the main methods for routing a design.
 * Creating a RWRoute Object needs a {@link Design} Object and a {@link RWRouteConfig} Object.
 */
public class RWRoute {
    /** The design to route */
    protected Design design;
    /** Created NetWrappers */
    protected Map<Net,NetWrapper> nets;
    /** A list of indirect connections that will go through iterative routing */
    protected List<Connection> indirectConnections;
    /** A list of direct connections that are easily routed through dedicated resources */
    private List<Connection> directConnections;
    /** Sorted indirect connections */
    protected List<Connection> sortedIndirectConnections;
    /** A list of global clock nets */
    protected List<Net> clkNets;
    /** Static nets */
    protected Map<Net, List<SitePinInst>> staticNetAndRoutingTargets;
    /** Several integers to indicate the netlist info */
    protected int numPreservedRoutableNets;
    protected int numPreservedClks;
    protected int numPreservedStaticNets;
    protected int numPreservedWire;
    private int numWireNetsToRoute;
    private int numConnectionsToRoute;
    protected int numNotNeedingRoutingNets;
    private int numUnrecognizedNets;

    /** A {@link RWRouteConfig} instance consisting of a list of routing parameters */
    protected RWRouteConfig config;
    /** The present congestion cost factor */
    protected float presentCongestionFactor;
    /** The historical congestion cost factor */
    private float historicalCongestionFactor;
    /** Wirelength-driven weighting factor */
    private float wlWeight;
    /** 1 - wlWeight */
    private float oneMinusWlWeight;
    /** Timing-driven weighting factor */
    private float timingWeight;
    /** 1 - timingWeight */
    private float oneMinusTimingWeight;
    /** Flag for whether LUT pin swaps are to be considered */
    private boolean lutPinSwapping;

    /** Flag for use of Hybrid Updating Strategy (HUS) */
    private boolean hus;
    /** Flag (computed at end of iteration 1) to indicate design is congested enough to consider HUS */
    private boolean husInitialCongested;

    /** The current routing iteration */
    protected int routeIteration;
    /** Timers to store runtime of different phases */
    protected RuntimeTrackerTree routerTimer;
    protected RuntimeTracker rnodesTimer;
    private RuntimeTracker updateTimingTimer;
    private RuntimeTracker updateCongestionCosts;
    /** An instantiation of RouteThruHelper to avoid route-thrus in the routing resource graph */
    protected RouteThruHelper routethruHelper;

    /** A set of indices of overused rondes */
    private Set<RouteNode> overUsedRnodes;
    /** Class encapsulating the routing resource graph */
    protected RouteNodeGraph routingGraph;
    /** The delay estimator of the routing graph; null when not timing driven */
    protected DelayEstimator delayEstimator;
    /**
     * When timing-driven on a device with more than one SLR, the delay in ps that the delay estimate (see
     * addEstimate()) charges for each super long line still to be taken, in place of the delay of the rows that it
     * spans, and that the crossing discount charges for the super long line of a sending chain (see
     * evaluateCostAndPush()): the delay of the cheapest SLR crossing (SlrModel) or, if less, that of the rows; with
     * {@link RWRouteConfig#isSllLookahead()}, always the cheapest SLR crossing's. Either never exceeds the delay of an
     * SLR crossing. NaN otherwise.
     */
    private float sllDelayPs = Float.NaN;
    /** Count of rnodes created in the current routing iteration */
    protected long rnodesCreatedThisIteration;
    /** State necessary to route the included connection */
    private ConnectionState connectionState;

    /** Total wirelength of the routed design, in half INT tiles (see {@link RouteNodeInfo#halfTileWirelength}) */
    private int totalWL;
    /** Total used INT tile nodes */
    private long totalINTNodes;
    /** A map from node types to the node usage of the types */
    private Map<IntentCode, Long> nodeTypeUsage;
    /** A map from node types to the total wirelength of used nodes of the types */
    private Map<IntentCode, Long> nodeTypeLength;
    /** The total number of connections that are routed */
    private final AtomicInteger connectionsRouted;
    /** The total number of connections routed in an iteration */
    private final AtomicInteger connectionsRoutedThisIteration;
    /** Total number of nodes pushed/popped from the queue */
    private final AtomicLong nodesPushed;
    private final AtomicLong nodesPopped;

    /** The settings of timing-driven routing that depend on the timing model of the device's series */
    protected RouterKnobs routerKnobs;
    /** The maximum criticality constraint of connection of this device, see {@link RouterKnobs#getMaxCriticality()} */
    private float maxCriticality;
    /** The present congestion multiplier, see {@link RWRouteConfig#getPresentCongestionMultiplier()} */
    private float presentCongestionMultiplier;
    /**
     * Relative margin by which the partial price of the next child wire in order (see
     * getSdqLookaheadOrderedFloor()) must reach the floor so far for the search for a lower one to stop: that price
     * is not computed with the same arithmetic as the exact one, and so may exceed it by rounding
     */
    private static final float SDQ_LOOKAHEAD_ORDER_MARGIN = 1e-5f;
    /**
     * Ints at the start of an array of {@link #sdqLookaheadOrders}: the number of child wires n; the least half-tile
     * X offset of where they end, and the width of the range of those offsets; the same for their Y offsets (rows)
     */
    private static final int SDQ_LOOKAHEAD_ORDER_HEADER = 5;
    /** Ints per child wire in an array of {@link #sdqLookaheadOrders} */
    private static final int SDQ_LOOKAHEAD_ORDER_FIELDS = 4;
    /** Most child wires of an SDQ node that can be ordered (4 bits each, in an int) in {@link #sdqLookaheadOrders} */
    private static final int SDQ_LOOKAHEAD_ORDER_MAX_CHILDREN = 8;
    /**
     * For SDQ lookahead in non-timing-driven routing (else null; see getSdqLookaheadOrderedFloor()), so that the floor
     * of an SDQ node need not price every child wire: indexed by twice the base wire index of an SDQ node in
     * RouteNodeGraph.sdqLookahead plus its side bit (the low bit of its half-tile X), null if it has more than
     * {@link #SDQ_LOOKAHEAD_ORDER_MAX_CHILDREN} child wires, else an array of:
     * <ul>
     * <li>the header (see {@link #SDQ_LOOKAHEAD_ORDER_HEADER});</li>
     * <li>{@link #SDQ_LOOKAHEAD_ORDER_FIELDS} ints per child wire: the half-tile X and Y offsets of where it ends,
     * from twice the SDQ node's tile X and its tile Y (its side, if inherited, being the SDQ node's); its partial
     * price (its node cost, without the bias cost, and wirelength cost, as float bits) for a connection of
     * criticality 0; and its index in the SDQ node's entry in RouteNodeGraph.sdqLookahead;</li>
     * <li>per sink offset (in half tiles and rows from twice the SDQ node's tile X and its tile Y), row-major, over the
     * range of the offsets of where the child wires end (beyond which their order does not change), the child wires in
     * increasing order of their partial price plus the estimate (ties in listed order), 4 bits each, first in the low
     * bits.</li>
     * </ul>
     */
    private int[][] sdqLookaheadOrders;

    /** The minimum criticality of connections that should be re-routed, updated after each iteration */
    protected float minRerouteCriticality;
    /** The list of critical connections */
    private List<Connection> criticalConnections;
    /** A {@link TimingManager} instance to use that handles timing related tasks */
    protected TimingManager timingManager;
    /** A map from nodes to delay values, used for timing update after fixing routes */
    private Map<Node, Float> nodesDelays;
    /** The maximum delay (latest arrival time) of the last timing update, 0 before the first */
    private float maxDelay;
    /** Stamp of the net being visited by {@link #updateRouteDelaysWithFanout()} */
    private int fanoutStamp;

    /** A map storing routes from CLK_OUT to different INT tiles that connect to sink pins of a global clock net */
    protected Map<String, List<String>> routesToSinkINTTiles;

    public static final EnumSet<Series> SUPPORTED_SERIES = EnumSet.of(
                Series.UltraScale,
                Series.UltraScalePlus,
                Series.Versal);

    /** For connections that require SLR crossing(s), snap back to the previous Laguna column if the (horizontal) detour
     *  is no more than this number of tiles */
    protected int maxDetourToSnapBackToPrevLagunaColumn = 4;

    /**
     * The number of local nodes in the sending chain of a super long line (see getSendingChainCost()): INODE, IMUX,
     * LAG_MUX_ATOM_*_TXOUT on UltraScale/UltraScale+ (after an SDQ node and its intra-tile single); INODE, PINBOUNCE,
     * BNODE in an SLL tile, SLL input on Versal.
     */
    private final int sllSendingChainLocals;
    /**
     * The number of nodes in the receiving chain of a super long line, up to and including its landing node (see
     * getSendingChainCost()): LAG_LAGUNA_SITE_*_RXD*, RXD*, SDQ node on UltraScale/UltraScale+; LAG_OUT*, CLE
     * LAG_*_PIN, [A-H]Q*_PIN, [A-H]Q* on Versal.
     */
    private final int sllReceivingChainNodes;

    public RWRoute(Design design, RWRouteConfig config) {
        this.design = design;
        this.config = config;
        sllReceivingChainNodes = (design.getSeries() == Series.Versal) ? 4 : 3;
        sllSendingChainLocals = (design.getSeries() == Series.Versal) ? 4 : 3;
        connectionsRouted = new AtomicInteger();
        connectionsRoutedThisIteration = new AtomicInteger();
        nodesPushed = new AtomicLong();
        nodesPopped = new AtomicLong();

        if (config.isTimingDriven() && SUPPORTED_SERIES.contains(design.getSeries())
                && !TimingFamilies.isSupported(design.getSeries())) {
            // UltraScale devices, which RWRoute routes but have no timing model (the configuration is changed, so
            // that the subclasses and the routing graph see it)
            System.out.println("WARNING: " + TimingFamilies.getUnsupportedMessage(design.getSeries())
                    + ": routing non-timing-driven.");
            config.setTimingDriven(false);
        }
        if (design.getSeries() == Series.Versal) {
            if (config.isLutRoutethru()) {
                throw new RuntimeException("ERROR: '--lutRoutethru' not yet supported on Versal.");
            }
            if (config.isLutPinSwapping() &&
                    Boolean.getBoolean("rapidwright.rwroute.lutPinSwapping.deferIntraSiteRoutingUpdates")) {
                // assignNodesToConnections() would need to unproject a swapped sink's INT IMUX node to its site pin
                throw new UnsupportedOperationException("ERROR: " +
                        "'rapidwright.rwroute.lutPinSwapping.deferIntraSiteRoutingUpdates' not yet supported on Versal.");
            }
        }
    }

    protected static String getUnsupportedSeriesMessage(Part part) {
        return "ERROR: RWRoute does not support routing the " + part.getName() + " from the " 
                + part.getSeries() + " series. Please re-target the design to a part from a "
                + "supported series: " + SUPPORTED_SERIES;
    }

    /**
     * Pre-process the design to ensure that only the physical {@link Net}-s corresponding to
     * the parent logical {@link EDIFHierNet} exists, and that such {@link Net}-s contain
     * all necessary {@link SitePinInst} objects.
     * @param design Design to preprocess
     */
    public static void preprocess(Design design) {
        Series series = design.getPart().getSeries();
        if (!SUPPORTED_SERIES.contains(series)) {
            throw new RuntimeException(getUnsupportedSeriesMessage(design.getPart()));
        }

        // Pre-processing of the design regarding physical net names pins
        DesignTools.makePhysNetNamesConsistent(design);
        DesignTools.createPossiblePinsToStaticNets(design);
        DesignTools.createMissingSitePinInsts(design);
        if (series == Series.Versal) {
            DesignTools.updateVersalXPHYPinsForDMC(design);
        }
    }

    protected void preprocess() {
        preprocess(design);
    }

    @SuppressWarnings("deprecation") // ClkRouteTiming, the deprecated clock route templates
    protected void initialize() {
        routerTimer = new RuntimeTrackerTree("Route design", config.isVerbose());
        rnodesTimer = routerTimer.createStandAloneRuntimeTracker("rnodes creation");
        updateTimingTimer = routerTimer.createStandAloneRuntimeTracker("update timing");
        updateCongestionCosts = routerTimer.createStandAloneRuntimeTracker("update congestion costs");
        routerTimer.createRuntimeTracker("Initialization", routerTimer.getRootRuntimeTracker()).start();

        // (A series without a timing model is routed non-timing-driven, see the constructor)
        RouterKnobs familyKnobs = TimingFamilies.isSupported(design.getSeries())
                ? TimingFamilies.of(design.getDevice()).getRouterKnobs() : RouterKnobs.DEFAULT;
        routerKnobs = familyKnobs.withOverrides();
        if (config.isVerbose() || routerKnobs != familyKnobs) {
            System.out.println("INFO: Router knobs: " + routerKnobs);
        }
        minRerouteCriticality = config.getMinRerouteCriticality();
        criticalConnections = new ArrayList<>();

        connectionState = new ConnectionState();
        routingGraph = createRouteNodeGraph();
        if (config.isTimingDriven()) {
            nodesDelays = new HashMap<>();
            delayEstimator = routingGraph.getDelayEstimator();
            // The delay estimate (see addEstimate()): the least delay per INT column and row that never exceeds a
            // route's, or with the anisotropic lookahead, the best route's (the admissible ones times the router knobs'
            // ratios) times the lookahead weight
            float perTileX = delayEstimator.getAdmissibleLookaheadDelayPerTileX();
            float perTileY = delayEstimator.getAdmissibleLookaheadDelayPerTileY();
            if (Float.isNaN(perTileX) || Float.isNaN(perTileY)) {
                System.out.println("WARNING: No admissible lookahead delays for this device's delay estimator,"
                        + " no delay estimate");
                perTileX = 0;
                perTileY = 0;
            } else if (RouterKnobs.isAnisotropicLookaheadSelected()) {
                if (routerKnobs.hasLookaheadRatios()) {
                    float weight = RouterKnobs.getLookaheadWeight();
                    System.out.println("INFO: Anisotropic lookahead, weight " + weight
                            + " times the best route's delays per INT column and row ("
                            + routerKnobs.getLookaheadRatioX() + ", " + routerKnobs.getLookaheadRatioY()
                            + " times the admissible ones)");
                    perTileX *= weight * routerKnobs.getLookaheadRatioX();
                    perTileY *= weight * routerKnobs.getLookaheadRatioY();
                } else {
                    System.out.println("WARNING: No anisotropic lookahead for this device's delay estimator,"
                            + " using the estimator's admissible lookahead delays");
                }
            }
            // (Those are in units of 100 ps per INT tile)
            delayPerHalfTilePs = 100f * perTileX / 2;
            delayPerRowPs = 100f * perTileY;
            if (design.getDevice().getNumOfSLRs() > 1) {
                SlrModel slrModel = TimingFamilies.of(design.getDevice()).getSlrModel(design.getDevice(), delayEstimator);
                // The rows that a super long line spans, at the estimate's rate per row, need not be a lower bound of
                // an SLR crossing, so the lesser of the two is charged (e.g. on xcv80, 75 rows at about 5.6 ps, 420 ps,
                // against about 590 ps for the cheapest SLL between two SLRs)
                final float rowsDelayPs = routingGraph.SUPER_LONG_LINE_LENGTH_IN_TILES * delayPerRowPs;
                sllDelayPs = config.isSllLookahead() ? slrModel.getSllDelay()
                        : Math.min(slrModel.getSllDelay(), rowsDelayPs);
                if (config.isSllLookahead() || config.isVerbose()) {
                    System.out.println("INFO: SLL lookahead: " + slrModel + ", " + sllDelayPs
                            + " ps per super long line (" + rowsDelayPs + " ps over its rows)");
                }
            }
        }
        presentCongestionMultiplier = config.getPresentCongestionMultiplier();
        if (config.isTimingDriven() && routerKnobs.hasTimingDrivenPresentCongestionMultiplier()
                && !config.isPresentCongestionMultiplierSet()) {
            // E.g. timing-driven routes on Versal suffer more from congestion detours than they gain
            // from resolving congestion faster
            presentCongestionMultiplier = routerKnobs.getTimingDrivenPresentCongestionMultiplier();
        }
        maxCriticality = routerKnobs.getMaxCriticality();
        routethruHelper = new RouteThruHelper(design.getDevice());
        presentCongestionFactor = config.getInitialPresentCongestionFactor();
        lutPinSwapping = config.isLutPinSwapping();

        routerTimer.createRuntimeTracker("determine route targets", "Initialization").start();
        determineRoutingTargets();
        ensureSinkRoutability();
        routerTimer.getRuntimeTracker("determine route targets").stop();

        if (config.isTimingDriven()) {
            com.xilinx.rapidwright.timing.ClkRouteTiming clkTiming = createClkTimingData(config);
            routesToSinkINTTiles = clkTiming == null? null : clkTiming.getRoutesToSinkINTTiles();
            Collection<Net> timingNets = getTimingNets();
            timingManager = createTimingManager(clkTiming, timingNets);
            // Map the connections to those of the timing graph
            timingManager.setTimingEdgesOfConnections(indirectConnections);
            // (Its index of the connections by site pin is built again if a net is mapped later)
            timingManager.getStaGraph().releaseIndices();
        }

        sortedIndirectConnections = new ArrayList<>(indirectConnections.size());
        connectionsRouted.set(0);
        connectionsRoutedThisIteration.set(0);
        nodesPushed.set(0);
        nodesPopped.set(0);
        overUsedRnodes = new HashSet<>();

        hus = config.isHus();
        husInitialCongested = false;

        routerTimer.getRuntimeTracker("Initialization").stop();
    }

    /**
     * Creates clock routing related inputs based on the {@link RWRouteConfig} instance.
     * @param config The {@link RWRouteConfig} instance to use.
     */
    @SuppressWarnings("deprecation")
    public static com.xilinx.rapidwright.timing.ClkRouteTiming createClkTimingData(RWRouteConfig config) {
        String clkRouteTimingFile = config.getClkRouteTiming();
        if (clkRouteTimingFile != null) {
            return new com.xilinx.rapidwright.timing.ClkRouteTiming(clkRouteTimingFile);
        }
        return null;
    }

    protected RouteNodeGraph createRouteNodeGraph() {
        if (config.isTimingDriven()) {
            /* An instantiated delay estimator that is used to calculate delay of routing resources */
            DelayEstimator estimator = DelayEstimator.create(design, config.isUseUTurnNodes());
            return new RouteNodeGraphTimingDriven(design, config, estimator);
        } else {
            return new RouteNodeGraph(design, config);
        }
    }

    protected Collection<Net> getTimingNets() {
        return design.getNets();
    }

    @SuppressWarnings("deprecation")
    protected TimingManager createTimingManager(com.xilinx.rapidwright.timing.ClkRouteTiming clkTiming,
                                                Collection<Net> timingNets) {
        final boolean isPartialRouting = false;
        return new TimingManager(design, routerTimer, config, timingNets, isPartialRouting,
                routingGraph.getDelayEstimator());
    }

    /**
     * Classifies {@link Net} Objects into different categories: clocks, static nets,
     * and regular signal nets (i.e. {@link NetType}.WIRE) and determines routing targets.
     */
    protected void determineRoutingTargets() {
        categorizeNets();

        // Wait for all outstanding RouteNodeGraph.preserveAsync() calls to complete
        routingGraph.awaitPreserve();

        // createNetWrapperAndConnections() skips alternate sinks already preserved for another net, but categorizeNets()
        // preserves nets asynchronously while it creates connections, so whether a node had been preserved by then
        // depends on the order of the nets and on the timing of those tasks. Now that all are preserved, remove every
        // alternate sink preserved for another net, so that the alternate sinks depend on neither.
        List<Connection> connectionsWithAltSinks = new ArrayList<>();
        for (Connection connection : indirectConnections) {
            List<RouteNode> altSinkRnodes = connection.getAltSinkRnodes();
            if (altSinkRnodes.isEmpty()) {
                continue;
            }
            Net net = connection.getNet();
            altSinkRnodes.removeIf((rnode) -> {
                Net preservedNet = routingGraph.getPreservedNet(rnode);
                return preservedNet != null && preservedNet != net;
            });
            connectionsWithAltSinks.add(connection);
        }

        // Since createNetWrapperAndConnections() both creates the primary sink node and
        // computes alternate sinks (e.g. for LUT pin swaps), it is possible that
        // an alternate sink for one net later becomes an exclusive sink for another net.
        // Examine for all connections for this case and remove such alternate sinks.
        // A connection left with none (by either removal) gets the exclusive sink that createNetWrapperAndConnections()
        // gives a connection without any; that sink is then used, and may be an alternate sink of other connections, so
        // repeat until no connection is left with none. (Each pass removes those made exclusive from the list in one go.)
        boolean madeExclusive;
        do {
            madeExclusive = connectionsWithAltSinks.removeIf((connection) -> {
                List<RouteNode> altSinkRnodes = connection.getAltSinkRnodes();
                altSinkRnodes.removeIf(RouteNode::isUsed);
                if (!altSinkRnodes.isEmpty()) {
                    return false;
                }
                RouteNode sinkRnode = connection.getSinkRnode();
                sinkRnode.setType(routingGraph.getExclusiveSinkType(sinkRnode));
                // (Unless PartialRouter has already recovered this connection's routing to it)
                if (sinkRnode.countConnectionsOfUser(connection.getNetWrapper()) == 0) {
                    sinkRnode.incrementUser(connection.getNetWrapper());
                }
                return true;
            });
        } while (madeExclusive);
    }

    protected Set<Net> ensureSinkRoutability() {
        // RWRoute routes designs from scratch -- all sinks must be reachable
        return Collections.emptySet();
    }

    private void categorizeNets() {
        numWireNetsToRoute = 0;
        numConnectionsToRoute = 0;
        numPreservedRoutableNets = 0;
        numNotNeedingRoutingNets = 0;
        numUnrecognizedNets = 0;

        nets = new IdentityHashMap<>();
        indirectConnections = new ArrayList<>();
        directConnections = new ArrayList<>();
        clkNets = new ArrayList<>();
        staticNetAndRoutingTargets = new HashMap<>();

        for (Net net : design.getNets()) {
            if (NetTools.isGlobalClock(net)) {
                addGlobalClkRoutingTargets(net);

            } else if (net.isStaticNet()) {
                addStaticNetRoutingTargets(net);

            } else if (net.getType().equals(NetType.WIRE)) {
                if (RouterHelper.isDriverLessOrLoadLessNet(net) ||
                        RouterHelper.isInternallyRoutedNet(net) ||
                        net.getName().equals(Net.Z_NET)) {
                    preserveNet(net, true);
                    numNotNeedingRoutingNets++;
                } else if (RouterHelper.isRoutableNetWithSourceSinks(net)) {
                    addNetConnectionToRoutingTargets(net);
                } else {
                    numNotNeedingRoutingNets++;
                }
            } else {
                numUnrecognizedNets++;
                System.err.println("ERROR: Unknown net " + net);
            }
        }
    }

    /**
     * A helper method for profiling the routing runtime v.s. average span of connections.
     */
    protected void printConnectionSpanStatistics() {
        System.out.println("Connection Span Info:");
        if (config.isPrintConnectionSpan()) System.out.println(" Span" + "\t" + "# Connections" + "\t" + "Percent");

        long sumSpan = 0;
        short max = 0;
        for (Entry<Short, Integer> spanCount : connectionSpan.entrySet()) {
            Short span = spanCount.getKey();
            Integer count = spanCount.getValue();
            if (config.isPrintConnectionSpan()) {
                System.out.printf("%5d \t%12d \t%7.2f\n", span, count, (float)count / indirectConnections.size() * 100);
            }
            sumSpan += span * count;
            if (span > max) max = span;
        }

        if (config.isPrintConnectionSpan()) System.out.println();
        long avg = (long) (sumSpan / ((float) indirectConnections.size()));
        System.out.println("INFO: Max span of connections: " + max);
        System.out.println("INFO: Avg span of connections: " + avg);
        int numConnectionsLongerThanAvg = 0;
        for (Entry<Short, Integer> spanCount : connectionSpan.entrySet()) {
            if (spanCount.getKey() >= avg) numConnectionsLongerThanAvg += spanCount.getValue();
        }

        System.out.printf("INFO: # connections longer than avg span: %d\n", numConnectionsLongerThanAvg);
        System.out.printf("(%5.2f%%)\n", (float)numConnectionsLongerThanAvg / indirectConnections.size() * 100);
        System.out.println("------------------------------------------------------------------------------");
    }

    /**
     * Adds the clock net to the list of clock routing targets, if the clock has source and sink {@link SitePinInst} instances.
     * Any existing routing on such nets will be unrouted.
     * @param clk The clock net in question.
     */
    protected void addGlobalClkRoutingTargets(Net clk) {
        if (RouterHelper.isRoutableNetWithSourceSinks(clk)) {
            clk.unroute();
            // Preserve all pins (e.g. in case of BOUNCE nodes that may serve as a site pin)
            preserveNet(clk, true);
            clkNets.add(clk);
        } else {
            numNotNeedingRoutingNets++;
            System.err.println("ERROR: Incomplete clock net " + clk);
        }
    }

    /**
     * Returns whether a node is (a) available for use,
     * (b) already in used by this net, (c) unavailable
     * @return NodeStatus result.
     */
    protected NodeStatus getGlobalRoutingNodeStatus(Net net, Node node) {
        if (!routingGraph.isAllowedTile(node)) {
            // Outside of PBlock
            return NodeStatus.UNAVAILABLE;
        }

        Net preservedNet = routingGraph.getPreservedNet(node);
        if (preservedNet == net) {
            return NodeStatus.INUSE;
        }
        if (preservedNet != null) {
            return NodeStatus.UNAVAILABLE;
        }

        RouteNode rnode = routingGraph.getNode(node);
        if (rnode != null) {
            // A RouteNode will only be created if the net is necessary for
            // a to-be-routed connection
            return NodeStatus.UNAVAILABLE;
        }
        return NodeStatus.AVAILABLE;
    }

    /**
     * Routes clock nets by default or in a different way when corresponding timing info supplied.
     * NOTE: For an unrouted design, its clock nets must not contain any PIPs or nodes, i.e, completely unrouted.
     * Otherwise, there could be a critical warning of clock routing results, when loading the routed design into Vivado.
     * Vivado will unroute the global clock nets immediately when there is such warning.
     * TODO: fix the potential issue.
     */
    protected void routeGlobalClkNets() {
        Map<Integer, Set<ClockRegion>> usedRoutingTracks = new HashMap<>();
        for (Net clk : getClkNetsInRoutingOrder()) {
            routeGlobalClkNet(clk, usedRoutingTracks);
        }
    }

    /**
     * Gets the clock nets in the order in which they are routed. On UltraScale devices, the clocks driven by a
     * BUFG_GT come first: a BUFG_GT reaches a single routing track (fixed by its site), and the distribution
     * tracks keep the index of the routing track, so such a clock cannot avoid the tracks of the clocks already
     * routed while other clock buffers can choose among several tracks.
     * @return The clock nets in routing order.
     */
    protected List<Net> getClkNetsInRoutingOrder() {
        Series series = design.getSeries();
        if (series != Series.UltraScale && series != Series.UltraScalePlus) {
            return clkNets;
        }
        List<Net> ordered = new ArrayList<>(clkNets);
        ordered.sort(Comparator.comparingInt((clk) -> clk.getSource().getSiteTypeEnum() == SiteTypeEnum.BUFG_GT ? 0 : 1));
        return ordered;
    }

    protected void routeGlobalClkNet(Net clk, Map<Integer, Set<ClockRegion>> usedRoutingTracks) {
        // Since we preserved all pins in addGlobalClkRoutingTargets(), unpreserve them here
        for (SitePinInst spi : clk.getPins()) {
            routingGraph.unpreserve(spi.getConnectedNode());
        }
        Function<Node, NodeStatus> gns = (node) -> getGlobalRoutingNodeStatus(clk, node);
        if (routesToSinkINTTiles != null) {
            // routes clock nets with references of partial routes
            System.out.println("INFO: Routing " + clk.getPins().size() + " pins of clock " + clk + " (timing-driven)");
            GlobalSignalRouting.routeClkWithPartialRoutes(clk, routesToSinkINTTiles, design.getDevice(), gns);
        } else {
            // routes clock nets from scratch
            System.out.println("INFO: Routing " + clk.getPins().size() + " pins of clock " + clk + " (non timing-driven)");
            GlobalSignalRouting.symmetricClkRouting(clk, design.getDevice(), gns, usedRoutingTracks);
        }
        preserveNet(clk, false);

        if (clk.hasPIPs()) {
            clk.getSource().setRouted(true);
            assert(clk.getAlternateSource() == null);
        }
    }

    /**
     * Adds and initialize a regular signal net to the list of routing targets.
     * @param net The net to be added for routing.
     */
    protected void addNetConnectionToRoutingTargets(Net net) {
        net.unroute();
        createNetWrapperAndConnections(net);
    }

    /**
     * Adds a static net to the static net routing target list, unrouting it
     * if any routing exists.
     * @param staticNet The static net in question, i.e. VCC or GND.
     */
    protected void addStaticNetRoutingTargets(Net staticNet) {
        List<SitePinInst> sinks = staticNet.getSinkPins();
        if (!sinks.isEmpty()) {
            staticNet.unroute();
            // Remove all output pins from unrouted net as those used will be repopulated
            staticNet.setPins(sinks);

            staticNetAndRoutingTargets.put(staticNet, new ArrayList<>(sinks));
        } else {
            numNotNeedingRoutingNets++;
        }
    }

    /**
     * Routes static nets.
     */
    protected void routeStaticNets() {
        Net vccNet = design.getVccNet();
        Net gndNet = design.getGndNet();

        boolean noStaticRouting = staticNetAndRoutingTargets.isEmpty();
        if (!noStaticRouting) {
            List<SitePinInst> gndPins = staticNetAndRoutingTargets.get(gndNet);
            if (gndPins != null) {
                boolean invertGndToVccForLutInputs = config.isInvertGndToVccForLutInputs();
                Set<SitePinInst> newVccPins = RouterHelper.invertPossibleGndPinsToVccPins(design, gndPins, invertGndToVccForLutInputs);
                if (!newVccPins.isEmpty()) {
                    gndPins.removeAll(newVccPins);
                    staticNetAndRoutingTargets.computeIfAbsent(vccNet, (net) -> new ArrayList<>())
                            .addAll(newVccPins);
                }
            }

            Iterator<Map.Entry<Net,List<SitePinInst>>> it = staticNetAndRoutingTargets.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Net,List<SitePinInst>> e = it.next();
                Net staticNet = e.getKey();
                List<SitePinInst> pins = e.getValue();
                // For some encrypted designs, it's possible that RapidWright cannot infer all SitePinInst-s leading to
                // some site pins (e.g. CKEN) defaulting those to static nets. Detect such cases -- when signal nets are
                // already routed to and preserved at those uninferrable SitePinInst-s -- and remove them from being a
                // static net sink
                pins.removeIf(spi -> {
                    Node node = spi.getConnectedNode();
                    if (!routingGraph.isAllowedTile(node)) {
                        // If sink is not in an allowed tile (e.g. outside routing PBlock) drop it silently
                        return true;
                    }

                    Net preservedNet = routingGraph.getPreservedNet(node);
                    if (preservedNet == null) {
                        // This sink is not preserved by any net, allow
                        return false;
                    }
                    // Sink preserved by another net, abandon; check that it cannot have been preserved by this static net
                    assert(preservedNet != staticNet);
                    return true;
                });

                // Remove from map if empty
                if (pins.isEmpty()) {
                    it.remove();
                }
            }
        }

        // Preserve all static nets' sink pins regardless of whether any routing is necessary
        for (Net staticNet : Arrays.asList(vccNet, gndNet)) {
            for (SitePinInst spi : staticNet.getPins()) {
                if (spi.isOutPin()) {
                    continue;
                }
                routingGraph.preserve(spi.getConnectedNode(), staticNet);
            }
        }

        if (noStaticRouting) {
            // Now that all static nets have been fully preserved, return if no work to be done
            return;
        }

        for (Map.Entry<Net,List<SitePinInst>> e : staticNetAndRoutingTargets.entrySet()) {
            Net staticNet = e.getKey();
            List<SitePinInst> pins = e.getValue();

            System.out.println("INFO: Routing " + pins.size() + " pins of " + staticNet);

            Function<Node, NodeStatus> gns = (node) -> getGlobalRoutingNodeStatus(staticNet, node);
            GlobalSignalRouting.routeStaticNet(pins, gns, design, routethruHelper);

            preserveNet(staticNet, false);
        }
    }

    /**
     * Preserves a net by preserving all nodes use by the net.
     * @param net The net to be preserved.
     */
    protected void preserveNet(Net net, boolean async) {
        if (async) {
            routingGraph.preserveAsync(net);
        } else {
            routingGraph.preserve(net);
        }
    }

    private final Map<Short, Integer> connectionSpan = new HashMap<>();

    /**
     * Creates a unique {@link NetWrapper} instance and {@link Connection} instances based on a {@link Net} instance.
     * @param net The net to be initialized.
     * @return A {@link NetWrapper} instance.
     */
    protected NetWrapper createNetWrapperAndConnections(Net net) {
        List<SitePinInst> sinkPins = net.getSinkPins();
        assert(!sinkPins.isEmpty());

        NetWrapper netWrapper = new NetWrapper(numWireNetsToRoute++, net);
        NetWrapper existingNetWrapper = nets.put(net, netWrapper);
        assert(existingNetWrapper == null);

        SitePinInst source = net.getSource();
        Node sourceINTNode = RouterHelper.projectOutputPinToINTNode(source);
        if (sourceINTNode != null) {
            routingGraph.checkSourceSideKnown(sourceINTNode);
        }

        RouteNode sourceINTRnode = null;
        int indirect = 0;
        for (SitePinInst sink : sinkPins) {
            Connection connection = new Connection(numConnectionsToRoute++, source, sink, netWrapper);
            Node sinkINTNode = RouterHelper.projectInputPinToINTNode(sink);
            if (sourceINTNode == null && sinkINTNode != null) {
                // Sink can be projected to an INT tile, but primary source (e.g. COUT)
                // cannot be; try alternate source
                Pair<SitePinInst,RouteNode> altSourceAndRnode = connection.getOrCreateAlternateSource(routingGraph);
                if (altSourceAndRnode != null) {
                    SitePinInst altSource = altSourceAndRnode.getFirst();
                    RouteNode altSourceINTRnode = altSourceAndRnode.getSecond();
                    connection.setSource(altSource);
                    connection.setSourceRnode(altSourceINTRnode);
                }
            }

            if ((sourceINTNode == null && connection.getSourceRnode() == null) || sinkINTNode == null ||
                    RouterHelper.isDedicatedConnection(source, sink)) {
                // Direct connection if either source or sink pin cannot be projected to INT tile, or if the
                // sink is driven by the source through dedicated resources (e.g. a clock-capable input
                // to a clock buffer) that need not, and should not, go through the fabric
                directConnections.add(connection);
                connection.setDirect(true);
            } else {
                if (connection.getSourceRnode() == null) {
                    assert(sourceINTNode != null);
                    if (sourceINTRnode == null) {
                        sourceINTRnode = routingGraph.getOrCreate(sourceINTNode, RouteNodeType.EXCLUSIVE_SOURCE);
                        // Where only a single primary source exists, always preserve
                        // its projected-to-INT source node, since it could
                        // be a projection from LAGUNA/RXQ* -> RXD* (node for INT/LOGIC_OUTS_*)
                        assert(sourceINTRnode != null);
                        routingGraph.preserve(sourceINTNode, net);
                        netWrapper.setSourceRnode(sourceINTRnode);
                    }
                    connection.setSourceRnode(sourceINTRnode);
                }

                indirectConnections.add(connection);

                RouteNode sinkRnode = routingGraph.getOrCreate(sinkINTNode);
                RouteNodeType sinkType = sinkRnode.getType();
                // Several sink pins can be fed through the same INT tile node (e.g. the same input of the two
                // BITSLICE_CONTROLs of a byte of an UltraScale XIPHY): the connections to them share it
                boolean sharedSink = sinkType.isAnyExclusiveSink();
                if (sharedSink && sinkRnode.countConnectionsOfUser(netWrapper) == 0) {
                    List<Net> others = new ArrayList<>();
                    for (NetWrapper other : sinkRnode.getUsersConnectionCounts().keySet()) {
                        others.add(other.getNet());
                    }
                    throw new RuntimeException("ERROR: Sink " + sink + " of net " + net + " is reached through " +
                            sinkINTNode + ", already the sink node of net(s) " + others);
                }
                assert(sharedSink || sinkType.isAnyLocal());
                connection.setSinkRnode(sinkRnode);

                if (sinkINTNode.getTile() != sink.getTile()) {
                    TileTypeEnum sinkTileType = sink.getTile().getTileTypeEnum();
                    if (Utils.isLaguna(sinkTileType)) {
                        // Sinks in Laguna tiles must be Laguna registers (but will be projected into the INT tile)
                        // however, it's possible for another net to use the sink node as a bounce -- prevent that here
                        assert(sinkINTNode.getTile().getTileTypeEnum() == TileTypeEnum.INT);
                        routingGraph.preserve(sink.getConnectedNode(), net);
                    }
                }

                // Where appropriate, allow this LUT input to be swapped onto some of its LUT's other input pins
                char lutLetter = sink.getName().charAt(0);
                int swappablePins = (lutPinSwapping && sink.isLUTInputPin() && !sharedSink)
                        ? getSwappableLutPins(sink) : 0;
                Site site = sink.getSite();
                for (int i = 1; i <= LUTTools.MAX_LUT_SIZE; i++) {
                    if ((swappablePins & lutPinBit(i)) == 0) {
                        continue;
                    }
                    String pinName = lutLetter + Integer.toString(i);
                    Node node = site.getConnectedNode(pinName);
                    if (routingGraph.isVersal) {
                        SitePinInst otherSpi = sink.getSiteInst().getSitePinInst(pinName);
                        if (otherSpi != null && otherSpi.getNet() != null && otherSpi.getNet().isStaticNet()) {
                            // A pin tied to VCC/GND stays so. (On UltraScale/UltraScale+, static sink pins are
                            // preserved before signal routing, which makes them unreachable; on Versal, that is
                            // only their site pin node, and the static router would find the IMUX node (an alternate
                            // sink rnode, if created here) unavailable)
                            continue;
                        }
                        // Versal's LUT input site pins are in the CLE tile; project to the INT IMUX node that
                        // drives each of them, as for the primary sink (see RouterHelper.projectInputPinToINTNode())
                        node = getVersalLutInputIMUXNode(node);
                    }
                    assert(node.getTile().getTileTypeEnum() == TileTypeEnum.INT);
                    if (node.equals(sinkINTNode)) {
                        continue;
                    }
                    if (routingGraph.isPreserved(node)) {
                        continue;
                    }
                    RouteNode altSinkRnode = routingGraph.getOrCreate(node, sinkType);
                    assert(altSinkRnode.getType() == sinkType);
                    assert(altSinkRnode.isOnEastSide() == sinkRnode.isOnEastSide());
                    connection.addAltSinkRnode(altSinkRnode);
                }

                if (!connection.hasAltSinks() && !sharedSink) {
                    // Since this connection only has a single sink target, make it exclusive
                    // (it keeps the half of the INT tile that it is on)
                    assert(sinkType != RouteNodeType.LOCAL_RESERVED);
                    sinkRnode.setType(routingGraph.getExclusiveSinkType(sinkRnode));

                    // And increment its usage here immediately
                    sinkRnode.incrementUser(netWrapper);
                }

                connection.setDirect(false);
                indirect++;
                connection.computeHpwl();
                addConnectionSpanInfo(connection);
            }
        }

        if (indirect > 0) {
            netWrapper.computeHPWLAndCenterCoordinates(routingGraph);
            if (config.isUseBoundingBox()) {
                for (Connection connection : netWrapper.getConnections()) {
                    if (connection.isDirect()) continue;
                    connection.computeConnectionBoundingBox(config.getBoundingBoxExtensionX(),
                            config.getBoundingBoxExtensionY(),
                            routingGraph);
                }
            }
        }
        return netWrapper;
    }

    /** All six input pins of a LUT, as a mask of {@link #lutPinBit(int)} bits */
    private static final int LUT_PINS_A1_A6 = (1 << LUTTools.MAX_LUT_SIZE) - 1;
    /** The bottom five input pins of a LUT */
    private static final int LUT_PINS_A1_A5 = LUT_PINS_A1_A6 >> 1;
    /** The bottom four input pins of a LUT */
    private static final int LUT_PINS_A1_A4 = LUT_PINS_A1_A6 >> 2;
    /** The top two input pins of a LUT */
    private static final int LUT_PINS_A5_A6 = LUT_PINS_A1_A6 & ~LUT_PINS_A1_A4;

    /**
     * Gets the bit that stands for a LUT input pin in a mask of such pins.
     * @param pin The pin's number (1 for [A-H]1, ..., 6 for [A-H]6).
     * @return The bit.
     */
    private static int lutPinBit(int pin) {
        return 1 << (pin - 1);
    }

    /**
     * Gets a LUT cell (or routethru) that uses the given LUT BEL, i.e. that has pin mappings on it (a
     * &lt;LOCKED&gt; placeholder has none).
     * @param si The site instance.
     * @param belName The name of the LUT BEL (e.g. "A5LUT").
     * @return The cell, or null if the BEL is not used.
     */
    static Cell getUsedLutCell(SiteInst si, String belName) {
        Cell cell = si.getCell(belName);
        return (cell != null && cell.getUsedPhysicalPinsCount() > 0) ? cell : null;
    }

    /**
     * Gets the pins of its LUT that a connection to the given LUT input site pin may be routed to, i.e.
     * that its input may be swapped onto, as a mask of {@link #lutPinBit(int)} bits. This may include
     * the sink pin itself; zero means no swapping.
     * <p>
     * On UltraScale/UltraScale+ all six pins are candidates, but if the 5LUT is also used only the
     * bottom five (the only ones it has), and an input on A6 (which can then only be the 6LUT cell's
     * own, as in a LUT6_2) must stay there.
     * <p>
     * On Versal each 5LUT has all six inputs and both LUTs of a lane also have a cascade input (BEL
     * pin CASC, driven by the 6LUT of the lane below, or by CIN/LOOKAHEAD8 for lanes A/C/E/G). Vivado
     * 2026.1 accepts (LOCK_PINS + place_cell, every assignment of the nets to A1-A6 tried):
     * <ul>
     * <li>a cell on the 5LUT, or on the 6LUT while the 5LUT is also used, may use at most one of
     *     A5, A6 and CASC (its other inputs being on A1-A4), unless the two form a LUT6_2: a
     *     6-input 6LUT cell (A6 being the select of its two halves, A5 or CASC the 5th input of
     *     both) and a 5LUT cell that is its A6=0 half, using no input of its own;</li>
     * <li>a lone 6LUT cell may use any pins, except A5 if it also uses CASC.</li>
     * </ul>
     * Moreover, with both LUTs used (and not a LUT6_2), Vivado puts the 6LUT cell's output on O5 (its
     * upper half alone) rather than O6 (the whole LUT6, of which A6 is the select) whenever the lane
     * uses A6, and its route_design rejects (Route 35-557) such a lane with that output on O6.
     * <p>
     * Since each connection is swapped on its own, the candidates kept here are those that stay legal
     * whichever of them the lane's other connections end up on: with only the 5LUT used, or with both
     * LUTs used (and not a LUT6_2) and the 6LUT cell's output on O5, an input on A1-A4 may only swap
     * among A1-A4 and one on A5 or A6 only between A5 and A6; with the 6LUT cell's output on O6 instead,
     * one on A5 must stay there. A swap applies to both cells alike (they share the site pins), so a
     * LUT6_2's halves keep matching.
     * @param sink The LUT input site pin.
     * @return The pins that the sink's connection may be routed to.
     */
    protected int getSwappableLutPins(SitePinInst sink) {
        char lutLetter = sink.getName().charAt(0);
        int pin = sink.getName().charAt(1) - '0';
        Set<Cell> connectedCells = DesignTools.getConnectedCells(sink);
        if (routingGraph.isVersal && connectedCells.isEmpty()) {
            return 0;
        }
        for (Cell cell : connectedCells) {
            BEL bel = cell.getBEL();
            if (!bel.isLUT()) {
                // On Versal, a LUT input site pin also feeds an input register (IMR) that may be used as such,
                // and A5-H5 also feed the LOOKAHEAD8 -- do not allow any swapping
                assert(routingGraph.isVersal);
                return 0;
            }
            String belName = bel.getName();
            String cellType = cell.getType();
            if (routingGraph.isVersal && !isVersalSwappableLutCell(cell)) {
                return 0;
            }
            if (belName.charAt(0) != lutLetter) {
                assert(cellType.startsWith("RAM"));
                // This pin connects to other LUTs! (e.g. SLICEM.H[1-6] also serves
                // as the WA for A-G LUTs used as distributed RAM) -- do not allow any swapping
                // TODO: Relax this when https://github.com/Xilinx/RapidWright/issues/901 is fixed
                return 0;
            }
            if (bel.getName().startsWith("H") && cellType.startsWith("RAM")) {
                // Similarly, disallow swapping of any RAMs on the "H" BELs since their
                // "A" and "WA" inputs are shared and require extra care to keep in sync
                return 0;
            }
            if (cellType.startsWith("SRL")) {
                // SRL* cells cannot support any pin swaps
                return 0;
            }
        }

        SiteInst si = sink.getSiteInst();
        Cell lut5 = getUsedLutCell(si, lutLetter + "5LUT");
        if (!routingGraph.isVersal) {
            // On UltraScale/UltraScale+, with the 5LUT of this LUT also used (by a cell or routethru with pins; not a
            // <LOCKED> placeholder, which has none), the inputs that it uses may only swap among the bottom 5 pins
            // (the only ones that it has), so the 6th pin may only be used by an input of the 6LUT cell alone. An
            // input on that pin must stay there: if it took one of the bottom 5 pins, nothing could take its own,
            // leaving a connection without a free pin until congestion forced it back. And so no other input (even
            // one used by the 6LUT cell alone) may take it
            return (lut5 == null) ? LUT_PINS_A1_A6 : (pin == LUTTools.MAX_LUT_SIZE) ? 0 : LUT_PINS_A1_A5;
        }

        Cell lut6 = getUsedLutCell(si, lutLetter + "6LUT");
        if ((lut6 != null && !isVersalSwappableLutCell(lut6)) || (lut5 != null && !isVersalSwappableLutCell(lut5))) {
            return 0;
        }
        boolean lut6UsesCasc = lut6 != null && lut6.getLogicalPinMapping("CASC") != null;
        if (lut5 == null) {
            // Only the 6LUT is used: any pin, except A5 when CASC is used (as A5 and CASC are alternatives)
            return !lut6UsesCasc ? LUT_PINS_A1_A6 : (pin == 5) ? 0 : (LUT_PINS_A1_A6 & ~lutPinBit(5));
        }

        if (lut6 != null && lut6.getLogicalPinMapping("A6") != null &&
                (lut6.getLogicalPinMapping("A5") != null || lut6UsesCasc)) {
            // A LUT6_2: the 6LUT cell uses A6 (selecting between the halves) as well as A5 or CASC -- the input
            // on A6, which only the 6LUT cell uses, must stay there; the others may swap among A1-A5 (A1-A4
            // with CASC, in which case A5 must stay unused)
            if (pin == LUTTools.MAX_LUT_SIZE) {
                return 0;
            }
            int pins = (lut6UsesCasc || lut5.getLogicalPinMapping("CASC") != null) ? LUT_PINS_A1_A4 : LUT_PINS_A1_A5;
            return ((pins & lutPinBit(pin)) == 0) ? 0 : pins;
        }

        // Otherwise, each cell may use at most one of A5, A6 and CASC
        if (pin <= 4) {
            return LUT_PINS_A1_A4;
        }
        if (lut6 != null && lut6.getLogicalPinMapping("O5") == null) {
            // The 6LUT cell's output is on O6 (A_O), which gives the whole LUT6: the lane may then not use A6
            // (the select between its halves) for anything else, so an input on A5 must stay there. Vivado itself
            // puts the 6LUT cell's output on O5 (its upper half alone) whenever such a lane uses A6, and its
            // route_design fails to accept one that uses A6 with the output on O6
            return 0;
        }
        return LUT_PINS_A5_A6;
    }

    /**
     * Checks if a cell on a Versal LUT BEL may have its inputs swapped: only plain LUTs (LUT1-LUT6) and routethrus
     * have been checked on Versal, not distributed RAMs, SRLs or LUTCY*s.
     * @param cell The cell.
     * @return True if so.
     */
    private static boolean isVersalSwappableLutCell(Cell cell) {
        return cell.isRoutethru() || (LUTTools.isCellALUT(cell) && !cell.getType().startsWith("LUTCY"));
    }

    /**
     * Gets the INT IMUX node that drives a Versal LUT input site pin's node (in the CLE tile).
     * @param sitePinNode The site pin's node.
     * @return The IMUX node.
     */
    private static Node getVersalLutInputIMUXNode(Node sitePinNode) {
        List<Node> uphills = sitePinNode.getAllUphillNodes();
        assert(uphills.size() == 1);
        Node node = uphills.get(0);
        assert(node.getIntentCode() == IntentCode.NODE_IMUX);
        return node;
    }

    /**
     * Gets the site pin that a LUT input sink rnode leads to, see {@link RouterHelper#getLutInputSitePin(Node)}.
     * @param sinkRnode The sink rnode.
     * @return The site pin.
     */
    SitePin getLutInputSitePin(RouteNode sinkRnode) {
        return RouterHelper.getLutInputSitePin(sinkRnode);
    }

    /**
     * Adds span info of a connection.
     * @param connection A connection of which span info is to be added.
     */
    private void addConnectionSpanInfo(Connection connection) {
        connectionSpan.merge(connection.getHpwl(), 1, Integer::sum);
    }

    /**
     * @return ConnectionState object to be used for routing.
     */
    protected ConnectionState getConnectionState() {
        return connectionState;
    }

    /**
     * Initializes routing.
     */
    private void initializeRouting() {
        routingGraph.initialize();
        routeIteration = 1;
        historicalCongestionFactor = config.getHistoricalCongestionFactor();
        presentCongestionFactor = config.getInitialPresentCongestionFactor();
        timingWeight = config.getTimingWeight();
        wlWeight = config.getWirelengthWeight();
        oneMinusTimingWeight = 1 - timingWeight;
        oneMinusWlWeight = 1 - wlWeight;
        buildSdqLookaheadOrders();
        printIterationHeader(config.isTimingDriven());

        // On Versal only, reserve all uphills of NODE_(CLE|INTF)_CTRL sinks since
        // their [BC]NODEs can also be used to reach NODE_INODEs --- not applying this
        // heuristic can lead to avoidable congestion
        if (routingGraph.isVersal) {
            for (Connection connection : indirectConnections) {
                RouteNode sinkRnode = connection.getSinkRnode();
                if (sinkRnode.getType().isExclusiveSinkCtrlOrSllInput()) {
                    IntentCode sinkIntent = sinkRnode.getIntentCode();
                    for (Node uphill : sinkRnode.getAllUphillNodes()) {
                        if (uphill.isTiedToVcc()) {
                            continue;
                        }
                        Net preservedNet = routingGraph.getPreservedNet(uphill);
                        if (preservedNet != null && preservedNet != connection.getNet()) {
                            continue;
                        }
                        if (sinkIntent == IntentCode.NODE_SLL_INPUT && uphill.getIntentCode() == IntentCode.NODE_SLL_OUTPUT) {
                            // No need to reserve NODE_SLL_OUTPUT nodes of a NODE_SLL_INPUT
                            continue;
                        }
                        assert((sinkIntent == IntentCode.NODE_CLE_CTRL &&
                                        (uphill.getIntentCode() == IntentCode.NODE_CLE_CNODE || uphill.getIntentCode() == IntentCode.NODE_CLE_BNODE)) ||
                                (sinkIntent == IntentCode.NODE_INTF_CTRL &&
                                        (uphill.getIntentCode() == IntentCode.NODE_INTF_CNODE || uphill.getIntentCode() == IntentCode.NODE_INTF_BNODE)) ||
                                (sinkIntent == IntentCode.NODE_SLL_INPUT &&
                                        uphill.getIntentCode() == IntentCode.NODE_CLE_BNODE)
                        );
                        RouteNode rnode = routingGraph.getOrCreate(uphill, RouteNodeType.LOCAL_RESERVED);
                        rnode.setType(RouteNodeType.LOCAL_RESERVED);
                    }
                }
            }
        }
    }

    /**
     * Routes the design in a few routing phases and times those phases.
     */
    public void route() {
        // Prints the design and configuration info, if "--verbose" is configured
        printDesignNetsAndConfigurationInfo(config.isVerbose());

        routerTimer.createRuntimeTracker("Routing", routerTimer.getRootRuntimeTracker()).start();
        MessageGenerator.printHeader("Route Design");

        routerTimer.createRuntimeTracker("route clock", "Routing").start();
        routeGlobalClkNets();
        routerTimer.getRuntimeTracker("route clock").stop();

        routerTimer.createRuntimeTracker("route static nets", "Routing").start();
        // Routes static nets (VCC and GND) before signals for now.
        // All the used nodes by other nets should be marked as unavailable, if static nets are routed after signals.
        routeStaticNets();
        // Connection-based router for indirectly connected pairs of output pin and input pin */
        routerTimer.getRuntimeTracker("route static nets").stop();

        RuntimeTracker routeWireNets = routerTimer.createRuntimeTracker("route wire nets", "Routing");
        routeWireNets.start();
        preRoutingEstimation();
        routeIndirectConnectionsIteratively();
        // NOTE: route direct connections after indirect connection.
        // The reason is that there maybe additional direct connections in the soft preserve mode for partial routing,
        // and those direct connections should be included to be routed
        routeDirectConnections();
        routeWireNets.stop();
        // Adds child timers to "route wire nets" timer
        routeWireNets.addChild(rnodesTimer);
        // Do not time the cost evaluation method for routing connections, the timer itself takes time
        routerTimer.createRuntimeTracker("route connections", "route wire nets").setTime(routeWireNets.getTime() - rnodesTimer.getTime() - updateTimingTimer.getTime() - updateCongestionCosts.getTime());
        if (config.isTimingDriven()) {
            routeWireNets.addChild(updateTimingTimer);
        }
        routeWireNets.addChild(updateCongestionCosts);

        routerTimer.createRuntimeTracker("finalize routes", "Routing").start();
        // Assigns a list of nodes to each direct and indirect connection that has been routed and fix illegal routes if any
        postRouteProcess();
        // Assigns net PIPs based on lists of connections
        setPIPsOfNets();
        routerTimer.getRuntimeTracker("finalize routes").stop();

        routerTimer.getRuntimeTracker("Routing").stop();

        if (config.getExportOutOfContext()) {
            getDesign().setAutoIOBuffers(false);
            getDesign().setDesignOutOfContext(true);
        }

        // Prints routing statistics, e.g. total wirelength, runtime and timing report
        printRoutingStatistics();
    }

    /**
     * Calculates initial criticality for each connection based on a simple estimation.
     */
    private void preRoutingEstimation() {
        if (config.isTimingDriven()) {
            // The clock nets are routed now
            timingManager.refreshClockTiming();
            estimateDelayOfConnections();
            maxDelay = timingManager.computeArrivalRequiredTimes();
            timingManager.calculateCriticality(indirectConnections, maxCriticality, config.getCriticalityExponent());
            System.out.printf("INFO: Estimated pre-routing max delay: %4d\n", (int) maxDelay);
        }
    }

    /**
     * A simple approach to estimate delay of each connection and update route delay of its timing edges.
     * Connections that are already routed (e.g. recovered by PartialRouter from their net's preserved
     * routing) are timed from their route instead.
     */
    private void estimateDelayOfConnections() {
        for (Connection connection : indirectConnections) {
            if (connection.isRouted() && !connection.getRnodes().isEmpty()) {
                // (The fanout delays of its net's routing are added by the first updateTiming(), if the delay
                // estimator has them)
                timingManager.setRouteDelay(connection, connection.getRouteDelay(delayEstimator));
                continue;
            }
            RouteNode source = connection.getSourceRnode();
            RouteNode[] children = source.getChildren(routingGraph);
            // An output pin with no children is blocked: swap to the alternate output, unless the connection is
            // already routed (e.g. recovered by PartialRouter from its net's preserved routing), which swapping would
            // unroute
            if (children.length == 0 && !connection.isRouted() && swapOutputPin(connection)) {
                source = connection.getSourceRnode();
                children = source.getChildren(routingGraph);
            }
            if (children.length == 0) {
                // No way out of the source (e.g. blocked by preserved routing): keep the timing
                // model's estimate rather than a placeholder delay that would dwarf every path
                continue;
            }
            short estDelay = (short) 10000;
            for (RouteNode child : children) {
                short tmpDelay = delayEstimator.getPreRouteBaseDelay();
                tmpDelay += child.getDelay();
                if (tmpDelay < estDelay) {
                    estDelay = tmpDelay;
                }

            }
            estDelay += source.getDelay();
            timingManager.setRouteDelay(connection, estDelay);
        }
    }

    /**
     * Routes direct connections.
     */
    private void routeDirectConnections() {
        System.out.println("\nINFO: Route " + directConnections.size() + " direct connections ");
        for (Connection connection : directConnections) {
            boolean success = RouterHelper.routeDirectConnection(connection);
            connection.setRouted(success);
            // no need to update route delay of direct connection, because it would not be changed
            if (!success) System.err.println("ERROR: Failed to route direct connection " + connection);
        }
    }

    protected void routeIndirectConnections(Collection<Connection> connections) {
        for (Connection connection : connections) {
            if (shouldRoute(connection)) {
                routeIndirectConnection(connection);
            }
        }
    }

    /**
     * Routes indirect connections iteratively.
     */
    public void routeIndirectConnectionsIteratively() {
        sortConnections();
        initializeRouting();
        long lastIterationRnodeCount = routingGraph.numNodes();
        long lastIterationRnodeTime = 0;

        boolean initialHus = this.hus;
        while (routeIteration < config.getMaxIterations()) {
            long start = RuntimeTracker.now();
            connectionsRoutedThisIteration.set(0);
            if (config.isTimingDriven()) {
                setRerouteCriticality();
            }
            routingGraph.setPresentCongestionFactor(presentCongestionFactor);
            routeIndirectConnections(sortedIndirectConnections);
            rnodesTimer.setTime(routingGraph.getCreateRnodeTime());

            updateCostFactors();

            rnodesCreatedThisIteration = routingGraph.numNodes() - lastIterationRnodeCount;
            List<Connection> unroutableConnections = getUnroutableConnections();
            boolean needsResorting = false;
            for (Connection connection : unroutableConnections) {
                System.out.printf("CRITICAL WARNING: Unroutable connection in iteration #%d\n", routeIteration);
                System.out.println("                 " + connection);
                needsResorting = handleUnroutableConnection(connection) || needsResorting;
            }
            for (Connection connection : getCongestedConnections()) {
                needsResorting = handleCongestedConnection(connection) || needsResorting;
            }
            if (needsResorting) {
                sortConnections();
            }

            if (config.isTimingDriven()) {
                updateTiming();
            }

            long elapsed = RuntimeTracker.elapsed(start);
            printRoutingIterationStatisticsInfo(elapsed, (float) ((rnodesTimer.getTime() - lastIterationRnodeTime) * 1e-9));

            if (overUsedRnodes.isEmpty()) {
                if (unroutableConnections.isEmpty()) {
                    break;
                } else {
                    if (routeIteration == config.getMaxIterations() - 1) {
                        System.err.println("ERROR: Unroutable connections: " + unroutableConnections.size());
                    }
                }
            }

            if (initialHus && !hus) {
                System.out.println("INFO: Hybrid Updating Strategy (HUS) activated");
                initialHus = false;
            }

            routeIteration++;
            lastIterationRnodeCount = routingGraph.numNodes();
            lastIterationRnodeTime = rnodesTimer.getTime();
        }
        if (routeIteration == config.getMaxIterations()) {
            System.out.println("\nERROR: Routing terminated after " + (routeIteration -1 ) + " iterations.");
            System.out.println("       Unroutable connections: " + getUnroutableConnections().size());
            System.out.println("       Conflicting nodes: " + overUsedRnodes.size());
            for (RouteNode rnode : overUsedRnodes) {
                System.out.println("              " + rnode);
            }
        }
    }

    /**
     * Gets unrouted connections.
     * @return A list of unrouted connections.
     */
    private List<Connection> getUnroutableConnections() {
        List<Connection> unroutedConnections = new ArrayList<>();
        for (Connection connection : sortedIndirectConnections) {
            if (!connection.isRouted()) {
                unroutedConnections.add(connection);
            }
        }
        return unroutedConnections;
    }

    private List<Connection> getCongestedConnections() {
        List<Connection> congestedConnections = new ArrayList<>();
        for (Connection connection : sortedIndirectConnections) {
            if (connection.isCongested()) {
                congestedConnections.add(connection);
            }
        }
        return congestedConnections;
    }

    /**
     * Assigns a list of nodes to each connection and fix net routes if there are cycles and / or multi-driver nodes.
     */
    protected void postRouteProcess() {
        if (routeIteration > config.getMaxIterations()) {
            return;
        }

        // Perform LUT pin mapping updates
        if (lutPinSwapping &&
                !Boolean.getBoolean("rapidwright.rwroute.lutPinSwapping.deferIntraSiteRoutingUpdates")) {
            Map<SitePinInst, String> pinSwaps = new HashMap<>();
            for (Connection connection: indirectConnections) {
                SitePinInst oldSinkSpi = connection.getSink();
                if (!oldSinkSpi.isLUTInputPin() || !oldSinkSpi.isRouted()) {
                    continue;
                }

                List<RouteNode> rnodes = connection.getRnodes();
                RouteNode newSinkRnode = rnodes.get(0);
                if (newSinkRnode == connection.getSinkRnode()) {
                    continue;
                }
                connection.setSinkRnode(newSinkRnode);

                SitePin newSitePin = getLutInputSitePin(newSinkRnode);
                String existing = pinSwaps.put(oldSinkSpi, newSitePin.getPinName());
                assert(existing == null);
            }
            LUTTools.swapMultipleLutPins(pinSwaps);
        }

        assignNodesToConnections();

        // fix routes with cycles and / or multi-driver nodes
        List<NetWrapper> fixedRoutes = fixRoutes();
        if (config.isTimingDriven()) {
            updateTimingAfterFixingRoutes(fixedRoutes);
        }

        // Unset the routed state of all source pins
        for (Map.Entry<Net, NetWrapper> e : nets.entrySet()) {
            Net net = e.getKey();
            SitePinInst source = net.getSource();
            SitePinInst altSource = net.getAlternateSource();
            SiteInst si = source.getSiteInst();
            boolean altSourcePreviouslyRouted = altSource != null && altSource.isRouted();
            assert(source != null);
            boolean sourcePreviouslyRouted = source.isRouted();
            for (SitePinInst spi : Arrays.asList(source, altSource)) {
                if (spi != null) {
                    spi.setRouted(false);
                    assert(spi.getSiteInst() == si);
                }
            }

            // Set the routed state on those source pins that were actually used
            NetWrapper netWrapper = e.getValue();
            for (Connection connection : netWrapper.getConnections()) {
                // Examine getNodes() because connection.getRnodes() is empty for direct connections
                List<Node> nodes = connection.getNodes();
                if (nodes == null || nodes.isEmpty()) {
                    // Unroutable connection
                    continue;
                }

                // Set the routed state of the used source node
                // and if used and not already present, add it to the SiteInst
                Node sourceNode = nodes.get(nodes.size() - 1);
                SitePinInst usedSpi = null;
                for (SitePinInst spi : Arrays.asList(source, altSource)) {
                    if (spi != null && sourceNode.equals(spi.getConnectedNode())) {
                        usedSpi = spi;
                    }
                }
                if (usedSpi == null) {
                    throw new RuntimeException("ERROR: Unknown source node " + sourceNode + " on net " + net.getName());
                }

                // Now that we know this SitePinInst is used, make sure it exists in
                // the SiteInst
                usedSpi.setRouted(true);
                if (si.getSitePinInst(usedSpi.getName()) == null) {
                    si.addPin(usedSpi);
                }

                if (source.isRouted() && (altSource == null || altSource.isRouted())) {
                    // Break if all sources have been set to be routed
                    break;
                }
            }

            if (!source.isRouted() && (altSource == null || !altSource.isRouted())) {
                // No connection of this net was routed (they are all unroutable), so neither source
                // replaced the other: keep both on the net
                continue;
            }

            // If the alt source was previously routed, and is no longer, let's remove it
            if (altSource != null && altSourcePreviouslyRouted && !altSource.isRouted()) {
                // If altSource is not routed, then source must be routed
                assert(source.isRouted());
                altSource.getSiteInst().removePin(altSource);
                net.removePin(altSource, true);
                assert(source.isRouted());
                if (source.getName().endsWith("MUX")) {
                    assert(altSource.getName().endsWith("_O"));
                    // Add site routing back if we are keeping the MUX pin
                    si.routeIntraSiteNet(net, altSource.getBELPin(), altSource.getBELPin());
                }
            }
            // If the original source was routed and is now no longer used, it must
            // mean that the alternate source is used instead. Let's remove the main
            // source which will promote the alternate to main.
            if (sourcePreviouslyRouted && !source.isRouted()) {
                assert(altSource != null && altSource.isRouted());
                net.removePin(source, true);
                assert(net.getSource() == altSource);
                assert(net.getAlternateSource() == null);
                assert(altSource.isRouted());
                if (source.getName().endsWith("_O")) {
                    assert(altSource.getName().endsWith("MUX"));
                    // Add site routing back if we are keeping the MUX pin
                    si.routeIntraSiteNet(net, source.getBELPin(), source.getBELPin());
                }
            }
        }
    }

    /**
     * Checks if a connection should be routed.
     * @param connection The connection in question.
     * @return true, if the connection should be routed.
     */
    protected boolean shouldRoute(Connection connection) {
        if (routeIteration > 1) {
            if (connection.getCriticality() > minRerouteCriticality) {
                return true;
            }
        }

        if (!connection.hasAltSinks()) {
            // Check that this connection's exclusive sink node is used but never overused
            RouteNode sinkRnode = connection.getSinkRnode();
            assert(sinkRnode.countConnectionsOfUser(connection.getNetWrapper()) > 0);
            assert(!sinkRnode.isOverUsed());
        }

        return !connection.isRouted() || connection.isCongested();
    }

    /**
     * Computes and sets the minimum reroute criticality for re-routing critical connections.
     */
    private void setRerouteCriticality() {
        // Limit the number of critical connections to be routed based on minRerouteCriticality and reroutePercentage
        minRerouteCriticality = config.getMinRerouteCriticality();
        criticalConnections.clear();

        int maxNumberOfCriticalConnections = (int) (indirectConnections.size() * 0.01 * config.getReroutePercentage());
        for (Connection connection : indirectConnections) {
            if (connection.getCriticality() > minRerouteCriticality) {
                criticalConnections.add(connection);
            }
        }

        if (criticalConnections.size() > maxNumberOfCriticalConnections) {
            criticalConnections.sort((connection1, connection2) -> Float.compare(connection2.getCriticality(),connection1.getCriticality()));
            minRerouteCriticality = criticalConnections.get(maxNumberOfCriticalConnections).getCriticality();
        }
    }

    /**
     * Updates timing through static timing analysis and calculates connections' criticalities.
     */
    private void updateTiming() {
        updateTimingTimer.start();
        timingWeight = Math.min(timingWeight * config.getTimingMultiplier(), 1f);
        oneMinusTimingWeight = 1 - timingWeight;
        if (delayEstimator.hasFanoutDelays()) {
            updateRouteDelaysWithFanout();
        }
        maxDelay = timingManager.computeArrivalRequiredTimes();
        timingManager.calculateCriticality(sortedIndirectConnections,
                maxCriticality, config.getCriticalityExponent());
        updateTimingTimer.stop();
    }

    /**
     * Updates the route delays of all routed indirect connections to include the fanout delays of
     * their nets' routing trees (see {@link DelayEstimator#getFanoutDelay(Node, int)}), which depend
     * on all the connections of a net, so a connection's own route delay does not include them.
     * Only the nets whose routing changed since the last update are visited (see
     * {@link NetWrapper#isRouteChanged()}); those of the others are unchanged.
     */
    private void updateRouteDelaysWithFanout() {
        for (NetWrapper netWrapper : nets.values()) {
            if (!netWrapper.isRouteChanged()) continue;
            netWrapper.setRouteChanged(false);
            if (netWrapper.getConnections().size() < 2) continue;
            // Each rnode of the net's routing keeps its first child, with the net's stamp; the sets
            // of children are only kept for those with more than one
            int stamp = ++fanoutStamp;
            Map<RouteNode, Set<RouteNode>> branches = null;
            // The number of the net's connections routed through each rnode that more than one goes through
            // (see DelayEstimator.getFanoutLoadDelay()): one more for each visit after the first
            Map<RouteNode, int[]> loads = null;
            for (Connection connection : netWrapper.getConnections()) {
                if (connection.isDirect()) continue;
                List<RouteNode> rnodes = connection.getRnodes();
                for (int i = 0; i < rnodes.size() - 1; i++) {
                    RouteNode child = rnodes.get(i);
                    RouteNodeGraphTimingDriven.RouteNodeTimingDriven parent =
                            (RouteNodeGraphTimingDriven.RouteNodeTimingDriven) rnodes.get(i + 1);
                    if (parent.fanoutStamp == stamp) {
                        if (loads == null) {
                            loads = new IdentityHashMap<>();
                        }
                        loads.computeIfAbsent(parent, k -> new int[]{1})[0]++;
                    }
                    if (parent.fanoutStamp != stamp) {
                        parent.fanoutStamp = stamp;
                        parent.fanoutChild = child;
                    } else if (parent.fanoutChild != child) {
                        if (branches == null) {
                            branches = new IdentityHashMap<>();
                        }
                        Set<RouteNode> set = branches.get(parent);
                        if (set == null) {
                            set = Collections.newSetFromMap(new IdentityHashMap<>());
                            set.add(parent.fanoutChild);
                            branches.put(parent, set);
                        }
                        set.add(child);
                    }
                }
            }
            // A sink rnode that other connections are routed through (e.g. an UltraScale+ bounce node) leads to its
            // own sink pin too
            for (Connection connection : netWrapper.getConnections()) {
                if (connection.isDirect() || connection.getRnodes().isEmpty()) continue;
                RouteNode sink = connection.getRnodes().get(0);
                if (((RouteNodeGraphTimingDriven.RouteNodeTimingDriven) sink).fanoutStamp == stamp) {
                    if (loads == null) {
                        loads = new IdentityHashMap<>();
                    }
                    loads.computeIfAbsent(sink, k -> new int[]{1})[0]++;
                }
            }
            for (Connection connection : netWrapper.getConnections()) {
                List<RouteNode> rnodes = connection.getRnodes();
                // Connections whose routes were fixed after routing no longer match their rnodes
                if (connection.isDirect() || connection.isDlyPatched() || rnodes.isEmpty()) continue;
                float fanoutDelay = 0;
                if (branches != null || loads != null) {
                    // Rnodes are ordered sink-first; the sink has no children of this net (but leads to more
                    // than its own sink pin if another connection is routed through it)
                    for (int i = 0; i < rnodes.size(); i++) {
                        RouteNode rnode = rnodes.get(i);
                        Set<RouteNode> nodeChildren = branches == null || i == 0 ? null : branches.get(rnode);
                        if (nodeChildren != null) {
                            fanoutDelay += delayEstimator.getFanoutDelay(rnode, nodeChildren.size());
                        }
                        int[] n = loads == null ? null : loads.get(rnode);
                        if (n != null) {
                            fanoutDelay += delayEstimator.getFanoutLoadDelay(rnode, n[0]);
                        }
                    }
                }
                timingManager.setRouteDelay(connection, connection.getRouteDelay(delayEstimator) + fanoutDelay);
            }
        }
    }

    /**
     * Updates timing after fixing routes of nets.
     * @param fixedRoutes A set of nets whose routes have been fixed.
     */
    private void updateTimingAfterFixingRoutes(List<NetWrapper> fixedRoutes) {
        timingManager.updateIllegalNetsDelays(fixedRoutes, nodesDelays);
        timingManager.patchUpDelayOfConnections(sortedIndirectConnections);
        updateTiming();
    }

    /**
     * Assigns a list nodes to each connection to complete the route path of it.
     */
    protected void assignNodesToConnections() {
        for (Connection connection : indirectConnections) {
            List<Node> nodes = new ArrayList<>();
            connection.setNodes(nodes);

            RouteNode sinkRnode = connection.getSinkRnode();
            List<RouteNode> rnodes = connection.getRnodes();
            if (rnodes.isEmpty()) {
                continue;
            }

            if (sinkRnode == rnodes.get(0)) {
                List<Node> switchBoxToSink = RouterHelper.findPathBetweenNodes(sinkRnode, connection.getSink().getConnectedNode());
                if (switchBoxToSink.size() >= 2) {
                    nodes.addAll(switchBoxToSink.subList(0, switchBoxToSink.size() - 1));
                }
            } else {
                // sinkRnode could be an alternate sink
                assert(isValidSink(connection, sinkRnode));

                // Assume that it doesn't need unprojecting back to the sink pin
                // since the sink node is a site pin
                assert(rnodes.get(0).getSitePin() != null);
            }

            nodes.addAll(rnodes);

            List<Node> sourceToSwitchBox = RouterHelper.findPathBetweenNodes(connection.getSource().getConnectedNode(), connection.getSourceRnode());
            if (sourceToSwitchBox.size() >= 2) {
                nodes.addAll(sourceToSwitchBox.subList(1, sourceToSwitchBox.size()));
            }
        }
    }

    /**
     * Sorts indirect connections for routing.
     */
    private void sortConnections() {
        sortedIndirectConnections.clear();
        sortedIndirectConnections.addAll(indirectConnections);
        Collections.sort(sortedIndirectConnections);
    }

    private void printIterationHeader(boolean timingDriven) {
        System.out.printf("------------------------------------------------------------------------------\n");
        if (timingDriven) {
            System.out.printf("%9s  %12s  %8s   %11s  %10s   %5s  %9s\n",
                    "         ", "Generated", "  RRG",    "  Routed",   "Nodes With", "CPD", "Total Run");
            System.out.printf("%9s  %12s  %8s   %11s  %10s   %5s  %9s\n",
                    "Iteration", "RRG Nodes", "Time (s)", "Connections", "Overlaps", "(ps)", "Time (s)");
            System.out.printf("---------  ----------------------   -----------  ----------   -----  ---------\n");
        } else {
            System.out.printf("%9s  %12s  %8s   %11s  %10s   %5s  %9s\n",
                    "         ", "Generated", "  RRG",    "  Routed",   "Nodes With", "    ", "Total Run");
            System.out.printf("%9s  %12s  %8s   %11s  %10s   %5s  %9s\n",
                    "Iteration", "RRG Nodes", "Time (s)", "Connections", "Overlaps", "    ", "Time (s)");
            System.out.printf("---------  ----------------------   -----------  ----------   ----------------\n");
        }
    }

    /**
     * Prints routing iteration statistics, including the iteration, number of connections routed in the iteration,
     * total runtime of the iteration, number of created rnodes, time spent in creating rnodes that is included in the
     * @param iterationRuntime Total runtime of this iteration.
     * @param rnodesCreationTime The runtime of generating routing resource graph nodes.
     */
    private void printRoutingIterationStatisticsInfo(float iterationRuntime, float rnodesCreationTime) {
        long overUsed = overUsedRnodes.size();
        if (config.isTimingDriven()) {
            System.out.printf("%4d       %12d  %8.2f   %11d  %10d   %5d  %9.2f\n",
                    routeIteration,
                    rnodesCreatedThisIteration,
                    rnodesCreationTime,
                    connectionsRoutedThisIteration.get(),
                    overUsed,
                    (int) maxDelay,
                    iterationRuntime * 1e-9);
        } else {
            System.out.printf("%4d       %12d  %8.2f   %11d  %10d   %5s  %9.2f\n",
                    routeIteration,
                    rnodesCreatedThisIteration,
                    rnodesCreationTime,
                    connectionsRoutedThisIteration.get(),
                    overUsed,
                    "",
                    iterationRuntime * 1e-9);
        }
        if (overUsed == 0) System.out.printf("------------------------------------------------------------------------------\n");
    }

    /**
     * Updates the congestion cost factors.
     */
    private void updateCostFactors() {
        updateCongestionCosts.start();

        checkHus();

        // Inflate the present congestion factor
        presentCongestionFactor *= presentCongestionMultiplier;
        presentCongestionFactor = Math.min(presentCongestionFactor, config.getMaxPresentCongestionFactor());

        updateCost();

        updateCongestionCosts.stop();
    }

    /**
     * Updates present congestion cost and historical congestion cost of rnodes.
     */
    private void updateCost() {
        overUsedRnodes.clear();
        for (RouteNode rnode : routingGraph.getRnodes()) {
            int overuse = rnode.getOccupancy() - RouteNode.capacity;
            if (overuse > 0) {
                overUsedRnodes.add(rnode);
                rnode.setHistoricalCongestionCost(rnode.getHistoricalCongestionCost() + overuse * historicalCongestionFactor);
            }
        }
    }

    /**
     * Check whether to activate Hybrid Updating Strategy (HUS)
     */
    private void checkHus() {
        if (!hus) {
            return;
        }

        if (routeIteration == 1) {
            // Count the number of overused nodes
            long overUseCnt = 0;
            for (RouteNode rnode : routingGraph.getRnodes()) {
                if (rnode.isOverUsed()) {
                    overUseCnt++;
                }
            }
            husInitialCongested = (float) overUseCnt / sortedIndirectConnections.size() > config.getHusInitialCongestedThreshold();
        }

        if (husInitialCongested) {
            float congestedConnRatio = (float) connectionsRoutedThisIteration.get() / sortedIndirectConnections.size();
            if (congestedConnRatio < config.getHusActivateThreshold()) {
                // Activate HUS: slow down the present cost growth and increase historical cost growth instead
                float husAlpha = config.getHusAlpha();
                if (husAlpha >= presentCongestionMultiplier) {
                    System.out.println("WARNING: HUS alpha is not less than the current present congestion multiplier.");
                }
                presentCongestionMultiplier = husAlpha;

                float husBeta = config.getHusBeta();
                if (husBeta <= historicalCongestionFactor) {
                    System.out.println("WARNING: HUS beta is not greater than the current historical congestion factor.");
                }
                historicalCongestionFactor = husBeta;

                // Disable HUS from being activated again
                hus = false;
            }
        }
    }

    /**
     * Computes node usage of each type and the total wirelength of the design.
     */
    private void computesNodeUsageAndTotalWirelength() {
        totalWL = 0;
        totalINTNodes = 0;
        nodeTypeUsage = new EnumMap<>(IntentCode.class);
        nodeTypeLength = new EnumMap<>(IntentCode.class);

        Set<Node> netNodes = new HashSet<>();
        for (Entry<Net,NetWrapper> e : nets.entrySet()) {
            NetWrapper netWrapper = e.getValue();
            for (Connection connection : netWrapper.getConnections()) {
                if (connection.getNodes() == null) {
                    continue;
                }
                    
                netNodes.addAll(connection.getNodes());
            }
            for (Node node : netNodes) {
                if (RouteNodeGraph.isExcludedTile(node)) {
                    continue;
                }
                totalINTNodes++;
                int wl = RouteNodeInfo.get(node, null).halfTileWirelength;
                totalWL += wl;

                RouterHelper.addNodeTypeLengthToMap(node, wl, nodeTypeUsage, nodeTypeLength);
            }
            netNodes.clear();
        }
    }

    static List<IntentCode> nodeUsageForUltraScale = new ArrayList<>();
    static {
        nodeUsageForUltraScale.add(IntentCode.NODE_SINGLE);
        nodeUsageForUltraScale.add(IntentCode.NODE_DOUBLE);
        nodeUsageForUltraScale.add(IntentCode.NODE_VQUAD);
        nodeUsageForUltraScale.add(IntentCode.NODE_HQUAD);
        nodeUsageForUltraScale.add(IntentCode.NODE_VLONG);
        nodeUsageForUltraScale.add(IntentCode.NODE_HLONG);
        nodeUsageForUltraScale.add(IntentCode.NODE_LOCAL);
        nodeUsageForUltraScale.add(IntentCode.NODE_PINBOUNCE);
        nodeUsageForUltraScale.add(IntentCode.NODE_PINFEED);
        nodeUsageForUltraScale.add(IntentCode.NODE_LAGUNA_DATA); // UltraScale+ only intent code,
                                                                 // but super long lines from UltraScale (which have
                                                                 // IntentCode.INTENT_DEFAULT are mapped to this)
    }

    static List<IntentCode> nodeUsageForVersal = new ArrayList<>();
    static {
        nodeUsageForVersal.add(IntentCode.NODE_VSINGLE);
        nodeUsageForVersal.add(IntentCode.NODE_HSINGLE);
        nodeUsageForVersal.add(IntentCode.NODE_VDOUBLE);
        nodeUsageForVersal.add(IntentCode.NODE_HDOUBLE);
        nodeUsageForVersal.add(IntentCode.NODE_VQUAD);
        nodeUsageForVersal.add(IntentCode.NODE_HQUAD);
        nodeUsageForVersal.add(IntentCode.NODE_VLONG7);
        nodeUsageForVersal.add(IntentCode.NODE_VLONG12);
        nodeUsageForVersal.add(IntentCode.NODE_HLONG6);
        nodeUsageForVersal.add(IntentCode.NODE_HLONG10);
        nodeUsageForVersal.add(IntentCode.NODE_CLE_BNODE);
        nodeUsageForVersal.add(IntentCode.NODE_INTF_BNODE);
        nodeUsageForVersal.add(IntentCode.NODE_CLE_CNODE);
        nodeUsageForVersal.add(IntentCode.NODE_INTF_CNODE);
        nodeUsageForVersal.add(IntentCode.NODE_PINBOUNCE);
        nodeUsageForVersal.add(IntentCode.NODE_IMUX);
        // NODE_PINFEED exists on Versal but is behind a NODE_IMUX
        // and gets projectInputPinToINTNode() -ed away
        nodeUsageForVersal.add(IntentCode.NODE_SLL_DATA);
    }

    /**
     * Fixes routes of nets with routing path cycles and multi-driver nodes.
     */
    private List<NetWrapper> fixRoutes() {
        List<NetWrapper> fixedRoutes = new ArrayList<>();
        int sequence = connectionsRouted.get() + 1;
        for (Entry<Net,NetWrapper> e : nets.entrySet()) {
            NetWrapper netWrapper = e.getValue();
            if (netWrapper.hasMultipleDrivers(sequence)) {
                fixedRoutes.add(netWrapper);
                if (config.isTimingDriven()) {
                    addNodesDelays(netWrapper);
                }
                for (Connection connection : netWrapper.getConnections()) {
                    if (connection.isDirect()) {
                        continue;
                    }
                    ripUp(connection);
                }
                RouteFixer graphHelper = new RouteFixer(netWrapper, routingGraph);
                graphHelper.finalizeRoutesOfConnections();
            }
            sequence++;
        }
        return fixedRoutes;
    }

    /**
     * Adds nodes and delay values of a routed to the map.
     * @param net The routed net.
     */
    private void addNodesDelays(NetWrapper net) {
        for (Connection connection:net.getConnections()) {
            for (RouteNode rnode : connection.getRnodes()) {
                nodesDelays.put(rnode, rnode.getDelay());
            }
        }
    }

    /**
     * Rips up a connection.
     * @param connection The connection to be ripped up.
     */
    protected void ripUp(Connection connection) {
        List<RouteNode> rnodes = connection.getRnodes();
        if (rnodes.isEmpty()) {
            assert(!connection.isRouted());
            return;
        }

        RouteNode sinkRnode = rnodes.get(0);
        if (sinkRnode == connection.getSinkRnode()) {
            if (!connection.hasAltSinks()) {
                // Sink is exclusive -- do not rip up
                rnodes = rnodes.subList(1, rnodes.size() - 1);
            }
        } else {
            // sinkRnode could be an alternate sink
            assert(isValidSink(connection, sinkRnode));
            // In which case it cannot be exclusive -- rip up all used nodes
        }

        NetWrapper netWrapper = connection.getNetWrapper();
        for (RouteNode rnode : rnodes) {
            rnode.decrementUser(netWrapper);
        }

        assert(sinkRnode.countConnectionsOfUser(netWrapper) > 0 ||
               (sinkRnode.countConnectionsOfUser(netWrapper) == 0 && connection.hasAltSinks()));
    }

    /**
     * Updates the users and present congestion cost of rnodes used by a routed connection.
     * @param connection The routed connection.
     */
    private void updateUsersAndPresentCongestionCost(Connection connection) {
        List<RouteNode> rnodes = connection.getRnodes();
        if (rnodes.isEmpty()) {
            assert(!connection.isRouted());
            return;
        }

        RouteNode sinkRnode = rnodes.get(0);
        if (sinkRnode == connection.getSinkRnode()) {
            if (!connection.hasAltSinks()) {
                // Sink is exclusive -- do not increment
                rnodes = rnodes.subList(1, rnodes.size() - 1);
            }
        } else {
            // sinkRnode could be an alternate sink
            assert(isValidSink(connection, sinkRnode));
            // In which case it cannot be exclusive -- increment all used nodes
        }

        NetWrapper netWrapper = connection.getNetWrapper();
        for (RouteNode rnode : rnodes) {
            rnode.incrementUser(netWrapper);
        }
        assert(sinkRnode.countConnectionsOfUser(netWrapper) == 1 ||
               (sinkRnode.countConnectionsOfUser(netWrapper) > 1 &&
                       // An alternate sink (e.g. LUT routethru to FF) that serves more than one FF
                       (sinkRnode != connection.getSinkRnode() ||
                        // A bounce node that is this sink and also used to serve a different sink
                        sinkRnode.getIntentCode() == IntentCode.NODE_PINBOUNCE)
               )
        );
    }

    /**
     * Sets a list of {@link PIP} instances of each {@link Net} instance and checks if there is any PIP overlaps.
     */
    protected void setPIPsOfNets() {
        for (Entry<Net,NetWrapper> e : nets.entrySet()) {
            NetWrapper netWrapper = e.getValue();
            Net net = netWrapper.getNet();
            assert(net.getType() == NetType.WIRE && !NetTools.isGlobalClock(net));

            Set<PIP> newPIPs = new HashSet<>();
            // Start by carrying over all fixed PIPs (even those that didn't get used)
            for (PIP pip : net.getPIPs()) {
                if (pip.isPIPFixed()) {
                    newPIPs.add(pip);
                }
            }
            for (Connection connection:netWrapper.getConnections()) {
                List<PIP> pips = RouterHelper.getConnectionPIPs(connection);
                newPIPs.addAll(pips);
            }

            net.setPIPs(newPIPs);

            // When multiple sources are used (e.g. A_O and AMUX) then
            // mark the first PIP driven by either source as a logical driver
            SitePinInst source = net.getSource();
            SitePinInst altSource = net.getAlternateSource();
            if (altSource != null && source.isRouted() && altSource.isRouted()) {
                Tile sourceTile = altSource.getTile();
                for (PIP pip : net.getPIPs()) {
                    if (pip.getTile() != sourceTile) {
                        continue;
                    }
                    if (pip.isRouteThru()) {
                        continue;
                    }
                    Node startNode = pip.getStartNode();
                    IntentCode startIntent = startNode.getIntentCode();
                    if (startIntent != IntentCode.NODE_CLE_OUTPUT &&  // US+ and Versal
                            startIntent != IntentCode.NODE_OUTPUT) {  // US
                        continue;
                    }
                    SitePin sp = startNode.getSitePin();
                    if (sp.getPinName().equals(source.getName())) {
                        pip.setIsLogicalDriver(true);
                        break;
                    }
                }
            }
        }

        checkPIPsUsage();
    }

    /**
     * Checks if there are PIP overlaps among routed nets.
     */
    protected void checkPIPsUsage() {
        Map<PIP, Set<Net>> pipsUsage = new HashMap<>();
        for (Net net : design.getNets()) {
            for (PIP pip:net.getPIPs()) {
                pipsUsage.computeIfAbsent(pip, (k) -> new HashSet<>()).add(net);
            }
        }
        int pipsError = 0;
        for (Entry<PIP, Set<Net>> pipNets : pipsUsage.entrySet()) {
            if (pipNets.getValue().size() > 1) {
                if (pipsError < 10) {
                    System.out.println("pip " + pipNets.getKey() + " users = " + pipsUsage.get(pipNets.getKey()));
                }
                pipsError++;
            }
        }
        if (pipsError > 0)
            System.err.println("ERROR: PIPs overused error: " + pipsError);
        else
            System.out.println("\nINFO: No PIP overlaps\n");
    }

    /**
     * Class encapsulating all state necessary to route the included connection
     */
    protected static class ConnectionState {
        /** Priority queue of all candidate nodes to be considered for routing this connection */
        protected final RouteNodeQueue queue;
        /** The list of nodes marked as a target for this connection */
        protected final List<RouteNode> targets;

        /** Connection to be routed */
        protected Connection connection;
        /** Unique sequence count for this routing attempt for this connection */
        protected int sequence;

        /** Pre-computed weights specific to this connection for one routing iteration */
        protected float rnodeCostWeight;
        protected float shareWeight;
        protected float rnodeWLWeight;
        protected float estWlWeight;
        protected float dlyWeight;
        /**
         * If timing driven: each target sink's LUT logic delay plus sink pin delay in excess of the fastest one's
         * (see RouteNodeGraph.setTargetExcessLogicDelays()), indexed as the leading
         * entries of targets (the connection's sinks that are targets; never a marked driver, see setFinishCosts())
         */
        protected final float[] targetExcessLogicDelays = new float[LUTTools.MAX_LUT_SIZE];

        /** Number of nodes popped during the routing of this connection */
        protected int nodesPopped;

        protected boolean earlyTermination;

        /**
         * Uncongested cost of an INODE at the sink's tile, if this connection's sink is driven only by INODEs (see
         * Connection.isSinkDrivenByINodes()), else 0: charged to nodes at the sink's half tile that must still take one
         * (see evaluateCostAndPush())
         */
        protected float sinkINodeCost;

        /**
         * Whether the drivers of this connection's sinks are marked as targets (see setFinishCosts()): if so, the
         * search ends when a target is popped (a driver finishing at its cheapest own sink), else when a target is
         * pushed (unless, for a target that is not an exclusive sink, this net would overuse it or
         * RouteNodeGraph.isEarlyTerminable() does not allow it)
         */
        protected boolean driversMarked;
        /**
         * Least of what a driver adds for a sink pushed from it (see getSinkFinishCost()), over the connection's sinks
         * that are targets and any driver; only computed (else zero) for a connection with alternate sinks or when
         * timing-driven (see getDriverFinishCost())
         */
        protected float minSinkCost;
        /**
         * Congestion excess of the cheapest driver of the sinks (marked or not), charged to every node other than a
         * target: max(0, d - u), d being that driver's exact push cost and u sinkINodeCost if that is non-zero, else
         * the uncongested cost (getUncongestedNodeCost()) of that driver
         */
        protected float drvExcess;
        /**
         * What is charged to a node, other than a wire, an INODE or a target, at the sink's half tile (see
         * evaluateCostAndPush()): sinkINodeCost; on a marked connection, the exact push cost of the cheapest driver
         * (d), which replaces both sinkINodeCost and the excess there
         */
        protected float sinkHalfTileCost;
        /**
         * Cheapest (by its exact push cost) of the drivers of the sinks that setFinishCosts() has so far left
         * unmarked to be passed through (see markSinkDriver()), and that cost; only meaningful within setFinishCosts()
         */
        protected RouteNode minUnmarkedDriver;
        protected float minUnmarkedDriverCost;

        /**
         * What SDQ lookahead (see getSdqLookaheadFloor()) needs of this connection, set by prepareSdqLookahead(): the
         * sink's half-tile X, Y and SLR (-1 if the connection does not cross SLRs); and whether
         * RWRoute.sdqLookaheadOrders applies to it
         */
        protected int laSinkHalfX;
        protected int laSinkY;
        protected int laSinkSLR;
        protected boolean laOrdered;

        protected ConnectionState() {
            this.queue = new RouteNodeQueue();
            this.targets = new ArrayList<>();
        }
    }

    /**
     * Routes a connection.
     * @param connection The connection to route.
     */
    protected void routeIndirectConnection(Connection connection) {
        ConnectionState state = getConnectionState();
        state.connection = connection;
        state.sequence = connectionsRouted.incrementAndGet();
        connectionsRoutedThisIteration.incrementAndGet();
        state.rnodeCostWeight = 1 - connection.getCriticality();
        state.shareWeight = (float) (Math.pow(state.rnodeCostWeight, config.getShareExponent()));
        state.rnodeWLWeight = state.rnodeCostWeight * oneMinusWlWeight;
        state.estWlWeight = state.rnodeCostWeight * wlWeight;
        state.dlyWeight = connection.getCriticality() * oneMinusTimingWeight / 100f;
        state.nodesPopped = 0;
        state.earlyTermination = false;
        RouteNode sinkRnode = connection.getSinkRnode();
        state.sinkINodeCost = connection.isSinkDrivenByINodes() ? getUncongestedNodeCost(state,
                RouteNode.LOCAL_BASE_COST, sinkRnode.getEndTileXCoordinate(), sinkRnode.getBeginTileYCoordinate()) : 0;

        RouteNodeQueue queue = state.queue;
        assert(queue.isEmpty());

        prepareSdqLookahead(state);
        prepareRouteConnection(state);

        RouteNode rnode;
        while ((rnode = queue.poll()) != null) {
            state.nodesPopped++;
            if (rnode.isTarget()) {
                if (state.driversMarked && !isValidSink(connection, rnode)) {
                    // A driver of the sinks (see setFinishCosts()), whose lower bound included the exact cost of its
                    // cheapest own sink: finish at its cheapest own sink not yet pushed (see finishAtSinkDriver()), or
                    // skip this driver if there is none
                    RouteNode sink = finishAtSinkDriver(state, rnode);
                    if (sink == null) {
                        continue;
                    }
                    rnode = sink;
                }
                break;
            }
            exploreAndExpand(state, rnode);
        }
        nodesPushed.addAndGet(state.nodesPopped + queue.size());
        nodesPopped.addAndGet(state.nodesPopped);

        if (rnode != null) {
            queue.clear();
            finishRouteConnection(connection, rnode);
            if (!connection.isRouted()) {
                List<RouteNode> rnodes = connection.getRnodes();
                throw new RuntimeException("ERROR: Unable to save routing for connection " + connection + "\n" +
                                           "       Backtracking terminated at " + rnodes.get(rnodes.size() -1));
            }
            if (config.isTimingDriven()) {
                timingManager.setRouteDelay(connection, connection.getRouteDelay(delayEstimator));
                // With LUT pin swapping, the route may arrive at a different LUT pin: keep the timing graph's
                // logic delays in step, for the criticalities of the next iteration (and the final report)
                routingGraph.getLutLogicDelay(timingManager, connection, connection.getRnodes().get(0), true);
            }
            assert(connection.isRouted());
        } else {
            assert(queue.isEmpty());
            // Clears previous route of the connection
            connection.resetRoute();
            connection.setRouted(false);
            assert(connection.getRnodes().isEmpty());
        }

        // Reset the nodes marked as this connection's target(s)
        List<RouteNode> targets = state.targets;
        for (RouteNode target : targets) {
            target.clearTarget();
        }
        targets.clear();
    }

    /**
     * Finishes the route of a connection at a marked driver of its sinks that has been popped: pushes and pops the
     * cheapest of its own sinks that this search has not yet pushed (see getCheapestTargetChild()). The driver's lower
     * bound included the exact cost of its cheapest own sink, less that of the connection's cheapest sink (see
     * getDriverFinishCost()), whether pushed or not; so if that sink was pushed since (with alternate sinks, from an
     * unmarked driver), the sink finished at can cost more than the driver's lower bound assumed. (With LUT pin
     * swapping, this was seen only 14 times in about 980,000 finishes on optical-flow, and never on bnn, each time
     * finishing at a sink of exactly the same cost.)
     * @param state State from the connection that is being routed.
     * @param driver The driver that has been popped.
     * @return That sink, popped, or null if none, leaving the queue as it was. That would take a driver of the sinks
     * that setFinishCosts() did not consider (e.g. one missing from RouteNodeGraph.getSinkDriverWires()'s tables) to
     * have pushed all of this driver's own sinks: they are then still queued, and the search goes on without it.
     */
    private RouteNode finishAtSinkDriver(ConnectionState state, RouteNode driver) {
        RouteNode sinkRnode = getCheapestTargetChild(state, driver);
        assert(sinkRnode != null);
        if (sinkRnode == null) {
            return null;
        }
        RouteNodeQueue queue = state.queue;
        nodesPushed.addAndGet(queue.size());
        queue.clear();
        evaluateCostAndPush(state, driver, sinkRnode);
        RouteNode popped = queue.poll();
        assert(popped == sinkRnode);
        // The sink costs what the driver's lower bound took it to (see getDriverFinishCost()): its exact push cost from
        // the driver, the delay of that hop included
        assert(isExactPushCost(state, driver, sinkRnode));
        state.nodesPopped++;
        return popped;
    }

    /**
     * Checks that the path cost that evaluateCostAndPush() gave a node pushed from its parent is the parent's path
     * cost plus the node's push cost from that parent (see getPushCost()), to within rounding.
     * @param state State from the connection that is being routed.
     * @param parent The parent.
     * @param rnode The node, pushed from that parent.
     * @return True if so.
     */
    private boolean isExactPushCost(ConnectionState state, RouteNode parent, RouteNode rnode) {
        final float pushed = rnode.getUpstreamPathCost() - parent.getUpstreamPathCost();
        final float expected = getPushCost(state, rnode, parent);
        return Math.abs(pushed - expected) <= 1e-4f * Math.max(1f, rnode.getUpstreamPathCost());
    }

    /**
     * Gets the cheapest (see getSinkFinishCost()) of a connection's sinks (the sink or alternate sinks) that a marked
     * driver of them drives, that this search has not yet pushed.
     * @param state State from the connection that is being routed.
     * @param driver The driver in question.
     * @return That sink, or null if none.
     */
    private RouteNode getCheapestTargetChild(ConnectionState state, RouteNode driver) {
        final Connection connection = state.connection;
        final int sequence = state.sequence;
        if (!connection.hasAltSinks()) {
            final RouteNode sinkRnode = connection.getSinkRnode();
            assert(driver.children == null || Arrays.asList(driver.children).contains(sinkRnode));
            return sinkRnode.isVisited(sequence) ? null : sinkRnode;
        }
        RouteNode cheapest = null;
        float cheapestCost = Float.MAX_VALUE;
        for (RouteNode child : driver.getChildren(routingGraph)) {
            if (!child.isTarget() || child.isVisited(sequence) || !isValidSink(connection, child)) {
                continue;
            }
            float cost = getSinkFinishCost(state, child, driver);
            if (cost < cheapestCost) {
                cheapest = child;
                cheapestCost = cost;
            }
        }
        return cheapest;
    }

    /**
     * Gets what is added to the path cost of a marked driver of a connection's sinks to give its lower bound, as it is
     * pushed: the least, over the sinks (the sink or alternate sinks) among its own children, of what
     * evaluateCostAndPush() would add to its path cost to give that sink's lower bound (see getSinkFinishCost()), less
     * the least of that over all the connection's sinks and drivers (ConnectionState.minSinkCost). For a connection
     * without alternate sinks, that is exactly zero unless timing-driven, when the delay of the hop from the driver
     * to the sink (see getHopDelay()) differs between drivers.
     * @param state State from the connection that is being routed.
     * @param driver The driver being pushed.
     * @return That cost.
     */
    private float getDriverFinishCost(ConnectionState state, RouteNode driver) {
        final Connection connection = state.connection;
        if (!connection.hasAltSinks()) {
            if (!config.isTimingDriven()) {
                return 0;
            }
            final float cost = getSinkFinishCost(state, connection.getSinkRnode(), driver) - state.minSinkCost;
            // minSinkCost is a lower bound on that of any driver
            assert(cost >= 0);
            return cost;
        }
        float cheapestCost = Float.MAX_VALUE;
        for (RouteNode child : driver.getChildren(routingGraph)) {
            if (!child.isTarget() || !isValidSink(connection, child)) {
                continue;
            }
            cheapestCost = Math.min(cheapestCost, getSinkFinishCost(state, child, driver));
        }
        assert(cheapestCost < Float.MAX_VALUE);
        if (cheapestCost == Float.MAX_VALUE) {
            cheapestCost = state.minSinkCost;
        }
        assert(cheapestCost >= state.minSinkCost);
        return cheapestCost - state.minSinkCost;
    }

    /**
     * Gets the number of uses of a node by the connection's net that evaluateCostAndPush() discounts it for sharing:
     * all of them, other than for the connection's own exclusive sink, which is counted as used by its net from the
     * start.
     * @param state State from the connection that is being routed.
     * @param rnode The node in question.
     * @param countSourceUses Its number of uses by the connection's net.
     * @return That number.
     */
    private static int getCountSharingUses(ConnectionState state, RouteNode rnode, int countSourceUses) {
        return (rnode == state.connection.getSinkRnode() && rnode.getType().isAnyExclusiveSink())
                ? countSourceUses - 1 : countSourceUses;
    }

    /**
     * Gets what evaluateCostAndPush() adds to the path cost of a marked driver to give the lower bound of one of the
     * connection's sinks (the sink or an alternate sink) pushed from it: its push cost (see getPushCost()) and the
     * estimate that evaluateCostAndPush() gives it, which is zero unless it ends elsewhere than it begins (e.g. an
     * UltraScale+ PINBOUNCE feedthrough, BOUNCE_*_FT[01], which ends in the next row, so is charged one row).
     * @param state State from the connection that is being routed.
     * @param sink The sink in question.
     * @param driver The driver that it is pushed from, or null for the least that this can be from any driver (see
     *               getPushCost()).
     * @return That cost.
     */
    private float getSinkFinishCost(ConnectionState state, RouteNode sink, RouteNode driver) {
        final Connection connection = state.connection;
        final RouteNode sinkRnode = connection.getSinkRnode();
        final int countSourceUses = sink.countConnectionsOfUser(connection.getNetWrapper());
        final float sharingFactor = 1 + state.shareWeight * getCountSharingUses(state, sink, countSourceUses);
        // As evaluateCostAndPush() for a node that is not of type NON_LOCAL_INHERIT_PREV_SIDE
        assert(sink.getType() != RouteNodeType.NON_LOCAL_INHERIT_PREV_SIDE);
        final int deltaHalfX = getDeltaHalfX(sinkRnode, getNearerEndHalfTileXCoordinate(connection, sink),
                sinkRnode.getEndHalfTileXCoordinate());
        final int deltaY = Math.abs(sink.getEndTileYCoordinate() - sinkRnode.getBeginTileYCoordinate());
        assert(!connection.isCrossSLR() || sinkRnode.getSLRIndex(routingGraph) == sink.getSLRIndex(routingGraph));
        return addEstimate(state, getPushCost(state, sink, driver), deltaHalfX, deltaY, sharingFactor);
    }

    protected void enlargeBoundingBox(Connection connection) {
        if (!config.isEnlargeBoundingBox()) {
            return;
        }

        connection.enlargeBoundingBox(config.getExtensionXIncrement(), config.getExtensionYIncrement());
    }

    protected void abandonConnectionIfUnroutable(Connection connection) {
        if (!config.isUseBoundingBox() || config.isEnlargeBoundingBox()) {
            return;
        }

        System.out.println("INFO: Abandoning\n");

        // Since bounding box is never enlarged there is no hope of routing this connection so abandon it
        indirectConnections.remove(connection);
        sortedIndirectConnections.remove(connection);
    }

    /**
     * Deals with a failed connection by possible output pin swapping and unrouting preserved nets if the router is in the soft preserve mode.
     * @param connection The failed connection.
     */
    protected boolean handleUnroutableConnection(Connection connection) {
        enlargeBoundingBox(connection);
        if (routeIteration == 1 && swapOutputPin(connection)) {
            return true;
        }
        abandonConnectionIfUnroutable(connection);
        return false;
    }

    protected boolean handleCongestedConnection(Connection connection) {
        enlargeBoundingBox(connection);
        return false;
    }

    /**
     * Swaps the output pin of a connection, if its net has an alternative output pin.
     * @param connection The connection in question.
     * @return true, if the output pin has been swapped.
     */
    protected boolean swapOutputPin(Connection connection) {
        SitePinInst source = connection.getSource();
        Pair<SitePinInst,RouteNode> altSourceAndRnode = connection.getOrCreateAlternateSource(routingGraph);
        if (altSourceAndRnode == null) {
            return false;
        }

        SitePinInst altSource = altSourceAndRnode.getFirst();
        System.out.println("INFO: Swap source from " + source + " to " + altSource + "\n");
        connection.setSource(altSource);

        RouteNode altSourceRnode = altSourceAndRnode.getSecond();
        connection.setSourceRnode(altSourceRnode);

        connection.setRouted(false);
        return true;
    }

    /**
     * Completes the routing process of a connection.
     * @param connection The routed target connection.
     */
    protected void finishRouteConnection(Connection connection, RouteNode rnode) {
        boolean routed = saveRouting(connection, rnode);
        connection.setRouted(routed);
        if (routed) {
            updateUsersAndPresentCongestionCost(connection);
        }
    }

    protected boolean isValidSink(Connection connection, RouteNode rnode) {
        return connection.getSinkRnode() == rnode || connection.getAltSinkRnodes().contains(rnode);
    }

    /**
     * Traces back for a connection from its sink rnode to its source, in order to build and store the routing path.
     * @param connection: The connection that is being routed.
     * @param rnode RouteNode to start backtracking from.
     * @return True if backtracking successful.
     */
    protected boolean saveRouting(Connection connection, RouteNode rnode) {
        if (!isValidSink(connection, rnode)) {
            List<RouteNode> prevRouting = connection.getRnodes();
            // Check that this is the sink path marked by prepareRouteConnection()
            if (!connection.isRouted() || prevRouting.isEmpty() || !rnode.isTarget()) {
                throw new RuntimeException("Unexpected rnode to backtrack from: " + rnode);
            }
            // Backtrack from the sink used on that sink path
            rnode = prevRouting.get(0);
        }

        connection.resetRoute();
        do {
            connection.addRnode(rnode);
        } while ((rnode = rnode.getPrev()) != null);

        List<RouteNode> rnodes = connection.getRnodes();
        RouteNode sourceRnode = rnodes.get(rnodes.size() - 1);
        // Only successfully routed if backtracked to this connection's source node
        return sourceRnode == connection.getSourceRnode();
    }

    /**
     * Explores children (downhill rnodes) of a rnode for routing a connection and pushes the child into the queue,
     * if it is the target or is an accessible routing resource.
     * @param state State from the connection that is being routed.
     * @param rnode The rnode popped out from the queue.
     */
    private void exploreAndExpand(ConnectionState state, RouteNode rnode) {
        final Connection connection = state.connection;
        final int sequence = state.sequence;
        final RouteNodeQueue queue = state.queue;
        final NetWrapper netWrapper = connection.getNetWrapper();
        final RouteNodeType rnodeType = rnode.getType();

        for (RouteNode childRNode : rnode.getChildren(routingGraph)) {
            if (childRNode.isVisited(sequence)) {
                // Node must be in queue already

                // Targets that are visited more than once must be overused (unless marked drivers of the sinks, or,
                // with timing-driven LUT pin swaps, pushed without early termination)
                assert(!childRNode.isTarget() || state.driversMarked || childRNode.willOverUse(netWrapper) ||
                       (config.isTimingDriven() && connection.hasAltSinks()));

                // Note: it is possible this is a cheaper path to childRNode; however, because the
                // The queue does not support (efficiently) reducing the cost of nodes
                // already in the queue, this opportunity is discarded
                continue;
            }

            // If childRnode is preserved, then it must be preserved for the current net we're routing
            Net preservedNet;
            assert((preservedNet = routingGraph.getPreservedNet(childRNode)) == null ||
                    preservedNet == connection.getNet());

            if (childRNode.isTarget()) {
                if (state.driversMarked && !isValidSink(connection, childRNode)) {
                    // A marked driver of the sinks (see setFinishCosts()): isPushableSinkDriver() made the checks below
                    // that do not depend on its parent on marking it; make the one that does. (The search ends only
                    // when a target is popped, so there is no early termination to decide.)
                    RouteNodeType childType = childRNode.getType();
                    if (!childType.isAnyExclusiveSink() && childType != RouteNodeType.SUPER_LONG_LINE &&
                            !routingGraph.isAccessible(childRNode, rnode, connection)) {
                        continue;
                    }
                } else if (childRNode.getType().isAnyExclusiveSink()) {
                    // This sink must be exclusively reserved for this connection already
                    assert((childRNode == connection.getSinkRnode() && !connection.hasAltSinks()) ||
                           // Or be an exclusive BOUNCE sink for a different connection on the same net
                           childRNode.getIntentCode() == IntentCode.NODE_PINBOUNCE);
                    assert(!childRNode.isOverUsed());
                    assert(!childRNode.willOverUse(netWrapper));
                    assert(childRNode.countConnectionsOfUser(netWrapper) == 1 ||
                           childRNode.getIntentCode() == IntentCode.NODE_PINBOUNCE);
                    // If the drivers are marked, the search ends only when a target is popped
                    state.earlyTermination = !state.driversMarked;
                } else {
                    // Target is not an exclusive sink, only early terminate if this net will not
                    // (further) overuse this node, and (with timing-driven LUT pin swapping) no
                    // other candidate pin has a lower LUT logic delay or is already queued. If the drivers are
                    // marked, the search ends only when a target is popped
                    state.earlyTermination = !state.driversMarked && !childRNode.willOverUse(netWrapper) &&
                                             routingGraph.isEarlyTerminable(state, childRNode);
                }

                if (state.earlyTermination) {
                    assert(!childRNode.isVisited(sequence));
                    nodesPushed.addAndGet(queue.size());
                    queue.clear();
                }
            } else {
                if (!isAccessible(childRNode, connection)) {
                    continue;
                }
                RouteNodeType childType = childRNode.getType();
                switch (childType) {
                    case LOCAL_LEADING_TO_SLL:
                        // Nodes leading to a super long line are not looked ahead into (expanded immediately), but get
                        // lower bounds that already account for it (see evaluateCostAndPush())
                    case LOCAL:
                    case LOCAL_SIDE_DEPENDS_ON_SINK:
                    case LOCAL_RESERVED:
                        if (!routingGraph.isAccessible(childRNode, rnode, connection)) {
                            continue;
                        }
                        // Verify invariant that local wires on one side (half) stay on that side ...
                        assert(!rnodeType.isSidedLocal() ||
                                (childType.isSidedLocal() && rnode.isOnEastSide() == childRNode.isOnEastSide()) ||
                                // ... unless it's an exclusive sink using a LOCAL_RESERVED node
                                (childType == RouteNodeType.LOCAL_RESERVED && connection.getSinkRnode().getType().isExclusiveSinkCtrlOrSllInput()) ||
                                // ... or unless it's a Versal SLL input, or a node leading to one that crosses SLRs
                                // (e.g. a BNODE in an SLL tile, which can end on the other side of the SLL tile to what
                                // drives it, and like such an SLL input is accessible from either side; see
                                // RouteNodeGraph.isAccessible()), or any other BNODE in an SLL tile (which is likewise)
                                childRNode.getIntentCode() == IntentCode.NODE_SLL_INPUT ||
                                (routingGraph.isVersal && (childType.isLocalLeadingToSLL() ||
                                        (childRNode.getIntentCode() == IntentCode.NODE_CLE_BNODE &&
                                         RouteNodeGraph.isSllTileType(childRNode.getTile().getTileTypeEnum())))));
                        break;
                    case NON_LOCAL_LEADING_TO_SLL: // UltraScale/UltraScale+ only
                    case NON_LOCAL:
                    case NON_LOCAL_INHERIT_PREV_SIDE:
                        // LOCALs cannot connect to NON_LOCALs except
                        //   (a) via a LUT routethru: IMUX (LOCAL*) -> CLE_CLE_*_SITE_0_[A-H]_O
                        //   (b) with LUT routethrus (with which every IMUX is in the routing graph): IMUX (LOCAL) ->
                        //       a LAG_MUX_ATOM_\\d+_TXOUT whose super long line does not cross SLRs (those that do are
                        //       LOCAL_LEADING_TO_SLL, as is the IMUX that drives them)
                        //   (c) on Versal, CLE/*LAG*_PIN -> CLE/*[A-H]Q2?_PIN
                        assert(!rnodeType.isAnyLocal() ||
                               (routingGraph.lutRoutethru && rnode.getIntentCode() == IntentCode.NODE_PINFEED) ||
                                // Allow CLE/*LAG*_PIN -> CLE/*[A-H]Q2?_PIN
                                (routingGraph.isVersal && connection.isCrossSLR() &&
                                       routingGraph.isVersalLagOutRoutethru(rnode, childRNode))
                        );

                        if (!routingGraph.isAccessible(childRNode, rnode, connection)) {
                            continue;
                        }
                        if (!config.isUseUTurnNodes() && childRNode.getDelay() > 10000) {
                            // To filter out those nodes that are considered to be excluded with the masking resource approach,
                            // such as U-turn shape nodes near the boundary
                            continue;
                        }
                        break;
                    case EXCLUSIVE_SINK:
                    case EXCLUSIVE_SINK_CTRL:
                    case EXCLUSIVE_SINK_SLL_INPUT:
                    case EXCLUSIVE_SINK_NON_LOCAL:
                        // An exclusive sink must be reached from a local node on the same side (half) ...
                        assert(childType != RouteNodeType.EXCLUSIVE_SINK ||
                                (rnodeType == RouteNodeType.LOCAL && rnode.isOnEastSide() == childRNode.isOnEastSide()) ||
                                // ... or must be an INODE that services Laguna but also feedsthrough above/below to a SLICE sink
                                rnodeType.isLocalLeadingToSLL());
                        // ... unless it is a CTRL sink (or SLL input) that can be reached from either side
                        assert(!childType.isExclusiveSinkCtrlOrSllInput() ||
                               rnodeType == RouteNodeType.LOCAL_SIDE_DEPENDS_ON_SINK ||
                               // [BC]NODEs are LOCAL on the east/west side since they connect to INODEs, but also service CTRL sinks
                               (routingGraph.isVersal && EnumSet.of(IntentCode.NODE_CLE_BNODE, IntentCode.NODE_CLE_CNODE,
                                                                    IntentCode.NODE_INTF_BNODE, IntentCode.NODE_INTF_CNODE)
                                       .contains(rnode.getIntentCode())));
                        if (!isAccessibleSink(childRNode, connection)) {
                            continue;
                        }
                        assert(childRNode.getIntentCode() == IntentCode.NODE_PINBOUNCE);
                        assert(childRNode.countConnectionsOfUser(netWrapper) > 0);
                        assert(!childRNode.willOverUse(netWrapper));
                        break;
                    case SUPER_LONG_LINE:
                        assert(connection.isCrossSLR() &&
                               connection.getSinkRnode().getSLRIndex(routingGraph) != rnode.getSLRIndex(routingGraph));
                        break;
                    default:
                        throw new RuntimeException("Unexpected rnode type: " + childType);
                }
            }

            evaluateCostAndPush(state, rnode, childRNode);
            if (state.earlyTermination) {
                assert(queue.size() == 1 && queue.peek().isTarget() && !queue.peek().willOverUse(netWrapper));
                // Target is uncongested and the only thing in the (previously cleared) queue, abandon immediately
                break;
            }
        }
    }

    /**
     * Checks if a routing resource is accessible.
     * @param child The routing resource in question.
     * @param connection The connection to route.
     * @return true, if no bounding box constraints, or if the routing resource is within the connection's bounding box when use the bounding box constraint.
     */
    protected boolean isAccessible(RouteNode child, Connection connection) {
        return !config.isUseBoundingBox() || child.isInConnectionBoundingBox(connection);
    }

    protected boolean isAccessibleSink(RouteNode child, Connection connection) {
        assert(child.getType().isAnyExclusiveSink());
        assert(!child.isOverUsed());

        if (child.isTarget()) {
            return true;
        }

        if (child.countConnectionsOfUser(connection.getNetWrapper()) == 0 ||
            child.getIntentCode() != IntentCode.NODE_PINBOUNCE) {
            // Inaccessible if child is not a sink pin of another connection on the same
            // net, or it is not a PINBOUNCE node
            return false;
        }

        // Must be a NODE_PINBOUNCE that is an exclusive sink of some other connection on the same net
        return true;
    }

    /**
     * Evaluates the cost of a child of a rnode and pushes the child into the queue after cost evaluation.
     * @param state State from the connection that is being routed.
     * @param rnode The parent rnode of the child in question.
     * @param longParent Unused, since the delay estimator now determines the extra delay from the parent.
     * @param childRnode The child rnode in question.
     * @deprecated Use {@link #evaluateCostAndPush(ConnectionState, RouteNode, RouteNode)} instead, which is the one
     * the router calls.
     */
    @Deprecated
    protected final void evaluateCostAndPush(ConnectionState state,
                                       RouteNode rnode,
                                       boolean longParent,
                                       RouteNode childRnode) {
        evaluateCostAndPush(state, rnode, childRnode);
    }

    /**
     * Evaluates the cost of a child of a rnode and pushes the child into the queue after cost evaluation.
     * For a connection that must cross SLRs, each super long line (an UltraScale/UltraScale+ UBUMP or a Versal SLL)
     * that it must still take is charged at its span at the estimate's rate per row, as though it were any other wire.
     * That is far more than its true cost (by more than 30 for a Versal SLL of 75 rows), so a node entering the sending
     * side of a chain leading to a super long line towards the sink (see isDiscountedSendingChainNode()) is given the
     * crossing discount: that chain, its super long line and its receiving chain at their true cost (see
     * getSendingChainCost()), and when timing-driven the delay that the estimate charged for that super long line
     * (sllDelayPs, no more than its true delay), in place of that span. The super long line's benefit is thereby
     * front-loaded onto the sending chain: the lower bound falls on entering it, and each node further along the chain
     * inherits that lower bound (less {@link RouteNode#SLL_CHAIN_TIE_BREAK}) while its path cost claws back what was
     * charged, so that the chain is followed depth-first, rather than first exploring further towards the sink by
     * other wires. The discount is withheld (the node is priced as if it were not on a chain) from a sending-chain node
     * that this net would overuse, so that connections are not pulled into super long lines that they would overuse.
     * The super long line and the nodes after it are priced as any other node.
     * @param state State from the connection that is being routed.
     * @param rnode The parent rnode of the child in question.
     * @param childRnode The child rnode in question.
     */
    protected void evaluateCostAndPush(ConnectionState state,
                                       RouteNode rnode,
                                       RouteNode childRnode) {
        final Connection connection = state.connection;
        final int countSourceUses = childRnode.countConnectionsOfUser(connection.getNetWrapper());
        // An exclusive sink is counted as used by its net from the start (see createNetWrapperAndConnections()), so that
        // other nets see it as occupied, and its connection's route is never counted on it again: for that connection,
        // that is not a use by another of its net's connections, so it is not discounted for sharing (though, in
        // getNodeCost(), it still does not count towards the occupancy that this net is charged for)
        final int countSharingUses = getCountSharingUses(state, childRnode, countSourceUses);
        assert(countSharingUses >= 0);
        final float sharingFactor = 1 + state.shareWeight * countSharingUses;
        // Set the prev pointer, as RouteNode.getEndTileYCoordinate() and
        // RouteNode.getSLRIndex() require this
        childRnode.setPrev(rnode);

        float newPartialPathCost = rnode.getUpstreamPathCost();
        newPartialPathCost += state.rnodeCostWeight * getNodeCost(childRnode, connection, countSourceUses, sharingFactor,
                state.shareWeight);
        newPartialPathCost += state.rnodeWLWeight * 0.5f * childRnode.getHalfTileWirelength() / sharingFactor;
        // A target is one of the connection's sinks or a marked driver of them (see setFinishCosts())
        final boolean childIsTargetSink = childRnode.isTarget() && isValidSink(connection, childRnode);
        if (config.isTimingDriven()) {
            newPartialPathCost += state.dlyWeight * getHopDelay(rnode, childRnode);
            if (childIsTargetSink) {
                // With LUT pin swapping, each candidate LUT input pin has its own logic delay through the LUT (and
                // its own sink pin delay)
                newPartialPathCost += state.dlyWeight * routingGraph.getTargetExcessLogicDelay(state, childRnode);
            }
        }

        if (state.driversMarked && childRnode.isTarget() && !rnode.isTarget() && !childIsTargetSink) {
            // A marked driver of the sinks (see setFinishCosts()): its lower bound is that which its cheapest own sink
            // would be given on being pushed from it, less that of the connection's cheapest sink (the same for every
            // driver, so only shifting the drivers relative to all other nodes, whose lower bounds charge no sink; see
            // getDriverFinishCost()), which is exact unless that sink is pushed by another driver before this one is
            // popped (see finishAtSinkDriver())
            // Its push cost from its parent is no less than the cheapest driver's that setFinishCosts() priced
            // (sinkHalfTileCost, from which every other node's charges at the sink's half tile and drvExcess derive)
            assert(newPartialPathCost - rnode.getUpstreamPathCost() >=
                    state.sinkHalfTileCost - 1e-4f * Math.max(1f, newPartialPathCost));
            push(state, childRnode, newPartialPathCost, newPartialPathCost + getDriverFinishCost(state, childRnode));
            return;
        }

        int childX = childRnode.getEndTileXCoordinate();
        int childY = childRnode.getEndTileYCoordinate();
        RouteNode sinkRnode = connection.getSinkRnode();
        // Sinks begin where they end (in X), other than Versal CTRL pins in CLE_BC_CORE/SLL tiles and SLL inputs,
        // whose end is the INT tile column that they serve (see RouteNodeInfo.get()), and the non-local nodes that
        // PartialDFXRouter makes sinks (the begin of a locked path to the true sink), which may be horizontal wires
        int sinkX = sinkRnode.getEndTileXCoordinate();
        assert(sinkX == sinkRnode.getBeginTileXCoordinate() ||
                sinkRnode.getIntentCode() == IntentCode.NODE_CLE_CTRL || routingGraph.isOnBothSides(sinkRnode) ||
                sinkRnode.getType() == RouteNodeType.EXCLUSIVE_SINK_NON_LOCAL);
        int sinkY = sinkRnode.getBeginTileYCoordinate();
        int deltaX = Math.abs(childX - sinkX);
        // Horizontal distance is measured in half tiles (each INT tile has a west and an east half) so that
        // nodes arriving at the opposite side of an INT tile to the sink are estimated to be further away
        int childHalfX = childRnode.getEndHalfTileXCoordinate();
        int sinkHalfX = sinkRnode.getEndHalfTileXCoordinate();
        RouteNodeType childType = childRnode.getType();
        if (childType == RouteNodeType.NON_LOCAL_INHERIT_PREV_SIDE) {
            // Nodes that serve both sides of where they end are considered to be on the side that the path arrived
            // from, so that moving onto them neither gains nor loses distance to the sink in X (only a subsequent
            // move to a sided node does). Record that side on the node itself so that its own children can read it
            // directly (rnode, if also such a node, had its side recorded when it was pushed)
            childRnode.setInheritedSide(rnode);
            childHalfX = childRnode.getEndHalfTileXCoordinate();
        } else {
            childHalfX = getNearerEndHalfTileXCoordinate(connection, childRnode);
        }
        int deltaHalfX = getDeltaHalfX(sinkRnode, childHalfX, sinkHalfX);
        int deltaY = Math.abs(childY - sinkY);
        // For a connection that must still cross SLRs: how many super long lines it must still take (each crossing one
        // SLR boundary, a whole SUPER_LONG_LINE_LENGTH_IN_TILES rows towards the sink), and, if this node is on the
        // sending side of a chain of nodes leading to one towards the sink and is given the crossing discount, the
        // half-tile X coordinate of the column from which that is taken (else -1)
        int deltaSLR = 0;
        int sendingHalfX = -1;
        // If so, the row from which that super long line is taken (see RouteNodeGraph.getSendingSLLRow())
        int sendingY = -1;
        if (connection.isCrossSLR()) {
            deltaSLR = Math.abs(sinkRnode.getSLRIndex(routingGraph) - childRnode.getSLRIndex(routingGraph));
            // A node leading to a super long line in the other direction is only accessible as a LOCAL node near the
            // sink (see RouteNodeGraph.isAccessible()): Y +/- 1 from it, or (on Versal) in its SLR, e.g. an INODE in an
            // INT tile beside a CTRL sink
            assert(!childRnode.getType().isLocalLeadingToSLL() ||
                    (routingGraph.isNorthboundSLLRow(childRnode.getTile().getTileYCoordinate())
                            ? connection.isCrossSLRnorth() : connection.isCrossSLRsouth()) ||
                    (deltaX == 0 && deltaY <= 1) ||
                    (routingGraph.isVersal && deltaSLR == 0));

            if (deltaSLR != 0) {
                if (isDiscountedSendingChainNode(childRnode, connection)) {
                    // Where the super long line is taken from: on UltraScale/UltraScale+, the west half of the node's
                    // INT tile column (see RouteNodeGraph.populateLagunaLookups()); on Versal, the east half of the INT
                    // tile to the west of its SLL tile column, where an SLL input ends (see RouteNodeInfo.get()) and
                    // next to which a BNODE in an SLL tile ends (on either side, at the INT tile whose INODEs it also
                    // drives), as do the INODEs and PINBOUNCEs that lead to it (on the side of their INT tile that the
                    // SLL tile is beside)
                    sendingHalfX = getLowerOfTwoHalves(childRnode.getEndHalfTileXCoordinate());
                    if (!routingGraph.isVersal && routingGraph.nextCrossingHalfColumn[sendingHalfX] != sendingHalfX) {
                        // An SDQ node of the INT tile on the other side of the Laguna column, from whose single into
                        // the next INT tile its super long line is taken (see
                        // RouteNodeGraph.populateNeighbourLagunaLookups())
                        assert(routingGraph.nextCrossingHalfColumn[sendingHalfX] == sendingHalfX + 2);
                        sendingHalfX += 2;
                    }
                    assert(!routingGraph.isVersal || childRnode.getIntentCode() != IntentCode.NODE_CLE_BNODE ||
                            (sendingHalfX == 2 * RouteNodeInfo.getWestIntTileXCoordinate(childRnode.getTile()) + 1 &&
                             childY == childRnode.getTile().getTileYCoordinate()));
                    sendingY = routingGraph.getSendingSLLRow(childRnode);
                }
                // The rows that wires other than super long lines must still cover: those on this side of the super
                // long lines, and from where the last lands to the sink (when the sink is less than their length away
                // in Y, the super long line overshoots it and they must come back)
                deltaY = Math.abs(deltaY - deltaSLR * routingGraph.SUPER_LONG_LINE_LENGTH_IN_TILES);

                if (routingGraph.nextCrossingHalfColumn != null) {
                    // Account for any detours that must be taken to get to the closest column from which super long
                    // lines can cross SLRs (a Laguna column on UltraScale/UltraScale+, an SLL column on Versal) and
                    // from there onto the sink.
                    // All distances are in half tiles (see RouteNodeGraph.nextCrossingHalfColumn).
                    int nextColumn = routingGraph.nextCrossingHalfColumn[childHalfX];
                    int prevColumn = routingGraph.prevCrossingHalfColumn[childHalfX];
                    if (nextColumn == prevColumn) {
                        // On top of the column
                    } else {
                        assert(rnode.getType() != RouteNodeType.SUPER_LONG_LINE);

                        final int deltaHalfXToNextColumn;
                        final int deltaHalfXToPrevColumn;
                        final int deltaHalfXToAndFromNextColumn;
                        final int deltaHalfXToAndFromPrevColumn;
                        if (nextColumn == Integer.MAX_VALUE || (nextColumn >> 1) >= connection.getXMaxBB()) {
                            deltaHalfXToNextColumn = Integer.MAX_VALUE;
                            deltaHalfXToAndFromNextColumn = Integer.MAX_VALUE;
                        } else {
                            deltaHalfXToNextColumn = nextColumn - childHalfX;
                            deltaHalfXToAndFromNextColumn = deltaHalfXToNextColumn + Math.abs(sinkHalfX - nextColumn);
                        }
                        if (prevColumn == Integer.MIN_VALUE || (prevColumn >> 1) <= connection.getXMinBB()) {
                            deltaHalfXToPrevColumn = Integer.MAX_VALUE;
                            deltaHalfXToAndFromPrevColumn = Integer.MAX_VALUE;
                        } else {
                            deltaHalfXToPrevColumn = childHalfX - prevColumn;
                            deltaHalfXToAndFromPrevColumn = deltaHalfXToPrevColumn + Math.abs(sinkHalfX - prevColumn);
                        }
                        final int maxDetourHalfX = 2 * maxDetourToSnapBackToPrevLagunaColumn;
                        if (deltaHalfXToNextColumn == deltaHalfXToPrevColumn) {
                            // Equidistant from both columns, prefer the one closer when considering to/from the sink
                            deltaHalfX = Math.min(deltaHalfXToAndFromNextColumn, deltaHalfXToAndFromPrevColumn);
                        } else if (deltaHalfXToNextColumn < deltaHalfXToPrevColumn &&
                                deltaHalfXToAndFromNextColumn <= deltaHalfXToAndFromPrevColumn + maxDetourHalfX) {
                            // Closer to the next column and not detouring more than 4 tiles extra to/from using the prev column
                            assert(deltaHalfX <= deltaHalfXToAndFromNextColumn);
                            deltaHalfX = deltaHalfXToAndFromNextColumn;
                        } else if (deltaHalfXToPrevColumn < deltaHalfXToNextColumn &&
                                deltaHalfXToAndFromPrevColumn <= deltaHalfXToAndFromNextColumn + maxDetourHalfX) {
                            // Closer to the next column and not detouring more than 4 tiles extra to/from using the prev column
                            assert(deltaHalfX <= deltaHalfXToAndFromPrevColumn);
                            deltaHalfX = deltaHalfXToAndFromPrevColumn;
                        } else {
                            // Pretty much same distance to/from both columns; prefer the closer to column
                            deltaHalfX = (deltaHalfXToNextColumn < deltaHalfXToPrevColumn) ? deltaHalfXToAndFromNextColumn
                                                                                           : deltaHalfXToAndFromPrevColumn;
                        }
                    }
                    assert(deltaHalfX >= 0 && deltaHalfX < Integer.MAX_VALUE);
                }
            }
        }

        // Each super long line still to be taken (other than the one whose discounted sending chain this node is on) is
        // charged at its span, at the estimate's rate per row
        final int sllLength = routingGraph.SUPER_LONG_LINE_LENGTH_IN_TILES;
        // If the drivers of the sinks are marked (see setFinishCosts()), a node other than a target is charged the
        // congestion excess of the cheapest driver (marked drivers are priced above); a sink nothing.
        // Note: an unmarked driver (one of an alternate-sink connection, see setFinishCosts()) is charged it too, even
        // though its own cost is already in its path cost, so that its lower bound can be higher than it need be. Not
        // charging it would need those drivers to be told apart here, on every push; with LUT pin swapping, the excess
        // was found to be non-zero on none of their pushes on one benchmark and 0.5% on another, with no difference in
        // wirelength, so that is not done
        final float finishCost = (state.driversMarked && !childRnode.isTarget()) ? state.drvExcess : 0;
        final boolean wire = RouteNode.isSingleDoubleQuadLong(childRnode.getIntentCode());
        float newTotalPathCost;
        if (sendingHalfX < 0) {
            newTotalPathCost = getLowerBound(state, newPartialPathCost, deltaHalfX, deltaY + deltaSLR * sllLength,
                    deltaSLR, sharingFactor, finishCost, wire);
            if (!wire && deltaSLR == 0 && deltaHalfX == 0 && deltaY == 0 && !childRnode.isINode() &&
                    !childRnode.isTarget()) {
                // At the sink's half tile, where the estimate is zero, a node other than an INODE (e.g. a bounce or GNODE)
                // must still take an INODE if only INODEs drive the sink: charge it uncongested. A non-local one must
                // take one more node: an SDQ node one of the singles, doubles, quads and longs that it drives, before
                // the INODE; a site output (e.g. a CLE output, which can drive INODEs directly) the sink itself, after
                // it, whose cost (at least LOCAL_BASE_COST) is in no lower bound of a node other than a target. Charge
                // that too, at LOCAL_BASE_COST. (Singles, doubles, quads and longs already carry DEPTH_FIRST_BIAS,
                // which is more than an INODE.)
                // On a marked connection, the exact cost of the cheapest driver instead, without the excess
                newTotalPathCost += state.sinkHalfTileCost;
                if (state.driversMarked) {
                    newTotalPathCost -= finishCost;
                }
                if (state.sinkINodeCost > 0 && !childRnode.getType().isAnyLocal()) {
                    newTotalPathCost += state.rnodeCostWeight * RouteNode.LOCAL_BASE_COST;
                }
            }
            if (deltaSLR == 0 && countSourceUses == 0 && !childRnode.isTarget()) {
                final int[] entry = routingGraph.getSdqLookahead(childRnode);
                if (entry != null) {
                    // An SDQ node that the net does not use: keyed by the floor of what its child wires' lower bounds
                    // can be (see getSdqLookaheadFloor()) in place of its own lower bound above, since every route
                    // through it takes one of them. Each of those includes finishCost and DEPTH_FIRST_BIAS, as the
                    // child wire's own lower bound will on being pushed, so that the floor already includes finishCost
                    // (and none of the sink's half-tile charges above, which no child wire bears). One that the net
                    // already uses keeps its own lower bound: its child wires may be shared, by an unknown number of
                    // the net's connections, and so cost less than the table can tell.
                    // Note: the net may use a child wire even through an SDQ node that it does not use, having reached
                    // it from another of the wire's SDQ-node drivers (each has several), and the floor is then above
                    // that child wire's lower bound (see getSdqLookaheadChildFloor()). Finding such a child wire would
                    // take a lookup of each child wire's rnode on every push, which was measured to cost about 9% of
                    // routing time for no measurable difference in routing; so it is not looked for
                    final float floor = getSdqLookaheadFloor(state, childRnode, entry, newPartialPathCost);
                    // (Every term that a floor adds to the path cost is at least 0)
                    assert(floor >= newPartialPathCost);
                    if (floor < Float.POSITIVE_INFINITY) {
                        newTotalPathCost = floor;
                    }
                }
            }
        } else if (isDiscountedSendingChainNode(rnode, connection) &&
                (!routingGraph.isVersal ||
                 getSendingChainLocalsCharged(childRnode) < getSendingChainLocalsCharged(rnode))) {
            // Following a discounted node along its sending chain: inherit its lower bound, less the tie-break, so that
            // the lower bound falls slightly along the chain and it is followed depth-first. (The whole sending chain
            // was charged at its uncongested cost on entering it, which this node's path cost claws back.) Not when
            // going back to the start of a chain: on Versal, from a BNODE in an SLL tile to an INODE that it drives,
            // which enters that INODE's chain afresh (below)
            newTotalPathCost = rnode.getLowerBoundTotalPathCost() - state.rnodeCostWeight * RouteNode.SLL_CHAIN_TIE_BREAK;
        } else {
            // Entering a sending chain, with the discount: the chain and its super long line are charged at their true
            // cost, and it is no longer the estimate that takes the node to the crossing column but the chain, so
            // estimate from where its super long line lands: on UltraScale/UltraScale+, the west half of the same INT
            // tile column (see RouteNodeGraph.populateLagunaLookups()); on Versal, either side of the same SLL tile
            // column, whichever is nearer to the sink (as for an SLL itself, above). Both are divided by the sharing
            // factor, as for any other node, so that a chain that this net already uses (whose nodes, super long line
            // included, its path cost will charge divided by theirs) is not overestimated
            int landHalfX = sendingHalfX;
            if (routingGraph.isVersal) {
                landHalfX = Math.max(landHalfX, Math.min(landHalfX + 1, sinkHalfX));
            }
            // The rows from where it lands to the sink, as for deltaY above but from the row that it is taken from
            final int landDeltaY = Math.abs(Math.abs(sendingY - sinkY) - deltaSLR * sllLength);
            // From the landing node, a route mostly goes on through a single, double, quad or long, each of which is
            // given DEPTH_FIRST_BIAS in its lower bound (as is an UltraScale/UltraScale+ landing SDQ node itself, by
            // SDQ lookahead, in the sink's SLR): charge it here too (as for a wire), so that the other chains of the
            // same node (which inherit this lower bound) are not all followed to their landing before the first one's
            // landing is expanded.
            // Note: a route to a sink in or beside the landing's INT tile may take none (on UltraScale/UltraScale+,
            // RXD* also drives INODEs; on Versal, the landing [A-H]Q* also drives BNODEs, which drive INODEs; nor
            // does one to a Versal sink on the receiving chain), for which this lower bound is then above the true
            // cost by up to DEPTH_FIRST_BIAS
            float chainPathCost = newPartialPathCost +
                    getSendingChainCost(state, childRnode, sendingHalfX, sendingY) / sharingFactor;
            if (config.isTimingDriven()) {
                // The delay of the super long line, as the estimate charged it before the chain was entered (see
                // addEstimate()), which is no more than that of its SLR crossing; not divided by the sharing factor,
                // as delay never is
                chainPathCost += state.dlyWeight * sllDelayPs;
            }
            newTotalPathCost = getLowerBound(state, chainPathCost,
                    getDeltaHalfX(sinkRnode, landHalfX, sinkHalfX), landDeltaY + (deltaSLR - 1) * sllLength,
                    deltaSLR - 1, sharingFactor, finishCost, true);
        }
        // A discounted node's lower bound is lower than if it were charged as not being on a chain (at the span
        // estimate), which it must be for the discount to be one (to within rounding: when timing-driven, both charge
        // the super long line's delay, added in a different order)
        assert(sendingHalfX < 0 || newTotalPathCost <= getLowerBound(state, newPartialPathCost, deltaHalfX,
                deltaY + deltaSLR * sllLength, deltaSLR, sharingFactor, finishCost, wire) * (1 + 1e-6f));

        if (state.driversMarked && childRnode.isTarget() && !rnode.isTarget()) {
            // A sink pushed from an unmarked driver (see setFinishCosts()): shifted as the marked drivers are (see
            // getDriverFinishCost())
            assert(isValidSink(connection, childRnode));
            newTotalPathCost -= state.minSinkCost;
        }

        push(state, childRnode, newPartialPathCost, newTotalPathCost);
    }

    /**
     * Sets up SDQ lookahead (see getSdqLookaheadFloor()) for a connection about to be routed, once its weights are
     * set: what its floors need of it (see ConnectionState.laSinkHalfX and those after it).
     * @param state State from the connection that is about to be routed.
     */
    private void prepareSdqLookahead(ConnectionState state) {
        final Connection connection = state.connection;
        final RouteNode sinkRnode = connection.getSinkRnode();
        state.laSinkHalfX = sinkRnode.getEndHalfTileXCoordinate();
        state.laSinkY = sinkRnode.getBeginTileYCoordinate();
        state.laSinkSLR = connection.isCrossSLR() ? sinkRnode.getSLRIndex(routingGraph) : -1;
        // The order of sdqLookaheadOrders holds only for the weights that it was built for (criticality 0, the
        // connection weight being 1), and for a distance that is symmetric (not to a Versal SLL input sink); and not
        // where getSdqLookaheadChildBound() would divide by zero for the bias cost (see getBiasCost())
        state.laOrdered = sdqLookaheadOrders != null && state.rnodeCostWeight == 1 &&
                sinkRnode.getType() != RouteNodeType.EXCLUSIVE_SINK_SLL_INPUT &&
                connection.getNetWrapper().getDoubleHpwl() > 0;
    }

    /**
     * Builds {@link #sdqLookaheadOrders} from RouteNodeGraph.sdqLookahead, for the weights of a connection of
     * criticality 0 (see routeIndirectConnection()), unless timing-driven (when a connection's weights depend on its
     * criticality).
     */
    private void buildSdqLookaheadOrders() {
        final int[][] table = routingGraph.sdqLookahead;
        if (table == null || config.isTimingDriven()) {
            return;
        }
        final int fields = RouteNodeGraph.SDQ_LOOKAHEAD_FIELDS;
        // A connection of criticality 0's rnodeWLWeight and estWlWeight (its rnodeCostWeight being 1)
        final float rnodeWLWeight = oneMinusWlWeight;
        final float estWlWeight = wlWeight;
        int[][] orders = new int[2 * table.length][];
        for (int w = 0; w < table.length; w++) {
            final int[] entry = table[w];
            if (entry == null) {
                continue;
            }
            final int n = entry.length / fields;
            if (n > SDQ_LOOKAHEAD_ORDER_MAX_CHILDREN) {
                continue;
            }
            for (int side = 0; side < 2; side++) {
                int[] rx = new int[n];
                int[] ry = new int[n];
                float[] k = new float[n];
                int minRx = Integer.MAX_VALUE;
                int maxRx = Integer.MIN_VALUE;
                int minRy = Integer.MAX_VALUE;
                int maxRy = Integer.MIN_VALUE;
                for (int c = 0, i = 0; c < n; c++, i += fields) {
                    // Where it ends, as getSdqLookaheadChildFloor() takes it
                    rx[c] = (entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_INHERIT_SIDE] != 0)
                            ? ((entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_END_HALF_X] & ~1) | side)
                            : entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_END_HALF_X];
                    ry[c] = entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_END_Y];
                    // As getSdqLookaheadChildBound(), less the bias cost (as its capacity is 1, an unused node's
                    // present congestion cost is always RouteNode.initialPresentCongestionCost)
                    final float nodeCost = Float.intBitsToFloat(entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_BASE_COST]) *
                            RouteNode.initialHistoricalCongestionCost * RouteNode.initialPresentCongestionCost;
                    k[c] = nodeCost + rnodeWLWeight * 0.5f * entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_WIRELENGTH];
                    minRx = Math.min(minRx, rx[c]);
                    maxRx = Math.max(maxRx, rx[c]);
                    minRy = Math.min(minRy, ry[c]);
                    maxRy = Math.max(maxRy, ry[c]);
                }
                final int width = maxRx - minRx + 1;
                final int height = maxRy - minRy + 1;
                final int cells = SDQ_LOOKAHEAD_ORDER_HEADER + SDQ_LOOKAHEAD_ORDER_FIELDS * n;
                int[] data = new int[cells + width * height];
                data[0] = n;
                data[1] = minRx;
                data[2] = width;
                data[3] = minRy;
                data[4] = height;
                for (int c = 0; c < n; c++) {
                    final int d = SDQ_LOOKAHEAD_ORDER_HEADER + SDQ_LOOKAHEAD_ORDER_FIELDS * c;
                    data[d] = rx[c];
                    data[d + 1] = ry[c];
                    data[d + 2] = Float.floatToIntBits(k[c]);
                    data[d + 3] = c * fields;
                }
                float[] t = new float[n];
                int[] order = new int[n];
                for (int v = minRy; v <= maxRy; v++) {
                    for (int u = minRx; u <= maxRx; u++) {
                        // Insertion sort by partial price plus the estimate (ties in listed order)
                        for (int c = 0; c < n; c++) {
                            final float price = k[c] + estWlWeight * (0.5f * Math.abs(rx[c] - u) +
                                    Math.abs(ry[c] - v));
                            int j = c;
                            while (j > 0 && t[j - 1] > price) {
                                t[j] = t[j - 1];
                                order[j] = order[j - 1];
                                j--;
                            }
                            t[j] = price;
                            order[j] = c;
                        }
                        int cell = 0;
                        for (int j = 0; j < n; j++) {
                            cell |= order[j] << (4 * j);
                        }
                        data[cells + (v - minRy) * width + (u - minRx)] = cell;
                    }
                }
                orders[2 * w + side] = data;
            }
        }
        sdqLookaheadOrders = orders;
    }

    /**
     * Gets what every child wire of an SDQ node is charged on being pushed, other than its path cost, its estimate and
     * DEPTH_FIRST_BIAS: finishCost (see evaluateCostAndPush()). A child wire of an SDQ node is never a target on a
     * connection whose drivers are marked (only INODEs, GNODEs, BNODEs and CNODEs are), so it is always charged
     * finishCost there, and is never shifted by minSinkCost as a sink pushed from an unmarked driver is.
     * @param state State from the connection that is being routed.
     * @return That cost.
     */
    private static float getSdqLookaheadChildFinishCost(ConnectionState state) {
        return state.driversMarked ? state.drvExcess : 0;
    }

    /**
     * Gets the floor of an SDQ node as getSdqLookaheadFloorOfEach() would, from
     * {@link #sdqLookaheadOrders}: the child wires are visited in increasing order of their partial price plus the
     * estimate (which leave out the bias cost, finishCost and DEPTH_FIRST_BIAS, all at least 0, and so are no more than
     * their exact prices), each visited priced exactly (see getSdqLookaheadChildBound()), until that order's price
     * cannot lower the floor so far: usually after the first, rather than pricing all of them.
     * @param state State from the connection that is being routed (for which ConnectionState.laOrdered holds).
     * @param sdqRnode The SDQ node being pushed.
     * @param entry Its entry in RouteNodeGraph.sdqLookahead.
     * @param data Its array of {@link #sdqLookaheadOrders}.
     * @param upstreamPathCost Its path cost.
     * @return That floor, or positive infinity if every child wire is skipped.
     */
    private float getSdqLookaheadOrderedFloor(ConnectionState state, RouteNode sdqRnode, int[] entry, int[] data,
                                              float upstreamPathCost) {
        assert(state.laOrdered);
        final Tile tile = sdqRnode.getTile();
        final int x2 = 2 * tile.getTileXCoordinate();
        final int y = tile.getTileYCoordinate();
        final int u = state.laSinkHalfX - x2;
        final int v = state.laSinkY - y;
        final int n = data[0];
        assert(n <= SDQ_LOOKAHEAD_ORDER_MAX_CHILDREN && n * RouteNodeGraph.SDQ_LOOKAHEAD_FIELDS == entry.length);
        final int width = data[2];
        final int height = data[4];
        // Beyond the range of where the child wires end, their order no longer changes
        int cu = u - data[1];
        cu = (cu < 0) ? 0 : (cu >= width ? width - 1 : cu);
        int cv = v - data[3];
        cv = (cv < 0) ? 0 : (cv >= height ? height - 1 : cv);
        int cell = data[SDQ_LOOKAHEAD_ORDER_HEADER + SDQ_LOOKAHEAD_ORDER_FIELDS * n + cv * width + cu];
        final float estWlWeight = state.estWlWeight;
        float floor = Float.POSITIVE_INFINITY;
        for (int k = 0; k < n; k++, cell >>>= 4) {
            final int c = SDQ_LOOKAHEAD_ORDER_HEADER + SDQ_LOOKAHEAD_ORDER_FIELDS * (cell & 15);
            final int rx = data[c];
            final int ry = data[c + 1];
            final int deltaHalfX = Math.abs(rx - u);
            final int deltaY = Math.abs(ry - v);
            final float bound = upstreamPathCost + (Float.intBitsToFloat(data[c + 2]) +
                    estWlWeight * (0.5f * deltaHalfX + deltaY));
            if (bound - SDQ_LOOKAHEAD_ORDER_MARGIN * bound >= floor) {
                break;
            }
            final int endHalfX = x2 + rx;
            final int endY = y + ry;
            if (isSdqLookaheadChildOutside(state, endHalfX, endY)) {
                continue;
            }
            final int i = data[c + 3];
            final float price = getSdqLookaheadChildBound(state, upstreamPathCost, endHalfX, endY,
                    entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_WIRELENGTH],
                    Float.intBitsToFloat(entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_BASE_COST]));
            floor = Math.min(floor, price);
        }
        return floor;
    }

    /**
     * Checks if a child wire of an SDQ node is skipped by SDQ lookahead, as the search could not take it: where it ends
     * is outside the device, the sink's SLR (for a connection that crosses SLRs, of which none is left to cross) or
     * the connection's bounding box.
     * @param state State from the connection that is being routed.
     * @param endHalfX Half-tile X coordinate of where the child wire ends.
     * @param endY Y coordinate of the INT tile where it ends.
     * @return True if so.
     */
    private boolean isSdqLookaheadChildOutside(ConnectionState state, int endHalfX, int endY) {
        final Connection connection = state.connection;
        final int endX = endHalfX >> 1;
        return endY < 0 || endY >= routingGraph.intYToSLRIndex.length ||
                (state.laSinkSLR >= 0 && routingGraph.intYToSLRIndex[endY] != state.laSinkSLR) ||
                (config.isUseBoundingBox() && !(endX > connection.getXMinBB() && endX < connection.getXMaxBB() &&
                        endY > connection.getYMinBB() && endY < connection.getYMaxBB()));
    }

    /**
     * SDQ lookahead: gets the floor of an SDQ node (one listed in RouteNodeGraph.sdqLookahead) that the net does not
     * use, being pushed by a connection with no SLR left to cross, which evaluateCostAndPush() keys it by in place of
     * its own lower bound (but not its path cost). An SDQ node drives only singles, doubles, quads and longs, each
     * charged its base cost, wirelength and DEPTH_FIRST_BIAS on being pushed, which its own lower bound does not
     * foresee, so that the search would otherwise pop many SDQ nodes that lead nowhere cheap. The floor is the least
     * that the lower bound that evaluateCostAndPush() gives any of its child wires can be, from the table alone (see
     * getSdqLookaheadChildFloor()). When popped, the SDQ node is expanded as any other node.
     * @param state State from the connection that is being routed.
     * @param sdqRnode The SDQ node being pushed (its prev pointer and, if needed, inherited side already set).
     * @param entry Its entry in RouteNodeGraph.sdqLookahead.
     * @param upstreamPathCost Its path cost.
     * @return That floor, or positive infinity if every child wire is skipped (when it keeps its own lower bound).
     */
    private float getSdqLookaheadFloor(ConnectionState state, RouteNode sdqRnode, int[] entry, float upstreamPathCost) {
        if (state.laOrdered) {
            final int[] data = sdqLookaheadOrders[2 * sdqRnode.getWireIndex() +
                    (sdqRnode.getEndHalfTileXCoordinate() & 1)];
            if (data != null) {
                return getSdqLookaheadOrderedFloor(state, sdqRnode, entry, data, upstreamPathCost);
            }
        }
        return getSdqLookaheadFloorOfEach(state, sdqRnode, entry, upstreamPathCost);
    }

    /**
     * Gets the floor of an SDQ node that the net does not use (see getSdqLookaheadFloor()) by pricing each of its child
     * wires (see getSdqLookaheadChildFloor()).
     * @param state State from the connection that is being routed.
     * @param sdqRnode The SDQ node being pushed (its prev pointer and, if needed, inherited side already set).
     * @param entry Its entry in RouteNodeGraph.sdqLookahead.
     * @param upstreamPathCost Its path cost.
     * @return That floor, or positive infinity if every child wire is skipped (when it keeps its own lower bound).
     */
    private float getSdqLookaheadFloorOfEach(ConnectionState state, RouteNode sdqRnode, int[] entry,
                                             float upstreamPathCost) {
        final Tile tile = sdqRnode.getTile();
        final int x = tile.getTileXCoordinate();
        final int y = tile.getTileYCoordinate();
        final int sideBit = sdqRnode.getEndHalfTileXCoordinate() & 1;
        float floor = Float.POSITIVE_INFINITY;
        for (int i = 0; i < entry.length; i += RouteNodeGraph.SDQ_LOOKAHEAD_FIELDS) {
            floor = Math.min(floor, getSdqLookaheadChildFloor(state, entry, i, x, y, sideBit, upstreamPathCost));
        }
        return floor;
    }

    /**
     * Gets the floor of a child wire of an SDQ node that the net does not use (taking its sharing factor to be 1): the
     * least that the lower bound that evaluateCostAndPush() gives it can be, whether or not it exists yet as an rnode,
     * from its entry in RouteNodeGraph.sdqLookahead alone (see getSdqLookaheadChildBound()). A target child wire is
     * priced as any other.
     * Note: this is not a floor where the net already uses the child wire, reached through another of its SDQ-node
     * drivers (e.g. on xcvu3p, EE4_E_BEG0 is driven by INT_NODE_SDQ_0_INT_OUT1, _11_INT_OUT1, _33_INT_OUT0 and
     * _44_INT_OUT0), where pushing it from this SDQ node would divide its cost by its sharing factor. Measured on
     * vtr_mcml (FPGA'24 contest harness, non-timing-driven), 0.8% of the pushes of SDQ nodes keyed by a floor for nets
     * of more than one connection had such a child wire, and in 86% of those the floor was above that child wire's
     * lower bound (as was the SDQ node's own lower bound, in 65%). Nor is it one where the INT tile is not like the one
     * measured (see RouteNodeGraph.sdqLookahead).
     * @param state State from the connection that is being routed.
     * @param entry The SDQ node's entry in RouteNodeGraph.sdqLookahead.
     * @param i Index in that entry of the child wire's fields.
     * @param x The SDQ node's INT tile X coordinate.
     * @param y The SDQ node's INT tile Y coordinate.
     * @param sideBit The low bit of the SDQ node's half-tile X coordinate (its side, which a child wire of type
     * NON_LOCAL_INHERIT_PREV_SIDE takes).
     * @param upstreamPathCost The SDQ node's path cost.
     * @return That floor, or positive infinity if it is skipped (see isSdqLookaheadChildOutside()).
     */
    private float getSdqLookaheadChildFloor(ConnectionState state, int[] entry, int i, int x, int y, int sideBit,
                                            float upstreamPathCost) {
        // Where it ends, as evaluateCostAndPush() takes it: on the SDQ node's side if it inherits it, else (as
        // getNearerEndHalfTileXCoordinate() gives for a single, double, quad or long, which is never a LOCAL node nor
        // a Versal SLL input, output or data) where it ends
        int endHalfX = 2 * x + entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_END_HALF_X];
        if (entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_INHERIT_SIDE] != 0) {
            endHalfX = (endHalfX & ~1) | sideBit;
        }
        final int endY = y + entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_END_Y];
        if (isSdqLookaheadChildOutside(state, endHalfX, endY)) {
            return Float.POSITIVE_INFINITY;
        }
        return getSdqLookaheadChildBound(state, upstreamPathCost, endHalfX, endY,
                entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_WIRELENGTH],
                Float.intBitsToFloat(entry[i + RouteNodeGraph.SDQ_LOOKAHEAD_BASE_COST]));
    }

    /**
     * Gets the least lower bound that evaluateCostAndPush() can give a child wire of an SDQ node that is not used by
     * the net (sharing factor 1), from its entry in RouteNodeGraph.sdqLookahead, with the same arithmetic, so that the
     * floor of an SDQ node is no more than the lower bound of such a child wire (rounding included). That is the SDQ
     * node's path cost plus the child wire's node cost as getNodeCost() gives it (its historical and present
     * congestion costs, and the multiplier of an overused node, taken at their least, 1), its wirelength cost and, if
     * timing-driven, its delay cost, taken as 0 (it is at least 0, see getHopDelay(), and each term is added to the
     * path cost in turn, so that leaving one out cannot raise the sum, rounding included); plus the estimate from
     * where it ends (see addEstimate(), which includes the delay estimate if timing-driven); plus finishCost (see
     * getSdqLookaheadChildFinishCost()) and DEPTH_FIRST_BIAS. Used both when timing-driven and when not.
     * @param state State from the connection that is being routed.
     * @param upstreamPathCost The SDQ node's path cost.
     * @param endHalfX Half-tile X coordinate of where the child wire ends.
     * @param endY Y coordinate of the INT tile where it ends.
     * @param halfTileWirelength Its wirelength, in half tiles.
     * @param baseCost Its base cost.
     * @return That lower bound.
     */
    private float getSdqLookaheadChildBound(ConnectionState state, float upstreamPathCost, int endHalfX, int endY,
                                            int halfTileWirelength, float baseCost) {
        final Connection connection = state.connection;
        final float sharingFactor = 1;
        float partialPathCost = upstreamPathCost;
        // As getNodeCost() for a node with no users and historical congestion cost
        // RouteNode.initialHistoricalCongestionCost
        final float presentCongestionCost = routingGraph.getPresentCongestionCost(0);
        float biasCost = getBiasCost(connection.getNetWrapper(), baseCost, endHalfX >> 1, endY);
        float nodeCost = baseCost * RouteNode.initialHistoricalCongestionCost * presentCongestionCost / sharingFactor;
        partialPathCost += state.rnodeCostWeight * (nodeCost + Math.min(biasCost, nodeCost / 2));
        partialPathCost += state.rnodeWLWeight * 0.5f * halfTileWirelength / sharingFactor;
        // (Here evaluateCostAndPush() adds the delay cost if timing-driven, taken as 0)
        final RouteNode sinkRnode = connection.getSinkRnode();
        final int deltaHalfX = getDeltaHalfX(sinkRnode, endHalfX, sinkRnode.getEndHalfTileXCoordinate());
        final int deltaY = Math.abs(endY - sinkRnode.getBeginTileYCoordinate());
        // As evaluateCostAndPush() for a single, double, quad or long in the sink's SLR, not on a sending chain
        return getLowerBound(state, partialPathCost, deltaHalfX, deltaY, sharingFactor,
                getSdqLookaheadChildFinishCost(state), true);
    }

    /**
     * Checks if a node, outside the sink's SLR, is given the crossing discount (see evaluateCostAndPush()): it is on
     * the sending side of a chain (LOCAL_LEADING_TO_SLL, or NON_LOCAL_LEADING_TO_SLL that leads towards the sink), and
     * this net would not overuse it. Only that node is checked, so a node further along a chain may be discounted again
     * after one that is not: it must still overcome that one's congestion (in its path cost), and those further along
     * a congested chain are expected to be overused too. Since occupancy does not change during a search, this also
     * tells whether the parent of a node being pushed was discounted, without that being recorded.
     * @param rnode The node in question.
     * @param connection The connection being routed.
     * @return True if so.
     */
    private boolean isDiscountedSendingChainNode(RouteNode rnode, Connection connection) {
        final RouteNodeType type = rnode.getType();
        if (!type.isLeadingToSLL()) {
            return false;
        }
        final boolean towardsSink = routingGraph.isNorthboundSLLRow(rnode.getEndTileYCoordinate())
                ? connection.isCrossSLRnorth() : connection.isCrossSLRsouth();
        // Only an UltraScale/UltraScale+ SDQ node or intra-tile single (NON_LOCAL_LEADING_TO_SLL), which every
        // connection may use, can lead away from the sink: RouteNodeGraph.isAccessible() (rule (b)) keeps a crossing
        // connection off LOCAL_LEADING_TO_SLL nodes outside the sink's SLR that do
        assert(towardsSink || type == RouteNodeType.NON_LOCAL_LEADING_TO_SLL);
        return towardsSink && !rnode.willOverUse(connection.getNetWrapper());
    }

    /**
     * Gets the lower of the two adjacent half tiles that a node serving both of them is between: on
     * UltraScale/UltraScale+, the west half of its INT tile; on Versal, the east half of the INT tile to the west of
     * the tile column (e.g. SLL, CLE_BC_CORE) that it is in, beside the west half of the INT tile to the east.
     * @param halfX Half-tile X coordinate of the node (either of the two).
     * @return Half-tile X coordinate of the lower of the two.
     */
    private int getLowerOfTwoHalves(int halfX) {
        return routingGraph.isVersal ? ((halfX - 1) & ~1) + 1 : halfX & ~1;
    }

    /**
     * Gets the half tile that a node, other than one of type NON_LOCAL_INHERIT_PREV_SIDE, is considered to end at for
     * a connection: where it ends, unless it serves two adjacent halves for this connection, in which case whichever
     * of them is nearer to the sink. Those are:
     * - INT_NODE_GLOBAL_* (UltraScale/UltraScale+), the [BC]NODEs reserved for CTRL pins and SLL inputs in Versal
     *   CLE_BC_CORE, INTF_* and SLL tiles, at the tile of a CTRL pin or SLL input sink, which they serve on either side
     *   (so that is the sink's half);
     * - Versal SLL inputs, outputs and data (super long lines) of a connection that crosses SLRs, between the east side
     *   of one INT tile and the west side of the next.
     * @param connection The connection being routed.
     * @param rnode The node in question.
     * @return Half-tile X coordinate of that half.
     */
    private int getNearerEndHalfTileXCoordinate(Connection connection, RouteNode rnode) {
        final RouteNode sinkRnode = connection.getSinkRnode();
        final RouteNodeType type = rnode.getType();
        final int halfX = rnode.getEndHalfTileXCoordinate();
        final boolean servesTwoHalves =
                ((type == RouteNodeType.LOCAL_SIDE_DEPENDS_ON_SINK || type == RouteNodeType.LOCAL_RESERVED) &&
                 sinkRnode.getType().isExclusiveSinkCtrlOrSllInput() && rnode.getTile() == sinkRnode.getTile()) ||
                (connection.isCrossSLR() && routingGraph.isOnBothSides(rnode));
        if (!servesTwoHalves) {
            return halfX;
        }
        final int sinkHalfX = sinkRnode.getEndHalfTileXCoordinate();
        final int lowerHalfX = getLowerOfTwoHalves(halfX);
        final int nearerHalfX = Math.max(lowerHalfX, Math.min(lowerHalfX + 1, sinkHalfX));
        assert(rnode.getTile() != sinkRnode.getTile() || nearerHalfX == sinkHalfX);
        return nearerHalfX;
    }

    /**
     * Gets the horizontal distance from a half tile to the sink, in half tiles.
     * @param sinkRnode The sink.
     * @param halfX Half-tile X coordinate (see RouteNode.getEndHalfTileXCoordinate()).
     * @param sinkHalfX Half-tile X coordinate of the sink.
     * @return That distance.
     */
    private int getDeltaHalfX(RouteNode sinkRnode, int halfX, int sinkHalfX) {
        if (sinkRnode.getType() == RouteNodeType.EXCLUSIVE_SINK_SLL_INPUT) {
            // A Versal SLL input sink is between two INT tiles (on both the east side of one, at sinkHalfX, and the
            // west side of the next): measure to whichever is nearer
            assert(routingGraph.isOnBothSides(sinkRnode));
            return (halfX <= sinkHalfX) ? sinkHalfX - halfX : Math.max(0, halfX - sinkHalfX - 1);
        }
        return Math.abs(halfX - sinkHalfX);
    }

    /**
     * Gets the lower bound that evaluateCostAndPush() gives a node from its path cost and where it ends: the estimate
     * still to reach the sink (see addEstimate()), finishCost and, for a single, double, quad or long,
     * DEPTH_FIRST_BIAS, added in that order (so that SDQ lookahead, which prices child wires with this too, gets the
     * same lower bound, rounding included).
     * @param state State from the connection that is being routed.
     * @param partialPathCost The node's path cost (and, on entering a sending chain, the chain's cost).
     * @param deltaHalfX Horizontal distance to the sink, in half tiles.
     * @param deltaY Vertical distance to the sink, in rows.
     * @param sharingFactor Sharing factor of the node.
     * @param finishCost What every node other than a target is charged (see evaluateCostAndPush()).
     * @param wire True if the node is a single, double, quad or long (or stands for the one that will follow it).
     * @return That lower bound.
     */
    private float getLowerBound(ConnectionState state, float partialPathCost, int deltaHalfX, int deltaY,
                                float sharingFactor, float finishCost, boolean wire) {
        return getLowerBound(state, partialPathCost, deltaHalfX, deltaY, 0, sharingFactor, finishCost, wire);
    }

    /**
     * Gets the lower bound that evaluateCostAndPush() gives a node, as
     * {@link #getLowerBound(ConnectionState, float, int, int, float, float, boolean)}, for a node with super long
     * lines still to take (see addEstimate()).
     * @param state State from the connection that is being routed.
     * @param partialPathCost The node's path cost (and, on entering a sending chain, the chain's cost).
     * @param deltaHalfX Horizontal distance to the sink, in half tiles.
     * @param deltaY Vertical distance to the sink, in rows, including the span of each super long line still to take.
     * @param sllsLeft The number of super long lines still to take.
     * @param sharingFactor Sharing factor of the node.
     * @param finishCost What every node other than a target is charged (see evaluateCostAndPush()).
     * @param wire True if the node is a single, double, quad or long (or stands for the one that will follow it).
     * @return That lower bound.
     */
    private float getLowerBound(ConnectionState state, float partialPathCost, int deltaHalfX, int deltaY,
                                int sllsLeft, float sharingFactor, float finishCost, boolean wire) {
        float lowerBound = addEstimate(state, partialPathCost, deltaHalfX, deltaY, sllsLeft, sharingFactor) +
                finishCost;
        if (wire) {
            lowerBound += state.rnodeCostWeight * RouteNode.DEPTH_FIRST_BIAS;
        }
        return lowerBound;
    }

    /**
     * Delay, in ps, of travelling one half tile horizontally and one row vertically, for the delay estimate (see
     * addEstimate()) when timing-driven: by default the least, per tile of its nominal length, of any wire in each
     * axis, which never exceeds a route's (the delay estimator's admissible lookahead delays, see
     * DelayEstimator.getAdmissibleLookaheadDelayPerTileX()); with the anisotropic lookahead (see
     * {@link RouterKnobs#LOOKAHEAD_ANISOTROPIC}), the best route's times the lookahead weight.
     */
    private float delayPerHalfTilePs;
    private float delayPerRowPs;

    /**
     * Gets the delay that the delay estimate charges for each super long line still to be taken (see
     * {@link #sllDelayPs}), once initialized; for tests.
     * @return That delay in ps, NaN if not timing-driven on a device with more than one SLR.
     */
    float getSllDelayPs() {
        return sllDelayPs;
    }

    /**
     * Gets the delay per row of the delay estimate (see {@link #delayPerRowPs}), once initialized; for tests.
     * @return That delay in ps.
     */
    float getDelayPerRowPs() {
        return delayPerRowPs;
    }

    /**
     * Adds the estimate of the cost still to reach the sink to a lower bound.
     * @param state State from the connection that is being routed.
     * @param lowerBound Lower bound so far.
     * @param deltaHalfX Horizontal distance to the sink, in half tiles.
     * @param deltaY Vertical distance to the sink, in rows.
     * @param sharingFactor Sharing factor of the node in question.
     * @return The lower bound with the estimate added.
     */
    private float addEstimate(ConnectionState state, float lowerBound, int deltaHalfX, int deltaY, float sharingFactor) {
        return addEstimate(state, lowerBound, deltaHalfX, deltaY, 0, sharingFactor);
    }

    /**
     * Adds the estimate of the cost still to reach the sink to a lower bound, for a node with super long lines still
     * to take.
     * @param state State from the connection that is being routed.
     * @param lowerBound Lower bound so far.
     * @param deltaHalfX Horizontal distance to the sink, in half tiles.
     * @param deltaY Vertical distance to the sink, in rows, including the span of each super long line still to take.
     * @param sllsLeft The number of super long lines still to take.
     * @param sharingFactor Sharing factor of the node in question.
     * @return The lower bound with the estimate added.
     */
    private float addEstimate(ConnectionState state, float lowerBound, int deltaHalfX, int deltaY, int sllsLeft,
                              float sharingFactor) {
        // Horizontal distance counts half as much per half tile as vertical distance does per tile
        float distanceToSink = 0.5f * deltaHalfX + deltaY;
        lowerBound += state.estWlWeight * distanceToSink / sharingFactor;
        if (config.isTimingDriven()) {
            // The delay still to come (by default the least, at the fastest wires in each axis; see
            // delayPerHalfTilePs), weighted as path delay is (dlyWeight), so that it does not exceed any wire's delay
            // over its nominal length whatever the timing weight (or timing multiplier)
            float delay = deltaHalfX * delayPerHalfTilePs + deltaY * delayPerRowPs;
            if (sllsLeft > 0) {
                // Each super long line still to take is charged sllDelayPs instead of the delay of the rows it spans
                assert(!Float.isNaN(sllDelayPs));
                delay += sllsLeft * (sllDelayPs - routingGraph.SUPER_LONG_LINE_LENGTH_IN_TILES * delayPerRowPs);
            }
            lowerBound += state.dlyWeight * delay;
        }
        return lowerBound;
    }

    /**
     * Gets the cost that getNodeCost() would give an uncongested node with the given base cost at the given tile,
     * for use in lower bounds.
     * @param state State from the connection that is being routed.
     * @param baseCost Base cost of the node.
     * @param x INT tile X coordinate of the node.
     * @param y INT tile Y coordinate of the node.
     * @return That cost, including the bias cost and the connection's cost weight.
     */
    private static float getUncongestedNodeCost(ConnectionState state, float baseCost, int x, int y) {
        float biasCost = getBiasCost(state.connection.getNetWrapper(), baseCost, x, y);
        return state.rnodeCostWeight * (baseCost + Math.min(biasCost, baseCost / 2));
    }

    /**
     * Gets the bias cost of a node (see getNodeCost()), which grows with its distance from the centre of the net: one
     * computation for every caller, so that the lower bounds that use it (getUncongestedNodeCost(),
     * getSdqLookaheadChildBound()) charge bit for bit the bias cost that getNodeCost() charges a node of the same base
     * cost ending at the same tile.
     * @param net The net being routed.
     * @param baseCost Base cost of the node.
     * @param x INT tile X coordinate of where the node ends.
     * @param y INT tile Y coordinate of where the node ends.
     * @return That bias cost, before it is capped at half of the node's congestion cost.
     */
    private static float getBiasCost(NetWrapper net, float baseCost, int x, int y) {
        float distToCenter = Math.abs(x - net.getXCenter()) + Math.abs(y - net.getYCenter());
        return baseCost / net.getConnections().size() * distToCenter / net.getDoubleHpwl();
    }

    /**
     * Gets the cost charged on entering the sending chain of a super long line (an UltraScale/UltraScale+ UBUMP or a
     * Versal SLL) with the crossing discount (see evaluateCostAndPush()), in place of the span of that super long line:
     * the whole sending chain from its first node, the super long line itself and its whole receiving chain, at their
     * true (uncongested) cost (see getUncongestedNodeCost()), with their bias cost taken at the sending node for the
     * sending chain, and where the super long line lands for it and its receiving chain. The sending chain is: on
     * UltraScale/UltraScale+, SDQ node, intra-tile single, INODE, IMUX, LAG_MUX_ATOM_*_TXOUT (or SDQ node, horizontal
     * single, from the INT tile on the other side of the Laguna column, then the same); on Versal, INODE,
     * PINBOUNCE, BNODE in an SLL tile, SLL input. On UltraScale/UltraScale+, its local nodes are charged whichever node
     * it was entered at (so that one entered further along is charged for those that it skips), and its intra-tile
     * single only when it is entered at an SDQ node; on Versal, only those after the node it was entered at (see
     * getSendingChainLocalsCharged()). Each is also charged {@link RouteNode#SLL_CHAIN_TIE_BREAK}, which the nodes
     * after the entry take off as they inherit its lower bound. The receiving chain is: on UltraScale/UltraScale+, LAG_LAGUNA_SITE_*_RXD*, RXD*, then an SDQ
     * node or an INODE (the landing node, which RXD* can drive either of, of the same base cost); on Versal, LAG_OUT*, a CLE LAG_*_PIN, an [A-H]Q*_PIN, then an [A-H]Q* (the landing
     * node), unless the sink could be on it (a CLE LAG_*_PIN, of intent NODE_PINFEED), when it is not charged.
     * From the super long line onwards, nodes are priced as any other: as the lower bound of the entry (and so of its
     * siblings) is at least the true cost of the path through the landing node, that path is followed to the sink
     * before any of those siblings.
     * @param state State from the connection that is being routed.
     * @param childRnode The node entering the chain.
     * @param sendingHalfX Half-tile X coordinate of the column from which the super long line is taken.
     * @param y Y coordinate of the row from which it is taken (see RouteNodeGraph.getSendingSLLRow()).
     * @return That cost.
     */
    private float getSendingChainCost(ConnectionState state, RouteNode childRnode, int sendingHalfX, int y) {
        final float tieBreak = state.rnodeCostWeight * RouteNode.SLL_CHAIN_TIE_BREAK;
        final int singles = (childRnode.getType() == RouteNodeType.NON_LOCAL_LEADING_TO_SLL &&
                childRnode.getIntentCode() != IntentCode.NODE_SINGLE) ? 1 : 0;
        final int x = sendingHalfX >> 1;
        final int sllLength = routingGraph.SUPER_LONG_LINE_LENGTH_IN_TILES;
        // The super long line lands in the same column, a whole length to the north or south, in the next SLR
        final boolean north = routingGraph.isNorthboundSLLRow(y);
        final int landY = north ? y + sllLength : y - sllLength;
        assert(routingGraph.intYToSLRIndex[landY] == routingGraph.intYToSLRIndex[y] + (north ? 1 : -1));
        float cost = getSendingChainLocalsCharged(childRnode) *
                (getUncongestedNodeCost(state, RouteNode.LOCAL_BASE_COST, x, y) + tieBreak);
        cost += singles * (getUncongestedNodeCost(state, RouteNode.LOCAL_BASE_COST, x, y) +
                state.rnodeWLWeight * 0.5f + tieBreak);
        // The super long line itself (as RouteNode.setBaseCost() and the wirelength cost in evaluateCostAndPush())
        cost += getUncongestedNodeCost(state, RouteNode.BASE_COST_PER_TILE * sllLength, x, landY) +
                state.rnodeWLWeight * sllLength;
        // Its receiving chain, unless the sink could be on it (a Versal CLE LAG_*_PIN, of intent NODE_PINFEED)
        if (!routingGraph.isVersal || state.connection.getSinkRnode().getIntentCode() != IntentCode.NODE_PINFEED) {
            cost += sllReceivingChainNodes * getUncongestedNodeCost(state, RouteNode.LOCAL_BASE_COST, x, landY);
        }
        return cost;
    }

    /**
     * Gets the number of local nodes of a sending chain that getSendingChainCost() charges on entering it at the given
     * node: on UltraScale/UltraScale+, all of them ({@link #sllSendingChainLocals}), whichever node it is entered at; on
     * Versal, those after the given node in INODE -&gt; PINBOUNCE -&gt; BNODE in an SLL tile -&gt; SLL input, which a node
     * further along the chain than its parent also gives (see evaluateCostAndPush()).
     * @param rnode Node of the sending chain in question.
     * @return That number.
     */
    private int getSendingChainLocalsCharged(RouteNode rnode) {
        if (!routingGraph.isVersal) {
            return sllSendingChainLocals;
        }
        switch (rnode.getIntentCode()) {
            case NODE_INODE:
                return sllSendingChainLocals - 1;
            case NODE_PINBOUNCE:
                return sllSendingChainLocals - 2;
            case NODE_CLE_BNODE:
                return sllSendingChainLocals - 3;
            case NODE_SLL_INPUT:
                return sllSendingChainLocals - 4;
            default:
                throw new RuntimeException("ERROR: Unexpected sending chain node: " + rnode);
        }
    }

    /**
     * Gets the congestion cost and bias cost of a rnode.
     * @param rnode The rnode in question.
     * @param connection The connection being routed.
     * @param countSameSourceUsers The number of connections from the same net that are using rnode.
     * Note: a net is represented by its source {@link SitePinInst} Object.
     * @param sharingFactor The sharing factor.
     * @param shareWeight The connection's share weight (see ConnectionState.shareWeight).
     * @return The sum of the congestion cost and the bias cost of rnode.
     */
    private float getNodeCost(RouteNode rnode, Connection connection, int countSameSourceUsers, float sharingFactor,
                              float shareWeight) {
        boolean hasSameSourceUsers = (countSameSourceUsers != 0);
        float presentCongestionCost;

        if (hasSameSourceUsers) {// the rnode is used by other connection(s) from the same net
            int occupancyWithoutThisNet = rnode.getOccupancy() - 1;
            // make the congestion cost less for the current connection
            presentCongestionCost = routingGraph.getPresentCongestionCost(occupancyWithoutThisNet);
        } else {
            presentCongestionCost = rnode.getPresentCongestionCost(routingGraph);
        }

        float baseCost = rnode.getBaseCost();
        NetWrapper net = connection.getNetWrapper();
        // CRoute paper states that the bias factor cannot be more than half of the wire cost
        // (it may exceed this here because we may not be using the minimum-sized bounding box)
        float biasCost = getBiasCost(net, baseCost, rnode.getEndTileXCoordinate(), rnode.getEndTileYCoordinate());
        float nodeCost = baseCost * rnode.getHistoricalCongestionCost() * presentCongestionCost / sharingFactor;
        if (rnode.isOverUsed()) {
            // Relative sharing: on an overused node, the congestion cost is scaled by (1 + shareWeight * connections
            // of other nets on it) / sharingFactor rather than only divided by the sharing factor, so that two nets
            // that each route many connections through it no longer each see it as that many times cheaper than any
            // alternative (and wait for each other to leave), and a net with few connections on it pays for the many
            // of the others. The multiplier is at least 1, so the cost is never below that without it (which lower
            // bounds rely on). The bias cost below is still capped at half of this cost; the wirelength cost (in the
            // callers) is unchanged.
            nodeCost *= 1 + shareWeight * rnode.countConnectionsOfOtherUsers(net, countSameSourceUsers);
        }
        return nodeCost + Math.min(biasCost, nodeCost / 2);
    }

    /**
     * Sets the costs of a rnode and pushes it to the queue.
     * @param state State from the connection that is being routed.
     * @param childRnode A child rnode.
     * @param newPartialPathCost The upstream path cost from childRnode to the source.
     * @param newTotalPathCost Total path cost of childRnode.
     */
    protected void push(ConnectionState state,
                        RouteNode childRnode,
                        float newPartialPathCost,
                        float newTotalPathCost) {
        // Pushed node must have a prev pointer, unless it is a source (with no upstream path cost)
        assert(childRnode.getPrev() != null || newPartialPathCost == 0);
        childRnode.setLowerBoundTotalPathCost(newTotalPathCost);
        childRnode.setUpstreamPathCost(newPartialPathCost);
        // Use the number-of-connections-routed-so-far as the identifier for whether a rnode
        // has been visited by this connection before
        childRnode.setVisited(state.sequence);
        state.queue.add(childRnode);
    }

    /**
     * Prepares for routing a connection, including seeding the routing queue with
     * known-uncongested downstream-from-source routing segments acquired from prior
     * iterations, as well as marking known-uncongested upstream-from-sink segments
     * as targets.
     * @param state State from the connection that is being routed.
     */
    protected void prepareRouteConnection(ConnectionState state) {
        final Connection connection = state.connection;

        // Rips up the connection
        ripUp(connection);
        assert(state.queue.isEmpty());

        // Sets the sink rnode(s) of the connection as the target(s)
        connection.setAllTargets(state);
        routingGraph.setTargetExcessLogicDelays(state, timingManager);

        // Marks the drivers of the sinks, if possible, and prices them
        setFinishCosts(state);

        // Adds the source rnode to the queue
        RouteNode sourceRnode = connection.getSourceRnode();
        float newPartialPathCost = 0;
        float newTotalPathCost = 0;
        push(state, sourceRnode, newPartialPathCost, newTotalPathCost);

        assert(routingGraph.isAllowedTile(connection.getSinkRnode()));
    }

    /**
     * Finds the drivers (direct uphill nodes) of a connection's sinks that are targets (its sink and any alternate
     * sinks, other than those that another connection of its net already uses; see Connection.setAllTargets()) that
     * it could push (see isPushableSinkDriver()) and, if they are all INODEs, GNODEs, BNODEs or CNODEs (see isMarkableDriver()),
     * marks them as targets (so that the search ends when one is popped; see routeIndirectConnection()) and prices them
     * (see ConnectionState). A driver that has no rnode yet is created if its intent code could be such a node
     * (NODE_LOCAL, NODE_INODE or a Versal [BC]NODE); any other means that the drivers are not marked, and the search
     * ends when a sink is pushed, as without them. (A Versal NODE_SLL_OUTPUT driving an NODE_SLL_INPUT sink is ignored,
     * that arc being excluded from the routing graph.)
     * On a connection with alternate sinks (LUT pin swapping), a driver all of whose sinks this net would overuse is
     * left unmarked, so that the search can pass through it (e.g. onto a bounce, then another INODE and a sink that is
     * free) rather than end there; it is still a driver for the cheapest driver cost, and the sinks that it pushes end
     * the search when popped.
     * Where the routing graph gives a sink's drivers from its tables (see RouteNodeGraph.getSinkDriverWires(), for
     * most sinks), they are found there (see markSinkDriversFromTable()), with no lookup in the device other than to
     * create a driver that has no rnode yet; otherwise from the device (see markSinkDriversFromDevice()). Either way,
     * the same drivers are considered in the same order (see markSinkDriver()).
     * @param state State from the connection that is being routed.
     */
    private void setFinishCosts(ConnectionState state) {
        final Connection connection = state.connection;
        final boolean hasAltSinks = connection.hasAltSinks();
        final List<RouteNode> targets = state.targets;
        final int firstDriver = targets.size();
        // The connection's cheapest sink is only needed with alternate sinks or when timing-driven (see
        // getDriverFinishCost())
        final boolean needsMinSinkCost = hasAltSinks || config.isTimingDriven();
        float minSinkCost = needsMinSinkCost ? Float.MAX_VALUE : 0;
        state.minUnmarkedDriverCost = Float.MAX_VALUE;
        state.minUnmarkedDriver = null;
        boolean markable = true;
        // The targets so far are the connection's sinks that are targets (see Connection.setAllTargets(): not those
        // that another connection of its net already uses, with LUT pin swapping)
        for (int i = 0; i < firstDriver && markable; i++) {
            final RouteNode target = targets.get(i);
            assert(isValidSink(connection, target));
            if (needsMinSinkCost) {
                // From any driver (whose hop delay to the sink is then the least it can be, see getHopDelay())
                minSinkCost = Math.min(minSinkCost, getSinkFinishCost(state, target, null));
            }
            final int[] driverWires = routingGraph.getSinkDriverWires(target);
            if (driverWires != null) {
                markSinkDriversFromTable(state, target, driverWires);
            } else {
                markable = markSinkDriversFromDevice(state, target);
            }
        }
        final float minUnmarkedDriverCost = state.minUnmarkedDriverCost;
        final RouteNode minUnmarkedDriver = state.minUnmarkedDriver;
        float minDriverCost = Float.MAX_VALUE;
        RouteNode minDriver = null;
        if (markable) {
            for (int i = firstDriver; i < targets.size(); i++) {
                RouteNode driver = targets.get(i);
                float cost = getPushCost(state, driver, null);
                if (cost < minDriverCost) {
                    minDriverCost = cost;
                    minDriver = driver;
                }
            }
            if (minDriver == null) {
                // No driver was marked
                markable = false;
            } else if (minUnmarkedDriverCost < minDriverCost) {
                minDriverCost = minUnmarkedDriverCost;
                minDriver = minUnmarkedDriver;
            }
        }
        if (!markable) {
            // Unmark any drivers marked so far
            for (int i = targets.size() - 1; i >= firstDriver; i--) {
                targets.get(i).clearTarget();
                targets.remove(i);
            }
        }
        state.driversMarked = markable;
        if (markable) {
            state.minSinkCost = minSinkCost;
            final float uncongested = state.sinkINodeCost > 0 ? state.sinkINodeCost :
                    getUncongestedNodeCost(state, minDriver.getBaseCost(), minDriver.getEndTileXCoordinate(),
                            minDriver.getEndTileYCoordinate());
            state.drvExcess = Math.max(0, minDriverCost - uncongested);
            state.sinkHalfTileCost = minDriverCost;
        } else {
            state.minSinkCost = 0;
            state.drvExcess = 0;
            state.sinkHalfTileCost = state.sinkINodeCost;
        }
    }

    /**
     * Considers (see markSinkDriver()) the drivers of one of a connection's sinks as given by the routing graph's
     * tables (see RouteNodeGraph.getSinkDriverWires()): all INODEs, GNODEs, BNODEs or CNODEs, in tiles that are not
     * excluded, in the order that Node.getAllUphillNodes() gives them, so the same drivers in the same order as
     * markSinkDriversFromDevice() would consider (each of which may be marked), but found without asking the device;
     * any that has no rnode yet is created, as there.
     * @param state State from the connection that is being routed.
     * @param target The sink.
     * @param driverWires Base wire indices of its drivers.
     */
    private void markSinkDriversFromTable(ConnectionState state, RouteNode target, int[] driverWires) {
        final Tile sinkTile = target.getTile();
        final int[] driverRowOffsets = routingGraph.getSinkDriverRowOffsets(target);
        for (int i = 0; i < driverWires.length; i++) {
            final int rowOffset = (driverRowOffsets == null) ? 0 : driverRowOffsets[i];
            final RouteNode driver = routingGraph.getOrCreateSinkDriver(sinkTile, rowOffset, driverWires[i]);
            final boolean markable = markSinkDriver(state, driver, target, true);
            assert(markable);
        }
    }

    /**
     * Considers (see markSinkDriver()) the drivers of one of a connection's sinks as found from the device: its
     * uphill nodes, other than those tied to VCC and, for a Versal NODE_SLL_INPUT, its NODE_SLL_OUTPUTs (that arc
     * being excluded from the routing graph). A driver that has no rnode yet is created if its intent code could be
     * that of a driver that may be marked (see isMarkableDriverIntentCode()) and it is in a tile that is allowed.
     * @param state State from the connection that is being routed.
     * @param target The sink.
     * @return False if a driver cannot be created, or is pushable but may not be marked, so that none may be marked.
     */
    private boolean markSinkDriversFromDevice(ConnectionState state, RouteNode target) {
        for (Node uphill : target.getAllUphillNodes()) {
            if (uphill.isTiedToVcc()) {
                // Driven by VCC only, so never reached from this connection's source
                continue;
            }
            if (routingGraph.isVersal && uphill.getIntentCode() == IntentCode.NODE_SLL_OUTPUT &&
                    target.getIntentCode() == IntentCode.NODE_SLL_INPUT) {
                // The arc NODE_SLL_OUTPUT -> NODE_SLL_INPUT is excluded from the routing graph (see
                // RouteNodeGraph.isExcluded()), so never taken
                continue;
            }
            RouteNode driver = routingGraph.getNode(uphill);
            if (driver == null) {
                if (!isMarkableDriverIntentCode(uphill.getIntentCode()) ||
                        RouteNodeGraph.isExcludedTile(uphill) || !routingGraph.isAllowedTile(uphill)) {
                    return false;
                }
                driver = routingGraph.getOrCreate(uphill);
            }
            if (!markSinkDriver(state, driver, target, false)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Considers one driver of one of a connection's sinks for setFinishCosts(): one that is already a target, or that
     * could not be pushed with the sink as its child (see isPushableSinkDriver()), is passed over; otherwise it is
     * marked as a target, unless (on a connection with alternate sinks) all of its sinks would be overused by this
     * net, in which case it is left unmarked so that it can be passed through, and counted towards
     * {@link ConnectionState#minUnmarkedDriver}.
     * @param state State from the connection that is being routed.
     * @param driver The driver.
     * @param target The sink.
     * @param knownMarkable True if the driver is known to be one that may be marked (see isMarkableDriver()).
     * @return False if the driver is pushable but may not be marked, so that no driver of the sinks may be marked.
     */
    private boolean markSinkDriver(ConnectionState state, RouteNode driver, RouteNode target, boolean knownMarkable) {
        if (driver.isTarget()) {
            // Already marked (driving more than one of the sinks), or a sink itself (never pushed as a driver)
            return true;
        }
        final Connection connection = state.connection;
        if (!isPushableSinkDriver(driver, target, connection)) {
            return true;
        }
        assert(!knownMarkable || isMarkableDriver(driver));
        if (!knownMarkable && !isMarkableDriver(driver)) {
            return false;
        }
        if (connection.hasAltSinks() && !hasFreeSinkChild(driver, connection)) {
            // Left unmarked, so that it can be passed through
            float cost = getPushCost(state, driver, null);
            if (cost < state.minUnmarkedDriverCost) {
                state.minUnmarkedDriverCost = cost;
                state.minUnmarkedDriver = driver;
            }
            return true;
        }
        driver.markTarget(state);
        return true;
    }

    /**
     * Checks if a driver drives one of a connection's sinks (the sink or an alternate sink) that is a target (see
     * Connection.setAllTargets()) and that its net would not overuse.
     * @param driver The driver in question.
     * @param connection The connection being routed.
     * @return True if so.
     */
    private boolean hasFreeSinkChild(RouteNode driver, Connection connection) {
        final NetWrapper netWrapper = connection.getNetWrapper();
        for (RouteNode child : driver.getChildren(routingGraph)) {
            // Only a sink that is a target (see Connection.setAllTargets())
            if (child.isTarget() && isValidSink(connection, child) && !child.willOverUse(netWrapper)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks if a node with no rnode yet could be a driver that may be marked (see isMarkableDriver()).
     * @param ic Its intent code.
     * @return True if so.
     */
    private static boolean isMarkableDriverIntentCode(IntentCode ic) {
        switch (ic) {
            case NODE_LOCAL:
            case NODE_INODE:
            case NODE_CLE_BNODE:
            case NODE_CLE_CNODE:
            case NODE_INTF_BNODE:
            case NODE_INTF_CNODE:
                return true;
            default:
                return false;
        }
    }

    /**
     * Checks if a driver of a connection's sink may be marked as a target: an INODE, a GNODE (UltraScale/
     * UltraScale+ INT_NODE_GLOBAL_*), or a Versal BNODE or CNODE.
     * @param driver The driver in question.
     * @return True if so.
     */
    private static boolean isMarkableDriver(RouteNode driver) {
        if (driver.isINode() || isGNode(driver)) {
            return true;
        }
        switch (driver.getIntentCode()) {
            case NODE_CLE_BNODE:
            case NODE_CLE_CNODE:
            case NODE_INTF_BNODE:
            case NODE_INTF_CNODE:
                return true;
            default:
                return false;
        }
    }

    /**
     * Checks if a driver of one of a connection's targets could be pushed while routing it, with that target as one
     * of its children: by those checks that RouteNode.getChildren() and exploreAndExpand() make on a node that is not
     * a target that do not depend on its parent.
     * @param driver The driver in question (not itself a target, see markSinkDriver()).
     * @param target The target.
     * @param connection The connection being routed.
     * @return False if it could not.
     */
    private boolean isPushableSinkDriver(RouteNode driver, RouteNode target, Connection connection) {
        Net preservedNet = routingGraph.getPreservedNet(driver);
        if ((preservedNet != null && preservedNet != connection.getNet()) || !routingGraph.isAllowedTile(driver) ||
                !isAccessible(driver, connection) || routingGraph.isExcluded(driver, target)) {
            return false;
        }
        switch (driver.getType()) {
            case LOCAL:
            case LOCAL_SIDE_DEPENDS_ON_SINK:
            case LOCAL_RESERVED:
            case LOCAL_LEADING_TO_SLL:
                // Whether a Versal PINFEED is accessible depends on its parent (see RouteNodeGraph.isAccessible())
                return (routingGraph.isVersal && driver.getIntentCode() == IntentCode.NODE_PINFEED) ||
                        routingGraph.isAccessible(driver, null, connection);
            case NON_LOCAL_LEADING_TO_SLL:
            case NON_LOCAL:
            case NON_LOCAL_INHERIT_PREV_SIDE:
                // Otherwise, whether accessible depends on its parent
                return config.isUseUTurnNodes() || driver.getDelay() <= 10000;
            case EXCLUSIVE_SINK:
            case EXCLUSIVE_SINK_CTRL:
            case EXCLUSIVE_SINK_SLL_INPUT:
            case EXCLUSIVE_SINK_NON_LOCAL:
                return isAccessibleSink(driver, connection);
            case SUPER_LONG_LINE:
                return true;
            default:
                // Never pushed as a child: an EXCLUSIVE_SOURCE (which exploreAndExpand() rejects) or INACCESSIBLE
                return false;
        }
    }

    /**
     * Checks if a node is a GNODE: on UltraScale/UltraScale+, an INT_NODE_GLOBAL_* (see
     * RouteNodeType.LOCAL_SIDE_DEPENDS_ON_SINK).
     * @param rnode The node in question.
     * @return True if so.
     */
    private static boolean isGNode(RouteNode rnode) {
        boolean gnode = rnode.getIntentCode() == IntentCode.NODE_LOCAL &&
                rnode.getType() == RouteNodeType.LOCAL_SIDE_DEPENDS_ON_SINK;
        assert(!gnode || rnode.getWireName().startsWith("INT_NODE_GLOBAL_"));
        return gnode;
    }

    /**
     * Gets the cost that evaluateCostAndPush() adds to the path cost of a node on pushing it from a given parent:
     * exactly (with the same sharing factor, see getCountSharingUses()), including the delay of the hop from that
     * parent (see getHopDelay()); or, if the parent is not known, a lower bound on what it adds whatever the parent,
     * with the least delay that the hop can have.
     * @param state State from the connection that is being routed.
     * @param rnode The node in question.
     * @param parent The parent that it is pushed from, or null if not known.
     * @return That cost, or a lower bound on it.
     */
    private float getPushCost(ConnectionState state, RouteNode rnode, RouteNode parent) {
        final Connection connection = state.connection;
        final int countSourceUses = rnode.countConnectionsOfUser(connection.getNetWrapper());
        final float sharingFactor = 1 + state.shareWeight * getCountSharingUses(state, rnode, countSourceUses);
        // Never a super long line (whose bias cost depends on the way it is taken; see RouteNode.getEndTileYCoordinate())
        assert(rnode.getType() != RouteNodeType.SUPER_LONG_LINE);
        float nodeCost = getNodeCost(rnode, connection, countSourceUses, sharingFactor, state.shareWeight);
        float cost = state.rnodeCostWeight * nodeCost;
        cost += state.rnodeWLWeight * 0.5f * rnode.getHalfTileWirelength() / sharingFactor;
        if (config.isTimingDriven()) {
            cost += state.dlyWeight * getHopDelay(parent, rnode);
            if (rnode.isTarget() && isValidSink(connection, rnode)) {
                // As evaluateCostAndPush(): with LUT pin swapping, each candidate LUT input pin has its own logic and
                // sink pin delays
                cost += state.dlyWeight * routingGraph.getTargetExcessLogicDelay(state, rnode);
            }
        }
        return cost;
    }

    /**
     * Gets the delay, in ps, that a node is charged for on being pushed when timing-driven (weighted by the
     * connection's dlyWeight): its own delay plus the extra delay of the hop from its parent
     * (RouteNode.getExtraDelay()), which may be negative (with the fitted timing models, a transition between node
     * classes), taken as at least 0. So no hop lowers a path's cost, and the lower bounds that take the delay of a
     * node not yet reached as at least 0 (e.g. getSdqLookaheadChildBound(), getSendingChainCost()) hold whatever the
     * estimator's transitions. (No hop with a negative sum was found in the routing graphs of xcvu3p, xcvu9p,
     * xcvp1002 or xcv80 with the fitted models, whose least extra delays are -8 and -12 ps.)
     * @param parent The node's parent, or null if not known: then the least extra delay of any hop into a node of
     *               its class (DelayEstimator.getLeastExtraDelay()), so that the result is a lower bound on that
     *               of any parent.
     * @param rnode The node in question.
     * @return That delay.
     */
    private float getHopDelay(RouteNode parent, RouteNode rnode) {
        final float extra = (parent == null) ? delayEstimator.getLeastExtraDelay(rnode.getDelayClass())
                : RouteNode.getExtraDelay(delayEstimator, parent, rnode);
        return Math.max(0, rnode.getDelay() + extra);
    }

    /**
     * Adds a clock net to the clock net routing targets.
     * @param clk The clock net to be added.
     */
    public void addClkNet(Net clk) {
        clkNets.add(clk);
    }

    public Design getDesign() {
        return design;
    }

    protected int getNumIndirectConnectionPins() {
        return indirectConnections.size();
    }

    protected int getNumConnectionsCrossingSLRs() {
        int numCrossingSLRs = 0;
        for (Connection c : indirectConnections) {
            numCrossingSLRs += c.isCrossSLR() ? 1 : 0;
        }
        return numCrossingSLRs;
    }

    private int getNumStaticNetPins() {
        int totalSitePins = 0;
        for (Entry<Net,List<SitePinInst>> e : staticNetAndRoutingTargets.entrySet()) {
            List<SitePinInst> pins = e.getValue();
            totalSitePins += pins.size();
        }
        return totalSitePins;
    }

    private void printDesignNetsAndConfigurationInfo(boolean verbose) {
        printDesignInfo(verbose);
        if (config.isVerbose()) printConnectionSpanStatistics();
        printConfiguration(verbose);
    }

    private void printConfiguration(boolean verbose) {
        if (verbose) System.out.println(config);
    }

    private void printTimingInfo() {
        if (!sortedIndirectConnections.isEmpty()) {
            timingManager.getCriticalPathInfo();
        }
    }

    public static void printNodeTypeUsageAndWirelength(boolean verbose, Map<IntentCode, Long> nodeTypeUsage, Map<IntentCode, Long> nodeTypeLength, Series series) {
        if (verbose) {
            System.out.println("Node Usage Per Type");
            System.out.printf(" %-16s  %13s  %12s\n", "Node Type", "Usage", "Length");
            List<IntentCode> nodeTypeList = (series == Series.Versal) ? nodeUsageForVersal : nodeUsageForUltraScale;
            for (IntentCode ic : nodeTypeList) {
                long usage = nodeTypeUsage.getOrDefault(ic, 0L);
                // Accumulated in half INT tiles (see RouteNodeInfo.halfTileWirelength)
                double length = nodeTypeLength.getOrDefault(ic, 0L) / 2.0;
                System.out.printf(" %-16s  %13d  %12.1f\n", ic, usage, length);
            }
            System.out.println();
        }
    }

    private void printDesignInfo(boolean verbose) {
        if (!verbose) return;
        System.out.println("------------------------------------------------------------------------------");
        printFormattedString("Total nets: ", design.getNets().size());
        printFormattedString("Routable nets: ", numPreservedRoutableNets + numPreservedClks + numPreservedStaticNets + nets.size() + staticNetAndRoutingTargets.size() + clkNets.size());
        printFormattedString("  Preserved routable nets: ", numPreservedRoutableNets);
        printFormattedString("    GLOBAL_CLOCK: ", numPreservedClks);
        printFormattedString("    Static nets: ", numPreservedStaticNets);
        printFormattedString("    WIRE: ", numPreservedWire);
        printFormattedString("  Nets to be routed: ", (nets.size() +  staticNetAndRoutingTargets.size() + clkNets.size()));
        printFormattedString("    GLOBAL_CLOCK: ", clkNets.size());
        printFormattedString("    Static nets: ", staticNetAndRoutingTargets.size());
        printFormattedString("    WIRE: ", nets.size());
        int clkPins = 0;
        for (Net clk : clkNets) {
            clkPins += clk.getSinkPins().size();
        }
        int indirectPins = getNumIndirectConnectionPins();
        int staticPins = getNumStaticNetPins();
        printFormattedString("  All site pins to be routed: ", (indirectPins + staticPins + clkPins));
        printFormattedString("    Connections to be routed: ", indirectPins);
        printFormattedString("      With SLR crossings: ", getNumConnectionsCrossingSLRs());
        printFormattedString("    Static net pins: ", staticPins);
        printFormattedString("    Clock pins: ", clkPins);
        printFormattedString("Nets not needing routing: ", numNotNeedingRoutingNets);
        if (numUnrecognizedNets != 0)
            printFormattedString("Nets unrecognized: ", numUnrecognizedNets);
        System.out.printf("------------------------------------------------------------------------------\n");
    }

    private static void printFormattedString(String s, int value) {
        System.out.print(MessageGenerator.formatString(s, value));
    }

    private static void printFormattedString(String s, long value) {
        System.out.print(MessageGenerator.formatString(s, value));
    }

    protected void printRoutingStatistics() {
        MessageGenerator.printHeader("Statistics");
        computesNodeUsageAndTotalWirelength();
        printNodeTypeUsageAndWirelength(config.isVerbose(), nodeTypeUsage, nodeTypeLength, design.getSeries());
        // In INT tiles, to the half tile it is accumulated in (see RouteNodeInfo.halfTileWirelength)
        System.out.printf("%-35s %10.1f\n", "Total wirelength:", totalWL / 2.0);
        if (config.isVerbose()) {
            printFormattedString("Total INT tile nodes:", totalINTNodes);
            printFormattedString("Total rnodes created:", routingGraph.numNodes());
            printFormattedString("Average #children per node:", routingGraph.averageChildren());
            System.out.printf("------------------------------------------------------------------------------\n");
            printFormattedString("Num iterations:", routeIteration);
            printFormattedString("Connections routed:", connectionsRouted.get());
            printFormattedString("Nodes pushed:", nodesPushed.get());
        }
        printFormattedString("Nodes popped:", nodesPopped.get());
        if (config.isVerbose()) {
            System.out.printf("------------------------------------------------------------------------------\n");
        }

        System.out.print(routerTimer);
        if (config.isTimingDriven()) {
            MessageGenerator.printHeader("Timing Report");
            printTimingInfo();
        }
        System.out.printf("==============================================================================\n");

        // For testing
        System.setProperty("rapidwright.rwroute.nodesPopped", String.valueOf(nodesPopped));
        System.setProperty("rapidwright.rwroute.numStaticNetPins", String.valueOf(getNumStaticNetPins()));
    }

    /**
     * Routes a design in the full timing-driven routing mode.
     * @param design The {@link Design} instance to be routed.
     */
    public static Design routeDesignFullTimingDriven(Design design) {
        return routeDesignWithUserDefinedArguments(design, null);
    }

    /**
     * Routes a design in the full non-timing-driven routing mode.
     * @param design The {@link Design} instance to be routed.
     */
    public static Design routeDesignFullNonTimingDriven(Design design) {
        return routeDesignWithUserDefinedArguments(design, new String[] {"--nonTimingDriven"});
    }

    /**
     * Routes a {@link Design} instance.
     * @param design The {@link Design} instance to be routed.
     * @param args An array of string arguments, can be null.
     * If null, the design will be routed in the full timing-driven routing mode with default a {@link RWRouteConfig} instance.
     * For more options of the configuration, please refer to the {@link RWRouteConfig} class.
     * @return Routed design.
     */
    public static Design routeDesignWithUserDefinedArguments(Design design, String[] args) {
        // Instantiates a RWRouteConfig Object and parses the arguments.
        // Uses the default configuration if basic usage only.
        return routeDesign(design, new RWRouteConfig(args));
    }

    private static Design routeDesign(Design design, RWRouteConfig config) {
        return routeDesign(new RWRoute(design, config));
    }

    /**
     * Routes a design after pre-processing.
     * @param router A {@link RWRoute} object to be used to route the design.
     */
    protected static Design routeDesign(RWRoute router) {
        router.preprocess();

        // Initialize router object
        router.initialize();

        // Routes the design
        router.route();

        return router.getDesign();
    }

    /**
     * The main interface of {@link RWRoute} that reads in a {@link Design} design
     * (DCP or FPGA Interchange), and parses the arguments for the
     * {@link RWRouteConfig} object of the router.
     * 
     * @param args An array of strings that are used to create a
     *             {@link RWRouteConfig} object for the router.
     */
    public static void main(String[] args) {
        if (args.length < 2) {
            System.out.println("USAGE: <input.dcp|input.phys> <output.dcp>");
            return;
        }
        // Reads the output directory and set the output design checkpoint file name
        String routedDCPfileName = args[1];

        CodePerfTracker t = new CodePerfTracker("RWRoute", true);

        // Reads in a design and routes it
        String[] rwrouteArgs = Arrays.copyOfRange(args, 2, args.length);
        Design input;
        if (Interchange.isInterchangeFile(args[0])) {
            input = Interchange.readInterchangeDesign(args[0]);
        } else {
            input = Design.readCheckpoint(args[0]);
        }
        Design routed = routeDesignWithUserDefinedArguments(input, rwrouteArgs);

        // Writes out the routed design checkpoint
        routed.writeCheckpoint(routedDCPfileName,t);
        System.out.println("\nINFO: Wrote routed design\n " + routedDCPfileName + "\n");
    }

}
