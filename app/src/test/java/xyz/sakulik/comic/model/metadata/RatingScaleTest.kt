package xyz.sakulik.comic.model.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RatingScaleTest {

    @Test
    fun `ComicVine 的 5 分制换算到 100 分制`() {
        assertEquals(80f, RatingScale.fromFivePoint(4.0)!!)
        assertEquals(100f, RatingScale.fromFivePoint(5.0)!!)
    }

    @Test
    fun `Bangumi 的 10 分制换算到 100 分制`() {
        assertEquals(75f, RatingScale.fromTenPoint(7.5)!!)
        assertEquals(100f, RatingScale.fromTenPoint(10.0)!!)
    }

    @Test
    fun `零分表示没有评分而不是最低分`() {
        assertNull(RatingScale.fromFivePoint(0.0))
        assertNull(RatingScale.fromTenPoint(0.0))
        assertNull(RatingScale.fromFivePoint(null))
    }

    @Test
    fun `超出上限的评分被夹住`() {
        assertEquals(100f, RatingScale.fromFivePoint(9.9)!!)
    }

    @Test
    fun `写回 ComicInfo 时换算回 5 分制`() {
        assertEquals("5", RatingScale.toFivePoint(100f))
        assertEquals("4", RatingScale.toFivePoint(80f))
        assertEquals("2.5", RatingScale.toFivePoint(50f))
        assertEquals("3.33", RatingScale.toFivePoint(66.6f))
    }

    @Test
    fun `没有评分时不写 CommunityRating`() {
        assertNull(RatingScale.toFivePoint(null))
    }

    @Test
    fun `解析再写出的往返保持量级`() {
        // 0–5 的 XML 值读进来是 0–100，写回去还是 0–5 的同一个值
        val internal = RatingScale.fromFivePoint(4.5)!!
        assertEquals("4.5", RatingScale.toFivePoint(internal))
    }
}
