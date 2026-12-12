import type { CalendarEventItem } from '../../../app/utils/operationsCalendar'

export default defineEventHandler(async (event) => {
  const body = await readBody<Record<string, any>>(event)
  const assetId = String(body?.asset_id || '').trim()
  const clientName = String(body?.client_name || '').trim()
  const jobType = String(body?.job_type || 'Quarterly Preventive Service').trim()
  const assignedTechnician = String(body?.assigned_technician || '').trim()
  const siteName = String(body?.site_name || '').trim()
  const siteLocation = String(body?.site_location || siteName || 'Kenya Site').trim()
  const systemType = String(body?.system_type || 'RO Plant').trim()
  const urgency = String(body?.urgency || 'Normal').trim()
  const scheduledDate = String(body?.scheduled_date || new Date().toISOString().slice(0, 10)).slice(0, 10)
  const scheduledTime = String(body?.scheduled_time || '09:00').slice(0, 5)
  const hourlyLaborRate = Number(body?.hourly_labor_rate ?? 3500)
  const estimatedHours = Number(body?.estimated_active_hours ?? 2)
  const transportFlatKes = Number(body?.transport_flat_kes ?? 3500)
  const notes = String(body?.notes || '').trim()

  if (!assetId || !clientName || !assignedTechnician) {
    throw createError({
      statusCode: 400,
      statusMessage: 'asset_id, client_name, and assigned_technician are required to schedule a field visit',
    })
  }

  const occurredAtIso = `${scheduledDate}T${scheduledTime}:00Z`
  const jobCardNo = `JC-${scheduledDate.slice(0, 4)}-${Math.floor(1000 + Math.random() * 9000)}`

  const dispatchPayload = {
    job_card_no: jobCardNo,
    asset_id: assetId,
    client_name: clientName,
    erpnext_customer_id: String(body?.erpnext_customer_id || `CUST-${clientName.toUpperCase().replace(/[^A-Z0-9]+/g, '-').slice(0, 18)}`),
    site_name: siteName || siteLocation,
    site_location: siteLocation,
    system_type: systemType,
    job_type: jobType,
    urgency,
    assigned_technician: assignedTechnician,
    estimated_active_hours: estimatedHours,
    scheduled_at: occurredAtIso,
    work_done_items: notes
      ? [
          {
            description: notes,
            qty: 1,
            unit_rate: 0,
            is_billable: false,
            coverage_reason: 'Included in Visit Scope',
          },
        ]
      : [],
    billing_config: {
      currency: 'KES',
      hourly_labor_rate: hourlyLaborRate,
      technician_count: 1,
      technician_multiplier: 1.0,
      transport_mode: 'ZONE_FLAT',
      zone_flat_rate: transportFlatKes,
      transport_billed_amount: transportFlatKes,
      source_warehouse: 'Main Depot - PURV',
    },
  }

  const { apiBase } = getPurveyorBackendConfig(event)
  if (apiBase) {
    try {
      const live = await $fetch<Record<string, any>>(`${apiBase}/api/admin/job-cards/dispatch`, {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
        body: dispatchPayload,
        timeout: 6000,
      })
      return {
        data_source: 'live' as const,
        job_card: live.job_card || live,
      }
    } catch (err: any) {
      const status = err?.statusCode || err?.response?.status
      if (status && status >= 400 && status < 500) {
        const data = err?.data || err?.response?._data
        throw createError({
          statusCode: status,
          statusMessage: data?.message || data?.detail || 'Job card dispatch rejected',
          data,
        })
      }
    }
  }

  const grandTotal = Math.round(estimatedHours * hourlyLaborRate + transportFlatKes)
  const previewEvent: CalendarEventItem = {
    event_id: `cal-jc-${Date.now()}`,
    event_category: 'TECH_JOB_CARD',
    asset_id: assetId,
    asset_name: `${assetId} (${clientName})`,
    site_name: siteName || siteLocation,
    system_type: systemType,
    actor_name: assignedTechnician,
    actor_role: 'Technician',
    occurred_at: occurredAtIso,
    server_received_at: new Date().toISOString(),
    sync_flag: 'Verified',
    title: `${jobType} (Scheduled)`,
    summary_metrics: `${jobCardNo} • ${estimatedHours.toFixed(2)} hrs est. • KES ${hourlyLaborRate.toLocaleString('en-KE')}/hr`,
    thumbnail_url: null,
    linked_record_id: jobCardNo,
    billable_total: grandTotal,
  }

  return {
    data_source: 'preview' as const,
    event: previewEvent,
  }
})
