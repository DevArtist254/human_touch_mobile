package com.purveyor.ops.ui

import com.purveyor.ops.network.LoginLocationInput
import com.purveyor.ops.network.OkHttpAuthApiClient
import com.purveyor.ops.network.PurveyorApiException
import com.purveyor.ops.security.SubjectRole
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MachineQrLoginPhase3Test {

    @Test
    fun parsesPipeDelimitedMachineStickerPayload() {
        val parsed = MachineQrPayloadParser.parse("RO-PLANT-01|qr_4c2a8b91f3e0477fa1b2c3d4")
        assertNotNull(parsed)
        assertEquals("RO-PLANT-01", parsed.assetId)
        assertEquals("qr_4c2a8b91f3e0477fa1b2c3d4", parsed.qrTokenId)
    }

    @Test
    fun parsesPurveyorDeepLinkAndWebUrlPayloads() {
        val deepLink = MachineQrPayloadParser.parse("purveyor://qr?asset=RO-PLANT-02&token=qr_abcdef123456")
        assertNotNull(deepLink)
        assertEquals("RO-PLANT-02", deepLink.assetId)
        assertEquals("qr_abcdef123456", deepLink.qrTokenId)

        val webUrl = MachineQrPayloadParser.parse(
            "https://dashboard.devartist.art/qr?asset_id=SOFTENER-09&qr_token_id=qr_9876543210ab",
        )
        assertNotNull(webUrl)
        assertEquals("SOFTENER-09", webUrl.assetId)
        assertEquals("qr_9876543210ab", webUrl.qrTokenId)
    }

    @Test
    fun parsesJsonAndRawTokenPayloadsAndRejectsUnrelatedStrings() {
        val jsonPayload = MachineQrPayloadParser.parse("""{"asset_id":"UF-04","qr_token_id":"qr_json1234"}""")
        assertNotNull(jsonPayload)
        assertEquals("UF-04", jsonPayload.assetId)
        assertEquals("qr_json1234", jsonPayload.qrTokenId)

        val bareToken = MachineQrPayloadParser.parse("qr_99aa88bb77cc")
        assertNotNull(bareToken)
        assertNull(bareToken.assetId)
        assertEquals("qr_99aa88bb77cc", bareToken.qrTokenId)

        assertNull(MachineQrPayloadParser.parse("https://example.com/menu"))
        assertNull(MachineQrPayloadParser.parse("just random text"))
        assertNull(MachineQrPayloadParser.parse("   "))
    }

    @Test
    fun authApiClientParsesRealGeofenceRadiusAndOtpCooldownMetadata() {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "challenge_id": "chg-101",
                          "asset_id": "RO-PLANT-01",
                          "role": "Operator",
                          "channel": "sms",
                          "expires_at": "2026-12-21T21:00:00Z",
                          "resend_available_at": "2026-12-21T20:56:00Z",
                          "delivery_status": "sent",
                          "delivery_provider": "africas_talking",
                          "server_issued_at": "2026-12-21T20:55:00Z"
                        }
                        """.trimIndent(),
                    ),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                          "session_id": "sess-op-1",
                          "subject_id": "+254712345678",
                          "role": "Operator",
                          "access_token": "tok-access-1",
                          "refresh_token": "tok-refresh-1",
                          "scoped_asset_id": "RO-PLANT-01",
                          "qr_token_id": "qr_token_abc",
                          "site_lat": -1.1042,
                          "site_lng": 36.6438,
                          "geofence_radius_m": 450.0,
                          "server_issued_at": "2026-12-21T20:55:10Z"
                        }
                        """.trimIndent(),
                    ),
            )

            val client = OkHttpAuthApiClient(baseUrl = server.url("/").toString())
            val challenge = client.requestQrChallenge(
                qrTokenId = "qr_token_abc",
                assetId = "RO-PLANT-01",
                contact = "+254712345678",
                channel = "sms",
            ).getOrThrow()
            assertEquals("chg-101", challenge.challengeId)
            assertEquals("2026-12-21T20:56:00Z", challenge.resendAvailableAt)
            assertEquals("sent", challenge.deliveryStatus)
            assertEquals("africas_talking", challenge.deliveryProvider)
            assertEquals(SubjectRole.OPERATOR, challenge.role)

            val session = client.verifyQrChallenge(
                challengeId = "chg-101",
                otpCode = "123456",
                location = LoginLocationInput(lat = -1.1042, lng = 36.6438, accuracyM = 12.0, isMockLocation = false),
            ).getOrThrow()
            assertEquals("RO-PLANT-01", session.scopedAssetId)
            assertEquals(-1.1042, session.boundSiteLat)
            assertEquals(36.6438, session.boundSiteLng)
            assertEquals(450.0, session.geofenceRadiusMeters)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun formatFriendlyAuthErrorHandlesOperatorGeofenceAndOtpCodes() {
        val outside = PurveyorApiException(
            httpStatus = 403,
            errorCode = "OUTSIDE_GEOFENCE",
            message = "Too far",
            details = mapOf("distance_m" to "612.4", "allowed_radius_m" to "200"),
        )
        val outsideText = formatFriendlyAuthError(outside, "dev-01")
        assertTrue(outsideText.contains("612m"))
        assertTrue(outsideText.contains("200m"))

        val cooldown = PurveyorApiException(
            httpStatus = 429,
            errorCode = "OTP_RESEND_COOLDOWN",
            message = "Wait",
            details = mapOf("retry_after_seconds" to "42"),
        )
        assertTrue(formatFriendlyAuthError(cooldown, "dev-01").contains("42s"))

        val unconfigured = PurveyorApiException(
            httpStatus = 503,
            errorCode = "OTP_PROVIDER_NOT_CONFIGURED",
            message = "No provider",
        )
        assertTrue(formatFriendlyAuthError(unconfigured, "dev-01").contains("Dashboard Settings"))
    }
}
