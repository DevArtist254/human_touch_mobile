"""Docker-volume-backed Photo & Technical Data Sheet Storage Service.

All photos (job attachments, baseline meter photos, CameraX volume captures) and
technical data sheets (PDF / image spec sheets) uploaded from the Dashboard or
Android App are stored in dedicated Docker volumes mounted on the backend container
(`PURVEYOR_PHOTOS_DIR` and `PURVEYOR_DATASHEETS_DIR`) and read back exclusively
through authenticated backend endpoints.
"""

from __future__ import annotations

import hashlib
from pathlib import Path
import re
from typing import Any, Optional
import uuid

from .database import PurveyorDatabase
from .models import SubjectType
from .service import AuthServiceError, PurveyorAuthService
from .time_authority import ensure_utc


_PHOTO_EXT_TO_MIME = {
    "jpg": "image/jpeg",
    "png": "image/png",
    "webp": "image/webp",
    "mp4": "video/mp4",
    "webm": "video/webm",
}

_DATASHEET_EXT_TO_MIME = {
    "pdf": "application/pdf",
    "jpg": "image/jpeg",
    "png": "image/png",
    "webp": "image/webp",
}

_ALLOWED_PHOTO_CATEGORIES = frozenset({
    "baseline_meter",
    "meter_capture",
    "job_evidence",
    "asset_photo",
    "work_done_completion",
    "work_done_evidence",
    "work_done_video",
    "general",
})


def sanitize_storage_segment(raw: str, fallback: str = "general") -> str:
    cleaned = re.sub(r"[^A-Za-z0-9_-]+", "-", (raw or "").strip()).strip("-")
    return cleaned[:64] or fallback


def detect_photo_ext(file_bytes: bytes) -> Optional[str]:
    if file_bytes.startswith(b"\xff\xd8\xff"):
        return "jpg"
    if file_bytes.startswith(b"\x89PNG\r\n\x1a\n"):
        return "png"
    if len(file_bytes) >= 12 and file_bytes[:4] == b"RIFF" and file_bytes[8:12] == b"WEBP":
        return "webp"
    # ISO Base Media File Format (MP4 / MOV / 3GP) — 'ftyp' box at bytes 4..8
    if len(file_bytes) >= 12 and file_bytes[4:8] == b"ftyp":
        return "mp4"
    # EBML / WebM video container
    if len(file_bytes) >= 4 and file_bytes[:4] == b"\x1a\x45\xdf\xa3":
        return "webm"
    return None


def detect_datasheet_ext(file_bytes: bytes) -> Optional[str]:
    if file_bytes.startswith(b"%PDF-"):
        return "pdf"
    return detect_photo_ext(file_bytes)


def resolve_volume_dir(configured_dir: str, db_path: str, default_subdir: str) -> Optional[Path]:
    """Resolves the Docker volume directory on disk, or None for pure in-memory test mode."""
    if configured_dir:
        return Path(configured_dir).resolve()
    if not db_path or db_path == ":memory:":
        return None
    return (Path(db_path).resolve().parent / default_subdir).resolve()


class MediaVolumeStorageService:
    """Stores and serves photos & asset technical data sheets from backend Docker volumes."""

    def __init__(
        self,
        auth_service: PurveyorAuthService,
        db: PurveyorDatabase,
    ) -> None:
        self.auth = auth_service
        self.db = db
        self._memory_photos: dict[str, tuple[bytes, str, str]] = {}
        self._memory_datasheets: dict[str, tuple[bytes, str, str]] = {}
        cfg = auth_service.config
        self._photos_dir = resolve_volume_dir(cfg.photos_dir, cfg.database_path, "photos")
        self._datasheets_dir = resolve_volume_dir(cfg.datasheets_dir, cfg.database_path, "datasheets")

    @property
    def photos_dir(self) -> Optional[Path]:
        return self._photos_dir

    @property
    def datasheets_dir(self) -> Optional[Path]:
        return self._datasheets_dir

    @staticmethod
    def _is_external_role(role: str) -> bool:
        return role in {SubjectType.OPERATOR.value, SubjectType.CLIENT_SIGNER.value}

    def _enforce_asset_scope(self, asset_id: str, actor_role: str, scoped_asset_id: Optional[str]) -> None:
        if self._is_external_role(actor_role):
            if not scoped_asset_id or scoped_asset_id != asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped {actor_role} session is restricted to {scoped_asset_id} and cannot access {asset_id}",
                )

    def _build_content_url(self, path: str) -> str:
        public_base = (self.auth.config.public_base_url or "").strip().rstrip("/")
        if public_base:
            return f"{public_base}{path}"
        return path

    @staticmethod
    def _write_confined_bytes(root: Path, rel_path: str, data: bytes) -> None:
        root_resolved = root.resolve()
        target = (root_resolved / rel_path).resolve()
        try:
            target.relative_to(root_resolved)
        except ValueError as exc:
            raise AuthServiceError(400, "INVALID_STORAGE_PATH", "Resolved storage path escapes volume root") from exc
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(data)

    @staticmethod
    def _read_confined_bytes(root: Path, rel_path: str) -> Optional[bytes]:
        root_resolved = root.resolve()
        target = (root_resolved / rel_path).resolve()
        try:
            target.relative_to(root_resolved)
        except ValueError:
            return None
        if not target.is_file():
            return None
        return target.read_bytes()

    # --- Standalone Asset & Meter Photos (Docker Volume: PURVEYOR_PHOTOS_DIR) ---

    def upload_photo(
        self,
        *,
        asset_id: str,
        category: str,
        actor_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
        file_bytes: bytes,
        filename: str = "photo.jpg",
    ) -> dict[str, Any]:
        clean_asset_id = asset_id.strip()
        if not clean_asset_id:
            raise AuthServiceError(400, "ASSET_ID_REQUIRED", "asset_id is required")
        self._enforce_asset_scope(clean_asset_id, actor_role, scoped_asset_id)

        if not file_bytes:
            raise AuthServiceError(400, "EMPTY_PHOTO_UPLOAD", "Photo file content is required")
        max_bytes = self.auth.config.max_upload_bytes
        if len(file_bytes) > max_bytes:
            raise AuthServiceError(
                413,
                "PHOTO_TOO_LARGE",
                f"Photo exceeds maximum allowed size of {max_bytes} bytes",
            )

        safe_ext = detect_photo_ext(file_bytes)
        if safe_ext is None:
            raise AuthServiceError(
                400,
                "INVALID_PHOTO_TYPE",
                "Only JPEG, PNG, WebP images and MP4/WebM video clips are permitted",
            )

        clean_category = (category or "general").strip().lower()
        if clean_category not in _ALLOWED_PHOTO_CATEGORIES:
            clean_category = "general"

        content_type = _PHOTO_EXT_TO_MIME[safe_ext]
        photo_id = f"pho-{uuid.uuid4().hex[:12]}"
        asset_seg = sanitize_storage_segment(clean_asset_id, "asset")
        rel_path = f"photos/{asset_seg}/{photo_id}.{safe_ext}"
        safe_filename = f"{sanitize_storage_segment(Path(filename or photo_id).stem, photo_id)}.{safe_ext}"
        sha256_hash = hashlib.sha256(file_bytes).hexdigest()
        now = ensure_utc(self.auth.now())

        if self._photos_dir is None:
            self._memory_photos[photo_id] = (file_bytes, content_type, safe_filename)
        else:
            self._write_confined_bytes(self._photos_dir, rel_path, file_bytes)

        record = self.db.save_stored_photo(
            {
                "photo_id": photo_id,
                "asset_id": clean_asset_id,
                "category": clean_category,
                "filename": safe_filename,
                "content_type": content_type,
                "file_size_bytes": len(file_bytes),
                "sha256_hash": sha256_hash,
                "storage_rel_path": rel_path,
                "uploaded_by_id": actor_id,
                "uploaded_by_role": actor_role,
                "created_at": now,
            }
        )
        content_path = f"/api/ops/photos/{photo_id}/content"
        enriched = {
            **record,
            "content_path": content_path,
            "content_url": self._build_content_url(content_path),
        }
        return {
            "photo": enriched,
            "content_path": content_path,
            "content_url": enriched["content_url"],
            "storage_volume": str(self._photos_dir) if self._photos_dir else "memory",
            "server_time_utc": now.isoformat(),
        }

    def list_photos(
        self,
        *,
        actor_role: str,
        scoped_asset_id: Optional[str],
        asset_id: Optional[str] = None,
        category: Optional[str] = None,
    ) -> dict[str, Any]:
        target_asset = asset_id.strip() if asset_id else None
        if self._is_external_role(actor_role):
            if not scoped_asset_id:
                raise AuthServiceError(403, "ASSET_SCOPE_VIOLATION", "Missing scoped_asset_id")
            if target_asset and target_asset != scoped_asset_id:
                raise AuthServiceError(
                    403,
                    "ASSET_SCOPE_VIOLATION",
                    f"Scoped {actor_role} session cannot list photos for {target_asset}",
                )
            target_asset = scoped_asset_id

        rows = self.db.list_stored_photos(asset_id=target_asset, category=category)
        items = []
        for row in rows:
            content_path = f"/api/ops/photos/{row['photo_id']}/content"
            items.append({
                **row,
                "content_path": content_path,
                "content_url": self._build_content_url(content_path),
            })
        return {
            "photos": items,
            "count": len(items),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def get_photo_content(
        self,
        *,
        photo_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
    ) -> tuple[bytes, str, str]:
        record = self.db.get_stored_photo(photo_id)
        if not record:
            raise AuthServiceError(404, "PHOTO_NOT_FOUND", f"Photo {photo_id} not found")
        self._enforce_asset_scope(record["asset_id"], actor_role, scoped_asset_id)

        if photo_id in self._memory_photos:
            return self._memory_photos[photo_id]
        if self._photos_dir is not None:
            data = self._read_confined_bytes(self._photos_dir, record["storage_rel_path"])
            if data is not None:
                return data, record["content_type"], record["filename"]
        raise AuthServiceError(404, "PHOTO_CONTENT_NOT_FOUND", f"No stored bytes found for photo {photo_id}")

    # --- Technical Data Sheets (Docker Volume: PURVEYOR_DATASHEETS_DIR) ---

    def upload_datasheet(
        self,
        *,
        asset_id: str,
        title: str,
        actor_id: str,
        actor_role: str,
        file_bytes: bytes,
        filename: str = "datasheet.pdf",
    ) -> dict[str, Any]:
        if actor_role not in {"Admin", SubjectType.TECHNICIAN.value}:
            raise AuthServiceError(
                403,
                "DATASHEET_UPLOAD_FORBIDDEN",
                f"Role '{actor_role}' is not allowed to upload asset technical data sheets",
            )
        clean_asset_id = asset_id.strip()
        if not clean_asset_id:
            raise AuthServiceError(400, "ASSET_ID_REQUIRED", "asset_id is required")
        if not file_bytes:
            raise AuthServiceError(400, "EMPTY_DATASHEET_UPLOAD", "Data sheet file content is required")

        max_bytes = self.auth.config.max_datasheet_bytes
        if len(file_bytes) > max_bytes:
            raise AuthServiceError(
                413,
                "DATASHEET_TOO_LARGE",
                f"Data sheet exceeds maximum allowed size of {max_bytes} bytes",
            )

        safe_ext = detect_datasheet_ext(file_bytes)
        if safe_ext is None:
            raise AuthServiceError(
                400,
                "INVALID_DATASHEET_TYPE",
                "Only PDF, JPEG, PNG, and WebP technical data sheets are permitted",
            )

        content_type = _DATASHEET_EXT_TO_MIME[safe_ext]
        datasheet_id = f"ds-{uuid.uuid4().hex[:12]}"
        asset_seg = sanitize_storage_segment(clean_asset_id, "asset")
        rel_path = f"{asset_seg}/{datasheet_id}.{safe_ext}"
        orig_stem = Path(filename or datasheet_id).stem
        safe_filename = f"{sanitize_storage_segment(orig_stem, datasheet_id)}.{safe_ext}"
        clean_title = (title or orig_stem or f"{clean_asset_id} Technical Data Sheet").strip()[:160]
        sha256_hash = hashlib.sha256(file_bytes).hexdigest()
        now = ensure_utc(self.auth.now())

        if self._datasheets_dir is None:
            self._memory_datasheets[datasheet_id] = (file_bytes, content_type, safe_filename)
        else:
            self._write_confined_bytes(self._datasheets_dir, rel_path, file_bytes)

        record = self.db.save_asset_datasheet(
            {
                "datasheet_id": datasheet_id,
                "asset_id": clean_asset_id,
                "title": clean_title,
                "filename": safe_filename,
                "content_type": content_type,
                "file_size_bytes": len(file_bytes),
                "sha256_hash": sha256_hash,
                "storage_rel_path": rel_path,
                "uploaded_by_id": actor_id,
                "uploaded_by_role": actor_role,
                "created_at": now,
            }
        )
        content_path = f"/api/ops/datasheets/{datasheet_id}/content"
        content_url = self._build_content_url(content_path)

        # Keep any commissioned/draft Asset System Build data_sheet.spec_sheet_url pointing to the latest uploaded sheet
        self.db.update_asset_build_spec_sheet_url(clean_asset_id, content_url)

        enriched = {
            **record,
            "content_path": content_path,
            "content_url": content_url,
        }
        return {
            "datasheet": enriched,
            "content_path": content_path,
            "content_url": content_url,
            "storage_volume": str(self._datasheets_dir) if self._datasheets_dir else "memory",
            "server_time_utc": now.isoformat(),
        }

    def list_datasheets(
        self,
        *,
        asset_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
    ) -> dict[str, Any]:
        clean_asset_id = asset_id.strip()
        self._enforce_asset_scope(clean_asset_id, actor_role, scoped_asset_id)
        rows = self.db.list_asset_datasheets(asset_id=clean_asset_id)
        items = []
        for row in rows:
            content_path = f"/api/ops/datasheets/{row['datasheet_id']}/content"
            items.append({
                **row,
                "content_path": content_path,
                "content_url": self._build_content_url(content_path),
            })
        return {
            "asset_id": clean_asset_id,
            "datasheets": items,
            "count": len(items),
            "server_time_utc": ensure_utc(self.auth.now()).isoformat(),
        }

    def get_datasheet_content(
        self,
        *,
        datasheet_id: str,
        actor_role: str,
        scoped_asset_id: Optional[str],
    ) -> tuple[bytes, str, str]:
        record = self.db.get_asset_datasheet(datasheet_id)
        if not record:
            raise AuthServiceError(404, "DATASHEET_NOT_FOUND", f"Data sheet {datasheet_id} not found")
        self._enforce_asset_scope(record["asset_id"], actor_role, scoped_asset_id)

        if datasheet_id in self._memory_datasheets:
            return self._memory_datasheets[datasheet_id]
        if self._datasheets_dir is not None:
            data = self._read_confined_bytes(self._datasheets_dir, record["storage_rel_path"])
            if data is not None:
                return data, record["content_type"], record["filename"]
        raise AuthServiceError(
            404,
            "DATASHEET_CONTENT_NOT_FOUND",
            f"No stored file found for data sheet {datasheet_id}",
        )
