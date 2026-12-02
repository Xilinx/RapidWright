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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.device.IntentCode;
import com.xilinx.rapidwright.device.Node;
import com.xilinx.rapidwright.device.PIP;
import com.xilinx.rapidwright.device.Tile;
import com.xilinx.rapidwright.device.TileTypeEnum;

/**
 * Tests the Versal gen1 clock data of the vertical clock distribution against edge delays of clock routes on empty
 * devices, as reported by the vendor timer at -2MP and -1LP (xcv80: -2MHP). An edge is a node and one node it drives:
 * the model's delay of the edge is the node's class delay plus the delay of the way it is left (tap terms, and the
 * intoMux term when the driven node is a multiplexer); the reference is the difference of the arrival times at the two
 * nodes' inputs. Each class was fitted on two of the devices; the others were not used for its fit (held out). The
 * classes:
 * <ul>
 * <li>multiplexers: CLK_GCLK_MUX_ENC (onto the routing tracks), CLK_GCLK_MUX_VNOC (CLK_REBUF_VERT_VNOC_* tiles),
 * CLK_GCLK_MUX_GT (GT column clock tiles, CLK_GT_*), CLK_GCLK_MUX (the others, with intoMux);</li>
 * <li>vertical routing tracks: CLK_VROUTE_GT (GT and edge clock rebuffer tiles, with the terms of the tap direction and
 * entry end), CLK_VROUTE (the others);</li>
 * <li>distribution lines: CLK_VDISTR_LVL1_XCVP1902, CLK_VDISTR_LVL1_SSIT_GT (GT SSIT clock rebuffer tiles),
 * CLK_VDISTR_LVL1_SSIT and CLK_VDISTR_LVL1 (first level), CLK_VDISTR_LVL21_GT (GT clock rebuffer tiles) and
 * CLK_VDISTR_LVL21 (with the terms of the tap direction and entry end), CLK_VDISTR_LVL2, CLK_VDISTR_LVL3,
 * CLK_VDISTR_SHARED and CLK_VDISTR (row lines, with intoMux).</li>
 * </ul>
 * For the classes with the terms of the tap direction and entry end the model of an edge has the signed tap between
 * the PIPs that enter and leave the node and whether the node is entered at its highest tile. The multiplexer classes
 * also have entering-edge terms (by the class of the node driving the multiplexer, the direction of the edge into it
 * and the class of the node it drives): the reference edges carry no driver, so their model is without those terms,
 * which are tested on cells of multiplexer edges with their drivers.
 */
public class TestVersalVerticalClockDistribution {

    /**
     * Per edge: the class of the driving node, its LENGTH, clock region columns and rows spanned, SLRs crossed,
     * branches, tap X and tap Y towards the driven node, 1 if the driven node is a multiplexer (else 0), then the
     * reference delays (ps) at each grade of the device, each at SLOW_MAX, SLOW_MIN, FAST_MIN and FAST_MAX.
     */
    private static final Object[][] XCVP1902 = {
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 153f, 114f, 79f, 114f, 158f, 117f, 79f, 114f},
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 151f, 112f, 78f, 112f, 155f, 115f, 78f, 112f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 75f, 61f, 39f, 50f, 81f, 66f, 39f, 50f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 84f, 68f, 42f, 56f, 91f, 73f, 42f, 56f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 71f, 59f, 37f, 47f, 78f, 65f, 37f, 47f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 86f, 69f, 42f, 57f, 93f, 75f, 42f, 57f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 62f, 52f, 32f, 40f, 69f, 58f, 32f, 40f},
        {"CLK_GCLK_MUX_VNOC", 0, 0, 0, 0, 1, 0, 0, 0, 79f, 64f, 38f, 52f, 86f, 69f, 38f, 52f},
        {"CLK_VDISTR_LVL1_XCVP1902", 96, 0, 1, 0, 1, 0, 0, 0, 55f, 47f, 35f, 42f, 56f, 48f, 35f, 42f},
        {"CLK_VDISTR_LVL1_XCVP1902", 96, 0, 1, 0, 1, 0, 96, 0, 200f, 174f, 126f, 148f, 203f, 177f, 126f, 148f},
        {"CLK_VDISTR_LVL2", 96, 0, 1, 0, 1, 0, 0, 0, 58f, 49f, 39f, 48f, 63f, 51f, 39f, 48f},
        {"CLK_VDISTR_LVL2", 96, 0, 1, 0, 1, 0, 96, 0, 196f, 170f, 123f, 146f, 199f, 173f, 123f, 146f},
        {"CLK_VDISTR_SHARED", 0, 0, 1, 1, 3, 0, 0, 0, 148f, 128f, 95f, 115f, 156f, 130f, 95f, 115f},
        {"CLK_VDISTR_SHARED", 0, 0, 1, 1, 3, 0, 0, 0, 153f, 131f, 97f, 118f, 159f, 132f, 97f, 118f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 28f, 20f, 24f, 34f, 29f, 20f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 28f, 20f, 24f, 34f, 29f, 20f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 28f, 20f, 24f, 34f, 29f, 20f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 28f, 20f, 24f, 34f, 29f, 20f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 28f, 20f, 24f, 34f, 29f, 20f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 49f, 40f, 28f, 34f, 51f, 42f, 28f, 34f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 50f, 41f, 28f, 34f, 52f, 43f, 28f, 34f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 50f, 42f, 28f, 35f, 52f, 43f, 28f, 35f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 65f, 54f, 35f, 43f, 71f, 59f, 35f, 43f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 45f, 37f, 25f, 31f, 47f, 39f, 25f, 31f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 46f, 38f, 26f, 32f, 49f, 40f, 26f, 32f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 46f, 38f, 26f, 32f, 48f, 40f, 26f, 32f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 72f, 66f, 44f, 47f, 78f, 71f, 44f, 47f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 74f, 61f, 36f, 43f, 80f, 67f, 36f, 43f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 75f, 62f, 36f, 43f, 81f, 68f, 36f, 43f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 75f, 69f, 45f, 49f, 81f, 75f, 45f, 49f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 44f, 37f, 25f, 31f, 46f, 39f, 25f, 31f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 45f, 38f, 26f, 31f, 47f, 40f, 26f, 31f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 45f, 38f, 26f, 31f, 47f, 40f, 26f, 31f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 50f, 42f, 28f, 34f, 52f, 44f, 28f, 34f},
        {"CLK_VDISTR", 40, 0, 0, 0, 1, 0, 40, 0, 156f, 134f, 94f, 112f, 160f, 138f, 94f, 112f},
        {"CLK_VDISTR", 40, 0, 0, 0, 2, 0, 40, 0, 156f, 134f, 94f, 112f, 160f, 138f, 94f, 112f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 56, 0, 171f, 148f, 103f, 123f, 176f, 152f, 103f, 123f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 156f, 134f, 94f, 112f, 160f, 138f, 94f, 112f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 56, 0, 171f, 148f, 103f, 123f, 176f, 152f, 103f, 123f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 207f, 180f, 121f, 147f, 210f, 182f, 121f, 147f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 1, 207f, 180f, 121f, 147f, 210f, 182f, 121f, 147f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 232f, 200f, 132f, 165f, 234f, 202f, 132f, 165f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 233f, 201f, 133f, 166f, 236f, 203f, 133f, 166f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 1, 232f, 200f, 132f, 165f, 234f, 202f, 132f, 165f},
        {"CLK_VROUTE", 96, 0, 1, 0, 4, 0, 96, 1, 233f, 201f, 133f, 166f, 236f, 203f, 133f, 166f},
    };

    private static final Object[][] XCVP1552 = {
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 118f, 96f, 67f, 81f, 123f, 100f, 67f, 81f},
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 152f, 118f, 77f, 101f, 161f, 124f, 77f, 101f},
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 135f, 117f, 78f, 98f, 140f, 120f, 78f, 98f},
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 101f, 85f, 59f, 71f, 104f, 88f, 59f, 71f},
        {"CLK_GCLK_MUX_ENC", 0, 0, 0, 0, 1, 0, 0, 0, 107f, 89f, 61f, 73f, 111f, 92f, 61f, 73f},
        {"CLK_VDISTR_LVL1_SSIT", 96, 0, 1, 0, 2, 0, 0, 0, 131f, 117f, 82f, 97f, 134f, 120f, 82f, 97f},
        {"CLK_VDISTR_LVL1_SSIT", 96, 0, 1, 0, 1, 0, 96, 0, 229f, 205f, 148f, 170f, 233f, 208f, 148f, 170f},
        {"CLK_VDISTR_LVL2", 87, 0, 0, 0, 1, 0, 0, 0, 71f, 60f, 47f, 56f, 79f, 66f, 47f, 56f},
        {"CLK_VDISTR_LVL2", 96, 0, 1, 0, 1, 0, 96, 0, 182f, 162f, 112f, 130f, 187f, 166f, 112f, 130f},
        {"CLK_VDISTR_SHARED", 9, 0, 1, 1, 1, 0, 0, 0, 114f, 104f, 77f, 85f, 117f, 107f, 77f, 85f},
        {"CLK_VDISTR_SHARED", 9, 0, 1, 1, 1, 0, 9, 0, 193f, 176f, 128f, 139f, 197f, 179f, 128f, 139f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f, 34f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f, 35f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 34f, 27f, 19f, 24f, 35f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f, 34f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 35f, 29f, 20f, 25f, 36f, 30f, 20f, 25f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 45f, 36f, 24f, 32f, 47f, 37f, 24f, 32f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 62f, 50f, 31f, 41f, 67f, 55f, 31f, 41f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 72f, 55f, 34f, 48f, 79f, 61f, 34f, 48f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 44f, 28f, 37f, 58f, 46f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 44f, 28f, 37f, 59f, 46f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 43f, 28f, 37f, 59f, 45f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 43f, 27f, 38f, 59f, 45f, 27f, 38f},
        {"CLK_VDISTR", 9, 0, 1, 0, 1, 0, 0, 1, 47f, 42f, 31f, 36f, 50f, 42f, 31f, 36f},
        {"CLK_VDISTR", 40, 0, 0, 0, 2, 0, 40, 0, 141f, 125f, 87f, 102f, 145f, 129f, 87f, 102f},
        {"CLK_VDISTR", 48, 0, 1, 0, 2, 0, 39, 0, 105f, 94f, 66f, 77f, 108f, 97f, 66f, 77f},
        {"CLK_VDISTR", 87, 0, 0, 0, 2, 0, 40, 0, 139f, 123f, 86f, 100f, 143f, 127f, 86f, 100f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 40, 0, 146f, 129f, 90f, 105f, 150f, 133f, 90f, 105f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 56, 0, 156f, 139f, 96f, 112f, 160f, 142f, 96f, 112f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 150f, 133f, 92f, 109f, 154f, 136f, 92f, 109f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 150f, 133f, 93f, 108f, 153f, 136f, 93f, 108f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 55f, 49f, 35f, 41f, 59f, 49f, 35f, 41f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 57f, 50f, 36f, 42f, 61f, 51f, 36f, 42f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 2, 0, 0, 1, 55f, 49f, 35f, 42f, 61f, 51f, 35f, 42f},
        {"CLK_VDISTR_LVL3", 87, 0, 0, 0, 1, 0, 0, 1, 61f, 54f, 39f, 46f, 66f, 55f, 39f, 46f},
        {"CLK_VROUTE", 9, 0, 1, 1, 1, 0, 9, 0, 114f, 103f, 70f, 82f, 115f, 105f, 70f, 82f},
        {"CLK_VROUTE", 48, 0, 1, 0, 1, 0, 48, 0, 150f, 137f, 89f, 107f, 155f, 142f, 89f, 107f},
        {"CLK_VROUTE", 48, 0, 1, 0, 2, 0, 48, 1, 150f, 137f, 88f, 107f, 155f, 141f, 88f, 107f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 216f, 176f, 115f, 149f, 222f, 181f, 115f, 149f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 1, 215f, 176f, 115f, 148f, 221f, 180f, 115f, 148f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 234f, 204f, 131f, 164f, 241f, 210f, 131f, 164f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 237f, 206f, 133f, 165f, 244f, 212f, 133f, 165f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 1, 229f, 197f, 127f, 159f, 235f, 203f, 127f, 159f},
    };

    private static final Object[][] XCVP1202 = {
        {"CLK_VDISTR_LVL1_SSIT", 96, 0, 1, 0, 1, 0, 0, 0, 130f, 115f, 82f, 96f, 133f, 118f, 82f, 96f},
        {"CLK_VDISTR_LVL1_SSIT", 96, 0, 1, 0, 1, 0, 96, 0, 216f, 192f, 132f, 153f, 219f, 195f, 132f, 153f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f, 35f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 35f, 28f, 20f, 25f, 36f, 29f, 20f, 25f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 34f, 27f, 19f, 24f, 35f, 28f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 35f, 29f, 20f, 25f, 36f, 30f, 20f, 25f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 37f, 28f, 20f, 26f, 38f, 29f, 20f, 26f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 58f, 45f, 29f, 39f, 61f, 48f, 29f, 39f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 68f, 51f, 31f, 45f, 76f, 56f, 31f, 45f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 44f, 28f, 37f, 58f, 46f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 43f, 28f, 36f, 57f, 46f, 28f, 36f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 44f, 28f, 37f, 59f, 46f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 43f, 28f, 38f, 59f, 45f, 28f, 38f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 42f, 27f, 37f, 58f, 45f, 27f, 37f},
        {"CLK_VDISTR", 9, 0, 1, 0, 1, 0, 0, 1, 47f, 42f, 31f, 36f, 50f, 42f, 31f, 36f},
        {"CLK_VDISTR", 40, 0, 0, 0, 2, 0, 40, 0, 138f, 121f, 85f, 100f, 142f, 124f, 85f, 100f},
        {"CLK_VDISTR", 48, 0, 1, 0, 1, 0, 0, 1, 58f, 49f, 38f, 45f, 64f, 54f, 38f, 45f},
        {"CLK_VDISTR", 48, 0, 1, 0, 2, 0, 39, 0, 104f, 93f, 66f, 77f, 107f, 95f, 66f, 77f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 0, 1, 55f, 47f, 36f, 43f, 62f, 52f, 36f, 43f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 56, 0, 164f, 145f, 101f, 118f, 168f, 149f, 101f, 118f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 147f, 130f, 91f, 107f, 151f, 134f, 91f, 107f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 55f, 49f, 35f, 41f, 59f, 49f, 35f, 41f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 55f, 49f, 35f, 41f, 59f, 49f, 35f, 41f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 55f, 49f, 35f, 41f, 59f, 49f, 35f, 41f},
        {"CLK_VROUTE", 48, 0, 1, 0, 1, 0, 9, 1, 120f, 105f, 68f, 92f, 123f, 98f, 68f, 92f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 215f, 176f, 115f, 148f, 221f, 180f, 115f, 148f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 1, 216f, 176f, 115f, 149f, 222f, 181f, 115f, 149f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 236f, 203f, 131f, 163f, 242f, 208f, 131f, 163f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 237f, 206f, 133f, 165f, 244f, 212f, 133f, 165f},
        {"CLK_VROUTE", 96, 0, 1, 0, 2, 0, 0, 1, 117f, 94f, 66f, 86f, 134f, 107f, 66f, 86f},
    };

    /**
     * xcvp1402: first level lines in CLK_REBUF_VERT_VNOC_* and other tiles of the same types as xcvp1902's, but with the
     * delays of the other devices' lines (eight distinct edges, some with the same features and delays).
     */
    private static final Object[][] XCVP1402 = {
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 2, 0, 0, 0, 134f, 120f, 90f, 105f, 135f, 121f, 90f, 105f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 2, 0, 0, 0, 134f, 120f, 90f, 105f, 135f, 121f, 90f, 105f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 1, 0, 0, 0, 134f, 120f, 90f, 105f, 135f, 121f, 90f, 105f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 1, 0, 96, 0, 177f, 160f, 115f, 132f, 178f, 161f, 115f, 132f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 2, 0, 96, 0, 240f, 218f, 159f, 180f, 242f, 219f, 159f, 180f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 1, 0, 96, 0, 240f, 218f, 159f, 180f, 242f, 219f, 159f, 180f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 2, 0, 96, 0, 240f, 218f, 159f, 180f, 242f, 219f, 159f, 180f},
        {"CLK_VDISTR_LVL1", 96, 0, 1, 0, 1, 0, 96, 0, 240f, 218f, 159f, 180f, 242f, 219f, 159f, 180f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 45f, 39f, 28f, 33f, 47f, 40f, 28f, 33f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 78f, 66f, 41f, 52f, 84f, 70f, 41f, 52f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 79f, 67f, 42f, 53f, 85f, 72f, 42f, 53f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 67f, 59f, 37f, 44f, 73f, 64f, 37f, 44f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 68f, 59f, 37f, 45f, 75f, 65f, 37f, 45f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 69f, 60f, 38f, 45f, 76f, 66f, 38f, 45f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 40f, 34f, 23f, 28f, 41f, 35f, 23f, 28f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 62f, 54f, 34f, 41f, 69f, 59f, 34f, 41f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 45f, 29f, 36f, 57f, 48f, 29f, 36f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 45f, 29f, 36f, 57f, 48f, 29f, 36f},
        {"CLK_VDISTR", 40, 0, 0, 0, 1, 0, 40, 0, 138f, 124f, 93f, 107f, 139f, 125f, 93f, 107f},
        {"CLK_VDISTR", 40, 0, 0, 0, 2, 0, 40, 0, 139f, 125f, 94f, 108f, 140f, 126f, 94f, 108f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 40, 0, 138f, 124f, 93f, 107f, 139f, 125f, 93f, 107f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 56, 0, 165f, 148f, 111f, 127f, 166f, 149f, 111f, 127f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 138f, 124f, 93f, 107f, 139f, 125f, 93f, 107f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 56, 0, 165f, 148f, 111f, 127f, 166f, 149f, 111f, 127f},
        {"CLK_VROUTE", 0, 0, 0, 0, 1, 0, 0, 1, 100f, 82f, 59f, 76f, 106f, 85f, 59f, 76f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 212f, 191f, 136f, 159f, 215f, 193f, 136f, 159f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 1, 212f, 191f, 136f, 159f, 215f, 193f, 136f, 159f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 234f, 210f, 147f, 176f, 237f, 213f, 147f, 176f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 245f, 220f, 154f, 184f, 247f, 222f, 154f, 184f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 1, 240f, 216f, 151f, 180f, 243f, 218f, 151f, 180f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 1, 245f, 220f, 154f, 184f, 247f, 222f, 154f, 184f},
        {"CLK_VROUTE", 96, 0, 1, 0, 2, 0, 40, 1, 156f, 142f, 103f, 121f, 159f, 144f, 103f, 121f},
    };

    /** xcv80, at -2MHP only */
    private static final Object[][] XCV80 = {
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 33f, 27f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 34f, 27f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 0, 34f, 27f, 19f, 24f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 35f, 29f, 20f, 25f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 49f, 41f, 27f, 34f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 63f, 49f, 31f, 41f},
        {"CLK_GCLK_MUX", 0, 0, 0, 0, 1, 0, 0, 1, 75f, 59f, 36f, 49f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 54f, 43f, 28f, 36f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 44f, 28f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 55f, 42f, 27f, 37f},
        {"CLK_GCLK_MUX_GT", 0, 0, 0, 0, 1, 0, 0, 0, 56f, 45f, 29f, 38f},
        {"CLK_VDISTR", 9, 0, 1, 0, 1, 0, 0, 1, 47f, 42f, 31f, 36f},
        {"CLK_VDISTR", 48, 0, 1, 0, 1, 0, 39, 0, 104f, 94f, 66f, 77f},
        {"CLK_VDISTR", 87, 0, 0, 0, 1, 0, 40, 0, 149f, 132f, 92f, 107f},
        {"CLK_VDISTR", 87, 0, 0, 0, 2, 0, 47, 0, 145f, 129f, 91f, 104f},
        {"CLK_VDISTR", 96, 0, 1, 0, 1, 0, 40, 0, 149f, 132f, 92f, 107f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 146f, 128f, 90f, 106f},
        {"CLK_VDISTR", 96, 0, 1, 0, 2, 0, 40, 0, 152f, 135f, 95f, 110f},
        {"CLK_VDISTR_LVL3", 48, 0, 1, 0, 1, 0, 0, 1, 55f, 49f, 35f, 41f},
        {"CLK_VDISTR_LVL3", 87, 0, 0, 0, 1, 0, 0, 1, 61f, 54f, 39f, 46f},
        {"CLK_VDISTR_LVL3", 87, 0, 0, 0, 1, 0, 87, 0, 228f, 204f, 134f, 154f},
        {"CLK_VDISTR_LVL3", 87, 0, 0, 0, 2, 0, 87, 1, 212f, 189f, 121f, 144f},
        {"CLK_VDISTR_LVL3", 87, 0, 0, 0, 2, 0, 87, 1, 233f, 206f, 132f, 157f},
        {"CLK_VDISTR_LVL3", 96, 0, 1, 0, 1, 0, 96, 0, 194f, 171f, 112f, 141f},
        {"CLK_VDISTR_LVL3", 96, 0, 1, 0, 1, 0, 96, 0, 214f, 190f, 126f, 153f},
        {"CLK_VDISTR_LVL3", 96, 0, 1, 0, 1, 0, 96, 0, 262f, 232f, 152f, 176f},
        {"CLK_VROUTE", 9, 0, 1, 1, 1, 0, 0, 1, 109f, 101f, 68f, 80f},
        {"CLK_VROUTE", 48, 0, 1, 0, 1, 0, 9, 1, 120f, 105f, 68f, 92f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 169f, 155f, 103f, 118f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 0, 216f, 176f, 115f, 149f},
        {"CLK_VROUTE", 87, 0, 0, 0, 1, 0, 87, 1, 216f, 176f, 115f, 149f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 211f, 193f, 128f, 151f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 0, 237f, 206f, 133f, 165f},
        {"CLK_VROUTE", 96, 0, 1, 0, 1, 0, 96, 1, 212f, 194f, 129f, 151f},
    };

    /**
     * The edges of the classes with terms of the tap direction and entry end (clock v4: CLK_VDISTR_LVL21, CLK_VROUTE_GT)
     * and of the classes added with them (CLK_VDISTR_LVL21_GT, CLK_VDISTR_LVL1_SSIT_GT), all edges of the probe routes
     * that have no delay tap, sorted by entry end and tap direction and then by their features, 16 evenly spaced (so
     * that every entry end and tap direction is there in about its share of the edges). Per edge: the class of the
     * driving node, its LENGTH, clock region columns and rows spanned, SLRs crossed, branches, tap X, the SIGNED tap Y
     * (the tile Y coordinate of the PIP leaving the node minus that of the PIP entering it), 1 if the driven node is a
     * multiplexer (else 0), 1 if the node is entered at its highest tile (else 0), then the reference delays (ps) at each
     * grade of the device, each at SLOW_MAX, SLOW_MIN, FAST_MIN and FAST_MAX.
     */
    private static final Object[][] DIR_XCVP1902 = {
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 0, 1, 242f, 209f, 139f, 166f, 244f, 211f, 139f, 166f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 0, 1, 342f, 296f, 197f, 234f, 345f, 298f, 197f, 234f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 286f, 246f, 162f, 202f, 289f, 249f, 162f, 202f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 66f, 56f, 41f, 50f, 68f, 58f, 41f, 50f},
        {"CLK_VROUTE_GT", 0, 0, 1, 1, 1, 0, 0, 0, 0, 112f, 96f, 63f, 83f, 114f, 99f, 63f, 83f},
        {"CLK_VROUTE_GT", 0, 0, 1, 1, 1, 0, 0, 0, 0, 155f, 133f, 85f, 112f, 158f, 136f, 85f, 112f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 117f, 99f, 66f, 90f, 124f, 96f, 66f, 90f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 5, 0, 0, 1, 0, 112f, 95f, 64f, 86f, 119f, 92f, 64f, 86f},
        {"CLK_VROUTE_GT", 40, 0, 0, 0, 1, 0, 40, 1, 0, 153f, 133f, 91f, 110f, 158f, 138f, 91f, 110f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 355f, 306f, 203f, 253f, 359f, 310f, 203f, 253f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 273f, 237f, 158f, 192f, 276f, 239f, 158f, 192f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 0, 0, 178f, 155f, 106f, 127f, 184f, 161f, 106f, 127f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 1, 0, 177f, 155f, 106f, 127f, 184f, 161f, 106f, 127f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 0, 0, 156f, 136f, 94f, 113f, 162f, 142f, 94f, 113f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 156f, 136f, 94f, 113f, 162f, 142f, 94f, 113f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 156f, 136f, 94f, 113f, 162f, 142f, 94f, 113f},
    };

    private static final Object[][] DIR_XCVP1402 = {
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 0, 1, 293f, 264f, 186f, 218f, 296f, 267f, 186f, 218f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 299f, 270f, 190f, 222f, 302f, 273f, 190f, 222f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 114f, 94f, 69f, 88f, 123f, 100f, 69f, 88f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 0, 0, 262f, 237f, 168f, 194f, 264f, 239f, 168f, 194f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 1, 0, 262f, 237f, 168f, 194f, 264f, 239f, 168f, 194f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 303f, 272f, 189f, 226f, 306f, 275f, 189f, 226f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 306f, 274f, 190f, 229f, 309f, 277f, 190f, 229f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 306f, 274f, 190f, 229f, 309f, 277f, 190f, 229f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 306f, 274f, 190f, 229f, 309f, 277f, 190f, 229f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 0, 0, 169f, 153f, 115f, 133f, 170f, 154f, 115f, 133f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 1, 0, 166f, 150f, 114f, 131f, 168f, 152f, 114f, 131f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 40, 1, 0, 145f, 131f, 100f, 116f, 147f, 133f, 100f, 116f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 148f, 134f, 102f, 118f, 150f, 136f, 102f, 118f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 148f, 134f, 102f, 118f, 150f, 136f, 102f, 118f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 148f, 134f, 102f, 118f, 150f, 136f, 102f, 118f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 149f, 134f, 102f, 119f, 150f, 136f, 102f, 119f},
    };

    private static final Object[][] DIR_XCVP1552 = {
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 156f, 138f, 105f, 123f, 158f, 140f, 105f, 123f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 162f, 143f, 108f, 127f, 163f, 145f, 108f, 127f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 174f, 153f, 107f, 125f, 178f, 157f, 107f, 125f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 156f, 138f, 105f, 123f, 158f, 140f, 105f, 123f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 173f, 153f, 106f, 124f, 178f, 157f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 67f, 60f, 48f, 57f, 68f, 61f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 71f, 63f, 46f, 55f, 75f, 63f, 46f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 73f, 65f, 48f, 57f, 77f, 65f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 2, 0, 0, 1, 1, 71f, 63f, 46f, 55f, 75f, 63f, 46f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f, 75f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f, 75f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 70f, 62f, 50f, 59f, 71f, 63f, 50f, 59f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 72f, 64f, 47f, 56f, 76f, 63f, 47f, 56f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 158f, 140f, 106f, 124f, 160f, 142f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 160f, 142f, 107f, 126f, 162f, 143f, 107f, 126f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 174f, 155f, 107f, 125f, 179f, 159f, 107f, 125f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 112f, 101f, 71f, 84f, 115f, 103f, 71f, 84f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 102f, 72f, 85f, 117f, 105f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 101f, 72f, 85f, 116f, 103f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 2, 0, -48, 1, 1, 119f, 105f, 75f, 88f, 121f, 108f, 75f, 88f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, -96, 1, 1, 215f, 190f, 137f, 159f, 216f, 192f, 137f, 159f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 123f, 110f, 78f, 91f, 126f, 112f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 124f, 111f, 78f, 91f, 126f, 113f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 2, 0, 0, 1, 1, 124f, 110f, 78f, 92f, 126f, 113f, 78f, 92f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 1, 141f, 125f, 92f, 107f, 143f, 127f, 92f, 107f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 1, 141f, 125f, 91f, 108f, 142f, 126f, 91f, 108f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 0, 69f, 61f, 46f, 54f, 71f, 63f, 46f, 54f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 2, 0, 0, 1, 0, 89f, 79f, 60f, 72f, 92f, 77f, 60f, 72f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 103f, 119f, 169f, 151f, 103f, 119f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 173f, 155f, 108f, 123f, 175f, 157f, 108f, 123f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 268f, 240f, 171f, 196f, 270f, 241f, 171f, 196f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 269f, 239f, 171f, 197f, 270f, 240f, 171f, 197f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 100f, 88f, 63f, 74f, 101f, 90f, 63f, 74f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 102f, 90f, 65f, 76f, 104f, 92f, 65f, 76f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 190f, 167f, 121f, 142f, 191f, 170f, 121f, 142f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 190f, 167f, 121f, 142f, 191f, 170f, 121f, 142f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 63f, 56f, 42f, 49f, 64f, 57f, 42f, 49f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 64f, 57f, 43f, 51f, 66f, 59f, 43f, 51f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 69f, 61f, 48f, 57f, 74f, 62f, 48f, 57f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 2, 0, 0, 1, 1, 71f, 63f, 49f, 58f, 76f, 63f, 49f, 58f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 0, 69f, 62f, 46f, 54f, 71f, 64f, 46f, 54f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 77f, 69f, 53f, 63f, 82f, 68f, 53f, 63f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 96f, 85f, 61f, 72f, 98f, 87f, 61f, 72f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 98f, 87f, 62f, 73f, 101f, 89f, 62f, 73f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 101f, 90f, 64f, 75f, 103f, 92f, 64f, 75f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 101f, 89f, 64f, 75f, 103f, 91f, 64f, 75f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 185f, 164f, 118f, 139f, 186f, 165f, 118f, 139f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 185f, 164f, 118f, 139f, 187f, 166f, 118f, 139f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, -87, 1, 1, 241f, 209f, 139f, 171f, 244f, 211f, 139f, 171f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 262f, 226f, 152f, 183f, 263f, 229f, 152f, 183f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 110f, 89f, 63f, 81f, 126f, 101f, 63f, 81f},
        {"CLK_VROUTE_GT", 40, 0, 0, 0, 1, 0, 40, 1, 0, 157f, 137f, 94f, 113f, 163f, 142f, 94f, 113f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 0, 0, 289f, 238f, 154f, 197f, 296f, 243f, 154f, 197f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 1, 0, 289f, 238f, 154f, 197f, 296f, 243f, 154f, 197f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 314f, 269f, 173f, 216f, 323f, 276f, 173f, 216f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 314f, 269f, 173f, 216f, 323f, 276f, 173f, 216f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, -47, 1, 0, 158f, 138f, 95f, 114f, 164f, 143f, 95f, 114f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 0, 0, 179f, 156f, 107f, 128f, 186f, 162f, 107f, 128f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 1, 0, 179f, 156f, 107f, 128f, 186f, 162f, 107f, 128f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 40, 1, 0, 147f, 130f, 88f, 106f, 152f, 134f, 88f, 106f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 40, 1, 0, 156f, 137f, 94f, 113f, 162f, 142f, 94f, 113f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 151f, 133f, 90f, 109f, 155f, 137f, 90f, 109f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 152f, 134f, 91f, 110f, 157f, 138f, 91f, 110f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 169f, 147f, 101f, 122f, 176f, 153f, 101f, 122f},
    };

    private static final Object[][] DIR_XCVP1202 = {
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 173f, 154f, 106f, 123f, 178f, 158f, 106f, 123f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 173f, 153f, 106f, 124f, 178f, 157f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 174f, 153f, 107f, 125f, 178f, 157f, 107f, 125f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 175f, 153f, 107f, 125f, 179f, 157f, 107f, 125f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 71f, 63f, 46f, 55f, 75f, 63f, 46f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 73f, 65f, 48f, 57f, 77f, 65f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 73f, 65f, 48f, 57f, 77f, 65f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 46f, 55f, 75f, 62f, 46f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f, 75f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f, 75f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 72f, 64f, 47f, 56f, 76f, 63f, 47f, 56f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 73f, 64f, 47f, 56f, 76f, 63f, 47f, 56f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 170f, 151f, 105f, 121f, 175f, 155f, 105f, 121f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 170f, 150f, 105f, 122f, 175f, 155f, 105f, 122f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 174f, 155f, 107f, 124f, 179f, 159f, 107f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 174f, 154f, 107f, 125f, 179f, 159f, 107f, 125f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 112f, 100f, 71f, 84f, 115f, 102f, 71f, 84f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 102f, 72f, 85f, 117f, 105f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 102f, 72f, 85f, 117f, 105f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 101f, 72f, 85f, 117f, 104f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 123f, 110f, 78f, 91f, 126f, 112f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 123f, 110f, 78f, 91f, 126f, 112f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 124f, 111f, 78f, 91f, 126f, 113f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 124f, 111f, 78f, 91f, 126f, 113f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 0, 69f, 61f, 46f, 54f, 71f, 63f, 46f, 54f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 0, 76f, 67f, 50f, 59f, 78f, 69f, 50f, 59f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 160f, 143f, 100f, 116f, 163f, 146f, 100f, 116f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 104f, 119f, 168f, 151f, 104f, 119f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 104f, 119f, 169f, 151f, 104f, 119f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 103f, 119f, 169f, 151f, 103f, 119f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 103f, 120f, 169f, 151f, 103f, 120f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 148f, 103f, 120f, 169f, 151f, 103f, 120f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 100f, 88f, 63f, 74f, 101f, 90f, 63f, 74f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 100f, 88f, 63f, 74f, 101f, 90f, 63f, 74f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 102f, 90f, 65f, 76f, 104f, 92f, 65f, 76f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 102f, 91f, 65f, 76f, 104f, 92f, 65f, 76f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 63f, 56f, 42f, 49f, 64f, 57f, 42f, 49f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 63f, 56f, 42f, 49f, 64f, 57f, 42f, 49f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 64f, 57f, 43f, 51f, 66f, 59f, 43f, 51f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 0, 68f, 60f, 45f, 53f, 70f, 62f, 45f, 53f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 0, 69f, 62f, 46f, 54f, 71f, 64f, 46f, 54f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 0, 69f, 62f, 46f, 54f, 71f, 64f, 46f, 54f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 96f, 85f, 61f, 72f, 98f, 87f, 61f, 72f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 97f, 87f, 62f, 73f, 99f, 89f, 62f, 73f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 98f, 87f, 62f, 73f, 100f, 89f, 62f, 73f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 98f, 87f, 62f, 73f, 101f, 89f, 62f, 73f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 101f, 89f, 64f, 75f, 103f, 91f, 64f, 75f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 101f, 89f, 64f, 75f, 103f, 91f, 64f, 75f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 0, 1, 258f, 224f, 151f, 181f, 260f, 227f, 151f, 181f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 0, 1, 1, 109f, 89f, 62f, 81f, 126f, 101f, 62f, 81f},
        {"CLK_VROUTE_GT", 39, 0, 0, 0, 1, 0, 39, 1, 0, 86f, 76f, 53f, 62f, 89f, 78f, 53f, 62f},
        {"CLK_VROUTE_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 166f, 145f, 97f, 120f, 168f, 147f, 97f, 120f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 0, 0, 289f, 238f, 154f, 197f, 296f, 243f, 154f, 197f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 1, 0, 279f, 246f, 160f, 190f, 286f, 253f, 160f, 190f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 2, 0, 87, 1, 0, 289f, 238f, 154f, 197f, 296f, 243f, 154f, 197f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 314f, 269f, 173f, 216f, 323f, 276f, 173f, 216f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 314f, 269f, 173f, 216f, 323f, 276f, 173f, 216f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 0, 0, 169f, 147f, 100f, 120f, 174f, 151f, 100f, 120f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 1, 0, 172f, 150f, 101f, 122f, 177f, 154f, 101f, 122f},
        {"CLK_VROUTE_GT", 48, 0, 1, 0, 1, 0, 39, 1, 0, 143f, 126f, 85f, 102f, 148f, 130f, 85f, 102f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 40, 1, 0, 147f, 130f, 88f, 106f, 152f, 134f, 88f, 106f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 0, 0, 152f, 134f, 91f, 110f, 157f, 138f, 91f, 110f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 151f, 133f, 90f, 109f, 155f, 137f, 90f, 109f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 152f, 134f, 91f, 110f, 157f, 138f, 91f, 110f},
    };

    /** xcv80, at -2MHP only */
    private static final Object[][] DIR_XCV80 = {
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 156f, 138f, 105f, 123f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 162f, 143f, 108f, 127f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 173f, 153f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 175f, 153f, 107f, 125f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 173f, 153f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 69f, 61f, 49f, 59f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 71f, 63f, 46f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 73f, 65f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 2, 0, 0, 1, 1, 73f, 65f, 48f, 57f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 0, 0, 0, 0, 1, 0, 0, 1, 0, 71f, 63f, 47f, 55f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 70f, 62f, 50f, 59f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 72f, 64f, 47f, 56f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 158f, 141f, 106f, 123f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 158f, 140f, 106f, 124f},
        {"CLK_VDISTR_LVL1_SSIT_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 170f, 150f, 105f, 122f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 112f, 101f, 71f, 84f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114f, 102f, 72f, 85f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 2, 0, -48, 1, 1, 116f, 104f, 73f, 86f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, -96, 1, 1, 211f, 188f, 136f, 157f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, -96, 1, 1, 214f, 190f, 138f, 159f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 2, 0, -96, 1, 1, 219f, 195f, 141f, 163f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 124f, 111f, 78f, 91f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 1, 140f, 125f, 91f, 108f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 1, 141f, 125f, 91f, 107f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 2, 0, 0, 1, 1, 143f, 127f, 92f, 108f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 0, 77f, 69f, 53f, 64f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 2, 0, 0, 1, 0, 89f, 80f, 61f, 73f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 168f, 150f, 104f, 120f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 260f, 231f, 166f, 191f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 268f, 240f, 171f, 196f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 276f, 246f, 175f, 201f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, -48, 1, 1, 100f, 88f, 63f, 74f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 2, 0, -48, 1, 1, 100f, 88f, 63f, 74f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, -96, 1, 1, 192f, 169f, 123f, 144f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 2, 0, -96, 1, 1, 189f, 166f, 120f, 141f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 63f, 56f, 42f, 49f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 1, 63f, 56f, 42f, 49f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 69f, 61f, 48f, 57f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 0, 1, 1, 70f, 62f, 48f, 57f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 2, 0, 0, 1, 1, 71f, 63f, 49f, 58f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 0, 1, 0, 68f, 60f, 45f, 53f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 0, 1, 0, 77f, 69f, 53f, 63f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 96f, 85f, 61f, 72f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 98f, 87f, 62f, 73f},
        {"CLK_VDISTR_LVL21_GT", 48, 0, 1, 0, 1, 0, 48, 1, 0, 101f, 89f, 64f, 75f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 181f, 162f, 117f, 136f},
        {"CLK_VDISTR_LVL21_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 185f, 164f, 118f, 139f},
        {"CLK_VROUTE_GT", 9, 0, 1, 1, 1, 0, -9, 0, 1, 137f, 120f, 85f, 105f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -96, 0, 1, 262f, 226f, 152f, 183f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 0, 1, 1, 99f, 87f, 59f, 76f},
        {"CLK_VROUTE_GT", 9, 0, 1, 1, 1, 0, 9, 0, 0, 138f, 122f, 89f, 108f},
        {"CLK_VROUTE_GT", 48, 0, 1, 0, 1, 0, 48, 0, 0, 176f, 154f, 100f, 129f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 87, 0, 0, 289f, 238f, 154f, 197f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 56, 1, 0, 229f, 201f, 133f, 162f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 0, 0, 314f, 269f, 173f, 216f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 96, 1, 0, 297f, 258f, 170f, 209f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, -47, 1, 0, 158f, 138f, 95f, 114f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 0, 0, 179f, 156f, 107f, 128f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, -56, 1, 0, 179f, 156f, 107f, 128f},
        {"CLK_VROUTE_GT", 87, 0, 0, 0, 1, 0, 40, 1, 0, 147f, 130f, 88f, 106f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 151f, 133f, 90f, 109f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 152f, 134f, 91f, 110f},
        {"CLK_VROUTE_GT", 96, 0, 1, 0, 1, 0, 40, 1, 0, 169f, 147f, 101f, 122f},
    };

    /**
     * The eight cells of CLK_VDISTR_LVL21 on xcvp1552 (lines of 48 and 96 tiles entered at their lowest or highest tile,
     * left at tap 0 or at their other end; one branch), in the format of {@link #DIR_XCVP1552} with each cell's MEAN
     * reference delay over its edges (9 to 25 edges per cell; 2 for the 96-tile line entered low and left at tap 0).
     */
    private static final Object[][] LVL21_CELLS_XCVP1552 = {
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 0, 71.8f, 63.8f, 47.5f, 56.4f, 73.8f, 65.8f, 47.5f, 56.4f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 48, 1, 0, 165.4f, 147.9f, 103.2f, 119.0f, 168.3f, 150.7f, 103.2f, 119.0f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, 0, 1, 1, 123.9f, 110.5f, 78.3f, 91.1f, 126.2f, 112.5f, 78.3f, 91.1f},
        {"CLK_VDISTR_LVL21", 48, 0, 1, 0, 1, 0, -48, 1, 1, 114.8f, 102.1f, 72.5f, 85.1f, 117.2f, 104.5f, 72.5f, 85.1f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 0, 76.7f, 69.2f, 52.9f, 63.9f, 81.6f, 69.2f, 52.9f, 63.9f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 96, 1, 0, 267.7f, 239.0f, 170.3f, 195.8f, 269.1f, 240.3f, 170.3f, 195.8f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, 0, 1, 1, 140.9f, 124.9f, 91.9f, 107.4f, 142.3f, 126.5f, 91.9f, 107.4f},
        {"CLK_VDISTR_LVL21", 96, 0, 1, 0, 1, 0, -96, 1, 1, 213.6f, 189.7f, 137.0f, 158.6f, 214.8f, 191.5f, 137.0f, 158.6f},
    };

    /**
     * The bound of a class's mean error (sum of |model - reference| / sum of reference over its edges and the four
     * corners) per device, for the classes with new terms: the error of the class over all the device's edges of
     * its kind on the empty device at the worst corner of the grades tested, plus 5 points. The other classes keep
     * 20 % (25 % for CLK_VDISTR_LVL1, which keeps the 2026.2.0 terms).
     */
    private static final Map<String, Float> LIMITS = new HashMap<>();

    /** The classes each device was not used to fit, with grade (empty: every grade tested) */
    private static final Map<String, Set<String>> HELD_OUT = new HashMap<>();

    private static void limits(String device, Object... classAndLimit) {
        for (int i = 0; i < classAndLimit.length; i += 2) {
            LIMITS.put(device + " " + classAndLimit[i], (Float) classAndLimit[i + 1]);
        }
    }

    static {
        limits("xcvp1902", "CLK_GCLK_MUX", 35.6f, "CLK_VDISTR", 9.5f, "CLK_VROUTE", 8.4f, "CLK_VROUTE_GT", 20.7f);
        limits("xcvp1552", "CLK_GCLK_MUX", 26.4f, "CLK_GCLK_MUX_GT", 5.7f, "CLK_VDISTR", 11.0f, "CLK_VDISTR_LVL21", 6.7f,
                "CLK_VDISTR_LVL3", 16.5f, "CLK_VROUTE", 12.5f, "CLK_VROUTE_GT", 12.0f, "CLK_VDISTR_LVL21_GT", 11.2f,
                "CLK_VDISTR_LVL1_SSIT_GT", 9.0f);
        limits("xcvp1202", "CLK_GCLK_MUX", 25.2f, "CLK_GCLK_MUX_GT", 5.8f, "CLK_VDISTR", 12.0f, "CLK_VDISTR_LVL21", 6.3f,
                "CLK_VDISTR_LVL3", 20.6f, "CLK_VROUTE", 9.6f, "CLK_VROUTE_GT", 14.9f, "CLK_VDISTR_LVL21_GT", 14.6f,
                "CLK_VDISTR_LVL1_SSIT_GT", 7.0f);
        limits("xcvp1402", "CLK_GCLK_MUX", 55.8f, "CLK_GCLK_MUX_GT", 10.6f, "CLK_VDISTR", 14.9f, "CLK_VROUTE", 17.8f,
                "CLK_VROUTE_GT", 16.2f);
        limits("xcv80", "CLK_GCLK_MUX", 25.5f, "CLK_GCLK_MUX_GT", 6.4f, "CLK_VDISTR", 10.3f, "CLK_VDISTR_LVL21", 6.7f,
                "CLK_VDISTR_LVL3", 13.3f, "CLK_VROUTE", 14.1f, "CLK_VROUTE_GT", 13.3f, "CLK_VDISTR_LVL21_GT", 11.2f,
                "CLK_VDISTR_LVL1_SSIT_GT", 8.4f);
        HELD_OUT.put("xcvp1902", new TreeSet<>(Arrays.asList("CLK_GCLK_MUX", "CLK_VROUTE_GT")));
        HELD_OUT.put("xcvp1552", new TreeSet<>());
        HELD_OUT.put("xcvp1202", new TreeSet<>(Arrays.asList("CLK_VDISTR_LVL1_SSIT", "CLK_GCLK_MUX_GT", "CLK_VDISTR",
                "CLK_VDISTR_LVL3", "CLK_VROUTE", "CLK_VROUTE_GT", "CLK_VDISTR_LVL21", "CLK_VDISTR_LVL21_GT")));
        HELD_OUT.put("xcvp1402", new TreeSet<>(Arrays.asList("CLK_VDISTR_LVL1", "CLK_GCLK_MUX", "CLK_GCLK_MUX_GT",
                "CLK_VDISTR", "CLK_VROUTE", "CLK_VROUTE_GT")));
        HELD_OUT.put("xcv80", new TreeSet<>(Arrays.asList("CLK_GCLK_MUX", "CLK_VDISTR", "CLK_VROUTE")));
    }

    private static boolean isHeldOut(String device, String cls, String grade) {
        Set<String> s = HELD_OUT.get(device);
        return s.contains(cls) || s.contains(cls + " " + grade);
    }

    @ParameterizedTest
    @CsvSource({
            "xcvp1902,2MP,0",
            "xcvp1902,1LP,1",
            "xcvp1552,2MP,0",
            "xcvp1552,1LP,1",
            "xcvp1202,2MP,0",
            "xcvp1202,1LP,1",
            "xcvp1402,2MP,0",
            "xcvp1402,1LP,1",
            "xcv80,2MHP,0"
    })
    public void testVerticalDistributionAgainstReference(String device, String grade, int column) {
        ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
        Object[][] edges = device.equals("xcvp1902") ? XCVP1902 : device.equals("xcvp1552") ? XCVP1552
                : device.equals("xcvp1202") ? XCVP1202 : device.equals("xcvp1402") ? XCVP1402 : XCV80;
        Object[][] directionEdges = device.equals("xcvp1902") ? DIR_XCVP1902 : device.equals("xcvp1552") ? DIR_XCVP1552
                : device.equals("xcvp1202") ? DIR_XCVP1202 : device.equals("xcvp1402") ? DIR_XCVP1402 : DIR_XCV80;
        // class -> {sum |error|, sum reference, sum error, edges} per corner
        Map<String, float[][]> sums = new LinkedHashMap<>();
        for (int i = 0; i < edges.length + directionEdges.length; i++) {
            // (the rows of the direction edges have the signed tap Y and the entry end)
            boolean direction = i >= edges.length;
            Object[] e = direction ? directionEdges[i - edges.length] : edges[i];
            String name = (String) e[0];
            int cls = p.getClassIndex(name);
            Assertions.assertTrue(cls >= 0, name);
            float[][] s = sums.computeIfAbsent(name, (k) -> new float[ClockDelayParams.NUM_CORNERS][4]);
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                float model = modelDelay(p, cls, c, e, direction);
                float reference = (Float) e[(direction ? 10 : 9) + column * ClockDelayParams.NUM_CORNERS + c];
                // Every edge within 45 ps of the reference for the classes with the terms of the first version of this
                // data (60 ps for CLK_VDISTR_LVL1 and its 2026.2.0 terms, up to 57 ps off on xcvp1402); a coarse 130 ps
                // for the classes with new terms (single edges of the tracks of xcvp1902's edge tiles are up to about
                // 120 ps off at -1LP): their class bounds below are the check
                float tol = LIMITS.containsKey(device + " " + name) ? 130f : name.equals("CLK_VDISTR_LVL1") ? 60f : 45f;
                Assertions.assertEquals(reference, model, tol, device + " " + name + " " + grade + " corner " + c);
                s[c][0] += Math.abs(model - reference);
                s[c][1] += reference;
                s[c][2] += model - reference;
                s[c][3]++;
            }
        }
        for (Map.Entry<String, float[][]> e : sums.entrySet()) {
            Float bound = LIMITS.get(device + " " + e.getKey());
            float limit = bound != null ? bound / 100f : e.getKey().equals("CLK_VDISTR_LVL1") ? 0.25f : 0.20f;
            float absError = 0f;
            float reference = 0f;
            for (float[] s : e.getValue()) {
                absError += s[0];
                reference += s[1];
            }
            Assertions.assertTrue(absError / reference < limit,
                    device + " " + e.getKey() + " " + grade + " mean error " + absError / reference);
            if (!isHeldOut(device, e.getKey(), grade)) continue;
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                float[] s = e.getValue()[c];
                // On a device not used for a class's fit the model must not be biased: first level lines timed with
                // the values of xcvp1902's lines are 36 to 49 ps short on average on the xcvp1402 edges.
                // xcvp1402's CLK_GCLK_MUX multiplexers are those of a rebuffer tile kind (CLK_REBUF_VERT_GT_*) that only
                // this device has; the class is about 32 ps short on them at -1LP SLOW_MAX, and a class of their own
                // would be a key for one device, so this one class and device gets 35 ps
                float signedBound = device.equals("xcvp1402") && e.getKey().equals("CLK_GCLK_MUX") ? 35f : 30f;
                Assertions.assertEquals(0f, s[2] / s[3], signedBound,
                        device + " " + e.getKey() + " " + grade + " corner " + c + " mean signed error");
            }
        }
    }

    /**
     * The model's delay of a reference edge at a corner: the class delay of the driving node and the delay of the way
     * it is left (its tap terms, for a row of the direction edges with the signed tap Y, the entry end and the node's
     * length; its intoMux term if the driven node is a multiplexer).
     */
    private static float modelDelay(ClockDelayParams p, int cls, int c, Object[] e, boolean direction) {
        int[] f = new int[direction ? 9 : 8];
        for (int i = 0; i < f.length; i++) {
            f[i] = (Integer) e[i + 1];
        }
        float leave = direction ? p.getLeaveDelay(cls, c, f[5], f[6], f[8] == 1, f[0]) : p.getLeaveDelay(cls, c, f[5], f[6]);
        return p.getClassDelay(cls, c, f[0], f[1], f[2], f[3], f[4]) + leave + (f[7] == 1 ? p.getIntoMuxDelay(cls, c) : 0f);
    }

    /**
     * The eight cells of CLK_VDISTR_LVL21 on xcvp1552 (48 and 96 tile lines, entered low or high, left at tap 0 or at the
     * other end): the model within 5 ps of the mean reference delay of each cell at every corner of -2MP and -1LP.
     */
    @Test
    public void testLineCellsBetweenFirstTwoLevels() {
        String[] grades = {"2MP", "1LP"};
        for (int column = 0; column < grades.length; column++) {
            ClockDelayParams p = ClockData.get("versal_gen1", grades[column]).getParams();
            for (Object[] e : LVL21_CELLS_XCVP1552) {
                int cls = p.getClassIndex((String) e[0]);
                Assertions.assertTrue(cls >= 0);
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    float reference = (Float) e[10 + column * ClockDelayParams.NUM_CORNERS + c];
                    Assertions.assertEquals(reference, modelDelay(p, cls, c, e, true), 5f,
                            Arrays.toString(Arrays.copyOf(e, 10)) + " " + grades[column] + " corner " + c);
                }
            }
        }
    }

    /**
     * The terms of the tap direction and entry end may be negative (CLK_VDISTR_LVL21, CLK_VROUTE_GT; CLK_VROUTE_GT's
     * length term too), so the classes with them must still give every edge a positive delay: at every grade of the data
     * and every corner, the delay of a node of such a class and of the way it is left is positive for every length up to
     * 96 tiles, either entry end, either tap direction and every tap distance up to the length.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testDirectionTermsPositive() {
        Set<String> grades = new TreeSet<>(((Map<String, Object>) ClockData.getTree("versal_gen1")
                .getOrDefault("speedScalesByCorner", new TreeMap<>())).keySet());
        grades.add("2MP");
        grades.add("1LP");
        Set<String> classes = new TreeSet<>();
        for (String grade : grades) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            for (int k = 0; k < p.getClassNames().size(); k++) {
                if (!p.dependsOnDirection(k)) continue;
                classes.add(p.getClassNames().get(k));
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    float min = Float.MAX_VALUE;
                    for (int length = 0; length <= 96; length++) {
                        for (int dy = -length; dy <= length; dy++) {
                            for (boolean high : new boolean[]{false, true}) {
                                min = Math.min(min, p.getClassDelay(k, c, length, 0, 0, 0, 1)
                                        + p.getLeaveDelay(k, c, 0, dy, high, length));
                            }
                        }
                    }
                    Assertions.assertTrue(min > 0f, p.getClassNames().get(k) + " " + grade + " corner " + c + " " + min);
                }
            }
        }
        Assertions.assertEquals(new TreeSet<>(Arrays.asList("CLK_VDISTR_LVL21", "CLK_VROUTE_GT")), classes);
    }

    /**
     * The entering-edge cells of the multiplexer classes (clock v5): per line of the data, the cell of edges out of a
     * multiplexer it applies to on the device with the most such edges (at least 10) of the probe routes into every
     * multiplexer input track, at a grade of the line's group. Per cell: the device, the grade, the multiplexer class,
     * the class of the node driving the multiplexer, the direction of the edge into it, the class of the node it drives,
     * the number of edges, then per corner (SLOW_MAX, SLOW_MIN, FAST_MIN, FAST_MAX) the mean reference delay of the
     * cell's multiplexer edges, the line's term (ps, scaled with the route) and the mean model delay of the edges.
     */
    private static final class InEdgeCells {
        // (a class of its own: the rows would not fit in the static initializer of the test class)
        static final Object[][] ROWS = {
        {"xcvp1202", "2MP", "CLK_GCLK_MUX", "CLK_GCLK_MUX", "loc", "CLK_GCLK_MUX", 263, 35.252f, 28.793f, 19.833f, 25.204f, -17.831f, -13.304f, -7.265f, -10.671f, 35.299f, 28.793f, 19.833f, 25.233f},
        {"xcvp1202", "2MP", "CLK_GCLK_MUX", "CLK_GCLK_MUX", "loc", "CLK_VDISTR_SHARED", 73, 48.695f, 38.639f, 26.405f, 34.155f, 12.360f, 8.819f, 6.173f, 8.064f, 47.357f, 37.020f, 25.688f, 33.276f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_SSIT_GT", "dn", "CLK_GCLK_MUX", 33, 66.104f, 49.672f, 30.420f, 43.797f, 12.865f, 7.009f, 2.933f, 7.568f, 65.951f, 49.075f, 30.021f, 43.450f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_XCVP1902", "dn", "CLK_VDISTR", 24, 78.500f, 64.000f, 40.000f, 52.000f, 43.503f, 33.012f, 19.024f, 26.788f, 78.500f, 61.213f, 38.539f, 52.000f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1", "loc", "CLK_VDISTR", 123, 57.274f, 44.334f, 29.372f, 39.047f, 11.423f, 7.607f, 5.197f, 7.264f, 46.391f, 35.788f, 24.707f, 32.463f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_SSIT_GT", "up", "CLK_GCLK_MUX", 56, 65.752f, 49.292f, 30.219f, 43.180f, 12.624f, 7.173f, 3.118f, 7.295f, 65.711f, 49.239f, 30.206f, 43.177f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "dn", "CLK_GCLK_MUX", 106, 72.314f, 54.751f, 34.031f, 48.276f, 17.062f, 11.021f, 5.589f, 10.736f, 70.149f, 53.087f, 32.677f, 46.618f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_GCLK_MUX", 100, 60.462f, 47.948f, 30.036f, 39.637f, 7.606f, 6.114f, 3.125f, 3.962f, 60.693f, 48.180f, 30.213f, 39.844f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL1", 174, 60.318f, 45.738f, 30.089f, 40.289f, 10.581f, 6.955f, 5.061f, 6.886f, 45.549f, 35.136f, 24.572f, 32.085f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL2", 144, 53.643f, 40.852f, 26.627f, 35.823f, 6.808f, 3.736f, 2.763f, 4.200f, 41.776f, 31.917f, 22.273f, 29.398f},
        {"xcvp1552", "2MP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "up", "CLK_GCLK_MUX", 79, 68.415f, 52.075f, 31.972f, 45.451f, 14.837f, 9.626f, 4.610f, 9.226f, 67.967f, 51.723f, 31.708f, 45.130f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21_GT", "dn", "CLK_GCLK_MUX", 37, 68.400f, 52.355f, 32.000f, 45.324f, 8.815f, 7.542f, 4.437f, 5.926f, 61.902f, 49.608f, 31.525f, 41.808f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21_GT", "loc", "CLK_GCLK_MUX", 62, 66.847f, 51.942f, 32.762f, 44.023f, 5.657f, 4.284f, 2.262f, 3.393f, 58.744f, 46.349f, 29.350f, 39.275f},
        {"xcvp1202", "2MP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21", "up", "CLK_GCLK_MUX", 46, 60.423f, 47.447f, 30.742f, 40.863f, 5.756f, 4.023f, 3.060f, 4.062f, 58.886f, 46.120f, 30.158f, 39.966f},
        {"xcvp1202", "2MP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL3", "loc", "CLK_GCLK_MUX", 97, 73.000f, 57.177f, 37.707f, 49.469f, 19.870f, 15.080f, 10.556f, 13.565f, 73.000f, 57.177f, 37.654f, 49.469f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "dn", "CLK_GCLK_MUX", 420, 75.760f, 54.787f, 34.382f, 50.594f, 16.369f, 9.407f, 5.173f, 10.283f, 69.456f, 51.473f, 32.261f, 46.165f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "dn", "CLK_VDISTR", 24, 83.270f, 59.690f, 37.570f, 55.320f, 39.912f, 31.487f, 18.051f, 24.356f, 74.880f, 59.668f, 37.561f, 49.555f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "loc", "CLK_VDISTR", 48, 60.620f, 45.350f, 29.890f, 41.565f, 13.093f, 8.053f, 5.331f, 9.321f, 48.061f, 36.233f, 24.841f, 34.519f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "loc", "CLK_VDISTR_LVL1", 99, 66.160f, 49.308f, 31.897f, 43.903f, 9.815f, 5.345f, 4.422f, 6.033f, 44.783f, 33.526f, 23.932f, 31.232f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "up", "CLK_VDISTR", 126, 67.619f, 58.619f, 37.000f, 44.619f, 12.113f, 7.059f, 5.275f, 8.308f, 47.110f, 35.260f, 24.790f, 33.520f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "up", "CLK_VDISTR_LVL1", 144, 64.233f, 47.637f, 30.883f, 43.293f, 11.004f, 6.154f, 4.372f, 7.202f, 45.972f, 34.335f, 23.882f, 32.401f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_ENC", "CLK_BUFG", "loc", "CLK_HROUTE", 1138, 107.000f, 98.000f, 67.000f, 73.000f, -27.020f, -10.560f, -8.810f, -24.960f, 113.180f, 100.000f, 67.000f, 77.140f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_ENC", "CLK_HROUTE", "loc", "CLK_VROUTE", 1402, 104.416f, 95.933f, 65.949f, 71.380f, -35.018f, -14.627f, -9.861f, -29.863f, 105.182f, 95.933f, 65.949f, 72.237f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_ENC", "CLK_VROUTE_GT", "loc", "CLK_HROUTE", 68, 122.441f, 111.000f, 76.000f, 83.441f, -17.759f, 0.000f, 0.000f, -18.659f, 122.441f, 110.560f, 75.810f, 83.441f},
        {"xcv80", "2MHP", "CLK_GCLK_MUX_GT", "CLK_BUFG", "loc", "CLK_VROUTE_GT", 276, 45.070f, 31.660f, 22.360f, 31.040f, -9.718f, -8.266f, -3.624f, -6.376f, 45.051f, 34.974f, 23.992f, 31.031f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL1", "up", "CLK_VDISTR", 126, 83.992f, 70.992f, 43.992f, 55.992f, 7.254f, 6.100f, 3.530f, 4.864f, 83.324f, 68.000f, 42.000f, 55.324f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL1_XCVP1902", "dn", "CLK_VDISTR", 273, 84.000f, 68.000f, 42.000f, 56.000f, 7.254f, 6.100f, 3.530f, 4.864f, 83.324f, 68.000f, 42.000f, 55.324f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "dn", "CLK_VDISTR_LVL1_XCVP1902", 270, 85.141f, 68.356f, 41.785f, 56.356f, 8.348f, 6.456f, 3.315f, 5.152f, 84.418f, 68.356f, 41.785f, 55.612f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL2", 145, 61.131f, 53.131f, 33.000f, 39.566f, -12.583f, -8.626f, -5.470f, -8.973f, 63.487f, 53.274f, 33.000f, 41.487f},
        {"xcvp1402", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "up", "CLK_VDISTR_LVL1", 195, 44.877f, 38.000f, 26.000f, 31.000f, -31.193f, -23.900f, -12.470f, -19.460f, 44.877f, 38.000f, 26.000f, 31.000f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VROUTE", "loc", "CLK_VDISTR", 96, 63.375f, 51.375f, 33.188f, 43.188f, -10.278f, -8.492f, -4.073f, -5.860f, 65.792f, 53.408f, 34.397f, 44.600f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VROUTE", "loc", "CLK_VDISTR_LVL1_XCVP1902", 50, 70.540f, 58.540f, 37.180f, 46.360f, -5.084f, -3.023f, -1.210f, -3.830f, 70.986f, 58.877f, 37.260f, 46.630f},
        {"xcvp1902", "2MP", "CLK_GCLK_MUX_VNOC", "CLK_VROUTE", "loc", "CLK_VDISTR_LVL2", 93, 66.161f, 55.161f, 34.161f, 44.000f, -10.371f, -7.172f, -4.489f, -6.780f, 65.699f, 54.728f, 33.981f, 43.680f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_GCLK_MUX", "loc", "CLK_GCLK_MUX", 263, 36.237f, 29.798f, 19.833f, 25.204f, -20.863f, -15.249f, -7.270f, -10.670f, 36.275f, 29.799f, 19.833f, 25.235f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_GCLK_MUX", "loc", "CLK_VDISTR_SHARED", 73, 50.057f, 39.981f, 26.405f, 34.155f, 13.179f, 8.940f, 6.068f, 8.175f, 49.731f, 38.181f, 25.588f, 33.388f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_SSIT_GT", "dn", "CLK_GCLK_MUX", 32, 71.900f, 53.435f, 30.128f, 43.729f, 14.638f, 7.815f, 2.930f, 7.574f, 71.776f, 52.863f, 30.033f, 43.478f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_XCVP1902", "dn", "CLK_VDISTR", 24, 85.000f, 68.500f, 40.000f, 52.000f, 48.447f, 35.669f, 19.009f, 26.787f, 85.000f, 64.910f, 38.529f, 52.000f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1", "loc", "CLK_VDISTR", 123, 61.119f, 46.859f, 29.372f, 39.047f, 11.435f, 8.003f, 5.195f, 7.270f, 47.988f, 37.244f, 24.715f, 32.483f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL1_XCVP1902", "up", "CLK_GCLK_MUX", 48, 71.500f, 58.000f, 33.750f, 44.500f, 14.362f, 8.232f, 3.103f, 7.297f, 71.500f, 53.280f, 30.206f, 43.202f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "dn", "CLK_GCLK_MUX", 67, 79.887f, 59.476f, 34.460f, 49.176f, 19.412f, 12.239f, 5.587f, 10.744f, 76.550f, 57.287f, 32.691f, 46.649f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_GCLK_MUX", 92, 70.923f, 54.360f, 30.749f, 41.814f, 10.326f, 7.699f, 3.298f, 4.172f, 67.464f, 52.747f, 30.402f, 40.076f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL1", 174, 64.646f, 48.585f, 30.089f, 40.289f, 10.588f, 6.882f, 5.059f, 6.890f, 47.140f, 36.123f, 24.580f, 32.103f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL2", 144, 57.603f, 43.777f, 26.627f, 35.823f, 6.277f, 4.124f, 2.760f, 4.201f, 42.830f, 33.365f, 22.280f, 29.415f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL2", "up", "CLK_GCLK_MUX", 79, 75.225f, 56.424f, 31.972f, 45.451f, 18.087f, 11.376f, 4.605f, 9.547f, 75.225f, 56.424f, 31.708f, 45.452f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21_GT", "dn", "CLK_GCLK_MUX", 17, 71.572f, 53.882f, 31.061f, 43.941f, 9.539f, 8.204f, 3.958f, 5.931f, 66.678f, 53.252f, 31.061f, 41.836f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21", "loc", "CLK_GCLK_MUX", 48, 63.489f, 49.271f, 29.362f, 39.300f, 6.351f, 4.222f, 2.259f, 3.396f, 63.489f, 49.270f, 29.362f, 39.300f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL21", "up", "CLK_GCLK_MUX", 46, 64.097f, 49.890f, 30.742f, 40.863f, 5.573f, 3.654f, 3.056f, 4.062f, 62.711f, 48.701f, 30.159f, 39.966f},
        {"xcvp1202", "1LP", "CLK_GCLK_MUX", "CLK_VDISTR_LVL3", "loc", "CLK_GCLK_MUX", 97, 78.718f, 61.212f, 37.707f, 49.469f, 21.580f, 16.164f, 10.455f, 13.565f, 78.719f, 61.212f, 37.558f, 49.469f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "dn", "CLK_GCLK_MUX", 418, 82.438f, 58.881f, 34.312f, 50.474f, 18.482f, 10.422f, 5.172f, 10.291f, 75.620f, 55.470f, 32.275f, 46.196f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "dn", "CLK_VDISTR", 24, 89.900f, 64.150f, 37.570f, 55.320f, 44.506f, 34.909f, 18.049f, 24.375f, 81.058f, 64.149f, 37.570f, 49.588f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "loc", "CLK_VDISTR", 48, 64.995f, 48.070f, 29.890f, 41.565f, 13.687f, 8.859f, 5.329f, 9.327f, 50.240f, 38.100f, 24.850f, 34.541f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "loc", "CLK_VDISTR_LVL1", 99, 72.524f, 52.629f, 31.897f, 43.903f, 10.397f, 5.249f, 4.420f, 6.037f, 46.950f, 34.490f, 23.940f, 31.250f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "up", "CLK_VDISTR", 126, 73.619f, 63.619f, 37.000f, 44.619f, 12.717f, 7.869f, 5.270f, 8.307f, 49.270f, 37.110f, 24.790f, 33.520f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX", "CLK_VROUTE_GT", "up", "CLK_VDISTR_LVL1", 144, 69.753f, 50.640f, 30.883f, 43.293f, 10.517f, 6.069f, 4.370f, 7.207f, 47.070f, 35.310f, 23.890f, 32.420f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_ENC", "CLK_BUFG", "loc", "CLK_HROUTE", 1138, 112.000f, 102.000f, 67.000f, 73.000f, -27.300f, -9.830f, -8.800f, -24.960f, 117.780f, 104.000f, 67.000f, 77.140f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_ENC", "CLK_HROUTE", "loc", "CLK_VROUTE", 1402, 108.416f, 99.495f, 65.949f, 71.380f, -35.901f, -14.335f, -9.851f, -29.863f, 109.179f, 99.495f, 65.949f, 72.237f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_ENC", "CLK_VROUTE_GT", "loc", "CLK_HROUTE", 68, 128.441f, 117.441f, 76.000f, 83.441f, -16.639f, 2.170f, 0.000f, -18.659f, 128.441f, 116.000f, 75.800f, 83.441f},
        {"xcvp1552", "1LP", "CLK_GCLK_MUX_GT", "CLK_BUFG", "loc", "CLK_VROUTE_GT", 214, 46.170f, 32.560f, 22.360f, 31.040f, -12.651f, -9.327f, -3.632f, -6.392f, 46.170f, 36.000f, 24.000f, 31.040f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL1", "up", "CLK_VDISTR", 126, 90.992f, 75.992f, 43.992f, 55.992f, 7.723f, 6.140f, 3.530f, 4.864f, 90.203f, 73.000f, 42.000f, 55.324f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL1_XCVP1902", "dn", "CLK_VDISTR", 273, 91.000f, 73.000f, 42.000f, 56.000f, 7.723f, 6.140f, 3.530f, 4.864f, 90.203f, 73.000f, 42.000f, 55.324f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "dn", "CLK_VDISTR_LVL1_XCVP1902", 270, 92.141f, 74.141f, 41.785f, 56.356f, 8.938f, 7.280f, 3.315f, 5.152f, 91.418f, 74.140f, 41.785f, 55.612f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "loc", "CLK_VDISTR_LVL2", 145, 68.131f, 59.048f, 33.000f, 39.566f, -12.205f, -7.812f, -5.470f, -8.973f, 70.275f, 59.048f, 33.000f, 41.487f},
        {"xcvp1402", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VDISTR_LVL2", "up", "CLK_VDISTR_LVL1", 195, 46.000f, 39.000f, 26.000f, 31.000f, -36.480f, -27.859f, -12.471f, -19.460f, 46.000f, 39.001f, 25.999f, 31.000f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VROUTE", "loc", "CLK_VDISTR", 96, 66.365f, 53.969f, 33.188f, 43.188f, -13.163f, -10.443f, -4.073f, -5.860f, 69.317f, 56.417f, 34.397f, 44.600f},
        {"xcvp1902", "1LP", "CLK_GCLK_MUX_VNOC", "CLK_VROUTE", "loc", "CLK_VDISTR_LVL2", 93, 72.323f, 59.323f, 34.161f, 44.000f, -10.713f, -7.996f, -4.489f, -6.780f, 71.767f, 58.864f, 33.981f, 43.680f},
        };
    }

    private static int direction(String dir) {
        return dir.equals("up") ? ClockDelayParams.IN_EDGE_UP : dir.equals("dn") ? ClockDelayParams.IN_EDGE_DN
                : ClockDelayParams.IN_EDGE_LOC;
    }

    /**
     * The model of an edge out of a multiplexer node: its class delay, its intoMux term if the node it drives is a
     * multiplexer, and its entering-edge term for the class of its driver, the direction of the edge into it and the
     * class of the node it drives.
     */
    private static float muxEdgeDelay(ClockDelayParams p, int mux, int c, int driver, int dir, int driven) {
        return p.getClassDelay(mux, c, 0, 0, 0, 0, 1) + (p.isMuxClass(driven) ? p.getIntoMuxDelay(mux, c) : 0f)
                + p.getInEdgeDelay(mux, c, driver, dir, driven);
    }

    /**
     * The entering-edge cells: the term of each cell is its line's value scaled with the grade's route (to 0.001 ps),
     * the model of the cell's edges is that of the cell's mean, and it is within the reference test's bounds of the
     * cell's mean reference delay: each cell within the edge tolerance of its class, and the mean error of the cells of
     * a class and device under the class's bound.
     */
    @Test
    public void testEnteringEdgeCells() {
        // device class grade -> {sum |error|, sum reference}
        Map<String, float[]> sums = new LinkedHashMap<>();
        for (Object[] e : InEdgeCells.ROWS) {
            String device = (String) e[0];
            String grade = (String) e[1];
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int mux = p.getClassIndex((String) e[2]);
            int driver = p.getClassIndex((String) e[3]);
            int driven = p.getClassIndex((String) e[5]);
            Assertions.assertTrue(mux >= 0 && driver >= 0 && driven >= 0, Arrays.toString(Arrays.copyOf(e, 6)));
            Assertions.assertTrue(p.dependsOnInEdge(mux), (String) e[2]);
            String what = Arrays.toString(Arrays.copyOf(e, 6));
            float[] s = sums.computeIfAbsent(device + " " + e[2] + " " + grade, (k) -> new float[2]);
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                float reference = (Float) e[7 + c];
                float term = (Float) e[11 + c];
                float cellModel = (Float) e[15 + c];
                Assertions.assertEquals(term, p.getInEdgeDelay(mux, c, driver, direction((String) e[4]), driven),
                        1.1e-3f, what + " term, corner " + c);
                float model = muxEdgeDelay(p, mux, c, driver, direction((String) e[4]), driven);
                Assertions.assertEquals(cellModel, model, 0.01f, what + " model, corner " + c);
                float tol = LIMITS.containsKey(device + " " + e[2]) ? 130f : 45f;
                Assertions.assertEquals(reference, model, tol, what + " corner " + c);
                s[0] += Math.abs(model - reference);
                s[1] += reference;
            }
        }
        for (Map.Entry<String, float[]> e : sums.entrySet()) {
            String[] k = e.getKey().split(" ");
            Float bound = LIMITS.get(k[0] + " " + k[1]);
            float limit = bound != null ? bound / 100f : 0.20f;
            float error = e.getValue()[0] / e.getValue()[1];
            System.out.println("TestVersalVerticalClockDistribution entering-edge cells " + e.getKey() + " mean error "
                    + error + " (bound " + limit + ")");
            Assertions.assertTrue(error < limit, e.getKey() + " mean error " + error);
        }
    }

    /**
     * Grade groups of the entering-edge lines: a grade with a group (-1LP) takes the group's lines only (a cell with a
     * reference line and no -1LP line has no term at -1LP), the reference grade and the grades without a group (-2MHP)
     * the reference lines, each scaled with the grade's route.
     */
    @Test
    public void testEnteringEdgeGradeGroups() {
        String vnoc = "CLK_GCLK_MUX_VNOC";
        // {driver, dir, driven, reference line SM SN FN FM, -1LP line SM SN FN FM (NaN: none)}
        Object[][] lines = {
            {"CLK_VROUTE", "loc", "CLK_VDISTR_LVL1", -5.084f, -3.023f, -1.210f, -3.830f, Float.NaN, Float.NaN, Float.NaN,
                Float.NaN},
            {"CLK_VDISTR_LVL2", "up", "CLK_VDISTR_LVL1", -31.193f, -23.900f, -12.470f, -19.460f, -32.226f, -24.828f,
                -11.501f, -18.291f},
        };
        for (String grade : new String[]{"2MP", "2MHP", "1LP"}) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int mux = p.getClassIndex(vnoc);
            for (Object[] l : lines) {
                int driver = p.getClassIndex((String) l[0]);
                int driven = p.getClassIndex((String) l[2]);
                Assertions.assertTrue(driver >= 0 && driven >= 0);
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    float line = (Float) l[(grade.equals("1LP") ? 7 : 3) + c];
                    float expected = Float.isNaN(line) ? 0f : line * p.getRouteScale(c);
                    Assertions.assertEquals(expected, p.getInEdgeDelay(mux, c, driver, direction((String) l[1]), driven),
                            1e-3f, grade + " " + Arrays.toString(Arrays.copyOf(l, 3)) + " corner " + c);
                }
            }
        }
    }

    /**
     * The entering-edge terms may be negative, so an edge out of a multiplexer must still have a positive delay for
     * every class of the node driving it, direction and class of the node it drives, at every grade of the data and
     * every corner; at -2MP SLOW_MAX the smallest such delay of each multiplexer class is that of its probe edges.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testEnteringEdgeTermsPositive() {
        Set<String> grades = new TreeSet<>(((Map<String, Object>) ClockData.getTree("versal_gen1")
                .getOrDefault("speedScalesByCorner", new TreeMap<>())).keySet());
        grades.add("2MP");
        grades.add("1LP");
        Map<String, Float> smallest2mp = new HashMap<>();
        smallest2mp.put("CLK_GCLK_MUX", 35.0f);
        smallest2mp.put("CLK_GCLK_MUX_VNOC", 44.9f);
        smallest2mp.put("CLK_GCLK_MUX_ENC", 105.2f);
        smallest2mp.put("CLK_GCLK_MUX_GT", 45.1f);
        Set<String> classes = new TreeSet<>();
        for (String grade : grades) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int n = p.getClassNames().size();
            for (int k = 0; k < n; k++) {
                if (!p.dependsOnInEdge(k)) continue;
                String name = p.getClassNames().get(k);
                classes.add(name);
                Assertions.assertTrue(p.isMuxClass(k), name);
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    float min = Float.MAX_VALUE;
                    for (int driver = 0; driver < n; driver++) {
                        for (int dir = -1; dir <= 1; dir++) {
                            for (int driven = 0; driven < n; driven++) {
                                min = Math.min(min, muxEdgeDelay(p, k, c, driver, dir, driven));
                            }
                        }
                    }
                    Assertions.assertTrue(min > 0f, name + " " + grade + " corner " + c + " " + min);
                    if (grade.equals("2MP") && c == 0) {
                        System.out.println("TestVersalVerticalClockDistribution smallest edge out of " + name
                                + " at -2MP SLOW_MAX " + min);
                        Assertions.assertEquals(smallest2mp.get(name), min, 0.05f, name);
                    }
                }
            }
        }
        Assertions.assertEquals(smallest2mp.keySet(), classes);
    }

    @Test
    public void testMultiplexerClassesByWireAndTileType() {
        ClockNodeClassifier cl = ClockData.get("versal_gen1", "2MP").getClassifier();
        String mux = "CLK_CMT_MUX_4TO1_0_CLK_OUT";
        Assertions.assertEquals("CLK_GCLK_MUX_VNOC", cl.classify(IntentCode.NODE_GLOBAL_GCLK, mux, "CLK_REBUF_VERT_VNOC_BAO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX_GT", cl.classify(IntentCode.NODE_GLOBAL_GCLK, mux, "CLK_GT_SSIT_HSR_BOO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX", cl.classify(IntentCode.NODE_GLOBAL_GCLK, mux, "CLKE2_REBUF_VERT_EDGE_AOO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX", cl.classify(IntentCode.NODE_GLOBAL_GCLK, mux, "CLK_REBUF_VERT_SSIT_MB_BAO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX", cl.classify(IntentCode.NODE_GLOBAL_GCLK, mux, "CLK_REBUF_VERT_GT_AOA_TILE_MY"));
        Assertions.assertEquals("CLK_GCLK_MUX_ENC",
                cl.classify(IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_2_ENC_1_CLK_OUT", "CLK_REBUF_BUFGS_HSR_CORE"));
        Assertions.assertEquals("CLK_GCLK_MUX_ENC",
                cl.classify(IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_2_ENC_1_CLK_OUT", "CLK_REBUF_VERT_VNOC_BAO_TILE"));
        Assertions.assertEquals("CLK_GCLK_MUX_ENC",
                cl.classify(IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_2_ENC_1_CLK_OUT", "CLK_GT_SSIT_HSR_BOO_TILE"));
        // The split holds for the GCLK intent only
        Assertions.assertEquals("CLK_BUFG_MUX", cl.classify(IntentCode.NODE_GLOBAL_BUFG, "CLK_CMT_MUX_16_ENC_1_CLK_OUT", "X"));
        Assertions.assertEquals("CLK_BUFG_MUX", cl.classify(IntentCode.NODE_GLOBAL_BUFG, mux, "CLK_GT_SSIT_HSR_BOO_TILE"));
    }

    @Test
    public void testTrackAndLineClassesByTileType() {
        ClockNodeClassifier cl = ClockData.get("versal_gen1", "2MP").getClassifier();
        IntentCode vroute = IntentCode.NODE_GLOBAL_VROUTE;
        String track = "IF_WRAP_CLK_V_BOT_CLK_VROUTE_3";
        for (String tile : new String[]{"CLK_REBUF_VERT_GT_AOA_TILE_MY", "CLK_REBUF_VERT_GT_SSIT_HSR_CBO_TILE",
            "CLKE2_REBUF_VERT_EDGE_AOO_TILE"}) {
            Assertions.assertEquals("CLK_VROUTE_GT", cl.classify(vroute, track, tile), tile);
        }
        for (String tile : new String[]{"CLK_REBUF_VERT_VNOC_BAO_TILE", "CLK_REBUF_VERT_SSIT_MT_ACO_TILE", "CLK_GT_SSIT_HSR_BOO_TILE"}) {
            Assertions.assertEquals("CLK_VROUTE", cl.classify(vroute, track, tile), tile);
        }
        Assertions.assertEquals("CLK_VROUTE", cl.classify(vroute, track));
        // The lines between the first two levels in the GT clock rebuffer tiles have a class of their own
        IntentCode lvl21 = IntentCode.NODE_GLOBAL_VDISTR_LVL21;
        String line21 = "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV21_3";
        for (String tile : new String[]{"CLK_REBUF_VERT_GT_AOA_TILE_MY", "CLK_REBUF_VERT_GT_SSIT_HSR_CBO_TILE"}) {
            Assertions.assertEquals("CLK_VDISTR_LVL21_GT", cl.classify(lvl21, line21, tile), tile);
        }
        for (String tile : new String[]{"CLK_REBUF_VERT_VNOC_BAO_TILE", "CLK_REBUF_VERT_SSIT_MT_ACO_TILE",
            "CLKE2_REBUF_VERT_EDGE_AOO_TILE", "CLK_GT_SSIT_HSR_BOO_TILE"}) {
            Assertions.assertEquals("CLK_VDISTR_LVL21", cl.classify(lvl21, line21, tile), tile);
        }
        // The third level lines have a class with terms at every grade
        Assertions.assertEquals("CLK_VDISTR_LVL3", cl.classify(IntentCode.NODE_GLOBAL_VDISTR_LVL3, "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV3_3"));
        for (String grade : new String[]{"2MP", "1LP", "2MHP"}) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            int k = p.getClassIndex("CLK_VDISTR_LVL3");
            Assertions.assertTrue(k >= 0);
            for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                Assertions.assertTrue(p.getClassTerm(k, c, ClockData.Term.BASE) > 0, grade);
                Assertions.assertTrue(p.getClassTerm(k, c, ClockData.Term.TAP_Y) > 0, grade);
            }
        }
    }

    @Test
    public void testFirstLevelLineClassesByTileTypeAndDevice() {
        ClockNodeClassifier cl = ClockData.get("versal_gen1", "2MP").getClassifier();
        IntentCode lvl1 = IntentCode.NODE_GLOBAL_VDISTR_LVL1;
        String line = "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV1_3";
        String[] tiles = {"CLK_REBUF_VERT_VNOC_BAO_TILE", "CLK_REBUF_VERT_GT_AOA_TILE_MY", "CLK_REBUF_VERT_SSIT_MT_ACO_TILE",
            "CLK_REBUF_VERT_GT_SSIT_HSR_CBO_TILE"};
        // Every first level line of xcvp1902 is a class of its own
        for (String tile : tiles) {
            Assertions.assertEquals("CLK_VDISTR_LVL1_XCVP1902", cl.classify(lvl1, line, tile, "xcvp1902"), tile);
        }
        // Other devices: lines in GT SSIT clock rebuffer tiles are CLK_VDISTR_LVL1_SSIT_GT (their rule comes before that of
        // the SSIT tiles, whose tile type pattern they match too), lines in the other SSIT clock rebuffer tiles (two 2:1
        // multiplexers on the line) CLK_VDISTR_LVL1_SSIT, the others CLK_VDISTR_LVL1
        for (String device : new String[]{"xcvp1402", "xcvp1552", "xcvp1202", "xcvp1052", "xcvc1902", "xcv80", null}) {
            Assertions.assertEquals("CLK_VDISTR_LVL1", cl.classify(lvl1, line, tiles[0], device));
            Assertions.assertEquals("CLK_VDISTR_LVL1", cl.classify(lvl1, line, tiles[1], device));
            Assertions.assertEquals("CLK_VDISTR_LVL1_SSIT", cl.classify(lvl1, line, tiles[2], device));
            Assertions.assertEquals("CLK_VDISTR_LVL1_SSIT_GT", cl.classify(lvl1, line, tiles[3], device));
        }
        // Nodes other than the first level lines classify on every device as without a device
        Object[][] samples = {
            {IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_4TO1_0_CLK_OUT"},
            {IntentCode.NODE_GLOBAL_GCLK, "CLK_CMT_MUX_2_ENC_1_CLK_OUT"},
            {IntentCode.NODE_GLOBAL_VDISTR_LVL2, "IF_WRAP_CLK_V_BOT_CLK_VDISTR_LEV2_3"},
            {IntentCode.NODE_GLOBAL_VDISTR, "IF_WRAP_CLK_V_BOT_CLK_VDISTR_3"},
            {IntentCode.NODE_GLOBAL_VROUTE, "IF_WRAP_CLK_V_BOT_CLK_VROUTE_3"},
            {IntentCode.NODE_GLOBAL_HDISTR, "CLK_HDISTR_3"},
            {IntentCode.NODE_GLOBAL_LEAF, "BUFDIV_LEAF_O_PIN"},
            {IntentCode.NODE_IMUX, "IMUX_B_0"},
        };
        for (Object[] s : samples) {
            for (String tile : tiles) {
                String before = cl.classify((IntentCode) s[0], (String) s[1], tile);
                for (String device : new String[]{"xcvp1902", "xcvp1402", "xcvp1552", null}) {
                    Assertions.assertEquals(before, cl.classify((IntentCode) s[0], (String) s[1], tile, device));
                }
            }
        }
    }

    /**
     * The intoMux term may be negative (CLK_VDISTR), so every class that has it must still give every edge a positive
     * delay: at every grade of the data and every corner, the base term plus intoMux is positive and the class's
     * other terms are not negative, so that no feature value can make an edge's class delay negative.
     */
    @Test
    @SuppressWarnings("unchecked")
    public void testEdgesIntoMultiplexersPositive() {
        Set<String> grades = new TreeSet<>(((Map<String, Object>) ClockData.getTree("versal_gen1")
                .getOrDefault("speedScalesByCorner", new TreeMap<>())).keySet());
        grades.add("2MP");
        grades.add("1LP");
        int checked = 0;
        for (String grade : grades) {
            ClockDelayParams p = ClockData.get("versal_gen1", grade).getParams();
            for (int k = 0; k < p.getClassNames().size(); k++) {
                if (!p.dependsOnIntoMux(k)) continue;
                for (int c = 0; c < ClockDelayParams.NUM_CORNERS; c++) {
                    String what = p.getClassNames().get(k) + " " + grade + " corner " + c;
                    float intoMux = p.getClassTerm(k, c, ClockData.Term.INTO_MUX);
                    Assertions.assertTrue(p.getClassTerm(k, c, ClockData.Term.BASE) + Math.min(0f, intoMux) > 0f, what);
                    for (ClockData.Term t : ClockData.Term.values()) {
                        if (t != ClockData.Term.INTO_MUX) {
                            Assertions.assertTrue(p.getClassTerm(k, c, t) >= 0f, what + " " + t);
                        }
                    }
                    Assertions.assertTrue(p.getRouteScale(c) > 0f, what);
                    checked++;
                }
            }
        }
        // CLK_GCLK_MUX and CLK_VDISTR at -2MP and -1LP at least
        Assertions.assertTrue(checked >= 2 * 2 * ClockDelayParams.NUM_CORNERS);
    }

    private static final Pattern GT_MUX_TILE = Pattern.compile("^CLK_GT_");
    private static final Pattern GT_TRACK_TILE = Pattern.compile("REBUF_VERT_(GT|EDGE)");
    private static final Pattern GT_LINE_TILE = Pattern.compile("^CLK_REBUF_VERT_GT_");
    private static final Pattern GT_SSIT_LINE_TILE = Pattern.compile("^CLK_REBUF_VERT_GT_SSIT");

    /**
     * The new classes on the nodes of the devices: the vertical routing tracks of the GT and edge clock rebuffer tiles
     * are CLK_VROUTE_GT, the others CLK_VROUTE; the multiplexers of the GT column clock tiles (xcvp1902 has none) are
     * CLK_GCLK_MUX_GT, and none of them is left in CLK_GCLK_MUX, while those of the rebuffer tiles are; every third
     * level line has the class CLK_VDISTR_LVL3. Every edge out of a node of a class with the intoMux term (into a
     * multiplexer or not) has a positive delay at every grade and corner.
     */
    @ParameterizedTest
    @CsvSource({
            "xcvp1552,true,true,true",
            "xcvp1202,true,true,true",
            "xcvp1402,true,false,false",
            "xcvp1902,false,false,false",
            "xcv80,true,true,true"
    })
    @SuppressWarnings("unchecked")
    public void testClassesOnDeviceNodes(String deviceName, boolean hasGtMux, boolean hasLevel3, boolean hasGtLines) {
        Device device = Device.getDevice(deviceName);
        Set<String> grades = new TreeSet<>(((Map<String, Object>) ClockData.getTree("versal_gen1")
                .getOrDefault("speedScalesByCorner", new TreeMap<>())).keySet());
        grades.add("2MP");
        grades.add("1LP");
        List<ClockNodeDelayModel> models = new ArrayList<>();
        for (String grade : grades) {
            models.add(ClockData.get("versal_gen1", grade).createNodeDelayModel());
        }
        ClockNodeDelayModel model = models.get(0);
        ClockDelayParams p = model.getParams();
        Set<IntentCode> intents = new TreeSet<>(Arrays.asList(IntentCode.NODE_GLOBAL_GCLK, IntentCode.NODE_GLOBAL_VROUTE,
                IntentCode.NODE_GLOBAL_VDISTR, IntentCode.NODE_GLOBAL_VDISTR_LVL3, IntentCode.NODE_GLOBAL_VDISTR_LVL21,
                IntentCode.NODE_GLOBAL_VDISTR_LVL1));
        // The tile types with a wire of these intents
        Map<TileTypeEnum, Boolean> scan = new HashMap<>();
        Map<String, Integer> count = new TreeMap<>();
        float[] own = new float[ClockDelayParams.NUM_CORNERS];
        float[] leave = new float[ClockDelayParams.NUM_CORNERS];
        int edges = 0;
        for (Tile tile : device.getAllTiles()) {
            Boolean s = scan.get(tile.getTileTypeEnum());
            if (s == null) {
                s = false;
                for (int w = 0; w < tile.getWireCount() && !s; w++) {
                    s = intents.contains(tile.getWireIntentCode(w));
                }
                scan.put(tile.getTileTypeEnum(), s);
            }
            if (!s) continue;
            String type = tile.getTileTypeEnum().name();
            for (int w = 0; w < tile.getWireCount(); w++) {
                IntentCode ic = tile.getWireIntentCode(w);
                if (!intents.contains(ic)) continue;
                Node node = Node.getNode(tile, w);
                if (node == null || !node.getTile().equals(tile) || node.getWireIndex() != w) continue;
                int k = model.getClassIndex(node);
                String name = k >= 0 ? p.getClassNames().get(k) : "none";
                count.merge(name, 1, Integer::sum);
                if (GT_MUX_TILE.matcher(type).find()) {
                    count.merge(name + " in CLK_GT_", 1, Integer::sum);
                }
                if (name.equals("CLK_VROUTE") || name.equals("CLK_VROUTE_GT")) {
                    // (other tracks are those of the rules before, e.g. multiplexer outputs, as before)
                    Assertions.assertEquals(GT_TRACK_TILE.matcher(type).find() ? "CLK_VROUTE_GT" : "CLK_VROUTE", name, type);
                } else if (ic == IntentCode.NODE_GLOBAL_VDISTR_LVL3 && node.getWireName().contains("VDISTR_LEV")) {
                    Assertions.assertEquals("CLK_VDISTR_LVL3", name, type + " " + node.getWireName());
                } else if (name.equals("CLK_GCLK_MUX_GT")) {
                    Assertions.assertTrue(GT_MUX_TILE.matcher(type).find(), type);
                } else if (name.equals("CLK_GCLK_MUX")) {
                    Assertions.assertFalse(GT_MUX_TILE.matcher(type).find(), type + " " + node.getWireName());
                } else if (ic == IntentCode.NODE_GLOBAL_VDISTR_LVL21 && name.startsWith("CLK_VDISTR_LVL21")) {
                    // The lines between the first two levels in the GT clock rebuffer tiles, and no other
                    Assertions.assertEquals(GT_LINE_TILE.matcher(type).find() ? "CLK_VDISTR_LVL21_GT" : "CLK_VDISTR_LVL21",
                            name, type);
                } else if (ic == IntentCode.NODE_GLOBAL_VDISTR_LVL1 && name.startsWith("CLK_VDISTR_LVL1")) {
                    // The first level line rules in order: xcvp1902's lines, then the GT SSIT rebuffer tiles' lines
                    // before those of the other SSIT rebuffer tiles, then the others
                    String expected = deviceName.equals("xcvp1902") ? "CLK_VDISTR_LVL1_XCVP1902"
                            : GT_SSIT_LINE_TILE.matcher(type).find() ? "CLK_VDISTR_LVL1_SSIT_GT"
                            : type.contains("SSIT") ? "CLK_VDISTR_LVL1_SSIT" : "CLK_VDISTR_LVL1";
                    Assertions.assertEquals(expected, name, type);
                }
                if (k < 0 || !p.dependsOnIntoMux(k)) continue;
                for (PIP pip : node.getAllDownhillPIPs()) {
                    int dx = Math.abs(pip.getTile().getTileXCoordinate() - tile.getTileXCoordinate());
                    int dy = Math.abs(pip.getTile().getTileYCoordinate() - tile.getTileYCoordinate());
                    for (ClockNodeDelayModel m : models) {
                        m.getDelays(node, 1, own);
                        m.getLeaveDelays(node, dx, dy, pip, leave);
                        for (int c = 0; c < own.length; c++) {
                            Assertions.assertTrue(own[c] + leave[c] > 0f, name + " " + pip);
                        }
                    }
                    edges++;
                }
            }
        }
        String counts = deviceName + " " + count;
        Assertions.assertTrue(count.getOrDefault("CLK_VROUTE", 0) > 0, counts);
        Assertions.assertTrue(count.getOrDefault("CLK_VROUTE_GT", 0) > 0, counts);
        Assertions.assertEquals(hasGtMux, count.getOrDefault("CLK_GCLK_MUX_GT", 0) > 0, counts);
        Assertions.assertEquals(count.getOrDefault("CLK_GCLK_MUX_GT", 0), count.getOrDefault("CLK_GCLK_MUX_GT in CLK_GT_", 0),
                counts);
        Assertions.assertFalse(count.containsKey("CLK_GCLK_MUX in CLK_GT_"), counts);
        Assertions.assertTrue(count.getOrDefault("CLK_GCLK_MUX", 0) > 0, counts);
        if (hasLevel3) {
            Assertions.assertTrue(count.getOrDefault("CLK_VDISTR_LVL3", 0) > 0, counts);
        }
        // The GT classes of the lines between the first two levels and of the first level lines: on the devices with
        // such lines in GT clock rebuffer tiles, and not on xcvp1402 and xcvp1902 (whose first level line classes do
        // not change)
        Assertions.assertEquals(hasGtLines, count.getOrDefault("CLK_VDISTR_LVL21_GT", 0) > 0, counts);
        Assertions.assertEquals(hasGtLines, count.getOrDefault("CLK_VDISTR_LVL1_SSIT_GT", 0) > 0, counts);
        if (hasGtLines) {
            Assertions.assertTrue(count.getOrDefault("CLK_VDISTR_LVL21", 0) > 0, counts);
            Assertions.assertTrue(count.getOrDefault("CLK_VDISTR_LVL1_SSIT", 0) > 0, counts);
        }
        Assertions.assertTrue(edges > 0, counts);
        System.out.println("TestVersalVerticalClockDistribution " + counts + ", edges timed " + edges);
        Device.releaseDeviceReferences();
    }
}
