<script setup lang="ts">
import {
  formatGovDate,
  formatGovKes,
  isJobCardPendingApproval,
  type ErpBillingRatesPayload,
  type ErpSalesInvoiceRecord,
  type ErpStockEntryRecord,
  type ErpStockInvoicesPayload,
  type GovernanceJobCardRecord,
  type GovernanceSummaryResponse,
  type TimeAuthorityInfo,
  type TimeGeoAuditLogRecord,
} from '~/utils/governanceAuditCenter'

type GovernanceTab = 'approvals' | 'erp' | 'rates' | 'audit'
type ApprovalFilter = 'pending' | 'approved' | 'all'
type AuditFilter = 'all' | 'flagged' | 'verified' | 'clock_skew' | 'mock_gps'

// --- Core State ---
const loading = ref(false)
const approving = ref(false)
const savingBilling = ref(false)
const dataSource = ref<'live' | 'preview'>('preview')
const timeAuthority = ref<TimeAuthorityInfo>({
  server_time_utc: new Date().toISOString(),
  clock_skew_threshold_seconds: 300,
  max_gps_accuracy_m: 500,
})
const jobCards = ref<GovernanceJobCardRecord[]>([])
const billingRates = ref<ErpBillingRatesPayload>({
  currency: 'KES',
  hourly_labor_rate: 3500,
  emergency_multiplier: 1.5,
  after_hours_multiplier: 1.25,
  labor_tiers: [],
  transport_zones: [],
  consumable_catalog: [],
})
const stockInvoices = ref<ErpStockInvoicesPayload>({
  currency: 'KES',
  warehouses: ['Main Depot - PURV', 'Nairobi Field Van - PURV'],
  sales_invoices: [],
  pending_invoices: [],
  stock_entries: [],
  totals: {
    sales_invoices_count: 0,
    pending_invoices_count: 0,
    stock_entries_count: 0,
    total_billed_kes: 0,
  },
})
const auditLogs = ref<TimeGeoAuditLogRecord[]>([])
const auditSummary = ref({
  total: 0,
  flagged_count: 0,
  clock_skew_count: 0,
  mock_location_count: 0,
})

// --- Tabs & Filters ---
const activeTab = ref<GovernanceTab>('approvals')
const approvalFilter = ref<ApprovalFilter>('pending')
const jobSearch = ref('')
const erpSearch = ref('')
const catalogSearch = ref('')
const auditFilter = ref<AuditFilter>('all')
const auditSearch = ref('')

// --- Toast ---
const toastMessage = ref('')
const toastTone = ref<'info' | 'success' | 'error'>('info')
let toastTimer: ReturnType<typeof setTimeout> | null = null

function notify(message: string, tone: 'info' | 'success' | 'error' = 'info') {
  toastMessage.value = message
  toastTone.value = tone
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toastMessage.value = ''
  }, 4200)
}

// --- Modals ---
const approveTarget = ref<GovernanceJobCardRecord | null>(null)
const approveModalOpen = computed({
  get: () => approveTarget.value !== null,
  set: (val: boolean) => {
    if (!val) approveTarget.value = null
  },
})
const approveForm = reactive({
  source_warehouse: 'Main Depot - PURV',
  attach_signoff: false,
  client_name: '',
  company: '',
  position_title: 'Site Operations Manager',
})

const billingTarget = ref<GovernanceJobCardRecord | null>(null)
const billingModalOpen = computed({
  get: () => billingTarget.value !== null,
  set: (val: boolean) => {
    if (!val) billingTarget.value = null
  },
})
const billingForm = reactive({
  hourly_labor_rate: 3500,
  technician_count: 1,
  technician_multiplier: 1,
  include_break_in_billing: false,
  transport_mode: 'ZONE_FLAT' as 'ZONE_FLAT' | 'DISTANCE' | 'ACTUAL_RECEIPT',
  transport_zone_ref: '',
  zone_flat_rate: 0,
  distance_km: 0,
  rate_per_km: 85,
  actual_receipt_cost: 0,
  transport_min_amount: 0,
  transport_max_amount: 0,
  transport_billed_amount: 0,
  transport_admin_override: false,
  transport_override_reason: '',
  source_warehouse: 'Main Depot - PURV',
})

interface PayloadInspectorState {
  title: string
  subtitle: string
  docId: string
  items: Array<Record<string, any>>
  raw: Record<string, any>
}
const inspectedPayload = ref<PayloadInspectorState | null>(null)
const payloadModalOpen = computed({
  get: () => inspectedPayload.value !== null,
  set: (val: boolean) => {
    if (!val) inspectedPayload.value = null
  },
})

// --- Computed Metrics ---
const pendingJobCards = computed(() =>
  jobCards.value.filter(jc => isJobCardPendingApproval(jc)),
)

const approvedJobCards = computed(() =>
  jobCards.value.filter(jc => !isJobCardPendingApproval(jc)),
)

const pendingApprovalTotalKes = computed(() =>
  pendingJobCards.value.reduce((acc, jc) => acc + Number(jc.cost_breakdown?.grand_total || 0), 0),
)

const totalBilledInvoicesKes = computed(() => {
  if (stockInvoices.value.totals?.total_billed_kes) {
    return stockInvoices.value.totals.total_billed_kes
  }
  return stockInvoices.value.sales_invoices.reduce((acc, inv) => acc + Number(inv.grand_total || 0), 0)
})

const filteredJobCards = computed(() => {
  const q = jobSearch.value.trim().toLowerCase()
  return jobCards.value.filter((jc) => {
    const isPending = isJobCardPendingApproval(jc)
    if (approvalFilter.value === 'pending' && !isPending) return false
    if (approvalFilter.value === 'approved' && isPending) return false
    if (!q) return true
    return [
      jc.job_card_no,
      jc.client_name,
      jc.erpnext_customer_id,
      jc.site_name,
      jc.site_location,
      jc.asset_id,
      jc.assigned_technician,
      jc.status,
      jc.erpnext_sales_invoice_id,
    ]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q))
  })
})

const filteredSalesInvoices = computed(() => {
  const q = erpSearch.value.trim().toLowerCase()
  if (!q) return stockInvoices.value.sales_invoices
  return stockInvoices.value.sales_invoices.filter(inv =>
    [inv.sales_invoice_id, inv.job_card_id, inv.customer_id]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q)),
  )
})

const filteredStockEntries = computed(() => {
  const q = erpSearch.value.trim().toLowerCase()
  if (!q) return stockInvoices.value.stock_entries
  return stockInvoices.value.stock_entries.filter(ste =>
    [ste.stock_entry_id, ste.job_card_id, ste.warehouse, ste.stock_entry_type]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q)),
  )
})

const filteredCatalog = computed(() => {
  const q = catalogSearch.value.trim().toLowerCase()
  const items = billingRates.value.consumable_catalog || []
  if (!q) return items
  return items.filter(item =>
    [item.erpnext_item_code, item.item_name, item.category, item.uom]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q)),
  )
})

const filteredAuditLogs = computed(() => {
  const q = auditSearch.value.trim().toLowerCase()
  return auditLogs.value.filter((log) => {
    if (auditFilter.value === 'flagged' && log.verification_status !== 'Flagged_Review') return false
    if (auditFilter.value === 'verified' && log.verification_status !== 'Verified') return false
    if (auditFilter.value === 'clock_skew' && !log.clock_skew_flagged) return false
    if (auditFilter.value === 'mock_gps' && !log.is_mock_location) return false
    if (!q) return true
    return [
      log.subject_id,
      log.subject_type,
      log.device_id,
      log.asset_id,
      log.action_type,
      log.verification_status,
      log.notes,
    ]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q))
  })
})

const warehouseOptions = computed(() =>
  stockInvoices.value.warehouses.length
    ? stockInvoices.value.warehouses
    : ['Main Depot - PURV', 'Nairobi Field Van - PURV'],
)

// --- Data Loading ---
async function fetchGovernanceSummary(silent = false) {
  if (!silent) loading.value = true
  try {
    const res = await $fetch<GovernanceSummaryResponse>('/api/governance/summary')
    dataSource.value = res.data_source
    timeAuthority.value = res.time_authority || { server_time_utc: res.server_time_utc }
    jobCards.value = res.job_cards || []
    billingRates.value = res.billing_rates
    stockInvoices.value = res.stock_invoices
    auditLogs.value = res.audit_logs || []
    auditSummary.value = res.audit_summary || {
      total: auditLogs.value.length,
      flagged_count: auditLogs.value.filter(l => l.verification_status === 'Flagged_Review').length,
      clock_skew_count: auditLogs.value.filter(l => l.clock_skew_flagged).length,
      mock_location_count: auditLogs.value.filter(l => l.is_mock_location).length,
    }
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load governance & ERPNext summary', 'error')
  } finally {
    loading.value = false
  }
}

// --- Approval Workflow ---
function openApproveModal(jc: GovernanceJobCardRecord) {
  approveTarget.value = jc
  approveForm.source_warehouse =
    jc.billing_config?.source_warehouse || warehouseOptions.value[0] || 'Main Depot - PURV'
  approveForm.attach_signoff = !jc.client_signoff
  approveForm.client_name = jc.client_signoff?.client_name || ''
  approveForm.company = jc.client_signoff?.company || jc.client_name || ''
  approveForm.position_title = jc.client_signoff?.position_title || 'Site Operations Manager'
}

async function submitApproval() {
  if (!approveTarget.value) return
  const target = approveTarget.value
  approving.value = true
  try {
    const payload: Record<string, any> = {
      source_warehouse: approveForm.source_warehouse,
      customer_id: target.erpnext_customer_id,
      preview_grand_total: target.cost_breakdown?.grand_total || 0,
    }
    if (approveForm.attach_signoff && approveForm.client_name.trim()) {
      const signedAt = new Date().toISOString()
      payload.client_signoff = {
        client_name: approveForm.client_name.trim(),
        company: approveForm.company.trim() || target.client_name,
        position_title: approveForm.position_title.trim() || 'Client Representative',
        signed_at: signedAt,
        signature_hash: `admin-verified-${target.id}-${Date.now()}`,
      }
    }

    const res = await $fetch<Record<string, any>>(
      `/api/governance/job-cards/${encodeURIComponent(target.id)}/approve`,
      {
        method: 'POST',
        body: payload,
      },
    )

    if (res.data_source === 'preview') {
      // Optimistically update local preview state
      const updatedJc = res.job_card
      jobCards.value = jobCards.value.map(jc =>
        jc.id === target.id
          ? {
              ...jc,
              status: updatedJc?.status || 'Billed_Draft',
              erpnext_sales_invoice_id: updatedJc?.erpnext_sales_invoice_id || res.sales_invoice?.sales_invoice_id,
              erpnext_stock_entry_id: updatedJc?.erpnext_stock_entry_id || res.stock_entry?.stock_entry_id,
              client_signoff: payload.client_signoff || jc.client_signoff,
              updated_at: updatedJc?.updated_at || new Date().toISOString(),
            }
          : jc,
      )
      if (res.sales_invoice) {
        stockInvoices.value.sales_invoices = [res.sales_invoice, ...stockInvoices.value.sales_invoices]
        stockInvoices.value.pending_invoices = [res.sales_invoice, ...stockInvoices.value.pending_invoices]
        stockInvoices.value.totals.sales_invoices_count += 1
        stockInvoices.value.totals.pending_invoices_count += 1
        stockInvoices.value.totals.total_billed_kes += Number(res.sales_invoice.grand_total || 0)
      }
      if (res.stock_entry) {
        stockInvoices.value.stock_entries = [res.stock_entry, ...stockInvoices.value.stock_entries]
        stockInvoices.value.totals.stock_entries_count += 1
      }
    } else {
      await fetchGovernanceSummary(true)
    }

    const invId = res.sales_invoice?.sales_invoice_id || res.job_card?.erpnext_sales_invoice_id || 'Draft Invoice'
    const steId = res.stock_entry?.stock_entry_id || res.job_card?.erpnext_stock_entry_id || 'Stock Entry'
    notify(`Approved ${target.job_card_no} → ${invId} & ${steId} posted to ERPNext`, 'success')
    approveTarget.value = null
  } catch (err: any) {
    notify(err?.data?.message || err?.statusMessage || 'Failed to approve job card', 'error')
  } finally {
    approving.value = false
  }
}

// --- Billing Rules Modal ---
function openBillingModal(jc: GovernanceJobCardRecord) {
  billingTarget.value = jc
  const cfg = jc.billing_config || {}
  billingForm.hourly_labor_rate = Number(cfg.hourly_labor_rate ?? billingRates.value.hourly_labor_rate ?? 3500)
  billingForm.technician_count = Number(cfg.technician_count ?? 1)
  billingForm.technician_multiplier = Number(cfg.technician_multiplier ?? 1)
  billingForm.include_break_in_billing = Boolean(cfg.include_break_in_billing ?? false)

  const rawMode = String(cfg.transport_mode || 'ZONE_FLAT')
  billingForm.transport_mode =
    rawMode === 'DISTANCE' || rawMode === 'ACTUAL_RECEIPT' ? rawMode : 'ZONE_FLAT'
  billingForm.transport_zone_ref = String(cfg.transport_zone_ref || '')
  billingForm.zone_flat_rate = Number(cfg.zone_flat_rate ?? cfg.transport_billed_amount ?? 0)
  billingForm.distance_km = Number(cfg.distance_km ?? 0)
  billingForm.rate_per_km = Number(cfg.rate_per_km ?? 85)
  billingForm.actual_receipt_cost = Number(cfg.actual_receipt_cost ?? 0)
  billingForm.transport_min_amount = Number(cfg.transport_min_amount ?? 0)
  billingForm.transport_max_amount = Number(cfg.transport_max_amount ?? 0)
  billingForm.transport_billed_amount = Number(
    cfg.transport_billed_amount ?? jc.cost_breakdown?.transport_total ?? 0,
  )
  billingForm.transport_admin_override = Boolean(cfg.transport_admin_override ?? false)
  billingForm.transport_override_reason = String(cfg.transport_override_reason || '')
  billingForm.source_warehouse = String(cfg.source_warehouse || warehouseOptions.value[0] || 'Main Depot - PURV')
}

function applyTransportZonePreset(zoneRef: string) {
  const zone = billingRates.value.transport_zones.find(z => z.zone_ref === zoneRef)
  if (!zone) return
  billingForm.transport_mode = 'ZONE_FLAT'
  billingForm.transport_zone_ref = zone.zone_ref
  billingForm.transport_min_amount = zone.min_kes
  billingForm.transport_max_amount = zone.max_kes
  billingForm.zone_flat_rate = zone.default_kes
  billingForm.transport_billed_amount = zone.default_kes
}

function applyLaborTierPreset(rateKes: number) {
  billingForm.hourly_labor_rate = rateKes
}

async function saveBillingRules() {
  if (!billingTarget.value) return
  const target = billingTarget.value
  savingBilling.value = true
  try {
    const billingConfig: Record<string, any> = {
      currency: 'KES',
      hourly_labor_rate: Number(billingForm.hourly_labor_rate || 0),
      technician_count: Math.max(1, Number(billingForm.technician_count || 1)),
      technician_multiplier: Math.max(0.5, Number(billingForm.technician_multiplier || 1)),
      include_break_in_billing: billingForm.include_break_in_billing,
      transport_mode: billingForm.transport_mode,
      transport_zone_ref: billingForm.transport_zone_ref,
      zone_flat_rate: Number(billingForm.zone_flat_rate || 0),
      distance_km: Number(billingForm.distance_km || 0),
      rate_per_km: Number(billingForm.rate_per_km || 0),
      actual_receipt_cost: Number(billingForm.actual_receipt_cost || 0),
      transport_min_amount: billingForm.transport_min_amount > 0 ? Number(billingForm.transport_min_amount) : null,
      transport_max_amount: billingForm.transport_max_amount > 0 ? Number(billingForm.transport_max_amount) : null,
      transport_billed_amount:
        billingForm.transport_billed_amount > 0 ? Number(billingForm.transport_billed_amount) : null,
      transport_admin_override: billingForm.transport_admin_override,
      transport_override_reason: billingForm.transport_override_reason.trim() || null,
      source_warehouse: billingForm.source_warehouse,
    }

    const res = await $fetch<Record<string, any>>(
      `/api/governance/job-cards/${encodeURIComponent(target.id)}/billing-rules`,
      {
        method: 'PATCH',
        body: { billing_config: billingConfig },
      },
    )

    if (res.data_source === 'preview') {
      const hours = Number(target.cost_breakdown?.billable_hours ?? target.cost_breakdown?.active_hours ?? 2)
      const laborTotal =
        hours *
        billingConfig.hourly_labor_rate *
        billingConfig.technician_count *
        billingConfig.technician_multiplier
      const transportTotal =
        billingConfig.transport_billed_amount ??
        (billingConfig.transport_mode === 'DISTANCE'
          ? billingConfig.distance_km * billingConfig.rate_per_km
          : billingConfig.transport_mode === 'ACTUAL_RECEIPT'
            ? billingConfig.actual_receipt_cost
            : billingConfig.zone_flat_rate)
      const workTotal = Number(target.cost_breakdown?.work_done_billable_total ?? 0)
      const partsTotal = Number(target.cost_breakdown?.parts_billable_total ?? 0)

      jobCards.value = jobCards.value.map(jc =>
        jc.id === target.id
          ? {
              ...jc,
              billing_config: billingConfig,
              cost_breakdown: {
                ...jc.cost_breakdown,
                currency: 'KES',
                hourly_labor_rate: billingConfig.hourly_labor_rate,
                time_on_site_total: laborTotal,
                transport_total: transportTotal,
                grand_total: laborTotal + transportTotal + workTotal + partsTotal,
              },
              updated_at: new Date().toISOString(),
            }
          : jc,
      )
    } else {
      await fetchGovernanceSummary(true)
    }

    notify(`Updated KES billing rules for ${target.job_card_no}`, 'success')
    billingTarget.value = null
  } catch (err: any) {
    notify(err?.data?.message || err?.statusMessage || 'Failed to update billing rules', 'error')
  } finally {
    savingBilling.value = false
  }
}

// --- Payload Inspector ---
function inspectSalesInvoice(inv: ErpSalesInvoiceRecord) {
  inspectedPayload.value = {
    title: 'ERPNext Sales Invoice Payload',
    subtitle: `${inv.customer_id} · ${formatGovKes(inv.grand_total)} · ${inv.docstatus === 0 ? 'Draft (docstatus 0)' : 'Submitted'}`,
    docId: inv.sales_invoice_id,
    items: Array.isArray(inv.payload?.items) ? inv.payload.items : [],
    raw: inv.payload || {},
  }
}

function inspectStockEntry(ste: ErpStockEntryRecord) {
  inspectedPayload.value = {
    title: 'ERPNext Stock Entry Payload',
    subtitle: `${ste.stock_entry_type} · ${ste.warehouse}`,
    docId: ste.stock_entry_id,
    items: Array.isArray(ste.payload?.items) ? ste.payload.items : [],
    raw: ste.payload || {},
  }
}

// --- Visual Helpers ---
function statusBadgeClass(status: string): string {
  const s = (status || '').toLowerCase()
  if (s.includes('billed') || s.includes('synced') || s.includes('approved')) {
    return 'bg-emerald-50 text-emerald-700 border-emerald-200'
  }
  if (s.includes('pending')) {
    return 'bg-amber-50 text-amber-700 border-amber-200'
  }
  if (s.includes('completed')) {
    return 'bg-sky-50 text-sky-700 border-sky-200'
  }
  if (s.includes('cancel')) {
    return 'bg-rose-50 text-rose-700 border-rose-200'
  }
  return 'bg-gray-100 text-gray-700 border-gray-200'
}

function urgencyBadgeClass(urgency: string): string {
  const u = (urgency || '').toLowerCase()
  if (u === 'critical' || u === 'emergency') return 'bg-rose-50 text-rose-700 border-rose-200'
  if (u === 'high') return 'bg-orange-50 text-orange-700 border-orange-200'
  return 'bg-slate-100 text-slate-700 border-slate-200'
}

onMounted(() => {
  fetchGovernanceSummary()
})
</script>

<template>
  <div class="space-y-6">
    <!-- Toast Banner -->
    <div
      v-if="toastMessage"
      class="fixed bottom-5 right-5 z-50 flex items-center gap-2.5 rounded-xl border px-4 py-3 text-sm font-medium shadow-lg transition-all"
      :class="{
        'border-emerald-200 bg-emerald-50 text-emerald-800': toastTone === 'success',
        'border-rose-200 bg-rose-50 text-rose-800': toastTone === 'error',
        'border-slate-200 bg-white text-slate-800': toastTone === 'info',
      }"
    >
      <UIcon
        :name="
          toastTone === 'success'
            ? 'i-lucide-check-circle-2'
            : toastTone === 'error'
              ? 'i-lucide-alert-octagon'
              : 'i-lucide-info'
        "
        class="h-4 w-4 shrink-0"
      />
      <span>{{ toastMessage }}</span>
    </div>

    <!-- Header -->
    <div class="flex flex-col gap-4 lg:flex-row lg:items-start lg:justify-between">
      <div class="space-y-1.5">
        <div class="flex flex-wrap items-center gap-2.5">
          <h1 class="text-2xl font-bold tracking-tight text-gray-900">
            Approvals, ERPNext Billing &amp; Audit
          </h1>
          <span
            class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-semibold"
            :class="
              dataSource === 'live'
                ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
                : 'border-amber-200 bg-amber-50 text-amber-700'
            "
          >
            <span
              class="h-1.5 w-1.5 rounded-full"
              :class="dataSource === 'live' ? 'bg-emerald-500' : 'bg-amber-500'"
            />
            {{ dataSource === 'live' ? 'Live FastAPI' : 'KES Preview' }}
          </span>
          <span
            class="inline-flex items-center gap-1.5 rounded-full border border-slate-200 bg-slate-50 px-2.5 py-0.5 text-xs font-medium text-slate-600"
          >
            <UIcon name="i-lucide-clock-3" class="h-3.5 w-3.5 text-slate-500" />
            Server UTC: {{ formatGovDate(timeAuthority.server_time_utc) }}
            <span class="text-slate-400">·</span>
            ±{{ timeAuthority.clock_skew_threshold_seconds ?? 300 }}s skew limit
          </span>
        </div>
        <p class="text-sm text-gray-500">
          Approve completed field Job Cards into ERPNext Draft Sales Invoices (KES) and Material Issue Stock Entries, tune Purveyor billing tiers, and audit GPS/time verification logs.
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <NuxtLink
          to="/job-cards"
          class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-2 text-xs font-semibold text-gray-700 hover:bg-gray-50"
        >
          <UIcon name="i-lucide-clipboard-check" class="h-3.5 w-3.5" />
          Job Cards Console
        </NuxtLink>
        <UButton
          color="neutral"
          variant="outline"
          size="sm"
          icon="i-lucide-refresh-cw"
          :loading="loading"
          @click="fetchGovernanceSummary()"
        >
          Refresh
        </UButton>
      </div>
    </div>

    <!-- KPI Cards -->
    <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            Pending Job Approvals
          </span>
          <div class="flex h-8 w-8 items-center justify-center rounded-lg bg-amber-50 text-amber-600">
            <UIcon name="i-lucide-file-check-2" class="h-4 w-4" />
          </div>
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">{{ pendingJobCards.length }}</span>
          <span class="text-xs font-medium text-gray-500">
            of {{ jobCards.length }} job cards
          </span>
        </div>
        <p class="mt-1 text-xs font-medium text-amber-700">
          {{ formatGovKes(pendingApprovalTotalKes) }} awaiting ERPNext handoff
        </p>
      </div>

      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            ERPNext Sales Invoices
          </span>
          <div class="flex h-8 w-8 items-center justify-center rounded-lg bg-emerald-50 text-emerald-600">
            <UIcon name="i-lucide-receipt-text" class="h-4 w-4" />
          </div>
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">
            {{ stockInvoices.sales_invoices.length }}
          </span>
          <span class="text-xs font-medium text-gray-500">
            ({{ stockInvoices.pending_invoices.length }} drafts)
          </span>
        </div>
        <p class="mt-1 text-xs font-semibold text-emerald-700">
          {{ formatGovKes(totalBilledInvoicesKes) }} total billed
        </p>
      </div>

      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            Material Stock Entries
          </span>
          <div class="flex h-8 w-8 items-center justify-center rounded-lg bg-sky-50 text-sky-600">
            <UIcon name="i-lucide-boxes" class="h-4 w-4" />
          </div>
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">
            {{ stockInvoices.stock_entries.length }}
          </span>
          <span class="text-xs font-medium text-gray-500">Material Issues</span>
        </div>
        <p class="mt-1 text-xs text-gray-500">
          {{ warehouseOptions.length }} active ERPNext warehouses
        </p>
      </div>

      <div
        class="rounded-xl border p-4 shadow-xs"
        :class="
          auditSummary.flagged_count > 0
            ? 'border-rose-200 bg-rose-50/40'
            : 'border-gray-200 bg-white'
        "
      >
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            Flagged Time / Geo Logs
          </span>
          <div
            class="flex h-8 w-8 items-center justify-center rounded-lg"
            :class="
              auditSummary.flagged_count > 0
                ? 'bg-rose-100 text-rose-600'
                : 'bg-emerald-50 text-emerald-600'
            "
          >
            <UIcon name="i-lucide-shield-alert" class="h-4 w-4" />
          </div>
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span
            class="text-2xl font-bold"
            :class="auditSummary.flagged_count > 0 ? 'text-rose-700' : 'text-gray-900'"
          >
            {{ auditSummary.flagged_count }}
          </span>
          <span class="text-xs font-medium text-gray-500">
            of {{ auditSummary.total }} events
          </span>
        </div>
        <p class="mt-1 text-xs text-gray-600">
          {{ auditSummary.clock_skew_count }} clock skew · {{ auditSummary.mock_location_count }} mock GPS
        </p>
      </div>
    </div>

    <!-- Primary Tab Navigation -->
    <div class="flex flex-wrap items-center gap-2 border-b border-gray-200 pb-3">
      <button
        type="button"
        class="inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors"
        :class="
          activeTab === 'approvals'
            ? 'bg-gray-900 text-white'
            : 'bg-white text-gray-600 hover:bg-gray-100'
        "
        @click="activeTab = 'approvals'"
      >
        <UIcon name="i-lucide-clipboard-check" class="h-4 w-4" />
        Job Cards Approval Queue
        <span
          class="rounded-full px-2 py-0.5 text-xs font-bold"
          :class="
            activeTab === 'approvals'
              ? 'bg-white/20 text-white'
              : 'bg-amber-100 text-amber-800'
          "
        >
          {{ pendingJobCards.length }}
        </span>
      </button>

      <button
        type="button"
        class="inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors"
        :class="
          activeTab === 'erp'
            ? 'bg-gray-900 text-white'
            : 'bg-white text-gray-600 hover:bg-gray-100'
        "
        @click="activeTab = 'erp'"
      >
        <UIcon name="i-lucide-file-spreadsheet" class="h-4 w-4" />
        ERPNext Stock &amp; Draft Invoices
        <span
          class="rounded-full px-2 py-0.5 text-xs font-bold"
          :class="
            activeTab === 'erp'
              ? 'bg-white/20 text-white'
              : 'bg-emerald-100 text-emerald-800'
          "
        >
          {{ stockInvoices.sales_invoices.length + stockInvoices.stock_entries.length }}
        </span>
      </button>

      <button
        type="button"
        class="inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors"
        :class="
          activeTab === 'rates'
            ? 'bg-gray-900 text-white'
            : 'bg-white text-gray-600 hover:bg-gray-100'
        "
        @click="activeTab = 'rates'"
      >
        <UIcon name="i-lucide-banknote" class="h-4 w-4" />
        ERPNext KES Billing Rates
      </button>

      <button
        type="button"
        class="inline-flex items-center gap-2 rounded-lg px-3.5 py-2 text-sm font-semibold transition-colors"
        :class="
          activeTab === 'audit'
            ? 'bg-gray-900 text-white'
            : 'bg-white text-gray-600 hover:bg-gray-100'
        "
        @click="activeTab = 'audit'"
      >
        <UIcon name="i-lucide-shield-check" class="h-4 w-4" />
        Time &amp; Geo Security Audit
        <span
          v-if="auditSummary.flagged_count > 0"
          class="rounded-full px-2 py-0.5 text-xs font-bold"
          :class="
            activeTab === 'audit'
              ? 'bg-rose-500 text-white'
              : 'bg-rose-100 text-rose-700'
          "
        >
          {{ auditSummary.flagged_count }}
        </span>
      </button>
    </div>

    <!-- TAB 1: JOB CARDS APPROVAL QUEUE -->
    <div v-if="activeTab === 'approvals'" class="space-y-4">
      <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold transition-colors"
            :class="
              approvalFilter === 'pending'
                ? 'border-gray-900 bg-gray-900 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="approvalFilter = 'pending'"
          >
            Pending Approval ({{ pendingJobCards.length }})
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold transition-colors"
            :class="
              approvalFilter === 'approved'
                ? 'border-gray-900 bg-gray-900 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="approvalFilter = 'approved'"
          >
            Approved &amp; Billed ({{ approvedJobCards.length }})
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold transition-colors"
            :class="
              approvalFilter === 'all'
                ? 'border-gray-900 bg-gray-900 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="approvalFilter = 'all'"
          >
            All ({{ jobCards.length }})
          </button>
        </div>

        <UInput
          v-model="jobSearch"
          icon="i-lucide-search"
          placeholder="Search job card, client, site, asset..."
          size="sm"
          class="w-full sm:w-72"
        />
      </div>

      <div
        v-if="filteredJobCards.length === 0"
        class="rounded-xl border border-dashed border-gray-300 bg-white p-10 text-center"
      >
        <UIcon name="i-lucide-check-circle-2" class="mx-auto h-8 w-8 text-emerald-500" />
        <p class="mt-2 text-sm font-semibold text-gray-800">
          No job cards match the selected filter
        </p>
        <p class="mt-1 text-xs text-gray-500">
          Try switching between Pending Approval and Approved &amp; Billed, or clear your search.
        </p>
      </div>

      <div v-else class="space-y-4">
        <div
          v-for="jc in filteredJobCards"
          :key="jc.id"
          class="rounded-xl border border-gray-200 bg-white p-5 shadow-xs transition-shadow hover:shadow-sm"
        >
          <!-- Card Header -->
          <div class="flex flex-col gap-3 lg:flex-row lg:items-start lg:justify-between">
            <div class="space-y-1.5">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-mono text-sm font-bold text-gray-900">
                  {{ jc.job_card_no }}
                </span>
                <span
                  class="inline-flex items-center rounded-full border px-2.5 py-0.5 text-[11px] font-semibold"
                  :class="statusBadgeClass(jc.status)"
                >
                  {{ jc.status.replaceAll('_', ' ') }}
                </span>
                <span
                  class="inline-flex items-center rounded-full border px-2 py-0.5 text-[11px] font-semibold"
                  :class="urgencyBadgeClass(jc.urgency)"
                >
                  {{ jc.urgency }}
                </span>
                <span class="text-xs text-gray-400">·</span>
                <span class="text-xs font-medium text-gray-600">{{ jc.job_type }}</span>
              </div>

              <div class="flex flex-wrap items-center gap-x-3 gap-y-1 text-sm">
                <span class="font-semibold text-gray-900">{{ jc.client_name }}</span>
                <span class="text-xs text-gray-500">
                  {{ jc.site_name || jc.site_location }}
                  <template v-if="jc.site_name && jc.site_location">
                    ({{ jc.site_location }})
                  </template>
                </span>
                <span class="font-mono text-xs text-gray-400">
                  {{ jc.erpnext_customer_id }}
                </span>
              </div>

              <div class="flex flex-wrap items-center gap-3 text-xs text-gray-500">
                <span class="inline-flex items-center gap-1">
                  <UIcon name="i-lucide-wrench" class="h-3.5 w-3.5 text-gray-400" />
                  {{ jc.system_type }}
                </span>
                <span class="inline-flex items-center gap-1">
                  <UIcon name="i-lucide-user-check" class="h-3.5 w-3.5 text-gray-400" />
                  Tech: {{ (jc.assigned_technicians?.length ? jc.assigned_technicians.join(', ') : jc.assigned_technician) }}
                </span>
                <span class="inline-flex items-center gap-1">
                  <UIcon name="i-lucide-clock" class="h-3.5 w-3.5 text-gray-400" />
                  Updated {{ formatGovDate(jc.updated_at) }}
                </span>
                <NuxtLink
                  v-if="jc.asset_id"
                  :to="`/operations?channel=${encodeURIComponent(jc.channel_id || `asset-${jc.asset_id}`)}`"
                  class="inline-flex items-center gap-1 font-medium text-sky-700 hover:underline"
                >
                  <UIcon name="i-lucide-hash" class="h-3.5 w-3.5" />
                  {{ jc.asset_id }}
                </NuxtLink>
                <NuxtLink
                  v-if="jc.asset_id"
                  :to="`/analytics?asset=${encodeURIComponent(jc.asset_id)}`"
                  class="inline-flex items-center gap-1 font-medium text-indigo-700 hover:underline"
                >
                  <UIcon name="i-lucide-activity" class="h-3.5 w-3.5" />
                  Asset Telemetry
                </NuxtLink>
              </div>
            </div>

            <!-- Action Controls -->
            <div class="flex flex-wrap items-center gap-2">
              <UButton
                size="xs"
                color="neutral"
                variant="outline"
                icon="i-lucide-sliders-horizontal"
                @click="openBillingModal(jc)"
              >
                Edit KES Billing
              </UButton>
              <UButton
                v-if="isJobCardPendingApproval(jc)"
                size="xs"
                color="primary"
                icon="i-lucide-badge-check"
                @click="openApproveModal(jc)"
              >
                Approve &amp; Post to ERPNext
              </UButton>
              <span
                v-else
                class="inline-flex items-center gap-1.5 rounded-lg border border-emerald-200 bg-emerald-50 px-3 py-1.5 text-xs font-semibold text-emerald-700"
              >
                <UIcon name="i-lucide-check-circle-2" class="h-3.5 w-3.5" />
                Posted to ERPNext
              </span>
            </div>
          </div>

          <!-- KES Cost Breakdown Grid -->
          <div class="mt-4 grid grid-cols-2 gap-2.5 rounded-lg border border-gray-100 bg-gray-50/80 p-3 sm:grid-cols-5">
            <div>
              <p class="text-[11px] font-medium text-gray-500">Field Labor</p>
              <p class="mt-0.5 text-sm font-bold text-gray-900">
                {{ formatGovKes(jc.cost_breakdown?.time_on_site_total) }}
              </p>
              <p class="text-[11px] text-gray-500">
                {{ Number(jc.cost_breakdown?.billable_hours ?? jc.cost_breakdown?.active_hours ?? 0).toFixed(1) }} hrs @
                {{ formatGovKes(jc.cost_breakdown?.hourly_labor_rate ?? jc.billing_config?.hourly_labor_rate ?? 3500) }}
              </p>
            </div>
            <div>
              <p class="text-[11px] font-medium text-gray-500">Transport</p>
              <p class="mt-0.5 text-sm font-bold text-gray-900">
                {{ formatGovKes(jc.cost_breakdown?.transport_total) }}
              </p>
              <p class="truncate text-[11px] text-gray-500">
                {{ jc.billing_config?.transport_zone_ref || jc.billing_config?.transport_mode || 'Zone Flat' }}
              </p>
            </div>
            <div>
              <p class="text-[11px] font-medium text-gray-500">Work Done</p>
              <p class="mt-0.5 text-sm font-bold text-gray-900">
                {{ formatGovKes(jc.cost_breakdown?.work_done_billable_total) }}
              </p>
              <p class="text-[11px] text-gray-500">
                {{ jc.work_done_items?.length || 0 }} tasks logged
              </p>
            </div>
            <div>
              <p class="text-[11px] font-medium text-gray-500">Parts &amp; Media</p>
              <p class="mt-0.5 text-sm font-bold text-gray-900">
                {{ formatGovKes(jc.cost_breakdown?.parts_billable_total) }}
              </p>
              <p class="text-[11px] text-gray-500">
                {{ jc.parts_used?.length || 0 }} ERP items
              </p>
            </div>
            <div class="col-span-2 rounded-md bg-white px-3 py-1.5 ring-1 ring-gray-200 sm:col-span-1">
              <p class="text-[11px] font-semibold uppercase tracking-wide text-gray-500">
                Grand Total
              </p>
              <p class="mt-0.5 text-base font-extrabold text-gray-900">
                {{ formatGovKes(jc.cost_breakdown?.grand_total) }}
              </p>
            </div>
          </div>

          <!-- Sign-off & ERPNext Document Footer -->
          <div class="mt-3 flex flex-wrap items-center justify-between gap-2 text-xs">
            <div class="flex flex-wrap items-center gap-3">
              <span
                v-if="jc.client_signoff"
                class="inline-flex items-center gap-1.5 text-emerald-700"
              >
                <UIcon name="i-lucide-pen-tool" class="h-3.5 w-3.5" />
                Signed by <strong>{{ jc.client_signoff.client_name }}</strong>
                <span v-if="jc.client_signoff.company">({{ jc.client_signoff.company }})</span>
                · {{ formatGovDate(jc.client_signoff.signed_at) }}
              </span>
              <span
                v-else
                class="inline-flex items-center gap-1.5 text-amber-700"
              >
                <UIcon name="i-lucide-alert-circle" class="h-3.5 w-3.5" />
                No client digital sign-off captured yet (Admin can verify during approval)
              </span>
            </div>

            <div
              v-if="jc.erpnext_sales_invoice_id || jc.erpnext_stock_entry_id"
              class="flex flex-wrap items-center gap-2"
            >
              <span
                v-if="jc.erpnext_sales_invoice_id"
                class="inline-flex items-center gap-1 rounded-md border border-emerald-200 bg-emerald-50 px-2 py-0.5 font-mono text-[11px] font-semibold text-emerald-800"
              >
                <UIcon name="i-lucide-receipt" class="h-3 w-3" />
                {{ jc.erpnext_sales_invoice_id }}
              </span>
              <span
                v-if="jc.erpnext_stock_entry_id"
                class="inline-flex items-center gap-1 rounded-md border border-sky-200 bg-sky-50 px-2 py-0.5 font-mono text-[11px] font-semibold text-sky-800"
              >
                <UIcon name="i-lucide-package-minus" class="h-3 w-3" />
                {{ jc.erpnext_stock_entry_id }}
              </span>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- TAB 2: ERPNEXT STOCK & DRAFT INVOICES -->
    <div v-else-if="activeTab === 'erp'" class="space-y-6">
      <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div class="flex flex-wrap items-center gap-2 text-xs text-gray-600">
          <span class="font-semibold text-gray-800">Active Warehouses:</span>
          <span
            v-for="wh in warehouseOptions"
            :key="wh"
            class="rounded-full border border-gray-200 bg-white px-2.5 py-0.5 font-medium text-gray-700"
          >
            {{ wh }}
          </span>
        </div>

        <UInput
          v-model="erpSearch"
          icon="i-lucide-search"
          placeholder="Filter SINV, MAT-STE, customer, warehouse..."
          size="sm"
          class="w-full sm:w-72"
        />
      </div>

      <!-- Draft & Synced Sales Invoices -->
      <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
        <div class="flex items-center justify-between border-b border-gray-100 px-5 py-3.5">
          <div>
            <h2 class="text-sm font-bold text-gray-900">
              ERPNext Sales Invoices (KES)
            </h2>
            <p class="text-xs text-gray-500">
              Generated automatically when field Job Cards are approved
            </p>
          </div>
          <span class="text-xs font-bold text-emerald-700">
            Total: {{ formatGovKes(totalBilledInvoicesKes) }}
          </span>
        </div>

        <div v-if="filteredSalesInvoices.length === 0" class="p-8 text-center text-xs text-gray-500">
          No ERPNext Sales Invoices recorded yet. Approve a pending Job Card to generate one.
        </div>

        <div v-else class="overflow-x-auto">
          <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
            <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase tracking-wide text-gray-500">
              <tr>
                <th class="px-4 py-3">Invoice ID</th>
                <th class="px-4 py-3">Job Card</th>
                <th class="px-4 py-3">Customer</th>
                <th class="px-4 py-3">Doc Status</th>
                <th class="px-4 py-3 text-right">Grand Total (KES)</th>
                <th class="px-4 py-3">Created</th>
                <th class="px-4 py-3 text-right">Payload</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-gray-100">
              <tr
                v-for="inv in filteredSalesInvoices"
                :key="inv.sales_invoice_id"
                class="hover:bg-gray-50/60"
              >
                <td class="whitespace-nowrap px-4 py-3 font-mono font-bold text-gray-900">
                  {{ inv.sales_invoice_id }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 font-mono text-gray-600">
                  {{ inv.job_card_id }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 font-medium text-gray-800">
                  {{ inv.customer_id }}
                </td>
                <td class="whitespace-nowrap px-4 py-3">
                  <div class="flex items-center gap-1.5">
                    <span
                      class="rounded-full border px-2 py-0.5 text-[11px] font-semibold"
                      :class="
                        inv.docstatus === 0
                          ? 'border-amber-200 bg-amber-50 text-amber-700'
                          : 'border-emerald-200 bg-emerald-50 text-emerald-700'
                      "
                    >
                      {{ inv.docstatus === 0 ? 'Draft (0)' : `Submitted (${inv.docstatus})` }}
                    </span>
                    <span
                      v-if="inv.synced_to_erpnext"
                      class="rounded-full bg-emerald-50 px-2 py-0.5 text-[10px] font-semibold text-emerald-700"
                    >
                      Synced
                    </span>
                  </div>
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-right font-bold text-gray-900">
                  {{ formatGovKes(inv.grand_total) }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-gray-500">
                  {{ formatGovDate(inv.server_created_at) }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-right">
                  <UButton
                    size="xs"
                    color="neutral"
                    variant="ghost"
                    icon="i-lucide-eye"
                    @click="inspectSalesInvoice(inv)"
                  >
                    Inspect
                  </UButton>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Material Issue Stock Entries -->
      <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
        <div class="border-b border-gray-100 px-5 py-3.5">
          <h2 class="text-sm font-bold text-gray-900">
            ERPNext Material Issue Stock Entries
          </h2>
          <p class="text-xs text-gray-500">
            Spare parts, RO membranes, cartridges, and chemicals deducted from warehouse inventory
          </p>
        </div>

        <div v-if="filteredStockEntries.length === 0" class="p-8 text-center text-xs text-gray-500">
          No Material Issue stock entries recorded yet.
        </div>

        <div v-else class="overflow-x-auto">
          <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
            <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase tracking-wide text-gray-500">
              <tr>
                <th class="px-4 py-3">Stock Entry ID</th>
                <th class="px-4 py-3">Job Card</th>
                <th class="px-4 py-3">Entry Type</th>
                <th class="px-4 py-3">Source Warehouse</th>
                <th class="px-4 py-3">Sync</th>
                <th class="px-4 py-3">Created</th>
                <th class="px-4 py-3 text-right">Payload</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-gray-100">
              <tr
                v-for="ste in filteredStockEntries"
                :key="ste.stock_entry_id"
                class="hover:bg-gray-50/60"
              >
                <td class="whitespace-nowrap px-4 py-3 font-mono font-bold text-gray-900">
                  {{ ste.stock_entry_id }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 font-mono text-gray-600">
                  {{ ste.job_card_id }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 font-medium text-gray-800">
                  {{ ste.stock_entry_type }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-gray-700">
                  {{ ste.warehouse }}
                </td>
                <td class="whitespace-nowrap px-4 py-3">
                  <span
                    class="rounded-full border px-2 py-0.5 text-[11px] font-semibold"
                    :class="
                      ste.synced_to_erpnext
                        ? 'border-emerald-200 bg-emerald-50 text-emerald-700'
                        : 'border-amber-200 bg-amber-50 text-amber-700'
                    "
                  >
                    {{ ste.synced_to_erpnext ? 'Synced' : 'Queued' }}
                  </span>
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-gray-500">
                  {{ formatGovDate(ste.server_created_at) }}
                </td>
                <td class="whitespace-nowrap px-4 py-3 text-right">
                  <UButton
                    size="xs"
                    color="neutral"
                    variant="ghost"
                    icon="i-lucide-eye"
                    @click="inspectStockEntry(ste)"
                  >
                    Inspect
                  </UButton>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- TAB 3: ERPNEXT KES BILLING RATES -->
    <div v-else-if="activeTab === 'rates'" class="space-y-6">
      <!-- Rate Policy Strip -->
      <div class="grid grid-cols-1 gap-4 sm:grid-cols-3">
        <div class="rounded-xl border border-gray-200 bg-white p-4">
          <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            Default Field Labor Rate
          </p>
          <p class="mt-1 text-2xl font-bold text-gray-900">
            {{ formatGovKes(billingRates.hourly_labor_rate) }}
            <span class="text-xs font-medium text-gray-500">/ hour</span>
          </p>
        </div>
        <div class="rounded-xl border border-gray-200 bg-white p-4">
          <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            Emergency Call-Out Multiplier
          </p>
          <p class="mt-1 text-2xl font-bold text-rose-700">
            {{ billingRates.emergency_multiplier }}x
            <span class="text-xs font-medium text-gray-500">
              ({{ formatGovKes(billingRates.hourly_labor_rate * billingRates.emergency_multiplier) }}/hr)
            </span>
          </p>
        </div>
        <div class="rounded-xl border border-gray-200 bg-white p-4">
          <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">
            After-Hours / Weekend Multiplier
          </p>
          <p class="mt-1 text-2xl font-bold text-indigo-700">
            {{ billingRates.after_hours_multiplier ?? 1.25 }}x
            <span class="text-xs font-medium text-gray-500">
              ({{ formatGovKes(billingRates.hourly_labor_rate * (billingRates.after_hours_multiplier ?? 1.25)) }}/hr)
            </span>
          </p>
        </div>
      </div>

      <!-- Labor Tiers & Transport Zones Side-by-Side -->
      <div class="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
          <div class="border-b border-gray-100 px-5 py-3.5">
            <h2 class="text-sm font-bold text-gray-900">Purveyor Labor Rate Tiers (KES/hr)</h2>
            <p class="text-xs text-gray-500">Standard ERPNext service item labor rates</p>
          </div>
          <div class="overflow-x-auto">
            <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
              <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase text-gray-500">
                <tr>
                  <th class="px-4 py-2.5">Code</th>
                  <th class="px-4 py-2.5">Tier</th>
                  <th class="px-4 py-2.5 text-center">Multiplier</th>
                  <th class="px-4 py-2.5 text-right">Hourly Rate</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-gray-100">
                <tr v-for="tier in billingRates.labor_tiers" :key="tier.code" class="hover:bg-gray-50/60">
                  <td class="whitespace-nowrap px-4 py-3 font-mono font-bold text-gray-900">
                    {{ tier.code }}
                  </td>
                  <td class="px-4 py-3 font-medium text-gray-800">{{ tier.label }}</td>
                  <td class="px-4 py-3 text-center text-gray-600">{{ tier.multiplier }}x</td>
                  <td class="whitespace-nowrap px-4 py-3 text-right font-bold text-gray-900">
                    {{ formatGovKes(tier.hourly_rate_kes) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
          <div class="border-b border-gray-100 px-5 py-3.5">
            <h2 class="text-sm font-bold text-gray-900">Kenya Transport Zones (KES)</h2>
            <p class="text-xs text-gray-500">Approved min / default / max flat-rate transport guardrails</p>
          </div>
          <div class="overflow-x-auto">
            <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
              <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase text-gray-500">
                <tr>
                  <th class="px-4 py-2.5">Region / Zone</th>
                  <th class="px-4 py-2.5 text-right">Min</th>
                  <th class="px-4 py-2.5 text-right">Default</th>
                  <th class="px-4 py-2.5 text-right">Max</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-gray-100">
                <tr
                  v-for="zone in billingRates.transport_zones"
                  :key="zone.zone_ref"
                  class="hover:bg-gray-50/60"
                >
                  <td class="px-4 py-3 font-semibold text-gray-900">{{ zone.zone_ref }}</td>
                  <td class="whitespace-nowrap px-4 py-3 text-right text-gray-500">
                    {{ formatGovKes(zone.min_kes) }}
                  </td>
                  <td class="whitespace-nowrap px-4 py-3 text-right font-bold text-emerald-700">
                    {{ formatGovKes(zone.default_kes) }}
                  </td>
                  <td class="whitespace-nowrap px-4 py-3 text-right text-gray-600">
                    {{ formatGovKes(zone.max_kes) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>

      <!-- Consumable Catalog -->
      <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
        <div class="flex flex-col gap-3 border-b border-gray-100 px-5 py-3.5 sm:flex-row sm:items-center sm:justify-between">
          <div>
            <h2 class="text-sm font-bold text-gray-900">
              ERPNext Consumables &amp; Filter Media Rate Catalog (KES)
            </h2>
            <p class="text-xs text-gray-500">
              Synced item codes and standard KES selling prices used in Job Card parts billing
            </p>
          </div>
          <UInput
            v-model="catalogSearch"
            icon="i-lucide-search"
            placeholder="Search item code or name..."
            size="sm"
            class="w-full sm:w-64"
          />
        </div>

        <div class="overflow-x-auto">
          <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
            <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase text-gray-500">
              <tr>
                <th class="px-4 py-2.5">ERPNext Item Code</th>
                <th class="px-4 py-2.5">Item Name</th>
                <th class="px-4 py-2.5">Category</th>
                <th class="px-4 py-2.5">UOM</th>
                <th class="px-4 py-2.5 text-right">Unit Price (KES)</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-gray-100">
              <tr
                v-for="item in filteredCatalog"
                :key="item.erpnext_item_code"
                class="hover:bg-gray-50/60"
              >
                <td class="whitespace-nowrap px-4 py-3 font-mono font-bold text-gray-900">
                  {{ item.erpnext_item_code }}
                </td>
                <td class="px-4 py-3 font-medium text-gray-800">{{ item.item_name }}</td>
                <td class="px-4 py-3 text-gray-500">{{ item.category || 'Spare / Media' }}</td>
                <td class="px-4 py-3 text-gray-500">{{ item.uom || 'Nos' }}</td>
                <td class="whitespace-nowrap px-4 py-3 text-right font-bold text-gray-900">
                  {{ formatGovKes(item.erp_unit_price ?? item.unit_rate ?? 0) }}
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- TAB 4: TIME & GEO SECURITY AUDIT -->
    <div v-else class="space-y-4">
      <div class="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold"
            :class="
              auditFilter === 'all'
                ? 'border-gray-900 bg-gray-900 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="auditFilter = 'all'"
          >
            All ({{ auditLogs.length }})
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold"
            :class="
              auditFilter === 'flagged'
                ? 'border-rose-600 bg-rose-600 text-white'
                : 'border-rose-200 bg-rose-50 text-rose-700 hover:bg-rose-100'
            "
            @click="auditFilter = 'flagged'"
          >
            Flagged Review ({{ auditSummary.flagged_count }})
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold"
            :class="
              auditFilter === 'verified'
                ? 'border-emerald-600 bg-emerald-600 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="auditFilter = 'verified'"
          >
            Verified
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold"
            :class="
              auditFilter === 'clock_skew'
                ? 'border-amber-600 bg-amber-600 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="auditFilter = 'clock_skew'"
          >
            Clock Skew ({{ auditSummary.clock_skew_count }})
          </button>
          <button
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold"
            :class="
              auditFilter === 'mock_gps'
                ? 'border-rose-700 bg-rose-700 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="auditFilter = 'mock_gps'"
          >
            Mock GPS ({{ auditSummary.mock_location_count }})
          </button>
        </div>

        <UInput
          v-model="auditSearch"
          icon="i-lucide-search"
          placeholder="Search subject, device, asset, action..."
          size="sm"
          class="w-full lg:w-72"
        />
      </div>

      <div class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
        <div v-if="filteredAuditLogs.length === 0" class="p-10 text-center text-xs text-gray-500">
          No Time &amp; Geo audit records match the current filter.
        </div>

        <div v-else class="overflow-x-auto">
          <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
            <thead class="bg-gray-50/70 text-[11px] font-semibold uppercase tracking-wide text-gray-500">
              <tr>
                <th class="px-4 py-3">Server / Device Time</th>
                <th class="px-4 py-3">Subject &amp; Device</th>
                <th class="px-4 py-3">Action &amp; Asset</th>
                <th class="px-4 py-3">Clock Skew</th>
                <th class="px-4 py-3">GPS &amp; Geofence</th>
                <th class="px-4 py-3">Verification</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-gray-100">
              <tr
                v-for="log in filteredAuditLogs"
                :key="log.log_id"
                :class="log.verification_status === 'Flagged_Review' ? 'bg-rose-50/35' : 'hover:bg-gray-50/60'"
              >
                <td class="whitespace-nowrap px-4 py-3">
                  <div class="font-semibold text-gray-900">
                    {{ formatGovDate(log.server_received_at) }}
                  </div>
                  <div class="text-[11px] text-gray-400">
                    Device: {{ formatGovDate(log.device_timestamp) }}
                  </div>
                </td>

                <td class="px-4 py-3">
                  <div class="font-semibold text-gray-900">{{ log.subject_id }}</div>
                  <div class="text-[11px] text-gray-500">
                    {{ log.subject_type }}
                    <template v-if="log.device_id"> · {{ log.device_id }}</template>
                  </div>
                </td>

                <td class="px-4 py-3">
                  <div class="font-mono font-semibold text-gray-800">{{ log.action_type }}</div>
                  <div v-if="log.asset_id" class="text-[11px] text-sky-700">
                    {{ log.asset_id }}
                  </div>
                </td>

                <td class="whitespace-nowrap px-4 py-3">
                  <span
                    class="inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-mono text-[11px] font-semibold"
                    :class="
                      log.clock_skew_flagged
                        ? 'border-amber-300 bg-amber-50 text-amber-800'
                        : 'border-gray-200 bg-gray-50 text-gray-700'
                    "
                  >
                    {{ log.clock_skew_seconds !== null ? `${Number(log.clock_skew_seconds).toFixed(1)}s` : '—' }}
                  </span>
                </td>

                <td class="px-4 py-3">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span
                      v-if="log.geo_distance_m !== null"
                      class="rounded-full border px-2 py-0.5 text-[11px] font-semibold"
                      :class="
                        log.within_geofence === false
                          ? 'border-rose-200 bg-rose-50 text-rose-700'
                          : 'border-emerald-200 bg-emerald-50 text-emerald-700'
                      "
                    >
                      {{ Math.round(log.geo_distance_m) }}m
                      {{ log.within_geofence === false ? 'Outside' : 'In Geofence' }}
                    </span>
                    <span
                      v-if="log.is_mock_location"
                      class="rounded-full border border-rose-300 bg-rose-100 px-2 py-0.5 text-[11px] font-bold text-rose-800"
                    >
                      MOCK GPS
                    </span>
                  </div>
                  <div v-if="log.accuracy_m !== null" class="mt-0.5 text-[11px] text-gray-400">
                    Accuracy ±{{ Math.round(log.accuracy_m) }}m
                    <template v-if="log.lat !== null && log.lng !== null">
                      · {{ log.lat.toFixed(4) }}, {{ log.lng.toFixed(4) }}
                    </template>
                  </div>
                </td>

                <td class="px-4 py-3">
                  <span
                    class="inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[11px] font-semibold"
                    :class="
                      log.verification_status === 'Flagged_Review'
                        ? 'border-rose-200 bg-rose-50 text-rose-700'
                        : 'border-emerald-200 bg-emerald-50 text-emerald-700'
                    "
                  >
                    {{ log.verification_status.replaceAll('_', ' ') }}
                  </span>
                  <p v-if="log.notes" class="mt-1 max-w-xs text-[11px] text-gray-500">
                    {{ log.notes }}
                  </p>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- MODAL 1: APPROVE JOB CARD & POST TO ERPNEXT -->
    <UModal v-model:open="approveModalOpen" title="Approve Job Card & Post to ERPNext">
      <template #body>
        <div v-if="approveTarget" class="space-y-4">
          <div class="rounded-lg border border-gray-200 bg-gray-50 p-3.5 text-xs">
            <div class="flex items-center justify-between">
              <span class="font-mono font-bold text-gray-900">{{ approveTarget.job_card_no }}</span>
              <span class="text-sm font-extrabold text-emerald-700">
                {{ formatGovKes(approveTarget.cost_breakdown?.grand_total) }}
              </span>
            </div>
            <p class="mt-1 font-medium text-gray-700">
              {{ approveTarget.client_name }} · {{ approveTarget.site_name || approveTarget.site_location }}
            </p>
            <p class="mt-0.5 text-gray-500">
              Customer: {{ approveTarget.erpnext_customer_id }} ·
              {{ approveTarget.parts_used?.length || 0 }} parts ·
              {{ approveTarget.work_done_items?.length || 0 }} billable tasks
            </p>
          </div>

          <div class="space-y-1.5">
            <label class="text-xs font-semibold text-gray-700">
              ERPNext Source Warehouse (for Material Issue)
            </label>
            <select
              v-model="approveForm.source_warehouse"
              class="w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-sm text-gray-900 focus:border-gray-900 focus:outline-none"
            >
              <option v-for="wh in warehouseOptions" :key="wh" :value="wh">
                {{ wh }}
              </option>
            </select>
          </div>

          <div class="rounded-lg border border-gray-200 p-3.5">
            <label class="flex items-center gap-2 text-xs font-semibold text-gray-800">
              <input v-model="approveForm.attach_signoff" type="checkbox" class="rounded border-gray-300">
              Attach / Override Client Sign-Off Confirmation
            </label>

            <div v-if="approveForm.attach_signoff" class="mt-3 grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div class="space-y-1">
                <label class="text-[11px] font-medium text-gray-600">Client Signatory Name</label>
                <UInput v-model="approveForm.client_name" placeholder="e.g. Peter Mutua" size="sm" />
              </div>
              <div class="space-y-1">
                <label class="text-[11px] font-medium text-gray-600">Company</label>
                <UInput v-model="approveForm.company" placeholder="Client Company" size="sm" />
              </div>
              <div class="space-y-1 sm:col-span-2">
                <label class="text-[11px] font-medium text-gray-600">Title / Role</label>
                <UInput v-model="approveForm.position_title" placeholder="Site Operations Manager" size="sm" />
              </div>
            </div>
          </div>

          <div class="flex items-center justify-end gap-2 pt-2">
            <UButton color="neutral" variant="outline" size="sm" @click="approveTarget = null">
              Cancel
            </UButton>
            <UButton
              color="primary"
              size="sm"
              icon="i-lucide-send"
              :loading="approving"
              @click="submitApproval"
            >
              Approve &amp; Create ERPNext Drafts
            </UButton>
          </div>
        </div>
      </template>
    </UModal>

    <!-- MODAL 2: EDIT KES BILLING RULES -->
    <UModal v-model:open="billingModalOpen" title="Edit Job Card KES Billing Rules">
      <template #body>
        <div v-if="billingTarget" class="space-y-4">
          <div class="flex items-center justify-between rounded-lg border border-gray-200 bg-gray-50 px-3.5 py-2.5 text-xs">
            <span class="font-mono font-bold text-gray-900">{{ billingTarget.job_card_no }}</span>
            <span class="font-semibold text-gray-700">{{ billingTarget.client_name }}</span>
          </div>

          <!-- Quick Labor Tier Presets -->
          <div v-if="billingRates.labor_tiers.length" class="space-y-1.5">
            <label class="text-[11px] font-semibold uppercase tracking-wide text-gray-500">
              Quick Labor Rate Presets (KES/hr)
            </label>
            <div class="flex flex-wrap gap-1.5">
              <button
                v-for="tier in billingRates.labor_tiers"
                :key="tier.code"
                type="button"
                class="rounded-md border px-2.5 py-1 text-[11px] font-semibold transition-colors"
                :class="
                  billingForm.hourly_labor_rate === tier.hourly_rate_kes
                    ? 'border-gray-900 bg-gray-900 text-white'
                    : 'border-gray-200 bg-white text-gray-700 hover:bg-gray-50'
                "
                @click="applyLaborTierPreset(tier.hourly_rate_kes)"
              >
                {{ tier.code }} · {{ formatGovKes(tier.hourly_rate_kes) }}
              </button>
            </div>
          </div>

          <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Hourly Rate (KES)</label>
              <UInput v-model.number="billingForm.hourly_labor_rate" type="number" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Technicians</label>
              <UInput v-model.number="billingForm.technician_count" type="number" min="1" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Multiplier</label>
              <UInput v-model.number="billingForm.technician_multiplier" type="number" step="0.25" size="sm" />
            </div>
          </div>

          <!-- Transport Mode & Kenya Zone Presets -->
          <div class="space-y-3 rounded-lg border border-gray-200 p-3.5">
            <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Transport Billing Mode</label>
                <select
                  v-model="billingForm.transport_mode"
                  class="w-full rounded-lg border border-gray-300 bg-white px-2.5 py-1.5 text-sm text-gray-900"
                >
                  <option value="ZONE_FLAT">Zone Flat Rate (KES)</option>
                  <option value="DISTANCE">Distance (km × rate)</option>
                  <option value="ACTUAL_RECEIPT">Actual Receipt (KES)</option>
                </select>
              </div>
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Kenya Zone Preset</label>
                <select
                  :value="billingForm.transport_zone_ref"
                  class="w-full rounded-lg border border-gray-300 bg-white px-2.5 py-1.5 text-sm text-gray-900"
                  @change="applyTransportZonePreset(($event.target as HTMLSelectElement).value)"
                >
                  <option value="">Custom Zone</option>
                  <option
                    v-for="z in billingRates.transport_zones"
                    :key="z.zone_ref"
                    :value="z.zone_ref"
                  >
                    {{ z.zone_ref }} ({{ formatGovKes(z.default_kes) }})
                  </option>
                </select>
              </div>
            </div>

            <div v-if="billingForm.transport_mode === 'ZONE_FLAT'" class="grid grid-cols-2 gap-3">
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Zone Flat Rate (KES)</label>
                <UInput v-model.number="billingForm.zone_flat_rate" type="number" size="sm" />
              </div>
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Billed Transport (KES)</label>
                <UInput v-model.number="billingForm.transport_billed_amount" type="number" size="sm" />
              </div>
            </div>

            <div v-else-if="billingForm.transport_mode === 'DISTANCE'" class="grid grid-cols-2 gap-3">
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Distance (km)</label>
                <UInput v-model.number="billingForm.distance_km" type="number" size="sm" />
              </div>
              <div class="space-y-1">
                <label class="text-xs font-semibold text-gray-700">Rate per km (KES)</label>
                <UInput v-model.number="billingForm.rate_per_km" type="number" size="sm" />
              </div>
            </div>

            <div v-else class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Actual Receipt Cost (KES)</label>
              <UInput v-model.number="billingForm.actual_receipt_cost" type="number" size="sm" />
            </div>

            <div class="space-y-2 pt-1">
              <label class="flex items-center gap-2 text-xs font-medium text-gray-700">
                <input v-model="billingForm.transport_admin_override" type="checkbox" class="rounded border-gray-300">
                Admin override outside zone min/max guardrails
              </label>
              <UInput
                v-if="billingForm.transport_admin_override"
                v-model="billingForm.transport_override_reason"
                placeholder="Reason for admin transport override (e.g. shared route / emergency night dispatch)"
                size="sm"
              />
            </div>
          </div>

          <div class="flex items-center justify-end gap-2 pt-1">
            <UButton color="neutral" variant="outline" size="sm" @click="billingTarget = null">
              Cancel
            </UButton>
            <UButton
              color="primary"
              size="sm"
              icon="i-lucide-save"
              :loading="savingBilling"
              @click="saveBillingRules"
            >
              Save KES Billing Rules
            </UButton>
          </div>
        </div>
      </template>
    </UModal>

    <!-- MODAL 3: ERPNEXT DOCUMENT PAYLOAD INSPECTOR -->
    <UModal
      v-model:open="payloadModalOpen"
      :title="inspectedPayload?.title || 'ERPNext Document Payload'"
    >
      <template #body>
        <div v-if="inspectedPayload" class="space-y-4">
          <div class="rounded-lg border border-gray-200 bg-gray-50 p-3 text-xs">
            <p class="font-mono font-bold text-gray-900">{{ inspectedPayload.docId }}</p>
            <p class="mt-0.5 text-gray-600">{{ inspectedPayload.subtitle }}</p>
          </div>

          <div v-if="inspectedPayload.items.length" class="overflow-hidden rounded-lg border border-gray-200">
            <table class="min-w-full divide-y divide-gray-100 text-left text-xs">
              <thead class="bg-gray-50 text-[11px] font-semibold uppercase text-gray-500">
                <tr>
                  <th class="px-3 py-2">Item Code</th>
                  <th class="px-3 py-2">Description</th>
                  <th class="px-3 py-2 text-right">Qty</th>
                  <th class="px-3 py-2 text-right">Rate / Amt (KES)</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-gray-100">
                <tr v-for="(item, idx) in inspectedPayload.items" :key="idx">
                  <td class="whitespace-nowrap px-3 py-2 font-mono font-semibold text-gray-900">
                    {{ item.item_code || item.erpnext_item_code || '—' }}
                  </td>
                  <td class="px-3 py-2 text-gray-700">
                    {{ item.item_name || item.description || '—' }}
                  </td>
                  <td class="whitespace-nowrap px-3 py-2 text-right text-gray-700">
                    {{ item.qty ?? 1 }} {{ item.uom || '' }}
                  </td>
                  <td class="whitespace-nowrap px-3 py-2 text-right font-semibold text-gray-900">
                    {{
                      item.amount !== undefined
                        ? formatGovKes(item.amount)
                        : item.rate !== undefined
                          ? formatGovKes(item.rate)
                          : '—'
                    }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="space-y-1">
            <p class="text-[11px] font-semibold uppercase tracking-wide text-gray-500">
              Raw ERPNext JSON Payload
            </p>
            <pre class="max-h-60 overflow-auto rounded-lg bg-slate-900 p-3 text-[11px] text-slate-100">{{ JSON.stringify(inspectedPayload.raw, null, 2) }}</pre>
          </div>

          <div class="flex justify-end">
            <UButton color="neutral" variant="outline" size="sm" @click="inspectedPayload = null">
              Close
            </UButton>
          </div>
        </div>
      </template>
    </UModal>
  </div>
</template>
