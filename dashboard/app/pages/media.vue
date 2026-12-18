<script setup lang="ts">
import {
  OPS_PHOTO_TAGS,
  OPS_VISIBILITY_OPTIONS,
  formatOpsTimestamp,
  formatPhotoTag,
  resolveAttachmentPreviewUrl,
  type OpsAttachmentRecord,
  type OpsAttachmentVisibility,
  type OpsChatChannel,
  type OpsChannelsResponse,
  type OpsMediaResponse,
  type OpsPhotoTag,
  type OpsRealtimeEvent,
} from '~/utils/operationsWorkspace'

type DashboardRole = 'Admin' | 'Technician' | 'Operator' | 'Client_Signer' | 'Inventory_Manager'

const route = useRoute()

// --- Core State ---
const role = ref<DashboardRole>('Admin')
const dataSource = ref<'live' | 'preview'>('preview')
const loading = ref(false)
const uploading = ref(false)
const files = ref<OpsAttachmentRecord[]>([])
const channels = ref<OpsChatChannel[]>([])

// --- Filters ---
const query = ref('')
const tagFilter = ref('All')
const assetFilter = ref(
  typeof route.query.asset === 'string' && route.query.asset.trim() ? route.query.asset.trim() : 'All',
)
const visibilityFilter = ref<'ALL' | OpsAttachmentVisibility>('ALL')

// --- Realtime SSE State ---
const streamStatus = ref<'connecting' | 'sse' | 'polling' | 'preview'>('preview')
const lastEventSeq = ref(0)
let activeEventSource: EventSource | null = null
let pollTimer: ReturnType<typeof setInterval> | null = null

// --- Modals (strictly boolean v-model:open for Nuxt UI v3) ---
const selectedFile = ref<OpsAttachmentRecord | null>(null)
const lightboxOpen = computed({
  get: () => selectedFile.value !== null,
  set: (val: boolean) => {
    if (!val) selectedFile.value = null
  },
})

const uploadModalOpen = ref(false)
const fileInputRef = ref<HTMLInputElement | null>(null)
const uploadForm = reactive({
  asset_id: '',
  job_card_id: '',
  photo_tag: 'Before_Work' as OpsPhotoTag,
  visibility: 'Shared_Asset_Thread' as OpsAttachmentVisibility,
  caption: '',
  file: null as File | null,
  previewUrl: '',
})

watch(
  () => uploadForm.photo_tag,
  (tag) => {
    if (tag === 'Receipt') {
      uploadForm.visibility = 'Internal_Ops_Only'
    }
  },
)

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
const internalVisible = computed(() =>
  ['Admin', 'Technician', 'Inventory_Manager'].includes(role.value),
)

const assetFilterOptions = computed(() => {
  const set = new Set<string>()
  for (const ch of channels.value) {
    if (ch.asset_id) set.add(ch.asset_id)
  }
  for (const f of files.value) {
    if (f.asset_id) set.add(f.asset_id)
  }
  return ['All', ...Array.from(set).sort()]
})

const tagFilterOptions = computed(() => {
  const set = new Set<string>(OPS_PHOTO_TAGS.map(t => t.value))
  for (const f of files.value) {
    if (f.photo_tag) set.add(String(f.photo_tag))
  }
  return ['All', ...Array.from(set)]
})

const visibleFiles = computed(() => {
  const q = query.value.trim().toLowerCase()
  return files.value.filter((file) => {
    if (assetFilter.value !== 'All' && file.asset_id !== assetFilter.value && file.asset_name !== assetFilter.value) {
      return false
    }
    if (tagFilter.value !== 'All' && file.photo_tag !== tagFilter.value) return false
    if (visibilityFilter.value !== 'ALL' && file.visibility !== visibilityFilter.value) return false
    if (!q) return true
    return [
      file.asset_id,
      file.asset_name,
      file.job_card_id,
      file.caption,
      file.photo_tag,
      file.uploaded_by_name,
      file.uploaded_by_role,
    ]
      .filter(Boolean)
      .some(v => String(v).toLowerCase().includes(q))
  })
})

const stats = computed(() => {
  const total = files.value.length
  const shared = files.value.filter(f => f.visibility === 'Shared_Asset_Thread').length
  const internal = files.value.filter(f => f.visibility === 'Internal_Ops_Only').length
  const receipts = files.value.filter(f => f.photo_tag === 'Receipt').length
  const meters = files.value.filter(f => f.photo_tag === 'Meter_Reading').length
  return { total, shared, internal, receipts, meters }
})

// --- Data Fetching ---
async function loadChannels() {
  try {
    const res = await $fetch<OpsChannelsResponse>('/api/operations/channels')
    channels.value = res.channels || []
    if (channels.value.length > 0 && !uploadForm.asset_id) {
      const firstAsset = channels.value.find(c => c.asset_id)?.asset_id
      if (firstAsset) uploadForm.asset_id = firstAsset
    }
  } catch {
    // Non-blocking
  }
}

async function loadMedia(silent = false) {
  if (!silent) loading.value = true
  try {
    const queryParams: Record<string, string> = {}
    if (assetFilter.value !== 'All') queryParams.asset_id = assetFilter.value
    if (tagFilter.value !== 'All') queryParams.photo_tag = tagFilter.value

    const res = await $fetch<OpsMediaResponse>('/api/operations/media', {
      query: queryParams,
      headers: {
        'x-dashboard-role': role.value,
      },
    })
    dataSource.value = res.data_source
    files.value = res.attachments || []
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load operations media', 'error')
  } finally {
    loading.value = false
  }
}

// --- Realtime SSE Subscription ---
function stopRealtime() {
  if (activeEventSource) {
    activeEventSource.close()
    activeEventSource = null
  }
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function handleRealtimeEvent(evt: OpsRealtimeEvent) {
  if (evt.event_seq && evt.event_seq > lastEventSeq.value) {
    lastEventSeq.value = evt.event_seq
  }
  const kind = String(evt.payload?.message_kind || evt.event_type || '')
  if (kind === 'PHOTO_NOTE' || evt.event_type === 'CHANNEL_MESSAGE_CREATED' || evt.event_type === 'ATTACHMENT_UPLOADED') {
    loadMedia(true)
  }
}

function startPollingFallback() {
  if (pollTimer) return
  streamStatus.value = 'polling'
  pollTimer = setInterval(async () => {
    try {
      const res = await $fetch<{
        data_source: 'live' | 'preview'
        events: OpsRealtimeEvent[]
        latest_seq: number
      }>('/api/operations/events', {
        query: { since_seq: String(lastEventSeq.value), limit: '40' },
      })
      if (res.data_source === 'preview') {
        streamStatus.value = 'preview'
        return
      }
      if (res.latest_seq > lastEventSeq.value) {
        lastEventSeq.value = res.latest_seq
      }
      if (res.events?.length) {
        for (const ev of res.events) {
          handleRealtimeEvent(ev)
        }
      }
    } catch {
      // Keep polling quietly
    }
  }, 6000)
}

function startRealtime() {
  stopRealtime()
  if (dataSource.value !== 'live' || typeof window === 'undefined' || typeof EventSource === 'undefined') {
    streamStatus.value = 'preview'
    return
  }

  streamStatus.value = 'connecting'
  const params = new URLSearchParams({ since_seq: String(lastEventSeq.value) })
  const es = new EventSource(`/api/operations/stream?${params.toString()}`)
  activeEventSource = es

  es.onopen = () => {
    streamStatus.value = 'sse'
  }
  const onSseEvent = (msg: MessageEvent) => {
    try {
      const parsed = JSON.parse(msg.data) as OpsRealtimeEvent
      handleRealtimeEvent(parsed)
    } catch {
      // Ignore heartbeat / comments
    }
  }
  es.onmessage = onSseEvent
  for (const eventName of ['CHANNEL_MESSAGE_CREATED', 'BILLING_RULES_UPDATED', 'JOB_CARD_CREATED']) {
    es.addEventListener(eventName, onSseEvent as EventListener)
  }
  es.onerror = () => {
    es.close()
    activeEventSource = null
    startPollingFallback()
  }
}

// --- Upload Workflow ---
function openUploadModal() {
  if (assetFilter.value !== 'All') {
    uploadForm.asset_id = assetFilter.value
  } else if (channels.value.find(c => c.asset_id)?.asset_id) {
    uploadForm.asset_id = channels.value.find(c => c.asset_id)!.asset_id!
  }
  uploadModalOpen.value = true
}

function onFileSelected(event: Event) {
  const target = event.target as HTMLInputElement
  const picked = target.files?.[0] || null
  if (uploadForm.previewUrl) {
    URL.revokeObjectURL(uploadForm.previewUrl)
    uploadForm.previewUrl = ''
  }
  uploadForm.file = picked
  if (picked) {
    uploadForm.previewUrl = URL.createObjectURL(picked)
  }
}

async function submitPhotoUpload() {
  if (!uploadForm.asset_id.trim()) {
    notify('Please select or enter an Asset ID', 'error')
    return
  }
  if (!uploadForm.file && !uploadForm.caption.trim()) {
    notify('Please choose a photo file or enter a caption', 'error')
    return
  }

  uploading.value = true
  try {
    const fd = new FormData()
    fd.append('asset_id', uploadForm.asset_id.trim())
    fd.append('photo_tag', uploadForm.photo_tag)
    fd.append('visibility', uploadForm.visibility)
    fd.append('caption', uploadForm.caption.trim() || `${formatPhotoTag(uploadForm.photo_tag)} field evidence`)
    if (uploadForm.job_card_id.trim()) {
      fd.append('job_card_id', uploadForm.job_card_id.trim())
    }
    if (uploadForm.file) {
      fd.append('file', uploadForm.file, uploadForm.file.name)
    }

    const res = await $fetch<{
      data_source: 'live' | 'preview'
      attachment: OpsAttachmentRecord
    }>('/api/operations/attachments', {
      method: 'POST',
      body: fd,
    })

    if (res.data_source === 'preview' && res.attachment) {
      files.value = [res.attachment, ...files.value]
    } else {
      await loadMedia(true)
    }

    notify(`Uploaded ${formatPhotoTag(uploadForm.photo_tag)} photo to #asset-${uploadForm.asset_id}`, 'success')
    uploadModalOpen.value = false
    uploadForm.caption = ''
    uploadForm.job_card_id = ''
    uploadForm.file = null
    if (uploadForm.previewUrl) {
      URL.revokeObjectURL(uploadForm.previewUrl)
      uploadForm.previewUrl = ''
    }
    if (fileInputRef.value) fileInputRef.value.value = ''
  } catch (err: any) {
    notify(err?.data?.message || err?.statusMessage || 'Photo upload failed', 'error')
  } finally {
    uploading.value = false
  }
}

function formatBytes(value: number | null | undefined): string {
  const num = Number(value || 0)
  if (num >= 1_000_000) return `${(num / 1_000_000).toFixed(2)} MB`
  return `${Math.max(Math.round(num / 1000), 1)} KB`
}

watch(internalVisible, (allowed) => {
  if (!allowed && visibilityFilter.value === 'Internal_Ops_Only') {
    visibilityFilter.value = 'ALL'
  }
})

watch([role, assetFilter, tagFilter], () => {
  loadMedia()
})

watch(dataSource, () => {
  startRealtime()
})

onMounted(async () => {
  await Promise.all([loadChannels(), loadMedia()])
  startRealtime()
})

onBeforeUnmount(() => {
  stopRealtime()
  if (toastTimer) clearTimeout(toastTimer)
  if (uploadForm.previewUrl) URL.revokeObjectURL(uploadForm.previewUrl)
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
            Operations Media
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
            {{ dataSource === 'live' ? 'Live FastAPI' : 'Preview Gallery' }}
          </span>
          <span
            class="inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-semibold"
            :class="
              streamStatus === 'sse'
                ? 'border-sky-200 bg-sky-50 text-sky-700'
                : streamStatus === 'polling'
                  ? 'border-amber-200 bg-amber-50 text-amber-700'
                  : 'border-slate-200 bg-slate-50 text-slate-600'
            "
          >
            <UIcon name="i-lucide-radio" class="h-3.5 w-3.5" />
            {{
              streamStatus === 'sse'
                ? 'Live SSE'
                : streamStatus === 'polling'
                  ? 'Live Polling'
                  : 'Offline Preview'
            }}
          </span>
        </div>
        <p class="text-sm text-gray-500">
          Field evidence, meter captures, receipts, and job-card attachments synced via admin-authenticated binary proxy and live SSE stream.
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <div class="flex items-center gap-2 rounded-lg border border-gray-200 bg-white px-2.5 py-1">
          <span class="text-xs font-medium text-gray-500">Viewing as</span>
          <select
            v-model="role"
            class="bg-transparent text-xs font-semibold text-gray-900 focus:outline-none"
          >
            <option value="Admin">Admin</option>
            <option value="Technician">Technician</option>
            <option value="Inventory_Manager">Inventory Manager</option>
            <option value="Operator">Operator</option>
            <option value="Client_Signer">Client Signer</option>
          </select>
        </div>

        <NuxtLink
          to="/operations"
          class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-2 text-xs font-semibold text-gray-700 hover:bg-gray-50"
        >
          <UIcon name="i-lucide-panels-top-left" class="h-3.5 w-3.5" />
          Operations Chat
        </NuxtLink>

        <UButton
          color="neutral"
          variant="outline"
          size="sm"
          icon="i-lucide-refresh-cw"
          :loading="loading"
          @click="loadMedia()"
        >
          Refresh
        </UButton>

        <UButton
          color="primary"
          size="sm"
          icon="i-lucide-upload"
          @click="openUploadModal"
        >
          Upload Photo
        </UButton>
      </div>
    </div>

    <!-- Role Visibility Banner -->
    <div
      class="flex items-center gap-2.5 rounded-xl border px-4 py-3 text-xs font-medium"
      :class="
        internalVisible
          ? 'border-sky-200 bg-sky-50/70 text-sky-900'
          : 'border-emerald-200 bg-emerald-50/70 text-emerald-900'
      "
    >
      <UIcon name="i-lucide-shield-check" class="h-4 w-4 shrink-0" />
      <span v-if="internalVisible">
        <strong>Internal Operations Access ({{ role }}):</strong> Viewing both <strong>Shared Asset Thread</strong> evidence and <strong>Internal Ops Only</strong> photos (including KES receipts).
      </span>
      <span v-else>
        <strong>Scoped Client / Operator View ({{ role }}):</strong> <code>Internal_Ops_Only</code> photos and KES expense receipts are strictly hidden.
      </span>
    </div>

    <!-- KPI Strip -->
    <div class="grid grid-cols-2 gap-3 sm:grid-cols-4">
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">Visible Attachments</p>
        <p class="mt-1 text-2xl font-bold text-gray-900">{{ stats.total }}</p>
      </div>
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">Shared Asset Thread</p>
        <p class="mt-1 text-2xl font-bold text-emerald-700">{{ stats.shared }}</p>
      </div>
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">Internal Ops Only</p>
        <p class="mt-1 text-2xl font-bold text-amber-700">{{ stats.internal }}</p>
      </div>
      <div class="rounded-xl border border-gray-200 bg-white p-4 shadow-xs">
        <p class="text-xs font-semibold uppercase tracking-wide text-gray-500">Meters &amp; Receipts</p>
        <p class="mt-1 text-sm font-bold text-gray-900">
          {{ stats.meters }} meter(s) · {{ stats.receipts }} receipt(s)
        </p>
      </div>
    </div>

    <!-- Filter Bar -->
    <div class="flex flex-col gap-3 rounded-xl border border-gray-200 bg-white p-4 shadow-xs lg:flex-row lg:items-center lg:justify-between">
      <div class="flex flex-wrap items-center gap-2">
        <UInput
          v-model="query"
          icon="i-lucide-search"
          placeholder="Search asset, caption, job card, uploader..."
          size="sm"
          class="w-full sm:w-64"
        />
        <select
          v-model="assetFilter"
          class="rounded-lg border border-gray-200 bg-white px-2.5 py-1.5 text-xs font-medium text-gray-700"
        >
          <option v-for="a in assetFilterOptions" :key="a" :value="a">
            {{ a === 'All' ? 'All #asset-* Channels' : `#asset-${a}` }}
          </option>
        </select>
        <select
          v-model="tagFilter"
          class="rounded-lg border border-gray-200 bg-white px-2.5 py-1.5 text-xs font-medium text-gray-700"
        >
          <option v-for="t in tagFilterOptions" :key="t" :value="t">
            {{ t === 'All' ? 'All Photo Tags' : formatPhotoTag(t) }}
          </option>
        </select>
      </div>

      <div class="flex flex-wrap items-center gap-1.5">
        <button
          type="button"
          class="rounded-lg border px-2.5 py-1 text-xs font-semibold"
          :class="visibilityFilter === 'ALL' ? 'border-gray-900 bg-gray-900 text-white' : 'border-gray-200 bg-white text-gray-600'"
          @click="visibilityFilter = 'ALL'"
        >
          All
        </button>
        <button
          type="button"
          class="rounded-lg border px-2.5 py-1 text-xs font-semibold"
          :class="visibilityFilter === 'Shared_Asset_Thread' ? 'border-emerald-700 bg-emerald-700 text-white' : 'border-gray-200 bg-white text-gray-600'"
          @click="visibilityFilter = 'Shared_Asset_Thread'"
        >
          Shared
        </button>
        <button
          v-if="internalVisible"
          type="button"
          class="rounded-lg border px-2.5 py-1 text-xs font-semibold"
          :class="visibilityFilter === 'Internal_Ops_Only' ? 'border-amber-700 bg-amber-700 text-white' : 'border-gray-200 bg-white text-gray-600'"
          @click="visibilityFilter = 'Internal_Ops_Only'"
        >
          Internal Only
        </button>
      </div>
    </div>

    <!-- Gallery Grid -->
    <div v-if="visibleFiles.length" class="grid gap-5 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4">
      <div
        v-for="file in visibleFiles"
        :key="file.attachment_id"
        class="group overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xs transition-shadow hover:shadow-md"
      >
        <button
          type="button"
          class="block w-full text-left"
          @click="selectedFile = file"
        >
          <div class="relative h-44 w-full overflow-hidden bg-slate-100">
            <img
              :src="resolveAttachmentPreviewUrl(file, dataSource)"
              :alt="file.caption || file.photo_tag"
              class="h-full w-full object-cover transition-transform duration-200 group-hover:scale-105"
            >
            <span
              class="absolute right-2 top-2 rounded-full border px-2 py-0.5 text-[10px] font-bold shadow-xs"
              :class="
                file.visibility === 'Internal_Ops_Only'
                  ? 'border-amber-200 bg-amber-50/95 text-amber-800'
                  : 'border-emerald-200 bg-emerald-50/95 text-emerald-700'
              "
            >
              {{ file.visibility === 'Internal_Ops_Only' ? 'Internal Ops' : 'Shared' }}
            </span>
          </div>

          <div class="space-y-1.5 p-3.5">
            <p class="line-clamp-2 text-sm font-semibold text-gray-900">
              {{ file.caption || formatPhotoTag(file.photo_tag) }}
            </p>
            <p class="truncate font-mono text-[11px] font-medium text-sky-700">
              #asset-{{ file.asset_id }}
              <template v-if="file.job_card_id"> · {{ file.job_card_id }}</template>
            </p>
            <div class="flex items-center justify-between pt-1 text-[11px] text-gray-500">
              <span class="rounded bg-gray-100 px-1.5 py-0.5 font-medium text-gray-700">
                {{ formatPhotoTag(file.photo_tag) }}
              </span>
              <span>{{ formatBytes(file.file_size_bytes) }}</span>
            </div>
            <div class="flex items-center justify-between text-[11px] text-gray-400">
              <span class="truncate">{{ file.uploaded_by_name || file.uploaded_by_role }}</span>
              <span class="shrink-0">{{ formatOpsTimestamp(file.captured_at_device) }}</span>
            </div>
          </div>
        </button>
      </div>
    </div>

    <div
      v-else
      class="rounded-xl border border-dashed border-gray-300 bg-white p-12 text-center"
    >
      <UIcon name="i-lucide-image-off" class="mx-auto h-8 w-8 text-gray-400" />
      <p class="mt-2 text-sm font-semibold text-gray-800">No media matches your current filters</p>
      <p class="mt-1 text-xs text-gray-500">
        Try clearing filters or upload field evidence directly to an <code>#asset-*</code> channel.
      </p>
    </div>

    <!-- LIGHTBOX MODAL -->
    <UModal v-model:open="lightboxOpen" :title="selectedFile?.caption || 'Attachment Preview'">
      <template #body>
        <div v-if="selectedFile" class="space-y-4">
          <div class="overflow-hidden rounded-lg border border-gray-200 bg-slate-950">
            <img
              :src="resolveAttachmentPreviewUrl(selectedFile, dataSource)"
              :alt="selectedFile.caption || selectedFile.photo_tag"
              class="max-h-[55vh] w-full object-contain"
            >
          </div>

          <div class="grid grid-cols-1 gap-2 rounded-lg border border-gray-200 bg-gray-50 p-3.5 text-xs sm:grid-cols-2">
            <div>
              <span class="font-semibold text-gray-500">Asset Channel</span>
              <p class="mt-0.5 font-mono font-bold text-gray-900">#asset-{{ selectedFile.asset_id }}</p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Tag &amp; Size</span>
              <p class="mt-0.5 font-medium text-gray-800">
                {{ formatPhotoTag(selectedFile.photo_tag) }} · {{ formatBytes(selectedFile.file_size_bytes) }}
              </p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Uploaded By</span>
              <p class="mt-0.5 font-medium text-gray-800">
                {{ selectedFile.uploaded_by_name || selectedFile.uploaded_by_id }} ({{ selectedFile.uploaded_by_role }})
              </p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Captured At</span>
              <p class="mt-0.5 font-mono text-gray-800">
                {{ formatOpsTimestamp(selectedFile.captured_at_device) }}
              </p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Visibility</span>
              <p class="mt-0.5 font-semibold text-gray-800">{{ selectedFile.visibility }}</p>
            </div>
            <div>
              <span class="font-semibold text-gray-500">Sync Status</span>
              <p class="mt-0.5 font-semibold text-emerald-700">{{ selectedFile.upload_status }}</p>
            </div>
          </div>

          <div class="flex flex-wrap items-center justify-end gap-2">
            <NuxtLink
              v-if="selectedFile.job_card_id"
              :to="`/job-cards?job=${encodeURIComponent(selectedFile.job_card_id)}`"
              class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-1.5 text-xs font-semibold text-gray-700 hover:bg-gray-50"
            >
              <UIcon name="i-lucide-clipboard-check" class="h-3.5 w-3.5" />
              Open Job Card
            </NuxtLink>
            <NuxtLink
              :to="`/analytics?asset=${encodeURIComponent(selectedFile.asset_id)}`"
              class="inline-flex items-center gap-1.5 rounded-lg border border-gray-200 bg-white px-3 py-1.5 text-xs font-semibold text-gray-700 hover:bg-gray-50"
            >
              <UIcon name="i-lucide-activity" class="h-3.5 w-3.5" />
              Asset Analytics
            </NuxtLink>
            <NuxtLink
              :to="`/operations?channel=${encodeURIComponent(`asset-${selectedFile.asset_id}`)}`"
              class="inline-flex items-center gap-1.5 rounded-lg bg-gray-900 px-3 py-1.5 text-xs font-semibold text-white hover:bg-gray-800"
            >
              <UIcon name="i-lucide-message-square" class="h-3.5 w-3.5" />
              Open #asset-{{ selectedFile.asset_id }}
            </NuxtLink>
            <a
              :href="resolveAttachmentPreviewUrl(selectedFile, dataSource)"
              target="_blank"
              class="inline-flex items-center gap-1.5 rounded-lg border border-sky-200 bg-sky-50 px-3 py-1.5 text-xs font-semibold text-sky-700 hover:bg-sky-100"
            >
              <UIcon name="i-lucide-download" class="h-3.5 w-3.5" />
              Download
            </a>
          </div>
        </div>
      </template>
    </UModal>

    <!-- UPLOAD PHOTO ATTACHMENT MODAL -->
    <UModal v-model:open="uploadModalOpen" title="Upload Field Photo to #asset-* Channel">
      <template #body>
        <div class="space-y-4">
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Target Asset ID</label>
              <UInput
                v-model="uploadForm.asset_id"
                list="media-asset-options"
                placeholder="Select or enter Asset ID"
                size="sm"
              />
              <datalist id="media-asset-options">
                <option
                  v-for="a in assetFilterOptions.filter(x => x !== 'All')"
                  :key="a"
                  :value="a"
                />
              </datalist>
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Linked Job Card (optional)</label>
              <UInput v-model="uploadForm.job_card_id" placeholder="JC-2026-0264" size="sm" />
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Photo Tag</label>
              <select
                v-model="uploadForm.photo_tag"
                class="w-full rounded-lg border border-gray-300 bg-white px-2.5 py-1.5 text-sm text-gray-900"
              >
                <option v-for="t in OPS_PHOTO_TAGS" :key="t.value" :value="t.value">
                  {{ t.label }}
                </option>
              </select>
            </div>
            <div class="space-y-1">
              <label class="text-xs font-semibold text-gray-700">Visibility Scope</label>
              <select
                v-model="uploadForm.visibility"
                class="w-full rounded-lg border border-gray-300 bg-white px-2.5 py-1.5 text-sm text-gray-900"
              >
                <option v-for="v in OPS_VISIBILITY_OPTIONS" :key="v.value" :value="v.value">
                  {{ v.label }}
                </option>
              </select>
            </div>
          </div>

          <div class="space-y-1">
            <label class="text-xs font-semibold text-gray-700">Caption</label>
            <UInput
              v-model="uploadForm.caption"
              placeholder="e.g. Post-CIP permeate conductivity reading & pressure gauge"
              size="sm"
            />
          </div>

          <div class="space-y-2">
            <label class="text-xs font-semibold text-gray-700">Photo File (JPG / PNG / WebP)</label>
            <input
              ref="fileInputRef"
              type="file"
              accept="image/*"
              class="block w-full rounded-lg border border-gray-300 bg-white px-3 py-2 text-xs text-gray-700"
              @change="onFileSelected"
            >
            <img
              v-if="uploadForm.previewUrl"
              :src="uploadForm.previewUrl"
              alt="Upload preview"
              class="max-h-40 w-full rounded-lg border border-gray-200 object-cover"
            >
          </div>

          <div class="flex items-center justify-end gap-2 pt-1">
            <UButton color="neutral" variant="outline" size="sm" @click="uploadModalOpen = false">
              Cancel
            </UButton>
            <UButton
              color="primary"
              size="sm"
              icon="i-lucide-upload"
              :loading="uploading"
              @click="submitPhotoUpload"
            >
              Upload &amp; Post to Channel
            </UButton>
          </div>
        </div>
      </template>
    </UModal>
  </div>
</template>
