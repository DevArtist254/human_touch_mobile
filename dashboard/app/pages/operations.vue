<script setup lang="ts">
import {
  OPS_PHOTO_TAGS,
  OPS_VISIBILITY_OPTIONS,
  formatChannelHandle,
  formatMessageKindLabel,
  formatOpsKes,
  formatOpsTimestamp,
  formatPhotoTag,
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
      return 'bg-amber-500/20 text-amber-300 border border-amber-500/30'
    case 'Admin':
      return 'bg-cyan-500/20 text-cyan-300 border border-cyan-500/30'
    case 'Tech':
      return 'bg-emerald-500/20 text-emerald-300 border border-emerald-500/30'
    case 'Inventory':
      return 'bg-violet-500/20 text-violet-300 border border-violet-500/30'
    default:
      return 'bg-sky-500/20 text-sky-300 border border-sky-500/30'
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
  <div class="min-h-[calc(100vh-5rem)] bg-[#0f172a] text-slate-100">
    <div class="flex h-[calc(100vh-5rem)] min-h-[720px] flex-col overflow-hidden lg:flex-row">
      <!-- Left Sidebar: Live Asset & Standalone Job Channels -->
      <aside class="flex w-full shrink-0 flex-col border-b border-slate-700/80 bg-[#111c31] p-4 lg:w-80 lg:border-b-0 lg:border-r">
        <div class="mb-3 flex items-center justify-between gap-2">
          <div>
            <p class="text-[11px] font-semibold uppercase tracking-widest text-cyan-400">Purveyor Ops Chat</p>
            <h1 class="text-lg font-bold">Live Channels</h1>
          </div>
          <div class="flex items-center gap-1.5">
            <UButton
              size="xs"
              variant="ghost"
              icon="i-lucide-refresh-cw"
              :loading="channelsLoading"
              title="Refresh channels"
              @click="loadChannels(true)"
            />
            <UButton size="xs" icon="i-lucide-plus" to="/asset-builder">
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
          <UBadge
            size="xs"
            :color="streamStatus === 'sse' ? 'info' : streamStatus === 'polling' ? 'warning' : 'neutral'"
            variant="subtle"
          >
            {{
              streamStatus === 'sse'
                ? 'SSE Live'
                : streamStatus === 'polling'
                  ? 'Live Polling'
                  : streamStatus === 'connecting'
                    ? 'Connecting...'
                    : 'Offline Demo'
            }}
          </UBadge>
          <span class="ml-auto text-[11px] text-slate-400">{{ filteredChannels.length }} channels</span>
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
            class="w-full rounded-lg border p-3 text-left transition"
            :class="
              activeChannel?.channel_id === ch.channel_id
                ? 'border-cyan-400 bg-slate-700/75 shadow-sm'
                : 'border-slate-700/80 bg-slate-900/30 hover:bg-slate-800/70'
            "
            @click="selectChannel(ch)"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="truncate text-sm font-semibold text-slate-100">
                {{ formatChannelHandle(ch) }}
              </span>
              <span
                v-if="ch.unread_alert_count > 0"
                class="inline-flex h-5 min-w-5 items-center justify-center rounded-full bg-rose-500 px-1.5 text-[11px] font-bold text-white"
              >
                {{ ch.unread_alert_count }}
              </span>
              <span
                v-else
                class="h-2 w-2 shrink-0 rounded-full"
                :class="ch.channel_scope === 'JOB_CARD' ? 'bg-violet-400' : 'bg-emerald-400'"
              />
            </div>
            <p class="mt-1 truncate text-xs text-slate-300">{{ ch.site_name || ch.asset_id || ch.job_card_no }}</p>
            <div class="mt-2 flex items-center justify-between gap-2">
              <UBadge
                size="xs"
                :color="ch.channel_scope === 'JOB_CARD' ? 'secondary' : 'info'"
                variant="subtle"
              >
                {{ ch.channel_scope === 'JOB_CARD' ? 'Standalone Job' : ch.system_type }}
              </UBadge>
              <span class="text-[11px] text-slate-400">
                {{ ch.last_message_at ? formatOpsTimestamp(ch.last_message_at) : 'New' }}
              </span>
            </div>
          </button>

          <div
            v-if="!channelsLoading && filteredChannels.length === 0"
            class="rounded-lg border border-dashed border-slate-700 p-6 text-center text-xs text-slate-400"
          >
            No channels match your filters.
          </div>
        </div>
      </aside>

      <!-- Center Pane: Channel Thread & Action Cards -->
      <main class="flex min-w-0 flex-1 flex-col bg-[#172235]">
        <header v-if="activeChannel" class="border-b border-slate-700/80 bg-[#1e293b] px-4 py-3">
          <div class="flex flex-col justify-between gap-3 xl:flex-row xl:items-center">
            <div class="min-w-0">
              <div class="flex flex-wrap items-center gap-2">
                <h2 class="truncate text-base font-bold text-white">
                  {{ formatChannelHandle(activeChannel) }}
                </h2>
                <UBadge
                  size="xs"
                  :color="activeChannel.channel_scope === 'JOB_CARD' ? 'secondary' : 'success'"
                  variant="subtle"
                >
                  {{ activeChannel.channel_scope === 'JOB_CARD' ? 'Job Card Thread' : 'Asset Thread' }}
                </UBadge>
                <UBadge v-if="activeChannel.asset_id" size="xs" color="neutral" variant="soft">
                  {{ activeChannel.asset_id }}
                </UBadge>
              </div>
              <p class="mt-0.5 truncate text-xs text-slate-300">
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
                variant="soft"
                icon="i-lucide-activity"
                :to="`/analytics?assetId=${encodeURIComponent(activeChannel.asset_id)}`"
              >
                Deep Dive
              </UButton>
              <UButton
                size="xs"
                variant="soft"
                icon="i-lucide-panel-right"
                @click="drawerOpen = !drawerOpen"
              >
                Health & Media ({{ attachments.length }})
              </UButton>
            </div>
          </div>
        </header>

        <!-- Messages Feed -->
        <div ref="messageThreadRef" class="flex-1 space-y-4 overflow-y-auto p-4">
          <div v-if="messagesLoading && messages.length === 0" class="py-12 text-center text-sm text-slate-400">
            Loading channel history...
          </div>

          <div
            v-else-if="messages.length === 0"
            class="rounded-xl border border-dashed border-slate-700 bg-slate-900/30 p-10 text-center"
          >
            <UIcon name="i-lucide-messages-square" class="mx-auto mb-2 size-8 text-slate-500" />
            <p class="text-sm font-medium text-slate-200">No messages in this channel yet</p>
            <p class="mt-1 text-xs text-slate-400">
              Send a note, attach a tagged site photo, schedule a follow-up call, or dispatch a job card below.
            </p>
          </div>

          <div v-for="msg in messages" :key="msg.message_id" class="group flex gap-3">
            <div
              class="flex h-8 w-8 shrink-0 items-center justify-center rounded-full text-xs font-bold"
              :class="senderAvatarClass(msg.sender_role_badge)"
            >
              {{ (msg.sender_name || 'OP').slice(0, 2).toUpperCase() }}
            </div>

            <div class="min-w-0 flex-1">
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-sm font-semibold text-slate-100">{{ msg.sender_name }}</span>
                <UBadge size="xs" variant="subtle" color="neutral">{{ msg.sender_role_badge }}</UBadge>
                <span class="text-xs text-slate-400">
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
                  class="ml-auto hidden text-xs text-cyan-400 hover:underline group-hover:inline-flex"
                  @click="replyToMessage = msg"
                >
                  Reply
                </button>
              </div>

              <!-- Threaded reply quote -->
              <div
                v-if="msg.parent_message_id"
                class="mt-1.5 border-l-2 border-cyan-500/60 bg-slate-900/40 px-2.5 py-1 text-xs text-slate-400"
              >
                Replying to
                <span class="font-medium text-slate-200">
                  {{ parentMessageSummary(msg.parent_message_id)?.sender_name || msg.parent_message_id }}
                </span>
                <span v-if="parentMessageSummary(msg.parent_message_id)">
                  : {{ parentMessageSummary(msg.parent_message_id)?.body_text.slice(0, 90) }}
                </span>
              </div>

              <!-- Plain Text Message -->
              <p v-if="msg.message_kind === 'TEXT'" class="mt-1 whitespace-pre-wrap text-sm text-slate-200">
                {{ msg.body_text }}
              </p>

              <!-- Photo Attachment Card -->
              <div
                v-else-if="msg.message_kind === 'PHOTO_NOTE'"
                class="mt-2 max-w-xl rounded-xl border border-slate-700 bg-[#1e293b] p-3"
              >
                <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
                  <div class="flex items-center gap-1.5 text-xs font-semibold text-cyan-300">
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
                    <span class="text-[11px] text-slate-400">
                      {{ formatBytes(Number(msg.structured_payload?.file_size_bytes || 0)) }}
                    </span>
                  </div>
                </div>

                <button
                  v-if="resolveMessagePhotoSrc(msg, dataSource)"
                  type="button"
                  class="block w-full overflow-hidden rounded-lg border border-slate-700/80 bg-slate-950/60"
                  @click="openLightboxFromMessage(msg)"
                >
                  <img
                    :src="resolveMessagePhotoSrc(msg, dataSource) || ''"
                    :alt="msg.body_text"
                    class="max-h-64 w-full object-cover transition hover:opacity-95"
                  />
                </button>

                <p class="mt-2 text-sm text-slate-200">{{ msg.body_text }}</p>
              </div>

              <!-- Structured Operational Card (Job Card, Inventory, Alert, Follow-Up, Volume, Commissioned) -->
              <div
                v-else
                class="mt-2 max-w-2xl rounded-xl border bg-[#1e293b] p-3.5"
                :class="
                  msg.message_kind === 'FILTER_CHANGE_ALERT' || msg.message_kind === 'ANOMALY_ALERT'
                    ? 'border-amber-500/50'
                    : msg.message_kind === 'FOLLOW_UP_CALL_CARD'
                      ? 'border-sky-500/50'
                      : msg.message_kind === 'INVENTORY_REQUEST_CARD'
                        ? 'border-violet-500/50'
                        : 'border-slate-600/80'
                "
              >
                <div class="flex flex-wrap items-start justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <UIcon :name="kindIcon(msg.message_kind)" class="size-4 text-cyan-400" />
                    <span class="text-xs font-bold uppercase tracking-wider text-slate-100">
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

                <p class="mt-2 text-sm text-slate-200">{{ msg.body_text }}</p>

                <!-- Optional inline meter photo on Volume Capture card -->
                <button
                  v-if="msg.message_kind === 'VOLUME_CAPTURE_CARD' && resolveMessagePhotoSrc(msg, dataSource)"
                  type="button"
                  class="mt-2 block overflow-hidden rounded-lg border border-slate-700"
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
                  class="mt-2.5 space-y-1.5 rounded-lg bg-slate-900/50 p-2.5 text-xs"
                >
                  <div
                    v-for="line in msg.structured_payload.lines"
                    :key="line.line_id || line.item_name"
                    class="flex flex-wrap items-center justify-between gap-2 text-slate-300"
                  >
                    <span>
                      <strong>{{ line.item_name }}</strong>
                      <span v-if="line.erpnext_item_code" class="ml-1 text-slate-400">({{ line.erpnext_item_code }})</span>
                    </span>
                    <span class="text-slate-200">
                      {{ line.requested_qty }} {{ line.uom || 'Nos' }}
                      <span v-if="line.unit_rate_hint" class="text-slate-400">
                        · {{ formatOpsKes(line.unit_rate_hint) }}
                      </span>
                    </span>
                  </div>
                  <p v-if="msg.structured_payload?.erpnext_material_request_id" class="pt-1 text-emerald-400">
                    ERPNext Material Request: {{ msg.structured_payload.erpnext_material_request_id }}
                  </p>
                </div>

                <!-- Follow-Up Call Metadata -->
                <div
                  v-if="msg.message_kind === 'FOLLOW_UP_CALL_CARD'"
                  class="mt-2 flex flex-wrap gap-3 text-xs text-slate-400"
                >
                  <span v-if="msg.structured_payload?.contact_name">
                    Contact: <strong class="text-slate-200">{{ msg.structured_payload.contact_name }}</strong>
                  </span>
                  <span v-if="msg.structured_payload?.contact_phone">
                    Phone: <strong class="text-slate-200">{{ msg.structured_payload.contact_phone }}</strong>
                  </span>
                  <span v-if="msg.structured_payload?.assigned_to">
                    Owner: <strong class="text-slate-200">{{ msg.structured_payload.assigned_to }}</strong>
                  </span>
                </div>

                <!-- Card Quick Actions -->
                <div class="mt-3 flex flex-wrap gap-2">
                  <UButton
                    v-if="msg.message_kind === 'FILTER_CHANGE_ALERT' || msg.message_kind === 'ANOMALY_ALERT'"
                    size="xs"
                    icon="i-lucide-wrench"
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
                      Approve & Create ERPNext MR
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
                  <UButton
                    v-if="msg.message_kind === 'JOB_CARD_EVENT'"
                    size="xs"
                    variant="soft"
                    icon="i-lucide-external-link"
                    to="/job-cards"
                  >
                    Open Job Cards
                  </UButton>
                  <UButton
                    v-if="msg.message_kind === 'FOLLOW_UP_CALL_CARD'"
                    size="xs"
                    variant="soft"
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

        <!-- Composer Footer -->
        <footer class="border-t border-slate-700/80 bg-[#111c31] p-3">
          <div
            v-if="replyToMessage"
            class="mb-2 flex items-center justify-between rounded-lg border border-cyan-500/40 bg-cyan-950/30 px-3 py-1.5 text-xs"
          >
            <span class="truncate text-cyan-200">
              Replying to <strong>{{ replyToMessage.sender_name }}</strong>: {{ replyToMessage.body_text.slice(0, 80) }}
            </span>
            <UButton size="xs" variant="ghost" icon="i-lucide-x" @click="replyToMessage = null" />
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <UInput
              v-model="composerText"
              :placeholder="activeChannel ? `Message ${formatChannelHandle(activeChannel)}...` : 'Select a channel...'"
              class="min-w-[200px] flex-1"
              :disabled="!activeChannel || sendingMessage"
              @keyup.enter="sendMessage"
            />
            <UButton
              icon="i-lucide-send"
              size="sm"
              :loading="sendingMessage"
              :disabled="!composerText.trim() || !activeChannel"
              @click="sendMessage"
            >
              Send
            </UButton>
            <UButton
              icon="i-lucide-camera"
              size="sm"
              variant="soft"
              :disabled="!activeChannel?.asset_id"
              title="Upload tagged site photo or internal receipt"
              @click="openPhotoModal"
            >
              Photo
            </UButton>
            <UButton
              icon="i-lucide-phone-call"
              size="sm"
              variant="soft"
              :disabled="!activeChannel?.asset_id"
              @click="openFollowUpModal"
            >
              Follow-Up
            </UButton>
            <UButton
              icon="i-lucide-package-plus"
              size="sm"
              variant="soft"
              :disabled="!activeChannel?.asset_id"
              @click="openInventoryModal"
            >
              Inventory
            </UButton>
            <UButton
              icon="i-lucide-clipboard-plus"
              size="sm"
              variant="soft"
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
        class="flex w-full shrink-0 flex-col overflow-hidden border-t border-slate-700/80 bg-[#111c31] lg:w-80 lg:border-l lg:border-t-0 xl:w-96"
      >
        <div class="flex border-b border-slate-700/80 p-2">
          <button
            class="flex-1 rounded-md px-3 py-1.5 text-xs font-semibold transition"
            :class="drawerTab === 'health' ? 'bg-slate-700 text-white' : 'text-slate-400 hover:text-slate-200'"
            @click="drawerTab = 'health'"
          >
            Asset Health
          </button>
          <button
            class="flex-1 rounded-md px-3 py-1.5 text-xs font-semibold transition"
            :class="drawerTab === 'attachments' ? 'bg-slate-700 text-white' : 'text-slate-400 hover:text-slate-200'"
            @click="drawerTab = 'attachments'"
          >
            Attachments ({{ attachments.length }})
          </button>
        </div>

        <!-- Tab 1: Live Single-Asset Health -->
        <div v-if="drawerTab === 'health'" class="flex-1 space-y-4 overflow-y-auto p-4">
          <div v-if="!activeChannel?.asset_id" class="rounded-lg border border-slate-700/80 bg-slate-900/40 p-4 text-xs text-slate-400">
            This is a standalone Job Card channel (<strong>{{ activeChannel?.job_card_no }}</strong>) without a linked commissioned asset.
          </div>

          <div v-else-if="assetAnalyticsLoading" class="py-8 text-center text-xs text-slate-400">
            Loading live asset telemetry...
          </div>

          <template v-else-if="assetAnalytics?.selected_asset">
            <!-- Consumable / Filter RUL Bars -->
            <div>
              <div class="mb-2 flex items-center justify-between">
                <p class="text-[11px] font-semibold uppercase tracking-wider text-slate-400">
                  Filter & Consumable Life
                </p>
                <UBadge size="xs" variant="subtle" :color="assetAnalytics.data_source === 'live' ? 'success' : 'warning'">
                  {{ assetAnalytics.data_source === 'live' ? 'Live' : 'Preview' }}
                </UBadge>
              </div>
              <div
                v-if="assetAnalytics.filter_units.length === 0"
                class="rounded-lg border border-slate-800 bg-slate-900/40 p-3 text-xs text-slate-400"
              >
                No tracked filter units registered yet.
              </div>
              <div v-for="unit in assetAnalytics.filter_units" :key="unit.unit_id" class="mb-3">
                <div class="mb-1 flex items-center justify-between text-xs">
                  <span class="truncate pr-2 text-slate-200">{{ unit.unit_name }}</span>
                  <span
                    class="shrink-0 font-semibold"
                    :class="
                      unit.consumed_pct >= 85
                        ? 'text-rose-400'
                        : unit.consumed_pct >= 65
                          ? 'text-amber-400'
                          : 'text-emerald-400'
                    "
                  >
                    {{ Math.max(0, Math.round(100 - unit.consumed_pct)) }}% left
                  </span>
                </div>
                <div class="h-2 rounded-full bg-slate-700">
                  <div
                    class="h-2 rounded-full"
                    :class="
                      unit.consumed_pct >= 85
                        ? 'bg-rose-400'
                        : unit.consumed_pct >= 65
                          ? 'bg-amber-400'
                          : 'bg-emerald-400'
                    "
                    :style="{ width: `${Math.max(4, Math.min(100, 100 - unit.consumed_pct))}%` }"
                  />
                </div>
              </div>
            </div>

            <!-- Telemetry & Output -->
            <div class="rounded-xl border border-slate-700/80 bg-[#172235] p-3.5">
              <h4 class="mb-2.5 text-xs font-semibold uppercase tracking-wider text-slate-300">
                Production & Telemetry (30d)
              </h4>
              <div class="grid grid-cols-2 gap-3 text-xs">
                <div>
                  <p class="text-slate-400">30d Volume</p>
                  <p class="mt-0.5 text-sm font-bold text-cyan-300">
                    {{ assetAnalytics.kpis.period_volume_m3.toLocaleString('en-KE') }} m³
                  </p>
                </div>
                <div>
                  <p class="text-slate-400">Daily Avg</p>
                  <p class="mt-0.5 text-sm font-bold text-slate-100">
                    {{ assetAnalytics.kpis.avg_daily_volume_m3.toFixed(1) }} m³/d
                  </p>
                </div>
                <div>
                  <p class="text-slate-400">Lowest RUL</p>
                  <p
                    class="mt-0.5 text-sm font-bold"
                    :class="
                      assetAnalytics.kpis.lowest_rul_pct_remaining <= 15
                        ? 'text-rose-400'
                        : assetAnalytics.kpis.lowest_rul_pct_remaining <= 35
                          ? 'text-amber-400'
                          : 'text-emerald-400'
                    "
                  >
                    {{ Math.round(assetAnalytics.kpis.lowest_rul_pct_remaining) }}%
                  </p>
                </div>
                <div>
                  <p class="text-slate-400">Open Alerts / Prompts</p>
                  <p
                    class="mt-0.5 text-sm font-bold"
                    :class="assetAnalytics.kpis.open_alerts_count + assetAnalytics.kpis.open_prompts_count > 0 ? 'text-amber-400' : 'text-slate-100'"
                  >
                    {{ assetAnalytics.kpis.open_alerts_count + assetAnalytics.kpis.open_prompts_count }}
                  </p>
                </div>
              </div>
              <p
                v-if="assetAnalytics.kpis.latest_effluent_tds_ppm != null"
                class="mt-2.5 border-t border-slate-700/70 pt-2 text-[11px] text-slate-400"
              >
                Effluent TDS: <strong class="text-slate-200">{{ assetAnalytics.kpis.latest_effluent_tds_ppm }} ppm</strong>
                <span v-if="assetAnalytics.selected_asset.data_sheet?.operating_pressure_bar">
                  · Design Pressure: <strong class="text-slate-200">{{ assetAnalytics.selected_asset.data_sheet.operating_pressure_bar }} bar</strong>
                </span>
              </p>
            </div>

            <!-- ERPNext Financial Snapshot (KES) -->
            <div class="rounded-xl border border-slate-700/80 bg-[#172235] p-3.5">
              <h4 class="mb-2.5 text-xs font-semibold uppercase tracking-wider text-slate-300">
                ERPNext Maintenance Spend (KES)
              </h4>
              <div class="space-y-2 text-xs">
                <div class="flex justify-between">
                  <span class="text-slate-400">30d Maintenance Spend</span>
                  <span class="font-semibold text-emerald-400">
                    {{ formatOpsKes(assetAnalytics.kpis.period_maintenance_spend_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-slate-400">Lifetime Spend</span>
                  <span class="text-slate-200">
                    {{ formatOpsKes(assetAnalytics.kpis.maintenance_spend_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-slate-400">Asset Valuation</span>
                  <span class="text-slate-200">
                    {{ formatOpsKes(assetAnalytics.selected_asset.total_value_kes) }}
                  </span>
                </div>
                <div class="flex justify-between">
                  <span class="text-slate-400">Job Cards Logged</span>
                  <span class="text-slate-200">
                    {{ assetAnalytics.kpis.job_cards_count }}
                  </span>
                </div>
              </div>
              <UButton
                class="mt-3 w-full justify-center"
                size="xs"
                variant="soft"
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
              icon="i-lucide-images"
              :to="activeChannel?.asset_id ? `/media?asset=${encodeURIComponent(activeChannel.asset_id)}` : '/media'"
              title="Open Full Operations Media Gallery"
            />
            <UButton
              size="xs"
              icon="i-lucide-upload"
              :disabled="!activeChannel?.asset_id"
              @click="openPhotoModal"
            >
              Upload
            </UButton>
          </div>

          <div v-if="attachmentsLoading" class="py-8 text-center text-xs text-slate-400">
            Loading channel photos...
          </div>

          <div
            v-else-if="filteredAttachments.length === 0"
            class="rounded-lg border border-dashed border-slate-700 p-6 text-center text-xs text-slate-400"
          >
            No photos uploaded to this channel yet.
          </div>

          <div v-else class="flex-1 space-y-3 overflow-y-auto pr-1">
            <button
              v-for="att in filteredAttachments"
              :key="att.attachment_id"
              type="button"
              class="block w-full overflow-hidden rounded-xl border border-slate-700/80 bg-[#172235] text-left transition hover:border-cyan-400/70"
              @click="openLightboxFromAttachment(att)"
            >
              <img
                :src="resolveAttachmentPreviewUrl(att, dataSource)"
                :alt="att.caption || att.photo_tag"
                class="h-32 w-full object-cover"
              />
              <div class="space-y-1 p-2.5">
                <div class="flex items-center justify-between gap-2">
                  <span class="text-[11px] font-semibold text-cyan-300">{{ formatPhotoTag(att.photo_tag) }}</span>
                  <UBadge
                    size="xs"
                    :color="att.visibility === 'Internal_Ops_Only' ? 'warning' : 'success'"
                    variant="subtle"
                  >
                    {{ att.visibility === 'Internal_Ops_Only' ? 'Internal' : 'Shared' }}
                  </UBadge>
                </div>
                <p class="line-clamp-2 text-xs text-slate-200">{{ att.caption || 'No caption' }}</p>
                <div class="flex items-center justify-between text-[11px] text-slate-400">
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
  </div>
</template>
