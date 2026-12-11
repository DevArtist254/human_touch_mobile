export default defineEventHandler(async (event) => {
  const promptId = getRouterParam(event, 'id')
  if (!promptId) {
    throw createError({ statusCode: 400, statusMessage: 'prompt id is required' })
  }

  const body = await readBody<Record<string, any>>(event)
  const payload = {
    status: body?.status || 'ACKNOWLEDGED',
    follow_up_outcome: body?.follow_up_outcome || undefined,
    client_feedback: typeof body?.client_feedback === 'string' ? body.client_feedback.trim() : undefined,
    next_reminder_at: body?.next_reminder_at || undefined,
    clear_next_reminder: Boolean(body?.clear_next_reminder || false),
    contact_name: typeof body?.contact_name === 'string' ? body.contact_name.trim() : undefined,
    contact_phone: typeof body?.contact_phone === 'string' ? body.contact_phone.trim() : undefined,
    assigned_to: (typeof body?.assigned_to === 'string' && body.assigned_to.trim()) || 'Purveyor Support Desk',
    post_follow_up_card: body?.post_follow_up_card ?? true,
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<Record<string, any>>(
        `${apiBase}/admin/prompts/${encodeURIComponent(promptId)}/status`,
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
      const status = err?.statusCode || err?.response?.status
      if (status && status >= 400 && status < 500) {
        const data = err?.data || err?.response?._data
        throw createError({
          statusCode: status,
          statusMessage: data?.message || data?.detail || 'Failed to update prompt follow-up',
          data,
        })
      }
    }
  }

  const nowIso = new Date().toISOString()
  return {
    data_source: 'preview' as const,
    prompt: {
      prompt_id: promptId,
      status: payload.status,
      follow_up_outcome: payload.follow_up_outcome || 'ACKNOWLEDGED',
      client_feedback: payload.client_feedback || '',
      next_reminder_at: payload.clear_next_reminder ? null : (payload.next_reminder_at || null),
      contact_name: payload.contact_name || '',
      contact_phone: payload.contact_phone || '',
      updated_at: nowIso,
    },
    chat_message: null,
    server_time_utc: nowIso,
  }
})
