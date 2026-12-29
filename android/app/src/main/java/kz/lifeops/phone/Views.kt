package kz.lifeops.phone

/**
 * What the owner looked at (CONTEXT "View", stage 6 §4). The wire names are a
 * fixed vocabulary shared with the full node's engagement report; the web
 * adds its own `web_<screen>` kinds there.
 */
enum class ViewKind(val wire: String) {
    APP_REPORT("app_report"),
    APP_ACCOUNT("app_account"),
    APP_CATEGORY("app_category"),
    APP_MERCHANT("app_merchant"),
    APP_DAY("app_day"),
    BOT_TODAY("bot_today"),
    BOT_WEEK("bot_week"),
    BOT_REPORT_BUTTON("bot_report_button"),
    REPORT_DELIVERED("report_delivered"),
}

/**
 * Views are collected records of kind [KIND] whose payload is only the view
 * kind: never an amount, a name, a merchant, a category or a date. The time
 * is the record's own occurred_at.
 */
object Views {
    const val KIND = "view"

    fun payload(kind: ViewKind): String = """{"view":"${kind.wire}"}"""

    /** Records one view; false (and nothing thrown) when the log fails, so a screen never breaks over it. */
    fun record(log: CollectedLog, kind: ViewKind, atMillis: Long = System.currentTimeMillis()): Boolean =
        runCatching { log.collect(CollectedRecord.new(KIND, atMillis, payload(kind))) }.getOrDefault(false)

    /** The view kind of a report line opened up, without the line itself. */
    fun of(slice: Report.Slice): ViewKind = when (slice) {
        is Report.Slice.OfCategory -> ViewKind.APP_CATEGORY
        is Report.Slice.OfMerchant -> ViewKind.APP_MERCHANT
        is Report.Slice.OfDay -> ViewKind.APP_DAY
    }
}
