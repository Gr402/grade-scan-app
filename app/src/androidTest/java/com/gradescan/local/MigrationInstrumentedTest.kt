package com.gradescan.local

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.data.db.GradeEditDraftEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MigrationInstrumentedTest {
    @Test fun migrateV1ToV2PreservesDraftWithManualDefaultAndAddsOcrProvenance() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val target = instrumentation.targetContext
        val testAssets = instrumentation.context.assets
        val name = "migration-v1-v2-${UUID.randomUUID()}.db"
        val file = target.getDatabasePath(name)
        target.deleteDatabase(name)
        file.parentFile?.mkdirs()
        try {
            // Build a real v1 database from Room's exported, pinned schema (not a destructive open).
            val schema = JSONObject(
                testAssets.open("com.gradescan.local.data.db.AppDatabase/1.json")
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
            ).getJSONObject("database")
            assertEquals(1, schema.getInt("version"))
            val sqlite = SQLiteDatabase.openOrCreateDatabase(file, null)
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                sqlite.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (j in 0 until indices.length()) {
                    sqlite.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) sqlite.execSQL(setup.getString(i))
            sqlite.execSQL(
                "INSERT INTO grade_edit_draft (workspace_id,text,edit_seq,base_revision,op_id,updated_at,updated_session_id) " +
                    "VALUES ('ws-legacy','84',1,0,'legacy-op',123,NULL)"
            )
            sqlite.version = 1
            sqlite.close()
            assertTrue(file.exists())

            val room = Room.databaseBuilder(target, AppDatabase::class.java, name)
                .addMigrations(AppDatabase.MIGRATION_1_2)
                .allowMainThreadQueries()
                .build()
            try {
                val db = room.openHelper.writableDatabase
                assertEquals(2, db.version)
                val cols = ArrayList<String>()
                db.query("PRAGMA table_info(grade_edit_draft)").use { c ->
                    while (c.moveToNext()) cols.add(c.getString(c.getColumnIndexOrThrow("name")))
                }
                assertTrue(cols.containsAll(listOf("source", "source_candidate_id")))
                val dao = room.gradeDao()
                val old = runBlocking { dao.getDraft("ws-legacy") }!!
                assertEquals("84", old.text)
                assertEquals("MANUAL_KEYPAD", old.source)
                assertNull(old.sourceCandidateId)
                runBlocking {
                    dao.upsertDraft(
                        GradeEditDraftEntity(
                            workspaceId = "ws-new", text = "88", editSeq = 1, baseRevision = 0,
                            opId = "new-op", updatedAt = 200, updatedSessionId = "s1",
                            source = "OCR_ACCEPT", sourceCandidateId = "candidate-x",
                        )
                    )
                }
                val newer = runBlocking { dao.getDraft("ws-new") }!!
                assertEquals("OCR_ACCEPT", newer.source)
                assertEquals("candidate-x", newer.sourceCandidateId)
            } finally {
                room.close()
            }
        } finally {
            target.deleteDatabase(name)
        }
    }
}
