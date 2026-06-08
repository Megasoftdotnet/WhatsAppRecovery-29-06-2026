package com.example.whatsapprecovery

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class NotificationService : NotificationListenerService() {

    private val TAG = "WhatsAppRecovery"
    private val serviceScope = CoroutineScope(Dispatchers.IO)
    private var voiceObserver: WhatsAppMediaObserver? = null
    private var voiceObserverBusiness: WhatsAppMediaObserver? = null

    companion object {
        private val processedMessages = mutableSetOf<String>()
        private const val CHANNEL_ID = "RecoveryServiceChannel"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(1, getForegroundNotification())
        setupMediaObservers()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "WhatsApp Recovery Service",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(channel)
        }
    }

    private fun getForegroundNotification(): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("WhatsApp Recovery Running")
            .setContentText("Watching for deleted messages and media...")
            .setSmallIcon(android.R.drawable.ic_menu_save)
            .build()
    }

    private fun setupMediaObservers() {
        val paths = listOf(
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes", "WhatsApp Voice Notes"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes", "WhatsApp Voice Notes")
        )

        paths.forEach { (path, folder) ->
            if (File(path).exists()) {
                val observer = WhatsAppMediaObserver(path, folder) { fullPath, _ ->
                    handleMediaDiscovered(fullPath, folder)
                }
                observer.start()
                if (path.contains("com.whatsapp.w4b")) voiceObserverBusiness = observer else voiceObserver = observer
                Log.d(TAG, "Media Observer started for: $path")
            }
        }
    }

    private fun handleMediaDiscovered(fullPath: String, folderName: String) {
        serviceScope.launch {
            delay(1000) // Small delay to ensure file is written
            val savedPath = copyFileToAppStorage(fullPath, folderName)
            if (savedPath != null) {
                val db = AppDatabase.getDatabase(applicationContext)
                val msg = DeletedMessage(
                    senderName = "WhatsApp Media",
                    messageText = "🎙️ New Voice Note Caught",
                    timestamp = System.currentTimeMillis(),
                    messageType = "audioMessage",
                    mediaFilePath = savedPath,
                    isDeleted = false
                )
                db.messageDao().insertMessage(msg)
                Log.d(TAG, "Voice Note captured via Observer: $savedPath")
            }
        }
    }

    override fun onDestroy() {
        voiceObserver?.stop()
        voiceObserverBusiness?.stop()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "Notification Listener Connected! ✅")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.d(TAG, "Notification Listener Disconnected! ❌")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)

        if (sbn == null) return

        val packageName = sbn.packageName
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") return

        // 🚫 بلوك للمكالمات كلياً
        if (sbn.isOngoing == true) return
        val notification = sbn.notification ?: return
        if (notification.category == Notification.CATEGORY_CALL) return

        val extras = notification.extras ?: return
        val isViewOnce = extras.getBoolean("is_view_once", false)

        // 🌟 إسم الشات الثابت والتنظيف من الأرقام (مثل: "Group (8 messages)")
        var chatTitle = extras.getString(Notification.EXTRA_TITLE) ?: "WhatsApp"
        chatTitle = chatTitle.replace(Regex("\\s\\(\\d+\\s[mM]essages?\\)"), "")
            .replace(Regex("\\s\\(\\d+\\sرسائل\\)"), "").trim()

        val fallbackText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        // 🛑 فحص إذا كانت الرسالة "تم حذفها"
        val deletedKeywords = listOf(
            "this message was deleted", "تم حذف هذه الرسالة", 
            "este mensaje fue eliminado", "ce message a été supprimé"
        )
        if (deletedKeywords.any { fallbackText.lowercase().contains(it) }) {
            markLastMessageAsDeleted(chatTitle)
            return
        }

        // 📥 تجميع كل الرسائل بليستة واحدة لمعالجتها
        val messagesToProcess = mutableListOf<Pair<String, Long>>()

        // 1️⃣ المحاولة الأولى: قراءة الـ MessagingStyle (الطريقة الحديثة للجروبات)
        val messagesArray = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messagesArray != null && messagesArray.isNotEmpty()) {
            for (p in messagesArray) {
                val b = p as? Bundle ?: continue
                val text = b.getCharSequence("text")?.toString() ?: ""
                val time = b.getLong("time", sbn.postTime)

                if (text.isEmpty()) continue

                var finalMsg = text
                val senderPerson = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    b.getParcelable("sender_person", android.app.Person::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    b.getParcelable("sender_person")
                }
                
                val senderName = senderPerson?.name?.toString() ?: b.getCharSequence("sender")?.toString()

                if (senderName != null && senderName != chatTitle && senderName != "You" && senderName != "أنت") {
                    finalMsg = "$senderName: $text"
                }
                messagesToProcess.add(Pair(finalMsg, time))
            }
        }
        // 2️⃣ المحاولة الثانية: قراءة الـ InboxStyle (طريقة شاومي البديلة للجروبات)
        else {
            val lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            if (lines != null && lines.isNotEmpty()) {
                for (line in lines) {
                    messagesToProcess.add(Pair(line.toString(), sbn.postTime))
                }
            }
            // 3️⃣ المحاولة الثالثة: النص العادي (للشات الفردي)
            else if (fallbackText.isNotEmpty()) {
                messagesToProcess.add(Pair(fallbackText, sbn.postTime))
            }
        }

        // 🚀 معالجة وفلترة الرسائل اللي جمعناها
        for ((rawText, timestamp) in messagesToProcess) {
            val lowerText = rawText.lowercase()

            // 🚫 فلتر ذكي لتجاهل الملخصات المزعجة
            if (lowerText.contains("new messages") ||
                lowerText.contains("رسائل جديدة") ||
                lowerText.matches(Regex(".*\\d+.*messages.*")) ||
                rawText == "WhatsApp" ||
                lowerText.contains("calling...") ||
                lowerText.contains("ringing...")
            ) {
                continue
            }

            var finalMessageText = rawText

            // تنسيق إسم المرسل للجروبات إذا إجت من الـ Lines
            if (finalMessageText.contains(":") && !finalMessageText.startsWith("🎙️") && !finalMessageText.startsWith("http")) {
                val split = finalMessageText.split(":", limit = 2)
                val possibleSender = split[0].trim()
                if (possibleSender != chatTitle) {
                    finalMessageText = "$possibleSender: ${split[1].trim()}"
                }
            }

            // 🛡️ حماية التكرار الذكية
            val uniqueKey = "$chatTitle-$timestamp-$finalMessageText"
            if (processedMessages.contains(uniqueKey)) continue

            processedMessages.add(uniqueKey)
            if (processedMessages.size > 1000) processedMessages.clear() // تنظيف الذاكرة

            // إرسال الرسالة للداتا بيز
            processIncomingMessage(chatTitle, finalMessageText, timestamp, isViewOnce)
        }
    }

    private fun processIncomingMessage(senderName: String, text: String, timestamp: Long, isViewOnce: Boolean) {
        serviceScope.launch {
            val lowerText = text.lowercase()
            var localPath: String? = null
            var messageType = "text"

            // 🌟 فحص ذكي جداً لتمشيط الميديا بكل الحالات واللغات
            val isVoice = lowerText.contains("🎙️") || lowerText.contains("voice") ||
                    lowerText.contains("صوت") || lowerText.contains("vocal") ||
                    lowerText.contains("audio") || lowerText.contains("ptt")

            val isImage = lowerText.contains("📷") || lowerText.contains("photo") ||
                    lowerText.contains("صورة") || lowerText.contains("image") || isViewOnce

            val isVideo = lowerText.contains("🎥") || lowerText.contains("video") ||
                    lowerText.contains("فيديو")

            if (isVoice) {
                messageType = "audioMessage"
                delay(5000) // زيادة الانتظار لضمان نزول الملف
                localPath = fetchLatestMediaFile("WhatsApp Voice Notes", ".opus") ?: fetchLatestMediaFile("WhatsApp Audio", ".opus")
            } else if (isImage) {
                messageType = "imageMessage"
                delay(4000)
                localPath = fetchLatestMediaFile("WhatsApp Images", ".jpg")
            } else if (isVideo) {
                messageType = "videoMessage"
                delay(6000)
                localPath = fetchLatestMediaFile("WhatsApp Video", ".mp4")
            }

            val db = AppDatabase.getDatabase(applicationContext)

            if (localPath != null) {
                val folderName = if (isVoice) "WhatsApp Voice Notes" else if (isImage) "WhatsApp Images" else "WhatsApp Video"
                localPath = copyFileToAppStorage(localPath, folderName)
            }

            val deletedMessage = DeletedMessage(
                id = 0,
                senderName = senderName,
                messageText = if (isViewOnce) "📸 View Once Media" else text,
                timestamp = if (timestamp > 0) timestamp else System.currentTimeMillis(),
                messageType = messageType,
                mediaFilePath = localPath,
                isDeleted = false,
                isViewOnce = isViewOnce
            )

            withContext(Dispatchers.IO) {
                db.messageDao().insertMessage(deletedMessage)
                Log.d(TAG, "Saved to DB: [$senderName] $text | Type: $messageType")
            }
        }
    }

    private fun markLastMessageAsDeleted(chatTitle: String) {
        serviceScope.launch(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(applicationContext)
            val lastMessage = db.messageDao().getLatestActiveMessageFromSender(chatTitle)
            if (lastMessage != null) {
                db.messageDao().updateMessage(lastMessage.copy(isDeleted = true))
                Log.d(TAG, "Message marked as DELETED for $chatTitle")
            }
        }
    }

    private fun fetchLatestMediaFile(folderName: String, extension: String): String? {
        val pathsToTry = mutableListOf(
            "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/$folderName",
            "/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/$folderName",
            "/storage/emulated/0/WhatsApp/Media/$folderName",
            "/storage/emulated/0/WhatsApp Business/Media/$folderName"
        )
        
        // Add specific voice note subfolder paths if they exist
        if (folderName == "WhatsApp Voice Notes") {
            pathsToTry.add("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes")
            pathsToTry.add("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes")
        }

        val allFiles = mutableListOf<File>()

        for (path in pathsToTry) {
            val dir = File(path)
            if (dir.exists() && dir.isDirectory) {
                try {
                    // Search recursively but limit depth to avoid excessive work
                    dir.walkTopDown().maxDepth(3).forEach { file ->
                        if (file.isFile && file.name.lowercase().endsWith(extension)) {
                            allFiles.add(file)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error walking path $path: ${e.message}")
                }
            }
        }

        // We take the latest modified file within the last 5 minutes (300,000 ms)
        val latestFile = allFiles.maxByOrNull { it.lastModified() }
        if (latestFile != null) {
            val age = System.currentTimeMillis() - latestFile.lastModified()
            if (age < 300000) {
                Log.d(TAG, "Found latest media: ${latestFile.absolutePath} (Age: ${age/1000}s)")
                return latestFile.absolutePath
            } else {
                Log.d(TAG, "Found file but too old: ${latestFile.name} (Age: ${age/1000}s)")
            }
        } else {
            Log.d(TAG, "No files found for $folderName with extension $extension")
        }
        return null
    }

    private fun copyFileToAppStorage(sourcePath: String, folderName: String): String? {
        return try {
            val sourceFile = File(sourcePath)
            if (!sourceFile.exists()) return null

            val targetDir = File(applicationContext.getExternalFilesDir(null), "RecoveredMedia/$folderName")
            if (!targetDir.exists()) targetDir.mkdirs()

            val targetFile = File(targetDir, sourceFile.name)

            if (targetFile.exists() && targetFile.length() == sourceFile.length()) {
                return targetFile.absolutePath
            }

            FileInputStream(sourceFile).use { input ->
                FileOutputStream(targetFile).use { output ->
                    input.copyTo(output)
                }
            }
            targetFile.absolutePath
        } catch (e: Exception) {
            null
        }
    }
}
