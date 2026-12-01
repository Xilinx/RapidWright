/*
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

package com.xilinx.rapidwright.design.xdc.parser;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import com.xilinx.rapidwright.design.Design;
import com.xilinx.rapidwright.design.Unisim;
import com.xilinx.rapidwright.design.xdc.XDCConstraints;
import com.xilinx.rapidwright.design.xdc.XDCParser;
import com.xilinx.rapidwright.edif.EDIFCell;
import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFDirection;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFNet;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclObject;

public class TestTclHashIdentifiedObject {

    @Test
    public void testManyObjectsUniqueHandlesNoCollisions() throws TclException {
        Interp interp = new Interp();
        try {
            // 100k distinct objects exceeds the birthday-paradox threshold for 31-bit identityHashCode,
            // ensuring monotonic per-Interp IDs avoid all collisions.
            final int count = 100_000;
            Object[] objects = new Object[count];
            String[] handles = new String[count];
            Set<String> seenHandles = new HashSet<>(count * 2);

            for (int i = 0; i < count; i++) {
                objects[i] = new Object();
                TclObject tclObj = TclHashIdentifiedObject.createReflectObject(interp, Object.class, objects[i]);
                String h = tclObj.toString();
                Assertions.assertTrue(TclHashIdentifiedObject.containsStringifiedObject(h));
                Assertions.assertTrue(seenHandles.add(h), "Duplicate handle generated at index " + i);
                handles[i] = h;
            }

            for (int i = 0; i < count; i++) {
                List<Object> unpacked = new ArrayList<>(1);
                TclHashIdentifiedObject.unpack(interp, handles[i], s -> Assertions.fail("Unexpected text: " + s), unpacked::add);
                Assertions.assertEquals(1, unpacked.size());
                Assertions.assertSame(objects[i], unpacked.get(0));
            }
        } finally {
            interp.dispose();
            TclHashIdentifiedObject.clear(interp);
        }
    }

    @Test
    public void testIdentityDeduplicationAndMixedUnpack() throws TclException {
        Interp interp = new Interp();
        try {
            String s1 = new String("same_value");
            String s2 = new String("same_value");
            TclObject t1a = TclHashIdentifiedObject.createReflectObject(interp, String.class, s1);
            TclObject t1b = TclHashIdentifiedObject.createReflectObject(interp, String.class, s1);
            TclObject t2 = TclHashIdentifiedObject.createReflectObject(interp, String.class, s2);

            String h1a = t1a.toString();
            String h1b = t1b.toString();
            String h2 = t2.toString();

            Assertions.assertEquals(h1a, h1b, "Identical (==) objects in same Interp should share a handle");
            Assertions.assertNotEquals(h1a, h2, "Distinct object instances must have distinct handles");

            // Handle remains valid even after TclObject disposal
            t1a.preserve();
            t1a.release();

            List<String> texts = new ArrayList<>();
            List<Object> objs = new ArrayList<>();
            TclHashIdentifiedObject.unpack(interp, "pre_" + h1a + "_mid_" + h2 + "_post", texts::add, objs::add);
            Assertions.assertEquals(Arrays.asList("pre_", "_mid_", "_post"), texts);
            Assertions.assertEquals(2, objs.size());
            Assertions.assertSame(s1, objs.get(0));
            Assertions.assertSame(s2, objs.get(1));
        } finally {
            interp.dispose();
            TclHashIdentifiedObject.clear(interp);
        }
    }

    @Test
    public void testPerInterpIsolationAndClear() throws TclException {
        Interp interp1 = new Interp();
        Interp interp2 = new Interp();
        try {
            Object obj1 = new Object();
            Object obj2 = new Object();
            String h1 = TclHashIdentifiedObject.createReflectObject(interp1, Object.class, obj1).toString();
            String h2 = TclHashIdentifiedObject.createReflectObject(interp2, Object.class, obj2).toString();

            Assertions.assertNotEquals(h1, h2);

            // Handle from interp1 resolves only in interp1, never in interp2
            List<Object> out1 = new ArrayList<>();
            TclHashIdentifiedObject.unpack(interp1, h1, s -> {}, out1::add);
            Assertions.assertEquals(1, out1.size());
            Assertions.assertSame(obj1, out1.get(0));

            Assertions.assertThrows(RuntimeException.class,
                    () -> TclHashIdentifiedObject.unpack(interp2, h1, s -> {}, o -> {}));
            Assertions.assertThrows(RuntimeException.class,
                    () -> TclHashIdentifiedObject.unpack(interp1, h2, s -> {}, o -> {}));

            // Cross-interpreter direct unwrap is rejected
            TclObject wrappedIn1 = TclHashIdentifiedObject.createReflectObject(interp1, Object.class, obj1);
            Assertions.assertThrows(TclException.class,
                    () -> TclHashIdentifiedObject.unwrapObject(interp2, wrappedIn1));

            // Clearing interp1 invalidates its handles without affecting interp2
            TclHashIdentifiedObject.clear(interp1);
            Assertions.assertThrows(RuntimeException.class,
                    () -> TclHashIdentifiedObject.unpack(interp1, h1, s -> {}, o -> {}));

            List<Object> out2 = new ArrayList<>();
            TclHashIdentifiedObject.unpack(interp2, h2, s -> {}, out2::add);
            Assertions.assertEquals(1, out2.size());
            Assertions.assertSame(obj2, out2.get(0));
        } finally {
            interp1.dispose();
            TclHashIdentifiedObject.clear(interp1);
            interp2.dispose();
            TclHashIdentifiedObject.clear(interp2);
        }
    }

    private static WeakReference<?>[] createAndDisposeCyclicInterp() throws TclException {
        Interp interp = new Interp();
        Object payload = new byte[1024];
        String handle = TclHashIdentifiedObject.createReflectObject(interp, Object.class, payload).toString();
        String cyclicHandle = TclHashIdentifiedObject.createReflectObject(interp, Interp.class, interp).toString();
        Assertions.assertTrue(TclHashIdentifiedObject.containsStringifiedObject(handle));
        Assertions.assertTrue(TclHashIdentifiedObject.containsStringifiedObject(cyclicHandle));

        WeakReference<Interp> interpRef = new WeakReference<>(interp);
        WeakReference<Object> payloadRef = new WeakReference<>(payload);
        interp.dispose();
        // After dispose(), AssocData is cleared even without explicit clear()
        Assertions.assertThrows(RuntimeException.class,
                () -> TclHashIdentifiedObject.unpack(interp, handle, s -> {}, o -> {}));
        return new WeakReference<?>[] {interpRef, payloadRef};
    }

    @Test
    public void testInterpDisposeAndCyclicPayloadGarbageCollection() throws TclException {
        WeakReference<?>[] refs = createAndDisposeCyclicInterp();
        WeakReference<?> interpRef = refs[0];
        WeakReference<?> payloadRef = refs[1];

        for (int i = 0; i < 30 && (interpRef.get() != null || payloadRef.get() != null); i++) {
            System.gc();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Assertions.assertNull(interpRef.get(), "Interp with cyclic payload should be GC'd without explicit clear()");
        Assertions.assertNull(payloadRef.get(), "Stringified handle payload should be GC'd with its Interp");
    }

    @Test
    public void testSortByKeyLinearCallsAndStability() {
        // N <= 1: zero key evaluations
        AtomicInteger calls = new AtomicInteger();
        List<String> empty = new ArrayList<>();
        XDCTools.sortByKey(empty, s -> {
            calls.incrementAndGet();
            return s;
        });
        Assertions.assertEquals(0, calls.get());

        List<String> single = new ArrayList<>(Collections.singletonList("only"));
        XDCTools.sortByKey(single, s -> {
            calls.incrementAndGet();
            return s;
        });
        Assertions.assertEquals(0, calls.get());

        // N == 2: exact 2 key evaluations
        List<String> pair = new ArrayList<>(Arrays.asList("b", "a"));
        XDCTools.sortByKey(pair, s -> {
            calls.incrementAndGet();
            return s;
        });
        Assertions.assertEquals(Arrays.asList("a", "b"), pair);
        Assertions.assertEquals(2, calls.get());

        // N > 2: exact N key evaluations, stable ordering for equal keys, exact ASCII order for '/' vs '-' / '.' / '_'
        calls.set(0);
        List<String[]> items = new ArrayList<>();
        items.add(new String[] {"a_b/c", "0"});
        items.add(new String[] {"a/c", "1"});
        items.add(new String[] {"a-b/c", "2"});
        items.add(new String[] {"a.b/c", "3"});
        items.add(new String[] {"a/c", "4"});
        items.add(new String[] {"a0/c", "5"});
        XDCTools.sortByKey(items, arr -> {
            calls.incrementAndGet();
            return arr[0];
        });
        Assertions.assertEquals(items.size(), calls.get(), "sortByKey must evaluate keyExtractor exactly once per item");
        List<String> keys = items.stream().map(a -> a[0] + ":" + a[1]).collect(Collectors.toList());
        Assertions.assertEquals(
                Arrays.asList("a-b/c:2", "a.b/c:3", "a/c:1", "a/c:4", "a0/c:5", "a_b/c:0"),
                keys);
    }

    @Test
    public void testGetCellsSortKeyCachingAndIdenticalOrder() {
        Design d = new Design("sort_test", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell sub = new EDIFCell(nl.getWorkLibrary(), "sub");
        EDIFCell fdre = nl.getHDIPrimitive(Unisim.FDRE);
        for (int i = 0; i < 64; i++) {
            sub.createChildCellInst("ff_" + (63 - i), fdre);
        }
        // Include names whose segment order differs from full-string order ('-' < '.' < '/' < '0' < '_')
        for (String instName : new String[] {"a_b", "a", "a-b", "a.b", "a0"}) {
            top.createChildCellInst(instName, sub);
        }

        // Count getAbsoluteOriginalName calls during get_cells -hier
        AtomicInteger absNameCalls = new AtomicInteger();
        RegularEdifCellLookup countingLookup = new RegularEdifCellLookup(nl) {
            @Override
            public String getAbsoluteOriginalName(EDIFHierCellInst current) {
                absNameCalls.incrementAndGet();
                return super.getAbsoluteOriginalName(current);
            }
        };

        // 5 * 64 = 320 FDRE cells
        List<String> validXdc = Collections.singletonList(
                "set_false_path -from [get_cells -hierarchical -filter {REF_NAME == FDRE || ORIG_REF_NAME == FDRE}]"
        );
        XDCConstraints constraints = XDCParser.parseXDC(d.getDevice(), validXdc, countingLookup);

        // Expect O(N) calls (320 for sort keys), far below O(N log N) (~5,000+ calls)
        Assertions.assertEquals(320, absNameCalls.get(),
                "getAbsoluteOriginalName should be called once per matched cell during sort");

        // Verify exact lexicographic full-name order matches Comparator.comparing(getFullHierarchicalInstName)
        List<String> expectedNames = nl.getAllDescendants("", null, false).stream()
                .filter(ci -> ci.getCellType().getName().equals("FDRE"))
                .map(EDIFHierCellInst::getFullHierarchicalInstName)
                .sorted(Comparator.naturalOrder())
                .collect(Collectors.toList());
        Assertions.assertEquals(320, expectedNames.size());

        List<String> emitted = constraints.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertEquals(1, emitted.size());
        Assertions.assertEquals("set_false_path -from [get_cells {" + String.join(" ", expectedNames) + "}]",
                emitted.get(0));

        // Multiple parseXDC runs with the same lookup produce identical output without leaks or collisions
        XDCConstraints constraints2 = XDCParser.parseXDC(d.getDevice(), validXdc, new RegularEdifCellLookup(nl));
        Assertions.assertEquals(emitted, constraints2.getAllAsXdc().collect(Collectors.toList()));
    }

    @Test
    public void testGetNetsAndPinsAndPblockOrdering() {
        Design d = new Design("nets_pins_order", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell fdre = nl.getHDIPrimitive(Unisim.FDRE);
        EDIFCell sub = new EDIFCell(nl.getWorkLibrary(), "sub");
        sub.createPort("clk", EDIFDirection.INPUT, 1);
        EDIFNet subNet = sub.createNet("n_clk");
        subNet.createPortInst(sub.getPort("clk"));
        for (String ffName : new String[] {"ff_z", "ff_a", "ff-0", "ff.1"}) {
            EDIFCellInst ff = sub.createChildCellInst(ffName, fdre);
            subNet.createPortInst("C", ff);
        }
        for (String instName : new String[] {"u_b", "u", "u-a", "u.a"}) {
            top.createChildCellInst(instName, sub);
        }

        List<String> xdc = Arrays.asList(
                "create_pblock pb1",
                "add_cells_to_pblock [get_pblocks pb1] [get_cells -hier ff*]",
                "add_cells_to_pblock [get_pblocks pb1] -top",
                "set_false_path -through [get_nets -hier n_clk]",
                "set_false_path -to [get_pins -hier */C]"
        );
        XDCConstraints c = XDCParser.parseXDC(d.getDevice(), xdc, new RegularEdifCellLookup(nl));

        // Check pblock cells preserve exact sorted order + "-top" ("")
        List<String> expectedCells = Arrays.asList(
                "u-a/ff-0", "u-a/ff.1", "u-a/ff_a", "u-a/ff_z",
                "u.a/ff-0", "u.a/ff.1", "u.a/ff_a", "u.a/ff_z",
                "u/ff-0", "u/ff.1", "u/ff_a", "u/ff_z",
                "u_b/ff-0", "u_b/ff.1", "u_b/ff_a", "u_b/ff_z",
                ""
        );
        Assertions.assertEquals(expectedCells, c.getPBlockConstraints().get("pb1").getCells());

        List<String> allLines = c.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertTrue(
                allLines.contains("set_false_path -through [get_nets {u-a/n_clk u.a/n_clk u/n_clk u_b/n_clk}]"),
                "Unexpected XDC lines: " + allLines);
        List<String> expectedPins = expectedCells.subList(0, 16).stream()
                .map(name -> name + "/C")
                .collect(Collectors.toList());
        Assertions.assertTrue(
                allLines.contains("set_false_path -to [get_pins {" + String.join(" ", expectedPins) + "}]"),
                "Unexpected XDC lines: " + allLines);
    }

    @Test
    public void testSimpleGetCellsLiteralAndOfObjects() {
        Design d = new Design("literal_and_of", "xcvu3p-ffvc1517-2-e");
        EDIFNetlist nl = d.getNetlist();
        EDIFCell top = nl.getTopCell();
        EDIFCell fdre = nl.getHDIPrimitive(Unisim.FDRE);
        EDIFCell sub = new EDIFCell(nl.getWorkLibrary(), "sub");
        EDIFNet net = sub.createNet("sig");
        for (String name : new String[] {"ff_2", "ff_0", "ff_1"}) {
            EDIFCellInst ff = sub.createChildCellInst(name, fdre);
            net.createPortInst("D", ff);
        }
        top.createChildCellInst("u_sub", sub);

        List<String> xdc = Arrays.asList(
                "set_property DONT_TOUCH true [get_cells u_sub/ff_1]",
                "set_property LOC SLICE_X0Y0 [get_cells {u_sub/ff_2 u_sub/ff_0}]",
                "current_instance u_sub",
                "set_property KEEP true [get_cells ff_0]",
                "current_instance",
                "set_false_path -from [get_cells -of_objects [get_nets u_sub/sig]]"
        );
        XDCConstraints c = XDCParser.parseXDC(d.getDevice(), xdc, new RegularEdifCellLookup(nl));
        Assertions.assertEquals("true", c.getCellProperties().get("u_sub/ff_1").get("DONT_TOUCH"));
        Assertions.assertEquals("SLICE_X0Y0", c.getCellProperties().get("u_sub/ff_2").get("LOC"));
        Assertions.assertEquals("SLICE_X0Y0", c.getCellProperties().get("u_sub/ff_0").get("LOC"));
        Assertions.assertEquals("true", c.getCellProperties().get("u_sub/ff_0").get("KEEP"));

        List<String> allLines = c.getAllAsXdc().collect(Collectors.toList());
        Assertions.assertTrue(
                allLines.contains("set_false_path -from [get_cells {u_sub/ff_0 u_sub/ff_1 u_sub/ff_2}]"),
                "Unexpected XDC lines: " + allLines);
    }
}
