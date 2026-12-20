<script setup lang="ts">
import {
  FOLLOW_UP_OUTCOME_OPTIONS,
  LEGACY_FOLLOW_UP_OUTCOME_OPTIONS,
  LEGACY_FOLLOW_UP_STATUS_OPTIONS,
  LEGACY_SYSTEM_TYPE_OPTIONS,
  QUICK_DECLINE_FEEDBACK_PRESETS,
  QUOTE_OUTCOME_OPTIONS,
  QUOTE_STATUS_OPTIONS,
  computePromptsSummary,
  computeQuotesSummary,
  emptyLegacyClientsSummary,
  formatLegacyDueBadge,
  formatLegacyFlagLabel,
  formatPromptDate,
  formatPromptOutcomeLabel,
  formatPromptReasonLabel,
  formatQuoteDateShort,
  formatQuoteExpiryBadge,
  formatQuoteOutcomeLabel,
  formatQuotePrintingModeLabel,
  formatQuoteStatusLabel,
  isReminderDue,
  type AdminActionPromptRecord,
  type AdminPromptsResponse,
  type FollowUpOutcome,
  type LegacyClientRecord,
  type LegacyClientsResponse,
  type LegacyClientsSummary,
  type LegacyFollowUpOutcome,
  type LegacyFollowUpStatus,
  type LegacyImportPreviewResponse,
  type PersistedQuoteRecord,
  type PersistedQuotesResponse,
  type PromptStatus,
  type QuoteFollowUpOutcome,
  type QuoteFollowUpStatus,
} from '~/utils/maintenancePromptsCenter'

const route = useRoute()

// --- Data State ---
const prompts = ref<AdminActionPromptRecord[]>([])
const quotes = ref<PersistedQuoteRecord[]>([])
const legacyClients = ref<LegacyClientRecord[]>([])
const legacySummary = ref<LegacyClientsSummary>(emptyLegacyClientsSummary())
const dataSource = ref<'live' | 'preview'>('preview')
const loading = ref(false)
const quotesLoading = ref(false)
const legacyLoading = ref(false)
const evaluating = ref(false)
const savingFeedback = ref(false)
const savingQuoteFollowUp = ref(false)
const savingLegacyEdit = ref(false)
const dispatchingLegacyJob = ref(false)
const deletingLegacy = ref(false)
const quotePdfBusyId = ref<string | null>(null)
const dispatchingJob = ref(false)

// --- Filters & Tabs ---
type QueueTab = 'active' | 'legacy' | 'quotes' | 'reminders_due' | 'declined_deferred' | 'dispatched' | 'resolved' | 'all'
const activeTab = ref<QueueTab>(
  route.query.tab === 'quotes' ? 'quotes' : route.query.tab === 'legacy' ? 'legacy' : 'active',
)
const searchQuery = ref('')
const severityFilter = ref('ALL')
const reasonFilter = ref('ALL')
const quoteStatusFilter = ref('ALL')
const legacyBucketFilter = ref('ALL')
const legacyDuplicateGroupFilter = ref<string | null>(null)
const selectedLegacyIds = ref<string[]>([])
const expandedHistoryIds = ref<Record<string, boolean>>({})
const expandedQuoteHistoryIds = ref<Record<string, boolean>>({})
const expandedLegacyHistoryIds = ref<Record<string, boolean>>({})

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

const quoteFollowUpTarget = ref<PersistedQuoteRecord | null>(null)
const quoteFollowUpModalOpen = computed({
  get: () => quoteFollowUpTarget.value !== null,
  set: (val: boolean) => {
    if (!val) quoteFollowUpTarget.value = null
  },
})

const quoteFollowUpForm = reactive({
  status: 'FOLLOW_UP_ACTIVE' as QuoteFollowUpStatus,
  lpo_number: '',
  follow_up_outcome: 'AWAITING_LPO' as QuoteFollowUpOutcome,
  client_feedback: '',
  next_reminder_local: '',
  contact_name: '',
  contact_phone: '',
  assigned_to: 'Purveyor Support Desk',
  post_follow_up_card: true,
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

watch(() => route.query.tab, (tab) => {
  if (tab === 'quotes') activeTab.value = 'quotes'
  else if (tab === 'legacy') activeTab.value = 'legacy'
})

// --- Legacy Import & Modals State ---
const importLegacyModalOpen = ref(false)
const importRawJsonText = ref('')
const importFileName = ref('')
const importParsedPayload = ref<any>(null)
const importPreviewLoading = ref(false)
const importCommitLoading = ref(false)
const importPreviewData = ref<LegacyImportPreviewResponse | null>(null)
const importErrorText = ref('')

const legacyEditTarget = ref<LegacyClientRecord | null>(null)
const legacyEditModalOpen = computed({
  get: () => legacyEditTarget.value !== null,
  set: (val: boolean) => {
    if (!val) legacyEditTarget.value = null
  },
})

const legacyEditForm = reactive({
  client_name: '',
  contact_name: '',
  primary_phone: '',
  secondary_phone: '',
  site_location: '',
  raw_machine_type: '',
  normalized_system_type: 'RO Plant',
  next_due_date: '',
  has_open_fault: false,
  open_recommendation_text: '',
  follow_up_status: 'FOLLOW_UP_ACTIVE' as LegacyFollowUpStatus,
  follow_up_outcome: 'PENDING_CALL' as LegacyFollowUpOutcome,
  client_feedback: '',
  next_reminder_local: '',
  assigned_to: 'Purveyor Support Desk',
})

const legacyDispatchTarget = ref<LegacyClientRecord | null>(null)
const legacyDispatchModalOpen = computed({
  get: () => legacyDispatchTarget.value !== null,
  set: (val: boolean) => {
    if (!val) legacyDispatchTarget.value = null
  },
})

const legacyDispatchForm = reactive({
  assigned_technician: '',
  client_name: '',
  erpnext_customer_id: 'CUST-LEGACY',
  site_name: '',
  site_location: '',
  system_type: 'RO Plant',
  job_type: 'Quarterly Preventive Service',
  urgency: 'High',
  source_warehouse: 'Main Depot - PURV',
  pre_checklist_recommendation: '',
  work_done_description: '',
  create_asset_channel: true,
})

const legacyDeleteTargets = ref<LegacyClientRecord[]>([])
const legacyDeleteModalOpen = computed({
  get: () => legacyDeleteTargets.value.length > 0,
  set: (val: boolean) => {
    if (!val) legacyDeleteTargets.value = []
  },
})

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
const quotesSummary = computed(() => computeQuotesSummary(quotes.value))

const filteredLegacyClients = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  return legacyClients.value.filter((item) => {
    if (legacyDuplicateGroupFilter.value && item.duplicate_group_key !== legacyDuplicateGroupFilter.value) {
      return false
    }
    const b = legacyBucketFilter.value
    if (b === 'OVERDUE' && !(item.is_overdue && item.follow_up_status !== 'JOB_CARD_CREATED' && item.follow_up_status !== 'RESOLVED')) return false
    if (b === 'DUE_SOON' && !(item.is_due_soon && item.follow_up_status !== 'JOB_CARD_CREATED' && item.follow_up_status !== 'RESOLVED')) return false
    if (b === 'OPEN_FAULTS' && !(item.has_open_fault && item.follow_up_status !== 'JOB_CARD_CREATED' && item.follow_up_status !== 'RESOLVED')) return false
    if (b === 'DUPLICATES' && !item.is_potential_duplicate) return false
    if (b === 'MISSING_INFO' && !(item.data_quality_flags.includes('MISSING_PHONE') || item.data_quality_flags.includes('MISSING_LOCATION'))) return false
    if (b === 'PENDING_BALANCE' && !(item.pending_balance_kes > 0)) return false
    if (b === 'REMINDERS_DUE' && !item.is_reminder_due) return false
    if (b === 'DISPATCHED' && item.follow_up_status !== 'JOB_CARD_CREATED') return false

    if (!q) return true
    const haystack = [
      item.client_name,
      item.contact_name,
      item.primary_phone,
      item.secondary_phone,
      item.site_location,
      item.raw_machine_type,
      item.normalized_system_type,
      item.open_recommendation_text,
      item.latest_service_summary,
      item.client_feedback,
      item.linked_job_card_no || '',
    ]
      .join(' ')
      .toLowerCase()
    return haystack.includes(q)
  })
})

const filteredQuotes = computed(() => {
  const q = searchQuery.value.trim().toLowerCase()
  return quotes.value
    .filter((item) => {
      if (quoteStatusFilter.value === 'ACTIVE') {
        if (!((item.status === 'SENT' || item.status === 'FOLLOW_UP_ACTIVE') && !item.is_expired)) return false
      } else if (quoteStatusFilter.value === 'EXPIRING_SOON') {
        if (!item.is_expiring_soon) return false
      } else if (quoteStatusFilter.value === 'EXPIRED') {
        if (item.effective_status !== 'EXPIRED') return false
      } else if (quoteStatusFilter.value === 'APPROVED_LPO') {
        if (item.status !== 'APPROVED_LPO' && item.status !== 'CONVERTED_INVOICE') return false
      } else if (quoteStatusFilter.value === 'DECLINED') {
        if (item.status !== 'DECLINED') return false
      }

      if (!q) return true
      const haystack = [
        item.quote_number,
        item.customer_name,
        item.asset_name,
        item.asset_id || '',
        item.job_card_no || '',
        item.job_type,
        item.lpo_number,
        item.client_feedback,
        item.contact_name,
        item.site_name || '',
        item.site_location || '',
      ]
        .join(' ')
        .toLowerCase()
      return haystack.includes(q)
    })
    .sort((a, b) => {
      const rank = (x: PersistedQuoteRecord) => {
        if (x.is_reminder_due) return 4
        if (x.effective_status === 'EXPIRED') return 3
        if (x.is_expiring_soon) return 2
        if (x.status === 'SENT' || x.status === 'FOLLOW_UP_ACTIVE') return 1
        return 0
      }
      if (rank(a) !== rank(b)) return rank(b) - rank(a)
      return Date.parse(a.valid_until) - Date.parse(b.valid_until)
    })
})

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

function formatKes(value: unknown, allowZero = false): string {
  const num = Number(value ?? 0)
  if (!Number.isFinite(num)) return ''
  if (!allowZero && num <= 0) return ''
  return `KES ${num.toLocaleString('en-KE', { minimumFractionDigits: 2, maximumFractionDigits: 2 })}`
}

// --- API Actions ---
async function loadQuotes() {
  quotesLoading.value = true
  try {
    const res = await $fetch<PersistedQuotesResponse>('/api/quotes', { query: { limit: 200 } })
    quotes.value = res.quotes || []
  } catch {
    // Non-fatal if quotes endpoint unavailable
  } finally {
    quotesLoading.value = false
  }
}

async function loadLegacyClients() {
  legacyLoading.value = true
  try {
    const res = await $fetch<LegacyClientsResponse>('/api/legacy-clients', { query: { limit: 500 } })
    legacyClients.value = res.clients || []
    legacySummary.value = res.summary || emptyLegacyClientsSummary()
    const validIds = new Set(legacyClients.value.map(c => c.legacy_client_id))
    selectedLegacyIds.value = selectedLegacyIds.value.filter(id => validIds.has(id))
  } catch {
    // Non-fatal if legacy clients endpoint unavailable
  } finally {
    legacyLoading.value = false
  }
}

async function loadPrompts() {
  loading.value = true
  try {
    const [promptRes] = await Promise.all([
      $fetch<AdminPromptsResponse>('/api/prompts', { query: { limit: 200 } }),
      loadQuotes(),
      loadLegacyClients(),
    ])
    prompts.value = promptRes.prompts || []
    dataSource.value = promptRes.data_source
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load follow-up prompts', 'error')
  } finally {
    loading.value = false
  }
}

function openImportLegacyModal() {
  importErrorText.value = ''
  importPreviewData.value = null
  importParsedPayload.value = null
  importFileName.value = ''
  importRawJsonText.value = ''
  importLegacyModalOpen.value = true
}

async function handleLegacyFileChange(event: Event) {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  if (!file) return
  importFileName.value = file.name
  importErrorText.value = ''
  try {
    const text = await file.text()
    importRawJsonText.value = text
    await previewLegacyJsonImport(text)
  } catch (err: any) {
    importErrorText.value = err?.message || 'Failed to read selected JSON file'
  }
}

async function previewLegacyJsonImport(rawText?: string) {
  const text = (rawText ?? importRawJsonText.value).trim()
  if (!text) {
    importErrorText.value = 'Please choose a JSON export file or paste JSON first.'
    return
  }
  importErrorText.value = ''
  let parsed: any
  try {
    parsed = JSON.parse(text)
  } catch {
    importErrorText.value = 'Invalid JSON syntax. Please check the exported file.'
    return
  }
  importParsedPayload.value = parsed
  importPreviewLoading.value = true
  try {
    const res = await $fetch<LegacyImportPreviewResponse>('/api/legacy-clients/import/preview', {
      method: 'POST',
      body: { payload: parsed },
    })
    importPreviewData.value = res
  } catch (err: any) {
    importPreviewData.value = null
    importErrorText.value = err?.statusMessage || 'Failed to audit legacy JSON export'
  } finally {
    importPreviewLoading.value = false
  }
}

async function commitLegacyJsonImport() {
  if (!importParsedPayload.value || importCommitLoading.value) return
  importCommitLoading.value = true
  importErrorText.value = ''
  try {
    const res = await $fetch<{
      imported_count: number
      updated_count: number
      total_services_imported: number
      clients?: LegacyClientRecord[]
      summary?: LegacyClientsSummary
    }>('/api/legacy-clients/import/commit', {
      method: 'POST',
      body: { payload: importParsedPayload.value },
    })
    if (Array.isArray(res.clients)) {
      legacyClients.value = res.clients
    } else {
      await loadLegacyClients()
    }
    if (res.summary) {
      legacySummary.value = res.summary
    }
    importLegacyModalOpen.value = false
    activeTab.value = 'legacy'
    legacyBucketFilter.value = 'ALL'
    legacyDuplicateGroupFilter.value = null
    notify(
      `Imported ${res.imported_count} new & updated ${res.updated_count} legacy client(s) (${res.total_services_imported} service logs). Duplicates preserved for manual review.`,
      'success',
    )
  } catch (err: any) {
    importErrorText.value = err?.statusMessage || 'Failed to commit legacy import'
  } finally {
    importCommitLoading.value = false
  }
}

function toggleLegacySelection(id: string) {
  const idx = selectedLegacyIds.value.indexOf(id)
  if (idx >= 0) {
    selectedLegacyIds.value.splice(idx, 1)
  } else {
    selectedLegacyIds.value.push(id)
  }
}

function selectAllVisibleLegacy() {
  selectedLegacyIds.value = filteredLegacyClients.value.map(c => c.legacy_client_id)
}

function clearLegacySelection() {
  selectedLegacyIds.value = []
}

function filterByDuplicateGroup(groupKey: string) {
  legacyBucketFilter.value = 'DUPLICATES'
  legacyDuplicateGroupFilter.value = legacyDuplicateGroupFilter.value === groupKey ? null : groupKey
}

function toggleLegacyHistory(id: string) {
  expandedLegacyHistoryIds.value[id] = !expandedLegacyHistoryIds.value[id]
}

function openLegacyEditModal(client: LegacyClientRecord) {
  legacyEditTarget.value = client
  legacyEditForm.client_name = client.client_name
  legacyEditForm.contact_name = client.contact_name || ''
  legacyEditForm.primary_phone = client.primary_phone || ''
  legacyEditForm.secondary_phone = client.secondary_phone || ''
  legacyEditForm.site_location = client.site_location || ''
  legacyEditForm.raw_machine_type = client.raw_machine_type || ''
  legacyEditForm.normalized_system_type = client.normalized_system_type || 'RO Plant'
  legacyEditForm.next_due_date = client.next_due_date || ''
  legacyEditForm.has_open_fault = Boolean(client.has_open_fault)
  legacyEditForm.open_recommendation_text = client.open_recommendation_text || ''
  legacyEditForm.follow_up_status = (client.follow_up_status || 'FOLLOW_UP_ACTIVE') as LegacyFollowUpStatus
  legacyEditForm.follow_up_outcome = (client.follow_up_outcome || 'PENDING_CALL') as LegacyFollowUpOutcome
  legacyEditForm.client_feedback = client.client_feedback || ''
  legacyEditForm.next_reminder_local = client.next_reminder_at ? toLocalDateTimeInput(client.next_reminder_at) : ''
  legacyEditForm.assigned_to = 'Purveyor Support Desk'
}

function setLegacyReminderOffsetDays(days: number) {
  const target = new Date(Date.now() + days * 86_400_000)
  target.setHours(9, 0, 0, 0)
  legacyEditForm.next_reminder_local = toLocalDateTimeInput(target.toISOString())
}

async function submitLegacyEdit() {
  const target = legacyEditTarget.value
  if (!target || savingLegacyEdit.value) return
  savingLegacyEdit.value = true
  try {
    const nextReminderIso = legacyEditForm.next_reminder_local
      ? new Date(legacyEditForm.next_reminder_local).toISOString()
      : undefined
    const res = await $fetch<{ client?: LegacyClientRecord; summary?: LegacyClientsSummary }>(
      `/api/legacy-clients/${encodeURIComponent(target.legacy_client_id)}`,
      {
        method: 'PATCH',
        body: {
          client_name: legacyEditForm.client_name.trim(),
          contact_name: legacyEditForm.contact_name.trim(),
          primary_phone: legacyEditForm.primary_phone.trim(),
          secondary_phone: legacyEditForm.secondary_phone.trim(),
          site_location: legacyEditForm.site_location.trim(),
          raw_machine_type: legacyEditForm.raw_machine_type.trim(),
          normalized_system_type: legacyEditForm.normalized_system_type,
          next_due_date: legacyEditForm.next_due_date.trim() || null,
          has_open_fault: legacyEditForm.has_open_fault,
          open_recommendation_text: legacyEditForm.open_recommendation_text.trim(),
          follow_up_status: legacyEditForm.follow_up_status,
          follow_up_outcome: legacyEditForm.follow_up_outcome,
          client_feedback: legacyEditForm.client_feedback.trim(),
          next_reminder_at: nextReminderIso,
          clear_next_reminder: !legacyEditForm.next_reminder_local,
          assigned_to: legacyEditForm.assigned_to.trim() || 'Purveyor Support Desk',
        },
      },
    )
    if (res.client) {
      const idx = legacyClients.value.findIndex(c => c.legacy_client_id === target.legacy_client_id)
      if (idx >= 0) legacyClients.value[idx] = res.client
    }
    if (res.summary) legacySummary.value = res.summary
    legacyEditTarget.value = null
    notify(`Saved follow-up & site details for ${target.client_name}`, 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to update legacy client', 'error')
  } finally {
    savingLegacyEdit.value = false
  }
}

function openLegacyDispatchModal(client: LegacyClientRecord) {
  legacyDispatchTarget.value = client
  legacyDispatchForm.assigned_technician = defaultTechnicianId.value || legacyDispatchForm.assigned_technician
  legacyDispatchForm.client_name = client.client_name
  legacyDispatchForm.erpnext_customer_id = 'CUST-LEGACY'
  legacyDispatchForm.site_name = `${client.client_name} - ${client.site_location || 'Site'}`
  legacyDispatchForm.site_location = client.site_location && client.site_location.toLowerCase() !== 'pending'
    ? client.site_location
    : ''
  legacyDispatchForm.system_type = client.normalized_system_type || 'RO Plant'
  legacyDispatchForm.job_type = client.has_open_fault ? 'Breakdown & Fault Repair' : 'Quarterly Preventive Service'
  legacyDispatchForm.urgency = client.has_open_fault ? 'Critical' : client.is_overdue ? 'High' : 'Normal'
  legacyDispatchForm.source_warehouse = 'Main Depot - PURV'
  const notes: string[] = []
  if (client.open_recommendation_text) notes.push(`Prior Fault / Recommendation: ${client.open_recommendation_text}`)
  if (client.latest_service_summary) notes.push(`Last Service (${client.latest_service_date || 'Legacy'}): ${client.latest_service_summary}`)
  if (client.raw_machine_type) notes.push(`Equipment: ${client.raw_machine_type}`)
  if (client.primary_phone) notes.push(`Contact: ${client.primary_phone}${client.contact_name ? ` (${client.contact_name})` : ''}`)
  legacyDispatchForm.pre_checklist_recommendation = notes.join('\n')
  legacyDispatchForm.work_done_description = client.has_open_fault
    ? `Resolve reported issue: ${client.open_recommendation_text.slice(0, 120)}`
    : `Preventive maintenance & filter check (${client.raw_machine_type || client.normalized_system_type})`
  legacyDispatchForm.create_asset_channel = true
}

async function submitLegacyJobCardDispatch() {
  const target = legacyDispatchTarget.value
  if (!target || dispatchingLegacyJob.value) return
  if (!legacyDispatchForm.assigned_technician.trim()) {
    notify('Please select a technician to dispatch the Job Card.', 'error')
    return
  }
  if (!legacyDispatchForm.site_location.trim()) {
    notify('Please enter the site location before dispatching.', 'error')
    return
  }
  dispatchingLegacyJob.value = true
  try {
    const res = await $fetch<{
      client?: LegacyClientRecord
      job_card?: { id?: string; job_card_no?: string }
      summary?: LegacyClientsSummary
    }>(`/api/legacy-clients/${encodeURIComponent(target.legacy_client_id)}/create-job-card`, {
      method: 'POST',
      body: {
        assigned_technician: legacyDispatchForm.assigned_technician.trim(),
        client_name: legacyDispatchForm.client_name.trim(),
        erpnext_customer_id: legacyDispatchForm.erpnext_customer_id.trim() || 'CUST-LEGACY',
        site_name: legacyDispatchForm.site_name.trim(),
        site_location: legacyDispatchForm.site_location.trim(),
        system_type: legacyDispatchForm.system_type,
        job_type: legacyDispatchForm.job_type.trim() || 'Quarterly Preventive Service',
        urgency: legacyDispatchForm.urgency,
        source_warehouse: legacyDispatchForm.source_warehouse.trim() || 'Main Depot - PURV',
        pre_checklist_recommendation: legacyDispatchForm.pre_checklist_recommendation.trim(),
        work_done_description: legacyDispatchForm.work_done_description.trim(),
        create_asset_channel: legacyDispatchForm.create_asset_channel,
      },
    })
    if (res.client) {
      const idx = legacyClients.value.findIndex(c => c.legacy_client_id === target.legacy_client_id)
      if (idx >= 0) legacyClients.value[idx] = res.client
    } else {
      await loadLegacyClients()
    }
    if (res.summary) legacySummary.value = res.summary
    legacyDispatchTarget.value = null
    notify(`Dispatched Job Card ${res.job_card?.job_card_no || ''} for ${target.client_name}`, 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to dispatch Job Card from legacy client', 'error')
  } finally {
    dispatchingLegacyJob.value = false
  }
}

function requestDeleteLegacyClient(client: LegacyClientRecord) {
  legacyDeleteTargets.value = [client]
}

function requestBulkDeleteLegacyClients() {
  const idSet = new Set(selectedLegacyIds.value)
  legacyDeleteTargets.value = legacyClients.value.filter(c => idSet.has(c.legacy_client_id))
}

async function confirmDeleteLegacyClients() {
  if (legacyDeleteTargets.value.length === 0 || deletingLegacy.value) return
  deletingLegacy.value = true
  try {
    const targets = [...legacyDeleteTargets.value]
    if (targets.length === 1) {
      await $fetch(`/api/legacy-clients/${encodeURIComponent(targets[0]!.legacy_client_id)}`, {
        method: 'DELETE',
      })
    } else {
      await $fetch('/api/legacy-clients/bulk-delete', {
        method: 'POST',
        body: { legacy_client_ids: targets.map(t => t.legacy_client_id) },
      })
    }
    const deletedIds = new Set(targets.map(t => t.legacy_client_id))
    selectedLegacyIds.value = selectedLegacyIds.value.filter(id => !deletedIds.has(id))
    legacyDeleteTargets.value = []
    await loadLegacyClients()
    notify(
      targets.length === 1
        ? `Deleted legacy record for ${targets[0]!.client_name} and updated duplicate counts`
        : `Deleted ${targets.length} reviewed legacy records and updated duplicate counts`,
      'success',
    )
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to delete legacy record(s)', 'error')
  } finally {
    deletingLegacy.value = false
  }
}

function legacyStatusColor(status: string): 'error' | 'warning' | 'success' | 'info' | 'neutral' {
  switch (status) {
    case 'JOB_CARD_CREATED':
      return 'success'
    case 'FOLLOW_UP_ACTIVE':
      return 'info'
    case 'DEFERRED':
      return 'warning'
    case 'DECLINED':
      return 'error'
    case 'RESOLVED':
      return 'neutral'
    default:
      return 'neutral'
  }
}

function setQuoteReminderOffsetDays(days: number) {
  const target = new Date(Date.now() + days * 86_400_000)
  target.setHours(9, 0, 0, 0)
  quoteFollowUpForm.next_reminder_local = toLocalDateTimeInput(target.toISOString())
}

function setQuoteReminderBeforeExpiry() {
  const target = quoteFollowUpTarget.value
  if (!target?.valid_until) return
  const expiryMs = Date.parse(target.valid_until)
  if (!Number.isFinite(expiryMs)) return
  const reminderMs = Math.max(Date.now() + 3_600_000, expiryMs - 2 * 86_400_000)
  const dt = new Date(reminderMs)
  dt.setHours(9, 0, 0, 0)
  quoteFollowUpForm.next_reminder_local = toLocalDateTimeInput(dt.toISOString())
}

function openQuoteFollowUpModal(quote: PersistedQuoteRecord, defaultStatus?: QuoteFollowUpStatus) {
  quoteFollowUpTarget.value = quote
  quoteFollowUpForm.status = defaultStatus || ((quote.status as QuoteFollowUpStatus) || 'FOLLOW_UP_ACTIVE')
  quoteFollowUpForm.lpo_number = quote.lpo_number || ''
  quoteFollowUpForm.follow_up_outcome =
    defaultStatus === 'APPROVED_LPO'
      ? 'CLIENT_APPROVED'
      : defaultStatus === 'DECLINED'
        ? 'CLIENT_DECLINED'
        : ((quote.follow_up_outcome as QuoteFollowUpOutcome) || 'AWAITING_LPO')
  quoteFollowUpForm.client_feedback = quote.client_feedback || ''
  quoteFollowUpForm.contact_name = quote.contact_name || ''
  quoteFollowUpForm.contact_phone = quote.contact_phone || ''
  quoteFollowUpForm.assigned_to = 'Purveyor Support Desk'
  quoteFollowUpForm.post_follow_up_card = Boolean(quote.asset_id)
  if (quote.next_reminder_at) {
    quoteFollowUpForm.next_reminder_local = toLocalDateTimeInput(quote.next_reminder_at)
  } else {
    setQuoteReminderBeforeExpiry()
  }
}

async function submitQuoteFollowUp() {
  const target = quoteFollowUpTarget.value
  if (!target || savingQuoteFollowUp.value) return
  savingQuoteFollowUp.value = true
  try {
    const nextReminderIso = quoteFollowUpForm.next_reminder_local
      ? new Date(quoteFollowUpForm.next_reminder_local).toISOString()
      : undefined
    const res = await $fetch<{ quote: PersistedQuoteRecord }>(
      `/api/quotes/${encodeURIComponent(target.quote_id)}/follow-up`,
      {
        method: 'PATCH',
        body: {
          status: quoteFollowUpForm.status,
          lpo_number: quoteFollowUpForm.lpo_number.trim(),
          follow_up_outcome: quoteFollowUpForm.follow_up_outcome,
          client_feedback: quoteFollowUpForm.client_feedback.trim(),
          next_reminder_at: nextReminderIso,
          contact_name: quoteFollowUpForm.contact_name.trim(),
          contact_phone: quoteFollowUpForm.contact_phone.trim(),
          assigned_to: quoteFollowUpForm.assigned_to.trim() || 'Purveyor Support Desk',
          post_follow_up_card: quoteFollowUpForm.post_follow_up_card,
        },
      },
    )
    const idx = quotes.value.findIndex(q => q.quote_id === target.quote_id)
    if (idx >= 0 && res.quote) {
      quotes.value[idx] = res.quote
    } else {
      await loadQuotes()
    }
    quoteFollowUpTarget.value = null
    notify(`Updated quotation ${target.quote_number} follow-up${quoteFollowUpForm.lpo_number.trim() ? ` (LPO ${quoteFollowUpForm.lpo_number.trim()})` : ''}`, 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to update quotation follow-up', 'error')
  } finally {
    savingQuoteFollowUp.value = false
  }
}

async function openStoredQuotePdf(quote: PersistedQuoteRecord, mode: 'preview' | 'download') {
  quotePdfBusyId.value = quote.quote_id
  try {
    const res = await fetch(
      `/api/quotes/${encodeURIComponent(quote.quote_id)}/pdf${mode === 'preview' ? '?inline=true' : ''}`,
    )
    if (!res.ok) {
      const errJson = await res.json().catch(() => null)
      throw new Error(errJson?.statusMessage || `Failed to load Quote PDF (${res.status})`)
    }
    const blob = await res.blob()
    const blobUrl = URL.createObjectURL(blob)
    const disp = res.headers.get('content-disposition') || ''
    const match = disp.match(/filename="([^"]+)"/)
    const filename = match?.[1] || `${quote.quote_number}.pdf`
    if (mode === 'preview') {
      window.open(blobUrl, '_blank', 'noopener')
      setTimeout(() => URL.revokeObjectURL(blobUrl), 60_000)
    } else {
      const link = document.createElement('a')
      link.href = blobUrl
      link.download = filename
      document.body.appendChild(link)
      link.click()
      document.body.removeChild(link)
      setTimeout(() => URL.revokeObjectURL(blobUrl), 5_000)
    }
  } catch (err: any) {
    notify(err?.message || 'Failed to load quotation PDF', 'error')
  } finally {
    quotePdfBusyId.value = null
  }
}

function quoteStatusColor(status: string): 'error' | 'warning' | 'success' | 'info' | 'neutral' {
  switch (status) {
    case 'APPROVED_LPO':
    case 'CONVERTED_INVOICE':
      return 'success'
    case 'EXPIRED':
      return 'error'
    case 'FOLLOW_UP_ACTIVE':
      return 'warning'
    case 'DECLINED':
      return 'neutral'
    default:
      return 'info'
  }
}

function toggleQuoteHistory(quoteId: string) {
  expandedQuoteHistoryIds.value[quoteId] = !expandedQuoteHistoryIds.value[quoteId]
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
          variant="outline"
          color="primary"
          icon="i-lucide-upload"
          @click="openImportLegacyModal"
        >
          Import Legacy JSON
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
    <div class="grid gap-4 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
      <UCard class="cursor-pointer transition hover:border-cyan-400" @click="activeTab = 'legacy'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Legacy Clients</p>
            <p class="mt-1 text-2xl font-bold text-cyan-500">
              {{ legacySummary.total }}
            </p>
          </div>
          <UIcon name="i-lucide-database-zap" class="size-5 text-cyan-500" />
        </div>
        <p class="mt-2 text-xs text-muted">
          {{ legacySummary.overdue_count }} overdue
          <span v-if="legacySummary.open_fault_count > 0" class="font-semibold text-rose-500"> · {{ legacySummary.open_fault_count }} faults</span>
          <span v-if="legacySummary.duplicate_rows_count > 0" class="font-semibold text-amber-500"> · {{ legacySummary.duplicate_rows_count }} dupes</span>
        </p>
      </UCard>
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
        <p class="mt-2 text-xs text-muted">Callbacks &amp; overdue follow-ups ready for outreach</p>
      </UCard>

      <UCard class="cursor-pointer transition hover:border-primary" @click="activeTab = 'quotes'">
        <div class="flex items-start justify-between">
          <div>
            <p class="text-xs font-medium uppercase tracking-wider text-muted">Quotation Follow-Ups</p>
            <p class="mt-1 text-2xl font-bold text-primary">
              {{ quotesSummary.total }}
            </p>
          </div>
          <UIcon name="i-lucide-file-text" class="size-5 text-primary" />
        </div>
        <p class="mt-2 text-xs text-muted">
          {{ quotesSummary.active_count }} active
          <span v-if="quotesSummary.expiring_soon_count > 0" class="font-semibold text-amber-500"> · {{ quotesSummary.expiring_soon_count }} expiring</span>
          <span v-if="quotesSummary.expired_count > 0" class="font-semibold text-rose-500"> · {{ quotesSummary.expired_count }} expired</span>
        </p>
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
        <p class="mt-2 text-xs text-muted">Client declined service with feedback &amp; next reminder set</p>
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
            :color="legacySummary.open_fault_count > 0 ? 'error' : legacySummary.overdue_count > 0 ? 'warning' : 'info'"
            :variant="activeTab === 'legacy' ? 'solid' : 'soft'"
            icon="i-lucide-database"
            @click="activeTab = 'legacy'"
          >
            Legacy Clients ({{ legacySummary.total }})
          </UButton>
          <UButton
            size="xs"
            :color="quotesSummary.expired_count > 0 ? 'error' : quotesSummary.expiring_soon_count > 0 ? 'warning' : 'primary'"
            :variant="activeTab === 'quotes' ? 'solid' : 'soft'"
            icon="i-lucide-file-text"
            @click="activeTab = 'quotes'"
          >
            Quotations ({{ quotesSummary.total }})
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
            All Prompts ({{ summary.total }})
          </UButton>
        </div>

        <div v-if="activeTab === 'legacy'" class="space-y-3">
          <div class="flex flex-col gap-3 md:flex-row md:items-center">
            <UInput
              v-model="searchQuery"
              icon="i-lucide-search"
              placeholder="Search legacy client, site location, phone, machine type, fault report, service history..."
              class="flex-1"
            />
            <USelect
              v-model="legacyBucketFilter"
              class="w-full md:w-64"
              :items="[
                { label: `All Imported (${legacySummary.total})`, value: 'ALL' },
                { label: `Overdue Services (${legacySummary.overdue_count})`, value: 'OVERDUE' },
                { label: `Due Soon ≤ 14d (${legacySummary.due_soon_count})`, value: 'DUE_SOON' },
                { label: `Open Faults / Recs (${legacySummary.open_fault_count})`, value: 'OPEN_FAULTS' },
                { label: `Duplicates to Review (${legacySummary.duplicate_rows_count})`, value: 'DUPLICATES' },
                { label: `Missing Phone / Location (${legacySummary.missing_contact_or_location_count})`, value: 'MISSING_INFO' },
                { label: `Pending Balance (${legacySummary.pending_balance_count})`, value: 'PENDING_BALANCE' },
                { label: `Reminders Due (${legacySummary.reminders_due_count})`, value: 'REMINDERS_DUE' },
                { label: `Job Cards Dispatched (${legacySummary.dispatched_count})`, value: 'DISPATCHED' },
              ]"
              value-key="value"
            />
            <UButton
              size="sm"
              variant="soft"
              color="primary"
              icon="i-lucide-upload"
              @click="openImportLegacyModal"
            >
              Import JSON
            </UButton>
          </div>

          <div
            v-if="legacyDuplicateGroupFilter || selectedLegacyIds.length > 0 || legacyBucketFilter === 'DUPLICATES'"
            class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-amber-500/40 bg-amber-500/10 px-3 py-2 text-xs"
          >
            <div class="flex flex-wrap items-center gap-2">
              <span v-if="legacyDuplicateGroupFilter" class="font-semibold text-amber-600 dark:text-amber-300">
                Reviewing duplicate group: {{ legacyDuplicateGroupFilter }}
              </span>
              <span v-else class="text-toned">
                Duplicate records are preserved side-by-side so you can inspect service history and delete unwanted copies.
              </span>
              <UButton
                v-if="legacyDuplicateGroupFilter"
                size="xs"
                variant="ghost"
                color="neutral"
                icon="i-lucide-x"
                @click="legacyDuplicateGroupFilter = null"
              >
                Show All Groups
              </UButton>
            </div>
            <div class="flex flex-wrap items-center gap-2">
              <UButton
                v-if="filteredLegacyClients.length > 0"
                size="xs"
                variant="soft"
                color="neutral"
                @click="selectAllVisibleLegacy"
              >
                Select Visible ({{ filteredLegacyClients.length }})
              </UButton>
              <UButton
                v-if="selectedLegacyIds.length > 0"
                size="xs"
                variant="ghost"
                color="neutral"
                @click="clearLegacySelection"
              >
                Clear ({{ selectedLegacyIds.length }})
              </UButton>
              <UButton
                v-if="selectedLegacyIds.length > 0"
                size="xs"
                color="error"
                icon="i-lucide-trash-2"
                @click="requestBulkDeleteLegacyClients"
              >
                Delete Selected ({{ selectedLegacyIds.length }})
              </UButton>
            </div>
          </div>
        </div>

        <div v-else-if="activeTab === 'quotes'" class="flex flex-col gap-3 md:flex-row md:items-center">
          <UInput
            v-model="searchQuery"
            icon="i-lucide-search"
            placeholder="Search quote #, client, asset, job card, LPO number, feedback..."
            class="flex-1"
          />
          <USelect
            v-model="quoteStatusFilter"
            class="w-full md:w-56"
            :items="[
              { label: 'All Quotations', value: 'ALL' },
              { label: 'Active (Within Validity)', value: 'ACTIVE' },
              { label: 'Expiring Soon (≤ 3 days)', value: 'EXPIRING_SOON' },
              { label: 'Expired', value: 'EXPIRED' },
              { label: 'Approved (LPO Received)', value: 'APPROVED_LPO' },
              { label: 'Declined', value: 'DECLINED' },
            ]"
            value-key="value"
          />
          <UButton
            to="/job-cards"
            size="sm"
            variant="soft"
            icon="i-lucide-file-plus"
          >
            New Quote PDF
          </UButton>
        </div>

        <div v-else class="flex flex-col gap-3 md:flex-row md:items-center">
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

    <!-- Persisted Quotations Follow-Up Feed -->
    <template v-if="activeTab === 'quotes'">
      <div v-if="quotesLoading && quotes.length === 0" class="py-12 text-center text-sm text-muted">
        Loading persisted quotations &amp; expiry schedule...
      </div>

      <UCard v-else-if="filteredQuotes.length === 0">
        <div class="py-10 text-center">
          <UIcon name="i-lucide-file-text" class="mx-auto mb-2 size-8 text-muted" />
          <p class="font-medium text-highlighted">No persisted quotations in this view</p>
          <p class="mt-1 text-sm text-muted">
            Generate a Client Quote PDF (Price-Sensitive Clients or Standard Itemized) from Job Cards to automatically track its expiry &amp; follow-ups here.
          </p>
          <UButton class="mt-4" to="/job-cards" icon="i-lucide-file-plus" size="sm">
            Go to Job Cards &amp; Generate Quote
          </UButton>
        </div>
      </UCard>

      <div v-else class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-default bg-elevated/40 px-4 py-2.5 text-xs">
          <span class="text-muted">
            Showing <strong class="text-highlighted">{{ filteredQuotes.length }}</strong> quotation(s) · Active Pipeline:
            <strong class="text-primary">{{ formatKes(quotesSummary.active_pipeline_kes, true) }}</strong>
          </span>
          <span class="text-muted">
            Approved (LPO): <strong class="text-emerald-600 dark:text-emerald-400">{{ quotesSummary.approved_count }}</strong> ·
            Expiring Soon: <strong class="text-amber-500">{{ quotesSummary.expiring_soon_count }}</strong> ·
            Expired: <strong class="text-rose-500">{{ quotesSummary.expired_count }}</strong>
          </span>
        </div>

        <UCard
          v-for="quote in filteredQuotes"
          :key="quote.quote_id"
          class="border transition"
          :class="
            quote.effective_status === 'EXPIRED'
              ? 'border-rose-500/70'
              : quote.is_expiring_soon
                ? 'border-amber-500/60'
                : quote.status === 'APPROVED_LPO'
                  ? 'border-emerald-500/40'
                  : ''
          "
        >
          <div class="flex flex-col gap-4 xl:flex-row xl:items-start xl:justify-between">
            <!-- Left: Quote Metadata, Expiry Countdown, Financials & Follow-Up -->
            <div class="min-w-0 flex-1 space-y-3">
              <div class="flex flex-wrap items-center gap-2">
                <UBadge :color="formatQuoteExpiryBadge(quote).color" variant="solid" size="xs">
                  {{ formatQuoteExpiryBadge(quote).label }}
                </UBadge>
                <UBadge :color="quoteStatusColor(quote.effective_status)" variant="subtle" size="xs">
                  {{ formatQuoteStatusLabel(quote.effective_status) }}
                </UBadge>
                <UBadge
                  :color="quote.printing_mode === 'PRICE_SENSITIVE_CLIENTS' ? 'primary' : 'neutral'"
                  variant="soft"
                  size="xs"
                >
                  {{ formatQuotePrintingModeLabel(quote.printing_mode) }}
                </UBadge>
                <UBadge v-if="quote.lpo_number" color="success" variant="outline" size="xs">
                  LPO: {{ quote.lpo_number }}
                </UBadge>
                <UBadge v-if="quote.is_reminder_due" color="error" size="xs">
                  Follow-Up Due
                </UBadge>
              </div>

              <div class="flex flex-wrap items-baseline justify-between gap-2">
                <div>
                  <h2 class="text-base font-semibold text-highlighted">
                    {{ quote.quote_number }} · {{ quote.customer_name }}
                  </h2>
                  <p class="mt-0.5 text-sm text-toned">
                    {{ quote.asset_name }}
                    <span v-if="quote.job_type" class="text-muted"> · {{ quote.job_type }}</span>
                  </p>
                  <p class="mt-0.5 text-xs text-muted">
                    Issued {{ formatQuoteDateShort(quote.issued_at) }} · Valid {{ quote.valid_days }} days (expires {{ formatQuoteDateShort(quote.valid_until) }})
                    <span v-if="quote.job_card_no"> · Job Card {{ quote.job_card_no }}</span>
                    <span v-if="quote.site_name || quote.site_location"> · {{ [quote.site_name, quote.site_location].filter(Boolean).join(' — ') }}</span>
                  </p>
                </div>
                <div class="text-left sm:text-right">
                  <p class="text-[11px] uppercase tracking-wide text-muted">Total Quote</p>
                  <p class="text-lg font-bold text-primary">{{ formatKes(quote.grand_total_kes, true) }}</p>
                  <p class="text-[11px] text-muted">
                    Sub {{ formatKes(quote.subtotal_kes, true) }}
                    <span v-if="quote.discount_kes > 0"> · Disc -{{ formatKes(quote.discount_kes, true) }}</span>
                    <span v-if="quote.tax_amount_kes > 0"> · Tax {{ formatKes(quote.tax_amount_kes, true) }}</span>
                  </p>
                </div>
              </div>

              <!-- Client Follow-Up & Expiry Reminder Panel -->
              <div class="rounded-lg border border-default bg-elevated/50 p-3 text-xs">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div class="flex flex-wrap items-center gap-3">
                    <span class="font-semibold text-highlighted">
                      <UIcon name="i-lucide-phone" class="mr-1 inline size-3.5 text-primary" />
                      {{ quote.contact_name || 'Client Contact Not Logged' }}
                    </span>
                    <a
                      v-if="quote.contact_phone"
                      :href="`tel:${quote.contact_phone}`"
                      class="font-medium text-primary hover:underline"
                    >
                      {{ quote.contact_phone }}
                    </a>
                    <UBadge color="neutral" variant="soft" size="xs">
                      {{ formatQuoteOutcomeLabel(quote.follow_up_outcome) }}
                    </UBadge>
                  </div>
                  <div class="flex items-center gap-1.5">
                    <UIcon name="i-lucide-calendar-clock" class="size-3.5 text-muted" />
                    <span :class="quote.is_reminder_due ? 'font-semibold text-rose-500' : 'text-muted'">
                      Next follow-up: {{ formatPromptDate(quote.next_reminder_at) }}
                    </span>
                  </div>
                </div>

                <p v-if="quote.client_feedback" class="mt-2 rounded-md border border-default/60 bg-default px-2.5 py-2 text-toned">
                  <strong>Client note:</strong> “{{ quote.client_feedback }}”
                </p>
                <p v-else class="mt-1.5 text-muted">
                  Awaiting client confirmation before expiry ({{ formatQuoteDateShort(quote.valid_until) }}). Record call feedback or LPO number below.
                </p>

                <div v-if="quote.feedback_history && quote.feedback_history.length > 0" class="mt-2">
                  <button
                    type="button"
                    class="text-[11px] font-medium text-primary hover:underline"
                    @click="toggleQuoteHistory(quote.quote_id)"
                  >
                    {{
                      expandedQuoteHistoryIds[quote.quote_id]
                        ? 'Hide follow-up history'
                        : `View follow-up history (${quote.feedback_history.length})`
                    }}
                  </button>
                  <div
                    v-if="expandedQuoteHistoryIds[quote.quote_id]"
                    class="mt-2 space-y-1.5 border-l-2 border-primary/40 pl-3"
                  >
                    <div
                      v-for="(entry, idx) in quote.feedback_history"
                      :key="`${quote.quote_id}-qhist-${idx}`"
                      class="text-[11px] text-muted"
                    >
                      <span class="font-semibold text-highlighted">{{ formatQuoteOutcomeLabel(entry.outcome) }}</span>
                      · {{ formatPromptDate(entry.logged_at_utc) }}
                      <span v-if="entry.lpo_number" class="font-semibold text-emerald-600 dark:text-emerald-400"> · LPO {{ entry.lpo_number }}</span>
                      <p v-if="entry.feedback" class="text-toned">{{ entry.feedback }}</p>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <!-- Right: Quote Actions -->
            <div class="flex shrink-0 flex-wrap gap-2 xl:w-56 xl:flex-col">
              <UButton
                size="sm"
                variant="outline"
                color="primary"
                icon="i-lucide-eye"
                class="justify-center"
                :loading="quotePdfBusyId === quote.quote_id"
                @click="openStoredQuotePdf(quote, 'preview')"
              >
                Preview PDF
              </UButton>
              <UButton
                size="sm"
                color="primary"
                icon="i-lucide-file-down"
                class="justify-center"
                :loading="quotePdfBusyId === quote.quote_id"
                @click="openStoredQuotePdf(quote, 'download')"
              >
                Download PDF
              </UButton>
              <UButton
                size="sm"
                variant="soft"
                icon="i-lucide-phone-call"
                class="justify-center"
                @click="openQuoteFollowUpModal(quote)"
              >
                Log Follow-Up / LPO
              </UButton>
              <UButton
                v-if="quote.status !== 'APPROVED_LPO' && quote.status !== 'CONVERTED_INVOICE'"
                size="sm"
                color="success"
                variant="soft"
                icon="i-lucide-check-circle-2"
                class="justify-center"
                @click="openQuoteFollowUpModal(quote, 'APPROVED_LPO')"
              >
                Approve &amp; Capture LPO
              </UButton>
              <UButton
                v-if="quote.status !== 'DECLINED' && quote.status !== 'APPROVED_LPO'"
                size="xs"
                color="neutral"
                variant="ghost"
                icon="i-lucide-x-circle"
                class="justify-center"
                @click="openQuoteFollowUpModal(quote, 'DECLINED')"
              >
                Mark Declined
              </UButton>
            </div>
          </div>
        </UCard>
      </div>
    </template>

    <!-- Legacy Service Clients Follow-Up Feed -->
    <template v-else-if="activeTab === 'legacy'">
      <div v-if="legacyLoading && legacyClients.length === 0" class="py-12 text-center text-sm text-muted">
        Loading imported legacy clients &amp; service history...
      </div>

      <UCard v-else-if="filteredLegacyClients.length === 0">
        <div class="py-10 text-center">
          <UIcon name="i-lucide-database" class="mx-auto mb-2 size-8 text-muted" />
          <p class="font-medium text-highlighted">
            {{ legacyClients.length === 0 ? 'No legacy client data imported yet' : 'No legacy clients match the current filter' }}
          </p>
          <p class="mt-1 text-sm text-muted">
            {{
              legacyClients.length === 0
                ? 'Upload your exported Purveyor JSON file to audit service due dates, open fault recommendations, and duplicates — then follow up and dispatch new Job Cards.'
                : 'Try clearing the search query or switching to All Imported.'
            }}
          </p>
          <div class="mt-4 flex flex-wrap justify-center gap-2">
            <UButton icon="i-lucide-upload" size="sm" @click="openImportLegacyModal">
              Import Legacy JSON
            </UButton>
            <UButton
              v-if="legacyClients.length > 0"
              variant="soft"
              color="neutral"
              size="sm"
              @click="legacyBucketFilter = 'ALL'; legacyDuplicateGroupFilter = null; searchQuery = ''"
            >
              Reset Filters
            </UButton>
          </div>
        </div>
      </UCard>

      <div v-else class="space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-default bg-elevated/40 px-4 py-2.5 text-xs">
          <span class="text-muted">
            Showing <strong class="text-highlighted">{{ filteredLegacyClients.length }}</strong> of
            <strong class="text-highlighted">{{ legacySummary.total }}</strong> legacy client record(s) ·
            <strong class="text-highlighted">{{ legacySummary.total_services }}</strong> historical service logs
          </span>
          <span class="text-muted">
            Overdue: <strong class="text-rose-500">{{ legacySummary.overdue_count }}</strong> ·
            Due ≤14d: <strong class="text-amber-500">{{ legacySummary.due_soon_count }}</strong> ·
            Open Faults: <strong class="text-rose-500">{{ legacySummary.open_fault_count }}</strong> ·
            Pending Balances: <strong class="text-amber-500">{{ formatKes(legacySummary.pending_balance_total_kes, true) }}</strong>
          </span>
        </div>

        <UCard
          v-for="client in filteredLegacyClients"
          :key="client.legacy_client_id"
          class="border transition"
          :class="
            client.has_open_fault && client.follow_up_status !== 'JOB_CARD_CREATED'
              ? 'border-rose-500/70'
              : client.is_potential_duplicate
                ? 'border-amber-500/60'
                : client.follow_up_status === 'JOB_CARD_CREATED'
                  ? 'border-emerald-500/50'
                  : ''
          "
        >
          <div class="flex flex-col gap-4 xl:flex-row xl:items-start xl:justify-between">
            <!-- Left: Client + Site + Service Context -->
            <div class="flex flex-1 gap-3">
              <div class="pt-1">
                <input
                  type="checkbox"
                  class="size-4 cursor-pointer rounded border-default accent-cyan-500"
                  :checked="selectedLegacyIds.includes(client.legacy_client_id)"
                  @change="toggleLegacySelection(client.legacy_client_id)"
                />
              </div>

              <div class="flex-1 space-y-2.5">
                <div class="flex flex-wrap items-center gap-2">
                  <UBadge :color="formatLegacyDueBadge(client).color" size="xs">
                    {{ formatLegacyDueBadge(client).label }}
                  </UBadge>
                  <UBadge :color="legacyStatusColor(client.follow_up_status)" variant="subtle" size="xs">
                    {{ client.follow_up_status.replaceAll('_', ' ') }}
                  </UBadge>
                  <UBadge color="info" variant="outline" size="xs">
                    {{ client.normalized_system_type }}<span v-if="client.capacity_lph"> · {{ client.capacity_lph }} LPH</span>
                  </UBadge>
                  <UButton
                    v-if="client.is_potential_duplicate"
                    size="xs"
                    color="warning"
                    variant="subtle"
                    icon="i-lucide-copy"
                    @click="filterByDuplicateGroup(client.duplicate_group_key)"
                  >
                    Potential Duplicate ({{ client.duplicate_group_size }} in group)
                  </UButton>
                  <UBadge v-if="client.has_open_fault" color="error" variant="solid" size="xs">
                    Open Fault / Recommendation
                  </UBadge>
                  <UBadge v-if="client.pending_balance_kes > 0" color="warning" variant="solid" size="xs">
                    Balance Due: {{ formatKes(client.pending_balance_kes, true) }}
                  </UBadge>
                  <UBadge v-if="client.is_reminder_due" color="error" variant="subtle" size="xs">
                    Callback Reminder Due
                  </UBadge>
                  <UBadge
                    v-for="flag in client.data_quality_flags.filter(f => !['POTENTIAL_DUPLICATE', 'OPEN_FAULT_REPORT', 'PENDING_BALANCE'].includes(f))"
                    :key="flag"
                    color="neutral"
                    variant="outline"
                    size="xs"
                  >
                    {{ formatLegacyFlagLabel(flag) }}
                  </UBadge>
                </div>

                <div>
                  <h3 class="text-base font-semibold text-highlighted">
                    {{ client.client_name }}
                    <span class="ml-2 text-xs font-normal text-muted">ID: {{ client.legacy_client_id }}</span>
                  </h3>
                  <div class="mt-1 flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-muted">
                    <span class="flex items-center gap-1">
                      <UIcon name="i-lucide-map-pin" class="size-3.5" />
                      <strong :class="client.site_location.toLowerCase() === 'pending' ? 'text-amber-500' : 'text-toned'">
                        {{ client.site_location || 'Pending' }}
                      </strong>
                    </span>
                    <span class="flex items-center gap-1">
                      <UIcon name="i-lucide-cpu" class="size-3.5" />
                      Legacy Type: <strong class="text-toned">{{ client.raw_machine_type || 'Unspecified' }}</strong>
                    </span>
                    <span class="flex items-center gap-1">
                      <UIcon name="i-lucide-phone" class="size-3.5" />
                      <strong :class="!client.primary_phone ? 'text-amber-500' : 'text-toned'">
                        {{ client.primary_phone || 'Missing Phone' }}
                      </strong>
                      <span v-if="client.secondary_phone"> / {{ client.secondary_phone }}</span>
                      <span v-if="client.contact_name"> ({{ client.contact_name }})</span>
                    </span>
                    <span class="flex items-center gap-1">
                      <UIcon name="i-lucide-history" class="size-3.5" />
                      Last Service: <strong class="text-toned">{{ formatQuoteDateShort(client.latest_service_date) }}</strong>
                      ({{ client.service_count }} log{{ client.service_count === 1 ? '' : 's' }})
                    </span>
                  </div>
                </div>

                <!-- Open Fault / Recommendation Alert -->
                <div
                  v-if="client.open_recommendation_text"
                  class="rounded-lg border border-rose-500/40 bg-rose-500/10 p-3 text-xs"
                >
                  <p class="font-semibold text-rose-600 dark:text-rose-300">
                    Technician Report / Actionable Recommendation:
                  </p>
                  <p class="mt-1 whitespace-pre-line text-toned">{{ client.open_recommendation_text }}</p>
                </div>

                <!-- Latest Service Done Snippet -->
                <div
                  v-if="client.latest_service_summary"
                  class="rounded-lg border border-default bg-elevated/40 p-3 text-xs"
                >
                  <p class="font-semibold text-highlighted">
                    Latest Service Done ({{ formatQuoteDateShort(client.latest_service_date) }}):
                  </p>
                  <p class="mt-1 whitespace-pre-line text-toned">{{ client.latest_service_summary }}</p>
                </div>

                <!-- Follow-Up Feedback Box -->
                <div
                  v-if="client.client_feedback || client.next_reminder_at"
                  class="rounded-lg border border-cyan-500/30 bg-cyan-500/5 p-3 text-xs"
                >
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <span class="font-semibold text-highlighted">
                      Follow-Up Outcome: {{ client.follow_up_outcome.replaceAll('_', ' ') }}
                    </span>
                    <span v-if="client.next_reminder_at" class="text-muted">
                      Next Reminder: <strong class="text-highlighted">{{ formatPromptDate(client.next_reminder_at) }}</strong>
                    </span>
                  </div>
                  <p v-if="client.client_feedback" class="mt-1 text-toned">{{ client.client_feedback }}</p>
                </div>

                <!-- Linked Dispatched Job Card Banner -->
                <div
                  v-if="client.linked_job_card_id"
                  class="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-emerald-500/40 bg-emerald-500/10 px-3 py-2 text-xs"
                >
                  <span class="font-medium text-emerald-700 dark:text-emerald-300">
                    Dispatched Job Card: <strong>{{ client.linked_job_card_no || client.linked_job_card_id }}</strong>
                    <span v-if="client.promoted_asset_id"> · Asset Channel: #asset-{{ client.promoted_asset_id.toLowerCase() }}</span>
                  </span>
                  <UButton
                    :to="`/job-cards?job=${encodeURIComponent(client.linked_job_card_id)}`"
                    size="xs"
                    color="success"
                    variant="soft"
                    icon="i-lucide-external-link"
                  >
                    Open Job Card
                  </UButton>
                </div>

                <!-- Expandable Service History & Telemetry -->
                <div class="pt-1">
                  <UButton
                    size="xs"
                    variant="ghost"
                    color="neutral"
                    :icon="expandedLegacyHistoryIds[client.legacy_client_id] ? 'i-lucide-chevron-up' : 'i-lucide-chevron-down'"
                    @click="toggleLegacyHistory(client.legacy_client_id)"
                  >
                    {{ expandedLegacyHistoryIds[client.legacy_client_id] ? 'Hide' : 'View' }}
                    Service History ({{ client.services.length }})
                    <span v-if="client.feedback_history.length > 0"> &amp; Call Logs ({{ client.feedback_history.length }})</span>
                  </UButton>

                  <div
                    v-if="expandedLegacyHistoryIds[client.legacy_client_id]"
                    class="mt-2 space-y-2 border-l-2 border-default pl-3"
                  >
                    <div
                      v-for="srv in client.services"
                      :key="srv.record_id"
                      class="rounded-md border border-default bg-elevated/30 p-2.5 text-xs"
                    >
                      <div class="flex flex-wrap items-center justify-between gap-2">
                        <div class="flex flex-wrap items-center gap-2">
                          <span class="font-semibold text-highlighted">
                            Serviced: {{ formatQuoteDateShort(srv.service_date) }}
                          </span>
                          <span class="text-muted">→ Due: {{ formatQuoteDateShort(srv.due_date) }}</span>
                          <UBadge v-if="srv.date_repaired" color="warning" variant="subtle" size="xs">
                            {{ srv.date_repair_note || 'Date Auto-Repaired' }}
                          </UBadge>
                          <UBadge v-if="srv.components_changed" color="info" variant="subtle" size="xs">
                            {{ srv.components_changed }}
                          </UBadge>
                          <UBadge v-if="srv.amount_due > 0" color="error" variant="subtle" size="xs">
                            Due {{ formatKes(srv.amount_due, true) }} ({{ srv.payment_status }})
                          </UBadge>
                        </div>
                        <span class="text-[11px] text-muted">Ref #{{ srv.source_service_id }}</span>
                      </div>

                      <p v-if="srv.last_service_done" class="mt-1.5 whitespace-pre-line text-toned">
                        {{ srv.last_service_done }}
                      </p>
                      <p v-if="srv.machine_report" class="mt-1 text-muted">
                        <strong>Machine Report:</strong> {{ srv.machine_report }}
                      </p>

                      <div
                        v-if="srv.extracted_telemetry && Object.keys(srv.extracted_telemetry).length > 0"
                        class="mt-1.5 flex flex-wrap gap-1.5"
                      >
                        <UBadge
                          v-for="(val, key) in srv.extracted_telemetry"
                          :key="key"
                          color="primary"
                          variant="subtle"
                          size="xs"
                        >
                          {{ String(key).replaceAll('_', ' ').toUpperCase() }}: {{ val }}
                        </UBadge>
                      </div>
                    </div>

                    <div
                      v-for="(entry, idx) in client.feedback_history"
                      :key="`fb-${idx}`"
                      class="rounded-md border border-cyan-500/30 bg-cyan-500/5 p-2 text-xs"
                    >
                      <div class="flex flex-wrap items-center justify-between gap-1 text-muted">
                        <span class="font-semibold text-highlighted">
                          Call Log · {{ entry.outcome.replaceAll('_', ' ') }}
                        </span>
                        <span>{{ formatPromptDate(entry.recorded_at) }}</span>
                      </div>
                      <p v-if="entry.client_feedback" class="mt-1 text-toned">{{ entry.client_feedback }}</p>
                    </div>
                  </div>
                </div>
              </div>
            </div>

            <!-- Right: Legacy Client Actions -->
            <div class="flex shrink-0 flex-wrap gap-2 xl:w-56 xl:flex-col">
              <UButton
                size="sm"
                color="primary"
                icon="i-lucide-clipboard-plus"
                class="justify-center"
                @click="openLegacyDispatchModal(client)"
              >
                {{ client.linked_job_card_id ? 'Create Another Job Card' : 'Create Job Card' }}
              </UButton>
              <UButton
                size="sm"
                variant="soft"
                icon="i-lucide-phone-call"
                class="justify-center"
                @click="openLegacyEditModal(client)"
              >
                Follow-Up / Edit Info
              </UButton>
              <UButton
                v-if="client.primary_phone"
                size="xs"
                variant="outline"
                color="neutral"
                icon="i-lucide-phone"
                class="justify-center"
                :href="`tel:${client.primary_phone}`"
                tag="a"
              >
                Call {{ client.primary_phone }}
              </UButton>
              <UButton
                size="xs"
                color="error"
                variant="ghost"
                icon="i-lucide-trash-2"
                class="justify-center"
                @click="requestDeleteLegacyClient(client)"
              >
                Delete After Review
              </UButton>
            </div>
          </div>
        </UCard>
      </div>
    </template>

    <!-- Notification Center Feed (Filter-Change Decision Engine Prompts) -->
    <template v-else>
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
    </template>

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

    <!-- Modal 3: Persisted Quotation Follow-Up & LPO Capture -->
    <UModal v-model:open="quoteFollowUpModalOpen">
      <template #content>
        <UCard v-if="quoteFollowUpTarget">
          <template #header>
            <div class="flex items-center justify-between gap-2">
              <div>
                <h2 class="font-semibold text-highlighted">Quotation Follow-Up &amp; LPO Tracking</h2>
                <p class="text-xs text-muted">
                  {{ quoteFollowUpTarget.quote_number }} · {{ quoteFollowUpTarget.customer_name }} ·
                  Expires {{ formatQuoteDateShort(quoteFollowUpTarget.valid_until) }}
                </p>
              </div>
              <UBadge :color="formatQuoteExpiryBadge(quoteFollowUpTarget).color" variant="subtle" size="xs">
                {{ formatQuoteExpiryBadge(quoteFollowUpTarget).label }}
              </UBadge>
            </div>
          </template>

          <div class="space-y-4">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Quotation Status</label>
                <USelect
                  v-model="quoteFollowUpForm.status"
                  :items="QUOTE_STATUS_OPTIONS"
                  value-key="value"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Follow-Up Outcome</label>
                <USelect
                  v-model="quoteFollowUpForm.follow_up_outcome"
                  :items="QUOTE_OUTCOME_OPTIONS"
                  value-key="value"
                />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client LPO Number</label>
                <UInput v-model="quoteFollowUpForm.lpo_number" placeholder="e.g. LPO-2026-0412" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Contact</label>
                <UInput v-model="quoteFollowUpForm.contact_name" placeholder="e.g. Procurement Lead" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Phone Number</label>
                <UInput v-model="quoteFollowUpForm.contact_phone" placeholder="+2547..." />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Client Follow-Up Notes / Feedback</label>
              <UTextarea
                v-model="quoteFollowUpForm.client_feedback"
                :rows="3"
                placeholder="Record client negotiation notes, LPO timeline, or reason for deferral..."
              />
            </div>

            <div>
              <div class="mb-1 flex flex-wrap items-center justify-between gap-2">
                <label class="text-xs font-medium text-muted">Next Follow-Up Reminder</label>
                <div class="flex flex-wrap gap-1">
                  <UButton size="xs" variant="soft" @click="setQuoteReminderBeforeExpiry">Before Expiry</UButton>
                  <UButton size="xs" variant="soft" @click="setQuoteReminderOffsetDays(2)">+2 days</UButton>
                  <UButton size="xs" variant="soft" @click="setQuoteReminderOffsetDays(5)">+5 days</UButton>
                  <UButton size="xs" variant="soft" @click="setQuoteReminderOffsetDays(7)">+7 days</UButton>
                </div>
              </div>
              <UInput v-model="quoteFollowUpForm.next_reminder_local" type="datetime-local" />
            </div>

            <label v-if="quoteFollowUpTarget.asset_id" class="flex items-center gap-2 text-xs text-toned">
              <UCheckbox v-model="quoteFollowUpForm.post_follow_up_card" />
              <span>Also post a zero-pricing follow-up card to #asset-{{ quoteFollowUpTarget.asset_id.toLowerCase() }} chat</span>
            </label>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="quoteFollowUpTarget = null">Cancel</UButton>
              <UButton
                icon="i-lucide-save"
                :loading="savingQuoteFollowUp"
                @click="submitQuoteFollowUp"
              >
                Save Quotation Follow-Up
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Import Legacy Purveyor JSON Modal -->
    <UModal v-model:open="importLegacyModalOpen" :ui="{ content: 'max-w-3xl' }">
      <template #content>
        <UCard>
          <template #header>
            <div class="flex items-center justify-between gap-3">
              <div>
                <h3 class="text-lg font-semibold text-highlighted">Import Legacy Purveyor JSON Export</h3>
                <p class="text-xs text-muted">
                  Audits dates, phones, faults &amp; duplicates first. All duplicate client rows are preserved so you can review and delete extras manually.
                </p>
              </div>
              <UBadge color="info" variant="subtle" size="xs">No Auto-Merge</UBadge>
            </div>
          </template>

          <div class="space-y-4">
            <div class="rounded-lg border border-dashed border-default bg-elevated/40 p-4">
              <label class="mb-2 block text-xs font-semibold uppercase tracking-wider text-muted">
                Upload Exported JSON File (e.g. Document from Purveyor json.json)
              </label>
              <input
                type="file"
                accept=".json,application/json"
                class="block w-full cursor-pointer text-xs text-toned file:mr-3 file:rounded-md file:border-0 file:bg-cyan-500/20 file:px-3 file:py-1.5 file:text-xs file:font-semibold file:text-cyan-600 hover:file:bg-cyan-500/30 dark:file:text-cyan-300"
                @change="handleLegacyFileChange"
              />
              <p v-if="importFileName" class="mt-2 text-xs text-emerald-600 dark:text-emerald-400">
                Loaded file: <strong>{{ importFileName }}</strong>
              </p>
            </div>

            <div>
              <div class="mb-1 flex items-center justify-between">
                <label class="text-xs font-medium text-muted">Or Paste JSON Payload Directly</label>
                <UButton
                  size="xs"
                  variant="soft"
                  icon="i-lucide-scan-search"
                  :loading="importPreviewLoading"
                  @click="previewLegacyJsonImport()"
                >
                  Run Audit Preview
                </UButton>
              </div>
              <UTextarea
                v-model="importRawJsonText"
                :rows="4"
                placeholder='{"exportedAt": "...", "collections": {"clients": [...]}}'
              />
            </div>

            <div
              v-if="importErrorText"
              class="rounded-lg border border-rose-500/40 bg-rose-500/10 px-3 py-2 text-xs text-rose-600 dark:text-rose-300"
            >
              {{ importErrorText }}
            </div>

            <!-- Live Audit Preview Results -->
            <div v-if="importPreviewData" class="space-y-3 rounded-lg border border-cyan-500/40 bg-cyan-500/5 p-4">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <h4 class="text-sm font-semibold text-highlighted">Audit Preview Summary</h4>
                <span v-if="importPreviewData.exported_at" class="text-xs text-muted">
                  Exported: {{ formatPromptDate(importPreviewData.exported_at) }}
                </span>
              </div>

              <div class="grid gap-2 sm:grid-cols-3 lg:grid-cols-4">
                <div class="rounded-md border border-default bg-default/60 p-2.5 text-xs">
                  <p class="text-muted">Clients Found</p>
                  <p class="mt-0.5 text-lg font-bold text-highlighted">{{ importPreviewData.summary.total }}</p>
                  <p class="text-[11px] text-muted">{{ importPreviewData.new_records_count }} new · {{ importPreviewData.existing_records_count }} existing</p>
                </div>
                <div class="rounded-md border border-default bg-default/60 p-2.5 text-xs">
                  <p class="text-muted">Service Logs</p>
                  <p class="mt-0.5 text-lg font-bold text-highlighted">{{ importPreviewData.summary.total_services }}</p>
                  <p class="text-[11px] text-amber-500">{{ importPreviewData.repaired_dates_count }} date(s) auto-repaired</p>
                </div>
                <div class="rounded-md border border-default bg-default/60 p-2.5 text-xs">
                  <p class="text-muted">Overdue / Faults</p>
                  <p class="mt-0.5 text-lg font-bold text-rose-500">
                    {{ importPreviewData.summary.overdue_count }} / {{ importPreviewData.summary.open_fault_count }}
                  </p>
                  <p class="text-[11px] text-muted">{{ importPreviewData.summary.due_soon_count }} due ≤14d</p>
                </div>
                <div class="rounded-md border border-default bg-default/60 p-2.5 text-xs">
                  <p class="text-muted">Duplicate Rows</p>
                  <p class="mt-0.5 text-lg font-bold text-amber-500">{{ importPreviewData.summary.duplicate_rows_count }}</p>
                  <p class="text-[11px] text-muted">{{ importPreviewData.summary.duplicate_groups_count }} groups (kept for review)</p>
                </div>
              </div>

              <div v-if="importPreviewData.duplicate_groups.length > 0" class="text-xs">
                <p class="mb-1.5 font-semibold text-amber-600 dark:text-amber-300">
                  Flagged Duplicate Groups (will remain separate rows so you can review &amp; delete):
                </p>
                <div class="max-h-32 space-y-1 overflow-y-auto rounded border border-default bg-default/60 p-2">
                  <div
                    v-for="grp in importPreviewData.duplicate_groups"
                    :key="grp.duplicate_group_key"
                    class="flex items-center justify-between gap-2 text-[11px]"
                  >
                    <span class="font-medium text-highlighted">{{ grp.client_name }}</span>
                    <span class="text-muted">{{ grp.site_location }} · {{ grp.machine_type }}</span>
                    <UBadge color="warning" variant="subtle" size="xs">{{ grp.count }} rows</UBadge>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="importLegacyModalOpen = false">Cancel</UButton>
              <UButton
                color="primary"
                icon="i-lucide-database-zap"
                :disabled="!importPreviewData"
                :loading="importCommitLoading"
                @click="commitLegacyJsonImport"
              >
                Import All {{ importPreviewData?.summary.total ?? '' }} Records (Keep Duplicates)
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Legacy Client Follow-Up & Edit Details Modal -->
    <UModal v-model:open="legacyEditModalOpen" :ui="{ content: 'max-w-2xl' }">
      <template #content>
        <UCard v-if="legacyEditTarget">
          <template #header>
            <div class="flex items-center justify-between gap-3">
              <div>
                <h3 class="text-lg font-semibold text-highlighted">Follow-Up &amp; Edit Legacy Client</h3>
                <p class="text-xs text-muted">{{ legacyEditTarget.client_name }} · {{ legacyEditTarget.legacy_client_id }}</p>
              </div>
              <UBadge :color="formatLegacyDueBadge(legacyEditTarget).color" variant="subtle" size="xs">
                {{ formatLegacyDueBadge(legacyEditTarget).label }}
              </UBadge>
            </div>
          </template>

          <div class="space-y-4">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Name</label>
                <UInput v-model="legacyEditForm.client_name" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Site Location</label>
                <UInput v-model="legacyEditForm.site_location" placeholder="e.g. Mlolongo / Greatwall" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Contact Person</label>
                <UInput v-model="legacyEditForm.contact_name" placeholder="e.g. Peter" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Primary Phone</label>
                <UInput v-model="legacyEditForm.primary_phone" placeholder="07..." />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Secondary Phone</label>
                <UInput v-model="legacyEditForm.secondary_phone" placeholder="Optional" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Normalized System Type</label>
                <USelect
                  v-model="legacyEditForm.normalized_system_type"
                  :items="LEGACY_SYSTEM_TYPE_OPTIONS"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Legacy Machine Description</label>
                <UInput v-model="legacyEditForm.raw_machine_type" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Next Service Due Date</label>
                <UInput v-model="legacyEditForm.next_due_date" type="date" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Follow-Up Status</label>
                <USelect
                  v-model="legacyEditForm.follow_up_status"
                  :items="LEGACY_FOLLOW_UP_STATUS_OPTIONS"
                  value-key="value"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Call Outcome</label>
                <USelect
                  v-model="legacyEditForm.follow_up_outcome"
                  :items="LEGACY_FOLLOW_UP_OUTCOME_OPTIONS"
                  value-key="value"
                />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Client Follow-Up Notes / Feedback</label>
              <UTextarea
                v-model="legacyEditForm.client_feedback"
                :rows="3"
                placeholder="Record client call feedback, confirmed appointment date, or reason for deferral..."
              />
            </div>

            <div>
              <div class="mb-1 flex flex-wrap items-center justify-between gap-2">
                <label class="text-xs font-medium text-muted">Next Callback Reminder</label>
                <div class="flex flex-wrap gap-1">
                  <UButton size="xs" variant="soft" @click="setLegacyReminderOffsetDays(2)">+2 days</UButton>
                  <UButton size="xs" variant="soft" @click="setLegacyReminderOffsetDays(7)">+7 days</UButton>
                  <UButton size="xs" variant="soft" @click="setLegacyReminderOffsetDays(14)">+14 days</UButton>
                  <UButton size="xs" variant="soft" @click="setLegacyReminderOffsetDays(30)">+30 days</UButton>
                </div>
              </div>
              <UInput v-model="legacyEditForm.next_reminder_local" type="datetime-local" />
            </div>

            <div class="space-y-2 rounded-lg border border-default bg-elevated/30 p-3">
              <label class="flex items-center gap-2 text-xs font-medium text-highlighted">
                <UCheckbox v-model="legacyEditForm.has_open_fault" />
                <span>Flag as Open Fault / Pending Parts Recommendation</span>
              </label>
              <UTextarea
                v-model="legacyEditForm.open_recommendation_text"
                :rows="2"
                placeholder="Optional fault / recommendation notes carried into future Job Cards..."
              />
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="legacyEditTarget = null">Cancel</UButton>
              <UButton icon="i-lucide-save" :loading="savingLegacyEdit" @click="submitLegacyEdit">
                Save Follow-Up &amp; Details
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Create New Job Card from Legacy Follow-Up Modal -->
    <UModal v-model:open="legacyDispatchModalOpen" :ui="{ content: 'max-w-2xl' }">
      <template #content>
        <UCard v-if="legacyDispatchTarget">
          <template #header>
            <div class="flex items-center justify-between gap-3">
              <div>
                <h3 class="text-lg font-semibold text-highlighted">Create &amp; Dispatch Job Card</h3>
                <p class="text-xs text-muted">
                  From legacy follow-up: {{ legacyDispatchTarget.client_name }} ({{ legacyDispatchTarget.raw_machine_type || legacyDispatchTarget.normalized_system_type }})
                </p>
              </div>
              <UBadge :color="legacyDispatchTarget.has_open_fault ? 'error' : 'info'" variant="subtle" size="xs">
                {{ legacyDispatchTarget.has_open_fault ? 'Fault Repair' : 'Preventive Service' }}
              </UBadge>
            </div>
          </template>

          <div class="space-y-4">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Assign Technician</label>
                <USelect
                  v-model="legacyDispatchForm.assigned_technician"
                  :items="activeTechnicians.map(t => ({ label: `${t.full_name} (${t.technician_id})`, value: t.technician_id }))"
                  value-key="value"
                  placeholder="Select Technician"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Urgency</label>
                <USelect
                  v-model="legacyDispatchForm.urgency"
                  :items="['Critical', 'High', 'Normal', 'Low']"
                />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Client Name</label>
                <UInput v-model="legacyDispatchForm.client_name" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Site Location (Required)</label>
                <UInput v-model="legacyDispatchForm.site_location" placeholder="Enter exact site location" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Site Display Name</label>
                <UInput v-model="legacyDispatchForm.site_name" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">System Type</label>
                <USelect
                  v-model="legacyDispatchForm.system_type"
                  :items="LEGACY_SYSTEM_TYPE_OPTIONS"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Job Type</label>
                <UInput v-model="legacyDispatchForm.job_type" />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Initial Work Done Scope (Photo-Gated on Android)</label>
              <UInput
                v-model="legacyDispatchForm.work_done_description"
                placeholder="e.g. Preventive service, filter replacement & leakage inspection"
              />
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">
                Technician Pre-Site Context (Seeded from Legacy History — Zero Pricing Exposed)
              </label>
              <UTextarea
                v-model="legacyDispatchForm.pre_checklist_recommendation"
                :rows="4"
              />
            </div>

            <label class="flex items-center gap-2 text-xs text-toned">
              <UCheckbox v-model="legacyDispatchForm.create_asset_channel" />
              <span>Create a persistent `#asset-` operational chat channel for this client machine</span>
            </label>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="legacyDispatchTarget = null">Cancel</UButton>
              <UButton
                color="primary"
                icon="i-lucide-send"
                :loading="dispatchingLegacyJob"
                @click="submitLegacyJobCardDispatch"
              >
                Dispatch Job Card Now
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Delete Reviewed Legacy Client(s) Confirm Modal -->
    <UModal v-model:open="legacyDeleteModalOpen">
      <template #content>
        <UCard>
          <template #header>
            <div class="flex items-center gap-2 text-rose-500">
              <UIcon name="i-lucide-trash-2" class="size-5" />
              <h3 class="text-base font-semibold">
                Delete {{ legacyDeleteTargets.length === 1 ? 'Legacy Client Record' : `${legacyDeleteTargets.length} Legacy Client Records` }}?
              </h3>
            </div>
          </template>

          <div class="space-y-3 text-sm text-toned">
            <p>
              This permanently removes the selected legacy record(s) and their historical service entries from the Follow-Up Center.
              Any already-dispatched Job Cards will remain untouched.
            </p>
            <div class="max-h-40 space-y-1 overflow-y-auto rounded-lg border border-default bg-elevated/40 p-2.5 text-xs">
              <div
                v-for="item in legacyDeleteTargets"
                :key="item.legacy_client_id"
                class="flex items-center justify-between gap-2"
              >
                <span class="font-semibold text-highlighted">{{ item.client_name }}</span>
                <span class="text-muted">{{ item.site_location }} · {{ item.service_count }} service(s)</span>
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="legacyDeleteTargets = []">Cancel</UButton>
              <UButton
                color="error"
                icon="i-lucide-trash-2"
                :loading="deletingLegacy"
                @click="confirmDeleteLegacyClients"
              >
                Confirm Delete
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
