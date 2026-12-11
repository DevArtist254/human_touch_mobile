<script setup lang="ts">
const LegendPosition = {
  Top: "top-center",
  Bottom: "bottom-center",
  Left: "left",
  Right: "right",
};

interface BarChartCategory {
  name: string;
  color: string;
}

defineProps<{
  title: string;
  subtitle?: string;
  totalValue: string;
  data: Record<string, string | number>[];
  categories: Record<string, BarChartCategory>;
  yAxis: string[];
  xFormatter: (i: number) => string;
  yFormatter: (i: number) => string;
}>();
</script>
<template>
  <UCard>
    <div class="mb-6">
      <div class="flex flex-wrap items-center justify-between gap-2 mb-1">
        <div>
          <h3 class="text-base font-medium text-highlighted">{{ title }}</h3>
          <p v-if="subtitle" class="text-xs text-toned">{{ subtitle }}</p>
        </div>
        <slot name="actions" />
      </div>
      <div class="text-default font-semibold text-2xl mt-1">{{ totalValue }}</div>
    </div>
    <BarChart
      :data="data"
      :height="328"
      :categories="categories"
      :y-axis="yAxis"
      :group-padding="0.1"
      :bar-padding="0.2"
      :x-num-ticks="6"
      :y-num-ticks="5"
      :radius="4"
      :x-formatter="xFormatter"
      :y-formatter="yFormatter"
      :legend-position="LegendPosition.Bottom"
      :hide-legend="false"
      :y-grid-line="true"
    />
  </UCard>
</template>
