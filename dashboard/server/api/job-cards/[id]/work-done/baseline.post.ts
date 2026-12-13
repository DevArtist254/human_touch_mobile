export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  if (!jobCardId) {
    throw createError({ statusCode: 400, statusMessage: 'Missing Job Card id' })
  }
  const body = await readBody(event)
  const { apiBase } = getPurveyorBackendConfig(event)

  try {
    return await $fetch(`${apiBase}/api/ops/job-cards/${encodeURIComponent(jobCardId)}/work-done/baseline`, {
      method: 'POST',
      headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
      body,
    })
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || err?.message || 'Failed to stage baseline work done item',
      data,
    })
  }
})
