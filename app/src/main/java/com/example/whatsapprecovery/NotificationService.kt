package com.example.whatsapprecovery

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import kotlin.Pair

class NotificationService : NotificationListenerService() {

    private val tag = "NotificationService"
    private val serviceScope = CoroutineScope(Dispatchers.IO)
    private val mediaObservers = mutableListOf<WhatsAppMediaObserver>()

    override fun onCreate() {
        super.onCreate()
        Log.d(tag, "NotificationService Created")
        setupMediaObservers()
    }


    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val packageName = sbn.packageName

        // فلترة: الاستماع للواتساب العادي والبزنس فقط
        if (packageName != "com.whatsapp" && packageName != "com.whatsapp.w4b") {
            return
        }

        val extras = sbn.notification.extras
        val title = extras.getString(Notification.EXTRA_TITLE)
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

        if (title == null || text == null) return

        // تجاهل إشعارات النظام
        if (title == "WhatsApp" || title.contains("messages") || title.contains("calling")) return

        // استخراج اسم المرسل أو اسم المجموعة
        val cleanTitle = title.substringBefore(" (").substringBefore(":")
        val isViewOnce = text.contains("view once") || text.contains("photo")

        // 🌟 التحديث الجديد: الفحص الذكي لمعرفة ما إذا كانت الرسالة تحتوي على ميديا أم نص فقط
        val isMedia = text.contains("Voice message", ignoreCase = true) ||
                text.contains("Audio", ignoreCase = true) ||
                text.contains("Photo", ignoreCase = true) ||
                text.contains("Video", ignoreCase = true) ||
                text.contains("صورة") || // في حال كان هاتف المرسل بالعربية
                text.contains("مقطع صوتي") ||
                text.contains("فيديو")

        serviceScope.launch {
            try {
                val db = AppDatabase.getDatabase(applicationContext)

                if (isMedia) {
                    // 1️⃣ مسار الميديا: نرسل الإشعار لجدول الـ Pending وننتظر وصول الملف
                    val pendingNotification = PendingNotification(
                        senderName = cleanTitle,
                        textContent = text,
                        timestamp = sbn.postTime,
                        packageName = packageName,
                        isViewOnce = isViewOnce
                    )
                    db.messageDao().insertPending(pendingNotification)
                    Log.d(tag, "📝 Staged Media Notification for: $cleanTitle")
                } else {
                    // 2️⃣ المسار السريع (للنصوص والجروبات): نتجاوز الانتظار ونحفظ الرسالة فوراً في الـ Vault!
                    val textMessage = DeletedMessage(
                        id = 0,
                        senderName = cleanTitle,
                        messageText = text, // في الجروبات، الواتساب يضع اسم الشخص داخل النص تلقائياً
                        timestamp = sbn.postTime,
                        messageType = "text",
                        mediaFilePath = null,
                        isDeleted = false,
                        isViewOnce = false
                    )
                    db.messageDao().insertMessage(textMessage)
                    Log.d(tag, "💬 Saved Text/Group Message directly to Vault for: $cleanTitle")
                }
            } catch (e: Exception) {
                Log.e(tag, "Failed to process notification", e)
            }
        }
    }
    // 🚀 الوظيفة الثانية: تجهيز المراقبة وتوجيه الملفات لمحرك المطابقة (Correlation Engine)
    private fun setupMediaObservers() {
        val paths = listOf(
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Voice Notes", "WhatsApp Voice Notes"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Voice Notes", "WhatsApp Voice Notes"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images", "WhatsApp Images"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Images", "WhatsApp Images"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Video", "WhatsApp Video"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Video", "WhatsApp Video"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Audio", "WhatsApp Audio"),
            Pair("/storage/emulated/0/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Audio", "WhatsApp Audio"),
            )

        val engine = CorrelationEngine(applicationContext)

        paths.forEach { (path, folder) ->
            val dir = File(path)
            if (dir.exists()) {
                val observer = WhatsAppMediaObserver(path, folder) { fullPath, caughtFolder ->
                    // توجيه الملف المكتمل فوراً إلى العقل المدبر ليدمجه مع الاسم
                    serviceScope.launch {
                        Log.d(tag, "📂 File dropped to Engine: $fullPath")
                        engine.onFileDropped(fullPath, caughtFolder)
                    }
                }
                observer.start()
                mediaObservers.add(observer)
                Log.d(tag, "👀 Observer armed for: $folder")
            } else {
                Log.d(tag, "⚠️ Path not found (will be created by WhatsApp later): $path")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // إيقاف المراقبة عند تدمير الخدمة لتوفير البطارية
        mediaObservers.forEach { it.stop() }
        mediaObservers.clear()
        Log.d(tag, "NotificationService Destroyed")
    }
}