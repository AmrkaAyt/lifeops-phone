package kz.lifeops.phone

import android.content.Context
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date

/**
 * Two-way sync with the full node (ADR-0002), for both the cable and the
 * network route. Raw notifications go first (the full node keeps them for
 * restore), then [SyncSession] pushes every edit and pulls what changed.
 * Rows stay on the phone; they are only marked synced.
 */
class Syncer(private val context: Context, private val client: ServerClient) {

    /** Returns a one-line summary. Throws ServerException when the server cannot be reached. */
    fun run(via: String): String {
        val store = Store.get(context)
        val settings = Settings(context)
        val stamp = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date())
        // Screen time up to this moment goes with this sync (ticket 06).
        UsageCollector.collectQuietly(context)
        // The phone keep window (ADR-0012), on every attempt, so it holds
        // while the computer is off too. Only synced records can go.
        store.pruneCollected()
        try {
            client.ping()
            var notifications = 0
            while (true) {
                val page = store.unsyncedNotifications(PAGE_SIZE)
                if (page.isEmpty()) break
                client.sendNotifications(page)
                store.markNotificationsSynced(page.map { it.key })
                notifications += page.size
            }
            val statements = uploadStatements(store)
            val report = SyncSession(store, client).run(LocalDate.now())
            if (report.pulled.questions > 0 || report.pulled.accounts > 0) BotService.start(context, BotService.ACTION_NOTICES)
            if (report.pulled.total > 0) Ledger.afterPull(context, report)
            val pulled = report.pulled
            val summary = buildString {
                append("$stamp ($via): отправлено уведомлений $notifications, изменений ${report.pushed}, выписок $statements")
                append("; получено операций ${pulled.transactions}, категорий ${pulled.categories}, ")
                append("лимитов ${pulled.budgets}, правил ${pulled.rules}, уведомлений ${pulled.notifications}, сводок ${report.summaries}, ")
                append("счетов ${pulled.accounts}, вопросов ${pulled.questions}")
                if (report.collected > 0) append("; собранных записей принято ${report.collected}")
            }
            settings.lastSyncStatus = summary
            return summary
        } catch (error: ServerException) {
            settings.lastSyncStatus = "$stamp ($via): ${error.message}"
            throw error
        }
    }

    /**
     * Statements shared to the bot go up raw; the full node parses them
     * (ADR-0002). The local copy of the bytes is deleted once the full node
     * has it; the row stays as the record that it was sent.
     */
    private fun uploadStatements(store: Store): Int {
        var sent = 0
        store.unsyncedStatements().forEach { item ->
            val file = java.io.File(item.path)
            if (!file.exists()) {
                store.markStatementSynced(item.sha256)
                return@forEach
            }
            client.uploadStatement(item, file)
            store.markStatementSynced(item.sha256)
            file.delete()
            sent++
        }
        return sent
    }

    companion object {
        private const val PAGE_SIZE = 200

        /** What every push reports besides rows: listener state and the ticked banks. */
        fun pushContext(context: Context): () -> PushContext = {
            PushContext(BankNotificationListener.isActive(context), Settings(context).packages)
        }
    }
}
