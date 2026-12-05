package app.routecardwidget.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Errors the widget tells apart. */
sealed class HaException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    /** The token was refused (HTTP 401 / `auth_invalid`). */
    class Auth(message: String = "Access token refused") : HaException(message)

    /** Home Assistant could not be reached at any configured URL. */
    class Network(cause: Throwable) : HaException(cause.message ?: "Network error", cause)

    /** The entity does not exist (HTTP 404). */
    class NotFound(val entityId: String) : HaException("Entity not found: $entityId")

    /** Any other HTTP status. */
    class Http(val code: Int, message: String) : HaException("HTTP $code: $message")

    /** No server URL / token configured yet. */
    class NotConfigured : HaException("Home Assistant connection not set up")

    /** A WebSocket command answered `success: false`. Mirrors HA's error
     *  object, including the integration's translation key and placeholders
     *  (`retry_after` for `rate_limited`). */
    class Command(
        val code: String,
        message: String,
        val translationKey: String?,
        val placeholders: Map<String, String>,
    ) : HaException(message) {
        val retryAfterSeconds: Double? get() = placeholders["retry_after"]?.toDoubleOrNull()
    }
}

/** The connection settings the client needs. */
data class HaServer(
    val url: String,
    val fallbackUrl: String?,
    val token: String,
) {
    /** The URLs to try, in order, normalised and de-duplicated. */
    fun urls(): List<HttpUrl> =
        listOfNotNull(normaliseBaseUrl(url), fallbackUrl?.let(::normaliseBaseUrl)).distinct()

    companion object {
        /** `homeassistant.local:8123` → `http://homeassistant.local:8123/`. Null if unusable. */
        fun normaliseBaseUrl(raw: String): HttpUrl? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val parsed = withScheme.toHttpUrlOrNull() ?: return null
            // Keep a path prefix (reverse proxies under /ha/) but drop query/fragment.
            // The path must end in "/" so "api/..." resolves beneath it.
            val path = parsed.encodedPath.let { if (it.endsWith("/")) it else "$it/" }
            // Credentials in the URL would end up in error messages and the browser fallback.
            return parsed.newBuilder().encodedPath(path).query(null).fragment(null)
                .username("").password("").build()
        }
    }
}

/**
 * A small Home Assistant client: the REST API for entity states, and a
 * one-shot WebSocket session for the integration's commands
 * (`wiener_linien_austria/stops`, `wiener_linien_austria/plan`).
 *
 * The HA companion app keeps its credentials to itself (there is no API for
 * other apps to borrow its session), so this app authenticates on its own with
 * a long-lived access token created in the HA user profile.
 */
class HaClient(
    private val server: HaServer,
    private val http: OkHttpClient = defaultHttp,
    /** Whether the token may go to this plain-http URL on the current network. */
    private val cleartextAllowed: (HttpUrl) -> Boolean = { true },
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** `GET /api/` — "API running." when the token works. */
    suspend fun ping(): String = withFallback { base ->
        val body = get(base, "api/", MAX_BODY_BYTES)
        json.parseToJsonElement(body).jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: "OK"
    }

    /** `GET /api/config` → HA version string, for the settings screen. */
    suspend fun version(): String? = withFallback { base ->
        val body = get(base, "api/config", MAX_BODY_BYTES)
        json.parseToJsonElement(body).jsonObject["version"]?.jsonPrimitive?.contentOrNull
    }

    /** One entity's state and attributes. */
    suspend fun entityState(entityId: String): EntityState = withFallback { base ->
        // A strict id keeps the request on /api/states/<id> (no "../" to other endpoints).
        if (!isEntityId(entityId)) throw HaException.NotFound(entityId)
        val body = try {
            get(base, "api/states/$entityId", MAX_BODY_BYTES)
        } catch (e: HaException.Http) {
            if (e.code == 404) throw HaException.NotFound(entityId) else throw e
        }
        val obj = json.parseToJsonElement(body).jsonObject
        EntityState(
            entityId = entityId,
            state = obj["state"]?.jsonPrimitive?.contentOrNull ?: "unknown",
            attributesJson = (obj["attributes"] as? JsonObject ?: JsonObject(emptyMap())).toString(),
            lastUpdated = obj["last_updated"]?.jsonPrimitive?.contentOrNull,
        )
    }

    /**
     * Route sensors on this instance, found the way the card finds them: by the
     * attribute fingerprint only a route sensor has (`trips` + `origin` +
     * `destination` + boolean `active`), so entity ids in any language match.
     */
    suspend fun routeEntities(): List<RouteEntity> = withFallback { base ->
        val body = get(base, "api/states", MAX_STATES_BYTES)
        json.parseToJsonElement(body).jsonArray.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["entity_id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            if (!id.startsWith("sensor.")) return@mapNotNull null
            val attrs = obj["attributes"] as? JsonObject ?: return@mapNotNull null
            val isRoute = attrs["trips"] is kotlinx.serialization.json.JsonArray &&
                (attrs["origin"] as? JsonPrimitive)?.isString == true &&
                (attrs["destination"] as? JsonPrimitive)?.isString == true &&
                (attrs["active"] as? JsonPrimitive)?.booleanOrNull != null
            if (!isRoute) return@mapNotNull null
            val origin = attrs["origin"]!!.jsonPrimitive.content
            val destination = attrs["destination"]!!.jsonPrimitive.content
            RouteEntity(id, "$origin → $destination")
        }.sortedBy { it.name.lowercase() }
    }

    /** `wiener_linien_austria/stops`: every stop the planner accepts, nearest first. */
    suspend fun stops(): List<StopOption> {
        val result = command(buildJsonObject { put("type", "wiener_linien_austria/stops") })
        return result.jsonObject["stops"]?.jsonArray?.mapNotNull {
            val o = it.jsonObject
            val value = o["value"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val label = o["label"]?.jsonPrimitive?.contentOrNull ?: value
            StopOption(value, label)
        } ?: emptyList()
    }

    /**
     * `wiener_linien_austria/plan`, as the route card sends it: DIVAs as
     * numbers, `datetime` (Vienna wall clock, `YYYY-MM-DDTHH:MM`) and
     * `arrive_by` only for a chosen time, `step_free` only when on.
     * Returns the raw result JSON (same shape as the route sensor's attributes).
     */
    suspend fun plan(
        origin: String,
        destination: String,
        datetime: String? = null,
        arriveBy: Boolean = false,
        stepFree: Boolean = false,
    ): String {
        val payload = buildJsonObject {
            put("type", "wiener_linien_austria/plan")
            put("origin", origin.toLongOrNull() ?: 0L)
            put("destination", destination.toLongOrNull() ?: 0L)
            if (datetime != null) {
                put("datetime", datetime)
                put("arrive_by", arriveBy)
            }
            if (stepFree) put("step_free", true)
        }
        return command(payload).toString()
    }

    // ------------------------------------------------------------------
    // Plumbing
    // ------------------------------------------------------------------

    /** Runs `block` against each URL in turn (on the IO dispatcher: bodies are read blocking). */
    private suspend fun <T> withFallback(block: suspend (HttpUrl) -> T): T = withContext(Dispatchers.IO) {
        tryUrls(block)
    }

    private suspend fun <T> tryUrls(block: suspend (HttpUrl) -> T): T {
        val urls = server.urls()
        if (urls.isEmpty() || server.token.isBlank()) throw HaException.NotConfigured()
        var lastNetwork: Throwable? = null
        var httpsFailed = false
        for (base in urls) {
            if (!base.isHttps) {
                // Never fall back from https to plain http: anyone in the middle can make
                // the https attempt fail (bad certificate, dropped packets) to get the token
                // in clear text. Put a plain-http home address first if you want one.
                if (httpsFailed) continue
                if (!cleartextAllowed(base)) {
                    lastNetwork = CleartextSkipped(base.host)
                    continue
                }
            }
            try {
                return block(base)
            } catch (e: IOException) {
                // Only a transport failure moves on to the next URL; an answer
                // from HA (401, 404, an error result) is the answer.
                if (base.isHttps) httpsFailed = true
                lastNetwork = e
            }
        }
        throw HaException.Network(lastNetwork ?: IOException("unreachable"))
    }

    private suspend fun get(base: HttpUrl, path: String, maxBytes: Long): String {
        val url = base.resolve(path) ?: throw IOException("Bad URL $base$path")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${server.token}")
            .header("Accept", "application/json")
            .build()
        val response = http.newCall(request).await()
        response.use {
            when {
                it.code == 401 || it.code == 403 -> throw HaException.Auth()
                // Redirects are not followed (HA's API never redirects; a redirect would
                // take the request somewhere else). The body is not shown either: on a
                // plain-http connection it could be anyone's text.
                !it.isSuccessful -> throw HaException.Http(it.code, it.message.take(60))
            }
            return readBounded(it, maxBytes)
        }
    }

    /** One WebSocket session: authenticate, send one command, read its result. */
    private suspend fun command(payload: JsonObject): JsonElement = withFallback { base ->
        withTimeout(WS_TIMEOUT_MS) { wsCommand(base, payload) }
    }

    private suspend fun wsCommand(base: HttpUrl, payload: JsonObject): JsonElement {
        val wsUrl = base.resolve("api/websocket")!!.toString()
            .replaceFirst("http://", "ws://")
            .replaceFirst("https://", "wss://")
        val incoming = Channel<WsEvent>(Channel.UNLIMITED)
        val socket = http.newWebSocket(
            Request.Builder().url(wsUrl).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    incoming.trySend(WsEvent.Message(text))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    incoming.trySend(WsEvent.Failure(t))
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    incoming.trySend(WsEvent.Failure(IOException("WebSocket closed: $code $reason")))
                }
            },
        )
        try {
            while (true) {
                val msg = when (val event = incoming.receive()) {
                    is WsEvent.Failure -> throw (event.error as? IOException ?: IOException(event.error))
                    is WsEvent.Message -> {
                        if (event.text.length > MAX_BODY_BYTES) throw IOException("WebSocket message too large")
                        json.parseToJsonElement(event.text).jsonObject
                    }
                }
                when (msg["type"]?.jsonPrimitive?.contentOrNull) {
                    "auth_required" -> socket.send(
                        buildJsonObject {
                            put("type", "auth")
                            put("access_token", server.token)
                        }.toString(),
                    )
                    "auth_invalid" -> throw HaException.Auth(
                        msg["message"]?.jsonPrimitive?.contentOrNull ?: "Access token refused",
                    )
                    "auth_ok" -> socket.send(
                        JsonObject(payload + ("id" to JsonPrimitive(COMMAND_ID))).toString(),
                    )
                    "result" -> {
                        if (msg["id"]?.jsonPrimitive?.intOrNull != COMMAND_ID) continue
                        if (msg["success"]?.jsonPrimitive?.booleanOrNull == true) {
                            return msg["result"] ?: JsonObject(emptyMap())
                        }
                        val err = msg["error"] as? JsonObject ?: JsonObject(emptyMap())
                        throw HaException.Command(
                            code = err["code"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                            message = (err["message"]?.jsonPrimitive?.contentOrNull ?: "Command failed").take(300),
                            translationKey = err["translation_key"]?.jsonPrimitive?.contentOrNull,
                            placeholders = (err["translation_placeholders"] as? JsonObject)
                                ?.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }
                                ?: emptyMap(),
                        )
                    }
                    else -> Unit
                }
            }
        } finally {
            socket.close(1000, null)
            incoming.close()
        }
    }

    private sealed interface WsEvent {
        data class Message(val text: String) : WsEvent
        data class Failure(val error: Throwable) : WsEvent
    }

    data class EntityState(
        val entityId: String,
        val state: String,
        val attributesJson: String,
        val lastUpdated: String?,
    )

    companion object {
        private const val COMMAND_ID = 1
        private const val WS_TIMEOUT_MS = 30_000L

        /** Route sensor attributes, a plan, the stop list: real ones are well below this. */
        const val MAX_BODY_BYTES = 4L * 1024 * 1024

        /** `/api/states` lists every entity; large installations reach a few MB. */
        const val MAX_STATES_BYTES = 32L * 1024 * 1024

        private val ENTITY_ID = Regex("^[a-z0-9_]+\\.[a-z0-9_]+$")

        fun isEntityId(id: String): Boolean = ENTITY_ID.matches(id)

        val defaultHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                // HA's API never redirects; following one could hand the request (and on the
                // same host, the token) to an address nobody configured.
                .followRedirects(false)
                .followSslRedirects(false)
                // OkHttp offers permessage-deflate on WebSockets; without it a tiny
                // compressed frame can't inflate into gigabytes in memory.
                .addInterceptor { chain ->
                    val req = chain.request()
                    chain.proceed(
                        if (req.header("Upgrade") != null) req.newBuilder().removeHeader("Sec-WebSocket-Extensions").build() else req,
                    )
                }
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .pingInterval(10, TimeUnit.SECONDS)
                .build()
        }
    }
}

/** Reads a body, refusing anything larger than [maxBytes] instead of running out of memory. */
private fun readBounded(response: Response, maxBytes: Long): String {
    val source = response.body.source()
    if (source.request(maxBytes + 1)) throw IOException("Response larger than ${maxBytes / 1024 / 1024} MB")
    return source.buffer.readUtf8()
}

/** A plain-http URL left out because the token must not travel that way on this network. */
class CleartextSkipped(val host: String) : IOException("Plain http to $host is not used on this network") {
    companion object {
        /** Whether [e] (or anything it wraps) is a skipped plain-http URL. */
        fun isIn(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8).any { it is CleartextSkipped }
    }
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (!cont.isCancelled) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation { try { cancel() } catch (_: Exception) { } }
}

/**
 * True when [raw] would send the token unencrypted (http://) to a host that is not
 * obviously on the local network. Plain http is normal inside a home LAN, so this only
 * warns; over the internet it exposes the token to anyone on the path.
 */
fun isCleartextToRemote(raw: String): Boolean {
    val url = HaServer.normaliseBaseUrl(raw) ?: return false
    return !url.isHttps && !isLocalHost(url.host)
}

/**
 * True for names and addresses that only make sense inside a local network:
 * single-label names, mDNS/home suffixes, loopback, private, link-local and
 * CGNAT/Tailscale ranges (IPv4), loopback/link-local/unique-local (IPv6).
 */
fun isLocalHost(rawHost: String): Boolean {
    val host = rawHost.lowercase().removePrefix("[").removeSuffix("]")
    if (':' in host) { // IPv6 literal
        return host == "::1" || host.startsWith("fe80:") || host.startsWith("fc") || host.startsWith("fd")
    }
    val parts = host.split('.')
    val ip = parts.map { it.toIntOrNull() }
    if (parts.size == 4 && ip.all { it != null && it in 0..255 }) {
        val (a, b) = ip[0]!! to ip[1]!!
        return a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }
    if (host == "localhost" || '.' !in host) return true
    return LOCAL_SUFFIXES.any { host.endsWith(it) }
}

private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".home.arpa", ".localdomain")
