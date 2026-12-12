import {
  buildSeedOperationsAttachments,
  type OpsAttachmentRecord,
  type OpsMediaResponse,
} from '../../../app/utils/operationsWorkspace'

export default defineEventHandler(async (event): Promise<OpsMediaResponse> => {
  const query = getQuery(event)
  const role = getHeader(event, 'x-dashboard-role') || 'Admin'
  const allowedInternal = ['Admin', 'Technician', 'Inventory_Manager'].includes(role)
  const assetId = typeof query.asset_id === 'string' && query.asset_id.trim() ? query.asset_id.trim() : undefined
  const jobCardId = typeof query.job_card_id === 'string' && query.job_card_id.trim() ? query.job_card_id.trim() : undefined
  const photoTag = typeof query.photo_tag === 'string' && query.photo_tag.trim() ? query.photo_tag.trim() : undefined

  const { apiBase } = getPurveyorBackendConfig(event)

  if (apiBase) {
    try {
      const endpoint = jobCardId
        ? `${apiBase}/api/ops/job-cards/${encodeURIComponent(jobCardId)}/attachments`
        : `${apiBase}/api/ops/chat/attachments`

      const params = new URLSearchParams()
      if (assetId && !jobCardId) params.set('asset_id', assetId)
      if (photoTag) params.set('photo_tag', photoTag)

      const url = params.toString() ? `${endpoint}?${params.toString()}` : endpoint
      const live = await $fetch<{
        attachments?: OpsAttachmentRecord[]
        include_internal?: boolean
        server_time_utc?: string
      }>(url, {
        headers: buildPurveyorAdminHeaders(event),
        timeout: 4500,
      })

      if (live && Array.isArray(live.attachments)) {
        const filtered = live.attachments
          .filter(item => allowedInternal || item.visibility !== 'Internal_Ops_Only')
          .map((item) => {
            const proxyUrl = `/api/operations/attachments/${encodeURIComponent(item.attachment_id)}`
            const rawUrl = item.remote_url || ''
            const needsAuthProxy =
              !rawUrl ||
              rawUrl.includes('media.purveyor.ops') ||
              rawUrl.includes('/api/ops/chat/attachments/')
            return {
              ...item,
              asset_name: item.asset_name || item.asset_id,
              uploaded_by_name: item.uploaded_by_name || item.uploaded_by_id || item.uploaded_by_role,
              preview_url: needsAuthProxy ? proxyUrl : rawUrl,
              thumbnail_url: needsAuthProxy ? proxyUrl : item.thumbnail_url,
              remote_url: needsAuthProxy ? proxyUrl : rawUrl,
            }
          })

        return {
          data_source: 'live',
          role,
          include_internal: allowedInternal && (live.include_internal ?? true),
          attachments: filtered,
          count: filtered.length,
          server_time_utc: live.server_time_utc || new Date().toISOString(),
        }
      }
    } catch {
      // Fall back to KES preview attachments while backend is offline
    }
  }

  let seed = buildSeedOperationsAttachments(assetId)
  if (jobCardId) {
    seed = seed.filter(item => item.job_card_id === jobCardId)
  }
  if (photoTag) {
    seed = seed.filter(item => item.photo_tag === photoTag)
  }
  seed = seed.filter(item => allowedInternal || item.visibility !== 'Internal_Ops_Only')

  return {
    data_source: 'preview',
    role,
    include_internal: allowedInternal,
    attachments: seed,
    count: seed.length,
    server_time_utc: new Date().toISOString(),
  }
})
