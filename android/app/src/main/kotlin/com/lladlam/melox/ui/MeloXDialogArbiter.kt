package com.lladlam.melox.ui

import androidx.compose.runtime.mutableStateMapOf

/**
 * Startup / app-root dialog arbiter (2026-12-15 design audit, finding 1).
 *
 * Before this, every app-root dialog composed independently and stacked in
 * creation order: legal consent over the splash, then WebDAV account-change,
 * clipboard and update dialogs covering each other, a foreground clipboard
 * prompt covering a forced update, and the LAN confirmation expiring unseen
 * underneath all of them.
 *
 * Priority (highest first):
 *   legal consent > forced (security) update > WebDAV account change >
 *   LAN confirmation > clipboard together-invite > clipboard link >
 *   normal update.
 *
 * Owners publish whether their dialog is *pending* (state retained even
 * while queued) and only compose/show it when [isTop] is true for their
 * slot. When the top dialog dismisses, the next pending one surfaces.
 *
 * Slots are owned by exactly one writer each:
 *  - [Slot.Legal], [Slot.ClipboardTogether]: MainActivity
 *  - the rest: MeloXApp
 * The LAN confirmation's pending state lives in MeloXLanRuntime; MeloXApp
 * mirrors it into [Slot.Lan] and drives the runtime's display gate from
 * [isTop], so the player-overlay dialog itself needs no arbiter knowledge.
 */
internal object MeloXDialogArbiter {

    enum class Slot(val rank: Int) {
        Legal(0),
        ForcedUpdate(1),
        AccountChange(2),
        Lan(3),
        ClipboardTogether(4),
        // Song/playlist clipboard links share the clipboard tier; they rank
        // just below the together-invite so the two clipboard prompts can
        // never stack (in practice one clipboard text yields only one).
        ClipboardLink(5),
        NormalUpdate(6),
    }

    private val pending = mutableStateMapOf<Slot, Boolean>()

    /** Publish/clear a slot's pending state. Safe to call every recomposition. */
    fun setPending(slot: Slot, isPending: Boolean) {
        if (pending[slot] != isPending) pending[slot] = isPending
    }

    fun isPending(slot: Slot): Boolean = pending[slot] == true

    /** True when [slot] is pending and no higher-priority slot is pending. */
    fun isTop(slot: Slot): Boolean =
        isPending(slot) && Slot.entries.none { it.rank < slot.rank && isPending(it) }

    /** True when any slot above [slot] is pending (this slot must wait). */
    fun hasHigherPending(slot: Slot): Boolean =
        Slot.entries.any { it.rank < slot.rank && isPending(it) }
}
