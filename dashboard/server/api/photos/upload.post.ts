export default defineEventHandler(async (event) => {
  const parts = await readMultipartFormData(event)
  if (!parts || parts.length === 0) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Multipart form data is required to upload a photo',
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
      statusMessage: 'asset_id is required to upload a photo',
    })
  }
  if (!filePart || filePart.data.length === 0) {
    throw createError({
      statusCode: 400,
      statusMessage: 'Photo file is required',
    })
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  const formData = new FormData()
  formData.append('asset_id', assetId)
  formData.append('category', fields.category || 'baseline_meter')
  const blob = new Blob([new Uint8Array(filePart.data)], {
    type: filePart.type || 'image/jpeg',
  })
  formData.append('file', blob, filePart.filename || 'photo.jpg')

  const res = await fetch(`${apiBase}/api/ops/photos`, {
    method: 'POST',
    headers: buildPurveyorAdminHeaders(event),
    body: formData,
  })
  const json = await res.json().catch(() => ({}))
  if (!res.ok) {
    throw createError({
      statusCode: res.status || 502,
      statusMessage: json?.message || json?.detail || 'Failed to store photo in backend volume',
      data: json,
    })
  }

  const photoId = json?.photo?.photo_id
  const proxyUrl = photoId ? `/api/photos/${encodeURIComponent(photoId)}` : json?.content_url
  return {
    ...json,
    proxy_url: proxyUrl,
  }
})
