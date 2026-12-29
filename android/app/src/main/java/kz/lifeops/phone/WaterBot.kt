package kz.lifeops.phone

import java.time.LocalDate

/** A water button's data, read back ([CallbackCodes.resolveWater]). */
sealed interface WaterPress {
    /** «Стакан» under the day of `/train`. */
    data class OnDay(val date: LocalDate) : WaterPress
    /** «Стакан» under a finished workout. */
    object OnWorkout : WaterPress
    /** «Стакан» under a recorded meal, whose own buttons are drawn again. */
    data class OnMeal(val mealId: String, val kind: MealKind) : WaterPress
    data class Undo(val glassId: String) : WaterPress
    /** The bar itself. */
    object Bar : WaterPress
}

/**
 * `/water` and the glass offered in replies the bot sends anyway (spec,
 * "Water"). The bot never speaks first about water: everything here answers
 * the owner's own command or press.
 */
class WaterBot(private val water: Water) {

    /** `/water`, `/water 500`. [key] is the update it came in: the same one again adds nothing. */
    fun command(chat: Long, argument: String, key: String): List<Outgoing> {
        val amount = argument.lowercase().removeSuffix("мл").trim()
        val typed = amount.toIntOrNull()
        if (amount.isNotEmpty() && (typed == null || typed !in Glass.AMOUNT)) return listOf(Outgoing.Text(chat, WaterTexts.refused()))
        val stored = water.add(WaterSource.BOT, typed, key) ?: water.stored(key) ?: return emptyList()
        val undo = TgButton(WaterTexts.UNDO_BUTTON, CallbackCodes.waterUndo(stored.id))
        return listOf(Outgoing.Text(chat, WaterTexts.saved(stored.amountMl, water.day()), listOf(listOf(undo))))
    }

    /** The rows a reply gets under its own buttons: the bar once there is a glass today, and «Стакан» with [data]. */
    fun rows(data: String): List<List<TgButton>> {
        val day = water.day()
        return listOfNotNull(
            listOf(TgButton(WaterTexts.bar(day), CallbackCodes.WATER_BAR)).takeIf { day.count > 0 },
            listOf(TgButton(WaterTexts.GLASS_BUTTON, data)),
        )
    }

    /** One press of «Стакан»; the same press delivered again adds nothing. Returns the words of the answer. */
    fun glass(callbackId: String): String {
        water.add(WaterSource.BOT, key = callbackId)
        return WaterTexts.added(water.day())
    }

    fun undo(glassId: String): String = if (water.undo(glassId) != null) WaterTexts.undone(water.day()) else WaterTexts.UNDONE_ALREADY

    fun bar(): String = WaterTexts.bar(water.day())

    companion object {
        /** Callback prefix, listed with the others in [CheckIns.PREFIX]. */
        const val PREFIX = "wt"
    }
}
