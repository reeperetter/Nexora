package io.github.reeperetter.nexora.files

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.nexora.core.appearance.AppearanceSettings
import dev.nexora.core.appearance.ThemeMode
import dev.nexora.core.browser.BrowserError
import dev.nexora.core.browser.BrowserState
import dev.nexora.core.browser.SortKey
import dev.nexora.core.browser.SortSpec
import dev.nexora.core.browser.breadcrumbs
import dev.nexora.core.browser.formatSize
import dev.nexora.core.inspect.HashAlgorithm
import dev.nexora.core.inspect.PropertiesState
import dev.nexora.core.model.FileEntry
import dev.nexora.core.model.FileKind
import dev.nexora.core.model.ProviderId
import dev.nexora.core.model.StorageError
import dev.nexora.core.model.StoragePath
import io.github.reeperetter.nexora.R
import io.github.reeperetter.nexora.storage.StorageInfo
import java.text.DateFormat
import java.util.Date

/** Дії екрана файлів; ViewModel передає сюди свої методи. */
class FilesActions(
    val onOpen: (FileEntry) -> Unit,
    val onOpenPath: (StoragePath) -> Unit,
    val onToggleSelection: (StoragePath) -> Unit,
    val onUp: () -> Unit,
    val onRefresh: () -> Unit,
    val onSelectAll: () -> Unit,
    val onClearSelection: () -> Unit,
    val onSort: (SortSpec) -> Unit,
    val onShowHidden: (Boolean) -> Unit,
    val onToggleGrid: () -> Unit,
    val onThemeMode: (ThemeMode) -> Unit,
    val onDynamicColor: (Boolean) -> Unit,
    val onAmoledBlack: (Boolean) -> Unit,
    val onOpenStorage: (ProviderId) -> Unit,
    val onAddStorage: () -> Unit,
    val onRemoveStorage: (ProviderId) -> Unit,
    val onCopy: () -> Unit,
    val onCut: () -> Unit,
    val onPaste: () -> Unit,
    val onOpenWith: () -> Unit,
    val onCompress: () -> Unit,
    val onExtract: () -> Unit,
    val onShowProperties: () -> Unit,
    val onComputeChecksums: () -> Unit,
    val onDismissProperties: () -> Unit,
    val onDelete: () -> Unit,
    val onCreateFolder: (String) -> Unit,
    val onRename: (StoragePath, String) -> Unit,
    val onDismissError: () -> Unit,
)

/**
 * Головний екран перегляду файлів: рядок шляху, список або сітка, виділення, меню дій.
 * [bottomContent] відображається під панеллю дій (наприклад, черга операцій).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(
    state: BrowserState,
    gridMode: Boolean,
    appearance: AppearanceSettings,
    storages: List<StorageInfo>,
    clipboard: Clipboard?,
    error: Throwable?,
    properties: PropertiesState?,
    actions: FilesActions,
    modifier: Modifier = Modifier,
    bottomContent: @Composable () -> Unit = {},
) {
    var showNewFolder by remember { mutableStateOf(false) }
    var showStorages by remember { mutableStateOf(false) }
    var showAppearance by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<StoragePath?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val selecting = state.selection.isNotEmpty()
    val selectedEntries = remember(state.entries, state.selection) { state.entries.filter { it.path in state.selection } }

    BackHandler(enabled = selecting || state.canGoUp) {
        if (selecting) actions.onClearSelection() else actions.onUp()
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            if (selecting) {
                SelectionBar(state.selection.size, actions)
            } else {
                BrowseBar(
                    state = state,
                    gridMode = gridMode,
                    rootLabel = storages.firstOrNull { it.id == state.path?.provider }?.label ?: stringResource(R.string.files_root),
                    actions = actions,
                    onToggleGrid = actions.onToggleGrid,
                    onNewFolder = { showNewFolder = true },
                    onStorages = { showStorages = true },
                    onAppearance = { showAppearance = true },
                )
            }
        },
        bottomBar = {
            Column(modifier = Modifier.navigationBarsPadding()) {
                if (selecting) {
                    SelectionActions(
                        selected = selectedEntries,
                        actions = actions,
                        onRename = { renameTarget = state.selection.first() },
                        onDelete = { confirmDelete = true },
                    )
                } else if (clipboard != null) {
                    PasteBar(clipboard, actions)
                }
                bottomContent()
            }
        },
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            FilesContent(state, gridMode, actions)
        }
    }

    if (showNewFolder) {
        NameDialog(
            title = stringResource(R.string.dialog_new_folder_title),
            initial = "",
            confirm = stringResource(R.string.action_create),
            onConfirm = { name ->
                showNewFolder = false
                actions.onCreateFolder(name)
            },
            onDismiss = { showNewFolder = false },
        )
    }
    renameTarget?.let { target ->
        NameDialog(
            title = stringResource(R.string.dialog_rename_title),
            initial = target.name,
            confirm = stringResource(R.string.action_rename),
            onConfirm = { name ->
                renameTarget = null
                actions.onRename(target, name)
            },
            onDismiss = { renameTarget = null },
        )
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.dialog_delete_title, state.selection.size)) },
            text = { Text(stringResource(R.string.dialog_delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    actions.onDelete()
                }) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }
    if (showStorages) StoragesDialog(storages, actions, onDismiss = { showStorages = false })
    if (showAppearance) AppearanceDialog(appearance, actions, onDismiss = { showAppearance = false })
    if (properties != null) PropertiesDialog(properties, actions)
    if (error != null) {
        AlertDialog(
            onDismissRequest = actions.onDismissError,
            title = { Text(stringResource(R.string.dialog_error_title)) },
            text = { Text(errorText(error)) },
            confirmButton = { TextButton(onClick = actions.onDismissError) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

@Composable
private fun errorText(error: Throwable): String = when (error) {
    is StorageError.AlreadyExists -> stringResource(R.string.error_exists)
    is StorageError.AccessDenied -> stringResource(R.string.error_access_denied)
    is StorageError.NotFound -> stringResource(R.string.error_not_found)
    is NoAppToOpenException -> stringResource(R.string.error_no_app)
    is CannotOpenException -> stringResource(R.string.error_cannot_open)
    is IllegalArgumentException -> stringResource(R.string.error_invalid_name)
    else -> stringResource(R.string.error_generic)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowseBar(
    state: BrowserState,
    gridMode: Boolean,
    rootLabel: String,
    actions: FilesActions,
    onToggleGrid: () -> Unit,
    onNewFolder: () -> Unit,
    onStorages: () -> Unit,
    onAppearance: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    TopAppBar(
        title = {
            val path = state.path
            if (path != null) {
                val crumbs = remember(path, rootLabel) { path.breadcrumbs(rootLabel) }
                LazyRow(verticalAlignment = Alignment.CenterVertically) {
                    items(crumbs.size) { index ->
                        val crumb = crumbs[index]
                        // кілька елементів в одному item накладалися б, тому групуємо їх у Row
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (index > 0) Text("›", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = crumb.label,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.clickable { actions.onOpenPath(crumb.path) }.padding(horizontal = 6.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        },
        navigationIcon = {
            if (state.canGoUp) TextButton(onClick = actions.onUp) { Text("↑") }
        },
        actions = {
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("⋮") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    MenuItem(stringResource(R.string.menu_storages)) { menuOpen = false; onStorages() }
                    MenuItem(stringResource(R.string.menu_appearance)) { menuOpen = false; onAppearance() }
                    MenuItem(stringResource(R.string.menu_refresh)) { menuOpen = false; actions.onRefresh() }
                    MenuItem(stringResource(R.string.menu_new_folder)) { menuOpen = false; onNewFolder() }
                    MenuItem(stringResource(R.string.menu_select_all)) { menuOpen = false; actions.onSelectAll() }
                    HorizontalDivider()
                    MenuItem(stringResource(if (gridMode) R.string.menu_view_list else R.string.menu_view_grid)) {
                        menuOpen = false
                        onToggleGrid()
                    }
                    MenuItem(checked(state.showHidden, stringResource(R.string.menu_show_hidden))) {
                        actions.onShowHidden(!state.showHidden)
                    }
                    HorizontalDivider()
                    SortItem(SortKey.Name, R.string.menu_sort_name, state, actions)
                    SortItem(SortKey.Size, R.string.menu_sort_size, state, actions)
                    SortItem(SortKey.Modified, R.string.menu_sort_date, state, actions)
                    SortItem(SortKey.Type, R.string.menu_sort_type, state, actions)
                    MenuItem(checked(!state.sort.ascending, stringResource(R.string.menu_sort_descending))) {
                        actions.onSort(state.sort.copy(ascending = !state.sort.ascending))
                    }
                    MenuItem(checked(state.sort.foldersFirst, stringResource(R.string.menu_folders_first))) {
                        actions.onSort(state.sort.copy(foldersFirst = !state.sort.foldersFirst))
                    }
                }
            }
        },
    )
}

private fun checked(value: Boolean, label: String): String = if (value) "✓ $label" else label

@Composable
private fun MenuItem(text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, onClick = onClick)
}

@Composable
private fun SortItem(key: SortKey, label: Int, state: BrowserState, actions: FilesActions) {
    MenuItem(checked(state.sort.key == key, stringResource(label))) { actions.onSort(state.sort.copy(key = key)) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SelectionBar(count: Int, actions: FilesActions) {
    TopAppBar(
        title = { Text(stringResource(R.string.files_selected, count)) },
        navigationIcon = { TextButton(onClick = actions.onClearSelection) { Text("✕") } },
        actions = { TextButton(onClick = actions.onSelectAll) { Text(stringResource(R.string.menu_select_all)) } },
    )
}

@Composable
private fun SelectionActions(
    selected: List<FileEntry>,
    actions: FilesActions,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val single = selected.size == 1
    val file = selected.singleOrNull()?.takeIf { it.kind == FileKind.File }
    // Кнопок може бути багато, тому рядок прокручується на вузьких екранах.
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        TextButton(onClick = actions.onCopy) { Text(stringResource(R.string.action_copy)) }
        TextButton(onClick = actions.onCut) { Text(stringResource(R.string.action_cut)) }
        if (single) TextButton(onClick = onRename) { Text(stringResource(R.string.action_rename)) }
        if (file != null) TextButton(onClick = actions.onOpenWith) { Text(stringResource(R.string.action_open_with)) }
        TextButton(onClick = actions.onCompress) { Text(stringResource(R.string.action_compress)) }
        if (file != null && file.name.endsWith(".zip", ignoreCase = true)) {
            TextButton(onClick = actions.onExtract) { Text(stringResource(R.string.action_extract)) }
        }
        if (single) TextButton(onClick = actions.onShowProperties) { Text(stringResource(R.string.action_properties)) }
        TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete)) }
    }
}

@Composable
private fun PasteBar(clipboard: Clipboard, actions: FilesActions) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(
                if (clipboard.move) R.string.files_clipboard_cut else R.string.files_clipboard_copy,
                clipboard.paths.size,
            ),
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = actions.onPaste) { Text(stringResource(R.string.action_paste)) }
    }
}

@Composable
private fun FilesContent(state: BrowserState, gridMode: Boolean, actions: FilesActions) {
    val error = state.error
    when {
        error != null -> Column(
            modifier = Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val message = when (error) {
                BrowserError.AccessDenied -> stringResource(R.string.error_access_denied)
                BrowserError.NotFound -> stringResource(R.string.error_not_found)
                is BrowserError.Failed -> stringResource(R.string.error_generic)
            }
            Text(message, textAlign = TextAlign.Center)
            Button(onClick = actions.onRefresh) { Text(stringResource(R.string.action_retry)) }
        }

        state.isLoading && state.entries.isEmpty() ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

        state.entries.isEmpty() ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.files_empty))
            }

        else -> Column(modifier = Modifier.fillMaxSize()) {
            if (state.isLoading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (gridMode) EntryGrid(state, actions) else EntryList(state, actions)
        }
    }
}

@Composable
private fun EntryList(state: BrowserState, actions: FilesActions) {
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(state.entries, key = { it.path.toString() }) { entry ->
            FileRow(entry, entry.path in state.selection, state.selection.isNotEmpty(), actions)
        }
    }
}

@Composable
private fun EntryGrid(state: BrowserState, actions: FilesActions) {
    LazyVerticalGrid(columns = GridCells.Adaptive(minSize = 96.dp), modifier = Modifier.fillMaxSize()) {
        items(state.entries, key = { it.path.toString() }) { entry ->
            FileTile(entry, entry.path in state.selection, state.selection.isNotEmpty(), actions)
        }
    }
}

private fun FileEntry.glyph(): String = when (kind) {
    FileKind.Directory -> "📁"
    FileKind.File -> "📄"
    FileKind.Symlink -> "🔗"
    FileKind.Other -> "❔"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun selectableModifier(entry: FileEntry, selected: Boolean, selecting: Boolean, actions: FilesActions): Modifier {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    return Modifier
        .background(background)
        .combinedClickable(
            onClick = { if (selecting) actions.onToggleSelection(entry.path) else actions.onOpen(entry) },
            onLongClick = { actions.onToggleSelection(entry.path) },
        )
}

@Composable
private fun FileRow(entry: FileEntry, selected: Boolean, selecting: Boolean, actions: FilesActions) {
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Row(
        modifier = Modifier.fillMaxWidth().then(selectableModifier(entry, selected, selecting, actions)).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(entry.glyph(), style = MaterialTheme.typography.headlineSmall)
        Column(modifier = Modifier.weight(1f)) {
            Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            val details = listOfNotNull(
                entry.sizeBytes?.let(::formatSize),
                entry.modifiedAtMillis?.let { dateFormat.format(Date(it)) },
            ).joinToString(" · ")
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun FileTile(entry: FileEntry, selected: Boolean, selecting: Boolean, actions: FilesActions) {
    Column(
        modifier = Modifier.fillMaxWidth().then(selectableModifier(entry, selected, selecting, actions)).padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(entry.glyph(), style = MaterialTheme.typography.displaySmall)
        Text(
            entry.name,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun NameDialog(title: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onConfirm(text.trim()) }, enabled = text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun PropertiesDialog(state: PropertiesState, actions: FilesActions) {
    val entry = state.entry
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM) }
    AlertDialog(
        onDismissRequest = actions.onDismissProperties,
        title = { Text(stringResource(R.string.properties_title)) },
        text = {
            SelectionContainer {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    PropertyRow(stringResource(R.string.properties_name), entry.name.ifEmpty { stringResource(R.string.files_root) })
                    PropertyRow(stringResource(R.string.properties_path), entry.path.toString())
                    PropertyRow(stringResource(R.string.properties_type), stringResource(kindLabel(entry.kind)))
                    entry.mimeType?.let { PropertyRow(stringResource(R.string.properties_mime), it) }
                    entry.sizeBytes?.let { size ->
                        PropertyRow(stringResource(R.string.properties_size), stringResource(R.string.properties_size_value, formatSize(size), size))
                    }
                    state.folder?.let { folder ->
                        PropertyRow(
                            stringResource(R.string.properties_contents),
                            stringResource(R.string.properties_contents_value, folder.files, folder.directories, formatSize(folder.totalBytes)),
                        )
                        if (folder.inaccessible > 0) {
                            PropertyRow(stringResource(R.string.properties_unreadable), folder.inaccessible.toString())
                        }
                        if (!state.folderDone) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    entry.modifiedAtMillis?.let { PropertyRow(stringResource(R.string.properties_modified), dateFormat.format(Date(it))) }
                    PropertyRow(
                        stringResource(R.string.properties_hidden),
                        stringResource(if (entry.isHidden) R.string.properties_yes else R.string.properties_no),
                    )
                    entry.symlinkTarget?.let { PropertyRow(stringResource(R.string.properties_link_target), it) }
                    if (entry.kind == FileKind.File) ChecksumSection(state, actions)
                }
            }
        },
        confirmButton = { TextButton(onClick = actions.onDismissProperties) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun ChecksumSection(state: PropertiesState, actions: FilesActions) {
    Text(stringResource(R.string.properties_checksums), style = MaterialTheme.typography.titleSmall)
    if (state.checksums.isEmpty()) {
        val progress = state.checksumProgress
        when {
            state.checksumRunning && progress != null ->
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            state.checksumRunning -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            else -> TextButton(onClick = actions.onComputeChecksums) { Text(stringResource(R.string.action_compute)) }
        }
        if (state.checksumError != null) {
            Text(stringResource(R.string.error_generic), color = MaterialTheme.colorScheme.error)
        }
    } else {
        HashAlgorithm.entries.forEach { algorithm ->
            state.checksums[algorithm]?.let { PropertyRow(algorithm.javaName, it) }
        }
    }
}

@Composable
private fun PropertyRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun kindLabel(kind: FileKind): Int = when (kind) {
    FileKind.File -> R.string.kind_file
    FileKind.Directory -> R.string.kind_folder
    FileKind.Symlink -> R.string.kind_link
    FileKind.Other -> R.string.kind_other
}

@Composable
private fun StoragesDialog(storages: List<StorageInfo>, actions: FilesActions, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.storages_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                storages.forEach { storage ->
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            onClick = {
                                actions.onOpenStorage(storage.id)
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text(storage.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        if (storage.canRemoveAccess) {
                            TextButton(onClick = { actions.onRemoveStorage(storage.id) }) {
                                Text(stringResource(R.string.storages_remove))
                            }
                        }
                    }
                }
                Text(stringResource(R.string.storages_hint), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = {
                    onDismiss()
                    actions.onAddStorage()
                }) { Text(stringResource(R.string.storages_add)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun AppearanceDialog(appearance: AppearanceSettings, actions: FilesActions, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.appearance_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ThemeMode.entries.forEach { mode ->
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { actions.onThemeMode(mode) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = appearance.themeMode == mode, onClick = { actions.onThemeMode(mode) })
                        Text(stringResource(themeModeLabel(mode)))
                    }
                }
                // Кольори з шпалер існують лише на Android 12 і новіших.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    SwitchRow(stringResource(R.string.appearance_dynamic), appearance.dynamicColor, actions.onDynamicColor)
                }
                SwitchRow(stringResource(R.string.appearance_amoled), appearance.amoledBlack, actions.onAmoledBlack)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_ok)) } },
    )
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

private fun themeModeLabel(mode: ThemeMode): Int = when (mode) {
    ThemeMode.System -> R.string.theme_system
    ThemeMode.Light -> R.string.theme_light
    ThemeMode.Dark -> R.string.theme_dark
}
