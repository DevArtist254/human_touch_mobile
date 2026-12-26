/**
 * Dashboard Job Card Dispatch, Channel Routing (#asset-<id> vs #job-<no>),
 * Pre/Post Checklist & Strict KES Billing Rules Engine.
 */

export type JobCardWorkflowStatus =
  | 'Assigned'
  | 'Accepted'
  | 'Pre_Checklist'
  | 'En_Route'
  | 'Arrived'
  | 'In_Progress'
  | 'Post_Checklist'
  | 'Sign_Off'
  | 'Completed'
  | 'Pending_Client_Sign_Off'

export type CoverageReason = 'Billable' | 'Warranty' | 'AMC' | 'Goodwill'

export type ChannelScope = 'ASSET' | 'JOB_CARD'

export interface ChecklistItemRule {
  id: string
  label: string
  category: string
  required: boolean
  checked: boolean
  note?: string
}

export interface TransportBillingRule {
  transportZoneRef: string
  transportMinAmount: number
  transportMaxAmount: number
  transportBilledAmount: number
  distanceKm?: number
  transportAdminOverride: boolean
  transportOverrideReason?: string
}

export interface TimePricingRule {
  hourlyLaborRate: number
  technicianCount: number
  technicianMultiplier: number
  activeHours: number
  breakHours: number
  includeBreakInBilling: boolean
}

export interface WorkDoneBillingLine {
  id: string
  description: string
  category: string
  serviceItemCode: string
  qty: number
  workItemRate: number
  isBillable: boolean
  coverageReason: CoverageReason
  linkedComponentCode?: string | null
  linkedPromptId?: string | null
  linkedFilterUnitId?: string | null
  outOfBomOverride?: boolean
  outOfBomReason?: string | null
}

export interface JobWorkDoneOrderLine {
  workItemId: string
  originType: 'PRE_DEPARTURE_BASELINE' | 'ADDITIONAL_WORK_ORDER'
  lockState: 'DRAFT' | 'LOCKED_READ_ONLY'
  approvalStatus: 'NOT_REQUIRED' | 'PENDING_APPROVAL' | 'APPROVED' | 'REJECTED'
  title: string
  description: string
  category: string
  serviceItemCode: string
  qty: number
  unitRate: number | null
  lineTotal: number
  isBillable: boolean
  coverageType: CoverageReason
  requestedByName: string | null
  requestEvidencePhotoId: string | null
  approvedById: string | null
  approvedAtServer: string | null
  rejectionReason: string | null
  completionStatus: 'PENDING' | 'COMPLETED'
  completionPhotoId: string | null
  completionPhotoRemoteUrl: string | null
  completedByName: string | null
  completedAtServer: string | null
  isBomMatched: boolean
  matchedComponentCode: string | null
  matchedComponentName: string | null
  bomWarning: string | null
  linkedPromptId?: string | null
  linkedFilterUnitId?: string | null
}

export interface ConsumableBillingLine {
  id: string
  erpnextItemCode: string
  itemName: string
  uom: string
  qty: number
  erpUnitPrice: number
  dashboardUnitPrice: number
  isBillable: boolean
  coverageReason: CoverageReason
  outOfBomOverride?: boolean
  outOfBomReason?: string | null
}

export interface AssetBomComponentRule {
  erpnextItemCode: string
  itemName: string
  qty: number
  uom: string
  valuationRate: number
  erpUnitPrice: number
  isFilterConsumable: boolean
  technologyType?: string | null
  headType?: string | null
  spawnedFilterUnitId?: string | null
}

export interface AssetWorkTemplateRule {
  templateId: string
  title: string
  category: string
  serviceItemCode: string
  linkedComponentCode: string | null
  linkedComponentName: string | null
  linkedFilterUnitId: string | null
  defaultQty: number
  suggestedRateKes: number
  isBomMatched: boolean
}

export interface AssetBomGuardrailInfo {
  assetId: string | null
  hasBom: boolean
  assetName: string | null
  systemType: string | null
  components: AssetBomComponentRule[]
  workDoneTemplates: AssetWorkTemplateRule[]
}

export interface ErpNextConsumableCatalogItem {
  erpnextItemCode: string
  itemName: string
  uom: string
  erpUnitPrice: number
}

export interface ChannelPreview {
  channelId: string
  channelHandle: string
  channelScope: ChannelScope
  description: string
}

export interface ConsumableLineValidation {
  valid: boolean
  error: string | null
  upwardAdjustmentAmount: number
  lineTotal: number
  effectivelyBillable: boolean
}

export interface TransportRuleValidation {
  valid: boolean
  outOfRange: boolean
  overrideApplied: boolean
  error: string | null
  effectiveAmount: number
}

export interface JobCardBillingSummary {
  currency: 'KES'
  billableHours: number
  timeOnSiteTotal: number
  transportTotal: number
  transportOutOfRange: boolean
  transportOverrideApplied: boolean
  workDoneBillableTotal: number
  workDoneCoveredTotal: number
  consumablesBillableTotal: number
  consumablesCoveredTotal: number
  consumablesErpBaseTotal: number
  consumablesUpwardAdjustmentTotal: number
  grandTotal: number
  validationErrors: string[]
  isValid: boolean
}

export interface RealtimeEventEntry {
  eventSeq: number
  eventType:
    | 'JOB_CARD_CREATED'
    | 'JOB_CARD_ASSIGNED'
    | 'JOB_CARD_DELETED'
    | 'CHECKLIST_UPDATED'
    | 'BILLING_RULES_UPDATED'
    | 'CHANNEL_MESSAGE_CREATED'
  jobCardNo?: string
  channelHandle?: string
  summary: string
  timestampIso: string
}

export interface JobCardDispatchModel {
  id: string
  jobCardNo: string
  assetId: string | null
  assetName: string
  channelId: string
  channelHandle: string
  channelScope: ChannelScope
  clientName: string
  erpnextCustomerId: string
  siteName: string
  siteLocation: string
  siteImageUrl?: string | null
  systemType: string
  jobType: string
  urgency: 'Low' | 'Normal' | 'High' | 'Critical'
  status: JobCardWorkflowStatus
  assignedTechnician: string
  assignedTechnicians: string[]
  scheduledLabel: string
  preChecklist: ChecklistItemRule[]
  preChecklistRecommendation: string
  postChecklist: ChecklistItemRule[]
  postChecklistRecommendation: string
  transportRule: TransportBillingRule
  timeRule: TimePricingRule
  workDoneItems: WorkDoneBillingLine[]
  preDepartureWorkDoneLocked: boolean
  workDoneOrders: JobWorkDoneOrderLine[]
  consumables: ConsumableBillingLine[]
  assetBomGuardrail: AssetBomGuardrailInfo | null
  lastSyncedIso: string
}

export const ERPNEXT_CONSUMABLE_CATALOG: ErpNextConsumableCatalogItem[] = [
  { erpnextItemCode: 'PART-PP-5M', itemName: '5-Micron PP Sediment Cartridge (20")', uom: 'Nos', erpUnitPrice: 1800 },
  { erpnextItemCode: 'PART-GAC-20', itemName: 'Activated Carbon Block Cartridge (20")', uom: 'Nos', erpUnitPrice: 3200 },
  { erpnextItemCode: 'PART-MEM-4040', itemName: 'RO Membrane 4040 High-Rejection', uom: 'Nos', erpUnitPrice: 28500 },
  { erpnextItemCode: 'PART-UV-55W', itemName: 'UV-C Sterilizer Lamp 55W', uom: 'Nos', erpUnitPrice: 6500 },
  { erpnextItemCode: 'CHEM-ANTISCALE-20L', itemName: 'RO Antiscalant Chemical (20L Jerrycan)', uom: 'Can', erpUnitPrice: 14500 },
  { erpnextItemCode: 'CHEM-CHLORINE-25KG', itemName: 'Calcium Hypochlorite 65% (25kg Drum)', uom: 'Drum', erpUnitPrice: 16800 },
  { erpnextItemCode: 'PART-SOLENOID-24V', itemName: 'SS304 Solenoid Valve 24V', uom: 'Nos', erpUnitPrice: 5400 },
  { erpnextItemCode: 'PART-SEAL-MILK', itemName: 'Food-Grade Milk ATM Dispense Valve Seal', uom: 'Nos', erpUnitPrice: 2400 },
  { erpnextItemCode: 'PART-RESIN-25L', itemName: 'Cation Softener Resin (25L Bag)', uom: 'Bag', erpUnitPrice: 19500 },
]

export const KENYA_TRANSPORT_ZONES = [
  { label: 'Nairobi CBD / Industrial Area (Zone A)', min: 1500, max: 3000, defaultBilled: 2000, km: 10 },
  { label: 'Westlands / Kilimani / Karen (Zone B)', min: 2000, max: 4000, defaultBilled: 2800, km: 18 },
  { label: 'Ruiru / Thika Rd / Syokimau (Zone C)', min: 2500, max: 5000, defaultBilled: 3500, km: 28 },
  { label: 'Limuru / Kikuyu / Kiambu Highlands (Zone D)', min: 3000, max: 6000, defaultBilled: 4200, km: 38 },
  { label: 'Nakuru / Naivasha Upcountry Corridor (Zone E)', min: 8000, max: 16000, defaultBilled: 11500, km: 145 },
]

export const DEFAULT_QUOTE_LABOR_RATE_KES = 3500
export const DEFAULT_QUOTE_TRANSPORT_KES = 3000

export interface AssetReplacementComponentOption {
  erpnextItemCode: string
  itemName: string
  uom: string
  qty: number
  valuationRate: number
  isFilterConsumable: boolean
}

export interface QuoteReplacementComponentLine {
  id: string
  itemCode: string
  itemName: string
  uom: string
  qty: number
  unitPriceKes: number
  notes?: string
}

export interface QuoteWorkItemLine {
  id: string
  description: string
  qty: number
  unitRateKes: number
}

export interface DeliveryNoteItemLine {
  id: string
  itemCode: string
  itemName: string
  uom: string
  qty: number
  serialOrBatch: string
  conditionNote: string
}

export interface DeliveryNoteScopeLine {
  id: string
  description: string
  qty: number
  uom: string
}

export interface LiveTechnicianOption {
  id: string
  username: string
  fullName: string
  role: string
  isActive: boolean
  name: string
}

export interface LiveAssetOption {
  assetId: string
  assetName: string
  clientName: string
  erpnextCustomerId: string
  siteName: string
  siteLocation: string
  siteImageUrl?: string | null
  systemType: string
  status: string
  components: AssetReplacementComponentOption[]
}

export function formatKes(value: number): string {
  const safe = Number.isFinite(value) ? value : 0
  return `KES ${safe.toLocaleString('en-KE', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

export function resolveJobChannelPreview(assetId: string | null | undefined, jobCardNo: string): ChannelPreview {
  const cleanedAsset = (assetId || '').trim()
  if (cleanedAsset.length > 0) {
    return {
      channelId: `asset-${cleanedAsset}`,
      channelHandle: `#asset-${cleanedAsset}`,
      channelScope: 'ASSET',
      description: `Links to existing asset channel #asset-${cleanedAsset} and opens a Job Card thread.`,
    }
  }
  const cleanedNo = (jobCardNo || 'JC-NEW').trim()
  return {
    channelId: `job-${cleanedNo}`,
    channelHandle: `#job-${cleanedNo}`,
    channelScope: 'JOB_CARD',
    description: `No Asset selected — automatically creates standalone channel #job-${cleanedNo} for assigned technician(s) and admins.`,
  }
}

export function validateConsumableLine(line: ConsumableBillingLine): ConsumableLineValidation {
  const qty = Math.max(0, Number(line.qty) || 0)
  const erp = Math.max(0, Number(line.erpUnitPrice) || 0)
  const dash = Number(line.dashboardUnitPrice)
  const effectivelyBillable = Boolean(line.isBillable && line.coverageReason === 'Billable')

  if (!Number.isFinite(dash) || dash < erp - 1e-6) {
    return {
      valid: false,
      error: `${line.erpnextItemCode}: Dashboard price (${formatKes(dash)}) cannot be below ERPNext price (${formatKes(erp)}).`,
      upwardAdjustmentAmount: 0,
      lineTotal: 0,
      effectivelyBillable,
    }
  }

  const upwardAdjustmentAmount = Math.round(Math.max(0, dash - erp) * 100) / 100
  const lineTotal = effectivelyBillable ? Math.round(qty * dash * 100) / 100 : 0
  return {
    valid: true,
    error: null,
    upwardAdjustmentAmount,
    lineTotal,
    effectivelyBillable,
  }
}

export function validateTransportRule(rule: TransportBillingRule): TransportRuleValidation {
  const min = Math.max(0, Number(rule.transportMinAmount) || 0)
  const max = Math.max(0, Number(rule.transportMaxAmount) || 0)
  const billed = Math.max(0, Number(rule.transportBilledAmount) || 0)

  if (min > max) {
    return {
      valid: false,
      outOfRange: true,
      overrideApplied: false,
      error: `Transport min (${formatKes(min)}) cannot exceed transport max (${formatKes(max)}).`,
      effectiveAmount: billed,
    }
  }

  const outOfRange = billed < min - 1e-6 || billed > max + 1e-6
  if (outOfRange && !rule.transportAdminOverride) {
    return {
      valid: false,
      outOfRange: true,
      overrideApplied: false,
      error: `Transport billed (${formatKes(billed)}) must be within [${formatKes(min)}, ${formatKes(max)}] unless overridden by an Admin.`,
      effectiveAmount: billed,
    }
  }

  return {
    valid: true,
    outOfRange,
    overrideApplied: outOfRange && rule.transportAdminOverride,
    error: null,
    effectiveAmount: Math.round(billed * 100) / 100,
  }
}

export function computeJobCardDispatchBilling(
  timeRule: TimePricingRule,
  transportRule: TransportBillingRule,
  workDoneItems: WorkDoneBillingLine[],
  consumables: ConsumableBillingLine[],
): JobCardBillingSummary {
  const errors: string[] = []

  const activeHrs = Math.max(0, Number(timeRule.activeHours) || 0)
  const breakHrs = Math.max(0, Number(timeRule.breakHours) || 0)
  const billableHours = timeRule.includeBreakInBilling ? activeHrs + breakHrs : activeHrs
  const techCount = Math.max(1, Math.round(Number(timeRule.technicianCount) || 1))
  const multiplier = Math.max(0.1, Number(timeRule.technicianMultiplier) || 1)
  const hourlyRate = Math.max(0, Number(timeRule.hourlyLaborRate) || 0)
  const timeOnSiteTotal = Math.round(billableHours * techCount * multiplier * hourlyRate * 100) / 100

  const transportCheck = validateTransportRule(transportRule)
  if (!transportCheck.valid && transportCheck.error) {
    errors.push(transportCheck.error)
  }

  let workDoneBillableTotal = 0
  let workDoneCoveredTotal = 0
  for (const w of workDoneItems) {
    const gross = Math.round(Math.max(0, Number(w.qty) || 0) * Math.max(0, Number(w.workItemRate) || 0) * 100) / 100
    if (w.isBillable && w.coverageReason === 'Billable') {
      workDoneBillableTotal += gross
    } else {
      workDoneCoveredTotal += gross
    }
  }

  let consumablesBillableTotal = 0
  let consumablesCoveredTotal = 0
  let consumablesErpBaseTotal = 0
  let consumablesUpwardAdjustmentTotal = 0
  for (const c of consumables) {
    const check = validateConsumableLine(c)
    if (!check.valid && check.error) {
      errors.push(check.error)
      continue
    }
    const qty = Math.max(0, Number(c.qty) || 0)
    const gross = Math.round(qty * Number(c.dashboardUnitPrice) * 100) / 100
    if (check.effectivelyBillable) {
      consumablesBillableTotal += gross
      consumablesErpBaseTotal += Math.round(qty * Number(c.erpUnitPrice) * 100) / 100
      consumablesUpwardAdjustmentTotal += Math.round(qty * check.upwardAdjustmentAmount * 100) / 100
    } else {
      consumablesCoveredTotal += gross
    }
  }

  workDoneBillableTotal = Math.round(workDoneBillableTotal * 100) / 100
  workDoneCoveredTotal = Math.round(workDoneCoveredTotal * 100) / 100
  consumablesBillableTotal = Math.round(consumablesBillableTotal * 100) / 100
  consumablesCoveredTotal = Math.round(consumablesCoveredTotal * 100) / 100
  consumablesErpBaseTotal = Math.round(consumablesErpBaseTotal * 100) / 100
  consumablesUpwardAdjustmentTotal = Math.round(consumablesUpwardAdjustmentTotal * 100) / 100

  const grandTotal =
    Math.round(
      (timeOnSiteTotal + transportCheck.effectiveAmount + workDoneBillableTotal + consumablesBillableTotal) * 100,
    ) / 100

  return {
    currency: 'KES',
    billableHours: Math.round(billableHours * 10000) / 10000,
    timeOnSiteTotal,
    transportTotal: transportCheck.effectiveAmount,
    transportOutOfRange: transportCheck.outOfRange,
    transportOverrideApplied: transportCheck.overrideApplied,
    workDoneBillableTotal,
    workDoneCoveredTotal,
    consumablesBillableTotal,
    consumablesCoveredTotal,
    consumablesErpBaseTotal,
    consumablesUpwardAdjustmentTotal,
    grandTotal,
    validationErrors: errors,
    isValid: errors.length === 0,
  }
}

export function defaultPreChecklist(systemType: string): ChecklistItemRule[] {
  return [
    { id: 'pre-ppe', label: 'PPE & electrical lockout safety verified', category: 'Safety', required: true, checked: false },
    { id: 'pre-access', label: 'Site access & plant-room clearance confirmed', category: 'Access', required: true, checked: false },
    { id: 'pre-tools', label: 'Calibrated TDS meter, pressure gauges & spares ready', category: 'Tools', required: true, checked: false },
    { id: 'pre-sys', label: `${systemType} raw feed & chemical dosing tanks inspected`, category: 'System', required: true, checked: false },
  ]
}

export function defaultPostChecklist(systemType: string): ChecklistItemRule[] {
  return [
    { id: 'post-leak', label: 'Zero leaks under operating pressure', category: 'Pressure', required: true, checked: false },
    { id: 'post-panel', label: 'Control panel closed and alarms cleared', category: 'Safety', required: true, checked: false },
    { id: 'post-handover', label: `Operator briefed on restored ${systemType} parameters`, category: 'Handover', required: true, checked: false },
  ]
}

export function mapBackendJobCardToDispatchModel(raw: Record<string, any>): JobCardDispatchModel {
  const jobCardNo = String(raw.job_card_no || raw.id || 'JC-LIVE')
  const assetId = typeof raw.asset_id === 'string' && raw.asset_id.trim() ? raw.asset_id.trim() : null
  const channel = resolveJobChannelPreview(assetId, jobCardNo)
  const billingCfg = (raw.billing_config && typeof raw.billing_config === 'object') ? raw.billing_config : {}
  const breakdown = (raw.cost_breakdown && typeof raw.cost_breakdown === 'object') ? raw.cost_breakdown : {}

  const assignedList: string[] = Array.isArray(raw.assigned_technicians)
    ? raw.assigned_technicians.map((t: any) => String(t || '').trim()).filter(Boolean)
    : []
  const primaryTech = String(raw.assigned_technician || assignedList[0] || '').trim()
  if (primaryTech && !assignedList.includes(primaryTech)) {
    assignedList.unshift(primaryTech)
  }

  const timerSessions = Array.isArray(raw.timer_sessions) ? raw.timer_sessions : []
  const activeMs = timerSessions.reduce((acc: number, s: any) => acc + (Number(s?.active_ms) || 0), 0)
  const breakMs = timerSessions.reduce((acc: number, s: any) => acc + (Number(s?.break_ms) || 0), 0)
  const activeHours = activeMs > 0
    ? Math.round((activeMs / 3_600_000) * 100) / 100
    : Number(breakdown.active_hours ?? 0)
  const breakHours = breakMs > 0
    ? Math.round((breakMs / 3_600_000) * 100) / 100
    : Number(breakdown.break_hours ?? 0)

  const preChecklist: ChecklistItemRule[] = Array.isArray(raw.pre_checklist)
    ? raw.pre_checklist.map((item: any, idx: number) => ({
        id: String(item?.id || `pre-${idx + 1}`),
        label: String(item?.label || ''),
        category: String(item?.category || 'General'),
        required: Boolean(item?.required ?? true),
        checked: Boolean(item?.checked ?? false),
        note: item?.note ? String(item.note) : undefined,
      }))
    : []

  const postChecklist: ChecklistItemRule[] = Array.isArray(raw.post_checklist)
    ? raw.post_checklist.map((item: any, idx: number) => ({
        id: String(item?.id || `post-${idx + 1}`),
        label: String(item?.label || ''),
        category: String(item?.category || 'Handover'),
        required: Boolean(item?.required ?? true),
        checked: Boolean(item?.checked ?? false),
        note: item?.note ? String(item.note) : undefined,
      }))
    : []

  const workDoneItems: WorkDoneBillingLine[] = Array.isArray(raw.work_done_items)
    ? raw.work_done_items.map((w: any, idx: number) => ({
        id: String(w?.id || `w-${idx + 1}`),
        description: String(w?.description || 'Service Task'),
        category: String(w?.category || 'Preventive'),
        serviceItemCode: String(w?.service_item_code || 'SVC-GEN'),
        qty: Number(w?.qty ?? 1),
        workItemRate: Number(w?.work_item_rate ?? w?.unit_rate ?? 0),
        isBillable: Boolean(w?.is_billable ?? true),
        coverageReason: (w?.coverage_reason || 'Billable') as CoverageReason,
        linkedComponentCode: w?.linked_component_code ? String(w.linked_component_code) : null,
      linkedPromptId: w?.linked_prompt_id ? String(w.linked_prompt_id) : null,
      linkedFilterUnitId: w?.linked_filter_unit_id ? String(w.linked_filter_unit_id) : null,
      outOfBomOverride: Boolean(w?.out_of_bom_override ?? false),
        outOfBomReason: w?.out_of_bom_reason ? String(w.out_of_bom_reason) : null,
      }))
    : []

  const consumables: ConsumableBillingLine[] = Array.isArray(raw.parts_used)
    ? raw.parts_used.map((p: any, idx: number) => {
        const erp = Number(p?.erp_unit_price ?? p?.unit_rate ?? 0)
        const dash = Number(p?.dashboard_unit_price ?? p?.unit_rate ?? erp)
        return {
          id: String(p?.id || `p-${idx + 1}`),
          erpnextItemCode: String(p?.erpnext_item_code || 'PART-GEN'),
          itemName: String(p?.item_name || 'Consumable'),
          uom: String(p?.uom || 'Nos'),
          qty: Number(p?.qty ?? 1),
          erpUnitPrice: erp,
          dashboardUnitPrice: dash,
          isBillable: Boolean(p?.is_billable ?? true),
          coverageReason: (p?.coverage_reason || 'Billable') as CoverageReason,
          outOfBomOverride: Boolean(p?.out_of_bom_override ?? false),
          outOfBomReason: p?.out_of_bom_reason ? String(p.out_of_bom_reason) : null,
        }
      })
    : []

  const rawGuardrail = raw.asset_bom_guardrail && typeof raw.asset_bom_guardrail === 'object'
    ? raw.asset_bom_guardrail
    : null
  const assetBomGuardrail: AssetBomGuardrailInfo | null = rawGuardrail
    ? {
        assetId: rawGuardrail.asset_id ? String(rawGuardrail.asset_id) : assetId,
        hasBom: Boolean(rawGuardrail.has_bom),
        assetName: rawGuardrail.asset_name ? String(rawGuardrail.asset_name) : null,
        systemType: rawGuardrail.system_type ? String(rawGuardrail.system_type) : null,
        components: Array.isArray(rawGuardrail.components)
          ? rawGuardrail.components.map((c: any) => ({
              erpnextItemCode: String(c?.erpnext_item_code || ''),
              itemName: String(c?.item_name || 'Component'),
              qty: Math.max(1, Number(c?.qty ?? 1)),
              uom: String(c?.uom || 'Nos'),
              valuationRate: Math.max(0, Number(c?.valuation_rate ?? 0)),
              erpUnitPrice: Math.max(0, Number(c?.erp_unit_price ?? c?.valuation_rate ?? 0)),
              isFilterConsumable: Boolean(c?.is_filter_consumable),
              technologyType: c?.technology_type ? String(c.technology_type) : null,
              headType: c?.head_type ? String(c.head_type) : null,
              spawnedFilterUnitId: c?.spawned_filter_unit_id ? String(c.spawned_filter_unit_id) : null,
            })).filter((c: AssetBomComponentRule) => c.erpnextItemCode.length > 0)
          : [],
        workDoneTemplates: Array.isArray(rawGuardrail.work_done_templates)
          ? rawGuardrail.work_done_templates.map((t: any, idx: number) => ({
              templateId: String(t?.template_id || `tpl-${idx + 1}`),
              title: String(t?.title || 'Service Task'),
              category: String(t?.category || 'Service'),
              serviceItemCode: String(t?.service_item_code || 'SVC-WORK'),
              linkedComponentCode: t?.linked_component_code ? String(t.linked_component_code) : null,
              linkedComponentName: t?.linked_component_name ? String(t.linked_component_name) : null,
              linkedFilterUnitId: t?.linked_filter_unit_id ? String(t.linked_filter_unit_id) : null,
              defaultQty: Math.max(1, Number(t?.default_qty ?? 1)),
              suggestedRateKes: Math.max(0, Number(t?.suggested_rate_kes ?? 4500)),
              isBomMatched: Boolean(t?.is_bom_matched ?? true),
            }))
          : [],
      }
    : null

  const transportBilled = Number(
    billingCfg.transport_billed_amount ?? billingCfg.zone_flat_rate ?? breakdown.transport_total ?? 0,
  )
  const transportMin = Number(billingCfg.transport_min_amount ?? 0)
  const transportMax = Number(
    billingCfg.transport_max_amount ?? Math.max(transportBilled, transportMin, 10000),
  )

  return {
    id: String(raw.id),
    jobCardNo,
    assetId,
    assetName: assetId ? String(raw.asset_name || assetId) : 'No Asset Linked (Standalone Job)',
    channelId: String(raw.channel_id || channel.channelId),
    channelHandle: raw.channel_id ? `#${String(raw.channel_id).replace(/^#/, '')}` : channel.channelHandle,
    channelScope: (raw.channel_scope === 'JOB_CARD' || !assetId) ? 'JOB_CARD' : 'ASSET',
    clientName: String(raw.client_name || 'Client'),
    erpnextCustomerId: String(raw.erpnext_customer_id || 'CUST-GENERAL'),
    siteName: String(raw.site_name || raw.site_location || ''),
    siteLocation: String(raw.site_location || ''),
    siteImageUrl: typeof raw.site_image_url === 'string' && raw.site_image_url.trim() ? raw.site_image_url.trim() : null,
    systemType: String(raw.system_type || 'RO Plant'),
    jobType: String(raw.job_type || 'Quarterly Preventive Service'),
    urgency: (['Low', 'Normal', 'High', 'Critical'].includes(String(raw.urgency))
      ? String(raw.urgency)
      : 'Normal') as JobCardDispatchModel['urgency'],
    status: String(raw.status || 'Assigned') as JobCardWorkflowStatus,
    assignedTechnician: primaryTech,
    assignedTechnicians: assignedList,
    scheduledLabel: String(raw.scheduled_at || 'Dispatched Live'),
    preChecklist,
    preChecklistRecommendation: String(raw.pre_checklist_recommendation || ''),
    postChecklist,
    postChecklistRecommendation: String(raw.post_checklist_recommendation || ''),
    transportRule: {
      transportZoneRef: String(billingCfg.transport_zone_ref || 'Configured Transport Range'),
      transportMinAmount: transportMin,
      transportMaxAmount: transportMax,
      transportBilledAmount: transportBilled,
      distanceKm: Number(billingCfg.distance_km ?? 0),
      transportAdminOverride: Boolean(billingCfg.transport_admin_override ?? false),
      transportOverrideReason: billingCfg.transport_override_reason ? String(billingCfg.transport_override_reason) : undefined,
    },
    timeRule: {
      hourlyLaborRate: Number(billingCfg.hourly_labor_rate ?? 3500),
      technicianCount: Math.max(1, Number(billingCfg.technician_count ?? (assignedList.length || 1))),
      technicianMultiplier: Number(billingCfg.technician_multiplier ?? 1.0),
      activeHours,
      breakHours,
      includeBreakInBilling: Boolean(billingCfg.include_break_in_billing ?? false),
    },
    workDoneItems,
    preDepartureWorkDoneLocked: Boolean(raw.work_done_summary?.pre_departure_work_done_locked ?? false),
    workDoneOrders: Array.isArray(raw.work_done_summary?.work_done_items)
      ? raw.work_done_summary.work_done_items.map((o: any) => ({
          workItemId: String(o?.work_item_id || ''),
          originType: (o?.origin_type === 'ADDITIONAL_WORK_ORDER' ? 'ADDITIONAL_WORK_ORDER' : 'PRE_DEPARTURE_BASELINE'),
          lockState: (o?.lock_state === 'LOCKED_READ_ONLY' ? 'LOCKED_READ_ONLY' : 'DRAFT'),
          approvalStatus: (['NOT_REQUIRED', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED'].includes(String(o?.approval_status))
            ? String(o?.approval_status)
            : 'NOT_REQUIRED') as JobWorkDoneOrderLine['approvalStatus'],
          title: String(o?.title || o?.description || 'Work Done Task'),
          description: String(o?.description || ''),
          category: String(o?.category || 'Preventive'),
          serviceItemCode: String(o?.service_item_code || 'SVC-GEN'),
          qty: Number(o?.qty ?? 1),
          unitRate: o?.unit_rate !== null && o?.unit_rate !== undefined ? Number(o.unit_rate) : null,
          lineTotal: Number(o?.line_total ?? 0),
          isBillable: Boolean(o?.is_billable ?? true),
          coverageType: (o?.coverage_type || 'Billable') as CoverageReason,
          requestedByName: o?.requested_by_name ? String(o.requested_by_name) : null,
          requestEvidencePhotoId: o?.request_evidence_photo_id ? String(o.request_evidence_photo_id) : null,
          approvedById: o?.approved_by_id ? String(o.approved_by_id) : null,
          approvedAtServer: o?.approved_at_server ? String(o.approved_at_server) : null,
          rejectionReason: o?.rejection_reason ? String(o.rejection_reason) : null,
          completionStatus: (o?.completion_status === 'COMPLETED' ? 'COMPLETED' : 'PENDING'),
          completionPhotoId: o?.completion_photo_id ? String(o.completion_photo_id) : null,
          completionPhotoRemoteUrl: o?.completion_photo_remote_url ? String(o.completion_photo_remote_url) : null,
          completedByName: o?.completed_by_name ? String(o.completed_by_name) : null,
          completedAtServer: o?.completed_at_server ? String(o.completed_at_server) : null,
          isBomMatched: o?.is_bom_matched !== undefined ? Boolean(o.is_bom_matched) : true,
          matchedComponentCode: o?.matched_component_code ? String(o.matched_component_code) : null,
          matchedComponentName: o?.matched_component_name ? String(o.matched_component_name) : null,
          bomWarning: o?.bom_warning ? String(o.bom_warning) : null,
          linkedPromptId: o?.linked_prompt_id ? String(o.linked_prompt_id) : null,
          linkedFilterUnitId: o?.linked_filter_unit_id ? String(o.linked_filter_unit_id) : null,
        }))
      : [],
    consumables,
    assetBomGuardrail,
    lastSyncedIso: String(raw.updated_at || raw.server_received_at || new Date().toISOString()),
  }
}

export function mapBackendRealtimeEvent(raw: Record<string, any>): RealtimeEventEntry {
  const payload = (raw.payload && typeof raw.payload === 'object') ? raw.payload : {}
  const jc = (payload.job_card && typeof payload.job_card === 'object') ? payload.job_card : {}
  const eventType = String(raw.event_type || 'JOB_CARD_CREATED') as RealtimeEventEntry['eventType']
  const jobCardNo = String(jc.job_card_no || payload.job_card_no || raw.job_card_id || 'JOB')
  const channelId = String(raw.channel_id || jc.channel_id || '')
  const channelHandle = channelId ? `#${channelId.replace(/^#/, '')}` : '#ops'
  const summary =
    eventType === 'JOB_CARD_DELETED'
      ? `Deleted Job Card ${jobCardNo}`
      : eventType === 'JOB_CARD_ASSIGNED'
        ? `Assigned ${jobCardNo} on ${channelHandle} → ${(payload.assigned_technicians || [payload.assigned_technician]).filter(Boolean).join(', ')}`
        : eventType === 'CHECKLIST_UPDATED'
          ? `Updated checklists for ${jobCardNo} (${(payload.pre_checklist || []).length} pre / ${(payload.post_checklist || []).length} post)`
          : eventType === 'BILLING_RULES_UPDATED'
            ? payload.part_order_action
              ? `Part Order ${String(payload.part_order_action)} on ${jobCardNo}`
              : payload.work_done_action
                ? `Work Done ${String(payload.work_done_action)} on ${jobCardNo}`
                : payload.travel_action
                  ? `Travel ${String(payload.travel_action)} on ${jobCardNo}`
                  : `Synced KES billing rules for ${jobCardNo}`
            : `Event ${eventType} on ${jobCardNo} (${channelHandle})`
  return {
    eventSeq: Number(raw.event_seq ?? 0),
    eventType,
    jobCardNo,
    channelHandle,
    summary,
    timestampIso: String(raw.created_at || new Date().toISOString()),
  }
}
