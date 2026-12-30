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
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.xilinx.rapidwright.edif.EDIFNetlist;

/**
 * Reads the constraints of XDC files (Tcl scripts): it evaluates the Tcl commands and the object queries (see
 * {@link XdcQueries}), and hands each other command to a {@link Handler}. Several of them can read the same files in
 * one pass: each has an interpreter, and these share the netlist index and the results of queries.
 * <p>
 * The value of an argument is a String, an {@link XdcQuery}, a List of values (of the list command), or text with such
 * values in it. Queries are evaluated when the handler asks for their objects; the arguments of a command that it does
 * not read are not evaluated at all. As in Tcl, a command with an error in it is not applied.
 */
public final class XdcInterpreter {

    /** Handles the commands of an XDC file. */
    public interface Handler {
        /**
         * @param command The name of a command.
         * @param property For set_property: the name of the property, "-dict", or null if it is not plain text.
         * @return Whether the handler reads the arguments of such a command.
         */
        boolean reads(String command, String property);

        /**
         * Handles a command: any top-level command that is not one of Tcl's own, current_instance, and one of Tcl's
         * that would need the objects of a query that the handler keeps, after set commands for the variables that this
         * one changes.
         */
        void handle(Command command);

        /**
         * @return Whether to keep a query as it is where one of Tcl's commands, such as foreach or expr, would need
         * its objects. The command then is not run, but handled as a command, or as a query if it is nested in one.
         * Variables that it changes have the query [set name] as their value after it.
         */
        default boolean keeps(XdcQuery query) {
            return false;
        }
    }

    /** A command that the handler gets, valid until it returns */
    public final class Command {
        private final String name;
        private final int index;
        /** The arguments, null if not evaluated or if there is an error in them */
        List<Object> args;
        XdcException error;
        /** The current instance before the command */
        final Scope scope;
        private List<Object> evaluated;
        private boolean failed;
        private final TclScanner source;

        private Command(String name, TclScanner source) {
            this.name = name;
            this.index = commandIndex;
            this.scope = XdcInterpreter.this.scope;
            this.source = source;
        }

        public String getName() {
            return name;
        }

        /** @return The number of commands before this one. */
        public int getIndex() {
            return index;
        }

        /** @return The number of the line it starts on, from 1 (in a script in a command: from the start of it). */
        public int getLine() {
            return source.line();
        }

        /** @return The current instance after the command, "" for the top cell. */
        public String getCurrentInstance() {
            return XdcInterpreter.this.scope.name();
        }

        /** @return The text of the command. */
        public String getText() {
            return source.commandText();
        }

        /**
         * Evaluates the arguments and all queries in them.
         * @return The arguments, each a String or a List of {@link XdcObject}s and Strings, or null if there is an
         * error in them, or if the handler does not read them. There is a warning for an error.
         */
        public List<Object> evaluate() {
            if (evaluated != null || failed) return evaluated;
            List<Object> l = args == null ? null : new ArrayList<>(args.size());
            try {
                if (error != null) throw error;
                for (int i = 0; l != null && i < args.size(); i++) l.add(evaluated(args.get(i)));
                evaluated = l;
            } catch (XdcException e) {
                failed = true;
                warn(name + " with " + e.getMessage() + " (ignored)");
            }
            return evaluated;
        }
    }

    private final Handler handler;
    private final Map<String, Integer> warnings;
    private final XdcQueries queries;
    private final Scope top;
    private Scope scope;
    private int commandIndex;
    private Map<String, Object> variables = new HashMap<>();
    private final Map<String, Object> globals = variables;
    /** The names in the procedure being run that are those of global variables */
    private Set<String> globalNames = Collections.emptySet();
    /** The procedures: their parameters and body */
    private final Map<String, String[]> procs = new HashMap<>();
    /** The procedures that the handler has, for the commands kept that call them */
    private final Map<String, String[]> keptProcs = new HashMap<>();
    /** The variables that the handler may have */
    private final Set<String> keptNames = new TreeSet<>();
    /** What undoes the changes by the conditions of the top-level command being run, to keep it after all, or null */
    private List<Runnable> undo;
    /** Whether a procedure is being run, of which the value may be needed */
    private boolean inProc;
    /** Whether a return at the top level has ended the files being read */
    private boolean ended;

    /**
     * @param netlist The netlist to find objects in, or null to have objects by name only.
     * @param warnings Counts of what was not read, by kind.
     */
    public XdcInterpreter(EDIFNetlist netlist, Map<String, Integer> warnings, Handler handler) {
        this(new XdcQueries(netlist), warnings, handler);
    }

    /** Makes an interpreter for another handler, with the netlist and the results of queries of an existing one. */
    public XdcInterpreter(XdcInterpreter other, Map<String, Integer> warnings, Handler handler) {
        this(other.queries, warnings, handler);
    }

    private XdcInterpreter(XdcQueries queries, Map<String, Integer> warnings, Handler handler) {
        this.handler = handler;
        this.warnings = warnings;
        this.queries = queries;
        this.top = queries.index == null ? Scope.ofName("") : queries.index.top;
        this.scope = top;
    }

    void warn(String kind) {
        warnings.merge(kind, 1, Integer::sum);
    }

    public boolean hasNetlist() {
        return queries.index != null;
    }

    /**
     * Gets the object that a name stands for where a clock command has it as text, as Vivado does: a top-level port,
     * else a pin, else a net relative to the current instance.
     * @return It, or a port known by name only if there is none, or no netlist.
     */
    public XdcObject getNamed(String name) {
        XdcObject o = queries.index == null ? null : queries.index.named(scope, name);
        return o == null ? XdcObject.ofName(XdcObject.Kind.PORT, name) : o;
    }

    /** @return The number of top-level commands read. */
    public int getCommandIndex() {
        return commandIndex;
    }

    // ------------------------------------------------------------------------------------------
    // Values
    // ------------------------------------------------------------------------------------------

    /** Evaluates the queries in a value: gives a String, or a List of objects and Strings. */
    private Object evaluated(Object v) {
        use(v);
        if (v instanceof XdcQuery) return ((XdcQuery) v).objects();
        if (!(v instanceof List)) return v.toString();
        List<Object> flat = new ArrayList<>();
        flatten((List<?>) v, flat);
        return flat;
    }

    private static void flatten(List<?> v, List<Object> out) {
        for (Object e : v) {
            if (e instanceof List) {
                flatten((List<?>) e, out);
            } else {
                out.add(e instanceof XdcObject ? e : e.toString());
            }
        }
    }

    /** Evaluates the queries in a value, with their warnings (again for each command that uses a query). */
    private void use(Object v) {
        if (v instanceof XdcQuery) {
            XdcQuery q = (XdcQuery) v;
            try {
                for (Object a : q.args) use(a);
                q.objects();
            } finally {
                for (String w : q.warnings) warn(w);
            }
        } else if (v instanceof XdcText) {
            for (Object p : ((XdcText) v).parts) use(p);
        } else if (v instanceof List) {
            for (Object e : (List<?>) v) use(e);
        }
    }

    /** Thrown where one of Tcl's commands needs the objects of a query that the handler keeps */
    private static final XdcException KEPT = new XdcException(XdcException.UNSUPPORTED, null);

    /** Evaluates the queries in a value for one of Tcl's commands. */
    private void need(Object v) {
        checkNotKept(v);
        use(v);
    }

    private void checkNotKept(Object v) {
        if (v instanceof XdcQuery) {
            if (handler.keeps((XdcQuery) v)) throw KEPT;
        } else if (v instanceof XdcText || v instanceof List) {
            for (Object e : v instanceof XdcText ? ((XdcText) v).parts : (List<?>) v) checkNotKept(e);
        }
    }

    /** The text of a value for one of Tcl's commands */
    String text(Object v) {
        need(v);
        return toText(v);
    }

    /** @return The text of a value: for objects their names, for a list that of a Tcl list. */
    public static String toText(Object v) {
        if (v instanceof XdcObject) return ((XdcObject) v).getName();
        if (!(v instanceof List)) return v.toString();
        StringBuilder sb = new StringBuilder();
        for (Object e : (List<?>) v) {
            if (sb.length() > 0) sb.append(' ');
            String t = toText(e);
            sb.append(e instanceof XdcObject || e instanceof XdcQuery ? t : XDCTools.quotedName(t));
        }
        return sb.toString();
    }

    /** @return The elements of a Tcl list. */
    public static List<String> splitList(String list) {
        return splitList(list, true);
    }

    /** @param unescape Whether to replace backslash sequences, which Vivado does not do in the patterns of a query. */
    static List<String> splitList(String list, boolean unescape) {
        int n = list.length();
        boolean plain = n > 0;
        for (int i = 0; plain && i < n; i++) {
            char c = list.charAt(i);
            plain = c > ' ' && c != '{' && c != '"' && (c != '\\' || !unescape);
        }
        if (plain) return Collections.singletonList(list);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; ) {
            char c = list.charAt(i);
            if (c <= ' ') {
                i++;
                continue;
            }
            int start = i;
            if (c == '{' || c == '"') {
                int depth = 0;
                for (; i < n; i++) {
                    char d = list.charAt(i);
                    if (d == '\\') {
                        i++;
                    } else if (c == '{' ? (depth += d == '{' ? 1 : d == '}' ? -1 : 0) == 0 : d == '"' && i > start) {
                        break;
                    }
                }
                String e = list.substring(start + 1, Math.min(i, n));
                out.add(c == '{' || !unescape ? e : TclScanner.unescape(e));
                i++;
            } else {
                while (i < n && list.charAt(i) > ' ') i += list.charAt(i) == '\\' ? 2 : 1;
                i = Math.min(i, n);
                String e = list.substring(start, i);
                out.add(unescape ? TclScanner.unescape(e) : e);
            }
        }
        return out;
    }

    /** A list in which a query stands for each of its objects, not for one element: it need not be evaluated */
    static final class Joined extends ArrayList<Object> {
        private static final long serialVersionUID = 1L;

        private Joined(Object... elements) {
            super(Arrays.asList(elements));
        }
    }

    /** The elements of a value as a list */
    private List<Object> elements(Object v) {
        need(v);
        List<Object> out = new ArrayList<>();
        if (v instanceof Joined) {
            for (Object e : (Joined) v) out.addAll(e instanceof XdcQuery ? (XdcQuery) e : Collections.singletonList(e));
        } else {
            out.addAll(v instanceof List ? (List<?>) v : splitList(v.toString()));
        }
        return out;
    }

    /** Adds the elements of a value as a list. */
    private void addElements(Object v, Joined out) {
        if (v instanceof XdcQuery) {
            out.add(v);
        } else if (v instanceof List) {
            for (Object e : (List<?>) v) out.add(e instanceof XdcQuery && !(v instanceof Joined) ? new Joined(e) : e);
        } else {
            out.addAll(splitList(text(v)));
        }
    }

    /** An element of a list as a value of its own */
    private static Object value(Object element) {
        return element instanceof XdcObject ? Collections.singletonList(element) : element;
    }

    // ------------------------------------------------------------------------------------------
    // Reading commands
    // ------------------------------------------------------------------------------------------

    /** Leaves a loop or procedure */
    private static final class Jump extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private static final Jump BREAK = new Jump(null);
        private static final Jump CONTINUE = new Jump(null);
        private final transient Object value;

        private Jump(Object value) {
            super(null, null, false, false);
            this.value = value;
        }
    }

    /** Reads the lines of an XDC file. Each file starts in the top cell, whatever the current instance was before. */
    public void read(Iterable<String> lines) {
        read(lines, this);
    }

    /** Reads the lines of an XDC file in one pass for several handlers. */
    public static void read(Iterable<String> lines, XdcInterpreter... interpreters) {
        for (XdcInterpreter i : interpreters) {
            i.ended = false;
            i.scope = i.top;
        }
        for (TclScanner s = new TclScanner(lines); s.next(); ) {
            for (XdcInterpreter i : interpreters) {
                try {
                    if (!i.ended) i.run(s);
                } catch (Jump j) {
                    // (return ends a file)
                    i.ended = true;
                }
            }
        }
    }

    /** Runs a command as a top-level one, giving its value, or null if it is not known. */
    private Object run(TclScanner s) {
        int index = commandIndex;
        undo = null;
        try {
            return topLevel(s);
        } catch (XdcException e) {
            fail(s, e);
            return null;
        } finally {
            if (commandIndex == index) commandIndex++;
        }
    }

    private void fail(TclScanner s, XdcException e) {
        if (catching) throw e == KEPT ? new XdcException(XdcException.UNSUPPORTED, null) : e;
        if (e.detail != null) warn(e.detail);
        String name = s.numTokens == 0 ? null : s.text(0);
        Command c = new Command(name == null ? "a command" : name, s);
        c.error = e;
        handler.handle(c);
        c.evaluate();
    }

    private Object topLevel(TclScanner s) {
        if (s.error != null) throw new XdcException(s.error, null);
        String name = s.kind(0) == TclScanner.PLAIN && !s.isExpanded(0) ? name(s, 0) : null;
        if (name != null && !isBuiltin(name) && !procs.containsKey(name) && !(inProc && hasValue(name))) {
            String property = name.equals("set_property") ? property(s) : null;
            if (!handler.reads(name, property) && !changesState(s)) {
                handler.handle(new Command(name, s));
                return valueOfHandled(name);
            }
        }
        return command(s, 0, s.numTokens, true);
    }

    /** Whether a command gives objects, which a procedure returns if it is its last one */
    private static boolean hasValue(String name) {
        return name.startsWith("get_") || name.startsWith("all_") || name.startsWith("create_")
                || name.equals("current_design") || name.equals("filter");
    }

    /** The value of a command that the handler got: only for constraints it is known that they have none */
    private static Object valueOfHandled(String name) {
        return name.startsWith("set_") || name.startsWith("add_") || name.equals("group_path") ? "" : null;
    }

    /** The names of commands, properties and options met, not to make a new string for each */
    private final String[] names = new String[256];

    private String name(TclScanner s, int t) {
        int from = s.tokens[t + TclScanner.START];
        int to = s.tokens[t + TclScanner.END];
        int h = to - from;
        for (int i = from; i < to; i++) h = h * 31 + s.buf[i];
        h &= names.length - 1;
        if (names[h] == null || !s.is(t, names[h])) names[h] = s.text(t);
        return names[h];
    }

    /** The property name of a set_property command, see {@link Handler#reads} */
    private String property(TclScanner s) {
        for (int t = s.next(0); t < s.numTokens; t = s.next(t)) {
            String w = s.kind(t) == TclScanner.PLAIN ? name(s, t) : s.text(t);
            if (w == null || !w.startsWith("-") || w.length() < 2) return w;
            if ("-dict".startsWith(w)) return "-dict";
            if (!"-quiet".startsWith(w) && !"-verbose".startsWith(w)) return null;
        }
        return null;
    }

    /** Whether commands nested in a command may be others than object queries, which have effects on later ones */
    private static boolean changesState(TclScanner s) {
        for (int t = TclScanner.SIZE; t < s.numTokens; t += TclScanner.SIZE) {
            int k = s.kind(t);
            if (k != TclScanner.COMMAND && k != TclScanner.SEPARATOR) continue;
            int word = t + TclScanner.SIZE;
            if (word >= s.numTokens || s.kind(word) != TclScanner.PLAIN) return true;
            int c = s.tokens[word + TclScanner.START];
            if (!s.starts(c, "get_") && !s.starts(c, "all_") && !s.is(word, "current_design") && !s.is(word, "list")
                    && !s.is(word, "filter")) {
                return true;
            }
        }
        return false;
    }

    /** The value of a word */
    Object word(TclScanner s, int t) {
        String text = s.text(t);
        if (text != null) return text;
        int sub = t + TclScanner.SIZE;
        boolean isOne = s.before(sub) == s.tokens[t + TclScanner.START] && s.after(sub) == s.tokens[t + TclScanner.END];
        return isOne ? substitution(s, sub) : parts(s, t);
    }

    /** The text of a token with the values of the substitutions in it */
    private Object parts(TclScanner s, int t) {
        int end = s.next(t);
        int from = s.tokens[t + TclScanner.START];
        int to = s.tokens[t + TclScanner.END];
        List<Object> parts = new ArrayList<>();
        boolean strings = true;
        for (int sub = t + TclScanner.SIZE; sub < end; sub = s.next(sub)) {
            if (s.before(sub) > from) parts.add(s.unescape(from, s.before(sub)));
            Object v = substitution(s, sub);
            strings &= v instanceof String;
            parts.add(v);
            from = s.after(sub);
        }
        if (to > from) parts.add(s.unescape(from, to));
        XdcText v = new XdcText(parts, false);
        return strings ? v.toString() : v;
    }

    private Object substitution(TclScanner s, int t) {
        int from = s.tokens[t + TclScanner.START];
        if (s.kind(t) == TclScanner.VARIABLE) {
            String name = new String(s.buf, from, s.tokens[t + TclScanner.END] - from);
            boolean isPlain = s.next(t) == t + TclScanner.SIZE && name.indexOf('\\') < 0 || s.buf[from - 1] == '{';
            return variable(isPlain ? name : text(parts(s, t)));
        }
        // [script]: the value of its last command
        Object v = "";
        int end = s.next(t);
        for (int c = t + TclScanner.SIZE; c < end; ) {
            int e = c;
            while (e < end && s.kind(e) != TclScanner.SEPARATOR) e = s.next(e);
            if (e > c) v = command(s, c, e, false);
            c = e + TclScanner.SIZE;
        }
        return v;
    }

    /** The variables that one of a name is, or would be, one of */
    private Map<String, Object> variables(String name) {
        boolean isGlobal = name.startsWith("::") || globalNames.contains(array(name));
        return isGlobal ? globals : variables;
    }

    /** The name of the array that a variable name is one of an element of, else the name */
    private static String array(String name) {
        int i = name.endsWith(")") ? name.indexOf('(') : -1;
        return i < 0 ? name : name.substring(0, i);
    }

    /** The name of a variable as a key: without the leading "::" of a global one */
    private static String key(String name) {
        return name.startsWith("::") ? name.substring(2) : name;
    }

    /** The value of a variable, or null if it is not set */
    private Object get(String name) {
        return variables(name).get(key(name));
    }

    private Object put(String name, Object value) {
        set(variables(name), key(name), value);
        return value;
    }

    /** Sets a variable, or removes it with the value null. */
    private void set(Map<String, Object> map, String key, Object value) {
        Object old = value == null ? map.remove(key) : map.put(key, value);
        if (undo != null) undo.add(() -> set(map, key, old));
    }

    private Object variable(String name) {
        Object v = get(name);
        if (v == null) throw new XdcException("an undefined Tcl variable", "undefined Tcl variable " + name);
        return v;
    }

    /** Evaluates the command of the words from one token to another. */
    private Object command(TclScanner s, int from, int to, boolean topLevel) {
        List<Object> args = new ArrayList<>(4);
        String name = s.kind(from) == TclScanner.PLAIN && !s.isExpanded(from) ? name(s, from) : null;
        for (int t = name == null ? from : s.next(from); t < to; t = s.next(t)) {
            if (s.isExpanded(t)) {
                for (Object e : elements(word(s, t))) args.add(value(e));
            } else {
                args.add(word(s, t));
            }
        }
        if (name == null) name = args.isEmpty() ? "" : text(args.remove(0));
        return name.isEmpty() ? "" : command(name, args, s, topLevel);
    }

    private Object command(String name, List<Object> args, TclScanner s, boolean topLevel) {
        if (isBuiltin(name)) {
            try {
                return builtin(name, args, s, topLevel);
            } catch (NumberFormatException | IndexOutOfBoundsException e) {
                throw usage(name);
            } catch (XdcException e) {
                if (e != KEPT) throw e;
                return keep(name, args, s, topLevel);
            }
        }
        String[] proc = procs.isEmpty() ? null : procs.get(name);
        if (proc != null) {
            Object v = call(proc, args);
            if (v == null && !topLevel) {
                throw new XdcException(XdcException.UNSUPPORTED, "unsupported command that a procedure ends with");
            }
            return v;
        }
        boolean isNested = !topLevel || inProc && hasValue(name);
        boolean creates = isNested && name.startsWith("create_");
        if (isNested && !creates) return queries.query(name, args, scope, commandIndex);
        handle(name, args, s);
        if (!creates) return valueOfHandled(name);
        // The object that it creates
        boolean pblock = name.equals("create_pblock");
        boolean clock = name.equals("create_clock") || name.equals("create_generated_clock");
        int at = pblock ? args.size() - 1 : args.indexOf("-name") + 1;
        return new XdcQuery(queries, pblock ? "get_pblocks" : at > 0 && clock ? "get_clocks" : name,
                pblock || at > 0 ? args.subList(at, at + 1) : args, scope, commandIndex);
    }

    private void handle(String name, List<Object> args, TclScanner s) {
        Command c = new Command(name, s);
        c.args = args;
        handler.handle(c);
    }

    /** The commands that have or run a script, or change a variable */
    private static final Set<String> SCRIPTS = new HashSet<>(Arrays.asList("append", "catch", "eval", "expr", "for",
            "foreach", "if", "incr", "lappend", "set", "unset", "while"));
    /** What may change variables in a script or asks for them (1: their names), or reads an element of an array (2) by
     * the value of a variable or command, for which all are needed */
    private static final Pattern CHANGES = Pattern.compile(
            "(?<![\\w$])(?:set|unset|incr|l?append|foreach|global|info\\s+exists)\\s+"
            + "(\\{[^{}]*\\}|\"[^\"]*\"|[^\\s;\\[\\]{}]+)|\\$([\\w:]+\\()[^)]*[$\\[]");
    /** A global variable in a procedure */
    private static final Pattern GLOBAL = Pattern.compile("\\$\\{?(::[\\w:]+)");
    private static final Pattern INSTANCE = Pattern.compile("[;\\[{\n]\\s*\"?current_instance(?![\\w/:])");
    /** The variable of a catch command, after its script */
    private static final Pattern CAUGHT = Pattern.compile("\\}\\s+\\{?([\\w:]+)");

    /**
     * Gives the handler one of Tcl's commands that is not run, or makes a query of a nested one. Variables that it does
     * not change are replaced by their values in it.
     */
    private Object keep(String name, List<Object> args, TclScanner s, boolean topLevel) {
        boolean isScript = SCRIPTS.contains(name);
        Set<String> changed = isScript ? changes(name, args, s) : Collections.emptySet();
        // (in a procedure, what only has a value is no command of its own)
        if (inProc && changed.isEmpty() && (!isScript || name.equals("expr"))) topLevel = false;
        // Variables that are not set any more, but in what the handler has, are unset there
        List<String> unset = new ArrayList<>();
        for (String n : isScript ? keptNames : Collections.<String>emptySet()) {
            if (variables.containsKey(n) || globals.containsKey(n) || changed.contains(n)) continue;
            Set<String> one = Collections.singleton(n);
            if (refersTo(args, one, null)) {
                throw new XdcException(XdcException.UNSUPPORTED, "unsupported unset in an argument of " + name);
            }
            // (after what is made of their values is set, see define)
            if (globals.values().stream().anyMatch(v -> refersTo(v, one, null))
                    || variables.values().stream().anyMatch(v -> refersTo(v, one, null))) {
                changed.add(n);
            } else {
                unset.add(n);
            }
        }
        // (what is nested may be run several times: the command around it has to be kept)
        if (!changed.isEmpty() && !topLevel) throw KEPT;
        if (topLevel && undo != null) {
            List<Runnable> all = undo;
            undo = null;
            for (int i = all.size() - 1; i >= 0; i--) all.get(i).run();
        }
        if (!changed.isEmpty()) define(changed, name, s);
        for (String n : unset) handle("unset", Arrays.asList("-nocomplain", n), s);
        keptNames.removeAll(unset);
        List<Object> kept = new ArrayList<>();
        for (int i = 0; i < args.size(); i++) kept.add(kept(name, args, i, changed));
        if (!topLevel) return new XdcQuery(queries, name, kept, scope, commandIndex);
        handle(name, kept, s);
        for (String n : changed) {
            put(n, new XdcQuery(queries, "set", Collections.singletonList(key(n)), scope, commandIndex));
        }
        return null;
    }

    /**
     * Gives the handler the values of the variables that a command kept may change, and of those (added to them) whose
     * values are made of these.
     */
    private void define(Set<String> changed, String command, TclScanner s) {
        // (all variables that the handler has are global ones)
        Set<String> names = new HashSet<>();
        for (String n : changed) names.add(key(n));
        for (int size = -1; size < names.size(); ) {
            size = names.size();
            for (Map.Entry<String, Object> e : variables.entrySet()) {
                if (refersTo(e.getValue(), names, e.getKey()) && names.add(e.getKey())) changed.add(e.getKey());
            }
        }
        XdcException unsupported = new XdcException(XdcException.UNSUPPORTED,
                "unsupported use of variables in " + command);
        for (Map.Entry<String, Object> e : globals.entrySet()) {
            boolean isChanged = changed.contains(e.getKey()) && variables(e.getKey()) == globals
                    || changed.contains("::" + e.getKey());
            if (!isChanged && refersTo(e.getValue(), names, null)) throw unsupported;
        }
        // Each before those that its value is made of
        for (List<String> todo = new ArrayList<>(changed); !todo.isEmpty(); ) {
            String n = null;
            for (int i = 0; n == null && i < todo.size(); i++) {
                Set<String> one = Collections.singleton(key(todo.get(i)));
                if (todo.stream().noneMatch(m -> refersTo(get(m), one, key(m)))) n = todo.remove(i);
            }
            if (n == null) throw unsupported;
            Object v = get(n);
            if (v == null) {
                if (keptNames.contains(key(n))) handle("unset", Arrays.asList("-nocomplain", key(n)), s);
            } else if (!isKept(v) || !((XdcQuery) v).args.get(0).equals(key(n))) {
                handle("set", Arrays.asList(key(n), v), s);
            }
        }
        keptNames.addAll(names);
    }

    /** Whether the value of a variable is what a command kept made it */
    private static boolean isKept(Object v) {
        return v instanceof XdcQuery && ((XdcQuery) v).command.equals("set");
    }

    /** Whether a value has that of one of some variables, other than a given one, after a command kept */
    private static boolean refersTo(Object v, Set<String> names, String except) {
        if (isKept(v)) {
            Object n = ((XdcQuery) v).args.get(0);
            return !n.equals(except) && names.contains(n);
        }
        if (v instanceof XdcQuery || v instanceof XdcText || v instanceof List) {
            for (Object e : v instanceof XdcQuery ? ((XdcQuery) v).args : v instanceof XdcText ? ((XdcText) v).parts
                    : (List<?>) v) {
                if (refersTo(e, names, except)) return true;
            }
        }
        return false;
    }

    /** The variables that a command kept may change, and others it has to have; gives the handler its procedures. */
    private Set<String> changes(String command, List<Object> args, TclScanner s) {
        StringBuilder text = new StringBuilder(command);
        for (Object a : args) text.append(" {").append(a instanceof String ? a : "").append('}');
        Set<String> names = new TreeSet<>();
        Set<String> called = new HashSet<>();
        for (int size = -1; size < called.size(); ) {
            size = called.size();
            for (Map.Entry<String, String[]> p : procs.entrySet()) {
                if (text.indexOf(p.getKey()) < 0 || !called.add(p.getKey())) continue;
                String body = p.getValue()[1];
                text.append('\n').append(body);
                for (Matcher m = GLOBAL.matcher(body); m.find(); ) names.add(m.group(1));
                if (keptProcs.put(p.getKey(), p.getValue()) != p.getValue()) {
                    handle("proc", Arrays.asList(p.getKey(), p.getValue()[0], body), s);
                }
            }
        }
        if (INSTANCE.matcher(text).find()) {
            throw new XdcException(XdcException.UNSUPPORTED, "unsupported current_instance in " + command);
        }
        for (Matcher m = CHANGES.matcher(text); m.find(); ) {
            for (String n : splitList(m.group(1) == null ? m.group(2) + ")" : m.group(1).replaceAll("[{}\"]", " "))) {
                String array = array(n);
                if (array.indexOf('$') >= 0) {
                    throw new XdcException(XdcException.UNSUPPORTED,
                            "unsupported variable name " + n + " in " + command);
                }
                boolean isElement = !array.equals(n) && n.indexOf('$') < 0 && m.group(1) != null;
                if (isElement || array.equals(n)) names.add(n);
                for (String e : variables(n).keySet()) {
                    if (!isElement && e.startsWith(key(array) + "(")) names.add(e);
                }
            }
        }
        for (Matcher m = CAUGHT.matcher(text); text.indexOf("catch") >= 0 && m.find(); ) names.add(m.group(1));
        return names;
    }

    /** An argument of a command that is not run: in a script or expression, variables that it does not change have
     * their values. */
    private Object kept(String command, List<Object> args, int i, Set<String> changed) {
        Object arg = args.get(i);
        boolean ofIf = command.equals("if");
        boolean isExpr = command.equals("expr") || (ofIf || command.equals("while")) && i == 0
                || ofIf && args.get(i - 1).equals("elseif") || command.equals("for") && i == 1;
        boolean isScript = isExpr || ofIf || command.equals("while") || command.equals("for")
                || command.equals("eval") || command.equals("catch") && i == 0 || command.equals("foreach") && i == 2;
        if (!isScript || !(arg instanceof String)) return arg;
        String script = (String) arg;
        List<Object> parts = new ArrayList<>();
        int from = 0;
        for (int d = script.indexOf('$'); d >= 0; d = script.indexOf('$', d + 1)) {
            boolean braces = script.startsWith("{", d + 1);
            int start = braces ? d + 2 : d + 1;
            int end = start;
            while (end < script.length() && TclScanner.isNameChar(script.charAt(end))) end++;
            if (script.startsWith("(", end)) end = script.indexOf(')', end) + 1;
            String name = script.substring(start, Math.max(start, end));
            Object v = get(name);
            if (v == null || changed.contains(name) || changed.contains(key(name))
                    || d > 0 && script.charAt(d - 1) == '\\') {
                continue;
            }
            parts.add(script.substring(from, d));
            parts.add(isText(v) ? substitute(toText(v), isExpr) : v);
            from = braces ? end + 1 : end;
        }
        if (from == 0) return script;
        parts.add(script.substring(from));
        return new XdcText(parts, true);
    }

    /** What gives a text in a script or an expression wherever a variable may be: in a bare or in a quoted word */
    private static String substitute(String text, boolean isExpr) {
        boolean asIs = isExpr ? XdcOptions.isNumber(text)
                : !XDCTools.nameNeedsQuoting(text) || !XDCTools.pinNameNeedsQuoting(text);
        return asIs ? text : "[join {" + XDCTools.quotedName(text) + "}]";
    }

    /** Whether a value is a string, or has only strings */
    static boolean isText(Object v) {
        if (v instanceof XdcQuery || !(v instanceof List || v instanceof XdcText)) return v instanceof String;
        for (Object e : v instanceof XdcText ? ((XdcText) v).parts : (List<?>) v) {
            if (!isText(e)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------------------------------
    // Tcl's commands
    // ------------------------------------------------------------------------------------------

    private static final Set<String> BUILTINS = new HashSet<>(Arrays.asList("append", "break",
            "catch", "concat", "continue", "current_instance", "eval", "expr", "for", "foreach", "global", "if", "incr",
            "info", "join", "lappend", "lindex", "list", "llength", "lrange", "lsort", "proc", "puts", "return", "set",
            "split", "string", "unset", "while"));

    private static boolean isBuiltin(String name) {
        return BUILTINS.contains(name);
    }

    private static XdcException usage(String name) {
        return new XdcException("wrong arguments of " + name, null);
    }

    private Object script(Object body, boolean topLevel) {
        TclScanner s = new TclScanner(text(body));
        Object v = "";
        while (s.next()) {
            if (!topLevel && s.error != null) throw new XdcException(s.error, null);
            v = topLevel ? run(s) : command(s, 0, s.numTokens, false);
        }
        return v;
    }

    private boolean isTrue(Object condition) {
        return TclExpr.isTrue(this, text(condition));
    }

    /** Whether a catch command is run, which errors are for */
    private boolean catching;

    private Object builtin(String name, List<Object> args, TclScanner s, boolean topLevel) {
        int n = args.size();
        String first = n > 0 && args.get(0) instanceof String ? (String) args.get(0) : "";
        switch (name) {
            case "set":
                if (n == 1) return variable(first);
                if (n != 2) throw usage(name);
                return put(first, args.get(1));
            case "unset":
                for (Object a : args) {
                    String v = toText(a);
                    for (String k : new ArrayList<>(variables(v).keySet())) {
                        if (k.equals(key(v)) || k.startsWith(key(v) + "(")) set(variables(v), k, null);
                    }
                }
                return "";
            case "global":
                if (variables != globals) {
                    for (Object a : args) globalNames.add(key(toText(a)));
                }
                return "";
            case "incr": {
                if (n < 1 || n > 2) throw usage(name);
                String v = get(first) == null ? "0" : text(get(first));
                return put(first, TclExpr.evaluate(this, v + " + (" + (n == 2 ? text(args.get(1)) : "1") + ")")
                        .toString());
            }
            case "append": {
                if (n < 1) throw usage(name);
                List<Object> parts = new ArrayList<>(args.subList(1, n));
                if (isKept(get(first))) throw KEPT;
                if (get(first) != null) parts.add(0, get(first));
                XdcText v = new XdcText(parts, false);
                return put(first, parts.stream().allMatch(p -> p instanceof String) ? v.toString() : v);
            }
            case "lappend": {
                if (n < 1) throw usage(name);
                if (isKept(get(first))) throw KEPT;
                Joined l = new Joined();
                if (get(first) != null) addElements(get(first), l);
                addElements(args.subList(1, n), l);
                return put(first, l);
            }
            case "list":
                return args;
            case "concat": {
                Joined l = new Joined();
                for (Object a : args) addElements(a, l);
                return l;
            }
            case "llength":
                if (n != 1) throw usage(name);
                return Integer.toString(elements(args.get(0)).size());
            case "lindex": {
                if (n != 2) throw usage(name);
                List<Object> l = elements(args.get(0));
                int i = position(args.get(1), l.size());
                return i < 0 || i >= l.size() ? "" : value(l.get(i));
            }
            case "lrange": {
                if (n != 3) throw usage(name);
                List<Object> l = elements(args.get(0));
                int from = Math.max(0, position(args.get(1), l.size()));
                int to = Math.min(l.size(), position(args.get(2), l.size()) + 1);
                return from >= to ? new ArrayList<>() : new ArrayList<>(l.subList(from, to));
            }
            case "lsort":
                return sort(args);
            case "join": {
                if (n < 1 || n > 2) throw usage(name);
                List<String> l = new ArrayList<>();
                for (Object e : elements(args.get(0))) l.add(toText(e));
                return String.join(n > 1 ? toText(args.get(1)) : " ", l);
            }
            case "split": {
                if (n < 1) throw usage(name);
                String t = text(args.get(0));
                String at = n > 1 ? toText(args.get(1)) : " \t\n";
                List<Object> l = new ArrayList<>();
                int from = 0;
                for (int i = 0; i < t.length(); i++) {
                    if (!at.isEmpty() && at.indexOf(t.charAt(i)) < 0) continue;
                    l.add(t.substring(from, at.isEmpty() ? i + 1 : i));
                    from = i + 1;
                }
                if (!at.isEmpty() && !t.isEmpty()) l.add(t.substring(from));
                return l;
            }
            case "string":
                return string(args);
            case "expr": {
                StringBuilder sb = new StringBuilder();
                for (Object a : args) sb.append(sb.length() > 0 ? " " : "").append(text(a));
                return TclExpr.evaluate(this, sb.toString()).toString();
            }
            case "if":
                if (topLevel) undo = new ArrayList<>();
                for (int i = 0; i < n; i++) {
                    boolean yes = isTrue(args.get(i));
                    int body = i + 1 < n && args.get(i + 1).equals("then") ? i + 2 : i + 1;
                    if (body >= n) throw usage(name);
                    if (yes) return script(args.get(body), topLevel);
                    i = body + 1;
                    if (i >= n) break;
                    if (args.get(i).equals("elseif")) continue;
                    return script(args.get(args.get(i).equals("else") ? i + 1 : i), topLevel);
                }
                return "";
            case "foreach": {
                if (n != 3) throw usage(name);
                List<String> vars = splitList(toText(args.get(0)));
                if (vars.isEmpty()) throw usage(name);
                List<Object> l = elements(args.get(1));
                for (int i = 0; i < l.size(); i += vars.size()) {
                    for (int k = 0; k < vars.size(); k++) {
                        put(vars.get(k), i + k < l.size() ? value(l.get(i + k)) : "");
                    }
                    if (!iterate(args.get(2), topLevel)) break;
                }
                return "";
            }
            case "for":
                if (n != 4) throw usage(name);
                boolean ran = false;
                if (topLevel) undo = new ArrayList<>();
                try {
                    for (script(args.get(0), false); isTrue(args.get(1)); script(args.get(2), false)) {
                        ran = true;
                        if (!iterate(args.get(3), topLevel)) break;
                    }
                } catch (XdcException e) {
                    if (e != KEPT || !ran) throw e;
                    throw new XdcException(XdcException.UNSUPPORTED, "unsupported condition of a for loop that has run");
                }
                return "";
            case "while":
                if (n != 2) throw usage(name);
                do {
                    if (topLevel) undo = new ArrayList<>();
                } while (isTrue(args.get(0)) && iterate(args.get(1), topLevel));
                return "";
            case "break":
                throw Jump.BREAK;
            case "continue":
                throw Jump.CONTINUE;
            case "return":
                throw new Jump(n > 0 ? args.get(n - 1) : "");
            case "proc":
                if (n != 3) throw usage(name);
                procs.put(first, new String[]{toText(args.get(1)), toText(args.get(2))});
                return "";
            case "catch":
                if (n < 1) throw usage(name);
                boolean outer = catching;
                catching = true;
                try {
                    Object v = script(args.get(0), topLevel);
                    // (at the top level, the commands have been run: what is kept is taken to have no error)
                    if (topLevel) {
                        use(v);
                    } else {
                        need(v);
                    }
                    if (n > 1) put(toText(args.get(1)), v == null ? "" : v);
                    return "0";
                } catch (XdcException e) {
                    if (e == KEPT) throw topLevel ? new XdcException(XdcException.UNSUPPORTED, null) : e;
                    if (n > 1) put(toText(args.get(1)), e.getMessage());
                    return "1";
                } finally {
                    catching = outer;
                }
            case "eval": {
                StringBuilder sb = new StringBuilder();
                for (Object a : args) sb.append(text(a)).append(' ');
                return script(sb.toString(), topLevel);
            }
            case "info":
                if (n != 2 || !first.equals("exists")) throw usage(name);
                String v = toText(args.get(1));
                if (isKept(get(v))) throw KEPT;
                return get(v) != null || variables(v).keySet().stream().anyMatch(k -> k.startsWith(key(v) + "("))
                        ? "1" : "0";
            case "puts":
                return "";
            case "current_instance":
                return currentInstance(args, s, topLevel);
            default:
                throw new IllegalStateException(name);
        }
    }

    /** Runs the body of a loop once. */
    private boolean iterate(Object body, boolean topLevel) {
        try {
            script(body, topLevel);
        } catch (Jump j) {
            if (j == Jump.BREAK) return false;
            if (j != Jump.CONTINUE) throw j;
        }
        return true;
    }

    /** Runs a procedure, giving its value, or null if it is not known. */
    private Object call(String[] proc, List<Object> args) {
        Map<String, Object> outer = variables;
        Set<String> outerNames = globalNames;
        boolean outerInProc = inProc;
        List<String> params = splitList(proc[0]);
        boolean takesAny = !params.isEmpty() && splitList(params.get(params.size() - 1)).get(0).equals("args");
        if (args.size() > params.size() && !takesAny) throw usage("proc");
        Map<String, Object> local = new HashMap<>();
        for (int i = 0; i < params.size(); i++) {
            List<String> p = splitList(params.get(i));
            if (takesAny && i == params.size() - 1) {
                local.put("args", new ArrayList<>(args.subList(Math.min(i, args.size()), args.size())));
            } else if (i < args.size()) {
                local.put(p.get(0), args.get(i));
            } else if (p.size() > 1) {
                local.put(p.get(0), p.get(1));
            } else {
                throw usage("proc");
            }
        }
        List<Runnable> outerUndo = undo;
        if (undo != null) {
            undo.add(() -> {
                throw new XdcException(XdcException.UNSUPPORTED, "unsupported procedure in a condition");
            });
        }
        variables = local;
        globalNames = new HashSet<>();
        inProc = true;
        try {
            return script(proc[1], true);
        } catch (Jump j) {
            return j.value == null ? "" : j.value;
        } finally {
            variables = outer;
            globalNames = outerNames;
            inProc = outerInProc;
            undo = outerUndo;
        }
    }

    /** An index of a list or string: a number, or "end" and possibly minus a number */
    private int position(Object v, int size) {
        String t = toText(v).trim().replace("end", Integer.toString(size - 1));
        return ((Number) TclExpr.evaluate(this, t)).intValue();
    }

    private Object sort(List<Object> args) {
        if (args.isEmpty()) throw usage("lsort");
        int n = args.size() - 1;
        XdcOptions o = new XdcOptions(args.subList(0, n), new String[]{"-unique", "-decreasing", "-increasing",
            "-ascii", "-dictionary", "-integer", "-real"}, new String[0]);
        if (!o.getPositional().isEmpty() || !o.getUnknown().isEmpty()) throw usage("lsort");
        // (of the options for the same thing, the last one counts)
        String by = "-ascii";
        boolean decreasing = false;
        for (Map.Entry<String, Object> e : o.getSequence()) {
            if (e.getKey().endsWith("creasing")) {
                decreasing = e.getKey().equals("-decreasing");
            } else if (!e.getKey().equals("-unique")) {
                by = e.getKey();
            }
        }
        // The elements by what they are compared by
        List<Map.Entry<Object, Object>> l = new ArrayList<>();
        for (Object e : elements(args.get(n))) {
            Object key = toText(e);
            if (by.equals("-integer") || by.equals("-real")) {
                key = TclExpr.number((String) key);
                if (key == null || by.equals("-integer") && !(key instanceof Long)) throw usage("lsort");
                // (0.0 for -0.0, which is the same)
                if (by.equals("-real")) key = ((Number) key).doubleValue() + 0.0;
            }
            l.add(new AbstractMap.SimpleEntry<>(key, e));
        }
        boolean isDictionary = by.equals("-dictionary");
        Comparator<Map.Entry<Object, Object>> c = (a, b) -> compare(a.getKey(), b.getKey(), isDictionary);
        l.sort(decreasing ? c.reversed() : c);
        List<Object> sorted = new ArrayList<>(l.size());
        for (int i = 0; i < l.size(); i++) {
            // (of equal ones, -unique keeps the last)
            if (o.has("-unique") && i + 1 < l.size() && c.compare(l.get(i), l.get(i + 1)) == 0) continue;
            sorted.add(l.get(i).getValue());
        }
        return sorted;
    }

    private static int compare(Object a, Object b, boolean isDictionary) {
        if (a instanceof Long) return Long.compare((Long) a, (Long) b);
        if (a instanceof Double) return Double.compare((Double) a, (Double) b);
        return isDictionary ? compareAsInDictionary((String) a, (String) b) : ((String) a).compareTo((String) b);
    }

    /**
     * The order of lsort -dictionary: without case, and by value for the numbers in the texts. If that is the same, by
     * the first difference in case (capitals first) or in the number of leading zeros.
     */
    static int compareAsInDictionary(String a, String b) {
        int second = 0;
        int i = 0;
        int j = 0;
        while (i < a.length() && j < b.length()) {
            char c = a.charAt(i);
            char d = b.charAt(j);
            if (isDigit(c) && isDigit(d)) {
                int from = i;
                int fromB = j;
                while (a.charAt(i) == '0' && i + 1 < a.length() && isDigit(a.charAt(i + 1))) i++;
                while (b.charAt(j) == '0' && j + 1 < b.length() && isDigit(b.charAt(j + 1))) j++;
                if (second == 0) second = i - from - (j - fromB);
                from = i;
                fromB = j;
                while (i < a.length() && isDigit(a.charAt(i))) i++;
                while (j < b.length() && isDigit(b.charAt(j))) j++;
                int diff = i - from - (j - fromB);
                if (diff == 0) diff = a.substring(from, i).compareTo(b.substring(fromB, j));
                if (diff != 0) return diff;
                continue;
            }
            int diff = Character.toLowerCase(c) - Character.toLowerCase(d);
            if (diff != 0) return diff;
            if (second == 0) second = c - d;
            i++;
            j++;
        }
        int diff = a.length() - i - (b.length() - j);
        return diff != 0 ? diff : second;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    /**
     * Tcl's string match, which unlike the patterns of object queries has sets such as [a-z], and a backslash for the
     * character after it.
     */
    static boolean globMatches(String p, String text) {
        int i = 0;
        int j = 0;
        // Where to go on after the last '*' if there is no match with what it stands for so far
        int star = -1;
        int from = 0;
        while (j < text.length()) {
            if (p.startsWith("*", i)) {
                star = ++i;
                from = j;
                continue;
            }
            int next = matchOne(p, i, text.charAt(j));
            if (next < 0 && star < 0) return false;
            i = next < 0 ? star : next;
            j = next < 0 ? ++from : j + 1;
        }
        while (p.startsWith("*", i)) i++;
        return i == p.length();
    }

    /** The position in a pattern after what a character matches there, or -1 if it does not */
    private static int matchOne(String p, int i, char c) {
        if (i == p.length()) return -1;
        char d = p.charAt(i++);
        if (d == '\\') return i < p.length() && p.charAt(i) == c ? i + 1 : -1;
        if (d != '[') return d == '?' || d == c ? i : -1;
        for (boolean found = false; !found; ) {
            if (i == p.length() || p.charAt(i) == ']') return -1;
            char low = p.charAt(i++);
            char high = low;
            if (p.startsWith("-", i)) {
                if (++i == p.length()) return -1;
                high = p.charAt(i++);
            }
            found = Math.min(low, high) <= c && c <= Math.max(low, high);
        }
        int end = p.indexOf(']', i);
        return end < 0 ? p.length() : end + 1;
    }

    /** The number of arguments of the string commands (trim: or one less), after the options of the first three */
    private static final Map<String, Integer> STRING = new HashMap<>();
    static {
        for (String op : new String[]{"compare", "equal", "match", "first", "last", "index", "map", "trim"}) {
            STRING.put(op, 2);
        }
        for (String op : new String[]{"length", "tolower", "toupper"}) STRING.put(op, 1);
        STRING.put("range", 3);
    }

    private Object string(List<Object> args) {
        for (Object a : args) need(a);
        if (args.size() < 2) throw usage("string");
        String op = toText(args.get(0));
        if (!STRING.containsKey(op)) {
            throw new XdcException(XdcException.UNSUPPORTED, "unsupported nested command string " + op);
        }
        boolean compares = op.equals("compare") || op.equals("equal");
        boolean nocase = false;
        int length = Integer.MAX_VALUE;
        int at = 1;
        for (; (compares || op.equals("match")) && args.size() - at > 2; at++) {
            String o = toText(args.get(at));
            if (o.length() > 1 && "-nocase".startsWith(o) && (compares || !nocase)) {
                nocase = true;
            } else if (o.length() > 1 && "-length".startsWith(o) && compares) {
                Object l = TclExpr.number(toText(args.get(++at)));
                if (!(l instanceof Long) || ((Long) l).intValue() != (Long) l) throw usage("string " + op);
                length = ((Long) l).intValue();
            } else {
                throw usage("string " + op);
            }
        }
        int n = args.size() - at;
        if (n != STRING.get(op) && !(op.equals("trim") && n == 1)) throw usage("string " + op);
        String a = toText(args.get(at));
        String b = n > 1 ? toText(args.get(at + 1)) : "";
        if (nocase) {
            a = a.toLowerCase(Locale.ROOT);
            b = b.toLowerCase(Locale.ROOT);
        }
        if (compares && length >= 0) {
            a = a.substring(0, Math.min(length, a.length()));
            b = b.substring(0, Math.min(length, b.length()));
        }
        switch (op) {
            case "compare":
                return Integer.toString(Integer.signum(a.compareTo(b)));
            case "equal":
                return a.equals(b) ? "1" : "0";
            case "match":
                return globMatches(a, b) ? "1" : "0";
            case "length":
                return Integer.toString(a.length());
            case "tolower":
                return a.toLowerCase(Locale.ROOT);
            case "toupper":
                return a.toUpperCase(Locale.ROOT);
            case "trim":
                return n > 1 ? a.replaceAll("^[\\Q" + b + "\\E]+|[\\Q" + b + "\\E]+$", "") : a.trim();
            case "first":
                return Integer.toString(b.indexOf(a));
            case "last":
                return Integer.toString(b.lastIndexOf(a));
            case "index": {
                int i = position(args.get(2), a.length());
                return i < 0 || i >= a.length() ? "" : a.substring(i, i + 1);
            }
            case "range": {
                int from = Math.max(0, position(args.get(2), a.length()));
                int to = Math.min(a.length(), position(args.get(3), a.length()) + 1);
                return from >= to ? "" : a.substring(from, to);
            }
            default: {
                // map
                List<String> map = splitList(a);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < b.length(); ) {
                    int k = 0;
                    while (k + 1 < map.size() && (map.get(k).isEmpty() || !b.startsWith(map.get(k), i))) k += 2;
                    boolean hit = k + 1 < map.size();
                    sb.append(hit ? map.get(k + 1) : b.substring(i, i + 1));
                    i += hit ? map.get(k).length() : 1;
                }
                return sb.toString();
            }
        }
    }

    /**
     * current_instance: an instance relative to the current one ("..", in it, the one above), or none for the top cell.
     * As in Vivado, one that does not exist (also a name with a leading '/') leaves the current instance unchanged.
     */
    private Object currentInstance(List<Object> args, TclScanner s, boolean topLevel) {
        Command c = new Command("current_instance", s);
        c.args = args;
        XdcOptions o = new XdcOptions(args, new String[]{"-quiet", "-verbose"}, new String[0]);
        String path = "";
        Scope to = null;
        for (Object a : o.getPositional()) {
            use(a);
            path = toText(a);
            Object cell = a instanceof List && ((List<?>) a).size() == 1 ? ((List<?>) a).get(0) : null;
            if (cell instanceof XdcObject && ((XdcObject) cell).inst != null) {
                // (by its full name; a primitive has nothing in it: the current instance is unchanged)
                to = queries.index.scope(queries.index.top, ((XdcObject) cell).getName());
                if (to == null) to = scope;
                path = "";
            }
        }
        if (to == null) to = path.isEmpty() ? top : scope;
        for (String rest = path; !rest.isEmpty() && to != null; ) {
            if (rest.equals("..") || rest.startsWith("../")) {
                String up = to.name();
                to = queries.index != null ? to.parent
                        : up.isEmpty() ? null : Scope.ofName(up.substring(0, Math.max(0, up.lastIndexOf('/'))));
                rest = rest.length() > 2 ? rest.substring(3) : "";
            } else if (rest.equals(".")) {
                break;
            } else {
                to = rest.startsWith("/") ? null : queries.index != null ? queries.index.scope(to, rest)
                        : Scope.ofName(to.nameOf(rest));
                break;
            }
        }
        if (to == null) {
            warn("current_instance of a cell that is not found (unchanged)");
        } else {
            scope = to;
        }
        if (topLevel) {
            handler.handle(c);
        }
        return scope.name();
    }
}
