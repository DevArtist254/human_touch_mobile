export type PromptStatus = 'OPEN' | 'ACKNOWLEDGED' | 'JOB_CARD_CREATED' | 'RESOLVED'

export type PromptSeverity = 'INFO' | 'WARNING' | 'CRITICAL'

export type PromptReason =
  | 'FILTER_CHANGE_DUE'
  | 'FILTER_CHANGE_WARNING'
  | 'AUTO_HEAD_SETTING_MISMATCH'
  | 'AUTO_HEAD_CHECK_OVERDUE'
  | 'METER_OR_FLOW_ANOMALY'

export type FollowUpOutcome =
  | 'PENDING_CALL'
  | 'CLIENT_DECLINED_SERVICE'
  | 'CLIENT_DEFERRED'
  | 'NO_ANSWER'
  | 'CALL_SCHEDULED'
  | 'SERVICE_APPROVED'

export interface PromptFeedbackEntry {
  recorded_at: string
  status: PromptStatus | string
  outcome: FollowUpOutcome | string
  client_feedback: string
  next_reminder_at: string | null
  contact_name: string
  contact_phone: string
  assigned_to: string
}

export interface BillableWorkTemplate {
  prompt_id: string | null
  prompt_reason: string
  linked_filter_unit_id: string | null
  job_type: string
  title: string
  description: string
  category: string
  service_item_code: string
  qty: number
  suggested_rate_kes: number
  coverage_reason: 'Billable' | 'Warranty' | 'AMC' | 'Goodwill' | string
  is_billable: boolean
  requires_replacement_part: boolean
  replacement_part_item_code: string | null
  remediation_action: string
}

export interface AdminActionPromptRecord {
  prompt_id: string
  dedup_key: string
  asset_id: string
  filter_unit_id: string
  unit_name: string
  technology_type: string
  head_type: 'AUTOMATIC' | 'MANUAL' | string
  prompt_reason: PromptReason | string
  decision_action: string
  severity: PromptSeverity | string
  status: PromptStatus | string
  title: string
  summary: string
  recommended_next_step: string
  quick_action_type: string
  quick_action_payload: Record<string, any>
  evidence_snapshot: Record<string, any>
  linked_job_card_id: string | null
  follow_up_outcome: FollowUpOutcome | string
  client_feedback: string
  next_reminder_at: string | null
  contact_name: string
  contact_phone: string
  feedback_history: PromptFeedbackEntry[]
  occurrence_count: number
  created_at: string
  updated_at: string
  last_notified_at: string
  billable_work_template?: BillableWorkTemplate | null
}

export interface AdminPromptsSummary {
  total: number
  open_count: number
  acknowledged_count: number
  declined_or_deferred_count: number
  reminders_due_count: number
  critical_count: number
  job_card_created_count: number
  resolved_count: number
}

export interface AdminPromptsResponse {
  data_source: 'live' | 'preview'
  prompts: AdminActionPromptRecord[]
  summary: AdminPromptsSummary
  server_time_utc: string
}

export const FOLLOW_UP_OUTCOME_OPTIONS: { label: string; value: FollowUpOutcome }[] = [
  { label: 'Client Declined Service', value: 'CLIENT_DECLINED_SERVICE' },
  { label: 'Client Deferred (Call Back Later)', value: 'CLIENT_DEFERRED' },
  { label: 'No Answer / Unreachable', value: 'NO_ANSWER' },
  { label: 'Follow-Up Call Scheduled', value: 'CALL_SCHEDULED' },
  { label: 'Service Approved by Client', value: 'SERVICE_APPROVED' },
  { label: 'Pending Initial Call', value: 'PENDING_CALL' },
]

export const QUICK_DECLINE_FEEDBACK_PRESETS = [
  'Budget approval pending — client requested reminder next billing cycle.',
  'Plant output currently acceptable — client declined immediate replacement.',
  'Requires planned production/theatre shutdown window before servicing.',
  'Decision maker unavailable — requested follow-up call on scheduled date.',
  'Client opted to monitor water conductivity/pressure before committing.',
]

export function formatPromptOutcomeLabel(outcome: string | null | undefined): string {
  switch (outcome) {
    case 'CLIENT_DECLINED_SERVICE':
      return 'Declined Service'
    case 'CLIENT_DEFERRED':
      return 'Deferred'
    case 'NO_ANSWER':
      return 'No Answer'
    case 'CALL_SCHEDULED':
      return 'Callback Scheduled'
    case 'SERVICE_APPROVED':
      return 'Service Approved'
    default:
      return 'Pending Call'
  }
}

export function formatPromptReasonLabel(reason: string | null | undefined): string {
  switch (reason) {
    case 'FILTER_CHANGE_DUE':
      return 'Filter Change Due'
    case 'FILTER_CHANGE_WARNING':
      return 'Filter Replacement Soon'
    case 'AUTO_HEAD_SETTING_MISMATCH':
      return 'Auto-Head Mismatch'
    case 'AUTO_HEAD_CHECK_OVERDUE':
      return 'Auto-Head Check Overdue'
    case 'METER_OR_FLOW_ANOMALY':
      return 'Meter / Flow Anomaly'
    default:
      return (reason || 'Prompt').replaceAll('_', ' ')
  }
}

export function resolvePromptBillableTemplate(prompt: AdminActionPromptRecord): BillableWorkTemplate {
  if (prompt.billable_work_template) {
    return prompt.billable_work_template
  }
  const reason = String(prompt.prompt_reason || '').trim().toUpperCase()
  const unitName = String(prompt.unit_name || prompt.filter_unit_id || 'Filter Unit').trim()
  const unitId = String(prompt.filter_unit_id || '').trim() || null
  const ev = prompt.evidence_snapshot || {}
  const payload = prompt.quick_action_payload || {}
  const partCode = String(payload.erpnext_item_code || ev.replacement_part_item_code || '').trim() || null

  if (reason === 'AUTO_HEAD_CHECK_OVERDUE') {
    return {
      prompt_id: prompt.prompt_id || null,
      prompt_reason: reason,
      linked_filter_unit_id: unitId,
      job_type: 'Auto-Head Inspection & Calibration',
      title: `Auto-Head Clock, Valve & Backwash Verification — ${unitName}`,
      description: prompt.summary || `Inspect auto-head clock, brine/backwash schedule, and valve cycle for ${unitName}.`,
      category: 'Auto-Head Verification',
      service_item_code: 'SVC-AUTOHEAD-CHECK',
      qty: 1,
      suggested_rate_kes: 3500,
      coverage_reason: 'Billable',
      is_billable: true,
      requires_replacement_part: false,
      replacement_part_item_code: null,
      remediation_action: 'STAMP_AUTO_HEAD_CHECKED',
    }
  }
  if (reason === 'AUTO_HEAD_SETTING_MISMATCH') {
    const cfg = ev.auto_head_configured_schedule || 'current'
    const rec = ev.auto_head_recommended_schedule || 'recommended'
    return {
      prompt_id: prompt.prompt_id || null,
      prompt_reason: reason,
      linked_filter_unit_id: unitId,
      job_type: 'Auto-Head Inspection & Calibration',
      title: `Reprogram Auto-Head Schedule (${cfg} → ${rec}) — ${unitName}`,
      description: prompt.summary || `Reprogram automatic head valve schedule from ${cfg} to ${rec} on ${unitName}.`,
      category: 'Auto-Head Calibration',
      service_item_code: 'SVC-AUTOHEAD-REPROG',
      qty: 1,
      suggested_rate_kes: 4000,
      coverage_reason: 'Billable',
      is_billable: true,
      requires_replacement_part: false,
      replacement_part_item_code: null,
      remediation_action: 'UPDATE_AUTO_HEAD_SCHEDULE',
    }
  }
  if (reason === 'METER_OR_FLOW_ANOMALY') {
    return {
      prompt_id: prompt.prompt_id || null,
      prompt_reason: reason,
      linked_filter_unit_id: unitId,
      job_type: 'Meter & Flow Calibration Audit',
      title: `Flow Meter Inspection & Calibration Audit — ${unitName}`,
      description: prompt.summary || `Verify flow meter digits, rollover flag, and sensor calibration on ${unitName}.`,
      category: 'Meter Inspection',
      service_item_code: 'SVC-METER-AUDIT',
      qty: 1,
      suggested_rate_kes: 3000,
      coverage_reason: 'Billable',
      is_billable: true,
      requires_replacement_part: false,
      replacement_part_item_code: null,
      remediation_action: 'VERIFY_METER_ANOMALY',
    }
  }
  return {
    prompt_id: prompt.prompt_id || null,
    prompt_reason: reason || 'FILTER_CHANGE_DUE',
    linked_filter_unit_id: unitId,
    job_type: 'Filter Replacement',
    title: `Replace Filter Media / Cartridge — ${unitName}`,
    description: prompt.summary || `Replace filter media/cartridge for ${unitName} and reset lifecycle counter.`,
    category: 'Filter Replacement',
    service_item_code: 'SVC-FILTER-REPLACE',
    qty: 1,
    suggested_rate_kes: 6500,
    coverage_reason: 'Billable',
    is_billable: true,
    requires_replacement_part: true,
    replacement_part_item_code: partCode || 'PART-FILTER-MEDIA',
    remediation_action: 'RESET_FILTER_UNIT',
  }
}

export function formatPromptDate(iso: string | null | undefined): string {
  if (!iso) return 'Not scheduled'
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

export function isReminderDue(prompt: Pick<AdminActionPromptRecord, 'status' | 'next_reminder_at'>, nowMs = Date.now()): boolean {
  if (!prompt.next_reminder_at) return false
  if (prompt.status !== 'OPEN' && prompt.status !== 'ACKNOWLEDGED') return false
  const ts = Date.parse(prompt.next_reminder_at)
  return Number.isFinite(ts) && ts <= nowMs
}

export function computePromptsSummary(prompts: AdminActionPromptRecord[], nowMs = Date.now()): AdminPromptsSummary {
  return {
    total: prompts.length,
    open_count: prompts.filter(p => p.status === 'OPEN').length,
    acknowledged_count: prompts.filter(p => p.status === 'ACKNOWLEDGED').length,
    declined_or_deferred_count: prompts.filter(
      p =>
        (p.follow_up_outcome === 'CLIENT_DECLINED_SERVICE' || p.follow_up_outcome === 'CLIENT_DEFERRED') &&
        (p.status === 'OPEN' || p.status === 'ACKNOWLEDGED'),
    ).length,
    reminders_due_count: prompts.filter(p => isReminderDue(p, nowMs)).length,
    critical_count: prompts.filter(
      p => p.severity === 'CRITICAL' && (p.status === 'OPEN' || p.status === 'ACKNOWLEDGED'),
    ).length,
    job_card_created_count: prompts.filter(p => p.status === 'JOB_CARD_CREATED').length,
    resolved_count: prompts.filter(p => p.status === 'RESOLVED').length,
  }
}

export function buildSeedAdminPrompts(): AdminActionPromptRecord[] {
  const now = new Date()
  const hoursAgo = (h: number) => new Date(now.getTime() - h * 3_600_000).toISOString()
  const daysFromNow = (d: number) => new Date(now.getTime() + d * 86_400_000).toISOString()

  return [
    {
      prompt_id: 'aprm-aar-ro4040',
      dedup_key: 'fu-aar-ro4040:FILTER_CHANGE_DUE',
      asset_id: 'ASSET-AAR-DIALYSIS',
      filter_unit_id: 'fu-aar-ro4040',
      unit_name: 'RO Membrane 4040 (Dialysis Stage 2)',
      technology_type: 'RO_Membrane',
      head_type: 'AUTOMATIC',
      prompt_reason: 'FILTER_CHANGE_DUE',
      decision_action: 'REPLACE_FILTER',
      severity: 'CRITICAL',
      status: 'OPEN',
      title: 'Filter Change Due: RO Membrane 4040 (Dialysis Stage 2)',
      summary: 'Irreversible exhaustion after 2 low-recovery CIP cycles (PRI 0.31) and 4.0% remaining capacity.',
      recommended_next_step: 'Call AAR Hospital Biomedical Lead to schedule membrane replacement Job Card and reserve MEM-RO-4040 in ERPNext.',
      quick_action_type: 'CREATE_REPLACEMENT_JOB_CARD',
      quick_action_payload: {
        action: 'CREATE_REPLACEMENT_JOB_CARD',
        asset_id: 'ASSET-AAR-DIALYSIS',
        filter_unit_id: 'fu-aar-ro4040',
        erpnext_item_code: 'MEM-RO-4040',
        estimated_cost_kes: 42500,
      },
      evidence_snapshot: {
        capacity_used_pct: 96.0,
        estimated_rul_m3: 48.0,
        estimated_rul_days: 3.0,
        latest_pri_score: 0.31,
        recovery_status: 'IRREVERSIBLE_EXHAUSTION',
        latest_delta_p_bar: 1.58,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: 'MEM-RO-4040',
      },
      linked_job_card_id: null,
      follow_up_outcome: 'PENDING_CALL',
      client_feedback: '',
      next_reminder_at: hoursAgo(2),
      contact_name: 'Dr. Mercy Njoroge',
      contact_phone: '+254712340118',
      feedback_history: [],
      occurrence_count: 2,
      created_at: hoursAgo(18),
      updated_at: hoursAgo(3),
      last_notified_at: hoursAgo(3),
    },
    {
      prompt_id: 'aprm-icetic-sed5u',
      dedup_key: 'fu-icetic-sed5u:FILTER_CHANGE_WARNING',
      asset_id: 'ASSET-ICETIC-RO1000',
      filter_unit_id: 'fu-icetic-sed5u',
      unit_name: '20" Jumbo Sediment 5µ Cartridge',
      technology_type: 'Sediment_Cartridge',
      head_type: 'MANUAL',
      prompt_reason: 'FILTER_CHANGE_WARNING',
      decision_action: 'PLAN_FILTER_REPLACEMENT',
      severity: 'WARNING',
      status: 'ACKNOWLEDGED',
      title: 'Filter Replacement Soon: 20" Jumbo Sediment 5µ Cartridge',
      summary: '84.5% of rated volume consumed (93 m³ / ~6 days remaining). Terminal ΔP approaching.',
      recommended_next_step: 'Follow up with ICETIC Tala plant supervisor to confirm replacement date and stock FLT-SED-20J-5U.',
      quick_action_type: 'CREATE_REPLACEMENT_JOB_CARD',
      quick_action_payload: {
        action: 'CREATE_REPLACEMENT_JOB_CARD',
        asset_id: 'ASSET-ICETIC-RO1000',
        filter_unit_id: 'fu-icetic-sed5u',
        erpnext_item_code: 'FLT-SED-20J-5U',
        estimated_cost_kes: 14800,
      },
      evidence_snapshot: {
        capacity_used_pct: 84.5,
        estimated_rul_m3: 93.0,
        estimated_rul_days: 6.0,
        latest_delta_p_bar: 1.18,
        max_delta_p_bar: 1.5,
        replacement_part_item_code: 'FLT-SED-20J-5U',
      },
      linked_job_card_id: null,
      follow_up_outcome: 'CLIENT_DECLINED_SERVICE',
      client_feedback: 'Plant manager declined service this week due to peak bottling run; requested callback next Tuesday.',
      next_reminder_at: daysFromNow(5),
      contact_name: 'Peter Mutua (ICETIC Tala)',
      contact_phone: '+254722891044',
      feedback_history: [
        {
          recorded_at: hoursAgo(20),
          status: 'ACKNOWLEDGED',
          outcome: 'CLIENT_DECLINED_SERVICE',
          client_feedback: 'Plant manager declined service this week due to peak bottling run; requested callback next Tuesday.',
          next_reminder_at: daysFromNow(5),
          contact_name: 'Peter Mutua (ICETIC Tala)',
          contact_phone: '+254722891044',
          assigned_to: 'Purveyor Support Desk',
        },
      ],
      occurrence_count: 1,
      created_at: hoursAgo(36),
      updated_at: hoursAgo(20),
      last_notified_at: hoursAgo(20),
    },
    {
      prompt_id: 'aprm-kijani-autohead',
      dedup_key: 'fu-kijani-sand:AUTO_HEAD_SETTING_MISMATCH',
      asset_id: 'ASSET-KIJANI-UF500',
      filter_unit_id: 'fu-kijani-sand',
      unit_name: 'Multimedia Sand Vessel (Runxin Auto-Head)',
      technology_type: 'Sand_Multimedia',
      head_type: 'AUTOMATIC',
      prompt_reason: 'AUTO_HEAD_SETTING_MISMATCH',
      decision_action: 'VERIFY_AUTO_HEAD_SETTING',
      severity: 'WARNING',
      status: 'ACKNOWLEDGED',
      title: 'Auto-Head Schedule Mismatch: Multimedia Sand Vessel',
      summary: 'Configured to MONTHLY backwash but current 42 m³/day throughput requires WEEKLY regeneration.',
      recommended_next_step: 'Coordinate brief technician visit or guided operator check to update Runxin timer to WEEKLY.',
      quick_action_type: 'REVIEW_AUTO_HEAD_SCHEDULE',
      quick_action_payload: {
        action: 'REVIEW_AUTO_HEAD_SCHEDULE',
        asset_id: 'ASSET-KIJANI-UF500',
        filter_unit_id: 'fu-kijani-sand',
        configured_schedule: 'MONTHLY',
        recommended_schedule: 'WEEKLY',
        estimated_cost_kes: 8500,
      },
      evidence_snapshot: {
        capacity_used_pct: 52.0,
        estimated_rul_m3: 1440.0,
        estimated_rul_days: 34.0,
        auto_head_configured_schedule: 'MONTHLY',
        auto_head_recommended_schedule: 'WEEKLY',
        daily_throughput_m3_day: 42.0,
      },
      linked_job_card_id: null,
      follow_up_outcome: 'CLIENT_DEFERRED',
      client_feedback: 'Kijani Foods maintenance head asked to bundle timer reprogramming with next month AMC visit.',
      next_reminder_at: daysFromNow(14),
      contact_name: 'David Kiprop',
      contact_phone: '+254711509230',
      feedback_history: [
        {
          recorded_at: hoursAgo(48),
          status: 'ACKNOWLEDGED',
          outcome: 'CLIENT_DEFERRED',
          client_feedback: 'Kijani Foods maintenance head asked to bundle timer reprogramming with next month AMC visit.',
          next_reminder_at: daysFromNow(14),
          contact_name: 'David Kiprop',
          contact_phone: '+254711509230',
          assigned_to: 'Purveyor Support Desk',
        },
      ],
      occurrence_count: 1,
      created_at: hoursAgo(72),
      updated_at: hoursAgo(48),
      last_notified_at: hoursAgo(48),
    },
    {
      prompt_id: 'aprm-maziwa-meter',
      dedup_key: 'fu-maziwa-carb:METER_OR_FLOW_ANOMALY',
      asset_id: 'ASSET-MAZIWA-ATM04',
      filter_unit_id: 'fu-maziwa-carb',
      unit_name: '10" Activated Carbon Polishing Filter',
      technology_type: 'Activated_Carbon',
      head_type: 'MANUAL',
      prompt_reason: 'METER_OR_FLOW_ANOMALY',
      decision_action: 'INSPECT_METER_READING',
      severity: 'WARNING',
      status: 'OPEN',
      title: 'Meter / Flow Anomaly: 10" Activated Carbon Polishing Filter',
      summary: 'Camera capture flagged unusual negative volume delta without rollover confirmation.',
      recommended_next_step: 'Call Ruiru Milk ATM attendant to re-capture meter photo and verify totalizer digits.',
      quick_action_type: 'INSPECT_METER_READING',
      quick_action_payload: {
        action: 'INSPECT_METER_READING',
        asset_id: 'ASSET-MAZIWA-ATM04',
        filter_unit_id: 'fu-maziwa-carb',
        reading_id: 'vol-maziwa-902',
      },
      evidence_snapshot: {
        capacity_used_pct: 61.0,
        estimated_rul_m3: 195.0,
        estimated_rul_days: 22.0,
        flow_loss_pct: 18.4,
      },
      linked_job_card_id: null,
      follow_up_outcome: 'NO_ANSWER',
      client_feedback: 'Called attendant twice at 10:30 EAT — phone off. Retry afternoon shift.',
      next_reminder_at: hoursAgo(1),
      contact_name: 'Grace Wanjiku (Ruiru Hub)',
      contact_phone: '+254704318822',
      feedback_history: [
        {
          recorded_at: hoursAgo(5),
          status: 'OPEN',
          outcome: 'NO_ANSWER',
          client_feedback: 'Called attendant twice at 10:30 EAT — phone off. Retry afternoon shift.',
          next_reminder_at: hoursAgo(1),
          contact_name: 'Grace Wanjiku (Ruiru Hub)',
          contact_phone: '+254704318822',
          assigned_to: 'Purveyor Support Desk',
        },
      ],
      occurrence_count: 1,
      created_at: hoursAgo(9),
      updated_at: hoursAgo(5),
      last_notified_at: hoursAgo(5),
    },
  ]
}

// ---------------------------------------------------------------------------
// Persisted Job Card Quotations & Follow-Up Expiry Tracking
// ---------------------------------------------------------------------------

export type QuotePrintingMode = 'ITEMIZED' | 'PRICE_SENSITIVE_CLIENTS'

export type QuoteFollowUpStatus =
  | 'SENT'
  | 'FOLLOW_UP_ACTIVE'
  | 'APPROVED_LPO'
  | 'DECLINED'
  | 'EXPIRED'
  | 'CONVERTED_INVOICE'

export type QuoteFollowUpOutcome =
  | 'PENDING_CALL'
  | 'CALLED_NO_ANSWER'
  | 'AWAITING_LPO'
  | 'PRICE_NEGOTIATION'
  | 'CLIENT_DEFERRED'
  | 'CLIENT_APPROVED'
  | 'CLIENT_DECLINED'

export interface QuoteFeedbackHistoryEntry {
  logged_at_utc: string
  status: string
  outcome: string
  lpo_number?: string
  feedback: string
  contact_name?: string
  contact_phone?: string
  next_reminder_at?: string | null
}

export interface PersistedQuoteRecord {
  quote_id: string
  quote_number: string
  job_card_id: string | null
  job_card_no: string | null
  asset_id: string | null
  asset_name: string
  customer_name: string
  erpnext_customer_id: string | null
  site_name: string | null
  site_location: string | null
  job_type: string
  printing_mode: QuotePrintingMode | string
  subtotal_kes: number
  tax_rate_pct: number
  tax_amount_kes: number
  discount_kes: number
  grand_total_kes: number
  valid_days: number
  issued_at: string
  valid_until: string
  lpo_number: string
  status: QuoteFollowUpStatus | string
  effective_status: QuoteFollowUpStatus | string
  follow_up_outcome: QuoteFollowUpOutcome | string
  client_feedback: string
  next_reminder_at: string | null
  contact_name: string
  contact_phone: string
  feedback_history: QuoteFeedbackHistoryEntry[]
  days_until_expiry: number
  is_expired: boolean
  is_expiring_soon: boolean
  is_reminder_due: boolean
  created_at: string
  updated_at: string
}

export interface PersistedQuotesSummary {
  total: number
  active_count: number
  expiring_soon_count: number
  expired_count: number
  approved_count: number
  declined_count: number
  reminders_due_count: number
  active_pipeline_kes: number
}

export interface PersistedQuotesResponse {
  data_source: 'live' | 'preview'
  quotes: PersistedQuoteRecord[]
  summary: PersistedQuotesSummary
  server_time_utc: string
}

export const QUOTE_STATUS_OPTIONS: { label: string; value: QuoteFollowUpStatus }[] = [
  { label: 'Sent to Client', value: 'SENT' },
  { label: 'Follow-Up Active', value: 'FOLLOW_UP_ACTIVE' },
  { label: 'Approved (LPO Received)', value: 'APPROVED_LPO' },
  { label: 'Converted to Invoice', value: 'CONVERTED_INVOICE' },
  { label: 'Declined by Client', value: 'DECLINED' },
  { label: 'Expired', value: 'EXPIRED' },
]

export const QUOTE_OUTCOME_OPTIONS: { label: string; value: QuoteFollowUpOutcome }[] = [
  { label: 'Pending Initial Call', value: 'PENDING_CALL' },
  { label: 'Awaiting Client LPO', value: 'AWAITING_LPO' },
  { label: 'Price / Discount Negotiation', value: 'PRICE_NEGOTIATION' },
  { label: 'Client Deferred (Call Back)', value: 'CLIENT_DEFERRED' },
  { label: 'Called — No Answer', value: 'CALLED_NO_ANSWER' },
  { label: 'Client Approved Quote', value: 'CLIENT_APPROVED' },
  { label: 'Client Declined Quote', value: 'CLIENT_DECLINED' },
]

export function formatQuotePrintingModeLabel(mode: string | null | undefined): string {
  return mode === 'PRICE_SENSITIVE_CLIENTS' ? 'Price-Sensitive Clients' : 'Standard Itemized'
}

export function formatQuoteStatusLabel(status: string | null | undefined): string {
  switch (status) {
    case 'SENT':
      return 'Sent'
    case 'FOLLOW_UP_ACTIVE':
      return 'Follow-Up Active'
    case 'APPROVED_LPO':
      return 'Approved (LPO)'
    case 'CONVERTED_INVOICE':
      return 'Invoiced'
    case 'DECLINED':
      return 'Declined'
    case 'EXPIRED':
      return 'Expired'
    default:
      return (status || 'Sent').replaceAll('_', ' ')
  }
}

export function formatQuoteOutcomeLabel(outcome: string | null | undefined): string {
  switch (outcome) {
    case 'AWAITING_LPO':
      return 'Awaiting LPO'
    case 'PRICE_NEGOTIATION':
      return 'Price Negotiation'
    case 'CLIENT_DEFERRED':
      return 'Deferred'
    case 'CALLED_NO_ANSWER':
      return 'No Answer'
    case 'CLIENT_APPROVED':
      return 'Approved'
    case 'CLIENT_DECLINED':
      return 'Declined'
    default:
      return 'Pending Call'
  }
}

export function formatQuoteDateShort(iso: string | null | undefined): string {
  if (!iso) return '—'
  const dt = new Date(iso)
  if (Number.isNaN(dt.getTime())) return iso
  return new Intl.DateTimeFormat('en-GB', {
    day: '2-digit',
    month: 'short',
    year: 'numeric',
  }).format(dt)
}

export function formatQuoteExpiryBadge(quote: Pick<PersistedQuoteRecord, 'valid_until' | 'days_until_expiry' | 'is_expired' | 'is_expiring_soon' | 'status' | 'effective_status'>): {
  label: string
  color: 'error' | 'warning' | 'success' | 'info' | 'neutral'
} {
  const shortDate = formatQuoteDateShort(quote.valid_until)
  if (quote.status === 'APPROVED_LPO' || quote.status === 'CONVERTED_INVOICE') {
    return { label: `Approved · Valid to ${shortDate}`, color: 'success' }
  }
  if (quote.status === 'DECLINED') {
    return { label: `Declined · Expired ${shortDate}`, color: 'neutral' }
  }
  if (quote.is_expired || quote.effective_status === 'EXPIRED') {
    const overdueDays = Math.max(1, Math.abs(quote.days_until_expiry || 0))
    return { label: `Expired ${overdueDays}d ago · ${shortDate}`, color: 'error' }
  }
  if (quote.is_expiring_soon || quote.days_until_expiry <= 3) {
    const d = Math.max(0, quote.days_until_expiry)
    return { label: d === 0 ? `Expires today · ${shortDate}` : `Expiring in ${d}d · ${shortDate}`, color: 'warning' }
  }
  return { label: `Expires in ${quote.days_until_expiry}d · ${shortDate}`, color: 'info' }
}

export function computeQuotesSummary(quotes: PersistedQuoteRecord[]): PersistedQuotesSummary {
  const openQuotes = quotes.filter(q => q.status === 'SENT' || q.status === 'FOLLOW_UP_ACTIVE')
  return {
    total: quotes.length,
    active_count: openQuotes.filter(q => !q.is_expired).length,
    expiring_soon_count: openQuotes.filter(q => q.is_expiring_soon && !q.is_expired).length,
    expired_count: quotes.filter(q => q.effective_status === 'EXPIRED').length,
    approved_count: quotes.filter(q => q.status === 'APPROVED_LPO' || q.status === 'CONVERTED_INVOICE').length,
    declined_count: quotes.filter(q => q.status === 'DECLINED').length,
    reminders_due_count: quotes.filter(q => q.is_reminder_due).length,
    active_pipeline_kes: Math.round(
      openQuotes
        .filter(q => !q.is_expired)
        .reduce((acc, q) => acc + (Number(q.grand_total_kes) || 0), 0) * 100,
    ) / 100,
  }
}

// ---------------------------------------------------------------------------
// Legacy Client & Service History Registry (Previous App JSON Integration)
// ---------------------------------------------------------------------------

export type LegacyFollowUpStatus =
  | 'OPEN'
  | 'FOLLOW_UP_ACTIVE'
  | 'DEFERRED'
  | 'DECLINED'
  | 'JOB_CARD_CREATED'
  | 'RESOLVED'

export type LegacyFollowUpOutcome =
  | 'PENDING_CALL'
  | 'CALLED_NO_ANSWER'
  | 'CLIENT_DEFERRED'
  | 'CLIENT_DECLINED_SERVICE'
  | 'QUOTE_REQUESTED'
  | 'SERVICE_APPROVED'
  | 'WRONG_OR_MISSING_CONTACT'

export interface LegacyServiceRecord {
  record_id: string
  legacy_client_id: string
  source_service_id: string
  service_date: string | null
  due_date: string | null
  raw_service_date: string
  raw_due_date: string
  date_repaired: boolean
  date_repair_note: string
  components_changed: string
  last_service_done: string
  machine_report: string
  extracted_telemetry: Record<string, any>
  total_amount: number
  amount_paid: number
  amount_due: number
  payment_status: string
}

export interface LegacyFeedbackHistoryEntry {
  recorded_at: string
  status: string
  outcome: string
  client_feedback: string
  next_reminder_at?: string | null
  contact_name?: string
  contact_phone?: string
  assigned_to?: string
}

export interface LegacyClientRecord {
  legacy_client_id: string
  source_exported_at: string | null
  source_user_id: string
  client_name: string
  contact_name: string
  primary_phone: string
  secondary_phone: string
  raw_phone: string
  site_location: string
  raw_machine_type: string
  normalized_system_type: string
  capacity_lph: number | null
  duplicate_group_key: string
  duplicate_group_size: number
  is_potential_duplicate: boolean
  latest_service_date: string | null
  next_due_date: string | null
  days_until_due: number | null
  due_bucket: 'OVERDUE' | 'DUE_SOON' | 'UPCOMING' | 'NO_DUE_DATE'
  is_overdue: boolean
  is_due_soon: boolean
  is_reminder_due: boolean
  latest_service_summary: string
  latest_machine_report: string
  open_recommendation_text: string
  has_open_fault: boolean
  pending_balance_kes: number
  service_count: number
  data_quality_flags: string[]
  follow_up_status: LegacyFollowUpStatus | string
  follow_up_outcome: LegacyFollowUpOutcome | string
  client_feedback: string
  next_reminder_at: string | null
  feedback_history: LegacyFeedbackHistoryEntry[]
  linked_job_card_id: string | null
  linked_job_card_no: string | null
  promoted_asset_id: string | null
  services: LegacyServiceRecord[]
  imported_at: string
  updated_at: string
}

export interface LegacyClientsSummary {
  total: number
  total_services: number
  overdue_count: number
  due_soon_count: number
  open_fault_count: number
  duplicate_rows_count: number
  duplicate_groups_count: number
  missing_contact_or_location_count: number
  pending_balance_count: number
  pending_balance_total_kes: number
  reminders_due_count: number
  dispatched_count: number
}

export interface LegacyClientsResponse {
  data_source: 'live' | 'preview'
  clients: LegacyClientRecord[]
  summary: LegacyClientsSummary
  server_time_utc: string
}

export interface LegacyImportPreviewResponse {
  exported_at: string | null
  new_records_count: number
  existing_records_count: number
  repaired_dates_count: number
  summary: LegacyClientsSummary
  duplicate_groups: Array<{
    duplicate_group_key: string
    client_name: string
    site_location: string
    machine_type: string
    count: number
  }>
  flagged_samples: Array<Record<string, any>>
  server_time_utc: string
}

export const LEGACY_FOLLOW_UP_STATUS_OPTIONS: { label: string; value: LegacyFollowUpStatus }[] = [
  { label: 'Open / Needs Call', value: 'OPEN' },
  { label: 'Follow-Up Active', value: 'FOLLOW_UP_ACTIVE' },
  { label: 'Client Deferred (Reminder Set)', value: 'DEFERRED' },
  { label: 'Client Declined Service', value: 'DECLINED' },
  { label: 'Job Card Dispatched', value: 'JOB_CARD_CREATED' },
  { label: 'Resolved / Closed', value: 'RESOLVED' },
]

export const LEGACY_FOLLOW_UP_OUTCOME_OPTIONS: { label: string; value: LegacyFollowUpOutcome }[] = [
  { label: 'Pending Initial Call', value: 'PENDING_CALL' },
  { label: 'Client Approved — Ready for Job Card', value: 'SERVICE_APPROVED' },
  { label: 'Client Requested Quotation First', value: 'QUOTE_REQUESTED' },
  { label: 'Client Deferred (Call Back Later)', value: 'CLIENT_DEFERRED' },
  { label: 'Client Declined Service', value: 'CLIENT_DECLINED_SERVICE' },
  { label: 'Called — No Answer', value: 'CALLED_NO_ANSWER' },
  { label: 'Wrong or Missing Contact Number', value: 'WRONG_OR_MISSING_CONTACT' },
]

export const LEGACY_SYSTEM_TYPE_OPTIONS = [
  'RO Plant',
  'Dialysis RO Plant',
  'UF System',
  'Milk ATM',
  'Vending & Filling Station',
  'Salad ATM',
  'Pasteurizer',
  'Bottle Rinser',
  'Water Purifier',
  'Custom System',
]

export function emptyLegacyClientsSummary(): LegacyClientsSummary {
  return {
    total: 0,
    total_services: 0,
    overdue_count: 0,
    due_soon_count: 0,
    open_fault_count: 0,
    duplicate_rows_count: 0,
    duplicate_groups_count: 0,
    missing_contact_or_location_count: 0,
    pending_balance_count: 0,
    pending_balance_total_kes: 0,
    reminders_due_count: 0,
    dispatched_count: 0,
  }
}

export function formatLegacyDueBadge(client: Pick<LegacyClientRecord, 'next_due_date' | 'days_until_due' | 'due_bucket' | 'follow_up_status'>): {
  label: string
  color: 'error' | 'warning' | 'success' | 'info' | 'neutral'
} {
  if (client.follow_up_status === 'JOB_CARD_CREATED') {
    return { label: 'Job Card Dispatched', color: 'success' }
  }
  if (client.follow_up_status === 'RESOLVED') {
    return { label: 'Resolved', color: 'neutral' }
  }
  const shortDate = formatQuoteDateShort(client.next_due_date)
  if (client.due_bucket === 'OVERDUE' && client.days_until_due !== null) {
    const overdue = Math.max(1, Math.abs(client.days_until_due))
    return { label: `Overdue ${overdue}d · ${shortDate}`, color: 'error' }
  }
  if (client.due_bucket === 'DUE_SOON' && client.days_until_due !== null) {
    const d = Math.max(0, client.days_until_due)
    return { label: d === 0 ? `Due Today · ${shortDate}` : `Due in ${d}d · ${shortDate}`, color: 'warning' }
  }
  if (client.due_bucket === 'UPCOMING' && client.days_until_due !== null) {
    return { label: `Due in ${client.days_until_due}d · ${shortDate}`, color: 'info' }
  }
  return { label: 'No Due Date', color: 'neutral' }
}

export function formatLegacyFlagLabel(flag: string): string {
  switch (flag) {
    case 'POTENTIAL_DUPLICATE':
      return 'Potential Duplicate'
    case 'MISSING_PHONE':
      return 'Missing Phone'
    case 'INVALID_PHONE_FORMAT':
      return 'Check Phone Format'
    case 'MISSING_LOCATION':
      return 'Missing Location'
    case 'MISSING_MACHINE_TYPE':
      return 'Check Machine Type'
    case 'DATE_AUTO_REPAIRED':
      return 'Date Auto-Repaired'
    case 'OPEN_FAULT_REPORT':
      return 'Open Fault / Rec'
    case 'PENDING_BALANCE':
      return 'Pending Balance'
    case 'PAYMENT_STATUS_CONFLICT':
      return 'Payment Status Mismatch'
    default:
      return flag.replaceAll('_', ' ')
  }
}


