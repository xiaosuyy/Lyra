package com.lladlam.melox.ui.sharing

import com.lladlam.melox.ui.meloXUserMessage

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.network.MeloXMessageContact
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.core.network.NeteaseSocialExtrasClient
import com.lladlam.melox.ui.glass.meloXLiquidButton
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.ui.prepareMeloXPageWindow
import com.lladlam.melox.ui.MeloXPageHost
import com.lladlam.melox.ui.theme.MeloXTheme
import kotlinx.coroutines.launch

internal data class ShareResource(val type: String, val id: Long, val title: String, val url: String) {
    val supportsTimeline: Boolean get() = type == "song" || type == "playlist"
    fun kindTitle(context: Context): String = when (type) {
        "song" -> context.getString(R.string.share_kind_song)
        "playlist" -> context.getString(R.string.share_kind_playlist)
        "album" -> context.getString(R.string.share_kind_album)
        else -> context.getString(R.string.share_kind_content)
    }
}

/**
 * Internal share screen. exported=false: the direct type/id/title extras are
 * only ever supplied by this app, so no other app can fabricate a share
 * sheet with arbitrary title/URL. External ACTION_SEND text enters through
 * [MeloXNeteaseResourceShareSendActivity], which only accepts real
 * music.163.com links and constructs the URL itself.
 */
class MeloXNeteaseResourceShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState); enableEdgeToEdge(); prepareMeloXPageWindow()
        val resource = intent.getStringExtra(EXTRA_TYPE)?.let { type ->
            val id = intent.getLongExtra(EXTRA_ID, -1L)
            if (id > 0L && type in setOf("song", "playlist", "album")) {
                ShareResource(
                    type, id,
                    intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                    // Never trust a passed URL, even internally.
                    "https://music.163.com/$type?id=$id",
                )
            } else null
        }
        if (resource == null) { finish(); return }
        setContent { MeloXPageHost { MeloXTheme { ShareScreen(resource, ::finish) } } }
    }

    companion object {
        private const val EXTRA_TYPE = "resource_type"; private const val EXTRA_ID = "resource_id"; private const val EXTRA_TITLE = "resource_title"; private const val EXTRA_URL = "resource_url"
        fun launch(context: Context, type: String, id: Long, title: String, url: String) {
            if (type !in setOf("song", "playlist", "album") || id <= 0L) return
            context.startActivity(Intent(context, MeloXNeteaseResourceShareActivity::class.java).putExtra(EXTRA_TYPE, type).putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_URL, url).apply { if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }
        /**
         * Strict external-text parsing: only genuine music.163.com /
         * y.music.163.com links count. Bare "song/123" text from arbitrary
         * apps is not a NetEase resource.
         */
        internal fun parseText(text: String): ShareResource? {
            val urlPattern = Regex(
                "https?://(?:y\\.)?music\\.163\\.com/(?:#/)?(song|playlist|album)(?:\\?id=|/)(\\d+)",
                RegexOption.IGNORE_CASE,
            )
            val match = urlPattern.find(text) ?: return null
            val type = match.groupValues[1].lowercase()
            val id = match.groupValues[2].toLongOrNull()?.takeIf { it > 0L } ?: return null
            val title = text.lineSequence().firstOrNull()
                ?.replace(urlPattern, "")?.trim().orEmpty()
            return ShareResource(type, id, title, "https://music.163.com/$type?id=$id")
        }
    }
}

@Composable private fun ShareScreen(resource: ShareResource, onBack: () -> Unit) {
    val context = LocalContext.current; val resources = LocalResources.current; val app = context.applicationContext; val cookieProvider = remember(app) { { NeteaseSessionStore.readCookie(app) } }; val ops = remember(app) { NeteaseMusicOperationsClient(cookieProvider = cookieProvider) }; val social = remember(app) { NeteaseSocialExtrasClient(cookieProvider = cookieProvider) }; val account = remember(app) { NeteaseSearchClient(cookieProvider = cookieProvider) }; val scope = rememberCoroutineScope()
    var contacts by remember(resource.id) { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }; var loading by remember(resource.id) { mutableStateOf(true) }; var busy by remember(resource.id) { mutableStateOf(false) }; var message by remember(resource.id) { mutableStateOf<String?>(null) }; var messageSuccess by remember(resource.id) { mutableStateOf(false) }; var sentContactIds by remember(resource.id) { mutableStateOf<Set<Long>>(emptySet()) }; var selfUserId by remember(resource.id) { mutableStateOf(0L) }
    LaunchedEffect(resource.id) { val cookie = NeteaseSessionStore.readCookie(app); if (!NeteaseSessionStore.containsMusicU(cookie)) { message = resources.getString(R.string.share_login_required); messageSuccess = false; loading = false; return@LaunchedEffect }; runCatching { val profile = account.accountProfile(); selfUserId = profile.userId; ops.messageContacts(profile.userId) }.onSuccess { contacts = it.filterNot { c -> c.id == selfUserId } }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.share_contacts_failed)); messageSuccess = false }; loading = false }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), contentPadding = PaddingValues(20.dp, 14.dp, 20.dp, 36.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(44.dp).meloXLiquidButton(shape = CircleShape).clickable(onClick = onBack), contentAlignment = Alignment.Center) { MeloXSymbolIcon(com.lladlam.melox.ui.glass.MeloXSymbol.ChevronLeft, Modifier.size(20.dp), MaterialTheme.colorScheme.onSurface) }; Column(Modifier.weight(1f).padding(start = 12.dp)) { Text(stringResource(R.string.share_title, resource.kindTitle(context)), fontSize = 25.sp, fontWeight = FontWeight.Bold); Text(resource.title.ifBlank { stringResource(R.string.share_netease) }, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f)) } } }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { ShareAction(stringResource(R.string.share_system), Modifier.weight(1f), enabled = !busy) { val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "${resource.title}\n${resource.url}"); val chooser = Intent.createChooser(send, resources.getString(R.string.share_system)).putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MeloXNeteaseResourceShareActivity::class.java))); context.startActivity(chooser) }; if (resource.supportsTimeline) ShareAction(stringResource(R.string.share_to_feed), Modifier.weight(1f), enabled = !busy && NeteaseSessionStore.containsMusicU(NeteaseSessionStore.readCookie(app))) { busy = true; scope.launch { runCatching { social.shareResourceToTimeline(resource.type, resource.id) }.onSuccess { message = resources.getString(R.string.share_shared_feed); messageSuccess = true }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.player_share_timeline_failed)); messageSuccess = false }; busy = false } } } }
        message?.let { item { Text(it, color = if (messageSuccess) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f), fontSize = 13.sp) } }
        if (loading) item { Box(Modifier.fillMaxWidth().height(100.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
        if (contacts.isNotEmpty()) item { Text(stringResource(R.string.share_to_friends), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp)) }
        itemsIndexed(contacts, key = { index, contact -> "contact-$index-${contact.id}" }) { _, contact -> Row(Modifier.fillMaxWidth().clickable(enabled = !busy && contact.id !in sentContactIds) { busy = true; scope.launch { runCatching { social.sendResourceToUser(resource.type, resource.id, contact.id) }.onSuccess { sentContactIds = sentContactIds + contact.id; message = resources.getString(R.string.share_sent_to, contact.name); messageSuccess = true }.onFailure { message = it.meloXUserMessage(resources.getString(R.string.share_send_failed)); messageSuccess = false }; busy = false } }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { MeloXAsyncImage(contact.avatarUrl, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(CircleShape)); Column(Modifier.weight(1f).padding(start = 11.dp)) { Text(contact.name, fontWeight = FontWeight.SemiBold); if (contact.signature.isNotBlank()) Text(contact.signature, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f), fontSize = 12.sp) }; if (contact.id in sentContactIds) Text(stringResource(R.string.share_sent), color = MaterialTheme.colorScheme.primary, fontSize = 13.sp) } }
    }
}
@Composable private fun ShareAction(title: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) = Box(modifier.height(46.dp).meloXLiquidButton(shape = RoundedCornerShape(20.dp), enabled = enabled).clickable(enabled = enabled, onClick = onClick), contentAlignment = Alignment.Center) { Text(title, fontWeight = FontWeight.SemiBold) }


/** Exported ACTION_SEND entry: parses strict NetEase links, then forwards internally. */
class MeloXNeteaseResourceShareSendActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val resource = if (intent.action == Intent.ACTION_SEND) {
            MeloXNeteaseResourceShareActivity.parseText(
                intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty(),
            )
        } else null
        if (resource != null) {
            MeloXNeteaseResourceShareActivity.launch(
                this, resource.type, resource.id, resource.title, resource.url,
            )
        }
        finish()
    }
}
