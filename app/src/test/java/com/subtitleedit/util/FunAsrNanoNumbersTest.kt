package com.subtitleedit.util

import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FunAsrNanoNumbersTest {
    private fun restore(original: String, ctc: String, second: String? = null): String {
        var calls = 0
        val result = FunAsrNanoNumbers.align(original, { ctc }, { calls++; second.orEmpty() }, { it })
        assertEquals(if (second == null) 0 else 1, calls)
        return result
    }

    @Test fun skipUnrelatedLanguagesAndTextWithoutArabicDigits() {
        for (lang in listOf(null, "自动检测", "auto", "日语", "中文", "ja", "zh")) {
            assertTrue(FunAsrNanoNumbers.supports(lang))
        }
        assertFalse(FunAsrNanoNumbers.supports("英语"))
        val input = "十、三、二、一、ゼロ。"
        assertEquals(input, FunAsrNanoNumbers.align(input, { error("greedy") }, { error("retry") }, { it }))
    }

    @Test fun preserveEverythingExceptArabicSlots() {
        assertEquals("二倍、 三倍！", restore("２倍、 3倍！", "昨天二倍和三倍"))
        assertEquals("十数えて。十数える", restore("10数えて。10数える", "十数えて十数える"))
        assertEquals("三つ。ゾワゾワ。", restore("3つ。ゾワゾワ。", "三つぞわぞわ"))
        assertEquals("一つ一つ", restore("1つ1つ", "一つ一つ"))
    }

    @Test fun honorificAndParticlesAreNotPartOfANumber() {
        assertEquals(
            "さあ、お人形さん三つ数えたら必ず行きなさい。",
            restore("さあ、お人形さん3つ数えたら必ず行きなさい。", "さあお人形さん三つ数えたら必ず行きなさい"),
        )
        assertEquals("一日に二回", restore("1日に2回", "一日に二回"))
        assertEquals("三二一", restore("321", "三二一"))
        assertEquals("さんにいち", restore("321", "さんにいち"))
        assertEquals("あと一ゼロ秒", restore("あと10秒", "あと一ゼロ秒"))
    }

    @Test fun preserveActualReadingsAndLeadingZeros() {
        assertEquals("一ゼロ", restore("10", "一ゼロ"))
        assertEquals("十", restore("10", "十"))
        assertEquals("百回", restore("100回", "百回"))
        assertEquals("十二", restore("12", "十二"))
        assertEquals("十九八 意識", restore("1098 意識", "十九八ち意識"))
        assertEquals("七六五四三二一零", restore("76543210", "七六五四三二一零"))
        assertEquals("〇〇二", restore("002", "〇〇二"))
        assertEquals("一万零三百二十一", restore("10321", "一万零三百二十一"))
        assertEquals("じゅう", restore("10", "じゅう"))
    }

    @Test fun secondaryReadingMustAgreeWithEitherSource() {
        assertEquals("十九八七六五四。", restore("1987654。", "十九八七六五四", "十九八七六五四"))
        assertEquals("三二一", restore("321", "三二", "三二一"))
        assertEquals("十目覚めましょう。", restore("10目覚めましょう。", "じゅ目覚めましょう", "十目覚めましょう"))
        assertEquals("321", restore("321", "三二", "三一"))
        assertEquals("1と2", restore("1と2", "一", "一"))
        assertEquals("10", restore("10", "", "一".repeat(30)))
        assertEquals("一と二と3", restore("1と2と3", "一と三と四", "九と二と五"))
    }

    @Test fun optionalFailureKeepsOriginalAndReusesNormalAlignment() {
        assertEquals("321", FunAsrNanoNumbers.align("321", { "三二" }, { error("retry") }, { it }))
        assertEquals("321", FunAsrNanoNumbers.align("321", { "三二一" }, { error("retry") }) {
            require(it == "321")
            it
        })
    }

    @Test(expected = CancellationException::class) fun cancellationIsNeverSwallowed() {
        FunAsrNanoNumbers.align("321", { "三二" }, { throw CancellationException() }, { it })
    }
}
