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
package com.xilinx.rapidwright.design.xdc;

import com.xilinx.rapidwright.edif.EDIFCellInst;
import com.xilinx.rapidwright.edif.EDIFHierCellInst;

/**
 * An instance of a hierarchical cell in which objects of a query are, or the top cell. Without a netlist it is only a
 * name.
 */
final class Scope {
    /** The instance it is in, or null for the top cell */
    final Scope parent;
    final EDIFCellInst inst;
    private EDIFHierCellInst hier;
    private String name;

    Scope(Scope parent, EDIFCellInst inst) {
        this.parent = parent;
        this.inst = inst;
    }

    /** A scope without a netlist */
    static Scope ofName(String name) {
        Scope s = new Scope(null, null);
        s.name = name;
        return s;
    }

    static Scope of(EDIFHierCellInst hier) {
        EDIFHierCellInst up = hier.isTopLevelInst() ? null : hier.getParent();
        Scope s = new Scope(up == null ? null : of(up), hier.getInst());
        s.hier = hier;
        return s;
    }

    /** @return The full name, "" for the top cell. */
    String name() {
        if (name == null) name = parent == null ? "" : parent.nameOf(inst.getName());
        return name;
    }

    /** @return The full name of an object in this scope. */
    String nameOf(String local) {
        return name().isEmpty() ? local : name() + "/" + local;
    }

    /** Whether it is the same instance: another one can have the same name (u/v may be an instance beside u). */
    @Override
    public boolean equals(Object o) {
        if (!(o instanceof Scope) || !name().equals(((Scope) o).name())) return false;
        Scope a = this;
        Scope b = (Scope) o;
        for (; a != b && a != null && b != null && a.inst == b.inst; a = a.parent) b = b.parent;
        return a == b;
    }

    @Override
    public int hashCode() {
        return name().hashCode();
    }

    EDIFHierCellInst hier() {
        if (hier == null) hier = parent == null ? EDIFHierCellInst.createTopInst(inst) : parent.hier().getChild(inst);
        return hier;
    }
}
