package com.lladlam.melox.ui.messages

import com.lladlam.melox.ui.meloXUserMessage

import androidx.compose.runtime.saveable.rememberSaveable
import com.lladlam.melox.ui.state.rememberRetainedPageState

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.Capsule
import com.lladlam.melox.R
import com.lladlam.melox.core.account.NeteaseSessionStore
import com.lladlam.melox.core.network.MeloXMessageContact
import com.lladlam.melox.core.network.MeloXPrivateMessage
import com.lladlam.melox.core.network.MeloXPrivateMessageResource
import com.lladlam.melox.core.network.NeteaseMusicOperationsClient
import com.lladlam.melox.core.library.NeteasePlaylistSummary
import com.lladlam.melox.core.model.SearchSong
import com.lladlam.melox.core.network.MeloXPrivateMessageResourceKind
import com.lladlam.melox.core.network.NeteaseSearchClient
import com.lladlam.melox.playback.PlaybackCommands
import com.lladlam.melox.ui.library.MeloXUnifiedAlbumDetailScreen
import com.lladlam.melox.ui.library.providerAccountKey
import com.lladlam.melox.core.music.model.MusicSource
import com.lladlam.melox.ui.library.MeloXUnifiedPlaylistDetailScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import com.lladlam.melox.ui.glass.MeloXGlassMaterial
import com.lladlam.melox.ui.glass.MeloXFrostedGlassSpec
import com.lladlam.melox.ui.glass.meloXGlassPopupRimColor
import com.lladlam.melox.ui.glass.MeloXSymbol
import com.lladlam.melox.ui.glass.MeloXSymbolIcon
import com.lladlam.melox.ui.glass.meloXGlassMenuSurfaceColor
import com.lladlam.melox.ui.glass.meloXGlassSurface
import com.lladlam.melox.ui.glass.MeloXIosListRow
import com.lladlam.melox.ui.glass.meloXLiquidButton
import com.lladlam.melox.ui.glass.MeloXAsyncImage
import com.lladlam.melox.ui.glass.MeloXBrandRed
import com.lladlam.melox.ui.glass.MeloXEmptyState
import com.lladlam.melox.ui.glass.MeloXGlassButton
import com.lladlam.melox.ui.glass.MeloXGlassButtonStyle
import com.lladlam.melox.ui.glass.MeloXLoadingIndicator
import com.lladlam.melox.ui.glass.MeloXRowCover
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
fun MessagesScreen(onBack: () -> Unit) {
    // retained 按账号隔离（userId/cookie 指纹）+ 回前台重读：换号后旧账号的
    // 会话/未读/已选联系人不展示，更不能拿新 cookie 给旧联系人发消息。
    val context = LocalContext.current.applicationContext
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    val accountKey = remember(resumeTick) {
        providerAccountKey(context, MusicSource.Netease)
    }
    var selectedContact by rememberRetainedPageState(accountKey) { mutableStateOf<MeloXMessageContact?>(null) }
    var selectingContact by rememberSaveable(accountKey) { mutableStateOf(false) }
    // 本地已读集合：打开会话即清未读徽标，不等服务端下次列表刷新。
    var clearedUnreadIds by rememberRetainedPageState(accountKey) { mutableStateOf<Set<Long>>(emptySet()) }
    fun openContact(contact: MeloXMessageContact) {
        clearedUnreadIds = clearedUnreadIds + contact.id
        selectedContact = contact.copy(unreadCount = 0)
    }

    BackHandler(enabled = selectedContact != null || selectingContact) {
        if (selectedContact != null) selectedContact = null else selectingContact = false
    }

    val activeContact = selectedContact
    if (activeContact != null) {
        MessagesDetailScreen(
            contact = activeContact,
            accountKey = accountKey,
            onBack = { selectedContact = null },
        )
    } else if (selectingContact) {
        MessageContactsScreen(
            accountKey = accountKey,
            onBack = { selectingContact = false },
            onContactSelected = {
                selectingContact = false
                openContact(it)
            },
        )
    } else {
        MessagesConversationList(
            accountKey = accountKey,
            clearedUnreadIds = clearedUnreadIds,
            onContactSelected = { openContact(it) },
            onStartMessage = { selectingContact = true },
            onBack = onBack,
        )
    }
}

@Composable
private fun MessagesConversationList(
    accountKey: String,
    clearedUnreadIds: Set<Long>,
    onContactSelected: (MeloXMessageContact) -> Unit,
    onStartMessage: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val ops = remember(context) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val account = remember(context) {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }

    var contacts by rememberRetainedPageState(accountKey) { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }
    var loading by remember(accountKey) { mutableStateOf(true) }
    var error by remember(accountKey) { mutableStateOf<String?>(null) }
    var reload by remember(accountKey) { mutableIntStateOf(0) }
    // 客户端 limit 上限 100 且无 offset：先取 50，「加载更多」扩到 100，
    // 到顶后明示上限，不静默截断。
    var conversationLimit by rememberSaveable(accountKey) { mutableIntStateOf(50) }
    val loadGeneration = remember(accountKey) { mutableIntStateOf(0) }

    LaunchedEffect(accountKey, reload, conversationLimit) {
        val generation = ++loadGeneration.intValue
        fun isCurrent() = loadGeneration.intValue == generation
        loading = true
        error = null
        try {
            val profile = account.accountProfile()
            val recent = ops.privateMessageConversations(profile.userId, limit = conversationLimit)
            if (!isCurrent()) return@LaunchedEffect
            contacts = recent
                .filter { it.id != profile.userId }
                .distinctBy(MeloXMessageContact::id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) error = failure.meloXUserMessage(context.getString(R.string.message_dm_failed))
        } finally {
            if (isCurrent()) loading = false
        }
    }
    // Publish the real loaded unread total for the Home tab badge.
    LaunchedEffect(accountKey) { MeloXMessagesUnreadStore.clear() }
    val visibleContacts = remember(contacts, clearedUnreadIds) {
        contacts.map { contact ->
            if (contact.id in clearedUnreadIds && contact.unreadCount > 0) {
                contact.copy(unreadCount = 0)
            } else {
                contact
            }
        }
    }
    LaunchedEffect(visibleContacts) {
        MeloXMessagesUnreadStore.publish(visibleContacts.sumOf { it.unreadCount })
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            // ⚠ 2026-10-17 修「消息标题不居中」：左侧返回键 44dp、右侧两枚按钮 ≈96dp，
            //   原 `weight(1f)` 只在**两侧剩余空间内**居中 ⇒ 标题实际偏左 ~26dp。
            //   改为 Box 叠层：标题对**整行**居中，按钮两端对齐 —— 与两侧宽度无关。
            Box(
                Modifier.fillMaxWidth().height(58.dp),
            ) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 12.dp)
                        .size(44.dp)
                        .meloXLiquidButton(
                            shape = CircleShape,
                            surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                        )
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXSymbolIcon(
                        symbol = MeloXSymbol.ChevronLeft,
                        modifier = Modifier.size(22.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = context.getString(R.string.tab_messages),
                    modifier = Modifier.align(Alignment.Center),
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
                Row(
                    Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MessageGlassIconButton(onClick = onStartMessage) {
                        MeloXSymbolIcon(MeloXSymbol.Person, Modifier.size(21.dp), MaterialTheme.colorScheme.primary)
                    }
                    MessageGlassIconButton(onClick = { reload++ }) {
                        MeloXSymbolIcon(MeloXSymbol.Refresh, Modifier.size(21.dp), MaterialTheme.colorScheme.primary)
                    }
                }
            }

            when {
                loading && contacts.isEmpty() -> Box(
                    Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXLoadingIndicator()
                }
                error != null && contacts.isEmpty() -> Box(
                    Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(error ?: stringResource(R.string.message_load_failed), color = MaterialTheme.colorScheme.error, fontSize = 14.sp)
                        Spacer(Modifier.height(12.dp))
                        Box(
                            Modifier
                                .height(44.dp)
                                .meloXLiquidButton(
                                    shape = Capsule(),
                                    surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                                )
                                .clickable { reload++ }
                                .padding(horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(context.getString(R.string.action_refresh), color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                visibleContacts.isEmpty() -> Box(
                    Modifier.fillMaxWidth().weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXEmptyState(title = "暂无私信会话")
                }
                else -> LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    // 逐行虚拟化（不再整表塞进一个 item），首尾圆角保持分组外观。
                    itemsIndexed(visibleContacts, key = { _, contact -> "conversation-${contact.id}" }) { index, contact ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(
                                    RoundedCornerShape(
                                        topStart = if (index == 0) 20.dp else 0.dp,
                                        topEnd = if (index == 0) 20.dp else 0.dp,
                                        bottomStart = if (index == visibleContacts.lastIndex) 20.dp else 0.dp,
                                        bottomEnd = if (index == visibleContacts.lastIndex) 20.dp else 0.dp,
                                    ),
                                )
                                .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.045f)),
                        ) {
                            MessagesConversationItem(
                                contact = contact,
                                showTopSeparator = index > 0,
                                onClick = { onContactSelected(contact) },
                            )
                        }
                    }
                    if (conversationLimit < 100 && visibleContacts.size >= conversationLimit) {
                        item(key = "conversation-load-more") {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                MeloXGlassButton(
                                    enabled = !loading,
                                    onClick = { conversationLimit = 100 },
                                    style = MeloXGlassButtonStyle.Bordered,
                                ) { if (loading) MeloXLoadingIndicator(compact = true) else Text("加载更多会话") }
                            }
                        }
                    } else if (visibleContacts.size >= 100) {
                        item(key = "conversation-cap-note") {
                            Text(
                                "仅显示最近 100 个会话",
                                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                                fontSize = 12.sp,
                            )
                        }
                    }
                    error?.let { message ->
                        item(key = "conversation-error") {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text(message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                                MeloXGlassButton(onClick = { reload++ }, style = MeloXGlassButtonStyle.Bordered) { Text("重试") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageGlassIconButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .meloXLiquidButton(
                shape = CircleShape,
                surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun MessageContactsScreen(
    accountKey: String,
    onBack: () -> Unit,
    onContactSelected: (MeloXMessageContact) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val ops = remember(context) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val account = remember(context) {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    var contacts by rememberRetainedPageState(accountKey) { mutableStateOf<List<MeloXMessageContact>>(emptyList()) }
    var query by rememberSaveable(accountKey) { mutableStateOf("") }
    var loading by remember(accountKey) { mutableStateOf(true) }
    var error by remember(accountKey) { mutableStateOf<String?>(null) }
    var reload by remember(accountKey) { mutableIntStateOf(0) }

    val loadGeneration = remember(accountKey) { mutableIntStateOf(0) }
    LaunchedEffect(accountKey, reload) {
        val generation = ++loadGeneration.intValue
        fun isCurrent() = loadGeneration.intValue == generation
        loading = true
        error = null
        try {
            val profile = account.accountProfile()
            // 排除自己：不能给自己发私信/分享。
            val loaded = ops.messageContacts(profile.userId, limit = 1_000)
                .filter { it.id != profile.userId }
                .distinctBy(MeloXMessageContact::id)
            if (!isCurrent()) return@LaunchedEffect
            contacts = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) error = failure.meloXUserMessage(context.getString(R.string.message_contacts_failed))
        } finally {
            if (isCurrent()) loading = false
        }
    }
    val filtered = remember(query, contacts) {
        val keyword = query.trim()
        if (keyword.isBlank()) contacts else contacts.filter {
            it.name.contains(keyword, ignoreCase = true) || it.signature.contains(keyword, ignoreCase = true)
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(58.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MessageGlassIconButton(onBack) {
                MeloXSymbolIcon(MeloXSymbol.ChevronLeft, Modifier.size(22.dp), MaterialTheme.colorScheme.primary)
            }
            Text(
                stringResource(R.string.message_new),
                Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
            )
            MessageGlassIconButton({ reload++ }) {
                MeloXSymbolIcon(MeloXSymbol.Refresh, Modifier.size(21.dp), MaterialTheme.colorScheme.primary)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(48.dp)
                .meloXLiquidButton(
                    shape = Capsule(),
                    surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MeloXSymbolIcon(MeloXSymbol.Search, Modifier.size(18.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
            Spacer(Modifier.width(9.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                modifier = Modifier.weight(1f),
                textStyle = androidx.compose.ui.text.TextStyle(
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
                ),
                decorationBox = { inner ->
                    Box {
                        if (query.isBlank()) Text(stringResource(R.string.message_search_contacts), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f))
                        inner()
                    }
                },
            )
            if (query.isNotBlank()) {
                Box(
                    Modifier.size(36.dp).clickable { query = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    MeloXSymbolIcon(MeloXSymbol.Xmark, Modifier.size(14.dp), MaterialTheme.colorScheme.onSurface.copy(alpha = .5f))
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            loading && contacts.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MeloXLoadingIndicator()
            }
            error != null && contacts.isEmpty() -> MeloXEmptyState(
                title = "联系人加载失败",
                body = error.orEmpty(),
                action = {
                    MeloXGlassButton(onClick = { reload++ }, style = MeloXGlassButtonStyle.BorderedProminent) { Text("重试") }
                },
            )
            filtered.isEmpty() -> MeloXEmptyState(
                title = if (query.isBlank()) stringResource(R.string.message_no_contacts)
                else "暂无联系人",
                body = if (query.isBlank()) null else "没有找到与「${query.trim()}」相关的联系人",
            )
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                // 逐行虚拟化，首尾圆角保持分组外观。
                itemsIndexed(filtered, key = { _, contact -> "contact-${contact.id}" }) { index, contact ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(
                                RoundedCornerShape(
                                    topStart = if (index == 0) 20.dp else 0.dp,
                                    topEnd = if (index == 0) 20.dp else 0.dp,
                                    bottomStart = if (index == filtered.lastIndex) 20.dp else 0.dp,
                                    bottomEnd = if (index == filtered.lastIndex) 20.dp else 0.dp,
                                ),
                            )
                            .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.045f)),
                    ) {
                        MeloXIosListRow(
                            title = contact.name,
                            subtitle = contact.signature.takeIf(String::isNotBlank),
                            leading = {
                                MeloXAsyncImage(
                                    model = contact.avatarUrl,
                                    contentDescription = null,
                                    modifier = Modifier.size(44.dp).clip(CircleShape),
                                )
                            },
                            showTopSeparator = index > 0,
                            onClick = { onContactSelected(contact) },
                        )
                    }
                }
            }
        }
    }
}
@Composable
private fun MessagesConversationItem(
    contact: MeloXMessageContact,
    showTopSeparator: Boolean,
    onClick: () -> Unit,
) {
    MeloXIosListRow(
        title = contact.name,
        subtitle = contact.latestMessage ?: contact.signature.ifBlank { stringResource(R.string.message_none) },
        leading = {
            MeloXAsyncImage(
                model = contact.avatarUrl,
                contentDescription = null,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f)),
            )
        },
        trailing = if (contact.unreadCount > 0) {
            {
                Box(
                    Modifier.size(24.dp).background(MeloXBrandRed, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        contact.unreadCount.coerceAtMost(99).toString(),
                        fontSize = 12.sp,
                        color = androidx.compose.ui.graphics.Color.White,
                    )
                }
            }
        } else null,
        showTopSeparator = showTopSeparator,
        onClick = onClick,
    )
}

@Composable
private fun MessagesDetailScreen(
    contact: MeloXMessageContact,
    accountKey: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val ops = remember(context) {
        NeteaseMusicOperationsClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }
    val account = remember(context) {
        NeteaseSearchClient(cookieProvider = { NeteaseSessionStore.readCookie(context) })
    }

    var messages by rememberRetainedPageState(accountKey, contact.id) { mutableStateOf<List<MeloXPrivateMessage>>(emptyList()) }
    var currentUserId by rememberSaveable(accountKey) { mutableStateOf(0L) }
    var draft by rememberSaveable(accountKey, contact.id) { mutableStateOf("") }
    var loading by remember(accountKey, contact.id) { mutableStateOf(true) }
    var busy by remember(accountKey, contact.id) { mutableStateOf(false) }
    var error by remember(accountKey, contact.id) { mutableStateOf<String?>(null) }
    var reload by remember(accountKey, contact.id) { mutableIntStateOf(0) }
    var openResource by remember(accountKey, contact.id) { mutableStateOf<MeloXPrivateMessageResource?>(null) }
    // 是否贴着底部：只有贴底（或自己刚发送）时新消息才自动滚到底，
    // 用户上翻看历史时不被拽走。
    var stickToBottom by remember(accountKey, contact.id) { mutableStateOf(true) }
    var forceScrollToBottom by remember(accountKey, contact.id) { mutableIntStateOf(0) }
    val loadGeneration = remember(accountKey, contact.id) { mutableIntStateOf(0) }
    val messageListState = rememberLazyListState()
    val messagesWithTime = remember(messages) {
        val labels = mutableSetOf<String>()
        messages.map { message ->
            val label = formatFullMessageTime(message.timeMs)
            message to label.takeIf(labels::add)
        }
    }

    LaunchedEffect(accountKey, contact.id, reload) {
        val generation = ++loadGeneration.intValue
        fun isCurrent() = loadGeneration.intValue == generation
        if (messages.isEmpty()) loading = true
        try {
            val profile = account.accountProfile()
            if (!isCurrent()) return@LaunchedEffect
            currentUserId = profile.userId
            val history = ops.privateMessageHistory(contact.id)
            if (!isCurrent()) return@LaunchedEffect
            // 保留本地已发送但服务端历史还没带回的消息，避免刷新把它们吞掉。
            val serverIds = history.mapTo(mutableSetOf()) { it.id }
            val localOnly = messages.filter { local ->
                local.id < 0L && local.id !in serverIds && history.none { server ->
                    server.fromUserId == local.fromUserId &&
                        server.text == local.text &&
                        kotlin.math.abs(server.timeMs - local.timeMs) < 5 * 60_000L
                }
            }
            messages = (history + localOnly).sortedBy(MeloXPrivateMessage::timeMs)
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (isCurrent()) error = failure.meloXUserMessage(context.getString(R.string.message_dm_failed))
        } finally {
            if (isCurrent()) loading = false
        }
    }
    // 回到前台刷新 + 前台轮询新消息（手动刷新按钮在标题栏右侧）。
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { reload++ }
    LaunchedEffect(accountKey, contact.id) {
        while (true) {
            delay(20_000)
            reload++
        }
    }
    LaunchedEffect(messageListState) {
        snapshotFlow {
            val info = messageListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= info.totalItemsCount - 2
        }.collect { atBottom -> stickToBottom = atBottom }
    }
    LaunchedEffect(messages.size, messages.lastOrNull()?.id, forceScrollToBottom) {
        if (!loading && messages.isNotEmpty() && (stickToBottom || forceScrollToBottom > 0)) {
            messageListState.animateScrollToItem(messages.lastIndex)
            forceScrollToBottom = 0
        }
    }
    val send = {
        val text = draft.trim()
        if (text.isNotBlank() && !busy) {
            busy = true
            scope.launch {
                // The history refresh must stay inside the try block: an
                // exception thrown from the old onSuccess lambda escaped the
                // coroutine, skipped `busy = false` and left the send button
                // permanently disabled (or crashed the screen).
                var sent = false
                try {
                    // 发送前复核账号：页面打开后换过号，绝不能拿新 cookie
                    // 给旧账号的联系人发消息。
                    if (providerAccountKey(context, MusicSource.Netease) != accountKey) {
                        error = "账号已切换，已取消发送，请重新进入会话"
                        return@launch
                    }
                    ops.sendPrivateText(text, contact.id)
                    sent = true
                    draft = ""
                    error = null
                    // 先把已发送消息落到本地列表：随后刷新失败也不能让用户
                    // 以为没发出去而重复发送。
                    val localMessage = MeloXPrivateMessage(
                        id = -System.currentTimeMillis(),
                        fromUserId = currentUserId,
                        toUserId = contact.id,
                        text = text,
                        timeMs = System.currentTimeMillis(),
                    )
                    messages = messages + localMessage
                    stickToBottom = true
                    forceScrollToBottom++
                    try {
                        val history = ops.privateMessageHistory(contact.id)
                        val serverIds = history.mapTo(mutableSetOf()) { it.id }
                        val localOnly = messages.filter { it.id < 0L && it.id != localMessage.id && it.id !in serverIds }
                        messages = (history + localOnly).sortedBy(MeloXPrivateMessage::timeMs)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "消息已发送，刷新失败，下拉或点刷新查看最新"
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (!sent) {
                        error = failure.meloXUserMessage(context.getString(R.string.message_send_failed))
                    }
                } finally {
                    busy = false
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp)
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .meloXLiquidButton(
                        shape = CircleShape,
                        surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                    )
                    .clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                MeloXSymbolIcon(
                    symbol = MeloXSymbol.ChevronLeft,
                    modifier = Modifier.size(22.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                MeloXAsyncImage(
                    model = contact.avatarUrl,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp).clip(CircleShape),
                )
                Text(
                    text = contact.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.weight(1f))
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .meloXLiquidButton(
                        shape = CircleShape,
                        surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                    )
                    .clickable { reload++ },
                contentAlignment = Alignment.Center,
            ) {
                MeloXSymbolIcon(
                    symbol = MeloXSymbol.Refresh,
                    modifier = Modifier.size(20.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        if (loading && messages.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                MeloXLoadingIndicator()
            }
        } else if (messages.isEmpty()) {
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                MeloXEmptyState(
                    title = if (error != null) "消息加载失败" else "暂无消息",
                    body = if (error != null) null else "发一条打个招呼吧",
                    action = if (error != null) {
                        {
                            MeloXGlassButton(onClick = { reload++ }, style = MeloXGlassButtonStyle.BorderedProminent) { Text("重试") }
                        }
                    } else null,
                )
            }
        } else {
            LazyColumn(
                state = messageListState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 78.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                itemsIndexed(messagesWithTime, key = { index, item -> "message-$index-${item.first.id}" }) { _, (message, timeLabel) ->
                    val outgoing = message.fromUserId == currentUserId
                    MessageBubble(
                        message = message,
                        outgoing = outgoing,
                        timeLabel = timeLabel,
                        onOpenResource = { resource ->
                            when (resource.kind) {
                                MeloXPrivateMessageResourceKind.Song -> PlaybackCommands.playQueue(
                                    context = context,
                                    songs = listOf(
                                        SearchSong(
                                            id = resource.id,
                                            name = resource.title,
                                            artists = resource.subtitle,
                                            album = "",
                                            artworkUrl = resource.artworkUrl,
                                        ),
                                    ),
                                    selectedSongId = resource.id,
                                )
                                MeloXPrivateMessageResourceKind.Playlist,
                                MeloXPrivateMessageResourceKind.Album -> openResource = resource
                            }
                        },
                    )
                }
            }
        }

        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp, max = 120.dp)
                    .meloXLiquidButton(
                        shape = RoundedCornerShape(24.dp),
                        surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = false,
                    maxLines = 4,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Default),
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = MaterialTheme.colorScheme.onBackground,
                        fontSize = 15.sp,
                    ),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (draft.isBlank()) Text(
                                stringResource(R.string.message_input),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                                fontSize = 15.sp,
                            )
                            inner()
                        }
                    },
                )
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .meloXLiquidButton(
                        shape = CircleShape,
                        enabled = !busy && draft.isNotBlank(),
                        surfaceColor = MaterialTheme.colorScheme.surface.copy(alpha = .10f),
                    )
                    .clickable(enabled = !busy && draft.isNotBlank()) { send() },
                contentAlignment = Alignment.Center,
            ) {
                if (busy) com.lladlam.melox.ui.glass.MeloXLoadingIndicator(compact = true)
                else MeloXSymbolIcon(
                    symbol = MeloXSymbol.ArrowUp,
                    modifier = Modifier.size(21.dp),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        // 分享卡打开的歌单/专辑详情（覆盖在会话之上，返回先关详情）。
        openResource?.let { resource ->
            BackHandler { openResource = null }
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
            ) {
                when (resource.kind) {
                    MeloXPrivateMessageResourceKind.Playlist -> MeloXUnifiedPlaylistDetailScreen(
                        playlist = NeteasePlaylistSummary(
                            id = resource.id,
                            name = resource.title,
                            coverUrl = resource.artworkUrl,
                            trackCount = 0,
                            creatorName = resource.subtitle,
                        ),
                        onBack = { openResource = null },
                    )
                    MeloXPrivateMessageResourceKind.Album -> MeloXUnifiedAlbumDetailScreen(
                        albumId = resource.id,
                        onBack = { openResource = null },
                    )
                    MeloXPrivateMessageResourceKind.Song -> Unit
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: MeloXPrivateMessage,
    outgoing: Boolean,
    timeLabel: String?,
    onOpenResource: (MeloXPrivateMessageResource) -> Unit = {},
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val bubbleColor = if (outgoing) Color(0xFF269DFD) else MaterialTheme.colorScheme.onBackground.copy(alpha = .09f)
    val contentColor = if (outgoing) Color.White else MaterialTheme.colorScheme.onBackground
    var menuExpanded by remember(message.id) { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        timeLabel?.let {
            Text(
                it,
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                fontSize = 12.sp,
                letterSpacing = 1.sp,
            )
        }
        Box {
            Column(
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .drawBehind {
                        val tailWidth = 24.dp.toPx()
                        val tailHeight = 14.dp.toPx()
                        val bodyHeight = (size.height - tailHeight).coerceAtLeast(0f)
                        val bodyLeft = if (outgoing) 0f else tailWidth
                        drawRoundRect(
                            color = bubbleColor,
                            topLeft = androidx.compose.ui.geometry.Offset(bodyLeft, 0f),
                            size = androidx.compose.ui.geometry.Size(size.width - tailWidth, bodyHeight),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()),
                        )
                        val path = Path().apply {
                            if (outgoing) {
                                moveTo(size.width - 23.dp.toPx(), bodyHeight - 5.dp.toPx())
                                cubicTo(size.width - 18.dp.toPx(), bodyHeight + 5.dp.toPx(), size.width - 12.dp.toPx(), size.height - 2.dp.toPx(), size.width, size.height)
                                cubicTo(size.width - 10.dp.toPx(), size.height - 1.dp.toPx(), size.width - 15.dp.toPx(), bodyHeight + 1.dp.toPx(), size.width - 21.dp.toPx(), bodyHeight - 3.dp.toPx())
                            } else {
                                moveTo(23.dp.toPx(), bodyHeight - 5.dp.toPx())
                                cubicTo(18.dp.toPx(), bodyHeight + 5.dp.toPx(), 12.dp.toPx(), size.height - 2.dp.toPx(), 0f, size.height)
                                cubicTo(10.dp.toPx(), size.height - 1.dp.toPx(), 15.dp.toPx(), bodyHeight + 1.dp.toPx(), 21.dp.toPx(), bodyHeight - 3.dp.toPx())
                            }
                            close()
                        }
                        drawPath(path, bubbleColor)
                    }
                    // 点按分享卡打开对应歌曲/歌单/专辑；长按仍是复制菜单。
                    .combinedClickable(
                        onClick = { message.resource?.let(onOpenResource) },
                        onLongClick = { menuExpanded = true },
                    )
                    .padding(start = if (outgoing) 13.dp else 37.dp, end = if (outgoing) 37.dp else 13.dp)
                    .padding(top = 9.dp, bottom = 23.dp),
            ) {
                message.resource?.let { MessageResourceCard(it, outgoing) }
                if (message.text.isNotBlank()) Text(
                    message.text,
                    color = contentColor,
                    fontSize = 15.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = if (message.resource == null) 0.dp else 8.dp),
                )
            }
            com.lladlam.melox.ui.glass.MeloXGlassMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                items = listOf(
                    com.lladlam.melox.ui.glass.MeloXGlassMenuItem(
                        label = stringResource(R.string.message_copy),
                    ) {
                        val summary = message.text.ifBlank { message.resource?.title.orEmpty() }
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(resources.getString(R.string.message_clipboard_label), summary))
                        menuExpanded = false
                    },
                ),
            )
        }
    }
}

@Composable
private fun MessageResourceCard(resource: MeloXPrivateMessageResource, outgoing: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MeloXAsyncImage(
            model = resource.artworkUrl,
            contentDescription = null,
            // Shared song/resource row cover 52dp/8dp (avatars stay circular, not rows).
            modifier = Modifier.size(MeloXRowCover.size).clip(RoundedCornerShape(MeloXRowCover.radius)),
        )
        Column(Modifier.weight(1f).padding(horizontal = 9.dp)) {
            Text(resource.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                resource.subtitle,
                color = if (outgoing) Color.White.copy(alpha = .76f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        MeloXSymbolIcon(
            MeloXSymbol.ChevronRight,
            Modifier.size(15.dp),
            if (outgoing) Color.White else MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun formatFullMessageTime(timeMs: Long): String {
    val normalized = if (timeMs in 1 until 100_000_000_000L) timeMs * 1_000L else timeMs
    return SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(normalized))
}

@Composable
private fun formatMessageTime(timeMs: Long): String {
    val normalizedTimeMs = if (timeMs in 1 until 100_000_000_000L) timeMs * 1_000L else timeMs
    val date = Date(normalizedTimeMs)
    val now = Calendar.getInstance()
    val messageCal = Calendar.getInstance().apply { time = date }
    return when {
        now.get(Calendar.YEAR) == messageCal.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) == messageCal.get(Calendar.DAY_OF_YEAR) ->
            SimpleDateFormat("h:mm a", androidx.compose.ui.text.intl.Locale.current.platformLocale).format(date)
        now.get(Calendar.YEAR) == messageCal.get(Calendar.YEAR) &&
            now.get(Calendar.DAY_OF_YEAR) - messageCal.get(Calendar.DAY_OF_YEAR) == 1 ->
            stringResource(R.string.messages_yesterday)
        else -> SimpleDateFormat("M/d/yy", androidx.compose.ui.text.intl.Locale.current.platformLocale).format(date)
    }
}
