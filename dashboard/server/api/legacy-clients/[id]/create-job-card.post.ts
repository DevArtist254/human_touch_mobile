export default defineEventHandler(async (event) => {
  const legacyClientId = getRouterParam(event, 'id')
  if (!legacyClientId) {
    throw createError({ statusCode: 400, statusMessage: 'legacy client id is required' })
  }

  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend API URL is not configured.',
    })
  }

  try {
    return await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/legacy-clients/${encodeURIComponent(legacyClientId)}/create-job-card`,
      {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body,
        timeout: 10000,
      },
    )
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 500
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to dispatch Job Card from legacy client',
      data,
    })
  }
})
