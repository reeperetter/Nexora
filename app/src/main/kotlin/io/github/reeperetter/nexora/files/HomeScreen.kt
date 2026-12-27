package io.github.reeperetter.nexora.files

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nexora.core.model.StoragePath
import io.github.reeperetter.nexora.R
import io.github.reeperetter.nexora.storage.StorageInfo

/** Стандартні папки внутрішньої пам'яті: значок із назвою та ім'я каталогу. */
private val QUICK_FOLDERS = listOf(
    R.string.home_downloads to "Download",
    R.string.home_camera to "DCIM",
    R.string.home_pictures to "Pictures",
    R.string.home_music to "Music",
    R.string.home_movies to "Movies",
    R.string.home_documents to "Documents",
)

/** Головний екран: сховища та швидкий доступ до стандартних папок. */
@Composable
fun HomeScreen(
    storages: List<StorageInfo>,
    onOpen: (StoragePath) -> Unit,
    onAddStorage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(modifier = modifier) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item { Header(stringResource(R.string.storages_title)) }
            items(storages) { storage ->
                HomeRow("💾 " + storage.label) { onOpen(StoragePath(storage.id)) }
            }
            item { HomeRow(stringResource(R.string.storages_add), onAddStorage) }
            item { Header(stringResource(R.string.home_quick)) }
            items(QUICK_FOLDERS) { (label, folder) ->
                HomeRow(stringResource(label)) {
                    onOpen(StoragePath(FilesViewModel.LOCAL_PROVIDER).child(folder))
                }
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(16.dp))
}

@Composable
private fun HomeRow(text: String, onClick: () -> Unit) {
    Text(text, modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 14.dp))
}
