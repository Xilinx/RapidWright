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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.xilinx.rapidwright.design.xdc.parser.CellObject;
import com.xilinx.rapidwright.design.xdc.parser.DesignObject;
import com.xilinx.rapidwright.design.xdc.parser.EdifCellLookup;
import com.xilinx.rapidwright.design.xdc.parser.TclHashIdentifiedObject;
import com.xilinx.rapidwright.design.xdc.parser.XDCTools;
import org.jetbrains.annotations.NotNull;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclList;
import tcl.lang.TclObject;
import tcl.lang.TclToken;

/**
 * Stringified representation of a (partial) constraint that our parser does not currently support.
 *
 * Subclasses specify what type of data a class instance contains
 */
public abstract class UnsupportedConstraintElement {
    public static String toXdc(Stream<UnsupportedConstraintElement> unsupportedConstraintElements) {
        return unsupportedConstraintElements.map(UnsupportedConstraintElement::toXdc).collect(Collectors.joining());
    }

    public static String toXdc(Stream<UnsupportedConstraintElement> unsupportedConstraintElements, String activeScope) {
        return unsupportedConstraintElements.map(e -> e.toXdc(activeScope)).collect(Collectors.joining());
    }

    /**
     * Returns {@code true} if any element in {@code elements} references a resolved design object outside
     * {@code activeScope} (requiring root-scope emission when {@code activeScope} is non-empty).
     */
    public static boolean hasOutOfScopeElement(List<UnsupportedConstraintElement> elements, String activeScope) {
        if (activeScope == null || activeScope.isEmpty()) {
            return false;
        }
        for (UnsupportedConstraintElement elem : elements) {
            if (elem.isOutOfScope(activeScope)) {
                return true;
            }
        }
        return false;
    }

    public static Stream<UnsupportedConstraintElement> wrapStream(Stream<UnsupportedConstraintElement> inner, Stream<UnsupportedConstraintElement> prefix, Stream<UnsupportedConstraintElement> suffix) {
        if (prefix !=null) {
            inner = Stream.concat(
                    prefix,
                    inner
            );
        }
        if (suffix != null) {
            inner = Stream.concat(
                    inner,
                    suffix
            );
        }
        return inner;

    }
    public static Stream<UnsupportedConstraintElement> wrapStream(Stream<UnsupportedConstraintElement> inner, String prefix, String suffix) {
        if (prefix !=null) {
            inner = Stream.concat(
                    Stream.of(new SyntaxConstraintElement(prefix)),
                    inner
            );
        }
        if (suffix != null) {
            inner = Stream.concat(
                    inner,
                    Stream.of(new SyntaxConstraintElement(suffix))
            );
        }
        return inner;
    }


    public static <T> Function<T, Stream<UnsupportedConstraintElement>> addSpacesBetween(Function<T, Stream<UnsupportedConstraintElement>> innerFunc) {
        final boolean[] first = {true};
        return e->{
            if (first[0]) {
                first[0] =false;
                return innerFunc.apply(e);
            }
            return Stream.concat(Stream.of(new SyntaxConstraintElement(" ")), innerFunc.apply(e));
        };
    }

    public static Function<UnsupportedConstraintElement, Stream<UnsupportedConstraintElement>> addSpacesBetween() {
        final boolean[] first = {true};
        return e->{
            if (first[0]) {
                first[0] =false;
                return Stream.of(e);
            }
            return Stream.of(new SyntaxConstraintElement(" "), e);
        };
    }

    public static @NotNull List<UnsupportedConstraintElement> commandToUnsupportedConstraints(Interp interp, TclObject[] objv, EdifCellLookup<?> cellLookup) {
        return Arrays.stream(objv)
                .flatMap(addSpacesBetween(obj -> objToUnsupportedConstraintElement(interp, obj, cellLookup, false, false)))
                .collect(Collectors.toList());
    }

    public abstract String toXdc();

    public String toXdc(String activeScope) {
        return toXdc();
    }

    public boolean isOutOfScope(String activeScope) {
        return false;
    }

    static String mapScope(String scope, UnaryOperator<String> cellNameMapper) {
        if (scope == null || scope.isEmpty()) {
            return scope;
        }
        String mapped = cellNameMapper.apply(scope);
        return mapped == null ? scope : mapped;
    }

    public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
        return this;
    }

    public abstract boolean referencesCell(String name);


    /**
     * Unsupported Constraint Element that contains any text or command name except cells
     */
    public static class NameConstraintElement extends UnsupportedConstraintElement {
        private final String text;

        public NameConstraintElement(String text) {
            this.text = text;
        }

        @Override
        public String toXdc() {
            return text;
        }

        @Override
        public boolean referencesCell(String name) {
            return false;
        }

        @Override
        public String toString() {
            return "N<"+toXdc()+">";
        }
    }

    /**
     * Unsupported Constraint Element that contains Tcl syntax
     */
    public static class SyntaxConstraintElement extends UnsupportedConstraintElement {
        private final String text;

        public SyntaxConstraintElement(String text) {
            this.text = text;
        }

        @Override
        public String toXdc() {
            return text;
        }

        @Override
        public boolean referencesCell(String name) {
            return false;
        }

        @Override
        public String toString() {
            return "S<"+toXdc()+">";
        }
    }

    /**
     * Unsupported Constraint Element that references a cell name
     */
    public static class CellConstraintElement extends UnsupportedConstraintElement{
        private final String cellName;
        private final String scope;

        public CellConstraintElement(String cellName) {
            this(cellName, "");
        }

        public CellConstraintElement(String cellName, String scope) {
            this.cellName = cellName;
            this.scope = scope == null ? "" : scope;
        }

        @Override
        public String toXdc() {
            return toXdc(scope);
        }

        @Override
        public String toXdc(String activeScope) {
            String effectiveScope = activeScope != null ? activeScope : scope;
            if (!effectiveScope.isEmpty()) {
                String prefix = effectiveScope + "/";
                if (cellName.startsWith(prefix)) {
                    return cellName.substring(prefix.length());
                }
            }
            return cellName;
        }

        @Override
        public boolean isOutOfScope(String activeScope) {
            return activeScope != null && !activeScope.isEmpty() && !cellName.startsWith(activeScope + "/");
        }

        @Override
        public boolean referencesCell(String name) {
            return cellName.equals(name);
        }

        @Override
        public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
            String mapped = cellNameMapper.apply(cellName);
            String mappedScope = mapScope(scope, cellNameMapper);
            return mapped.equals(cellName) && Objects.equals(mappedScope, scope)
                    ? this
                    : new CellConstraintElement(mapped, mappedScope);
        }

        public String getCellName() {
            return cellName;
        }

        public String getScope() {
            return scope;
        }

        @Override
        public String toString() {
            return "C<"+toXdc()+">";
        }
    }

    /**
     * Unsupported Constraint Element that references a hierarchical net name
     */
    public static class NetConstraintElement extends UnsupportedConstraintElement {
        private final String netName;
        private final String scope;

        public NetConstraintElement(String netName) {
            this(netName, "");
        }

        public NetConstraintElement(String netName, String scope) {
            this.netName = netName;
            this.scope = scope == null ? "" : scope;
        }

        @Override
        public String toXdc() {
            return toXdc(scope);
        }

        @Override
        public String toXdc(String activeScope) {
            String effectiveScope = activeScope != null ? activeScope : scope;
            if (!effectiveScope.isEmpty()) {
                String prefix = effectiveScope + "/";
                if (netName.startsWith(prefix)) {
                    return netName.substring(prefix.length());
                }
            }
            return netName;
        }

        @Override
        public boolean isOutOfScope(String activeScope) {
            return activeScope != null && !activeScope.isEmpty() && !netName.startsWith(activeScope + "/");
        }

        @Override
        public boolean referencesCell(String name) {
            return false;
        }

        @Override
        public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
            String mappedScope = mapScope(scope, cellNameMapper);
            return Objects.equals(mappedScope, scope) ? this : new NetConstraintElement(netName, mappedScope);
        }

        public String getNetName() {
            return netName;
        }

        public String getScope() {
            return scope;
        }

        @Override
        public String toString() {
            return "Net<" + toXdc() + ">";
        }
    }

    /**
     * Structured element representing a resolved {@code [get_cells ...]}, {@code [get_pins ...]}, or
     * {@code [get_nets ...]} collection so that scope stripping, cell-name replacement, out-of-scope hoisting,
     * and Tcl quoting/list-encoding are computed dynamically at emission time.
     */
    public static class DesignObjectQueryElement extends UnsupportedConstraintElement {
        public enum QueryKind {
            CELL("get_cells", false),
            PIN("get_pins", true),
            NET("get_nets", false);

            private final String command;
            private final boolean allowNumericBrackets;

            QueryKind(String command, boolean allowNumericBrackets) {
                this.command = command;
                this.allowNumericBrackets = allowNumericBrackets;
            }

            public String getCommand() {
                return command;
            }

            public boolean allowsNumericBrackets() {
                return allowNumericBrackets;
            }
        }

        public static final class QueryItem {
            private final String objectName;
            private final String pinSuffix;
            private final boolean hasCell;

            private QueryItem(String objectName, String pinSuffix, boolean hasCell) {
                this.objectName = Objects.requireNonNull(objectName);
                this.pinSuffix = pinSuffix;
                this.hasCell = hasCell;
            }

            public static QueryItem forCell(String absCellName) {
                return new QueryItem(absCellName, null, true);
            }

            public static QueryItem forPin(String absCellName, String pinName) {
                return new QueryItem(absCellName, Objects.requireNonNull(pinName), true);
            }

            public static QueryItem forTopPin(String fullPinName) {
                return new QueryItem(fullPinName, null, false);
            }

            public static QueryItem forNet(String absNetName) {
                return new QueryItem(absNetName, null, false);
            }

            public String getObjectName() {
                return objectName;
            }

            public String getPinSuffix() {
                return pinSuffix;
            }

            public boolean hasCell() {
                return hasCell;
            }
        }

        private final QueryKind kind;
        private final List<QueryItem> items;
        private final String scope;

        public DesignObjectQueryElement(QueryKind kind, List<QueryItem> items, String scope) {
            this.kind = Objects.requireNonNull(kind);
            this.items = Collections.unmodifiableList(new ArrayList<>(items));
            this.scope = scope == null ? "" : scope;
        }

        public QueryKind getKind() {
            return kind;
        }

        public List<QueryItem> getItems() {
            return items;
        }

        public String getScope() {
            return scope;
        }

        @Override
        public String toXdc() {
            return toXdc(scope);
        }

        @Override
        public String toXdc(String activeScope) {
            String effectiveScope = activeScope != null ? activeScope : scope;
            String prefix = effectiveScope.isEmpty() ? null : effectiveScope + "/";
            List<String> formatted = new ArrayList<>(items.size());
            for (QueryItem item : items) {
                String base = (prefix != null && item.objectName.startsWith(prefix))
                        ? item.objectName.substring(prefix.length())
                        : item.objectName;
                formatted.add(item.pinSuffix != null ? base + "/" + item.pinSuffix : base);
            }
            return XDCTools.formatObjectQuery(kind.getCommand(), formatted, kind.allowsNumericBrackets());
        }

        @Override
        public boolean isOutOfScope(String activeScope) {
            if (activeScope == null || activeScope.isEmpty() || items.isEmpty()) {
                return false;
            }
            String prefix = activeScope + "/";
            for (QueryItem item : items) {
                if (!item.objectName.startsWith(prefix)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean referencesCell(String name) {
            if (kind == QueryKind.NET) {
                return false;
            }
            for (QueryItem item : items) {
                if (item.hasCell && item.objectName.equals(name)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
            String mappedScope = mapScope(scope, cellNameMapper);
            boolean changed = !Objects.equals(mappedScope, scope);
            if (kind == QueryKind.NET || items.isEmpty()) {
                return changed ? new DesignObjectQueryElement(kind, items, mappedScope) : this;
            }
            List<QueryItem> mapped = new ArrayList<>(items.size());
            for (QueryItem item : items) {
                if (item.hasCell) {
                    String newName = cellNameMapper.apply(item.objectName);
                    if (!newName.equals(item.objectName)) {
                        changed = true;
                        mapped.add(new QueryItem(newName, item.pinSuffix, true));
                    } else {
                        mapped.add(item);
                    }
                } else {
                    mapped.add(item);
                }
            }
            return changed ? new DesignObjectQueryElement(kind, mapped, mappedScope) : this;
        }

        @Override
        public String toString() {
            return "Q<" + toXdc() + ">";
        }
    }

    /**
     * A single Tcl word composed of cell-name and literal-text fragments whose quoting is computed
     * dynamically after scope stripping and cell-name replacement.
     */
    public static class QuotedWordConstraintElement extends UnsupportedConstraintElement {
        private final List<UnsupportedConstraintElement> parts;

        public QuotedWordConstraintElement(List<UnsupportedConstraintElement> parts) {
            this.parts = Collections.unmodifiableList(new ArrayList<>(parts));
        }

        public List<UnsupportedConstraintElement> getParts() {
            return parts;
        }

        @Override
        public String toXdc() {
            return formatWord(UnsupportedConstraintElement.toXdc(parts.stream()));
        }

        @Override
        public String toXdc(String activeScope) {
            return formatWord(toRawString(activeScope));
        }

        /** Returns the unquoted word text under {@code activeScope} (for list-element re-encoding). */
        public String toRawString(String activeScope) {
            return UnsupportedConstraintElement.toXdc(parts.stream(), activeScope);
        }

        private static String formatWord(String joined) {
            return XDCTools.pinNameNeedsQuoting(joined) ? XDCTools.quotedName(joined) : joined;
        }

        @Override
        public boolean isOutOfScope(String activeScope) {
            for (UnsupportedConstraintElement part : parts) {
                if (part.isOutOfScope(activeScope)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public boolean referencesCell(String name) {
            for (UnsupportedConstraintElement part : parts) {
                if (part.referencesCell(name)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
            boolean changed = false;
            List<UnsupportedConstraintElement> mapped = new ArrayList<>(parts.size());
            for (UnsupportedConstraintElement part : parts) {
                UnsupportedConstraintElement next = part.withReplacedCellNames(cellNameMapper);
                if (next != part) {
                    changed = true;
                }
                mapped.add(next);
            }
            return changed ? new QuotedWordConstraintElement(mapped) : this;
        }

        @Override
        public String toString() {
            return "W<" + toXdc() + ">";
        }
    }


    /**
     * A nested unsupported Tcl command invocation (e.g. {@code [get_pins ... -filter ...]} or
     * {@code [get_clocks -of_objects ...]}), kept structured so emission can hoist only the root-required
     * sub-command without changing the execution scope of opaque sibling arguments.
     */
    public static class NestedCommandConstraintElement extends UnsupportedConstraintElement {
        private final List<UnsupportedConstraintElement> elements;

        public NestedCommandConstraintElement(List<UnsupportedConstraintElement> elements) {
            this.elements = Collections.unmodifiableList(new ArrayList<>(elements));
        }

        public List<UnsupportedConstraintElement> getElements() {
            return elements;
        }

        @Override
        public String toXdc() {
            return UnsupportedConstraintElement.toXdc(elements.stream());
        }

        @Override
        public String toXdc(String activeScope) {
            return UnsupportedConstraintElement.toXdc(elements.stream(), activeScope);
        }

        @Override
        public boolean isOutOfScope(String activeScope) {
            return UnsupportedConstraintElement.hasOutOfScopeElement(elements, activeScope);
        }

        @Override
        public boolean referencesCell(String name) {
            for (UnsupportedConstraintElement elem : elements) {
                if (elem.referencesCell(name)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public UnsupportedConstraintElement withReplacedCellNames(UnaryOperator<String> cellNameMapper) {
            boolean changed = false;
            List<UnsupportedConstraintElement> mapped = new ArrayList<>(elements.size());
            for (UnsupportedConstraintElement elem : elements) {
                UnsupportedConstraintElement next = elem.withReplacedCellNames(cellNameMapper);
                if (next != elem) {
                    changed = true;
                }
                mapped.add(next);
            }
            return changed ? new NestedCommandConstraintElement(mapped) : this;
        }

        @Override
        public String toString() {
            return "CMD<" + toXdc() + ">";
        }
    }


    private static boolean containsCommandSubstitution(List<UnsupportedConstraintElement> elems) {
        for (UnsupportedConstraintElement e : elems) {
            if (e instanceof DesignObjectQueryElement || e instanceof NestedCommandConstraintElement) {
                return true;
            }
            if (e instanceof SyntaxConstraintElement && e.toXdc().startsWith("[")) {
                return true;
            }
        }
        return false;
    }

    private static boolean canBraceQuote(String s) {
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\') {
                if (i + 1 >= s.length()) {
                    return false;
                }
                if (s.charAt(i + 1) == '\n') {
                    return false;
                }
                i++;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                if (depth == 0) {
                    return false;
                }
                depth--;
            }
        }
        return depth == 0;
    }

    private static boolean containsBraceOrBackslash(String s) {
        return s.indexOf('{') >= 0 || s.indexOf('}') >= 0 || s.indexOf('\\') >= 0
                || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0;
    }

    /**
     * Convert a TclObject into UnsupportedConstraintElements
     */
    public static <T> Stream<UnsupportedConstraintElement> objToUnsupportedConstraintElement(Interp interp, TclObject obj, EdifCellLookup<T> lookup, boolean replaceProbableCells, boolean applyWildcardsChooseAny) {
        try {
            Optional<DesignObject<T>> designObject = DesignObject.unwrapTclObject(interp, obj, lookup);
            if (designObject.isPresent()) {
                return designObject.get().toUnsupportedConstraintElement();
            }
            if (obj.getInternalRep() instanceof TclList) {
                TclObject[] elements = TclList.getElements(interp, obj);
                if (elements.length == 0) {
                    return Stream.of(new SyntaxConstraintElement("{}"));
                }
                List<List<UnsupportedConstraintElement>> converted = new ArrayList<>(elements.length);
                boolean needsEvalList = false;
                for (TclObject e : elements) {
                    List<UnsupportedConstraintElement> elemList = objToUnsupportedConstraintElement(
                            interp, e, lookup, false, applyWildcardsChooseAny).collect(Collectors.toList());
                    if (containsCommandSubstitution(elemList) || containsBraceOrBackslash(e.toString())) {
                        needsEvalList = true;
                    }
                    converted.add(elemList);
                }
                Stream<UnsupportedConstraintElement> inner = converted.stream()
                        .flatMap(addSpacesBetween(List::stream));
                if (needsEvalList) {
                    return wrapStream(inner, "[list ", "]");
                }
                return wrapStream(inner, "{", "}");
            }

            final boolean[] startsWithCell = {false};
            final AtomicReference<T> cell = new AtomicReference<>();

            String s = obj.toString();
            List<UnsupportedConstraintElement> res = new ArrayList<>();
            TclHashIdentifiedObject.unpack(interp, s, partS -> {
                res.add(new UnsupportedConstraintElement.NameConstraintElement(partS));
            }, partObj -> {
                DesignObject<T> po = DesignObject.requireCastUnwrappedObject(partObj, lookup);
                if (po instanceof CellObject && cell.get()==null) {
                    List<T> cells = ((CellObject<T>) po).getCells();
                    if (cells.size()!=1) {
                        throw new RuntimeException("should have one cell??");
                    }
                    startsWithCell[0] = true;

                    T c = cells.iterator().next();
                    cell.set(c);
                } else {
                    po.toUnsupportedConstraintElement().forEach(res::add);
                }
            });

            if (replaceProbableCells) {
                absorbIntoCells(lookup, res, cell.get(), applyWildcardsChooseAny);
            } else if (cell.get()!=null) {
                String absName = lookup.getAbsoluteFinalName(cell.get());
                String scope = lookup.getCurrentInstanceFinalName();
                res.add(0, new UnsupportedConstraintElement.CellConstraintElement(absName, scope));
            }

            boolean hasCellElem = false;
            boolean allCellOrName = !res.isEmpty();
            for (UnsupportedConstraintElement elem : res) {
                if (elem instanceof CellConstraintElement) {
                    hasCellElem = true;
                } else if (!(elem instanceof NameConstraintElement)) {
                    allCellOrName = false;
                }
            }
            if (hasCellElem && allCellOrName) {
                return Stream.of(new QuotedWordConstraintElement(res));
            }

            if (res.isEmpty() && s.isEmpty()) {
                return Stream.of(new SyntaxConstraintElement("{}"));
            }
            if (res.size() == 1 && res.get(0) instanceof NameConstraintElement) {
                String literal = res.get(0).toXdc();
                if (XDCTools.pinNameNeedsQuoting(literal)) {
                    if (canBraceQuote(literal)) {
                        return wrapStream(res.stream(), "{", "}");
                    }
                    return Stream.of(new NameConstraintElement(XDCTools.quotedName(literal)));
                }
                return res.stream();
            }

            if (XDCTools.stringNeedsBraces(s)) {
                return wrapStream(res.stream(), "{", "}");
            }
            return res.stream();

        } catch (TclException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * If a cell name is followed by text that looks like a subcell reference, absorb that text into the cell name
     */
    private static <T> void absorbIntoCells(EdifCellLookup<T> lookup, List<UnsupportedConstraintElement> res, T cell, boolean applyWildcardsChooseAny) {
        if (res.size()!=1 || lookup==null) {
            return;
        }
        String suffix = res.get(0).toXdc();
        if (cell != null) {
            if (!suffix.startsWith("/")) {
                //Suffix should always start with slash, something unsupported is happening

                //Currently unimplemented! The code is trying to access a sibling cell on the same hierarchy level.
                //Need to strip last level off cell, prepend suffix with its name
                throw new RuntimeException("Suffix should start with slash!");
            }
            suffix = suffix.substring(1);
        } else {
            cell = lookup.getRoot();
        }

        while (suffix!=null) {
            int slashPos = suffix.indexOf("/");
            String currLevel, remaining;
            if (slashPos == -1) {
                currLevel = suffix;
                remaining = null;
            } else {
                currLevel = suffix.substring(0, slashPos);
                remaining = suffix.substring(slashPos+1);
            }
            T child = lookup.getChild(cell, currLevel);
            if (child == null) {
                if (applyWildcardsChooseAny) {
                    List<T> matches = lookup.getChildrenOf(cell)
                            .filter(x-> EdifCellLookup.wildcardMatch(lookup.getRelativeOriginalName(x), currLevel))
                            .collect(Collectors.toList());
                    if (matches.isEmpty()) {
                        break;
                    }
                    child = matches.get(0);
                } else {
                    break;
                }
            }
            if (child == null) {
                break;
            }
            cell = child;
            suffix = remaining;
        }

        if (cell==lookup.getRoot()) {
            return;
        }

        res.clear();
        res.add(new UnsupportedConstraintElement.CellConstraintElement(
                lookup.getAbsoluteFinalName(cell), lookup.getCurrentInstanceFinalName()));
        if (suffix!=null) {
            res.add(new NameConstraintElement("/"+suffix));
        }
    }
}
