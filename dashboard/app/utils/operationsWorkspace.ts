export type OpsChannelScope = 'ASSET' | 'JOB_CARD'

export type OpsChatMessageKind =
  | 'TEXT'
  | 'PHOTO_NOTE'
  | 'JOB_CARD_EVENT'
  | 'VOLUME_CAPTURE_CARD'
  | 'BACKWASH_OR_HEAD_CARD'
  | 'FILTER_CHANGE_ALERT'
  | 'FOLLOW_UP_CALL_CARD'
  | 'ANOMALY_ALERT'
  | 'INVENTORY_REQUEST_CARD'
  | 'ASSET_COMMISSIONED_CARD'
  | 'TRAVEL_DEPARTED'
  | 'TRAVEL_ARRIVED'
  | 'TRANSPORT_COST_UPDATE'
  | 'PART_ORDER_LOCKED'
  | 'ADDITIONAL_PART_APPROVED'
  | 'ADDITIONAL_PART_ARRIVED'
  | 'WORK_DONE_LOCKED'
  | 'WORK_DONE_ORDER_REQUESTED'
  | 'WORK_DONE_ORDER_APPROVED'
  | 'WORK_DONE_PHOTO_COMPLETED'

export type OpsPhotoTag =
  | 'Before_Work'
  | 'Fault_Evidence'
  | 'Part_Needed'
  | 'Work_In_Progress'
  | 'After_Work'
  | 'Meter_Reading'
  | 'Receipt'
  | 'General'

export type OpsAttachmentVisibility = 'Shared_Asset_Thread' | 'Internal_Ops_Only'

export type OpsInventoryUrgency =
  | 'Immediate_On_Site'
  | 'Next_Visit'
  | 'Scheduled_Replacement'

export type OpsInventoryFulfillmentMode = 'Tech_Pickup' | 'Site_Dispatch'

export interface OpsChatChannel {
  channel_id: string
  channel_scope: OpsChannelScope
  asset_id: string | null
  job_card_id: string | null
  job_card_no: string | null
  channel_name: string
  site_name: string
  system_type: string
  assigned_members: string[]
  last_message_at: string | null
  unread_alert_count: number
  created_at: string
  updated_at: string
}

export interface OpsChatMessage {
  message_id: string
  idempotency_key: string
  channel_id: string
  asset_id: string | null
  job_card_id: string | null
  parent_message_id: string | null
  sender_type: string
  sender_id: string
  sender_name: string
  sender_role_badge: string
  message_kind: OpsChatMessageKind | string
  body_text: string
  attachment_url: string | null
  attachment_local_uri: string | null
  structured_payload: Record<string, any>
  occurred_at_device: string
  monotonic_elapsed_ms: number
  server_received_at: string
  sync_status: string
}

export interface OpsAttachmentRecord {
  attachment_id: string
  idempotency_key?: string
  asset_id: string
  asset_name?: string
  job_card_id?: string | null
  chat_message_id?: string | null
  uploaded_by_id?: string
  uploaded_by_name?: string
  uploaded_by_role: string
  photo_tag: OpsPhotoTag | string
  caption: string
  local_file_uri?: string | null
  compressed_file_uri?: string | null
  remote_url: string
  thumbnail_url: string
  preview_url?: string
  file_size_bytes: number
  sha256_hash?: string | null
  visibility: OpsAttachmentVisibility | string
  captured_at_device: string
  server_received_at: string
  upload_status: string
}

export interface OpsRealtimeEvent {
  event_seq: number
  event_id: string
  event_type: string
  job_card_id: string | null
  asset_id: string | null
  channel_id: string | null
  payload: Record<string, any>
  created_at: string
}

export interface OpsChannelsResponse {
  data_source: 'live' | 'preview'
  viewer_role: string
  scoped_asset_id: string | null
  channels: OpsChatChannel[]
  server_time_utc: string
}

export interface OpsMessagesResponse {
  data_source: 'live' | 'preview'
  channel: OpsChatChannel | null
  job_card_id: string | null
  messages: OpsChatMessage[]
  count: number
  server_time_utc: string
}

export interface OpsMediaResponse {
  data_source: 'live' | 'preview'
  role: string
  include_internal: boolean
  attachments: OpsAttachmentRecord[]
  count: number
  server_time_utc: string
}

export const OPS_PHOTO_TAGS: { label: string; value: OpsPhotoTag }[] = [
  { label: 'Before Work', value: 'Before_Work' },
  { label: 'Fault Evidence', value: 'Fault_Evidence' },
  { label: 'Part Needed', value: 'Part_Needed' },
  { label: 'Work In Progress', value: 'Work_In_Progress' },
  { label: 'After Work', value: 'After_Work' },
  { label: 'Meter Reading', value: 'Meter_Reading' },
  { label: 'Receipt (Internal)', value: 'Receipt' },
  { label: 'General', value: 'General' },
]

export const OPS_VISIBILITY_OPTIONS: { label: string; value: OpsAttachmentVisibility }[] = [
  { label: 'Shared Asset Thread (Operator + Ops)', value: 'Shared_Asset_Thread' },
  { label: 'Internal Ops Only (Hidden from QR Operators)', value: 'Internal_Ops_Only' },
]

export function formatChannelHandle(channel: Pick<OpsChatChannel, 'channel_name' | 'channel_scope' | 'asset_id' | 'job_card_no'>): string {
  const raw = (channel.channel_name || '').trim().replace(/^#/, '')
  if (raw.startsWith('asset-') || raw.startsWith('job-')) return `#${raw}`
  if (channel.channel_scope === 'JOB_CARD') {
    return `#job-${(channel.job_card_no || raw || 'card').toLowerCase()}`
  }
  return `#asset-${(raw || channel.asset_id || 'channel').toLowerCase()}`
}

export function formatOpsKes(value: number | string | null | undefined): string {
  const num = Number(value ?? 0)
  if (!Number.isFinite(num)) return 'KES 0'
  return `KES ${Math.round(num).toLocaleString('en-KE')}`
}

export function formatOpsTimestamp(iso: string | null | undefined): string {
  if (!iso) return 'Just now'
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return iso
  return new Intl.DateTimeFormat('en-GB', {
    day: '2-digit',
    month: 'short',
    hour: '2-digit',
    minute: '2-digit',
  }).format(date)
}

export function formatPhotoTag(
  tag: string | { label?: string; value?: string } | null | undefined,
): string {
  if (!tag) return 'General'
  if (typeof tag === 'object') {
    const raw = tag.label || tag.value || 'General'
    return String(raw).replaceAll('_', ' ')
  }
  return String(tag).replaceAll('_', ' ')
}

export function formatMessageKindLabel(kind: string | null | undefined): string {
  switch (kind) {
    case 'PHOTO_NOTE':
      return 'Photo Attachment'
    case 'JOB_CARD_EVENT':
      return 'Job Card Event'
    case 'VOLUME_CAPTURE_CARD':
      return 'Volume / Meter Capture'
    case 'BACKWASH_OR_HEAD_CARD':
      return 'Backwash & Head Log'
    case 'FILTER_CHANGE_ALERT':
      return 'Filter Replacement Alert'
    case 'FOLLOW_UP_CALL_CARD':
      return 'Follow-Up Call Reminder'
    case 'ANOMALY_ALERT':
      return 'Telemetry Anomaly'
    case 'INVENTORY_REQUEST_CARD':
      return 'Inventory Parts Request'
    case 'ASSET_COMMISSIONED_CARD':
      return 'Asset Commissioned'
    case 'TRAVEL_DEPARTED':
      return 'Tech Departed for Site'
    case 'TRAVEL_ARRIVED':
      return 'Tech Arrived at Site'
    case 'TRANSPORT_COST_UPDATE':
      return 'Transport Receipts & Cost'
    case 'PART_ORDER_LOCKED':
      return 'Pre-Departure Parts Locked'
    case 'ADDITIONAL_PART_APPROVED':
      return 'Additional Part Approved (In Transit)'
    case 'ADDITIONAL_PART_ARRIVED':
      return 'Additional Part Arrived at Site'
    case 'WORK_DONE_LOCKED':
      return 'Pre-Departure Work Scope Locked'
    case 'WORK_DONE_ORDER_REQUESTED':
      return 'Additional Work Order Requested'
    case 'WORK_DONE_ORDER_APPROVED':
      return 'Additional Work Order Approved & Priced'
    case 'WORK_DONE_PHOTO_COMPLETED':
      return 'Work Done Completed (Proof)'
    default:
      return 'Message'
  }
}

export function isVideoMessage(msg: OpsChatMessage): boolean {
  const mediaType = String(msg.structured_payload?.media_type || '').toLowerCase()
  if (mediaType.startsWith('video/')) return true
  const completionPhotoId = String(msg.structured_payload?.completion_photo_id || '').toLowerCase()
  if (completionPhotoId.startsWith('wd-video-')) return true
  const remote = String(msg.attachment_url || msg.structured_payload?.remote_url || msg.structured_payload?.thumbnail_url || '').split('?')[0]?.toLowerCase() || ''
  return remote.endsWith('.mp4') || remote.endsWith('.webm') || remote.endsWith('.mov') || remote.endsWith('.3gp')
}

export function resolveMessagePhotoSrc(msg: OpsChatMessage, dataSource: 'live' | 'preview'): string | null {
  const attId = typeof msg.structured_payload?.attachment_id === 'string' ? msg.structured_payload.attachment_id : ''
  const remote = String(msg.attachment_url || msg.structured_payload?.remote_url || msg.structured_payload?.thumbnail_url || '')
  const photoMatch = remote.match(/\/api\/ops\/photos\/([A-Za-z0-9_-]+)\/content/)
  if (dataSource === 'live' && photoMatch?.[1]) {
    return `/api/photos/${encodeURIComponent(photoMatch[1])}`
  }
  const attMatch = remote.match(/\/api\/ops\/chat\/attachments\/([A-Za-z0-9_-]+)\/content/)
  if (dataSource === 'live' && attMatch?.[1]) {
    return `/api/operations/attachments/${encodeURIComponent(attMatch[1])}`
  }
  const needsAuthProxy = remote.includes('media.purveyor.ops') || remote.includes('/api/ops/chat/attachments/')
  if (dataSource === 'live' && attId && needsAuthProxy) {
    return `/api/operations/attachments/${encodeURIComponent(attId)}`
  }
  return remote || (attId ? `/api/operations/attachments/${encodeURIComponent(attId)}` : null)
}

export function resolveAttachmentPreviewUrl(
  att: Pick<OpsAttachmentRecord, 'attachment_id' | 'remote_url' | 'thumbnail_url' | 'preview_url'>,
  dataSource: 'live' | 'preview' = 'live',
): string {
  if (att.preview_url) return att.preview_url
  const remote = att.remote_url || ''
  const needsAuthProxy = remote.includes('media.purveyor.ops') || remote.includes('/api/ops/chat/attachments/')
  if (dataSource === 'live' && att.attachment_id && needsAuthProxy) {
    return `/api/operations/attachments/${encodeURIComponent(att.attachment_id)}`
  }
  return att.thumbnail_url || att.remote_url
}

export function buildSeedOperationsChannels(): OpsChatChannel[] {
  const now = new Date()
  const minsAgo = (m: number) => new Date(now.getTime() - m * 60_000).toISOString()

  return [
    {
      channel_id: 'asset-ASSET-ICETIC-RO1000',
      channel_scope: 'ASSET',
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: null,
      job_card_no: null,
      channel_name: 'asset-icetic-ro1000',
      site_name: 'ICETIC Tala Bottling Plant — Machakos',
      system_type: 'RO Water Plant - Bottling',
      assigned_members: ['admin', 'tech-01', 'tech-02'],
      last_message_at: minsAgo(14),
      unread_alert_count: 1,
      created_at: minsAgo(43200),
      updated_at: minsAgo(14),
    },
    {
      channel_id: 'asset-ASSET-AAR-DIALYSIS',
      channel_scope: 'ASSET',
      asset_id: 'ASSET-AAR-DIALYSIS',
      job_card_id: null,
      job_card_no: null,
      channel_name: 'asset-aar-dialysis',
      site_name: 'AAR Hospital Kiambu Rd — Nairobi',
      system_type: 'RO Water Plant - Haemodialysis',
      assigned_members: ['admin', 'tech-01'],
      last_message_at: minsAgo(42),
      unread_alert_count: 2,
      created_at: minsAgo(57600),
      updated_at: minsAgo(42),
    },
    {
      channel_id: 'asset-ASSET-MAZIWA-ATM04',
      channel_scope: 'ASSET',
      asset_id: 'ASSET-MAZIWA-ATM04',
      job_card_id: null,
      job_card_no: null,
      channel_name: 'asset-maziwa-atm04',
      site_name: 'Maziwa Fresh Dairy Hub — Ruiru',
      system_type: 'Milk ATM / Milk Processing',
      assigned_members: ['admin', 'tech-03'],
      last_message_at: minsAgo(180),
      unread_alert_count: 0,
      created_at: minsAgo(28800),
      updated_at: minsAgo(180),
    },
    {
      channel_id: 'asset-ASSET-KIJANI-UF500',
      channel_scope: 'ASSET',
      asset_id: 'ASSET-KIJANI-UF500',
      job_card_id: null,
      job_card_no: null,
      channel_name: 'asset-kijani-uf500',
      site_name: 'Kijani Foods Industrial Park — Nakuru',
      system_type: 'UF (Ultrafiltration) System',
      assigned_members: ['admin', 'tech-02'],
      last_message_at: minsAgo(320),
      unread_alert_count: 0,
      created_at: minsAgo(21600),
      updated_at: minsAgo(320),
    },
    {
      channel_id: 'job-JC-2026-0412',
      channel_scope: 'JOB_CARD',
      asset_id: null,
      job_card_id: 'jc-2026-0412',
      job_card_no: 'JC-2026-0412',
      channel_name: 'job-jc-2026-0412',
      site_name: 'AquaCare Clinic — Machakos Town (Standalone Dispatch)',
      system_type: 'Field Service',
      assigned_members: ['admin', 'tech-01'],
      last_message_at: minsAgo(95),
      unread_alert_count: 0,
      created_at: minsAgo(480),
      updated_at: minsAgo(95),
    },
  ]
}

export function buildSeedOperationsAttachments(assetId?: string): OpsAttachmentRecord[] {
  const now = new Date()
  const minsAgo = (m: number) => new Date(now.getTime() - m * 60_000).toISOString()

  const all: OpsAttachmentRecord[] = [
    {
      attachment_id: 'att-icetic-before',
      asset_id: 'ASSET-ICETIC-RO1000',
      asset_name: 'ICETIC Tala Bottling Plant — Machakos',
      job_card_id: 'JC-2026-0264',
      chat_message_id: 'msg-icetic-2',
      uploaded_by_id: 'tech-01',
      uploaded_by_name: 'Samuel Kamau',
      uploaded_by_role: 'Technician',
      photo_tag: 'Before_Work',
      caption: 'RO 1000LPH pressure manifold before quarterly cartridge swap',
      remote_url: 'https://placehold.co/960x640/0f766e/ffffff?text=RO+Manifold+Before+Work',
      thumbnail_url: 'https://placehold.co/360x240/0f766e/ffffff?text=Before+Work',
      file_size_bytes: 248000,
      visibility: 'Shared_Asset_Thread',
      captured_at_device: minsAgo(155),
      server_received_at: minsAgo(154),
      upload_status: 'Synced',
    },
    {
      attachment_id: 'att-icetic-meter',
      asset_id: 'ASSET-ICETIC-RO1000',
      asset_name: 'ICETIC Tala Bottling Plant — Machakos',
      job_card_id: null,
      chat_message_id: 'msg-icetic-3',
      uploaded_by_id: 'op-grace',
      uploaded_by_name: 'Grace Wanjiku',
      uploaded_by_role: 'Operator',
      photo_tag: 'Meter_Reading',
      caption: 'Daily permeate mechanical meter reading: 14,820 m³',
      remote_url: 'https://placehold.co/960x640/155e75/ffffff?text=Permeate+Meter+14820+m3',
      thumbnail_url: 'https://placehold.co/360x240/155e75/ffffff?text=Meter+Reading',
      file_size_bytes: 182000,
      visibility: 'Shared_Asset_Thread',
      captured_at_device: minsAgo(68),
      server_received_at: minsAgo(67),
      upload_status: 'Synced',
    },
    {
      attachment_id: 'att-icetic-receipt',
      asset_id: 'ASSET-ICETIC-RO1000',
      asset_name: 'ICETIC Tala Bottling Plant — Machakos',
      job_card_id: 'JC-2026-0264',
      chat_message_id: 'msg-icetic-5',
      uploaded_by_id: 'tech-01',
      uploaded_by_name: 'Samuel Kamau',
      uploaded_by_role: 'Technician',
      photo_tag: 'Receipt',
      caption: 'Machakos zone fuel & toll receipt — KES 4,200 (Internal Ops)',
      remote_url: 'https://placehold.co/960x640/7f1d1d/ffffff?text=Internal+Transport+Receipt+KES+4200',
      thumbnail_url: 'https://placehold.co/360x240/7f1d1d/ffffff?text=Internal+Receipt',
      file_size_bytes: 96000,
      visibility: 'Internal_Ops_Only',
      captured_at_device: minsAgo(38),
      server_received_at: minsAgo(37),
      upload_status: 'Synced',
    },
    {
      attachment_id: 'att-aar-fault',
      asset_id: 'ASSET-AAR-DIALYSIS',
      asset_name: 'AAR Hospital Kiambu Rd — Nairobi',
      job_card_id: 'JC-2026-0108',
      chat_message_id: 'msg-aar-2',
      uploaded_by_id: 'op-aar',
      uploaded_by_name: 'AAR Biomedical Operator',
      uploaded_by_role: 'Operator',
      photo_tag: 'Fault_Evidence',
      caption: 'Differential pressure spike across Stage 2 RO vessel (155 psi)',
      remote_url: 'https://placehold.co/960x640/92400e/ffffff?text=RO+Vessel+Pressure+Spike+155+psi',
      thumbnail_url: 'https://placehold.co/360x240/92400e/ffffff?text=Fault+Evidence',
      file_size_bytes: 311000,
      visibility: 'Shared_Asset_Thread',
      captured_at_device: minsAgo(55),
      server_received_at: minsAgo(54),
      upload_status: 'Synced',
    },
  ]

  if (!assetId) return all
  return all.filter(item => item.asset_id === assetId)
}

export function buildSeedOperationsMessages(channelId: string): OpsChatMessage[] {
  const now = new Date()
  const minsAgo = (m: number) => new Date(now.getTime() - m * 60_000).toISOString()

  if (channelId === 'asset-ASSET-AAR-DIALYSIS') {
    return [
      {
        message_id: 'msg-aar-1',
        idempotency_key: 'seed-aar-1',
        channel_id: channelId,
        asset_id: 'ASSET-AAR-DIALYSIS',
        job_card_id: null,
        parent_message_id: null,
        sender_type: 'ENGINE_PROGRAM',
        sender_id: 'purveyor_engine',
        sender_name: 'Purveyor Engine',
        sender_role_badge: 'Engine',
        message_kind: 'FILTER_CHANGE_ALERT',
        body_text: 'Filter Replacement Alert: RO Membrane 4040 has reached 96% life (4.0% remaining). Replacement job card recommended.',
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: {
          unit_id: 'fu-aar-ro4040',
          status: 'REPLACEMENT_DUE',
          remaining_life_pct: 4.0,
          recommended_action: 'Create Replacement Job Card',
        },
        occurred_at_device: minsAgo(90),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(90),
        sync_status: 'Synced',
      },
      {
        message_id: 'msg-aar-2',
        idempotency_key: 'seed-aar-2',
        channel_id: channelId,
        asset_id: 'ASSET-AAR-DIALYSIS',
        job_card_id: 'JC-2026-0108',
        parent_message_id: null,
        sender_type: 'HUMAN_OPERATOR',
        sender_id: 'op-aar',
        sender_name: 'AAR Biomedical Operator',
        sender_role_badge: 'Operator',
        message_kind: 'PHOTO_NOTE',
        body_text: 'Differential pressure spike across Stage 2 RO vessel (155 psi)',
        attachment_url: 'https://placehold.co/960x640/92400e/ffffff?text=RO+Vessel+Pressure+Spike+155+psi',
        attachment_local_uri: null,
        structured_payload: {
          attachment_id: 'att-aar-fault',
          photo_tag: 'Fault_Evidence',
          visibility: 'Shared_Asset_Thread',
          thumbnail_url: 'https://placehold.co/360x240/92400e/ffffff?text=Fault+Evidence',
          remote_url: 'https://placehold.co/960x640/92400e/ffffff?text=RO+Vessel+Pressure+Spike+155+psi',
          file_size_bytes: 311000,
          caption: 'Differential pressure spike across Stage 2 RO vessel (155 psi)',
        },
        occurred_at_device: minsAgo(55),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(54),
        sync_status: 'Synced',
      },
      {
        message_id: 'msg-aar-3',
        idempotency_key: 'seed-aar-3',
        channel_id: channelId,
        asset_id: 'ASSET-AAR-DIALYSIS',
        job_card_id: 'JC-2026-0108',
        parent_message_id: null,
        sender_type: 'ENGINE_PROGRAM',
        sender_id: 'purveyor_engine',
        sender_name: 'Purveyor Engine',
        sender_role_badge: 'Engine',
        message_kind: 'FOLLOW_UP_CALL_CARD',
        body_text: 'Follow-Up Call Reminder: Call Dr. Mercy Njoroge (+254712340118) — Confirm dialysis theatre shutdown window for membrane swap',
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: {
          card_title: 'Follow-Up Call Reminder: Call Dr. Mercy Njoroge',
          contact_name: 'Dr. Mercy Njoroge',
          contact_phone: '+254712340118',
          reason: 'Confirm dialysis theatre shutdown window for membrane swap',
          assigned_to: 'Purveyor Support Desk',
          due_at_utc: minsAgo(-120),
        },
        occurred_at_device: minsAgo(42),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(42),
        sync_status: 'Synced',
      },
    ]
  }

  if (channelId === 'job-JC-2026-0412') {
    return [
      {
        message_id: 'msg-job-1',
        idempotency_key: 'seed-job-1',
        channel_id: channelId,
        asset_id: null,
        job_card_id: 'jc-2026-0412',
        parent_message_id: null,
        sender_type: 'ENGINE_PROGRAM',
        sender_id: 'purveyor_engine',
        sender_name: 'Purveyor Engine',
        sender_role_badge: 'Engine',
        message_kind: 'JOB_CARD_EVENT',
        body_text: 'Standalone Job Card JC-2026-0412 dispatched to tech-01 • Site: AquaCare Clinic — Machakos Town • Total: KES 26,500',
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: {
          job_card_no: 'JC-2026-0412',
          status: 'Assigned',
          grand_total: 26500,
          assigned_technician: 'tech-01',
        },
        occurred_at_device: minsAgo(120),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(120),
        sync_status: 'Synced',
      },
      {
        message_id: 'msg-job-2',
        idempotency_key: 'seed-job-2',
        channel_id: channelId,
        asset_id: null,
        job_card_id: 'jc-2026-0412',
        parent_message_id: null,
        sender_type: 'HUMAN_TECH',
        sender_id: 'tech-01',
        sender_name: 'Samuel Kamau',
        sender_role_badge: 'Tech',
        message_kind: 'TEXT',
        body_text: 'En route to AquaCare Clinic with replacement dosing solenoid and UV sleeve.',
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: {},
        occurred_at_device: minsAgo(95),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(95),
        sync_status: 'Synced',
      },
    ]
  }

  if (channelId !== 'asset-ASSET-ICETIC-RO1000') {
    const assetCode = channelId.replace(/^asset-/, '')
    return [
      {
        message_id: `msg-init-${channelId}`,
        idempotency_key: `seed-init-${channelId}`,
        channel_id: channelId,
        asset_id: channelId.startsWith('asset-') ? assetCode : null,
        job_card_id: null,
        parent_message_id: null,
        sender_type: 'ENGINE_PROGRAM',
        sender_id: 'purveyor_engine',
        sender_name: 'Purveyor Engine',
        sender_role_badge: 'Engine',
        message_kind: 'ASSET_COMMISSIONED_CARD',
        body_text: `Asset channel ${channelId} is active and ready for technician chat, photo evidence, and meter captures.`,
        attachment_url: null,
        attachment_local_uri: null,
        structured_payload: { status: 'Active' },
        occurred_at_device: minsAgo(240),
        monotonic_elapsed_ms: 0,
        server_received_at: minsAgo(240),
        sync_status: 'Synced',
      },
    ]
  }

  return [
    {
      message_id: 'msg-icetic-1',
      idempotency_key: 'seed-icetic-1',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: null,
      parent_message_id: null,
      sender_type: 'ENGINE_PROGRAM',
      sender_id: 'purveyor_engine',
      sender_name: 'Purveyor Engine',
      sender_role_badge: 'Engine',
      message_kind: 'FILTER_CHANGE_ALERT',
      body_text: 'Consumable shelf-life warning: 20" Jumbo Sediment 5µ has reached 84% cumulative throughput (16% remaining).',
      attachment_url: null,
      attachment_local_uri: null,
      structured_payload: {
        status: 'WARNING',
        remaining_life_pct: 16,
        unit_name: '20" Jumbo Sediment 5µ',
      },
      occurred_at_device: minsAgo(190),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(190),
      sync_status: 'Synced',
    },
    {
      message_id: 'msg-icetic-2',
      idempotency_key: 'seed-icetic-2',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: 'JC-2026-0264',
      parent_message_id: null,
      sender_type: 'HUMAN_TECH',
      sender_id: 'tech-01',
      sender_name: 'Samuel Kamau',
      sender_role_badge: 'Tech',
      message_kind: 'PHOTO_NOTE',
      body_text: 'RO 1000LPH pressure manifold before quarterly cartridge swap',
      attachment_url: 'https://placehold.co/960x640/0f766e/ffffff?text=RO+Manifold+Before+Work',
      attachment_local_uri: null,
      structured_payload: {
        attachment_id: 'att-icetic-before',
        photo_tag: 'Before_Work',
        visibility: 'Shared_Asset_Thread',
        thumbnail_url: 'https://placehold.co/360x240/0f766e/ffffff?text=Before+Work',
        remote_url: 'https://placehold.co/960x640/0f766e/ffffff?text=RO+Manifold+Before+Work',
        file_size_bytes: 248000,
        caption: 'RO 1000LPH pressure manifold before quarterly cartridge swap',
      },
      occurred_at_device: minsAgo(155),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(154),
      sync_status: 'Synced',
    },
    {
      message_id: 'msg-icetic-3',
      idempotency_key: 'seed-icetic-3',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: null,
      parent_message_id: null,
      sender_type: 'HUMAN_OPERATOR',
      sender_id: 'op-grace',
      sender_name: 'Grace Wanjiku',
      sender_role_badge: 'Operator',
      message_kind: 'VOLUME_CAPTURE_CARD',
      body_text: 'Daily permeate meter reading logged: 14,820 m³ (+19.4 m³ today) · Conductivity 4.04 µS/cm.',
      attachment_url: 'https://placehold.co/960x640/155e75/ffffff?text=Permeate+Meter+14820+m3',
      attachment_local_uri: null,
      structured_payload: {
        attachment_id: 'att-icetic-meter',
        photo_tag: 'Meter_Reading',
        visibility: 'Shared_Asset_Thread',
        cumulative_m3: 14820,
        delta_m3: 19.4,
        conductivity_us_cm: 4.04,
      },
      occurred_at_device: minsAgo(68),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(67),
      sync_status: 'Synced',
    },
    {
      message_id: 'msg-icetic-4',
      idempotency_key: 'seed-icetic-4',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: 'JC-2026-0264',
      parent_message_id: null,
      sender_type: 'HUMAN_TECH',
      sender_id: 'tech-01',
      sender_name: 'Samuel Kamau',
      sender_role_badge: 'Tech',
      message_kind: 'INVENTORY_REQUEST_CARD',
      body_text: 'Parts Requested (Immediate On Site): 20" Jumbo Sediment 5µ ×2 Nos, 10" CTO Carbon Block ×2 Nos',
      attachment_url: null,
      attachment_local_uri: null,
      structured_payload: {
        request_id: 'invreq-seed-0264',
        job_card_id: 'JC-2026-0264',
        asset_id: 'ASSET-ICETIC-RO1000',
        status: 'Pending_Inventory_Approval',
        urgency: 'Immediate_On_Site',
        fulfillment_mode: 'Tech_Pickup',
        lines: [
          {
            line_id: 'line-1',
            erpnext_item_code: 'FLT-SED-20J-5U',
            item_name: '20" Jumbo Sediment 5µ',
            requested_qty: 2,
            uom: 'Nos',
            unit_rate_hint: 2800,
          },
          {
            line_id: 'line-2',
            erpnext_item_code: 'FLT-CTO-10',
            item_name: '10" CTO Carbon Block',
            requested_qty: 2,
            uom: 'Nos',
            unit_rate_hint: 1950,
          },
        ],
      },
      occurred_at_device: minsAgo(48),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(48),
      sync_status: 'Synced',
    },
    {
      message_id: 'msg-icetic-5',
      idempotency_key: 'seed-icetic-5',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: 'JC-2026-0264',
      parent_message_id: null,
      sender_type: 'HUMAN_TECH',
      sender_id: 'tech-01',
      sender_name: 'Samuel Kamau',
      sender_role_badge: 'Tech',
      message_kind: 'PHOTO_NOTE',
      body_text: 'Machakos zone fuel & toll receipt — KES 4,200 (Internal Ops)',
      attachment_url: 'https://placehold.co/960x640/7f1d1d/ffffff?text=Internal+Transport+Receipt+KES+4200',
      attachment_local_uri: null,
      structured_payload: {
        attachment_id: 'att-icetic-receipt',
        photo_tag: 'Receipt',
        visibility: 'Internal_Ops_Only',
        thumbnail_url: 'https://placehold.co/360x240/7f1d1d/ffffff?text=Internal+Receipt',
        remote_url: 'https://placehold.co/960x640/7f1d1d/ffffff?text=Internal+Transport+Receipt+KES+4200',
        file_size_bytes: 96000,
        caption: 'Machakos zone fuel & toll receipt — KES 4,200 (Internal Ops)',
      },
      occurred_at_device: minsAgo(38),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(37),
      sync_status: 'Synced',
    },
    {
      message_id: 'msg-icetic-6',
      idempotency_key: 'seed-icetic-6',
      channel_id: channelId,
      asset_id: 'ASSET-ICETIC-RO1000',
      job_card_id: 'JC-2026-0264',
      parent_message_id: null,
      sender_type: 'ENGINE_PROGRAM',
      sender_id: 'purveyor_engine',
      sender_name: 'Purveyor Engine',
      sender_role_badge: 'Engine',
      message_kind: 'JOB_CARD_EVENT',
      body_text: 'Job Card JC-2026-0264 completed and awaiting client sign-off • Billable Total: KES 78,500',
      attachment_url: null,
      attachment_local_uri: null,
      structured_payload: {
        job_card_no: 'JC-2026-0264',
        status: 'Pending Client Sign-off',
        grand_total: 78500,
      },
      occurred_at_device: minsAgo(14),
      monotonic_elapsed_ms: 0,
      server_received_at: minsAgo(14),
      sync_status: 'Synced',
    },
  ]
}
