package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The microphone rule (docs/SECURITY_PRIVACY.md): sound is not written, sent, logged or kept. */
class BreathCaptureRuleTest {
    private val main = File("src/main/java/kz/lifeops/phone")

    /** The code without its comments, which name what is forbidden. */
    private fun code(file: File) = file.readText().replace(Regex("""/\*[\s\S]*?\*/"""), "").replace(Regex("""//.*"""), "")

    private val forbidden = Regex(
        """java\.io|java\.nio|java\.net|okio|okhttp|Stream\b|Writer\b|\bFile|openFile|cacheDir|filesDir|MediaRecorder\(|MediaMuxer|MediaCodec|""" +
            """Socket|HttpURL|\bURL\b|ServerClient|TelegramApi|Log\.|println|System\.out|\bStore\b|SQLite|ContentValues|\bSettings\b|SharedPreferences|\bprefs\b|Intent\b"""
    )

    @Test fun captureWritesAndSendsNothing() {
        listOf("BreathCapture.kt", "BreathDetector.kt").forEach { name ->
            assertEquals(name, emptyList<String>(), forbidden.findAll(code(File(main, name))).map { it.value }.toList())
        }
    }

    /** The pattern does find such code where there is some. */
    @Test fun thePatternIsNotEmpty() {
        listOf("ServerClient.kt", "TelegramApi.kt", "Settings.kt", "Store.kt").forEach { assertTrue(it, forbidden.containsMatchIn(code(File(main, it)))) }
    }

    @Test fun onlyTheCaptureReadsTheMicrophone() {
        val readers = main.listFiles { file -> file.extension == "kt" }!!
            .filter { Regex("""AudioRecord\b|MediaRecorder\b|SpeechRecognizer""").containsMatchIn(code(it)) }.map { it.name }
        assertEquals(listOf("BreathCapture.kt"), readers)
        // What leaves it is a loudness number, not samples.
        val capture = code(File(main, "BreathCapture.kt"))
        assertTrue(capture.contains("fun start(onLevel: (Float) -> Unit, onFailed: () -> Unit)"))
        val users = main.listFiles { file -> file.extension == "kt" }!!.filter { "BreathCapture(" in code(it) }.map { it.name }
        assertEquals(listOf("TrainingTab.kt"), users)
    }
}
