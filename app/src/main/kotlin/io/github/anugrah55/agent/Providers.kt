package io.github.anugrah55.agent

import org.json.JSONArray
import org.json.JSONObject

/** Published limits. Null means the provider does not publish one. */
data class Limits(val perMinute: Int? = null, val perDay: Int? = null, val tokensPerMinute: Int? = null, val tokensPerDay: Int? = null)

data class Model(
    val id: String,
    val vision: Boolean = false,
    /** Preferred when a run gets stuck. */
    val careful: Boolean = false,
    /** `none`, `low` and so on, sent as `reasoning_effort`. Empty leaves it out. */
    val effort: String = "",
    val limits: Limits = Limits(),
)

data class Provider(
    val id: String,
    val name: String,
    val url: String,
    val models: List<Model>,
    val key: String = "",
    val enabled: Boolean = true,
    /** Limits shared by all models of the account. */
    val limits: Limits = Limits(),
) {
    val usable get() = enabled && key.isNotBlank() && models.isNotEmpty()
}

/** Facts checked on the providers' own pages on 22 December 2026. Free plans change often. */
object Catalog {
    private val groqFree = Limits(perMinute = 10, perDay = 100, tokensPerMinute = 8_000, tokensPerDay = 200_000)

    val groq = Provider(
        id = "groq", name = "Groq", url = "https://api.groq.com/openai/v1",
        models = listOf(
            Model("qwen/qwen3.8-27b", vision = true, effort = "none", limits = groqFree),
            Model("openai/gpt-oss-120b", careful = true, effort = "low", limits = groqFree),
            Model("openai/gpt-oss-20b", effort = "low", limits = groqFree),
        ),
    )
    val openRouter = Provider(
        id = "openrouter", name = "OpenRouter", url = "https://openrouter.ai/api/v1",
        models = listOf(
            Model("google/gemma-4-31b-it:free", vision = true),
            Model("z-ai/glm-5.3:free", careful = true),
            Model("nvidia/nemotron-3.5-super-vl:free", vision = true),
        ),
        limits = Limits(perMinute = 20, perDay = 50),
    )
    val gemini = Provider(
        id = "gemini", name = "Gemini", url = "https://generativelanguage.googleapis.com/v1beta/openai",
        models = listOf(Model("gemini-3.5-flash-lite", vision = true, effort = "none")),
        enabled = false,
    )
    val builtIn = listOf(groq, openRouter, gemini)

    data class Info(val keyPage: String, val privacy: String, val limits: String)

    val info = mapOf(
        "groq" to Info(
            "https://console.groq.com/keys",
            "Groq says it does not keep your requests by default. It may log some for up to 30 days to fix faults or look into abuse. You can turn that off in its Data Controls.",
            "Free plan, for each model: 10 requests a minute, 100 a day, 8,000 tokens a minute.",
        ),
        "openrouter" to Info(
            "https://openrouter.ai/settings/keys",
            "OpenRouter passes your request to another company. Eevee asks it to use only hosts that do not collect data. If no free host qualifies, the request fails instead.",
            "Free models: 20 requests a minute and 50 a day in total.",
        ),
        "gemini" to Info(
            "https://aistudio.google.com/api-keys",
            "On the free plan, Google uses what you send to improve its products, and people may read it. Google says not to send personal information. Its terms do not allow free use in apps offered in the EEA, UK or Switzerland. Keep this off unless you accept all of that.",
            "Google does not publish the free limits. Yours are shown in AI Studio.",
        ),
    )

    /** Saved choices laid over the built-in list, so new defaults reach existing users. */
    fun merge(saved: String): List<Provider> {
        val rows = runCatching { JSONArray(saved) }.getOrNull() ?: return builtIn
        val byId = (0 until rows.length()).map(rows::getJSONObject).associateBy { it.getString("id") }
        val known = builtIn.map { p -> byId[p.id]?.let { p.copy(key = it.optString("key"), enabled = it.optBoolean("enabled", p.enabled)) } ?: p }
        val custom = byId.values.filter { it.has("url") }.map {
            Provider(
                id = it.getString("id"), name = it.optString("name", "Custom"), url = it.getString("url").trimEnd('/'),
                models = listOf(Model(it.optString("model"), vision = it.optBoolean("vision"))),
                key = it.optString("key"), enabled = it.optBoolean("enabled", true),
            )
        }
        return known + custom
    }

    fun save(providers: List<Provider>): String = JSONArray().apply {
        providers.forEach { p ->
            put(
                JSONObject().put("id", p.id).put("key", p.key).put("enabled", p.enabled).apply {
                    if (builtIn.none { it.id == p.id }) {
                        put("name", p.name).put("url", p.url).put("model", p.models.first().id).put("vision", p.models.first().vision)
                    }
                },
            )
        }
    }.toString()
}
