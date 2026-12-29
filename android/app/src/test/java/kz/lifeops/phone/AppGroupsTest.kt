package kz.lifeops.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class AppGroupsTest {
    private val catalogueOnly = AppGroupBook(emptyList(), emptyList())

    @Test fun theGeneratedCatalogueHasTheStandardGroupsInOrder() {
        assertEquals(
            listOf("social", "video", "messengers", "games", "work", "finance", "other", "system"),
            StandardAppGroups.ALL.map { it.id },
        )
        assertEquals("Соцсети", catalogueOnly.label("social"))
        assertFalse(StandardAppGroups.ALL.first { it.id == AppGroups.SYSTEM }.counted)
        assertTrue(StandardAppGroups.ALL.filter { it.id != AppGroups.SYSTEM }.all { it.counted })
    }

    @Test fun aKnownAppIsGroupedByTheCatalogueAndAnUnknownOneIsOther() {
        assertEquals("social", catalogueOnly.groupOf("com.instagram.android"))
        assertEquals("messengers", catalogueOnly.groupOf("org.telegram.messenger"))
        assertEquals("video", catalogueOnly.groupOf("com.google.android.youtube"))
        assertEquals("finance", catalogueOnly.groupOf("kz.kaspi.mobile"))
        assertEquals("system", catalogueOnly.groupOf("com.sec.android.app.launcher"))
        assertEquals("other", catalogueOnly.groupOf("com.example.unknown"))
    }

    @Test fun theOwnersMoveOverridesTheCatalogue() {
        val book = AppGroupBook(emptyList(), listOf(
            AppAssignment("com.instagram.android", "work", 10),
            AppAssignment("com.example.notes", "work", 10),
            AppAssignment("com.example.broken", "no-such-group", 10),
        ))
        assertEquals("work", book.groupOf("com.instagram.android"))
        assertEquals("work", book.groupOf("com.example.notes"))
        assertEquals("other", book.groupOf("com.example.broken"))
        assertEquals("video", book.groupOf("com.google.android.youtube"))
    }

    @Test fun storedGroupsRenameAndHideButNeverAddOrDropAGroup() {
        val book = AppGroupBook(listOf(
            AppGroup("social", "Соцсетки", hidden = true, updatedAtMillis = 5),
            AppGroup("mine", "Моё", updatedAtMillis = 5),
        ), emptyList())
        assertEquals(StandardAppGroups.ALL.map { it.id }, book.all.map { it.id })
        assertEquals("Соцсетки", book.label("social"))
        assertTrue(book.byId("social")!!.hidden)
        // The catalogue's packages stay with the renamed group.
        assertEquals("social", book.groupOf("com.instagram.android"))
        assertFalse(book.offered().any { it.id == "social" })
        assertNull(book.byId("mine"))
    }

    @Test fun otherCannotBeHiddenSoEveryAppAlwaysHasAPlace() {
        assertFalse(AppGroups.canHide(AppGroups.OTHER))
        assertTrue(AppGroups.canHide("games"))
        val other = catalogueOnly.byId(AppGroups.OTHER)!!
        assertEquals(AppGroup("other", "Прочее", packages = other.packages, updatedAtMillis = 7_000), AppGroups.edit(other, " Прочее ", hidden = true, nowMillis = 7_000))
        val games = catalogueOnly.byId("games")!!.copy(updatedAtMillis = 9_000)
        val hidden = AppGroups.edit(games, "Игры", hidden = true, nowMillis = 7_000)
        assertTrue(hidden.hidden)
        assertEquals(9_001, hidden.updatedAtMillis)
    }

    @Test fun movingAnAppStampsItNowAndAfterTheLastWrite() {
        val book = AppGroupBook(emptyList(), listOf(AppAssignment("com.instagram.android", "work", 9_000)))
        assertEquals(AppAssignment("com.instagram.android", "games", 9_001), AppGroups.move(book, "com.instagram.android", "games", 5_000))
        assertEquals(AppAssignment("com.example", "games", 5_000), AppGroups.move(book, "com.example", "games", 5_000))
    }

    private fun iso(millis: Long) = Instant.ofEpochMilli(millis).toString()

    private fun session(id: String, pkg: String, startMinute: Long, minutes: Long) = CollectedRecord(
        id, ScreenTime.KIND_APP_SESSION, startMinute * 60_000,
        JSONObject().put("package", pkg).put("ended_at", iso((startMinute + minutes) * 60_000)).toString(),
    )

    @Test fun appsUsedThisWeekAreListedWithTheirTimeAndGroupLongestFirst() {
        val records = listOf(
            session("a", "org.telegram.messenger", 100, 20),
            session("b", "com.instagram.android", 200, 45),
            session("c", "org.telegram.messenger", 300, 30),
            session("d", "com.example.old", 1, 5),            // before the week
            session("e", "com.example.unknown", 400, 3),
            CollectedRecord("f", ScreenTime.KIND_UNLOCK, 400 * 60_000, "{}"),
            CollectedRecord("g", ScreenTime.KIND_APP_SESSION, 500 * 60_000, "not json"),
        )
        val book = AppGroupBook(emptyList(), listOf(AppAssignment("com.instagram.android", "work", 1)))
        val used = AppGroups.usedApps(records, fromMillis = 50 * 60_000, toMillis = 1_000 * 60_000, book = book)
        assertEquals(
            listOf(
                UsedApp("org.telegram.messenger", 50, "messengers"),
                UsedApp("com.instagram.android", 45, "work"),
                UsedApp("com.example.unknown", 3, "other"),
            ),
            used,
        )
    }

    @Test fun groupsAndMovesRoundTripTheWireAsTheFullNodeReadsThem() {
        val millis = { s: String -> Instant.parse(s).toEpochMilli() }
        val group = AppGroup("social", "Соцсетки", hidden = true, updatedAtMillis = 1_765_357_200_123)
        val json = ServerClient.appGroupJson(group, ::iso)
        assertEquals(setOf("id", "label", "hidden", "updated_at"), json.keys().asSequence().toSet())
        assertEquals(group, ServerClient.appGroupFrom(json, millis))

        val move = AppAssignment("com.instagram.android", "work", 1_765_357_200_456)
        val wire = ServerClient.appAssignmentJson(move, ::iso)
        assertEquals("com.instagram.android", wire.getString("package"))
        assertEquals("work", wire.getString("group_id"))
        assertEquals(move, ServerClient.appAssignmentFrom(wire, millis))
    }

    @Test fun aSessionAcrossTheWeeksStartCountsOnlyItsPartInside() {
        val used = AppGroups.usedApps(listOf(session("a", "com.whatsapp", 40, 20)), 50 * 60_000, 1_000 * 60_000, catalogueOnly)
        assertEquals(listOf(UsedApp("com.whatsapp", 10, "messengers")), used)
    }
}
