package com.purveyor.ops.ui

import com.purveyor.ops.security.AuthSessionEvent
import com.purveyor.ops.security.StoredAuthSession
import com.purveyor.ops.security.SubjectRole

enum class PermittedAction {
    VIEW_ASSIGNED_JOBS,
    LOG_TRAVEL_MILESTONE,
    RUN_LIVE_WORK_TIMER,
    SUBMIT_JOB_CARD,
    VIEW_BILLING_BREAKDOWN,
    ACCESS_ERP_STOCK_INVOICES,
    VIEW_MACHINE_HEALTH,
    SUBMIT_OPERATOR_METER_LOG,
    SIGN_OFF_JOB_CARD,
}

sealed interface AppEntryMode {
    data object ModeSelector : AppEntryMode

    data class TechnicianWorkspace(
        val session: StoredAuthSession,
        val deviceId: String,
    ) : AppEntryMode

    data class ClientOperatorScopedWorkspace(
        val session: StoredAuthSession,
        val scopedAssetId: String,
        val allowedActions: Set<PermittedAction>,
    ) : AppEntryMode

    data class SecurityLocked(
        val lockReasonCode: String,
        val message: String,
        val requiresDeviceReApproval: Boolean,
        val scopedAssetId: String? = null,
    ) : AppEntryMode
}

/**
 * Strictly separates Technician Mode from QR-scoped Client/Operator Mode and routes
 * security lockouts (`403 DEVICE_REVOKED`, `403 OUTSIDE_GEOFENCE`, reuse detection).
 */
object AppModeRouter {

    private val technicianActions = setOf(
        PermittedAction.VIEW_ASSIGNED_JOBS,
        PermittedAction.LOG_TRAVEL_MILESTONE,
        PermittedAction.RUN_LIVE_WORK_TIMER,
        PermittedAction.SUBMIT_JOB_CARD,
        PermittedAction.VIEW_BILLING_BREAKDOWN,
        PermittedAction.ACCESS_ERP_STOCK_INVOICES,
        PermittedAction.VIEW_MACHINE_HEALTH,
        PermittedAction.SUBMIT_OPERATOR_METER_LOG,
        PermittedAction.SIGN_OFF_JOB_CARD,
    )

    private val operatorScopedActions = setOf(
        PermittedAction.VIEW_MACHINE_HEALTH,
        PermittedAction.SUBMIT_OPERATOR_METER_LOG,
    )

    private val clientSignerScopedActions = setOf(
        PermittedAction.VIEW_MACHINE_HEALTH,
        PermittedAction.SIGN_OFF_JOB_CARD,
    )

    fun resolveEntryMode(session: StoredAuthSession?): AppEntryMode {
        if (session == null) return AppEntryMode.ModeSelector

        return when (session.role) {
            SubjectRole.TECHNICIAN -> {
                val deviceId = session.deviceId
                if (deviceId.isNullOrBlank()) {
                    AppEntryMode.SecurityLocked(
                        lockReasonCode = "DEVICE_ID_REQUIRED",
                        message = "Technician mode requires an admin-approved registered device.",
                        requiresDeviceReApproval = true,
                    )
                } else {
                    AppEntryMode.TechnicianWorkspace(session = session, deviceId = deviceId)
                }
            }

            SubjectRole.OPERATOR -> {
                val assetId = session.scopedAssetId
                if (assetId.isNullOrBlank()) {
                    AppEntryMode.SecurityLocked(
                        lockReasonCode = "ASSET_SCOPE_MISSING",
                        message = "Operator session is missing a bound machine asset.",
                        requiresDeviceReApproval = false,
                    )
                } else {
                    AppEntryMode.ClientOperatorScopedWorkspace(
                        session = session,
                        scopedAssetId = assetId,
                        allowedActions = operatorScopedActions,
                    )
                }
            }

            SubjectRole.CLIENT_SIGNER -> {
                val assetId = session.scopedAssetId
                if (assetId.isNullOrBlank()) {
                    AppEntryMode.SecurityLocked(
                        lockReasonCode = "ASSET_SCOPE_MISSING",
                        message = "Client sign-off session is missing a bound machine asset.",
                        requiresDeviceReApproval = false,
                    )
                } else {
                    AppEntryMode.ClientOperatorScopedWorkspace(
                        session = session,
                        scopedAssetId = assetId,
                        allowedActions = clientSignerScopedActions,
                    )
                }
            }
        }
    }

    fun handleSecurityEvent(event: AuthSessionEvent): AppEntryMode = when (event) {
        is AuthSessionEvent.DeviceRevoked -> AppEntryMode.SecurityLocked(
            lockReasonCode = "DEVICE_REVOKED",
            message = event.reason,
            requiresDeviceReApproval = true,
        )
        is AuthSessionEvent.OutsideGeofence -> AppEntryMode.SecurityLocked(
            lockReasonCode = "OUTSIDE_GEOFENCE",
            message = event.reason,
            requiresDeviceReApproval = false,
            scopedAssetId = event.assetId,
        )
        is AuthSessionEvent.RefreshReuseDetected -> AppEntryMode.SecurityLocked(
            lockReasonCode = "REFRESH_TOKEN_REUSE_DETECTED",
            message = event.reason,
            requiresDeviceReApproval = false,
        )
        is AuthSessionEvent.SessionExpired -> AppEntryMode.ModeSelector
    }

    fun allowedActionsFor(role: SubjectRole): Set<PermittedAction> = when (role) {
        SubjectRole.TECHNICIAN -> technicianActions
        SubjectRole.OPERATOR -> operatorScopedActions
        SubjectRole.CLIENT_SIGNER -> clientSignerScopedActions
    }

    fun canAccessAsset(session: StoredAuthSession, targetAssetId: String): Boolean {
        return when (session.role) {
            SubjectRole.TECHNICIAN -> true
            SubjectRole.OPERATOR, SubjectRole.CLIENT_SIGNER -> session.scopedAssetId == targetAssetId
        }
    }

    fun canAccessInternalBillingOrErp(session: StoredAuthSession): Boolean =
        session.role == SubjectRole.TECHNICIAN
}
