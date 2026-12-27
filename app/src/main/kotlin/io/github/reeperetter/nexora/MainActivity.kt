package io.github.reeperetter.nexora

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import javax.inject.Inject
import dagger.hilt.android.AndroidEntryPoint
import io.github.reeperetter.nexora.files.FileOpener
import io.github.reeperetter.nexora.files.FilesActions
import io.github.reeperetter.nexora.files.FilesEvent
import io.github.reeperetter.nexora.files.FilesScreen
import io.github.reeperetter.nexora.files.HomeScreen
import io.github.reeperetter.nexora.files.SearchViewModel
import io.github.reeperetter.nexora.files.SearchScreen
import androidx.compose.ui.res.stringResource
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxWidth
import io.github.reeperetter.nexora.files.FilesViewModel
import io.github.reeperetter.nexora.files.PermissionScreen
import io.github.reeperetter.nexora.files.StoragePermissions
import io.github.reeperetter.nexora.operations.OperationsPanel
import io.github.reeperetter.nexora.operations.OperationsViewModel
import io.github.reeperetter.nexora.ui.theme.NexoraTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var fileOpener: FileOpener

    private val files: FilesViewModel by viewModels()
    private val operations: OperationsViewModel by viewModels()
    private val search: SearchViewModel by viewModels()

    private var hasAccess by mutableStateOf(false)

    private val legacyPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            hasAccess = StoragePermissions.hasAccess(this)
        }

    private val pickStorage =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) files.addStorage(uri) }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasAccess = StoragePermissions.hasAccess(this)
        setContent {
            val appearance by files.appearance.collectAsState()
            val dark = appearance.isDark(isSystemInDarkTheme())
            // Значки системних панелей мають відповідати темі застосунку, а не лише системі.
            DisposableEffect(dark) {
                enableEdgeToEdge(
                    statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
                    navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
                )
                onDispose {}
            }
            NexoraTheme(appearance) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (hasAccess) {
                        FilesContent()
                    } else {
                        PermissionScreen(onGrant = ::requestFileAccess)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Користувач міг надати доступ у системних налаштуваннях.
        hasAccess = StoragePermissions.hasAccess(this)
    }

    @androidx.compose.runtime.Composable
    private fun FilesContent() {
        val state by files.state.collectAsState()
        val gridMode by files.gridMode.collectAsState()
        val appearance by files.appearance.collectAsState()
        val storages by files.storages.collectAsState()
        val clipboard by files.clipboard.collectAsState()
        val error by files.error.collectAsState()
        val properties by files.properties.collectAsState()
        val searchState by search.state.collectAsState()
        val jobs by operations.jobs.collectAsState()

        var showHome by rememberSaveable { mutableStateOf(true) }

        LaunchedEffect(Unit) {
            files.start()
            requestNotificationPermissionIfNeeded()
        }
        LaunchedEffect(Unit) {
            files.events.collect { event ->
                when (event) {
                    is FilesEvent.OpenFile ->
                        fileOpener.open(this@MainActivity, event.entry, event.chooser)?.let(files::showError)
                }
            }
        }

        val actions = FilesActions(
            onOpen = files::open,
            onOpenPath = files::openPath,
            onToggleSelection = files::toggleSelection,
            onUp = { files.goUp() },
            onRefresh = files::refresh,
            onSelectAll = files::selectAll,
            onClearSelection = files::clearSelection,
            onSort = files::setSort,
            onShowHidden = files::setShowHidden,
            onToggleGrid = files::toggleGrid,
            onThemeMode = files::setThemeMode,
            onDynamicColor = files::setDynamicColor,
            onAmoledBlack = files::setAmoledBlack,
            onOpenStorage = files::openStorage,
            onAddStorage = { pickStorage.launch(null) },
            onRemoveStorage = files::removeStorage,
            onCopy = files::copySelection,
            onCut = files::cutSelection,
            onPaste = files::paste,
            onOpenWith = files::openSelectionWith,
            onCompress = files::compressSelection,
            onExtract = files::extractSelection,
            onShowProperties = files::showProperties,
            onComputeChecksums = files::computeChecksums,
            onDismissProperties = files::dismissProperties,
            onDelete = files::deleteSelection,
            onCreateFolder = files::createFolder,
            onRename = files::rename,
            onDismissError = files::dismissError,
        )

        val current = searchState
        if (current != null) {
            SearchScreen(
                search = current,
                onQuery = search::setQuery,
                onPick = { entry ->
                    search.close()
                    // для файла спершу переходимо в його папку
                    if (!entry.isDirectory) entry.path.parent?.let(files::openPath)
                    files.open(entry)
                },
                onClose = search::close,
            )
            return
        }

        if (showHome) {
            HomeScreen(
                storages = storages,
                onOpen = { path ->
                    files.clearSelection()
                    files.openPath(path)
                    showHome = false
                },
                onAddStorage = {
                    pickStorage.launch(null)
                    showHome = false
                },
            )
            return
        }

        // «Назад» з кореня сховища веде на головний екран
        BackHandler(enabled = !state.canGoUp && state.selection.isEmpty()) { showHome = true }

        FilesScreen(
            state = state,
            gridMode = gridMode,
            appearance = appearance,
            storages = storages,
            clipboard = clipboard,
            error = error,
            properties = properties,
            actions = actions,
            bottomContent = {
                val folder = state.path
                if (folder != null && state.selection.isEmpty()) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { showHome = true }, modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.home_button))
                        }
                        TextButton(
                            onClick = { search.start(folder, state.showHidden) },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.menu_search)) }
                    }
                }
                if (jobs.isNotEmpty()) {
                    OperationsPanel(
                        jobs = jobs,
                        onCancel = operations::cancel,
                        onClearFinished = operations::clearFinished,
                    )
                }
            },
        )
    }

    private fun requestFileAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appScreen = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            try {
                startActivity(appScreen)
            } catch (e: ActivityNotFoundException) {
                // Деякі оболонки не мають сторінки для окремого застосунку.
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        } else {
            legacyPermissions.launch(StoragePermissions.LEGACY_PERMISSIONS)
        }
    }

    private companion object {
        private val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        private val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}
