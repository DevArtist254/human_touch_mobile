export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  const sinceSeq = Math.max(0, Number(query.since_seq) || 0)
  const channelId = typeof query.channel_id === 'string' && query.channel_id.trim() ? query.channel_id.trim() : undefined

  const { apiBase } = getPurveyorBackendConfig(event)
  if (!apiBase) {
    setResponseHeader(event, 'Content-Type', 'text/event-stream')
    setResponseHeader(event, 'Cache-Control', 'no-cache')
    return ': preview-mode\n\n'
  }

  const params = new URLSearchParams({ since_seq: String(sinceSeq) })
  if (channelId) params.set('channel_id', channelId)

  const upstream = await fetch(`${apiBase}/api/realtime/stream?${params.toString()}`, {
    headers: buildPurveyorAdminHeaders(event, { Accept: 'text/event-stream' }),
  })

  if (!upstream.ok || !upstream.body) {
    throw createError({
      statusCode: upstream.status || 502,
      statusMessage: 'Unable to open Purveyor realtime SSE stream',
    })
  }

  setResponseHeader(event, 'Content-Type', 'text/event-stream; charset=utf-8')
  setResponseHeader(event, 'Cache-Control', 'no-cache, no-transform')
  setResponseHeader(event, 'Connection', 'keep-alive')
  return sendStream(event, upstream.body)
})
