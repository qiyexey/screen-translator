package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class ComicRegressionTest {
    @Test fun darkReaderBarsDoNotChangePageCoordinates() {
        val w = 320
        val h = 720
        val gray = 0xff282828.toInt()
        val pixels = IntArray(w*h) { if(it/w in 130 until 590) -1 else gray }
        for (x in 250..280) for (y in 44..54) pixels[y*w+x] = -1
        assertEquals(ComicPanel.Box(0,130,320,590), ComicPanel.content(w,h,pixels))
        assertEquals(ComicPanel.Box(0,0,w,h),ComicPanel.content(w,h,IntArray(w*h){-1}))
    }

    @Test fun adjacentWhitePocketsHaveSeparateVerticalColumns() {
        val w = 260
        val h = 360
        val pixels = IntArray(w*h){-16777216}
        for (left in listOf(80, 132)) {
            for (x in left until left+50) for (y in 60..168) pixels[y*w+x]=-1
            for (x in listOf(left+12,left+29)) for (y in 76..145 step 16) {
                for(dx in 0..10) for(dy in 0..11) pixels[(y+dy)*w+x+dx]=-16777216
            }
        }
        val regions = ComicPanel.detect(w,h,pixels,ComicPanel.Box(0,0,w,h))
        assertEquals(2,regions.size)
        assertTrue(regions.all { it.columns.size==2 && it.columns.first().l>it.columns.last().l })
        val cells = ComicPanel.cells(regions.first().columns.first(),pixels,w,16f)
        assertEquals(5,cells.size)
        assertTrue(cells.zipWithNext().all { (a,b)->a.b==b.t })
    }

    @Test fun preserveActualAmountEvenWhenSecondaryPassDropsADigit() {
        assertEquals("3万8千円", ComicProof.balloon("3万8千円",listOf("3万千円","3万千円"),5))
        assertEquals("行ってね", ComicProof.balloon("行ってね",listOf("行つてね","行つてね"),4))
    }

    @Test fun isolatedFinalDigitNeedsStrongPunctuationEvidence() {
        assertEquals("映画?", ComicProof.balloon("映画2.", List(3) { "映画?" }, 4))
        assertEquals("映画2.", ComicProof.balloon("映画2.", List(2) { "映画?" }, 4))
        assertEquals("映画12.", ComicProof.balloon("映画12.", List(4) { "映画?" }, 5))
        assertEquals("山本さん", ComicProof.balloon("山本さん", List(3) { "山本きん" }, 4))
        assertEquals("山本きん", ComicProof.balloon("山本きん", List(3) { "山本きん" }, 4))
    }

    @Test fun faintCompressionBridgeDoesNotAttachTextToTheOutline() {
        val width = 21
        val pixels = IntArray(width * width) { -1 }
        for (y in 0 until width) pixels[y * width + 14] = -16777216
        for (y in 6..13) for (x in 7..12) pixels[y * width + x] = -16777216
        pixels[10 * width + 13] = 0xffdadada.toInt()
        val patch = ComicInk.erase(pixels, width, listOf(RegionText("", 7, 6, 13, 14)), 12, -1)
        assertEquals(-1, patch[10 * width + 11])
        assertEquals(0, patch[10 * width + 14])
    }

    @Test fun JapanesePageKeepsPureKanjiCaptionsInTranslation() {
        val lines = listOf("どうした？", "そうです", "林太郎", "大学院卒")
        assertEquals("ja", ComicProof.pageSource(lines, "auto", "zh"))
        assertEquals("zh", ComicProof.pageSource(lines, "zh", "zh"))
        assertEquals("auto", ComicProof.pageSource(listOf("本文", "氏名"), "auto", "zh"))
        assertEquals("auto", ComicProof.pageSource(lines, "auto", "en"))
    }

    @Test fun cjkWrapCleansRecognitionSpacingWithoutJoiningWordsInOtherScripts() {
        assertEquals("本来就是……", ComicBreaks.clean("本 来就是..."))
        assertEquals("See you...", ComicBreaks.clean("See you..."))
        assertEquals("20岁", ComicProof.choose("", listOf("20岁","20岁","0岁"), 2))
        assertEquals("", ComicProof.choose("", listOf("20岁","0岁"), 2))
        assertEquals("あのね……", ComicProof.choose("あのれ....", listOf("あのね::","あのね…"), 5))
    }

    @Test fun verticalProofRequiresCorroborationAndPreservesUncertainNumbers() {
        fun pick(base: String, vararg reads: String) = ComicProof.choose(base, reads.toList(), 5)
        assertEquals("あと12時間", pick("あと1時間", "あと12時間", "あと12時間", "あと1時問"))
        assertEquals("あと1時間", pick("あと1時間", "あと12時間", "あと13時間"))
        assertEquals("あと12時間", pick("あと12時間", "あと2時間", "あと2時間"))
        assertEquals("あと1時間", pick("あと1時間", "あと2時間", "あと2時間"))
        assertEquals("わたしの本", pick("わたの本", "わたしの本", "わたしの本"))
        assertEquals("さっきから", pick("さっきから", "さつきから", "さつきから"))
        assertEquals("二日目", pick("二日目", "ニ日目", "ニ日目"))
        assertEquals("", pick("", "ABCDE", "ABCDE"))
    }

    @Test fun verticalCellsCutAtGapsRatherThanThroughCharacters() {
        val ink = IntArray(120) { if (it % 24 in 2..21) 11 else 0 }
        val cuts = requireNotNull(ComicProof.cuts(ink, 23))
        assertEquals(6, cuts.size)
        assertEquals(0, cuts.first())
        assertEquals(120, cuts.last())
        assertTrue(cuts.drop(1).dropLast(1).all { ink[it] == 0 && ink[it - 1] == 0 })
        assertNull(ComicProof.cuts(IntArray(120) { 10 }, 23))
        assertNull(ComicProof.cuts(IntArray(120), 23))
    }

    @Test fun shortDigitsShareOneUprightCellAndOtherScriptsKeepShaping() {
        assertEquals(listOf("第","23","话","！"), ComicBreaks.verticalTokens("第23话!"))
        assertNull(ComicBreaks.verticalTokens("2026年"))
        assertNull(ComicBreaks.verticalTokens("a1"))
        assertNull(ComicBreaks.verticalTokens("你好🙂"))
    }

    @Test fun keepDialogueButDropAdjacentRubyAndTexturedSoundEffects() {
        val base = RegionText("映画", 60, 20, 88, 85)
        val ruby = RegionText("えいが", 89, 18, 100, 84)
        val next = RegionText("へ行く", 23, 20, 53, 118)
        val sound = RegionText("ドンッ", 130, 90, 220, 150)
        val lines = listOf(base, ruby, next, sound)
        val grouped = ComicLayout.group(lines, 240, 180) { x, y ->
            if (x >= 130) (x * 53 + y * 13) % 255 else -1
        }
        assertEquals("映画へ行く", grouped.single().text)
        assertEquals(2, ComicLayout.group(lines, 240, 180) { _, _ -> -1 }.size)
        assertFalse(ComicLayout.ruby(ruby.copy(left = 150, right = 162), base))
    }

    @Test fun distinctQuotedSpeechRemainsSeparateEvenWhenPaperTouches() {
        val lines = listOf(RegionText("「先に行く」", 15, 5, 115, 25),
            RegionText("「待って」", 50, 33, 150, 53))
        assertEquals(lines, ComicLayout.group(lines, 165, 70) { _, _ -> -1 })
    }

    @Test fun printedDotsAndStrokesAreErasedButArtAndConnectedBorderSurvive() {
        val ink = IntArray(100 * 70) { -1 }
        for (y in 0..69) ink[100 * y + 12] = -16777216
        for (y in 20..39) for (x in 21..26) ink[100 * y + x] = -16777216
        ink[39 * 100 + 68] = -16777216
        ink[55 * 100 + 71] = -16777216
        val patch = ComicInk.erase(ink, 100, listOf(RegionText("", 15, 20, 65, 40)), 20, -1)
        assertEquals(-1, patch[2023])
        assertEquals(-1, patch[3968])
        assertEquals(0, patch[2012])
        assertEquals(0, patch[5571])
        assertEquals(0, patch[2000])
    }
}
