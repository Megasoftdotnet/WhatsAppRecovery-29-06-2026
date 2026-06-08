package com.example.whatsapprecovery

import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.core.content.FileProvider
import com.bumptech.glide.Glide
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(UnstableApi::class)
class MessageAdapter(private var messageList: List<DeletedMessage>) :
    RecyclerView.Adapter<MessageAdapter.MessageViewHolder>() {

    private var exoPlayer: ExoPlayer? = null
    private val dateFormat = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())

    // تتبع حالة الفويس الحالي
    private var currentPlayingPosition: Int = -1
    private var isPaused: Boolean = false
    private var currentSpeed: Float = 1.0f

    class MessageViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvSender: TextView = itemView.findViewById(R.id.tvSender)
        val tvTimestamp: TextView = itemView.findViewById(R.id.tvTimestamp)
        val tvDeletedTag: TextView = itemView.findViewById(R.id.tvDeletedTag)
        val tvMessageText: TextView = itemView.findViewById(R.id.tvMessageText)
        val btnPlayAudio: ImageButton = itemView.findViewById(R.id.btnPlayAudio)
        val tvAudioSpeed: TextView = itemView.findViewById(R.id.tvAudioSpeed)
        val btnPlayVideo: ImageButton = itemView.findViewById(R.id.btnPlayVideo)
        val ivMessageImage: ImageView = itemView.findViewById(R.id.ivMessageImage)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MessageViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_message, parent, false)
        return MessageViewHolder(view)
    }

    override fun onBindViewHolder(holder: MessageViewHolder, position: Int) {
        val currentItem = messageList[position]
        val context = holder.itemView.context

        // تنسيق ظهور اسم المرسل
        if (position > 0 && messageList[position - 1].senderName == currentItem.senderName) {
            holder.tvSender.visibility = View.GONE
        } else {
            holder.tvSender.visibility = View.VISIBLE
            holder.tvSender.text = currentItem.senderName
        }

        holder.tvMessageText.text = currentItem.messageText
        holder.tvTimestamp.text = dateFormat.format(Date(currentItem.timestamp))
        holder.tvDeletedTag.visibility = if (currentItem.isDeleted) View.VISIBLE else View.GONE

        // 🌟 تعديل مصيري: القراءة من mediaFilePath المطابق للـ Database الجديد
        val filePath = currentItem.mediaFilePath
        val messageText = currentItem.messageText.lowercase()

        // --- 📸 معالجة وعرض الصور ---
        val isImage = currentItem.messageType == "imageMessage" ||
                (filePath != null && (
                        filePath.lowercase().endsWith(".jpg") ||
                                filePath.lowercase().endsWith(".jpeg") ||
                                filePath.lowercase().endsWith(".png") ||
                                filePath.contains("Images", ignoreCase = true)
                        )) || messageText.contains("photo") || messageText.contains("صورة")

        if (isImage) {
            holder.ivMessageImage.visibility = View.VISIBLE
            if (filePath != null) {
                val file = File(filePath)
                if (file.exists()) {
                    // تشغيل الـ Glide السحري لفك حماية الـ Scoped Storage
                    Glide.with(context)
                        .load(file)
                        .placeholder(android.R.drawable.ic_menu_gallery)
                        .error(android.R.drawable.ic_menu_report_image)
                        .into(holder.ivMessageImage)

                    holder.ivMessageImage.setOnClickListener {
                        openFile(context, file, "image/*")
                    }
                } else {
                    // إذا ضرب المسار أو الفايل مش موجود حقيقة
                    holder.ivMessageImage.setImageResource(android.R.drawable.ic_menu_help)
                    holder.ivMessageImage.setOnClickListener {
                        Toast.makeText(context, "Image file not found on device storage.", Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                holder.ivMessageImage.setImageResource(android.R.drawable.ic_menu_camera)
            }
        } else {
            if (currentItem.messageType != "videoMessage") {
                holder.ivMessageImage.visibility = View.GONE
            }
        }

        // --- 🎙️ معالجة الفويس نوت (Play, Pause, Speed) ---
        val isVoiceType = currentItem.messageType == "audioMessage" ||
                messageText.contains("voice") ||
                messageText.contains("رسالة") ||
                messageText.contains("🎙️") ||
                messageText.contains("ptt") ||
                (filePath != null && (filePath.contains("Voice", ignoreCase = true) || filePath.lowercase().endsWith(".opus")))

        if (isVoiceType) {
            holder.btnPlayAudio.visibility = View.VISIBLE
            holder.tvAudioSpeed.visibility = View.VISIBLE // خليه دايماً ظاهر حد كبسة الـ Play للفويسات

            if (currentPlayingPosition == position) {
                // تحديث شكل الكبسة الحالية لايف إذا شغالة أو معمولها Pause
                holder.btnPlayAudio.setImageResource(if (isPaused) R.drawable.ic_play else R.drawable.ic_pause)
                holder.tvAudioSpeed.text = "${currentSpeed}x"
            } else {
                // الكبسات الباقية بتكون كلها على وضع الـ Play الطبيعي وسرعة 1x
                holder.btnPlayAudio.setImageResource(R.drawable.ic_play)
                holder.tvAudioSpeed.text = "1.0x"
            }

            holder.btnPlayAudio.setOnClickListener {
                if (filePath != null) {
                    playAudio(context, filePath, position)
                } else {
                    Toast.makeText(context, "Audio path is empty", Toast.LENGTH_SHORT).show()
                }
            }

            holder.tvAudioSpeed.setOnClickListener {
                if (currentPlayingPosition == position) {
                    changeSpeed()
                } else {
                    Toast.makeText(context, "شغل الفويس أولاً لتعديل سرعته", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            holder.btnPlayAudio.visibility = View.GONE
            holder.tvAudioSpeed.visibility = View.GONE
        }

        // --- 📹 معالجة الفيديوهات ---
        val isVideo = currentItem.messageType == "videoMessage" || (filePath != null && filePath.lowercase().endsWith(".mp4"))
        if (isVideo) {
            holder.btnPlayVideo.visibility = View.VISIBLE
            holder.btnPlayVideo.setOnClickListener {
                if (filePath != null) {
                    openFile(context, File(filePath), "video/*")
                }
            }
        } else {
            holder.btnPlayVideo.visibility = View.GONE
        }
    }

    override fun getItemCount(): Int = messageList.size

    fun updateData(newMessages: List<DeletedMessage>) {
        this.messageList = newMessages
        notifyDataSetChanged()
    }

    private fun playAudio(context: android.content.Context, filePath: String, position: Int) {
        val file = File(filePath)
        if (!file.exists()) {
            Toast.makeText(context, "Audio file not found", Toast.LENGTH_SHORT).show()
            return
        }

        // ⏸️ كبسة الـ Pause والـ Resume الذكية بداخل نفس الفويس
        if (currentPlayingPosition == position) {
            if (exoPlayer?.isPlaying == true) {
                exoPlayer?.pause()
                isPaused = true
            } else {
                exoPlayer?.play()
                isPaused = false
            }
            notifyDataSetChanged()
            return
        }

        // 🎵 إذا نقلنا على فويس جديد، طفّي القديم ونظف الذاكرة
        exoPlayer?.stop()
        exoPlayer?.release()

        currentPlayingPosition = position
        isPaused = false

        exoPlayer = ExoPlayer.Builder(context).build().apply {
            val mediaItem = MediaItem.fromUri(Uri.fromFile(file))
            setMediaItem(mediaItem)
            setPlaybackParameters(PlaybackParameters(currentSpeed))
            prepare()
            play()

            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        currentPlayingPosition = -1
                        isPaused = false
                        release()
                        exoPlayer = null
                        notifyDataSetChanged() // تصفير كبسة الـ Play بعد ما يخلص الفويس
                    }
                }
            })
        }
        notifyDataSetChanged()
    }

    private fun changeSpeed() {
        currentSpeed = when (currentSpeed) {
            1.0f -> 1.5f
            1.5f -> 2.0f
            else -> 1.0f
        }
        exoPlayer?.setPlaybackParameters(PlaybackParameters(currentSpeed))
        notifyDataSetChanged() // تحديث الـ Text View تبع السرعة فوراً على الشاشة
    }

    private fun openFile(context: android.content.Context, file: File, mimeType: String) {
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, "Cannot open file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}