export default defineEventHandler(async (event) => {
  const quoteId = getRouterParam(event, 'id')
  if (!quoteId) {
    throw createError({ statusCode: 400, statusMessage: 'quote id is required' })
  }

  const body = await readBody<Record<string, any>>(event)
  const payload = {
    status: typeof body?.status === 'string' && body.status.trim() ? body.status.trim() : undefined,
    lpo_number: typeof body?.lpo_number === 'string' ? body.lpo_number.trim() : undefined,
    follow_up_outcome: typeof body?.follow_up_outcome === 'string' && body.follow_up_outcome.trim()
      ? body.follow_up_outcome.trim()
      : undefined,
    client_feedback: typeof body?.client_feedback === 'string' ? body.client_feedback.trim() : undefined,
    next_reminder_at: body?.next_reminder_at || undefined,
    clear_next_reminder: Boolean(body?.clear_next_reminder || false),
    contact_name: typeof body?.contact_name === 'string' ? body.contact_name.trim() : undefined,
    contact_phone: typeof body?.contact_phone === 'string' ? body.contact_phone.trim() : undefined,
    assigned_to: (typeof body?.assigned_to === 'string' && body.assigned_to.trim()) || 'Purveyor Support Desk',
    post_follow_up_card: body?.post_follow_up_card ?? true,
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend URL is not configured for quotation follow-up updates',
    })
  }

  try {
    const live = await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/quotes/${encodeURIComponent(quoteId)}/follow-up`,
      {
        method: 'PATCH',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body: payload,
        timeout: 6000,
      },
    )
    return {
      data_source: 'live' as const,
      ...live,
    }
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to update quotation follow-up',
      data,
    })
  }
})
