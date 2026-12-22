/*
 *
 * Copyright (c) 2026, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Coherent Ho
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
import java.util.function.IntToDoubleFunction;

import com.xilinx.rapidwright.util.ParallelismTools;

/**
 * Deterministic parallel loops and sorts.
 */
public final class ParallelUtils {

    private ParallelUtils() {
    }

    /**
     * Parallel loops over indices, run by RapidWright's {@link ParallelismTools}.
     * The range is cut at fixed places and every index writes its own result, so the
     * outcome does not depend on the number of threads.
     */
    public static final class ParallelLoops {

        private static final int CHUNKS_PER_THREAD = 4;

        private static final int SUM_GRAIN = 4096;

        private ParallelLoops() {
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

        /** Sums in chunks of fixed size, so results do not depend on the number of threads. */
        public static double sum(int n, IntToDoubleFunction term) {
            double[] partial = new double[(n + SUM_GRAIN - 1) / SUM_GRAIN];
            ParallelLoops.forRange(partial.length, 1, c -> {
                double sum = 0.0;
                for (int i = c * SUM_GRAIN; i < Math.min(n, (c + 1) * SUM_GRAIN); i++) {
                    sum += term.applyAsDouble(i);
                }
                partial[c] = sum;
            });
            double total = 0.0;
            for (double value : partial) {
                total += value;
            }
            return total;
        }

        public static double dot(double[] a, double[] b) {
            return sum(a.length, i -> a[i] * b[i]);
        }
    }

    /** Primitive sorts for the hot loops of look-ahead legalization. */
    public static final class ParallelSort {

        /** Arrays shorter than this are not worth sorting across threads */
        private static final int PARALLEL_LENGTH = 2048;

        private static final int INSERTION_LENGTH = 16;

        private ParallelSort() {
        }

        /** Sorts ids by key, ties by id, with keys[i] belonging to ids[i]. */
        public static void byKey(int[] ids, double[] keys) {
            mergeSort(ids, keys, new int[ids.length], new double[ids.length], 0,
                    ids.length);
        }

        private static boolean before(double key, int id, double otherKey, int otherId) {
            return key < otherKey || key == otherKey && id < otherId;
        }

        private static void mergeSort(int[] ids, double[] keys, int[] spareIds,
                double[] spareKeys, int begin, int end) {
            if (end - begin <= INSERTION_LENGTH) {
                for (int i = begin + 1; i < end; i++) {
                    int id = ids[i];
                    double key = keys[i];
                    int j = i;
                    for (; j > begin && before(key, id, keys[j - 1], ids[j - 1]); j--) {
                        ids[j] = ids[j - 1];
                        keys[j] = keys[j - 1];
                    }
                    ids[j] = id;
                    keys[j] = key;
                }
                return;
            }
            int middle = (begin + end) >>> 1;
            if (end - begin < PARALLEL_LENGTH) {
                mergeSort(ids, keys, spareIds, spareKeys, begin, middle);
                mergeSort(ids, keys, spareIds, spareKeys, middle, end);
            } else {
                ParallelismTools.invokeAll(
                        () -> mergeSort(ids, keys, spareIds, spareKeys, begin, middle),
                        () -> mergeSort(ids, keys, spareIds, spareKeys, middle, end));
            }
            if (!before(keys[middle], ids[middle], keys[middle - 1], ids[middle - 1])) {
                return;
            }
            System.arraycopy(ids, begin, spareIds, begin, middle - begin);
            System.arraycopy(keys, begin, spareKeys, begin, middle - begin);
            int left = begin;
            int right = middle;
            int out = begin;
            while (left < middle && right < end) {
                if (before(keys[right], ids[right], spareKeys[left], spareIds[left])) {
                    ids[out] = ids[right];
                    keys[out++] = keys[right++];
                } else {
                    ids[out] = spareIds[left];
                    keys[out++] = spareKeys[left++];
                }
            }
            System.arraycopy(spareIds, left, ids, out, middle - left);
            System.arraycopy(spareKeys, left, keys, out, middle - left);
        }

        /**
         * Sorts pairs (first[i], second[i]) over [begin, end). Three way quicksort, as
         * very many pairs are equal.
         */
        public static void pairs(double[] first, double[] second, int begin, int end) {
            while (end - begin > 1) {
                int middle = (begin + end) >>> 1;
                double a = first[middle];
                double b = second[middle];
                int low = begin;
                int high = end;
                int i = begin;
                while (i < high) {
                    int order = compare(first[i], second[i], a, b);
                    if (order < 0) {
                        swap(first, second, low++, i++);
                    } else if (order > 0) {
                        swap(first, second, i, --high);
                    } else {
                        i++;
                    }
                }
                // Recurse into the smaller side to bound the depth
                if (low - begin < end - high) {
                    pairs(first, second, begin, low);
                    begin = high;
                } else {
                    pairs(first, second, high, end);
                    end = low;
                }
            }
        }

        private static int compare(double a, double b, double c, double d) {
            if (a != c) {
                return a < c ? -1 : 1;
            }
            return b < d ? -1 : b > d ? 1 : 0;
        }

        private static void swap(double[] first, double[] second, int i, int j) {
            double a = first[i];
            double b = second[i];
            first[i] = first[j];
            second[i] = second[j];
            first[j] = a;
            second[j] = b;
        }
    }
}
