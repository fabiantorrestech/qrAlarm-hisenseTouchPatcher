package com.sweak.qralarm.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Talks to the small home server (see server/ in the repo). Plain HTTP with long polling: no
 * extra libraries, and nothing runs unless an alarm is ringing or the app syncs settings.
 */
@Singleton
class SyncServerClient @Inject constructor() {

    @Serializable
    data class StoredEvent(val seq: Long, val env: SignedEnvelope)

    @Serializable
    data class PollResponse(val events: List<StoredEvent> = emptyList(), val last: Long = 0)

    @Serializable
    private data class PostResponse(val seq: Long = 0)

    suspend fun post(baseUrl: String, envelope: SignedEnvelope): Long = withContext(Dispatchers.IO) {
        val connection = open(eventsUrl(baseUrl, envelope.group), timeoutMillis = POST_TIMEOUT_MILLIS)
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use {
                it.write(SyncProtocol.json.encodeToString(SignedEnvelope.serializer(), envelope).toByteArray())
            }
            val body = readBody(connection)
            SyncProtocol.json.decodeFromString(PostResponse.serializer(), body).seq
        } finally {
            connection.disconnect()
        }
    }

    /** Returns events after [afterSeq]; waits up to [waitSeconds] for new ones (long poll). */
    suspend fun poll(baseUrl: String, group: String, afterSeq: Long, waitSeconds: Int): PollResponse =
        withContext(Dispatchers.IO) {
            val url = eventsUrl(baseUrl, group) + "?after=$afterSeq&wait=$waitSeconds"
            val connection = open(url, timeoutMillis = waitSeconds * 1000 + POST_TIMEOUT_MILLIS)
            try {
                SyncProtocol.json.decodeFromString(PollResponse.serializer(), readBody(connection))
            } finally {
                connection.disconnect()
            }
        }

    private fun eventsUrl(baseUrl: String, group: String): String =
        baseUrl.trimEnd('/') + "/v1/groups/" + URLEncoder.encode(group, "UTF-8") + "/events"

    private fun open(url: String, timeoutMillis: Int): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MILLIS
            readTimeout = timeoutMillis
            useCaches = false
        }

    private fun readBody(connection: HttpURLConnection): String {
        val code = connection.responseCode
        if (code !in 200..299) throw IllegalStateException("Server answered HTTP $code")
        return connection.inputStream.use { it.readBytes().decodeToString() }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MILLIS = 3_000
        private const val POST_TIMEOUT_MILLIS = 5_000
    }
}
