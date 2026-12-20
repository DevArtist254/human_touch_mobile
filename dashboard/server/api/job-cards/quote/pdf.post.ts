export default defineEventHandler(async (event) => {
  const body = await readBody(event)
  const query = getQuery(event)
  const inline = query.inline === 'true' || query.inline === '1'
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for Quote PDF generation',
    })
  }

  const targetUrl = `${apiBase}/api/admin/job-cards/quote/pdf${inline ? '?inline=true' : ''}`
  const upstream = await fetch(targetUrl, {
    method: 'POST',
    headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
    body: JSON.stringify(body ?? {}),
  })

  if (!upstream.ok) {
    const errPayload = await upstream.json().catch(() => null)
    const detail = errPayload?.detail
    let message =
      errPayload?.message ||
      (typeof detail === 'string' ? detail : null) ||
      `Failed to generate Client Quote PDF (${upstream.status})`
    if (Array.isArray(detail) && detail.length > 0) {
      message = detail
        .map((d: any) => {
          const loc = Array.isArray(d?.loc) ? d.loc.filter((p: any) => p !== 'body').join('.') : ''
          return loc ? `${loc}: ${d?.msg || 'invalid value'}` : (d?.msg || 'invalid value')
        })
        .join('; ')
    }
    throw createError({
      statusCode: upstream.status,
      statusMessage: message,
      data: errPayload,
    })
  }

  const contentType = upstream.headers.get('content-type') || 'application/pdf'
  const contentDisposition = upstream.headers.get('content-disposition')
  const quoteId = upstream.headers.get('x-quote-id')
  const quoteNumber = upstream.headers.get('x-quote-number')
  const quotePrintingMode = upstream.headers.get('x-quote-printing-mode')
  const quoteValidUntil = upstream.headers.get('x-quote-valid-until')
  const quoteTotal = upstream.headers.get('x-quote-total-kes')

  setResponseHeader(event, 'Content-Type', contentType)
  setResponseHeader(event, 'Cache-Control', 'no-store')
  if (contentDisposition) {
    setResponseHeader(event, 'Content-Disposition', contentDisposition)
  }
  if (quoteId) {
    setResponseHeader(event, 'X-Quote-Id', quoteId)
  }
  if (quoteNumber) {
    setResponseHeader(event, 'X-Quote-Number', quoteNumber)
  }
  if (quotePrintingMode) {
    setResponseHeader(event, 'X-Quote-Printing-Mode', quotePrintingMode)
  }
  if (quoteValidUntil) {
    setResponseHeader(event, 'X-Quote-Valid-Until', quoteValidUntil)
  }
  if (quoteTotal) {
    setResponseHeader(event, 'X-Quote-Total-KES', quoteTotal)
  }

  const buffer = await upstream.arrayBuffer()
  return new Uint8Array(buffer)
})
