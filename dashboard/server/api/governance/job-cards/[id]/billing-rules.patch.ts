export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  if (!jobCardId) {
    throw createError({ statusCode: 400, statusMessage: 'job card id is required' })
  }

  const body = await readBody<Record<string, any>>(event)
  if (!body?.billing_config || typeof body.billing_config !== 'object') {
    throw createError({ statusCode: 400, statusMessage: 'billing_config payload is required' })
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<Record<string, any>>(
        `${apiBase}/api/admin/job-cards/${encodeURIComponent(jobCardId)}/billing-rules`,
        {
          method: 'PATCH',
          headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
          body,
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
          statusMessage: data?.message || data?.detail || 'Billing rule update rejected',
          data,
        })
      }
    }
  }

  return {
    data_source: 'preview' as const,
    job_card: {
      id: jobCardId,
      billing_config: body.billing_config,
      updated_at: new Date().toISOString(),
    },
  }
})
