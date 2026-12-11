export interface GovernanceJobCardRecord {
  id: string
  job_card_no: string
  asset_id: string | null
  channel_id?: string | null
  client_name: string
  erpnext_customer_id: string
  site_name: string
  site_location: string
  system_type: string
  job_type: string
  urgency: string
  status: string
  assigned_technician: string
  assigned_technicians?: string[]
  work_done_items: Array<Record<string, any>>
  parts_used: Array<Record<string, any>>
  billing_config: Record<string, any>
  cost_breakdown: {
    currency?: string
    active_hours?: number
    billable_hours?: number
    hourly_labor_rate?: number
    time_on_site_total?: number
    transport_total?: number
    work_done_billable_total?: number
    parts_billable_total?: number
    grand_total?: number
  }
  client_signoff?: Record<string, any> | null
  erpnext_stock_entry_id?: string | null
  erpnext_sales_invoice_id?: string | null
  updated_at: string
}

export interface ErpLaborTier {
  code: string
  label: string
  hourly_rate_kes: number
  multiplier: number
}

export interface ErpTransportZone {
  zone_ref: string
  min_kes: number
  max_kes: number
  default_kes: number
}

export interface ErpConsumableRate {
  erpnext_item_code: string
  item_name: string
  category?: string
  uom?: string
  erp_unit_price?: number
  unit_rate?: number
}

export interface ErpBillingRatesPayload {
  currency: string
  hourly_labor_rate: number
  emergency_multiplier: number
  after_hours_multiplier?: number
  labor_tiers: ErpLaborTier[]
  transport_zones: ErpTransportZone[]
  consumable_catalog: ErpConsumableRate[]
}

export interface ErpSalesInvoiceRecord {
  sales_invoice_id: string
  job_card_id: string
  customer_id: string
  docstatus: number
  grand_total: number
  synced_to_erpnext: boolean
  server_created_at: string
  payload: Record<string, any>
}

export interface ErpStockEntryRecord {
  stock_entry_id: string
  job_card_id: string
  stock_entry_type: string
  warehouse: string
  synced_to_erpnext: boolean
  server_created_at: string
  payload: Record<string, any>
}

export interface ErpStockInvoicesPayload {
  currency: string
  warehouses: string[]
  sales_invoices: ErpSalesInvoiceRecord[]
  pending_invoices: ErpSalesInvoiceRecord[]
  stock_entries: ErpStockEntryRecord[]
  totals: {
    sales_invoices_count: number
    pending_invoices_count: number
    stock_entries_count: number
    total_billed_kes: number
  }
}

export interface TimeGeoAuditLogRecord {
  log_id: string
  session_id: string | null
  subject_id: string
  subject_type: string
  device_id: string | null
  asset_id: string | null
  action_type: string
  device_timestamp: string | null
  server_received_at: string
  clock_skew_seconds: number | null
  clock_skew_flagged: boolean
  lat: number | null
  lng: number | null
  accuracy_m: number | null
  geo_distance_m: number | null
  within_geofence: boolean | null
  is_mock_location: boolean
  verification_status: string
  notes?: string | null
}

export interface TimeAuthorityInfo {
  server_time_utc: string
  epoch_ms?: number
  clock_skew_threshold_seconds?: number
  max_gps_accuracy_m?: number
}

export interface GovernanceSummaryResponse {
  data_source: 'live' | 'preview'
  currency: string
  time_authority: TimeAuthorityInfo
  job_cards: GovernanceJobCardRecord[]
  billing_rates: ErpBillingRatesPayload
  stock_invoices: ErpStockInvoicesPayload
  audit_logs: TimeGeoAuditLogRecord[]
  audit_summary: {
    total: number
    flagged_count: number
    clock_skew_count: number
    mock_location_count: number
  }
  server_time_utc: string
}

export function formatGovKes(value: number | string | null | undefined): string {
  const num = Number(value ?? 0)
  if (!Number.isFinite(num)) return 'KES 0'
  return `KES ${Math.round(num).toLocaleString('en-KE')}`
}

export function formatGovDate(iso: string | null | undefined): string {
  if (!iso) return '—'
  const dt = new Date(iso)
  if (Number.isNaN(dt.getTime())) return iso
  return new Intl.DateTimeFormat('en-GB', {
    day: '2-digit',
    month: 'short',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  }).format(dt)
}

export function isJobCardPendingApproval(jc: Pick<GovernanceJobCardRecord, 'status' | 'erpnext_sales_invoice_id'>): boolean {
  if (jc.erpnext_sales_invoice_id) return false
  return !['Approved', 'Billed_Draft', 'Synced_ERPNext', 'Cancelled'].includes(jc.status)
}

export function buildSeedGovernanceSummary(): GovernanceSummaryResponse {
  const now = new Date()
  const hoursAgo = (h: number) => new Date(now.getTime() - h * 3_600_000).toISOString()

  const jobCards: GovernanceJobCardRecord[] = [
    {
      id: 'jc-seed-264',
      job_card_no: 'JC-2026-0264',
      asset_id: 'ASSET-ICETIC-RO1000',
      channel_id: 'asset-ASSET-ICETIC-RO1000',
      client_name: 'ICETIC TALA Bottling Ltd',
      erpnext_customer_id: 'CUST-ICETIC-TALA',
      site_name: 'ICETIC Tala Plant',
      site_location: 'Machakos · Matungulu',
      system_type: 'RO Water Plant - Bottling',
      job_type: 'Quarterly Preventive Service',
      urgency: 'Normal',
      status: 'Pending_Client_Approval',
      assigned_technician: 'tech-01',
      assigned_technicians: ['tech-01', 'tech-02'],
      work_done_items: [
        { description: 'CIP flush & permeate conductivity calibration', qty: 1, unit_rate: 12000, is_billable: true },
        { description: 'High-pressure pump seal inspection', qty: 1, unit_rate: 6500, is_billable: true },
      ],
      parts_used: [
        { erpnext_item_code: 'FLT-SED-20J-5U', item_name: '20" Jumbo Sediment 5µ', qty: 2, uom: 'Nos', unit_rate: 2800, is_billable: true },
        { erpnext_item_code: 'FLT-CTO-10', item_name: '10" CTO Carbon Block', qty: 2, uom: 'Nos', unit_rate: 1950, is_billable: true },
        { erpnext_item_code: 'CHEM-ANTI-20L', item_name: 'Antiscalant Chemical 20L', qty: 1, uom: 'Can', unit_rate: 14500, is_billable: true },
      ],
      billing_config: {
        hourly_labor_rate: 3500,
        technician_count: 1,
        technician_multiplier: 1,
        transport_mode: 'ZONE_FLAT',
        transport_zone_ref: 'Machakos / Tala / Athi',
        transport_min_amount: 3500,
        transport_max_amount: 9500,
        transport_billed_amount: 5500,
      },
      cost_breakdown: {
        currency: 'KES',
        active_hours: 4.0,
        billable_hours: 4.0,
        hourly_labor_rate: 3500,
        time_on_site_total: 14000,
        transport_total: 5500,
        work_done_billable_total: 18500,
        parts_billable_total: 24000,
        grand_total: 62000,
      },
      client_signoff: {
        client_name: 'Peter Mutua',
        company: 'ICETIC TALA',
        signed_at: hoursAgo(3),
      },
      erpnext_stock_entry_id: null,
      erpnext_sales_invoice_id: null,
      updated_at: hoursAgo(2),
    },
    {
      id: 'jc-seed-108',
      job_card_no: 'JC-2026-0108',
      asset_id: 'ASSET-AAR-DIALYSIS',
      channel_id: 'asset-ASSET-AAR-DIALYSIS',
      client_name: 'AAR Hospital Kiambu Rd',
      erpnext_customer_id: 'CUST-AAR-HOSPITAL',
      site_name: 'AAR Dialysis Wing',
      site_location: 'Nairobi · Kiambu Road',
      system_type: 'RO Water Plant - Haemodialysis',
      job_type: 'Filter Replacement',
      urgency: 'Critical',
      status: 'Completed',
      assigned_technician: 'tech-01',
      assigned_technicians: ['tech-01'],
      work_done_items: [
        { description: 'Stage-2 RO 4040 membrane replacement & disinfection', qty: 1, unit_rate: 18000, is_billable: true },
      ],
      parts_used: [
        { erpnext_item_code: 'MEM-RO-4040', item_name: 'RO Membrane 4040 Brackish', qty: 1, uom: 'Nos', unit_rate: 38500, is_billable: true },
      ],
      billing_config: {
        hourly_labor_rate: 5200,
        technician_count: 1,
        technician_multiplier: 1,
        transport_mode: 'ZONE_FLAT',
        transport_zone_ref: 'Nairobi Metro',
        transport_min_amount: 1500,
        transport_max_amount: 4500,
        transport_billed_amount: 3000,
      },
      cost_breakdown: {
        currency: 'KES',
        active_hours: 3.5,
        billable_hours: 3.5,
        hourly_labor_rate: 5200,
        time_on_site_total: 18200,
        transport_total: 3000,
        work_done_billable_total: 18000,
        parts_billable_total: 38500,
        grand_total: 77700,
      },
      client_signoff: null,
      erpnext_stock_entry_id: null,
      erpnext_sales_invoice_id: null,
      updated_at: hoursAgo(5),
    },
    {
      id: 'jc-seed-251',
      job_card_no: 'JC-2026-0251',
      asset_id: 'ASSET-MAZIWA-ATM04',
      channel_id: 'asset-ASSET-MAZIWA-ATM04',
      client_name: 'Maziwa Fresh Dairy Hub',
      erpnext_customer_id: 'CUST-MAZIWA-FRESH',
      site_name: 'Ruiru Dairy Processing',
      site_location: 'Kiambu · Ruiru',
      system_type: 'Milk ATM / Milk Processing',
      job_type: 'Quarterly Preventive Service',
      urgency: 'Normal',
      status: 'Billed_Draft',
      assigned_technician: 'tech-03',
      assigned_technicians: ['tech-03'],
      work_done_items: [
        { description: 'Chiller calibration & CIP sanitization cycle', qty: 1, unit_rate: 9500, is_billable: true },
      ],
      parts_used: [
        { erpnext_item_code: 'SEAL-FOOD-KIT', item_name: 'Food-Grade Peristaltic Seal Kit', qty: 1, uom: 'Set', unit_rate: 6800, is_billable: true },
      ],
      billing_config: {
        hourly_labor_rate: 3500,
        technician_count: 1,
        technician_multiplier: 1,
        transport_mode: 'ZONE_FLAT',
        transport_zone_ref: 'Kiambu / Ruiru / Thika',
        transport_min_amount: 2500,
        transport_max_amount: 6500,
        transport_billed_amount: 4000,
      },
      cost_breakdown: {
        currency: 'KES',
        active_hours: 2.0,
        billable_hours: 2.0,
        hourly_labor_rate: 3500,
        time_on_site_total: 7000,
        transport_total: 4000,
        work_done_billable_total: 9500,
        parts_billable_total: 6800,
        grand_total: 27300,
      },
      client_signoff: {
        client_name: 'Grace Wanjiku',
        company: 'Maziwa Fresh',
        signed_at: hoursAgo(28),
      },
      erpnext_stock_entry_id: 'MAT-STE-2026-0251',
      erpnext_sales_invoice_id: 'SINV-PURV-2026-0251',
      updated_at: hoursAgo(26),
    },
  ]

  const salesInvoices: ErpSalesInvoiceRecord[] = [
    {
      sales_invoice_id: 'SINV-PURV-2026-0251',
      job_card_id: 'jc-seed-251',
      customer_id: 'CUST-MAZIWA-FRESH',
      docstatus: 0,
      grand_total: 27300,
      synced_to_erpnext: true,
      server_created_at: hoursAgo(26),
      payload: {
        doctype: 'Sales Invoice',
        customer: 'CUST-MAZIWA-FRESH',
        currency: 'KES',
        items: [
          { item_code: 'SVC-FIELD-LABOR', item_name: 'Field Labor (2.0 hrs)', qty: 2, rate: 3500, amount: 7000 },
          { item_code: 'SVC-TRANSPORT', item_name: 'Transport — Kiambu / Ruiru / Thika', qty: 1, rate: 4000, amount: 4000 },
          { item_code: 'SVC-CIP-DAIRY', item_name: 'Chiller calibration & CIP sanitization cycle', qty: 1, rate: 9500, amount: 9500 },
          { item_code: 'SEAL-FOOD-KIT', item_name: 'Food-Grade Peristaltic Seal Kit', qty: 1, rate: 6800, amount: 6800 },
        ],
      },
    },
  ]

  const stockEntries: ErpStockEntryRecord[] = [
    {
      stock_entry_id: 'MAT-STE-2026-0251',
      job_card_id: 'jc-seed-251',
      stock_entry_type: 'Material Issue',
      warehouse: 'Main Depot - PURV',
      synced_to_erpnext: true,
      server_created_at: hoursAgo(26),
      payload: {
        doctype: 'Stock Entry',
        stock_entry_type: 'Material Issue',
        from_warehouse: 'Main Depot - PURV',
        items: [
          { item_code: 'SEAL-FOOD-KIT', item_name: 'Food-Grade Peristaltic Seal Kit', qty: 1, uom: 'Set' },
        ],
      },
    },
  ]

  const auditLogs: TimeGeoAuditLogRecord[] = [
    {
      log_id: 'aud-901',
      session_id: 'sess-tech01',
      subject_id: 'tech-01',
      subject_type: 'Technician',
      device_id: 'DEV-PIXEL8-SAM',
      asset_id: 'ASSET-ICETIC-RO1000',
      action_type: 'JOB_CARD_SUBMIT',
      device_timestamp: hoursAgo(2),
      server_received_at: hoursAgo(2),
      clock_skew_seconds: 1.4,
      clock_skew_flagged: false,
      lat: -1.2731,
      lng: 37.3198,
      accuracy_m: 12.5,
      geo_distance_m: 34.2,
      within_geofence: true,
      is_mock_location: false,
      verification_status: 'Verified',
      notes: 'On-site geofence & NTP authority verified',
    },
    {
      log_id: 'aud-902',
      session_id: 'sess-tech02',
      subject_id: 'tech-02',
      subject_type: 'Technician',
      device_id: 'DEV-S23-BRIAN',
      asset_id: 'ASSET-AAR-DIALYSIS',
      action_type: 'TRAVEL_MILESTONE',
      device_timestamp: hoursAgo(4),
      server_received_at: hoursAgo(4),
      clock_skew_seconds: 412.6,
      clock_skew_flagged: true,
      lat: -1.2245,
      lng: 36.8421,
      accuracy_m: 28.0,
      geo_distance_m: 680.5,
      within_geofence: false,
      is_mock_location: false,
      verification_status: 'Flagged_Review',
      notes: 'Device clock skewed >300s & outside 200m site geofence',
    },
    {
      log_id: 'aud-903',
      session_id: 'sess-op-ruiru',
      subject_id: '+254704318822',
      subject_type: 'Operator',
      device_id: 'QR-WEB-SESSION',
      asset_id: 'ASSET-MAZIWA-ATM04',
      action_type: 'METER_LOG',
      device_timestamp: hoursAgo(6),
      server_received_at: hoursAgo(6),
      clock_skew_seconds: 0.8,
      clock_skew_flagged: false,
      lat: -1.1482,
      lng: 36.9609,
      accuracy_m: 18.0,
      geo_distance_m: 19.0,
      within_geofence: true,
      is_mock_location: false,
      verification_status: 'Verified',
      notes: 'QR OTP Operator meter log verified',
    },
    {
      log_id: 'aud-904',
      session_id: 'sess-tech04',
      subject_id: 'tech-04',
      subject_type: 'Technician',
      device_id: 'DEV-A54-KEVIN',
      asset_id: 'ASSET-KIJANI-UF500',
      action_type: 'CHECK_IN',
      device_timestamp: hoursAgo(9),
      server_received_at: hoursAgo(9),
      clock_skew_seconds: 3.1,
      clock_skew_flagged: false,
      lat: -0.3031,
      lng: 36.08,
      accuracy_m: 4.0,
      geo_distance_m: 12.0,
      within_geofence: true,
      is_mock_location: true,
      verification_status: 'Flagged_Review',
      notes: 'Android mock location provider flag detected',
    },
  ]

  return {
    data_source: 'preview',
    currency: 'KES',
    time_authority: {
      server_time_utc: now.toISOString(),
      epoch_ms: now.getTime(),
      clock_skew_threshold_seconds: 300,
      max_gps_accuracy_m: 500,
    },
    job_cards: jobCards,
    billing_rates: {
      currency: 'KES',
      hourly_labor_rate: 3500,
      emergency_multiplier: 1.5,
      after_hours_multiplier: 1.25,
      labor_tiers: [
        { code: 'LAB-STD', label: 'Standard Field Technician', hourly_rate_kes: 3500, multiplier: 1.0 },
        { code: 'LAB-SENIOR', label: 'Senior RO / Dialysis Engineer', hourly_rate_kes: 5200, multiplier: 1.0 },
        { code: 'LAB-EMERG', label: 'Emergency Call-Out (1.5x)', hourly_rate_kes: 5250, multiplier: 1.5 },
        { code: 'LAB-COMM', label: 'Plant Assembly & Commissioning', hourly_rate_kes: 4500, multiplier: 1.0 },
      ],
      transport_zones: [
        { zone_ref: 'Nairobi Metro', min_kes: 1500, max_kes: 4500, default_kes: 2500 },
        { zone_ref: 'Kiambu / Ruiru / Thika', min_kes: 2500, max_kes: 6500, default_kes: 4000 },
        { zone_ref: 'Machakos / Tala / Athi', min_kes: 3500, max_kes: 9500, default_kes: 5500 },
        { zone_ref: 'Nakuru / Rift Valley', min_kes: 7500, max_kes: 18000, default_kes: 12000 },
        { zone_ref: 'Mombasa / Coast Region', min_kes: 12000, max_kes: 32000, default_kes: 18500 },
      ],
      consumable_catalog: [
        { erpnext_item_code: 'FLT-SED-20J-5U', item_name: '20" Jumbo Sediment 5µ', category: 'Cartridge', uom: 'Nos', erp_unit_price: 2800 },
        { erpnext_item_code: 'FLT-CTO-10', item_name: '10" CTO Carbon Block', category: 'Cartridge', uom: 'Nos', erp_unit_price: 1950 },
        { erpnext_item_code: 'MEM-RO-4040', item_name: 'RO Membrane 4040 Brackish', category: 'Membrane', uom: 'Nos', erp_unit_price: 38500 },
        { erpnext_item_code: 'CHEM-ANTI-20L', item_name: 'Antiscalant Chemical 20L', category: 'Chemical', uom: 'Can', erp_unit_price: 14500 },
        { erpnext_item_code: 'UV-LAMP-55W', item_name: 'UV Sterilizer Lamp 55W', category: 'Disinfection', uom: 'Nos', erp_unit_price: 7200 },
      ],
    },
    stock_invoices: {
      currency: 'KES',
      warehouses: ['Main Depot - PURV', 'Nairobi Field Van - PURV'],
      sales_invoices: salesInvoices,
      pending_invoices: salesInvoices.filter(i => i.docstatus === 0),
      stock_entries: stockEntries,
      totals: {
        sales_invoices_count: salesInvoices.length,
        pending_invoices_count: salesInvoices.filter(i => i.docstatus === 0).length,
        stock_entries_count: stockEntries.length,
        total_billed_kes: salesInvoices.reduce((acc, i) => acc + i.grand_total, 0),
      },
    },
    audit_logs: auditLogs,
    audit_summary: {
      total: auditLogs.length,
      flagged_count: auditLogs.filter(l => l.verification_status === 'Flagged_Review').length,
      clock_skew_count: auditLogs.filter(l => l.clock_skew_flagged).length,
      mock_location_count: auditLogs.filter(l => l.is_mock_location).length,
    },
    server_time_utc: now.toISOString(),
  }
}
