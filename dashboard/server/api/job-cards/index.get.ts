export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  const { apiBase } = getPurveyorBackendConfig(event)
  const headers = buildPurveyorAdminHeaders(event)

  const params: Record<string, string> = {}
  if (typeof query.status === 'string' && query.status.trim()) params.status = query.status.trim()
  if (typeof query.asset_id === 'string' && query.asset_id.trim()) params.asset_id = query.asset_id.trim()
  if (typeof query.assigned_technician === 'string' && query.assigned_technician.trim()) {
    params.assigned_technician = query.assigned_technician.trim()
  }

  try {
    const [jobsRes, eventsRes] = await Promise.all([
      $fetch<{ job_cards?: Record<string, any>[]; count?: number; server_time_utc?: string }>(
        `${apiBase}/api/admin/job-cards`,
        { headers, query: params },
      ),
      $fetch<{ events?: Record<string, any>[]; latest_seq?: number }>(
        `${apiBase}/api/realtime/events`,
        { headers, query: { since_seq: 0, limit: 30 } },
      ).catch(() => ({ events: [], latest_seq: 0 })),
    ])

    const jobCards = Array.isArray(jobsRes?.job_cards) ? jobsRes.job_cards : []
    const events = Array.isArray(eventsRes?.events) ? eventsRes.events : []

    return {
      source: 'live',
      job_cards: jobCards,
      count: jobCards.length,
      events,
      latest_seq: eventsRes?.latest_seq ?? 0,
      server_time_utc: jobsRes?.server_time_utc || new Date().toISOString(),
    }
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || err?.message || 'Failed to load Job Cards from Purveyor backend',
      data,
    })
  }
})
