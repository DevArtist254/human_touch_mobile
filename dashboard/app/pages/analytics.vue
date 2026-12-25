<script setup lang="ts">
import { useSortable } from "@vueuse/integrations/useSortable";
import {
  buildSeedSingleAssetAnalytics,
  formatAssetKes,
  formatAssetSystemLabel,
  formatFilterTechLabel,
  type SingleAssetAnalyticsPayload,
} from "~/utils/singleAssetAnalytics";
import type { PlantHealthAssetSummary } from "~/utils/plantHealthDashboard";

definePageMeta({
  title: "RO & Asset Analytics",
});

const route = useRoute();
const router = useRouter();

const RANGE_OPTIONS = [
  { label: "Last 7 days", days: 7 },
  { label: "Last 30 days", days: 30 },
  { label: "Last 90 days", days: 90 },
];

const selectedAssetId = ref(
  typeof route.query.assetId === "string" ? route.query.assetId.trim() : "",
);
const selectedRange = ref("Last 30 days");
const activeView = ref<"ro-health" | "telemetry">(
  route.query.tab === "telemetry" ? "telemetry" : "ro-health",
);
const roHealthAssets = ref<PlantHealthAssetSummary[]>([]);
const roHealthDataSource = ref<"live" | "preview">("preview");
const roHealthPanelRef = ref<{
  refresh: () => Promise<void>;
  openShiftModal: () => void;
  pending: boolean;
} | null>(null);

const rangeDays = computed(
  () => RANGE_OPTIONS.find((r) => r.label === selectedRange.value)?.days ?? 30,
);

const { data: fetchedData, pending, refresh } = await useFetch<SingleAssetAnalyticsPayload>(
  "/api/analytics/asset",
  {
    key: "single-asset-analytics",
    query: computed(() => ({
      assetId: selectedAssetId.value || undefined,
      days: rangeDays.value,
    })),
    watch: [selectedAssetId, rangeDays],
  },
);

const payload = computed<SingleAssetAnalyticsPayload>(
  () =>
    fetchedData.value ??
    buildSeedSingleAssetAnalytics({
      assetId: selectedAssetId.value || undefined,
      days: rangeDays.value,
    }),
);

const asset = computed(() => payload.value.selected_asset);
const activeAssetId = computed(
  () => selectedAssetId.value || asset.value?.asset_id || "RO-1000-001",
);
const kpis = computed(() => payload.value.kpis);
const dailyVolume = computed(() => payload.value.daily_volume ?? []);
const filterUnits = computed(() => payload.value.filter_units ?? []);
const costBreakdown = computed(() => payload.value.cost_breakdown ?? []);
const recentJobs = computed(() => payload.value.recent_job_cards ?? []);
const alertsAndPrompts = computed(() => payload.value.alerts_and_prompts ?? []);
const channelMessages = computed(() => payload.value.recent_channel_messages ?? []);

// Sync selectedAssetId with resolved asset & URL query
watch(
  () => payload.value.selected_asset?.asset_id,
  (resolvedId) => {
    if (resolvedId && !selectedAssetId.value) {
      selectedAssetId.value = resolvedId;
    }
  },
  { immediate: true },
);

watch([selectedAssetId, activeView], ([nextId, nextTab]) => {
  const nextQuery: Record<string, string> = {
    ...(route.query as Record<string, string>),
    tab: nextTab,
  };
  if (nextId) nextQuery.assetId = nextId;
  if (route.query.assetId !== nextQuery.assetId || route.query.tab !== nextQuery.tab) {
    router.replace({ query: nextQuery });
  }
});

const assetSelectorItems = computed(() => {
  const seen = new Set<string>();
  const items: Array<{ label: string; value: string }> = [];
  for (const item of payload.value.available_assets ?? []) {
    if (seen.has(item.asset_id)) continue;
    seen.add(item.asset_id);
    items.push({
      label: `${item.asset_id} — ${item.asset_name} (${item.client_name})`,
      value: item.asset_id,
    });
  }
  for (const ro of roHealthAssets.value) {
    if (seen.has(ro.asset_id)) continue;
    seen.add(ro.asset_id);
    items.push({
      label: `${ro.asset_id} — ${ro.site_name} (${Math.round(ro.plant_production_lph)} LPH RO)`,
      value: ro.asset_id,
    });
  }
  return items;
});

async function refreshAll() {
  await Promise.all([
    refresh(),
    roHealthPanelRef.value?.refresh?.(),
  ]);
}

const maxDailyVolume = computed(() =>
  Math.max(...dailyVolume.value.map((d) => Number(d.volume_m3) || 0), 1),
);

const kpiOrder = ref(["volume", "rul", "spend", "alerts"]);
const gridRef = ref();
useSortable(gridRef, kpiOrder, { animation: 200, handle: ".kpi-drag-handle" });

function barHeightPct(vol: number): string {
  const pct = Math.max(10, Math.round((vol / maxDailyVolume.value) * 100));
  return `${pct}%`;
}

function rulBarColor(consumedPct: number): string {
  if (consumedPct >= 90) return "bg-red-500";
  if (consumedPct >= 75) return "bg-amber-500";
  return "bg-emerald-500";
}

function lifecycleBadgeColor(status: string) {
  const s = status.toLowerCase();
  if (s === "critical" || s === "due" || s === "degraded") return "error";
  if (s === "warning" || s === "monitor") return "warning";
  return "success";
}

function severityColor(severity: string) {
  const s = severity.toUpperCase();
  if (s === "CRITICAL") return "error";
  if (s === "WARNING") return "warning";
  return "info";
}

function jobStatusColor(status: string) {
  const s = status.toLowerCase();
  if (s === "completed" || s === "approved") return "success";
  if (s === "dispatched" || s === "in_progress") return "info";
  if (s === "pending_review") return "warning";
  return "neutral";
}

function costBarColor(key: string): string {
  if (key === "consumables") return "bg-blue-600 dark:bg-blue-500";
  if (key === "labor") return "bg-violet-600 dark:bg-violet-500";
  if (key === "work_done") return "bg-emerald-600 dark:bg-emerald-500";
  return "bg-amber-500";
}

function formatDateShort(iso?: string | null): string {
  if (!iso) return "—";
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return iso.slice(0, 10);
  return parsed.toLocaleDateString("en-KE", {
    day: "2-digit",
    month: "short",
    hour: "2-digit",
    minute: "2-digit",
  });
}
</script>

<template>
  <div class="min-h-screen bg-default pb-10">
    <!-- Top Header & Asset Switcher -->
    <div
      class="flex flex-col gap-4 px-4 pt-6 pb-4 lg:flex-row lg:items-center lg:justify-between md:px-8"
    >
      <div>
        <div class="flex flex-wrap items-center gap-2.5">
          <h1 class="text-xl font-semibold text-highlighted">RO &amp; Asset Analytics</h1>
          <UBadge
            :label="
              payload.data_source === 'live' || roHealthDataSource === 'live'
                ? 'Live Telemetry (KES)'
                : 'Kenya Ops Preview (KES)'
            "
            :color="
              payload.data_source === 'live' || roHealthDataSource === 'live' ? 'success' : 'info'
            "
            variant="subtle"
            size="sm"
          />
        </div>
        <p class="mt-0.5 text-xs text-toned">
          RO plant health, 8-consumable RUL, AM/PM shift logs, PM-01..PM-18, production volume (m³), and KES maintenance spend
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <USelect
          v-model="selectedAssetId"
          :items="assetSelectorItems"
          value-key="value"
          label-key="label"
          placeholder="Select asset..."
          class="w-full sm:w-80"
        />
        <USelect
          v-if="activeView === 'telemetry'"
          v-model="selectedRange"
          :items="RANGE_OPTIONS.map((r) => r.label)"
          class="w-36"
        />
        <UButton
          variant="outline"
          color="neutral"
          :loading="pending"
          @click="refreshAll()"
        >
          <UIcon name="i-lucide-refresh-cw" />
          Refresh
        </UButton>
      </div>
    </div>

    <div class="space-y-5 px-4 md:px-8">
      <!-- Selected Asset Profile & Quick Actions Banner -->
      <UCard v-if="asset" :ui="{ body: 'p-4 md:p-5' }">
        <div class="flex flex-col justify-between gap-4 xl:flex-row xl:items-center">
          <div class="space-y-1.5">
            <div class="flex flex-wrap items-center gap-2">
              <span class="font-mono text-sm font-bold text-primary">{{ activeAssetId }}</span>
              <UBadge :label="formatAssetSystemLabel(asset.system_type)" color="neutral" variant="subtle" size="xs" />
              <UBadge
                :label="asset.status"
                :color="asset.status === 'Commissioned' ? 'success' : 'warning'"
                variant="soft"
                size="xs"
              />
              <NuxtLink
                :to="{ path: '/operations', query: { channel: asset.channel_handle } }"
                class="inline-flex items-center rounded-full bg-primary/10 px-2.5 py-0.5 font-mono text-xs font-medium text-primary hover:bg-primary/20 transition"
              >
                {{ asset.channel_handle }}
              </NuxtLink>
            </div>
            <h2 class="text-lg font-semibold text-highlighted">{{ asset.asset_name }}</h2>
            <div class="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-muted">
              <span>{{ asset.client_name }} · {{ asset.site_name }}</span>
              <span>Geofence: {{ asset.geofence_radius_m }}m · {{ asset.qr_contacts_count }} QR contact(s)</span>
              <span class="font-mono">BOM: {{ asset.erpnext_bom_id }}</span>
              <span class="font-medium text-default">
                Assembled Value: {{ formatAssetKes(asset.total_value_kes) }}
              </span>
            </div>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <UButton
              :to="{ path: '/operations', query: { channel: asset.channel_handle } }"
              variant="soft"
              color="primary"
              size="sm"
              icon="i-lucide-message-square"
            >
              Open Channel
            </UButton>
            <UButton
              to="/job-cards"
              variant="outline"
              color="neutral"
              size="sm"
              icon="i-lucide-clipboard-check"
            >
              Dispatch Job Card
            </UButton>
            <UButton
              :to="{ path: '/asset-builder', query: { assetId: activeAssetId } }"
              variant="outline"
              color="neutral"
              size="sm"
              icon="i-lucide-wrench"
            >
              Open in Builder
            </UButton>
          </div>
        </div>
      </UCard>

      <!-- Unified Analytics Mode Switcher -->
      <div class="flex flex-wrap items-center gap-2 border-b border-default pb-3">
        <UButton
          :variant="activeView === 'ro-health' ? 'solid' : 'ghost'"
          :color="activeView === 'ro-health' ? 'primary' : 'neutral'"
          size="sm"
          icon="i-lucide-heart-pulse"
          @click="activeView = 'ro-health'"
        >
          RO Plant Health, Shift Log &amp; PM
        </UButton>
        <UButton
          :variant="activeView === 'telemetry' ? 'solid' : 'ghost'"
          :color="activeView === 'telemetry' ? 'primary' : 'neutral'"
          size="sm"
          icon="i-lucide-bar-chart-3"
          @click="activeView = 'telemetry'"
        >
          Volume, Filter Media &amp; Cost (KES)
        </UButton>
      </div>

      <!-- VIEW 1: RO PLANT HEALTH, SHIFT READINGS, PM-01..18 & MAJOR SERVICE -->
      <AnalyticsRoPlantHealthPanel
        v-show="activeView === 'ro-health'"
        ref="roHealthPanelRef"
        :asset-id="activeAssetId"
        :site-name="asset?.site_name"
        @assets-loaded="roHealthAssets = $event"
        @data-source="roHealthDataSource = $event"
      />

      <!-- VIEW 2: VOLUME, FILTER MEDIA & COST ANALYTICS -->
      <template v-if="activeView === 'telemetry' && asset">
      <!-- 4 Draggable KPI Cards -->
      <div ref="gridRef" class="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <template v-for="key in kpiOrder" :key="key">
          <!-- KPI 1: Production Volume -->
          <UCard v-if="key === 'volume'" :ui="{ body: 'p-4' }">
            <div class="flex items-start justify-between">
              <p class="text-xs font-medium text-muted">Production Volume ({{ rangeDays }}d)</p>
              <UIcon name="i-lucide-grip" class="kpi-drag-handle size-4 text-dimmed cursor-move" />
            </div>
            <div class="mt-1.5 flex items-baseline justify-between gap-2">
              <span class="text-2xl font-bold text-highlighted">
                {{ kpis.period_volume_m3.toLocaleString("en-KE") }} m³
              </span>
              <UBadge
                :label="`${kpis.verified_captures_pct}% Verified`"
                color="success"
                variant="soft"
                size="xs"
              />
            </div>
            <p class="mt-1.5 text-xs text-muted">
              Avg {{ kpis.avg_daily_volume_m3 }} m³/day · {{ kpis.cumulative_volume_m3.toLocaleString("en-KE") }} m³ totalizer
            </p>
          </UCard>

          <!-- KPI 2: Tightest Filter RUL -->
          <UCard v-else-if="key === 'rul'" :ui="{ body: 'p-4' }">
            <div class="flex items-start justify-between">
              <p class="text-xs font-medium text-muted">Lowest Filter RUL Remaining</p>
              <UIcon name="i-lucide-grip" class="kpi-drag-handle size-4 text-dimmed cursor-move" />
            </div>
            <div class="mt-1.5 flex items-baseline justify-between gap-2">
              <span class="text-2xl font-bold text-highlighted">
                {{ kpis.lowest_rul_pct_remaining }}%
              </span>
              <UBadge
                :label="kpis.lowest_rul_days != null ? `~${kpis.lowest_rul_days}d left` : `${kpis.filter_units_count} units`"
                :color="kpis.highest_consumed_pct >= 90 ? 'error' : kpis.highest_consumed_pct >= 75 ? 'warning' : 'success'"
                variant="soft"
                size="xs"
              />
            </div>
            <p class="mt-1.5 truncate text-xs text-muted" :title="kpis.lowest_rul_unit_name">
              {{ kpis.lowest_rul_unit_name }}
            </p>
          </UCard>

          <!-- KPI 3: Maintenance Spend (KES) -->
          <UCard v-else-if="key === 'spend'" :ui="{ body: 'p-4' }">
            <div class="flex items-start justify-between">
              <p class="text-xs font-medium text-muted">Maintenance Spend (KES)</p>
              <UIcon name="i-lucide-grip" class="kpi-drag-handle size-4 text-dimmed cursor-move" />
            </div>
            <div class="mt-1.5 flex items-baseline justify-between gap-2">
              <span class="text-2xl font-bold text-highlighted">
                {{ formatAssetKes(kpis.maintenance_spend_kes) }}
              </span>
            </div>
            <p class="mt-1.5 text-xs text-muted">
              {{ kpis.maintenance_to_value_pct }}% of asset value · {{ kpis.job_cards_count }} job(s) · {{ kpis.active_service_hours }}h on-site
            </p>
          </UCard>

          <!-- KPI 4: Water Quality & Alerts -->
          <UCard v-else :ui="{ body: 'p-4' }">
            <div class="flex items-start justify-between">
              <p class="text-xs font-medium text-muted">Open Prompts, Alerts &amp; Quality</p>
              <UIcon name="i-lucide-grip" class="kpi-drag-handle size-4 text-dimmed cursor-move" />
            </div>
            <div class="mt-1.5 flex items-baseline justify-between gap-2">
              <span class="text-2xl font-bold text-highlighted">
                {{ kpis.open_prompts_count + kpis.open_alerts_count }}
              </span>
              <UBadge
                :label="kpis.critical_alerts_count > 0 ? `${kpis.critical_alerts_count} Critical` : 'Normal'"
                :color="kpis.critical_alerts_count > 0 ? 'error' : kpis.open_prompts_count > 0 ? 'warning' : 'success'"
                variant="soft"
                size="xs"
              />
            </div>
            <p class="mt-1.5 text-xs text-muted">
              TDS: {{ kpis.latest_effluent_tds_ppm != null ? `${kpis.latest_effluent_tds_ppm} ppm` : "—" }} ·
              Turbidity: {{ kpis.latest_turbidity_ntu != null ? `${kpis.latest_turbidity_ntu} NTU` : "—" }}
            </p>
          </UCard>
        </template>
      </div>

      <!-- Row 1: Daily Volume Chart + Filter Units RUL -->
      <div class="grid grid-cols-1 gap-4 xl:grid-cols-12">
        <!-- Daily Production Volume -->
        <UCard class="xl:col-span-7">
          <template #header>
            <div class="flex items-center justify-between gap-2">
              <div>
                <h3 class="text-base font-semibold text-highlighted">Daily Production Volume (m³)</h3>
                <p class="text-xs text-muted">Camera-captured meter register deltas over the selected window</p>
              </div>
              <UBadge color="info" variant="subtle">{{ selectedRange }}</UBadge>
            </div>
          </template>

          <div v-if="dailyVolume.length" class="space-y-4">
            <div class="flex h-56 items-end gap-2 border-b border-default px-1 pt-6 pb-2">
              <div
                v-for="point in dailyVolume"
                :key="point.bucket_key"
                class="group flex h-full flex-1 flex-col items-center justify-end gap-1.5"
              >
                <div
                  class="relative w-full max-w-10 rounded-t bg-blue-600/85 dark:bg-blue-500/85 hover:bg-blue-600 transition"
                  :style="{ height: barHeightPct(point.volume_m3) }"
                  :title="`${point.date}: ${point.volume_m3} m³${point.effluent_tds_ppm != null ? ` · TDS ${point.effluent_tds_ppm} ppm` : ''}`"
                >
                  <span
                    class="absolute -top-5 left-1/2 -translate-x-1/2 whitespace-nowrap text-[10px] font-medium text-muted"
                  >
                    {{ point.volume_m3 }}
                  </span>
                </div>
                <span class="text-[10px] text-muted truncate max-w-full">{{ point.date }}</span>
              </div>
            </div>
            <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
              <span>{{ kpis.captures_count }} meter reading capture(s) in window</span>
              <span>Target TDS: {{ asset.data_sheet.target_tds_ppm != null ? `≤ ${asset.data_sheet.target_tds_ppm} ppm` : "Not set" }}</span>
            </div>
          </div>
          <p v-else class="py-12 text-center text-sm text-muted">
            No camera volume captures logged for {{ asset.asset_id }} in this window yet.
          </p>
        </UCard>

        <!-- Filter Units & Consumable RUL -->
        <UCard class="xl:col-span-5">
          <template #header>
            <div class="flex items-center justify-between gap-2">
              <div>
                <h3 class="text-base font-semibold text-highlighted">Filter Units &amp; Consumable RUL</h3>
                <p class="text-xs text-muted">Media exhaustion, backwash heads &amp; ΔP pressure</p>
              </div>
              <UBadge
                :label="`${filterUnits.length} unit(s)`"
                color="neutral"
                variant="subtle"
              />
            </div>
          </template>

          <div v-if="filterUnits.length" class="space-y-4">
            <div
              v-for="unit in filterUnits"
              :key="unit.unit_id"
              class="rounded-lg border border-default p-3 space-y-2"
            >
              <div class="flex items-start justify-between gap-2">
                <div class="min-w-0">
                  <div class="truncate text-sm font-medium text-highlighted">{{ unit.unit_name }}</div>
                  <div class="flex flex-wrap items-center gap-1.5 text-[11px] text-muted mt-0.5">
                    <span>{{ formatFilterTechLabel(unit.technology_type) }}</span>
                    <span>·</span>
                    <span>{{ unit.auto_schedule_summary }}</span>
                  </div>
                </div>
                <div class="flex shrink-0 items-center gap-1">
                  <UBadge
                    :label="unit.head_type"
                    :color="unit.head_type === 'AUTOMATIC' ? 'primary' : 'neutral'"
                    variant="subtle"
                    size="xs"
                  />
                  <UBadge
                    :label="unit.lifecycle_status"
                    :color="lifecycleBadgeColor(unit.lifecycle_status)"
                    variant="soft"
                    size="xs"
                  />
                </div>
              </div>

              <div class="h-2.5 w-full rounded-full bg-elevated overflow-hidden">
                <div
                  class="h-2.5 rounded-full transition-all"
                  :class="rulBarColor(unit.consumed_pct)"
                  :style="{ width: `${Math.min(100, unit.consumed_pct)}%` }"
                />
              </div>

              <div class="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
                <span>
                  {{ unit.consumed_pct }}% ({{ unit.cumulative_volume_m3.toLocaleString("en-KE") }} / {{ unit.rated_capacity_m3.toLocaleString("en-KE") }} m³)
                </span>
                <span class="font-medium text-default">
                  {{ unit.rul_estimated_days != null ? `~${unit.rul_estimated_days}d RUL` : `${unit.rul_remaining_m3} m³ left` }}
                  <template v-if="unit.latest_delta_p_bar != null">
                    · ΔP {{ unit.latest_delta_p_bar }}/{{ unit.max_delta_p_bar }} bar
                  </template>
                </span>
              </div>
            </div>
          </div>
          <p v-else class="py-12 text-center text-sm text-muted">
            No filter consumable units registered on this asset yet.
          </p>
        </UCard>
      </div>

      <!-- Row 2: KES Maintenance Cost Breakdown + Technical Data Sheet / Alerts / Channel Feed -->
      <div class="grid grid-cols-1 gap-4 xl:grid-cols-12">
        <!-- Cost Breakdown & Job Card History -->
        <UCard class="xl:col-span-7">
          <template #header>
            <div class="flex items-center justify-between gap-2">
              <div>
                <h3 class="text-base font-semibold text-highlighted">Maintenance Spend &amp; Service History (KES)</h3>
                <p class="text-xs text-muted">Breakdown across Consumables (ERP + Upward Adj.), Labor, Work Done &amp; Transport</p>
              </div>
              <span class="text-sm font-bold text-highlighted">
                {{ formatAssetKes(kpis.maintenance_spend_kes) }}
              </span>
            </div>
          </template>

          <div class="space-y-5">
            <!-- Proportional Cost Bars -->
            <div class="space-y-3">
              <div v-for="row in costBreakdown" :key="row.key" class="space-y-1">
                <div class="flex items-center justify-between text-xs">
                  <div>
                    <span class="font-medium text-default">{{ row.label }}</span>
                    <span class="ml-2 text-muted">{{ row.note }}</span>
                  </div>
                  <span class="font-semibold text-highlighted whitespace-nowrap">
                    {{ formatAssetKes(row.amount_kes) }} ({{ row.share_pct }}%)
                  </span>
                </div>
                <div class="h-2 w-full rounded-full bg-elevated overflow-hidden">
                  <div
                    class="h-2 rounded-full"
                    :class="costBarColor(row.key)"
                    :style="{ width: `${Math.min(100, row.share_pct)}%` }"
                  />
                </div>
              </div>
            </div>

            <!-- Recent Asset Job Cards -->
            <div class="border-t border-default pt-4">
              <div class="mb-2 flex items-center justify-between">
                <h4 class="text-xs font-semibold uppercase tracking-wider text-muted">
                  Recent Job Cards for {{ asset.asset_id }}
                </h4>
                <UButton to="/job-cards" size="xs" variant="ghost">View All Jobs</UButton>
              </div>

              <div v-if="recentJobs.length" class="overflow-x-auto">
                <table class="w-full text-left text-xs">
                  <thead>
                    <tr class="border-b border-default text-muted">
                      <th class="py-2 pr-3">Job Card</th>
                      <th class="py-2 pr-3">Technician</th>
                      <th class="py-2 pr-3">Active Hrs</th>
                      <th class="py-2 pr-3">Status</th>
                      <th class="py-2 text-right">Billed (KES)</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="job in recentJobs"
                      :key="job.id"
                      class="border-b border-default last:border-b-0"
                    >
                      <td class="py-2.5 pr-3">
                        <div class="font-mono font-semibold text-highlighted">{{ job.job_card_no }}</div>
                        <div class="text-muted line-clamp-1">{{ job.title }}</div>
                      </td>
                      <td class="py-2.5 pr-3 text-default">{{ job.assigned_technician }}</td>
                      <td class="py-2.5 pr-3 font-mono text-muted">{{ job.active_hours }}h</td>
                      <td class="py-2.5 pr-3">
                        <UBadge :label="job.status" :color="jobStatusColor(job.status)" variant="soft" size="xs" />
                      </td>
                      <td class="py-2.5 text-right font-semibold text-highlighted">
                        {{ formatAssetKes(job.total_kes) }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <p v-else class="py-4 text-center text-xs text-muted">
                No job cards dispatched for this asset yet.
              </p>
            </div>
          </div>
        </UCard>

        <!-- Right Column: Data Sheet, Open Prompts/Alerts & Channel Activity -->
        <div class="space-y-4 xl:col-span-5">
          <!-- Technical Data Sheet -->
          <UCard>
            <template #header>
              <div class="flex items-center justify-between">
                <h3 class="text-base font-semibold text-highlighted">Technical Data Sheet</h3>
                <UBadge :label="`${asset.components_count} BOM items`" color="neutral" variant="subtle" size="xs" />
              </div>
            </template>

            <div class="grid grid-cols-2 gap-3 text-xs">
              <div class="rounded-lg bg-elevated/60 p-2.5">
                <p class="text-muted">Design Flow</p>
                <p class="mt-0.5 font-semibold text-highlighted">
                  {{ asset.data_sheet.design_flow_m3h != null ? `${asset.data_sheet.design_flow_m3h} m³/h` : "—" }}
                </p>
              </div>
              <div class="rounded-lg bg-elevated/60 p-2.5">
                <p class="text-muted">Recovery Rate</p>
                <p class="mt-0.5 font-semibold text-highlighted">
                  {{ asset.data_sheet.recovery_rate_pct != null ? `${asset.data_sheet.recovery_rate_pct}%` : "—" }}
                </p>
              </div>
              <div class="rounded-lg bg-elevated/60 p-2.5">
                <p class="text-muted">Operating Pressure</p>
                <p class="mt-0.5 font-semibold text-highlighted">
                  {{ asset.data_sheet.operating_pressure_bar != null ? `${asset.data_sheet.operating_pressure_bar} bar` : "—" }}
                </p>
              </div>
              <div class="rounded-lg bg-elevated/60 p-2.5">
                <p class="text-muted">Target Permeate TDS</p>
                <p class="mt-0.5 font-semibold text-highlighted">
                  {{ asset.data_sheet.target_tds_ppm != null ? `≤ ${asset.data_sheet.target_tds_ppm} ppm` : "—" }}
                </p>
              </div>
            </div>

            <div class="mt-3 space-y-1.5 text-xs">
              <div v-if="asset.data_sheet.pump_spec" class="flex justify-between gap-2 border-t border-default pt-2">
                <span class="text-muted">Pump Spec</span>
                <span class="text-right font-medium text-default">{{ asset.data_sheet.pump_spec }}</span>
              </div>
              <div v-if="asset.data_sheet.power_spec" class="flex justify-between gap-2 border-t border-default pt-2">
                <span class="text-muted">Power Supply</span>
                <span class="text-right font-medium text-default">{{ asset.data_sheet.power_spec }}</span>
              </div>
            </div>
          </UCard>

          <!-- Open Prompts & Alerts -->
          <UCard>
            <template #header>
              <div class="flex items-center justify-between">
                <h3 class="text-base font-semibold text-highlighted">Alerts &amp; Filter Prompts</h3>
                <UBadge
                  :label="`${alertsAndPrompts.length} active`"
                  :color="alertsAndPrompts.length > 0 ? 'warning' : 'success'"
                  variant="soft"
                  size="xs"
                />
              </div>
            </template>

            <div v-if="alertsAndPrompts.length" class="space-y-2.5">
              <div
                v-for="item in alertsAndPrompts"
                :key="item.id"
                class="rounded-lg border border-default p-3 space-y-1"
              >
                <div class="flex items-center justify-between gap-2">
                  <UBadge :label="`${item.kind} · ${item.severity}`" :color="severityColor(item.severity)" variant="soft" size="xs" />
                  <span class="text-[11px] text-muted">{{ formatDateShort(item.created_at) }}</span>
                </div>
                <p class="text-xs font-semibold text-highlighted">{{ item.title }}</p>
                <p class="text-xs text-muted">{{ item.message }}</p>
              </div>
            </div>
            <p v-else class="py-4 text-center text-xs text-muted">
              No active warnings or replacement prompts for {{ asset.asset_id }}.
            </p>
          </UCard>

          <!-- Recent #asset-<id> Channel Activity -->
          <UCard>
            <template #header>
              <div class="flex items-center justify-between">
                <h3 class="text-base font-semibold text-highlighted">
                  Recent {{ asset.channel_handle }} Activity
                </h3>
                <UButton
                  :to="{ path: '/operations', query: { channel: asset.channel_handle } }"
                  size="xs"
                  variant="ghost"
                >
                  Open Feed
                </UButton>
              </div>
            </template>

            <div v-if="channelMessages.length" class="space-y-3">
              <div
                v-for="msg in channelMessages"
                :key="msg.message_id"
                class="border-b border-default pb-2.5 last:border-b-0 last:pb-0"
              >
                <div class="flex items-center justify-between gap-2 text-xs">
                  <span class="font-medium text-highlighted">
                    {{ msg.sender_name }}
                    <span class="font-normal text-muted">({{ msg.sender_role }})</span>
                  </span>
                  <span class="text-[11px] text-muted">{{ formatDateShort(msg.created_at) }}</span>
                </div>
                <p class="mt-1 text-xs text-default">{{ msg.body }}</p>
              </div>
            </div>
            <p v-else class="py-4 text-center text-xs text-muted">
              No recent messages in {{ asset.channel_handle }}.
            </p>
          </UCard>
        </div>
      </div>
      </template>
    </div>
  </div>
</template>
