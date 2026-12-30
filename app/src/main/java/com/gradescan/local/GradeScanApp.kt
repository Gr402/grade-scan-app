package com.gradescan.local

import android.app.Application
import android.content.Context
import com.gradescan.local.data.DataMaintenanceRepository
import com.gradescan.local.data.GradeRepository
import com.gradescan.local.data.RosterImporter
import com.gradescan.local.data.db.AppDatabase
import com.gradescan.local.domain.grade.DigitClassifier
import com.gradescan.local.domain.grade.GradeVision
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("gradescan_local_prefs", Context.MODE_PRIVATE)

    var activeTaskId: String?
        get() = prefs.getString("active_task_id", null)
        set(value) = prefs.edit().putString("active_task_id", value).apply()

    /** Normalized [left, top, right, bottom] identity ROI in the rotated analysis frame. */
    var identityRoi: String?
        get() = prefs.getString("identity_roi", null)
        set(value) = prefs.edit().putString("identity_roi", value).apply()

    var lastSessionId: String?
        get() = prefs.getString("last_session_id", null)
        set(value) = prefs.edit().putString("last_session_id", value).apply()

    /** Camera-helper switch "红笔推荐": ON auto-fills single stable suggestions unless manually edited. */
    var redRecommendEnabled: Boolean
        get() = prefs.getBoolean("red_recommend_enabled", true)
        set(value) = prefs.edit().putBoolean("red_recommend_enabled", value).apply()

    /** Learning mode: shows the exclusive "拍照" key, suppresses auto OCR recommendation, binds manual scores as labels. */
    var trainingModeEnabled: Boolean
        get() = prefs.getBoolean("training_mode_enabled", false)
        set(value) = prefs.edit().putBoolean("training_mode_enabled", value).apply()

    /** True after the user has already seen the system camera-permission dialog once. */
    var cameraPermissionRequested: Boolean
        get() = prefs.getBoolean("camera_permission_requested", false)
        set(value) = prefs.edit().putBoolean("camera_permission_requested", value).apply()
}

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val db: AppDatabase = AppDatabase.build(appContext)
    val rosterImporter: RosterImporter = RosterImporter(db, appContext.filesDir)
    val gradeRepository: GradeRepository = GradeRepository(db)
    val dataMaintenance: DataMaintenanceRepository = DataMaintenanceRepository(db, appContext.filesDir)
    val prefs: AppPreferences = AppPreferences(appContext)
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** ~0.4 MB pure-Kotlin synthetic digit baseline; loaded lazily on the first red frame. */
    val gradeClassifier: DigitClassifier by lazy {
        val bytes = appContext.assets.open(GRADE_MODEL_ASSET).use { it.readBytes() }
        DigitClassifier(bytes)
    }
    val gradeVision: GradeVision by lazy { GradeVision(gradeClassifier) }

    companion object {
        const val GRADE_MODEL_ASSET = "grade_digits_v1.bin"
    }
}

class GradeScanApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Any draft that survived a kill is idempotently committed before the UI can claim saved state.
        container.applicationScope.launchSafely {
            container.gradeRepository.recoverPendingDrafts(System.currentTimeMillis())
        }
    }
}

/** Runs a fire-and-forget startup task; failures are intentionally contained. */
fun kotlinx.coroutines.CoroutineScope.launchSafely(block: suspend () -> Unit): kotlinx.coroutines.Job =
    launch {
        runCatching { block() }
    }
