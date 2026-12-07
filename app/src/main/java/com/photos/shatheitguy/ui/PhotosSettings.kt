package com.photos.shatheitguy.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

object PrefKeys {
    const val Memories = "showMemories"
    const val Featured = "showFeatured"
    const val ShowHidden = "showHiddenAlbum"
    const val Passcode = "requirePasscode"
    const val AspectGrid = "aspectGrid"
    const val CleanShare = "cleanShare"
}

/** The ••• button at the top right of Albums. */
@Composable
fun AlbumsMoreButton() {
    val nav = LocalNav.current
    val c = LocalIos.current
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(44.dp).shadow(8.dp, CircleShape, clip = false).clip(CircleShape)
                .background(if (c.dark) Color(0xF22A2A2D) else Color(0xF8FFFFFF))
                .border(0.5.dp, if (c.dark) Color(0x26FFFFFF) else Color(0x14000000), CircleShape)
                .tap { open = true },
            contentAlignment = Alignment.Center,
        ) {
            Icon(IosIcons.More, null, tint = c.label, modifier = Modifier.size(22.dp))
        }
        val updates = LocalUpdates.current
        IosDropdown(
            open, { open = false },
            listOf(
                Triple("Settings", IosIcons.Sliders) { nav.push(Route.Settings()) },
                Triple("Check for Updates", IosIcons.Download) { updates.checkNow("Photos") },
            ),
        )
    }
}

@Composable
fun PhotosSettingsScreen(about: Boolean, onBack: () -> Unit) {
    val prefs = AppPrefs.get(LocalContext.current)
    val actions = LocalActions.current
    val resume = LocalStore.current.resumeTick
    var mediaAccess by remember { mutableStateOf(actions.canManageMedia()) }
    LaunchedEffect(resume) { mediaAccess = actions.canManageMedia() }
    SettingsPage("Settings", onBack, scrollToEnd = about) {
        item {
            SettingsGroup(header = "Appearance") { AppearanceRow(prefs) }
        }
        item {
            SettingsGroup(header = "Albums & Grid", footer = "Aspect Ratio Grid shows whole photos instead of square crops.") {
                val islandCtx = androidx.compose.ui.platform.LocalContext.current
                var island by remember { mutableStateOf(Island.enabled(islandCtx) && Island.allowed(islandCtx)) }
                SettingsToggle("Camera Island", island) { Island.setEnabled(islandCtx, it); island = it }
                SettingsToggle("Show Memories", prefs.flag(PrefKeys.Memories, true)) { prefs.setFlag(PrefKeys.Memories, it) }
                SettingsToggle("Show Featured Photos", prefs.flag(PrefKeys.Featured, true)) { prefs.setFlag(PrefKeys.Featured, it) }
                SettingsToggle("Aspect Ratio Grid", prefs.flag(PrefKeys.AspectGrid, false), last = true) { prefs.setFlag(PrefKeys.AspectGrid, it) }
            }
        }
        item { AppLockSettings("Photos") }
        item {
            SettingsGroup(
                header = "Privacy",
                footer = "When Use Passcode is on, opening Hidden and Recently Deleted asks for your phone's PIN, pattern or fingerprint. " +
                    "Remove Metadata When Sharing sends photos without their location and camera details; your originals aren't changed.",
            ) {
                SettingsToggle("Show Hidden Album", prefs.flag(PrefKeys.ShowHidden, true)) { prefs.setFlag(PrefKeys.ShowHidden, it) }
                SettingsToggle("Use Passcode", prefs.flag(PrefKeys.Passcode, true)) { prefs.setFlag(PrefKeys.Passcode, it) }
                SettingsToggle("Remove Metadata When Sharing", prefs.flag(PrefKeys.CleanShare, true), last = true) { prefs.setFlag(PrefKeys.CleanShare, it) }
            }
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            item {
                SettingsGroup(
                    header = "Deleting",
                    footer = "Deletes and recovers straight away, without Android's extra “Allow” prompt. Photos still asks you to confirm first.",
                ) {
                    SettingsToggle("Delete Without Asking", mediaAccess, last = true) { actions.openMediaAccess() }
                }
            }
        }
        commonSettings("Photos", prefs)
    }
}

/** Lock the app with the phone's fingerprint, face, PIN, pattern or password. */
@Composable
fun AppLockSettings(app: String) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val act = remember {
        var c: android.content.Context? = ctx
        while (c is android.content.ContextWrapper && c !is android.app.Activity) c = c.baseContext
        c as? android.app.Activity
    }
    var on by remember { mutableStateOf(com.photos.shatheitguy.AppLock.enabled(ctx)) }
    var after by remember { mutableStateOf(com.photos.shatheitguy.AppLock.after(ctx)) }
    val available = remember { com.photos.shatheitguy.AppLock.available(ctx) }
    SettingsGroup(
        header = "App Lock",
        footer = if (!available) "Set up a fingerprint, face unlock, PIN, pattern or password in your phone's settings to use App Lock."
        else "$app asks for your fingerprint, face, PIN, pattern or password when you open it.",
    ) {
        SettingsToggle("Lock $app", on, last = !on) { want ->
            if (!available) {
                android.widget.Toast.makeText(ctx, "Set up a screen lock in your phone's settings first.", android.widget.Toast.LENGTH_SHORT).show()
                return@SettingsToggle
            }
            val a = act ?: return@SettingsToggle
            com.photos.shatheitguy.AppLock.setEnabled(a, want) { ok -> if (ok) on = want }
        }
        if (on) {
            com.photos.shatheitguy.AppLock.After.entries.forEachIndexed { i, opt ->
                SettingsRow(
                    opt.label, chevron = false,
                    last = i == com.photos.shatheitguy.AppLock.After.entries.lastIndex,
                    trailing = { if (after == opt) Text("✓", fontSize = 17.sp, color = systemAccent()) },
                ) {
                    after = opt
                    com.photos.shatheitguy.AppLock.setAfter(ctx, opt)
                }
            }
        }
    }
}
