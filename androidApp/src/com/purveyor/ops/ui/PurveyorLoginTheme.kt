package com.purveyor.ops.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.purveyor.ops.network.PurveyorApiConfig
import com.purveyor.ops.network.PurveyorApiException
import com.purveyor.ops.network.QrChallengeResult
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

private enum class LoginModeStep {
    PICKER,
    TECHNICIAN,
    OPERATOR,
}

/**
 * Full-screen white splash / loading screen featuring the continuously rotating
 * `eos-icons:rotating-gear` filled with Purveyor's water-droplet blue texture.
 * Rotates smoothly until the app finishes initializing storage and server startup checks.
 */
@Composable
fun PurveyorRotatingGearSplash(
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(PurveyorBrandColors.Canvas)
            .semantics { contentDescription = "Loading Purveyor Self Service Assistant" },
        contentAlignment = Alignment.Center,
    ) {
        PurveyorRotatingGear(
            size = 152.dp,
            waterFilled = true,
        )
    }
}

/**
 * Continuously rotating 6-tooth `eos-icons:rotating-gear` indicator.
 * - When [waterFilled] is true, renders the water-droplet aqua-blue fill matching the splash screen.
 * - When [waterFilled] is false, renders a crisp monochrome [tint] suitable for inline loading buttons.
 */
@Composable
fun PurveyorRotatingGear(
    modifier: Modifier = Modifier,
    size: Dp = 152.dp,
    waterFilled: Boolean = true,
    tint: Color = Color.White,
    rotationDurationMs: Int = 2200,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "eos_rotating_gear")
    val angle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = rotationDurationMs, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "gear_rotation_deg",
    )

    Canvas(
        modifier = modifier.size(size),
    ) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val maxR = this.size.minDimension / 2f
        val gearPath = buildSixToothGearPath(cx = cx, cy = cy, outerRadius = maxR)

        rotate(degrees = angle, pivot = Offset(cx, cy)) {
            if (!waterFilled) {
                drawPath(path = gearPath, color = tint)
            } else {
                clipPath(gearPath) {
                    // Base luminous aqua-blue water gradient matching the Figma splash gear
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                PurveyorBrandColors.OceanDeep,
                                PurveyorBrandColors.OceanBlue,
                                PurveyorBrandColors.Aqua,
                                PurveyorBrandColors.AquaSoft,
                                PurveyorBrandColors.Aqua,
                            ),
                            start = Offset(0f, this.size.height * 0.85f),
                            end = Offset(this.size.width, this.size.height * 0.1f),
                        ),
                    )
                    // Deep cobalt water caustic glow on lower-left quadrant
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xCC073763), Color.Transparent),
                            center = Offset(cx - maxR * 0.42f, cy + maxR * 0.25f),
                            radius = maxR * 0.72f,
                        ),
                        radius = maxR * 0.72f,
                        center = Offset(cx - maxR * 0.42f, cy + maxR * 0.25f),
                    )
                    // Bright surface sheen on upper-right
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color(0xB8E0F2FE), Color.Transparent),
                            center = Offset(cx + maxR * 0.30f, cy - maxR * 0.28f),
                            radius = maxR * 0.78f,
                        ),
                        radius = maxR * 0.78f,
                        center = Offset(cx + maxR * 0.30f, cy - maxR * 0.28f),
                    )
                    // Water droplets & micro-bubbles inside the clipped cogwheel silhouette
                    val droplets = listOf(
                        Triple(0.56f, -0.18f, 0.12f),
                        Triple(0.28f, 0.46f, 0.10f),
                        Triple(-0.46f, -0.34f, 0.09f),
                        Triple(-0.56f, 0.16f, 0.11f),
                        Triple(-0.28f, 0.52f, 0.085f),
                        Triple(0.05f, -0.62f, 0.09f),
                        Triple(0.52f, 0.32f, 0.075f),
                        Triple(-0.18f, -0.44f, 0.06f),
                        Triple(0.38f, -0.48f, 0.065f),
                        Triple(-0.36f, 0.32f, 0.07f),
                    )
                    droplets.forEach { (dx, dy, rFrac) ->
                        val center = Offset(cx + maxR * dx, cy + maxR * dy)
                        val r = maxR * rFrac
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color(0x99E0F2FE),
                                    Color(0x770284C7),
                                    Color(0xCC082F49),
                                ),
                                center = Offset(center.x - r * 0.28f, center.y - r * 0.28f),
                                radius = r * 1.15f,
                            ),
                            radius = r,
                            center = center,
                        )
                        drawCircle(
                            color = Color.White.copy(alpha = 0.78f),
                            radius = r * 0.26f,
                            center = Offset(center.x - r * 0.32f, center.y - r * 0.32f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Constructs the geometric 6-tooth `eos-icons:rotating-gear` cogwheel path with a clean
 * circular center hub cutout using [PathFillType.EvenOdd].
 */
internal fun buildSixToothGearPath(cx: Float, cy: Float, outerRadius: Float): Path {
    val teethCount = 6
    val rootR = outerRadius * 0.72f
    val tipR = outerRadius * 0.98f
    val holeR = outerRadius * 0.36f
    val step = (2.0 * PI) / teethCount
    // Start top tooth centered at -90 deg (-PI/2)
    val startOffset = -PI / 2.0

    val path = Path().apply {
        fillType = PathFillType.EvenOdd
    }

    for (i in 0 until teethCount) {
        val centerAngle = startOffset + i * step
        val rootLeft = centerAngle - step * 0.26
        val tipLeft = centerAngle - step * 0.16
        val tipRight = centerAngle + step * 0.16
        val rootRight = centerAngle + step * 0.26
        val valleyMid = centerAngle + step * 0.50

        val p1 = Offset(cx + (rootR * cos(rootLeft)).toFloat(), cy + (rootR * sin(rootLeft)).toFloat())
        val p2 = Offset(cx + (tipR * cos(tipLeft)).toFloat(), cy + (tipR * sin(tipLeft)).toFloat())
        val p3 = Offset(cx + (tipR * cos(tipRight)).toFloat(), cy + (tipR * sin(tipRight)).toFloat())
        val p4 = Offset(cx + (rootR * cos(rootRight)).toFloat(), cy + (rootR * sin(rootRight)).toFloat())
        val pValley = Offset(cx + (rootR * 0.99f * cos(valleyMid)).toFloat(), cy + (rootR * 0.99f * sin(valleyMid)).toFloat())

        if (i == 0) {
            path.moveTo(p1.x, p1.y)
        } else {
            path.lineTo(p1.x, p1.y)
        }
        path.lineTo(p2.x, p2.y)
        path.lineTo(p3.x, p3.y)
        path.lineTo(p4.x, p4.y)
        path.quadraticTo(pValley.x, pValley.y, pValley.x, pValley.y)
    }
    path.close()
    path.addOval(
        Rect(
            left = cx - holeR,
            top = cy - holeR,
            right = cx + holeR,
            bottom = cy + holeR,
        ),
    )
    return path
}

/**
 * Exact smooth S-wave bottom clip shape for the Industrial RO Water Treatment Plant hero header.
 *
 * By clipping the hero layer itself (so the area below the S-wave is completely transparent),
 * layering the hero directly ABOVE the rectangular Cyan Sign-In card creates a mathematically
 * seamless S-wave boundary between the dark photo and the cyan card with zero white seam,
 * while exposing the crisp white canvas on the left/right margins.
 */
private class HeroWaveBottomClipShape(
    private val isPicker: Boolean,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(0f, 0f)
            lineTo(w, 0f)
            if (isPicker) {
                // Subtle dramatic diagonal-wave horizon behind the two tall role picker cards
                lineTo(w, h * 0.90f)
                cubicTo(
                    w * 0.80f,
                    h * 1.00f,
                    w * 0.62f,
                    h * 0.96f,
                    w * 0.46f,
                    h * 0.84f,
                )
                cubicTo(
                    w * 0.30f,
                    h * 0.72f,
                    w * 0.14f,
                    h * 0.76f,
                    0f,
                    h * 0.90f,
                )
            } else {
                // Signature Service Assistant S-wave: high crest on left (~24%), deep trough on right (~76%)
                lineTo(w, h * 0.86f)
                cubicTo(
                    w * 0.84f,
                    h * 0.99f,
                    w * 0.64f,
                    h * 0.99f,
                    w * 0.48f,
                    h * 0.83f,
                )
                cubicTo(
                    w * 0.32f,
                    h * 0.67f,
                    w * 0.14f,
                    h * 0.69f,
                    0f,
                    h * 0.85f,
                )
            }
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * Edge-to-edge Login experience combining the Industrial RO Water Plant S-wave Hero Header,
 * bold Technician/Operator Role Picker Cards, and seamless S-wave Cyan Sign-In Cards.
 */
@Composable
fun PurveyorLoginScreen(
    serverConnected: Boolean,
    deviceId: String,
    appVersion: String,
    onCopyDeviceId: (String) -> Unit,
    onTechnicianLogin: (username: String, password: String, onResult: (String?) -> Unit) -> Unit,
    onRequestQrChallenge: (qrTokenId: String, assetId: String, contact: String, onResult: (Result<QrChallengeResult>) -> Unit) -> Unit,
    onVerifyQrOtp: (challengeId: String, otpCode: String, onResult: (String?) -> Unit) -> Unit,
    locationPermissionGranted: Boolean = true,
    onRequestLocationPermission: () -> Unit = {},
    initialModeForPreview: Int = 0,
) {
    val context = LocalContext.current
    var step by rememberSaveable {
        mutableStateOf(
            when (initialModeForPreview) {
                1 -> LoginModeStep.TECHNICIAN
                2 -> LoginModeStep.OPERATOR
                else -> LoginModeStep.PICKER
            },
        )
    }
    var showRegisterInfo by rememberSaveable { mutableStateOf(false) }

    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var techLoading by remember { mutableStateOf(false) }
    var techError by remember { mutableStateOf<String?>(null) }
    var copiedNotice by remember { mutableStateOf(false) }

    var qrAssetId by rememberSaveable { mutableStateOf("") }
    var qrTokenId by rememberSaveable { mutableStateOf("") }
    var contactInput by rememberSaveable { mutableStateOf("") }
    var pendingChallenge by remember { mutableStateOf<QrChallengeResult?>(null) }
    var otpInput by rememberSaveable { mutableStateOf("") }
    var qrLoading by remember { mutableStateOf(false) }
    var qrStatus by remember { mutableStateOf<String?>(null) }
    var qrError by remember { mutableStateOf<String?>(null) }
    var showQrScanner by remember { mutableStateOf(false) }
    var resendCountdownSeconds by remember { mutableIntStateOf(0) }

    fun invalidatePendingChallenge() {
        if (pendingChallenge != null) {
            pendingChallenge = null
            otpInput = ""
            resendCountdownSeconds = 0
            qrStatus = null
        }
    }

    LaunchedEffect(resendCountdownSeconds) {
        if (resendCountdownSeconds > 0) {
            delay(1.seconds)
            resendCountdownSeconds = (resendCountdownSeconds - 1).coerceAtLeast(0)
        }
    }

    // Native Back navigation: Scanner -> OTP -> QR form -> 2-card Role Picker
    PurveyorBackHandler(isBackEnabled = showQrScanner || pendingChallenge != null || step != LoginModeStep.PICKER) {
        if (showQrScanner) {
            showQrScanner = false
        } else if (pendingChallenge != null) {
            invalidatePendingChallenge()
            qrError = null
        } else {
            step = LoginModeStep.PICKER
            techError = null
            qrError = null
        }
    }

    if (showQrScanner) {
        QrCodeScannerDialog(
            onDismiss = { showQrScanner = false },
            onQrScanned = { parsed ->
                showQrScanner = false
                if (parsed.assetId.isNullOrBlank() || parsed.qrTokenId.isNullOrBlank()) {
                    qrError = "That QR code is incomplete. Scan an official Purveyor machine QR sticker."
                    return@QrCodeScannerDialog
                }
                qrAssetId = parsed.assetId
                qrTokenId = parsed.qrTokenId
                invalidatePendingChallenge()
                qrError = null
                qrStatus = "Machine ${parsed.assetId} verified from QR sticker. Enter your authorized phone or email to request an OTP."
            },
        )
    }

    val scrollState = rememberScrollState()
    val isPicker = step == LoginModeStep.PICKER
    val heroHeight = if (isPicker) 440.dp else 366.dp

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(PurveyorBrandColors.Canvas)
            .imePadding(),
    ) {
        // Scrollable unified stage so the S-wave Hero & Cyan Form Card always remain locked together
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = 36.dp),
        ) {
            if (isPicker) {
                // ROLE PICKER COMPOSITION:
                // Back Layer: Full-bleed RO Water Plant Hero backdrop with diagonal-wave cutout
                PurveyorLoginHeroBackdrop(
                    isPicker = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .align(Alignment.TopCenter),
                )

                // Front Layer: Header typography + two tall Cyan Role Cards overlapping the hero edge
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars),
                ) {
                    LoginHeroHeaderContent(
                        serverConnected = serverConnected,
                        actionLabel = "Register",
                        showRegisterInfo = showRegisterInfo,
                        deviceId = deviceId,
                        appVersion = appVersion,
                        copiedNotice = copiedNotice,
                        onActionClick = { showRegisterInfo = !showRegisterInfo },
                        onCopyDeviceId = {
                            onCopyDeviceId(deviceId)
                            copiedNotice = true
                        },
                        onOpenAdminPortal = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse("${PurveyorApiConfig.LIVE_DASHBOARD_BASE_URL}/users"),
                                    ),
                                )
                            }
                        },
                        topPadding = 78.dp,
                    )

                    Spacer(modifier = Modifier.height(64.dp))

                    LoginRolePickerCards(
                        onSelectTechnician = {
                            showRegisterInfo = false
                            step = LoginModeStep.TECHNICIAN
                        },
                        onSelectOperator = {
                            showRegisterInfo = false
                            step = LoginModeStep.OPERATOR
                        },
                    )
                }
            } else {
                // SIGN-IN FORM COMPOSITION (Technician & Operator):
                // Layer 1 (Back): Rectangular Cyan Sign-In Card starting cleanly above the S-wave crest
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 248.dp),
                ) {
                    AnimatedContent(
                        targetState = step,
                        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(160)) },
                        label = "login_form_transition",
                    ) { currentStep ->
                        when (currentStep) {
                            LoginModeStep.TECHNICIAN -> TechnicianWaveSignInCard(
                                username = username,
                                password = password,
                                showPassword = showPassword,
                                deviceId = deviceId,
                                copiedNotice = copiedNotice,
                                techLoading = techLoading,
                                techError = techError,
                                onUsernameChange = {
                                    username = it
                                    techError = null
                                },
                                onPasswordChange = {
                                    password = it
                                    techError = null
                                },
                                onToggleShowPassword = { showPassword = !showPassword },
                                onCopyDeviceId = {
                                    onCopyDeviceId(deviceId)
                                    copiedNotice = true
                                },
                                onSubmit = {
                                    if (techLoading) return@TechnicianWaveSignInCard
                                    if (username.isBlank() || password.isBlank()) {
                                        techError = "Enter both technician username and password."
                                        return@TechnicianWaveSignInCard
                                    }
                                    techLoading = true
                                    techError = null
                                    onTechnicianLogin(username.trim(), password) { err ->
                                        techLoading = false
                                        techError = err
                                    }
                                },
                            )

                            LoginModeStep.OPERATOR -> OperatorWaveSignInCard(
                                qrAssetId = qrAssetId,
                                qrTokenId = qrTokenId,
                                contactInput = contactInput,
                                pendingChallenge = pendingChallenge,
                                otpInput = otpInput,
                                qrLoading = qrLoading,
                                resendCountdownSeconds = resendCountdownSeconds,
                                locationPermissionGranted = locationPermissionGranted,
                                qrStatus = qrStatus,
                                qrError = qrError,
                                onContactChange = {
                                    contactInput = it
                                    invalidatePendingChallenge()
                                    qrError = null
                                },
                                onOtpChange = {
                                    otpInput = it.filter { ch -> ch.isDigit() }.take(6)
                                    qrError = null
                                },
                                onOpenQrScanner = {
                                    qrError = null
                                    showQrScanner = true
                                },
                                onRequestLocationPermission = onRequestLocationPermission,
                                onResetMachine = {
                                    invalidatePendingChallenge()
                                    qrAssetId = ""
                                    qrTokenId = ""
                                    qrError = null
                                    qrStatus = null
                                },
                                onRequestOtp = {
                                    if (qrLoading || resendCountdownSeconds > 0) return@OperatorWaveSignInCard
                                    if (qrAssetId.isBlank() || qrTokenId.isBlank()) {
                                        qrError = "Scan the machine QR sticker first."
                                        return@OperatorWaveSignInCard
                                    }
                                    if (contactInput.isBlank()) {
                                        qrError = "Enter your authorized phone number or email."
                                        return@OperatorWaveSignInCard
                                    }
                                    qrLoading = true
                                    qrError = null
                                    qrStatus = null
                                    onRequestQrChallenge(qrTokenId.trim(), qrAssetId.trim(), contactInput.trim()) { res ->
                                        qrLoading = false
                                        res.onSuccess { challenge ->
                                            pendingChallenge = challenge
                                            resendCountdownSeconds = computeResendCountdownSeconds(challenge)
                                            if (!challenge.debugOtp.isNullOrBlank()) {
                                                otpInput = challenge.debugOtp
                                            }
                                            val isSandboxDirect =
                                                challenge.channel.equals("sandbox_app", ignoreCase = true) ||
                                                    challenge.deliveryStatus.equals("SANDBOX_DIRECT", ignoreCase = true)
                                            qrStatus = if (isSandboxDirect) {
                                                "Sandbox direct OTP ready for ${challenge.role.wireName} on ${challenge.assetId}. Enter the 6-digit code generated in Dashboard Settings."
                                            } else {
                                                val channelLabel = if (challenge.channel.equals("email", ignoreCase = true)) {
                                                    "email"
                                                } else {
                                                    "SMS"
                                                }
                                                "OTP issued via $channelLabel for ${challenge.role.wireName} on ${challenge.assetId}." +
                                                    (challenge.debugOtp?.let { " (Dev OTP: $it)" } ?: " Enter the 6-digit code sent to your contact.")
                                            }
                                        }.onFailure { err ->
                                            if (err is PurveyorApiException && err.errorCode == "OTP_RESEND_COOLDOWN") {
                                                val retrySecs = err.details["retry_after_seconds"]?.toIntOrNull()
                                                    ?: parseSecondsUntilIso(err.details["resend_available_at"])
                                                    ?: 60
                                                resendCountdownSeconds = retrySecs.coerceIn(1, 300)
                                            }
                                            qrError = err.message ?: "Unable to request live OTP."
                                        }
                                    }
                                },
                                onVerifyOtp = {
                                    val cid = pendingChallenge?.challengeId ?: return@OperatorWaveSignInCard
                                    if (qrLoading) return@OperatorWaveSignInCard
                                    if (otpInput.isBlank()) {
                                        qrError = "Enter the 6-digit OTP code."
                                        return@OperatorWaveSignInCard
                                    }
                                    qrLoading = true
                                    qrError = null
                                    onVerifyQrOtp(cid, otpInput.trim()) { err ->
                                        qrLoading = false
                                        qrError = err
                                    }
                                },
                            )

                            LoginModeStep.PICKER -> Unit
                        }
                    }
                }

                // Layer 2 (Front): S-wave clipped RO Water Plant Hero + Header sitting seamlessly
                // ABOVE the Cyan Sign-In card so the S-wave curve slices cleanly across both the
                // Cyan card and the outer white margins with zero seam!
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .align(Alignment.TopCenter),
                ) {
                    PurveyorLoginHeroBackdrop(
                        isPicker = false,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(WindowInsets.statusBars),
                    ) {
                        LoginHeroHeaderContent(
                            serverConnected = serverConnected,
                            actionLabel = "Login",
                            showRegisterInfo = false,
                            deviceId = deviceId,
                            appVersion = appVersion,
                            copiedNotice = copiedNotice,
                            onActionClick = {
                                pendingChallenge = null
                                step = LoginModeStep.PICKER
                            },
                            onCopyDeviceId = {},
                            onOpenAdminPortal = {},
                            topPadding = 68.dp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LoginHeroHeaderContent(
    serverConnected: Boolean,
    actionLabel: String,
    showRegisterInfo: Boolean,
    deviceId: String,
    appVersion: String,
    copiedNotice: Boolean,
    onActionClick: () -> Unit,
    onCopyDeviceId: () -> Unit,
    onOpenAdminPortal: () -> Unit,
    topPadding: Dp,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 28.dp, end = 24.dp, top = topPadding),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(
                        if (serverConnected) PurveyorBrandColors.HeroStatusRed else Color(0xFF9CA3AF),
                    ),
            )
            Text(
                text = if (serverConnected) "Connected" else "Offline",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
            )
        }

        Text(
            text = "Purveyor Self Service Assistant",
            fontSize = 20.5.sp,
            lineHeight = 25.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White,
            maxLines = 2,
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Signature double-ruled white hairline action ("Register" on Picker, "Login" on Sign-In forms)
        Column(
            modifier = Modifier
                .width(102.dp)
                .clickable(role = Role.Button, onClick = onActionClick),
        ) {
            HorizontalDivider(thickness = 1.dp, color = Color.White.copy(alpha = 0.88f))
            Text(
                text = actionLabel,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Normal,
                color = Color.White,
                modifier = Modifier.padding(start = 12.dp, top = 5.dp, bottom = 5.dp),
            )
            HorizontalDivider(thickness = 1.dp, color = Color.White.copy(alpha = 0.88f))
        }

        if (showRegisterInfo) {
            Spacer(modifier = Modifier.height(8.dp))
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Black.copy(alpha = 0.66f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Device Registration (v$appVersion)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Cyan,
                    )
                    Text(
                        text = "X-Device-id: $deviceId",
                        fontSize = 11.sp,
                        color = Color.White,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (copiedNotice) "Copied!" else "Copy Device ID",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Cyan,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onCopyDeviceId)
                                .padding(vertical = 2.dp),
                        )
                        Text(
                            text = "Open Admin Portal",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onOpenAdminPortal)
                                .padding(vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Industrial RO Water Treatment Plant hero backdrop clipped to [HeroWaveBottomClipShape].
 *
 * Automatically renders `R.drawable.bg_login_hero_ro_plant` when present in `res/drawable/`,
 * and falls back seamlessly to a rich layered RO treatment plant architectural rendering
 * (blue FRP pressure vessels, overhead steel manifolds, and vertical multistage booster pumps)
 * with the moody navy-slate readability overlay.
 */
@Composable
private fun PurveyorLoginHeroBackdrop(
    isPicker: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val heroPhotoBitmap = remember(context) {
        runCatching {
            val resId = context.resources.getIdentifier("bg_login_hero_ro_plant", "drawable", context.packageName)
            if (resId != 0) {
                BitmapFactory.decodeResource(context.resources, resId)?.asImageBitmap()
            } else {
                null
            }
        }.getOrNull()
    }

    Box(
        modifier = modifier.clip(HeroWaveBottomClipShape(isPicker = isPicker)),
    ) {
        if (heroPhotoBitmap != null) {
            Image(
                bitmap = heroPhotoBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color(0x8A0A1E33),
                                Color(0x6E0E2740),
                                Color(0x94081A2E),
                            ),
                        ),
                    ),
            )
        } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Industrial plant room atmospheric navy gradient
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            PurveyorBrandColors.CharcoalPrimary,
                            PurveyorBrandColors.LoginHeroTop,
                            PurveyorBrandColors.LoginHeroBottom,
                        ),
                    ),
                )

                // Overhead industrial ceiling trusses & angled steel roof ribs
                for (i in 0..5) {
                    val yStart = h * (0.04f + i * 0.055f)
                    drawLine(
                        color = Color.White.copy(alpha = 0.06f),
                        start = Offset(0f, yStart),
                        end = Offset(w, yStart + h * 0.14f),
                        strokeWidth = 3f,
                    )
                }
                // Subtle diagonal roof beam & recessed fluorescent ceiling bay light
                drawLine(
                    color = Color(0x28081421),
                    start = Offset(w * 0.08f, 0f),
                    end = Offset(w * 0.96f, h * 0.24f),
                    strokeWidth = 18f,
                )
                drawLine(
                    color = Color(0x30BAE6FD),
                    start = Offset(w * 0.32f, h * 0.06f),
                    end = Offset(w * 0.48f, h * 0.11f),
                    strokeWidth = 6f,
                    cap = StrokeCap.Round,
                )

                // Left & center-left industrial blue FRP pressure filter tanks (3 vessels matching reference photo)
                val tankSpecs = listOf(
                    Triple(-0.04f, 0.20f, 0.26f),
                    Triple(0.05f, 0.23f, 0.30f),
                    Triple(0.31f, 0.25f, 0.24f),
                )
                tankSpecs.forEachIndexed { idx, (xFrac, yFrac, wFrac) ->
                    val left = w * xFrac
                    val top = h * yFrac
                    val tankW = w * wFrac
                    val tankH = h * 0.72f
                    val tankBrush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF083558),
                            Color(0xFF0E689E),
                            Color(0xFF1A8EC9),
                            Color(0xFF0D598A),
                            Color(0xFF072A47),
                        ),
                        startX = left,
                        endX = left + tankW,
                    )
                    drawRoundRect(
                        brush = tankBrush,
                        topLeft = Offset(left, top),
                        size = Size(tankW, tankH),
                        cornerRadius = CornerRadius(tankW * 0.42f, tankW * 0.32f),
                    )
                    // Specular sheen highlight on tank dome
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (idx == 1) 0.16f else 0.11f),
                                Color.Transparent,
                            ),
                            startY = top + tankH * 0.04f,
                            endY = top + tankH * 0.45f,
                        ),
                        topLeft = Offset(left + tankW * 0.22f, top + tankH * 0.04f),
                        size = Size(tankW * 0.24f, tankH * 0.42f),
                        cornerRadius = CornerRadius(tankW * 0.2f, tankW * 0.2f),
                    )
                    // Top valve head fitting
                    drawRoundRect(
                        color = Color(0xFF1E3A5F),
                        topLeft = Offset(left + tankW * 0.38f, top - h * 0.035f),
                        size = Size(tankW * 0.24f, h * 0.05f),
                        cornerRadius = CornerRadius(6f, 6f),
                    )
                }

                // Foreground stainless steel framing guard rails across pressure vessels
                val railColor = Color(0x458FA8C2)
                drawLine(railColor, Offset(w * 0.04f, h * 0.56f), Offset(w * 0.55f, h * 0.52f), strokeWidth = 5f)
                drawLine(railColor, Offset(w * 0.04f, h * 0.72f), Offset(w * 0.55f, h * 0.68f), strokeWidth = 4f)
                listOf(0.14f, 0.34f, 0.50f).forEach { postX ->
                    drawLine(railColor, Offset(w * postX, h * 0.52f), Offset(w * postX, h * 0.96f), strokeWidth = 4f)
                }

                // Overhead horizontal & vertical manifold pipe network
                val pipeColor = Color(0x553B5570)
                val pipeHighlight = Color(0x3594A3B8)
                listOf(0.22f, 0.28f, 0.36f).forEach { yPipe ->
                    drawLine(pipeColor, Offset(0f, h * yPipe), Offset(w, h * (yPipe - 0.04f)), strokeWidth = 9f)
                    drawLine(pipeHighlight, Offset(0f, h * yPipe - 2f), Offset(w, h * (yPipe - 0.04f) - 2f), strokeWidth = 2f)
                }
                // Center vertical riser pipes
                listOf(0.56f, 0.61f).forEach { xPipe ->
                    drawLine(pipeColor, Offset(w * xPipe, h * 0.14f), Offset(w * xPipe, h * 0.95f), strokeWidth = 10f)
                }

                // Right foreground: 3 vertical multistage centrifugal booster pumps (dark motor tops + brushed stainless cylinders)
                listOf(0.69f, 0.80f, 0.91f).forEach { xFrac ->
                    val pumpX = w * xFrac
                    val pumpW = w * 0.082f
                    // Upper ribbed motor housing (dark gunmetal-navy)
                    drawRoundRect(
                        color = Color(0xFF142436),
                        topLeft = Offset(pumpX - pumpW * 0.08f, h * 0.37f),
                        size = Size(pumpW * 1.16f, h * 0.18f),
                        cornerRadius = CornerRadius(8f, 8f),
                    )
                    // Coupling collar
                    drawRect(
                        color = Color(0xFF0E1B2A),
                        topLeft = Offset(pumpX + pumpW * 0.12f, h * 0.55f),
                        size = Size(pumpW * 0.76f, h * 0.06f),
                    )
                    // Brushed stainless multistage pump sleeve
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xFF283E56),
                                Color(0xFF6B859E),
                                Color(0xFF94ADC4),
                                Color(0xFF334C66),
                                Color(0xFF1A2D42),
                            ),
                            startX = pumpX,
                            endX = pumpX + pumpW,
                        ),
                        topLeft = Offset(pumpX, h * 0.61f),
                        size = Size(pumpW, h * 0.34f),
                        cornerRadius = CornerRadius(6f, 6f),
                    )
                    // Small flange / pressure gauge ring
                    drawCircle(
                        color = Color(0x55CBD5E1),
                        radius = pumpW * 0.22f,
                        center = Offset(pumpX + pumpW * 0.5f, h * 0.58f),
                        style = Stroke(width = 2.5f),
                    )
                }

                // Moody deep-navy overlay matching Image 1 for crisp white text contrast
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0x960A1E33),
                            Color(0x780F2942),
                            Color(0xA008182A),
                        ),
                    ),
                )
            }
        }
    }
}

@Composable
private fun LoginRolePickerCards(
    onSelectTechnician: () -> Unit,
    onSelectOperator: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        RolePickerCard(
            title = "Technician",
            icon = PurveyorLoginIcons.TechnicianBadge,
            onClick = onSelectTechnician,
            modifier = Modifier.weight(1f),
        )
        RolePickerCard(
            title = "Operator",
            icon = PurveyorLoginIcons.OperatorBadge,
            onClick = onSelectOperator,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun RolePickerCard(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .height(296.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Cyan,
        shadowElevation = 4.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Spacer(modifier = Modifier.height(10.dp))
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = Color.White,
                modifier = Modifier.size(112.dp),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.Crimson,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .heightIn(min = 32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics { contentDescription = "$title Login" }
                        .clickable(role = Role.Button, onClick = onClick),
                ) {
                    Box(
                        modifier = Modifier.padding(vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Login",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TechnicianWaveSignInCard(
    username: String,
    password: String,
    showPassword: Boolean,
    deviceId: String,
    copiedNotice: Boolean,
    techLoading: Boolean,
    techError: String?,
    onUsernameChange: (String) -> Unit,
    onPasswordChange: (String) -> Unit,
    onToggleShowPassword: () -> Unit,
    onCopyDeviceId: () -> Unit,
    onSubmit: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val submitWithHide: () -> Unit = {
        focusManager.clearFocus()
        keyboardController?.hide()
        onSubmit()
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Cyan,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 86.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Technician Sign-In\n(Live Server)",
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )

            LoginWhiteInputField(
                value = username,
                onValueChange = onUsernameChange,
                placeholder = "Enter your Username",
                enabled = !techLoading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(
                    onNext = { focusManager.moveFocus(FocusDirection.Down) },
                ),
            )

            LoginWhiteInputField(
                value = password,
                onValueChange = onPasswordChange,
                placeholder = "Enter your Password",
                enabled = !techLoading,
                isPassword = !showPassword,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { submitWithHide() },
                ),
                trailingContent = {
                    if (password.isNotEmpty()) {
                        Text(
                            text = if (showPassword) "Hide" else "Show",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PurveyorBrandColors.Charcoal,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(onClick = onToggleShowPassword)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "X-Device-id: $deviceId",
                    fontSize = 12.sp,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp),
                )
                Text(
                    text = if (copiedNotice) "Copied!" else "Copy ID",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Ink,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onCopyDeviceId)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                )
            }

            if (techError != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.CrimsonSoft,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = techError,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.Crimson,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            LoginPrimaryActionButton(
                label = "Sign in to Live Server",
                loading = techLoading,
                backgroundColor = PurveyorBrandColors.LoginSlateButton,
                onClick = submitWithHide,
            )
        }
    }
}

@Composable
private fun OperatorWaveSignInCard(
    qrAssetId: String,
    qrTokenId: String,
    contactInput: String,
    pendingChallenge: QrChallengeResult?,
    otpInput: String,
    qrLoading: Boolean,
    resendCountdownSeconds: Int,
    locationPermissionGranted: Boolean,
    qrStatus: String?,
    qrError: String?,
    onContactChange: (String) -> Unit,
    onOtpChange: (String) -> Unit,
    onOpenQrScanner: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onResetMachine: () -> Unit,
    onRequestOtp: () -> Unit,
    onVerifyOtp: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val hasScannedMachine = qrAssetId.isNotBlank() && qrTokenId.isNotBlank()

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Cyan,
        shadowElevation = 2.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 86.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Operator Sign-In\n(Live Server)",
                fontSize = 18.sp,
                lineHeight = 23.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
            )

            if (!locationPermissionGranted) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFFFFF8E1),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "On-site GPS permission is required to verify OTP at the machine.",
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFF7C4D00),
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Allow GPS",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = PurveyorBrandColors.Crimson,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button, onClick = onRequestLocationPermission)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (hasScannedMachine) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.White,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = PurveyorLoginIcons.QrCodeMatrix,
                            contentDescription = null,
                            tint = PurveyorBrandColors.Jet,
                            modifier = Modifier.size(30.dp),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SCANNED MACHINE",
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.CyanInk,
                            )
                            Text(
                                text = qrAssetId,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Ink,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = qrTokenId,
                                fontSize = 11.sp,
                                color = PurveyorBrandColors.Charcoal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = PurveyorBrandColors.Jet,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .semantics(mergeDescendants = true) {
                                    contentDescription = "Re-scan machine QR sticker"
                                }
                                .clickable(enabled = !qrLoading, role = Role.Button) {
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    onOpenQrScanner()
                                },
                        ) {
                            Text(
                                text = "Re-scan",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            } else {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.Jet,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .semantics(mergeDescendants = true) {
                            contentDescription = "Scan machine QR sticker with camera"
                        }
                        .clickable(enabled = !qrLoading, role = Role.Button) {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            onOpenQrScanner()
                        },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = PurveyorLoginIcons.QrCodeMatrix,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Scan Machine QR Sticker",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                        )
                    }
                }
            }

            LoginWhiteInputField(
                value = contactInput,
                onValueChange = onContactChange,
                placeholder = "Enter Verified Phone or Email",
                enabled = !qrLoading,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onRequestOtp()
                    },
                ),
            )

            val requestOtpLabel = when {
                resendCountdownSeconds > 0 -> "Resend OTP (${resendCountdownSeconds}s)"
                pendingChallenge == null -> "Request Live OTP"
                else -> "Resend Live OTP"
            }

            LoginPrimaryActionButton(
                label = requestOtpLabel,
                loading = qrLoading && pendingChallenge == null,
                enabled = !qrLoading && resendCountdownSeconds == 0,
                backgroundColor = PurveyorBrandColors.LoginSlateButton,
                onClick = {
                    focusManager.clearFocus()
                    keyboardController?.hide()
                    onRequestOtp()
                },
            )

            if (pendingChallenge != null) {
                LoginWhiteInputField(
                    value = otpInput,
                    onValueChange = onOtpChange,
                    placeholder = "Enter 6-Digit OTP Code",
                    enabled = !qrLoading,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            onVerifyOtp()
                        },
                    ),
                )

                LoginPrimaryActionButton(
                    label = "Verify OTP & Enter Scoped Mode",
                    loading = qrLoading,
                    backgroundColor = PurveyorBrandColors.Crimson,
                    onClick = {
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        onVerifyOtp()
                    },
                )

                Text(
                    text = "Scan or switch to a different machine",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White.copy(alpha = 0.92f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !qrLoading, role = Role.Button, onClick = onResetMachine)
                        .padding(vertical = 4.dp),
                )
            }

            if (qrStatus != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.CyanSoftContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = qrStatus,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.CyanInk,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            if (qrError != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = PurveyorBrandColors.CrimsonSoft,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = qrError,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.Crimson,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}

private fun computeResendCountdownSeconds(challenge: QrChallengeResult): Int {
    val parsed = parseSecondsUntilIso(challenge.resendAvailableAt)
    return (parsed ?: 60).coerceIn(0, 300)
}

private fun parseSecondsUntilIso(isoTimestamp: String?): Int? {
    if (isoTimestamp.isNullOrBlank()) return null
    return runCatching {
        // Normalize ISO-8601 UTC string (e.g. 2026-12-21T20:30:00.123456+00:00 or ...Z) to second precision
        val normalized = isoTimestamp
            .trim()
            .replace(Regex("\\.\\d+"), "")
            .replace(Regex("(\\+00:00|Z)$"), "")
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val targetMs = fmt.parse(normalized)?.time ?: return null
        val diffSec = ((targetMs - System.currentTimeMillis()) / 1_000L).toInt()
        diffSec.coerceAtLeast(0)
    }.getOrNull()
}

@Composable
private fun LoginWhiteInputField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    isPassword: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp),
        shape = RoundedCornerShape(10.dp),
        color = Color.White,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFFB0B7C0),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    singleLine = true,
                    visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
                    textStyle = TextStyle(
                        color = PurveyorBrandColors.Ink,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = PurveyorFontFamily,
                    ),
                    cursorBrush = SolidColor(PurveyorBrandColors.Crimson),
                    keyboardOptions = keyboardOptions,
                    keyboardActions = keyboardActions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = placeholder },
                )
            }
            if (trailingContent != null) {
                trailingContent()
            }
        }
    }
}

@Composable
private fun LoginPrimaryActionButton(
    label: String,
    loading: Boolean,
    backgroundColor: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val effectiveEnabled = enabled && !loading
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (effectiveEnabled || loading) backgroundColor else backgroundColor.copy(alpha = 0.6f),
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = effectiveEnabled, role = Role.Button, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (loading) {
                PurveyorRotatingGear(
                    size = 26.dp,
                    waterFilled = false,
                    tint = Color.White,
                    rotationDurationMs = 1400,
                )
            } else {
                Text(
                    text = label,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                )
            }
        }
    }
}

/**
 * Crisp vector icons matching the final Purveyor Self Service Assistant login assets
 * (bold person + filled open-end wrench for Technician, bold person + ECG pulse wave for Operator).
 */
object PurveyorLoginIcons {
    /** Bold white Person + Filled Open-End Spanner icon for the Technician login card. */
    val TechnicianBadge: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorTechnicianBadge",
            defaultWidth = 100.dp,
            defaultHeight = 100.dp,
            viewportWidth = 100f,
            viewportHeight = 100f,
        ).apply {
            // Person head ring
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 6.8f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(28f, 27.5f)
                arcToRelative(12.5f, 12.5f, 0f, true, false, 0.01f, 0f)
                close()
                // Person shoulders arch with flat bottom legs
                moveTo(10f, 93f)
                verticalLineTo(77f)
                curveTo(10f, 69.8f, 15.6f, 65f, 23f, 65f)
                horizontalLineTo(33f)
                curveTo(40.4f, 65f, 46f, 69.8f, 46f, 77f)
                verticalLineTo(93f)
            }
            // Filled open-end spanner/wrench top-right
            path(fill = SolidColor(Color.White)) {
                moveTo(62.5f, 9.5f)
                arcToRelative(12.8f, 12.8f, 0f, false, true, 13.8f, 18.8f)
                lineTo(92.8f, 44.8f)
                lineTo(87.8f, 49.8f)
                lineTo(71.3f, 33.3f)
                arcToRelative(12.8f, 12.8f, 0f, false, true, -18.8f, -13.8f)
                lineTo(59.6f, 26.6f)
                curveTo(62.2f, 29.2f, 66.5f, 29.2f, 69.1f, 26.6f)
                curveTo(71.7f, 24.0f, 71.7f, 19.7f, 69.1f, 17.1f)
                lineTo(62.5f, 9.5f)
                close()
            }
        }.build()
    }

    /** Bold white Person + Monitoring Pulse Waveform icon for the Operator login card. */
    val OperatorBadge: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorOperatorBadge",
            defaultWidth = 100.dp,
            defaultHeight = 100.dp,
            viewportWidth = 100f,
            viewportHeight = 100f,
        ).apply {
            // Person head & shoulders
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 6.8f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(25f, 21.5f)
                arcToRelative(12.5f, 12.5f, 0f, true, false, 0.01f, 0f)
                close()
                moveTo(7f, 94f)
                verticalLineTo(74f)
                curveTo(7f, 66.8f, 12.6f, 62f, 20f, 62f)
                horizontalLineTo(30f)
                curveTo(37.4f, 62f, 43f, 66.8f, 43f, 74f)
                verticalLineTo(94f)
            }
            // Monitoring heartbeat/pulse waveform
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 6.5f,
                strokeLineCap = StrokeCap.Butt,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(44f, 50f)
                horizontalLineTo(56f)
                lineTo(65.5f, 25f)
                lineTo(78f, 68f)
                lineTo(87.5f, 41f)
                horizontalLineTo(99f)
            }
        }.build()
    }

    /** High-contrast black QR code icon for the Operator "Scan for Qr ID" field. */
    val QrCodeMatrix: ImageVector by lazy {
        ImageVector.Builder(
            name = "PurveyorQrCodeMatrix",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(2f, 2f); horizontalLineTo(9f); verticalLineTo(9f); horizontalLineTo(2f); close()
                moveTo(4f, 4f); verticalLineTo(7f); horizontalLineTo(7f); verticalLineTo(4f); close()
                moveTo(5f, 5f); horizontalLineTo(6f); verticalLineTo(6f); horizontalLineTo(5f); close()
                moveTo(15f, 2f); horizontalLineTo(22f); verticalLineTo(9f); horizontalLineTo(15f); close()
                moveTo(17f, 4f); verticalLineTo(7f); horizontalLineTo(20f); verticalLineTo(4f); close()
                moveTo(18f, 5f); horizontalLineTo(19f); verticalLineTo(6f); horizontalLineTo(18f); close()
                moveTo(2f, 15f); horizontalLineTo(9f); verticalLineTo(22f); horizontalLineTo(2f); close()
                moveTo(4f, 17f); verticalLineTo(20f); horizontalLineTo(7f); verticalLineTo(17f); close()
                moveTo(5f, 18f); horizontalLineTo(6f); verticalLineTo(19f); horizontalLineTo(5f); close()
                moveTo(11f, 2f); horizontalLineTo(13f); verticalLineTo(5f); horizontalLineTo(11f); close()
                moveTo(11f, 7f); horizontalLineTo(13f); verticalLineTo(11f); horizontalLineTo(11f); close()
                moveTo(2f, 11f); horizontalLineTo(5f); verticalLineTo(13f); horizontalLineTo(2f); close()
                moveTo(7f, 11f); horizontalLineTo(10f); verticalLineTo(13f); horizontalLineTo(7f); close()
                moveTo(11f, 13f); horizontalLineTo(15f); verticalLineTo(15f); horizontalLineTo(11f); close()
                moveTo(16f, 11f); horizontalLineTo(19f); verticalLineTo(13f); horizontalLineTo(16f); close()
                moveTo(20f, 11f); horizontalLineTo(22f); verticalLineTo(15f); horizontalLineTo(20f); close()
                moveTo(11f, 17f); horizontalLineTo(14f); verticalLineTo(22f); horizontalLineTo(11f); close()
                moveTo(15f, 16f); horizontalLineTo(18f); verticalLineTo(19f); horizontalLineTo(15f); close()
                moveTo(19f, 17f); horizontalLineTo(22f); verticalLineTo(22f); horizontalLineTo(19f); close()
                moveTo(15f, 20f); horizontalLineTo(18f); verticalLineTo(22f); horizontalLineTo(15f); close()
            }
        }.build()
    }
}

@Preview(name = "Splash — Rotating Gear", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorRotatingGearSplashPreview() {
    PurveyorTheme {
        PurveyorRotatingGearSplash()
    }
}

@Preview(name = "Login — Role Picker", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorLoginPickerPreview() {
    PurveyorTheme {
        PurveyorLoginScreen(
            serverConnected = true,
            deviceId = "purv-and-ff73a91c",
            appVersion = "1.0.0",
            onCopyDeviceId = {},
            onTechnicianLogin = { _, _, _ -> },
            onRequestQrChallenge = { _, _, _, _ -> },
            onVerifyQrOtp = { _, _, _ -> },
            initialModeForPreview = 0,
        )
    }
}

@Preview(name = "Login — Technician Sign-In", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorLoginTechnicianPreview() {
    PurveyorTheme {
        PurveyorLoginScreen(
            serverConnected = true,
            deviceId = "purv-and-ff73a91c",
            appVersion = "1.0.0",
            onCopyDeviceId = {},
            onTechnicianLogin = { _, _, _ -> },
            onRequestQrChallenge = { _, _, _, _ -> },
            onVerifyQrOtp = { _, _, _ -> },
            initialModeForPreview = 1,
        )
    }
}

@Preview(name = "Login — Operator Sign-In", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorLoginOperatorPreview() {
    PurveyorTheme {
        PurveyorLoginScreen(
            serverConnected = true,
            deviceId = "purv-and-ff73a91c",
            appVersion = "1.0.0",
            onCopyDeviceId = {},
            onTechnicianLogin = { _, _, _ -> },
            onRequestQrChallenge = { _, _, _, _ -> },
            onVerifyQrOtp = { _, _, _ -> },
            initialModeForPreview = 2,
        )
    }
}
