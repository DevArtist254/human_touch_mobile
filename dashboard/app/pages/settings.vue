<script setup lang="ts">
interface ErpNextSettings {
  base_url: string
  api_email: string
  has_password: boolean
  password_masked: string
  is_configured: boolean
  enabled: boolean
  auto_push_on_events: boolean
  default_company: string
  default_warehouse: string
  default_price_list: string
  sync_items_catalog: boolean
  sync_customers: boolean
  sync_stock_entries: boolean
  sync_sales_invoices: boolean
  sync_material_requests: boolean
  sync_assets_and_boms: boolean
  last_test_at: string | null
  last_test_status: string
  last_test_message: string
  last_verified_user: string | null
  last_sync_at: string | null
  last_sync_status: string
  last_sync_summary: Record<string, any>
  updated_at: string | null
  updated_by: string
}

interface ErpNextStats {
  synced_items_count: number
  synced_customers_count: number
  unsynced_stock_entries: number
  unsynced_sales_invoices: number
  unsynced_material_requests: number
  total_pending_outbound: number
}

interface ErpNextSyncLog {
  log_id: string
  action: string
  direction: string
  status: string
  pulled_items: number
  pulled_customers: number
  pushed_documents: number
  failed_documents: number
  message: string
  details: Record<string, any>
  triggered_by: string
  started_at: string
  finished_at: string
}

interface ErpNextOverviewResponse {
  settings: ErpNextSettings
  stats: ErpNextStats
  logs: ErpNextSyncLog[]
  server_time_utc?: string
  test_result?: {
    ok: boolean
    status_code: number | null
    logged_user: string | null
    full_name: string | null
    roles_count: number | null
    versions: Record<string, string>
    latency_ms: number
    message: string
    error: string | null
  }
  sync_result?: {
    status: string
    pulled_items: number
    pulled_customers: number
    pushed_stock_entries: number
    pushed_sales_invoices: number
    pushed_material_requests: number
    pushed_documents: number
    failed_documents: number
    warnings: string[]
    errors: string[]
  }
  message?: string
}

const colorMode = useColorMode()
const toast = useToast()
const theme = ref(colorMode.preference)

const notifications = ref({
  email: true,
  push: false,
})

const userInfo = ref({
  name: '',
  email: 'user@example.com',
  twoFactorEnabled: false,
})

const privacySettings = ref({
  analyticsConsent: true,
})

// --- ERPNext Integration State ---
const erpLoading = ref(false)
const erpSaving = ref(false)
const erpTesting = ref(false)
const erpSyncing = ref(false)
const erpError = ref<string | null>(null)
const showApiPassword = ref(false)

const erpForm = ref({
  base_url: '',
  api_email: '',
  api_password: '',
  enabled: false,
  auto_push_on_events: true,
  default_company: '',
  default_warehouse: 'Main Depot - PURV',
  default_price_list: 'Standard Selling',
  sync_items_catalog: true,
  sync_customers: true,
  sync_stock_entries: true,
  sync_sales_invoices: true,
  sync_material_requests: true,
  sync_assets_and_boms: true,
})

const erpMeta = ref<ErpNextSettings | null>(null)
const erpStats = ref<ErpNextStats>({
  synced_items_count: 0,
  synced_customers_count: 0,
  unsynced_stock_entries: 0,
  unsynced_sales_invoices: 0,
  unsynced_material_requests: 0,
  total_pending_outbound: 0,
})
const erpLogs = ref<ErpNextSyncLog[]>([])
const lastTestBanner = ref<ErpNextOverviewResponse['test_result'] | null>(null)
const lastSyncBanner = ref<ErpNextOverviewResponse['sync_result'] | null>(null)

// Synced records inspector tabs
const inspectorTab = ref<'logs' | 'items' | 'customers'>('logs')
const syncedItems = ref<Array<Record<string, any>>>([])
const syncedCustomers = ref<Array<Record<string, any>>>([])
const inspectorLoading = ref(false)
const inspectorSearch = ref('')

function applyOverview(res: ErpNextOverviewResponse) {
  if (res.settings) {
    erpMeta.value = res.settings
    erpForm.value = {
      base_url: res.settings.base_url || '',
      api_email: res.settings.api_email || '',
      api_password: '',
      enabled: Boolean(res.settings.enabled),
      auto_push_on_events: Boolean(res.settings.auto_push_on_events),
      default_company: res.settings.default_company || '',
      default_warehouse: res.settings.default_warehouse || 'Main Depot - PURV',
      default_price_list: res.settings.default_price_list || 'Standard Selling',
      sync_items_catalog: Boolean(res.settings.sync_items_catalog),
      sync_customers: Boolean(res.settings.sync_customers),
      sync_stock_entries: Boolean(res.settings.sync_stock_entries),
      sync_sales_invoices: Boolean(res.settings.sync_sales_invoices),
      sync_material_requests: Boolean(res.settings.sync_material_requests),
      sync_assets_and_boms: Boolean(res.settings.sync_assets_and_boms),
    }
  }
  if (res.stats) {
    erpStats.value = res.stats
  }
  if (Array.isArray(res.logs)) {
    erpLogs.value = res.logs
  }
}

async function loadErpNextSettings() {
  erpLoading.value = true
  erpError.value = null
  try {
    const res = await $fetch<ErpNextOverviewResponse>('/api/settings/erpnext')
    applyOverview(res)
  } catch (err: any) {
    erpError.value = err?.data?.statusMessage || err?.statusMessage || 'Unable to load ERPNext settings from backend.'
  } finally {
    erpLoading.value = false
  }
}

async function loadInspectorData() {
  if (inspectorTab.value === 'logs') return
  inspectorLoading.value = true
  try {
    const params = new URLSearchParams({ limit: '100' })
    if (inspectorSearch.value.trim()) params.set('search', inspectorSearch.value.trim())
    if (inspectorTab.value === 'items') {
      const res = await $fetch<{ items: Array<Record<string, any>> }>(`/api/settings/erpnext/items?${params.toString()}`)
      syncedItems.value = res.items || []
    } else if (inspectorTab.value === 'customers') {
      const res = await $fetch<{ customers: Array<Record<string, any>> }>(`/api/settings/erpnext/customers?${params.toString()}`)
      syncedCustomers.value = res.customers || []
    }
  } catch {
    // Keep previous table state cleanly
  } finally {
    inspectorLoading.value = false
  }
}

watch(inspectorTab, () => {
  loadInspectorData()
})

const connectionStatusBadge = computed(() => {
  const s = erpMeta.value
  if (!s || !s.is_configured) {
    return { label: 'Not Configured', color: 'neutral' as const, dot: 'bg-neutral-400' }
  }
  if (s.last_test_status === 'CONNECTED' && s.enabled) {
    return { label: 'Connected & Active', color: 'success' as const, dot: 'bg-emerald-500 animate-pulse' }
  }
  if (s.last_test_status === 'CONNECTED') {
    return { label: 'Verified (Sync Paused)', color: 'info' as const, dot: 'bg-[#22B8DC]' }
  }
  if (s.last_test_status === 'FAILED') {
    return { label: 'Connection Failed', color: 'error' as const, dot: 'bg-[#CC0A16]' }
  }
  return { label: 'Configured — Unverified', color: 'warning' as const, dot: 'bg-amber-500' }
})

const validateEmail = (email: string): boolean => {
  const emailRegex = /^[^\s@]+@[^\s@]+\.[^\s@]+$/
  return emailRegex.test(email.trim())
}

const validateUrl = (url: string): boolean => {
  try {
    const parsed = new URL(url.trim())
    return parsed.protocol === 'https:' || parsed.protocol === 'http:'
  } catch {
    return false
  }
}

async function saveErpNextSettings(clearPassword = false) {
  const url = erpForm.value.base_url.trim()
  const email = erpForm.value.api_email.trim()

  if (url && !validateUrl(url)) {
    toast.add({
      title: 'Invalid ERPNext URL',
      description: 'URL must start with https:// or http:// (e.g. https://erp.yourcompany.com).',
      color: 'error',
    })
    return
  }
  if (email && !validateEmail(email)) {
    toast.add({
      title: 'Invalid API Email',
      description: 'Enter a valid ERPNext user email address.',
      color: 'error',
    })
    return
  }

  erpSaving.value = true
  erpError.value = null
  try {
    const payload: Record<string, any> = {
      base_url: url,
      api_email: email,
      clear_password: clearPassword,
      enabled: clearPassword ? false : erpForm.value.enabled,
      auto_push_on_events: erpForm.value.auto_push_on_events,
      default_company: erpForm.value.default_company.trim(),
      default_warehouse: erpForm.value.default_warehouse.trim(),
      default_price_list: erpForm.value.default_price_list.trim(),
      sync_items_catalog: erpForm.value.sync_items_catalog,
      sync_customers: erpForm.value.sync_customers,
      sync_stock_entries: erpForm.value.sync_stock_entries,
      sync_sales_invoices: erpForm.value.sync_sales_invoices,
      sync_material_requests: erpForm.value.sync_material_requests,
      sync_assets_and_boms: erpForm.value.sync_assets_and_boms,
    }
    if (!clearPassword && erpForm.value.api_password) {
      payload.api_password = erpForm.value.api_password
    }

    const res = await $fetch<ErpNextOverviewResponse>('/api/settings/erpnext', {
      method: 'PUT',
      body: payload,
    })
    applyOverview(res)
    toast.add({
      title: clearPassword ? 'ERPNext Password Cleared' : 'ERPNext Settings Saved',
      description: clearPassword
        ? 'Saved API password removed and live sync paused.'
        : 'ERPNext URL, API email, encrypted password, and sync preferences have been saved.',
      color: 'success',
    })
  } catch (err: any) {
    const msg = err?.data?.message || err?.data?.statusMessage || err?.statusMessage || 'Failed to save ERPNext settings.'
    erpError.value = msg
    toast.add({ title: 'Save Failed', description: msg, color: 'error' })
  } finally {
    erpSaving.value = false
  }
}

async function testErpNextConnection() {
  const url = erpForm.value.base_url.trim()
  const email = erpForm.value.api_email.trim()
  if (!url || !validateUrl(url)) {
    toast.add({
      title: 'Missing or Invalid URL',
      description: 'Enter a valid ERPNext URL (https://...) before testing.',
      color: 'error',
    })
    return
  }
  if (!email || !validateEmail(email)) {
    toast.add({
      title: 'Missing or Invalid API Email',
      description: 'Enter the ERPNext API user email before testing.',
      color: 'error',
    })
    return
  }
  if (!erpForm.value.api_password && !erpMeta.value?.has_password) {
    toast.add({
      title: 'API Password Required',
      description: 'Enter the ERPNext API password to test authentication.',
      color: 'error',
    })
    return
  }

  erpTesting.value = true
  erpError.value = null
  lastTestBanner.value = null
  try {
    const body: Record<string, any> = {
      base_url: url,
      api_email: email,
    }
    if (erpForm.value.api_password) {
      body.api_password = erpForm.value.api_password
    }
    const res = await $fetch<ErpNextOverviewResponse>('/api/settings/erpnext/test', {
      method: 'POST',
      body,
    })
    const typedPassword = erpForm.value.api_password
    applyOverview(res)
    if (typedPassword) {
      erpForm.value.api_password = typedPassword
    }
    lastTestBanner.value = res.test_result || null

    if (res.test_result?.ok) {
      toast.add({
        title: 'ERPNext Connection Verified',
        description: `${res.test_result.message} (${res.test_result.latency_ms}ms)`,
        color: 'success',
      })
    } else {
      toast.add({
        title: 'ERPNext Connection Failed',
        description: res.test_result?.message || 'Authentication rejected by ERPNext.',
        color: 'error',
      })
    }
  } catch (err: any) {
    const msg = err?.data?.message || err?.data?.statusMessage || err?.statusMessage || 'Connection test failed.'
    erpError.value = msg
    toast.add({ title: 'Connection Error', description: msg, color: 'error' })
  } finally {
    erpTesting.value = false
  }
}

async function runErpNextSyncNow() {
  if (!erpMeta.value?.is_configured) {
    toast.add({
      title: 'Save Configuration First',
      description: 'Save your ERPNext URL, API Email, and API Password before syncing.',
      color: 'warning',
    })
    return
  }

  erpSyncing.value = true
  erpError.value = null
  lastSyncBanner.value = null
  try {
    const res = await $fetch<ErpNextOverviewResponse>('/api/settings/erpnext/sync', {
      method: 'POST',
      body: {
        pull_items: erpForm.value.sync_items_catalog,
        pull_customers: erpForm.value.sync_customers,
        push_pending: true,
        limit: 250,
      },
    })
    applyOverview(res)
    lastSyncBanner.value = res.sync_result || null
    if (inspectorTab.value !== 'logs') {
      await loadInspectorData()
    }

    const status = res.sync_result?.status || 'SUCCESS'
    toast.add({
      title: status === 'FAILED' ? 'ERPNext Sync Failed' : status === 'PARTIAL' ? 'ERPNext Sync Completed with Warnings' : 'ERPNext Sync Complete',
      description: res.message || 'Bidirectional ERPNext sync finished.',
      color: status === 'FAILED' ? 'error' : status === 'PARTIAL' ? 'warning' : 'success',
    })
  } catch (err: any) {
    const msg = err?.data?.message || err?.data?.statusMessage || err?.statusMessage || 'Sync failed.'
    erpError.value = msg
    toast.add({ title: 'Sync Failed', description: msg, color: 'error' })
  } finally {
    erpSyncing.value = false
  }
}

function formatDateTime(iso: string | null | undefined): string {
  if (!iso) return 'Never'
  try {
    return new Date(iso).toLocaleString('en-KE', {
      month: 'short',
      day: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    })
  } catch {
    return iso
  }
}

function logStatusColor(status: string): 'success' | 'warning' | 'error' | 'neutral' {
  if (status === 'SUCCESS') return 'success'
  if (status === 'PARTIAL') return 'warning'
  if (status === 'FAILED') return 'error'
  return 'neutral'
}

// --- General & Account Handlers ---
const validateName = (name: string): boolean => name.trim().length >= 2

const saveUserInfo = async () => {
  try {
    if (!validateName(userInfo.value.name)) {
      throw new Error('Name must be at least 2 characters long')
    }
    if (!validateEmail(userInfo.value.email)) {
      throw new Error('Please enter a valid email address')
    }

    toast.add({
      title: 'Success',
      description: 'Account settings saved successfully',
      color: 'success',
    })
  } catch (error) {
    toast.add({
      title: 'Validation Error',
      description: error instanceof Error ? error.message : 'Invalid input',
      color: 'error',
    })
  }
}

const changeTheme = (value: string) => {
  try {
    if (!['light', 'dark', 'system'].includes(value)) {
      throw new Error('Invalid theme value')
    }
    theme.value = value
    colorMode.preference = value
  } catch {
    toast.add({
      title: 'Settings Error',
      description: 'Failed to change theme',
      color: 'error',
    })
  }
}

// --- Operator OTP Delivery Integrator & Test Generator State ---
interface OtpDeliverySettings {
  sms_enabled: boolean
  sms_provider: 'africas_talking' | 'twilio' | 'custom_http'
  sms_api_url: string
  sms_username_or_sid: string
  has_sms_api_key: boolean
  sms_api_key_masked: string
  sms_sender_id: string
  sms_sandbox: boolean
  sms_is_configured: boolean
  sms_last_test_at: string | null
  sms_last_test_status: string
  sms_last_test_message: string
  email_enabled: boolean
  email_provider: 'smtp' | 'resend' | 'sendgrid' | 'custom_http'
  email_api_url: string
  email_smtp_host: string
  email_smtp_port: number
  email_smtp_use_tls: boolean
  email_username: string
  has_email_secret: boolean
  email_secret_masked: string
  email_from_address: string
  email_from_name: string
  email_is_configured: boolean
  email_last_test_at: string | null
  email_last_test_status: string
  email_last_test_message: string
  allow_test_generator: boolean
  sandbox_approved_contacts: string[]
  otp_template_sms: string
  otp_template_email_subject: string
  otp_ttl_seconds: number
  updated_at: string | null
  updated_by: string
}

interface OtpQrTargetContact {
  contact_name: string
  phone: string | null
  email: string | null
  role: string
}

interface OtpQrTarget {
  asset_id: string
  qr_token_id: string
  site_name: string
  geofence_radius_m: number
  contacts: OtpQrTargetContact[]
}

interface OtpDeliveryLog {
  log_id: string
  channel: string
  provider: string
  recipient_masked: string
  asset_id: string | null
  challenge_id: string | null
  purpose: string
  status: string
  provider_message_id: string | null
  latency_ms: number
  message: string
  triggered_by: string
  created_at: string
}

interface OtpGeneratedResult {
  mode: 'asset_qr' | 'standalone'
  verifiable_on_login: boolean
  sandbox_id?: string | null
  sandbox_approved?: boolean
  challenge_id: string | null
  qr_token_id: string | null
  asset_id: string
  site_name?: string
  geofence_radius_m?: number
  qr_payload?: string
  contact: string | null
  contact_name?: string
  role: string | null
  channel: 'sms' | 'email' | 'sandbox_app'
  otp_code: string
  expires_at: string
  ttl_seconds: number
  server_issued_at: string
  delivery: {
    ok: boolean
    channel: string
    provider: string
    status: string
    provider_message_id: string | null
    latency_ms: number
    message: string
    error: string | null
  }
}

interface OtpOverviewResponse {
  settings: OtpDeliverySettings
  stats: {
    sent_24h: number
    failed_24h: number
    generated_test_24h: number
    sms_sent_24h: number
    email_sent_24h: number
  }
  logs: OtpDeliveryLog[]
  qr_targets: OtpQrTarget[]
  test_result?: {
    ok: boolean
    channel: string
    provider: string
    status: string
    provider_message_id: string | null
    latency_ms: number
    message: string
    error: string | null
    test_otp_preview: string
    recipient_masked: string
  }
  generated?: OtpGeneratedResult
  message?: string
}

const otpLoading = ref(false)
const otpSaving = ref(false)
const otpTestingChannel = ref<'sms' | 'email' | null>(null)
const otpGenerating = ref(false)
const otpError = ref<string | null>(null)
const otpTab = ref<'generator' | 'sms' | 'email' | 'logs'>('generator')
const showSmsApiKey = ref(false)
const showEmailSecret = ref(false)

const otpMeta = ref<OtpDeliverySettings | null>(null)
const otpStats = ref({
  sent_24h: 0,
  failed_24h: 0,
  generated_test_24h: 0,
  sms_sent_24h: 0,
  email_sent_24h: 0,
})
const otpLogs = ref<OtpDeliveryLog[]>([])
const otpQrTargets = ref<OtpQrTarget[]>([])
const otpLastTestBanner = ref<OtpOverviewResponse['test_result'] | null>(null)
const generatedOtp = ref<OtpGeneratedResult | null>(null)
const generatedCountdownSec = ref(0)
let otpCountdownTimer: ReturnType<typeof setInterval> | null = null

const otpForm = ref({
  sms_enabled: false,
  sms_provider: 'africas_talking' as 'africas_talking' | 'twilio' | 'custom_http',
  sms_api_url: '',
  sms_username_or_sid: '',
  sms_api_key: '',
  sms_sender_id: 'PURVEYOR',
  sms_sandbox: false,
  email_enabled: false,
  email_provider: 'smtp' as 'smtp' | 'resend' | 'sendgrid' | 'custom_http',
  email_api_url: '',
  email_smtp_host: '',
  email_smtp_port: 587,
  email_smtp_use_tls: true,
  email_username: '',
  email_secret: '',
  email_from_address: '',
  email_from_name: 'Purveyor Operations',
  allow_test_generator: true,
  sandbox_approved_contacts: [] as string[],
  otp_template_sms:
    'Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share.',
  otp_template_email_subject: 'Purveyor Operator Login Code ({asset_id})',
})

const otpTestInputs = ref({
  smsRecipient: '',
  emailRecipient: '',
})

const sandboxApprovalInput = ref('')
const sandboxApprovalSaving = ref(false)

const otpGeneratorForm = ref({
  mode: 'asset_qr' as 'asset_qr' | 'standalone',
  asset_id: '',
  contact: '',
  channel: 'sms' as 'sms' | 'email' | 'sandbox_app',
  deliver_via_provider: false,
})

function normalizeContactForCompare(raw: string): string {
  const trimmed = (raw || '').trim()
  if (!trimmed) return ''
  if (trimmed.includes('@')) return trimmed.toLowerCase()
  const cleaned = trimmed.replace(/[\s\-()]/g, '')
  if (/^0[17]\d{8}$/.test(cleaned)) return `+254${cleaned.slice(1)}`
  if (/^254\d{9}$/.test(cleaned)) return `+${cleaned}`
  if (/^\+\d{7,15}$/.test(cleaned)) return cleaned
  return cleaned.toLowerCase()
}

const approvedSandboxContacts = computed(() => otpMeta.value?.sandbox_approved_contacts || otpForm.value.sandbox_approved_contacts || [])

const isEnteredContactSandboxApproved = computed(() => {
  const canonical = normalizeContactForCompare(otpGeneratorForm.value.contact)
  if (!canonical) return false
  return approvedSandboxContacts.value.some(c => normalizeContactForCompare(c) === canonical)
})

const unapprovedQrContacts = computed(() => {
  const seen = new Set<string>(approvedSandboxContacts.value.map(c => normalizeContactForCompare(c)))
  const items: Array<{ label: string; contact: string; assetId: string }> = []
  for (const target of otpQrTargets.value) {
    for (const c of target.contacts || []) {
      const value = c.phone || c.email || ''
      const canonical = normalizeContactForCompare(value)
      if (!canonical || seen.has(canonical)) continue
      seen.add(canonical)
      items.push({
        label: `${c.contact_name} (${value})`,
        contact: value,
        assetId: target.asset_id,
      })
    }
  }
  return items.slice(0, 8)
})

const selectedQrTarget = computed(() =>
  otpQrTargets.value.find(t => t.asset_id === otpGeneratorForm.value.asset_id) || null,
)

watch(
  () => otpGeneratorForm.value.mode,
  (mode) => {
    if (mode === 'standalone' && !otpMeta.value?.sms_enabled && !otpMeta.value?.email_enabled) {
      otpGeneratorForm.value.channel = 'sandbox_app'
      otpGeneratorForm.value.deliver_via_provider = false
    }
  },
)

watch(
  () => otpGeneratorForm.value.channel,
  (ch) => {
    if (ch === 'sandbox_app') {
      otpGeneratorForm.value.deliver_via_provider = false
    }
  },
)

watch(
  () => otpGeneratorForm.value.asset_id,
  () => {
    const target = selectedQrTarget.value
    if (!target || target.contacts.length === 0) return
    const first = target.contacts[0]
    if (!first) return
    otpGeneratorForm.value.contact = first.phone || first.email || ''
    if (otpGeneratorForm.value.channel === 'sandbox_app') return
    if (!first.phone && first.email) {
      otpGeneratorForm.value.channel = 'email'
    } else if (first.phone) {
      otpGeneratorForm.value.channel = 'sms'
    }
  },
)

const smsStatusBadge = computed(() => {
  const s = otpMeta.value
  if (!s || !s.sms_is_configured) return { label: 'SMS: Not Configured', dot: 'bg-neutral-400' }
  if (s.sms_enabled && s.sms_last_test_status === 'CONNECTED') return { label: 'SMS: Active & Verified', dot: 'bg-emerald-500 animate-pulse' }
  if (s.sms_enabled) return { label: 'SMS: Active', dot: 'bg-[#22B8DC]' }
  if (s.sms_last_test_status === 'FAILED') return { label: 'SMS: Test Failed', dot: 'bg-[#CC0A16]' }
  return { label: 'SMS: Saved (Paused)', dot: 'bg-amber-500' }
})

const emailStatusBadge = computed(() => {
  const s = otpMeta.value
  if (!s || !s.email_is_configured) return { label: 'Email: Not Configured', dot: 'bg-neutral-400' }
  if (s.email_enabled && s.email_last_test_status === 'CONNECTED') return { label: 'Email: Active & Verified', dot: 'bg-emerald-500 animate-pulse' }
  if (s.email_enabled) return { label: 'Email: Active', dot: 'bg-[#22B8DC]' }
  if (s.email_last_test_status === 'FAILED') return { label: 'Email: Test Failed', dot: 'bg-[#CC0A16]' }
  return { label: 'Email: Saved (Paused)', dot: 'bg-amber-500' }
})

function startGeneratedCountdown(expiresAtIso: string) {
  if (otpCountdownTimer) clearInterval(otpCountdownTimer)
  const update = () => {
    const diff = Math.max(0, Math.floor((new Date(expiresAtIso).getTime() - Date.now()) / 1000))
    generatedCountdownSec.value = diff
    if (diff <= 0 && otpCountdownTimer) {
      clearInterval(otpCountdownTimer)
      otpCountdownTimer = null
    }
  }
  update()
  otpCountdownTimer = setInterval(update, 1000)
}

function formatCountdown(sec: number): string {
  const m = Math.floor(sec / 60)
  const s = sec % 60
  return `${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`
}

function applyOtpOverview(res: OtpOverviewResponse) {
  if (res.settings) {
    otpMeta.value = res.settings
    otpForm.value = {
      sms_enabled: Boolean(res.settings.sms_enabled),
      sms_provider: res.settings.sms_provider || 'africas_talking',
      sms_api_url: res.settings.sms_api_url || '',
      sms_username_or_sid: res.settings.sms_username_or_sid || '',
      sms_api_key: '',
      sms_sender_id: res.settings.sms_sender_id || 'PURVEYOR',
      sms_sandbox: Boolean(res.settings.sms_sandbox),
      email_enabled: Boolean(res.settings.email_enabled),
      email_provider: res.settings.email_provider || 'smtp',
      email_api_url: res.settings.email_api_url || '',
      email_smtp_host: res.settings.email_smtp_host || '',
      email_smtp_port: Number(res.settings.email_smtp_port) || 587,
      email_smtp_use_tls: Boolean(res.settings.email_smtp_use_tls),
      email_username: res.settings.email_username || '',
      email_secret: '',
      email_from_address: res.settings.email_from_address || '',
      email_from_name: res.settings.email_from_name || 'Purveyor Operations',
      allow_test_generator: Boolean(res.settings.allow_test_generator),
      sandbox_approved_contacts: Array.isArray(res.settings.sandbox_approved_contacts)
        ? [...res.settings.sandbox_approved_contacts]
        : [],
      otp_template_sms:
        res.settings.otp_template_sms ||
        'Purveyor verification code for {asset_id}: {otp}. Valid for {ttl_minutes} min. Do not share.',
      otp_template_email_subject:
        res.settings.otp_template_email_subject || 'Purveyor Operator Login Code ({asset_id})',
    }
  }
  if (res.stats) otpStats.value = res.stats
  if (Array.isArray(res.logs)) otpLogs.value = res.logs
  if (Array.isArray(res.qr_targets)) {
    otpQrTargets.value = res.qr_targets
    if (!otpGeneratorForm.value.asset_id && res.qr_targets.length > 0 && res.qr_targets[0]) {
      otpGeneratorForm.value.asset_id = res.qr_targets[0].asset_id
    }
  }
}

async function loadOtpSettings() {
  otpLoading.value = true
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp')
    applyOtpOverview(res)
  } catch (err: any) {
    otpError.value = err?.data?.statusMessage || err?.statusMessage || 'Unable to load OTP delivery settings from backend.'
  } finally {
    otpLoading.value = false
  }
}

function buildOtpSettingsPayload(opts?: { clearSmsKey?: boolean; clearEmailSecret?: boolean }) {
  const payload: Record<string, any> = {
    sms_enabled: otpForm.value.sms_enabled,
    sms_provider: otpForm.value.sms_provider,
    sms_api_url: otpForm.value.sms_api_url.trim(),
    sms_username_or_sid: otpForm.value.sms_username_or_sid.trim(),
    sms_sender_id: otpForm.value.sms_sender_id.trim(),
    sms_sandbox: otpForm.value.sms_sandbox,
    clear_sms_api_key: Boolean(opts?.clearSmsKey),
    email_enabled: otpForm.value.email_enabled,
    email_provider: otpForm.value.email_provider,
    email_api_url: otpForm.value.email_api_url.trim(),
    email_smtp_host: otpForm.value.email_smtp_host.trim(),
    email_smtp_port: Number(otpForm.value.email_smtp_port) || 587,
    email_smtp_use_tls: otpForm.value.email_smtp_use_tls,
    email_username: otpForm.value.email_username.trim(),
    email_from_address: otpForm.value.email_from_address.trim(),
    email_from_name: otpForm.value.email_from_name.trim() || 'Purveyor Operations',
    clear_email_secret: Boolean(opts?.clearEmailSecret),
    allow_test_generator: otpForm.value.allow_test_generator,
    sandbox_approved_contacts: otpForm.value.sandbox_approved_contacts,
    otp_template_sms: otpForm.value.otp_template_sms.trim(),
    otp_template_email_subject: otpForm.value.otp_template_email_subject.trim(),
  }
  if (!opts?.clearSmsKey && otpForm.value.sms_api_key.trim()) {
    payload.sms_api_key = otpForm.value.sms_api_key.trim()
  }
  if (!opts?.clearEmailSecret && otpForm.value.email_secret.trim()) {
    payload.email_secret = otpForm.value.email_secret.trim()
  }
  return payload
}

async function saveOtpSettings(opts?: { clearSmsKey?: boolean; clearEmailSecret?: boolean }) {
  otpSaving.value = true
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp', {
      method: 'PUT',
      body: buildOtpSettingsPayload(opts),
    })
    applyOtpOverview(res)
    toast.add({
      title: 'OTP Integrator Saved',
      description: res.message || 'Email & SMS OTP delivery settings saved securely.',
      color: 'success',
    })
  } catch (err: any) {
    const msg = err?.data?.statusMessage || err?.statusMessage || 'Failed to save OTP settings'
    otpError.value = msg
    toast.add({ title: 'Save Failed', description: msg, color: 'error' })
  } finally {
    otpSaving.value = false
  }
}

async function testOtpProvider(channel: 'sms' | 'email') {
  const recipient = (
    channel === 'sms' ? otpTestInputs.value.smsRecipient : otpTestInputs.value.emailRecipient
  ).trim()
  if (!recipient) {
    toast.add({
      title: 'Recipient Required',
      description: channel === 'sms' ? 'Enter a test phone number (e.g. +254712345678).' : 'Enter a test email address.',
      color: 'warning',
    })
    return
  }
  otpTestingChannel.value = channel
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp/test', {
      method: 'POST',
      body: {
        channel,
        recipient,
        asset_id: otpGeneratorForm.value.asset_id || 'TEST-ASSET',
        override: buildOtpSettingsPayload(),
      },
    })
    applyOtpOverview(res)
    otpLastTestBanner.value = res.test_result || null
    const ok = Boolean(res.test_result?.ok)
    toast.add({
      title: ok ? `${channel.toUpperCase()} Test Sent` : `${channel.toUpperCase()} Test Failed`,
      description: res.test_result?.message || res.test_result?.error || 'Completed provider check',
      color: ok ? 'success' : 'error',
    })
  } catch (err: any) {
    const msg = err?.data?.statusMessage || err?.statusMessage || `Failed to test ${channel.toUpperCase()} integrator`
    otpError.value = msg
    toast.add({ title: 'Test Failed', description: msg, color: 'error' })
  } finally {
    otpTestingChannel.value = null
  }
}

async function generateTestOtpNow() {
  if (otpGeneratorForm.value.mode === 'asset_qr' && !otpGeneratorForm.value.asset_id.trim()) {
    toast.add({
      title: 'Select an Asset',
      description: 'Choose an active QR asset or switch to Standalone Sandbox OTP mode.',
      color: 'warning',
    })
    return
  }
  otpGenerating.value = true
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp/generate-test', {
      method: 'POST',
      body: {
        mode: otpGeneratorForm.value.mode,
        channel: otpGeneratorForm.value.channel,
        asset_id: otpGeneratorForm.value.asset_id.trim() || null,
        contact: otpGeneratorForm.value.contact.trim() || null,
        deliver_via_provider: otpGeneratorForm.value.deliver_via_provider,
      },
    })
    applyOtpOverview(res)
    if (res.generated) {
      generatedOtp.value = res.generated
      startGeneratedCountdown(res.generated.expires_at)
      const delivered = res.generated.delivery
      toast.add({
        title: `Test OTP Generated: ${res.generated.otp_code}`,
        description: delivered.ok
          ? delivered.message
          : `OTP created, but ${delivered.channel.toUpperCase()} dispatch failed: ${delivered.error || delivered.message}`,
        color: delivered.ok ? 'success' : 'warning',
      })
    }
  } catch (err: any) {
    const msg = err?.data?.statusMessage || err?.statusMessage || 'Failed to generate test OTP'
    otpError.value = msg
    toast.add({ title: 'OTP Generation Failed', description: msg, color: 'error' })
  } finally {
    otpGenerating.value = false
  }
}

async function copyText(label: string, value: string | null | undefined) {
  if (!value) return
  try {
    await navigator.clipboard.writeText(value)
    toast.add({ title: 'Copied', description: `${label} copied to clipboard`, color: 'success' })
  } catch {
    toast.add({ title: 'Copy Failed', description: 'Clipboard permission unavailable', color: 'warning' })
  }
}

async function approveSandboxContact(rawValue?: string) {
  const target = (rawValue ?? sandboxApprovalInput.value).trim()
  if (!target) {
    toast.add({
      title: 'Contact Required',
      description: 'Enter a phone number (e.g. +254712345678) or email address to approve.',
      color: 'warning',
    })
    return
  }
  const canonical = normalizeContactForCompare(target)
  const existing = approvedSandboxContacts.value
  if (existing.some(c => normalizeContactForCompare(c) === canonical)) {
    toast.add({
      title: 'Already Approved',
      description: `${target} is already approved for Sandbox Direct Code login.`,
      color: 'info',
    })
    return
  }
  sandboxApprovalSaving.value = true
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp', {
      method: 'PUT',
      body: { sandbox_approved_contacts: [...existing, target] },
    })
    applyOtpOverview(res)
    if (rawValue === undefined) {
      sandboxApprovalInput.value = ''
    }
    toast.add({
      title: 'Sandbox Contact Approved',
      description: `${target} can now sign in with Sandbox Direct App OTP codes (no SMS/Email needed).`,
      color: 'success',
    })
  } catch (err: any) {
    const msg = err?.data?.statusMessage || err?.statusMessage || 'Failed to approve sandbox contact'
    otpError.value = msg
    toast.add({ title: 'Approval Failed', description: msg, color: 'error' })
  } finally {
    sandboxApprovalSaving.value = false
  }
}

async function revokeSandboxContact(contact: string) {
  const canonical = normalizeContactForCompare(contact)
  const nextList = approvedSandboxContacts.value.filter(
    c => normalizeContactForCompare(c) !== canonical,
  )
  sandboxApprovalSaving.value = true
  otpError.value = null
  try {
    const res = await $fetch<OtpOverviewResponse>('/api/settings/otp', {
      method: 'PUT',
      body: { sandbox_approved_contacts: nextList },
    })
    applyOtpOverview(res)
    toast.add({
      title: 'Sandbox Approval Revoked',
      description: `${contact} removed from Sandbox Direct Code allowlist.`,
      color: 'neutral',
    })
  } catch (err: any) {
    const msg = err?.data?.statusMessage || err?.statusMessage || 'Failed to revoke sandbox contact'
    otpError.value = msg
    toast.add({ title: 'Revoke Failed', description: msg, color: 'error' })
  } finally {
    sandboxApprovalSaving.value = false
  }
}

function otpLogStatusColor(status: string): 'success' | 'info' | 'error' | 'neutral' {
  if (status === 'SENT' || status === 'SANDBOX_DIRECT') return 'success'
  if (status === 'GENERATED_ONLY') return 'info'
  if (status === 'FAILED') return 'error'
  return 'neutral'
}

async function refreshAllSettings() {
  await Promise.all([loadErpNextSettings(), loadOtpSettings()])
}

onMounted(() => {
  refreshAllSettings()
})

onUnmounted(() => {
  if (otpCountdownTimer) {
    clearInterval(otpCountdownTimer)
    otpCountdownTimer = null
  }
})
</script>

<template>
  <div class="mx-auto flex w-full max-w-5xl flex-col gap-5 px-4 py-5 sm:px-6 lg:px-8">
    <!-- Page Header -->
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div>
        <div class="text-[11px] font-semibold uppercase tracking-widest text-[#0E7490] dark:text-[#22B8DC]">
          Purveyor Operations
        </div>
        <h2 class="text-2xl font-bold text-highlighted">Settings</h2>
        <p class="text-sm text-muted">
          Manage ERPNext API sync, Operator OTP Email/SMS integrators, OTP test generator, and workspace preferences.
        </p>
      </div>
      <UButton
        color="neutral"
        variant="outline"
        size="sm"
        icon="i-lucide-refresh-cw"
        :loading="erpLoading || otpLoading"
        @click="refreshAllSettings"
      >
        Refresh Status
      </UButton>
    </div>

    <!-- ================================================================ -->
    <!-- ERPNext Integration & Sync Card                                  -->
    <!-- ================================================================ -->
    <UCard class="w-full border border-default bg-default shadow-xs">
      <div class="flex flex-wrap items-start justify-between gap-4 border-b border-default pb-4">
        <div class="flex items-start gap-3">
          <div class="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-[#DFF6FC] text-[#0E7490] dark:bg-cyan-950/60 dark:text-[#22B8DC]">
            <UIcon name="i-lucide-database-zap" class="h-5 w-5" />
          </div>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="text-lg font-semibold text-highlighted">ERPNext Integration &amp; Sync</h3>
              <span
                class="inline-flex items-center gap-1.5 rounded-full border border-default bg-elevated px-2.5 py-0.5 text-xs font-medium text-toned"
              >
                <span class="h-2 w-2 rounded-full" :class="connectionStatusBadge.dot" />
                {{ connectionStatusBadge.label }}
              </span>
            </div>
            <p class="mt-0.5 text-xs text-muted">
              Connect your ERPNext site using a dedicated API User email &amp; password (Module Profile: <span class="font-medium text-toned">API</span>) to sync Items, Customers, Stock Entries, Sales Invoices, and Material Requests.
            </p>
          </div>
        </div>

        <div class="flex items-center gap-2.5 rounded-xl border border-default bg-elevated/70 px-3 py-2">
          <div class="text-right">
            <div class="text-xs font-semibold text-highlighted">Live ERPNext Sync</div>
            <div class="text-[11px] text-muted">
              {{ erpForm.enabled ? 'Active' : 'Paused' }}
            </div>
          </div>
          <USwitch v-model="erpForm.enabled" />
        </div>
      </div>

      <!-- Error Alert -->
      <div
        v-if="erpError"
        class="mt-4 flex items-start gap-2.5 rounded-xl border border-[#CC0A16]/35 bg-[#FDE8EA]/80 px-3.5 py-2.5 text-xs text-[#CC0A16] dark:border-rose-500/40 dark:bg-rose-950/40 dark:text-rose-200"
      >
        <UIcon name="i-lucide-alert-circle" class="mt-0.5 h-4 w-4 shrink-0" />
        <span>{{ erpError }}</span>
      </div>

      <!-- Test Result Banner -->
      <div
        v-if="lastTestBanner"
        class="mt-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border px-3.5 py-2.5 text-xs"
        :class="
          lastTestBanner.ok
            ? 'border-emerald-500/35 bg-[#E6F7E8]/80 text-[#111827] dark:border-emerald-500/30 dark:bg-emerald-950/40 dark:text-emerald-100'
            : 'border-[#CC0A16]/35 bg-[#FDE8EA]/80 text-[#CC0A16] dark:border-rose-500/40 dark:bg-rose-950/40 dark:text-rose-200'
        "
      >
        <div class="flex items-center gap-2">
          <UIcon
            :name="lastTestBanner.ok ? 'i-lucide-check-circle-2' : 'i-lucide-x-circle'"
            class="h-4 w-4 shrink-0"
          />
          <span class="font-medium">{{ lastTestBanner.message }}</span>
          <span v-if="lastTestBanner.full_name" class="text-muted">({{ lastTestBanner.full_name }})</span>
        </div>
        <div class="flex flex-wrap items-center gap-2 text-[11px]">
          <span v-if="lastTestBanner.roles_count != null" class="rounded-full bg-default/80 px-2 py-0.5 font-medium text-toned">
            {{ lastTestBanner.roles_count }} ERPNext Roles
          </span>
          <span v-if="lastTestBanner.versions?.erpnext" class="rounded-full bg-default/80 px-2 py-0.5 font-medium text-toned">
            ERPNext v{{ lastTestBanner.versions.erpnext }}
          </span>
          <span class="rounded-full bg-default/80 px-2 py-0.5 font-mono text-muted">
            {{ lastTestBanner.latency_ms }} ms
          </span>
        </div>
      </div>

      <!-- Last Sync Result Banner -->
      <div
        v-if="lastSyncBanner"
        class="mt-4 rounded-xl border px-3.5 py-3 text-xs"
        :class="
          lastSyncBanner.status === 'FAILED'
            ? 'border-[#CC0A16]/35 bg-[#FDE8EA]/80 text-[#CC0A16] dark:border-rose-500/40 dark:bg-rose-950/40 dark:text-rose-200'
            : lastSyncBanner.status === 'PARTIAL'
              ? 'border-amber-500/40 bg-amber-50/80 text-amber-900 dark:border-amber-500/35 dark:bg-amber-950/35 dark:text-amber-200'
              : 'border-[#22B8DC]/45 bg-[#DFF6FC]/60 text-[#082F49] dark:border-cyan-500/35 dark:bg-cyan-950/40 dark:text-cyan-100'
        "
      >
        <div class="flex flex-wrap items-center justify-between gap-2 font-semibold">
          <span>
            Sync {{ lastSyncBanner.status }}: Pulled {{ lastSyncBanner.pulled_items }} items,
            {{ lastSyncBanner.pulled_customers }} customers • Pushed {{ lastSyncBanner.pushed_documents }} docs
          </span>
          <span v-if="lastSyncBanner.failed_documents > 0" class="text-[#CC0A16] dark:text-rose-300">
            {{ lastSyncBanner.failed_documents }} failed
          </span>
        </div>
        <ul v-if="lastSyncBanner.errors?.length" class="mt-1.5 list-disc space-y-0.5 pl-4 text-[11px]">
          <li v-for="(e, idx) in lastSyncBanner.errors.slice(0, 5)" :key="idx">{{ e }}</li>
        </ul>
      </div>

      <!-- Live Sync KPI Strip -->
      <div class="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-4">
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Synced Items</div>
          <div class="mt-1 text-xl font-bold text-highlighted">{{ erpStats.synced_items_count }}</div>
          <div class="text-[11px] text-muted">Live parts &amp; prices</div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Synced Customers</div>
          <div class="mt-1 text-xl font-bold text-highlighted">{{ erpStats.synced_customers_count }}</div>
          <div class="text-[11px] text-muted">ERPNext accounts</div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Pending Outbound</div>
          <div class="mt-1 text-xl font-bold" :class="erpStats.total_pending_outbound > 0 ? 'text-[#CC0A16] dark:text-rose-400' : 'text-highlighted'">
            {{ erpStats.total_pending_outbound }}
          </div>
          <div class="text-[11px] text-muted">
            {{ erpStats.unsynced_stock_entries }} SE · {{ erpStats.unsynced_sales_invoices }} SI · {{ erpStats.unsynced_material_requests }} MR
          </div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Last Sync</div>
          <div class="mt-1 truncate text-sm font-semibold text-highlighted">
            {{ formatDateTime(erpMeta?.last_sync_at) }}
          </div>
          <div class="truncate text-[11px] text-muted">
            {{ erpMeta?.last_verified_user ? `User: ${erpMeta.last_verified_user}` : 'Not verified yet' }}
          </div>
        </div>
      </div>

      <!-- Connection Credentials Form -->
      <div class="mt-6 space-y-5">
        <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
          <UFormField
            label="ERPNext Site URL"
            description="Base URL of your Frappe/ERPNext instance (no trailing slash needed)"
            class="md:col-span-2"
          >
            <UInput
              v-model="erpForm.base_url"
              type="url"
              placeholder="https://erp.yourcompany.com"
              icon="i-lucide-globe"
              class="w-full"
            />
          </UFormField>

          <UFormField
            label="API User Email"
            description="Dedicated ERPNext user email with API module profile & required DocType roles"
          >
            <UInput
              v-model="erpForm.api_email"
              type="email"
              placeholder="api@purveyor.co.ke"
              icon="i-lucide-mail"
              autocomplete="off"
              class="w-full"
            />
          </UFormField>

          <UFormField
            label="API Password"
            :description="
              erpMeta?.has_password
                ? 'Encrypted password saved on server — leave blank to keep current password'
                : 'Password for the ERPNext API user (encrypted at rest)'
            "
          >
            <div class="flex items-center gap-2">
              <UInput
                v-model="erpForm.api_password"
                :type="showApiPassword ? 'text' : 'password'"
                :placeholder="erpMeta?.has_password ? '•••••••••••• (saved)' : 'Enter ERPNext API password'"
                icon="i-lucide-key-round"
                autocomplete="new-password"
                class="w-full"
              />
              <UButton
                type="button"
                color="neutral"
                variant="outline"
                :icon="showApiPassword ? 'i-lucide-eye-off' : 'i-lucide-eye'"
                aria-label="Toggle password visibility"
                @click="showApiPassword = !showApiPassword"
              />
            </div>
            <div v-if="erpMeta?.has_password" class="mt-1.5 flex items-center justify-between text-[11px]">
              <span class="inline-flex items-center gap-1 font-medium text-emerald-700 dark:text-emerald-400">
                <UIcon name="i-lucide-shield-check" class="h-3.5 w-3.5" />
                Stored encrypted on server
              </span>
              <button
                type="button"
                class="cursor-pointer font-medium text-[#CC0A16] hover:underline dark:text-rose-400"
                @click="saveErpNextSettings(true)"
              >
                Clear saved password
              </button>
            </div>
          </UFormField>
        </div>

        <!-- ERPNext Defaults -->
        <div class="rounded-xl border border-default bg-elevated/40 p-4">
          <div class="mb-3 flex items-center justify-between">
            <div>
              <div class="text-sm font-semibold text-highlighted">ERPNext Mapping Defaults</div>
              <p class="text-xs text-muted">
                Applied automatically when pulling prices or pushing Stock Entries, Sales Invoices, and Material Requests.
              </p>
            </div>
          </div>
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <UFormField label="Default Company">
              <UInput
                v-model="erpForm.default_company"
                placeholder="e.g. Purveyor Water Systems Ltd"
                class="w-full"
              />
            </UFormField>
            <UFormField label="Default Warehouse">
              <UInput
                v-model="erpForm.default_warehouse"
                placeholder="Main Depot - PURV"
                class="w-full"
              />
            </UFormField>
            <UFormField label="Selling Price List">
              <UInput
                v-model="erpForm.default_price_list"
                placeholder="Standard Selling"
                class="w-full"
              />
            </UFormField>
          </div>
        </div>

        <!-- Sync Scope Toggles -->
        <div class="rounded-xl border border-default bg-elevated/40 p-4">
          <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
            <div>
              <div class="text-sm font-semibold text-highlighted">Sync Scope &amp; Automation</div>
              <p class="text-xs text-muted">
                Choose which ERPNext DocTypes synchronize with Purveyor.
              </p>
            </div>
            <div class="flex items-center gap-2">
              <span class="text-xs font-medium text-toned">Auto-push on Job Card / Inventory events</span>
              <USwitch v-model="erpForm.auto_push_on_events" />
            </div>
          </div>
          <div class="grid grid-cols-1 gap-2.5 sm:grid-cols-2 lg:grid-cols-3">
            <UCheckbox v-model="erpForm.sync_items_catalog" label="Pull Items &amp; Selling Prices" />
            <UCheckbox v-model="erpForm.sync_customers" label="Pull ERPNext Customers" />
            <UCheckbox v-model="erpForm.sync_stock_entries" label="Push Stock Entries" />
            <UCheckbox v-model="erpForm.sync_sales_invoices" label="Push Draft Sales Invoices" />
            <UCheckbox v-model="erpForm.sync_material_requests" label="Push Material Requests" />
            <UCheckbox v-model="erpForm.sync_assets_and_boms" label="Push Asset BOMs &amp; Assets" />
          </div>
        </div>

        <!-- Action Buttons -->
        <div class="flex flex-wrap items-center justify-between gap-3 pt-1">
          <div class="flex flex-wrap items-center gap-2">
            <UButton
              color="neutral"
              variant="outline"
              icon="i-lucide-plug-zap"
              :loading="erpTesting"
              @click="testErpNextConnection"
            >
              Test Connection
            </UButton>
            <UButton
              icon="i-lucide-refresh-cw"
              :loading="erpSyncing"
              :disabled="!erpMeta?.is_configured"
              class="bg-[#22B8DC] text-white hover:bg-[#0E7490] disabled:opacity-50"
              @click="runErpNextSyncNow"
            >
              Sync Now
            </UButton>
          </div>
          <UButton
            icon="i-lucide-save"
            :loading="erpSaving"
            class="bg-[#CC0A16] text-white hover:bg-[#a90812]"
            @click="saveErpNextSettings(false)"
          >
            Save ERPNext Configuration
          </UButton>
        </div>
      </div>

      <!-- Sync Activity & Synced Data Inspector -->
      <USeparator class="my-6" />

      <div>
        <div class="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div class="inline-flex rounded-xl border border-default bg-elevated p-1">
            <button
              type="button"
              class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
              :class="
                inspectorTab === 'logs'
                  ? 'bg-[#22B8DC] text-white shadow-2xs'
                  : 'text-toned hover:text-highlighted'
              "
              @click="inspectorTab = 'logs'"
            >
              Sync Activity ({{ erpLogs.length }})
            </button>
            <button
              type="button"
              class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
              :class="
                inspectorTab === 'items'
                  ? 'bg-[#22B8DC] text-white shadow-2xs'
                  : 'text-toned hover:text-highlighted'
              "
              @click="inspectorTab = 'items'"
            >
              Synced Items ({{ erpStats.synced_items_count }})
            </button>
            <button
              type="button"
              class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
              :class="
                inspectorTab === 'customers'
                  ? 'bg-[#22B8DC] text-white shadow-2xs'
                  : 'text-toned hover:text-highlighted'
              "
              @click="inspectorTab = 'customers'"
            >
              Synced Customers ({{ erpStats.synced_customers_count }})
            </button>
          </div>

          <div v-if="inspectorTab !== 'logs'" class="flex items-center gap-2">
            <UInput
              v-model="inspectorSearch"
              size="xs"
              icon="i-lucide-search"
              :placeholder="inspectorTab === 'items' ? 'Filter item code or name...' : 'Filter customer name...'"
              class="w-56"
              @keyup.enter="loadInspectorData"
            />
            <UButton size="xs" color="neutral" variant="outline" :loading="inspectorLoading" @click="loadInspectorData">
              Search
            </UButton>
          </div>
        </div>

        <!-- Tab 1: Sync Logs -->
        <div v-if="inspectorTab === 'logs'">
          <div v-if="erpLogs.length === 0" class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted">
            No ERPNext connection tests or sync runs yet. Enter your ERPNext URL, API email, and password above to test and sync.
          </div>
          <div v-else class="overflow-x-auto rounded-xl border border-default">
            <table class="min-w-full divide-y divide-default text-left text-xs">
              <thead class="bg-elevated/70 text-[11px] uppercase tracking-wide text-muted">
                <tr>
                  <th class="px-3 py-2">Time</th>
                  <th class="px-3 py-2">Action</th>
                  <th class="px-3 py-2">Status</th>
                  <th class="px-3 py-2">Summary</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-default bg-default">
                <tr v-for="log in erpLogs" :key="log.log_id">
                  <td class="whitespace-nowrap px-3 py-2 font-mono text-[11px] text-muted">
                    {{ formatDateTime(log.started_at) }}
                  </td>
                  <td class="whitespace-nowrap px-3 py-2 font-semibold text-highlighted">
                    {{ log.action.replace('_', ' ') }}
                  </td>
                  <td class="whitespace-nowrap px-3 py-2">
                    <UBadge :color="logStatusColor(log.status)" variant="subtle" size="xs">
                      {{ log.status }}
                    </UBadge>
                  </td>
                  <td class="px-3 py-2 text-toned">
                    {{ log.message }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <!-- Tab 2: Synced Items -->
        <div v-else-if="inspectorTab === 'items'">
          <div v-if="syncedItems.length === 0" class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted">
            No ERPNext items synced yet. Click <span class="font-semibold text-toned">Sync Now</span> to pull Items and Prices from ERPNext.
          </div>
          <div v-else class="max-h-72 overflow-auto rounded-xl border border-default">
            <table class="min-w-full divide-y divide-default text-left text-xs">
              <thead class="sticky top-0 bg-elevated text-[11px] uppercase tracking-wide text-muted">
                <tr>
                  <th class="px-3 py-2">Item Code</th>
                  <th class="px-3 py-2">Item Name</th>
                  <th class="px-3 py-2">Group</th>
                  <th class="px-3 py-2">UOM</th>
                  <th class="px-3 py-2 text-right">Rate (KES)</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-default bg-default">
                <tr v-for="item in syncedItems" :key="item.item_code">
                  <td class="whitespace-nowrap px-3 py-2 font-mono font-semibold text-[#1739A8] dark:text-[#22B8DC]">
                    {{ item.item_code }}
                  </td>
                  <td class="px-3 py-2 text-highlighted">{{ item.item_name }}</td>
                  <td class="px-3 py-2 text-muted">{{ item.item_group || '—' }}</td>
                  <td class="px-3 py-2 text-muted">{{ item.uom }}</td>
                  <td class="whitespace-nowrap px-3 py-2 text-right font-mono font-medium text-highlighted">
                    {{ Number(item.standard_rate || 0).toLocaleString('en-KE', { minimumFractionDigits: 2 }) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <!-- Tab 3: Synced Customers -->
        <div v-else>
          <div v-if="syncedCustomers.length === 0" class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted">
            No ERPNext customers synced yet. Click <span class="font-semibold text-toned">Sync Now</span> to pull Customers from ERPNext.
          </div>
          <div v-else class="max-h-72 overflow-auto rounded-xl border border-default">
            <table class="min-w-full divide-y divide-default text-left text-xs">
              <thead class="sticky top-0 bg-elevated text-[11px] uppercase tracking-wide text-muted">
                <tr>
                  <th class="px-3 py-2">Customer ID</th>
                  <th class="px-3 py-2">Customer Name</th>
                  <th class="px-3 py-2">Territory</th>
                  <th class="px-3 py-2">Contact</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-default bg-default">
                <tr v-for="cust in syncedCustomers" :key="cust.customer_id">
                  <td class="whitespace-nowrap px-3 py-2 font-mono font-semibold text-[#1739A8] dark:text-[#22B8DC]">
                    {{ cust.customer_id }}
                  </td>
                  <td class="px-3 py-2 text-highlighted">{{ cust.customer_name }}</td>
                  <td class="px-3 py-2 text-muted">{{ cust.territory || cust.customer_group || '—' }}</td>
                  <td class="px-3 py-2 text-muted">{{ cust.mobile_no || cust.email_id || '—' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </div>
    </UCard>

    <!-- ================================================================ -->
    <!-- Operator OTP Delivery Integrator (Email & SMS) + Test Generator  -->
    <!-- ================================================================ -->
    <UCard class="w-full border border-default bg-default shadow-xs">
      <div class="flex flex-wrap items-start justify-between gap-4 border-b border-default pb-4">
        <div class="flex items-start gap-3">
          <div class="flex h-11 w-11 shrink-0 items-center justify-center rounded-xl bg-[#DFF6FC] text-[#0E7490] dark:bg-cyan-950/60 dark:text-[#22B8DC]">
            <UIcon name="i-lucide-key-round" class="h-5 w-5" />
          </div>
          <div>
            <div class="flex flex-wrap items-center gap-2">
              <h3 class="text-lg font-semibold text-highlighted">Operator OTP Delivery &amp; Test Generator</h3>
              <span class="inline-flex items-center gap-1.5 rounded-full border border-default bg-elevated px-2.5 py-0.5 text-xs font-medium text-toned">
                <span class="h-2 w-2 rounded-full" :class="smsStatusBadge.dot" />
                {{ smsStatusBadge.label }}
              </span>
              <span class="inline-flex items-center gap-1.5 rounded-full border border-default bg-elevated px-2.5 py-0.5 text-xs font-medium text-toned">
                <span class="h-2 w-2 rounded-full" :class="emailStatusBadge.dot" />
                {{ emailStatusBadge.label }}
              </span>
            </div>
            <p class="mt-0.5 text-xs text-muted">
              Configure production Email &amp; SMS/Text API integrators for Operator QR login verification codes, and generate live test OTPs for QA and commissioning.
            </p>
          </div>
        </div>

        <div class="flex items-center gap-2.5 rounded-xl border border-default bg-elevated/70 px-3 py-2">
          <div class="text-right">
            <div class="text-xs font-semibold text-highlighted">OTP Test Generator</div>
            <div class="text-[11px] text-muted">
              {{ otpForm.allow_test_generator ? 'Enabled for Admin' : 'Disabled' }}
            </div>
          </div>
          <USwitch v-model="otpForm.allow_test_generator" />
        </div>
      </div>

      <!-- Error Alert -->
      <div
        v-if="otpError"
        class="mt-4 flex items-start gap-2.5 rounded-xl border border-[#CC0A16]/35 bg-[#FDE8EA]/80 px-3.5 py-2.5 text-xs text-[#CC0A16] dark:border-rose-500/40 dark:bg-rose-950/40 dark:text-rose-200"
      >
        <UIcon name="i-lucide-alert-circle" class="mt-0.5 h-4 w-4 shrink-0" />
        <span>{{ otpError }}</span>
      </div>

      <!-- Provider Test Result Banner -->
      <div
        v-if="otpLastTestBanner"
        class="mt-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border px-3.5 py-2.5 text-xs"
        :class="
          otpLastTestBanner.ok
            ? 'border-emerald-500/35 bg-[#E6F7E8]/80 text-[#111827] dark:border-emerald-500/30 dark:bg-emerald-950/40 dark:text-emerald-100'
            : 'border-[#CC0A16]/35 bg-[#FDE8EA]/80 text-[#CC0A16] dark:border-rose-500/40 dark:bg-rose-950/40 dark:text-rose-200'
        "
      >
        <div class="flex items-center gap-2">
          <UIcon
            :name="otpLastTestBanner.ok ? 'i-lucide-check-circle-2' : 'i-lucide-x-circle'"
            class="h-4 w-4 shrink-0"
          />
          <span class="font-medium">
            [{{ otpLastTestBanner.channel.toUpperCase() }} · {{ otpLastTestBanner.provider }}]
            {{ otpLastTestBanner.message }}
          </span>
          <span v-if="otpLastTestBanner.error" class="opacity-90">— {{ otpLastTestBanner.error }}</span>
        </div>
        <div class="flex items-center gap-2 text-[11px]">
          <span class="rounded-full bg-default/80 px-2 py-0.5 font-mono text-toned">
            To: {{ otpLastTestBanner.recipient_masked }}
          </span>
          <span class="rounded-full bg-default/80 px-2 py-0.5 font-mono text-muted">
            {{ otpLastTestBanner.latency_ms }} ms
          </span>
        </div>
      </div>

      <!-- Delivery KPI Strip -->
      <div class="mt-4 grid grid-cols-2 gap-3 sm:grid-cols-4">
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">SMS Sent (24h)</div>
          <div class="mt-1 text-xl font-bold text-highlighted">{{ otpStats.sms_sent_24h }}</div>
          <div class="truncate text-[11px] text-muted">{{ otpForm.sms_provider.replace('_', ' ') }}</div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Email Sent (24h)</div>
          <div class="mt-1 text-xl font-bold text-highlighted">{{ otpStats.email_sent_24h }}</div>
          <div class="truncate text-[11px] text-muted">{{ otpForm.email_provider.toUpperCase() }}</div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Failed (24h)</div>
          <div
            class="mt-1 text-xl font-bold"
            :class="otpStats.failed_24h > 0 ? 'text-[#CC0A16] dark:text-rose-400' : 'text-highlighted'"
          >
            {{ otpStats.failed_24h }}
          </div>
          <div class="text-[11px] text-muted">Provider rejections</div>
        </div>
        <div class="rounded-xl border border-default bg-elevated/50 p-3">
          <div class="text-[11px] font-medium uppercase tracking-wide text-muted">Test OTPs (24h)</div>
          <div class="mt-1 text-xl font-bold text-highlighted">{{ otpStats.generated_test_24h }}</div>
          <div class="text-[11px] text-muted">TTL: {{ Math.round((otpMeta?.otp_ttl_seconds || 300) / 60) }} min</div>
        </div>
      </div>

      <!-- Segmented Sub-Tabs -->
      <div class="mt-5 flex flex-wrap items-center justify-between gap-2">
        <div class="inline-flex flex-wrap rounded-xl border border-default bg-elevated p-1">
          <button
            type="button"
            class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
            :class="otpTab === 'generator' ? 'bg-[#22B8DC] text-white shadow-2xs' : 'text-toned hover:text-highlighted'"
            @click="otpTab = 'generator'"
          >
            OTP Test Generator
          </button>
          <button
            type="button"
            class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
            :class="otpTab === 'sms' ? 'bg-[#22B8DC] text-white shadow-2xs' : 'text-toned hover:text-highlighted'"
            @click="otpTab = 'sms'"
          >
            SMS / Text API
          </button>
          <button
            type="button"
            class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
            :class="otpTab === 'email' ? 'bg-[#22B8DC] text-white shadow-2xs' : 'text-toned hover:text-highlighted'"
            @click="otpTab = 'email'"
          >
            Email API
          </button>
          <button
            type="button"
            class="cursor-pointer rounded-lg px-3 py-1.5 text-xs font-semibold transition"
            :class="otpTab === 'logs' ? 'bg-[#22B8DC] text-white shadow-2xs' : 'text-toned hover:text-highlighted'"
            @click="otpTab = 'logs'"
          >
            Delivery Logs ({{ otpLogs.length }})
          </button>
        </div>
      </div>

      <!-- TAB 1: OTP Test Generator -->
      <div v-if="otpTab === 'generator'" class="mt-4 space-y-4">
        <div class="rounded-xl border border-default bg-elevated/40 p-4">
          <div class="flex flex-wrap items-center justify-between gap-3">
            <div>
              <div class="text-sm font-semibold text-highlighted">Generate Operator Test OTP</div>
              <p class="text-xs text-muted">
                Create a live, verifiable QR login challenge for any authorized operator—or generate a standalone sandbox OTP to test SMS/Email delivery.
              </p>
            </div>
            <div class="inline-flex rounded-lg border border-default bg-default p-0.5 text-xs">
              <button
                type="button"
                class="cursor-pointer rounded-md px-2.5 py-1 font-medium transition"
                :class="otpGeneratorForm.mode === 'asset_qr' ? 'bg-[#1739A8] text-white' : 'text-toned'"
                @click="otpGeneratorForm.mode = 'asset_qr'"
              >
                Live Asset QR Challenge
              </button>
              <button
                type="button"
                class="cursor-pointer rounded-md px-2.5 py-1 font-medium transition"
                :class="otpGeneratorForm.mode === 'standalone' ? 'bg-[#1739A8] text-white' : 'text-toned'"
                @click="otpGeneratorForm.mode = 'standalone'"
              >
                Standalone Sandbox
              </button>
            </div>
          </div>

          <div class="mt-4 grid grid-cols-1 gap-4 md:grid-cols-3">
            <UFormField
              v-if="otpGeneratorForm.mode === 'asset_qr'"
              label="Commissioned Asset (Active QR)"
              description="Creates a real backend OTP challenge for this machine"
            >
              <select
                v-model="otpGeneratorForm.asset_id"
                class="w-full rounded-lg border border-default bg-default px-3 py-2 text-sm text-highlighted focus:border-[#22B8DC] focus:outline-none"
              >
                <option value="" disabled>Select an active QR asset...</option>
                <option v-for="t in otpQrTargets" :key="t.qr_token_id" :value="t.asset_id">
                  {{ t.asset_id }} — {{ t.site_name }}
                </option>
              </select>
            </UFormField>

            <UFormField
              v-else
              label="Label / Asset Reference"
              description="Appears in the test SMS/Email template"
            >
              <UInput
                v-model="otpGeneratorForm.asset_id"
                placeholder="e.g. SANDBOX-RO-01"
                class="w-full"
              />
            </UFormField>

            <UFormField
              :label="otpGeneratorForm.mode === 'asset_qr' ? 'Authorized Operator Contact' : 'Recipient Phone or Email'"
              :description="
                otpGeneratorForm.mode === 'asset_qr' && selectedQrTarget?.contacts?.length
                  ? `${selectedQrTarget.contacts.length} authorized contact(s) on this asset`
                  : 'Kenyan phone (07xx / +254...) or email address'
              "
            >
              <UInput
                v-model="otpGeneratorForm.contact"
                placeholder="+254712345678 or operator@client.co.ke"
                icon="i-lucide-user-check"
                class="w-full"
              />
              <div
                v-if="otpGeneratorForm.channel === 'sandbox_app' && otpGeneratorForm.contact.trim()"
                class="mt-1.5 flex flex-wrap items-center gap-1.5"
              >
                <UBadge
                  v-if="isEnteredContactSandboxApproved"
                  color="success"
                  variant="subtle"
                  size="xs"
                >
                  Approved for Sandbox Direct Code
                </UBadge>
                <template v-else>
                  <UBadge color="warning" variant="subtle" size="xs">
                    Not yet approved for Sandbox Direct Code
                  </UBadge>
                  <button
                    type="button"
                    class="cursor-pointer text-[11px] font-semibold text-[#0E7490] hover:underline dark:text-[#22B8DC]"
                    :disabled="sandboxApprovalSaving"
                    @click="approveSandboxContact(otpGeneratorForm.contact)"
                  >
                    + Approve Now
                  </button>
                </template>
              </div>
              <div
                v-if="otpGeneratorForm.mode === 'asset_qr' && selectedQrTarget?.contacts?.length"
                class="mt-1.5 flex flex-wrap gap-1.5"
              >
                <button
                  v-for="(c, idx) in selectedQrTarget.contacts"
                  :key="idx"
                  type="button"
                  class="cursor-pointer rounded-full border border-default bg-default px-2 py-0.5 text-[11px] font-medium text-toned hover:border-[#22B8DC] hover:text-highlighted"
                  @click="otpGeneratorForm.contact = c.phone || c.email || ''"
                >
                  {{ c.contact_name }} ({{ c.role }})
                </button>
              </div>
            </UFormField>

            <UFormField
              label="Delivery Channel"
              description="Use App Direct to enter sandbox codes in the Android app without SMS or Email"
            >
              <div class="grid grid-cols-3 gap-1.5">
                <button
                  type="button"
                  class="cursor-pointer rounded-lg border px-2 py-2 text-xs font-semibold transition"
                  :class="
                    otpGeneratorForm.channel === 'sandbox_app'
                      ? 'border-emerald-500 bg-emerald-500/15 text-emerald-700 dark:bg-emerald-950/60 dark:text-emerald-300'
                      : 'border-default bg-default text-toned'
                  "
                  @click="otpGeneratorForm.channel = 'sandbox_app'"
                >
                  App Direct
                </button>
                <button
                  type="button"
                  class="cursor-pointer rounded-lg border px-2 py-2 text-xs font-semibold transition"
                  :class="
                    otpGeneratorForm.channel === 'sms'
                      ? 'border-[#22B8DC] bg-[#DFF6FC]/70 text-[#0E7490] dark:bg-cyan-950/60 dark:text-[#22B8DC]'
                      : 'border-default bg-default text-toned'
                  "
                  @click="otpGeneratorForm.channel = 'sms'"
                >
                  SMS / Text
                </button>
                <button
                  type="button"
                  class="cursor-pointer rounded-lg border px-2 py-2 text-xs font-semibold transition"
                  :class="
                    otpGeneratorForm.channel === 'email'
                      ? 'border-[#22B8DC] bg-[#DFF6FC]/70 text-[#0E7490] dark:bg-cyan-950/60 dark:text-[#22B8DC]'
                      : 'border-default bg-default text-toned'
                  "
                  @click="otpGeneratorForm.channel = 'email'"
                >
                  Email
                </button>
              </div>
            </UFormField>
          </div>

          <div class="mt-4 flex flex-wrap items-center justify-between gap-3">
            <div
              v-if="otpGeneratorForm.channel === 'sandbox_app'"
              class="flex items-center gap-2 rounded-lg border border-emerald-500/30 bg-emerald-500/10 px-3 py-1.5 text-xs text-emerald-800 dark:text-emerald-200"
            >
              <UIcon name="i-lucide-smartphone" class="h-4 w-4 shrink-0" />
              <span>
                No SMS or Email required. Approved users scan the machine QR in the Android app, tap Request Live OTP, and enter the 6-digit code directly.
              </span>
            </div>
            <UCheckbox
              v-else
              v-model="otpGeneratorForm.deliver_via_provider"
              label="Also dispatch via configured SMS / Email API integrator"
            />
            <UButton
              icon="i-lucide-sparkles"
              :loading="otpGenerating"
              :disabled="!otpForm.allow_test_generator || (otpGeneratorForm.channel === 'sandbox_app' && !isEnteredContactSandboxApproved)"
              class="bg-[#22B8DC] text-white hover:bg-[#0E7490] disabled:opacity-50"
              @click="generateTestOtpNow"
            >
              {{ otpGeneratorForm.channel === 'sandbox_app' ? 'Generate Sandbox App OTP' : 'Generate Test OTP' }}
            </UButton>
          </div>
        </div>

        <!-- Approved Sandbox Direct-Code Contacts Manager -->
        <div class="rounded-xl border border-default bg-elevated/30 p-4">
          <div class="flex flex-wrap items-start justify-between gap-2">
            <div>
              <div class="flex items-center gap-2">
                <UIcon name="i-lucide-shield-check" class="h-4 w-4 text-emerald-600 dark:text-emerald-400" />
                <span class="text-sm font-semibold text-highlighted">Approved Sandbox Direct-Code Contacts</span>
                <UBadge color="success" variant="subtle" size="xs">
                  {{ approvedSandboxContacts.length }} approved
                </UBadge>
              </div>
              <p class="mt-0.5 text-xs text-muted">
                Approve a phone number or email here so that tester can sign in on the Android app using sandbox-generated 6-digit codes without configuring SMS or Email. (The contact must also be authorized on the scanned machine.)
              </p>
            </div>
          </div>

          <div class="mt-3 flex flex-col gap-2 sm:flex-row">
            <UInput
              v-model="sandboxApprovalInput"
              placeholder="Approve phone (+254712345678 / 07...) or email (operator@client.co.ke)"
              icon="i-lucide-user-plus"
              class="flex-1"
              @keydown.enter.prevent="approveSandboxContact()"
            />
            <UButton
              icon="i-lucide-check-circle"
              color="success"
              variant="soft"
              :loading="sandboxApprovalSaving"
              @click="approveSandboxContact()"
            >
              Approve Contact
            </UButton>
          </div>

          <div v-if="approvedSandboxContacts.length > 0" class="mt-3 flex flex-wrap gap-2">
            <div
              v-for="contact in approvedSandboxContacts"
              :key="contact"
              class="inline-flex items-center gap-1.5 rounded-full border border-emerald-500/40 bg-emerald-500/10 px-2.5 py-1 text-xs font-medium text-emerald-800 dark:text-emerald-200"
            >
              <button
                type="button"
                class="cursor-pointer hover:underline"
                title="Click to use this contact in the OTP generator"
                @click="
                  otpGeneratorForm.contact = contact;
                  otpGeneratorForm.channel = 'sandbox_app'
                "
              >
                {{ contact }}
              </button>
              <button
                type="button"
                class="ml-0.5 cursor-pointer rounded-full p-0.5 text-emerald-700 hover:bg-emerald-500/20 dark:text-emerald-300"
                title="Revoke sandbox approval"
                :disabled="sandboxApprovalSaving"
                @click="revokeSandboxContact(contact)"
              >
                <UIcon name="i-lucide-x" class="h-3 w-3" />
              </button>
            </div>
          </div>
          <p v-else class="mt-2.5 text-xs text-muted">
            No contacts approved yet. Add a phone number or email above to enable no-SMS/no-Email sandbox login testing.
          </p>

          <div v-if="unapprovedQrContacts.length > 0" class="mt-3 border-t border-default pt-2.5">
            <div class="mb-1.5 text-[11px] font-medium text-muted">Quick-approve authorized machine contacts:</div>
            <div class="flex flex-wrap gap-1.5">
              <button
                v-for="item in unapprovedQrContacts"
                :key="item.contact"
                type="button"
                class="cursor-pointer rounded-full border border-default bg-default px-2.5 py-0.5 text-[11px] font-medium text-toned transition hover:border-emerald-500 hover:text-emerald-700 dark:hover:text-emerald-300"
                :disabled="sandboxApprovalSaving"
                @click="approveSandboxContact(item.contact)"
              >
                + {{ item.label }}
              </button>
            </div>
          </div>
        </div>

        <!-- Generated OTP Output Card -->
        <div
          v-if="generatedOtp"
          class="rounded-xl border-2 border-dashed border-[#22B8DC]/70 bg-[#DFF6FC]/35 p-4 dark:bg-cyan-950/25"
        >
          <div class="flex flex-wrap items-center justify-between gap-4">
            <div>
              <div class="flex flex-wrap items-center gap-2">
                <span class="text-[11px] font-bold uppercase tracking-wider text-[#0E7490] dark:text-[#22B8DC]">
                  {{
                    generatedOtp.channel === 'sandbox_app'
                      ? 'App-Verifiable Sandbox OTP (Direct Input)'
                      : generatedOtp.verifiable_on_login
                        ? 'Live Verifiable Operator OTP'
                        : 'Standalone Sandbox OTP'
                  }}
                </span>
                <UBadge
                  :color="generatedCountdownSec > 0 ? 'success' : 'error'"
                  variant="subtle"
                  size="xs"
                >
                  {{ generatedCountdownSec > 0 ? `Expires in ${formatCountdown(generatedCountdownSec)}` : 'Expired' }}
                </UBadge>
                <UBadge :color="otpLogStatusColor(generatedOtp.delivery.status)" variant="subtle" size="xs">
                  {{ generatedOtp.delivery.status }}
                </UBadge>
              </div>
              <div class="mt-2 flex items-center gap-3">
                <span class="font-mono text-3xl font-extrabold tracking-[0.28em] text-highlighted">
                  {{ generatedOtp.otp_code }}
                </span>
                <UButton
                  size="xs"
                  color="neutral"
                  variant="outline"
                  icon="i-lucide-copy"
                  @click="copyText('OTP code', generatedOtp.otp_code)"
                >
                  Copy OTP
                </UButton>
              </div>
              <p class="mt-1.5 text-xs text-muted">
                {{ generatedOtp.delivery.message }}
                <span v-if="generatedOtp.delivery.error" class="text-[#CC0A16] dark:text-rose-300">
                  — {{ generatedOtp.delivery.error }}
                </span>
              </p>
            </div>

            <div class="grid grid-cols-1 gap-1.5 text-xs sm:text-right">
              <div v-if="generatedOtp.sandbox_id" class="flex items-center gap-1.5 sm:justify-end">
                <span class="text-muted">Sandbox Code ID:</span>
                <code class="rounded bg-default px-1.5 py-0.5 font-mono text-[11px] text-highlighted">
                  {{ generatedOtp.sandbox_id }}
                </code>
              </div>
              <div v-if="generatedOtp.challenge_id" class="flex items-center gap-1.5 sm:justify-end">
                <span class="text-muted">Challenge:</span>
                <code class="rounded bg-default px-1.5 py-0.5 font-mono text-[11px] text-highlighted">
                  {{ generatedOtp.challenge_id }}
                </code>
                <button
                  type="button"
                  class="cursor-pointer text-[#0E7490] hover:underline dark:text-[#22B8DC]"
                  @click="copyText('Challenge ID', generatedOtp.challenge_id)"
                >
                  Copy
                </button>
              </div>
              <div v-if="generatedOtp.qr_token_id" class="flex items-center gap-1.5 sm:justify-end">
                <span class="text-muted">QR Token:</span>
                <code class="rounded bg-default px-1.5 py-0.5 font-mono text-[11px] text-highlighted">
                  {{ generatedOtp.qr_token_id }}
                </code>
                <button
                  type="button"
                  class="cursor-pointer text-[#0E7490] hover:underline dark:text-[#22B8DC]"
                  @click="copyText('QR payload', generatedOtp.qr_payload)"
                >
                  Copy ASSET|QR
                </button>
              </div>
              <div class="text-muted">
                Asset: <strong class="text-highlighted">{{ generatedOtp.asset_id }}</strong>
                <span v-if="generatedOtp.contact"> · {{ generatedOtp.contact }}</span>
                <span v-if="generatedOtp.role"> ({{ generatedOtp.role }})</span>
              </div>
            </div>
          </div>
        </div>
      </div>

      <!-- TAB 2: SMS / Text API Integrator -->
      <div v-else-if="otpTab === 'sms'" class="mt-4 space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-default bg-elevated/40 p-3.5">
          <div>
            <div class="text-sm font-semibold text-highlighted">Enable SMS / Text OTP Delivery</div>
            <p class="text-xs text-muted">
              When enabled, Operator `/auth/qr/challenge` requests on channel `sms` dispatch real text messages through this integrator.
            </p>
          </div>
          <USwitch v-model="otpForm.sms_enabled" />
        </div>

        <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
          <UFormField label="SMS Provider" description="Select your SMS/Text gateway API">
            <select
              v-model="otpForm.sms_provider"
              class="w-full rounded-lg border border-default bg-default px-3 py-2 text-sm text-highlighted focus:border-[#22B8DC] focus:outline-none"
            >
              <option value="africas_talking">Africa's Talking (Kenya / Africa)</option>
              <option value="twilio">Twilio Programmable SMS</option>
              <option value="custom_http">Custom HTTP SMS API (JSON POST)</option>
            </select>
          </UFormField>

          <UFormField
            :label="otpForm.sms_provider === 'twilio' ? 'From Phone Number (E.164)' : 'Sender ID / Shortcode'"
            description="Sender ID shown on operator phones (e.g. PURVEYOR or +1...)"
          >
            <UInput
              v-model="otpForm.sms_sender_id"
              :placeholder="otpForm.sms_provider === 'twilio' ? '+15005550006' : 'PURVEYOR'"
              icon="i-lucide-message-square-text"
              class="w-full"
            />
          </UFormField>

          <UFormField
            v-if="otpForm.sms_provider !== 'custom_http'"
            :label="otpForm.sms_provider === 'twilio' ? 'Twilio Account SID' : 'Africa\'s Talking Username'"
            :description="otpForm.sms_provider === 'twilio' ? 'Starts with AC...' : 'Use `sandbox` for AT Sandbox or your live app username'"
          >
            <UInput
              v-model="otpForm.sms_username_or_sid"
              :placeholder="otpForm.sms_provider === 'twilio' ? 'ACxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx' : 'purveyor_ops'"
              autocomplete="off"
              class="w-full"
            />
          </UFormField>

          <UFormField
            :label="otpForm.sms_provider === 'twilio' ? 'Twilio Auth Token' : 'SMS API Key / Bearer Token'"
            :description="
              otpMeta?.has_sms_api_key
                ? 'Encrypted API key saved on server — leave blank to keep current key'
                : 'Encrypted at rest on server'
            "
          >
            <div class="flex items-center gap-2">
              <UInput
                v-model="otpForm.sms_api_key"
                :type="showSmsApiKey ? 'text' : 'password'"
                :placeholder="otpMeta?.has_sms_api_key ? '•••••••••••• (saved)' : 'Enter SMS API key / token'"
                icon="i-lucide-key-round"
                autocomplete="new-password"
                class="w-full"
              />
              <UButton
                type="button"
                color="neutral"
                variant="outline"
                :icon="showSmsApiKey ? 'i-lucide-eye-off' : 'i-lucide-eye'"
                aria-label="Toggle SMS API key visibility"
                @click="showSmsApiKey = !showSmsApiKey"
              />
            </div>
            <div v-if="otpMeta?.has_sms_api_key" class="mt-1.5 flex items-center justify-between text-[11px]">
              <span class="inline-flex items-center gap-1 font-medium text-emerald-700 dark:text-emerald-400">
                <UIcon name="i-lucide-shield-check" class="h-3.5 w-3.5" />
                Stored encrypted on server
              </span>
              <button
                type="button"
                class="cursor-pointer font-medium text-[#CC0A16] hover:underline dark:text-rose-400"
                @click="saveOtpSettings({ clearSmsKey: true })"
              >
                Clear saved key
              </button>
            </div>
          </UFormField>

          <UFormField
            :label="otpForm.sms_provider === 'custom_http' ? 'Custom SMS API Endpoint URL' : 'Custom Endpoint URL (Optional Override)'"
            description="Leave blank to use default official provider endpoint"
            class="md:col-span-2"
          >
            <UInput
              v-model="otpForm.sms_api_url"
              type="url"
              placeholder="https://api.your-sms-gateway.com/v1/send"
              icon="i-lucide-globe"
              class="w-full"
            />
          </UFormField>

          <div v-if="otpForm.sms_provider === 'africas_talking'" class="md:col-span-2">
            <UCheckbox v-model="otpForm.sms_sandbox" label="Use Africa's Talking Sandbox endpoint (api.sandbox.africastalking.com)" />
          </div>

          <UFormField
            label="SMS Message Template"
            description="Supported placeholders: {asset_id}, {otp}, {ttl_minutes}"
            class="md:col-span-2"
          >
            <UInput v-model="otpForm.otp_template_sms" class="w-full" />
          </UFormField>
        </div>

        <!-- Inline Test SMS Bar -->
        <div class="flex flex-wrap items-end gap-3 rounded-xl border border-default bg-elevated/40 p-3.5">
          <UFormField label="Test SMS Delivery" description="Send a live test 6-digit OTP using the settings above" class="min-w-60 flex-1">
            <UInput
              v-model="otpTestInputs.smsRecipient"
              placeholder="+254712345678 or 0712345678"
              icon="i-lucide-smartphone"
              class="w-full"
            />
          </UFormField>
          <UButton
            color="neutral"
            variant="outline"
            icon="i-lucide-send"
            :loading="otpTestingChannel === 'sms'"
            @click="testOtpProvider('sms')"
          >
            Send Test SMS
          </UButton>
        </div>
      </div>

      <!-- TAB 3: Email API Integrator -->
      <div v-else-if="otpTab === 'email'" class="mt-4 space-y-4">
        <div class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-default bg-elevated/40 p-3.5">
          <div>
            <div class="text-sm font-semibold text-highlighted">Enable Email OTP Delivery</div>
            <p class="text-xs text-muted">
              When enabled, Operator &amp; Client Signer `/auth/qr/challenge` requests on channel `email` send branded verification emails.
            </p>
          </div>
          <USwitch v-model="otpForm.email_enabled" />
        </div>

        <div class="grid grid-cols-1 gap-4 md:grid-cols-2">
          <UFormField label="Email Provider" description="SMTP server or transactional Email API">
            <select
              v-model="otpForm.email_provider"
              class="w-full rounded-lg border border-default bg-default px-3 py-2 text-sm text-highlighted focus:border-[#22B8DC] focus:outline-none"
            >
              <option value="smtp">SMTP Server (STARTTLS / SSL)</option>
              <option value="resend">Resend API</option>
              <option value="sendgrid">SendGrid v3 API</option>
              <option value="custom_http">Custom HTTP Email API (JSON POST)</option>
            </select>
          </UFormField>

          <UFormField label="From Email Address" description="Verified sender address (required)">
            <UInput
              v-model="otpForm.email_from_address"
              type="email"
              placeholder="noreply@purveyor.co.ke"
              icon="i-lucide-mail"
              class="w-full"
            />
          </UFormField>

          <UFormField label="From Display Name">
            <UInput v-model="otpForm.email_from_name" placeholder="Purveyor Operations" class="w-full" />
          </UFormField>

          <UFormField
            :label="otpForm.email_provider === 'smtp' ? 'SMTP Password / App Password' : 'Email API Key'"
            :description="
              otpMeta?.has_email_secret
                ? 'Encrypted secret saved on server — leave blank to keep current secret'
                : 'Encrypted at rest on server'
            "
          >
            <div class="flex items-center gap-2">
              <UInput
                v-model="otpForm.email_secret"
                :type="showEmailSecret ? 'text' : 'password'"
                :placeholder="otpMeta?.has_email_secret ? '•••••••••••• (saved)' : 'Enter SMTP password or API key'"
                icon="i-lucide-key-round"
                autocomplete="new-password"
                class="w-full"
              />
              <UButton
                type="button"
                color="neutral"
                variant="outline"
                :icon="showEmailSecret ? 'i-lucide-eye-off' : 'i-lucide-eye'"
                aria-label="Toggle Email secret visibility"
                @click="showEmailSecret = !showEmailSecret"
              />
            </div>
            <div v-if="otpMeta?.has_email_secret" class="mt-1.5 flex items-center justify-between text-[11px]">
              <span class="inline-flex items-center gap-1 font-medium text-emerald-700 dark:text-emerald-400">
                <UIcon name="i-lucide-shield-check" class="h-3.5 w-3.5" />
                Stored encrypted on server
              </span>
              <button
                type="button"
                class="cursor-pointer font-medium text-[#CC0A16] hover:underline dark:text-rose-400"
                @click="saveOtpSettings({ clearEmailSecret: true })"
              >
                Clear saved secret
              </button>
            </div>
          </UFormField>

          <!-- SMTP-specific fields -->
          <template v-if="otpForm.email_provider === 'smtp'">
            <UFormField label="SMTP Host" description="e.g. smtp.gmail.com, smtp.zoho.com, mail.purveyor.co.ke">
              <UInput v-model="otpForm.email_smtp_host" placeholder="smtp.zoho.com" icon="i-lucide-server" class="w-full" />
            </UFormField>

            <div class="grid grid-cols-2 gap-3">
              <UFormField label="SMTP Port" description="587 (STARTTLS) or 465 (SSL)">
                <UInput v-model.number="otpForm.email_smtp_port" type="number" class="w-full" />
              </UFormField>
              <UFormField label="SMTP Username" description="Login email/username">
                <UInput v-model="otpForm.email_username" placeholder="noreply@purveyor.co.ke" class="w-full" />
              </UFormField>
            </div>

            <div class="md:col-span-2">
              <UCheckbox v-model="otpForm.email_smtp_use_tls" label="Use STARTTLS encryption (recommended for port 587)" />
            </div>
          </template>

          <!-- HTTP API URL field -->
          <UFormField
            v-else
            :label="otpForm.email_provider === 'custom_http' ? 'Custom Email API Endpoint URL' : 'Custom Endpoint URL (Optional Override)'"
            description="Leave blank to use default official provider endpoint"
            class="md:col-span-2"
          >
            <UInput
              v-model="otpForm.email_api_url"
              type="url"
              placeholder="https://api.your-email-gateway.com/v1/send"
              icon="i-lucide-globe"
              class="w-full"
            />
          </UFormField>

          <UFormField
            label="Email Subject Template"
            description="Supported placeholders: {asset_id}, {ttl_minutes}"
            class="md:col-span-2"
          >
            <UInput v-model="otpForm.otp_template_email_subject" class="w-full" />
          </UFormField>
        </div>

        <!-- Inline Test Email Bar -->
        <div class="flex flex-wrap items-end gap-3 rounded-xl border border-default bg-elevated/40 p-3.5">
          <UFormField label="Test Email Delivery" description="Send a live test OTP email using the settings above" class="min-w-60 flex-1">
            <UInput
              v-model="otpTestInputs.emailRecipient"
              type="email"
              placeholder="qa@purveyor.co.ke"
              icon="i-lucide-mail"
              class="w-full"
            />
          </UFormField>
          <UButton
            color="neutral"
            variant="outline"
            icon="i-lucide-send"
            :loading="otpTestingChannel === 'email'"
            @click="testOtpProvider('email')"
          >
            Send Test Email
          </UButton>
        </div>
      </div>

      <!-- TAB 4: OTP Delivery Logs -->
      <div v-else class="mt-4">
        <div v-if="otpLogs.length === 0" class="rounded-xl border border-dashed border-default p-6 text-center text-xs text-muted">
          No OTP deliveries or test generations recorded yet.
        </div>
        <div v-else class="overflow-x-auto rounded-xl border border-default">
          <table class="min-w-full divide-y divide-default text-left text-xs">
            <thead class="bg-elevated/70 text-[11px] uppercase tracking-wide text-muted">
              <tr>
                <th class="px-3 py-2">Time</th>
                <th class="px-3 py-2">Purpose</th>
                <th class="px-3 py-2">Channel</th>
                <th class="px-3 py-2">Recipient</th>
                <th class="px-3 py-2">Status</th>
                <th class="px-3 py-2">Details</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-default bg-default">
              <tr v-for="log in otpLogs" :key="log.log_id">
                <td class="whitespace-nowrap px-3 py-2 font-mono text-[11px] text-muted">
                  {{ formatDateTime(log.created_at) }}
                </td>
                <td class="whitespace-nowrap px-3 py-2 font-medium text-highlighted">
                  {{ log.purpose.replace(/_/g, ' ') }}
                </td>
                <td class="whitespace-nowrap px-3 py-2 uppercase text-toned">
                  {{ log.channel }} · <span class="text-muted">{{ log.provider }}</span>
                </td>
                <td class="whitespace-nowrap px-3 py-2 font-mono text-[11px] text-toned">
                  {{ log.recipient_masked }}
                </td>
                <td class="whitespace-nowrap px-3 py-2">
                  <UBadge :color="otpLogStatusColor(log.status)" variant="subtle" size="xs">
                    {{ log.status }}
                  </UBadge>
                </td>
                <td class="px-3 py-2 text-toned">
                  {{ log.message }}
                  <span v-if="log.latency_ms > 0" class="ml-1 font-mono text-[10px] text-muted">({{ log.latency_ms }}ms)</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Save Footer -->
      <div class="mt-5 flex flex-wrap items-center justify-between gap-3 border-t border-default pt-4">
        <div class="text-[11px] text-muted">
          Secrets are encrypted at rest on the server and never returned to the browser.
        </div>
        <UButton
          icon="i-lucide-save"
          :loading="otpSaving"
          class="bg-[#CC0A16] text-white hover:bg-[#a90812]"
          @click="saveOtpSettings()"
        >
          Save OTP Integrator Settings
        </UButton>
      </div>
    </UCard>

    <!-- ================================================================ -->
    <!-- General, Account & Privacy Settings Card                         -->
    <!-- ================================================================ -->
    <UCard class="mb-4 w-full border border-default bg-default shadow-xs">
      <h3 class="mb-4 text-lg font-medium text-highlighted">General</h3>
      <div class="max-w-6xl space-y-6">
        <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:gap-8">
          <div class="sm:w-1/2">
            <div class="font-medium text-highlighted">Theme</div>
            <p class="text-sm text-muted">
              Customize your workspace appearance
            </p>
          </div>
          <div class="flex-1">
            <UButtonGroup v-model="theme" class="w-full sm:w-auto">
              <UButton
                value="light"
                :color="theme === 'light' ? 'primary' : 'neutral'"
                :variant="theme === 'light' ? 'solid' : 'subtle'"
                icon="i-lucide-sun"
                @click="changeTheme('light')"
              >
                Light
              </UButton>
              <UButton
                value="dark"
                :color="theme === 'dark' ? 'primary' : 'neutral'"
                :variant="theme === 'dark' ? 'solid' : 'subtle'"
                icon="i-lucide-moon"
                @click="changeTheme('dark')"
              >
                Dark
              </UButton>
              <UButton
                value="system"
                :color="theme === 'system' ? 'primary' : 'neutral'"
                :variant="theme === 'system' ? 'solid' : 'subtle'"
                icon="i-lucide-computer"
                @click="changeTheme('system')"
              >
                System
              </UButton>
            </UButtonGroup>
          </div>
        </div>

        <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:gap-8">
          <div class="sm:w-1/2">
            <div class="font-medium text-highlighted">Language</div>
            <p class="text-sm text-muted">
              Set your preferred language
            </p>
          </div>
          <div class="flex-1">
            <USelect
              :items="[
                { label: 'English', value: 'en' },
                { label: 'Swahili', value: 'sw' },
              ]"
              model-value="en"
              placeholder="Select a language"
              class="w-full sm:w-64"
            />
          </div>
        </div>

        <div class="flex flex-col gap-3 sm:flex-row sm:items-start sm:gap-8">
          <div class="sm:w-1/2">
            <div class="font-medium text-highlighted">Notifications</div>
            <p class="text-sm text-muted">
              Enable/disable workspace notifications
            </p>
          </div>
          <div class="flex-1 space-y-3">
            <UCheckbox v-model="notifications.email" label="Email Notifications" />
            <UCheckbox v-model="notifications.push" label="Push Notifications" />
          </div>
        </div>
      </div>

      <USeparator class="my-6" />

      <h3 class="mb-4 text-lg font-medium text-highlighted">Account Settings</h3>

      <div class="max-w-6xl space-y-6">
        <div class="flex flex-col gap-2 sm:flex-row sm:items-start sm:gap-8">
          <div class="pt-1 font-medium text-highlighted sm:w-1/2">Name</div>
          <div class="flex-1">
            <UFormField class="mb-0">
              <UInput
                v-model="userInfo.name"
                placeholder="Your name"
                type="text"
                class="w-full sm:w-64"
              />
            </UFormField>
          </div>
        </div>

        <div class="flex flex-col gap-2 sm:flex-row sm:items-start sm:gap-8">
          <div class="pt-1 font-medium text-highlighted sm:w-1/2">Email Address</div>
          <div class="flex-1">
            <UFormField class="mb-0">
              <UInput
                v-model="userInfo.email"
                placeholder="your@email.com"
                type="email"
                class="w-full sm:w-64"
              />
            </UFormField>
          </div>
        </div>

        <div class="flex flex-col gap-2 sm:flex-row sm:items-start sm:gap-8">
          <div class="pt-1 font-medium text-highlighted sm:w-1/2">Two-Factor Authentication</div>
          <div class="flex-1">
            <USwitch v-model="userInfo.twoFactorEnabled" />
            <div class="mt-1 text-sm text-muted">
              {{ userInfo.twoFactorEnabled ? 'Enabled' : 'Disabled' }}
            </div>
          </div>
        </div>
      </div>

      <USeparator class="my-6" />

      <h3 class="mb-4 text-lg font-medium text-highlighted">Privacy &amp; Data</h3>

      <div class="max-w-6xl space-y-6">
        <div class="flex flex-col gap-2 sm:flex-row sm:items-start sm:gap-8">
          <div class="pt-1 font-medium text-highlighted sm:w-1/2">Data Sharing</div>
          <div class="flex-1">
            <UCheckbox
              v-model="privacySettings.analyticsConsent"
              label="Share anonymous usage data"
            />
          </div>
        </div>
      </div>

      <USeparator class="my-6" />

      <div class="flex justify-end">
        <UButton
          color="primary"
          size="sm"
          icon="i-lucide-save"
          @click="saveUserInfo"
        >
          Save Account Settings
        </UButton>
      </div>
    </UCard>
  </div>
</template>
