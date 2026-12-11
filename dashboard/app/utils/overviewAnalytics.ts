export interface OverviewTimePoint {
  date: string
  bucket_key: string
  asset_valuation_kes: number
  job_revenue_kes: number
  combined_kes: number
  exceptions_count: number
}

export interface OverviewShareItem {
  name: string
  system_type?: string
  amount_kes: number
  share_pct: number
  color: string
}

export interface OverviewRecentJobCard {
  id: string
  job_card_no: string
  client_name: string
  site_name: string
  system_type: string
  channel_scope: 'ASSET' | 'JOB_CARD' | string
  channel_handle: string
  status: string
  grand_total_kes: number
  upward_adjustment_kes: number
  updated_at: string
}

export interface OverviewActiveChannel {
  channel_id: string
  channel_handle: string
  channel_scope: 'ASSET' | 'JOB_CARD' | string
  asset_id?: string | null
  job_card_id?: string | null
  job_card_no?: string | null
  site_name: string
  system_type: string
  unread_alert_count: number
  members_count: number
  last_activity_at: string
}

export interface OverviewAssetBuildRow {
  build_id: string
  build_code: string
  asset_id: string
  asset_name: string
  system_type: string
  client_name: string
  site_name: string
  status: string
  channel_id: string
  channel_handle: string
  total_value_kes: number
  components_value_kes: number
  assembly_cost_kes: number
  filter_consumables_count: number
}

export interface OverviewAnalyticsPayload {
  currency: 'KES'
  range_days: number
  data_source: 'live' | 'seed_fallback'
  filters: {
    system_type: string
    channel_scope: string
    available_system_types: string[]
  }
  kpis: {
    asset_portfolio_value_kes: number
    commissioned_portfolio_value_kes: number
    components_value_kes: number
    assembly_cost_kes: number
    total_builds_count: number
    commissioned_builds_count: number
    job_card_revenue_kes: number
    job_cards_count: number
    asset_channel_jobs_count: number
    standalone_job_channel_jobs_count: number
    active_channels_count: number
    asset_channels_count: number
    standalone_job_channels_count: number
    unread_channel_alerts_count: number
    consumables_erp_base_kes: number
    consumables_upward_adjustment_kes: number
    covered_warranty_amc_kes: number
    exceptions_and_prompts_count: number
    open_filter_prompts_count: number
  }
  time_series: OverviewTimePoint[]
  billing_mix: OverviewShareItem[]
  system_type_mix: OverviewShareItem[]
  active_channels: OverviewActiveChannel[]
  recent_job_cards: OverviewRecentJobCard[]
  top_asset_builds: OverviewAssetBuildRow[]
  has_live_data: boolean
  server_time_utc: string
}

export function formatKes(value: number, showDecimals = false): string {
  const num = Number.isFinite(value) ? value : 0
  return `KES ${num.toLocaleString('en-KE', {
    minimumFractionDigits: showDecimals ? 2 : 0,
    maximumFractionDigits: showDecimals ? 2 : 0,
  })}`
}

export function formatCompactKes(value: number): string {
  const num = Number.isFinite(value) ? value : 0
  if (Math.abs(num) >= 1_000_000) {
    return `${(num / 1_000_000).toFixed(1)}M`
  }
  if (Math.abs(num) >= 1_000) {
    return `${Math.round(num / 1_000)}k`
  }
  return `${Math.round(num)}`
}

export function formatSystemTypeLabel(value: string): string {
  if (!value || value === 'ALL') return 'All Systems'
  return value.replace(/_/g, ' ')
}

interface SeedBuild extends OverviewAssetBuildRow {
  daysAgo: number
}

interface SeedJob extends OverviewRecentJobCard {
  daysAgo: number
  time_kes: number
  transport_kes: number
  work_done_kes: number
  consumables_kes: number
  consumables_erp_kes: number
  covered_kes: number
  is_exception: boolean
}

const SYSTEM_COLORS: Record<string, string> = {
  RO_Plant: '#2563eb',
  Milk_ATM: '#8b5cf6',
  Borehole_Purifier: '#10b981',
  UF_System: '#06b6d4',
  Iron_Manganese_Plant: '#f59e0b',
  Softener_Plant: '#ec4899',
  Custom: '#64748b',
}

const SEED_BUILDS: SeedBuild[] = [
  {
    build_id: 'bld-limuru-ro',
    build_code: 'ASB-2026-014',
    asset_id: 'RO-PLANT-01',
    asset_name: 'Limuru 2000L/h Dual-Pass RO Plant',
    system_type: 'RO_Plant',
    client_name: 'Highlands Dairy Ltd',
    site_name: 'Limuru Bottling Plant',
    status: 'Commissioned',
    channel_id: 'asset-RO-PLANT-01',
    channel_handle: '#asset-RO-PLANT-01',
    components_value_kes: 1_185_000,
    assembly_cost_kes: 245_000,
    total_value_kes: 1_430_000,
    filter_consumables_count: 5,
    daysAgo: 4,
  },
  {
    build_id: 'bld-naivasha-bh',
    build_code: 'ASB-2026-011',
    asset_id: 'BH-NAIVASHA-04',
    asset_name: 'Naivasha Borehole Fluoride & UV Skid',
    system_type: 'Borehole_Purifier',
    client_name: 'Lakeview Floriculture EPZ',
    site_name: 'Naivasha South Farm',
    status: 'Commissioned',
    channel_id: 'asset-BH-NAIVASHA-04',
    channel_handle: '#asset-BH-NAIVASHA-04',
    components_value_kes: 760_000,
    assembly_cost_kes: 165_000,
    total_value_kes: 925_000,
    filter_consumables_count: 4,
    daysAgo: 11,
  },
  {
    build_id: 'bld-nakuru-atm',
    build_code: 'ASB-2026-009',
    asset_id: 'MILK-ATM-07',
    asset_name: 'Nakuru Stainless Chilled Milk ATM 500L',
    system_type: 'Milk_ATM',
    client_name: 'Rift Valley Creameries',
    site_name: 'Nakuru Town Kiosk',
    status: 'Commissioned',
    channel_id: 'asset-MILK-ATM-07',
    channel_handle: '#asset-MILK-ATM-07',
    components_value_kes: 390_000,
    assembly_cost_kes: 85_000,
    total_value_kes: 475_000,
    filter_consumables_count: 2,
    daysAgo: 18,
  },
  {
    build_id: 'bld-thika-fe',
    build_code: 'ASB-2026-006',
    asset_id: 'FE-MN-THIKA-02',
    asset_name: 'Thika Iron & Manganese Auto-Head Plant',
    system_type: 'Iron_Manganese_Plant',
    client_name: 'Chania Bottlers Ltd',
    site_name: 'Thika Industrial Park',
    status: 'Commissioned',
    channel_id: 'asset-FE-MN-THIKA-02',
    channel_handle: '#asset-FE-MN-THIKA-02',
    components_value_kes: 640_000,
    assembly_cost_kes: 130_000,
    total_value_kes: 770_000,
    filter_consumables_count: 3,
    daysAgo: 26,
  },
  {
    build_id: 'bld-karen-uf',
    build_code: 'ASB-2026-003',
    asset_id: 'UF-KAREN-09',
    asset_name: 'Karen Estate UF + Softener Hybrid',
    system_type: 'UF_System',
    client_name: 'Acacia Hospitality Group',
    site_name: 'Karen Lodge',
    status: 'Draft',
    channel_id: 'asset-UF-KAREN-09',
    channel_handle: '#asset-UF-KAREN-09',
    components_value_kes: 520_000,
    assembly_cost_kes: 95_000,
    total_value_kes: 615_000,
    filter_consumables_count: 3,
    daysAgo: 44,
  },
]

const SEED_JOBS: SeedJob[] = [
  {
    id: 'jc-2026-118',
    job_card_no: 'JC-2026-118',
    client_name: 'Highlands Dairy Ltd',
    site_name: 'Limuru Bottling Plant',
    system_type: 'RO_Plant',
    channel_scope: 'ASSET',
    channel_handle: '#asset-RO-PLANT-01',
    status: 'Completed',
    time_kes: 14_000,
    transport_kes: 4_500,
    work_done_kes: 18_000,
    consumables_kes: 94_000,
    consumables_erp_kes: 84_000,
    upward_adjustment_kes: 10_000,
    covered_kes: 0,
    grand_total_kes: 130_500,
    is_exception: false,
    daysAgo: 2,
    updated_at: '',
  },
  {
    id: 'jc-2026-117',
    job_card_no: 'JC-2026-117',
    client_name: 'Rift Valley Creameries',
    site_name: 'Nakuru Town Kiosk',
    system_type: 'Milk_ATM',
    channel_scope: 'JOB_CARD',
    channel_handle: '#job-JC-2026-117',
    status: 'In Progress',
    time_kes: 7_000,
    transport_kes: 5_500,
    work_done_kes: 12_500,
    consumables_kes: 18_500,
    consumables_erp_kes: 16_000,
    upward_adjustment_kes: 2_500,
    covered_kes: 6_000,
    grand_total_kes: 43_500,
    is_exception: true,
    daysAgo: 5,
    updated_at: '',
  },
  {
    id: 'jc-2026-115',
    job_card_no: 'JC-2026-115',
    client_name: 'Lakeview Floriculture EPZ',
    site_name: 'Naivasha South Farm',
    system_type: 'Borehole_Purifier',
    channel_scope: 'ASSET',
    channel_handle: '#asset-BH-NAIVASHA-04',
    status: 'Pending Client Sign-Off',
    time_kes: 10_500,
    transport_kes: 7_500,
    work_done_kes: 15_000,
    consumables_kes: 46_000,
    consumables_erp_kes: 42_000,
    upward_adjustment_kes: 4_000,
    covered_kes: 8_500,
    grand_total_kes: 79_000,
    is_exception: true,
    daysAgo: 9,
    updated_at: '',
  },
  {
    id: 'jc-2026-112',
    job_card_no: 'JC-2026-112',
    client_name: 'Chania Bottlers Ltd',
    site_name: 'Thika Industrial Park',
    system_type: 'Iron_Manganese_Plant',
    channel_scope: 'ASSET',
    channel_handle: '#asset-FE-MN-THIKA-02',
    status: 'Completed',
    time_kes: 17_500,
    transport_kes: 4_000,
    work_done_kes: 22_000,
    consumables_kes: 62_000,
    consumables_erp_kes: 56_000,
    upward_adjustment_kes: 6_000,
    covered_kes: 0,
    grand_total_kes: 105_500,
    is_exception: false,
    daysAgo: 15,
    updated_at: '',
  },
  {
    id: 'jc-2026-109',
    job_card_no: 'JC-2026-109',
    client_name: 'Eldoret Fresh Agro Ltd',
    site_name: 'Eldoret Receiving Bay',
    system_type: 'RO_Plant',
    channel_scope: 'JOB_CARD',
    channel_handle: '#job-JC-2026-109',
    status: 'Assigned',
    time_kes: 10_500,
    transport_kes: 9_500,
    work_done_kes: 14_000,
    consumables_kes: 28_000,
    consumables_erp_kes: 25_000,
    upward_adjustment_kes: 3_000,
    covered_kes: 0,
    grand_total_kes: 62_000,
    is_exception: false,
    daysAgo: 22,
    updated_at: '',
  },
  {
    id: 'jc-2026-104',
    job_card_no: 'JC-2026-104',
    client_name: 'Acacia Hospitality Group',
    site_name: 'Karen Lodge',
    system_type: 'UF_System',
    channel_scope: 'ASSET',
    channel_handle: '#asset-UF-KAREN-09',
    status: 'Completed',
    time_kes: 12_000,
    transport_kes: 3_000,
    work_done_kes: 16_500,
    consumables_kes: 54_000,
    consumables_erp_kes: 48_000,
    upward_adjustment_kes: 6_000,
    covered_kes: 4_500,
    grand_total_kes: 85_500,
    is_exception: true,
    daysAgo: 42,
    updated_at: '',
  },
]

export function buildSeedOverviewAnalytics(params: {
  days?: number
  systemType?: string
  channelScope?: string
}): OverviewAnalyticsPayload {
  const rangeDays = Math.max(7, Math.min(Number(params.days) || 30, 365))
  const sysFilter = params.systemType && params.systemType !== 'ALL' ? params.systemType : 'ALL'
  const scopeFilter =
    params.channelScope === 'ASSET' || params.channelScope === 'JOB_CARD'
      ? params.channelScope
      : 'ALL'

  const now = new Date()

  const builds = SEED_BUILDS.filter((b) => {
    if (b.daysAgo > rangeDays) return false
    if (sysFilter !== 'ALL' && b.system_type !== sysFilter) return false
    return true
  })

  const jobs = SEED_JOBS.filter((j) => {
    if (j.daysAgo > rangeDays) return false
    if (sysFilter !== 'ALL' && j.system_type !== sysFilter) return false
    if (scopeFilter !== 'ALL' && j.channel_scope !== scopeFilter) return false
    return true
  }).map((j) => ({
    ...j,
    updated_at: new Date(now.getTime() - j.daysAgo * 86_400_000).toISOString(),
  }))

  const assetPortfolio = builds.reduce((acc, b) => acc + b.total_value_kes, 0)
  const commissionedBuilds = builds.filter((b) => b.status === 'Commissioned')
  const commissionedPortfolio = commissionedBuilds.reduce((acc, b) => acc + b.total_value_kes, 0)
  const componentsVal = builds.reduce((acc, b) => acc + b.components_value_kes, 0)
  const assemblyVal = builds.reduce((acc, b) => acc + b.assembly_cost_kes, 0)

  const jobRevenue = jobs.reduce((acc, j) => acc + j.grand_total_kes, 0)
  const totalTime = jobs.reduce((acc, j) => acc + j.time_kes, 0)
  const totalTransport = jobs.reduce((acc, j) => acc + j.transport_kes, 0)
  const totalWork = jobs.reduce((acc, j) => acc + j.work_done_kes, 0)
  const totalConsumables = jobs.reduce((acc, j) => acc + j.consumables_kes, 0)
  const totalErpBase = jobs.reduce((acc, j) => acc + j.consumables_erp_kes, 0)
  const totalUpwardAdj = jobs.reduce((acc, j) => acc + j.upward_adjustment_kes, 0)
  const totalCovered = jobs.reduce((acc, j) => acc + j.covered_kes, 0)
  const exceptionJobs = jobs.filter((j) => j.is_exception).length
  const openPrompts = sysFilter === 'ALL' ? 3 : 1

  const bucketCount = rangeDays <= 7 ? 7 : rangeDays <= 30 ? 6 : 6
  const stepDays = Math.max(1, Math.floor(rangeDays / bucketCount))
  const timeSeries: OverviewTimePoint[] = []

  for (let i = bucketCount - 1; i >= 0; i--) {
    const startAgo = (i + 1) * stepDays
    const endAgo = i * stepDays
    const bucketDate = new Date(now.getTime() - endAgo * 86_400_000)
    const label = bucketDate.toLocaleDateString('en-KE', { day: '2-digit', month: 'short' })

    const bVal = builds
      .filter((b) => b.daysAgo <= startAgo && b.daysAgo > endAgo - (i === 0 ? 1 : 0))
      .reduce((acc, b) => acc + b.total_value_kes, 0)
    const jVal = jobs
      .filter((j) => j.daysAgo <= startAgo && j.daysAgo > endAgo - (i === 0 ? 1 : 0))
      .reduce((acc, j) => acc + j.grand_total_kes, 0)
    const excVal = jobs.filter(
      (j) => j.is_exception && j.daysAgo <= startAgo && j.daysAgo > endAgo - (i === 0 ? 1 : 0),
    ).length

    timeSeries.push({
      date: label,
      bucket_key: bucketDate.toISOString().slice(0, 10),
      asset_valuation_kes: bVal,
      job_revenue_kes: jVal,
      combined_kes: bVal + jVal,
      exceptions_count: excVal + (i === 0 ? openPrompts : 0),
    })
  }

  const billingParts = [
    { name: 'Consumables & Parts', amount_kes: totalConsumables, color: '#2563eb' },
    { name: 'Work Done', amount_kes: totalWork, color: '#10b981' },
    { name: 'Time on Site', amount_kes: totalTime, color: '#8b5cf6' },
    { name: 'Transport', amount_kes: totalTransport, color: '#f59e0b' },
  ]
  const billingTotal = billingParts.reduce((acc, p) => acc + p.amount_kes, 0)
  const billingMix: OverviewShareItem[] = billingParts.map((p) => ({
    ...p,
    share_pct: billingTotal > 0 ? Math.round((p.amount_kes / billingTotal) * 1000) / 10 : 0,
  }))

  const sysMap = new Map<string, number>()
  for (const b of builds) {
    sysMap.set(b.system_type, (sysMap.get(b.system_type) || 0) + b.total_value_kes)
  }
  for (const j of jobs) {
    if (!sysMap.has(j.system_type)) {
      sysMap.set(j.system_type, j.grand_total_kes)
    }
  }
  const sysSum = Array.from(sysMap.values()).reduce((a, b) => a + b, 0)
  const systemTypeMix: OverviewShareItem[] = Array.from(sysMap.entries())
    .sort((a, b) => b[1] - a[1])
    .map(([sysType, amount]) => ({
      system_type: sysType,
      name: formatSystemTypeLabel(sysType),
      amount_kes: amount,
      share_pct: sysSum > 0 ? Math.round((amount / sysSum) * 1000) / 10 : 0,
      color: SYSTEM_COLORS[sysType] || '#64748b',
    }))

  const seedChannels: OverviewActiveChannel[] = [
    ...builds.map((b, idx) => ({
      channel_id: b.channel_id,
      channel_handle: b.channel_handle,
      channel_scope: 'ASSET' as const,
      asset_id: b.asset_id,
      job_card_id: null,
      job_card_no: null,
      site_name: b.site_name,
      system_type: b.system_type,
      unread_alert_count: idx < 2 ? 2 - idx : 0,
      members_count: 4,
      last_activity_at: new Date(now.getTime() - (idx + 1) * 3_600_000 * 3).toISOString(),
    })),
    ...jobs
      .filter((j) => j.channel_scope === 'JOB_CARD')
      .map((j) => ({
        channel_id: `job-${j.job_card_no}`,
        channel_handle: j.channel_handle,
        channel_scope: 'JOB_CARD' as const,
        asset_id: null,
        job_card_id: j.id,
        job_card_no: j.job_card_no,
        site_name: j.site_name,
        system_type: j.system_type,
        unread_alert_count: j.is_exception ? 1 : 0,
        members_count: 2,
        last_activity_at: j.updated_at,
      })),
  ]
    .filter((c) => scopeFilter === 'ALL' || c.channel_scope === scopeFilter)
    .sort((a, b) => b.unread_alert_count - a.unread_alert_count)

  const assetChannelsCount = seedChannels.filter((c) => c.channel_scope === 'ASSET').length
  const standaloneJobChannelsCount = seedChannels.filter(
    (c) => c.channel_scope === 'JOB_CARD',
  ).length
  const unreadChannelAlertsCount = seedChannels.reduce((acc, c) => acc + c.unread_alert_count, 0)

  const availableTypes = Array.from(
    new Set([...SEED_BUILDS.map((b) => b.system_type), ...SEED_JOBS.map((j) => j.system_type)]),
  ).sort()

  return {
    currency: 'KES',
    range_days: rangeDays,
    data_source: 'seed_fallback',
    filters: {
      system_type: sysFilter,
      channel_scope: scopeFilter,
      available_system_types: availableTypes,
    },
    kpis: {
      asset_portfolio_value_kes: assetPortfolio,
      commissioned_portfolio_value_kes: commissionedPortfolio,
      components_value_kes: componentsVal,
      assembly_cost_kes: assemblyVal,
      total_builds_count: builds.length,
      commissioned_builds_count: commissionedBuilds.length,
      job_card_revenue_kes: jobRevenue,
      job_cards_count: jobs.length,
      asset_channel_jobs_count: jobs.filter((j) => j.channel_scope === 'ASSET').length,
      standalone_job_channel_jobs_count: jobs.filter((j) => j.channel_scope === 'JOB_CARD').length,
      active_channels_count: seedChannels.length,
      asset_channels_count: assetChannelsCount,
      standalone_job_channels_count: standaloneJobChannelsCount,
      unread_channel_alerts_count: unreadChannelAlertsCount,
      consumables_erp_base_kes: totalErpBase,
      consumables_upward_adjustment_kes: totalUpwardAdj,
      covered_warranty_amc_kes: totalCovered,
      exceptions_and_prompts_count: exceptionJobs + openPrompts,
      open_filter_prompts_count: openPrompts,
    },
    time_series: timeSeries,
    billing_mix: billingMix,
    system_type_mix: systemTypeMix,
    active_channels: seedChannels,
    recent_job_cards: jobs,
    top_asset_builds: builds,
    has_live_data: false,
    server_time_utc: now.toISOString(),
  }
}
