package com.photos.shatheitguy

import android.content.ContentUris
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.photos.shatheitguy.ui.accessLevel
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import com.photos.shatheitguy.data.PhotosStore
import com.photos.shatheitguy.ui.ExternalViewer
import com.photos.shatheitguy.ui.LocalStore
import com.photos.shatheitguy.ui.PhotosRoot
import com.photos.shatheitguy.ui.PhotosTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.isNavigationBarContrastEnforced = false
        useHighRefreshRate()
        val store = PhotosStore.get(this)
        val viewUri = if (intent?.action == Intent.ACTION_VIEW) intent.data else null
        val viewType = intent?.type ?: viewUri?.let { contentResolver.getType(it) } ?: ""
        setContent {
            PhotosTheme {
                AppLockGate {
                CompositionLocalProvider(LocalStore provides store) {
                    var fallback by remember { mutableStateOf(false) }
                    val mediaId = viewUri?.takeIf { it.authority == MediaStore.AUTHORITY }
                        ?.let { runCatching { ContentUris.parseId(it) }.getOrNull() }?.takeIf { it >= 0 }
                    when {
                        viewUri == null -> PhotosRoot(store)
                        mediaId != null && !fallback && accessLevel(this) > 0 ->
                            PhotosRoot(store, mediaId, viewUri, onOpenFailed = { fallback = true }, onOpenedClosed = { finish() })
                        else -> ExternalViewer(viewUri, viewType) { finish() }
                    }
                }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        AppLock.onStart(this)
    }

    override fun onStop() {
        super.onStop()
        AppLock.onStop()
    }

    override fun onResume() {
        super.onResume()
        useHighRefreshRate()
        PhotosStore.get(this).resumeTick++
    }

}
