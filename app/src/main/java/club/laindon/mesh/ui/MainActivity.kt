package club.laindon.mesh.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.laindon.mesh.art.Art
import club.laindon.mesh.core.Prefs
import club.laindon.mesh.service.MeshService
import club.laindon.mesh.service.MeshState
import club.laindon.mesh.transport.NearbyTransport
import club.laindon.mesh.util.MeshLog
import com.journeyapps.barcodescanner.ScanContract

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            askingPermissions = false
            startMeshIfWanted()
        }

    private val vm: MeshViewModel by viewModels()

    /** Here, not in the screen: this activity can be recreated while the camera is in front. */
    private val scanLauncher = registerForActivityResult(ScanContract()) { result ->
        val code = result.contents
        if (code != null) vm.addContact(code) else ScanActivity.problem(result)?.let(vm::say)
    }

    /** The first-run prompt is up: the mesh waits for the answer rather than failing behind it. */
    private var askingPermissions = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SubspaceTheme {
                MeshRoot(
                    vm = vm,
                    onScan = { scanLauncher.launch(ScanActivity.options()) },
                    onRequestPermissions = { permissionLauncher.launch(missingPermissions()) },
                    onBatterySettings = { openBatterySettings() },
                )
            }
        }
        if (missingPermissions().isNotEmpty()) {
            askingPermissions = true
            permissionLauncher.launch(missingPermissions())
        }
    }

    override fun onResume() {
        super.onResume()
        startMeshIfWanted()
    }

    /**
     * Opening the app starts the mesh, unless the user has pressed Stop. It starts even if a
     * permission was refused: the transports keep retrying and the status line says what is wrong.
     */
    private fun startMeshIfWanted() {
        if (askingPermissions || MeshState.running.value || !Prefs(this).serviceEnabled) return
        // Can be refused if the app is no longer in front; the next onResume tries again.
        runCatching { MeshService.start(this) }
            .onFailure { MeshLog.w("MainActivity", "could not start the mesh", it) }
    }

    /**
     * Nearby needs different permissions on every Android generation: Bluetooth runtime
     * permissions from 12, Wi-Fi neighbour awareness from 13, and plain location before that
     * because scanning used to imply it. The app never asks where the phone is.
     */
    private fun requiredPermissions(): List<String> = buildList {
        // Location and scanning belong to Nearby alone. Where there is no Google Play services
        // there is no Nearby, and this device only ever answers a PC hub, so do not ask: it
        // would be asking for something the app could not use.
        val nearby = NearbyTransport.isAvailable(this@MainActivity)
        if (nearby && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (nearby) add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun missingPermissions(): Array<String> = requiredPermissions()
        .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        .toTypedArray()

    /**
     * Sends the user to the battery screen rather than firing
     * ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS: Play policy restricts which apps may ask
     * directly, and this way works on every brand, including the ones that ignore the standard
     * setting entirely (see dontkillmyapp.com).
     */
    private fun openBatterySettings() {
        val direct = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        runCatching { startActivity(direct) }
    }
}

private enum class Tab(val label: String) { INBOX("Inbox"), WRITE("Write"), BOARD("Board"), ME("Me") }

@Composable
private fun MeshRoot(
    vm: MeshViewModel,
    onScan: () -> Unit,
    onRequestPermissions: () -> Unit,
    onBatterySettings: () -> Unit,
) {
    var tab by remember { mutableStateOf(Tab.INBOX) }
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsStateWithLifecycle()
    val inbox by vm.inbox.collectAsStateWithLifecycle()
    val notices by vm.notices.collectAsStateWithLifecycle()
    val newMail = remember(inbox) { inbox.count { it.readAt == null } }
    val newNotices = remember(notices) { notices.count { it.readAt == null } }

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            vm.clearToast()
        }
    }

    ReplyDialog(vm)

    Scaffold(
        // Covered by the About screen, so not there for a screen reader either.
        modifier = if (vm.about) Modifier.clearAndSetSemantics { } else Modifier,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = {
                            val unread = when (entry) {
                                Tab.INBOX -> newMail
                                Tab.BOARD -> newNotices
                                else -> 0
                            }
                            BadgedBox(badge = { if (unread > 0) UnreadBadge(unread) }) {
                                Glyph(iconFor(entry), size = 24.dp, tint = LocalContentColor.current)
                            }
                        },
                        label = { Text(entry.label) },
                    )
                }
            }
        },
    ) { padding ->
        val inner = Modifier.padding(padding)
        when (tab) {
            Tab.INBOX -> InboxScreen(vm, inner)
            Tab.WRITE -> WriteScreen(vm, onScan, inner)
            Tab.BOARD -> BoardScreen(vm, inner)
            Tab.ME -> MeScreen(
                vm = vm,
                modifier = inner,
                onStart = { MeshService.start(it) },
                onStop = { MeshService.stop(it) },
                onHotspot = { context, on -> MeshService.hotspot(context, on) },
                onRequestPermissions = onRequestPermissions,
                onBatterySettings = onBatterySettings,
            )
        }
    }

    if (vm.about) AboutScreen(vm) { vm.about = false }
}

@Composable
private fun UnreadBadge(count: Int) = Badge(
    Modifier.semantics { contentDescription = "$count unread" },
    containerColor = MaterialTheme.colorScheme.primary,
    contentColor = MaterialTheme.colorScheme.onPrimary,
) { Text(if (count > 99) "99+" else count.toString()) }

private fun iconFor(tab: Tab) = when (tab) {
    Tab.INBOX -> Art.MAIL
    Tab.WRITE -> Art.PEN
    Tab.BOARD -> Art.BOARD
    Tab.ME -> Art.PERSON
}
