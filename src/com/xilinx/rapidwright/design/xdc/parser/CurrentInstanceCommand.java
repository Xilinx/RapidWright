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

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.XDCConstraints;
import com.xilinx.rapidwright.edif.EDIFTools;
import tcl.lang.Command;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclObject;

/**
 * Tcl command: {@code current_instance}.
 * <p>
 * Tracks the active hierarchical instance scope on an {@link EdifCellLookup} following Vivado's semantics: no
 * argument (or {@code /}) resets to the top-level root, {@code ..} moves up one level, a leading {@code /} path
 * resolves from the root, a {@code [get_cells ...]} object sets the scope directly, and any other path resolves
 * relative to the current instance (never falling back to the top level if a relative lookup misses). If a target
 * instance cannot be resolved, {@link EdifCellLookup#setScopeValid(boolean)} is set to {@code false} until a valid
 * absolute/reset {@code current_instance} restores it. When constructed with a non-null {@link XDCConstraints}, the
 * {@code current_instance} command is also recorded so saved unsupported commands retain their scope when emitted.
 */
public class CurrentInstanceCommand<T> implements Command {

    private final XDCConstraints constraints;
    private final EdifCellLookup<T> cellLookup;

    public CurrentInstanceCommand(EdifCellLookup<T> cellLookup) {
        this(null, cellLookup);
    }

    public CurrentInstanceCommand(XDCConstraints constraints, EdifCellLookup<T> cellLookup) {
        this.constraints = constraints;
        this.cellLookup = cellLookup;
    }

    @Override
    public void cmdProc(Interp interp, TclObject[] argv) throws TclException {
        List<UnsupportedConstraintElement> recorded = null;
        String scopeBefore = null;
        if (constraints != null) {
            scopeBefore = cellLookup.isScopeValid() ? cellLookup.getCurrentInstanceFinalName() : null;
            // Capture under the pre-transition scope so object arguments stringify relative to it
            recorded = UnsupportedConstraintElement.commandToUnsupportedConstraints(interp, argv, cellLookup);
        }
        applyScopeChange(interp, argv);
        if (recorded != null) {
            String scopeAfter = cellLookup.isScopeValid() ? cellLookup.getCurrentInstanceFinalName() : null;
            constraints.addUnsupportedConstraint(recorded, scopeBefore, scopeAfter);
        }
    }

    private void applyScopeChange(Interp interp, TclObject[] argv) throws TclException {
        TclObject arg = null;
        for (int i = 1; i < argv.length; i++) {
            if (TclHashIdentifiedObject.isNonFlagObjectArg(interp, argv[i])) {
                if (arg != null) {
                    cellLookup.setScopeValid(false);
                    interp.resetResult();
                    return;
                }
                arg = argv[i];
                continue;
            }
            String s = argv[i].toString();
            if (s.equals("-quiet") || s.equals("-verbose")) {
                continue;
            }
            if (s.startsWith("-") || arg != null) {
                cellLookup.setScopeValid(false);
                interp.resetResult();
                return;
            }
            arg = argv[i];
        }

        if (arg == null) {
            cellLookup.resetCurrentInstance();
            interp.resetResult();
            return;
        }

        // Check for cell object (e.g. current_instance [get_cells u_sub])
        Optional<DesignObject<T>> unwrapped = DesignObject.unwrapTclObject(interp, arg, cellLookup);
        if (unwrapped.isPresent()) {
            DesignObject<T> d = unwrapped.get();
            if (d instanceof CellObject<?>) {
                List<T> cells = ((CellObject<T>) d).getCells();
                if (cells.size() == 1) {
                    cellLookup.setCurrentInstance(cells.get(0));
                } else {
                    cellLookup.setScopeValid(false);
                }
            } else {
                cellLookup.setScopeValid(false);
            }
            interp.resetResult();
            return;
        }

        String target = arg.toString().trim();
        if (target.isEmpty() || target.equals("/")) {
            cellLookup.resetCurrentInstance();
            interp.resetResult();
            return;
        }
        if (target.equals(".")) {
            interp.resetResult();
            return;
        }
        if (target.startsWith("/")) {
            List<String> segs = new ArrayList<>();
            for (String part : target.substring(1).split(EDIFTools.EDIF_HIER_SEP)) {
                if (part.isEmpty() || part.equals(".")) {
                    continue;
                }
                if (part.equals("..")) {
                    if (!segs.isEmpty()) {
                        segs.remove(segs.size() - 1);
                    }
                    continue;
                }
                segs.add(part);
            }
            if (segs.isEmpty()) {
                cellLookup.resetCurrentInstance();
            } else {
                String abs = String.join(EDIFTools.EDIF_HIER_SEP, segs);
                T found = cellLookup.getInstFromOriginalName(abs);
                if (found != null) {
                    cellLookup.setCurrentInstance(found);
                } else {
                    cellLookup.setScopeValid(false);
                }
            }
            interp.resetResult();
            return;
        }

        if (!cellLookup.isScopeValid()) {
            interp.resetResult();
            return;
        }

        // Normalize relative '.' and '..' against the current instance, then resolve via full-name lookup
        // (supporting flattened EDIF child instances whose local names literally contain '/', without root fallback)
        int upCount = 0;
        List<String> relSegs = new ArrayList<>();
        for (String part : target.split(EDIFTools.EDIF_HIER_SEP)) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (part.equals("..")) {
                if (!relSegs.isEmpty()) {
                    relSegs.remove(relSegs.size() - 1);
                } else {
                    upCount++;
                }
                continue;
            }
            relSegs.add(part);
        }

        T root = cellLookup.getRoot();
        T cur = cellLookup.getCurrentInstance();
        for (int i = 0; i < upCount; i++) {
            T parent = cellLookup.getParent(cur);
            cur = parent != null ? parent : root;
        }

        if (relSegs.isEmpty()) {
            if (cur == null || cur.equals(root)) {
                cellLookup.resetCurrentInstance();
            } else {
                cellLookup.setCurrentInstance(cur);
            }
            interp.resetResult();
            return;
        }

        String baseAbs = (cur == null || cur.equals(root)) ? "" : cellLookup.getAbsoluteOriginalName(cur);
        String relSuffix = String.join(EDIFTools.EDIF_HIER_SEP, relSegs);
        String full = baseAbs.isEmpty() ? relSuffix : baseAbs + EDIFTools.EDIF_HIER_SEP + relSuffix;
        T found = cellLookup.getInstFromOriginalName(full);
        if (found != null) {
            cellLookup.setCurrentInstance(found);
        } else {
            // Relative lookup only: do not fall back to top-level
            cellLookup.setScopeValid(false);
        }
        interp.resetResult();
    }
}
