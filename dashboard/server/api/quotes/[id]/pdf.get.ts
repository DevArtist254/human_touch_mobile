export default defineEventHandler(async (event) => {
  const quoteId = getRouterParam(event, 'id')
  if (!quoteId) {
    throw createError({ statusCode: 400, statusMessage: 'quote id is required' })
  }

  const query = getQuery(event)
  const inline = query.inline === 'true' || query.inline === '1'
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for stored Quote PDF download',
    })
  }

  const targetUrl = `${apiBase}/api/admin/quotes/${encodeURIComponent(quoteId)}/pdf${inline ? '?inline=true' : ''}`
  const upstream = await fetch(targetUrl, {
    method: 'GET',
    headers: buildPurveyorAdminHeaders(event),
  })

  if (!upstream.ok) {
    const errPayload = await upstream.json().catch(() => null)
    throw createError({
      statusCode: upstream.status,
      statusMessage: errPayload?.message || errPayload?.detail || `Failed to load stored Quote PDF (${upstream.status})`,
      data: errPayload,
    })
  }

  const contentType = upstream.headers.get('content-type') || 'application/pdf'
  const contentDisposition = upstream.headers.get('content-disposition')
  const quoteNumber = upstream.headers.get('x-quote-number')
  const quoteTotal = upstream.headers.get('x-quote-total-kes')
  const quoteValidUntil = upstream.headers.get('x-quote-valid-until')

  setResponseHeader(event, 'Content-Type', contentType)
  setResponseHeader(event, 'Cache-Control', 'no-store')
  if (contentDisposition) setResponseHeader(event, 'Content-Disposition', contentDisposition)
  if (quoteNumber) setResponseHeader(event, 'X-Quote-Number', quoteNumber)
  if (quoteTotal) setResponseHeader(event, 'X-Quote-Total-KES', quoteTotal)
  if (quoteValidUntil) setResponseHeader(event, 'X-Quote-Valid-Until', quoteValidUntil)

  const buffer = await upstream.arrayBuffer()
  return new Uint8Array(buffer)
})
