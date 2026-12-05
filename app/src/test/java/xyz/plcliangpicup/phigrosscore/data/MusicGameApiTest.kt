package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import kotlinx.serialization.json.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test

class MusicGameApiTest {
    @Test fun cancelledAnswerDoesNotWaitForTheOldTimeoutOrReplayTheMutation() = kotlinx.coroutines.runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val job = async { api.musicGameAction("token", "g", "answer", "Reimei", expectedRound = 2) }
            val request = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS) }
            assertNotNull(request)
            assertEquals(2, Json.parseToJsonElement(request!!.body.readUtf8()).jsonObject["expectedRound"]?.jsonPrimitive?.int)
            val start = System.nanoTime()
            job.cancel(); job.join()
            assertTrue((System.nanoTime() - start) / 1_000_000 < 1500)
            assertEquals(1, server.requestCount)
        }
    }
    @Test fun expiredStatusActionAndArtworkPreserveTheValidationError() = runTest {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(MockResponse().setResponseCode(422).setBody("""{"detail":"参数校验错误: 对局不存在或已过期"}""")) }
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val calls: List<suspend () -> Unit> = listOf(
                { api.fetchMusicGame("token", "expired") },
                { api.musicGameAction("token", "expired", "leave") },
                { api.fetchMusicGameArtworkSource("token", "expired", 1) },
            )
            for (call in calls) {
                try { call(); fail("Expired game should fail") }
                catch (error: ApiException) {
                    assertEquals(422, error.statusCode)
                    assertTrue(error.message.contains("对局不存在或已过期"))
                }
            }
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun fullArtworkRetriesTransientFailuresWithoutRefetchingOtherGameData() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setHeader("Content-Type","image/jpeg").setBody("jpeg-source"))
            val api=PhiApiClient(server.url("/").toString(),Json {ignoreUnknownKeys=true})
            assertEquals("jpeg-source",api.fetchMusicGameArtworkSource("token","g",2).decodeToString())
            repeat(2) {
                val request=server.takeRequest()
                assertEquals("/api/v2/games/music/g/artwork?source=full&round=2",request.path)
                assertEquals("Bearer token",request.getHeader("Authorization"))
                assertEquals("image/jpeg, image/png",request.getHeader("Accept"))
            }
            assertEquals(2,server.requestCount)
        }
    }
    @Test fun cancelledArtworkRequestDoesNotWaitForTheOldNetworkTimeout() = kotlinx.coroutines.runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE))
            val api=PhiApiClient(server.url("/").toString(),Json {ignoreUnknownKeys=true})
            val job=async {api.fetchMusicGameArtworkSource("token","g",1)}
            val requested=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){server.takeRequest(5,java.util.concurrent.TimeUnit.SECONDS)}
            assertNotNull(requested)
            val start=System.nanoTime()
            job.cancel();job.join()
            assertTrue((System.nanoTime()-start)/1_000_000<1500)
            assertEquals(1,server.requestCount)
        }
    }
    @Test fun customSongCountsAndRoomCapacityAreSentWithJoinCode() = runTest {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(MockResponse().setBody(fixture)) }
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            api.createMusicGame("token", "letter", "single", 3)
            val solo = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals(3, solo["songCount"]?.jsonPrimitive?.int)
            api.createMusicGame("token", "guess", "room", 10, 4, listOf("Chapter 5", "HyuN"))
            val room = Json.parseToJsonElement(server.takeRequest().body.readUtf8()).jsonObject
            assertEquals("room", room["mode"]?.jsonPrimitive?.content)
            assertEquals(4, room["maxPlayers"]?.jsonPrimitive?.int)
            assertEquals(listOf("Chapter 5", "HyuN"), room["scopes"]?.jsonArray?.map { it.jsonPrimitive.content })
            assertEquals(true, room["rematchEnabled"]?.jsonPrimitive?.boolean)
            api.joinMusicGame("token", "628419")
            val join = server.takeRequest()
            assertEquals("/api/v2/games/music/join/628419", join.path)
            assertEquals("Bearer token", join.getHeader("Authorization"))
            assertEquals(true, Json.parseToJsonElement(join.body.readUtf8()).jsonObject["rematchEnabled"]?.jsonPrimitive?.boolean)
        }
    }
    @Test fun timeLeaderboardPreservesCountAndWinBoardDecodesZero() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"kind":"letter","board":"time","songCount":5,"items":[{"rank":1,"nickname":"玩家","value":7500,"isMe":true}],"myValue":7500}"""))
            server.enqueue(MockResponse().setBody("""{"kind":"guess","board":"wins","items":[],"myValue":0}"""))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val times = api.fetchMusicGameLeaderboard("token", "letter", "time", 5)
            assertEquals(7500L, times.myValue); assertEquals(5, times.songCount)
            val request = server.takeRequest()
            assertEquals("/api/v2/games/music/leaderboard?kind=letter&board=time&songCount=5", request.path)
            assertEquals("Bearer token", request.getHeader("Authorization"))
            val wins = api.fetchMusicGameLeaderboard("token", "guess", "wins", 10)
            assertEquals(0L, wins.myValue); assertTrue(wins.items.isEmpty())
        }
    }
    @Test fun artworkReadyCarriesTheCurrentRoundAndSaveIdentityDecodes() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse().setBody("""{"gameId":"g","kind":"guess","phase":"loading","round":2,"artworkReady":true,"players":[{"seat":1,"nickname":"凉皮","avatar":"Glaciaxion","isMe":true}]}"""))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val status = api.musicGameAction("token", "g", "artwork_ready", slot = 2, expectedMatch = 3)
            assertEquals("凉皮", status.players.single().nickname)
            assertEquals("Glaciaxion", status.players.single().avatar)
            assertTrue(status.artworkReady)
            assertNull(status.deadlineAtEpochMs)
            val request = server.takeRequest()
            assertEquals("Bearer token", request.getHeader("Authorization"))
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals("artwork_ready", body["action"]?.jsonPrimitive?.content)
            assertEquals(2, body["slot"]?.jsonPrimitive?.int)
            assertEquals(3, body["expectedMatch"]?.jsonPrimitive?.int)
        }
    }

    private val fixture = """{"gameId":"abc","kind":"letter","mode":"public","phase":"playing","isHost":false,"players":[{"seat":1,"nickname":"玩家 1","score":2,"isMe":true}],"puzzles":[{"slot":1,"masked":"*e**e*","solved":false}],"opened":["e"],"round":1,"totalRounds":1,"serverNowEpochMs":1234,"revision":5}"""
    @Test fun directMatchStatusAndActionUseAuthenticatedContract() = runTest {
        MockWebServer().use { server ->
            server.start()
            repeat(3) { server.enqueue(MockResponse().setBody(fixture)) }
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val created = api.createMusicGame("token", "letter", "public")
            assertEquals("public", created.mode); assertNull(created.puzzles.single().answer)
            val create = server.takeRequest(); assertEquals("/api/v2/games/music", create.path)
            assertEquals("Bearer token", create.getHeader("Authorization"))
            assertEquals("letter", Json.parseToJsonElement(create.body.readUtf8()).jsonObject["kind"]?.jsonPrimitive?.content)
            val status = api.fetchMusicGame("token", "abc"); assertEquals(5L, status.revision)
            assertEquals("GET", server.takeRequest().method)
            api.musicGameAction("token", "abc", "answer", "Reimei", 1)
            val action = server.takeRequest(); assertEquals("Bearer token", action.getHeader("Authorization"))
            val body = Json.parseToJsonElement(action.body.readUtf8()).jsonObject
            assertEquals("answer", body["action"]?.jsonPrimitive?.content)
            assertEquals(1, body["slot"]?.jsonPrimitive?.int)
        }
    }
    @Test fun artworkIsFetchedWithBearerAndNoAnswerInUrl() = runTest {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody("image-bytes"))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            assertEquals("image-bytes", api.fetchMusicGameArtwork("token", "abc").decodeToString())
            val request = server.takeRequest()
            assertEquals("/api/v2/games/music/abc/artwork", request.path)
            assertEquals("Bearer token", request.getHeader("Authorization"))
        }
    }
    @Test fun guessCanStartPublicMatchingWithoutAnyRoomFields() = runTest {
        MockWebServer().use { server ->
            server.start(); server.enqueue(MockResponse().setBody("""{"gameId":"queue","kind":"guess","mode":"public","phase":"waiting","puzzles":[],"players":[{"seat":1,"nickname":"玩家 1","isMe":true}]}"""))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            val game = api.createMusicGame("token", "guess", "public")
            assertEquals("waiting", game.phase); assertTrue(game.puzzles.isEmpty())
            val request = server.takeRequest()
            val body = Json.parseToJsonElement(request.body.readUtf8()).jsonObject
            assertEquals(setOf("kind", "mode", "waitForArtwork"), body.keys)
            assertTrue(body["waitForArtwork"]!!.jsonPrimitive.boolean)
            assertEquals("public", body["mode"]?.jsonPrimitive?.content)
            assertEquals("guess", body["kind"]?.jsonPrimitive?.content)
        }
    }
}
