package io.github.mangi.eta.data.magpie

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.magpieDataStore by preferencesDataStore(name = "magpie_panel")

/**
 * 喜鹊面板登录态：只存浏览器登录后得到的 session cookie 字符串。
 * cookie 由 WebView 登录时从 CookieManager 读取；面板登录一次有效 400 天。
 * 这里不存任何网关 Key 明文以外的东西：网关 Key 只在内存里用一次，
 * 导入时直接写进提供商配置，不经过本文件。
 */
internal class MagpieSessionStore(context: Context) {

    private val dataStore = context.applicationContext.magpieDataStore

    suspend fun loadCookie(): String? =
        dataStore.data.map { it[PANEL_COOKIE] }.first()

    suspend fun saveCookie(cookie: String) {
        dataStore.edit { it[PANEL_COOKIE] = cookie }
    }

    suspend fun clearCookie() {
        dataStore.edit { it.remove(PANEL_COOKIE) }
    }

    private companion object {
        val PANEL_COOKIE = stringPreferencesKey("panel_cookie_v1")
    }
}
