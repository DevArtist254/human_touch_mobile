export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  const workItemId = getRouterParam(event, 'workItemId')
  if (!jobCardId || !workItemId) {
    throw createError({ statusCode: 400, statusMessage: 'Missing Job Card id or Work Item id' })
  }
  const body = await readBody(event)
  const { apiBase } = getPurveyorBackendConfig(event)

  try {
    return await $fetch(
      `${apiBase}/api/ops/job-cards/${encodeURIComponent(jobCardId)}/work-done/${encodeURIComponent(workItemId)}/approve`,
      {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body,
      },
    )
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 502
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || err?.message || 'Failed to approve additional work done order',
      data,
    })
  }
})
