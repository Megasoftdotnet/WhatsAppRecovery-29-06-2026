# Implementation Plan - Fix Duplicate Groups and Accessibility Status

The user reported two issues:
1. **Duplicate Groups**: WhatsApp groups appear multiple times in the main list when different people send messages.
2. **Accessibility Status**: The app indicates "Accessibility: Not Working" even when the service is enabled in system settings.

## Proposed Changes

### [Core Logic / Utilities]

Create a centralized normalization utility to ensure consistent chat name processing across the app.

#### [NEW] [WhatsAppChatNormalizer.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/WhatsAppChatNormalizer.kt)

- Extract normalization logic from `MainActivity`, `SenderAdapter`, and `NotificationService`.
- Add specific handling for `: ~ ` separator used in group notifications (e.g., `GroupName: ~ Sender`).
- Handle common WhatsApp patterns like `GroupName (X messages)` and `Sender : GroupName`.

```kotlin
package com.example.whatsapprecovery

import java.util.Locale

object WhatsAppChatNormalizer {
    fun normalize(rawTitle: String): String {
        val appPrefix = Regex(
            pattern = """^\s*(?:WA\s+Business|WhatsApp\s+Business|WhatsApp)\s*:\s*""",
            option = RegexOption.IGNORE_CASE
        )

        val messageCountSuffix = Regex(
            pattern = """\s*\(\s*\p{Nd}+\s+(?:messages?|رسائل|رسالة)[^)]*\)\s*""",
            option = RegexOption.IGNORE_CASE
        )

        var title = rawTitle
            .replace(appPrefix, "")
            .replace(messageCountSuffix, "")
            .trim()

        // Handle "GroupName: ~ Sender" (User's specific issue)
        if (title.contains(": ~ ")) {
            title = title.substringBefore(": ~ ").trim()
        }
        // Handle "Sender : GroupName"
        else if (title.contains(" : ")) {
            title = title.substringAfterLast(" : ").trim()
        }
        // Handle "Sender: GroupName" where sender name is short
        else if (title.contains(":")) {
            val parts = title.split(":")
            if (parts.size > 1 && parts[0].length < parts[1].length) {
                title = parts[1].trim()
            }
        }

        return title.trim()
    }
}
```

---

### [UI Components]

Update UI components to use the new normalizer and improve the accessibility check.

#### [MainActivity.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/MainActivity.kt)

- Use `WhatsAppChatNormalizer.normalize()` in `startObservingSenders`.
- Improve `isAccessibilityServiceRunning`:
    - Use a more reliable check for the "Enabled" status via `Settings.Secure`.
    - Increase the heartbeat threshold from 2 minutes to 10 minutes to avoid false negatives during inactivity.
    - If enabled but no heartbeat, show a "Standby" or "Active" status instead of "Not Working".

#### [SenderAdapter.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/SenderAdapter.kt)

- Use `WhatsAppChatNormalizer.normalize()` in `collapseChatsBySender`.
- Delete the redundant `normalizeSenderName` function.

#### [ChatGrouping.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/ChatGrouping.kt)

- Use `WhatsAppChatNormalizer.normalize()` in `normalizeChatNameForGrouping`.

---

### [Background Services]

#### [NotificationService.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/NotificationService.kt)

- Use `WhatsAppChatNormalizer.normalize()` in `onNotificationPosted` for initial sender name cleaning.
- **Note**: We keep the full name (including sender if it's a group) for now to allow `ChatDetailActivity` to show individual senders, as the DAO already handles prefix matching.

#### [WhatsAppAccessibilityService.kt](file:///C:/Users/User/AndroidStudioProjects/WhatsAppRecovery/app/src/main/java/com/example/whatsapprecovery/WhatsAppAccessibilityService.kt)

- Ensure `updateHeartbeat()` is called on more events to keep it fresh.

## Verification Plan

### Automated Tests
- I will create a unit test `WhatsAppChatNormalizerTest.kt` to verify various group name formats:
    - `Leb suppliers 02 purchases: ~ Abed` -> `Leb suppliers 02 purchases`
    - `Abed : Leb suppliers 02 purchases` -> `Leb suppliers 02 purchases`
    - `My Friend (5 messages)` -> `My Friend`
    - `WA Business: My Friend` -> `My Friend`

### Manual Verification
- Since I cannot use a real WhatsApp account on the provided device, I will verify the logic via:
    - **Unit Tests** for the normalization.
    - **Code Review** for the accessibility check logic.
    - **Log Analysis**: If I can get the device back online, I'll check logs for the heartbeat.
