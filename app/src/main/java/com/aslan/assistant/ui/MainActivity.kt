package com.aslan.assistant.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aslan.assistant.agent.AslanLiveController
import com.aslan.assistant.agent.ChatSessionController
import com.aslan.assistant.data.AppThemeMode
import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.ui.theme.AslanTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        com.aslan.assistant.service.ChargeAnnouncementService.update(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val themeMode by SettingsStore.themeMode.collectAsStateWithLifecycle()
            val darkTheme = when (themeMode) {
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
                AppThemeMode.LIGHT -> false
                AppThemeMode.DARK -> true
            }
            AslanTheme(darkTheme = darkTheme) {
                AslanRootScreen()
            }
        }
    }
}

private enum class RootDestination {
    HOME,
    TERMINAL,
    SETTINGS,
    LOGS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AslanRootScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val onboardingDone by SettingsStore.onboardingCompleted.collectAsStateWithLifecycle()
    val llmSettings by SettingsStore.llmSettings.collectAsStateWithLifecycle()
    val savedSessions by ChatSessionController.savedSessions.collectAsStateWithLifecycle()

    var showOnboarding by rememberSaveable(onboardingDone) { mutableStateOf(!onboardingDone) }
    var destination by rememberSaveable { mutableStateOf(RootDestination.HOME) }
    var settingsStartCategory by rememberSaveable { mutableStateOf(SettingsCategory.GENERAL) }
    var showProfileSheet by remember { mutableStateOf(false) }
    var toolsTrigger by remember { mutableIntStateOf(0) }

    val requestedPage by com.aslan.assistant.agent.AssistantPreferences.requestedPage.collectAsStateWithLifecycle()
    androidx.compose.runtime.LaunchedEffect(requestedPage, showOnboarding) {
        if (!showOnboarding) requestedPage?.let { page ->
            showProfileSheet = false
            settingsStartCategory = page
            destination = RootDestination.SETTINGS
            com.aslan.assistant.agent.AssistantPreferences.requestedPage.value = null
        }
    }
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    BackHandler(enabled = showOnboarding && onboardingDone) {
        showOnboarding = false
    }

    if (showOnboarding) {
        Scaffold(
            topBar = { TopAppBar(title = { Text("Aslan AI Asistan Kurulumu") }) }
        ) { innerPadding ->
            OnboardingScreen(
                onFinished = { showOnboarding = false },
                modifier = Modifier.padding(innerPadding)
            )
        }
        return
    }

    BackHandler(enabled = destination != RootDestination.HOME) {
        destination = RootDestination.HOME
    }
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }

    if (showProfileSheet) {
        ProfileControlSheet(
            onDismiss = { showProfileSheet = false },
            onOpenSettingsCategory = { cat ->
                settingsStartCategory = cat
                destination = RootDestination.SETTINGS
            },
            onOpenTerminal = { destination = RootDestination.TERMINAL },
            onOpenLogs = { destination = RootDestination.LOGS },
            onReopenOnboarding = { showOnboarding = true },
            onStartLive = { AslanLiveController.startLive(context, startExpanded = true) }
        )
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = destination == RootDestination.HOME,
        drawerContent = {
            ModalDrawerSheet(
                drawerContainerColor = MaterialTheme.colorScheme.background,
                modifier = Modifier.width(304.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp, vertical = 14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            "Aslan",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .padding(start = 8.dp)
                                .semantics { heading() }
                        )
                        IconButton(onClick = { scope.launch { drawerState.close() } }) {
                            Icon(Icons.Default.Close, contentDescription = "Menüyü kapat")
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 50.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable {
                                ChatSessionController.startNewSession()
                                destination = RootDestination.HOME
                                scope.launch { drawerState.close() }
                            }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = null)
                            Spacer(modifier = Modifier.width(12.dp))
                            Text("Yeni sohbet / görev", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        DrawerItemRow(
                            label = "Aslan Canlı (Kesintisiz Sesli Mod)",
                            icon = { LiveWaveVectorIcon(tint = MaterialTheme.colorScheme.primary, size = 20.dp) }
                        ) {
                            scope.launch { drawerState.close() }
                            AslanLiveController.startLive(context, startExpanded = true)
                        }
                        DrawerItemRow(
                            label = "Yerleşik Terminal ve Ajan",
                            icon = { AslanSparkEmblem(size = 20.dp) }
                        ) {
                            destination = RootDestination.TERMINAL
                            scope.launch { drawerState.close() }
                        }
                        DrawerItemRow(
                            label = "Kamera ve Hızlı Araçlar",
                            icon = { AslanSparkEmblem(size = 20.dp) }
                        ) {
                            destination = RootDestination.HOME
                            toolsTrigger++
                            scope.launch { drawerState.close() }
                        }
                        DrawerItemRow(
                            label = "Otomasyon ve Konum Kuralları",
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) }
                        ) {
                            settingsStartCategory = SettingsCategory.AUTOMATION
                            destination = RootDestination.SETTINGS
                            scope.launch { drawerState.close() }
                        }
                        DrawerItemRow(
                            label = "Güvenlik ve Yetkiler",
                            icon = { Icon(Icons.Default.Settings, contentDescription = null) }
                        ) {
                            settingsStartCategory = SettingsCategory.SECURITY
                            destination = RootDestination.SETTINGS
                            scope.launch { drawerState.close() }
                        }
                        DrawerItemRow(
                            label = "Günlükler",
                            icon = { Icon(Icons.Default.Info, contentDescription = null) }
                        ) {
                            destination = RootDestination.LOGS
                            scope.launch { drawerState.close() }
                        }

                        if (savedSessions.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                "Son Konuşmalar",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .semantics { heading() }
                            )
                            savedSessions.forEach { sess ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable {
                                            ChatSessionController.openSavedSession(sess.id)
                                            destination = RootDestination.HOME
                                            scope.launch { drawerState.close() }
                                        }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = sess.title,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(6.dp))

                    DrawerItemRow(
                        label = "Ayarlar",
                        icon = { Icon(Icons.Default.Settings, contentDescription = null) }
                    ) {
                        settingsStartCategory = SettingsCategory.GENERAL
                        destination = RootDestination.SETTINGS
                        scope.launch { drawerState.close() }
                    }
                }
            }
        }
    ) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                when (destination) {
                    RootDestination.HOME -> {
                        TopAppBar(
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = Color.Transparent,
                                scrolledContainerColor = MaterialTheme.colorScheme.background
                            ),
                            navigationIcon = {
                                IconButton(
                                    onClick = { scope.launch { drawerState.open() } },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Menu, contentDescription = "Yan menüyü aç")
                                }
                            },
                            title = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                ) {
                                    AslanSparkEmblem(size = 20.dp)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Aslan",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = { ChatSessionController.startNewSession() },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "Yeni sohbet başlat")
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .padding(end = 10.dp)
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer)
                                        .clickable { showProfileSheet = true }
                                        .semantics { contentDescription = "Aslan kontrol merkezi ve ayarlar" }
                                ) {
                                    Text(
                                        text = llmSettings.userDisplayName.firstOrNull()?.uppercase() ?: "A",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        )
                    }
                    RootDestination.TERMINAL -> {
                        TopAppBar(
                            title = { Text("Yerleşik Android Terminali") },
                            navigationIcon = {
                                IconButton(onClick = { destination = RootDestination.HOME }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Ana ekrana dön")
                                }
                            }
                        )
                    }
                    RootDestination.SETTINGS -> {
                        TopAppBar(
                            title = { Text("Ayarlar") },
                            navigationIcon = {
                                IconButton(onClick = { destination = RootDestination.HOME }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Ana ekrana dön")
                                }
                            }
                        )
                    }
                    RootDestination.LOGS -> {
                        TopAppBar(
                            title = { Text("Uygulama Günlükleri") },
                            navigationIcon = {
                                IconButton(onClick = { destination = RootDestination.HOME }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Ana ekrana dön")
                                }
                            }
                        )
                    }
                }
            }
        ) { innerPadding ->
            when (destination) {
                RootDestination.HOME -> StatusScreen(
                    showToolsTrigger = toolsTrigger,
                    onOpenTerminal = { destination = RootDestination.TERMINAL },
                    onOpenAiSettings = {
                        settingsStartCategory = SettingsCategory.AI
                        destination = RootDestination.SETTINGS
                    },
                    modifier = Modifier.padding(innerPadding)
                )
                RootDestination.TERMINAL -> TerminalScreen(modifier = Modifier.padding(innerPadding))
                RootDestination.SETTINGS -> SettingsScreen(
                    initialCategory = settingsStartCategory,
                    onOpenTerminal = { destination = RootDestination.TERMINAL },
                    onReopenOnboarding = { showOnboarding = true },
                    modifier = Modifier.padding(innerPadding)
                )
                RootDestination.LOGS -> LogScreen(modifier = Modifier.padding(innerPadding))
            }
        }
    }
}

@Composable
private fun DrawerItemRow(
    label: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        icon()
        Spacer(modifier = Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
