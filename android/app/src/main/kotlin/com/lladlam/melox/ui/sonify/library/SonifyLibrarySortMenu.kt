/*
 * Sonify library sort menu (GPL-3.0), adapted for MeloX.
 *
 * Upstream: yos/music/player/ui/pages/library/LibrarySortMenu.kt (master @
 * 209e1aa). Items, ordering, and default/name/song-count +
 * ascending/descending semantics are preserved; presentation goes through
 * the one anchored-menu primitive (MeloXGlassMenu).
 */
package com.lladlam.melox.ui.sonify.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.lladlam.melox.ui.glass.MeloXGlassMenu
import com.lladlam.melox.ui.glass.MeloXGlassMenuItem
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.sonify.AlphabetIndex
import com.lladlam.melox.ui.sonify.IndexedListResult
import com.lladlam.melox.ui.sonify.withNight

internal enum class SonifyLibrarySort {
    Default,
    Name,
    SongCount,
}

internal data class SonifyMenuAction(
    val text: String,
    val onClick: () -> Unit,
)

/**
 * Library list top-right sort menu. Keeps Sonify's "⋯" trigger in the title
 * bar and the same sort dimensions.
 */
@Composable
internal fun SonifyLibrarySortMenuButton(
    selectedSort: () -> Int,
    onSelectSort: (Int) -> Unit,
    descending: () -> Boolean,
    onSelectDescending: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supportsSongCount: Boolean = true,
    /**
     * 自定义排序选项（ordinal to 文案）。歌曲页的排序维度（名称/歌手/时长）
     * 与歌单页（默认/名称/数量）不同，必须由调用方显式给出，避免菜单文案
     * 与实际排序错位。null 时用歌单页默认三项。
     */
    sortOptions: List<Pair<Int, String>>? = null,
    leadingAction: SonifyMenuAction? = null,
    leadingActions: List<SonifyMenuAction> = emptyList(),
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier.padding(end = 10.dp)) {
        Box(
            Modifier
                .size(38.dp)
                .background(
                    (Color.White withNight Color(0xFF1C1C1E)).copy(alpha = 0.28f),
                    CircleShape,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            MeloXSymbolIcon(
                symbol = MeloXSymbol.Ellipsis,
                modifier = Modifier.size(22.dp),
                color = LocalContentColor.current,
            )
        }
        MeloXGlassMenu(
            expanded = expanded,
            items = buildList {
                    leadingAction?.let { add(MeloXGlassMenuItem(it.text, onClick = it.onClick)) }
                    leadingActions.forEach { add(MeloXGlassMenuItem(it.text, onClick = it.onClick)) }
                    if (sortOptions != null) {
                        sortOptions.forEach { (ordinal, label) ->
                            add(MeloXGlassMenuItem(label, checked = selectedSort() == ordinal) {
                                onSelectSort(ordinal)
                            })
                        }
                    } else {
                        add(MeloXGlassMenuItem("默认排序", checked = selectedSort() == SonifyLibrarySort.Default.ordinal) {
                            onSelectSort(SonifyLibrarySort.Default.ordinal)
                        })
                        add(MeloXGlassMenuItem("按名称排序", checked = selectedSort() == SonifyLibrarySort.Name.ordinal) {
                            onSelectSort(SonifyLibrarySort.Name.ordinal)
                        })
                        if (supportsSongCount) {
                            add(MeloXGlassMenuItem("按歌曲数量排序", checked = selectedSort() == SonifyLibrarySort.SongCount.ordinal) {
                                onSelectSort(SonifyLibrarySort.SongCount.ordinal)
                            })
                        }
                    }
                    add(MeloXGlassMenuItem("升序", checked = !descending()) { onSelectDescending(false) })
                    add(MeloXGlassMenuItem("降序", checked = descending()) { onSelectDescending(true) })
            },
            onDismissRequest = { expanded = false },
        )
    }
}

@Composable
internal fun SonifyDetailSortMenuButton(
    sortOptions: List<Pair<Int, String>>,
    selectedSort: Int,
    onSelectSort: (Int) -> Unit,
    descending: Boolean,
    onSelectDescending: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    leadingActionText: String? = null,
    onLeadingAction: (() -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier.padding(end = 10.dp)) {
        Box(
            Modifier
                .size(38.dp)
                .background(
                    (Color.White withNight Color(0xFF1C1C1E)).copy(alpha = 0.28f),
                    CircleShape,
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { expanded = true },
            contentAlignment = Alignment.Center,
        ) {
            MeloXSymbolIcon(
                symbol = MeloXSymbol.Ellipsis,
                modifier = Modifier.size(22.dp),
                color = LocalContentColor.current,
            )
        }
        MeloXGlassMenu(
            expanded = expanded,
            items = buildList {
                    if (leadingActionText != null && onLeadingAction != null) {
                        add(MeloXGlassMenuItem(leadingActionText, onClick = onLeadingAction))
                    }
                    sortOptions.forEach { (ordinal, label) ->
                        add(MeloXGlassMenuItem(label, checked = selectedSort == ordinal) {
                            onSelectSort(ordinal)
                        })
                    }
                    add(MeloXGlassMenuItem("升序", checked = !descending) { onSelectDescending(false) })
                    add(MeloXGlassMenuItem("降序", checked = descending) { onSelectDescending(true) })
            },
            onDismissRequest = { expanded = false },
        )
    }
}

/** Name sort + alphabet groups, mirroring upstream's helper. */
internal fun <T> sonifyAlphabetIndex(
    items: List<T>,
    descending: Boolean,
    isSearching: Boolean,
    keySelector: (T) -> String,
): IndexedListResult<T> {
    if (items.isEmpty()) return IndexedListResult(emptyList(), emptyList(), emptyList())
    val result = AlphabetIndex.build(items = items, descending = descending, nameSelector = keySelector)
    return if (isSearching || result.labels.size < 2) {
        IndexedListResult(result.sortedItems, emptyList(), emptyList())
    } else {
        result
    }
}

internal fun <T> sonifySortAndIndex(
    items: List<T>,
    sortOrdinal: Int,
    descending: Boolean,
    isSearching: Boolean,
    nameSelector: (T) -> String,
    songCountSelector: ((T) -> Int)? = null,
): IndexedListResult<T> {
    if (items.isEmpty()) return IndexedListResult(emptyList(), emptyList(), emptyList())
    return when (sortOrdinal) {
        SonifyLibrarySort.Name.ordinal -> sonifyAlphabetIndex(
            items = items,
            descending = descending,
            isSearching = isSearching,
            keySelector = nameSelector,
        )

        SonifyLibrarySort.SongCount.ordinal -> {
            val comparator = compareBy<T> { songCountSelector?.invoke(it) ?: 0 }
                .thenBy { AlphabetIndex.sortKeyOf(nameSelector(it)) }
            val sorted = if (descending) items.sortedWith(comparator.reversed()) else items.sortedWith(comparator)
            IndexedListResult(sorted, emptyList(), emptyList())
        }

        else -> {
            val sorted = if (descending) items.asReversed() else items
            IndexedListResult(sorted, emptyList(), emptyList())
        }
    }
}
