package com.lspledger.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ReceiptLong
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DonutLarge
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.HazeTint
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import kotlin.math.abs
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lspledger.app.data.AiConfig
import com.lspledger.app.data.AppPreferences
import com.lspledger.app.data.CategoryEntity
import com.lspledger.app.data.DailyStat
import com.lspledger.app.data.LedgerEventBus
import com.lspledger.app.data.LedgerRepository
import com.lspledger.app.data.LocalAiBackend
import com.lspledger.app.data.RawEventItem
import com.lspledger.app.data.RecordType
import com.lspledger.app.data.TransactionItem
import com.lspledger.app.engine.LocalKotlinRuleEngine
import com.lspledger.app.sync.WebDavAutoSync
import com.lspledger.app.ui.AddRecordOverlay
import com.lspledger.app.ui.BillsPage
import com.lspledger.app.ui.CategoryManagerOverlay
import com.lspledger.app.ui.LspLedgerTheme
import com.lspledger.app.ui.OnboardingOverlay
import com.lspledger.app.ui.RulesAiSection
import com.lspledger.app.ui.SettingsPage
import com.lspledger.app.ui.StatsSection
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.util.Calendar

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            LspLedgerTheme {
                LspLedgerRootScreen()
            }
        }
    }
}

/**
 * 1:1 AsteriskNG Miuix shell architecture:
 * - Outer Scaffold with floating HyperOS pill navigation dock
 * - HorizontalPager keeping all 4 pages alive for 120fps swipe & tap transitions
 * - Each page owns its own Scaffold + MiuixScrollBehavior collapsing TopAppBar + overScrollVertical
 */
@Composable
private fun LspLedgerRootScreen() {
    val context = LocalContext.current
    val repository = remember { LedgerRepository(context) }
    val appPrefs = remember { AppPreferences(context) }
    val scope = rememberCoroutineScope()

    val categories by repository.categories.collectAsState()
    val transactions by repository.transactions.collectAsState()
    val daily7Stats by repository.daily7Stats.collectAsState()
    val daily30Stats by repository.daily30Stats.collectAsState()
    val rawEvents by repository.rawEvents.collectAsState()
    val customRules by repository.customRules.collectAsState()
    val overlayOpaque by appPrefs.overlayOpaque.collectAsState()
    val localSlmEnabled by appPrefs.localSlmEnabled.collectAsState()
    val localAiBackend by appPrefs.localAiBackend.collectAsState()
    val aiConfig by appPrefs.aiConfig.collectAsState()
    val webDavConfig by appPrefs.webDavConfig.collectAsState()
    val webDavSyncInterval by appPrefs.webDavSyncInterval.collectAsState()
    val lastWebDavSyncAt by appPrefs.lastWebDavSyncAt.collectAsState()
    val onboardingCompleted by appPrefs.onboardingCompleted.collectAsState()
    val autoRecordToastOnly by appPrefs.autoRecordToastOnly.collectAsState()
    val xposedStatus by LspLedgerApp.xposedStatus.collectAsState()
    val ruleEngine = remember { LocalKotlinRuleEngine() }

    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var forceShowOnboarding by remember { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canOverlay = Settings.canDrawOverlays(context)
                scope.launch { repository.refreshAll() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(Unit) {
        repository.refreshAll()
        WebDavAutoSync.checkPeriodicSync(context)
        LedgerEventBus.changes.collect {
            repository.refreshAll()
        }
    }

    val navItems = remember {
        listOf(
            NavigationItem("账单", Icons.AutoMirrored.Rounded.ReceiptLong),
            NavigationItem("统计", Icons.Rounded.DonutLarge),
            NavigationItem("AI 识别", Icons.Rounded.AutoAwesome),
            NavigationItem("设置", Icons.Rounded.Settings)
        )
    }

    val pagerState = rememberPagerState(initialPage = 0, pageCount = { navItems.size })
    var showAddSheet by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<TransactionItem?>(null) }
    var lastSheetItem by remember { mutableStateOf<TransactionItem?>(null) }
    var sheetSessionKey by remember { mutableIntStateOf(0) }
    var showCategoryManager by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            if (page == 3) {
                canOverlay = Settings.canDrawOverlays(context)
            }
        }
    }

    val monthBounds = remember {
        Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    val monthTransactions = remember(transactions) {
        transactions.filter { it.occurredAt >= monthBounds }
    }
    val monthExpenseCents = remember(monthTransactions) {
        monthTransactions.filter { it.type == RecordType.EXPENSE }.sumOf { it.amountCents }
    }
    val monthIncomeCents = remember(monthTransactions) {
        monthTransactions.filter { it.type == RecordType.INCOME }.sumOf { it.amountCents }
    }

    val hazeState = remember { HazeState() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.surface)
    ) {
        Scaffold(
            bottomBar = {
                val currentPage by remember { derivedStateOf { pagerState.currentPage } }
                LiquidGlassFloatingNavBar(
                    items = navItems,
                    selectedIndex = currentPage,
                    hazeState = hazeState,
                    onSelect = { index ->
                        if (index != pagerState.currentPage) {
                            scope.launch {
                                pagerState.animateScrollToPage(
                                    page = index,
                                    animationSpec = spring(
                                        dampingRatio = 0.80f,
                                        stiffness = 350f
                                    )
                                )
                            }
                        }
                    }
                )
            },
            floatingActionButton = {
                val showFab by remember { derivedStateOf { pagerState.currentPage == 0 } }
                AnimatedVisibility(
                    visible = showFab,
                    enter = fadeIn(tween(180)) + scaleIn(
                        initialScale = 0.85f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        )
                    ),
                    exit = fadeOut(tween(140)) + scaleOut(targetScale = 0.85f)
                ) {
                    val isDarkFab = isSystemInDarkTheme()
                    val fabHaptic = LocalHapticFeedback.current
                    val fabTint = if (isDarkFab) {
                        MiuixTheme.colorScheme.primary.copy(alpha = 0.68f)
                    } else {
                        MiuixTheme.colorScheme.primary.copy(alpha = 0.78f)
                    }
                    val fabRim = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = if (isDarkFab) 0.45f else 0.80f),
                            MiuixTheme.colorScheme.primary.copy(alpha = 0.35f)
                        )
                    )
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .shadow(
                                elevation = 14.dp,
                                shape = RoundedCornerShape(999.dp),
                                ambientColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.30f),
                                spotColor = MiuixTheme.colorScheme.primary.copy(alpha = 0.38f)
                            )
                            .clip(RoundedCornerShape(999.dp))
                            .hazeEffect(
                                state = hazeState,
                                style = HazeStyle(
                                    backgroundColor = fabTint,
                                    tint = HazeTint(fabTint),
                                    blurRadius = 18.dp,
                                    noiseFactor = 0.02f
                                )
                            )
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.White.copy(alpha = 0.24f), Color.Transparent)
                                )
                            )
                            .border(width = 1.dp, brush = fabRim, shape = RoundedCornerShape(999.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                fabHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                editingItem = null
                                lastSheetItem = null
                                sheetSessionKey++
                                showAddSheet = true
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "记一笔",
                            tint = Color.White,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            }
        ) { outerPadding ->
            HorizontalPager(
                state = pagerState,
                beyondViewportPageCount = 3,
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(state = hazeState)
            ) { page ->
                when (page) {
                    0 -> BillsPage(
                        outerPadding = outerPadding,
                        monthExpenseCents = monthExpenseCents,
                        monthIncomeCents = monthIncomeCents,
                        monthTxCount = monthTransactions.size,
                        xposedActive = xposedStatus.active,
                        daily7Stats = daily7Stats,
                        transactions = transactions,
                        onEditItem = { item ->
                            editingItem = item
                            lastSheetItem = item
                            sheetSessionKey++
                            showAddSheet = false
                        },
                        onDeleteItem = { id ->
                            scope.launch { repository.deleteTransaction(id) }
                        }
                    )

                    1 -> StatsPage(
                        outerPadding = outerPadding,
                        repository = repository,
                        transactions = transactions,
                        daily7Stats = daily7Stats,
                        daily30Stats = daily30Stats
                    )

                    2 -> RulesAiPage(
                        outerPadding = outerPadding,
                        ruleEngine = ruleEngine,
                        aiConfig = aiConfig,
                        localSlmEnabled = localSlmEnabled,
                        localAiBackend = localAiBackend,
                        categories = categories,
                        rawEvents = rawEvents,
                        onToggleLocalSlm = { appPrefs.setLocalSlmEnabled(it) },
                        onChangeLocalAiBackend = { appPrefs.setLocalAiBackend(it) },
                        onSaveHabitPrompt = { habit ->
                            appPrefs.saveAiConfig(aiConfig.baseUrl, aiConfig.model, aiConfig.apiKey, habit)
                        }
                    )

                    else -> SettingsPage(
                        outerPadding = outerPadding,
                        xposedStatus = xposedStatus,
                        overlayOpaque = overlayOpaque,
                        autoRecordToastOnly = autoRecordToastOnly,
                        canOverlay = canOverlay,
                        categories = categories,
                        transactions = transactions,
                        customRules = customRules,
                        webDavConfig = webDavConfig,
                        webDavSyncInterval = webDavSyncInterval,
                        lastWebDavSyncAt = lastWebDavSyncAt,
                        repository = repository,
                        onToggleOpaque = { appPrefs.setOverlayOpaque(it) },
                        onToggleAutoRecordToastOnly = { appPrefs.setAutoRecordToastOnly(it) },
                        onOpenOverlaySettings = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        },
                        onOpenCategoryManager = { showCategoryManager = true },
                        onSaveWebDavConfig = { url, user, pass, encPass ->
                            appPrefs.saveWebDavConfig(url, user, pass, encPass)
                        },
                        onChangeSyncInterval = { appPrefs.setWebDavSyncInterval(it) },
                        onWebDavSynced = { appPrefs.setLastWebDavSyncAt(it) },
                        onReopenOnboarding = { forceShowOnboarding = true }
                    )
                }
            }
        }

        val sheetVisible = showAddSheet || editingItem != null
        AddRecordOverlay(
            visible = sheetVisible,
            sessionKey = sheetSessionKey,
            categories = categories,
            initialItem = lastSheetItem,
            onDismiss = {
                showAddSheet = false
                editingItem = null
            },
            onSave = { type, amountCents, categoryId, tags, note ->
                val targetEdit = editingItem
                scope.launch {
                    if (targetEdit == null) {
                        repository.addTransaction(
                            type = type,
                            amountCents = amountCents,
                            categoryId = categoryId,
                            tags = tags,
                            note = note
                        )
                    } else {
                        val newCatName = categories.firstOrNull { it.id == categoryId }?.name
                        repository.updateTransaction(
                            id = targetEdit.id,
                            type = type,
                            amountCents = amountCents,
                            categoryId = categoryId,
                            tags = tags,
                            note = note,
                            oldCategoryName = targetEdit.categoryName,
                            newCategoryName = newCatName
                        )
                    }
                    showAddSheet = false
                    editingItem = null
                }
            }
        )

        CategoryManagerOverlay(
            visible = showCategoryManager,
            categories = categories,
            onDismiss = { showCategoryManager = false },
            onAddCategory = { name, type, colorHex, iconKey ->
                scope.launch { repository.addCategory(name, type, colorHex, iconKey) }
            },
            onUpdateCategory = { id, name, colorHex, iconKey ->
                scope.launch { repository.updateCategory(id, name, colorHex, iconKey) }
            },
            onDeleteCategory = { id ->
                scope.launch { repository.deleteCategory(id) }
            }
        )

        OnboardingOverlay(
            visible = !onboardingCompleted || forceShowOnboarding,
            xposedStatus = xposedStatus,
            canOverlay = canOverlay,
            localAiBackend = localAiBackend,
            autoRecordToastOnly = autoRecordToastOnly,
            onOpenOverlaySettings = {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
                context.startActivity(intent)
            },
            onChangeLocalAiBackend = { appPrefs.setLocalAiBackend(it) },
            onToggleAutoRecordToastOnly = { appPrefs.setAutoRecordToastOnly(it) },
            onEnableLocalAi = { appPrefs.setLocalSlmEnabled(true) },
            onFinish = {
                appPrefs.setOnboardingCompleted(true)
                forceShowOnboarding = false
            }
        )
    }
}

/**
 * KernelSU / Miuix inspired Liquid Glass floating pill bottom navigation bar:
 * - Real-time GPU frosted backdrop blur (Haze RenderEffect) + specular top-lit glass rim
 * - Q-bouncy spring sliding glass droplet with velocity-coupled liquid squash & stretch
 * - Bouncy icon pop + crisp haptic feedback on tab switch
 */
@Composable
private fun LiquidGlassFloatingNavBar(
    items: List<NavigationItem>,
    selectedIndex: Int,
    hazeState: HazeState,
    onSelect: (Int) -> Unit
) {
    val isDark = isSystemInDarkTheme()
    val haptic = LocalHapticFeedback.current
    val safeIndex = selectedIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))

    // Q-bouncy spring position for the liquid glass droplet
    val animatedPos by animateFloatAsState(
        targetValue = safeIndex.toFloat(),
        animationSpec = spring(
            dampingRatio = 0.56f,
            stiffness = 360f
        ),
        label = "liquid_glass_pos"
    )
    val motion = abs(animatedPos - safeIndex.toFloat())
    val stretchX = 1f + (motion * 0.14f).coerceAtMost(0.16f)
    val squashY = 1f - (motion * 0.08f).coerceAtMost(0.08f)

    val glassBaseTint = if (isDark) {
        Color(0xFF1C202A).copy(alpha = 0.56f)
    } else {
        Color.White.copy(alpha = 0.58f)
    }
    val glassSheen = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.12f), Color.Transparent)
        } else {
            listOf(Color.White.copy(alpha = 0.36f), Color.White.copy(alpha = 0.04f))
        }
    )
    val glassRim = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.28f), Color.White.copy(alpha = 0.06f))
        } else {
            listOf(Color.White.copy(alpha = 0.85f), Color.Black.copy(alpha = 0.08f))
        }
    )
    val dropletFill = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(
                MiuixTheme.colorScheme.primary.copy(alpha = 0.30f),
                MiuixTheme.colorScheme.primary.copy(alpha = 0.16f)
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.82f),
                MiuixTheme.colorScheme.primary.copy(alpha = 0.14f)
            )
        }
    )
    val dropletRim = Brush.verticalGradient(
        colors = if (isDark) {
            listOf(Color.White.copy(alpha = 0.34f), MiuixTheme.colorScheme.primary.copy(alpha = 0.18f))
        } else {
            listOf(Color.White.copy(alpha = 0.95f), MiuixTheme.colorScheme.primary.copy(alpha = 0.22f))
        }
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .shadow(
                    elevation = 18.dp,
                    shape = RoundedCornerShape(999.dp),
                    ambientColor = Color.Black.copy(alpha = if (isDark) 0.35f else 0.12f),
                    spotColor = Color.Black.copy(alpha = if (isDark) 0.45f else 0.16f)
                )
                .clip(RoundedCornerShape(999.dp))
                .hazeEffect(
                    state = hazeState,
                    style = HazeStyle(
                        backgroundColor = glassBaseTint,
                        tint = HazeTint(glassBaseTint),
                        blurRadius = 22.dp,
                        noiseFactor = 0.02f
                    )
                )
                .background(glassSheen)
                .border(width = 1.dp, brush = glassRim, shape = RoundedCornerShape(999.dp))
                .padding(5.dp)
        ) {
            val itemWidth = maxWidth / items.size.coerceAtLeast(1)

            // Sliding Q-bouncy liquid glass droplet indicator
            Box(
                modifier = Modifier
                    .offset(x = itemWidth * animatedPos)
                    .width(itemWidth)
                    .fillMaxHeight()
                    .graphicsLayer {
                        scaleX = stretchX
                        scaleY = squashY
                    }
                    .clip(RoundedCornerShape(999.dp))
                    .background(dropletFill)
                    .border(width = 0.9.dp, brush = dropletRim, shape = RoundedCornerShape(999.dp))
            )

            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { index, item ->
                    val selected = index == safeIndex
                    val tint by animateColorAsState(
                        targetValue = if (selected) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurfaceVariantSummary
                        },
                        animationSpec = tween(180, easing = FastOutSlowInEasing),
                        label = "pillTint_$index"
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.12f else 0.96f,
                        animationSpec = spring(
                            dampingRatio = 0.45f,
                            stiffness = 420f
                        ),
                        label = "pillScale_$index"
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    if (!selected) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    onSelect(index)
                                }
                            ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = item.label,
                            tint = tint,
                            modifier = Modifier
                                .size(21.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                        )
                        Text(
                            text = item.label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = tint
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsPage(
    outerPadding: PaddingValues,
    repository: LedgerRepository,
    transactions: List<TransactionItem>,
    daily7Stats: List<DailyStat>,
    daily30Stats: List<DailyStat>
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = "统计",
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = outerPadding.calculateBottomPadding() + 92.dp,
                start = 12.dp,
                end = 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "stats") {
                StatsSection(
                    repository = repository,
                    transactions = transactions,
                    daily7Stats = daily7Stats,
                    daily30Stats = daily30Stats
                )
            }
        }
    }
}

@Composable
private fun RulesAiPage(
    outerPadding: PaddingValues,
    ruleEngine: LocalKotlinRuleEngine,
    aiConfig: AiConfig,
    localSlmEnabled: Boolean,
    localAiBackend: LocalAiBackend,
    categories: List<CategoryEntity>,
    rawEvents: List<RawEventItem>,
    onToggleLocalSlm: (Boolean) -> Unit,
    onChangeLocalAiBackend: (LocalAiBackend) -> Unit,
    onSaveHabitPrompt: (String) -> Unit
) {
    val scrollBehavior = MiuixScrollBehavior()
    Scaffold(
        topBar = {
            TopAppBar(
                title = "AI 识别",
                scrollBehavior = scrollBehavior
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection),
            contentPadding = PaddingValues(
                top = innerPadding.calculateTopPadding() + 8.dp,
                bottom = outerPadding.calculateBottomPadding() + 92.dp,
                start = 12.dp,
                end = 12.dp
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "rules_ai") {
                RulesAiSection(
                    ruleEngine = ruleEngine,
                    aiConfig = aiConfig,
                    localSlmEnabled = localSlmEnabled,
                    localAiBackend = localAiBackend,
                    categories = categories,
                    rawEvents = rawEvents,
                    onToggleLocalSlm = onToggleLocalSlm,
                    onChangeLocalAiBackend = onChangeLocalAiBackend,
                    onSaveHabitPrompt = onSaveHabitPrompt
                )
            }
        }
    }
}
