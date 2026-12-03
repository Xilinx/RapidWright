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

package com.xilinx.rapidwright.timing.clock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.edif.EDIFNetlist;

/**
 * The Versal clock uncertainty terms beyond the clock jitter: the phase error (PE) by the lineage of the two clocks,
 * the phase jitter (PJ) of clock generator outputs, and the jitter floor of clocks from XPHY and CPM pins. The
 * reference values are those the vendor timer reports for the same arrangements of clocks (Vivado 2026.1, synthesized
 * designs on xcvp1902 and xcvc1902, speed grades -2MP and -1LP: PE and PJ are the same on both devices and grades).
 */
public class TestVersalClockUncertainty {

    /**
     * The phase jitter tables of the Versal gen1 data against the vendor timer's PJ of a generator output against its
     * input clock (ps), at phase detector frequencies between and at the tables' points; the same at -2MP and -1LP.
     */
    @Test
    public void testPhaseJitterTables() {
        // {table, phase detector MHz, vendor timer PJ}
        Object[][] ref = {
            {"MMCM_LOW", 10.0, 1800}, {"MMCM_LOW", 30.0, 817}, {"MMCM_LOW", 62.5, 550}, {"MMCM_LOW", 150.0, 332},
            {"MMCM_LOW", 400.0, 242}, {"MMCM_LOW", 550.0, 209},
            {"MMCM_HIGH", 10.0, 1000}, {"MMCM_HIGH", 62.5, 213}, {"MMCM_HIGH", 100.0, 150}, {"MMCM_HIGH", 325.0, 130},
            {"MMCM_HIGH", 550.0, 102},
            {"XPLL", 125.0, 147}, {"XPLL", 250.0, 135}, {"XPLL", 450.0, 117}, {"XPLL", 650.0, 88}, {"XPLL", 667.5, 85},
            {"DPLL", 15.0, 20325}, {"DPLL", 62.5, 4575}, {"DPLL", 125.0, 2438}, {"DPLL", 200.0, 1425},
            {"DPLL_FULL", 15.0, 2520}, {"DPLL_FULL", 30.0, 1196}, {"DPLL_FULL", 175.0, 289}, {"DPLL_FULL", 200.0, 265},
        };
        for (String grade : new String[]{"2MP", "1LP"}) {
            UncertaintyModel.Coefficients coef = ClockData.get("versal_gen1", grade).getCoefficients();
            Assertions.assertTrue(coef.hasPhaseJitter());
            for (Object[] r : ref) {
                UncertaintyModel.PhaseJitterTable t = coef.phaseJitterTables.get((String) r[0]);
                Assertions.assertNotNull(t, (String) r[0]);
                Assertions.assertEquals((Integer) r[2], t.getJitter((Double) r[1]), 1.0f, Arrays.toString(r));
            }
        }
    }

    /** The test netlist's clocks (see {@link #netlist()}) */
    /**
     * Port p (100 MHz) -> IBUF -> MMCME5 u (x30, /12, /24) -> BUFGs; u's CLKOUT0 BUFG -> MMCME5 d (x12, /6) (a cascade
     * whose second generator takes its input from a clock buffer); port pb -> IBUF -> BUFG -> MMCME5 b; port px (250
     * MHz) -> IBUF -> XPLL x (x12, /6); port pd -> IBUF -> DPLL (FULL, x30); port pl -> IBUF -> MMCME5 with BANDWIDTH
     * LOW; a clock on an XPHY's FIFO_WR_CLK pin; the TX and RX output clocks of a GTYP_QUAD, its TX clock -> BUFG_GT ->
     * MMCME5 gm (/2, x18). A flop on each clock (FLOPS).
     */
    static TestClockNetwork.NetlistBuilder netlist() {
        TestClockNetwork.NetlistBuilder nb = new TestClockNetwork.NetlistBuilder();
        String[] ports = {"p", "pb", "px", "pd", "pl"};
        for (String p : ports) {
            nb.inst("ib_" + p, Unisim.IBUF);
            nb.connect(p, p, "ib_" + p + "/I");
        }
        nb.inst("u", Unisim.MMCME5, "CLKFBOUT_MULT", "30", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "12",
                "CLKOUT1_DIVIDE", "24");
        nb.connect("p_ib", "ib_p/O", "u/CLKIN1");
        nb.connect("u_fb", "u/CLKFBOUT", "u/CLKFBIN");
        nb.inst("bp", Unisim.BUFG);
        nb.connect("p_ib", "bp/I");
        nb.connect("p_ck", "bp/O");
        nb.flop("rp", "p_ck");
        nb.inst("bu0", Unisim.BUFG);
        nb.inst("bu1", Unisim.BUFG);
        nb.connect("u_o0", "u/CLKOUT0", "bu0/I");
        nb.connect("u_o1", "u/CLKOUT1", "bu1/I");
        nb.connect("u_ck0", "bu0/O");
        nb.connect("u_ck1", "bu1/O");
        nb.flop("ru0", "u_ck0");
        nb.flop("ru1", "u_ck1");
        nb.inst("d", Unisim.MMCME5, "CLKFBOUT_MULT", "12", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6");
        nb.connect("u_ck0", "d/CLKIN1");
        nb.connect("d_fb", "d/CLKFBOUT", "d/CLKFBIN");
        nb.inst("bd0", Unisim.BUFG);
        nb.connect("d_o0", "d/CLKOUT0", "bd0/I");
        nb.connect("d_ck0", "bd0/O");
        nb.flop("rd0", "d_ck0");
        // a generator behind a clock buffer of its port
        nb.inst("bpb", Unisim.BUFG);
        nb.connect("pb_ib", "ib_pb/O", "bpb/I");
        nb.connect("pb_ck", "bpb/O");
        nb.flop("rpb", "pb_ck");
        nb.inst("b", Unisim.MMCME5, "CLKFBOUT_MULT", "30", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6");
        nb.connect("pb_ck", "b/CLKIN1");
        nb.connect("b_fb", "b/CLKFBOUT", "b/CLKFBIN");
        nb.inst("bb0", Unisim.BUFG);
        nb.connect("b_o0", "b/CLKOUT0", "bb0/I");
        nb.connect("b_ck0", "bb0/O");
        nb.flop("rb0", "b_ck0");
        // XPLL, DPLL (FULL), MMCM (LOW bandwidth) on their ports
        Object[][] gens = {
            {"x", Unisim.XPLL, "px", new String[]{"CLKFBOUT_MULT", "12", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6"},
                "rx0"},
            {"dp", Unisim.DPLL, "pd", new String[]{"CLKFBOUT_MULT", "30", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6",
                "PERF_MODE", "FULL"}, "rdp0"},
            {"l", Unisim.MMCME5, "pl", new String[]{"CLKFBOUT_MULT", "30", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6",
                "BANDWIDTH", "LOW"}, "rl0"},
        };
        for (Object[] g : gens) {
            String n = (String) g[0];
            String p = (String) g[2];
            nb.inst(n, (Unisim) g[1], (String[]) g[3]);
            nb.connect(p + "_ib", "ib_" + p + "/O", n + "/" + (g[1] == Unisim.MMCME5 ? "CLKIN1" : "CLKIN"));
            if (g[1] == Unisim.MMCME5) {
                nb.connect(n + "_fb", n + "/CLKFBOUT", n + "/CLKFBIN");
            }
            nb.inst("bpp_" + n, Unisim.BUFG);
            nb.connect(p + "_ib", "bpp_" + n + "/I");
            nb.connect(p + "_ck", "bpp_" + n + "/O");
            nb.flop("r" + p, p + "_ck");
            nb.inst("bo_" + n, Unisim.BUFG);
            nb.connect(n + "_o0", n + "/CLKOUT0", "bo_" + n + "/I");
            nb.connect(n + "_ck0", "bo_" + n + "/O");
            nb.flop((String) g[4], n + "_ck0");
        }
        // an MMCM with its feedback through a BUFG, a flop on the feedback clock (port pf)
        nb.inst("ib_pf", Unisim.IBUF);
        nb.connect("pf", "pf", "ib_pf/I");
        nb.inst("f", Unisim.MMCME5, "CLKFBOUT_MULT", "30", "DIVCLK_DIVIDE", "1", "CLKOUT0_DIVIDE", "6");
        nb.connect("pf_ib", "ib_pf/O", "f/CLKIN1");
        nb.inst("bfb", Unisim.BUFG);
        nb.connect("f_fbo", "f/CLKFBOUT", "bfb/I");
        nb.connect("f_fb", "bfb/O", "f/CLKFBIN");
        nb.flop("rffb", "f_fb");
        nb.inst("bf0", Unisim.BUFG);
        nb.connect("f_o0", "f/CLKOUT0", "bf0/I");
        nb.connect("f_ck0", "bf0/O");
        nb.flop("rf0", "f_ck0");
        nb.inst("bpf", Unisim.BUFG);
        nb.connect("pf_ib", "bpf/I");
        nb.connect("pf_ck", "bpf/O");
        nb.flop("rpf", "pf_ck");
        // a clock on an XPHY pin
        nb.inst("xphy", Unisim.XPHY);
        nb.inst("bxphy", Unisim.BUFG);
        nb.connect("xphy_fw", "xphy/FIFO_WR_CLK", "bxphy/I");
        nb.connect("xphy_ck", "bxphy/O");
        nb.flop("rxphy", "xphy_ck");
        // a transceiver's output clocks, the TX clock into an MMCM through a BUFG_GT
        nb.inst("gt", Unisim.GTYP_QUAD);
        nb.inst("bgtx", Unisim.BUFG_GT);
        nb.inst("bgrx", Unisim.BUFG_GT);
        nb.connect("gtx", "gt/CH0_TXOUTCLK", "bgtx/I");
        nb.connect("grx", "gt/CH1_RXOUTCLK", "bgrx/I");
        nb.connect("gtx_ck", "bgtx/O");
        nb.connect("grx_ck", "bgrx/O");
        nb.flop("rgtx", "gtx_ck");
        nb.flop("rgrx", "grx_ck");
        nb.inst("gm", Unisim.MMCME5, "CLKFBOUT_MULT", "18", "DIVCLK_DIVIDE", "2", "CLKOUT0_DIVIDE", "6");
        nb.connect("gtx_ck", "gm/CLKIN1");
        nb.connect("gm_fb", "gm/CLKFBOUT", "gm/CLKFBIN");
        nb.inst("bgm0", Unisim.BUFG);
        nb.connect("gm_o0", "gm/CLKOUT0", "bgm0/I");
        nb.connect("gm_ck0", "bgm0/O");
        nb.flop("rgm0", "gm_ck0");
        return nb;
    }

    static final List<String> CONSTRAINTS = Arrays.asList(
            "create_clock -period 10 -name p [get_ports p]",
            "create_clock -period 10 -name pb [get_ports pb]",
            "create_clock -period 4 -name px [get_ports px]",
            "create_clock -period 10 -name pd [get_ports pd]",
            "create_clock -period 10 -name pl [get_ports pl]",
            "create_clock -period 10 -name pf [get_ports pf]",
            "create_clock -period 8 -name xphy [get_pins xphy/FIFO_WR_CLK]",
            "create_clock -period 3.103 -name gtx [get_pins gt/CH0_TXOUTCLK]",
            "create_clock -period 3.103 -name grx [get_pins gt/CH1_RXOUTCLK]");

    /** The clock of a flop's clock pin */
    static int clockOf(ClockNetwork cn, String flop) {
        for (int i = 0; i < cn.getNumClockPins(); i++) {
            if (cn.getClockPin(i).getFullHierarchicalInstName().equals(flop)) {
                int[] e = cn.getClockPinEdges(i);
                Assertions.assertTrue(e.length > 0, flop);
                return e[0] >> 1;
            }
        }
        throw new AssertionError("no clock pin of " + flop);
    }

    /** The coefficients without phase error, phase jitter and floors: the clock jitter half alone */
    static UncertaintyModel.Coefficients jitterOnly(UncertaintyModel.Coefficients c) {
        UncertaintyModel.Coefficients j = new UncertaintyModel.Coefficients();
        j.systemJitter = c.systemJitter;
        j.totalSystemJitter = c.totalSystemJitter;
        j.systemJitterAdds = c.systemJitterAdds;
        j.jitter.putAll(c.jitter);
        j.jitterTables.putAll(c.jitterTables);
        j.portJitter.putAll(c.portJitter);
        return j;
    }

    /**
     * PE + PJ of pairs of clocks of {@link #netlist()} with the Versal gen1 data, against the vendor timer's (both
     * orders, setup and hold): the model's uncertainty less that of the clock jitter alone.
     */
    @Test
    public void testPhaseErrorAndJitterByLineage() {
        // As derived, and with u's first output defined by a create_generated_clock (the same values)
        List<String> named = new ArrayList<>(CONSTRAINTS);
        named.add("create_generated_clock -name u0 -source [get_pins u/CLKIN1] -multiply_by 5 -divide_by 2 "
                + "[get_pins u/CLKOUT0]");
        for (List<String> xdc : Arrays.asList(CONSTRAINTS, named)) {
            checkPhaseErrorAndJitter(xdc);
        }
    }

    private void checkPhaseErrorAndJitter(List<String> xdc) {
        TestClockNetwork.NetlistBuilder nb = netlist();
        TimingConstraints tc = TimingConstraints.parse(nb.netlist, xdc);
        ClockNetwork cn = ClockNetwork.build(nb.netlist, tc);
        for (String grade : new String[]{"2MP", "1LP"}) {
            ClockData data = ClockData.get("versal_gen1", grade);
            UncertaintyModel u = data.createUncertaintyModel(cn, tc);
            UncertaintyModel j = new UncertaintyModel(cn.getClocks(), cn, tc, jitterOnly(data.getCoefficients()));
            // {launch flop, capture flop, vendor timer PE, vendor timer PJ}
            Object[][] ref = {
                // a generator output against its input clock from a port: PE, the generator's PJ (100 MHz: 150 ps)
                {"rp", "ru0", 120, 150f},
                // two outputs of one generator: PE, no PJ
                {"ru0", "ru1", 120, 0f},
                // a cascade, the second generator behind a clock buffer: no PE, the second generator's PJ (250 MHz)
                {"ru0", "rd0", 0, 135f},
                // the port against the second generator: the first one's PE, the second one's PJ only
                {"rp", "rd0", 120, 135f},
                // the first generator's other output against the second's: PE, both PJ (quadrature sum)
                {"ru1", "rd0", 120, (float) Math.hypot(150, 135)},
                // a generator behind a clock buffer of its port: no PE
                {"rpb", "rb0", 0, 150f},
                // independent generators: PE, both PJ
                {"ru0", "rb0", 120, (float) Math.hypot(150, 150)},
                {"ru0", "rx0", 120, (float) Math.hypot(150, 135)},
                // XPLL (250 MHz), DPLL in FULL mode (100 MHz), MMCM with LOW bandwidth (100 MHz)
                {"rpx", "rx0", 120, 135f},
                {"rpd", "rdp0", 120, 360f},
                {"rpl", "rl0", 120, 360f},
                // two clocks without a generator: none
                {"rp", "rpb", 0, 0f},
                {"rgtx", "rgrx", 0, 0f},
                // a transceiver clock into a generator behind a BUFG_GT (161.1 MHz: 144 ps): no PE; the transceiver's
                // other clock against it: PE
                {"rgtx", "rgm0", 0, 144f},
                {"rgrx", "rgm0", 120, 144f},
            };
            for (Object[] r : ref) {
                int a = clockOf(cn, (String) r[0]);
                int b = clockOf(cn, (String) r[1]);
                float want = (Integer) r[2] + (Float) r[3];
                for (int[] p : new int[][]{{a, b}, {b, a}}) {
                    Assertions.assertEquals(want, u.getHold(p[0], p[1]) - j.getHold(p[0], p[1]), 1.0f,
                            grade + " hold " + Arrays.toString(r));
                    Assertions.assertEquals(want, u.getSetup(p[0], p[1]) - j.getSetup(p[0], p[1]), 1.0f,
                            grade + " setup " + Arrays.toString(r));
                }
            }
            // The XPHY floor: the clock jitter half and PJ reach 250 ps against a clock of another kind (no PE here);
            // none against itself
            int x = clockOf(cn, "rxphy");
            for (String other : new String[]{"rp", "rpb", "rgtx"}) {
                int o = clockOf(cn, other);
                Assertions.assertEquals(Math.max(250f, j.getHold(x, o)), u.getHold(x, o), 0.01f, other);
                Assertions.assertEquals(Math.max(250f, j.getSetup(o, x)), u.getSetup(o, x), 0.01f, other);
            }
            Assertions.assertEquals(0f, u.getHold(x, x), 1e-3);
            // Against a generator output: PE, and the floor on the jitter half and PJ
            int u0 = clockOf(cn, "ru0");
            Assertions.assertEquals(120f + Math.max(250f, j.getHold(x, u0) + 150f), u.getHold(x, u0), 0.01f);
            // A feedback output clock: no clock jitter and no phase jitter against another clock; the vendor timer's U
            // is the phase error alone (120 ps) against the same generator's output and against its input clock
            int fb = clockOf(cn, "rffb");
            for (String other : new String[]{"rf0", "rpf"}) {
                int o = clockOf(cn, other);
                Assertions.assertEquals(120f, u.getHold(fb, o), 0.01f, other);
                Assertions.assertEquals(120f, u.getSetup(o, fb), 0.01f, other);
            }
        }
    }

    /**
     * A clock network built from constraints alone (no netlist) keeps the names of the pins its clocks are defined
     * on: the lineage terms find no cell for such a clock, and the uncertainty model is still built.
     */
    @Test
    public void testClockNetworkWithoutNetlist() {
        TimingConstraints tc = TimingConstraints.parse((EDIFNetlist) null, Arrays.asList(
                "create_clock -period 10.000 -name p [get_ports clk]",
                "create_clock -period 4.000 -name g [get_pins pll/CLKOUT0]"));
        ClockNetwork cn = ClockNetwork.build((EDIFNetlist) null, tc);
        int p = cn.getClock("p").getId();
        int g = cn.getClock("g").getId();
        Assertions.assertNull(cn.getSourceCell(cn.getClock("g")));
        for (String grade : new String[]{"2MP", "1LP"}) {
            ClockData data = ClockData.get("versal_gen1", grade);
            UncertaintyModel u = data.createUncertaintyModel(cn, tc);
            Assertions.assertTrue(Float.isFinite(u.getSetup(p, g)) && Float.isFinite(u.getHold(g, p)), grade);
            Assertions.assertTrue(Float.isFinite(u.getSetup(g, g)) && Float.isFinite(u.getHold(g, g)), grade);
        }
    }

    /**
     * Data without the new entries (UltraScale+, Versal gen2) times every pair as before: the clock jitter half plus
     * the phase error by the kinds of the two clocks ({@link UncertaintyModel.Coefficients#getPhaseErrorSetup}), no
     * phase jitter, no floor.
     */
    @Test
    public void testDataWithoutTheNewEntries() {
        TestClockNetwork.NetlistBuilder nb = netlist();
        TimingConstraints tc = TimingConstraints.parse(nb.netlist, CONSTRAINTS);
        ClockNetwork cn = ClockNetwork.build(nb.netlist, tc);
        for (String[] fg : new String[][]{{"ultrascaleplus", "2"}, {"ultrascaleplus", "1L"}, {"versal_gen2", "2MP"},
                {"versal_gen2", "1LXP"}}) {
            ClockData data = ClockData.get(fg[0], fg[1]);
            UncertaintyModel.Coefficients coef = data.getCoefficients();
            Assertions.assertFalse(coef.phaseErrorByLineage, fg[0]);
            Assertions.assertFalse(coef.hasPhaseJitter(), fg[0]);
            Assertions.assertTrue(coef.tieFloors.isEmpty(), fg[0]);
            Assertions.assertFalse(coef.feedbackWithoutJitter, fg[0]);
            UncertaintyModel u = data.createUncertaintyModel(cn, tc);
            UncertaintyModel j = new UncertaintyModel(cn.getClocks(), cn, tc, jitterOnly(coef));
            List<Clock> clocks = cn.getClocks();
            for (int l = 0; l < clocks.size(); l++) {
                for (int c = 0; c < clocks.size(); c++) {
                    float pe = l == c ? 0f : coef.getPhaseErrorSetup(clocks.get(l), clocks.get(c));
                    Assertions.assertEquals(j.getSetup(l, c) + pe, u.getSetup(l, c), 1e-3f);
                    Assertions.assertEquals(l == c ? coef.sameClockHold : j.getHold(l, c) + pe, u.getHold(l, c), 1e-3f);
                }
            }
        }
    }
}
