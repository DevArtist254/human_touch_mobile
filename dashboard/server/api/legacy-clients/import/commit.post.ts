export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend API URL is not configured for legacy JSON import.',
    })
  }

  try {
    return await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/legacy-clients/import/commit`,
      {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body: { payload: body?.payload ?? body },
        timeout: 30000,
      },
    )
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 500
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to import legacy JSON into dashboard',
      data,
    })
  }
})
