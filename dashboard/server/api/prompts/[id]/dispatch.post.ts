export default defineEventHandler(async (event) => {
  const promptId = getRouterParam(event, 'id')
  if (!promptId) {
    throw createError({ statusCode: 400, statusMessage: 'prompt id is required' })
  }

  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const payload = {
    assigned_technician: (typeof body?.assigned_technician === 'string' && body.assigned_technician.trim()) || 'tech-01',
    client_name: (typeof body?.client_name === 'string' && body.client_name.trim()) || 'Purveyor Client',
    erpnext_customer_id: (typeof body?.erpnext_customer_id === 'string' && body.erpnext_customer_id.trim()) || 'CUST-DEFAULT',
    site_name: typeof body?.site_name === 'string' ? body.site_name.trim() : '',
    site_location: (typeof body?.site_location === 'string' && body.site_location.trim()) || 'Kenya Site',
    urgency: body?.urgency || 'High',
    source_warehouse: (typeof body?.source_warehouse === 'string' && body.source_warehouse.trim()) || 'Main Depot - PURV',
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<Record<string, any>>(
        `${apiBase}/admin/prompts/${encodeURIComponent(promptId)}/create-replacement-job-card`,
        {
          method: 'POST',
          headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
          body: payload,
          timeout: 6000,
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
          statusMessage: data?.message || data?.detail || 'Failed to create replacement job card',
          data,
        })
      }
    }
  }

  const nowIso = new Date().toISOString()
  const jcNo = `PJC-REPL-${Math.random().toString(36).slice(2, 8).toUpperCase()}`
  return {
    data_source: 'preview' as const,
    prompt: {
      prompt_id: promptId,
      status: 'JOB_CARD_CREATED',
      follow_up_outcome: 'SERVICE_APPROVED',
      linked_job_card_id: `jc-repl-${Math.random().toString(36).slice(2, 8)}`,
      next_reminder_at: null,
      updated_at: nowIso,
    },
    job_card: {
      id: `jc-repl-${Math.random().toString(36).slice(2, 8)}`,
      job_card_no: jcNo,
      status: 'Assigned',
      assigned_technician: payload.assigned_technician,
    },
    erpnext_stock_check: {
      item_code: body?.erpnext_item_code || 'PART-FILTER-MEDIA',
      warehouse: payload.source_warehouse,
      status: 'READY_FOR_DISPATCH',
    },
    already_created: false,
  }
})
