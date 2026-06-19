package com.example.whatsapprecovery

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

class NotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "BugTracker"

        // Prevent the same WhatsApp notification update from being saved twice.
        private const val DEDUPLICATION_WINDOW_MS = 15_000L

        // Remove old deduplication records after this period.
        private const val DEDUPLICATION_CACHE_AGE_MS = 30_000L

        // How long to wait for MediaStore to report the media file.
        private const val MEDIA_MATCH_TIMEOUT_MS = 20_000L
        private const val GIF_MATCH_TIMEOUT_MS = 25_000L
    }

    private val supportedPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b"
    )

    private val serviceScope = CoroutineScope(
        Dispatchers.IO + SupervisorJob()
    )

    private val mediaCorrelationEngine = MediaCorrelationEngine()

    /*
     * This is the NEW MediaStore observer.
     *
     * Rename the class from my previous code to:
     * WhatsAppMediaStoreObserver
     *
     * This prevents conflict with your existing FileObserver class named:
     * WhatsAppMediaObserver
     */
    private lateinit var mediaObserver: WhatsAppMediaStoreObserver

    /*
     * Key:
     * package + sender + notification text
     *
     * Value:
     * last time this notification was processed
     */
    private val recentNotifications = LinkedHashMap<String, Long>()

    private val database by lazy {
        AppDatabase.getDatabase(applicationContext)
    }

    override fun onCreate() {
        super.onCreate()

        Log.d(TAG, "NotificationService created")

        mediaObserver = WhatsAppMediaStoreObserver(
            context = applicationContext,
            scope = serviceScope
        ) { detectedMedia ->

            mediaCorrelationEngine.addMedia(detectedMedia)

            Log.d(
                TAG,
                "📦 MediaStore detected: " +
                        "${detectedMedia.displayName}, " +
                        "type=${detectedMedia.kind}, " +
                        "path=${detectedMedia.localPath}"
            )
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

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        super.onNotificationPosted(sbn)

        val packageName = sbn.packageName

        // Only process normal WhatsApp and WhatsApp Business.
        if (packageName !in supportedPackages) {
            return
        }

        /*
         * Ignore Android/WhatsApp group-summary notifications.
         *
         * A summary notification can contain text such as:
         * "3 messages from 2 chats"
         * and must not be saved as a real message.
         */
        val isGroupSummary =
            (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0

        if (isGroupSummary) {
            Log.d(
                TAG,
                "Ignored WhatsApp group-summary notification"
            )
            return
        }

        val extras = sbn.notification.extras

        val rawSenderName = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_TITLE),
            extras.getCharSequence(Notification.EXTRA_TITLE_BIG)
        )

        if (rawSenderName.isNullOrBlank()) {
            Log.d(TAG, "Notification ignored: sender is empty")
            return
        }
        val senderName = normalizeWhatsAppChatTitle(rawSenderName)

        val notificationText = firstNonBlank(
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequence(Notification.EXTRA_SUB_TEXT)
        )

    //    if (senderName.isNullOrBlank()) {
    //        Log.d(TAG, "Notification ignored: sender is empty")
    //        return
    //    }

        if (notificationText.isNullOrBlank()) {
            Log.d(
                TAG,
                "Notification ignored: text is empty, sender=$senderName"
            )
            return
        }

        val receivedAt = System.currentTimeMillis()

        if (
            isDuplicateNotification(
                packageName = packageName,
                senderName = senderName,
                messageText = notificationText,
                currentTime = receivedAt
            )
        ) {
            Log.d(
                TAG,
                "♻️ Duplicate notification blocked: " +
                        "$senderName — $notificationText"
            )
            return
        }

        Log.d(
            TAG,
            "📨 WhatsApp notification received: " +
                    "package=$packageName, " +
                    "sender=$senderName, " +
                    "text=$notificationText"
        )

        val mediaKind = detectMediaKindFromNotification(
            notificationText
        )

        if (mediaKind == null) {
            saveTextMessage(
                senderName = senderName,
                messageText = notificationText,
                receivedAt = receivedAt
            )
        } else {
            saveMediaMessage(
                senderName = senderName,
                messageText = notificationText,
                mediaKind = mediaKind,
                receivedAt = receivedAt
            )
        }
    }

    private fun normalizeWhatsAppChatTitle(
        rawTitle: String
    ): String {

        val messageCountSuffix = Regex(
            pattern = """\s*\(\s*\p{Nd}+\s+(?:messages?|رسائل|رسالة)\s*\)\s*$""",
            option = RegexOption.IGNORE_CASE
        )

        return rawTitle
            .replace(messageCountSuffix, "")
            .trim()
    }

    /**
     * Saves a normal WhatsApp text notification immediately.
     */
    private fun saveTextMessage(
        senderName: String,
        messageText: String,
        receivedAt: Long
    ) {
        serviceScope.launch {
            val deletedMessage = DeletedMessage(
                senderName = senderName,
                messageText = messageText,
                timestamp = receivedAt,
                messageType = "Text",
                mediaFilePath = null,
                isDeleted = false,
                isViewOnce = false
            )

            insertMessage(
                message = deletedMessage,
                successLog = "✅ Text message saved: $senderName"
            )
        }
    }

    /**
     * Waits for MediaStoreObserver to detect and copy the corresponding file.
     */
    private fun saveMediaMessage(
        senderName: String,
        messageText: String,
        mediaKind: MediaKind,
        receivedAt: Long
    ) {
        serviceScope.launch {
            Log.d(
                TAG,
                "🔎 Waiting for ${mediaKind.name} media. " +
                        "Sender=$senderName"
            )

            val timeout = when (mediaKind) {
                MediaKind.GIF -> GIF_MATCH_TIMEOUT_MS
                else -> MEDIA_MATCH_TIMEOUT_MS
            }

            val matchedMedia = mediaCorrelationEngine.awaitMatch(
                expectedKind = mediaKind,
                notificationTime = receivedAt,
                timeoutMs = timeout
            )

            val deletedMessage = DeletedMessage(
                senderName = senderName,
                messageText = messageText,
                timestamp = receivedAt,
                messageType = mediaKind.name,
                mediaFilePath = matchedMedia?.localPath,
                isDeleted = false,
                isViewOnce = false
            )

            if (matchedMedia != null) {
                insertMessage(
                    message = deletedMessage,
                    successLog =
                        "✅ ${mediaKind.name} matched and saved: " +
                                matchedMedia.localPath
                )
            } else {
                insertMessage(
                    message = deletedMessage,
                    successLog =
                        "⚠️ ${mediaKind.name} notification saved, " +
                                "but no media file was matched."
                )
            }
        }
    }

    /**
     * Inserts a message into Room database.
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
            /*
             * Check GIF before IMAGE because a GIF can also have
             * an image MIME type.
             */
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
     * Blocks repeated notification updates from WhatsApp.
     */


    @Synchronized
    private fun isDuplicateNotification(
        packageName: String,
        senderName: String,
        messageText: String,
        currentTime: Long
    ): Boolean {
        removeOldDeduplicationEntries(currentTime)

        val normalizedSender = normalizeText(senderName)
        val normalizedMessage = normalizeText(messageText)

        val notificationKey =
            "$packageName|$normalizedSender|$normalizedMessage"

        val previousTime = recentNotifications[notificationKey]

        recentNotifications[notificationKey] = currentTime

        return previousTime != null &&
                currentTime - previousTime <
                DEDUPLICATION_WINDOW_MS
    }

    /**
     * Removes expired entries to prevent the map from growing forever.
     */
    private fun removeOldDeduplicationEntries(
        currentTime: Long
    ) {
        val iterator = recentNotifications.entries.iterator()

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

    private fun normalizeText(value: String): String {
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