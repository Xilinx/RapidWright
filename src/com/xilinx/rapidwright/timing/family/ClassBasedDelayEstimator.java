/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Chris Lavin, Advanced Micro Devices, Inc.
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

package com.xilinx.rapidwright.timing.family;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.xilinx.rapidwright.design.SitePinInst;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Site;
import com.xilinx.rapidwright.device.SitePin;
import com.xilinx.rapidwright.device.SiteTypeEnum;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;
import com.xilinx.rapidwright.device.Wire;
import com.xilinx.rapidwright.timing.delayestimator.DelayEstimator;

/**
 * Delay estimator of a class-based interconnect model. Following the model of "An Open-source Lightweight
 * Timing Model for RapidWright" (FPT 2019), a node of class c has the delay
 * <pre>
 *   delay = (base[c] + l[c] * length + sum over column and row classes j of w[c][j] * crossings[j]
 *            + trans[p][c]) * scale[c]
 * </pre>
 * where crossings[j] counts the gaps of class j that the node spans (see {@link CrossingIndex}),
 * standing in for the paper's k2*d term, length is the number of INT columns and rows the node spans
 * (the paper's k1*L term), trans[p][c] corrects for the class p of the node driving it, and scale[c] is the
 * factor of the device and speed grade, the same for all classes unless the grade has a factor per class
 * ({@link #getScale(int)}). A general
 * wire and the local node it drives act as one stage; the parameters are fitted to the delays of whole
 * paths, so how a stage's delay is split between its nodes is arbitrary, and only sums over paths are
 * meaningful. The parameters are {@link InterconnectParams}; scale adjusts them to the device and the
 * part's speed grade. Nodes of class 0 carry no delay.
 * <p>
 * Where a net's routing branches, every connection routed through a node also incurs the node's fanout
 * delays: per extra branch, that of its class plus, per gap of a column or row class that the node spans,
 * that of the gap's class ({@link #getFanoutDelay(Node, int)}), and per doubling of the sink pins that
 * the routing reaches through the node, that of its class ({@link #getFanoutLoadDelay(Node, int)}). These fanout
 * delays have a scale of their own ({@link #getFanoutScale()}): from one speed grade to another they do not change
 * in proportion to the other delays.
 * <p>
 * A node that crosses a gap of the column class of the track deltas also adds the deltas of its wires in the
 * tiles of the gap ({@link InterconnectParams#getTrackDeltas()}): the track it takes through the gap.
 */
public class ClassBasedDelayEstimator implements DelayEstimator {

    private final InterconnectParams params;
    private final CrossingIndex crossings;
    /** Class indices of the wires of the device, indexed by tile type ordinal, then wire index */
    private final byte[][] wireClasses;
    /** Factor scaling all delays to the device and speed grade */
    private final float scale;
    /** Factor scaling the fanout delays to the device and speed grade (see {@link #getFanoutScale()}) */
    private final float fanoutScale;
    /** Per node class, the factor scaling its node and transition delays (see {@link #getScale(int)}); null: scale */
    private final float[] classScales;
    /**
     * The factor of the lookahead and pre-route delays, which the data only has at SLOW_MAX: at another
     * corner, the ratio of the sums of its class base delays and SLOW_MAX's; 1 at SLOW_MAX. See
     * {@link #setCornerReference(InterconnectParams)}.
     */
    private float cornerScale = 1f;
    /** Buffer for the crossing counts of a node, one per thread */
    private final ThreadLocal<int[]> crossingCounts;
    /** Extra delays of {@link #getExtraDelay(Node, Node)} by driver class, then node class */
    private final short[][] extraDelays;
    /** The least of {@link #extraDelays} by node class, then (last) over all classes */
    private final short[] leastExtraDelays;
    /** Track deltas by tile type ordinal, then wire index (null for tile types without), or null if none */
    private final float[][] trackDeltas;
    /** The crossing classes whose crossings add the track deltas; empty without track deltas */
    private final int[] trackClasses;
    /** By source pin node, the nodes it reaches through pin stub nodes (see {@link #getStubReach(Node)}) */
    private final Map<Node, Set<Node>> stubReach = new ConcurrentHashMap<>();

    /**
     * Creates a delay estimator.
     * @param device The device.
     * @param params The parameters of the model.
     * @param wireClasses Class indices, into the parameters, of the wires of the device: indexed by tile
     *                    type ordinal, then wire index, as nodes with those base wires would have.
     * @param scale The factor scaling all delays to the device and speed grade.
     */
    public ClassBasedDelayEstimator(Device device, InterconnectParams params, byte[][] wireClasses, float scale) {
        this(device, params, wireClasses, scale, scale);
    }

    /**
     * Creates a delay estimator whose fanout delays scale differently from its other delays.
     * @param device The device.
     * @param params The parameters of the model.
     * @param wireClasses Class indices, into the parameters, of the wires of the device: indexed by tile
     *                    type ordinal, then wire index, as nodes with those base wires would have.
     * @param scale The factor scaling all delays but the fanout delays to the device and speed grade.
     * @param fanoutScale The factor scaling the fanout delays to the device and speed grade.
     */
    public ClassBasedDelayEstimator(Device device, InterconnectParams params, byte[][] wireClasses, float scale,
                                    float fanoutScale) {
        this(device, params, wireClasses, scale, fanoutScale, null);
    }

    /**
     * Creates a delay estimator whose node delays scale per node class (see
     * {@link InterconnectParams#getClassSpeedScales(String)}).
     * @param device The device.
     * @param params The parameters of the model.
     * @param wireClasses Class indices, into the parameters, of the wires of the device: indexed by tile
     *                    type ordinal, then wire index, as nodes with those base wires would have.
     * @param scale The factor scaling the delays without a factor of their own (pin deltas, lookahead and
     *              pre-route delays; and all node delays if classScales is null) to the device and speed grade.
     * @param fanoutScale The factor scaling the fanout delays to the device and speed grade.
     * @param classScales Per node class, the factor scaling the delays of its nodes and the transition delays into
     *                    it to the device and speed grade, or null to use scale for all of them.
     */
    public ClassBasedDelayEstimator(Device device, InterconnectParams params, byte[][] wireClasses, float scale,
                                    float fanoutScale, float[] classScales) {
        this.params = params;
        this.scale = scale;
        this.fanoutScale = fanoutScale;
        if (classScales != null && classScales.length != params.getNumNodeClasses()) {
            throw new IllegalArgumentException("Expected " + params.getNumNodeClasses() + " class scales, got "
                    + classScales.length);
        }
        this.classScales = classScales == null ? null : classScales.clone();
        this.crossings = CrossingIndex.of(device, params);
        this.wireClasses = wireClasses;
        int numCrossingClasses = params.getNumCrossingClasses();
        this.crossingCounts = ThreadLocal.withInitial(() -> new int[numCrossingClasses]);
        int numClasses = params.getNumNodeClasses();
        if (numClasses > Byte.MAX_VALUE + 1) {
            throw new IllegalArgumentException("Too many node classes: " + numClasses);
        }
        extraDelays = new short[numClasses][numClasses];
        leastExtraDelays = new short[numClasses + 1];
        Arrays.fill(leastExtraDelays, numClasses > 0 ? Short.MAX_VALUE : 0);
        for (int p = 0; p < numClasses; p++) {
            for (int c = 0; c < numClasses; c++) {
                extraDelays[p][c] = (short) Math.round(params.getTransitionDelay(p, c) * getScale(c));
                leastExtraDelays[c] = (short) Math.min(leastExtraDelays[c], extraDelays[p][c]);
                leastExtraDelays[numClasses] = (short) Math.min(leastExtraDelays[numClasses], extraDelays[p][c]);
            }
        }
        trackDeltas = params.hasTrackDeltas() ? getTrackDeltaTable(device, params.getTrackDeltas()) : null;
        trackClasses = trackDeltas != null ? params.getTrackDeltaClasses() : new int[0];
    }

    /**
     * Indexes track deltas by tile type ordinal and wire index, for the tile types of a device.
     * @param device The device.
     * @param deltas The deltas, by tile type name, then wire name (see {@link InterconnectParams#getTrackDeltas()}).
     * @return The deltas by tile type ordinal, then wire index; null where a tile type has none, or null if the
     * device has none of the tile types.
     */
    private static float[][] getTrackDeltaTable(Device device, Map<String, Map<String, Float>> deltas) {
        float[][] table = new float[TileTypeEnum.values().length][];
        Set<TileTypeEnum> missing = EnumSet.noneOf(TileTypeEnum.class);
        for (String name : deltas.keySet()) {
            try {
                missing.add(TileTypeEnum.valueOf(name));
            } catch (IllegalArgumentException e) {
                // A tile type of no device of this RapidWright version
            }
        }
        boolean any = false;
        for (Tile tile : device.getAllTiles()) {
            if (missing.isEmpty()) {
                break;
            }
            TileTypeEnum type = tile.getTileTypeEnum();
            if (!missing.remove(type)) {
                continue;
            }
            float[] t = new float[tile.getWireCount()];
            for (Map.Entry<String, Float> e : deltas.get(type.name()).entrySet()) {
                int w = tile.getWireIndex(e.getKey());
                if (w >= 0) {
                    t[w] = e.getValue();
                    any = true;
                }
            }
            table[type.ordinal()] = t;
        }
        return any ? table : null;
    }

    public InterconnectParams getParams() {
        return params;
    }

    /**
     * Scales the lookahead and pre-route delays, which are the same in the data of all corners (fitted at
     * SLOW_MAX), to the corner of the parameters: by the ratio of the sums of the class base delays at
     * that corner and at SLOW_MAX. Nothing changes at SLOW_MAX or with parameters of other classes. The
     * admissible lookahead is a lower bound of route delays at SLOW_MAX, the corner a router searches at;
     * scaled to another corner, it is an estimate only.
     * @param slowMax The parameters of the same model at SLOW_MAX.
     */
    protected void setCornerReference(InterconnectParams slowMax) {
        if (slowMax == null || params.getCorner() == Corner.SLOW_MAX
                || !slowMax.getNodeClassNames().equals(params.getNodeClassNames())) {
            return;
        }
        double sum = 0;
        double sumRef = 0;
        for (int i = 0; i < params.getNumNodeClasses(); i++) {
            float b = params.getBaseDelay(i);
            float r = slowMax.getBaseDelay(i);
            if (b > 0 && r > 0) {
                sum += b;
                sumRef += r;
            }
        }
        if (sumRef > 0) {
            cornerScale = (float) (sum / sumRef);
        }
    }

    /**
     * Checks that the node classes of interconnect parameters are those of a node class enum, in order.
     * @param params The parameters.
     * @param classes The constants of the enum, e.g. {@code VersalNodeClass.values()}.
     * @return The parameters.
     * @throws IllegalArgumentException If the classes differ.
     */
    protected static InterconnectParams checkNodeClasses(InterconnectParams params, Enum<?>[] classes) {
        boolean match = params.getNumNodeClasses() == classes.length;
        for (int i = 0; match && i < classes.length; i++) {
            match = classes[i].name().equals(params.getNodeClassNames().get(i));
        }
        if (!match) {
            throw new IllegalArgumentException("The node classes of " + params.getDataVersion() + " differ from "
                    + classes.getClass().getComponentType().getSimpleName());
        }
        return params;
    }

    /**
     * Gets the factor scaling the delays of interconnect parameters to a device and speed grade.
     * @param device The device.
     * @param params The parameters.
     * @param speedGrade The speed grade, e.g. -2MP, or null for the grade of the parameters. An unknown grade
     *                   takes the factor of the nearest listed one (see {@link SpeedGrade#nearest}).
     * @param table The name of the data in the warning about an unknown grade.
     * @return The factor.
     */
    protected static float getScale(Device device, InterconnectParams params, String speedGrade, String table) {
        float speedScale = speedGrade == null ? 1.0f : params.getNearestSpeedScale(speedGrade, table);
        return speedScale * params.getDeviceScale(device.getName());
    }

    /**
     * Gets the factor scaling the fanout delays of interconnect parameters to a device and speed grade: that of
     * {@link #getScale}, with the grade's fanout factor ({@link InterconnectParams#getFanoutSpeedScale(String)})
     * in place of its factor.
     * @param device The device.
     * @param params The parameters.
     * @param speedGrade The speed grade, e.g. -2HP, or null for the grade of the parameters.
     * @param table The name of the data in the warning about an unknown grade.
     * @return The factor.
     */
    protected static float getFanoutScale(Device device, InterconnectParams params, String speedGrade, String table) {
        float speedScale = speedGrade == null ? 1.0f : params.getNearestFanoutSpeedScale(speedGrade, table);
        return speedScale * params.getDeviceScale(device.getName());
    }

    /**
     * @return The index of the gaps between INT columns and rows that the nodes' delays count (shared by the
     * estimators of a device).
     */
    public CrossingIndex getCrossings() {
        return crossings;
    }

    /**
     * @return The factor scaling the delays but the fanout delays to the device and speed grade; the node and
     * transition delays of the node classes with a factor of their own scale with that instead (see
     * {@link #getScale(int)}).
     */
    public float getScale() {
        return scale;
    }

    /**
     * Gets the factor scaling the delays of the nodes of a class, and the transition delays into it, to the device and
     * speed grade: the class's own factor where the speed grade has per-class factors
     * ({@link InterconnectParams#getClassSpeedScales(String)}), else {@link #getScale()}.
     * @param nodeClass The index of the node class.
     * @return The factor.
     */
    public float getScale(int nodeClass) {
        return classScales == null ? scale : classScales[nodeClass];
    }

    /**
     * @return True if the node delays scale per node class, see {@link #getScale(int)}.
     */
    public boolean hasClassScales() {
        return classScales != null;
    }

    /**
     * Gets the per-class factors scaling the node and transition delays of interconnect parameters to a device and
     * speed grade (see {@link #getScale(int)}): the grade's per-class factors (those of the nearest listed grade for
     * an unknown one, see {@link SpeedGrade#resolve}) times the device's factor.
     * @param device The device.
     * @param params The parameters.
     * @param speedGrade The speed grade, e.g. -3, or null for the grade of the parameters.
     * @param table The name of the data in the warning about an unknown grade.
     * @return The factors indexed by node class, or null if the grade has no per-class factors.
     */
    protected static float[] getClassScales(Device device, InterconnectParams params, String speedGrade, String table) {
        if (speedGrade == null || !params.hasClassSpeedScales()) {
            return null;
        }
        float[] f = params.getNearestClassSpeedScales(speedGrade, table);
        if (f == null) {
            return null;
        }
        float dev = params.getDeviceScale(device.getName());
        for (int i = 0; i < f.length; i++) {
            f[i] *= dev;
        }
        return f;
    }

    /**
     * @return The factor scaling the fanout delays ({@link #getFanoutDelay(Node, int)},
     * {@link #getFanoutLoadDelay(Node, int)}) to the device and speed grade.
     */
    public float getFanoutScale() {
        return fanoutScale;
    }

    /**
     * Gets the class index of a node.
     * @param node The node.
     * @return The index of its class into the parameters.
     */
    public int getNodeClass(Node node) {
        return wireClasses[node.getTile().getTileTypeEnum().ordinal()][node.getWireIndex()];
    }

    @Override
    public short getDelayOf(Node node) {
        return getDelayOf(node, null);
    }

    /**
     * Gets the delay of a node, given its wires if the caller already has them.
     * @param node The node in question.
     * @param wires All the wires of the node, or null to get them only if needed.
     * @return The delay in ps.
     */
    @Override
    public short getDelayOf(Node node, Wire[] wires) {
        int cls = getNodeClass(node);
        if (cls == 0) {
            return 0;
        }
        float delay = params.getBaseDelay(cls);
        if (params.dependsOnSpan(cls)) {
            float[] weights = params.getCrossingWeights(cls);
            int[] counts = crossingCounts.get();
            Wire[] all = wires != null ? wires : node.getAllWiresInNode();
            int length = crossings.getCrossings(node, all, counts);
            delay += params.getLengthWeight(cls) * length;
            for (int j = 0; j < weights.length; j++) {
                delay += weights[j] * counts[j];
            }
            if (crossesTrackClass(counts)) {
                delay += getTrackDelta(all);
            }
        }
        // Negative length weights only correct wires cut short at device edges; never go below zero
        return (short) Math.max(0, Math.round(delay * getScale(cls)));
    }

    /** Whether crossing counts include a gap of a class of the track deltas */
    private boolean crossesTrackClass(int[] counts) {
        for (int c : trackClasses) {
            if (counts[c] > 0) {
                return true;
            }
        }
        return false;
    }

    /** The sum of the track deltas of wires (see {@link InterconnectParams#getTrackDeltas()}) */
    private float getTrackDelta(Wire[] wires) {
        float delta = 0;
        for (Wire w : wires) {
            float[] t = trackDeltas[w.getTile().getTileTypeEnum().ordinal()];
            if (t != null) {
                delta += t[w.getWireIndex()];
            }
        }
        return delta;
    }

    /**
     * Gets the delay that the branches of a net's routing add to the node they branch from, which
     * all connections routed through that node incur.
     * @param node The node in question.
     * @param numBranches The number of nodes it drives.
     * @return The delay in ps, 0 for a node without extra branches.
     */
    @Override
    public float getFanoutDelay(Node node, int numBranches) {
        if (numBranches < 2) {
            return 0;
        }
        int cls = getNodeClass(node);
        if (cls == 0) {
            return 0;
        }
        float perBranch = params.getFanoutDelay(cls);
        if (params.hasFanoutCrossingDelays()) {
            // A wire across a column (e.g. of I/O) slows down more with each extra branch than a short one
            int[] counts = crossingCounts.get();
            crossings.getCrossings(node, node.getAllWiresInNode(), counts);
            for (int j = 0; j < counts.length; j++) {
                perBranch += params.getFanoutCrossingDelay(j) * counts[j];
            }
        }
        return perBranch * (numBranches - 1) * fanoutScale;
    }

    /**
     * Gets the delay that the sink pins a net's routing reaches through a node add to that node:
     * {@link InterconnectParams#getFanoutLoadDelay(int)} per doubling of their number.
     * @param node The node in question.
     * @param numLoads The number of sink pins reached through it.
     * @return The delay in ps, 0 for a node that leads to a single sink pin.
     */
    @Override
    public float getFanoutLoadDelay(Node node, int numLoads) {
        if (numLoads < 2 || !params.hasFanoutLoadDelays()) {
            return 0;
        }
        return params.getFanoutLoadDelay(getNodeClass(node)) * (float) (Math.log(numLoads) / LN2) * fanoutScale;
    }

    @Override
    public boolean hasFanoutDelays() {
        return true;
    }

    @Override
    public boolean isDelayCharged(Node node) {
        return getNodeClass(node) != 0;
    }

    /**
     * All nodes of a route, including those of site-adjacent and interface tiles, are part of the
     * route delay.
     */
    @Override
    public boolean isInterconnectNode(Node node) {
        return true;
    }

    @Override
    public short getExtraDelay(Node parent, Node child) {
        return extraDelays[getNodeClass(parent)][getNodeClass(child)];
    }

    /**
     * The extra delay class of a node is its node class (see {@link #getNodeClass(Node)}).
     */
    @Override
    public int getExtraDelayClass(Node node) {
        return getNodeClass(node);
    }

    @Override
    public short getExtraDelay(int parentClass, int childClass) {
        return extraDelays[parentClass][childClass];
    }

    /**
     * The least transition delay into the class (see {@link InterconnectParams#getTransitionDelay(int, int)}),
     * scaled; or the least of all for -1.
     */
    @Override
    public short getLeastExtraDelay(int nodeClass) {
        return leastExtraDelays[nodeClass < 0 ? leastExtraDelays.length - 1 : nodeClass];
    }

    /**
     * Gets the pin deltas of the parameters (see {@link InterconnectParams#getSinkPinDelta}) of a
     * connection's source and sink site pins, scaled like the node delays. A connection between the pins of a
     * direct pin pair of site types (see {@link InterconnectParams#getDirectPinPairs()}) whose sink pin the source
     * pin reaches through nodes of the pin stubs only (see {@link #isPinStubNode(Node)}), without entering the
     * interconnect, takes neither pin's delta: the deltas are the delays of the paths between the pins and the
     * interconnect, which such a connection does not take. This assumes that a connection with such a path takes
     * it; for a routed connection, see {@link #getPinDelay(SitePinInst, SitePinInst, boolean)}.
     */
    @Override
    public short getPinDelay(SitePinInst source, SitePinInst sink) {
        return getPinDelay(source, sink, null);
    }

    /**
     * Gets the pin deltas of a routed connection (see {@link #getPinDelay(SitePinInst, SitePinInst)}): a connection
     * between the pins of a direct pin pair of site types takes neither pin's delta if its route is direct, and
     * both if its route goes through the interconnect, whether or not its pins also have a path between them
     * outside the interconnect.
     */
    @Override
    public short getPinDelay(SitePinInst source, SitePinInst sink, boolean direct) {
        return getPinDelay(source, sink, Boolean.valueOf(direct));
    }

    /**
     * @param direct If the connection's route is direct (see {@link #getPinDelay(SitePinInst, SitePinInst, boolean)}),
     *               or null if its route is not known.
     */
    private short getPinDelay(SitePinInst source, SitePinInst sink, Boolean direct) {
        if (!params.hasPinDeltas()) {
            return 0;
        }
        float delta = 0;
        if (source != null) {
            Site site = source.getSite();
            delta += params.getSourcePinDelta(site.getSiteTypeEnum(), getPrimaryPinName(source));
        }
        if (sink != null) {
            Site site = sink.getSite();
            delta += params.getSinkPinDelta(site.getSiteTypeEnum(), getPrimaryPinName(sink));
            if (delta != 0 && source != null && (direct == null
                    ? isDirectPinConnection(source, site, sink.getConnectedNode())
                    : direct && isDirectPinPair(source, site))) {
                return 0;
            }
        }
        return (short) Math.round(delta * scale);
    }

    @Override
    public short getPinDelay(SitePinInst source, Site sinkSite, String sinkPinName) {
        if (!params.hasPinDeltas()) {
            return 0;
        }
        float delta = 0;
        if (source != null) {
            delta += params.getSourcePinDelta(source.getSite().getSiteTypeEnum(), getPrimaryPinName(source));
        }
        delta += params.getSinkPinDelta(sinkSite.getSiteTypeEnum(), sinkPinName);
        if (delta != 0 && source != null && params.hasDirectPinPairs()
                && isDirectPinConnection(source, sinkSite, sinkSite.getConnectedNode(sinkPinName))) {
            return 0;
        }
        return (short) Math.round(delta * scale);
    }

    /**
     * Checks if a connection is direct: its site pins are of a direct pin pair of site types (see
     * {@link InterconnectParams#getDirectPinPairs()}) and the source pin's node reaches the sink pin's node downhill
     * through pin stub nodes only (see {@link #isPinStubNode(Node)}), at most {@link #MAX_STUB_DEPTH} nodes deep.
     * @param source The source site pin.
     * @param sinkSite The site of the sink pin.
     * @param sinkNode The node of the sink pin, or null if it has none.
     * @return True if so.
     */
    private boolean isDirectPinConnection(SitePinInst source, Site sinkSite, Node sinkNode) {
        if (sinkNode == null || !isDirectPinPair(source, sinkSite)) {
            return false;
        }
        Node sourceNode = source.getConnectedNode();
        if (sourceNode == null || !isPinStubNode(sourceNode) || !isPinStubNode(sinkNode)) {
            return false;
        }
        return stubReach.computeIfAbsent(sourceNode, this::getStubReach).contains(sinkNode);
    }

    /**
     * Checks if the site types of a connection's site pins are a direct pin pair (see
     * {@link InterconnectParams#getDirectPinPairs()}).
     */
    private boolean isDirectPinPair(SitePinInst source, Site sinkSite) {
        if (!params.hasDirectPinPairs()) {
            return false;
        }
        Set<SiteTypeEnum> sinkTypes = params.getDirectPinPairs().get(source.getSite().getSiteTypeEnum());
        return sinkTypes != null && sinkTypes.contains(sinkSite.getSiteTypeEnum());
    }

    /** The most nodes of a path from a source pin's node that {@link #getStubReach(Node)} follows */
    private static final int MAX_STUB_DEPTH = 24;

    /**
     * Gets the nodes that a source pin's node reaches downhill (route-thru PIPs included) through pin stub nodes
     * only, at most {@link #MAX_STUB_DEPTH} nodes deep, itself included.
     */
    private Set<Node> getStubReach(Node start) {
        Set<Node> reached = new HashSet<>();
        reached.add(start);
        List<Node> level = Collections.singletonList(start);
        for (int depth = 1; depth < MAX_STUB_DEPTH && !level.isEmpty(); depth++) {
            List<Node> next = new ArrayList<>();
            for (Node node : level) {
                for (PIP pip : node.getAllDownhillPIPs()) {
                    Node end = pip.getEndNode();
                    if (end != null && isPinStubNode(end) && reached.add(end)) {
                        next.add(end);
                    }
                }
            }
            level = next;
        }
        return reached;
    }

    /**
     * Checks if a node belongs to the hard-block nodes between a site pin and the interconnect, whose delay the pin
     * deltas carry (see {@link InterconnectParams#getDirectPinPairs()}). A family whose data has direct pin pairs
     * defines these nodes; by default no node is one, and no connection is direct.
     * @param node The node.
     * @return True if so.
     */
    @Override
    public boolean isPinStubNode(Node node) {
        return false;
    }

    /**
     * Gets the name of a site pin in the primary type of its site, which the pin deltas are keyed by.
     * @param spi The site pin.
     * @return The pin name.
     */
    private static String getPrimaryPinName(SitePinInst spi) {
        if (spi.getSiteInst().getSiteTypeEnum() == spi.getSite().getSiteTypeEnum()) {
            return spi.getName();
        }
        Node node = spi.getConnectedNode();
        SitePin sitePin = node == null ? null : node.getSitePin();
        return sitePin == null ? spi.getName() : sitePin.getPinName();
    }

    /** Number of nodes from a site pin searched for the interconnect tile serving it */
    private static final int MAX_INT_TILE_SEARCH_DEPTH = 4;

    /** The natural logarithm of 2, for the base-2 logarithm of the fanout load delays */
    private static final double LN2 = Math.log(2);

    /**
     * Gets the interconnect (INT) tile that serves a site pin, between whose tiles the pre-route estimate of a
     * connection charges the lookahead delays: the tile of the first INT node found downhill of an output pin or
     * uphill of an input pin.
     * @param spi The site pin in question.
     * @return The INT tile, or the tile of the site pin's site if none was found nearby.
     */
    public static Tile getInterconnectTile(SitePinInst spi) {
        Node start = spi.getConnectedNode();
        if (start != null) {
            boolean downhill = spi.isOutPin();
            Queue<Node> queue = new ArrayDeque<>();
            Set<Node> visited = new HashSet<>();
            queue.add(start);
            visited.add(start);
            for (int depth = 0; depth <= MAX_INT_TILE_SEARCH_DEPTH && !queue.isEmpty(); depth++) {
                for (int i = queue.size(); i > 0; i--) {
                    Node node = queue.poll();
                    if (node.getTile().getTileTypeEnum() == TileTypeEnum.INT) {
                        return node.getTile();
                    }
                    for (Node next : downhill ? node.getAllDownhillNodes() : node.getAllUphillNodes()) {
                        if (visited.add(next)) {
                            queue.add(next);
                        }
                    }
                }
            }
        }
        return spi.getTile();
    }

    @Override
    public float getLookaheadDelayPerTileX() {
        return params.getLookaheadPerTileX() * cornerScale * scale / 100f;
    }

    @Override
    public float getLookaheadDelayPerTileY() {
        return params.getLookaheadPerTileY() * cornerScale * scale / 100f;
    }

    @Override
    public float getAdmissibleLookaheadDelayPerTileX() {
        return params.getAdmissibleLookaheadPerTileX() * cornerScale * scale / 100f;
    }

    @Override
    public float getAdmissibleLookaheadDelayPerTileY() {
        return params.getAdmissibleLookaheadPerTileY() * cornerScale * scale / 100f;
    }

    @Override
    public short getPreRouteBaseDelay() {
        return (short) Math.round(params.getPreRouteDelay() * cornerScale * scale);
    }
}
