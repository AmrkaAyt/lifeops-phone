package kz.lifeops.phone

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.time.ZonedDateTime
import kotlin.concurrent.thread

/**
 * The Telegram bot on the phone (ADR-0007): a foreground service that long-
 * polls getUpdates and answers from the phone database, and sends the
 * scheduled reports (ADR-0008).
 *
 * Runs only while Settings → "Бот работает на" is the phone. A 409 means the
 * full-node bot is polling too: the service stops and says so instead of
 * fighting over updates. Nothing here logs; message texts, prompts, replies
 * and secrets never reach logcat.
 */
class BotService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null
    private val reportLock = Any()
    private val water by lazy { PhoneWater.water(this) }
    /** One reading of the water line at a time, so an older one never replaces a newer. */
    private val waterLock = Any()
    /** Held while the notification is drawn or removed, so a late glass does not bring it back. Never held while reading. */
    private val noticeLock = Any()
    /** The notification's water line as last read; null when it is switched off, or not read yet. */
    @Volatile private var waterLine: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = Settings(this)
        // A foreground service must call startForeground promptly, even to stop.
        synchronized(noticeLock) {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(settings.botStatus), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        val token = settings.secret(SecretName.BOT_TOKEN)
        val chat = settings.secret(SecretName.CHAT_ID)?.toLongOrNull()
        if (!settings.botOnPhone || token == null || chat == null) {
            settings.botStatus = when {
                !settings.botOnPhone -> "не запущен: бот работает на компьютере"
                else -> "не запущен: нет токена бота или чата, phone-sync.ps1 -Secrets"
            }
            stop()
            return START_NOT_STICKY
        }
        val api = TelegramApi(token)
        val bot = PhoneBot(this, api)
        when (intent?.action) {
            ACTION_SEND_MORNING -> thread { sendReport(bot, api, chat, ReportKind.MORNING, scheduled = null) }
            ACTION_SEND_WEEKLY -> thread { sendReport(bot, api, chat, ReportKind.WEEKLY, scheduled = null) }
            ACTION_CHECK_REPORTS -> thread { checkReports(bot, api, chat); checkCheckIns(bot, api, chat) }
            ACTION_NOTICES -> thread { sendNotices(bot, api, chat) }
        }
        if (worker?.isAlive != true) {
            running = true
            live = this
            worker = thread(name = "lifeops-bot") { poll(bot, api, chat) }
        }
        scheduleAlarm(this)
        return START_STICKY
    }

    override fun onDestroy() {
        silence()
        worker?.interrupt()
        super.onDestroy()
    }

    private fun poll(bot: PhoneBot, api: TelegramApi, chat: Long) {
        val settings = Settings(this)
        val core = BotCore(bot, bot, chat)
        var backoff = MIN_BACKOFF
        setStatus(settings, "работает")
        while (running) {
            checkReports(bot, api, chat)
            checkCheckIns(bot, api, chat)
            sendNotices(bot, api, chat)
            // The water line is a second use of this loop: a failure there must not stop the bot.
            runCatching { drawWater() }
            try {
                val updates = api.getUpdates(bot.offset, POLL_SECONDS)
                if (updates.isNotEmpty()) awake {
                    updates.forEach { update ->
                        val message = update.message
                        if (message?.chatId == chat && message.text?.startsWith("/") == false) api.typing(chat)
                        val out = runCatching { core.handle(update) }.getOrElse {
                            if (message?.chatId == chat) listOf(Outgoing.Text(chat, "Не получилось ответить. Попробуйте ещё раз.")) else emptyList()
                        }
                        deliver(api, out)
                        // Stored per update, so a restart neither repeats nor skips one.
                        bot.offset = maxOf(bot.offset, update.updateId + 1)
                    }
                }
                if (backoff != MIN_BACKOFF) setStatus(settings, "работает")
                backoff = MIN_BACKOFF
            } catch (error: TelegramException) {
                when (error.reason) {
                    TelegramException.Reason.CONFLICT -> {
                        setStatus(settings, "остановлен: бот уже запущен на компьютере")
                        stop()
                        return
                    }
                    TelegramException.Reason.UNAUTHORIZED -> {
                        setStatus(settings, "остановлен: токен бота не принят, phone-sync.ps1 -Secrets")
                        stop()
                        return
                    }
                    TelegramException.Reason.TOO_MANY_REQUESTS -> pause(error.retryAfterSeconds.coerceIn(1, 300))
                    else -> {
                        setStatus(settings, "нет связи с Telegram, повтор через $backoff с")
                        pause(backoff)
                        backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF)
                    }
                }
            }
        }
    }

    private fun deliver(api: TelegramApi, out: List<Outgoing>) {
        out.forEach { item ->
            runCatching {
                when (item) {
                    is Outgoing.Text -> api.sendMessage(item.chatId, item.text, item.buttons)
                    is Outgoing.CallbackAnswer -> api.answerCallback(item.callbackId, item.text)
                    is Outgoing.EditButtons -> api.editButtons(item.chatId, item.messageId, item.buttons)
                }
            }
        }
    }

    private fun checkReports(bot: PhoneBot, api: TelegramApi, chat: Long) = synchronized(reportLock) {
        runCatching { bot.dueReports(ZonedDateTime.now(bot.zone)) }.getOrDefault(emptyList()).forEach { due ->
            sendReport(bot, api, chat, due.kind, scheduled = due)
        }
    }

    /**
     * Check-ins (ADR-0013): one pass of the scheduler. A check-in is open
     * only once Telegram took it; one that fails to send is tried again at
     * the next pass while its window lasts. Closed ones lose their buttons.
     */
    private fun checkCheckIns(bot: PhoneBot, api: TelegramApi, chat: Long) = synchronized(reportLock) {
        val tick = runCatching { synchronized(CheckIns.LOCK) { bot.checkIns.tick(ZonedDateTime.now(bot.zone)) } }.getOrNull() ?: return@synchronized
        tick.send.forEach { message ->
            val id = runCatching { api.sendMessage(chat, message.text, message.buttons) }
            if (id.isSuccess) synchronized(CheckIns.LOCK) { bot.checkIns.markSent(message.ref, ZonedDateTime.now(bot.zone), id.getOrNull()) }
        }
        tick.closedMessageIds.forEach { runCatching { api.editButtons(chat, it, emptyList()) } }
        scheduleAlarm(this)
    }

    /** Questions and batch messages, each once: marked only after Telegram took it. */
    private fun sendNotices(bot: PhoneBot, api: TelegramApi, chat: Long) = synchronized(reportLock) {
        runCatching { bot.notices(chat) }.getOrDefault(emptyList()).forEach { (key, message) ->
            val sent = runCatching { api.sendMessage(message.chatId, message.text, message.buttons) }.isSuccess
            if (sent) bot.markAnnounced(key)
        }
    }

    /** A scheduled report is marked sent only once Telegram took it; a manual one (debug) marks nothing. */
    private fun sendReport(bot: PhoneBot, api: TelegramApi, chat: Long, kind: ReportKind, scheduled: DueReport?) = synchronized(reportLock) {
        awake {
            val text = runCatching { if (kind == ReportKind.MORNING) bot.morningReport() else bot.weeklyReport() }.getOrNull() ?: return@awake
            val sent = runCatching { api.sendMessage(chat, text, emptyList()) }.isSuccess
            if (sent && scheduled != null) bot.markSent(scheduled)
        }
    }

    private fun <T> awake(block: () -> T): T {
        val lock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lifeops:bot")
        lock.acquire(5 * 60_000L)
        try {
            return block()
        } finally {
            if (lock.isHeld) lock.release()
        }
    }

    private fun pause(seconds: Int) {
        try {
            Thread.sleep(seconds * 1000L)
        } catch (interrupted: InterruptedException) {
            running = false
        }
    }

    private fun setStatus(settings: Settings, value: String) {
        settings.botStatus = value
        synchronized(noticeLock) { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(value)) }
    }

    /**
     * Reads the water line again and draws the notification if it changed. Every
     * pass of the poll comes here, under a minute apart while the network is
     * there, which also covers the change of the day and the passing hours; a
     * glass comes at once through [redrawWater]. Off the main thread.
     */
    private fun drawWater() = synchronized(waterLock) {
        val settings = Settings(this)
        val line = runCatching { WaterTexts.notificationLine(water.day(), settings.water.inNotification) }.getOrElse { return@synchronized }
        synchronized(noticeLock) {
            if (running && line != waterLine) {
                waterLine = line
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(settings.botStatus))
            }
        }
    }

    /** From here on [drawWater] draws nothing. */
    private fun silence() = synchronized(noticeLock) {
        running = false
        if (live === this) live = null
    }

    private fun stop() {
        silence()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(status: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Telegram-бот", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val line = waterLine
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("LifeOps-бот работает")
            .setContentText(WaterTexts.folded(status, line))
            .setOngoing(true)
            .setContentIntent(open)
            // It is drawn again with every glass: never a sound, even on a channel the owner made louder.
            .setOnlyAlertOnce(true)
            .apply {
                if (line == null) return@apply
                setStyle(NotificationCompat.BigTextStyle().bigText(WaterTexts.opened(status, line)))
                addAction(0, WaterTexts.ADD_ACTION, WaterReceiver.press(this@BotService, WaterSource.NOTIFICATION))
            }
            .build()
    }

    companion object {
        private const val CHANNEL = "lifeops-bot"
        private const val NOTIFICATION_ID = 7001
        private const val POLL_SECONDS = 50
        private const val MIN_BACKOFF = 5
        private const val MAX_BACKOFF = 300

        const val ACTION_CHECK_REPORTS = "kz.lifeops.phone.bot.CHECK_REPORTS"
        const val ACTION_SEND_MORNING = "kz.lifeops.phone.bot.SEND_MORNING"
        const val ACTION_SEND_WEEKLY = "kz.lifeops.phone.bot.SEND_WEEKLY"
        const val ACTION_NOTICES = "kz.lifeops.phone.bot.NOTICES"

        /** The service while its bot runs. The receivers and the app are in the same process. */
        @Volatile private var live: BotService? = null

        /** A glass or its settings changed. Starts nothing: without the service there is no notification to draw. Off the main thread. */
        fun redrawWater() {
            live?.drawWater()
        }

        /** Starts the service if the bot runs on the phone; safe to call from anywhere. */
        fun start(context: Context, action: String? = null) {
            if (!Settings(context).botOnPhone) return
            runCatching {
                context.startForegroundService(Intent(context, BotService::class.java).setAction(action))
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, BotService::class.java))
            Settings(context).botStatus = "не запущен: бот работает на компьютере"
        }

        /** Inexact, allowed in Doze: good to within minutes (stage 4, section 6). */
        fun scheduleAlarm(context: Context) {
            val settings = Settings(context)
            val manager = context.getSystemService(AlarmManager::class.java)
            val intent = PendingIntent.getBroadcast(
                context, 0, Intent(context, BotStarter::class.java).setAction(ACTION_CHECK_REPORTS),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            if (!settings.botOnPhone) {
                manager.cancel(intent)
                return
            }
            val now = ZonedDateTime.now()
            val reports = ReportSchedule.nextFire(now, settings.reportTimes)
            // The same alarm wakes the check-ins (a planned moment, an expiry, the next day's plan).
            val checkIn = runCatching { synchronized(CheckIns.LOCK) { PhoneBot.checkIns(context).nextWake(now) } }.getOrNull()
                ?.let { if (it.isAfter(now)) it else now.plusMinutes(1) }
            val next = if (checkIn != null && checkIn.isBefore(reports)) checkIn else reports
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toInstant().toEpochMilli(), intent)
        }
    }
}

/** Starts the bot after a reboot or an app update, and on the report alarm. */
class BotStarter : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> BotService.start(context)
            BotService.ACTION_CHECK_REPORTS -> BotService.start(context, BotService.ACTION_CHECK_REPORTS)
        }
    }
}
