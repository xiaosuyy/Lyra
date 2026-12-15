package com.lladlam.melox.ui.messages

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * App-level unread private-message count for the Home tab/rail badge.
 *
 * Real source only: [MessagesScreen] publishes the sum of contact
 * unreadCounts it actually loaded (minus locally cleared conversations).
 * No polling is added here, so before the messages page has loaded once
 * the badge stays hidden (0) rather than showing a fabricated number.
 * Account switches reset it via [clear] from the messages page.
 */
object MeloXMessagesUnreadStore {
    var unreadCount by mutableIntStateOf(0)
        private set

    fun publish(count: Int) {
        unreadCount = count.coerceAtLeast(0)
    }

    fun clear() {
        unreadCount = 0
    }
}
