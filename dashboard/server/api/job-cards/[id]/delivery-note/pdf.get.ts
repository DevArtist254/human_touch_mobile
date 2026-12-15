export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  if (!jobCardId) {
    throw createError({ statusCode: 400, statusMessage: 'Missing Job Card id' })
  }

  const query = getQuery(event)
  const params = new URLSearchParams()
  if (query.inline === 'true' || query.inline === '1') {
    params.set('inline', 'true')
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for Delivery Note PDF generation',
    })
  }

  const qs = params.toString()
  const targetUrl = `${apiBase}/api/admin/job-cards/${encodeURIComponent(jobCardId)}/delivery-note/pdf${qs ? `?${qs}` : ''}`
  const upstream = await fetch(targetUrl, {
    method: 'GET',
    headers: buildPurveyorAdminHeaders(event),
  })

  if (!upstream.ok) {
    const errPayload = await upstream.json().catch(() => null)
    throw createError({
      statusCode: upstream.status,
      statusMessage: errPayload?.message || errPayload?.detail || `Failed to load Delivery Note PDF (${upstream.status})`,
      data: errPayload,
    })
  }

  setResponseHeader(event, 'Content-Type', upstream.headers.get('content-type') || 'application/pdf')
  setResponseHeader(event, 'Cache-Control', 'no-store')
  setResponseHeader(event, 'X-Pricing-Redacted', 'true')
  const contentDisposition = upstream.headers.get('content-disposition')
  if (contentDisposition) {
    setResponseHeader(event, 'Content-Disposition', contentDisposition)
  }
  const dnNumber = upstream.headers.get('x-delivery-note-number')
  if (dnNumber) {
    setResponseHeader(event, 'X-Delivery-Note-Number', dnNumber)
  }
  const itemsCount = upstream.headers.get('x-delivery-note-items-count')
  if (itemsCount) {
    setResponseHeader(event, 'X-Delivery-Note-Items-Count', itemsCount)
  }

  const buffer = await upstream.arrayBuffer()
  return new Uint8Array(buffer)
})
