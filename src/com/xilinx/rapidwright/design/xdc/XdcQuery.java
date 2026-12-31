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

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

/**
 * An object query in an XDC file, e.g. {@code [get_cells -hier *_sync_reg]}, as the list of the objects it returns. It
 * is evaluated when the list is first read, so a command whose objects nobody asks for costs little.
 */
public final class XdcQuery extends AbstractList<XdcObject> {
    final String command;
    /** The arguments: strings, queries, and lists and {@link XdcText}s of them */
    final List<Object> args;
    /** The current instance of the query */
    final Scope scope;
    /** The index of the top-level command it is in */
    final int index;
    private final XdcQueries queries;
    private List<XdcObject> objects;
    private XdcException error;
    /** What stands for it in the key of another query, if it is one of {@link XdcQueries#query} that is kept */
    Object key;
    /** What there was to warn about in the evaluation */
    final List<String> warnings = new ArrayList<>(0);

    XdcQuery(XdcQueries queries, String command, List<Object> args, Scope scope, int index) {
        this.queries = queries;
        this.command = command;
        this.args = args;
        this.scope = scope;
        this.index = index;
    }

    /**
     * @return The objects.
     * @throws XdcException If the query is not valid or not supported.
     */
    List<XdcObject> objects() {
        if (error != null) throw error;
        if (objects == null) {
            try {
                objects = queries.evaluate(this);
            } catch (XdcException e) {
                error = e;
                if (e.detail != null) warnings.add(e.detail);
                throw e;
            }
        }
        return objects;
    }

    @Override
    public XdcObject get(int i) {
        return objects().get(i);
    }

    @Override
    public int size() {
        return objects().size();
    }
}
