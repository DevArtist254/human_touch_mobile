export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  if (!jobCardId) {
    throw createError({ statusCode: 400, statusMessage: 'Missing Job Card id' })
  }
  const body = await readBody(event)
  const { apiBase } = getPurveyorBackendConfig(event)

  try {
    return await $fetch(`${apiBase}/api/admin/job-cards/${encodeURIComponent(jobCardId)}/billing-rules`, {
      method: 'PATCH',
      headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
      body,
    })
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || err?.message || 'Failed to update Job Card billing rules',
      data,
    })
  }
})
