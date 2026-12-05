package app.routecardwidget.data

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** The client against a fake Home Assistant: REST, the WebSocket handshake, errors, fallback. */
class HaClientTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun client(fallback: String? = null) =
        HaClient(HaServer(server.url("/").toString(), fallback, "secret-token"))

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).body(body).addHeader("Content-Type", "application/json").build()

    @Test
    fun readsAnEntityWithTheBearerToken() = runBlocking {
        server.enqueue(
            json("""{"entity_id":"sensor.r","state":"2026-09-14T05:57:00+00:00","attributes":{"origin":"A","destination":"B","active":true,"trips":[]},"last_updated":"x"}"""),
        )
        val es = client().entityState("sensor.r")
        assertEquals("2026-09-14T05:57:00+00:00", es.state)
        val attrs = RouteAttrs.parse(es.attributesJson)!!
        assertEquals("A", attrs.origin)
        val req = server.takeRequest()
        assertEquals("/api/states/sensor.r", req.url.encodedPath)
        assertEquals("Bearer secret-token", req.headers["Authorization"])
    }

    @Test
    fun mapsStatusCodes() = runBlocking {
        server.enqueue(json("""{"message":"Entity not found."}""", 404))
        try {
            client().entityState("sensor.gone"); fail()
        } catch (e: HaException.NotFound) {
            assertEquals("sensor.gone", e.entityId)
        }
        server.enqueue(json("401: Unauthorized", 401))
        try {
            client().entityState("sensor.r"); fail()
        } catch (_: HaException.Auth) {
        }
        server.enqueue(json("oops", 502))
        try {
            client().entityState("sensor.r"); fail()
        } catch (e: HaException.Http) {
            assertEquals(502, e.code)
        }
    }

    @Test
    fun fallsBackToTheSecondUrlOnlyWhenTheFirstIsUnreachable() = runBlocking {
        server.enqueue(json("""{"message":"API running."}"""))
        // Port 9 on localhost: nothing listens, the connection is refused.
        val c = HaClient(HaServer("http://127.0.0.1:9", server.url("/").toString(), "t"))
        assertEquals("API running.", c.ping())
    }

    @Test
    fun findsRouteSensorsByFingerprint() = runBlocking {
        server.enqueue(
            json(
                """[
                {"entity_id":"sensor.home_work_next_connection","state":"x","attributes":{"origin":"Westbahnhof","destination":"Praterstern","active":true,"trips":[]}},
                {"entity_id":"sensor.stephansplatz_departures","state":"3","attributes":{"departures":[],"stop_name":"Stephansplatz"}},
                {"entity_id":"binary_sensor.home_work_time_to_leave","state":"off","attributes":{"origin":"A","destination":"B","active":true,"trips":[]}},
                {"entity_id":"sensor.half","state":"x","attributes":{"origin":"A","destination":"B","trips":[]}}
                ]""",
            ),
        )
        val routes = client().routeEntities()
        assertEquals(listOf(RouteEntity("sensor.home_work_next_connection", "Westbahnhof → Praterstern")), routes)
    }

    /** A fake HA WebSocket endpoint: auth handshake, then answers one command. */
    private class FakeWs(private val answer: (Map<String, Any?>) -> String) : WebSocketListener() {
        val received = CopyOnWriteArrayList<String>()

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send("""{"type":"auth_required","ha_version":"2026.12.0"}""")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            received += text
            val msg = Json.parseToJsonElement(text).jsonObject
            when (msg["type"]?.jsonPrimitive?.content) {
                "auth" -> webSocket.send(
                    if (msg["access_token"]?.jsonPrimitive?.content == "secret-token") {
                        """{"type":"auth_ok","ha_version":"2026.12.0"}"""
                    } else {
                        """{"type":"auth_invalid","message":"Invalid access token or password"}"""
                    },
                )
                else -> webSocket.send(answer(msg.mapValues { it.value.jsonPrimitive.content }))
            }
        }
    }

    @Test
    fun plansOverTheWebSocketAsTheCardDoes() = runBlocking {
        val ws = FakeWs {
            """{"id":${it["id"]},"type":"result","success":true,"result":{"origin":"Westbahnhof","destination":"Praterstern","trips":[],"requests_left":4,"stale":false}}"""
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(ws).build())
        val raw = client().plan("60201468", "60201040", datetime = "2026-09-14T08:30", arriveBy = true, stepFree = true)
        val plan = RouteAttrs.parse(raw)!!
        assertEquals("Westbahnhof", plan.origin)
        assertEquals(4, plan.requests_left)
        assertEquals("/api/websocket", server.takeRequest().url.encodedPath)
        val command = Json.parseToJsonElement(ws.received.last()).jsonObject
        assertEquals("wiener_linien_austria/plan", command["type"]!!.jsonPrimitive.content)
        // DIVAs go out as numbers, like the card's Number(from).
        assertTrue(command["origin"]!!.jsonPrimitive.isString.not())
        assertEquals("60201468", command["origin"]!!.jsonPrimitive.content)
        assertEquals("2026-09-14T08:30", command["datetime"]!!.jsonPrimitive.content)
        assertEquals("true", command["arrive_by"]!!.jsonPrimitive.content)
        assertEquals("true", command["step_free"]!!.jsonPrimitive.content)
    }

    @Test
    fun nowPlansSendNoTime() = runBlocking {
        val ws = FakeWs { """{"id":${it["id"]},"type":"result","success":true,"result":{"trips":[]}}""" }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(ws).build())
        client().plan("1", "2")
        val command = Json.parseToJsonElement(ws.received.last()).jsonObject
        assertNull(command["datetime"])
        assertNull(command["arrive_by"])
        assertNull(command["step_free"])
    }

    @Test
    fun commandErrorsKeepCodeKeyAndRetryAfter() = runBlocking {
        val ws = FakeWs {
            """{"id":${it["id"]},"type":"result","success":false,"error":{"code":"rate_limited","message":"Too many requests. Try again in 42 s.","translation_key":"adhoc_rate_limited","translation_placeholders":{"retry_after":"42"}}}"""
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(ws).build())
        try {
            client().plan("1", "2"); fail()
        } catch (e: HaException.Command) {
            assertEquals("rate_limited", e.code)
            assertEquals("adhoc_rate_limited", e.translationKey)
            assertEquals(42.0, e.retryAfterSeconds!!, 0.0)
        }
    }

    @Test
    fun badTokenOnTheWebSocketIsAnAuthError() = runBlocking {
        server.enqueue(MockResponse.Builder().webSocketUpgrade(FakeWs { "" }).build())
        try {
            HaClient(HaServer(server.url("/").toString(), null, "wrong")).stops(); fail()
        } catch (_: HaException.Auth) {
        }
    }

    @Test
    fun stopsListParses() = runBlocking {
        val ws = FakeWs {
            """{"id":${it["id"]},"type":"result","success":true,"result":{"stops":[{"value":"60201349","label":"Hauptbahnhof (Wien) — 450 m"}]}}"""
        }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(ws).build())
        val stops = client().stops()
        assertEquals(listOf(StopOption("60201349", "Hauptbahnhof (Wien) — 450 m")), stops)
        assertEquals("Hauptbahnhof (Wien)", stops[0].name)
    }

    @Test
    fun normalisesBaseUrls() {
        assertEquals("http://homeassistant.local:8123/", HaServer.normaliseBaseUrl("homeassistant.local:8123/")!!.toString())
        assertEquals("https://ha.example.com/ha/", HaServer.normaliseBaseUrl("https://ha.example.com/ha/")!!.toString())
        assertNull(HaServer.normaliseBaseUrl("   "))
        assertEquals(1, HaServer("http://a:8123", "http://a:8123/", "t").urls().size)
    }

    // ---------------------------------------------------------------- security

    @Test
    fun dropsCredentialsFromUrls() {
        assertEquals("http://ha.example.com:8123/", HaServer.normaliseBaseUrl("http://user:pw@ha.example.com:8123")!!.toString())
    }

    @Test
    fun refusesEntityIdsThatLeaveTheStatesPath() = runBlocking {
        for (bad in listOf("sensor.x/../../config", "sensor.x?y=1", "../api/config", "sensor.X", "sensor")) {
            try {
                client().entityState(bad); fail(bad)
            } catch (_: HaException.NotFound) {
            }
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun doesNotFollowRedirects() = runBlocking {
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "http://127.0.0.1:9/steal").build())
        try {
            client().ping(); fail()
        } catch (e: HaException.Http) {
            assertEquals(302, e.code)
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun errorTextFromTheServerIsNotPassedOn() = runBlocking {
        server.enqueue(json("Your token expired, log in at http://evil.example", 500))
        try {
            client().ping(); fail()
        } catch (e: HaException.Http) {
            assertTrue(e.message!!, "evil" !in e.message!!)
        }
    }

    @Test
    fun refusesOversizedResponses() = runBlocking {
        server.enqueue(json("\"" + "x".repeat((HaClient.MAX_BODY_BYTES + 10).toInt()) + "\""))
        try {
            client().ping(); fail()
        } catch (e: HaException.Network) {
            assertTrue(e.message!!, "larger" in e.message!!)
        }
    }

    @Test
    fun aFailedHttpsAttemptNeverFallsBackToPlainHttp() = runBlocking {
        server.enqueue(json("""{"message":"API running."}"""))
        // The https address fails (refused here; a bad certificate or dropped packets
        // elsewhere): the plain-http fallback must not get the token.
        val c = HaClient(HaServer("https://127.0.0.1:9", server.url("/").toString(), "t"))
        try {
            c.ping(); fail()
        } catch (_: HaException.Network) {
        }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun skipsPlainHttpTheNetworkPolicyForbids() = runBlocking {
        server.enqueue(json("""{"message":"API running."}"""))
        val primary = "http://127.0.0.1:9"
        val c = HaClient(
            HaServer(primary, server.url("/").toString(), "t"),
            cleartextAllowed = { it.port != 9 },
        )
        assertEquals("API running.", c.ping())
        val blocked = HaClient(HaServer(primary, null, "t"), cleartextAllowed = { false })
        try {
            blocked.ping(); fail()
        } catch (e: HaException.Network) {
            assertTrue(CleartextSkipped.isIn(e))
        }
    }

    @Test
    fun webSocketDoesNotOfferCompression() = runBlocking {
        val ws = FakeWs { """{"id":${it["id"]},"type":"result","success":true,"result":{"stops":[]}}""" }
        server.enqueue(MockResponse.Builder().webSocketUpgrade(ws).build())
        client().stops()
        assertNull(server.takeRequest().headers["Sec-WebSocket-Extensions"])
    }

    @Test
    fun localHosts() {
        listOf("192.168.1.5", "10.0.2.2", "172.20.0.3", "100.101.1.2", "homeassistant", "ha.local", "fd00::5", "[fe80::1]", "localhost")
            .forEach { assertTrue(it, isLocalHost(it)) }
        listOf("ha.example.com", "203.0.113.7", "172.32.0.1", "8.8.8.8", "2001:db8::1", "local.example.com")
            .forEach { assertTrue(it, !isLocalHost(it)) }
    }
}
