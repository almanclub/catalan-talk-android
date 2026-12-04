/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.chat.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.nextcloud.talk.R
import com.nextcloud.talk.chat.viewmodels.PendingAttachment
import com.nextcloud.talk.chat.viewmodels.PendingAttachmentsState
import com.nextcloud.talk.utils.DrawableUtils

@Composable
fun PendingAttachments(
    state: PendingAttachmentsState,
    onAdd: () -> Unit,
    onRemove: (PendingAttachment) -> Unit,
    onCompressChange: (Boolean) -> Unit
) {
    if (state.files.isEmpty() && state.copying == 0) return
    val context = LocalContext.current
    Column(Modifier.padding(8.dp)) {
        if (state.copying > 0) LinearProgressIndicator()
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(state.files, key = { it.uri.toString() }) { file ->
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (file.mimeType.startsWith("image/")) {
                            AsyncImage(
                                model = file.uri,
                                contentDescription = file.file.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(64.dp)
                            )
                        } else {
                            Icon(
                                painterResource(DrawableUtils.getDrawableResourceIdForMimeType(file.mimeType)),
                                contentDescription = file.file.name,
                                modifier = Modifier.size(64.dp)
                            )
                        }
                        IconButton(onClick = { onRemove(file) }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.nc_remove_file))
                        }
                    }
                    Text(file.file.name, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    Text(Formatter.formatShortFileSize(context, file.size), style = MaterialTheme.typography.labelSmall)
                }
            }
            item {
                IconButton(onClick = onAdd) {
                    Icon(Icons.Default.Add, contentDescription = stringResource(R.string.nc_add_more_files))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = state.compress, onCheckedChange = onCompressChange)
            Text(
                stringResource(
                    if (state.compress) R.string.nc_media_quality_reduced else R.string.nc_media_quality_original
                ),
                modifier = Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.labelMedium
            )
        }
    }
}
