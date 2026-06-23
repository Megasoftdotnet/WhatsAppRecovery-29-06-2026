package com.example.whatsapprecovery

import android.R
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

class MediaCorrelationEngine {

    companion object {
        private const val TAG = "BugTracker"

        /*
         * Wait before assigning a media file.
         *
         * On some WhatsApp Business versions, the physical media file
         * appears several seconds before the final notification.
         */
        private const val MATCH_STABILIZATION_MS = 6_000L

        /*
         * A media file may appear shortly before its notification.
         */
        private const val MAX_MEDIA_BEFORE_NOTIFICATION_MS = 10_000L

        /*
         * A media file may appear after its notification, but an old
         * notification must not capture a much newer media file.
         */
        private const val MAX_MEDIA_AFTER_NOTIFICATION_MS = 30_000L

        private const val MEDIA_RETENTION_MS = 120_000L
        private const val CONSUMED_KEY_RETENTION_MS = 120_000L
        private const val POLL_INTERVAL_MS = 250L
    }

    private data class PendingRequest(
        val id: Long,
        val expectedKind: MediaKind,
        val sender: String,
        val notificationTime: Long,
        val expiresAt: Long,
        var matchedMedia: BackedUpMedia? = null
    )

    private data class MatchCandidate(
        val request: PendingRequest,
        val media: BackedUpMedia,
        val timeDifferenceMs: Long,
        val matchesActiveChat: Boolean
    )

    private val mutex = Mutex()

    private val recentMedia =
        ArrayDeque<BackedUpMedia>()

    private val pendingRequests =
        mutableListOf<PendingRequest>()

    /*
     * Key: media unique key
     * Value: time at which it was consumed
     */
    private val consumedKeys =
        mutableMapOf<String, Long>()

    private val requestIdGenerator =
        AtomicLong(0L)

    /**
     * Called when WhatsAppMediaStoreObserver copies a new media file.
     */
    suspend fun addMedia(
        media: BackedUpMedia
    ) {
        mutex.withLock {
            val now = System.currentTimeMillis()

            cleanOldEntriesLocked(now)

            val alreadyQueued =
                recentMedia.any { queuedMedia ->
                    queuedMedia.key == media.key
                }

            val alreadyConsumed =
                consumedKeys.containsKey(media.key)

            if (alreadyQueued || alreadyConsumed) {
                Log.d(
                    TAG,
                    "Duplicate media ignored by correlation engine: " +
                            media.displayName
                )

                return@withLock
            }

            recentMedia.addLast(media)

            Log.d(
                TAG,
                "📥 Media queued for correlation: " +
                        "name=${media.displayName}, " +
                        "kind=${media.kind}, " +
                        "detectedAt=${media.detectedAt}"
            )

            /*
             * This normally does not match immediately because the media
             * must remain queued for MATCH_STABILIZATION_MS.
             */
            matchPendingRequestsLocked(now)
        }
    }

    /**
     * Called for each WhatsApp notification that expects a media file.
     *
     * All pending notifications are compared together, so an older
     * notification cannot simply take the first available file.
     */
    suspend fun awaitMatch(
        expectedKind: MediaKind,
        notificationTime: Long,
        sender: String,
        timeoutMs: Long = 40_000L
    ): BackedUpMedia? {

        val requestCreatedAt =
            System.currentTimeMillis()

        val request = PendingRequest(
            id = requestIdGenerator.incrementAndGet(),
            expectedKind = expectedKind,
            sender = sender,
            notificationTime = notificationTime,
            expiresAt = requestCreatedAt + timeoutMs
        )

        mutex.withLock {
            cleanOldEntriesLocked(requestCreatedAt)

            pendingRequests.add(request)

            Log.d(
                TAG,
                "🔎 Correlation request queued: " +
                        "request=${request.id}, " +
                        "kind=$expectedKind, " +
                        "notificationTime=$notificationTime"
            )

            matchPendingRequestsLocked(requestCreatedAt)
        }

        val timeoutResult =
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val match =
                        mutex.withLock {
                            val now =
                                System.currentTimeMillis()

                            cleanOldEntriesLocked(now)
                            matchPendingRequestsLocked(now)

                            request.matchedMedia
                        }

                    if (match != null) {
                        return@withTimeoutOrNull match
                    }

                    delay(POLL_INTERVAL_MS)
                }

                @Suppress("UNREACHABLE_CODE")
                null
            }

        /*
         * Protect against a match happening at almost exactly the same
         * moment as the timeout.
         */
        val finalResult =
            mutex.withLock {
                val match =
                    timeoutResult ?: request.matchedMedia

                pendingRequests.removeAll { pendingRequest ->
                    pendingRequest.id == request.id
                }

                match
            }

        if (finalResult == null) {
            Log.w(
                TAG,
                "⚠️ Correlation timed out: " +
                        "request=${request.id}, " +
                        "kind=$expectedKind"
            )
        }

        return finalResult
    }

    /**
     * Globally matches pending notifications and media files.
     *
     * Candidate pairs are sorted by the smallest time difference.
     * This means the closest notification gets the media file.
     */
    private fun matchPendingRequestsLocked(
        now: Long
    ) {
        val availableRequests =
            pendingRequests.filter { request ->
                request.matchedMedia == null &&
                        request.expiresAt >= now
            }

        if (availableRequests.isEmpty()) {
            return
        }

        val availableMedia =
            recentMedia.filter { media ->
                media.key !in consumedKeys &&
                        now - media.detectedAt >=
                        MATCH_STABILIZATION_MS
            }

        if (availableMedia.isEmpty()) {
            return
        }

        val candidates =
            mutableListOf<MatchCandidate>()

        for (request in availableRequests) {
            for (media in availableMedia) {
                if (media.kind != request.expectedKind) {
                    continue
                }

                /*
                 * Positive:
                 * media appeared after notification.
                 *
                 * Negative:
                 * media appeared before notification.
                 */
                val mediaTimeDifference =
                    media.detectedAt -
                            request.notificationTime

                val isInsideAllowedWindow =
                    mediaTimeDifference >=
                            -MAX_MEDIA_BEFORE_NOTIFICATION_MS &&
                            mediaTimeDifference <=
                            MAX_MEDIA_AFTER_NOTIFICATION_MS

                if (!isInsideAllowedWindow) {
                    continue
                }

                val matchesActiveChat = 
                    request.sender.equals(ActiveChatTracker.currentChatName, ignoreCase = true)

                candidates.add(
                    MatchCandidate(
                        request = request,
                        media = media,
                        timeDifferenceMs =
                            abs(mediaTimeDifference),
                        matchesActiveChat = matchesActiveChat
                    )
                )
            }
        }

        if (candidates.isEmpty()) {
            return
        }

        /*
         * Choose the best notification/media pair.
         * 
         * 1. Prefer matches that correspond to the currently active chat on screen.
         * 2. Then prefer the smallest time difference.
         * 3. Finally, prefer the newer notification.
         */
        val sortedCandidates =
            candidates.sortedWith(
                compareByDescending<MatchCandidate> {
                    it.matchesActiveChat
                }.thenBy {
                    it.timeDifferenceMs
                }.thenByDescending {
                    it.request.notificationTime
                }
            )

        val matchedRequestIds =
            mutableSetOf<Long>()

        val matchedMediaKeys =
            mutableSetOf<String>()

        for (candidate in sortedCandidates) {
            val request =
                candidate.request

            val media =
                candidate.media

            if (request.id in matchedRequestIds) {
                continue
            }

            if (media.key in matchedMediaKeys) {
                continue
            }

            if (request.matchedMedia != null) {
                continue
            }

            request.matchedMedia = media

            matchedRequestIds.add(request.id)
            matchedMediaKeys.add(media.key)

            consumedKeys[media.key] = now

            val signedDifference =
                media.detectedAt -
                        request.notificationTime

            Log.d(
                TAG,
                "✅ Best media match selected: " +
                        "request=${request.id}, " +
                        "name=${media.displayName}, " +
                        "kind=${media.kind}, " +
                        "difference=${signedDifference}ms"
            )
        }

        /*
         * Remove matched files from the available media queue.
         */
        val mediaIterator =
            recentMedia.iterator()

        while (mediaIterator.hasNext()) {
            val media =
                mediaIterator.next()

            if (media.key in matchedMediaKeys) {
                mediaIterator.remove()
            }
        }

        /*
         * Requests can be removed from the shared queue after assigning
         * the result. awaitMatch() still holds its local request object.
         */
        pendingRequests.removeAll { request ->
            request.id in matchedRequestIds
        }
    }

    private fun cleanOldEntriesLocked(
        now: Long
    ) {
        val mediaIterator =
            recentMedia.iterator()

        while (mediaIterator.hasNext()) {
            val media =
                mediaIterator.next()

            if (
                now - media.detectedAt >
                MEDIA_RETENTION_MS
            ) {
                mediaIterator.remove()
            }
        }

        val consumedIterator =
            consumedKeys.entries.iterator()

        while (consumedIterator.hasNext()) {
            val entry =
                consumedIterator.next()

            if (
                now - entry.value >
                CONSUMED_KEY_RETENTION_MS
            ) {
                consumedIterator.remove()
            }
        }

        pendingRequests.removeAll { request ->
            request.matchedMedia == null &&
                    request.expiresAt < now
        }
    }
}