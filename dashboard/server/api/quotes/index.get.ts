import {
  computeQuotesSummary,
  type PersistedQuoteRecord,
  type PersistedQuotesResponse,
  type PersistedQuotesSummary,
} from '../../../app/utils/maintenancePromptsCenter'

export default defineEventHandler(async (event): Promise<PersistedQuotesResponse> => {
  const query = getQuery(event)
  const status = typeof query.status === 'string' && query.status.trim() && query.status !== 'ALL'
    ? query.status.trim()
    : undefined
  const assetId = typeof query.asset_id === 'string' && query.asset_id.trim() ? query.asset_id.trim() : undefined
  const jobCardId = typeof query.job_card_id === 'string' && query.job_card_id.trim() ? query.job_card_id.trim() : undefined
  const limit = Math.max(1, Math.min(Number(query.limit) || 200, 300))

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams({ limit: String(limit) })
      if (status) params.set('status', status)
      if (assetId) params.set('asset_id', assetId)
      if (jobCardId) params.set('job_card_id', jobCardId)

      const live = await $fetch<{
        quotes?: PersistedQuoteRecord[]
        summary?: PersistedQuotesSummary
        server_time_utc?: string
      }>(`${apiBase}/api/admin/quotes?${params.toString()}`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 5000,
      })

      if (live && Array.isArray(live.quotes)) {
        return {
          data_source: 'live',
          quotes: live.quotes,
          summary: live.summary || computeQuotesSummary(live.quotes),
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Backend unavailable — return empty preview list cleanly
    }
  }

  return {
    data_source: 'preview',
    quotes: [],
    summary: computeQuotesSummary([]),
    server_time_utc: new Date().toISOString(),
  }
})
