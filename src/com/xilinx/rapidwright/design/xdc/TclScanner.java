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
import java.util.Collections;
import java.util.Iterator;

/**
 * Splits Tcl text into commands and words. Only the command being read is held, in one reused buffer, and its words
 * are flat integer records in one reused array, so a command that nobody reads costs no allocation.
 * <p>
 * A token t is {@link #SIZE} integers from {@code tokens[t]}: its kind, the span of its text in the buffer and the
 * position of the token after it (and after everything nested in it). As Vivado (UG894), a bracketed integer, range
 * or '*' is text (a bus index), not a command.
 */
final class TclScanner {
    /** Offsets in a token */
    static final int KIND = 0, START = 1, END = 2, NEXT = 3, SIZE = 4;

    /** A word that is its span (bare or quoted, without substitutions or backslashes) */
    static final int PLAIN = 0;
    /** A word in braces */
    static final int BRACED = 1;
    /** A word with substitutions or backslashes: the tokens in it are substitutions, the text around them literal */
    static final int COMPOUND = 2;
    /** [script]: the tokens in it are its words */
    static final int COMMAND = 3;
    /** $name or ${name}: the span is the name; the tokens in it are substitutions in the index of an array element */
    static final int VARIABLE = 4;
    /** The end of a command, between the commands of a [script] that has several */
    static final int SEPARATOR = 5;
    /** Added to BRACED if the word has a backslash-newline */
    private static final int CONTINUED = 8;

    /** The characters that stand for themselves in any word */
    private static final boolean[] PLAIN_CHARS = new boolean[128];

    static {
        for (char c = '!'; c < PLAIN_CHARS.length; c++) PLAIN_CHARS[c] = ";[]{}$\\\"".indexOf(c) < 0;
    }

    private final Iterator<String> lines;
    char[] buf = new char[1 << 10];
    private int n;
    private int p;
    int[] tokens = new int[1 << 8];
    /** The end of the current command's tokens */
    int numTokens;
    /** The span of the current command */
    int start;
    int end;
    /** What is wrong with the current command, or null */
    String error;
    private boolean more;
    private int linesRead;
    /** The number of the line at the start of the buffer, from 1, and that line */
    private int bufferLine;
    private String firstLine;
    /** The number of newlines before a position in the buffer, see line() */
    private int newlines;
    private int counted;
    private boolean oneLine;

    TclScanner(Iterable<String> lines) {
        this.lines = lines.iterator();
    }

    TclScanner(String script) {
        this(Collections.singletonList(script));
    }

    private void append(String l) {
        int len = l.length();
        if (n + len + 1 > buf.length) {
            buf = Arrays.copyOf(buf, Math.max(buf.length * 2, n + len + 1));
        }
        l.getChars(0, len, buf, n);
        n += len;
        buf[n++] = '\n';
        linesRead++;
    }

    private void clear() {
        n = 0;
        p = 0;
        counted = 0;
        newlines = 0;
    }

    /** Starts the buffer over with the next line that is not blank or a comment. */
    private boolean fill() {
        while (lines.hasNext()) {
            String l = lines.next();
            int i = 0;
            int len = l.length();
            while (i < len && l.charAt(i) <= ' ') i++;
            if (i == len || l.charAt(i) == '#' && l.charAt(len - 1) != '\\' && l.indexOf('\n', i) < 0) {
                linesRead++;
                continue;
            }
            clear();
            p = i;
            append(l);
            bufferLine = linesRead;
            firstLine = l;
            oneLine = true;
            // (all lines of a command first, as it would be scanned again with each of them)
            for (boolean isComment = l.charAt(i) == '#'; !isComment && isContinued(l) && lines.hasNext(); ) {
                l = lines.next();
                append(l);
                oneLine = false;
            }
            return true;
        }
        return false;
    }

    /** Whether a line ends with a backslash, not one that another one escapes */
    private static boolean isContinued(String l) {
        int i = l.length();
        while (i > 0 && l.charAt(i - 1) == '\\') i--;
        return (l.length() - i) % 2 == 1;
    }

    /**
     * Reads the next command into {@link #tokens}.
     * @return False at the end of the text.
     */
    boolean next() {
        while (true) {
            while (p < n && (buf[p] <= ' ' || buf[p] == ';' || buf[p] == '\\' && buf[p + 1] == '\n')) p++;
            if (p >= n) {
                if (!fill()) return false;
                continue;
            }
            start = p;
            if (buf[p] == '#') {
                while (p < n && buf[p] != '\n') {
                    p += buf[p] == '\\' ? 2 : 1;
                    if (p >= n && lines.hasNext()) {
                        // It goes on in the next line, which is all that is held then
                        clear();
                        append(lines.next());
                        bufferLine = linesRead;
                        oneLine = false;
                    }
                }
                continue;
            }
            int batch = 1;
            while (true) {
                numTokens = 0;
                error = null;
                more = false;
                words('\n');
                if (!more) break;
                if (!lines.hasNext()) {
                    error = "missing close-brace, close-bracket or quote";
                    p = n;
                    end = n;
                    break;
                }
                // (twice as many lines each time, so that a command of many lines is read in linear time)
                for (int i = 0; i < batch && lines.hasNext(); i++) append(lines.next());
                batch *= 2;
                oneLine = false;
                p = start;
            }
            if (end > n) end = n;
            if (numTokens > 0 || error != null) return true;
        }
    }

    private int add(int kind, int s) {
        int t = numTokens;
        if (t + SIZE > tokens.length) tokens = Arrays.copyOf(tokens, tokens.length * 2);
        numTokens = t + SIZE;
        tokens[t] = kind;
        tokens[t + START] = s;
        return t;
    }

    private void close(int t, int e) {
        tokens[t + END] = e;
        tokens[t + NEXT] = numTokens;
    }

    /** Reads words up to the end of a command: a newline or ';', or the ']' of a [script]. */
    private void words(char close) {
        int first = numTokens;
        while (true) {
            if (p >= n) {
                // (after a backslash at the end of a line)
                end = n;
                more = close != '\n' || lines.hasNext();
                return;
            }
            char c = buf[p];
            if (c == close || c == ';' || c == '\n') {
                if (close == '\n') end = p;
                p++;
                if (c == close || close == '\n') return;
                if (numTokens > first) close(add(SEPARATOR, p), p);
            } else if (c <= ' ') {
                p++;
            } else if (c == '\\' && buf[p + 1] == '\n') {
                p += 2;
            } else {
                word(close);
                if (more) return;
            }
        }
    }

    private void word(char close) {
        int t = add(PLAIN, p);
        char c = buf[p];
        if (c == '{' && buf[p + 1] == '*' && buf[p + 2] == '}' && buf[p + 3] > ' ' && buf[p + 3] != ';'
                && buf[p + 3] != close) {
            // See isExpanded
            p += 3;
            tokens[t + START] = p;
            c = buf[p];
        }
        if (c == '{') {
            braced(t);
        } else {
            boolean quoted = c == '"';
            if (quoted) tokens[t + START] = ++p;
            while (true) {
                if (p >= n) {
                    more = true;
                    return;
                }
                c = buf[p];
                if (quoted ? c == '"' : c <= ' ' || c == ';' || c == close) break;
                if (c == '\\') {
                    if (!quoted && buf[p + 1] == '\n') break;
                    tokens[t] = COMPOUND;
                    p += 2;
                } else if (c == '[') {
                    int index = busIndex();
                    if (index > 0) {
                        p = index;
                        continue;
                    }
                    tokens[t] = COMPOUND;
                    script();
                    if (more) return;
                } else if (c == '$') {
                    if (variable()) tokens[t] = COMPOUND;
                    if (more) return;
                } else {
                    p = plain(p + 1);
                }
            }
            close(t, p);
            if (!quoted) return;
            p++;
        }
        if (!more && p < n && buf[p] > ' ' && buf[p] != ';' && buf[p] != close
                && !(buf[p] == '\\' && buf[p + 1] == '\n') && error == null) {
            error = "extra characters after a close-brace or quote";
        }
    }

    /** The end of the characters from a position on that have no meaning in any word */
    private int plain(int from) {
        char[] b = buf;
        boolean[] isPlain = PLAIN_CHARS;
        int to = n;
        int q = from;
        while (q < to && b[q] < isPlain.length && isPlain[b[q]]) q++;
        return q;
    }

    private void braced(int t) {
        int depth = 0;
        tokens[t] = BRACED;
        tokens[t + START]++;
        for (; p < n; p++) {
            char c = buf[p];
            if (c < PLAIN_CHARS.length && PLAIN_CHARS[c]) {
                p = plain(p + 1) - 1;
            } else if (c == '\\') {
                if (buf[++p] == '\n') tokens[t] = BRACED | CONTINUED;
            } else if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                close(t, p++);
                return;
            }
        }
        more = true;
    }

    /** The end of the bus index ([3], [7:0] or [*], text for Vivado) that the '[' at p starts, or 0 */
    private int busIndex() {
        int q = digits(p + 1);
        if (q == p + 1) {
            if (buf[q] != '*') return 0;
            q++;
        } else if (buf[q] == ':' && digits(q + 1) > q + 1) {
            q = digits(q + 1);
        }
        return buf[q] == ']' ? q + 1 : 0;
    }

    private int digits(int q) {
        while (buf[q] >= '0' && buf[q] <= '9') q++;
        return q;
    }

    static boolean isNameChar(char c) {
        return c == '_' || c == ':' || Character.isLetterOrDigit(c);
    }

    /** Reads a [script], from its '['. */
    private void script() {
        int t = add(COMMAND, ++p);
        words(']');
        close(t, p - 1);
    }

    /**
     * Reads the name of a variable, from its '$'.
     * @return Whether there is one.
     */
    private boolean variable() {
        int s = ++p;
        if (buf[p] == '{') {
            while (p < n && buf[p] != '}') p++;
            more = p >= n;
            close(add(VARIABLE, s + 1), p++);
            return true;
        }
        while (isNameChar(buf[p])) p++;
        if (p == s) return false;
        int t = add(VARIABLE, s);
        if (buf[p] == '(') index();
        close(t, p);
        return true;
    }

    /** Reads the index of an element of an array, from its '(', with substitutions as in a word. */
    private void index() {
        p++;
        while (p < n && buf[p] != ')') {
            char c = buf[p];
            int bus = c == '[' ? busIndex() : 0;
            if (c == '\n') {
                if (error == null) error = "missing close-parenthesis";
                return;
            } else if (c == '$') {
                variable();
            } else if (c == '[' && bus == 0) {
                script();
            } else {
                p = bus > 0 ? bus : p + (c == '\\' ? 2 : 1);
            }
            if (more) return;
        }
        more = p >= n;
        p++;
    }

    /** The end of a substitution, after its closing character */
    int after(int t) {
        int e = tokens[t + END];
        return tokens[t] == COMMAND || buf[tokens[t + START] - 1] == '{' ? e + 1 : e;
    }

    /** The start of a substitution, at its '[' or '$' */
    int before(int t) {
        int s = tokens[t + START] - 1;
        return tokens[t] == VARIABLE && buf[s] == '{' ? s - 1 : s;
    }

    /** @return A word as written, with its quotes or braces. */
    String rawText(int t) {
        int s = tokens[t + START];
        int e = tokens[t + END];
        boolean enclosed = kind(t) == BRACED || buf[s - 1] == '"';
        return enclosed ? new String(buf, s - 1, e - s + 2) : new String(buf, s, e - s);
    }

    /** Whether a word stands for the elements of the list it is, after a "{*}" */
    boolean isExpanded(int t) {
        int s = tokens[t + START];
        if (s > 0 && (kind(t) == BRACED || buf[s - 1] == '"')) s--;
        return s >= 3 && starts(s - 3, "{*}");
    }

    int kind(int t) {
        return tokens[t] & ~CONTINUED;
    }

    int next(int t) {
        return tokens[t + NEXT];
    }

    /** @return The text of a word without substitutions, or null if it has some. */
    String text(int t) {
        int s = tokens[t + START];
        int e = tokens[t + END];
        if (tokens[t] <= BRACED) return new String(buf, s, e - s);
        if (tokens[t] == COMPOUND) return tokens[t + NEXT] == t + SIZE ? unescape(s, e) : null;
        // A backslash-newline and the white space after it is one space, also in braces
        StringBuilder sb = new StringBuilder(e - s);
        for (int i = s; i < e; i++) {
            if (buf[i] == '\\' && buf[i + 1] == '\n') {
                sb.append(' ');
                for (i++; i + 1 < e && (buf[i + 1] == ' ' || buf[i + 1] == '\t'); i++);
            } else {
                sb.append(buf[i]);
                if (buf[i] == '\\') sb.append(buf[++i]);
            }
        }
        return sb.toString();
    }

    /** The text of a span with its backslash sequences replaced */
    String unescape(int s, int e) {
        return unescape(buf, s, e);
    }

    static String unescape(String s) {
        return s.indexOf('\\') < 0 ? s : unescape(s.toCharArray(), 0, s.length());
    }

    private static String unescape(char[] buf, int s, int e) {
        StringBuilder sb = new StringBuilder(e - s);
        for (int i = s; i < e; i++) {
            char c = buf[i];
            if (c != '\\' || i + 1 >= e) {
                sb.append(c);
                continue;
            }
            c = buf[++i];
            int k = "abfnrtv".indexOf(c);
            if (k >= 0) {
                sb.append("\u0007\b\f\n\r\t\u000b".charAt(k));
            } else if (c == '\n') {
                sb.append(' ');
                while (i + 1 < e && (buf[i + 1] == ' ' || buf[i + 1] == '\t')) i++;
            } else if (c == 'x' || c == 'u' || c >= '0' && c <= '7') {
                boolean octal = c <= '7';
                int from = octal ? i : i + 1;
                int max = Math.min(e, from + (octal ? 3 : c == 'x' ? 2 : 4));
                int q = from;
                int v = 0;
                for (int d; q < max && (d = Character.digit(buf[q], octal ? 8 : 16)) >= 0; q++) {
                    v = v * (octal ? 8 : 16) + d;
                }
                sb.append(q == from ? c : (char) v);
                i = Math.max(i, q - 1);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Whether the span of a token is a string */
    boolean is(int t, String s) {
        return tokens[t + END] - tokens[t + START] == s.length() && starts(tokens[t + START], s);
    }

    /** Whether the text from a position on starts with a string */
    boolean starts(int from, String s) {
        for (int i = 0; i < s.length(); i++) {
            if (buf[from + i] != s.charAt(i)) return false;
        }
        return true;
    }

    /**
     * Reads the first word of the text as an operand of an expression: a quoted or braced word, or one substitution.
     * It is the first token then.
     * @return The number of characters it takes.
     */
    int nextOperand() {
        fill();
        while (lines.hasNext()) append(lines.next());
        numTokens = 0;
        p = 0;
        if (buf[0] == '"' || buf[0] == '{') {
            word(' ');
            // (what follows it, without white space, is the rest of the expression)
            error = null;
        } else {
            int t = add(COMPOUND, 0);
            if (buf[0] == '[') {
                script();
            } else {
                variable();
            }
            close(t, p);
            if (error != null) throw new IllegalArgumentException(error);
        }
        if (more) throw new IllegalArgumentException("incomplete operand");
        return p;
    }

    /** @return The text of the current command: the line it was read from where it is that line. */
    String commandText() {
        if (oneLine && start == 0 && end == firstLine.length()) return firstLine;
        return new String(buf, start, end - start);
    }

    /** @return The number of the line on which the current command starts, from 1. */
    int line() {
        for (; counted < start; counted++) {
            if (buf[counted] == '\n') newlines++;
        }
        return bufferLine + newlines;
    }
}
