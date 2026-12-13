package ai.nuphos.phonecontrol

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI

internal class PairingLink(val server: HttpUrl, val token: String) {
    companion object {
        fun parse(text: String, debug: Boolean = BuildConfig.DEBUG): PairingLink? {
            val uri = try {
                URI(text.trim())
            } catch (_: java.net.URISyntaxException) {
                return null
            }
            if (uri.scheme != "nuphos-phone" || uri.rawAuthority != "pair" || uri.path != "") return null
            val query = uri.query ?: return null
            if (!query.startsWith("server=")) return null
            val origin = query.removePrefix("server=")
            val server = origin.toHttpUrlOrNull() ?: return null
            if (!server.isHttps && !(debug && server.host == "127.0.0.1")) return null
            if (origin.trimEnd('/') != server.toString().dropLast(1) || server.encodedPath != "/" ||
                server.username.isNotEmpty() || server.password.isNotEmpty() || server.query != null || server.fragment != null
            ) return null
            val token = uri.fragment ?: return null
            if (!Regex("nbj_[A-Za-z0-9_-]{43}").matches(token)) return null
            return PairingLink(server, token)
        }
    }
}

internal class PhonePairing(private val context: Context) {
    private val binding = AtomicFile(File(context.noBackupFilesDir, "phone.json"))

    private fun read(): JSONObject? = if (binding.baseFile.exists()) {
        binding.openRead().bufferedReader().use { JSONObject(it.readText()) }
    } else null

    fun server(): String? = read()?.optString("server")?.takeIf { it.isNotBlank() }

    fun deviceId(): String? = read()?.optString("deviceId")?.takeIf { it.isNotBlank() }

    fun clear() {
        binding.delete()
    }

    private fun versionName(): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "0.1"

    fun tunnelRequest(): Request? {
        val saved = read() ?: return null
        val url = saved.getString("server").toHttpUrlOrNull()?.newBuilder()
            ?.addPathSegments("agent/devices")?.addPathSegment(saved.getString("deviceId"))
            ?.addPathSegment("runtime-tunnel")?.build() ?: return null
        return Request.Builder().url(url)
            .header("Authorization", "Bearer ${saved.getString("credential")}")
            .header("x-atlas-client", "phone-control/${versionName()}").build()
    }

    fun pairWithSession(serverOrigin: String, bearerToken: String): Boolean {
        val server = serverOrigin.toHttpUrlOrNull() ?: return false
        val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).build()
        val body = JSONObject()
            .put("kind", "phone")
            .put("label", Build.MODEL.take(64))
        val request = Request.Builder()
            .url(server.newBuilder().addPathSegments("agent/devices/join-tokens").build())
            .header("Authorization", "Bearer $bearerToken")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val token = client.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) return false
            if (response.code != 201) throw IOException("Join token failed (${response.code})")
            JSONObject(response.body.string()).optString("token")
        }
        if (token.isBlank()) return false
        return redeem(PairingLink(server, token))
    }

    // A join consumes the code even if the response is lost.
    fun redeem(link: PairingLink): Boolean {
        val client = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false).build()
        val body = JSONObject()
            .put("kind", "phone")
            .put("token", link.token)
            .put("platform", "android")
            .put("label", Build.MODEL.take(64))
            .put("model", Build.MODEL.take(64))
        val request = Request.Builder()
            .url(link.server.newBuilder().addPathSegments("auth/devices/join").build())
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val result = client.newCall(request).execute().use {
            if (it.code == 401) return false
            if (it.code != 201) throw IOException("Pairing failed")
            JSONObject(it.body.string())
        }
        if (result.optString("kind") != "phone" || !result.optString("credential").startsWith("nbx_") ||
            result.optString("deviceId").isBlank() || result.optString("userId").isBlank()
        ) return false
        result.put("server", link.server.toString().dropLast(1))
        val output = binding.startWrite()
        try {
            output.write(result.toString().toByteArray())
            binding.finishWrite(output)
        } catch (e: IOException) {
            binding.failWrite(output)
            throw e
        }
        return true
    }
}
