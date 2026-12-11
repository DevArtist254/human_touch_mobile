import type { OpsChatChannel, OpsChatMessage } from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event)
  const channelId = typeof body?.channel_id === 'string' ? body.channel_id.trim() : ''
  const assetId = typeof body?.asset_id === 'string' ? body.asset_id.trim() : ''
  const bodyText = typeof body?.body_text === 'string' ? body.body_text.trim() : ''

  if (!channelId && !assetId) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Either channel_id or asset_id is required',
    })
  }
  if (!bodyText && !body?.attachment_url) {
    throw createError({
      statusCode: 400,
      statusMessage: 'body_text or attachment_url is required',
    })
  }

  const nowIso = new Date().toISOString()
  const idempotencyKey =
    typeof body?.idempotency_key === 'string' && body.idempotency_key.trim().length >= 4
      ? body.idempotency_key.trim()
      : `web-msg-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`

  const payload = {
    idempotency_key: idempotencyKey,
    channel_id: channelId || undefined,
    asset_id: assetId || undefined,
    job_card_id: body?.job_card_id || undefined,
    parent_message_id: body?.parent_message_id || undefined,
    message_kind: body?.message_kind || 'TEXT',
    body_text: bodyText,
    attachment_url: body?.attachment_url || undefined,
    structured_payload:
      body?.structured_payload && typeof body.structured_payload === 'object'
        ? body.structured_payload
        : {},
    device_timestamp: body?.device_timestamp || nowIso,
    monotonic_elapsed_ms: Number(body?.monotonic_elapsed_ms || 0),
    is_offline_queued: Boolean(body?.is_offline_queued || false),
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<{
        message: OpsChatMessage
        channel: OpsChatChannel
        duplicate: boolean
        server_time_utc: string
      }>(`${apiBase}/api/ops/chat/messages`, {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body: payload,
        timeout: 6000,
      })
      return {
        data_source: 'live' as const,
        ...live,
      }
    } catch (err: any) {
      const status = err?.statusCode || err?.response?.status
      if (status && status >= 400 && status < 500) {
        const data = err?.data || err?.response?._data
        throw createError({
          statusCode: status,
          statusMessage: data?.message || data?.detail || err?.message || 'Unable to post message',
          data,
        })
      }
    }
  }

  const fallbackMessage: OpsChatMessage = {
    message_id: `msg-local-${Math.random().toString(36).slice(2, 10)}`,
    idempotency_key: idempotencyKey,
    channel_id: channelId || `asset-${assetId}`,
    asset_id: assetId || (channelId.startsWith('asset-') ? channelId.replace(/^asset-/, '') : null),
    job_card_id: body?.job_card_id || null,
    parent_message_id: body?.parent_message_id || null,
    sender_type: 'HUMAN_ADMIN',
    sender_id: 'admin',
    sender_name: 'Purveyor Admin',
    sender_role_badge: 'Admin',
    message_kind: payload.message_kind,
    body_text: payload.body_text,
    attachment_url: payload.attachment_url || null,
    attachment_local_uri: null,
    structured_payload: payload.structured_payload,
    occurred_at_device: nowIso,
    monotonic_elapsed_ms: 0,
    server_received_at: nowIso,
    sync_status: 'Synced',
  }

  return {
    data_source: 'preview' as const,
    message: fallbackMessage,
    channel: null,
    duplicate: false,
    server_time_utc: nowIso,
  }
})
