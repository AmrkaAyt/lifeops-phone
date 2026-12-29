package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** Synthetic envelopes only: a value per 50 ms frame, in decibels. */
class BreathDetectorTest {
    private val quiet = -60f
    private val threshold = -40f

    private fun level(value: Float, millis: Int) = List(millis / Loudness.FRAME_MILLIS) { value }
    private fun exhale(millis: Int = 600, peak: Float = -20f) = level(peak, millis)
    private fun set(n: Int, apart: Int = 2_000, peak: Float = -20f) =
        level(quiet, 1_000) + List(n) { exhale(peak = peak) + level(quiet, apart - 600) }.flatten()

    private fun count(envelope: List<Float>) = BreathDetector.count(envelope, threshold)

    @Test fun cleanPeaksAreCountedOneByOne() {
        listOf(0, 1, 8, 12, 20).forEach { assertEquals(it, count(set(it))) }
        assertEquals(12, count(set(12, apart = 1_000)))
    }

    @Test fun aDoublePeakIsOneExhale() {
        // A dip shorter than the quiet gap.
        assertEquals(1, count(exhale(300) + level(quiet, 100) + exhale(300) + level(quiet, 1_000)))
        // A gap long enough, but the second rise starts within the minimum distance.
        assertEquals(1, count(exhale(300) + level(quiet, 400) + exhale(300) + level(quiet, 1_000)))
        // The merged rise does not swallow the next repetition.
        assertEquals(2, count(exhale(300) + level(quiet, 400) + exhale(300) + level(quiet, 1_000) + exhale() + level(quiet, 1_000)))
    }

    @Test fun steadyNoiseIsNoExhale() {
        assertEquals(0, count(level(-30f, 30_000)))
        assertEquals(0, count(level(quiet, 1_000) + level(-30f, 30_000) + level(quiet, 1_000)))
        // Counting goes on after it.
        assertEquals(3, count(level(-30f, 30_000) + set(3)))
    }

    @Test fun aShortKnockIsIgnored() {
        assertEquals(0, count(level(quiet, 500) + level(-5f, 150) + level(quiet, 1_000)))
        assertEquals(1, count(level(quiet, 500) + level(-20f, 200) + level(quiet, 1_000)))
        // A knock between two exhales neither counts nor hides the next one.
        assertEquals(2, count(exhale() + level(quiet, 500) + level(-5f, 100) + level(quiet, 500) + exhale() + level(quiet, 500)))
    }

    @Test fun anExhaleCountsOnlyAfterItsQuietGap() {
        val detector = BreathDetector(threshold)
        (exhale() + level(quiet, 200)).forEach { detector.push(it) }
        assertEquals(0, detector.count)
        assertTrue(detector.push(quiet))
        assertEquals(1, detector.count)
        assertEquals(-20f, detector.lastPeak)
    }

    @Test fun loudnessIsInDecibelsBelowFullScale() {
        assertEquals(Loudness.SILENCE, Loudness.of(ShortArray(800)))
        assertEquals(Loudness.SILENCE, Loudness.of(ShortArray(0)))
        assertEquals(0f, Loudness.of(ShortArray(800) { Short.MIN_VALUE }), 0.01f)
        val sine = ShortArray(800) { (3276.8 * sin(2 * PI * it / 40)).toInt().toShort() }
        assertEquals(-23f, Loudness.of(sine), 0.1f)
    }

    // --- calibration -----------------------------------------------------------------

    private fun calibrate(envelope: List<Float>) = BreathCalibration.of(envelope)

    @Test fun threeExhalesSetTheThresholdBetweenNoiseAndTheQuietest() {
        val envelope = level(quiet, 2_000) + listOf(-20f, -30f, -25f).flatMap { exhale(peak = it) + level(quiet, 1_500) }
        val done = calibrate(envelope) as Calibration.Done
        assertEquals(-45f, done.threshold, 0.01f)
        assertEquals(10, BreathDetector.count(set(10, peak = -32f), done.threshold))
    }

    @Test fun calibrationTakesOneLoudExhaleAndAnEarlyPress() {
        // The first much louder than the others; «Готово» right after the third.
        val envelope = List(4) { Loudness.SILENCE } + level(quiet, 2_000) + exhale(peak = -10f) + level(quiet, 1_500) +
            exhale(peak = -38f) + level(quiet, 1_500) + exhale(peak = -38f)
        assertEquals(-49f, (calibrate(envelope) as Calibration.Done).threshold, 0.01f)
    }

    @Test fun calibrationRefusesWhatItCanNotUse() {
        assertEquals(Calibration.Heard(2), calibrate(set(2)))
        assertEquals(Calibration.Heard(5), calibrate(set(5)))
        assertEquals(Calibration.TooQuiet, calibrate(set(3, peak = -54f)))
        assertEquals(Calibration.TooQuiet, calibrate(level(Loudness.SILENCE, 5_000)))
        assertEquals(Calibration.TooQuiet, calibrate(emptyList()))
    }
}
