package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import coil.imageLoader
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.IOException
import kotlin.math.pow

class AppRepository(
    context: Context,
    baseUrl: String,
) {
    private val appContext = context.applicationContext
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }
    private val api = PhiApiClient(baseUrl, json)
    private val localQrClient = TapTapLocalQrClient(json)
    private val sessionStore = SecureSessionStore(context)
    private val cacheStore = CacheStore(context, json)
    private val songCatalog = SongCatalog(context)
    private val songScoreImageRenderer = SongScoreImageRenderer(appContext)
    private val analysisImageRenderer by lazy { AnalysisImageRenderer(appContext) }
    private val preferences = context.getSharedPreferences("app_preferences", Context.MODE_PRIVATE)
    @Volatile private var activeUnknownSongIds: Set<String> = emptySet()
    private val refreshMutex = Mutex()
    private val legacyConstantsMutex = Mutex()

    init {
        cacheStore.rewindRevision = songCatalog.rewindConstants.revision
        activeUnknownSongIds = preferences.getStringSet("active_unknown_song_ids", emptySet<String>()).orEmpty().toSet()
        songCatalog.setHiddenSongIds(activeUnknownSongIds)
    }

    // JWT subject is used only to isolate local caches; the server authenticates every operation.
    internal val chartTagOwner: String? get() = sessionStore.cacheOwner()
    internal suspend fun chartTagRequest(path: String, body: String? = null, method: String = "GET"): String =
        authenticatedCall { token -> api.chartTagRequest(token, path, body, method) }
    internal suspend fun prefetchAnalysisArtwork(analysis:ComprehensiveAnalysis) = analysisImageRenderer.prefetch(analysis)
    private fun analysisImageDirectory(owner: String): java.io.File {
        require(owner.matches(Regex("[A-Za-z0-9_-]{1,160}")))
        return java.io.File(appContext.filesDir, "analysis-images/$owner")
    }
    internal fun cachedAnalysisImage(owner: String, analysis: ComprehensiveAnalysis?): java.io.File? = runCatching {
        if (owner != chartTagOwner || analysis == null || timeRewindMode) return@runCatching null
        val directory = analysisImageDirectory(owner)
        val revision = java.io.File(directory, "revision.txt")
        java.io.File(directory, "latest.png").takeIf { it.isFile && revision.readText() == analysis.imageRevision() }
    }.getOrNull()
    internal suspend fun renderComprehensiveAnalysis(owner: String, analysis: ComprehensiveAnalysis, snapshot: B30Snapshot, offline: Boolean, progress: (Float) -> Unit): AnalysisImageResult {
        check(!timeRewindMode && owner == chartTagOwner) { "当前账号已切换，请重新打开综合分析" }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            check(!timeRewindMode && owner == chartTagOwner) { "当前账号已切换，请重新打开综合分析" }
            val directory = analysisImageDirectory(owner).apply { mkdirs() }
            val revision = java.io.File(directory, "revision.txt")
            // A new renderer revision invalidates the old low-resolution server image.
            revision.delete()
            val file = java.io.File(directory, "latest.png")
            val result = analysisImageRenderer.render(analysis,snapshot,file,offline,progress)
            check(!timeRewindMode && owner == chartTagOwner) { "当前账号已切换，请重新打开综合分析" }
            java.io.File(directory,"artwork-missing.txt").writeText(result.artworkMissing.toString())
            revision.writeText(analysis.imageRevision())
            result
        }
    }
    internal fun analysisImageArtworkMissing(owner: String): Boolean = runCatching {
        owner == chartTagOwner && java.io.File(analysisImageDirectory(owner),"artwork-missing.txt").readText().toBoolean()
    }.getOrDefault(false)
    internal fun readChartTagCache(owner: String, name: String): String? = runCatching {
        require(owner.matches(Regex("[A-Za-z0-9_-]{1,160}")) && name.matches(Regex("[A-Za-z0-9_-]{1,200}")))
        java.io.File(appContext.filesDir, "chart-tags/$owner/$name.json").takeIf { it.exists() }?.readText()
    }.getOrNull()
    internal suspend fun writeChartTagCache(owner: String, name: String, value: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (chartTagOwner != owner) return@withContext
        require(owner.matches(Regex("[A-Za-z0-9_-]{1,160}")) && name.matches(Regex("[A-Za-z0-9_-]{1,200}")))
        val file = java.io.File(appContext.filesDir, "chart-tags/$owner/$name.json")
        file.parentFile?.mkdirs()
        val atomic = android.util.AtomicFile(file)
        val stream = atomic.startWrite()
        try { stream.write(value.toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) } catch (error: Throwable) { atomic.failWrite(stream); throw error }
    }

    val hasSession: Boolean get() = sessionStore.hasSession()
    val hasStoredSessionToken: Boolean get() = sessionStore.hasStoredSessionToken()
    val moderationRefreshRequests get() = api.moderationRefreshRequests
    val unknownTrackIds: Set<String> get() = activeUnknownSongIds
    fun isSongVisible(songId: String): Boolean = songCatalog.isVisible(songId)
    val timeRewindMode: Boolean get() = songCatalog.timeRewindMode
    val timeRewindRevision: String get() = songCatalog.rewindConstants.revision
    suspend fun refreshLegacyConstants(): Boolean = legacyConstantsMutex.withLock {
        val data = api.fetchLegacyConstants(timeRewindRevision) ?: return@withLock false
        val changed = songCatalog.rewindConstants.install(data)
        cacheStore.rewindRevision = timeRewindRevision
        changed
    }
    fun setTimeRewindMode(enabled: Boolean) { songCatalog.timeRewindMode = enabled }
    val shouldShowTimeRewindReminder: Boolean get() = !preferences.getBoolean("time_rewind_exit_reminder_shown", false)
    fun markTimeRewindReminderShown() { preferences.edit().putBoolean("time_rewind_exit_reminder_shown", true).apply() }
    fun sanitizeSnapshot(snapshot: B30Snapshot): B30Snapshot = snapshot.withCatalogFallbacks().let {
        if (timeRewindMode) songCatalog.rewindConstants.snapshot(it) { id -> songCatalog[id] } else it
    }
    fun isRksGuessStatusVisible(status: RksGuessStatus): Boolean =
        (status.clues + status.clueHistory.flatMap { it.clues }).all { songCatalog.isVisible(it.songId) }
    val newUiEnabled: Boolean get() = preferences.getBoolean("new_ui_enabled", true)

    fun setNewUiEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("new_ui_enabled", enabled).apply()
    }

    val isDarkTheme: Boolean get() = preferences.getBoolean("dark_theme", false)
    val autoRefreshOnLaunch: Boolean get() = preferences.getBoolean("auto_refresh_on_launch", true)
    val autoCheckAppUpdates: Boolean get() = preferences.getBoolean("auto_check_app_updates", true)
    val showNavigationHandle: Boolean get() = preferences.getBoolean("show_navigation_handle", true)
    val useSwipeNavigation: Boolean get() = preferences.getBoolean("use_swipe_navigation", false)
    val b30ImageStyle: B30ImageStyle
        get() = B30ImageStyle.fromPreference(preferences.getString("b30_image_style", null))
    val songScoreImageStyle: SongScoreImageStyle
        get() = SongScoreImageStyle.fromPreference(preferences.getString("song_score_image_style", null))
    val navigationHandlePosition: Float get() = preferences.getFloat("navigation_handle_position", 0.5f)
        .coerceIn(0f, 1f)
    val shouldGenerateInitialImagePair: Boolean
        get() = !preferences.getBoolean("initial_image_pair_pre0976_p30v2_generated", false)
    val shouldShowNavigationGuide: Boolean get() = !preferences.getBoolean("navigation_drawer_guide_shown", false)
    val shouldShowRksTrendGuide: Boolean get() = !preferences.getBoolean("rks_trend_guide_shown", false)
    fun markRksTrendGuideShown() { preferences.edit().putBoolean("rks_trend_guide_shown", true).apply() }
    suspend fun fetchRksHistory(cursor: String? = null): RksHistoryResponse =
        authenticatedCall { token -> api.fetchRksHistory(token, cursor) }
    val shouldShowExperienceSurveyPrompt: Boolean
        get() = !preferences.getBoolean("experience_survey_prompt_pre0975_shown", false)
    val cachedImage: File get() = if (timeRewindMode) cacheStore.rewindImageFile else cacheStore.imageFile
    val cachedP30Image: File get() = if (timeRewindMode) cacheStore.rewindP30ImageFile else cacheStore.p30ImageFile
    val cachedCustomB30Image: File get() = cacheStore.customB30ImageFile
    val cachedCustomP30Image: File get() = cacheStore.customP30ImageFile
    val shouldShowImagePagerGuide: Boolean
        get() = !preferences.getBoolean("image_pager_guide_pre0976_shown", false)
    val shouldShowSuggestionSwipeGuide: Boolean
        get() = !preferences.getBoolean("suggestion_swipe_guide_pre0979_shown", false)
    val rksCalculatorDraft: RksCalculatorDraft
        get() = preferences.getString("rks_calculator_draft_pre0978", null)
            ?.let { encoded ->
                runCatching {
                hideUnknownDraftCharts(json.decodeFromString(RksCalculatorDraft.serializer(), encoded).normalized())
                }.getOrNull()
            }
            ?: RksCalculatorDraft()
    val suggestionNotificationsEnabled: Boolean
        get() = SuggestionNotificationManager.isEnabled(appContext)

    suspend fun fetchPendingAnnouncement(): AppAnnouncement? {
        if (TestRelease.enabled) return null // The launch dialog owns the test notice.
        val announcement = api.fetchAppAnnouncement()
        val lastSeenId = preferences.getString("last_seen_announcement_id", null)
        if (!announcement.isDisplayableAfter(lastSeenId)) return null
        return announcement
    }

    internal fun markAnnouncementSeen(id: String) {
        preferences.edit().putString("last_seen_announcement_id", id).apply()
    }

    suspend fun fetchAnnouncementHistory(): List<AppAnnouncement> =
        if (TestRelease.enabled) listOf(TestRelease.notice) else api.fetchAppAnnouncementHistory().displayableItems()

    suspend fun fetchSponsors(): List<String> = api.fetchAppSponsors().names
    internal suspend fun publishSponsorThanks() {
        val owner = sessionStore.cacheOwner() ?: return
        val session = validSession(allowNetworkFailure = true)
        if (sessionStore.cacheOwner() != owner || sessionStore.read()?.accessToken != session.accessToken) return
        val events = api.sponsorThanks(session.accessToken)
        SponsorThanksNotification.publish(appContext, events) { sessionStore.cacheOwner() == owner }
    }

    internal val sponsorPromptSuppressed: Boolean
        get() = sponsorPromptSuppressed(preferences, sessionStore.cacheOwner())

    suspend fun sponsorSettings(visible: Boolean? = null): SponsorSettings {
        val owner = sessionStore.cacheOwner()
        val settings = authenticatedCall { token -> api.sponsorSettings(token, visible) }
        check(owner == sessionStore.cacheOwner()) { "当前账号已切换" }
        if (settings.isSponsor && owner != null) suppressSponsorPrompt(preferences, owner)
        return settings
    }

    internal fun claimSponsorPromptForVisit(): Boolean =
        !sponsorPromptSuppressed && claimSponsorPromptForVisit(preferences)

    internal fun completeSponsorVisit() {
        if (!sponsorPromptSuppressed) completeSponsorVisit(preferences)
    }

    fun constantTableEntries(): List<ConstantTableEntry> = songCatalog.constantTableEntries()

    internal fun bpCatalog(): List<BpChart> = songCatalog.bpCatalog()

    fun searchCatalogSongs(query: String): List<SongInfo> = songCatalog.search(query)

    suspend fun searchAchievementSongs(query: String): List<SongInfo> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return emptyList()
        val localMatches = songCatalog.search(normalized, limit = 100)
        if (localMatches.isNotEmpty()) return localMatches
        val remoteMatches = authenticatedCall { token ->
            val found = mutableListOf<RemoteSongInfo>()
            var offset = 0
            do {
                val page = api.searchSongs(token, normalized, offset)
                found.addAll(page.items)
                offset += page.items.size
            } while (page.hasMore && page.items.isNotEmpty() && offset < 10000)
            found
        }
            .filter { songCatalog.isVisible(it.id) }
            .map { remote -> songCatalog[remote.id] ?: songCatalog.resolveRemote(remote) }
        return (remoteMatches + localMatches).distinctBy(SongInfo::id)
    }

    suspend fun fetchChartAchievementRates(songId: String, difficulty: String): ChartAchievementResponse {
        require(songCatalog.isVisible(songId)) { "这首曲目尚未被后端曲库收录" }
        return authenticatedCall { token -> api.fetchChartAchievementRates(token, songId, difficulty) }
    }

    suspend fun loadCachedSongCatalog(): Boolean {
        val cached = cacheStore.readSongCatalog() ?: return false
        if (songCatalog.version != null) return false
        if (cached.version.isBlank() || cached.items.isEmpty()) return false
        songCatalog.applyRemoteCatalog(cached)
        return true
    }

    suspend fun refreshSongCatalog(): Boolean {
        val remote = api.fetchSongCatalog(songCatalog.version) ?: return false
        require(remote.version.matches(Regex("[0-9a-fA-F]{64}"))) { "服务器曲库版本无效" }
        require(remote.items.isNotEmpty()) { "服务器曲库为空" }
        require(remote.items.map(RemoteSongInfo::id).distinct().size == remote.items.size) {
            "服务器曲库包含重复曲目"
        }
        cacheStore.saveSongCatalog(remote)
        songCatalog.applyRemoteCatalog(remote)
        return true
    }

    fun songDetail(songId: String, snapshot: B30Snapshot?): SongScoreResult? {
        if (!songCatalog.isVisible(songId)) return null
        val song = songCatalog[songId] ?: return null
        val records = snapshot?.scoreRecords.orEmpty()
            .asSequence()
            .filter { it.songId == songId }
            .sortedBy { difficultyOrder(it.difficulty) }
            .map { record ->
                SongDifficultyScore(
                    difficulty = record.difficulty,
                    score = record.score,
                    accuracy = record.accuracy,
                    isFullCombo = record.isFullCombo,
                    chartConstant = song.chartConstants[record.difficulty.uppercase()] ?: record.chartConstant,
                    rankingScore = record.rks,
                    pushAcc = record.pushAcc,
                    pushAccHint = record.pushAccHint,
                )
            }
            .toList()
        return SongScoreResult(
            songId = song.id,
            songName = song.name,
            composer = song.composer,
            illustrator = song.illustrator,
            chapter = song.chapter,
            charts = song.charts,
            records = records,
            release = song.release,
        )
    }

    fun setDarkTheme(enabled: Boolean) {
        preferences.edit().putBoolean("dark_theme", enabled).apply()
    }

    fun setAutoRefreshOnLaunch(enabled: Boolean) {
        preferences.edit().putBoolean("auto_refresh_on_launch", enabled).apply()
    }

    fun setAutoCheckAppUpdates(enabled: Boolean) {
        preferences.edit().putBoolean("auto_check_app_updates", enabled).apply()
    }

    fun setShowNavigationHandle(enabled: Boolean) {
        preferences.edit().putBoolean("show_navigation_handle", enabled).apply()
    }

    fun setB30ImageStyle(style: B30ImageStyle) {
        preferences.edit().putString("b30_image_style", style.preferenceValue).apply()
    }

    fun setSongScoreImageStyle(style: SongScoreImageStyle) {
        preferences.edit().putString("song_score_image_style", style.preferenceValue).apply()
    }

    fun setNavigationHandlePosition(position: Float) {
        preferences.edit().putFloat("navigation_handle_position", position.coerceIn(0f, 1f)).apply()
    }

    fun setRksCalculatorDraft(draft: RksCalculatorDraft) {
        val encoded = json.encodeToString(RksCalculatorDraft.serializer(), hideUnknownDraftCharts(draft.normalized()))
        preferences.edit().putString("rks_calculator_draft_pre0978", encoded).apply()
    }

    fun sanitizeRksCalculatorDraft(draft: RksCalculatorDraft): RksCalculatorDraft =
        hideUnknownDraftCharts(draft.normalized())

    private fun hideUnknownDraftCharts(draft: RksCalculatorDraft): RksCalculatorDraft {
        fun filter(charts: List<CustomChartDraft>) = charts.map { chart ->
            if (chart.songId.isNotBlank() && !songCatalog.isVisible(chart.songId)) CustomChartDraft()
            else chart
        }
        return draft.copy(
            customB30Charts = filter(draft.customB30Charts),
            customP30Charts = filter(draft.customP30Charts),
        )
    }

    fun markNavigationGuideShown() {
        preferences.edit().putBoolean("navigation_drawer_guide_shown", true).apply()
    }

    fun markExperienceSurveyPromptShown() {
        preferences.edit().putBoolean("experience_survey_prompt_pre0975_shown", true).apply()
    }

    fun markInitialImagePairGenerated() {
        preferences.edit().putBoolean("initial_image_pair_pre0976_p30v2_generated", true).apply()
    }

    fun markImagePagerGuideShown() {
        preferences.edit().putBoolean("image_pager_guide_pre0976_shown", true).apply()
    }

    fun setUseSwipeNavigation(enabled: Boolean) {
        preferences.edit().putBoolean("use_swipe_navigation", enabled).apply()
    }

    fun markSuggestionSwipeGuideShown() {
        preferences.edit().putBoolean("suggestion_swipe_guide_pre0979_shown", true).apply()
    }

    fun storedSessionToken(): String? = sessionStore.readSessionToken()

    suspend fun cachedSnapshot(): B30Snapshot? = cacheStore.readSnapshot()?.let(::sanitizeSnapshot)

    suspend fun checkAppUpdate(currentVersionCode: Int): AppUpdateManifest? {
        if (TestRelease.enabled) return null
        val update = api.fetchAppUpdate()
        require(update.versionCode > 0 && update.versionName.isNotBlank()) { "更新清单版本信息无效" }
        require(update.apkUrl.isNotBlank()) { "更新清单缺少安装包地址" }
        require(update.sha256.matches(Regex("[0-9A-Fa-f]{64}"))) { "更新清单校验值无效" }
        return update.takeIf { it.isNewerThan(currentVersionCode) }
    }

    suspend fun downloadAppUpdate(
        update: AppUpdateManifest,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val safeVersion = update.versionName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destination = File(appContext.filesDir, "updates/Phi-Score-Query-$safeVersion.apk")
        val file = api.downloadAppUpdate(update, destination, File(appContext.applicationInfo.sourceDir), onProgress)
        try {
            verifyDownloadedApk(file, update)
            file
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    suspend fun loginWithSessionToken(rawToken: String) {
        val token = rawToken.trim()
        require(token.isNotEmpty()) { "SessionToken 不能为空" }
        val response = try {
            api.exchangeSession(token)
        } catch (error: ApiException) {
            if (error.statusCode == 403) sessionStore.saveSessionTokenForAppeal(token)
            throw error
        }
        saveSession(response, sessionToken = token)
    }

    fun rememberSessionTokenForAppeal(token: String) {
        if (token.isNotBlank()) sessionStore.saveSessionTokenForAppeal(token)
    }

    suspend fun userModerationStatus(sessionToken: String? = sessionStore.readSessionToken()): UserModerationStatus {
        val token = sessionToken?.trim().orEmpty()
        require(token.isNotEmpty()) { "未找到可用于查询限制状态的 SessionToken" }
        return api.userModerationStatus(token)
    }

    suspend fun submitModerationAppeal(
        restrictionType: String,
        body: String,
        images: List<ByteArray>,
    ): ModerationAppealReceipt {
        val token = sessionStore.readSessionToken()?.trim().orEmpty()
        require(token.isNotEmpty()) { "未找到可用于提交申诉的 SessionToken" }
        return api.submitModerationAppeal(
            ModerationAppealDraft(
                sessionToken = token,
                restrictionType = restrictionType,
                body = body.trim(),
                images = images.map { Base64.encodeToString(it, Base64.NO_WRAP) },
            ),
        )
    }

    suspend fun createQr(): QrCodeCreateResponse = api.createQrCode()

    suspend fun createLocalQr(): LocalQrCode = localQrClient.create()

    suspend fun awaitLocalQrConfirmation(
        qr: LocalQrCode,
        onStatus: suspend (String) -> Unit,
    ) {
        while (true) {
            when (val result = localQrClient.poll(qr)) {
                LocalQrPollResult.Pending -> onStatus("等待 TapTap 扫码")
                LocalQrPollResult.Scanned -> onStatus("已扫码，请在 TapTap 中确认")
                is LocalQrPollResult.Confirmed -> {
                    onStatus("正在建立安全会话")
                    loginWithSessionToken(result.sessionToken)
                    return
                }
            }
            delay(qr.intervalSeconds.coerceIn(2L, 10L) * 1_000L)
        }
    }

    suspend fun awaitQrConfirmation(
        qr: QrCodeCreateResponse,
        onStatus: suspend (String) -> Unit,
    ) {
        repeat(120) {
            val result = api.qrStatus(qr.qrId)
            when (result.status) {
                "Confirmed" -> {
                    val rawToken = result.sessionToken
                        ?: throw IllegalStateException("二维码已确认，但服务器未返回 SessionToken")
                    onStatus("正在建立安全会话")
                    loginWithSessionToken(rawToken)
                    return
                }
                "Expired" -> throw IllegalStateException("二维码已过期，请重新生成")
                "Error" -> throw IllegalStateException(result.message ?: "二维码登录失败")
                "Scanned" -> onStatus("已扫码，请在 TapTap 中确认")
                else -> onStatus("等待 TapTap 扫码")
            }
            delay((result.retryAfter ?: 3L).coerceIn(2L, 10L) * 1_000L)
        }
        throw IllegalStateException("二维码登录超时，请重新生成")
    }

    fun decodeQrSvg(dataUrl: String): ByteArray {
        val encoded = dataUrl.substringAfter("base64,", missingDelimiterValue = "")
        require(encoded.isNotBlank()) { "服务器返回的二维码格式无效" }
        return Base64.decode(encoded, Base64.DEFAULT)
    }

    suspend fun fetchB30(): B30Snapshot {
        val previous = cacheStore.readSnapshot()?.withCatalogFallbacks()
        return authenticatedCall { token ->
            val response = api.fetchB30(token)
            activateUnknownTrackIds(response.unknownSongIds)
            val scoreRecords = response.toScoreSnapshot()
            val canCompare = previous?.scoreRecords?.isNotEmpty() == true
            val updatedScores = if (canCompare) {
                detectUpdatedScores(previous.scoreRecords, scoreRecords)
            } else {
                emptyList()
            }
            val snapshot = response.toSnapshot(
                scoreRecords = scoreRecords,
                updatedScores = updatedScores,
                hasUpdateComparison = canCompare,
            )
            cacheStore.saveSnapshot(snapshot)
            snapshot
        }
    }

    fun newlyUnknownSongIds(songIds: List<String>): List<String> {
        val key = "notified_unknown_song_ids"
        val currentIds = songIds.filter(String::isNotBlank).toSet()
        val previousIds = preferences.getStringSet(key, emptySet<String>()).orEmpty().toSet()
        val newlyDetected = (currentIds - previousIds).sorted()
        val updatedIds = if (currentIds.isEmpty()) emptySet() else previousIds + currentIds
        preferences.edit().putStringSet(key, updatedIds).apply()
        return newlyDetected
    }

    suspend fun activateUnknownTrackIds(songIds: Collection<String>) {
        val next = songIds.asSequence().filter(String::isNotBlank).toSet()
        val previous = activeUnknownSongIds
        activeUnknownSongIds = next
        preferences.edit().putStringSet("active_unknown_song_ids", next).apply()
        songCatalog.setHiddenSongIds(next)
        if (previous != next) {
            cacheStore.deleteImage()
            cacheStore.deleteCustomRankingImages()
            songScoreImageRenderer.clear()
        }
    }

    suspend fun checkin(month: String, submit: Boolean): CheckinStatus =
        authenticatedCall { token -> api.checkin(token, month, submit) }.withoutUnknownTrack()
    suspend fun checkinLeaderboard(): CheckinLeaderboard =
        authenticatedCall { token -> api.checkinLeaderboard(token) }
    suspend fun checkinTimeLeaderboard(): CheckinTimeLeaderboard =
        authenticatedCall { token -> api.checkinTimeLeaderboard(token) }

    internal val defaultLetterCount: Int?
        get() = preferences.getInt("music_game_default_letter_count", 0).takeIf { it in 1..20 }

    internal fun setDefaultLetterCount(count: Int) {
        preferences.edit().putInt("music_game_default_letter_count", count).apply()
    }

    internal suspend fun bpRoom(code: String, operation: String = "", body: kotlinx.serialization.json.JsonObject? = null): BpRoom =
        authenticatedCall { api.bpRoom(it, code, operation, body) }

    suspend fun createMusicGame(kind: String, mode: String, count: Int, maxPlayers: Int, scopes: List<String>): MusicGameStatus =
        authenticatedCall { api.createMusicGame(it, kind, mode, count, maxPlayers, scopes) }
    suspend fun fetchMusicGameScopes(): List<MusicGameScope> = authenticatedCall { api.fetchMusicGameScopes(it) }
    suspend fun joinMusicGame(code:String):MusicGameStatus = authenticatedCall { api.joinMusicGame(it,code) }
    suspend fun musicGameLeaderboard(kind:String,board:String,count:Int):MusicGameLeaderboard = authenticatedCall { api.fetchMusicGameLeaderboard(it,kind,board,count) }
    suspend fun fetchMusicGame(id: String): MusicGameStatus = authenticatedCall { api.fetchMusicGame(it, id) }
    suspend fun musicGameAction(
        id: String, action: String, text: String = "", slot: Int? = null, expectedRound: Int? = null,
        expectedMatch: Int? = null, songCount: Int? = null,
    ): MusicGameStatus =
        authenticatedCall { api.musicGameAction(it, id, action, text, slot, expectedRound, expectedMatch, songCount) }
    internal fun guessArtworkSession() = GuessArtworkSession(appContext)

    suspend fun fetchMusicGameArtwork(id: String, expectedMatch: Int): ByteArray =
        authenticatedCall { api.fetchMusicGameArtwork(it, id, expectedMatch) }
    suspend fun fetchMusicGameArtworkSource(id: String, round: Int, expectedMatch: Int): ByteArray =
        authenticatedCall { api.fetchMusicGameArtworkSource(it, id, round, expectedMatch) }

    suspend fun startRksGuess(mode: String): RksGuessStatus =
        authenticatedCall { token -> api.startRksGuess(mode, token) }.withoutUnknownTracks()

    suspend fun fetchRksGuess(gameId: String): RksGuessStatus =
        authenticatedCall { token -> api.fetchRksGuess(token, gameId) }.withoutUnknownTracks()

    suspend fun fetchRksGuessLeaderboard(): RksGuessWinLeaderboard =
        authenticatedCall { token -> api.fetchRksGuessLeaderboard(token) }

    suspend fun submitRksGuessAnswer(gameId: String, answer: Double): RksGuessStatus =
        authenticatedCall { token -> api.submitRksGuessAnswer(token, gameId, answer) }.withoutUnknownTracks()

    suspend fun continueRksGuessRound(gameId: String): RksGuessStatus =
        authenticatedCall { token -> api.continueRksGuessRound(token, gameId) }.withoutUnknownTracks()

    suspend fun leaveRksGuess(gameId: String) = authenticatedCall { token ->
        api.leaveRksGuess(token, gameId)
    }

    suspend fun searchSongScores(query: String): List<SongScoreResult> {
        val normalized = query.trim()
        require(normalized.isNotEmpty()) { "请输入曲名、曲师或曲目 ID" }
        return authenticatedCall { token ->
            val remoteMatches = if (songCatalog.search(normalized, limit = 1).isNotEmpty()) emptyList()
                else runCatching { api.searchSongs(token, normalized).items }.getOrDefault(emptyList())
            val save = api.fetchB30(token)
            activateUnknownTrackIds(save.unknownSongIds)
            save.toSongResults(normalized, remoteMatches)
        }
    }

    suspend fun fetchLeaderboard(snapshot: B30Snapshot? = null): LeaderboardSnapshot {
        // 只有同一次个人成绩刷新可复用快照；手动刷新排行榜始终读取当前存档并更新缓存。
        val currentSnapshot = snapshot ?: fetchB30()
        return authenticatedCall { token ->
            fetchConsistentLeaderboard(
                snapshot = currentSnapshot,
                fetchTop = { api.fetchLeaderboard(token) },
                fetchMe = { api.fetchLeaderboardMe(token) },
            )
        }
    }

    internal suspend fun fetchNextLeaderboardPage(board: LeaderboardSnapshot): LeaderboardSnapshot {
        if (!board.hasMore) return board
        return authenticatedCall { token ->
            board.appendPage(api.fetchLeaderboard(token, offset = board.entries.size, cursor = board.nextCursor, pageSize = 1000))
        }
    }

    suspend fun renderB30(
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        width: Int = 1440,
    ): File {
        val rewind = timeRewindMode
        val revision = if (rewind) timeRewindRevision else null
        return authenticatedCall { token ->
            val bytes = api.renderB30(token, width.coerceIn(900, 2400), style, isDarkTheme, rewind,
                revision, cacheStore.readSnapshot()?.playerProfile?.nickname)
            check(!rewind || revision == timeRewindRevision) { "旧定数已更新，请重新生成" }
            cacheStore.saveImage(
                bytes, RankingImageKind.B30, rewind, revision,
            )
        }
    }

    suspend fun renderBestN(
        n: Int,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        width: Int = 1440,
    ): File {
        check(!timeRewindMode) { "时间回溯模式不支持 Best N 图片" }
        requireBestNImageCount(n)
        return authenticatedCall { token ->
            cacheStore.saveBestNImage(
                api.renderBestN(token, n, width.coerceIn(900, 2400), style, isDarkTheme, cacheStore.readSnapshot()?.playerProfile?.nickname),
            )
        }
    }

    suspend fun renderP30(
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        width: Int = 1440,
    ): File {
        check(!timeRewindMode) { "时间回溯模式不支持 P30" }
        val rewind = timeRewindMode
        return authenticatedCall { token ->
            cacheStore.saveImage(
                api.renderP30(token, width.coerceIn(900, 2400), style, isDarkTheme, rewind, cacheStore.readSnapshot()?.playerProfile?.nickname),
                RankingImageKind.P30, rewind,
            )
        }
    }

    suspend fun renderCustomRankingImage(
        ranking: String,
        scores: List<CustomRankingImageScore>,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        width: Int = 1440,
    ): File = authenticatedCall { token ->
        require(scores.none { it.songId.isNotBlank() && !songCatalog.isVisible(it.songId) }) {
            "这首曲目尚未被后端曲库收录，暂不能生成自定义 BP30"
        }
        cacheStore.saveCustomRankingImage(
            api.renderCustomRanking(
                accessToken = token,
                width = width.coerceIn(900, 2400),
                ranking = ranking,
                scores = scores,
                style = style,
                isDarkTheme = isDarkTheme,
            ),
            ranking = ranking,
        )
    }

    fun cachedSongImage(songId: String, style: SongScoreImageStyle): File =
        songScoreImageRenderer.cachedFile(songId, style, timeRewindMode, if (timeRewindMode) timeRewindRevision else null)

    suspend fun renderSongScoreImage(song: SongScoreResult, style: SongScoreImageStyle): File {
        require(songCatalog.isVisible(song.songId)) { "这首曲目尚未被后端曲库收录" }
        return songScoreImageRenderer.render(song, style, timeRewindMode, if (timeRewindMode) timeRewindRevision else null)
    }

    suspend fun deleteCachedSongImages() {
        songScoreImageRenderer.clear()
    }

    suspend fun deleteCachedB30Image() {
        cacheStore.deleteImage()
    }

    suspend fun clearCustomRankingImage() {
        cacheStore.deleteCustomRankingImages()
    }

    suspend fun logout() {
        sessionStore.read()?.let { stored -> runCatching { api.logout(stored.accessToken) } }
        sessionStore.clear()
        SponsorThanksNotification.clearVisible(appContext)
        cacheStore.clear()
        songScoreImageRenderer.clear()
        songCatalog.resetToBundled()
    }

    private fun CheckinStatus.withoutUnknownTrack(): CheckinStatus = copy(
        today = today?.let { record ->
            record.copy(chart = record.chart?.takeIf { songCatalog.isVisible(it.songId) })
        },
    )

    private fun RksGuessStatus.withoutUnknownTracks(): RksGuessStatus {
        val isVisible: (RksGuessClue) -> Boolean = { songCatalog.isVisible(it.songId) }
        val current = clues.filter(isVisible)
        val history = clueHistory.mapNotNull { group ->
            group.copy(clues = group.clues.filter(isVisible)).takeIf { it.clues.isNotEmpty() }
        }
        val hidden = current.size != clues.size || history.sumOf { it.clues.size } != clueHistory.sumOf { it.clues.size }
        return copy(
            clues = current,
            clueHistory = history,
            myRks = if (hidden) null else myRks,
            opponentRks = if (hidden) null else opponentRks,
            targetRks = if (hidden) null else targetRks,
        )
    }

    suspend fun createSuggestionPost(
        description: String,
        imageBytes: ByteArray,
        imageMimeType: String,
    ): SuggestionPost = authenticatedCall { token ->
        api.createSuggestionPost(token, description, imageBytes, imageMimeType)
    }

    suspend fun fetchRandomSuggestion(excludedIds: List<String> = emptyList()): SuggestionPost =
        authenticatedCall { token -> api.fetchRandomSuggestion(token, excludedIds) }

    suspend fun fetchSuggestionPost(postId: String): SuggestionPost =
        authenticatedCall { token -> api.fetchSuggestionPost(token, postId) }

    suspend fun createFeedback(draft: FeedbackDraft): Feedback = authenticatedCall { api.createFeedback(it, draft) }
    suspend fun feedbackList(offset: Int = 0, notifications: Boolean = false): List<Feedback> = authenticatedCall { api.feedbackList(it, offset, notifications) }
    suspend fun feedbackRead(id: String, revision: Long): Boolean = authenticatedCall { api.feedbackRead(it, id, revision) }
    suspend fun feedbackImage(id: String, position: Int): ByteArray = authenticatedCall { api.feedbackImage(it, id, position) }
    suspend fun feedbackUpdates(cursor: String?): FeedbackUpdates = authenticatedCall { api.feedbackUpdates(it, cursor) }
    suspend fun fetchOwnSuggestionPosts(): List<SuggestionPost> =
        authenticatedCall { token -> api.fetchOwnSuggestionPosts(token) }

    suspend fun fetchCommentedSuggestionPosts(): List<SuggestionPost> =
        authenticatedCall { token -> api.fetchCommentedSuggestionPosts(token) }

    suspend fun createSuggestionComment(
        postId: String,
        text: String,
        imageBytes: ByteArray? = null,
        imageMimeType: String? = null,
    ): SuggestionComment = authenticatedCall { token ->
        api.createSuggestionComment(token, postId, text, imageBytes, imageMimeType)
    }

    suspend fun deleteSuggestionPost(postId: String) = authenticatedCall { token ->
        api.deleteSuggestionPost(token, postId)
    }

    suspend fun deleteSuggestionComment(commentId: String) = authenticatedCall { token ->
        api.deleteSuggestionComment(token, commentId)
    }

    suspend fun fetchSuggestionNotifications(after: String): SuggestionNotificationResponse =
        authenticatedCall { token -> api.fetchSuggestionNotifications(token, after) }

    fun setSuggestionNotificationsEnabled(enabled: Boolean) {
        SuggestionNotificationManager.setEnabled(appContext, enabled)
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    suspend fun clearCache() {
        cacheStore.clear()
        songScoreImageRenderer.clear()
        songCatalog.resetToBundled()
        appContext.imageLoader.memoryCache?.clear()
        appContext.imageLoader.diskCache?.clear()
    }

    @Suppress("DEPRECATION")
    private fun verifyDownloadedApk(file: File, update: AppUpdateManifest) {
        val packageManager = appContext.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
        } else {
            PackageManager.GET_SIGNATURES
        }
        val archive = packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: throw SecurityException("下载文件不是有效的 Android 安装包")
        if (archive.packageName != appContext.packageName) {
            throw SecurityException("安装包包名与当前应用不一致")
        }
        val archiveVersionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            archive.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            archive.versionCode.toLong()
        }
        if (archiveVersionCode != update.versionCode.toLong()) {
            throw SecurityException("安装包版本号与更新清单不一致")
        }
        val installed = packageManager.getPackageInfo(appContext.packageName, flags)
        val installedSigners = signerCertificates(installed, includeHistory = true)
        val archiveSigners = signerCertificates(archive, includeHistory = false)
        if (archiveSigners.isEmpty()) {
            throw SecurityException("无法读取安装包签名，无法安全验证更新")
        }
        if (installedSigners.isEmpty()) {
            throw SecurityException("无法读取当前应用签名，无法安全验证更新")
        }
        if (archiveSigners.none(installedSigners::contains)) {
            throw SecurityException("安装包签名与当前应用不一致")
        }
    }

    @Suppress("DEPRECATION")
    private fun signerCertificates(packageInfo: PackageInfo, includeHistory: Boolean): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = packageInfo.signingInfo
            val modernSignatures = signingInfo?.let {
                if (includeHistory && it.hasPastSigningCertificates()) {
                    it.signingCertificateHistory
                } else {
                    it.apkContentsSigners
                }
            }
            modernSignatures?.takeIf { it.isNotEmpty() } ?: packageInfo.signatures
        } else {
            packageInfo.signatures
        }
        return signatures.orEmpty()
            .map { Base64.encodeToString(it.toByteArray(), Base64.NO_WRAP) }
            .toSet()
    }

    private suspend fun <T> authenticatedCall(block: suspend (String) -> T): T {
        var session = validSession(allowNetworkFailure = true)
        try {
            return block(session.accessToken)
        } catch (error: ApiException) {
            if (error.statusCode != 401) throw error
        }
        session = refreshSession(force = true)
        return block(session.accessToken)
    }

    private suspend fun validSession(allowNetworkFailure: Boolean): SecureSessionStore.StoredSession {
        val current = sessionStore.read() ?: throw SessionExpiredException()
        if (current.expiresAtEpochMs > System.currentTimeMillis() + 60_000L) return current
        return try {
            refreshSession(force = false)
        } catch (error: IOException) {
            if (allowNetworkFailure && current.expiresAtEpochMs > System.currentTimeMillis()) current
            else throw error
        }
    }

    private suspend fun refreshSession(force: Boolean): SecureSessionStore.StoredSession =
        refreshMutex.withLock {
            val current = sessionStore.read() ?: throw SessionExpiredException()
            if (!force && current.expiresAtEpochMs > System.currentTimeMillis() + 60_000L) {
                return@withLock current
            }
            val refreshed = try {
                api.refreshSession(current.accessToken)
            } catch (error: ApiException) {
                if (error.statusCode == 401) {
                    sessionStore.clear()
                    throw SessionExpiredException()
                }
                throw error
            }
            saveSession(refreshed)
            sessionStore.read() ?: throw SessionExpiredException()
        }

    private fun saveSession(response: SessionExchangeResponse, sessionToken: String? = null) {
        sessionStore.save(
            accessToken = response.accessToken,
            expiresAtEpochMs = System.currentTimeMillis() + response.expiresIn * 1_000L,
            sessionToken = sessionToken,
        )
    }

    private fun SaveAndRksResponse.toSnapshot(
        scoreRecords: List<ScoreSnapshotEntry>,
        updatedScores: List<ScoreSnapshotEntry>,
        hasUpdateComparison: Boolean,
    ): B30Snapshot {
        val items = rks.b30Charts.mapIndexed { index, ranked ->
            val record = save.gameRecord[ranked.songId]
                ?.firstOrNull { it.difficulty.equals(ranked.difficulty, ignoreCase = true) }
            val song = songCatalog.normalSong(ranked.songId)
            val chartConstant = song?.chartConstants?.get(ranked.difficulty.uppercase()) ?: record?.chartConstant
            val isBest = index < 27
            B30Item(
                position = if (isBest) index + 1 else index - 26,
                section = if (isBest) "BEST" else "AP",
                songId = ranked.songId,
                songName = song?.name ?: ranked.songId,
                composer = song?.composer.orEmpty(),
                difficulty = ranked.difficulty,
                chartConstant = chartConstant,
                score = record?.score ?: 0,
                accuracy = record?.accuracy ?: 0.0,
                rks = ranked.rks,
                isFullCombo = record?.isFullCombo ?: false,
                pushAcc = record?.pushAcc,
                pushAccHint = record?.pushAccHint.pushAccHintType(),
            )
        }
        return B30Snapshot(
            totalRks = rks.totalRks,
            items = items,
            gradeCounts = gradeCounts,
            saveUpdatedAt = save.updatedAt,
            cachedAtEpochMs = System.currentTimeMillis(),
            scoreRecords = scoreRecords,
            updatedScores = updatedScores,
            hasUpdateComparison = hasUpdateComparison,
            unknownSongIds = unknownSongIds,
            playerProfile = toPlayerProfile(),
            playerData = formatPlayerData(save.gameProgress?.money),
        )
    }

    private fun B30Snapshot.withCatalogFallbacks(): B30Snapshot {
        val hiddenIds = (unknownSongIds + activeUnknownSongIds).map(String::lowercase).toSet()
        fun ScoreSnapshotEntry.withFallback(): ScoreSnapshotEntry {
            val song = songCatalog.normalSong(songId)
            val fallback = song?.chartConstants?.get(difficulty.uppercase())
            val resolvedConstant = fallback ?: chartConstant
            val resolvedName = song?.name?.takeIf(String::isNotBlank)
                ?: songName.takeIf(String::isNotBlank)
                ?: songId
            val resolvedRks = if (chartConstant != fallback && fallback != null) {
                calculateChartRankingScore(accuracy, fallback)
            } else {
                rks
            }
            return if (resolvedName == songName && resolvedConstant == chartConstant && resolvedRks == rks) this
            else copy(songName = resolvedName, chartConstant = resolvedConstant, rks = resolvedRks)
        }
        val visibleRecords = scoreRecords
            .filterNot { it.songId.lowercase() in hiddenIds }
            .map { it.withFallback() }

        return copy(
            totalRks = if (hiddenIds.isEmpty()) totalRks else calculateCompositeRks(visibleRecords),
            items = items.filterNot { it.songId.lowercase() in hiddenIds }.map { item ->
                val song = songCatalog.normalSong(item.songId)
                val resolvedName = song?.name?.takeIf(String::isNotBlank)
                    ?: item.songName.takeIf(String::isNotBlank)
                    ?: item.songId
                val resolvedConstant = song?.chartConstants?.get(item.difficulty.uppercase()) ?: item.chartConstant
                if (resolvedName == item.songName && resolvedConstant == item.chartConstant) item
                else item.copy(songName = resolvedName, chartConstant = resolvedConstant)
            },
            scoreRecords = visibleRecords,
            updatedScores = updatedScores.filterNot { it.songId.lowercase() in hiddenIds }.map { it.withFallback() },
        )
    }

    private fun SaveAndRksResponse.toScoreSnapshot(): List<ScoreSnapshotEntry> =
        save.gameRecord.flatMap { (songId, records) ->
            if (songId in unknownSongIds) return@flatMap emptyList()
            val song = songCatalog.normalSong(songId)
            records.map { record ->
                val chartConstant = song?.chartConstants?.get(record.difficulty.uppercase()) ?: record.chartConstant
                ScoreSnapshotEntry(
                    songId = songId,
                    songName = song?.name ?: songId,
                    difficulty = record.difficulty,
                    score = record.score,
                    accuracy = record.accuracy,
                    rks = calculateChartRankingScore(record.accuracy, chartConstant),
                    isFullCombo = record.isFullCombo,
                    chartConstant = chartConstant,
                    pushAcc = record.pushAcc,
                    pushAccHint = record.pushAccHint.pushAccHintType(),
                )
            }
        }.sortedWith(
            compareBy<ScoreSnapshotEntry>({ it.songName.lowercase() }, { difficultyOrder(it.difficulty) }),
        )

    private fun SaveAndRksResponse.toSongResults(
        query: String,
        remoteMatches: List<RemoteSongInfo>,
    ): List<SongScoreResult> {
        val normalized = query.lowercase()
        val catalogMatches = songCatalog.search(query)
        val savedIdMatches = save.gameRecord.keys.asSequence()
            .filter { it.lowercase().contains(normalized) }
            .sorted()
            .toList()
        val remoteById = remoteMatches.associateBy(RemoteSongInfo::id)
        val hiddenIds = (unknownSongIds + activeUnknownSongIds).map(String::lowercase).toSet()
        val songIds = (remoteMatches.map(RemoteSongInfo::id) + catalogMatches.map(SongInfo::id) + savedIdMatches)
            .filter { it.lowercase() !in hiddenIds }
            .distinct()
        return songIds.asSequence()
            .map { songId ->
                val records = save.gameRecord[songId].orEmpty()
                val remote = remoteById[songId]
                val song = songCatalog[songId] ?: remote?.let(songCatalog::resolveRemote)
                SongScoreResult(
                    songId = songId,
                    songName = song?.name ?: remote?.name ?: songId,
                    composer = song?.composer ?: remote?.composer.orEmpty(),
                    illustrator = song?.illustrator ?: remote?.illustrator.orEmpty(),
                    chapter = song?.chapter.orEmpty(),
                    charts = song?.charts.orEmpty(),
                    release = song?.release,
                    records = records.sortedBy { difficultyOrder(it.difficulty) }.map { record ->
                        val chartConstant = song?.chartConstants?.get(record.difficulty.uppercase()) ?: record.chartConstant
                        SongDifficultyScore(
                            difficulty = record.difficulty,
                            score = record.score,
                            accuracy = record.accuracy,
                            isFullCombo = record.isFullCombo,
                            chartConstant = chartConstant,
                            rankingScore = calculateChartRankingScore(record.accuracy, chartConstant),
                            pushAcc = record.pushAcc,
                            pushAccHint = record.pushAccHint.pushAccHintType(),
                        )
                    },
                )
            }
            .take(20)
            .toList()
    }
}

internal fun SaveAndRksResponse.toPlayerProfile() = PlayerProfile(
    nickname = playerNickname?.takeIf(String::isNotBlank) ?: "Phigros Player",
    avatar = save.user?.avatar.validAvatarName()
        ?: save.summaryParsed?.avatar.validAvatarName().orEmpty(),
    // 课题等级以存档正文为准；摘要可能滞后，旧接口缺少正文时再回退到摘要。
    challengeModeRank = save.gameProgress?.challengeModeRank
        ?: save.summaryParsed?.challengeModeRank
        ?: 0,
)

internal fun detectUpdatedScores(
    previous: List<ScoreSnapshotEntry>,
    current: List<ScoreSnapshotEntry>,
): List<ScoreSnapshotEntry> {
    if (previous.isEmpty()) return emptyList()
    val oldByChart = previous.associateBy { it.songId to it.difficulty.uppercase() }
    return current.mapNotNull { latest ->
        val old = oldByChart[latest.songId to latest.difficulty.uppercase()]
        val scoreChanged = old == null || old.score != latest.score
        val accuracyChanged = old == null || old.accuracy != latest.accuracy
        val fullComboChanged = old == null || old.isFullCombo != latest.isFullCombo
        if (!scoreChanged && !accuracyChanged && !fullComboChanged) return@mapNotNull null
        latest.copy(
            previousScore = old?.score,
            previousAccuracy = old?.accuracy,
            scoreChanged = scoreChanged,
            accuracyChanged = accuracyChanged,
            fullComboChanged = fullComboChanged,
        )
    }.sortedWith(
        compareByDescending<ScoreSnapshotEntry> { it.rks }
            .thenBy { it.songName.lowercase() }
            .thenBy { difficultyOrder(it.difficulty) },
    )
}

internal fun selectBestCharts(
    records: List<ScoreSnapshotEntry>,
    limit: Int,
): List<ScoreSnapshotEntry> = records
    .sortedWith(
        compareByDescending<ScoreSnapshotEntry> { it.rks }
            .thenByDescending { it.score }
            .thenBy { it.songName.lowercase() }
            .thenBy { difficultyOrder(it.difficulty) },
    )
    .take(limit.coerceAtLeast(0))

internal fun selectPerfectCharts(
    records: List<ScoreSnapshotEntry>,
    limit: Int = 30,
): List<ScoreSnapshotEntry> = selectBestCharts(
    records = records.filter { it.score == 1_000_000 },
    limit = limit,
)

internal fun calculateP30Rks(records: List<ScoreSnapshotEntry>): Double {
    val b27 = selectPerfectCharts(records, limit = 27)
    val p3 = b27.take(3)
    return (p3.sumOf(ScoreSnapshotEntry::rks) + b27.sumOf(ScoreSnapshotEntry::rks)) / 30.0
}

private fun calculateCompositeRks(records: List<ScoreSnapshotEntry>): Double {
    val best27 = selectBestCharts(records, limit = 27)
    val ap3 = selectPerfectCharts(records, limit = 3)
    return (best27.sumOf(ScoreSnapshotEntry::rks) + ap3.sumOf(ScoreSnapshotEntry::rks)) / 30.0
}

private fun kotlinx.serialization.json.JsonElement?.pushAccHintType(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> contentOrNull
    is JsonObject -> (this["type"] as? JsonPrimitive)?.contentOrNull
    else -> null
}

private fun String?.validAvatarName(): String? = this
    ?.trim()
    ?.takeIf { value ->
        value.isNotEmpty() && value != "..." && value.none(Char::isISOControl)
    }

private fun difficultyOrder(difficulty: String): Int = when (difficulty.uppercase()) {
    "EZ" -> 0
    "HD" -> 1
    "IN" -> 2
    "AT" -> 3
    else -> 4
}

internal fun calculateChartRankingScore(accuracy: Double, chartConstant: Double?): Double {
    if (accuracy < 70.0 || chartConstant == null) return 0.0
    return (((accuracy - 55.0) / 45.0).pow(2) * chartConstant)
        .takeIf { it.isFinite() && it > 0.0 }
        ?: 0.0
}

class SessionExpiredException : Exception("登录已过期，请重新登录")
