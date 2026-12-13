export default defineEventHandler(async (event) => {
  const body = await readBody(event).catch(() => ({}))
  const { apiBase } = getPurveyorBackendConfig(event)

  try {
    return await $fetch(`${apiBase}/api/admin/job-cards/reset`, {
      method: 'POST',
      headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
      body: body && typeof body === 'object' ? body : {},
    })
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || err?.message || 'Failed to reset Job Cards',
      data,
    })
  }
})
