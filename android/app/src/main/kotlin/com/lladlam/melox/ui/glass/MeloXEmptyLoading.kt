package com.lladlam.melox.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lladlam.melox.R

/**
 * Shared empty / loading language (design audit 2026-12-15 #14: 6+ variants).
 *
 * One spinner size ([MeloXEmptyLoadingTokens.spinnerSize], 28dp), one brand
 * color ([MeloXBrandRed]), one empty-state alignment (centered column) and
 * type scale. Callers pass copy in; the default empty title is the existing
 * `melox_state_empty` string （暂无内容 / "Nothing here yet").
 *
 * The only sanctioned deviation is [MeloXLoadingIndicator]'s `compact` form
 * for spinners embedded inside a button or a dense row, where 28dp would
 * change the host's height; page/section loading always uses the full size.
 * Determinate progress (upload %) is not a loading state and stays a raw
 * CircularProgressIndicator at its call site.
 */
@Composable
fun MeloXLoadingIndicator(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    color: Color = MeloXBrandRed,
) {
    CircularProgressIndicator(
        modifier = modifier.size(if (compact) 18.dp else MeloXEmptyLoadingTokens.spinnerSize),
        color = color,
        strokeWidth = if (compact) 2.dp else 2.5.dp,
    )
}

/** Full-area centered spinner: the page-level loading state. */
@Composable
fun MeloXLoadingState(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        MeloXLoadingIndicator()
    }
}

/**
 * Centered empty state. [title] defaults to the shared 暂无 phrasing; pass a
 * specific title （暂无播客 / 暂无消息 …) when the surface can name what is
 * missing. [action] hosts an optional glass button (retry / upload …).
 */
@Composable
fun MeloXEmptyState(
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.melox_state_empty),
    body: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = MeloXTextAlpha.Secondary),
            fontSize = MeloXEmptyLoadingTokens.emptyTitleSize,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (body != null) {
            Text(
                text = body,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = MeloXTextAlpha.Tertiary),
                fontSize = MeloXEmptyLoadingTokens.emptyBodySize,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(Modifier.height(8.dp))
            action()
        }
    }
}

/**
 * List-shaped loading placeholder with the same row geometry as a song row
 * ([MeloXRowCover] cover + two text lines), for surfaces that load a list
 * in place instead of replacing the whole page with a spinner.
 */
@Composable
fun MeloXListSkeleton(
    modifier: Modifier = Modifier,
    rows: Int = 6,
) {
    val block = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.07f)
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        repeat(rows) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(MeloXRowCover.size)
                        .clip(RoundedCornerShape(MeloXRowCover.radius))
                        .background(block),
                )
                Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(width = 160.dp, height = 14.dp).clip(RoundedCornerShape(4.dp)).background(block))
                    Box(Modifier.size(width = 96.dp, height = 12.dp).clip(RoundedCornerShape(4.dp)).background(block))
                }
            }
        }
    }
}
