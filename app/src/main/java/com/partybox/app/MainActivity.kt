
package com.partybox.app

import android.app.Activity
import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.view.Display
import android.view.WindowManager

import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.cio.CIO
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.response.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import io.ktor.http.ContentType

import java.net.NetworkInterface
import java.net.Inet4Address
import java.util.Collections
import java.util.concurrent.CopyOnWriteArraySet

class MainActivity : Activity() {

    // CORRECCIÓN: ahora usamos EmbeddedServer.
    private var server: EmbeddedServer<*, *>? = null

    private lateinit var displayManager: DisplayManager
    private var externalPresentation: GamePresentation? = null
    private lateinit var mainWebView: WebView

    private val displayListener = object : DisplayManager.DisplayListener {

        override fun onDisplayAdded(displayId: Int) {
            refreshExternalDisplay()
        }

        override fun onDisplayRemoved(displayId: Int) {
            if (externalPresentation?.display?.displayId == displayId) {
                externalPresentation?.dismiss()
                externalPresentation = null
            }
        }

        override fun onDisplayChanged(displayId: Int) {
            refreshExternalDisplay()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        displayManager =
            getSystemService(Context.DISPLAY_SERVICE) as DisplayManager

        displayManager.registerDisplayListener(displayListener, null)

        mainWebView = createWebView()

        setContentView(mainWebView)

        startLanServer()

        mainWebView.loadUrl("http://127.0.0.1:8080/?mode=host")

        refreshExternalDisplay()
    }

    private fun createWebView(): WebView {
        return WebView(this).apply {

            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false

            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()

            addJavascriptInterface(PartyBoxBridge(), "PartyBox")
        }
    }

    private fun startLanServer() {

        val peers = CopyOnWriteArraySet<DefaultWebSocketServerSession>()

        val pageBytes = assets.open("index.html").use {
            it.readBytes()
        }

        server = embeddedServer(
            CIO,
            host = "0.0.0.0",
            port = 8080
        ) {

            install(WebSockets)

            routing {

                get("/") {
                    call.respondBytes(
                        pageBytes,
                        ContentType.Text.Html
                    )
                }

                webSocket("/ws") {

                    peers.add(this)

                    try {
                        for (frame in incoming) {

                            if (frame is Frame.Text) {

                                val message = frame.readText()

                                peers.forEach { peer ->

                                    if (peer != this) {
                                        try {
                                            peer.send(Frame.Text(message))
                                        } catch (_: Exception) {
                                        }
                                    }
                                }

                                try {
                                    send(Frame.Text(message))
                                } catch (_: Exception) {
                                }
                            }
                        }

                    } finally {
                        peers.remove(this)
                    }
                }

                get("/health") {
                    call.respondText("PartyBox OK")
                }
            }

        }.start(wait = false)
    }

    inner class PartyBoxBridge {

        @JavascriptInterface
        fun getLanUrl(): String {
            return "http://${getLanIp()}:8080"
        }

        @JavascriptInterface
        fun activateExternal() {
            runOnUiThread {
                refreshExternalDisplay(force = true)
            }
        }

        @JavascriptInterface
        fun hasExternal(): Boolean {
            return displayManager.displays.any {
                it.displayId != Display.DEFAULT_DISPLAY &&
                (it.flags and Display.FLAG_PRESENTATION) != 0
            }
        }
    }

    private fun getLanIp(): String {

        try {

            val interfaces =
                Collections.list(NetworkInterface.getNetworkInterfaces())
                    .sortedBy { networkInterface ->

                        when {
                            networkInterface.name.startsWith("wlan") -> 0
                            networkInterface.name.startsWith("ap") -> 1
                            networkInterface.name.contains(
                                "wifi",
                                ignoreCase = true
                            ) -> 2
                            else -> 3
                        }
                    }

            for (networkInterface in interfaces) {

                val addresses =
                    Collections.list(networkInterface.inetAddresses)

                for (address in addresses) {

                    if (!address.isLoopbackAddress &&
                        address is Inet4Address
                    ) {

                        val value = address.hostAddress ?: continue

                        if (
                            value.startsWith("192.168.") ||
                            value.startsWith("10.") ||
                            value.startsWith("172.")
                        ) {
                            return value
                        }
                    }
                }
            }

        } catch (_: Exception) {
        }

        return "IP-DEL-TELEFONO"
    }

    private fun refreshExternalDisplay(force: Boolean = false) {

        val target = displayManager.displays.firstOrNull {

            it.displayId != Display.DEFAULT_DISPLAY &&
            (it.flags and Display.FLAG_PRESENTATION) != 0
        }

        if (target == null) {

            externalPresentation?.dismiss()
            externalPresentation = null

            return
        }

        if (externalPresentation?.display?.displayId == target.displayId) {
            return
        }

        externalPresentation?.dismiss()

        externalPresentation = GamePresentation(
            this,
            target
        ).also {
            it.show()
        }
    }

    override fun onDestroy() {

        displayManager.unregisterDisplayListener(displayListener)

        externalPresentation?.dismiss()

        server?.stop(
            gracePeriodMillis = 500,
            timeoutMillis = 1000
        )

        mainWebView.destroy()

        super.onDestroy()
    }

    private class GamePresentation(
        context: Context,
        display: Display
    ) : Presentation(context, display) {

        override fun onCreate(savedInstanceState: Bundle?) {

            super.onCreate(savedInstanceState)

            val web = WebView(context)

            web.settings.javaScriptEnabled = true
            web.settings.domStorageEnabled = true

            web.webViewClient = WebViewClient()

            setContentView(web)

            web.loadUrl("http://127.0.0.1:8080/?mode=display")
        }
    }
}
