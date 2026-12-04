package org.moe.agent

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.InputType
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.net.URLEncoder
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var browser: WebView
    private lateinit var task: EditText
    private lateinit var status: TextView
    private var pending: AlertDialog? = null
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(17, 24, 39))
            fitsSystemWindows = true
            setPadding(16, 12, 16, 12)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(16 + insets.systemWindowInsetLeft, 12 + insets.systemWindowInsetTop,
                16 + insets.systemWindowInsetRight, 12 + insets.systemWindowInsetBottom)
            insets
        }
        root.addView(TextView(this).apply {
            text = "MOE AGENT · 0.1"
            textSize = 24f
            setTextColor(Color.WHITE)
        })
        root.addView(TextView(this).apply {
            text = "Lokaler Prototyp · Aktionen nur nach Freigabe"
            setTextColor(Color.LTGRAY)
        })
        task = EditText(this).apply {
            hint = "Suche nach ... / Öffne https://... / Karte ..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 3
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
        }
        root.addView(task)
        val controls = LinearLayout(this)
        fun button(label: String, click: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        controls.addView(button("Planen") { propose() })
        controls.addView(button("Sprache") { voice() })
        controls.addView(button("Stopp") { stop() })
        root.addView(controls)
        status = TextView(this).apply {
            text = "Bereit. Beispiel: Suche nach Android."
            setTextColor(Color.LTGRAY)
            maxLines = 4
        }
        root.addView(status)
        browser = WebView(this).apply {
            settings.javaScriptEnabled = false
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.safeBrowsingEnabled = true
            settings.domStorageEnabled = false
            CookieManager.getInstance().setAcceptCookie(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    !ActionPolicy.isHttps(request.url.toString())
                override fun onPageFinished(view: WebView, url: String) {
                    if (url.startsWith("https://")) view.contentDescription = "Browserseite geladen"
                }
            }
            visibility = View.VISIBLE
        }
        root.addView(browser, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun propose() {
        pending?.dismiss()
        val ticket = ++generation
        val plan = when (val result = LocalPlanner.plan(task.text.toString())) {
            is PlanResult.Allowed -> result.plan
            is PlanResult.Rejected -> {
                status.text = result.reason
                return
            }
        }
        if (plan.action == Action.ANSWER) {
            status.text = plan.value
            return
        }
        val url = when (plan.action) {
            Action.SEARCH -> "https://www.google.com/search?q=" + encode(plan.value)
            Action.MAP -> "https://www.google.com/maps/search/?api=1&query=" + encode(plan.value)
            Action.OPEN_URL -> plan.value
            Action.ANSWER -> return
        }
        if (!ActionPolicy.isHttps(url)) {
            status.text = "Adresse abgelehnt."
            return
        }
        pending = AlertDialog.Builder(this)
            .setTitle("Aktion freigeben?")
            .setMessage(url + "\n\nDer Browser sendet diese Anfrage an den angegebenen Webdienst.")
            .setNegativeButton("Abbrechen") { _, _ -> status.text = "Abgebrochen." }
            .setPositiveButton("Öffnen") { _, _ ->
                if (ticket == generation) {
                    browser.loadUrl(url)
                    status.text = "Freigegebene Browseraktion gestartet."
                }
            }.show()
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun stop() {
        generation++
        pending?.dismiss()
        pending = null
        browser.stopLoading()
        browser.loadUrl("about:blank")
        status.text = "Gestoppt. Neuer Auftrag erforderlich."
    }

    private fun voice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.GERMANY.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Auftrag für MOE Agent")
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, 100)
        } catch (_: Exception) {
            status.text = "Keine Spracherkennung verfügbar. Bitte tippen."
        }
    }

    @Deprecated("Prototype uses system speech activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100 && resultCode == RESULT_OK) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (text != null) task.setText(text)
        }
    }

    override fun onDestroy() {
        generation++
        pending?.dismiss()
        if (::browser.isInitialized) {
            browser.stopLoading()
            (browser.parent as? LinearLayout)?.removeView(browser)
            browser.destroy()
        }
        super.onDestroy()
    }
}
