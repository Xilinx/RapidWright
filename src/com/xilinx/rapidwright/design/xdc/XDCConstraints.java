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

package com.xilinx.rapidwright.design.xdc;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.xilinx.rapidwright.util.Pair;

public class XDCConstraints {
    private static final class NetPropertyAssignment {
        final String net;
        final String prop;
        final String value;
        final String scope;

        NetPropertyAssignment(String net, String prop, String value, String scope) {
            this.net = net;
            this.prop = prop;
            this.value = value;
            this.scope = scope == null ? "" : scope;
        }
    }

    private static final class UnsupportedEntry {
        List<UnsupportedConstraintElement> elements;
        /** Absolute current_instance scope before this command executes ("" for root, null for invalid). */
        final String scopeBefore;
        /** Absolute current_instance scope after this command executes ("" for root, null for invalid). */
        String scopeAfter;
        /** Net property assignments recorded after this entry and before the next entry. */
        final List<NetPropertyAssignment> netPropsAfter;

        UnsupportedEntry(List<UnsupportedConstraintElement> elements, String scopeBefore, String scopeAfter) {
            this(elements, scopeBefore, scopeAfter, new ArrayList<>());
        }

        UnsupportedEntry(List<UnsupportedConstraintElement> elements, String scopeBefore, String scopeAfter,
                         List<NetPropertyAssignment> netPropsAfter) {
            this.elements = elements;
            this.scopeBefore = scopeBefore;
            this.scopeAfter = scopeAfter;
            this.netPropsAfter = netPropsAfter;
        }
    }

    private static final class PendingNetProp {
        final String net;
        final String prop;
        final String value;
        final String scope;

        PendingNetProp(String net, String prop, String value, String scope) {
            this.net = net;
            this.prop = prop;
            this.value = value;
            this.scope = scope;
        }
    }

    private static void syncEntryScopeAfterMutation(UnsupportedEntry entry, boolean wasCurrentInstance) {
        if (isRootResetCurrentInstance(entry.elements)) {
            entry.scopeAfter = "";
        } else if (isCurrentInstanceCommand(entry.elements)) {
            // Non-root current_instance whose destination is not resolved here;
            // mark post-scope unknown so emission forces an explicit reset/restore before the next scoped command.
            entry.scopeAfter = null;
        } else if (wasCurrentInstance) {
            entry.scopeAfter = entry.scopeBefore;
        }
    }

    private static final class UnsupportedEntryListView extends AbstractList<UnsupportedConstraintElement> {
        private final UnsupportedEntry entry;

        UnsupportedEntryListView(UnsupportedEntry entry) {
            this.entry = entry;
        }

        @Override
        public UnsupportedConstraintElement get(int index) {
            return entry.elements.get(index);
        }

        @Override
        public int size() {
            return entry.elements.size();
        }

        @Override
        public UnsupportedConstraintElement set(int index, UnsupportedConstraintElement element) {
            boolean wasCurr = isCurrentInstanceCommand(entry.elements);
            UnsupportedConstraintElement old = entry.elements.set(index, element);
            syncEntryScopeAfterMutation(entry, wasCurr);
            return old;
        }

        @Override
        public void add(int index, UnsupportedConstraintElement element) {
            boolean wasCurr = isCurrentInstanceCommand(entry.elements);
            entry.elements.add(index, element);
            modCount++;
            syncEntryScopeAfterMutation(entry, wasCurr);
        }

        @Override
        public UnsupportedConstraintElement remove(int index) {
            boolean wasCurr = isCurrentInstanceCommand(entry.elements);
            UnsupportedConstraintElement removed = entry.elements.remove(index);
            modCount++;
            syncEntryScopeAfterMutation(entry, wasCurr);
            return removed;
        }
    }

    private final class UnsupportedConstraintsView extends AbstractList<List<UnsupportedConstraintElement>> {
        @Override
        public List<UnsupportedConstraintElement> get(int index) {
            return new UnsupportedEntryListView(unsupportedEntries.get(index));
        }

        @Override
        public int size() {
            return unsupportedEntries.size();
        }

        @Override
        public List<UnsupportedConstraintElement> set(int index, List<UnsupportedConstraintElement> element) {
            UnsupportedEntry entry = unsupportedEntries.get(index);
            List<UnsupportedConstraintElement> old = entry.elements;
            boolean wasCurr = isCurrentInstanceCommand(old);
            entry.elements = new ArrayList<>(element);
            syncEntryScopeAfterMutation(entry, wasCurr);
            return old;
        }

        @Override
        public void add(int index, List<UnsupportedConstraintElement> element) {
            String prevScope = index == 0 ? "" : unsupportedEntries.get(index - 1).scopeAfter;
            String afterScope;
            if (isRootResetCurrentInstance(element)) {
                afterScope = "";
            } else if (isCurrentInstanceCommand(element)) {
                afterScope = null;
            } else {
                afterScope = prevScope;
            }
            unsupportedEntries.add(index, new UnsupportedEntry(new ArrayList<>(element), prevScope, afterScope));
            modCount++;
        }

        @Override
        public List<UnsupportedConstraintElement> remove(int index) {
            UnsupportedEntry removed = unsupportedEntries.remove(index);
            if (!removed.netPropsAfter.isEmpty()) {
                List<NetPropertyAssignment> target = index == 0
                        ? leadingNetProps
                        : unsupportedEntries.get(index - 1).netPropsAfter;
                target.addAll(removed.netPropsAfter);
            }
            modCount++;
            return removed.elements;
        }
    }

    private Map<String, PackagePinConstraint> pinConstraints = new HashMap<>();
    private Map<String, ClockConstraint> clockConstraints = new HashMap<>();
    private Map<String, Map<String, String>> cellProperties = new HashMap<>();
    private Map<String, Map<String, String>> netProperties = new HashMap<>();
    /** Net property assignments recorded before the first unsupported constraint entry. */
    private List<NetPropertyAssignment> leadingNetProps = new ArrayList<>();
    private List<UnsupportedEntry> unsupportedEntries = new ArrayList<>();
    private final List<List<UnsupportedConstraintElement>> unsupportedConstraintsView = new UnsupportedConstraintsView();
    private Map<String, PBlockConstraint> pBlockConstraints = new HashMap<>();



    public XDCConstraints(Map<String, PackagePinConstraint> pinConstraints,
                          Map<String, ClockConstraint> clockConstraints,
                          Map<String, Map<String, String>> cellProperties,
                          List<List<UnsupportedConstraintElement>> unsupportedConstraints) {
        this.pinConstraints = pinConstraints;
        this.clockConstraints = clockConstraints;
        this.cellProperties = cellProperties;
        if (unsupportedConstraints != null) {
            String curScope = "";
            for (List<UnsupportedConstraintElement> cmd : unsupportedConstraints) {
                String nextScope;
                if (isRootResetCurrentInstance(cmd)) {
                    nextScope = "";
                } else if (isCurrentInstanceCommand(cmd)) {
                    nextScope = null;
                } else {
                    nextScope = curScope;
                }
                this.unsupportedEntries.add(new UnsupportedEntry(new ArrayList<>(cmd), curScope, nextScope));
                curScope = nextScope;
            }
        }
    }

    private static <T extends Constraint<T>> Map<String,T> cloneMap(Map<String,T> map) {
        return map.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e->e.getValue().clone()));
    }
    private static Map<String,Map<String, String>> cloneStringMap(Map<String,Map<String, String>> map) {
        return map.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e->new HashMap<>(e.getValue())));
    }

    public XDCConstraints clone() {
        XDCConstraints copy = new XDCConstraints(
                cloneMap(pinConstraints),
                cloneMap(clockConstraints),
                cloneStringMap(cellProperties),
                null
        );
        copy.netProperties = cloneStringMap(netProperties);
        copy.leadingNetProps = new ArrayList<>(leadingNetProps);
        for (UnsupportedEntry entry : unsupportedEntries) {
            copy.unsupportedEntries.add(new UnsupportedEntry(
                    new ArrayList<>(entry.elements),
                    entry.scopeBefore,
                    entry.scopeAfter,
                    new ArrayList<>(entry.netPropsAfter)
            ));
        }
        return copy;
    }

    public XDCConstraints() {
    }

    public Map<String, PackagePinConstraint> getPinConstraints() {
        return pinConstraints;
    }

    public Map<String, ClockConstraint> getClockConstraints() {
        return clockConstraints;
    }

    public Map<String, Map<String, String>> getCellProperties() {
        return cellProperties;
    }

    public Map<String, Map<String, String>> getNetProperties() {
        return netProperties;
    }

    /**
     * Records a resolved net property assignment at the current execution position relative to
     * {@link #getUnsupportedConstraints()}, preserving precedence when emitted by {@link #getAllAsXdc()}.
     */
    public void setNetProperty(String netName, String key, String value) {
        setNetProperty(netName, key, value, "");
    }

    /**
     * Records a resolved net property assignment at the current execution position relative to
     * {@link #getUnsupportedConstraints()} under the given {@code current_instance} scope (empty string for root).
     */
    public void setNetProperty(String netName, String key, String value, String scope) {
        netProperties.computeIfAbsent(netName, x -> new HashMap<>()).put(key, value);
        NetPropertyAssignment assignment = new NetPropertyAssignment(netName, key, value, scope);
        if (unsupportedEntries.isEmpty()) {
            leadingNetProps.add(assignment);
        } else {
            unsupportedEntries.get(unsupportedEntries.size() - 1).netPropsAfter.add(assignment);
        }
    }

    public List<List<UnsupportedConstraintElement>> getUnsupportedConstraints() {
        return unsupportedConstraintsView;
    }

    /**
     * Appends an unsupported constraint command along with the active {@code current_instance} scope before and
     * immediately after that command executes ({@code ""} for root, or {@code null} when the scope is invalid).
     */
    public void addUnsupportedConstraint(List<UnsupportedConstraintElement> constraint, String scopeBefore, String scopeAfter) {
        unsupportedEntries.add(new UnsupportedEntry(new ArrayList<>(constraint), scopeBefore, scopeAfter));
    }

    /**
     * Appends an unsupported constraint command along with the active {@code current_instance} scope immediately after
     * that command executes ({@code ""} for root, or {@code null} when the scope is invalid).
     */
    public void addUnsupportedConstraint(List<UnsupportedConstraintElement> constraint, String scopeAfter) {
        String prevScope = unsupportedEntries.isEmpty()
                ? ""
                : unsupportedEntries.get(unsupportedEntries.size() - 1).scopeAfter;
        addUnsupportedConstraint(constraint, prevScope, scopeAfter);
    }

    private static String switchScope(List<String> out, String activeScope, String desiredScope) {
        if (desiredScope == null || desiredScope.equals(activeScope)) {
            return activeScope;
        }
        if (activeScope == null || !activeScope.isEmpty()) {
            out.add("current_instance -quiet");
        }
        if (!desiredScope.isEmpty()) {
            out.add("current_instance " + XDCTools.quotedName(desiredScope));
        }
        return desiredScope;
    }

    private static boolean isCurrentInstanceCommand(List<UnsupportedConstraintElement> cmd) {
        for (UnsupportedConstraintElement elem : cmd) {
            String s = elem.toXdc("");
            if (s.trim().isEmpty()) {
                continue;
            }
            return "current_instance".equals(s);
        }
        return false;
    }

    private static boolean isPlainCurrentInstanceCommand(List<UnsupportedConstraintElement> cmd) {
        if (!isCurrentInstanceCommand(cmd)) {
            return false;
        }
        for (UnsupportedConstraintElement elem : cmd) {
            if (elem instanceof UnsupportedConstraintElement.DesignObjectQueryElement
                    || elem instanceof UnsupportedConstraintElement.CellConstraintElement
                    || elem instanceof UnsupportedConstraintElement.NetConstraintElement
                    || elem instanceof UnsupportedConstraintElement.QuotedWordConstraintElement
                    || elem instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                return false;
            }
        }
        return true;
    }

    private static boolean isRootResetCurrentInstance(List<UnsupportedConstraintElement> cmd) {
        boolean sawCmd = false;
        for (UnsupportedConstraintElement elem : cmd) {
            String s = elem.toXdc("");
            if (s.trim().isEmpty()) {
                continue;
            }
            if (!sawCmd) {
                if (!"current_instance".equals(s)) {
                    return false;
                }
                sawCmd = true;
            } else if (!"-quiet".equals(s) && !"-verbose".equals(s) && !"/".equals(s)) {
                return false;
            }
        }
        return sawCmd;
    }

    /**
     * Returns {@code true} if any direct non-nested, non-query element (such as a stringified cell word)
     * in {@code elements} is out of scope, meaning the enclosing nested getter command itself must run at root.
     */
    private static boolean hasDirectOutOfScopeWord(List<UnsupportedConstraintElement> elements, String activeScope) {
        for (UnsupportedConstraintElement elem : elements) {
            if (elem instanceof UnsupportedConstraintElement.QuotedWordConstraintElement) {
                if (hasDirectOutOfScopeWord(
                        ((UnsupportedConstraintElement.QuotedWordConstraintElement) elem).getParts(), activeScope)) {
                    return true;
                }
            } else if (!(elem instanceof UnsupportedConstraintElement.DesignObjectQueryElement)
                    && !(elem instanceof UnsupportedConstraintElement.NestedCommandConstraintElement)
                    && elem.isOutOfScope(activeScope)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasHoistableOutOfScope(List<UnsupportedConstraintElement> elements, String activeScope) {
        if (activeScope == null || activeScope.isEmpty()) {
            return false;
        }
        for (UnsupportedConstraintElement elem : elements) {
            if (elem instanceof UnsupportedConstraintElement.DesignObjectQueryElement) {
                if (elem.isOutOfScope(activeScope)) {
                    return true;
                }
            } else if (elem instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                List<UnsupportedConstraintElement> inner =
                        ((UnsupportedConstraintElement.NestedCommandConstraintElement) elem).getElements();
                if (hasDirectOutOfScopeWord(inner, activeScope) || hasHoistableOutOfScope(inner, activeScope)) {
                    return true;
                }
            } else if (elem instanceof UnsupportedConstraintElement.QuotedWordConstraintElement
                    && hasHoistableOutOfScope(
                        ((UnsupportedConstraintElement.QuotedWordConstraintElement) elem).getParts(), activeScope)) {
                return true;
            }
        }
        return false;
    }

    private static boolean willHoistOutOfScopeQueries(UnsupportedEntry entry) {
        if (entry.scopeBefore == null || entry.scopeBefore.isEmpty() || isCurrentInstanceCommand(entry.elements)) {
            return false;
        }
        return hasHoistableOutOfScope(entry.elements, entry.scopeBefore);
    }

    private static final Set<String> SCOPED_GETTER_COMMANDS = new HashSet<>(Arrays.asList(
            "get_cells", "get_pins", "get_nets"));

    private static final Set<String> GETTER_NON_PATTERN_VALUE_FLAGS = new HashSet<>(Arrays.asList(
            "-filter", "-of", "-of_objects", "-hsc", "-match_style", "-boundary_type"));

    private static List<List<UnsupportedConstraintElement>> splitByTopLevelSpaces(
            List<UnsupportedConstraintElement> elements) {
        List<List<UnsupportedConstraintElement>> args = new ArrayList<>();
        List<UnsupportedConstraintElement> cur = new ArrayList<>();
        int braceDepth = 0;
        int bracketDepth = 0;
        for (UnsupportedConstraintElement elem : elements) {
            if (braceDepth == 0 && bracketDepth == 0
                    && elem instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                    && " ".equals(elem.toXdc())) {
                if (!cur.isEmpty()) {
                    args.add(cur);
                    cur = new ArrayList<>();
                }
                continue;
            }
            cur.add(elem);
            if (elem instanceof UnsupportedConstraintElement.SyntaxConstraintElement) {
                String s = elem.toXdc();
                for (int i = 0; i < s.length(); i++) {
                    char c = s.charAt(i);
                    if (c == '\\' && i + 1 < s.length()) {
                        i++;
                        continue;
                    }
                    if (c == '{') braceDepth++;
                    else if (c == '}' && braceDepth > 0) braceDepth--;
                    else if (c == '[' && braceDepth == 0) bracketDepth++;
                    else if (c == ']' && braceDepth == 0 && bracketDepth > 0) bracketDepth--;
                }
            }
        }
        if (!cur.isEmpty()) {
            args.add(cur);
        }
        return args;
    }

    private static String qualifyRelativePattern(String pattern, String originalScope) {
        if (originalScope == null || originalScope.isEmpty()
                || pattern.isEmpty() || pattern.startsWith("/")) {
            return pattern;
        }
        return originalScope + "/" + pattern;
    }

    private static String extractPlainNamePattern(List<UnsupportedConstraintElement> item) {
        if (item.size() == 1 && item.get(0) instanceof UnsupportedConstraintElement.NameConstraintElement) {
            return XDCTools.unquotedName(item.get(0).toXdc());
        }
        if (item.size() == 3
                && item.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "{".equals(item.get(0).toXdc())
                && item.get(1) instanceof UnsupportedConstraintElement.NameConstraintElement
                && item.get(2) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "}".equals(item.get(2).toXdc())) {
            return item.get(1).toXdc();
        }
        return null;
    }

    private static final String REGEXP_META = "\\.+*?()[]{}^$|";

    private static String escapeRegexpLiteral(String literal) {
        StringBuilder sb = null;
        for (int i = 0; i < literal.length(); i++) {
            char c = literal.charAt(i);
            if (REGEXP_META.indexOf(c) >= 0) {
                if (sb == null) {
                    sb = new StringBuilder(literal.length() + 8);
                    sb.append(literal, 0, i);
                }
                sb.append('\\').append(c);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? literal : sb.toString();
    }

    private static final class PatternToken {
        final String text;
        final boolean isOpaqueRelative;
        final boolean isOutOfScope;

        PatternToken(String text, boolean isOpaqueRelative, boolean isOutOfScope) {
            this.text = text;
            this.isOpaqueRelative = isOpaqueRelative;
            this.isOutOfScope = isOutOfScope;
        }
    }

    /**
     * Splits a {@link UnsupportedConstraintElement.QuotedWordConstraintElement} into individual Tcl-list pattern
     * tokens by substituting resolved object fragments with placeholder tokens and delegating word splitting and
     * unquoting to {@link XDCTools#splitWords(String)} and {@link XDCTools#unquotedName(String)}. Resolved cell/net
     * names are never split on whitespace; when {@code escapeResolvedForRegexp} is true, regex metacharacters in
     * resolved object names are escaped so renamed paths like {@code other/ff[0]} match literally under
     * {@code -regexp}.
     */
    private static List<PatternToken> splitQuotedWordPatterns(
            UnsupportedConstraintElement.QuotedWordConstraintElement qw, String originalScope,
            boolean escapeResolvedForRegexp) {
        List<UnsupportedConstraintElement> parts = qw.getParts();
        String sentinel = "__RWP";
        for (UnsupportedConstraintElement part : parts) {
            if (part instanceof UnsupportedConstraintElement.NameConstraintElement) {
                String text = part.toXdc();
                while (text.contains(sentinel)) {
                    sentinel = sentinel + "X";
                }
            }
        }
        List<String> resolvedTexts = new ArrayList<>();
        List<Boolean> resolvedOutOfScope = new ArrayList<>();
        StringBuilder encoded = new StringBuilder();
        for (UnsupportedConstraintElement part : parts) {
            if (part instanceof UnsupportedConstraintElement.NameConstraintElement) {
                encoded.append(part.toXdc());
            } else {
                int id = resolvedTexts.size();
                String raw = part.toXdc("");
                resolvedTexts.add(escapeResolvedForRegexp ? escapeRegexpLiteral(raw) : raw);
                resolvedOutOfScope.add(part.isOutOfScope(originalScope));
                encoded.append(sentinel).append(id).append('_');
            }
        }
        List<String> words = XDCTools.splitWords(encoded.toString());
        List<PatternToken> result = new ArrayList<>(words.size());
        for (String word : words) {
            String unquoted = XDCTools.unquotedName(word);
            boolean hasResolved = false;
            boolean outOfScope = false;
            StringBuilder expanded = new StringBuilder(unquoted.length());
            int pos = 0;
            while (pos < unquoted.length()) {
                int hit = unquoted.indexOf(sentinel, pos);
                if (hit < 0) {
                    expanded.append(unquoted, pos, unquoted.length());
                    break;
                }
                expanded.append(unquoted, pos, hit);
                int numStart = hit + sentinel.length();
                int numEnd = unquoted.indexOf('_', numStart);
                int id = Integer.parseInt(unquoted.substring(numStart, numEnd));
                expanded.append(resolvedTexts.get(id));
                hasResolved = true;
                if (resolvedOutOfScope.get(id)) {
                    outOfScope = true;
                }
                pos = numEnd + 1;
            }
            String tok = expanded.toString();
            boolean opaque = !hasResolved && !tok.isEmpty() && !tok.startsWith("/");
            result.add(new PatternToken(tok, opaque, outOfScope));
        }
        return result;
    }

    /**
     * Extracts plain/resolved pattern tokens from a single getter pattern argument ({@code pat}, {@code {a b}},
     * {@code "[get_cells x]/Q y"}, or {@code [list ...]}), or returns {@code null} if the argument contains
     * non-literal sub-commands that must be rendered dynamically.
     */
    private static List<PatternToken> extractPatternTokens(
            List<UnsupportedConstraintElement> arg, String originalScope, boolean escapeResolvedForRegexp) {
        if (arg.isEmpty()) {
            return new ArrayList<>();
        }
        String singlePlain = extractPlainNamePattern(arg);
        if (singlePlain != null) {
            boolean opaque = !singlePlain.isEmpty() && !singlePlain.startsWith("/");
            List<PatternToken> res = new ArrayList<>(1);
            res.add(new PatternToken(singlePlain, opaque, false));
            return res;
        }
        if (arg.size() == 1 && arg.get(0) instanceof UnsupportedConstraintElement.QuotedWordConstraintElement
                && !((UnsupportedConstraintElement.QuotedWordConstraintElement) arg.get(0)).hasCommand()) {
            return splitQuotedWordPatterns(
                    (UnsupportedConstraintElement.QuotedWordConstraintElement) arg.get(0),
                    originalScope, escapeResolvedForRegexp);
        }
        if (arg.size() == 1
                && (arg.get(0) instanceof UnsupportedConstraintElement.CellConstraintElement
                        || arg.get(0) instanceof UnsupportedConstraintElement.NetConstraintElement)) {
            String raw = arg.get(0).toXdc("");
            String text = escapeResolvedForRegexp ? escapeRegexpLiteral(raw) : raw;
            List<PatternToken> res = new ArrayList<>(1);
            res.add(new PatternToken(text, false, arg.get(0).isOutOfScope(originalScope)));
            return res;
        }
        boolean isBracedList = arg.size() >= 2
                && arg.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "{".equals(arg.get(0).toXdc())
                && arg.get(arg.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "}".equals(arg.get(arg.size() - 1).toXdc());
        boolean isEvalList = arg.size() >= 2
                && arg.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "[list ".equals(arg.get(0).toXdc())
                && arg.get(arg.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "]".equals(arg.get(arg.size() - 1).toXdc());
        if (isBracedList || isEvalList) {
            List<List<UnsupportedConstraintElement>> items =
                    splitByTopLevelSpaces(arg.subList(1, arg.size() - 1));
            List<PatternToken> res = new ArrayList<>(items.size());
            for (List<UnsupportedConstraintElement> item : items) {
                List<PatternToken> sub = extractPatternTokens(item, originalScope, escapeResolvedForRegexp);
                if (sub == null) {
                    return null;
                }
                res.addAll(sub);
            }
            return res;
        }
        return null;
    }

    private static String formatPatternList(List<String> patterns) {
        if (patterns.size() == 1) {
            String p = patterns.get(0);
            if (!XDCTools.isSimpleTclListElement(p)) {
                return "[list " + XDCTools.quotedName(p) + "]";
            }
            return XDCTools.pinNameNeedsQuoting(p) ? XDCTools.quotedName(p) : p;
        }
        boolean allSimple = true;
        for (String s : patterns) {
            if (!XDCTools.isSimpleTclListElement(s)) {
                allSimple = false;
                break;
            }
        }
        if (allSimple) {
            return "{" + String.join(" ", patterns) + "}";
        }
        return "[list " + patterns.stream().map(XDCTools::quotedName).collect(Collectors.joining(" ")) + "]";
    }

    private static String renderHoistedPatternArg(List<UnsupportedConstraintElement> arg, String originalScope) {
        if (arg.isEmpty()) {
            return "";
        }
        List<PatternToken> tokens = extractPatternTokens(arg, originalScope, false);
        if (tokens != null && !tokens.isEmpty()) {
            List<String> qualified = new ArrayList<>(tokens.size());
            for (PatternToken t : tokens) {
                qualified.add(t.isOpaqueRelative ? qualifyRelativePattern(t.text, originalScope) : t.text);
            }
            return formatPatternList(qualified);
        }
        boolean isEvalList = arg.size() >= 2
                && arg.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "[list ".equals(arg.get(0).toXdc())
                && arg.get(arg.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "]".equals(arg.get(arg.size() - 1).toXdc());
        boolean isBracedList = arg.size() >= 2
                && arg.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "{".equals(arg.get(0).toXdc())
                && arg.get(arg.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement
                && "}".equals(arg.get(arg.size() - 1).toXdc());
        if (isBracedList || isEvalList) {
            List<List<UnsupportedConstraintElement>> items =
                    splitByTopLevelSpaces(arg.subList(1, arg.size() - 1));
            List<String> evalItems = new ArrayList<>(items.size());
            for (List<UnsupportedConstraintElement> item : items) {
                List<PatternToken> sub = extractPatternTokens(item, originalScope, false);
                if (sub != null) {
                    for (PatternToken t : sub) {
                        String q = t.isOpaqueRelative ? qualifyRelativePattern(t.text, originalScope) : t.text;
                        evalItems.add(XDCTools.quotedName(q));
                    }
                } else if (item.size() == 1
                        && item.get(0) instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                    evalItems.add(renderHoistedNestedGetter(
                            ((UnsupportedConstraintElement.NestedCommandConstraintElement) item.get(0)).getElements(),
                            originalScope));
                } else {
                    evalItems.add(UnsupportedConstraintElement.toXdc(item.stream(), ""));
                }
            }
            return "[list " + String.join(" ", evalItems) + "]";
        }
        return UnsupportedConstraintElement.toXdc(arg.stream(), "");
    }

    private static String nextTempVar(String prefix, int[] counter, Set<String> reservedVars) {
        while (true) {
            String candidate = prefix + (counter[0]++);
            if (reservedVars.isEmpty() || !reservedVars.contains(candidate)) {
                return candidate;
            }
        }
    }

    private static void collectReservedVarsFromText(String text, Set<String> out) {
        if (text == null || text.indexOf("rw_") < 0) {
            return;
        }
        collectReservedWithPrefix(text, "rw_xdc_obj_", out);
        collectReservedWithPrefix(text, "rw_getcell_", out);
    }

    private static void collectReservedWithPrefix(String text, String prefix, Set<String> out) {
        int pos = 0;
        int plen = prefix.length();
        while ((pos = text.indexOf(prefix, pos)) >= 0) {
            int start = pos;
            int end = pos + plen;
            while (end < text.length() && Character.isDigit(text.charAt(end))) {
                end++;
            }
            if (end > pos + plen) {
                out.add(text.substring(start, end));
            }
            pos = end;
        }
    }

    private Set<String> collectReservedTempVars() {
        Set<String> reserved = new HashSet<>();
        for (UnsupportedEntry entry : unsupportedEntries) {
            for (UnsupportedConstraintElement elem : entry.elements) {
                collectReservedVarsFromText(elem.toXdc(""), reserved);
            }
        }
        for (Map<String, String> props : cellProperties.values()) {
            for (String v : props.values()) {
                collectReservedVarsFromText(v, reserved);
            }
        }
        for (Map<String, String> props : netProperties.values()) {
            for (String v : props.values()) {
                collectReservedVarsFromText(v, reserved);
            }
        }
        return reserved;
    }

    private static String trySplitScopedHierOrRegexpGetter(
            List<UnsupportedConstraintElement> inner, String originalScope,
            List<String> hoistedDefs, int[] varCounter, Set<String> reservedVars) {
        if (inner.size() < 2
                || !(inner.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement)
                || !"[".equals(inner.get(0).toXdc())
                || !(inner.get(inner.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement)
                || !"]".equals(inner.get(inner.size() - 1).toXdc())) {
            return null;
        }
        List<List<UnsupportedConstraintElement>> args =
                splitByTopLevelSpaces(inner.subList(1, inner.size() - 1));
        if (args.isEmpty()) {
            return null;
        }
        String cmdName = UnsupportedConstraintElement.toXdc(args.get(0).stream(), "").trim();
        if (!SCOPED_GETTER_COMMANDS.contains(cmdName)) {
            return null;
        }
        boolean hasHier = false;
        boolean hasRegexp = false;
        boolean expectVal = false;
        for (int i = 1; i < args.size(); i++) {
            if (expectVal) {
                expectVal = false;
                continue;
            }
            String tok = UnsupportedConstraintElement.toXdc(args.get(i).stream(), "");
            if ("--".equals(tok)) {
                break;
            }
            if ("-hierarchical".equals(tok) || "-hier".equals(tok)) {
                hasHier = true;
            } else if ("-regexp".equals(tok)) {
                hasRegexp = true;
            } else if (GETTER_NON_PATTERN_VALUE_FLAGS.contains(tok) || "-patterns".equals(tok)) {
                expectVal = true;
            }
        }
        if (!hasHier && !hasRegexp) {
            return null;
        }
        return tryRenderSplitHierOrRegexpGetter(args, originalScope, hasRegexp, hoistedDefs, varCounter, reservedVars);
    }

    /**
     * For {@code -hierarchical} or {@code -regexp} scoped getters containing both out-of-scope resolved patterns
     * and opaque scope-relative patterns, splits the invocation into a root-hoisted query for the out-of-scope
     * patterns and an in-scope query for the opaque patterns combined with {@code [concat ...]}.
     * Returns {@code null} if splitting is not applicable (e.g. no resolved patterns exist).
     */
    private static String tryRenderSplitHierOrRegexpGetter(
            List<List<UnsupportedConstraintElement>> args, String originalScope, boolean hasRegexp,
            List<String> hoistedDefs, int[] varCounter, Set<String> reservedVars) {
        List<String> rootPatterns = new ArrayList<>();
        List<String> scopedPatterns = new ArrayList<>();
        List<String> rootPrefix = new ArrayList<>();
        List<String> rootSuffix = new ArrayList<>();
        List<String> scopedPrefix = new ArrayList<>();
        List<String> scopedSuffix = new ArrayList<>();
        boolean sawPattern = false;
        boolean afterDoubleDash = false;
        boolean nextIsNonPatternVal = false;
        boolean nextIsPatternVal = false;
        boolean usedPatternsFlag = false;

        for (int i = 1; i < args.size(); i++) {
            List<UnsupportedConstraintElement> arg = args.get(i);
            if (nextIsNonPatternVal) {
                nextIsNonPatternVal = false;
                String rootRendered;
                if (arg.size() == 1
                        && arg.get(0) instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                    rootRendered = renderHoistedNestedGetter(
                            ((UnsupportedConstraintElement.NestedCommandConstraintElement) arg.get(0)).getElements(),
                            originalScope);
                } else {
                    rootRendered = UnsupportedConstraintElement.toXdc(arg.stream(), "");
                }
                String scopedRendered = UnsupportedConstraintElement.toXdc(arg.stream(), originalScope);
                (sawPattern ? rootSuffix : rootPrefix).add(rootRendered);
                (sawPattern ? scopedSuffix : scopedPrefix).add(scopedRendered);
                continue;
            }
            if (nextIsPatternVal) {
                nextIsPatternVal = false;
                List<PatternToken> tokens = extractPatternTokens(arg, originalScope, hasRegexp);
                if (tokens == null) {
                    return null;
                }
                sawPattern = true;
                for (PatternToken t : tokens) {
                    if (t.isOpaqueRelative) {
                        scopedPatterns.add(t.text);
                    } else {
                        rootPatterns.add(t.text);
                    }
                }
                continue;
            }
            if (!afterDoubleDash && arg.size() == 1
                    && arg.get(0) instanceof UnsupportedConstraintElement.NameConstraintElement) {
                String tok = arg.get(0).toXdc();
                if ("--".equals(tok)) {
                    afterDoubleDash = true;
                    (sawPattern ? rootSuffix : rootPrefix).add(tok);
                    (sawPattern ? scopedSuffix : scopedPrefix).add(tok);
                    continue;
                }
                if (tok.startsWith("-")) {
                    if (GETTER_NON_PATTERN_VALUE_FLAGS.contains(tok)) {
                        nextIsNonPatternVal = true;
                        (sawPattern ? rootSuffix : rootPrefix).add(tok);
                        (sawPattern ? scopedSuffix : scopedPrefix).add(tok);
                        continue;
                    }
                    if ("-patterns".equals(tok)) {
                        nextIsPatternVal = true;
                        usedPatternsFlag = true;
                        continue;
                    }
                    // Under glob matching, -hierarchical matches local names only and would drop full resolved paths;
                    // under -regexp, -hierarchical matches full hierarchical paths and must be kept.
                    if (hasRegexp || (!"-hierarchical".equals(tok) && !"-hier".equals(tok))) {
                        (sawPattern ? rootSuffix : rootPrefix).add(tok);
                    }
                    (sawPattern ? scopedSuffix : scopedPrefix).add(tok);
                    continue;
                }
            }
            List<PatternToken> tokens = extractPatternTokens(arg, originalScope, hasRegexp);
            if (tokens == null) {
                return null;
            }
            sawPattern = true;
            for (PatternToken t : tokens) {
                if (t.isOpaqueRelative) {
                    scopedPatterns.add(t.text);
                } else {
                    rootPatterns.add(t.text);
                }
            }
        }
        if (rootPatterns.isEmpty()) {
            return null;
        }
        String cmdName = UnsupportedConstraintElement.toXdc(args.get(0).stream(), "").trim();
        String rootCall = buildSplitGetterCall(cmdName, rootPrefix, usedPatternsFlag, rootPatterns, rootSuffix);
        String varName = nextTempVar("rw_xdc_obj_", varCounter, reservedVars);
        hoistedDefs.add("set " + varName + " " + rootCall);
        if (scopedPatterns.isEmpty()) {
            return "$" + varName;
        }
        String scopedCall = buildSplitGetterCall(cmdName, scopedPrefix, usedPatternsFlag, scopedPatterns, scopedSuffix);
        return "[concat $" + varName + " " + scopedCall + "]";
    }

    private static String buildSplitGetterCall(String cmdName, List<String> prefix, boolean usePatternsFlag,
                                               List<String> patterns, List<String> suffix) {
        StringBuilder sb = new StringBuilder("[").append(cmdName);
        for (String p : prefix) {
            sb.append(' ').append(p);
        }
        if (usePatternsFlag) {
            sb.append(" -patterns");
        }
        sb.append(' ').append(formatPatternList(patterns));
        for (String s : suffix) {
            sb.append(' ').append(s);
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * Renders a root-hoisted nested unsupported getter (e.g. {@code [get_pins {moved/Q ff_core/D} -filter ...]})
     * at root scope while qualifying any opaque scope-relative pattern siblings with {@code originalScope} so
     * hoisting does not silently drop or redirect them.
     */
    private static String renderHoistedNestedGetter(List<UnsupportedConstraintElement> inner, String originalScope) {
        if (inner.size() < 2
                || !(inner.get(0) instanceof UnsupportedConstraintElement.SyntaxConstraintElement)
                || !"[".equals(inner.get(0).toXdc())
                || !(inner.get(inner.size() - 1) instanceof UnsupportedConstraintElement.SyntaxConstraintElement)
                || !"]".equals(inner.get(inner.size() - 1).toXdc())) {
            return UnsupportedConstraintElement.toXdc(inner.stream(), "");
        }
        List<List<UnsupportedConstraintElement>> args =
                splitByTopLevelSpaces(inner.subList(1, inner.size() - 1));
        if (args.isEmpty()) {
            return UnsupportedConstraintElement.toXdc(inner.stream(), "");
        }
        String cmdName = UnsupportedConstraintElement.toXdc(args.get(0).stream(), "").trim();
        boolean scopedGetter = SCOPED_GETTER_COMMANDS.contains(cmdName);
        boolean hasHierOrRegexp = false;
        if (scopedGetter) {
            boolean expectVal = false;
            for (int i = 1; i < args.size(); i++) {
                if (expectVal) {
                    expectVal = false;
                    continue;
                }
                String tok = UnsupportedConstraintElement.toXdc(args.get(i).stream(), "");
                if ("--".equals(tok)) {
                    break;
                }
                if ("-hierarchical".equals(tok) || "-hier".equals(tok) || "-regexp".equals(tok)) {
                    hasHierOrRegexp = true;
                    break;
                }
                if (GETTER_NON_PATTERN_VALUE_FLAGS.contains(tok) || "-patterns".equals(tok)) {
                    expectVal = true;
                }
            }
        }
        StringBuilder sb = new StringBuilder("[");
        sb.append(UnsupportedConstraintElement.toXdc(args.get(0).stream(), ""));
        boolean afterDoubleDash = false;
        boolean nextIsNonPatternVal = false;
        boolean nextIsPatternVal = false;
        for (int i = 1; i < args.size(); i++) {
            sb.append(' ');
            List<UnsupportedConstraintElement> arg = args.get(i);
            if (scopedGetter && !hasHierOrRegexp) {
                if (nextIsNonPatternVal) {
                    nextIsNonPatternVal = false;
                    if (arg.size() == 1
                            && arg.get(0) instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                        sb.append(renderHoistedNestedGetter(
                                ((UnsupportedConstraintElement.NestedCommandConstraintElement) arg.get(0))
                                        .getElements(),
                                originalScope));
                    } else {
                        sb.append(UnsupportedConstraintElement.toXdc(arg.stream(), ""));
                    }
                    continue;
                }
                if (nextIsPatternVal) {
                    nextIsPatternVal = false;
                    sb.append(renderHoistedPatternArg(arg, originalScope));
                    continue;
                }
                if (!afterDoubleDash && arg.size() == 1
                        && arg.get(0) instanceof UnsupportedConstraintElement.NameConstraintElement) {
                    String tok = arg.get(0).toXdc();
                    if ("--".equals(tok)) {
                        afterDoubleDash = true;
                        sb.append(tok);
                        continue;
                    }
                    if (tok.startsWith("-")) {
                        if (GETTER_NON_PATTERN_VALUE_FLAGS.contains(tok)) {
                            nextIsNonPatternVal = true;
                        } else if ("-patterns".equals(tok)) {
                            nextIsPatternVal = true;
                        }
                        sb.append(tok);
                        continue;
                    }
                }
                sb.append(renderHoistedPatternArg(arg, originalScope));
            } else {
                if (arg.size() == 1
                        && arg.get(0) instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                    sb.append(renderHoistedNestedGetter(
                            ((UnsupportedConstraintElement.NestedCommandConstraintElement) arg.get(0)).getElements(),
                            originalScope));
                } else {
                    sb.append(UnsupportedConstraintElement.toXdc(arg.stream(), ""));
                }
            }
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * Renders {@code elements} under {@code activeScope}, hoisting any out-of-scope resolved queries or
     * root-required nested getters into temporary Tcl variables recorded in {@code hoistedDefs} so that
     * sibling opaque/unresolved scope-relative arguments remain evaluated under {@code activeScope}.
     */
    private static String renderWithHoisting(List<UnsupportedConstraintElement> elements, String activeScope,
                                             List<String> hoistedDefs, int[] varCounter, Set<String> reservedVars) {
        String[] rendered = new String[elements.size()];
        String[] hoistedVars = new String[elements.size()];
        for (int i = 0; i < elements.size(); i++) {
            UnsupportedConstraintElement elem = elements.get(i);
            if (elem instanceof UnsupportedConstraintElement.DesignObjectQueryElement
                    && elem.isOutOfScope(activeScope)) {
                String varName = nextTempVar("rw_xdc_obj_", varCounter, reservedVars);
                hoistedDefs.add("set " + varName + " " + elem.toXdc(""));
                hoistedVars[i] = varName;
            } else if (elem instanceof UnsupportedConstraintElement.NestedCommandConstraintElement) {
                List<UnsupportedConstraintElement> inner =
                        ((UnsupportedConstraintElement.NestedCommandConstraintElement) elem).getElements();
                if (hasDirectOutOfScopeWord(inner, activeScope)) {
                    String splitRendered = trySplitScopedHierOrRegexpGetter(
                            inner, activeScope, hoistedDefs, varCounter, reservedVars);
                    if (splitRendered != null) {
                        if (splitRendered.startsWith("$") && splitRendered.indexOf(' ') < 0) {
                            hoistedVars[i] = splitRendered.substring(1);
                        } else {
                            rendered[i] = splitRendered;
                        }
                    } else {
                        String varName = nextTempVar("rw_xdc_obj_", varCounter, reservedVars);
                        hoistedDefs.add("set " + varName + " " + renderHoistedNestedGetter(inner, activeScope));
                        hoistedVars[i] = varName;
                    }
                } else if (hasHoistableOutOfScope(inner, activeScope)) {
                    rendered[i] = renderWithHoisting(inner, activeScope, hoistedDefs, varCounter, reservedVars);
                } else {
                    rendered[i] = elem.toXdc(activeScope);
                }
            } else if (elem instanceof UnsupportedConstraintElement.QuotedWordConstraintElement) {
                rendered[i] = ((UnsupportedConstraintElement.QuotedWordConstraintElement) elem).toWord(part -> {
                    String text = renderWithHoisting(
                            Arrays.asList(part), activeScope, hoistedDefs, varCounter, reservedVars);
                    boolean isVar = part instanceof UnsupportedConstraintElement.NestedCommandConstraintElement
                            && text.startsWith("$");
                    return isVar ? "${" + text.substring(1) + "}" : text;
                });
            } else {
                rendered[i] = elem.toXdc(activeScope);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < elements.size(); i++) {
            String varName = hoistedVars[i];
            if (varName != null) {
                String nextText = "";
                for (int j = i + 1; j < elements.size(); j++) {
                    if (hoistedVars[j] != null) {
                        nextText = "$";
                        break;
                    }
                    if (!rendered[j].isEmpty()) {
                        nextText = rendered[j];
                        break;
                    }
                }
                if (needsBracedVar(nextText)) {
                    sb.append("${").append(varName).append('}');
                } else {
                    sb.append('$').append(varName);
                }
            } else {
                sb.append(rendered[i]);
            }
        }
        return sb.toString();
    }

    private static boolean needsBracedVar(String nextRendered) {
        if (nextRendered.isEmpty()) {
            return false;
        }
        char c = nextRendered.charAt(0);
        return Character.isLetterOrDigit(c) || c == '_' || c == ':' || c == '(';
    }

    public Map<String, PBlockConstraint> getPBlockConstraints() {
        return pBlockConstraints;
    }

    private static Stream<String> cellPropsToXdc(int[] counter, Set<String> reservedVars,
                                                 String cell, Map<String, String> properties) {
        String cellGetter = XDCTools.formatSingleBracedObjectQuery("get_cells", cell);
        if (properties.size()<2) {
            return properties.entrySet().stream().map(propToValue->
                    "set_property " + XDCTools.quotedName(propToValue.getKey()) + " "
                            + XDCTools.quotedName(propToValue.getValue()) + " " + cellGetter
            );
        }

        String varName = nextTempVar("rw_getcell_", counter, reservedVars);
        String initVarLine = "set "+varName+  " " + cellGetter;
        return Stream.concat(
                Stream.of(initVarLine),
                properties.entrySet().stream().sorted(Map.Entry.comparingByKey()).map(propToValue->
                                "set_property " + XDCTools.quotedName(propToValue.getKey()) + " "
                                        + XDCTools.quotedName(propToValue.getValue()) + " $"+varName
                        )
        );
    }

    private List<NetPropertyAssignment> netPropsAtSlot(int slot) {
        return slot == 0 ? leadingNetProps : unsupportedEntries.get(slot - 1).netPropsAfter;
    }

    public Stream<String> getAllAsXdc() {
        Set<String> reservedVars = collectReservedTempVars();
        Stream<String> clocks = clockConstraints.values().stream().sorted(Comparator.comparing(ClockConstraint::getPortName)).map(ClockConstraint::asXdc);

        int[] cellVarCounter = {0};
        Stream<String> cellProps = cellProperties.entrySet().stream().sorted(Map.Entry.comparingByKey()).flatMap(
                cellToProps -> cellPropsToXdc(cellVarCounter, reservedVars, cellToProps.getKey(), cellToProps.getValue()));
        Stream<String> pinConstrs = pinConstraints.values().stream().sorted(Comparator.comparing(PackagePinConstraint::getPortName)).flatMap(PackagePinConstraint::asXdc);
        Stream<String> pblockConstrs = pBlockConstraints.values().stream().sorted(Comparator.comparing(pBlockConstraint -> pBlockConstraint.getPblock().getName())).flatMap(PBlockConstraint::asXdc);

        // Interleave resolved net property history with unsupported constraints in execution order so intermediate
        // assignments visible to intervening unsupported commands and final precedence are both preserved
        int numUnsup = unsupportedEntries.size();
        Map<Integer, Map<String, Map<String, Integer>>> lastIndexInSlot = new HashMap<>();
        Map<String, Map<String, Integer>> lastOverallIndex = new HashMap<>();
        int globalIdx = 0;
        for (int slot = 0; slot <= numUnsup; slot++) {
            for (NetPropertyAssignment a : netPropsAtSlot(slot)) {
                int gid = globalIdx++;
                Map<String, String> currentProps = netProperties.get(a.net);
                if (currentProps == null || !currentProps.containsKey(a.prop)) {
                    continue;
                }
                lastIndexInSlot.computeIfAbsent(slot, k -> new HashMap<>())
                        .computeIfAbsent(a.net, k -> new HashMap<>())
                        .put(a.prop, gid);
                lastOverallIndex.computeIfAbsent(a.net, k -> new HashMap<>()).put(a.prop, gid);
            }
        }

        List<List<PendingNetProp>> netPropsBySlot = new ArrayList<>(numUnsup + 1);
        for (int slot = 0; slot <= numUnsup; slot++) {
            netPropsBySlot.add(new ArrayList<>());
        }
        globalIdx = 0;
        for (int slot = 0; slot <= numUnsup; slot++) {
            for (NetPropertyAssignment a : netPropsAtSlot(slot)) {
                int gid = globalIdx++;
                Map<String, String> currentProps = netProperties.get(a.net);
                if (currentProps == null || !currentProps.containsKey(a.prop)) {
                    continue;
                }
                if (lastIndexInSlot.get(slot).get(a.net).get(a.prop) != gid) {
                    continue;
                }
                String val = lastOverallIndex.get(a.net).get(a.prop) == gid ? currentProps.get(a.prop) : a.value;
                netPropsBySlot.get(slot).add(new PendingNetProp(a.net, a.prop, val, a.scope));
            }
        }

        // Emit any net properties inserted directly into netProperties (bypassing setNetProperty) at slot 0
        netProperties.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(netEntry -> {
            String net = netEntry.getKey();
            Map<String, Integer> seenProps = lastOverallIndex.get(net);
            netEntry.getValue().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(propEntry -> {
                String prop = propEntry.getKey();
                if (seenProps == null || !seenProps.containsKey(prop)) {
                    netPropsBySlot.get(0).add(new PendingNetProp(net, prop, propEntry.getValue(), ""));
                }
            });
        });

        List<String> orderedTail = new ArrayList<>();
        String activeScope = "";
        int hoistedVarCounter = 0;
        for (int u = 0; u <= numUnsup; u++) {
            List<PendingNetProp> bucket = netPropsBySlot.get(u);
            if (!bucket.isEmpty()) {
                for (PendingNetProp p : bucket) {
                    String desiredScope;
                    String emittedNet;
                    if (!p.scope.isEmpty() && p.net.startsWith(p.scope + "/")) {
                        desiredScope = p.scope;
                        emittedNet = p.net.substring(p.scope.length() + 1);
                    } else {
                        desiredScope = "";
                        emittedNet = p.net;
                    }
                    activeScope = switchScope(orderedTail, activeScope, desiredScope);
                    orderedTail.add("set_property " + XDCTools.quotedName(p.prop) + " "
                            + XDCTools.quotedName(p.value)
                            + " " + XDCTools.formatSingleBracedObjectQuery("get_nets", emittedNet));
                }
            }
            if (u < numUnsup) {
                UnsupportedEntry entry = unsupportedEntries.get(u);
                List<UnsupportedConstraintElement> cmd = entry.elements;

                // Skip a dead no-op (current_instance -quiet, current_instance <same activeScope>) bracket
                // (e.g., left over when re-parsing XDC whose out-of-scope queries were hoisted at root)
                if (activeScope != null && !activeScope.isEmpty()
                        && isRootResetCurrentInstance(cmd)
                        && u + 1 < numUnsup
                        && netPropsBySlot.get(u + 1).isEmpty()) {
                    UnsupportedEntry next = unsupportedEntries.get(u + 1);
                    if (isPlainCurrentInstanceCommand(next.elements) && activeScope.equals(next.scopeAfter)) {
                        u++;
                        continue;
                    }
                }

                // When already at root, skip a plain current_instance S immediately preceding a command that
                // will hoist at root and then enter S itself
                if ("".equals(activeScope)
                        && isPlainCurrentInstanceCommand(cmd)
                        && entry.scopeAfter != null && !entry.scopeAfter.isEmpty()
                        && u + 1 < numUnsup
                        && netPropsBySlot.get(u + 1).isEmpty()) {
                    UnsupportedEntry next = unsupportedEntries.get(u + 1);
                    if (entry.scopeAfter.equals(next.scopeBefore) && willHoistOutOfScopeQueries(next)) {
                        continue;
                    }
                }

                String expectedScopeBefore = entry.scopeBefore;
                String expectedScopeAfter = entry.scopeAfter;
                boolean outOfScope = UnsupportedConstraintElement.hasOutOfScopeElement(cmd, expectedScopeBefore);
                boolean isCurrInst = isCurrentInstanceCommand(cmd);

                if (!outOfScope) {
                    if (isRootResetCurrentInstance(cmd) && "".equals(activeScope)) {
                        orderedTail.add(UnsupportedConstraintElement.toXdc(cmd.stream(), ""));
                    } else {
                        activeScope = switchScope(orderedTail, activeScope, expectedScopeBefore);
                        orderedTail.add(UnsupportedConstraintElement.toXdc(cmd.stream(), expectedScopeBefore));
                    }
                    activeScope = expectedScopeAfter;
                } else if (isCurrInst) {
                    activeScope = switchScope(orderedTail, activeScope, "");
                    orderedTail.add(UnsupportedConstraintElement.toXdc(cmd.stream(), ""));
                    activeScope = expectedScopeAfter;
                } else if (willHoistOutOfScopeQueries(entry)) {
                    // Evaluate only the out-of-scope resolved collections and root-required nested getters
                    // at root into temporary Tcl variables, then restore expectedScopeBefore so opaque/unresolved
                    // scope-relative arguments stay valid.
                    List<String> hoistedDefs = new ArrayList<>();
                    int[] counterRef = {hoistedVarCounter};
                    String renderedCmd = renderWithHoisting(
                            cmd, expectedScopeBefore, hoistedDefs, counterRef, reservedVars);
                    hoistedVarCounter = counterRef[0];
                    activeScope = switchScope(orderedTail, activeScope, "");
                    orderedTail.addAll(hoistedDefs);
                    activeScope = switchScope(orderedTail, activeScope, expectedScopeBefore);
                    orderedTail.add(renderedCmd);
                    activeScope = expectedScopeAfter;
                } else {
                    // Bare top-level cell/net words (e.g., stringified [get_cells]/Q) already render their
                    // full hierarchical path when out of scope; preserve expectedScopeBefore for opaque siblings.
                    activeScope = switchScope(orderedTail, activeScope, expectedScopeBefore);
                    orderedTail.add(UnsupportedConstraintElement.toXdc(cmd.stream(), expectedScopeBefore));
                    activeScope = expectedScopeAfter;
                }
            }
        }

        return Stream.of(clocks, cellProps, pinConstrs, pblockConstrs, orderedTail.stream()).flatMap(e -> e);
    }

    public void writeToFile(Path file) {
        try (PrintWriter pw = new PrintWriter(Files.newBufferedWriter(file))) {
            getAllAsXdc().forEach(pw::println);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<UnsupportedConstraintElement> rewriteUnsupported(List<UnsupportedConstraintElement> list, UnaryOperator<String> cellNameMapper) {
        return list.stream().map(elem -> elem.withReplacedCellNames(cellNameMapper)).collect(Collectors.toList());
    }

    private static List<UnsupportedConstraintElement> rewritePlainCurrentInstance(
            List<UnsupportedConstraintElement> original, String mappedBefore, String mappedAfter) {
        List<UnsupportedConstraintElement> out = new ArrayList<>();
        out.add(new UnsupportedConstraintElement.NameConstraintElement("current_instance"));
        // Preserve -quiet / -verbose flags from the original command
        boolean sawCmd = false;
        for (UnsupportedConstraintElement elem : original) {
            String tok = elem.toXdc("");
            if (tok.trim().isEmpty()) {
                continue;
            }
            if (!sawCmd) {
                sawCmd = true;
                continue;
            }
            if ("-quiet".equals(tok) || "-verbose".equals(tok)) {
                out.add(new UnsupportedConstraintElement.SyntaxConstraintElement(" "));
                out.add(new UnsupportedConstraintElement.NameConstraintElement(tok));
            }
        }
        if (mappedAfter == null || mappedAfter.isEmpty()) {
            return out;
        }
        String targetPath;
        if (mappedBefore != null && !mappedBefore.isEmpty() && mappedAfter.startsWith(mappedBefore + "/")) {
            targetPath = mappedAfter.substring(mappedBefore.length() + 1);
        } else if ("".equals(mappedBefore)) {
            targetPath = mappedAfter;
        } else {
            targetPath = "/" + mappedAfter;
        }
        out.add(new UnsupportedConstraintElement.SyntaxConstraintElement(" "));
        out.add(new UnsupportedConstraintElement.NameConstraintElement(XDCTools.quotedName(targetPath)));
        return out;
    }

    private static List<NetPropertyAssignment> mapNetPropScopes(List<NetPropertyAssignment> list,
                                                                UnaryOperator<String> cellNameMapper) {
        List<NetPropertyAssignment> out = new ArrayList<>(list.size());
        for (NetPropertyAssignment a : list) {
            String mappedScope = UnsupportedConstraintElement.mapScope(a.scope, cellNameMapper);
            out.add(Objects.equals(mappedScope, a.scope)
                    ? a
                    : new NetPropertyAssignment(a.net, a.prop, a.value, mappedScope));
        }
        return out;
    }

    public XDCConstraints duplicateWithReplacedCellNames(UnaryOperator<String> cellNameMapper) {
        Map<String, Map<String, String>> rewrittenProperties = cellProperties.entrySet().stream()
                .flatMap(e -> e.getValue().entrySet().stream().map(e2 -> new Pair<>(e.getKey(), e2)))
                .collect(Collectors.groupingBy(
                        e -> cellNameMapper.apply(e.getFirst()), Collectors.toMap(
                                e->e.getSecond().getKey(),
                                e->e.getSecond().getValue(),
                                (a,b) -> {
                                    if (!a.equals(b)) {
                                        throw new IllegalStateException("Cannot merge values "+a+" and "+b);
                                    }
                                    return a;
                                }
                        )
                ));
        XDCConstraints res = new XDCConstraints(
                pinConstraints,
                clockConstraints,
                rewrittenProperties,
                null
        );
        res.netProperties = cloneStringMap(netProperties);
        res.leadingNetProps = mapNetPropScopes(leadingNetProps, cellNameMapper);
        for (UnsupportedEntry entry : unsupportedEntries) {
            String mappedBefore = UnsupportedConstraintElement.mapScope(entry.scopeBefore, cellNameMapper);
            String mappedAfter = UnsupportedConstraintElement.mapScope(entry.scopeAfter, cellNameMapper);
            List<UnsupportedConstraintElement> mappedElems;
            if (isPlainCurrentInstanceCommand(entry.elements)
                    && entry.scopeAfter != null && !entry.scopeAfter.isEmpty()
                    && (!Objects.equals(mappedAfter, entry.scopeAfter)
                            || !Objects.equals(mappedBefore, entry.scopeBefore))) {
                mappedElems = rewritePlainCurrentInstance(entry.elements, mappedBefore, mappedAfter);
            } else {
                mappedElems = rewriteUnsupported(entry.elements, cellNameMapper);
            }
            res.unsupportedEntries.add(new UnsupportedEntry(
                    mappedElems,
                    mappedBefore,
                    mappedAfter,
                    mapNetPropScopes(entry.netPropsAfter, cellNameMapper)
            ));
        }
        return res;
    }

    public boolean isCellReferencedInConstraints(String name) {
        return unsupportedEntries.stream().anyMatch(entry -> entry.elements.stream().anyMatch(elem -> elem.referencesCell(name)));
    }
}
