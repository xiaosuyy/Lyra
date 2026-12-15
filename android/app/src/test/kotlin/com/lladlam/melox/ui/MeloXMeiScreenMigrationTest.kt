package com.lladlam.melox.ui

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloXMeiScreenMigrationTest {
    @Test
    fun albumAndArtistRoutesUseMigratedScreens() {
        val activity = File("src/main/kotlin/com/lladlam/melox/ui/collection/MeloXCollectionDetailActivity.kt").readText()
        val library = File("src/main/kotlin/com/lladlam/melox/ui/library/LibraryScreen.kt").readText()

        assertTrue(activity.contains("MeloXUnifiedAlbumDetailScreen(id, onBack)"))
        assertTrue(activity.contains("MeloXArtistDetailScreen(id, onBack)"))
        assertTrue(library.contains("internal fun MeloXUnifiedProviderAlbumDetailScreen"))
    }

    @Test
    fun searchSongRowsUsePlaylistSwipeActions() {
        val search = File("src/main/kotlin/com/lladlam/melox/ui/search/SearchScreen.kt").readText()

        // 文案已资源化：这里断言的是行为接线与所用资源，而不是中文字面量。
        assertTrue(search.contains("private fun SearchSwipeSongRow"))
        assertTrue(search.split("MeloXSwipeAction(").size >= 4)
        assertTrue(search.contains("R.string.player_play_next"))
        assertTrue(search.contains("R.string.artist_play_later"))
        assertTrue(search.contains("R.string.artist_add_library"))
    }

    @Test
    fun songWikiAccountAndArtistPagesAreWired() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val actions = File("src/main/kotlin/com/lladlam/melox/ui/player/MeloXSongActionsOverlay.kt").readText()
        val account = File("src/main/kotlin/com/lladlam/melox/ui/account/MeloXAccountActivity.kt").readText()
        val artist = File("src/main/kotlin/com/lladlam/melox/ui/collection/MeloXArtistDetailScreen.kt").readText()

        assertTrue(manifest.contains(".ui.song.MeloXSongWikiActivity"))
        assertTrue(actions.contains("MeloXSongWikiActivity.launch(context, song)"))
        assertTrue(account.contains("MeloXGlassSegmentedControl"))
        assertTrue(account.contains("AccountHero"))
        // Artist page migrated to the shared Sonify ArtistDetail (hero
        // reflection + LazyColumn); the route screen only wires data in.
        assertTrue(artist.contains("import com.lladlam.melox.ui.sonify.artist.ArtistDetail"))
        assertTrue(artist.contains("ArtistDetail("))
        val artistDetail = File(
            "src/main/kotlin/com/lladlam/melox/ui/sonify/artist/ArtistDetail.kt",
        ).readText()
        assertTrue(artistDetail.contains("fun ArtistDetail("))
        assertTrue(artistDetail.contains("LazyColumn("))
        assertTrue(artistDetail.contains("ArtistHeroBakeRecipeVersion"))
    }

    @Test
    fun podcastUsesMeiLayoutAndSharedDirectRoute() {
        val podcast = File("src/main/kotlin/com/lladlam/melox/ui/podcast/MeloXPodcastScreens.kt").readText()
        val activity = File("src/main/kotlin/com/lladlam/melox/ui/collection/MeloXCollectionDetailActivity.kt").readText()

        assertTrue(podcast.contains("initialPodcastId: Long? = null"))
        assertTrue(podcast.contains("PodcastCategoryButton"))
        assertTrue(podcast.contains("MeloXPinnedListPage("))
        // Queue is rotated so playback starts at the tapped program.
        assertTrue(podcast.contains("PlaybackCommands.playQueue(context, rotated, selected.id)"))
        assertTrue(activity.contains("MeloXPodcastScreen("))
    }

    @Test
    fun themeProvidesDarkAwareRootContentColor() {
        val theme = File("src/main/kotlin/com/lladlam/melox/ui/theme/MeloXTheme.kt").readText()

        assertTrue(theme.contains("onSurfaceVariant = Color(0xFFB8B8C0)"))
        assertTrue(theme.contains("contentColor = MaterialTheme.colorScheme.onBackground"))
    }
}
