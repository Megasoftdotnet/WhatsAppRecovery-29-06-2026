package com.example.whatsapprecovery

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

class CorrelationEngine(private val context: Context) {

    private val TAG = "CorrelationEngine"
    private val db = AppDatabase.getDatabase(context)
    private val dao = db.messageDao() // استخدام الـ DAO الخاص بك

    suspend fun onFileDropped(fileAbsolutePath: String, folderName: String) = withContext(Dispatchers.IO) {
        val fileTime = System.currentTimeMillis()

        // 1️⃣ تحديد النافذة الزمنية للمطابقة (10 ثوانٍ قبل وصول الملف + ثانيتين احتياط)
        val startTime = fileTime - 10000
        val endTime = fileTime + 2000

        // 2️⃣ البحث في جدول الإشعارات المؤقتة عن إشعار متطابق زمنياً
        val match = dao.findMatchingNotification(startTime, endTime)

        val finalSender: String
        val finalText: String
        val msgType = determineMessageType(fileAbsolutePath)
        val isViewOnce = match?.isViewOnce ?: false

        if (match != null) {
            // ✅ الحالة الأولى: تم العثور على تطابق! ندمج اسم الشخص الحقيقي مع الملف
            finalSender = match.senderName
            finalText = match.textContent

            // استهلاك الإشعار المؤقت وحذفه حتى لا يتكرر مع ملف آخر
            dao.deletePending(match)
            Log.d(TAG, "🎯 Reconciled successfully! Linked file to sender: $finalSender")
        } else {
            // ❌ الحالة الثانية: لم يتم العثور على إشعار (الشاشة كانت مفتوحة داخل واتساب)
            finalSender = "📂 Unassigned Media"
            finalText = when (msgType) {
                "audioMessage" -> "🎙️ Voice Note Caught (Screen open)"
                "imageMessage" -> "📷 Photo Caught (Screen open)"
                "videoMessage" -> "🎥 Video Caught (Screen open)"
                else -> "📂 Media Caught (Screen open)"
            }
            Log.d(TAG, "📭 No matching notification found (Screen likely open). Saving to Unassigned Media.")
        }

        // 3️⃣ نقل الملف وتأمينه داخل مجلد التطبيق الخاص (RecoveredMedia)
        val securePath = copyFileToInternalStorage(fileAbsolutePath, folderName)

        // 4️⃣ كتابة السطر النهائي المكتمل داخل جدول قاعدة البيانات الرئيسي (deleted_messages)
        if (securePath != null) {
            val finalRecord = DeletedMessage(
                id = 0, // الـ Room سيتولى التوليد التلقائي
                senderName = finalSender,
                messageText = finalText,
                timestamp = fileTime,
                messageType = msgType,
                mediaFilePath = securePath,
                isDeleted = false,
                isViewOnce = isViewOnce
            )
            dao.insertMessage(finalRecord)
            Log.d(TAG, "💾 Final message successfully committed to Vault DB for: $finalSender")
        }

        // 5️⃣ تنظيف تلقائي لجدول الـ Pending لحذف الإشعارات القديمة العالقة (أقدم من 45 ثانية)
        dao.purgeExpiredPending(System.currentTimeMillis() - 45000)
    }

    private fun determineMessageType(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".opus") || lower.endsWith(".m4a") -> "audioMessage"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") -> "imageMessage"
            lower.endsWith(".mp4") -> "videoMessage"
            else -> "text"
        }
    }

    private fun copyFileToInternalStorage(sourcePath: String, folder: String): String? {
        return try {
            val srcFile = File(sourcePath)
            if (!srcFile.exists()) return null

            val targetDir = File(context.getExternalFilesDir(null), "RecoveredMedia/$folder")
            if (!targetDir.exists()) targetDir.mkdirs()

            val destFile = File(targetDir, srcFile.name)

            FileInputStream(srcFile).use { input ->
                FileOutputStream(destFile).use { output ->
                    input.copyTo(output)
                }
            }
            destFile.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Failed to copy file: ${e.message}")
            null
        }
    }
}