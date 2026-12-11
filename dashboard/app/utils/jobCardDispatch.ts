/**
 * Dashboard Job Card Dispatch, Channel Routing (#asset-<id> vs #job-<no>),
 * Pre/Post Checklist & Strict KES Billing Rules Engine.
 */

export type JobCardWorkflowStatus =
  | 'Assigned'
  | 'Accepted'
  | 'En_Route'
  | 'Arrived'
  | 'Pre_Checklist'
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
  systemType: string
  jobType: string
  urgency: 'Low' | 'Normal' | 'High' | 'Critical'
  status: JobCardWorkflowStatus
  assignedTechnician: string
  assignedTechnicians: string[]
  scheduledLabel: string
  preChecklist: ChecklistItemRule[]
  postChecklist: ChecklistItemRule[]
  transportRule: TransportBillingRule
  timeRule: TimePricingRule
  workDoneItems: WorkDoneBillingLine[]
  consumables: ConsumableBillingLine[]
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

export const AVAILABLE_TECHNICIANS = [
  { id: 'tech-01', name: 'Daniel Mwangi (Senior RO Tech)' },
  { id: 'tech-02', name: 'Beatrice Akinyi (Field Automation Tech)' },
  { id: 'tech-03', name: 'Samuel Kipchoge (Milk ATM & Chiller Tech)' },
  { id: 'tech-04', name: 'Faith Njeri (Water Quality Specialist)' },
]

export const COMMISSIONED_ASSETS_CATALOG = [
  { assetId: 'RO-PLANT-01', assetName: 'Industrial RO Plant 2000 LPH', clientName: 'Highlands Dairy Ltd', erpnextCustomerId: 'CUST-HIGHLANDS-DAIRY', siteName: 'Limuru Bottling Plant', siteLocation: 'Limuru Industrial Park, Gate B', systemType: 'RO Plant' },
  { assetId: 'MILK-ATM-07', assetName: 'Chilled Milk ATM 500L (Unit #7)', clientName: 'Highlands Dairy Ltd', erpnextCustomerId: 'CUST-HIGHLANDS-DAIRY', siteName: 'Westlands Retail Kiosk', siteLocation: 'Westlands Commercial Centre, Stall 14', systemType: 'Milk ATM' },
  { assetId: 'RO-RUIRU-01', assetName: 'Commercial UV + RO Skid 1000 LPH', clientName: 'Savannah Bottlers Co.', erpnextCustomerId: 'CUST-SAVANNAH-BOTTLERS', siteName: 'Ruiru Main Bottling Hall', siteLocation: 'Eastern Bypass, Ruiru Plot 22', systemType: 'RO Plant' },
]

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
