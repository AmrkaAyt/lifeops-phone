package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** [MemoryReplica] with NFC tags: the same contract as [Store]'s tag methods. */
class TagReplica(private val inner: MemoryReplica = MemoryReplica()) : Replica by inner {
    val tags = linkedMapOf<String, Pair<NfcTag, Boolean>>()

    override fun unsyncedTags(limit: Int): List<NfcTag> = tags.values.filter { !it.second }.map { it.first }.take(limit)
    override fun tagUpdatedAt(id: String): Long? = tags[id]?.first?.updatedAtMillis
    override fun putPulled(tag: NfcTag) { tags[tag.id] = tag to true }
    override fun markPushed(batch: PushBatch) {
        inner.markPushed(batch)
        batch.tags.forEach { sent -> tags[sent.id]?.let { (now, _) -> if (now.updatedAtMillis == sent.updatedAtMillis) tags[sent.id] = now to true } }
    }

    fun edit(tag: NfcTag) { tags[tag.id] = tag to false }
}

/** Tags are a versioned entity synced both ways (ticket 11, ADR-0002). */
class TagSyncTest {
    private val today = LocalDate.of(2026, 12, 10)
    private val bed = NfcTag("q7k2m9x4ab", TagKind.PLACE, TagRoles.BED, "кровать", updatedAtMillis = 1_000)

    @Test
    fun aNewTagIsPushedOnceAndMarkedSynced() {
        val replica = TagReplica()
        val remote = MemoryRemote()
        replica.edit(bed)
        val report = SyncSession(replica, remote).run(today)
        assertEquals(1, report.pushed)
        assertTrue(replica.tags.getValue(bed.id).second)
        assertTrue(replica.unsyncedTags(10).isEmpty())
    }

    @Test
    fun aRenameOnTheFullNodeWinsWhenNewerAndAnOlderOneDoesNot() {
        val replica = TagReplica()
        val remote = MemoryRemote()
        replica.putPulled(bed)
        remote.write("tag:${bed.id}") { RemoteChange.TagChange(it, bed.copy(name = "спальня", retired = true, updatedAtMillis = 2_000)) }
        val report = SyncSession(replica, remote).run(today)
        assertEquals(1, report.pulled.tags)
        assertEquals("спальня", replica.tags.getValue(bed.id).first.name)
        assertTrue(replica.tags.getValue(bed.id).first.retired)

        // The owner renamed it on the phone later: the phone's version stays and goes out.
        replica.edit(bed.copy(name = "диван", updatedAtMillis = 3_000))
        SyncSession(replica, remote).run(today)
        assertEquals("диван", replica.tags.getValue(bed.id).first.name)
        assertTrue(replica.tags.getValue(bed.id).second)
    }
}
