export default defineEventHandler(async (event) => {
  const body = await readBody(event)
  const query = getQuery(event)
  const inline = query.inline === 'true' || query.inline === '1'
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for Delivery Note PDF generation',
    })
  }

  const targetUrl = `${apiBase}/api/admin/job-cards/delivery-note/pdf${inline ? '?inline=true' : ''}`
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
      `Failed to generate Delivery Note PDF (${upstream.status})`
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
  const dnNumber = upstream.headers.get('x-delivery-note-number')
  const itemsCount = upstream.headers.get('x-delivery-note-items-count')

  setResponseHeader(event, 'Content-Type', contentType)
  setResponseHeader(event, 'Cache-Control', 'no-store')
  setResponseHeader(event, 'X-Pricing-Redacted', 'true')
  if (contentDisposition) {
    setResponseHeader(event, 'Content-Disposition', contentDisposition)
  }
  if (dnNumber) {
    setResponseHeader(event, 'X-Delivery-Note-Number', dnNumber)
  }
  if (itemsCount) {
    setResponseHeader(event, 'X-Delivery-Note-Items-Count', itemsCount)
  }

  const buffer = await upstream.arrayBuffer()
  return new Uint8Array(buffer)
})
