package com.example.whatsapprecovery

import android.media.MediaPlayer
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MessageAdapter(private var messagesList: List<DeletedMessage>) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val VIEW_TYPE_RECEIVED = 1
    private val VIEW_TYPE_SENT = 2

    // 🌟 محرك تشغيل الصوت
    private var mediaPlayer: MediaPlayer? = null
    private var currentlyPlayingPath: String? = null
    private var currentPlayingButton: ImageButton? = null

    // 🚀 متغير السرعة
    private var currentPlaybackSpeed = 1.0f

    override fun getItemViewType(position: Int): Int {
        val message = messagesList[position]
        // نعتمد فقط على اسم "Me" لتمييز رسائلك
        return if (message.senderName == "Me") VIEW_TYPE_SENT else VIEW_TYPE_RECEIVED
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == VIEW_TYPE_SENT) {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_right, parent, false)
            SentMessageHolder(view)
        } else {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_left, parent, false)
            ReceivedMessageHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val message = messagesList[position]

        val sdf = SimpleDateFormat("hh:mm a  dd/MM/yyyy", Locale.getDefault())
        val formattedTime = sdf.format(Date(message.timestamp))

        // 🌟 فحص أذكى: يبحث في نوع الرسالة وفي النص نفسه
        val isVoice = message.messageType.contains("Voice", ignoreCase = true) ||
                message.messageText.contains("Voice message", ignoreCase = true) ||
                message.messageText.contains("مقطع صوتي", ignoreCase = true) ||
                message.messageText.contains("رسالة صوتية", ignoreCase = true)


        if (holder is ReceivedMessageHolder) {
            holder.tvTime.text = formattedTime

            // إظهار اسم المرسل دائماً
            holder.tvSenderName.visibility = View.VISIBLE
            holder.tvSenderName.text = message.senderName

            // تمرير زر السرعة (btnSpeed) للدالة
            setupMediaView(isVoice, message, holder.tvMessage, holder.layoutAudio, holder.btnPlay, holder.btnSpeed)

        } else if (holder is SentMessageHolder) {
            holder.tvTime.text = formattedTime

            // تمرير زر السرعة (btnSpeed) للدالة
            setupMediaView(isVoice, message, holder.tvMessage, holder.layoutAudio, holder.btnPlay, holder.btnSpeed)
        }
    }

    // 🎛️ دالة التحكم بالواجهة (تم دمجها وإزالة النسخة المكررة)
    private fun setupMediaView(isVoice: Boolean, message: DeletedMessage, tvMessage: TextView, layoutAudio: LinearLayout, btnPlay: ImageButton, btnSpeed: TextView) {
        if (isVoice) {
            tvMessage.visibility = View.GONE
            layoutAudio.visibility = View.VISIBLE

            if (currentlyPlayingPath == message.mediaFilePath) {
                btnPlay.setImageResource(android.R.drawable.ic_media_pause)
            } else {
                btnPlay.setImageResource(android.R.drawable.ic_media_play)
            }

            // إظهار السرعة الحالية على الزر
            btnSpeed.text = "${currentPlaybackSpeed}x"

            // 🚀 برمجة زر تغيير السرعة
            btnSpeed.setOnClickListener {
                currentPlaybackSpeed = when (currentPlaybackSpeed) {
                    1.0f -> 1.5f
                    1.5f -> 2.0f
                    else -> 1.0f
                }
                btnSpeed.text = "${currentPlaybackSpeed}x"

                // إذا كان الصوت يعمل الآن، قم بتغيير سرعته فوراً (Real-time)
                if (mediaPlayer?.isPlaying == true && currentlyPlayingPath == message.mediaFilePath) {
                    try {
                        mediaPlayer?.playbackParams = mediaPlayer?.playbackParams!!.setSpeed(currentPlaybackSpeed)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }

            // زر التشغيل العادي
            btnPlay.setOnClickListener {
                playAudio(message.mediaFilePath, btnPlay)
            }
        } else {
            layoutAudio.visibility = View.GONE
            tvMessage.visibility = View.VISIBLE
            tvMessage.text = message.messageText
        }
    }

    // 🎵 دالة تشغيل وإيقاف الصوت
    private fun playAudio(path: String?, btnPlay: ImageButton) {
        val context = btnPlay.context

        if (path == null || path.trim().isEmpty()) {
            android.widget.Toast.makeText(context, "❌ المسار مفقود!", android.widget.Toast.LENGTH_LONG).show()
            return
        }

        val file = java.io.File(path)
        if (!file.exists()) {
            android.widget.Toast.makeText(context, "❌ الملف غير موجود!", android.widget.Toast.LENGTH_LONG).show()
            return
        }

        try {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.stop()
                mediaPlayer?.release()
                mediaPlayer = null
                currentPlayingButton?.setImageResource(android.R.drawable.ic_media_play)

                if (currentlyPlayingPath == path) {
                    currentlyPlayingPath = null
                    return
                }
            }

            // تشغيل الصوت الجديد
            mediaPlayer = MediaPlayer().apply {
                setDataSource(path)
                prepare()
                start()
                // 🚀 تطبيق السرعة المحفوظة فوراً مع بداية التشغيل (تمت إضافتها)
                playbackParams = playbackParams.setSpeed(currentPlaybackSpeed)
            }

            btnPlay.setImageResource(android.R.drawable.ic_media_pause)
            currentlyPlayingPath = path
            currentPlayingButton = btnPlay

            mediaPlayer?.setOnCompletionListener {
                btnPlay.setImageResource(android.R.drawable.ic_media_play)
                currentlyPlayingPath = null
            }

        } catch (e: Exception) {
            android.widget.Toast.makeText(context, "❌ فشل التشغيل: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
            e.printStackTrace()
        }
    }

    override fun getItemCount(): Int = messagesList.size

    fun updateData(newMessages: List<DeletedMessage>) {
        messagesList = newMessages
        notifyDataSetChanged()
    }

    fun stopPlayer() {
        mediaPlayer?.release()
        mediaPlayer = null
    }

    // 🌟 ViewHolders (تم إضافة btnSpeed إليهما لكي لا يحدث Crash)
    class ReceivedMessageHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvMessage: TextView = itemView.findViewById(R.id.tvMessageContent)
        val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        val tvSenderName: TextView = itemView.findViewById(R.id.tvSenderName)
        val layoutAudio: LinearLayout = itemView.findViewById(R.id.layoutAudio)
        val btnPlay: ImageButton = itemView.findViewById(R.id.btnPlay)
        val btnSpeed: TextView = itemView.findViewById(R.id.btnSpeed) // 🚀 تم إضافته
    }

    class SentMessageHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val tvMessage: TextView = itemView.findViewById(R.id.tvMessageContent)
        val tvTime: TextView = itemView.findViewById(R.id.tvTime)
        val layoutAudio: LinearLayout = itemView.findViewById(R.id.layoutAudio)
        val btnPlay: ImageButton = itemView.findViewById(R.id.btnPlay)
        val btnSpeed: TextView = itemView.findViewById(R.id.btnSpeed) // 🚀 تم إضافته
    }
}