package info.schnecki.cloudcap

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class SessionApi(
    serverUrl: String,
    private val token: String,
) {
    class ApiException(val http: Int, message: String) : IOException(message)

    data class Finished(val sha256: String, val bytes: Long, val filename: String)

    private val endpoint = serverUrl.toHttpUrl()
    private val octet = "application/octet-stream".toMediaType()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun start(): String = retry {
        val json = call("start") { post(ByteArray(0).toRequestBody(octet)) }
        json.getString("session_id")
    }

    fun chunk(sessionId: String, index: Int, pcm: ByteArray): Long = retry {
        val json = call("chunk") {
            header("X-Session-Id", sessionId)
            header("X-Chunk-Index", index.toString())
            post(pcm.toRequestBody(octet))
        }
        json.getLong("total")
    }

    fun finish(sessionId: String): Finished = retry {
        val json = call("finish") {
            header("X-Session-Id", sessionId)
            post(ByteArray(0).toRequestBody(octet))
        }
        Finished(
            sha256 = json.getString("sha256"),
            bytes = json.getLong("bytes"),
            filename = json.getString("filename"),
        )
    }

    fun download(sessionId: String, dest: File) {
        retry {
            val request = Request.Builder()
                .url(endpoint.newBuilder().addQueryParameter("action", "file").build())
                .header("X-Auth-Token", token)
                .header("X-Session-Id", sessionId)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw errorFrom(response.code, response.body?.string().orEmpty())
                    }
                    val body = response.body ?: throw IOException("leere antwort")
                    dest.outputStream().use { out -> body.byteStream().copyTo(out) }
                }
            } catch (e: Exception) {
                dest.delete()
                throw e
            }
        }
    }

    private fun call(action: String, configure: Request.Builder.() -> Request.Builder): JSONObject {
        val request = Request.Builder()
            .url(endpoint.newBuilder().addQueryParameter("action", action).build())
            .header("X-Auth-Token", token)
            .header("User-Agent", USER_AGENT)
            .configure()
            .build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw errorFrom(response.code, text)
            }
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                throw ApiException(response.code, "keine json-antwort")
            }
            if (!json.optBoolean("ok")) {
                throw ApiException(response.code, json.optString("error", "antwort ohne ok"))
            }
            return json
        }
    }

    private fun errorFrom(code: Int, text: String): ApiException {
        val message = try {
            JSONObject(text).optString("error", "HTTP $code")
        } catch (_: Exception) {
            if (text.isBlank()) "HTTP $code" else text
        }
        return ApiException(code, message)
    }

    private fun <T> retry(times: Int = 3, block: () -> T): T {
        var last: IOException? = null
        repeat(times) { attempt ->
            try {
                return block()
            } catch (e: ApiException) {
                if (e.http in 400..499) throw e
                last = e
            } catch (e: IOException) {
                last = e
            }
            if (attempt < times - 1) {
                Thread.sleep(400L * (attempt + 1))
            }
        }
        throw last ?: IOException("upload fehlgeschlagen")
    }

    private companion object {
        const val USER_AGENT = "cloudcap/0.1"
    }
}
