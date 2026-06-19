package com.example.whatsapprecovery

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import kotlin.math.abs

class MediaCorrelationEngine {

    private val mutex = Mutex()
    private val recentMedia = ArrayDeque<BackedUpMedia>()
    private val consumedKeys = mutableSetOf<String>()

    suspend fun addMedia(media: BackedUpMedia) {
        mutex.withLock {
            removeOldMediaLocked()
            recentMedia.addLast(media)
        }
    }

    suspend fun awaitMatch(
        expectedKind: MediaKind,
        notificationTime: Long,
        timeoutMs: Long = 20_000L
    ): BackedUpMedia? {

        return withTimeoutOrNull(timeoutMs) {
            while (true) {
                val match = mutex.withLock {
                    removeOldMediaLocked()

                    recentMedia
                        .asSequence()
                        .filter { media ->
                            media.kind == expectedKind &&
                                    media.key !in consumedKeys &&
                                    abs(media.detectedAt - notificationTime) <= 30_000L
                        }
                        .minByOrNull { media ->
                            abs(media.detectedAt - notificationTime)
                        }
                        ?.also { media ->
                            consumedKeys.add(media.key)
                        }
                }

                if (match != null) {
                    return@withTimeoutOrNull match
                }

                delay(250L)
            }

            @Suppress("UNREACHABLE_CODE")
            null
        }
    }

    private fun removeOldMediaLocked() {
        val now = System.currentTimeMillis()

        while (recentMedia.isNotEmpty()) {
            val first = recentMedia.peekFirst() ?: break

            if (now - first.detectedAt <= 60_000L) {
                break
            }

            recentMedia.removeFirst()
            consumedKeys.remove(first.key)
        }
    }
}