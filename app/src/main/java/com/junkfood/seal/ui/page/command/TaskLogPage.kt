package com.junkfood.seal.ui.page.command

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ElevatedAssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.junkfood.seal.R
import com.junkfood.seal.download.DownloaderV2
import com.junkfood.seal.download.Task
import com.junkfood.seal.ui.component.ButtonChip
import com.junkfood.seal.util.getErrorReport
import com.junkfood.seal.util.makeToast
import org.koin.compose.koinInject

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskLogPage(
    onNavigateBack: () -> Unit,
    taskId: String,
    downloader: DownloaderV2 = koinInject(),
) {
    val context = LocalContext.current
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val taskMap = downloader.getTaskStateMap()
    val taskEntry = taskMap.entries.find { it.key.id == taskId }
    val task = taskEntry?.key
    val taskState = taskEntry?.value
    val logText = downloader.getTaskLogStateMap()[taskId].orEmpty()
    val clipboardManager = LocalClipboardManager.current
    var expandLog by remember { mutableStateOf(false) }

    Scaffold(
        modifier = Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.logs),
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                        )
                        if (taskState != null && taskState.viewState.title.isNotBlank()) {
                            Text(
                                text = taskState.viewState.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.close))
                    }
                },
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp).navigationBarsPadding(),
                verticalArrangement = Arrangement.Center,
            ) {
                HorizontalDivider(modifier = Modifier.fillMaxWidth())
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                ) {
                    ButtonChip(
                        icon = Icons.Outlined.ContentCopy,
                        label = stringResource(id = R.string.copy_log),
                    ) {
                        clipboardManager.setText(AnnotatedString(logText))
                        context.makeToast(R.string.log_copied)
                    }
                    if (task != null && taskState != null) {
                        when (val ds = taskState.downloadState) {
                            is Task.DownloadState.Error -> {
                                ButtonChip(
                                    icon = Icons.Outlined.ErrorOutline,
                                    label = stringResource(id = R.string.copy_error_report),
                                    iconColor = MaterialTheme.colorScheme.error,
                                ) {
                                    val report =
                                        if (
                                            ds.throwable.message.isNullOrBlank() &&
                                                ds.errorMessage.isNotBlank()
                                        ) {
                                            getErrorReport(Throwable(ds.errorMessage), task.url)
                                        } else {
                                            getErrorReport(ds.throwable, task.url)
                                        }
                                    clipboardManager.setText(AnnotatedString(report))
                                    context.makeToast(R.string.error_copied)
                                }
                            }
                            else -> {}
                        }
                        if (
                            taskState.downloadState is Task.DownloadState.Cancelable ||
                                taskState.downloadState == Task.DownloadState.Idle ||
                                taskState.downloadState == Task.DownloadState.ReadyWithInfo
                        ) {
                            ButtonChip(
                                icon = Icons.Outlined.Cancel,
                                label = stringResource(id = R.string.cancel),
                                iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                downloader.cancel(task)
                            }
                        }
                        if (taskState.downloadState is Task.DownloadState.Restartable) {
                            ButtonChip(
                                icon = Icons.Outlined.RestartAlt,
                                label = stringResource(id = R.string.restart),
                            ) {
                                downloader.restart(task)
                            }
                        }
                    }
                    if (!expandLog) {
                        ElevatedAssistChip(
                            modifier = Modifier.padding(horizontal = 4.dp),
                            onClick = { expandLog = true },
                            label = { Text(stringResource(id = R.string.expand)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.UnfoldMore,
                                    null,
                                    modifier =
                                        Modifier.size(AssistChipDefaults.IconSize).rotate(90f),
                                )
                            },
                        )
                    }
                }
            }
        },
    ) { paddings ->
        val scrollState = rememberScrollState()
        LaunchedEffect(key1 = scrollState.maxValue) {
            scrollState.animateScrollTo(scrollState.maxValue)
        }

        Column(modifier = Modifier.padding(paddings).fillMaxSize().verticalScroll(scrollState)) {
            SelectionContainer {
                Text(
                    modifier =
                        Modifier.run {
                                if (expandLog) horizontalScroll(rememberScrollState()) else this
                            }
                            .padding(top = 12.dp, bottom = 24.dp)
                            .padding(horizontal = 20.dp),
                    text = logText.ifBlank { stringResource(R.string.no_logs_available) },
                    style =
                        MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}
