package dev.perflab.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.perflab.diag.Facts
import dev.perflab.engine.Engine
import dev.perflab.engine.Fix
import dev.perflab.engine.VerdictEngine
import dev.perflab.privileged.Privileged
import dev.perflab.privileged.ShizukuState

const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
const val SHIZUKU_START_CMD = "adb shell sh /storage/emulated/0/Android/data/$SHIZUKU_PKG/start.sh"

/** Step-by-step setup that always shows the one thing to do next. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShizukuGuide(f: Facts, shizuku: ShizukuState, loading: Boolean, vm: MainViewModel) {
    val ctx = LocalContext.current
    val clip = LocalClipboardManager.current
    var resumes by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumes++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val installed = remember(shizuku to resumes) { runCatching { ctx.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true }.getOrDefault(false) }
    val usbOnly = VerdictEngine.securityFinding(f).fix == Fix.PERMANENT
    val step = when {
        !installed -> 1
        shizuku == ShizukuState.NOT_RUNNING -> 2
        shizuku == ShizukuState.NO_PERMISSION -> 3
        else -> 4
    }
    var showSafety by rememberSaveable { mutableStateOf(false) }
    var wifi by rememberSaveable { mutableStateOf(false) }

    SectionCard("Start here: unlock the full diagnosis") {
        Text("The causes that matter (background activity, storage maintenance, uncompiled apps, battery limiting) are hidden from normal apps. A free helper app, Shizuku, lets this app read them. One-time setup ≈ 10 minutes; after each phone restart only step 2 again.",
            style = MaterialTheme.typography.bodySmall)
        if (!f.usageAccess) {
            Spacer(Modifier.size(4.dp))
            Text("Also recommended (no Shizuku needed): Usage Access, so the app knows how much you use each app.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(onClick = { Intents.open(ctx, Engine.T.usageAccess) }) { Text("Grant Usage Access") }
        }
        Spacer(Modifier.size(8.dp))

        GuideStep(1, "Install Shizuku", step) {
            Text("Free and open source, from Google Play (developer: RikkaApps).", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { open(ctx, "market://details?id=$SHIZUKU_PKG", "https://play.google.com/store/apps/details?id=$SHIZUKU_PKG") }) { Text("Get Shizuku on Google Play") }
        }

        GuideStep(2, "Start Shizuku", step) {
            Text("a) Turn on Developer options: About phone ▸ Software information ▸ tap 'Build number' 7 times.", style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { settings(ctx, Settings.ACTION_DEVICE_INFO_SETTINGS) }) { Text("Open About phone") }
                OutlinedButton(onClick = { settings(ctx, Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }) { Text("Open Developer options") }
            }
            if (usbOnly) Text("⚠ Your security patch (${f.securityPatch.ifBlank { "unknown" }}) has a Wireless-debugging flaw (CVE-2026-0073). Use the USB way below and keep Wireless debugging OFF.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            if (!usbOnly) Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { wifi = false }) { Text(if (!wifi) "● With a computer (USB)" else "○ With a computer (USB)") }
                TextButton(onClick = { wifi = true }) { Text(if (wifi) "● Without a computer (Wi-Fi)" else "○ Without a computer (Wi-Fi)") }
            }
            if (usbOnly || !wifi) {
                Text("b) Developer options ▸ turn on 'USB debugging'.\n" +
                    "c) On a computer, download Google's 'SDK Platform-Tools' (developer.android.com/tools/releases/platform-tools) and unzip it.\n" +
                    "d) Connect the phone by cable; on the phone tap 'Allow USB debugging'.\n" +
                    "e) Open a terminal in the platform-tools folder (Windows: type cmd in the folder's address bar) and run:",
                    style = MaterialTheme.typography.bodySmall)
                Text(SHIZUKU_START_CMD, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 4.dp))
                Text("(Mac/Linux: ./adb instead of adb.) If it says 'No such file', open Shizuku once and run it again.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { clip.setText(AnnotatedString(SHIZUKU_START_CMD)) }) { Text("Copy command") }
                Text("f) When Shizuku says 'Shizuku is running', unplug the cable and come back here.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("b) Connect to Wi-Fi.\n" +
                    "c) In Shizuku tap 'Start via Wireless debugging' ▸ 'Pairing' and allow its notification.\n" +
                    "d) Developer options ▸ Wireless debugging ▸ ON ▸ 'Pair device with pairing code'.\n" +
                    "e) Type the 6-digit code into Shizuku's notification, then tap 'Start' in Shizuku.\n" +
                    "f) Come back here. Afterwards you may turn Wireless debugging off.",
                    style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = { Intents.open(ctx, Engine.T.shizukuApp) }) { Text("Open Shizuku") }
        }

        GuideStep(3, "Allow this app", step) {
            Text("Shizuku asks once whether this app may use it. Tap 'Allow'.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { Privileged.requestPermission() }) { Text("Allow access") }
        }

        GuideStep(4, "Run the diagnosis", step) {
            Text(if (loading) "Analysing… (10–30 s)" else "Reads the hidden diagnostics and rebuilds the verdict and your plan.", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { vm.refresh() }, enabled = !loading) { Text("Run full diagnosis") }
        }

        Spacer(Modifier.size(4.dp))
        Text(if (showSafety) "▾ Is this safe?" else "▸ Is this safe?", Modifier.clickable { showSafety = !showSafety }.padding(vertical = 4.dp),
            fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
        if (showSafety) Text(
            "• Shizuku is not root. It gives the same access as a USB cable to a computer, only to apps you allow.\n" +
                "• It can read system diagnostics, run Android's own maintenance jobs and change settings. It cannot read other apps' private data (messages, photos inside apps, passwords).\n" +
                "• This app never changes anything without asking you, and every change can be undone (Reports ▸ change history).\n" +
                "• Shizuku switches itself off at every restart.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun GuideStep(n: Int, title: String, current: Int, body: @Composable () -> Unit) {
    val done = n < current
    val active = n == current
    val color = when { done -> Color(0xFF2E7D32); active -> MaterialTheme.colorScheme.primary; else -> Color(0xFF9E9E9E) }
    Column(Modifier.padding(vertical = 4.dp)) {
        Text((if (done) "✓ " else "$n. ") + title + if (done) " – done" else "", fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, color = color)
        if (active) Column(Modifier.padding(start = 12.dp, top = 2.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { body() }
    }
}

@Composable
private fun <T> remember(key: Any?, calc: () -> T): T = androidx.compose.runtime.remember(key) { calc() }

private fun settings(ctx: android.content.Context, action: String) =
    runCatching { ctx.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .recoverCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

private fun open(ctx: android.content.Context, vararg uris: String) {
    for (u in uris) if (runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
}
