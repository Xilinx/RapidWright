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

/**
 * Evaluates the expressions of Tcl's expr, if and while: integers, reals and strings with the arithmetic, comparison
 * and logical operators, {@code ?:}, the common functions, and variable and command substitutions. A value is a Long,
 * a Double or a String.
 */
final class TclExpr {
    private final XdcInterpreter interp;
    private final String s;
    private int p;
    /** Whether the operand being read is not evaluated (that of a decided &amp;&amp;, || or ?:) */
    private boolean skipping;

    private TclExpr(XdcInterpreter interp, String s) {
        this.interp = interp;
        this.s = s;
    }

    /** The operators with two operands by precedence, from the loosest; the longer ones of a level first */
    private static final String[][] BINARY = {{"||"}, {"&&"}, {"|"}, {"^"}, {"&"},
            {"==", "!=", "eq", "ne", "in", "ni"}, {"<=", ">=", "<", ">"}, {"<<", ">>"}, {"+", "-"},
            {"*", "/", "%"}, {"**"}};

    static Object evaluate(XdcInterpreter interp, String expr) {
        try {
            TclExpr e = new TclExpr(interp, expr);
            Object v = e.ternary();
            e.spaces();
            if (e.p < expr.length()) throw new IllegalArgumentException();
            return v;
        } catch (XdcException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new XdcException("an expr that cannot be evaluated", "expr that cannot be evaluated");
        }
    }

    static boolean isTrue(XdcInterpreter interp, String expr) {
        return isTrue(evaluate(interp, expr));
    }

    private static boolean isTrue(Object v) {
        Object n = number(v);
        if (n != null) return ((Number) n).doubleValue() != 0;
        String t = v.toString().trim().toLowerCase();
        if (t.equals("true") || t.equals("yes") || t.equals("on")) return true;
        if (t.equals("false") || t.equals("no") || t.equals("off")) return false;
        throw new IllegalArgumentException("not a boolean");
    }

    /** The number (Long or Double) that a value is, or null */
    private static Object number(Object v) {
        if (v instanceof Number) return v;
        String t = v.toString().trim();
        if (t.isEmpty()) return null;
        try {
            return Long.decode(t.length() > 1 && t.charAt(0) == '0' && Character.isDigit(t.charAt(1))
                    ? t.replaceFirst("^0+(?=\\d)", "") : t);
        } catch (NumberFormatException e) {
            if (!XdcOptions.isNumber(t)) return null;
            double d = Double.parseDouble(t);
            return Double.isInfinite(d) || Double.isNaN(d) ? null : (Object) d;
        }
    }

    private void spaces() {
        while (p < s.length() && s.charAt(p) <= ' ') p++;
    }

    private boolean skip(String t) {
        spaces();
        if (!s.startsWith(t, p)) return false;
        p += t.length();
        return true;
    }

    private Object ternary() {
        Object c = binary(0);
        if (!skip("?")) return c;
        boolean was = skipping;
        boolean yes = !was && isTrue(c);
        skipping = was || !yes;
        Object a = ternary();
        if (!skip(":")) throw new IllegalArgumentException("missing :");
        skipping = was || yes;
        Object b = ternary();
        skipping = was;
        return yes ? a : b;
    }

    private String operator(int level) {
        spaces();
        for (String op : BINARY[level]) {
            if (!s.startsWith(op, p)) continue;
            int e = p + op.length();
            if (op.length() == 1 && "|&<>*".contains(op) && s.startsWith(op, e)) continue;
            if (Character.isLetter(op.charAt(0)) && e < s.length() && TclScanner.isNameChar(s.charAt(e))) continue;
            p = e;
            return op;
        }
        return null;
    }

    private Object binary(int level) {
        if (level == BINARY.length) return unary();
        Object a = binary(level + 1);
        for (String op; (op = operator(level)) != null; ) {
            boolean was = skipping;
            boolean logical = level < 2;
            boolean left = logical && !was && isTrue(a);
            if (logical && left == op.equals("||")) skipping = true;
            Object b = binary(level + 1);
            if (logical && !skipping) left = isTrue(b);
            skipping = was;
            a = was ? 0L : logical ? (Object) (left ? 1L : 0L) : apply(op, a, b);
        }
        return a;
    }

    private static Object apply(String op, Object a, Object b) {
        if (op.equals("in") || op.equals("ni")) {
            return XdcInterpreter.splitList(b.toString()).contains(a.toString()) == op.equals("in") ? 1L : 0L;
        }
        Object x = number(a);
        Object y = number(b);
        boolean text = op.equals("eq") || op.equals("ne");
        boolean longs = x instanceof Long && y instanceof Long;
        if (text || op.equals("<") || op.equals(">") || op.charAt(1 % op.length()) == '=') {
            int c = text || x == null || y == null ? a.toString().compareTo(b.toString())
                    : longs ? Long.compare((Long) x, (Long) y)
                    : Double.compare(((Number) x).doubleValue(), ((Number) y).doubleValue());
            boolean r;
            switch (op) {
                case "==":
                case "eq":
                    r = c == 0;
                    break;
                case "!=":
                case "ne":
                    r = c != 0;
                    break;
                case "<":
                    r = c < 0;
                    break;
                case "<=":
                    r = c <= 0;
                    break;
                case ">":
                    r = c > 0;
                    break;
                default:
                    r = c >= 0;
                    break;
            }
            return r ? 1L : 0L;
        }
        if (longs) {
            long i = (Long) x;
            long j = (Long) y;
            switch (op) {
                case "+":
                    return Math.addExact(i, j);
                case "-":
                    return Math.subtractExact(i, j);
                case "*":
                    return Math.multiplyExact(i, j);
                case "/":
                    return Math.floorDiv(i, j);
                case "%":
                    return Math.floorMod(i, j);
                case "|":
                    return i | j;
                case "^":
                    return i ^ j;
                case "&":
                    return i & j;
                case "<<":
                    if (j < 0 || j > 62 || i << j >> j != i) throw new ArithmeticException(op);
                    return i << j;
                case ">>":
                    if (j < 0) throw new ArithmeticException(op);
                    return i >> Math.min(j, 63);
                default:
                    return Math.round(Math.pow(i, j));
            }
        }
        double i = ((Number) x).doubleValue();
        double j = ((Number) y).doubleValue();
        switch (op) {
            case "+":
                return i + j;
            case "-":
                return i - j;
            case "*":
                return i * j;
            case "/":
                if (j == 0) throw new ArithmeticException("divide by zero");
                return i / j;
            case "**":
                return Math.pow(i, j);
            default:
                throw new IllegalArgumentException(op);
        }
    }

    private Object unary() {
        spaces();
        char c = s.charAt(p);
        if (c == '-' || c == '+' || c == '!' || c == '~') {
            p++;
            Object v = unary();
            if (skipping) return 0L;
            if (c == '!') return isTrue(v) ? 0L : 1L;
            if (c == '~') return ~(Long) number(v);
            return c == '+' ? number(v) : apply("-", 0L, v);
        }
        if (c == '(') {
            p++;
            Object v = ternary();
            if (!skip(")")) throw new IllegalArgumentException("missing )");
            return v;
        }
        if (c == '$' || c == '[' || c == '"' || c == '{') {
            // A word of Tcl
            TclScanner word = new TclScanner(s.substring(p));
            int length = word.nextOperand();
            p += length;
            return skipping ? "0" : interp.text(interp.word(word, 0));
        }
        int start = p;
        if (Character.isLetter(c)) {
            while (p < s.length() && TclScanner.isNameChar(s.charAt(p))) p++;
            String name = s.substring(start, p);
            return skip("(") ? function(name) : name;
        }
        while (p < s.length() && (TclScanner.isNameChar(s.charAt(p)) || s.charAt(p) == '.'
                || (s.charAt(p) == '-' || s.charAt(p) == '+') && p > start
                && (s.charAt(p - 1) == 'e' || s.charAt(p - 1) == 'E'))) {
            p++;
        }
        Object n = number(s.substring(start, p));
        if (n == null) throw new IllegalArgumentException("not a number");
        return n;
    }

    private Object function(String name) {
        Object a = ternary();
        Object b = null;
        while (skip(",")) {
            Object x = ternary();
            if (name.equals("max") || name.equals("min")) {
                a = apply("<", a, x).equals(1L) == name.equals("max") ? x : a;
            }
            b = x;
        }
        if (!skip(")")) throw new IllegalArgumentException("missing )");
        if (skipping) return 0L;
        Object n = number(a);
        double d = ((Number) n).doubleValue();
        switch (name) {
            case "max":
            case "min":
                return n;
            case "abs":
                return n instanceof Long ? (Object) Math.abs((Long) n) : (Object) Math.abs(d);
            case "round":
                return Math.round(d);
            case "int":
                return (long) d;
            case "double":
                return d;
            case "ceil":
                return Math.ceil(d);
            case "floor":
                return Math.floor(d);
            case "sqrt":
                return Math.sqrt(d);
            case "pow":
                return Math.pow(d, ((Number) number(b)).doubleValue());
            default:
                throw new IllegalArgumentException(name);
        }
    }
}
