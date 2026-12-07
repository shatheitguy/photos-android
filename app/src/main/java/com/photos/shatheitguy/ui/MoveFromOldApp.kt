package com.photos.shatheitguy.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Photos was published as com.photos.gallery up to 1.0.7. Its updater installs this app (a new package)
 * next to it, so this offers to remove the old copy. Your files and photos belong to the phone, not
 * the app, so nothing is lost.
 */
object OldApp {
    const val Package = "com.photos.gallery"

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(Package, 0) }.isSuccess

    fun uninstall(ctx: Context) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$Package"))) }
    }
}

@Composable
fun MoveFromOldApp() {
    val ctx = LocalContext.current
    var old by remember { mutableStateOf(OldApp.installed(ctx)) }
    var later by rememberSaveable { mutableStateOf(false) }
    // Follow along while the uninstall dialog is open.
    LaunchedEffect(old) {
        while (old) { delay(1500); old = OldApp.installed(ctx) }
    }
    if (!old || later) return
    ConfirmDialog(
        "Remove the Old Photos App",
        "This is the new Photos app. Remove the old copy so there's only one Photos on your home screen. Nothing on your phone is deleted.",
        "Remove", destructive = true,
        onDismiss = { later = true },
    ) { OldApp.uninstall(ctx) }
}

@Composable
private fun ConfirmDialog(title: String, message: String, confirm: String, destructive: Boolean = true, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val c = LocalIos.current
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (c.dark) androidx.compose.ui.graphics.Color(0xFF2C2C2E) else androidx.compose.ui.graphics.Color(0xFFF2F2F7),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
        title = { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = c.label) },
        text = { Text(message, fontSize = 14.sp, color = c.secondary) },
        confirmButton = {
            Text(
                confirm, color = if (destructive) c.red else c.label, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.tap(onClick = onConfirm).padding(10.dp),
            )
        },
        dismissButton = {
            Text("Cancel", color = c.label, fontSize = 17.sp, modifier = Modifier.tap(onClick = onDismiss).padding(10.dp))
        },
    )
}
