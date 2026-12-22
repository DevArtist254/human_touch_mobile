<script setup lang="ts">
import {
  buildSeedUserGovernanceDirectory,
  formatDeviceStatusLabel,
  formatRoleLabel,
  recomputeGovernanceSummary,
  type BoundDeviceRow,
  type DeviceStatusType,
  type QrContactRole,
  type QrSiteContactRow,
  type StaffAccountRow,
  type StaffRole,
  type UserGovernanceDirectoryResponse,
  type UsersGovernanceTab,
} from "~/utils/userAccessGovernance";
import { resolveDashboardPhotoUrl } from "~/utils/photoUrls";

definePageMeta({
  title: "Users & Access",
});

const { data, pending, refresh } = await useFetch<UserGovernanceDirectoryResponse>("/api/users", {
  key: "users-governance-directory",
});

const accounts = ref<StaffAccountRow[]>([]);
const devices = ref<BoundDeviceRow[]>([]);
const qrContacts = ref<QrSiteContactRow[]>([]);
const securityFlags30d = ref(0);
const dataSource = ref<"live" | "seed_fallback">("seed_fallback");

watchEffect(() => {
  const payload = data.value ?? buildSeedUserGovernanceDirectory();
  accounts.value = [...(payload.accounts ?? [])];
  devices.value = [...(payload.devices ?? [])];
  qrContacts.value = [...(payload.qr_contacts ?? [])];
  securityFlags30d.value = Number(payload.summary?.security_flags_30d ?? 0);
  dataSource.value = payload.data_source ?? "seed_fallback";
});

const summary = computed(() =>
  recomputeGovernanceSummary(
    accounts.value,
    devices.value,
    qrContacts.value,
    securityFlags30d.value,
  ),
);

const activeTab = ref<UsersGovernanceTab>("accounts");
const searchQuery = ref("");
const roleFilter = ref("All");
const statusFilter = ref("All");

const actionPending = ref(false);
const bannerMessage = ref("");
const bannerError = ref("");

function showSuccess(msg: string) {
  bannerError.value = "";
  bannerMessage.value = msg;
  setTimeout(() => {
    if (bannerMessage.value === msg) bannerMessage.value = "";
  }, 4500);
}

function showError(msg: string) {
  bannerMessage.value = "";
  bannerError.value = msg;
}

function switchTab(tab: UsersGovernanceTab) {
  activeTab.value = tab;
  searchQuery.value = "";
  roleFilter.value = "All";
  statusFilter.value = "All";
}

function openAssetChannel(channelHandle: string) {
  navigateTo({
    path: "/operations",
    query: { channel: channelHandle },
  });
}

// --- Filtered rows per tab ---
const filteredAccounts = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  return accounts.value.filter((acc) => {
    const matchesSearch =
      !q ||
      `${acc.full_name} ${acc.username} ${acc.technician_id} ${acc.primary_device_id ?? ""} ${acc.primary_device_label ?? ""}`
        .toLowerCase()
        .includes(q);
    const matchesRole = roleFilter.value === "All" || acc.role === roleFilter.value;
    const matchesStatus = statusFilter.value === "All" || acc.status === statusFilter.value;
    return matchesSearch && matchesRole && matchesStatus;
  });
});

const filteredDevices = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  return devices.value.filter((dev) => {
    const matchesSearch =
      !q ||
      `${dev.device_id} ${dev.device_label} ${dev.technician_name} ${dev.technician_username}`
        .toLowerCase()
        .includes(q);
    const matchesStatus = statusFilter.value === "All" || dev.status === statusFilter.value;
    return matchesSearch && matchesStatus;
  });
});

const filteredQrContacts = computed(() => {
  const q = searchQuery.value.trim().toLowerCase();
  return qrContacts.value.filter((c) => {
    const matchesSearch =
      !q ||
      `${c.contact_name} ${c.phone ?? ""} ${c.email ?? ""} ${c.asset_id} ${c.site_name} ${c.qr_token_id}`
        .toLowerCase()
        .includes(q);
    const matchesRole = roleFilter.value === "All" || c.role === roleFilter.value;
    const matchesStatus = statusFilter.value === "All" || c.status === statusFilter.value;
    return matchesSearch && matchesRole && matchesStatus;
  });
});

// --- Filter dropdown options ---
const staffRoleFilterItems = [
  { label: "All Roles", value: "All" },
  { label: "Technician", value: "Technician" },
  { label: "Inventory Manager", value: "Inventory_Manager" },
  { label: "Admin", value: "Admin" },
];

const accountStatusFilterItems = [
  { label: "All Statuses", value: "All" },
  { label: "Active", value: "Active" },
  { label: "Suspended", value: "Suspended" },
];

const deviceStatusFilterItems = [
  { label: "All MDM Statuses", value: "All" },
  { label: "Pending Approval", value: "Pending_Approval" },
  { label: "Active", value: "Active" },
  { label: "Revoked", value: "Revoked" },
  { label: "Lost / Stolen", value: "Lost_Stolen" },
];

const qrRoleFilterItems = [
  { label: "All QR Roles", value: "All" },
  { label: "Operator", value: "Operator" },
  { label: "Client Signer", value: "Client_Signer" },
];

const qrStatusFilterItems = [
  { label: "All QR Statuses", value: "All" },
  { label: "Active", value: "Active" },
  { label: "Revoked", value: "Revoked" },
];

function deviceStatusColor(status: string) {
  if (status === "Active") return "success";
  if (status === "Pending_Approval") return "warning";
  if (status === "Revoked" || status === "Lost_Stolen") return "error";
  return "neutral";
}

function roleBadgeColor(role: string) {
  if (role === "Admin") return "primary";
  if (role === "Inventory_Manager") return "info";
  if (role === "Client_Signer") return "warning";
  return "neutral";
}

function formatDateShort(iso?: string | null): string {
  if (!iso) return "—";
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return iso.slice(0, 10);
  return parsed.toLocaleDateString("en-KE", {
    day: "2-digit",
    month: "short",
    year: "numeric",
  });
}

// --- Modal 1: Create / Edit Staff Account ---
const showAccountModal = ref(false);
const editingAccountId = ref<string | null>(null);
const accountPhotoInputRef = ref<HTMLInputElement | null>(null);
const uploadingAccountPhoto = ref(false);
const accountForm = reactive({
  full_name: "",
  username: "",
  password: "",
  role: "Technician" as StaffRole,
  profile_photo_url: "",
  clear_profile_photo: false,
  bind_device: false,
  device_id: "",
  device_label: "",
  auto_approve_device: false,
});

function getInitials(name: string): string {
  const parts = String(name || "")
    .trim()
    .split(/\s+/)
    .filter(Boolean);
  if (parts.length === 0) return "PU";
  if (parts.length === 1) return parts[0]!.slice(0, 2).toUpperCase();
  return `${parts[0]![0] || ""}${parts[parts.length - 1]![0] || ""}`.toUpperCase();
}

async function onAccountPhotoSelected(event: Event) {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0];
  if (!file) return;
  uploadingAccountPhoto.value = true;
  try {
    const ownerRef =
      editingAccountId.value ||
      (accountForm.username.trim() ? `user-${accountForm.username.trim().toLowerCase()}` : "user-profile");
    const formData = new FormData();
    formData.append("asset_id", ownerRef);
    formData.append("category", "user_profile");
    formData.append("file", file, file.name);
    const res = await $fetch<Record<string, any>>("/api/photos/upload", {
      method: "POST",
      body: formData,
    });
    accountForm.profile_photo_url = String(res?.content_url || res?.proxy_url || "");
    accountForm.clear_profile_photo = false;
    showSuccess(`Uploaded profile photo (${file.name})`);
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.data?.message || err?.message || "Failed to upload profile photo");
  } finally {
    uploadingAccountPhoto.value = false;
    if (input) input.value = "";
  }
}

function removeAccountPhoto() {
  accountForm.profile_photo_url = "";
  accountForm.clear_profile_photo = true;
}

function openCreateAccount() {
  editingAccountId.value = null;
  Object.assign(accountForm, {
    full_name: "",
    username: "",
    password: "",
    role: "Technician",
    profile_photo_url: "",
    clear_profile_photo: false,
    bind_device: false,
    device_id: "",
    device_label: "",
    auto_approve_device: false,
  });
  showAccountModal.value = true;
}

function openEditAccount(acc: StaffAccountRow) {
  editingAccountId.value = acc.technician_id;
  Object.assign(accountForm, {
    full_name: acc.full_name,
    username: acc.username,
    password: "",
    role: (acc.role as StaffRole) || "Technician",
    profile_photo_url: acc.profile_photo_url || "",
    clear_profile_photo: false,
    bind_device: false,
    device_id: "",
    device_label: "",
    auto_approve_device: false,
  });
  showAccountModal.value = true;
}

async function submitAccountForm() {
  if (!accountForm.full_name.trim()) return;
  actionPending.value = true;
  try {
    if (editingAccountId.value) {
      const payload: Record<string, any> = {
        full_name: accountForm.full_name.trim(),
        role: accountForm.role,
      };
      if (accountForm.clear_profile_photo) {
        payload.clear_profile_photo = true;
      } else if (accountForm.profile_photo_url.trim()) {
        payload.profile_photo_url = accountForm.profile_photo_url.trim();
      }
      if (accountForm.password.trim()) {
        payload.password = accountForm.password.trim();
      }
      const res = await $fetch<Record<string, any>>(
        `/api/users/${encodeURIComponent(editingAccountId.value)}`,
        { method: "PATCH", body: payload },
      );
      if (res.persisted) {
        await refresh();
      } else {
        const target = accounts.value.find((a) => a.technician_id === editingAccountId.value);
        if (target) {
          target.full_name = payload.full_name;
          target.role = payload.role;
          target.profile_photo_url = accountForm.clear_profile_photo
            ? null
            : accountForm.profile_photo_url.trim() || target.profile_photo_url || null;
        }
      }
      showAccountModal.value = false;
      showSuccess(`Updated account ${accountForm.full_name.trim()}`);
    } else {
      if (!accountForm.username.trim() || accountForm.password.trim().length < 6) {
        showError("Username and a password of at least 6 characters are required.");
        return;
      }
      const payload: Record<string, any> = {
        username: accountForm.username.trim().toLowerCase(),
        full_name: accountForm.full_name.trim(),
        password: accountForm.password.trim(),
        role: accountForm.role,
      };
      if (accountForm.profile_photo_url.trim()) {
        payload.profile_photo_url = accountForm.profile_photo_url.trim();
      }
      if (accountForm.bind_device && accountForm.device_id.trim()) {
        payload.device_id = accountForm.device_id.trim();
        payload.device_label =
          accountForm.device_label.trim() || `${accountForm.full_name.trim()} Android`;
        payload.auto_approve_device = accountForm.auto_approve_device;
      }
      const res = await $fetch<Record<string, any>>("/api/users", {
        method: "POST",
        body: payload,
      });
      if (res.persisted) {
        await refresh();
      } else {
        const tid = res.account?.technician_id || `tech-${Date.now()}`;
        const dev = res.device;
        accounts.value.unshift({
          technician_id: tid,
          username: payload.username,
          full_name: payload.full_name,
          role: payload.role,
          profile_photo_url: payload.profile_photo_url ?? null,
          is_active: true,
          status: "Active",
          created_at: new Date().toISOString(),
          devices_count: dev ? 1 : 0,
          primary_device_id: dev?.device_id ?? null,
          primary_device_label: dev?.device_label ?? null,
          primary_device_status: dev?.status ?? "Unbound",
          active_job_cards_count: 0,
          active_sessions_count: 0,
        });
        if (dev) {
          devices.value.unshift({
            device_id: dev.device_id,
            device_label: dev.device_label,
            assigned_technician: tid,
            technician_name: payload.full_name,
            technician_username: payload.username,
            platform: "Android",
            app_version: "2.4.1",
            status: dev.status,
            registered_at: new Date().toISOString(),
            revoked_at: null,
            revoked_reason: null,
            last_seen_at: null,
            last_lat: null,
            last_lng: null,
          });
        }
      }
      showAccountModal.value = false;
      showSuccess(`Provisioned account @${payload.username} (${formatRoleLabel(payload.role)})`);
    }
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.data?.message || err?.message || "Account operation failed");
  } finally {
    actionPending.value = false;
  }
}

async function toggleAccountActive(acc: StaffAccountRow) {
  const nextActive = !acc.is_active;
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>(
      `/api/users/${encodeURIComponent(acc.technician_id)}`,
      { method: "PATCH", body: { is_active: nextActive } },
    );
    if (res.persisted) {
      await refresh();
    } else {
      acc.is_active = nextActive;
      acc.status = nextActive ? "Active" : "Suspended";
      if (!nextActive) acc.active_sessions_count = 0;
    }
    const revokedNote =
      !nextActive && Number(res.revoked_sessions || 0) > 0
        ? ` (${res.revoked_sessions} active session(s) revoked)`
        : "";
    showSuccess(
      nextActive
        ? `Reactivated ${acc.full_name}`
        : `Suspended ${acc.full_name}${revokedNote}`,
    );
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to update account status");
  } finally {
    actionPending.value = false;
  }
}

// --- Modal 2: Register Android Device ---
const showRegisterDeviceModal = ref(false);
const deviceForm = reactive({
  assigned_technician: "",
  device_id: "",
  device_label: "",
  app_version: "2.4.1",
  auto_approve: false,
});

function openRegisterDevice(acc?: StaffAccountRow) {
  deviceForm.assigned_technician = acc?.technician_id || accounts.value[0]?.technician_id || "";
  deviceForm.device_id = "";
  deviceForm.device_label = acc ? `${acc.full_name} Android` : "";
  deviceForm.app_version = "2.4.1";
  deviceForm.auto_approve = false;
  showRegisterDeviceModal.value = true;
}

async function submitRegisterDevice() {
  if (!deviceForm.assigned_technician || !deviceForm.device_id.trim() || !deviceForm.device_label.trim()) {
    return;
  }
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/devices", {
      method: "POST",
      body: {
        action: "register",
        assigned_technician: deviceForm.assigned_technician,
        device_id: deviceForm.device_id.trim(),
        device_label: deviceForm.device_label.trim(),
        app_version: deviceForm.app_version.trim() || "2.4.1",
        auto_approve: deviceForm.auto_approve,
      },
    });
    if (res.persisted) {
      await refresh();
    } else {
      const owner = accounts.value.find((a) => a.technician_id === deviceForm.assigned_technician);
      const nextStatus: DeviceStatusType = deviceForm.auto_approve ? "Active" : "Pending_Approval";
      devices.value.unshift({
        device_id: deviceForm.device_id.trim(),
        device_label: deviceForm.device_label.trim(),
        assigned_technician: deviceForm.assigned_technician,
        technician_name: owner?.full_name || deviceForm.assigned_technician,
        technician_username: owner?.username || deviceForm.assigned_technician,
        platform: "Android",
        app_version: deviceForm.app_version.trim() || "2.4.1",
        status: nextStatus,
        registered_at: new Date().toISOString(),
        revoked_at: null,
        revoked_reason: null,
        last_seen_at: null,
        last_lat: null,
        last_lng: null,
      });
      if (owner) {
        owner.devices_count += 1;
        owner.primary_device_id = deviceForm.device_id.trim();
        owner.primary_device_label = deviceForm.device_label.trim();
        owner.primary_device_status = nextStatus;
      }
    }
    showRegisterDeviceModal.value = false;
    showSuccess(`Registered Android device ${deviceForm.device_id.trim()}`);
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to register device");
  } finally {
    actionPending.value = false;
  }
}

async function approveDevice(dev: BoundDeviceRow) {
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/devices", {
      method: "POST",
      body: { action: "approve", device_id: dev.device_id },
    });
    if (res.persisted) {
      await refresh();
    } else {
      dev.status = "Active";
      dev.revoked_at = null;
      dev.revoked_reason = null;
      const owner = accounts.value.find((a) => a.primary_device_id === dev.device_id);
      if (owner) owner.primary_device_status = "Active";
    }
    showSuccess(`Approved Android device ${dev.device_id} for ${dev.technician_name}`);
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to approve device");
  } finally {
    actionPending.value = false;
  }
}

// --- Modal 3: Kill-Switch Revoke Device ---
const showRevokeDeviceModal = ref(false);
const revokeTarget = ref<BoundDeviceRow | null>(null);
const revokeForm = reactive({
  status: "Revoked" as "Revoked" | "Lost_Stolen",
  reason: "Revoked by administrator from dashboard",
});

function openRevokeDevice(dev: BoundDeviceRow) {
  revokeTarget.value = dev;
  revokeForm.status = "Revoked";
  revokeForm.reason = "Revoked by administrator from dashboard";
  showRevokeDeviceModal.value = true;
}

async function submitRevokeDevice() {
  if (!revokeTarget.value) return;
  const target = revokeTarget.value;
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/devices", {
      method: "POST",
      body: {
        action: "revoke",
        device_id: target.device_id,
        status: revokeForm.status,
        reason: revokeForm.reason.trim() || "Revoked by administrator",
      },
    });
    if (res.persisted) {
      await refresh();
    } else {
      target.status = revokeForm.status;
      target.revoked_at = new Date().toISOString();
      target.revoked_reason = revokeForm.reason.trim();
      const owner = accounts.value.find((a) => a.primary_device_id === target.device_id);
      if (owner) {
        owner.primary_device_status = revokeForm.status;
        owner.active_sessions_count = 0;
      }
    }
    showRevokeDeviceModal.value = false;
    showSuccess(
      `Kill-switch applied to ${target.device_id} (${formatDeviceStatusLabel(revokeForm.status)}) — sessions invalidated`,
    );
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to revoke device");
  } finally {
    actionPending.value = false;
  }
}

// --- Modal 4: Add Geofenced QR Site Contact ---
const showQrContactModal = ref(false);
const qrForm = reactive({
  asset_id: "RO-PLANT-01",
  site_name: "Limuru Bottling Plant",
  geofence_radius_m: 200,
  site_lat: "",
  site_lng: "",
  contact_name: "",
  phone: "",
  email: "",
  role: "Operator" as QrContactRole,
});

// --- Modal 5: Printable Machine QR Sticker ---
const showQrStickerModal = ref(false);
const locatingQrFormGps = ref(false);
const qrStickerTarget = reactive({
  asset_id: "",
  qr_token_id: "",
  site_name: "",
  geofence_radius_m: 200,
  site_lat: null as number | null,
  site_lng: null as number | null,
  is_active: true,
});

function openQrSticker(contact: QrSiteContactRow) {
  Object.assign(qrStickerTarget, {
    asset_id: contact.asset_id,
    qr_token_id: contact.qr_token_id,
    site_name: contact.site_name,
    geofence_radius_m: contact.geofence_radius_m || 200,
    site_lat: typeof contact.site_lat === "number" ? contact.site_lat : null,
    site_lng: typeof contact.site_lng === "number" ? contact.site_lng : null,
    is_active: contact.is_active,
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
  showSuccess(
    `Updated site GPS for ${payload.asset_id} to ${payload.site_lat.toFixed(5)}, ${payload.site_lng.toFixed(5)} (±${payload.geofence_radius_m}m)`,
  );
}

function captureQrFormBrowserGps() {
  if (typeof navigator === "undefined" || !navigator.geolocation) {
    showError("Browser GPS is unavailable. Enter Site Latitude and Longitude manually.");
    return;
  }
  locatingQrFormGps.value = true;
  navigator.geolocation.getCurrentPosition(
    (pos) => {
      locatingQrFormGps.value = false;
      qrForm.site_lat = pos.coords.latitude.toFixed(5);
      qrForm.site_lng = pos.coords.longitude.toFixed(5);
    },
    (err) => {
      locatingQrFormGps.value = false;
      showError(err?.message || "Unable to read browser GPS. Check location permissions.");
    },
    { enableHighAccuracy: true, timeout: 10000, maximumAge: 0 },
  );
}

function applyMukuruToQrForm() {
  qrForm.site_lat = "-1.3028";
  qrForm.site_lng = "36.8843";
  if (qrForm.geofence_radius_m < 250) qrForm.geofence_radius_m = 300;
}

function openAddQrContact() {
  Object.assign(qrForm, {
    asset_id: "RO-PLANT-01",
    site_name: "Limuru Bottling Plant",
    geofence_radius_m: 200,
    site_lat: "",
    site_lng: "",
    contact_name: "",
    phone: "",
    email: "",
    role: "Operator",
  });
  showQrContactModal.value = true;
}

async function submitQrContact() {
  if (!qrForm.asset_id.trim() || !qrForm.contact_name.trim()) return;
  if (!qrForm.phone.trim() && !qrForm.email.trim()) {
    showError("Provide at least a phone number or email address for OTP verification.");
    return;
  }
  const hasLat = String(qrForm.site_lat).trim().length > 0;
  const hasLng = String(qrForm.site_lng).trim().length > 0;
  if (hasLat !== hasLng) {
    showError("Provide both Site Latitude and Site Longitude together, or leave both blank for an already-commissioned asset.");
    return;
  }
  actionPending.value = true;
  try {
    const cleanAssetId = qrForm.asset_id.trim();
    const body: Record<string, any> = {
      action: "add",
      asset_id: cleanAssetId,
      site_name: qrForm.site_name.trim() || cleanAssetId,
      geofence_radius_m: Number(qrForm.geofence_radius_m) || 200,
      contact_name: qrForm.contact_name.trim(),
      phone: qrForm.phone.trim() || null,
      email: qrForm.email.trim() || null,
      role: qrForm.role,
    };
    if (hasLat && hasLng) {
      body.site_lat = Number(qrForm.site_lat);
      body.site_lng = Number(qrForm.site_lng);
    }
    const res = await $fetch<Record<string, any>>("/api/users/qr-contacts", {
      method: "POST",
      body,
    });
    if (res.persisted) {
      await refresh();
    } else {
      qrContacts.value.unshift({
        id: `qr-${Date.now()}`,
        qr_token_id: `qr-${cleanAssetId.toLowerCase()}`,
        asset_id: cleanAssetId,
        channel_handle: `#asset-${cleanAssetId}`,
        site_name: qrForm.site_name.trim() || cleanAssetId,
        geofence_radius_m: Number(qrForm.geofence_radius_m) || 200,
        contact_name: qrForm.contact_name.trim(),
        phone: qrForm.phone.trim() || null,
        email: qrForm.email.trim() || null,
        role: qrForm.role,
        is_active: true,
        status: "Active",
        expires_at: null,
        created_at: new Date().toISOString(),
      });
    }
    showQrContactModal.value = false;
    showSuccess(
      `Authorized ${qrForm.contact_name.trim()} (${formatRoleLabel(qrForm.role)}) on #asset-${cleanAssetId}`,
    );
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to authorize QR contact");
  } finally {
    actionPending.value = false;
  }
}

async function toggleQrTokenStatus(contact: QrSiteContactRow) {
  const nextActive = !contact.is_active;
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/qr-contacts", {
      method: "POST",
      body: {
        action: "toggle_status",
        qr_token_id: contact.qr_token_id,
        is_active: nextActive,
      },
    });
    if (res.persisted) {
      await refresh();
    } else {
      for (const row of qrContacts.value) {
        if (row.qr_token_id === contact.qr_token_id) {
          row.is_active = nextActive;
          row.status = nextActive ? "Active" : "Revoked";
        }
      }
    }
    showSuccess(
      nextActive
        ? `Reactivated QR token ${contact.qr_token_id}`
        : `Deactivated QR token ${contact.qr_token_id} (${contact.channel_handle})`,
    );
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to update QR token status");
  } finally {
    actionPending.value = false;
  }
}

async function rotateQrToken(contact: QrSiteContactRow) {
  if (
    typeof window !== "undefined" &&
    !window.confirm(
      `Rotate QR token for ${contact.asset_id} (${contact.site_name})? This immediately revokes the old QR sticker and ends active Operator sessions for this machine.`,
    )
  ) {
    return;
  }
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/qr-contacts", {
      method: "POST",
      body: {
        action: "rotate_token",
        qr_token_id: contact.qr_token_id,
        reason: "Rotated by administrator from Users & Devices",
      },
    });
    const newTokenId = String(res.new_qr_token_id || `qr_${Date.now().toString(16)}`);
    if (res.persisted) {
      await refresh();
    } else {
      for (const row of qrContacts.value) {
        if (row.qr_token_id === contact.qr_token_id) {
          row.qr_token_id = newTokenId;
          row.is_active = true;
          row.status = "Active";
        }
      }
    }
    showSuccess(`Rotated QR sticker for ${contact.asset_id} → ${newTokenId}`);
    Object.assign(qrStickerTarget, {
      asset_id: contact.asset_id,
      qr_token_id: newTokenId,
      site_name: contact.site_name,
      geofence_radius_m: contact.geofence_radius_m || 200,
      is_active: true,
    });
    showQrStickerModal.value = true;
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to rotate QR token");
  } finally {
    actionPending.value = false;
  }
}

async function removeQrContact(contact: QrSiteContactRow) {
  const identifier = contact.phone || contact.email || "";
  if (!identifier) {
    showError("This contact row has no phone or email identifier to remove.");
    return;
  }
  if (
    typeof window !== "undefined" &&
    !window.confirm(
      `Remove ${contact.contact_name} (${identifier}) from ${contact.asset_id}? Their active QR sessions will be revoked immediately.`,
    )
  ) {
    return;
  }
  actionPending.value = true;
  try {
    const res = await $fetch<Record<string, any>>("/api/users/qr-contacts", {
      method: "POST",
      body: {
        action: "delete_contact",
        asset_id: contact.asset_id,
        contact: identifier,
      },
    });
    if (res.persisted) {
      await refresh();
    } else {
      qrContacts.value = qrContacts.value.filter((row) => row.id !== contact.id);
    }
    showSuccess(`Removed ${contact.contact_name} from ${contact.channel_handle} and revoked active sessions.`);
  } catch (err: any) {
    showError(err?.data?.statusMessage || err?.message || "Failed to remove QR contact");
  } finally {
    actionPending.value = false;
  }
}
</script>

<template>
  <section class="min-h-screen bg-default space-y-5 p-4 md:p-8">
    <!-- Page Header -->
    <div class="flex flex-col justify-between gap-4 lg:flex-row lg:items-center">
      <div>
        <div class="flex flex-wrap items-center gap-2.5">
          <h1 class="text-xl font-semibold text-highlighted">
            Identity, Devices &amp; Access Governance
          </h1>
          <UBadge
            :label="dataSource === 'live' ? 'Live Auth Backend' : 'Kenya Ops Preview'"
            :color="dataSource === 'live' ? 'success' : 'info'"
            variant="subtle"
            size="sm"
          />
        </div>
        <p class="mt-0.5 text-xs text-toned">
          Manage field technician accounts, Android MDM device bindings, and geofenced Asset QR operators &amp; client signers.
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
        <UButton
          variant="outline"
          color="primary"
          icon="i-lucide-qr-code"
          @click="openAddQrContact"
        >
          Add QR Contact
        </UButton>
        <UButton
          color="primary"
          icon="i-lucide-user-plus"
          @click="openCreateAccount"
        >
          Provision Account
        </UButton>
      </div>
    </div>

    <!-- Action Feedback Banner -->
    <div
      v-if="bannerMessage"
      class="flex items-center justify-between rounded-lg border border-success/30 bg-success/10 px-4 py-2.5 text-sm text-success"
    >
      <span>{{ bannerMessage }}</span>
      <UButton size="xs" variant="ghost" color="success" icon="i-lucide-x" @click="bannerMessage = ''" />
    </div>
    <div
      v-if="bannerError"
      class="flex items-center justify-between rounded-lg border border-error/30 bg-error/10 px-4 py-2.5 text-sm text-error"
    >
      <span>{{ bannerError }}</span>
      <UButton size="xs" variant="ghost" color="error" icon="i-lucide-x" @click="bannerError = ''" />
    </div>

    <!-- Security & Access KPI Strip -->
    <div class="grid grid-cols-1 gap-3 sm:grid-cols-2 xl:grid-cols-4">
      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Staff &amp; Field Technicians</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">{{ summary.total_accounts }}</span>
          <div class="flex items-center gap-1.5">
            <UBadge :label="`${summary.active_accounts} Active`" color="success" variant="soft" size="xs" />
            <UBadge
              v-if="summary.suspended_accounts > 0"
              :label="`${summary.suspended_accounts} Suspended`"
              color="warning"
              variant="soft"
              size="xs"
            />
          </div>
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Bound Android Devices (MDM)</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">
            {{ summary.active_devices }} / {{ summary.total_devices }}
          </span>
          <UBadge
            v-if="summary.pending_devices > 0"
            :label="`${summary.pending_devices} Pending Approval`"
            color="warning"
            variant="soft"
            size="xs"
          />
          <UBadge
            v-else
            label="All Approved"
            color="success"
            variant="soft"
            size="xs"
          />
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Geofenced QR Site Contacts</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">
            {{ summary.active_qr_contacts_count }}
          </span>
          <span class="text-xs text-muted">
            of {{ summary.qr_contacts_count }} Operators &amp; Signers
          </span>
        </div>
      </UCard>

      <UCard :ui="{ body: 'p-4' }">
        <p class="text-xs font-medium text-muted">Active Sessions &amp; Security Flags</p>
        <div class="mt-1 flex items-baseline justify-between gap-2">
          <span class="text-2xl font-semibold text-highlighted">
            {{ summary.active_sessions_count }}
          </span>
          <UBadge
            :label="`${summary.security_flags_30d} Geo/Clock Flags (30d)`"
            :color="summary.security_flags_30d > 0 ? 'warning' : 'success'"
            variant="soft"
            size="xs"
          />
        </div>
      </UCard>
    </div>

    <!-- Main Tabbed Governance Card -->
    <UCard>
      <!-- Tabs & Search Toolbar -->
      <div class="flex flex-col gap-3 border-b border-default pb-4 lg:flex-row lg:items-center lg:justify-between">
        <div class="flex flex-wrap items-center gap-2">
          <UButton
            :variant="activeTab === 'accounts' ? 'solid' : 'ghost'"
            :color="activeTab === 'accounts' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('accounts')"
          >
            <UIcon name="i-lucide-users" />
            Staff &amp; Technicians
            <UBadge :label="String(summary.total_accounts)" color="neutral" variant="subtle" size="xs" class="ml-1" />
          </UButton>

          <UButton
            :variant="activeTab === 'devices' ? 'solid' : 'ghost'"
            :color="activeTab === 'devices' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('devices')"
          >
            <UIcon name="i-lucide-smartphone" />
            Android Devices (MDM)
            <UBadge
              :label="summary.pending_devices > 0 ? `${summary.pending_devices} pending` : String(summary.total_devices)"
              :color="summary.pending_devices > 0 ? 'warning' : 'neutral'"
              variant="subtle"
              size="xs"
              class="ml-1"
            />
          </UButton>

          <UButton
            :variant="activeTab === 'qr_contacts' ? 'solid' : 'ghost'"
            :color="activeTab === 'qr_contacts' ? 'primary' : 'neutral'"
            size="sm"
            @click="switchTab('qr_contacts')"
          >
            <UIcon name="i-lucide-qr-code" />
            QR Site Operators &amp; Signers
            <UBadge :label="String(summary.qr_contacts_count)" color="neutral" variant="subtle" size="xs" class="ml-1" />
          </UButton>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <UInput
            v-model="searchQuery"
            icon="i-lucide-search"
            :placeholder="
              activeTab === 'accounts'
                ? 'Search name, @username, device...'
                : activeTab === 'devices'
                  ? 'Search device ID, label, technician...'
                  : 'Search contact, phone, #asset-id...'
            "
            class="w-full sm:w-64"
          />

          <USelect
            v-if="activeTab === 'accounts'"
            v-model="roleFilter"
            :items="staffRoleFilterItems"
            value-key="value"
            label-key="label"
            class="w-40"
          />
          <USelect
            v-if="activeTab === 'accounts'"
            v-model="statusFilter"
            :items="accountStatusFilterItems"
            value-key="value"
            label-key="label"
            class="w-36"
          />

          <USelect
            v-if="activeTab === 'devices'"
            v-model="statusFilter"
            :items="deviceStatusFilterItems"
            value-key="value"
            label-key="label"
            class="w-44"
          />
          <UButton
            v-if="activeTab === 'devices'"
            size="sm"
            variant="soft"
            icon="i-lucide-plus"
            @click="openRegisterDevice()"
          >
            Register Device
          </UButton>

          <USelect
            v-if="activeTab === 'qr_contacts'"
            v-model="roleFilter"
            :items="qrRoleFilterItems"
            value-key="value"
            label-key="label"
            class="w-40"
          />
          <USelect
            v-if="activeTab === 'qr_contacts'"
            v-model="statusFilter"
            :items="qrStatusFilterItems"
            value-key="value"
            label-key="label"
            class="w-36"
          />
        </div>
      </div>

      <!-- TAB 1: Staff & Technicians -->
      <div v-if="activeTab === 'accounts'" class="mt-4 overflow-x-auto">
        <table class="w-full text-left text-sm">
          <thead>
            <tr class="border-b border-default text-xs text-muted">
              <th class="p-3">Account</th>
              <th class="p-3">Role</th>
              <th class="p-3">Bound Android Device</th>
              <th class="p-3">Workload &amp; Sessions</th>
              <th class="p-3">Status</th>
              <th class="p-3">Created</th>
              <th class="p-3 text-right">Actions</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="acc in filteredAccounts"
              :key="acc.technician_id"
              class="border-b border-default hover:bg-elevated/40 transition"
            >
              <td class="p-3">
                <div class="flex items-center gap-3">
                  <div class="relative h-10 w-10 shrink-0 overflow-hidden rounded-full border border-default bg-primary/10 flex items-center justify-center text-xs font-semibold text-primary">
                    <img
                      v-if="acc.profile_photo_url"
                      :src="resolveDashboardPhotoUrl(acc.profile_photo_url)"
                      :alt="acc.full_name"
                      class="h-full w-full object-cover"
                    >
                    <span v-else>{{ getInitials(acc.full_name) }}</span>
                  </div>
                  <div>
                    <div class="font-medium text-highlighted">{{ acc.full_name }}</div>
                    <div class="font-mono text-xs text-muted">
                      @{{ acc.username }} · {{ acc.technician_id }}
                    </div>
                  </div>
                </div>
              </td>
              <td class="p-3">
                <UBadge :color="roleBadgeColor(acc.role)" variant="subtle">
                  {{ formatRoleLabel(acc.role) }}
                </UBadge>
              </td>
              <td class="p-3">
                <div v-if="acc.primary_device_id" class="flex flex-col gap-0.5">
                  <div class="flex items-center gap-1.5">
                    <span class="font-mono text-xs font-medium text-default">{{ acc.primary_device_id }}</span>
                    <UBadge
                      :label="formatDeviceStatusLabel(acc.primary_device_status)"
                      :color="deviceStatusColor(acc.primary_device_status)"
                      variant="soft"
                      size="xs"
                    />
                  </div>
                  <span class="text-xs text-muted">{{ acc.primary_device_label }}</span>
                </div>
                <span v-else class="text-xs text-muted">No Android device bound</span>
              </td>
              <td class="p-3 text-xs">
                <div class="font-medium text-default">{{ acc.active_job_cards_count }} open job(s)</div>
                <div class="text-muted">{{ acc.active_sessions_count }} live session(s)</div>
              </td>
              <td class="p-3">
                <UBadge
                  :color="acc.is_active ? 'success' : 'warning'"
                  variant="soft"
                >
                  {{ acc.status }}
                </UBadge>
              </td>
              <td class="p-3 text-xs text-muted">
                {{ formatDateShort(acc.created_at) }}
              </td>
              <td class="p-3">
                <div class="flex justify-end gap-1">
                  <UButton
                    size="xs"
                    variant="ghost"
                    color="neutral"
                    icon="i-lucide-pencil"
                    title="Edit role or reset password"
                    @click="openEditAccount(acc)"
                  />
                  <UButton
                    size="xs"
                    variant="ghost"
                    color="primary"
                    icon="i-lucide-smartphone"
                    title="Bind Android device"
                    @click="openRegisterDevice(acc)"
                  />
                  <UButton
                    size="xs"
                    variant="ghost"
                    :color="acc.is_active ? 'warning' : 'success'"
                    :icon="acc.is_active ? 'i-lucide-user-x' : 'i-lucide-user-check'"
                    :title="acc.is_active ? 'Suspend account & revoke sessions' : 'Reactivate account'"
                    :disabled="actionPending"
                    @click="toggleAccountActive(acc)"
                  />
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!filteredAccounts.length" class="p-8 text-center text-sm text-muted">
          No staff or technician accounts match your filters.
        </p>
      </div>

      <!-- TAB 2: Android Devices (MDM) -->
      <div v-else-if="activeTab === 'devices'" class="mt-4 overflow-x-auto">
        <table class="w-full text-left text-sm">
          <thead>
            <tr class="border-b border-default text-xs text-muted">
              <th class="p-3">Device Hardware</th>
              <th class="p-3">Assigned Technician</th>
              <th class="p-3">Last Seen &amp; GPS Telemetry</th>
              <th class="p-3">MDM Status</th>
              <th class="p-3 text-right">MDM Actions</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="dev in filteredDevices"
              :key="dev.device_id"
              class="border-b border-default hover:bg-elevated/40 transition"
            >
              <td class="p-3">
                <div class="font-mono text-xs font-semibold text-highlighted">{{ dev.device_id }}</div>
                <div class="text-xs text-default">{{ dev.device_label }}</div>
                <div class="text-[11px] text-muted">{{ dev.platform }} · App v{{ dev.app_version }}</div>
              </td>
              <td class="p-3">
                <div class="font-medium text-default">{{ dev.technician_name }}</div>
                <div class="font-mono text-xs text-muted">@{{ dev.technician_username }}</div>
              </td>
              <td class="p-3 text-xs">
                <div class="text-default">
                  {{ dev.last_seen_at ? formatDateShort(dev.last_seen_at) : "Never logged in" }}
                </div>
                <div v-if="dev.last_lat != null && dev.last_lng != null" class="font-mono text-[11px] text-muted">
                  {{ dev.last_lat.toFixed(4) }}, {{ dev.last_lng.toFixed(4) }}
                </div>
                <div v-if="dev.revoked_reason" class="text-[11px] text-error mt-0.5">
                  {{ dev.revoked_reason }}
                </div>
              </td>
              <td class="p-3">
                <UBadge
                  :label="formatDeviceStatusLabel(dev.status)"
                  :color="deviceStatusColor(dev.status)"
                  variant="soft"
                />
              </td>
              <td class="p-3">
                <div class="flex justify-end gap-1.5">
                  <UButton
                    v-if="dev.status !== 'Active'"
                    size="xs"
                    color="success"
                    variant="soft"
                    icon="i-lucide-check-circle"
                    :disabled="actionPending"
                    @click="approveDevice(dev)"
                  >
                    Approve
                  </UButton>
                  <UButton
                    v-if="dev.status === 'Active' || dev.status === 'Pending_Approval'"
                    size="xs"
                    color="error"
                    variant="soft"
                    icon="i-lucide-shield-off"
                    :disabled="actionPending"
                    @click="openRevokeDevice(dev)"
                  >
                    Kill-Switch
                  </UButton>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!filteredDevices.length" class="p-8 text-center text-sm text-muted">
          No bound Android devices match your filters.
        </p>
      </div>

      <!-- TAB 3: Geofenced QR Site Operators & Client Signers -->
      <div v-else class="mt-4 overflow-x-auto">
        <table class="w-full text-left text-sm">
          <thead>
            <tr class="border-b border-default text-xs text-muted">
              <th class="p-3">Site Contact</th>
              <th class="p-3">QR Role</th>
              <th class="p-3">Scoped Asset &amp; Geofence</th>
              <th class="p-3">QR Token</th>
              <th class="p-3">Status</th>
              <th class="p-3 text-right">Actions</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="contact in filteredQrContacts"
              :key="contact.id"
              class="border-b border-default hover:bg-elevated/40 transition"
            >
              <td class="p-3">
                <div class="font-medium text-highlighted">{{ contact.contact_name }}</div>
                <div class="text-xs text-muted">
                  {{ [contact.phone, contact.email].filter(Boolean).join(" · ") || "No contact info" }}
                </div>
              </td>
              <td class="p-3">
                <UBadge :color="roleBadgeColor(contact.role)" variant="subtle">
                  {{ formatRoleLabel(contact.role) }}
                </UBadge>
              </td>
              <td class="p-3">
                <div class="flex flex-wrap items-center gap-1.5">
                  <span class="font-medium text-default">{{ contact.site_name }}</span>
                  <button
                    type="button"
                    class="inline-flex items-center rounded-full bg-primary/10 px-2 py-0.5 font-mono text-[11px] font-medium text-primary hover:bg-primary/20 transition cursor-pointer"
                    @click="openAssetChannel(contact.channel_handle)"
                  >
                    {{ contact.channel_handle }}
                  </button>
                </div>
                <div class="text-xs text-muted">
                  Geofence radius: {{ contact.geofence_radius_m }}m
                  <span
                    v-if="typeof contact.site_lat === 'number' && typeof contact.site_lng === 'number'"
                    class="ml-1 font-mono text-[11px]"
                  >
                    · {{ contact.site_lat.toFixed(4) }}, {{ contact.site_lng.toFixed(4) }}
                  </span>
                </div>
              </td>
              <td class="p-3 font-mono text-xs text-muted">
                {{ contact.qr_token_id }}
              </td>
              <td class="p-3">
                <UBadge :color="contact.is_active ? 'success' : 'error'" variant="soft">
                  {{ contact.status }}
                </UBadge>
              </td>
              <td class="p-3">
                <div class="flex flex-wrap justify-end gap-1.5">
                  <UButton
                    size="xs"
                    color="primary"
                    variant="soft"
                    icon="i-lucide-qr-code"
                    :disabled="actionPending"
                    @click="openQrSticker(contact)"
                  >
                    QR Sticker
                  </UButton>
                  <UButton
                    size="xs"
                    color="neutral"
                    variant="soft"
                    icon="i-lucide-refresh-cw"
                    :disabled="actionPending"
                    @click="rotateQrToken(contact)"
                  >
                    Rotate
                  </UButton>
                  <UButton
                    size="xs"
                    :color="contact.is_active ? 'warning' : 'success'"
                    variant="soft"
                    :icon="contact.is_active ? 'i-lucide-ban' : 'i-lucide-check'"
                    :disabled="actionPending"
                    @click="toggleQrTokenStatus(contact)"
                  >
                    {{ contact.is_active ? "Deactivate" : "Reactivate" }}
                  </UButton>
                  <UButton
                    size="xs"
                    color="error"
                    variant="ghost"
                    icon="i-lucide-trash-2"
                    :disabled="actionPending"
                    @click="removeQrContact(contact)"
                  >
                    Remove
                  </UButton>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
        <p v-if="!filteredQrContacts.length" class="p-8 text-center text-sm text-muted">
          No QR site operators or client signers match your filters.
        </p>
      </div>
    </UCard>

    <!-- MODAL 1: Provision / Edit Staff Account -->
    <UModal v-model:open="showAccountModal">
      <template #content>
        <UCard>
          <template #header>
            <h2 class="text-base font-semibold text-highlighted">
              {{ editingAccountId ? "Edit Staff / Technician Account" : "Provision Purveyor Account" }}
            </h2>
          </template>

          <div class="space-y-4">
            <div class="flex items-center gap-4 rounded-lg border border-default bg-muted/20 p-3">
              <div class="h-14 w-14 shrink-0 overflow-hidden rounded-full border border-default bg-primary/10 flex items-center justify-center text-sm font-bold text-primary">
                <img
                  v-if="accountForm.profile_photo_url && !accountForm.clear_profile_photo"
                  :src="resolveDashboardPhotoUrl(accountForm.profile_photo_url)"
                  :alt="accountForm.full_name || 'User avatar'"
                  class="h-full w-full object-cover"
                >
                <span v-else>{{ getInitials(accountForm.full_name || accountForm.username) }}</span>
              </div>
              <div class="flex-1 space-y-1.5">
                <p class="text-xs font-semibold text-highlighted">Profile Photo (Synced with Android App)</p>
                <div class="flex flex-wrap items-center gap-2">
                  <input
                    ref="accountPhotoInputRef"
                    type="file"
                    accept="image/jpeg,image/png,image/webp"
                    class="hidden"
                    @change="onAccountPhotoSelected"
                  >
                  <UButton
                    size="xs"
                    variant="soft"
                    icon="i-lucide-camera"
                    :loading="uploadingAccountPhoto"
                    @click="accountPhotoInputRef?.click()"
                  >
                    {{ accountForm.profile_photo_url ? "Change Photo" : "Upload Photo" }}
                  </UButton>
                  <UButton
                    v-if="accountForm.profile_photo_url"
                    size="xs"
                    variant="ghost"
                    color="error"
                    icon="i-lucide-trash-2"
                    @click="removeAccountPhoto"
                  >
                    Remove
                  </UButton>
                </div>
              </div>
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Full Name</label>
              <UInput v-model="accountForm.full_name" placeholder="e.g. James Kamau" class="w-full" />
            </div>

            <div v-if="!editingAccountId">
              <label class="mb-1 block text-xs font-medium text-toned">Username (Mobile Login)</label>
              <UInput v-model="accountForm.username" placeholder="e.g. j.kamau" class="w-full" />
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-toned">
                {{ editingAccountId ? "New Password (optional reset)" : "Initial Password (min 6 chars)" }}
              </label>
              <UInput
                v-model="accountForm.password"
                type="password"
                :placeholder="editingAccountId ? 'Leave blank to keep current password' : 'Enter temporary password'"
                class="w-full"
              />
            </div>

            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Role</label>
              <USelect
                v-model="accountForm.role"
                :items="[
                  { label: 'Technician (Field App)', value: 'Technician' },
                  { label: 'Inventory Manager (Parts Approval)', value: 'Inventory_Manager' },
                  { label: 'Admin (Dispatch & Governance)', value: 'Admin' },
                ]"
                value-key="value"
                label-key="label"
                class="w-full"
              />
            </div>

            <div v-if="!editingAccountId" class="rounded-lg border border-default p-3 space-y-3">
              <label class="flex items-center gap-2 text-xs font-medium text-default cursor-pointer">
                <input v-model="accountForm.bind_device" type="checkbox" class="rounded" />
                Pre-register Android device binding now
              </label>

              <div v-if="accountForm.bind_device" class="space-y-2.5">
                <UInput
                  v-model="accountForm.device_id"
                  placeholder="Android Device ID (e.g. AND-XCOVER-KE-012)"
                  class="w-full"
                />
                <UInput
                  v-model="accountForm.device_label"
                  placeholder="Device Label (e.g. Samsung XCover 6 Pro - Kiambu)"
                  class="w-full"
                />
                <label class="flex items-center gap-2 text-xs text-muted cursor-pointer">
                  <input v-model="accountForm.auto_approve_device" type="checkbox" class="rounded" />
                  Auto-approve device immediately (otherwise stays Pending Approval)
                </label>
              </div>
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showAccountModal = false">Cancel</UButton>
              <UButton
                color="primary"
                :loading="actionPending"
                :disabled="!accountForm.full_name.trim() || (!editingAccountId && (!accountForm.username.trim() || accountForm.password.trim().length < 6))"
                @click="submitAccountForm"
              >
                {{ editingAccountId ? "Save Changes" : "Provision Account" }}
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 2: Register Android Device -->
    <UModal v-model:open="showRegisterDeviceModal">
      <template #content>
        <UCard>
          <template #header>
            <h2 class="text-base font-semibold text-highlighted">Register Android Device Binding</h2>
          </template>

          <div class="space-y-4">
            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Assigned Technician</label>
              <USelect
                v-model="deviceForm.assigned_technician"
                :items="accounts.map((a) => ({ label: `${a.full_name} (@${a.username})`, value: a.technician_id }))"
                value-key="value"
                label-key="label"
                class="w-full"
              />
            </div>
            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Hardware Device ID</label>
              <UInput v-model="deviceForm.device_id" placeholder="e.g. AND-PIXEL-KE-014" class="w-full" />
            </div>
            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Device Label</label>
              <UInput v-model="deviceForm.device_label" placeholder="e.g. Pixel 8 Rugged (Nairobi)" class="w-full" />
            </div>
            <label class="flex items-center gap-2 text-xs text-default cursor-pointer">
              <input v-model="deviceForm.auto_approve" type="checkbox" class="rounded" />
              Auto-approve immediately for mobile login
            </label>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showRegisterDeviceModal = false">Cancel</UButton>
              <UButton
                color="primary"
                :loading="actionPending"
                :disabled="!deviceForm.assigned_technician || !deviceForm.device_id.trim() || !deviceForm.device_label.trim()"
                @click="submitRegisterDevice"
              >
                Register Device
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 3: Device Kill-Switch Revocation -->
    <UModal v-model:open="showRevokeDeviceModal">
      <template #content>
        <UCard>
          <template #header>
            <h2 class="text-base font-semibold text-error">
              Execute Device Kill-Switch
            </h2>
          </template>

          <div class="space-y-4">
            <p class="text-xs text-muted">
              Revoking <span class="font-mono font-semibold text-default">{{ revokeTarget?.device_id }}</span>
              immediately invalidates all active mobile sessions and refresh tokens for
              <span class="font-medium text-default">{{ revokeTarget?.technician_name }}</span>.
            </p>
            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Revocation Classification</label>
              <USelect
                v-model="revokeForm.status"
                :items="[
                  { label: 'Revoked (Admin Decommissioned)', value: 'Revoked' },
                  { label: 'Lost / Stolen (Security Incident)', value: 'Lost_Stolen' },
                ]"
                value-key="value"
                label-key="label"
                class="w-full"
              />
            </div>
            <div>
              <label class="mb-1 block text-xs font-medium text-toned">Audit Reason</label>
              <UInput v-model="revokeForm.reason" placeholder="Reason recorded in time_and_geo_audit_logs" class="w-full" />
            </div>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showRevokeDeviceModal = false">Cancel</UButton>
              <UButton
                color="error"
                :loading="actionPending"
                @click="submitRevokeDevice"
              >
                Revoke &amp; Kill Sessions
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 4: Add Geofenced QR Site Contact -->
    <UModal v-model:open="showQrContactModal">
      <template #content>
        <UCard>
          <template #header>
            <h2 class="text-base font-semibold text-highlighted">Authorize Geofenced Asset QR Contact</h2>
          </template>

          <div class="space-y-4">
            <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Asset ID</label>
                <UInput v-model="qrForm.asset_id" placeholder="e.g. RO-PLANT-01" class="w-full" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Site Name</label>
                <UInput v-model="qrForm.site_name" placeholder="e.g. Limuru Bottling Plant" class="w-full" />
              </div>
            </div>

            <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Contact Name</label>
                <UInput v-model="qrForm.contact_name" placeholder="e.g. Grace Wanjiku" class="w-full" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Scoped QR Role</label>
                <USelect
                  v-model="qrForm.role"
                  :items="[
                    { label: 'Site Operator (Daily Checklists & Meter)', value: 'Operator' },
                    { label: 'Client Signer (Job Card Sign-Off)', value: 'Client_Signer' },
                  ]"
                  value-key="value"
                  label-key="label"
                  class="w-full"
                />
              </div>
            </div>

            <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Phone (SMS OTP)</label>
                <UInput v-model="qrForm.phone" placeholder="+2547..." class="w-full" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Email (Magic Link / OTP)</label>
                <UInput v-model="qrForm.email" type="email" placeholder="ops@client.co.ke" class="w-full" />
              </div>
            </div>

            <div class="flex flex-wrap items-center gap-1.5">
              <UButton
                size="xs"
                variant="soft"
                color="info"
                icon="i-lucide-locate-fixed"
                :loading="locatingQrFormGps"
                @click="captureQrFormBrowserGps"
              >
                Use My Current GPS
              </UButton>
              <UButton
                size="xs"
                variant="soft"
                color="neutral"
                icon="i-lucide-navigation"
                @click="applyMukuruToQrForm"
              >
                Mukuru Kwa Njenga (-1.3028, 36.8843)
              </UButton>
            </div>

            <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Geofence Radius (m)</label>
                <UInput v-model.number="qrForm.geofence_radius_m" type="number" min="25" max="5000" class="w-full" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Site Latitude (optional)</label>
                <UInput v-model="qrForm.site_lat" type="number" step="0.00001" placeholder="-1.30280" class="w-full" />
              </div>
              <div>
                <label class="mb-1 block text-xs font-medium text-toned">Site Longitude (optional)</label>
                <UInput v-model="qrForm.site_lng" type="number" step="0.00001" placeholder="36.88430" class="w-full" />
              </div>
            </div>
            <p class="text-[11px] text-muted">
              Leave Latitude/Longitude blank to keep the existing site coordinates of an already-commissioned asset, or enter coordinates to set/update the machine's site GPS.
            </p>
          </div>

          <template #footer>
            <div class="flex justify-end gap-2">
              <UButton variant="ghost" @click="showQrContactModal = false">Cancel</UButton>
              <UButton
                color="primary"
                :loading="actionPending"
                :disabled="!qrForm.asset_id.trim() || !qrForm.contact_name.trim() || (!qrForm.phone.trim() && !qrForm.email.trim())"
                @click="submitQrContact"
              >
                Authorize QR Access
              </UButton>
            </div>
          </template>
        </UCard>
      </template>
    </UModal>

    <!-- MODAL 5: Printable Machine QR Sticker -->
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
  </section>
</template>
