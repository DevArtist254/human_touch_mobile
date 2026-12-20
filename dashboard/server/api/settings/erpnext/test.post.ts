export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend API URL is not configured.',
    })
  }

  try {
    return await $fetch<Record<string, any>>(`${apiBase}/api/admin/settings/erpnext/test`, {
      method: 'POST',
      headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
      body: body || {},
      timeout: 20000,
    })
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 500
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to test ERPNext connection',
      data,
    })
  }
})
