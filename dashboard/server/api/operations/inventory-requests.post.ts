import type { OpsChatMessage } from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event)
  const assetId = typeof body?.asset_id === 'string' ? body.asset_id.trim() : ''
  const jobCardId = typeof body?.job_card_id === 'string' && body.job_card_id.trim()
    ? body.job_card_id.trim()
    : `JC-OPS-${Date.now().toString().slice(-4)}`

  if (!assetId) {
    throw createError({ statusCode: 400, statusMessage: 'asset_id is required for inventory requests' })
  }

  const lines = Array.isArray(body?.lines) ? body.lines : []
  if (lines.length === 0) {
    throw createError({ statusCode: 400, statusMessage: 'At least one requested part line is required' })
  }

  const nowIso = new Date().toISOString()
  const idempotencyKey =
    typeof body?.idempotency_key === 'string' && body.idempotency_key.length >= 4
      ? body.idempotency_key
      : `web-invreq-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

  const payload = {
    idempotency_key: idempotencyKey,
    job_card_id: jobCardId,
    asset_id: assetId,
    urgency: body?.urgency || 'Immediate_On_Site',
    fulfillment_mode: body?.fulfillment_mode || 'Tech_Pickup',
    notes: body?.notes || '',
    reference_photo_ids: Array.isArray(body?.reference_photo_ids) ? body.reference_photo_ids : [],
    lines: lines.map((l: any) => ({
      erpnext_item_code: l.erpnext_item_code || undefined,
      item_name: String(l.item_name || 'Spare Part').trim(),
      requested_qty: Math.max(0.01, Number(l.requested_qty) || 1),
      uom: l.uom || 'Nos',
      warehouse: l.warehouse || 'Main Depot - PURV',
      unit_rate_hint: Math.max(0, Number(l.unit_rate_hint) || 0),
      is_custom_unlisted_item: Boolean(l.is_custom_unlisted_item || !l.erpnext_item_code),
      coverage_hint: l.coverage_hint || 'Billable',
    })),
    created_at_device: nowIso,
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<{
        request: Record<string, any>
        chat_message: OpsChatMessage
        notification: Record<string, any> | null
        duplicate: boolean
        server_time_utc: string
      }>(`${apiBase}/api/ops/inventory-requests`, {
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
          statusMessage: data?.message || data?.detail || err?.message || 'Unable to submit inventory request',
          data,
        })
      }
    }
  }

  const reqId = `invreq-local-${Math.random().toString(36).slice(2, 8)}`
  const linesSummary = payload.lines.map((l: any) => `${l.item_name} ×${l.requested_qty} ${l.uom}`).join(', ')
  const fallbackMsg: OpsChatMessage = {
    message_id: `msg-inv-${Math.random().toString(36).slice(2, 10)}`,
    idempotency_key: `invreq-card-${idempotencyKey}`,
    channel_id: `asset-${assetId}`,
    asset_id: assetId,
    job_card_id: jobCardId,
    parent_message_id: null,
    sender_type: 'HUMAN_ADMIN',
    sender_id: 'admin',
    sender_name: 'Purveyor Admin',
    sender_role_badge: 'Admin',
    message_kind: 'INVENTORY_REQUEST_CARD',
    body_text: `Parts Requested (${String(payload.urgency).replaceAll('_', ' ')}): ${linesSummary}`,
    attachment_url: null,
    attachment_local_uri: null,
    structured_payload: {
      request_id: reqId,
      job_card_id: jobCardId,
      asset_id: assetId,
      status: 'Pending_Inventory_Approval',
      urgency: payload.urgency,
      fulfillment_mode: payload.fulfillment_mode,
      notes: payload.notes,
      lines: payload.lines,
    },
    occurred_at_device: nowIso,
    monotonic_elapsed_ms: 0,
    server_received_at: nowIso,
    sync_status: 'Synced',
  }

  return {
    data_source: 'preview' as const,
    request: {
      request_id: reqId,
      status: 'Pending_Inventory_Approval',
      ...payload,
    },
    chat_message: fallbackMsg,
    notification: null,
    duplicate: false,
    server_time_utc: nowIso,
  }
})
