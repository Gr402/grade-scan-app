package com.gradescan.local.data

import androidx.room.withTransaction
import com.gradescan.local.data.db.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Transactional destructive maintenance for one loaded task.
 *
 * - [clearEnteredData] wipes grades, drafts, audits, scan/OCR activity, exceptions and settlement
 *   reports but keeps the roster, workspaces, task and source workbook.
 * - [clearLoadedRoster] removes the task and all of its rows, then deletes roster/workbook rows
 *   only when no other task still references them, plus the orphaned app-private workbook copy.
 *
 * Other tasks (including other tasks from the same workbook) are never modified.
 */
class DataMaintenanceRepository(
    private val db: AppDatabase,
    private val filesDir: File,
) {
    private val maintenance = db.maintenanceDao()

    suspend fun clearEnteredData(taskId: String, now: Long) {
        withContext(Dispatchers.IO) {
            db.withTransaction {
                requireNotNull(db.rosterDao().getTask(taskId)) { "当前没有已加载的表格" }
                deleteTaskActivity(taskId)
                maintenance.resetGradesForTask(taskId, now)
                maintenance.resetWorkspaceActivityForTask(taskId)
            }
        }
    }

    suspend fun clearLoadedRoster(taskId: String) {
        withContext(Dispatchers.IO) {
            var orphanWorkbook: Pair<String, String>? = null
            db.withTransaction {
                val task = requireNotNull(db.rosterDao().getTask(taskId)) { "当前没有已加载的表格" }
                val workbook = db.rosterDao().getWorkbook(task.workbookId)
                deleteTaskActivity(taskId)
                maintenance.deleteGradesForTask(taskId)
                maintenance.deleteWorkspacesForTask(taskId)
                maintenance.deleteWorkItemsForTask(taskId)
                maintenance.deleteBatchesForTask(taskId)
                maintenance.deleteTask(taskId)

                if (maintenance.countTasksForRosterImport(task.rosterImportId) == 0) {
                    maintenance.deleteRosterEntriesForImport(task.rosterImportId)
                    maintenance.deleteClassesForImport(task.rosterImportId)
                    maintenance.deleteRosterImport(task.rosterImportId)
                }
                if (maintenance.countImportsForWorkbook(task.workbookId) == 0) {
                    maintenance.deleteWorkbook(task.workbookId)
                    workbook?.let { orphanWorkbook = it.workbookId to it.format }
                }
                maintenance.deleteOrphanStudents()
            }
            orphanWorkbook?.let { (workbookId, format) ->
                // Best effort: the database is already consistent even if the file cannot be removed.
                runCatching { SourceWorkbookStore.delete(filesDir, workbookId, format) }
            }
        }
    }

    private suspend fun deleteTaskActivity(taskId: String) {
        maintenance.deleteDraftsForTask(taskId)
        maintenance.deleteCandidatesForTask(taskId)
        maintenance.deleteObservationsForTask(taskId)
        maintenance.deleteEpisodesForTask(taskId)
        maintenance.deleteScanEventsForTask(taskId)
        maintenance.deleteExceptionsForTask(taskId)
        maintenance.deleteSettlementsForTask(taskId)
        maintenance.deleteAuditsForTask(taskId)
        maintenance.deleteSessionsForTask(taskId)
    }
}
