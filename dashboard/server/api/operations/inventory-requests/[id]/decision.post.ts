import type { OpsChatMessage } from '../../../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const requestId = getRouterParam(event, 'id')
  if (!requestId) {
    throw createError({ statusCode: 400, statusMessage: 'request id is required' })
  }

  const body = await readBody<Record<string, any>>(event)
  const action = typeof body?.action === 'string' ? body.action : 'Approve'
  const reviewNotes = typeof body?.review_notes === 'string' ? body.review_notes : ''
  const warehouse = typeof body?.warehouse === 'string' && body.warehouse.trim() ? body.warehouse.trim() : 'Main Depot - PURV'
  const nowIso = new Date().toISOString()

  const payload = {
    action,
    review_notes: reviewNotes,
    warehouse,
    create_erpnext_material_request: body?.create_erpnext_material_request ?? true,
    decision_idempotency_key: body?.decision_idempotency_key || `web-invdec-${requestId}-${action}-${Date.now()}`,
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<{
        request: Record<string, any>
        erpnext_material_request: Record<string, any> | null
        chat_message: OpsChatMessage
        server_time_utc: string
      }>(`${apiBase}/api/ops/inventory-requests/${encodeURIComponent(requestId)}/decision`, {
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
          statusMessage: data?.message || data?.detail || err?.message || 'Unable to process inventory decision',
          data,
        })
      }
    }
  }

  const nextStatus = action === 'Reject' ? 'Rejected' : action === 'Approve' ? 'Approved' : action
  const mrId = action === 'Reject' ? null : `MR-PURV-${Math.random().toString(36).slice(2, 8).toUpperCase()}`

  return {
    data_source: 'preview' as const,
    request: {
      request_id: requestId,
      status: nextStatus,
      erpnext_material_request_id: mrId,
      review_notes: reviewNotes,
    },
    erpnext_material_request: mrId ? { material_request_id: mrId } : null,
    chat_message: {
      message_id: `msg-invdec-${Math.random().toString(36).slice(2, 10)}`,
      idempotency_key: payload.decision_idempotency_key,
      channel_id: body?.channel_id || '',
      asset_id: body?.asset_id || null,
      job_card_id: body?.job_card_id || null,
      parent_message_id: body?.parent_message_id || null,
      sender_type: 'HUMAN_ADMIN',
      sender_id: 'admin',
      sender_name: 'Purveyor Admin',
      sender_role_badge: 'Admin',
      message_kind: 'INVENTORY_REQUEST_CARD',
      body_text: `Inventory Update [${nextStatus.replaceAll('_', ' ')}] for ${requestId}${mrId ? ` • ERPNext ${mrId}` : ''}${reviewNotes ? ` — ${reviewNotes}` : ''}`,
      attachment_url: null,
      attachment_local_uri: null,
      structured_payload: {
        request_id: requestId,
        status: nextStatus,
        erpnext_material_request_id: mrId,
        review_notes: reviewNotes,
      },
      occurred_at_device: nowIso,
      monotonic_elapsed_ms: 0,
      server_received_at: nowIso,
      sync_status: 'Synced',
    } as OpsChatMessage,
    server_time_utc: nowIso,
  }
})
