export type StaffRole = "Technician" | "Inventory_Manager" | "Admin";
export type DeviceStatusType = "Pending_Approval" | "Active" | "Revoked" | "Lost_Stolen";
export type QrContactRole = "Operator" | "Client_Signer";
export type UsersGovernanceTab = "accounts" | "devices" | "qr_contacts";

export interface StaffAccountRow {
  technician_id: string;
  username: string;
  full_name: string;
  role: StaffRole | string;
  profile_photo_url?: string | null;
  is_active: boolean;
  status: "Active" | "Suspended" | string;
  created_at: string;
  devices_count: number;
  primary_device_id: string | null;
  primary_device_label: string | null;
  primary_device_status: DeviceStatusType | "Unbound" | string;
  active_job_cards_count: number;
  active_sessions_count: number;
}

export interface BoundDeviceRow {
  device_id: string;
  device_label: string;
  assigned_technician: string;
  technician_name: string;
  technician_username: string;
  platform: string;
  app_version: string;
  status: DeviceStatusType | string;
  registered_at: string;
  revoked_at: string | null;
  revoked_reason: string | null;
  last_seen_at: string | null;
  last_lat: number | null;
  last_lng: number | null;
}

export interface QrSiteContactRow {
  id: string;
  qr_token_id: string;
  asset_id: string;
  channel_handle: string;
  site_name: string;
  geofence_radius_m: number;
  site_lat?: number | null;
  site_lng?: number | null;
  contact_name: string;
  phone: string | null;
  email: string | null;
  role: QrContactRole | string;
  is_active: boolean;
  status: "Active" | "Revoked" | string;
  expires_at: string | null;
  created_at: string;
}

export interface UserGovernanceSummary {
  total_accounts: number;
  active_accounts: number;
  suspended_accounts: number;
  total_devices: number;
  active_devices: number;
  pending_devices: number;
  revoked_devices: number;
  qr_contacts_count: number;
  active_qr_contacts_count: number;
  active_sessions_count: number;
  security_flags_30d: number;
}

export interface UserGovernanceDirectoryResponse {
  data_source: "live" | "seed_fallback";
  has_live_data?: boolean;
  accounts: StaffAccountRow[];
  devices: BoundDeviceRow[];
  qr_contacts: QrSiteContactRow[];
  summary: UserGovernanceSummary;
  server_time_utc?: string;
}

export function formatRoleLabel(role: string): string {
  switch (role) {
    case "Inventory_Manager":
      return "Inventory Manager";
    case "Client_Signer":
      return "Client Signer";
    default:
      return role.replace(/_/g, " ");
  }
}

export function formatDeviceStatusLabel(status: string): string {
  switch (status) {
    case "Pending_Approval":
      return "Pending Approval";
    case "Lost_Stolen":
      return "Lost / Stolen";
    default:
      return status.replace(/_/g, " ");
  }
}

export function recomputeGovernanceSummary(
  accounts: StaffAccountRow[],
  devices: BoundDeviceRow[],
  qrContacts: QrSiteContactRow[],
  securityFlags30d = 0,
): UserGovernanceSummary {
  return {
    total_accounts: accounts.length,
    active_accounts: accounts.filter((a) => a.is_active).length,
    suspended_accounts: accounts.filter((a) => !a.is_active).length,
    total_devices: devices.length,
    active_devices: devices.filter((d) => d.status === "Active").length,
    pending_devices: devices.filter((d) => d.status === "Pending_Approval").length,
    revoked_devices: devices.filter(
      (d) => d.status === "Revoked" || d.status === "Lost_Stolen",
    ).length,
    qr_contacts_count: qrContacts.length,
    active_qr_contacts_count: qrContacts.filter((c) => c.is_active).length,
    active_sessions_count: accounts.reduce(
      (sum, a) => sum + (Number(a.active_sessions_count) || 0),
      0,
    ),
    security_flags_30d: securityFlags30d,
  };
}

export function buildSeedUserGovernanceDirectory(): UserGovernanceDirectoryResponse {
  const accounts: StaffAccountRow[] = [
    {
      technician_id: "tech-kamau-01",
      username: "j.kamau",
      full_name: "James Kamau",
      role: "Technician",
      is_active: true,
      status: "Active",
      created_at: "2026-02-14T08:30:00Z",
      devices_count: 1,
      primary_device_id: "AND-XCOVER-KE-001",
      primary_device_label: "Samsung Galaxy XCover 6 Pro (Nairobi)",
      primary_device_status: "Active",
      active_job_cards_count: 3,
      active_sessions_count: 1,
    },
    {
      technician_id: "tech-wambui-02",
      username: "f.wambui",
      full_name: "Faith Wambui",
      role: "Technician",
      is_active: true,
      status: "Active",
      created_at: "2026-03-04T09:15:00Z",
      devices_count: 1,
      primary_device_id: "AND-PIXEL-KE-004",
      primary_device_label: "Pixel 8 Field Kit (Limuru / Kiambu)",
      primary_device_status: "Pending_Approval",
      active_job_cards_count: 2,
      active_sessions_count: 0,
    },
    {
      technician_id: "tech-otieno-03",
      username: "s.otieno",
      full_name: "Samuel Otieno",
      role: "Technician",
      is_active: true,
      status: "Active",
      created_at: "2026-04-11T10:00:00Z",
      devices_count: 1,
      primary_device_id: "AND-A55-KE-009",
      primary_device_label: "Galaxy A55 Rugged (Ruiru / Thika)",
      primary_device_status: "Active",
      active_job_cards_count: 2,
      active_sessions_count: 1,
    },
    {
      technician_id: "inv-achieng-04",
      username: "m.achieng",
      full_name: "Mercy Achieng",
      role: "Inventory_Manager",
      is_active: true,
      status: "Active",
      created_at: "2026-01-22T07:45:00Z",
      devices_count: 1,
      primary_device_id: "AND-TAB-STORE-02",
      primary_device_label: "Warehouse Tab Active4 (Industrial Area)",
      primary_device_status: "Active",
      active_job_cards_count: 0,
      active_sessions_count: 1,
    },
    {
      technician_id: "adm-mwangi-05",
      username: "d.mwangi",
      full_name: "Daniel Mwangi",
      role: "Admin",
      is_active: true,
      status: "Active",
      created_at: "2025-11-10T06:30:00Z",
      devices_count: 0,
      primary_device_id: null,
      primary_device_label: null,
      primary_device_status: "Unbound",
      active_job_cards_count: 0,
      active_sessions_count: 1,
    },
    {
      technician_id: "tech-kipchoge-06",
      username: "b.kipchoge",
      full_name: "Brian Kipchoge",
      role: "Technician",
      is_active: false,
      status: "Suspended",
      created_at: "2026-01-19T11:20:00Z",
      devices_count: 1,
      primary_device_id: "AND-XCOVER-KE-007",
      primary_device_label: "Samsung XCover Pro (Nakuru)",
      primary_device_status: "Lost_Stolen",
      active_job_cards_count: 0,
      active_sessions_count: 0,
    },
  ];

  const devices: BoundDeviceRow[] = [
    {
      device_id: "AND-XCOVER-KE-001",
      device_label: "Samsung Galaxy XCover 6 Pro (Nairobi)",
      assigned_technician: "tech-kamau-01",
      technician_name: "James Kamau",
      technician_username: "j.kamau",
      platform: "Android",
      app_version: "2.4.1",
      status: "Active",
      registered_at: "2026-02-14T08:40:00Z",
      revoked_at: null,
      revoked_reason: null,
      last_seen_at: "2026-07-10T08:52:00Z",
      last_lat: -1.1136,
      last_lng: 36.6421,
    },
    {
      device_id: "AND-PIXEL-KE-004",
      device_label: "Pixel 8 Field Kit (Limuru / Kiambu)",
      assigned_technician: "tech-wambui-02",
      technician_name: "Faith Wambui",
      technician_username: "f.wambui",
      platform: "Android",
      app_version: "2.4.1",
      status: "Pending_Approval",
      registered_at: "2026-07-09T15:10:00Z",
      revoked_at: null,
      revoked_reason: null,
      last_seen_at: null,
      last_lat: null,
      last_lng: null,
    },
    {
      device_id: "AND-A55-KE-009",
      device_label: "Galaxy A55 Rugged (Ruiru / Thika)",
      assigned_technician: "tech-otieno-03",
      technician_name: "Samuel Otieno",
      technician_username: "s.otieno",
      platform: "Android",
      app_version: "2.4.0",
      status: "Active",
      registered_at: "2026-04-11T10:12:00Z",
      revoked_at: null,
      revoked_reason: null,
      last_seen_at: "2026-07-10T08:19:00Z",
      last_lat: -1.1483,
      last_lng: 36.9606,
    },
    {
      device_id: "AND-TAB-STORE-02",
      device_label: "Warehouse Tab Active4 (Industrial Area)",
      assigned_technician: "inv-achieng-04",
      technician_name: "Mercy Achieng",
      technician_username: "m.achieng",
      platform: "Android",
      app_version: "2.4.1",
      status: "Active",
      registered_at: "2026-01-22T08:00:00Z",
      revoked_at: null,
      revoked_reason: null,
      last_seen_at: "2026-07-10T07:55:00Z",
      last_lat: -1.3048,
      last_lng: 36.8517,
    },
    {
      device_id: "AND-XCOVER-KE-007",
      device_label: "Samsung XCover Pro (Nakuru)",
      assigned_technician: "tech-kipchoge-06",
      technician_name: "Brian Kipchoge",
      technician_username: "b.kipchoge",
      platform: "Android",
      app_version: "2.3.8",
      status: "Lost_Stolen",
      registered_at: "2026-01-19T11:30:00Z",
      revoked_at: "2026-06-28T14:22:00Z",
      revoked_reason: "Reported lost during Nakuru site transit — kill-switch executed",
      last_seen_at: "2026-06-27T17:40:00Z",
      last_lat: -0.3031,
      last_lng: 36.08,
    },
  ];

  const qrContacts: QrSiteContactRow[] = [
    {
      id: "qr-limuru-01-0",
      qr_token_id: "qr-limuru-ro01",
      asset_id: "RO-PLANT-01",
      channel_handle: "#asset-RO-PLANT-01",
      site_name: "Limuru Bottling Plant",
      geofence_radius_m: 200,
      contact_name: "Grace Wanjiku",
      phone: "+254712345678",
      email: null,
      role: "Operator",
      is_active: true,
      status: "Active",
      expires_at: null,
      created_at: "2026-05-01T09:00:00Z",
    },
    {
      id: "qr-limuru-01-1",
      qr_token_id: "qr-limuru-ro01",
      asset_id: "RO-PLANT-01",
      channel_handle: "#asset-RO-PLANT-01",
      site_name: "Limuru Bottling Plant",
      geofence_radius_m: 200,
      contact_name: "Peter Kamau",
      phone: "+254722889900",
      email: "ops@highlandsdairy.co.ke",
      role: "Client_Signer",
      is_active: true,
      status: "Active",
      expires_at: null,
      created_at: "2026-05-01T09:00:00Z",
    },
    {
      id: "qr-ruiru-02-0",
      qr_token_id: "qr-ruiru-bh02",
      asset_id: "BH-RUIRU-02",
      channel_handle: "#asset-BH-RUIRU-02",
      site_name: "Ruiru Main Bottling Hall",
      geofence_radius_m: 250,
      contact_name: "Joseph Njoroge",
      phone: "+254701554433",
      email: null,
      role: "Operator",
      is_active: true,
      status: "Active",
      expires_at: null,
      created_at: "2026-06-10T11:30:00Z",
    },
    {
      id: "qr-westlands-03-0",
      qr_token_id: "qr-westlands-milk03",
      asset_id: "MILK-ATM-03",
      channel_handle: "#asset-MILK-ATM-03",
      site_name: "Westlands Retail Kiosk",
      geofence_radius_m: 150,
      contact_name: "Beatrice Mutua",
      phone: "+254733918273",
      email: "westlands@greenvalley.co.ke",
      role: "Client_Signer",
      is_active: true,
      status: "Active",
      expires_at: null,
      created_at: "2026-06-18T13:15:00Z",
    },
  ];

  return {
    data_source: "seed_fallback",
    accounts,
    devices,
    qr_contacts: qrContacts,
    summary: recomputeGovernanceSummary(accounts, devices, qrContacts, 2),
    server_time_utc: new Date().toISOString(),
  };
}
