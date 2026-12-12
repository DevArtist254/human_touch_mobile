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
  if (typeof query.vat_rate_pct === 'string' && query.vat_rate_pct.trim()) {
    params.set('vat_rate_pct', query.vat_rate_pct.trim())
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for Quote PDF generation',
    })
  }

  const qs = params.toString()
  const targetUrl = `${apiBase}/api/admin/job-cards/${encodeURIComponent(jobCardId)}/quote/pdf${qs ? `?${qs}` : ''}`
  const upstream = await fetch(targetUrl, {
    method: 'GET',
    headers: buildPurveyorAdminHeaders(event),
  })

  if (!upstream.ok) {
    const errPayload = await upstream.json().catch(() => null)
    throw createError({
      statusCode: upstream.status,
      statusMessage: errPayload?.message || errPayload?.detail || `Failed to load Quote PDF (${upstream.status})`,
      data: errPayload,
    })
  }

  setResponseHeader(event, 'Content-Type', upstream.headers.get('content-type') || 'application/pdf')
  setResponseHeader(event, 'Cache-Control', 'no-store')
  const contentDisposition = upstream.headers.get('content-disposition')
  if (contentDisposition) {
    setResponseHeader(event, 'Content-Disposition', contentDisposition)
  }
  const quoteNumber = upstream.headers.get('x-quote-number')
  if (quoteNumber) {
    setResponseHeader(event, 'X-Quote-Number', quoteNumber)
  }
  const quoteTotal = upstream.headers.get('x-quote-total-kes')
  if (quoteTotal) {
    setResponseHeader(event, 'X-Quote-Total-KES', quoteTotal)
  }

  const buffer = await upstream.arrayBuffer()
  return new Uint8Array(buffer)
})
