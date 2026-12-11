import type { OpsRealtimeEvent } from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  const sinceSeq = Math.max(0, Number(query.since_seq) || 0)
  const channelId = typeof query.channel_id === 'string' && query.channel_id.trim() ? query.channel_id.trim() : undefined
  const jobCardId = typeof query.job_card_id === 'string' && query.job_card_id.trim() ? query.job_card_id.trim() : undefined
  const limit = Math.max(1, Math.min(Number(query.limit) || 100, 200))

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams({
        since_seq: String(sinceSeq),
        limit: String(limit),
      })
      if (channelId) params.set('channel_id', channelId)
      if (jobCardId) params.set('job_card_id', jobCardId)

      const live = await $fetch<{
        events?: OpsRealtimeEvent[]
        latest_seq?: number
        count?: number
        server_time_utc?: string
      }>(`${apiBase}/api/realtime/events?${params.toString()}`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 4000,
      })

      return {
        data_source: 'live' as const,
        events: live?.events || [],
        latest_seq: live?.latest_seq ?? sinceSeq,
        count: live?.count ?? (live?.events?.length || 0),
        server_time_utc: live?.server_time_utc || new Date().toISOString(),
      }
    } catch {
      // Backend unavailable
    }
  }

  return {
    data_source: 'preview' as const,
    events: [] as OpsRealtimeEvent[],
    latest_seq: sinceSeq,
    count: 0,
    server_time_utc: new Date().toISOString(),
  }
})
