<script setup lang="ts">
import {
  AVAILABLE_TECHNICIANS,
  COMMISSIONED_ASSETS_CATALOG,
  ERPNEXT_CONSUMABLE_CATALOG,
  KENYA_TRANSPORT_ZONES,
  computeJobCardDispatchBilling,
  defaultPostChecklist,
  defaultPreChecklist,
  formatKes,
  resolveJobChannelPreview,
  validateConsumableLine,
  validateTransportRule,
  type ChecklistItemRule,
  type ConsumableBillingLine,
  type CoverageReason,
  type JobCardDispatchModel,
  type JobCardWorkflowStatus,
  type RealtimeEventEntry,
  type WorkDoneBillingLine,
} from '~/utils/jobCardDispatch'

const statusSteps: JobCardWorkflowStatus[] = [
  'Assigned',
  'Accepted',
  'En_Route',
  'Arrived',
  'Pre_Checklist',
  'In_Progress',
  'Post_Checklist',
  'Sign_Off',
  'Completed',
]

const coverageOptions: CoverageReason[] = ['Billable', 'Warranty', 'AMC', 'Goodwill']

const jobs = ref<JobCardDispatchModel[]>([
  {
    id: 'jc-ro-101',
    jobCardNo: 'JC-2026-0412',
    assetId: 'RO-PLANT-01',
    assetName: 'Industrial RO Plant 2000 LPH',
    channelId: 'asset-RO-PLANT-01',
    channelHandle: '#asset-RO-PLANT-01',
    channelScope: 'ASSET',
    clientName: 'Highlands Dairy Ltd',
    erpnextCustomerId: 'CUST-HIGHLANDS-DAIRY',
    siteName: 'Limuru Bottling Plant',
    siteLocation: 'Limuru Industrial Park, Gate B',
    systemType: 'RO Plant',
    jobType: 'Quarterly Preventive Service',
    urgency: 'High',
    status: 'Assigned',
    assignedTechnician: 'tech-01',
    assignedTechnicians: ['tech-01', 'tech-02'],
    scheduledLabel: 'Today, 09:30 EAT',
    preChecklist: defaultPreChecklist('RO Plant'),
    postChecklist: defaultPostChecklist('RO Plant'),
    transportRule: {
      transportZoneRef: 'Limuru / Kikuyu / Kiambu Highlands (Zone D)',
      transportMinAmount: 3000,
      transportMaxAmount: 6000,
      transportBilledAmount: 4200,
      distanceKm: 38,
      transportAdminOverride: false,
    },
    timeRule: {
      hourlyLaborRate: 3500,
      technicianCount: 2,
      technicianMultiplier: 1.0,
      activeHours: 2.5,
      breakHours: 0.5,
      includeBreakInBilling: false,
    },
    workDoneItems: [
      {
        id: 'w-1',
        description: 'RO Membrane CIP Flush & Recovery Calibration',
        category: 'Preventive',
        serviceItemCode: 'SVC-RO-CIP',
        qty: 1,
        workItemRate: 8500,
        isBillable: true,
        coverageReason: 'Billable',
      },
      {
        id: 'w-2',
        description: 'Control Panel Relay Inspection',
        category: 'Warranty',
        serviceItemCode: 'SVC-PANEL-CHK',
        qty: 1,
        workItemRate: 3000,
        isBillable: true,
        coverageReason: 'AMC',
      },
    ],
    consumables: [
      {
        id: 'c-1',
        erpnextItemCode: 'PART-PP-5M',
        itemName: '5-Micron PP Sediment Cartridge (20")',
        uom: 'Nos',
        qty: 4,
        erpUnitPrice: 1800,
        dashboardUnitPrice: 2200,
        isBillable: true,
        coverageReason: 'Billable',
      },
      {
        id: 'c-2',
        erpnextItemCode: 'CHEM-ANTISCALE-20L',
        itemName: 'RO Antiscalant Chemical (20L Jerrycan)',
        uom: 'Can',
        qty: 1,
        erpUnitPrice: 14500,
        dashboardUnitPrice: 15500,
        isBillable: true,
        coverageReason: 'Billable',
      },
    ],
    lastSyncedIso: new Date().toISOString(),
  },
  {
    id: 'jc-survey-209',
    jobCardNo: 'JC-2026-0419',
    assetId: null,
    assetName: 'No Asset Linked (Standalone Job)',
    channelId: 'job-JC-2026-0419',
    channelHandle: '#job-JC-2026-0419',
    channelScope: 'JOB_CARD',
    clientName: 'Rift Valley Creameries',
    erpnextCustomerId: 'CUST-RIFT-VALLEY',
    siteName: 'Nakuru Borehole Intake Survey',
    siteLocation: 'Nakuru Industrial Area, Plot 18',
    systemType: 'Site Survey / Custom',
    jobType: 'Installation/Commissioning',
    urgency: 'Normal',
    status: 'In_Progress',
    assignedTechnician: 'tech-03',
    assignedTechnicians: ['tech-03'],
    scheduledLabel: 'Today, 14:00 EAT',
    preChecklist: [
      { id: 'pre-kit', label: 'Portable TDS, pH, Iron & Turbidity test kit packed', category: 'Tools', required: true, checked: true },
      { id: 'pre-ppe2', label: 'Site safety induction & borehole isolation verified', category: 'Safety', required: true, checked: true },
    ],
    postChecklist: [
      { id: 'post-sample', label: 'Raw water laboratory bottle sealed & labeled', category: 'Handover', required: true, checked: false },
      { id: 'post-photo', label: 'Site layout photos uploaded to #job-JC-2026-0419', category: 'Documentation', required: true, checked: false },
    ],
    transportRule: {
      transportZoneRef: 'Nakuru / Naivasha Upcountry Corridor (Zone E)',
      transportMinAmount: 8000,
      transportMaxAmount: 16000,
      transportBilledAmount: 11500,
      distanceKm: 145,
      transportAdminOverride: false,
    },
    timeRule: {
      hourlyLaborRate: 3200,
      technicianCount: 1,
      technicianMultiplier: 1.0,
      activeHours: 3.0,
      breakHours: 0.5,
      includeBreakInBilling: false,
    },
    workDoneItems: [
      {
        id: 'w-3',
        description: 'Raw Water Source Audit & Sizing Report',
        category: 'Survey',
        serviceItemCode: 'SVC-SURVEY',
        qty: 1,
        workItemRate: 12000,
        isBillable: true,
        coverageReason: 'Billable',
      },
    ],
    consumables: [],
    lastSyncedIso: new Date().toISOString(),
  },
])

const selectedId = ref<string>(jobs.value[0]?.id ?? '')
const search = ref('')
const scopeFilter = ref<'ALL' | 'ASSET' | 'JOB_CARD'>('ALL')
const activeEditorTab = ref<'overview' | 'checklists' | 'billing'>('billing')
const showDispatchModal = ref(false)
const dispatchBusy = ref(false)
const syncNotice = ref<string | null>(null)
const syncError = ref<string | null>(null)
const realtimeStatus = ref<'connected' | 'polling'>('connected')

let eventSeqCounter = 2
const realtimeEvents = ref<RealtimeEventEntry[]>([
  {
    eventSeq: 1,
    eventType: 'JOB_CARD_CREATED',
    jobCardNo: 'JC-2026-0412',
    channelHandle: '#asset-RO-PLANT-01',
    summary: 'Dispatched JC-2026-0412 linked to #asset-RO-PLANT-01 (2 technicians)',
    timestampIso: new Date().toISOString(),
  },
  {
    eventSeq: 2,
    eventType: 'JOB_CARD_CREATED',
    jobCardNo: 'JC-2026-0419',
    channelHandle: '#job-JC-2026-0419',
    summary: 'Auto-created standalone channel #job-JC-2026-0419 for asset-less survey job',
    timestampIso: new Date().toISOString(),
  },
])

function recordRealtimeEvent(
  eventType: RealtimeEventEntry['eventType'],
  job: JobCardDispatchModel,
  summary: string,
) {
  eventSeqCounter += 1
  const nowIso = new Date().toISOString()
  job.lastSyncedIso = nowIso
  realtimeEvents.value.unshift({
    eventSeq: eventSeqCounter,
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

function pushChecklistUpdate() {
  if (!selected.value) return
  syncError.value = null
  recordRealtimeEvent(
    'CHECKLIST_UPDATED',
    selected.value,
    `Pushed ${selected.value.preChecklist.length} pre-site & ${selected.value.postChecklist.length} post-site items to mobile Room cache`,
  )
  syncNotice.value = `CHECKLIST_UPDATED broadcast to ${selected.value.assignedTechnicians.join(', ')} (${selected.value.channelHandle}).`
}

// Billing editors
const selectedConsumableCode = ref(ERPNEXT_CONSUMABLE_CATALOG[0]?.erpnextItemCode ?? 'PART-PP-5M')

function addConsumableFromErp() {
  if (!selected.value) return
  const item = ERPNEXT_CONSUMABLE_CATALOG.find(c => c.erpnextItemCode === selectedConsumableCode.value)
  if (!item) return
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
  })
}

function removeConsumable(id: string) {
  if (!selected.value) return
  selected.value.consumables = selected.value.consumables.filter(c => c.id !== id)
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
  })
}

function removeWorkDoneRow(id: string) {
  if (!selected.value) return
  selected.value.workDoneItems = selected.value.workDoneItems.filter(w => w.id !== id)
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

function pushBillingRulesUpdate() {
  if (!selected.value || !selectedBillingSummary.value) return
  if (!selectedBillingSummary.value.isValid) {
    syncError.value = selectedBillingSummary.value.validationErrors.join(' ')
    syncNotice.value = null
    return
  }
  syncError.value = null
  recordRealtimeEvent(
    'BILLING_RULES_UPDATED',
    selected.value,
    `Synced KES billing rules (${formatKes(selectedBillingSummary.value.grandTotal)} total; +${formatKes(selectedBillingSummary.value.consumablesUpwardAdjustmentTotal)} consumable adjustment)`,
  )
  syncNotice.value = `BILLING_RULES_UPDATED pushed live to ${selected.value.assignedTechnicians.join(', ')} (${formatKes(selectedBillingSummary.value.grandTotal)}).`
}

function toggleTechnicianAssignment(techId: string) {
  if (!selected.value) return
  const list = selected.value.assignedTechnicians
  if (list.includes(techId)) {
    if (list.length <= 1) return
    selected.value.assignedTechnicians = list.filter(t => t !== techId)
  } else {
    selected.value.assignedTechnicians = [...list, techId]
  }
  selected.value.assignedTechnician = selected.value.assignedTechnicians[0] || techId
  selected.value.timeRule.technicianCount = selected.value.assignedTechnicians.length
  recordRealtimeEvent(
    'JOB_CARD_ASSIGNED',
    selected.value,
    `Updated assignment on ${selected.value.channelHandle} → ${selected.value.assignedTechnicians.join(', ')}`,
  )
  syncNotice.value = `JOB_CARD_ASSIGNED pushed to ${selected.value.assignedTechnicians.join(', ')}.`
}

// New Job Card Dispatch Modal
const dispatchForm = reactive({
  linkToAsset: true,
  assetId: COMMISSIONED_ASSETS_CATALOG[0]?.assetId ?? 'RO-PLANT-01',
  jobCardNo: `JC-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}-104`,
  clientName: 'Highlands Dairy Ltd',
  erpnextCustomerId: 'CUST-HIGHLANDS-DAIRY',
  siteName: 'Limuru Bottling Plant',
  siteLocation: 'Limuru Industrial Park, Gate B',
  systemType: 'RO Plant',
  jobType: 'Quarterly Preventive Service',
  urgency: 'High' as 'Low' | 'Normal' | 'High' | 'Critical',
  assignedTechnician: 'tech-01',
  scheduledLabel: 'Today, 15:30 EAT',
  transportMin: 2500,
  transportMax: 5000,
  transportBilled: 3500,
  hourlyRate: 3500,
})

function onSelectDispatchAsset(assetId: string) {
  dispatchForm.assetId = assetId
  const found = COMMISSIONED_ASSETS_CATALOG.find(a => a.assetId === assetId)
  if (!found) return
  dispatchForm.clientName = found.clientName
  dispatchForm.erpnextCustomerId = found.erpnextCustomerId
  dispatchForm.siteName = found.siteName
  dispatchForm.siteLocation = found.siteLocation
  dispatchForm.systemType = found.systemType
}

const dispatchChannelPreview = computed(() =>
  resolveJobChannelPreview(dispatchForm.linkToAsset ? dispatchForm.assetId : null, dispatchForm.jobCardNo),
)

async function submitDispatchJobCard() {
  if (!dispatchForm.clientName.trim() || !dispatchForm.siteLocation.trim()) return
  dispatchBusy.value = true
  syncError.value = null
  try {
    const assetId = dispatchForm.linkToAsset ? dispatchForm.assetId.trim() : null
    const channel = resolveJobChannelPreview(assetId, dispatchForm.jobCardNo)
    const pre = defaultPreChecklist(dispatchForm.systemType)
    const post = defaultPostChecklist(dispatchForm.systemType)

    const response: any = await $fetch('/api/job-cards/dispatch', {
      method: 'POST',
      body: {
        job_card_no: dispatchForm.jobCardNo,
        asset_id: assetId,
        client_name: dispatchForm.clientName,
        erpnext_customer_id: dispatchForm.erpnextCustomerId,
        site_name: dispatchForm.siteName,
        site_location: dispatchForm.siteLocation,
        system_type: dispatchForm.systemType,
        job_type: dispatchForm.jobType,
        urgency: dispatchForm.urgency,
        assigned_technician: dispatchForm.assignedTechnician,
        assigned_technicians: [dispatchForm.assignedTechnician],
        pre_checklist: pre,
        post_checklist: post,
        billing_config: {
          currency: 'KES',
          technician_count: 1,
          technician_multiplier: 1.0,
          hourly_labor_rate: dispatchForm.hourlyRate,
          transport_min_amount: dispatchForm.transportMin,
          transport_max_amount: dispatchForm.transportMax,
          transport_billed_amount: dispatchForm.transportBilled,
        },
        estimated_active_hours: 1.5,
      },
    })

    const matchedAsset = assetId ? COMMISSIONED_ASSETS_CATALOG.find(a => a.assetId === assetId) : null
    const created: JobCardDispatchModel = {
      id: response?.job_card?.id || `jc-${Date.now().toString(36)}`,
      jobCardNo: dispatchForm.jobCardNo,
      assetId,
      assetName: matchedAsset ? matchedAsset.assetName : 'No Asset Linked (Standalone Job)',
      channelId: channel.channelId,
      channelHandle: channel.channelHandle,
      channelScope: channel.channelScope,
      clientName: dispatchForm.clientName,
      erpnextCustomerId: dispatchForm.erpnextCustomerId,
      siteName: dispatchForm.siteName || dispatchForm.siteLocation,
      siteLocation: dispatchForm.siteLocation,
      systemType: dispatchForm.systemType,
      jobType: dispatchForm.jobType,
      urgency: dispatchForm.urgency,
      status: 'Assigned',
      assignedTechnician: dispatchForm.assignedTechnician,
      assignedTechnicians: [dispatchForm.assignedTechnician],
      scheduledLabel: dispatchForm.scheduledLabel,
      preChecklist: pre,
      postChecklist: post,
      transportRule: {
        transportZoneRef: 'Custom Dispatch Range',
        transportMinAmount: dispatchForm.transportMin,
        transportMaxAmount: dispatchForm.transportMax,
        transportBilledAmount: dispatchForm.transportBilled,
        transportAdminOverride: false,
      },
      timeRule: {
        hourlyLaborRate: dispatchForm.hourlyRate,
        technicianCount: 1,
        technicianMultiplier: 1.0,
        activeHours: 1.5,
        breakHours: 0,
        includeBreakInBilling: false,
      },
      workDoneItems: [],
      consumables: [],
      lastSyncedIso: new Date().toISOString(),
    }

    jobs.value.unshift(created)
    selectedId.value = created.id
    recordRealtimeEvent(
      'JOB_CARD_CREATED',
      created,
      `Dispatched ${created.jobCardNo} → ${created.channelHandle} (${created.channelScope})`,
    )
    recordRealtimeEvent(
      'JOB_CARD_ASSIGNED',
      created,
      `Assigned ${created.assignedTechnician} to ${created.jobCardNo}`,
    )
    syncNotice.value = `Dispatched ${created.jobCardNo} and opened ${created.channelHandle} (${created.channelScope}).`
    dispatchForm.jobCardNo = `JC-${new Date().toISOString().slice(0, 10).replaceAll('-', '')}-${105 + jobs.value.length}`
    showDispatchModal.value = false
  } catch (err: any) {
    syncError.value = err?.data?.statusMessage || err?.data?.message || err?.message || 'Dispatch failed.'
  } finally {
    dispatchBusy.value = false
  }
}

function techName(id: string): string {
  return AVAILABLE_TECHNICIANS.find(t => t.id === id)?.name || id
}
</script>

<template>
  <section class="space-y-6 p-4 md:p-8">
    <!-- Top Header + Realtime Status -->
    <div class="flex flex-col justify-between gap-4 md:flex-row md:items-center">
      <div>
        <div class="flex items-center gap-2">
          <h1 class="text-2xl font-bold">Job Card Dispatch &amp; Billing Rules</h1>
          <UBadge :color="realtimeStatus === 'connected' ? 'success' : 'warning'" variant="subtle">
            Realtime {{ realtimeStatus === 'connected' ? 'WS Connected' : 'Pull Sync' }}
          </UBadge>
        </div>
        <p class="text-muted text-sm">
          Dispatch asset-linked (<code>#asset-&lt;id&gt;</code>) or standalone (<code>#job-&lt;no&gt;</code>) Job Cards,
          author pre/post checklists, enforce KES transport ranges &amp; upward-only ERPNext consumable prices, and sync live to mobile.
        </p>
      </div>
      <div class="flex items-center gap-2">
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
          <div class="space-y-2">
            <button
              v-for="job in filteredJobs"
              :key="job.id"
              class="w-full rounded-lg border p-3 text-left transition hover:bg-elevated"
              :class="selectedId === job.id ? 'border-primary bg-elevated' : 'border-default'"
              @click="selectedId = job.id"
            >
              <div class="flex items-center justify-between gap-2">
                <span class="font-semibold">{{ job.jobCardNo }}</span>
                <UBadge :color="job.channelScope === 'ASSET' ? 'primary' : 'warning'" variant="subtle" size="xs">
                  {{ job.channelHandle }}
                </UBadge>
              </div>
              <p class="mt-1 text-sm font-medium">{{ job.clientName }}</p>
              <p class="text-muted text-xs">{{ job.siteName }} · {{ job.assetName }}</p>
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
          </div>
          <div class="text-left md:text-right">
            <p class="text-muted text-xs uppercase">Live Billable Total (KES)</p>
            <p class="text-2xl font-bold text-primary">{{ formatKes(selectedBillingSummary.grandTotal) }}</p>
            <UBadge :color="selectedBillingSummary.isValid ? 'success' : 'error'" variant="soft" size="xs">
              {{ selectedBillingSummary.isValid ? 'All Billing Rules Valid' : `${selectedBillingSummary.validationErrors.length} Rule Violation(s)` }}
            </UBadge>
          </div>
        </div>

        <!-- Technician Assignment Strip -->
        <div class="my-4 flex flex-wrap items-center gap-2">
          <span class="text-muted text-xs font-semibold uppercase">Assigned Technicians:</span>
          <UButton
            v-for="tech in AVAILABLE_TECHNICIANS"
            :key="tech.id"
            size="xs"
            :variant="selected.assignedTechnicians.includes(tech.id) ? 'solid' : 'outline'"
            :color="selected.assignedTechnicians.includes(tech.id) ? 'primary' : 'neutral'"
            @click="toggleTechnicianAssignment(tech.id)"
          >
            {{ tech.name }}
          </UButton>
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

          <!-- 2. Consumables / Parts (ERP Default + Upward-Only Adjustment) -->
          <UCard>
            <template #header>
              <div class="flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h3 class="font-semibold">2. Consumables / Parts Pricing (ERPNext Floor + Upward-Only)</h3>
                  <p class="text-muted text-xs">
                    Strictly enforces <code>dashboard_unit_price &gt;= erp_unit_price</code>. Lowering below ERP price is blocked.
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

            <div class="mb-4 flex flex-wrap items-center gap-2">
              <USelect
                v-model="selectedConsumableCode"
                :items="ERPNEXT_CONSUMABLE_CATALOG.map(c => ({ label: `${c.erpnextItemCode} — ${c.itemName} (ERP: ${formatKes(c.erpUnitPrice)})`, value: c.erpnextItemCode }))"
                class="min-w-72 flex-1"
              />
              <UButton icon="i-lucide-plus" variant="soft" @click="addConsumableFromErp">Add ERP Consumable</UButton>
            </div>

            <div v-if="selected.consumables.length === 0" class="text-muted rounded border border-dashed p-4 text-center text-sm">
              No consumables attached yet. Select an item from ERPNext above.
            </div>
            <div v-else class="space-y-3">
              <div
                v-for="line in selected.consumables"
                :key="line.id"
                class="rounded-lg border p-3"
                :class="validateConsumableLine(line).valid ? 'border-default' : 'border-error bg-error/5'"
              >
                <div class="grid items-end gap-3 md:grid-cols-12">
                  <div class="md:col-span-4">
                    <p class="text-xs font-mono text-muted">{{ line.erpnextItemCode }}</p>
                    <p class="font-semibold text-sm">{{ line.itemName }}</p>
                    <UBadge size="xs" variant="subtle" color="neutral">ERP Floor: {{ formatKes(line.erpUnitPrice) }}</UBadge>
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
                  <UButton size="xs" icon="i-lucide-plus" variant="soft" @click="addWorkDoneRow">Add Work Item</UButton>
                </div>
              </template>
              <div class="space-y-3">
                <div v-for="w in selected.workDoneItems" :key="w.id" class="space-y-2 rounded border border-default p-2.5">
                  <div class="flex items-center gap-2">
                    <UInput v-model="w.description" size="sm" class="flex-1" placeholder="Work item description" />
                    <UButton icon="i-lucide-x" variant="ghost" color="error" size="xs" @click="removeWorkDoneRow(w.id)" />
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
    </div>

    <!-- Dispatch New Job Card Modal -->
    <UModal v-model:open="showDispatchModal">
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
          <div class="space-y-4">
            <!-- Asset-linked vs Standalone Toggle -->
            <div class="rounded-lg border border-default p-3">
              <div class="flex items-center justify-between">
                <div>
                  <p class="font-semibold text-sm">Link to Commissioned System Asset?</p>
                  <p class="text-muted text-xs">{{ dispatchChannelPreview.description }}</p>
                </div>
                <USwitch v-model="dispatchForm.linkToAsset" />
              </div>
              <div v-if="dispatchForm.linkToAsset" class="mt-3">
                <USelect
                  :model-value="dispatchForm.assetId"
                  :items="COMMISSIONED_ASSETS_CATALOG.map(a => ({ label: `${a.assetId} — ${a.assetName} (${a.clientName})`, value: a.assetId }))"
                  @update:model-value="onSelectDispatchAsset($event as string)"
                />
              </div>
            </div>

            <div class="grid gap-3 md:grid-cols-2">
              <UFormField label="Job Card No">
                <UInput v-model="dispatchForm.jobCardNo" />
              </UFormField>
              <UFormField label="Assign Technician">
                <USelect
                  v-model="dispatchForm.assignedTechnician"
                  :items="AVAILABLE_TECHNICIANS.map(t => ({ label: t.name, value: t.id }))"
                />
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
  </section>
</template>
