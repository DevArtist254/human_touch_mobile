package com.purveyor.ops.lifecycle.ui

import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.data.AdminPromptRepository
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.AutoHeadSchedule
import com.purveyor.ops.lifecycle.domain.FilterDecisionEvaluation
import com.purveyor.ops.lifecycle.domain.MaintenanceCycleInput
import com.purveyor.ops.time.TimeAuthorityClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AdminFilterPromptsUiState(
    val assetId: String = "RO-PLANT-01",
    val prompts: List<AdminActionPrompt> = emptyList(),
    val latestEvaluations: List<FilterDecisionEvaluation> = emptyList(),
    val showResolved: Boolean = false,
    val statusBanner: String? = null,
) {
    val openCriticalCount: Int
        get() = prompts.count {
            it.status != AdminPromptStatus.RESOLVED && it.severity.wireName == "CRITICAL"
        }

    val openWarningCount: Int
        get() = prompts.count {
            it.status != AdminPromptStatus.RESOLVED && it.severity.wireName == "WARNING"
        }
}

/**
 * Unidirectional StateFlow controller for the System Admin Filter-Change Decision & Prompts view.
 */
class AdminFilterPromptsViewModel(
    private val repository: AdminPromptRepository,
    private val clock: TimeAuthorityClock,
    initialAssetId: String = "RO-PLANT-01",
) {
    private val _uiState = MutableStateFlow(AdminFilterPromptsUiState(assetId = initialAssetId))
    val uiState: StateFlow<AdminFilterPromptsUiState> = _uiState.asStateFlow()

    init {
        evaluateAndRefresh(initialAssetId)
    }

    fun evaluateAndRefresh(assetId: String = _uiState.value.assetId) {
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val evals = repository.evaluateAsset(assetId = assetId, nowIsoUtc = nowIso)
        val createdCount = evals.sumOf { it.createdPrompts.size }
        val updatedCount = evals.sumOf { it.updatedPrompts.size }
        val dedupCount = evals.sumOf { it.deduplicatedReasons.size }
        val list = repository.listPrompts(assetId = assetId, includeResolved = _uiState.value.showResolved)
        _uiState.update {
            it.copy(
                assetId = assetId,
                prompts = list,
                latestEvaluations = evals,
                statusBanner = "Evaluated ${evals.size} filter unit(s): $createdCount new, $updatedCount escalated, $dedupCount deduplicated.",
            )
        }
    }

    fun toggleShowResolved(show: Boolean) {
        val assetId = _uiState.value.assetId
        _uiState.update {
            it.copy(
                showResolved = show,
                prompts = repository.listPrompts(assetId = assetId, includeResolved = show),
            )
        }
    }

    fun logBackwashAndReEvaluate(
        unitId: String,
        preFlowM3h: Double?,
        postFlowM3h: Double?,
        preDeltaPBar: Double?,
        postDeltaPBar: Double?,
        postTurbidityNtu: Double?,
        observedSchedule: AutoHeadSchedule? = null,
    ): FilterDecisionEvaluation? {
        val assetId = _uiState.value.assetId
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val eval = repository.recordMaintenanceCycleAndEvaluate(
            assetId = assetId,
            unitId = unitId,
            cycle = MaintenanceCycleInput(
                cycleType = "BACKWASH",
                preFlowM3h = preFlowM3h,
                postFlowM3h = postFlowM3h,
                preDeltaPBar = preDeltaPBar,
                postDeltaPBar = postDeltaPBar,
                postTurbidityNtu = postTurbidityNtu,
                observedAutoSchedule = observedSchedule,
            ),
            nowIsoUtc = nowIso,
        )
        val list = repository.listPrompts(assetId = assetId, includeResolved = _uiState.value.showResolved)
        _uiState.update {
            it.copy(
                prompts = list,
                statusBanner = eval?.let { e -> "Backwash logged for ${e.unitName}: ${e.decisionAction.label}." }
                    ?: "Filter unit $unitId not found.",
            )
        }
        return eval
    }

    fun acknowledgePrompt(promptId: String) {
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        repository.updatePromptStatus(promptId, AdminPromptStatus.ACKNOWLEDGED, nowIso)
        refreshList("Prompt acknowledged.")
    }

    fun resolvePrompt(promptId: String) {
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        repository.updatePromptStatus(promptId, AdminPromptStatus.RESOLVED, nowIso)
        refreshList("Prompt resolved.")
    }

    /**
     * One-click Admin action preparing a replacement [JobCard] and linking it to the prompt.
     */
    fun createReplacementJobCard(promptId: String): JobCard? {
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val result = repository.prepareReplacementJobCard(promptId, nowIso) ?: return null
        refreshList("Prepared Replacement Job Card ${result.second.jobCardNo} (ERPNext stock check: ${result.first.evidenceSnapshot.replacementPartItemCode}).")
        return result.second
    }

    private fun refreshList(banner: String) {
        val state = _uiState.value
        _uiState.update {
            it.copy(
                prompts = repository.listPrompts(assetId = state.assetId, includeResolved = state.showResolved),
                statusBanner = banner,
            )
        }
    }
}
