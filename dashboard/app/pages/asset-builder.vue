<script setup lang="ts">
import {
  DEFAULT_ASSET_BUILD_TEMPLATES,
  DEFAULT_ERPNEXT_BOM_CATALOG,
  KENYA_SITE_PRESETS,
  SYSTEM_TYPE_OPTIONS,
  TECHNOLOGY_TYPE_OPTIONS,
  computeLiveAssetValuation,
  formatAutoBackwashSchedule,
  formatKes,
  round2,
  type AssemblyCostLine,
  type AssetAllowedContact,
  type AssetBuildComponentItem,
  type AssetBuildTemplate,
  type AssetOperatorChecklistItem,
  type AssetSystemType,
  type AssetTechnicalDataSheet,
  type ErpNextCatalogItem,
  type OperatorChecklistType,
} from "~/utils/assetBuilderValuation";
import { resolveDashboardPhotoUrl } from "~/utils/photoUrls";
import { renderQrCodeSvg } from "~/utils/qrCodeSvg";

definePageMeta({
  title: "Asset System Builder",
});

// 1. Header, Client/Site & Geofence State
const header = reactive({
  asset_id: "RO-LIMURU-02",
  asset_name: "Commercial RO Bottling Plant 1000 LPH (Line 2)",
  system_type: "RO_Plant" as AssetSystemType,
  client_name: "Highlands Dairy Ltd",
  erpnext_customer_id: "CUST-HIGHLANDS-DAIRY",
  site_name: "Limuru Bottling Plant",
  site_location: "Limuru Industrial Park, Gate B",
  site_lat: -1.1136,
  site_lng: 36.6421,
  geofence_radius_m: 200,
  baseline_meter_reading_m3: 0.0,
  baseline_meter_photo_uri: "",
  site_image_url: "",
  currency: "KES",
});

const allowedContacts = ref<AssetAllowedContact[]>([
  { contact: "+254712345678", name: "Grace Wanjiku", role: "Operator" },
  { contact: "ops@highlandsdairy.co.ke", name: "Peter Kamau", role: "Client_Signer" },
]);
const newContact = reactive<AssetAllowedContact>({
  contact: "",
  name: "",
  role: "Operator",
});

// 2. Value-Based Component BOM & Assembly Cost Lines
function cloneComponentsWithFreshIds(items: AssetBuildComponentItem[], seedPrefix = "comp"): AssetBuildComponentItem[] {
  const stamp = Date.now().toString(36);
  return structuredClone(items).map((item, idx) => ({
    ...item,
    line_id: `${seedPrefix}-${stamp}-${idx + 1}-${Math.random().toString(36).slice(2, 6)}`,
  }));
}

function cloneChecklistWithFreshIds(items: AssetOperatorChecklistItem[], seedPrefix = "chk"): AssetOperatorChecklistItem[] {
  const stamp = Date.now().toString(36);
  return structuredClone(items).map((item, idx) => ({
    ...item,
    item_id: `${seedPrefix}-${stamp}-${idx + 1}-${Math.random().toString(36).slice(2, 6)}`,
  }));
}

function computeNextAvailableAssetId(baseId: string, takenIds: Set<string>): string {
  const takenLower = new Set(Array.from(takenIds, (id) => id.trim().toLowerCase()));
  let candidate = (baseId || "RO-LIMURU-02").trim();
  let guard = 0;
  while (takenLower.has(candidate.toLowerCase()) && guard < 500) {
    const match = candidate.match(/^(.*?)(\d+)$/);
    if (match) {
      const prefix = match[1]!;
      const digits = match[2]!;
      const nextNum = Number(digits) + 1;
      candidate = `${prefix}${String(nextNum).padStart(digits.length, "0")}`;
    } else {
      candidate = `${candidate}-02`;
    }
    guard += 1;
  }
  return candidate;
}

const components = ref<AssetBuildComponentItem[]>(
  structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES[0]!.components),
);
const assemblyCostLines = ref<AssemblyCostLine[]>(
  structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES[0]!.assembly_cost_lines),
);
const catalogSearch = ref("");

const filteredCatalog = computed(() => {
  const q = catalogSearch.value.trim().toLowerCase();
  if (!q) return DEFAULT_ERPNEXT_BOM_CATALOG.slice(0, 6);
  return DEFAULT_ERPNEXT_BOM_CATALOG.filter(
    (item) =>
      item.erpnext_item_code.toLowerCase().includes(q) ||
      item.item_name.toLowerCase().includes(q),
  );
});

const liveValuation = computed(() =>
  computeLiveAssetValuation(components.value, assemblyCostLines.value, header.currency),
);

const trackedFilterCount = computed(
  () => components.value.filter((c) => c.is_filter_consumable).length,
);
const autoHeadCount = computed(
  () => components.value.filter((c) => c.is_filter_consumable && c.head_type === "AUTOMATIC").length,
);
const manualHeadCount = computed(
  () => components.value.filter((c) => c.is_filter_consumable && c.head_type === "MANUAL").length,
);

function updateLineValue(row: AssetBuildComponentItem) {
  row.line_value = round2((Number(row.qty) || 0) * (Number(row.valuation_rate) || 0));
}

function addFromCatalog(item: ErpNextCatalogItem) {
  const row: AssetBuildComponentItem = {
    line_id: `comp-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    erpnext_item_code: item.erpnext_item_code,
    item_name: item.item_name,
    qty: 1,
    uom: item.uom,
    valuation_rate: item.valuation_rate,
    line_value: item.valuation_rate,
    is_filter_consumable: Boolean(item.default_filter_consumable),
    technology_type: item.default_technology_type || "Sand_Multimedia",
    rated_volume_capacity_m3: item.default_capacity_m3 || 1000,
    rated_contaminant_load: item.default_filter_consumable ? 120 : null,
    head_type: item.default_head_type || "MANUAL",
    auto_schedule_mode: "DAILY",
    auto_interval_days: 1,
    auto_cycles_per_interval: 1,
    operator_check_cadence: "WEEKLY",
    backwash_volume_threshold_m3: item.default_capacity_m3 ? round2(item.default_capacity_m3 * 0.12) : 120,
  };
  components.value.push(row);
  notify(`Added ${item.item_name} to BOM`);
}

function addBlankComponentRow() {
  components.value.push({
    line_id: `comp-${Date.now()}`,
    erpnext_item_code: "ITEM-CUSTOM-01",
    item_name: "Custom Component",
    qty: 1,
    uom: "Nos",
    valuation_rate: 0,
    line_value: 0,
    is_filter_consumable: false,
    technology_type: "Sand_Multimedia",
    rated_volume_capacity_m3: 1000,
    rated_contaminant_load: null,
    head_type: "MANUAL",
    auto_schedule_mode: "DAILY",
    auto_interval_days: 1,
    auto_cycles_per_interval: 1,
    operator_check_cadence: "WEEKLY",
    backwash_volume_threshold_m3: 120,
  });
}

function removeComponentRow(lineId: string) {
  components.value = components.value.filter((c) => c.line_id !== lineId);
}

function addAssemblyCostLine() {
  assemblyCostLines.value.push({
    cost_id: `cost-${Date.now()}`,
    label: "Installation & Testing Labor",
    category: "Commissioning",
    amount: 15000,
    notes: "",
  });
}

function removeAssemblyCostLine(costId: string) {
  assemblyCostLines.value = assemblyCostLines.value.filter((c) => c.cost_id !== costId);
}

// 3. Technical Data Sheet Panel & Docker Volume Uploads (Photos + Data Sheets)
const dataSheet = reactive<AssetTechnicalDataSheet>(
  structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES[0]!.data_sheet),
);
const customSpecKey = ref("");
const customSpecValue = ref("");

const baselinePhotoInputRef = ref<HTMLInputElement | null>(null);
const uploadingBaselinePhoto = ref(false);
const baselinePhotoPreviewUrl = ref("");

const sitePhotoInputRef = ref<HTMLInputElement | null>(null);
const uploadingSitePhoto = ref(false);
const sitePhotoPreviewUrl = computed(() => resolveDashboardPhotoUrl(header.site_image_url));

const existingBuildPhotoInputRef = ref<HTMLInputElement | null>(null);
const targetBuildForPhoto = ref<Record<string, any> | null>(null);
const updatingBuildPhotoId = ref<string | null>(null);

const datasheetInputRef = ref<HTMLInputElement | null>(null);
const uploadingDatasheet = ref(false);
const uploadedDatasheets = ref<Record<string, any>[]>([]);

async function refreshAssetDatasheets() {
  const assetId = header.asset_id.trim();
  if (!assetId) {
    uploadedDatasheets.value = [];
    return;
  }
  try {
    const res = await $fetch<Record<string, any>>(
      `/api/asset-builder/datasheets?asset_id=${encodeURIComponent(assetId)}`,
    );
    uploadedDatasheets.value = Array.isArray(res?.datasheets) ? res.datasheets : [];
  } catch {
    uploadedDatasheets.value = [];
  }
}

async function onBaselinePhotoSelected(event: Event) {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) return;
  const assetId = header.asset_id.trim();
  if (!assetId) {
    commissionError.value = "Enter an Asset Code / ID before uploading a baseline meter photo.";
    return;
  }
  uploadingBaselinePhoto.value = true;
  commissionError.value = "";
  try {
    const formData = new FormData();
    formData.append("asset_id", assetId);
    formData.append("category", "baseline_meter");
    formData.append("file", file, file.name);
    const res = await $fetch<Record<string, any>>("/api/photos/upload", {
      method: "POST",
      body: formData,
    });
    header.baseline_meter_photo_uri = String(res?.content_url || res?.proxy_url || "");
    baselinePhotoPreviewUrl.value = String(res?.proxy_url || res?.content_url || "");
    notify(`Stored baseline meter photo in backend volume (${file.name})`);
  } catch (err: any) {
    commissionError.value =
      err?.data?.data?.message || err?.data?.message || err?.statusMessage || err?.message || "Failed to upload baseline meter photo";
  } finally {
    uploadingBaselinePhoto.value = false;
    if (input) input.value = "";
  }
}

async function onSitePhotoSelected(event: Event) {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) return;
  const assetId = header.asset_id.trim() || "SITE-DEFAULT";
  uploadingSitePhoto.value = true;
  commissionError.value = "";
  try {
    const formData = new FormData();
    formData.append("asset_id", assetId);
    formData.append("category", "site_image");
    formData.append("file", file, file.name);
    const res = await $fetch<Record<string, any>>("/api/photos/upload", {
      method: "POST",
      body: formData,
    });
    header.site_image_url = String(res?.content_url || res?.proxy_url || "");
    notify(`Stored default site / project image (${file.name})`);
  } catch (err: any) {
    commissionError.value =
      err?.data?.data?.message || err?.data?.message || err?.statusMessage || err?.message || "Failed to upload site image";
  } finally {
    uploadingSitePhoto.value = false;
    if (input) input.value = "";
  }
}

function triggerBuildSiteImageUpload(build: Record<string, any>) {
  targetBuildForPhoto.value = build;
  existingBuildPhotoInputRef.value?.click();
}

async function onExistingBuildPhotoSelected(event: Event) {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  const build = targetBuildForPhoto.value;
  if (!file || !build) return;
  updatingBuildPhotoId.value = String(build.build_id || build.asset_id || "");
  commissionError.value = "";
  try {
    const formData = new FormData();
    formData.append("asset_id", String(build.asset_id || build.build_id));
    formData.append("category", "site_image");
    formData.append("file", file, file.name);
    const uploaded = await $fetch<Record<string, any>>("/api/photos/upload", {
      method: "POST",
      body: formData,
    });
    const canonicalUrl = String(uploaded?.content_url || uploaded?.proxy_url || "");
    await $fetch("/api/sites/image", {
      method: "PATCH",
      body: {
        build_id: build.build_id,
        asset_id: build.asset_id,
        site_name: build.site_name,
        site_image_url: canonicalUrl,
      },
    });
    build.site_image_url = canonicalUrl;
    notify(`Updated site image for ${build.asset_id} (${build.site_name}) and linked Job Cards`);
    await refreshExistingBuilds(false);
  } catch (err: any) {
    commissionError.value =
      err?.data?.statusMessage || err?.data?.message || err?.message || "Failed to update project site image";
  } finally {
    updatingBuildPhotoId.value = null;
    targetBuildForPhoto.value = null;
    if (input) input.value = "";
  }
}

async function onDatasheetSelected(event: Event) {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) return;
  const assetId = header.asset_id.trim();
  if (!assetId) {
    commissionError.value = "Enter an Asset Code / ID before uploading a technical data sheet.";
    return;
  }
  uploadingDatasheet.value = true;
  commissionError.value = "";
  try {
    const formData = new FormData();
    formData.append("asset_id", assetId);
    formData.append("title", `${header.asset_name.trim() || assetId} — ${file.name}`);
    formData.append("file", file, file.name);
    const res = await $fetch<Record<string, any>>("/api/asset-builder/datasheet", {
      method: "POST",
      body: formData,
    });
    const storedUrl = String(res?.content_url || res?.proxy_url || "");
    if (storedUrl) {
      dataSheet.spec_sheet_url = storedUrl;
    }
    await refreshAssetDatasheets();
    notify(`Stored technical data sheet in backend volume (${file.name})`);
  } catch (err: any) {
    commissionError.value =
      err?.data?.data?.message || err?.data?.message || err?.statusMessage || err?.message || "Failed to upload technical data sheet";
  } finally {
    uploadingDatasheet.value = false;
    if (input) input.value = "";
  }
}

function addCustomSpec() {
  if (!customSpecKey.value.trim() || !customSpecValue.value.trim()) return;
  dataSheet.custom_specs[customSpecKey.value.trim()] = customSpecValue.value.trim();
  customSpecKey.value = "";
  customSpecValue.value = "";
}

function removeCustomSpec(key: string) {
  delete dataSheet.custom_specs[key];
}

// 4. Operator Checklist Authoring Panel
const operatorChecklist = ref<AssetOperatorChecklistItem[]>(
  structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES[0]!.operator_checklist),
);

function addChecklistItem(type: OperatorChecklistType) {
  const id = `chk-${Date.now()}-${Math.random().toString(36).slice(2, 5)}`;
  if (type === "CHEMICAL_TANK_LEVEL") {
    operatorChecklist.value.push({
      item_id: id,
      check_type: type,
      title: "Chemical Dosing Tank Level Check",
      instructions: "Check sight-gauge and record remaining percentage. Low-level alert posts to asset channel automatically.",
      required: true,
      chemical_name: "Antiscalant / Chlorine",
      tank_capacity_liters: 100,
      low_level_alert_pct: 20,
      cadence: "DAILY",
      target_min: 20,
      target_max: 100,
      unit_label: "%",
    });
  } else if (type === "CAMERA_METER_CAPTURE") {
    operatorChecklist.value.push({
      item_id: id,
      check_type: type,
      title: "Camera Volume Meter Capture (m³)",
      instructions: "Capture clear photo of meter register and confirm cumulative m³ reading.",
      required: true,
      chemical_name: null,
      tank_capacity_liters: null,
      low_level_alert_pct: null,
      cadence: "DAILY",
      target_min: null,
      target_max: null,
      unit_label: "m³",
    });
  } else if (type === "AUTO_HEAD_VERIFICATION") {
    operatorChecklist.value.push({
      item_id: id,
      check_type: type,
      title: "Verify Automatic Filter Head Schedule",
      instructions: "Confirm controller clock time, backwash interval, and cycles match commissioning settings.",
      required: true,
      chemical_name: null,
      tank_capacity_liters: null,
      low_level_alert_pct: null,
      cadence: "WEEKLY",
      target_min: null,
      target_max: null,
      unit_label: null,
    });
  } else {
    operatorChecklist.value.push({
      item_id: id,
      check_type: "VISUAL_PRESSURE",
      title: "Operating Pressure & Leak Visual Inspection",
      instructions: "Record vessel pressure gauge reading and check piping/valves for leaks.",
      required: true,
      chemical_name: null,
      tank_capacity_liters: null,
      low_level_alert_pct: null,
      cadence: "DAILY",
      target_min: 2,
      target_max: 12,
      unit_label: "bar",
    });
  }
}

function removeChecklistItem(itemId: string) {
  operatorChecklist.value = operatorChecklist.value.filter((i) => i.item_id !== itemId);
}

function autoSyncHeadChecksFromBom() {
  const autoItems = components.value.filter((c) => c.is_filter_consumable && c.head_type === "AUTOMATIC");
  let added = 0;
  for (const item of autoItems) {
    const title = `Verify Auto Head: ${item.item_name}`;
    if (operatorChecklist.value.some((chk) => chk.title === title)) continue;
    operatorChecklist.value.push({
      item_id: `chk-head-${Date.now()}-${added}`,
      check_type: "AUTO_HEAD_VERIFICATION",
      title,
      instructions: `Confirm automatic valve matches configured schedule (${formatAutoBackwashSchedule(item)}).`,
      required: true,
      chemical_name: null,
      tank_capacity_liters: null,
      low_level_alert_pct: null,
      cadence: item.operator_check_cadence,
      target_min: null,
      target_max: null,
      unit_label: null,
    });
    added++;
  }
  notify(added > 0 ? `Added ${added} Auto-Head verification check(s) from BOM` : "All Automatic heads already have verification checks");
}

// Site Preset & Contacts helpers
const locatingBuildGps = ref(false);

function applySitePreset(presetLabel: string) {
  const preset = KENYA_SITE_PRESETS.find((p) => p.label === presetLabel);
  if (!preset) return;
  header.site_name = preset.site_name;
  header.site_location = preset.site_location;
  header.site_lat = preset.lat;
  header.site_lng = preset.lng;
  header.geofence_radius_m = preset.radius;
  notify(`Applied geofence preset: ${preset.label}`);
}

function captureCurrentBrowserGps() {
  if (typeof navigator === "undefined" || !navigator.geolocation) {
    notify("Browser GPS is unavailable. Enter latitude/longitude manually or pick a Kenya Site Preset.");
    return;
  }
  locatingBuildGps.value = true;
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      locatingBuildGps.value = false;
      header.site_lat = Number(pos.coords.latitude.toFixed(5));
      header.site_lng = Number(pos.coords.longitude.toFixed(5));
      if (Number.isFinite(pos.coords.accuracy) && pos.coords.accuracy > header.geofence_radius_m) {
        header.geofence_radius_m = Math.min(2000, Math.max(200, Math.ceil(pos.coords.accuracy + 100)));
      }
      notify(`Captured current GPS: ${header.site_lat}, ${header.site_lng}`);
    },
    (err) => {
      locatingBuildGps.value = false;
      notify(err?.message || "Unable to acquire browser GPS. Allow location access and retry.");
    },
    { enableHighAccuracy: true, timeout: 10000, maximumAge: 0 },
  );
}

function handleCommissionedGeofenceUpdated(payload: {
  site_lat: number;
  site_lng: number;
  geofence_radius_m: number;
}) {
  header.site_lat = payload.site_lat;
  header.site_lng = payload.site_lng;
  header.geofence_radius_m = payload.geofence_radius_m;
  if (commissionedResult.value?.asset_qr_access) {
    commissionedResult.value.asset_qr_access.site_lat = payload.site_lat;
    commissionedResult.value.asset_qr_access.site_lng = payload.site_lng;
    commissionedResult.value.asset_qr_access.geofence_radius_m = payload.geofence_radius_m;
  }
  notify(`Updated site GPS to ${payload.site_lat.toFixed(5)}, ${payload.site_lng.toFixed(5)} (±${payload.geofence_radius_m}m)`);
}

function addAllowedContact() {
  if (!newContact.contact.trim() || !newContact.name.trim()) return;
  allowedContacts.value.push({ ...newContact, contact: newContact.contact.trim(), name: newContact.name.trim() });
  newContact.contact = "";
  newContact.name = "";
}

function removeAllowedContact(idx: number) {
  allowedContacts.value.splice(idx, 1);
}

// Live Server Builds & Templates (Save as Template / Load Template)
const existingBuilds = ref<Record<string, any>[]>([]);
const loadingServerBuilds = ref(false);
const savingTemplate = ref(false);
const templates = ref<AssetBuildTemplate[]>(structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES));
const showSaveTemplateModal = ref(false);
const showLoadTemplateModal = ref(false);
const templateForm = reactive({
  template_name: "",
  description: "",
});

const takenCommissionedAssetIds = computed(
  () =>
    new Set(
      existingBuilds.value
        .filter((b) => String(b.status || "").toLowerCase() === "commissioned")
        .map((b) => String(b.asset_id || "").trim())
        .filter(Boolean),
    ),
);

const conflictingBuild = computed(() => {
  const currentId = header.asset_id.trim().toLowerCase();
  if (!currentId) return null;
  return (
    existingBuilds.value.find(
      (b) =>
        String(b.asset_id || "").trim().toLowerCase() === currentId &&
        String(b.status || "").toLowerCase() === "commissioned",
    ) || null
  );
});

const suggestedNextAssetId = computed(() =>
  computeNextAvailableAssetId(header.asset_id.trim() || "RO-LIMURU-02", takenCommissionedAssetIds.value),
);

function useNextAvailableAssetId() {
  const nextId = suggestedNextAssetId.value;
  header.asset_id = nextId;
  commissionError.value = "";
  notify(`Updated Asset Code to available ID ${nextId}`);
}

function normalizeServerTemplate(raw: Record<string, any>): AssetBuildTemplate | null {
  const payload = raw?.template_payload && typeof raw.template_payload === "object" ? raw.template_payload : raw;
  const tplComponents = Array.isArray(payload?.components) ? payload.components : [];
  if (!raw?.template_name || tplComponents.length === 0) return null;
  return {
    template_id: String(raw.template_id || `srv-tpl-${Date.now()}`),
    template_name: String(raw.template_name),
    system_type: (raw.system_type || "RO_Plant") as AssetSystemType,
    description: String(raw.description || `${raw.system_type || "RO_Plant"} template`),
    components: tplComponents,
    assembly_cost_lines: Array.isArray(payload?.assembly_cost_lines) ? payload.assembly_cost_lines : [],
    data_sheet: payload?.data_sheet || structuredClone(DEFAULT_ASSET_BUILD_TEMPLATES[0]!.data_sheet),
    operator_checklist: Array.isArray(payload?.operator_checklist) ? payload.operator_checklist : [],
  };
}

async function refreshExistingBuilds(autoAdvanceDefaultId = false) {
  loadingServerBuilds.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/asset-builder/builds");
    existingBuilds.value = Array.isArray(res?.builds) ? res.builds : [];
    if (autoAdvanceDefaultId && conflictingBuild.value) {
      const prevId = header.asset_id;
      const nextId = suggestedNextAssetId.value;
      if (nextId && nextId !== prevId) {
        header.asset_id = nextId;
        notify(`${prevId} is already commissioned on server — auto-selected ${nextId}`);
      }
    }
  } catch {
    // Keep builder usable even if builds endpoint is temporarily unavailable
  } finally {
    loadingServerBuilds.value = false;
  }
}

async function loadServerTemplates() {
  try {
    const res = await $fetch<Record<string, any>>("/api/asset-builder/templates");
    const rawList = Array.isArray(res?.templates) ? res.templates : [];
    const serverTemplates = rawList
      .map((item: Record<string, any>) => normalizeServerTemplate(item))
      .filter((item): item is AssetBuildTemplate => item !== null);
    if (serverTemplates.length > 0) {
      const merged: AssetBuildTemplate[] = [...serverTemplates];
      const seenNames = new Set(serverTemplates.map((t) => t.template_name.toLowerCase()));
      for (const fallbackTpl of DEFAULT_ASSET_BUILD_TEMPLATES) {
        if (!seenNames.has(fallbackTpl.template_name.toLowerCase())) {
          merged.push(structuredClone(fallbackTpl));
        }
      }
      templates.value = merged;
    }
  } catch {
    // Fall back to built-in default templates
  }
}

async function saveCurrentAsTemplate() {
  if (!templateForm.template_name.trim()) return;
  savingTemplate.value = true;
  const tplName = templateForm.template_name.trim();
  const tplDescription =
    templateForm.description.trim() || `${header.system_type} template (${components.value.length} BOM rows)`;

  const payload = {
    template_name: tplName,
    system_type: header.system_type,
    description: tplDescription,
    components: components.value.map((c) => ({
      ...c,
      qty: Number(c.qty),
      valuation_rate: Number(c.valuation_rate),
      line_value: round2(Number(c.qty) * Number(c.valuation_rate)),
    })),
    assembly_cost_lines: assemblyCostLines.value.map((l) => ({
      ...l,
      amount: Number(l.amount),
    })),
    data_sheet: structuredClone(toRaw(dataSheet)),
    operator_checklist: structuredClone(operatorChecklist.value),
  };

  try {
    const res = await $fetch<Record<string, any>>("/api/asset-builder/templates", {
      method: "POST",
      body: payload,
    });
    const saved = normalizeServerTemplate(res?.template || payload) || {
      template_id: `tpl-${Date.now()}`,
      ...payload,
    };
    const existingIdx = templates.value.findIndex(
      (t) => t.template_name.toLowerCase() === saved.template_name.toLowerCase(),
    );
    if (existingIdx >= 0) {
      templates.value[existingIdx] = saved;
    } else {
      templates.value.unshift(saved);
    }
    notify(`Saved template "${saved.template_name}" to server`);
  } catch {
    const localTpl: AssetBuildTemplate = {
      template_id: `tpl-${Date.now()}`,
      ...payload,
    };
    const existingIdx = templates.value.findIndex(
      (t) => t.template_name.toLowerCase() === localTpl.template_name.toLowerCase(),
    );
    if (existingIdx >= 0) {
      templates.value[existingIdx] = localTpl;
    } else {
      templates.value.unshift(localTpl);
    }
    notify(`Saved template "${localTpl.template_name}" locally`);
  } finally {
    savingTemplate.value = false;
    templateForm.template_name = "";
    templateForm.description = "";
    showSaveTemplateModal.value = false;
  }
}

function loadTemplate(tpl: AssetBuildTemplate) {
  header.system_type = tpl.system_type;
  components.value = cloneComponentsWithFreshIds(tpl.components);
  assemblyCostLines.value = structuredClone(tpl.assembly_cost_lines);
  Object.assign(dataSheet, structuredClone(tpl.data_sheet));
  operatorChecklist.value = cloneChecklistWithFreshIds(tpl.operator_checklist);
  showLoadTemplateModal.value = false;
  notify(`Loaded template "${tpl.template_name}"`);
}

// 5. Commission Asset Build Action (`on_commission_asset_build`)
const isCommissioning = ref(false);
const commissionError = ref("");
const commissionedResult = ref<Record<string, any> | null>(null);
const showCommissionedQrModal = ref(false);
const commissionedQrPreviewSvg = computed(() => {
  const assetId = String(commissionedResult.value?.build?.asset_id || "").trim();
  const tokenId = String(commissionedResult.value?.asset_qr_access?.qr_token_id || "").trim();
  if (!assetId || !tokenId) return "";
  try {
    return renderQrCodeSvg(`${assetId}|${tokenId}`, { size: 96, margin: 2 });
  } catch {
    return "";
  }
});
const toastMessage = ref("");

function notify(msg: string) {
  toastMessage.value = msg;
  setTimeout(() => {
    if (toastMessage.value === msg) toastMessage.value = "";
  }, 4000);
}

const validationErrors = computed(() => {
  const errs: string[] = [];
  if (!header.asset_id.trim()) errs.push("Asset Code / ID is required.");
  if (conflictingBuild.value) {
    errs.push(
      `Asset "${header.asset_id.trim()}" is already commissioned (${conflictingBuild.value.build_code || conflictingBuild.value.build_id}). Choose a new Asset Code such as "${suggestedNextAssetId.value}".`,
    );
  }
  if (!header.asset_name.trim()) errs.push("Asset Name is required.");
  if (!header.client_name.trim() || !header.erpnext_customer_id.trim()) errs.push("Client Name and ERPNext Customer ID are required.");
  if (!header.site_name.trim()) errs.push("Site Name is required.");
  if (Number.isNaN(Number(header.site_lat)) || Number.isNaN(Number(header.site_lng))) errs.push("Valid site coordinates are required.");
  if (Number(header.geofence_radius_m) < 25) errs.push("Geofence radius must be at least 25m.");
  if (components.value.length === 0) errs.push("Add at least one component BOM item.");
  return errs;
});

async function commissionAssetBuild() {
  if (validationErrors.value.length > 0) {
    commissionError.value = validationErrors.value.join(" ");
    return;
  }
  commissionError.value = "";
  isCommissioning.value = true;
  try {
    const assetSlug = header.asset_id
      .trim()
      .replace(/[^A-Za-z0-9_-]+/g, "-")
      .toUpperCase();
    const runStamp = Date.now().toString(36);
    const payload = {
      ...header,
      asset_id: header.asset_id.trim(),
      components: components.value.map((c, idx) => ({
        ...c,
        line_id: `line-${assetSlug}-${runStamp}-${idx + 1}`,
        qty: Number(c.qty),
        valuation_rate: Number(c.valuation_rate),
        line_value: round2(Number(c.qty) * Number(c.valuation_rate)),
        rated_volume_capacity_m3: c.is_filter_consumable ? Number(c.rated_volume_capacity_m3 || 1000) : null,
        rated_contaminant_load: c.is_filter_consumable && c.rated_contaminant_load != null ? Number(c.rated_contaminant_load) : null,
        head_type: c.is_filter_consumable ? c.head_type : null,
        auto_schedule_mode: c.is_filter_consumable && c.head_type === "AUTOMATIC" ? c.auto_schedule_mode : null,
        auto_interval_days: c.is_filter_consumable && c.head_type === "AUTOMATIC"
          ? (c.auto_schedule_mode === "DAILY" ? 1 : Number(c.auto_interval_days || 3))
          : null,
        auto_cycles_per_interval: c.is_filter_consumable && c.head_type === "AUTOMATIC" ? Number(c.auto_cycles_per_interval || 1) : null,
        operator_check_cadence: c.is_filter_consumable && c.head_type === "AUTOMATIC" ? c.operator_check_cadence : null,
        backwash_volume_threshold_m3: c.is_filter_consumable && c.backwash_volume_threshold_m3 ? Number(c.backwash_volume_threshold_m3) : null,
      })),
      assembly_cost_lines: assemblyCostLines.value.map((l) => ({
        ...l,
        amount: Number(l.amount),
      })),
      data_sheet: toRaw(dataSheet),
      operator_checklist: operatorChecklist.value.map((item, idx) => ({
        ...item,
        item_id: `chk-${assetSlug}-${runStamp}-${idx + 1}`,
      })),
      allowed_contacts: allowedContacts.value,
    };

    const result = await $fetch<Record<string, any>>("/api/asset-builder/commission", {
      method: "POST",
      body: payload,
    });
    commissionedResult.value = result;
    if (result?.asset_qr_access?.qr_token_id || result?.build?.qr_token_id) {
      showCommissionedQrModal.value = true;
    }
    notify(`Commissioned ${header.asset_id} — Printable Machine QR sticker generated & synced to Asset Systems (/products)`);
    await refreshExistingBuilds(false);
  } catch (err: any) {
    const serverMessage =
      err?.data?.data?.message ||
      err?.data?.message ||
      err?.statusMessage ||
      err?.message ||
      "Failed to commission asset build";
    const status = err?.statusCode || err?.response?.status;
    if (status === 409) {
      await refreshExistingBuilds(false);
    }
    commissionError.value = serverMessage;
  } finally {
    isCommissioning.value = false;
  }
}

const route = useRoute();
onMounted(async () => {
  await loadServerTemplates();

  const tplParam = typeof route.query.template === "string" ? route.query.template.trim() : "";
  if (tplParam) {
    const matchedTemplate = templates.value.find((t) => t.template_id === tplParam);
    if (matchedTemplate) {
      loadTemplate(matchedTemplate);
    }
  }

  const addItemParam = typeof route.query.addItem === "string" ? route.query.addItem.trim() : "";
  if (addItemParam) {
    const catalogItem = DEFAULT_ERPNEXT_BOM_CATALOG.find(
      (item) => item.erpnext_item_code.toLowerCase() === addItemParam.toLowerCase(),
    );
    if (catalogItem) {
      addFromCatalog(catalogItem);
    }
  }

  const assetIdParam = typeof route.query.assetId === "string" ? route.query.assetId.trim() : "";
  if (assetIdParam) {
    header.asset_id = assetIdParam;
    notify(`Loaded Asset ID ${assetIdParam} in Builder`);
    await refreshExistingBuilds(false);
  } else {
    await refreshExistingBuilds(true);
  }
  await refreshAssetDatasheets();
});

watch(
  () => header.asset_id,
  () => {
    refreshAssetDatasheets();
  },
);
</script>

<template>
  <div class="mx-auto max-w-7xl space-y-6 px-4 py-6 md:px-8">
    <!-- Top Header & Live KES Valuation Banner -->
    <div class="flex flex-col justify-between gap-4 rounded-xl border border-default bg-elevated/60 p-5 lg:flex-row lg:items-center">
      <div>
        <div class="flex items-center gap-2">
          <UBadge color="primary" variant="subtle">Frappe Manufacturing BOM Valuation</UBadge>
          <UBadge color="success" variant="subtle">KES • Kenya Ops</UBadge>
        </div>
        <h1 class="mt-2 text-2xl font-bold text-highlighted">
          Value-Based Asset System Builder
        </h1>
        <p class="mt-1 text-sm text-muted">
          Assemble BOM valuation, filter lifecycle & automatic/manual backwash heads, site geofence, technical data sheet, and QR operator checklists — then commission directly to ERPNext, Mobile & <code>#asset-{{ header.asset_id || '...' }}</code>.
        </p>
      </div>
      <div class="flex flex-wrap items-center gap-2">
        <UButton variant="soft" icon="i-lucide-folder-open" @click="showLoadTemplateModal = true">
          Load Template
        </UButton>
        <UButton variant="soft" icon="i-lucide-bookmark-plus" @click="showSaveTemplateModal = true">
          Save as Template
        </UButton>
        <UButton
          color="primary"
          size="lg"
          icon="i-lucide-rocket"
          :loading="isCommissioning"
          @click="commissionAssetBuild"
        >
          Commission Asset Build
        </UButton>
      </div>
    </div>

    <!-- Real-Time Roll-Up Valuation KPI Strip -->
    <div class="grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
      <UCard>
        <p class="text-xs font-medium uppercase tracking-wider text-muted">Components Subtotal</p>
        <p class="mt-1 text-xl font-bold text-highlighted">
          {{ formatKes(liveValuation.components_total_value, header.currency) }}
        </p>
        <p class="mt-1 text-xs text-muted">{{ components.length }} BOM line item(s)</p>
      </UCard>
      <UCard>
        <p class="text-xs font-medium uppercase tracking-wider text-muted">Assembly / Commissioning Costs</p>
        <p class="mt-1 text-xl font-bold text-highlighted">
          {{ formatKes(liveValuation.assembly_and_commissioning_cost, header.currency) }}
        </p>
        <p class="mt-1 text-xs text-muted">{{ assemblyCostLines.length }} cost line(s)</p>
      </UCard>
      <UCard class="ring-1 ring-primary/40">
        <p class="text-xs font-medium uppercase tracking-wider text-primary">Total Asset Build Value</p>
        <p class="mt-1 text-2xl font-extrabold text-primary">
          {{ formatKes(liveValuation.total_asset_build_value, header.currency) }}
        </p>
        <p class="mt-1 text-xs text-muted">Authoritative ERPNext BOM + Asset Capitalization</p>
      </UCard>
      <UCard>
        <p class="text-xs font-medium uppercase tracking-wider text-muted">Lifecycle & Operator Sync</p>
        <p class="mt-1 text-xl font-bold text-highlighted">
          {{ trackedFilterCount }} Filter Units
        </p>
        <p class="mt-1 text-xs text-muted">
          {{ autoHeadCount }} Auto • {{ manualHeadCount }} Manual • {{ operatorChecklist.length }} Checklist item(s)
        </p>
      </UCard>
    </div>

    <div
      v-if="commissionError"
      class="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-error/40 bg-error/10 p-3 text-sm text-error"
    >
      <span>{{ commissionError }}</span>
      <UButton
        v-if="conflictingBuild"
        size="xs"
        color="error"
        variant="soft"
        icon="i-lucide-wand-sparkles"
        @click="useNextAvailableAssetId"
      >
        Use Next Free ID ({{ suggestedNextAssetId }})
      </UButton>
    </div>

    <!-- Live Commissioned Builds on Server Strip -->
    <div
      v-if="existingBuilds.length > 0"
      class="rounded-xl border border-default bg-muted/20 p-4"
    >
      <div class="flex flex-wrap items-center justify-between gap-2">
        <div class="flex items-center gap-2">
          <UIcon name="i-lucide-server" class="text-primary" />
          <span class="text-sm font-semibold text-highlighted">
            Commissioned Builds on Live Server ({{ existingBuilds.length }})
          </span>
        </div>
        <UButton
          size="xs"
          variant="ghost"
          icon="i-lucide-refresh-cw"
          :loading="loadingServerBuilds"
          @click="refreshExistingBuilds(false)"
        >
          Refresh
        </UButton>
      </div>
      <input
        ref="existingBuildPhotoInputRef"
        type="file"
        accept="image/jpeg,image/png,image/webp"
        class="hidden"
        @change="onExistingBuildPhotoSelected"
      >
      <div class="mt-3 flex flex-wrap gap-2.5">
        <div
          v-for="b in existingBuilds"
          :key="b.build_id"
          class="flex items-center gap-2.5 rounded-lg border border-default bg-default px-3 py-2 text-xs"
        >
          <div class="h-10 w-14 shrink-0 overflow-hidden rounded border border-default bg-muted/40 flex items-center justify-center">
            <img
              v-if="b.site_image_url"
              :src="resolveDashboardPhotoUrl(b.site_image_url)"
              :alt="b.site_name || b.asset_id"
              class="h-full w-full object-cover"
            >
            <UIcon v-else name="i-lucide-image" class="text-muted" />
          </div>
          <div class="flex flex-col gap-0.5">
            <div class="flex items-center gap-1.5">
              <UBadge :color="b.status === 'Commissioned' ? 'success' : 'neutral'" variant="subtle" size="xs">
                {{ b.status }}
              </UBadge>
              <span class="font-semibold text-highlighted">{{ b.asset_id }}</span>
            </div>
            <div class="flex items-center gap-2">
              <span class="text-muted">{{ b.site_name }}</span>
              <span class="font-medium text-primary">
                {{ formatKes(Number(b.total_asset_build_value || 0), b.currency || 'KES') }}
              </span>
            </div>
          </div>
          <UButton
            size="xs"
            variant="soft"
            color="neutral"
            icon="i-lucide-camera"
            :loading="updatingBuildPhotoId === b.build_id"
            @click="triggerBuildSiteImageUpload(b)"
          >
            {{ b.site_image_url ? "Update Image" : "Add Site Image" }}
          </UButton>
        </div>
      </div>
    </div>

    <!-- SECTION 1: Header, Client/Site & Geofence Panel -->
    <UCard>
      <template #header>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 class="text-lg font-semibold text-highlighted">1. Header, Client/Site & Geofence Panel</h2>
            <p class="text-xs text-muted">Binds ERPNext Customer, Asset identity, commissioning baseline m³ meter, and geo-bound Operator QR access.</p>
          </div>
          <div class="flex flex-wrap items-center gap-2">
            <span class="text-xs text-muted">Kenya Site Preset:</span>
            <UButton
              v-for="preset in KENYA_SITE_PRESETS"
              :key="preset.label"
              size="xs"
              variant="soft"
              @click="applySitePreset(preset.label)"
            >
              {{ preset.label }}
            </UButton>
          </div>
        </div>
      </template>

      <div class="grid grid-cols-1 gap-4 md:grid-cols-3">
        <UFormField label="Client Name" required>
          <UInput v-model="header.client_name" placeholder="e.g., Highlands Dairy Ltd" class="w-full" />
        </UFormField>
        <UFormField label="ERPNext Customer ID" required>
          <UInput v-model="header.erpnext_customer_id" placeholder="e.g., CUST-HIGHLANDS-DAIRY" class="w-full" />
        </UFormField>
        <UFormField label="System Type" required>
          <USelect
            v-model="header.system_type"
            :items="SYSTEM_TYPE_OPTIONS"
            value-key="value"
            label-key="label"
            class="w-full"
          />
        </UFormField>

        <UFormField label="Asset Code / ID (unique)" required>
          <UInput v-model="header.asset_id" placeholder="e.g., RO-LIMURU-03" class="w-full" />
          <div
            v-if="conflictingBuild"
            class="mt-1.5 flex flex-wrap items-center justify-between gap-2 rounded-md border border-warning/40 bg-warning/10 px-2.5 py-1.5 text-xs text-warning"
          >
            <span>Already commissioned ({{ conflictingBuild.build_code || conflictingBuild.build_id }}).</span>
            <button
              type="button"
              class="font-semibold underline hover:opacity-80"
              @click="useNextAvailableAssetId"
            >
              Use {{ suggestedNextAssetId }}
            </button>
          </div>
        </UFormField>
        <UFormField label="Asset Name" required class="md:col-span-2">
          <UInput v-model="header.asset_name" placeholder="e.g., Commercial RO Bottling Plant 1000 LPH" class="w-full" />
        </UFormField>

        <UFormField label="Site Name" required>
          <UInput v-model="header.site_name" placeholder="e.g., Limuru Bottling Plant" class="w-full" />
        </UFormField>
        <UFormField label="Site Location / Address" class="md:col-span-2">
          <UInput v-model="header.site_location" placeholder="Industrial Park, Road / Gate" class="w-full" />
        </UFormField>

        <UFormField label="Commissioning Baseline Meter Reading (m³)">
          <UInput v-model.number="header.baseline_meter_reading_m3" type="number" step="0.01" min="0" class="w-full" />
        </UFormField>
        <UFormField label="Baseline Meter Photo (Stored in Backend Photos Volume)" class="md:col-span-2">
          <div class="flex flex-col gap-2 sm:flex-row sm:items-center">
            <UInput
              v-model="header.baseline_meter_photo_uri"
              placeholder="Upload a meter photo or paste a backend /api/ops/photos/... URL"
              class="w-full"
            />
            <input
              ref="baselinePhotoInputRef"
              type="file"
              accept="image/jpeg,image/png,image/webp"
              class="hidden"
              @change="onBaselinePhotoSelected"
            >
            <UButton
              variant="soft"
              icon="i-lucide-upload"
              :loading="uploadingBaselinePhoto"
              class="shrink-0"
              @click="baselinePhotoInputRef?.click()"
            >
              Upload Photo
            </UButton>
          </div>
          <div v-if="baselinePhotoPreviewUrl" class="mt-2 flex items-center gap-3">
            <img
              :src="baselinePhotoPreviewUrl"
              alt="Uploaded baseline meter photo"
              class="h-14 w-20 rounded border border-default object-cover"
            >
            <a
              :href="baselinePhotoPreviewUrl"
              target="_blank"
              rel="noopener"
              class="text-xs font-medium text-primary hover:underline"
            >
              View full photo from backend volume
            </a>
          </div>
        </UFormField>

        <UFormField label="Default Site / Project Image (Shown on Android My Jobs & Dashboard)" class="md:col-span-3">
          <div class="flex flex-col gap-2 sm:flex-row sm:items-center">
            <UInput
              v-model="header.site_image_url"
              placeholder="Upload a default project / plant photo or paste a backend /api/ops/photos/... URL"
              class="w-full"
            />
            <input
              ref="sitePhotoInputRef"
              type="file"
              accept="image/jpeg,image/png,image/webp"
              class="hidden"
              @change="onSitePhotoSelected"
            >
            <UButton
              variant="soft"
              color="primary"
              icon="i-lucide-image-plus"
              :loading="uploadingSitePhoto"
              class="shrink-0"
              @click="sitePhotoInputRef?.click()"
            >
              Upload Site Image
            </UButton>
          </div>
          <div v-if="sitePhotoPreviewUrl" class="mt-2 flex items-center gap-3">
            <img
              :src="sitePhotoPreviewUrl"
              alt="Default site / project preview"
              class="h-16 w-24 rounded-lg border border-default object-cover"
            >
            <div class="space-y-0.5 text-xs">
              <p class="font-medium text-highlighted">Linked to {{ header.asset_id || 'this project' }} · {{ header.site_name || 'Site' }}</p>
              <a
                :href="sitePhotoPreviewUrl"
                target="_blank"
                rel="noopener"
                class="font-medium text-primary hover:underline"
              >
                View full site image
              </a>
            </div>
          </div>
        </UFormField>
      </div>

      <!-- Geofence & Allowed QR Contacts -->
      <div class="mt-5 grid grid-cols-1 gap-4 rounded-lg border border-default bg-muted/20 p-4 lg:grid-cols-2">
        <div class="space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-highlighted">Site Geofence (Geo-Bound QR & Arrival Verification)</h3>
            <div class="flex items-center gap-2">
              <UButton
                size="xs"
                variant="soft"
                color="info"
                icon="i-lucide-locate-fixed"
                :loading="locatingBuildGps"
                @click="captureCurrentBrowserGps"
              >
                Use My Current GPS
              </UButton>
              <UBadge color="info" variant="subtle">Radius: {{ header.geofence_radius_m }}m</UBadge>
            </div>
          </div>
          <div class="grid grid-cols-3 gap-3">
            <UFormField label="Latitude (site_lat)">
              <UInput v-model.number="header.site_lat" type="number" step="0.0001" class="w-full" />
            </UFormField>
            <UFormField label="Longitude (site_lng)">
              <UInput v-model.number="header.site_lng" type="number" step="0.0001" class="w-full" />
            </UFormField>
            <UFormField label="Radius (m)">
              <UInput v-model.number="header.geofence_radius_m" type="number" min="25" max="5000" class="w-full" />
            </UFormField>
          </div>
          <p class="text-xs text-muted">
            QR Token <code>QR-{{ header.asset_id.toUpperCase() }}</code> and Operator sessions will enforce this geofence with GPS accuracy tolerance.
          </p>
        </div>

        <div class="space-y-3">
          <h3 class="text-sm font-semibold text-highlighted">Authorized Operator / Client QR Contacts</h3>
          <ClientOnly>
            <div class="flex flex-wrap gap-2">
              <UBadge
                v-for="(c, idx) in allowedContacts"
                :key="`${c.contact}-${idx}`"
                color="neutral"
                variant="subtle"
                class="gap-1.5 py-1"
              >
                <span>{{ c.name }} ({{ c.role }}): {{ c.contact }}</span>
                <button type="button" class="text-error hover:underline" @click="removeAllowedContact(idx)">×</button>
              </UBadge>
            </div>
            <template #fallback>
              <div class="text-xs text-muted">
                {{ allowedContacts.length }} authorized contact(s) configured
              </div>
            </template>
          </ClientOnly>
          <div class="grid grid-cols-1 gap-2 sm:grid-cols-4">
            <UInput v-model="newContact.name" placeholder="Name" size="sm" />
            <UInput v-model="newContact.contact" placeholder="+2547... or email" size="sm" />
            <USelect v-model="newContact.role" :items="['Operator', 'Client_Signer']" size="sm" />
            <UButton size="sm" variant="soft" @click="addAllowedContact">+ Add Contact</UButton>
          </div>
        </div>
      </div>
    </UCard>

    <!-- SECTION 2: Value-Based Component BOM & Filter/Backwash Configurator -->
    <UCard>
      <template #header>
        <div class="flex flex-col justify-between gap-3 md:flex-row md:items-center">
          <div>
            <h2 class="text-lg font-semibold text-highlighted">
              2. Value-Based Component BOM & Filter/Backwash Configurator
            </h2>
            <p class="text-xs text-muted">
              Search ERPNext Items to build the BOM valuation (KES). Enable <strong>Track Filter Lifecycle</strong> on media/cartridge/membrane rows to configure Automatic vs. Manual backwash heads.
            </p>
          </div>
          <UButton size="sm" variant="soft" icon="i-lucide-plus" @click="addBlankComponentRow">
            Add Custom Row
          </UButton>
        </div>
      </template>

      <!-- ERPNext Catalog Quick-Add Bar -->
      <div class="mb-5 rounded-lg border border-default bg-muted/20 p-3">
        <UInput
          v-model="catalogSearch"
          icon="i-lucide-search"
          placeholder="Search ERPNext Item Catalog (e.g., RO Membrane, Sand, Carbon, Pump, Softener, Milk Tank)..."
          class="mb-3 w-full"
        />
        <div class="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3">
          <button
            v-for="item in filteredCatalog"
            :key="item.erpnext_item_code"
            type="button"
            class="flex items-center justify-between rounded-md border border-default bg-default p-2.5 text-left transition hover:border-primary"
            @click="addFromCatalog(item)"
          >
            <div class="min-w-0 pr-2">
              <p class="truncate text-xs font-semibold text-highlighted">{{ item.item_name }}</p>
              <p class="text-[11px] text-muted">
                {{ item.erpnext_item_code }} • {{ formatKes(item.valuation_rate, header.currency) }} / {{ item.uom }}
              </p>
            </div>
            <UBadge v-if="item.default_filter_consumable" color="info" variant="subtle" size="xs">Filter</UBadge>
            <UIcon v-else name="i-lucide-plus-circle" class="shrink-0 text-primary" />
          </button>
        </div>
      </div>

      <!-- BOM Component Rows -->
      <div class="space-y-4">
        <div
          v-for="(row, idx) in components"
          :key="row.line_id"
          class="rounded-lg border border-default p-4"
          :class="row.is_filter_consumable ? 'border-primary/50 bg-primary/5' : 'bg-default'"
        >
          <div class="grid grid-cols-1 gap-3 md:grid-cols-12 md:items-end">
            <UFormField label="ERPNext Item Code" class="md:col-span-2">
              <UInput v-model="row.erpnext_item_code" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Item Name" class="md:col-span-4">
              <UInput v-model="row.item_name" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Qty" class="md:col-span-1">
              <UInput
                v-model.number="row.qty"
                type="number"
                min="0.01"
                step="1"
                size="sm"
                class="w-full"
                @update:model-value="updateLineValue(row)"
              />
            </UFormField>
            <UFormField label="UOM" class="md:col-span-1">
              <UInput v-model="row.uom" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Valuation Rate (KES)" class="md:col-span-2">
              <UInput
                v-model.number="row.valuation_rate"
                type="number"
                min="0"
                step="100"
                size="sm"
                class="w-full"
                @update:model-value="updateLineValue(row)"
              />
            </UFormField>
            <div class="flex items-center justify-between gap-2 md:col-span-2">
              <div>
                <p class="text-[11px] text-muted">Line Value</p>
                <p class="text-sm font-bold text-highlighted">
                  {{ formatKes((Number(row.qty) || 0) * (Number(row.valuation_rate) || 0), header.currency) }}
                </p>
              </div>
              <UButton
                size="xs"
                color="error"
                variant="ghost"
                icon="i-lucide-trash-2"
                :aria-label="`Remove BOM row ${idx + 1}`"
                @click="removeComponentRow(row.line_id)"
              />
            </div>
          </div>

          <!-- Track Filter Lifecycle Toggle -->
          <div class="mt-3 flex flex-wrap items-center justify-between gap-3 border-t border-default pt-3">
            <div class="flex items-center gap-2 text-sm font-medium text-highlighted">
              <USwitch
                v-model="row.is_filter_consumable"
                label="Track Filter Lifecycle (Spawns FilterMediaUnit on Commission)"
              />
            </div>
            <UBadge
              v-if="row.is_filter_consumable"
              :color="row.head_type === 'AUTOMATIC' ? 'primary' : 'warning'"
              variant="subtle"
            >
              {{ formatAutoBackwashSchedule(row) }}
            </UBadge>
          </div>

          <!-- Expanded Filter Lifecycle & Automatic/Manual Backwash Head Config -->
          <div v-if="row.is_filter_consumable" class="mt-3 grid grid-cols-1 gap-3 rounded-md border border-primary/30 bg-default p-3 md:grid-cols-4">
            <UFormField label="Technology Type">
              <USelect
                v-model="row.technology_type"
                :items="TECHNOLOGY_TYPE_OPTIONS"
                value-key="value"
                label-key="label"
                size="sm"
                class="w-full"
              />
            </UFormField>
            <UFormField label="Rated Volume Capacity (m³)">
              <UInput v-model.number="row.rated_volume_capacity_m3" type="number" min="1" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Rated Contaminant Load (kg)">
              <UInput v-model.number="row.rated_contaminant_load" type="number" min="0" step="1" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Filter Head Type">
              <USelect
                v-model="row.head_type"
                :items="[
                  { label: 'AUTOMATIC Head (Timed/Metered)', value: 'AUTOMATIC' },
                  { label: 'MANUAL Head (Operator/Tech)', value: 'MANUAL' },
                ]"
                value-key="value"
                label-key="label"
                size="sm"
                class="w-full"
              />
            </UFormField>

            <!-- Automatic Head Schedule Settings -->
            <template v-if="row.head_type === 'AUTOMATIC'">
              <UFormField label="Auto Schedule Mode">
                <USelect
                  v-model="row.auto_schedule_mode"
                  :items="[
                    { label: 'DAILY', value: 'DAILY' },
                    { label: 'EVERY_N_DAYS', value: 'EVERY_N_DAYS' },
                  ]"
                  value-key="value"
                  label-key="label"
                  size="sm"
                  class="w-full"
                />
              </UFormField>
              <UFormField label="Interval (Days)">
                <UInput
                  v-model.number="row.auto_interval_days"
                  type="number"
                  min="1"
                  max="90"
                  :disabled="row.auto_schedule_mode === 'DAILY'"
                  size="sm"
                  class="w-full"
                />
              </UFormField>
              <UFormField label="Cycles per Interval">
                <UInput v-model.number="row.auto_cycles_per_interval" type="number" min="1" max="12" size="sm" class="w-full" />
              </UFormField>
              <UFormField label="Operator Head Verification Cadence">
                <USelect
                  v-model="row.operator_check_cadence"
                  :items="[
                    { label: 'WEEKLY (Every 7 days)', value: 'WEEKLY' },
                    { label: 'BI_WEEKLY (Every 14 days)', value: 'BI_WEEKLY' },
                  ]"
                  value-key="value"
                  label-key="label"
                  size="sm"
                  class="w-full"
                />
              </UFormField>
            </template>
            <template v-else>
              <UFormField label="Manual Backwash Trigger (m³)" class="md:col-span-2">
                <UInput v-model.number="row.backwash_volume_threshold_m3" type="number" min="1" size="sm" class="w-full" />
              </UFormField>
              <div class="flex items-center text-xs text-muted md:col-span-2">
                Manual head relies on camera-captured volume (m³) threshold and ΔP/turbidity alerts to prompt operator/technician backwash.
              </div>
            </template>
          </div>
        </div>
      </div>

      <!-- Assembly, Installation & Commissioning Cost Lines -->
      <div class="mt-6 border-t border-default pt-5">
        <div class="mb-3 flex items-center justify-between">
          <div>
            <h3 class="text-base font-semibold text-highlighted">Assembly, Installation & Commissioning Costs</h3>
            <p class="text-xs text-muted">Added on top of Components Subtotal to form the Total Asset Build Value.</p>
          </div>
          <UButton size="xs" variant="soft" icon="i-lucide-plus" @click="addAssemblyCostLine">
            Add Cost Line
          </UButton>
        </div>

        <div class="space-y-2">
          <div
            v-for="cost in assemblyCostLines"
            :key="cost.cost_id"
            class="grid grid-cols-1 gap-3 rounded-lg border border-default p-3 md:grid-cols-12 md:items-center"
          >
            <UInput v-model="cost.label" placeholder="Cost description" size="sm" class="md:col-span-4" />
            <USelect
              v-model="cost.category"
              :items="['Assembly_Labor', 'Installation', 'Commissioning', 'Transport_Site', 'Electrical_Plumbing']"
              size="sm"
              class="md:col-span-2"
            />
            <UInput v-model="cost.notes" placeholder="Notes (optional)" size="sm" class="md:col-span-3" />
            <UInput v-model.number="cost.amount" type="number" min="0" step="500" size="sm" class="md:col-span-2">
              <template #leading>
                <span class="text-xs text-dimmed">KES</span>
              </template>
            </UInput>
            <div class="flex justify-end md:col-span-1">
              <UButton size="xs" color="error" variant="ghost" icon="i-lucide-trash-2" @click="removeAssemblyCostLine(cost.cost_id)" />
            </div>
          </div>
        </div>

        <!-- Inline Valuation Roll-up Footer -->
        <div class="mt-4 flex flex-col items-end gap-1 rounded-lg bg-muted/30 p-4 text-sm">
          <div class="flex w-full max-w-sm justify-between">
            <span class="text-muted">Components Subtotal:</span>
            <span class="font-semibold">{{ formatKes(liveValuation.components_total_value, header.currency) }}</span>
          </div>
          <div class="flex w-full max-w-sm justify-between">
            <span class="text-muted">Assembly / Commissioning Costs:</span>
            <span class="font-semibold">{{ formatKes(liveValuation.assembly_and_commissioning_cost, header.currency) }}</span>
          </div>
          <div class="mt-1 flex w-full max-w-sm justify-between border-t border-default pt-2 text-base font-bold text-primary">
            <span>Total Asset Build Value:</span>
            <span>{{ formatKes(liveValuation.total_asset_build_value, header.currency) }}</span>
          </div>
        </div>
      </div>
    </UCard>

    <!-- SECTION 3: Technical Data Sheet Panel -->
    <UCard>
      <template #header>
        <div>
          <h2 class="text-lg font-semibold text-highlighted">3. Technical Data Sheet Panel</h2>
          <p class="text-xs text-muted">Synced to Technician Job Card Asset Data Sheet and Operator Reference Card.</p>
        </div>
      </template>

      <div class="grid grid-cols-1 gap-4 md:grid-cols-4">
        <UFormField label="Design Flow (m³/h)">
          <UInput v-model.number="dataSheet.design_flow_m3h" type="number" step="0.1" min="0" class="w-full" />
        </UFormField>
        <UFormField label="Recovery Rate (%)">
          <UInput v-model.number="dataSheet.recovery_rate_pct" type="number" step="1" min="0" max="100" class="w-full" />
        </UFormField>
        <UFormField label="Operating Pressure Target (bar)">
          <UInput v-model.number="dataSheet.operating_pressure_bar" type="number" step="0.1" min="0" class="w-full" />
        </UFormField>
        <UFormField label="Target Permeate TDS (ppm)">
          <UInput v-model.number="dataSheet.target_tds_ppm" type="number" step="1" min="0" class="w-full" />
        </UFormField>

        <UFormField label="Pump Specifications" class="md:col-span-2">
          <UInput v-model="dataSheet.pump_spec" placeholder="e.g., CNP CDL4-160 • 2.2 kW" class="w-full" />
        </UFormField>
        <UFormField label="Power Specifications" class="md:col-span-2">
          <UInput v-model="dataSheet.power_spec" placeholder="e.g., 415V 3-Phase / 50Hz" class="w-full" />
        </UFormField>
        <UFormField label="Spec Sheet PDF / Image (Stored in Backend Data Sheets Volume)" class="md:col-span-4">
          <div class="flex flex-col gap-2 sm:flex-row sm:items-center">
            <UInput
              v-model="dataSheet.spec_sheet_url"
              placeholder="Upload a PDF/image data sheet or paste a backend /api/ops/datasheets/... URL"
              class="w-full"
            />
            <input
              ref="datasheetInputRef"
              type="file"
              accept="application/pdf,image/jpeg,image/png,image/webp"
              class="hidden"
              @change="onDatasheetSelected"
            >
            <UButton
              variant="soft"
              icon="i-lucide-file-up"
              :loading="uploadingDatasheet"
              class="shrink-0"
              @click="datasheetInputRef?.click()"
            >
              Upload Data Sheet
            </UButton>
          </div>
          <div v-if="uploadedDatasheets.length > 0" class="mt-3 space-y-1.5 rounded-lg border border-default bg-muted/20 p-3">
            <p class="text-xs font-semibold uppercase tracking-wider text-muted">
              Uploaded Data Sheets for {{ header.asset_id }} ({{ uploadedDatasheets.length }})
            </p>
            <div
              v-for="ds in uploadedDatasheets"
              :key="ds.datasheet_id"
              class="flex flex-wrap items-center justify-between gap-2 rounded border border-default bg-default px-3 py-1.5 text-xs"
            >
              <div class="flex items-center gap-2">
                <UBadge color="info" variant="subtle" size="xs">
                  {{ ds.content_type === 'application/pdf' ? 'PDF' : 'IMAGE' }}
                </UBadge>
                <span class="font-medium text-highlighted">{{ ds.title || ds.filename }}</span>
                <span class="text-muted">{{ Math.max(1, Math.round((ds.file_size_bytes || 0) / 1024)) }} KB</span>
              </div>
              <a
                :href="ds.proxy_url || ds.content_url"
                target="_blank"
                rel="noopener"
                class="font-semibold text-primary hover:underline"
              >
                Open / Download
              </a>
            </div>
          </div>
        </UFormField>
      </div>

      <!-- Custom Key-Value Specs -->
      <div class="mt-4 border-t border-default pt-4">
        <p class="mb-2 text-xs font-semibold uppercase tracking-wider text-muted">Custom Key-Value Specifications</p>
        <div class="mb-3 flex flex-wrap gap-2">
          <UBadge
            v-for="(val, key) in dataSheet.custom_specs"
            :key="key"
            color="neutral"
            variant="subtle"
            class="gap-1.5 py-1"
          >
            <span><strong>{{ key }}:</strong> {{ val }}</span>
            <button type="button" class="text-error hover:underline" @click="removeCustomSpec(String(key))">×</button>
          </UBadge>
        </div>
        <div class="flex flex-wrap gap-2">
          <UInput v-model="customSpecKey" placeholder="Spec Name (e.g., UV Sterilizer)" size="sm" class="w-56" />
          <UInput v-model="customSpecValue" placeholder="Spec Value (e.g., 55W Quartz UV-C)" size="sm" class="w-72" />
          <UButton size="sm" variant="soft" @click="addCustomSpec">+ Add Spec</UButton>
        </div>
      </div>
    </UCard>

    <!-- SECTION 4: Operator Checklist Authoring Panel -->
    <UCard>
      <template #header>
        <div class="flex flex-col justify-between gap-3 md:flex-row md:items-center">
          <div>
            <h2 class="text-lg font-semibold text-highlighted">4. Operator Checklist Authoring Panel</h2>
            <p class="text-xs text-muted">
              Machine-specific daily/weekly checks synced to the QR-scoped Operator app (Chemical tank level thresholds, Camera m³ meter capture, Auto-head verification, and Visual/pressure checks).
            </p>
          </div>
          <div class="flex flex-wrap gap-2">
            <UButton size="xs" color="warning" variant="soft" icon="i-lucide-flask-conical" @click="addChecklistItem('CHEMICAL_TANK_LEVEL')">
              + Chemical Tank
            </UButton>
            <UButton size="xs" color="primary" variant="soft" icon="i-lucide-camera" @click="addChecklistItem('CAMERA_METER_CAPTURE')">
              + Camera m³ Meter
            </UButton>
            <UButton size="xs" color="info" variant="soft" icon="i-lucide-settings" @click="addChecklistItem('AUTO_HEAD_VERIFICATION')">
              + Auto-Head Check
            </UButton>
            <UButton size="xs" variant="soft" icon="i-lucide-gauge" @click="addChecklistItem('VISUAL_PRESSURE')">
              + Pressure / Visual
            </UButton>
            <UButton size="xs" variant="outline" icon="i-lucide-sparkles" @click="autoSyncHeadChecksFromBom">
              Auto-Add Head Checks
            </UButton>
          </div>
        </div>
      </template>

      <div class="space-y-3">
        <div
          v-for="item in operatorChecklist"
          :key="item.item_id"
          class="rounded-lg border border-default p-4"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <UBadge
                :color="
                  item.check_type === 'CHEMICAL_TANK_LEVEL'
                    ? 'warning'
                    : item.check_type === 'CAMERA_METER_CAPTURE'
                      ? 'primary'
                      : item.check_type === 'AUTO_HEAD_VERIFICATION'
                        ? 'info'
                        : 'neutral'
                "
                variant="subtle"
              >
                {{ item.check_type.replaceAll("_", " ") }}
              </UBadge>
              <USelect
                v-model="item.cadence"
                :items="['DAILY', 'WEEKLY', 'BI_WEEKLY', 'PER_SHIFT']"
                size="xs"
              />
              <div class="flex items-center gap-1.5 text-xs text-muted">
                <UCheckbox v-model="item.required" label="Required" />
              </div>
            </div>
            <UButton size="xs" color="error" variant="ghost" icon="i-lucide-trash-2" @click="removeChecklistItem(item.item_id)" />
          </div>

          <div class="mt-3 grid grid-cols-1 gap-3 md:grid-cols-2">
            <UFormField label="Checklist Title">
              <UInput v-model="item.title" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Operator Instructions">
              <UInput v-model="item.instructions" size="sm" class="w-full" />
            </UFormField>
          </div>

          <!-- Chemical Tank Specific Threshold Configuration -->
          <div
            v-if="item.check_type === 'CHEMICAL_TANK_LEVEL'"
            class="mt-3 grid grid-cols-1 gap-3 rounded-md border border-warning/40 bg-warning/5 p-3 md:grid-cols-3"
          >
            <UFormField label="Chemical Name">
              <UInput v-model="item.chemical_name" placeholder="e.g., RO Antiscalant" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Tank Capacity (Liters)">
              <UInput v-model.number="item.tank_capacity_liters" type="number" min="1" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Low-Level Alert Threshold (%)">
              <UInput v-model.number="item.low_level_alert_pct" type="number" min="1" max="95" size="sm" class="w-full" />
            </UFormField>
          </div>

          <!-- Numeric Range Targets for Pressure / Visual Checks -->
          <div
            v-else-if="item.check_type === 'VISUAL_PRESSURE'"
            class="mt-3 grid grid-cols-1 gap-3 md:grid-cols-3"
          >
            <UFormField label="Target Min">
              <UInput v-model.number="item.target_min" type="number" step="0.1" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Target Max">
              <UInput v-model.number="item.target_max" type="number" step="0.1" size="sm" class="w-full" />
            </UFormField>
            <UFormField label="Unit">
              <UInput v-model="item.unit_label" placeholder="bar, ppm, °C" size="sm" class="w-full" />
            </UFormField>
          </div>
        </div>
      </div>
    </UCard>

    <!-- SECTION 5: Commissioned Asset Result & Live Sync Preview -->
    <UCard v-if="commissionedResult" class="border-2 border-success/50 bg-success/5">
      <template #header>
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <UIcon name="i-lucide-check-circle-2" class="text-xl text-success" />
            <h2 class="text-lg font-bold text-highlighted">
              Asset Commissioned Successfully — {{ commissionedResult.build?.asset_id }}
            </h2>
          </div>
          <UBadge color="success" variant="solid">Status: Commissioned</UBadge>
        </div>
      </template>

      <div class="grid grid-cols-1 gap-4 md:grid-cols-3">
        <div class="rounded-lg border border-default bg-default p-3 text-sm">
          <p class="text-xs font-semibold uppercase tracking-wider text-muted">Authoritative Valuation & ERPNext</p>
          <p class="mt-2 font-bold text-primary">
            {{ formatKes(commissionedResult.valuation?.total_asset_build_value || 0, commissionedResult.valuation?.currency || 'KES') }}
          </p>
          <p class="mt-1 text-xs text-muted">BOM: <code>{{ commissionedResult.build?.erpnext_bom_id }}</code></p>
          <p class="text-xs text-muted">Stock Entry: <code>{{ commissionedResult.build?.erpnext_stock_entry_id }}</code></p>
          <p class="text-xs text-muted">ERPNext Asset: <code>{{ commissionedResult.build?.erpnext_asset_id }}</code></p>
        </div>

        <div class="rounded-lg border border-default bg-default p-3 text-sm">
          <p class="text-xs font-semibold uppercase tracking-wider text-muted">FilterMediaUnits Spawned ({{ commissionedResult.filter_units?.length || 0 }})</p>
          <ul class="mt-2 space-y-1.5 text-xs">
            <li v-for="fu in commissionedResult.filter_units" :key="fu.unit_id" class="flex flex-col">
              <span class="font-semibold text-highlighted">{{ fu.unit_id }} — {{ fu.unit_name }}</span>
              <span class="text-muted">{{ fu.technology_type }} • {{ fu.head_type }} {{ fu.auto_head_configured_schedule ? `(${fu.auto_head_configured_schedule})` : '' }}</span>
            </li>
          </ul>
        </div>

        <div class="rounded-lg border border-default bg-default p-3 text-sm">
          <div class="flex items-start justify-between gap-3">
            <div class="min-w-0 flex-1">
              <p class="text-xs font-semibold uppercase tracking-wider text-muted">QR Geofence &amp; Asset Chat Channel</p>
              <p class="mt-2 break-all text-xs">
                <strong>QR Token:</strong> <code>{{ commissionedResult.asset_qr_access?.qr_token_id }}</code>
              </p>
              <p class="text-xs text-muted">
                Geofence: {{ commissionedResult.asset_qr_access?.site_lat }}, {{ commissionedResult.asset_qr_access?.site_lng }} (±{{ commissionedResult.asset_qr_access?.geofence_radius_m }}m)
              </p>
              <div class="mt-2 flex flex-wrap gap-2">
                <UButton
                  size="xs"
                  color="primary"
                  variant="soft"
                  icon="i-lucide-printer"
                  :disabled="!commissionedResult.asset_qr_access?.qr_token_id && !commissionedResult.build?.qr_token_id"
                  @click="showCommissionedQrModal = true"
                >
                  Print / Download QR Sticker
                </UButton>
                <NuxtLink to="/products">
                  <UButton
                    size="xs"
                    color="neutral"
                    variant="outline"
                    icon="i-lucide-layers"
                  >
                    View in Asset Systems
                  </UButton>
                </NuxtLink>
              </div>
            </div>
            <button
              v-if="commissionedQrPreviewSvg"
              type="button"
              class="shrink-0 rounded-lg border border-default bg-white p-1.5 shadow-xs hover:border-primary transition cursor-pointer"
              title="Open Printable Machine QR Sticker"
              @click="showCommissionedQrModal = true"
              v-html="commissionedQrPreviewSvg"
            />
          </div>
          <p class="mt-2 text-xs">
            <strong>Chat Channel:</strong> <code>{{ commissionedResult.chat_channel?.channel_name }}</code>
          </p>
          <p class="mt-1 rounded bg-muted/40 p-2 text-xs text-highlighted">
            <strong>ENGINE_PROGRAM [ASSET_COMMISSIONED_CARD]:</strong><br />
            {{ commissionedResult.commissioned_card?.body_text }}
          </p>
        </div>
      </div>
    </UCard>

    <QrStickerModal
      v-model:open="showCommissionedQrModal"
      :asset-id="String(commissionedResult?.build?.asset_id || '')"
      :qr-token-id="String(commissionedResult?.asset_qr_access?.qr_token_id || commissionedResult?.build?.qr_token_id || '')"
      :site-name="String(commissionedResult?.build?.site_name || header.site_name || '')"
      :geofence-radius-m="Number(commissionedResult?.asset_qr_access?.geofence_radius_m || header.geofence_radius_m || 200)"
      :site-lat="typeof commissionedResult?.asset_qr_access?.site_lat === 'number' ? commissionedResult.asset_qr_access.site_lat : Number(header.site_lat)"
      :site-lng="typeof commissionedResult?.asset_qr_access?.site_lng === 'number' ? commissionedResult.asset_qr_access.site_lng : Number(header.site_lng)"
      :is-active="true"
      @geofence-updated="handleCommissionedGeofenceUpdated"
    />

    <!-- Save Template Modal -->
    <UModal v-model:open="showSaveTemplateModal">
      <template #content>
        <UCard>
          <template #header>
            <h3 class="font-semibold">Save Build Configuration as Reusable Template</h3>
          </template>
          <div class="space-y-3">
            <UFormField label="Template Name" required>
              <UInput v-model="templateForm.template_name" placeholder="e.g., 2000 LPH Industrial RO Skid" class="w-full" />
            </UFormField>
            <UFormField label="Description">
              <UTextarea v-model="templateForm.description" placeholder="Short summary of capacity, filter heads & checklist..." class="w-full" />
            </UFormField>
          </div>
          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showSaveTemplateModal = false">Cancel</UButton>
              <UButton :loading="savingTemplate" :disabled="!templateForm.template_name.trim()" @click="saveCurrentAsTemplate">Save Template</UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- Load Template Modal -->
    <UModal v-model:open="showLoadTemplateModal">
      <template #content>
        <UCard>
          <template #header>
            <h3 class="font-semibold">Load System Build Template</h3>
          </template>
          <div class="space-y-3">
            <div
              v-for="tpl in templates"
              :key="tpl.template_id"
              class="flex items-start justify-between gap-3 rounded-lg border border-default p-3"
            >
              <div>
                <p class="font-semibold text-highlighted">{{ tpl.template_name }}</p>
                <p class="text-xs text-muted">{{ tpl.system_type }} • {{ tpl.components.length }} BOM items • {{ tpl.operator_checklist.length }} checklist items</p>
                <p class="mt-1 text-xs text-dimmed">{{ tpl.description }}</p>
              </div>
              <UButton size="xs" @click="loadTemplate(tpl)">Load</UButton>
            </div>
          </div>
        </UCard>
      </template>
    </UModal>

    <div
      v-if="toastMessage"
      class="fixed right-6 bottom-6 z-50 rounded-lg bg-primary px-4 py-3 text-sm font-semibold text-white shadow-lg"
    >
      {{ toastMessage }}
    </div>
  </div>
</template>
