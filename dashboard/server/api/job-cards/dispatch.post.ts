import {
  computeJobCardDispatchBilling,
  resolveJobChannelPreview,
  type ConsumableBillingLine,
  type TimePricingRule,
  type TransportBillingRule,
  type WorkDoneBillingLine,
} from '../../../app/utils/jobCardDispatch'

export default defineEventHandler(async (event) => {
  const body = await readBody(event)

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    const payload = { ...(body || {}) }
    if (typeof payload.scheduled_at === 'string') {
      const trimmed = payload.scheduled_at.trim()
      const parsed = trimmed ? new Date(trimmed) : null
      if (!trimmed || !parsed || Number.isNaN(parsed.getTime())) {
        delete payload.scheduled_at
      } else {
        payload.scheduled_at = parsed.toISOString()
      }
    }

    try {
      const response = await $fetch(`${apiBase}/api/admin/job-cards/dispatch`, {
        method: 'POST',
        headers: buildPurveyorAdminHeaders(event, {
          'Content-Type': 'application/json',
        }),
        body: payload,
      })
      return response
    } catch (err: any) {
      const status = err?.statusCode || err?.response?.status || 502
      const data = err?.data || err?.response?._data
      const detailMessage = Array.isArray(data?.detail)
        ? data.detail
            .map((d: any) => {
              const field = Array.isArray(d?.loc) ? d.loc.filter((p: any) => p !== 'body').join('.') : ''
              return field ? `${field}: ${d?.msg || 'invalid value'}` : String(d?.msg || 'Validation error')
            })
            .join(' | ')
        : (typeof data?.detail === 'string' ? data.detail : null)
      throw createError({
        statusCode: status,
        statusMessage: data?.message || detailMessage || err?.message || 'Failed to dispatch Job Card to Purveyor backend',
        data,
      })
    }
  }

  // Standalone dashboard fallback enforcing the exact same channel routing & KES billing rules
  const timeRule: TimePricingRule = {
    hourlyLaborRate: Number(body?.billing_config?.hourly_labor_rate ?? 3500),
    technicianCount: Number(body?.billing_config?.technician_count ?? 1),
    technicianMultiplier: Number(body?.billing_config?.technician_multiplier ?? 1),
    activeHours: Number(body?.estimated_active_hours ?? 0),
    breakHours: 0,
    includeBreakInBilling: Boolean(body?.billing_config?.include_break_in_billing ?? false),
  }

  const transportRule: TransportBillingRule = {
    transportZoneRef: String(body?.billing_config?.transport_zone_ref ?? ''),
    transportMinAmount: Number(body?.billing_config?.transport_min_amount ?? 0),
    transportMaxAmount: Number(body?.billing_config?.transport_max_amount ?? 999999),
    transportBilledAmount: Number(body?.billing_config?.transport_billed_amount ?? 0),
    transportAdminOverride: Boolean(body?.billing_config?.transport_admin_override ?? false),
    transportOverrideReason: body?.billing_config?.transport_override_reason || undefined,
  }

  const workItems: WorkDoneBillingLine[] = (body?.work_done_items || []).map((w: any, idx: number) => ({
    id: w.id || `w-${idx + 1}`,
    description: w.description || 'Service Item',
    category: w.category || 'Preventive',
    serviceItemCode: w.service_item_code || 'SVC-GEN',
    qty: Number(w.qty ?? 1),
    workItemRate: Number(w.work_item_rate ?? w.unit_rate ?? 0),
    isBillable: Boolean(w.is_billable ?? true),
    coverageReason: w.coverage_reason || 'Billable',
    linkedPromptId: w.linked_prompt_id || null,
    linkedFilterUnitId: w.linked_filter_unit_id || null,
  }))

  const consumables: ConsumableBillingLine[] = (body?.parts_used || []).map((p: any, idx: number) => ({
    id: `p-${idx + 1}`,
    erpnextItemCode: p.erpnext_item_code || 'PART-GEN',
    itemName: p.item_name || 'Consumable',
    uom: p.uom || 'Nos',
    qty: Number(p.qty ?? 1),
    erpUnitPrice: Number(p.erp_unit_price ?? p.unit_rate ?? 0),
    dashboardUnitPrice: Number(p.dashboard_unit_price ?? p.unit_rate ?? 0),
    isBillable: Boolean(p.is_billable ?? true),
    coverageReason: p.coverage_reason || 'Billable',
  }))

  const summary = computeJobCardDispatchBilling(timeRule, transportRule, workItems, consumables)
  if (!summary.isValid) {
    throw createError({
      statusCode: 422,
      statusMessage: summary.validationErrors.join(' | '),
      data: { validation_errors: summary.validationErrors },
    })
  }

  const jobCardNo = String(body?.job_card_no || `JC-${Date.now().toString().slice(-6)}`)
  const channel = resolveJobChannelPreview(body?.asset_id, jobCardNo)
  const nowIso = new Date().toISOString()

  return {
    mode: 'standalone',
    job_card: {
      id: body?.id || `jc_${Math.random().toString(36).slice(2, 12)}`,
      job_card_no: jobCardNo,
      asset_id: body?.asset_id || null,
      channel_id: channel.channelId,
      channel_scope: channel.channelScope,
      status: 'Assigned',
      assigned_technician: body?.assigned_technician || '',
      assigned_technicians: body?.assigned_technicians || (body?.assigned_technician ? [body.assigned_technician] : []),
      work_done_items: body?.work_done_items || [],
      cost_breakdown: summary,
      updated_at: nowIso,
    },
    channel: {
      channel_id: channel.channelId,
      channel_name: channel.channelHandle.replace(/^#/, ''),
      channel_scope: channel.channelScope,
    },
    events: [
      { event_type: 'JOB_CARD_CREATED', created_at: nowIso },
      { event_type: 'JOB_CARD_ASSIGNED', created_at: nowIso },
    ],
    server_time_utc: nowIso,
  }
})
