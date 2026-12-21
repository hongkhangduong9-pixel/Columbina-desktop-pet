package com.example.desktoppet

import com.example.desktoppet.engine.EatConfig
import com.example.desktoppet.engine.EatCounter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EatCounterTest {

    @Test
    fun eatCounter_triggersAfterCountdownAndDefersOnWall() {
        val cfg = EatConfig(
            afterSeqMin = 2,
            afterSeqMax = 2,
            repeatMin = 1,
            repeatMax = 4,
            msPerRepeat = 4000,
            onlyOnFloor = true
        )
        val counter = EatCounter(cfg, Random(1))
        assertEquals(2, counter.remainingSequences)
        assertFalse(counter.shouldEatNow(onFloor = true))

        counter.onAutonomousSequenceFinished(3500L)
        assertEquals(1, counter.remainingSequences)
        assertFalse(counter.shouldEatNow(onFloor = true))

        counter.onAutonomousSequenceFinished(5000L)
        assertEquals(0, counter.remainingSequences)
        assertFalse("Đang trên tường/trần phải hoãn ăn", counter.shouldEatNow(onFloor = false))
        assertTrue("Về sàn phải cho phép ăn", counter.shouldEatNow(onFloor = true))
    }

    @Test
    fun eatCounter_repeatCountMatchesFormulaClamped() {
        val cfg = EatConfig(
            afterSeqMin = 1,
            afterSeqMax = 4,
            repeatMin = 1,
            repeatMax = 4,
            msPerRepeat = 4000,
            onlyOnFloor = true
        )
        val counter = EatCounter(cfg, Random(7))

        counter.onAutonomousSequenceFinished(1000L)
        assertEquals(1, counter.computeRepeatCount())

        counter.onAutonomousSequenceFinished(4001L)
        assertEquals(2, counter.computeRepeatCount())

        counter.onAutonomousSequenceFinished(12000L)
        assertEquals(3, counter.computeRepeatCount())

        counter.onAutonomousSequenceFinished(99000L)
        assertEquals(4, counter.computeRepeatCount())
    }
}
