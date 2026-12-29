package kz.lifeops.phone

import kotlin.math.log10
import kotlin.math.max

/** Loudness of one short frame of sound, in decibels below full scale: 0 is the loudest there is. */
object Loudness {
    const val FRAME_MILLIS = 50
    /** Digital silence, and the floor of the scale. */
    const val SILENCE = -90f

    fun of(samples: ShortArray): Float {
        if (samples.isEmpty()) return SILENCE
        val power = samples.sumOf { it.toDouble() * it } / samples.size / (32768.0 * 32768.0)
        return if (power <= 0.0) SILENCE else max(SILENCE, (10 * log10(power)).toFloat())
    }
}

/** What makes a rise in loudness one exhale, in frames of [Loudness.FRAME_MILLIS]. */
data class BreathRules(
    /** Loud frames an exhale has at least: a knock or a tap has fewer. */
    val minLoud: Int = 200 / Loudness.FRAME_MILLIS,
    /** The longest an exhale lasts: a fan or music goes on for longer. */
    val maxLong: Int = 4_000 / Loudness.FRAME_MILLIS,
    /** Quiet frames that end a rise; a shorter dip belongs to it. */
    val quietGap: Int = 250 / Loudness.FRAME_MILLIS,
    /** From the start of one exhale to the start of the next; a closer rise is the same repetition. */
    val minApart: Int = 1_000 / Loudness.FRAME_MILLIS,
)

/**
 * Counts exhales in a loudness envelope, one value per frame (spec, "Counting
 * repetitions by exhale"). It keeps a few counters and no sound. An exhale is
 * counted once its quiet gap has passed, so noise that never stops is none.
 */
class BreathDetector(private val threshold: Float, private val rules: BreathRules = BreathRules()) {
    var count = 0
        private set
    /** The loudest frame of the exhale counted last. */
    var lastPeak = Loudness.SILENCE
        private set

    private var at = 0
    private var start = 0
    private var loud = 0
    private var quiet = 0
    private var peak = Loudness.SILENCE
    private var lastStart: Int? = null

    /** Takes the next frame; true when it completed an exhale. */
    fun push(level: Float): Boolean {
        val now = at++
        if (level > threshold) {
            if (loud == 0) {
                start = now
                peak = level
            }
            loud++
            quiet = 0
            peak = max(peak, level)
            return false
        }
        if (loud == 0 || ++quiet < rules.quietGap) return false
        val exhale = loud >= rules.minLoud && now - quiet + 1 - start <= rules.maxLong
        loud = 0
        quiet = 0
        if (!exhale || lastStart?.let { start - it < rules.minApart } == true) return false
        lastStart = start
        lastPeak = peak
        count++
        return true
    }

    companion object {
        /** The peaks of the exhales in a whole envelope, in order. */
        fun peaks(envelope: List<Float>, threshold: Float, rules: BreathRules = BreathRules()): List<Float> {
            val detector = BreathDetector(threshold, rules)
            return envelope.mapNotNull { level -> if (detector.push(level)) detector.lastPeak else null }
        }

        fun count(envelope: List<Float>, threshold: Float, rules: BreathRules = BreathRules()): Int = peaks(envelope, threshold, rules).size
    }
}

sealed interface Calibration {
    data class Done(val threshold: Float) : Calibration
    /** Another number of exhales than [BreathCalibration.EXHALES] was heard. */
    data class Heard(val exhales: Int) : Calibration
    /** The exhales hardly stand out from the room. */
    object TooQuiet : Calibration
}

/** Sets the threshold halfway between the room's noise and the quietest of three exhales. */
object BreathCalibration {
    const val EXHALES = 3
    /** Decibels the quietest exhale must stand above the noise. */
    private const val MIN_RISE = 10f
    /** Where between the noise and the loudest frame the exhales are looked for, best guess first. */
    private val GUESSES = listOf(0.5f, 0.4f, 0.6f, 0.3f, 0.7f)

    fun of(envelope: List<Float>, rules: BreathRules = BreathRules()): Calibration {
        // The first frames of a microphone are often digital silence; they say nothing about the room.
        val heard = envelope.filter { it > Loudness.SILENCE }
        if (heard.isEmpty()) return Calibration.TooQuiet
        val noise = heard.sorted()[heard.size / 4]
        val top = heard.max()
        if (top - noise < MIN_RISE) return Calibration.TooQuiet
        // «Готово» may be pressed right after the third exhale.
        val whole = envelope + List(rules.quietGap) { noise }
        val peaks = GUESSES.map { BreathDetector.peaks(whole, noise + (top - noise) * it, rules) }
        val three = peaks.firstOrNull { it.size == EXHALES } ?: return Calibration.Heard(peaks.first().size)
        val rise = three.min() - noise
        return if (rise < MIN_RISE) Calibration.TooQuiet else Calibration.Done(noise + rise / 2)
    }
}
