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

        if (position > 0 && messageList[position - 1].senderName == currentItem.senderName) {
            holder.tvSender.visibility = View.GONE
        } else {
            holder.tvSender.visibility = View.VISIBLE
            holder.tvSender.text = currentItem.senderName
        }

        holder.tvMessageText.text = currentItem.messageText
        holder.tvTimestamp.text = dateFormat.format(Date(currentItem.timestamp))
        holder.tvDeletedTag.visibility = if (currentItem.isDeleted) View.VISIBLE else View.GONE

        val filePath = currentItem.mediaFilePath
        val messageText = currentItem.messageText.lowercase()
        val lowerPath = filePath?.lowercase() ?: ""

        // 🌟 التعديل السحري: دمج كل الوسائط البصرية (صور، فيديو، GIF) تحت مظلة Glide
        val isVisualMedia = currentItem.messageType == "imageMessage" ||
                currentItem.messageType == "videoMessage" ||
                lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") ||
                lowerPath.endsWith(".png") || lowerPath.endsWith(".mp4") || // 👈 الـ mp4 موجود هنا الآن
                lowerPath.contains("images") || lowerPath.contains("animated gifs") ||
                messageText.contains("photo") || messageText.contains("صورة") ||
                messageText.contains("gif") || messageText.contains("video") || messageText.contains("فيديو")

        if (isVisualMedia) {
            holder.ivMessageImage.visibility = View.VISIBLE
            if (filePath != null) {
                val file = File(filePath)
                if (file.exists()) {
                    // Glide سيقوم باستخراج الصورة المصغرة للفيديو والـ GIF تلقائياً!
                    Glide.with(context)
                        .load(file)
                        .placeholder(android.R.drawable.ic_menu_gallery)
                        .error(android.R.drawable.ic_menu_report_image)
                        .into(holder.ivMessageImage)

                    holder.ivMessageImage.setOnClickListener {
                        val mimeType = if (lowerPath.endsWith(".mp4")) "video/*" else "image/*"
                        openFile(context, file, mimeType)
                    }
                } else {
                    holder.ivMessageImage.setImageResource(android.R.drawable.ic_menu_help)
                    holder.ivMessageImage.setOnClickListener {
                        Toast.makeText(context, "Media file not found on device storage.", Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                holder.ivMessageImage.setImageResource(android.R.drawable.ic_menu_camera)
            }
        } else {
            holder.ivMessageImage.visibility = View.GONE
        }

        // --- 📹 إظهار زر تشغيل الفيديو فقط إذا كان الملف mp4 ---
        val isVideo = currentItem.messageType == "videoMessage" || lowerPath.endsWith(".mp4")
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

        // --- 🎙️ معالجة الفويس نوت ---
        val isVoiceType = currentItem.messageType == "audioMessage" ||
                messageText.contains("voice") || messageText.contains("رسالة") ||
                messageText.contains("🎙️") || messageText.contains("ptt") ||
                lowerPath.contains("voice") || lowerPath.endsWith(".opus")

        if (isVoiceType) {
            holder.btnPlayAudio.visibility = View.VISIBLE

            if (currentPlayingPosition == position) {
                holder.btnPlayAudio.setImageResource(if (isPaused) R.drawable.ic_play else R.drawable.ic_pause)
                holder.tvAudioSpeed.text = "${currentSpeed}x"
                holder.tvAudioSpeed.visibility = View.VISIBLE
            } else {
                holder.btnPlayAudio.setImageResource(R.drawable.ic_play)
                holder.tvAudioSpeed.visibility = View.GONE
            }

            holder.btnPlayAudio.setOnClickListener {
                if (filePath != null) {
                    playAudio(context, filePath, position)
                } else {
                    Toast.makeText(context, "Audio file not backed up yet.", Toast.LENGTH_SHORT).show()
                }
            }

            holder.tvAudioSpeed.setOnClickListener {
                changeSpeed()
            }
        } else {
            holder.btnPlayAudio.visibility = View.GONE
            holder.tvAudioSpeed.visibility = View.GONE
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
                        notifyDataSetChanged()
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
        notifyDataSetChanged()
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