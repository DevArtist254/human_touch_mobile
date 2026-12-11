import {
  buildSeedCalendarSummary,
  getWeekBounds,
  toIsoDate,
  type CalendarFilterCategory,
  type CalendarSummaryResponse,
} from '../../../app/utils/operationsCalendar'

const VALID_CATEGORIES = new Set<CalendarFilterCategory>([
  'ALL',
  'TECH_WORK',
  'OPERATOR_LOGS',
  'ALERTS_FOLLOWUPS',
])

export default defineEventHandler(async (event): Promise<CalendarSummaryResponse> => {
  const query = getQuery(event)
  const fallbackWeek = getWeekBounds(toIsoDate(new Date()))
  const startDate =
    typeof query.start_date === 'string' && query.start_date.trim()
      ? query.start_date.trim().slice(0, 10)
      : fallbackWeek.startDate
  const endDate =
    typeof query.end_date === 'string' && query.end_date.trim()
      ? query.end_date.trim().slice(0, 10)
      : fallbackWeek.endDate

  const rawCategory = typeof query.event_category === 'string' ? query.event_category.trim().toUpperCase() : 'ALL'
  const eventCategory: CalendarFilterCategory = VALID_CATEGORIES.has(rawCategory as CalendarFilterCategory)
    ? (rawCategory as CalendarFilterCategory)
    : 'ALL'

  const assetId = typeof query.asset_id === 'string' && query.asset_id.trim() ? query.asset_id.trim() : undefined
  const siteId = typeof query.site_id === 'string' && query.site_id.trim() ? query.site_id.trim() : undefined
  const technicianId =
    typeof query.technician_id === 'string' && query.technician_id.trim()
      ? query.technician_id.trim()
      : undefined
  const systemType =
    typeof query.system_type === 'string' && query.system_type.trim() ? query.system_type.trim() : undefined

  const { apiBase } = getPurveyorBackendConfig(event)
  if (apiBase) {
    try {
      const params = new URLSearchParams({
        start_date: startDate,
        end_date: endDate,
        event_category: eventCategory,
      })
      if (assetId) params.set('asset_id', assetId)
      if (siteId) params.set('site_id', siteId)
      if (technicianId) params.set('technician_id', technicianId)
      if (systemType) params.set('system_type', systemType)

      const live = await $fetch<Omit<CalendarSummaryResponse, 'data_source'>>(
        `${apiBase}/api/ops/calendar-summary?${params.toString()}`,
        {
          headers: buildPurveyorAdminHeaders(event),
          timeout: 5000,
        },
      )

      return {
        data_source: 'live',
        ...live,
      }
    } catch (err: any) {
      const status = err?.statusCode || err?.response?.status
      if (status === 403 || status === 422) {
        const data = err?.data || err?.response?._data
        throw createError({
          statusCode: status,
          statusMessage: data?.message || data?.detail || 'Calendar query rejected',
          data,
        })
      }
    }
  }

  return buildSeedCalendarSummary(startDate, endDate, {
    asset_id: assetId,
    site_id: siteId,
    technician_id: technicianId,
    system_type: systemType,
    event_category: eventCategory,
  })
})
