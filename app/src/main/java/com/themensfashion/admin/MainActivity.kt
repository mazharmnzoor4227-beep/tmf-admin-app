package com.themensfashion.admin

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.FragmentActivity
import com.google.firebase.messaging.FirebaseMessaging

/**
 * TMF Admin — WebView wrapper around the TMF admin panel.
 * Live data comes from the same Supabase backend as the website, so the
 * APK always shows live orders, products and customers.
 *
 * Fingerprint app lock (v1.0.1): a plain Android WebView does NOT reliably
 * support WebAuthn (navigator.credentials / platform authenticator is
 * missing or inconsistent inside a WebView), so the website's own
 * fingerprint unlock cannot be relied on in the app. Instead the app has
 * a native BiometricPrompt lock: once enabled, the system fingerprint
 * prompt appears on every app launch before the admin loads. The lock is
 * purely on-device (SharedPreferences flag + BiometricPrompt) — no server
 * changes, and the website's login / WebAuthn code is untouched.
 */
class MainActivity : FragmentActivity() {

    private lateinit var webView: WebView
    private lateinit var prefs: SharedPreferences
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var webViewLoaded = false
    private var lockCheckDone = false

    // Android 13+ needs a runtime grant to DISPLAY notifications.
    // Asked once, after the admin page loads; a denial never blocks the app.
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private val filePicker =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uris: Array<Uri>? = when {
                result.resultCode != RESULT_OK -> null
                result.data?.clipData != null -> {
                    val cd = result.data!!.clipData!!
                    Array(cd.itemCount) { cd.getItemAt(it).uri }
                }
                result.data?.data != null -> arrayOf(result.data!!.data!!)
                else -> null
            }
            fileCallback?.onReceiveValue(uris)
            fileCallback = null
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Content sits below the status bar (never under it) and the
        // status bar uses dark icons on the admin's light background.
        WindowCompat.setDecorFitsSystemWindows(window, true)
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = true

        prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        // Restored after a config change / process recreation: the WebView
        // state is restored below, so no fresh lock check is needed.
        if (savedInstanceState != null) lockCheckDone = true

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true // Supabase Auth session lives in localStorage
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    // Stay inside the app for admin pages; anything else
                    // (WhatsApp, Instagram, ...) opens in the browser.
                    return if (request.url.host == ADMIN_HOST) {
                        false
                    } else {
                        startActivity(Intent(Intent.ACTION_VIEW, request.url))
                        true
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    maybeOfferBiometricLock(url)
                    maybeRequestNotificationPermission()
                }
            }
            webChromeClient = object : WebChromeClient() {
                // Product photo uploads (file input) in the admin panel.
                override fun onShowFileChooser(
                    view: WebView,
                    callback: ValueCallback<Array<Uri>>,
                    params: FileChooserParams
                ): Boolean {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = callback
                    val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    }
                    filePicker.launch(Intent.createChooser(intent, "Choose photos"))
                    return true
                }
            }
            addJavascriptInterface(PushBridge(), "TMFAdmin")
        }
        setContentView(webView)

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (webView.canGoBack()) webView.goBack() else finish()
                }
            }
        )
    }

    override fun onResume() {
        super.onResume()
        // First resume after a fresh launch: decide lock vs. load here
        // (not in onCreate) so the BiometricPrompt shows over a resumed
        // activity, which is what the system prompt expects.
        if (!lockCheckDone) {
            lockCheckDone = true
            if (prefs.getBoolean(KEY_LOCK_ENABLED, false) && biometricAvailable()) {
                showBiometricPrompt()
            } else {
                loadWebView()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        webView.restoreState(savedInstanceState)
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    /** True when this phone can do a strong biometric (fingerprint/face) right now. */
    private fun biometricAvailable(): Boolean {
        return BiometricManager.from(this)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    /** System fingerprint prompt. Any outcome loads the admin — a cancelled
     * prompt falls back to the web login page and never bricks the app. */
    private fun showBiometricPrompt() {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    loadWebView()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    // Cancelled, or "Use password instead" tapped.
                    loadWebView()
                }

                override fun onAuthenticationFailed() {
                    // Wrong finger: the system prompt stays up for a retry.
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock TMF Admin")
            .setSubtitle("Use your fingerprint to open the admin")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText("Use password instead")
            .build()
        prompt.authenticate(info)
    }

    private fun loadWebView() {
        if (webViewLoaded) return
        webViewLoaded = true
        webView.loadUrl(ADMIN_URL)
    }

    /**
     * First-run enable flow: once, the first time a signed-in page (the
     * dashboard, not the login page) finishes loading, offer the
     * fingerprint lock. The offer is shown at most once per device;
     * "Not now" leaves the app on password login.
     */
    private fun maybeOfferBiometricLock(url: String) {
        if (prefs.getBoolean(KEY_LOCK_OFFERED, false)) return
        if (prefs.getBoolean(KEY_LOCK_ENABLED, false)) return
        if (!biometricAvailable()) return
        val uri = Uri.parse(url)
        if (uri.host != ADMIN_HOST) return
        if (uri.path == "/login" || uri.path == "/login.html") return
        prefs.edit().putBoolean(KEY_LOCK_OFFERED, true).apply()
        AlertDialog.Builder(this)
            .setTitle("Unlock with fingerprint?")
            .setMessage(
                "Next time, open TMF Admin with your fingerprint " +
                    "instead of typing the password."
            )
            .setPositiveButton("Enable") { _, _ ->
                prefs.edit().putBoolean(KEY_LOCK_ENABLED, true).apply()
            }
            .setNegativeButton("Not now", null)
            .setCancelable(true)
            .show()
    }

    /**
     * Ask once for the Android 13+ notification permission, after the
     * admin page has loaded. Already-granted (or pre-13) devices skip
     * silently; a denial is fine — the app keeps working, it just
     * cannot show order notifications until the user grants it.
     */
    private fun maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (prefs.getBoolean(KEY_NOTIF_ASKED, false)) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /**
     * JS bridge for push notifications (FCM, wired in v1.0.2).
     * The admin web app calls TMFAdmin.getPushToken() to read this
     * device's FCM token and store it in Supabase (admin_devices).
     * Returns the stored token, or "" if Firebase has not issued one
     * yet; a background refresh keeps a rotated token fresh.
     */
    inner class PushBridge {
        @JavascriptInterface
        fun getPushToken(): String {
            FirebaseMessaging.getInstance().token.addOnSuccessListener { token ->
                if (prefs.getString(KEY_FCM_TOKEN, null) != token) {
                    prefs.edit().putString(KEY_FCM_TOKEN, token).apply()
                }
            }
            return prefs.getString(KEY_FCM_TOKEN, "") ?: ""
        }
    }

    companion object {
        const val ADMIN_HOST = "tmf-admin-clean.pages.dev"
        const val ADMIN_URL = "https://tmf-admin-clean.pages.dev"
        const val PREFS_NAME = "tmf_admin_prefs"
        const val KEY_LOCK_ENABLED = "biometric_lock_enabled"
        const val KEY_LOCK_OFFERED = "biometric_lock_offered"
        const val KEY_FCM_TOKEN = "fcm_token"
        const val KEY_NOTIF_ASKED = "notification_permission_asked"
    }
}
