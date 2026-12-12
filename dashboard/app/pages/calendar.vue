<script setup lang="ts">
import {
  CALENDAR_FILTER_OPTIONS,
  EVENT_CATEGORY_META,
  addDaysIso,
  computeCalendarRollupTotals,
  formatCalendarDateTime,
  formatCalendarDayLabel,
  formatCalendarKes,
  formatCalendarTime,
  getMonthBounds,
  getWeekBounds,
  toIsoDate,
  type CalendarDaySummary,
  type CalendarEventItem,
  type CalendarFilterCategory,
  type CalendarSummaryResponse,
} from '~/utils/operationsCalendar'

type CalendarViewMode = 'week' | 'month' | 'agenda'

// --- View & Navigation State ---
const todayIso = toIsoDate(new Date())
const anchorDate = ref(todayIso)
const viewMode = ref<CalendarViewMode>('week')
const categoryFilter = ref<CalendarFilterCategory>('ALL')
const assetFilter = ref('ALL')
const technicianFilter = ref('ALL')
const searchQuery = ref('')

// --- Live Data State ---
const loading = ref(false)
const scheduling = ref(false)
const dataSource = ref<'live' | 'preview'>('preview')
const viewerRole = ref('Admin')
const billingVisible = ref(true)
const scopedAssetId = ref<string | null>(null)
const daySummaries = ref<CalendarDaySummary[]>([])
const eventsByDate = ref<Record<string, CalendarEventItem[]>>({})
const events = ref<CalendarEventItem[]>([])

// --- Modals ---
const selectedEvent = ref<CalendarEventItem | null>(null)
const detailModalOpen = computed({
  get: () => selectedEvent.value !== null,
  set: (val: boolean) => {
    if (!val) selectedEvent.value = null
  },
})

const { activeTechnicians, defaultTechnicianId } = useLiveTechnicians()
const scheduleModalOpen = ref(false)
const scheduleForm = reactive({
  asset_id: '',
  client_name: '',
  site_name: '',
  site_location: '',
  system_type: 'RO Plant',
  job_type: 'Quarterly Preventive Service',
  urgency: 'Normal',
  assigned_technician: '',
  scheduled_date: todayIso,
  scheduled_time: '09:00',
  estimated_active_hours: 3,
  hourly_labor_rate: 3500,
  transport_flat_kes: 5500,
  notes: '',
})

watch(defaultTechnicianId, (val) => {
  if (val && !scheduleForm.assigned_technician) {
    scheduleForm.assigned_technician = val
  }
}, { immediate: true })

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
  }, 4000)
}

// --- Date Window Computeds ---
const activeRange = computed(() =>
  viewMode.value === 'month'
    ? getMonthBounds(anchorDate.value)
    : getWeekBounds(anchorDate.value),
)

const rangeHeaderLabel = computed(() => {
  if (viewMode.value === 'month') {
    const dt = new Date(`${anchorDate.value.slice(0, 10)}T00:00:00Z`)
    return new Intl.DateTimeFormat('en-GB', {
      month: 'long',
      year: 'numeric',
      timeZone: 'UTC',
    }).format(dt)
  }
  return `${formatCalendarDayLabel(activeRange.value.startDate)} — ${formatCalendarDayLabel(activeRange.value.endDate)}`
})

const monthLeadingEmptySlots = computed(() => {
  if (viewMode.value !== 'month') return 0
  const first = new Date(`${activeRange.value.startDate}T00:00:00Z`)
  const day = first.getUTCDay() // 0 Sun .. 6 Sat
  return day === 0 ? 6 : day - 1 // Monday-first offset
})

const daySummaryByDate = computed(() => {
  const map: Record<string, CalendarDaySummary> = {}
  for (const d of daySummaries.value) {
    map[d.date] = d
  }
  return map
})

const assetOptions = computed(() => {
  const set = new Set<string>()
  for (const ev of events.value) {
    if (ev.asset_id) set.add(ev.asset_id)
  }
  return ['ALL', ...Array.from(set).sort()]
})

const technicianOptions = computed(() => {
  const set = new Set<string>()
  for (const ev of events.value) {
    if (ev.actor_name) set.add(ev.actor_name)
  }
  return ['ALL', ...Array.from(set).sort()]
})

const visibleEvents = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  return events.value.filter((ev) => {
    if (assetFilter.value !== 'ALL' && ev.asset_id !== assetFilter.value) return false
    if (technicianFilter.value !== 'ALL' && ev.actor_name !== technicianFilter.value) return false
    if (!q) return true
    return [
      ev.title,
      ev.asset_id,
      ev.asset_name,
      ev.site_name,
      ev.actor_name,
      ev.summary_metrics,
      ev.system_type,
      ev.sync_flag,
    ]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q))
  })
})

const visibleEventsByDate = computed(() => {
  const grouped: Record<string, CalendarEventItem[]> = {}
  for (const d of activeRange.value.dates) {
    grouped[d] = []
  }
  for (const ev of visibleEvents.value) {
    const key = ev.occurred_at.slice(0, 10)
    if (!grouped[key]) grouped[key] = []
    grouped[key].push(ev)
  }
  return grouped
})

const rollupTotals = computed(() =>
  computeCalendarRollupTotals(daySummaries.value, visibleEvents.value),
)

// --- Data Fetching ---
async function fetchCalendarSummary(silent = false) {
  if (!silent) loading.value = true
  try {
    const query: Record<string, string> = {
      start_date: activeRange.value.startDate,
      end_date: activeRange.value.endDate,
      event_category: categoryFilter.value,
    }
    if (assetFilter.value !== 'ALL') query.asset_id = assetFilter.value
    if (technicianFilter.value !== 'ALL') query.technician_id = technicianFilter.value

    const res = await $fetch<CalendarSummaryResponse>('/api/calendar/summary', { query })
    dataSource.value = res.data_source
    viewerRole.value = res.viewer_role || 'Admin'
    billingVisible.value = Boolean(res.billing_visible)
    scopedAssetId.value = res.scoped_asset_id || null
    daySummaries.value = res.day_summaries || []
    eventsByDate.value = res.events_by_date || {}
    events.value = res.events || []
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load Operations Calendar summary', 'error')
  } finally {
    loading.value = false
  }
}

function shiftRange(direction: -1 | 1) {
  if (viewMode.value === 'month') {
    const dt = new Date(`${anchorDate.value.slice(0, 10)}T00:00:00Z`)
    dt.setUTCMonth(dt.getUTCMonth() + direction, 1)
    anchorDate.value = toIsoDate(dt)
  } else {
    anchorDate.value = addDaysIso(anchorDate.value, direction * 7)
  }
}

function jumpToToday() {
  anchorDate.value = todayIso
}

function focusDayInWeek(dateIso: string) {
  anchorDate.value = dateIso
  viewMode.value = 'week'
}

// --- Dispatch Field Visit ---
function openScheduleModal(prefillDate?: string) {
  scheduleForm.scheduled_date = prefillDate || anchorDate.value
  scheduleModalOpen.value = true
}

async function submitScheduledVisit() {
  if (!scheduleForm.asset_id.trim() || !scheduleForm.client_name.trim()) {
    notify('Asset ID and Client Name are required', 'error')
    return
  }
  scheduling.value = true
  try {
    const res = await $fetch<Record<string, any>>('/api/calendar/schedule', {
      method: 'POST',
      body: { ...scheduleForm },
    })

    if (res.data_source === 'preview' && res.event) {
      const ev = res.event as CalendarEventItem
      events.value = [...events.value, ev].sort((a, b) => a.occurred_at.localeCompare(b.occurred_at))
      const dKey = ev.occurred_at.slice(0, 10)
      const summary = daySummaries.value.find(d => d.date === dKey)
      if (summary) {
        summary.tech_jobs_scheduled_count += 1
        summary.total_tech_active_hours =
          Math.round((summary.total_tech_active_hours + Number(scheduleForm.estimated_active_hours || 0)) * 100) / 100
      }
    } else {
      anchorDate.value = scheduleForm.scheduled_date
      await fetchCalendarSummary(true)
    }

    notify(`Scheduled ${scheduleForm.job_type} on ${scheduleForm.scheduled_date}`, 'success')
    scheduleModalOpen.value = false
    scheduleForm.notes = ''
  } catch (err: any) {
    notify(err?.data?.message || err?.statusMessage || 'Failed to schedule field visit', 'error')
  } finally {
    scheduling.value = false
  }
}

// --- Visual Helpers ---
function syncFlagClass(flag: string): string {
  if (flag === 'Verified') return 'border-emerald-200 bg-emerald-50 text-emerald-700'
  if (flag === 'Offline_Synced') return 'border-sky-200 bg-sky-50 text-sky-700'
  if (flag === 'Clock_Skew_Flagged') return 'border-amber-200 bg-amber-50 text-amber-800'
  return 'border-rose-200 bg-rose-50 text-rose-700'
}

watch([anchorDate, viewMode, categoryFilter], () => {
  fetchCalendarSummary()
})

onMounted(() => {
  fetchCalendarSummary()
})
</script>

<template>
  <div class="space-y-6">
    <!-- Toast -->
    <div
      v-if="toastMessage"
      class="fixed bottom-5 right-5 z-50 flex items-center gap-2 rounded-xl border px-4 py-3 text-sm font-medium shadow-lg"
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
            Operations Calendar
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
            {{ dataSource === 'live' ? 'Live calendar-summary' : 'KES Preview' }}
          </span>
          <span class="inline-flex items-center gap-1 rounded-full border border-slate-200 bg-slate-50 px-2.5 py-0.5 text-xs font-medium text-slate-600">
            <UIcon name="i-lucide-shield" class="h-3.5 w-3.5 text-slate-500" />
            Role: {{ viewerRole }}
            <template v-if="scopedAssetId"> · Scoped to {{ scopedAssetId }}</template>
          </span>
        </div>
        <p class="text-sm text-gray-500">
          Live rollup of Technician Job Cards (KES), Operator camera volume captures (m³), backwash/auto-head cycles, and Preventive Maintenance Prompts &amp; follow-up callbacks.
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <NuxtLink
          to="/campaigns"
          class="inline-flex items-center gap-1.5 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-xs font-semibold text-amber-800 hover:bg-amber-100"
        >
          <UIcon name="i-lucide-bell-ring" class="h-3.5 w-3.5" />
          Maintenance Prompts Center
        </NuxtLink>
        <UButton
          color="neutral"
          variant="outline"
          size="sm"
          icon="i-lucide-refresh-cw"
          :loading="loading"
          @click="fetchCalendarSummary()"
        >
          Refresh
        </UButton>
        <UButton
          color="primary"
          size="sm"
          icon="i-lucide-calendar-plus"
          @click="openScheduleModal()"
        >
          Dispatch Visit
        </UButton>
      </div>
    </div>

    <!-- 5 KPI Rollup Strip -->
    <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-5">
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">Tech Field Work</span>
          <UIcon name="i-lucide-wrench" class="h-4 w-4 text-sky-600" />
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">
            {{ rollupTotals.jobsCompleted + rollupTotals.jobsScheduled }}
          </span>
          <span class="text-xs text-gray-500">
            {{ rollupTotals.jobsCompleted }} done · {{ rollupTotals.jobsScheduled }} sched
          </span>
        </div>
        <p class="mt-1 text-xs font-medium text-sky-700">
          {{ rollupTotals.activeHours.toFixed(1) }} active field hrs
        </p>
      </div>

      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">Metered Volume</span>
          <UIcon name="i-lucide-gauge" class="h-4 w-4 text-emerald-600" />
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">
            {{ rollupTotals.deltaVolumeM3.toFixed(1) }}
          </span>
          <span class="text-xs font-medium text-gray-500">m³ delta</span>
        </div>
        <p class="mt-1 text-xs text-emerald-700">
          {{ rollupTotals.volumeLogs }} camera meter log(s)
        </p>
      </div>

      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">Backwash &amp; Auto-Head</span>
          <UIcon name="i-lucide-droplets" class="h-4 w-4 text-teal-600" />
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">
            {{ rollupTotals.backwashEvents + rollupTotals.autoHeadChecks }}
          </span>
          <span class="text-xs text-gray-500">cycles verified</span>
        </div>
        <p class="mt-1 text-xs text-teal-700">
          {{ rollupTotals.backwashEvents }} backwash · {{ rollupTotals.autoHeadChecks }} auto-head
        </p>
      </div>

      <div
        class="rounded-xl border p-4 shadow-xs"
        :class="
          rollupTotals.complianceGapDays > 0
            ? 'border-amber-200 bg-amber-50/40'
            : 'border-gray-200 bg-white'
        "
      >
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">Prompts &amp; Callbacks</span>
          <UIcon name="i-lucide-bell-ring" class="h-4 w-4 text-amber-600" />
        </div>
        <div class="mt-2 flex items-baseline gap-2">
          <span class="text-2xl font-bold text-gray-900">{{ rollupTotals.alertsDue }}</span>
          <span class="text-xs text-gray-500">prompts / reminders</span>
        </div>
        <p class="mt-1 text-xs font-medium" :class="rollupTotals.complianceGapDays > 0 ? 'text-rose-700' : 'text-gray-500'">
          {{ rollupTotals.complianceGapDays }} compliance gap day(s)
          <template v-if="rollupTotals.flaggedEvents > 0">
            · {{ rollupTotals.flaggedEvents }} sync flag(s)
          </template>
        </p>
      </div>

      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <div class="flex items-center justify-between">
          <span class="text-xs font-semibold uppercase tracking-wide text-gray-500">Billable Jobs (KES)</span>
          <UIcon name="i-lucide-banknote" class="h-4 w-4 text-indigo-600" />
        </div>
        <div class="mt-2">
          <span v-if="billingVisible" class="text-2xl font-bold text-gray-900">
            {{ formatCalendarKes(rollupTotals.totalBillableKes) }}
          </span>
          <span v-else class="text-sm font-semibold text-gray-400">
            Redacted for {{ viewerRole }}
          </span>
        </div>
        <p class="mt-1 text-xs text-gray-500">
          Window: {{ activeRange.startDate }} → {{ activeRange.endDate }}
        </p>
      </div>
    </div>

    <!-- Navigation & Filter Bar -->
    <div class="space-y-3 rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
      <div class="flex flex-col gap-3 xl:flex-row xl:items-center xl:justify-between">
        <!-- Date Navigation -->
        <div class="flex flex-wrap items-center gap-2">
          <div class="inline-flex items-center rounded-lg border border-gray-200 bg-gray-50 p-0.5">
            <UButton
              icon="i-lucide-chevron-left"
              color="neutral"
              variant="ghost"
              size="xs"
              aria-label="Previous range"
              @click="shiftRange(-1)"
            />
            <UButton
              color="neutral"
              variant="ghost"
              size="xs"
              @click="jumpToToday"
            >
              Today
            </UButton>
            <UButton
              icon="i-lucide-chevron-right"
              color="neutral"
              variant="ghost"
              size="xs"
              aria-label="Next range"
              @click="shiftRange(1)"
            />
          </div>
          <span class="text-sm font-bold text-gray-900">{{ rangeHeaderLabel }}</span>
        </div>

        <!-- View Mode Toggle -->
        <div class="flex flex-wrap items-center gap-2">
          <div class="inline-flex rounded-lg border border-gray-200 bg-gray-50 p-0.5 text-xs font-semibold">
            <button
              type="button"
              class="rounded-md px-3 py-1.5 transition-colors"
              :class="viewMode === 'week' ? 'bg-gray-900 text-white' : 'text-gray-600 hover:text-gray-900'"
              @click="viewMode = 'week'"
            >
              Week Grid
            </button>
            <button
              type="button"
              class="rounded-md px-3 py-1.5 transition-colors"
              :class="viewMode === 'month' ? 'bg-gray-900 text-white' : 'text-gray-600 hover:text-gray-900'"
              @click="viewMode = 'month'"
            >
              Month Overview
            </button>
            <button
              type="button"
              class="rounded-md px-3 py-1.5 transition-colors"
              :class="viewMode === 'agenda' ? 'bg-gray-900 text-white' : 'text-gray-600 hover:text-gray-900'"
              @click="viewMode = 'agenda'"
            >
              Agenda
            </button>
          </div>
        </div>
      </div>

      <!-- Category Pills + Asset/Tech/Search -->
      <div class="flex flex-col gap-3 border-t border-gray-100 pt-3 lg:flex-row lg:items-center lg:justify-between">
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            v-for="opt in CALENDAR_FILTER_OPTIONS"
            :key="opt.value"
            type="button"
            class="rounded-lg border px-3 py-1.5 text-xs font-semibold transition-colors"
            :class="
              categoryFilter === opt.value
                ? 'border-gray-900 bg-gray-900 text-white'
                : 'border-gray-200 bg-white text-gray-600 hover:bg-gray-50'
            "
            @click="categoryFilter = opt.value"
          >
            {{ opt.label }}
          </button>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <select
            v-model="assetFilter"
            class="rounded-lg border border-gray-200 bg-white px-2.5 py-1.5 text-xs font-medium text-gray-700"
          >
            <option value="ALL">All Assets</option>
            <option v-for="asset in assetOptions.filter(a => a !== 'ALL')" :key="asset" :value="asset">
              {{ asset }}
            </option>
          </select>

          <select
            v-model="technicianFilter"
            class="rounded-lg border border-gray-200 bg-white px-2.5 py-1.5 text-xs font-medium text-gray-700"
          >
            <option value="ALL">All Actors</option>
            <option v-for="actor in technicianOptions.filter(a => a !== 'ALL')" :key="actor" :value="actor">
              {{ actor }}
            </option>
          </select>

          <UInput
            v-model="searchQuery"
            icon="i-lucide-search"
            placeholder="Search event, site, metric..."
            size="xs"
            class="w-48 sm:w-56"
          />
        </div>
      </div>
    </div>

    <!-- WEEK GRID VIEW -->
    <div v-if="viewMode === 'week'" class="grid grid-cols-1 gap-3 md:grid-cols-2 xl:grid-cols-7">
      <div
        v-for="day in activeRange.dates"
        :key="day"
        class="flex min-h-72 flex-col rounded-xl border bg-white shadow-xs"
        :class="day === todayIso ? 'border-gray-900 ring-1 ring-gray-900/10' : 'border-gray-200'"
      >
        <!-- Day Header -->
        <div class="border-b border-gray-100 px-3 py-2.5">
          <div class="flex items-center justify-between gap-1">
            <span class="text-xs font-bold text-gray-900">
              {{ formatCalendarDayLabel(day) }}
            </span>
            <div class="flex items-center gap-1">
              <span
                v-if="day === todayIso"
                class="rounded-full bg-gray-900 px-1.5 py-0.5 text-[10px] font-bold text-white"
              >
                Today
              </span>
              <span
                v-if="daySummaryByDate[day]?.compliance_gap_flag"
                class="rounded-full bg-rose-100 px-1.5 py-0.5 text-[10px] font-bold text-rose-700"
                title="Compliance gap or flagged verification on this date"
              >
                Gap
              </span>
            </div>
          </div>

          <!-- Daily Rollup Mini-Chips -->
          <div
            v-if="daySummaryByDate[day]"
            class="mt-1.5 flex flex-wrap gap-1 text-[10px] font-medium text-gray-500"
          >
            <span
              v-if="daySummaryByDate[day].total_tech_active_hours > 0"
              class="rounded bg-sky-50 px-1.5 py-0.5 text-sky-700"
            >
              {{ daySummaryByDate[day].total_tech_active_hours.toFixed(1) }}h
            </span>
            <span
              v-if="daySummaryByDate[day].total_delta_volume_m3 > 0"
              class="rounded bg-emerald-50 px-1.5 py-0.5 text-emerald-700"
            >
              +{{ daySummaryByDate[day].total_delta_volume_m3.toFixed(1) }}m³
            </span>
            <span
              v-if="daySummaryByDate[day].alerts_and_calls_due_count > 0"
              class="rounded bg-amber-50 px-1.5 py-0.5 text-amber-800"
            >
              {{ daySummaryByDate[day].alerts_and_calls_due_count }} alert
            </span>
          </div>
        </div>

        <!-- Day Events -->
        <div class="flex-1 space-y-2 p-2.5">
          <button
            v-for="ev in visibleEventsByDate[day] || []"
            :key="ev.event_id"
            type="button"
            class="w-full rounded-lg border border-gray-200 bg-gray-50/40 p-2 text-left transition-colors hover:border-gray-300 hover:bg-gray-50"
            @click="selectedEvent = ev"
          >
            <div class="flex items-center justify-between gap-1">
              <div class="flex items-center gap-1.5">
                <span
                  class="h-2 w-2 shrink-0 rounded-full"
                  :class="EVENT_CATEGORY_META[ev.event_category]?.dotClass || 'bg-gray-400'"
                />
                <span class="font-mono text-[10px] font-semibold text-gray-500">
                  {{ formatCalendarTime(ev.occurred_at) }}
                </span>
              </div>
              <span
                v-if="ev.sync_flag !== 'Verified'"
                class="rounded border px-1 py-0.2 text-[9px] font-bold"
                :class="syncFlagClass(ev.sync_flag)"
              >
                {{ ev.sync_flag.replaceAll('_', ' ') }}
              </span>
            </div>

            <p class="mt-1 line-clamp-2 text-xs font-semibold leading-snug text-gray-900">
              {{ ev.title }}
            </p>
            <p class="mt-0.5 truncate text-[11px] text-gray-500">
              {{ ev.asset_id }}
            </p>
            <p
              v-if="billingVisible && ev.billable_total !== null"
              class="mt-1 font-mono text-[11px] font-bold text-emerald-700"
            >
              {{ formatCalendarKes(ev.billable_total) }}
            </p>
          </button>

          <div
            v-if="!(visibleEventsByDate[day] || []).length"
            class="flex h-full min-h-24 flex-col items-center justify-center text-center"
          >
            <p class="text-[11px] text-gray-400">No events</p>
            <button
              type="button"
              class="mt-1 text-[10px] font-semibold text-sky-600 hover:underline"
              @click="openScheduleModal(day)"
            >
              + Schedule
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- MONTH OVERVIEW GRID -->
    <div v-else-if="viewMode === 'month'" class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
      <div class="grid grid-cols-7 border-b border-gray-100 bg-gray-50 text-center text-[11px] font-bold uppercase tracking-wide text-gray-500">
        <div v-for="wd in ['Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat', 'Sun']" :key="wd" class="py-2.5">
          {{ wd }}
        </div>
      </div>
      <div class="grid grid-cols-7 divide-x divide-y divide-gray-100">
        <div
          v-for="n in monthLeadingEmptySlots"
          :key="`pad-${n}`"
          class="min-h-24 bg-gray-50/40"
        />
        <button
          v-for="day in activeRange.dates"
          :key="day"
          type="button"
          class="min-h-24 p-2 text-left transition-colors hover:bg-gray-50"
          :class="day === todayIso ? 'bg-sky-50/40' : ''"
          @click="focusDayInWeek(day)"
        >
          <div class="flex items-center justify-between">
            <span
              class="inline-flex h-6 w-6 items-center justify-center rounded-full text-xs font-bold"
              :class="day === todayIso ? 'bg-gray-900 text-white' : 'text-gray-800'"
            >
              {{ Number(day.slice(8, 10)) }}
            </span>
            <span
              v-if="daySummaryByDate[day]?.compliance_gap_flag"
              class="h-2 w-2 rounded-full bg-rose-500"
              title="Compliance gap flagged"
            />
          </div>
          <div class="mt-1.5 space-y-1">
            <div
              v-for="ev in (visibleEventsByDate[day] || []).slice(0, 2)"
              :key="ev.event_id"
              class="flex items-center gap-1 truncate rounded bg-gray-100/80 px-1.5 py-0.5 text-[10px] font-medium text-gray-800"
            >
              <span
                class="h-1.5 w-1.5 shrink-0 rounded-full"
                :class="EVENT_CATEGORY_META[ev.event_category]?.dotClass || 'bg-gray-400'"
              />
              <span class="truncate">{{ ev.title }}</span>
            </div>
            <p
              v-if="(visibleEventsByDate[day] || []).length > 2"
              class="text-[10px] font-semibold text-sky-700"
            >
              +{{ (visibleEventsByDate[day] || []).length - 2 }} more
            </p>
          </div>
        </button>
      </div>
    </div>

    <!-- AGENDA LIST VIEW -->
    <div v-else class="overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs">
      <div v-if="visibleEvents.length === 0" class="p-10 text-center text-xs text-gray-500">
        No calendar activity recorded in this window. Try expanding to Month Overview or dispatching a field visit.
      </div>
      <div v-else class="divide-y divide-gray-100">
        <button
          v-for="ev in visibleEvents"
          :key="ev.event_id"
          type="button"
          class="flex w-full flex-col gap-2 px-5 py-4 text-left transition-colors hover:bg-gray-50 sm:flex-row sm:items-center sm:justify-between"
          @click="selectedEvent = ev"
        >
          <div class="flex items-start gap-3">
            <span
              class="mt-1.5 h-2.5 w-2.5 shrink-0 rounded-full"
              :class="EVENT_CATEGORY_META[ev.event_category]?.dotClass || 'bg-gray-400'"
            />
            <div class="space-y-1">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-sm font-bold text-gray-900">{{ ev.title }}</span>
                <span
                  class="rounded-full border px-2 py-0.5 text-[10px] font-semibold"
                  :class="EVENT_CATEGORY_META[ev.event_category]?.badgeClass"
                >
                  {{ EVENT_CATEGORY_META[ev.event_category]?.label }}
                </span>
                <span
                  class="rounded-full border px-2 py-0.5 text-[10px] font-semibold"
                  :class="syncFlagClass(ev.sync_flag)"
                >
                  {{ ev.sync_flag.replaceAll('_', ' ') }}
                </span>
              </div>
              <p class="text-xs text-gray-600">{{ ev.summary_metrics }}</p>
              <p class="text-[11px] text-gray-400">
                {{ ev.asset_name }} · {{ ev.site_name }} · {{ ev.actor_role }}: {{ ev.actor_name }}
              </p>
            </div>
          </div>

          <div class="flex shrink-0 items-center gap-3 sm:flex-col sm:items-end">
            <span class="font-mono text-xs font-semibold text-gray-700">
              {{ formatCalendarDayLabel(ev.occurred_at.slice(0, 10)) }} · {{ formatCalendarTime(ev.occurred_at) }}
            </span>
            <span
              v-if="billingVisible && ev.billable_total !== null"
              class="rounded-md bg-emerald-50 px-2 py-0.5 font-mono text-xs font-bold text-emerald-700"
            >
              {{ formatCalendarKes(ev.billable_total) }}
            </span>
          </div>
        </button>
      </div>
    </div>

    <!-- EVENT DETAIL MODAL -->
    <UModal v-model:open="detailModalOpen" :title="selectedEvent?.title || 'Event Details'">
      <template #body>
        <div v-if="selectedEvent" class="space-y-4">
          <div class="flex flex-wrap items-center gap-2">
            <span
              class="inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-xs font-semibold"
              :class="EVENT_CATEGORY_META[selectedEvent.event_category]?.badgeClass"
            >
              <UIcon
                :name="EVENT_CATEGORY_META[selectedEvent.event_category]?.icon || 'i-lucide-calendar'"
                class="h-3.5 w-3.5"
              />
              {{ EVENT_CATEGORY_META[selectedEvent.event_category]?.label }}
            </span>
            <span
              class="rounded-full border px-2.5 py-0.5 text-xs font-semibold"
              :class="syncFlagClass(selectedEvent.sync_flag)"
            >
              {{ selectedEvent.sync_flag.replaceAll('_', ' ') }}
            </span>
            <span
              v-if="billingVisible && selectedEvent.billable_total !== null"
              class="ml-auto font-mono text-sm font-extrabold text-emerald-700"
            >
              {{ formatCalendarKes(selectedEvent.billable_total) }}
            </span>
          </div>

          <div class="grid grid-cols-1 gap-2.5 rounded-lg border border-gray-200 bg-gray-50 p-3.5 text-xs sm:grid-cols-2">
            <div>
              <span class="font-semibold text-gray-500">Asset</span>
              <p class="mt-0.5 font-bold text-gray-900">{{ selectedEvent.asset_name }}</p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Site &amp; System</span>
              <p class="mt-0.5 font-medium text-gray-800">
                {{ selectedEvent.site_name }} · {{ selectedEvent.system_type }}
              </p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Actor</span>
              <p class="mt-0.5 font-medium text-gray-800">
                {{ selectedEvent.actor_name }} ({{ selectedEvent.actor_role }})
              </p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Canonical Occurred At</span>
              <p class="mt-0.5 font-mono text-gray-800">
                {{ formatCalendarDateTime(selectedEvent.occurred_at) }}
              </p>
            </div>
            <div v-if="selectedEvent.server_received_at" class="sm:col-span-2">
              <span class="font-semibold text-gray-500">Server Received At</span>
              <span class="ml-2 font-mono text-gray-700">
                {{ formatCalendarDateTime(selectedEvent.server_received_at) }}
              </span>
            </div>
          </div>

          <div class="rounded-lg border border-gray-200 bg-white p-3.5 text-xs text-gray-700">
            <p class="font-semibold uppercase tracking-wide text-[10px] text-gray-400">Summary Metrics</p>
            <p class="mt-1 text-sm font-medium text-gray-900">{{ selectedEvent.summary_metrics }}</p>
          </div>

          <div class="flex flex-wrap items-center justify-end gap-2 pt-1">
            <NuxtLink
              v-if="selectedEvent.asset_id"
              :to="`/operations?channel=${encodeURIComponent(`asset-${selectedEvent.asset_id}`)}`"
              class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-1.5 text-xs font-semibold text-gray-700 hover:bg-gray-50"
            >
              <UIcon name="i-lucide-message-square" class="h-3.5 w-3.5" />
              Asset Channel
            </NuxtLink>
            <NuxtLink
              v-if="selectedEvent.asset_id"
              :to="`/analytics?asset=${encodeURIComponent(selectedEvent.asset_id)}`"
              class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-1.5 text-xs font-semibold text-gray-700 hover:bg-gray-50"
            >
              <UIcon name="i-lucide-activity" class="h-3.5 w-3.5" />
              Asset Analytics
            </NuxtLink>
            <NuxtLink
              v-if="selectedEvent.event_category === 'ADMIN_PROMPT_OR_CALL'"
              to="/campaigns"
              class="inline-flex items-center gap-1.5 rounded-lg bg-amber-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-amber-700"
            >
              <UIcon name="i-lucide-bell-ring" class="h-3.5 w-3.5" />
              Open in Prompts Center
            </NuxtLink>
            <NuxtLink
              v-if="selectedEvent.event_category === 'TECH_JOB_CARD'"
              to="/support"
              class="inline-flex items-center gap-1.5 rounded-lg border border-emerald-200 bg-emerald-50 px-3 py-1.5 text-xs font-semibold text-emerald-700 hover:bg-emerald-100"
            >
              <UIcon name="i-lucide-badge-check" class="h-3.5 w-3.5" />
              Approve / ERPNext
            </NuxtLink>
            <NuxtLink
              v-if="selectedEvent.event_category === 'TECH_JOB_CARD'"
              :to="`/job-cards?job=${encodeURIComponent(selectedEvent.linked_record_id)}`"
              class="inline-flex items-center gap-1.5 rounded-lg bg-gray-900 px-3 py-1.5 text-xs font-semibold text-white hover:bg-gray-800"
            >
              <UIcon name="i-lucide-clipboard-check" class="h-3.5 w-3.5" />
              Open Job Card
            </NuxtLink>
          </div>
        </div>
      </template>
    </UModal>

    <!-- DISPATCH FIELD VISIT MODAL -->
    <UModal v-model:open="scheduleModalOpen" title="Schedule & Dispatch Field Service Visit">
      <template #body>
        <div class="space-y-4">
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Asset ID</label>
              <UInput v-model="scheduleForm.asset_id" placeholder="ASSET-ICETIC-RO1000" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Client Name</label>
              <UInput v-model="scheduleForm.client_name" placeholder="Client Organization" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Site Name</label>
              <UInput v-model="scheduleForm.site_name" placeholder="Site / Plant" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Location</label>
              <UInput v-model="scheduleForm.site_location" placeholder="County / Area" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Job Type</label>
              <select
                v-model="scheduleForm.job_type"
                class="w-full rounded-lg border border-gray-300 bg-white px-2.5 py-1.5 text-sm text-gray-900"
              >
                <option>Quarterly Preventive Service</option>
                <option>Filter Replacement</option>
                <option>Emergency Breakdown</option>
                <option>Plant Assembly &amp; Commissioning</option>
                <option>Auto-Head Inspection</option>
              </select>
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Assigned Technician</label>
              <USelect
                v-if="activeTechnicians.length > 0"
                v-model="scheduleForm.assigned_technician"
                :items="activeTechnicians.map(t => ({ label: t.label, value: t.value }))"
                size="sm"
              />
              <UInput v-else v-model="scheduleForm.assigned_technician" placeholder="Select technician from /users" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Scheduled Date</label>
              <UInput v-model="scheduleForm.scheduled_date" type="date" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Time (UTC)</label>
              <UInput v-model="scheduleForm.scheduled_time" type="time" size="sm" />
            </div>
          </div>

          <div class="grid grid-cols-3 gap-3 rounded-lg border border-gray-200 bg-gray-50 p-3">
            <div class="space-y-1">
              <label class="text-[11px] font-semibold text-gray-600">Est. Hours</label>
              <UInput v-model.number="scheduleForm.estimated_active_hours" type="number" step="0.5" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-[11px] font-semibold text-gray-600">Rate (KES/hr)</label>
              <UInput v-model.number="scheduleForm.hourly_labor_rate" type="number" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-[11px] font-semibold text-gray-600">Transport (KES)</label>
              <UInput v-model.number="scheduleForm.transport_flat_kes" type="number" size="sm" />
            </div>
          </div>

          <div class="space-y-1">
            <label class="text-xs font-semibold text-gray-700">Scope / Dispatch Notes</label>
            <UTextarea
              v-model="scheduleForm.notes"
              :rows="2"
              placeholder="e.g. Replace 20-inch sediment cartridges, verify ΔP, collect client sign-off"
            />
          </div>

          <div class="flex items-center justify-end gap-2 pt-1">
            <UButton color="neutral" variant="outline" size="sm" @click="scheduleModalOpen = false">
              Cancel
            </UButton>
            <UButton
              color="primary"
              size="sm"
              icon="i-lucide-send"
              :loading="scheduling"
              @click="submitScheduledVisit"
            >
              Dispatch &amp; Add to Calendar
            </UButton>
          </div>
        </div>
      </template>
    </UModal>
  </div>
</template>
