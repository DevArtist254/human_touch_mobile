export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  const assetId = typeof query.asset_id === 'string' ? query.asset_id.trim() : ''
  if (!assetId) {
    return { asset_id: '', datasheets: [], count: 0 }
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  try {
    const data = await $fetch<Record<string, any>>(
      `${apiBase}/api/ops/assets/${encodeURIComponent(assetId)}/datasheets`,
      {
        headers: buildPurveyorAdminHeaders(event),
      },
    )
    const rawList = Array.isArray(data?.datasheets) ? data.datasheets : []
    const datasheets = rawList.map((item: Record<string, any>) => ({
      ...item,
      proxy_url: item?.datasheet_id ? `/api/datasheets/${encodeURIComponent(item.datasheet_id)}` : item?.content_url,
    }))
    return {
      asset_id: assetId,
      datasheets,
      count: datasheets.length,
      server_time_utc: data?.server_time_utc || new Date().toISOString(),
    }
  } catch (err: any) {
    const statusCode = Number(err?.response?.status || err?.statusCode || 502)
    throw createError({
      statusCode,
      statusMessage: err?.data?.message || err?.message || 'Failed to fetch asset data sheets',
    })
  }
})
