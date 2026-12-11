import type { OpsChatChannel, OpsChatMessage } from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event)
  const assetId = typeof body?.asset_id === 'string' ? body.asset_id.trim() : ''
  const reason = typeof body?.reason === 'string' ? body.reason.trim() : ''

  if (!assetId || assetId.length < 2) {
    throw createError({ statusCode: 400, statusMessage: 'asset_id is required for follow-up call reminders' })
  }
  if (!reason || reason.length < 3) {
    throw createError({ statusCode: 400, statusMessage: 'reason must be at least 3 characters' })
  }

  const nowIso = new Date().toISOString()
  const payload = {
    asset_id: assetId,
    job_card_id: body?.job_card_id || undefined,
    contact_name: (typeof body?.contact_name === 'string' && body.contact_name.trim()) || 'Site Operator',
    contact_phone: typeof body?.contact_phone === 'string' && body.contact_phone.trim() ? body.contact_phone.trim() : undefined,
    reason,
    due_at_utc: body?.due_at_utc || undefined,
    assigned_to: (typeof body?.assigned_to === 'string' && body.assigned_to.trim()) || 'Purveyor Support Desk',
    idempotency_key: body?.idempotency_key || `followup-${assetId}-${Date.now()}`,
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<{
        message: OpsChatMessage
        channel: OpsChatChannel | null
        server_time_utc: string
      }>(`${apiBase}/api/ops/chat/follow-up-call`, {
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
          statusMessage: data?.message || data?.detail || err?.message || 'Unable to schedule follow-up call',
          data,
        })
      }
    }
  }

  const msg: OpsChatMessage = {
    message_id: `msg-followup-${Math.random().toString(36).slice(2, 10)}`,
    idempotency_key: payload.idempotency_key,
    channel_id: `asset-${assetId}`,
    asset_id: assetId,
    job_card_id: payload.job_card_id || null,
    parent_message_id: null,
    sender_type: 'ENGINE_PROGRAM',
    sender_id: 'purveyor_engine',
    sender_name: 'Purveyor Engine',
    sender_role_badge: 'Engine',
    message_kind: 'FOLLOW_UP_CALL_CARD',
    body_text: `Follow-Up Call Reminder: Call ${payload.contact_name}${payload.contact_phone ? ` (${payload.contact_phone})` : ''} — ${payload.reason}`,
    attachment_url: null,
    attachment_local_uri: null,
    structured_payload: {
      card_title: `Follow-Up Call Reminder: Call ${payload.contact_name}`,
      contact_name: payload.contact_name,
      contact_phone: payload.contact_phone || null,
      reason: payload.reason,
      due_at_utc: payload.due_at_utc || nowIso,
      assigned_to: payload.assigned_to,
      quick_action: 'LOG_FOLLOW_UP_CALL',
      quick_action_label: 'Log Call / Open Calendar',
    },
    occurred_at_device: nowIso,
    monotonic_elapsed_ms: 0,
    server_received_at: nowIso,
    sync_status: 'Synced',
  }

  return {
    data_source: 'preview' as const,
    message: msg,
    channel: null,
    server_time_utc: nowIso,
  }
})
