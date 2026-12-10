package com.purveyor.ops.lifecycle.data

import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.lifecycle.domain.AdminActionPrompt
import com.purveyor.ops.lifecycle.domain.AdminFilterDecisionEngine
import com.purveyor.ops.lifecycle.domain.AdminPromptStatus
import com.purveyor.ops.lifecycle.domain.FilterDecisionEvaluation
import com.purveyor.ops.lifecycle.domain.MaintenanceCycleInput

interface AdminPromptStore {
    fun listPrompts(assetId: String? = null, includeResolved: Boolean = true): List<AdminActionPrompt>
    fun getPrompt(promptId: String): AdminActionPrompt?
    fun upsertPrompt(prompt: AdminActionPrompt)
    fun updateStatus(promptId: String, status: AdminPromptStatus, updatedAtIsoUtc: String, linkedJobCardId: String? = null): AdminActionPrompt?
}

class InMemoryAdminPromptStore : AdminPromptStore {
    private val prompts = LinkedHashMap<String, AdminActionPrompt>()

    override fun listPrompts(assetId: String?, includeResolved: Boolean): List<AdminActionPrompt> =
        prompts.values
            .filter { p ->
                (assetId == null || p.assetId == assetId) &&
                    (includeResolved || p.status != AdminPromptStatus.RESOLVED)
            }
            .sortedWith(compareByDescending<AdminActionPrompt> { it.severity.rank }.thenByDescending { it.updatedAtIsoUtc })

    override fun getPrompt(promptId: String): AdminActionPrompt? = prompts[promptId]

    override fun upsertPrompt(prompt: AdminActionPrompt) {
        prompts[prompt.promptId] = prompt
    }

    override fun updateStatus(
        promptId: String,
        status: AdminPromptStatus,
        updatedAtIsoUtc: String,
        linkedJobCardId: String?,
    ): AdminActionPrompt? {
        val current = prompts[promptId] ?: return null
        val updated = current.copy(
            status = status,
            linkedJobCardId = linkedJobCardId ?: current.linkedJobCardId,
            updatedAtIsoUtc = updatedAtIsoUtc,
        )
        prompts[promptId] = updated
        return updated
    }
}

/**
 * Connects [VolumeLifecycleRepository] (camera volume + RUL) and Backwash/PRI cycles
 * into [AdminFilterDecisionEngine] with deduplicated [AdminActionPrompt] persistence and
 * one-click Replacement Job Card preparation.
 */
class AdminPromptRepository(
    private val volumeRepository: VolumeLifecycleRepository,
    val promptStore: AdminPromptStore = InMemoryAdminPromptStore(),
) {
    fun evaluateAsset(assetId: String, nowIsoUtc: String): List<FilterDecisionEvaluation> {
        val units = volumeRepository.listFilterUnits(assetId)
        val existingOpen = promptStore.listPrompts(assetId = assetId, includeResolved = false)
        return units.map { unit ->
            val latestReading = volumeRepository.listReadings(assetId, unit.unitId).firstOrNull()
                ?: volumeRepository.listReadings(assetId, null).firstOrNull()
            val evaluation = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
                unit = unit,
                latestReading = latestReading,
                existingOpenPrompts = existingOpen,
                nowIsoUtc = nowIsoUtc,
            )
            evaluation.createdPrompts.forEach { promptStore.upsertPrompt(it) }
            evaluation.updatedPrompts.forEach { promptStore.upsertPrompt(it) }
            evaluation
        }
    }

    fun recordMaintenanceCycleAndEvaluate(
        assetId: String,
        unitId: String,
        cycle: MaintenanceCycleInput,
        nowIsoUtc: String,
    ): FilterDecisionEvaluation? {
        val unit = volumeRepository.store.getFilterUnit(unitId) ?: return null
        val updatedUnit = AdminFilterDecisionEngine.applyMaintenanceCycle(
            unit = unit,
            cycle = cycle,
            performedAtIsoUtc = nowIsoUtc,
        )
        volumeRepository.store.saveFilterUnit(updatedUnit)

        val latestReading = volumeRepository.listReadings(assetId, unitId).firstOrNull()
            ?: volumeRepository.listReadings(assetId, null).firstOrNull()
        val existingOpen = promptStore.listPrompts(assetId = assetId, includeResolved = false)
        val evaluation = AdminFilterDecisionEngine.evaluateFilterLifecycleAndPromptAdmin(
            unit = updatedUnit,
            latestReading = latestReading,
            existingOpenPrompts = existingOpen,
            nowIsoUtc = nowIsoUtc,
        )
        evaluation.createdPrompts.forEach { promptStore.upsertPrompt(it) }
        evaluation.updatedPrompts.forEach { promptStore.upsertPrompt(it) }
        return evaluation
    }

    fun listPrompts(assetId: String? = null, includeResolved: Boolean = true): List<AdminActionPrompt> =
        promptStore.listPrompts(assetId = assetId, includeResolved = includeResolved)

    fun updatePromptStatus(
        promptId: String,
        status: AdminPromptStatus,
        nowIsoUtc: String,
    ): AdminActionPrompt? = promptStore.updateStatus(promptId, status, nowIsoUtc)

    fun prepareReplacementJobCard(
        promptId: String,
        nowIsoUtc: String,
    ): Pair<AdminActionPrompt, JobCard>? {
        val prompt = promptStore.getPrompt(promptId) ?: return null
        val draftJobCard = AdminFilterDecisionEngine.buildReplacementJobCardDraft(prompt = prompt)
        val updatedPrompt = promptStore.updateStatus(
            promptId = promptId,
            status = AdminPromptStatus.JOB_CARD_CREATED,
            updatedAtIsoUtc = nowIsoUtc,
            linkedJobCardId = draftJobCard.id,
        ) ?: prompt
        return updatedPrompt to draftJobCard
    }
}
