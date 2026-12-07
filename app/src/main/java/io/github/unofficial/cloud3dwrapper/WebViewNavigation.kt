package io.github.unofficial.cloud3dwrapper

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.webkit.WebChromeClient

/**
 * Pure navigation, spoof-resistant URL parsing, host/path route classification,
 * and file-chooser helpers extracted from [MainActivity] for reliable JVM testing
 * and unified host/path checks across Kotlin callers.
 */
object WebViewNavigation {

    const val LIBRARY_URL = "https://cloud.astroprint.com/files"
    const val MONITOR_URL = "https://cloud.astroprint.com/connected"
    const val HISTORY_URL = "https://cloud.astroprint.com/printhistory"
    const val PRINTER_PROFILES_URL = "https://cloud.astroprint.com/printers"
    const val BUILD_PLATE_URL = "https://cloud.astroprint.com/buildplate"
    const val SETTINGS_URL = "https://cloud.astroprint.com/settings"
    const val ASTROCENTER_URL = "https://cloud.astroprint.com/"
    const val ACCOUNT_URL = "https://cloud.astroprint.com/account"
    const val LOGOUT_URL = "https://cloud.astroprint.com/account/logout"

    enum class AppTab {
        LIBRARY,
        MONITOR,
        HISTORY,
        MORE
    }

    sealed class NavigationAction {
        data object LoadInWebView : NavigationAction()
        data class UpgradeToHttps(val httpsUrl: String) : NavigationAction()
        data class OpenExternal(val url: String) : NavigationAction()
        data object Block : NavigationAction()
    }

    data class FileChooserMimeConfig(
        val primaryMimeType: String,
        val extraMimeTypes: Array<String>? = null
    )

    data class ParsedUrl(
        val scheme: String,
        val host: String?,
        val path: String,
        val normalizedUrl: String
    )

    private val SAFE_EXTERNAL_SCHEMES = setOf("mailto", "tel")
    private val SCHEME_PREFIX_REGEX = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):(.*)$")
    private val HTTP_PREFIX_REGEX = Regex("^http://", RegexOption.IGNORE_CASE)

    // Matches accounts.google.com and regional ccTLD variants like accounts.google.co.uk
    private val REGIONAL_GOOGLE_ACCOUNTS_REGEX =
        Regex("^accounts\\.google\\.[a-z]{2,3}(\\.[a-z]{2})?$")

    private val AUTH_PATH_PREFIXES = listOf(
        "/login",
        "/account/login",
        "/account/forgot",
        "/account/reset",
        "/account/register",
        "/account/signup",
        "/signup",
        "/register",
        "/auth",
        "/oauth"
    )

    private val ASTROPRINT_OAUTH_POPUP_SEGMENTS = listOf(
        "/auth",
        "/oauth",
        "/login",
        "/account/login",
        "/google",
        "/social",
        "/sso",
        "/callback"
    )

    private fun isValidHostLabelStructure(normalized: String): Boolean {
        if (normalized.isEmpty()) return false
        if (normalized.startsWith(".") || normalized.endsWith(".") || normalized.contains("..")) {
            return false
        }
        return true
    }

    fun isAstroPrintHost(host: String): Boolean {
        val normalized = host.lowercase()
        if (!isValidHostLabelStructure(normalized)) return false
        return normalized == "astroprint.com" || normalized.endsWith(".astroprint.com")
    }

    fun isOAuthHost(host: String): Boolean {
        val normalized = host.lowercase()
        if (!isValidHostLabelStructure(normalized)) return false
        return normalized == "accounts.google.com" ||
            normalized.endsWith(".accounts.google.com") ||
            REGIONAL_GOOGLE_ACCOUNTS_REGEX.matches(normalized) ||
            normalized == "accounts.youtube.com" ||
            normalized == "consent.google.com" ||
            normalized == "gds.google.com" ||
            normalized == "myaccount.google.com"
    }

    fun isAstroPrintHttpsUrl(rawUrl: String?): Boolean {
        val parsed = parseUrlParts(rawUrl) ?: return false
        return parsed.scheme == "https" && parsed.host != null && isAstroPrintHost(parsed.host)
    }

    fun isAllowedInAppHost(host: String): Boolean {
        return isAstroPrintHost(host) || isOAuthHost(host)
    }

    /**
     * Returns true when [rawUrl] belongs to an unauthenticated login/signup/OAuth flow
     * where native shell chrome (top bar, bottom nav, FAB) should stay hidden.
     */
    fun isAuthRoute(rawUrl: String?): Boolean {
        val parsed = parseUrlParts(rawUrl) ?: return false
        val host = parsed.host ?: return false
        if (isOAuthHost(host)) return true
        if (!isAstroPrintHost(host)) return false

        val path = parsed.path
        return AUTH_PATH_PREFIXES.any { prefix ->
            path == prefix || path.startsWith("$prefix/")
        }
    }

    /**
     * Returns true when a popup URL should remain inside the OAuth popup dialog
     * (preserving window.opener for Google OAuth redirects and callbacks).
     */
    fun isAuthPopupUrl(rawUrl: String?): Boolean {
        val parsed = parseUrlParts(rawUrl) ?: return false
        val host = parsed.host ?: return false
        if (isOAuthHost(host)) return true
        if (!isAstroPrintHost(host)) return false

        val path = parsed.path
        return ASTROPRINT_OAUTH_POPUP_SEGMENTS.any { seg ->
            path == seg || path.startsWith("$seg/") || path.contains("$seg/") || path.endsWith(seg)
        }
    }

    /**
     * Maps a logged-in AstroPrint URL strictly by normalized pathname to its native tab.
     */
    fun routeTabForUrl(rawUrl: String?): AppTab {
        val parsed = parseUrlParts(rawUrl) ?: return AppTab.MORE
        val host = parsed.host ?: return AppTab.MORE
        if (!isAstroPrintHost(host)) return AppTab.MORE

        val path = parsed.path
        return when {
            path == "/files" || path.startsWith("/files/") -> AppTab.LIBRARY
            path == "/connected" || path.startsWith("/connected/") -> AppTab.MONITOR
            path == "/printhistory" || path.startsWith("/printhistory/") -> AppTab.HISTORY
            else -> AppTab.MORE
        }
    }

    /**
     * Returns true if [rawUrl] is currently at the root screen for [tab]
     * (used by OnItemReselectedListener to decide between scrolling to top vs. navigating).
     */
    fun isTabRootUrl(rawUrl: String?, tab: AppTab): Boolean {
        val parsed = parseUrlParts(rawUrl) ?: return false
        val host = parsed.host ?: return false
        if (!isAstroPrintHost(host)) return false
        val path = parsed.path.trimEnd('/').ifEmpty { "/" }
        val hashIndex = parsed.normalizedUrl.indexOf('#')
        val hasNonEmptyHash = hashIndex != -1 && parsed.normalizedUrl.substring(hashIndex + 1).isNotEmpty()
        return when (tab) {
            AppTab.LIBRARY -> path == "/files"
            AppTab.MONITOR -> path == "/connected" && !hasNonEmptyHash
            AppTab.HISTORY -> path == "/printhistory"
            AppTab.MORE -> false
        }
    }

    /**
     * Returns the display title for the native Top App Bar based on [rawUrl].
     */
    fun titleForUrl(rawUrl: String?): String {
        val parsed = parseUrlParts(rawUrl) ?: return "AstroPrint"
        val host = parsed.host ?: return "AstroPrint"
        if (!isAstroPrintHost(host)) return "AstroPrint"
        val path = parsed.path
        return when {
            path == "/files" || path.startsWith("/files/") -> "Design Library"
            path == "/connected" || path.startsWith("/connected/") -> "Monitor"
            path == "/printhistory" || path.startsWith("/printhistory/") -> "Print History"
            path == "/printers" || path.startsWith("/printers/") -> "Printer Profiles"
            path == "/buildplate" || path.startsWith("/buildplate/") -> "Build Plate"
            path == "/settings" || path.startsWith("/settings/") -> "Settings"
            path == "/account" || path.startsWith("/account/") -> "Account"
            path == "/" || path.isEmpty() -> "AstroCenter"
            path.contains("capture") -> "Print Captures"
            else -> "AstroPrint"
        }
    }

    /**
     * Lenient, spoof-resistant pure-JVM URL parser that tolerates real-world
     * unescaped query/path characters (spaces, brackets, braces, non-ASCII) while
     * strictly validating scheme, authority, userinfo, port, and rejecting backslashes
     * or control characters in the authority.
     */
    fun parseUrlParts(rawUrl: String?): ParsedUrl? {
        if (rawUrl == null) return null

        for (ch in rawUrl) {
            if (ch.code <= 0x1F || ch.code == 0x7F) {
                return null
            }
        }

        val trimmed = rawUrl.trim { it == ' ' }
        if (trimmed.isEmpty()) return null

        val match = SCHEME_PREFIX_REGEX.matchEntire(trimmed) ?: return null
        val scheme = match.groupValues[1].lowercase()
        val rest = match.groupValues[2]

        if (scheme in SAFE_EXTERNAL_SCHEMES) {
            return if (rest.trim().isNotEmpty()) {
                ParsedUrl(scheme = scheme, host = null, path = "", normalizedUrl = trimmed)
            } else {
                null
            }
        }

        if (scheme == "about") {
            return ParsedUrl(scheme = scheme, host = null, path = "", normalizedUrl = trimmed.lowercase())
        }

        if (scheme != "http" && scheme != "https") {
            return ParsedUrl(scheme = scheme, host = null, path = "", normalizedUrl = trimmed)
        }

        if (!rest.startsWith("//")) return null
        val afterSlashes = rest.substring(2)

        // Extract raw authority up to the first '/', '?', or '#'
        var authorityEnd = afterSlashes.length
        for (i in afterSlashes.indices) {
            val c = afterSlashes[i]
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i
                break
            }
        }
        val rawAuthority = afterSlashes.substring(0, authorityEnd)
        if (rawAuthority.isEmpty()) return null

        // Reject backslashes in authority to prevent host-spoofing differentials
        if (rawAuthority.indexOf('\\') != -1) return null

        // Strip userinfo using lastIndexOf('@') BEFORE stripping :port
        val atIndex = rawAuthority.lastIndexOf('@')
        val hostPort = if (atIndex != -1) {
            rawAuthority.substring(atIndex + 1)
        } else {
            rawAuthority
        }
        if (hostPort.isEmpty()) return null

        val host = extractAndValidateHost(hostPort) ?: return null

        // Extract normalized pathname (before '?' and '#')
        val remainder = afterSlashes.substring(authorityEnd)
        val rawPath = if (remainder.startsWith("/")) {
            var pathEnd = remainder.length
            for (i in remainder.indices) {
                val c = remainder[i]
                if (c == '?' || c == '#') {
                    pathEnd = i
                    break
                }
            }
            remainder.substring(0, pathEnd)
        } else {
            "/"
        }
        val normalizedPath = rawPath.lowercase().ifEmpty { "/" }

        return ParsedUrl(
            scheme = scheme,
            host = host.lowercase(),
            path = normalizedPath,
            normalizedUrl = trimmed
        )
    }

    private fun extractAndValidateHost(hostPort: String): String? {
        val host: String
        val portStr: String?

        if (hostPort.startsWith("[")) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            host = hostPort.substring(0, closeBracket + 1)
            val remainder = hostPort.substring(closeBracket + 1)
            portStr = when {
                remainder.isEmpty() -> null
                remainder.startsWith(":") -> remainder.substring(1)
                else -> return null
            }
        } else {
            val colonIdx = hostPort.lastIndexOf(':')
            if (colonIdx != -1) {
                host = hostPort.substring(0, colonIdx)
                portStr = hostPort.substring(colonIdx + 1)
            } else {
                host = hostPort
                portStr = null
            }
            if (host.indexOf(':') != -1) return null
        }

        if (portStr != null) {
            if (portStr.isEmpty() || !portStr.all { it.isDigit() }) return null
            val port = portStr.toIntOrNull() ?: return null
            if (port !in 0..65535) return null
        }

        if (host.isEmpty()) return null
        if (!host.startsWith("[") && !isValidHostLabelStructure(host)) return null
        for (ch in host) {
            if (ch == ' ' || ch == '%' || ch == '\\' || ch.code <= 0x1F || ch.code == 0x7F) {
                return null
            }
        }
        return host
    }

    /**
     * Upgrades an HTTP URL to HTTPS and strips an explicit default HTTP port (:80)
     * from the authority so TLS handshakes are not attempted against port 80.
     */
    fun upgradeHttpUrlToHttps(rawUrl: String): String {
        val replaced = rawUrl.replaceFirst(HTTP_PREFIX_REGEX, "https://")
        if (!replaced.startsWith("https://")) return replaced
        val afterSlashes = replaced.substring("https://".length)
        var authorityEnd = afterSlashes.length
        for (i in afterSlashes.indices) {
            val c = afterSlashes[i]
            if (c == '/' || c == '?' || c == '#') {
                authorityEnd = i
                break
            }
        }
        val authority = afterSlashes.substring(0, authorityEnd)
        val remainder = afterSlashes.substring(authorityEnd)
        val cleanedAuthority = if (authority.endsWith(":80")) {
            authority.dropLast(3)
        } else {
            authority
        }
        return "https://$cleanedAuthority$remainder"
    }

    /**
     * Classifies a main-frame navigation URL.
     */
    fun classifyUrl(rawUrl: String?): NavigationAction {
        val parsed = parseUrlParts(rawUrl) ?: return NavigationAction.Block

        if (parsed.scheme in SAFE_EXTERNAL_SCHEMES) {
            return NavigationAction.OpenExternal(parsed.normalizedUrl)
        }

        if (parsed.scheme != "http" && parsed.scheme != "https") {
            return NavigationAction.Block
        }

        val host = parsed.host ?: return NavigationAction.Block

        if (isAllowedInAppHost(host)) {
            if (parsed.scheme == "http") {
                return NavigationAction.UpgradeToHttps(upgradeHttpUrlToHttps(parsed.normalizedUrl))
            }
            return NavigationAction.LoadInWebView
        }

        return NavigationAction.OpenExternal(parsed.normalizedUrl)
    }

    /**
     * Classifies a subframe (iframe) navigation URL so embedded widgets
     * (reCAPTCHA, Stripe, YouTube, about:blank/srcdoc) work safely without
     * hijacking the top-level WebView or launching unsolicited external intents.
     */
    fun classifySubframeUrl(rawUrl: String?, hasGesture: Boolean): NavigationAction {
        val parsed = parseUrlParts(rawUrl) ?: return NavigationAction.Block

        if (parsed.scheme == "about") {
            return if (parsed.normalizedUrl == "about:blank" || parsed.normalizedUrl == "about:srcdoc") {
                NavigationAction.LoadInWebView
            } else {
                NavigationAction.Block
            }
        }

        if (parsed.scheme in SAFE_EXTERNAL_SCHEMES) {
            return if (hasGesture) {
                NavigationAction.OpenExternal(parsed.normalizedUrl)
            } else {
                NavigationAction.Block
            }
        }

        if (parsed.scheme == "https" && parsed.host != null) {
            return NavigationAction.LoadInWebView
        }

        return NavigationAction.Block
    }

    /**
     * Resolves MIME filter settings for Android's file picker.
     * Keeps wildcard MIME filtering when 3D printing extensions (.stl, .gcode, .3mf, .obj)
     * or unknown types are requested, while honoring explicit image/video/audio MIME types.
     */
    fun resolveFileChooserMimeTypes(acceptTypes: Array<String>?): FileChooserMimeConfig {
        val cleaned = acceptTypes
            ?.flatMap { it.split(",") }
            ?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()

        if (cleaned.isEmpty()) {
            return FileChooserMimeConfig("*/*")
        }

        val allStandardMedia = cleaned.all { type ->
            type.startsWith("image/") || type.startsWith("video/") || type.startsWith("audio/")
        }

        if (allStandardMedia) {
            return if (cleaned.size == 1) {
                FileChooserMimeConfig(cleaned.first())
            } else {
                FileChooserMimeConfig("*/*", cleaned.toTypedArray())
            }
        }

        return FileChooserMimeConfig("*/*")
    }

    /**
     * Null-safe extraction of selected file URIs from an ActivityResult intent.
     */
    fun extractSelectedUris(resultCode: Int, data: Intent?): Array<Uri>? {
        if (resultCode != Activity.RESULT_OK || data == null) {
            return null
        }

        val clipData = data.clipData
        if (clipData != null && clipData.itemCount > 0) {
            val uris = (0 until clipData.itemCount)
                .mapNotNull { index -> clipData.getItemAt(index)?.uri }
            if (uris.isNotEmpty()) {
                return uris.toTypedArray()
            }
        }

        return data.data?.let { arrayOf(it) }
            ?: WebChromeClient.FileChooserParams.parseResult(resultCode, data)
    }
}
