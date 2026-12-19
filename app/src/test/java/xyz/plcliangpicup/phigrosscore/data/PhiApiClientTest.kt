package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhiApiClientTest {
    private val server = MockWebServer()
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun `server B30 styles request high quality WebP and keep other rankings on Phi Plugin`() = runTest {
        val requests = java.util.concurrent.ConcurrentLinkedDeque<okhttp3.Request>()
        val api = PhiApiClient("https://example.test/", json, mockApi("png") { requests.add(it) })
        fun okhttp3.Request.jsonBody() = okio.Buffer().also { body!!.writeTo(it) }.readUtf8()
        assertEquals("png", api.renderB30("token", 1440, B30ImageStyle.NOISE_DOMAIN, false).decodeToString())
        val base = requests.removeFirst()
        assertEquals("/api/v2/image/bn", base.url.encodedPath)
        assertEquals("webp", base.url.queryParameter("format"))
        assertEquals("94", base.url.queryParameter("webp_quality"))
        assertEquals("noise-domain", base.url.queryParameter("template"))
        assertEquals("Bearer token", base.header("Authorization"))
        val body = json.parseToJsonElement(base.jsonBody()).jsonObject
        assertEquals("33", body.getValue("n").jsonPrimitive.content)
        assertEquals(xyz.plcliangpicup.phigrosscore.BuildConfig.VERSION_NAME, body.getValue("appVersion").jsonPrimitive.content)

        api.renderB30("token", 1440, B30ImageStyle.LEGACY, false)
        val legacy = requests.removeFirst()
        assertEquals("legacy-b30", legacy.url.queryParameter("template"))
        assertEquals("webp", legacy.url.queryParameter("format"))
        assertEquals("94", legacy.url.queryParameter("webp_quality"))
        assertEquals("33", json.parseToJsonElement(legacy.jsonBody()).jsonObject.getValue("n").jsonPrimitive.content)
        assertEquals("phi-plugin", B30ImageStyle.LEGACY.b30Template(true))
        api.renderP30("token", 1440, B30ImageStyle.NOISE_DOMAIN, false)
        val p30 = requests.removeFirst()
        assertEquals("webp", p30.url.queryParameter("format"))
        assertEquals("94", p30.url.queryParameter("webp_quality"))
        assertEquals("phi-plugin", p30.url.queryParameter("template"))
    }
    @Test fun `ranking images reuse the known nickname and keep Best N lossless`() = runTest {
        server.start();repeat(3){server.enqueue(MockResponse().setBody("png"))}
        val api=PhiApiClient(server.url("/").toString(),json)
        api.renderB30("token",1440,B30ImageStyle.CLASSIC,false,nickname="玩家")
        api.renderP30("token",1440,B30ImageStyle.MINIMAL,false,nickname="玩家")
        api.renderBestN("token",200,1440,B30ImageStyle.PHI_PLUGIN,true,nickname="玩家")
        repeat(3) {
            val request=server.takeRequest()
            assertEquals(if (it == 2) "png" else "webp", request.requestUrl?.queryParameter("format"))
            val body=kotlinx.serialization.json.Json.parseToJsonElement(request.body.readUtf8()).toString()
            assertTrue(body.contains("\"nickname\":\"玩家\""))
        }
    }

    @Test fun `custom ranking request distinguishes checked unchecked and legacy FC`() = runTest {
        server.start()
        server.enqueue(MockResponse().setBody("png"))
        val scores = listOf(
            CustomRankingImageScore("checked", "AT", 997738, 99.97, true),
            CustomRankingImageScore("unchecked", "AT", 997738, 99.97, false),
            CustomRankingImageScore("old", "AT", 997738, 99.97),
        )
        PhiApiClient(server.url("/").toString(), json)
            .renderCustomRanking("access", 1440, "b30", scores, B30ImageStyle.PHI_PLUGIN, false)
        val request = server.takeRequest()
        assertEquals("/api/v2/image/bn/user", request.requestUrl?.encodedPath)
        val entries = json.parseToJsonElement(request.body.readUtf8()).jsonObject.getValue("scores").jsonArray
            .map { it.jsonObject }.associateBy { it.getValue("song").jsonPrimitive.content }
        assertTrue(entries.getValue("checked").getValue("isFullCombo").jsonPrimitive.boolean)
        assertFalse(entries.getValue("unchecked").getValue("isFullCombo").jsonPrimitive.boolean)
        assertFalse(entries.getValue("old").containsKey("isFullCombo"))
    }

    @After
    fun closeServer() {
        server.close()
    }
    @Test fun `analysis image requests authenticated version matched PNG`() = runTest {
        val bytes=byteArrayOf(0x89.toByte(),0x50,0x4e,0x47)
        server.enqueue(MockResponse().setHeader("Content-Type","image/png").setBody(okio.Buffer().write(bytes)))
        server.start()
        val api=PhiApiClient(server.url("/").toString(),json)
        val analysis=ComprehensiveAnalysis("best30-tags-v2",7,12,"2026-11-07T06:30:00+00:00",30,27,19.0,emptyList())
        org.junit.Assert.assertArrayEquals(bytes,api.renderComprehensiveAnalysis("account-token",analysis))
        val request=server.takeRequest()
        assertEquals("GET",request.method)
        assertEquals("Bearer account-token",request.getHeader("Authorization"))
        assertEquals("/api/v2/analysis/comprehensive/image",request.requestUrl?.encodedPath)
        assertEquals("1200",request.requestUrl?.queryParameter("width"))
        assertEquals("7",request.requestUrl?.queryParameter("version"))
        assertEquals("12",request.requestUrl?.queryParameter("data_version"))
        assertEquals(analysis.saveUpdatedAt,request.requestUrl?.queryParameter("save_updated_at"))
    }

    @Test
    fun `save refresh updates profile rank when only game progress changes`() = runTest {
        for (rank in listOf(421, 551)) {
            server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody(
                """
                {
                  "save": {
                    "game_record": {},
                    "game_progress": {"version": 4, "challenge_mode_rank": $rank},
                    "summaryParsed": {"challenge_mode_rank": 421},
                    "updatedAt": "2026-10-29T00:00:00Z"
                  },
                  "rks": {"totalRks": 15.0, "b30Charts": []}
                }
                """.trimIndent(),
            ))
        }
        server.start()
        val api = PhiApiClient(server.url("/").toString(), json)

        val previous = api.fetchB30("access")
        val current = api.fetchB30("access")

        assertEquals(previous.rks, current.rks)
        assertEquals(previous.save.updatedAt, current.save.updatedAt)
        assertEquals(421, previous.toPlayerProfile().challengeModeRank)
        assertEquals(551, current.toPlayerProfile().challengeModeRank)
        repeat(2) {
            val request = server.takeRequest()
            assertEquals("/api/v2/save", request.requestUrl?.encodedPath)
            assertEquals("true", request.requestUrl?.queryParameter("calculate_rks"))
            assertEquals("Bearer access", request.getHeader("Authorization"))
        }
    }

    @Test
    fun `leaderboard returns one lightweight first page without waiting for continuation`() = runTest {
        enqueueLeaderboardPage(1, 100, 5256, "next")
        server.start()

        val page = PhiApiClient(server.url("/").toString(), json).fetchLeaderboard("access")

        assertEquals(5256, page.total)
        assertEquals((1..100).toList(), page.items.map { it.rank })
        assertEquals("next", page.nextCursor)
        assertEquals(1, server.requestCount)
        val request = server.takeRequest()
        assertEquals("100", request.requestUrl?.queryParameter("limit"))
        assertEquals(null, request.requestUrl?.queryParameter("offset"))
        assertEquals("/api/v2/leaderboard/rks/top", request.requestUrl?.encodedPath)
        assertEquals("true", request.requestUrl?.queryParameter("lite"))
        assertEquals("Bearer access", request.getHeader("Authorization"))
    }

    @Test
    fun `leaderboard continuation prefers encoded cursor over offset`() = runTest {
        val cursor = "next+page/with=chars"
        enqueueLeaderboardPage(101, 1000, 1500)
        server.start()

        val page = PhiApiClient(server.url("/").toString(), json)
            .fetchLeaderboard("access", offset = 100, cursor = cursor, pageSize = 1000)

        assertEquals((101..1100).toList(), page.items.map { it.rank })
        val request = server.takeRequest()
        assertEquals(cursor, request.requestUrl?.queryParameter("cursor"))
        assertEquals(null, request.requestUrl?.queryParameter("offset"))
    }

    @Test
    fun `legacy continuation uses offset and never requests beyond rank 5000`() = runTest {
        enqueueLeaderboardPage(4901, 100, 5256)
        server.start()

        val window = PhiApiClient(server.url("/").toString(), json)
            .fetchLeaderboard("access", offset = 4900, pageSize = 1000)

        assertEquals((4901..5000).toList(), window.items.map { it.rank })
        val request = server.takeRequest()
        assertEquals("4900", request.requestUrl?.queryParameter("offset"))
        assertEquals("100", request.requestUrl?.queryParameter("limit"))
    }

    private fun enqueueLeaderboardPage(firstRank: Int, count: Int, total: Int, cursor: String? = null) {
        val page = LeaderboardResponse(
            items = List(count) { index ->
                val rank = firstRank + index
                LeaderboardEntry(rank = rank, score = 18.0 - rank * .001)
            },
            total = total,
            nextCursor = cursor,
        )
        server.enqueue(MockResponse().setBody(json.encodeToString(page)))
    }

    @Test
    fun `update check retries when response body is interrupted`() = runTest {
        val manifest = """
            {
              "versionCode": 33,
              "versionName": "Pre-0.9.7.5",
              "apkUrl": "https://example.com/app.apk",
              "sha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            }
        """.trimIndent()
        server.enqueue(
            MockResponse()
                .setBody(manifest)
                .setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY),
        )
        server.enqueue(MockResponse().setBody(manifest))
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        val update = client.fetchAppUpdate()

        assertEquals("Pre-0.9.7.5", update.versionName)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `B30 and P30 rendering use independent endpoints`() = runTest {
        server.enqueue(MockResponse().setBody("b30-png"))
        server.enqueue(MockResponse().setBody("p30-png"))
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        client.renderB30("access", 1440, B30ImageStyle.CLASSIC, isDarkTheme = true)
        val b30Request = server.takeRequest()
        client.renderP30("access", 1440, B30ImageStyle.CLASSIC, isDarkTheme = true)
        val p30Request = server.takeRequest()

        assertEquals("/api/v2/image/bn?format=webp&webp_quality=94&width=1440", b30Request.path)
        assertEquals("/api/v2/image/p30?format=webp&webp_quality=94&width=1440", p30Request.path)
        assertFalse(b30Request.body.readUtf8().contains("\"mode\""))
        val p30Body = p30Request.body.readUtf8()
        assertFalse(p30Body.contains("\"mode\""))
        assertFalse(p30Body.contains("\"n\""))
    }

    @Test
    fun `song search sends aliases to backend search endpoint`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "items":[{
                        "id":"Anomaly.D_AAN",
                        "name":"Anomaly",
                        "composer":"D_AAN",
                        "illustrator":"dummy",
                        "chartConstants":{"in":14.0}
                      }],
                      "total":1
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        val result = client.searchSongs("access", "异常")
        val request = server.takeRequest()

        assertEquals("异常", request.requestUrl?.queryParameter("q"))
        assertEquals("100", request.requestUrl?.queryParameter("limit"))
        assertEquals("Bearer access", request.getHeader("Authorization"))
        assertEquals("Anomaly.D_AAN", result.items.single().id)
    }

    @Test
    fun `Phi Plugin B30 requests Best 33 without changing P30 semantics`() = runTest {
        server.enqueue(MockResponse().setBody("b30-png"))
        server.enqueue(MockResponse().setBody("p30-png"))
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        client.renderB30("access", 1260, B30ImageStyle.PHI_PLUGIN, isDarkTheme = true)
        val b30Request = server.takeRequest()
        client.renderP30("access", 1260, B30ImageStyle.PHI_PLUGIN, isDarkTheme = true)
        val p30Request = server.takeRequest()

        assertEquals(
            "/api/v2/image/bn?format=webp&webp_quality=94&width=1260&template=phi-plugin",
            b30Request.path,
        )
        assertTrue(b30Request.body.readUtf8().contains("\"n\":33"))
        assertEquals(
            "/api/v2/image/p30?format=webp&webp_quality=94&width=1260&template=phi-plugin",
            p30Request.path,
        )
        assertFalse(p30Request.body.readUtf8().contains("\"n\""))
    }

    @Test
    fun `announcement uses the static latest endpoint and decodes content`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "id": "notice-20260809",
                      "title": "测试公告",
                      "body": "公告正文",
                      "publishedAt": "2026-08-09 22:30"
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        val announcement = client.fetchAppAnnouncement()
        val request = server.takeRequest()

        assertEquals("/app-announcement/latest.json", request.path)
        assertEquals("no-cache", request.getHeader("Cache-Control"))
        assertEquals("notice-20260809", announcement.id)
        assertEquals("测试公告", announcement.title)
        assertEquals("公告正文", announcement.body)
    }

    @Test
    fun `announcement history uses the static index endpoint and preserves newest first order`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "items": [
                        {
                          "id": "notice-2",
                          "title": "最新公告",
                          "body": "第二条正文",
                          "publishedAt": "2026-08-30 20:00:00 +08:00"
                        },
                        {
                          "id": "notice-1",
                          "title": "历史公告",
                          "body": "第一条正文",
                          "publishedAt": "2026-08-29 20:00:00 +08:00"
                        }
                      ]
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        val history = client.fetchAppAnnouncementHistory()
        val request = server.takeRequest()

        assertEquals("/app-announcement/index.json", request.path)
        assertEquals("no-cache", request.getHeader("Cache-Control"))
        assertEquals(listOf("notice-2", "notice-1"), history.items.map(AppAnnouncement::id))
    }

    @Test
    fun `suggestion upload is authenticated multipart and resolves media urls`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "id":"post-1",
                      "description":"求建议！",
                      "imageUrl":"/suggestion-media/score.png",
                      "author":{"nickname":"Alice","rks":15.5},
                      "createdAt":"2026-08-11T00:00:00Z",
                      "comments":[]
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        val post = client.createSuggestionPost(
            accessToken = "access",
            description = "求建议！",
            imageBytes = byteArrayOf(0x01, 0x02, 0x03),
            imageMimeType = "image/png",
        )
        val request = server.takeRequest()
        val body = request.body.readUtf8()

        assertEquals("/api/v2/suggestions/posts", request.path)
        assertEquals("Bearer access", request.getHeader("Authorization"))
        assertTrue(request.getHeader("Content-Type")?.startsWith("multipart/form-data") == true)
        assertTrue(body.contains("name=\"description\""))
        assertTrue(body.contains("求建议！"))
        assertTrue(body.contains("filename=\"score.png\""))
        assertEquals(server.url("/suggestion-media/score.png").toString(), post.imageUrl)
    }

    @Test
    fun `random suggestion excludes recently viewed posts`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "id":"post-2",
                      "description":"建议",
                      "imageUrl":"/suggestion-media/next.webp",
                      "author":{"nickname":"Bob","rks":14.0},
                      "createdAt":"2026-08-11T00:00:00Z",
                      "comments":[]
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val client = PhiApiClient(server.url("/").toString(), json)
        client.fetchRandomSuggestion(
            "access",
            excludedIds = listOf("post-1", " post-2 ", "post-1", ""),
        )
        val request = server.takeRequest()

        assertEquals("/api/v2/suggestions/random?exclude_ids=post-1%2Cpost-2", request.path)
        assertEquals("Bearer access", request.getHeader("Authorization"))
    }

    @Test
    fun `chart achievement rates encode chart identity and decode exclusive grades`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "songId":"song.with space",
                      "songName":"Test Song",
                      "difficulty":"AT",
                      "total":8,
                      "rates":[
                        {"grade":"F","count":1,"rate":0.125},
                        {"grade":"C","count":1,"rate":0.125},
                        {"grade":"B","count":1,"rate":0.125},
                        {"grade":"A","count":1,"rate":0.125},
                        {"grade":"S","count":1,"rate":0.125},
                        {"grade":"V","count":1,"rate":0.125},
                        {"grade":"FC","count":1,"rate":0.125},
                        {"grade":"AP","count":1,"rate":0.125}
                      ]
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val response = PhiApiClient(server.url("/").toString(), json)
            .fetchChartAchievementRates("access", "song.with space", "at")
        val request = server.takeRequest()

        assertEquals(
            "/api/v2/songs/achievement-rates?song_id=song.with%20space&difficulty=at",
            request.path,
        )
        assertEquals("Bearer access", request.getHeader("Authorization"))
        assertEquals(8, response.total)
        assertEquals(listOf("F", "C", "B", "A", "S", "V", "FC", "AP"), response.rates.map { it.grade })
        assertTrue(response.rates.all { it.count == 1 && it.rate == 0.125 })
    }

    @Test
    fun `blank comment image is treated as absent`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "id":"post-3",
                      "description":"求建议！",
                      "imageUrl":"/suggestion-media/post.png",
                      "author":{"nickname":"Alice","rks":15.5},
                      "createdAt":"2026-08-11T00:00:00Z",
                      "comments":[{
                        "id":"comment-1",
                        "text":"先练短板",
                        "imageUrl":"   ",
                        "author":{"nickname":"Bob","rks":14.0},
                        "createdAt":"2026-08-11T00:01:00Z",
                        "canDelete":true
                      }]
                    }
                """.trimIndent(),
            ),
        )
        server.start()

        val post = PhiApiClient(server.url("/").toString(), json)
            .fetchSuggestionPost("access", "post-3")

        assertEquals(null, post.comments.single().imageUrl)
        assertTrue(post.comments.single().canDelete)
    }

    @Test
    fun `suggestion delete and notification routes are authenticated`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        server.enqueue(
            MockResponse().setBody(
                """
                    {
                      "checkedAt":"2026-08-11T00:15:00Z",
                      "items":[{
                        "postId":"post-1",
                        "postTitle":"求建议！",
                        "commentCount":1,
                        "latestCommentAt":"2026-08-11T00:10:00Z"
                      }]
                    }
                """.trimIndent(),
            ),
        )
        server.start()
        val client = PhiApiClient(server.url("/").toString(), json)

        client.deleteSuggestionComment("access", "comment-1")
        val deleteRequest = server.takeRequest()
        assertEquals("DELETE", deleteRequest.method)
        assertEquals("/api/v2/suggestions/comments/comment-1", deleteRequest.path)
        assertEquals("Bearer access", deleteRequest.getHeader("Authorization"))

        val response = client.fetchSuggestionNotifications("access", "2026-08-11T00:00:00Z")
        val notificationRequest = server.takeRequest()
        assertTrue(notificationRequest.path.orEmpty().startsWith("/api/v2/suggestions/notifications?after="))
        assertEquals(1, response.items.single().commentCount)
    }
}
