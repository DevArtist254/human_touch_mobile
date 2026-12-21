export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  const logsLimit = Math.max(1, Math.min(Number(query.logs_limit) || 20, 100))
  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend API URL is not configured.',
    })
  }

  try {
    return await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/settings/otp?logs_limit=${logsLimit}`,
      {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 10000,
      },
    )
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 500
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to load OTP delivery settings',
      data,
    })
  }
})
