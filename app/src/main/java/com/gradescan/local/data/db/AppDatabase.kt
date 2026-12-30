package com.gradescan.local.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        WorkbookEntity::class, RosterImportEntity::class, SchoolClassEntity::class,
        StudentEntity::class, RosterEntryEntity::class, CollectionTaskEntity::class,
        BatchEntity::class, WorkItemEntity::class, StudentWorkspaceEntity::class,
        GradeCurrentEntity::class, GradeEditDraftEntity::class, AuditEventEntity::class,
        ScanSessionEntity::class, IdentityEpisodeEntity::class, OcrObservationEntity::class,
        ScanEventEntity::class, OcrCandidateEntity::class, OcrSampleEntity::class,
        ModelVersionEntity::class, ExceptionCaseEntity::class, SettlementReportEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun rosterDao(): RosterDao
    abstract fun gradeDao(): GradeDao
    abstract fun scanDao(): ScanDao
    abstract fun maintenanceDao(): MaintenanceDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "gradescan.db")
                .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                .addMigrations(MIGRATION_1_2)
                .addCallback(object : Callback() {
                    override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                        super.onOpen(db)
                        // Durable committed transactions across process death/reboot.
                        runCatching { db.execSQL("PRAGMA synchronous=FULL") }
                    }
                })
                .build()

        /**
         * v1 -> v2 only adds draft provenance columns. Existing grades/audits/candidates are
         * untouched; old drafts default to MANUAL_KEYPAD exactly like the phase-1 writer.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE grade_edit_draft ADD COLUMN source TEXT NOT NULL DEFAULT 'MANUAL_KEYPAD'")
                db.execSQL("ALTER TABLE grade_edit_draft ADD COLUMN source_candidate_id TEXT")
            }
        }
    }
}
