package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class DialogueIntelligenceTest {
    @Test fun returningCharacterKeepsOneExampleAndTheLatestTurn() {
        val memory = GameMemory()
        memory.accept("Ray: Hello", "雷：你好", 100, emptyList())
        memory.accept("May: Go", "梅：走吧", 1200, emptyList())
        memory.accept("Jane: Where?", "简：去哪？", 2000, emptyList())
        assertEquals(listOf("Ray: Hello", "Jane: Where?"),
            memory.history("Ray: Home", 2200).map { it.first })
        assertEquals(listOf("May: Go", "Jane: Where?"),
            memory.history("Ray: Hello\nBye", 2300).map { it.first })
        assertEquals(listOf("May: Go", "Jane: Where?"),
            memory.history("Ray: Home", 60100).map { it.first })
        memory.clear()
        assertTrue(memory.history("Ray: Home", 60200).isEmpty())
    }

    @Test fun labelsAndSkillsOnlyChangeInTheirOwnSlots() {
        val memory = GameMemory()
        memory.accept("Ray: Use [Fire]", "雷：使用【烈焰】", 10, emptyList())
        assertEquals("雷：瑞，火焰和【烈焰】", memory.accept(
            "Ray: Ray, Fire and [Fire]", "瑞：瑞，火焰和【火焰】", 20, emptyList()))
        assertEquals("雷：使用【火球术】", memory.accept(
            "Ray: Use [Fire]", "瑞：使用【火】", 30, listOf(Glossary.Entry("Fire", "火球术"))))
        assertEquals("雷：火焰", memory.accept("Ray: Fire", "瑞：火焰", 40, emptyList()))
    }

    @Test fun candidatesRejectAmbiguousAlignmentsAndKeepHandwrittenTerms() {
        val pairs = listOf("Ray: Hi" to "雷：你好", "Ray: Bye" to "瑞：再见",
            "May: Go" to "梅：走", "See 《Vale》" to "抵达《谷地》",
            "Use [Ice] and [Fire]" to "使用【火】和【冰】", "HP: 12" to "生命：12",
            "Time: 12" to "时间：12", "Attack [X=Y]" to "攻击【额外】")
        val suggestions = DialogueTerms.suggestions(pairs, listOf(Glossary.Entry("may", "小梅")))
        assertEquals(listOf(Glossary.Entry("Vale", "谷地")), suggestions.map { it.entry })
        assertTrue(DialogueTerms.align("Ray: hi\nNext", "雷：你好").isEmpty())
    }

    @Test fun majorityDoesNotOverrideExistingTermsOrIncludeOrdinaryQuotes() {
        val items = listOf("Ray: hi" to "雷：你好", "Ray: go" to "雷：走", "Ray: no" to "瑞：不",
            "「帰ろう」" to "「回家吧」")
        val suggestion = DialogueTerms.suggestions(items, emptyList()).single()
        assertEquals("雷", suggestion.entry.target)
        assertEquals(2, suggestion.count)
    }

    @Test fun screensAreClassifiedConservatively() {
        assertFalse(GameScene.CHOICES.usesDialogue)
        assertFalse(GameScene.STATS.usesDialogue)
        assertTrue(GameScene.DIALOGUE.usesDialogue)
        assertTrue(DialogueTerms.align("[A] Select", "【甲】选择").isEmpty())
        assertEquals(GameScene.CHOICES, GameScene.detect("[A] Start\n[B] Back"))
        assertEquals(GameScene.CHOICES, GameScene.detect("はい\nいいえ"))
        assertEquals(GameScene.STATS, GameScene.detect("HP: 200\nATK +50"))
        assertEquals(GameScene.STATS, GameScene.detect("Fire damage +15%"))
        assertEquals(GameScene.DIALOGUE, GameScene.detect("Ray: HP +20"))
        assertEquals(GameScene.DIALOGUE, GameScene.detect("「行こう」"))
        assertEquals(GameScene.STORY, GameScene.detect("The river was silent. ".repeat(4)))
        assertEquals(GameScene.GENERAL, GameScene.detect("Under the moon"))
    }

    @Test fun narrationRequiresBothDialogueAndAttribution() {
        fun role(text: String, context: Boolean = true) = ReadingPlan.create(
            listOf(RegionText(text, 0, 0, 340, 80)), 400, listOf(20), emptySet(), emptySet(),
            false, true, context, "en|zh"
        ).roles.single()
        val prose = "“We should leave before dark,” she whispered as the last boat left."
        assertEquals(ReadingRole.STORY, role(prose))
        assertEquals(ReadingRole.BODY, role(prose, false))
        assertEquals(ReadingRole.BODY, role("Press “Start” to open the home screen and see the settings."))
    }
}
