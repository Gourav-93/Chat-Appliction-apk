/*
 * SessionSignalRClient owns one authenticated SignalR connection for session revocation events.
 */
package com.example.sandesh.data.auth

import com.microsoft.signalr.HubConnectionBuilder
import com.microsoft.signalr.HubConnectionState
import com.microsoft.signalr.TransportEnum
import io.reactivex.rxjava3.core.Completable
import io.reactivex.rxjava3.core.Single
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

private const val HubPath = "/hubs/chat"
private const val SessionReplacedEvent = "SessionReplaced"
private const val HttpTimeoutMillis = 15_000L
private const val StartTimeoutMillis = 30_000L
private const val StopTimeoutMillis = 10_000L

internal class SessionSignalRClient(
    backendOrigin: String,
    accessToken: String,
    allowLocalDebugHttp: Boolean,
    // Enqueue callbacks to the owner, which must recheck this instance after dispatch.
    onEvent: (SessionSignalRClient, Event) -> Unit
) {
    enum class State { New, Starting, Connected, Disconnected, Closing, Closed }
    enum class StartOutcome { Started, AlreadyStarted, Retired, Failed, TimedOut }
    enum class CloseOutcome { Stopped, Failed, TimedOut }
    enum class Event { SessionReplaced, MalformedSessionReplaced, UnexpectedClosed }

    private val hubUrl = configuredHubUrl(backendOrigin, allowLocalDebugHttp)
    private val bearer = AtomicReference<String?>(accessToken)
    private val dispatcher = Dispatcher()
    private val connectionPool = ConnectionPool()
    private val lifecycleLock = Any()
    private val closed = CompletableDeferred<CloseOutcome>()
    private val mutableState = MutableStateFlow(State.New)
    private var eventListener: ((SessionSignalRClient, Event) -> Unit)? = onEvent

    val state = mutableState.asStateFlow()

    init {
        require(accessToken.isNotEmpty() && accessToken.all { it in '!'..'~' }) {
            "Invalid SignalR bearer token."
        }
    }

    // The Java builder uses JSON by default.
    private val connection = HubConnectionBuilder.create(hubUrl.toString())
        .withTransport(TransportEnum.WEBSOCKETS)
        .shouldSkipNegotiate(false)
        .withHandshakeResponseTimeout(HttpTimeoutMillis)
        .withAccessTokenProvider(Single.defer {
            val token = bearer.get()
            if (token == null) Single.error(IllegalStateException("SignalR connection retired."))
            else Single.just(token)
        })
        .setHttpClientBuilderCallback { builder ->
            builder.dispatcher(dispatcher)
                .connectionPool(connectionPool)
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(HttpTimeoutMillis, TimeUnit.MILLISECONDS)
                .readTimeout(HttpTimeoutMillis, TimeUnit.MILLISECONDS)
                .addInterceptor { chain ->
                    val request = chain.request()
                    // SignalR can issue a new request for a URL returned by negotiation.
                    if (!isHubRequest(request.url)) throw IOException("Unapproved SignalR endpoint.")
                    val token = bearer.get() ?: throw IOException("SignalR connection retired.")
                    if (request.header("Authorization") != "Bearer $token") {
                        throw IOException("Unexpected SignalR authentication.")
                    }
                    chain.proceed(request)
                }
        }
        .build()

    private val replacementSubscription = connection.on(
        SessionReplacedEvent,
        { payload: Any? ->
            val message = (payload as? Map<*, *>)?.get("message") as? String
            // The server text is display data. Only the event classification leaves this transport.
            val event = if (message.isNullOrBlank()) Event.MalformedSessionReplaced else Event.SessionReplaced
            val listener = synchronized(lifecycleLock) {
                val current = mutableState.value
                eventListener.takeIf { current == State.Starting || current == State.Connected }
            }
            listener?.invoke(this, event)
        },
        Any::class.java
    )

    init {
        connection.onClosed {
            val listener = synchronized(lifecycleLock) {
                val previous = mutableState.value
                if (previous != State.Starting && previous != State.Connected) return@onClosed
                bearer.set(null)
                mutableState.value = State.Disconnected
                val notify = eventListener.takeIf { previous == State.Connected }
                eventListener = null
                notify
            }
            listener?.invoke(this, Event.UnexpectedClosed)
        }
    }

    // A wrapper is single-use. Its owner must close it after an unexpected disconnect.
    suspend fun start(): StartOutcome {
        var ownsStart = false
        val outcome = try {
            withContext(Dispatchers.IO) {
                val task = synchronized(lifecycleLock) {
                    when (mutableState.value) {
                        State.New -> Unit
                        State.Starting, State.Connected -> return@withContext StartOutcome.AlreadyStarted
                        State.Disconnected, State.Closing, State.Closed -> return@withContext StartOutcome.Retired
                    }
                    ownsStart = true
                    mutableState.value = State.Starting
                    connection.start()
                }
                val started = withTimeoutOrNull(StartTimeoutMillis) { task.awaitSuccess() }
                synchronized(lifecycleLock) {
                    when {
                        mutableState.value == State.Closing || mutableState.value == State.Closed -> StartOutcome.Retired
                        started == null -> StartOutcome.TimedOut
                        started && mutableState.value == State.Starting -> {
                            mutableState.value = State.Connected
                            StartOutcome.Started
                        }
                        else -> StartOutcome.Failed
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            if (ownsStart) withContext(NonCancellable) { close() }
            throw cancelled
        } catch (_: RuntimeException) {
            StartOutcome.Failed
        }
        if (ownsStart && outcome != StartOutcome.Started) close()
        return outcome
    }

    suspend fun close(): CloseOutcome {
        val shouldClose = synchronized(lifecycleLock) {
            if (mutableState.value == State.Closing || mutableState.value == State.Closed) {
                false
            } else {
                bearer.set(null)
                eventListener = null
                mutableState.value = State.Closing
                true
            }
        }
        if (!shouldClose) return closed.await()

        return withContext(NonCancellable + Dispatchers.IO) {
            val outcome = try {
                disposeConnection()
            } catch (_: RuntimeException) {
                CloseOutcome.Failed
            }
            mutableState.value = State.Closed
            closed.complete(outcome)
            outcome
        }
    }

    private suspend fun disposeConnection(): CloseOutcome {
        try {
            replacementSubscription.unsubscribe()
            if (connection.connectionState == HubConnectionState.CONNECTING) dispatcher.cancelAll()
            val stopped = withTimeoutOrNull(StopTimeoutMillis) { connection.stop().awaitSuccess() }
            if (stopped == null) return CloseOutcome.TimedOut
            if (!stopped || connection.connectionState != HubConnectionState.DISCONNECTED) return CloseOutcome.Failed
            // The SDK's close() waits for stop(), so call it only after disconnection.
            connection.close()
            return CloseOutcome.Stopped
        } finally {
            dispatcher.cancelAll()
            connectionPool.evictAll()
            dispatcher.executorService.shutdown()
        }
    }

    private fun isHubRequest(url: HttpUrl): Boolean =
        url.scheme == hubUrl.scheme && url.host == hubUrl.host && url.port == hubUrl.port &&
            url.username.isEmpty() && url.password.isEmpty() && url.fragment == null &&
            when (url.encodedPath) {
                HubPath -> url.queryParameterNames.all { it == "id" }
                "$HubPath/negotiate" -> url.queryParameterNames.all { it == "negotiateVersion" }
                else -> false
            }
}

private fun configuredHubUrl(value: String, allowLocalDebugHttp: Boolean): HttpUrl {
    require(value.length in 1..512) { "Invalid SignalR backend origin." }
    val origin = try {
        URI(value)
    } catch (_: URISyntaxException) {
        throw IllegalArgumentException("Invalid SignalR backend origin.")
    }
    val scheme = origin.scheme?.lowercase(Locale.ROOT)
    val host = origin.host?.lowercase(Locale.ROOT)
    val port = origin.port
    require(
        host != null && (port == -1 || port in 1..65_535) &&
            origin.rawAuthority?.endsWith(':') == false && origin.rawUserInfo == null &&
            origin.rawQuery == null && origin.rawFragment == null &&
            (origin.rawPath.isNullOrEmpty() || origin.rawPath == "/")
    ) { "Invalid SignalR backend origin." }
    require(scheme == "https" || (allowLocalDebugHttp && scheme == "http" && host == "localhost" && port == 5261)) {
        "Unsupported SignalR backend origin."
    }
    return origin.resolve(HubPath).toASCIIString().toHttpUrlOrNull()
        ?: throw IllegalArgumentException("Invalid SignalR backend origin.")
}

private suspend fun Completable.awaitSuccess(): Boolean = suspendCancellableCoroutine { continuation ->
    val observer = subscribe({ continuation.resume(true) }, { continuation.resume(false) })
    // Disposing this observer does not stop the SDK's underlying connection attempt.
    continuation.invokeOnCancellation { observer.dispose() }
}
