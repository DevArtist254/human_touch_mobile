import type { OpsAttachmentRecord, OpsChatMessage } from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event) => {
  const parts = await readMultipartFormData(event)
  if (!parts || parts.length === 0) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Multipart form data is required for photo uploads',
    })
  }

  const fields: Record<string, string> = {}
  let filePart: { data: Buffer; filename?: string; type?: string } | null = null

  for (const part of parts) {
    if (!part.name) continue
    if (part.name === 'file' && part.data) {
      filePart = {
        data: part.data,
        filename: part.filename || 'photo.jpg',
        type: part.type || 'image/jpeg',
      }
    } else if (part.data) {
      fields[part.name] = part.data.toString('utf8').trim()
    }
  }

  const assetId = fields.asset_id || ''
  if (!assetId) {
    throw createError({
      statusCode: 400,
      statusMessage: 'asset_id is required to attach a photo',
    })
  }

  const nowIso = new Date().toISOString()
  const idempotencyKey =
    fields.idempotency_key && fields.idempotency_key.length >= 4
      ? fields.idempotency_key
      : `web-att-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`
  const photoTag = fields.photo_tag || 'General'
  const caption = fields.caption || ''
  const visibility = fields.visibility || 'Shared_Asset_Thread'
  const jobCardId = fields.job_card_id || undefined
  const parentMessageId = fields.parent_message_id || undefined

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const formData = new FormData()
      formData.append('idempotency_key', idempotencyKey)
      formData.append('asset_id', assetId)
      formData.append('photo_tag', photoTag)
      formData.append('caption', caption)
      formData.append('visibility', visibility)
      formData.append('captured_at_device', fields.captured_at_device || nowIso)
      formData.append('monotonic_elapsed_ms', fields.monotonic_elapsed_ms || '0')
      if (jobCardId) formData.append('job_card_id', jobCardId)
      if (parentMessageId) formData.append('parent_message_id', parentMessageId)
      if (filePart && filePart.data.length > 0) {
        const blob = new Blob([new Uint8Array(filePart.data)], {
          type: filePart.type || 'image/jpeg',
        })
        formData.append('file', blob, filePart.filename || 'photo.jpg')
      }

      const res = await fetch(`${apiBase}/api/ops/chat/attachments`, {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event),
        body: formData,
      })

      const json = await res.json().catch(() => ({}))
      if (!res.ok) {
        if (res.status >= 400 && res.status < 500) {
          throw createError({
            statusCode: res.status,
            statusMessage: json?.message || json?.detail || 'Attachment upload rejected by backend',
            data: json,
          })
        }
        throw new Error(`Backend upload returned ${res.status}`)
      }

      const att = json.attachment as OpsAttachmentRecord
      const proxyUrl = `/api/operations/attachments/${encodeURIComponent(att.attachment_id)}`
      return {
        data_source: 'live' as const,
        attachment: {
          ...att,
          preview_url: proxyUrl,
        },
        chat_message: json.chat_message as OpsChatMessage,
        duplicate: Boolean(json.duplicate),
        server_time_utc: json.server_time_utc || nowIso,
      }
    } catch (err: any) {
      if (err?.statusCode && err.statusCode >= 400 && err.statusCode < 500) {
        throw err
      }
    }
  }

  // Offline / preview fallback using inline data URL if file bytes were provided
  const attId = `att-local-${Math.random().toString(36).slice(2, 10)}`
  let previewDataUrl = `https://placehold.co/960x640/0e7490/ffffff?text=${encodeURIComponent(photoTag.replaceAll('_', '+'))}`
  if (filePart && filePart.data.length > 0) {
    const mime = filePart.type || 'image/jpeg'
    previewDataUrl = `data:${mime};base64,${filePart.data.toString('base64')}`
  }

  const fallbackAtt: OpsAttachmentRecord = {
    attachment_id: attId,
    idempotency_key: idempotencyKey,
    asset_id: assetId,
    asset_name: assetId,
    job_card_id: jobCardId || null,
    uploaded_by_id: 'admin',
    uploaded_by_name: 'Purveyor Admin',
    uploaded_by_role: 'Admin',
    photo_tag: photoTag,
    caption,
    remote_url: previewDataUrl,
    thumbnail_url: previewDataUrl,
    preview_url: previewDataUrl,
    file_size_bytes: filePart?.data.length || 0,
    visibility,
    captured_at_device: nowIso,
    server_received_at: nowIso,
    upload_status: 'Synced',
  }

  const fallbackMsg: OpsChatMessage = {
    message_id: `msg-att-${Math.random().toString(36).slice(2, 10)}`,
    idempotency_key: `att-msg-${idempotencyKey}`,
    channel_id: `asset-${assetId}`,
    asset_id: assetId,
    job_card_id: jobCardId || null,
    parent_message_id: parentMessageId || null,
    sender_type: 'HUMAN_ADMIN',
    sender_id: 'admin',
    sender_name: 'Purveyor Admin',
    sender_role_badge: 'Admin',
    message_kind: 'PHOTO_NOTE',
    body_text: caption || `Attached ${photoTag.replaceAll('_', ' ')} photo`,
    attachment_url: previewDataUrl,
    attachment_local_uri: null,
    structured_payload: {
      attachment_id: attId,
      photo_tag: photoTag,
      visibility,
      thumbnail_url: previewDataUrl,
      remote_url: previewDataUrl,
      file_size_bytes: filePart?.data.length || 0,
      caption,
    },
    occurred_at_device: nowIso,
    monotonic_elapsed_ms: 0,
    server_received_at: nowIso,
    sync_status: 'Synced',
  }

  return {
    data_source: 'preview' as const,
    attachment: fallbackAtt,
    chat_message: fallbackMsg,
    duplicate: false,
    server_time_utc: nowIso,
  }
})
