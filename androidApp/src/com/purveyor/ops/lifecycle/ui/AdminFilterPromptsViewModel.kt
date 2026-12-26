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
    val assignedAssetIds: List<String> = emptyList(),
    val restrictToAssignedAssets: Boolean = false,
    val prompts: List<AdminActionPrompt> = emptyList(),
    val latestEvaluations: List<FilterDecisionEvaluation> = emptyList(),
    val showResolved: Boolean = false,
    val statusBanner: String? = null,
) {
    val isUnassignedRestrictionActive: Boolean
        get() = restrictToAssignedAssets && assignedAssetIds.isEmpty()

    val openCriticalCount: Int
        get() = prompts.count {
            it.status != AdminPromptStatus.RESOLVED && it.severity.wireName == "CRITICAL"
        }

    val openWarningCount: Int
        get() = prompts.count {
            it.status != AdminPromptStatus.RESOLVED && it.severity.wireName == "WARNING"
        }

    val openActiveAlertCount: Int
        get() = prompts.count { it.status != AdminPromptStatus.RESOLVED }
}

/**
 * Unidirectional StateFlow controller for the Filter-Change Decision & Prompts view.
 *
 * When [restrictToAssignedAssets] is enabled (used in the Field Technician workspace), alerts and
 * unit evaluations are strictly scoped to assets where the technician currently holds an active
 * assigned Job Card. Unassigned technicians see zero alerts and cannot query unassigned assets.
 */
class AdminFilterPromptsViewModel(
    private val repository: AdminPromptRepository,
    private val clock: TimeAuthorityClock,
    initialAssetId: String = "RO-PLANT-01",
    restrictToAssignedAssets: Boolean = false,
) {
    private val _uiState = MutableStateFlow(
        AdminFilterPromptsUiState(
            assetId = if (restrictToAssignedAssets) "" else initialAssetId,
            restrictToAssignedAssets = restrictToAssignedAssets,
        ),
    )
    val uiState: StateFlow<AdminFilterPromptsUiState> = _uiState.asStateFlow()

    init {
        if (!restrictToAssignedAssets && initialAssetId.isNotBlank()) {
            evaluateAndRefresh(initialAssetId)
        }
    }

    /**
     * Synchronizes the technician's actively assigned asset IDs from their open Job Cards.
     * Clears all visible alerts and evaluations whenever [assignedAssetIds] is empty.
     */
    fun syncAssignedAssets(
        assignedAssetIds: List<String>,
        preferredAssetId: String? = null,
    ) {
        val cleaned = assignedAssetIds
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        if (cleaned.isEmpty()) {
            _uiState.update {
                it.copy(
                    assetId = "",
                    assignedAssetIds = emptyList(),
                    restrictToAssignedAssets = true,
                    prompts = emptyList(),
                    latestEvaluations = emptyList(),
                    statusBanner = null,
                )
            }
            return
        }

        val current = _uiState.value
        val normalizedPreferred = preferredAssetId?.trim()?.takeIf { it in cleaned }
        val resolvedSelection = when {
            cleaned.size == 1 -> cleaned.first()
            normalizedPreferred != null -> normalizedPreferred
            current.assetId.isNotBlank() && current.assetId in cleaned -> current.assetId
            else -> "" // Blank with >1 assigned assets = All Assigned Assets
        }

        val nowIso = clock.estimatedServerTimestampIsoUtc()
        // Evaluate every assigned asset so deduplicated alerts stay fresh across all assigned jobs
        val evalsByAsset = cleaned.associateWith { aid ->
            repository.evaluateAsset(assetId = aid, nowIsoUtc = nowIso)
        }
        val visibleAssets = if (resolvedSelection.isNotBlank()) listOf(resolvedSelection) else cleaned
        val visibleEvals = visibleAssets.flatMap { evalsByAsset[it].orEmpty() }
        val visiblePrompts = listPromptsForAssets(
            assetIds = visibleAssets,
            includeResolved = current.showResolved,
        )

        _uiState.update {
            it.copy(
                assetId = resolvedSelection,
                assignedAssetIds = cleaned,
                restrictToAssignedAssets = true,
                prompts = visiblePrompts,
                latestEvaluations = visibleEvals,
                statusBanner = if (visibleEvals.isEmpty()) {
                    null
                } else {
                    val createdCount = visibleEvals.sumOf { e -> e.createdPrompts.size }
                    val updatedCount = visibleEvals.sumOf { e -> e.updatedPrompts.size }
                    val dedupCount = visibleEvals.sumOf { e -> e.deduplicatedReasons.size }
                    "Evaluated ${visibleEvals.size} filter unit(s): $createdCount new, $updatedCount escalated, $dedupCount deduplicated."
                },
            )
        }
    }

    /**
     * Switches the filter chip between all assigned assets (`null` or blank) and a specific assigned asset.
     * Requests for unassigned assets are ignored.
     */
    fun selectAssignedAsset(targetAssetId: String?) {
        val state = _uiState.value
        if (!state.restrictToAssignedAssets) {
            val clean = targetAssetId?.trim().orEmpty()
            if (clean.isNotBlank()) evaluateAndRefresh(clean)
            return
        }
        if (state.assignedAssetIds.isEmpty()) {
            syncAssignedAssets(emptyList())
            return
        }
        val clean = targetAssetId?.trim().orEmpty()
        if (clean.isNotBlank() && clean !in state.assignedAssetIds) {
            _uiState.update {
                it.copy(statusBanner = "Alerts are restricted to assets assigned to your active Job Cards.")
            }
            return
        }
        val resolvedSelection = if (clean.isBlank() && state.assignedAssetIds.size == 1) {
            state.assignedAssetIds.first()
        } else {
            clean
        }
        val targets = if (resolvedSelection.isNotBlank()) listOf(resolvedSelection) else state.assignedAssetIds
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val evals = targets.flatMap { repository.evaluateAsset(assetId = it, nowIsoUtc = nowIso) }
        val prompts = listPromptsForAssets(assetIds = targets, includeResolved = state.showResolved)
        _uiState.update {
            it.copy(
                assetId = resolvedSelection,
                prompts = prompts,
                latestEvaluations = evals,
                statusBanner = null,
            )
        }
    }

    fun evaluateAndRefresh(assetId: String = _uiState.value.assetId) {
        val state = _uiState.value
        val cleanAssetId = assetId.trim()

        if (state.restrictToAssignedAssets) {
            if (state.assignedAssetIds.isEmpty()) {
                _uiState.update {
                    it.copy(
                        assetId = "",
                        prompts = emptyList(),
                        latestEvaluations = emptyList(),
                        statusBanner = null,
                    )
                }
                return
            }
            if (cleanAssetId.isNotBlank() && cleanAssetId !in state.assignedAssetIds) {
                _uiState.update {
                    it.copy(
                        statusBanner = "Alerts are restricted to assets assigned to your active Job Cards.",
                    )
                }
                return
            }
            val targets = if (cleanAssetId.isNotBlank()) listOf(cleanAssetId) else state.assignedAssetIds
            val nowIso = clock.estimatedServerTimestampIsoUtc()
            val evals = targets.flatMap { repository.evaluateAsset(assetId = it, nowIsoUtc = nowIso) }
            val createdCount = evals.sumOf { it.createdPrompts.size }
            val updatedCount = evals.sumOf { it.updatedPrompts.size }
            val dedupCount = evals.sumOf { it.deduplicatedReasons.size }
            val list = listPromptsForAssets(assetIds = targets, includeResolved = state.showResolved)
            _uiState.update {
                it.copy(
                    assetId = if (cleanAssetId.isNotBlank()) cleanAssetId else it.assetId,
                    prompts = list,
                    latestEvaluations = evals,
                    statusBanner = "Evaluated ${evals.size} filter unit(s): $createdCount new, $updatedCount escalated, $dedupCount deduplicated.",
                )
            }
            return
        }

        if (cleanAssetId.isBlank()) {
            _uiState.update {
                it.copy(
                    assetId = "",
                    prompts = emptyList(),
                    latestEvaluations = emptyList(),
                    statusBanner = null,
                )
            }
            return
        }

        val nowIso = clock.estimatedServerTimestampIsoUtc()
        val evals = repository.evaluateAsset(assetId = cleanAssetId, nowIsoUtc = nowIso)
        val createdCount = evals.sumOf { it.createdPrompts.size }
        val updatedCount = evals.sumOf { it.updatedPrompts.size }
        val dedupCount = evals.sumOf { it.deduplicatedReasons.size }
        val list = repository.listPrompts(assetId = cleanAssetId, includeResolved = state.showResolved)
        _uiState.update {
            it.copy(
                assetId = cleanAssetId,
                prompts = list,
                latestEvaluations = evals,
                statusBanner = "Evaluated ${evals.size} filter unit(s): $createdCount new, $updatedCount escalated, $dedupCount deduplicated.",
            )
        }
    }

    fun toggleShowResolved(show: Boolean) {
        val state = _uiState.value
        val targets = currentVisibleAssets(state)
        _uiState.update {
            it.copy(
                showResolved = show,
                prompts = listPromptsForAssets(assetIds = targets, includeResolved = show),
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
        val state = _uiState.value
        val assetId = state.assetId.ifBlank { state.assignedAssetIds.firstOrNull().orEmpty() }
        if (assetId.isBlank() || (state.restrictToAssignedAssets && assetId !in state.assignedAssetIds)) {
            return null
        }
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
        val targets = currentVisibleAssets(state)
        val list = listPromptsForAssets(assetIds = targets, includeResolved = state.showResolved)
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
     * Marks a prompt resolved locally after the technician completes its linked billable Work Done item
     * with after-work photo proof on Job Card Step 5/7.
     */
    fun markPromptResolvedFromWorkDone(promptId: String, jobCardNo: String? = null) {
        val cleanId = promptId.trim()
        if (cleanId.isBlank()) return
        val nowIso = clock.estimatedServerTimestampIsoUtc()
        repository.updatePromptStatus(cleanId, AdminPromptStatus.RESOLVED, nowIso)
        val suffix = jobCardNo?.takeIf { it.isNotBlank() }?.let { " via $it" }.orEmpty()
        refreshList("Alert auto-cleared$suffix after completion photo proof.")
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
        val targets = currentVisibleAssets(state)
        _uiState.update {
            it.copy(
                prompts = listPromptsForAssets(assetIds = targets, includeResolved = state.showResolved),
                statusBanner = if (state.isUnassignedRestrictionActive) null else banner,
            )
        }
    }

    private fun currentVisibleAssets(state: AdminFilterPromptsUiState): List<String> = when {
        state.restrictToAssignedAssets -> when {
            state.assignedAssetIds.isEmpty() -> emptyList()
            state.assetId.isNotBlank() && state.assetId in state.assignedAssetIds -> listOf(state.assetId)
            else -> state.assignedAssetIds
        }
        state.assetId.isNotBlank() -> listOf(state.assetId)
        else -> emptyList()
    }

    private fun listPromptsForAssets(
        assetIds: List<String>,
        includeResolved: Boolean,
    ): List<AdminActionPrompt> {
        if (assetIds.isEmpty()) return emptyList()
        return assetIds
            .flatMap { aid -> repository.listPrompts(assetId = aid, includeResolved = includeResolved) }
            .distinctBy { it.promptId }
            .sortedWith(
                compareByDescending<AdminActionPrompt> { it.severity.rank }
                    .thenByDescending { it.updatedAtIsoUtc },
            )
    }
}
