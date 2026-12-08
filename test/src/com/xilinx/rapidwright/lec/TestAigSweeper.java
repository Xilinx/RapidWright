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

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Unit tests for {@code --sweep} ({@link AigSweeper}): structural cut-point
 * abstraction, bottom-up FRAIG equivalence sweeping, CEGAR refinement, and
 * cross-cone equivalence caching.
 */
public class TestAigSweeper {

    @BeforeAll
    public static void loadSolver() {
        SatMiter.isAvailable();
    }

    @Test
    public void testCliSweepOptionParsesAndValidates() {
        LecConfig config = LecConfig.parse(new String[] { "ref.edf", "imp.edf", "--sweep" });
        Assertions.assertNotNull(config);
        Assertions.assertTrue(config.isSweep());
        Assertions.assertDoesNotThrow(config::validate);
    }

    /**
     * Builds a 200-input cone with deep upstream logic, an internal 7-input
     * resynthesized 2-LUT subcone (2-level LUT4->LUT4 in REF vs Shannon
     * cofactor decomposition in IMP), and a deep downstream XOR/MUX network.
     * With {@code --sweep}, sweeping collapses the 200-input cone down to the
     * tiny 7-variable local subcone and proves equivalence in milliseconds.
     */
    @Test
    public void testWide200InputResynthesizedConeSweepsFast() {
        Aig aig = new Aig();
        int[] pis = new int[200];
        for (int i = 0; i < pis.length; i++) {
            pis[i] = aig.newInput("in" + i, true);
        }

        // Upstream shared cones: 7 signals u[0..6] built from 7*16 = 112 inputs.
        int[] u = new int[7];
        for (int k = 0; k < 7; k++) {
            int acc = pis[k * 16];
            for (int j = 1; j < 16; j++) {
                int p = pis[k * 16 + j];
                acc = ((j & 1) == 0) ? aig.xor(acc, p) : aig.mux(p, acc, aig.or(acc, pis[(k * 16 + j - 1)]));
            }
            u[k] = acc;
        }

        // Internal subcone over u[0..6]:
        //   REF: A = u6 ? (u0 & u1) : (u1 | u2); B = (A ^ u3) & (u4 | u5)
        int refA = aig.mux(u[6], aig.and(u[0], u[1]), aig.or(u[1], u[2]));
        int refB = aig.and(aig.xor(refA, u[3]), aig.or(u[4], u[5]));

        //   IMP: Shannon cofactor decomposition around u6:
        //        F0 = ((u1 | u2) ^ u3) & (u4 | u5)
        //        F1 = ((u0 & u1) ^ u3) & (u4 | u5)
        //        impB = u6 ? F1 : F0
        int impF0 = aig.and(aig.xor(aig.or(u[1], u[2]), u[3]), aig.or(u[4], u[5]));
        int impF1 = aig.and(aig.xor(aig.and(u[0], u[1]), u[3]), aig.or(u[4], u[5]));
        int impB = aig.mux(u[6], impF1, impF0);
        Assertions.assertNotEquals(refB, impB, "Subcones must be structurally distinct");

        // Deep downstream network combining B with the remaining 88 inputs (112..199).
        int refOut = buildDeepDownstream(aig, refB, pis, 112, 200);
        int impOut = buildDeepDownstream(aig, impB, pis, 112, 200);
        Assertions.assertNotEquals(refOut, impOut);

        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        cfg.setSatTimeoutSec(10.0);

        EquivalenceEngine engine = new EquivalenceEngine(aig, cfg, new LecLog(false, System.out));
        EquivalenceEngine.Task task = new EquivalenceEngine.Task("wide_out", refOut, impOut);

        long t0 = System.nanoTime();
        engine.run(Collections.singletonList(task));
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;

        Assertions.assertEquals(ConeVerdict.Kind.EQUIVALENT, task.getVerdict().getKind(),
                "200-input cone with equivalent internal resynthesis must pass under --sweep");
        Assertions.assertEquals(ConeVerdict.Provenance.SAT_PROOF, task.getVerdict().getProvenance());
        Assertions.assertTrue(engine.getSweptCones() >= 1);
        Assertions.assertTrue(engine.getSweptCutPoints() >= 1);
        Assertions.assertTrue(elapsedMs < 2000L,
                "Expected swept 200-input cone to prove quickly, took " + elapsedMs + " ms");
    }

    /**
     * A buggy 200-input cone where a single minterm inside the internal
     * resynthesized subcone is wrong, with simulation disabled ({@code simRounds=0})
     * so the sweeper itself must reject it and produce a verified counterexample
     * over the original 200 primary inputs.
     */
    @Test
    public void testBuggy200InputConeStillReportsMismatchWithVerifiedCex() {
        Aig aig = new Aig();
        int[] pis = new int[200];
        for (int i = 0; i < pis.length; i++) {
            pis[i] = aig.newInput("p" + i, true);
        }

        int[] u = new int[7];
        for (int k = 0; k < 7; k++) {
            int acc = pis[k * 16];
            for (int j = 1; j < 16; j++) {
                acc = aig.xor(acc, pis[k * 16 + j]);
            }
            u[k] = acc;
        }

        int refA = aig.mux(u[6], aig.and(u[0], u[1]), aig.or(u[1], u[2]));
        int refB = aig.and(aig.xor(refA, u[3]), aig.or(u[4], u[5]));

        // Inject a 1-minterm bug into impF1 (flips only when u0=u1=u3=u4=u5=u6=1, u2=0).
        int impF0 = aig.and(aig.xor(aig.or(u[1], u[2]), u[3]), aig.or(u[4], u[5]));
        int impF1 = aig.and(aig.xor(aig.and(u[0], u[1]), u[3]), aig.or(u[4], u[5]));
        int bugTerm = aig.and(aig.and(u[0], u[1]), aig.and(Aig.not(u[2]), aig.and(u[3], aig.and(u[4], u[5]))));
        int impB = aig.mux(u[6], aig.xor(impF1, bugTerm), impF0);

        int refOut = buildDeepDownstream(aig, refB, pis, 112, 200);
        int impOut = buildDeepDownstream(aig, impB, pis, 112, 200);

        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        cfg.setSimRounds(0); // Force the sweeper/SAT path to find the bug.
        cfg.setSatTimeoutSec(10.0);

        EquivalenceEngine engine = new EquivalenceEngine(aig, cfg, new LecLog(false, System.out));
        EquivalenceEngine.Task task = new EquivalenceEngine.Task("buggy_wide_out", refOut, impOut);
        engine.run(Collections.singletonList(task));

        Assertions.assertEquals(ConeVerdict.Kind.DIFFERENT, task.getVerdict().getKind(),
                "Buggy 200-input cone MUST report DIFFERENT under --sweep");
        Map<String, Boolean> cex = task.getVerdict().getCounterExample();
        Assertions.assertFalse(cex.isEmpty(), "Counterexample must be populated");

        long[] piVals = new long[aig.getPiCount()];
        for (int i = 0; i < pis.length; i++) {
            Boolean v = cex.get("p" + i);
            piVals[aig.getPiIndex(Aig.nodeOf(pis[i]))] = (v != null && v.booleanValue()) ? 1L : 0L;
        }
        AigEvaluation eval = AigEvaluation.of(aig, piVals);
        Assertions.assertNotEquals(eval.bitOf(refOut, 0), eval.bitOf(impOut, 0),
                "Sweeper counterexample must genuinely separate REF and IMP on original PIs");
    }

    /**
     * CEGAR soundness test: two cones whose internal difference is only
     * unreachable because two shared upstream cut-nodes {@code u0 = a & b} and
     * {@code u1 = !a & b} are mutually exclusive. Treating {@code u0, u1} as
     * free cut-variables produces a spurious counterexample; CEGAR must peel
     * back the cuts and prove EQUIVALENT (zero false FAILs).
     */
    @Test
    public void testCegarRefinesSpuriousCutPointCounterExample() {
        Aig aig = new Aig();
        int a = aig.newInput("a", true);
        int b = aig.newInput("b", true);
        int c = aig.newInput("c", true);

        // Shared upstream cones that cannot simultaneously be 1:
        int u0 = aig.and(a, b);
        int u1 = aig.and(Aig.not(a), b);

        // REF: (u0 | u1) & c
        // IMP: (u0 ^ u1) & c   (equivalent ONLY because u0 & u1 == 0!)
        int refOut = aig.and(aig.or(u0, u1), c);
        int impOut = aig.and(aig.xor(u0, u1), c);
        Assertions.assertNotEquals(refOut, impOut);

        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        cfg.setSimRounds(0);
        EquivalenceEngine engine = new EquivalenceEngine(aig, cfg, new LecLog(false, System.out));
        EquivalenceEngine.Task task = new EquivalenceEngine.Task("cegar_out", refOut, impOut);
        engine.run(Collections.singletonList(task));

        Assertions.assertEquals(ConeVerdict.Kind.EQUIVALENT, task.getVerdict().getKind(),
                "CEGAR must refine spurious cut-point counterexample and prove EQUIVALENT");
    }

    /**
     * Cross-cone equivalence caching: 25 downstream cones sharing one internal
     * resynthesized subcone should collapse immediately after the first cone
     * proves the internal equivalence.
     */
    @Test
    public void testCrossConeCachingCollapsesFanoutCones() {
        Aig aig = new Aig();
        int[] pis = new int[64];
        for (int i = 0; i < pis.length; i++) {
            pis[i] = aig.newInput("x" + i, true);
        }
        int[] u = new int[6];
        for (int k = 0; k < 6; k++) {
            u[k] = aig.xor(aig.and(pis[k * 4], pis[k * 4 + 1]), aig.or(pis[k * 4 + 2], pis[k * 4 + 3]));
        }

        int refSub = aig.mux(u[5], aig.xor(u[0], u[1]), aig.and(u[2], u[3]));
        int impSub = aig.or(aig.and(u[5], aig.xor(u[0], u[1])), aig.and(Aig.not(u[5]), aig.and(u[2], u[3])));

        List<EquivalenceEngine.Task> tasks = new ArrayList<>();
        for (int t = 0; t < 25; t++) {
            int side = aig.xor(pis[24 + (t % 30)], pis[30 + (t % 30)]);
            int rOut = aig.xor(aig.and(refSub, side), pis[54 + (t % 10)]);
            int iOut = aig.xor(aig.and(impSub, side), pis[54 + (t % 10)]);
            tasks.add(new EquivalenceEngine.Task("cone_" + t, rOut, iOut));
        }

        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        EquivalenceEngine engine = new EquivalenceEngine(aig, cfg, new LecLog(false, System.out));
        engine.run(tasks);

        for (EquivalenceEngine.Task task : tasks) {
            Assertions.assertEquals(ConeVerdict.Kind.EQUIVALENT, task.getVerdict().getKind(),
                    "Failed on " + task.getKey());
        }
        Assertions.assertTrue(engine.getSatCalls() <= 10,
                "Cross-cone cache should settle 25 cones with very few SAT calls, used "
                        + engine.getSatCalls());
    }

    /**
     * Regression test: a real primary input whose name matches {@code $cut_<id>}
     * (or {@code $cut_<id>_1}) must never alias with the cut-variable created for
     * shared node {@code <id>}.
     */
    @Test
    public void testCutNameCollisionWithPrimaryInputDoesNotAlias() {
        Aig aig = new Aig();
        int a = aig.newInput("a", true);
        int b = aig.newInput("b", true);
        int collidingPi = aig.newInput("$cut_4", true);
        int s = aig.and(a, b);
        Assertions.assertEquals(4, Aig.nodeOf(s), "Expected shared node s to have ID 4");
        // Also occupy the first fallback suffix to exercise suffix disambiguation.
        aig.newInput("$cut_4_1", true);

        int refOut = aig.and(s, collidingPi);
        int impOut = s;

        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        cfg.setSimRounds(0);
        EquivalenceEngine engine = new EquivalenceEngine(aig, cfg, new LecLog(false, System.out));
        EquivalenceEngine.Task task = new EquivalenceEngine.Task("cut_collision_out", refOut, impOut);
        engine.run(Collections.singletonList(task));

        Assertions.assertEquals(ConeVerdict.Kind.DIFFERENT, task.getVerdict().getKind(),
                "Real primary input named $cut_4 must not alias with cut-variable for node 4");
        Map<String, Boolean> cex = task.getVerdict().getCounterExample();
        Assertions.assertEquals(Boolean.TRUE, cex.get("a"));
        Assertions.assertEquals(Boolean.TRUE, cex.get("b"));
        Assertions.assertEquals(Boolean.FALSE, cex.get("$cut_4"));
    }

    /** End-to-end EDIF netlist comparison with {@code --sweep} enabled. */
    @Test
    public void testEndToEndNetlistComparisonWithSweep() {
        LecConfig cfg = new LecConfig();
        cfg.setSweep(true);
        LecHarness pass = LecHarness.run(
                LecNetlistFixtures.resynthesisedFunction(false),
                LecNetlistFixtures.resynthesisedFunction(true),
                cfg);
        pass.assertPass();
        Assertions.assertTrue(pass.getEngine().getProvenBySat() > 0);

        LecConfig failCfg = new LecConfig();
        failCfg.setSweep(true);
        failCfg.setSimRounds(0);
        LecHarness fail = LecHarness.run(
                LecNetlistFixtures.resynthesisedFunction(false),
                LecNetlistFixtures.perturbedResynthesisedFunction(),
                failCfg);
        fail.assertFail();
        LecDifference diff = fail.findDifference(LecDifferenceType.CONE_FUNCTION_DIFFERS);
        Assertions.assertNotNull(diff);
        Assertions.assertTrue(fail.witnessesDifference(diff.getSubject(),
                diff.getVerdict().getCounterExample()));
    }

    private static int buildDeepDownstream(Aig aig, int seed, int[] pis, int from, int to) {
        int cur = seed;
        for (int i = from; i < to; i += 2) {
            int p0 = pis[i];
            int p1 = (i + 1 < to) ? pis[i + 1] : pis[from];
            cur = aig.xor(cur, aig.and(p0, p1));
            cur = aig.mux(p0, cur, aig.xor(cur, p1));
        }
        return cur;
    }
}
