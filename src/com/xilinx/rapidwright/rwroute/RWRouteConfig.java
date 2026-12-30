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

import com.xilinx.rapidwright.util.MessageGenerator;

/**
 * A collection of customizable parameters for a {@link RWRoute} Object or a {@link TimingAndWirelengthReport} Object.
 * Modifications of default parameter values can be done by adding corresponding options with values to the arguments.
 * Each option (i.e. one of the parameters) name must start with two dashes. Values of parameters do not need dashes.
 */
public class RWRouteConfig {
    /** Allowed max number of routing iterations */
    private short maxIterations;
    /** Routing bounding box constraint */
    private boolean useBoundingBox;
    /** Initial bounding box extension range to the left and right */
    private short boundingBoxExtensionX;
    /** Initial bounding box extension range to the top and bottom */
    private short boundingBoxExtensionY;
    /** Further enlarge the bounding box along with routing iterations by the extension X and Y increments */
    private boolean enlargeBoundingBox;
    /** Incremental extension of the bounding box in the vertical direction to the top and bottom */
    private short extensionYIncrement;
    /** Incremental extension of the bounding box in the horizontal direction to the left and right */
    private short extensionXIncrement;
    /** Wirelength-driven weighting factor */
    private float wirelengthWeight;
    /** Timing weight: a connection's delay is weighted its criticality * (1 - timingWeight) per 100ps */
    private float timingWeight;
    /** The multiplier for timing weight update along iterations */
    private float timingMultiplier;
    /** The sharing exponent for calculating criticality-aware sharing factors */
    private float shareExponent;
    /** The exponent for criticality calculation */
    private float criticalityExponent;
    /** The threshold for determining critical connections to be rerouted */
    private float minRerouteCriticality;
    /** The maximum percentage of critical connections to be rerouted */
    private short reroutePercentage;
    /** Initial present congestion penalty factor */
    private float initialPresentCongestionFactor;
    /** The multiplier factor for present congestion update */
    private float presentCongestionMultiplier;
    /** Whether the present congestion multiplier was set by an argument rather than defaulted */
    private boolean presentCongestionMultiplierSet;
    /** Historical congestion penalty factor */
    private float historicalCongestionFactor;
    /** true to enable timing-aware routing */
    private boolean timingDriven;
    /** The text file containing clock enable partial route and timing data */
    private String clkRouteTiming;
    /** Pessimism factor A for timing closure guarantee */
    private float pessimismA;
    /** Pessimism factor B for timing closure guarantee */
    private short pessimismB;
    /** true for a timing lookahead that charges the cheapest SLL delay per SLR crossing */
    private boolean sllLookahead;
    /** true to allow possible usage of U-turn nodes at the device boundaries*/
    private boolean useUTurnNodes;
    /** true to display more info along the routing process */
    private boolean verbose;
    /** true to display connection span statistics */
    private boolean printConnectionSpan;
    /** Flag indicating if RWRoute exports a DCP, to flag it as out of context */
    private boolean exportOutOfContext;
    /** Maximum presentCongestionFactor value that should prevent accuracy loss **/
    private float maxPresentCongestionFactor;
    /* true to enable LUT pin swapping */
    private boolean lutPinSwapping;
    /* true to enable LUT routethru */
    private boolean lutRoutethru;
    /* true to enable GND -> VCC optimization for LUT inputs */
    private boolean invertGndToVccForLutInputs;
    /* true to use HUS */
    private boolean hus;
    /* The value of alpha in HUS*/
    private float husAlpha;
    /* The value of Beta in HUS*/
    private float husBeta;
    /* The threshold for determining whether a case is a congested design in HUS */
    private float husInitialCongestedThreshold;
    /* The threshold for determining whether to start using historical-centric updating in HUS */
    private float husActivateThreshold;
    /* PBlock within which RWRoute must stay within */
    private String pblock;

    /** Constructs a Configuration Object */
    public RWRouteConfig(String[] arguments) {
        maxIterations = (short) 100;
        useBoundingBox = true;
        boundingBoxExtensionX = (short) 3;
        boundingBoxExtensionY = (short) 15;
        enlargeBoundingBox = false;
        extensionYIncrement = 2;
        extensionXIncrement = 1;
        setWirelengthWeight(0.8f);
        timingWeight = 0.35f;
        timingMultiplier = 1f;
        shareExponent = 2;
        criticalityExponent = 3;
        minRerouteCriticality = 0.85f;
        reroutePercentage = (short) 3;
        initialPresentCongestionFactor = 2f;
        presentCongestionMultiplier = 1.3f;
        historicalCongestionFactor = 1f;
        timingDriven = true;
        clkRouteTiming = null;
        pessimismA = 1.03f;
        pessimismB = (short) 100;
        sllLookahead = false;
        useUTurnNodes = false;
        verbose = false;
        printConnectionSpan = false;
        lutPinSwapping = false;
        lutRoutethru = false;
        invertGndToVccForLutInputs = true;
        hus = false;
        husAlpha = 1.1f;
        husBeta = 2f;
        husInitialCongestedThreshold = 0.5f;
        husActivateThreshold = 0.4f;
        if (arguments != null) {
            parseArguments(arguments);
        }
    }

    private void parseArguments(String[] arguments) {
        for (int i = 0; i < arguments.length; i++) {
            String arg = arguments[i];
            switch(arg) {
            case "--maxIterations":
                setMaxIterations(Short.parseShort(arguments[++i]));
                break;
            case "--noBoundingBox":
                setUseBoundingBox(false);
                break;
            case "--boundingBoxExtensionX":
                setBoundingBoxExtensionX(Short.parseShort(arguments[++i]));
                break;
            case "--boundingBoxExtensionY":
                setBoundingBoxExtensionY(Short.parseShort(arguments[++i]));
                break;
            case "--enlargeBoundingBox":
                setEnlargeBoundingBox(true);
                break;
            case "--fixBoundingBox":
                setEnlargeBoundingBox(false);
                break;
            case "--extensionYIncrement":
                setExtensionYIncrement(Short.parseShort(arguments[++i]));
                break;
            case "--extensionXIncrement":
                setExtensionXIncrement(Short.parseShort(arguments[++i]));
                break;
            case "--wirelengthWeight":
                setWirelengthWeight(Float.parseFloat(arguments[++i]));
                break;
            case "--shareExponent":
                setShareExponent(Float.parseFloat(arguments[++i]));
                break;
            case "--timingWeight":
                setTimingWeight(Float.parseFloat(arguments[++i]));
                break;
            case "--timingMultiplier":
                setTimingMultiplier(Float.parseFloat(arguments[++i]));
                break;
            case "--criticalityExponent":
                setCriticalityExponent(Float.parseFloat(arguments[++i]));
                break;
            case "--minRerouteCriticality":
                setMinRerouteCriticality(Float.parseFloat(arguments[++i]));
                break;
            case "--reroutePercentage":
                setReroutePercentage(Short.parseShort(arguments[++i]));
                break;
            case "--initialPresentCongestionFactor":
                setInitialPresentCongestionFactor(Float.parseFloat(arguments[++i]));
                break;
            case "--presentCongestionMultiplier":
                setPresentCongestionMultiplier(Float.parseFloat(arguments[++i]));
                break;
            case "--historicalCongestionFactor":
                setHistoricalCongestionFactor(Float.parseFloat(arguments[++i]));
                break;
            case "--timingDriven":
                setTimingDriven(true);
                break;
            case "--nonTimingDriven":
                setTimingDriven(false);
                break;
            case "--clkRouteTiming":
                setClkRouteTiming(arguments[++i]);
                break;
            case "--pessimismA":
                setPessimismA(Float.parseFloat(arguments[++i]));
                break;
            case "--pessimismB":
                setPessimismB(Short.parseShort(arguments[++i]));
                break;
            case "--maskNodesCrossRCLK":
                setMaskNodesCrossRCLK(true);
                break;
            case "--sllLookahead":
                setSllLookahead(true);
                break;
            case "--maskUTurnNodes":
                setUseUTurnNodes(false);
                break;
            case "--useUTurnNodes":
                setUseUTurnNodes(true);
                break;
            case "--verbose":
                setVerbose(true);
                break;
            case "--printConnectionSpan":
                setPrintConnectionSpan(true);
                break;
            case "--outOfContext":
                setExportDesignOutOfContext(true);
                break;
            case "--lutPinSwapping":
                setLutPinSwapping(true);
                break;
            case "--lutRoutethru":
                setLutRoutethru(true);
                break;
            case "--noInvertGndToVccForLutInputs":
                setInvertGndToVccForLutInputs(false);
                break;
            case "--hus":
                setHus(true);
                break;
            case "--husAlpha":
                setHusAlpha(Float.parseFloat(arguments[++i]));
                break;
            case "--husBeta":
                setHusBeta(Float.parseFloat(arguments[++i]));
                break;
            case "--husInitialCongestedThreshold":
                setHusInitialCongestedThreshold(Float.parseFloat(arguments[++i]));
                break;
            case "--husActivateThreshold":
                setHusActivateThreshold(Float.parseFloat(arguments[++i]));
                break;
            case "--pblock":
                setPBlock(arguments[++i]);
                break;
            default:
                throw new IllegalArgumentException("ERROR: RWRoute argument '" + arg + "' not recognized.");
            }
        }
    }

    /**
     * Gets the allowed maximum number of routing iterations.
     * Default: 100
     * @return The allowed maximum number of routing iterations.
     */
    public short getMaxIterations() {
        return maxIterations;
    }

    /**
     * Sets the maximum number of routing iterations.
     * Default: 100. 100 iterations should be enough for most routing cases.
     * Otherwise, it is not promising that a design can be successfully routed.
     * To modify the value, please use "--maxIterations" option, e.g. "--maxIterations 60".
     * @param maxIterations The maximum number of routing iterations.
     */
    public void setMaxIterations(short maxIterations) {
        this.maxIterations = maxIterations;
    }

    /**
     * Checks if the routing bounding box constraint is used.
     * Default: true. To disable the bounding box constraint, please add "--noBoundingBox" to the arguments.
     * @return true, if the routing bounding box constraint is used.
     */
    public boolean isUseBoundingBox() {
        return useBoundingBox;
    }

    /**
     * Sets if the router should route connections with the routing bounding box constraint.
     * Default: true. To disable the bounding box constraint, please add "--noBoundingBox" option to the arguments.
     * @param useBoundingBox true to let the router use the bounding box constraint to route connections.
     */
    public void setUseBoundingBox(boolean useBoundingBox) {
        this.useBoundingBox = useBoundingBox;
    }

    /**
     * Gets the initial bounding box extension range in the horizontal direction.
     * Default: 3. Can be modified by using use "--boundingBoxExtensionX" option, e.g. "--boundingBoxExtensionX 5".
     * @return The bounding box extension range in the horizontal direction.
     */
    public short getBoundingBoxExtensionX() {
        return boundingBoxExtensionX;
    }

    /**
     * Sets the initial bounding box extension range in the horizontal direction.
     * Default: 3. Can be modified by using use "--boundingBoxExtensionX" option, e.g. "--boundingBoxExtensionX 5".
     * @param boundingBoxExtensionX
     */
    public void setBoundingBoxExtensionX(short boundingBoxExtensionX) {
        this.boundingBoxExtensionX = boundingBoxExtensionX;
    }

    /**
     * Gets the initial bounding box extension range in the vertical direction.
     * Default: 15. Can be modified by using use "--boundingBoxExtensionY" option, e.g. "--boundingBoxExtensionY 5".
     * @return The bounding box extension range in the vertical direction.
     */
    public short getBoundingBoxExtensionY() {
        return boundingBoxExtensionY;
    }

    /**
     * Sets the initial bounding box extension range in the vertical direction.
     * Default: 15. Can be modified by using use "--boundingBoxExtensionY" option, e.g. "--boundingBoxExtensionY 5".
     * @param boundingBoxExtensionY
     */
    public void setBoundingBoxExtensionY(short boundingBoxExtensionY) {
        this.boundingBoxExtensionY = boundingBoxExtensionY;
    }

    /**
     * Checks if the bounding boxes of connections would be expanded during routing.
     * Enlarging bounding boxes of connections helps resolve routability problems for some scenarios,
     * such as partial routing and very congested placement of designs.
     * Default: false for full routing, true for partial routing.
     * To enable enlarging bounding boxes, please add "--enlargeBoundingBox" to the arguments.
     * @return true, if enlarging bounding boxes of connections is allowed.
     */
    public boolean isEnlargeBoundingBox() {
        return enlargeBoundingBox;
    }

    /**
     * Sets enlargeBoundingBox.
     * Enlarging bounding boxes of connections helps resolve routability problems for some scenarios,
     * such as partial routing and very congested designs.
     * Default: false for full routing, true for partial routing.
     * To enable enlarging bounding boxes, please add "--enlargeBoundingBox" to the arguments.
     * @param enlargeBoundingBox A flag to indicate if connections' bounding boxes are allowed to be enlarged for routing.
     */
    public void setEnlargeBoundingBox(boolean enlargeBoundingBox) {
        this.enlargeBoundingBox = enlargeBoundingBox;
    }

    /**
     * Gets the extension increment that connections' bounding boxes should be enlarged by vertically.
     * Default: 2. Can be modified by using "--extensionYIncrement" option, e.g. "--extensionYIncrement 3".
     * @return The number of INT Tiles that connections' bounding boxes should be enlarged by vertically.
     */
    public short getExtensionYIncrement() {
        return extensionYIncrement;
    }

    /**
     * Sets the extension increment that connections' bounding boxes should be enlarged by vertically.
     * Default: 2. Can be modified by using "--extensionYIncrement" option, e.g. "--extensionYIncrement 3".
     * @param extensionYIncrement The number of INT Tiles that connections' bounding boxes should be enlarged by vertically.
     */
    public void setExtensionYIncrement(short extensionYIncrement) {
        this.extensionYIncrement = extensionYIncrement;
    }

    /**
     * Gets the extension increment that connections' bounding boxes should be enlarged by horizontally.
     * Default: 1. Can be modified by using "--extensionXIncrement" option, e.g. "--extensionXIncrement 2".
     * @return The number of INT Tiles that connections' bounding boxes should be enlarged by horizontally.
     */
    public short getExtensionXIncrement() {
        return extensionXIncrement;
    }

    /**
     * Sets the extension increment that connections' bounding boxes should be enlarged by horizontally.
     * Default: 1. Can be modified by using "--extensionXIncrement" option, e.g. "--extensionXIncrement 2".
     * @param extensionXIncrement The number of INT Tiles that connections' bounding boxes should be enlarged by horizontally.
     */
    public void setExtensionXIncrement(short extensionXIncrement) {
        this.extensionXIncrement = extensionXIncrement;
    }

    /**
     * Gets the wirelength-driven weighting factor used in the cost function.
     * It should be within [0, 1]. The greater it is, the faster the router will run, at the cost of a greater total wirelength.
     * Default: 0.8. Can be modified by using "--wirelengthWeight", e.g. "--wirelengthWeight 0.7".
     * @return The wirelength-driven weighting factor used in the cost function
     */
    public float getWirelengthWeight() {
        return wirelengthWeight;
    }

    /**
     * Sets the wirelength-driven weighting factor used in the cost function.
     * It should be within [0, 1]. The greater it is, the faster the router will run, at the cost of a greater total wirelength.
     * Default: 0.8. Can be modified by using "--wirelengthWeight", e.g. "--wirelengthWeight 0.7".
     * @param wirelengthWeight The wirelength-driven weighting factor used in the cost function
     */
    public void setWirelengthWeight(float wirelengthWeight) {
        if (wirelengthWeight < 0 || wirelengthWeight > 1)
            throw new IllegalArgumentException("ERROR: wirelength-driven weighting factor wirelengthWeight should be within [0, 1].");
        this.wirelengthWeight = wirelengthWeight;

        // Assume that the minimum unit we want to observe is 1/8th of the wirelengthWeight
        // (since during RWRoute.evaluateCostAndPush(), distanceToSink is scaled by wirelengthWeight)
        // compute the largest floating-point value that results in this Units-in-the-Last-Place value.
        final float maxUlp = wirelengthWeight / 8;
        float maxPresentCongestionFactor = Float.MAX_VALUE;
        while (Math.ulp(maxPresentCongestionFactor) >= maxUlp) {
            maxPresentCongestionFactor /= 2;
        }
        this.maxPresentCongestionFactor = maxPresentCongestionFactor;
    }

    /**
     * Gets the timing weight, which sets how much a connection's delay counts against its congestion and wirelength:
     * its delay, both that of the path so far and the estimate of what is still to come, is weighted its criticality
     * times (1 - timingWeight) per 100ps, while its congestion and wirelength are weighted (1 - criticality) (see
     * {@link #getCriticalityExponent()}).
     * It should be within [0, 1]. The greater it is, the faster the router will run, at the cost of a greater critical
     * path delay. E.g. on four UltraScale+ designs (bnn, optical-flow, boom_medium_routed and vtr_mcml), 0 gave a
     * critical path delay about 1.5% lower than the default, for about 10% more routing time; above about 0.5, it was
     * about 2% higher.
     * Default: 0.35. Can be modified by using "--timingWeight" option, e.g. "--timingWeight 0.4".
     * @return The timing weight.
     */
    public float getTimingWeight() {
        return timingWeight;
    }

    /**
     * Sets the timing weight (see {@link #getTimingWeight()}).
     * It should be within [0, 1]. The greater it is, the faster the router will run, at the cost of a greater critical
     * path delay.
     * Default: 0.35. Can be modified by using "--timingWeight" option, e.g. "--timingWeight 0.4".
     * @param timingWeight The timing weight.
     */
    public void setTimingWeight(float timingWeight) {
        if (timingWeight < 0 || timingWeight > 1)
            throw new IllegalArgumentException("ERROR: timing-driven weighting factor timingWeight cannot be negative or greater than 1.");
        this.timingWeight = timingWeight;
    }

    /**
     * Gets the timing-driven weighting factor multiplier.
     * Default: 1. Can be modified by using "--timingMultiplier" option, e.g. "--timingMultiplier 1.02".
     * @return The timing-driven weighting factor multiplier.
     */
    public float getTimingMultiplier() {
        return timingMultiplier;
    }

    /**
     * Sets the multiplier for timingWeight. This is an experimental feature for future adaptive timingWeight.
     * The timing weight is multiplied by it at each timing update, up to 1. As delay is weighted (1 - timingWeight) (see
     * {@link #getTimingWeight()}), a multiplier greater than 1 puts less weight on delay in later routing iterations.
     * Currently, the default timingMultiplier is 1.
     * Can be modified by using "--timingMultiplier" option, e.g. "--timingMultiplier 1.02".
     * @param timingMultiplier A multiplier greater than 1 to increase timingWeight along routing iterations.
     */
    public void setTimingMultiplier(float timingMultiplier) {
        if (timingMultiplier < 1)
            throw new IllegalArgumentException("ERROR: timingMultiplier cannot be less than 1.");
        this.timingMultiplier = timingMultiplier;
    }

    /**
     * Gets the sharing exponent that discourages resource sharing for timing-driven routing of critical connections.
     * It is no less than 0. Default: 2.
     * Can be modified by using "--shareExponent" option, e.g. "--shareExponent 4".
     * @return The sharing exponent that discourages resource sharing for timing-driven routing of critical connections.
     */
    public float getShareExponent() {
        return shareExponent;
    }

    /**
     * Sets the sharing exponent that discourages resource sharing for timing-driven routing of critical connections.
     * It is no less than 0. Default: 2.
     * Can be modified by using "--shareExponent" option, e.g. "--shareExponent 4".
     * @param shareExponent The sharing exponent that discourages resource sharing for timing-driven routing of critical connections.
     */
    public void setShareExponent(float shareExponent) {
        if (shareExponent < 0)
            throw new IllegalArgumentException("ERROR: shareExponent cannot be negative.");
        this.shareExponent = shareExponent;
    }

    /**
     * Gets the criticality exponent that is used in calculating connections' criticalities to
     * spread the criticalities of less critical connections and more critical connections apart.
     * A connection's criticality is what weighs its delay against its congestion and wirelength (see
     * {@link #getTimingWeight()}): the lower the exponent, the more critical a near-critical connection, and so the
     * lower the critical path delay, at the cost of wirelength and runtime. E.g. on four UltraScale+ designs (bnn,
     * optical-flow, boom_medium_routed and vtr_mcml), 2 with a timing weight of 0 gave a critical path delay about 2.6%
     * lower than the defaults, for 1.5% more wirelength and 1.23 times the routing time; 1.25 with a timing weight of 0,
     * about 4.6% lower, for 4.5% more wirelength and 1.65 times the routing time.
     * It should be at least 1. Default: 3.
     * Can be modified by using "--criticalityExponent" option, e.g. "--criticalityExponent 5".
     * @return The criticality exponent.
     */
    public float getCriticalityExponent() {
        return criticalityExponent;
    }

    /**
     * Sets the criticality exponent that is used in calculating connections' criticalities to
     * spread the criticalities of less critical connections and more critical connections apart
     * (see {@link #getCriticalityExponent()}).
     * It should be at least 1. Default: 3.
     * Can be modified by using "--criticalityExponent" option, e.g. "--criticalityExponent 5".
     * @param criticalityExponent
     */
    public void setCriticalityExponent(float criticalityExponent) {
        if (criticalityExponent < 1)
            throw new IllegalArgumentException("ERROR: criticalityExponent cannot be less than 1.");
        this.criticalityExponent = criticalityExponent;
    }

    /**
     * Gets the criticality threshold for re-routing critical connections.
     * It should be within (0.5, 0.99). A greater value means less critical connections to be ripped up and re-routed.
     * Default: 0.85. Can be modified by using "--minRerouteCriticality" option, e.g. "--minRerouteCriticality 0.9".
     * @return The criticality threshold.
     */
    public float getMinRerouteCriticality() {
        return minRerouteCriticality;
    }

    /**
     * Sets the criticality threshold for re-routing critical connections.
     * It should be within (0.5, 0.99). A greater value means less critical connections to be ripped up and re-routed.
     * Default: 0.85. Can be modified by using "--minRerouteCriticality" option, e.g. "--minRerouteCriticality 0.9".
     * @param minRerouteCriticality
     */
    public void setMinRerouteCriticality(float minRerouteCriticality) {
        if (minRerouteCriticality <= 0.5)
            throw new IllegalArgumentException("ERROR: minRerouteCriticality cannot be less than 0.5.");
        this.minRerouteCriticality = minRerouteCriticality;
    }

    /**
     * Gets the maximum percentage of critical connections that should be re-routed.
     * It should be greater than 0. Default: 3.
     * Can be modified by using "--reroutePercentage" option, e.g. "--reroutePercentage 5".
     * @return The maximum percentage of critical connections to re-route.
     */
    public short getReroutePercentage() {
        return reroutePercentage;
    }

    /**
     * Sets the maximum percentage of critical connections that should be re-routed.
     * It should be greater than 0. Default: 3.
     * Can be modified by using "--reroutePercentage" option, e.g. "--reroutePercentage 5".
     * @param reroutePercentage
     */
    public void setReroutePercentage(short reroutePercentage) {
        if (reroutePercentage < 0)
            throw new IllegalArgumentException("ERROR: reroutePercentage cannot be negative.");
        this.reroutePercentage = reroutePercentage;
    }

    /**
     * Gets the initial present congestion cost penalty factor.
     * It should be greater than 0. Default: 2.
     * Can be modified by using "--initialPresentCongestionFactor" option, e.g. "--initialPresentCongestionFactor 1".
     * @return The initial present congestion cost penalty factor.
     */
    public float getInitialPresentCongestionFactor() {
        return initialPresentCongestionFactor;
    }

    /**
     * Sets the initial present congestion cost penalty factor.
     * It should be greater than 0. Default: 2.
     * Can be modified by using "--initialPresentCongestionFactor" option, e.g. "--initialPresentCongestionFactor 1".
     * @param initialPresentCongestionFactor The value to set.
     */
    public void setInitialPresentCongestionFactor(float initialPresentCongestionFactor) {
        if (initialPresentCongestionFactor < 0)
            throw new IllegalArgumentException("ERROR: initialPresentCongesFactor cannot be negative.");
        this.initialPresentCongestionFactor = initialPresentCongestionFactor;
    }

    /**
     * Gets the present congestion factor multiplier.
     * It should be greater than 1. Default: 1.3.
     * Can be modified by using "--presentCongestionMultiplier" option, e.g. "--presentCongestionMultiplier 3".
     * @return The present congestion factor multiplier.
     */
    public float getPresentCongestionMultiplier() {
        return presentCongestionMultiplier;
    }

    /**
     * Checks if the present congestion multiplier was set, e.g. by the "--presentCongestionMultiplier"
     * option, rather than left to its default, which may then depend on the device.
     * @return True, if it was set.
     */
    public boolean isPresentCongestionMultiplierSet() {
        return presentCongestionMultiplierSet;
    }

    /**
     * Sets the present congestion factor multiplier.
     * It should be greater than 1. Default: 1.3.
     * Can be modified by using "--presentCongestionMultiplier" option, e.g. "--presentCongestionMultiplier 3".
     * @param presentCongestionMultiplier
     */
    public void setPresentCongestionMultiplier(float presentCongestionMultiplier) {
        if (presentCongestionMultiplier <= 1)
            throw new IllegalArgumentException("ERROR: the present congestion factor multiplier cannot be less than 1.");
        this.presentCongestionMultiplier = presentCongestionMultiplier;
        presentCongestionMultiplierSet = true;
    }

    /**
     * Gets the max present congestion factor that should prevent accuracy loss.
     * This value is computed by {@link #setWirelengthWeight(float)}.
     * @return The maximum present congestion factor.
     */
    public float getMaxPresentCongestionFactor() {
        return maxPresentCongestionFactor;
    }

    /**
     * Gets the historical congestion cost penalty factor.
     * It should be greater than 0. Default: 1.
     * Can be modified by using "--historicalCongestionFactor" option, e.g. "--historicalCongestionFactor 2".
     * @return The historical congestion cost penalty factor.
     */
    public float getHistoricalCongestionFactor() {
        return historicalCongestionFactor;
    }

    /**
     * Sets the historical congestion cost penalty factor.
     * It should be greater than 0. Default: 1.
     * Can be modified by using "--historicalCongestionFactor" option, e.g. "--historicalCongestionFactor 2".
     * @param historicalCongestionFactor
     */
    public void setHistoricalCongestionFactor(float historicalCongestionFactor) {
        if (historicalCongestionFactor <= 0)
            throw new IllegalArgumentException("ERROR: historicalCongestionFactor cannot be less than 0.");
        this.historicalCongestionFactor = historicalCongestionFactor;
    }

    /**
     * Checks if the router should run in the timing-driven mode.
     * Default: true.
     * For wirelength-driven routing only, please use "--nonTimingDriven" option to disable timing-driven routing.
     * @return true, if the router runs in the timing-driven mode.
     */
    public boolean isTimingDriven() {
        return timingDriven;
    }

    /**
     * Sets timingDriven.
     * Default: true.
     * For wirelength-driven routing only, please use "--nonTimingDriven" option to disable timing-driven routing.
     * @param timingDriven
     */
    public void setTimingDriven(boolean timingDriven) {
        this.timingDriven = timingDriven;
    }

    /**
     * Prints a warning that an option is deprecated and will be removed in the next release.
     * @param option The option, e.g. --clkRouteTiming.
     */
    private static void warnDeprecated(String option) {
        System.out.println("WARNING: RWRoute option '" + option + "' is deprecated and will be removed in the next release.");
    }

    /**
     * Gets the clock enable net timing data file.
     * The file can be generated by running Vivado with the Tcl script provided under $RAPIDWRIGHT_PATH/tcl/rwroute.
     * Default: null.
     * Can be modified by using "--clkRouteTiming" option, e.g. "--clkRouteTiming $RAPIDWRIGHT_PATH/ceroute.txt".
     * @return The name of the clock enable net timing data file, or null if not set.
     * @deprecated Clock route templates are routing templates and legacy estimates rather than timing;
     * they will be removed in the next release.
     */
    @Deprecated
    public String getClkRouteTiming() {
        return clkRouteTiming;
    }

    /**
     * Sets the clock enable net timing data file.
     * The file can be generated by running Vivado with the Tcl script provided under $RAPIDWRIGHT_PATH/tcl/rwroute.
     * Default: null.
     * Can be modified by using "--clkRouteTiming" option, e.g. "--clkRouteTiming $RAPIDWRIGHT_PATH/clkroute.txt".
     * @param clkRouteTiming
     * @deprecated Clock route templates are routing templates and legacy estimates rather than timing;
     * they will be removed in the next release.
     */
    @Deprecated
    public void setClkRouteTiming(String clkRouteTiming) {
        if (clkRouteTiming != null) {
            warnDeprecated("--clkRouteTiming");
        }
        this.clkRouteTiming = clkRouteTiming;
    }

    /**
     * Gets the critical path delay pessimism factor a.
     * It should be greater than 0.99. Default: 1.03.
     * Can be modified by using "--pessimismA" option, e.g. "--pessimismA 1.05".
     * @return pessimismA
     * @deprecated The pessimism factors of the critical path delay will be removed in the next release.
     */
    @Deprecated
    public float getPessimismA() {
        return pessimismA;
    }

    /**
     * Sets the critical path delay pessimism factor a.
     * It should be greater than 0.99. Default: 1.03.
     * Can be modified by using "--pessimismA" option, e.g. "--pessimismA 1.05".
     * @param pessimismA
     * @deprecated The pessimism factors of the critical path delay will be removed in the next release.
     */
    @Deprecated
    public void setPessimismA(float pessimismA) {
        if (pessimismA < 0.99)
            throw new IllegalArgumentException("ERROR: pessimismA cannot be less than 0.99");
        warnDeprecated("--pessimismA");
        this.pessimismA = pessimismA;
    }

    /**
     * Gets critical path delay factor b.
     * It should be greater than 0. Default: 100.
     * Can be modified by using "--pessimismB" option, e.g. "--pessimismB 50".
     * @return pessimismB
     * @deprecated The pessimism factors of the critical path delay will be removed in the next release.
     */
    @Deprecated
    public short getPessimismB() {
        return pessimismB;
    }

    /**
     * Gets the flag indicating if the design returned after routing should be
     * marked out of context. Default: false.
     * 
     * @return True if the flag is set, false otherwise.
     */
    public boolean getExportOutOfContext() {
        return exportOutOfContext;
    }

    /**
     * Gets the flag indicating if LUT pin swapping is enabled.
     * Default: false.
     *
     * @return True if the flag is set, false otherwise.
     */
    public boolean isLutPinSwapping() {
        return lutPinSwapping;
    }

    /**
     * Gets the flag indicating if LUT routethrus are enabled.
     * Default: false.
     *
     * @return True if the flag is set, false otherwise.
     */
    public boolean isLutRoutethru() {
        return lutRoutethru;
    }

    /**
     * Gets the flag indicating if GND to VCC inversion for LUT inputs is enabled.
     * Default: true.
     *
     * @return True if the flag is set, false otherwise.
     */
    public boolean isInvertGndToVccForLutInputs() {
        return invertGndToVccForLutInputs;
    }

    /**
     * Sets critical path delay pessimism factor b. It should be greater than 0.
     * Default: 100. Can be modified by using "--pessimismB" option, e.g.
     * "--pessimismB 50".
     * 
     * @param pessimismB
     * @deprecated The pessimism factors of the critical path delay will be removed in the next release.
     */
    @Deprecated
    public void setPessimismB(short pessimismB) {
        if (pessimismB < 0)
            throw new IllegalArgumentException("ERROR: pessimismB cannot be negative.");
        warnDeprecated("--pessimismB");
        this.pessimismB = pessimismB;
    }

    /**
     * Always false: no nodes are masked.
     * @return false
     * @deprecated The "--maskNodesCrossRCLK" option has no effect and will be removed in the next
     *             release: the timing model times the nodes that cross an RCLK row.
     */
    @Deprecated
    public boolean isMaskNodesCrossRCLK() {
        return false;
    }

    /**
     * Has no effect other than a warning, see {@link #isMaskNodesCrossRCLK()}.
     * @param maskNodesCrossRCLK Ignored.
     * @deprecated The "--maskNodesCrossRCLK" option has no effect and will be removed in the next
     *             release: the timing model times the nodes that cross an RCLK row.
     */
    @Deprecated
    public void setMaskNodesCrossRCLK(boolean maskNodesCrossRCLK) {
        if (maskNodesCrossRCLK) {
            System.out.println("WARNING: RWRoute option '--maskNodesCrossRCLK' has no effect and will be removed in"
                    + " the next release: the timing model times the nodes that cross an RCLK row.");
        }
    }

    /**
     * Checks if the timing lookahead of a connection that crosses SLRs charges, for each SLR left to
     * cross, the delay of the cheapest super long line (SLL) crossing of the device (see
     * {@link com.xilinx.rapidwright.timing.family.SlrModel}). By default it charges that delay or, if
     * less, the delay per row of the rows that an SLL spans (e.g. on Versal, 75 rows at about 5.6 ps
     * per row against an SLL crossing of about 270 ps; on UltraScale+, 60 rows at about 6.3 ps against
     * about 750 ps), so that it never exceeds the delay of a crossing; this option always charges the
     * crossing's, which also never exceeds it and is the tighter of the two on UltraScale+.
     * Default: false. Can be modified by adding "--sllLookahead" to the arguments.
     * @return true, if the lookahead charges the SLL delay per SLR crossing.
     */
    public boolean isSllLookahead() {
        return sllLookahead;
    }

    /**
     * Sets whether the timing lookahead charges the cheapest SLL delay per SLR crossing (see
     * {@link #isSllLookahead()}).
     * Default: false. Can be modified by adding "--sllLookahead" to the arguments.
     * @param sllLookahead True to charge the SLL delay.
     */
    public void setSllLookahead(boolean sllLookahead) {
        this.sllLookahead = sllLookahead;
    }

    /**
     * Checks if U-turn nodes at the device boundaries are considered to be used.
     * If the design is placed near the device boundaries, U-turn nodes should be considered to be used. Otherwise, there could be routability problems.
     * Default: false. Can be modified by adding "--useUTurnNodes" to the arguments.
     * @return true, if U-turn nodes are considered to be used
     */
    public boolean isUseUTurnNodes() {
        return useUTurnNodes;
    }

    /**
     * Sets useUTurnNodes.
     * If the design is placed near the device boundaries, U-turn nodes should be considered to be used. Otherwise, there could be routability problems.
     * Default: false. Can be modified by adding "--useUTurnNodes" to the arguments.
     * @param useUTurnNodes A flag to indicate if U-turn nodes are considered to be used for routing.
     */
    public void setUseUTurnNodes(boolean useUTurnNodes) {
        this.useUTurnNodes = useUTurnNodes;
    }

    /**
     * Checks if verbose is enabled.
     * If enabled, there will be more info in the routing log file regarding design netlist, routing statistics, and timing report.
     * Default: false. Can be modified by adding "--verbose" to the arguments.
     * @return true, if verbose is enabled.
     */
    public boolean isVerbose() {
        return verbose;
    }

    /**
     * Gets printConnectionSpan value.
     * The router calculates connection span statistics during the initialization.
     * Default: false.
     * @return True if connection span statistics are printed.
     */
    public boolean isPrintConnectionSpan() {
        return printConnectionSpan;
    }

    /**
     * Sets printConnectionSpan.
     * The router calculates connection span statistics during the initialization.
     * Default: false.
     * @param printConnectionSpan true, to print out connection span statistics.
     */
    public void setPrintConnectionSpan(boolean printConnectionSpan) {
        this.printConnectionSpan = printConnectionSpan;
    }

    /**
     * Sets a flag indicating the design should be exported as out of context.
     * Default: false.
     * 
     * @param exportOutOfContext true to export design as out of context.
     */
    public void setExportDesignOutOfContext(boolean exportOutOfContext) {
        this.exportOutOfContext = exportOutOfContext;
    }

    /**
     * Sets a flag indicating LUT pins can be swapped.
     * Default: false.
     *
     * @param lutPinSwapping true to enable LUT pin swapping.
     */
    public void setLutPinSwapping(boolean lutPinSwapping) {
        this.lutPinSwapping = lutPinSwapping;
    }

    /**
     * Sets a flag indicating LUT routethrus will be considered.
     * Default: false.
     *
     * @param lutRoutethru true to enable LUT pin swapping.
     */
    public void setLutRoutethru(boolean lutRoutethru) {
        this.lutRoutethru = lutRoutethru;
    }

    /**
     * Sets the flag for enabling GND to VCC inversion for LUT inputs.
     * Default: true.
     *
     * @param invertGndToVccForLutInputs true to enableGND to VCC inversion for LUT inputs.
     */
    public void setInvertGndToVccForLutInputs(boolean invertGndToVccForLutInputs) {
        this.invertGndToVccForLutInputs = invertGndToVccForLutInputs;
    }

    /**
     * Sets verbose.
     * If true, there will be more info in the routing log file regarding design netlist, routing statistics, and timing report.
     * Default: false. Can be modified by adding "--verbose" to the arguments.
     * @param verbose true to print more info in the routing log file.
     */
    public void setVerbose(boolean verbose) {
        this.verbose = verbose;
    }

    /** Checks if the hybrid updating strategy (HUS) is enabled.
     *  HUS will, once its user-configurable thresholds are met, slow down the growth of present costs of used nodes and
     *  instead increases the growth of overused nodes' historical costs.
     *  Default: false.
     */
    public boolean isHus() {
        return hus;
    }

    /**
     * Sets whether hybrid updating strategy (HUS) is enabled.
     * HUS will, once its user-configurable thresholds are met, slow down the growth of present costs of used nodes and
     *  instead increases the growth of overused nodes' historical costs.
     * Default: false.
     * @param hus true to enable the hybrid updating strategy (HUS)
     */
    public void setHus(boolean hus) {
        this.hus = hus;
    }

    /**
     * Gets the value of alpha in the hybrid updating strategy (HUS)
     * Default: 1.1
     * @return the value of alpha in the hybrid updating strategy (HUS)
     */
    public float getHusAlpha() {
        return husAlpha;
    }

    /**
     * Sets the value of alpha in the hybrid updating strategy (HUS)
     * Default: 1.1
     * @param husAlpha the value of alpha in the hybrid updating strategy (HUS)
     */
    public void setHusAlpha(float husAlpha) {
        this.husAlpha = husAlpha;
    }

    /**
     * Gets the value of beta in the hybrid updating strategy (HUS)
     * Default: 2.0
     * @return the value of beta in the hybrid updating strategy (HUS)
     */
    public float getHusBeta() {
        return husBeta;
    }

    /**
     * Sets the value of beta in the hybrid updating strategy (HUS)
     * Default: 2.0
     * @param husBeta the value of beta in the hybrid updating strategy (HUS)
     */
    public void setHusBeta(float husBeta) {
        this.husBeta = husBeta;
    }

    /**
     * Gets the threshold (number of overused nodes at the end of routing iteration 1 divided by
     * total number of connections to be routed) above which a design is congested enough to consider HUS
     * Default: 0.5
     * @return the threshold for determining whether a design is congested enough to consider HUS
     */
    public float getHusInitialCongestedThreshold() {
        return husInitialCongestedThreshold;
    }

    /**
     * Sets the threshold (number of overused nodes at the end of routing iteration 1 divided by
     * total number of connections to be routed) above which a design is congested enough to consider HUS
     * Default: 0.5
     * @param husInitialCongestedThreshold the threshold for determining whether a design is congested enough to consider HUS
     */
    public void setHusInitialCongestedThreshold(float husInitialCongestedThreshold) {
        this.husInitialCongestedThreshold = husInitialCongestedThreshold;
    }

    /**
     * Gets the threshold (number of congested connections at the end of the routing iteration divided by
     * total number of connections to be routed) below which HUS will be activated
     * Default: 0.4
     * @return the threshold for determining whether to activate HUS
     */
    public float getHusActivateThreshold() {
        return husActivateThreshold;
    }

    /**
     * Sets the threshold (number of congested connections at the end of the routing iteration divided by
     * total number of connections to be routed) below which HUS will be activated
     * Default: 0.4
     * @param husActivateThreshold the threshold for determining whether to activate HUS
     */
    public void setHusActivateThreshold(float husActivateThreshold) {
        this.husActivateThreshold = husActivateThreshold;
    }

    /**
     * Sets the PBlock (e.g. SLICE_X0Y0:SLICE_X60Y119) which RWRoute must route within.
     * Default: null (no PBlock)
     * @param pblock String describing the PBlock which RWRoute must route within.
     */
    public void setPBlock(String pblock) {
        this.pblock = pblock;
    }

    /**
     * Gets the PBlock (e.g. SLICE_X0Y0:SLICE_X60Y119) which RWRoute must route within.
     * Default: null (no PBlock)
     * @return String describing the PBlock which RWRoute must route within.
     */
    public String getPBlock() {
        return pblock;
    }

    @Override
    public String toString() {
        StringBuilder s = new StringBuilder();
        s.append(MessageGenerator.formatString("Router Configuration\n"));
        s.append(MessageGenerator.formatString("Max routing iterations: ", maxIterations));
        s.append(MessageGenerator.formatString("Timing-driven: ", timingDriven));
        s.append(MessageGenerator.formatString("Use bounding boxes: ", isUseBoundingBox()));
        if (isUseBoundingBox()) {
            s.append(MessageGenerator.formatString("Bounding box extension X: ", boundingBoxExtensionX));
            s.append(MessageGenerator.formatString("Bounding box extension Y: ", boundingBoxExtensionY));
            if (isEnlargeBoundingBox()) {
                s.append(MessageGenerator.formatString("Enlarge bounding box: ", isEnlargeBoundingBox()));
                s.append(MessageGenerator.formatString("Extension X increment: ", extensionXIncrement));
                s.append(MessageGenerator.formatString("Extension Y increment: ", extensionYIncrement));
            } else {
                s.append(MessageGenerator.formatString("Fixed bounding box: ", !isEnlargeBoundingBox()));
            }
        }
        s.append(MessageGenerator.formatString("Wirelength-driven weight: ", wirelengthWeight));
        if (timingDriven) {
            s.append(MessageGenerator.formatString("Sharing exponent: ", shareExponent));
            s.append(MessageGenerator.formatString("Timing-driven weight: ", timingWeight));
            s.append(MessageGenerator.formatString("Timing-driven mult fac: ", timingMultiplier));
            s.append(MessageGenerator.formatString("Criticality exponent: ", criticalityExponent));
            s.append(MessageGenerator.formatString("Reroute criticality threshold:", minRerouteCriticality));
            s.append(MessageGenerator.formatString("Reroute percentage: ", reroutePercentage));
            s.append(MessageGenerator.formatString("PessimismA: ", pessimismA));
            s.append(MessageGenerator.formatString("PessimismB: ", pessimismB));
        }
        if (sllLookahead) {
            s.append(MessageGenerator.formatString("SLL lookahead: ", sllLookahead));
        }
        s.append(MessageGenerator.formatString("Include U-turn nodes: ", useUTurnNodes));
        s.append(MessageGenerator.formatString("Initial present congestion factor: ", initialPresentCongestionFactor));
        s.append(MessageGenerator.formatString("Present congestion multiplier: ", presentCongestionMultiplier));
        s.append(MessageGenerator.formatString("Historical congestion factor: ", historicalCongestionFactor));
        s.append(MessageGenerator.formatString("LUT pin swapping: ", isLutPinSwapping()));
        s.append(MessageGenerator.formatString("LUT routethrus: ", isLutRoutethru()));
        s.append(MessageGenerator.formatString("Use Hybrid Updating Strategy: ", isHus()));
        if (isHus()) {
            s.append(MessageGenerator.formatString("HUS alpha: ", husAlpha));
            s.append(MessageGenerator.formatString("HUS beta: ", husBeta));
            s.append(MessageGenerator.formatString("HUS initial congested threshold: ", husInitialCongestedThreshold));
            s.append(MessageGenerator.formatString("HUS activate threshold: ", husActivateThreshold));
        }

        return s.toString();
    }
}
