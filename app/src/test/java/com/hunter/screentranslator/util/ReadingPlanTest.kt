package com.hunter.screentranslator.util

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReadingPlanTest {
    private fun row(s: String, y: Int, x: Int = 10, w: Int = 250) = RegionText(s, x, y, x + w, y + 24)
    private fun plan(rows: List<RegionText>, chat: Boolean = false, context: Boolean = true) =
        ReadingPlan.create(rows, 400, rows.map { 20 }, emptySet(), emptySet(), chat, true, context, "en|zh")

    @Test fun paragraphUsesBothNeighborsAndSeparatesDuplicateMeanings() = runBlocking {
        val cache = mutableMapOf<String, String>()
        val requests = mutableListOf<String>()
        suspend fun render(first: String, answer: String): List<String> {
            val values = mutableListOf<String>()
            val p = plan(listOf(row(first, 0), row("Bank", 26)))
            p.render(listOf(0, 1), cache, { _, text ->
                requests.add(text)
                Result.success("上文\n$answer")
            }) { _, value -> values.add(value) }
            return values
        }
        assertEquals("银行", render("Money", "银行").last())
        assertEquals("河岸", render("River", "河岸").last())
        assertEquals("银行", render("Money", "错").last())
        assertEquals(listOf("Money\nBank", "River\nBank"), requests)
    }

    @Test fun repeatedChatTurnsKeepTheirOwnPositions() = runBlocking {
        val rows = listOf(row("Right", 0), row("Right", 30, 138))
        val p = plan(rows, chat = true)
        val painted = mutableMapOf<Int, String>()
        p.render(listOf(0, 1), mutableMapOf(), { role, text ->
            assertEquals(ReadingRole.MESSAGE, role)
            assertEquals("Right\nRight", text)
            Result.success("右边\n对")
        }) { i, value -> painted[i] = value }
        assertEquals(mapOf(0 to "右边", 1 to "对"), painted)
        assertNotEquals(p.keys[0], p.keys[1])
    }

    @Test fun mergedRepliesAreRetriedWithoutAssigningWrongLines() = runBlocking {
        val p = plan(listOf(row("First", 0), row("Next", 28)))
        val painted = mutableListOf<String>()
        p.render(listOf(0, 1), mutableMapOf(), { _, text ->
            Result.success(when (text) { "First" -> "第一"; "Next" -> "下一步"; else -> "合并后的文本" })
        }) { _, s -> painted.add(s) }
        assertEquals(listOf("第一", "下一步"), painted)
    }

    @Test fun layoutAndContextControlsAreIndependent() {
        val rows = listOf(row("Chapter", 0), row("Text", 30), row("Save", 60))
        val p = ReadingPlan.create(rows, 400, listOf(32, 20, 20), setOf(rows.last()), emptySet(),
            false, true, true, "scope")
        assertEquals(listOf(ReadingRole.HEADING, ReadingRole.BODY, ReadingRole.BUTTON), p.roles)
        assertTrue(p.keys[0].contains("Chapter\nText"))
        assertFalse(p.keys.last().contains("Text"))
        assertFalse(plan(rows, context = false).keys.first().contains("Text"))
        val off = ReadingPlan.create(rows, 400, listOf(32, 20, 20), emptySet(), emptySet(),
            false, false, false, "scope")
        assertTrue(off.roles.all { it == ReadingRole.NORMAL })
    }

    @Test fun refreshingOneRowUsesItsContextButOnlyPaintsThatRow() = runBlocking {
        val p = plan(listOf(row("Monday", 0), row("Morning", 28), row("Evening", 56), row("Other", 180)))
        val calls = mutableListOf<String>()
        val paints = mutableMapOf<Int, String>()
        p.render(listOf(1), mutableMapOf(), { _, s ->
            calls.add(s)
            Result.success("周一\n早晨\n晚上")
        }) { i, s -> paints[i] = s }
        assertEquals(listOf("Monday\nMorning\nEvening"), calls)
        assertEquals(mapOf(1 to "早晨"), paints)
    }

    @Test fun visualChatDoesNotCombineParallelColumns() {
        val chat = plan(listOf(row("Hi", 0, 10, 110), row("Hello", 32, 275, 110), row("Ok", 64, 10, 110)))
        assertTrue(chat.roles.all { it == ReadingRole.MESSAGE })
        val controls = plan(listOf(row("Buy", 0, 10, 110), row("Sell", 0, 275, 110)))
        assertTrue(controls.roles.all { it == ReadingRole.BUTTON })
    }

    @Test fun columnsGapsAndLongPagesHaveBoundedContext() {
        val p = plan(listOf(row("A", 0, 0, 150), row("B", 30, 205, 150), row("C", 160)))
        assertTrue(p.keys.none { it.contains('\n') })
        val many = plan((0..15).map { row("row$it", it * 28) })
        assertEquals(8, many.keys.first().lines().size)
        val long = plan(listOf(row("A".repeat(500), 0), row("B".repeat(400), 26)))
        assertTrue(long.keys.none { it.contains('\n') })
    }
}
