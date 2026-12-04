/*
 * Nextcloud Talk - Android Client
 *
 * SPDX-FileCopyrightText: 2026 Nextcloud GmbH and Nextcloud contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package com.nextcloud.talk.data.database.migrations

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.gson.JsonParser
import com.nextcloud.talk.data.source.local.TalkDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class FederatedUploadMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val databaseName = "federated-migration-test"

    @After
    fun cleanUp() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun migrationPreservesAccountsAndCreatesReferenceTable() {
        val schemaPath = File("schemas", "com.nextcloud.talk.data.source.local.TalkDatabase")
        val schemaFile = listOf(File(schemaPath, "28.json"), File(File("app", schemaPath.path), "28.json"))
            .first { it.isFile }
        val schema = JsonParser.parseString(schemaFile.readText()).asJsonObject.getAsJsonObject("database")
        val databaseFile = context.getDatabasePath(databaseName)
        databaseFile.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { database ->
            schema.getAsJsonArray("entities").forEach { element ->
                val entity = element.asJsonObject
                val table = entity.get("tableName").asString
                database.execSQL(entity.get("createSql").asString.replace("\${TABLE_NAME}", table))
                entity.getAsJsonArray("indices")?.forEach {
                    database.execSQL(it.asJsonObject.get("createSql").asString.replace("\${TABLE_NAME}", table))
                }
            }
            schema.getAsJsonArray("setupQueries").forEach { database.execSQL(it.asString) }
            database.execSQL(
                "INSERT INTO User(id, userId, username, baseUrl, current, scheduledForDeletion) " +
                    "VALUES (1, 'user', 'user', 'https://example.test', 1, 0)"
            )
            database.version = 28
        }

        val room = Room.databaseBuilder(context, TalkDatabase::class.java, databaseName)
            .allowMainThreadQueries().build()
        try {
            val database = room.openHelper.writableDatabase
            database.query("SELECT userId FROM User WHERE id = 1").use { cursor ->
                assertEquals(true, cursor.moveToFirst())
                assertEquals("user", cursor.getString(0))
            }
            database.query("SELECT uploadReferenceId, fileReferenceId FROM FederatedUploadReferences").use { cursor ->
                assertEquals(2, cursor.columnCount)
            }
            assertEquals(29, database.version)
        } finally {
            room.close()
        }
    }
}
