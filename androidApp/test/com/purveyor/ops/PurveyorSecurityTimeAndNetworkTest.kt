package com.purveyor.ops

import com.purveyor.ops.network.AssetScopeViolationException
import com.purveyor.ops.network.OfflineSyncQueue
import com.purveyor.ops.network.PurveyorHttpClientFactory
import com.purveyor.ops.network.QueuedActionType
import com.purveyor.ops.network.QueuedOperationalEvent
import com.purveyor.ops.network.SyncBatchResult
import com.purveyor.ops.network.SyncTransport
import com.purveyor.ops.security.AuthEventBus
import com.purveyor.ops.security.AuthSessionEvent
import com.purveyor.ops.security.DeviceIdentityProvider
import com.purveyor.ops.security.EncryptedTokenStore
import com.purveyor.ops.security.GeoFix
import com.purveyor.ops.security.GeofenceCalculator
import com.purveyor.ops.security.InMemoryKeyValueStore
import com.purveyor.ops.security.LocationPermissionState
import com.purveyor.ops.security.LocationProvider
import com.purveyor.ops.security.LocationResult
import com.purveyor.ops.security.StoredAuthSession
import com.purveyor.ops.security.SubjectRole
import com.purveyor.ops.time.ClockSource
import com.purveyor.ops.time.IsoUtcTime
import com.purveyor.ops.time.JobTimerPhase
import com.purveyor.ops.time.MonotonicJobTimer
import com.purveyor.ops.time.TimeAuthorityClock
import com.purveyor.ops.ui.AppEntryMode
import com.purveyor.ops.ui.AppModeRouter
import com.purveyor.ops.ui.PermittedAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeClockSource(
    var wallMs: Long,
    var monoMs: Long,
) : ClockSource {
    override fun wallClockEpochMs(): Long = wallMs
    override fun elapsedRealtimeMs(): Long = monoMs

    fun advanceBothMs(deltaMs: Long) {
        wallMs += deltaMs
        monoMs += deltaMs
    }
}

private class FakeLocationProvider(
    var result: LocationResult,
) : LocationProvider {
    override fun checkPermissionState(): LocationPermissionState = LocationPermissionState.GRANTED_FINE
    override suspend fun getCurrentFix(): LocationResult = result
}

class PurveyorSecurityTimeAndNetworkTest {

    @Test
    fun `device identity persists stable id and metadata`() {
        val store = InMemoryKeyValueStore()
        val p1 = DeviceIdentityProvider(
            store = store,
            appVersion = "2.4.0",
            manufacturerProvider = { "Google" },
            modelProvider = { "Pixel 9" },
            osVersionProvider = { "15" },
            sdkIntProvider = { 35 },
        )
        val id1 = p1.getOrCreateDeviceId()
        assertTrue(id1.startsWith("purv-and-"))

        val p2 = DeviceIdentityProvider(store = store, appVersion = "2.4.0")
        assertEquals(id1, p2.getOrCreateDeviceId())
        assertEquals("Pixel 9", p1.getDeviceMetadata().model)
        assertEquals("2.4.0", p1.getDeviceMetadata().appVersion)
    }

    @Test
    fun `monotonic timer and server time authority resist wall clock tampering and process death`() {
        val initialServerEpoch = IsoUtcTime.parseToEpochMs("2026-12-09T12:00:00.000Z")
        val fakeClock = FakeClockSource(wallMs = initialServerEpoch, monoMs = 500_000L)
        val authority = TimeAuthorityClock(fakeClock, skewWarningThresholdSeconds = 300.0)
        authority.syncFromServerIsoUtc("2026-12-09T12:00:00.000Z")

        val timer = MonotonicJobTimer(authority)
        timer.startOrResumeActive()

        // 20 minutes pass normally
        fakeClock.advanceBothMs(20 * 60_000L)
        // User tampers with phone clock: sets wall clock backwards 2 hours!
        fakeClock.wallMs -= 2 * 3_600_000L

        val envelope = authority.captureEnvelope()
        assertTrue(envelope.localClockSkewWarning)
        assertTrue(authority.detectLocalClockSkewSeconds() >= 7199.0)

        // Start 10-minute break
        timer.startBreak()
        fakeClock.advanceBothMs(10 * 60_000L)

        // Simulate process death & restoration from checkpoint
        val checkpoint = timer.checkpoint()
        val restoredTimer = MonotonicJobTimer(authority, initialCheckpoint = checkpoint)
        fakeClock.advanceBothMs(5 * 60_000L) // 5 more minutes of break
        restoredTimer.startOrResumeActive()
        fakeClock.advanceBothMs(15 * 60_000L) // 15 more minutes active
        val finalSnapshot = restoredTimer.stop()

        assertEquals(JobTimerPhase.IDLE, finalSnapshot.phase)
        assertEquals(35 * 60_000L, finalSnapshot.activeDurationMs)
        assertEquals(15 * 60_000L, finalSnapshot.breakDurationMs)
    }

    @Test
    fun `offline sync queue preserves monotonic intervals and idempotency across retries`() {
        val baseEpoch = IsoUtcTime.parseToEpochMs("2026-12-09T12:00:00.000Z")
        val fakeClock = FakeClockSource(wallMs = baseEpoch, monoMs = 1_000_000L)
        val authority = TimeAuthorityClock(fakeClock)
        val queue = OfflineSyncQueue(authority)

        val e1 = queue.enqueue(
            actionType = QueuedActionType.TIMER_EVENT,
            assetId = "ASSET-100",
            stateTransition = "ACTIVE_START",
            idempotencyKey = "idem-1",
        )
        // Duplicate key locally must not create second item
        queue.enqueue(
            actionType = QueuedActionType.TIMER_EVENT,
            assetId = "ASSET-100",
            stateTransition = "ACTIVE_START",
            idempotencyKey = "idem-1",
        )
        assertEquals(1, queue.pendingCount())
        assertNull(e1.reconstructedDurationMs())

        // Advance monotonic 30 min while wall clock jumps backwards 1 hour
        fakeClock.monoMs += 1_800_000L
        fakeClock.wallMs -= 3_600_000L

        val e2 = queue.enqueue(
            actionType = QueuedActionType.TIMER_EVENT,
            assetId = "ASSET-100",
            stateTransition = "BREAK_START",
            idempotencyKey = "idem-2",
        )
        assertEquals(1_800_000L, e2.reconstructedDurationMs())
        assertEquals(1_800_000L, queue.totalLocalReconstructedDurationMs())

        // First flush fails -> queue must retain all pending events
        assertFailsWith<IOException> {
            queue.flush(object : SyncTransport {
                override fun sendBatch(events: List<QueuedOperationalEvent>): SyncBatchResult {
                    throw IOException("Offline")
                }
            })
        }
        assertEquals(2, queue.pendingCount())

        // Second flush succeeds -> confirmed keys are removed
        val result = queue.flush(object : SyncTransport {
            override fun sendBatch(events: List<QueuedOperationalEvent>): SyncBatchResult {
                return SyncBatchResult(
                    syncedKeys = events.map { it.idempotencyKey }.toSet(),
                    serverReceivedAtIsoUtc = "2026-12-09T12:30:00.000Z",
                    totalReconstructedDurationMs = 1_800_000L,
                )
            }
        })
        assertEquals(2, result.syncedKeys.size)
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun `geofence calculator enforces accuracy tolerance cap and mock location flagging`() {
        val siteLat = -1.292100
        val siteLng = 36.821900

        // ~222m north, accuracy 30m -> (222 - 30) = 192m <= 200m -> within geofence
        val driftCheck = GeofenceCalculator.evaluate(
            fix = GeoFix(siteLat + 0.0020, siteLng, accuracyMeters = 30f, isFromMockProvider = false),
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusMeters = 200.0,
        )
        assertTrue(driftCheck.withinGeofence)

        // Mock location rejected even at exact site coordinates
        val mockCheck = GeofenceCalculator.evaluate(
            fix = GeoFix(siteLat, siteLng, accuracyMeters = 5f, isFromMockProvider = true),
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusMeters = 200.0,
        )
        assertFalse(mockCheck.withinGeofence)
        assertTrue(mockCheck.isMockLocation)

        // Excessive GPS accuracy (> 500m) rejected
        val lowAccCheck = GeofenceCalculator.evaluate(
            fix = GeoFix(siteLat, siteLng, accuracyMeters = 650f, isFromMockProvider = false),
            siteLat = siteLat,
            siteLng = siteLng,
            geofenceRadiusMeters = 200.0,
        )
        assertFalse(lowAccCheck.withinGeofence)
        assertTrue(lowAccCheck.accuracyExceeded)
    }

    @Test
    fun `token authenticator refreshes geo-bound token on 401 and retries request once`() {
        val server = MockWebServer()
        server.start()
        try {
            // 1. Initial call -> 401 expired
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error_code":"TOKEN_EXPIRED"}"""))
            // 2. /auth/refresh -> 200 with rotated tokens
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "access_token": "new-access-tok",
                      "refresh_token": "new-refresh-tok",
                      "server_issued_at": "2026-12-09T12:15:00Z"
                    }
                    """.trimIndent(),
                ),
            )
            // 3. Retried original call -> 200 OK
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"ok"}"""))

            val tokenStore = EncryptedTokenStore(InMemoryKeyValueStore())
            tokenStore.saveSession(
                StoredAuthSession(
                    sessionId = "sess-1",
                    subjectId = "tech_001",
                    role = SubjectRole.TECHNICIAN,
                    accessToken = "old-access-tok",
                    refreshToken = "old-refresh-tok",
                    deviceId = "dev-android-001",
                ),
            )
            val deviceIdentity = DeviceIdentityProvider(InMemoryKeyValueStore())
            val locationProvider = FakeLocationProvider(
                LocationResult.Success(GeoFix(-1.2921, 36.8219, 12f, isFromMockProvider = false)),
            )
            val fakeClock = FakeClockSource(
                wallMs = IsoUtcTime.parseToEpochMs("2026-12-09T12:15:00.000Z"),
                monoMs = 900_000L,
            )
            val timeClock = TimeAuthorityClock(fakeClock)
            val eventBus = AuthEventBus()

            val client = PurveyorHttpClientFactory.create(
                baseUrl = server.url("/").toString(),
                tokenStore = tokenStore,
                deviceIdentityProvider = deviceIdentity,
                locationProvider = locationProvider,
                timeClock = timeClock,
                eventBus = eventBus,
            )

            val response = client.newCall(
                Request.Builder().url(server.url("/assets/ASSET-100/status")).get().build(),
            ).execute()

            assertEquals(200, response.code)
            assertEquals("new-access-tok", tokenStore.getSession()?.accessToken)
            assertEquals("new-refresh-tok", tokenStore.getSession()?.refreshToken)
            assertNotEquals("old-refresh-tok", tokenStore.getSession()?.refreshToken)
            assertTrue(timeClock.isSyncedWithServer)

            val firstReq = server.takeRequest()
            assertEquals("Bearer old-access-tok", firstReq.getHeader("Authorization"))
            assertEquals("dev-android-001", firstReq.getHeader("X-Device-Id"))

            val refreshReq = server.takeRequest()
            assertEquals("/auth/refresh", refreshReq.path)
            val refreshJson = JSONObject(refreshReq.body.readUtf8())
            assertEquals("old-refresh-tok", refreshJson.getString("refresh_token"))
            assertEquals(-1.2921, refreshJson.getJSONObject("location").getDouble("lat"))
            assertEquals(900_000L, refreshJson.getLong("monotonic_elapsed_ms"))

            val retryReq = server.takeRequest()
            assertEquals("Bearer new-access-tok", retryReq.getHeader("Authorization"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `token authenticator routes to locked mode on DEVICE_REVOKED and OUTSIDE_GEOFENCE`() {
        runBlocking {
            val server = MockWebServer()
            server.start()
            try {
                // Case A: Technician refresh rejected with 403 DEVICE_REVOKED
                server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error_code":"TOKEN_EXPIRED"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(403).setBody(
                        """{"error_code":"DEVICE_REVOKED","message":"Device reported lost/stolen"}""",
                    ),
                )

                val tokenStore = EncryptedTokenStore(InMemoryKeyValueStore())
                tokenStore.saveSession(
                    StoredAuthSession(
                        sessionId = "sess-tech",
                        subjectId = "tech_001",
                        role = SubjectRole.TECHNICIAN,
                        accessToken = "expired-tech",
                        refreshToken = "refresh-tech",
                        deviceId = "dev-stolen-99",
                    ),
                )
                val eventBus = AuthEventBus()
                val client = PurveyorHttpClientFactory.create(
                    baseUrl = server.url("/").toString(),
                    tokenStore = tokenStore,
                    deviceIdentityProvider = DeviceIdentityProvider(InMemoryKeyValueStore()),
                    locationProvider = FakeLocationProvider(LocationResult.Success(GeoFix(-1.29, 36.82, 10f, false))),
                    timeClock = TimeAuthorityClock(FakeClockSource(1_700_000_000_000L, 1000L)),
                    eventBus = eventBus,
                )

                val resp = client.newCall(Request.Builder().url(server.url("/erp/billing-rates")).get().build()).execute()
                assertEquals(401, resp.code)
                assertNull(tokenStore.getSession())

                val evt = eventBus.events.first()
                assertTrue(evt is AuthSessionEvent.DeviceRevoked)
                val lockedMode = AppModeRouter.handleSecurityEvent(evt)
                assertTrue(lockedMode is AppEntryMode.SecurityLocked)
                assertEquals("DEVICE_REVOKED", lockedMode.lockReasonCode)
                assertTrue(lockedMode.requiresDeviceReApproval)

                // Case B: Operator scoped session hits 403 OUTSIDE_GEOFENCE on refresh
                server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error_code":"TOKEN_EXPIRED"}"""))
                server.enqueue(
                    MockResponse().setResponseCode(403).setBody(
                        """{"error_code":"OUTSIDE_GEOFENCE","message":"Outside machine site geofence"}""",
                    ),
                )
                tokenStore.saveSession(
                    StoredAuthSession(
                        sessionId = "sess-op",
                        subjectId = "+254700111222",
                        role = SubjectRole.OPERATOR,
                        accessToken = "expired-op",
                        refreshToken = "refresh-op",
                        scopedAssetId = "ASSET-100",
                    ),
                )
                val opResp = client.newCall(Request.Builder().url(server.url("/assets/ASSET-100/status")).get().build()).execute()
                assertEquals(401, opResp.code)

                val geoEvt = eventBus.events.first()
                assertTrue(geoEvt is AuthSessionEvent.OutsideGeofence)
                val geoLocked = AppModeRouter.handleSecurityEvent(geoEvt)
                assertTrue(geoLocked is AppEntryMode.SecurityLocked)
                assertEquals("OUTSIDE_GEOFENCE", geoLocked.lockReasonCode)
                assertEquals("ASSET-100", geoLocked.scopedAssetId)

                // Case C: Client-side scope guard blocks cross-asset and ERP calls for Operator token
                assertFailsWith<AssetScopeViolationException> {
                    client.newCall(Request.Builder().url(server.url("/assets/ASSET-200/status")).get().build()).execute()
                }
                assertFailsWith<AssetScopeViolationException> {
                    client.newCall(Request.Builder().url(server.url("/erp/billing-rates")).get().build()).execute()
                }
            } finally {
                server.shutdown()
            }
        }
    }

    @Test
    fun `app mode router enforces strict separation between technician and qr scoped roles`() {
        val opSession = StoredAuthSession(
            sessionId = "s-op",
            subjectId = "sam@client.co",
            role = SubjectRole.OPERATOR,
            accessToken = "a",
            refreshToken = "r",
            scopedAssetId = "ASSET-100",
        )
        val opMode = AppModeRouter.resolveEntryMode(opSession) as AppEntryMode.ClientOperatorScopedWorkspace
        assertEquals("ASSET-100", opMode.scopedAssetId)
        assertTrue(PermittedAction.SUBMIT_OPERATOR_METER_LOG in opMode.allowedActions)
        assertFalse(PermittedAction.VIEW_BILLING_BREAKDOWN in opMode.allowedActions)
        assertFalse(PermittedAction.ACCESS_ERP_STOCK_INVOICES in opMode.allowedActions)
        assertFalse(PermittedAction.SIGN_OFF_JOB_CARD in opMode.allowedActions)
        assertTrue(AppModeRouter.canAccessAsset(opSession, "ASSET-100"))
        assertFalse(AppModeRouter.canAccessAsset(opSession, "ASSET-200"))
        assertFalse(AppModeRouter.canAccessInternalBillingOrErp(opSession))

        val signerSession = opSession.copy(role = SubjectRole.CLIENT_SIGNER)
        val signerMode = AppModeRouter.resolveEntryMode(signerSession) as AppEntryMode.ClientOperatorScopedWorkspace
        assertTrue(PermittedAction.SIGN_OFF_JOB_CARD in signerMode.allowedActions)
        assertFalse(PermittedAction.SUBMIT_OPERATOR_METER_LOG in signerMode.allowedActions)

        val techSession = StoredAuthSession(
            sessionId = "s-tech",
            subjectId = "tech_001",
            role = SubjectRole.TECHNICIAN,
            accessToken = "a",
            refreshToken = "r",
            deviceId = "dev-001",
        )
        val techMode = AppModeRouter.resolveEntryMode(techSession) as AppEntryMode.TechnicianWorkspace
        assertNotNull(techMode.deviceId)
        assertTrue(AppModeRouter.canAccessInternalBillingOrErp(techSession))
        assertTrue(AppModeRouter.canAccessAsset(techSession, "ASSET-200"))
    }
}
