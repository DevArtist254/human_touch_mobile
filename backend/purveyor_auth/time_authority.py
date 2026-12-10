"""Server Time Authority, clock skew detection, and monotonic duration reconstruction."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Callable, Optional


TimeProvider = Callable[[], datetime]


def utc_now() -> datetime:
    return datetime.now(timezone.utc)


def ensure_utc(dt: datetime) -> datetime:
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


@dataclass(frozen=True)
class TimeSkewCheck:
    server_received_at: datetime
    clock_skew_seconds: Optional[float]
    clock_skew_flagged: bool


def evaluate_clock_skew(
    server_received_at: datetime,
    device_timestamp: Optional[datetime],
    threshold_seconds: float = 300.0,
    is_offline_queued: bool = False,
) -> TimeSkewCheck:
    """Compute clock skew for real-time/recent requests against the server clock.

    For offline-queued items synced later, wall-clock difference reflects offline latency
    rather than clock tampering; monotonic elapsed intervals are used instead, unless
    device_timestamp is in the future beyond threshold_seconds (impossible without tampering).
    """
    server_utc = ensure_utc(server_received_at)
    if device_timestamp is None:
        return TimeSkewCheck(
            server_received_at=server_utc,
            clock_skew_seconds=None,
            clock_skew_flagged=False,
        )

    device_utc = ensure_utc(device_timestamp)
    signed_diff_seconds = (device_utc - server_utc).total_seconds()
    abs_skew = abs(signed_diff_seconds)

    if is_offline_queued:
        # Offline items can legitimately have older timestamps, but never future timestamps
        # significantly ahead of server_received_at.
        flagged = signed_diff_seconds > threshold_seconds
        return TimeSkewCheck(
            server_received_at=server_utc,
            clock_skew_seconds=round(abs_skew, 3),
            clock_skew_flagged=flagged,
        )

    return TimeSkewCheck(
        server_received_at=server_utc,
        clock_skew_seconds=round(abs_skew, 3),
        clock_skew_flagged=abs_skew > threshold_seconds,
    )


def reconstruct_monotonic_duration_ms(
    current_monotonic_ms: int,
    previous_monotonic_ms: Optional[int],
) -> Optional[int]:
    """Reconstruct elapsed duration between two offline state transitions using monotonic clocks.

    Returns None if no previous anchor exists or if a device reboot reset the monotonic counter
    (current < previous).
    """
    if previous_monotonic_ms is None:
        return None
    delta = current_monotonic_ms - previous_monotonic_ms
    if delta < 0:
        return None
    return delta
