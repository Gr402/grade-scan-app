package com.gradescan.local.domain.identity

import com.gradescan.local.domain.model.IdentityState
import com.gradescan.local.domain.model.ParsedFields
import com.gradescan.local.domain.model.RosterStudent

data class CandidateAssessment(
    val student: RosterStudent,
    val exactNameFrames: Int,
    val nearNameFrames: Int,
    val idExactFrames: Int,
    val classExactFrames: Int,
    val cleanFrames: Int,
    val conflictFrames: Int,
    val ready: Boolean,
)

data class IdentityAssessment(
    val state: IdentityState,
    val candidates: List<CandidateAssessment>,
    val resolvedStudentId: String?,
    val atMonoMs: Long,
    val reason: String,
)

/**
 * Framework-free, stateful identity accumulation for one encounter (episode).
 *
 * This is a deliberately conservative baseline implementing the confirmed defaults:
 * - name triggers candidates; student number/class are cross verification only;
 * - a globally unique exact name is READY from a single fresh exact-name frame (user-confirmed
 *   default). Entry can begin immediately; continued scanning and cross fields keep upgrading
 *   the confidence evidence without delaying entry;
 * - a name shared by multiple students requires an exact unique student number (name alone
 *   or class-only never auto-binds);
 * - glyph-similar (one-edit) names are candidates for manual resolution only;
 * - hard contradictions block READY; missing fields are unknown, not contradictions;
 * - repeated same-frame evidence is temporal persistence, not independent probability.
 *
 * All thresholds are constructor parameters so real-device calibration is testable.
 */
class IdentityEngine(
    private val roster: RosterIndex,
    private val evidenceWindowMs: Long = 2_500,
    private val freshSupportMs: Long = 1_100,
) {
    private data class Timed(
        val at: Long,
        val nameNorm: String?,
        val numberNorm: String?,
        val classNorm: String?,
    )

    private val history = ArrayList<Timed>()

    fun reset() {
        history.clear()
    }

    fun observe(fields: ParsedFields, nowMonoMs: Long): IdentityAssessment {
        history.removeAll { nowMonoMs - it.at > evidenceWindowMs || it.at > nowMonoMs }
        val nameNorm = fields.name?.let(Normalizer::normalizeName)?.takeIf { it.isNotEmpty() }
        val numberNorm = fields.studentNumber?.let(Normalizer::normalizeStudentNumber)
        val classNorm = fields.className?.let(Normalizer::normalizeClassName)?.takeIf { it.isNotEmpty() }
        if (nameNorm == null && numberNorm == null && classNorm == null) {
            return IdentityAssessment(IdentityState.IDLE, emptyList(), null, nowMonoMs, "无可用身份字段")
        }
        history.add(Timed(nowMonoMs, nameNorm, numberNorm, classNorm))
        if (nameNorm == null) {
            return IdentityAssessment(IdentityState.UNMATCHED, emptyList(), null, nowMonoMs, "姓名不可用")
        }
        history.removeAll { nowMonoMs - it.at > evidenceWindowMs }

        // First pass: find every name-triggered candidate over the surviving observation window.
        val candidatesById = LinkedHashMap<String, RosterStudent>()
        for (obs in history) {
            val n = obs.nameNorm ?: continue
            val exact = roster.byName[n].orEmpty()
            if (exact.isNotEmpty()) {
                exact.forEach { candidatesById.putIfAbsent(it.studentId, it) }
            } else {
                roster.nearName(n).forEach { candidatesById.putIfAbsent(it.studentId, it) }
            }
        }
        if (candidatesById.isEmpty()) {
            return IdentityAssessment(IdentityState.UNMATCHED, emptyList(), null, nowMonoMs, "没有姓名候选")
        }

        val anyGlobalConflict = history.any { obs -> observationConflict(obs) }
        val freshCutoff = nowMonoMs - freshSupportMs
        val assessments = candidatesById.values.map { student ->
            var exactFrames = 0
            var nearFrames = 0
            var idFrames = 0
            var classFrames = 0
            var conflicts = 0
            var freshSupport = false
            for (obs in history) {
                val n = obs.nameNorm ?: continue
                val exactHits = roster.byName[n].orEmpty()
                val nearHits = if (exactHits.isEmpty() && n.length >= 2 && student.normalizedName.length >= 2) {
                    roster.nearName(n)
                } else emptyList()
                val primaryHit = if (exactHits.isNotEmpty()) exactHits.any { it.studentId == student.studentId }
                else nearHits.any { it.studentId == student.studentId }
                if (primaryHit) {
                    if (exactHits.isNotEmpty()) exactFrames++ else nearFrames++
                }
                if (obs.numberNorm != null && student.normalizedStudentNumber != null &&
                    obs.numberNorm == student.normalizedStudentNumber
                ) idFrames++
                val classMatches = obs.classNorm != null && normClass(student) == obs.classNorm
                if (classMatches) classFrames++
                val conflict = candidateConflict(student, obs)
                if (conflict) conflicts++
                if (primaryHit && !conflict && obs.at >= freshCutoff) {
                    freshSupport = true
                }
            }
            // Total clean frames over the whole evidence window (freshness is checked separately).
            var totalClean = 0
            for (obs in history) {
                val n = obs.nameNorm ?: continue
                val exactHits = roster.byName[n].orEmpty()
                val nearHits = if (exactHits.isEmpty() && n.length >= 2 && student.normalizedName.length >= 2) roster.nearName(n) else emptyList()
                val primaryHit = if (exactHits.isNotEmpty()) exactHits.any { it.studentId == student.studentId }
                else nearHits.any { it.studentId == student.studentId }
                if (primaryHit && !candidateConflict(student, obs)) totalClean++
            }
            val globallyUniqueExactName = roster.byName[student.normalizedName]?.size == 1 && exactFrames > 0
            val ready = when {
                anyGlobalConflict || conflicts > 0 || !freshSupport -> false
                globallyUniqueExactName -> totalClean >= 1
                roster.byName[student.normalizedName]?.size?.let { it > 1 } == true ->
                    // Stronger cross evidence required for a same-name group.
                    idFrames >= 1 && totalClean >= 1
                else -> false // near-name only: never auto in baseline
            }
            CandidateAssessment(
                student = student,
                exactNameFrames = exactFrames,
                nearNameFrames = nearFrames,
                idExactFrames = idFrames,
                classExactFrames = classFrames,
                cleanFrames = totalClean,
                conflictFrames = conflicts,
                ready = ready,
            )
        }.sortedWith(compareByDescending<CandidateAssessment> { it.ready }
            .thenByDescending { it.exactNameFrames }
            .thenByDescending { it.idExactFrames }
            .thenByDescending { it.classExactFrames })

        val readyOnes = assessments.filter { it.ready }
        return when {
            anyGlobalConflict -> IdentityAssessment(
                IdentityState.CONFLICT, assessments, null, nowMonoMs, "姓名/学号/班级的强证据互相矛盾"
            )
            readyOnes.size == 1 -> IdentityAssessment(
                IdentityState.READY, assessments, readyOnes.single().student.studentId, nowMonoMs, "达到可录入标准"
            )
            readyOnes.size > 1 -> IdentityAssessment(
                IdentityState.TENTATIVE, assessments.map { it.copy(ready = false) }, null, nowMonoMs,
                "多个候选同时达到条件，需人工选择"
            )
            assessments.all { it.conflictFrames > 0 } -> IdentityAssessment(
                IdentityState.CONFLICT, assessments, null, nowMonoMs, "候选与交叉字段矛盾"
            )
            else -> IdentityAssessment(
                IdentityState.TENTATIVE, assessments, null, nowMonoMs, "已有候选，等待进一步证据或人工选择"
            )
        }
    }

    private fun normClass(s: RosterStudent): String = Normalizer.normalizeClassName(s.className)

    private fun observationConflict(obs: Timed): Boolean {
        val exact = obs.nameNorm?.let { roster.byName[it] }.orEmpty()
        val numberHits = obs.numberNorm?.let { roster.byNumber[it] }.orEmpty()
        val classMembers = obs.classNorm?.let { roster.classMembers[it] }.orEmpty()
        val hasNumberObservation = obs.numberNorm != null
        val classKnown = classMembers.isNotEmpty()
        if (exact.isNotEmpty()) {
            if (numberHits.isNotEmpty() && exact.none { e -> numberHits.any { it.studentId == e.studentId } }) return true
            if (classKnown && exact.none { e -> classMembers.any { it.studentId == e.studentId } }) return true
            if (numberHits.isNotEmpty() && classKnown && numberHits.none { n -> classMembers.any { it.studentId == n.studentId } }) return true
            if (hasNumberObservation && numberHits.isEmpty() &&
                exact.none { it.normalizedStudentNumber == obs.numberNorm } &&
                exact.any { it.normalizedStudentNumber != null }
            ) return true
            return false
        }
        val near = obs.nameNorm?.let { if (it.length >= 2) roster.nearName(it) else emptyList() }.orEmpty()
        if (near.isEmpty()) return false
        if (numberHits.isNotEmpty() && near.none { n -> numberHits.any { it.studentId == n.studentId } }) return true
        if (classKnown && near.none { n -> classMembers.any { it.studentId == n.studentId } }) return true
        if (hasNumberObservation && numberHits.isEmpty() &&
            near.none { it.normalizedStudentNumber == obs.numberNorm } && near.any { it.normalizedStudentNumber != null }
        ) return true
        return false
    }

    private fun candidateConflict(student: RosterStudent, obs: Timed): Boolean {
        if (obs.numberNorm != null && student.normalizedStudentNumber != null &&
            obs.numberNorm != student.normalizedStudentNumber
        ) return true
        if (obs.classNorm != null) {
            val members = roster.classMembers[obs.classNorm]
            if (!members.isNullOrEmpty() && members.none { it.studentId == student.studentId }) return true
        }
        return false
    }
}

/** Immutable roster index used by the identity engine; global by design (no class scoping). */
class RosterIndex(val students: List<RosterStudent>) {
    val byName: Map<String, List<RosterStudent>> =
        students.filter { it.normalizedName.isNotEmpty() }.groupBy { it.normalizedName }
    val byNumber: Map<String, List<RosterStudent>> =
        students.filter { it.normalizedStudentNumber != null }.groupBy { it.normalizedStudentNumber!! }
    private val classNormByStudent: Map<String, String> =
        students.associate { it.studentId to Normalizer.normalizeClassName(it.className) }
    val classMembers: Map<String, List<RosterStudent>> =
        students.groupBy { classNormByStudent.getValue(it.studentId) }

    fun nearName(norm: String): List<RosterStudent> {
        if (norm.length < 2) return emptyList()
        val out = ArrayList<RosterStudent>()
        for (s in students) {
            if (s.normalizedName == norm || s.normalizedName.length < 2) continue
            if (withinOneEdit(norm, s.normalizedName)) out.add(s)
        }
        return out
    }

    fun classMatches(student: RosterStudent, classNorm: String?): Boolean =
        classNorm != null && classNormByStudent[student.studentId] == classNorm

    companion object {
        /** True for a substitution, insertion, or deletion of exactly one character. */
        fun withinOneEdit(a: String, b: String): Boolean {
            if (a == b) return true
            if (kotlin.math.abs(a.length - b.length) > 1) return false
            if (a.length == b.length) {
                var diff = 0
                for (i in a.indices) if (a[i] != b[i]) diff++
                return diff == 1
            }
            val shorter = if (a.length < b.length) a else b
            val longer = if (a.length < b.length) b else a
            var i = 0
            var j = 0
            var skipped = false
            while (i < shorter.length && j < longer.length) {
                if (shorter[i] == longer[j]) { i++; j++ }
                else {
                    if (skipped) return false
                    skipped = true
                    j++
                }
            }
            return true
        }
    }
}
