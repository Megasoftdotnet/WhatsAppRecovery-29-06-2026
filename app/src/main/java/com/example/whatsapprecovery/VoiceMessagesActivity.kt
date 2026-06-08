package com.example.whatsapprecovery

import android.os.Bundle
import android.widget.CheckBox
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class VoiceMessagesActivity : AppCompatActivity() {

    private lateinit var messageAdapter: MessageAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var cbShowUnDeletedVoice: CheckBox
    private var observationJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_voice_messages)

        cbShowUnDeletedVoice = findViewById(R.id.cbShowUnDeletedVoice)
        recyclerView = findViewById(R.id.rvVoiceMessages)
        recyclerView.layoutManager = LinearLayoutManager(this)
        messageAdapter = MessageAdapter(emptyList())
        recyclerView.adapter = messageAdapter

        cbShowUnDeletedVoice.setOnCheckedChangeListener { _, _ ->
            startObservingVoiceMessages()
        }

        startObservingVoiceMessages()
    }

    private fun startObservingVoiceMessages() {
        observationJob?.cancel()
        observationJob = lifecycleScope.launch {
            val database = AppDatabase.getDatabase(applicationContext)
            val voiceFlow = database.messageDao().getVoiceMessagesFlow(if (cbShowUnDeletedVoice.isChecked) 1 else 0)
            
            voiceFlow.collectLatest { messages ->
                messageAdapter.updateData(messages)
            }
        }
    }
}