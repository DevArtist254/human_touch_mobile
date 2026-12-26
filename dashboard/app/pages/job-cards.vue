<script setup lang="ts">
import {
  DEFAULT_QUOTE_LABOR_RATE_KES,
  DEFAULT_QUOTE_TRANSPORT_KES,
  ERPNEXT_CONSUMABLE_CATALOG,
  KENYA_TRANSPORT_ZONES,
  computeJobCardDispatchBilling,
  defaultPostChecklist,
  defaultPreChecklist,
  formatKes,
  mapBackendJobCardToDispatchModel,
  mapBackendRealtimeEvent,
  resolveJobChannelPreview,
  validateConsumableLine,
  validateTransportRule,
  type AssetBomComponentRule,
  type AssetReplacementComponentOption,
  type AssetWorkTemplateRule,
  type ChecklistItemRule,
  type ConsumableBillingLine,
  type CoverageReason,
  type DeliveryNoteItemLine,
  type DeliveryNoteScopeLine,
  type JobCardDispatchModel,
  type JobCardWorkflowStatus,
  type LiveAssetOption,
  type LiveTechnicianOption,
  type QuoteReplacementComponentLine,
  type QuoteWorkItemLine,
  type RealtimeEventEntry,
  type WorkDoneBillingLine,
} from '~/utils/jobCardDispatch'
import {
  formatPromptReasonLabel,
  resolvePromptBillableTemplate,
  type AdminActionPromptRecord,
  type AdminPromptsResponse,
} from '~/utils/maintenancePromptsCenter'
import { resolveDashboardPhotoUrl } from '~/utils/photoUrls'

const statusSteps: JobCardWorkflowStatus[] = [
  'Assigned',
  'Accepted',
  'Pre_Checklist',
  'En_Route',
  'Arrived',
  'In_Progress',
  'Post_Checklist',
  'Sign_Off',
  'Completed',
]

const coverageOptions: CoverageReason[] = ['Billable', 'Warranty', 'AMC', 'Goodwill']

const jobs = ref<JobCardDispatchModel[]>([])
const liveTechnicians = ref<LiveTechnicianOption[]>([])
const liveAssets = ref<LiveAssetOption[]>([])
const loadingLiveData = ref(true)
const savingMutation = ref(false)

const selectedId = ref<string>('')
const search = ref('')
const scopeFilter = ref<'ALL' | 'ASSET' | 'JOB_CARD'>('ALL')
const activeEditorTab = ref<'overview' | 'checklists' | 'billing'>('billing')
const showDispatchModal = ref(false)
const dispatchBusy = ref(false)
const syncNotice = ref<string | null>(null)
const syncError = ref<string | null>(null)
const realtimeStatus = ref<'connecting' | 'connected' | 'polling'>('connecting')
const lastRealtimeSeq = ref<number>(0)

const realtimeEvents = ref<RealtimeEventEntry[]>([])

let activeEventSource: EventSource | null = null
let pollFallbackTimer: ReturnType<typeof setInterval> | null = null
let sseRetryTimer: ReturnType<typeof setTimeout> | null = null
let refreshDebounceTimer: ReturnType<typeof setTimeout> | null = null

const activeTechnicians = computed(() => liveTechnicians.value.filter(t => t.isActive))

function formatSystemTypeLabel(raw: string): string {
  return String(raw || 'RO Plant').replaceAll('_', ' ')
}

function hydrateDispatchFormDefaults() {
  const firstTech = activeTechnicians.value[0] || liveTechnicians.value[0]
  if (firstTech && !liveTechnicians.value.some(t => t.id === dispatchForm.assignedTechnician)) {
    dispatchForm.assignedTechnician = firstTech.id
  }
  const firstAsset = liveAssets.value[0]
  if (firstAsset) {
    if (!dispatchForm.assetId || !liveAssets.value.some(a => a.assetId === dispatchForm.assetId)) {
      onSelectDispatchAsset(firstAsset.assetId)
    }
  } else {
    dispatchForm.linkToAsset = false
    dispatchForm.assetId = ''
  }
}

async function loadLiveWorkspaceData(silent = false) {
  if (!silent) {
    loadingLiveData.value = true
  }
  syncError.value = null
  try {
    let usersLoadWarning: string | null = null
    const [jobsRes, usersRes, buildsRes] = await Promise.all([
      $fetch<{ job_cards?: Record<string, any>[]; events?: Record<string, any>[] }>('/api/job-cards'),
      $fetch<{ accounts?: Record<string, any>[] }>('/api/users').catch((err: any) => {
        usersLoadWarning = err?.data?.statusMessage || err?.data?.message || err?.statusMessage || 'Staff directory temporarily unavailable'
        return { accounts: [] }
      }),
      $fetch<{ builds?: Record<string, any>[] }>('/api/asset-builder/builds').catch(() => ({ builds: [] })),
    ])

    const rawJobCards = Array.isArray(jobsRes?.job_cards) ? jobsRes.job_cards : []
    const accounts = Array.isArray(usersRes?.accounts) ? usersRes.accounts : []
    const mappedTechs: LiveTechnicianOption[] = accounts.map((a: any) => {
      const id = String(a.technician_id || a.username || '')
      const fullName = String(a.full_name || a.username || id)
      const username = String(a.username || id)
      const role = String(a.role || 'Technician')
      return {
        id,
        username,
        fullName,
        role,
        isActive: Boolean(a.is_active ?? true),
        name: `${fullName} (${id})`,
      }
    }).filter(t => t.id.length > 0)

    // Ensure assigned technicians from live Job Cards are still selectable/displayable
    // even if the /api/users governance endpoint is temporarily degraded.
    const knownTechIds = new Set(mappedTechs.map(t => t.id))
    for (const rawJob of rawJobCards) {
      const assignedIds: string[] = Array.isArray(rawJob?.assigned_technicians)
        ? rawJob.assigned_technicians.map((x: any) => String(x || '').trim()).filter(Boolean)
        : []
      const primaryId = String(rawJob?.assigned_technician || '').trim()
      if (primaryId && !assignedIds.includes(primaryId)) assignedIds.unshift(primaryId)
      const namesList: string[] = Array.isArray(rawJob?.assigned_technician_names)
        ? rawJob.assigned_technician_names.map((x: any) => String(x || '').trim())
        : []
      assignedIds.forEach((tid, idx) => {
        if (!knownTechIds.has(tid)) {
          knownTechIds.add(tid)
          const label = namesList[idx] || tid
          mappedTechs.push({
            id: tid,
            username: tid,
            fullName: label,
            role: 'Technician',
            isActive: true,
            name: label === tid ? tid : `${label} (${tid})`,
          })
        }
      })
    }
    liveTechnicians.value = mappedTechs

    const builds = Array.isArray(buildsRes?.builds) ? buildsRes.builds : []
    liveAssets.value = builds.map((b: any) => ({
      assetId: String(b.asset_id || ''),
      assetName: String(b.asset_name || b.asset_id || ''),
      clientName: String(b.client_name || ''),
      erpnextCustomerId: String(b.erpnext_customer_id || 'CUST-GENERAL'),
      siteName: String(b.site_name || b.site_location || ''),
      siteLocation: String(b.site_location || ''),
      siteImageUrl: typeof b.site_image_url === 'string' && b.site_image_url.trim() ? b.site_image_url.trim() : null,
      systemType: formatSystemTypeLabel(String(b.system_type || 'RO Plant')),
      status: String(b.status || 'Draft'),
      components: (Array.isArray(b.components) ? b.components : []).map((c: any) => ({
        erpnextItemCode: String(c.erpnext_item_code || ''),
        itemName: String(c.item_name || 'Component'),
        uom: String(c.uom || 'Nos'),
        qty: Math.max(1, Number(c.qty ?? 1)),
        valuationRate: Math.max(0, Number(c.valuation_rate ?? 0)),
        isFilterConsumable: Boolean(c.is_filter_consumable),
      })),
    })).filter(a => a.assetId.length > 0)

    const mappedJobs = rawJobCards.map(mapBackendJobCardToDispatchModel)
    jobs.value = mappedJobs

    const mappedEvents = (Array.isArray(jobsRes?.events) ? jobsRes.events : [])
      .map(mapBackendRealtimeEvent)
      .reverse()
    realtimeEvents.value = mappedEvents.slice(0, 25)
    const maxSeq = mappedEvents.reduce((acc, ev) => Math.max(acc, ev.eventSeq || 0), 0)
    if (maxSeq > lastRealtimeSeq.value) {
      lastRealtimeSeq.value = maxSeq
    }

    if (mappedJobs.length > 0) {
      if (!selectedId.value || !mappedJobs.some(j => j.id === selectedId.value)) {
        selectedId.value = mappedJobs[0]!.id
      }
    } else {
      selectedId.value = ''
    }

    hydrateDispatchFormDefaults()
    if (usersLoadWarning && mappedTechs.length === 0) {
      syncError.value = `Job Cards loaded, but technician directory returned an error: ${usersLoadWarning}`
    }
  } catch (err: any) {
    if (realtimeStatus.value !== 'connected') {
      realtimeStatus.value = 'polling'
    }
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Failed to load live Job Cards & Technicians from backend.'
  } finally {
    loadingLiveData.value = false
  }
}

function scheduleSilentRefresh() {
  if (refreshDebounceTimer) {
    clearTimeout(refreshDebounceTimer)
  }
  refreshDebounceTimer = setTimeout(() => {
    refreshDebounceTimer = null
    if (!savingMutation.value) {
      void loadLiveWorkspaceData(true)
    }
  }, 400)
}

function handleIncomingRealtimeEvent(raw: Record<string, any>) {
  const seq = Number(raw?.event_seq ?? 0)
  if (seq > lastRealtimeSeq.value) {
    lastRealtimeSeq.value = seq
  }
  const mapped = mapBackendRealtimeEvent(raw)
  if (mapped.eventSeq <= 0 || !realtimeEvents.value.some(e => e.eventSeq === mapped.eventSeq)) {
    realtimeEvents.value.unshift(mapped)
    if (realtimeEvents.value.length > 25) {
      realtimeEvents.value.pop()
    }
  }
  if (mapped.eventType === 'JOB_CARD_DELETED') {
    const deletedId = String(raw?.job_card_id || raw?.payload?.job_card_id || '')
    if (deletedId) {
      jobs.value = jobs.value.filter(j => j.id !== deletedId)
      if (selectedId.value === deletedId) {
        selectedId.value = jobs.value[0]?.id ?? ''
      }
    }
  }
  scheduleSilentRefresh()
}

function stopRealtimeStream() {
  if (activeEventSource) {
    activeEventSource.close()
    activeEventSource = null
  }
  if (pollFallbackTimer) {
    clearInterval(pollFallbackTimer)
    pollFallbackTimer = null
  }
  if (sseRetryTimer) {
    clearTimeout(sseRetryTimer)
    sseRetryTimer = null
  }
  if (refreshDebounceTimer) {
    clearTimeout(refreshDebounceTimer)
    refreshDebounceTimer = null
  }
}

function startPollingFallback() {
  realtimeStatus.value = 'polling'
  if (!pollFallbackTimer) {
    pollFallbackTimer = setInterval(async () => {
      try {
        const res = await $fetch<{
          events?: Record<string, any>[]
          latest_seq?: number
        }>('/api/operations/events', {
          query: { since_seq: String(lastRealtimeSeq.value), limit: '50' },
        })
        if (typeof res?.latest_seq === 'number' && res.latest_seq > lastRealtimeSeq.value) {
          lastRealtimeSeq.value = res.latest_seq
        }
        if (Array.isArray(res?.events) && res.events.length > 0) {
          for (const ev of res.events) {
            handleIncomingRealtimeEvent(ev)
          }
        }
      } catch {
        // Keep polling quietly until backend recovers
      }
    }, 10000)
  }
  if (!sseRetryTimer) {
    sseRetryTimer = setTimeout(() => {
      sseRetryTimer = null
      startRealtimeStream()
    }, 30000)
  }
}

function startRealtimeStream() {
  if (typeof window === 'undefined' || typeof EventSource === 'undefined') {
    realtimeStatus.value = 'polling'
    return
  }
  if (activeEventSource) {
    activeEventSource.close()
    activeEventSource = null
  }
  realtimeStatus.value = 'connecting'
  const params = new URLSearchParams({ since_seq: String(lastRealtimeSeq.value) })
  const es = new EventSource(`/api/operations/stream?${params.toString()}`)
  activeEventSource = es

  const onEventMessage = (msg: MessageEvent) => {
    try {
      const parsed = JSON.parse(msg.data) as Record<string, any>
      handleIncomingRealtimeEvent(parsed)
    } catch {
      // Ignore keepalive comments / malformed frames
    }
  }

  es.onopen = () => {
    realtimeStatus.value = 'connected'
    if (pollFallbackTimer) {
      clearInterval(pollFallbackTimer)
      pollFallbackTimer = null
    }
    if (sseRetryTimer) {
      clearTimeout(sseRetryTimer)
      sseRetryTimer = null
    }
  }
  es.onmessage = onEventMessage
  for (const eventName of [
    'JOB_CARD_CREATED',
    'JOB_CARD_ASSIGNED',
    'JOB_CARD_DELETED',
    'CHECKLIST_UPDATED',
    'BILLING_RULES_UPDATED',
    'CHANNEL_MESSAGE_CREATED',
  ]) {
    es.addEventListener(eventName, onEventMessage as EventListener)
  }
  es.onerror = () => {
    es.close()
    if (activeEventSource === es) {
      activeEventSource = null
    }
    startPollingFallback()
  }
}

onMounted(async () => {
  await loadLiveWorkspaceData()
  startRealtimeStream()
})

onBeforeUnmount(() => {
  stopRealtimeStream()
})

function recordRealtimeEvent(
  eventType: RealtimeEventEntry['eventType'],
  job: JobCardDispatchModel,
  summary: string,
  eventSeq?: number,
) {
  const nextSeq = eventSeq && eventSeq > 0
    ? eventSeq
    : ((realtimeEvents.value[0]?.eventSeq ?? 0) + 1)
  const nowIso = new Date().toISOString()
  job.lastSyncedIso = nowIso
  realtimeEvents.value.unshift({
    eventSeq: nextSeq,
    eventType,
    jobCardNo: job.jobCardNo,
    channelHandle: job.channelHandle,
    summary,
    timestampIso: nowIso,
  })
  if (realtimeEvents.value.length > 25) {
    realtimeEvents.value.pop()
  }
}

const selected = computed(() => jobs.value.find(j => j.id === selectedId.value))
const filteredJobs = computed(() =>
  jobs.value.filter((j) => {
    if (scopeFilter.value !== 'ALL' && j.channelScope !== scopeFilter.value) return false
    const q = search.value.trim().toLowerCase()
    if (!q) return true
    return `${j.jobCardNo} ${j.clientName} ${j.siteName} ${j.assetId || ''} ${j.channelHandle}`
      .toLowerCase()
      .includes(q)
  }),
)

const selectedBillingSummary = computed(() => {
  if (!selected.value) return null
  return computeJobCardDispatchBilling(
    selected.value.timeRule,
    selected.value.transportRule,
    selected.value.workDoneItems,
    selected.value.consumables,
  )
})

const selectedTransportValidation = computed(() =>
  selected.value ? validateTransportRule(selected.value.transportRule) : null,
)

const sitePhotoInputRef = ref<HTMLInputElement | null>(null)
const uploadingSiteImage = ref(false)
const selectedSiteImageUrl = computed(() => {
  const job = selected.value
  if (!job) return ''
  if (job.siteImageUrl) return resolveDashboardPhotoUrl(job.siteImageUrl)
  if (job.assetId) {
    const assetMatch = liveAssets.value.find(a => a.assetId === job.assetId)
    if (assetMatch?.siteImageUrl) return resolveDashboardPhotoUrl(assetMatch.siteImageUrl)
  }
  const siteKey = (job.siteName || '').trim().toLowerCase()
  if (siteKey) {
    const siteMatch = liveAssets.value.find(a => (a.siteName || '').trim().toLowerCase() === siteKey)
    if (siteMatch?.siteImageUrl) return resolveDashboardPhotoUrl(siteMatch.siteImageUrl)
  }
  return ''
})

async function onSelectedSitePhotoSelected(event: Event) {
  const input = event.target as HTMLInputElement | null
  const file = input?.files?.[0]
  const job = selected.value
  if (!file || !job) return
  uploadingSiteImage.value = true
  syncError.value = null
  try {
    const formData = new FormData()
    formData.append('asset_id', job.assetId || job.jobCardNo || job.id)
    formData.append('category', 'site_image')
    formData.append('file', file, file.name)
    const uploaded = await $fetch<Record<string, any>>('/api/photos/upload', {
      method: 'POST',
      body: formData,
    })
    const canonicalUrl = String(uploaded?.content_url || uploaded?.proxy_url || '')
    await $fetch('/api/sites/image', {
      method: 'PATCH',
      body: {
        job_card_id: job.id,
        asset_id: job.assetId || undefined,
        site_name: job.siteName || undefined,
        site_image_url: canonicalUrl,
      },
    })
    const targetSiteKey = (job.siteName || '').trim().toLowerCase()
    jobs.value = jobs.value.map((j) => {
      const matchesJob = j.id === job.id
      const matchesAsset = Boolean(job.assetId && j.assetId === job.assetId)
      const matchesSite = Boolean(!job.assetId && targetSiteKey && (j.siteName || '').trim().toLowerCase() === targetSiteKey)
      return (matchesJob || matchesAsset || matchesSite)
        ? { ...j, siteImageUrl: canonicalUrl }
        : j
    })
    liveAssets.value = liveAssets.value.map((a) => {
      const matchesAsset = Boolean(job.assetId && a.assetId === job.assetId)
      const matchesSite = Boolean(!job.assetId && targetSiteKey && (a.siteName || '').trim().toLowerCase() === targetSiteKey)
      return (matchesAsset || matchesSite)
        ? { ...a, siteImageUrl: canonicalUrl }
        : a
    })
    recordRealtimeEvent(
      'SITE_IMAGE_UPDATED',
      job,
      `Updated site image for ${job.assetId ? `project ${job.assetId}` : job.siteName}`,
    )
    scheduleSilentRefresh()
  } catch (err: any) {
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Failed to upload linked site image.'
  } finally {
    uploadingSiteImage.value = false
    if (input) input.value = ''
  }
}

// Checklist editing inputs
const newPreLabel = ref('')
const newPreCategory = ref('Safety')
const newPostLabel = ref('')
const newPostCategory = ref('Handover')

function addChecklistItem(kind: 'pre' | 'post') {
  if (!selected.value) return
  const label = (kind === 'pre' ? newPreLabel.value : newPostLabel.value).trim()
  if (!label) return
  const category = kind === 'pre' ? newPreCategory.value : newPostCategory.value
  const item: ChecklistItemRule = {
    id: `${kind}-${Date.now().toString(36)}`,
    label,
    category,
    required: true,
    checked: false,
  }
  if (kind === 'pre') {
    selected.value.preChecklist.push(item)
    newPreLabel.value = ''
  } else {
    selected.value.postChecklist.push(item)
    newPostLabel.value = ''
  }
  pushChecklistUpdate()
}

function removeChecklistItem(kind: 'pre' | 'post', id: string) {
  if (!selected.value) return
  if (kind === 'pre') {
    selected.value.preChecklist = selected.value.preChecklist.filter(i => i.id !== id)
  } else {
    selected.value.postChecklist = selected.value.postChecklist.filter(i => i.id !== id)
  }
  pushChecklistUpdate()
}

async function pushChecklistUpdate() {
  if (!selected.value) return
  syncError.value = null
  savingMutation.value = true
  try {
    const res: any = await $fetch(`/api/job-cards/${encodeURIComponent(selected.value.id)}/checklists`, {
      method: 'PATCH',
      body: {
        pre_checklist: selected.value.preChecklist,
        pre_checklist_recommendation: selected.value.preChecklistRecommendation ?? '',
        post_checklist: selected.value.postChecklist,
        post_checklist_recommendation: selected.value.postChecklistRecommendation ?? '',
      },
    })
    recordRealtimeEvent(
      'CHECKLIST_UPDATED',
      selected.value,
      `Pushed ${selected.value.preChecklist.length} pre-site & ${selected.value.postChecklist.length} post-site items to mobile Room cache`,
      res?.event?.event_seq,
    )
    syncNotice.value = `CHECKLIST_UPDATED saved & broadcast to ${selected.value.assignedTechnicians.map(techName).join(', ')} (${selected.value.channelHandle}).`
  } catch (err: any) {
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Failed to persist checklists to backend.'
  } finally {
    savingMutation.value = false
  }
}

// Billing editors & Asset BOM Guardrails
const selectedConsumableCode = ref(ERPNEXT_CONSUMABLE_CATALOG[0]?.erpnextItemCode ?? 'PART-PP-5M')
const selectedBomComponentCode = ref('')
const allowOutOfBomConsumable = ref(false)
const outOfBomOverrideReason = ref('')

const selectedAssetBomComponents = computed<AssetBomComponentRule[]>(() => {
  const job = selected.value
  if (!job || !job.assetId) return []
  const fromGuardrail = job.assetBomGuardrail?.components ?? []
  if (fromGuardrail.length > 0) return fromGuardrail
  const matchedAsset = liveAssets.value.find(a => a.assetId === job.assetId)
  if (!matchedAsset) return []
  return matchedAsset.components.map(c => {
    const catalogMatch = ERPNEXT_CONSUMABLE_CATALOG.find(
      item => item.erpnextItemCode.toLowerCase() === c.erpnextItemCode.toLowerCase(),
    )
    const floor = c.valuationRate > 0 ? c.valuationRate : (catalogMatch?.erpUnitPrice ?? 0)
    return {
      erpnextItemCode: c.erpnextItemCode,
      itemName: c.itemName,
      qty: c.qty,
      uom: c.uom,
      valuationRate: c.valuationRate,
      erpUnitPrice: floor,
      isFilterConsumable: c.isFilterConsumable,
    }
  })
})

const selectedHasAssetBom = computed(() => selectedAssetBomComponents.value.length > 0)

const selectedAssetWorkTemplates = computed<AssetWorkTemplateRule[]>(() => {
  const job = selected.value
  if (!job || !job.assetId) return []
  return job.assetBomGuardrail?.workDoneTemplates ?? []
})

watch(
  [selectedId, selectedAssetBomComponents],
  () => {
    allowOutOfBomConsumable.value = false
    outOfBomOverrideReason.value = ''
    const first = selectedAssetBomComponents.value[0]
    selectedBomComponentCode.value = first?.erpnextItemCode ?? ''
  },
  { immediate: true },
)

function getAssetBomComponentForCode(code: string): AssetBomComponentRule | undefined {
  const norm = code.trim().toLowerCase()
  return selectedAssetBomComponents.value.find(c => c.erpnextItemCode.trim().toLowerCase() === norm)
}

function isConsumableOnSelectedAssetBom(code: string): boolean {
  if (!selectedHasAssetBom.value) return true
  return Boolean(getAssetBomComponentForCode(code))
}

function selectedAssetBomQtyForCode(code: string): number | null {
  if (!selectedHasAssetBom.value) return null
  const norm = code.trim().toLowerCase()
  const matches = selectedAssetBomComponents.value.filter(c => c.erpnextItemCode.trim().toLowerCase() === norm)
  if (matches.length === 0) return null
  return matches.reduce((sum, c) => sum + Number(c.qty || 1), 0)
}

function addAssetBomConsumable(codeOverride?: string) {
  if (!selected.value) return
  const targetCode = codeOverride || selectedBomComponentCode.value
  const bomItem = getAssetBomComponentForCode(targetCode)
  if (!bomItem) return
  const floorPrice = bomItem.erpUnitPrice > 0 ? bomItem.erpUnitPrice : bomItem.valuationRate
  selected.value.consumables.push({
    id: `cons-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`,
    erpnextItemCode: bomItem.erpnextItemCode,
    itemName: bomItem.itemName,
    uom: bomItem.uom || 'Nos',
    qty: 1,
    erpUnitPrice: floorPrice,
    dashboardUnitPrice: floorPrice,
    isBillable: true,
    coverageReason: 'Billable',
    outOfBomOverride: false,
    outOfBomReason: null,
  })
}

function addConsumableFromErp() {
  if (!selected.value) return
  const item = ERPNEXT_CONSUMABLE_CATALOG.find(c => c.erpnextItemCode === selectedConsumableCode.value)
  if (!item) return
  const onBom = isConsumableOnSelectedAssetBom(item.erpnextItemCode)
  if (selectedHasAssetBom.value && !onBom) {
    if (!allowOutOfBomConsumable.value) {
      syncError.value = `Blocked: ${item.itemName} (${item.erpnextItemCode}) is not assigned to Asset ${selected.value.assetId}. Pick from Asset BOM or enable Out-of-BOM Override.`
      return
    }
    if (!outOfBomOverrideReason.value.trim()) {
      syncError.value = `Provide a short audit reason before adding Out-of-BOM consumable "${item.itemName}" to Asset ${selected.value.assetId}.`
      return
    }
  }
  syncError.value = null
  selected.value.consumables.push({
    id: `cons-${Date.now().toString(36)}`,
    erpnextItemCode: item.erpnextItemCode,
    itemName: item.itemName,
    uom: item.uom,
    qty: 1,
    erpUnitPrice: item.erpUnitPrice,
    dashboardUnitPrice: item.erpUnitPrice,
    isBillable: true,
    coverageReason: 'Billable',
    outOfBomOverride: selectedHasAssetBom.value && !onBom,
    outOfBomReason: selectedHasAssetBom.value && !onBom ? outOfBomOverrideReason.value.trim() : null,
  })
  if (selectedHasAssetBom.value && !onBom) {
    outOfBomOverrideReason.value = ''
  }
}

function removeConsumable(id: string) {
  if (!selected.value) return
  selected.value.consumables = selected.value.consumables.filter(c => c.id !== id)
}

function addWorkDoneFromTemplate(tpl: AssetWorkTemplateRule) {
  if (!selected.value) return
  selected.value.workDoneItems.push({
    id: `work-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 5)}`,
    description: tpl.title,
    category: tpl.category || 'Service',
    serviceItemCode: tpl.serviceItemCode || 'SVC-WORK',
    qty: Math.max(1, Number(tpl.defaultQty || 1)),
    workItemRate: Number(tpl.suggestedRateKes || 4500),
    isBillable: true,
    coverageReason: 'Billable',
    linkedComponentCode: tpl.linkedComponentCode,
  })
}

function addWorkDoneRow() {
  if (!selected.value) return
  selected.value.workDoneItems.push({
    id: `work-${Date.now().toString(36)}`,
    description: 'Service / Calibration Task',
    category: 'Service',
    serviceItemCode: 'SVC-WORK',
    qty: 1,
    workItemRate: 4500,
    isBillable: true,
    coverageReason: 'Billable',
    linkedComponentCode: null,
  })
}

function removeWorkDoneRow(id: string) {
  if (!selected.value) return
  selected.value.workDoneItems = selected.value.workDoneItems.filter(w => w.id !== id)
}

const workDoneActionBusy = ref<string | null>(null)
const workDoneApprovalDrafts = reactive<Record<string, { rate: number; coverageType: CoverageReason; rejectReason: string }>>({})

function getWorkDoneApprovalDraft(workItemId: string) {
  if (!workDoneApprovalDrafts[workItemId]) {
    workDoneApprovalDrafts[workItemId] = {
      rate: 4500,
      coverageType: 'Billable',
      rejectReason: '',
    }
  }
  return workDoneApprovalDrafts[workItemId]
}

async function approveAdditionalWorkOrder(workItemId: string) {
  if (!selected.value) return
  const draft = getWorkDoneApprovalDraft(workItemId)
  if (!Number.isFinite(draft.rate) || draft.rate < 0) {
    syncError.value = 'Enter a valid approved unit rate in KES (>= 0).'
    return
  }
  workDoneActionBusy.value = workItemId
  syncError.value = null
  try {
    await $fetch(`/api/job-cards/${encodeURIComponent(selected.value.id)}/work-done/${encodeURIComponent(workItemId)}/approve`, {
      method: 'POST',
      body: {
        approved_unit_rate: Number(draft.rate),
        coverage_type: draft.coverageType,
      },
    })
    syncNotice.value = `Approved & priced work order (${formatKes(draft.rate)} · ${draft.coverageType}). Synced to mobile & chat.`
    await loadLiveWorkspaceData(true)
  } catch (err: any) {
    syncError.value = err?.data?.message || err?.statusMessage || err?.message || 'Failed to approve work done order.'
  } finally {
    workDoneActionBusy.value = null
  }
}

async function rejectAdditionalWorkOrder(workItemId: string) {
  if (!selected.value) return
  const draft = getWorkDoneApprovalDraft(workItemId)
  workDoneActionBusy.value = workItemId
  syncError.value = null
  try {
    await $fetch(`/api/job-cards/${encodeURIComponent(selected.value.id)}/work-done/${encodeURIComponent(workItemId)}/reject`, {
      method: 'POST',
      body: {
        rejection_reason: draft.rejectReason.trim() || 'Declined on Dashboard review',
      },
    })
    syncNotice.value = 'Rejected additional work done order and synced status to mobile.'
    await loadLiveWorkspaceData(true)
  } catch (err: any) {
    syncError.value = err?.data?.message || err?.statusMessage || err?.message || 'Failed to reject work done order.'
  } finally {
    workDoneActionBusy.value = null
  }
}

const resettingJobs = ref(false)

async function resetAllJobsToAssigned() {
  if (typeof window !== 'undefined') {
    const confirmed = window.confirm(
      'Reset all existing Job Cards back to Assigned status? This clears timers, travel logs, checklists, work done progress, parts, and sign-offs while keeping the Job Cards.',
    )
    if (!confirmed) return
  }
  resettingJobs.value = true
  syncError.value = null
  try {
    const res: any = await $fetch('/api/job-cards/reset', {
      method: 'POST',
      body: { clear_work_done_and_parts: true },
    })
    syncNotice.value = `Reset ${res?.reset_count ?? 0} Job Card(s) back to Assigned status.`
    await loadLiveWorkspaceData(true)
  } catch (err: any) {
    syncError.value = err?.data?.message || err?.statusMessage || err?.message || 'Failed to reset Job Cards.'
  } finally {
    resettingJobs.value = false
  }
}

const deletingJobId = ref<string | null>(null)

async function deleteJobCard(job: JobCardDispatchModel) {
  const isStandaloneChannel = job.channelScope === 'JOB_CARD' || !job.assetId
  const channelNotice = isStandaloneChannel
    ? `Its standalone channel (${job.channelHandle}) and messages will also be permanently deleted.`
    : `Stale automated cards for this job will be removed from ${job.channelHandle} and a deletion update will be posted in the channel (human chat & gallery photos are preserved).`

  if (typeof window !== 'undefined') {
    const confirmed = window.confirm(
      `Permanently delete Job Card ${job.jobCardNo} (${job.clientName} — ${job.siteName})? This removes its timers, checklists, travel logs, part orders, work done items, and draft invoices. ${channelNotice}`,
    )
    if (!confirmed) return
  }
  deletingJobId.value = job.id
  syncError.value = null
  syncNotice.value = null
  try {
    const res = await $fetch<{
      channel_deleted?: boolean
      channel_scope?: string
      channel_update_message?: Record<string, any> | null
    }>(`/api/job-cards/${encodeURIComponent(job.id)}`, {
      method: 'DELETE',
    })
    jobs.value = jobs.value.filter(item => item.id !== job.id)
    if (selectedId.value === job.id) {
      selectedId.value = jobs.value[0]?.id ?? ''
    }
    syncNotice.value = res?.channel_deleted
      ? `Deleted Job Card ${job.jobCardNo} and removed its standalone channel ${job.channelHandle}.`
      : res?.channel_update_message
        ? `Deleted Job Card ${job.jobCardNo} and posted a deletion update in ${job.channelHandle}.`
        : `Deleted Job Card ${job.jobCardNo}.`
    await loadLiveWorkspaceData(true)
  } catch (err: any) {
    syncError.value = err?.data?.message || err?.statusMessage || err?.message || `Failed to delete Job Card ${job.jobCardNo}.`
  } finally {
    deletingJobId.value = null
  }
}

function applyZonePreset(zoneLabel: string) {
  if (!selected.value) return
  const preset = KENYA_TRANSPORT_ZONES.find(z => z.label === zoneLabel)
  if (!preset) return
  selected.value.transportRule.transportZoneRef = preset.label
  selected.value.transportRule.transportMinAmount = preset.min
  selected.value.transportRule.transportMaxAmount = preset.max
  selected.value.transportRule.transportBilledAmount = preset.defaultBilled
  selected.value.transportRule.distanceKm = preset.km
  selected.value.transportRule.transportAdminOverride = false
}

async function pushBillingRulesUpdate() {
  if (!selected.value || !selectedBillingSummary.value) return
  if (!selectedBillingSummary.value.isValid) {
    syncError.value = selectedBillingSummary.value.validationErrors.join(' ')
    syncNotice.value = null
    return
  }
  syncError.value = null
  savingMutation.value = true
  try {
    const job = selected.value
    const res: any = await $fetch(`/api/job-cards/${encodeURIComponent(job.id)}/billing-rules`, {
      method: 'PATCH',
      body: {
        billing_config: {
          currency: 'KES',
          technician_count: job.timeRule.technicianCount,
          technician_multiplier: job.timeRule.technicianMultiplier,
          hourly_labor_rate: job.timeRule.hourlyLaborRate,
          include_break_in_billing: job.timeRule.includeBreakInBilling,
          transport_mode: 'ZONE_FLAT',
          zone_flat_rate: job.transportRule.transportBilledAmount,
          distance_km: job.transportRule.distanceKm ?? 0,
          transport_zone_ref: job.transportRule.transportZoneRef,
          transport_min_amount: job.transportRule.transportMinAmount,
          transport_max_amount: job.transportRule.transportMaxAmount,
          transport_billed_amount: job.transportRule.transportBilledAmount,
          transport_admin_override: job.transportRule.transportAdminOverride,
          transport_override_reason: job.transportRule.transportOverrideReason || null,
        },
        work_done_items: job.workDoneItems.map(w => ({
          id: w.id,
          description: w.description,
          category: w.category,
          service_item_code: w.serviceItemCode,
          qty: w.qty,
          unit_rate: w.workItemRate,
          work_item_rate: w.workItemRate,
          is_billable: w.isBillable,
          coverage_reason: w.coverageReason,
          linked_component_code: w.linkedComponentCode || null,
          linked_prompt_id: w.linkedPromptId || null,
          linked_filter_unit_id: w.linkedFilterUnitId || null,
          out_of_bom_override: Boolean(w.outOfBomOverride),
          out_of_bom_reason: w.outOfBomReason || null,
        })),
        parts_used: job.consumables.map(c => ({
          erpnext_item_code: c.erpnextItemCode,
          item_name: c.itemName,
          uom: c.uom,
          qty: c.qty,
          unit_rate: c.dashboardUnitPrice,
          erp_unit_price: c.erpUnitPrice,
          dashboard_unit_price: c.dashboardUnitPrice,
          is_billable: c.isBillable,
          coverage_reason: c.coverageReason,
          out_of_bom_override: Boolean(c.outOfBomOverride),
          out_of_bom_reason: c.outOfBomReason || null,
        })),
      },
    })
    recordRealtimeEvent(
      'BILLING_RULES_UPDATED',
      job,
      `Synced KES billing rules (${formatKes(selectedBillingSummary.value.grandTotal)} total; +${formatKes(selectedBillingSummary.value.consumablesUpwardAdjustmentTotal)} consumable adjustment)`,
      res?.event?.event_seq,
    )
    syncNotice.value = `BILLING_RULES_UPDATED saved & pushed live to ${job.assignedTechnicians.map(techName).join(', ')} (${formatKes(selectedBillingSummary.value.grandTotal)}).`
  } catch (err: any) {
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Failed to save KES billing rules.'
  } finally {
    savingMutation.value = false
  }
}

async function toggleTechnicianAssignment(techId: string) {
  if (!selected.value) return
  const job = selected.value
  const previous = [...job.assignedTechnicians]
  const next = previous.includes(techId)
    ? (previous.length <= 1 ? previous : previous.filter(t => t !== techId))
    : [...previous, techId]
  if (next.length === previous.length && next.every((v, i) => v === previous[i])) return

  const primary = next[0] || techId
  job.assignedTechnicians = next
  job.assignedTechnician = primary
  job.timeRule.technicianCount = next.length

  syncError.value = null
  savingMutation.value = true
  try {
    const res: any = await $fetch(`/api/job-cards/${encodeURIComponent(job.id)}/assign`, {
      method: 'PATCH',
      body: {
        assigned_technician: primary,
        assigned_technicians: next,
      },
    })
    recordRealtimeEvent(
      'JOB_CARD_ASSIGNED',
      job,
      `Updated assignment on ${job.channelHandle} → ${next.map(techName).join(', ')}`,
      res?.event?.event_seq,
    )
    syncNotice.value = `JOB_CARD_ASSIGNED saved & pushed to ${next.map(techName).join(', ')}.`
  } catch (err: any) {
    job.assignedTechnicians = previous
    job.assignedTechnician = previous[0] || ''
    job.timeRule.technicianCount = Math.max(1, previous.length)
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Failed to update assigned technicians.'
  } finally {
    savingMutation.value = false
  }
}

function defaultScheduledLocalValue(): string {
  const now = new Date()
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${now.getFullYear()}-${pad(now.getMonth() + 1)}-${pad(now.getDate())}T${pad(now.getHours())}:${pad(now.getMinutes())}`
}

// New Job Card Dispatch Modal
const dispatchForm = reactive({
  linkToAsset: false,
  assetId: '',
  jobCardNo: `JC-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}-101`,
  clientName: '',
  erpnextCustomerId: 'CUST-GENERAL',
  siteName: '',
  siteLocation: '',
  systemType: 'RO Plant',
  jobType: 'Quarterly Preventive Service',
  urgency: 'Normal' as 'Low' | 'Normal' | 'High' | 'Critical',
  assignedTechnician: '',
  scheduledAt: defaultScheduledLocalValue(),
  transportMin: 2000,
  transportMax: 5000,
  transportBilled: 3000,
  hourlyRate: 3500,
})

const dispatchSelectedBomCodes = ref<string[]>([])

interface DispatchAlertDraft {
  selected: boolean
  title: string
  category: string
  serviceItemCode: string
  unitRateKes: number
  coverageReason: CoverageReason
  linkedFilterUnitId: string | null
  requiresReplacementPart: boolean
  replacementPartItemCode: string | null
  remediationAction: string
}

const dispatchAssetPrompts = ref<AdminActionPromptRecord[]>([])
const dispatchPromptsLoading = ref(false)
const dispatchAlertDrafts = reactive<Record<string, DispatchAlertDraft>>({})

const dispatchSelectedAsset = computed(() =>
  dispatchForm.linkToAsset && dispatchForm.assetId
    ? liveAssets.value.find(a => a.assetId === dispatchForm.assetId) ?? null
    : null,
)

const dispatchAlertEntries = computed(() =>
  dispatchAssetPrompts.value
    .map(prompt => ({ prompt, draft: dispatchAlertDrafts[prompt.prompt_id] }))
    .filter((entry): entry is { prompt: AdminActionPromptRecord; draft: DispatchAlertDraft } => Boolean(entry.draft)),
)

const dispatchSelectedAlertList = computed(() =>
  dispatchAssetPrompts.value.filter(p => dispatchAlertDrafts[p.prompt_id]?.selected),
)

const dispatchSelectedAlertsBillableKes = computed(() =>
  dispatchSelectedAlertList.value.reduce((acc, p) => {
    const draft = dispatchAlertDrafts[p.prompt_id]
    if (!draft || draft.coverageReason !== 'Billable') return acc
    return acc + Math.max(0, Number(draft.unitRateKes) || 0)
  }, 0),
)

function clearDispatchAlertDrafts() {
  for (const key of Object.keys(dispatchAlertDrafts)) {
    delete dispatchAlertDrafts[key]
  }
}

async function loadDispatchAssetPrompts(assetId: string) {
  const cleanId = assetId.trim()
  dispatchAssetPrompts.value = []
  clearDispatchAlertDrafts()
  if (!cleanId) return
  dispatchPromptsLoading.value = true
  try {
    const res = await $fetch<AdminPromptsResponse>('/api/prompts', {
      query: { asset_id: cleanId, limit: 50 },
    })
    const actionable = (res?.prompts ?? []).filter(
      p => p.status === 'OPEN' || p.status === 'ACKNOWLEDGED',
    )
    dispatchAssetPrompts.value = actionable
    for (const p of actionable) {
      const tmpl = resolvePromptBillableTemplate(p)
      dispatchAlertDrafts[p.prompt_id] = {
        selected: false,
        title: tmpl.title,
        category: tmpl.category,
        serviceItemCode: tmpl.service_item_code,
        unitRateKes: Number(tmpl.suggested_rate_kes) || 0,
        coverageReason: (['Billable', 'Warranty', 'AMC', 'Goodwill'].includes(tmpl.coverage_reason)
          ? tmpl.coverage_reason
          : 'Billable') as CoverageReason,
        linkedFilterUnitId: tmpl.linked_filter_unit_id || p.filter_unit_id || null,
        requiresReplacementPart: Boolean(tmpl.requires_replacement_part),
        replacementPartItemCode: tmpl.replacement_part_item_code || null,
        remediationAction: tmpl.remediation_action,
      }
    }
  } catch {
    dispatchAssetPrompts.value = []
  } finally {
    dispatchPromptsLoading.value = false
  }
}

function toggleDispatchAlertItem(prompt: AdminActionPromptRecord) {
  const draft = dispatchAlertDrafts[prompt.prompt_id]
  if (!draft) return
  draft.selected = !draft.selected
  if (draft.selected) {
    // Elevate urgency automatically when bundling a CRITICAL/WARNING alert
    if (prompt.severity === 'CRITICAL' && dispatchForm.urgency !== 'Critical') {
      dispatchForm.urgency = 'Critical'
    } else if (prompt.severity === 'WARNING' && (dispatchForm.urgency === 'Low' || dispatchForm.urgency === 'Normal')) {
      dispatchForm.urgency = 'High'
    }
    // Auto-stage matching BOM replacement part if this alert requires media replacement
    if (draft.requiresReplacementPart && draft.replacementPartItemCode && dispatchSelectedAsset.value) {
      const target = draft.replacementPartItemCode.toLowerCase()
      const bomMatch = dispatchSelectedAsset.value.components.find(
        c => c.erpnextItemCode.toLowerCase() === target,
      )
      if (bomMatch && !dispatchSelectedBomCodes.value.includes(bomMatch.erpnextItemCode)) {
        dispatchSelectedBomCodes.value = [...dispatchSelectedBomCodes.value, bomMatch.erpnextItemCode]
      }
    }
  }
}

function toggleDispatchBomItem(code: string) {
  if (dispatchSelectedBomCodes.value.includes(code)) {
    dispatchSelectedBomCodes.value = dispatchSelectedBomCodes.value.filter(c => c !== code)
  } else {
    dispatchSelectedBomCodes.value = [...dispatchSelectedBomCodes.value, code]
  }
}

function onSelectDispatchAsset(assetId: string) {
  dispatchForm.assetId = assetId
  dispatchSelectedBomCodes.value = []
  const found = liveAssets.value.find(a => a.assetId === assetId)
  if (found) {
    dispatchForm.linkToAsset = true
    dispatchForm.clientName = found.clientName
    dispatchForm.erpnextCustomerId = found.erpnextCustomerId
    dispatchForm.siteName = found.siteName
    dispatchForm.siteLocation = found.siteLocation
    dispatchForm.systemType = found.systemType
  }
  void loadDispatchAssetPrompts(assetId)
}

watch(showDispatchModal, (open) => {
  if (open && dispatchForm.linkToAsset && dispatchForm.assetId) {
    void loadDispatchAssetPrompts(dispatchForm.assetId)
  }
})

watch(() => dispatchForm.linkToAsset, (linked) => {
  if (linked && dispatchForm.assetId) {
    void loadDispatchAssetPrompts(dispatchForm.assetId)
  } else if (!linked) {
    dispatchAssetPrompts.value = []
    clearDispatchAlertDrafts()
  }
})

const dispatchChannelPreview = computed(() =>
  resolveJobChannelPreview(dispatchForm.linkToAsset ? dispatchForm.assetId : null, dispatchForm.jobCardNo),
)

async function submitDispatchJobCard() {
  if (!dispatchForm.clientName.trim() || !dispatchForm.siteLocation.trim()) return
  if (!dispatchForm.assignedTechnician.trim()) {
    syncError.value = 'Create and select an active Technician account in /users before dispatching a Job Card.'
    return
  }
  dispatchBusy.value = true
  syncError.value = null
  try {
    const assetId = dispatchForm.linkToAsset && dispatchForm.assetId.trim() ? dispatchForm.assetId.trim() : null
    const pre = defaultPreChecklist(dispatchForm.systemType)
    const post = defaultPostChecklist(dispatchForm.systemType)

    const parsedSchedule = dispatchForm.scheduledAt ? new Date(dispatchForm.scheduledAt) : null
    const scheduledIso = parsedSchedule && !Number.isNaN(parsedSchedule.getTime())
      ? parsedSchedule.toISOString()
      : new Date().toISOString()

    const preStagedBomParts = (dispatchSelectedAsset.value?.components ?? [])
      .filter(c => dispatchSelectedBomCodes.value.includes(c.erpnextItemCode))
      .map(c => {
        const catalogMatch = ERPNEXT_CONSUMABLE_CATALOG.find(
          item => item.erpnextItemCode.toLowerCase() === c.erpnextItemCode.toLowerCase(),
        )
        const floor = c.valuationRate > 0 ? c.valuationRate : (catalogMatch?.erpUnitPrice ?? 0)
        return {
          erpnext_item_code: c.erpnextItemCode,
          item_name: c.itemName,
          uom: c.uom || 'Nos',
          qty: Math.max(1, Number(c.qty || 1)),
          unit_rate: floor,
          erp_unit_price: floor,
          dashboard_unit_price: floor,
          is_billable: true,
          coverage_reason: 'Billable',
          out_of_bom_override: false,
        }
      })

    const selectedAlertWorkItems = dispatchSelectedAlertList.value.map((p, idx) => {
      const draft = dispatchAlertDrafts[p.prompt_id]!
      const rate = Math.max(0, Number(draft.unitRateKes) || 0)
      const isBillable = draft.coverageReason === 'Billable'
      return {
        id: `wdi-alert-${idx + 1}-${Date.now().toString(36)}`,
        description: draft.title.trim() || p.title,
        category: draft.category || 'Alert Remediation',
        service_item_code: draft.serviceItemCode || 'SVC-WORK',
        qty: 1,
        unit_rate: rate,
        work_item_rate: rate,
        is_billable: isBillable,
        coverage_reason: draft.coverageReason,
        linked_filter_unit_id: draft.linkedFilterUnitId || p.filter_unit_id || null,
        linked_prompt_id: p.prompt_id,
      }
    })
    const linkedPromptIds = dispatchSelectedAlertList.value.map(p => p.prompt_id)

    const response: any = await $fetch('/api/job-cards/dispatch', {
      method: 'POST',
      body: {
        job_card_no: dispatchForm.jobCardNo,
        asset_id: assetId,
        client_name: dispatchForm.clientName,
        erpnext_customer_id: dispatchForm.erpnextCustomerId,
        site_name: dispatchForm.siteName || dispatchForm.siteLocation,
        site_location: dispatchForm.siteLocation,
        system_type: dispatchForm.systemType,
        job_type: dispatchForm.jobType,
        urgency: dispatchForm.urgency,
        assigned_technician: dispatchForm.assignedTechnician,
        assigned_technicians: [dispatchForm.assignedTechnician],
        scheduled_at: scheduledIso,
        pre_checklist: pre,
        post_checklist: post,
        work_done_items: selectedAlertWorkItems,
        linked_prompt_ids: linkedPromptIds,
        parts_used: preStagedBomParts,
        billing_config: {
          currency: 'KES',
          technician_count: 1,
          technician_multiplier: 1.0,
          hourly_labor_rate: Number(dispatchForm.hourlyRate) || 0,
          transport_min_amount: Number(dispatchForm.transportMin) || 0,
          transport_max_amount: Number(dispatchForm.transportMax) || 0,
          transport_billed_amount: Number(dispatchForm.transportBilled) || 0,
          zone_flat_rate: Number(dispatchForm.transportBilled) || 0,
        },
      },
    })
    dispatchSelectedBomCodes.value = []
    clearDispatchAlertDrafts()
    dispatchAssetPrompts.value = []

    const created = response?.job_card
      ? mapBackendJobCardToDispatchModel(response.job_card)
      : null
    if (created) {
      jobs.value = [created, ...jobs.value.filter(j => j.id !== created.id)]
      selectedId.value = created.id
      if (Array.isArray(response?.staged_work_done_items) && response.staged_work_done_items.length > 0) {
        await loadLiveWorkspaceData(true)
        selectedId.value = created.id
      }
      recordRealtimeEvent(
        'JOB_CARD_CREATED',
        created,
        `Dispatched ${created.jobCardNo} → ${created.channelHandle} (${created.channelScope})${linkedPromptIds.length > 0 ? ` · ${linkedPromptIds.length} alert(s) bundled` : ''}`,
        response?.events?.[0]?.event_seq,
      )
      syncNotice.value = `Dispatched ${created.jobCardNo} to ${techName(created.assignedTechnician)} and opened ${created.channelHandle} (${created.channelScope})${linkedPromptIds.length > 0 ? ` with ${linkedPromptIds.length} billable alert item(s) linked for auto-remediation` : ''}.`
    } else {
      await loadLiveWorkspaceData(true)
    }

    dispatchForm.jobCardNo = `JC-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}-${101 + jobs.value.length}`
    showDispatchModal.value = false
  } catch (err: any) {
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Dispatch failed.'
  } finally {
    dispatchBusy.value = false
  }
}

const technicianButtonsForSelected = computed(() => {
  const base = [...activeTechnicians.value]
  if (selected.value) {
    for (const id of selected.value.assignedTechnicians) {
      if (!base.some(t => t.id === id)) {
        const known = liveTechnicians.value.find(t => t.id === id || t.username === id)
        base.push(
          known ?? {
            id,
            username: id,
            fullName: id,
            role: 'Technician',
            isActive: false,
            name: id,
          },
        )
      }
    }
  }
  return base
})

function techName(id: string): string {
  return liveTechnicians.value.find(t => t.id === id || t.username === id)?.name || id
}

// --- Client Job Card Quote (PDF) Builder ---
const showQuoteModal = ref(false)
const quoteBusy = ref(false)
const quoteError = ref<string | null>(null)
const quotePersistedNotice = ref<{ quoteNumber: string; validUntil: string; printingMode: string } | null>(null)
const quoteSelectedCatalogCode = ref(ERPNEXT_CONSUMABLE_CATALOG[0]?.erpnextItemCode || 'PART-PP-5M')

const quoteForm = reactive({
  quoteNumber: '',
  jobCardId: '',
  jobCardNo: '',
  assetId: '',
  customerName: '',
  erpnextCustomerId: '',
  assetName: '',
  siteName: '',
  siteLocation: '',
  jobType: 'Preventive Service & Component Replacement',
  printingMode: 'PRICE_SENSITIVE_CLIENTS' as 'ITEMIZED' | 'PRICE_SENSITIVE_CLIENTS',
  onSiteLaborRateKes: DEFAULT_QUOTE_LABOR_RATE_KES,
  estimatedLaborHours: 1,
  technicianCount: 1,
  technicianMultiplier: 1.0,
  billedTransportKes: DEFAULT_QUOTE_TRANSPORT_KES,
  transportZoneRef: 'Standard Service Zone',
  replacementComponents: [] as QuoteReplacementComponentLine[],
  workItems: [] as QuoteWorkItemLine[],
  discountKes: 0,
  includeVat: false,
  validDays: 14,
  lpoNumber: '',
  showPaymentDetails: true,
  bankAccountName: 'PURVEYOR BM LTD',
  bankAccountNumber: '01192945451300',
  bankName: 'COOPERATIVE BANK',
  bankBranch: 'DONHOLM BRANCH',
  mpesaPaybillLabel: 'UWS PAYBILL',
  mpesaPaybillNumber: '523000',
  mpesaAccountNumber: '445577#',
  notes: '',
})

const selectedQuoteAsset = computed<LiveAssetOption | null>(() => {
  if (!quoteForm.assetId) return null
  return liveAssets.value.find(a => a.assetId === quoteForm.assetId) || null
})

const quoteTotals = computed(() => {
  const laborRate = Math.max(0, Number(quoteForm.onSiteLaborRateKes) || 0)
  const hours = Math.max(0, Number(quoteForm.estimatedLaborHours) || 0)
  const techs = Math.max(1, Math.round(Number(quoteForm.technicianCount) || 1))
  const mult = Math.max(0.1, Number(quoteForm.technicianMultiplier) || 1)
  const laborTotal = Math.round(laborRate * hours * techs * mult * 100) / 100
  const transportTotal = Math.round(Math.max(0, Number(quoteForm.billedTransportKes) || 0) * 100) / 100
  const componentsTotal = Math.round(
    quoteForm.replacementComponents.reduce(
      (sum, c) => sum + Math.max(0, Number(c.qty) || 0) * Math.max(0, Number(c.unitPriceKes) || 0),
      0,
    ) * 100,
  ) / 100
  const workItemsTotal = Math.round(
    quoteForm.workItems.reduce(
      (sum, w) => sum + Math.max(0, Number(w.qty) || 0) * Math.max(0, Number(w.unitRateKes) || 0),
      0,
    ) * 100,
  ) / 100
  const subtotal = Math.round((laborTotal + transportTotal + componentsTotal + workItemsTotal) * 100) / 100
  const discountKes = Math.round(Math.min(Math.max(0, Number(quoteForm.discountKes) || 0), subtotal) * 100) / 100
  const taxableBase = Math.round(Math.max(0, subtotal - discountKes) * 100) / 100
  const vatAmount = quoteForm.includeVat ? Math.round(taxableBase * 0.16 * 100) / 100 : 0
  const grandTotal = Math.round((taxableBase + vatAmount) * 100) / 100
  return {
    laborTotal,
    transportTotal,
    componentsTotal,
    workItemsTotal,
    subtotal,
    discountKes,
    taxableBase,
    vatAmount,
    grandTotal,
  }
})

function buildDefaultQuoteNumber(refLabel?: string): string {
  const stamp = new Date().toISOString().slice(0, 10).replaceAll('-', '')
  const ref = (refLabel || 'JC').replace(/[^A-Za-z0-9-]+/g, '').slice(0, 20) || 'JC'
  return `QT-${ref}-${stamp}`
}

function openQuoteModalForSelected() {
  const job = selected.value
  if (!job) {
    openStandaloneQuoteModal()
    return
  }
  quoteError.value = null
  quotePersistedNotice.value = null
  quoteForm.quoteNumber = buildDefaultQuoteNumber(job.jobCardNo)
  quoteForm.jobCardId = job.id
  quoteForm.jobCardNo = job.jobCardNo
  quoteForm.assetId = job.assetId || ''
  quoteForm.customerName = job.clientName
  quoteForm.erpnextCustomerId = job.erpnextCustomerId || ''
  quoteForm.assetName = job.assetId ? job.assetName : `${job.systemType} (${job.siteName || 'Field Equipment'})`
  quoteForm.siteName = job.siteName || ''
  quoteForm.siteLocation = job.siteLocation || ''
  quoteForm.jobType = job.jobType || 'Preventive Service & Component Replacement'
  quoteForm.onSiteLaborRateKes = Number(job.timeRule.hourlyLaborRate) > 0
    ? Number(job.timeRule.hourlyLaborRate)
    : DEFAULT_QUOTE_LABOR_RATE_KES
  quoteForm.estimatedLaborHours = Number(job.timeRule.activeHours) > 0 ? Number(job.timeRule.activeHours) : 1
  quoteForm.technicianCount = Math.max(1, Number(job.timeRule.technicianCount) || 1)
  quoteForm.technicianMultiplier = Number(job.timeRule.technicianMultiplier) > 0 ? Number(job.timeRule.technicianMultiplier) : 1.0
  quoteForm.billedTransportKes = Number(job.transportRule.transportBilledAmount) > 0
    ? Number(job.transportRule.transportBilledAmount)
    : DEFAULT_QUOTE_TRANSPORT_KES
  quoteForm.transportZoneRef = job.transportRule.transportZoneRef || 'Standard Service Zone'
  quoteForm.replacementComponents = job.consumables.map((c, idx) => ({
    id: `qc-${idx + 1}-${Date.now().toString(36)}`,
    itemCode: c.erpnextItemCode,
    itemName: c.itemName,
    uom: c.uom || 'Nos',
    qty: Math.max(1, Number(c.qty) || 1),
    unitPriceKes: c.isBillable && c.coverageReason === 'Billable' ? Number(c.dashboardUnitPrice) || 0 : 0,
    notes: c.coverageReason !== 'Billable' ? `Covered (${c.coverageReason})` : '',
  }))
  quoteForm.workItems = job.workDoneItems
    .filter(w => w.isBillable && w.coverageReason === 'Billable' && Number(w.workItemRate) > 0)
    .map((w, idx) => ({
      id: `qw-${idx + 1}-${Date.now().toString(36)}`,
      description: w.description,
      qty: Math.max(1, Number(w.qty) || 1),
      unitRateKes: Number(w.workItemRate) || 0,
    }))
  quoteForm.discountKes = 0
  quoteForm.includeVat = false
  quoteForm.validDays = 14
  quoteForm.lpoNumber = ''
  quoteForm.showPaymentDetails = true
  quoteForm.notes = ''
  showQuoteModal.value = true
}

function openStandaloneQuoteModal() {
  quoteError.value = null
  quotePersistedNotice.value = null
  const firstAsset = liveAssets.value[0]
  quoteForm.quoteNumber = buildDefaultQuoteNumber('CLIENT')
  quoteForm.jobCardId = ''
  quoteForm.jobCardNo = ''
  quoteForm.assetId = firstAsset?.assetId || ''
  quoteForm.customerName = firstAsset?.clientName || ''
  quoteForm.erpnextCustomerId = firstAsset?.erpnextCustomerId || ''
  quoteForm.assetName = firstAsset?.assetName || ''
  quoteForm.siteName = firstAsset?.siteName || ''
  quoteForm.siteLocation = firstAsset?.siteLocation || ''
  quoteForm.jobType = 'Preventive Service & Component Replacement'
  quoteForm.onSiteLaborRateKes = DEFAULT_QUOTE_LABOR_RATE_KES
  quoteForm.estimatedLaborHours = 1
  quoteForm.technicianCount = 1
  quoteForm.technicianMultiplier = 1.0
  quoteForm.billedTransportKes = DEFAULT_QUOTE_TRANSPORT_KES
  quoteForm.transportZoneRef = 'Standard Service Zone'
  quoteForm.replacementComponents = []
  quoteForm.workItems = []
  quoteForm.discountKes = 0
  quoteForm.includeVat = false
  quoteForm.validDays = 14
  quoteForm.lpoNumber = ''
  quoteForm.showPaymentDetails = true
  quoteForm.notes = ''
  showQuoteModal.value = true
}

function onSelectQuoteAsset(assetId: string) {
  quoteForm.assetId = assetId
  const found = liveAssets.value.find(a => a.assetId === assetId)
  if (!found) return
  if (found.clientName) quoteForm.customerName = found.clientName
  if (found.erpnextCustomerId) quoteForm.erpnextCustomerId = found.erpnextCustomerId
  quoteForm.assetName = found.assetName
  quoteForm.siteName = found.siteName
  quoteForm.siteLocation = found.siteLocation
}

function resetQuoteDefaults() {
  quoteForm.onSiteLaborRateKes = DEFAULT_QUOTE_LABOR_RATE_KES
  quoteForm.estimatedLaborHours = 1
  quoteForm.technicianCount = 1
  quoteForm.technicianMultiplier = 1.0
  quoteForm.billedTransportKes = DEFAULT_QUOTE_TRANSPORT_KES
  quoteForm.transportZoneRef = 'Standard Service Zone'
}

function applyQuoteTransportZone(zoneLabel: string) {
  const z = KENYA_TRANSPORT_ZONES.find(item => item.label === zoneLabel)
  if (!z) return
  quoteForm.transportZoneRef = z.label
  quoteForm.billedTransportKes = z.defaultBilled
}

function addQuoteComponentFromAsset(comp: AssetReplacementComponentOption) {
  const catalogMatch = ERPNEXT_CONSUMABLE_CATALOG.find(c => c.erpnextItemCode === comp.erpnextItemCode)
  quoteForm.replacementComponents.push({
    id: `qca-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: comp.erpnextItemCode,
    itemName: comp.itemName,
    uom: comp.uom || 'Nos',
    qty: Math.max(1, Number(comp.qty) || 1),
    unitPriceKes: comp.valuationRate > 0 ? comp.valuationRate : (catalogMatch?.erpUnitPrice || 0),
    notes: comp.isFilterConsumable ? 'Filter Replacement' : '',
  })
}

function addQuoteComponentFromCatalog() {
  const found = ERPNEXT_CONSUMABLE_CATALOG.find(c => c.erpnextItemCode === quoteSelectedCatalogCode.value)
  if (!found) return
  quoteForm.replacementComponents.push({
    id: `qcc-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: found.erpnextItemCode,
    itemName: found.itemName,
    uom: found.uom,
    qty: 1,
    unitPriceKes: found.erpUnitPrice,
    notes: '',
  })
}

function addCustomQuoteComponent() {
  quoteForm.replacementComponents.push({
    id: `qcm-${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: '',
    itemName: 'Replacement Component',
    uom: 'Nos',
    qty: 1,
    unitPriceKes: 0,
    notes: '',
  })
}

function removeQuoteComponent(id: string) {
  quoteForm.replacementComponents = quoteForm.replacementComponents.filter(c => c.id !== id)
}

function removeQuoteWorkItem(id: string) {
  quoteForm.workItems = quoteForm.workItems.filter(w => w.id !== id)
}

async function generateQuotePdf(mode: 'download' | 'preview') {
  if (!quoteForm.customerName.trim()) {
    quoteError.value = 'Please enter the Customer Name.'
    return
  }
  if (!quoteForm.assetName.trim()) {
    quoteError.value = 'Please enter the Asset Name.'
    return
  }
  quoteBusy.value = true
  quoteError.value = null
  try {
    const payload = {
      quote_number: quoteForm.quoteNumber.trim() || undefined,
      job_card_id: quoteForm.jobCardId || undefined,
      job_card_no: quoteForm.jobCardNo.trim() || undefined,
      customer_name: quoteForm.customerName.trim(),
      erpnext_customer_id: quoteForm.erpnextCustomerId.trim() || undefined,
      asset_id: quoteForm.assetId.trim() || undefined,
      asset_name: quoteForm.assetName.trim(),
      site_name: quoteForm.siteName.trim() || undefined,
      site_location: quoteForm.siteLocation.trim() || undefined,
      job_type: quoteForm.jobType.trim() || 'Preventive Service & Component Replacement',
      printing_mode: quoteForm.printingMode,
      currency: 'KES',
      on_site_labor_rate_kes: Math.max(0, Number(quoteForm.onSiteLaborRateKes) || 0),
      estimated_labor_hours: Math.max(0, Number(quoteForm.estimatedLaborHours) || 0),
      technician_count: Math.max(1, Math.round(Number(quoteForm.technicianCount) || 1)),
      technician_multiplier: Math.max(0.1, Number(quoteForm.technicianMultiplier) || 1.0),
      billed_transport_kes: Math.max(0, Number(quoteForm.billedTransportKes) || 0),
      transport_zone_ref: quoteForm.transportZoneRef.trim() || 'Standard Service Zone',
      replacement_components: quoteForm.replacementComponents
        .filter(c => c.itemName.trim().length > 0)
        .map(c => ({
          item_code: c.itemCode.trim(),
          item_name: c.itemName.trim(),
          uom: c.uom.trim() || 'Nos',
          qty: Math.max(0.01, Number(c.qty) || 1),
          unit_price_kes: Math.max(0, Number(c.unitPriceKes) || 0),
          notes: (c.notes || '').trim(),
        })),
      work_items: quoteForm.workItems
        .filter(w => w.description.trim().length > 0)
        .map(w => ({
          description: w.description.trim(),
          qty: Math.max(0.01, Number(w.qty) || 1),
          unit_rate_kes: Math.max(0, Number(w.unitRateKes) || 0),
        })),
      discount_kes: Math.max(0, Number(quoteForm.discountKes) || 0),
      vat_rate_pct: quoteForm.includeVat ? 16.0 : 0.0,
      valid_days: Math.max(1, Math.round(Number(quoteForm.validDays) || 14)),
      lpo_number: quoteForm.lpoNumber.trim() || undefined,
      show_payment_details: quoteForm.showPaymentDetails,
      bank_account_name: quoteForm.bankAccountName.trim() || 'PURVEYOR BM LTD',
      bank_account_number: quoteForm.bankAccountNumber.trim() || '01192945451300',
      bank_name: quoteForm.bankName.trim() || 'COOPERATIVE BANK',
      bank_branch: quoteForm.bankBranch.trim() || 'DONHOLM BRANCH',
      mpesa_paybill_label: quoteForm.mpesaPaybillLabel.trim() || 'UWS PAYBILL',
      mpesa_paybill_number: quoteForm.mpesaPaybillNumber.trim() || '523000',
      mpesa_account_number: quoteForm.mpesaAccountNumber.trim() || '445577#',
      notes: quoteForm.notes.trim(),
    }

    const res = await fetch(`/api/job-cards/quote/pdf${mode === 'preview' ? '?inline=true' : ''}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    })

    if (!res.ok) {
      const errJson = await res.json().catch(() => null)
      throw new Error(errJson?.statusMessage || errJson?.message || `PDF generation failed (${res.status})`)
    }

    const savedQuoteNumber = res.headers.get('x-quote-number') || quoteForm.quoteNumber || 'Quote'
    const savedValidUntil = res.headers.get('x-quote-valid-until') || ''
    const savedMode = res.headers.get('x-quote-printing-mode') || quoteForm.printingMode

    const blob = await res.blob()
    const blobUrl = URL.createObjectURL(blob)
    const disp = res.headers.get('content-disposition') || ''
    const match = disp.match(/filename="([^"]+)"/)
    const fallbackSlug = `${savedQuoteNumber}_${quoteForm.customerName}_${quoteForm.assetName}`
      .replace(/[^A-Za-z0-9_-]+/g, '-')
    const filename = match?.[1] || `${fallbackSlug}.pdf`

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

    const expiryDateLabel = savedValidUntil
      ? new Intl.DateTimeFormat('en-GB', { day: '2-digit', month: 'short', year: 'numeric' }).format(new Date(savedValidUntil))
      : `${quoteForm.validDays} days`
    quotePersistedNotice.value = {
      quoteNumber: savedQuoteNumber,
      validUntil: expiryDateLabel,
      printingMode: savedMode === 'PRICE_SENSITIVE_CLIENTS' ? 'Price-Sensitive Clients' : 'Standard Itemized',
    }
    syncNotice.value = `Generated & saved ${quotePersistedNotice.value.printingMode} Quote PDF (${savedQuoteNumber}) — tracked in Follow-Up Center until ${expiryDateLabel} (${formatKes(quoteTotals.value.grandTotal)}).`
  } catch (err: any) {
    quoteError.value = err?.message || 'Failed to generate Client Quote PDF.'
  } finally {
    quoteBusy.value = false
  }
}

// --- Technician & Site Delivery Note (PDF — Zero Pricing per Company Policy) ---
const showDeliveryNoteModal = ref(false)
const deliveryNoteBusy = ref(false)
const deliveryNoteError = ref<string | null>(null)
const deliveryNoteSelectedCatalogCode = ref(ERPNEXT_CONSUMABLE_CATALOG[0]?.erpnextItemCode || 'PART-PP-5M')

const deliveryNoteForm = reactive({
  deliveryNoteNumber: '',
  jobCardId: '',
  jobCardNo: '',
  assetId: '',
  customerName: '',
  erpnextCustomerId: '',
  assetName: '',
  siteName: '',
  siteLocation: '',
  jobType: 'Equipment & Parts Delivery',
  dispatchedBy: 'Purveyor Store / Dispatch',
  deliveredBy: '',
  vehicleReg: '',
  recipientName: '',
  items: [] as DeliveryNoteItemLine[],
  workScopeItems: [] as DeliveryNoteScopeLine[],
  notes: '',
})

const selectedDeliveryAsset = computed<LiveAssetOption | null>(() => {
  if (!deliveryNoteForm.assetId) return null
  return liveAssets.value.find(a => a.assetId === deliveryNoteForm.assetId) || null
})

const deliveryNoteTotals = computed(() => {
  const validItems = deliveryNoteForm.items.filter(i => i.itemName.trim())
  const totalQty = Math.round(
    validItems.reduce((sum, i) => sum + Math.max(0, Number(i.qty) || 0), 0) * 100,
  ) / 100
  return {
    lineCount: validItems.length,
    totalQty,
    scopeCount: deliveryNoteForm.workScopeItems.filter(s => s.description.trim()).length,
  }
})

function buildDefaultDeliveryNoteNumber(refLabel?: string): string {
  const today = new Date().toISOString().slice(0, 10).replaceAll('-', '')
  const cleanRef = (refLabel || 'DISPATCH').replace(/[^A-Za-z0-9-]+/g, '-').replace(/^-|-$/g, '')
  return `DN-${cleanRef || 'DISPATCH'}-${today}`
}

function resolveTechnicianNamesLabel(techIds: string[]): string {
  if (!techIds.length) return ''
  return techIds
    .map((id) => {
      const match = liveTechnicians.value.find(t => t.id === id || t.username === id)
      return match?.fullName || id
    })
    .filter(Boolean)
    .join(', ')
}

function openDeliveryNoteModalForSelected() {
  const job = selected.value
  if (!job) {
    openStandaloneDeliveryNoteModal()
    return
  }
  deliveryNoteError.value = null
  deliveryNoteForm.deliveryNoteNumber = buildDefaultDeliveryNoteNumber(job.jobCardNo)
  deliveryNoteForm.jobCardId = job.id
  deliveryNoteForm.jobCardNo = job.jobCardNo
  deliveryNoteForm.assetId = job.assetId || ''
  deliveryNoteForm.customerName = job.clientName
  deliveryNoteForm.erpnextCustomerId = job.erpnextCustomerId || ''
  deliveryNoteForm.assetName = job.assetId ? job.assetName : `${job.systemType} (${job.siteName || 'Field Equipment'})`
  deliveryNoteForm.siteName = job.siteName || ''
  deliveryNoteForm.siteLocation = job.siteLocation || ''
  deliveryNoteForm.jobType = job.jobType || 'Equipment & Parts Delivery'
  deliveryNoteForm.dispatchedBy = 'Purveyor Store / Dispatch'
  deliveryNoteForm.deliveredBy = resolveTechnicianNamesLabel(job.assignedTechnicians)
  deliveryNoteForm.vehicleReg = ''
  deliveryNoteForm.recipientName = ''
  // Copy parts/consumables strictly WITHOUT any pricing/rates
  deliveryNoteForm.items = job.consumables.map((c, idx) => ({
    id: c.id || `dn-item-${Date.now()}-${idx}`,
    itemCode: c.erpnextItemCode || '',
    itemName: c.itemName,
    uom: c.uom || 'Nos',
    qty: Math.max(1, Number(c.qty) || 1),
    serialOrBatch: '',
    conditionNote: c.coverageReason && c.coverageReason !== 'Billable' ? `${c.coverageReason} Supply` : 'New / Sealed',
  }))
  // Copy planned work scope descriptions & qty ONLY (zero pricing)
  const scopeFromOrders: DeliveryNoteScopeLine[] = job.workDoneOrders
    .filter(o => o.approvalStatus !== 'REJECTED')
    .map((o, idx) => ({
      id: o.workItemId || `dn-scope-ord-${idx}`,
      description: o.title || o.description,
      qty: Math.max(1, Number(o.qty) || 1),
      uom: 'Job',
    }))
  const seenScope = new Set(scopeFromOrders.map(s => s.description.trim().toLowerCase()))
  const scopeFromLegacy: DeliveryNoteScopeLine[] = job.workDoneItems
    .filter(w => w.description.trim() && !seenScope.has(w.description.trim().toLowerCase()))
    .map((w, idx) => ({
      id: w.id || `dn-scope-${idx}`,
      description: w.description,
      qty: Math.max(1, Number(w.qty) || 1),
      uom: 'Job',
    }))
  deliveryNoteForm.workScopeItems = [...scopeFromOrders, ...scopeFromLegacy]
  deliveryNoteForm.notes = ''
  showDeliveryNoteModal.value = true
}

function openStandaloneDeliveryNoteModal() {
  deliveryNoteError.value = null
  const firstAsset = liveAssets.value[0]
  const firstTech = activeTechnicians.value[0] || liveTechnicians.value[0]
  deliveryNoteForm.deliveryNoteNumber = buildDefaultDeliveryNoteNumber('DISPATCH')
  deliveryNoteForm.jobCardId = ''
  deliveryNoteForm.jobCardNo = ''
  deliveryNoteForm.assetId = firstAsset?.assetId || ''
  deliveryNoteForm.customerName = firstAsset?.clientName || ''
  deliveryNoteForm.erpnextCustomerId = firstAsset?.erpnextCustomerId || ''
  deliveryNoteForm.assetName = firstAsset?.assetName || ''
  deliveryNoteForm.siteName = firstAsset?.siteName || ''
  deliveryNoteForm.siteLocation = firstAsset?.siteLocation || ''
  deliveryNoteForm.jobType = 'Equipment & Parts Delivery'
  deliveryNoteForm.dispatchedBy = 'Purveyor Store / Dispatch'
  deliveryNoteForm.deliveredBy = firstTech?.fullName || ''
  deliveryNoteForm.vehicleReg = ''
  deliveryNoteForm.recipientName = ''
  deliveryNoteForm.items = []
  deliveryNoteForm.workScopeItems = []
  deliveryNoteForm.notes = ''
  showDeliveryNoteModal.value = true
}

function onSelectDeliveryAsset(assetId: string) {
  deliveryNoteForm.assetId = assetId
  const found = liveAssets.value.find(a => a.assetId === assetId)
  if (!found) return
  if (found.clientName) deliveryNoteForm.customerName = found.clientName
  if (found.erpnextCustomerId) deliveryNoteForm.erpnextCustomerId = found.erpnextCustomerId
  deliveryNoteForm.assetName = found.assetName
  deliveryNoteForm.siteName = found.siteName
  deliveryNoteForm.siteLocation = found.siteLocation
}

function addDeliveryItemFromAsset(comp: AssetReplacementComponentOption) {
  deliveryNoteForm.items.push({
    id: `dn-item-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: comp.erpnextItemCode,
    itemName: comp.itemName,
    uom: comp.uom || 'Nos',
    qty: Math.max(1, Number(comp.qty) || 1),
    serialOrBatch: '',
    conditionNote: 'New / Sealed',
  })
}

function addDeliveryItemFromCatalog() {
  const found = ERPNEXT_CONSUMABLE_CATALOG.find(c => c.erpnextItemCode === deliveryNoteSelectedCatalogCode.value)
  if (!found) return
  deliveryNoteForm.items.push({
    id: `dn-item-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: found.erpnextItemCode,
    itemName: found.itemName,
    uom: found.uom,
    qty: 1,
    serialOrBatch: '',
    conditionNote: 'New / Sealed',
  })
}

function addCustomDeliveryItem() {
  deliveryNoteForm.items.push({
    id: `dn-item-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    itemCode: '',
    itemName: '',
    uom: 'Nos',
    qty: 1,
    serialOrBatch: '',
    conditionNote: 'New / Sealed',
  })
}

function removeDeliveryItem(id: string) {
  deliveryNoteForm.items = deliveryNoteForm.items.filter(i => i.id !== id)
}

function removeDeliveryScopeItem(id: string) {
  deliveryNoteForm.workScopeItems = deliveryNoteForm.workScopeItems.filter(s => s.id !== id)
}

async function generateDeliveryNotePdf(mode: 'download' | 'preview') {
  if (!deliveryNoteForm.customerName.trim()) {
    deliveryNoteError.value = 'Please enter the Customer Name.'
    return
  }
  if (!deliveryNoteForm.assetName.trim()) {
    deliveryNoteError.value = 'Please enter the Asset Name.'
    return
  }
  deliveryNoteBusy.value = true
  deliveryNoteError.value = null
  try {
    const payload = {
      delivery_note_number: deliveryNoteForm.deliveryNoteNumber.trim() || undefined,
      job_card_id: deliveryNoteForm.jobCardId || undefined,
      job_card_no: deliveryNoteForm.jobCardNo.trim() || undefined,
      customer_name: deliveryNoteForm.customerName.trim(),
      erpnext_customer_id: deliveryNoteForm.erpnextCustomerId.trim() || undefined,
      asset_id: deliveryNoteForm.assetId.trim() || undefined,
      asset_name: deliveryNoteForm.assetName.trim(),
      site_name: deliveryNoteForm.siteName.trim() || undefined,
      site_location: deliveryNoteForm.siteLocation.trim() || undefined,
      job_type: deliveryNoteForm.jobType.trim() || 'Equipment & Parts Delivery',
      dispatched_by: deliveryNoteForm.dispatchedBy.trim() || 'Purveyor Store / Dispatch',
      delivered_by: deliveryNoteForm.deliveredBy.trim(),
      vehicle_reg: deliveryNoteForm.vehicleReg.trim(),
      recipient_name: deliveryNoteForm.recipientName.trim(),
      items: deliveryNoteForm.items
        .filter(i => i.itemName.trim())
        .map(i => ({
          item_code: i.itemCode.trim(),
          item_name: i.itemName.trim(),
          uom: i.uom.trim() || 'Nos',
          qty: Math.max(0.01, Number(i.qty) || 1),
          serial_or_batch: i.serialOrBatch.trim(),
          condition_note: i.conditionNote.trim(),
        })),
      work_scope_items: deliveryNoteForm.workScopeItems
        .filter(s => s.description.trim())
        .map(s => ({
          description: s.description.trim(),
          qty: Math.max(0.01, Number(s.qty) || 1),
          uom: s.uom.trim() || 'Job',
        })),
      notes: deliveryNoteForm.notes.trim(),
    }

    const res = await fetch(`/api/job-cards/delivery-note/pdf${mode === 'preview' ? '?inline=true' : ''}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(payload),
    })

    if (!res.ok) {
      const errJson = await res.json().catch(() => null)
      throw new Error(errJson?.statusMessage || errJson?.message || `Delivery Note PDF generation failed (${res.status})`)
    }

    const blob = await res.blob()
    const blobUrl = URL.createObjectURL(blob)
    const disp = res.headers.get('content-disposition') || ''
    const match = disp.match(/filename="([^"]+)"/)
    const fallbackSlug = `${deliveryNoteForm.deliveryNoteNumber || 'DeliveryNote'}_${deliveryNoteForm.customerName}_${deliveryNoteForm.assetName}`
      .replace(/[^A-Za-z0-9_-]+/g, '-')
    const filename = match?.[1] || `${fallbackSlug}.pdf`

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

    syncNotice.value = `Generated non-priced Delivery Note PDF (${filename}) for ${deliveryNoteForm.customerName} — ${deliveryNoteForm.assetName} (${deliveryNoteTotals.value.lineCount} item line(s)).`
  } catch (err: any) {
    deliveryNoteError.value = err?.message || 'Failed to generate Delivery Note PDF.'
  } finally {
    deliveryNoteBusy.value = false
  }
}
</script>

<template>
  <section class="space-y-6 p-4 md:p-8">
    <!-- Top Header + Realtime Status -->
    <div class="flex flex-col justify-between gap-4 md:flex-row md:items-center">
      <div>
        <div class="flex items-center gap-2">
          <h1 class="text-2xl font-bold">Job Card Dispatch &amp; Billing Rules</h1>
          <UBadge :color="realtimeStatus === 'connected' ? 'success' : realtimeStatus === 'connecting' ? 'info' : 'warning'" variant="subtle">
            Realtime {{ realtimeStatus === 'connected' ? 'SSE Live' : realtimeStatus === 'connecting' ? 'Connecting…' : 'Pull Sync' }}
          </UBadge>
        </div>
        <p class="text-muted text-sm">
          Dispatch asset-linked (<code>#asset-&lt;id&gt;</code>) or standalone (<code>#job-&lt;no&gt;</code>) Job Cards,
          author pre/post checklists, enforce KES transport ranges &amp; upward-only ERPNext consumable prices, and sync live to mobile.
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <UButton
          icon="i-lucide-refresh-cw"
          variant="soft"
          color="neutral"
          :loading="loadingLiveData"
          @click="loadLiveWorkspaceData()"
        >
          Refresh
        </UButton>
        <UButton
          icon="i-lucide-rotate-ccw"
          variant="soft"
          color="warning"
          :loading="resettingJobs"
          @click="resetAllJobsToAssigned"
        >
          Reset Jobs
        </UButton>
        <UButton
          icon="i-lucide-truck"
          variant="outline"
          color="neutral"
          @click="openStandaloneDeliveryNoteModal"
        >
          Delivery Note (PDF)
        </UButton>
        <UButton
          icon="i-lucide-file-text"
          variant="outline"
          color="primary"
          @click="openStandaloneQuoteModal"
        >
          Client Quote (PDF)
        </UButton>
        <UButton icon="i-lucide-plus" color="primary" @click="showDispatchModal = true">
          Dispatch Job Card
        </UButton>
      </div>
    </div>

    <!-- Feedback Banners -->
    <UAlert
      v-if="syncError"
      color="error"
      variant="soft"
      icon="i-lucide-alert-triangle"
      :title="syncError"
      close
      @update:open="syncError = null"
    />
    <UAlert
      v-if="syncNotice"
      color="success"
      variant="soft"
      icon="i-lucide-radio"
      :title="syncNotice"
      close
      @update:open="syncNotice = null"
    />

    <!-- KPI Summary Row -->
    <div class="grid grid-cols-2 gap-3 md:grid-cols-4">
      <UCard>
        <p class="text-muted text-xs uppercase">Total Active Jobs</p>
        <p class="text-2xl font-bold">{{ jobs.length }}</p>
      </UCard>
      <UCard>
        <p class="text-muted text-xs uppercase">Asset Channels (#asset)</p>
        <p class="text-2xl font-bold">{{ jobs.filter(j => j.channelScope === 'ASSET').length }}</p>
      </UCard>
      <UCard>
        <p class="text-muted text-xs uppercase">Standalone Channels (#job)</p>
        <p class="text-2xl font-bold">{{ jobs.filter(j => j.channelScope === 'JOB_CARD').length }}</p>
      </UCard>
      <UCard>
        <p class="text-muted text-xs uppercase">Realtime Events Pushed</p>
        <p class="text-2xl font-bold">{{ realtimeEvents.length }}</p>
      </UCard>
    </div>

    <div class="grid gap-6 xl:grid-cols-[360px_1fr]">
      <!-- Left Queue + Realtime Stream -->
      <div class="space-y-4">
        <UCard>
          <div class="mb-3 flex items-center justify-between">
            <h2 class="font-semibold">Dispatched Queue</h2>
            <UBadge variant="subtle">{{ filteredJobs.length }}</UBadge>
          </div>
          <UInput v-model="search" icon="i-lucide-search" placeholder="Search job, client, #channel..." class="mb-3" />
          <div class="mb-3 flex gap-1.5">
            <UButton size="xs" :variant="scopeFilter === 'ALL' ? 'solid' : 'soft'" @click="scopeFilter = 'ALL'">All</UButton>
            <UButton size="xs" :variant="scopeFilter === 'ASSET' ? 'solid' : 'soft'" @click="scopeFilter = 'ASSET'">#asset</UButton>
            <UButton size="xs" :variant="scopeFilter === 'JOB_CARD' ? 'solid' : 'soft'" @click="scopeFilter = 'JOB_CARD'">#job</UButton>
          </div>
          <div v-if="loadingLiveData && jobs.length === 0" class="py-8 text-center text-sm text-muted">
            Loading live Job Cards from backend…
          </div>
          <div v-else-if="filteredJobs.length === 0" class="rounded-lg border border-dashed border-default p-6 text-center text-sm text-muted">
            <p class="font-medium text-default">No live Job Cards yet</p>
            <p class="mt-1 text-xs">Dispatch a Job Card to assign it to a technician from /users and sync it live to the Android app.</p>
          </div>
          <div v-else class="space-y-2">
            <button
              v-for="job in filteredJobs"
              :key="job.id"
              class="w-full rounded-lg border p-3 text-left transition hover:bg-elevated"
              :class="selectedId === job.id ? 'border-primary bg-elevated' : 'border-default'"
              @click="selectedId = job.id"
            >
              <div class="flex items-start gap-2.5">
                <div
                  v-if="job.siteImageUrl"
                  class="h-11 w-14 shrink-0 overflow-hidden rounded border border-default bg-muted/30"
                >
                  <img
                    :src="resolveDashboardPhotoUrl(job.siteImageUrl)"
                    :alt="job.siteName || job.jobCardNo"
                    class="h-full w-full object-cover"
                  >
                </div>
                <div class="min-w-0 flex-1">
                  <div class="flex items-center justify-between gap-2">
                    <span class="font-semibold">{{ job.jobCardNo }}</span>
                    <UBadge :color="job.channelScope === 'ASSET' ? 'primary' : 'warning'" variant="subtle" size="xs">
                      {{ job.channelHandle }}
                    </UBadge>
                  </div>
                  <p class="mt-1 truncate text-sm font-medium">{{ job.clientName }}</p>
                  <p class="truncate text-muted text-xs">{{ job.siteName }} · {{ job.assetName }}</p>
                </div>
              </div>
              <div class="mt-2 flex items-center justify-between text-xs">
                <span class="text-muted">{{ job.status.replaceAll('_', ' ') }}</span>
                <span class="font-semibold text-primary">
                  {{ formatKes(computeJobCardDispatchBilling(job.timeRule, job.transportRule, job.workDoneItems, job.consumables).grandTotal) }}
                </span>
              </div>
            </button>
          </div>
        </UCard>

        <!-- Live Realtime Sync Event Log -->
        <UCard>
          <template #header>
            <div class="flex items-center justify-between">
              <h3 class="text-sm font-semibold">Realtime Sync Stream</h3>
              <UBadge color="success" variant="soft" size="xs">Live</UBadge>
            </div>
          </template>
          <div class="max-h-72 space-y-2 overflow-y-auto pr-1">
            <div
              v-for="ev in realtimeEvents"
              :key="ev.eventSeq"
              class="rounded border border-default p-2 text-xs"
            >
              <div class="flex items-center justify-between gap-2">
                <UBadge size="xs" variant="subtle">{{ ev.eventType }}</UBadge>
                <span class="text-muted">#{{ ev.eventSeq }}</span>
              </div>
              <p class="mt-1">{{ ev.summary }}</p>
            </div>
          </div>
        </UCard>
      </div>

      <!-- Right Detail Workspace -->
      <UCard v-if="selected && selectedBillingSummary">
        <!-- Job Identity & Channel Badge -->
        <div class="flex flex-col justify-between gap-4 border-b border-default pb-4 md:flex-row">
          <div class="flex flex-col gap-3 sm:flex-row sm:items-start">
            <div class="flex flex-col items-start gap-1.5 shrink-0">
              <div class="h-20 w-28 overflow-hidden rounded-lg border border-default bg-muted/30 flex items-center justify-center">
                <img
                  v-if="selectedSiteImageUrl"
                  :src="selectedSiteImageUrl"
                  :alt="selected.siteName || selected.assetName"
                  class="h-full w-full object-cover"
                >
                <div v-else class="flex flex-col items-center gap-1 text-center text-[10px] text-muted px-2">
                  <UIcon name="i-lucide-image" class="h-5 w-5" />
                  <span>No Site Image</span>
                </div>
              </div>
              <input
                ref="sitePhotoInputRef"
                type="file"
                accept="image/jpeg,image/png,image/webp"
                class="hidden"
                @change="onSelectedSitePhotoSelected"
              >
              <UButton
                size="xs"
                variant="soft"
                color="primary"
                icon="i-lucide-camera"
                :loading="uploadingSiteImage"
                class="w-28 justify-center"
                @click="sitePhotoInputRef?.click()"
              >
                {{ selectedSiteImageUrl ? 'Update Site Photo' : 'Set Site Photo' }}
              </UButton>
            </div>
            <div class="space-y-1">
              <div class="flex flex-wrap items-center gap-2">
                <span class="font-mono text-sm font-semibold">{{ selected.jobCardNo }}</span>
                <UBadge :color="selected.channelScope === 'ASSET' ? 'primary' : 'warning'" variant="solid">
                  {{ selected.channelHandle }} ({{ selected.channelScope === 'ASSET' ? 'Asset Thread' : 'Standalone Job Channel' }})
                </UBadge>
                <UBadge variant="subtle">{{ selected.status.replaceAll('_', ' ') }}</UBadge>
              </div>
              <h2 class="text-xl font-bold">{{ selected.clientName }} · {{ selected.siteName }}</h2>
              <p class="text-muted text-sm">
                {{ selected.assetId ? `Asset: ${selected.assetId} (${selected.assetName})` : 'Standalone Job (no asset_id linked)' }}
                · {{ selected.jobType }} · {{ selected.scheduledLabel }}
              </p>
              <p class="text-[11px] text-muted">
                Updating the site photo links directly to {{ selected.assetId ? `project ${selected.assetId}` : `site "${selected.siteName}"` }} across Dashboard &amp; Android.
              </p>
            </div>
          </div>
          <div class="text-left md:text-right">
            <p class="text-muted text-xs uppercase">Live Billable Total (KES)</p>
            <p class="text-2xl font-bold text-primary">{{ formatKes(selectedBillingSummary.grandTotal) }}</p>
            <div class="mt-1 flex flex-wrap items-center gap-2 md:justify-end">
              <UBadge :color="selectedBillingSummary.isValid ? 'success' : 'error'" variant="soft" size="xs">
                {{ selectedBillingSummary.isValid ? 'All Billing Rules Valid' : `${selectedBillingSummary.validationErrors.length} Rule Violation(s)` }}
              </UBadge>
              <UButton
                size="xs"
                variant="outline"
                color="neutral"
                icon="i-lucide-truck"
                @click="openDeliveryNoteModalForSelected"
              >
                Delivery Note PDF
              </UButton>
              <UButton
                size="xs"
                variant="outline"
                color="primary"
                icon="i-lucide-file-down"
                @click="openQuoteModalForSelected"
              >
                Client Quote PDF
              </UButton>
              <UButton
                size="xs"
                variant="soft"
                color="error"
                icon="i-lucide-trash-2"
                :loading="deletingJobId === selected.id"
                :disabled="deletingJobId !== null || savingMutation"
                @click="deleteJobCard(selected)"
              >
                Delete Job Card
              </UButton>
            </div>
          </div>
        </div>

        <!-- Technician Assignment Strip -->
        <div class="my-4 flex flex-wrap items-center gap-2">
          <span class="text-muted text-xs font-semibold uppercase">Assigned Technicians:</span>
          <UButton
            v-for="tech in technicianButtonsForSelected"
            :key="tech.id"
            size="xs"
            :disabled="savingMutation"
            :variant="selected.assignedTechnicians.includes(tech.id) ? 'solid' : 'outline'"
            :color="selected.assignedTechnicians.includes(tech.id) ? 'primary' : 'neutral'"
            @click="toggleTechnicianAssignment(tech.id)"
          >
            {{ tech.name }}
          </UButton>
          <span v-if="technicianButtonsForSelected.length === 0" class="text-xs text-muted">
            No active technicians found in <NuxtLink to="/users" class="underline text-primary">/users</NuxtLink>.
          </span>
        </div>

        <!-- Section Switcher -->
        <div class="mb-5 flex gap-2 border-b border-default pb-3">
          <UButton size="sm" :variant="activeEditorTab === 'billing' ? 'solid' : 'ghost'" icon="i-lucide-banknote" @click="activeEditorTab = 'billing'">
            Billing Rules (KES)
          </UButton>
          <UButton size="sm" :variant="activeEditorTab === 'checklists' ? 'solid' : 'ghost'" icon="i-lucide-list-checks" @click="activeEditorTab = 'checklists'">
            Pre/Post Checklists ({{ selected.preChecklist.length + selected.postChecklist.length }})
          </UButton>
          <UButton size="sm" :variant="activeEditorTab === 'overview' ? 'solid' : 'ghost'" icon="i-lucide-git-branch" @click="activeEditorTab = 'overview'">
            Workflow &amp; Channel
          </UButton>
        </div>

        <!-- TAB 1: BILLING RULES (TRANSPORT RANGE, UPWARD-ONLY CONSUMABLES, WORK DONE, TIME) -->
        <div v-if="activeEditorTab === 'billing'" class="space-y-6">
          <UAlert
            v-if="!selectedBillingSummary.isValid"
            color="error"
            variant="soft"
            icon="i-lucide-shield-alert"
            title="Billing Rule Validation Blocked"
            :description="selectedBillingSummary.validationErrors.join(' | ')"
          />

          <!-- 1. Transport Pricing (Range) -->
          <UCard>
            <template #header>
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 class="font-semibold">1. Transport Pricing (Enforced Min–Max Range)</h3>
                  <p class="text-muted text-xs">Billed transport must stay inside [Min, Max] unless explicitly overridden by an Admin.</p>
                </div>
                <span class="font-semibold text-primary">{{ formatKes(selectedBillingSummary.transportTotal) }}</span>
              </div>
            </template>
            <div class="space-y-3">
              <div class="flex flex-wrap gap-1.5">
                <UButton
                  v-for="z in KENYA_TRANSPORT_ZONES"
                  :key="z.label"
                  size="xs"
                  variant="soft"
                  @click="applyZonePreset(z.label)"
                >
                  {{ z.label.split('(')[0].trim() }} ({{ formatKes(z.min) }}–{{ formatKes(z.max) }})
                </UButton>
              </div>
              <div class="grid gap-3 md:grid-cols-4">
                <UFormField label="Zone / Route Ref">
                  <UInput v-model="selected.transportRule.transportZoneRef" />
                </UFormField>
                <UFormField label="Min Transport (KES)">
                  <UInput v-model.number="selected.transportRule.transportMinAmount" type="number" min="0" />
                </UFormField>
                <UFormField label="Max Transport (KES)">
                  <UInput v-model.number="selected.transportRule.transportMaxAmount" type="number" min="0" />
                </UFormField>
                <UFormField label="Billed Transport (KES)">
                  <UInput v-model.number="selected.transportRule.transportBilledAmount" type="number" min="0" />
                </UFormField>
              </div>
              <div
                v-if="selectedTransportValidation?.outOfRange"
                class="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-warning p-3 text-sm"
              >
                <div>
                  <p class="font-semibold text-warning">
                    Transport amount is outside [{{ formatKes(selected.transportRule.transportMinAmount) }}, {{ formatKes(selected.transportRule.transportMaxAmount) }}]
                  </p>
                  <p class="text-muted text-xs">Enable explicit Admin override with reason to allow billing outside range.</p>
                </div>
                <div class="flex items-center gap-3">
                  <UCheckbox v-model="selected.transportRule.transportAdminOverride" label="Admin Override" />
                  <UInput
                    v-if="selected.transportRule.transportAdminOverride"
                    v-model="selected.transportRule.transportOverrideReason"
                    placeholder="Override reason"
                    size="sm"
                  />
                </div>
              </div>
            </div>
          </UCard>

          <!-- 2. Consumables / Parts (Asset BOM Guardrail + ERP Floor + Upward-Only Adjustment) -->
          <UCard>
            <template #header>
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <div class="flex flex-wrap items-center gap-2">
                    <h3 class="font-semibold">2. Consumables / Parts Pricing (Asset BOM Guardrail)</h3>
                    <UBadge v-if="selectedHasAssetBom" color="success" variant="subtle" size="xs">
                      Asset BOM Active · {{ selectedAssetBomComponents.length }} Assigned Item(s)
                    </UBadge>
                    <UBadge v-else color="neutral" variant="subtle" size="xs">
                      Standalone / No Asset BOM
                    </UBadge>
                  </div>
                  <p class="text-muted text-xs mt-0.5">
                    Scoped to items assigned to {{ selected.assetId || 'this job' }} during asset build. Strictly enforces <code>dashboard_unit_price &gt;= erp_unit_price</code>.
                  </p>
                </div>
                <div class="text-right">
                  <p class="font-semibold text-primary">{{ formatKes(selectedBillingSummary.consumablesBillableTotal) }}</p>
                  <p class="text-muted text-xs">
                    ERP Base: {{ formatKes(selectedBillingSummary.consumablesErpBaseTotal) }} ·
                    Upward Adj: +{{ formatKes(selectedBillingSummary.consumablesUpwardAdjustmentTotal) }}
                  </p>
                </div>
              </div>
            </template>

            <!-- Asset BOM Scoped Picker (Default when linked Asset has a BOM) -->
            <div v-if="selectedHasAssetBom" class="mb-4 space-y-3">
              <div class="rounded-lg border border-success/30 bg-success/5 p-3 space-y-2.5">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <p class="text-xs font-semibold text-success">
                    Assigned Asset BOM Consumables &amp; Components ({{ selected.assetId }})
                  </p>
                  <span class="text-[11px] text-muted">1-click to stage only compatible items</span>
                </div>
                <div class="flex flex-wrap gap-1.5">
                  <UButton
                    v-for="bom in selectedAssetBomComponents"
                    :key="bom.erpnextItemCode"
                    size="xs"
                    variant="soft"
                    :color="bom.isFilterConsumable ? 'success' : 'neutral'"
                    icon="i-lucide-plus"
                    @click="addAssetBomConsumable(bom.erpnextItemCode)"
                  >
                    {{ bom.itemName }} · BOM Qty {{ bom.qty }} {{ bom.uom }}
                  </UButton>
                </div>
                <div class="flex flex-wrap items-center gap-2 pt-1">
                  <USelect
                    v-model="selectedBomComponentCode"
                    :items="selectedAssetBomComponents.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (BOM: ${c.qty} ${c.uom} · Floor: ${formatKes(c.erpUnitPrice || c.valuationRate)})`, value: c.erpnextItemCode }))"
                    class="min-w-72 flex-1"
                  />
                  <UButton icon="i-lucide-plus" color="success" variant="soft" @click="addAssetBomConsumable()">
                    Add Asset BOM Item
                  </UButton>
                </div>
              </div>

              <!-- Audited Out-of-BOM Override Gate -->
              <div class="rounded-lg border border-default p-3 space-y-2">
                <div class="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <p class="text-xs font-semibold">Need an item NOT assigned to {{ selected.assetId }}?</p>
                    <p class="text-[11px] text-muted">Hidden by default to prevent wrong consumables. Requires an explicit audit reason.</p>
                  </div>
                  <UCheckbox v-model="allowOutOfBomConsumable" label="Out-of-BOM Catalog Override" />
                </div>
                <div v-if="allowOutOfBomConsumable" class="space-y-2 pt-2 border-t border-default">
                  <UAlert
                    color="warning"
                    variant="soft"
                    icon="i-lucide-alert-triangle"
                    title="Out-of-Asset-BOM Override Enabled"
                    description="Items added below are not registered on this asset's BOM and will be flagged for audit."
                  />
                  <div class="flex flex-wrap items-center gap-2">
                    <USelect
                      v-model="selectedConsumableCode"
                      :items="ERPNEXT_CONSUMABLE_CATALOG.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (ERP: ${formatKes(c.erpUnitPrice)})`, value: c.erpnextItemCode }))"
                      class="min-w-64 flex-1"
                    />
                    <UInput
                      v-model="outOfBomOverrideReason"
                      placeholder="Mandatory override reason (e.g. retrofit / emergency swap)"
                      class="min-w-64 flex-1"
                    />
                    <UButton
                      icon="i-lucide-shield-alert"
                      color="warning"
                      variant="soft"
                      :disabled="!outOfBomOverrideReason.trim()"
                      @click="addConsumableFromErp"
                    >
                      Add Out-of-BOM Item
                    </UButton>
                  </div>
                </div>
              </div>
            </div>

            <!-- Standalone / No-BOM Fallback Picker -->
            <div v-else class="mb-4 flex flex-wrap items-center gap-2">
              <USelect
                v-model="selectedConsumableCode"
                :items="ERPNEXT_CONSUMABLE_CATALOG.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (ERP: ${formatKes(c.erpUnitPrice)})`, value: c.erpnextItemCode }))"
                class="min-w-72 flex-1"
              />
              <UButton icon="i-lucide-plus" variant="soft" @click="addConsumableFromErp">Add ERP Consumable</UButton>
            </div>

            <div v-if="selected.consumables.length === 0" class="text-muted rounded border border-dashed p-4 text-center text-sm">
              No consumables attached yet. {{ selectedHasAssetBom ? 'Select an assigned Asset BOM item above.' : 'Select an item from ERPNext above.' }}
            </div>
            <div v-else class="space-y-3">
              <div
                v-for="line in selected.consumables"
                :key="line.id"
                class="rounded-lg border p-3"
                :class="!validateConsumableLine(line).valid ? 'border-error bg-error/5' : !isConsumableOnSelectedAssetBom(line.erpnextItemCode) ? 'border-warning bg-warning/5' : 'border-default'"
              >
                <div class="grid items-end gap-3 md:grid-cols-12">
                  <div class="md:col-span-4 space-y-1">
                    <p class="text-xs font-mono text-muted">{{ line.erpnextItemCode }}</p>
                    <p class="font-semibold text-sm">{{ line.itemName }}</p>
                    <div class="flex flex-wrap items-center gap-1">
                      <UBadge size="xs" variant="subtle" color="neutral">ERP Floor: {{ formatKes(line.erpUnitPrice) }}</UBadge>
                      <UBadge
                        v-if="selectedHasAssetBom && isConsumableOnSelectedAssetBom(line.erpnextItemCode)"
                        size="xs"
                        variant="subtle"
                        color="success"
                      >
                        Asset BOM (Installed: {{ selectedAssetBomQtyForCode(line.erpnextItemCode) }})
                      </UBadge>
                      <UBadge
                        v-else-if="selectedHasAssetBom"
                        size="xs"
                        variant="subtle"
                        color="error"
                      >
                        OUT OF ASSET BOM
                      </UBadge>
                      <UBadge
                        v-if="selectedAssetBomQtyForCode(line.erpnextItemCode) !== null && line.qty > (selectedAssetBomQtyForCode(line.erpnextItemCode) ?? 0)"
                        size="xs"
                        variant="subtle"
                        color="warning"
                      >
                        Qty exceeds BOM ({{ selectedAssetBomQtyForCode(line.erpnextItemCode) }})
                      </UBadge>
                    </div>
                    <p v-if="line.outOfBomReason" class="text-[11px] text-warning font-medium">
                      Override reason: {{ line.outOfBomReason }}
                    </p>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Qty">
                      <UInput v-model.number="line.qty" type="number" min="1" step="1" size="sm" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Dashboard Price (KES)">
                      <UInput v-model.number="line.dashboardUnitPrice" type="number" :min="line.erpUnitPrice" size="sm" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Coverage">
                      <USelect v-model="line.coverageReason" :items="coverageOptions" size="sm" />
                    </UFormField>
                  </div>
                  <div class="flex items-center justify-between md:col-span-2">
                    <div>
                      <p class="text-xs text-muted">Line Total</p>
                      <p class="font-bold text-sm">{{ formatKes(validateConsumableLine(line).lineTotal) }}</p>
                      <p v-if="validateConsumableLine(line).upwardAdjustmentAmount > 0" class="text-xs text-success">
                        +{{ formatKes(validateConsumableLine(line).upwardAdjustmentAmount) }}/unit
                      </p>
                    </div>
                    <UButton icon="i-lucide-trash-2" color="error" variant="ghost" size="xs" @click="removeConsumable(line.id)" />
                  </div>
                </div>
                <p v-if="!validateConsumableLine(line).valid" class="mt-2 text-xs font-semibold text-error">
                  {{ validateConsumableLine(line).error }}
                </p>
              </div>
            </div>
          </UCard>

          <!-- 3. Work Done Pricing & Time Pricing -->
          <div class="grid gap-4 md:grid-cols-2">
            <UCard>
              <template #header>
                <div class="flex items-center justify-between">
                  <h3 class="font-semibold">3. Work Done Pricing</h3>
                  <UButton size="xs" icon="i-lucide-plus" variant="soft" @click="addWorkDoneRow">Custom Work Item</UButton>
                </div>
              </template>
              <div class="space-y-3">
                <div v-if="selectedAssetWorkTemplates.length > 0" class="rounded-lg border border-primary/25 bg-primary/5 p-2.5 space-y-1.5">
                  <p class="text-[11px] font-semibold text-primary">
                    Suggested Asset BOM Work Templates ({{ selected.assetId }})
                  </p>
                  <div class="flex flex-wrap gap-1.5">
                    <UButton
                      v-for="tpl in selectedAssetWorkTemplates"
                      :key="tpl.templateId"
                      size="xs"
                      variant="soft"
                      color="primary"
                      icon="i-lucide-plus"
                      @click="addWorkDoneFromTemplate(tpl)"
                    >
                      {{ tpl.title }}
                    </UButton>
                  </div>
                </div>
                <div v-for="w in selected.workDoneItems" :key="w.id" class="space-y-2 rounded border border-default p-2.5">
                  <div class="flex items-center gap-2">
                    <UInput v-model="w.description" size="sm" class="flex-1" placeholder="Work item description" />
                    <UButton icon="i-lucide-x" variant="ghost" color="error" size="xs" @click="removeWorkDoneRow(w.id)" />
                  </div>
                  <div v-if="w.linkedComponentCode || w.linkedPromptId" class="flex flex-wrap items-center gap-1.5">
                    <UBadge v-if="w.linkedComponentCode" size="xs" variant="subtle" color="success">
                      Linked BOM Component: {{ w.linkedComponentCode }}
                    </UBadge>
                    <UBadge v-if="w.linkedPromptId" size="xs" variant="subtle" color="warning">
                      Alert Remediation{{ w.linkedFilterUnitId ? ` · ${w.linkedFilterUnitId}` : '' }}
                    </UBadge>
                  </div>
                  <div class="grid grid-cols-3 gap-2">
                    <UInput v-model.number="w.qty" type="number" min="1" size="sm" placeholder="Qty" />
                    <UInput v-model.number="w.workItemRate" type="number" min="0" size="sm" placeholder="Rate (KES)" />
                    <USelect v-model="w.coverageReason" :items="coverageOptions" size="sm" />
                  </div>
                </div>
                <div class="flex justify-between border-t border-default pt-2 text-sm">
                  <span>Billable Work Done:</span>
                  <span class="font-bold">{{ formatKes(selectedBillingSummary.workDoneBillableTotal) }}</span>
                </div>
                <div v-if="selectedBillingSummary.workDoneCoveredTotal > 0" class="flex justify-between text-xs text-muted">
                  <span>Warranty / AMC / Goodwill Covered:</span>
                  <span>{{ formatKes(selectedBillingSummary.workDoneCoveredTotal) }}</span>
                </div>
              </div>
            </UCard>

            <UCard>
              <template #header>
                <div class="flex items-center justify-between">
                  <h3 class="font-semibold">4. On-Site Time Pricing</h3>
                  <span class="font-semibold text-primary">{{ formatKes(selectedBillingSummary.timeOnSiteTotal) }}</span>
                </div>
              </template>
              <div class="grid grid-cols-2 gap-3">
                <UFormField label="Hourly Rate (KES)">
                  <UInput v-model.number="selected.timeRule.hourlyLaborRate" type="number" min="0" />
                </UFormField>
                <UFormField label="Tech Multiplier">
                  <UInput v-model.number="selected.timeRule.technicianMultiplier" type="number" min="0.5" step="0.25" />
                </UFormField>
                <UFormField label="Active Hours">
                  <UInput v-model.number="selected.timeRule.activeHours" type="number" min="0" step="0.25" />
                </UFormField>
                <UFormField label="Technicians">
                  <UInput v-model.number="selected.timeRule.technicianCount" type="number" min="1" step="1" />
                </UFormField>
              </div>
              <div class="mt-3 flex items-center justify-between text-xs">
                <UCheckbox v-model="selected.timeRule.includeBreakInBilling" label="Include Break Hours (explicit approval)" />
                <span class="text-muted">Billable: {{ selectedBillingSummary.billableHours }}h</span>
              </div>
            </UCard>
          </div>

          <!-- 5. Locked Work Done Scope, Dashboard Pricing Approvals & Photo Completion -->
          <UCard>
            <template #header>
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 class="font-semibold">5. Work Done Scope Lock, Additional Approvals &amp; Photo Verification</h3>
                  <p class="text-xs text-muted">
                    Baseline scope locks read-only on Pre-Site Checklist confirmation. Additional on-site work requires Dashboard approval &amp; KES pricing, and technicians can only complete tasks with a photo.
                  </p>
                </div>
                <UBadge
                  :color="selected.preDepartureWorkDoneLocked ? 'warning' : 'neutral'"
                  variant="subtle"
                >
                  {{ selected.preDepartureWorkDoneLocked ? 'Pre-Departure Locked (Read-Only on Mobile)' : 'Pre-Departure Draft' }}
                </UBadge>
              </div>
            </template>

            <div v-if="selected.workDoneOrders.length === 0" class="rounded-lg border border-dashed border-default p-4 text-xs text-muted">
              No locked or requested work-done orders recorded yet. Baseline tasks staged above will lock automatically once the technician confirms the Pre-Site Checklist.
            </div>

            <div v-else class="space-y-3">
              <div
                v-for="order in selected.workDoneOrders"
                :key="order.workItemId"
                class="rounded-lg border p-3 space-y-2"
                :class="order.isBomMatched === false ? 'border-error/60 bg-error/5' : 'border-default'"
              >
                <div class="flex flex-wrap items-start justify-between gap-2">
                  <div>
                    <div class="flex flex-wrap items-center gap-1.5">
                      <span class="font-semibold text-sm">{{ order.title }}</span>
                      <UBadge size="xs" variant="subtle" :color="order.originType === 'PRE_DEPARTURE_BASELINE' ? 'info' : 'secondary'">
                        {{ order.originType === 'PRE_DEPARTURE_BASELINE' ? 'Baseline' : 'Additional Order' }}
                      </UBadge>
                      <UBadge
                        v-if="order.linkedPromptId"
                        size="xs"
                        variant="subtle"
                        :color="order.completionStatus === 'COMPLETED' ? 'success' : 'warning'"
                      >
                        {{ order.completionStatus === 'COMPLETED' ? 'Alert Auto-Cleared' : 'Alert Remediation' }}
                      </UBadge>
                      <UBadge
                        v-if="order.isBomMatched === false"
                        size="xs"
                        variant="solid"
                        color="error"
                      >
                        OUT OF ASSET BOM
                      </UBadge>
                      <UBadge
                        v-else-if="order.matchedComponentName"
                        size="xs"
                        variant="subtle"
                        color="success"
                      >
                        BOM: {{ order.matchedComponentName }}
                      </UBadge>
                      <UBadge
                        size="xs"
                        variant="subtle"
                        :color="order.approvalStatus === 'APPROVED' || order.approvalStatus === 'NOT_REQUIRED' ? 'success' : order.approvalStatus === 'REJECTED' ? 'error' : 'warning'"
                      >
                        {{ order.approvalStatus }}
                      </UBadge>
                      <UBadge
                        size="xs"
                        variant="subtle"
                        :color="order.completionStatus === 'COMPLETED' ? 'success' : 'neutral'"
                      >
                        {{ order.completionStatus === 'COMPLETED' ? 'Photo Completed ✓' : 'Pending Photo' }}
                      </UBadge>
                    </div>
                    <p
                      v-if="order.isBomMatched === false && order.bomWarning"
                      class="mt-1 rounded bg-error/10 px-2 py-1 text-xs font-medium text-error"
                    >
                      {{ order.bomWarning }}
                    </p>
                    <p v-if="order.description" class="text-xs text-muted mt-0.5">{{ order.description }}</p>
                    <p class="text-xs text-muted mt-0.5">
                      Qty {{ order.qty }} · {{ order.coverageType }}
                      <span v-if="order.unitRate !== null"> · Rate {{ formatKes(order.unitRate) }} · Line {{ formatKes(order.lineTotal) }}</span>
                      <span v-else class="text-warning font-medium"> · Awaiting Dashboard Pricing</span>
                    </p>
                  </div>
                  <a
                    v-if="order.completionPhotoRemoteUrl"
                    :href="order.completionPhotoRemoteUrl"
                    target="_blank"
                    class="text-xs font-medium text-primary underline"
                  >
                    View After-Work Photo
                  </a>
                </div>

                <!-- Dashboard Approval & Pricing Controls for Pending Additional Orders -->
                <div
                  v-if="order.originType === 'ADDITIONAL_WORK_ORDER' && order.approvalStatus === 'PENDING_APPROVAL'"
                  class="grid gap-2 rounded-md bg-elevated/60 p-2.5 md:grid-cols-4 items-end"
                >
                  <UFormField label="Approved Unit Rate (KES)">
                    <UInput
                      v-model.number="getWorkDoneApprovalDraft(order.workItemId).rate"
                      type="number"
                      min="0"
                      size="sm"
                      placeholder="e.g. 6500"
                    />
                  </UFormField>
                  <UFormField label="Coverage">
                    <USelect
                      v-model="getWorkDoneApprovalDraft(order.workItemId).coverageType"
                      :items="coverageOptions"
                      size="sm"
                    />
                  </UFormField>
                  <UFormField label="Reject Note (optional)">
                    <UInput
                      v-model="getWorkDoneApprovalDraft(order.workItemId).rejectReason"
                      size="sm"
                      placeholder="Reason if rejecting"
                    />
                  </UFormField>
                  <div class="flex items-center gap-2">
                    <UButton
                      size="sm"
                      color="success"
                      icon="i-lucide-check"
                      :loading="workDoneActionBusy === order.workItemId"
                      @click="approveAdditionalWorkOrder(order.workItemId)"
                    >
                      Approve &amp; Price
                    </UButton>
                    <UButton
                      size="sm"
                      color="error"
                      variant="soft"
                      icon="i-lucide-x"
                      :loading="workDoneActionBusy === order.workItemId"
                      @click="rejectAdditionalWorkOrder(order.workItemId)"
                    >
                      Reject
                    </UButton>
                  </div>
                </div>
              </div>
            </div>
          </UCard>

          <!-- Summary & Push Realtime -->
          <div class="flex flex-col items-start justify-between gap-4 rounded-xl border border-primary/30 bg-primary/5 p-4 md:flex-row md:items-center">
            <div class="space-y-1 text-sm">
              <p class="font-bold">Combined Job Card Total (Draft Sales Invoice Preview)</p>
              <p class="text-muted text-xs">
                Time {{ formatKes(selectedBillingSummary.timeOnSiteTotal) }} +
                Transport {{ formatKes(selectedBillingSummary.transportTotal) }} +
                Work Done {{ formatKes(selectedBillingSummary.workDoneBillableTotal) }} +
                Consumables {{ formatKes(selectedBillingSummary.consumablesBillableTotal) }}
                = <strong class="text-foreground">{{ formatKes(selectedBillingSummary.grandTotal) }}</strong>
              </p>
            </div>
            <div class="flex flex-wrap items-center gap-2">
              <UButton
                icon="i-lucide-truck"
                variant="outline"
                color="neutral"
                @click="openDeliveryNoteModalForSelected"
              >
                Delivery Note (PDF)
              </UButton>
              <UButton
                icon="i-lucide-file-down"
                variant="outline"
                color="primary"
                @click="openQuoteModalForSelected"
              >
                Client Quote (PDF)
              </UButton>
              <UButton
                icon="i-lucide-send"
                color="primary"
                :disabled="!selectedBillingSummary.isValid"
                @click="pushBillingRulesUpdate"
              >
                Save &amp; Push Billing Rules to Mobile
              </UButton>
            </div>
          </div>
        </div>

        <!-- TAB 2: PRE-SITE & POST-SITE CHECKLIST BUILDER -->
        <div v-else-if="activeEditorTab === 'checklists'" class="space-y-4">
          <div class="grid gap-4 md:grid-cols-2">
            <!-- Pre-Site Checklist -->
            <UCard>
              <template #header>
                <div class="flex items-center justify-between">
                  <h3 class="font-semibold">Pre-Site Checklist</h3>
                  <UBadge variant="subtle">{{ selected.preChecklist.length }} items</UBadge>
                </div>
              </template>
              <div class="mb-3 flex gap-2">
                <UInput v-model="newPreLabel" placeholder="Add pre-site safety / tool / chemical check..." class="flex-1" size="sm" @keyup.enter="addChecklistItem('pre')" />
                <UButton size="sm" icon="i-lucide-plus" @click="addChecklistItem('pre')">Add</UButton>
              </div>
              <div class="space-y-2">
                <div v-for="item in selected.preChecklist" :key="item.id" class="flex items-center justify-between gap-2 rounded border border-default p-2 text-sm">
                  <div class="flex items-center gap-2">
                    <UCheckbox v-model="item.checked" />
                    <div>
                      <p :class="item.checked ? 'line-through text-muted' : ''">{{ item.label }}</p>
                      <span class="text-muted text-xs">{{ item.category }} · {{ item.required ? 'Required' : 'Optional' }}</span>
                    </div>
                  </div>
                  <div class="flex items-center gap-1">
                    <UButton size="xs" variant="ghost" @click="item.required = !item.required; pushChecklistUpdate()">
                      {{ item.required ? 'Req' : 'Opt' }}
                    </UButton>
                    <UButton size="xs" variant="ghost" color="error" icon="i-lucide-trash-2" @click="removeChecklistItem('pre', item.id)" />
                  </div>
                </div>
              </div>
              <div class="mt-4 space-y-1.5 border-t border-default pt-3">
                <div class="flex items-center justify-between">
                  <label class="text-xs font-semibold">Pre-Site Recommendation</label>
                  <UBadge variant="subtle" size="xs">Optional</UBadge>
                </div>
                <UTextarea
                  v-model="selected.preChecklistRecommendation"
                  :rows="2"
                  placeholder="Optional pre-departure recommendation, spare tool reminder, or site readiness note..."
                  class="w-full"
                />
              </div>
            </UCard>

            <!-- Post-Site Checklist -->
            <UCard>
              <template #header>
                <div class="flex items-center justify-between">
                  <h3 class="font-semibold">Post-Site Checklist</h3>
                  <UBadge variant="subtle">{{ selected.postChecklist.length }} items</UBadge>
                </div>
              </template>
              <div class="mb-3 flex gap-2">
                <UInput v-model="newPostLabel" placeholder="Add post-work leak / pressure / handover check..." class="flex-1" size="sm" @keyup.enter="addChecklistItem('post')" />
                <UButton size="sm" icon="i-lucide-plus" @click="addChecklistItem('post')">Add</UButton>
              </div>
              <div class="space-y-2">
                <div v-for="item in selected.postChecklist" :key="item.id" class="flex items-center justify-between gap-2 rounded border border-default p-2 text-sm">
                  <div class="flex items-center gap-2">
                    <UCheckbox v-model="item.checked" />
                    <div>
                      <p :class="item.checked ? 'line-through text-muted' : ''">{{ item.label }}</p>
                      <span class="text-muted text-xs">{{ item.category }} · {{ item.required ? 'Required' : 'Optional' }}</span>
                    </div>
                  </div>
                  <div class="flex items-center gap-1">
                    <UButton size="xs" variant="ghost" @click="item.required = !item.required; pushChecklistUpdate()">
                      {{ item.required ? 'Req' : 'Opt' }}
                    </UButton>
                    <UButton size="xs" variant="ghost" color="error" icon="i-lucide-trash-2" @click="removeChecklistItem('post', item.id)" />
                  </div>
                </div>
              </div>
              <div class="mt-4 space-y-1.5 border-t border-default pt-3">
                <div class="flex items-center justify-between">
                  <label class="text-xs font-semibold">Post-Site Recommendation</label>
                  <UBadge variant="subtle" size="xs">Optional</UBadge>
                </div>
                <UTextarea
                  v-model="selected.postChecklistRecommendation"
                  :rows="2"
                  placeholder="Optional post-work recommendation, follow-up maintenance, or client handover advice..."
                  class="w-full"
                />
              </div>
            </UCard>
          </div>
          <div class="flex justify-end">
            <UButton icon="i-lucide-radio" color="primary" @click="pushChecklistUpdate">
              Push Checklist Updates to Mobile App
            </UButton>
          </div>
        </div>

        <!-- TAB 3: WORKFLOW & CHANNEL ROUTING -->
        <div v-else class="space-y-4">
          <div class="grid grid-cols-3 gap-2 md:grid-cols-9">
            <div v-for="(step, idx) in statusSteps" :key="step" class="text-center">
              <div
                class="mx-auto mb-1 h-2 rounded"
                :class="statusSteps.indexOf(selected.status) >= idx ? 'bg-primary' : 'bg-accented'"
              />
              <span class="text-muted text-[10px]">{{ idx + 1 }}. {{ step.replaceAll('_', ' ') }}</span>
            </div>
          </div>
          <UCard>
            <h3 class="mb-2 font-semibold">Channel Routing &amp; Mobile Sync Binding</h3>
            <p class="text-sm">
              <strong>Channel:</strong> <code>{{ selected.channelHandle }}</code>
              (<UBadge size="xs" variant="subtle">{{ selected.channelScope }}</UBadge>)
            </p>
            <p class="text-muted mt-1 text-xs">
              {{
                selected.channelScope === 'ASSET'
                  ? `Linked to system asset ${selected.assetId}. Opens a Job Card thread inside ${selected.channelHandle} with internal KES rates hidden from QR-scoped site operators.`
                  : `Asset-less Job Card. Dedicated standalone channel ${selected.channelHandle} created automatically for assigned technicians (${selected.assignedTechnicians.map(techName).join(', ')}) and admins.`
              }}
            </p>
          </UCard>
        </div>
      </UCard>
      <UCard v-else class="flex flex-col items-center justify-center py-16 text-center">
        <p class="text-lg font-semibold">
          {{ loadingLiveData ? 'Loading live Job Cards…' : 'No Job Card Selected' }}
        </p>
        <p class="mt-1 max-w-md text-sm text-muted">
          {{
            loadingLiveData
              ? 'Connecting to Purveyor backend for live Job Cards, technicians, and commissioned assets.'
              : 'All Job Cards on this screen come directly from the live backend. Dispatch a Job Card to assign it to your active technicians.'
          }}
        </p>
        <UButton
          v-if="!loadingLiveData"
          class="mt-4"
          icon="i-lucide-plus"
          color="primary"
          @click="showDispatchModal = true"
        >
          Dispatch Job Card
        </UButton>
      </UCard>
    </div>

    <!-- Dispatch New Job Card Modal -->
    <UModal v-model:open="showDispatchModal" :ui="{ content: 'sm:max-w-3xl' }">
      <template #content>
        <UCard>
          <template #header>
            <div class="flex items-center justify-between">
              <h2 class="text-lg font-semibold">Dispatch New Job Card</h2>
              <UBadge :color="dispatchChannelPreview.channelScope === 'ASSET' ? 'primary' : 'warning'" variant="subtle">
                {{ dispatchChannelPreview.channelHandle }}
              </UBadge>
            </div>
          </template>
          <div class="max-h-[72vh] overflow-y-auto pr-1 space-y-4">
            <!-- Asset-linked vs Standalone Toggle -->
            <div class="rounded-lg border border-default p-3">
              <div class="flex items-center justify-between">
                <div>
                  <p class="font-semibold text-sm">Link to Commissioned System Asset?</p>
                  <p class="text-muted text-xs">{{ dispatchChannelPreview.description }}</p>
                </div>
                <USwitch v-model="dispatchForm.linkToAsset" :disabled="liveAssets.length === 0" />
              </div>
              <div v-if="dispatchForm.linkToAsset && liveAssets.length > 0" class="mt-3 space-y-3">
                <USelect
                  :model-value="dispatchForm.assetId"
                  :items="liveAssets.map(a => ({ label: `${a.assetId} — ${a.assetName}${a.clientName ? ` (${a.clientName})` : ''}`, value: a.assetId }))"
                  @update:model-value="onSelectDispatchAsset($event as string)"
                />

                <!-- Open Filter & System Alerts -> Selectable Billable Work Done Items -->
                <div
                  v-if="dispatchForm.assetId"
                  class="rounded-md border p-2.5 space-y-2"
                  :class="dispatchAssetPrompts.length > 0 ? 'border-warning/40 bg-warning/5' : 'border-default bg-elevated/40'"
                >
                  <div class="flex flex-wrap items-center justify-between gap-2">
                    <div class="flex items-center gap-1.5">
                      <UIcon
                        :name="dispatchAssetPrompts.length > 0 ? 'i-lucide-triangle-alert' : 'i-lucide-shield-check'"
                        class="size-4"
                        :class="dispatchAssetPrompts.length > 0 ? 'text-warning' : 'text-success'"
                      />
                      <p class="text-xs font-semibold">
                        Open Filter Alerts for {{ dispatchForm.assetId }} ({{ dispatchAssetPrompts.length }})
                      </p>
                    </div>
                    <div v-if="dispatchSelectedAlertList.length > 0" class="flex items-center gap-2 text-[11px]">
                      <UBadge size="xs" color="warning" variant="subtle">
                        {{ dispatchSelectedAlertList.length }} bundled
                      </UBadge>
                      <span class="font-semibold text-primary">
                        {{ formatKes(dispatchSelectedAlertsBillableKes) }} billable
                      </span>
                    </div>
                  </div>

                  <p v-if="dispatchPromptsLoading" class="text-[11px] text-muted">
                    Checking open filter &amp; auto-head alerts for {{ dispatchForm.assetId }}...
                  </p>
                  <p v-else-if="dispatchAssetPrompts.length === 0" class="text-[11px] text-muted">
                    No open or acknowledged filter alerts pending on {{ dispatchForm.assetId }}.
                  </p>
                  <div v-else class="space-y-2">
                    <p class="text-[11px] text-muted">
                      Select alerts to bundle as KES-priced billable Work Done items. Each item auto-clears its alert and updates the filter unit once the technician submits completion photo proof.
                    </p>
                    <div
                      v-for="entry in dispatchAlertEntries"
                      :key="entry.prompt.prompt_id"
                      class="rounded-md border p-2.5 space-y-2 transition-colors"
                      :class="entry.draft.selected
                        ? 'border-primary bg-default shadow-xs'
                        : 'border-default/70 bg-default/60'"
                    >
                      <div class="flex items-start justify-between gap-2">
                        <div class="min-w-0 flex-1 space-y-0.5">
                          <div class="flex flex-wrap items-center gap-1.5">
                            <UBadge
                              size="xs"
                              variant="subtle"
                              :color="entry.prompt.severity === 'CRITICAL' ? 'error' : entry.prompt.severity === 'WARNING' ? 'warning' : 'info'"
                            >
                              {{ entry.prompt.severity }}
                            </UBadge>
                            <UBadge size="xs" variant="outline" color="neutral">
                              {{ formatPromptReasonLabel(entry.prompt.prompt_reason) }}
                            </UBadge>
                            <span class="text-xs font-semibold truncate">{{ entry.prompt.unit_name || entry.prompt.filter_unit_id }}</span>
                          </div>
                          <p class="text-[11px] text-muted line-clamp-2">{{ entry.prompt.summary }}</p>
                        </div>
                        <UButton
                          size="xs"
                          :color="entry.draft.selected ? 'primary' : 'neutral'"
                          :variant="entry.draft.selected ? 'solid' : 'soft'"
                          @click="toggleDispatchAlertItem(entry.prompt)"
                        >
                          {{ entry.draft.selected ? '✓ Bundled' : '+ Add Billable' }}
                        </UButton>
                      </div>

                      <div
                        v-if="entry.draft.selected"
                        class="grid gap-2 pt-2 border-t border-default/60 sm:grid-cols-12"
                      >
                        <UFormField label="Billable Work Done Title" class="sm:col-span-6">
                          <UInput
                            v-model="entry.draft.title"
                            size="xs"
                            placeholder="Work Done description"
                          />
                        </UFormField>
                        <UFormField label="Rate (KES)" class="sm:col-span-3">
                          <UInput
                            v-model.number="entry.draft.unitRateKes"
                            type="number"
                            min="0"
                            size="xs"
                          />
                        </UFormField>
                        <UFormField label="Coverage" class="sm:col-span-3">
                          <USelect
                            v-model="entry.draft.coverageReason"
                            :items="coverageOptions"
                            size="xs"
                          />
                        </UFormField>
                        <div class="sm:col-span-12 flex flex-wrap items-center gap-1.5 text-[11px] text-muted">
                          <UBadge size="xs" variant="subtle" color="success">
                            Auto-clears alert on tech photo proof
                          </UBadge>
                          <UBadge
                            v-if="entry.draft.requiresReplacementPart && entry.draft.replacementPartItemCode"
                            size="xs"
                            variant="subtle"
                            color="info"
                          >
                            BOM Part: {{ entry.draft.replacementPartItemCode }}
                          </UBadge>
                          <span>Code: {{ entry.draft.serviceItemCode }}</span>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>

                <div
                  v-if="dispatchSelectedAsset && dispatchSelectedAsset.components.length > 0"
                  class="rounded-md border border-success/30 bg-success/5 p-2.5 space-y-2"
                >
                  <div class="flex items-center justify-between">
                    <p class="text-xs font-semibold text-success">
                      Pre-Stage Assigned Asset BOM Consumables ({{ dispatchSelectedAsset.components.length }})
                    </p>
                    <span class="text-[11px] text-muted">{{ dispatchSelectedBomCodes.length }} selected</span>
                  </div>
                  <p class="text-[11px] text-muted">
                    Only consumables/components registered on {{ dispatchSelectedAsset.assetId }} are selectable at dispatch.
                  </p>
                  <div class="flex flex-wrap gap-1.5">
                    <UButton
                      v-for="comp in dispatchSelectedAsset.components"
                      :key="comp.erpnextItemCode"
                      size="xs"
                      :variant="dispatchSelectedBomCodes.includes(comp.erpnextItemCode) ? 'solid' : 'soft'"
                      :color="dispatchSelectedBomCodes.includes(comp.erpnextItemCode) ? 'success' : 'neutral'"
                      @click="toggleDispatchBomItem(comp.erpnextItemCode)"
                    >
                      {{ dispatchSelectedBomCodes.includes(comp.erpnextItemCode) ? '✓ ' : '+ ' }}{{ comp.itemName }} ({{ comp.qty }} {{ comp.uom }})
                    </UButton>
                  </div>
                </div>
              </div>
              <p v-else-if="liveAssets.length === 0" class="mt-2 text-xs text-muted">
                No commissioned assets found on backend yet. Create one in <NuxtLink to="/asset-builder" class="underline text-primary">/asset-builder</NuxtLink> or dispatch as a standalone Job Card.
              </p>
            </div>

            <div class="grid gap-3 md:grid-cols-2">
              <UFormField label="Job Card No">
                <UInput v-model="dispatchForm.jobCardNo" />
              </UFormField>
              <UFormField label="Assign Technician (from /users)">
                <USelect
                  v-if="activeTechnicians.length > 0"
                  v-model="dispatchForm.assignedTechnician"
                  :items="activeTechnicians.map(t => ({ label: t.name, value: t.id }))"
                />
                <p v-else class="text-xs text-error">
                  No active users in <NuxtLink to="/users" class="underline">/users</NuxtLink>. Add a technician first.
                </p>
              </UFormField>
              <UFormField label="Client Name">
                <UInput v-model="dispatchForm.clientName" />
              </UFormField>
              <UFormField label="Site Location">
                <UInput v-model="dispatchForm.siteLocation" />
              </UFormField>
              <UFormField label="Job Type">
                <USelect
                  v-model="dispatchForm.jobType"
                  :items="['Quarterly Preventive Service', 'Complains/Faults', 'Installation/Commissioning', 'Other']"
                />
              </UFormField>
              <UFormField label="Urgency">
                <USelect v-model="dispatchForm.urgency" :items="['Low', 'Normal', 'High', 'Critical']" />
              </UFormField>
              <UFormField label="Scheduled Date & Time">
                <UInput v-model="dispatchForm.scheduledAt" type="datetime-local" />
              </UFormField>
              <UFormField label="Transport Min (KES)">
                <UInput v-model.number="dispatchForm.transportMin" type="number" min="0" />
              </UFormField>
              <UFormField label="Transport Max (KES)">
                <UInput v-model.number="dispatchForm.transportMax" type="number" min="0" />
              </UFormField>
              <UFormField label="Billed Transport (KES)">
                <UInput v-model.number="dispatchForm.transportBilled" type="number" min="0" />
              </UFormField>
              <UFormField label="On-Site Labor Rate (KES/hr)">
                <UInput v-model.number="dispatchForm.hourlyRate" type="number" min="0" />
              </UFormField>
            </div>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showDispatchModal = false">Cancel</UButton>
              <UButton
                color="primary"
                icon="i-lucide-send"
                :loading="dispatchBusy"
                :disabled="!dispatchForm.clientName || !dispatchForm.siteLocation"
                @click="submitDispatchJobCard"
              >
                Dispatch &amp; Sync Live
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Client Job Card Quote PDF Modal -->
    <UModal v-model:open="showQuoteModal" :ui="{ content: 'sm:max-w-4xl' }">
      <template #content>
        <UCard class="max-h-[90vh] overflow-y-auto">
          <template #header>
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h2 class="text-lg font-semibold">Client Job Card Quote (PDF)</h2>
                <p class="text-xs text-muted">
                  Defaults: On-Site Labor {{ formatKes(DEFAULT_QUOTE_LABOR_RATE_KES) }}/hr · Billed Transport {{ formatKes(DEFAULT_QUOTE_TRANSPORT_KES) }} · Replacement Components (KES)
                </p>
              </div>
              <UButton size="xs" variant="soft" color="neutral" icon="i-lucide-rotate-ccw" @click="resetQuoteDefaults">
                Reset Default Rates
              </UButton>
            </div>
          </template>

          <div class="space-y-5">
            <UAlert
              v-if="quoteError"
              color="error"
              variant="soft"
              icon="i-lucide-alert-triangle"
              :title="quoteError"
              close
              @update:open="quoteError = null"
            />

            <UAlert
              v-if="quotePersistedNotice"
              color="success"
              variant="soft"
              icon="i-lucide-bookmark-check"
              :title="`Saved ${quotePersistedNotice.quoteNumber} (${quotePersistedNotice.printingMode}) to Follow-Up Center`"
              :description="`Expiry tracking set for ${quotePersistedNotice.validUntil}. Track client follow-up calls, LPO capture, or re-download PDF anytime.`"
            >
              <template #actions>
                <UButton
                  size="xs"
                  color="success"
                  variant="solid"
                  icon="i-lucide-bell-ring"
                  to="/campaigns?tab=quotes"
                  @click="showQuoteModal = false"
                >
                  Open Follow-Up Center
                </UButton>
              </template>
            </UAlert>

            <!-- Printing Mode Selector -->
            <div class="space-y-2 rounded-lg border border-default p-3.5">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <p class="text-xs font-semibold uppercase tracking-wide text-muted">Printing Mode</p>
                <UBadge
                  :color="quoteForm.printingMode === 'PRICE_SENSITIVE_CLIENTS' ? 'primary' : 'neutral'"
                  variant="soft"
                  size="xs"
                >
                  {{ quoteForm.printingMode === 'PRICE_SENSITIVE_CLIENTS' ? 'Bundled Lump-Sum Layout' : 'Line-by-Line Itemized Layout' }}
                </UBadge>
              </div>
              <div class="grid gap-2.5 sm:grid-cols-2">
                <button
                  type="button"
                  class="flex flex-col items-start gap-1 rounded-lg border p-3 text-left transition"
                  :class="quoteForm.printingMode === 'PRICE_SENSITIVE_CLIENTS'
                    ? 'border-primary bg-primary/8 ring-1 ring-primary'
                    : 'border-default hover:border-primary/40'"
                  @click="quoteForm.printingMode = 'PRICE_SENSITIVE_CLIENTS'"
                >
                  <div class="flex w-full items-center justify-between">
                    <span class="text-sm font-semibold">Price-Sensitive Clients</span>
                    <UIcon
                      v-if="quoteForm.printingMode === 'PRICE_SENSITIVE_CLIENTS'"
                      name="i-lucide-check-circle-2"
                      class="h-4 w-4 text-primary"
                    />
                  </div>
                  <p class="text-[11px] text-muted">
                    3-column bundled table (Job Type · Description · Lump-Sum Amount). Hides unit rates &amp; line prices, shows Subtotal, Tax, Discount, Total, LPO &amp; Bank/M-PESA details.
                  </p>
                </button>
                <button
                  type="button"
                  class="flex flex-col items-start gap-1 rounded-lg border p-3 text-left transition"
                  :class="quoteForm.printingMode === 'ITEMIZED'
                    ? 'border-primary bg-primary/8 ring-1 ring-primary'
                    : 'border-default hover:border-primary/40'"
                  @click="quoteForm.printingMode = 'ITEMIZED'"
                >
                  <div class="flex w-full items-center justify-between">
                    <span class="text-sm font-semibold">Standard Itemized</span>
                    <UIcon
                      v-if="quoteForm.printingMode === 'ITEMIZED'"
                      name="i-lucide-check-circle-2"
                      class="h-4 w-4 text-primary"
                    />
                  </div>
                  <p class="text-[11px] text-muted">
                    Full 5-column breakdown (Category · Description · Qty/Hrs · Unit Rate · Line Total) with Discount, VAT, LPO &amp; Bank/M-PESA payment block.
                  </p>
                </button>
              </div>
            </div>

            <!-- 1. Customer & Asset Identity -->
            <div class="space-y-3 rounded-lg border border-default p-3.5">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <p class="text-xs font-semibold uppercase tracking-wide text-muted">1. Customer &amp; Asset Details (shown on PDF)</p>
                <div v-if="liveAssets.length > 0" class="w-full sm:w-72">
                  <USelect
                    :model-value="quoteForm.assetId"
                    :items="liveAssets.map(a => ({ label: `${a.assetName} (${a.clientName || a.assetId})`, value: a.assetId }))"
                    placeholder="Load from Commissioned Asset..."
                    size="xs"
                    @update:model-value="onSelectQuoteAsset($event as string)"
                  />
                </div>
              </div>

              <div class="grid gap-3 md:grid-cols-2">
                <UFormField label="Customer Name" required>
                  <UInput v-model="quoteForm.customerName" placeholder="e.g. Highlands Dairy Ltd" />
                </UFormField>
                <UFormField label="Asset Name" required>
                  <UInput v-model="quoteForm.assetName" placeholder="e.g. Industrial RO Plant 2000 LPH" />
                </UFormField>
                <UFormField label="Site / Location">
                  <UInput v-model="quoteForm.siteLocation" placeholder="e.g. Limuru Bottling Plant" />
                </UFormField>
                <UFormField label="Service / Job Type">
                  <UInput v-model="quoteForm.jobType" placeholder="Preventive Service & Component Replacement" />
                </UFormField>
                <UFormField label="Quote Reference No">
                  <UInput v-model="quoteForm.quoteNumber" placeholder="QT-JC-20261212" />
                </UFormField>
                <UFormField label="Linked Job Card No (optional)">
                  <UInput v-model="quoteForm.jobCardNo" placeholder="JC-2026-0412" />
                </UFormField>
              </div>
            </div>

            <!-- 2. On-Site Labor & Billed Transport Defaults -->
            <div class="grid gap-4 md:grid-cols-2">
              <div class="space-y-3 rounded-lg border border-default p-3.5">
                <div class="flex items-center justify-between">
                  <p class="text-xs font-semibold uppercase tracking-wide text-muted">2. On-Site Labor Rate (KES/hr)</p>
                  <span class="text-sm font-bold text-primary">{{ formatKes(quoteTotals.laborTotal) }}</span>
                </div>
                <div class="grid grid-cols-2 gap-2.5">
                  <UFormField label="Labor Rate (KES/hr)">
                    <UInput v-model.number="quoteForm.onSiteLaborRateKes" type="number" min="0" />
                  </UFormField>
                  <UFormField label="Est. Hours">
                    <UInput v-model.number="quoteForm.estimatedLaborHours" type="number" min="0" step="0.5" />
                  </UFormField>
                  <UFormField label="Technicians">
                    <UInput v-model.number="quoteForm.technicianCount" type="number" min="1" step="1" />
                  </UFormField>
                  <UFormField label="Multiplier">
                    <UInput v-model.number="quoteForm.technicianMultiplier" type="number" min="0.5" step="0.25" />
                  </UFormField>
                </div>
              </div>

              <div class="space-y-3 rounded-lg border border-default p-3.5">
                <div class="flex items-center justify-between">
                  <p class="text-xs font-semibold uppercase tracking-wide text-muted">3. Billed Transport (KES)</p>
                  <span class="text-sm font-bold text-primary">{{ formatKes(quoteTotals.transportTotal) }}</span>
                </div>
                <div class="grid gap-2.5">
                  <UFormField label="Billed Transport Amount (KES)">
                    <UInput v-model.number="quoteForm.billedTransportKes" type="number" min="0" />
                  </UFormField>
                  <UFormField label="Zone / Route Description">
                    <UInput v-model="quoteForm.transportZoneRef" placeholder="Standard Service Zone" />
                  </UFormField>
                </div>
                <div class="flex flex-wrap gap-1">
                  <UButton
                    v-for="z in KENYA_TRANSPORT_ZONES"
                    :key="z.label"
                    size="xs"
                    variant="soft"
                    @click="applyQuoteTransportZone(z.label)"
                  >
                    {{ z.label.split('(')[0].trim() }} ({{ formatKes(z.defaultBilled) }})
                  </UButton>
                </div>
              </div>
            </div>

            <!-- 3. Replacement Components -->
            <div class="space-y-3 rounded-lg border border-default p-3.5">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <p class="text-xs font-semibold uppercase tracking-wide text-muted">4. Replacement Components (KES)</p>
                  <p class="text-xs text-muted">Add components from the Asset BOM, ERPNext parts catalog, or custom items.</p>
                </div>
                <span class="text-sm font-bold text-primary">{{ formatKes(quoteTotals.componentsTotal) }}</span>
              </div>

              <!-- Quick-add Asset BOM / Filter Components -->
              <div v-if="selectedQuoteAsset && selectedQuoteAsset.components.length > 0" class="space-y-1.5 rounded bg-elevated/60 p-2.5">
                <p class="text-[11px] font-semibold text-muted">
                  Asset Components for {{ selectedQuoteAsset.assetName }} (click to add):
                </p>
                <div class="flex flex-wrap gap-1.5">
                  <UButton
                    v-for="(ac, idx) in selectedQuoteAsset.components"
                    :key="`${ac.erpnextItemCode}-${idx}`"
                    size="xs"
                    variant="outline"
                    icon="i-lucide-plus"
                    @click="addQuoteComponentFromAsset(ac)"
                  >
                    {{ ac.itemName }} ({{ formatKes(ac.valuationRate) }})
                  </UButton>
                </div>
              </div>

              <!-- ERPNext Catalog Picker + Custom Row -->
              <div class="flex flex-wrap items-center gap-2">
                <USelect
                  v-model="quoteSelectedCatalogCode"
                  :items="ERPNEXT_CONSUMABLE_CATALOG.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (${formatKes(c.erpUnitPrice)})`, value: c.erpnextItemCode }))"
                  size="sm"
                  class="min-w-64 flex-1"
                />
                <UButton size="sm" variant="soft" icon="i-lucide-plus" @click="addQuoteComponentFromCatalog">
                  Add Catalog Part
                </UButton>
                <UButton size="sm" variant="outline" color="neutral" icon="i-lucide-wrench" @click="addCustomQuoteComponent">
                  Custom Part
                </UButton>
              </div>

              <div v-if="quoteForm.replacementComponents.length === 0" class="rounded border border-dashed border-default p-4 text-center text-xs text-muted">
                No replacement components added yet. Pick a part above or leave empty for labor &amp; transport only.
              </div>
              <div v-else class="space-y-2">
                <div
                  v-for="comp in quoteForm.replacementComponents"
                  :key="comp.id"
                  class="grid items-end gap-2 rounded-lg border border-default p-2.5 md:grid-cols-12"
                >
                  <div class="md:col-span-2">
                    <UFormField label="Part Code">
                      <UInput v-model="comp.itemCode" size="xs" placeholder="PART-..." />
                    </UFormField>
                  </div>
                  <div class="md:col-span-4">
                    <UFormField label="Replacement Component">
                      <UInput v-model="comp.itemName" size="xs" placeholder="Component name" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Qty">
                      <UInput v-model.number="comp.qty" type="number" min="1" step="1" size="xs" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Unit Price (KES)">
                      <UInput v-model.number="comp.unitPriceKes" type="number" min="0" size="xs" />
                    </UFormField>
                  </div>
                  <div class="flex items-center justify-between md:col-span-2">
                    <div>
                      <p class="text-[10px] text-muted">Line Total</p>
                      <p class="text-xs font-bold">{{ formatKes((Number(comp.qty) || 0) * (Number(comp.unitPriceKes) || 0)) }}</p>
                    </div>
                    <UButton
                      icon="i-lucide-trash-2"
                      color="error"
                      variant="ghost"
                      size="xs"
                      @click="removeQuoteComponent(comp.id)"
                    />
                  </div>
                </div>
              </div>
            </div>

            <!-- Optional Work Items from Job Card -->
            <div v-if="quoteForm.workItems.length > 0" class="space-y-2 rounded-lg border border-default p-3.5">
              <div class="flex items-center justify-between">
                <p class="text-xs font-semibold uppercase tracking-wide text-muted">Included Service / Work Items</p>
                <span class="text-sm font-bold text-primary">{{ formatKes(quoteTotals.workItemsTotal) }}</span>
              </div>
              <div v-for="w in quoteForm.workItems" :key="w.id" class="flex items-center justify-between gap-2 text-xs">
                <span class="flex-1 font-medium">{{ w.description }} ({{ w.qty }} × {{ formatKes(w.unitRateKes) }})</span>
                <span class="font-semibold">{{ formatKes(w.qty * w.unitRateKes) }}</span>
                <UButton icon="i-lucide-x" color="error" variant="ghost" size="xs" @click="removeQuoteWorkItem(w.id)" />
              </div>
            </div>

            <!-- Notes, Validity, Discount, LPO & Payment Details -->
            <div class="space-y-3 rounded-lg border border-default p-3.5">
              <p class="text-xs font-semibold uppercase tracking-wide text-muted">5. Validity, Discount, LPO &amp; Payment Block</p>
              <div class="grid gap-3 md:grid-cols-4">
                <UFormField label="Quote Validity (Days)">
                  <UInput v-model.number="quoteForm.validDays" type="number" min="1" max="365" size="sm" />
                </UFormField>
                <UFormField label="Discount (KES)">
                  <UInput v-model.number="quoteForm.discountKes" type="number" min="0" step="100" size="sm" placeholder="0" />
                </UFormField>
                <UFormField label="Client LPO Number (optional)">
                  <UInput v-model="quoteForm.lpoNumber" size="sm" placeholder="e.g. LPO-2026-0412" />
                </UFormField>
                <div class="flex items-end pb-1">
                  <UCheckbox v-model="quoteForm.showPaymentDetails" label="Include Bank & Lipa na M-PESA" />
                </div>
              </div>
              <UFormField label="Notes for Client">
                <UInput v-model="quoteForm.notes" placeholder="e.g. Includes post-replacement pressure & TDS verification" size="sm" />
              </UFormField>
              <div v-if="quoteForm.showPaymentDetails" class="rounded-md bg-elevated/60 p-2.5 text-[11px] text-muted">
                <span class="font-semibold text-default">Payment Block on PDF:</span>
                {{ quoteForm.bankAccountName }} · A/C {{ quoteForm.bankAccountNumber }} · {{ quoteForm.bankName }} ({{ quoteForm.bankBranch }}) ·
                <span class="font-semibold text-emerald-700 dark:text-emerald-400">LIPA NA M-PESA</span> {{ quoteForm.mpesaPaybillLabel }} {{ quoteForm.mpesaPaybillNumber }} · A/C {{ quoteForm.mpesaAccountNumber }}
              </div>
            </div>

            <!-- Live Quote Total Banner -->
            <div class="flex flex-col justify-between gap-3 rounded-xl border border-primary/30 bg-primary/5 p-4 sm:flex-row sm:items-center">
              <div class="space-y-1 text-xs">
                <p class="text-sm font-bold">
                  Quote for {{ quoteForm.customerName || 'Client' }} · {{ quoteForm.assetName || 'Asset' }}
                </p>
                <p class="text-muted">
                  Subtotal {{ formatKes(quoteTotals.subtotal) }}
                  <template v-if="quoteTotals.discountKes > 0"> − Discount {{ formatKes(quoteTotals.discountKes) }}</template>
                  <template v-if="quoteForm.includeVat"> + Tax (16% VAT) {{ formatKes(quoteTotals.vatAmount) }}</template>
                  · Persists to Follow-Up Center ({{ quoteForm.validDays }}d expiry)
                </p>
                <UCheckbox v-model="quoteForm.includeVat" label="Include 16% VAT (Tax) on PDF" />
              </div>
              <div class="text-left sm:text-right">
                <p class="text-xs uppercase text-muted">Total Quote (KES)</p>
                <p class="text-2xl font-bold text-primary">{{ formatKes(quoteTotals.grandTotal) }}</p>
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex flex-wrap justify-end gap-2">
              <UButton variant="ghost" @click="showQuoteModal = false">Close</UButton>
              <UButton
                variant="outline"
                color="primary"
                icon="i-lucide-eye"
                :loading="quoteBusy"
                :disabled="!quoteForm.customerName.trim() || !quoteForm.assetName.trim()"
                @click="generateQuotePdf('preview')"
              >
                Preview PDF
              </UButton>
              <UButton
                color="primary"
                icon="i-lucide-file-down"
                :loading="quoteBusy"
                :disabled="!quoteForm.customerName.trim() || !quoteForm.assetName.trim()"
                @click="generateQuotePdf('download')"
              >
                Download Quote PDF
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Technician & Site Delivery Note PDF Modal (Zero Pricing Policy) -->
    <UModal v-model:open="showDeliveryNoteModal" :ui="{ content: 'sm:max-w-4xl' }">
      <template #content>
        <UCard class="max-h-[90vh] overflow-y-auto">
          <template #header>
            <div class="flex flex-wrap items-center justify-between gap-2">
              <div>
                <h2 class="text-lg font-semibold">Delivery Note (PDF)</h2>
                <p class="text-xs text-muted">
                  Technician &amp; Site Handover Copy · Internal Purveyor pricing, unit rates &amp; KES totals are strictly hidden.
                </p>
              </div>
              <UBadge color="info" variant="soft" icon="i-lucide-shield-check">
                Zero Pricing Copy
              </UBadge>
            </div>
          </template>

          <div class="space-y-5">
            <UAlert
              color="info"
              variant="soft"
              icon="i-lucide-eye-off"
              title="Purveyor Pricing Policy Enforced"
              description="This Delivery Note omits all KES rates, component costs, and invoice totals so technicians and site staff only see item codes, descriptions, quantities, and handover sign-off fields."
            />

            <UAlert
              v-if="deliveryNoteError"
              color="error"
              variant="soft"
              icon="i-lucide-alert-triangle"
              :title="deliveryNoteError"
              close
              @update:open="deliveryNoteError = null"
            />

            <!-- 1. Client, Asset & Dispatch Metadata -->
            <div class="space-y-3 rounded-lg border border-default p-3.5">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <p class="text-xs font-semibold uppercase tracking-wide text-muted">1. Client, Asset &amp; Dispatch Details</p>
                <div v-if="liveAssets.length > 0" class="w-full sm:w-72">
                  <USelect
                    :model-value="deliveryNoteForm.assetId"
                    :items="liveAssets.map(a => ({ label: `${a.assetName} (${a.clientName || a.assetId})`, value: a.assetId }))"
                    placeholder="Load from Commissioned Asset..."
                    size="xs"
                    @update:model-value="onSelectDeliveryAsset($event as string)"
                  />
                </div>
              </div>

              <div class="grid gap-3 md:grid-cols-2">
                <UFormField label="Customer / Client Name" required>
                  <UInput v-model="deliveryNoteForm.customerName" placeholder="e.g. Highlands Dairy Ltd" />
                </UFormField>
                <UFormField label="Asset Name" required>
                  <UInput v-model="deliveryNoteForm.assetName" placeholder="e.g. Industrial RO Plant 2000 LPH" />
                </UFormField>
                <UFormField label="Delivery Site / Location">
                  <UInput v-model="deliveryNoteForm.siteLocation" placeholder="e.g. Limuru Bottling Plant" />
                </UFormField>
                <UFormField label="Delivery Purpose / Job Type">
                  <UInput v-model="deliveryNoteForm.jobType" placeholder="Equipment & Parts Delivery" />
                </UFormField>
                <UFormField label="Delivery Note No">
                  <UInput v-model="deliveryNoteForm.deliveryNoteNumber" placeholder="DN-JC-20261215" />
                </UFormField>
                <UFormField label="Linked Job Card No (optional)">
                  <UInput v-model="deliveryNoteForm.jobCardNo" placeholder="JC-2026-0412" />
                </UFormField>
                <UFormField label="Delivered By (Technician / Driver)">
                  <UInput v-model="deliveryNoteForm.deliveredBy" placeholder="e.g. Kevin Wasonga" />
                </UFormField>
                <UFormField label="Dispatched By (Store / Operations)">
                  <UInput v-model="deliveryNoteForm.dispatchedBy" placeholder="Purveyor Store / Dispatch" />
                </UFormField>
                <UFormField label="Vehicle Registration (optional)">
                  <UInput v-model="deliveryNoteForm.vehicleReg" placeholder="e.g. KDK 412P" />
                </UFormField>
                <UFormField label="Site Recipient / Attention (optional)">
                  <UInput v-model="deliveryNoteForm.recipientName" placeholder="e.g. Plant Maintenance Supervisor" />
                </UFormField>
              </div>
            </div>

            <!-- 2. Items & Components Dispatched (Quantities Only — No Prices) -->
            <div class="space-y-3 rounded-lg border border-default p-3.5">
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <p class="text-xs font-semibold uppercase tracking-wide text-muted">2. Items &amp; Components to Deliver (No Pricing)</p>
                  <p class="text-xs text-muted">Add parts from the Asset BOM, ERPNext parts catalog, or custom items. Only codes, quantities, and condition notes appear on the PDF.</p>
                </div>
                <UBadge variant="subtle" color="neutral">
                  {{ deliveryNoteTotals.lineCount }} item(s) · {{ deliveryNoteTotals.totalQty }} unit(s)
                </UBadge>
              </div>

              <!-- Quick-add Asset BOM / Filter Components (No prices displayed) -->
              <div v-if="selectedDeliveryAsset && selectedDeliveryAsset.components.length > 0" class="space-y-1.5 rounded bg-elevated/60 p-2.5">
                <p class="text-[11px] font-semibold text-muted">
                  Asset Components for {{ selectedDeliveryAsset.assetName }} (click to add):
                </p>
                <div class="flex flex-wrap gap-1.5">
                  <UButton
                    v-for="(ac, idx) in selectedDeliveryAsset.components"
                    :key="`dn-${ac.erpnextItemCode}-${idx}`"
                    size="xs"
                    variant="outline"
                    icon="i-lucide-plus"
                    @click="addDeliveryItemFromAsset(ac)"
                  >
                    {{ ac.itemName }} ({{ ac.qty }} {{ ac.uom }})
                  </UButton>
                </div>
              </div>

              <!-- ERPNext Catalog Picker (No prices displayed) + Custom Row -->
              <div class="flex flex-wrap items-center gap-2">
                <USelect
                  v-model="deliveryNoteSelectedCatalogCode"
                  :items="ERPNEXT_CONSUMABLE_CATALOG.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (${c.uom})`, value: c.erpnextItemCode }))"
                  size="sm"
                  class="min-w-64 flex-1"
                />
                <UButton size="sm" variant="soft" icon="i-lucide-plus" @click="addDeliveryItemFromCatalog">
                  Add Catalog Part
                </UButton>
                <UButton size="sm" variant="outline" color="neutral" icon="i-lucide-package-plus" @click="addCustomDeliveryItem">
                  Custom Item
                </UButton>
              </div>

              <div v-if="deliveryNoteForm.items.length === 0" class="rounded border border-dashed border-default p-4 text-center text-xs text-muted">
                No items added yet. Pick parts from the Asset BOM or ERPNext catalog above, or add a custom item.
              </div>
              <div v-else class="space-y-2">
                <div
                  v-for="item in deliveryNoteForm.items"
                  :key="item.id"
                  class="grid items-end gap-2 rounded-lg border border-default p-2.5 md:grid-cols-12"
                >
                  <div class="md:col-span-2">
                    <UFormField label="Item Code">
                      <UInput v-model="item.itemCode" size="xs" placeholder="PART-..." />
                    </UFormField>
                  </div>
                  <div class="md:col-span-4">
                    <UFormField label="Item / Component Description">
                      <UInput v-model="item.itemName" size="xs" placeholder="Component name" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-1">
                    <UFormField label="Qty">
                      <UInput v-model.number="item.qty" type="number" min="1" step="1" size="xs" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-1">
                    <UFormField label="UOM">
                      <UInput v-model="item.uom" size="xs" placeholder="Nos" />
                    </UFormField>
                  </div>
                  <div class="md:col-span-2">
                    <UFormField label="Serial / Batch">
                      <UInput v-model="item.serialOrBatch" size="xs" placeholder="Optional S/N" />
                    </UFormField>
                  </div>
                  <div class="flex items-end gap-1 md:col-span-2">
                    <UFormField label="Condition / Note" class="flex-1">
                      <UInput v-model="item.conditionNote" size="xs" placeholder="New / Sealed" />
                    </UFormField>
                    <UButton
                      icon="i-lucide-trash-2"
                      color="error"
                      variant="ghost"
                      size="xs"
                      @click="removeDeliveryItem(item.id)"
                    />
                  </div>
                </div>
              </div>
            </div>

            <!-- 3. Optional Planned Work / Installation Scope (No Pricing) -->
            <div v-if="deliveryNoteForm.workScopeItems.length > 0" class="space-y-2 rounded-lg border border-default p-3.5">
              <div class="flex items-center justify-between">
                <p class="text-xs font-semibold uppercase tracking-wide text-muted">3. Planned Work Scope (Technician Reference — No Pricing)</p>
                <UBadge size="xs" variant="subtle">{{ deliveryNoteTotals.scopeCount }} task(s)</UBadge>
              </div>
              <div v-for="scope in deliveryNoteForm.workScopeItems" :key="scope.id" class="flex items-center justify-between gap-2 text-xs">
                <span class="flex-1 font-medium">{{ scope.description }}</span>
                <span class="text-muted">Qty: {{ scope.qty }} {{ scope.uom }}</span>
                <UButton icon="i-lucide-x" color="error" variant="ghost" size="xs" @click="removeDeliveryScopeItem(scope.id)" />
              </div>
            </div>

            <!-- 4. Handover Notes -->
            <UFormField label="Delivery &amp; Handover Instructions (optional)">
              <UInput
                v-model="deliveryNoteForm.notes"
                placeholder="e.g. Deliver directly to Plant Room B; verify cartridge seal integrity before handover."
                size="sm"
              />
            </UFormField>

            <!-- Summary Banner (Zero Pricing) -->
            <div class="flex flex-col justify-between gap-3 rounded-xl border border-default bg-elevated/60 p-4 sm:flex-row sm:items-center">
              <div class="space-y-1 text-xs">
                <p class="text-sm font-bold">
                  Delivery Note for {{ deliveryNoteForm.customerName || 'Client' }} · {{ deliveryNoteForm.assetName || 'Asset' }}
                </p>
                <p class="text-muted">
                  Delivered By: {{ deliveryNoteForm.deliveredBy || 'Assigned Field Technician' }}
                  <template v-if="deliveryNoteForm.vehicleReg"> · Vehicle {{ deliveryNoteForm.vehicleReg }}</template>
                  · Includes Purveyor &amp; Client dual sign-off blocks · <strong>No Pricing Shown</strong>
                </p>
              </div>
              <div class="text-left sm:text-right">
                <p class="text-xs uppercase text-muted">Items Dispatched</p>
                <p class="text-2xl font-bold">{{ deliveryNoteTotals.lineCount }} line(s) / {{ deliveryNoteTotals.totalQty }} unit(s)</p>
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex flex-wrap justify-end gap-2">
              <UButton variant="ghost" @click="showDeliveryNoteModal = false">Close</UButton>
              <UButton
                variant="outline"
                color="primary"
                icon="i-lucide-eye"
                :loading="deliveryNoteBusy"
                :disabled="!deliveryNoteForm.customerName.trim() || !deliveryNoteForm.assetName.trim()"
                @click="generateDeliveryNotePdf('preview')"
              >
                Preview Delivery Note
              </UButton>
              <UButton
                color="primary"
                icon="i-lucide-truck"
                :loading="deliveryNoteBusy"
                :disabled="!deliveryNoteForm.customerName.trim() || !deliveryNoteForm.assetName.trim()"
                @click="generateDeliveryNotePdf('download')"
              >
                Download Delivery Note PDF
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>
  </section>
</template>
