package io.github.mangi.eta.ui.screens.magpie

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.mangi.eta.R
import io.github.mangi.eta.data.model.OpenAiEndpointMode
import io.github.mangi.eta.data.magpie.MagpieException
import io.github.mangi.eta.data.magpie.MagpieKey
import io.github.mangi.eta.data.magpie.MagpiePanelClient
import io.github.mangi.eta.data.magpie.MagpiePanelClient.Companion.GATEWAY_BASE_URL
import io.github.mangi.eta.data.magpie.MagpiePanelClient.Companion.PANEL_BASE_URL
import io.github.mangi.eta.data.magpie.MagpiePanelClient.Companion.PROVIDER_ID
import io.github.mangi.eta.data.magpie.MagpiePanelClient.Companion.PROVIDER_NAME
import io.github.mangi.eta.data.magpie.MagpiePanelModel
import io.github.mangi.eta.data.magpie.MagpieQuotaAccount
import io.github.mangi.eta.data.magpie.MagpieSessionStore
import io.github.mangi.eta.data.model.Model
import io.github.mangi.eta.data.model.OpenAiCompatibleProviderSetting
import io.github.mangi.eta.data.model.ProviderSourceTypes
import io.github.mangi.eta.data.repository.ProviderRepository
import io.github.mangi.eta.ui.components.StatusError
import io.github.mangi.eta.ui.components.StatusSuccess
import io.github.mangi.eta.ui.components.StatusWarning
import io.github.mangi.eta.ui.components.ScaffoldPage
import io.github.mangi.eta.ui.components.rememberDraftTextFieldState
import io.github.mangi.eta.ui.navigation.AppRoute
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.ProgressIndicatorDefaults
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 喜鹊导入页：登录喜鹊面板 → 选网关 Key → 看各供应商剩余额度 → 一键导入到 Eta。
 *
 * 注意：网关 Key 的完整值只放内存（keySecret），绝不展示、绝不记日志；
 * 面板登录态只存 session cookie（WebView 登录一次，有效期 400 天）。
 */
@Composable
internal fun MagpieImportScreen(
    onNavigate: (AppRoute) -> Unit,
    onBack: () -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val sessionStore = remember(appContext) { MagpieSessionStore(appContext) }
    var sessionCookie by remember { mutableStateOf<String?>(null) }
    val client = remember { MagpiePanelClient(sessionCookie = { sessionCookie }) }

    var initialized by remember { mutableStateOf(false) }
    var signedIn by remember { mutableStateOf(false) }
    var keys by remember { mutableStateOf<List<MagpieKey>>(emptyList()) }
    var selectedKey by remember { mutableStateOf<MagpieKey?>(null) }
    var keySecret by remember { mutableStateOf<String?>(null) }
    var quotas by remember { mutableStateOf<List<MagpieQuotaAccount>>(emptyList()) }
    var quotasReading by remember { mutableStateOf(false) }
    var panelModels by remember { mutableStateOf<List<MagpiePanelModel>>(emptyList()) }
    var gatewayModels by remember { mutableStateOf<List<Model>>(emptyList()) }
    var modelsLoading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var imported by remember { mutableStateOf(false) }

    fun setStatus(message: String?, isError: Boolean) {
        status = message
        statusIsError = isError
    }

    fun loadAll() {
        scope.launch {
            busy = true
            try {
                keys = client.getKeys()
                signedIn = true
                runCatching { quotas = client.getQuotas(asked = false).accounts }
                    .onFailure { setStatus((it as? MagpieException)?.message, true) }
                runCatching { panelModels = client.getPanelModels() }
            } catch (e: MagpieException) {
                if (e.message?.contains("登录已过期") == true) {
                    signedIn = false
                    sessionCookie = null
                    runCatching { sessionStore.clearCookie() }
                    setStatus(e.message, true)
                } else {
                    setStatus(e.message, true)
                }
            } finally {
                busy = false
                initialized = true
            }
        }
    }

    LaunchedEffect(Unit) {
        sessionCookie = runCatching { sessionStore.loadCookie() }.getOrNull()
        if (!sessionCookie.isNullOrBlank()) {
            loadAll()
        } else {
            initialized = true
        }
    }

    fun refreshQuotas() {
        scope.launch {
            quotasReading = true
            try {
                val freshKeys = client.getKeys()
                keys = freshKeys
                var keyDeleted = false
                selectedKey?.let { current ->
                    if (freshKeys.none { it.id == current.id }) {
                        selectedKey = null
                        keySecret = null
                        gatewayModels = emptyList()
                        keyDeleted = true
                    }
                }
                quotas = client.refreshQuotas()
                if (keyDeleted) {
                    setStatus(
                        appContext.getString(R.string.magpie_import_key_deleted),
                        true,
                    )
                } else {
                    setStatus(null, false)
                }
            } catch (e: MagpieException) {
                if (e.message?.contains("登录已过期") == true) {
                    signedIn = false
                    sessionCookie = null
                    runCatching { sessionStore.clearCookie() }
                }
                setStatus(e.message, true)
            } finally {
                quotasReading = false
            }
        }
    }

    fun selectKey(key: MagpieKey) {
        if (selectedKey == key) return
        selectedKey = key
        keySecret = null
        gatewayModels = emptyList()
        scope.launch {
            modelsLoading = true
            try {
                val secret = client.copyKey(key.id)
                keySecret = secret
                gatewayModels = client.fetchGatewayModels(secret)
                setStatus(null, false)
            } catch (e: MagpieException) {
                setStatus(e.message, true)
            } finally {
                modelsLoading = false
            }
        }
    }

    fun importProvider() {
        val key = selectedKey
        val secret = keySecret
        val models = gatewayModels
        if (key == null || secret.isNullOrBlank() || models.isEmpty()) return
        scope.launch {
            busy = true
            try {
                val setting = OpenAiCompatibleProviderSetting(
                    id = PROVIDER_ID,
                    name = PROVIDER_NAME,
                    baseUrl = GATEWAY_BASE_URL,
                    sourceType = ProviderSourceTypes.CUSTOM,
                    apiKey = secret,
                    models = models,
                    endpointMode = OpenAiEndpointMode.CHAT_COMPLETIONS,
                )
                val existing = ProviderRepository.providerById(PROVIDER_ID)
                if (existing != null) {
                    ProviderRepository.updateProvider(setting.copy(sortOrder = existing.sortOrder))
                    ProviderRepository.replaceModels(PROVIDER_ID, models)
                } else {
                    ProviderRepository.addProvider(setting)
                }
                imported = true
                Toast.makeText(
                    appContext,
                    appContext.getString(R.string.magpie_import_success, models.size),
                    Toast.LENGTH_SHORT,
                ).show()
                onNavigate(AppRoute.ModelProviders)
            } catch (e: Exception) {
                setStatus((e as? MagpieException)?.message ?: e.message, true)
            } finally {
                busy = false
            }
        }
    }

    fun logout() {
        scope.launch {
            runCatching { sessionStore.clearCookie() }
            sessionCookie = null
            signedIn = false
            keys = emptyList()
            selectedKey = null
            keySecret = null
            quotas = emptyList()
            panelModels = emptyList()
            gatewayModels = emptyList()
            setStatus(null, false)
        }
    }

    val codeartsOnly = gatewayModels.isNotEmpty() &&
        gatewayModels.all { it.modelId.startsWith("codearts/", ignoreCase = true) }

    Box(modifier = Modifier.fillMaxSize()) {
        ScaffoldPage(
            title = appContext.getString(R.string.magpie_import_title),
            onBack = onBack,
        ) {
            item(key = "account_title") {
                SmallTitle(text = appContext.getString(R.string.magpie_import_account_title))
            }
            item(key = "account") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    BasicComponent(
                        title = appContext.getString(
                            if (signedIn) R.string.magpie_import_signed_in
                            else R.string.magpie_import_not_signed_in,
                        ),
                        summary = if (signedIn) PANEL_BASE_URL else
                            appContext.getString(R.string.magpie_import_login_hint),
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    if (signedIn) {
                        TextButton(
                            text = appContext.getString(R.string.magpie_import_logout),
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColors(
                                textColor = MiuixTheme.colorScheme.error,
                            ),
                            onClick = ::logout,
                        )
                    } else {
                        TextButton(
                            text = appContext.getString(R.string.magpie_import_login_button),
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { showLogin = true },
                        )
                    }
                }
            }

            if (signedIn && initialized) {
                item(key = "keys_title") {
                    SmallTitle(text = appContext.getString(R.string.magpie_import_keys_title))
                }
                items(keys.size, key = { "key_${keys[it].id}" }) { index ->
                    val key = keys[index]
                    BasicComponent(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        title = key.name,
                        summary = key.masked.ifBlank { key.id },
                        endActions = {
                            Checkbox(
                                state = ToggleableState(selectedKey == key),
                                onClick = { selectKey(key) },
                            )
                        },
                    )
                }

                item(key = "quotas_title") {
                    SmallTitle(text = appContext.getString(R.string.magpie_import_quotas_title))
                }
                item(key = "quotas_refresh") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TextButton(
                            text = appContext.getString(
                                if (quotasReading) R.string.magpie_import_refreshing
                                else R.string.magpie_import_refresh_quotas,
                            ),
                            enabled = !quotasReading && !busy,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = ::refreshQuotas,
                        )
                    }
                }
                items(quotas.size, key = { "quota_${quotas[it].provider}_${quotas[it].user}" }) { index ->
                    val account = quotas[index]
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                        ) {
                            Text(
                                text = buildString {
                                    append(account.providerName.ifBlank { account.provider })
                                    append(" · ")
                                    append(account.user)
                                    account.plan?.let { append("（$it）") }
                                },
                                style = MiuixTheme.textStyles.body2,
                            )
                            account.windows.forEach { window ->
                                Spacer(modifier = Modifier.height(10.dp))
                                QuotaWindowRow(window)
                            }
                        }
                    }
                }

                item(key = "models_title") {
                    SmallTitle(text = appContext.getString(R.string.magpie_import_models_title))
                }
                item(key = "models") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        val groups = panelModels.count { it.group }
                        if (panelModels.isNotEmpty()) {
                            Text(
                                text = appContext.getString(
                                    R.string.magpie_import_panel_models,
                                    panelModels.size,
                                    groups,
                                ),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        when {
                            selectedKey == null -> Text(
                                text = appContext.getString(R.string.magpie_import_select_key_first),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )

                            modelsLoading -> Text(
                                text = appContext.getString(R.string.magpie_import_loading),
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )

                            gatewayModels.isEmpty() -> Text(
                                text = appContext.getString(R.string.magpie_import_no_models),
                                style = MiuixTheme.textStyles.footnote2,
                                color = StatusError,
                            )

                            else -> {
                                Text(
                                    text = appContext.getString(
                                        R.string.magpie_import_gateway_models,
                                        gatewayModels.size,
                                    ),
                                    style = MiuixTheme.textStyles.body2,
                                )
                                Text(
                                    text = gatewayModels.take(5).joinToString("、") { it.modelId },
                                    style = MiuixTheme.textStyles.footnote2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                        if (codeartsOnly) {
                            Text(
                                text = appContext.getString(R.string.magpie_import_codearts_warning),
                                style = MiuixTheme.textStyles.footnote2,
                                color = StatusError,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

                item(key = "actions") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(top = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        TextButton(
                            text = appContext.getString(R.string.magpie_import_import_button),
                            enabled = !busy && !modelsLoading && !imported &&
                                selectedKey != null && !keySecret.isNullOrBlank() &&
                                gatewayModels.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = ::importProvider,
                        )
                        status?.let { message ->
                            Text(
                                text = message,
                                style = MiuixTheme.textStyles.footnote2,
                                color = if (statusIsError) StatusError else StatusSuccess,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        if (showLogin) {
            MagpieLoginOverlay(
                onClose = { showLogin = false },
                onLoggedIn = { cookie ->
                    scope.launch {
                        sessionCookie = cookie
                        runCatching { sessionStore.saveCookie(cookie) }
                        showLogin = false
                        loadAll()
                    }
                },
            )
        }
    }
}

/**
 * 一个额度窗口：有数字时在小字下方画一条剩余比例进度条（绿 ≥50%、琥珀 20%~50%、红 <20%），
 * 没数字时只显示 display 原文；display 和窗口名相同时只显示一次。
 */
@Composable
private fun QuotaWindowRow(window: io.github.mangi.eta.data.magpie.MagpieQuotaWindow) {
    val remaining = window.remaining
    val limit = window.limit
    val resetSuffix = formatResetSuffix(window.resetsAt)
    if (remaining != null && limit != null && limit > 0) {
        val fraction = (remaining / limit).toFloat().coerceIn(0f, 1f)
        val barColor = when {
            fraction >= 0.5f -> StatusSuccess
            fraction >= 0.2f -> StatusWarning
            else -> StatusError
        }
        Text(
            text = "${window.name}：剩余 ${formatAmount(remaining)} / 总量 ${formatAmount(limit)}$resetSuffix",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(modifier = Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = fraction,
            colors = ProgressIndicatorDefaults.progressIndicatorColors(
                foregroundColor = barColor,
                backgroundColor = MiuixTheme.colorScheme.surfaceContainerHigh,
            ),
            height = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        val display = window.display
        val main = when {
            display.isNullOrBlank() -> window.name
            display == window.name -> window.name
            else -> "${window.name}：$display"
        }
        Text(
            text = "$main$resetSuffix",
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** "，重置于 yyyy-MM-dd HH:mm"，解析失败时为空。 */
private fun formatResetSuffix(resetsAt: String?): String {
    return resetsAt?.let { raw ->
        runCatching {
            val instant = Instant.parse(raw)
            val formatted = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.getDefault())
                .withZone(ZoneId.systemDefault())
                .format(instant)
            "，重置于 $formatted"
        }.getOrNull().orEmpty()
    }.orEmpty()
}

private fun formatAmount(value: Double): String {
    if (value == value.toLong().toDouble()) return value.toLong().toString()
    return String.format(Locale.US, "%.2f", value).trimEnd('0').trimEnd('.')
}

/**
 * 面板登录浮层：内嵌 WebView 打开面板登录链接（?k=），登录成功后
 * 从 CookieManager 取 session cookie 交给调用方。Key 只在内存里过一遍，
 * 不展示、不保存、不记日志。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun MagpieLoginOverlay(
    onClose: () -> Unit,
    onLoggedIn: (String) -> Unit,
) {
    val appContext = LocalContext.current.applicationContext
    var linkInput by remember { mutableStateOf("") }
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loginHandled by remember { mutableStateOf(false) }

    fun resolveLoginUrl(): String {
        val input = linkInput.trim()
        if (input.startsWith("http://") || input.startsWith("https://")) return input
        if (input.isNotBlank()) return "$PANEL_BASE_URL/?k=$input"
        return "$PANEL_BASE_URL/"
    }

    DisposableEffect(Unit) {
        onDispose { webView?.destroy() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TextButton(
                text = appContext.getString(R.string.magpie_import_close),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 32.dp, start = 12.dp, end = 12.dp),
                onClick = onClose,
            )
            Text(
                text = appContext.getString(R.string.magpie_import_login_hint),
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
            TextField(
                state = rememberDraftTextFieldState(linkInput) { linkInput = it },
                lineLimits = TextFieldLineLimits.SingleLine,
                label = appContext.getString(R.string.magpie_import_login_link_label),
                useLabelAsPlaceholder = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            )
            TextButton(
                text = appContext.getString(R.string.magpie_import_load_login_link),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary(),
                onClick = { webView?.loadUrl(resolveLoginUrl()) },
            )
            AndroidView(
                factory = { factoryContext ->
                    WebView(factoryContext).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView,
                                request: WebResourceRequest,
                            ): Boolean = false

                            override fun onPageFinished(view: WebView, url: String?) {
                                if (loginHandled) return
                                if (url == null || !url.startsWith(PANEL_BASE_URL)) return
                                val cookie = CookieManager.getInstance()
                                    .getCookie(PANEL_BASE_URL)
                                if (!cookie.isNullOrBlank()) {
                                    loginHandled = true
                                    onLoggedIn(cookie)
                                }
                            }
                        }
                        webView = this
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            )
        }
    }

    LaunchedEffect(webView) {
        webView?.loadUrl("$PANEL_BASE_URL/")
    }
}
