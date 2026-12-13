package ai.nuphos.android.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit

@Serializable
internal data class ZenMuxWindow(
    @SerialName("used_flows") val used: Double,
    @SerialName("max_flows") val limit: Double,
    @SerialName("remaining_flows") val remaining: Double,
    @SerialName("usage_percentage") val fraction: Double,
    @SerialName("resets_at") val resetsAt: String? = null,
)

@Serializable
internal data class ZenMuxUsage(
    @SerialName("quota_5_hour") val hours: ZenMuxWindow,
    @SerialName("quota_7_day") val week: ZenMuxWindow,
)

@Serializable
private data class Subscription(val data: ZenMuxUsage)

internal class ManagerKeyRejected : IOException()
internal class UsageRateLimited : IOException()

internal object ZenMuxManagement {
    private val json = Json { ignoreUnknownKeys = true }
    // No Nuphos authentication, interceptors, redirects or application proxy.
    val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .callTimeout(15, TimeUnit.SECONDS)
        .build()

    fun request(key: String): Request {
        if (key.length !in 1..4096 || key.any { it.code !in 33..126 }) throw ManagerKeyRejected()
        return Request.Builder()
            .url("https://zenmux.dev/api/v1/management/subscription/detail")
            .header("Authorization", "Bearer $key").build()
    }

    fun decode(status: Int, body: String): ZenMuxUsage {
        if (status == 401 || status == 403) throw ManagerKeyRejected()
        if (status == 422 || status == 429) throw UsageRateLimited()
        if (status != 200) throw IOException()
        return json.decodeFromString<Subscription>(body).data
    }

    fun query(key: String): ZenMuxUsage = client.newCall(request(key)).execute().use {
        decode(it.code, if (it.code == 200) it.body.string() else "")
    }
}

// The account ID includes the backend origin. No plaintext fallback on Keystore failure.
internal class ZenMuxKeyStore(context: Context, private val account: String) {
    private val app = context.applicationContext
    private val prefs by lazy {
        EncryptedSharedPreferences.create(
            app, "nuphos.zenmux",
            MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    suspend fun hasKey() = withContext(Dispatchers.IO) { prefs.contains(account) }

    suspend fun refresh(replacement: String? = null) = withContext(Dispatchers.IO) {
        val key = replacement ?: checkNotNull(prefs.getString(account, null))
        val usage = ZenMuxManagement.query(key)
        if (replacement != null) check(prefs.edit().putString(account, key).commit())
        usage
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        check(prefs.edit().remove(account).commit())
    }
}
