package io.github.gernalix.sveglia

import android.content.Context
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.net.URI
import java.net.URL
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection

fun validatedEndpoint(value: String): String {
    val parsed = URI(value)
    require(parsed.scheme == "https" && !parsed.host.isNullOrBlank() && parsed.userInfo == null &&
        parsed.query == null && parsed.fragment == null && parsed.port in -1..65535)
    return value.trimEnd('/')
}

fun fetchJson(url: String, method: String, body: JSONObject? = null, token: String? = null, etag: String? = null): JSONObject {
    require(url.startsWith("https://"))
    val conn = URL(url).openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.requestMethod = method
        conn.connectTimeout = 8000
        conn.readTimeout = 12000
        conn.useCaches = false
        conn.setRequestProperty("Accept", "application/json")
        if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
        if (etag != null) conn.setRequestProperty("If-Match", etag)
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = conn.responseCode
        if (code !in 200..299) throw RemoteFailure(code)
        return conn.inputStream.bufferedReader().use { reader ->
            val output = StringBuilder()
            val block = CharArray(8192)
            while (true) {
                val n = reader.read(block)
                if (n < 0) break
                require(output.length + n <= 16 * 1024 * 1024)
                output.append(block, 0, n)
            }
            JSONObject(output.toString())
        }
    } catch (e: RemoteFailure) {
        throw e
    } catch (_: Exception) {
        throw RemoteFailure(0, "Connessione non riuscita")
    } finally { conn.disconnect() }
}

object CalendarAuth {
    fun request(context: Context) = Identity.getAuthorizationClient(context).authorize(
        AuthorizationRequest.builder().setRequestedScopes(listOf(
            Scope("https://www.googleapis.com/auth/calendar.calendarlist.readonly"),
            Scope("https://www.googleapis.com/auth/calendar.events"),
        )).build()
    )
    fun token(result: AuthorizationResult): String =
        result.accessToken?.takeIf { it.isNotBlank() } ?: throw RemoteFailure(401, "Consenso Google necessario")

    fun background(context: Context): String {
        val result = try { Tasks.await(request(context), 20, TimeUnit.SECONDS) }
        catch (_: Exception) { throw RemoteFailure(401, "Autorizza di nuovo Calendar") }
        return token(result)
    }
    fun feed(token: String) = CalendarFeed { method, path, body, etag ->
        fetchJson("https://www.googleapis.com/calendar/v3$path", method, body, token, etag)
    }
}

fun errorCode(e: Throwable) = when (e) {
    is RemoteFailure -> if (e.code == 0) "RETE" else "HTTP-" + e.code
    is SecurityException -> "PERMESSI"
    is IllegalArgumentException -> "FORMATO"
    else -> "INDISPONIBILE"
}
