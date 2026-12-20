package org.beyondmaps.data

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.beyondmaps.BuildConfig
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a service gave no answer, in the terms the interface explains. */
enum class Failure {
    /** No key in the app for this service. */
    NoKey,

    /** The key was refused: revoked, expired or mistyped. */
    KeyRefused,

    /** The key is good, but not for this. */
    Forbidden,
    NotFound,
    RateLimited,

    /** The month's free allowance is spent, and the app is set to stay within it. */
    OverAllowance,

    /** Through a site open to all: what it gives in a day is spent, its own day or this address's part of it. */
    OverDay,
    BadRequest,
    ServerError,
    Timeout,
    Offline,
    BadAnswer,
}

class ServiceException(val failure: Failure, val source: String, detail: String? = null) :
    IOException("$source: $failure" + (detail?.let { " ($it)" } ?: ""))

/** The shared HTTP client: JSON in and out, errors put in common terms, keys never in a message. */
class Http(val client: OkHttpClient = defaultClient()) {

    suspend fun json(source: String, request: Request, secret: String = ""): JsonElement {
        val body = text(source, request, secret)
        return withContext(Dispatchers.Default) {
            try {
                JSON.parseToJsonElement(body)
            } catch (e: IllegalArgumentException) {
                throw ServiceException(Failure.BadAnswer, source, "not JSON")
            }
        }
    }

    suspend fun text(source: String, request: Request, secret: String = ""): String = withContext(Dispatchers.IO) {
        val response = send(source, request)
        response.use { r ->
            val body = try {
                r.peekBody(MAX_BODY).string()
            } catch (e: IOException) {
                throw map(source, e)
            }
            if (!r.isSuccessful) throw told(failure(source, r.code, body, secret))
            body
        }
    }

    /** A refusal is written in the log, or it would be seen nowhere. What was asked stays out of it, unless the app is being worked on. */
    private fun told(e: ServiceException): ServiceException = e.also { Log.w("Services", if (BuildConfig.DEBUG) e.message.orEmpty() else "${e.source}: ${e.failure}") }

    /** An answer that is not text: a tile, an image. */
    suspend fun bytes(source: String, request: Request, secret: String = ""): ByteArray = withContext(Dispatchers.IO) {
        send(source, request).use { r ->
            val body = try {
                r.peekBody(MAX_BODY).bytes()
            } catch (e: IOException) {
                throw map(source, e)
            }
            if (!r.isSuccessful) throw told(failure(source, r.code, body.decodeToString(), secret))
            body
        }
    }

    /** Where a link redirects to, without going there. */
    suspend fun redirect(url: String): String? = withContext(Dispatchers.IO) {
        send("link", Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).use { it.header("Location") }
    }

    /** The lines of an answer as they come: words written while they are read. */
    fun lines(source: String, request: Request, secret: String = ""): Flow<String> = flow {
        send(source, request).use { r ->
            if (!r.isSuccessful) throw failure(source, r.code, r.body?.string().orEmpty(), secret)
            val body = r.body ?: throw ServiceException(Failure.BadAnswer, source, "no body")
            try {
                while (true) emit(body.source().readUtf8Line() ?: break)
            } catch (e: IOException) {
                throw map(source, e)
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun send(source: String, request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(map(source, e))
            }

            override fun onResponse(call: Call, response: Response) = continuation.resume(response) { _, r, _ -> r.close() }
        })
    }

    private fun map(source: String, e: IOException): ServiceException = when (e) {
        is ServiceException -> e
        is SocketTimeoutException, is InterruptedIOException -> ServiceException(Failure.Timeout, source)
        else -> ServiceException(Failure.Offline, source, e.javaClass.simpleName)
    }

    companion object {
        private const val MAX_BODY = 24L * 1024 * 1024
        internal val JSON = Json { isLenient = true }
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

        /** How the app names itself to the services: what it is, and where its source can be read when the build says. */
        val USER_AGENT: String = "BeyondMaps/${BuildConfig.VERSION_NAME} (Android)" + BuildConfig.SOURCE_URL.filter { it in '!'..'~' }.let { if (it.isEmpty()) "" else " +$it" }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            // Keys travel in queries and headers: they must not follow a redirection elsewhere.
            .followRedirects(false)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(if (request.header("User-Agent") != null) request else request.newBuilder().header("User-Agent", USER_AGENT).build())
            }
            .build()

        fun get(base: String, query: Map<String, String?> = emptyMap(), headers: Map<String, String> = emptyMap()): Request =
            Request.Builder().url(url(base, query)).apply { headers.forEach { (k, v) -> header(k, v) } }.build()

        fun post(base: String, body: JsonElement, query: Map<String, String?> = emptyMap(), headers: Map<String, String> = emptyMap()): Request =
            Request.Builder().url(url(base, query)).post(body.toString().toRequestBody(JSON_TYPE))
                .apply { headers.forEach { (k, v) -> header(k, v) } }.build()

        private fun url(base: String, query: Map<String, String?>): HttpUrl = base.toHttpUrl().newBuilder().apply {
            query.forEach { (k, v) -> if (v != null) addQueryParameter(k, v) }
        }.build()

        internal fun failure(source: String, status: Int, body: String, secret: String): ServiceException {
            val detail = body.take(300).let { if (secret.isEmpty()) it else it.replace(secret, "…") }.replace(Regex("\\s+"), " ")
            val kind = when (status) {
                401, 498, 499 -> Failure.KeyRefused
                403 -> Failure.Forbidden
                404 -> Failure.NotFound
                429 -> Failure.RateLimited
                in 400..499 -> Failure.BadRequest
                else -> Failure.ServerError
            }
            return ServiceException(kind, source, "HTTP $status $detail")
        }
    }
}

/** Keeps requests to a shared community server apart, as its operators ask. */
class Pace(private val intervalMs: Long) {
    private val mutex = Mutex()
    private var last = 0L

    suspend fun wait() = mutex.withLock {
        val now = System.nanoTime() / 1_000_000
        val left = last + intervalMs - now
        if (last != 0L && left > 0) delay(left)
        last = System.nanoTime() / 1_000_000
    }
}
