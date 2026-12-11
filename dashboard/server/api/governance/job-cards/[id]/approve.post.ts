export default defineEventHandler(async (event) => {
  const jobCardId = getRouterParam(event, 'id')
  if (!jobCardId) {
    throw createError({ statusCode: 400, statusMessage: 'job card id is required' })
  }

  const body = await readBody<Record<string, any>>(event).catch(() => ({}))
  const sourceWarehouse =
    (typeof body?.source_warehouse === 'string' && body.source_warehouse.trim()) || 'Main Depot - PURV'

  const payload: Record<string, any> = {
    source_warehouse: sourceWarehouse,
  }
  if (body?.client_signoff) {
    payload.client_signoff = body.client_signoff
  }

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const live = await $fetch<Record<string, any>>(
        `${apiBase}/job-cards/${encodeURIComponent(jobCardId)}/approve`,
        {
          method: 'POST',
          headers: buildPurveyorAdminHeaders(event, { 'Content-Type': 'application/json' }),
          body: payload,
          timeout: 6500,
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
          statusMessage: data?.message || data?.detail || 'Job card approval failed',
          data,
        })
      }
    }
  }

  const nowIso = new Date().toISOString()
  const code = Math.random().toString(36).slice(2, 8).toUpperCase()
  const salesInvoiceId = `SINV-PURV-${code}`
  const stockEntryId = `MAT-STE-${code}`
  const grandTotal = Number(body?.preview_grand_total || 0)

  return {
    data_source: 'preview' as const,
    job_card: {
      id: jobCardId,
      status: 'Billed_Draft',
      erpnext_sales_invoice_id: salesInvoiceId,
      erpnext_stock_entry_id: stockEntryId,
      updated_at: nowIso,
    },
    sales_invoice: {
      sales_invoice_id: salesInvoiceId,
      job_card_id: jobCardId,
      customer_id: body?.customer_id || 'CUST-GENERAL',
      docstatus: 0,
      grand_total: grandTotal,
      synced_to_erpnext: true,
      server_created_at: nowIso,
      payload: { doctype: 'Sales Invoice', currency: 'KES', items: [] },
    },
    stock_entry: {
      stock_entry_id: stockEntryId,
      job_card_id: jobCardId,
      stock_entry_type: 'Material Issue',
      warehouse: sourceWarehouse,
      synced_to_erpnext: true,
      server_created_at: nowIso,
      payload: { doctype: 'Stock Entry', stock_entry_type: 'Material Issue', from_warehouse: sourceWarehouse, items: [] },
    },
  }
})
