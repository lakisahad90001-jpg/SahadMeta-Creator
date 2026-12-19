package com.sahad.metacreator

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

object WebViewFactory {
    @SuppressLint("SetJavaScriptEnabled")
    fun create(ctx: Context): WebView = WebView(ctx).apply {
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            userAgentString = Config.MOBILE_UA
            loadWithOverviewMode = true
            useWideViewPort = true
            layoutAlgorithm = WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            textZoom = 85
            setSupportZoom(true)
            builtInZoomControls = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = true
            allowContentAccess = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        setBackgroundColor(0xFF0B1120.toInt())

        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                val cb = callback ?: return false
                val selfie = SelfieStore.uri(ctx)
                if (selfie != null) cb.onReceiveValue(arrayOf(selfie))
                else cb.onReceiveValue(null)
                return true
            }
        }

        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.let { applyResponsiveFit(it) }
            }
            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) Logger.log("⚠️ Net error: ${error?.description}")
            }
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Logger.log("⚠️ WebView renderer reset (low RAM)")
                (view?.parent as? ViewGroup)?.removeView(view)
                runCatching { view?.destroy() }
                return true
            }
        }
    }

    fun applyResponsiveFit(wv: WebView) {
        val density = wv.resources.displayMetrics.density
        val widthDp = wv.width / density
        val mini = widthDp in 1f..270f
        val vpContent = if (mini) {
            "width=420, initial-scale=0.43, maximum-scale=2.0, user-scalable=yes"
        } else {
            "width=device-width, initial-scale=1.0, maximum-scale=2.0, user-scalable=yes"
        }
        wv.evaluateJavascript(
            """
            (function(){
              if(!document.head) return;
              var m=document.querySelector('meta[name=viewport]');
              if(!m){m=document.createElement('meta');m.name='viewport';document.head.appendChild(m);}
              m.setAttribute('content','$vpContent');
            })();
            """.trimIndent(),
            null
        )
    }

    fun clearData(web: WebView?) {
        runCatching {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        }
        runCatching { web?.clearCache(true) }
        runCatching { web?.clearHistory() }
        runCatching { web?.clearFormData() }
        runCatching { WebStorageCleaner.wipe() }
    }
}
