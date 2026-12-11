import {
  buildSeedOperationsChannels,
  buildSeedOperationsMessages,
  type OpsChatChannel,
  type OpsChatMessage,
  type OpsMessagesResponse,
} from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event): Promise<OpsMessagesResponse> => {
  const query = getQuery(event)
  const channelId = typeof query.channel_id === 'string' ? query.channel_id.trim() : ''
  if (!channelId) {
    throw createError({
      statusCode: 400,
      statusMessage: 'channel_id query parameter is required',
    })
  }

  const jobCardId = typeof query.job_card_id === 'string' && query.job_card_id.trim() ? query.job_card_id.trim() : undefined
  const parentMessageId =
    typeof query.parent_message_id === 'string' && query.parent_message_id.trim()
      ? query.parent_message_id.trim()
      : undefined
  const before = typeof query.before === 'string' && query.before.trim() ? query.before.trim() : undefined
  const limit = Math.max(1, Math.min(Number(query.limit) || 100, 250))

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams({
        channel_id: channelId,
        limit: String(limit),
      })
      if (jobCardId) params.set('job_card_id', jobCardId)
      if (parentMessageId) params.set('parent_message_id', parentMessageId)
      if (before) params.set('before', before)

      const live = await $fetch<{
        channel?: OpsChatChannel | null
        job_card_id?: string | null
        messages?: OpsChatMessage[]
        count?: number
        server_time_utc?: string
      }>(`${apiBase}/api/ops/chat/messages?${params.toString()}`, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 4500,
      })

      if (live && Array.isArray(live.messages)) {
        return {
          data_source: 'live',
          channel: live.channel ?? null,
          job_card_id: live.job_card_id ?? jobCardId ?? null,
          messages: live.messages,
          count: live.count ?? live.messages.length,
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Fall back to KES preview thread when backend is unavailable
    }
  }

  const seedChannels = buildSeedOperationsChannels()
  const seedChannel = seedChannels.find(c => c.channel_id === channelId) || null
  let messages = buildSeedOperationsMessages(channelId)
  if (jobCardId) {
    messages = messages.filter(m => m.job_card_id === jobCardId)
  }
  if (parentMessageId) {
    messages = messages.filter(m => m.parent_message_id === parentMessageId)
  }

  return {
    data_source: 'preview',
    channel: seedChannel,
    job_card_id: jobCardId ?? null,
    messages: messages.slice(-limit),
    count: messages.length,
    server_time_utc: new Date().toISOString(),
  }
})
