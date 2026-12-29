package kz.lifeops.phone

/**
 * Every text about water. Pure. The goal is a mark and not a norm (spec,
 * "Water"), so no text judges the amount and none counts days in a row.
 */
object WaterTexts {
    const val TITLE = "Вода"
    const val GLASS_BUTTON = "Стакан"
    const val ADD_ACTION = "+ стакан"
    const val UNDO_BUTTON = "Отменить"
    const val WEEK_TITLE = "Дни с целью по воде"
    const val NO_GLASS = "Стаканов сегодня нет"
    const val UNDONE_ALREADY = "Этот стакан уже отменён"
    const val GONE = "Кнопка устарела. Записать стакан: /water"

    /** "3 из 8". */
    fun count(day: WaterDay): String = "${day.count} из ${day.goal}"

    /** "Вода: ▓▓▓░░░░░░░ 3 из 8", in `/train`, under a button and in the reply to `/water`. */
    fun bar(day: WaterDay): String = "$TITLE: ${day.bar.text()}"

    /** The week's line, in `/progress` and the weekly report. */
    fun week(bar: GoalBar): String = "$WEEK_TITLE: ${bar.text()}"

    // --- the bot --------------------------------------------------------------------

    fun added(day: WaterDay): String = "Стакан записан: ${count(day)}"

    fun saved(amountMl: Int, day: WaterDay): String = "Записал: ${TrainingTexts.group(amountMl)} мл.\n${bar(day)}"

    fun undone(day: WaterDay): String = "Отменил. $TITLE ${count(day)}"

    fun range(): String = "от ${Glass.AMOUNT.first} до ${TrainingTexts.group(Glass.AMOUNT.last)} мл"

    fun refused(): String = "Не записал: количество — целое число ${range()}. Например: /water 500, или /water — один стакан."

    // --- the notification --------------------------------------------------------------

    /** «Вода 3 из 8», and when the last glass was long ago «Вода 3 из 8 · 2 ч назад»; null when it is switched off. */
    fun notificationLine(day: WaterDay, on: Boolean): String? {
        if (!on) return null
        val ago = when {
            !day.longAgo -> null
            day.hoursAgo == null -> "сегодня ещё нет"
            else -> "${day.hoursAgo} ч назад"
        }
        return listOfNotNull("$TITLE ${count(day)}", ago).joinToString(" · ")
    }

    /** The notification's one line when it is folded: the bot's status alone, as before, without [water]. */
    fun folded(status: String, water: String?): String = listOfNotNull(water, status).joinToString(" · ")

    /** The same opened up, a line each. */
    fun opened(status: String, water: String?): String = listOfNotNull(water, status).joinToString("\n")

    // --- Settings -----------------------------------------------------------------------

    const val GLASS_FIELD = "Стакан, мл"
    const val GOAL_FIELD = "Стаканов в день"
    const val HOURS_FIELD = "Напомнить цветом через, ч"
    const val SWITCH = "Вода в уведомлении бота"
    const val SETTINGS_NOTE = "Через столько часов после последнего стакана кольцо виджета меняет цвет, а в уведомлении видно, когда он был. С 22:00 до 08:00 этого нет. Звука и сообщений нет."

    fun settingsRefused(): String =
        "Стакан — ${range()}, в день — от ${WaterSettings.PER_DAY.first} до ${WaterSettings.PER_DAY.last}, часы — от ${WaterSettings.HOURS.first} до ${WaterSettings.HOURS.last}"
}
