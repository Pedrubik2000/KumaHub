package kumahub.glossary

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ReadingTest {

    private fun lh(reading: String, n: Int) = Reading.pitch(reading, n)!!.high.joinToString(" ") { if (it) "H" else "L" }

    @Test
    fun `sumimasen with downstep 4 is low high high high low`() {
        lh("すみません", 4) shouldBe "L H H H L"
        Reading.pitch("すみません", 4)!!.drop shouldBe 3 // the line falls after せ
        Reading.pitch("すみません", 4)!!.name shouldBe "nakadaka"
    }

    @Test
    fun `heiban atamadaka odaka`() {
        lh("さくら", 0) shouldBe "L H H"
        Reading.pitch("さくら", 0)!!.drop shouldBe -1
        Reading.pitch("さくら", 0)!!.name shouldBe "heiban"
        lh("いのち", 1) shouldBe "H L L"
        Reading.pitch("いのち", 1)!!.name shouldBe "atamadaka"
        lh("はな", 2) shouldBe "L H"
        Reading.pitch("はな", 2)!!.name shouldBe "odaka"
        Reading.pitch("はな", 2)!!.drop shouldBe 1
    }

    @Test
    fun `small kana join the mora before and long vowels count`() {
        Reading.morae("きょう") shouldBe listOf("きょ", "う")
        Reading.morae("ざっし") shouldBe listOf("ざ", "っ", "し")
        Reading.morae("コーヒー") shouldBe listOf("コ", "ー", "ヒ", "ー")
        lh("きょう", 1) shouldBe "H L"
        Reading.pitch("", 1) shouldBe null
    }

    @Test
    fun `positions are distinct in dictionary order`() {
        Reading.positions(listOf(listOf(4), listOf(4, 0), listOf(3))) shouldBe listOf(4, 0, 3)
    }

    @Test
    fun `furigana goes over the kanji only`() {
        Reading.furigana("済みません", "すみません") shouldBe listOf("済" to "す", "みません" to "")
        Reading.furigana("食べる", "たべる") shouldBe listOf("食" to "た", "べる" to "")
        Reading.furigana("取り入れる", "とりいれる") shouldBe listOf("取" to "と", "り" to "", "入" to "い", "れる" to "")
        Reading.furigana("ありがとう", "ありがとう") shouldBe listOf("ありがとう" to "")
        Reading.furigana("日本語", "にほんご") shouldBe listOf("日本語" to "にほんご")
        Reading.furigana("お願い", "おねがい") shouldBe listOf("お" to "", "願" to "ねが", "い" to "")
    }

}
