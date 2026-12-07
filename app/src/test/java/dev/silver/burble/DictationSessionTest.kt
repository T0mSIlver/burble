package dev.silver.burble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
class DictationSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Passes PCM through as its "Ogg" and ends each stream with a marker byte. */
    private class PassThrough : AudioEncoder {
        override fun encode(pcm: ByteArray) = pcm
        override fun flush() = byteArrayOf(-1)
    }

    /** One server session; [answer] decides its result when the audio ends. */
    private inner class Fake(val onDone: (Result<String>) -> Unit) : Recognizer {
        val bytes = ByteArrayOutputStream()
        override fun start() {}
        override fun feed(chunk: ByteArray) = bytes.write(chunk)
        override fun finish() = onDone(answer(sessions.indexOf(this), bytes.toByteArray()))
        override fun cancel() {}
    }

    private val sessions = ArrayList<Fake>()
    private var answer: (Int, ByteArray) -> Result<String> = { i, _ -> Result.success("part$i") }
    private val results = ArrayList<Result<String>>()

    private fun session(limits: DictationSession.Limits = DictationSession.Limits(), silenceMs: Long = 0) =
        DictationSession(
            dir = tmp.newFolder(),
            newRecognizer = { done -> Fake(done).also { sessions.add(it) } },
            onResult = { results.add(it) },
            silenceMs = silenceMs,
            newEncoder = ::PassThrough,
            limits = limits,
        )

    private var counter = 0

    /** 100 ms of PCM, near -6 dBFS or under -60; loud buffers differ from one another. */
    private fun pcm(loud: Boolean = true): ByteArray {
        counter++
        return ByteArray(3200) { i ->
            when {
                i % 2 == 1 -> if (loud) 0x40 else 0
                loud -> (counter + i / 2).toByte()
                else -> (i / 2 % 8).toByte()
            }
        }
    }

    @Test fun longDictationChainsWithoutLosingAudio() {
        val s = session(DictationSession.Limits(switchFromMs = 1000, switchByMs = 2000))
        val fed = ByteArrayOutputStream()
        s.begin(0)
        for (t in 0 until 70) pcm().also { fed.write(it); s.audio(it, t * 100L) }
        s.endAudio()

        assertEquals(4, sessions.size) // 0–2 s, 2–4 s, 4–6 s, 6–7 s
        assertEquals(listOf(Result.success("part0 part1 part2 part3")), results)
        val sent = sessions.map { it.bytes.toByteArray() }
        sent.forEach { assertEquals(-1, it.last().toInt()) }
        assertArrayEquals(fed.toByteArray(), sent.fold(ByteArray(0)) { a, b -> a + b.copyOf(b.size - 1) })
    }

    @Test fun switchesAtTheFirstQuietBufferInTheWindow() {
        val s = session(DictationSession.Limits(switchFromMs = 1000, switchByMs = 2000))
        s.begin(0)
        for (t in 0 until 30) s.audio(pcm(loud = t != 13), t * 100L)
        s.endAudio()
        // 13 * 3200 bytes of audio, plus the end marker.
        assertEquals(13 * 3200 + 1, sessions[0].bytes.size())
    }

    @Test fun retrySendsTheSameBytes() {
        val s = session()
        // The first session drops while recording; it and the automatic resend fail.
        answer = { i, _ -> if (i < 2) Result.failure(java.io.IOException("offline")) else Result.success("hello") }
        s.begin(0)
        for (t in 0 until 10) {
            s.audio(pcm(), t * 100L)
            if (t == 3) sessions[0].onDone(Result.failure(java.io.IOException("offline")))
        }
        s.endAudio()

        assertTrue(results.single().isFailure)
        assertTrue(s.retry())
        assertEquals(Result.success("hello"), results.last())
        assertEquals(3, sessions.size)
        assertArrayEquals(sessions[1].bytes.toByteArray(), sessions[2].bytes.toByteArray())
        assertEquals(10 * 3200 + 1, sessions[2].bytes.size())
        assertFalse(s.retry())
    }

    @Test fun retryResendsOnlyTheFailedSegment() {
        val s = session(DictationSession.Limits(switchFromMs = 1000, switchByMs = 1000))
        var failSecond = true
        answer = { i, _ -> if (i == 1 && failSecond) Result.failure(S3Exception(14, "unavailable")) else Result.success("part$i") }
        s.begin(0)
        for (t in 0 until 15) s.audio(pcm(), t * 100L)
        s.endAudio()
        assertTrue(results.single().isFailure)

        failSecond = false
        assertTrue(s.retry())
        assertEquals(3, sessions.size)
        assertArrayEquals(sessions[1].bytes.toByteArray(), sessions[2].bytes.toByteArray())
        assertEquals(Result.success("part0 part2"), results.last())
    }

    @Test fun aRefusedPartIsSentAgainThenKeptForRetry() {
        val s = session(DictationSession.Limits(switchFromMs = 1000, switchByMs = 1000))
        val refusal = "I'm just a language model and can't help with that."
        // Sessions 0 and 1 are the two parts; 2 resends part 0, 3 resends part 1.
        var refuseSecond = true
        answer = { i, _ ->
            when {
                i == 0 || (i == 1 && refuseSecond) || (i == 3 && refuseSecond) -> Result.success(refusal)
                else -> Result.success("part$i")
            }
        }
        s.begin(0)
        for (t in 0 until 15) s.audio(pcm(), t * 100L)
        s.endAudio()

        // Part 0 transcribes on its resend; part 1 refuses twice and fails with its audio kept.
        assertTrue(results.single().exceptionOrNull() is Refused)
        assertEquals(4, sessions.size)
        assertArrayEquals(sessions[1].bytes.toByteArray(), sessions[3].bytes.toByteArray())

        refuseSecond = false
        assertTrue(s.retry())
        assertEquals(Result.success("part2 part4"), results.last())
    }

    @Test fun aRefusalWhileRecordingSendsTheWholePartOnceItEnds() {
        val s = session()
        answer = { _, _ -> Result.success("hello") }
        s.begin(0)
        for (t in 0 until 10) {
            s.audio(pcm(), t * 100L)
            if (t == 3) sessions[0].onDone(Result.success("I'm just a language model and can't help with that."))
        }
        s.endAudio()

        assertEquals(listOf(Result.success("hello")), results)
        assertEquals(2, sessions.size)
        assertEquals(10 * 3200 + 1, sessions[1].bytes.size())
    }

    @Test fun refusalsAreOnlyShortCannedAnswers() {
        assertTrue(isRefusal("I'm just a language model and can't help with that."))
        assertTrue(isRefusal("I’m only an AI, so I can’t help with that."))
        assertFalse(isRefusal("Ask the agent to try a smaller language model for the tests."))
        assertTrue(isRefusal("I'm a text-based AI and can't assist with that."))
        assertFalse(isRefusal("We should build a text-based AI for customer support."))
        assertFalse(isRefusal("Tell it it's just a language model and to keep going."))
        assertFalse(isRefusal("I'm just a language model and can't help with that. ".repeat(10)))
    }

    @Test fun aStoppedProcessLeavesAudioThatSendsAgain() {
        val dir = tmp.newFolder()
        val first = DictationSession(dir, newRecognizer = { done -> Fake(done).also { sessions.add(it) } }, onResult = { results.add(it) },
            silenceMs = 0, newEncoder = ::PassThrough, limits = DictationSession.Limits(switchFromMs = 1000, switchByMs = 1000))
        first.begin(0)
        for (t in 0 until 15) first.audio(pcm(), t * 100L)
        // The process dies here, before the audio ends: no result, the files stay.
        val recorded = sessions.map { it.bytes.toByteArray() }
        sessions.clear()

        val again = DictationSession.recover(dir, newRecognizer = { done -> Fake(done).also { sessions.add(it) } }, onResult = { results.add(it) })!!
        assertTrue(results.isEmpty())
        assertTrue(again.retry())
        assertEquals(2, sessions.size)
        recorded.zip(sessions).forEach { (live, resent) -> assertArrayEquals(live, resent.bytes.toByteArray()) }
        assertEquals(listOf(Result.success("part0 part1")), results)
    }

    @Test fun nothingToRecoverFromAnEmptyFolder() {
        assertEquals(null, DictationSession.recover(tmp.newFolder(), newRecognizer = { done -> Fake(done) }, onResult = {}))
    }

    @Test fun stopsAfterSilence() {
        val s = session(silenceMs = 30_000)
        s.begin(0)
        assertTrue(s.audio(pcm(), 0))
        assertTrue(s.audio(pcm(loud = false), 29_900))
        assertFalse(s.audio(pcm(loud = false), 30_000))
    }

    /**
     * 64 ms of noise at [dbfs]: speech near -52 dBFS is under QUIET, as on a phone whose
     * microphone records quieter than a Pixel's, but stands above a room near -62.
     */
    private val random = java.util.Random(1)
    private fun noise(dbfs: Double): ByteArray {
        val amp = 32768 * Math.pow(10.0, dbfs / 20)
        val out = ByteArray(2048)
        for (i in 0 until 1024) {
            val v = (random.nextGaussian() * amp).toInt().coerceIn(-32768, 32767)
            out[2 * i] = v.toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    /** 1 s of speech at [speechDb], then 0.5 s of the room, as the recording thread feeds them. */
    private fun dictate(s: DictationSession, untilMs: Int, speechDb: Double): Int? {
        for (t in 0 until untilMs step 64) {
            val buf = noise(if (t % 1500 < 1000) speechDb else -62.0)
            s.hear(buf.copyOfRange(0, 1024), 1024)
            s.hear(buf.copyOfRange(1024, 2048), 1024)
            if (!s.audio(buf, t.toLong())) return t
        }
        return null
    }

    @Test fun quietSpeechTheWaveShowsKeepsListening() {
        val s = session(silenceMs = 30_000)
        s.begin(0)
        assertEquals(null, dictate(s, 45_000, speechDb = -52.0))
    }

    @Test fun clicksInAQuietRoomStillStop() {
        val s = session(silenceMs = 30_000)
        s.begin(0)
        // A room near -70 dBFS, and every 10.24 s a 32 ms click near -55: under QUIET, over the room.
        var stopped: Int? = null
        for (t in 0 until 45_000 step 64) {
            val buf = noise(-70.0)
            if (t % 10_240 == 0) noise(-55.0).copyInto(buf, 0, 0, 1024)
            s.hear(buf.copyOfRange(0, 1024), 1024)
            s.hear(buf.copyOfRange(1024, 2048), 1024)
            if (!s.audio(buf, t.toLong())) { stopped = t; break }
        }
        assertEquals(30_016, stopped)
    }

    @Test fun aQuietRoomStillStops() {
        val s = session(silenceMs = 30_000)
        s.begin(0)
        assertEquals(30_016, dictate(s, 45_000, speechDb = -62.0))
    }

    @Test fun joinsWithSpacesWhereTheLanguageUsesThem() {
        assertEquals("Hello there. And then", joinTexts(listOf("Hello there.", "And then")))
        assertEquals("one, two", joinTexts(listOf("one", ", two")))
        assertEquals("line\nnext", joinTexts(listOf("line\n", "next")))
        assertEquals("a b", joinTexts(listOf("a", "", " ", "b")))
        assertEquals("今日は晴れ。明日は雨", joinTexts(listOf("今日は晴れ。", "明日は雨")))
    }
}
