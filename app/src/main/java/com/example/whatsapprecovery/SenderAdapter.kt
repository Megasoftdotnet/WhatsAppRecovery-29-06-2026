package com.example.whatsapprecovery

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SenderAdapter(
    private var allChats: List<DeletedMessage>, // Holds the master list
    private val onItemClick: (DeletedMessage) -> Unit,
    private val onItemLongClick: (DeletedMessage) -> Unit // 🌟 Added for Long-Press Delete
) : RecyclerView.Adapter<SenderAdapter.SenderViewHolder>() {

    // This list will change dynamically as the user types in the Search Bar
    private var filteredChats: List<DeletedMessage> = allChats

    class SenderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvSenderName: TextView = view.findViewById(R.id.tvSenderName)
        val tvLastMessage: TextView = view.findViewById(R.id.tvLastMessage)
        val tvTime: TextView = view.findViewById(R.id.tvLastMessageTime)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SenderViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_sender, parent, false)
        return SenderViewHolder(view)
    }

    override fun onBindViewHolder(holder: SenderViewHolder, position: Int) {
        val chat = filteredChats[position]
        holder.tvSenderName.text = chat.senderName

        val previewText = when (chat.messageType?.uppercase(Locale.ROOT)) {
            "VOICE", "AUDIO" -> "🎙️ Voice message"
            "IMAGE" -> "🖼️ Photo"
            "VIDEO" -> "📹 Video"
            else -> chat.messageText
        }
        holder.tvLastMessage.text = previewText
        holder.tvTime.text = formatTime(chat.timestamp)

        // Standard tap opens conversation
        holder.itemView.setOnClickListener { onItemClick(chat) }

        // 🌟 Long tap triggers the delete confirmation
        holder.itemView.setOnLongClickListener {
            onItemLongClick(chat)
            true // Tells Android we handled the long-press event
        }
    }

    override fun getItemCount(): Int = filteredChats.size

    // Updates the master dataset when database emissions occur
    fun updateData(newChats: List<DeletedMessage>) {
        this.allChats = newChats
        this.filteredChats = newChats
        notifyDataSetChanged()
    }

    // 🔍 FEATURE 1 ENGINE: Filters the rows in real-time based on search input
    fun filter(query: String) {
        filteredChats = if (query.isEmpty()) {
            allChats
        } else {
            allChats.filter {
                it.senderName.contains(query, ignoreCase = true) ||
                        it.messageText.contains(query, ignoreCase = true)
            }
        }
        notifyDataSetChanged()
    }

    private fun formatTime(timestamp: Long): String {
        return try {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            sdf.format(Date(timestamp))
        } catch (e: Exception) { "" }
    }
}