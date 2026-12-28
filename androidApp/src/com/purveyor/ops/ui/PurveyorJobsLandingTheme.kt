package com.purveyor.ops.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.purveyor.ops.jobcard.domain.JobCard
import com.purveyor.ops.jobcard.domain.JobCardStatus
import com.purveyor.ops.jobcard.domain.JobType
import com.purveyor.ops.jobcard.domain.JobUrgency
import com.purveyor.ops.jobcard.ui.JobCardUiState
import com.purveyor.ops.network.BackendMediaClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val JobsKpiZeroBorder = PurveyorBrandColors.Aqua.copy(alpha = 0.55f)
private val JobsKpiZeroNumber = PurveyorBrandColors.Muted
private val JobsKpiZeroLabel = PurveyorBrandColors.Charcoal
private val JobsBlushBorder = PurveyorBrandColors.CrimsonFleet.copy(alpha = 0.42f)
private val JobsCrimsonButton = PurveyorBrandColors.CrimsonFleet
private val JobsSearchBorder = PurveyorBrandColors.Charcoal
private val JobsSearchPlaceholder = PurveyorBrandColors.Muted
private val ModalFilterPillIdleBg = PurveyorBrandColors.TagPillSelected
private val ModalCyanCardBorder = PurveyorBrandColors.OceanBlue
private val ModalRoyalBlueButton = PurveyorBrandColors.OceanBlue

/**
 * Top Technician Profile & Live Sync header for the Purveyor "My Jobs" landing theme.
 * Renders the circular default technician avatar, technician handle, quick-jump chevron,
 * compact device/live-seq/pending-sync telemetry, and the three flat Purveyor Cyan action buttons.
 */
@Composable
fun PurveyorJobsProfileHeader(
    technicianId: String,
    deviceId: String,
    lastRealtimeSeq: Long,
    pendingSyncCount: Int,
    onSignOut: () -> Unit,
    onPullLiveUpdates: () -> Unit,
    onSyncPending: () -> Unit,
    modifier: Modifier = Modifier,
    displayName: String? = null,
    profilePhotoUrl: String? = null,
    accessToken: String? = null,
    onEditProfile: (() -> Unit)? = null,
    onQuickAction: (() -> Unit)? = null,
) {
    val compactDeviceId = remember(deviceId) {
        if (deviceId.length > 14) "${deviceId.take(13)}...." else deviceId
    }
    val headerLabel = remember(displayName, technicianId) {
        displayName?.trim()?.takeIf { it.isNotBlank() } ?: technicianId.ifBlank { "tech-unassigned" }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PurveyorDefaultTechnicianAvatar(
            technicianId = technicianId,
            size = 76.dp,
            remotePhotoUrl = profilePhotoUrl,
            accessToken = accessToken,
            deviceId = deviceId,
            onEditProfile = onEditProfile,
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = headerLabel,
                    fontFamily = PurveyorFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .let { m ->
                            if (onEditProfile != null) m.clickable(role = Role.Button, onClick = onEditProfile) else m
                        },
                )
                if (onQuickAction != null) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onQuickAction),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = PurveyorNavIcons.BackChevron,
                            contentDescription = "Open dispatch channel",
                            tint = PurveyorBrandColors.Jet,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Device: $compactDeviceId",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Live Seq: #$lastRealtimeSeq",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = "Pending Sync: $pendingSyncCount",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 1,
                    softWrap = false,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PurveyorHeaderCyanButton(
                    label = "Sign Out",
                    onClick = onSignOut,
                    modifier = Modifier.weight(0.92f),
                )
                PurveyorHeaderCyanButton(
                    label = "Pull Live Updates",
                    onClick = onPullLiveUpdates,
                    modifier = Modifier.weight(1.38f),
                )
                PurveyorHeaderCyanButton(
                    label = if (pendingSyncCount > 0) "Sync*" else "Sync",
                    onClick = onSyncPending,
                    modifier = Modifier.weight(0.82f),
                )
            }
        }
    }
}

@Composable
private fun PurveyorHeaderCyanButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(30.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(PurveyorBrandColors.Cyan)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            fontFamily = PurveyorFontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = PurveyorBrandColors.Jet,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact header bar used on inner Job Card steps (Steps 2-7) when the TopAppBar is visible,
 * keeping Sign Out, Pull Live Updates, and Sync* always accessible without crowding the form.
 */
@Composable
fun PurveyorCompactSyncStrip(
    technicianId: String,
    deviceId: String,
    lastRealtimeSeq: Long,
    pendingSyncCount: Int,
    onSignOut: () -> Unit,
    onPullLiveUpdates: () -> Unit,
    onSyncPending: () -> Unit,
    modifier: Modifier = Modifier,
    displayName: String? = null,
    profilePhotoUrl: String? = null,
    accessToken: String? = null,
    onEditProfile: (() -> Unit)? = null,
) {
    val compactDeviceId = remember(deviceId) {
        if (deviceId.length > 14) "${deviceId.take(13)}...." else deviceId
    }
    val headerLabel = remember(displayName, technicianId) {
        displayName?.trim()?.takeIf { it.isNotBlank() } ?: technicianId
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.SurfaceTint,
        border = BorderStroke(1.dp, PurveyorBrandColors.BorderLight),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f)
                        .let { m ->
                            if (onEditProfile != null) m.clickable(role = Role.Button, onClick = onEditProfile) else m
                        },
                ) {
                    PurveyorDefaultTechnicianAvatar(
                        technicianId = technicianId,
                        size = 30.dp,
                        remotePhotoUrl = profilePhotoUrl,
                        accessToken = accessToken,
                        deviceId = deviceId,
                    )
                    Text(
                        text = headerLabel,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Jet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = "Seq #$lastRealtimeSeq · Pending $pendingSyncCount",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Charcoal,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = compactDeviceId,
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    color = PurveyorBrandColors.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                PurveyorHeaderCyanButton(
                    label = "Pull Live",
                    onClick = onPullLiveUpdates,
                    modifier = Modifier.width(74.dp),
                )
                PurveyorHeaderCyanButton(
                    label = if (pendingSyncCount > 0) "Sync*" else "Sync",
                    onClick = onSyncPending,
                    modifier = Modifier.width(56.dp),
                )
                PurveyorHeaderCyanButton(
                    label = "Sign Out",
                    onClick = onSignOut,
                    modifier = Modifier.width(68.dp),
                )
            }
        }
    }
}

/**
 * Circular technician profile avatar.
 * Supports an optional drop-in bitmap drawable `default_technician_avatar` in `androidApp/res/drawable/`
 * via safe LayoutLib-compatible decoding, with a warm illustrated technician portrait fallback
 * matching Purveyor's default technician asset (knit beanie, warm workshop backdrop, navy tech jersey).
 */
@Composable
fun PurveyorDefaultTechnicianAvatar(
    technicianId: String,
    size: Dp = 76.dp,
    modifier: Modifier = Modifier,
    remotePhotoUrl: String? = null,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditProfile: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val remoteBitmap = rememberBackendImageBitmap(
        remoteUrl = remotePhotoUrl,
        accessToken = accessToken,
        deviceId = deviceId,
    )
    val avatarBitmap = remember(context) {
        loadOptionalDrawableBitmap(context, listOf("default_technician_avatar", "technician_default_avatar"))
    }
    val resolvedBitmap = remoteBitmap ?: avatarBitmap

    Box(
        modifier = modifier
            .size(size)
            .let { base ->
                if (onEditProfile != null) {
                    base.clickable(role = Role.Button, onClick = onEditProfile)
                } else {
                    base
                }
            }
            .semantics { contentDescription = "Technician avatar for $technicianId" },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .border(1.dp, Color(0xFFE5E7EB), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (resolvedBitmap != null) {
                Image(
                    bitmap = resolvedBitmap,
                    contentDescription = "Technician profile photo",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = this.size.width
                val h = this.size.height

                // Warm industrial workshop bokeh background
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFFC28246),
                            Color(0xFF7D6B59),
                            Color(0xFF5E5A52),
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(w, h),
                    ),
                )
                // Subtle shelving uprights & warm bokeh highlights
                drawLine(
                    color = Color(0xFFE2B448).copy(alpha = 0.85f),
                    start = Offset(w * 0.04f, 0f),
                    end = Offset(w * 0.14f, h * 0.58f),
                    strokeWidth = w * 0.045f,
                )
                drawCircle(
                    color = Color(0xFFFFF5DC).copy(alpha = 0.8f),
                    radius = w * 0.055f,
                    center = Offset(w * 0.56f, h * 0.20f),
                )
                drawCircle(
                    color = Color(0xFFFFF5DC).copy(alpha = 0.65f),
                    radius = w * 0.04f,
                    center = Offset(w * 0.62f, h * 0.31f),
                )

                // Dark navy technician shirt shoulders ("AM" work tee)
                val shouldersPath = Path().apply {
                    moveTo(0f, h * 0.66f)
                    quadraticTo(w * 0.25f, h * 0.50f, w * 0.50f, h * 0.52f)
                    quadraticTo(w * 0.78f, h * 0.42f, w, h * 0.48f)
                    lineTo(w, h)
                    lineTo(0f, h)
                    close()
                }
                drawPath(
                    path = shouldersPath,
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF0E1D3B), Color(0xFF0A142B)),
                        start = Offset(w * 0.2f, h * 0.5f),
                        end = Offset(w * 0.9f, h),
                    ),
                )

                // Golden-yellow chest emblem accent
                drawLine(
                    color = Color(0xFFFACC15),
                    start = Offset(w * 0.63f, h * 0.81f),
                    end = Offset(w * 0.74f, h * 0.77f),
                    strokeWidth = w * 0.045f,
                    cap = StrokeCap.Round,
                )
                drawLine(
                    color = Color(0xFFEAB308),
                    start = Offset(w * 0.62f, h * 0.87f),
                    end = Offset(w * 0.78f, h * 0.82f),
                    strokeWidth = w * 0.028f,
                    cap = StrokeCap.Round,
                )

                // Neck
                drawOval(
                    color = Color(0xFF6B422C),
                    topLeft = Offset(w * 0.30f, h * 0.54f),
                    size = Size(w * 0.28f, h * 0.20f),
                )

                // Face (warm brown skin tone with soft highlight)
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFFB57855), Color(0xFF8C5639), Color(0xFF6A3D26)),
                        center = Offset(w * 0.39f, h * 0.41f),
                        radius = w * 0.26f,
                    ),
                    topLeft = Offset(w * 0.19f, h * 0.22f),
                    size = Size(w * 0.38f, h * 0.44f),
                )

                // Eyes
                drawCircle(
                    color = Color(0xFF1F120C),
                    radius = w * 0.022f,
                    center = Offset(w * 0.29f, h * 0.38f),
                )
                drawCircle(
                    color = Color(0xFF1F120C),
                    radius = w * 0.022f,
                    center = Offset(w * 0.43f, h * 0.34f),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f),
                    radius = w * 0.008f,
                    center = Offset(w * 0.285f, h * 0.374f),
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.85f),
                    radius = w * 0.008f,
                    center = Offset(w * 0.425f, h * 0.334f),
                )

                // Warm smile
                val smilePath = Path().apply {
                    moveTo(w * 0.31f, h * 0.53f)
                    quadraticTo(w * 0.40f, h * 0.58f, w * 0.48f, h * 0.49f)
                }
                drawPath(
                    path = smilePath,
                    color = Color(0xFFF9FAFB),
                    style = Stroke(width = w * 0.032f, cap = StrokeCap.Round),
                )

                // Heather-grey knit beanie hat
                val beanieDome = Path().apply {
                    moveTo(w * 0.13f, h * 0.40f)
                    cubicTo(w * 0.07f, h * 0.16f, w * 0.22f, h * 0.04f, w * 0.40f, h * 0.05f)
                    cubicTo(w * 0.54f, h * 0.06f, w * 0.59f, h * 0.22f, w * 0.58f, h * 0.36f)
                    quadraticTo(w * 0.36f, h * 0.22f, w * 0.13f, h * 0.40f)
                    close()
                }
                drawPath(
                    path = beanieDome,
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF7D858E), Color(0xFF565E67)),
                        start = Offset(w * 0.15f, h * 0.06f),
                        end = Offset(w * 0.58f, h * 0.38f),
                    ),
                )
                // Beanie folded ribbed cuff
                val beanieCuff = Path().apply {
                    moveTo(w * 0.13f, h * 0.34f)
                    quadraticTo(w * 0.34f, h * 0.17f, w * 0.58f, h * 0.31f)
                    lineTo(w * 0.58f, h * 0.39f)
                    quadraticTo(w * 0.35f, h * 0.25f, w * 0.15f, h * 0.42f)
                    close()
                }
                drawPath(
                    path = beanieCuff,
                    color = Color(0xFF6B737C),
                )
                // Subtle knit ribbing lines
                for (i in 0..5) {
                    val t = 0.20f + i * 0.065f
                    drawLine(
                        color = Color(0xFF474E56).copy(alpha = 0.5f),
                        start = Offset(w * t, h * (0.28f - i * 0.008f)),
                        end = Offset(w * (t + 0.015f), h * (0.35f - i * 0.006f)),
                        strokeWidth = 1.4f,
                    )
                }

                // Foreground hand near bottom-left
                drawOval(
                    color = Color(0xFF9A6447),
                    topLeft = Offset(w * 0.14f, h * 0.74f),
                    size = Size(w * 0.34f, h * 0.24f),
                )
            }
        }
        }

        if (onEditProfile != null && size >= 52.dp) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(PurveyorBrandColors.Cyan)
                    .border(1.5.dp, Color.White, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(11.dp)) {
                    // Minimal camera lens + body glyph
                    drawRoundRect(
                        color = PurveyorBrandColors.Jet,
                        topLeft = Offset(0f, this.size.height * 0.24f),
                        size = Size(this.size.width, this.size.height * 0.68f),
                        cornerRadius = CornerRadius(2.2f, 2.2f),
                    )
                    drawRoundRect(
                        color = PurveyorBrandColors.Jet,
                        topLeft = Offset(this.size.width * 0.28f, this.size.height * 0.08f),
                        size = Size(this.size.width * 0.44f, this.size.height * 0.22f),
                        cornerRadius = CornerRadius(1.5f, 1.5f),
                    )
                    drawCircle(
                        color = PurveyorBrandColors.Cyan,
                        radius = this.size.minDimension * 0.18f,
                        center = Offset(this.size.width * 0.5f, this.size.height * 0.58f),
                    )
                }
            }
        }
    }
}

/**
 * 4-column KPI summary strip for "My Jobs":
 * Assigned | In Progress | Pending Sign | Done.
 * Non-zero counts render in bold jet black on a crisp canvas; zero counts render in muted grey
 * inside a light cyan hairline frame (`#7FD2E4`). Tapping any KPI filters the job list.
 */
@Composable
fun PurveyorJobsKpiRow(
    assignedCount: Int,
    inProgressCount: Int,
    pendingSignOffCount: Int,
    completedCount: Int,
    activeStatusFilter: String,
    onToggleStatusFilter: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PurveyorKpiTile(
            label = "Assigned",
            count = assignedCount,
            selected = activeStatusFilter == "ASSIGNED",
            onClick = { onToggleStatusFilter(if (activeStatusFilter == "ASSIGNED") "ALL" else "ASSIGNED") },
            modifier = Modifier.weight(1f),
        )
        PurveyorKpiTile(
            label = "In Progress",
            count = inProgressCount,
            selected = activeStatusFilter == "ACTIVE",
            onClick = { onToggleStatusFilter(if (activeStatusFilter == "ACTIVE") "ALL" else "ACTIVE") },
            modifier = Modifier.weight(1f),
        )
        PurveyorKpiTile(
            label = "Pending Sign",
            count = pendingSignOffCount,
            selected = activeStatusFilter == "PENDING_SIGN_OFF",
            onClick = { onToggleStatusFilter(if (activeStatusFilter == "PENDING_SIGN_OFF") "ALL" else "PENDING_SIGN_OFF") },
            modifier = Modifier.weight(1f),
        )
        PurveyorKpiTile(
            label = "Done",
            count = completedCount,
            selected = activeStatusFilter == "COMPLETED",
            onClick = { onToggleStatusFilter(if (activeStatusFilter == "COMPLETED") "ALL" else "COMPLETED") },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PurveyorKpiTile(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isZero = count == 0
    val borderStroke = when {
        selected -> BorderStroke(1.5.dp, PurveyorBrandColors.Cyan)
        isZero -> BorderStroke(1.dp, JobsKpiZeroBorder)
        else -> null
    }
    val containerColor = if (selected) PurveyorBrandColors.CyanSoftContainer else PurveyorBrandColors.Canvas
    val numberColor = if (isZero && !selected) JobsKpiZeroNumber else PurveyorBrandColors.Jet
    val labelColor = if (isZero && !selected) JobsKpiZeroLabel else PurveyorBrandColors.Jet

    Surface(
        modifier = modifier
            .heightIn(min = 86.dp)
            .clip(PurveyorStandardShape)
            .clickable(role = Role.Button, onClick = onClick),
        shape = PurveyorStandardShape,
        color = containerColor,
        border = borderStroke,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            PurveyorAnimatedCounterText(
                count = count,
                fontFamily = PurveyorFontFamily,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Bold,
                color = numberColor,
            )
            Text(
                text = label,
                fontFamily = PurveyorFontFamily,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = labelColor,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Featured "Next Scheduled Visit" blush pink card showcasing the default asset image with a dark
 * scrim and crisp white Client / Site / Asset / Channel metadata overlay, followed by a full-width
 * Purveyor Crimson button to open the Job Card.
 */
@Composable
fun PurveyorNextScheduledVisitCard(
    job: JobCard,
    onOpenJob: (String) -> Unit,
    modifier: Modifier = Modifier,
    siteImageUrl: String? = job.siteImageUrl,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    val channelTypeLabel = if (job.channelScope == "JOB_CARD") "Job Channel" else "Asset Channel"
    val assetHeadline = if (job.hasAsset) job.assetName else "Standalone Job (${job.systemType})"

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Blush,
        border = BorderStroke(1.dp, JobsBlushBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Next Scheduled Visit",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Jet,
                )
                Text(
                    text = "${job.scheduledTimeLabel} - ${job.jobType.wireName}",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Default / Linked Site Asset Visual Card with dark overlay and white metadata text
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(274.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onOpenJob(job.id) },
            ) {
                PurveyorDefaultAssetVisual(
                    systemType = job.systemType,
                    siteImageUrl = siteImageUrl,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    modifier = Modifier.fillMaxSize(),
                )

                // Atmospheric dark scrim so metadata remains effortlessly legible
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black.copy(alpha = 0.44f),
                                    0.52f to Color.Black.copy(alpha = 0.54f),
                                    0.80f to Color.Black.copy(alpha = 0.78f),
                                    1.0f to Color.Black.copy(alpha = 0.88f),
                                ),
                            ),
                        ),
                )

                if (onEditSiteImage != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onEditSiteImage(job) },
                        shape = RoundedCornerShape(10.dp),
                        color = Color.Black.copy(alpha = 0.62f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "Update Site Photo",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "Client: ${job.clientName}",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "SITE: ${job.siteName} - ${job.siteLocation}",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.94f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "ASSET: $assetHeadline",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Channel: ${job.channelHandle} ($channelTypeLabel)",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.90f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = { onOpenJob(job.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 46.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = JobsCrimsonButton,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = "Open Job Card (${job.status.displayLabel}) - ${job.jobCardNo}",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Renders the default Purveyor Commercial RO Bottling Plant skid visual.
 * Checks for optional drop-in raster drawables (`default_asset_ro_plant`, `default_asset_milk_atm`,
 * `default_asset_photo`) using safe LayoutLib-compatible bitmap decoding, and falls back to a
 * detailed Compose Canvas rendition of the stainless-steel RO skid with three royal-blue FRP
 * vessels, digital multi-port heads, white electrical control panel with green status lamps,
 * dual pressure gauges, twin blue cartridge filter housings, and stainless holding tank.
 */
@Composable
fun PurveyorDefaultAssetVisual(
    systemType: String,
    modifier: Modifier = Modifier,
    siteImageUrl: String? = null,
    accessToken: String? = null,
    deviceId: String? = null,
) {
    val context = LocalContext.current
    val remoteBitmap = rememberBackendImageBitmap(
        remoteUrl = siteImageUrl,
        accessToken = accessToken,
        deviceId = deviceId,
    )
    val normalizedType = systemType.lowercase()
    val candidateDrawables = remember(normalizedType) {
        buildList {
            if (normalizedType.contains("milk") || normalizedType.contains("atm")) {
                add("default_asset_milk_atm")
            }
            if (normalizedType.contains("solar")) {
                add("default_asset_solar_pump")
            }
            add("default_asset_ro_plant")
            add("default_asset_photo")
        }
    }
    val assetBitmap = remember(context, candidateDrawables) {
        loadOptionalDrawableBitmap(context, candidateDrawables)
    }
    val resolvedBitmap = remoteBitmap ?: assetBitmap

    if (resolvedBitmap != null) {
        Image(
            bitmap = resolvedBitmap,
            contentDescription = "$systemType asset photo",
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    } else {
        Canvas(
            modifier = modifier.semantics {
                contentDescription = "Default $systemType plant visual"
            },
        ) {
            val w = size.width
            val h = size.height

            // 1. Industrial plant room wall & tiled floor
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFE7DFCF), Color(0xFFD9CFBC), Color(0xFFC2BAAC)),
                    startY = 0f,
                    endY = h * 0.86f,
                ),
                size = Size(w, h * 0.86f),
            )
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF9B9FA5), Color(0xFF7D828A)),
                    startY = h * 0.84f,
                    endY = h,
                ),
                topLeft = Offset(0f, h * 0.84f),
                size = Size(w, h * 0.16f),
            )

            // 2. Right stainless steel permeate storage tank
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(Color(0xFF9EA5AD), Color(0xFFD6DCE2), Color(0xFF8A9199)),
                    startX = w * 0.78f,
                    endX = w * 0.98f,
                ),
                topLeft = Offset(w * 0.78f, h * 0.13f),
                size = Size(w * 0.19f, h * 0.56f),
                cornerRadius = CornerRadius(10f, 10f),
            )
            // Storage tank legs
            drawRect(
                color = Color(0xFF6B7280),
                topLeft = Offset(w * 0.86f, h * 0.68f),
                size = Size(w * 0.045f, h * 0.16f),
            )

            // 3. Left white dosing brine tank + blue dosing pump head
            drawRoundRect(
                color = Color(0xFFECEFF1),
                topLeft = Offset(0f, h * 0.68f),
                size = Size(w * 0.10f, h * 0.30f),
                cornerRadius = CornerRadius(6f, 6f),
            )
            drawRoundRect(
                color = Color(0xFF285AA8),
                topLeft = Offset(w * 0.015f, h * 0.62f),
                size = Size(w * 0.055f, h * 0.08f),
                cornerRadius = CornerRadius(4f, 4f),
            )

            // 4. Brushed stainless steel rectangular skid frame
            val frameLeft = w * 0.09f
            val frameTop = h * 0.04f
            val frameRight = w * 0.84f
            val frameBottom = h * 0.94f
            val frameStroke = (w * 0.022f).coerceAtLeast(4f)

            // Rear dark machinery shadow inside skid
            drawRect(
                color = Color(0xFF242B35).copy(alpha = 0.55f),
                topLeft = Offset(frameLeft + frameStroke, frameTop + frameStroke),
                size = Size(frameRight - frameLeft - frameStroke * 2, frameBottom - frameTop - frameStroke * 2),
            )

            // Helper to draw a tall royal-blue FRP pressure vessel with digital control head
            fun drawFrpVessel(leftX: Float, vesselWidth: Float, topY: Float) {
                val vesselHeight = frameBottom - topY - h * 0.04f
                // Black PVC base skirt
                drawRoundRect(
                    color = Color(0xFF1F242C),
                    topLeft = Offset(leftX, topY + vesselHeight * 0.86f),
                    size = Size(vesselWidth, vesselHeight * 0.15f),
                    cornerRadius = CornerRadius(4f, 4f),
                )
                // Glossy royal-blue FRP cylinder body
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xFF0369A1),
                            Color(0xFF0EA5E9),
                            Color(0xFF38BDF8),
                            Color(0xFF0284C7),
                            Color(0xFF075985),
                        ),
                        startX = leftX,
                        endX = leftX + vesselWidth,
                    ),
                    topLeft = Offset(leftX, topY),
                    size = Size(vesselWidth, vesselHeight * 0.90f),
                    cornerRadius = CornerRadius(vesselWidth * 0.42f, vesselWidth * 0.30f),
                )
                // Metallic horizontal retaining straps
                val strapColor = Color(0xFFCBD5E1)
                drawRect(
                    color = strapColor,
                    topLeft = Offset(leftX - 1f, topY + vesselHeight * 0.15f),
                    size = Size(vesselWidth + 2f, h * 0.018f),
                )
                drawRect(
                    color = strapColor,
                    topLeft = Offset(leftX - 1f, topY + vesselHeight * 0.78f),
                    size = Size(vesselWidth + 2f, h * 0.018f),
                )
                // Dark multi-port automatic valve head on top
                val headW = vesselWidth * 0.68f
                val headH = h * 0.068f
                val headX = leftX + (vesselWidth - headW) / 2f
                val headY = topY - headH * 0.88f
                drawRoundRect(
                    color = Color(0xFF1E293B),
                    topLeft = Offset(headX, headY),
                    size = Size(headW, headH),
                    cornerRadius = CornerRadius(6f, 6f),
                )
                // Digital LED screen inside valve head
                drawRoundRect(
                    color = Color(0xFF475569),
                    topLeft = Offset(headX + headW * 0.22f, headY + headH * 0.22f),
                    size = Size(headW * 0.56f, headH * 0.42f),
                    cornerRadius = CornerRadius(2f, 2f),
                )
                drawCircle(
                    color = Color(0xFFEF4444),
                    radius = 2.2f,
                    center = Offset(headX + headW * 0.48f, headY + headH * 0.42f),
                )
            }

            // Left FRP vessel + two right FRP vessels
            drawFrpVessel(leftX = w * 0.135f, vesselWidth = w * 0.13f, topY = h * 0.18f)
            drawFrpVessel(leftX = w * 0.525f, vesselWidth = w * 0.13f, topY = h * 0.20f)
            drawFrpVessel(leftX = w * 0.665f, vesselWidth = w * 0.125f, topY = h * 0.205f)

            // 5. Center upper white electrical control box
            val boxLeft = w * 0.305f
            val boxTop = h * 0.068f
            val boxWidth = w * 0.17f
            val boxHeight = h * 0.24f
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFF3F4F6), Color(0xFFE2E8F0)),
                    startY = boxTop,
                    endY = boxTop + boxHeight,
                ),
                topLeft = Offset(boxLeft, boxTop),
                size = Size(boxWidth, boxHeight),
                cornerRadius = CornerRadius(4f, 4f),
            )
            // Digital TDS & controller LCD displays
            drawRect(
                color = Color(0xFF0284C7),
                topLeft = Offset(boxLeft + boxWidth * 0.14f, boxTop + boxHeight * 0.12f),
                size = Size(boxWidth * 0.30f, boxHeight * 0.13f),
            )
            drawRect(
                color = Color(0xFF1F2937),
                topLeft = Offset(boxLeft + boxWidth * 0.56f, boxTop + boxHeight * 0.12f),
                size = Size(boxWidth * 0.30f, boxHeight * 0.13f),
            )
            // Status lamps: 1 red, 2 glowing green
            val lampY = boxTop + boxHeight * 0.58f
            drawRect(
                color = Color(0xFFDC2626),
                topLeft = Offset(boxLeft + boxWidth * 0.16f, lampY),
                size = Size(boxWidth * 0.11f, boxHeight * 0.11f),
            )
            drawRect(
                color = Color(0xFF10B981),
                topLeft = Offset(boxLeft + boxWidth * 0.45f, lampY),
                size = Size(boxWidth * 0.11f, boxHeight * 0.11f),
            )
            drawRect(
                color = Color(0xFF22C55E),
                topLeft = Offset(boxLeft + boxWidth * 0.74f, lampY),
                size = Size(boxWidth * 0.11f, boxHeight * 0.11f),
            )
            // 3 rotary selector switches
            val switchY = boxTop + boxHeight * 0.83f
            listOf(0.21f, 0.50f, 0.79f).forEach { frac ->
                drawCircle(
                    color = Color(0xFF111827),
                    radius = boxWidth * 0.06f,
                    center = Offset(boxLeft + boxWidth * frac, switchY),
                )
            }

            // 6. Center middle stainless instrumentation panel (2 flowmeters + 2 pressure gauges)
            val instTop = boxTop + boxHeight + h * 0.02f
            val instHeight = h * 0.19f
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFFD6CEC3), Color(0xFFB5AEA4)),
                    startY = instTop,
                    endY = instTop + instHeight,
                ),
                topLeft = Offset(boxLeft - w * 0.008f, instTop),
                size = Size(boxWidth + w * 0.045f, instHeight),
                cornerRadius = CornerRadius(4f, 4f),
            )
            // Left & right vertical rotameter flow tubes
            drawRoundRect(
                color = Color(0xFFF8FAFC),
                topLeft = Offset(boxLeft + boxWidth * 0.10f, instTop + instHeight * 0.22f),
                size = Size(boxWidth * 0.10f, instHeight * 0.56f),
                cornerRadius = CornerRadius(3f, 3f),
            )
            drawRoundRect(
                color = Color(0xFFF8FAFC),
                topLeft = Offset(boxLeft + boxWidth * 0.94f, instTop + instHeight * 0.22f),
                size = Size(boxWidth * 0.10f, instHeight * 0.56f),
                cornerRadius = CornerRadius(3f, 3f),
            )
            // Two analog pressure gauges
            val gaugeY = instTop + instHeight * 0.52f
            listOf(0.45f, 0.75f).forEach { frac ->
                val gx = boxLeft + boxWidth * frac
                drawCircle(
                    color = Color(0xFF64748B),
                    radius = boxWidth * 0.12f,
                    center = Offset(gx, gaugeY),
                )
                drawCircle(
                    color = Color(0xFFF8FAFC),
                    radius = boxWidth * 0.095f,
                    center = Offset(gx, gaugeY),
                )
                drawLine(
                    color = Color(0xFF0F172A),
                    start = Offset(gx, gaugeY),
                    end = Offset(gx - boxWidth * 0.055f, gaugeY - boxWidth * 0.055f),
                    strokeWidth = 2f,
                    cap = StrokeCap.Round,
                )
            }

            // 7. Twin royal-blue 20" sediment cartridge filter housings below gauges
            val filterTop = instTop + instHeight + h * 0.015f
            val filterW = w * 0.056f
            val filterH = h * 0.26f
            listOf(w * 0.345f, w * 0.412f).forEach { fx ->
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color(0xFF0369A1), Color(0xFF0EA5E9), Color(0xFF075985)),
                        startX = fx,
                        endX = fx + filterW,
                    ),
                    topLeft = Offset(fx, filterTop),
                    size = Size(filterW, filterH),
                    cornerRadius = CornerRadius(6f, 6f),
                )
                drawRect(
                    color = Color(0xFF1E293B),
                    topLeft = Offset(fx - 2f, filterTop),
                    size = Size(filterW + 4f, h * 0.022f),
                )
            }

            // 8. Dark PVC manifold piping connecting heads & filters
            drawLine(
                color = Color(0xFF334155),
                start = Offset(w * 0.20f, h * 0.16f),
                end = Offset(w * 0.78f, h * 0.16f),
                strokeWidth = 5f,
            )
            drawLine(
                color = Color(0xFF334155),
                start = Offset(w * 0.35f, filterTop + filterH + h * 0.04f),
                end = Offset(w * 0.54f, filterTop + filterH + h * 0.04f),
                strokeWidth = 5f,
            )

            // 9. Stainless outer rectangular skid beams (foreground)
            val steelBrush = Brush.linearGradient(
                colors = listOf(Color(0xFFE2E8F0), Color(0xFF94A3B8), Color(0xFFCBD5E1)),
                start = Offset(frameLeft, frameTop),
                end = Offset(frameRight, frameBottom),
            )
            drawRect(
                brush = steelBrush,
                topLeft = Offset(frameLeft, frameTop),
                size = Size(frameRight - frameLeft, frameBottom - frameTop),
                style = Stroke(width = frameStroke, join = StrokeJoin.Miter),
            )
            // Internal stainless vertical struts
            drawLine(
                brush = steelBrush,
                start = Offset(w * 0.29f, frameTop),
                end = Offset(w * 0.29f, frameBottom),
                strokeWidth = frameStroke * 0.78f,
            )
            drawLine(
                brush = steelBrush,
                start = Offset(w * 0.515f, frameTop),
                end = Offset(w * 0.515f, frameBottom),
                strokeWidth = frameStroke * 0.78f,
            )
        }
    }
}

/**
 * Clean outlined search bar used both as the landing-screen search trigger (which opens the
 * popup search module as soon as the user taps or starts typing) and as the live auto-focused
 * search input inside [PurveyorJobsSearchModal].
 */
@Composable
fun PurveyorJobsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onActivateSearch: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .let { base ->
                if (onActivateSearch != null) {
                    base
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onActivateSearch)
                } else {
                    base
                }
            },
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Canvas,
        border = BorderStroke(1.dp, JobsSearchBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (onActivateSearch != null) {
                Text(
                    text = query.ifEmpty { "Search Client, Site, Asset ID or Job #" },
                    fontFamily = PurveyorFontFamily,
                    fontSize = if (query.isEmpty()) 12.5.sp else 13.5.sp,
                    fontWeight = if (query.isEmpty()) FontWeight.Normal else FontWeight.Medium,
                    color = if (query.isEmpty()) JobsSearchPlaceholder else PurveyorBrandColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        fontFamily = PurveyorFontFamily,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.Ink,
                    ),
                    cursorBrush = SolidColor(PurveyorBrandColors.Cyan),
                    modifier = Modifier
                        .weight(1f)
                        .let { m -> if (focusRequester != null) m.focusRequester(focusRequester) else m },
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = "Search Client, Site, Asset ID or Job #",
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Normal,
                                    color = JobsSearchPlaceholder,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
            }

            if (query.isNotEmpty()) {
                Text(
                    text = "Clear",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = PurveyorBrandColors.CyanDark,
                    modifier = Modifier
                        .clickable(role = Role.Button) { onQueryChange("") }
                        .padding(start = 8.dp),
                )
            }
        }
    }
}

/**
 * Light-grey rounded filter chips rendered inside the Jobs Search popup module.
 * Selected chips highlight in Purveyor Cyan with bold jet-black typography.
 */
@Composable
fun PurveyorJobsFilterPillRow(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { option ->
            val key = option.first
            val label = option.second
            val selected = selectedKey.equals(key, ignoreCase = true)
            Surface(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button) { onSelect(key) },
                shape = RoundedCornerShape(10.dp),
                color = if (selected) PurveyorBrandColors.Cyan else ModalFilterPillIdleBg,
                border = if (selected) BorderStroke(1.dp, PurveyorBrandColors.CyanDark) else null,
            ) {
                Text(
                    text = label,
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = PurveyorBrandColors.Jet,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/**
 * Full-screen Jobs Search & Filter popup module shown when the technician taps/starts typing
 * in the My Jobs search bar or selects a KPI tile.
 * Displays a dimmed top header backdrop with a crisp white close (`×`) button and a white
 * scrollable sheet containing the live search box, status & system filter pills, and Cyan
 * Job Cards with royal-blue action buttons.
 */
@Composable
fun PurveyorJobsSearchModal(
    state: JobCardUiState,
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onSystemTypeFilterChange: (String) -> Unit,
    onSelectJob: (String) -> Unit,
    onDismiss: () -> Unit,
    autoFocusSearch: Boolean = true,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        PurveyorJobsSearchModalContent(
            state = state,
            onSearchChange = onSearchChange,
            onStatusFilterChange = onStatusFilterChange,
            onSystemTypeFilterChange = onSystemTypeFilterChange,
            onSelectJob = { jobId ->
                onDismiss()
                onSelectJob(jobId)
            },
            onDismiss = onDismiss,
            autoFocusSearch = autoFocusSearch,
            accessToken = accessToken,
            deviceId = deviceId,
            onEditSiteImage = onEditSiteImage,
        )
    }
}

@Composable
internal fun PurveyorJobsSearchModalContent(
    state: JobCardUiState,
    onSearchChange: (String) -> Unit,
    onStatusFilterChange: (String) -> Unit,
    onSystemTypeFilterChange: (String) -> Unit,
    onSelectJob: (String) -> Unit,
    onDismiss: () -> Unit,
    autoFocusSearch: Boolean = false,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    val searchFocusRequester = remember { FocusRequester() }
    LaunchedEffect(autoFocusSearch) {
        if (autoFocusSearch) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    val dynamicSystemFilters = remember(state.allJobs) {
        buildList {
            add("ALL" to "All Systems")
            state.allJobs
                .map { it.systemType.trim() }
                .filter { it.isNotBlank() }
                .distinctBy { it.lowercase() }
                .sorted()
                .forEach { type -> add(type to type) }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .imePadding(),
    ) {
        // Dimmed top band showing the profile header underneath + white close (×) button
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(148.dp)
                .clickable(onClick = onDismiss),
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 20.dp, end = 16.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = "Close job search modal" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.size(22.dp)) {
                    val stroke = 2.6.dp.toPx()
                    drawLine(
                        color = Color.White,
                        start = Offset(2f, 2f),
                        end = Offset(size.width - 2f, size.height - 2f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                    drawLine(
                        color = Color.White,
                        start = Offset(size.width - 2f, 2f),
                        end = Offset(2f, size.height - 2f),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
        }

        // White popup module sheet containing Search, Filter Chips, and Cyan Job Cards
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp),
            color = PurveyorBrandColors.Canvas,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                PurveyorJobsSearchBar(
                    query = state.searchQuery,
                    onQueryChange = onSearchChange,
                    focusRequester = searchFocusRequester,
                )

                PurveyorJobsFilterPillRow(
                    options = listOf(
                        "ALL" to "All",
                        "ASSIGNED" to "Assigned",
                        "PENDING_SIGN_OFF" to "Pending Sign-off",
                        "ACTIVE" to "Active",
                        "COMPLETED" to "Completed",
                    ),
                    selectedKey = state.statusFilter,
                    onSelect = onStatusFilterChange,
                )

                if (dynamicSystemFilters.size > 1) {
                    PurveyorJobsFilterPillRow(
                        options = dynamicSystemFilters,
                        selectedKey = state.systemTypeFilter,
                        onSelect = onSystemTypeFilterChange,
                    )
                }

                if (state.filteredJobs.isEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = PurveyorBrandColors.SurfaceTint,
                        border = BorderStroke(1.dp, PurveyorBrandColors.BorderLight),
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = if (state.allJobs.isEmpty()) {
                                    "No live Job Cards assigned yet"
                                } else {
                                    "No matching Job Cards found"
                                },
                                fontFamily = PurveyorFontFamily,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = PurveyorBrandColors.Jet,
                            )
                            Text(
                                text = if (state.allJobs.isEmpty()) {
                                    "Dispatched Job Cards from the Purveyor Dashboard appear here automatically."
                                } else {
                                    "Try another Client, Site, Asset ID, or reset your filters."
                                },
                                fontFamily = PurveyorFontFamily,
                                fontSize = 12.sp,
                                color = PurveyorBrandColors.Charcoal,
                            )
                            if (state.searchQuery.isNotBlank() ||
                                state.statusFilter != "ALL" ||
                                !state.systemTypeFilter.equals("ALL", ignoreCase = true)
                            ) {
                                Button(
                                    onClick = {
                                        onSearchChange("")
                                        onStatusFilterChange("ALL")
                                        onSystemTypeFilterChange("ALL")
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = PurveyorBrandColors.Cyan,
                                        contentColor = PurveyorBrandColors.Jet,
                                    ),
                                ) {
                                    Text(
                                        text = "Reset Filters",
                                        fontFamily = PurveyorFontFamily,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    state.filteredJobs.forEach { job ->
                        val assignedSummary = job.assignedTechnicians
                            .takeIf { it.isNotEmpty() }
                            ?.joinToString(", ") { state.technicianDisplayName(it) }
                        PurveyorModalCyanJobCard(
                            job = job,
                            assignedNamesSummary = assignedSummary,
                            onSelectJob = onSelectJob,
                            siteImageUrl = state.resolveSiteImageUrl(job),
                            accessToken = accessToken,
                            deviceId = deviceId,
                            onEditSiteImage = onEditSiteImage,
                        )
                    }
                }
            }
        }
    }
}

/**
 * High-contrast Purveyor Cyan Job Card displayed inside the Jobs Search popup module:
 * bold Job Card number + status/assignee header, timestamp + job type, default/linked site photo box
 * with dark scrim and white Client/Site/Asset/Channel overlay, and a full-width royal-blue CTA.
 */
@Composable
fun PurveyorModalCyanJobCard(
    job: JobCard,
    assignedNamesSummary: String?,
    onSelectJob: (String) -> Unit,
    modifier: Modifier = Modifier,
    siteImageUrl: String? = job.siteImageUrl,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    val isAssigned = job.status == JobCardStatus.ASSIGNED
    val channelTypeLabel = if (job.channelScope == "JOB_CARD") "Job Channel" else "Asset Channel"
    val assetHeadline = if (job.hasAsset) job.assetName else "Standalone Job (${job.systemType})"
    val rightStatusLine = buildString {
        append(job.urgency.wireName)
        append(" - ")
        append(job.status.displayLabel)
        if (!assignedNamesSummary.isNullOrBlank()) {
            append(": ")
            append(assignedNamesSummary)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button) { onSelectJob(job.id) },
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Cyan,
        border = BorderStroke(1.dp, ModalCyanCardBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = job.jobCardNo,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = PurveyorBrandColors.Jet,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = rightStatusLine,
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        color = PurveyorBrandColors.Jet,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 8.dp),
                    )
                }
                Text(
                    text = "${job.scheduledTimeLabel} - ${job.jobType.wireName}",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.Jet,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Default / Linked Site Visual Box with atmospheric dark overlay + white metadata
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(254.dp)
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                PurveyorDefaultAssetVisual(
                    systemType = job.systemType,
                    siteImageUrl = siteImageUrl,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colorStops = arrayOf(
                                    0.0f to Color.Black.copy(alpha = 0.44f),
                                    0.52f to Color.Black.copy(alpha = 0.56f),
                                    0.80f to Color.Black.copy(alpha = 0.78f),
                                    1.0f to Color.Black.copy(alpha = 0.88f),
                                ),
                            ),
                        ),
                )
                if (onEditSiteImage != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onEditSiteImage(job) },
                        shape = RoundedCornerShape(10.dp),
                        color = Color.Black.copy(alpha = 0.62f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.35f)),
                    ) {
                        Text(
                            text = "Update Site Photo",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "Client: ${job.clientName}",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "SITE: ${job.siteName} - ${job.siteLocation}",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.94f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "ASSET: $assetHeadline",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "Channel: ${job.channelHandle} ($channelTypeLabel)",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Normal,
                        color = Color.White.copy(alpha = 0.90f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Button(
                onClick = { onSelectJob(job.id) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = ModalRoyalBlueButton,
                    contentColor = Color.White,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = if (isAssigned) "Review & Accept Job" else "Continue Workflow (${job.status.displayLabel})",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Modal dialog allowing the signed-in technician to update their display name and profile photo
 * (via camera capture or gallery picker), syncing directly with the Purveyor Dashboard Users page.
 */
@Composable
fun PurveyorEditProfileDialog(
    technicianId: String,
    currentDisplayName: String,
    currentPhotoUrl: String?,
    accessToken: String?,
    deviceId: String?,
    isUpdating: Boolean,
    onSaveName: (String) -> Unit,
    onCapturePhoto: () -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onClearPhoto: () -> Unit,
    onDismiss: () -> Unit,
) {
    var nameDraft by remember(currentDisplayName) { mutableStateOf(currentDisplayName) }

    Dialog(onDismissRequest = { if (!isUpdating) onDismiss() }) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Canvas,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Update Technician Profile",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
                Text(
                    text = "Changes sync automatically with the Purveyor Dashboard Staff Directory.",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    color = PurveyorBrandColors.Charcoal,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PurveyorDefaultTechnicianAvatar(
                        technicianId = technicianId,
                        size = 72.dp,
                        remotePhotoUrl = currentPhotoUrl,
                        accessToken = accessToken,
                        deviceId = deviceId,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = technicianId,
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PurveyorBrandColors.Ink,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onCapturePhoto,
                                enabled = !isUpdating,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PurveyorBrandColors.Cyan,
                                    contentColor = PurveyorBrandColors.Jet,
                                ),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "Camera",
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            OutlinedButton(
                                onClick = onPickGalleryPhoto,
                                enabled = !isUpdating,
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = "Gallery",
                                    fontFamily = PurveyorFontFamily,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = PurveyorBrandColors.Jet,
                                )
                            }
                        }
                        if (!currentPhotoUrl.isNullOrBlank()) {
                            Text(
                                text = "Reset to default avatar",
                                fontFamily = PurveyorFontFamily,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = JobsCrimsonButton,
                                modifier = Modifier.clickable(enabled = !isUpdating, onClick = onClearPhoto),
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    label = {
                        Text(
                            text = "Full Name / Display Name",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                        )
                    },
                    singleLine = true,
                    enabled = !isUpdating,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (isUpdating) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Syncing profile with Purveyor server...",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.5.sp,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss, enabled = !isUpdating) {
                        Text(
                            text = "Close",
                            fontFamily = PurveyorFontFamily,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Button(
                        onClick = { onSaveName(nameDraft.trim()) },
                        enabled = !isUpdating && nameDraft.trim().length >= 2,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Cyan,
                            contentColor = PurveyorBrandColors.Jet,
                        ),
                    ) {
                        Text(
                            text = "Save Name",
                            fontFamily = PurveyorFontFamily,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Modal dialog allowing the technician to update the default site/project image linked to a Job
 * Card's Asset/Project (or standalone site), updating both Android and the Purveyor Dashboard.
 */
@Composable
fun PurveyorUpdateSiteImageDialog(
    job: JobCard,
    currentSiteImageUrl: String?,
    accessToken: String?,
    deviceId: String?,
    isUpdating: Boolean,
    onCaptureSitePhoto: () -> Unit,
    onPickGalleryPhoto: () -> Unit,
    onDismiss: () -> Unit,
) {
    val linkedTargetLabel = if (job.hasAsset) {
        "project ${job.assetId} (${job.assetName})"
    } else {
        "site ${job.siteName}"
    }

    Dialog(onDismissRequest = { if (!isUpdating) onDismiss() }) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            color = PurveyorBrandColors.Canvas,
            shadowElevation = 8.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Update Default Site Image",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
                Text(
                    text = "Links directly to $linkedTargetLabel and updates across Dashboard & Android.",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    color = PurveyorBrandColors.Charcoal,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(164.dp)
                        .clip(RoundedCornerShape(10.dp)),
                ) {
                    PurveyorDefaultAssetVisual(
                        systemType = job.systemType,
                        siteImageUrl = currentSiteImageUrl,
                        accessToken = accessToken,
                        deviceId = deviceId,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.34f)),
                    )
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp),
                    ) {
                        Text(
                            text = job.clientName,
                            fontFamily = PurveyorFontFamily,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                        Text(
                            text = job.siteName,
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.sp,
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }

                if (isUpdating) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Uploading & linking site photo...",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 11.5.sp,
                            color = PurveyorBrandColors.Charcoal,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onCaptureSitePhoto,
                        enabled = !isUpdating,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PurveyorBrandColors.Cyan,
                            contentColor = PurveyorBrandColors.Jet,
                        ),
                    ) {
                        Text(
                            text = "Take Site Photo (Camera)",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    OutlinedButton(
                        onClick = onPickGalleryPhoto,
                        enabled = !isUpdating,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(
                            text = "Choose from Gallery",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = PurveyorBrandColors.Jet,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        TextButton(onClick = onDismiss, enabled = !isUpdating) {
                            Text(
                                text = "Cancel",
                                fontFamily = PurveyorFontFamily,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Loads an authenticated backend photo (from `/api/ops/photos/{id}/content`) off the main thread
 * and caches it via [BackendMediaClient.loadPhotoBitmap]. Skips network calls inside Compose Previews.
 */
@Composable
private fun rememberBackendImageBitmap(
    remoteUrl: String?,
    accessToken: String?,
    deviceId: String?,
): ImageBitmap? {
    val isPreview = LocalInspectionMode.current
    val context = LocalContext.current
    val normalized = remoteUrl?.trim().orEmpty()
    val bitmap by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = normalized,
        key2 = accessToken,
        key3 = deviceId,
    ) {
        if (isPreview || normalized.isBlank()) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.IO) {
            runCatching {
                BackendMediaClient.loadPhotoBitmap(
                    remoteUrl = normalized,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    context = context,
                    maxDimension = 1200,
                ).first?.asImageBitmap()
            }.getOrNull()
        }
    }
    return bitmap
}

/**
 * Safely decodes an optional drop-in raster drawable by resource name.
 * Uses [BitmapFactory.decodeResource] inside `runCatching` so Compose Previews (LayoutLib)
 * gracefully return `null` instead of throwing `Resources.NotFoundException` when a resource
 * has not been placed into `androidApp/res/drawable/` yet.
 */
private fun loadOptionalDrawableBitmap(
    context: android.content.Context,
    names: List<String>,
): ImageBitmap? {
    for (name in names) {
        val resId = runCatching {
            context.resources.getIdentifier(name, "drawable", context.packageName)
        }.getOrDefault(0)
        if (resId != 0) {
            val decoded = runCatching {
                BitmapFactory.decodeResource(context.resources, resId)?.asImageBitmap()
            }.getOrNull()
            if (decoded != null) return decoded
        }
    }
    return null
}

// =========================================================================
// Compose Previews — "My Jobs" Landing Theme & Search Popup Module
// =========================================================================

private fun samplePreviewJobs(): List<JobCard> = listOf(
    JobCard(
        id = "jc-101",
        jobCardNo = "JC-20261212-101",
        assetId = "RO-LIMURU-02",
        assetName = "Commercial RO Bottling Plant 1000 LPH",
        systemType = "RO Plant",
        clientName = "Highlands Dairy ltd",
        erpnextCustomerId = "CUST-HDL-01",
        siteName = "Limuru Bottling Plant",
        siteLocation = "Limuru Industrial Park, Gate B",
        scheduledTimeLabel = "2026-12-12T21:03:00+00.00",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.NORMAL,
        status = JobCardStatus.ASSIGNED,
        idempotencyKey = "preview-jc-101",
        channelId = "asset-RO-LIMURU-02",
        channelScope = "ASSET",
        assignedTechnicians = listOf("Kevin Wasonga"),
    ),
    JobCard(
        id = "jc-120",
        jobCardNo = "JC-20271414-120",
        assetId = "RO-NAKURU-01",
        assetName = "Commercial RO 2000 LPH",
        systemType = "RO Plant",
        clientName = "Rift Valley Bottlers",
        erpnextCustomerId = "CUST-RVB-03",
        siteName = "Nakuru Plant A",
        siteLocation = "Nakuru Industrial Area",
        scheduledTimeLabel = "2026-12-12T21:03:00+00.00",
        jobType = JobType.QUARTERLY_PREVENTIVE,
        urgency = JobUrgency.NORMAL,
        status = JobCardStatus.ASSIGNED,
        idempotencyKey = "preview-jc-120",
        channelId = "asset-RO-NAKURU-01",
        channelScope = "ASSET",
        assignedTechnicians = listOf("James Mutai"),
    ),
    JobCard(
        id = "jc-098",
        jobCardNo = "JC-20261211-098",
        assetId = "MILK-ATM-07",
        assetName = "Dairy Vending ATM 500L",
        systemType = "Milk ATM",
        clientName = "Highlands Dairy ltd",
        erpnextCustomerId = "CUST-HDL-01",
        siteName = "Westlands Retail Hub",
        siteLocation = "Nairobi Westlands",
        scheduledTimeLabel = "2026-12-11T14:30:00+03:00",
        jobType = JobType.COMPLAINS_FAULTS,
        urgency = JobUrgency.HIGH,
        status = JobCardStatus.PENDING_CLIENT_SIGN_OFF,
        idempotencyKey = "preview-jc-098",
        channelId = "asset-MILK-ATM-07",
        channelScope = "ASSET",
        assignedTechnicians = listOf("Kevin Wasonga"),
    ),
)

@Preview(name = "My Jobs — Landing Screen", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorJobsLandingFullPreview() {
    val jobs = remember { samplePreviewJobs() }
    val previewState = remember(jobs) {
        JobCardUiState(
            allJobs = jobs,
            pendingSyncCount = 8,
            lastRealtimeSeq = 16L,
        )
    }

    PurveyorTheme {
        Scaffold(
            containerColor = PurveyorBrandColors.Canvas,
            bottomBar = {
                PurveyorBottomBar(
                    items = listOf(
                        PurveyorBottomTabItem("Jobs", "Jobs", PurveyorNavIcons.Jobs, selected = true) {},
                        PurveyorBottomTabItem("Chat", "Chat", PurveyorNavIcons.Chat, selected = false) {},
                        PurveyorBottomTabItem("Parts", "Parts", PurveyorNavIcons.Inventory, selected = false) {},
                        PurveyorBottomTabItem("Cal", "Calendar", PurveyorNavIcons.Calendar, selected = false) {},
                        PurveyorBottomTabItem("Meter", "Meter", PurveyorNavIcons.Meter, selected = false) {},
                        PurveyorBottomTabItem("Alerts", "Alerts", PurveyorNavIcons.Alerts, selected = false) {},
                    ),
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PurveyorJobsProfileHeader(
                    technicianId = "tech-k-wasonga-1176",
                    deviceId = "purv-and-ff7392ab",
                    lastRealtimeSeq = previewState.lastRealtimeSeq,
                    pendingSyncCount = previewState.totalPendingSyncCount,
                    onSignOut = {},
                    onPullLiveUpdates = {},
                    onSyncPending = {},
                    onQuickAction = {},
                )

                Text(
                    text = "My Jobs",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )

                PurveyorJobsKpiRow(
                    assignedCount = previewState.assignedCount,
                    inProgressCount = previewState.inProgressCount,
                    pendingSignOffCount = previewState.pendingSignOffCount,
                    completedCount = previewState.completedCount,
                    activeStatusFilter = previewState.statusFilter,
                    onToggleStatusFilter = {},
                )

                previewState.upcomingJob?.let { next ->
                    PurveyorNextScheduledVisitCard(
                        job = next,
                        onOpenJob = {},
                    )
                }

                PurveyorJobsSearchBar(
                    query = "",
                    onQueryChange = {},
                    onActivateSearch = {},
                )
            }
        }
    }
}

@Preview(name = "My Jobs — Search Popup Module", showBackground = true, widthDp = 412, heightDp = 892)
@Composable
fun PurveyorJobsSearchModalPreview() {
    val jobs = remember { samplePreviewJobs().filter { it.systemType == "RO Plant" } }
    val previewState = remember(jobs) {
        JobCardUiState(
            allJobs = jobs,
            filteredJobs = jobs,
            pendingSyncCount = 8,
            lastRealtimeSeq = 16L,
        )
    }
    PurveyorTheme {
        Box(modifier = Modifier.fillMaxSize().background(PurveyorBrandColors.Canvas)) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                PurveyorJobsProfileHeader(
                    technicianId = "tech-k-wasonga-1176",
                    deviceId = "purv-and-ff7392ab",
                    lastRealtimeSeq = previewState.lastRealtimeSeq,
                    pendingSyncCount = previewState.totalPendingSyncCount,
                    onSignOut = {},
                    onPullLiveUpdates = {},
                    onSyncPending = {},
                    onQuickAction = {},
                )
                Text(
                    text = "My Jobs",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
            }
            PurveyorJobsSearchModalContent(
                state = previewState,
                onSearchChange = {},
                onStatusFilterChange = {},
                onSystemTypeFilterChange = {},
                onSelectJob = {},
                onDismiss = {},
                autoFocusSearch = false,
            )
        }
    }
}

/**
 * Clean single-row workflow step header matching the Jobs Acceptance & Asset Context theme:
 * - Left: geometric black [PurveyorNavIcons.BackChevron] + 3-line stacked metadata
 *   (Job Card # • Step X/7, Online/Offline · technician handle, Royal Blue Status)
 * - Right: Royal Blue `← Queue` action and Crimson `Sign out` action
 * - Full-bleed crisp hairline bottom divider.
 */
@Composable
fun PurveyorJobStepHeaderBar(
    jobCardNo: String,
    stepIndex: Int,
    isOnline: Boolean,
    technicianLabel: String,
    statusLabel: String,
    onNavigateBack: () -> Unit,
    onBackToQueue: () -> Unit,
    onSignOut: () -> Unit,
    modifier: Modifier = Modifier,
    totalSteps: Int = 7,
    unreadNotificationCount: Int = 0,
    onOpenNotifications: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(PurveyorBrandColors.Canvas)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onNavigateBack)
                    .semantics { contentDescription = "Navigate back" },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = PurveyorNavIcons.BackChevron,
                    contentDescription = "Navigate back",
                    tint = PurveyorBrandColors.Jet,
                    modifier = Modifier.size(26.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = "$jobCardNo • Step $stepIndex/$totalSteps",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${if (isOnline) "Online" else "Offline"} · $technicianLabel",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "Status: $statusLabel",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (stepIndex == 3) PurveyorBrandColors.Ink else ModalRoyalBlueButton,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (onOpenNotifications != null) {
                PurveyorNotificationBellButton(
                    unreadCount = unreadNotificationCount,
                    onClick = onOpenNotifications,
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "← Queue",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (stepIndex == 3) PurveyorBrandColors.Ink else ModalRoyalBlueButton,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onBackToQueue)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
                Text(
                    text = "Sign out",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = JobsCrimsonButton,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(role = Role.Button, onClick = onSignOut)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(0.75.dp)
                .background(Color(0xFF4B5563)),
        )
    }
}

/**
 * Blush-pink featured Job Acceptance & Asset Context card:
 * - Site / Client / Asset / Channel identity header above the bright un-dimmed site visual
 * - Full-width rounded [PurveyorDefaultAssetVisual] (renders linked project/site photo or RO default)
 * - Previous Work & Service Context heading + remarks
 * - Outlined white/crimson Data Sheet button + solid crimson Accept & Start Job CTA.
 */
@Composable
fun PurveyorJobAcceptanceContextCard(
    job: JobCard,
    onRequestDataSheet: () -> Unit,
    onAcceptJob: () -> Unit,
    modifier: Modifier = Modifier,
    siteImageUrl: String? = job.siteImageUrl,
    accessToken: String? = null,
    deviceId: String? = null,
    onEditSiteImage: ((JobCard) -> Unit)? = null,
) {
    val channelTypeLabel = if (job.channelScope == "JOB_CARD") "Job Channel" else "Asset Channel"
    val assetHeadline = if (job.hasAsset) job.assetName else "Standalone Job (${job.systemType})"

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = PurveyorBrandColors.Blush,
        border = BorderStroke(1.dp, JobsBlushBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "SITE: ${job.siteName} - ${job.siteLocation}",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 16.5.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
                Text(
                    text = "Client: ${job.clientName}",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = PurveyorBrandColors.Ink,
                )
                Text(
                    text = "ASSET: $assetHeadline",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.Ink,
                )
                Text(
                    text = "Channel: ${job.channelHandle} ($channelTypeLabel)",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.Charcoal,
                )
            }

            // Bright, crisp rounded Site / Asset visual (no dark scrim)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(292.dp)
                    .clip(RoundedCornerShape(10.dp)),
            ) {
                PurveyorDefaultAssetVisual(
                    systemType = job.systemType,
                    siteImageUrl = siteImageUrl,
                    accessToken = accessToken,
                    deviceId = deviceId,
                    modifier = Modifier.fillMaxSize(),
                )

                if (onEditSiteImage != null) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button) { onEditSiteImage(job) },
                        shape = RoundedCornerShape(10.dp),
                        color = Color.Black.copy(alpha = 0.48f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.42f)),
                    ) {
                        Text(
                            text = "Update Site Photo",
                            fontFamily = PurveyorFontFamily,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Previous Work & Service Context",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
                Text(
                    text = job.previousContextNote.ifBlank { "No prior fault remarks" },
                    fontFamily = PurveyorFontFamily,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                    color = PurveyorBrandColors.Ink,
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onRequestDataSheet,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, JobsCrimsonButton),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = PurveyorBrandColors.Canvas,
                        contentColor = JobsCrimsonButton,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = "Request Data Sheet (Specs, Telemetry & PDFs)",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = JobsCrimsonButton,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Button(
                    onClick = onAcceptJob,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = JobsCrimsonButton,
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp),
                ) {
                    Text(
                        text = "Accept & Start Job (Stamp Server Time + GPS)",
                        fontFamily = PurveyorFontFamily,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Preview(name = "Step 2 — Jobs Acceptance & Asset Context", showBackground = true, widthDp = 412, heightDp = 915)
@Composable
fun PurveyorJobAcceptanceThemePreview() {
    val sampleJob = remember {
        samplePreviewJobs().first().copy(
            jobCardNo = "JC-20261217-101",
            status = JobCardStatus.ACCEPTED,
            previousContextNote = "",
        )
    }
    PurveyorTheme {
        Scaffold(
            containerColor = PurveyorBrandColors.Canvas,
            topBar = {
                PurveyorJobStepHeaderBar(
                    jobCardNo = sampleJob.jobCardNo,
                    stepIndex = 2,
                    totalSteps = 7,
                    isOnline = true,
                    technicianLabel = "tech-k-wasonga-1176",
                    statusLabel = sampleJob.status.displayLabel,
                    onNavigateBack = {},
                    onBackToQueue = {},
                    onSignOut = {},
                )
            },
            bottomBar = {
                PurveyorBottomBar(
                    items = listOf(
                        PurveyorBottomTabItem("Jobs", "Jobs", PurveyorNavIcons.Jobs, selected = true) {},
                        PurveyorBottomTabItem("Chat", "Chat", PurveyorNavIcons.Chat, selected = false) {},
                        PurveyorBottomTabItem("Parts", "Parts", PurveyorNavIcons.Inventory, selected = false) {},
                        PurveyorBottomTabItem("Cal", "Calendar", PurveyorNavIcons.Calendar, selected = false) {},
                        PurveyorBottomTabItem("Meter", "Meter", PurveyorNavIcons.Meter, selected = false) {},
                        PurveyorBottomTabItem("Alerts", "Alerts", PurveyorNavIcons.Alerts, selected = false) {},
                    ),
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "Jobs Acceptance & Asset Context",
                    fontFamily = PurveyorFontFamily,
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Bold,
                    color = PurveyorBrandColors.Jet,
                )
                PurveyorJobAcceptanceContextCard(
                    job = sampleJob,
                    onRequestDataSheet = {},
                    onAcceptJob = {},
                )
                PurveyorJobsSearchBar(
                    query = "",
                    onQueryChange = {},
                    onActivateSearch = {},
                )
            }
        }
    }
}
