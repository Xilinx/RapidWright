/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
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

package com.xilinx.rapidwright.placer.cellplacer.util;

import java.util.function.IntConsumer;

import com.xilinx.rapidwright.util.ParallelismTools;

/**
 * A parallel loop over indices, run by RapidWright's {@link ParallelismTools}.
 * The range is cut at fixed places and every index writes its own result, so the
 * outcome does not depend on the number of threads.
 */
public final class Ranges {

    private static final int CHUNKS_PER_THREAD = 4;

    private Ranges() {
    }

    /** Runs body for every index in [0, n), in chunks of about grain or more. */
    public static void forRange(int n, int grain, IntConsumer body) {
        if (!ParallelismTools.getParallel() || n <= grain) {
            for (int i = 0; i < n; i++) {
                body.accept(i);
            }
            return;
        }
        int chunks = Math.min((n + grain - 1) / grain,
                CHUNKS_PER_THREAD * ParallelismTools.maxParallelism());
        Runnable[] tasks = new Runnable[chunks];
        for (int c = 0; c < chunks; c++) {
            int begin = (int) ((long) n * c / chunks);
            int end = (int) ((long) n * (c + 1) / chunks);
            tasks[c] = () -> {
                for (int i = begin; i < end; i++) {
                    body.accept(i);
                }
            };
        }
        ParallelismTools.invokeAll(tasks);
    }
}
