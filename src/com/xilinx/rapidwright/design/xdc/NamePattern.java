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

import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A name pattern of an object query, a glob ('*' and '?' wildcards, any other character is itself, as in Vivado) or a
 * regular expression, matching whole names.
 * <p>
 * It is an automaton whose states are built as they are met, so a hierarchical name is matched level by level: the
 * state after an instance's name serves everything in it. Each state has the character pairs that every name accepted
 * from there still has ({@link #needed}): most names are rejected by comparing them to the pairs of the name
 * ({@link #pairs}), without reading it. Not thread-safe.
 */
final class NamePattern {
    /** The state from which no name matches */
    static final int DEAD = -1;
    /**
     * The character to put between the levels of a hierarchical name that wildcards are not to match across. A '/' in
     * a pattern matches it, as it matches a '/' in a name (of a flattened hierarchy), which wildcards do match.
     */
    static final char LEVEL = '\u0000';
    /** In {@link #pairs}: the name has a '/' */
    static final long SLASH = 1L << 63;

    /** The most nodes of a pattern (a repetition such as {1000} is not supported) */
    private static final int MAX_NODES = 1 << 12;
    private static final int ASCII = 128;

    /** The kinds of nodes: a character, a character of a set, any character, a fork (to next and other), the end */
    private static final int CHAR = 0, SET = 1, ANY = 2, FORK = 3, END = 4;

    private final String text;
    private final boolean nocase;
    private String literal;
    /** The regular expression, if it has look-around, which the nodes do not have: they match more names then */
    private Pattern exact;

    // The nodes
    private int n;
    private int[] kind = new int[16];
    private int[] next = new int[16];
    private int[] other = new int[16];
    private char[] ch = new char[16];
    private BitSet[] set;
    private final int first;
    private long[] pairsFrom;

    // The states: sets of nodes
    private final Map<BitSet, Integer> stateOf = new HashMap<>();
    private BitSet[] nodes = new BitSet[4];
    private long[] needs = new long[4];
    /** The state after each character from each state, plus 2, or 0 if not known yet */
    private int[][] step = new int[4][];
    /** The state from which any name matches, and ends in it again (after the '*' at the end of a pattern) */
    private int anything = DEAD;

    /** The regular expression being read, and the position in it */
    private int p;

    private NamePattern(String text, boolean regexp, boolean nocase) {
        this.text = text;
        this.nocase = nocase;
        int end = node(END, -1);
        if (regexp) {
            set = new BitSet[16];
            first = alternatives(end);
            if (p < text.length()) throw new IllegalArgumentException(text);
            if (exact != null && nocase) exact = Pattern.compile(text, Pattern.CASE_INSENSITIVE);
        } else {
            int f = end;
            boolean wild = false;
            for (int i = text.length() - 1; i >= 0; i--) {
                char c = text.charAt(i);
                wild |= c == '*' || c == '?';
                f = c == '*' ? star(f) : c == '?' ? node(ANY, f) : character(c, f);
            }
            first = f;
            if (!wild) literal = text;
        }
        start();
    }

    /** What either of two patterns matches */
    private NamePattern(NamePattern a, NamePattern b) {
        text = "";
        nocase = a.nocase;
        set = new BitSet[16];
        node(END, -1);
        first = fork(add(a), add(b));
        start();
    }

    /** Adds the nodes of a pattern, and gives its first one. */
    private int add(NamePattern p) {
        // (its node 0 is the end, as that of this one)
        int by = n - 1;
        for (int i = 1; i < p.n; i++) {
            int k = node(p.kind[i], p.next[i] == 0 ? 0 : p.next[i] + by);
            other[k] = p.other[i] == 0 ? 0 : p.other[i] + by;
            ch[k] = p.ch[i];
            if (p.set != null) set[k] = p.set[i];
        }
        return p.first == 0 ? 0 : p.first + by;
    }

    /** Makes the first state, with all nodes known. */
    private void start() {
        // The pairs needed from each node: those of all its ways to the end (the greatest solution)
        pairsFrom = new long[n];
        Arrays.fill(pairsFrom, -1);
        pairsFrom[0] = 0;
        for (boolean changed = true; changed; ) {
            changed = false;
            for (int i = 0; i < n; i++) {
                if (kind[i] == END) continue;
                int j = next[i];
                long v = pairsFrom[j];
                if (kind[i] == FORK) {
                    v &= pairsFrom[other[i]];
                } else if (!nocase && kind[i] == CHAR && kind[j] == CHAR && ch[i] != '/' && ch[j] != '/') {
                    v |= pair(ch[i], ch[j]);
                }
                if (v != pairsFrom[i]) {
                    pairsFrom[i] = v;
                    changed = true;
                }
            }
        }
        BitSet s = new BitSet();
        enter(s, first);
        state(s);
    }

    static NamePattern glob(String glob) {
        return new NamePattern(glob, false, false);
    }

    /** @return The pattern of a regular expression, or null if not valid (or with references or flags). */
    static NamePattern regexp(String regexp, boolean nocase) {
        try {
            return new NamePattern(regexp, true, nocase);
        } catch (IllegalArgumentException | StringIndexOutOfBoundsException e) {
            return null;
        }
    }

    /** @return Whether this is the pattern of a text. */
    boolean is(String text, boolean regexp, boolean nocase) {
        return this.text.equals(text) && regexp == (set != null) && nocase == this.nocase;
    }

    /** @return The pattern of what either of two matches, or null if they differ in whether case matters. */
    static NamePattern either(NamePattern a, NamePattern b) {
        return a.nocase == b.nocase && a.n + b.n < MAX_NODES ? new NamePattern(a, b) : null;
    }

    // ------------------------------------------------------------------------------------------
    // Reading a pattern. Nodes are made from the end of the pattern to its start: each function gets the node that
    // follows what it reads and returns the first node of it.
    // ------------------------------------------------------------------------------------------

    private int node(int k, int follow) {
        if (n == kind.length) {
            if (n >= MAX_NODES) throw new IllegalArgumentException("too long");
            kind = Arrays.copyOf(kind, n * 2);
            next = Arrays.copyOf(next, n * 2);
            other = Arrays.copyOf(other, n * 2);
            ch = Arrays.copyOf(ch, n * 2);
            if (set != null) set = Arrays.copyOf(set, n * 2);
        }
        kind[n] = k;
        next[n] = follow;
        return n++;
    }

    private int character(char c, int follow) {
        int i = node(CHAR, follow);
        ch[i] = c;
        return i;
    }

    private int fork(int a, int b) {
        int i = node(FORK, a);
        other[i] = b;
        return i;
    }

    private int star(int follow) {
        int f = fork(-1, follow);
        int any = node(ANY, f);
        next[f] = any;
        return f;
    }

    /** alternatives := sequence ('|' sequence)* */
    private int alternatives(int follow) {
        int f = sequence(follow);
        while (p < text.length() && text.charAt(p) == '|') {
            p++;
            f = fork(f, sequence(follow));
        }
        return f;
    }

    /** sequence := (item ('*' | '+' | '?' | '{' bounds '}')? '?'?)*, read twice: its items, then from the last one */
    private int sequence(int follow) {
        int[] items = new int[8];
        int k = 0;
        int f = follow;
        while (p < text.length() && text.charAt(p) != '|' && text.charAt(p) != ')') {
            if (k == items.length) items = Arrays.copyOf(items, k * 2);
            items[k++] = p;
            skipItem();
            bounds();
        }
        int end = p;
        while (--k >= 0) {
            p = items[k];
            skipItem();
            int b = bounds();
            int min = b >>> 16;
            int max = b & 0xffff;
            if (max == 0xffff) {
                // As often as it matches: a loop
                int loop = fork(-1, f);
                int body = item(items[k], loop);
                next[loop] = body;
                f = loop;
            } else {
                int after = f;
                for (int i = min; i < max; i++) f = fork(item(items[k], f), after);
            }
            for (int i = 0; i < min; i++) f = item(items[k], f);
        }
        p = end;
        return f;
    }

    private void skipItem() {
        char c = text.charAt(p++);
        if (c == '\\') {
            p++;
        } else if (c == '[') {
            set();
        } else if (c == '(') {
            for (int depth = 1; depth > 0; ) {
                c = text.charAt(p++);
                if (c == '\\') {
                    p++;
                } else if (c == '[') {
                    set();
                } else {
                    depth += c == '(' ? 1 : c == ')' ? -1 : 0;
                }
            }
        } else if (c == '*' || c == '+' || c == '?') {
            throw new IllegalArgumentException(text);
        }
    }

    /** Reads how often the item before p may be repeated: the least number times 65536 plus the greatest one */
    private int bounds() {
        char c = p < text.length() ? text.charAt(p) : 0;
        int b;
        if (c == '*') {
            b = 0xffff;
        } else if (c == '+') {
            b = 1 << 16 | 0xffff;
        } else if (c == '?') {
            b = 1;
        } else if (c == '{') {
            int e = text.indexOf('}', p);
            String[] f = text.substring(p + 1, e).split(",", 2);
            int min = Integer.parseInt(f[0]);
            int max = f.length == 1 ? min : f[1].isEmpty() ? 0xffff : Integer.parseInt(f[1]);
            if (min >= MAX_NODES || max != 0xffff && (max < min || max >= MAX_NODES)) {
                throw new IllegalArgumentException(text);
            }
            b = min << 16 | max;
            p = e;
        } else {
            return 1 << 16 | 1;
        }
        p++;
        // A lazy quantifier matches the same names
        if (p < text.length() && text.charAt(p) == '?') p++;
        return b;
    }

    /** item := '(' alternatives ')' | '[' set ']' | '.' | '^' | '$' | character */
    private int item(int at, int follow) {
        p = at;
        char c = text.charAt(p++);
        switch (c) {
            case '(': {
                if (text.startsWith("?:", p)) {
                    p += 2;
                } else if (text.startsWith("?=", p) || text.startsWith("?!", p) || text.startsWith("?<=", p)
                        || text.startsWith("?<!", p)) {
                    if (exact == null) exact = Pattern.compile(text);
                    p = at;
                    skipItem();
                    return follow;
                } else if (text.charAt(p) == '?') {
                    throw new IllegalArgumentException(text);
                }
                int f = alternatives(follow);
                if (text.charAt(p++) != ')') throw new IllegalArgumentException(text);
                return f;
            }
            case '[':
                return set(set(), follow);
            case '.':
                return node(ANY, follow);
            case '^':
                if (at != 0) throw new IllegalArgumentException(text);
                return follow;
            case '$':
                // The end of the name: nothing but the end of the pattern may follow
                if (kind[follow] != END) throw new IllegalArgumentException(text);
                return follow;
            case '\\': {
                BitSet s = escape(text.charAt(p));
                if (text.charAt(p) >= '1' && text.charAt(p) <= '9') {
                    // What a group matched (with two digits, Java and Tcl may read it differently)
                    if (p + 1 < text.length() && Character.isDigit(text.charAt(p + 1))) {
                        throw new IllegalArgumentException(text);
                    }
                    if (exact == null) exact = Pattern.compile(text);
                    return star(follow);
                }
                return s == null ? character(escaped(text.charAt(p)), follow) : set(s, follow);
            }
            default:
                return character(c, follow);
        }
    }

    private int set(BitSet s, int follow) {
        int i = node(SET, follow);
        set[i] = s;
        return i;
    }

    /** The set of an escape such as \d, or null for that of a character */
    private static BitSet escape(char c) {
        BitSet s = new BitSet();
        char k = Character.toLowerCase(c);
        if (k == 'd' || k == 'w') s.set('0', '9' + 1);
        if (k == 'w') {
            s.set('a', 'z' + 1);
            s.set('A', 'Z' + 1);
            s.set('_');
        }
        if (k == 's') {
            s.set('\t', '\r' + 1);
            s.set(' ');
        }
        if (s.isEmpty()) return null;
        if (c != k) s.flip(0, Character.MAX_VALUE + 1);
        return s;
    }

    private char escaped(char c) {
        if (c == 't') return '\t';
        if (c == 'n') return '\n';
        if (Character.isLetterOrDigit(c)) throw new IllegalArgumentException(text);
        return c;
    }

    /** Reads a set after its '[' */
    private BitSet set() {
        BitSet s = new BitSet();
        boolean not = text.charAt(p) == '^';
        if (not) p++;
        for (int start = p; text.charAt(p) != ']' || p == start; ) {
            char c = text.charAt(p++);
            if (c == '\\') {
                BitSet e = escape(text.charAt(p));
                if (e != null) {
                    s.or(e);
                    p++;
                    continue;
                }
                c = escaped(text.charAt(p++));
            } else if (c == '[' || c == '&' && text.charAt(p) == '&') {
                // (a set in a set or a named class, which Java and Tcl read differently)
                throw new IllegalArgumentException(text);
            }
            char to = c;
            if (text.charAt(p) == '-' && text.charAt(p + 1) != ']') {
                to = text.charAt(p + 1);
                p += 2;
                if (to == '\\') to = escaped(text.charAt(p++));
                if (to < c) throw new IllegalArgumentException(text);
            }
            s.set(c, to + 1);
        }
        p++;
        if (nocase) {
            for (int c = 'A'; c <= 'Z'; c++) {
                if (s.get(c) || s.get(c + 32)) s.set(c);
                if (s.get(c)) s.set(c + 32);
            }
        }
        if (not) s.flip(0, Character.MAX_VALUE + 1);
        return s;
    }

    // ------------------------------------------------------------------------------------------
    // Matching
    // ------------------------------------------------------------------------------------------

    /** @return The one name the pattern matches, or null if it has wildcards or is a regular expression. */
    String literal() {
        return literal;
    }

    /** @return Whether the pattern matches every name. */
    boolean isAll() {
        return exact == null && isAll(first);
    }

    /** @return Whether the names that reach an accepting state match, or only {@link #matches} tells. */
    boolean isExact() {
        return exact == null;
    }

    private boolean isAll(int i) {
        return kind[i] == FORK && kind[other[i]] == END && kind[next[i]] == ANY && next[next[i]] == i;
    }

    /** @return The text of a pattern up to the last '/' before its first wildcard, "" if none. */
    String literalPath() {
        StringBuilder sb = new StringBuilder();
        int path = 0;
        for (int i = first; !nocase && kind[i] == CHAR; i = next[i]) {
            if (ch[i] == '/') path = sb.length();
            sb.append(ch[i]);
        }
        return sb.substring(0, path);
    }

    /** @return Whether a whole name matches. */
    boolean matches(String name) {
        if (exact != null) return exact.matcher(name).matches();
        return literal != null ? literal.equals(name) : accepts(run(0, name));
    }

    /** @return Whether the pattern matches a name that ends in a state. */
    boolean accepts(int state) {
        return state != DEAD && nodes[state].get(0);
    }

    /** @return Whether a name that ends with a character may match. */
    boolean mayEndWith(char c) {
        char end = set != null || text.isEmpty() ? '*' : text.charAt(text.length() - 1);
        return end == c || end == '*' || end == '?';
    }

    /** @return The character pairs that what follows a state must have for the pattern to match. */
    long needed(int state) {
        return needs[state];
    }

    /** @return The state after a name, from a state (0 to start with). */
    int run(int state, String name) {
        int s = state;
        for (int i = 0, len = name.length(); i < len && s != DEAD && s != anything; i++) s = step(s, name.charAt(i));
        return s;
    }

    /** @return The state after a number, from a state. */
    int run(int state, int number) {
        int s = number > 9 ? run(state, number / 10) : state;
        return s == DEAD ? DEAD : step(s, (char) ('0' + number % 10));
    }

    /** @return The state after a character, from a state. */
    int step(int state, char c) {
        if (c >= ASCII) return target(state, c);
        int t = step[state][c];
        if (t == 0) step[state][c] = t = target(state, c) + 2;
        return t - 2;
    }

    private int target(int state, char c) {
        BitSet to = new BitSet();
        BitSet from = nodes[state];
        for (int i = from.nextSetBit(0); i >= 0; i = from.nextSetBit(i + 1)) {
            boolean match;
            switch (kind[i]) {
                case CHAR:
                    match = ch[i] == c || c == LEVEL && ch[i] == '/'
                            || nocase && Character.toLowerCase(ch[i]) == Character.toLowerCase(c);
                    break;
                case SET:
                    match = c != LEVEL && set[i].get(c);
                    break;
                case ANY:
                    match = c != LEVEL;
                    break;
                default:
                    match = false;
                    break;
            }
            if (match) enter(to, next[i]);
        }
        return state(to);
    }

    /** Adds a node to a state, or those it forks to */
    private void enter(BitSet s, int i) {
        if (s.get(i)) return;
        s.set(i);
        if (kind[i] == FORK) {
            enter(s, next[i]);
            enter(s, other[i]);
        }
    }

    private int state(BitSet s) {
        if (s.isEmpty()) return DEAD;
        Integer known = stateOf.get(s);
        if (known != null) return known;
        int id = stateOf.size();
        stateOf.put(s, id);
        if (id == nodes.length) {
            nodes = Arrays.copyOf(nodes, id * 2);
            needs = Arrays.copyOf(needs, id * 2);
            step = Arrays.copyOf(step, id * 2);
        }
        step[id] = new int[ASCII];
        long need = -1;
        for (int i = s.nextSetBit(0); i >= 0; i = s.nextSetBit(i + 1)) need &= pairsFrom[i];
        nodes[id] = s;
        needs[id] = need;
        for (int i = s.nextSetBit(0); i >= 0 && s.cardinality() == 3; i = s.nextSetBit(i + 1)) {
            if (isAll(i)) anything = id;
        }
        return id;
    }

    private static long pair(char a, char b) {
        // Those of an index such as [12] get bits of their own, as the names of the pins of wide buses have them all
        if (b == ']') return 1L << 61;
        if (b >= '0' && b <= '9') {
            if (a == '[') return 1L << 60;
            if (a >= '0' && a <= '9') return 1L << 59;
        }
        return 1L << Math.min((a * 31 + b) * 0x9E3779B1 >>> 26, 58);
    }

    /** @return The character pairs of a name, each as one bit of a hash, and {@link #SLASH}. */
    static long pairs(String name) {
        long v = 0;
        int len = name.length();
        if (len == 0) return 0;
        char a = name.charAt(0);
        for (int i = 1; i < len; i++) {
            char b = name.charAt(i);
            v |= b == '/' ? SLASH : pair(a, b);
            a = b;
        }
        return v;
    }

    /** The pairs that the index of a bit of a bus has, or some more */
    static final long INDEX = pairs("[00]");

    /** @return The pairs of the name of a bus and of its bits, "name[left]" to "name[right]", or some more. */
    static long pairsOfBus(String bus) {
        return pairs(bus) | INDEX | (bus.isEmpty() ? 0 : pair(bus.charAt(bus.length() - 1), '['));
    }

    @Override
    public String toString() {
        return text;
    }
}
