package kz.lifeops.phone

/** The widget's forms: one cell with the ring, two cells with the text beside it. */
enum class WaterForm(val widthDp: Int, val heightDp: Int) {
    ONE_CELL(64, 64),
    TWO_CELLS(148, 64);

    companion object {
        /** Two launcher cells are at least this wide. */
        private const val TWO_CELLS_FROM_DP = 110

        fun of(widthDp: Int): WaterForm = if (widthDp >= TWO_CELLS_FROM_DP) TWO_CELLS else ONE_CELL
    }
}

enum class RingColour { USUAL, LONG_AGO }

/** What the widget shows: the count of glasses and nothing else. */
data class WaterFace(
    /** Degrees of the ring that are filled, 0..360. */
    val sweep: Float,
    val colour: RingColour,
    /** Inside the ring. */
    val inside: String,
    /** Beside the ring in the two-cell form, a line each; empty in the other. */
    val beside: List<String>,
    /** For the screen reader. */
    val spoken: String,
) {
    companion object {
        fun of(day: WaterDay, form: WaterForm) = WaterFace(
            sweep = 360f * day.bar.fraction,
            colour = if (day.longAgo) RingColour.LONG_AGO else RingColour.USUAL,
            inside = day.count.toString(),
            beside = if (form == WaterForm.TWO_CELLS) listOf(WaterTexts.TITLE, WaterTexts.count(day)) else emptyList(),
            spoken = "${WaterTexts.TITLE} ${WaterTexts.count(day)}, ${WaterTexts.ADD_ACTION}",
        )
    }
}

/** Where the widget's parts go, in the units of [height] (pixels). Pure, as [LineGeometry]. */
class RingGeometry(form: WaterForm, val height: Float) {
    val width = height * form.widthDp / form.heightDp
    /** The backing's corners: a disc in one cell, a pill in two. */
    val corner = height / 2
    val centre = height / 2
    val stroke = height * 0.11f
    /** To the middle of the ring's line, which stays inside the backing. */
    val radius = height / 2 - stroke / 2 - height * 0.06f

    /** The text beside the ring starts here and has [besideWidth]. */
    val besideLeft = height * 1.02f
    val besideWidth = width - besideLeft - height * 0.2f
    val besideSize = height * 0.22f
    val lineHeight = height * 0.30f

    /** Two digits or more get smaller letters, so they stay within the ring. */
    fun insideSize(text: String): Float = height * (if (text.length > 2) 0.24f else 0.34f)

    companion object {
        /** The ring starts at the top and goes clockwise, in Android's degrees. */
        const val START = -90f
    }
}
