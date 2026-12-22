<script setup lang="ts">
import {
  getAssetBuildColumns,
  getAssetTemplateColumns,
  getBomComponentColumns,
} from "~/config/productTableColumns";
import type { SortBy, SortDir } from "~/types/Table";
import { SYSTEM_TYPE_OPTIONS } from "~/utils/assetBuilderValuation";
import {
  formatCatalogKes,
  type AssetCatalogTab,
  type AssetSystemCatalogRow,
  type AssetSystemsCatalogResponse,
  type AssetTemplateCatalogRow,
  type BomComponentCatalogRow,
} from "~/utils/assetSystemsCatalog";

definePageMeta({
  title: "Asset Systems",
});

const UBadge = resolveComponent("UBadge");
const UButton = resolveComponent("UButton");

const activeTab = ref<AssetCatalogTab>("builds");
const currentPage = ref(1);
const pageSize = ref(10);
const searchQuery = ref("");
const systemTypeFilter = ref("ALL");
const statusFilter = ref("ALL");
const categoryFilter = ref("ALL");
const sortBy = ref<SortBy>();
const sortDir = ref<SortDir>("asc");

const systemTypeItems = [
  { label: "All System Types", value: "ALL" },
  ...SYSTEM_TYPE_OPTIONS.map((opt) => ({ label: opt.label, value: opt.value })),
];

const buildStatusItems = [
  { label: "All Statuses", value: "ALL" },
  { label: "Commissioned", value: "Commissioned" },
  { label: "Draft", value: "Draft" },
  { label: "Archived", value: "Archived" },
];

const componentCategoryItems = [
  { label: "All Classifications", value: "ALL" },
  { label: "Filter Consumable", value: "Filter Consumable" },
  { label: "Plant Hardware", value: "Plant Hardware" },
];

const headTypeItems = [
  { label: "All Head Types", value: "ALL" },
  { label: "Automatic Head", value: "AUTOMATIC" },
  { label: "Manual Head", value: "MANUAL" },
  { label: "Non-Filter (N/A)", value: "N/A" },
];

function openChannel(channelHandle: string) {
  navigateTo({
    path: "/operations",
    query: { channel: channelHandle },
  });
}

function openBuildInBuilder(row: AssetSystemCatalogRow) {
  navigateTo({
    path: "/asset-builder",
    query: {
      assetId: row.asset_id,
      buildId: row.build_id,
    },
  });
}

function cloneTemplateInBuilder(row: AssetTemplateCatalogRow) {
  navigateTo({
    path: "/asset-builder",
    query: {
      template: row.template_id,
    },
  });
}

function addComponentInBuilder(row: BomComponentCatalogRow) {
  navigateTo({
    path: "/asset-builder",
    query: {
      addItem: row.erpnext_item_code,
    },
  });
}

function openBuildAnalytics(row: AssetSystemCatalogRow) {
  navigateTo({
    path: "/analytics",
    query: {
      assetId: row.asset_id,
    },
  });
}

const showQrStickerModal = ref(false);
const qrStickerTarget = reactive({
  asset_id: "",
  qr_token_id: "",
  site_name: "",
  geofence_radius_m: 200,
  site_lat: null as number | null,
  site_lng: null as number | null,
  is_active: true,
});

function openQrSticker(row: AssetSystemCatalogRow) {
  if (!row.qr_token_id) return;
  Object.assign(qrStickerTarget, {
    asset_id: row.asset_id,
    qr_token_id: row.qr_token_id,
    site_name: row.site_name || row.asset_name,
    geofence_radius_m: row.geofence_radius_m || 200,
    site_lat: typeof row.site_lat === "number" ? row.site_lat : null,
    site_lng: typeof row.site_lng === "number" ? row.site_lng : null,
    is_active: row.qr_is_active,
  });
  showQrStickerModal.value = true;
}

async function handleQrGeofenceUpdated(payload: {
  asset_id: string;
  site_lat: number;
  site_lng: number;
  geofence_radius_m: number;
}) {
  qrStickerTarget.site_lat = payload.site_lat;
  qrStickerTarget.site_lng = payload.site_lng;
  qrStickerTarget.geofence_radius_m = payload.geofence_radius_m;
  await refresh();
}

const buildColumns = getAssetBuildColumns({
  sortBy,
  sortDir,
  components: [UButton, UBadge],
  onOpenChannel: openChannel,
  onOpenBuilder: openBuildInBuilder,
  onOpenAnalytics: openBuildAnalytics,
  onOpenQrSticker: openQrSticker,
});

const templateColumns = getAssetTemplateColumns({
  sortBy,
  sortDir,
  components: [UButton, UBadge],
  onCloneTemplate: cloneTemplateInBuilder,
});

const componentColumns = getBomComponentColumns({
  sortBy,
  sortDir,
  components: [UButton, UBadge],
  onAddToBuilder: addComponentInBuilder,
});

const activeColumns = computed(() => {
  if (activeTab.value === "templates") return templateColumns;
  if (activeTab.value === "components") return componentColumns;
  return buildColumns;
});

const searchPlaceholder = computed(() => {
  if (activeTab.value === "templates") {
    return "Search templates, system types, specs...";
  }
  if (activeTab.value === "components") {
    return "Search ERPNext item code, membrane, vessel, pump...";
  }
  return "Search asset ID, plant name, client, site, BOM ref...";
});

watch([searchQuery, systemTypeFilter, statusFilter, categoryFilter], () => {
  currentPage.value = 1;
});

function switchTab(tab: AssetCatalogTab) {
  if (activeTab.value === tab) return;
  activeTab.value = tab;
  currentPage.value = 1;
  sortBy.value = undefined;
  sortDir.value = "asc";
  statusFilter.value = "ALL";
  categoryFilter.value = "ALL";
}

function resetFilters() {
  searchQuery.value = "";
  systemTypeFilter.value = "ALL";
  statusFilter.value = "ALL";
  categoryFilter.value = "ALL";
  currentPage.value = 1;
}

const { data, pending, refresh } = await useFetch<AssetSystemsCatalogResponse>("/api/products", {
  key: "asset-systems-catalog",
  params: computed(() => ({
    tab: activeTab.value,
    page: currentPage.value,
    pageSize: pageSize.value,
    search: searchQuery.value,
    systemType: systemTypeFilter.value,
    status: statusFilter.value,
    category: categoryFilter.value,
    sortBy: sortBy.value,
    sortDir: sortDir.value,
  })),
});

const tableRows = computed<any[]>(() => data.value?.data ?? []);
const totalItems = computed(() => data.value?.totalItems ?? 0);
const dataSource = computed(() => data.value?.data_source ?? "seed_fallback");
const summary = computed(
  () =>
    data.value?.summary ?? {
      totalBuilds: 0,
      commissionedCount: 0,
      draftCount: 0,
      totalPortfolioKes: 0,
      totalTemplates: 0,
      totalComponents: 0,
      trackedFiltersCount: 0,
    },
);

function handleRowSelect(selected: any) {
  const row = selected?.original ?? selected;
  if (!row) return;
  if (activeTab.value === "builds" && row.asset_id) {
    openBuildInBuilder(row as AssetSystemCatalogRow);
  } else if (activeTab.value === "templates" && row.template_id) {
    cloneTemplateInBuilder(row as AssetTemplateCatalogRow);
  } else if (activeTab.value === "components" && row.erpnext_item_code) {
    addComponentInBuilder(row as BomComponentCatalogRow);
  }
}
</script>

<template>
  <div class="min-h-screen bg-default pb-10">
    <!-- Header -->
    <div
      class="flex flex-col lg:flex-row lg:justify-between lg:items-center gap-4 px-4 md:px-8 pt-6 pb-4"
    >
      <div>
        <div class="flex items-center gap-2.5 flex-wrap">
          <h1 class="text-xl font-semibold text-highlighted">Asset Systems &amp; BOM Catalog</h1>
          <UBadge
            :label="dataSource === 'live' ? 'Live Backend (KES)' : 'KES Catalog Preview'"
            :color="dataSource === 'live' ? 'success' : 'info'"
            variant="subtle"
            size="sm"
          />
        </div>
        <p class="text-xs text-toned mt-0.5">
          Value-Based Asset System builds, reusable commissioning templates, and ERPNext BOM components in KES
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <UButton
          variant="outline"
          color="neutral"
          :loading="pending"
          @click="refresh()"
        >
          <UIcon name="i-lucide-refresh-cw" />
          Refresh
        </UButton>
        <NuxtLink to="/asset-builder">
          <UButton color="primary" variant="solid">
            <UIcon name="i-lucide-plus" />
            New Asset System
          </UButton>
        </NuxtLink>
      </div>
    </div>

    <!-- Summary KPI Strip -->
    <div class="grid grid-cols-1 sm:grid-cols-2 xl:grid-cols-4 gap-3 px-4 md:px-8 pb-5">
      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Assembled Asset Systems</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">{{ summary.totalBuilds }}</span>
          <UBadge
            :label="`${summary.draftCount} Draft`"
            color="warning"
            variant="soft"
            size="xs"
          />
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Commissioned Plants</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">{{ summary.commissionedCount }}</span>
          <UBadge
            label="Active #asset-* Channels"
            color="success"
            variant="soft"
            size="xs"
          />
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Assembled Portfolio Value</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">
            {{ formatCatalogKes(summary.totalPortfolioKes) }}
          </span>
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">ERPNext BOM &amp; Templates</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">{{ summary.totalComponents }}</span>
          <span class="text-xs text-muted">
            {{ summary.trackedFiltersCount }} filters · {{ summary.totalTemplates }} templates
          </span>
        </div>
      </UCard>
    </div>

    <!-- Tabs & Filters Toolbar -->
    <div class="px-4 md:px-8 pb-4 space-y-3">
      <div class="flex flex-wrap items-center justify-between gap-3 border-b border-default pb-3">
        <div class="flex flex-wrap items-center gap-2">
          <UButton
            :variant="activeTab === 'builds' ? 'solid' : 'ghost'"
            :color="activeTab === 'builds' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('builds')"
          >
            <UIcon name="i-lucide-layers" />
            Asset System Builds
            <UBadge
              :label="String(summary.totalBuilds)"
              :color="activeTab === 'builds' ? 'neutral' : 'neutral'"
              variant="subtle"
              size="xs"
              class="ml-1"
            />
          </UButton>

          <UButton
            :variant="activeTab === 'templates' ? 'solid' : 'ghost'"
            :color="activeTab === 'templates' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('templates')"
          >
            <UIcon name="i-lucide-layout-template" />
            System Templates
            <UBadge
              :label="String(summary.totalTemplates)"
              color="neutral"
              variant="subtle"
              size="xs"
              class="ml-1"
            />
          </UButton>

          <UButton
            :variant="activeTab === 'components' ? 'solid' : 'ghost'"
            :color="activeTab === 'components' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('components')"
          >
            <UIcon name="i-lucide-package" />
            BOM Components &amp; Consumables
            <UBadge
              :label="String(summary.totalComponents)"
              color="neutral"
              variant="subtle"
              size="xs"
              class="ml-1"
            />
          </UButton>
        </div>

        <div class="flex flex-wrap items-center gap-2 w-full lg:w-auto">
          <UInput
            v-model="searchQuery"
            class="w-full sm:w-72"
            size="md"
            icon="i-lucide-search"
            :placeholder="searchPlaceholder"
            :ui="{ leadingIcon: 'size-4' }"
          />

          <USelect
            v-if="activeTab === 'builds' || activeTab === 'templates'"
            v-model="systemTypeFilter"
            :items="systemTypeItems"
            value-key="value"
            label-key="label"
            class="w-full sm:w-44"
          />

          <USelect
            v-if="activeTab === 'builds'"
            v-model="statusFilter"
            :items="buildStatusItems"
            value-key="value"
            label-key="label"
            class="w-full sm:w-40"
          />

          <USelect
            v-if="activeTab === 'components'"
            v-model="categoryFilter"
            :items="componentCategoryItems"
            value-key="value"
            label-key="label"
            class="w-full sm:w-44"
          />

          <USelect
            v-if="activeTab === 'components'"
            v-model="statusFilter"
            :items="headTypeItems"
            value-key="value"
            label-key="label"
            class="w-full sm:w-40"
          />
        </div>
      </div>
    </div>

    <!-- Data Table -->
    <div class="px-4 md:px-8">
      <UCard :ui="{ body: 'p-0' }">
        <div v-if="tableRows.length === 0 && !pending" class="p-10 text-center space-y-3">
          <p class="text-sm font-medium text-default">
            No matching records found for the current filters.
          </p>
          <p class="text-xs text-muted">
            Adjust your search or create a new Value-Based Asset System in the builder.
          </p>
          <div class="flex items-center justify-center gap-2 pt-1">
            <UButton variant="outline" size="sm" @click="resetFilters">
              Reset Filters
            </UButton>
            <UButton to="/asset-builder" color="primary" size="sm">
              + New Asset System
            </UButton>
          </div>
        </div>

        <UTable
          v-else
          class="cursor-pointer"
          :data="tableRows"
          :columns="activeColumns"
          :loading="pending"
          @select="handleRowSelect"
        />
      </UCard>

      <div class="flex flex-col sm:flex-row items-center justify-between gap-2 pt-4">
        <p class="text-xs text-muted">
          Showing {{ tableRows.length }} of {{ totalItems }}
          {{
            activeTab === "builds"
              ? "asset systems"
              : activeTab === "templates"
                ? "system templates"
                : "BOM components"
          }}
        </p>
        <UPagination
          :page="currentPage"
          :items-per-page="pageSize"
          :total="totalItems"
          @update:page="(page: number) => (currentPage = page)"
        />
      </div>
    </div>

    <QrStickerModal
      v-model:open="showQrStickerModal"
      :asset-id="qrStickerTarget.asset_id"
      :qr-token-id="qrStickerTarget.qr_token_id"
      :site-name="qrStickerTarget.site_name"
      :geofence-radius-m="qrStickerTarget.geofence_radius_m"
      :site-lat="qrStickerTarget.site_lat"
      :site-lng="qrStickerTarget.site_lng"
      :is-active="qrStickerTarget.is_active"
      @geofence-updated="handleQrGeofenceUpdated"
    />
  </div>
</template>
