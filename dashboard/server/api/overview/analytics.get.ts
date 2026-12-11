import {
  buildSeedOverviewAnalytics,
  type OverviewAnalyticsPayload,
} from '../../../app/utils/overviewAnalytics'

export default defineEventHandler(async (event): Promise<OverviewAnalyticsPayload> => {
  const query = getQuery(event)
  const days = Math.max(7, Math.min(Number(query.days) || 30, 365))
  const systemType = typeof query.systemType === 'string' ? query.systemType : 'ALL'
  const channelScope = typeof query.channelScope === 'string' ? query.channelScope : 'ALL'

  const config = useRuntimeConfig()
  const apiBase = String(config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || '').replace(
    /\/$/,
    '',
  )
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || 'purveyor-admin-key'

  if (apiBase) {
    try {
      const searchParams = new URLSearchParams({ days: String(days) })
      if (systemType && systemType !== 'ALL') searchParams.set('system_type', systemType)
      if (channelScope && channelScope !== 'ALL') searchParams.set('channel_scope', channelScope)

      const live = await $fetch<Omit<OverviewAnalyticsPayload, 'data_source'>>(
        `${apiBase}/api/admin/overview/analytics?${searchParams.toString()}`,
        {
          headers: {
            'X-Admin-Key': adminKey,
          },
          timeout: 4000,
        },
      )

      if (live && live.has_live_data) {
        return {
          ...live,
          data_source: 'live',
        }
      }
    } catch {
      // Backend unavailable or unconfigured — gracefully serve Purveyor KES operational preview data
    }
  }

  return buildSeedOverviewAnalytics({
    days,
    systemType,
    channelScope,
  })
})
