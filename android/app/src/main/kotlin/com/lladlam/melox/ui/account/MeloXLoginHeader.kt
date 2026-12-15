package com.lladlam.melox.ui.account

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXGlassIconButton
import com.lladlam.melox.ui.glass.MeloXSymbol

/**
 * The one login-page header (design audit 2026-12-15 #10: four header
 * variants across the account screens): glass round back chevron on the
 * left, centered 17sp SemiBold title, and an optional plain 取消 action on
 * the right (a 44dp spacer keeps the title centered when it is absent).
 *
 * [onBack] is the chevron; WebView screens pass their walk-back-or-dismiss
 * logic here so the visible affordance matches the system back behavior.
 * [onCancel], when present, is the explicit abandon action.
 */
@Composable
internal fun MeloXLoginHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth().height(56.dp).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MeloXGlassIconButton(
            symbol = MeloXSymbol.ChevronLeft,
            onClick = onBack,
            contentDescription = stringResource(R.string.player_back),
        )
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            color = MaterialTheme.colorScheme.onBackground,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
        if (onCancel != null) {
            MeloXGlassButton(onClick = onCancel, style = MeloXGlassButtonStyle.Plain) {
                Text(stringResource(R.string.action_cancel), color = MeloXBrandRed)
            }
        } else {
            Box(Modifier.size(44.dp))
        }
    }
}
