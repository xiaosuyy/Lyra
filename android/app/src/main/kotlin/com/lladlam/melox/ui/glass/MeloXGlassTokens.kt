package com.lladlam.melox.ui.glass

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.lladlam.melox.ui.theme.isMeloXDarkTheme
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule

/** The two Liquid Glass variants Apple exposes for custom components. */
enum class MeloXGlassMaterial {
    Clear,
    Regular,
}

/** Semantic colors used by the iOS Native Components reference. */
object MeloXSystemColors {
    val Blue = Color(0xFF0A84FF)
    val Red = Color(0xFFFF3B30)
    val SecondaryFill = Color(0x26787880)
    val TertiaryFill = Color(0x1F767680)
    val Separator = Color(0x4A3C3C43)
}

/**
 * The only two reds in Lyra UI (design-drift audit 2026-12-15: five reds
 * coexisted — system/pure/discovery-pink/Sonify/Netease — diluting the
 * danger signal).
 *
 * - [MeloXBrandRed]: brand accent — selected state, heart/like, primary
 *   highlights, badges. Never signals danger.
 * - [MeloXDestructiveRed]: destructive/error only — delete, remove,
 *   unsubscribe confirmations and error text. Never decoration.
 *
 * Provider brand colors on login screens (Netease red, Bilibili pink, …)
 * are third-party identity, not Lyra UI red, and stay local to those screens.
 */
val MeloXBrandRed = Color(0xFFFF3147)
val MeloXDestructiveRed = MeloXSystemColors.Red

/** Dialog typography scale (one title/body size for every glass dialog). */
object MeloXDialogType {
    val title = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp)
    val body = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
}

/** Song-row cover geometry: one size/radius for every list row.
 *  Hero/grid/detail covers are not rows and keep their own geometry. */
object MeloXRowCover {
    val size = 52.dp
    val radius = 8.dp
}

/** Empty/loading geometry: one spinner size, one empty-state type size. */
object MeloXEmptyLoadingTokens {
    val spinnerSize = 28.dp
    val emptyTitleSize = 15.sp
    val emptyBodySize = 13.sp
}

/** Secondary-text alpha floor (audit: 25 alpha variants, many unreadable). */
object MeloXTextAlpha {
    const val Secondary = 0.62f
    const val Tertiary = 0.45f
}

/** Shared geometry for the iOS-style surfaces used outside the player. */
object MeloXShapes {
    // Use the same continuous/capsule geometry exposed by the public Kyant
    // library that Mei uses. RoundedCornerShape remains only where iOS needs
    // asymmetric corners (the bottom sheet).
    val capsule: Shape = Capsule()
    val compact: Shape = ContinuousRoundedRectangle(16.dp)
    val card: Shape = ContinuousRoundedRectangle(22.dp)
    val largeCard: Shape = ContinuousRoundedRectangle(28.dp)
    val sheet: Shape = RoundedCornerShape(topStart = 36.dp, topEnd = 36.dp)
    val circle: Shape = CircleShape
}

/** iOS-derived type sizes. Family is inherited from MaterialTheme typography,
 * which already follows the system-font toggle. */
object MeloXTypography {
    val largeTitle = TextStyle(fontWeight = FontWeight.Bold, fontSize = 34.sp, lineHeight = 41.sp)
    val title2 = TextStyle(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp)
    val headline = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp, lineHeight = 22.sp)
    val body = TextStyle(fontWeight = FontWeight.Normal, fontSize = 17.sp, lineHeight = 22.sp)
    val subheadline = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 20.sp)
    val caption = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp)
}

/**
 * Glass styles intentionally carry no fontFamily. Passing them straight to
 * `Text(style = …)` REPLACES the ambient style instead of merging, so a null
 * family falls back to the platform default and never follows the system-font
 * scope. Merging into [LocalTextStyle] restores the inheritance from
 * MaterialTheme typography (whose family follows the scope).
 */
@Composable
fun TextStyle.inheritAmbientFamily(): TextStyle = LocalTextStyle.current.merge(this)

enum class MeloXGlassButtonStyle {
    Bordered,
    BorderedProminent,
    Plain,
    Destructive,
}

/**
 * Optical envelope for one glass material.
 *
 * Mirrors the reference material split: **Clear** is reserved for visually rich
 * media (it frosts less and refracts harder so the artwork stays legible),
 * while **Regular** is the readable control material used on ordinary content.
 * Keeping the lens on in both is deliberate — the distinction is carried by
 * blur depth, refraction strength and specular rim rather than by disabling
 * the lens, which would flatten the surface into plain frosted glass.
 */
data class MeloXGlassSpec(
    val blurRadius: Dp,
    val lensRadius: Dp,
    val refractionHeight: Dp,
    val useLens: Boolean,
    /** Multiplier applied to the ambient specular rim (1 = Regular's rim). */
    val specularScale: Float = 1f,
) {
    companion object {
        fun forMaterial(material: MeloXGlassMaterial): MeloXGlassSpec = when (material) {
            MeloXGlassMaterial.Clear -> MeloXGlassSpec(
                blurRadius = 1.5.dp,
                lensRadius = 28.dp,
                refractionHeight = 16.dp,
                useLens = true,
                specularScale = 1.35f,
            )
            MeloXGlassMaterial.Regular -> MeloXGlassSpec(
                blurRadius = 2.dp,
                lensRadius = 24.dp,
                refractionHeight = 12.dp,
                useLens = true,
            )
        }
    }
}

/**
 * Soft drop-shadow envelope taken from the reference's glass shadows
 * (`0 20px 48px` at ~10% black on light, stronger on dark). The kyant backdrop
 * only renders one shadow layer, so this is the large soft layer; the tight
 * contact hint is carried by the inner shadow in `meloXGlassSurface`.
 */
object MeloXGlassShadows {
    val radius = 24.dp
    const val RestAlpha = 0.10f
    const val PressedAlpha = 0.26f
}

/**
 * Frosted treatment for floating panels (action sheets, "more" popups).
 *
 * Values follow the Liquid Glass UI reference (liquidglass.onemorethink.dev):
 * every surface that opens over the page wears one glass — a 10px frost, a 60%
 * tint (white on light, black on dark), and a bend kept close to the edge.
 * The Regular spec's 2dp blur is tuned for small chrome controls and is
 * invisible on a large panel, so these surfaces need their own depth.
 */
internal val MeloXFrostedGlassSpec = MeloXGlassSpec(
    blurRadius = 10.dp,
    lensRadius = 18.dp,
    refractionHeight = 8.dp,
    useLens = true,
)

/**
 * Body fill for anchored menus (the "more"/action popups).
 *
 * Reference fill: the site's no-WebGL fallback is `rgb(... / .86)` — white on a
 * light page, black on a dark one, over a frost, with the hairline rim drawn by
 * the caller. 86% keeps text readable over bright artwork; 60% still read as
 * "the page shining through" on stacked surfaces. Opaque when no glass can be
 * drawn — otherwise rows float over unblurred page content.
 */
@Composable
fun meloXGlassMenuSurfaceColor(): Color {
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    if (!meloXGlassAvailable()) return base
    return if (isMeloXDarkTheme()) {
        Color.Black.copy(alpha = 0.86f)
    } else {
        Color.White.copy(alpha = 0.86f)
    }
}

/** Hairline rim of floating glass: black 8% on light, white 14% on dark. */
@Composable
fun meloXGlassPopupRimColor(): Color =
    if (isMeloXDarkTheme()) {
        Color.White.copy(alpha = 0.14f)
    } else {
        Color.Black.copy(alpha = 0.08f)
    }
