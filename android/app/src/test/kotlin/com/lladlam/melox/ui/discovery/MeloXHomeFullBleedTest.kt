package com.lladlam.melox.ui.discovery

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MeloXHomeFullBleedTest {
    @Test
    fun homeViewportIsFullWidthAndInsetsIndividualBlocks() {
        val source = File("src/main/kotlin/com/lladlam/melox/ui/discovery/MeloXDiscoveryScreens.kt").readText()

        assertFalse(source.contains(".widthIn(max = window.maxContentWidth)"))
        // Sonify home uses a tighter top inset; classic keeps 18dp. Both are
        // contentPadding (full-bleed viewport), never modifier padding.
        assertTrue(source.contains("top = if (sonifyAppearance) 10.dp + statusBarTop else 18.dp + statusBarTop"))
        assertTrue(source.contains("bottom = 146.dp"))
        assertTrue(source.contains("contentPadding = PaddingValues(horizontal = 20.dp)"))
        assertTrue(source.contains("SectionTitle(block.title, block.trailing, Modifier.padding(horizontal = if (sonifyAppearance) 24.dp else 20.dp), large = sonifyAppearance)"))
    }
}
