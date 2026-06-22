package com.example.whatsapprecovery

import android.os.Build
import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

class NotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "BugTracker"

        /*
         * Blocks repeated updates of the same WhatsApp notification without
         * blocking a genuinely new message for too long.
         */
        private const val DEDUPLICATION_WINDOW_MS = 4_000L
        private const val DEDUPLICATION_CACHE_AGE_MS = 30 * 60 * 1000L

        private const val MEDIA_MATCH_TIMEOUT_MS = 60_000L
        private const val GIF_MATCH_TIMEOUT_MS = 60_000L

        /*
         * notification.when is used only when it is reasonably close to the
         * actual StatusBarNotification posting time.
         */
        private const val MAX_NOTIFICATION_TIME_DRIFT_MS = 2 * 60 * 1000L
    }

    private val supportedPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    private val serviceScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob()
    )

    private val mediaCorrelationEngine = MediaCorrelationEngine()

    private lateinit var mediaObserver: WhatsAppMediaStoreObserver

    /*
     * Key: notification key + package + sender + notification text
     * Value: the local time at which that notification was processed
     */
    private val recentNotifications = LinkedHashMap<String, Long>()

    private val database by lazy {
        AppDatabase.getDatabase(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()

        Log.d(TAG, "NotificationService created — sender-safe correlation enabled")

        mediaObserver = WhatsAppMediaStoreObserver(
            context = applicationContext,
            scope = serviceScope
        ) { detectedMedia ->

            Log.d(
                TAG,
                "➡️ Observer callback received: " +
                        "name=${detectedMedia.displayName}, " +
                        "type=${detectedMedia.kind}, " +
                        "path=${detectedMedia.localPath}"
            )

            try {
                Log.d(
                    TAG,
                    "➡️ Calling mediaCorrelationEngine.addMedia()"
                )

                mediaCorrelationEngine.addMedia(detectedMedia)

                Log.d(
                    TAG,
                    "✅ mediaCorrelationEngine.addMedia() completed"
                )

            } catch (exception: CancellationException) {
                throw exception

            } catch (exception: Exception) {
                Log.e(
                    TAG,
                    "❌ mediaCorrelationEngine.addMedia() failed for " +
                            detectedMedia.displayName,
                    exception
                )
            }
        }

        mediaObserver.register()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()

        Log.d(TAG, "✅ Notification listener connected")

        if (::mediaObserver.isInitialized) {
            mediaObserver.register()
        }
    }

    private fun resolveMessageDisplayTime(
        sbn: StatusBarNotification
    ): Long {

        val extras = sbn.notification.extras

        /*
         * WhatsApp usually stores the real message timestamp inside
         * Notification.MessagingStyle messages.
         *
         * This timestamp remains the original message time even when
         * WhatsApp or MIUI reposts an old active notification.
         */
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                val messageBundles =
                    extras.getParcelableArray(
                        Notification.EXTRA_MESSAGES
                    )

                if (messageBundles != null) {
                    val messages =
                        Notification.MessagingStyle.Message
                            .getMessagesFromBundleArray(
                                messageBundles
                            )

                    val latestMessageTime =
                        messages
                            .map { message ->
                                message.timestamp
                            }
                            .filter { timestamp ->
                                timestamp > 0L
                            }
                            .maxOrNull()

                    if (latestMessageTime != null) {
                        return latestMessageTime
                    }
                }

            } catch (exception: Exception) {
                Log.w(
                    TAG,
                    "Could not read MessagingStyle timestamp",
                    exception
                )
            }
        }

        /*
         * Secondary fallback.
         */
        val notificationWhen =
            sbn.notification.`when`

        if (notificationWhen > 0L) {
            return notificationWhen
        }

        /*
         * Last fallback only.
         */
        return sbn.postTime
            .takeIf { it > 0L }
            ?: System.currentTimeMillis()
    }

    override fun onNotificationPosted(
        sbn: StatusBarNotification
    ) {
        super.onNotificationPosted(sbn)

        val packageName = sbn.packageName

        if (packageName !in supportedPackages) {
            return
        }

        val isGroupSummary =
            (sbn.notification.flags and
                    Notification.FLAG_GROUP_SUMMARY) != 0

        if (isGroupSummary) {
            Log.d(
                TAG,
                "Ignored WhatsApp group-summary notification"
            )
            return
        }

        val extras = sbn.notification.extras

        /*
         * TITLE_BIG is preferred because some Xiaomi/MIUI builds put the
         * cleaner chat title there. The normalization function also removes
         * prefixes such as "WA Business:".
         */
        val rawSenderName = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG),
            extras.getCharSequence(Notification.EXTRA_TITLE),
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
        )

        if (rawSenderName.isNullOrBlank()) {
            Log.d(TAG, "Notification ignored: sender is empty")
            return
        }

        val senderName =
            normalizeWhatsAppChatTitle(rawSenderName)

        val notificationText = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
        )

        if (notificationText.isNullOrBlank()) {
            Log.d(
                TAG,
                "Notification ignored: text is empty, sender=$senderName"
            )
            return
        }

        // Time used only to correlate the notification with the media file.
        val correlationTime =
            resolveNotificationTime(sbn)

        // Time used to order chats/messages in the UI.
        // postTime represents when Android posted this notification.
        val displayTime =
            resolveMessageDisplayTime(sbn)

        if (
            isDuplicateNotification(
                notificationKey = sbn.key,
                packageName = packageName,
                senderName = senderName,
                messageText = notificationText,
                messageTime = displayTime
            )
        ) {
            Log.d(
                TAG,
                "♻️ Duplicate notification blocked: " +
                        "$senderName — $notificationText"
            )
            return
        }

        val mediaKind =
            detectMediaKindFromNotification(notificationText)

        Log.d(
            TAG,
            "📨 WhatsApp notification received: " +
                    "package=$packageName, " +
                    "sender=$senderName, " +
                    "text=$notificationText, " +
                    "kind=${mediaKind ?: "TEXT"}, " +
                    "correlationTime=$correlationTime, " +
                    "displayTime=$displayTime, " +
                    "postTime=${sbn.postTime}, " +
                    "key=${sbn.key}"
        )

        if (mediaKind == null) {
            saveTextMessage(
                senderName = senderName,
                messageText = notificationText,
                receivedAt = displayTime
            )
        } else {
            saveMediaMessage(
                senderName = senderName,
                messageText = notificationText,
                mediaKind = mediaKind,
                correlationTime = correlationTime,
                receivedAt = displayTime,
                notificationKey = sbn.key
            )
        }
    }

    /**
     * Removes MIUI/WhatsApp prefixes and WhatsApp message-count suffixes.
     */
    private fun normalizeWhatsAppChatTitle(
        rawTitle: String
    ): String {

        val appPrefix = Regex(
            pattern = """^\s*(?:WA\s+Business|WhatsApp\s+Business|WhatsApp)\s*:\s*""",
            option = RegexOption.IGNORE_CASE
        )

        val messageCountSuffix = Regex(
            pattern = """\s*\(\s*\p{Nd}+\s+(?:messages?|رسائل|رسالة)\s*\)\s*$""",
            option = RegexOption.IGNORE_CASE
        )

        return rawTitle
            .replace(appPrefix, "")
            .replace(messageCountSuffix, "")
            .trim()
    }

    /**
     * Uses notification.when only when it is close to the actual post time.
     * Otherwise postTime is safer for media correlation.
     */
    private fun resolveNotificationTime(
        sbn: StatusBarNotification
    ): Long {
        val now = System.currentTimeMillis()

        val postTime =
            sbn.postTime.takeIf { it > 0L } ?: now

        val notificationWhen =
            sbn.notification.`when`

        return if (
            notificationWhen > 0L &&
            abs(notificationWhen - postTime) <=
            MAX_NOTIFICATION_TIME_DRIFT_MS
        ) {
            notificationWhen
        } else {
            postTime
        }
    }

    /**
     * Saves a normal WhatsApp text notification immediately.
     */
    private fun saveTextMessage(
        senderName: String,
        messageText: String,
        receivedAt: Long
    ) {
        val senderForSave = senderName
        val textForSave = messageText
        val timeForSave = receivedAt

        serviceScope.launch {
            val deletedMessage = DeletedMessage(
                senderName = senderForSave,
                messageText = textForSave,
                timestamp = timeForSave,
                messageType = "Text",
                mediaFilePath = null,
                isDeleted = false,
                isViewOnce = false
            )

            insertMessage(
                message = deletedMessage,
                successLog =
                    "✅ Text message saved: sender=$senderForSave"
            )
        }
    }

    /**
     * Waits for WhatsAppMediaStoreObserver to copy the corresponding file.
     * All values are copied into local immutable variables before launching
     * the coroutine, so a later notification cannot replace the sender name.
     */
    private fun saveMediaMessage(
        senderName: String,
        messageText: String,
        mediaKind: MediaKind,
        correlationTime: Long,
        receivedAt: Long,
        notificationKey: String
    ) {
        val senderForMatch = senderName
        val textForMatch = messageText
        val kindForMatch = mediaKind
        val timeForMatch = correlationTime
        val baseDisplayTime = receivedAt
        val keyForMatch = notificationKey

        serviceScope.launch {
            Log.d(
                TAG,
                "🔎 Waiting for ${kindForMatch.name} media: " +
                        "sender=$senderForMatch, " +
                        "notificationTime=$timeForMatch, " +
                        "key=$keyForMatch"
            )

            val timeout = when (kindForMatch) {
                MediaKind.GIF -> GIF_MATCH_TIMEOUT_MS
                else -> MEDIA_MATCH_TIMEOUT_MS
            }

            val matchedMedia =
                mediaCorrelationEngine.awaitMatch(
                    expectedKind = kindForMatch,
                    notificationTime = timeForMatch,
                    sender = senderForMatch,
                    timeoutMs = timeout
                )

            /*
             * Keep correlation time separate from UI ordering time.
             * A media notification may contain an older notification.when,
             * while the file is detected later. Using the latest real event
             * time keeps a newly arrived voice at the top of the chat list.
             */
            val timeForSave =
                if (matchedMedia != null) {
                    maxOf(
                        baseDisplayTime,
                        matchedMedia.detectedAt
                    )
                } else {
                    baseDisplayTime
                }

            val deletedMessage = DeletedMessage(
                senderName = senderForMatch,
                messageText = textForMatch,
                timestamp = timeForSave,
                messageType = kindForMatch.name,
                mediaFilePath = matchedMedia?.localPath,
                isDeleted = false,
                isViewOnce = false
            )

            if (matchedMedia != null) {
                val differenceMs =
                    matchedMedia.detectedAt - timeForMatch

                Log.d(
                    TAG,
                    "✅ ${kindForMatch.name} correlation completed: " +
                            "sender=$senderForMatch, " +
                            "file=${matchedMedia.displayName}, " +
                            "difference=${differenceMs}ms, " +
                            "savedTimestamp=$timeForSave"
                )

                insertMessage(
                    message = deletedMessage,
                    successLog =
                        "✅ ${kindForMatch.name} matched and saved: " +
                                "sender=$senderForMatch, " +
                                "file=${matchedMedia.localPath}"
                )
            } else {
                insertMessage(
                    message = deletedMessage,
                    successLog =
                        "⚠️ ${kindForMatch.name} notification saved " +
                                "without matched media: " +
                                "sender=$senderForMatch"
                )
            }
        }
    }

    /**
     * Inserts a message into the Room database.
     */
    private suspend fun insertMessage(
        message: DeletedMessage,
        successLog: String
    ) {
        try {
            database.messageDao().insertMessage(message)
            Log.d(TAG, successLog)

        } catch (exception: CancellationException) {
            throw exception

        } catch (exception: Exception) {
            Log.e(
                TAG,
                "❌ Database insertion failed: ${exception.message}",
                exception
            )
        }
    }

    /**
     * Determines the expected media type from WhatsApp notification text.
     */
    private fun detectMediaKindFromNotification(
        messageText: String
    ): MediaKind? {
        val text = messageText
            .trim()
            .lowercase(Locale.ROOT)

        return when {
            text.contains("gif") ||
                    text.contains("صورة متحركة") -> {
                MediaKind.GIF
            }

            text.contains("voice message") ||
                    text.contains("voice note") ||
                    text.contains("audio") ||
                    text.contains("رسالة صوتية") ||
                    text.contains("مقطع صوتي") ||
                    text.contains("صوتي") ||
                    text.contains("🎤") -> {
                MediaKind.VOICE
            }

            text.contains("video") ||
                    text.contains("فيديو") ||
                    text.contains("🎥") -> {
                MediaKind.VIDEO
            }

            text.contains("photo") ||
                    text.contains("image") ||
                    text.contains("media") ||
                    text.contains("picture") ||
                    text.contains("sticker") ||
                    text.contains("صورة") ||
                    text.contains("وسائط") ||
                    text.contains("ملصق") ||
                    text.contains("📷") ||
                    text.contains("🖼") -> {
                MediaKind.IMAGE
            }

            else -> null
        }
    }

    /**
     * Blocks repeated updates for the same notification for a short period.
     */

    @Synchronized
    private fun isDuplicateNotification(
        notificationKey: String,
        packageName: String,
        senderName: String,
        messageText: String,
        messageTime: Long
    ): Boolean {

        val now =
            System.currentTimeMillis()

        removeOldDeduplicationEntries(now)

        val normalizedSender =
            normalizeText(senderName)

        val normalizedMessage =
            normalizeText(messageText)

        /*
         * The real message time distinguishes two genuine messages that have
         * the same generic text, such as two "Voice message" notifications.
         *
         * But an old reposted notification keeps the same message timestamp,
         * so it is blocked.
         */
        val fingerprint = buildString {
            append(notificationKey)
            append('|')
            append(packageName)
            append('|')
            append(normalizedSender)
            append('|')
            append(normalizedMessage)
            append('|')
            append(messageTime)
        }

        val previousTime =
            recentNotifications[fingerprint]

        if (previousTime != null) {
            return true
        }

        recentNotifications[fingerprint] = now

        return false
    }

    /**
     * Removes expired entries to prevent the map from growing forever.
     */
    private fun removeOldDeduplicationEntries(
        currentTime: Long
    ) {
        val iterator =
            recentNotifications.entries.iterator()

        while (iterator.hasNext()) {
            val entry = iterator.next()

            if (
                currentTime - entry.value >
                DEDUPLICATION_CACHE_AGE_MS
            ) {
                iterator.remove()
            }
        }
    }

    private fun normalizeText(
        value: String
    ): String {
        return value
            .trim()
            .replace(Regex("\\s+"), " ")
            .lowercase(Locale.ROOT)
    }

    /**
     * Returns the first non-null and non-empty CharSequence.
     */
    private fun firstNonBlank(
        vararg values: CharSequence?
    ): String? {
        for (value in values) {
            val text = value
                ?.toString()
                ?.trim()

            if (!text.isNullOrBlank()) {
                return text
            }
        }

        return null
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()

        Log.e(TAG, "⚠️ Notification listener disconnected")
    }

    override fun onDestroy() {
        Log.d(TAG, "NotificationService destroyed")

        if (::mediaObserver.isInitialized) {
            mediaObserver.unregister()
        }

        serviceScope.cancel()

        super.onDestroy()
    }
}
