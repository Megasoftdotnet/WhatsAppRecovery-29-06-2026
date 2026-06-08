package com.example.whatsapprecovery

import android.app.Notification
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

class NotificationService : NotificationListenerService() {

    private val TAG = "WhatsAppRecovery"
    private val serviceScope = CoroutineScope(Dispatchers.IO)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)

        if (sbn == null) return

        // 1️⃣ الفلترة: بدنا بس إشعارات الواتساب العادي والـ Business
        val packageName = sbn.packageName
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") return

        val notification = sbn.notification
        val extras = notification.extras ?: return

        // 2️⃣ الحل السحري لمنع ضياع الرسائل (فك دمج الإشعارات المجمّعة Grouped Notifications)
        // بنقرأ الـ MessagingStyle اللي بيحتوي على مصفوفة كل الرسائل المدمجة ورا بعضها
        val messagesBundleArray = extras.getParcelableArray("android.messagingStyle")

        if (messagesBundleArray != null && messagesBundleArray.isNotEmpty()) {
            Log.d(TAG, "Detected grouped messages. Size: ${messagesBundleArray.size}")

            for (bundleObject in messagesBundleArray) {
                val bundle = bundleObject as? Bundle ?: continue

                // ✅ الطريقة البديلة والمضمونة لقط اسم المرسل من الـ Bundle المدمج دغري
                val senderPerson = bundle.getParcelable<android.app.Person>("sender_person")
                val senderName = senderPerson?.name?.toString()
                    ?: bundle.getCharSequence("sender")?.toString()
                    ?: "Unknown Sender"

                // لقط نص الرسالة والـ Timestamp
                val messageText = bundle.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
                val timestamp = bundle.getLong("time")

                // إذا كانت الرسالة ميديا أو نص، ابعتها للمعالجة
                if (messageText.isNotEmpty()) {
                    processIncomingMessage(senderName, messageText, timestamp, packageName)
                }
            }
        } else {
            // 3️⃣ Fallback: إذا كان الإشعار فردي ومش مدمج
            val title = extras.getString(Notification.EXTRA_TITLE) ?: "Unknown Sender"
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
            val timestamp = sbn.postTime

            // فك الاسماء المركبة بقلب الجروبات (مثلاً "Nancy Hakmeh (Group Name)")
            val cleanSenderName = if (title.contains(":")) title.substringBefore(":").trim() else title

            if (text.isNotEmpty() && cleanSenderName != "WhatsApp") {
                processIncomingMessage(cleanSenderName, text, timestamp, packageName)
            }
        }
    }

    private fun processIncomingMessage(senderName: String, text: String, timestamp: Long, packageName: String) {
        serviceScope.launch {
            val lowerText = text.lowercase()
            var localPath: String? = null
            var messageType = "text"

            // 4️⃣ تحديد نوع الميديا بشكل صريح ومنع خلط الفويسات والصور
            val isVoice = lowerText.contains("voice message") || lowerText.contains("رسالة صوتية") || lowerText.contains("🎙️")
            val isImage = lowerText.contains("photo") || lowerText.contains("صورة") || lowerText.contains("📷")
            val isVideo = lowerText.contains("video") || lowerText.contains("فيديو") || lowerText.contains("🎥")

            if (isVoice) {
                messageType = "audioMessage"
                // انتظر ثانية صغيرة ليتخلق ملف الـ opus على مساحة التلفون، وخده فوراً!
                kotlinx.coroutines.delay(1200)
                localPath = fetchLatestMediaFile("WhatsApp Voice Notes", ".opus")
            } else if (isImage) {
                messageType = "imageMessage"
                kotlinx.coroutines.delay(1500)
                localPath = fetchLatestMediaFile("WhatsApp Images", ".jpg")
            } else if (isVideo) {
                messageType = "videoMessage"
                kotlinx.coroutines.delay(2000)
                localPath = fetchLatestMediaFile("WhatsApp Video", ".mp4")
            }

            // 5️⃣ حفظ الرسالة النظيفة 100% بالـ Room Database
            val db = AppDatabase.getDatabase(applicationContext)
            val deletedMessage = DeletedMessage(
                senderName = senderName,
                messageText = text,
                timestamp = if (timestamp > 0) timestamp else System.currentTimeMillis(),
                messageType = messageType,
                localFilePath = localPath,
                isDeleted = 0 // بتصير 1 لما لقطة الـ Delete المعتادة تشتغل عندك
            )

            withContext(Dispatchers.IO) {
                db.messageDao().insertMessage(deletedMessage)
                Log.d(TAG, "Successfully saved $messageType from $senderName. Path: $localPath")
            }
        }
    }

    // دالة ذكية بتجيب آخر فايل ميديا نزل حالاً بالتلفون بدون تخمين بالـ Adapter
    private fun fetchLatestMediaFile(folderName: String, extension: String): String? {
        // 1️⃣ محاولة القراءة من مجلد الواتساب الرسمي (بحال تم تفعيل الصلاحية)
        val whatsappDir = File("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/$folderName")
        val allFiles = mutableListOf<File>()

        if (whatsappDir.exists() && whatsappDir.isDirectory) {
            whatsappDir.walkTopDown().forEach { file ->
                if (file.isFile && file.name.lowercase().endsWith(extension)) {
                    allFiles.add(file)
                }
            }
        }

        // 2️⃣ Fallback: إذا المجلد الرسمي فاضي أو ممنوع الوصول إليه، فتش بقلب مجلد الـ RecoveredMedia تبع تطبيقك
        if (allFiles.isEmpty()) {
            val appMediaDir = File(applicationContext.getExternalFilesDir(null), "RecoveredMedia/$folderName")
            if (appMediaDir.exists() && appMediaDir.isDirectory) {
                appMediaDir.listFiles()?.let { allFiles.addAll(it) }
            }
        }

        // تنقية أحدث ملف نزل بآخر دقيقة
        val latestFile = allFiles.filter { it.name.lowercase().endsWith(extension) }.maxByOrNull { it.lastModified() }

        if (latestFile != null && (System.currentTimeMillis() - latestFile.lastModified()) < 60000) {
            return latestFile.absolutePath
        }
        return null
    }
}