<script setup lang="ts">
import { formatKes } from '~/utils/overviewAnalytics'

interface DonutChartData {
  name: string;
  value: number;
  amountKes?: number;
  color: string;
}

defineProps<{
  data: DonutChartData[];
  title: string;
  totalValue: string;
  centerTitle?: string;
  centerSubtitle?: string;
  columnLabel?: string;
}>();
</script>
<template>
  <UCard>
    <div>
      <div class="flex flex-wrap items-center justify-between gap-2 mb-1">
        <h3 class="text-base font-medium text-highlighted">{{ title }}</h3>
        <slot name="actions" />
      </div>
      <div class="text-default font-semibold text-2xl">
        {{ totalValue }}
      </div>
    </div>
    <DonutChart
      :data="data"
      name-key="name"
      value-key="value"
      :categories="[{ key: 'value', label: 'Share (%)' }]"
      :height="200"
      :hide-legend="true"
      legend-position="bottom-center"
      :radius="0"
    >
      <div class="absolute text-center pointer-events-none">
        <div class="font-semibold text-sm text-highlighted">
          {{ centerTitle || 'KES Mix' }}
        </div>
        <div class="text-xs text-toned">
          {{ centerSubtitle || 'Selected range' }}
        </div>
      </div>
    </DonutChart>
    <div class="w-full space-y-2 divide-y divide-default">
      <div
        class="flex justify-between text-xs uppercase tracking-wide py-3 font-semibold text-toned"
      >
        <div>{{ columnLabel || 'Component' }}</div>
        <div>Amount / Share</div>
      </div>
      <div
        v-for="(cat, idx) in data"
        :key="idx"
        class="flex w-full items-center justify-between pb-2 pt-1 text-sm text-toned dark:text-muted gap-2"
      >
        <div class="flex items-center gap-3 min-w-0">
          <div
            class="h-4 w-1.5 rounded shrink-0"
            :style="{ backgroundColor: cat.color }"
          />
          <div class="truncate text-default font-medium">{{ cat.name }}</div>
        </div>
        <div class="text-right shrink-0">
          <span v-if="cat.amountKes !== undefined" class="text-xs text-toned mr-2">
            {{ formatKes(cat.amountKes) }}
          </span>
          <span class="font-semibold text-default">{{ cat.value }}%</span>
        </div>
      </div>
    </div>
  </UCard>
</template>
