<script setup lang="ts">
import {
  OPS_PHOTO_TAGS,
  OPS_VISIBILITY_OPTIONS,
  formatChannelHandle,
  formatMessageKindLabel,
  formatOpsKes,
  formatOpsTimestamp,
  formatPhotoTag,
  isVideoMessage,
  resolveAttachmentPreviewUrl,
  resolveMessagePhotoSrc,
  type OpsAttachmentRecord,
  type OpsAttachmentVisibility,
  type OpsChannelScope,
  type OpsChatChannel,
  type OpsChatMessage,
  type OpsChannelsResponse,
  type OpsInventoryFulfillmentMode,
  type OpsInventoryUrgency,
  type OpsMediaResponse,
  type OpsMessagesResponse,
  type OpsPhotoTag,
  type OpsRealtimeEvent,
} from '~/utils/operationsWorkspace'
import type { SingleAssetAnalyticsPayload } from '~/utils/singleAssetAnalytics'

const route = useRoute()
const router = useRouter()

// --- Channels State ---
const channelsData = ref<OpsChatChannel[]>([])
const dataSource = ref<'live' | 'preview'>('preview')
const channelsLoading = ref(false)
const activeChannelId = ref('')
const query = ref('')
const scopeFilter = ref<'ALL' | OpsChannelScope>('ALL')
const systemFilter = ref('All')
const jobCardFilter = ref('')

// --- Messages & Attachments State ---
const messages = ref<OpsChatMessage[]>([])
const messagesLoading = ref(false)
const attachments = ref<OpsAttachmentRecord[]>([])
const attachmentsLoading = ref(false)
const attachmentTagFilter = ref('All')
const assetAnalytics = ref<SingleAssetAnalyticsPayload | null>(null)
const assetAnalyticsLoading = ref(false)

// --- Realtime Stream State ---
const streamStatus = ref<'connecting' | 'sse' | 'polling' | 'preview'>('preview')
const lastEventSeq = ref(0)
let activeEventSource: EventSource | null = null
let pollTimer: ReturnType<typeof setInterval> | null = null

// --- UI Controls ---
const drawerOpen = ref(true)
const drawerTab = ref<'health' | 'attachments'>('health')
const activeModal = ref<'photo' | 'followup' | 'inventory' | 'job' | null>(null)
const modalOpen = computed({
  get: () => activeModal.value !== null,
  set: (val: boolean) => {
    if (!val) activeModal.value = null
  },
})
const lightboxAttachment = ref<{
  url: string
  caption: string
  photoTag: string
  visibility: string
  uploadedBy: string
  capturedAt: string
  fileSizeBytes: number
  jobCardId?: string | null
} | null>(null)
const lightboxOpen = computed({
  get: () => lightboxAttachment.value !== null,
  set: (val: boolean) => {
    if (!val) lightboxAttachment.value = null
  },
})

const composerText = ref('')
const replyToMessage = ref<OpsChatMessage | null>(null)
const sendingMessage = ref(false)
const uploadingPhoto = ref(false)
const submittingAction = ref(false)
const busyDecisionId = ref<string | null>(null)
const toastMessage = ref('')
const toastTone = ref<'info' | 'success' | 'error'>('info')
let toastTimer: ReturnType<typeof setTimeout> | null = null

function notify(message: string, tone: 'info' | 'success' | 'error' = 'info') {
  toastMessage.value = message
  toastTone.value = tone
  if (toastTimer) clearTimeout(toastTimer)
  toastTimer = setTimeout(() => {
    toastMessage.value = ''
  }, 3800)
}

// --- Forms ---
const fileInputRef = ref<HTMLInputElement | null>(null)
const photoForm = reactive({
  file: null as File | null,
  previewUrl: '' as string,
  photo_tag: 'Before_Work' as OpsPhotoTag,
  visibility: 'Shared_Asset_Thread' as OpsAttachmentVisibility,
  caption: '',
  job_card_id: '',
})

watch(
  () => photoForm.photo_tag,
  (tag) => {
    if (tag === 'Receipt') {
      photoForm.visibility = 'Internal_Ops_Only'
    }
  },
)

const followUpForm = reactive({
  contact_name: '',
  contact_phone: '',
  reason: '',
  due_at_local: '',
  assigned_to: 'Purveyor Support Desk',
  job_card_id: '',
})

const inventoryForm = reactive({
  job_card_id: '',
  item_name: '',
  erpnext_item_code: '',
  requested_qty: 1,
  uom: 'Nos',
  unit_rate_hint: 0,
  urgency: 'Immediate_On_Site' as OpsInventoryUrgency,
  fulfillment_mode: 'Tech_Pickup' as OpsInventoryFulfillmentMode,
  notes: '',
})

const { activeTechnicians, defaultTechnicianId } = useLiveTechnicians()
const jobDispatchForm = reactive({
  service_type: 'Quarterly Service',
  assigned_technician: '',
  work_description: '',
  estimated_hours: 2,
  hourly_labor_rate: 3500,
  transport_amount: 4500,
})

watch(defaultTechnicianId, (val) => {
  if (val && !jobDispatchForm.assigned_technician) {
    jobDispatchForm.assigned_technician = val
  }
}, { immediate: true })

// --- Derived Computeds ---
const systemTypes = computed(() => {
  const unique = new Set(channelsData.value.map(ch => ch.system_type).filter(Boolean))
  return ['All', ...Array.from(unique)]
})

const filteredChannels = computed(() => {
  const q = query.value.trim().toLowerCase()
  return channelsData.value.filter((ch) => {
    if (scopeFilter.value !== 'ALL' && ch.channel_scope !== scopeFilter.value) return false
    if (systemFilter.value !== 'All' && ch.system_type !== systemFilter.value) return false
    if (!q) return true
    const haystack = `${formatChannelHandle(ch)} ${ch.site_name} ${ch.system_type} ${ch.asset_id || ''} ${ch.job_card_no || ''}`.toLowerCase()
    return haystack.includes(q)
  })
})

const activeChannel = computed<OpsChatChannel | null>(() => {
  return channelsData.value.find(c => c.channel_id === activeChannelId.value) || channelsData.value[0] || null
})

const channelJobCards = computed(() => {
  const ids = new Set<string>()
  if (activeChannel.value?.job_card_id) ids.add(activeChannel.value.job_card_id)
  for (const m of messages.value) {
    if (m.job_card_id) ids.add(m.job_card_id)
  }
  for (const a of attachments.value) {
    if (a.job_card_id) ids.add(a.job_card_id)
  }
  return Array.from(ids)
})

const filteredAttachments = computed(() => {
  if (attachmentTagFilter.value === 'All') return attachments.value
  return attachments.value.filter(a => a.photo_tag === attachmentTagFilter.value)
})

const attachmentTagOptions = computed(() => {
  const tags = new Set(attachments.value.map(a => a.photo_tag).filter(Boolean))
  return ['All', ...Array.from(tags)]
})

const messageThreadRef = ref<HTMLElement | null>(null)

function scrollThreadToBottom() {
  nextTick(() => {
    if (messageThreadRef.value) {
      messageThreadRef.value.scrollTop = messageThreadRef.value.scrollHeight
    }
  })
}

function matchChannelParam(channelParam: unknown): OpsChatChannel | undefined {
  if (typeof channelParam !== 'string' || !channelParam.trim()) return undefined
  const normalized = channelParam.trim().toLowerCase()
  const bare = normalized.replace(/^#/, '')
  return channelsData.value.find((ch) => {
    const handleBare = formatChannelHandle(ch).replace(/^#/, '').toLowerCase()
    return (
      ch.channel_id.toLowerCase() === bare ||
      ch.channel_name.toLowerCase() === bare ||
      handleBare === bare ||
      (ch.asset_id && ch.asset_id.toLowerCase() === bare) ||
      (ch.asset_id && `asset-${ch.asset_id.toLowerCase()}` === bare) ||
      (ch.job_card_no && ch.job_card_no.toLowerCase() === bare) ||
      (ch.job_card_no && `job-${ch.job_card_no.toLowerCase()}` === bare)
    )
  })
}

// --- Data Loaders ---
async function loadChannels(preserveSelection = true) {
  channelsLoading.value = true
  try {
    const res = await $fetch<OpsChannelsResponse>('/api/operations/channels')
    channelsData.value = res.channels || []
    dataSource.value = res.data_source

    const queried = matchChannelParam(route.query.channel)
    if (queried) {
      activeChannelId.value = queried.channel_id
    } else if (preserveSelection && activeChannelId.value && channelsData.value.some(c => c.channel_id === activeChannelId.value)) {
      // Keep active selection
    } else if (channelsData.value.length > 0) {
      activeChannelId.value = channelsData.value[0]!.channel_id
    }
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load operations channels', 'error')
  } finally {
    channelsLoading.value = false
  }
}

async function loadMessages(channelId: string) {
  if (!channelId) {
    messages.value = []
    return
  }
  messagesLoading.value = true
  try {
    const params: Record<string, string> = { channel_id: channelId, limit: '150' }
    if (jobCardFilter.value.trim()) params.job_card_id = jobCardFilter.value.trim()
    const res = await $fetch<OpsMessagesResponse>('/api/operations/messages', { query: params })
    messages.value = res.messages || []
    if (res.data_source === 'live') {
      dataSource.value = 'live'
    }
    scrollThreadToBottom()
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to load channel messages', 'error')
  } finally {
    messagesLoading.value = false
  }
}

async function loadChannelAttachments(channel: OpsChatChannel | null) {
  if (!channel) {
    attachments.value = []
    return
  }
  attachmentsLoading.value = true
  try {
    const params: Record<string, string> = {}
    if (channel.asset_id) params.asset_id = channel.asset_id
    else if (channel.job_card_id) params.job_card_id = channel.job_card_id
    else {
      attachments.value = []
      return
    }
    const res = await $fetch<OpsMediaResponse>('/api/operations/media', { query: params })
    attachments.value = res.attachments || []
  } catch {
    attachments.value = []
  } finally {
    attachmentsLoading.value = false
  }
}

async function loadAssetHealth(assetId: string | null) {
  if (!assetId) {
    assetAnalytics.value = null
    return
  }
  assetAnalyticsLoading.value = true
  try {
    assetAnalytics.value = await $fetch<SingleAssetAnalyticsPayload>('/api/analytics/asset', {
      query: { assetId, days: 30 },
    })
  } catch {
    assetAnalytics.value = null
  } finally {
    assetAnalyticsLoading.value = false
  }
}

// --- Realtime SSE + Polling Fallback ---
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

function ingestRealtimeEvent(ev: OpsRealtimeEvent) {
  if (ev.event_seq > lastEventSeq.value) {
    lastEventSeq.value = ev.event_seq
  }

  if (ev.event_type === 'JOB_CARD_DELETED') {
    const deletedJobId = String(ev.job_card_id || ev.payload?.job_card_id || '')
    const deletedJobNo = String(ev.payload?.job_card_no || deletedJobId || 'Job Card')
    const deletedScope = String(ev.payload?.channel_scope || '').toUpperCase()
    const channelDeleted = Boolean(ev.payload?.channel_deleted) || deletedScope === 'JOB_CARD'
    const deletedChannelIds = new Set<string>(
      Array.isArray(ev.payload?.deleted_channel_ids)
        ? ev.payload.deleted_channel_ids.map((id: unknown) => String(id))
        : [],
    )
    const fallbackChannelId = String(ev.channel_id || ev.payload?.channel_id || '')
    if (channelDeleted && fallbackChannelId) {
      deletedChannelIds.add(fallbackChannelId)
    }

    if (channelDeleted && (deletedChannelIds.size > 0 || deletedJobId)) {
      const wasActiveDeleted = channelsData.value.some(
        c => c.channel_id === activeChannelId.value && (
          deletedChannelIds.has(c.channel_id) ||
          (c.channel_scope === 'JOB_CARD' && deletedJobId && c.job_card_id === deletedJobId)
        ),
      )
      channelsData.value = channelsData.value.filter(
        c => !deletedChannelIds.has(c.channel_id) &&
          !(c.channel_scope === 'JOB_CARD' && deletedJobId && c.job_card_id === deletedJobId),
      )
      if (wasActiveDeleted) {
        const nextChannel = channelsData.value[0]
        activeChannelId.value = nextChannel?.channel_id || ''
        if (!nextChannel) {
          messages.value = []
          attachments.value = []
          assetAnalytics.value = null
        }
        notify(`Job Card ${deletedJobNo} and its channel were deleted.`, 'info')
      }
      return
    }

    if (deletedJobId && jobCardFilter.value === deletedJobId) {
      jobCardFilter.value = ''
    }
    if (fallbackChannelId && fallbackChannelId === activeChannelId.value) {
      void loadMessages(activeChannelId.value)
      void loadChannelAttachments(activeChannel.value)
    }
    return
  }

  const incomingChannel = ev.payload?.channel as OpsChatChannel | undefined
  if (incomingChannel?.channel_id) {
    const idx = channelsData.value.findIndex(c => c.channel_id === incomingChannel.channel_id)
    if (idx >= 0) {
      channelsData.value[idx] = { ...channelsData.value[idx]!, ...incomingChannel }
    } else {
      channelsData.value.unshift(incomingChannel)
    }
  }

  const incomingMsg = ev.payload?.message as OpsChatMessage | undefined
  if (incomingMsg && incomingMsg.channel_id === activeChannelId.value) {
    if (!messages.value.some(m => m.message_id === incomingMsg.message_id)) {
      messages.value.push(incomingMsg)
      scrollThreadToBottom()
      if (incomingMsg.message_kind === 'PHOTO_NOTE') {
        loadChannelAttachments(activeChannel.value)
      }
    }
  }
}

function startPollingFallback(channelId: string) {
  if (pollTimer) clearInterval(pollTimer)
  streamStatus.value = dataSource.value === 'live' ? 'polling' : 'preview'
  if (dataSource.value !== 'live') return

  pollTimer = setInterval(async () => {
    try {
      const res = await $fetch<{
        data_source: 'live' | 'preview'
        events: OpsRealtimeEvent[]
        latest_seq: number
      }>('/api/operations/events', {
        query: { since_seq: lastEventSeq.value, channel_id: channelId, limit: 50 },
      })
      if (res.latest_seq > lastEventSeq.value) {
        lastEventSeq.value = res.latest_seq
      }
      for (const ev of res.events || []) {
        ingestRealtimeEvent(ev)
      }
    } catch {
      // Silent retry on next poll tick
    }
  }, 6000)
}

function connectRealtime(channelId: string) {
  stopRealtime()
  if (!import.meta.client || !channelId) return
  if (dataSource.value !== 'live') {
    streamStatus.value = 'preview'
    return
  }

  streamStatus.value = 'connecting'
  try {
    const es = new EventSource(
      `/api/operations/stream?channel_id=${encodeURIComponent(channelId)}&since_seq=${lastEventSeq.value}`,
    )
    activeEventSource = es

    es.onopen = () => {
      streamStatus.value = 'sse'
    }

    const handlePayload = (raw: MessageEvent) => {
      try {
        const parsed = JSON.parse(raw.data) as OpsRealtimeEvent
        ingestRealtimeEvent(parsed)
      } catch {
        // Ignore keepalive or malformed frame
      }
    }

    es.onmessage = handlePayload
    es.addEventListener('CHANNEL_MESSAGE_CREATED', handlePayload)
    es.addEventListener('JOB_CARD_CREATED', handlePayload)
    es.addEventListener('JOB_CARD_ASSIGNED', handlePayload)
    es.addEventListener('JOB_CARD_DELETED', handlePayload)
    es.addEventListener('JOB_CARD_STATUS_CHANGED', handlePayload)

    es.onerror = () => {
      es.close()
      activeEventSource = null
      startPollingFallback(channelId)
    }
  } catch {
    startPollingFallback(channelId)
  }
}

// --- Actions ---
function selectChannel(channel: OpsChatChannel) {
  activeChannelId.value = channel.channel_id
  replyToMessage.value = null
  jobCardFilter.value = ''
  router.replace({ query: { ...route.query, channel: formatChannelHandle(channel) } })
}

async function sendMessage() {
  const text = composerText.value.trim()
  const ch = activeChannel.value
  if (!text || !ch || sendingMessage.value) return

  sendingMessage.value = true
  try {
    const res = await $fetch<{
      data_source: 'live' | 'preview'
      message: OpsChatMessage
      channel: OpsChatChannel | null
    }>('/api/operations/messages', {
      method: 'POST',
      body: {
        channel_id: ch.channel_id,
        asset_id: ch.asset_id || undefined,
        job_card_id: jobCardFilter.value.trim() || ch.job_card_id || undefined,
        parent_message_id: replyToMessage.value?.message_id || undefined,
        message_kind: 'TEXT',
        body_text: text,
      },
    })
    composerText.value = ''
    replyToMessage.value = null
    if (res.message && !messages.value.some(m => m.message_id === res.message.message_id)) {
      messages.value.push(res.message)
      scrollThreadToBottom()
    }
    if (res.channel) {
      const idx = channelsData.value.findIndex(c => c.channel_id === res.channel!.channel_id)
      if (idx >= 0) channelsData.value[idx] = res.channel
    }
  } catch (err: any) {
    notify(err?.statusMessage || 'Could not send message', 'error')
  } finally {
    sendingMessage.value = false
  }
}

function openPhotoModal() {
  if (!activeChannel.value?.asset_id) {
    notify('Photo attachments require an asset-linked channel (#asset-*)', 'error')
    return
  }
  photoForm.file = null
  photoForm.previewUrl = ''
  photoForm.photo_tag = 'Before_Work'
  photoForm.visibility = 'Shared_Asset_Thread'
  photoForm.caption = ''
  photoForm.job_card_id = jobCardFilter.value.trim() || activeChannel.value.job_card_id || ''
  activeModal.value = 'photo'
}

function onPhotoFileSelected(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type)) {
    notify('Only JPEG, PNG, and WebP images are permitted', 'error')
    return
  }
  photoForm.file = file
  const reader = new FileReader()
  reader.onload = () => {
    photoForm.previewUrl = typeof reader.result === 'string' ? reader.result : ''
  }
  reader.readAsDataURL(file)
}

async function submitPhotoUpload() {
  const ch = activeChannel.value
  if (!ch?.asset_id || uploadingPhoto.value) return
  if (!photoForm.file && !photoForm.caption.trim()) {
    notify('Select an image file or enter a caption', 'error')
    return
  }

  uploadingPhoto.value = true
  try {
    const fd = new FormData()
    fd.append('asset_id', ch.asset_id)
    fd.append('photo_tag', photoForm.photo_tag)
    fd.append('visibility', photoForm.visibility)
    fd.append('caption', photoForm.caption.trim())
    fd.append('captured_at_device', new Date().toISOString())
    if (photoForm.job_card_id.trim()) fd.append('job_card_id', photoForm.job_card_id.trim())
    if (replyToMessage.value?.message_id) fd.append('parent_message_id', replyToMessage.value.message_id)
    if (photoForm.file) fd.append('file', photoForm.file, photoForm.file.name)

    const res = await $fetch<{
      data_source: 'live' | 'preview'
      attachment: OpsAttachmentRecord
      chat_message: OpsChatMessage
    }>('/api/operations/attachments', {
      method: 'POST',
      body: fd,
    })

    if (res.chat_message && !messages.value.some(m => m.message_id === res.chat_message.message_id)) {
      messages.value.push(res.chat_message)
      scrollThreadToBottom()
    }
    if (res.attachment && !attachments.value.some(a => a.attachment_id === res.attachment.attachment_id)) {
      attachments.value.unshift(res.attachment)
    }
    replyToMessage.value = null
    activeModal.value = null
    notify(`Uploaded ${formatPhotoTag(photoForm.photo_tag)} photo to ${formatChannelHandle(ch)}`, 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Photo upload failed', 'error')
  } finally {
    uploadingPhoto.value = false
  }
}

function openFollowUpModal() {
  if (!activeChannel.value?.asset_id) {
    notify('Follow-up call reminders require an asset channel (#asset-*)', 'error')
    return
  }
  followUpForm.contact_name = ''
  followUpForm.contact_phone = ''
  followUpForm.reason = ''
  followUpForm.due_at_local = ''
  followUpForm.assigned_to = 'Purveyor Support Desk'
  followUpForm.job_card_id = jobCardFilter.value.trim() || ''
  activeModal.value = 'followup'
}

async function submitFollowUpCall() {
  const ch = activeChannel.value
  if (!ch?.asset_id || submittingAction.value) return
  if (followUpForm.reason.trim().length < 3) {
    notify('Enter a follow-up call reason (min 3 characters)', 'error')
    return
  }
  submittingAction.value = true
  try {
    const dueIso = followUpForm.due_at_local ? new Date(followUpForm.due_at_local).toISOString() : undefined
    const res = await $fetch<{ message: OpsChatMessage }>('/api/operations/follow-up-call', {
      method: 'POST',
      body: {
        asset_id: ch.asset_id,
        job_card_id: followUpForm.job_card_id.trim() || undefined,
        contact_name: followUpForm.contact_name.trim() || 'Site Operator',
        contact_phone: followUpForm.contact_phone.trim() || undefined,
        reason: followUpForm.reason.trim(),
        due_at_utc: dueIso,
        assigned_to: followUpForm.assigned_to.trim() || 'Purveyor Support Desk',
      },
    })
    if (res.message && !messages.value.some(m => m.message_id === res.message.message_id)) {
      messages.value.push(res.message)
      scrollThreadToBottom()
    }
    activeModal.value = null
    notify('Follow-up call reminder posted to channel & synced with Calendar', 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to create follow-up reminder', 'error')
  } finally {
    submittingAction.value = false
  }
}

function openInventoryModal() {
  if (!activeChannel.value?.asset_id) {
    notify('Inventory part requests require an asset channel (#asset-*)', 'error')
    return
  }
  inventoryForm.job_card_id = jobCardFilter.value.trim() || channelJobCards.value[0] || `JC-${Date.now().toString().slice(-4)}`
  inventoryForm.item_name = ''
  inventoryForm.erpnext_item_code = ''
  inventoryForm.requested_qty = 1
  inventoryForm.uom = 'Nos'
  inventoryForm.unit_rate_hint = 0
  inventoryForm.urgency = 'Immediate_On_Site'
  inventoryForm.fulfillment_mode = 'Tech_Pickup'
  inventoryForm.notes = ''
  activeModal.value = 'inventory'
}

async function submitInventoryRequest() {
  const ch = activeChannel.value
  if (!ch?.asset_id || submittingAction.value) return
  if (!inventoryForm.item_name.trim()) {
    notify('Enter the spare part or consumable name', 'error')
    return
  }

  submittingAction.value = true
  try {
    const res = await $fetch<{ chat_message: OpsChatMessage }>('/api/operations/inventory-requests', {
      method: 'POST',
      body: {
        asset_id: ch.asset_id,
        job_card_id: inventoryForm.job_card_id.trim() || `JC-${Date.now().toString().slice(-4)}`,
        urgency: inventoryForm.urgency,
        fulfillment_mode: inventoryForm.fulfillment_mode,
        notes: inventoryForm.notes.trim(),
        lines: [
          {
            erpnext_item_code: inventoryForm.erpnext_item_code.trim() || undefined,
            item_name: inventoryForm.item_name.trim(),
            requested_qty: Number(inventoryForm.requested_qty) || 1,
            uom: inventoryForm.uom.trim() || 'Nos',
            unit_rate_hint: Number(inventoryForm.unit_rate_hint) || 0,
            coverage_hint: 'Billable',
          },
        ],
      },
    })
    if (res.chat_message && !messages.value.some(m => m.message_id === res.chat_message.message_id)) {
      messages.value.push(res.chat_message)
      scrollThreadToBottom()
    }
    activeModal.value = null
    notify('Inventory request posted & Inventory Manager notified', 'success')
  } catch (err: any) {
    notify(err?.statusMessage || 'Failed to post inventory request', 'error')
  } finally {
    submittingAction.value = false
  }
}

async function decideInventoryCard(msg: OpsChatMessage, action: 'Approve' | 'Reject') {
  const requestId = String(msg.structured_payload?.request_id || '')
  if (!requestId || busyDecisionId.value) return

  busyDecisionId.value = requestId
  try {
    const res = await $fetch<{
      request: Record<string, any>
      chat_message: OpsChatMessage
    }>(`/api/operations/inventory-requests/${encodeURIComponent(requestId)}/decision`, {
      method: 'POST',
      body: {
        action,
        review_notes: action === 'Approve' ? 'Approved from Operations Workspace' : 'Rejected from Operations Workspace',
        channel_id: msg.channel_id,
        asset_id: msg.asset_id,
        job_card_id: msg.job_card_id,
        parent_message_id: msg.message_id,
      },
    })
    // Update the original card status inline + append decision card
    msg.structured_payload = {
      ...msg.structured_payload,
      status: res.request?.status || (action === 'Approve' ? 'Approved' : 'Rejected'),
      erpnext_material_request_id: res.request?.erpnext_material_request_id || msg.structured_payload?.erpnext_material_request_id,
    }
    if (res.chat_message && !messages.value.some(m => m.message_id === res.chat_message.message_id)) {
      messages.value.push(res.chat_message)
      scrollThreadToBottom()
    }
    notify(
      action === 'Approve'
        ? `Approved ${requestId}${res.request?.erpnext_material_request_id ? ` (${res.request.erpnext_material_request_id})` : ''}`
        : `Rejected ${requestId}`,
      action === 'Approve' ? 'success' : 'info',
    )
  } catch (err: any) {
    notify(err?.statusMessage || 'Inventory decision failed', 'error')
  } finally {
    busyDecisionId.value = null
  }
}

function openJobDispatchModal(prefillNote = '') {
  jobDispatchForm.service_type = 'Quarterly Service'
  jobDispatchForm.assigned_technician = defaultTechnicianId.value || jobDispatchForm.assigned_technician
  jobDispatchForm.work_description = prefillNote
  jobDispatchForm.estimated_hours = 2
  jobDispatchForm.hourly_labor_rate = 3500
  jobDispatchForm.transport_amount = 4500
  activeModal.value = 'job'
}

async function submitQuickJobDispatch() {
  const ch = activeChannel.value
  if (!ch || submittingAction.value) return

  submittingAction.value = true
  try {
    const jobCardNo = `JC-${new Date().getFullYear()}-${Math.floor(1000 + Math.random() * 9000)}`
    const res = await $fetch<Record<string, any>>('/api/job-cards/dispatch', {
      method: 'POST',
      body: {
        job_card_no: jobCardNo,
        asset_id: ch.asset_id || undefined,
        site_name: ch.site_name,
        system_type: ch.system_type,
        service_type: jobDispatchForm.service_type,
        assigned_technician: jobDispatchForm.assigned_technician,
        assigned_technicians: [jobDispatchForm.assigned_technician],
        estimated_active_hours: Number(jobDispatchForm.estimated_hours) || 2,
        billing_config: {
          hourly_labor_rate: Number(jobDispatchForm.hourly_labor_rate) || 3500,
          technician_count: 1,
          technician_multiplier: 1,
          include_break_in_billing: false,
          transport_zone_ref: 'Standard Nairobi/Regional',
          transport_min_amount: 0,
          transport_max_amount: 50000,
          transport_billed_amount: Number(jobDispatchForm.transport_amount) || 0,
        },
        work_done_items: jobDispatchForm.work_description.trim()
          ? [
              {
                description: jobDispatchForm.work_description.trim(),
                category: 'Preventive',
                service_item_code: 'SVC-FIELD',
                qty: 1,
                work_item_rate: 0,
                is_billable: true,
                coverage_reason: 'Billable',
              },
            ]
          : [],
        parts_used: [],
      },
    })
    activeModal.value = null
    const dispatchedNo = res?.job_card?.job_card_no || jobCardNo
    const grandTotal = res?.job_card?.cost_breakdown?.grand_total ?? res?.job_card?.cost_breakdown?.grandTotal
    notify(
      `Dispatched ${dispatchedNo} to ${jobDispatchForm.assigned_technician}${grandTotal ? ` (${formatOpsKes(grandTotal)})` : ''}`,
      'success',
    )
    if (dataSource.value === 'live') {
      await loadMessages(ch.channel_id)
    } else {
      messages.value.push({
        message_id: `msg-jc-${Date.now()}`,
        idempotency_key: `local-jc-${Date.now()}`,
        channel_id: ch.channel_id,
        asset_id: ch.asset_id,
        job_card_id: res?.job_card?.id || dispatchedNo,
        parent_message_id: null,
        sender_type: 'ENGINE_PROGRAM',
        sender_id: 'purveyor_engine',
        sender_name: 'Purveyor Engine',
        sender_role_badge: 'Engine',
        message_kind: 'JOB_CARD_EVENT',
        body_text: `${jobDispatchForm.service_type} Job Card ${dispatchedNo} dispatched to ${jobDispatchForm.assigned_technician}. ${jobDispatchForm.work_description}`.trim(),
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: {
          job_card_no: dispatchedNo,
          status: 'Assigned',
          grand_total: grandTotal || 0,
        },
        occurred_at_device: new Date().toISOString(),
        monotonic_elapsed_ms: 0,
        server_received_at: new Date().toISOString(),
        sync_status: 'Synced',
      })
      scrollThreadToBottom()
    }
  } catch (err: any) {
    notify(err?.statusMessage || 'Job card dispatch failed', 'error')
  } finally {
    submittingAction.value = false
  }
}

function openLightboxFromMessage(msg: OpsChatMessage) {
  const src = resolveMessagePhotoSrc(msg, dataSource.value)
  if (!src) return
  lightboxAttachment.value = {
    url: src,
    caption: String(msg.structured_payload?.caption || msg.body_text || 'Channel photo'),
    photoTag: String(msg.structured_payload?.photo_tag || 'General'),
    visibility: String(msg.structured_payload?.visibility || 'Shared_Asset_Thread'),
    uploadedBy: `${msg.sender_name} (${msg.sender_role_badge})`,
    capturedAt: msg.occurred_at_device || msg.server_received_at,
    fileSizeBytes: Number(msg.structured_payload?.file_size_bytes || 0),
    jobCardId: msg.job_card_id,
  }
}

function openLightboxFromAttachment(att: OpsAttachmentRecord) {
  lightboxAttachment.value = {
    url: resolveAttachmentPreviewUrl(att, dataSource.value),
    caption: att.caption || `${formatPhotoTag(att.photo_tag)} photo`,
    photoTag: att.photo_tag,
    visibility: att.visibility,
    uploadedBy: `${att.uploaded_by_name || att.uploaded_by_id || 'Ops'} (${att.uploaded_by_role})`,
    capturedAt: att.captured_at_device || att.server_received_at,
    fileSizeBytes: Number(att.file_size_bytes || 0),
    jobCardId: att.job_card_id,
  }
}

function formatBytes(bytes: number): string {
  if (!bytes) return 'Metadata only'
  if (bytes >= 1_000_000) return `${(bytes / 1_000_000).toFixed(1)} MB`
  return `${Math.max(1, Math.round(bytes / 1000))} KB`
}

function kindIcon(kind: string): string {
  switch (kind) {
    case 'PHOTO_NOTE':
      return 'i-lucide-camera'
    case 'JOB_CARD_EVENT':
      return 'i-lucide-clipboard-check'
    case 'FILTER_CHANGE_ALERT':
    case 'ANOMALY_ALERT':
      return 'i-lucide-triangle-alert'
    case 'FOLLOW_UP_CALL_CARD':
      return 'i-lucide-phone-call'
    case 'INVENTORY_REQUEST_CARD':
      return 'i-lucide-package-search'
    case 'VOLUME_CAPTURE_CARD':
    case 'BACKWASH_OR_HEAD_CARD':
      return 'i-lucide-gauge'
    case 'ASSET_COMMISSIONED_CARD':
      return 'i-lucide-sparkles'
    default:
      return 'i-lucide-message-square'
  }
}

function senderAvatarClass(badge: string): string {
  switch (badge) {
    case 'Engine':
      return 'bg-[#0B5E8A] text-white ring-1 ring-[#0B5E8A]/30'
    case 'Admin':
      return 'bg-[#14B5C4] text-white ring-1 ring-[#0B5E8A]/30'
    case 'Tech':
      return 'bg-[#B81122] text-white ring-1 ring-[#B81122]/30'
    case 'Inventory':
      return 'bg-[#0B5E8A] text-white ring-1 ring-[#14B5C4]/30'
    default:
      return 'bg-neutral-900 text-white dark:bg-neutral-200 dark:text-neutral-950'
  }
}

function textBubbleClass(badge: string): string {
  switch (badge) {
    case 'Admin':
      return 'border-emerald-500/35 bg-[#E6F7E8]/80 text-[#1A1E24] dark:border-emerald-500/30 dark:bg-emerald-950/35 dark:text-neutral-100'
    case 'Tech':
      return 'border-[#B81122]/25 bg-[#F9D3D8]/55 text-[#1A1E24] dark:border-rose-500/30 dark:bg-rose-950/30 dark:text-neutral-100'
    case 'Inventory':
      return 'border-[#14B5C4]/40 bg-[#DEF7FA]/70 text-[#06354F] dark:border-cyan-500/30 dark:bg-cyan-950/30 dark:text-neutral-100'
    default:
      return 'border-default bg-default text-highlighted dark:bg-elevated/40'
  }
}

function structuredCardClass(kind: string): string {
  switch (kind) {
    case 'FILTER_CHANGE_ALERT':
    case 'ANOMALY_ALERT':
      return 'border-[#B81122]/35 border-l-4 border-l-[#B81122] bg-[#FDE8EB]/85 dark:border-rose-500/40 dark:border-l-[#B81122] dark:bg-rose-950/35'
    case 'JOB_CARD_EVENT':
    case 'ASSET_COMMISSIONED_CARD':
      return 'border-[#0B5E8A]/30 border-l-4 border-l-[#0B5E8A] bg-default dark:border-blue-500/35 dark:border-l-[#14B5C4] dark:bg-elevated/40'
    case 'FOLLOW_UP_CALL_CARD':
    case 'INVENTORY_REQUEST_CARD':
    case 'VOLUME_CAPTURE_CARD':
    case 'BACKWASH_OR_HEAD_CARD':
      return 'border-[#14B5C4]/45 border-l-4 border-l-[#14B5C4] bg-[#DEF7FA]/45 dark:border-cyan-500/35 dark:border-l-[#14B5C4] dark:bg-cyan-950/25'
    default:
      return 'border-default bg-default dark:bg-elevated/40'
  }
}

function structuredCardIconClass(kind: string): string {
  switch (kind) {
    case 'FILTER_CHANGE_ALERT':
    case 'ANOMALY_ALERT':
      return 'text-[#B81122] dark:text-rose-400'
    case 'JOB_CARD_EVENT':
    case 'ASSET_COMMISSIONED_CARD':
      return 'text-[#0B5E8A] dark:text-[#14B5C4]'
    default:
      return 'text-[#0B5E8A] dark:text-[#14B5C4]'
  }
}

function parentMessageSummary(parentId: string | null): OpsChatMessage | undefined {
  if (!parentId) return undefined
  return messages.value.find(m => m.message_id === parentId)
}

// --- Watchers & Lifecycle ---
watch(
  activeChannelId,
  async (newId) => {
    if (!newId) return
    const ch = channelsData.value.find(c => c.channel_id === newId) || null
    await Promise.all([
      loadMessages(newId),
      loadChannelAttachments(ch),
      loadAssetHealth(ch?.asset_id || null),
    ])
    connectRealtime(newId)
  },
)

watch(jobCardFilter, () => {
  if (activeChannelId.value) {
    loadMessages(activeChannelId.value)
  }
})

watch(
  () => route.query.channel,
  (val) => {
    const found = matchChannelParam(val)
    if (found && found.channel_id !== activeChannelId.value) {
      activeChannelId.value = found.channel_id
    }
  },
)

onMounted(async () => {
  await loadChannels(false)
})

onBeforeUnmount(() => {
  stopRealtime()
  if (toastTimer) clearTimeout(toastTimer)
})
</script>

<template>
  <div class="p-2 md:p-4">
    <div class="flex h-[calc(100vh-5.75rem)] min-h-[680px] flex-col overflow-hidden rounded-2xl border border-default bg-default shadow-sm lg:flex-row">
      <!-- Left Sidebar: Live Asset & Standalone Job Channels -->
      <aside class="flex w-full shrink-0 flex-col border-b border-default bg-default p-4 dark:bg-elevated/25 lg:w-80 lg:border-b-0 lg:border-r">
        <div class="mb-3 flex items-center justify-between gap-2">
          <div>
            <p class="text-[11px] font-bold uppercase tracking-widest text-[#0B5E8A] dark:text-[#14B5C4]">
              Purveyor Ops Chat
            </p>
            <h1 class="text-lg font-bold text-highlighted">Live Channels</h1>
          </div>
          <div class="flex items-center gap-1.5">
            <UButton
              size="xs"
              variant="ghost"
              color="neutral"
              icon="i-lucide-refresh-cw"
              :loading="channelsLoading"
              title="Refresh channels"
              @click="loadChannels(true)"
            />
            <UButton
              size="xs"
              variant="soft"
              color="info"
              icon="i-lucide-plus"
              to="/asset-builder"
            >
              Asset
            </UButton>
          </div>
        </div>

        <div class="mb-3 flex flex-wrap items-center gap-1.5">
          <UBadge
            size="xs"
            :color="dataSource === 'live' ? 'success' : 'warning'"
            variant="subtle"
          >
            {{ dataSource === 'live' ? 'Live FastAPI' : 'KES Preview' }}
          </UBadge>
          <span
            class="inline-flex items-center gap-1.5 rounded-full px-2 py-0.5 text-[11px] font-semibold"
            :class="
              streamStatus === 'sse'
                ? 'bg-[#DEF7FA] text-[#0B5E8A] dark:bg-cyan-950/60 dark:text-[#14B5C4]'
                : streamStatus === 'polling'
                  ? 'bg-amber-500/15 text-amber-700 dark:text-amber-300'
                  : 'bg-elevated text-muted'
            "
          >
            <span
              class="h-1.5 w-1.5 rounded-full"
              :class="
                streamStatus === 'sse'
                  ? 'bg-[#14B5C4] animate-pulse'
                  : streamStatus === 'polling'
                    ? 'bg-amber-500'
                    : 'bg-neutral-400'
              "
            />
            {{
              streamStatus === 'sse'
                ? 'SSE Live'
                : streamStatus === 'polling'
                  ? 'Live Polling'
                  : streamStatus === 'connecting'
                    ? 'Connecting...'
                    : 'Offline Demo'
            }}
          </span>
          <span class="ml-auto text-[11px] font-medium text-muted">{{ filteredChannels.length }} channels</span>
        </div>

        <UInput
          v-model="query"
          icon="i-lucide-search"
          placeholder="Search #asset, #job, client..."
          size="sm"
          class="mb-2.5"
        />

        <div class="mb-3 grid grid-cols-2 gap-2">
          <USelect
            v-model="scopeFilter"
            size="xs"
            :items="[
              { label: 'All Scopes', value: 'ALL' },
              { label: 'Asset (#asset-*)', value: 'ASSET' },
              { label: 'Job (#job-*)', value: 'JOB_CARD' },
            ]"
            value-key="value"
          />
          <USelect v-model="systemFilter" size="xs" :items="systemTypes" />
        </div>

        <div class="flex-1 space-y-2 overflow-y-auto pr-1">
          <button
            v-for="ch in filteredChannels"
            :key="ch.channel_id"
            class="w-full rounded-xl border p-3 text-left transition"
            :class="
              activeChannel?.channel_id === ch.channel_id
                ? 'border-[#14B5C4] border-l-4 border-l-[#14B5C4] bg-[#DEF7FA]/85 shadow-xs dark:border-[#14B5C4]/70 dark:border-l-[#14B5C4] dark:bg-[#14B5C4]/15'
                : 'border-default bg-default hover:border-[#14B5C4]/50 hover:bg-elevated/60 dark:bg-default/50 dark:hover:bg-elevated/50'
            "
            @click="selectChannel(ch)"
          >
            <div class="flex items-center justify-between gap-2">
              <span
                class="truncate text-sm font-bold"
                :class="
                  activeChannel?.channel_id === ch.channel_id
                    ? 'text-[#06354F] dark:text-white'
                    : 'text-highlighted'
                "
              >
                {{ formatChannelHandle(ch) }}
              </span>
              <span
                v-if="ch.unread_alert_count > 0"
                class="inline-flex h-5 min-w-5 items-center justify-center rounded-full bg-[#B81122] px-1.5 text-[11px] font-bold text-white shadow-xs"
              >
                {{ ch.unread_alert_count }}
              </span>
              <span
                v-else
                class="h-2 w-2 shrink-0 rounded-full"
                :class="ch.channel_scope === 'JOB_CARD' ? 'bg-[#0B5E8A] dark:bg-blue-400' : 'bg-[#14B5C4]'"
              />
            </div>
            <p
              class="mt-1 truncate text-xs"
              :class="
                activeChannel?.channel_id === ch.channel_id
                  ? 'text-[#0B5E8A] dark:text-cyan-200'
                  : 'text-muted'
              "
            >
              {{ ch.site_name || ch.asset_id || ch.job_card_no }}
            </p>
            <div class="mt-2 flex items-center justify-between gap-2">
              <span
                class="inline-flex items-center rounded-md px-2 py-0.5 text-[10px] font-semibold"
                :class="
                  ch.channel_scope === 'JOB_CARD'
                    ? 'bg-[#F9D3D8]/75 text-[#1A1E24] dark:bg-rose-950/60 dark:text-rose-200'
                    : 'bg-[#0B5E8A]/10 text-[#0B5E8A] dark:bg-blue-950/60 dark:text-cyan-300'
                "
              >
                {{ ch.channel_scope === 'JOB_CARD' ? 'Standalone Job' : ch.system_type }}
              </span>
              <span class="text-[11px] text-muted">
                {{ ch.last_message_at ? formatOpsTimestamp(ch.last_message_at) : 'New' }}
              </span>
            </div>
          </button>

          <div
            v-if="!channelsLoading && filteredChannels.length === 0"
            class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted"
          >
            No channels match your filters.
          </div>
        </div>
      </aside>

      <!-- Center Pane: Channel Thread & Action Cards -->
      <main class="flex min-w-0 flex-1 flex-col bg-elevated/35 dark:bg-default/60">
        <header v-if="activeChannel" class="border-b border-default bg-default px-4 py-3 shadow-2xs">
          <div class="flex flex-col justify-between gap-3 xl:flex-row xl:items-center">
            <div class="min-w-0">
              <div class="flex flex-wrap items-center gap-2">
                <span
                  class="h-2.5 w-2.5 shrink-0 rounded-full"
                  :class="activeChannel.channel_scope === 'JOB_CARD' ? 'bg-[#B81122]' : 'bg-[#14B5C4]'"
                />
                <h2 class="truncate text-base font-bold text-highlighted">
                  {{ formatChannelHandle(activeChannel) }}
                </h2>
                <span
                  class="inline-flex items-center rounded-full px-2.5 py-0.5 text-[11px] font-semibold"
                  :class="
                    activeChannel.channel_scope === 'JOB_CARD'
                      ? 'bg-[#FDE8EB] text-[#B81122] dark:bg-rose-950/60 dark:text-rose-300'
                      : 'bg-[#DEF7FA] text-[#0B5E8A] dark:bg-cyan-950/60 dark:text-[#14B5C4]'
                  "
                >
                  {{ activeChannel.channel_scope === 'JOB_CARD' ? 'Job Card Thread' : 'Asset Thread' }}
                </span>
                <UBadge v-if="activeChannel.asset_id" size="xs" color="neutral" variant="soft">
                  {{ activeChannel.asset_id }}
                </UBadge>
              </div>
              <p class="mt-0.5 truncate text-xs text-muted">
                {{ activeChannel.site_name }} · {{ activeChannel.system_type }}
              </p>
            </div>

            <div class="flex flex-wrap items-center gap-2">
              <USelect
                v-if="channelJobCards.length > 0"
                v-model="jobCardFilter"
                size="xs"
                class="w-40"
                :items="[
                  { label: 'All Thread Messages', value: '' },
                  ...channelJobCards.map(id => ({ label: `Job ${id}`, value: id })),
                ]"
                value-key="value"
              />
              <UButton
                v-if="activeChannel.asset_id"
                size="xs"
                variant="outline"
                color="neutral"
                icon="i-lucide-activity"
                class="border-[#0B5E8A]/30 text-[#0B5E8A] hover:bg-[#0B5E8A]/10 dark:border-[#14B5C4]/40 dark:text-[#14B5C4]"
                :to="`/analytics?assetId=${encodeURIComponent(activeChannel.asset_id)}`"
              >
                Deep Dive
              </UButton>
              <UButton
                size="xs"
                variant="soft"
                :color="drawerOpen ? 'info' : 'neutral'"
                icon="i-lucide-panel-right"
                @click="drawerOpen = !drawerOpen"
              >
                Health &amp; Media ({{ attachments.length }})
              </UButton>
            </div>
          </div>
        </header>

        <!-- Messages Feed -->
        <div ref="messageThreadRef" class="flex-1 space-y-4 overflow-y-auto p-4 md:p-5">
          <div v-if="messagesLoading && messages.length === 0" class="py-12 text-center text-sm text-muted">
            Loading channel history...
          </div>

          <div
            v-else-if="messages.length === 0"
            class="rounded-2xl border border-dashed border-default bg-default p-10 text-center"
          >
            <UIcon name="i-lucide-messages-square" class="mx-auto mb-2 size-8 text-[#14B5C4]" />
            <p class="text-sm font-semibold text-highlighted">No messages in this channel yet</p>
            <p class="mt-1 text-xs text-muted">
              Send a note, attach a tagged site photo, schedule a follow-up call, or dispatch a job card below.
            </p>
          </div>

          <div v-for="msg in messages" :key="msg.message_id" class="group flex gap-3">
            <div
              class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full text-xs font-bold shadow-2xs"
              :class="senderAvatarClass(msg.sender_role_badge)"
            >
              {{ (msg.sender_name || 'OP').slice(0, 2).toUpperCase() }}
            </div>

            <div class="min-w-0 flex-1">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-sm font-bold text-highlighted">{{ msg.sender_name }}</span>
                <UBadge size="xs" variant="subtle" color="neutral">{{ msg.sender_role_badge }}</UBadge>
                <span class="text-xs text-muted">
                  {{ formatOpsTimestamp(msg.occurred_at_device || msg.server_received_at) }}
                </span>
                <UBadge
                  v-if="msg.job_card_id"
                  size="xs"
                  color="info"
                  variant="soft"
                >
                  {{ msg.job_card_id }}
                </UBadge>
                <UBadge
                  v-if="msg.sync_status && msg.sync_status !== 'Synced'"
                  size="xs"
                  color="warning"
                  variant="subtle"
                >
                  {{ msg.sync_status.replaceAll('_', ' ') }}
                </UBadge>
                <button
                  class="ml-auto hidden text-xs font-semibold text-[#0B5E8A] hover:underline group-hover:inline-flex dark:text-[#14B5C4]"
                  @click="replyToMessage = msg"
                >
                  Reply
                </button>
              </div>

              <!-- Threaded reply quote -->
              <div
                v-if="msg.parent_message_id"
                class="mt-1.5 rounded-r-lg border-l-2 border-[#14B5C4] bg-[#DEF7FA]/50 px-2.5 py-1 text-xs text-muted dark:bg-cyan-950/30"
              >
                Replying to
                <span class="font-semibold text-highlighted">
                  {{ parentMessageSummary(msg.parent_message_id)?.sender_name || msg.parent_message_id }}
                </span>
                <span v-if="parentMessageSummary(msg.parent_message_id)">
                  : {{ parentMessageSummary(msg.parent_message_id)?.body_text.slice(0, 90) }}
                </span>
              </div>

              <!-- Plain Text Message (Role-coded like Android AssetChatScreens) -->
              <div
                v-if="msg.message_kind === 'TEXT'"
                class="mt-1.5 inline-block max-w-2xl rounded-xl border px-3.5 py-2.5 text-sm shadow-2xs"
                :class="textBubbleClass(msg.sender_role_badge)"
              >
                <p class="whitespace-pre-wrap leading-relaxed">{{ msg.body_text }}</p>
              </div>

              <!-- Photo Attachment Card (Mint-accented like Android Photo cards) -->
              <div
                v-else-if="msg.message_kind === 'PHOTO_NOTE'"
                class="mt-2 max-w-xl rounded-xl border border-emerald-500/35 bg-[#E6F7E8]/60 p-3 shadow-2xs dark:border-emerald-500/30 dark:bg-emerald-950/25"
              >
                <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
                  <div class="flex items-center gap-1.5 text-xs font-bold text-[#0B5E8A] dark:text-[#14B5C4]">
                    <UIcon name="i-lucide-camera" class="size-4" />
                    <span>{{ formatPhotoTag(msg.structured_payload?.photo_tag) }}</span>
                  </div>
                  <div class="flex items-center gap-1.5">
                    <UBadge
                      size="xs"
                      :color="msg.structured_payload?.visibility === 'Internal_Ops_Only' ? 'warning' : 'success'"
                      variant="subtle"
                    >
                      {{
                        msg.structured_payload?.visibility === 'Internal_Ops_Only'
                          ? 'Internal Ops Only'
                          : 'Shared Asset Thread'
                      }}
                    </UBadge>
                    <span class="text-[11px] text-muted">
                      {{ formatBytes(Number(msg.structured_payload?.file_size_bytes || 0)) }}
                    </span>
                  </div>
                </div>

                <video
                  v-if="resolveMessagePhotoSrc(msg, dataSource) && isVideoMessage(msg)"
                  :src="resolveMessagePhotoSrc(msg, dataSource) || ''"
                  controls
                  playsinline
                  preload="metadata"
                  class="max-h-72 w-full rounded-[10px] border border-default bg-black"
                />
                <button
                  v-else-if="resolveMessagePhotoSrc(msg, dataSource)"
                  type="button"
                  class="block w-full overflow-hidden rounded-[10px] border border-default bg-elevated"
                  @click="openLightboxFromMessage(msg)"
                >
                  <img
                    :src="resolveMessagePhotoSrc(msg, dataSource) || ''"
                    :alt="msg.body_text"
                    class="max-h-64 w-full object-cover transition hover:opacity-95"
                  />
                </button>

                <p class="mt-2 text-sm text-highlighted">{{ msg.body_text }}</p>
              </div>

              <!-- Structured Operational Card (Job Card, Inventory, Alert, Follow-Up, Volume, Commissioned) -->
              <div
                v-else
                class="mt-2 max-w-2xl rounded-xl border p-3.5 shadow-2xs"
                :class="structuredCardClass(msg.message_kind)"
              >
                <div class="flex flex-wrap items-start justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <UIcon
                      :name="kindIcon(msg.message_kind)"
                      class="size-4"
                      :class="structuredCardIconClass(msg.message_kind)"
                    />
                    <span class="text-xs font-bold uppercase tracking-wider text-highlighted">
                      {{ formatMessageKindLabel(msg.message_kind) }}
                    </span>
                  </div>
                  <div class="flex flex-wrap items-center gap-1.5">
                    <UBadge
                      v-if="msg.structured_payload?.grand_total || msg.structured_payload?.billable_total"
                      size="xs"
                      color="success"
                      variant="subtle"
                    >
                      {{ formatOpsKes(msg.structured_payload?.grand_total || msg.structured_payload?.billable_total) }}
                    </UBadge>
                    <UBadge
                      v-if="msg.structured_payload?.status"
                      size="xs"
                      :color="
                        String(msg.structured_payload.status).includes('Reject') ||
                        String(msg.structured_payload.status).includes('DUE')
                          ? 'error'
                          : String(msg.structured_payload.status).includes('Pending') ||
                              String(msg.structured_payload.status).includes('WARN')
                            ? 'warning'
                            : 'success'
                      "
                      variant="subtle"
                    >
                      {{ String(msg.structured_payload.status).replaceAll('_', ' ') }}
                    </UBadge>
                  </div>
                </div>

                <p class="mt-2 text-sm leading-relaxed text-toned">{{ msg.body_text }}</p>

                <!-- Optional inline meter photo or work-done photo/video clip -->
                <video
                  v-if="msg.message_kind === 'WORK_DONE_PHOTO_COMPLETED' && resolveMessagePhotoSrc(msg, dataSource) && isVideoMessage(msg)"
                  :src="resolveMessagePhotoSrc(msg, dataSource) || ''"
                  controls
                  playsinline
                  preload="metadata"
                  class="mt-2 max-h-72 w-full rounded-[10px] border border-default bg-black"
                />
                <button
                  v-else-if="(msg.message_kind === 'VOLUME_CAPTURE_CARD' || msg.message_kind === 'WORK_DONE_PHOTO_COMPLETED') && resolveMessagePhotoSrc(msg, dataSource)"
                  type="button"
                  class="mt-2 block overflow-hidden rounded-[10px] border border-default"
                  @click="openLightboxFromMessage(msg)"
                >
                  <img
                    :src="resolveMessagePhotoSrc(msg, dataSource) || ''"
                    :alt="msg.body_text"
                    class="max-h-44 w-full object-cover"
                  />
                </button>

                <!-- Inventory Request Lines Detail -->
                <div
                  v-if="msg.message_kind === 'INVENTORY_REQUEST_CARD' && Array.isArray(msg.structured_payload?.lines)"
                  class="mt-2.5 space-y-1.5 rounded-lg border border-default bg-default/80 p-2.5 text-xs"
                >
                  <div
                    v-for="line in msg.structured_payload.lines"
                    :key="line.line_id || line.item_name"
                    class="flex flex-wrap items-center justify-between gap-2 text-toned"
                  >
                    <span>
                      <strong class="text-highlighted">{{ line.item_name }}</strong>
                      <span v-if="line.erpnext_item_code" class="ml-1 text-muted">({{ line.erpnext_item_code }})</span>
                    </span>
                    <span class="font-medium text-highlighted">
                      {{ line.requested_qty }} {{ line.uom || 'Nos' }}
                      <span v-if="line.unit_rate_hint" class="text-muted">
                        · {{ formatOpsKes(line.unit_rate_hint) }}
                      </span>
                    </span>
                  </div>
                  <p v-if="msg.structured_payload?.erpnext_material_request_id" class="pt-1 font-semibold text-emerald-600 dark:text-emerald-400">
                    ERPNext Material Request: {{ msg.structured_payload.erpnext_material_request_id }}
                  </p>
                </div>

                <!-- Follow-Up Call Metadata -->
                <div
                  v-if="msg.message_kind === 'FOLLOW_UP_CALL_CARD'"
                  class="mt-2 flex flex-wrap gap-3 text-xs text-muted"
                >
                  <span v-if="msg.structured_payload?.contact_name">
                    Contact: <strong class="text-highlighted">{{ msg.structured_payload.contact_name }}</strong>
                  </span>
                  <span v-if="msg.structured_payload?.contact_phone">
                    Phone: <strong class="text-highlighted">{{ msg.structured_payload.contact_phone }}</strong>
                  </span>
                  <span v-if="msg.structured_payload?.assigned_to">
                    Owner: <strong class="text-highlighted">{{ msg.structured_payload.assigned_to }}</strong>
                  </span>
                </div>

                <!-- Card Quick Actions -->
                <div class="mt-3 flex flex-wrap gap-2">
                  <UButton
                    v-if="msg.message_kind === 'FILTER_CHANGE_ALERT' || msg.message_kind === 'ANOMALY_ALERT'"
                    size="xs"
                    icon="i-lucide-wrench"
                    class="bg-[#B81122] text-white hover:bg-[#8E0C19]"
                    @click="openJobDispatchModal(msg.body_text)"
                  >
                    Dispatch Replacement Job Card
                  </UButton>
                  <template
                    v-if="
                      msg.message_kind === 'INVENTORY_REQUEST_CARD' &&
                      msg.structured_payload?.request_id &&
                      msg.structured_payload?.status === 'Pending_Inventory_Approval'
                    "
                  >
                    <UButton
                      size="xs"
                      color="success"
                      icon="i-lucide-check"
                      :loading="busyDecisionId === msg.structured_payload.request_id"
                      @click="decideInventoryCard(msg, 'Approve')"
                    >
                      Approve &amp; Create ERPNext MR
                    </UButton>
                    <UButton
                      size="xs"
                      color="error"
                      variant="soft"
                      icon="i-lucide-x"
                      :loading="busyDecisionId === msg.structured_payload.request_id"
                      @click="decideInventoryCard(msg, 'Reject')"
                    >
                      Reject
                    </UButton>
                  </template>
                  <UBadge
                    v-if="
                      msg.message_kind === 'JOB_CARD_EVENT' &&
                      (msg.structured_payload?.deleted || msg.structured_payload?.status === 'Deleted')
                    "
                    color="error"
                    variant="subtle"
                    size="xs"
                  >
                    Job Card Deleted
                  </UBadge>
                  <UButton
                    v-else-if="msg.message_kind === 'JOB_CARD_EVENT'"
                    size="xs"
                    variant="outline"
                    color="neutral"
                    icon="i-lucide-external-link"
                    class="border-[#0B5E8A]/35 text-[#0B5E8A] hover:bg-[#0B5E8A]/10 dark:border-[#14B5C4]/40 dark:text-[#14B5C4]"
                    to="/job-cards"
                  >
                    Open Job Cards
                  </UButton>
                  <UButton
                    v-if="msg.message_kind === 'FOLLOW_UP_CALL_CARD'"
                    size="xs"
                    variant="soft"
                    color="info"
                    icon="i-lucide-calendar-days"
                    to="/calendar"
                  >
                    Open Operations Calendar
                  </UButton>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- Composer Footer (Matches Android Crimson Send CTA + Quick Action Strip) -->
        <footer class="border-t border-default bg-default p-3.5">
          <div
            v-if="replyToMessage"
            class="mb-2.5 flex items-center justify-between rounded-lg border border-[#14B5C4]/45 bg-[#DEF7FA]/70 px-3 py-1.5 text-xs dark:bg-cyan-950/40"
          >
            <span class="truncate text-[#06354F] dark:text-cyan-200">
              Replying to <strong>{{ replyToMessage.sender_name }}</strong>: {{ replyToMessage.body_text.slice(0, 80) }}
            </span>
            <UButton size="xs" variant="ghost" color="neutral" icon="i-lucide-x" @click="replyToMessage = null" />
          </div>

          <div class="flex items-center gap-2">
            <UInput
              v-model="composerText"
              :placeholder="activeChannel ? `Message ${formatChannelHandle(activeChannel)}...` : 'Select a channel...'"
              class="min-w-[180px] flex-1"
              size="md"
              :disabled="!activeChannel || sendingMessage"
              @keyup.enter="sendMessage"
            />
            <button
              type="button"
              class="inline-flex shrink-0 cursor-pointer items-center gap-1.5 rounded-lg bg-[#B81122] px-4 py-2 text-xs font-bold text-white shadow-xs transition hover:bg-[#8E0C19] disabled:cursor-not-allowed disabled:opacity-50"
              :disabled="!composerText.trim() || !activeChannel || sendingMessage"
              @click="sendMessage"
            >
              <UIcon name="i-lucide-send" class="size-3.5" />
              <span>{{ sendingMessage ? 'Sending...' : 'Send' }}</span>
            </button>
          </div>

          <div class="mt-2.5 flex flex-wrap items-center gap-1.5">
            <UButton
              icon="i-lucide-camera"
              size="xs"
              variant="outline"
              color="neutral"
              class="hover:border-[#14B5C4] hover:text-[#0B5E8A] dark:hover:text-[#14B5C4]"
              :disabled="!activeChannel?.asset_id"
              title="Upload tagged site photo or internal receipt"
              @click="openPhotoModal"
            >
              Photo
            </UButton>
            <UButton
              icon="i-lucide-phone-call"
              size="xs"
              variant="outline"
              color="neutral"
              class="hover:border-[#14B5C4] hover:text-[#0B5E8A] dark:hover:text-[#14B5C4]"
              :disabled="!activeChannel?.asset_id"
              @click="openFollowUpModal"
            >
              Follow-Up
            </UButton>
            <UButton
              icon="i-lucide-package-plus"
              size="xs"
              variant="outline"
              color="neutral"
              class="hover:border-[#14B5C4] hover:text-[#0B5E8A] dark:hover:text-[#14B5C4]"
              :disabled="!activeChannel?.asset_id"
              @click="openInventoryModal"
            >
              Inventory
            </UButton>
            <UButton
              icon="i-lucide-clipboard-plus"
              size="xs"
              variant="outline"
              color="neutral"
              class="border-[#0B5E8A]/35 text-[#0B5E8A] hover:bg-[#0B5E8A]/10 dark:border-[#14B5C4]/40 dark:text-[#14B5C4]"
              :disabled="!activeChannel"
              @click="openJobDispatchModal()"
            >
              Job Card
            </UButton>
          </div>
        </footer>
      </main>

      <!-- Right Drawer: Live Asset Health & Channel Attachments Gallery -->
      <aside
        v-if="drawerOpen"
        class="flex w-full shrink-0 flex-col overflow-hidden border-t border-default bg-default dark:bg-elevated/25 lg:w-80 lg:border-l lg:border-t-0 xl:w-96"
      >
        <div class="flex gap-1 border-b border-default bg-elevated/40 p-2">
          <button
            class="flex-1 cursor-pointer rounded-lg px-3 py-1.5 text-xs font-bold transition"
            :class="
              drawerTab === 'health'
                ? 'bg-[#14B5C4] text-white shadow-2xs'
                : 'text-muted hover:bg-default hover:text-highlighted'
            "
            @click="drawerTab = 'health'"
          >
            Asset Health
          </button>
          <button
            class="flex-1 cursor-pointer rounded-lg px-3 py-1.5 text-xs font-bold transition"
            :class="
              drawerTab === 'attachments'
                ? 'bg-[#14B5C4] text-white shadow-2xs'
                : 'text-muted hover:bg-default hover:text-highlighted'
            "
            @click="drawerTab = 'attachments'"
          >
            Attachments ({{ attachments.length }})
          </button>
        </div>

        <!-- Tab 1: Live Single-Asset Health -->
        <div v-if="drawerTab === 'health'" class="flex-1 space-y-4 overflow-y-auto p-4">
          <div v-if="!activeChannel?.asset_id" class="rounded-xl border border-default bg-elevated/40 p-4 text-xs text-muted">
            This is a standalone Job Card channel (<strong class="text-highlighted">{{ activeChannel?.job_card_no }}</strong>) without a linked commissioned asset.
          </div>

          <div v-else-if="assetAnalyticsLoading" class="py-8 text-center text-xs text-muted">
            Loading live asset telemetry...
          </div>

          <template v-else-if="assetAnalytics?.selected_asset">
            <!-- Consumable / Filter RUL Bars -->
            <div class="rounded-xl border border-default bg-default p-3.5 shadow-2xs dark:bg-elevated/30">
              <div class="mb-2.5 flex items-center justify-between">
                <p class="text-[11px] font-bold uppercase tracking-wider text-muted">
                  Filter &amp; Consumable Life
                </p>
                <UBadge size="xs" variant="subtle" :color="assetAnalytics.data_source === 'live' ? 'success' : 'warning'">
                  {{ assetAnalytics.data_source === 'live' ? 'Live' : 'Preview' }}
                </UBadge>
              </div>
              <div
                v-if="assetAnalytics.filter_units.length === 0"
                class="rounded-lg border border-dashed border-default p-3 text-xs text-muted"
              >
                No tracked filter units registered yet.
              </div>
              <div v-for="unit in assetAnalytics.filter_units" :key="unit.unit_id" class="mb-3 last:mb-0">
                <div class="mb-1 flex items-center justify-between text-xs">
                  <span class="truncate pr-2 font-medium text-highlighted">{{ unit.unit_name }}</span>
                  <span
                    class="shrink-0 font-bold"
                    :class="
                      unit.consumed_pct >= 85
                        ? 'text-[#B81122] dark:text-rose-400'
                        : unit.consumed_pct >= 65
                          ? 'text-amber-600 dark:text-amber-400'
                          : 'text-[#0B5E8A] dark:text-[#14B5C4]'
                    "
                  >
                    {{ Math.max(0, Math.round(100 - unit.consumed_pct)) }}% left
                  </span>
                </div>
                <div class="h-2 rounded-full bg-neutral-200 dark:bg-neutral-800">
                  <div
                    class="h-2 rounded-full transition-all"
                    :class="
                      unit.consumed_pct >= 85
                        ? 'bg-[#B81122]'
                        : unit.consumed_pct >= 65
                          ? 'bg-amber-500'
                          : 'bg-[#14B5C4]'
                    "
                    :style="{ width: `${Math.max(4, Math.min(100, 100 - unit.consumed_pct))}%` }"
                  />
                </div>
              </div>
            </div>

            <!-- Telemetry & Output -->
            <div class="rounded-xl border border-[#14B5C4]/35 bg-[#DEF7FA]/35 p-3.5 dark:border-cyan-500/30 dark:bg-cyan-950/20">
              <h4 class="mb-2.5 text-xs font-bold uppercase tracking-wider text-[#0B5E8A] dark:text-[#14B5C4]">
                Production &amp; Telemetry (30d)
              </h4>
              <div class="grid grid-cols-2 gap-3 text-xs">
                <div class="rounded-lg border border-default bg-default p-2.5">
                  <p class="text-[11px] text-muted">30d Volume</p>
                  <p class="mt-0.5 text-sm font-bold text-[#0B5E8A] dark:text-[#14B5C4]">
                    {{ assetAnalytics.kpis.period_volume_m3.toLocaleString('en-KE') }} m³
                  </p>
                </div>
                <div class="rounded-lg border border-default bg-default p-2.5">
                  <p class="text-[11px] text-muted">Daily Avg</p>
                  <p class="mt-0.5 text-sm font-bold text-highlighted">
                    {{ assetAnalytics.kpis.avg_daily_volume_m3.toFixed(1) }} m³/d
                  </p>
                </div>
                <div class="rounded-lg border border-default bg-default p-2.5">
                  <p class="text-[11px] text-muted">Lowest RUL</p>
                  <p
                    class="mt-0.5 text-sm font-bold"
                    :class="
                      assetAnalytics.kpis.lowest_rul_pct_remaining <= 15
                        ? 'text-[#B81122] dark:text-rose-400'
                        : assetAnalytics.kpis.lowest_rul_pct_remaining <= 35
                          ? 'text-amber-600 dark:text-amber-400'
                          : 'text-emerald-600 dark:text-emerald-400'
                    "
                  >
                    {{ Math.round(assetAnalytics.kpis.lowest_rul_pct_remaining) }}%
                  </p>
                </div>
                <div class="rounded-lg border border-default bg-default p-2.5">
                  <p class="text-[11px] text-muted">Open Alerts</p>
                  <p
                    class="mt-0.5 text-sm font-bold"
                    :class="assetAnalytics.kpis.open_alerts_count + assetAnalytics.kpis.open_prompts_count > 0 ? 'text-[#B81122] dark:text-rose-400' : 'text-highlighted'"
                  >
                    {{ assetAnalytics.kpis.open_alerts_count + assetAnalytics.kpis.open_prompts_count }}
                  </p>
                </div>
              </div>
              <p
                v-if="assetAnalytics.kpis.latest_effluent_tds_ppm != null"
                class="mt-2.5 border-t border-default pt-2 text-[11px] text-muted"
              >
                Effluent TDS: <strong class="text-highlighted">{{ assetAnalytics.kpis.latest_effluent_tds_ppm }} ppm</strong>
                <span v-if="assetAnalytics.selected_asset.data_sheet?.operating_pressure_bar">
                  · Design Pressure: <strong class="text-highlighted">{{ assetAnalytics.selected_asset.data_sheet.operating_pressure_bar }} bar</strong>
                </span>
              </p>
            </div>

            <!-- ERPNext Financial Snapshot (KES) -->
            <div class="rounded-xl border border-default bg-default p-3.5 shadow-2xs dark:bg-elevated/30">
              <h4 class="mb-2.5 text-xs font-bold uppercase tracking-wider text-muted">
                ERPNext Maintenance Spend (KES)
              </h4>
              <div class="space-y-2 text-xs">
                <div class="flex justify-between">
                  <span class="text-muted">30d Maintenance Spend</span>
                  <span class="font-bold text-emerald-600 dark:text-emerald-400">
                    {{ formatOpsKes(assetAnalytics.kpis.period_maintenance_spend_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-muted">Lifetime Spend</span>
                  <span class="font-medium text-highlighted">
                    {{ formatOpsKes(assetAnalytics.kpis.maintenance_spend_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-muted">Asset Valuation</span>
                  <span class="font-medium text-highlighted">
                    {{ formatOpsKes(assetAnalytics.selected_asset.total_value_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-muted">Job Cards Logged</span>
                  <span class="font-medium text-highlighted">
                    {{ assetAnalytics.kpis.job_cards_count }}
                  </span>
                </div>
              </div>
              <UButton
                class="mt-3 w-full justify-center border-[#0B5E8A]/35 text-[#0B5E8A] hover:bg-[#0B5E8A]/10 dark:border-[#14B5C4]/40 dark:text-[#14B5C4]"
                size="xs"
                variant="outline"
                color="neutral"
                icon="i-lucide-arrow-up-right"
                :to="`/analytics?assetId=${encodeURIComponent(activeChannel.asset_id)}`"
              >
                Open Full Asset Analytics
              </UButton>
            </div>
          </template>
        </div>

        <!-- Tab 2: Live Channel Attachments Gallery -->
        <div v-else class="flex flex-1 flex-col overflow-hidden p-4">
          <div class="mb-3 flex items-center gap-2">
            <USelect v-model="attachmentTagFilter" size="xs" :items="attachmentTagOptions" class="flex-1" />
            <UButton
              size="xs"
              variant="soft"
              color="neutral"
              icon="i-lucide-images"
              :to="activeChannel?.asset_id ? `/media?asset=${encodeURIComponent(activeChannel.asset_id)}` : '/media'"
              title="Open Full Operations Media Gallery"
            />
            <UButton
              size="xs"
              variant="soft"
              color="info"
              icon="i-lucide-upload"
              :disabled="!activeChannel?.asset_id"
              @click="openPhotoModal"
            >
              Upload
            </UButton>
          </div>

          <div v-if="attachmentsLoading" class="py-8 text-center text-xs text-muted">
            Loading channel photos...
          </div>

          <div
            v-else-if="filteredAttachments.length === 0"
            class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted"
          >
            No photos uploaded to this channel yet.
          </div>

          <div v-else class="flex-1 space-y-3 overflow-y-auto pr-1">
            <button
              v-for="att in filteredAttachments"
              :key="att.attachment_id"
              type="button"
              class="block w-full overflow-hidden rounded-xl border border-default bg-default text-left shadow-2xs transition hover:border-[#14B5C4] dark:bg-elevated/30"
              @click="openLightboxFromAttachment(att)"
            >
              <div class="relative">
                <img
                  :src="resolveAttachmentPreviewUrl(att, dataSource)"
                  :alt="att.caption || att.photo_tag"
                  class="h-32 w-full object-cover"
                />
                <span class="absolute left-2 top-2 rounded-md bg-black/70 px-2 py-0.5 text-[10px] font-bold text-[#DEF7FA] backdrop-blur-xs">
                  {{ formatPhotoTag(att.photo_tag) }}
                </span>
              </div>
              <div class="space-y-1 p-2.5">
                <div class="flex items-center justify-between gap-2">
                  <p class="line-clamp-2 flex-1 text-xs font-medium text-highlighted">{{ att.caption || 'No caption' }}</p>
                  <UBadge
                    size="xs"
                    :color="att.visibility === 'Internal_Ops_Only' ? 'warning' : 'success'"
                    variant="subtle"
                  >
                    {{ att.visibility === 'Internal_Ops_Only' ? 'Internal' : 'Shared' }}
                  </UBadge>
                </div>
                <div class="flex items-center justify-between text-[11px] text-muted">
                  <span>{{ att.uploaded_by_name || att.uploaded_by_role }}</span>
                  <span>{{ formatOpsTimestamp(att.captured_at_device) }}</span>
                </div>
              </div>
            </button>
          </div>
        </div>
      </aside>
    </div>

    <!-- Action Modals -->
    <UModal v-model:open="modalOpen">
      <template #content>
        <!-- Photo Attachment Upload Modal -->
        <UCard v-if="activeModal === 'photo'">
          <template #header>
            <div class="flex items-center justify-between">
              <h2 class="font-semibold">Upload Tagged Photo Attachment</h2>
              <UBadge v-if="activeChannel" size="xs" color="info" variant="subtle">
                {{ formatChannelHandle(activeChannel) }}
              </UBadge>
            </div>
          </template>

          <div class="space-y-3">
            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Image File (JPEG, PNG, WebP)</label>
              <input
                ref="fileInputRef"
                type="file"
                accept="image/jpeg,image/png,image/webp"
                class="block w-full cursor-pointer rounded-lg border border-default p-2 text-xs"
                @change="onPhotoFileSelected"
              />
              <img
                v-if="photoForm.previewUrl"
                :src="photoForm.previewUrl"
                alt="Selected upload preview"
                class="mt-2 max-h-44 w-full rounded-lg border border-default object-cover"
              />
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Photo Tag</label>
                <USelect v-model="photoForm.photo_tag" :items="OPS_PHOTO_TAGS" value-key="value" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Visibility Scope</label>
                <USelect v-model="photoForm.visibility" :items="OPS_VISIBILITY_OPTIONS" value-key="value" />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Caption / Site Note</label>
              <UInput v-model="photoForm.caption" placeholder="e.g. Differential pressure gauge before membrane flush" />
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Linked Job Card ID (Optional)</label>
              <UInput v-model="photoForm.job_card_id" placeholder="e.g. JC-2026-0264" />
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="activeModal = null">Cancel</UButton>
              <UButton icon="i-lucide-upload" :loading="uploadingPhoto" @click="submitPhotoUpload">
                Upload & Post to Thread
              </UButton>
            </div>
          </template>
        </UCard>

        <!-- Follow-Up Call Reminder Modal -->
        <UCard v-else-if="activeModal === 'followup'">
          <template #header>
            <h2 class="font-semibold">Schedule Follow-Up Call Reminder</h2>
          </template>

          <div class="space-y-3">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Contact Name</label>
                <UInput v-model="followUpForm.contact_name" placeholder="Site Operator / Plant Manager" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Contact Phone (Kenya)</label>
                <UInput v-model="followUpForm.contact_phone" placeholder="+2547..." />
              </div>
            </div>
            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Call Reason</label>
              <UInput v-model="followUpForm.reason" placeholder="Confirm post-service water quality & pressure stability" />
            </div>
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Due Date & Time</label>
                <UInput v-model="followUpForm.due_at_local" type="datetime-local" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Assigned Desk / Owner</label>
                <UInput v-model="followUpForm.assigned_to" placeholder="Purveyor Support Desk" />
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="activeModal = null">Cancel</UButton>
              <UButton icon="i-lucide-phone-call" :loading="submittingAction" @click="submitFollowUpCall">
                Post Follow-Up Card
              </UButton>
            </div>
          </template>
        </UCard>

        <!-- Inventory Parts Request Modal -->
        <UCard v-else-if="activeModal === 'inventory'">
          <template #header>
            <h2 class="font-semibold">Request Spare Parts (Inventory Manager)</h2>
          </template>

          <div class="space-y-3">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Item / Consumable Name</label>
                <UInput v-model="inventoryForm.item_name" placeholder='e.g. 20" Jumbo Sediment 5µ' />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">ERPNext Item Code</label>
                <UInput v-model="inventoryForm.erpnext_item_code" placeholder="e.g. FLT-SED-20J-5U" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Qty</label>
                <UInput v-model.number="inventoryForm.requested_qty" type="number" min="1" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">UOM</label>
                <UInput v-model="inventoryForm.uom" placeholder="Nos" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Est. Rate (KES)</label>
                <UInput v-model.number="inventoryForm.unit_rate_hint" type="number" min="0" />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Urgency</label>
                <USelect
                  v-model="inventoryForm.urgency"
                  :items="[
                    { label: 'Immediate On Site', value: 'Immediate_On_Site' },
                    { label: 'Next Visit', value: 'Next_Visit' },
                    { label: 'Scheduled Replacement', value: 'Scheduled_Replacement' },
                  ]"
                  value-key="value"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Fulfillment Mode</label>
                <USelect
                  v-model="inventoryForm.fulfillment_mode"
                  :items="[
                    { label: 'Technician Pickup', value: 'Tech_Pickup' },
                    { label: 'Direct Site Dispatch', value: 'Site_Dispatch' },
                  ]"
                  value-key="value"
                />
              </div>
            </div>

            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Job Card ID</label>
                <UInput v-model="inventoryForm.job_card_id" placeholder="JC-2026-0264" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Notes</label>
                <UInput v-model="inventoryForm.notes" placeholder="Warehouse / urgent notes" />
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="activeModal = null">Cancel</UButton>
              <UButton icon="i-lucide-package-check" :loading="submittingAction" @click="submitInventoryRequest">
                Submit Parts Request
              </UButton>
            </div>
          </template>
        </UCard>

        <!-- Quick Job Card Dispatch Modal -->
        <UCard v-else-if="activeModal === 'job'">
          <template #header>
            <h2 class="font-semibold">Quick Dispatch Job Card</h2>
          </template>

          <div class="space-y-3">
            <div class="grid gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Service Type</label>
                <USelect
                  v-model="jobDispatchForm.service_type"
                  :items="['Quarterly Service', 'Complains / Faults', 'Filter Replacement', 'Installation / Commissioning']"
                />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Assigned Technician</label>
                <USelect
                  v-if="activeTechnicians.length > 0"
                  v-model="jobDispatchForm.assigned_technician"
                  :items="activeTechnicians.map(t => ({ label: t.label, value: t.value }))"
                />
                <UInput v-else v-model="jobDispatchForm.assigned_technician" placeholder="Select technician from /users" />
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-muted">Work Required / Scope Notes</label>
              <UInput v-model="jobDispatchForm.work_description" placeholder="Replace 5µ sediment & flush RO vessel" />
            </div>

            <div class="grid gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Est. Hours</label>
                <UInput v-model.number="jobDispatchForm.estimated_hours" type="number" min="0.5" step="0.5" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Labor Rate (KES/hr)</label>
                <UInput v-model.number="jobDispatchForm.hourly_labor_rate" type="number" min="0" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-muted">Transport (KES)</label>
                <UInput v-model.number="jobDispatchForm.transport_amount" type="number" min="0" />
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="activeModal = null">Cancel</UButton>
              <UButton icon="i-lucide-send" :loading="submittingAction" @click="submitQuickJobDispatch">
                Dispatch Job Card
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Full-Resolution Photo Lightbox Modal -->
    <UModal v-model:open="lightboxOpen">
      <template #content>
        <UCard v-if="lightboxAttachment">
          <img
            :src="lightboxAttachment.url"
            :alt="lightboxAttachment.caption"
            class="max-h-[60vh] w-full rounded-lg bg-slate-950 object-contain"
          />
          <div class="mt-4 space-y-1.5 text-sm">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <h3 class="font-semibold">{{ lightboxAttachment.caption }}</h3>
              <UBadge
                size="xs"
                :color="lightboxAttachment.visibility === 'Internal_Ops_Only' ? 'warning' : 'success'"
                variant="subtle"
              >
                {{ lightboxAttachment.visibility === 'Internal_Ops_Only' ? 'Internal Ops Only' : 'Shared Asset Thread' }}
              </UBadge>
            </div>
            <p class="text-xs text-muted">
              <strong>Tag:</strong> {{ formatPhotoTag(lightboxAttachment.photoTag) }} ·
              <strong>Size:</strong> {{ formatBytes(lightboxAttachment.fileSizeBytes) }}
            </p>
            <p class="text-xs text-muted">
              <strong>Uploaded by:</strong> {{ lightboxAttachment.uploadedBy }} ·
              <strong>Captured:</strong> {{ formatOpsTimestamp(lightboxAttachment.capturedAt) }}
            </p>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton v-if="lightboxAttachment.jobCardId" to="/job-cards" variant="soft" size="sm">
                Job {{ lightboxAttachment.jobCardId }}
              </UButton>
              <UButton :href="lightboxAttachment.url" target="_blank" icon="i-lucide-download" size="sm">
                Open Original
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Floating Toast Notification -->
    <div
      v-if="toastMessage"
      class="fixed bottom-6 right-6 z-50 rounded-xl px-4 py-3 text-sm font-bold shadow-lg"
      :class="
        toastTone === 'error'
          ? 'bg-[#B81122] text-white'
          : toastTone === 'success'
            ? 'bg-emerald-600 text-white'
            : 'bg-[#14B5C4] text-white'
      "
    >
      {{ toastMessage }}
    </div>
  </div>
</template>
