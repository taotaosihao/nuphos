package ai.nuphos.android.data

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ZenMuxModelsTest {
    @Test fun catalogIsPublicAndFiltersNonChatAndInvalidRows() {
        val request = ZenMuxModels.request()
        assertEquals("https://zenmux.dev/api/v1/models", request.url.toString())
        assertNull(request.header("Authorization"))
        val list = ZenMuxModels.parse("""
            {"data":[
             {"id":"a/flash","display_name":"Fast Model","owned_by":"Vendor","input_modalities":["text","image"],"output_modalities":["text"]},
             {"id":"a/flash"},{"id":"a/img","output_modalities":["image"]},
             {"id":"a/audio","input_modalities":["audio"]},{"id":"a/vectors","output_modalities":["embeddings"]},
             {"id":"other/pro:fast"},{"id":"bad,id"},null,{}]}
        """.trimIndent())
        assertEquals(listOf("a/flash", "other/pro:fast"), list.map { it.id })
        assertTrue(list.first().matches("VENdor fast"))
        assertTrue(list.first().matches("a/FL"))
        assertFalse(list.first().matches("other"))
        assertEquals("other/pro:fast", list.last().label)
    }

    @Test fun providerStepCannotFillAnApiKeyField() {
        val step = RuntimeLoginStep("input", message = "ZenMux model IDs (comma-separated)")
        assertTrue(step.isZenMuxModelInput())
        assertFalse(step.copy(secret = true).isZenMuxModelInput())
        assertFalse(step.copy(message = "ZenMux API key").isZenMuxModelInput())
    }

    @Test fun respectsBothDshAndSignInLimits() {
        assertTrue(ZenMuxModels.valid((1..32).map { "test/$it" }))
        assertFalse(ZenMuxModels.valid((1..33).map { "test/$it" }))
        assertFalse(ZenMuxModels.valid((1..32).map { "a".repeat(150) + it }))
        assertFalse(ZenMuxModels.valid(listOf("one,two")))
        assertFalse(ZenMuxModels.valid(emptyList()))
    }

    @Test fun customIdsPreserveCaseAndRoutingAndMergeWithoutChangingTheDefault() {
        val first = listOf("public/model")
        val merged = ZenMuxModels.addCustom(first, "  org/Private-V2:fast,public/model, team/abc_1.5 ")
        assertEquals(listOf("public/model", "org/Private-V2:fast", "team/abc_1.5"), merged)
        assertNull(ZenMuxModels.addCustom(first, "public/model"))
        assertNull(ZenMuxModels.addCustom(first, "bad id"))
        assertNull(ZenMuxModels.addCustom(first, ""))
        assertNull(ZenMuxModels.addCustom(first, "a".repeat(161)))
        assertNull(ZenMuxModels.addCustom((1..32).map { "x/$it" }, "extra"))
    }

    @Test fun draftAndActiveProfileAreIndependentAndStaleEditsFail() {
        val dir = Files.createTempDirectory("zenmux-models").toFile()
        try {
            val store = ZenMuxSelection(dir)
            val before = store.read()
            val file = File(dir, "dsh/.dsh/profiles/acp/cordis.patch.yml")
            file.parentFile!!.mkdirs()
            file.writeText("- id: acp")
            store.save(listOf("demo/one"), before)
            assertEquals("- id: acp", file.readText())
            val draft = store.read()
            assertFalse(draft.active)
            assertEquals(listOf("demo/one"), draft.ids)
            file.writeText("""
                [{"id":"otel","disabled":true},
                 {"insert":[{"id":"llm-service-lite","config":{"providers":{"zenmux":{
                    "apiKeyEnv":"ZENMUX_API_KEY","baseURL":"https://zenmux.dev/api/v1",
                    "models":[{"id":"demo/a","contextWindow":65536},{"id":"demo/b","contextWindow":4096}]
                 }}}}]},
                 {"id":"acp","config":{"provider":"zenmux","model":"demo/a"}}]
            """.trimIndent())
            val current = store.read()
            assertTrue(current.active)
            assertThrows(IllegalStateException::class.java) { store.save(draft.ids, draft) }
            store.save(listOf("demo/b", "demo/c"), current)
            assertEquals(listOf("demo/b","demo/c"), store.read().ids)
            val updated = Json.parseToJsonElement(file.readText()).jsonArray
            assertEquals(JsonPrimitive("demo/b"), updated.last().jsonObject["config"]!!.jsonObject["model"])
            assertTrue(file.readText().contains("ZENMUX_API_KEY"))
            assertTrue(file.readText().contains("4096"))
            assertTrue(file.readText().contains("65536"))
            assertFalse(file.readText().contains("demo/a"))
            val flash = "deepseek/deepseek-v4.1-flash:deepseek"
            store.save(listOf(flash, "other/model"), store.read())
            val provider = Json.parseToJsonElement(file.readText()).jsonArray[1].jsonObject
                .getValue("insert").jsonArray.first().jsonObject.getValue("config").jsonObject
                .getValue("providers").jsonObject.getValue("zenmux").jsonObject
            val modes = provider.getValue("models").jsonArray.map { model ->
                model.jsonObject.getValue("capabilities").jsonObject.getValue("modalities")
                    .jsonArray.map { it.jsonPrimitive.content }
            }
            assertEquals(listOf(listOf("text", "image"), listOf("text")), modes)
        } finally {
            dir.deleteRecursively()
        }
    }
}
