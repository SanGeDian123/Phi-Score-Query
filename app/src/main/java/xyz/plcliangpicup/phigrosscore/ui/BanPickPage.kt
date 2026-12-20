package xyz.plcliangpicup.phigrosscore.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import xyz.plcliangpicup.phigrosscore.data.*

internal val bpJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }
private enum class BpPage { HOME, ONLINE, LOCAL_SETUP, CREATE, JOIN, WATCH, LOCAL_ROOM, ONLINE_ROOM }

internal val LocalBpWatchCode = compositionLocalOf<String?> { null }
internal typealias BpSongSearch = suspend (String) -> List<SongInfo>
internal val LocalBpSongSearch = compositionLocalOf<BpSongSearch?> { null }

@Composable
internal fun rememberBpAliasIds(query: String): Set<String> {
    val search = LocalBpSongSearch.current ?: return emptySet()
    val term = query.trim()
    if (term.isEmpty()) return emptySet()
    var ids by remember(search, term) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(search, term) {
        delay(350)
        try {
            ids = search(term).mapTo(mutableSetOf()) { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keep local matches when the song search service is unavailable.
        }
    }
    return ids
}

@Composable
internal fun BanPickPage(state: AppUiState, onExit: () -> Unit) {
    val vm = viewModel<AppViewModel>()
    val repo = vm.repository
    val invitation = LocalBpWatchCode.current
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ban-pick", Context.MODE_PRIVATE) }
    var page by rememberSaveable { mutableStateOf(BpPage.HOME) }
    var local by remember { mutableStateOf(prefs.getString("local", null)?.let { runCatching { bpJson.decodeFromString<BpRoom>(it) }.getOrNull() }) }
    val owner = repo.chartTagOwner
    var online by remember(owner) { mutableStateOf<BpRoom?>(null) }
    val lastCode = "last-code-$owner"
    var code by rememberSaveable(owner) { mutableStateOf(prefs.getString(lastCode, "").orEmpty()) }
    var watching by rememberSaveable(owner) { mutableStateOf<String?>(null) }
    var watchSession by remember { mutableIntStateOf(0) }
    val roomCode = watching ?: code
    var error by remember { mutableStateOf<String?>(null) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val catalog = remember(state.constantTableEntries, state.unknownTrackIds) { repo.bpCatalog() }
    val songInfo = remember(state.constantTableEntries) {
        state.constantTableEntries.associate { it.song.id to it.song }
    }
    fun navigate(next: BpPage) {
        if (next != BpPage.ONLINE_ROOM) watching = null
        error = null; connectionError = null; page = next
    }
    fun watch(value: String) {
        watchSession++
        online = null
        watching = value
        navigate(BpPage.ONLINE_ROOM)
    }
    LaunchedEffect(invitation, busy) {
        if (invitation != null && !busy && vm.pendingBpWatch.compareAndSet(invitation, null)) watch(invitation)
    }
    fun back() {
        if (busy) return
        when (page) {
            BpPage.HOME -> onExit()
            BpPage.WATCH, BpPage.JOIN, BpPage.CREATE, BpPage.ONLINE_ROOM -> navigate(BpPage.ONLINE)
            else -> navigate(BpPage.HOME)
        }
    }
    fun saveLocal(value: BpRoom) {
        local = value
        prefs.edit().putString("local", bpJson.encodeToString(value)).apply()
    }
    fun merge(value: BpRoom) {
        val old = online
        if (old == null || old.code != value.code || old.spectator != value.spectator || value.revision >= old.revision) {
            online = value.copy(charts = value.charts ?: old?.takeIf { it.code == value.code }?.charts)
        }
    }
    fun request(block: suspend () -> BpRoom) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                val value = block()
                merge(value)
                code = value.code
                prefs.edit().putString(lastCode, code).apply()
                navigate(BpPage.ONLINE_ROOM)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "无法连接 BP 房间" }
            finally { busy = false }
        }
    }
    LaunchedEffect(page, roomCode, watching, watchSession, lifecycle, owner) {
        val spectator = watching != null
        if (page == BpPage.ONLINE_ROOM && roomCode.isNotEmpty()) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val full = online?.code != roomCode || online?.charts == null || online?.spectator != spectator
                if (!full && online?.phase in listOf("done", "expired", "archived")) break
                try {
                    val operation = when {
                        spectator && full -> "?watch=true&full=true"
                        spectator -> "?watch=true"
                        full -> "?full=true"
                        else -> ""
                    }
                    val snapshot = repo.bpRoom(roomCode, operation)
                    if (snapshot.spectator != spectator) {
                        connectionError = "服务器尚未支持观战"
                        break
                    }
                    merge(snapshot)
                    connectionError = null
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    connectionError = e.message ?: "同步失败"
                    if (e is ApiException && e.statusCode in listOf(401,403,404)) break
                }
                delay(if (connectionError == null) 2500L else 5000L)
            }
        }
    }
    BackHandler { back() }
    BpScene(songSearch = if (state.isOffline) null else repo::searchAchievementSongs) {
        val currentOnline = online?.takeIf {
            page == BpPage.ONLINE_ROOM && it.code == roomCode && it.spectator == (watching != null)
        }
        FeatureScaffold("Ban & Pick", onBack = ::back, actions = {
            currentOnline?.let { BpWatchStatus(it) }
        }) {
            Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                (error ?: connectionError)?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = AppDanger) }
                PageTransition(page, direction = { a, b -> b.ordinal.compareTo(a.ordinal) }) { target ->
                    when (target) {
                        BpPage.HOME, BpPage.ONLINE -> BpLobby(target == BpPage.ONLINE, local, code,
                            { navigate(BpPage.LOCAL_SETUP) }, { navigate(BpPage.ONLINE) },
                            { navigate(BpPage.LOCAL_ROOM) }, { navigate(BpPage.CREATE) },
                            { navigate(BpPage.JOIN) }, { online = null; navigate(BpPage.ONLINE_ROOM) },
                            watch = { navigate(BpPage.WATCH) },
                            deleteRecent = {
                                if (target == BpPage.ONLINE) {
                                    prefs.edit().remove(lastCode).apply()
                                    code = ""
                                    online = null
                                    connectionError = null
                                } else {
                                    prefs.edit().remove("local").apply()
                                    local = null
                                }
                            })
                        BpPage.WATCH -> BpWatch(::watch)
                        BpPage.JOIN -> BpJoin(busy) { joinCode, password, nickname ->
                            request { repo.bpRoom(joinCode, "/join", buildJsonObject {
                                put("password", password)
                                put("nickname", nickname)
                            }) }
                        }
                        BpPage.CREATE, BpPage.LOCAL_SETUP -> BpSetup(catalog, target == BpPage.CREATE, busy, local?.phase?.let { it!="done" } == true) { rules, pool, starts, ends, password, requestId, names, allowSpectators ->
                            if (target == BpPage.CREATE) request {
                                repo.bpRoom("", body = buildJsonObject {
                                    put("rules", bpJson.encodeToJsonElement(rules))
                                    put("requestId", requestId)
                                    put("allowSpectators", allowSpectators)
                                    names.singleOrNull()?.let { put("hostNickname", it) }
                                    put("starts", starts); put("ends", ends); put("password", password)
                                }).also {
                                    if (rules.songIds != it.rules.songIds || rules.randomScope?.songIds != it.rules.randomScope?.songIds)
                                        throw IllegalStateException("服务器未应用指定曲目，请更新服务端后重试")
                                    if (names.isNotEmpty() && it.seat == 0) throw IllegalStateException("当前服务器仅支持裁判建房，请更新服务端后重试")
                                }
                            } else {
                                saveLocal(rules.start(pool).copy(playerNames = names))
                                navigate(BpPage.LOCAL_ROOM)
                            }
                        }
                        BpPage.LOCAL_ROOM, BpPage.ONLINE_ROOM -> {
                            val isLocal = target == BpPage.LOCAL_ROOM
                            val room = if (isLocal) local else currentOnline
                            if (room == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (connectionError == null) CircularProgressIndicator() else TextButton(onClick = ::back) { Text("返回") }
                            } else BpBoard(room, busy, songInfo) { player, slot ->
                                if (isLocal) saveLocal(room.localMove(player, slot))
                                else if (!room.readOnly) request { repo.bpRoom(room.code, "/action", buildJsonObject {
                                    put("revision", room.revision); put("kind", room.phase); slot?.let { put("slot", it) }
                                }) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BpLobby(online: Boolean, local: BpRoom?, code: String, setup: () -> Unit, network: () -> Unit,
    resume: () -> Unit, create: () -> Unit, join: () -> Unit, reconnect: () -> Unit, watch: () -> Unit, deleteRecent: () -> Unit) {
    var deleting by rememberSaveable(online, code, local?.revision) { mutableStateOf(false) }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("删除对局记录？") },
            text = { Text(if (online) "将移除本机的房间 $code 记录，在线房间会保留。"
                else "删除后将无法继续这场面对面 BP 或查看对局结果。") },
            confirmButton = {
                TextButton(onClick = { deleting = false; deleteRecent() }) { Text("删除", color = AppDanger) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
        )
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 620.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (online) "在线房间" else "选择对局方式", style = MaterialTheme.typography.headlineSmall)
            if (!online) {
                BpEntry("面对面 BP", "共用一台设备，轮流禁选", Icons.Default.Groups, AppAccent, setup)
                BpEntry("在线 BP", "创建或加入多人房间", Icons.Default.Public, BpGreen, network)
            } else {
                BpEntry("创建房间", "担任裁判或作为选手参赛", Icons.Default.Add, AppAccent, create)
                BpEntry("加入房间", "使用六位加入码参赛", Icons.AutoMirrored.Filled.Login, BpGreen, join)
                BpEntry("观战房间", "输入六位房间号", Icons.Default.Visibility, BpCyan, watch)
            }
            if (if (online) code.isNotEmpty() else local != null) {
                Text("最近对局", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
                if (online) BpEntry("返回房间", code, Icons.Default.History, BpMuted, reconnect) { deleting = true }
                else local?.let { room ->
                    Surface(modifier = Modifier.bpLobbyClick(resume) { deleting = true }, shape = BpShape, color = AppSurface) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(if (room.phase == "done") "上次面对面结果" else "继续面对面 BP",
                                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Icon(Icons.Default.ChevronRight, null, tint = AppAccent)
                            }
                            Text((1..room.members).joinToString("  ·  ") { room.playerName(it) },
                                style = MaterialTheme.typography.bodyMedium)
                            val total = room.rules.players * (room.rules.bans + room.rules.picks)
                            val moves = room.moves.count { it.kind == "ban" || it.kind == "pick" }
                            LinearProgressIndicator(progress = { moves.toFloat() / total.coerceAtLeast(1) },
                                modifier = Modifier.fillMaxWidth(), trackColor = AppSurfaceRaised)
                            Text("已禁选 $moves / $total 张谱面", color = BpMuted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.bpLobbyClick(click: () -> Unit, longClick: (() -> Unit)?) =
    clip(BpShape).combinedClickable(onClick = click, onLongClick = longClick,
        onLongClickLabel = if (longClick != null) "删除对局记录" else null)

@Composable
private fun BpEntry(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color, click: () -> Unit, longClick: (() -> Unit)? = null) {
    Surface(modifier = Modifier.bpLobbyClick(click, longClick), shape = BpShape, color = AppSurface) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(shape = MaterialTheme.shapes.small, color = tint.copy(alpha = .12f)) {
                Icon(icon, null, Modifier.padding(12.dp), tint = tint)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = BpMuted)
            }
            Icon(Icons.Default.ChevronRight, null, tint = AppTextMuted)
        }
    }
}

@Composable
internal fun BpPassword(value: String, update: (String) -> Unit) {
    OutlinedTextField(value, { if(it.toByteArray().size <= 128) update(it) }, Modifier.fillMaxWidth(),
        label = { Text("房间密码（可选）") }, singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password))
}

@Composable
internal fun BpNicknameField(value: String, label: String, placeholder: String? = null, update: (String) -> Unit) {
    OutlinedTextField(value, { if (bpNicknameFits(it)) update(it) }, Modifier.fillMaxWidth(),
        label = { Text(label) }, placeholder = { placeholder?.let { Text(it) } }, singleLine = true)
}

@Composable
internal fun BpJoin(busy: Boolean, join: (String, String, String) -> Unit) {
    var code by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var nickname by rememberSaveable { mutableStateOf("") }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.TopCenter) {
        BpPanel(Modifier.widthIn(max = 520.dp)) {
            Text("加入房间", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(code, { code = it.filter { c -> c in '0'..'9' }.take(6) }, Modifier.fillMaxWidth(), label = { Text("加入码") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            BpNicknameField(nickname, "选手昵称") { nickname = it }
            BpPassword(password) { password = it }
            BpPrimary("加入房间", enabled = !busy && code.length == 6 && nickname.isNotBlank()) { join(code, password, nickname.trim()) }
        }
    }
}

@Composable
internal fun BpWatch(watch: (String) -> Unit) {
    var number by rememberSaveable { mutableStateOf("") }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.TopCenter) {
        BpPanel(Modifier.widthIn(max = 520.dp)) {
            Text("观战房间", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(number, { value ->
                number = bpWatchCode(value) ?: value.filter { it in '0'..'9' }.take(6)
            }, Modifier.fillMaxWidth(), label = { Text("房间号") }, singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number))
            BpPrimary("进入观战", enabled = number.length == 6) { watch(number) }
        }
    }
}
