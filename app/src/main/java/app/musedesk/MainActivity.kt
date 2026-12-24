package app.musedesk

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.ValueCallback
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import app.musedesk.components.AppButton
import app.musedesk.components.DeskLogo
import app.musedesk.components.Field
import app.musedesk.components.TabBar
import app.musedesk.data.DeskJson
import app.musedesk.screens.AccountsScreen
import app.musedesk.screens.HomeScreen
import app.musedesk.screens.SettingsScreen
import app.musedesk.screens.StageLayer
import app.musedesk.screens.ToolsScreen
import app.musedesk.theme.AppTheme
import app.musedesk.theme.GlassBackground
import app.musedesk.theme.LocalGlass
import app.musedesk.theme.tr
import kotlinx.coroutines.delay

class DeskApp : Application()

class MainActivity : ComponentActivity() {

    private lateinit var vm: DeskViewModel
    private var fileCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = when {
            result.resultCode != RESULT_OK -> null
            result.data?.clipData != null -> {
                val clip = result.data!!.clipData!!
                Array(clip.itemCount) { clip.getItemAt(it).uri }
            }
            result.data?.data != null -> arrayOf(result.data!!.data!!)
            else -> null
        }
        fileCallback?.onReceiveValue(uris)
        fileCallback = null
    }

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) runCatching {
            contentResolver.openOutputStream(uri)?.use {
                it.write(vm.exportJson().toByteArray())
            }
            toast("Ekspor selesai")
        }.onFailure { toast("Ekspor gagal") }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) runCatching {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader()?.readText()
                ?: error("empty")
            val imported = DeskJson.import(raw)
            val current = vm.state.value
            vm.replaceState(
                imported.copy(
                    settings = imported.settings.copy(pinHash = current.settings.pinHash)
                )
            )
            toast("Impor selesai")
        }.onFailure { toast("Impor gagal: file tidak valid") }
    }

    private var pendingWebPermission: android.webkit.PermissionRequest? = null
    private val webPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val request = pendingWebPermission; pendingWebPermission = null
        if (request == null) return@registerForActivityResult
        val granted = request.resources.filter { res ->
            when (res) {
                android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                    grants[Manifest.permission.RECORD_AUDIO] == true
                android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                    grants[Manifest.permission.CAMERA] == true
                else -> false
            }
        }.toTypedArray()
        if (granted.isEmpty()) request.deny() else request.grant(granted)
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm = ViewModelProvider(this)[DeskViewModel::class.java]
        vm.engine.fileChooser = { callback ->
            fileCallback?.onReceiveValue(null)
            fileCallback = callback
            val intent = android.content.Intent(android.content.Intent.ACTION_GET_CONTENT).apply {
                addCategory(android.content.Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(android.content.Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            runCatching { fileChooserLauncher.launch(intent) }
                .onFailure {
                    fileCallback?.onReceiveValue(null)
                    fileCallback = null
                }
        }
        vm.onApproverEnabled = {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8)
            val power = getSystemService(android.os.PowerManager::class.java)
            if (!power.isIgnoringBatteryOptimizations(packageName)) {
                runCatching {
                    startActivity(android.content.Intent(
                        android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:$packageName")
                    ))
                }
            }
        }
        vm.engine.permissionRequester = { request ->
            val needed = mutableListOf<String>()
            if (android.webkit.PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED) needed += Manifest.permission.RECORD_AUDIO
            if (android.webkit.PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED) needed += Manifest.permission.CAMERA
            if (needed.isEmpty()) request.grant(request.resources)
            else {
                pendingWebPermission?.deny()
                pendingWebPermission = request
                runCatching { webPermissionLauncher.launch(needed.toTypedArray()) }
                    .onFailure { pendingWebPermission = null; request.deny() }
            }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
        }
        intent?.getStringExtra("accountId")?.let { vm.activate(it) }
        intent?.getIntExtra("openTab", -1)?.takeIf { it >= 0 }?.let {
            vm.requestedTab.value = it
        }

        setContent {
            val state by vm.state.collectAsState()
            val runtime by vm.runtime.collectAsState()
            val locked by vm.locked.collectAsState()
            val requestedTab by vm.requestedTab.collectAsState()
            val inPip by vm.inPip.collectAsState()
            val ready by vm.ready.collectAsState()
            var splashDone by remember { mutableStateOf(false) }
            var tab by remember { mutableIntStateOf(0) }
            LaunchedEffect(requestedTab) {
                requestedTab?.let {
                    tab = it
                    vm.requestedTab.value = null
                }
            }
            var addAccountSignal by remember { mutableIntStateOf(0) }

            AppTheme(state.settings.appearance) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                    if (LocalGlass.current) GlassBackground()
                    when {
                        !splashDone || !ready -> Splash { splashDone = true }
                        locked -> LockScreen { pin -> vm.unlock(pin) }
                        else -> {
                            val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                            val tabs = listOf(
                                tr("Home", "Beranda"),
                                tr("Accounts", "Akun"),
                                tr("Chat", "Chat"),
                                tr("Tools", "Alat"),
                                tr("Settings", "Pengaturan")
                            )
                            Scaffold(
                                containerColor = Color.Transparent,
                                contentColor = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.fillMaxSize()
                                    .windowInsetsPadding(WindowInsets.safeDrawing),
                                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                                bottomBar = {
                                    if (!keyboard && !inPip) TabBar(tabs, tab) { tab = it }
                                }
                            ) { inset ->
                                Box(Modifier.fillMaxSize().padding(inset)) {
                                    // Stage selalu terpasang agar WebView latar tetap ter-layout.
                                    StageLayer(
                                        vm = vm,
                                        state = state,
                                        runtime = runtime,
                                        visible = tab == 2 || inPip,
                                        inPip = inPip,
                                        goHome = { tab = 0 },
                                        addAccount = { tab = 1; addAccountSignal++ }
                                    )
                                    if (tab != 2 && !inPip) {
                                        Box(
                                            Modifier.fillMaxSize().background(
                                                if (LocalGlass.current) Color.Transparent
                                                else MaterialTheme.colorScheme.background
                                            )
                                        ) {
                                            when (tab) {
                                                0 -> HomeScreen(
                                                    vm, state, runtime,
                                                    openStage = { id ->
                                                        vm.activate(id); tab = 2
                                                    },
                                                    goTab = { tab = it },
                                                    addAccount = { tab = 1; addAccountSignal++ }
                                                )
                                                1 -> AccountsScreen(
                                                    vm, state, runtime,
                                                    openStage = { id ->
                                                        vm.activate(id); tab = 2
                                                    }
                                                )
                                                3 -> ToolsScreen(vm, state) { id ->
                                                    vm.activate(id); tab = 2
                                                }
                                                else -> SettingsScreen(
                                                    vm, state,
                                                    exportConfig = {
                                                        exportLauncher.launch("musedesk-backup.json")
                                                    },
                                                    importConfig = {
                                                        importLauncher.launch(
                                                            arrayOf("application/json", "*/*")
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.foreground = true
    }

    override fun onStop() {
        super.onStop()
        vm.foreground = false
        // Simpan cookie login sebelum sistem sempat mematikan proses.
        vm.engine.flushAllCookies()
    }

    override fun onDestroy() {
        // ViewModel bisa hidup lebih lama dari Activity ini; jangan simpan referensinya.
        vm.engine.fileChooser = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("accountId")?.let { vm.activate(it) }
        intent.getIntExtra("openTab", -1).takeIf { it >= 0 }?.let {
            vm.requestedTab.value = it
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: android.content.res.Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::vm.isInitialized) vm.inPip.value = isInPictureInPictureMode
    }
}

@Composable
private fun Splash(finish: () -> Unit) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.animateTo(0.9f, tween(580, easing = FastOutSlowInEasing))
        delay(120)
        progress.animateTo(1f, tween(90))
        finish()
    }
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        DeskLogo(88)
        Spacer(Modifier.height(26.dp))
        Box(
            Modifier.size(136.dp, 4.dp)
                .background(MaterialTheme.colorScheme.outlineVariant, CircleShape)
        ) {
            Box(
                Modifier.fillMaxWidth(progress.value).fillMaxHeight()
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
            )
        }
    }
}

@Composable
private fun LockScreen(unlock: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    Column(
        // Digulir supaya tombolnya tetap terjangkau saat landscape + keyboard.
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState()).padding(24.dp)
            .wrapContentWidth().widthIn(max = 400.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        DeskLogo(64)
        Spacer(Modifier.height(16.dp))
        Text("MuseDesk", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            tr("Enter your PIN", "Masukkan PIN kamu"),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(20.dp))
        Field("PIN", pin, secret = true) {
            pin = it.filter { c -> c.isDigit() }
            error = false
        }
        if (error) {
            Spacer(Modifier.height(8.dp))
            Text(
                tr("Wrong PIN", "PIN salah"),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        }
        Spacer(Modifier.height(16.dp))
        AppButton(tr("Unlock", "Buka kunci"), Modifier.fillMaxWidth()) {
            if (!unlock(pin)) error = true
        }
    }
}
