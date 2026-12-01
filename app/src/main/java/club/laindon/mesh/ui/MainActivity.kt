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
            locationWanted = locationNeeded() && missingLocation().isNotEmpty()
            startMeshIfWanted()
        }

    /**
     * Location is asked for on its own, never in the first-run block, and only on a device where
     * a scan would otherwise find nothing. See [locationNeeded].
     */
    private val locationLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            locationWanted = locationNeeded() && missingLocation().isNotEmpty()
        }

    /** Drives the one explained prompt on the Me screen, so granting it makes the prompt go. */
    private var locationWanted by mutableStateOf(false)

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
                    onRequestPermissions = { permissionLauncher.launch(permissionsToAsk()) },
                    onBatterySettings = { openBatterySettings() },
                    locationWanted = locationWanted,
                    onRequestLocation = { locationLauncher.launch(missingLocation()) },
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
        locationWanted = locationNeeded() && missingLocation().isNotEmpty()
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
     * permissions from 12, Wi-Fi neighbour awareness from 13, and notifications from 13.
     *
     * **Location is deliberately not in here.** On an old Android a scan does need it, but asking
     * for it in the first-run block put "allow location" in front of someone who had just been
     * told the app never asks where they are, which is the fastest way to lose their trust. It is
     * asked for on its own, where the Me screen can explain it, and only on the devices that
     * cannot scan without it. The app never asks where the phone is either way.
     */
    private fun requiredPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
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
     * Whether a location permission would buy this device anything, which is the only reason to
     * put the question to anybody.
     *
     *  - **Android 13 and newer: never.** `NEARBY_WIFI_DEVICES` and `BLUETOOTH_SCAN` carry
     *    `neverForLocation`, and the manifest caps both location entries at API 32, so the
     *    permissions are not in the installed package and could not be granted if we asked.
     *  - **Android 12 and older with Play services:** Nearby Connections documents fine location
     *    as required up to API 32, and does nothing without it.
     *  - **Android 12 itself, with no Play services:** not needed. `BleCallerTransport` scans
     *    under `BLUETOOTH_SCAN` with `neverForLocation`, so such a device is never asked — which
     *    is the case the old blanket rule got wrong.
     *  - **Android 11 and older:** needed either way, because below API 31 the BLE scan API
     *    itself reports nothing without it. That is the Fire tablet.
     */
    private fun locationNeeded(): Boolean = when {
        Build.VERSION.SDK_INT > Build.VERSION_CODES.S_V2 -> false
        NearbyTransport.isAvailable(this) -> true
        else -> Build.VERSION.SDK_INT < Build.VERSION_CODES.S
    }

    /**
     * Fine only: granting it covers coarse, and coarse on its own is not enough for a BLE scan
     * from API 29. The manifest still declares coarse, which is what Nearby asks for below that.
     */
    private fun missingLocation(): Array<String> = listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        .toTypedArray()

    /**
     * What the Permissions button on the Me screen asks for: the standard set, and location too
     * where it is needed, since pressing a button marked Permissions is asking to be asked. On an
     * old device the standard set is empty, so without this the button would do nothing at all.
     */
    private fun permissionsToAsk(): Array<String> =
        if (locationNeeded()) missingPermissions() + missingLocation() else missingPermissions()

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
    locationWanted: Boolean,
    onRequestLocation: () -> Unit,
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
                locationWanted = locationWanted,
                onRequestLocation = onRequestLocation,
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
