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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import com.xilinx.rapidwright.edif.EDIFHierPortInst;
import tcl.lang.Interp;
import tcl.lang.ReflectObject;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Base class for any object that will be referenced from Tcl
 * @param <T> Representation of Cells
 */
public abstract class DesignObject<T> {
    /**
     * Casting helper:
     * <ul>
     *     <li>If the object is an instance of the cell class (T), casts and wraps it into a DesignObject</li>
     *     <li>If the object is an {@link EDIFHierNet} or {@link EDIFHierPortInst}, wraps it into a {@link NetObject} or {@link PinObject}</li>
     *     <li>Casts DesignObjects</li>
     * </ul>
     * @param obj cell (T), net, pin, or DesignObject
     * @param lookup the cell lookup
     * @return casted object
     * @param <T> the lookup's cell representation
     */
    public static <T> DesignObject<T> requireCastUnwrappedObject(Object obj, EdifCellLookup<T> lookup) {
        if (lookup != null && lookup.getCellClass().isInstance(obj)) {
            return new CellObject<T>(Collections.singletonList(lookup.castCellInst(obj)), lookup);
        }
        if (obj instanceof EDIFHierNet) {
            return new NetObject<>(Collections.singletonList((EDIFHierNet) obj), lookup);
        }
        if (obj instanceof PinObject.Pin) {
            return new PinObject<>(Collections.singletonList((PinObject.Pin) obj), lookup);
        }
        if (obj instanceof EDIFHierPortInst) {
            return new PinObject<>(Collections.singletonList(PinObject.Pin.of((EDIFHierPortInst) obj)), lookup);
        }
        @SuppressWarnings("unchecked") // All design objects of an interpreter have the cell class of its lookup
        DesignObject<T> designObject = (DesignObject<T>) obj;
        return designObject;
    }

    /**
     * Recursively flattens a {@link TclObject} (which may be a {@link ReflectObject} or a possibly nested
     * {@link TclList} of {@link ReflectObject}s, such as {@code [list [get_cells ...] [get_cells ...]]}) into the
     * underlying Java objects. Returns {@code false} if any leaf element is not a {@link ReflectObject} or is an
     * {@link UnsupportedCmdResult}.
     */
    static boolean flattenReflectObjects(Interp interp, TclObject obj, List<Object> out) throws TclException {
        if (TclHashIdentifiedObject.isWrappedObject(obj)) {
            Object ref = TclHashIdentifiedObject.unwrapObject(interp, obj);
            if (ref instanceof UnsupportedCmdResult<?>) {
                return false;
            }
            out.add(ref);
            return true;
        }
        if (obj.getInternalRep() instanceof TclList) {
            TclObject[] elements = TclList.getElements(interp, obj);
            for (TclObject e : elements) {
                if (!flattenReflectObjects(interp, e, out)) {
                    return false;
                }
            }
            return true;
        }
        // Empty string in Tcl represents an empty list
        if (obj.toString().isEmpty()) {
            return true;
        }
        return false;
    }

    /**
     * Try to convert a TclObject into the DesignObject it represents
     * @param interp the interpreter
     * @param obj the object to unwrap
     * @param lookup the cell lookup
     * @return the design object or an empty optional if it isn't one
     * @param <T> the lookup's cell representation
     * @throws TclException
     */
    public static <T> Optional<DesignObject<T>> unwrapTclObject(Interp interp, TclObject obj, EdifCellLookup<T> lookup) throws TclException {
        if (TclHashIdentifiedObject.isWrappedObject(obj)) {
            return Optional.of(requireCastUnwrappedObject(TclHashIdentifiedObject.unwrapObject(interp, obj), lookup));
        }
        if (obj.getInternalRep() instanceof TclList) {
            List<Object> refs = new ArrayList<>();
            if (!flattenReflectObjects(interp, obj, refs)) {
                return Optional.empty();
            }
            if (refs.isEmpty()) {
                return Optional.of(new CellObject<>(Collections.emptyList(), lookup));
            }
            if (lookup != null && refs.stream().allMatch(r -> lookup.getCellClass().isInstance(r))) {
                List<T> cells = new ArrayList<>(refs.size());
                for (Object r : refs) {
                    cells.add(lookup.castCellInst(r));
                }
                return Optional.of(new CellObject<>(cells, lookup));
            }
            if (refs.stream().allMatch(r -> r instanceof EDIFHierNet)) {
                List<EDIFHierNet> nets = new ArrayList<>(refs.size());
                for (Object r : refs) {
                    nets.add((EDIFHierNet) r);
                }
                return Optional.of(new NetObject<>(nets, lookup));
            }
            if (refs.stream().allMatch(r -> r instanceof PinObject.Pin || r instanceof EDIFHierPortInst)) {
                List<PinObject.Pin> pins = new ArrayList<>(refs.size());
                for (Object r : refs) {
                    pins.add(r instanceof PinObject.Pin ? (PinObject.Pin) r : PinObject.Pin.of((EDIFHierPortInst) r));
                }
                return Optional.of(new PinObject<>(pins, lookup));
            }
            return Optional.empty();
        }
        return Optional.empty();
    }

    private static String objDebugInfo(Interp interp, TclObject obj) {
        try {
            if (TclHashIdentifiedObject.isWrappedObject(obj)) {
                Object ref = TclHashIdentifiedObject.unwrapObject(interp, obj);
                return " is reflect object type " + ref.getClass() + ": " + ref;
            } else if (obj.getInternalRep() instanceof TclList) {
                return " is list: ["+ Arrays.stream(TclList.getElements(interp, obj)).map(o->objDebugInfo(interp,o)).collect(Collectors.joining(", "))+"]";
            } else {
                return " internal rep: "+obj.getInternalRep().getClass();
            }
        } catch (TclException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Convert a TclObject into the DesignObject it represents or throw if it isn't one
     * @param interp the interpreter
     * @param obj the object to unwrap
     * @param lookup the cell lookup
     * @return the design object
     * @param <T> the lookup's cell representation
     * @throws TclException
     */
    public static <T> DesignObject<T> requireUnwrapTclObject(Interp interp, TclObject obj, EdifCellLookup<T> lookup) throws TclException {
        return unwrapTclObject(interp, obj, lookup)
                .orElseThrow(()-> {
                    String moreInfo = objDebugInfo(interp, obj);
                    return new IllegalArgumentException("expected DesignObject but got " + obj + moreInfo);
                });

    }

    public abstract String toXdc();

    public String toXdc(String activeScope) {
        return toXdc();
    }

    public abstract Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement();

    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement(String activeScope) {
        return toUnsupportedConstraintElement();
    }
}
