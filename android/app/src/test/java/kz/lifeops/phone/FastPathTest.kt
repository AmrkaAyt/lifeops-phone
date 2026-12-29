package kz.lifeops.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastPathTest {
    @Test
    fun clearPeriodQuestions() {
        mapOf(
            "сколько потратил сегодня" to PeriodKind.TODAY,
            "Сколько я потратил сегодня?" to PeriodKind.TODAY,
            "сколько потратила вчера" to PeriodKind.YESTERDAY,
            "сколько я потратил на этой неделе?" to PeriodKind.WEEK,
            "сколько потрачено за неделю" to PeriodKind.WEEK,
            "сколько я потратил за месяц" to PeriodKind.MONTH,
            "сколько денег ушло в этом месяце" to PeriodKind.MONTH,
            "сколько я потратил на прошлой неделе" to PeriodKind.LAST_WEEK,
            "сколько потратил за прошлый месяц?" to PeriodKind.LAST_MONTH,
            "а сколько всего я уже потратил за месяц?!" to PeriodKind.MONTH,
        ).forEach { (question, kind) -> assertEquals(question, kind, FastPath.match(question)) }
    }

    @Test
    fun anythingMoreGoesToTheModel() {
        listOf(
            "сколько я потратил на еду на этой неделе?",
            "сколько потратил в Magnum за месяц",
            "сколько я потратил сегодня и вчера",
            "сколько потратил за неделю больше чем обычно",
            "почему я так много потратил на этой неделе",
            "сколько я спал на этой неделе",
            "потратил сегодня",
            "сколько потратил",
            "сколько осталось по лимиту в этом месяце",
            "сколько я потратил с 1 по 10 ноября",
        ).forEach { assertNull(it, FastPath.match(it)) }
    }
}
