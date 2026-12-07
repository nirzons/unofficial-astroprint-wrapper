package io.github.unofficial.cloud3dwrapper

import io.github.unofficial.cloud3dwrapper.WebViewNavigation.AppTab
import io.github.unofficial.cloud3dwrapper.WebViewNavigation.NavigationAction
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebViewNavigationTest {

    @Test
    fun `isAllowedInAppHost permits AstroPrint and Google OAuth hosts`() {
        assertTrue(WebViewNavigation.isAllowedInAppHost("astroprint.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("cloud.astroprint.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("CLOUD.ASTROPRINT.COM"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("accounts.google.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("accounts.google.co.uk"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("accounts.google.de"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("accounts.google.co.il"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("sub.accounts.google.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("accounts.youtube.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("consent.google.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("gds.google.com"))
        assertTrue(WebViewNavigation.isAllowedInAppHost("myaccount.google.com"))
    }

    @Test
    fun `isAllowedInAppHost rejects spoofed and unrelated external hosts`() {
        assertFalse(WebViewNavigation.isAllowedInAppHost("evilastroprint.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("astroprint.com.evil.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost(".astroprint.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("..astroprint.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("cloud..astroprint.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost(".accounts.google.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("accounts.google.com.phish.net"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("s3.us-east-1.amazonaws.com"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("forms.gle"))
        assertFalse(WebViewNavigation.isAllowedInAppHost("example.com"))
    }

    @Test
    fun `isAstroPrintHttpsUrl validates scheme and host strictly`() {
        assertTrue(WebViewNavigation.isAstroPrintHttpsUrl("https://cloud.astroprint.com/files"))
        assertTrue(WebViewNavigation.isAstroPrintHttpsUrl("https://astroprint.com:443/printers?filter[sort]=name"))
        assertFalse(WebViewNavigation.isAstroPrintHttpsUrl("http://cloud.astroprint.com/printers"))
        assertFalse(WebViewNavigation.isAstroPrintHttpsUrl("https://accounts.google.com/signin"))
        assertFalse(WebViewNavigation.isAstroPrintHttpsUrl("https://astroprint.com\\@evil.com"))
        assertFalse(WebViewNavigation.isAstroPrintHttpsUrl("https://cloud.astroprint.com:443@evil.com"))
        assertFalse(WebViewNavigation.isAstroPrintHttpsUrl(null))
    }

    @Test
    fun `isAuthRoute strictly checks pathname and never misclassifies login redirects`() {
        assertTrue(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/login"))
        assertTrue(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/account/login?redirect=/printers"))
        assertTrue(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/account/login?redirect=files"))
        assertTrue(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/account/forgot"))
        assertTrue(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/signup"))
        assertTrue(WebViewNavigation.isAuthRoute("https://accounts.google.com/o/oauth2/v2/auth"))

        assertFalse(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/printers"))
        assertFalse(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/files?sort=created"))
        assertFalse(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/printhistory"))
        assertFalse(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/account"))
        assertFalse(WebViewNavigation.isAuthRoute("https://cloud.astroprint.com/"))
    }

    @Test
    fun `isAuthPopupUrl identifies Google OAuth and AstroPrint auth callback popups`() {
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://accounts.google.com/o/oauth2/auth"))
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/auth/google"))
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/oauth/callback?code=123"))
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/users/callback"))
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/account/google"))
        assertTrue(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/account/login?popup=1"))

        assertFalse(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/files"))
        assertFalse(WebViewNavigation.isAuthPopupUrl("https://cloud.astroprint.com/printers/123"))
        assertFalse(WebViewNavigation.isAuthPopupUrl("https://example.com/help"))
    }

    @Test
    fun `routeTabForUrl and isTabRootUrl map verified AstroPrint routes accurately`() {
        assertEquals(AppTab.LIBRARY, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/files?sort=created"))
        assertEquals(AppTab.MONITOR, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/connected"))
        assertEquals(AppTab.MONITOR, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/connected#control/sample-printer-id"))
        assertEquals(AppTab.HISTORY, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/printhistory"))
        assertEquals(AppTab.MORE, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/printers"))
        assertEquals(AppTab.MORE, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/settings"))
        assertEquals(AppTab.MORE, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/buildplate"))
        assertEquals(AppTab.MORE, WebViewNavigation.routeTabForUrl("https://cloud.astroprint.com/"))

        assertTrue(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/connected", AppTab.MONITOR))
        assertTrue(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/connected/?foo=1", AppTab.MONITOR))
        assertTrue(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/connected#", AppTab.MONITOR))
        assertFalse(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/connected#control/sample-printer-id", AppTab.MONITOR))
        assertFalse(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/connected#settings", AppTab.MONITOR))
        assertFalse(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/settings", AppTab.MONITOR))

        assertTrue(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/files?sort=created", AppTab.LIBRARY))
        assertFalse(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/files/design-123", AppTab.LIBRARY))
        assertTrue(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/printhistory", AppTab.HISTORY))
        assertFalse(WebViewNavigation.isTabRootUrl("https://cloud.astroprint.com/settings", AppTab.MORE))
    }

    @Test
    fun `titleForUrl returns clean screen titles`() {
        assertEquals("Monitor", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/connected"))
        assertEquals("Monitor", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/connected#control/sample-printer-id"))
        assertEquals("Design Library", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/files"))
        assertEquals("Print History", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/printhistory"))
        assertEquals("Printer Profiles", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/printers"))
        assertEquals("Build Plate", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/buildplate"))
        assertEquals("Settings", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/settings"))
        assertEquals("Account", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/account"))
        assertEquals("AstroCenter", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/"))
        assertEquals("Print Captures", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/captures"))
        assertEquals("AstroPrint", WebViewNavigation.titleForUrl("https://cloud.astroprint.com/unknown-route"))
        assertEquals("AstroPrint", WebViewNavigation.titleForUrl("https://example.com/files"))
        assertEquals("AstroPrint", WebViewNavigation.titleForUrl(null))
    }

    @Test
    fun `classifyUrl handles real-world URLs with spaces, brackets, braces, ports, and non-ASCII`() {
        assertEquals(
            NavigationAction.LoadInWebView,
            WebViewNavigation.classifyUrl("https://cloud.astroprint.com/files?filter[sort]=created&q=my model {v2}")
        )
        assertEquals(
            NavigationAction.LoadInWebView,
            WebViewNavigation.classifyUrl("https://cloud.astroprint.com:443/files/Part 1 | Ender.gcode")
        )
        assertEquals(
            NavigationAction.OpenExternal("mailto:support@astroprint.com?subject=Help with print"),
            WebViewNavigation.classifyUrl("mailto:support@astroprint.com?subject=Help with print")
        )
        assertEquals(
            NavigationAction.OpenExternal("https://[::1]:8443/local"),
            WebViewNavigation.classifyUrl("https://[::1]:8443/local")
        )
    }

    @Test
    fun `classifyUrl upgrades HTTP AstroPrint and Google OAuth to HTTPS and strips port 80`() {
        assertEquals(
            NavigationAction.UpgradeToHttps("https://cloud.astroprint.com/printers"),
            WebViewNavigation.classifyUrl("http://cloud.astroprint.com/printers")
        )
        assertEquals(
            NavigationAction.UpgradeToHttps("https://cloud.astroprint.com/files?sort=name"),
            WebViewNavigation.classifyUrl("http://cloud.astroprint.com:80/files?sort=name")
        )
        assertEquals(
            NavigationAction.UpgradeToHttps("https://cloud.astroprint.com:8080/files"),
            WebViewNavigation.classifyUrl("http://cloud.astroprint.com:8080/files")
        )
        assertEquals(
            NavigationAction.UpgradeToHttps("https://accounts.google.com/signin"),
            WebViewNavigation.classifyUrl("  HTTP://accounts.google.com/signin  ")
        )
    }

    @Test
    fun `classifyUrl opens external web links and safe schemes externally`() {
        assertEquals(
            NavigationAction.OpenExternal("https://forms.gle/abc123"),
            WebViewNavigation.classifyUrl("https://forms.gle/abc123")
        )
        assertEquals(
            NavigationAction.OpenExternal("tel:+1234567890"),
            WebViewNavigation.classifyUrl("tel:+1234567890")
        )
    }

    @Test
    fun `classifyUrl blocks malformed, spoofed, invalid-port, control-char, and unsafe URLs`() {
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl(null))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl(""))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https:///no-host"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://.astroprint.com/files"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://..astroprint.com/files"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://astroprint.com\\@evil.com/path"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://cloud.astroprint.com:abc/path"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://cloud.astroprint.com:70000/path"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("https://cloud.astroprint.com/\nnewline"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("javascript:alert(1)"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("about:blank"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("file:///etc/passwd"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("intent://evil#Intent;end"))
        assertEquals(NavigationAction.Block, WebViewNavigation.classifyUrl("blob:https://cloud.astroprint.com/123"))

        assertEquals(
            NavigationAction.OpenExternal("https://cloud.astroprint.com:443@evil.com/phish"),
            WebViewNavigation.classifyUrl("https://cloud.astroprint.com:443@evil.com/phish")
        )
        assertEquals(
            NavigationAction.OpenExternal("https://user@cloud.astroprint.com@evil.com/phish"),
            WebViewNavigation.classifyUrl("https://user@cloud.astroprint.com@evil.com/phish")
        )
    }

    @Test
    fun `classifySubframeUrl allows about blank, srcdoc, and HTTPS embeds while blocking HTTP and unsafe schemes`() {
        assertEquals(
            NavigationAction.LoadInWebView,
            WebViewNavigation.classifySubframeUrl("about:blank", hasGesture = false)
        )
        assertEquals(
            NavigationAction.LoadInWebView,
            WebViewNavigation.classifySubframeUrl("about:srcdoc", hasGesture = false)
        )
        assertEquals(
            NavigationAction.LoadInWebView,
            WebViewNavigation.classifySubframeUrl("https://www.google.com/recaptcha/api2/anchor", hasGesture = false)
        )
        assertEquals(
            NavigationAction.Block,
            WebViewNavigation.classifySubframeUrl("http://cloud.astroprint.com/embed", hasGesture = false)
        )
        assertEquals(
            NavigationAction.Block,
            WebViewNavigation.classifySubframeUrl("mailto:support@astroprint.com", hasGesture = false)
        )
        assertEquals(
            NavigationAction.OpenExternal("mailto:support@astroprint.com"),
            WebViewNavigation.classifySubframeUrl("mailto:support@astroprint.com", hasGesture = true)
        )
        assertEquals(
            NavigationAction.Block,
            WebViewNavigation.classifySubframeUrl("intent://evil#Intent;end", hasGesture = true)
        )
        assertEquals(
            NavigationAction.Block,
            WebViewNavigation.classifySubframeUrl("file:///etc/passwd", hasGesture = true)
        )
    }

    @Test
    fun `resolveFileChooserMimeTypes keeps wildcard for 3D files and deduplicates media types`() {
        val stlConfig = WebViewNavigation.resolveFileChooserMimeTypes(arrayOf(".stl", ".gcode", ".3mf"))
        assertEquals("*/*", stlConfig.primaryMimeType)
        assertNull(stlConfig.extraMimeTypes)

        val emptyConfig = WebViewNavigation.resolveFileChooserMimeTypes(emptyArray())
        assertEquals("*/*", emptyConfig.primaryMimeType)
        assertNull(emptyConfig.extraMimeTypes)

        val imageConfig = WebViewNavigation.resolveFileChooserMimeTypes(arrayOf("image/*"))
        assertEquals("image/*", imageConfig.primaryMimeType)
        assertNull(imageConfig.extraMimeTypes)

        val duplicateMediaConfig = WebViewNavigation.resolveFileChooserMimeTypes(arrayOf("image/png, IMAGE/PNG"))
        assertEquals("image/png", duplicateMediaConfig.primaryMimeType)
        assertNull(duplicateMediaConfig.extraMimeTypes)

        val multiMediaConfig = WebViewNavigation.resolveFileChooserMimeTypes(arrayOf("image/png, image/jpeg, image/png"))
        assertEquals("*/*", multiMediaConfig.primaryMimeType)
        assertArrayEquals(arrayOf("image/png", "image/jpeg"), multiMediaConfig.extraMimeTypes)
    }

    @Test
    fun `extractSelectedUris returns null when cancelled or intent is null`() {
        assertNull(WebViewNavigation.extractSelectedUris(0, null))
        assertNull(WebViewNavigation.extractSelectedUris(-1, null))
    }
}
