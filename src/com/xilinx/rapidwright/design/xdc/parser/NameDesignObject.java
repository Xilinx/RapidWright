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

public class NameDesignObject<T> extends DesignObject<T> {
    private final ObjType type;
    private final List<String> objects;

    public NameDesignObject(ObjType type, List<String> objects) {
        this.type = type;
        this.objects = objects;
    }

    @Override
    public String toString() {
        return "DesignObjects{" +
                "type='" + type + '\'' +
                ", objects=" + objects +
                '}';
    }

    public String toXdc() {
        return UnsupportedConstraintElement.toXdc(toUnsupportedConstraintElement());
    }

    @Override
    public Stream<UnsupportedConstraintElement> toUnsupportedConstraintElement() {
        if (objects == null) {
            return Stream.of(
                    new UnsupportedConstraintElement.SyntaxConstraintElement("["),
                    new UnsupportedConstraintElement.NameConstraintElement(type.getXdcCommand()),
                    new UnsupportedConstraintElement.SyntaxConstraintElement("]")
                    );
        }

        if (type == ObjType.Cell) {
            List<QueryItem> items = new ArrayList<>(objects.size());
            for (String obj : objects) {
                items.add(QueryItem.forCell(obj));
            }
            return Stream.of(new DesignObjectQueryElement(QueryKind.CELL, items, ""));
        }

        String formatted = XDCTools.formatObjectQuery(
                type.getXdcCommand(),
                objects,
                type == ObjType.Pin || type == ObjType.Port
        );
        return Stream.of(new UnsupportedConstraintElement.SyntaxConstraintElement(formatted));
    }

    public ObjType getType() {
        return type;
    }

    public List<String> getObjects() {
        return objects;
    }

    public String requireOneObject() {
        if (objects.size()!=1) {
            throw new RuntimeException("requiring one object but got: "+objects);
        }
        return objects.get(0);
    }
}
