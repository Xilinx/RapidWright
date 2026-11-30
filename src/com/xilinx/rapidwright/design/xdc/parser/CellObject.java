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
import java.util.List;
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryItem;
import com.xilinx.rapidwright.design.xdc.UnsupportedConstraintElement.DesignObjectQueryElement.QueryKind;

/**
 * Tcl representation of a list of cells
 * @param <T> the cell representation
 */
public class CellObject<T> extends DesignObject<T> {
    private final List<T> cells;
    private final EdifCellLookup<? super T> cellLookup;
    private final String scope;

    public CellObject(List<T> cells, EdifCellLookup<? super T> cellLookup) {
        this.cells = cells;
        this.cellLookup = cellLookup;
        this.scope = cellLookup != null ? cellLookup.getCurrentInstanceFinalName() : "";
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
        List<QueryItem> items = new ArrayList<>(cells.size());
        for (T cell : cells) {
            items.add(QueryItem.forCell(cellLookup.getAbsoluteFinalName(cell)));
        }
        return Stream.of(new DesignObjectQueryElement(QueryKind.CELL, items, effective));
    }

    public List<T> getCells() {
        return cells;
    }

    @Override
    public String toString() {
        return cells.toString();
    }
}
