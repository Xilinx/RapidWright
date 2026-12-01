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

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.PBlockConstraint;
import com.xilinx.rapidwright.device.Device;
import com.xilinx.rapidwright.design.xdc.PackagePinConstraint;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.XDCConstraints;
import com.xilinx.rapidwright.edif.EDIFHierNet;
import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

/**
 * Tcl command: set_property
 * @param <T>
 */
public class SetPropertyCommand<T> implements Command {
    /**
     * Optional observer notified on every property assignment (in Tcl execution order, after {@code -dict}
     * expansion) with the property name, value, and target {@link DesignObject}.
     */
    @FunctionalInterface
    public interface PropertyListener {
        void onSetProperty(String key, String value, DesignObject<?> target);
    }

    private final XDCConstraints constraints;
    private final Device dev;
    private final EdifCellLookup<T> cellLookup;
    private PropertyListener listener;

    public SetPropertyCommand(XDCConstraints constraints, Device dev, EdifCellLookup<T> cellLookup) {
        this.constraints = constraints;
        this.dev = dev;
        this.cellLookup = cellLookup;
    }

    public void setPropertyListener(PropertyListener listener) {
        this.listener = listener;
    }

    public void cmdProc(Interp interp, TclObject[] argv)
            throws TclException {
        int idx = 1;
        while (idx < argv.length - 1) {
            String flag = argv[idx].toString();
            if (flag.equals("-quiet") || flag.equals("-verbose")) {
                idx++;
            } else {
                break;
            }
        }
        if (idx + 2 > argv.length - 1) {
            throw new TclException(interp, "wrong # args: should be \"set_property ?-quiet? name value objects\"");
        }
        String k = argv[idx].toString();
        TclObject vObj = argv[idx + 1];
        String v = vObj.toString();
        DesignObject<?> obj = DesignObject.requireUnwrapTclObject(interp, argv[argv.length - 1], cellLookup);

        if (k.equals("-dict")) {
            TclObject[] items = TclList.getElements(interp, vObj);
            if (items.length % 2 != 0) {
                throw new TclException(interp, "found odd number of arguments in kv-dict");
            }
            for (int i = 0; i < items.length; i += 2) {
                storeKV(items[i].toString(), items[i + 1].toString(), obj);
            }
        } else {
            storeKV(k, v, obj);
        }

        interp.setResult(0);
    }

    private void eachPin(NameDesignObject<?> pins, BiConsumer<PackagePinConstraint, String> setter, String value) {
        for (String object : pins.getObjects()) {
            PackagePinConstraint ppc = constraints.getPinConstraints().computeIfAbsent(object, PackagePinConstraint::new);
            setter.accept(ppc, value);
        }
    }

    private void addUnsupportedKV(String k, String v, DesignObject<?> someObj) {
        Stream<UnsupportedConstraintElement> line = Stream.concat(
                Stream.of(
                        new UnsupportedConstraintElement.NameConstraintElement("set_property"),
                        new UnsupportedConstraintElement.SyntaxConstraintElement(" "),
                        new UnsupportedConstraintElement.NameConstraintElement(XDCTools.quotedName(k)),
                        new UnsupportedConstraintElement.SyntaxConstraintElement(" "),
                        new UnsupportedConstraintElement.NameConstraintElement(XDCTools.quotedName(v)),
                        new UnsupportedConstraintElement.SyntaxConstraintElement(" ")
                ),
                someObj.toUnsupportedConstraintElement()
        );
        List<UnsupportedConstraintElement> l = line.collect(Collectors.toList());
        constraints.addUnsupportedConstraint(l, cellLookup);
    }

    private void storeKV(String k, String v, DesignObject<?> someObj) {
        if (listener != null) {
            listener.onSetProperty(k, v, someObj);
        }
        if (someObj instanceof CellObject) {
            for (T cell : ((CellObject<T>) someObj).getCells()) {
                constraints.getCellProperties().computeIfAbsent(cellLookup.getAbsoluteFinalName(cell), x -> new HashMap<>()).put(k, v);
            }
            return;
        }
        if (someObj instanceof NetObject) {
            String scope = cellLookup != null ? cellLookup.getCurrentInstanceFinalName() : "";
            for (EDIFHierNet net : ((NetObject<?>) someObj).getNets()) {
                constraints.setNetProperty(net.getHierarchicalNetName(), k, v, scope);
            }
            return;
        }
        if (someObj instanceof PinObject) {
            addUnsupportedKV(k, v, someObj);
            return;
        }
        if (someObj instanceof UnsupportedCmdResult<?>) {
            addUnsupportedKV(k, v, someObj);
            return;
        }
        if (!(someObj instanceof NameDesignObject<?>)) {
            throw new RuntimeException("expected NameDesignObject but got "+someObj.getClass()+": "+someObj);
        }
        NameDesignObject<?> obj = (NameDesignObject<?>) someObj;
        switch (obj.getType()) {
            case Design:
            case Pin:
            case Net:
                addUnsupportedKV(k, v, obj);
                break;
            case Cell:
                if (k.equals("ASYNC_REG")) {
                    addUnsupportedKV(k,v,obj);
                } else {
                    for (String object : obj.getObjects()) {
                        constraints.getCellProperties().computeIfAbsent(object, x -> new HashMap<>()).put(k, v);
                    }
                }
                break;
            case Port:
                switch (k) {
                    case "IOSTANDARD":
                        eachPin(obj, PackagePinConstraint::setIOStandard, v);
                        break;
                    case "PACKAGE_PIN":
                    case "LOC":
                        if (dev !=null && !dev.getActivePackage().getPackagePinMap().containsKey(v)) {
                            throw new RuntimeException("Invalid pin for " + obj + ": " + v);
                        }
                        eachPin(obj, PackagePinConstraint::setPackagePin, v);
                        break;
                    default:
                        addUnsupportedKV(k, v, obj);

                }
                break;
            case PBlock:
                PBlockConstraint pBlockConstraint = Objects.requireNonNull(constraints.getPBlockConstraints().get(obj.requireOneObject()));
                switch (k) {
                    case "CONTAIN_ROUTING":
                        pBlockConstraint.getPblock().setContainRouting(parseBool(v));
                        break;
                    case "IS_SOFT":
                        pBlockConstraint.getPblock().setIsSoft(parseBool(v));
                        break;
                    case "EXCLUDE_PLACEMENT":
                        pBlockConstraint.getPblock().setExcludePlacement(parseBool(v));
                        break;
                    default:
                        throw new RuntimeException("Trying to set unknown property "+k+" on pblock "+obj.requireOneObject());
                }
                break;
            default:
                throw new RuntimeException("Unexpected obj type "+obj.getType());
        }
    }

    private boolean parseBool(String v) {
        switch (v.toLowerCase()) {
            case "true":
            case "1":
                return true;
            case "false":
            case "0":
                return false;
            default:
                throw new RuntimeException("invalid bool: "+v);
        }
    }
}
