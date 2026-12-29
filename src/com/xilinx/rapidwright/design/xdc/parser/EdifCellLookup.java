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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import com.xilinx.rapidwright.edif.EDIFHierCellInst;
import com.xilinx.rapidwright.edif.EDIFNetlist;
import com.xilinx.rapidwright.edif.EDIFTools;
import org.apache.commons.io.FilenameUtils;
import org.jetbrains.annotations.NotNull;
import tcl.lang.Interp;
import tcl.lang.TclException;
import tcl.lang.TclObject;

/**
 * Lookup Cells for use in the XDC Parser.
 * <p>
 * Cells can have different names in the source XDC versus the actual objects in the design. This allows rewriting
 * constraints to match a possibly restructured design. Cells have an <i>original</i> and a <i>final</i> name to
 * support this.
 * <p>
 * A derived class can specify how to do this mapping. {@link RegularEdifCellLookup} operates on EDIF netlists without
 * rewriting.
 *
 * @param <T> Representation of Cells
 */
public abstract class EdifCellLookup<T> {

    /** All cells, kept by {@link #getAllCellInsts()} while caching is on; null before its first call. */
    private volatile List<T> allCells;
    /** {@link #getAllCellInsts()} reuses one list of all cells (see {@link #setCacheAllCellInsts(boolean)}). */
    private volatile boolean cacheAllCellInsts;
    /** Current instance scope for relative queries; null means {@link #getRoot()}. */
    private T currentInstance;
    /** False when an unresolved {@code current_instance} left the scope unknown. */
    private boolean scopeValid = true;

    /** @return The backing {@link EDIFNetlist}, or {@code null} if this lookup does not expose one. */
    public EDIFNetlist getNetlist() {
        return null;
    }

    /** @return The current instance scope ({@link #getRoot()} when at the top level). */
    public T getCurrentInstance() {
        return currentInstance != null ? currentInstance : getRoot();
    }

    /** Sets the current instance scope ({@code null} resets to the top-level root). */
    public void setCurrentInstance(T inst) {
        this.currentInstance = inst;
        this.scopeValid = true;
    }

    /** Resets the current instance scope back to the top-level root. */
    public void resetCurrentInstance() {
        this.currentInstance = null;
        this.scopeValid = true;
    }

    /** @return True if the current scope is valid (no failed {@code current_instance} is active). */
    public boolean isScopeValid() {
        return scopeValid;
    }

    /** Marks whether the current instance scope is valid. */
    public void setScopeValid(boolean valid) {
        this.scopeValid = valid;
    }

    /** @return True when the current instance is the top-level root. */
    public boolean isAtRootScope() {
        return currentInstance == null || currentInstance.equals(getRoot());
    }

    /**
     * @return Absolute final name of the active {@code current_instance} scope, or empty string when at root scope
     *         or when the scope is invalid.
     */
    public String getCurrentInstanceFinalName() {
        if (isAtRootScope() || !isScopeValid()) {
            return "";
        }
        String scope = getAbsoluteFinalName(getCurrentInstance());
        return scope == null ? "" : scope;
    }

    /** @return Parent cell of {@code cell}, or {@code null} at root / if unsupported. */
    public T getParent(T cell) {
        return null;
    }

    /**
     * Convert a cell to a Tcl Object
     * @param interp the interpreter
     * @param cell the cell
     * @return Tcl object representing the cell
     * @throws TclException
     */
    @NotNull
    public TclObject toReflectObj(Interp interp, T cell) throws TclException {
        return TclHashIdentifiedObject.createReflectObject(interp, getCellClass(), cell);
    }

    /**
     * Stream of the tree of cells rooted at the current cell
     * @param ci base of the tree
     * @return stream of all children
     */
    public Stream<T> allCellInsts(T ci) {
        Stream<T> self = Stream.of(ci);
        Stream<? extends T> directChildren = getChildrenOf(ci);;
        Stream<? extends T> allChildren = directChildren.flatMap(this::allCellInsts);
        return Stream.concat(self, allChildren);
    }

    public Stream<T> getHierCellInstsFromWildcardName(String cellName) {
        return getHierCellInstsFromWildcardName(getRoot(), cellName);
    }

    T getLiteralHierCellInst(T base, String cellName) {
        String unescaped = FilterExpression.unescapeSdcLiteral(cellName);
        if (base.equals(getRoot())) {
            return getInstFromOriginalName(unescaped);
        }
        String baseName = getAbsoluteOriginalName(base);
        return getInstFromOriginalName(baseName.isEmpty() ? unescaped : baseName + EDIFTools.EDIF_HIER_SEP + unescaped);
    }

    public Stream<T> getHierCellInstsFromWildcardName(T base, String cellName) {
        if (!FilterExpression.hasUnescapedWildcard(cellName)) {
            T res = getLiteralHierCellInst(base, cellName);
            if (res == null) {
                return Stream.empty();
            }
            return Stream.of(res);
        }
        // (each part's pattern split into tokens once, not once per child)
        Map<String, WildcardPattern> patterns = new ConcurrentHashMap<>();
        return getChildBySomeAbsoluteName(base, cellName,
                (s, item) -> sdcWildcardPattern(patterns, s).matches(getRelativeOriginalName(item)),
                isChildLookupByOriginalName() ? patterns : null);
    }

    public Stream<T> getHierCellInstsFromRegexpName(String cellName) {
        return getHierCellInstsFromRegexpName(getRoot(), cellName, false);
    }

    public Stream<T> getHierCellInstsFromRegexpName(T base, String cellName, boolean nocase) {
        // (each part's pattern compiled once, not once per child)
        int flags = nocase ? Pattern.CASE_INSENSITIVE : 0;
        Map<String, Pattern> patterns = new ConcurrentHashMap<>();
        return getChildBySomeAbsoluteName(base, cellName,
                (s, item) -> patterns.computeIfAbsent(s, p -> Pattern.compile(p, flags))
                        .matcher(getRelativeOriginalName(item)).matches(),
                null);
    }

    /** @return The wildcard pattern of a name part, split into tokens once per lookup. */
    protected static WildcardPattern wildcardPattern(Map<String, WildcardPattern> patterns, String part) {
        return patterns.computeIfAbsent(part, WildcardPattern::new);
    }

    /** @return The SDC wildcard pattern (with backslash escapes) of a name part, cached once per lookup. */
    protected static WildcardPattern sdcWildcardPattern(Map<String, WildcardPattern> patterns, String part) {
        return patterns.computeIfAbsent(part, WildcardPattern::sdc);
    }

    /**
     * Collects all strict descendants of {@code base} whose relative original name matches at least one pattern in
     * {@code patterns}. Subclasses with a per-parse local-name index (such as {@link RegularEdifCellLookup}) override
     * this to avoid scanning the full hierarchy.
     */
    public void collectHierCellInstsByLocalWildcard(T base, List<WildcardPattern> patterns, Consumer<T> out) {
        if (patterns.isEmpty()) {
            return;
        }
        T effectiveBase = base != null ? base : getRoot();
        getAllCellInstsUnder(effectiveBase).forEach(eci -> {
            if (eci.equals(effectiveBase)) {
                return;
            }
            String local = getRelativeOriginalName(eci);
            for (WildcardPattern wp : patterns) {
                if (wp.matches(local)) {
                    out.accept(eci);
                    return;
                }
            }
        });
    }

    /**
     * Whether {@link #getChild(Object, String)} returns exactly the child whose relative original name is the given
     * name. If so, the wildcard-free parts of a hierarchical name are looked up directly instead of being matched
     * against every child of their parent.
     * @return False here; subclasses whose child lookup is by original name return true.
     */
    protected boolean isChildLookupByOriginalName() {
        return false;
    }

    /**
     * Matches a name against a wildcard pattern exactly as {@link FilenameUtils#wildcardMatch(String, String)} does
     * ('*' any sequence, '?' one character, case-sensitive, including its handling of '?' right after '*'), with
     * the pattern split into tokens once ({@link WildcardPattern}).
     * @param name The name.
     * @param pattern The pattern.
     * @return True if the name matches the pattern.
     */
    public static boolean wildcardMatch(String name, String pattern) {
        if (name == null || pattern == null) {
            return name == null && pattern == null;
        }
        return new WildcardPattern(pattern).matches(name);
    }

    /**
     * A wildcard pattern split into its tokens once. By default matches as {@link FilenameUtils#wildcardMatch};
     * {@link #sdc(String)} additionally interprets SDC backslash escapes ({@code \*}, {@code \?}, {@code \[},
     * {@code \]}, {@code \\}) and normalizes {@code *?} to {@code ?*}.
     */
    public static final class WildcardPattern {
        private static final String WILD_STAR = new String("*");
        private static final String WILD_QMARK = new String("?");

        private final String[] tokens;

        public WildcardPattern(String pattern) {
            this(pattern, false);
        }

        public WildcardPattern(String pattern, boolean sdcEscapes) {
            List<String> list = new ArrayList<>();
            StringBuilder buffer = new StringBuilder();
            boolean prevWasStar = false;
            for (int i = 0; i < pattern.length(); i++) {
                char ch = pattern.charAt(i);
                if (sdcEscapes && ch == '\\' && i + 1 < pattern.length()) {
                    buffer.append(pattern.charAt(++i));
                    prevWasStar = false;
                } else if (ch == '?' || ch == '*') {
                    if (buffer.length() != 0) {
                        list.add(buffer.toString());
                        buffer.setLength(0);
                    }
                    if (ch == '?') {
                        if (sdcEscapes && prevWasStar) {
                            list.set(list.size() - 1, WILD_QMARK);
                            list.add(WILD_STAR);
                        } else {
                            list.add(WILD_QMARK);
                            prevWasStar = false;
                        }
                    } else if (!prevWasStar) {
                        list.add(WILD_STAR);
                        prevWasStar = true;
                    }
                } else {
                    buffer.append(ch);
                    prevWasStar = false;
                }
            }
            if (buffer.length() != 0 || list.isEmpty()) {
                list.add(buffer.toString());
            }
            tokens = list.toArray(new String[0]);
        }

        /** @return A wildcard pattern supporting SDC backslash escapes. */
        public static WildcardPattern sdc(String pattern) {
            return new WildcardPattern(pattern, true);
        }

        /** @return True if this pattern contains no unescaped wildcards and matches a single literal string. */
        public boolean isLiteral() {
            return tokens.length == 1 && tokens[0] != WILD_STAR && tokens[0] != WILD_QMARK;
        }

        /** @return The literal string matched by this pattern, or {@code null} if it contains wildcards. */
        public String getLiteral() {
            return isLiteral() ? tokens[0] : null;
        }

        /** @return True if this pattern matches every string (equivalent to {@code "*"}). */
        public boolean matchesAll() {
            return tokens.length == 1 && tokens[0] == WILD_STAR;
        }

        /** @return The fixed literal prefix before the first wildcard token, or empty string if none. */
        public String getLiteralPrefix() {
            return (tokens.length > 0 && tokens[0] != WILD_STAR && tokens[0] != WILD_QMARK) ? tokens[0] : "";
        }

        /** @return True if the name matches (case-sensitive). */
        public boolean matches(String name) {
            if (isLiteral()) {
                return tokens[0].equals(name);
            }
            if (matchesAll()) {
                return true;
            }
            boolean anyChars = false;
            int textIdx = 0;
            int wcsIdx = 0;
            ArrayDeque<int[]> backtrack = null;
            do {
                if (backtrack != null && !backtrack.isEmpty()) {
                    int[] array = backtrack.pop();
                    wcsIdx = array[0];
                    textIdx = array[1];
                    anyChars = true;
                }
                while (wcsIdx < tokens.length) {
                    String t = tokens[wcsIdx];
                    if (t == WILD_QMARK) {
                        textIdx++;
                        if (textIdx > name.length()) {
                            break;
                        }
                        anyChars = false;
                    } else if (t == WILD_STAR) {
                        anyChars = true;
                        if (wcsIdx == tokens.length - 1) {
                            textIdx = name.length();
                        }
                    } else {
                        if (anyChars) {
                            textIdx = name.indexOf(t, textIdx);
                            if (textIdx < 0) {
                                break;
                            }
                            int repeat = name.indexOf(t, textIdx + 1);
                            if (repeat >= 0) {
                                if (backtrack == null) {
                                    backtrack = new ArrayDeque<>();
                                }
                                backtrack.push(new int[] {wcsIdx, repeat});
                            }
                        } else if (!name.regionMatches(textIdx, t, 0, t.length())) {
                            break;
                        }
                        textIdx += t.length();
                        anyChars = false;
                    }
                    wcsIdx++;
                }
                if (wcsIdx == tokens.length && textIdx == name.length()) {
                    return true;
                }
            } while (backtrack != null && !backtrack.isEmpty());
            return false;
        }
    }

    public abstract T getInstFromOriginalName(String cellName);

    public abstract Stream<? extends T> getChildrenOf(T f);

    public abstract T getChild(T cell, String name);

    private Stream<T> getChildBySomeAbsoluteNameWorker(String[] parts, int level, T current, BiPredicate<String, T> filter,
                                                       Map<String, WildcardPattern> namePatterns) {
        if (level==parts.length) {
            return Stream.of(current);
        }
        Stream<T> direct;
        if (namePatterns != null) {
            WildcardPattern wp = sdcWildcardPattern(namePatterns, parts[level]);
            if (wp.isLiteral()) {
                // A part without unescaped wildcards matches only the child of that name
                T child = getChild(current, wp.getLiteral());
                direct = child == null ? Stream.empty()
                        : getChildBySomeAbsoluteNameWorker(parts, level + 1, child, filter, namePatterns);
            } else {
                Stream<? extends T> children = getChildrenWithName(current, parts[level], filter, wp);
                direct = children.flatMap(c -> getChildBySomeAbsoluteNameWorker(parts, level + 1, c, filter, namePatterns));
            }
        } else {
            Stream<? extends T> children = getChildrenOf(current).filter(child -> filter.test(parts[level], child));
            direct = children.flatMap(c -> getChildBySomeAbsoluteNameWorker(parts, level + 1, c, filter, namePatterns));
        }
        if (level + 1 >= parts.length) {
            return direct;
        }
        List<? extends T> slashed = getSlashedChildrenOf(current);
        if (slashed.isEmpty()) {
            return direct;
        }
        // Flattened child instances whose local name itself contains '/' (e.g. "blk/ff0") span multiple segments
        List<T> extra = null;
        StringBuilder joined = new StringBuilder(parts[level]);
        for (int endLevel = level + 1; endLevel < parts.length; endLevel++) {
            joined.append(EDIFTools.EDIF_HIER_SEP).append(parts[endLevel]);
            String multiPat = joined.toString();
            WildcardPattern multiWp = namePatterns != null ? sdcWildcardPattern(namePatterns, multiPat) : null;
            for (T child : slashed) {
                boolean matched = multiWp != null
                        ? multiWp.matches(getRelativeOriginalName(child))
                        : filter.test(multiPat, child);
                if (matched) {
                    if (extra == null) {
                        extra = new ArrayList<>();
                    }
                    if (endLevel + 1 == parts.length) {
                        extra.add(child);
                    } else {
                        getChildBySomeAbsoluteNameWorker(parts, endLevel + 1, child, filter, namePatterns)
                                .forEach(extra::add);
                    }
                }
            }
        }
        return extra == null ? direct : Stream.concat(direct, extra.stream());
    }

    /**
     * Direct children of {@code cell} whose relative original name contains {@code '/'} (as in flattened netlists).
     * Subclasses may cache and return these so hierarchical wildcard queries also match flattened instance names.
     */
    protected List<? extends T> getSlashedChildrenOf(T cell) {
        return Collections.emptyList();
    }

    /**
     * The children of a cell whose relative original name matches a wildcard name part. A subclass whose
     * children's relative original names are known before the child objects exist may override this to build
     * only the matching children (see {@link #isChildLookupByOriginalName()}).
     * @param cell The parent cell.
     * @param part The name part.
     * @param filter The filter of {@link #getChildBySomeAbsoluteName(String, BiPredicate, Map)} (the wildcard
     *        match of a child's relative original name).
     * @param pattern The part as a wildcard pattern (split once per lookup).
     * @return The matching children.
     */
    protected Stream<? extends T> getChildrenWithName(T cell, String part, BiPredicate<String, T> filter,
                                                      WildcardPattern pattern) {
        return getChildrenOf(cell).filter(child -> filter.test(part, child));
    }


    public Stream<T> getChildBySomeAbsoluteName(String name, BiPredicate<String, T> filter) {
        return getChildBySomeAbsoluteName(name, filter, null);
    }

    /**
     * As {@link #getChildBySomeAbsoluteName(String, BiPredicate)}.
     * @param namePatterns If not null, the filter is a wildcard match, {@link #isChildLookupByOriginalName()} holds
     *        and this is the lookup's cache of the parts' patterns: parts without '*' or '?' are looked up with
     *        {@link #getChild(Object, String)}, the others with {@link #getChildrenWithName}.
     */
    protected Stream<T> getChildBySomeAbsoluteName(String name, BiPredicate<String, T> filter,
                                                   Map<String, WildcardPattern> namePatterns) {
        return getChildBySomeAbsoluteName(getRoot(), name, filter, namePatterns);
    }

    protected Stream<T> getChildBySomeAbsoluteName(T base, String name, BiPredicate<String, T> filter,
                                                   Map<String, WildcardPattern> namePatterns) {

        if (name.isEmpty()) return Stream.of(base);

        String[] parts = name.split(EDIFTools.EDIF_HIER_SEP);

        // Sadly, cells can be named 'fred/' instead of 'fred', this code handles this situation
        if (name.charAt(name.length()-1) == '/') {
            parts[parts.length-1] = parts[parts.length-1] + EDIFTools.EDIF_HIER_SEP;
        }

        return getChildBySomeAbsoluteNameWorker(parts, 0, base, filter, namePatterns);
    }




    public Predicate<T> getAbsoluteRegexFilter(String cellNames) {
        return getAbsoluteRegexFilter(cellNames, false);
    }

    public Predicate<T> getAbsoluteRegexFilter(String cellNames, boolean nocase) {
        Pattern p = Pattern.compile(cellNames, nocase ? Pattern.CASE_INSENSITIVE : 0);
        return eci -> p.matcher(getAbsoluteOriginalName(eci)).matches();
    }

    public Predicate<T> getAbsoluteWildcardFilter(String cellNames) {
        WildcardPattern p = new WildcardPattern(cellNames);
        return eci -> p.matches(getAbsoluteOriginalName(eci));
    }

    /** @return All cells rooted at {@code base} (reusing the cached list when {@code base} is root). */
    public Stream<T> getAllCellInstsUnder(T base) {
        if (base == null || base.equals(getRoot())) {
            return getAllCellInsts();
        }
        return allCellInsts(base);
    }

    /**
     * All cells of the netlist: {@link #allCellInsts(Object) allCellInsts(getRoot())}, the root and every cell
     * below it in pre-order. Every get_cells -hierarchical query without a cell name (e.g. by REF_NAME filter)
     * needs it. Without caching (the default) this is the live, lazy walk. While caching is on
     * ({@link #setCacheAllCellInsts(boolean)}; {@link com.xilinx.rapidwright.design.xdc.XDCParser#parseXDC(
     * com.xilinx.rapidwright.device.Device, List, EdifCellLookup)} turns it on for the duration of each parse),
     * the hierarchy is walked once and the list is reused by later calls.
     * @return Stream of all cells.
     */
    public Stream<T> getAllCellInsts() {
        if (!cacheAllCellInsts) return allCellInsts(getRoot());
        List<T> all = allCells;
        if (all == null) {
            all = allCellInsts(getRoot()).collect(Collectors.toList());
            allCells = all;
        }
        return all.stream();
    }

    /**
     * Drops the list of all cells kept while caching is on (e.g. after a netlist change while caching is on);
     * the next {@link #getAllCellInsts()} walks the hierarchy again.
     */
    public void clearAllCellInstsCache() {
        allCells = null;
    }

    /**
     * Turns the caching of {@link #getAllCellInsts()} on or off; either way drops any list kept so far.
     * XDCParser.parseXDC turns it on for the duration of each parse unless it is on already: a caller that
     * parses an XDC in several parts with one lookup (e.g. re-parsing parts of a file whose whole-text parse
     * failed) may turn it on itself to share one list across those parses. The caller guarantees that the
     * netlist is not edited while caching is on (or calls {@link #clearAllCellInstsCache()} after an edit), and
     * turns it off when done: the list is held until then.
     * @param cache True to walk the hierarchy once and reuse the list of all cells.
     */
    public void setCacheAllCellInsts(boolean cache) {
        cacheAllCellInsts = cache;
        allCells = null;
    }

    /** @return True while {@link #getAllCellInsts()} reuses one list ({@link #setCacheAllCellInsts(boolean)}). */
    public boolean isCacheAllCellInsts() {
        return cacheAllCellInsts;
    }

    public abstract EDIFHierCellInst toEdifHierCellInst(T cell);

    public Predicate<T> getCellTypeFilter(Set<String> values) {
        return ci -> values.contains(getCellType(ci));
    }

    public abstract T getRoot();

    public abstract String getAbsoluteFinalName(T current);
    public abstract String getRelativeFinalName(T current);
    public abstract String getAbsoluteOriginalName(T current);
    public abstract String getRelativeOriginalName(T current);

    public abstract String getCellType(T current);

    public abstract Class<?> getCellClass();

    @SuppressWarnings("unchecked") // Checked by the cast to the cell class, which is that of T
    public T castCellInst(Object obj) {
        return (T)getCellClass().cast(obj);
    }

    public abstract T getInstFromFinalName(String s);

    public String getOriginalName(String s) {
        return getAbsoluteOriginalName(getInstFromFinalName(s));
    }
}
