package com.example.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.ui.screens.BackupSettingsScreen
import com.example.ui.screens.BinaryAnalyzerScreen
import com.example.ui.screens.ChatScreen
import com.example.ui.screens.CompanionScreen
import com.example.ui.screens.DocumentLabScreen
import com.example.ui.screens.MemoryScreen
import com.example.ui.screens.ModelsScreen
import com.example.ui.screens.PromptManagerScreen
import com.example.ui.screens.ResearchScreen
import com.example.ui.screens.ResourceMonitorScreen
import com.example.ui.screens.SkillsScreen
import com.example.ui.screens.WorkScreen
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.OperationsViewModel
import kotlinx.serialization.Serializable

@Serializable data object RouteChat
@Serializable data object RouteWork
@Serializable data object RouteResearch
@Serializable data object RouteMemory
@Serializable data object RouteModels
@Serializable data object RoutePrompts
@Serializable data object RouteSkills
@Serializable data object RouteCompanion
@Serializable data object RouteDocumentLab
@Serializable data object RouteBinaryAnalyzer
@Serializable data object RouteResourceMonitor
@Serializable data object RouteBackupSettings

private data class BottomNavTab(
    val route: Any,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

@Composable
fun NexusAppRoot(
    mainViewModel: MainViewModel,
    opsViewModel: OperationsViewModel,
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = backStackEntry?.destination

    val toast by mainViewModel.toastMessage.collectAsStateWithLifecycle()
    val opsBanner by opsViewModel.statusBanner.collectAsStateWithLifecycle()

    LaunchedEffect(toast) {
        if (toast.isNotBlank()) {
            snackbarHostState.showSnackbar(toast)
            mainViewModel.clearToast()
        }
    }
    LaunchedEffect(opsBanner) {
        if (opsBanner.isNotBlank()) {
            snackbarHostState.showSnackbar(opsBanner)
            opsViewModel.clearBanner()
        }
    }

    val tabs = remember {
        listOf(
            BottomNavTab(RouteChat, R.string.nav_chat, Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline, "nav_chat"),
            BottomNavTab(RouteWork, R.string.nav_work, Icons.Filled.Build, Icons.Outlined.Build, "nav_work"),
            BottomNavTab(RouteResearch, R.string.nav_research, Icons.Filled.Language, Icons.Outlined.Language, "nav_research"),
            BottomNavTab(RouteMemory, R.string.nav_memory, Icons.Filled.Psychology, Icons.Outlined.Psychology, "nav_memory"),
            BottomNavTab(RouteModels, R.string.nav_models, Icons.Filled.Memory, Icons.Outlined.Memory, "nav_models"),
        )
    }

    val showBottomBar = tabs.any { destination?.hasRoute(it.route::class) == true }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (showBottomBar) {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    tabs.forEach { tab ->
                        val selected = destination?.hasRoute(tab.route::class) == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = stringResource(tab.labelRes),
                                )
                            },
                            label = { Text(stringResource(tab.labelRes), maxLines = 1) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            ),
                            modifier = Modifier.testTag(tab.testTag),
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            NavHost(
                navController = navController,
                startDestination = RouteChat,
            ) {
                composable<RouteChat> {
                    ChatScreen(
                        viewModel = mainViewModel,
                        onOpenPrompts = { navController.navigate(RoutePrompts) },
                        onOpenModels = {
                            navController.navigate(RouteModels) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        onOpenSettings = { navController.navigate(RouteBackupSettings) },
                    )
                }
                composable<RouteWork> {
                    WorkScreen(
                        opsViewModel = opsViewModel,
                        onOpenDocumentLab = { navController.navigate(RouteDocumentLab) },
                        onOpenBinaryAnalyzer = { navController.navigate(RouteBinaryAnalyzer) },
                        onOpenCompanion = { navController.navigate(RouteCompanion) },
                        onOpenPrompts = { navController.navigate(RoutePrompts) },
                        onOpenSkills = { navController.navigate(RouteSkills) },
                        onOpenResourceMonitor = { navController.navigate(RouteResourceMonitor) },
                        onOpenBackupSettings = { navController.navigate(RouteBackupSettings) },
                    )
                }
                composable<RouteResearch> { ResearchScreen(opsViewModel = opsViewModel) }
                composable<RouteMemory> { MemoryScreen(viewModel = mainViewModel) }
                composable<RouteModels> { ModelsScreen(opsViewModel = opsViewModel, mainViewModel = mainViewModel) }
                composable<RoutePrompts> {
                    PromptManagerScreen(
                        opsViewModel = opsViewModel,
                        mainViewModel = mainViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteSkills> {
                    SkillsScreen(
                        opsViewModel = opsViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteCompanion> {
                    CompanionScreen(
                        mainViewModel = mainViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteDocumentLab> {
                    DocumentLabScreen(
                        opsViewModel = opsViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteBinaryAnalyzer> {
                    BinaryAnalyzerScreen(
                        opsViewModel = opsViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteResourceMonitor> {
                    ResourceMonitorScreen(
                        opsViewModel = opsViewModel,
                        mainViewModel = mainViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable<RouteBackupSettings> {
                    BackupSettingsScreen(
                        mainViewModel = mainViewModel,
                        opsViewModel = opsViewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }
}
