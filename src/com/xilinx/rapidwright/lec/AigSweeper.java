/*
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

package com.xilinx.rapidwright.lec;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Sound structural cut-point abstraction and bottom-up functional equivalence
 * sweeping (FRAIG) with counterexample-guided abstraction refinement (CEGAR).
 *
 * <p>When a local optimization rewrites a handful of LUTs inside a wide
 * combinational cone (hundreds of inputs, thousands of AIG nodes), almost all
 * upstream subcones are already structurally shared in the unified {@link Aig}
 * and almost all downstream logic is structurally isomorphic once the rewritten
 * internal node is merged with its reference counterpart.
 *
 * <p>This sweeper exploits both properties with 100% mathematical soundness:
 * <ol>
 * <li><b>Structural cut-point abstraction:</b> Maximal shared AIG nodes at the
 * frontier of the non-shared difference region are replaced with fresh
 * unconstrained cut-variables. Because free cut-variables over-approximate the
 * reachable upstream combinations, an UNSAT proof on the abstracted miter
 * implies UNSAT on the original cones.</li>
 * <li><b>Bottom-up FRAIG sweeping:</b> Within the abstracted cone, 256-bit
 * deterministic simulation detects candidate functionally equivalent internal
 * node pairs between REF and IMP. Each candidate pair is verified by a bounded
 * local SAT miter before merging. Once an IMP node is proven equivalent to a
 * REF node, structural hashing collapses all isomorphic downstream logic in
 * constant time per node, and the proven equivalence is cached for subsequent
 * cones.</li>
 * <li><b>CEGAR refinement:</b> If the final abstracted miter is SAT and depends
 * on internal cut-variables, the counterexample may be spurious due to upstream
 * correlations. Active cut-variables are peeled back toward the primary inputs
 * and re-checked until either UNSAT is proven, a verified counterexample over
 * original primary inputs is found, or the timeout is reached.</li>
 * </ol>
 */
class AigSweeper {

    private static final String CUT_PREFIX = "$cut_";

    private static final int MIN_NODES_FOR_INTERNAL_FRAIG = 32;

    private static final int MIN_INPUTS_FOR_INTERNAL_FRAIG = 16;

    private static final int MAX_CANDS_PER_BUCKET = 6;

    private static final int MAX_SWEEP_SAT_CALLS_PER_ROUND = 256;

    private static final int MAX_CAND_CONE_NODES = 4096;

    private static final double PER_CUTPOINT_TIMEOUT_SEC = 1.0;

    private static final int[] PEEL_DEPTHS = new int[] { 4, 16, Integer.MAX_VALUE };

    private final Aig aig;

    private final AigSupport support;

    /**
     * Cross-cone cache of unconditionally proven internal equivalences in the
     * original {@link Aig}: maps {@code origNode -> canonOrigLit} with
     * {@code Aig.nodeOf(canonOrigLit) < origNode}, guaranteeing acyclicity.
     */
    private final Map<Integer, Integer> provenEquiv = new HashMap<>();

    private long solveCount;

    private double solveSeconds;

    private int sweptCutPoints;

    private int sweptCones;

    AigSweeper(Aig aig, AigSupport support) {
        this.aig = aig;
        this.support = support;
    }

    /**
     * Decides equivalence of {@code litRef} and {@code litImp} using cut-point
     * abstraction, bottom-up functional sweeping, and CEGAR refinement.
     */
    SatMiter.Result solve(int litRef, int litImp, double timeoutSec) {
        int rRef = resolve(litRef);
        int rImp = resolve(litImp);
        if (rRef == rImp) {
            sweptCones++;
            return new SatMiter.Result(SatMiter.Outcome.EQUIVALENT, null);
        }
        if (rRef == Aig.not(rImp)) {
            return new SatMiter.Result(SatMiter.Outcome.DIFFERENT,
                    allZeroCounterExample(litRef, litImp));
        }

        long deadlineNs = System.nanoTime() + (long) (Math.max(0.01, timeoutSec) * 1e9);

        Set<Integer> refSet = collectReachableNodes(rRef);
        Set<Integer> impSet = collectReachableNodes(rImp);
        Set<Integer> sharedSet = new HashSet<>();
        for (Integer n : refSet) {
            if (impSet.contains(n)) {
                sharedSet.add(n);
            }
        }

        // Initial cut frontier: internal shared AND nodes that directly feed a
        // non-shared node (or appear as a root).
        Set<Integer> cutSet = computeInitialCutFrontier(rRef, rImp, refSet, impSet, sharedSet);
        Set<Integer> expandedCuts = new HashSet<>();

        for (int cegarRound = 0; cegarRound <= PEEL_DEPTHS.length; cegarRound++) {
            double remSec = (deadlineNs - System.nanoTime()) / 1e9;
            if (remSec <= 0.0) {
                return new SatMiter.Result(SatMiter.Outcome.TIMEOUT, null);
            }

            // Re-resolve roots in case earlier rounds cached new equivalences.
            rRef = resolve(litRef);
            rImp = resolve(litImp);
            if (rRef == rImp) {
                sweptCones++;
                return new SatMiter.Result(SatMiter.Outcome.EQUIVALENT, null);
            }
            if (rRef == Aig.not(rImp)) {
                return new SatMiter.Result(SatMiter.Outcome.DIFFERENT,
                        allZeroCounterExample(litRef, litImp));
            }

            RoundOutcome outcome = runAbstractionRound(
                    litRef, litImp, rRef, rImp, cutSet, deadlineNs);
            if (outcome.result != null) {
                if (outcome.result.getOutcome() == SatMiter.Outcome.EQUIVALENT) {
                    sweptCones++;
                }
                return outcome.result;
            }
            if (cegarRound >= PEEL_DEPTHS.length || outcome.usedCuts.isEmpty()) {
                return new SatMiter.Result(SatMiter.Outcome.TIMEOUT, null);
            }
            peelCuts(cutSet, expandedCuts, outcome.usedCuts, sharedSet, PEEL_DEPTHS[cegarRound]);
        }
        return new SatMiter.Result(SatMiter.Outcome.TIMEOUT, null);
    }

    private static final class RoundOutcome {
        final SatMiter.Result result;
        final Set<Integer> usedCuts;

        RoundOutcome(SatMiter.Result result, Set<Integer> usedCuts) {
            this.result = result;
            this.usedCuts = usedCuts;
        }
    }

    private RoundOutcome runAbstractionRound(int origLitRef, int origLitImp,
            int rRef, int rImp, Set<Integer> cutSet, long deadlineNs) {
        Set<Integer> activeRef = new HashSet<>();
        Set<Integer> activeImp = new HashSet<>();
        Set<Integer> activePis = new HashSet<>();
        Set<Integer> activeCuts = new HashSet<>();
        collectActiveAboveCuts(rRef, cutSet, activeRef, activePis, activeCuts);
        collectActiveAboveCuts(rImp, cutSet, activeImp, activePis, activeCuts);

        List<Integer> bothNodes = new ArrayList<>();
        List<Integer> refOnlyNodes = new ArrayList<>();
        List<Integer> impOnlyNodes = new ArrayList<>();
        for (Integer n : activeRef) {
            if (activeImp.contains(n)) {
                bothNodes.add(n);
            } else {
                refOnlyNodes.add(n);
            }
        }
        for (Integer n : activeImp) {
            if (!activeRef.contains(n)) {
                impOnlyNodes.add(n);
            }
        }
        Collections.sort(bothNodes);
        Collections.sort(refOnlyNodes);
        Collections.sort(impOnlyNodes);

        int totalActive = bothNodes.size() + refOnlyNodes.size() + impOnlyNodes.size()
                + activePis.size() + activeCuts.size();
        LocalSweepGraph lg = new LocalSweepGraph(Math.max(64, totalActive * 2));

        // Add original PIs first, then internal cut-variables (sorted for determinism).
        List<Integer> sortedPis = new ArrayList<>(activePis);
        Collections.sort(sortedPis);
        for (int piNode : sortedPis) {
            String name = aig.getPiName(aig.getPiIndex(piNode));
            int localLit = lg.addPi(name, piNode, false);
            lg.origToLocal.put(piNode, localLit);
        }
        List<Integer> sortedCuts = new ArrayList<>(activeCuts);
        Collections.sort(sortedCuts);
        for (int cutNode : sortedCuts) {
            int localLit = lg.addPi(freshCutName(lg, cutNode), cutNode, true);
            lg.origToLocal.put(cutNode, localLit);
        }

        // Seed signature buckets with constant FALSE and all local inputs.
        Map<SigKey, List<Integer>> buckets = new HashMap<>();
        lg.addToBuckets(buckets, Aig.FALSE);
        for (int piNode : sortedPis) {
            lg.addToBuckets(buckets, lg.origToLocal.get(piNode));
        }
        for (int cutNode : sortedCuts) {
            lg.addToBuckets(buckets, lg.origToLocal.get(cutNode));
        }

        // Build shared-active and REF-only nodes without SAT calls, populating buckets.
        for (int n : bothNodes) {
            int localLit = lg.buildAndFromOrig(aig, this, n);
            lg.origToLocal.put(n, localLit);
            lg.recordLocalOrigIfAbsent(Aig.nodeOf(localLit), n);
            lg.addToBuckets(buckets, localLit);
        }
        for (int n : refOnlyNodes) {
            int localLit = lg.buildAndFromOrig(aig, this, n);
            lg.origToLocal.put(n, localLit);
            lg.recordLocalOrigIfAbsent(Aig.nodeOf(localLit), n);
            lg.addToBuckets(buckets, localLit);
        }

        boolean doFraig = (refOnlyNodes.size() + impOnlyNodes.size() >= MIN_NODES_FOR_INTERNAL_FRAIG)
                || (sortedPis.size() + sortedCuts.size() >= MIN_INPUTS_FOR_INTERNAL_FRAIG);
        int localSatCalls = 0;

        // Process IMP-only nodes bottom-up. Once an internal node merges with a
        // REF node, all isomorphic downstream IMP nodes collapse via strashing.
        for (int n : impOnlyNodes) {
            int prevNodeCount = lg.localAig.getNodeCount();
            int newLit = lg.buildAndFromOrig(aig, this, n);
            boolean wasNew = lg.localAig.getNodeCount() > prevNodeCount;
            if (!wasNew) {
                // Structural hash hit onto an existing node in localAig!
                lg.origToLocal.put(n, newLit);
                if (Aig.nodeOf(newLit) == 0) {
                    recordEquiv(Aig.litOf(n), newLit);
                } else {
                    Integer matchedOrig = lg.localNodeToOrig.get(Aig.nodeOf(newLit));
                    if (matchedOrig != null) {
                        recordEquiv(Aig.litOf(n), Aig.litOf(matchedOrig) ^ (newLit & 1));
                    }
                }
                continue;
            }

            if (doFraig && localSatCalls < MAX_SWEEP_SAT_CALLS_PER_ROUND) {
                double remSec = (deadlineNs - System.nanoTime()) / 1e9;
                if (remSec > 0.05) {
                    int remainingCalls = MAX_SWEEP_SAT_CALLS_PER_ROUND - localSatCalls;
                    int merged = tryMergeWithBucket(lg, buckets, n, newLit, deadlineNs, remainingCalls);
                    localSatCalls += lg.lastAttemptedCount;
                    if (merged >= 0) {
                        lg.origToLocal.put(n, merged);
                        continue;
                    }
                }
            }

            lg.origToLocal.put(n, newLit);
            lg.recordLocalOrigIfAbsent(Aig.nodeOf(newLit), n);
            lg.addToBuckets(buckets, newLit);
        }

        int localRef = lg.mapOrigLit(rRef);
        int localImp = lg.mapOrigLit(rImp);

        if (localRef == localImp) {
            return new RoundOutcome(new SatMiter.Result(SatMiter.Outcome.EQUIVALENT, null),
                    Collections.<Integer>emptySet());
        }

        AigSupport localSupport = new AigSupport(lg.localAig);
        if (localRef == Aig.not(localImp)) {
            Set<Integer> usedCuts = findUsedCuts(lg, localSupport, localRef, localImp);
            if (usedCuts.isEmpty()) {
                return new RoundOutcome(new SatMiter.Result(SatMiter.Outcome.DIFFERENT,
                        allZeroCounterExample(origLitRef, origLitImp)),
                        Collections.<Integer>emptySet());
            }
            return new RoundOutcome(null, usedCuts);
        }

        double remSec = (deadlineNs - System.nanoTime()) / 1e9;
        if (remSec <= 0.0) {
            return new RoundOutcome(new SatMiter.Result(SatMiter.Outcome.TIMEOUT, null),
                    Collections.<Integer>emptySet());
        }

        SatMiter localMiter = new SatMiter(lg.localAig, localSupport);
        SatMiter.Result res = localMiter.solve(localRef, localImp, remSec);
        solveCount += localMiter.getSolveCount();
        solveSeconds += localMiter.getSolveSeconds();

        if (res.getOutcome() == SatMiter.Outcome.EQUIVALENT) {
            return new RoundOutcome(res, Collections.<Integer>emptySet());
        }
        if (res.getOutcome() == SatMiter.Outcome.TIMEOUT) {
            return new RoundOutcome(res, Collections.<Integer>emptySet());
        }

        // SAT on the abstracted miter: check whether any internal cut-variable
        // is in the support of the differing miter.
        Set<Integer> usedCuts = findUsedCuts(lg, localSupport, localRef, localImp);
        if (usedCuts.isEmpty()) {
            Map<String, Boolean> fullCex = buildVerifiedOriginalCounterExample(
                    origLitRef, origLitImp, res.getCounterExample());
            if (fullCex != null) {
                return new RoundOutcome(
                        new SatMiter.Result(SatMiter.Outcome.DIFFERENT, fullCex),
                        Collections.<Integer>emptySet());
            }
            return new RoundOutcome(new SatMiter.Result(SatMiter.Outcome.TIMEOUT, null),
                    Collections.<Integer>emptySet());
        }
        return new RoundOutcome(null, usedCuts);
    }

    /**
     * Generates a fresh cut-variable name that does not collide with any
     * primary input in either the local or original AIG.
     */
    private String freshCutName(LocalSweepGraph lg, int cutNode) {
        String base = CUT_PREFIX + cutNode;
        if (lg.localAig.findInput(base) == null && aig.findInput(base) == null) {
            return base;
        }
        int suffix = 1;
        while (true) {
            String candidate = base + "_" + suffix;
            if (lg.localAig.findInput(candidate) == null && aig.findInput(candidate) == null) {
                return candidate;
            }
            suffix++;
        }
    }

    /**
     * Attempts to prove {@code newLit} equivalent to a candidate in its 256-bit
     * simulation bucket. Returns the merged local literal on UNSAT proof, or -1.
     */
    private int tryMergeWithBucket(LocalSweepGraph lg, Map<SigKey, List<Integer>> buckets,
            int origImpNode, int newLit, long deadlineNs, int remainingSatCalls) {
        lg.lastAttemptedCount = 0;

        int canonNew = lg.canonicalize(newLit);
        SigKey key = lg.sigKeyOf(canonNew);
        List<Integer> cands = buckets.get(key);
        if (cands == null || cands.isEmpty()) {
            return -1;
        }

        long newCexSig = lg.cexSigOf(canonNew);
        AigSupport localSupport = new AigSupport(lg.localAig);
        int maxTries = Math.min(MAX_CANDS_PER_BUCKET, remainingSatCalls);
        int tried = 0;
        for (int i = 0; i < cands.size() && tried < maxTries; i++) {
            int candLit = cands.get(i);
            if (Aig.nodeOf(candLit) == Aig.nodeOf(canonNew)) {
                continue;
            }
            if (lg.cexCount > 0 && lg.cexSigOf(candLit) != newCexSig) {
                continue;
            }
            int combinedNodes = localSupport.coneSize(new int[] { canonNew, candLit });
            if (combinedNodes > MAX_CAND_CONE_NODES) {
                continue;
            }
            double remSec = (deadlineNs - System.nanoTime()) / 1e9;
            double t = Math.min(PER_CUTPOINT_TIMEOUT_SEC, remSec);
            if (t <= 0.02) {
                break;
            }
            SatMiter miter = new SatMiter(lg.localAig, localSupport);
            SatMiter.Result res = miter.solve(canonNew, candLit, t);
            solveCount += miter.getSolveCount();
            solveSeconds += miter.getSolveSeconds();
            lg.lastAttemptedCount++;
            tried++;

            if (res.getOutcome() == SatMiter.Outcome.EQUIVALENT) {
                // newLit == (canonNew == newLit ? candLit : not(candLit))
                int mergedLit = (canonNew == newLit) ? candLit : Aig.not(candLit);
                int candNode = Aig.nodeOf(mergedLit);
                if (candNode == 0) {
                    recordEquiv(Aig.litOf(origImpNode), mergedLit);
                } else {
                    Integer origCand = lg.localNodeToOrig.get(candNode);
                    if (origCand != null) {
                        recordEquiv(Aig.litOf(origImpNode),
                                Aig.litOf(origCand) ^ (mergedLit & 1));
                    }
                }
                return mergedLit;
            }
            if (res.getOutcome() == SatMiter.Outcome.DIFFERENT && res.getCounterExample() != null) {
                lg.recordCounterExample(res.getCounterExample());
                newCexSig = lg.cexSigOf(canonNew);
            } else {
                // TIMEOUT on this candidate: stop spending cutpoint budget on this node.
                break;
            }
        }
        return -1;
    }

    private Set<Integer> findUsedCuts(LocalSweepGraph lg, AigSupport localSupport,
            int localRef, int localImp) {
        int[] pis = localSupport.support(new int[] { localRef, localImp });
        Set<Integer> used = new HashSet<>();
        for (int pi : pis) {
            int piNode = lg.localAig.getPiNode(pi);
            if (lg.isCutLocalNode.contains(piNode)) {
                Integer orig = lg.localNodeToOrig.get(piNode);
                if (orig != null) {
                    used.add(orig);
                }
            }
        }
        return used;
    }

    private void peelCuts(Set<Integer> cutSet, Set<Integer> expandedCuts,
            Set<Integer> usedCuts, Set<Integer> sharedSet, int peelDepth) {
        if (peelDepth == Integer.MAX_VALUE) {
            cutSet.clear();
            return;
        }
        ArrayDeque<int[]> queue = new ArrayDeque<>();
        for (Integer u : usedCuts) {
            cutSet.remove(u);
            if (expandedCuts.add(u)) {
                queue.add(new int[] { u, 0 });
            }
        }
        while (!queue.isEmpty()) {
            int[] item = queue.poll();
            int node = item[0];
            int depth = item[1];
            if (node == 0 || aig.isPi(node)) {
                continue;
            }
            int[] fanins = new int[] {
                    Aig.nodeOf(resolve(aig.getFanin0(node))),
                    Aig.nodeOf(resolve(aig.getFanin1(node)))
            };
            for (int f : fanins) {
                if (f == 0 || aig.isPi(f) || expandedCuts.contains(f) || cutSet.contains(f)) {
                    continue;
                }
                if (depth + 1 >= peelDepth) {
                    if (sharedSet.contains(f)) {
                        cutSet.add(f);
                    }
                } else {
                    expandedCuts.add(f);
                    queue.add(new int[] { f, depth + 1 });
                }
            }
        }
    }

    private Set<Integer> collectReachableNodes(int rootLit) {
        Set<Integer> visited = new HashSet<>();
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        int root = Aig.nodeOf(rootLit);
        if (visited.add(root)) {
            stack.push(root);
        }
        while (!stack.isEmpty()) {
            int n = stack.pop();
            if (n == 0 || aig.isPi(n)) {
                continue;
            }
            int f0 = Aig.nodeOf(resolve(aig.getFanin0(n)));
            int f1 = Aig.nodeOf(resolve(aig.getFanin1(n)));
            if (visited.add(f0)) {
                stack.push(f0);
            }
            if (visited.add(f1)) {
                stack.push(f1);
            }
        }
        return visited;
    }

    private Set<Integer> computeInitialCutFrontier(int rRef, int rImp,
            Set<Integer> refSet, Set<Integer> impSet, Set<Integer> sharedSet) {
        Set<Integer> cutSet = new HashSet<>();
        int rn = Aig.nodeOf(rRef);
        int in = Aig.nodeOf(rImp);
        if (rn != 0 && !aig.isPi(rn) && sharedSet.contains(rn)) {
            cutSet.add(rn);
        }
        if (in != 0 && !aig.isPi(in) && sharedSet.contains(in)) {
            cutSet.add(in);
        }
        for (Integer n : refSet) {
            if (n == 0 || aig.isPi(n) || sharedSet.contains(n)) {
                continue;
            }
            addFrontierFanin(Aig.nodeOf(resolve(aig.getFanin0(n))), sharedSet, cutSet);
            addFrontierFanin(Aig.nodeOf(resolve(aig.getFanin1(n))), sharedSet, cutSet);
        }
        for (Integer n : impSet) {
            if (n == 0 || aig.isPi(n) || sharedSet.contains(n)) {
                continue;
            }
            addFrontierFanin(Aig.nodeOf(resolve(aig.getFanin0(n))), sharedSet, cutSet);
            addFrontierFanin(Aig.nodeOf(resolve(aig.getFanin1(n))), sharedSet, cutSet);
        }
        return cutSet;
    }

    private void addFrontierFanin(int fn, Set<Integer> sharedSet, Set<Integer> cutSet) {
        if (fn != 0 && !aig.isPi(fn) && sharedSet.contains(fn)) {
            cutSet.add(fn);
        }
    }

    private void collectActiveAboveCuts(int rootLit, Set<Integer> cutSet,
            Set<Integer> activeAnds, Set<Integer> activePis, Set<Integer> activeCuts) {
        Set<Integer> seen = new HashSet<>();
        ArrayDeque<Integer> stack = new ArrayDeque<>();
        int root = Aig.nodeOf(rootLit);
        if (seen.add(root)) {
            stack.push(root);
        }
        while (!stack.isEmpty()) {
            int n = stack.pop();
            if (n == 0) {
                continue;
            }
            if (aig.isPi(n)) {
                activePis.add(n);
                continue;
            }
            if (cutSet.contains(n)) {
                activeCuts.add(n);
                continue;
            }
            activeAnds.add(n);
            int f0 = Aig.nodeOf(resolve(aig.getFanin0(n)));
            int f1 = Aig.nodeOf(resolve(aig.getFanin1(n)));
            if (seen.add(f0)) {
                stack.push(f0);
            }
            if (seen.add(f1)) {
                stack.push(f1);
            }
        }
    }

    /** Resolves an original AIG literal through cached proven equivalences. */
    int resolve(int lit) {
        int cur = lit;
        while (true) {
            int node = Aig.nodeOf(cur);
            if (node == 0) {
                return cur;
            }
            Integer mapped = provenEquiv.get(node);
            if (mapped == null) {
                return cur;
            }
            cur = mapped ^ (cur & 1);
        }
    }

    /** Records an unconditionally proven equivalence {@code origLitA == origLitB}. */
    private void recordEquiv(int origLitA, int origLitB) {
        int a = resolve(origLitA);
        int b = resolve(origLitB);
        if (a == b) {
            return;
        }
        int nodeA = Aig.nodeOf(a);
        int nodeB = Aig.nodeOf(b);
        if (nodeA == nodeB) {
            return;
        }
        // Always point larger node ID to smaller node ID to preserve strict acyclicity.
        if (nodeA < nodeB) {
            provenEquiv.put(nodeB, a ^ (b & 1));
        } else {
            provenEquiv.put(nodeA, b ^ (a & 1));
        }
        sweptCutPoints++;
    }

    private Map<String, Boolean> allZeroCounterExample(int litRef, int litImp) {
        int[] pis = support.support(new int[] { litRef, litImp });
        Map<String, Boolean> cex = new TreeMap<>();
        for (int pi : pis) {
            cex.put(aig.getPiName(pi), Boolean.FALSE);
        }
        return cex;
    }

    /**
     * Completes a counterexample over the full original support and verifies on
     * the original {@link Aig} that {@code litRef} and {@code litImp} genuinely
     * disagree on it.
     */
    private Map<String, Boolean> buildVerifiedOriginalCounterExample(int litRef, int litImp,
            Map<String, Boolean> partial) {
        int[] pis = support.support(new int[] { litRef, litImp });
        Map<String, Boolean> cex = new TreeMap<>();
        for (int pi : pis) {
            String name = aig.getPiName(pi);
            Boolean v = partial != null ? partial.get(name) : null;
            cex.put(name, v != null && v.booleanValue());
        }
        if (evaluateOrig(litRef, litImp, cex)) {
            return cex;
        }
        return null;
    }

    private boolean evaluateOrig(int litRef, int litImp, Map<String, Boolean> cex) {
        int[] nodes = support.coneNodes(new int[] { litRef, litImp });
        Map<Integer, Boolean> vals = new HashMap<>(nodes.length * 2);
        vals.put(0, Boolean.FALSE);
        for (int node : nodes) {
            if (node == 0) {
                continue;
            }
            if (aig.isPi(node)) {
                Boolean v = cex.get(aig.getPiName(aig.getPiIndex(node)));
                vals.put(node, v != null && v.booleanValue());
            } else {
                boolean v0 = litVal(vals, aig.getFanin0(node));
                boolean v1 = litVal(vals, aig.getFanin1(node));
                vals.put(node, v0 && v1);
            }
        }
        return litVal(vals, litRef) != litVal(vals, litImp);
    }

    private static boolean litVal(Map<Integer, Boolean> vals, int lit) {
        boolean base = Boolean.TRUE.equals(vals.get(Aig.nodeOf(lit)));
        return Aig.isComplement(lit) != base;
    }

    long getSolveCount() {
        return solveCount;
    }

    double getSolveSeconds() {
        return solveSeconds;
    }

    int getSweptCutPoints() {
        return sweptCutPoints;
    }

    int getSweptCones() {
        return sweptCones;
    }

    /** 256-bit simulation signature key for hash bucketing. */
    private static final class SigKey {
        final long w0;
        final long w1;
        final long w2;
        final long w3;

        SigKey(long w0, long w1, long w2, long w3) {
            this.w0 = w0;
            this.w1 = w1;
            this.w2 = w2;
            this.w3 = w3;
        }

        @Override
        public int hashCode() {
            long h = w0 * 0x9E3779B97F4A7C15L;
            h ^= Long.rotateLeft(w1, 17);
            h ^= Long.rotateLeft(w2, 31);
            h ^= Long.rotateLeft(w3, 47);
            return (int) (h ^ (h >>> 32));
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof SigKey)) {
                return false;
            }
            SigKey o = (SigKey) obj;
            return w0 == o.w0 && w1 == o.w1 && w2 == o.w2 && w3 == o.w3;
        }
    }

    /** Local strashed AIG + incremental 256-bit simulator + counterexample refinement. */
    private static final class LocalSweepGraph {
        final Aig localAig;
        final Map<Integer, Integer> origToLocal = new HashMap<>();
        final Map<Integer, Integer> localNodeToOrig = new HashMap<>();
        final Set<Integer> isCutLocalNode = new HashSet<>();

        long[] s0;
        long[] s1;
        long[] s2;
        long[] s3;
        long[] cexSig;
        int cexCount;

        int lastAttemptedCount;

        LocalSweepGraph(int expectedNodes) {
            this.localAig = new Aig(expectedNodes);
            int cap = Math.max(64, expectedNodes);
            this.s0 = new long[cap];
            this.s1 = new long[cap];
            this.s2 = new long[cap];
            this.s3 = new long[cap];
            this.cexSig = new long[cap];
        }

        int addPi(String name, int origNode, boolean isCut) {
            int lit = localAig.newInput(name, true);
            int node = Aig.nodeOf(lit);
            ensureCapacity(node + 1);
            int piIdx = localAig.getPiIndex(node);
            // Bit 0 = 0, Bit 1 = 1 on round 0 (matching AigSimulator structured patterns).
            s0[node] = (mix(piIdx) & ~0x3L) | 0x2L;
            s1[node] = mix(((long) piIdx << 32) ^ 0x5EED1L);
            s2[node] = mix(((long) piIdx << 32) ^ 0x5EED2L);
            s3[node] = mix(((long) piIdx << 32) ^ 0x5EED3L);
            cexSig[node] = 0L;
            localNodeToOrig.put(node, origNode);
            if (isCut) {
                isCutLocalNode.add(node);
            }
            return lit;
        }

        void recordLocalOrigIfAbsent(int localNode, int origNode) {
            if (localNode != 0 && !localNodeToOrig.containsKey(localNode)) {
                localNodeToOrig.put(localNode, origNode);
            }
        }

        int mapOrigLit(int origLit) {
            int node = Aig.nodeOf(origLit);
            if (node == 0) {
                return origLit;
            }
            Integer local = origToLocal.get(node);
            if (local == null) {
                throw new IllegalStateException("Unmapped original AIG node " + node);
            }
            return local ^ (origLit & 1);
        }

        int buildAndFromOrig(Aig origAig, AigSweeper sweeper, int origNode) {
            int la = mapOrigLit(sweeper.resolve(origAig.getFanin0(origNode)));
            int lb = mapOrigLit(sweeper.resolve(origAig.getFanin1(origNode)));
            int before = localAig.getNodeCount();
            int out = localAig.and(la, lb);
            if (localAig.getNodeCount() > before) {
                int node = Aig.nodeOf(out);
                ensureCapacity(node + 1);
                s0[node] = wordOf(s0, la) & wordOf(s0, lb);
                s1[node] = wordOf(s1, la) & wordOf(s1, lb);
                s2[node] = wordOf(s2, la) & wordOf(s2, lb);
                s3[node] = wordOf(s3, la) & wordOf(s3, lb);
                if (cexCount > 0) {
                    long mask = cexCount >= 64 ? -1L : ((1L << cexCount) - 1L);
                    cexSig[node] = (wordOf(cexSig, la) & wordOf(cexSig, lb)) & mask;
                } else {
                    cexSig[node] = 0L;
                }
            }
            return out;
        }

        /** Canonical polarity: bit 0 of round-0 simulation word is always 0. */
        int canonicalize(int lit) {
            return (wordOf(s0, lit) & 1L) != 0L ? Aig.not(lit) : lit;
        }

        SigKey sigKeyOf(int canonLit) {
            return new SigKey(
                    wordOf(s0, canonLit),
                    wordOf(s1, canonLit),
                    wordOf(s2, canonLit),
                    wordOf(s3, canonLit));
        }

        long cexSigOf(int canonLit) {
            long mask = cexCount >= 64 ? -1L : ((1L << cexCount) - 1L);
            return wordOf(cexSig, canonLit) & mask;
        }

        void addToBuckets(Map<SigKey, List<Integer>> buckets, int lit) {
            int canon = canonicalize(lit);
            SigKey key = sigKeyOf(canon);
            List<Integer> list = buckets.get(key);
            if (list == null) {
                list = new ArrayList<>(2);
                buckets.put(key, list);
            }
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i) == canon) {
                    return;
                }
            }
            list.add(canon);
        }

        /** Evaluates a SAT counterexample across all current nodes and packs it into bit {@code cexCount}. */
        void recordCounterExample(Map<String, Boolean> cex) {
            if (cexCount >= 64) {
                return;
            }
            int bit = cexCount++;
            long bitMask = 1L << bit;
            int n = localAig.getNodeCount();
            ensureCapacity(n);
            for (int node = 1; node < n; node++) {
                boolean val;
                if (localAig.isPi(node)) {
                    Boolean v = cex.get(localAig.getPiName(localAig.getPiIndex(node)));
                    val = v != null && v.booleanValue();
                } else {
                    boolean v0 = bitAt(localAig.getFanin0(node), bit);
                    boolean v1 = bitAt(localAig.getFanin1(node), bit);
                    val = v0 && v1;
                }
                if (val) {
                    cexSig[node] |= bitMask;
                } else {
                    cexSig[node] &= ~bitMask;
                }
            }
        }

        private boolean bitAt(int lit, int bit) {
            boolean base = ((cexSig[Aig.nodeOf(lit)] >>> bit) & 1L) != 0L;
            return Aig.isComplement(lit) != base;
        }

        private static long wordOf(long[] arr, int lit) {
            long w = arr[Aig.nodeOf(lit)];
            return Aig.isComplement(lit) ? ~w : w;
        }

        private void ensureCapacity(int needed) {
            if (needed <= s0.length) {
                return;
            }
            int next = Math.max(needed, s0.length * 2);
            s0 = Arrays.copyOf(s0, next);
            s1 = Arrays.copyOf(s1, next);
            s2 = Arrays.copyOf(s2, next);
            s3 = Arrays.copyOf(s3, next);
            cexSig = Arrays.copyOf(cexSig, next);
        }

        private static long mix(long value) {
            long x = value + 0x9E3779B97F4A7C15L;
            x = (x ^ (x >>> 30)) * 0xBF58476D1CE4E5B9L;
            x = (x ^ (x >>> 27)) * 0x94D049BB133111EBL;
            return x ^ (x >>> 31);
        }
    }
}
