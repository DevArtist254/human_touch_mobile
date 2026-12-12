export default defineEventHandler(async (event) => {
  const id = getRouterParam(event, 'id')
  if (!id || !/^[a-zA-Z0-9_-]{3,80}$/.test(id)) {
    throw createError({ statusCode: 400, statusMessage: 'Invalid datasheet id' })
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  const upstream = await fetch(`${apiBase}/api/ops/datasheets/${encodeURIComponent(id)}/content`, {
    headers: buildPurveyorAdminHeaders(event),
  })

  if (!upstream.ok) {
    throw createError({
      statusCode: upstream.status,
      statusMessage: `Unable to load technical data sheet ${id}`,
    })
  }

  const contentType = upstream.headers.get('content-type') || 'application/pdf'
  const disposition = upstream.headers.get('content-disposition')
  const arrayBuffer = await upstream.arrayBuffer()
  setResponseHeader(event, 'Content-Type', contentType)
  if (disposition) {
    setResponseHeader(event, 'Content-Disposition', disposition)
  }
  setResponseHeader(event, 'Cache-Control', 'private, max-age=300')
  return new Uint8Array(arrayBuffer)
})
