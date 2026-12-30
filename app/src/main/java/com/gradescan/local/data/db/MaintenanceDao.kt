package com.gradescan.local.data.db

import androidx.room.Dao
import androidx.room.Query

/**
 * Bulk maintenance queries for user-initiated "clear entered data" and "clear loaded table".
 * These are the only destructive paths for a loaded task; they never touch other tasks.
 * No table has a foreign key, so child rows are removed explicitly in dependency order.
 */
@Dao
interface MaintenanceDao {
    // ---------- activity shared by "clear entered data" and "clear loaded table" ----------

    @Query(
        """DELETE FROM grade_edit_draft WHERE workspace_id IN (
               SELECT sw.workspace_id FROM student_workspace sw
               JOIN batch b ON b.batch_id = sw.batch_id
               WHERE b.task_id = :taskId)"""
    )
    suspend fun deleteDraftsForTask(taskId: String)

    @Query("DELETE FROM audit_event WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)")
    suspend fun deleteAuditsForTask(taskId: String)

    @Query(
        """DELETE FROM ocr_candidate
           WHERE workspace_id IN (
               SELECT sw.workspace_id FROM student_workspace sw
               JOIN batch b ON b.batch_id = sw.batch_id
               WHERE b.task_id = :taskId)
              OR session_id IN (SELECT session_id FROM scan_session WHERE task_id = :taskId)"""
    )
    suspend fun deleteCandidatesForTask(taskId: String)

    @Query(
        """DELETE FROM ocr_observation
           WHERE session_id IN (SELECT session_id FROM scan_session WHERE task_id = :taskId)
              OR episode_id IN (
                  SELECT episode_id FROM identity_episode
                  WHERE session_id IN (SELECT session_id FROM scan_session WHERE task_id = :taskId))"""
    )
    suspend fun deleteObservationsForTask(taskId: String)

    @Query("DELETE FROM identity_episode WHERE session_id IN (SELECT session_id FROM scan_session WHERE task_id = :taskId)")
    suspend fun deleteEpisodesForTask(taskId: String)

    @Query(
        """DELETE FROM scan_event
           WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)
              OR session_id IN (SELECT session_id FROM scan_session WHERE task_id = :taskId)"""
    )
    suspend fun deleteScanEventsForTask(taskId: String)

    @Query("DELETE FROM exception_case WHERE task_id = :taskId")
    suspend fun deleteExceptionsForTask(taskId: String)

    @Query(
        """DELETE FROM settlement_report
           WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)
              OR batch_id = :taskId"""
    )
    suspend fun deleteSettlementsForTask(taskId: String)

    @Query("DELETE FROM scan_session WHERE task_id = :taskId")
    suspend fun deleteSessionsForTask(taskId: String)

    // ---------- clear entered data: keep task, roster, workspaces and source workbook ----------

    @Query(
        """UPDATE grade_current
           SET value = NULL, revision = 0, updated_at = :now, last_audit_id = NULL
           WHERE workspace_id IN (
               SELECT sw.workspace_id FROM student_workspace sw
               JOIN batch b ON b.batch_id = sw.batch_id
               WHERE b.task_id = :taskId)"""
    )
    suspend fun resetGradesForTask(taskId: String, now: Long)

    @Query(
        """UPDATE student_workspace
           SET activation_count = 0, first_activated_at = NULL, last_activated_at = NULL,
               last_session_id = NULL, last_episode_id = NULL
           WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)"""
    )
    suspend fun resetWorkspaceActivityForTask(taskId: String)

    // ---------- clear loaded table: remove the task and its roster/workspace rows ----------

    @Query(
        """DELETE FROM grade_current WHERE workspace_id IN (
               SELECT sw.workspace_id FROM student_workspace sw
               JOIN batch b ON b.batch_id = sw.batch_id
               WHERE b.task_id = :taskId)"""
    )
    suspend fun deleteGradesForTask(taskId: String)

    @Query("DELETE FROM student_workspace WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)")
    suspend fun deleteWorkspacesForTask(taskId: String)

    @Query("DELETE FROM work_item WHERE batch_id IN (SELECT batch_id FROM batch WHERE task_id = :taskId)")
    suspend fun deleteWorkItemsForTask(taskId: String)

    @Query("DELETE FROM batch WHERE task_id = :taskId")
    suspend fun deleteBatchesForTask(taskId: String)

    @Query("DELETE FROM collection_task WHERE task_id = :taskId")
    suspend fun deleteTask(taskId: String)

    @Query("SELECT COUNT(*) FROM collection_task WHERE roster_import_id = :rosterImportId")
    suspend fun countTasksForRosterImport(rosterImportId: String): Int

    @Query("DELETE FROM roster_entry WHERE roster_import_id = :rosterImportId")
    suspend fun deleteRosterEntriesForImport(rosterImportId: String)

    @Query("DELETE FROM school_class WHERE roster_import_id = :rosterImportId")
    suspend fun deleteClassesForImport(rosterImportId: String)

    @Query("DELETE FROM roster_import WHERE roster_import_id = :rosterImportId")
    suspend fun deleteRosterImport(rosterImportId: String)

    @Query("SELECT COUNT(*) FROM roster_import WHERE workbook_id = :workbookId")
    suspend fun countImportsForWorkbook(workbookId: String): Int

    @Query("DELETE FROM workbook WHERE workbook_id = :workbookId")
    suspend fun deleteWorkbook(workbookId: String)

    @Query("DELETE FROM student WHERE student_id NOT IN (SELECT student_id FROM roster_entry)")
    suspend fun deleteOrphanStudents()
}
