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

import com.github._1c_syntax.bsl.parser.BSLTokenizer;
import org.antlr.v4.runtime.Token;
import org.antlr.v4.runtime.tree.ParseTree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeout;

class ChangeBlocksTest {

    private static final String DEFAULT = "{'changeMarkers':{}}";
    private static final String DEMO = "{'changeMarkers':{'begin':'^\\\\s*//\\\\s*\\\\+\\\\+\\\\s*тест(?![\\\\p{L}\\\\p{N}_])','end':'^\\\\s*//\\\\s*--\\\\s*тест(?![\\\\p{L}\\\\p{N}_])'}}";
    private static final String TEAM = "{'changeMarkers':{'begin':'^\\\\s*//\\\\s*\\\\+\\\\+\\\\s*team(?![\\\\p{L}\\\\p{N}_])','end':'^\\\\s*//\\\\s*--\\\\s*team(?![\\\\p{L}\\\\p{N}_])'}}";
    private static final String TOGGLE = "{'changeMarkers':{'begin':'^// TEAM','end':'^// TEAM'}}";

    @TempDir
    Path tempDir;

    @Test
    void blockCoversLinesBetweenMarkers() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT,
                "Процедура А()", "\tТиповой();", "\t// ++ уч", "\tНаш();", "\t// -- уч", "КонецПроцедуры");

        assertTrue(blocks.covers(4));
        assertFalse(blocks.covers(2));
        assertFalse(blocks.covers(3));
        assertFalse(blocks.covers(5));
        assertEquals(1, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void nestedBlocksOfOnePairAreCounted() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "//++", "А();", "//++", "Б();", "//--", "В();", "//--");

        assertTrue(blocks.covers(2));
        assertTrue(blocks.covers(4));
        assertTrue(blocks.covers(6));
        assertEquals(2, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void unclosedBlockIsNotCountedWithWarning() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "// ++ уч", "А();");

        assertFalse(blocks.covers(2));
        assertTrue(blocks.isEmpty());
        assertEquals(List.of("Module.bsl:1 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void closedBlockInsideUnclosedOneIsCounted() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "//++", "//++", "А();", "//--", "Б();");

        assertTrue(blocks.covers(3));
        assertFalse(blocks.covers(5));
        assertEquals(List.of("Module.bsl:1 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void endWithoutBeginIsWarned() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "А();", "// -- уч");

        assertTrue(blocks.isEmpty());
        assertEquals(List.of("Module.bsl:2 → team.json → changeMarkers[0]: end without begin"), blocks.getWarnings());
    }

    @Test
    void pairsAreParsedSeparately() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "// {{DEMO", "//++", "А();", "// }}DEMO", "Б();", "//--");

        assertTrue(blocks.covers(3));
        assertTrue(blocks.covers(5));
        List<ChangeBlocks.Block> pairs = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(2, pairs.size());
        assertEquals(Set.of(List.of(1, 4), List.of(2, 6)), pairs.stream()
                .map(block -> List.of(block.getBeginLine(), block.getEndLine())).collect(Collectors.toSet()));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markersInsideDeletedExtensionTextDoNotOpenOrCloseBlocks() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT,
                "Процедура Обработать()", "#Удаление", "//++", "#КонецУдаления", "ПервыйВызов();", "//--",
                "//++", "#Delete", "//--", "#EndDelete", "ВторойВызов();", "//--", "КонецПроцедуры");

        assertFalse(blocks.covers(5));
        assertTrue(blocks.covers(11));
        assertEquals(1, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertEquals(List.of("Module.bsl:6 → team.json → changeMarkers[0]: end without begin"), blocks.getWarnings());
    }

    @Test
    void separatorIsNotEnd() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "//++", "// -------------", "А();", "//--");

        assertTrue(blocks.covers(3));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markerInsideMultilineStringIsIgnored() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "Текст = \"", "\t|// ++ уч", "\t|\";");

        assertTrue(blocks.isEmpty());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void sameMarkerOpensAndClosesBlock() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{'begin':'^\\\\s*//\\\\s*DEMO','end':'^\\\\s*//\\\\s*DEMO'}}",
                "// DEMO", "А();", "// DEMO", "Б();");

        assertTrue(blocks.covers(2));
        assertFalse(blocks.covers(4));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void sourcesCoveringNameEveryPairOnce() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "// {{DEMO", "//++", "А();", "//--", "// }}DEMO");

        assertEquals(List.of("team.json → changeMarkers[0]"), List.copyOf(blocks.sourcesCovering(3)));
    }

    @Test
    void enabledClosesAtMethodRegionAndModuleIncludingBoundary() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "#Область Внешняя", "#Область Внутренняя", "//++", "А();", "#КонецОбласти",
                "Б();", "#КонецОбласти", "Процедура Тест()", "//++", "В();", "КонецПроцедуры",
                "//++", "Г();");
        assertTrue(blocks.covers(4));
        assertFalse(blocks.covers(6));
        assertTrue(blocks.covers(10));
        assertTrue(blocks.covers(11));
        assertFalse(blocks.covers(12));
        assertTrue(blocks.covers(13));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void scopeKeywordsInCommentsAndStringsDoNotCloseBlock() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Procedure Test()", "//++", "// EndProcedure", "Text = \"EndProcedure\";",
                "Text = \"", "|#EndRegion", "|EndProcedure\";", "Call();", "EndProcedure", "Other();");
        assertTrue(blocks.covers(8));
        assertTrue(blocks.covers(9));
        assertFalse(blocks.covers(10));
    }

    @Test
    void disabledKeepsWarning() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':false}}", "//++", "А();");
        assertTrue(blocks.isEmpty());
        assertEquals(1, blocks.getWarnings().size());
    }

    @Test
    void functionTakesPriorityOverNestedRegionAndClosedBlocksAreUnchanged() throws Exception {
        String[] lines = {"Function Test()", "#Region Inner", "//++", "Return 1;", "#EndRegion", "EndFunction"};
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}", lines);
        assertTrue(blocks.covers(6));
        assertEquals("method", blocks.bySource().values().iterator().next().get(0).getBoundary());
        String[] closed = {"//++", "Call();", "//--", "Other();"};
        ChangeBlocks enabled = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}", closed);
        ChangeBlocks disabled = parse(DEFAULT, closed);
        for (int line = 1; line <= closed.length; line++) {
            assertEquals(disabled.covers(line), enabled.covers(line));
        }
        assertFalse(enabled.bySource().values().iterator().next().get(0).isAutomaticallyClosed());
    }

    @Test
    void severalUnclosedMethodsKeepIndependentBoundaries() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Procedure First()", "//++", "Call();", "EndProcedure",
                "Procedure Second()", "Before();", "//++", "Call();", "EndProcedure");
        assertTrue(blocks.covers(4));
        assertFalse(blocks.covers(5));
        assertFalse(blocks.covers(6));
        assertTrue(blocks.covers(9));
        assertEquals(2, blocks.bySource().values().iterator().next().size());
    }

    @Test
    void closedNestedBlockKeepsItsEndInsideAutomaticallyClosedBlock() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "//++", "//++", "Call();", "//--", "Other();");
        List<ChangeBlocks.Block> found = blocks.bySource().values().iterator().next();
        assertEquals(2, found.size());
        assertEquals(4, found.get(0).getEndLine());
        assertFalse(found.get(0).isAutomaticallyClosed());
        assertTrue(blocks.covers(5));
        assertEquals("module", found.get(1).getBoundary());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void regionBetweenMethodsDoesNotBelongToFollowingMethod() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "#Область Внешняя", "Процедура А()", "КонецПроцедуры", "#Область Внутренняя",
                "//++", "Процедура Б()", "Наш();", "КонецПроцедуры",
                "Процедура В()", "ЕщеНаш();", "КонецПроцедуры", "#КонецОбласти", "#КонецОбласти");
        ChangeBlocks.Block block = blocks.bySource().values().iterator().next().get(0);
        assertEquals("region", block.getBoundary());
        assertEquals(12, block.getEndLine());
        assertTrue(blocks.covers(10));
        assertFalse(blocks.covers(13));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void methodWithoutEndDoesNotReturnFollowingMethodToCoverage() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Процедура А()", "//++", "Б();", "// хвост повреждённого метода",
                "Процедура В()", "Чужой();", "КонецПроцедуры");
        assertTrue(blocks.isEmpty());
        assertFalse(blocks.covers(6));
        assertEquals(1, blocks.getWarnings().size());
    }

    @Test
    void markerAfterLastStatementOfBrokenMethodDoesNotFallBackToModule() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Функция А()", "Б();", "// хвост повреждённого метода", "//++",
                "Процедура В()", "Чужой();", "КонецПроцедуры");
        assertTrue(blocks.isEmpty());
        assertFalse(blocks.covers(6));
        assertEquals(1, blocks.getWarnings().size());
        assertTrue(blocks.getWarnings().get(0).contains("method boundary is incomplete"));
    }

    @Test
    void recoveredSyntaxErrorKeepsRealMethodBoundary() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Процедура А(", "//++", "Б();", "Если Тогда", "КонецПроцедуры",
                "Процедура В()", "Чужой();", "КонецПроцедуры");
        ChangeBlocks.Block block = blocks.bySource().values().iterator().next().get(0);
        assertEquals("method", block.getBoundary());
        assertEquals(5, block.getEndLine());
        assertFalse(blocks.covers(7));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void methodEndAfterStatementOnSameLineIsIncluded() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Функция А()", "//++", "Возврат 1;КонецФункции",
                "Процедура Б()", "Чужой();", "КонецПроцедуры");
        ChangeBlocks.Block block = blocks.bySource().values().iterator().next().get(0);
        assertEquals("method", block.getBoundary());
        assertEquals(3, block.getEndLine());
        assertTrue(blocks.covers(3));
        assertFalse(blocks.covers(5));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markerAfterModuleStatementOnMethodEndLineClosesAtModuleEnd() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Процедура Подготовка()", "Шаг();",
                "КонецПроцедуры Инициализация(); //++", "НашКод();");
        ChangeBlocks.Block block = blocks.bySource().values().iterator().next().getFirst();
        assertEquals("module", block.getBoundary());
        assertEquals(4, block.getEndLine());
        assertTrue(blocks.covers(3));
        assertTrue(blocks.covers(4));
        assertFalse(blocks.covers(2));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markerImmediatelyAfterMethodEndKeepsTheMethodBoundary() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Процедура Подготовка()", "Шаг();", "КонецПроцедуры //++", "ЧужойКод();");
        assertEquals("method", blocks.bySource().values().iterator().next().getFirst().getBoundary());
        assertTrue(blocks.covers(3));
        assertFalse(blocks.covers(4));
    }

    @Test
    void skipsAstWithoutUnclosedBlocks() throws Exception {
        String config = "{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}";
        Supplier<ParseTree> unusedAst = () -> {
            throw new AssertionError("AST must not be requested without unclosed blocks");
        };
        assertTrue(parseWithAst(config, unusedAst, "Call();").isEmpty());
        ChangeBlocks closed = parseWithAst(config, unusedAst, "//++", "Call();", "//--");
        assertTrue(closed.covers(2));
        assertTrue(closed.getWarnings().isEmpty());
        ChangeBlocks unmatchedEnd = parseWithAst(config, unusedAst, "//--");
        assertEquals(1, unmatchedEnd.getWarnings().size());
    }

    @Test
    void skipsAstWhenAutomaticClosureIsDisabled() throws Exception {
        ChangeBlocks blocks = parseWithAst(DEFAULT, () -> {
            throw new AssertionError("AST must not be requested when automatic closure is disabled");
        }, "//++", "Call();");
        assertTrue(blocks.isEmpty());
        assertEquals(1, blocks.getWarnings().size());
    }

    @Test
    void requestsAstOnceForMultipleUnclosedMarkerPairs() throws Exception {
        String[] lines = {"Procedure Test()", "//++", "// {{DEMO", "Call();", "EndProcedure"};
        AtomicInteger requests = new AtomicInteger();
        BSLTokenizer tokenizer = new BSLTokenizer(String.join("\n", lines));
        ChangeBlocks blocks = parseWithAst("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}", () -> {
            requests.incrementAndGet();
            return tokenizer.getAst();
        }, lines);
        assertEquals(1, requests.get());
        assertEquals(2, blocks.bySource().values().iterator().next().size());
        assertTrue(blocks.covers(5));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void endMarkerAfterCodeIncludesItsLine() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "Процедура А()", "\t// ++ уч", "\tНаш();", "КонецПроцедуры // -- уч");
        assertFalse(blocks.covers(1));
        assertFalse(blocks.covers(2));
        assertTrue(blocks.covers(3));
        assertTrue(blocks.covers(4));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void beginMarkerAfterCodeIncludesItsLine() throws Exception {
        ChangeBlocks blocks = parse(DEMO,
                "Процедура тестВыполнить(П1, П2) // ++ тест", "\tНаш();", "КонецПроцедуры // -- тест");
        assertTrue(blocks.covers(1));
        assertTrue(blocks.covers(2));
        assertTrue(blocks.covers(3));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markersAfterRegionAndPreprocessorDirectivesAreRecognized() throws Exception {
        ChangeBlocks blocks = parse(DEMO, "#Область тестОбработчики // ++ тест", "Процедура тестВыполнить()",
                "\tНаш();", "КонецПроцедуры", "#КонецОбласти // -- тест",
                "#Если Сервер Тогда // ++ тест", "\tСервер();", "#КонецЕсли // -- тест", "Чужой();");
        for (int line = 1; line <= 8; line++) {
            assertTrue(blocks.covers(line), "line " + line);
        }
        assertFalse(blocks.covers(9));
        assertEquals(2, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void markerInsideStringLiteralOnCodeLineIsIgnored() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "Текст = \"// ++ уч\";", "\tНаш();", "Текст2 = \"// ++ уч\"; // -- уч");
        assertTrue(blocks.isEmpty());
        assertEquals(1, blocks.getWarnings().size());
        assertTrue(blocks.getWarnings().get(0).endsWith("end without begin"), blocks.getWarnings().get(0));
    }

    @Test
    void commentOnlyMarkerLinesStayOutsideBlock() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "А(); // ++", "Б();", "// --", "В();");
        assertTrue(blocks.covers(1));
        assertTrue(blocks.covers(2));
        assertFalse(blocks.covers(3));
        assertFalse(blocks.covers(4));
    }

    @Test
    void inlineBeginOnProcedureLineClosesAtMethodEnd() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "Процедура А() // ++", "\tНаш();", "КонецПроцедуры", "Процедура Б()", "\tЧужой();", "КонецПроцедуры");
        ChangeBlocks.Block block = blocks.bySource().values().iterator().next().get(0);
        assertEquals("method", block.getBoundary());
        assertEquals(3, block.getEndLine());
        assertTrue(blocks.covers(1));
        assertTrue(blocks.covers(2));
        assertTrue(blocks.covers(3));
        assertFalse(blocks.covers(5));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void inlineBeginOnRegionLineClosesAtRegionEnd() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "#Область тестХ // ++", "А();", "#КонецОбласти", "Б();");
        assertEquals("region", blocks.bySource().values().iterator().next().get(0).getBoundary());
        assertTrue(blocks.covers(1));
        assertTrue(blocks.covers(2));
        assertTrue(blocks.covers(3));
        assertFalse(blocks.covers(4));
    }

    @Test
    void customUnanchoredMarkersDoNotRescanEveryUrlSuffix() throws Exception {
        String source = "Адрес = \"" + "http://example/".repeat(30_000) + "\";";
        assertTimeout(Duration.ofSeconds(5), () -> {
            ChangeBlocks blocks = parse("{'changeMarkers':{'begin':'BEGIN','end':'END'}}",
                    source, "// prefix BEGIN suffix", "Шаг();", "// prefix END suffix");
            assertTrue(blocks.covers(3));
            assertFalse(blocks.covers(1));
        });
    }

    @Test
    void tokensAreNotRequestedWithoutMarkerLikeComments() throws Exception {
        Supplier<List<Token>> unusedTokens = () -> {
            throw new AssertionError("tokens must not be requested without marker-like comments");
        };
        ChangeBlocks blocks = parseWithTokens(DEFAULT, unusedTokens, "Call(); // обычный комментарий", "// ------", "Call2();");
        assertTrue(blocks.isEmpty());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void tokensAreRequestedOnceForSeveralMarkers() throws Exception {
        String[] lines = {"А(); // ++ уч", "Б();", "В(); // -- уч", "// {{DEMO", "Г();", "// }}DEMO"};
        AtomicInteger requests = new AtomicInteger();
        BSLTokenizer tokenizer = new BSLTokenizer(String.join("\n", lines));
        ChangeBlocks blocks = parseWithTokens(DEFAULT, () -> {
            requests.incrementAndGet();
            return tokenizer.getTokens();
        }, lines);
        assertEquals(1, requests.get());
        assertEquals(2, blocks.bySource().values().iterator().next().size());
    }

    @Test
    void regionEndMarkerClosesItsRegionWithAnUnclosedFunctionMarkerInside() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Область Внешняя",
                "#Область Доработки // ++ team",
                "Процедура А()", "\tПервыйВызов();", "КонецПроцедуры",
                "Функция Б() // ++ team", "\tВозврат 1;", "КонецФункции",
                "#КонецОбласти // -- team", "Процедура В()", "\tТиповойВызов();", "КонецПроцедуры",
                "#КонецОбласти");

        assertTrue(blocks.covers(4));
        assertTrue(blocks.covers(7));
        assertFalse(blocks.covers(11));
        List<ChangeBlocks.Block> regionBlocks = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(1, regionBlocks.size());
        assertEquals(2, regionBlocks.get(0).getBeginLine());
        assertEquals(9, regionBlocks.get(0).getEndLine());
        assertEquals(List.of("Module.bsl:6 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void innerEndMarkerDoesNotCloseAnExplicitlyMarkedRegion() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region Marked // ++ team", "Procedure A()",
                "\t// -- team", "\tCall();", "EndProcedure", "#EndRegion // -- team", "Other();");

        assertTrue(blocks.covers(4));
        assertFalse(blocks.covers(7));
        assertEquals(List.of("Module.bsl:3 → team.json → changeMarkers[0]: end without begin"), blocks.getWarnings());
    }

    @Test
    void regionDirectivesPreserveTwoAlreadyClosedBlocks() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region Mixed // ++ team", "TeamFirst();", "// -- team",
                "Vendor();", "// ++ team", "TeamSecond();", "#EndRegion // -- team");

        assertTrue(blocks.covers(2));
        assertFalse(blocks.covers(4));
        assertTrue(blocks.covers(6));
        assertEquals(2, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void identicalPatternsAlternateOnRegionDirectives() throws Exception {
        ChangeBlocks blocks = parse(TOGGLE, "// TEAM", "Before();", "#Region Mixed // TEAM",
                "Vendor();", "#EndRegion // TEAM", "After();", "// TEAM");

        assertTrue(blocks.covers(2));
        assertFalse(blocks.covers(4));
        assertTrue(blocks.covers(6));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void identicalPatternsLeaveTheLastRegionMarkerUnpaired() throws Exception {
        ChangeBlocks blocks = parse(TOGGLE, "// TEAM", "Before();", "#Region Mixed // TEAM", "Vendor();",
                "#EndRegion // TEAM", "After();");

        assertTrue(blocks.covers(2));
        assertFalse(blocks.covers(4));
        assertFalse(blocks.covers(6));
        assertEquals(List.of("Module.bsl:5 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void repairingRegionKeepsAnAlreadyClosedBlockOutsideIt() throws Exception {
        String config = "{'changeMarkers':{'begin':'^// (?:[+][+]|TEAM)$','end':'^// (?:--|TEAM)$'}}";
        ChangeBlocks blocks = parse(config, "#Region Marked // ++", "// TEAM", "#EndRegion // --",
                "// TEAM", "TeamOutside();", "// --");

        assertTrue(blocks.covers(5));
        assertEquals(2, blocks.bySource().get("team.json → changeMarkers[0]").size());
        assertEquals(List.of("Module.bsl:2 → team.json → changeMarkers[0]: end without begin"), blocks.getWarnings());
    }

    @Test
    void repairingInnerRegionClosesTheDetachedOuterBoundary() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region Outer // ++ team", "#Region Inner // ++ team",
                "// -- team", "#EndRegion // -- team", "// ++ team", "Team();", "#EndRegion // -- team");

        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(2, matched.size());
        assertEquals(2, matched.get(0).getBeginLine());
        assertEquals(4, matched.get(0).getEndLine());
        assertEquals(1, matched.get(1).getBeginLine());
        assertEquals(7, matched.get(1).getEndLine());
        assertEquals(List.of("Module.bsl:3 → team.json → changeMarkers[0]: end without begin",
                "Module.bsl:5 → team.json → changeMarkers[0]: block is not closed, not counted"), blocks.getWarnings());
    }

    @Test
    void regionEndKeepsAnOrdinaryBlockStartingBeforeTheRegion() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "// ++ team", "TeamOutside();", "#Region R // ++ team",
                "First();", "// -- team", "Second();", "#EndRegion // -- team");

        assertTrue(blocks.covers(2));
        assertTrue(blocks.covers(4));
        assertTrue(blocks.covers(6));
        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(2, matched.size());
        assertEquals(1, matched.get(1).getBeginLine());
        assertEquals(7, matched.get(1).getEndLine());
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void repairingOneRegionKeepsAnOrdinaryBlockEndingAfterIt() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region R // ++ team", "// ++ team", "// ++ team",
                "#EndRegion // -- team", "TeamAfter();", "// -- team");

        assertTrue(blocks.covers(5));
        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(2, matched.size());
        assertEquals(2, matched.get(1).getBeginLine());
        assertEquals(6, matched.get(1).getEndLine());
        assertEquals(List.of("Module.bsl:3 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void repairingOneRegionDoesNotLeaveACrossingPairToItsMarkedNeighbor() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region First // ++ team", "// ++ team", "// ++ team",
                "#EndRegion // -- team", "Vendor();", "#Region Second // ++ team", "// -- team", "Team();",
                "#EndRegion // -- team");

        assertFalse(blocks.covers(5));
        assertTrue(blocks.covers(8));
        assertEquals(List.of("Module.bsl:7 → team.json → changeMarkers[0]: end without begin",
                "Module.bsl:2 → team.json → changeMarkers[0]: block is not closed, not counted",
                "Module.bsl:3 → team.json → changeMarkers[0]: block is not closed, not counted"), blocks.getWarnings());
    }

    @Test
    void detachingACrossingPairPreservesClosedFragmentsInTheNeighboringRegion() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region First // ++ team", "// ++ team", "// ++ team",
                "#EndRegion // -- team", "VendorGap();", "#Region Second // ++ team", "TeamFirst();",
                "// -- team", "// -- team", "VendorInside();", "// ++ team", "TeamSecond();", "#EndRegion // -- team");

        assertFalse(blocks.covers(10));
        assertFalse(blocks.covers(5));
        assertTrue(blocks.covers(7));
        assertTrue(blocks.covers(12));
        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertEquals(List.of(1, 6, 11), matched.stream().map(ChangeBlocks.Block::getBeginLine).collect(Collectors.toList()));
        assertEquals(List.of(4, 8, 13), matched.stream().map(ChangeBlocks.Block::getEndLine).collect(Collectors.toList()));
        assertEquals(List.of("Module.bsl:9 → team.json → changeMarkers[0]: end without begin",
                "Module.bsl:2 → team.json → changeMarkers[0]: block is not closed, not counted",
                "Module.bsl:3 → team.json → changeMarkers[0]: block is not closed, not counted"), blocks.getWarnings());
    }

    @Test
    void enclosingBlockKeepsItsEndWithAnUnclosedMethodBeforeTheRegion() throws Exception {
        String[] module = {
                "// ++ team", "Процедура Подготовить() // ++ team", "\tНашВызов();", "КонецПроцедуры",
                "#Область Доработки // ++ team",
                "Функция Расчет(Параметр) // ++ team", "\tВозврат Параметр;", "КонецФункции",
                "#КонецОбласти // -- team",
                "Процедура Записать()", "\tЗавершить();", "КонецПроцедуры", "// -- team",
                "Процедура Типовая()", "\tЧужойВызов();", "КонецПроцедуры"};

        ChangeBlocks withoutAuto = parse(TEAM, module);
        assertTrue(withoutAuto.covers(3));
        assertFalse(withoutAuto.covers(15));
        assertEquals(List.of("Module.bsl:2 → team.json → changeMarkers[0]: block is not closed, not counted",
                "Module.bsl:6 → team.json → changeMarkers[0]: block is not closed, not counted"),
                withoutAuto.getWarnings());

        ChangeBlocks withAuto = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}", module);
        List<ChangeBlocks.Block> matched = withAuto.bySource().get("team.json → changeMarkers[0]");
        assertTrue(matched.stream().anyMatch(block -> !block.isAutomaticallyClosed()
                && block.getBeginLine() == 1 && block.getEndLine() == 13));
        List<ChangeBlocks.Block> automatic = matched.stream().filter(ChangeBlocks.Block::isAutomaticallyClosed)
                .collect(Collectors.toList());
        assertEquals(List.of(2, 6), automatic.stream().map(ChangeBlocks.Block::getBeginLine).collect(Collectors.toList()));
        assertEquals(List.of(4, 8), automatic.stream().map(ChangeBlocks.Block::getEndLine).collect(Collectors.toList()));
        assertTrue(automatic.stream().allMatch(block -> "method".equals(block.getBoundary())));
        assertFalse(withAuto.covers(15));
        assertTrue(withAuto.getWarnings().isEmpty());
    }

    @Test
    void nestedEnclosingBlocksKeepTheirEndsWithAnEarlierMarkedMethod() throws Exception {
        ChangeBlocks blocks = parse(DEFAULT, "// ++ A", "Procedure Outer()", "OuterCall();", "EndProcedure",
                "// ++ B", "Procedure Earlier() // ++ M1", "EarlierCall();", "EndProcedure",
                "#Region Changes // ++ R", "Function Calculation() // ++ M2", "Return 1;", "EndFunction",
                "#EndRegion // -- R", "// -- B", "Procedure Finish()", "FinishCall();", "EndProcedure",
                "// -- A", "Procedure Vendor()", "VendorCall();", "EndProcedure");

        assertEquals(List.of("9–13", "5–14", "1–18"),
                blocks.bySource().get("team.json → changeMarkers[0]").stream()
                        .map(block -> block.getBeginLine() + "–" + block.getEndLine()).collect(Collectors.toList()));
        assertEquals(List.of("Module.bsl:6 → team.json → changeMarkers[0]: block is not closed, not counted",
                "Module.bsl:10 → team.json → changeMarkers[0]: block is not closed, not counted"),
                blocks.getWarnings());
    }

    @Test
    void restoringAnIndependentBlockKeepsEarlierPairsAndCoverage() throws Exception {
        String[] module = {
                "//++", "Procedure BeforeEarlier()", "BeforeCall();", "EndProcedure",
                "Procedure Earlier() //++", "EarlierCall();", "EndProcedure",
                "#Region First //++", "//++", "#EndRegion //--", "#Region Second //++", "//--",
                "#EndRegion //--", "//--", "Procedure Untouched()", "GapCall();", "EndProcedure",
                "//++", "#Region Changes //++", "Function Calculation() //++", "Return 1;", "EndFunction",
                "#EndRegion //--", "//--"};
        int prefixEnd = 17;
        for (String config : List.of(DEFAULT, "{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}")) {
            ChangeBlocks prefix = parse(config, Arrays.copyOf(module, prefixEnd));
            ChangeBlocks withTail = parse(config, module);
            List<String> earlierPairs = withTail.bySource().get("team.json → changeMarkers[0]").stream()
                    .filter(block -> !block.isAutomaticallyClosed() && block.getEndLine() <= prefixEnd)
                    .map(block -> block.getBeginLine() + "–" + block.getEndLine()).collect(Collectors.toList());

            assertEquals(List.of("8–10", "11–13", "5–14"), earlierPairs);
            for (int line = 1; line <= prefixEnd; line++) {
                assertEquals(prefix.covers(line), withTail.covers(line), "line " + line + " in " + config);
            }
        }
    }

    @Test
    void completedRegionOpeningDoesNotCaptureALaterEnclosingEnd() throws Exception {
        for (String opening : List.of("#Region Outer // ++ team", "#Область Внешняя // ++ team")) {
            String[] module = {
                    opening, "Procedure Earlier() // ++ team", "EarlierCall();", "EndProcedure", "#EndRegion",
                    "Procedure Between()", "VendorBetween();", "EndProcedure",
                    "#Region Changes // ++ team", "Function Calculation() // ++ team", "Return 1;", "EndFunction",
                    "#EndRegion // -- team", "Procedure Finish()", "FinishCall();", "EndProcedure", "// -- team",
                    "Procedure Vendor()", "VendorCall();", "EndProcedure"};
            for (int mode = 0; mode < 3; mode++) {
                boolean auto = mode == 2;
                String config = mode == 0 ? TEAM
                        : "{'changeMarkers':{},'unclosedBlocks':{'enabled':" + auto + "}}";
                ChangeBlocks blocks = parse(config, module);
                List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
                assertEquals(List.of("10–13", "9–17"), matched.stream()
                        .filter(block -> !block.isAutomaticallyClosed())
                        .map(block -> block.getBeginLine() + "–" + block.getEndLine()).collect(Collectors.toList()));
                assertFalse(blocks.covers(7), opening + config);
                assertFalse(blocks.covers(8), opening + config);
                assertEquals(auto ? List.of("1–5/region", "2–4/method") : List.of(), matched.stream()
                        .filter(ChangeBlocks.Block::isAutomaticallyClosed)
                        .map(block -> block.getBeginLine() + "–" + block.getEndLine() + "/" + block.getBoundary())
                        .collect(Collectors.toList()));
                assertEquals(auto ? List.of() : List.of(
                        "Module.bsl:1 → team.json → changeMarkers[0]: block is not closed, not counted",
                        "Module.bsl:2 → team.json → changeMarkers[0]: block is not closed, not counted"),
                        blocks.getWarnings());
            }
        }
    }

    @Test
    void completedRegionOpeningDoesNotCaptureTheOuterEndOfANestedRepair() throws Exception {
        String[] module = {
                "#Region Outer // ++ A", "Procedure Initial()", "InitialCall();", "EndProcedure", "#EndRegion",
                "Procedure Between()", "VendorBetween();", "EndProcedure", "// ++ B",
                "Procedure Earlier() // ++ M1", "EarlierCall();", "EndProcedure", "#Region Changes // ++ R",
                "Function Calculation() // ++ M2", "Return 1;", "EndFunction", "#EndRegion // -- R", "// -- B",
                "Procedure Finish()", "FinishCall();", "EndProcedure", "// -- A",
                "Procedure Vendor()", "VendorCall();", "EndProcedure"};
        for (boolean auto : List.of(false, true)) {
            ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':" + auto + "}}", module);
            List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
            assertEquals(List.of("13–17", "9–18", "10–22"), matched.stream()
                    .filter(block -> !block.isAutomaticallyClosed())
                    .map(block -> block.getBeginLine() + "–" + block.getEndLine()).collect(Collectors.toList()));
            assertFalse(blocks.covers(7));
            assertFalse(blocks.covers(8));
            assertEquals(auto ? List.of("1–5/region", "14–16/method") : List.of(), matched.stream()
                    .filter(ChangeBlocks.Block::isAutomaticallyClosed)
                    .map(block -> block.getBeginLine() + "–" + block.getEndLine() + "/" + block.getBoundary())
                    .collect(Collectors.toList()));
            assertEquals(auto ? List.of() : List.of(
                    "Module.bsl:1 → team.json → changeMarkers[0]: block is not closed, not counted",
                    "Module.bsl:14 → team.json → changeMarkers[0]: block is not closed, not counted"),
                    blocks.getWarnings());
        }
    }

    @Test
    void enclosingBlockOnARegionOpeningKeepsItsExplicitEnd() throws Exception {
        for (String opening : List.of("#Region Outer // ++ team", "#Область Внешняя // ++ team")) {
            String[] module = {
                    opening, "Procedure Earlier() // ++ team", "EarlierCall();", "EndProcedure",
                    "#Region Changes // ++ team", "Function Calculation() // ++ team", "Return 1;", "EndFunction",
                    "#EndRegion // -- team", "Procedure Finish()", "FinishCall();", "EndProcedure", "// -- team",
                    "Procedure Vendor()", "VendorCall();", "EndProcedure", "#EndRegion"};
            ChangeBlocks withoutAuto = parse(TEAM, module);
            assertTrue(withoutAuto.covers(3), opening);
            assertFalse(withoutAuto.covers(15), opening);
            assertEquals(List.of("Module.bsl:2 → team.json → changeMarkers[0]: block is not closed, not counted",
                    "Module.bsl:6 → team.json → changeMarkers[0]: block is not closed, not counted"),
                    withoutAuto.getWarnings());

            ChangeBlocks withAuto = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}", module);
            List<ChangeBlocks.Block> matched = withAuto.bySource().get("team.json → changeMarkers[0]");
            assertTrue(matched.stream().anyMatch(block -> !block.isAutomaticallyClosed()
                    && block.getBeginLine() == 1 && block.getEndLine() == 13), opening);
            assertFalse(withAuto.covers(15), opening);
            assertTrue(withAuto.getWarnings().isEmpty(), opening);
            List<ChangeBlocks.Block> automatic = matched.stream().filter(ChangeBlocks.Block::isAutomaticallyClosed)
                    .collect(Collectors.toList());
            assertEquals(List.of(2, 6), automatic.stream().map(ChangeBlocks.Block::getBeginLine).collect(Collectors.toList()));
            assertEquals(List.of(4, 8), automatic.stream().map(ChangeBlocks.Block::getEndLine).collect(Collectors.toList()));
        }
    }

    @Test
    void detachedMarkersInNestedNeighboringRegionsDoNotCreateANewCrossingPair() throws Exception {
        String[] module = {
                "#Region First //++", "//--", "//++", "#Region FirstInner //++", "#Region FirstNested //++",
                "//--", "#EndRegion //--", "#EndRegion //--", "//++", "#EndRegion //--", "Vendor();",
                "#Region Second //++", "//--", "#Region SecondInner //++", "#Region SecondNested //++",
                "//++", "#EndRegion //--", "#EndRegion //--", "//--", "//++", "#EndRegion //--"};
        for (String config : List.of(DEFAULT, "{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}")) {
            ChangeBlocks blocks = parse(config, module);
            assertFalse(blocks.covers(11), config);
            assertTrue(blocks.covers(5), config);
            assertTrue(blocks.covers(15), config);
        }
    }

    @Test
    void restoredEnclosingBlocksCloseInNestedOrder() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "// ++ team", "Процедура ВнешняяДоработка()",
                "\tПодготовить();", "КонецПроцедуры", "// ++ team",
                "#Область Первая // ++ team", "Функция ПервыйРасчет() // ++ team", "\tВозврат 1;",
                "КонецФункции", "#КонецОбласти // -- team",
                "#Область Вторая // ++ team", "Функция ВторойРасчет() // ++ team", "\tВозврат 2;",
                "КонецФункции", "#КонецОбласти // -- team", "// -- team",
                "Процедура Завершение()", "\tЗавершить();", "КонецПроцедуры", "// -- team");

        List<String> enclosing = blocks.bySource().get("team.json → changeMarkers[0]").stream()
                .filter(block -> block.getBeginLine() < 6)
                .map(block -> block.getBeginLine() + "–" + block.getEndLine())
                .collect(Collectors.toList());
        assertEquals(List.of("5–16", "1–20"), enclosing);
    }

    @Test
    void crossingPairIsPreservedInsideAnExplicitlyCoveredParentRegion() throws Exception {
        ChangeBlocks blocks = parse(TEAM, "#Region Parent // ++ team", "#Region First // ++ team",
                "// -- team", "// ++ team", "// ++ team", "#EndRegion // -- team", "Gap();",
                "#Region Second // ++ team", "// -- team", "// -- team", "// ++ team",
                "#EndRegion // -- team", "#EndRegion // -- team");

        assertTrue(blocks.covers(7));
        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertTrue(matched.stream().anyMatch(block -> block.getBeginLine() == 4 && block.getEndLine() == 10));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    @Test
    void crossingPairIsPreservedInsideARestoredEnclosingBlock() throws Exception {
        ChangeBlocks blocks = parse("{'changeMarkers':{},'unclosedBlocks':{'enabled':true}}",
                "// ++ team", "#Область Внешняя // ++ team", "#Область Внутренняя // ++ team",
                "Функция Расчет() // ++ team", "\tВозврат 1;", "КонецФункции",
                "#КонецОбласти // -- team", "#КонецОбласти // -- team",
                "#Область Первая // ++ team", "// -- team", "// ++ team", "// ++ team", "#КонецОбласти // -- team",
                "Процедура МеждуОбластями()", "\tНашКод();", "КонецПроцедуры",
                "#Область Вторая // ++ team", "// -- team", "// -- team", "// ++ team", "#КонецОбласти // -- team",
                "// -- team");

        assertTrue(blocks.covers(15));
        List<ChangeBlocks.Block> matched = blocks.bySource().get("team.json → changeMarkers[0]");
        assertTrue(matched.stream().anyMatch(block -> block.getBeginLine() == 1 && block.getEndLine() == 22));
        assertTrue(matched.stream().anyMatch(block -> block.getBeginLine() == 11 && block.getEndLine() == 19));
        assertEquals(List.of(4), matched.stream().filter(ChangeBlocks.Block::isAutomaticallyClosed)
                .map(ChangeBlocks.Block::getBeginLine).collect(Collectors.toList()));
        assertTrue(blocks.getWarnings().isEmpty());
    }

    private ChangeBlocks parse(String json, String... lines) throws IOException {
        BSLTokenizer tokenizer = new BSLTokenizer(String.join("\n", lines));
        return parseWith(json, tokenizer::getTokens, tokenizer::getAst, lines);
    }

    private ChangeBlocks parseWithAst(String json, Supplier<? extends ParseTree> ast, String... lines)
            throws IOException {
        BSLTokenizer tokenizer = new BSLTokenizer(String.join("\n", lines));
        return parseWith(json, tokenizer::getTokens, ast, lines);
    }

    private ChangeBlocks parseWithTokens(String json, Supplier<List<Token>> tokens, String... lines)
            throws IOException {
        BSLTokenizer tokenizer = new BSLTokenizer(String.join("\n", lines));
        return parseWith(json, tokens, tokenizer::getAst, lines);
    }

    private ChangeBlocks parseWith(String json, Supplier<List<Token>> tokens, Supplier<? extends ParseTree> ast,
                                   String... lines) throws IOException {
        Path file = tempDir.resolve("team.json");
        Files.writeString(file, json.replace('\'', '"'));
        List<ExclusionRules.ChangeMarker> markers =
                ExclusionRules.load(file.toFile(), tempDir, null, new ExclusionReport()).getChangeMarkers();
        return ChangeBlocks.parse(lines, markers, "Module.bsl", tokens, ast);
    }
}
