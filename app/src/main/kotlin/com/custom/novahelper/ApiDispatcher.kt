package com.custom.novahelper

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

enum class LlmBackend(
  val key: String,
  val label: String,
  val defaultModel: String,
  val defaultBaseUrl: String,
) {
  GEMINI(
    key = "gemini",
    label = "Google Gemini",
    defaultModel = "gemini-2.5-flash",
    defaultBaseUrl = "https://generativelanguage.googleapis.com",
  ),
  OPENAI(
    key = "openai",
    label = "OpenAI (GPT-4o)",
    defaultModel = "gpt-4o",
    defaultBaseUrl = "https://api.openai.com",
  ),
  ANTHROPIC(
    key = "anthropic",
    label = "Anthropic (Claude)",
    defaultModel = "claude-sonnet-4-20250514",
    defaultBaseUrl = "https://api.anthropic.com",
  ),
  DEEPSEEK(
    key = "deepseek",
    label = "DeepSeek",
    defaultModel = "deepseek-chat",
    defaultBaseUrl = "https://api.deepseek.com",
  );

  companion object {
    fun fromKey(value: String?): LlmBackend =
      entries.firstOrNull { it.key == value } ?: GEMINI
  }
}

data class AgentCommand(
  val thought: String,
  val action: String,
  val value: String? = null,
  val x: Int? = null,
  val y: Int? = null,
)

class ApiConfigStore(context: Context) {
  private val prefs: SharedPreferences =
    context.applicationContext.getSharedPreferences("nova_helper_prefs", Context.MODE_PRIVATE)

  fun getSelectedBackend(): LlmBackend =
    LlmBackend.fromKey(prefs.getString("selected_backend", LlmBackend.GEMINI.key))

  fun setSelectedBackend(backend: LlmBackend) {
    prefs.edit().putString("selected_backend", backend.key).apply()
  }

  fun getApiKey(backend: LlmBackend): String =
    prefs.getString("api_key_${backend.key}", "").orEmpty().trim()

  fun setApiKey(backend: LlmBackend, apiKey: String) {
    prefs.edit().putString("api_key_${backend.key}", apiKey.trim()).apply()
  }

  fun getModel(backend: LlmBackend): String =
    prefs.getString("model_${backend.key}", backend.defaultModel)
      ?.trim()
      ?.ifEmpty { backend.defaultModel }
      ?: backend.defaultModel

  fun setModel(backend: LlmBackend, model: String) {
    val clean = model.trim().ifEmpty { backend.defaultModel }
    prefs.edit().putString("model_${backend.key}", clean).apply()
  }

  fun isTtsEnabled(): Boolean = prefs.getBoolean("tts_enabled", true)

  fun setTtsEnabled(enabled: Boolean) {
    prefs.edit().putBoolean("tts_enabled", enabled).apply()
  }
}

class ApiDispatcher(
  private val baseUrlOverrides: Map<LlmBackend, String> = emptyMap(),
) {

  suspend fun requestNextAction(
    backend: LlmBackend,
    apiKey: String,
    model: String = backend.defaultModel,
    userGoal: String,
    screenJson: String,
    history: List<String> = emptyList(),
  ): AgentCommand = withContext(Dispatchers.IO) {
    val cleanKey = apiKey.trim()
    require(cleanKey.isNotEmpty()) { "API key for ${backend.label} is empty." }

    val effectiveModel = model.trim().ifEmpty { backend.defaultModel }
    val baseUrl = (baseUrlOverrides[backend] ?: backend.defaultBaseUrl).trimEnd('/')
    val userPrompt = buildUserPrompt(userGoal, screenJson, history)

    val rawBody = when (backend) {
      LlmBackend.GEMINI -> callGemini(baseUrl, cleanKey, effectiveModel, userPrompt)
      LlmBackend.OPENAI -> callOpenAiStyle("$baseUrl/v1/chat/completions", cleanKey, effectiveModel, userPrompt)
      LlmBackend.DEEPSEEK -> callOpenAiStyle("$baseUrl/chat/completions", cleanKey, effectiveModel, userPrompt)
      LlmBackend.ANTHROPIC -> callAnthropic(baseUrl, cleanKey, effectiveModel, userPrompt)
    }

    val modelText = when (backend) {
      LlmBackend.GEMINI -> extractGeminiText(rawBody)
      LlmBackend.OPENAI, LlmBackend.DEEPSEEK -> extractOpenAiText(rawBody)
      LlmBackend.ANTHROPIC -> extractAnthropicText(rawBody)
    }

    parseAgentCommand(modelText)
  }

  private fun callGemini(
    baseUrl: String,
    apiKey: String,
    model: String,
    userPrompt: String,
  ): String {
    val body = JSONObject().apply {
      put(
        "systemInstruction",
        JSONObject().put(
          "parts",
          JSONArray().put(JSONObject().put("text", SYSTEM_PROMPT)),
        ),
      )
      put(
        "contents",
        JSONArray().put(
          JSONObject()
            .put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text", userPrompt))),
        ),
      )
      put(
        "generationConfig",
        JSONObject()
          .put("temperature", 0.1)
          .put("responseMimeType", "application/json"),
      )
    }

    return postJson(
      url = "$baseUrl/v1beta/models/$model:generateContent",
      headers = mapOf("x-goog-api-key" to apiKey),
      payload = body.toString(),
    )
  }

  private fun callOpenAiStyle(
    endpoint: String,
    apiKey: String,
    model: String,
    userPrompt: String,
  ): String {
    val messages = JSONArray()
      .put(JSONObject().put("role", "system").put("content", SYSTEM_PROMPT))
      .put(JSONObject().put("role", "user").put("content", userPrompt))

    val body = JSONObject().apply {
      put("model", model)
      put("temperature", 0.1)
      put("response_format", JSONObject().put("type", "json_object"))
      put("messages", messages)
    }

    return postJson(
      url = endpoint,
      headers = mapOf("Authorization" to "Bearer $apiKey"),
      payload = body.toString(),
    )
  }

  private fun callAnthropic(
    baseUrl: String,
    apiKey: String,
    model: String,
    userPrompt: String,
  ): String {
    val body = JSONObject().apply {
      put("model", model)
      put("max_tokens", 1024)
      put("temperature", 0.1)
      put("system", SYSTEM_PROMPT)
      put(
        "messages",
        JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt)),
      )
    }

    return postJson(
      url = "$baseUrl/v1/messages",
      headers = mapOf(
        "x-api-key" to apiKey,
        "anthropic-version" to "2023-06-01",
      ),
      payload = body.toString(),
    )
  }

  private fun postJson(
    url: String,
    headers: Map<String, String>,
    payload: String,
  ): String {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
      requestMethod = "POST"
      connectTimeout = 20_000
      readTimeout = 45_000
      doOutput = true
      setRequestProperty("Content-Type", "application/json; charset=UTF-8")
      headers.forEach { (k, v) -> setRequestProperty(k, v) }
    }

    try {
      connection.outputStream.use { stream ->
        stream.write(payload.toByteArray(Charsets.UTF_8))
      }

      val status = connection.responseCode
      val stream = if (status in 200..299) connection.inputStream else connection.errorStream
      val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

      if (status !in 200..299) {
        throw IOException("HTTP $status from $url: ${text.take(350)}")
      }
      return text
    } finally {
      connection.disconnect()
    }
  }

  private fun extractGeminiText(raw: String): String {
    val root = JSONObject(raw)
    val parts = root.getJSONArray("candidates")
      .getJSONObject(0)
      .getJSONObject("content")
      .getJSONArray("parts")
    return (0 until parts.length())
      .mapNotNull { idx -> parts.getJSONObject(idx).optString("text", "").takeIf { it.isNotEmpty() } }
      .joinToString("\n")
  }

  private fun extractOpenAiText(raw: String): String {
    val root = JSONObject(raw)
    return root.getJSONArray("choices")
      .getJSONObject(0)
      .getJSONObject("message")
      .getString("content")
  }

  private fun extractAnthropicText(raw: String): String {
    val root = JSONObject(raw)
    val blocks = root.getJSONArray("content")
    return (0 until blocks.length())
      .mapNotNull { idx ->
        val obj = blocks.getJSONObject(idx)
        if (obj.optString("type") == "text") obj.optString("text", "").takeIf { it.isNotEmpty() } else null
      }
      .joinToString("\n")
  }

  internal fun parseAgentCommand(modelText: String): AgentCommand {
    var cleaned = modelText.trim()
    if (cleaned.startsWith("```")) {
      cleaned = cleaned
        .removePrefix("```json")
        .removePrefix("```JSON")
        .removePrefix("```")
        .trim()
      val endIdx = cleaned.lastIndexOf("```")
      if (endIdx >= 0) cleaned = cleaned.substring(0, endIdx).trim()
    }
    val start = cleaned.indexOf('{')
    val end = cleaned.lastIndexOf('}')
    if (start >= 0 && end > start) {
      cleaned = cleaned.substring(start, end + 1)
    }

    val obj = JSONObject(cleaned)
    val action = obj.optString("action").trim()
    require(action.isNotEmpty()) { "LLM JSON missing 'action': $cleaned" }

    val value = if (obj.has("value") && !obj.isNull("value")) obj.optString("value") else null
    val x = if (obj.has("x") && !obj.isNull("x")) obj.optInt("x") else null
    val y = if (obj.has("y") && !obj.isNull("y")) obj.optInt("y") else null

    return AgentCommand(
      thought = obj.optString("thought"),
      action = action,
      value = value,
      x = x,
      y = y,
    )
  }

  private fun buildUserPrompt(
    userGoal: String,
    screenJson: String,
    history: List<String>,
  ): String = buildString {
    appendLine("Goal: $userGoal")
    appendLine("Previous steps:")
    if (history.isEmpty()) {
      appendLine("None")
    } else {
      history.takeLast(6).forEach { appendLine("- $it") }
    }
    appendLine("Current screen JSON:")
    appendLine(screenJson)
  }

  companion object {
    private val SYSTEM_PROMPT = """
      You control an Android phone using NovaScreenService.
      Return ONLY one raw JSON object (no markdown fences) with this schema:
      {"thought":"brief reason","action":"click|clickByText|inputText|scroll|pressBack|pressHome|done|fail","value":"string or null","x":0,"y":0}
      Actions:
      - click: tap coordinates x, y
      - clickByText: tap node matching text/desc in value
      - inputText: enter text from value into focused/editable field
      - scroll: swipe direction in value (up, down, left, right)
      - pressBack: Android back action
      - pressHome: Android home action
      - done: task complete, value holds short spoken summary
      - fail: task blocked, value holds short explanation
    """.trimIndent()
  }
}
