package xyz.plcliangpicup.phigrosscore.data

import xyz.plcliangpicup.phigrosscore.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

class PhiApiClient(
    private val baseUrl: String,
    private val json: Json,
    http: OkHttpClient.Builder = ResourceHttp.builder(),
) {
    private val moderationRefreshEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val moderationRefreshRequests = moderationRefreshEvents.asSharedFlow()
    private val client = http
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .callTimeout(90, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val request = chain.request()
            val moderatedRequest = if (request.url.host == baseUrl.toHttpUrlOrNull()?.host) {
                request.newBuilder().header("X-PSQ-Moderation", "1").build()
            } else {
                request
            }
            chain.proceed(moderatedRequest)
        }
        .build()

    private val gameArtworkClient = client.newBuilder()
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun fetchRksHistory(accessToken: String, cursor: String? = null): RksHistoryResponse = executeJson(
        Request.Builder()
            .url(url("api/v2/rks/history"))
            .header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject {
                put("auth", buildJsonObject {})
                put("limit", 200)
                cursor?.let { put("cursor", it) }
            }.toString().toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun exchangeSession(sessionToken: String): SessionExchangeResponse {
        val body = buildJsonObject {
            put("sessionToken", sessionToken)
            put("taptapVersion", "cn")
        }.toString()
        return executeJson(
            Request.Builder()
                .url(url("api/v2/auth/session/exchange"))
                .post(body.toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun userModerationStatus(sessionToken: String): UserModerationStatus = executeJson(
        Request.Builder()
            .url(url("api/v2/users/me/moderation/status"))
            .post(buildJsonObject { put("sessionToken", sessionToken) }.toString().toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun submitModerationAppeal(draft: ModerationAppealDraft): ModerationAppealReceipt = executeJson(
        Request.Builder()
            .url(url("api/v2/users/me/moderation/appeals"))
            .post(json.encodeToString(draft).toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun refreshSession(accessToken: String): SessionExchangeResponse = executeJson(
        Request.Builder()
            .url(url("api/v2/auth/session/refresh"))
            .header("Authorization", "Bearer $accessToken")
            .post("{}".toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun logout(accessToken: String) {
        executeBytes(
            Request.Builder()
                .url(url("api/v2/auth/session/logout"))
                .header("Authorization", "Bearer $accessToken")
                .post("{\"scope\":\"current\"}".toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun createQrCode(): QrCodeCreateResponse = executeJson(
        Request.Builder()
            .url(url("api/v2/auth/qrcode?taptapVersion=cn"))
            .post("{}".toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun qrStatus(qrId: String): QrCodeStatusResponse = executeJson(
        Request.Builder()
            .url(url("api/v2/auth/qrcode/$qrId/status"))
            .get()
            .build(),
    )

    suspend fun fetchB30(accessToken: String): SaveAndRksResponse = executeJson(
        Request.Builder()
            .url(url("api/v2/save?calculate_rks=true"))
            .header("Authorization", "Bearer $accessToken")
            .post("{\"taptapVersion\":\"cn\"}".toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun checkin(accessToken: String, month: String, submit: Boolean): CheckinStatus = executeJson(
        Request.Builder().url(url("api/v2/checkin") + "?month=" + month)
            .header("Authorization", "Bearer $accessToken")
            .apply { if (submit) post("{}".toRequestBody(jsonMediaType)) else get() }.build(),
    )
    suspend fun checkinLeaderboard(accessToken: String): CheckinLeaderboard = executeJson(
        Request.Builder().url(url("api/v2/checkin/leaderboard"))
            .header("Authorization", "Bearer $accessToken").get().build(),
    )

    suspend fun checkinTimeLeaderboard(accessToken: String): CheckinTimeLeaderboard = executeJson(
        Request.Builder().url(url("api/v2/checkin/leaderboard?sort=time"))
            .header("Authorization", "Bearer $accessToken").get().build(),
    )

    internal suspend fun bpRoom(token: String, code: String, operation: String, body: kotlinx.serialization.json.JsonObject?): BpRoom {
        require(code.isEmpty() || code.matches(Regex("[0-9]{6}"))) { "请输入六位加入码" }
        val path = "api/v2/bp/rooms" + (if (code.isEmpty()) "" else "/$code") + operation
        val request = Request.Builder().url(url(path)).header("Authorization", "Bearer $token")
        if (body != null) request.post(body.toString().toRequestBody(jsonMediaType))
        return executeMusicGameJson(request.build())
    }

    suspend fun createMusicGame(accessToken: String, kind: String, mode: String, songCount: Int = 10, maxPlayers: Int = 8, scopes: List<String> = emptyList()): MusicGameStatus = executeMusicGameJson(
        Request.Builder().url(url("api/v2/games/music")).header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject {
                put("kind", kind)
                put("mode", mode)
                if (kind == "guess") {
                    put("waitForArtwork", true)
                    if (scopes.isNotEmpty()) put("scopes", buildJsonArray { scopes.forEach { add(it) } })
                }
                if (mode == "room") put("rematchEnabled", true)
                if (mode != "public") {
                    put("songCount", songCount)
                    put("maxPlayers", maxPlayers)
                }
            }.toString().toRequestBody(jsonMediaType)).build(),
    )

    suspend fun joinMusicGame(token:String,code:String):MusicGameStatus {
        require(code.length==6 && code.all { it in '0'..'9' }) { "请输入 6 位房间号" }
        return executeMusicGameJson(Request.Builder().url(url("api/v2/games/music/join/$code"))
            .header("Authorization", "Bearer $token")
            .post("{\"waitForArtwork\":true,\"rematchEnabled\":true}".toRequestBody(jsonMediaType)).build())
    }
    suspend fun fetchMusicGameScopes(token: String): List<MusicGameScope> = executeMusicGameJson(
        Request.Builder().url(url("api/v2/games/music/scopes")).header("Authorization", "Bearer $token").get().build(),
    )
    suspend fun fetchMusicGameLeaderboard(token:String,kind:String,board:String,count:Int):MusicGameLeaderboard = executeMusicGameJson(
        Request.Builder().url(url("api/v2/games/music/leaderboard?kind=$kind&board=$board&songCount=$count")).header("Authorization","Bearer $token").get().build())

    suspend fun fetchMusicGame(accessToken: String, id: String): MusicGameStatus = executeMusicGameJson(
        Request.Builder().url(url("api/v2/games/music/$id")).header("Authorization", "Bearer $accessToken").get().build(),
    )

    suspend fun musicGameAction(
        accessToken: String, id: String, action: String, text: String = "", slot: Int? = null,
        expectedRound: Int? = null, expectedMatch: Int? = null, songCount: Int? = null,
    ): MusicGameStatus = executeMusicGameJson(
        Request.Builder().url(url("api/v2/games/music/$id/action")).header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject {
                put("action", action)
                put("text", text)
                slot?.let { put("slot", it) }
                expectedRound?.let { put("expectedRound", it) }
                expectedMatch?.let { put("expectedMatch", it) }
                songCount?.let { put("songCount", it) }
            }
                .toString().toRequestBody(jsonMediaType)).build(),
    )

    // Game mutations are never automatically replayed after an ambiguous network failure.
    private suspend inline fun <reified T> executeMusicGameJson(request: Request): T =
        json.decodeFromString(executeMusicGameBytes(request).decodeToString())

    private suspend fun executeMusicGameBytes(request: Request): ByteArray = suspendCancellableCoroutine { continuation ->
        val call = gameArtworkClient.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val result = runCatching {
                    response.use {
                        val bytes = it.body?.bytes() ?: ByteArray(0)
                        if (!it.isSuccessful) {
                            if (it.code == 403) moderationRefreshEvents.tryEmit(Unit)
                            val detail = runCatching { json.decodeFromString<ProblemDetails>(bytes.decodeToString()) }.getOrNull()
                            throw ApiException(it.code, detail?.detail ?: detail?.message ?: detail?.title ?: "服务器返回 HTTP ${it.code}")
                        }
                        bytes
                    }
                }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    suspend fun fetchMusicGameArtwork(accessToken: String, id: String, expectedMatch: Int? = null): ByteArray = executeGameArtwork(
        Request.Builder().url(url("api/v2/games/music/$id/artwork" + (expectedMatch?.let { "?expectedMatch=$it" } ?: "")))
            .header("Authorization", "Bearer $accessToken").get().build(),
    )
    suspend fun fetchMusicGameArtworkSource(accessToken: String, id: String, round: Int, expectedMatch: Int? = null): ByteArray = executeGameArtwork(
        Request.Builder().url(url("api/v2/games/music/$id/artwork?source=full&round=$round" +
            (expectedMatch?.let { "&expectedMatch=$it" } ?: "")))
            .header("Authorization", "Bearer $accessToken").get().build(),
    )

    private suspend fun executeGameArtwork(request: Request): ByteArray {
        repeat(2) { attempt ->
            try {
                return suspendCancellableCoroutine { continuation ->
                    val call=gameArtworkClient.newCall(request.newBuilder().header("Accept", "image/jpeg, image/png").build())
                    continuation.invokeOnCancellation { call.cancel() }
                    call.enqueue(object: okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, error: IOException) {
                            if(continuation.isActive)continuation.resumeWith(Result.failure(error))
                        }
                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                            val result=runCatching { response.use {
                                val body=it.body
                                check((body?.contentLength() ?: 0)<=4*1024*1024) { "曲绘文件过大" }
                                val bytes=body?.bytes() ?: ByteArray(0)
                                if(!it.isSuccessful) {
                                    if(it.code==403)moderationRefreshEvents.tryEmit(Unit)
                                    val detail=runCatching {json.decodeFromString<ProblemDetails>(bytes.decodeToString())}.getOrNull()
                                    throw ApiException(it.code,detail?.detail ?: detail?.message ?: "曲绘加载失败")
                                }
                                check(bytes.isNotEmpty() && bytes.size<=4*1024*1024) { "曲绘数据不可用" }
                                bytes
                            } }
                            if(continuation.isActive)continuation.resumeWith(result)
                        }
                    })
                }
            } catch(error: CancellationException) { throw error }
            catch(error: Exception) {
                if(attempt==1 || (error !is IOException && (error !is ApiException || error.statusCode !in listOf(429,502,503,504))))throw error
                delay(150)
            }
        }
        error("曲绘加载失败")
    }

    suspend fun startRksGuess(mode: String, accessToken: String): RksGuessStatus = executeJson(
        Request.Builder()
            .url(url("api/v2/games/rks-guess/match"))
            .header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("mode", mode) }.toString().toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun fetchRksGuess(accessToken: String, gameId: String): RksGuessStatus = executeJson(
        Request.Builder()
            .url(url("api/v2/games/rks-guess/$gameId"))
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build(),
    )

    suspend fun fetchRksGuessLeaderboard(accessToken: String): RksGuessWinLeaderboard = executeJson(
        Request.Builder().url(url("api/v2/games/rks-guess/leaderboard"))
            .header("Authorization", "Bearer $accessToken").get().build(),
    )

    suspend fun submitRksGuessAnswer(
        accessToken: String,
        gameId: String,
        answer: Double,
    ): RksGuessStatus = executeJson(
        Request.Builder()
            .url(url("api/v2/games/rks-guess/$gameId/answer"))
            .header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("answer", answer) }.toString().toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun continueRksGuessRound(accessToken: String, gameId: String): RksGuessStatus = executeJson(
        Request.Builder()
            .url(url("api/v2/games/rks-guess/$gameId/next"))
            .header("Authorization", "Bearer $accessToken")
            .post("{}".toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun leaveRksGuess(accessToken: String, gameId: String) {
        executeBytes(
            Request.Builder()
                .url(url("api/v2/games/rks-guess/$gameId/leave"))
                .header("Authorization", "Bearer $accessToken")
                .post("{}".toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun searchSongs(accessToken: String, query: String, offset: Int = 0): SongSearchPage {
        val searchUrl = url("api/v2/songs/search").toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("limit", "100")
            ?.addQueryParameter("offset", offset.toString())
            ?.build()
            ?: throw IOException("歌曲搜索地址无效")
        return executeJson(
            Request.Builder()
                .url(searchUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        )
    }

    suspend fun fetchSongCatalog(currentVersion: String?): RemoteSongCatalog? =
        withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(url("api/v2/songs/catalog"))
                .apply {
                    currentVersion
                        ?.takeIf(String::isNotBlank)
                        ?.let { header("If-None-Match", "\"$it\"") }
                }
                .get()
                .build()
            var lastError: IOException? = null
            repeat(3) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 304) return@withContext null
                        val bytes = response.body?.bytes() ?: ByteArray(0)
                        if (!response.isSuccessful) {
                            val detail = runCatching {
                                json.decodeFromString<ProblemDetails>(bytes.decodeToString())
                            }.getOrNull()
                            val message = detail?.detail ?: detail?.message ?: detail?.title
                                ?: "曲库同步失败：HTTP ${response.code}"
                            throw ApiException(response.code, message)
                        }
                        return@withContext json.decodeFromString<RemoteSongCatalog>(bytes.decodeToString())
                    }
                } catch (error: IOException) {
                    lastError = error
                    if (attempt < 2) delay(if (attempt == 0) 600 else 1_800)
                }
            }
            throw IOException("无法连接曲库服务器，请稍后重试", lastError)
        }

    internal suspend fun fetchLegacyConstants(currentVersion: String?): LegacyConstantsData? = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url("api/v2/songs/catalog?scope=time-rewind"))
            .apply { currentVersion?.let { header("If-None-Match", "\"$it\"") } }.get().build()
        client.newBuilder().callTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()
            .newCall(request).execute().use { response ->
                if (response.code == 304) return@withContext null
                if (!response.isSuccessful) throw ApiException(response.code, "旧定数同步失败")
                require(response.header("X-PSQ-Time-Rewind") == "20250214") { "服务器未提供旧定数" }
                val body = response.body ?: throw IOException("旧定数响应为空")
                require(body.contentLength() <= 2 * 1024 * 1024) { "旧定数文件过大" }
                val source = body.source()
                require(!source.request(2L * 1024 * 1024 + 1)) { "旧定数文件过大" }
                val bytes = source.readByteArray()
                val data = parseLegacyConstants(bytes.toString(Charsets.UTF_8))
                require(data.revision == response.header("X-PSQ-Time-Rewind-Revision")) { "旧定数版本校验失败" }
                data
            }
    }

    suspend fun fetchChartAchievementRates(
        accessToken: String,
        songId: String,
        difficulty: String,
    ): ChartAchievementResponse {
        val requestUrl = url("api/v2/songs/achievement-rates").toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("song_id", songId)
            ?.addQueryParameter("difficulty", difficulty)
            ?.build()
            ?: throw IOException("谱面评级达成率接口地址无效")
        return executeJson(
            Request.Builder()
                .url(requestUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        )
    }

    suspend fun fetchLeaderboard(
        accessToken: String,
        offset: Int = 0,
        cursor: String? = null,
        pageSize: Int = PLAYER_LEADERBOARD_FIRST_PAGE_SIZE,
    ): LeaderboardResponse {
        require(offset in 0 until PLAYER_LEADERBOARD_LIMIT)
        require(pageSize in 1..1000)
        val limit = minOf(pageSize, PLAYER_LEADERBOARD_LIMIT - offset)
        val requestUrl = url("api/v2/leaderboard/rks/top").toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("limit", limit.toString())
            ?.addQueryParameter("lite", "true")
            ?.apply {
                if (!cursor.isNullOrBlank()) addQueryParameter("cursor", cursor)
                else if (offset > 0) addQueryParameter("offset", offset.toString())
            }
            ?.build()
            ?: throw IOException("排行榜接口地址无效")
        val request = Request.Builder()
            .url(requestUrl)
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()
        return withContext(Dispatchers.Default) {
            val page = executeJson<LeaderboardResponse>(request)
            page.copy(items = page.items.take(limit))
        }
    }

    suspend fun fetchLeaderboardMe(accessToken: String): LeaderboardMe = executeJson(
        Request.Builder()
            .url(url("api/v2/leaderboard/rks/me"))
            .header("Authorization", "Bearer $accessToken")
            .post("{\"taptapVersion\":\"cn\"}".toRequestBody(jsonMediaType))
            .build(),
    )

    suspend fun renderB30(
        accessToken: String,
        width: Int,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        timeRewind: Boolean = false,
        legacyRevision: String? = null,
        nickname: String? = null,
    ): ByteArray {
        val usePhiTemplate = style.serverTemplate == "phi-plugin"
        val requestBody = buildJsonObject {
            put("n", if (timeRewind) { if (usePhiTemplate) 21 else 19 } else if (usePhiTemplate) 33 else 27)
            nickname?.takeIf { it.isNotBlank() }?.let { put("nickname", it) }
            put("theme", if (isDarkTheme) "black" else "white")
            // 栅格图可直接读取服务端本地曲绘，避免把 30 张大图先转成 Base64 再解码。
            put("embedImages", false)
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()
        val templateQuery = style.b30Template(timeRewind)?.let { "&template=$it" }.orEmpty()
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/bn?format=webp&webp_quality=94&width=$width$templateQuery${if (timeRewind) "&time_rewind=true" else ""}${legacyRevision?.let { "&time_rewind_revision=$it" }.orEmpty()}"))
                .header("Authorization", "Bearer $accessToken")
                .post(requestBody.toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun renderBestN(
        accessToken: String,
        n: Int,
        width: Int,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        nickname: String? = null,
    ): ByteArray {
        requireBestNImageCount(n)
        val requestBody = buildJsonObject {
            put("n", n)
            nickname?.takeIf { it.isNotBlank() }?.let { put("nickname", it) }
            put("theme", if (isDarkTheme) "black" else "white")
            put("embedImages", false)
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()
        val templateQuery = style.serverTemplate?.let { "&template=$it" }.orEmpty()
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/bestn?format=png&width=$width$templateQuery"))
                .header("Authorization", "Bearer $accessToken")
                .post(requestBody.toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun renderP30(
        accessToken: String,
        width: Int,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
        timeRewind: Boolean = false,
        nickname: String? = null,
    ): ByteArray {
        check(!timeRewind) { "时间回溯模式不支持 P30" }
        val requestBody = buildJsonObject {
            nickname?.takeIf { it.isNotBlank() }?.let { put("nickname", it) }
            put("theme", if (isDarkTheme) "black" else "white")
            put("embedImages", false)
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()
        val templateQuery = style.serverTemplate?.let { "&template=$it" }.orEmpty()
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/p30?format=webp&webp_quality=94&width=$width$templateQuery${if (timeRewind) "&time_rewind=true" else ""}"))
                .header("Authorization", "Bearer $accessToken")
                .post(requestBody.toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun renderCustomRanking(
        accessToken: String,
        width: Int,
        ranking: String,
        scores: List<CustomRankingImageScore>,
        style: B30ImageStyle,
        isDarkTheme: Boolean,
    ): ByteArray {
        val requestBody = buildJsonObject {
            put("custom", true)
            put("ranking", ranking)
            put("theme", if (isDarkTheme) "black" else "white")
            put("appVersion", BuildConfig.VERSION_NAME)
            put("scores", buildJsonArray {
                scores.forEach { item ->
                    add(buildJsonObject {
                        put("song", item.songId)
                        put("difficulty", item.difficulty)
                        put("acc", item.accuracy)
                        item.score?.let { put("score", it) }
                        item.isFullCombo?.let { put("isFullCombo", it) }
                    })
                }
            })
        }.toString()
        val templateQuery = style.serverTemplate?.let { "&template=$it" }.orEmpty()
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/bn/user?format=png&width=$width$templateQuery"))
                .header("Authorization", "Bearer $accessToken")
                .post(requestBody.toRequestBody(jsonMediaType))
                .build(),
        )
    }

    suspend fun createSuggestionPost(
        accessToken: String,
        description: String,
        imageBytes: ByteArray,
        imageMimeType: String,
    ): SuggestionPost {
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("description", description)
            .addFormDataPart(
                "image",
                uploadFileName(imageMimeType),
                imageBytes.toRequestBody(imageMimeType.toMediaType()),
            )
            .build()
        return executeJson<SuggestionPost>(
            Request.Builder()
                .url(url("api/v2/suggestions/posts"))
                .header("Authorization", "Bearer $accessToken")
                .post(multipart)
                .build(),
        ).resolveMediaUrls()
    }

    suspend fun fetchRandomSuggestion(
        accessToken: String,
        excludedIds: List<String> = emptyList(),
    ): SuggestionPost {
        val requestUrl = url("api/v2/suggestions/random").toHttpUrlOrNull()
            ?.newBuilder()
            ?.apply {
                excludedIds.map(String::trim).filter(String::isNotEmpty).distinct().take(10)
                    .takeIf(List<String>::isNotEmpty)
                    ?.let { addQueryParameter("exclude_ids", it.joinToString(",")) }
            }
            ?.build()
            ?: throw IOException("建议接口地址无效")
        return executeJson<SuggestionPost>(
            Request.Builder()
                .url(requestUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        ).resolveMediaUrls()
    }

    suspend fun fetchSuggestionPost(accessToken: String, postId: String): SuggestionPost =
        executeJson<SuggestionPost>(
            Request.Builder()
                .url(url("api/v2/suggestions/posts/$postId"))
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        ).resolveMediaUrls()

    suspend fun fetchOwnSuggestionPosts(accessToken: String): List<SuggestionPost> =
        executeJson<List<SuggestionPost>>(
            Request.Builder()
                .url(url("api/v2/suggestions/mine"))
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        ).map { it.resolveMediaUrls() }

    suspend fun fetchCommentedSuggestionPosts(accessToken: String): List<SuggestionPost> =
        executeJson<List<SuggestionPost>>(
            Request.Builder()
                .url(url("api/v2/suggestions/commented"))
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        ).map { it.resolveMediaUrls() }

    suspend fun createSuggestionComment(
        accessToken: String,
        postId: String,
        text: String,
        imageBytes: ByteArray? = null,
        imageMimeType: String? = null,
    ): SuggestionComment {
        val builder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("text", text)
        if (imageBytes != null && imageMimeType != null) {
            builder.addFormDataPart(
                "image",
                uploadFileName(imageMimeType),
                imageBytes.toRequestBody(imageMimeType.toMediaType()),
            )
        }
        return executeJson<SuggestionComment>(
            Request.Builder()
                .url(url("api/v2/suggestions/posts/$postId/comments"))
                .header("Authorization", "Bearer $accessToken")
                .post(builder.build())
                .build(),
        ).resolveMediaUrls()
    }

    suspend fun deleteSuggestionPost(accessToken: String, postId: String) {
        executeBytes(
            Request.Builder()
                .url(url("api/v2/suggestions/posts/$postId"))
                .header("Authorization", "Bearer $accessToken")
                .delete()
                .build(),
        )
    }

    suspend fun deleteSuggestionComment(accessToken: String, commentId: String) {
        executeBytes(
            Request.Builder()
                .url(url("api/v2/suggestions/comments/$commentId"))
                .header("Authorization", "Bearer $accessToken")
                .delete()
                .build(),
        )
    }

    suspend fun fetchSuggestionNotifications(
        accessToken: String,
        after: String,
    ): SuggestionNotificationResponse {
        val requestUrl = url("api/v2/suggestions/notifications").toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("after", after)
            ?.build()
            ?: throw IOException("建议通知接口地址无效")
        return executeJson(
            Request.Builder()
                .url(requestUrl)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build(),
        )
    }

    suspend fun createFeedback(token: String, draft: FeedbackDraft): Feedback = executeJson(
        Request.Builder().url(url("api/v2/feedback")).header("Authorization", "Bearer $token")
            .post(
                json.encodeToString(
                    draft.copy(appVersion = BuildConfig.VERSION_NAME, appVersionCode = BuildConfig.VERSION_CODE),
                ).toRequestBody(jsonMediaType),
            ).build(),
    )
    suspend fun feedbackList(token: String, offset: Int = 0, notifications: Boolean = false): List<Feedback> = executeJson(
        Request.Builder().url(url(if (notifications) "api/v2/feedback/notifications" else "api/v2/feedback/mine?offset=$offset"))
            .header("Authorization", "Bearer $token").build(),
    )
    suspend fun feedbackRead(token: String, id: String, revision: Long): Boolean = executeJson(
        Request.Builder().url(url("api/v2/feedback/$id/read")).header("Authorization", "Bearer $token")
            .post(buildJsonObject { put("revision", revision) }.toString().toRequestBody(jsonMediaType)).build(),
    )
    suspend fun feedbackUpdates(token: String, cursor: String?): FeedbackUpdates {
        val endpoint = url("api/v2/feedback/updates").toHttpUrlOrNull()!!.newBuilder()
            .apply { cursor?.let { addQueryParameter("cursor", it) } }.build()
        val request = Request.Builder().url(endpoint).header("Authorization", "Bearer $token").build()
        // Long-held requests must release the socket immediately on logout/cancellation.
        val bytes = kotlinx.coroutines.suspendCancellableCoroutine<ByteArray> { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    continuation.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = runCatching {
                        response.use {
                            val body = it.body?.bytes() ?: ByteArray(0)
                            if (!it.isSuccessful) throw ApiException(it.code, "反馈更新连接失败（${it.code}）")
                            body
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }
        return json.decodeFromString(bytes.decodeToString())
    }
    suspend fun feedbackImage(token: String, id: String, position: Int): ByteArray = executeBytes(
        Request.Builder().url(url("api/v2/feedback/$id/images/$position")).header("Authorization", "Bearer $token").build(),
    )
    suspend fun fetchAppUpdate(): AppUpdateManifest = executeJson(
        Request.Builder()
            .url(url("app-update/latest.json"))
            .header("Cache-Control", "no-cache")
            .get()
            .build(),
    )

    suspend fun fetchAppAnnouncement(): AppAnnouncement = executeJson(
        Request.Builder()
            .url(url("app-announcement/latest.json"))
            .header("Cache-Control", "no-cache")
            .get()
            .build(),
    )

    suspend fun fetchAppAnnouncementHistory(): AppAnnouncementFeed = executeJson(
        Request.Builder()
            .url(url("app-announcement/index.json"))
            .header("Cache-Control", "no-cache")
            .get()
            .build(),
    )

    suspend fun fetchAppSponsors(): AppSponsors = executeJson(
        Request.Builder().url(url("api/v2/app/sponsors")).header("Cache-Control", "no-cache").get().build(),
    )

    suspend fun sponsorThanks(accessToken: String): List<String> = executeJson(
        Request.Builder().url(url("api/v2/app/sponsors/me/thanks"))
            .header("Authorization", "Bearer $accessToken").build(),
    )

    suspend fun sponsorSettings(accessToken: String, visible: Boolean? = null): SponsorSettings = executeJson(
        Request.Builder().url(url("api/v2/app/sponsors/me"))
            .header("Authorization", "Bearer $accessToken")
            .apply { if (visible == null) get() else put("{\"showGoldNickname\":$visible}".toRequestBody(jsonMediaType)) }
            .build(),
    )

    private val updateDownloader by lazy { AppUpdateDownloader(baseUrl, client) }

    suspend fun downloadAppUpdate(
        update: AppUpdateManifest,
        destination: File,
        installed: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = updateDownloader.download(update, destination, installed, onProgress)

    internal suspend fun renderComprehensiveAnalysis(token: String, analysis: ComprehensiveAnalysis): ByteArray {
        val encode = { value: String -> java.net.URLEncoder.encode(value, "UTF-8") }
        val query = "format=png&width=1200&app_version=${encode(BuildConfig.VERSION_NAME)}" +
            "&version=${analysis.version}&data_version=${analysis.dataVersion}&algorithm_version=${encode(analysis.algorithmVersion)}" +
            analysis.saveUpdatedAt?.let { "&save_updated_at=${encode(it)}" }.orEmpty()
        return executeBytes(Request.Builder().url(url("api/v2/analysis/comprehensive/image?$query"))
            .header("Authorization", "Bearer $token").get().build())
    }

    internal suspend fun chartTagRequest(token: String, path: String, body: String? = null, method: String = "GET"): String {
        require(path.startsWith("chart-tags/") || path == "analysis/comprehensive")
        val request = Request.Builder().url(url("api/v2/$path")).header("Authorization", "Bearer $token")
        if (body == null) request.get() else request.method(method, body.toRequestBody(jsonMediaType))
        return executeBytes(request.build()).decodeToString()
    }

    private fun url(path: String): String = baseUrl.trimEnd('/') + "/" + path.trimStart('/')

    private fun resolveMediaUrl(value: String?): String? = value?.takeIf(String::isNotBlank)?.let {
        if (it.startsWith("http://") || it.startsWith("https://")) it else url(it)
    }

    private fun SuggestionComment.resolveMediaUrls(): SuggestionComment =
        copy(imageUrl = resolveMediaUrl(imageUrl))

    private fun SuggestionPost.resolveMediaUrls(): SuggestionPost = copy(
        imageUrl = resolveMediaUrl(imageUrl).orEmpty(),
        comments = comments.map { it.resolveMediaUrls() },
    )

    private fun uploadFileName(mimeType: String): String = when (mimeType.lowercase()) {
        "image/jpeg" -> "score.jpg"
        "image/webp" -> "score.webp"
        else -> "score.png"
    }

    private suspend inline fun <reified T> executeJson(
        request: Request,
    ): T = json.decodeFromString(executeBytes(request).decodeToString())

    private suspend fun executeBytes(request: Request): ByteArray =
        withContext(Dispatchers.IO) {
            var lastError: IOException? = null
            val attempts = MAX_NETWORK_ATTEMPTS
            repeat(attempts) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        val bytes = response.body?.bytes() ?: ByteArray(0)
                        if (!response.isSuccessful) {
                            val detail = runCatching {
                                json.decodeFromString<ProblemDetails>(bytes.decodeToString())
                            }.getOrNull()
                            val message = detail?.detail ?: detail?.message ?: detail?.title
                                ?: "服务器返回 HTTP ${response.code}"
                            if (response.code == 403) moderationRefreshEvents.tryEmit(Unit)
                            throw ApiException(response.code, message)
                        }
                        if (request.url.queryParameter("time_rewind") == "true" &&
                            (response.header("X-PSQ-Time-Rewind") != "20250214" ||
                                response.header("X-PSQ-Time-Rewind-Rules") != TIME_REWIND_P1_RULES)) {
                            throw ApiException(409, "请先更新服务端，以统一时间回溯 P1 选择规则")
                        }
                        request.url.queryParameter("time_rewind_revision")?.let { expected ->
                            if (response.header("X-PSQ-Time-Rewind-Revision") != expected)
                                throw ApiException(409, "旧定数已更新，请重新生成")
                        }
                        return@withContext bytes
                    }
                } catch (error: IOException) {
                    lastError = error
                    if (attempt < attempts - 1) delay(retryDelay(attempt))
                }
            }
            throw finalNetworkError("服务器请求", lastError)
        }

    private fun retryDelay(attempt: Int): Long = if (attempt == 0) 600L else 1_800L

    private fun finalNetworkError(operation: String, error: IOException?): IOException {
        var cause: Throwable? = error
        var timeout = false
        while (cause != null) {
            if (cause is SocketTimeoutException) timeout = true
            cause = cause.cause
        }
        val message = if (timeout) {
            "${operation}超时，已自动重试 ${MAX_NETWORK_ATTEMPTS - 1} 次，请稍后再试"
        } else {
            "${operation}失败，已自动重试 ${MAX_NETWORK_ATTEMPTS - 1} 次，请检查网络后重试"
        }
        return IOException(message, error)
    }

    private companion object {
        const val MAX_NETWORK_ATTEMPTS = 3
    }
}
