<script lang="ts" setup>
import {
  buildSeedOverviewAnalytics,
  formatSystemTypeLabel,
  type OverviewAnalyticsPayload,
} from '~/utils/overviewAnalytics'

const RANGE_OPTIONS = [
  { label: 'Last 7 days', days: 7 },
  { label: 'Last 30 days', days: 30 },
  { label: 'Last 90 days', days: 90 },
]

const selectedRange = ref('Last 30 days')
const selectedSystemType = ref('ALL')
const selectedChannelScope = ref('ALL')
const showFilterPanel = ref(false)

const rangeDays = computed(
  () => RANGE_OPTIONS.find((r) => r.label === selectedRange.value)?.days ?? 30,
)

const { data: fetchedAnalytics, pending, refresh } = await useFetch<OverviewAnalyticsPayload>(
  '/api/overview/analytics',
  {
    query: computed(() => ({
      days: rangeDays.value,
      systemType: selectedSystemType.value,
      channelScope: selectedChannelScope.value,
    })),
    watch: [rangeDays, selectedSystemType, selectedChannelScope],
  },
)

const analytics = computed<OverviewAnalyticsPayload>(
  () =>
    fetchedAnalytics.value ??
    buildSeedOverviewAnalytics({
      days: rangeDays.value,
      systemType: selectedSystemType.value,
      channelScope: selectedChannelScope.value,
    }),
)

const systemTypeItems = computed(() => [
  { label: 'All System Types', value: 'ALL' },
  ...(analytics.value.filters.available_system_types || []).map((t) => ({
    label: formatSystemTypeLabel(t),
    value: t,
  })),
])

const channelScopeItems = [
  { label: 'All Channels', value: 'ALL' },
  { label: 'Asset Channels (#asset-*)', value: 'ASSET' },
  { label: 'Standalone Jobs (#job-*)', value: 'JOB_CARD' },
]

const gridOrder = ref([0, 1, 2])
const childOrders = ref<[0 | 1, 0 | 1][]>([
  [0, 1],
  [0, 1],
  [0, 1],
])

function shuffleGrids() {
  gridOrder.value = gridOrder.value
    .map((v) => ({ v, sort: Math.random() }))
    .sort((a, b) => a.sort - b.sort)
    .map(({ v }) => v)
  childOrders.value = childOrders.value.map((order) =>
    order
      .map((v) => ({ v, sort: Math.random() }))
      .sort((a, b) => a.sort - b.sort)
      .map(({ v }) => v) as [0 | 1, 0 | 1],
  )
}

function resetFilters() {
  selectedRange.value = 'Last 30 days'
  selectedSystemType.value = 'ALL'
  selectedChannelScope.value = 'ALL'
}

const GridKPI = defineAsyncComponent(() => import('~/components/Blocks/GridKPI.vue'))
const GridCharts = defineAsyncComponent(() => import('~/components/Blocks/GridCharts.vue'))
const GridTables = defineAsyncComponent(() => import('~/components/Blocks/GridTables.vue'))
const gridComponents = shallowRef([GridKPI, GridCharts, GridTables])
</script>
<template>
  <div class="min-h-screen bg-default">
    <div
      class="flex flex-col md:flex-row md:justify-between md:items-center py-4 px-4 md:px-8 gap-4 md:gap-0"
    >
      <div>
        <div class="flex items-center gap-2.5 flex-wrap">
          <h1 class="text-xl font-semibold text-highlighted">Purveyor Operations Overview</h1>
          <UBadge
            :label="analytics.data_source === 'live' ? 'Live Backend (KES)' : 'KES Operational Preview'"
            :color="analytics.data_source === 'live' ? 'success' : 'info'"
            variant="subtle"
            size="sm"
          />
        </div>
        <p class="text-xs text-toned mt-0.5">
          Value-Based Asset System Builder valuations &amp; Job Card dispatch billing in KES
        </p>
      </div>
      <div
        class="flex flex-col sm:flex-row items-stretch sm:items-center gap-2 w-full sm:w-auto"
      >
        <UButton
          :variant="showFilterPanel ? 'solid' : 'outline'"
          class="w-full sm:w-auto"
          @click="showFilterPanel = !showFilterPanel"
        >
          <UIcon name="i-lucide-list-filter-plus" />
          Filter
        </UButton>
        <USelect
          v-model="selectedRange"
          :items="RANGE_OPTIONS.map((r) => r.label)"
          class="w-full sm:w-36"
        />
        <UButton
          variant="outline"
          class="w-full sm:w-auto"
          :loading="pending"
          @click="refresh()"
        >
          <UIcon name="i-lucide-refresh-cw" />
          Refresh
        </UButton>
        <UButton variant="soft" class="w-full sm:w-auto" @click="shuffleGrids">
          <UIcon name="i-lucide-shuffle" />
          Shuffle Grids
        </UButton>
      </div>
    </div>

    <div v-if="showFilterPanel" class="px-4 md:px-8 pb-4">
      <UCard>
        <div class="grid grid-cols-1 sm:grid-cols-3 gap-4 items-end">
          <div>
            <label class="block text-xs font-medium text-toned mb-1">System Type</label>
            <USelect
              v-model="selectedSystemType"
              :items="systemTypeItems"
              value-key="value"
              label-key="label"
              class="w-full"
            />
          </div>
          <div>
            <label class="block text-xs font-medium text-toned mb-1">Job Channel Scope</label>
            <USelect
              v-model="selectedChannelScope"
              :items="channelScopeItems"
              value-key="value"
              label-key="label"
              class="w-full"
            />
          </div>
          <div class="flex items-center justify-end gap-2">
            <UButton to="/asset-builder" variant="soft" size="sm">
              + Build Asset
            </UButton>
            <UButton to="/job-cards" variant="soft" size="sm" color="success">
              + Dispatch Job
            </UButton>
            <UButton variant="ghost" size="sm" @click="resetFilters">
              Reset
            </UButton>
          </div>
        </div>
      </UCard>
    </div>

    <component
      :is="gridComponents[gridIdx]"
      v-for="(gridIdx, i) in gridOrder"
      :key="gridIdx"
      :child-order="childOrders[i] || [0, 1]"
      :analytics="analytics"
    />
    <DashboardVolumeLifecycleOverview />
  </div>
</template>
