package ai.nuphos.android.data

import ai.nuphos.android.phone.PhoneRuntimeBundle
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Request
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

internal fun RuntimeLoginStep.isZenMuxModelInput() =
    kind == "input" && !secret && message == "ZenMux model IDs (comma-separated)"

internal data class ZenMuxModel(val id: String, val label: String, val vendor: String) {
    fun matches(query: String): Boolean = query.trim().split(' ').all { word ->
        id.contains(word, true) || label.contains(word, true) || vendor.contains(word, true)
    }
}

internal object ZenMuxModels {
    const val MAX = 32
    private val idPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9._:/-]{0,159}")
    fun valid(ids: List<String>) = ids.size in 1..MAX && ids.all(idPattern::matches) &&
        ids.joinToString(",").length <= 4096

    fun ids(value: String) = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    fun addCustom(selected: List<String>, raw: String): List<String>? {
        val extra = ids(raw)
        val merged = (selected + extra).distinct()
        return merged.takeIf { it.size > selected.size && valid(it) }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.supportsText(key: String) = get(key)?.let { modes ->
        (modes as? JsonArray)?.contains(JsonPrimitive("text")) == true
    } ?: true

    fun parse(body: String): List<ZenMuxModel> =
        Json.parseToJsonElement(body).jsonObject.getValue("data").jsonArray.mapNotNull { item ->
            val row = item as? JsonObject ?: return@mapNotNull null
            val id = row.text("id")?.takeIf(idPattern::matches) ?: return@mapNotNull null
            if (!row.supportsText("input_modalities") || !row.supportsText("output_modalities")) return@mapNotNull null
            val name = row.text("display_name") ?: row.text("name")
            ZenMuxModel(id, name?.takeIf(String::isNotBlank) ?: id, row.text("owned_by") ?: id.substringBefore('/'))
        }.distinctBy { it.id }

    fun request() = Request.Builder().url("https://zenmux.dev/api/v1/models").build()

    suspend fun fetch() = withContext(Dispatchers.IO) {
        ZenMuxManagement.client.newCall(request()).execute().use {
            if (it.code == 422 || it.code == 429) throw UsageRateLimited()
            check(it.isSuccessful)
            parse(it.body.string())
        }
    }
}

// The DSH sign-in helper writes a JSON array (also valid YAML). Only edit its
// own ZenMux provider, leaving other profiles and credentials untouched.
internal class ZenMuxSelection(private val home: File) {
    constructor(context: Context, account: String) : this(PhoneRuntimeBundle.accountDirectory(context, account))

    private val profile = File(home, "dsh/.dsh/profiles/acp/cordis.patch.yml")
    private val draft = File(home, "zenmux-models.txt")
    private fun profileText() = if (profile.isFile) profile.readText() else ""
    private fun rows(text: String) = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrNull()

    private fun JsonObject.provider(): JsonObject? {
        if (this["id"] != JsonPrimitive("llm-service-lite")) return null
        val route = get("config")?.jsonObject?.get("providers")?.jsonObject?.get("zenmux")?.jsonObject
        return route?.takeIf { it["apiKeyEnv"] == JsonPrimitive("ZENMUX_API_KEY") }
    }

    private fun JsonArray.models() = flatMap { it.jsonObject["insert"]?.jsonArray.orEmpty() }
        .firstNotNullOfOrNull { it.jsonObject.provider()?.get("models")?.jsonArray }

    data class Current(val ids: List<String>, val active: Boolean)

    fun read(): Current {
        val models = rows(profileText())?.models()
        if (models != null) return Current(models.map { it.jsonObject.getValue("id").jsonPrimitive.content }, true)
        return Current(if (draft.isFile) ZenMuxModels.ids(draft.readText()) else emptyList(), false)
    }

    private fun JsonObject.with(field: String, value: JsonElement) = JsonObject(this + (field to value))

    fun save(ids: List<String>, expected: Current) {
        require(ZenMuxModels.valid(ids))
        val before = profileText()
        check(read() == expected)
        if (!expected.active) {
            replace(draft, ids.joinToString(","))
            return
        }
        val rows = checkNotNull(rows(before))
        val models = checkNotNull(rows.models()).associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject }
        val template = models.values.first()
        val selected = JsonArray(ids.map { id ->
            models[id] ?: run {
                val modes = if (id.matches(Regex("""(?i)(deepseek/)?deepseek-v4(\.1)?-flash(:.*)?""")))
                    listOf("text", "image") else listOf("text")
                val capabilities = (template["capabilities"] as? JsonObject) ?: JsonObject(emptyMap())
                template.with("id", JsonPrimitive(id)).with("capabilities",
                    capabilities.with("modalities", JsonArray(modes.map { JsonPrimitive(it) })))
            }
        })
        val updated = JsonArray(rows.map { element ->
            val row = element.jsonObject
            val config = row["config"] as? JsonObject
            if (row["id"] == JsonPrimitive("acp") && config?.get("provider") == JsonPrimitive("zenmux")) {
                row.with("config", config.with("model", JsonPrimitive(ids.first())))
            } else if (row["insert"] is JsonArray) {
                row.with("insert", JsonArray(row.getValue("insert").jsonArray.map { entry ->
                    val plugin = entry.jsonObject
                    val provider = plugin.provider()
                    if (provider == null) entry else {
                        val settings = plugin.getValue("config").jsonObject
                        val providers = settings.getValue("providers").jsonObject
                        plugin.with("config", settings.with("providers", providers.with("zenmux", provider.with("models", selected))))
                    }
                }))
            } else row
        })
        check(profileText() == before)
        replace(profile, updated.toString())
    }

    private fun replace(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File.createTempFile("models", ".tmp", file.parentFile)
        try {
            tmp.writeText(text)
            Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
    }
}
