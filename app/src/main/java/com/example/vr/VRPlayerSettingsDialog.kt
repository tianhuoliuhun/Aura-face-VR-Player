package com.example.vr

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BubbleChart
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.ViewInAr
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.BuildConfig
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.vr.Ios26LiquidGlassTheme.ios26LiquidPanel

/**
 * 播放器二级设置弹窗外壳与双列分组骨架（从 VRPlayerScreen.kt 拆出）。
 */
@Composable
internal fun BoxScope.PlayerSettingsDialogOverlay(
    isSettingsDialogOpen: Boolean,
    onDismiss: () -> Unit,
    accentColor: Color,
    isIos26Glass: Boolean = false,
    expandedSettings: Set<String>,
    onToggleSettings: (String) -> Unit,
    onShowLicensesDialog: () -> Unit,
    onKeepUiAlight: () -> Unit,
    headerContent: @Composable () -> Unit,
    sectionTheme: @Composable () -> Unit,
    sectionProjection: @Composable () -> Unit,
    sectionSubtitle: @Composable () -> Unit,
    sectionAiSubtitle: @Composable () -> Unit,
    sectionDanmu: @Composable () -> Unit,
    sectionFloatingBall: @Composable () -> Unit,
    sectionDecoder: @Composable () -> Unit,
    sectionEnhance: @Composable () -> Unit,
    section8K: @Composable () -> Unit,
    beautyColumnContent: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = isSettingsDialogOpen,
        enter = fadeIn(animationSpec = tween(300, easing = EaseInOutCubic)) +
            scaleIn(initialScale = 0.90f, animationSpec = tween(400, easing = CustomEaseOutBack)),
        exit = fadeOut(animationSpec = tween(250, easing = EaseInOutCubic)) +
            scaleOut(targetScale = 0.95f, animationSpec = tween(250, easing = EaseInOutCubic)),
        modifier = Modifier.fillMaxSize()
    ) {
        val isPortrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
        var portraitTab by remember { mutableIntStateOf(0) }
        val generalScrollState = rememberScrollState()
        val beautyScrollState = rememberScrollState()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f))
                .clickable { onDismiss() }
                .padding(
                    horizontal = if (isPortrait) 16.dp else 40.dp,
                    vertical = if (isPortrait) 24.dp else 20.dp
                ),
            contentAlignment = Alignment.Center
        ) {
            Card(
                shape = RoundedCornerShape(24.dp),
                border = if (isIos26Glass) null else BorderStroke(1.dp, Color(0x22FFFFFF)),
                colors = CardDefaults.cardColors(
                    containerColor = if (isIos26Glass) Color.Transparent else Color(0xFC18171C)
                ),
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .then(
                        if (isIos26Glass) Modifier.ios26LiquidPanel(
                            shape = RoundedCornerShape(24.dp),
                            accentColor = accentColor,
                            surfaceTint = Color(0xFF10131C)
                        ) else Modifier
                    )
                    .clickable(enabled = false) {}
                    .testTag("secondary_settings_dialog_card")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(if (isPortrait) 16.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (isPortrait) 12.dp else 16.dp)
                ) {
                    headerContent()

                    val generalGroupsContent: @Composable () -> Unit = {
                        SettingsGroup(stringResource(R.string.group_title_ui_theme), "theme", Icons.Default.Palette, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionTheme() }
                        SettingsGroup(stringResource(R.string.group_title_projection), "proj", Icons.Default.ViewInAr, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionProjection() }
                        SettingsGroup(stringResource(R.string.group_title_subtitle), "sub", Icons.Default.Subtitles, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionSubtitle() }
                        SettingsGroup(stringResource(R.string.group_title_ai_subtitle), "aisub", Icons.Default.Mic, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionAiSubtitle() }
                        SettingsGroup(stringResource(R.string.group_title_danmu), "danmu", Icons.Default.ChatBubble, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionDanmu() }
                        SettingsGroup(stringResource(R.string.group_title_floating_ball), "ball", Icons.Default.BubbleChart, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionFloatingBall() }
                        SettingsGroup(stringResource(R.string.group_title_decoder), "decode", Icons.Default.Memory, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionDecoder() }
                        SettingsGroup(stringResource(R.string.group_title_enhance), "enhance", Icons.Default.AutoAwesome, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { sectionEnhance() }
                        SettingsGroup(stringResource(R.string.group_title_8k_hw), "8k", Icons.Default.HighQuality, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) { section8K() }
                        SettingsGroup(stringResource(R.string.group_title_about), "about", Icons.Default.Info, expandedGroups = expandedSettings, onToggle = onToggleSettings, accentColor = accentColor, onInteract = onKeepUiAlight) {
                                if (BuildConfig.ENABLE_GITHUB_UPDATE) {
                                val aboutCtx = LocalContext.current
                                val aboutScope = rememberCoroutineScope()
                                var checkingUpdate by remember { mutableStateOf(false) }
                                var updateStatusText by remember { mutableStateOf<String?>(null) }
                                var pendingRelease by remember { mutableStateOf<GitHubUpdateChecker.ReleaseInfo?>(null) }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.04f))
                                        .clickable(enabled = !checkingUpdate) {
                                            onKeepUiAlight()
                                            checkingUpdate = true
                                            updateStatusText = aboutCtx.getString(R.string.update_checking)
                                            aboutScope.launch {
                                                when (val res = GitHubUpdateChecker.checkLatest()) {
                                                    is GitHubUpdateChecker.CheckResult.UpdateAvailable -> {
                                                        updateStatusText = aboutCtx.getString(R.string.update_found_title, res.release.tagName)
                                                        pendingRelease = res.release
                                                    }
                                                    is GitHubUpdateChecker.CheckResult.UpToDate -> {
                                                        val msg = aboutCtx.getString(R.string.update_latest_fmt, res.currentVersion)
                                                        updateStatusText = msg
                                                        Toast.makeText(aboutCtx, msg, Toast.LENGTH_SHORT).show()
                                                    }
                                                    is GitHubUpdateChecker.CheckResult.Error -> {
                                                        val msg = aboutCtx.getString(R.string.update_failed_fmt, res.message)
                                                        updateStatusText = msg
                                                        Toast.makeText(aboutCtx, msg, Toast.LENGTH_SHORT).show()
                                                    }
                                                }
                                                checkingUpdate = false
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp)
                                        .testTag("settings_check_update_row"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.update_check_title),
                                            color = Color.White.copy(alpha = 0.85f),
                                            fontSize = 11.sp
                                        )
                                        Text(
                                            text = updateStatusText ?: stringResource(R.string.update_current_version_fmt, BuildConfig.VERSION_NAME),
                                            color = Color.White.copy(alpha = 0.45f),
                                            fontSize = 10.sp
                                        )
                                    }
                                    if (checkingUpdate) {
                                        CircularProgressIndicator(
                                            color = accentColor,
                                            strokeWidth = 1.8.dp,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    } else {
                                        Text(
                                            text = stringResource(R.string.update_check_action),
                                            color = accentColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                pendingRelease?.let { rel ->
                                    AlertDialog(
                                        onDismissRequest = { pendingRelease = null },
                                        containerColor = Color(0xFC18171C),
                                        title = {
                                            Text(
                                                text = stringResource(R.string.update_found_title, rel.tagName),
                                                color = Color.White,
                                                fontSize = 16.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        },
                                        text = {
                                            Text(
                                                text = rel.notes.ifBlank { rel.htmlUrl },
                                                color = Color.White.copy(alpha = 0.85f),
                                                fontSize = 12.sp,
                                                lineHeight = 18.sp,
                                                modifier = Modifier
                                                    .heightIn(max = 280.dp)
                                                    .verticalScroll(rememberScrollState())
                                            )
                                        },
                                        confirmButton = {
                                            TextButton(
                                                onClick = {
                                                    val targetUrl = rel.apkDownloadUrl ?: rel.htmlUrl
                                                    runCatching {
                                                        aboutCtx.startActivity(
                                                            Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                        )
                                                    }
                                                    pendingRelease = null
                                                }
                                            ) {
                                                Text(stringResource(R.string.update_download_now), color = accentColor)
                                            }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { pendingRelease = null }) {
                                                Text(stringResource(R.string.action_cancel), color = Color.White.copy(alpha = 0.7f))
                                            }
                                        }
                                    )
                                }
                                } else {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color.White.copy(alpha = 0.04f))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "v${BuildConfig.VERSION_NAME}",
                                            color = Color.White.copy(alpha = 0.7f),
                                            fontSize = 11.sp
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.04f))
                                        .clickable { onShowLicensesDialog(); onKeepUiAlight() }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.licenses_title),
                                            color = Color.White.copy(alpha = 0.85f),
                                            fontSize = 11.sp
                                        )
                                        Text(
                                            text = stringResource(R.string.licenses_desc),
                                            color = Color.White.copy(alpha = 0.45f),
                                            fontSize = 10.sp
                                        )
                                    }
                                    Text(
                                        text = stringResource(R.string.action_view),
                                        color = accentColor,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                    if (isPortrait) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.06f))
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                0 to stringResource(R.string.settings_tab_general),
                                1 to stringResource(R.string.settings_tab_beauty)
                            ).forEach { (idx, label) ->
                                val selected = portraitTab == idx
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(if (selected) accentColor.copy(alpha = 0.28f) else Color.Transparent)
                                        .clickable {
                                            portraitTab = idx
                                            onKeepUiAlight()
                                        }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        color = if (selected) accentColor else Color.White.copy(alpha = 0.7f),
                                        fontSize = 13.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            }
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(if (portraitTab == 0) generalScrollState else beautyScrollState),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (portraitTab == 0) generalGroupsContent() else beautyColumnContent()
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1.3f)
                                    .fillMaxHeight()
                                    .verticalScroll(generalScrollState),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                generalGroupsContent()
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1.3f)
                                    .fillMaxHeight()
                                    .verticalScroll(beautyScrollState),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                beautyColumnContent()
                            }
                        }
                    }
                }
            }
        }
    }
}
