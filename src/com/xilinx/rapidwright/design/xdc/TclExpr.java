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
            Object n = number(v);
            return n == null ? v : n;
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

    /** @return The number (Long or Double) that a value is, or null. An integer with a leading 0 is octal, if valid. */
    static Object number(Object v) {
        if (v instanceof Number) return v;
        String t = v.toString().trim();
        int start = t.startsWith("-") || t.startsWith("+") ? 1 : 0;
        int digits = start;
        while (digits < t.length() && Character.isDigit(t.charAt(digits))) digits++;
        boolean isInteger = digits > start && digits == t.length();
        int radix = 10;
        if (t.startsWith("0", start) && t.length() > start + 1) {
            int k = "xXbBoO".indexOf(t.charAt(start + 1));
            if (k >= 0) {
                radix = k < 2 ? 16 : k < 4 ? 2 : 8;
                start += 2;
                isInteger = start < t.length() && Character.digit(t.charAt(start), radix) >= 0;
            } else if (isInteger) {
                radix = 8;
            }
        }
        if (isInteger) {
            try {
                return Long.parseLong((t.startsWith("-") ? "-" : "") + t.substring(start), radix);
            } catch (NumberFormatException e) {
                // Not one of its radix, or too large
            }
        }
        if (radix != 10 || !XdcOptions.isNumber(t)) return null;
        double d = Double.parseDouble(t);
        return Double.isInfinite(d) || Double.isNaN(d) ? null : (Object) d;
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
            // (** is the one that is evaluated from right to left)
            Object b = binary(op.equals("**") ? level : level + 1);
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
                    return power(i, j);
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
                return finite(Math.pow(i, j));
            default:
                throw new IllegalArgumentException(op);
        }
    }

    private static double finite(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) throw new ArithmeticException("no result");
        return d;
    }

    /** An integer to the power of another one, which is an integer in Tcl also if that one is negative */
    private static long power(long base, long exponent) {
        if (exponent < 0) {
            if (base == 0) throw new ArithmeticException("0 to a negative power");
            return base == 1 || base == -1 ? power(base, exponent & 1) : 0;
        }
        long r = 1;
        for (long b = base; ; b = Math.multiplyExact(b, b)) {
            if ((exponent & 1) != 0) r = Math.multiplyExact(r, b);
            exponent >>= 1;
            if (exponent == 0) return r;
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
            return apply(c == '+' ? "+" : "-", 0L, v);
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
        boolean isHex = s.startsWith("0x", p) || s.startsWith("0X", p);
        while (p < s.length() && (TclScanner.isNameChar(s.charAt(p)) || s.charAt(p) == '.'
                || (s.charAt(p) == '-' || s.charAt(p) == '+') && p > start && !isHex
                && (s.charAt(p - 1) == 'e' || s.charAt(p - 1) == 'E'))) {
            p++;
        }
        // (as it is written, which is what eq and ne compare)
        String literal = s.substring(start, p);
        if (number(literal) == null) throw new IllegalArgumentException("not a number");
        return literal;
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
                return n instanceof Long ? n : d < 0 ? -Math.round(-d) : Math.round(d);
            case "int":
                return n instanceof Long ? n : (Object) (long) d;
            case "double":
                return d;
            case "ceil":
                return Math.ceil(d);
            case "floor":
                return Math.floor(d);
            case "sqrt":
                return finite(Math.sqrt(d));
            case "pow":
                return finite(Math.pow(d, ((Number) number(b)).doubleValue()));
            default:
                throw new IllegalArgumentException(name);
        }
    }
}
