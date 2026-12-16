package com.lladlam.melox.ui.provider

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.ui.search.SearchBackAction
import com.lladlam.melox.ui.search.SearchScreen

/**
 * Compatibility entry point kept while MeloXApp still references the old name.
 * The provider-specific search UI has been removed: all services render the
 * already-migrated MeloX SearchScreen and only swap the backing data source.
 *
 * Back wiring must be threaded through: without it the search-field back
 * icon is a no-op and the host BackHandler can consume presses forever on
 * a stale action left over from a previous NetEase search.
 */
@Composable
fun ProviderSearchScreen(
    source: MusicSource,
    backClearSignal: MutableState<SearchBackAction> =
        remember { mutableStateOf(SearchBackAction.SwitchToHome) },
    onSearchBackState: (SearchBackAction) -> Unit = {},
    onSearchExit: () -> Unit = {},
) = SearchScreen(
    source = source,
    backClearSignal = backClearSignal,
    onSearchBackState = onSearchBackState,
    onSearchExit = onSearchExit,
)
