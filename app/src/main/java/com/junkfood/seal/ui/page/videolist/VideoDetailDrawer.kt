package com.junkfood.seal.ui.page.videolist

import android.content.Intent
import android.content.res.Configuration
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.junkfood.seal.R
import com.junkfood.seal.database.objects.DownloadedVideoInfo
import com.junkfood.seal.ui.common.HapticFeedback.slightHapticFeedback
import com.junkfood.seal.ui.component.FilledTonalButtonWithIcon
import com.junkfood.seal.ui.component.LongTapTextButton
import com.junkfood.seal.ui.component.OutlinedButtonWithIcon
import com.junkfood.seal.ui.component.SealModalBottomSheet
import com.junkfood.seal.ui.theme.SealTheme
import com.junkfood.seal.util.FileUtil
import com.junkfood.seal.util.ToastUtil
import com.junkfood.seal.util.toDurationText
import com.junkfood.seal.util.toFileSizeText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoDetailDrawer(
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    info: DownloadedVideoInfo,
    isFileAvailable: Boolean = true,
    onDismissRequest: () -> Unit = {},
    onReDownload: (() -> Unit)? = null,
    onDelete: () -> Unit = {},
) {
    val uriHandler = LocalUriHandler.current
    val view = LocalView.current
    val context = LocalContext.current
    val hapticFeedback = LocalHapticFeedback.current

    val redownloadAction: () -> Unit =
        onReDownload
            ?: {
                context.startActivity(
                    Intent().apply {
                        action = Intent.ACTION_SEND
                        setPackage(context.packageName)
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, info.videoUrl)
                    }
                )
            }

    val shareTitle = stringResource(id = R.string.share)
    val metadataLine =
        listOfNotNull(
                info.extractor.takeIf { it.isNotBlank() && it != "Unknown" },
                info.duration.takeIf { it > 0 }?.toDurationText(),
                info.fileSize.takeIf { it > 0L }?.toFloat()?.toFileSizeText(),
                info.playlistTitle.takeIf { it.isNotBlank() },
            )
            .joinToString(" · ")

    with(info) {
        VideoDetailDrawerImpl(
            sheetState = sheetState,
            title = videoTitle,
            author = videoAuthor,
            metadata = metadataLine,
            url = videoUrl,
            isFileAvailable = isFileAvailable,
            onReDownload = {
                onDismissRequest()
                redownloadAction()
            },
            onDismissRequest = onDismissRequest,
            onDelete = {
                view.slightHapticFeedback()
                onDismissRequest()
                onDelete()
            },
            onOpenLink = {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                onDismissRequest()
                uriHandler.openUri(videoUrl)
            },
            onShareFile = {
                view.slightHapticFeedback()
                FileUtil.createIntentForSharingFile(videoPath)?.runCatching {
                    context.startActivity(Intent.createChooser(this, shareTitle))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun DrawerPreview() {
    SealTheme {
        VideoDetailDrawerImpl(
            sheetState =
                with(LocalDensity.current) {
                    SheetState(
                        skipPartiallyExpanded = true,
                        positionalThreshold = { 56.dp.toPx() },
                        velocityThreshold = { 125.dp.toPx() },
                        initialValue = SheetValue.Expanded,
                    )
                },
            onReDownload = {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VideoDetailDrawerImpl(
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    title: String = stringResource(id = R.string.video_title_sample_text),
    author: String = stringResource(id = R.string.video_creator_sample_text),
    metadata: String = "",
    url: String = "https://www.example.com",
    onDismissRequest: () -> Unit = {},
    isFileAvailable: Boolean = true,
    onReDownload: (() -> Unit) = {},
    onDelete: () -> Unit = {},
    onOpenLink: () -> Unit = {},
    onShareFile: () -> Unit = {},
) {
    val clipboardManager = LocalClipboardManager.current
    val context = LocalContext.current
    SealModalBottomSheet(
        sheetState = sheetState,
        contentPadding = PaddingValues(horizontal = 20.dp),
        onDismissRequest = onDismissRequest,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
            SelectionContainer {
                Text(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            if (author != "playlist" && author != "null" && author.isNotBlank()) {
                SelectionContainer {
                    Text(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        text = author,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (metadata.isNotBlank()) {
                Text(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    text = metadata,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Row(modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth()) {
            LongTapTextButton(
                onClick = {
                    clipboardManager.setText(AnnotatedString(url))
                    ToastUtil.makeToast(context.getString(R.string.link_copied))
                },
                onClickLabel = stringResource(id = R.string.copy_link),
                onLongClick = onOpenLink,
                onLongClickLabel = stringResource(R.string.open_url),
            ) {
                Icon(Icons.Outlined.Link, stringResource(R.string.video_url))
                Text(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                    text = url,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(top = 24.dp, bottom = 16.dp)
                    .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            OutlinedButtonWithIcon(
                modifier = Modifier.padding(horizontal = 12.dp),
                onClick = onDelete,
                icon = Icons.Outlined.Delete,
                text = stringResource(R.string.remove),
            )
            if (isFileAvailable) {
                FilledTonalButtonWithIcon(
                    onClick = onShareFile,
                    icon = Icons.Outlined.Share,
                    text = stringResource(R.string.share),
                )
            } else {
                FilledTonalButtonWithIcon(
                    onClick = onReDownload,
                    icon = Icons.Outlined.FileDownload,
                    text = stringResource(R.string.redownload),
                    colors =
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        ),
                )
            }
        }
    }
}
