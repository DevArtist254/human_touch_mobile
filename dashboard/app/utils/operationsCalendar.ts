export type CalendarFilterCategory = 'ALL' | 'TECH_WORK' | 'OPERATOR_LOGS' | 'ALERTS_FOLLOWUPS'

export type CalendarEventCategory =
  | 'TECH_JOB_CARD'
  | 'OPERATOR_VOLUME_CAPTURE'
  | 'BACKWASH_RECORD'
  | 'AUTO_HEAD_CHECK'
  | 'ADMIN_PROMPT_OR_CALL'

export type CalendarSyncFlag =
  | 'Verified'
  | 'Offline_Synced'
  | 'Clock_Skew_Flagged'
  | 'Geo_Mismatch_Flagged'

export interface CalendarDaySummary {
  date: string
  tech_jobs_completed_count: number
  tech_jobs_scheduled_count: number
  total_tech_active_hours: number
  operator_volume_logs_count: number
  total_delta_volume_m3: number
  backwash_events_count: number
  auto_head_checks_completed: number
  alerts_and_calls_due_count: number
  compliance_gap_flag: boolean
}

export interface CalendarEventItem {
  event_id: string
  event_category: CalendarEventCategory
  asset_id: string
  asset_name: string
  site_name: string
  system_type: string
  actor_name: string
  actor_role: string
  occurred_at: string
  server_received_at: string | null
  sync_flag: CalendarSyncFlag | string
  title: string
  summary_metrics: string
  thumbnail_url: string | null
  linked_record_id: string
  billable_total: number | null
}

export interface CalendarSummaryResponse {
  data_source: 'live' | 'preview'
  start_date: string
  end_date: string
  viewer_role: string
  scoped_asset_id: string | null
  billing_visible: boolean
  day_summaries: CalendarDaySummary[]
  events_by_date: Record<string, CalendarEventItem[]>
  events: CalendarEventItem[]
  server_time_utc: string
}

export const CALENDAR_FILTER_OPTIONS: Array<{ value: CalendarFilterCategory; label: string }> = [
  { value: 'ALL', label: 'All Activity' },
  { value: 'TECH_WORK', label: 'Technician Job Cards' },
  { value: 'OPERATOR_LOGS', label: 'Operator Logs & Backwash' },
  { value: 'ALERTS_FOLLOWUPS', label: 'Maintenance Prompts & Callbacks' },
]

export const EVENT_CATEGORY_META: Record<
  CalendarEventCategory,
  { label: string; dotClass: string; badgeClass: string; icon: string }
> = {
  TECH_JOB_CARD: {
    label: 'Technician Job Card',
    dotClass: 'bg-sky-500',
    badgeClass: 'border-sky-200 bg-sky-50 text-sky-700',
    icon: 'i-lucide-wrench',
  },
  OPERATOR_VOLUME_CAPTURE: {
    label: 'Volume Capture (m³)',
    dotClass: 'bg-emerald-500',
    badgeClass: 'border-emerald-200 bg-emerald-50 text-emerald-700',
    icon: 'i-lucide-gauge',
  },
  BACKWASH_RECORD: {
    label: 'Backwash / CIP Cycle',
    dotClass: 'bg-teal-500',
    badgeClass: 'border-teal-200 bg-teal-50 text-teal-700',
    icon: 'i-lucide-droplets',
  },
  AUTO_HEAD_CHECK: {
    label: 'Auto-Head Check',
    dotClass: 'bg-indigo-500',
    badgeClass: 'border-indigo-200 bg-indigo-50 text-indigo-700',
    icon: 'i-lucide-cpu',
  },
  ADMIN_PROMPT_OR_CALL: {
    label: 'Prompt / Follow-Up Call',
    dotClass: 'bg-amber-500',
    badgeClass: 'border-amber-200 bg-amber-50 text-amber-800',
    icon: 'i-lucide-bell-ring',
  },
}

export function formatCalendarKes(value: number | null | undefined): string {
  if (value === null || value === undefined || !Number.isFinite(Number(value))) return '—'
  return `KES ${Math.round(Number(value)).toLocaleString('en-KE')}`
}

export function formatCalendarTime(iso: string | null | undefined): string {
  if (!iso) return '—'
  const dt = new Date(iso)
  if (Number.isNaN(dt.getTime())) return iso
  return new Intl.DateTimeFormat('en-GB', {
    hour: '2-digit',
    minute: '2-digit',
  }).format(dt)
}

export function formatCalendarDateTime(iso: string | null | undefined): string {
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

export function formatCalendarDayLabel(dateIso: string): string {
  const dt = new Date(`${dateIso.slice(0, 10)}T00:00:00Z`)
  if (Number.isNaN(dt.getTime())) return dateIso
  return new Intl.DateTimeFormat('en-GB', {
    weekday: 'short',
    day: 'numeric',
    month: 'short',
    timeZone: 'UTC',
  }).format(dt)
}

export function toIsoDate(date: Date): string {
  return date.toISOString().slice(0, 10)
}

export function addDaysIso(dateIso: string, deltaDays: number): string {
  const dt = new Date(`${dateIso.slice(0, 10)}T00:00:00Z`)
  dt.setUTCDate(dt.getUTCDate() + deltaDays)
  return toIsoDate(dt)
}

export function getWeekBounds(anchorDateIso: string): { startDate: string; endDate: string; dates: string[] } {
  const dt = new Date(`${anchorDateIso.slice(0, 10)}T00:00:00Z`)
  const day = dt.getUTCDay() // 0 Sun .. 6 Sat
  const diffToMon = day === 0 ? -6 : 1 - day
  dt.setUTCDate(dt.getUTCDate() + diffToMon)
  const startDate = toIsoDate(dt)
  const dates = Array.from({ length: 7 }, (_, i) => addDaysIso(startDate, i))
  return { startDate, endDate: dates[6]!, dates }
}

export function getMonthBounds(anchorDateIso: string): { startDate: string; endDate: string; dates: string[] } {
  const dt = new Date(`${anchorDateIso.slice(0, 10)}T00:00:00Z`)
  const year = dt.getUTCFullYear()
  const month = dt.getUTCMonth()
  const first = new Date(Date.UTC(year, month, 1))
  const last = new Date(Date.UTC(year, month + 1, 0))
  const dates: string[] = []
  const cursor = new Date(first)
  while (cursor <= last) {
    dates.push(toIsoDate(cursor))
    cursor.setUTCDate(cursor.getUTCDate() + 1)
  }
  return { startDate: toIsoDate(first), endDate: toIsoDate(last), dates }
}

export function computeCalendarRollupTotals(
  daySummaries: CalendarDaySummary[],
  events: CalendarEventItem[],
) {
  let jobsCompleted = 0
  let jobsScheduled = 0
  let activeHours = 0
  let volumeLogs = 0
  let deltaVolumeM3 = 0
  let backwashEvents = 0
  let autoHeadChecks = 0
  let alertsDue = 0
  let complianceGapDays = 0

  for (const d of daySummaries) {
    jobsCompleted += d.tech_jobs_completed_count
    jobsScheduled += d.tech_jobs_scheduled_count
    activeHours += d.total_tech_active_hours
    volumeLogs += d.operator_volume_logs_count
    deltaVolumeM3 += d.total_delta_volume_m3
    backwashEvents += d.backwash_events_count
    autoHeadChecks += d.auto_head_checks_completed
    alertsDue += d.alerts_and_calls_due_count
    if (d.compliance_gap_flag) complianceGapDays += 1
  }

  const totalBillableKes = events.reduce((acc, ev) => acc + Number(ev.billable_total || 0), 0)
  const flaggedEvents = events.filter(
    ev => ev.sync_flag === 'Clock_Skew_Flagged' || ev.sync_flag === 'Geo_Mismatch_Flagged',
  ).length

  return {
    jobsCompleted,
    jobsScheduled,
    activeHours: Math.round(activeHours * 100) / 100,
    volumeLogs,
    deltaVolumeM3: Math.round(deltaVolumeM3 * 100) / 100,
    backwashEvents,
    autoHeadChecks,
    alertsDue,
    complianceGapDays,
    totalBillableKes,
    flaggedEvents,
  }
}

export interface CalendarQueryFilters {
  asset_id?: string
  site_id?: string
  technician_id?: string
  system_type?: string
  event_category?: CalendarFilterCategory
}

export function buildSeedCalendarSummary(
  startDate: string,
  endDate: string,
  filters: CalendarQueryFilters = {},
): CalendarSummaryResponse {
  const daySummaries: CalendarDaySummary[] = []
  const eventsByDate: Record<string, CalendarEventItem[]> = {}
  const dates: string[] = []

  let cursor = startDate.slice(0, 10)
  const endIso = endDate.slice(0, 10)
  let guard = 0
  while (cursor <= endIso && guard < 94) {
    dates.push(cursor)
    daySummaries.push({
      date: cursor,
      tech_jobs_completed_count: 0,
      tech_jobs_scheduled_count: 0,
      total_tech_active_hours: 0,
      operator_volume_logs_count: 0,
      total_delta_volume_m3: 0,
      backwash_events_count: 0,
      auto_head_checks_completed: 0,
      alerts_and_calls_due_count: 0,
      compliance_gap_flag: false,
    })
    eventsByDate[cursor] = []
    cursor = addDaysIso(cursor, 1)
    guard += 1
  }

  const pickDate = (offset: number) => dates[Math.min(Math.max(offset, 0), Math.max(dates.length - 1, 0))] || startDate
  const d0 = pickDate(0)
  const d1 = pickDate(1)
  const d2 = pickDate(2)
  const d3 = pickDate(3)
  const d4 = pickDate(4)
  const d5 = pickDate(5)

  const seedEvents: CalendarEventItem[] = [
    {
      event_id: 'cal-jc-264',
      event_category: 'TECH_JOB_CARD',
      asset_id: 'ASSET-ICETIC-RO1000',
      asset_name: 'ASSET-ICETIC-RO1000 (ICETIC TALA)',
      site_name: 'ICETIC Tala Plant · Machakos',
      system_type: 'RO Water Plant - Bottling',
      actor_name: 'tech-01',
      actor_role: 'Technician',
      occurred_at: `${d0}T09:15:00Z`,
      server_received_at: `${d0}T09:16:00Z`,
      sync_flag: 'Verified',
      title: 'Quarterly Preventive Service (Completed)',
      summary_metrics: 'JC-2026-0264 • 4.00 hrs active • 2 task(s) • 3 part(s)',
      thumbnail_url: null,
      linked_record_id: 'jc-seed-264',
      billable_total: 62000,
    },
    {
      event_id: 'cal-vol-401',
      event_category: 'OPERATOR_VOLUME_CAPTURE',
      asset_id: 'ASSET-ICETIC-RO1000',
      asset_name: 'ASSET-ICETIC-RO1000 (ICETIC TALA)',
      site_name: 'ICETIC Tala Plant · Machakos',
      system_type: 'RO Water Plant - Bottling',
      actor_name: '+254712345678',
      actor_role: 'Operator',
      occurred_at: `${d0}T14:00:00Z`,
      server_received_at: `${d0}T14:01:00Z`,
      sync_flag: 'Verified',
      title: 'Volume Capture (Permeate Flowmeter #1)',
      summary_metrics: 'Meter: 1482.50 m³ (+18.40 m³) • Q: 1.02 m³/h',
      thumbnail_url: null,
      linked_record_id: 'vol-401',
      billable_total: null,
    },
    {
      event_id: 'cal-prm-101',
      event_category: 'ADMIN_PROMPT_OR_CALL',
      asset_id: 'ASSET-AAR-DIALYSIS',
      asset_name: 'ASSET-AAR-DIALYSIS — Stage-2 RO 4040 Membrane',
      site_name: 'AAR Dialysis Wing · Kiambu Rd',
      system_type: 'RO Water Plant - Haemodialysis',
      actor_name: 'Purveyor Decision Engine',
      actor_role: 'Admin',
      occurred_at: `${d1}T08:30:00Z`,
      server_received_at: `${d1}T08:30:00Z`,
      sync_flag: 'Verified',
      title: '[CRITICAL] Filter Change Due — ΔP 1.65 bar exceeded',
      summary_metrics: 'Terminal ΔP threshold breached on Stage-2 RO membrane. Schedule replacement call.',
      thumbnail_url: null,
      linked_record_id: 'prm-aar-01',
      billable_total: null,
    },
    {
      event_id: 'cal-cyc-301',
      event_category: 'BACKWASH_RECORD',
      asset_id: 'ASSET-KIJANI-UF500',
      asset_name: 'ASSET-KIJANI-UF500 — Sand Multimedia Vessel',
      site_name: 'Kijani Foods · Nakuru',
      system_type: 'UF System',
      actor_name: '+254704318822',
      actor_role: 'Operator',
      occurred_at: `${d1}T11:20:00Z`,
      server_received_at: `${d1}T11:20:00Z`,
      sync_flag: 'Verified',
      title: 'Backwash (Sand Multimedia Vessel)',
      summary_metrics: 'MANUAL Head • PRI 0.91 (HEALTHY)',
      thumbnail_url: null,
      linked_record_id: 'cyc-301',
      billable_total: null,
    },
    {
      event_id: 'cal-jc-108',
      event_category: 'TECH_JOB_CARD',
      asset_id: 'ASSET-AAR-DIALYSIS',
      asset_name: 'ASSET-AAR-DIALYSIS (AAR Hospital)',
      site_name: 'AAR Dialysis Wing · Kiambu Rd',
      system_type: 'RO Water Plant - Haemodialysis',
      actor_name: 'tech-01',
      actor_role: 'Technician',
      occurred_at: `${d2}T10:00:00Z`,
      server_received_at: `${d2}T10:25:00Z`,
      sync_flag: 'Offline_Synced',
      title: 'Filter Replacement (Pending Client Approval)',
      summary_metrics: 'JC-2026-0108 • 3.50 hrs active • 1 task(s) • 1 part(s)',
      thumbnail_url: null,
      linked_record_id: 'jc-seed-108',
      billable_total: 77700,
    },
    {
      event_id: 'cal-cyc-302',
      event_category: 'AUTO_HEAD_CHECK',
      asset_id: 'ASSET-MAZIWA-ATM04',
      asset_name: 'ASSET-MAZIWA-ATM04 — Carbon Vessel Auto-Head',
      site_name: 'Ruiru Dairy Processing · Kiambu',
      system_type: 'Milk ATM / Milk Processing',
      actor_name: 'tech-03',
      actor_role: 'Technician',
      occurred_at: `${d3}T09:45:00Z`,
      server_received_at: `${d3}T09:45:00Z`,
      sync_flag: 'Verified',
      title: 'Auto-Head Check (Carbon Vessel Auto-Head)',
      summary_metrics: 'EVERY-3-DAYS Auto-Head Check: Verified',
      thumbnail_url: null,
      linked_record_id: 'cyc-302',
      billable_total: null,
    },
    {
      event_id: 'cal-rem-204',
      event_category: 'ADMIN_PROMPT_OR_CALL',
      asset_id: 'ASSET-KIJANI-UF500',
      asset_name: 'ASSET-KIJANI-UF500 — UF Hollow Fibre Module',
      site_name: 'Kijani Foods · Nakuru',
      system_type: 'UF System',
      actor_name: 'David Otieno (Operations Lead)',
      actor_role: 'Admin',
      occurred_at: `${d4}T10:00:00Z`,
      server_received_at: `${d4}T10:00:00Z`,
      sync_flag: 'Verified',
      title: 'Follow-Up Reminder (DEFERRED TO LATER DATE): UF Hollow Fibre Module',
      summary_metrics: 'Client requested callback after end-of-month budget approval for KES 44,000 service.',
      thumbnail_url: null,
      linked_record_id: 'prm-kijani-02',
      billable_total: null,
    },
    {
      event_id: 'cal-vol-402',
      event_category: 'OPERATOR_VOLUME_CAPTURE',
      asset_id: 'ASSET-MAZIWA-ATM04',
      asset_name: 'ASSET-MAZIWA-ATM04 (Maziwa Fresh)',
      site_name: 'Ruiru Dairy Processing · Kiambu',
      system_type: 'Milk ATM / Milk Processing',
      actor_name: '+254722198341',
      actor_role: 'Operator',
      occurred_at: `${d5}T15:30:00Z`,
      server_received_at: `${d5}T15:31:00Z`,
      sync_flag: 'Clock_Skew_Flagged',
      title: 'Volume Capture (Pasteurizer Feed Meter)',
      summary_metrics: 'Meter: 612.80 m³ (+11.20 m³) • Q: 0.78 m³/h',
      thumbnail_url: null,
      linked_record_id: 'vol-402',
      billable_total: null,
    },
  ]

  const cat = filters.event_category || 'ALL'
  const matchesCat = (ev: CalendarEventItem) => {
    if (cat === 'ALL') return true
    if (cat === 'TECH_WORK') return ev.event_category === 'TECH_JOB_CARD' || ev.event_category === 'BACKWASH_RECORD'
    if (cat === 'OPERATOR_LOGS') {
      return (
        ev.event_category === 'OPERATOR_VOLUME_CAPTURE' ||
        ev.event_category === 'BACKWASH_RECORD' ||
        ev.event_category === 'AUTO_HEAD_CHECK'
      )
    }
    if (cat === 'ALERTS_FOLLOWUPS') return ev.event_category === 'ADMIN_PROMPT_OR_CALL'
    return true
  }

  const bucketByDate = new Map(daySummaries.map(d => [d.date, d]))
  const filteredEvents = seedEvents.filter((ev) => {
    if (!matchesCat(ev)) return false
    if (filters.asset_id && ev.asset_id !== filters.asset_id) return false
    if (filters.site_id && !ev.site_name.toLowerCase().includes(filters.site_id.toLowerCase())) return false
    if (filters.technician_id && ev.actor_name !== filters.technician_id) return false
    if (filters.system_type && !ev.system_type.toLowerCase().includes(filters.system_type.toLowerCase())) return false
    return bucketByDate.has(ev.occurred_at.slice(0, 10))
  })

  for (const ev of filteredEvents) {
    const dStr = ev.occurred_at.slice(0, 10)
    const bucket = bucketByDate.get(dStr)
    if (!bucket) continue
    eventsByDate[dStr]?.push(ev)

    if (ev.event_category === 'TECH_JOB_CARD') {
      if (ev.title.includes('Completed')) bucket.tech_jobs_completed_count += 1
      else bucket.tech_jobs_scheduled_count += 1
      const hrsMatch = ev.summary_metrics.match(/([\d.]+)\s*hrs/)
      if (hrsMatch) bucket.total_tech_active_hours = Math.round((bucket.total_tech_active_hours + Number(hrsMatch[1])) * 100) / 100
    } else if (ev.event_category === 'OPERATOR_VOLUME_CAPTURE') {
      bucket.operator_volume_logs_count += 1
      const volMatch = ev.summary_metrics.match(/\+([\d.]+)\s*m³/)
      if (volMatch) bucket.total_delta_volume_m3 = Math.round((bucket.total_delta_volume_m3 + Number(volMatch[1])) * 100) / 100
      if (ev.sync_flag !== 'Verified') bucket.compliance_gap_flag = true
    } else if (ev.event_category === 'BACKWASH_RECORD') {
      bucket.backwash_events_count += 1
    } else if (ev.event_category === 'AUTO_HEAD_CHECK') {
      bucket.auto_head_checks_completed += 1
    } else if (ev.event_category === 'ADMIN_PROMPT_OR_CALL') {
      bucket.alerts_and_calls_due_count += 1
      if (ev.title.includes('CRITICAL')) bucket.compliance_gap_flag = true
    }
  }

  return {
    data_source: 'preview',
    start_date: startDate,
    end_date: endDate,
    viewer_role: 'Admin',
    scoped_asset_id: null,
    billing_visible: true,
    day_summaries: daySummaries,
    events_by_date: eventsByDate,
    events: filteredEvents.sort((a, b) => a.occurred_at.localeCompare(b.occurred_at)),
    server_time_utc: new Date().toISOString(),
  }
}
