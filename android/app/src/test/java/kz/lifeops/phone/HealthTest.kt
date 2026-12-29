package kz.lifeops.phone

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Health Connect on the phone (stage 6, ADR-0009 amended): what is read, kept and sent. */
class HealthTest {
    private val hour = StepsHours.HOUR
    private val t0 = 1_796_000_400_000L - 1_796_000_400_000L % hour // a whole hour
    private val now = t0 + 30 * 24 * hour

    private fun sleep(id: String, writer: String, start: Long, end: Long, modified: Long = end, device: String? = null) =
        HealthItem(HealthType.SLEEP, id, writer, device, start, end, null, modified, stages = listOf(SleepStage("deep", start, start + hour)))

    private fun steps(id: String, writer: String, start: Long, end: Long, count: Long) =
        HealthItem(HealthType.STEPS, id, writer, "phone", start, end, count.toDouble(), end)

    private class FakeSource : HealthSource {
        var granted: Set<HealthType> = setOf(HealthType.SLEEP, HealthType.STEPS, HealthType.WEIGHT)
        val history = mutableMapOf<HealthType, MutableList<HealthItem>>()
        val pending = ArrayDeque<HealthChanges>()
        var tokens = 0
        var reads = 0

        override suspend fun grantedTypes() = granted
        override suspend fun changesToken(types: Set<HealthType>) = "token-${++tokens}"
        override suspend fun read(type: HealthType, pageToken: String?): HealthPage {
            reads++
            val all = history[type].orEmpty()
            // Two items a page, to walk the pages.
            val from = pageToken?.toInt() ?: 0
            val next = (from + 2).takeIf { it < all.size }?.toString()
            return HealthPage(all.drop(from).take(2), next)
        }
        override suspend fun changes(token: String): HealthChanges = pending.removeFirstOrNull() ?: HealthChanges(emptyList(), emptyList(), token, false)
        override suspend fun steps(writer: String, fromMillis: Long, toMillis: Long) =
            history[HealthType.STEPS].orEmpty().filter { it.writer == writer && it.startMillis < toMillis && (it.endMillis ?: it.startMillis) > fromMillis }
    }

    private class MemoryHealth : HealthState, CollectedLog {
        var token: String? = null
        val stepRecords = mutableMapOf<String, HealthItem>()
        val stepHours = mutableMapOf<Pair<String, Long>, Long>()
        val records = linkedMapOf<String, CollectedRecord>()

        override fun healthToken() = token
        override fun setHealthToken(value: String?) { token = value }
        override fun stepRecord(hcId: String) = stepRecords[hcId]
        override fun putStepRecords(items: List<HealthItem>) = items.forEach { stepRecords[it.hcId] = it }
        override fun removeStepRecord(hcId: String) { stepRecords.remove(hcId) }
        override fun stepHour(writer: String, hourMillis: Long) = stepHours[writer to hourMillis]
        override fun putStepHour(writer: String, hourMillis: Long, steps: Long) { stepHours[writer to hourMillis] = steps }
        override fun pruneStepRecords(beforeMillis: Long) { stepRecords.values.removeIf { (it.endMillis ?: it.startMillis) < beforeMillis } }
        override fun collect(record: CollectedRecord): Boolean = records.putIfAbsent(record.id, record) == null

        fun payloads(kind: String) = records.values.filter { it.kind == kind }.map { JSONObject(it.payload) }
        fun stepsSent() = payloads(HealthWire.RECORD).filter { it.getString("type") == "steps_hour" }
    }

    private val zone = java.time.ZoneOffset.UTC
    private val body = MemoryTrainingStore()
    private fun sync(source: FakeSource, state: MemoryHealth) = HealthSync(source, state, state, WeightIntake(body, { zone }) { now }) { now }

    private fun weight(id: String, at: String, kg: Double, modified: String = at) = HealthItem(
        HealthType.WEIGHT, id, "com.example.scale", "scale", millis(at), null, kg, millis(modified),
    )

    private fun millis(at: String) = java.time.Instant.parse("${at}:00Z").toEpochMilli()

    /** The live weights as "value moment", in the order they were taken. */
    private fun weights() = body.measurementRows.values.filter { !it.deleted }.sortedBy { it.measuredAtMillis }.map { "${it.value} ${it.moment.wire}" }

    @Test fun theFirstRunReadsAllHistoryThenOnlyChanges() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.SLEEP] = mutableListOf(
            sleep("s1", "com.ringconn.app", t0, t0 + 7 * hour, device = "ring"),
            sleep("s2", "com.sec.android.app.shealth", t0, t0 + 8 * hour),
            sleep("s3", "com.sec.android.app.shealth", t0 + 24 * hour, t0 + 31 * hour),
        )
        val state = MemoryHealth()

        val first = sync(source, state).run()

        assertTrue(first.full)
        assertEquals(3, first.records)
        val sent = state.payloads(HealthWire.RECORD)
        assertEquals(listOf("com.ringconn.app", "com.sec.android.app.shealth", "com.sec.android.app.shealth"), sent.map { it.getString("writer") })
        assertEquals("ring", sent[0].getString("device"))
        assertEquals("deep", sent[0].getJSONArray("stages").getJSONObject(0).getString("stage"))
        assertTrue(state.token!!.endsWith(";token-1"))

        // Next time: only the changes, and an unchanged version is not sent again.
        source.pending += HealthChanges(listOf(sleep("s1", "com.ringconn.app", t0, t0 + 7 * hour, device = "ring")), emptyList(), "token-2", false)
        val readsBefore = source.reads
        val second = sync(source, state).run()

        assertFalse(second.full)
        assertEquals(0, second.records)
        assertEquals(readsBefore, source.reads)
        assertTrue(state.token!!.endsWith(";token-2"))
    }

    @Test fun anEditedRecordIsSentAsANewVersionAndADeletionIsKept() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.SLEEP] = mutableListOf(sleep("s1", "com.ouraring.oura", t0, t0 + 7 * hour))
        val state = MemoryHealth()
        sync(source, state).run()

        source.pending += HealthChanges(listOf(sleep("s1", "com.ouraring.oura", t0, t0 + 6 * hour, modified = t0 + 9 * hour)), listOf("s9"), "token-2", true)
        source.pending += HealthChanges(emptyList(), listOf("s1"), "token-3", false)
        val run = sync(source, state).run()

        assertEquals(1, run.records)
        assertEquals(2, run.deletions)
        assertEquals(listOf("s9", "s1"), state.payloads(HealthWire.DELETION).map { it.getString("hc_id") })
        assertEquals(2, state.payloads(HealthWire.RECORD).count { it.getString("hc_id") == "s1" })
        assertTrue(state.token!!.endsWith(";token-3"))
    }

    @Test fun anExpiredTokenOrNewlyAllowedTypesReadEverythingAgain() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.SLEEP] = mutableListOf(sleep("s1", "com.ouraring.oura", t0, t0 + 7 * hour))
        val state = MemoryHealth()
        sync(source, state).run()

        source.pending += HealthChanges(emptyList(), emptyList(), "x", false, expired = true)
        assertTrue(sync(source, state).run().full)

        source.granted = source.granted + HealthType.EXERCISE
        assertTrue(sync(source, state).run().full)
        // Nothing new was written, so nothing new is sent.
        assertEquals(1, state.payloads(HealthWire.RECORD).size)
    }

    @Test fun nothingAllowedReadsNothing() = runBlocking {
        val source = FakeSource()
        source.granted = emptySet()
        val state = MemoryHealth()
        val run = sync(source, state).run()
        assertEquals(0, run.records)
        assertNull(state.token)
        assertEquals(0, source.reads)
    }

    // --- a weight becomes a body measurement ---------------------------------

    @Test fun aWeightRecordIsOneMeasurementHoweverOftenItIsRead() = runBlocking {
        val source = FakeSource()
        val item = weight("w1", "2026-11-25T07:10", 77.5)
        source.history[HealthType.WEIGHT] = mutableListOf(item)
        val state = MemoryHealth()
        sync(source, state).run()

        val row = body.measurementRows.values.single()
        assertEquals(listOf("com.example.scale", "w1"), listOf(row.source, row.sourceKey))
        assertEquals(listOf(77.5, MeasureKind.WEIGHT, MeasureMoment.MORNING, item.startMillis), listOf(row.value, row.kind, row.moment, row.measuredAtMillis))
        assertNull(row.workoutId)

        // As a change, and as the whole history: nothing is added or touched.
        source.pending += HealthChanges(listOf(item), emptyList(), "token-2", false)
        sync(source, state).run()
        sync(source, state).restart()
        assertTrue(sync(source, state).run().full)
        assertEquals(listOf(row), body.measurementRows.values.toList())
        // What goes to the full node is what went before.
        assertEquals(listOf(HealthWire.record(item)), state.records.values.toList())
    }

    @Test fun aChangeAndADeletionOfARecordFollow() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.WEIGHT] = mutableListOf(weight("w1", "2026-11-25T07:10", 77.5), weight("w2", "2026-11-25T07:20", 77.1))
        val state = MemoryHealth()
        sync(source, state).run()
        assertEquals(listOf("77.5 morning", "77.1 other"), weights())

        // Moved to another day: both days are settled again.
        source.pending += HealthChanges(listOf(weight("w1", "2026-11-26T06:00", 76.9, modified = "2026-11-26T06:01")), emptyList(), "token-2", false)
        sync(source, state).run()
        assertEquals(listOf("77.1 morning", "76.9 morning"), weights())

        source.pending += HealthChanges(emptyList(), listOf("w2", "unknown"), "token-3", false)
        sync(source, state).run()
        assertEquals(listOf("76.9 morning"), weights())
        // A state, not a removal; and the record may come back.
        assertEquals(2, body.measurementRows.size)
        source.pending += HealthChanges(listOf(weight("w2", "2026-11-25T07:20", 77.1)), listOf("w2"), "token-4", false)
        sync(source, state).run()
        assertEquals(listOf("77.1 morning", "76.9 morning"), weights())
    }

    @Test fun aFullReadFindsWhatWasDeletedMeanwhileButNotWhatItCannotReach() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.WEIGHT] = mutableListOf(
            weight("old", "2026-10-01T07:00", 79.0), weight("w1", "2026-11-25T07:00", 77.5), weight("w2", "2026-11-26T07:00", 77.0), weight("w3", "2026-11-27T07:00", 76.5),
        )
        val state = MemoryHealth()
        sync(source, state).run()
        source.history[HealthType.WEIGHT]!!.removeIf { it.hcId == "old" || it.hcId == "w2" }
        sync(source, state).restart()
        sync(source, state).run()
        assertEquals(listOf("79.0 morning", "77.5 morning", "76.5 morning"), weights())
    }

    @Test fun onlyTheFirstWeightOfADayAndOnlyBeforeNoonIsTheMornings() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.WEIGHT] = mutableListOf(
            weight("a", "2026-11-25T11:59", 77.0), weight("b", "2026-11-25T08:00", 77.4), weight("c", "2026-11-26T12:00", 78.0), weight("d", "2026-11-26T19:00", 78.2),
        )
        val state = MemoryHealth()
        sync(source, state).run()
        assertEquals(listOf("77.4 morning", "77.0 other", "78.0 other", "78.2 other"), weights())
        // An earlier one that comes late takes the morning.
        source.pending += HealthChanges(listOf(weight("e", "2026-11-25T07:00", 77.6)), emptyList(), "token-2", false)
        sync(source, state).run()
        assertEquals(listOf("77.6 morning", "77.4 other", "77.0 other"), weights().take(3))
    }

    @Test fun whatTheOwnerCorrectedOrDeletedStandsUntilTheRecordChanges() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.WEIGHT] = mutableListOf(weight("w1", "2026-11-25T07:00", 77.5), weight("w2", "2026-11-25T07:05", 77.0))
        val state = MemoryHealth()
        sync(source, state).run()
        val clock = { java.time.Instant.ofEpochMilli(now).atZone(zone) }
        val training = Training(body, FakeSteps(), { TrainingGoals() }, clock, water = Water(MemoryWaterStore(), { WaterSettings() }, clock))
        // The morning's is deleted: the next one takes its place, and a new read does not bring it back.
        assertTrue(training.deleteMeasurement(body.measurementFrom("w1")!!.id))
        assertEquals(listOf("77.0 morning"), weights())
        training.editMeasurement(body.measurementFrom("w2")!!.id, 77.2)
        sync(source, state).restart()
        sync(source, state).run()
        assertEquals(listOf("77.2 morning"), weights())
        source.pending += HealthChanges(
            listOf(weight("w1", "2026-11-25T07:00", 77.5, "2026-11-25T09:00"), weight("w2", "2026-11-25T07:05", 76.8, "2026-11-25T09:00")), emptyList(), "token-9", false,
        )
        sync(source, state).run()
        assertEquals(listOf("76.8 morning"), weights())
    }

    @Test fun theRecordsHeldAtTheUpgradeAreTakenInOnce() = runBlocking {
        val gone = weight("gone", "2026-11-24T07:00", 78.0)
        val first = weight("w1", "2026-11-25T07:00", 77.5)
        val second = weight("w1", "2026-11-25T07:00", 77.3, modified = "2026-11-25T08:00")
        val evening = weight("w2", "2026-11-25T20:00", 78.1)
        val records = listOf(gone, first, sleep("s1", "w", t0, t0 + hour), second, evening).map(HealthWire::record) +
            HealthWire.deletion("gone", now) + CollectedRecord("x", HealthWire.RECORD, 0, """{"type":"weight"}""")
        body.saveMeasurements(ScaleWeights.held(records, zone, now))
        assertEquals(listOf("77.3 morning", "78.1 other"), weights())
        assertEquals(setOf("com.example.scale"), body.measurementRows.values.map { it.source }.toSet())

        // Health Connect giving them again adds nothing.
        val rows = body.measurementRows.toMap()
        val source = FakeSource()
        source.history[HealthType.WEIGHT] = mutableListOf(second, evening)
        sync(source, MemoryHealth()).run()
        assertEquals(rows, body.measurementRows.toMap())
    }

    // --- steps per hour -----------------------------------------------------

    @Test fun stepsAreSpreadOverTheHoursTheySpanKeepingTheTotal() {
        // 1000 steps from 10:30 to 12:00: a third in the 10:00 hour.
        val totals = StepsHours.bucket(listOf(steps("a", "w", t0 + hour / 2, t0 + 2 * hour, 1000), steps("b", "w", t0 + 5 * hour, t0 + 5 * hour, 7)))
        assertEquals(333L, totals["w" to t0])
        assertEquals(667L, totals["w" to t0 + hour])
        assertEquals(7L, totals["w" to t0 + 5 * hour])
        assertEquals(1007L, totals.values.sum())
    }

    @Test fun stepsAreSentPerWriterAndHourNotPerRecord() = runBlocking {
        val source = FakeSource()
        source.history[HealthType.STEPS] = mutableListOf(
            steps("a", "com.sec.android.app.shealth", t0, t0 + 10 * 60_000, 400),
            steps("b", "com.sec.android.app.shealth", t0 + 20 * 60_000, t0 + 30 * 60_000, 600),
            steps("c", "com.huawei.health", t0, t0 + hour, 1200),
        )
        val state = MemoryHealth()

        val run = sync(source, state).run()

        assertEquals(2, run.stepHours)
        val sent = state.stepsSent().associate { it.getString("writer") to it.getDouble("value") }
        assertEquals(mapOf("com.huawei.health" to 1200.0, "com.sec.android.app.shealth" to 1000.0), sent)
        assertTrue(state.payloads(HealthWire.RECORD).none { it.getString("type") == "steps" })
        assertEquals("steps:com.huawei.health:$t0", state.stepsSent().first { it.getString("writer") == "com.huawei.health" }.getString("hc_id"))
    }

    @Test fun aChangedOrDeletedStepsRecordRecountsItsHour() = runBlocking {
        val source = FakeSource()
        val w = "com.sec.android.app.shealth"
        source.history[HealthType.STEPS] = mutableListOf(steps("a", w, t0, t0 + 600_000, 400), steps("b", w, t0 + 1_200_000, t0 + 1_800_000, 600))
        val state = MemoryHealth()
        sync(source, state).run()

        // "b" deleted in Health Connect.
        source.history[HealthType.STEPS]!!.removeIf { it.hcId == "b" }
        source.pending += HealthChanges(emptyList(), listOf("b"), "token-2", false)
        val run = sync(source, state).run()

        assertEquals(1, run.stepHours)
        assertEquals(listOf(1000.0, 400.0), state.stepsSent().map { it.getDouble("value") })
        assertEquals(400L, state.stepHours[w to t0])

        // The same changes again (a run cut off before saving the token) send nothing new.
        source.pending += HealthChanges(emptyList(), emptyList(), "token-3", false)
        sync(source, state).run()
        assertEquals(2, state.stepsSent().size)
    }

    // --- source priority ----------------------------------------------------

    @Test fun priorityDefaultsToRingWatchPhoneAndPutsTheChoiceFirst() {
        val default = HealthPriority.default()
        assertEquals(listOf("ring", "watch", "phone"), default["sleep"])
        val changed = HealthPriority.withFirst(default, "sleep", "phone")
        assertEquals(listOf("phone", "ring", "watch"), changed["sleep"])
        assertEquals(listOf("ring", "watch", "phone"), changed["steps"])
        assertEquals(changed, HealthPriority.parse(HealthPriority.toJson(changed).toString()))
        assertEquals(default, HealthPriority.parse("not json"))
        assertEquals(listOf("watch", "ring", "phone"), HealthPriority.parse("""{"weight":["watch","bogus"]}""")["weight"])
    }

    @Test fun aPriorityVersionCarriesTheWholeSettingAndItsTime() {
        val record = HealthWire.priority(HealthPriority.withFirst(HealthPriority.default(), "weight", "watch"), t0)
        assertEquals(HealthWire.PRIORITY, record.kind)
        val json = JSONObject(record.payload)
        assertEquals("watch", json.getJSONObject("priority").getJSONArray("weight").getString(0))
        assertEquals(java.time.Instant.ofEpochMilli(t0).toString(), json.getString("updated_at"))
    }

    @Test fun aPulledPriorityIsReadInTheShapeItIsPushed() {
        val pushed = HealthWire.priority(HealthPriority.withFirst(HealthPriority.default(), "sleep", "phone"), t0)
        // The full node sends it back as the pull entity health_priority, nanoseconds and all.
        val data = JSONObject(pushed.payload).put("updated_at", "2026-12-10T21:05:00.123000000Z")
        val pulled = HealthWire.priorityFrom(data) { java.time.OffsetDateTime.parse(it).toInstant().toEpochMilli() }!!
        assertEquals(listOf("phone", "ring", "watch"), pulled.priority["sleep"])
        assertEquals(HealthPriority.default()["steps"], pulled.priority["steps"])
        assertEquals(java.time.Instant.parse("2026-12-10T21:05:00.123Z").toEpochMilli(), pulled.updatedAtMillis)
        assertEquals(null, HealthWire.priorityFrom(JSONObject().put("updated_at", "2026-12-10T21:05:00Z")) { 0L })
    }

    @Test fun aPriorityChangedOnOnePhoneReachesARestoredOneThroughTheFullNode() {
        val remote = MemoryRemote()
        val inner = MemoryReplica()
        val phone = PriorityReplica(inner = inner)
        val chosen = HealthPriority.withFirst(HealthPriority.default(), "weight", "watch")
        // As Settings.changeHealthPriority: kept locally with its stamp, and sent as a version.
        phone.priority = HealthPriorityVersion(chosen, t0)
        inner.collect(HealthWire.priority(chosen, t0))
        SyncSession(phone, remote).run(java.time.LocalDate.of(2026, 12, 10))
        assertEquals(chosen, phone.priority?.priority)

        val restored = PriorityReplica()
        SyncSession(restored, remote).run(java.time.LocalDate.of(2026, 12, 10))
        assertEquals(HealthPriorityVersion(chosen, t0), restored.priority)
    }

    @Test fun aPulledPriorityWinsByLastWriteSoARestoredPhoneGetsItBack() {
        val restored = PriorityReplica()
        val remote = MemoryRemote()
        val owners = HealthPriority.withFirst(HealthPriority.default(), "sleep", "phone")
        remote.write("health_priority") { RemoteChange.HealthPriorityChange(it, HealthPriorityVersion(owners, 2_000)) }
        // A restored phone has no priority of its own: the owner's comes back.
        SyncSession(restored, remote).run(java.time.LocalDate.of(2026, 12, 10))
        assertEquals(owners, restored.priority?.priority)

        // Changed on the phone later: the pulled older version does not undo it.
        val later = PriorityReplica(HealthPriorityVersion(HealthPriority.withFirst(HealthPriority.default(), "sleep", "watch"), 3_000))
        SyncSession(later, remote).run(java.time.LocalDate.of(2026, 12, 10))
        assertEquals("watch", later.priority!!.priority.getValue("sleep").first())

        // Older on the phone: the newer from the full node wins.
        val older = PriorityReplica(HealthPriorityVersion(HealthPriority.default(), 1_000))
        SyncSession(older, remote).run(java.time.LocalDate.of(2026, 12, 10))
        assertEquals(owners, older.priority?.priority)
        assertEquals(2_000L, older.priority?.updatedAtMillis)
    }

    // --- reports -----------------------------------------------------------

    @Test fun missingSleepIsNoDataNotZero() {
        val today = java.time.LocalDate.of(2026, 12, 10)
        val row = DailySummaryRow("2026-12-09", """{"sleep":{"session_count":0,"total_min":0},"health":{"steps":5100}}""")
        val text = BotTexts.summaryLines(DaySummary.parse(row), today)
        assertTrue(text, text.contains("сон: нет данных"))
        assertTrue(text, text.contains("шаги 5 100"))
        assertTrue(text, text.contains("вес: нет данных"))
        assertFalse(text, text.contains("сон 0"))

        val week = BotTexts.weekSummaryLines(listOfNotNull(DaySummary.parse(row)), today)
        assertTrue(week, week.contains("сон: нет данных"))
    }

    @Test fun theV11UpgradeOnlyAddsTables() {
        HealthSchema.V11.forEach { statement ->
            assertTrue(statement, statement.startsWith("CREATE TABLE IF NOT EXISTS health_") || statement.startsWith("CREATE INDEX IF NOT EXISTS health_"))
        }
    }

    @Test fun recordIdsAreStableForAVersionAndShortEnough() {
        val item = sleep("x".repeat(200), "w", t0, t0 + hour)
        assertEquals(HealthWire.record(item).id, HealthWire.record(item).id)
        assertTrue(HealthWire.record(item).id.length <= 128)
        assertFalse(HealthWire.record(item).id == HealthWire.record(item.copy(lastModifiedMillis = t0 + 5)).id)
    }
}

/** [MemoryReplica] with the owner's source priority: the same contract as [Store]'s. */
class PriorityReplica(var priority: HealthPriorityVersion? = null, private val inner: MemoryReplica = MemoryReplica()) : Replica by inner {
    override fun healthPriority(): HealthPriorityVersion? = priority
    override fun putPulled(priority: HealthPriorityVersion) { this.priority = priority }
}
