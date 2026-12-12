package io.github.reeperetter.nexora.operations

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.nexora.core.operations.JobId
import dev.nexora.core.operations.JobStatus
import dev.nexora.core.operations.OperationJob
import dev.nexora.core.operations.fraction
import io.github.reeperetter.nexora.R

/** Перелік завдань черги з прогресом, скасуванням і очищенням завершених. */
@Composable
fun OperationsPanel(
    jobs: List<OperationJob>,
    onCancel: (JobId) -> Unit,
    onClearFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        jobs.forEach { job -> JobRow(job, onCancel) }
        if (jobs.any { !it.isActive }) {
            TextButton(onClick = onClearFinished) { Text(stringResource(R.string.action_clear_finished)) }
        }
    }
}

@Composable
private fun JobRow(job: OperationJob, onCancel: (JobId) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text(stringResource(OperationNotifications.labelRes(job.operation)), style = MaterialTheme.typography.titleMedium)
                Text(statusText(job), style = MaterialTheme.typography.bodySmall)
            }
            if (job.isActive) {
                TextButton(onClick = { onCancel(job.id) }) { Text(stringResource(R.string.action_cancel)) }
            }
        }
        if (job.status == JobStatus.Running) {
            val fraction = job.progress?.fraction
            if (fraction != null) {
                LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun statusText(job: OperationJob): String = when (job.status) {
    JobStatus.Queued -> stringResource(R.string.status_queued)
    JobStatus.Running -> stringResource(R.string.status_running)
    JobStatus.Succeeded -> stringResource(R.string.status_succeeded)
    JobStatus.CompletedWithErrors -> stringResource(R.string.status_completed_with_errors, job.failedItems)
    JobStatus.Failed -> stringResource(R.string.status_failed)
    JobStatus.Cancelled -> stringResource(R.string.status_cancelled)
}
