import {
  buildSeedGovernanceSummary,
  type ErpBillingRatesPayload,
  type ErpStockInvoicesPayload,
  type GovernanceJobCardRecord,
  type GovernanceSummaryResponse,
  type TimeAuthorityInfo,
  type TimeGeoAuditLogRecord,
} from '../../../app/utils/governanceAuditCenter'

export default defineEventHandler(async (event): Promise<GovernanceSummaryResponse> => {
  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const headers = buildPurveyorAdminHeaders(event)
      const [jcRes, ratesRes, invoicesRes, auditRes, timeRes] = await Promise.all([
        $fetch<{ job_cards?: GovernanceJobCardRecord[] }>(`${apiBase}/api/admin/job-cards`, {
          headers,
          timeout: 4500,
        }),
        $fetch<ErpBillingRatesPayload>(`${apiBase}/erp/billing-rates`, {
          headers,
          timeout: 4500,
        }),
        $fetch<ErpStockInvoicesPayload>(`${apiBase}/erp/stock-invoices?limit=150`, {
          headers,
          timeout: 4500,
        }),
        $fetch<{
          logs?: TimeGeoAuditLogRecord[]
          summary?: GovernanceSummaryResponse['audit_summary']
        }>(`${apiBase}/audit/time-geo-logs?limit=150`, {
          headers,
          timeout: 4500,
        }),
        $fetch<TimeAuthorityInfo>(`${apiBase}/time/authority`, {
          timeout: 3000,
        }).catch(() => ({ server_time_utc: new Date().toISOString() })),
      ])

      const logs = auditRes?.logs || []
      return {
        data_source: 'live',
        currency: 'KES',
        time_authority: timeRes,
        job_cards: jcRes?.job_cards || [],
        billing_rates: ratesRes,
        stock_invoices: invoicesRes,
        audit_logs: logs,
        audit_summary: auditRes?.summary || {
          total: logs.length,
          flagged_count: logs.filter(l => l.verification_status === 'Flagged_Review').length,
          clock_skew_count: logs.filter(l => l.clock_skew_flagged).length,
          mock_location_count: logs.filter(l => l.is_mock_location).length,
        },
        server_time_utc: timeRes.server_time_utc || new Date().toISOString(),
      }
    } catch {
      // Backend unavailable — serve Kenya Purveyor KES governance preview
    }
  }

  return buildSeedGovernanceSummary()
})
