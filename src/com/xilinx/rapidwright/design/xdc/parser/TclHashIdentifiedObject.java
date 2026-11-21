/*
 * Copyright (c) 2025, Advanced Micro Devices, Inc.
 * All rights reserved.
 *
 * Author: Jakob Wenzel, Technical University of Darmstadt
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

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import tcl.lang.AssocData;
import tcl.lang.InternalRep;
import tcl.lang.Interp;
import tcl.lang.ReflectObject;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Helper methods for wrapping Java objects as Tcl objects with collision-free, per-interpreter
 * stringified handles and looking them back up.
 */
public class TclHashIdentifiedObject {
    private static final String NAME_START = "+%%javahashstart%%+";
    private static final String NAME_END = "+%%javahashend%%+";
    private static final String ASSOC_DATA_KEY = "rapidwright.xdc.handleTable";

    private static final AtomicLong NEXT_INTERP_ID = new AtomicLong(1L);

    private static final class HandleTable implements AssocData {
        final long interpId = NEXT_INTERP_ID.getAndIncrement();
        final List<Object> byId = new ArrayList<>();
        final IdentityHashMap<Object, String> handleByObj = new IdentityHashMap<>();

        synchronized String register(Object obj) {
            String existing = handleByObj.get(obj);
            if (existing != null) {
                return existing;
            }
            int id = byId.size();
            byId.add(obj);
            String handle = NAME_START + interpId + ":" + id + NAME_END;
            handleByObj.put(obj, handle);
            return handle;
        }

        synchronized Object lookup(long expectedInterpId, int id) {
            if (expectedInterpId != interpId || id < 0 || id >= byId.size()) {
                return null;
            }
            return byId.get(id);
        }

        @Override
        public synchronized void disposeAssocData(Interp interp) {
            byId.clear();
            handleByObj.clear();
        }
    }

    private static final class ObjectHandleRep implements InternalRep {
        final Interp interp;
        final Object obj;
        private volatile String handleString;

        ObjectHandleRep(Interp interp, Object obj) {
            this.interp = interp;
            this.obj = obj;
        }

        @Override
        public void dispose() {
            // Intentionally a no-op: any stringified handle remains resolvable until the
            // interpreter is cleared, disposed, or garbage-collected.
        }

        @Override
        public InternalRep duplicate() {
            return this;
        }

        @Override
        public String toString() {
            String h = handleString;
            if (h == null) {
                if (obj == null) {
                    h = "java0x0";
                } else {
                    h = getOrCreateTable(interp).register(obj);
                }
                handleString = h;
            }
            return h;
        }
    }

    private static HandleTable getOrCreateTable(Interp interp) {
        synchronized (interp) {
            HandleTable table = (HandleTable) interp.getAssocData(ASSOC_DATA_KEY);
            if (table == null) {
                table = new HandleTable();
                interp.setAssocData(ASSOC_DATA_KEY, table);
            }
            return table;
        }
    }

    private static HandleTable getTable(Interp interp) {
        synchronized (interp) {
            return (HandleTable) interp.getAssocData(ASSOC_DATA_KEY);
        }
    }

    /**
     * Releases all stringified object handles associated with {@code interp}.
     * Handle tables are stored as {@link AssocData} on {@code interp}, so they are also cleared
     * automatically on {@link Interp#dispose()} and garbage-collected with {@code interp}.
     *
     * @param interp The Tcl interpreter whose handle table should be dropped.
     */
    public static void clear(Interp interp) {
        if (interp == null) {
            return;
        }
        synchronized (interp) {
            HandleTable table = (HandleTable) interp.getAssocData(ASSOC_DATA_KEY);
            interp.deleteAssocData(ASSOC_DATA_KEY);
            if (table != null) {
                table.disposeAssocData(interp);
            }
        }
    }

    public static <T> TclObject createReflectObject(Interp interp, Class<?> clazz, Object obj) throws TclException {
        Objects.requireNonNull(interp, "interp");
        if (obj != null) {
            if (clazz == null) {
                throw new TclException(interp, "non null reflect object with null class is not valid");
            }
            if (!clazz.isPrimitive() && !clazz.isInstance(obj)) {
                throw new TclException(interp, "object of type " + obj.getClass().getName()
                        + " can not be referenced as type " + clazz.getName());
            }
        }
        return new TclObject(new ObjectHandleRep(interp, obj));
    }

    static boolean isWrappedObject(TclObject obj) {
        InternalRep rep = obj.getInternalRep();
        return rep instanceof ObjectHandleRep || rep instanceof ReflectObject;
    }

    static Object unwrapObject(Interp interp, TclObject obj) throws TclException {
        InternalRep rep = obj.getInternalRep();
        if (rep instanceof ObjectHandleRep) {
            ObjectHandleRep handleRep = (ObjectHandleRep) rep;
            if (handleRep.interp != interp) {
                throw new TclException(interp, "Reflected object belongs to a different interpreter");
            }
            return handleRep.obj;
        }
        if (rep instanceof ReflectObject) {
            return ReflectObject.get(interp, obj);
        }
        throw new TclException(interp, "Object is not a wrapped Java object: " + obj);
    }

    /**
     * Returns true if {@code obj} is a wrapped Java object handle or a {@link TclList} that is empty
     * or whose first element is a wrapped Java object handle. Such arguments can never match a CLI
     * flag (starting with {@code "-"}) and checking this first avoids stringifying large collections
     * of handles.
     */
    static boolean isNonFlagObjectArg(Interp interp, TclObject obj) throws TclException {
        if (isWrappedObject(obj)) {
            return true;
        }
        if (obj.getInternalRep() instanceof TclList) {
            int len = TclList.getLength(interp, obj);
            return len == 0 || isWrappedObject(TclList.index(interp, obj, 0));
        }
        return false;
    }

    private static long parseNonNegativeLong(String s, int start, int end) {
        if (start >= end) {
            return -1L;
        }
        long val = 0L;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            if (val > (Long.MAX_VALUE - (c - '0')) / 10L) {
                return -1L;
            }
            val = val * 10L + (c - '0');
        }
        return val;
    }

    private static Object lookupObject(Interp interp, String s, int start, int end) {
        int colon = s.indexOf(':', start);
        if (colon > start && colon < end - 1) {
            long interpId = parseNonNegativeLong(s, start, colon);
            long id = parseNonNegativeLong(s, colon + 1, end);
            if (interpId >= 0L && id >= 0L && id <= Integer.MAX_VALUE) {
                HandleTable table = getTable(interp);
                return table != null ? table.lookup(interpId, (int) id) : null;
            }
        }
        return ReflectObject.findObjectByHash(interp, s.substring(start, end));
    }

    public static void unpack(Interp interp, String s, Consumer<String> outputString, Consumer<Object> outputObject) {
        int offset = 0;
        int len = s.length();
        while (offset < len) {
            int objStart = s.indexOf(NAME_START, offset);
            if (objStart == -1) {
                outputString.accept(offset == 0 ? s : s.substring(offset));
                break;
            }
            if (objStart > offset) {
                outputString.accept(s.substring(offset, objStart));
            }
            int contentStart = objStart + NAME_START.length();
            int objEnd = s.indexOf(NAME_END, contentStart);
            if (objEnd == -1) {
                throw new RuntimeException("Unterminated hash identified object in: " + s);
            }
            Object obj = lookupObject(interp, s, contentStart, objEnd);
            if (obj == null) {
                String objName = s.substring(contentStart, objEnd);
                throw new RuntimeException("Did not find hash identified object " + objName + ". Was this mistakenly freed?");
            }
            outputObject.accept(obj);

            offset = objEnd + NAME_END.length();
        }
    }

    public static boolean containsStringifiedObject(String s) {
        return s.contains(NAME_START);
    }

    public static boolean containsStringifiedObject(TclObject[] args) {
        for (TclObject o : args) {
            InternalRep rep = o.getInternalRep();
            if (rep instanceof ObjectHandleRep) {
                if (((ObjectHandleRep) rep).obj != null) {
                    return true;
                }
                continue;
            }
            if (containsStringifiedObject(o.toString())) {
                return true;
            }
        }
        return false;
    }

    public static <T> String unpackAsString(Interp interp, String s, EdifCellLookup<T> lookup) {
        if (!containsStringifiedObject(s)) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        unpack(interp, s, sb::append, obj -> {
            if (obj instanceof EDIFHierNet) {
                sb.append(((EDIFHierNet) obj).getHierarchicalNetName());
            } else if (obj instanceof PinObject.Pin) {
                sb.append(((PinObject.Pin) obj).getFullName());
            } else if (obj instanceof EDIFHierPortInst) {
                sb.append(obj.toString());
            } else {
                T t = lookup.castCellInst(obj);
                sb.append(lookup.getAbsoluteOriginalName(t));
            }
        });
        return sb.toString();
    }

    /**
     * Unpacks any embedded cell, net, or pin handles in {@code s} into their canonical names, or returns {@code null}
     * if {@code s} contains an unsupported handle (such as an {@link UnsupportedCmdResult}) that cannot be converted
     * to a design-object name.
     */
    public static <T> String tryUnpackAsString(Interp interp, String s, EdifCellLookup<T> lookup) {
        if (!containsStringifiedObject(s)) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        boolean[] unsupported = {false};
        unpack(interp, s, sb::append, obj -> {
            if (unsupported[0]) {
                return;
            }
            if (obj instanceof EDIFHierNet) {
                sb.append(((EDIFHierNet) obj).getHierarchicalNetName());
            } else if (obj instanceof PinObject.Pin) {
                sb.append(((PinObject.Pin) obj).getFullName());
            } else if (obj instanceof EDIFHierPortInst) {
                sb.append(obj.toString());
            } else if (lookup.getCellClass().isInstance(obj)) {
                sb.append(lookup.getAbsoluteOriginalName(lookup.castCellInst(obj)));
            } else {
                unsupported[0] = true;
            }
        });
        return unsupported[0] ? null : sb.toString();
    }
}
