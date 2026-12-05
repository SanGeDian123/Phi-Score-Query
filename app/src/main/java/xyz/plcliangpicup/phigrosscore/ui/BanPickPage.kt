package xyz.plcliangpicup.phigrosscore.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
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
private enum class BpPage { HOME, ONLINE, LOCAL_SETUP, CREATE, JOIN, LOCAL_ROOM, ONLINE_ROOM }

@Composable
internal fun BanPickPage(state: AppUiState, onExit: () -> Unit) {
    val repo = viewModel<AppViewModel>().repository
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ban-pick", Context.MODE_PRIVATE) }
    var page by rememberSaveable { mutableStateOf(BpPage.HOME) }
    var local by remember { mutableStateOf(prefs.getString("local", null)?.let { runCatching { bpJson.decodeFromString<BpRoom>(it) }.getOrNull() }) }
    val owner = repo.chartTagOwner
    var online by remember(owner) { mutableStateOf<BpRoom?>(null) }
    val lastCode = "last-code-$owner"
    var code by rememberSaveable(owner) { mutableStateOf(prefs.getString(lastCode, "").orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val catalog = remember(state.constantTableEntries, state.unknownTrackIds) { repo.bpCatalog() }
    val songInfo = remember(state.constantTableEntries) {
        state.constantTableEntries.associate { it.song.id to it.song }
    }
    fun navigate(next: BpPage) { error = null; connectionError = null; page = next }
    fun back() {
        if (busy) return
        when (page) {
            BpPage.HOME -> onExit()
            BpPage.JOIN, BpPage.CREATE, BpPage.ONLINE_ROOM -> navigate(BpPage.ONLINE)
            else -> navigate(BpPage.HOME)
        }
    }
    fun saveLocal(value: BpRoom) {
        local = value
        prefs.edit().putString("local", bpJson.encodeToString(value)).apply()
    }
    fun merge(value: BpRoom) {
        val old = online
        if (old == null || old.code != value.code || value.revision >= old.revision) {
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
    LaunchedEffect(page, code, lifecycle) {
        if (page == BpPage.ONLINE_ROOM && code.isNotEmpty()) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val full = online?.code != code || online?.charts == null
                if (!full && online?.phase in listOf("done", "expired", "archived")) break
                try {
                    merge(repo.bpRoom(code, if (full) "?full=true" else ""))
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
    BpScene {
        FeatureScaffold("Ban & Pick", onBack = ::back) {
            Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                (error ?: connectionError)?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = AppDanger) }
                AnimatedContent(page, transitionSpec = {
                    (fadeIn(appTween(180)) + slideInVertically(appTween(220)) { it / 14 }) togetherWith fadeOut(appTween(100))
                }, label = "bp-page") { target ->
                    when (target) {
                        BpPage.HOME, BpPage.ONLINE -> Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Column(Modifier.widthIn(max = 620.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (target == BpPage.HOME) {
                                    BpEntry("面对面 BP", "同一设备轮流禁选", Icons.Default.Groups, BpRed) { navigate(BpPage.LOCAL_SETUP) }
                                    BpEntry("在线 BP", "创建房间或使用加入码", Icons.Default.Public, BpCyan) { navigate(BpPage.ONLINE) }
                                    if (local != null) BpEntry(
                                        if (local?.phase == "done") "上次面对面结果" else "继续面对面 BP",
                                        "本机对局", Icons.Default.History, BpYellow,
                                    ) { navigate(BpPage.LOCAL_ROOM) }
                                } else {
                                    BpEntry("创建房间", "担任本房裁判", Icons.Default.Add, BpCyan) { navigate(BpPage.CREATE) }
                                    BpEntry("加入房间", "输入六位加入码", Icons.AutoMirrored.Filled.Login, BpGreen) { navigate(BpPage.JOIN) }
                                    if (code.isNotEmpty()) BpEntry("返回房间", code, Icons.Default.History, BpYellow) {
                                        online = null
                                        navigate(BpPage.ONLINE_ROOM)
                                    }
                                }
                            }
                        }
                        BpPage.JOIN -> BpJoin(busy) { joinCode, password, nickname ->
                            request { repo.bpRoom(joinCode, "/join", buildJsonObject {
                                put("password", password)
                                put("nickname", nickname)
                            }) }
                        }
                        BpPage.CREATE, BpPage.LOCAL_SETUP -> BpSetup(catalog, target == BpPage.CREATE, busy, local?.phase?.let { it!="done" } == true) { rules, pool, starts, ends, password, requestId, names ->
                            if (target == BpPage.CREATE) request {
                                repo.bpRoom("", body = buildJsonObject {
                                    put("rules", bpJson.encodeToJsonElement(rules))
                                    put("requestId", requestId)
                                    put("starts", starts); put("ends", ends); put("password", password)
                                })
                            } else {
                                saveLocal(rules.start(pool).copy(playerNames = names))
                                navigate(BpPage.LOCAL_ROOM)
                            }
                        }
                        BpPage.LOCAL_ROOM, BpPage.ONLINE_ROOM -> {
                            val isLocal = target == BpPage.LOCAL_ROOM
                            val room = if (isLocal) local else online?.takeIf { it.code == code }
                            if (room == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (connectionError == null) CircularProgressIndicator() else TextButton(onClick = ::back) { Text("返回") }
                            } else BpBoard(room, busy, songInfo) { player, slot ->
                                if (isLocal) saveLocal(room.localMove(player, slot))
                                else request { repo.bpRoom(room.code, "/action", buildJsonObject {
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
private fun BpEntry(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector,
    tint: androidx.compose.ui.graphics.Color, click: () -> Unit) {
    Surface(onClick = click, shape = BpShape, color = BpPanelColor, border = BorderStroke(1.dp, tint.copy(alpha = .35f))) {
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Surface(shape = BpShape, color = tint.copy(alpha = .12f)) {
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
private fun BpJoin(busy: Boolean, join: (String, String, String) -> Unit) {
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
