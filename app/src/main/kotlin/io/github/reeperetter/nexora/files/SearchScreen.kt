package io.github.reeperetter.nexora.files

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nexora.core.model.FileEntry
import io.github.reeperetter.nexora.R

/** Екран пошуку за назвою в поточній папці та її підпапках. */
@Composable
fun SearchScreen(
    search: SearchState,
    onQuery: (String) -> Unit,
    onPick: (FileEntry) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onClose)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Scaffold(modifier = modifier) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = search.query,
                onValueChange = onQuery,
                singleLine = true,
                placeholder = { Text(stringResource(R.string.search_hint)) },
                leadingIcon = { TextButton(onClick = onClose) { Text("✕") } },
                modifier = Modifier.fillMaxWidth().padding(8.dp).focusRequester(focus),
            )
            if (search.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (search.query.isNotBlank()) {
                Text(
                    text = stringResource(R.string.search_status, search.results.size, search.scannedFolders) +
                        if (search.failed) " · " + stringResource(R.string.error_generic) else "",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(search.results, key = { it.path.toString() }) { entry ->
                    Column(
                        Modifier.fillMaxWidth().clickable { onPick(entry) }.padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        Text((if (entry.isDirectory) "📁 " else "📄 ") + entry.name)
                        Text(
                            entry.path.parent?.segments?.joinToString("/", prefix = "/").orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}
