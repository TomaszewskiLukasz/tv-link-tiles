package com.example.linkshortcut

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * One activity, two modes:
 *  - clone (the APK contains assets/url.txt): opens the URL in the browser and finishes,
 *  - generator: form on the left, live preview on the right.
 */
class EntryActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())

    // Refresh generation: a result older than the latest refresh is discarded
    @Volatile private var generation = 0

    // Fetched ingredients (slow) are remembered, so changing the name/checkbox downloads nothing again
    @Volatile private var sourcesKey: String? = null
    @Volatile private var sources: ApkGenerator.Sources? = null

    // Last finished preview; installation applies to exactly this one
    @Volatile private var cacheKey: String? = null
    @Volatile private var cached: ApkGenerator.Prepared? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val cloneUrl = ApkGenerator.readCloneUrl(this)
        if (cloneUrl != null) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(cloneUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                Toast.makeText(this, "No browser available to open the link", Toast.LENGTH_LONG).show()
            }
            finish()
            return
        }
        buildUi()
    }

    private fun buildUi() {
        val d = resources.displayMetrics.density
        val phone = resources.configuration.screenWidthDp < 600   // phone: preview docked at the top
        fun field(hintText: String, uri: Boolean) = EditText(this).apply {
            hint = hintText
            setSingleLine()
            if (uri) inputType = InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(Color.WHITE); setHintTextColor(Color.GRAY)
        }
        fun label(t: String) = TextView(this).apply { text = t; setTextColor(Color.WHITE); textSize = 20f }

        val url = field("Page address, e.g. youtube.com/tv", true)
        val name = field("Tile name (empty = page title)", false)
        val image = field("Image URL (optional; empty = site icon)", true)
        val showName = CheckBox(this).apply {
            text = "Show the name on the banner for custom images too"
            setTextColor(Color.WHITE)
        }
        val status = TextView(this).apply {
            setTextColor(Color.LTGRAY); textSize = 16f
            text = "Enter a page address. The preview will appear next to it."
        }
        val go = Button(this).apply { text = "Install"; isEnabled = false }

        val bannerView = ImageView(this).apply {
            layoutParams = if (phone) LinearLayout.LayoutParams((200 * d).toInt(), (112 * d).toInt())
            else LinearLayout.LayoutParams(480, 270).apply { setMargins(0, 16, 0, 0) }
            setBackgroundColor(Color.parseColor("#2A353B"))
        }
        val iconView = ImageView(this).apply {
            layoutParams = if (phone) LinearLayout.LayoutParams((112 * d).toInt(), (112 * d).toInt()).apply { leftMargin = (12 * d).toInt() }
            else LinearLayout.LayoutParams(270, 270).apply { setMargins(0, 24, 0, 0) }
            setBackgroundColor(Color.parseColor("#2A353B"))
        }

        fun currentKey() = listOf(url.text.toString(), name.text.toString(), image.text.toString(), showName.isChecked)
            .joinToString("\u0000")

        fun refresh() {
            val u = url.text.toString(); val n = name.text.toString()
            val i = image.text.toString(); val s = showName.isChecked
            val key = currentKey()
            val gen = ++generation
            if (u.isBlank()) {
                bannerView.setImageDrawable(null); iconView.setImageDrawable(null)
                status.text = "Enter a page address. The preview will appear next to it."
                return
            }
            status.text = "Refreshing preview…"
            Thread {
                try {
                    val sKey = "$u\u0000$i"
                    val src = sources.takeIf { sourcesKey == sKey }
                        ?: ApkGenerator.fetchSources(u, i).also { sources = it; sourcesKey = sKey }
                    val prep = ApkGenerator.compose(src, n, s)
                    if (gen != generation) return@Thread
                    cached = prep; cacheKey = key
                    runOnUiThread {
                        if (gen == generation) {
                            bannerView.setImageBitmap(prep.banner)
                            iconView.setImageBitmap(prep.icon)
                            status.text = "Tile name: \"${prep.name}\""
                            go.isEnabled = true
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        if (gen == generation) { status.text = "Error: ${e.message}"; go.isEnabled = false }
                    }
                }
            }.start()
        }

        val refreshRunnable = Runnable { refresh() }
        // Every change invalidates the preview and schedules a refresh after a short typing pause
        fun schedule(delayMs: Long) {
            ++generation
            go.isEnabled = false
            status.text = "…"
            ui.removeCallbacks(refreshRunnable)
            ui.postDelayed(refreshRunnable, delayMs)
        }
        fun watch(et: EditText, delayMs: Long) = et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) { schedule(delayMs) }
            override fun afterTextChanged(s: Editable?) {}
        })
        watch(url, 900); watch(image, 900); watch(name, 400)
        showName.setOnCheckedChangeListener { _, _ -> schedule(0) }

        // First use: the system must allow this app to install packages. Send the user straight to the right settings screen.
        fun canInstall(): Boolean {
            if (Build.VERSION.SDK_INT < 26 || packageManager.canRequestPackageInstalls()) return true
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                status.text = "Turn on “Allow from this source”, go back and try again."
            } catch (e: Exception) {
                status.text = "Enable installing from unknown sources for this app in the TV settings and try again."
            }
            return false
        }

        go.setOnClickListener {
            val prep = cached
            if (prep == null || cacheKey != currentKey()) return@setOnClickListener
            if (!canInstall()) return@setOnClickListener
            go.isEnabled = false
            Thread {
                try {
                    ApkGenerator.build(this, prep) { msg -> runOnUiThread { status.text = msg } }
                    runOnUiThread { status.text = "Confirm the installation in the system dialog." }
                } catch (e: Exception) {
                    runOnUiThread { status.text = "Error: ${e.message}" }
                } finally {
                    runOnUiThread { go.isEnabled = cacheKey == currentKey() }
                }
            }.start()
        }

        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        listOf(label("Link Generator"), url, name, image, showName, go, status).forEach { form.addView(it) }

        if (phone) {
            // Preview fixed at the top, the form scrolls underneath
            val pad = (16 * d).toInt()
            val previewBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER
                setPadding(pad, pad, pad, pad)
                setBackgroundColor(Color.parseColor("#121A1D"))
                addView(bannerView); addView(iconView)
            }
            form.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            form.setPadding(pad, pad, pad, pad)
            val page = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(Color.parseColor("#1B2428"))
                addView(previewBar)
                addView(ScrollView(this@EntryActivity).apply { addView(form) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
            }
            setContentView(page)
        } else {
            val side = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { leftMargin = 48 }
            }
            listOf(label("Preview"), bannerView, iconView).forEach { side.addView(it) }

            val root = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(96, 64, 96, 64)
                setBackgroundColor(Color.parseColor("#1B2428"))
                addView(form); addView(side)
            }
            setContentView(ScrollView(this).apply { addView(root) })
        }
    }
}
