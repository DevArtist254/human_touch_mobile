import type { H3Event } from 'h3'

export interface PurveyorBackendConfig {
  apiBase: string
  adminKey: string
}

export function getPurveyorBackendConfig(event: H3Event): PurveyorBackendConfig {
  const config = useRuntimeConfig(event)
  const apiBase = String(
    config.purveyorApiBaseUrl || process.env.PURVEYOR_API_BASE_URL || '',
  ).replace(/\/$/, '')
  const adminKey = process.env.PURVEYOR_ADMIN_API_KEY || 'purveyor-admin-key'
  return { apiBase, adminKey }
}

export function buildPurveyorAdminHeaders(
  event: H3Event,
  extra: Record<string, string> = {},
): Record<string, string> {
  const { adminKey } = getPurveyorBackendConfig(event)
  const bearerToken = getCookie(event, 'purveyor_access_token')
  const headers: Record<string, string> = {
    'X-Admin-Key': adminKey,
    ...extra,
  }
  if (bearerToken) {
    headers.Authorization = `Bearer ${bearerToken}`
  }
  return headers
}
