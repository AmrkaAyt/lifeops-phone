package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class MealsTest {
    private val zone = ZoneId.of("Asia/Almaty")
    private fun at(date: String, time: String) = ZonedDateTime.of(java.time.LocalDate.parse(date), LocalTime.parse(time), zone)

    // --- time parsing --------------------------------------------------------

    @Test fun plainTextIsEatenNow() {
        val now = at("2026-12-10", "13:40")
        assertEquals(MealEntry("плов", now), MealInput.parse("плов", now))
    }

    @Test fun aClockTimeIsToday() {
        val now = at("2026-12-10", "14:05")
        assertEquals(MealEntry("плов", at("2026-12-10", "13:30")), MealInput.parse("13:30 плов", now))
        assertEquals(MealEntry("плов", at("2026-12-10", "09:05")), MealInput.parse("9.05 плов", now))
    }

    @Test fun aClockTimeNotYetComeIsYesterday() {
        // Just after midnight, «23:50» is last night.
        val now = at("2026-12-10", "00:10")
        assertEquals(MealEntry("плов", at("2026-12-09", "23:50")), MealInput.parse("23:50 плов", now))
    }

    @Test fun midnightItselfIsToday() {
        val now = at("2026-12-10", "00:20")
        assertEquals(MealEntry("чай", at("2026-12-10", "00:00")), MealInput.parse("00:00 чай", now))
        assertEquals(MealEntry("чай", at("2026-12-10", "00:00")), MealInput.parse("0:00 чай", now))
    }

    @Test fun aClockTimeAFewMinutesAheadIsStillToday() {
        val now = at("2026-12-10", "13:25")
        assertEquals(at("2026-12-10", "13:30"), MealInput.parse("13:30 плов", now).eatenAt)
    }

    @Test fun anHourAgo() {
        val now = at("2026-12-10", "14:00")
        assertEquals(MealEntry("плов", at("2026-12-10", "13:00")), MealInput.parse("час назад плов", now))
        assertEquals(MealEntry("плов", at("2026-12-10", "13:00")), MealInput.parse("Час назад плов", now))
    }

    @Test fun anHourAgoAcrossMidnightIsYesterday() {
        val now = at("2026-12-10", "00:30")
        assertEquals(MealEntry("плов", at("2026-12-09", "23:30")), MealInput.parse("час назад плов", now))
    }

    @Test fun hoursAndMinutesAgo() {
        val now = at("2026-12-10", "14:00")
        assertEquals(at("2026-12-10", "12:00"), MealInput.parse("2 часа назад суп", now).eatenAt)
        assertEquals(at("2026-12-10", "12:00"), MealInput.parse("два часа назад суп", now).eatenAt)
        assertEquals(at("2026-12-10", "12:30"), MealInput.parse("полтора часа назад суп", now).eatenAt)
        assertEquals(at("2026-12-10", "13:30"), MealInput.parse("полчаса назад суп", now).eatenAt)
        assertEquals(at("2026-12-10", "13:40"), MealInput.parse("20 минут назад суп", now).eatenAt)
        assertEquals("суп", MealInput.parse("20 минут назад суп", now).text)
    }

    @Test fun onlyATimeLeavesTheTextEmpty() {
        val now = at("2026-12-10", "14:00")
        assertEquals(MealEntry("", at("2026-12-10", "13:00")), MealInput.parse("час назад", now))
        assertEquals(MealEntry("", at("2026-12-10", "13:30")), MealInput.parse("13:30", now))
    }

    @Test fun numbersThatAreNotATimeStayInTheText() {
        val now = at("2026-12-10", "14:00")
        assertEquals(MealEntry("25:10 что-то", now), MealInput.parse("25:10 что-то", now))
        assertEquals(MealEntry("2 яйца и тост", now), MealInput.parse("2 яйца и тост", now))
        assertEquals(MealEntry("суп час назад", now), MealInput.parse("суп час назад", now))
    }

    // --- kind from the time --------------------------------------------------

    @Test fun kindFollowsTheTimeEaten() {
        assertEquals(MealKind.SNACK, MealKind.at(LocalTime.MIDNIGHT))
        assertEquals(MealKind.SNACK, MealKind.at(LocalTime.of(3, 59)))
        assertEquals(MealKind.BREAKFAST, MealKind.at(LocalTime.of(4, 0)))
        assertEquals(MealKind.BREAKFAST, MealKind.at(LocalTime.of(10, 59)))
        assertEquals(MealKind.LUNCH, MealKind.at(LocalTime.of(11, 0)))
        assertEquals(MealKind.LUNCH, MealKind.at(LocalTime.of(13, 30)))
        assertEquals(MealKind.SNACK, MealKind.at(LocalTime.of(16, 0)))
        assertEquals(MealKind.DINNER, MealKind.at(LocalTime.of(18, 0)))
        assertEquals(MealKind.DINNER, MealKind.at(LocalTime.of(21, 59)))
        assertEquals(MealKind.SNACK, MealKind.at(LocalTime.of(22, 0)))
        assertEquals(MealKind.SNACK, MealKind.at(LocalTime.of(23, 59)))
    }

    @Test fun anHourAgoAcrossMidnightTakesTheKindOfLastNight() {
        val entry = MealInput.parse("час назад плов", at("2026-12-10", "00:30"))
        assertEquals(MealKind.SNACK, MealKind.at(entry.eatenAt.toInstant().toEpochMilli(), zone))
        val dinner = MealInput.parse("час назад плов", at("2026-12-10", "22:30"))
        assertEquals(MealKind.DINNER, MealKind.at(dinner.eatenAt.toInstant().toEpochMilli(), zone))
    }

    @Test fun wireKindsRoundTrip() {
        MealKind.values().forEach { assertEquals(it, MealKind.fromWire(it.wire)) }
        assertEquals(null, MealKind.fromWire(""))
        assertEquals(MealKind.LUNCH, MealKind.fromWire("Lunch"))
    }

    // --- wire -----------------------------------------------------------------

    private fun millis(iso: String) = java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli()
    private fun iso(millis: Long) = java.time.Instant.ofEpochMilli(millis).toString()

    @Test fun aMealRoundTripsTheWire() {
        val eaten = at("2026-12-10", "13:30").toInstant().toEpochMilli()
        val meal = Meal("meal-1", "", eaten, MealKind.DINNER, eaten + 3_600_000, eaten + 3_700_000, deleted = true)
        val json = ServerClient.mealJson(meal, ::iso)
        assertEquals("dinner", json.getString("kind"))
        assertEquals(iso(eaten), json.getString("eaten_at"))
        assertEquals(meal, ServerClient.mealFrom(json, ::millis, zone))
    }

    @Test fun aPulledMealWithoutKindOrEatenAtFollowsLoggedAt() {
        // As the full node sends a meal logged before stage 6 or by its own bot.
        val json = org.json.JSONObject("""{"id":"j-1","description":"суп","logged_at":"2026-12-10T03:00:00Z","kind":"","deleted":false,"updated_at":"2026-12-10T03:00:00Z"}""")
        val meal = ServerClient.mealFrom(json, ::millis, zone)
        assertEquals(millis("2026-12-10T03:00:00Z"), meal.eatenAtMillis)
        assertEquals(MealKind.BREAKFAST, meal.kind) // 08:00 in Almaty
    }

    @Test fun aNewMealTakesTheKindFromItsTime() {
        val eaten = at("2026-12-10", "13:30").toInstant().toEpochMilli()
        val meal = Meal.new("  плов  ", eaten, zone, nowMillis = eaten + 60_000)
        assertEquals("плов", meal.description)
        assertEquals(MealKind.LUNCH, meal.kind)
        assertEquals(eaten + 60_000, meal.updatedAtMillis)
        assertEquals(MealKind.DINNER, Meal.new("", eaten, zone, eaten, MealKind.DINNER).kind)
    }
}
