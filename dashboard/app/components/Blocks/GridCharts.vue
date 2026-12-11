<script setup lang="ts">
import { computed, ref } from 'vue'
import {
  formatCompactKes,
  formatKes,
  type OverviewAnalyticsPayload,
} from '~/utils/overviewAnalytics'

const props = defineProps<{
  childOrder: [0 | 1, 0 | 1]
  analytics: OverviewAnalyticsPayload
}>()

const barMode = ref<'combined' | 'job_only'>('combined')
const donutMode = ref<'billing' | 'system'>('billing')

const flexDirection = computed(() =>
  props.childOrder[0] === 1 ? 'md:flex-row-reverse' : 'md:flex-row',
)

const barData = computed(() =>
  props.analytics.time_series.map((p) => ({
    period: p.date,
    assetValuation: p.asset_valuation_kes,
    jobRevenue: p.job_revenue_kes,
  })),
)

const barCategories = computed(() =>
  barMode.value === 'combined'
    ? {
        assetValuation: { name: 'Asset Builds (KES)', color: '#2563eb' },
        jobRevenue: { name: 'Job Card Billing (KES)', color: '#10b981' },
      }
    : {
        jobRevenue: { name: 'Job Card Billing (KES)', color: '#10b981' },
      },
)

const barYAxis = computed(() =>
  barMode.value === 'combined' ? ['assetValuation', 'jobRevenue'] : ['jobRevenue'],
)

const barTotalValue = computed(() => {
  const kpis = props.analytics.kpis
  return barMode.value === 'combined'
    ? formatKes(kpis.asset_portfolio_value_kes + kpis.job_card_revenue_kes)
    : formatKes(kpis.job_card_revenue_kes)
})

const xFormatter = (i: number): string => barData.value[i]?.period ?? ''
const yFormatter = (v: number): string => formatCompactKes(v)

const donutData = computed(() => {
  const source =
    donutMode.value === 'billing'
      ? props.analytics.billing_mix
      : props.analytics.system_type_mix
  return source.map((item) => ({
    name: item.name,
    value: item.share_pct,
    amountKes: item.amount_kes,
    color: item.color,
  }))
})

const donutTotalValue = computed(() =>
  donutMode.value === 'billing'
    ? formatKes(props.analytics.kpis.job_card_revenue_kes)
    : formatKes(props.analytics.kpis.asset_portfolio_value_kes),
)
</script>
<template>
  <div :class="`flex flex-col ${flexDirection} w-full px-4 md:px-8 mb-6 gap-6`">
    <div class="w-full md:w-8/12">
      <CardsRevenueBarChartCard
        :title="barMode === 'combined' ? 'Asset Valuation & Job Billing (KES)' : 'Job Card Billed Revenue (KES)'"
        :subtitle="`Last ${analytics.range_days} days • ERPNext BOM valuations + field service draft invoices`"
        :total-value="barTotalValue"
        :data="barData"
        :categories="barCategories"
        :y-axis="barYAxis"
        :x-formatter="xFormatter"
        :y-formatter="yFormatter"
      >
        <template #actions>
          <div class="flex items-center gap-1">
            <UButton
              size="xs"
              :variant="barMode === 'combined' ? 'solid' : 'outline'"
              @click="barMode = 'combined'"
            >
              Combined
            </UButton>
            <UButton
              size="xs"
              :variant="barMode === 'job_only' ? 'solid' : 'outline'"
              @click="barMode = 'job_only'"
            >
              Job Billing
            </UButton>
          </div>
        </template>
      </CardsRevenueBarChartCard>
    </div>
    <div class="w-full md:w-4/12 relative">
      <CardsDonutChartCard
        :title="donutMode === 'billing' ? 'Job Billing Mix' : 'Portfolio by System Type'"
        :total-value="donutTotalValue"
        :center-title="donutMode === 'billing' ? 'Billing Mix' : 'System Types'"
        :center-subtitle="`Last ${analytics.range_days} days`"
        :column-label="donutMode === 'billing' ? 'Billing Factor' : 'System Type'"
        :data="donutData"
      >
        <template #actions>
          <div class="flex items-center gap-1">
            <UButton
              size="xs"
              :variant="donutMode === 'billing' ? 'solid' : 'outline'"
              @click="donutMode = 'billing'"
            >
              Billing
            </UButton>
            <UButton
              size="xs"
              :variant="donutMode === 'system' ? 'solid' : 'outline'"
              @click="donutMode = 'system'"
            >
              Systems
            </UButton>
          </div>
        </template>
      </CardsDonutChartCard>
    </div>
  </div>
</template>
