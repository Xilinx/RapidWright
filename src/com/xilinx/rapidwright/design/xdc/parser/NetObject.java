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
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryItem;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryKind;
import com.xilinx.rapidwright.edif.EDIFHierNet;

/**
 * Tcl representation of a list of resolved {@link EDIFHierNet} objects.
 *
 * @param <T> the cell representation
 */
public class NetObject<T> extends DesignObject<T> {
    private final List<EDIFHierNet> nets;
    private final String scope;

    public NetObject(List<EDIFHierNet> nets) {
        this(nets, null);
    }

    public NetObject(List<EDIFHierNet> nets, EdifCellLookup<? super T> cellLookup) {
        this.nets = nets;
        this.scope = cellLookup != null ? cellLookup.getCurrentInstanceFinalName() : "";
    }

    public List<EDIFHierNet> getNets() {
        return nets;
    }

    private String effectiveScope(String activeScope) {
        return activeScope != null ? activeScope : scope;
    }

    @Override
    public String toXdc() {
        return toXdc(scope);
    }

    @Override
    public String toXdc(String activeScope) {
        String effective = effectiveScope(activeScope);
        return UnsupportedConstraintElement.toXdc(toUnsupportedConstraintElement(effective), effective);
    }

    @Override
    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement() {
        return toUnsupportedConstraintElement(scope);
    }

    @Override
    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement(String activeScope) {
        String effective = effectiveScope(activeScope);
        List<QueryItem> items = new ArrayList<>(nets.size());
        for (EDIFHierNet net : nets) {
            items.add(QueryItem.forNet(net.getHierarchicalNetName()));
        }
        return Stream.of(new DesignObjectQueryElement(QueryKind.NET, items, effective));
    }

    @Override
    public String toString() {
        return nets.toString();
    }
}
