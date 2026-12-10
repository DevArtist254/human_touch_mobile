"""Geofence evaluation utilities using Haversine distance and GPS accuracy bounds."""

from __future__ import annotations

from dataclasses import dataclass
import math
from typing import Optional

EARTH_RADIUS_M = 6_371_000.0


@dataclass(frozen=True)
class GeofenceEvaluation:
    distance_from_site_m: float
    effective_distance_m: float
    within_geofence: bool
    accuracy_exceeded: bool
    is_mock_location: bool
    reason: Optional[str] = None


def haversine_distance_m(lat1: float, lng1: float, lat2: float, lng2: float) -> float:
    """Compute great-circle distance in meters between two WGS84 coordinates."""
    phi1 = math.radians(lat1)
    phi2 = math.radians(lat2)
    d_phi = math.radians(lat2 - lat1)
    d_lambda = math.radians(lng2 - lng1)

    a = (
        math.sin(d_phi / 2.0) ** 2
        + math.cos(phi1) * math.cos(phi2) * math.sin(d_lambda / 2.0) ** 2
    )
    c = 2.0 * math.atan2(math.sqrt(a), math.sqrt(max(0.0, 1.0 - a)))
    return EARTH_RADIUS_M * c


def evaluate_geofence(
    lat: float,
    lng: float,
    accuracy_m: float,
    is_mock_location: bool,
    site_lat: float,
    site_lng: float,
    geofence_radius_m: float,
    max_accuracy_m: float = 500.0,
) -> GeofenceEvaluation:
    """Evaluate whether a GPS reading satisfies a site's geofence with drift tolerance.

    Effective check: allow if (distance - accuracy_m) <= geofence_radius_m,
    provided accuracy_m <= max_accuracy_m and not is_mock_location.
    """
    distance = haversine_distance_m(lat, lng, site_lat, site_lng)
    effective_distance = max(0.0, distance - accuracy_m)
    accuracy_exceeded = accuracy_m > max_accuracy_m

    if is_mock_location:
        return GeofenceEvaluation(
            distance_from_site_m=round(distance, 2),
            effective_distance_m=round(effective_distance, 2),
            within_geofence=False,
            accuracy_exceeded=accuracy_exceeded,
            is_mock_location=True,
            reason="MOCK_LOCATION_DETECTED",
        )

    if accuracy_exceeded:
        return GeofenceEvaluation(
            distance_from_site_m=round(distance, 2),
            effective_distance_m=round(effective_distance, 2),
            within_geofence=False,
            accuracy_exceeded=True,
            is_mock_location=False,
            reason="LOCATION_ACCURACY_TOO_LOW",
        )

    within = effective_distance <= geofence_radius_m
    return GeofenceEvaluation(
        distance_from_site_m=round(distance, 2),
        effective_distance_m=round(effective_distance, 2),
        within_geofence=within,
        accuracy_exceeded=False,
        is_mock_location=False,
        reason=None if within else "OUTSIDE_GEOFENCE",
    )
