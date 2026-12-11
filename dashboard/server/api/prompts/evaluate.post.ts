import { buildSeedAdminPrompts } from '../../../app/utils/maintenancePromptsCenter'

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const assetId = typeof body?.asset_id === 'string' && body.asset_id.trim() ? body.asset_id.trim() : undefined
  const unitId = typeof body?.unit_id === 'string' && body.unit_id.trim() ? body.unit_id.trim() : undefined

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const params = new URLSearchParams()
      if (assetId) params.set('asset_id', assetId)
      if (unitId) params.set('unit_id', unitId)
      const qs = params.toString() ? `?${params.toString()}` : ''

      const live = await $fetch<Record<string, any>>(
        `${apiBase}/admin/filter-decision/evaluate${qs}`,
        {
          method: 'POST',
          headers: buildPurveyorAdminHeaders(event),
          timeout: 8000,
        },
      )
      return {
        data_source: 'live' as const,
        ...live,
      }
    } catch (err: any) {
      const status = err?.statusCode || err?.response?.status
      if (status && status >= 400 && status < 500) {
        const data = err?.data || err?.response?._data
        throw createError({
          statusCode: status,
          statusMessage: data?.message || data?.detail || 'Filter decision evaluation failed',
          data,
        })
      }
    }
  }

  const seed = buildSeedAdminPrompts()
  return {
    data_source: 'preview' as const,
    evaluated_count: seed.length,
    open_prompts: seed.filter(p => p.status === 'OPEN'),
    server_time_utc: new Date().toISOString(),
  }
})
