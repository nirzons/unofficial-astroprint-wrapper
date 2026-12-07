package io.github.unofficial.cloud3dwrapper

import android.content.Context
import android.webkit.WebView
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * Loads and injects the wrapper's mobile viewport, Dark/Light theme CSS, and SPA DOM
 * layout enhancer script from app assets. Prefers Chromium's DocumentStartJavaScript API
 * (returning a removable [ScriptHandler] so live theme switches persist across navigations)
 * with a lightweight, self-healing reapply trigger and fallback injection.
 */
object MobileEnhancer {

    private const val CSS_ASSET_PATH = "mobile_override.css"
    private const val JS_ASSET_PATH = "mobile_enhancer.js"
    private const val CSS_PLACEHOLDER = "__ASTRO_MOBILE_CSS__"
    private const val THEME_PLACEHOLDER = "__ASTRO_MOBILE_THEME__"

    val ALLOWED_DOCUMENT_START_ORIGINS: Set<String> = setOf(
        "https://astroprint.com",
        "https://*.astroprint.com"
    )

    @Volatile
    private var cachedDarkScript: String? = null

    @Volatile
    private var cachedLightScript: String? = null

    private fun getOrBuildScript(context: Context, isDark: Boolean): String {
        val existing = if (isDark) cachedDarkScript else cachedLightScript
        if (existing != null) return existing

        return synchronized(this) {
            val rechecked = if (isDark) cachedDarkScript else cachedLightScript
            if (rechecked != null) return rechecked

            val appContext = context.applicationContext
            val cssText = appContext.assets.open(CSS_ASSET_PATH).bufferedReader().use { it.readText() }
            val jsTemplate = appContext.assets.open(JS_ASSET_PATH).bufferedReader().use { it.readText() }
            val themeToken = if (isDark) "dark" else "light"
            val compiled = jsTemplate
                .replace(CSS_PLACEHOLDER, JSONObject.quote(cssText))
                .replace(THEME_PLACEHOLDER, JSONObject.quote(themeToken))

            if (isDark) {
                cachedDarkScript = compiled
            } else {
                cachedLightScript = compiled
            }
            compiled
        }
    }

    /**
     * Installs the enhancer via Chromium's DocumentStartJavaScript API when
     * supported so viewport, theme, and chrome-hiding CSS apply before first paint.
     * Caller should retain the returned [ScriptHandler] and call remove() before
     * re-registering on theme switch or tearing down the WebView.
     */
    fun installDocumentStartScript(
        context: Context,
        webView: WebView,
        isDark: Boolean
    ): ScriptHandler? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            return null
        }
        return try {
            WebViewCompat.addDocumentStartJavaScript(
                webView,
                getOrBuildScript(context, isDark),
                ALLOWED_DOCUMENT_START_ORIGINS
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Immediately updates the live page's Dark/Light Cockpit theme without reloading.
     */
    fun applyThemeLive(webView: WebView, isDark: Boolean) {
        if (!WebViewNavigation.isAstroPrintHttpsUrl(webView.url)) return
        val theme = if (isDark) "dark" else "light"
        webView.evaluateJavascript(
            "if(typeof window.__astroSetTheme==='function'){window.__astroSetTheme('$theme');}",
            null
        )
    }

    /**
     * Lightweight, self-healing reapply trigger for pages where DocumentStartScript
     * is installed. Validates live [WebView.getUrl] in the callback before falling back.
     */
    fun triggerReapply(context: Context, webView: WebView, url: String?, isDark: Boolean) {
        if (!WebViewNavigation.isAstroPrintHttpsUrl(url)) {
            return
        }
        val theme = if (isDark) "dark" else "light"
        val reapplyCall =
            "(function(){if(typeof window.__astroMobileApply==='function'){window.__astroMobileApply('$theme');return true;}return false;})();"
        webView.evaluateJavascript(reapplyCall) { result ->
            if (result != "true") {
                val liveUrl = webView.url
                if (WebViewNavigation.isAstroPrintHttpsUrl(liveUrl)) {
                    injectMobileOverrides(context, webView, liveUrl, isDark)
                }
            }
        }
    }

    /**
     * Full injection fallback for WebView builds without DocumentStartScript support.
     */
    fun injectMobileOverrides(context: Context, webView: WebView, url: String?, isDark: Boolean) {
        if (!WebViewNavigation.isAstroPrintHttpsUrl(url)) {
            return
        }
        webView.evaluateJavascript(getOrBuildScript(context, isDark), null)
    }

    /**
     * Invokes AstroPrint's upload trigger on the Design Library page.
     */
    fun triggerUpload(webView: WebView, onResult: (Boolean) -> Unit) {
        webView.evaluateJavascript(
            "(function(){return typeof window.__astroTriggerUpload==='function' && window.__astroTriggerUpload();})();"
        ) { result ->
            onResult(result == "true")
        }
    }

    /**
     * Smoothly scrolls the active page back to the top (used when re-tapping an active tab).
     */
    fun scrollToTop(webView: WebView) {
        webView.evaluateJavascript("window.scrollTo({top:0,behavior:'smooth'});", null)
    }
}
