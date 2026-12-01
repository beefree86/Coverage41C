/*
 * This file is a part of Coverage41C.
 *
 * Copyright (c) 2020-2026
 * Kosolapov Stanislav aka proDOOMman <prodoomman@gmail.com> and contributors
 *
 * SPDX-License-Identifier: LGPL-3.0-or-later
 *
 * Coverage41C is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 3.0 of the License, or (at your option) any later version.
 *
 * Coverage41C is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with Coverage41C.
 */
package com.clouds42;

import com.github._1c_syntax.bsl.parser.BSLLexer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

// Blocks of code between change markers: "// ++ demo" … "// -- demo". Each marker pair is parsed on its own.
final class ChangeBlocks {

    static final ChangeBlocks NONE = new ChangeBlocks(Collections.emptyList(), Collections.emptyList());

    private final List<Block> blocks;
    private final List<String> warnings;

    private ChangeBlocks(List<Block> blocks, List<String> warnings) {
        this.blocks = blocks;
        this.warnings = warnings;
    }

    static ChangeBlocks parse(String[] lines, List<ExclusionRules.ChangeMarker> markers, String modulePath,
                              Supplier<List<Token>> tokens, Supplier<? extends ParseTree> astSupplier) {
        List<Block> blocks = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        List<CoverageMarkers.BlockRange> scopes = null;
        Map<Integer, Comment> comments = markerComments(lines, markers, tokens);
        for (ExclusionRules.ChangeMarker marker : markers) {
            Pairing pairing = pairMarkers(comments.values(), marker);
            if (comments.values().stream().anyMatch(comment -> comment.regionEnd
                    && marker.isEnd(comment.text) && !marker.isBegin(comment.text))) {
                if (scopes == null) {
                    scopes = CoverageMarkers.blockRanges(astSupplier.get());
                }
                List<Block> regions = markedRegions(scopes, comments, marker);
                if (!regions.isEmpty()) {
                    pairing.repairRegions(regions, comments, marker, scopes);
                }
            }
            blocks.addAll(pairing.blocks);
            for (Comment end : pairing.unmatchedEnds) {
                warnings.add(modulePath + ":" + end.line + " → " + marker.getSource() + ": end without begin");
            }
            for (Comment beginComment : pairing.unmatchedBegins) {
                int begin = beginComment.line;
                if (marker.closesUnclosed()) {
                    if (scopes == null) {
                        scopes = CoverageMarkers.blockRanges(astSupplier.get());
                    }
                    CoverageMarkers.BlockRange boundary = new CoverageMarkers.BlockRange(1, lines.length, "module", true);
                    for (CoverageMarkers.BlockRange scope : scopes) {
                        if (scope.kind.equals("statement")) {
                            continue;
                        }
                        if (scope.containsMarker(begin, beginComment.precedingCodeToken)
                                && (!boundary.kind.equals("method") || scope.kind.equals("method"))) {
                            if (scope.kind.equals("method") || scope.begin >= boundary.begin) {
                                boundary = scope;
                            }
                        }
                    }
                    if (boundary.complete) {
                        blocks.add(new Block(marker, beginComment, boundary.end, boundary.kind));
                    } else {
                        warnings.add(modulePath + ":" + begin + " → " + marker.getSource()
                                + ": method boundary is incomplete, block is not closed, not counted");
                    }
                } else {
                    warnings.add(modulePath + ":" + begin + " → " + marker.getSource()
                            + ": block is not closed, not counted");
                }
            }
        }
        return new ChangeBlocks(blocks, warnings);
    }

    private static Pairing pairMarkers(Iterable<Comment> comments, ExclusionRules.ChangeMarker marker) {
        Pairing pairing = new Pairing();
        Deque<Comment> open = new ArrayDeque<>();
        for (Comment comment : comments) {
            // The end is checked first, so one pattern in begin and end opens and closes blocks in turn.
            if (!open.isEmpty() && marker.isEnd(comment.text)) {
                pairing.blocks.add(new Block(marker, open.pop(), comment));
            } else if (marker.isBegin(comment.text)) {
                open.push(comment);
            } else if (marker.isEnd(comment.text)) {
                pairing.unmatchedEnds.add(comment);
            }
        }
        open.descendingIterator().forEachRemaining(pairing.unmatchedBegins::add);
        return pairing;
    }

    private static List<Block> markedRegions(List<CoverageMarkers.BlockRange> scopes, Map<Integer, Comment> comments,
                                             ExclusionRules.ChangeMarker marker) {
        List<Block> regions = new ArrayList<>();
        for (CoverageMarkers.BlockRange scope : scopes) {
            if (!scope.kind.equals("region")) {
                continue;
            }
            Comment begin = comments.get(scope.begin);
            Comment end = comments.get(scope.end);
            if (begin != null && end != null && end.regionEnd
                    && marker.isBegin(begin.text) && !marker.isEnd(begin.text)
                    && marker.isEnd(end.text) && !marker.isBegin(end.text)) {
                regions.add(new Block(marker, begin, end));
            }
        }
        return regions;
    }

    // Line comments that may be markers, in line order. A cheap text check comes first: the lexer runs only
    // for a module with a marker-like "//" somewhere, and a "//" inside a string literal is not a comment.
    private static Map<Integer, Comment> markerComments(String[] lines, List<ExclusionRules.ChangeMarker> markers,
                                                Supplier<List<Token>> tokensSupplier) {
        Map<Integer, Comment> comments = new LinkedHashMap<>();
        List<Token> tokens = null;
        Map<Integer, Token> lineComments = null;
        for (int index = 0; index < lines.length; index++) {
            if (!mayHoldMarker(lines[index], markers)) {
                continue;
            }
            if (tokens == null) {
                tokens = tokensSupplier.get();
                lineComments = new HashMap<>();
                for (Token token : CoverageMarkers.activeLineComments(tokens)) {
                    lineComments.put(token.getLine(), token);
                }
            }
            Token token = lineComments.get(index + 1);
            if (token != null) {
                Token code = CoverageMarkers.previousCodeTokenOnLine(tokens, token);
                boolean inline = code != null;
                while (code != null && code.getType() == BSLLexer.SEMICOLON) {
                    code = CoverageMarkers.previousCodeTokenOnLine(tokens, code);
                }
                boolean regionEnd = code != null && code.getType() == BSLLexer.PREPROC_END_REGION;
                comments.put(index + 1, new Comment(index + 1, token.getText(), inline,
                        code == null ? -1 : code.getTokenIndex(), regionEnd));
            }
        }
        return comments;
    }

    private static boolean mayHoldMarker(String text, List<ExclusionRules.ChangeMarker> markers) {
        for (int index = text.indexOf("//"); index >= 0; index = text.indexOf("//", index + 1)) {
            for (ExclusionRules.ChangeMarker marker : markers) {
                if (marker.mayMatchAt(text, index)) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean covers(int line) {
        return blocks.stream().anyMatch(block -> block.covers(line));
    }

    boolean intersects(int firstLine, int lastLine) {
        return blocks.stream().anyMatch(block -> block.intersects(firstLine, lastLine));
    }

    boolean isEmpty() {
        return blocks.isEmpty();
    }

    Set<String> sourcesCovering(int line) {
        Set<String> sources = new LinkedHashSet<>();
        blocks.stream().filter(block -> block.covers(line))
                .forEach(block -> sources.add(block.getMarker().getSource()));
        return sources;
    }

    Map<String, List<Block>> bySource() {
        Map<String, List<Block>> result = new LinkedHashMap<>();
        blocks.forEach(block -> result.computeIfAbsent(block.getMarker().getSource(), key -> new ArrayList<>())
                .add(block));
        return result;
    }

    List<String> getWarnings() {
        return Collections.unmodifiableList(warnings);
    }

    private static final class Pairing {
        private List<Block> blocks = new ArrayList<>();
        private final List<Comment> unmatchedBegins = new ArrayList<>();
        private final List<Comment> unmatchedEnds = new ArrayList<>();

        private void repairRegions(List<Block> regions, Map<Integer, Comment> comments,
                                   ExclusionRules.ChangeMarker marker, List<CoverageMarkers.BlockRange> scopes) {
            Map<Integer, Block> pairsByLine = indexBoundaries(blocks);
            Map<Integer, Block> markedScopesByLine = enclosingRegions(comments.values(), indexBoundaries(regions));
            List<Block> enclosingBlocks = new ArrayList<>();
            Set<Block> repairs = regionsToRepair(regions, pairsByLine, markedScopesByLine,
                    scopes, comments, enclosingBlocks);
            Set<Block> matchingScopes = new LinkedHashSet<>(repairs);
            if (!repairs.isEmpty()) {
                restoreRegionBoundaries(repairs, enclosingBlocks, matchingScopes, comments, markedScopesByLine, marker);
            }
        }

        private void restoreRegionBoundaries(Set<Block> repairs, List<Block> enclosingBlocks, Set<Block> matchingScopes,
                                             Map<Integer, Comment> comments, Map<Integer, Block> markedScopesByLine,
                                             ExclusionRules.ChangeMarker marker) {
            Map<Integer, Block> boundariesByLine = indexBoundaries(repairs);
            Set<Integer> usedLines = new HashSet<>(boundariesByLine.keySet());
            for (Block block : enclosingBlocks) {
                usedLines.add(block.beginLine);
                usedLines.add(block.endLine);
            }
            Map<Integer, Block> scopesByLine = enclosingRegions(comments.values(), boundariesByLine);
            unmatchedBegins.removeIf(comment -> usedLines.contains(comment.line));
            unmatchedEnds.removeIf(comment -> usedLines.contains(comment.line));

            List<Block> retained = new ArrayList<>();
            for (Block block : blocks) {
                boolean beginUsed = usedLines.contains(block.beginLine);
                boolean endUsed = usedLines.contains(block.endLine);
                Block beginRegion = markedScopesByLine.get(block.beginLine);
                Block endRegion = markedScopesByLine.get(block.endLine);
                boolean crossesFromRepair = disjointRegions(scopesByLine.get(block.beginLine), endRegion);
                boolean crossesToRepair = disjointRegions(beginRegion, scopesByLine.get(block.endLine));
                if (!beginUsed && !endUsed && !crossesFromRepair && !crossesToRepair) {
                    retained.add(block);
                    continue;
                }
                // A locally paired neighbor is a separate scope for detached markers.
                if (crossesFromRepair) {
                    matchingScopes.add(endRegion);
                }
                if (crossesToRepair) {
                    matchingScopes.add(beginRegion);
                }
                if (!beginUsed) {
                    unmatchedBegins.add(comments.get(block.beginLine));
                }
                if (!endUsed) {
                    unmatchedEnds.add(comments.get(block.endLine));
                }
            }
            if (matchingScopes.size() > repairs.size()) {
                scopesByLine = enclosingRegions(comments.values(), indexBoundaries(matchingScopes));
            }
            pairRemainingMarkers(comments.values(), scopesByLine, markedScopesByLine, marker, retained);
            retained.addAll(repairs);
            retained.addAll(enclosingBlocks);
            retained.sort(Comparator.comparingInt(Block::getEndLine));
            blocks = retained;
        }

        // Restore enclosing pairs from free markers without reclassifying overlapping patterns.
        private void pairRemainingMarkers(Iterable<Comment> comments, Map<Integer, Block> scopesByLine,
                                          Map<Integer, Block> markedScopesByLine,
                                          ExclusionRules.ChangeMarker marker, List<Block> retained) {
            Set<Comment> begins = new HashSet<>(unmatchedBegins);
            Set<Comment> ends = new HashSet<>(unmatchedEnds);
            unmatchedBegins.clear();
            unmatchedEnds.clear();
            Map<Block, Deque<Comment>> openByScope = new HashMap<>();
            for (Comment comment : comments) {
                Block scope = scopesByLine.get(comment.line);
                if (begins.contains(comment)) {
                    openByScope.computeIfAbsent(scope, key -> new ArrayDeque<>()).push(comment);
                } else if (ends.contains(comment)) {
                    Deque<Comment> open = openByScope.get(scope);
                    if (open == null || open.isEmpty()
                            || disjointRegions(markedScopesByLine.get(open.peek().line), markedScopesByLine.get(comment.line))) {
                        unmatchedEnds.add(comment);
                    } else {
                        retained.add(new Block(marker, open.pop(), comment));
                    }
                }
            }
            openByScope.values().forEach(unmatchedBegins::addAll);
            unmatchedBegins.sort(Comparator.comparingInt(comment -> comment.line));
        }

        private Set<Block> regionsToRepair(List<Block> regions, Map<Integer, Block> pairsByLine,
                                           Map<Integer, Block> markedScopesByLine,
                                           List<CoverageMarkers.BlockRange> scopes, Map<Integer, Comment> comments,
                                           List<Block> enclosingBlocks) {
            Map<Integer, Block> regionsByLine = indexBoundaries(regions);
            NavigableMap<Integer, CoverageMarkers.BlockRange> methodsByLine = new TreeMap<>();
            Map<Integer, Integer> regionEndsByBegin = new HashMap<>();
            if (!unmatchedBegins.isEmpty()) {
                for (CoverageMarkers.BlockRange scope : scopes) {
                    if (scope.kind.equals("method")) {
                        methodsByLine.put(scope.begin, scope);
                    } else if (scope.kind.equals("region")) {
                        regionEndsByBegin.put(scope.begin, scope.end);
                    }
                }
            }
            Map<Block, NavigableMap<Integer, Comment>> enclosingBeginsByScope = new HashMap<>();
            for (Comment begin : unmatchedBegins) {
                if ((!begin.inline || regionEndsByBegin.containsKey(begin.line)) && methodAt(methodsByLine, begin.line) == null) {
                    enclosingBeginsByScope.computeIfAbsent(markedScopesByLine.get(begin.line), key -> new TreeMap<>())
                            .put(begin.line, begin);
                }
            }
            Deque<Block> pending = new ArrayDeque<>();
            Set<Block> repairs = new LinkedHashSet<>();
            List<Block> regionsWithEnclosingEnd = new ArrayList<>();
            for (Block region : regions) {
                Block beginPair = pairsByLine.get(region.beginLine);
                Block endPair = pairsByLine.get(region.endLine);
                if (beginPair == null || endPair == null
                        || (beginPair.endLine > region.endLine && regionsByLine.containsKey(beginPair.endLine))
                        || (endPair.beginLine < region.beginLine && regionsByLine.containsKey(endPair.beginLine))) {
                    enqueueRegion(region, repairs, pending);
                } else if (!beginPair.endInline && beginPair.endLine > region.endLine) {
                    regionsWithEnclosingEnd.add(region);
                }
            }
            // Close the innermost ordinary pair first, as in the initial stack-based matching.
            regionsWithEnclosingEnd.sort(Comparator.comparingInt(region -> pairsByLine.get(region.beginLine).endLine));
            Map<Block, Block> enclosingByRegion = new HashMap<>();
            for (Block region : regionsWithEnclosingEnd) {
                Block enclosing = reserveEnclosingBlock(region, pairsByLine.get(region.beginLine),
                        pairsByLine.get(region.endLine), comments, markedScopesByLine,
                        enclosingBeginsByScope, methodsByLine, regionEndsByBegin);
                if (enclosing != null) {
                    enclosingBlocks.add(enclosing);
                    enclosingByRegion.put(region, enclosing);
                    enqueueRegion(region, repairs, pending);
                }
            }
            if (!enclosingByRegion.isEmpty()) {
                reserveOuterBlocks(enclosingByRegion, enclosingBeginsByScope, markedScopesByLine,
                        methodsByLine, regionEndsByBegin, comments, enclosingBlocks);
            }
            if (pending.isEmpty()) {
                return repairs;
            }

            NavigableMap<Integer, Block> orderedPairs = new TreeMap<>(pairsByLine);
            while (!pending.isEmpty()) {
                Block region = pending.removeFirst();
                Block beginPair = pairsByLine.get(region.beginLine);
                if (beginPair != null) {
                    enqueueRegion(regionsByLine.get(beginPair.endLine), repairs, pending);
                }
                Block endPair = pairsByLine.get(region.endLine);
                if (endPair != null) {
                    enqueueRegion(regionsByLine.get(endPair.beginLine), repairs, pending);
                }

                // A surplus marker can capture a directive of a disjoint marked region.
                for (Map.Entry<Integer, Block> entry
                        : orderedPairs.subMap(region.beginLine, true, region.endLine, true).entrySet()) {
                    Block pair = entry.getValue();
                    int partner = entry.getKey() == pair.beginLine ? pair.endLine : pair.beginLine;
                    Block neighbor = regionsByLine.get(partner);
                    if (disjointRegions(region, neighbor)) {
                        enqueueRegion(neighbor, repairs, pending);
                    }
                }
            }
            return repairs;
        }

        private void reserveOuterBlocks(Map<Block, Block> enclosingByRegion,
                                        Map<Block, NavigableMap<Integer, Comment>> enclosingBeginsByScope,
                                        Map<Integer, Block> markedScopesByLine,
                                        NavigableMap<Integer, CoverageMarkers.BlockRange> methods,
                                        Map<Integer, Integer> regionEndsByBegin,
                                        Map<Integer, Comment> comments, List<Block> enclosingBlocks) {
            // Blocks are still in their original closing order.
            for (Block pair : blocks) {
                Block scope = markedScopesByLine.get(pair.endLine);
                NavigableMap<Integer, Comment> unmatched = enclosingBeginsByScope.get(scope);
                if (unmatched == null || unmatched.isEmpty() || pair.endInline
                        || scope != markedScopesByLine.get(pair.beginLine) || methodAt(methods, pair.endLine) != null) {
                    continue;
                }
                CoverageMarkers.BlockRange method = methodWithHeaderMarker(comments.get(pair.beginLine), methods);
                if (method == null || !method.complete) {
                    continue;
                }
                // Only revisit a method inside a newly restored enclosing block, before that block's region.
                int enclosingStart = enclosingByRegion.entrySet().stream()
                        .filter(entry -> entry.getValue().beginLine < method.begin
                                && method.end < entry.getKey().beginLine
                                && entry.getValue().endLine < pair.endLine
                                && markedScopesByLine.get(entry.getValue().beginLine) == scope)
                        .mapToInt(entry -> entry.getValue().beginLine)
                        .min().orElse(0);
                Map.Entry<Integer, Comment> begin = unmatched.lowerEntry(enclosingStart);
                if (begin != null) {
                    Integer regionEnd = regionEndsByBegin.get(begin.getKey());
                    if (regionEnd != null && pair.endLine > regionEnd) {
                        continue;
                    }
                    unmatched.remove(begin.getKey());
                    enclosingBlocks.add(new Block(pair.marker, begin.getValue(), comments.get(pair.endLine)));
                }
            }
        }

        private static Block reserveEnclosingBlock(Block region, Block beginPair, Block endPair,
                                                     Map<Integer, Comment> comments, Map<Integer, Block> markedScopesByLine,
                                                     Map<Block, NavigableMap<Integer, Comment>> enclosingBeginsByScope,
                                                     NavigableMap<Integer, CoverageMarkers.BlockRange> methods,
                                                     Map<Integer, Integer> regionEndsByBegin) {
            Comment innerBegin = comments.get(endPair.beginLine);
            // A marker on a method declaration can capture the region end and leave the outer start unmatched.
            CoverageMarkers.BlockRange method = methodWithHeaderMarker(innerBegin, methods);
            if (method == null || method.begin <= region.beginLine || method.end >= region.endLine
                    || methodAt(methods, beginPair.endLine) != null) {
                return null;
            }
            Block outsideScope = markedScopesByLine.get(beginPair.endLine);
            if (outsideScope != null && outsideScope.beginLine >= region.beginLine) {
                return null;
            }
            NavigableMap<Integer, Comment> unmatched = enclosingBeginsByScope.get(outsideScope);
            Map.Entry<Integer, Comment> begin = unmatched == null ? null : unmatched.lowerEntry(region.beginLine);
            if (begin == null) {
                return null;
            }
            Integer regionEnd = regionEndsByBegin.get(begin.getKey());
            if (regionEnd != null && beginPair.endLine > regionEnd) {
                return null;
            }
            // Reserve the exterior pair so a free marker from an earlier method cannot capture its end.
            unmatched.remove(begin.getKey());
            return new Block(region.marker, begin.getValue(), comments.get(beginPair.endLine));
        }

        private static CoverageMarkers.BlockRange methodWithHeaderMarker(Comment comment,
                                                                         NavigableMap<Integer, CoverageMarkers.BlockRange> methods) {
            CoverageMarkers.BlockRange method = methodAt(methods, comment.line);
            return comment.inline && method != null && comment.precedingCodeToken <= method.headerEndToken
                    ? method : null;
        }

        private static CoverageMarkers.BlockRange methodAt(NavigableMap<Integer, CoverageMarkers.BlockRange> methods,
                                                            int line) {
            Map.Entry<Integer, CoverageMarkers.BlockRange> method = methods.floorEntry(line);
            return method != null && line <= method.getValue().end ? method.getValue() : null;
        }

        private static Map<Integer, Block> enclosingRegions(Iterable<Comment> comments,
                                                            Map<Integer, Block> boundaries) {
            Map<Integer, Block> scopes = new HashMap<>();
            Deque<Block> open = new ArrayDeque<>();
            for (Comment comment : comments) {
                Block boundary = boundaries.get(comment.line);
                if (boundary != null && comment.line == boundary.beginLine) {
                    open.push(boundary);
                }
                if (!open.isEmpty()) {
                    scopes.put(comment.line, open.peek());
                }
                if (boundary != null && comment.line == boundary.endLine) {
                    open.pop();
                }
            }
            return scopes;
        }

        private static boolean disjointRegions(Block first, Block second) {
            return first != null && second != null
                    && (first.endLine < second.beginLine || second.endLine < first.beginLine);
        }

        private static Map<Integer, Block> indexBoundaries(Iterable<Block> blocks) {
            Map<Integer, Block> byLine = new HashMap<>();
            for (Block block : blocks) {
                byLine.put(block.beginLine, block);
                byLine.put(block.endLine, block);
            }
            return byLine;
        }

        private static void enqueueRegion(Block region, Set<Block> repairs, Deque<Block> pending) {
            if (region != null && repairs.add(region)) {
                pending.addLast(region);
            }
        }
    }

    private static final class Comment {
        private final int line;
        private final String text;
        // The comment follows code on the same line.
        private final boolean inline;
        private final int precedingCodeToken;
        private final boolean regionEnd;

        private Comment(int line, String text, boolean inline, int precedingCodeToken, boolean regionEnd) {
            this.line = line;
            this.text = text;
            this.inline = inline;
            this.precedingCodeToken = precedingCodeToken;
            this.regionEnd = regionEnd;
        }
    }

    static final class Block {
        private final ExclusionRules.ChangeMarker marker;
        private final int beginLine;
        private final boolean beginInline;
        private final int endLine;
        private final boolean endInline;
        private final String boundary;

        private Block(ExclusionRules.ChangeMarker marker, Comment begin, Comment end) {
            this(marker, begin, end.line, end.inline, null);
        }

        private Block(ExclusionRules.ChangeMarker marker, Comment begin, int endLine, String boundary) {
            this(marker, begin, endLine, false, boundary);
        }

        private Block(ExclusionRules.ChangeMarker marker, Comment begin, int endLine, boolean endInline,
                      String boundary) {
            this.boundary = boundary;
            this.marker = marker;
            this.beginLine = begin.line;
            this.beginInline = begin.inline;
            this.endLine = endLine;
            this.endInline = endInline;
        }

        ExclusionRules.ChangeMarker getMarker() {
            return marker;
        }

        int getBeginLine() {
            return beginLine;
        }

        int getEndLine() {
            return endLine;
        }

        boolean isAutomaticallyClosed() {
            return boundary != null;
        }

        String getBoundary() {
            return boundary;
        }

        // A comment-only marker line stays outside the block; a marker after code keeps its line in the block.
        boolean covers(int line) {
            return intersects(line, line);
        }

        private boolean intersects(int firstLine, int lastLine) {
            int firstIncluded = beginInline ? beginLine : beginLine + 1;
            int lastIncluded = endInline || isAutomaticallyClosed() ? endLine : endLine - 1;
            return Math.max(firstLine, firstIncluded) <= Math.min(lastLine, lastIncluded);
        }
    }
}
