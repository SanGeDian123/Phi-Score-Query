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
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class PhiApiClient(
    private val baseUrl: String,
    private val json: Json,
) {
    private val moderationRefreshEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val moderationRefreshRequests = moderationRefreshEvents.asSharedFlow()
    private val client = ResourceHttp.builder()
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

    suspend fun createMusicGame(accessToken: String, kind: String, mode: String, songCount: Int = 10, maxPlayers: Int = 8): MusicGameStatus = executeJson(
        Request.Builder().url(url("api/v2/games/music")).header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("kind", kind); put("mode", mode); if (kind == "guess") put("waitForArtwork", true); if (mode != "public") { put("songCount", songCount); put("maxPlayers", maxPlayers) } }.toString().toRequestBody(jsonMediaType)).build(),
    )

    suspend fun joinMusicGame(token:String,code:String):MusicGameStatus {
        require(code.length==6 && code.all { it in '0'..'9' }) { "请输入 6 位房间号" }
        return executeJson(Request.Builder().url(url("api/v2/games/music/join/$code")).header("Authorization","Bearer $token").post("{\"waitForArtwork\":true}".toRequestBody(jsonMediaType)).build())
    }
    suspend fun fetchMusicGameLeaderboard(token:String,kind:String,board:String,count:Int):MusicGameLeaderboard = executeJson(
        Request.Builder().url(url("api/v2/games/music/leaderboard?kind=$kind&board=$board&songCount=$count")).header("Authorization","Bearer $token").get().build())

    suspend fun fetchMusicGame(accessToken: String, id: String): MusicGameStatus = executeJson(
        Request.Builder().url(url("api/v2/games/music/$id")).header("Authorization", "Bearer $accessToken").get().build(),
    )

    suspend fun musicGameAction(accessToken: String, id: String, action: String, text: String = "", slot: Int? = null): MusicGameStatus = executeJson(
        Request.Builder().url(url("api/v2/games/music/$id/action")).header("Authorization", "Bearer $accessToken")
            .post(buildJsonObject { put("action", action); put("text", text); slot?.let { put("slot", it) } }
                .toString().toRequestBody(jsonMediaType)).build(),
    )

    suspend fun fetchMusicGameArtwork(accessToken: String, id: String): ByteArray = executeGameArtwork(
        Request.Builder().url(url("api/v2/games/music/$id/artwork")).header("Authorization", "Bearer $accessToken").get().build(),
    )
    suspend fun fetchMusicGameArtworkSource(accessToken:String,id:String,round:Int):ByteArray=executeGameArtwork(
        Request.Builder().url(url("api/v2/games/music/$id/artwork?source=full&round=$round"))
            .header("Authorization","Bearer $accessToken").get().build(),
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

    suspend fun fetchLeaderboard(accessToken: String): LeaderboardResponse {
        val entries = ArrayList<LeaderboardEntry>(PLAYER_LEADERBOARD_LIMIT)
        var total = 0
        var cursor: String? = null
        while (entries.size < PLAYER_LEADERBOARD_LIMIT) {
            // 现有服务每页最多 1000 条；新版游标优先，旧版通过 offset 继续读取。
            val requestUrl = url("api/v2/leaderboard/rks/top").toHttpUrlOrNull()
                ?.newBuilder()
                ?.addQueryParameter("limit", minOf(1000, PLAYER_LEADERBOARD_LIMIT - entries.size).toString())
                ?.addQueryParameter("lite", "true")
                ?.apply {
                    if (cursor != null) addQueryParameter("cursor", cursor)
                    else if (entries.isNotEmpty()) addQueryParameter("offset", entries.size.toString())
                }
                ?.build()
                ?: throw IOException("排行榜接口地址无效")
            val page = executeJson<LeaderboardResponse>(
                Request.Builder()
                    .url(requestUrl)
                    .header("Authorization", "Bearer $accessToken")
                    .get()
                    .build(),
            )
            total = page.total
            if (page.items.isEmpty()) break
            entries.addAll(page.items.take(PLAYER_LEADERBOARD_LIMIT - entries.size))
            if (entries.size >= total) break
            cursor = page.nextCursor?.takeIf(String::isNotBlank)
        }
        return LeaderboardResponse(items = entries, total = total)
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
        val requestBody = buildJsonObject {
            put("n", if (timeRewind) { if (style == B30ImageStyle.PHI_PLUGIN) 21 else 19 } else if (style == B30ImageStyle.PHI_PLUGIN) 33 else 27)
            nickname?.takeIf { it.isNotBlank() }?.let { put("nickname", it) }
            put("theme", if (isDarkTheme) "black" else "white")
            // 栅格图可直接读取服务端本地曲绘，避免把 30 张大图先转成 Base64 再解码。
            put("embedImages", false)
            put("appVersion", BuildConfig.VERSION_NAME)
        }.toString()
        val templateQuery = when (style) {
            B30ImageStyle.CLASSIC -> ""
            B30ImageStyle.MINIMAL -> "&template=minimal"
            B30ImageStyle.PHI_PLUGIN -> "&template=phi-plugin"
        }
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/bn?format=png&width=$width$templateQuery${if (timeRewind) "&time_rewind=true" else ""}${legacyRevision?.let { "&time_rewind_revision=$it" }.orEmpty()}"))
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
        val templateQuery = when (style) {
            B30ImageStyle.CLASSIC -> ""
            B30ImageStyle.MINIMAL -> "&template=minimal"
            B30ImageStyle.PHI_PLUGIN -> "&template=phi-plugin"
        }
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
        val templateQuery = when (style) {
            B30ImageStyle.CLASSIC -> ""
            B30ImageStyle.MINIMAL -> "&template=minimal"
            B30ImageStyle.PHI_PLUGIN -> "&template=phi-plugin"
        }
        return executeBytes(
            Request.Builder()
                .url(url("api/v2/image/p30?format=png&width=$width$templateQuery${if (timeRewind) "&time_rewind=true" else ""}"))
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
                    })
                }
            })
        }.toString()
        val templateQuery = when (style) {
            B30ImageStyle.CLASSIC -> ""
            B30ImageStyle.MINIMAL -> "&template=minimal"
            B30ImageStyle.PHI_PLUGIN -> "&template=phi-plugin"
        }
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
            .post(json.encodeToString(draft).toRequestBody(jsonMediaType)).build(),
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

    suspend fun downloadAppUpdate(
        update: AppUpdateManifest,
        destination: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val base = baseUrl.toHttpUrlOrNull() ?: throw IOException("更新服务器地址无效")
        val downloadUrl = update.apkUrl.toHttpUrlOrNull() ?: throw IOException("安装包下载地址无效")
        if (!downloadUrl.isHttps || downloadUrl.host != base.host) {
            throw SecurityException("安装包必须来自官方 HTTPS 更新服务器")
        }
        val expectedHash = update.sha256.trim().lowercase()
        if (!expectedHash.matches(Regex("[0-9a-f]{64}"))) {
            throw SecurityException("服务器返回的安装包校验值无效")
        }

        destination.parentFile?.mkdirs()
        val temp = File(destination.parentFile, "${destination.name}.download")
        var lastError: IOException? = null
        repeat(MAX_NETWORK_ATTEMPTS) { attempt ->
            temp.delete()
            try {
                client.newCall(Request.Builder().url(downloadUrl).get().build()).execute().use { response ->
                    if (!response.isSuccessful) throw ApiException(response.code, "安装包下载失败：HTTP ${response.code}")
                    val finalUrl = response.request.url
                    if (!finalUrl.isHttps || finalUrl.host != base.host) {
                        throw SecurityException("安装包下载被重定向到非官方服务器")
                    }
                    val body = response.body ?: throw IOException("服务器未返回安装包内容")
                    val totalBytes = body.contentLength()
                    if (totalBytes > 200L * 1024L * 1024L) throw IOException("安装包大小异常")
                    if (update.sizeBytes != null && totalBytes >= 0 && update.sizeBytes != totalBytes) {
                        throw IOException("安装包大小与更新清单不一致")
                    }

                    val digest = MessageDigest.getInstance("SHA-256")
                    var downloadedBytes = 0L
                    onProgress(0L, totalBytes)
                    body.byteStream().use { input ->
                        temp.outputStream().buffered().use { output ->
                            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                downloadedBytes += count
                                onProgress(downloadedBytes, totalBytes)
                            }
                        }
                    }
                    if (update.sizeBytes != null && downloadedBytes != update.sizeBytes) {
                        throw IOException("安装包下载不完整")
                    }
                    val actualHash = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actualHash != expectedHash) throw SecurityException("安装包 SHA-256 校验失败")
                }
                destination.delete()
                if (!temp.renameTo(destination)) {
                    temp.copyTo(destination, overwrite = true)
                    temp.delete()
                }
                return@withContext destination
            } catch (error: IOException) {
                temp.delete()
                lastError = error
                if (attempt < MAX_NETWORK_ATTEMPTS - 1) delay(retryDelay(attempt))
            } catch (error: Throwable) {
                temp.delete()
                throw error
            }
        }
        throw finalNetworkError("安装包下载", lastError)
    }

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
