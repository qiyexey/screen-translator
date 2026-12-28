package com.hunter.screentranslator.ui

import android.content.Context
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/** Offline typesetter only. The document is generated from allowed SAX events, never loaded by URI. */
internal class EpubSheetView(context: Context) : WebView(context) {
    private var showing = -1
    private var position = 0f
    private var loading = false

    init {
        settings.apply {
            javaScriptEnabled = false
            allowContentAccess = false
            allowFileAccess = false
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            builtInZoomControls = true
            displayZoomControls = false
            defaultFontSize = 18
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun onPageFinished(view: WebView, url: String) {
                if (showing == -1) return
                post {
                    if (showing != -1) {
                        scrollTo(0, (position * scrollRange()).toInt())
                        loading = false
                    }
                }
            }
        }
    }

    private fun scrollRange() = (computeVerticalScrollRange() - height).coerceAtLeast(1)

    fun resetPage() {
        showing = -1
        loading = false
        position = 0f
        stopLoading()
        loadUrl("about:blank")
    }

    fun show(mode: Int, html: String) {
        if (mode == showing) return
        if (showing != -1 && !loading) position = (scrollY.toFloat() / scrollRange()).coerceIn(0f, 1f)
        showing = mode
        loading = true
        loadData(Base64.encodeToString(html.toByteArray(), Base64.NO_WRAP), "text/html;charset=utf-8", "base64")
    }
}
