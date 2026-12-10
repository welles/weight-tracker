package dev.welles.weighttracker.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.MonitorWeight
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Today
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.welles.weighttracker.AppContainer
import dev.welles.weighttracker.calendar.CalendarScreen
import dev.welles.weighttracker.calendar.CalendarViewModel
import dev.welles.weighttracker.day.DayScreen
import dev.welles.weighttracker.day.DayViewModel
import dev.welles.weighttracker.estimate.EstimateScreen
import dev.welles.weighttracker.estimate.EstimateViewModel
import dev.welles.weighttracker.settings.SettingsScreen
import dev.welles.weighttracker.settings.SettingsViewModel
import dev.welles.weighttracker.setup.SetupScreen
import dev.welles.weighttracker.weight.WeightScreen
import dev.welles.weighttracker.weight.WeightViewModel
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long a tapped meal reminder waits for the server to say whether the AI estimate is there. */
private val META_WAIT = 3.seconds

private object Routes {
    const val DAY = "day"
    const val CALENDAR = "calendar"
    const val WEIGHT = "weight"
    const val SETTINGS = "settings"
    const val ESTIMATE = "estimate/{date}"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.DAY, "Heute", Icons.Outlined.Today),
    Tab(Routes.CALENDAR, "Kalender", Icons.Outlined.CalendarMonth),
    Tab(Routes.WEIGHT, "Gewicht", Icons.Outlined.MonitorWeight),
    Tab(Routes.SETTINGS, "Einstellungen", Icons.Outlined.Settings),
)

/** The setup until a connection is there (or while setting up anew), then the tabs. */
@Composable
fun AppNavigation(container: AppContainer) {
    val loaded by container.loaded.collectAsStateWithLifecycle()
    val config by container.config.collectAsStateWithLifecycle()
    var resetup by rememberSaveable { mutableStateOf(false) }
    val current = config
    when {
        !loaded -> Box(Modifier.fillMaxSize())
        current == null -> SetupScreen(container, onDone = { resetup = false })
        // A meal reminder tapped during the setup is dropped: the entry is not to open after it, out of the blue.
        resetup -> SetupScreen(
            container,
            onDone = { container.addMeal.value = false; resetup = false },
            onCancel = { container.addMeal.value = false; resetup = false },
        )
        // A new connection starts the tabs afresh: nothing of the old server stays on screen.
        else -> key(current) {
            MainScreen(container, current.url, onResetup = {
                // A meal reminder tapped meanwhile is not to open the entry after the setup, out of the blue.
                container.addMeal.value = false
                resetup = true
            })
        }
    }
}

@Composable
private fun MainScreen(container: AppContainer, serverUrl: String, onResetup: () -> Unit) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // Shared by the activity: the calendar opens a day in the "Heute" tab. Per server, so a new setup starts afresh.
    val dayVm = viewModel(key = "day:$serverUrl") { DayViewModel(container, createSavedStateHandle()) }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showBar = route != Routes.ESTIMATE

    LaunchedEffect(Unit) { container.refreshMeta() }

    // A tapped notification opens today's day.
    val openToday by container.openToday.collectAsStateWithLifecycle()
    LaunchedEffect(openToday) {
        if (openToday) {
            container.openToday.value = false
            dayVm.show(LocalDate.now())
            nav.selectTab(Routes.DAY)
        }
    }

    // The meal reminder was tapped: enter a dish for today, the way the "Gericht eintragen" button does.
    // Not keyed on the flag it resets: that would cancel the wait for the server below. The flag is reset only once
    // the tap is dealt with, so that an activity recreated during the wait (rotation) deals with it again.
    LaunchedEffect(Unit) {
        container.addMeal.collect { addMeal ->
            if (!addMeal) return@collect
            val today = LocalDate.now()
            fun estimateOfToday() = nav.currentBackStackEntry?.takeIf { it.destination.route == Routes.ESTIMATE }
                ?.arguments?.getString("date") == today.toString()
            // An estimate of today under way is just that: it stays as it is.
            if (estimateOfToday()) {
                container.addMeal.value = false
                return@collect
            }
            dayVm.show(today)
            nav.selectTab(Routes.DAY)
            // The tab may come back with an estimate on it: one of today stays, one of another day gives way.
            if (estimateOfToday()) {
                container.addMeal.value = false
                return@collect
            }
            if (nav.currentDestination?.route == Routes.ESTIMATE) nav.popBackStack()
            // Right after a cold start the server may not have said yet whether the AI is there.
            val meta = container.meta.value ?: withTimeoutOrNull(META_WAIT) { container.meta.first { it != null } }
            container.addMeal.value = false
            // Moved on meanwhile (another tab or day), or a dish dialog is open (one opened by hand during the wait,
            // or one already open): that stays as it is, and nothing pops up later out of the blue.
            if (nav.currentDestination?.route != Routes.DAY || dayVm.date.value != today || dayVm.mealDialogOpen) return@collect
            if (meta?.ai == true) nav.navigate("estimate/$today") else dayVm.addMealToday()
        }
    }

    CompositionLocalProvider(LocalSnackbar provides snackbar) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbar) },
            bottomBar = {
                if (showBar) NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = {
                                // Tapping "Heute" again goes back to today.
                                if (tab.route == Routes.DAY && route == Routes.DAY) dayVm.show(LocalDate.now())
                                nav.selectTab(tab.route)
                            },
                            icon = { Icon(tab.icon, null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { padding ->
            NavHost(
                nav, startDestination = Routes.DAY,
                modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            ) {
                composable(Routes.DAY) {
                    DayScreen(dayVm, container.updater, onEstimate = { nav.navigate("estimate/$it") })
                }
                composable(Routes.CALENDAR) {
                    val vm = viewModel { CalendarViewModel(container.api) }
                    CalendarScreen(vm, onOpenDay = { date ->
                        dayVm.show(date)
                        nav.selectTab(Routes.DAY)
                    })
                }
                composable(Routes.WEIGHT) {
                    val vm = viewModel { WeightViewModel(container.api) }
                    WeightScreen(vm, onOpenSettings = { nav.selectTab(Routes.SETTINGS) })
                }
                composable(Routes.SETTINGS) {
                    val vm = viewModel { SettingsViewModel(container) }
                    SettingsScreen(vm, onResetup)
                }
                composable(Routes.ESTIMATE) { backStack ->
                    val date = backStack.arguments?.getString("date")?.let(LocalDate::parse) ?: LocalDate.now()
                    val vm = viewModel { EstimateViewModel(container.api, date, createSavedStateHandle()) }
                    EstimateScreen(
                        vm,
                        onClose = { nav.popBackStack() },
                        // The screen is gone with its own messages: the main snackbar confirms.
                        onSaved = { title ->
                            nav.popBackStack()
                            scope.launch { snackbar.showSnackbar("„$title“ eingetragen") }
                        },
                    )
                }
            }
        }
    }
}

/** Switches tabs like the bottom bar: one copy of each tab, its state kept. */
private fun NavHostController.selectTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
