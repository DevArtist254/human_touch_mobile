<script setup lang="ts">
import { volumeLifecycleOverview } from '~/data/dashboardData';

const data = volumeLifecycleOverview;
const selectedAsset = ref(data.assets[0]);
const selectedRange = ref('Last 7 days');
const maxVolume = Math.max(...data.dailyVolume.map(item => item.volume));
const formatVolume = (value: number) => `${(value / 1000).toFixed(1)}k L`;
</script>

<template>
  <section class="mx-4 mb-6 rounded-xl border border-default bg-elevated p-4 md:mx-8 md:p-6">
    <div class="mb-5 flex flex-col justify-between gap-3 md:flex-row md:items-center">
      <div>
        <div class="flex items-center gap-2"><UIcon name="i-lucide-droplets" class="text-cyan-500" /><h2 class="text-lg font-semibold">Volume Lifecycle Tracking</h2></div>
        <p class="text-sm text-muted">Cumulative production, backwash activity, consumable usage and remaining useful life.</p>
      </div>
      <div class="flex gap-2"><USelect v-model="selectedRange" :items="['Today', 'Last 7 days', 'Last 30 days']" class="w-36" /><UButton to="/calendar" variant="soft" icon="i-lucide-calendar-days">Open Calendar</UButton></div>
    </div>
    <div class="mb-6 grid grid-cols-2 gap-3 lg:grid-cols-4"><UCard><p class="text-xs text-muted">Volume today</p><p class="text-xl font-bold">{{ formatVolume(data.totals.volumeToday) }}</p><p class="text-xs text-emerald-500">+12.4% vs yesterday</p></UCard><UCard><p class="text-xs text-muted">Volume this month</p><p class="text-xl font-bold">{{ formatVolume(data.totals.volumeThisMonth) }}</p><p class="text-xs text-muted">Across all assets</p></UCard><UCard><p class="text-xs text-muted">Assets logging</p><p class="text-xl font-bold">{{ data.totals.activeAssets }}</p><p class="text-xs text-muted">Daily / shift capture</p></UCard><UCard><p class="text-xs text-muted">Lifecycle alerts</p><p class="text-xl font-bold text-amber-500">{{ data.totals.alerts }}</p><p class="text-xs text-muted">80% warning or due</p></UCard></div>
    <div class="grid gap-6 xl:grid-cols-[1.3fr_1fr]">
      <UCard><template #header><div class="flex justify-between"><div><h3 class="font-semibold">Production volume</h3><p class="text-xs text-muted">Litres captured from operator meter logs</p></div><UBadge color="info" variant="subtle">{{ selectedRange }}</UBadge></div></template><div class="flex h-52 items-end gap-3 border-b border-default px-2 pb-2"><div v-for="item in data.dailyVolume" :key="item.day" class="flex h-full flex-1 flex-col items-center justify-end gap-2"><div class="relative w-full max-w-12 rounded-t bg-cyan-500/80" :style="{ height: `${Math.max((item.volume / maxVolume) * 85, 8)}%` }"><span class="absolute -top-5 left-1/2 -translate-x-1/2 text-[10px] text-muted">{{ formatVolume(item.volume) }}</span></div><span class="text-xs text-muted">{{ item.day }}</span><span v-if="item.backwash" class="text-[10px] text-amber-500">{{ item.backwash }} BW</span></div></div></UCard>
      <UCard><template #header><div class="flex justify-between"><div><h3 class="font-semibold">Consumable lifecycle</h3><p class="text-xs text-muted">Usage and estimated RUL by asset</p></div><UButton to="/operations" size="xs" variant="ghost">View assets</UButton></div></template><div class="space-y-4"><button v-for="asset in data.assets" :key="asset.assetCode" class="w-full text-left" :class="selectedAsset.assetCode === asset.assetCode ? 'rounded-lg bg-elevated p-2' : 'p-2'" @click="selectedAsset = asset"><div class="mb-1 flex items-center justify-between gap-2"><span class="truncate text-sm font-medium">{{ asset.name }}</span><UBadge size="xs" :color="asset.status === 'Due' ? 'error' : asset.status === 'Warning' ? 'warning' : 'success'" variant="subtle">{{ asset.status }}</UBadge></div><div class="mb-1 h-2 rounded bg-accented"><div class="h-2 rounded" :class="asset.usage >= 100 ? 'bg-red-500' : asset.usage >= 80 ? 'bg-amber-500' : 'bg-emerald-500'" :style="{ width: `${Math.min(asset.usage, 100)}%` }"></div></div><div class="flex justify-between text-xs text-muted"><span>{{ asset.usage }}% consumed · {{ formatVolume(asset.volume) }} logged</span><span>{{ asset.rulDays ? `${asset.rulDays}d RUL` : 'Due now' }}</span></div></button></div></UCard>
    </div>
    <div class="mt-6 rounded-lg border border-default bg-default p-4"><div class="flex flex-col justify-between gap-3 md:flex-row md:items-center"><div><p class="text-xs uppercase tracking-wider text-muted">Selected asset · {{ selectedAsset.assetCode }}</p><h3 class="font-semibold">{{ selectedAsset.name }}</h3><p class="text-sm text-muted">Last capture: {{ selectedAsset.lastCapture }} · {{ formatVolume(selectedAsset.volume) }} cumulative volume</p></div><div class="flex gap-2"><UButton to="/operations" variant="soft" icon="i-lucide-message-square">Open Channel</UButton><UButton to="/calendar" icon="i-lucide-wrench">Schedule Service</UButton></div></div></div>
  </section>
</template>
