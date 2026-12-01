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

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Parser and evaluator for Vivado {@code -filter} expressions on design objects (cells, nets, pins).
 * <p>
 * Supports {@code &&}, {@code ||}, {@code !}, parentheses, boolean properties ({@code IS_LEAF}, {@code !IS_LEAF}),
 * and string comparison operators {@code ==}, {@code !=}, {@code =~}, {@code !~}. When {@code regexp} is false,
 * {@code =~} and {@code !~} perform case-sensitive wildcard matching ({@code *}, {@code ?}, with SDC backslash
 * escapes). When {@code regexp} is true, they perform anchored regular expression matching (case-insensitive if
 * {@code nocase} is true).
 * <p>
 * Expressions referencing unsupported properties or unsupported syntax return {@code null} from
 * {@link #parse(String, Set, boolean, boolean)} so callers can fail closed.
 */
final class FilterExpression {

    private interface Node {
        boolean eval(Function<String, String> props);
    }

    private final Node root;
    private final boolean requiresDirectionOut;

    private FilterExpression(Node root, boolean requiresDirectionOut) {
        this.root = root;
        this.requiresDirectionOut = requiresDirectionOut;
    }

    boolean test(Function<String, String> props) {
        return root.eval(props);
    }

    /**
     * @return True if every object accepted by this filter must have {@code DIRECTION == OUT} (for fast-path leaf
     *         driver queries on high-fanout nets).
     */
    boolean requiresDirectionOut() {
        return requiresDirectionOut;
    }

    /**
     * Parses a Vivado {@code -filter} expression.
     *
     * @param expr The expression string.
     * @param supportedProps Set of property names supported for this object type.
     * @param regexp Whether {@code =~} / {@code !~} use regular expressions.
     * @param nocase Whether regular expression matching is case-insensitive (only applies when {@code regexp} is true).
     * @return The parsed expression, or {@code null} if the expression uses unsupported syntax or properties.
     */
    static FilterExpression parse(String expr, Set<String> supportedProps, boolean regexp, boolean nocase) {
        if (expr == null) {
            return null;
        }
        Parser p = new Parser(expr, supportedProps, regexp, nocase);
        Node n = p.parseOr();
        p.skipWs();
        if (n == null || p.pos != p.len) {
            return null;
        }
        return new FilterExpression(n, p.mustBeDirectionOut(n));
    }

    /**
     * @return If every object accepted by this filter must have {@code PARENT == v} for some {@code v} in a finite
     *         set, returns that set of required parent names; otherwise returns {@code null}.
     */
    Set<String> extractRequiredParentEquals() {
        return extractRequiredEquals(root, "PARENT");
    }

    private static Set<String> extractRequiredEquals(Node n, String propName) {
        if (n instanceof CompareNode) {
            CompareNode c = (CompareNode) n;
            if (propName.equals(c.prop) && "==".equals(c.op)) {
                return Collections.singleton(c.expected);
            }
            return null;
        }
        if (n instanceof AndNode) {
            AndNode a = (AndNode) n;
            Set<String> left = extractRequiredEquals(a.left, propName);
            Set<String> right = extractRequiredEquals(a.right, propName);
            if (left == null) return right;
            if (right == null) return left;
            Set<String> inter = new HashSet<>(left);
            inter.retainAll(right);
            return inter;
        }
        if (n instanceof OrNode) {
            OrNode o = (OrNode) n;
            Set<String> left = extractRequiredEquals(o.left, propName);
            Set<String> right = extractRequiredEquals(o.right, propName);
            if (left == null || right == null) return null;
            Set<String> union = new HashSet<>(left);
            union.addAll(right);
            return union;
        }
        return null;
    }

    /**
     * Matches a value against an SDC wildcard pattern ({@code *}, {@code ?}, with backslash escapes
     * {@code \[}, {@code \]}, {@code \*}, {@code \?}, {@code \\}).
     */
    static boolean sdcWildcardMatch(String value, String pattern) {
        if (value == null || pattern == null) {
            return value == null && pattern == null;
        }
        return EdifCellLookup.WildcardPattern.sdc(pattern).matches(value);
    }

    /** Unescapes SDC backslash escapes ({@code \[}, {@code \]}, {@code \\}) in a literal name (no wildcards). */
    static String unescapeSdcLiteral(String s) {
        if (s.indexOf('\\') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                sb.append(s.charAt(++i));
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** @return True if the pattern contains an unescaped wildcard character ({@code *} or {@code ?}). */
    static boolean hasUnescapedWildcard(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                i++;
            } else if (c == '*' || c == '?') {
                return true;
            }
        }
        return false;
    }

    private static final class AndNode implements Node {
        final Node left, right;
        AndNode(Node left, Node right) { this.left = left; this.right = right; }
        @Override public boolean eval(Function<String, String> props) { return left.eval(props) && right.eval(props); }
    }

    private static final class OrNode implements Node {
        final Node left, right;
        OrNode(Node left, Node right) { this.left = left; this.right = right; }
        @Override public boolean eval(Function<String, String> props) { return left.eval(props) || right.eval(props); }
    }

    private static final class NotNode implements Node {
        final Node inner;
        NotNode(Node inner) { this.inner = inner; }
        @Override public boolean eval(Function<String, String> props) { return !inner.eval(props); }
    }

    private static final class CompareNode implements Node {
        final String prop;
        final String op;
        final String expected;
        final Pattern pattern;
        final EdifCellLookup.WildcardPattern wildcard;

        CompareNode(String prop, String op, String expected, boolean regexp, boolean nocase) {
            this.prop = prop;
            this.op = op;
            this.expected = expected;
            if (op.equals("=~") || op.equals("!~")) {
                if (regexp) {
                    int flags = Pattern.DOTALL | (nocase ? Pattern.CASE_INSENSITIVE : 0);
                    this.pattern = Pattern.compile(expected, flags);
                    this.wildcard = null;
                } else {
                    this.pattern = null;
                    this.wildcard = EdifCellLookup.WildcardPattern.sdc(expected);
                }
            } else {
                this.pattern = null;
                this.wildcard = null;
            }
        }

        @Override
        public boolean eval(Function<String, String> props) {
            String val = props.apply(prop);
            if (val == null) {
                return op.equals("!=") || op.equals("!~");
            }
            switch (op) {
                case "==":
                    return val.equals(expected) || boolEquiv(val, expected);
                case "!=":
                    return !(val.equals(expected) || boolEquiv(val, expected));
                case "=~":
                    return pattern != null ? pattern.matcher(val).matches() : wildcard.matches(val);
                case "!~":
                    return !(pattern != null ? pattern.matcher(val).matches() : wildcard.matches(val));
                default:
                    return false;
            }
        }

        private static boolean boolEquiv(String val, String exp) {
            if ("1".equals(val)) {
                return "true".equalsIgnoreCase(exp);
            }
            if ("0".equals(val)) {
                return "false".equalsIgnoreCase(exp);
            }
            return false;
        }
    }

    private static final class BoolNode implements Node {
        final String prop;
        BoolNode(String prop) { this.prop = prop; }
        @Override
        public boolean eval(Function<String, String> props) {
            String val = props.apply(prop);
            return "1".equals(val) || "true".equalsIgnoreCase(val);
        }
    }

    private static final class Parser {
        final String s;
        final int len;
        final Set<String> supportedProps;
        final boolean regexp;
        final boolean nocase;
        int pos;

        Parser(String s, Set<String> supportedProps, boolean regexp, boolean nocase) {
            this.s = s;
            this.len = s.length();
            this.supportedProps = supportedProps;
            this.regexp = regexp;
            this.nocase = nocase;
        }

        void skipWs() {
            while (pos < len && Character.isWhitespace(s.charAt(pos))) {
                pos++;
            }
        }

        Node parseOr() {
            Node left = parseAnd();
            if (left == null) return null;
            while (true) {
                skipWs();
                if (pos + 1 < len && s.charAt(pos) == '|' && s.charAt(pos + 1) == '|') {
                    pos += 2;
                    Node right = parseAnd();
                    if (right == null) return null;
                    left = new OrNode(left, right);
                } else {
                    return left;
                }
            }
        }

        Node parseAnd() {
            Node left = parseUnary();
            if (left == null) return null;
            while (true) {
                skipWs();
                if (pos + 1 < len && s.charAt(pos) == '&' && s.charAt(pos + 1) == '&') {
                    pos += 2;
                    Node right = parseUnary();
                    if (right == null) return null;
                    left = new AndNode(left, right);
                } else {
                    return left;
                }
            }
        }

        Node parseUnary() {
            skipWs();
            if (pos >= len) return null;
            if (s.charAt(pos) == '!') {
                pos++;
                Node inner = parseUnary();
                return inner == null ? null : new NotNode(inner);
            }
            if (s.charAt(pos) == '(') {
                pos++;
                Node inner = parseOr();
                if (inner == null) return null;
                skipWs();
                if (pos >= len || s.charAt(pos) != ')') return null;
                pos++;
                return inner;
            }
            return parseAtom();
        }

        Node parseAtom() {
            skipWs();
            int start = pos;
            while (pos < len) {
                char c = s.charAt(pos);
                if (Character.isLetterOrDigit(c) || c == '_' || c == '.') {
                    pos++;
                } else {
                    break;
                }
            }
            if (pos == start) return null;
            String prop = s.substring(start, pos);
            if (!supportedProps.contains(prop)) {
                return null;
            }
            skipWs();
            if (pos + 1 < len) {
                String two = s.substring(pos, pos + 2);
                if (two.equals("==") || two.equals("!=") || two.equals("=~") || two.equals("!~")) {
                    pos += 2;
                    String val = parseValue();
                    if (val == null) return null;
                    try {
                        return new CompareNode(prop, two, val, regexp, nocase);
                    } catch (RuntimeException e) {
                        return null;
                    }
                }
            }
            // Reject unsupported comparison operators like <, >, <=, >=
            if (pos < len && (s.charAt(pos) == '<' || s.charAt(pos) == '>' || s.charAt(pos) == '=')) {
                return null;
            }
            return new BoolNode(prop);
        }

        String parseValue() {
            skipWs();
            if (pos >= len) return null;
            char c = s.charAt(pos);
            if (c == '"') {
                pos++;
                StringBuilder sb = new StringBuilder();
                while (pos < len && s.charAt(pos) != '"') {
                    if (s.charAt(pos) == '\\' && pos + 1 < len) {
                        char next = s.charAt(pos + 1);
                        if (next == '"' || next == '\\') {
                            sb.append(next);
                            pos += 2;
                            continue;
                        }
                    }
                    sb.append(s.charAt(pos++));
                }
                if (pos >= len || s.charAt(pos) != '"') return null;
                pos++;
                return sb.toString();
            }
            if (c == '{') {
                pos++;
                int depth = 1;
                int start = pos;
                while (pos < len && depth > 0) {
                    char ch = s.charAt(pos);
                    if (ch == '\\' && pos + 1 < len) {
                        pos += 2;
                        continue;
                    }
                    if (ch == '{') depth++;
                    else if (ch == '}') depth--;
                    pos++;
                }
                if (depth != 0) return null;
                return s.substring(start, pos - 1);
            }
            int start = pos;
            while (pos < len) {
                char ch = s.charAt(pos);
                if (Character.isWhitespace(ch) || ch == ')' || ch == '&' || ch == '|') {
                    break;
                }
                pos++;
            }
            return pos == start ? null : s.substring(start, pos);
        }

        boolean mustBeDirectionOut(Node n) {
            if (n instanceof CompareNode) {
                CompareNode c = (CompareNode) n;
                return "DIRECTION".equals(c.prop) && (c.op.equals("==") || c.op.equals("=~"))
                        && "OUT".equals(c.expected);
            }
            if (n instanceof AndNode) {
                AndNode a = (AndNode) n;
                return mustBeDirectionOut(a.left) || mustBeDirectionOut(a.right);
            }
            if (n instanceof OrNode) {
                OrNode o = (OrNode) n;
                return mustBeDirectionOut(o.left) && mustBeDirectionOut(o.right);
            }
            return false;
        }
    }
}
