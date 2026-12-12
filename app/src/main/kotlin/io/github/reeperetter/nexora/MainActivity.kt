package io.github.reeperetter.nexora

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dagger.hilt.android.AndroidEntryPoint
import io.github.reeperetter.nexora.operations.OperationsPanel
import io.github.reeperetter.nexora.operations.OperationsViewModel

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val operations: OperationsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    val jobs by operations.jobs.collectAsState()
                    Column(modifier = Modifier.fillMaxSize()) {
                        Placeholder(modifier = Modifier.weight(1f))
                        if (jobs.isNotEmpty()) {
                            OperationsPanel(
                                jobs = jobs,
                                onCancel = operations::cancel,
                                onClearFinished = operations::clearFinished,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Placeholder(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text = stringResource(R.string.placeholder_title), style = MaterialTheme.typography.headlineLarge)
        Text(text = stringResource(R.string.placeholder_subtitle), style = MaterialTheme.typography.bodyMedium)
    }
}
