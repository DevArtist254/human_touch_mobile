<script setup lang="ts">
import { renderQrCodeSvg } from "~/utils/qrCodeSvg";

const open = defineModel<boolean>("open", { default: false });

const props = withDefaults(
  defineProps<{
    assetId: string;
    qrTokenId: string;
    siteName?: string;
    geofenceRadiusM?: number;
    siteLat?: number | null;
    siteLng?: number | null;
    isActive?: boolean;
  }>(),
  {
    siteName: "",
    geofenceRadiusM: 200,
    siteLat: null,
    siteLng: null,
    isActive: true,
  },
);

const emit = defineEmits<{
  (
    e: "geofenceUpdated",
    payload: {
      asset_id: string;
      site_lat: number;
      site_lng: number;
      geofence_radius_m: number;
      site_name?: string;
    },
  ): void;
}>();

const copied = ref(false);
const editingGeofence = ref(false);
const savingGeofence = ref(false);
const locatingBrowserGps = ref(false);
const geofenceError = ref("");
const geofenceSuccess = ref("");

const currentLat = ref<number | null>(typeof props.siteLat === "number" ? props.siteLat : null);
const currentLng = ref<number | null>(typeof props.siteLng === "number" ? props.siteLng : null);
const currentRadius = ref<number>(Number(props.geofenceRadiusM) || 200);

const editLat = ref<string>(typeof props.siteLat === "number" ? String(props.siteLat) : "");
const editLng = ref<string>(typeof props.siteLng === "number" ? String(props.siteLng) : "");
const editRadius = ref<number>(Number(props.geofenceRadiusM) || 200);

watch(
  () => [open.value, props.assetId, props.siteLat, props.siteLng, props.geofenceRadiusM] as const,
  ([isOpen, , lat, lng, radius]) => {
    currentLat.value = typeof lat === "number" && Number.isFinite(lat) ? lat : null;
    currentLng.value = typeof lng === "number" && Number.isFinite(lng) ? lng : null;
    currentRadius.value = Number(radius) || 200;
    editLat.value = currentLat.value !== null ? String(currentLat.value) : "";
    editLng.value = currentLng.value !== null ? String(currentLng.value) : "";
    editRadius.value = currentRadius.value;
    if (isOpen) {
      editingGeofence.value = false;
      geofenceError.value = "";
      geofenceSuccess.value = "";
    }
  },
);

const qrPayload = computed(() => {
  const asset = props.assetId.trim();
  const token = props.qrTokenId.trim();
  if (!asset && !token) return "";
  return `${asset}|${token}`;
});

const qrSvgMarkup = computed(() => {
  if (!qrPayload.value) return "";
  try {
    return renderQrCodeSvg(qrPayload.value, { size: 224, margin: 4 });
  } catch {
    return "";
  }
});

const geofenceSummary = computed(() => {
  const radius = Number(currentRadius.value) || 200;
  if (typeof currentLat.value === "number" && typeof currentLng.value === "number") {
    return `${currentLat.value.toFixed(5)}, ${currentLng.value.toFixed(5)} (±${radius}m)`;
  }
  return `Geofence radius ±${radius}m`;
});

function applyMukuruPreset() {
  editLat.value = "-1.3028";
  editLng.value = "36.8843";
  if (editRadius.value < 250) editRadius.value = 300;
  geofenceError.value = "";
}

function captureBrowserGps() {
  geofenceError.value = "";
  if (typeof navigator === "undefined" || !navigator.geolocation) {
    geofenceError.value = "Browser GPS is unavailable on this device. Enter coordinates manually.";
    return;
  }
  locatingBrowserGps.value = true;
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      locatingBrowserGps.value = false;
      editLat.value = pos.coords.latitude.toFixed(5);
      editLng.value = pos.coords.longitude.toFixed(5);
      if (Number.isFinite(pos.coords.accuracy) && pos.coords.accuracy > editRadius.value) {
        editRadius.value = Math.min(2000, Math.max(200, Math.ceil(pos.coords.accuracy + 100)));
      }
    },
    (err) => {
      locatingBrowserGps.value = false;
      geofenceError.value = err?.message || "Unable to read browser GPS. Check browser location permissions.";
    },
    { enableHighAccuracy: true, timeout: 10000, maximumAge: 0 },
  );
}

async function saveSiteGeofence() {
  if (!props.assetId.trim()) return;
  geofenceError.value = "";
  geofenceSuccess.value = "";

  const lat = Number(editLat.value);
  const lng = Number(editLng.value);
  const radius = Number(editRadius.value) || 200;

  if (!Number.isFinite(lat) || lat < -90 || lat > 90) {
    geofenceError.value = "Enter a valid latitude between -90 and 90 (e.g. -1.3028).";
    return;
  }
  if (!Number.isFinite(lng) || lng < -180 || lng > 180) {
    geofenceError.value = "Enter a valid longitude between -180 and 180 (e.g. 36.8843).";
    return;
  }
  if (!Number.isFinite(radius) || radius < 25 || radius > 5000) {
    geofenceError.value = "Radius must be between 25m and 5000m.";
    return;
  }

  savingGeofence.value = true;
  try {
    await $fetch(`/api/assets/${encodeURIComponent(props.assetId.trim())}/geofence`, {
      method: "PATCH",
      body: {
        site_lat: lat,
        site_lng: lng,
        geofence_radius_m: radius,
        site_name: props.siteName || undefined,
      },
    });
    currentLat.value = lat;
    currentLng.value = lng;
    currentRadius.value = radius;
    editingGeofence.value = false;
    geofenceSuccess.value = `Updated site GPS to ${lat.toFixed(5)}, ${lng.toFixed(5)} (±${radius}m). Operators at this location can now sign in.`;
    emit("geofenceUpdated", {
      asset_id: props.assetId.trim(),
      site_lat: lat,
      site_lng: lng,
      geofence_radius_m: radius,
      site_name: props.siteName || undefined,
    });
  } catch (err: any) {
    geofenceError.value =
      err?.data?.statusMessage ||
      err?.data?.message ||
      err?.message ||
      "Failed to update site GPS coordinates.";
  } finally {
    savingGeofence.value = false;
  }
}

async function copyPayload() {
  if (!qrPayload.value || typeof navigator === "undefined" || !navigator.clipboard) return;
  try {
    await navigator.clipboard.writeText(qrPayload.value);
    copied.value = true;
    setTimeout(() => {
      copied.value = false;
    }, 2200);
  } catch {
    // Ignore clipboard rejection in restricted contexts
  }
}

function escapeXml(value: string): string {
  return value
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&apos;");
}

function buildPrintableStickerSvg(): string {
  const innerQr = renderQrCodeSvg(qrPayload.value, { size: 320, margin: 3 });
  const qrMatch = innerQr.match(/viewBox="([^"]+)"[\s\S]*?<path d="([^"]+)"/);
  const qrViewBox = qrMatch?.[1] || "0 0 37 37";
  const qrPath = qrMatch?.[2] || "";
  const qrModules = Number(qrViewBox.split(" ")[2]) || 37;
  const qrScale = 320 / qrModules;

  const safeAsset = escapeXml(props.assetId || "UNSPECIFIED");
  const safeSite = escapeXml(props.siteName || props.assetId || "Purveyor Site");
  const safeToken = escapeXml(props.qrTokenId || "");
  const safeGeo = escapeXml(geofenceSummary.value);

  return `<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" width="440" height="560" viewBox="0 0 440 560">
  <rect width="440" height="560" rx="18" fill="#FFFFFF" stroke="#0B9FD8" stroke-width="4"/>
  <rect x="0" y="0" width="440" height="74" rx="16" fill="#0B9FD8"/>
  <rect x="0" y="54" width="440" height="20" fill="#0B9FD8"/>
  <text x="220" y="34" text-anchor="middle" font-family="system-ui, -apple-system, sans-serif" font-size="18" font-weight="800" fill="#FFFFFF">PURVEYOR MACHINE ACCESS QR</text>
  <text x="220" y="56" text-anchor="middle" font-family="system-ui, -apple-system, sans-serif" font-size="12" font-weight="600" fill="#E0F7FF">Scan with Purveyor Android App → Operator Sign-In</text>

  <rect x="52" y="92" width="336" height="336" rx="12" fill="#FFFFFF" stroke="#E5E7EB" stroke-width="2"/>
  <g transform="translate(60, 100) scale(${qrScale.toFixed(6)})" shape-rendering="crispEdges">
    <path d="${qrPath}" fill="#111827"/>
  </g>

  <text x="220" y="458" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, monospace" font-size="20" font-weight="800" fill="#111827">${safeAsset}</text>
  <text x="220" y="482" text-anchor="middle" font-family="system-ui, -apple-system, sans-serif" font-size="13" font-weight="600" fill="#374151">${safeSite}</text>
  <text x="220" y="504" text-anchor="middle" font-family="ui-monospace, SFMono-Regular, monospace" font-size="10.5" fill="#6B7280">${safeToken}</text>
  <text x="220" y="528" text-anchor="middle" font-family="system-ui, -apple-system, sans-serif" font-size="11" fill="#0B9FD8">${safeGeo} · Authorized OTP Required</text>
</svg>`;
}

function downloadSvg() {
  if (!qrPayload.value || typeof document === "undefined") return;
  const svg = buildPrintableStickerSvg();
  const blob = new Blob([svg], { type: "image/svg+xml;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = `purveyor-qr-${props.assetId.toLowerCase().replace(/[^a-z0-9_-]+/g, "-")}.svg`;
  a.click();
  URL.revokeObjectURL(url);
}

function downloadPng() {
  if (!qrPayload.value || typeof document === "undefined") return;
  const svg = buildPrintableStickerSvg();
  const svgBlob = new Blob([svg], { type: "image/svg+xml;charset=utf-8" });
  const url = URL.createObjectURL(svgBlob);
  const img = new Image();
  img.onload = () => {
    const canvas = document.createElement("canvas");
    canvas.width = 880;
    canvas.height = 1120;
    const ctx = canvas.getContext("2d");
    if (ctx) {
      ctx.fillStyle = "#FFFFFF";
      ctx.fillRect(0, 0, canvas.width, canvas.height);
      ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
      const pngUrl = canvas.toDataURL("image/png");
      const a = document.createElement("a");
      a.href = pngUrl;
      a.download = `purveyor-qr-${props.assetId.toLowerCase().replace(/[^a-z0-9_-]+/g, "-")}.png`;
      a.click();
    }
    URL.revokeObjectURL(url);
  };
  img.onerror = () => {
    URL.revokeObjectURL(url);
  };
  img.src = url;
}

function printSticker() {
  if (!qrPayload.value || typeof window === "undefined") return;
  const svg = buildPrintableStickerSvg();
  const win = window.open("", "_blank", "width=540,height=720");
  if (!win) return;
  win.document.open();
  win.document.write(`<!DOCTYPE html>
<html>
  <head>
    <meta charset="utf-8" />
    <title>Purveyor Machine QR Sticker — ${escapeXml(props.assetId)}</title>
    <style>
      @page { size: auto; margin: 12mm; }
      body {
        margin: 0;
        padding: 24px;
        display: flex;
        align-items: center;
        justify-content: center;
        background: #f8fafc;
        font-family: system-ui, -apple-system, sans-serif;
      }
      .sheet {
        background: #ffffff;
        padding: 12px;
        border-radius: 16px;
        box-shadow: 0 4px 20px rgba(0, 0, 0, 0.08);
      }
      @media print {
        body { background: #ffffff; padding: 0; }
        .sheet { box-shadow: none; padding: 0; }
      }
    </style>
  </head>
  <body>
    <div class="sheet">${svg}</div>
    <script>
      window.onload = function () {
        setTimeout(function () { window.print(); }, 150);
      };
    <\/script>
  </body>
</html>`);
  win.document.close();
}
</script>

<template>
  <UModal v-model:open="open">
    <template #content>
      <UCard>
        <template #header>
          <div class="flex items-center justify-between gap-2">
            <div>
              <h3 class="text-base font-semibold text-highlighted">Machine QR Access Sticker</h3>
              <p class="text-xs text-muted">
                Mount this sticker on the equipment panel for on-site Operator &amp; Client Signer OTP login.
              </p>
            </div>
            <UBadge :color="isActive ? 'success' : 'error'" variant="soft">
              {{ isActive ? "Active QR" : "Revoked" }}
            </UBadge>
          </div>
        </template>

        <div class="flex flex-col items-center gap-4">
          <div class="w-full max-w-[320px] overflow-hidden rounded-xl border-2 border-primary/50 bg-white text-center shadow-sm">
            <div class="bg-primary px-4 py-2.5 text-white">
              <p class="text-xs font-extrabold uppercase tracking-wider">Purveyor Machine Access QR</p>
              <p class="text-[11px] opacity-90">Scan in Android App → Operator Sign-In</p>
            </div>

            <div class="flex justify-center bg-white p-4">
              <div
                v-if="qrSvgMarkup"
                class="rounded-lg border border-slate-200 bg-white p-2"
                v-html="qrSvgMarkup"
              />
              <p v-else class="py-10 text-xs text-slate-500">QR payload unavailable.</p>
            </div>

            <div class="border-t border-slate-100 bg-slate-50 px-4 py-3 text-slate-900">
              <p class="font-mono text-base font-bold">{{ assetId }}</p>
              <p v-if="siteName" class="text-xs font-medium text-slate-600">{{ siteName }}</p>
              <p class="mt-1 break-all font-mono text-[11px] text-slate-500">{{ qrTokenId }}</p>
              <p class="mt-1 text-[11px] font-medium text-sky-700">{{ geofenceSummary }}</p>
            </div>
          </div>

          <UAlert
            v-if="geofenceSuccess"
            color="success"
            variant="soft"
            icon="i-lucide-map-pin-check"
            :description="geofenceSuccess"
            class="w-full"
          />

          <div class="w-full rounded-lg border border-default bg-elevated/40 p-3 space-y-2.5">
            <div class="flex items-center justify-between gap-2">
              <span class="text-[11px] font-semibold uppercase tracking-wider text-muted">
                Registered Site Geofence
              </span>
              <UButton
                size="xs"
                :variant="editingGeofence ? 'ghost' : 'soft'"
                color="primary"
                icon="i-lucide-map-pin"
                @click="editingGeofence = !editingGeofence"
              >
                {{ editingGeofence ? "Cancel Edit" : "Edit Site GPS" }}
              </UButton>
            </div>

            <p v-if="!editingGeofence" class="text-xs text-highlighted font-mono">
              {{ geofenceSummary }}
            </p>

            <div v-else class="space-y-2.5 pt-1">
              <div class="flex flex-wrap gap-1.5">
                <UButton
                  size="xs"
                  variant="soft"
                  color="info"
                  icon="i-lucide-locate-fixed"
                  :loading="locatingBrowserGps"
                  @click="captureBrowserGps"
                >
                  Use My Current GPS
                </UButton>
                <UButton
                  size="xs"
                  variant="soft"
                  color="neutral"
                  icon="i-lucide-navigation"
                  @click="applyMukuruPreset"
                >
                  Mukuru Kwa Njenga (-1.3028, 36.8843)
                </UButton>
              </div>

              <div class="grid grid-cols-3 gap-2">
                <div>
                  <label class="mb-1 block text-[11px] font-medium text-toned">Latitude</label>
                  <UInput v-model="editLat" type="number" step="0.00001" placeholder="-1.3028" size="sm" class="w-full" />
                </div>
                <div>
                  <label class="mb-1 block text-[11px] font-medium text-toned">Longitude</label>
                  <UInput v-model="editLng" type="number" step="0.00001" placeholder="36.8843" size="sm" class="w-full" />
                </div>
                <div>
                  <label class="mb-1 block text-[11px] font-medium text-toned">Radius (m)</label>
                  <UInput v-model.number="editRadius" type="number" min="25" max="5000" size="sm" class="w-full" />
                </div>
              </div>

              <p v-if="geofenceError" class="text-xs text-error">
                {{ geofenceError }}
              </p>

              <div class="flex justify-end">
                <UButton
                  size="xs"
                  color="primary"
                  icon="i-lucide-save"
                  :loading="savingGeofence"
                  @click="saveSiteGeofence"
                >
                  Save Site GPS
                </UButton>
              </div>
            </div>
          </div>

          <div class="w-full rounded-lg border border-default bg-elevated/40 p-2.5">
            <div class="flex items-center justify-between gap-2">
              <span class="text-[11px] font-semibold uppercase tracking-wider text-muted">
                Encoded QR Payload
              </span>
              <UButton
                size="xs"
                variant="ghost"
                :icon="copied ? 'i-lucide-check' : 'i-lucide-copy'"
                @click="copyPayload"
              >
                {{ copied ? "Copied" : "Copy" }}
              </UButton>
            </div>
            <code class="mt-1 block break-all font-mono text-xs text-highlighted">{{ qrPayload }}</code>
          </div>
        </div>

        <template #footer>
          <div class="flex flex-wrap items-center justify-between gap-2">
            <div class="flex flex-wrap gap-2">
              <UButton
                size="sm"
                variant="soft"
                color="neutral"
                icon="i-lucide-download"
                :disabled="!qrSvgMarkup"
                @click="downloadSvg"
              >
                SVG
              </UButton>
              <UButton
                size="sm"
                variant="soft"
                color="neutral"
                icon="i-lucide-image"
                :disabled="!qrSvgMarkup"
                @click="downloadPng"
              >
                PNG
              </UButton>
              <UButton
                size="sm"
                color="primary"
                icon="i-lucide-printer"
                :disabled="!qrSvgMarkup"
                @click="printSticker"
              >
                Print Sticker
              </UButton>
            </div>
            <UButton size="sm" variant="ghost" @click="open = false">Close</UButton>
          </div>
        </template>
      </UCard>
    </template>
  </UModal>
</template>
