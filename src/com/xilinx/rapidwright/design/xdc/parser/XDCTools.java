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
import java.util.function.Function;

import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;

public class XDCTools {
    public static boolean stringNeedsBraces(String s) {
        return s.contains(" ") || s.contains("*") || s.contains("$");
    }
    public static String braceEnclosedIfNeeded(String s) {
        if (stringNeedsBraces(s)) {
            return '{'+s+'}';
        }
        return s;
    }

    /**
     * Checks whether a name has characters that Tcl would substitute or split a word on. Unlike
     * {@link #stringNeedsBraces(String)}, which is given strings that may hold a command
     * substitution meant to be evaluated, such as {@code [get_cells a]/b}, this counts
     * {@code [ ]} as part of the name, as in {@code data_reg[0]}.
     *
     * @param name The name.
     * @return True if the name has to be quoted to be read back as itself.
     */
    public static boolean nameNeedsQuoting(String name) {
        if (name.isEmpty() || stringNeedsBraces(name)) return true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || TCL_SPECIAL.indexOf(c) >= 0) return true;
        }
        return false;
    }

    /**
     * Checks whether a pin/port name needs quoting as a single Tcl word, allowing numeric bus
     * indices such as {@code reg[0]/C} to remain unbraced (matching Vivado and
     * {@link com.xilinx.rapidwright.design.xdc.XDCParser}'s bracket resolver) while quoting
     * non-numeric brackets, {@code $}, whitespace, braces, backslashes, quotes, semicolons,
     * wildcards, and empty strings.
     *
     * @param name The pin or port name.
     * @return True if the name must be quoted to be read back as itself.
     */
    public static boolean pinNameNeedsQuoting(String name) {
        if (name.isEmpty()) return true;
        int len = name.length();
        for (int i = 0; i < len; i++) {
            char c = name.charAt(i);
            if (c == '[') {
                int j = i + 1;
                while (j < len && name.charAt(j) >= '0' && name.charAt(j) <= '9') {
                    j++;
                }
                if (j == i + 1 || j >= len || name.charAt(j) != ']') {
                    return true;
                }
                i = j;
                continue;
            }
            if (c == ']' || Character.isWhitespace(c) || c == '*' || TCL_SPECIAL.indexOf(c) >= 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks whether a name can appear safely as an element inside a flat braced Tcl list
     * {@code {a b c}} without splitting, list-quoting, or brace/backslash ambiguity.
     *
     * @param name The element string.
     * @return True if the string is non-empty and contains no whitespace, braces, backslashes, or
     *         double quotes.
     */
    public static boolean isSimpleTclListElement(String name) {
        if (name.isEmpty()) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || c == '{' || c == '}' || c == '\\' || c == '"') {
                return false;
            }
        }
        return true;
    }

    /**
     * Writes a name as a single Tcl word that reads back as the name itself. It is left as it is
     * if it needs no quoting ({@link #nameNeedsQuoting(String)}). Otherwise it is braced, as Vivado
     * writes such names, unless it has braces or backslashes of its own, in which case each
     * special character is escaped with a backslash instead.
     *
     * @param name The name, such as a hierarchical cell name.
     * @return The name as a Tcl word.
     */
    public static String quotedName(String name) {
        if (!nameNeedsQuoting(name)) return name;
        if (name.indexOf('{') < 0 && name.indexOf('}') < 0 && name.indexOf('\\') < 0
                && name.indexOf('\n') < 0 && name.indexOf('\r') < 0) {
            return '{' + name + '}';
        }
        StringBuilder sb = new StringBuilder(name.length() + 8);
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else {
                if (Character.isWhitespace(c) || TCL_SPECIAL.indexOf(c) >= 0) {
                    sb.append('\\');
                }
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Formats an object getter call such as {@code [get_cells ...]}, {@code [get_pins ...]}, or
     * {@code [get_nets ...]} with safe Tcl quoting/list encoding for all names.
     *
     * @param command              The getter command name (e.g. {@code "get_cells"}).
     * @param names                The object names in the collection.
     * @param allowNumericBrackets Whether single-item numeric bus indices (e.g. {@code reg[0]/C})
     *                             may remain unbraced.
     * @return The formatted Tcl command substitution string.
     */
    public static String formatObjectQuery(String command, List<String> names, boolean allowNumericBrackets) {
        if (names.isEmpty()) {
            return "[" + command + " [list]]";
        }
        boolean allSimple = true;
        for (String name : names) {
            if (!isSimpleTclListElement(name)) {
                allSimple = false;
                break;
            }
        }
        if (!allSimple) {
            StringBuilder sb = new StringBuilder();
            sb.append('[').append(command).append(" [list");
            for (String name : names) {
                sb.append(' ').append(quotedName(name));
            }
            return sb.append("]]").toString();
        }
        if (names.size() == 1) {
            String only = names.get(0);
            boolean needsQuote = allowNumericBrackets ? pinNameNeedsQuoting(only) : nameNeedsQuoting(only);
            return "[" + command + " " + (needsQuote ? quotedName(only) : only) + "]";
        }
        return "[" + command + " {" + String.join(" ", names) + "}]";
    }

    /**
     * Formats a single-object getter such as {@code [get_cells {name}]} or {@code [get_nets {name}]},
     * falling back to {@code [list ...]} when {@code name} cannot safely appear inside a flat braced list.
     *
     * @param command The getter command name (e.g. {@code "get_cells"} or {@code "get_nets"}).
     * @param name    The single object name.
     * @return The formatted Tcl command substitution string.
     */
    public static String formatSingleBracedObjectQuery(String command, String name) {
        if (isSimpleTclListElement(name)) {
            return "[" + command + " {" + name + "}]";
        }
        return "[" + command + " [list " + quotedName(name) + "]]";
    }

    /**
     * Reads a Tcl word as written in a constraint file: without the braces or double quotes
     * around it, and with any backslash escapes resolved. The reverse of
     * {@link #quotedName(String)}.
     *
     * @param word The word, such as the argument of {@code current_instance}.
     * @return The value of the word.
     */
    public static String unquotedName(String word) {
        int len = word.length();
        if (len >= 2 && word.charAt(0) == '{' && word.charAt(len - 1) == '}') {
            return word.substring(1, len - 1);
        }
        if (len >= 2 && word.charAt(0) == '"' && word.charAt(len - 1) == '"') {
            word = word.substring(1, len - 1);
        }
        return word.replaceAll("\\\\(.)", "$1");
    }

    /**
     * Splits the arguments of a Tcl command into words, as Tcl does: a word in braces or double
     * quotes, or with a backslash before a space, can hold whitespace, and a command substitution
     * in square brackets is part of the word it is in. Each word is returned as written, quoting
     * included, for {@link #unquotedName(String)} to read.
     *
     * @param args The arguments, without the command name.
     * @return The words.
     */
    public static List<String> splitWords(String args) {
        List<String> words = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        int braces = 0;
        int brackets = 0;
        boolean quoted = false;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == '\\' && i + 1 < args.length()) {
                word.append(c).append(args.charAt(++i));
                continue;
            }
            if (Character.isWhitespace(c) && braces == 0 && brackets == 0 && !quoted) {
                if (word.length() > 0) {
                    words.add(word.toString());
                    word.setLength(0);
                }
                continue;
            }
            if (c == '{' && !quoted) {
                braces++;
            } else if (c == '}' && braces > 0 && !quoted) {
                braces--;
            } else if (c == '[' && braces == 0) {
                brackets++;
            } else if (c == ']' && braces == 0 && brackets > 0) {
                brackets--;
            } else if (c == '"' && braces == 0 && brackets == 0
                    && (quoted || word.length() == 0)) {
                quoted = !quoted;
            }
            word.append(c);
        }
        if (word.length() > 0) {
            words.add(word.toString());
        }
        return words;
    }

    /**
     * Parses a Tcl pattern argument (scalar or Tcl list) into individual pattern strings using
     * {@link TclList#getElements(Interp, TclObject)}. When {@code patternArg} is {@code null}, returns a singleton
     * list containing {@code defaultPattern} (or an empty list if {@code defaultPattern} is {@code null}). If
     * {@code patternArg} is not a syntactically valid Tcl list (e.g. a raw regular expression containing an unbalanced
     * brace), falls back to treating its raw string value as a single pattern.
     */
    static List<String> extractPatterns(Interp interp, TclObject patternArg, String defaultPattern) {
        if (patternArg == null) {
            return defaultPattern == null ? Collections.emptyList() : Collections.singletonList(defaultPattern);
        }
        if (TclHashIdentifiedObject.isWrappedObject(patternArg)) {
            // Avoid shimmering a wrapped object handle in-place into a TclList
            String raw = patternArg.toString();
            return raw.isEmpty() ? Collections.emptyList() : Collections.singletonList(raw);
        }
        try {
            TclObject[] elems = TclList.getElements(interp, patternArg);
            List<String> out = new ArrayList<>(elems.length);
            for (TclObject elem : elems) {
                String s = elem.toString();
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
            return out;
        } catch (TclException e) {
            String raw = patternArg.toString();
            return raw.isEmpty() ? Collections.emptyList() : Collections.singletonList(raw);
        }
    }

    /**
     * Sorts {@code items} in-place in ascending lexicographic order of {@code keyExtractor.apply(item)},
     * computing each element's sort key at most once (Schwartzian transform) instead of O(log N) times
     * during comparisons. Preserves the relative order of elements with equal keys (stable sort).
     */
    static <E> void sortByKey(List<E> items, Function<E, String> keyExtractor) {
        int n = items.size();
        if (n <= 1) {
            return;
        }
        @SuppressWarnings("unchecked")
        KeyedItem<E>[] keyed = new KeyedItem[n];
        for (int i = 0; i < n; i++) {
            E item = items.get(i);
            keyed[i] = new KeyedItem<>(keyExtractor.apply(item), item);
        }
        Arrays.sort(keyed);
        for (int i = 0; i < n; i++) {
            items.set(i, keyed[i].item);
        }
    }

    private static final class KeyedItem<E> implements Comparable<KeyedItem<E>> {
        final String key;
        final E item;

        KeyedItem(String key, E item) {
            this.key = key;
            this.item = item;
        }

        @Override
        public int compareTo(KeyedItem<E> other) {
            return this.key.compareTo(other.key);
        }
    }

    /** Characters, besides whitespace, that Tcl gives a meaning to within a word */
    private static final String TCL_SPECIAL = "[]{}$\\\";";
}
