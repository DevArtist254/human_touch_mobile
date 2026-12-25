<script setup lang="ts">
import {
  buildPreviewPlantHealthPayload,
  consumableUnitPrompt,
  formatConsumableStatusLabel,
  formatPmFrequencyLabel,
  formatPmStatusLabel,
  formatServiceTypeLabel,
  type ConsumableStatus,
  type PlantConsumableCard,
  type PlantHealthDashboardPayload,
  type PlantMajorServiceRecord,
  type PlantPmTask,
  type PmTaskStatus,
} from "~/utils/plantHealthDashboard";

const props = defineProps<{
  assetId: string;
  siteName?: string;
}>();

const emit = defineEmits<{
  (e: "assets-loaded", assets: PlantHealthDashboardPayload["assets"]): void;
  (e: "data-source", source: "live" | "preview"): void;
}>();

const toast = useToast();

const effectiveAssetId = computed(() => props.assetId?.trim() || "RO-1000-001");
const activeSubTab = ref<"health" | "shifts" | "pm" | "service">("health");
const consumableFilter = ref<"all" | "attention" | "healthy">("all");
const pmRoleFilter = ref<"all" | "OPERATOR" | "TECHNICIAN">("all");

const { data: fetchedData, pending, refresh } = await useFetch<PlantHealthDashboardPayload>(
  "/api/plant-health",
  {
    key: computed(() => `ro-plant-health-${effectiveAssetId.value}`),
    query: computed(() => ({
      assetId: effectiveAssetId.value,
    })),
    watch: [effectiveAssetId],
  },
);

const payload = computed<PlantHealthDashboardPayload>(
  () => fetchedData.value ?? buildPreviewPlantHealthPayload(effectiveAssetId.value),
);

watch(
  payload,
  (next) => {
    emit("assets-loaded", next.assets ?? []);
    emit("data-source", next.data_source);
  },
  { immediate: true },
);

const snapshot = computed(() => payload.value.snapshot);

const filteredConsumables = computed(() => {
  const list = snapshot.value.consumables ?? [];
  if (consumableFilter.value === "attention") {
    return list.filter((c) => c.status !== "HEALTHY");
  }
  if (consumableFilter.value === "healthy") {
    return list.filter((c) => c.status === "HEALTHY");
  }
  return list;
});

const filteredPmTasks = computed(() => {
  const list = snapshot.value.pm_tasks ?? [];
  if (pmRoleFilter.value === "all") return list;
  return list.filter((t) => t.responsible === pmRoleFilter.value);
});

const pendingServiceCount = computed(
  () => (snapshot.value.service_history ?? []).filter((s) => s.status === "ASSESSMENT_PENDING").length,
);

// --- Modals & Form States ---
const isSubmitting = ref(false);

// 1. Shift Reading Modal
const showShiftModal = ref(false);
const shiftForm = reactive({
  shift_code: "AM" as "AM" | "PM",
  filter_inlet_bar: 2.5,
  filter_outlet_bar: 2.2,
  ro_inlet_bar: 10.2,
  ro_reject_bar: 9.7,
  product_lph: 985,
  reject_lph: 750,
  feed_conductivity_us_cm: 655,
  product_conductivity_us_cm: 13.5,
  temp_c: 25,
  chemical_pct: 60,
  hardness_mg_l: 2,
  chlorine_raw: "ND",
  cartridge_dp_raw: "",
  salt_kg_raw: "",
  leaks_detected: false,
  operator_name: "Operator A",
});

const shiftLiveCalc = computed(() => {
  const filterDp = Number((Number(shiftForm.filter_inlet_bar) - Number(shiftForm.filter_outlet_bar)).toFixed(2));
  const roDp = Number((Number(shiftForm.ro_inlet_bar) - Number(shiftForm.ro_reject_bar)).toFixed(2));
  const totalFlow = Number(shiftForm.product_lph) + Number(shiftForm.reject_lph);
  const recoveryPct = totalFlow > 0 ? Number(((Number(shiftForm.product_lph) / totalFlow) * 100).toFixed(1)) : 0;
  const feedCond = Number(shiftForm.feed_conductivity_us_cm);
  const rejectionPct =
    feedCond > 0
      ? Number(((1 - Number(shiftForm.product_conductivity_us_cm) / feedCond) * 100).toFixed(1))
      : 0;
  return { filterDp, roDp, recoveryPct, rejectionPct };
});

function openShiftModal() {
  showShiftModal.value = true;
}

async function submitShiftReading() {
  isSubmitting.value = true;
  try {
    const chlorineTrim = shiftForm.chlorine_raw.trim();
    const chlorineVal =
      !chlorineTrim || chlorineTrim.toUpperCase() === "ND" ? null : Number(chlorineTrim);
    const cartridgeDpVal = shiftForm.cartridge_dp_raw.trim()
      ? Number(shiftForm.cartridge_dp_raw.trim())
      : null;
    const saltVal = shiftForm.salt_kg_raw.trim() ? Number(shiftForm.salt_kg_raw.trim()) : null;

    await $fetch("/api/plant-health/shift-reading", {
      method: "POST",
      body: {
        asset_id: snapshot.value.asset_id,
        shift_code: shiftForm.shift_code,
        filter_inlet_bar: Number(shiftForm.filter_inlet_bar),
        filter_outlet_bar: Number(shiftForm.filter_outlet_bar),
        ro_inlet_bar: Number(shiftForm.ro_inlet_bar),
        ro_reject_bar: Number(shiftForm.ro_reject_bar),
        product_lph: Number(shiftForm.product_lph),
        reject_lph: Number(shiftForm.reject_lph),
        feed_conductivity_us_cm: Number(shiftForm.feed_conductivity_us_cm),
        product_conductivity_us_cm: Number(shiftForm.product_conductivity_us_cm),
        temp_c: Number(shiftForm.temp_c),
        chemical_pct: Number(shiftForm.chemical_pct),
        hardness_mg_l: Number(shiftForm.hardness_mg_l),
        chlorine_mg_l: chlorineVal,
        cartridge_delta_p_bar: cartridgeDpVal,
        salt_available_kg: saltVal,
        leaks_detected: shiftForm.leaks_detected,
        operator_name: shiftForm.operator_name.trim() || "Operator",
      },
    });
    showShiftModal.value = false;
    toast.add({
      title: "Shift reading recorded",
      description: `${shiftForm.shift_code} log saved · Recovery ${shiftLiveCalc.value.recoveryPct}% · Rejection ${shiftLiveCalc.value.rejectionPct}%`,
      color: "success",
    });
    await refresh();
  } catch (err: unknown) {
    toast.add({
      title: "Failed to save shift reading",
      description: err instanceof Error ? err.message : "Backend unavailable",
      color: "error",
    });
  } finally {
    isSubmitting.value = false;
  }
}

// 2. Consumable Update / Refill Modal
const showConsumableModal = ref(false);
const activeConsumable = ref<PlantConsumableCard | null>(null);
const consumableValueInput = ref("");

function openConsumableModal(card: PlantConsumableCard) {
  activeConsumable.value = card;
  consumableValueInput.value = "";
  showConsumableModal.value = true;
}

async function submitConsumableUpdate() {
  if (!activeConsumable.value) return;
  const num = Number(consumableValueInput.value);
  if (Number.isNaN(num) || num < 0) {
    toast.add({ title: "Enter a valid non-negative number", color: "warning" });
    return;
  }
  isSubmitting.value = true;
  try {
    await $fetch("/api/plant-health/consumable-update", {
      method: "POST",
      body: {
        asset_id: snapshot.value.asset_id,
        category: activeConsumable.value.category,
        numeric_value: num,
      },
    });
    showConsumableModal.value = false;
    toast.add({
      title: `${activeConsumable.value.title} updated`,
      description: "Plant health RUL & KPIs recalculated.",
      color: "success",
    });
    await refresh();
  } catch (err: unknown) {
    toast.add({
      title: "Update failed",
      description: err instanceof Error ? err.message : "Backend unavailable",
      color: "error",
    });
  } finally {
    isSubmitting.value = false;
  }
}

// 3. Complete PM Task Modal
const showPmModal = ref(false);
const activePmTask = ref<PlantPmTask | null>(null);
const pmObservationInput = ref("");

function openPmModal(task: PlantPmTask) {
  activePmTask.value = task;
  pmObservationInput.value = task.observation || "";
  showPmModal.value = true;
}

async function submitPmCompletion() {
  if (!activePmTask.value) return;
  isSubmitting.value = true;
  try {
    await $fetch("/api/plant-health/pm-complete", {
      method: "POST",
      body: {
        asset_id: snapshot.value.asset_id,
        task_code: activePmTask.value.code,
        observation: pmObservationInput.value.trim(),
      },
    });
    showPmModal.value = false;
    toast.add({
      title: `${activePmTask.value.code} completed`,
      description: activePmTask.value.activity,
      color: "success",
    });
    await refresh();
  } catch (err: unknown) {
    toast.add({
      title: "Failed to complete PM task",
      description: err instanceof Error ? err.message : "Backend unavailable",
      color: "error",
    });
  } finally {
    isSubmitting.value = false;
  }
}

// 4. Major Service History Modal (Log or Verify)
const showServiceModal = ref(false);
const serviceForm = reactive({
  service_id: "" as string,
  service_type: "CARTRIDGE_REPLACEMENT",
  status: "COMPLETED" as "COMPLETED" | "ASSESSMENT_PENDING",
  trigger_reason: "",
  before_metric: "",
  after_metric: "",
  after_metric_numeric: "",
  parts_materials: "",
  technician_name: "Technician A",
  verification_notes: "",
});

const SERVICE_TYPE_OPTIONS = [
  { label: "Cartridge replacement", value: "CARTRIDGE_REPLACEMENT" },
  { label: "Membrane CIP", value: "MEMBRANE_CIP" },
  { label: "RO membrane replacement", value: "RO_MEMBRANE_REPLACEMENT" },
  { label: "Media filter backwash", value: "MEDIA_BACKWASH" },
  { label: "Activated carbon changeout", value: "CARBON_CHANGEOUT" },
  { label: "Softener resin service", value: "RESIN_REGENERATION" },
  { label: "UV lamp replacement", value: "UV_LAMP_REPLACEMENT" },
];

function openNewServiceModal() {
  serviceForm.service_id = "";
  serviceForm.service_type = "CARTRIDGE_REPLACEMENT";
  serviceForm.status = "ASSESSMENT_PENDING";
  serviceForm.trigger_reason = "";
  serviceForm.before_metric = "";
  serviceForm.after_metric = "";
  serviceForm.after_metric_numeric = "";
  serviceForm.parts_materials = "";
  serviceForm.technician_name = "Technician A";
  serviceForm.verification_notes = "";
  showServiceModal.value = true;
}

function openVerifyServiceModal(rec: PlantMajorServiceRecord) {
  serviceForm.service_id = rec.service_id;
  serviceForm.service_type = rec.service_type;
  serviceForm.status = "COMPLETED";
  serviceForm.trigger_reason = rec.trigger_reason;
  serviceForm.before_metric = rec.before_metric;
  serviceForm.after_metric =
    rec.after_metric || (rec.service_type === "CARTRIDGE_REPLACEMENT" ? "0.20 bar" : "2% decline");
  serviceForm.after_metric_numeric = rec.service_type === "CARTRIDGE_REPLACEMENT" ? "0.2" : "2";
  serviceForm.parts_materials = rec.parts_materials;
  serviceForm.technician_name = rec.technician_name || "Technician A";
  serviceForm.verification_notes = rec.verification_notes;
  showServiceModal.value = true;
}

async function submitMajorService() {
  if (!serviceForm.trigger_reason.trim()) {
    toast.add({
      title: "Condition trigger required",
      description:
        "Never replace membranes or perform CIP on a fixed calendar without documented condition assessment.",
      color: "warning",
    });
    return;
  }
  isSubmitting.value = true;
  try {
    const numericAfter = serviceForm.after_metric_numeric.trim()
      ? Number(serviceForm.after_metric_numeric.trim())
      : null;
    await $fetch("/api/plant-health/service-record", {
      method: "POST",
      body: {
        asset_id: snapshot.value.asset_id,
        service_id: serviceForm.service_id || undefined,
        service_type: serviceForm.service_type,
        status: serviceForm.status,
        trigger_reason: serviceForm.trigger_reason.trim(),
        before_metric: serviceForm.before_metric.trim(),
        after_metric: serviceForm.after_metric.trim(),
        after_metric_numeric: numericAfter,
        parts_materials: serviceForm.parts_materials.trim(),
        technician_name: serviceForm.technician_name.trim() || "Technician",
        verification_notes: serviceForm.verification_notes.trim(),
      },
    });
    showServiceModal.value = false;
    toast.add({
      title: "Major service saved",
      description: `${formatServiceTypeLabel(serviceForm.service_type)} (${serviceForm.status === "COMPLETED" ? "Completed" : "Assessment pending"})`,
      color: "success",
    });
    await refresh();
  } catch (err: unknown) {
    toast.add({
      title: "Failed to save service record",
      description: err instanceof Error ? err.message : "Backend unavailable",
      color: "error",
    });
  } finally {
    isSubmitting.value = false;
  }
}

// --- Visual Helpers ---
function consumableTextColor(status: ConsumableStatus): string {
  if (status === "REPLACE_SOON" || status === "REORDER") return "text-rose-400";
  if (status === "MONITOR") return "text-amber-400";
  return "text-emerald-400";
}

function consumableBarColor(status: ConsumableStatus): string {
  if (status === "REPLACE_SOON" || status === "REORDER") return "bg-rose-500";
  if (status === "MONITOR") return "bg-amber-500";
  return "bg-emerald-500";
}

function pmBadgeColor(status: PmTaskStatus): "error" | "warning" | "success" | "info" | "neutral" {
  switch (status) {
    case "OVERDUE":
      return "error";
    case "REVIEW_REQUIRED":
      return "warning";
    case "SCHEDULED":
      return "success";
    case "EACH_SHIFT":
      return "info";
    default:
      return "neutral";
  }
}

const isExportingFormat = ref<"xlsx" | "pdf" | null>(null);

async function downloadRoReport(format: "xlsx" | "pdf") {
  isExportingFormat.value = format;
  try {
    const url = `/api/plant-health/report?assetId=${encodeURIComponent(snapshot.value.asset_id)}&format=${format}`;
    const res = await fetch(url);
    if (!res.ok) {
      throw new Error(`HTTP ${res.status} — ensure the FastAPI backend is running.`);
    }
    const blob = await res.blob();
    const disposition = res.headers.get("content-disposition") || "";
    const match = disposition.match(/filename="?([^"]+)"?/i);
    const filename =
      match?.[1] ||
      `RO_${Math.round(snapshot.value.rated_capacity_lph)}LPH_Preventive_Maintenance_${snapshot.value.asset_id}.${format}`;

    const blobUrl = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = blobUrl;
    a.download = filename;
    document.body.appendChild(a);
    a.click();
    a.remove();
    setTimeout(() => URL.revokeObjectURL(blobUrl), 10_000);

    toast.add({
      title: format === "xlsx" ? "Excel Report Generated" : "PDF Report Generated",
      description: `Downloaded ${filename} (PM-01..18, Shift Readings & Service History).`,
      color: "success",
    });
  } catch (err: unknown) {
    toast.add({
      title: `Could not generate ${format.toUpperCase()} report`,
      description: err instanceof Error ? err.message : "Backend unreachable",
      color: "error",
    });
  } finally {
    isExportingFormat.value = null;
  }
}

defineExpose({
  refresh,
  openShiftModal,
  downloadRoReport,
  pending,
});
</script>

<template>
  <div class="space-y-5">
    <!-- RO Sub-Navigation Tabs -->
    <div class="flex flex-wrap items-center justify-between gap-2">
      <div class="flex flex-wrap items-center gap-1.5">
        <UButton
          :variant="activeSubTab === 'health' ? 'solid' : 'outline'"
          :color="activeSubTab === 'health' ? 'primary' : 'neutral'"
          size="xs"
          icon="i-lucide-heart-pulse"
          @click="activeSubTab = 'health'"
        >
          Consumables &amp; RUL ({{ snapshot.consumables_tracked_count }})
        </UButton>
        <UButton
          :variant="activeSubTab === 'shifts' ? 'solid' : 'outline'"
          :color="activeSubTab === 'shifts' ? 'primary' : 'neutral'"
          size="xs"
          icon="i-lucide-activity"
          @click="activeSubTab = 'shifts'"
        >
          Shift Readings ({{ snapshot.shift_readings.length }})
        </UButton>
        <UButton
          :variant="activeSubTab === 'pm' ? 'solid' : 'outline'"
          :color="activeSubTab === 'pm' ? 'primary' : 'neutral'"
          size="xs"
          icon="i-lucide-clipboard-check"
          @click="activeSubTab = 'pm'"
        >
          PM-01..PM-18
          <UBadge
            v-if="snapshot.pm_overdue_count + snapshot.pm_review_required_count > 0"
            :label="String(snapshot.pm_overdue_count + snapshot.pm_review_required_count)"
            color="warning"
            variant="subtle"
            size="xs"
            class="ml-1"
          />
        </UButton>
        <UButton
          :variant="activeSubTab === 'service' ? 'solid' : 'outline'"
          :color="activeSubTab === 'service' ? 'primary' : 'neutral'"
          size="xs"
          icon="i-lucide-wrench"
          @click="activeSubTab = 'service'"
        >
          Major Service
          <UBadge
            v-if="pendingServiceCount > 0"
            :label="`${pendingServiceCount} pending`"
            color="warning"
            variant="subtle"
            size="xs"
            class="ml-1"
          />
        </UButton>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <UBadge
          :label="payload.data_source === 'live' ? 'RO Sync Live' : 'RO Preview Seed'"
          :color="payload.data_source === 'live' ? 'success' : 'info'"
          variant="subtle"
          size="xs"
        />
        <UButton
          icon="i-lucide-file-spreadsheet"
          variant="outline"
          color="neutral"
          size="xs"
          :loading="isExportingFormat === 'xlsx'"
          @click="downloadRoReport('xlsx')"
        >
          Export Excel (.xlsx)
        </UButton>
        <UButton
          icon="i-lucide-file-text"
          variant="outline"
          color="neutral"
          size="xs"
          :loading="isExportingFormat === 'pdf'"
          @click="downloadRoReport('pdf')"
        >
          Export PDF
        </UButton>
        <UButton
          icon="i-lucide-plus"
          color="primary"
          size="xs"
          @click="openShiftModal"
        >
          Log RO Shift
        </UButton>
      </div>
    </div>

    <!-- SUB-TAB 1: DARK PLANT HEALTH DASHBOARD -->
    <div
      v-if="activeSubTab === 'health'"
      class="rounded-2xl border border-zinc-800 bg-zinc-950 p-5 text-zinc-100 shadow-lg space-y-5"
    >
      <div class="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 class="text-lg font-semibold text-white">Plant health dashboard</h2>
          <p class="text-xs text-zinc-400">
            {{ snapshot.asset_id }} · {{ Math.round(snapshot.rated_capacity_lph) }} LPH ·
            {{ props.siteName || snapshot.site_name }}
          </p>
        </div>
        <span
          class="inline-flex items-center rounded-full px-3 py-1 text-xs font-semibold"
          :class="
            snapshot.is_online
              ? 'bg-emerald-950/90 text-emerald-400 border border-emerald-800/50'
              : 'bg-amber-950 text-amber-400'
          "
        >
          {{ snapshot.is_online ? "Online" : "Offline" }}
        </span>
      </div>

      <!-- 4 KPI Tiles -->
      <div class="grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-4">
        <div class="rounded-xl border border-zinc-800/90 bg-zinc-900/70 p-4">
          <div class="text-xs text-zinc-400">Plant production</div>
          <div class="mt-1.5 text-2xl font-bold text-white">
            {{ Math.round(snapshot.plant_production_lph) }} LPH
          </div>
          <div class="mt-1 text-xs text-zinc-400">
            {{ snapshot.plant_production_pct.toFixed(1) }}% of rated capacity
          </div>
        </div>

        <div class="rounded-xl border border-zinc-800/90 bg-zinc-900/70 p-4">
          <div class="text-xs text-zinc-400">Consumables tracked</div>
          <div class="mt-1.5 text-2xl font-bold text-white">
            {{ snapshot.consumables_tracked_count }}
          </div>
          <div class="mt-1 text-xs text-zinc-400">All equipment categories</div>
        </div>

        <div class="rounded-xl border border-zinc-800/90 bg-zinc-900/70 p-4">
          <div class="text-xs text-zinc-400">Urgent attention</div>
          <div
            class="mt-1.5 text-2xl font-bold"
            :class="snapshot.urgent_attention_count > 0 ? 'text-rose-400' : 'text-emerald-400'"
          >
            {{ snapshot.urgent_attention_count }}
          </div>
          <div class="mt-1 text-xs text-zinc-400">{{ snapshot.urgent_attention_summary }}</div>
        </div>

        <div class="rounded-xl border border-zinc-800/90 bg-zinc-900/70 p-4">
          <div class="text-xs text-zinc-400">Reorder required</div>
          <div
            class="mt-1.5 text-2xl font-bold"
            :class="snapshot.reorder_required_count > 0 ? 'text-amber-400' : 'text-emerald-400'"
          >
            {{ snapshot.reorder_required_count }}
          </div>
          <div class="mt-1 text-xs text-zinc-400">{{ snapshot.reorder_required_summary }}</div>
        </div>
      </div>

      <!-- Filter Pills -->
      <div class="flex flex-wrap items-center gap-2">
        <button
          v-for="pill in [
            { key: 'all', label: 'All assets' },
            { key: 'attention', label: 'Attention' },
            { key: 'healthy', label: 'Healthy' },
          ]"
          :key="pill.key"
          type="button"
          class="rounded-full px-3.5 py-1.5 text-xs font-medium transition"
          :class="
            consumableFilter === pill.key
              ? 'bg-zinc-800 text-white border border-zinc-700'
              : 'text-zinc-400 hover:text-zinc-200 border border-transparent'
          "
          @click="consumableFilter = pill.key as 'all' | 'attention' | 'healthy'"
        >
          {{ pill.label }}
        </button>
      </div>

      <!-- 8 Consumable Progress Cards -->
      <div class="grid grid-cols-1 gap-3 md:grid-cols-2">
        <button
          v-for="card in filteredConsumables"
          :key="card.category"
          type="button"
          class="group rounded-xl border border-zinc-800 bg-zinc-900/60 p-4 text-left transition hover:border-zinc-600 hover:bg-zinc-900"
          @click="openConsumableModal(card)"
        >
          <div class="flex items-start justify-between gap-2">
            <div>
              <div class="text-sm font-semibold text-white group-hover:text-cyan-300 transition">
                {{ card.title }}
              </div>
              <div class="text-xs text-zinc-400">{{ card.subtitle }}</div>
            </div>
            <span class="text-xs font-semibold" :class="consumableTextColor(card.status)">
              {{ formatConsumableStatusLabel(card.status) }}
            </span>
          </div>

          <div class="mt-3 flex items-baseline justify-between">
            <span class="text-base font-bold" :class="consumableTextColor(card.status)">
              {{ card.health_pct }}%
            </span>
            <span class="text-xs text-zinc-400">{{ card.remaining_label }}</span>
          </div>

          <div class="mt-2 h-1.5 w-full overflow-hidden rounded-full bg-zinc-800">
            <div
              class="h-full rounded-full transition-all"
              :class="consumableBarColor(card.status)"
              :style="{ width: `${Math.max(3, Math.min(100, card.health_pct))}%` }"
            />
          </div>

          <div class="mt-2.5 flex items-center justify-between text-xs text-zinc-400">
            <span>{{ card.current_reading_label }}</span>
            <span class="text-[11px] text-cyan-400 opacity-0 group-hover:opacity-100 transition">
              Update / Refill →
            </span>
          </div>
        </button>
      </div>

      <p v-if="snapshot.is_simulated_baseline" class="text-[11px] text-zinc-500">
        Simulated readings and estimated life scores — log a shift reading or update a consumable to switch to live telemetry.
      </p>
    </div>

    <!-- SUB-TAB 2: SHIFT READINGS LOG -->
    <UCard v-else-if="activeSubTab === 'shifts'">
      <template #header>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 class="text-base font-semibold text-highlighted">
              {{ Math.round(snapshot.rated_capacity_lph) }} LPH RO | Shift readings
            </h2>
            <p class="text-xs text-muted">
              Auto-calculated Filter ΔP (inlet − outlet), Recovery % (Product / (Product + Reject)), and Salt Rejection % (1 − Product/Feed).
            </p>
          </div>
          <UButton icon="i-lucide-plus" size="sm" color="primary" @click="openShiftModal">
            Record Shift Reading
          </UButton>
        </div>
      </template>

      <div class="overflow-x-auto">
        <table class="min-w-full text-left text-xs">
          <thead class="border-b border-default text-muted">
            <tr>
              <th class="py-2 pr-3">Date / Shift</th>
              <th class="py-2 pr-3">Filter In/Out</th>
              <th class="py-2 pr-3">Filter ΔP</th>
              <th class="py-2 pr-3">RO In/Rej</th>
              <th class="py-2 pr-3">Prod / Rej L/h</th>
              <th class="py-2 pr-3">Recovery %</th>
              <th class="py-2 pr-3">Feed / Prod µS</th>
              <th class="py-2 pr-3">Rejection %</th>
              <th class="py-2 pr-3">Chem %</th>
              <th class="py-2 pr-3">Hardness</th>
              <th class="py-2 pr-3">Chlorine</th>
              <th class="py-2 pr-3">Operator</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-default">
            <tr v-for="row in snapshot.shift_readings" :key="row.reading_id" class="hover:bg-elevated/40">
              <td class="py-2.5 pr-3 font-mono font-medium text-highlighted whitespace-nowrap">
                {{ row.date_iso }}
                <UBadge :label="row.shift_code" color="neutral" variant="subtle" size="xs" class="ml-1" />
              </td>
              <td class="py-2.5 pr-3 font-mono">{{ row.filter_inlet_bar }} / {{ row.filter_outlet_bar }}</td>
              <td
                class="py-2.5 pr-3 font-mono font-semibold"
                :class="row.filter_delta_p_bar >= 0.8 ? 'text-red-500' : 'text-highlighted'"
              >
                {{ row.filter_delta_p_bar.toFixed(2) }} bar
              </td>
              <td class="py-2.5 pr-3 font-mono">{{ row.ro_inlet_bar }} / {{ row.ro_reject_bar }}</td>
              <td class="py-2.5 pr-3 font-mono">{{ Math.round(row.product_lph) }} / {{ Math.round(row.reject_lph) }}</td>
              <td class="py-2.5 pr-3 font-mono font-semibold text-primary">{{ row.recovery_pct.toFixed(1) }}%</td>
              <td class="py-2.5 pr-3 font-mono">
                {{ Math.round(row.feed_conductivity_us_cm) }} / {{ row.product_conductivity_us_cm }}
              </td>
              <td
                class="py-2.5 pr-3 font-mono font-semibold"
                :class="row.rejection_pct < 95 ? 'text-red-500' : 'text-emerald-600 dark:text-emerald-400'"
              >
                {{ row.rejection_pct.toFixed(1) }}%
              </td>
              <td class="py-2.5 pr-3 font-mono">{{ Math.round(row.chemical_pct) }}%</td>
              <td class="py-2.5 pr-3 font-mono">{{ row.hardness_mg_l }}</td>
              <td
                class="py-2.5 pr-3 font-mono"
                :class="row.chlorine_mg_l && row.chlorine_mg_l > 0.05 ? 'text-red-500 font-bold' : ''"
              >
                {{ row.chlorine_mg_l == null ? "ND" : `${row.chlorine_mg_l} mg/L` }}
              </td>
              <td class="py-2.5 pr-3 text-muted">{{ row.operator_name }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </UCard>

    <!-- SUB-TAB 3: PM-01..PM-18 SCHEDULE -->
    <UCard v-else-if="activeSubTab === 'pm'">
      <template #header>
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 class="text-base font-semibold text-highlighted">
              {{ Math.round(snapshot.rated_capacity_lph) }} LPH RO | Preventive maintenance (PM-01..PM-18)
            </h2>
            <p class="text-xs text-muted">
              Review date: {{ snapshot.review_date_iso }} · Condition-based work (PM-10, PM-16, PM-17, PM-18) is never overdue solely by calendar date.
            </p>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <UBadge
              :label="`Overdue: ${snapshot.pm_overdue_count}`"
              :color="snapshot.pm_overdue_count > 0 ? 'error' : 'success'"
              variant="subtle"
            />
            <UBadge
              :label="`Review required: ${snapshot.pm_review_required_count}`"
              :color="snapshot.pm_review_required_count > 0 ? 'warning' : 'success'"
              variant="subtle"
            />
            <div class="flex items-center gap-1 ml-2">
              <UButton
                v-for="r in [
                  { key: 'all', label: 'All' },
                  { key: 'OPERATOR', label: 'Operator' },
                  { key: 'TECHNICIAN', label: 'Technician' },
                ]"
                :key="r.key"
                size="xs"
                :variant="pmRoleFilter === r.key ? 'solid' : 'outline'"
                :color="pmRoleFilter === r.key ? 'primary' : 'neutral'"
                @click="pmRoleFilter = r.key as 'all' | 'OPERATOR' | 'TECHNICIAN'"
              >
                {{ r.label }}
              </UButton>
            </div>
          </div>
        </div>
      </template>

      <div class="overflow-x-auto">
        <table class="min-w-full text-left text-xs">
          <thead class="border-b border-default text-muted">
            <tr>
              <th class="py-2 pr-3">ID</th>
              <th class="py-2 pr-3">Maintenance activity</th>
              <th class="py-2 pr-3">Frequency</th>
              <th class="py-2 pr-3">Responsible</th>
              <th class="py-2 pr-3">Last completed</th>
              <th class="py-2 pr-3">Next due</th>
              <th class="py-2 pr-3">Observation</th>
              <th class="py-2 pr-3">Status</th>
              <th class="py-2 text-right">Action</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-default">
            <tr v-for="task in filteredPmTasks" :key="task.task_key" class="hover:bg-elevated/40">
              <td class="py-2.5 pr-3 font-mono font-bold text-primary">{{ task.code }}</td>
              <td class="py-2.5 pr-3">
                <div class="font-medium text-highlighted">{{ task.activity }}</div>
                <div class="text-[11px] text-muted">{{ task.action_basis }}</div>
              </td>
              <td class="py-2.5 pr-3 whitespace-nowrap">{{ formatPmFrequencyLabel(task.frequency) }}</td>
              <td class="py-2.5 pr-3">
                <UBadge
                  :label="task.responsible === 'TECHNICIAN' ? 'Technician' : 'Operator'"
                  :color="task.responsible === 'TECHNICIAN' ? 'primary' : 'neutral'"
                  variant="subtle"
                  size="xs"
                />
              </td>
              <td class="py-2.5 pr-3 font-mono whitespace-nowrap">{{ task.last_completed_date_iso || "—" }}</td>
              <td class="py-2.5 pr-3 font-mono whitespace-nowrap">{{ task.next_due_date_iso || "Condition / Shift" }}</td>
              <td class="py-2.5 pr-3 text-muted max-w-xs">{{ task.observation }}</td>
              <td class="py-2.5 pr-3 whitespace-nowrap">
                <UBadge
                  :label="formatPmStatusLabel(task.status)"
                  :color="pmBadgeColor(task.status)"
                  variant="soft"
                  size="xs"
                />
              </td>
              <td class="py-2.5 text-right whitespace-nowrap">
                <UButton size="xs" variant="soft" color="primary" @click="openPmModal(task)">
                  Complete
                </UButton>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </UCard>

    <!-- SUB-TAB 4: MAJOR SERVICE HISTORY -->
    <UCard v-else>
      <template #header>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 class="text-base font-semibold text-highlighted">
              {{ Math.round(snapshot.rated_capacity_lph) }} LPH RO | Major service history
            </h2>
            <p class="text-xs text-muted">
              Do not replace membranes or perform CIP on a fixed calendar without condition assessment.
            </p>
          </div>
          <UButton icon="i-lucide-plus" size="sm" color="primary" @click="openNewServiceModal">
            Log Service / Assessment
          </UButton>
        </div>
      </template>

      <div class="overflow-x-auto">
        <table class="min-w-full text-left text-xs">
          <thead class="border-b border-default text-muted">
            <tr>
              <th class="py-2 pr-3">Date</th>
              <th class="py-2 pr-3">Service</th>
              <th class="py-2 pr-3">Status</th>
              <th class="py-2 pr-3">Trigger / reason</th>
              <th class="py-2 pr-3">Before → After</th>
              <th class="py-2 pr-3">Parts / materials</th>
              <th class="py-2 pr-3">Technician</th>
              <th class="py-2 pr-3">Verification notes</th>
              <th class="py-2 text-right">Action</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-default">
            <tr v-for="rec in snapshot.service_history" :key="rec.service_id" class="hover:bg-elevated/40">
              <td class="py-2.5 pr-3 font-mono whitespace-nowrap">{{ rec.date_iso }}</td>
              <td class="py-2.5 pr-3 font-semibold text-highlighted">
                {{ formatServiceTypeLabel(rec.service_type) }}
              </td>
              <td class="py-2.5 pr-3 whitespace-nowrap">
                <UBadge
                  :label="rec.status === 'COMPLETED' ? 'Completed' : 'Assessment pending'"
                  :color="rec.status === 'COMPLETED' ? 'success' : 'warning'"
                  variant="soft"
                  size="xs"
                />
              </td>
              <td class="py-2.5 pr-3">{{ rec.trigger_reason }}</td>
              <td class="py-2.5 pr-3 font-mono whitespace-nowrap">
                {{ rec.before_metric || "—" }} → {{ rec.after_metric || "Pending" }}
              </td>
              <td class="py-2.5 pr-3 text-muted">{{ rec.parts_materials || "—" }}</td>
              <td class="py-2.5 pr-3">{{ rec.technician_name }}</td>
              <td class="py-2.5 pr-3 text-muted">{{ rec.verification_notes || "—" }}</td>
              <td class="py-2.5 text-right whitespace-nowrap">
                <UButton
                  v-if="rec.status === 'ASSESSMENT_PENDING'"
                  size="xs"
                  color="warning"
                  variant="soft"
                  @click="openVerifyServiceModal(rec)"
                >
                  Verify &amp; Complete
                </UButton>
                <span v-else class="text-[11px] text-muted">Verified</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </UCard>

    <!-- MODAL 1: RECORD SHIFT READING -->
    <UModal v-model:open="showShiftModal">
      <template #content>
        <UCard>
          <template #header>
            <div class="flex items-center justify-between">
              <h3 class="text-base font-semibold">Record AM / PM Shift Reading</h3>
              <UBadge :label="snapshot.asset_id" color="primary" variant="subtle" size="xs" />
            </div>
          </template>

          <div class="space-y-4 text-sm">
            <div class="grid grid-cols-4 gap-2 rounded-lg bg-elevated p-3 text-center text-xs">
              <div>
                <div class="text-muted">Filter ΔP</div>
                <div class="font-mono font-bold text-highlighted">{{ shiftLiveCalc.filterDp.toFixed(2) }} bar</div>
              </div>
              <div>
                <div class="text-muted">RO ΔP</div>
                <div class="font-mono font-bold text-highlighted">{{ shiftLiveCalc.roDp.toFixed(2) }} bar</div>
              </div>
              <div>
                <div class="text-muted">Recovery</div>
                <div class="font-mono font-bold text-primary">{{ shiftLiveCalc.recoveryPct.toFixed(1) }}%</div>
              </div>
              <div>
                <div class="text-muted">Rejection</div>
                <div class="font-mono font-bold text-emerald-500">{{ shiftLiveCalc.rejectionPct.toFixed(1) }}%</div>
              </div>
            </div>

            <div class="grid grid-cols-2 gap-3">
              <UFormField label="Shift">
                <USelect v-model="shiftForm.shift_code" :items="['AM', 'PM']" class="w-full" />
              </UFormField>
              <UFormField label="Operator">
                <UInput v-model="shiftForm.operator_name" class="w-full" />
              </UFormField>
              <UFormField label="Filter inlet (bar)">
                <UInput v-model.number="shiftForm.filter_inlet_bar" type="number" step="0.05" class="w-full" />
              </UFormField>
              <UFormField label="Filter outlet (bar)">
                <UInput v-model.number="shiftForm.filter_outlet_bar" type="number" step="0.05" class="w-full" />
              </UFormField>
              <UFormField label="RO inlet (bar)">
                <UInput v-model.number="shiftForm.ro_inlet_bar" type="number" step="0.1" class="w-full" />
              </UFormField>
              <UFormField label="RO reject (bar)">
                <UInput v-model.number="shiftForm.ro_reject_bar" type="number" step="0.1" class="w-full" />
              </UFormField>
              <UFormField label="Product flow (L/h)">
                <UInput v-model.number="shiftForm.product_lph" type="number" class="w-full" />
              </UFormField>
              <UFormField label="Reject flow (L/h)">
                <UInput v-model.number="shiftForm.reject_lph" type="number" class="w-full" />
              </UFormField>
              <UFormField label="Feed conductivity (µS/cm)">
                <UInput v-model.number="shiftForm.feed_conductivity_us_cm" type="number" class="w-full" />
              </UFormField>
              <UFormField label="Product conductivity (µS/cm)">
                <UInput v-model.number="shiftForm.product_conductivity_us_cm" type="number" step="0.1" class="w-full" />
              </UFormField>
              <UFormField label="Water Temp (°C)">
                <UInput v-model.number="shiftForm.temp_c" type="number" step="0.5" class="w-full" />
              </UFormField>
              <UFormField label="Antiscalant tank (%)">
                <UInput v-model.number="shiftForm.chemical_pct" type="number" class="w-full" />
              </UFormField>
              <UFormField label="Hardness (mg/L CaCO3)">
                <UInput v-model.number="shiftForm.hardness_mg_l" type="number" step="0.5" class="w-full" />
              </UFormField>
              <UFormField label="Residual Chlorine (ND or mg/L)">
                <UInput v-model="shiftForm.chlorine_raw" placeholder="ND" class="w-full" />
              </UFormField>
            </div>

            <div class="flex items-center justify-between rounded-lg border border-default p-2.5">
              <span class="text-xs font-medium">Visible water leaks detected?</span>
              <USwitch v-model="shiftForm.leaks_detected" />
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" color="neutral" @click="showShiftModal = false">Cancel</UButton>
              <UButton color="primary" :loading="isSubmitting" @click="submitShiftReading">
                Save Shift Log
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 2: UPDATE CONSUMABLE READING / REFILL -->
    <UModal v-model:open="showConsumableModal">
      <template #content>
        <UCard v-if="activeConsumable">
          <template #header>
            <h3 class="text-base font-semibold">Update {{ activeConsumable.title }}</h3>
          </template>
          <div class="space-y-3 text-sm">
            <p class="text-xs text-muted">{{ activeConsumable.current_reading_label }}</p>
            <UFormField
              :label="`${consumableUnitPrompt(activeConsumable.category).label} (${consumableUnitPrompt(activeConsumable.category).unit})`"
              :hint="consumableUnitPrompt(activeConsumable.category).hint"
            >
              <UInput
                v-model="consumableValueInput"
                type="number"
                step="0.05"
                :placeholder="consumableUnitPrompt(activeConsumable.category).hint"
                class="w-full"
              />
            </UFormField>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" color="neutral" @click="showConsumableModal = false">Cancel</UButton>
              <UButton color="primary" :loading="isSubmitting" @click="submitConsumableUpdate">
                Save &amp; Recalculate RUL
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 3: COMPLETE PM TASK -->
    <UModal v-model:open="showPmModal">
      <template #content>
        <UCard v-if="activePmTask">
          <template #header>
            <h3 class="text-base font-semibold">
              Complete {{ activePmTask.code }} — {{ activePmTask.activity }}
            </h3>
          </template>
          <div class="space-y-3 text-sm">
            <p class="text-xs text-muted">Acceptance basis: {{ activePmTask.action_basis }}</p>
            <UFormField label="Observation / reading">
              <UInput v-model="pmObservationInput" class="w-full" />
            </UFormField>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" color="neutral" @click="showPmModal = false">Cancel</UButton>
              <UButton color="primary" :loading="isSubmitting" @click="submitPmCompletion">
                Mark Completed
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 4: LOG OR VERIFY MAJOR SERVICE -->
    <UModal v-model:open="showServiceModal">
      <template #content>
        <UCard>
          <template #header>
            <h3 class="text-base font-semibold">
              {{ serviceForm.service_id ? "Verify & Complete Major Service" : "Log Condition-Based Service" }}
            </h3>
          </template>
          <div class="space-y-3 text-sm">
            <div class="grid grid-cols-2 gap-3">
              <UFormField label="Service Type">
                <USelect
                  v-model="serviceForm.service_type"
                  :items="SERVICE_TYPE_OPTIONS"
                  value-key="value"
                  label-key="label"
                  class="w-full"
                />
              </UFormField>
              <UFormField label="Status">
                <USelect
                  v-model="serviceForm.status"
                  :items="[
                    { label: 'Assessment pending', value: 'ASSESSMENT_PENDING' },
                    { label: 'Completed', value: 'COMPLETED' },
                  ]"
                  value-key="value"
                  label-key="label"
                  class="w-full"
                />
              </UFormField>
            </div>

            <UFormField label="Condition trigger / reason (required)">
              <UInput
                v-model="serviceForm.trigger_reason"
                placeholder="e.g. Differential trending upward (0.85 bar) or Normalized flow decline 11%"
                class="w-full"
              />
            </UFormField>

            <div class="grid grid-cols-2 gap-3">
              <UFormField label="Before metric">
                <UInput v-model="serviceForm.before_metric" placeholder="e.g. 0.85 bar" class="w-full" />
              </UFormField>
              <UFormField label="After metric">
                <UInput v-model="serviceForm.after_metric" placeholder="e.g. 0.20 bar" class="w-full" />
              </UFormField>
              <UFormField label="After numeric reset value (optional)">
                <UInput v-model="serviceForm.after_metric_numeric" type="number" step="0.05" placeholder="e.g. 0.20" class="w-full" />
              </UFormField>
              <UFormField label="Technician">
                <UInput v-model="serviceForm.technician_name" class="w-full" />
              </UFormField>
            </div>

            <UFormField label="Parts / materials used">
              <UInput v-model="serviceForm.parts_materials" placeholder="e.g. 5 cartridges / Approved CIP chemicals" class="w-full" />
            </UFormField>
            <UFormField label="Verification notes">
              <UInput v-model="serviceForm.verification_notes" placeholder="Confirm post-service baseline recovery" class="w-full" />
            </UFormField>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" color="neutral" @click="showServiceModal = false">Cancel</UButton>
              <UButton color="primary" :loading="isSubmitting" @click="submitMajorService">
                Save Service Record
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>
  </div>
</template>
