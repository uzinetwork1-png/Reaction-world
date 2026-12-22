package com.rexavenue.reactionworld

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : AppCompatActivity() {
    companion object {
        const val APP_URL = "https://uzinetwork1-png.github.io/Reaction-world/"
        const val SCHEME = "com.rexavenue.reactionworld"
        const val START_PAGE = "https://m.youtube.com"
    }

    private lateinit var root: FrameLayout
    private lateinit var home: WebView
    private lateinit var create: FrameLayout
    private lateinit var browserBox: LinearLayout
    private lateinit var browser: WebView
    private lateinit var urlBar: EditText
    private lateinit var preview: PreviewView
    private lateinit var side: LinearLayout
    private lateinit var layoutBtn: TextView
    private lateinit var camBtn: TextView
    private lateinit var recBtn: View

    private var layoutMode = 0          // 0 split, 1 bubble, 2 voice only
    private var corner = 0
    private var camOn = true
    private var createVisible = false
    private var pending: Uri? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var afterPerms: (() -> Unit)? = null

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshCamera()
        val f = afterPerms
        afterPerms = null
        f?.invoke()
    }
    private val captureLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == RESULT_OK && d != null) startRecording(r.resultCode, d)
    }
    private val chooserLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data))
        fileCallback = null
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    inner class Bridge {
        @JavascriptInterface fun openRecorder() { runOnUiThread { showCreate(true) } }
        @JavascriptInterface fun hasPending(): Boolean = pending != null
        @JavascriptInterface fun openExternal(url: String) {
            if (url.startsWith("https://")) runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#101018")) }
        setContentView(root)

        // ---- Reaction World web app
        home = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            addJavascriptInterface(Bridge(), "RWNative")
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val host = r.url.host ?: ""
                    if (host == Uri.parse(APP_URL).host) return false
                    if (r.url.scheme == "https") startActivity(Intent(Intent.ACTION_VIEW, r.url))
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                    val ready = pending
                    if (ready != null) {            // the recording we just made
                        pending = null
                        cb.onReceiveValue(arrayOf(ready))
                        return true
                    }
                    fileCallback?.onReceiveValue(null)
                    fileCallback = cb
                    return try {
                        chooserLauncher.launch(p.createIntent())
                        true
                    } catch (e: Exception) { fileCallback = null; false }
                }
            }
        }
        root.addView(home, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        buildCreate()
        root.addView(create, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        create.visibility = View.GONE

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    RecorderBus.recording -> toast("Stop recording first")
                    createVisible -> if (browser.canGoBack()) browser.goBack() else showCreate(false)
                    home.canGoBack() -> home.goBack()
                    else -> { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })

        RecorderBus.onState = { updateRecUi() }
        RecorderBus.onSaved = { uri -> onSaved(uri) }

        if (!handleLink(intent)) home.loadUrl(APP_URL)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** Sign-in links come back as com.rexavenue.reactionworld://auth?code=... */
    private fun handleLink(i: Intent?): Boolean {
        val d = i?.data ?: return false
        if (d.scheme != SCHEME) return false
        val q = d.encodedQuery
        home.loadUrl(if (q.isNullOrEmpty()) APP_URL else "$APP_URL?$q")
        showCreate(false)
        return true
    }

    private fun circle(text: String, size: Int = 48): TextView = TextView(this).apply {
        this.text = text
        textSize = 20f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#B8101018")); setStroke(dp(1), Color.parseColor("#55FFFFFF")) }
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { topMargin = dp(10) }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun buildCreate() {
        create = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        preview = PreviewView(this).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setBackgroundColor(Color.parseColor("#1d1d29"))
            clipToOutline = true
        }

        browserBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        urlBar = EditText(this).apply {
            setSingleLine()
            hint = "Search or type a web address"
            imeOptions = EditorInfo.IME_ACTION_GO
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.BLACK); setHintTextColor(Color.GRAY)
            textSize = 14f
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_GO) { go(text.toString()); true } else false }
        }
        browser = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.setSupportMultipleWindows(false)
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val s = r.url.scheme
                    return !(s == "http" || s == "https")
                }
                override fun onPageFinished(v: WebView, url: String?) { if (!urlBar.hasFocus()) urlBar.setText(url ?: "") }
            }
        }
        browserBox.addView(urlBar, LinearLayout.LayoutParams.MATCH_PARENT, dp(44))
        browserBox.addView(browser, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        create.addView(browserBox)
        create.addView(preview)

        side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        layoutBtn = circle("▤").apply { setOnClickListener { layoutMode = (layoutMode + 1) % 3; applyLayout(); refreshCamera() } }
        camBtn = circle("📷").apply { setOnClickListener { camOn = !camOn; toast(if (camOn) "Camera on" else "Camera off"); applyLayout(); refreshCamera() } }
        val moveBtn = circle("⇄").apply { setOnClickListener { if (layoutMode == 1) corner = (corner + 1) % 4 else if (layoutMode == 0) { swapTop = !swapTop }; applyLayout() } }
        val closeBtn = circle("✕").apply { setOnClickListener { showCreate(false) } }
        side.addView(layoutBtn); side.addView(camBtn); side.addView(moveBtn); side.addView(closeBtn)
        create.addView(side, FrameLayout.LayoutParams(dp(48), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = dp(8) })

        recBtn = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.parseColor("#FF4D5E")); setStroke(dp(4), Color.WHITE) }
            setOnClickListener { onRecClick() }
        }
        create.addView(recBtn, FrameLayout.LayoutParams(dp(68), dp(68), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(24) })

        create.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, orr, ob -> if (r - l != orr - ol || b - t != ob - ot) applyLayout() }
    }

    private var swapTop = true

    private fun go(input: String) {
        val t = input.trim()
        if (t.isEmpty()) return
        val url = when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            !t.contains(" ") && t.contains(".") -> "https://$t"
            else -> "https://www.google.com/search?q=" + Uri.encode(t)
        }
        browser.loadUrl(url)
        urlBar.clearFocus()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(urlBar.windowToken, 0)
    }

    /** Split: face on top (or bottom), page on the other half. Bubble: page fills the screen, face in a circle. */
    private fun applyLayout() {
        val w = if (create.width > 0) create.width else resources.displayMetrics.widthPixels
        val h = if (create.height > 0) create.height else resources.displayMetrics.heightPixels
        val showFace = camOn && layoutMode != 2
        layoutBtn.text = when (layoutMode) { 0 -> "▤"; 1 -> "◉"; else -> "🎙" }
        camBtn.alpha = if (camOn) 1f else 0.5f
        when {
            layoutMode == 0 && showFace -> {
                preview.visibility = View.VISIBLE
                preview.outlineProvider = ViewOutlineProvider.BOUNDS
                val faceTop = swapTop
                preview.layoutParams = FrameLayout.LayoutParams(w, h / 2).apply { topMargin = if (faceTop) 0 else h / 2 }
                browserBox.layoutParams = FrameLayout.LayoutParams(w, h / 2).apply { topMargin = if (faceTop) h / 2 else 0 }
            }
            layoutMode == 1 && showFace -> {
                preview.visibility = View.VISIBLE
                preview.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(v: View, o: Outline) { o.setOval(0, 0, v.width, v.height) }
                }
                val d = dp(150)
                val gx = if (corner % 3 == 0) Gravity.END else Gravity.START
                val gy = if (corner < 2) Gravity.TOP else Gravity.BOTTOM
                preview.layoutParams = FrameLayout.LayoutParams(d, d, gx or gy).apply { setMargins(dp(12), dp(60), dp(70), dp(110)) }
                browserBox.layoutParams = FrameLayout.LayoutParams(w, h)
            }
            else -> {
                preview.visibility = View.GONE
                browserBox.layoutParams = FrameLayout.LayoutParams(w, h)
            }
        }
        preview.requestLayout(); browserBox.requestLayout()
    }

    private fun showCreate(on: Boolean) {
        createVisible = on
        create.visibility = if (on) View.VISIBLE else View.GONE
        home.visibility = if (on) View.GONE else View.VISIBLE
        val c = WindowInsetsControllerCompat(window, window.decorView)
        WindowCompat.setDecorFitsSystemWindows(window, !on)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
            camOn = true
            if (browser.url == null) browser.loadUrl(START_PAGE)
            applyLayout()
            val need = mutableListOf<String>()
            if (!has(Manifest.permission.CAMERA)) need.add(Manifest.permission.CAMERA)
            if (need.isNotEmpty()) permLauncher.launch(need.toTypedArray())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
        refreshCamera()
    }

    /** Camera runs only while the Create screen is open, the face is wanted and the app is on screen. */
    private fun refreshCamera() {
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            val p = f.get()
            p.unbindAll()
            val want = createVisible && camOn && layoutMode != 2 && has(Manifest.permission.CAMERA) && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            if (want) {
                val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                try { p.bindToLifecycle(this, CameraSelector.DEFAULT_FRONT_CAMERA, pv) } catch (e: Exception) { toast("Camera could not start") }
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun onRecClick() {
        if (RecorderBus.recording) {
            startService(Intent(this, ScreenRecordService::class.java).setAction(ScreenRecordService.STOP))
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Record your reaction")
            .setMessage("Use your microphone? The camera and microphone switch off when you stop.")
            .setPositiveButton("Mic on") { _, _ -> beginRecord(true) }
            .setNegativeButton("Mic off") { _, _ -> beginRecord(false) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    private fun beginRecord(mic: Boolean) {
        val need = mutableListOf<String>()
        if (mic && !has(Manifest.permission.RECORD_AUDIO)) need.add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS)
        if (need.isNotEmpty()) {
            afterPerms = { launchCapture(mic && has(Manifest.permission.RECORD_AUDIO)) }
            permLauncher.launch(need.toTypedArray())
        } else launchCapture(mic)
    }

    private var micForRecording = false
    private fun launchCapture(mic: Boolean) {
        micForRecording = mic
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        captureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun startRecording(code: Int, data: Intent) {
        val i = Intent(this, ScreenRecordService::class.java)
            .putExtra("code", code).putExtra("data", data).putExtra("mic", micForRecording)
        ContextCompat.startForegroundService(this, i)
    }

    private fun updateRecUi() {
        val rec = RecorderBus.recording
        side.visibility = if (rec) View.GONE else View.VISIBLE
        urlBar.isEnabled = true
        (recBtn.background as GradientDrawable).apply {
            shape = if (rec) GradientDrawable.RECTANGLE else GradientDrawable.OVAL
            cornerRadius = dp(14).toFloat()
        }
        recBtn.alpha = if (rec) 0.55f else 1f
        val lp = recBtn.layoutParams
        lp.width = if (rec) dp(46) else dp(68); lp.height = lp.width
        recBtn.layoutParams = lp
        if (!rec) refreshCamera()
    }

    private fun onSaved(uri: Uri?) {
        refreshCamera()
        if (uri == null) { toast("Recording failed. Try again."); return }
        pending = uri
        AlertDialog.Builder(this)
            .setTitle("Saved")
            .setMessage("Your reaction is in your gallery (Movies/ReactionWorld). Post it now?")
            .setPositiveButton("Post it") { _, _ -> showCreate(false); home.evaluateJavascript("go('upload')", null) }
            .setNegativeButton("Later", null)
            .show()
    }

    override fun onStart() { super.onStart(); refreshCamera() }
    override fun onStop() {
        super.onStop()
        try { ProcessCameraProvider.getInstance(this).get().unbindAll() } catch (e: Exception) {}
    }

    override fun onDestroy() {
        RecorderBus.onState = null
        RecorderBus.onSaved = null
        super.onDestroy()
    }
}
