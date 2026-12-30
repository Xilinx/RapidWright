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

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The options and positional arguments of an XDC command. As in Vivado, an option may be abbreviated. */
public final class XdcOptions {
    private final Map<String, Object> values = new LinkedHashMap<>();
    private final List<Object> positional = new ArrayList<>();
    private final List<String> unknown = new ArrayList<>();
    private final List<Map.Entry<String, Object>> sequence = new ArrayList<>();

    /**
     * @param args The arguments.
     * @param flags The options without a value.
     * @param valued The options with a value.
     */
    public XdcOptions(List<Object> args, String[] flags, String[] valued) {
        for (int i = 0; i < args.size(); i++) {
            Object a = args.get(i);
            String opt = a instanceof String ? (String) a : "";
            if (opt.length() < 2 || opt.charAt(0) != '-' || isNumber(opt)) {
                positional.add(a);
                continue;
            }
            String flag = match(opt, flags);
            String val = match(opt, valued);
            if (val != null && (flag == null || val.equals(opt))) {
                if (i + 1 < args.size()) {
                    add(val, args.get(++i));
                } else {
                    unknown.add(opt);
                }
            } else if (flag != null && val == null || opt.equals(flag)) {
                add(flag, Boolean.TRUE);
            } else {
                unknown.add(opt);
            }
        }
    }

    private void add(String option, Object value) {
        values.put(option, value);
        sequence.add(new AbstractMap.SimpleEntry<>(option, value));
    }

    /** Finds the option that a (possibly abbreviated) option names: an exact or unique prefix match. */
    static String match(String opt, String[] options) {
        String found = null;
        for (String s : options) {
            if (!s.startsWith(opt)) continue;
            if (s.length() == opt.length()) return s;
            if (found != null) return null;
            found = s;
        }
        return found;
    }

    public boolean has(String option) {
        return values.containsKey(option);
    }

    /** @return The value of an option (the last one, if given several times), or null. */
    public Object get(String option) {
        return values.get(option);
    }

    public List<Object> getPositional() {
        return positional;
    }

    /** @return The options that are none, or not a unique prefix of one, of the command, or that lack their value. */
    public List<String> getUnknown() {
        return unknown;
    }

    /** @return All options and their values in the order given, for those that may be given several times. */
    public List<Map.Entry<String, Object>> getSequence() {
        return sequence;
    }

    static boolean isNumber(String s) {
        char c = s.isEmpty() ? 0 : s.charAt(s.length() - 1);
        if (!Character.isDigit(c) && c != '.') return false;
        try {
            Double.parseDouble(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
