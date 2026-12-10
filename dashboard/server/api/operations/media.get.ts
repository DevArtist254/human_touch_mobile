const demoMedia = [
  { attachment_id: 'att-264-before', asset_id: 'icetic', asset_name: 'RO 1000LPH - ICETIC TALA', job_card_id: 'JC-264', photo_tag: 'Before_Work', caption: 'Before-service plant condition', remote_url: 'https://placehold.co/900x600/0f766e/ffffff?text=Before+Work', thumbnail_url: 'https://placehold.co/320x220/0f766e/ffffff?text=Before', uploaded_by_name: 'Samuel Kamau', uploaded_by_role: 'Technician', visibility: 'Shared_Asset_Thread', captured_at_device: '2026-12-10T08:42:00Z', server_received_at: '2026-12-10T08:43:00Z', upload_status: 'Synced', file_size_bytes: 248000 },
  { attachment_id: 'att-264-meter', asset_id: 'icetic', asset_name: 'RO 1000LPH - ICETIC TALA', job_card_id: 'JC-264', photo_tag: 'Meter_Reading', caption: 'Mechanical meter capture', remote_url: 'https://placehold.co/900x600/155e75/ffffff?text=Meter+Reading', thumbnail_url: 'https://placehold.co/320x220/155e75/ffffff?text=Meter', uploaded_by_name: 'Grace Wanjiku', uploaded_by_role: 'Operator', visibility: 'Shared_Asset_Thread', captured_at_device: '2026-12-10T07:30:00Z', server_received_at: '2026-12-10T07:31:00Z', upload_status: 'Synced', file_size_bytes: 182000 },
  { attachment_id: 'att-264-receipt', asset_id: 'icetic', asset_name: 'RO 1000LPH - ICETIC TALA', job_card_id: 'JC-264', photo_tag: 'Receipt', caption: 'Transport receipt — internal review', remote_url: 'https://placehold.co/900x600/7f1d1d/ffffff?text=Receipt', thumbnail_url: 'https://placehold.co/320x220/7f1d1d/ffffff?text=Receipt', uploaded_by_name: 'Samuel Kamau', uploaded_by_role: 'Technician', visibility: 'Internal_Ops_Only', captured_at_device: '2026-12-10T09:12:00Z', server_received_at: '2026-12-10T09:13:00Z', upload_status: 'Synced', file_size_bytes: 92000 },
  { attachment_id: 'att-aar-fault', asset_id: 'aar', asset_name: 'RO DIALYSIS 1000LPH', job_card_id: undefined, photo_tag: 'Fault_Evidence', caption: 'Membrane pressure warning evidence', remote_url: 'https://placehold.co/900x600/92400e/ffffff?text=Fault+Evidence', thumbnail_url: 'https://placehold.co/320x220/92400e/ffffff?text=Fault', uploaded_by_name: 'AAR Operator', uploaded_by_role: 'Operator', visibility: 'Shared_Asset_Thread', captured_at_device: '2026-12-10T07:20:00Z', server_received_at: '2026-12-10T07:22:00Z', upload_status: 'Synced', file_size_bytes: 311000 },
]

export default defineEventHandler(async (event) => {
  const query = getQuery(event)
  // Replace this header with the trusted dashboard session role before production deployment.
  const role = getHeader(event, 'x-dashboard-role') || 'Admin'
  const allowedInternal = ['Admin', 'Technician', 'Inventory_Manager'].includes(role)
  const config = useRuntimeConfig(event)
  let records = demoMedia
  if (config.purveyorApiBaseUrl) {
    try {
      const token = getCookie(event, 'purveyor_access_token')
      const response = await $fetch<{ attachments?: typeof demoMedia }>(`${config.purveyorApiBaseUrl}/api/ops/chat/attachments`, { query: { asset_id: query.asset_id, job_card_id: query.job_card_id, photo_tag: query.photo_tag }, headers: token ? { Authorization: `Bearer ${token}` } : undefined })
      records = response.attachments || []
    } catch { /* Fall back to demo records while the backend is unavailable. */ }
  }
  return { role, attachments: records.filter(item => allowedInternal || item.visibility !== 'Internal_Ops_Only') }
})
