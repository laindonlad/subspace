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
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Icon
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import club.laindon.mesh.service.MeshService

class MainActivity : ComponentActivity() {

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            SubspaceTheme {
                MeshRoot(
                    onRequestPermissions = { permissionLauncher.launch(missingPermissions()) },
                    onBatterySettings = { openBatterySettings() },
                )
            }
        }
        if (missingPermissions().isNotEmpty()) permissionLauncher.launch(missingPermissions())
    }

    /**
     * Nearby needs different permissions on every Android generation: Bluetooth runtime
     * permissions from 12, Wi-Fi neighbour awareness from 13, and plain location before that
     * because BLE scanning used to imply it.
     */
    private fun requiredPermissions(): List<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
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
    onRequestPermissions: () -> Unit,
    onBatterySettings: () -> Unit,
) {
    val vm: MeshViewModel = viewModel()
    var tab by remember { mutableStateOf(Tab.INBOX) }
    val snackbar = remember { SnackbarHostState() }
    val toast by vm.toast.collectAsStateWithLifecycle()

    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it)
            vm.clearToast()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { entry ->
                    NavigationBarItem(
                        selected = tab == entry,
                        onClick = { tab = entry },
                        icon = { Icon(iconFor(entry), contentDescription = null) },
                        label = { Text(entry.label) },
                    )
                }
            }
        },
    ) { padding ->
        val inner = Modifier.padding(padding)
        when (tab) {
            Tab.INBOX -> InboxScreen(vm, inner)
            Tab.WRITE -> WriteScreen(vm, inner)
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
}

@Composable
private fun iconFor(tab: Tab) = when (tab) {
    Tab.INBOX -> Icons.Default.Email
    Tab.WRITE -> Icons.Default.Send
    Tab.BOARD -> Icons.Default.Notifications
    Tab.ME -> Icons.Default.Person
}
