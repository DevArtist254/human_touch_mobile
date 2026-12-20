export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const ids = Array.isArray(body?.legacy_client_ids) ? body.legacy_client_ids : []
  if (ids.length === 0) {
    throw createError({ statusCode: 400, statusMessage: 'legacy_client_ids must be a non-empty array' })
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (!apiBase) {
    throw createError({
      statusCode: 503,
      statusMessage: 'Purveyor backend API URL is not configured.',
    })
  }

  try {
    return await $fetch<Record<string, any>>(
      `${apiBase}/api/admin/legacy-clients/bulk-delete`,
      {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body: { legacy_client_ids: ids },
        timeout: 10000,
      },
    )
  } catch (err: any) {
    const status = err?.statusCode || err?.response?.status || 500
    const data = err?.data || err?.response?._data
    throw createError({
      statusCode: status,
      statusMessage: data?.message || data?.detail || 'Failed to bulk delete legacy client records',
      data,
    })
  }
})
