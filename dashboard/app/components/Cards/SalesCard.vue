<script setup lang="ts">
interface ChartDataItem {
  date: string;
  [key: string]: string | number;
}

const props = defineProps<{
  chartData: ChartDataItem[];
  categories: Record<string, { name: string; color: string }>;
  title: string;
  value: string;
  subtitle?: string;
  badgeLabel?: string;
  badgeColor?: 'primary' | 'secondary' | 'success' | 'info' | 'warning' | 'error' | 'neutral';
}>();

const xFormatter = (tick: number, _i: number, _ticks: number[]): string =>
  props.chartData[tick]?.date ?? "";
</script>
<template>
  <UCard>
    <div class="flex items-center justify-between gap-2 mb-1">
      <h3 class="text-base font-medium text-highlighted">{{ title }}</h3>
      <UBadge
        v-if="badgeLabel"
        :label="badgeLabel"
        :color="badgeColor || 'primary'"
        variant="subtle"
        size="sm"
      />
    </div>
    <div class="text-default font-semibold text-2xl">{{ value }}</div>
    <p v-if="subtitle" class="text-xs text-toned mt-1 truncate">
      {{ subtitle }}
    </p>
    <div class="mt-4">
      <AreaChart
        :data="chartData"
        :height="90"
        :x-num-ticks="4"
        :y-num-ticks="1"
        :categories="categories"
        :x-formatter="xFormatter"
        :curve-type="CurveType.Linear"
        :legend-position="LegendPosition.Top"
        :hide-legend="true"
      />
    </div>
  </UCard>
</template>
