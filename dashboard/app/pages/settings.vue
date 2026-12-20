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

onMounted(() => {
  loadErpNextSettings()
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
          Manage ERPNext API sync credentials, workspace appearance, and account preferences.
        </p>
      </div>
      <UButton
        color="neutral"
        variant="outline"
        size="sm"
        icon="i-lucide-refresh-cw"
        :loading="erpLoading"
        @click="loadErpNextSettings"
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
