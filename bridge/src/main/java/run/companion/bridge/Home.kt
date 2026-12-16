package run.companion.bridge

import android.Manifest
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class Home : ComponentActivity() {
    private var revision by mutableIntStateOf(0)
    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> revision++ }
    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) {
            val prefs = Updates.prefs(this)
            val previous = prefs.getString("folder", null)
            try {
                contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                prefs.edit().putString("folder", tree.toString()).apply()
                if (previous != null && previous != tree.toString()) runCatching {
                    contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } catch (_: SecurityException) {
                Updates.status(this, "Android did not grant folder access. Choose the Taildrop folder again.")
            }
        }
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { revision++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Updates.prefs(this).registerOnSharedPreferenceChangeListener(changed)
        setContent {
            val prefs = Updates.prefs(this)
            val state = remember(revision) {
                ViewState(prefs.getString("folder", null), packageManager.canRequestPackageInstalls(),
                    prefs.getBoolean("auto", false), prefs.getString("status", null),
                    prefs.getInt("review", -1) >= 0)
            }
            var checking by remember { mutableStateOf(false) }
            val scheme = if (isSystemInDarkTheme()) darkColorScheme(primary = Color(0xffb3ed75))
                else lightColorScheme(primary = Color(0xff365e17))
            MaterialTheme(colorScheme = scheme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Stride Bridge", style = MaterialTheme.typography.headlineLarge)
                        val versions = remember(revision) {
                            val bridge = packageManager.getPackageInfo(packageName, 0).versionName
                            val stride = try {
                                val name = packageManager.getPackageInfo(BridgeInstaller.STRIDE, 0).versionName
                                val installer = packageManager.getInstallSourceInfo(BridgeInstaller.STRIDE).installingPackageName
                                if (installer == packageName) "$name · installed by Stride Bridge" else name
                            } catch (_: PackageManager.NameNotFoundException) { "Not installed" }
                            "Bridge $bridge\nStride R&D $stride"
                        }
                        Text(versions)
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("Taildrop folder", style = MaterialTheme.typography.titleMedium)
                                val path = state.folder?.let { DocumentsContract.getTreeDocumentId(Uri.parse(it)).substringAfter(':') }
                                Text(path ?: "Choose the same Download/Stride folder you gave Tailscale.")
                                OutlinedButton(onClick = { folderPicker.launch(state.folder?.let(Uri::parse)) }) {
                                    Text(if (path == null) "Choose folder" else "Change folder")
                                }
                            }
                        }
                        if (!state.canInstall) Button(onClick = {
                            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                        }) { Text("Allow installs from this app") }
                        val ready = state.folder != null && state.canInstall
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text("Automatic updates", style = MaterialTheme.typography.titleMedium)
                                Text("Check while the phone is charging and idle.")
                            }
                            Switch(state.auto, enabled = ready || state.auto, onCheckedChange = {
                                Updates.schedule(this@Home, it)
                                if (it && Build.VERSION.SDK_INT >= 33 &&
                                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            })
                        }
                        if (state.review) Button(onClick = { reviewUpdate(this@Home) }) { Text("Review update") }
                        else Button(enabled = ready && !checking, onClick = {
                            checking = true
                            Updates.check(applicationContext) { checking = false }
                        }) { Text(if (checking) "Checking…" else "Check now") }
                        state.status?.let { Text(it) }
                    }
                }
            }
        }
    }
    override fun onResume() { super.onResume(); revision++ }
    override fun onDestroy() {
        Updates.prefs(this).unregisterOnSharedPreferenceChangeListener(changed)
        super.onDestroy()
    }
    private data class ViewState(val folder: String?, val canInstall: Boolean, val auto: Boolean,
        val status: String?, val review: Boolean)
}
