package com.fraypad.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

class MainActivity : ComponentActivity() {
    private var pendingExportContent: String? = null
    private var pendingExportCallback: ((Boolean) -> Unit)? = null
    private var pendingImportCallback: ((String?) -> Unit)? = null

    private val createDocLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val content = pendingExportContent
        val cb = pendingExportCallback
        pendingExportContent = null
        pendingExportCallback = null
        if (uri == null || content == null) {
            cb?.invoke(false)
            return@registerForActivityResult
        }
        val ok = runCatching {
            contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
        }.isSuccess
        cb?.invoke(ok)
    }

    private val openDocLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        val cb = pendingImportCallback
        pendingImportCallback = null
        if (uri == null) {
            cb?.invoke(null)
            return@registerForActivityResult
        }
        val text = runCatching {
            contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
        cb?.invoke(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        AndroidContextHolder.appContext = applicationContext
        AndroidContextHolder.launchExport = { name, content, cb ->
            pendingExportContent = content
            pendingExportCallback = cb
            createDocLauncher.launch(name)
        }
        AndroidContextHolder.launchImport = { cb ->
            pendingImportCallback = cb
            openDocLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
        }

        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        runCatching {
            WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }

        setContent {
            App()
        }
    }

    override fun onPause() {
        super.onPause()
        AndroidContextHolder.onPause?.invoke()
    }

    override fun onResume() {
        super.onResume()
        AndroidContextHolder.onResume?.invoke()
    }
}
