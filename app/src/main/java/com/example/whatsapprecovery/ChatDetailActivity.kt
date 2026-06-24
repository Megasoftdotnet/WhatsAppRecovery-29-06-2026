package com.example.whatsapprecovery

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.io.File
import java.net.URLEncoder

class ChatDetailActivity : AppCompatActivity() {

    private lateinit var messageAdapter: MessageAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var tvChatTitle: TextView
    private lateinit var etMessageInput: EditText
    private lateinit var btnSendText: ImageButton
    private lateinit var btnRecordVoice: ImageButton

    private var mediaRecorder: MediaRecorder? = null
    private var audioFile: File? = null
    private var recordingStartTime: Long = 0
    private val RECORD_AUDIO_REQUEST_CODE = 101

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_chat_detail)

        val senderName = intent.getStringExtra("SENDER_NAME") ?: "Chat"
        val showAll = if (intent.getBooleanExtra("SHOW_ALL", true)) 1 else 0
        
        tvChatTitle = findViewById(R.id.tvChatTitle)
        tvChatTitle.text = "Chat: $senderName"

        etMessageInput = findViewById(R.id.etMessageInput)
        btnSendText = findViewById(R.id.btnSendText)
        btnRecordVoice = findViewById(R.id.btnRecordVoice)

        btnSendText.setOnClickListener {
            val text = etMessageInput.text.toString().trim()
            if (text.isNotEmpty()) {
                openWhatsAppChat(senderName, text)
                etMessageInput.text.clear()
            }
        }

        btnRecordVoice.setOnTouchListener { _, event ->
            val senderName = intent.getStringExtra("SENDER_NAME") ?: "Chat"
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    if (checkPermissions()) {
                        startRecording()
                        recordingStartTime = System.currentTimeMillis()
                        Toast.makeText(this, "Recording started...", Toast.LENGTH_SHORT).show()
                        btnRecordVoice.setColorFilter(ContextCompat.getColor(this, android.R.color.holo_green_dark))
                    } else {
                        requestPermissions()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val recordingDuration = System.currentTimeMillis() - recordingStartTime
                    btnRecordVoice.setColorFilter(ContextCompat.getColor(this, android.R.color.holo_red_dark))
                    
                    if (recordingDuration < 1000) {
                        stopRecording()
                        audioFile?.delete()
                        Toast.makeText(this, "Recording too short", Toast.LENGTH_SHORT).show()
                    } else {
                        stopRecording()
                        if (audioFile != null && audioFile!!.exists()) {
                            saveSentVoiceToDatabase(senderName, audioFile!!.absolutePath)
                            shareToWhatsApp(audioFile!!)
                        }
                    }
                }
            }
            true
        }
        
        recyclerView = findViewById(R.id.rvChatMessages)
        recyclerView.layoutManager = LinearLayoutManager(this)
        messageAdapter = MessageAdapter(emptyList()) { message ->
            showDeleteMessageDialog(message)
        }
        recyclerView.adapter = messageAdapter

        lifecycleScope.launch {
            val database = AppDatabase.getDatabase(applicationContext)
            database.messageDao().getMessagesForSenderFlow(senderName, showAll).collectLatest { messages ->
                messageAdapter.updateData(messages)
                if (messages.isNotEmpty()) {
                    recyclerView.scrollToPosition(messages.size - 1)
                }
            }
        }
    }

    private fun showDeleteMessageDialog(message: DeletedMessage) {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Delete Message")
            .setMessage("Are you sure you want to delete this recovered item?")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val database = AppDatabase.getDatabase(applicationContext)
                    database.messageDao().deleteMessageById(message.id)
                    
                    // Also delete the physical file if it exists
                    message.mediaFilePath?.let { path ->
                        val file = File(path)
                        if (file.exists()) {
                            file.delete()
                        }
                    }

                    launch(Dispatchers.Main) {
                        Toast.makeText(this@ChatDetailActivity, "Item deleted", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun checkPermissions(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermissions() {
        ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), RECORD_AUDIO_REQUEST_CODE)
    }

    private fun startRecording() {
        try {
            val outputDir = File(getExternalFilesDir(null), "RecoveredMedia/SentVoices")
            if (!outputDir.exists()) outputDir.mkdirs()
            
            audioFile = File(outputDir, "VOICE_${System.currentTimeMillis()}.m4a")
            
            mediaRecorder = MediaRecorder(this).apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setOutputFile(audioFile?.absolutePath)
                prepare()
                start()
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Recording failed: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopRecording() {
        try {
            mediaRecorder?.apply {
                stop()
                release()
            }
            mediaRecorder = null
        } catch (e: Exception) {
            mediaRecorder = null
        }
    }

    private fun saveSentVoiceToDatabase(sender: String, filePath: String) {
        lifecycleScope.launch {
            val database = AppDatabase.getDatabase(applicationContext)

            // ✅ تم تمرير الـ 8 حقول بالكامل وبالأسماء الصحيحة لمنع خطأ الـ No value passed
            val sentMessage = DeletedMessage(
                id = 0, // الـ Room بتعملّه Auto-generate تلقائياً
                senderName = "$sender:Me",
                messageText = "🎙️ Voice message (Sent)",
                timestamp = System.currentTimeMillis(),
                messageType = "audioMessage", // 👈 هيدا هو السطر اللي كان ناقص وحلّ المشكلة!
                mediaFilePath = filePath,
                isDeleted = false, // ممرقة كـ Boolean مطابقاً للـ Entity الجديد
                isViewOnce = false
            )
            database.messageDao().insertMessage(sentMessage)
        }
    }

    private fun shareToWhatsApp(file: File) {
        try {
            val contentUri: Uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val shareIntent = Intent(Intent.ACTION_SEND)
            shareIntent.type = "audio/*" 
            shareIntent.putExtra(Intent.EXTRA_STREAM, contentUri)
            shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            
            val whatsappInstalled = isPackageInstalled("com.whatsapp")
            val whatsappBusinessInstalled = isPackageInstalled("com.whatsapp.w4b")

            if (whatsappInstalled) {
                shareIntent.`package` = "com.whatsapp"
                startActivity(shareIntent)
            } else if (whatsappBusinessInstalled) {
                shareIntent.`package` = "com.whatsapp.w4b"
                startActivity(shareIntent)
            } else {
                startActivity(Intent.createChooser(shareIntent, "Send Voice Note"))
            }
        } catch (e: Exception) {
            // Ultimate fallback: open chooser without package restriction
            try {
                val contentUri: Uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
                val shareIntent = Intent(Intent.ACTION_SEND)
                shareIntent.type = "audio/*"
                shareIntent.putExtra(Intent.EXTRA_STREAM, contentUri)
                shareIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(Intent.createChooser(shareIntent, "Send Voice Note"))
            } catch (e2: Exception) {
                Toast.makeText(this, "Could not open WhatsApp: ${e2.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun isPackageInstalled(packageName: String): Boolean {
        return try {
            packageManager.getPackageInfo(packageName, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun openWhatsAppChat(name: String, message: String) {
        val finalMessage = message.ifEmpty { "Hi $name, " }
        try {
            val intent = Intent(Intent.ACTION_VIEW)
            intent.data = Uri.parse("whatsapp://send?text=" + URLEncoder.encode(finalMessage, "UTF-8"))
            intent.`package` = "com.whatsapp"
            startActivity(intent)
        } catch (e: Exception) {
            try {
                val intent = Intent(Intent.ACTION_VIEW)
                intent.data = Uri.parse("whatsapp://send?text=" + URLEncoder.encode(finalMessage, "UTF-8"))
                intent.`package` = "com.whatsapp.w4b"
                startActivity(intent)
            } catch (e2: Exception) {
                // If package intent fails, use generic intent
                try {
                    val intent = Intent(Intent.ACTION_VIEW)
                    intent.data = Uri.parse("https://api.whatsapp.com/send?text=" + URLEncoder.encode(finalMessage, "UTF-8"))
                    startActivity(intent)
                } catch (e3: Exception) {
                    Toast.makeText(this, "WhatsApp is not installed.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
