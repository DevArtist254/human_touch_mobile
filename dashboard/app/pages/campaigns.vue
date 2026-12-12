<script setup lang="ts">
import {
  FOLLOW_UP_OUTCOME_OPTIONS,
  QUICK_DECLINE_FEEDBACK_PRESETS,
  computePromptsSummary,
  formatPromptDate,
  formatPromptOutcomeLabel,
  formatPromptReasonLabel,
  isReminderDue,
  type AdminActionPromptRecord,
  type AdminPromptsResponse,
  type FollowUpOutcome,
  type PromptStatus,
} from '~/utils/maintenancePromptsCenter'

// --- Data State ---
const prompts = ref<AdminActionPromptRecord[]>([])
const dataSource = ref<'live' | 'preview'>('preview')
const loading = ref(false)
const evaluating = ref(false)
const savingFeedback = ref(false)
const dispatchingJob = ref(false)

// --- Filters & Tabs ---
type QueueTab = 'active' | 'reminders_due' | 'declined_deferred' | 'dispatched' | 'resolved' | 'all'
const activeTab = ref<QueueTab>('active')
const searchQuery = ref('')
const severityFilter = ref('ALL')
const reasonFilter = ref('ALL')
const expandedHistoryIds = ref<Record<string, boolean>>({})

// --- Modals ---
const feedbackTarget = ref<AdminActionPromptRecord | null>(null)
const feedbackModalOpen = computed({
  get: () => feedbackTarget.value !== null,
  set: (val: boolean) => {
    if (!val) feedbackTarget.value = null
  },
})

const dispatchTarget = ref<AdminActionPromptRecord | null>(null)
const dispatchModalOpen = computed({
  get: () => dispatchTarget.value !== null,
  set: (val: boolean) => {
    if (!val) dispatchTarget.value = null
  },
})

const feedbackForm = reactive({
  status: 'ACKNOWLEDGED' as PromptStatus,
  follow_up_outcome: 'CLIENT_DECLINED_SERVICE' as FollowUpOutcome,
  client_feedback: '',
  next_reminder_local: '',
  contact_name: '',
  contact_phone: '',
  assigned_to: 'Purveyor Support Desk',
  post_follow_up_card: true,
})

const { activeTechnicians, defaultTechnicianId } = useLiveTechnicians()
const dispatchForm = reactive({
  assigned_technician: '',
  client_name: '',
  erpnext_customer_id: 'CUST-DEFAULT',
  site_name: '',
  site_location: 'Kenya Site',
  urgency: 'High',
  source_warehouse: 'Main Depot - PURV',
})

watch(defaultTechnicianId, (val) => {
  if (val && !dispatchForm.assigned_technician) {
    dispatchForm.assigned_technician = val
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

// --- Computeds ---
const summary = computed(() => computePromptsSummary(prompts.value))

const filteredPrompts = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  return prompts.value
    .filter((p) => {
      if (activeTab.value === 'active' && p.status !== 'OPEN' && p.status !== 'ACKNOWLEDGED') return false
      if (activeTab.value === 'reminders_due' && !isReminderDue(p)) return false
      if (
        activeTab.value === 'declined_deferred' &&
        !(
          (p.follow_up_outcome === 'CLIENT_DECLINED_SERVICE' || p.follow_up_outcome === 'CLIENT_DEFERRED') &&
          (p.status === 'OPEN' || p.status === 'ACKNOWLEDGED')
        )
      ) {
        return false
      }
      if (activeTab.value === 'dispatched' && p.status !== 'JOB_CARD_CREATED') return false
      if (activeTab.value === 'resolved' && p.status !== 'RESOLVED') return false

      if (severityFilter.value !== 'ALL' && p.severity !== severityFilter.value) return false
      if (reasonFilter.value !== 'ALL' && p.prompt_reason !== reasonFilter.value) return false

      if (!q) return true
      const haystack = [
        p.title,
        p.summary,
        p.asset_id,
        p.unit_name,
        p.technology_type,
        p.client_feedback,
        p.contact_name,
        p.contact_phone,
        p.quick_action_payload?.erpnext_item_code || '',
      ]
        .join(' ')
        .toLowerCase()
      return haystack.includes(q)
    })
    .sort((a, b) => {
      // Prioritize reminders due now, then CRITICAL, then most recently updated
      const aDue = isReminderDue(a) ? 1 : 0
      const bDue = isReminderDue(b) ? 1 : 0
      if (aDue !== bDue) return bDue - aDue
      const sevRank = (s: string) => (s === 'CRITICAL' ? 3 : s === 'WARNING' ? 2 : 1)
      if (sevRank(a.severity) !== sevRank(b.severity)) return sevRank(b.severity) - sevRank(a.severity)
      return Date.parse(b.updated_at) - Date.parse(a.updated_at)
    })
})

function toLocalDateTimeInput(iso: string | null | undefined): string {
  if (!iso) return ''
  const dt = new Date(iso)
  if (Number.isNaN(dt.getTime())) return ''
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${dt.getFullYear()}-${pad(dt.getMonth() + 1)}-${pad(dt.getDate())}T${pad(dt.getHours())}:${pad(dt.getMinutes())}`
}

function setReminderOffsetDays(days: number) {
  const target = new Date(Date.now() + days * 86_400_000)
  target.setHours(9, 0, 0, 0)
  feedbackForm.next_reminder_local = toLocalDateTimeInput(target.toISOString())
}

function formatKes(value: unknown): string {
  const num = Number(value ?? 0)
  if (!Number.isFinite(num) || num <= 0) return ''
  return `KES ${Math.round(num).toLocaleString('en-KE')}`
}

// --- API Actions ---
async function loadPrompts() {
  loading.value = true
  try {
    const res = await $fetch<AdminPromptsResponse>('/api/prompts', { query: { limit: 200 } })
    prompts.value = res.prompts || []
    dataSource.value = res.data_source
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load follow-up prompts', 'error')
  } finally {
    loading.value = false
  }
}

async function runDecisionEngine() {
  evaluating.value = true
  try {
    const res = await $fetch<{ evaluated_count?: number; open_prompts?: AdminActionPromptRecord[] }>(
      '/api/prompts/evaluate',
      { method: 'POST', body: {} },
    )
    await loadPrompts()
    notify(
      `Decision engine evaluated ${res.evaluated_count ?? prompts.value.length} filter unit(s) and refreshed prompts`,
      'success',
    )
  } catch (err: any) {
    notify(err?.statusMessage || 'Filter-Change Decision Engine evaluation failed', 'error')
  } finally {
    evaluating.value = false
  }
}

function openFeedbackModal(prompt: AdminActionPromptRecord, defaultOutcome?: FollowUpOutcome) {
  feedbackTarget.value = prompt
  feedbackForm.status = prompt.status === 'RESOLVED' ? 'RESOLVED' : 'ACKNOWLEDGED'
  feedbackForm.follow_up_outcome =
    defaultOutcome ||
    (prompt.follow_up_outcome && prompt.follow_up_outcome !== 'PENDING_CALL'
      ? (prompt.follow_up_outcome as FollowUpOutcome)
      : 'CLIENT_DECLINED_SERVICE')
  feedbackForm.client_feedback = prompt.client_feedback || ''
  feedbackForm.contact_name = prompt.contact_name || ''
  feedbackForm.contact_phone = prompt.contact_phone || ''
  feedbackForm.assigned_to = 'Purveyor Support Desk'
  feedbackForm.post_follow_up_card = true

  if (prompt.next_reminder_at && !isReminderDue(prompt)) {
    feedbackForm.next_reminder_local = toLocalDateTimeInput(prompt.next_reminder_at)
  } else {
    setReminderOffsetDays(7)
  }
}

async function submitFeedbackAndReminder() {
  const target = feedbackTarget.value
  if (!target || savingFeedback.value) return

  const isDeclineOrDefer =
    feedbackForm.follow_up_outcome === 'CLIENT_DECLINED_SERVICE' ||
    feedbackForm.follow_up_outcome === 'CLIENT_DEFERRED'

  if (isDeclineOrDefer && !feedbackForm.client_feedback.trim()) {
    notify('Please record the client feedback explaining why service was declined or deferred', 'error')
    return
  }

  if (isDeclineOrDefer && !feedbackForm.next_reminder_local) {
    notify('Please set a next reminder date for the client follow-up call', 'error')
    return
  }

  savingFeedback.value = true
  try {
    const nextReminderIso = feedbackForm.next_reminder_local
      ? new Date(feedbackForm.next_reminder_local).toISOString()
      : undefined

    const res = await $fetch<{
      data_source: 'live' | 'preview'
      prompt: Partial<AdminActionPromptRecord>
    }>(`/api/prompts/${encodeURIComponent(target.prompt_id)}/status`, {
      method: 'PATCH',
      body: {
        status: feedbackForm.status,
        follow_up_outcome: feedbackForm.follow_up_outcome,
        client_feedback: feedbackForm.client_feedback.trim(),
        next_reminder_at: nextReminderIso,
        contact_name: feedbackForm.contact_name.trim(),
        contact_phone: feedbackForm.contact_phone.trim(),
        assigned_to: feedbackForm.assigned_to.trim() || 'Purveyor Support Desk',
        post_follow_up_card: feedbackForm.post_follow_up_card,
      },
    })

    // Update local state immediately (both live & preview)
    const idx = prompts.value.findIndex(p => p.prompt_id === target.prompt_id)
    if (idx >= 0) {
      const existing = prompts.value[idx]!
      const newEntry = {
        recorded_at: new Date().toISOString(),
        status: feedbackForm.status,
        outcome: feedbackForm.follow_up_outcome,
        client_feedback: feedbackForm.client_feedback.trim(),
        next_reminder_at: nextReminderIso || null,
        contact_name: feedbackForm.contact_name.trim(),
        contact_phone: feedbackForm.contact_phone.trim(),
        assigned_to: feedbackForm.assigned_to.trim() || 'Purveyor Support Desk',
      }
      prompts.value[idx] = {
        ...existing,
        ...res.prompt,
        feedback_history:
          Array.isArray(res.prompt?.feedback_history) && res.prompt.feedback_history.length > 0
            ? res.prompt.feedback_history
            : [...(existing.feedback_history || []), newEntry],
      }
    }

    feedbackTarget.value = null
    notify(
      nextReminderIso
        ? `Saved client feedback & set next reminder for ${formatPromptDate(nextReminderIso)}`
        : 'Saved client follow-up update',
      'success',
    )
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to save client follow-up feedback', 'error')
  } finally {
    savingFeedback.value = false
  }
}

async function markResolved(prompt: AdminActionPromptRecord) {
  try {
    await $fetch(`/api/prompts/${encodeURIComponent(prompt.prompt_id)}/status`, {
      method: 'PATCH',
      body: {
        status: 'RESOLVED',
        clear_next_reminder: true,
        post_follow_up_card: false,
      },
    })
    const idx = prompts.value.findIndex(p => p.prompt_id === prompt.prompt_id)
    if (idx >= 0) {
      prompts.value[idx] = {
        ...prompts.value[idx]!,
        status: 'RESOLVED',
        next_reminder_at: null,
        updated_at: new Date().toISOString(),
      }
    }
    notify(`Prompt ${prompt.unit_name} marked resolved`, 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to resolve prompt', 'error')
  }
}

function openDispatchModal(prompt: AdminActionPromptRecord) {
  dispatchTarget.value = prompt
  dispatchForm.assigned_technician = defaultTechnicianId.value || dispatchForm.assigned_technician
  dispatchForm.client_name = prompt.contact_name || prompt.asset_id
  dispatchForm.erpnext_customer_id = 'CUST-DEFAULT'
  dispatchForm.site_name = prompt.asset_id
  dispatchForm.site_location = 'Kenya Client Site'
  dispatchForm.urgency = prompt.severity === 'CRITICAL' ? 'Critical' : 'High'
  dispatchForm.source_warehouse = 'Main Depot - PURV'
}

async function submitReplacementJobCard() {
  const target = dispatchTarget.value
  if (!target || dispatchingJob.value) return
  dispatchingJob.value = true
  try {
    const res = await $fetch<{
      prompt?: Partial<AdminActionPromptRecord>
      job_card?: { id?: string; job_card_no?: string }
      erpnext_stock_check?: { item_code?: string; status?: string }
    }>(`/api/prompts/${encodeURIComponent(target.prompt_id)}/dispatch`, {
      method: 'POST',
      body: {
        ...dispatchForm,
        erpnext_item_code: target.quick_action_payload?.erpnext_item_code,
      },
    })

    const idx = prompts.value.findIndex(p => p.prompt_id === target.prompt_id)
    if (idx >= 0) {
      prompts.value[idx] = {
        ...prompts.value[idx]!,
        ...res.prompt,
        status: 'JOB_CARD_CREATED',
        follow_up_outcome: 'SERVICE_APPROVED',
        linked_job_card_id: res.job_card?.id || res.prompt?.linked_job_card_id || null,
        next_reminder_at: null,
      }
    }
    dispatchTarget.value = null
    notify(
      `Replacement Job Card ${res.job_card?.job_card_no || ''} created (ERPNext stock: ${res.erpnext_stock_check?.item_code || 'verified'})`,
      'success',
    )
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to dispatch replacement job card', 'error')
  } finally {
    dispatchingJob.value = false
  }
}

function severityColor(severity: string): 'error' | 'warning' | 'info' {
  if (severity === 'CRITICAL') return 'error'
  if (severity === 'WARNING') return 'warning'
  return 'info'
}

function outcomeColor(outcome: string): 'error' | 'warning' | 'success' | 'info' | 'neutral' {
  switch (outcome) {
    case 'CLIENT_DECLINED_SERVICE':
      return 'error'
    case 'CLIENT_DEFERRED':
    case 'NO_ANSWER':
      return 'warning'
    case 'SERVICE_APPROVED':
      return 'success'
    case 'CALL_SCHEDULED':
      return 'info'
    default:
      return 'neutral'
  }
}

function toggleHistory(promptId: string) {
  expandedHistoryIds.value[promptId] = !expandedHistoryIds.value[promptId]
}

onMounted(loadPrompts)
onBeforeUnmount(() => {
  if (toastTimer) clearTimeout(toastTimer)
})
</script>

<template>
  <section class="space-y-6 p-4 md:p-6">
    <!-- Header -->
    <div class="flex flex-col justify-between gap-4 lg:flex-row lg:items-center">
      <div>
        <div class="flex flex-wrap items-center gap-2">
          <h1 class="text-2xl font-bold text-highlighted">Follow-Up & Prompts Center</h1>
          <UBadge :color="dataSource === 'live' ? 'success' : 'warning'" variant="subtle" size="xs">
            {{ dataSource === 'live' ? 'Live Decision Engine' : 'KES Preview Mode' }}
          </UBadge>
        </div>
        <p class="mt-1 text-sm text-muted">
          Filter-Change Decision Engine notifications, client follow-up calls, decline feedback logs, and scheduled callback reminders.
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <UButton
          to="/calendar"
          variant="outline"
          color="neutral"
          icon="i-lucide-calendar-days"
        >
          Operations Calendar
        </UButton>
        <UButton
          variant="soft"
          icon="i-lucide-refresh-cw"
          :loading="loading"
          @click="loadPrompts"
        >
          Refresh
        </UButton>
        <UButton
          icon="i-lucide-cpu"
          :loading="evaluating"
          @click="runDecisionEngine"
        >
          Run Decision Engine
        </UButton>
      </div>
    </div>

    <!-- KPI Notification Strip -->
    <div class="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
      <UCard class="cursor-pointer transition hover:border-rose-400" @click="activeTab = 'reminders_due'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Reminders Due Now</p>
            <p class="mt-1 text-2xl font-bold" :class="summary.reminders_due_count > 0 ? 'text-rose-500' : 'text-highlighted'">
              {{ summary.reminders_due_count }}
            </p>
          </div>
          <UIcon name="i-lucide-bell-ring" class="size-5 text-rose-500" />
        </div>
        <p class="mt-2 text-xs text-muted">Callbacks & overdue follow-ups ready for outreach</p>
      </UCard>

      <UCard class="cursor-pointer transition hover:border-amber-400" @click="activeTab = 'declined_deferred'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Declined / Deferred</p>
            <p class="mt-1 text-2xl font-bold text-amber-500">
              {{ summary.declined_or_deferred_count }}
            </p>
          </div>
          <UIcon name="i-lucide-calendar-clock" class="size-5 text-amber-500" />
        </div>
        <p class="mt-2 text-xs text-muted">Client declined service with feedback & next reminder set</p>
      </UCard>

      <UCard class="cursor-pointer transition hover:border-red-400" @click="activeTab = 'active'; severityFilter = 'CRITICAL'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Critical Filter Prompts</p>
            <p class="mt-1 text-2xl font-bold text-red-500">
              {{ summary.critical_count }}
            </p>
          </div>
          <UIcon name="i-lucide-triangle-alert" class="size-5 text-red-500" />
        </div>
        <p class="mt-2 text-xs text-muted">Exhausted media, terminal ΔP, or critical recovery</p>
      </UCard>

      <UCard class="cursor-pointer transition hover:border-emerald-400" @click="activeTab = 'dispatched'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Replacement Job Cards</p>
            <p class="mt-1 text-2xl font-bold text-emerald-500">
              {{ summary.job_card_created_count }}
            </p>
          </div>
          <UIcon name="i-lucide-clipboard-check" class="size-5 text-emerald-500" />
        </div>
        <p class="mt-2 text-xs text-muted">Client-approved prompts dispatched with ERPNext stock check</p>
      </UCard>
    </div>

    <!-- Queue Tabs + Filter Controls -->
    <UCard>
      <div class="flex flex-col gap-3">
        <div class="flex flex-wrap gap-2">
          <UButton
            size="xs"
            :variant="activeTab === 'active' ? 'solid' : 'soft'"
            @click="activeTab = 'active'"
          >
            Active Queue ({{ summary.open_count + summary.acknowledged_count }})
          </UButton>
          <UButton
            size="xs"
            :color="summary.reminders_due_count > 0 ? 'error' : 'neutral'"
            :variant="activeTab === 'reminders_due' ? 'solid' : 'soft'"
            @click="activeTab = 'reminders_due'"
          >
            Reminders Due ({{ summary.reminders_due_count }})
          </UButton>
          <UButton
            size="xs"
            color="warning"
            :variant="activeTab === 'declined_deferred' ? 'solid' : 'soft'"
            @click="activeTab = 'declined_deferred'"
          >
            Client Declined / Deferred ({{ summary.declined_or_deferred_count }})
          </UButton>
          <UButton
            size="xs"
            color="success"
            :variant="activeTab === 'dispatched' ? 'solid' : 'soft'"
            @click="activeTab = 'dispatched'"
          >
            Job Cards Created ({{ summary.job_card_created_count }})
          </UButton>
          <UButton
            size="xs"
            color="neutral"
            :variant="activeTab === 'resolved' ? 'solid' : 'soft'"
            @click="activeTab = 'resolved'"
          >
            Resolved ({{ summary.resolved_count }})
          </UButton>
          <UButton
            size="xs"
            color="neutral"
            :variant="activeTab === 'all' ? 'solid' : 'ghost'"
            @click="activeTab = 'all'"
          >
            All ({{ summary.total }})
          </UButton>
        </div>

        <div class="flex flex-col gap-3 md:flex-row md:items-center">
          <UInput
            v-model="searchQuery"
            icon="i-lucide-search"
            placeholder="Search asset, filter unit, client contact, feedback, ERPNext item..."
            class="flex-1"
          />
          <USelect
            v-model="severityFilter"
            class="w-full md:w-44"
            :items="[
              { label: 'All Severities', value: 'ALL' },
              { label: 'Critical', value: 'CRITICAL' },
              { label: 'Warning', value: 'WARNING' },
              { label: 'Info', value: 'INFO' },
            ]"
            value-key="value"
          />
          <USelect
            v-model="reasonFilter"
            class="w-full md:w-56"
            :items="[
              { label: 'All Engine Triggers', value: 'ALL' },
              { label: 'Filter Change Due', value: 'FILTER_CHANGE_DUE' },
              { label: 'Filter Replacement Soon', value: 'FILTER_CHANGE_WARNING' },
              { label: 'Auto-Head Mismatch', value: 'AUTO_HEAD_SETTING_MISMATCH' },
              { label: 'Auto-Head Check Overdue', value: 'AUTO_HEAD_CHECK_OVERDUE' },
              { label: 'Meter / Flow Anomaly', value: 'METER_OR_FLOW_ANOMALY' },
            ]"
            value-key="value"
          />
        </div>
      </div>
    </UCard>

    <!-- Notification Center Feed -->
    <div v-if="loading && prompts.length === 0" class="py-12 text-center text-sm text-muted">
      Loading Filter-Change Decision Engine prompts...
    </div>

    <UCard v-else-if="filteredPrompts.length === 0">
      <div class="py-10 text-center">
        <UIcon name="i-lucide-bell-off" class="mx-auto mb-2 size-8 text-muted" />
        <p class="font-medium text-highlighted">No notifications in this queue</p>
        <p class="mt-1 text-sm text-muted">
          Run the Filter-Change Decision Engine or adjust your queue filters to inspect other prompts.
        </p>
      </div>
    </UCard>

    <div v-else class="space-y-4">
      <UCard
        v-for="prompt in filteredPrompts"
        :key="prompt.prompt_id"
        class="border transition"
        :class="
          isReminderDue(prompt)
            ? 'border-rose-500/70'
            : prompt.severity === 'CRITICAL'
              ? 'border-red-500/40'
              : ''
        "
      >
        <div class="flex flex-col gap-4 xl:flex-row xl:items-start xl:justify-between">
          <!-- Left: Engine Alert + Evidence + Client Feedback -->
          <div class="min-w-0 flex-1 space-y-3">
            <div class="flex flex-wrap items-center gap-2">
              <UBadge :color="severityColor(prompt.severity)" variant="subtle" size="xs">
                {{ prompt.severity }}
              </UBadge>
              <UBadge color="info" variant="soft" size="xs">
                {{ formatPromptReasonLabel(prompt.prompt_reason) }}
              </UBadge>
              <UBadge :color="outcomeColor(prompt.follow_up_outcome)" variant="subtle" size="xs">
                {{ formatPromptOutcomeLabel(prompt.follow_up_outcome) }}
              </UBadge>
              <UBadge
                v-if="isReminderDue(prompt)"
                color="error"
                size="xs"
              >
                Callback Reminder Due
              </UBadge>
              <UBadge color="neutral" variant="outline" size="xs">
                {{ prompt.status.replaceAll('_', ' ') }}
              </UBadge>
              <span v-if="prompt.occurrence_count > 1" class="text-xs text-muted">
                · Triggered {{ prompt.occurrence_count }}×
              </span>
            </div>

            <div>
              <h2 class="text-base font-semibold text-highlighted">{{ prompt.title }}</h2>
              <p class="mt-1 text-sm text-toned">{{ prompt.summary }}</p>
              <p class="mt-1 text-xs text-muted">
                <strong>Recommended next step:</strong> {{ prompt.recommended_next_step }}
              </p>
            </div>

            <!-- Asset / Part Links & Evidence Telemetry -->
            <div class="flex flex-wrap items-center gap-2 text-xs">
              <UButton
                size="xs"
                variant="soft"
                icon="i-lucide-hash"
                :to="`/operations?channel=asset-${encodeURIComponent(prompt.asset_id)}`"
              >
                #asset-{{ prompt.asset_id.toLowerCase() }}
              </UButton>
              <UButton
                size="xs"
                variant="ghost"
                icon="i-lucide-activity"
                :to="`/analytics?assetId=${encodeURIComponent(prompt.asset_id)}`"
              >
                Asset Deep Dive
              </UButton>
              <UBadge v-if="prompt.quick_action_payload?.erpnext_item_code" size="xs" color="neutral" variant="soft">
                ERPNext: {{ prompt.quick_action_payload.erpnext_item_code }}
              </UBadge>
              <UBadge v-if="formatKes(prompt.quick_action_payload?.estimated_cost_kes)" size="xs" color="success" variant="subtle">
                Est. {{ formatKes(prompt.quick_action_payload?.estimated_cost_kes) }}
              </UBadge>
              <UBadge v-if="prompt.evidence_snapshot?.capacity_used_pct != null" size="xs" color="neutral" variant="outline">
                {{ prompt.evidence_snapshot.capacity_used_pct }}% used
              </UBadge>
              <UBadge v-if="prompt.evidence_snapshot?.estimated_rul_days != null" size="xs" color="neutral" variant="outline">
                ~{{ prompt.evidence_snapshot.estimated_rul_days }}d RUL
              </UBadge>
              <UBadge v-if="prompt.evidence_snapshot?.latest_pri_score != null" size="xs" color="warning" variant="outline">
                PRI {{ prompt.evidence_snapshot.latest_pri_score }}
              </UBadge>
            </div>

            <!-- Client Follow-Up Call & Decline Feedback Panel -->
            <div class="rounded-lg border border-default bg-elevated/50 p-3 text-xs">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div class="flex flex-wrap items-center gap-3">
                  <span class="font-semibold text-highlighted">
                    <UIcon name="i-lucide-phone" class="mr-1 inline size-3.5 text-primary" />
                    {{ prompt.contact_name || 'Client Contact Not Logged' }}
                  </span>
                  <a
                    v-if="prompt.contact_phone"
                    :href="`tel:${prompt.contact_phone}`"
                    class="font-medium text-primary hover:underline"
                  >
                    {{ prompt.contact_phone }}
                  </a>
                </div>
                <div class="flex items-center gap-1.5">
                  <UIcon name="i-lucide-calendar-clock" class="size-3.5 text-muted" />
                  <span :class="isReminderDue(prompt) ? 'font-semibold text-rose-500' : 'text-muted'">
                    Next reminder: {{ formatPromptDate(prompt.next_reminder_at) }}
                  </span>
                </div>
              </div>

              <p v-if="prompt.client_feedback" class="mt-2 rounded-md border border-default/60 bg-default px-2.5 py-2 text-toned">
                <strong>Client feedback:</strong> “{{ prompt.client_feedback }}”
              </p>
              <p v-else class="mt-1.5 text-muted">
                No client call feedback recorded yet. Call client and record approval or decline reason + next reminder date.
              </p>

              <!-- Collapsible Follow-Up History -->
              <div v-if="prompt.feedback_history && prompt.feedback_history.length > 0" class="mt-2">
                <button
                  type="button"
                  class="text-[11px] font-medium text-primary hover:underline"
                  @click="toggleHistory(prompt.prompt_id)"
                >
                  {{
                    expandedHistoryIds[prompt.prompt_id]
                      ? 'Hide call history'
                      : `View call & feedback history (${prompt.feedback_history.length})`
                  }}
                </button>
                <div
                  v-if="expandedHistoryIds[prompt.prompt_id]"
                  class="mt-2 space-y-1.5 border-l-2 border-primary/40 pl-3"
                >
                  <div
                    v-for="(entry, idx) in prompt.feedback_history"
                    :key="`${prompt.prompt_id}-hist-${idx}`"
                    class="text-[11px] text-muted"
                  >
                    <span class="font-semibold text-highlighted">{{ formatPromptOutcomeLabel(entry.outcome) }}</span>
                    · {{ formatPromptDate(entry.recorded_at) }}
                    <span v-if="entry.contact_name"> · {{ entry.contact_name }}</span>
                    <p v-if="entry.client_feedback" class="text-toned">{{ entry.client_feedback }}</p>
                    <p v-if="entry.next_reminder_at" class="text-amber-600 dark:text-amber-400">
                      Reminder set: {{ formatPromptDate(entry.next_reminder_at) }}
                    </p>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <!-- Right: Action Buttons -->
          <div class="flex shrink-0 flex-wrap gap-2 xl:w-56 xl:flex-col">
            <UButton
              size="sm"
              color="warning"
              variant="soft"
              icon="i-lucide-phone-off"
              class="justify-center"
              :disabled="prompt.status === 'RESOLVED'"
              @click="openFeedbackModal(prompt, 'CLIENT_DECLINED_SERVICE')"
            >
              Log Decline / Reminder
            </UButton>
            <UButton
              size="sm"
              variant="soft"
              icon="i-lucide-phone-call"
              class="justify-center"
              :disabled="prompt.status === 'RESOLVED'"
              @click="openFeedbackModal(prompt, 'CALL_SCHEDULED')"
            >
              Log Follow-Up Call
            </UButton>
            <UButton
              v-if="prompt.status !== 'JOB_CARD_CREATED' && prompt.status !== 'RESOLVED'"
              size="sm"
              color="success"
              icon="i-lucide-wrench"
              class="justify-center"
              @click="openDispatchModal(prompt)"
            >
              Create Replacement Job
            </UButton>
            <UButton
              v-else-if="prompt.linked_job_card_id"
              size="sm"
              variant="outline"
              icon="i-lucide-external-link"
              class="justify-center"
              to="/job-cards"
            >
              View Linked Job Card
            </UButton>
            <UButton
              v-if="prompt.status !== 'RESOLVED'"
              size="xs"
              color="neutral"
              variant="ghost"
              icon="i-lucide-check-circle-2"
              class="justify-center"
              @click="markResolved(prompt)"
            >
              Mark Resolved
            </UButton>
          </div>
        </div>
      </UCard>
    </div>

    <!-- Modal 1: Client Follow-Up Call, Decline Feedback & Next Reminder Date -->
    <UModal v-model:open="feedbackModalOpen">
      <template #content>
        <UCard v-if="feedbackTarget">
          <template #header>
            <div class="flex items-center justify-between gap-2">
              <div>
                <h2 class="font-semibold text-highlighted">Record Client Call & Follow-Up Reminder</h2>
                <p class="text-xs text-muted">{{ feedbackTarget.unit_name }} · {{ feedbackTarget.asset_id }}</p>
              </div>
              <UBadge :color="severityColor(feedbackTarget.severity)" variant="subtle" size="xs">
                {{ feedbackTarget.severity }}
              </UBadge>
            </div>
          </template>

          <div class="space-y-4">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Call Outcome</label>
                <USelect
                  v-model="feedbackForm.follow_up_outcome"
                  :items="FOLLOW_UP_OUTCOME_OPTIONS"
                  value-key="value"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Prompt Status</label>
                <USelect
                  v-model="feedbackForm.status"
                  :items="[
                    { label: 'Acknowledged (Follow-Up Active)', value: 'ACKNOWLEDGED' },
                    { label: 'Open (High Priority)', value: 'OPEN' },
                    { label: 'Resolved (No Further Action)', value: 'RESOLVED' },
                  ]"
                  value-key="value"
                />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Contact Person</label>
                <UInput v-model="feedbackForm.contact_name" placeholder="e.g. Peter Mutua (Plant Manager)" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Phone Number</label>
                <UInput v-model="feedbackForm.contact_phone" placeholder="+2547..." />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">
                Client Feedback (Why client declined / deferred or call summary)
              </label>
              <UTextarea
                v-model="feedbackForm.client_feedback"
                :rows="3"
                placeholder="Record exact reason given by client if they do not want to perform service now..."
              />
              <div class="mt-2 flex flex-wrap gap-1.5">
                <button
                  v-for="preset in QUICK_DECLINE_FEEDBACK_PRESETS"
                  :key="preset"
                  type="button"
                  class="rounded-md border border-default bg-elevated/60 px-2 py-1 text-left text-[11px] text-muted transition hover:border-primary hover:text-highlighted"
                  @click="feedbackForm.client_feedback = preset"
                >
                  + {{ preset.slice(0, 44) }}...
                </button>
              </div>
            </div>

            <div>
              <div class="mb-1 flex flex-wrap items-center justify-between gap-2">
                <label class="text-xs font-medium text-muted">Next Reminder Date & Time</label>
                <div class="flex flex-wrap gap-1">
                  <UButton size="xs" variant="soft" @click="setReminderOffsetDays(3)">+3 days</UButton>
                  <UButton size="xs" variant="soft" @click="setReminderOffsetDays(7)">+7 days</UButton>
                  <UButton size="xs" variant="soft" @click="setReminderOffsetDays(14)">+14 days</UButton>
                  <UButton size="xs" variant="soft" @click="setReminderOffsetDays(30)">+30 days</UButton>
                </div>
              </div>
              <UInput v-model="feedbackForm.next_reminder_local" type="datetime-local" />
              <p class="mt-1 text-[11px] text-muted">
                This reminder automatically appears in the Follow-Up Center queue and on the Operations Calendar.
              </p>
            </div>

            <label class="flex items-center gap-2 text-xs text-toned">
              <UCheckbox v-model="feedbackForm.post_follow_up_card" />
              <span>Also post a Follow-Up Call summary card to #asset-{{ feedbackTarget.asset_id.toLowerCase() }} chat</span>
            </label>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="feedbackTarget = null">Cancel</UButton>
              <UButton
                icon="i-lucide-save"
                :loading="savingFeedback"
                @click="submitFeedbackAndReminder"
              >
                Save Feedback & Set Reminder
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Modal 2: Dispatch Replacement Job Card from Prompt -->
    <UModal v-model:open="dispatchModalOpen">
      <template #content>
        <UCard v-if="dispatchTarget">
          <template #header>
            <h2 class="font-semibold text-highlighted">Dispatch Filter Replacement Job Card</h2>
          </template>

          <div class="space-y-3">
            <div class="rounded-lg border border-default bg-elevated/50 p-3 text-xs">
              <p class="font-semibold text-highlighted">{{ dispatchTarget.title }}</p>
              <p class="mt-1 text-muted">
                ERPNext Part: <strong>{{ dispatchTarget.quick_action_payload?.erpnext_item_code || 'PART-FILTER-MEDIA' }}</strong>
                <span v-if="formatKes(dispatchTarget.quick_action_payload?.estimated_cost_kes)">
                  · Est. {{ formatKes(dispatchTarget.quick_action_payload?.estimated_cost_kes) }}
                </span>
              </p>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Assigned Technician</label>
                <USelect
                  v-if="activeTechnicians.length > 0"
                  v-model="dispatchForm.assigned_technician"
                  :items="activeTechnicians.map(t => ({ label: t.label, value: t.value }))"
                />
                <UInput v-else v-model="dispatchForm.assigned_technician" placeholder="Select technician from /users" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Urgency</label>
                <USelect v-model="dispatchForm.urgency" :items="['Critical', 'High', 'Normal']" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Name</label>
                <UInput v-model="dispatchForm.client_name" placeholder="Client / Hospital / Plant" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Source Warehouse</label>
                <UInput v-model="dispatchForm.source_warehouse" placeholder="Main Depot - PURV" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Site Name</label>
                <UInput v-model="dispatchForm.site_name" placeholder="Site name" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Site Location</label>
                <UInput v-model="dispatchForm.site_location" placeholder="Nairobi / Machakos / Nakuru" />
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="dispatchTarget = null">Cancel</UButton>
              <UButton
                color="success"
                icon="i-lucide-wrench"
                :loading="dispatchingJob"
                @click="submitReplacementJobCard"
              >
                Create Replacement Job Card
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Floating Toast -->
    <div
      v-if="toastMessage"
      class="fixed bottom-6 right-6 z-50 rounded-lg px-4 py-3 text-sm font-semibold shadow-lg"
      :class="
        toastTone === 'error'
          ? 'bg-rose-500 text-white'
          : toastTone === 'success'
            ? 'bg-emerald-500 text-slate-950'
            : 'bg-cyan-400 text-slate-950'
      "
    >
      {{ toastMessage }}
    </div>
  </section>
</template>
