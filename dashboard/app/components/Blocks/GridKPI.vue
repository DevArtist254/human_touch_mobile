<script setup lang="ts">
import { computed } from 'vue'
import { formatKes, type OverviewAnalyticsPayload } from '~/utils/overviewAnalytics'

const props = defineProps<{
  analytics: OverviewAnalyticsPayload
}>()

const assetChartData = computed(() =>
  props.analytics.time_series.map((p) => ({
    date: p.date,
    assetValuation: p.asset_valuation_kes,
  })),
)

const jobRevenueChartData = computed(() =>
  props.analytics.time_series.map((p) => ({
    date: p.date,
    jobRevenue: p.job_revenue_kes,
  })),
)

const exceptionsChartData = computed(() =>
  props.analytics.time_series.map((p) => ({
    date: p.date,
    exceptions: p.exceptions_count,
  })),
)

const assetCategories = {
  assetValuation: { name: 'Asset Valuation (KES)', color: '#2563eb' },
}

const jobRevenueCategories = {
  jobRevenue: { name: 'Job Card Revenue (KES)', color: '#10b981' },
}

const exceptionsCategories = {
  exceptions: { name: 'Exceptions & Prompts', color: '#f59e0b' },
}
</script>
<template>
  <div class="grid grid-cols-1 gap-6 md:grid-cols-2 xl:grid-cols-6 w-full px-4 md:px-8 mb-6">
    <div class="w-full md:col-span-1 xl:col-span-2">
      <CardsSalesCard
        title="Asset Portfolio Value"
        :value="formatKes(analytics.kpis.asset_portfolio_value_kes)"
        :badge-label="`${analytics.kpis.commissioned_builds_count}/${analytics.kpis.total_builds_count} Commissioned`"
        badge-color="primary"
        :subtitle="`BOM ${formatKes(analytics.kpis.components_value_kes)} • Assembly ${formatKes(analytics.kpis.assembly_cost_kes)}`"
        :chart-data="assetChartData"
        :categories="assetCategories"
      />
    </div>
    <div class="w-full md:col-span-1 xl:col-span-2">
      <CardsRevenueCard
        title="Job Card Billed Revenue"
        :value="formatKes(analytics.kpis.job_card_revenue_kes)"
        :badge-label="`${analytics.kpis.job_cards_count} Jobs`"
        badge-color="success"
        :subtitle="`#asset: ${analytics.kpis.asset_channel_jobs_count} • #job: ${analytics.kpis.standalone_job_channel_jobs_count} • +${formatKes(analytics.kpis.consumables_upward_adjustment_kes)} adj`"
        :chart-data="jobRevenueChartData"
        :categories="jobRevenueCategories"
      />
    </div>
    <div class="w-full md:col-span-2">
      <CardsReturnsCard
        title="Exceptions & Filter Alerts"
        :value="String(analytics.kpis.exceptions_and_prompts_count)"
        :badge-label="`${analytics.kpis.open_filter_prompts_count} Open Prompts`"
        badge-color="warning"
        :subtitle="`Warranty / AMC Covered: ${formatKes(analytics.kpis.covered_warranty_amc_kes)}`"
        :chart-data="exceptionsChartData"
        :categories="exceptionsCategories"
      />
    </div>
  </div>
</template>
