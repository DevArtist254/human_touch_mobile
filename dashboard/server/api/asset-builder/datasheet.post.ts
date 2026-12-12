export default defineEventHandler(async (event) => {
  const parts = await readMultipartFormData(event)
  if (!parts || parts.length === 0) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Multipart form data is required to upload a technical data sheet',
    })
  }

  const fields: Record<string, string> = {}
  let filePart: { data: Buffer; filename?: string; type?: string } | null = null

  for (const part of parts) {
    if (!part.name) continue
    if (part.name === 'file' && part.data) {
      filePart = {
        data: part.data,
        filename: part.filename || 'datasheet.pdf',
        type: part.type || 'application/pdf',
      }
    } else if (part.data) {
      fields[part.name] = part.data.toString('utf8').trim()
    }
  }

  const assetId = fields.asset_id || ''
  if (!assetId) {
    throw createError({
      statusCode: 400,
      statusMessage: 'asset_id is required to upload a technical data sheet',
    })
  }
  if (!filePart || filePart.data.length === 0) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Data sheet file (PDF, PNG, JPEG, or WebP) is required',
    })
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  const formData = new FormData()
  if (fields.title) formData.append('title', fields.title)
  const blob = new Blob([new Uint8Array(filePart.data)], {
    type: filePart.type || 'application/pdf',
  })
  formData.append('file', blob, filePart.filename || 'datasheet.pdf')

  const res = await fetch(`${apiBase}/api/ops/assets/${encodeURIComponent(assetId)}/datasheets`, {
    method: 'POST',
    headers: buildPurveyorAdminHeaders(event),
    body: formData,
  })
  const json = await res.json().catch(() => ({}))
  if (!res.ok) {
    throw createError({
      statusCode: res.status || 502,
      statusMessage: json?.message || json?.detail || 'Failed to store technical data sheet in backend volume',
      data: json,
    })
  }

  const datasheetId = json?.datasheet?.datasheet_id
  const proxyUrl = datasheetId ? `/api/datasheets/${encodeURIComponent(datasheetId)}` : json?.content_url
  return {
    ...json,
    proxy_url: proxyUrl,
  }
})
