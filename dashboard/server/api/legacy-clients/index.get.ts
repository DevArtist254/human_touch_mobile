import {
  emptyLegacyClientsSummary,
  type LegacyClientRecord,
  type LegacyClientsResponse,
  type LegacyClientsSummary,
} from '../../../app/utils/maintenancePromptsCenter'

export default defineEventHandler(async (event): Promise<LegacyClientsResponse> => {
  const query = getQuery(event)
  const bucket = typeof query.bucket === 'string' && query.bucket.trim() && query.bucket !== 'ALL'
    ? query.bucket.trim()
    : undefined
  const search = typeof query.search === 'string' && query.search.trim() ? query.search.trim() : undefined
  const limit = Math.max(1, Math.min(Number(query.limit) || 500, 1000))

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams({ limit: String(limit) })
      if (bucket) params.set('bucket', bucket)
      if (search) params.set('search', search)

      const live = await $fetch<{
        clients?: LegacyClientRecord[]
        summary?: LegacyClientsSummary
        server_time_utc?: string
      }>(`${apiBase}/api/admin/legacy-clients?${params.toString()}`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 8000,
      })

      if (live && Array.isArray(live.clients)) {
        return {
          data_source: 'live',
          clients: live.clients,
          summary: live.summary || emptyLegacyClientsSummary(),
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Backend unavailable — return empty preview response cleanly
    }
  }

  return {
    data_source: 'preview',
    clients: [],
    summary: emptyLegacyClientsSummary(),
    server_time_utc: new Date().toISOString(),
  }
})
