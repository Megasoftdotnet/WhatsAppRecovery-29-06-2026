package com.example.whatsapprecovery

import android.app.Notification
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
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

    companion object {
        // 🛡️ ذاكرة ذكية تمنع تكرار الرسائل كلياً (Deduplication)
        private val processedMessages = mutableSetOf<String>()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)

        if (sbn == null) return

        val packageName = sbn.packageName
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") return

        if (sbn.isOngoing) return
        val notification = sbn.notification ?: return
        if (notification.category == Notification.CATEGORY_CALL) return

        val extras = notification.extras ?: return
        val isViewOnce = extras.getBoolean("is_view_once", false)

        // 🌟 إسم الشات الثابت (للتجميع بالواجهة الرئيسية بشكل مثالي)
        var chatTitle = extras.getString(Notification.EXTRA_TITLE) ?: "WhatsApp"
        
        // 🛡️ تنظيف إسم الشات من عدد الرسائل (مثل: "Group Name (8 messages)") لمنع التكرار وتشتت التجميع
        chatTitle = chatTitle.replace(Regex("\\s\\(\\d+\\s[mM]essages?\\)"), "").trim()

        val fallbackText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""

        val lowerFallback = fallbackText.lowercase()
        if (lowerFallback.contains("new messages") ||
            lowerFallback.contains("رسائل جديدة") ||
            lowerFallback.matches(Regex(".*\\d+.*messages.*")) ||
            fallbackText == "WhatsApp") {
            return
        }

        val messagesBundleArray = extras.getParcelableArray("android.messagingStyle")

        if (messagesBundleArray != null && messagesBundleArray.isNotEmpty()) {
            for (bundleObject in messagesBundleArray) {
                val bundle = bundleObject as? Bundle ?: continue

                val rawMessageText = bundle.get("text")?.toString() ?: ""
                val timestamp = bundle.getLong("time", sbn.postTime)

                if (rawMessageText.isEmpty()) continue

                // 🌟 دمج إسم الشخص مع نص الرسالة فقط (ترك إسم الشات ثابت)
                var finalMessageText = rawMessageText
                val senderPerson = bundle.get("sender_person") as? android.app.Person
                if (senderPerson != null && senderPerson.name != null) {
                    val extractedName = senderPerson.name.toString()
                    if (extractedName != chatTitle) finalMessageText = "$extractedName: $rawMessageText"
                } else {
                    val bundleSender = bundle.get("sender")?.toString()
                    if (bundleSender != null && bundleSender != chatTitle) finalMessageText = "$bundleSender: $rawMessageText"
                }

                // 🛡️ المقارنة الذكية: نستخدم النص الخام والوقت والدردشة لمنع التكرار تماماً حتى لو تغير عنوان الإشعار
                val uniqueKey = "$chatTitle-$timestamp-$rawMessageText"
                if (processedMessages.contains(uniqueKey)) continue

                processedMessages.add(uniqueKey)
                if (processedMessages.size > 1000) processedMessages.clear()

                // إرسال الإسم الثابت + الرسالة المدمجة
                processIncomingMessage(chatTitle, finalMessageText, timestamp, isViewOnce)
            }
        } else {
            var finalMessageText = fallbackText

            // معالجة الجروبات القديمة إذا كانت بصيغة "إسم: رسالة"
            if (finalMessageText.contains(":") && !finalMessageText.startsWith("🎙️")) {
                val split = finalMessageText.split(":", limit = 2)
                val possibleSender = split[0].trim()
                if (possibleSender != chatTitle) {
                    finalMessageText = "$possibleSender: ${split[1].trim()}"
                }
            }

            if (finalMessageText.isNotEmpty()) {
                val uniqueKey = "$chatTitle-${sbn.postTime}-$fallbackText"
                if (!processedMessages.contains(uniqueKey)) {
                    processedMessages.add(uniqueKey)
                    processIncomingMessage(chatTitle, finalMessageText, sbn.postTime, isViewOnce)
                }
            }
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
                delay(4000) // زيادة الانتظار قليلاً لضمان تحميل الملف
                localPath = fetchLatestMediaFile("WhatsApp Voice Notes", ".opus")
            } else if (isImage) {
                messageType = "imageMessage"
                delay(3500)
                localPath = fetchLatestMediaFile("WhatsApp Images", ".jpg")
            } else if (isVideo) {
                messageType = "videoMessage"
                delay(5000)
                localPath = fetchLatestMediaFile("WhatsApp Video", ".mp4")
            }

            if (localPath != null) {
                val folderName = if (isVoice) "WhatsApp Voice Notes" else if (isImage) "WhatsApp Images" else "WhatsApp Video"
                localPath = copyFileToAppStorage(localPath, folderName)
            }

            val db = AppDatabase.getDatabase(applicationContext)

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

    private fun fetchLatestMediaFile(folderName: String, extension: String): String? {
        val pathsToTry = mutableListOf(
            "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/$folderName",
            "/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/$folderName",
            "/storage/emulated/0/WhatsApp/Media/$folderName",
            "/storage/emulated/0/WhatsApp Business/Media/$folderName",
            "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes",
            "/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes"
        )

        val allFiles = mutableListOf<File>()

        for (path in pathsToTry) {
            val dir = File(path)
            if (dir.exists() && dir.isDirectory) {
                try {
                    dir.walkTopDown().forEach { file ->
                        if (file.isFile && file.name.lowercase().endsWith(extension)) {
                            allFiles.add(file)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error walking path $path: ${e.message}")
                }
            }
        }

        // نأخذ أحدث ملف تم تعديله في آخر 5 دقائق
        val latestFile = allFiles.maxByOrNull { it.lastModified() }
        if (latestFile != null && (System.currentTimeMillis() - latestFile.lastModified()) < 300000) {
            return latestFile.absolutePath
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
