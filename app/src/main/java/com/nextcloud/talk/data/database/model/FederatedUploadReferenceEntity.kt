/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.data.database.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(
    tableName = "FederatedUploadReferences",
    primaryKeys = ["internalConversationId", "uploadReferenceId", "fileReferenceId"],
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["internalId"],
            childColumns = ["internalConversationId"],
            onDelete = ForeignKey.CASCADE,
            onUpdate = ForeignKey.CASCADE
        )
    ],
    indices = [Index("internalConversationId")]
)
data class FederatedUploadReferenceEntity(
    val internalConversationId: String,
    val uploadReferenceId: String,
    val fileReferenceId: String,
    val createdAt: Long
)
