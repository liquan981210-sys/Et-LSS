package io.github.mangi.eta.data.magpie

import io.github.mangi.eta.agent.model.provider.AgentHttpClient
import io.github.mangi.eta.agent.model.provider.ProviderUrls
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.ModelSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.UUID

/** 面板接口调用失败：message 直接展示给用户。 */
class MagpieException(message: String) : Exception(message)

/**
 * 喜鹊面板接口客户端。
 *
 * 认证：面板接口只认网页登录 cookie（网关 Key 当 Bearer 调实测 401），
 * cookie 由调用方提供（WebView 登录后从 CookieManager 读取并持久化）。
 * 全部请求带超时（复用 AgentHttpClient），失败抛 MagpieException。
 */
internal class MagpiePanelClient(
    private val sessionCookie: () -> String?,
) {

    data class QuotasResult(
        val accounts: List<MagpieQuotaAccount>,
        /** true 表示服务端正在向上游读数，需要轮询。 */
        val reading: Boolean,
    )

    private val client = AgentHttpClient.client

    /** 网关 Key 列表：GET /api/caller-keys。 */
    suspend fun getKeys(): List<MagpieKey> {
        val body = get("$API_BASE_URL/caller-keys")
        val keys = JSONObject(body).optJSONArray("keys") ?: return emptyList()
        return (0 until keys.length()).mapNotNull { index ->
            val item = keys.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim()
            if (id.isBlank()) return@mapNotNull null
            MagpieKey(
                id = id,
                name = item.optString("name").trim().ifBlank { id },
                masked = item.optString("masked").trim(),
                accounts = item.optJSONArray("accounts")?.stringList().orEmpty(),
                models = item.optJSONArray("models")?.stringList().orEmpty(),
            )
        }
    }

    /** 取一把 Key 的完整值：POST /api/caller-keys/copy-key，返回字段 secret。只放内存用。 */
    suspend fun copyKey(id: String): String {
        val body = post("$API_BASE_URL/caller-keys/copy-key", JSONObject().put("key", id).toString())
        val secret = JSONObject(body).optString("secret").trim()
        if (secret.isBlank()) throw MagpieException("未能取到 Key")
        return secret
    }

    /** 面板侧的模型与分组：GET /api/caller-keys/models，group=true 的是模型组。 */
    suspend fun getPanelModels(): List<MagpiePanelModel> {
        val body = get("$API_BASE_URL/caller-keys/models")
        val models = JSONObject(body).optJSONArray("models") ?: return emptyList()
        return (0 until models.length()).mapNotNull { index ->
            val item = models.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").trim()
            if (id.isBlank()) return@mapNotNull null
            MagpiePanelModel(
                id = id,
                name = item.optString("name").trim().ifBlank { id },
                group = item.optBoolean("group", false),
            )
        }
    }

    /** 各供应商剩余额度：GET /api/usage/quotas。asked=true 触发服务端重新读数。 */
    suspend fun getQuotas(asked: Boolean): QuotasResult {
        val url = "$API_BASE_URL/usage/quotas" + if (asked) "?asked=1&all=1" else ""
        val response = execute(url, method = "GET")
        checkCode(response.code)
        return QuotasResult(
            accounts = parseQuotas(response.body),
            reading = response.headers["x-magpie-reading"] == "1",
        )
    }

    /**
     * 刷新全部额度：先让服务端重读（?asked=1&all=1），读数进行中时
     * X-Magpie-Reading 为 1，每 1.5 秒轮询一次，最多 20 次（面板同款做法）。
     */
    suspend fun refreshQuotas(): List<MagpieQuotaAccount> {
        var last: QuotasResult? = null
        repeat(MAX_QUOTA_POLLS) {
            val result = getQuotas(asked = true)
            last = result
            if (!result.reading) return result.accounts
            delay(QUOTA_POLL_DELAY_MS)
        }
        return last?.accounts.orEmpty()
    }

    /** 刷新单个账号的额度：POST /api/usage/quotas/refresh?provider=&user=，body {}。 */
    suspend fun refreshSingleQuota(provider: String, user: String?): List<MagpieQuotaAccount> {
        val url = buildString {
            append("$API_BASE_URL/usage/quotas/refresh?provider=")
            append(URLEncoder.encode(provider, "UTF-8"))
            user?.takeIf { it.isNotBlank() }?.let {
                append("&user=")
                append(URLEncoder.encode(it, "UTF-8"))
            }
        }
        return parseQuotas(post(url, "{}"))
    }

    /** 用网关 Key 调网关的 /v1/models 拉模型列表（导入后用的就是它）。 */
    suspend fun fetchGatewayModels(apiKey: String): List<Model> {
        val url = ProviderUrls.openAiModelsUrl(GATEWAY_BASE_URL)
        val response = execute(
            url = url,
            method = "GET",
            extraHeaders = mapOf("Authorization" to "Bearer $apiKey"),
        )
        if (response.code == 401) throw MagpieException("Key 已失效或无权访问（401），请换一把 Key")
        checkCode(response.code)
        val data = JSONObject(response.body).optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val modelId = item.optString("id").trim()
            if (modelId.isBlank()) return@mapNotNull null
            Model(
                id = UUID.randomUUID().toString(),
                modelId = modelId,
                displayName = item.optString("display_name")
                    .ifBlank { item.optString("name") }
                    .ifBlank { modelId },
                ownedBy = item.optString("owned_by").ifBlank { null },
                source = ModelSource.REMOTE,
            )
        }
    }

    private fun parseQuotas(body: String): List<MagpieQuotaAccount> {
        val accounts = JSONArray(body)
        return (0 until accounts.length()).mapNotNull { index ->
            val item = accounts.optJSONObject(index) ?: return@mapNotNull null
            val windows = item.optJSONArray("windows") ?: JSONArray()
            MagpieQuotaAccount(
                provider = item.optString("provider"),
                providerName = item.optString("name"),
                user = item.optString("user"),
                plan = item.optString("plan").ifBlank { null },
                readAt = item.optString("readAt").ifBlank { null },
                windows = (0 until windows.length()).mapNotNull { windowIndex ->
                    val window = windows.optJSONObject(windowIndex) ?: return@mapNotNull null
                    MagpieQuotaWindow(
                        name = window.optString("name"),
                        amount = window.optDoubleOrNull("amount"),
                        limit = window.optDoubleOrNull("limit"),
                        usedPercent = window.optDoubleOrNull("used"),
                        display = window.optString("display").ifBlank { null },
                        unit = window.optString("unit").ifBlank { null },
                        resetsAt = window.optString("resetsAt").ifBlank { null },
                    )
                },
            )
        }
    }

    private suspend fun get(url: String): String {
        val response = execute(url, method = "GET")
        checkCode(response.code)
        return response.body
    }

    private suspend fun post(url: String, json: String): String {
        val response = execute(url, method = "POST", body = json)
        checkCode(response.code)
        return response.body
    }

    private data class RawResponse(val code: Int, val body: String, val headers: Map<String, String>)

    private suspend fun execute(
        url: String,
        method: String,
        body: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): RawResponse = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .apply {
                sessionCookie()?.takeIf { it.isNotBlank() }?.let { header("Cookie", it) }
                extraHeaders.forEach { (name, value) -> header(name, value) }
            }
            .apply {
                when (method) {
                    "POST" -> post((body ?: "{}").toRequestBody("application/json".toMediaType()))
                    else -> get()
                }
            }
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val length = response.body?.contentLength() ?: -1
                if (length > MAX_RESPONSE_BYTES) throw MagpieException("响应过大")
                val text = response.body?.string().orEmpty()
                if (text.length > MAX_RESPONSE_BYTES) throw MagpieException("响应过大")
                RawResponse(
                    code = response.code,
                    body = text,
                    headers = response.headers.toMultimap()
                        .mapKeys { it.key.lowercase() }
                        .mapValues { it.value.firstOrNull().orEmpty() },
                )
            }
        } catch (e: MagpieException) {
            throw e
        } catch (_: IOException) {
            throw MagpieException("网络请求失败，请检查网络后重试")
        }
    }

    private fun checkCode(code: Int) {
        when (code) {
            in 200..299 -> Unit
            401 -> throw MagpieException("登录已过期，请重新登录")
            else -> throw MagpieException("请求失败（HTTP $code）")
        }
    }

    private fun JSONArray.stringList(): List<String> =
        (0 until length()).mapNotNull { optString(it).trim().takeIf { text -> text.isNotBlank() } }

    private fun JSONObject.optDoubleOrNull(key: String): Double? =
        if (has(key) && !isNull(key)) optDouble(key).takeUnless { it.isNaN() } else null

    companion object {
        const val PANEL_BASE_URL = "https://magpie.sdansku.fun"
        const val GATEWAY_BASE_URL = "https://magpie.sdansku.fun/v1"
        const val PROVIDER_ID = "custom-magpie"
        const val PROVIDER_NAME = "喜鹊"
        private const val API_BASE_URL = "$PANEL_BASE_URL/api"
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_QUOTA_POLLS = 20
        private const val QUOTA_POLL_DELAY_MS = 1500L
    }
}
