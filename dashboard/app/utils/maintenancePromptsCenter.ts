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
