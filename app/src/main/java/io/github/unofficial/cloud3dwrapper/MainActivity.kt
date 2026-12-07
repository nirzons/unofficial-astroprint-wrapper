package io.github.unofficial.cloud3dwrapper

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Parcel
import android.provider.MediaStore
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.core.widget.ImageViewCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.unofficial.cloud3dwrapper.WebViewNavigation.AppTab
import io.github.unofficial.cloud3dwrapper.WebViewNavigation.NavigationAction
import io.github.unofficial.cloud3dwrapper.databinding.ActivityMainBinding
import io.github.unofficial.cloud3dwrapper.databinding.DialogOauthPopupBinding
import io.github.unofficial.cloud3dwrapper.databinding.SheetMoreMenuBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class ErrorKind {
        NONE,
        NETWORK,
        HTTP_SERVER,
        RENDERER_CRASH
    }

    private data class PendingDownload(
        val url: String,
        val userAgent: String?,
        val contentDisposition: String?,
        val mimetype: String?
    )

    private lateinit var binding: ActivityMainBinding
    private lateinit var preferences: AppPreferences
    private lateinit var activeWebView: WebView
    private lateinit var backPressedCallback: OnBackPressedCallback

    private val mainHandler = Handler(Looper.getMainLooper())
    private val downloadExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    @Volatile
    private var activeDownloadConnection: HttpURLConnection? = null

    private var documentStartScriptHandler: ScriptHandler? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingDownload: PendingDownload? = null

    private var popupDialog: ComponentDialog? = null
    private var popupWebView: WebView? = null
    private var popupTimeoutRunnable: Runnable? = null
    private var moreSheetDialog: BottomSheetDialog? = null
    private var disclaimerDialog: AlertDialog? = null
    private var aboutDialog: AlertDialog? = null

    private var lastWindowInsets: WindowInsetsCompat? = null
    private var isImeVisible = false
    private var isChromeVisible = false
    private var isUpdatingNavProgrammatically = false
    private var currentTab = AppTab.LIBRARY
    private var hasUploadTrigger = false
    private var isFabHiddenByScroll = false
    private var discoveredStorageText: String? = null
    private var discoveredCapturesUrl: String? = null

    private var mainFrameLoadFailed = false
    private var isRetryInFlight = false
    private var currentErrorKind = ErrorKind.NONE
    private var lastFailedUrl: String? = null
    private var lastLoadedUrl: String? = null

    @Volatile
    private var suppressPullToRefreshForTouch = false
    @Volatile
    private var isModalOpen = false
    private var isZoomedIn = false

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread {
                if (binding.errorContainer.visibility == View.VISIBLE &&
                    currentErrorKind == ErrorKind.NETWORK &&
                    !isRetryInFlight &&
                    !isFinishing &&
                    !isDestroyed
                ) {
                    reloadAfterError()
                }
            }
        }
    }

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val callback = filePathCallback
        filePathCallback = null
        if (callback == null) return@registerForActivityResult

        val uris = WebViewNavigation.extractSelectedUris(result.resultCode, result.data)
        callback.onReceiveValue(uris)
    }

    private val storagePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingDownload ?: return@registerForActivityResult
        pendingDownload = null
        startVerifiedDownload(pending, useAppScopedStorage = !granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        preferences = AppPreferences(this)
        applyEdgeToEdgeForTheme(preferences.isDarkTheme)
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        configureSystemInsets()
        configureTopBar()
        configureBottomNav()
        configureUploadFab()
        configureBackNavigation()
        configureSwipeRefresh()
        configureErrorOverlay()

        activeWebView = createAndAttachMainWebView()
        configureWebView(activeWebView)
        applyNativeTheme(preferences.isDarkTheme)

        lastFailedUrl = savedInstanceState
            ?.getString(KEY_LAST_FAILED_URL)
            ?.takeIf { WebViewNavigation.isAstroPrintHttpsUrl(it) }
        lastLoadedUrl = savedInstanceState
            ?.getString(KEY_LAST_LOADED_URL)
            ?.takeIf { WebViewNavigation.isAstroPrintHttpsUrl(it) }

        val savedWebState = savedInstanceState?.getBundle(KEY_WEBVIEW_STATE)
        val restoredList = if (savedWebState != null) activeWebView.restoreState(savedWebState) else null
        val initialUrl = lastLoadedUrl ?: WebViewNavigation.LIBRARY_URL
        if (restoredList == null || restoredList.size == 0) {
            syncNativeChromeForUrl(initialUrl)
            activeWebView.loadUrl(initialUrl)
        } else {
            syncNativeChromeForUrl(activeWebView.url ?: initialUrl)
        }
        syncBackNavigationState()
        showFirstLaunchDisclaimerIfNeeded()
    }

    private fun showFirstLaunchDisclaimerIfNeeded() {
        if (preferences.hasAcceptedDisclaimer || isFinishing || isDestroyed) return
        if (disclaimerDialog?.isShowing == true) return

        disclaimerDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.disclaimer_title)
            .setMessage(R.string.disclaimer_message)
            .setCancelable(false)
            .setPositiveButton(R.string.disclaimer_accept) { dialog, _ ->
                preferences.hasAcceptedDisclaimer = true
                dialog.dismiss()
                disclaimerDialog = null
            }
            .show()
    }

    private fun createAndAttachMainWebView(): WebView {
        val webView = WebView(this).apply {
            id = View.generateViewId()
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        binding.webViewContainer.addView(webView)
        return webView
    }

    private fun applyEdgeToEdgeForTheme(isDark: Boolean) {
        if (isDark) {
            val statusColor = ContextCompat.getColor(this, R.color.cockpit_bg)
            val navColor = ContextCompat.getColor(this, R.color.cockpit_surface_1)
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(statusColor),
                navigationBarStyle = SystemBarStyle.dark(navColor)
            )
        } else {
            val statusColor = ContextCompat.getColor(this, R.color.light_bg)
            val navColor = ContextCompat.getColor(this, R.color.light_surface_1)
            val darkScrim = ContextCompat.getColor(this, R.color.light_nav_scrim)
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.light(statusColor, darkScrim),
                navigationBarStyle = SystemBarStyle.light(navColor, darkScrim)
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
    }

    private fun configureSystemInsets() {
        // Always apply left/top/right insets on rootContainer (never on topBar) and return
        // CONSUMED so Material's BottomNavigationView never double-pads above 3-button nav bars.
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootContainer) { view, windowInsets ->
            lastWindowInsets = windowInsets
            val topBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val sideBars = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.navigationBars()
            )
            view.updatePadding(
                left = sideBars.left,
                top = topBars.top,
                right = sideBars.right
            )
            applyBottomInsets()
            WindowInsetsCompat.CONSUMED
        }
    }

    private fun applyBottomInsets() {
        val insets = lastWindowInsets ?: return
        val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        isImeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())

        when {
            isImeVisible -> {
                binding.bottomNav.visibility = View.GONE
                binding.bottomNavDivider.visibility = View.GONE
                binding.rootContainer.updatePadding(bottom = maxOf(ime.bottom, navBars.bottom))
                binding.bottomNav.updatePadding(bottom = 0)
            }
            isChromeVisible -> {
                binding.bottomNav.visibility = View.VISIBLE
                binding.bottomNavDivider.visibility = View.VISIBLE
                binding.rootContainer.updatePadding(bottom = 0)
                binding.bottomNav.updatePadding(bottom = navBars.bottom)
            }
            else -> {
                binding.bottomNav.visibility = View.GONE
                binding.bottomNavDivider.visibility = View.GONE
                binding.rootContainer.updatePadding(bottom = navBars.bottom)
                binding.bottomNav.updatePadding(bottom = 0)
            }
        }
        updateUploadFabVisibility()
    }

    private fun configureTopBar() {
        binding.storageChip.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            openMoreBottomSheet()
        }
        binding.keepAwakeButton.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            val next = !preferences.keepScreenOnMonitor
            preferences.keepScreenOnMonitor = next
            updateKeepScreenOnState()
            Toast.makeText(
                this,
                if (next) R.string.keep_awake_enabled_toast else R.string.keep_awake_disabled_toast,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun configureBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            if (isUpdatingNavProgrammatically) return@setOnItemSelectedListener true
            binding.bottomNav.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            when (item.itemId) {
                R.id.nav_monitor -> {
                    navigateToTabUrl(WebViewNavigation.MONITOR_URL, AppTab.MONITOR)
                    true
                }
                R.id.nav_library -> {
                    navigateToTabUrl(WebViewNavigation.LIBRARY_URL, AppTab.LIBRARY)
                    true
                }
                R.id.nav_history -> {
                    navigateToTabUrl(WebViewNavigation.HISTORY_URL, AppTab.HISTORY)
                    true
                }
                R.id.nav_more -> {
                    openMoreBottomSheet()
                    false
                }
                else -> false
            }
        }

        binding.bottomNav.setOnItemReselectedListener { item ->
            binding.bottomNav.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            when (item.itemId) {
                R.id.nav_more -> openMoreBottomSheet()
                R.id.nav_monitor -> handleTabReselect(AppTab.MONITOR, WebViewNavigation.MONITOR_URL)
                R.id.nav_library -> handleTabReselect(AppTab.LIBRARY, WebViewNavigation.LIBRARY_URL)
                R.id.nav_history -> handleTabReselect(AppTab.HISTORY, WebViewNavigation.HISTORY_URL)
            }
        }
    }

    private fun handleTabReselect(tab: AppTab, rootUrl: String) {
        if (WebViewNavigation.isTabRootUrl(activeWebView.url, tab)) {
            MobileEnhancer.scrollToTop(activeWebView)
        } else {
            navigateToTabUrl(rootUrl, tab)
        }
    }

    private fun navigateToTabUrl(url: String, targetTab: AppTab) {
        currentTab = targetTab
        isFabHiddenByScroll = false
        hasUploadTrigger = false
        binding.toolbarTitle.text = WebViewNavigation.titleForUrl(url)
        updateKeepScreenOnState()
        updateUploadFabVisibility()
        activeWebView.alpha = 0.92f
        activeWebView.loadUrl(url)
    }

    private fun configureUploadFab() {
        binding.uploadFab.setOnClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            MobileEnhancer.triggerUpload(activeWebView) { triggered ->
                if (!triggered && !isFinishing && !isDestroyed) {
                    Toast.makeText(this, R.string.upload_trigger_unavailable, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun updateUploadFabVisibility() {
        val shouldShow = isChromeVisible &&
            currentTab == AppTab.LIBRARY &&
            hasUploadTrigger &&
            !isImeVisible &&
            !isModalOpen &&
            !isFabHiddenByScroll &&
            binding.errorContainer.visibility != View.VISIBLE
        if (shouldShow) {
            if (binding.uploadFab.visibility != View.VISIBLE) {
                binding.uploadFab.show()
            }
        } else {
            if (binding.uploadFab.visibility == View.VISIBLE) {
                binding.uploadFab.hide()
            }
        }
    }

    private fun updateKeepScreenOnState() {
        val enabled = preferences.keepScreenOnMonitor
        val activeOnScreen = enabled && isChromeVisible && currentTab == AppTab.MONITOR
        if (activeOnScreen) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        val showButton = isChromeVisible && currentTab == AppTab.MONITOR
        binding.keepAwakeButton.visibility = if (showButton) View.VISIBLE else View.GONE
        binding.keepAwakeButton.setImageResource(
            if (enabled) R.drawable.ic_screen_awake else R.drawable.ic_screen_awake_off
        )
        binding.keepAwakeButton.contentDescription = getString(
            if (enabled) R.string.action_keep_awake_on else R.string.action_keep_awake_off
        )
        val isDark = preferences.isDarkTheme
        val tintColor = when {
            enabled -> ContextCompat.getColor(
                this,
                if (isDark) R.color.cockpit_accent else R.color.light_accent
            )
            else -> ContextCompat.getColor(
                this,
                if (isDark) R.color.cockpit_text_muted else R.color.light_text_muted
            )
        }
        ImageViewCompat.setImageTintList(binding.keepAwakeButton, ColorStateList.valueOf(tintColor))
    }

    private fun syncNativeChromeForUrl(rawUrl: String?, domReportsAuth: Boolean = false) {
        val isAuth = domReportsAuth ||
            rawUrl.isNullOrBlank() ||
            WebViewNavigation.isAuthRoute(rawUrl) ||
            !WebViewNavigation.isAstroPrintHttpsUrl(rawUrl)

        isChromeVisible = !isAuth
        binding.topBar.visibility = if (isChromeVisible) View.VISIBLE else View.GONE
        binding.topBarDivider.visibility = if (isChromeVisible) View.VISIBLE else View.GONE

        if (isChromeVisible) {
            binding.toolbarTitle.text = WebViewNavigation.titleForUrl(rawUrl)
            val tab = WebViewNavigation.routeTabForUrl(rawUrl)
            currentTab = tab
            val targetItemId = when (tab) {
                AppTab.MONITOR -> R.id.nav_monitor
                AppTab.LIBRARY -> R.id.nav_library
                AppTab.HISTORY -> R.id.nav_history
                AppTab.MORE -> R.id.nav_more
            }
            if (binding.bottomNav.selectedItemId != targetItemId) {
                isUpdatingNavProgrammatically = true
                binding.bottomNav.selectedItemId = targetItemId
                isUpdatingNavProgrammatically = false
            }
            if (tab != AppTab.LIBRARY) {
                hasUploadTrigger = false
                isFabHiddenByScroll = false
            }
        } else {
            hasUploadTrigger = false
            isFabHiddenByScroll = false
            discoveredStorageText = null
            discoveredCapturesUrl = null
            binding.storageChip.visibility = View.GONE
            binding.storageChip.text = ""
        }

        updateKeepScreenOnState()
        applyBottomInsets()
    }

    private fun applyNativeTheme(isDark: Boolean) {
        applyEdgeToEdgeForTheme(isDark)

        val bg = ContextCompat.getColor(this, if (isDark) R.color.cockpit_bg else R.color.light_bg)
        val surface1 = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_surface_1 else R.color.light_surface_1
        )
        val surface2 = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_surface_2 else R.color.light_surface_2
        )
        val divider = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_divider else R.color.light_divider
        )
        val accent = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_accent else R.color.light_accent
        )
        val accentContainer = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_accent_container else R.color.light_accent_container
        )
        val textPrimary = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_primary else R.color.light_text_primary
        )
        val textSecondary = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_secondary else R.color.light_text_secondary
        )
        val textMuted = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_muted else R.color.light_text_muted
        )

        binding.rootContainer.setBackgroundColor(bg)
        binding.topBar.setBackgroundColor(bg)
        binding.topBarDivider.setBackgroundColor(divider)
        binding.toolbarTitle.setTextColor(textPrimary)
        binding.webViewContainer.setBackgroundColor(bg)
        binding.errorContainer.setBackgroundColor(bg)
        binding.errorTitle.setTextColor(textPrimary)
        binding.errorMessage.setTextColor(textSecondary)
        binding.retryButton.backgroundTintList = ColorStateList.valueOf(accent)
        binding.retryButton.setTextColor(
            if (isDark) bg else ContextCompat.getColor(this, R.color.light_surface_1)
        )
        binding.progressBar.progressTintList = ColorStateList.valueOf(accent)

        binding.storageChip.setTextColor(textSecondary)
        binding.storageChip.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * resources.displayMetrics.density
            setColor(surface2)
            setStroke((1f * resources.displayMetrics.density).toInt(), divider)
        }

        binding.uploadFab.backgroundTintList = ColorStateList.valueOf(accent)
        binding.uploadFab.imageTintList = ColorStateList.valueOf(
            if (isDark) bg else ContextCompat.getColor(this, R.color.light_surface_1)
        )

        binding.bottomNavDivider.setBackgroundColor(divider)
        binding.bottomNav.setBackgroundColor(surface1)
        val navStateColors = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(accent, textMuted)
        )
        binding.bottomNav.itemIconTintList = navStateColors
        binding.bottomNav.itemTextColor = navStateColors
        binding.bottomNav.itemActiveIndicatorColor = ColorStateList.valueOf(accentContainer)

        binding.swipeRefreshLayout.setColorSchemeColors(accent)
        binding.swipeRefreshLayout.setProgressBackgroundColorSchemeColor(surface2)

        if (::activeWebView.isInitialized) {
            activeWebView.setBackgroundColor(bg)
        }
        updateKeepScreenOnState()
    }

    private fun switchTheme(isDark: Boolean) {
        if (preferences.isDarkTheme == isDark) return
        preferences.isDarkTheme = isDark
        applyNativeTheme(isDark)

        // Remove and re-register DocumentStartJavaScript so future navigations get the new theme
        runCatching { documentStartScriptHandler?.remove() }
        documentStartScriptHandler = MobileEnhancer.installDocumentStartScript(this, activeWebView, isDark)
        MobileEnhancer.applyThemeLive(activeWebView, isDark)
    }

    private fun openMoreBottomSheet() {
        if (isFinishing || isDestroyed) return
        moreSheetDialog?.dismiss()

        val sheetBinding = SheetMoreMenuBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(sheetBinding.root)

        val isDark = preferences.isDarkTheme
        styleMoreSheet(sheetBinding, dialog, isDark)

        // Populate storage card if reported from DOM
        val storage = discoveredStorageText
        if (!storage.isNullOrBlank()) {
            sheetBinding.sheetStorageCard.visibility = View.VISIBLE
            sheetBinding.sheetStorageValue.text = storage
            val pct = parseStoragePercent(storage)
            if (pct != null) {
                sheetBinding.sheetStorageProgress.visibility = View.VISIBLE
                sheetBinding.sheetStorageProgress.progress = pct
            } else {
                sheetBinding.sheetStorageProgress.visibility = View.GONE
            }
        } else {
            sheetBinding.sheetStorageCard.visibility = View.GONE
        }

        // Print Captures row visible when discovered dynamically from page nav
        val capturesUrl = discoveredCapturesUrl
        if (!capturesUrl.isNullOrBlank() && WebViewNavigation.isAstroPrintHttpsUrl(capturesUrl)) {
            sheetBinding.itemPrintCaptures.visibility = View.VISIBLE
            sheetBinding.itemPrintCaptures.setOnClickListener {
                dialog.dismiss()
                navigateToTabUrl(capturesUrl, AppTab.MORE)
            }
        } else {
            sheetBinding.itemPrintCaptures.visibility = View.GONE
        }

        sheetBinding.itemPrinterProfiles.setOnClickListener {
            dialog.dismiss()
            navigateToTabUrl(WebViewNavigation.PRINTER_PROFILES_URL, AppTab.MORE)
        }
        sheetBinding.itemBuildPlate.setOnClickListener {
            dialog.dismiss()
            navigateToTabUrl(WebViewNavigation.BUILD_PLATE_URL, AppTab.MORE)
        }
        sheetBinding.itemSettings.setOnClickListener {
            dialog.dismiss()
            navigateToTabUrl(WebViewNavigation.SETTINGS_URL, AppTab.MORE)
        }
        sheetBinding.itemAstroCenter.setOnClickListener {
            dialog.dismiss()
            navigateToTabUrl(WebViewNavigation.ASTROCENTER_URL, AppTab.MORE)
        }
        sheetBinding.itemAccount.setOnClickListener {
            dialog.dismiss()
            navigateToTabUrl(WebViewNavigation.ACCOUNT_URL, AppTab.MORE)
        }
        sheetBinding.itemReload.setOnClickListener {
            dialog.dismiss()
            activeWebView.reload()
        }
        sheetBinding.itemSignOut.setOnClickListener {
            dialog.dismiss()
            discoveredStorageText = null
            discoveredCapturesUrl = null
            hasUploadTrigger = false
            binding.storageChip.visibility = View.GONE
            updateUploadFabVisibility()
            activeWebView.loadUrl(WebViewNavigation.LOGOUT_URL)
        }

        val (versionName, versionCode) = resolveAppVersionInfo()
        sheetBinding.labelAboutVersion.text = getString(R.string.sheet_version_format, versionName)
        sheetBinding.itemAboutApp.setOnClickListener {
            dialog.dismiss()
            showAboutLicenseDialog(versionName, versionCode)
        }

        sheetBinding.switchDarkTheme.isChecked = isDark
        sheetBinding.switchDarkTheme.setOnCheckedChangeListener { buttonView, checked ->
            buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            switchTheme(checked)
            styleMoreSheet(sheetBinding, dialog, checked)
        }

        sheetBinding.switchKeepAwake.isChecked = preferences.keepScreenOnMonitor
        sheetBinding.switchKeepAwake.setOnCheckedChangeListener { buttonView, checked ->
            buttonView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            preferences.keepScreenOnMonitor = checked
            updateKeepScreenOnState()
        }

        dialog.setOnShowListener {
            // Re-apply after Material BottomSheetDialog attaches its window/container so
            // rounded top corners and Light Workshop nav-bar icons are never overwritten.
            styleMoreSheet(sheetBinding, dialog, preferences.isDarkTheme)
        }
        dialog.setOnDismissListener {
            if (moreSheetDialog === dialog) {
                moreSheetDialog = null
            }
        }
        moreSheetDialog = dialog
        dialog.show()
    }

    private fun resolveAppVersionInfo(): Pair<String, Long> {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, 0)
            }
            val name = info.versionName?.takeIf { it.isNotBlank() } ?: "1.0.0"
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            name to code
        } catch (_: Exception) {
            "1.0.0" to 1L
        }
    }

    private fun showAboutLicenseDialog(versionName: String, versionCode: Long) {
        if (isFinishing || isDestroyed) return
        aboutDialog?.dismiss()
        aboutDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.about_dialog_title)
            .setMessage(
                getString(
                    R.string.about_dialog_message,
                    getString(R.string.app_name),
                    versionName,
                    versionCode
                )
            )
            .setPositiveButton(R.string.action_close) { dialog, _ ->
                dialog.dismiss()
                aboutDialog = null
            }
            .show()
    }

    private fun styleMoreSheet(
        sheetBinding: SheetMoreMenuBinding,
        dialog: BottomSheetDialog,
        isDark: Boolean
    ) {
        val surface1 = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_surface_1 else R.color.light_surface_1
        )
        val surface2 = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_surface_2 else R.color.light_surface_2
        )
        val divider = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_divider else R.color.light_divider
        )
        val accent = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_accent else R.color.light_accent
        )
        val rose = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_rose else R.color.light_rose
        )
        val textPrimary = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_primary else R.color.light_text_primary
        )
        val textSecondary = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_secondary else R.color.light_text_secondary
        )
        val textMuted = ContextCompat.getColor(
            this,
            if (isDark) R.color.cockpit_text_muted else R.color.light_text_muted
        )

        // Tint Material's rounded design_bottom_sheet container directly so top corners stay rounded
        dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
            sheet.backgroundTintList = ColorStateList.valueOf(surface1)
        }
        sheetBinding.sheetHandle.backgroundTintList = ColorStateList.valueOf(textMuted)

        sheetBinding.sheetStorageCard.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 14f * resources.displayMetrics.density
            setColor(surface2)
            setStroke((1f * resources.displayMetrics.density).toInt(), divider)
        }
        sheetBinding.sheetStorageLabel.setTextColor(textSecondary)
        sheetBinding.sheetStorageValue.setTextColor(textPrimary)
        sheetBinding.sheetStorageProgress.progressTintList = ColorStateList.valueOf(accent)
        sheetBinding.sheetStorageProgress.progressBackgroundTintList = ColorStateList.valueOf(divider)

        sheetBinding.dividerPrefs.setBackgroundColor(divider)
        sheetBinding.dividerAccount.setBackgroundColor(divider)
        sheetBinding.dividerAbout.setBackgroundColor(divider)

        listOf(
            sheetBinding.sectionWorkspace,
            sheetBinding.sectionPreferences,
            sheetBinding.sectionAccount,
            sheetBinding.sectionAbout
        ).forEach { it.setTextColor(textMuted) }

        listOf(
            sheetBinding.labelPrinterProfiles,
            sheetBinding.labelBuildPlate,
            sheetBinding.labelPrintCaptures,
            sheetBinding.labelSettings,
            sheetBinding.labelAstroCenter,
            sheetBinding.labelDarkTheme,
            sheetBinding.labelKeepAwake,
            sheetBinding.labelAccount,
            sheetBinding.labelReload,
            sheetBinding.labelAboutVersion
        ).forEach { it.setTextColor(textPrimary) }
        sheetBinding.labelAboutLicense.setTextColor(textSecondary)

        val iconTint = ColorStateList.valueOf(textSecondary)
        listOf(
            sheetBinding.iconPrinterProfiles,
            sheetBinding.iconBuildPlate,
            sheetBinding.iconPrintCaptures,
            sheetBinding.iconSettings,
            sheetBinding.iconAstroCenter,
            sheetBinding.iconDarkTheme,
            sheetBinding.iconKeepAwake,
            sheetBinding.iconAccount,
            sheetBinding.iconReload,
            sheetBinding.iconAboutApp
        ).forEach { ImageViewCompat.setImageTintList(it, iconTint) }

        sheetBinding.labelSignOut.setTextColor(rose)
        ImageViewCompat.setImageTintList(sheetBinding.iconSignOut, ColorStateList.valueOf(rose))

        val switchTrack = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(accent, surface2)
        )
        val switchThumb = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(
                if (isDark) ContextCompat.getColor(this, R.color.cockpit_bg) else ContextCompat.getColor(this, R.color.light_surface_1),
                textMuted
            )
        )
        val switchOutline = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(accent, divider)
        )
        listOf(sheetBinding.switchDarkTheme, sheetBinding.switchKeepAwake).forEach { sw ->
            sw.trackTintList = switchTrack
            sw.thumbTintList = switchThumb
            sw.trackDecorationTintList = switchOutline
        }

        // Theme-appropriate pressed ripples so taps give visible feedback on Light #FFFFFF too
        val rippleColor = if (isDark) 0x22FFFFFF else 0x1A0F172A
        listOf(
            sheetBinding.itemPrinterProfiles,
            sheetBinding.itemBuildPlate,
            sheetBinding.itemPrintCaptures,
            sheetBinding.itemSettings,
            sheetBinding.itemAstroCenter,
            sheetBinding.itemAccount,
            sheetBinding.itemReload,
            sheetBinding.itemSignOut,
            sheetBinding.itemAboutApp
        ).forEach { row ->
            row.background = android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(rippleColor),
                null,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE)
            )
        }

        dialog.window?.let { win ->
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                @Suppress("DEPRECATION")
                win.navigationBarColor = surface1
            }
            WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = !isDark
        }
    }

    private fun parseStoragePercent(storageText: String): Int? {
        val m = Regex("(\\d+(?:\\.\\d+)?)\\s*/\\s*(\\d+(?:\\.\\d+)?)").find(storageText) ?: return null
        val used = m.groupValues[1].toDoubleOrNull() ?: return null
        val total = m.groupValues[2].toDoubleOrNull() ?: return null
        if (total <= 0.0) return null
        return ((used / total) * 100.0).toInt().coerceIn(0, 100)
    }

    private fun configureSwipeRefresh() {
        binding.swipeRefreshLayout.apply {
            setOnChildScrollUpCallback { _, _ ->
                activeWebView.scrollY > 0 ||
                    isZoomedIn ||
                    isModalOpen ||
                    suppressPullToRefreshForTouch
            }
            setOnRefreshListener {
                val currentUrl = activeWebView.url
                if (currentUrl.isNullOrBlank() || currentUrl == "about:blank") {
                    activeWebView.loadUrl(lastFailedUrl ?: lastLoadedUrl ?: WebViewNavigation.LIBRARY_URL)
                } else {
                    activeWebView.reload()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun applyCommonWebSettings(webView: WebView, supportMultipleWindows: Boolean) {
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = true
            loadsImagesAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false

            allowFileAccess = false
            allowContentAccess = false

            javaScriptCanOpenWindowsAutomatically = supportMultipleWindows
            setSupportMultipleWindows(supportMultipleWindows)

            // Trade-off note (RFC 8252): AstroPrint's web OAuth flow runs inside the WebView
            // without a native Custom Tabs redirect scheme. Stripping "; wv" avoids Google's
            // disallowed_useragent block; monitor for future Client Hints/passkey changes.
            userAgentString = userAgentString.replace("; wv", "")
        }

        val bg = ContextCompat.getColor(
            this,
            if (preferences.isDarkTheme) R.color.cockpit_bg else R.color.light_bg
        )
        webView.setBackgroundColor(bg)
        webView.overScrollMode = View.OVER_SCROLL_NEVER
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun configureWebView(webView: WebView) {
        applyCommonWebSettings(webView, supportMultipleWindows = true)
        isZoomedIn = false
        isModalOpen = false
        suppressPullToRefreshForTouch = false

        // Native UI-thread safety net: reset touch suppression whenever a touch gesture ends
        webView.setOnTouchListener { _, event ->
            val action = event.actionMasked
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                suppressPullToRefreshForTouch = false
            }
            false
        }

        installOriginScopedWebMessageListener(webView)
        runCatching { documentStartScriptHandler?.remove() }
        documentStartScriptHandler = MobileEnhancer.installDocumentStartScript(
            this,
            webView,
            preferences.isDarkTheme
        )

        webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            binding.swipeRefreshLayout.isRefreshing = false
            handleFileDownload(url, userAgent, contentDisposition, mimetype)
        }

        webView.webViewClient = object : WebViewClient() {

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString()
                if (request?.isForMainFrame == false) {
                    return handleSubframeNavigation(url, request.hasGesture())
                }
                return handleMainFrameNavigation(view, url)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                mainFrameLoadFailed = false
                isZoomedIn = false
                isModalOpen = false
                suppressPullToRefreshForTouch = false
                if (WebViewNavigation.isAstroPrintHttpsUrl(url) && !WebViewNavigation.isAuthRoute(url)) {
                    lastLoadedUrl = url
                }
                binding.progressBar.progress = 0
                binding.progressBar.visibility = View.VISIBLE
                syncNativeChromeForUrl(url)
                syncBackNavigationState()
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (WebViewNavigation.isAstroPrintHttpsUrl(url) && !WebViewNavigation.isAuthRoute(url)) {
                    lastLoadedUrl = url
                }
                syncNativeChromeForUrl(url)
                syncBackNavigationState()
            }

            override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                super.onScaleChanged(view, oldScale, newScale)
                val density = resources.displayMetrics.density
                isZoomedIn = newScale > density * 1.05f
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                if (!mainFrameLoadFailed) {
                    hideErrorOverlay()
                }
                if (view != null && view.alpha < 1.0f) {
                    view.animate().alpha(1.0f).setDuration(140L).start()
                }
                if (view != null && documentStartScriptHandler == null) {
                    MobileEnhancer.injectMobileOverrides(
                        this@MainActivity,
                        view,
                        url,
                        preferences.isDarkTheme
                    )
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                isRetryInFlight = false
                binding.retryButton.isEnabled = true
                binding.swipeRefreshLayout.isRefreshing = false
                binding.progressBar.visibility = View.GONE
                if (view != null) {
                    view.animate().cancel()
                    view.alpha = 1.0f
                }
                if (!mainFrameLoadFailed) {
                    lastFailedUrl = null
                    hideErrorOverlay()
                }
                if (view != null) {
                    if (documentStartScriptHandler != null) {
                        MobileEnhancer.triggerReapply(
                            this@MainActivity,
                            view,
                            url,
                            preferences.isDarkTheme
                        )
                    } else {
                        MobileEnhancer.injectMobileOverrides(
                            this@MainActivity,
                            view,
                            url,
                            preferences.isDarkTheme
                        )
                    }
                }
                CookieManager.getInstance().flush()
                syncBackNavigationState()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame != true) return

                isRetryInFlight = false
                binding.retryButton.isEnabled = true
                binding.swipeRefreshLayout.isRefreshing = false
                view?.animate()?.cancel()
                view?.alpha = 1.0f

                if (isAbortedNavigationError(error)) {
                    return
                }

                mainFrameLoadFailed = true
                currentErrorKind = ErrorKind.NETWORK
                binding.progressBar.visibility = View.GONE
                val failedUrl = request.url?.toString()
                if (WebViewNavigation.isAstroPrintHttpsUrl(failedUrl) &&
                    !WebViewNavigation.isAuthRoute(failedUrl)
                ) {
                    lastFailedUrl = failedUrl
                }
                showErrorOverlay(friendlyErrorMessage(error))
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                val statusCode = errorResponse?.statusCode ?: return
                if (request?.isForMainFrame == true && statusCode >= 500) {
                    isRetryInFlight = false
                    binding.retryButton.isEnabled = true
                    binding.swipeRefreshLayout.isRefreshing = false
                    view?.animate()?.cancel()
                    view?.alpha = 1.0f
                    mainFrameLoadFailed = true
                    currentErrorKind = ErrorKind.HTTP_SERVER
                    binding.progressBar.visibility = View.GONE
                    val failedUrl = request.url?.toString()
                    if (WebViewNavigation.isAstroPrintHttpsUrl(failedUrl) &&
                        !WebViewNavigation.isAuthRoute(failedUrl)
                    ) {
                        lastFailedUrl = failedUrl
                    }
                    showErrorOverlay(getString(R.string.error_http_server, statusCode))
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                if (view == activeWebView) {
                    recoverFromRendererCrash()
                } else if (view != null) {
                    safelyDestroyWebView(view)
                }
                return true
            }
        }

        webView.webChromeClient = object : WebChromeClient() {

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                binding.progressBar.progress = newProgress
                binding.progressBar.visibility = if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (isFinishing || isDestroyed) return false
                val fromAuthPage = WebViewNavigation.isAuthRoute(activeWebView.url)
                if (!isUserGesture && !fromAuthPage) return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                openPopupWebView(transport, resultMsg, openedFromAuthPage = fromAuthPage)
                return true
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = filePathCallback

                val allowMultiple =
                    fileChooserParams?.mode == FileChooserParams.MODE_OPEN_MULTIPLE
                val mimeConfig = WebViewNavigation.resolveFileChooserMimeTypes(
                    fileChooserParams?.acceptTypes
                )

                val contentIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = mimeConfig.primaryMimeType
                    mimeConfig.extraMimeTypes?.let {
                        putExtra(Intent.EXTRA_MIME_TYPES, it)
                    }
                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple)
                }

                val chooserIntent = Intent.createChooser(
                    contentIntent,
                    getString(R.string.file_chooser_title)
                )

                return try {
                    fileChooserLauncher.launch(chooserIntent)
                    true
                } catch (_: ActivityNotFoundException) {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = null
                    Toast.makeText(
                        this@MainActivity,
                        R.string.file_chooser_unavailable,
                        Toast.LENGTH_SHORT
                    ).show()
                    true
                }
            }
        }
    }

    private fun installOriginScopedWebMessageListener(webView: WebView) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            return
        }
        runCatching {
            WebViewCompat.addWebMessageListener(
                webView,
                WEB_MESSAGE_CHANNEL,
                MobileEnhancer.ALLOWED_DOCUMENT_START_ORIGINS
            ) { _, message, _, isMainFrame, _ ->
                if (!isMainFrame || message.type != WebMessageCompat.TYPE_STRING) {
                    return@addWebMessageListener
                }
                val raw = message.data ?: return@addWebMessageListener
                runCatching {
                    val json = JSONObject(raw)
                    when (json.optString("type")) {
                        "modalState" -> {
                            val open = json.optBoolean("open", false)
                            isModalOpen = open
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed) {
                                    updateUploadFabVisibility()
                                }
                            }
                        }
                        "touchSuppress" -> {
                            suppressPullToRefreshForTouch = json.optBoolean("suppress", false)
                        }
                        "scrollDir" -> {
                            val scrollingDown = json.optBoolean("down", false)
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && currentTab == AppTab.LIBRARY) {
                                    isFabHiddenByScroll = scrollingDown
                                    updateUploadFabVisibility()
                                }
                            }
                        }
                        "routeState" -> {
                            val reportedPath = json.optString("path", "")
                            val isAuthDom = json.optBoolean("isAuth", false)
                            val storageText = json.optString("storageText", "").trim()
                            val capturesUrl = json.optString("capturesUrl", "").trim()
                            val hasUpload = json.optBoolean("hasUploadTrigger", false)

                            runOnUiThread {
                                if (isFinishing || isDestroyed) return@runOnUiThread

                                if (storageText.isNotEmpty()) {
                                    discoveredStorageText = storageText
                                    binding.storageChip.text = storageText
                                    binding.storageChip.visibility = View.VISIBLE
                                }
                                if (capturesUrl.isNotEmpty() && WebViewNavigation.isAstroPrintHttpsUrl(capturesUrl)) {
                                    discoveredCapturesUrl = capturesUrl
                                }

                                // Guard against stale routeState from an outgoing page during tab switch
                                val currentParsed = WebViewNavigation.parseUrlParts(activeWebView.url)
                                if (currentParsed != null &&
                                    reportedPath.isNotEmpty() &&
                                    currentParsed.path != reportedPath.lowercase()
                                ) {
                                    return@runOnUiThread
                                }

                                hasUploadTrigger = hasUpload
                                syncNativeChromeForUrl(activeWebView.url, domReportsAuth = isAuthDom)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun openPopupWebView(
        transport: WebView.WebViewTransport,
        resultMsg: Message,
        openedFromAuthPage: Boolean
    ) {
        dismissPopupDialog()

        val dialogBinding = DialogOauthPopupBinding.inflate(layoutInflater)
        val newWebView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        applyCommonWebSettings(newWebView, supportMultipleWindows = false)

        val dialog = ComponentDialog(this, R.style.Theme_AstroPrintMobile_Dialog).apply {
            setContentView(dialogBinding.root)
            window?.let { win ->
                win.setLayout(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                @Suppress("DEPRECATION")
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                WindowCompat.setDecorFitsSystemWindows(win, false)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    win.isNavigationBarContrastEnforced = false
                }
                WindowCompat.getInsetsController(win, win.decorView).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }

            ViewCompat.setOnApplyWindowInsetsListener(dialogBinding.popupRootContainer) { view, windowInsets ->
                val insets = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or
                        WindowInsetsCompat.Type.displayCutout() or
                        WindowInsetsCompat.Type.ime()
                )
                view.updatePadding(
                    left = insets.left,
                    top = insets.top,
                    right = insets.right,
                    bottom = insets.bottom
                )
                WindowInsetsCompat.CONSUMED
            }

            onBackPressedDispatcher.addCallback(
                this,
                object : OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        if (popupWebView?.canGoBack() == true) {
                            popupWebView?.goBack()
                        } else {
                            dismissPopupDialog(this@apply)
                        }
                    }
                }
            )

            setOnDismissListener {
                if (popupDialog === this || popupDialog == null) {
                    cleanupPopupWebView()
                }
            }
        }

        dialogBinding.popupWebViewContainer.addView(newWebView)
        dialogBinding.popupCloseButton.setOnClickListener {
            dismissPopupDialog(dialog)
        }

        // Assign references BEFORE any deferred show() so teardown is leak-free
        popupWebView = newWebView
        popupDialog = dialog

        var popupResolved = false
        var dialogShown = false

        fun cancelPopupTimeout() {
            popupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            popupTimeoutRunnable = null
        }

        fun showPopupDialogIfNeeded() {
            cancelPopupTimeout()
            if (dialogShown || isFinishing || isDestroyed || popupDialog !== dialog) return
            dialogShown = true
            runCatching {
                dialog.show()
                ViewCompat.requestApplyInsets(dialogBinding.popupRootContainer)
            }.onFailure {
                dismissPopupDialog(dialog)
            }
        }

        fun handlePopupUrl(view: WebView?, rawUrl: String?, fromOnPageStarted: Boolean): Boolean {
            if (rawUrl.isNullOrBlank() || rawUrl.equals("about:blank", ignoreCase = true)) {
                return false
            }

            if (!popupResolved) {
                val action = WebViewNavigation.classifyUrl(rawUrl)
                val keepInPopup = openedFromAuthPage || WebViewNavigation.isAuthPopupUrl(rawUrl)

                when (action) {
                    NavigationAction.LoadInWebView -> {
                        if (keepInPopup) {
                            popupResolved = true
                            showPopupDialogIfNeeded()
                            return false
                        }
                        // Non-auth internal AstroPrint target="_blank": route into main WebView
                        popupResolved = true
                        cancelPopupTimeout()
                        view?.stopLoading()
                        activeWebView.loadUrl(rawUrl)
                        binding.root.post { dismissPopupDialog(dialog) }
                        return true
                    }
                    is NavigationAction.UpgradeToHttps -> {
                        if (keepInPopup) {
                            popupResolved = true
                            showPopupDialogIfNeeded()
                            view?.loadUrl(action.httpsUrl)
                            return true
                        }
                        popupResolved = true
                        cancelPopupTimeout()
                        view?.stopLoading()
                        activeWebView.loadUrl(action.httpsUrl)
                        binding.root.post { dismissPopupDialog(dialog) }
                        return true
                    }
                    is NavigationAction.OpenExternal -> {
                        // External target="_blank": open browser directly with zero dialog flash
                        popupResolved = true
                        cancelPopupTimeout()
                        view?.stopLoading()
                        openExternalUrl(action.url)
                        binding.root.post { dismissPopupDialog(dialog) }
                        return true
                    }
                    NavigationAction.Block -> {
                        if (fromOnPageStarted) {
                            view?.stopLoading()
                        }
                        return true
                    }
                }
            }

            // Already resolved inside an active OAuth dialog
            return when (val action = WebViewNavigation.classifyUrl(rawUrl)) {
                NavigationAction.LoadInWebView -> false
                is NavigationAction.UpgradeToHttps -> {
                    view?.loadUrl(action.httpsUrl)
                    true
                }
                is NavigationAction.OpenExternal -> {
                    if (fromOnPageStarted) view?.stopLoading()
                    openExternalUrl(action.url)
                    if (!dialogShown) {
                        binding.root.post { dismissPopupDialog(dialog) }
                    }
                    true
                }
                NavigationAction.Block -> true
            }
        }

        newWebView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString()
                if (request?.isForMainFrame == false) {
                    return handleSubframeNavigation(url, request.hasGesture())
                }
                return handlePopupUrl(view, url, fromOnPageStarted = false)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (handlePopupUrl(view, url, fromOnPageStarted = true)) {
                    return
                }
                dialogBinding.popupProgressBar.progress = 0
                dialogBinding.popupProgressBar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                dialogBinding.popupProgressBar.visibility = View.GONE
                CookieManager.getInstance().flush()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true && !isAbortedNavigationError(error)) {
                    dialogBinding.popupProgressBar.visibility = View.GONE
                    if (dialogShown) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.popup_load_error,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }

            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                binding.root.post { dismissPopupDialog(dialog) }
                return true
            }
        }

        newWebView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                dialogBinding.popupProgressBar.progress = newProgress
                dialogBinding.popupProgressBar.visibility =
                    if (newProgress >= 100) View.GONE else View.VISIBLE
            }

            override fun onCloseWindow(window: WebView?) {
                binding.root.post { dismissPopupDialog(dialog) }
            }
        }

        // Safety timeout: clean up headless about:blank popups if JS never redirects/closes
        val timeout = Runnable {
            if (!dialogShown && popupWebView === newWebView) {
                dismissPopupDialog(dialog)
            }
        }
        popupTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, HEADLESS_POPUP_TIMEOUT_MS)

        transport.webView = newWebView
        resultMsg.sendToTarget()
    }

    private fun dismissPopupDialog(expectedDialog: ComponentDialog? = null) {
        if (expectedDialog != null && popupDialog !== expectedDialog) {
            return
        }
        popupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        popupTimeoutRunnable = null

        val dialog = popupDialog
        popupDialog = null
        if (dialog != null && dialog.isShowing) {
            dialog.dismiss()
        }
        cleanupPopupWebView()
    }

    private fun cleanupPopupWebView() {
        val wv = popupWebView ?: return
        popupWebView = null
        safelyDestroyWebView(wv)
    }

    private fun handleMainFrameNavigation(view: WebView?, rawUrl: String?): Boolean {
        return when (val action = WebViewNavigation.classifyUrl(rawUrl)) {
            NavigationAction.LoadInWebView -> false
            is NavigationAction.UpgradeToHttps -> {
                view?.loadUrl(action.httpsUrl)
                true
            }
            is NavigationAction.OpenExternal -> {
                openExternalUrl(action.url)
                true
            }
            NavigationAction.Block -> true
        }
    }

    private fun handleSubframeNavigation(rawUrl: String?, hasGesture: Boolean): Boolean {
        return when (val action = WebViewNavigation.classifySubframeUrl(rawUrl, hasGesture)) {
            NavigationAction.LoadInWebView -> false
            is NavigationAction.OpenExternal -> {
                openExternalUrl(action.url)
                true
            }
            is NavigationAction.UpgradeToHttps,
            NavigationAction.Block -> true
        }
    }

    private fun handleFileDownload(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        val parsed = WebViewNavigation.parseUrlParts(url) ?: return

        if (parsed.scheme == "blob" || parsed.scheme == "data") {
            Toast.makeText(this, R.string.download_unsupported, Toast.LENGTH_SHORT).show()
            return
        }

        if (parsed.scheme != "https" && parsed.scheme != "http") {
            return
        }

        val host = parsed.host ?: return
        val effectiveUrl = when {
            parsed.scheme == "https" -> parsed.normalizedUrl
            WebViewNavigation.isAstroPrintHost(host) ->
                WebViewNavigation.upgradeHttpUrlToHttps(parsed.normalizedUrl)
            else -> {
                Toast.makeText(this, R.string.download_insecure, Toast.LENGTH_SHORT).show()
                return
            }
        }

        val request = PendingDownload(effectiveUrl, userAgent, contentDisposition, mimetype)

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            val hasPermission = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPermission) {
                pendingDownload = request
                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                return
            }
        }

        startVerifiedDownload(request, useAppScopedStorage = false)
    }

    private fun startVerifiedDownload(download: PendingDownload, useAppScopedStorage: Boolean) {
        val filename = sanitizeFilename(
            URLUtil.guessFileName(download.url, download.contentDisposition, download.mimetype)
        )

        if (!WebViewNavigation.isAstroPrintHttpsUrl(download.url)) {
            enqueuePublicDownloadManager(
                url = download.url,
                filename = filename,
                mimetype = download.mimetype,
                userAgent = download.userAgent,
                useAppScopedStorage = useAppScopedStorage
            )
            return
        }

        Toast.makeText(this, getString(R.string.download_started, filename), Toast.LENGTH_SHORT).show()

        downloadExecutor.execute {
            resolveAndDownloadAstroPrintFile(
                download = download,
                initialFilename = filename,
                useAppScopedStorage = useAppScopedStorage
            )
        }
    }

    private fun resolveAndDownloadAstroPrintFile(
        download: PendingDownload,
        initialFilename: String,
        useAppScopedStorage: Boolean
    ) {
        var currentUrl = download.url
        var conn: HttpURLConnection? = null
        try {
            var hops = 0
            while (hops < MAX_DOWNLOAD_REDIRECTS) {
                if (isFinishing || isDestroyed) return
                val parsedHop = WebViewNavigation.parseUrlParts(currentUrl)
                if (parsedHop == null || parsedHop.scheme != "https" || parsedHop.host == null) {
                    showToastOnUi(R.string.download_insecure)
                    return
                }

                if (!WebViewNavigation.isAstroPrintHost(parsedHop.host)) {
                    val resolvedName = sanitizeFilename(
                        URLUtil.guessFileName(currentUrl, download.contentDisposition, download.mimetype)
                    )
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            enqueuePublicDownloadManager(
                                url = currentUrl,
                                filename = resolvedName,
                                mimetype = download.mimetype,
                                userAgent = download.userAgent,
                                useAppScopedStorage = useAppScopedStorage,
                                announceStart = false
                            )
                        }
                    }
                    return
                }

                val hopCookies = CookieManager.getInstance().getCookie(currentUrl)
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 10_000
                    readTimeout = 20_000
                    if (!hopCookies.isNullOrBlank()) {
                        setRequestProperty("Cookie", hopCookies)
                    }
                    if (!download.userAgent.isNullOrBlank()) {
                        setRequestProperty("User-Agent", download.userAgent)
                    }
                }
                activeDownloadConnection = conn

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    activeDownloadConnection = null
                    conn.disconnect()
                    conn = null
                    if (location.isNullOrBlank()) {
                        showToastOnUi(R.string.download_failed)
                        return
                    }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    hops++
                    continue
                }

                if (code in 200..299) {
                    val responseDisposition = conn.getHeaderField("Content-Disposition") ?: download.contentDisposition
                    val responseMime = conn.contentType
                        ?.substringBefore(';')
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?: download.mimetype?.takeIf { it.isNotBlank() }
                    val finalFilename = sanitizeFilename(
                        URLUtil.guessFileName(currentUrl, responseDisposition, responseMime)
                            .ifBlank { initialFilename }
                    )
                    conn.inputStream.use { input ->
                        saveStreamToDownloads(input, finalFilename, responseMime, useAppScopedStorage)
                    }
                    val completionRes = if (useAppScopedStorage) {
                        R.string.download_completed_app_storage
                    } else {
                        R.string.download_completed
                    }
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                getString(completionRes, finalFilename),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    return
                }

                showToastOnUi(R.string.download_failed)
                return
            }
            showToastOnUi(R.string.download_failed)
        } catch (_: Exception) {
            if (!isFinishing && !isDestroyed && !Thread.currentThread().isInterrupted) {
                showToastOnUi(R.string.download_failed)
            }
        } finally {
            activeDownloadConnection = null
            conn?.disconnect()
        }
    }

    private fun sanitizeFilename(filename: String): String {
        val cleaned = filename
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .trim()
            .trim('.')
            .trim()
        return if (cleaned.isBlank() || cleaned == "." || cleaned == "..") {
            "download.bin"
        } else {
            cleaned
        }
    }

    private fun copyStreamInterruptible(input: InputStream, output: java.io.OutputStream) {
        val buffer = ByteArray(16 * 1024)
        while (true) {
            if (Thread.currentThread().isInterrupted || isFinishing || isDestroyed) {
                throw InterruptedException("Download cancelled")
            }
            val read = input.read(buffer)
            if (read == -1) break
            output.write(buffer, 0, read)
        }
        output.flush()
    }

    private fun saveStreamToDownloads(
        input: InputStream,
        filename: String,
        mimetype: String?,
        useAppScopedStorage: Boolean
    ) {
        val safeFilename = sanitizeFilename(filename)
        val safeMime = mimetype?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeFilename)
                put(MediaStore.Downloads.MIME_TYPE, safeMime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Unable to create MediaStore download entry")
            try {
                resolver.openOutputStream(uri)?.use { out -> copyStreamInterruptible(input, out) }
                    ?: throw IllegalStateException("Unable to open MediaStore output stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = if (useAppScopedStorage) {
                getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            } else {
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            } ?: filesDir
            if (!dir.exists()) dir.mkdirs()
            val targetFile = uniqueFile(dir, safeFilename)
            try {
                FileOutputStream(targetFile).use { out -> copyStreamInterruptible(input, out) }
            } catch (e: Exception) {
                targetFile.delete()
                throw e
            }
        }
    }

    private fun uniqueFile(dir: File, filename: String): File {
        var candidate = File(dir, filename)
        if (!candidate.exists()) return candidate
        val dot = filename.lastIndexOf('.')
        val base = if (dot > 0) filename.substring(0, dot) else filename
        val ext = if (dot > 0) filename.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index)$ext")
            index++
        }
        return candidate
    }

    private fun enqueuePublicDownloadManager(
        url: String,
        filename: String,
        mimetype: String?,
        userAgent: String?,
        useAppScopedStorage: Boolean,
        announceStart: Boolean = true
    ) {
        val safeFilename = sanitizeFilename(filename)
        try {
            val request = DownloadManager.Request(Uri.parse(url)).apply {
                setTitle(safeFilename)
                if (!mimetype.isNullOrBlank()) {
                    setMimeType(mimetype)
                }
                if (!userAgent.isNullOrBlank()) {
                    addRequestHeader("User-Agent", userAgent)
                }
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && useAppScopedStorage) {
                    setDestinationInExternalFilesDir(
                        this@MainActivity,
                        Environment.DIRECTORY_DOWNLOADS,
                        safeFilename
                    )
                } else {
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeFilename)
                }
            }
            val dm = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            if (announceStart) {
                Toast.makeText(
                    this,
                    getString(R.string.download_started, safeFilename),
                    Toast.LENGTH_SHORT
                ).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.download_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showToastOnUi(resId: Int) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this, resId, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openExternalUrl(rawUrl: String) {
        val uri = Uri.parse(rawUrl)
        val scheme = uri.scheme?.lowercase()
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            if (scheme == "http" || scheme == "https") {
                addCategory(Intent.CATEGORY_BROWSABLE)
            }
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // No handler available on device
        } catch (_: SecurityException) {
            // Handler rejected external intent
        }
    }

    private fun isAbortedNavigationError(error: WebResourceError?): Boolean {
        if (error == null) return false
        val desc = error.description?.toString().orEmpty()
        return error.errorCode == WebViewClient.ERROR_UNKNOWN &&
            desc.contains("ERR_ABORTED", ignoreCase = true)
    }

    private fun friendlyErrorMessage(error: WebResourceError?): String {
        return when (error?.errorCode) {
            WebViewClient.ERROR_HOST_LOOKUP -> getString(R.string.error_host_lookup)
            WebViewClient.ERROR_CONNECT -> getString(R.string.error_connect)
            WebViewClient.ERROR_TIMEOUT -> getString(R.string.error_timeout)
            WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> getString(R.string.error_ssl)
            else -> getString(R.string.error_subtitle)
        }
    }

    private fun recoverFromRendererCrash() {
        val urlToRestore = lastLoadedUrl ?: WebViewNavigation.LIBRARY_URL
        isRetryInFlight = false
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null

        runCatching { documentStartScriptHandler?.remove() }
        documentStartScriptHandler = null

        val oldWebView = activeWebView
        safelyDestroyWebView(oldWebView)

        if (isFinishing || isDestroyed) {
            return
        }

        binding.swipeRefreshLayout.isRefreshing = false
        binding.progressBar.visibility = View.GONE
        binding.retryButton.isEnabled = true

        val freshWebView = createAndAttachMainWebView()
        activeWebView = freshWebView
        configureWebView(freshWebView)

        currentErrorKind = ErrorKind.RENDERER_CRASH
        lastFailedUrl = urlToRestore
        showErrorOverlay(getString(R.string.error_renderer_crashed))
        syncBackNavigationState()
    }

    private fun configureBackNavigation() {
        backPressedCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (activeWebView.canGoBack()) {
                    // Read currentIndex BEFORE goBack() to avoid synchronous index race
                    val previousIndex = activeWebView.copyBackForwardList().currentIndex
                    activeWebView.goBack()
                    isEnabled = previousIndex > 1
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        }
        onBackPressedDispatcher.addCallback(this, backPressedCallback)
    }

    private fun syncBackNavigationState() {
        if (::backPressedCallback.isInitialized && ::activeWebView.isInitialized) {
            backPressedCallback.isEnabled = activeWebView.canGoBack()
        }
    }

    private fun configureErrorOverlay() {
        binding.retryButton.setOnClickListener {
            reloadAfterError()
        }
    }

    private fun reloadAfterError() {
        if (isRetryInFlight) return
        isRetryInFlight = true
        binding.retryButton.isEnabled = false
        val urlToLoad = lastFailedUrl ?: lastLoadedUrl ?: WebViewNavigation.LIBRARY_URL
        binding.progressBar.progress = 0
        binding.progressBar.visibility = View.VISIBLE
        activeWebView.loadUrl(urlToLoad)
    }

    private fun showErrorOverlay(message: String?) {
        binding.errorMessage.text = if (!message.isNullOrBlank()) {
            message
        } else {
            getString(R.string.error_subtitle)
        }
        binding.errorContainer.visibility = View.VISIBLE
        updateUploadFabVisibility()
    }

    private fun hideErrorOverlay() {
        currentErrorKind = ErrorKind.NONE
        isRetryInFlight = false
        binding.retryButton.isEnabled = true
        binding.errorContainer.visibility = View.GONE
        updateUploadFabVisibility()
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        try {
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        } catch (_: Exception) {
            networkCallbackRegistered = false
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        try {
            connectivityManager?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {
            // Already unregistered
        } finally {
            networkCallbackRegistered = false
        }
    }

    private fun safelyDestroyWebView(webView: WebView) {
        (webView.parent as? ViewGroup)?.removeView(webView)
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.removeWebMessageListener(webView, WEB_MESSAGE_CHANNEL)
            }
        }
        webView.apply {
            setOnTouchListener(null)
            stopLoading()
            setDownloadListener(null)
            webViewClient = WebViewClient()
            webChromeClient = null
            removeAllViews()
            destroy()
        }
    }

    private fun measureBundleBytes(bundle: Bundle): Int {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeBundle(bundle)
            parcel.dataSize()
        } finally {
            parcel.recycle()
        }
    }

    override fun onStart() {
        super.onStart()
        registerNetworkCallback()
    }

    override fun onStop() {
        unregisterNetworkCallback()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::activeWebView.isInitialized &&
            WebViewNavigation.isAstroPrintHttpsUrl(activeWebView.url) &&
            !WebViewNavigation.isAuthRoute(activeWebView.url)
        ) {
            val webState = Bundle()
            activeWebView.saveState(webState)
            if (measureBundleBytes(webState) <= MAX_SAVED_WEBVIEW_STATE_BYTES) {
                outState.putBundle(KEY_WEBVIEW_STATE, webState)
            }
        }
        lastFailedUrl?.takeIf { WebViewNavigation.isAstroPrintHttpsUrl(it) }?.let {
            outState.putString(KEY_LAST_FAILED_URL, it)
        }
        lastLoadedUrl?.takeIf { WebViewNavigation.isAstroPrintHttpsUrl(it) }?.let {
            outState.putString(KEY_LAST_LOADED_URL, it)
        }
    }

    override fun onResume() {
        super.onResume()
        if (::activeWebView.isInitialized) {
            activeWebView.onResume()
        }
        popupWebView?.onResume()
        syncBackNavigationState()
        updateKeepScreenOnState()
    }

    override fun onPause() {
        CookieManager.getInstance().flush()
        popupWebView?.onPause()
        if (::activeWebView.isInitialized) {
            activeWebView.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { activeDownloadConnection?.disconnect() }
        activeDownloadConnection = null
        downloadExecutor.shutdownNow()
        filePathCallback?.onReceiveValue(null)
        filePathCallback = null
        pendingDownload = null
        aboutDialog?.dismiss()
        aboutDialog = null
        disclaimerDialog?.dismiss()
        disclaimerDialog = null
        moreSheetDialog?.dismiss()
        moreSheetDialog = null
        dismissPopupDialog()
        runCatching { documentStartScriptHandler?.remove() }
        documentStartScriptHandler = null
        if (::activeWebView.isInitialized) {
            safelyDestroyWebView(activeWebView)
        }
        super.onDestroy()
    }

    companion object {
        private const val WEB_MESSAGE_CHANNEL = "AstroMobileChannel"
        private const val KEY_WEBVIEW_STATE = "webview_state"
        private const val KEY_LAST_FAILED_URL = "last_failed_url"
        private const val KEY_LAST_LOADED_URL = "last_loaded_url"
        private const val MAX_SAVED_WEBVIEW_STATE_BYTES = 256 * 1024
        private const val MAX_DOWNLOAD_REDIRECTS = 5
        private const val HEADLESS_POPUP_TIMEOUT_MS = 6_000L
    }
}
