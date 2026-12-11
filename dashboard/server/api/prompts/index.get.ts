import {
  buildSeedAdminPrompts,
  computePromptsSummary,
  type AdminActionPromptRecord,
  type AdminPromptsResponse,
  type AdminPromptsSummary,
} from '../../../app/utils/maintenancePromptsCenter'

export default defineEventHandler(async (event): Promise<AdminPromptsResponse> => {
  const query = getQuery(event)
  const assetId = typeof query.asset_id === 'string' && query.asset_id.trim() ? query.asset_id.trim() : undefined
  const status = typeof query.status === 'string' && query.status.trim() && query.status !== 'ALL'
    ? query.status.trim()
    : undefined
  const limit = Math.max(1, Math.min(Number(query.limit) || 100, 300))

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams({ limit: String(limit) })
      if (assetId) params.set('asset_id', assetId)
      if (status) params.set('status', status)

      const live = await $fetch<{
        prompts?: AdminActionPromptRecord[]
        summary?: AdminPromptsSummary
        server_time_utc?: string
      }>(`${apiBase}/admin/prompts?${params.toString()}`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 4500,
      })

      if (live && Array.isArray(live.prompts)) {
        return {
          data_source: 'live',
          prompts: live.prompts,
          summary: live.summary || computePromptsSummary(live.prompts),
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Backend unavailable — serve Purveyor KES follow-up prompts preview
    }
  }

  let seed = buildSeedAdminPrompts()
  if (assetId) seed = seed.filter(p => p.asset_id === assetId)
  const summary = computePromptsSummary(seed)
  if (status) seed = seed.filter(p => p.status === status)

  return {
    data_source: 'preview',
    prompts: seed.slice(0, limit),
    summary,
    server_time_utc: new Date().toISOString(),
  }
})
