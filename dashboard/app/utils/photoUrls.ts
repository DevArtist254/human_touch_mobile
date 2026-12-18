/**
 * Converts backend canonical `/api/ops/photos/{photoId}/content` paths
 * into the Dashboard's authenticated `/api/photos/{photoId}` proxy URL so
 * browser `<img>` tags load reliably without exposing admin keys.
 */
export function resolveDashboardPhotoUrl(rawUrl?: string | null): string {
  const trimmed = String(rawUrl || "").trim();
  if (!trimmed) return "";
  if (trimmed.startsWith("/api/photos/") || trimmed.startsWith("data:") || trimmed.startsWith("blob:")) {
    return trimmed;
  }
  const match = trimmed.match(/\/api\/ops\/photos\/([^/?#]+)\/content/i);
  if (match && match[1]) {
    return `/api/photos/${encodeURIComponent(match[1])}`;
  }
  return trimmed;
}
