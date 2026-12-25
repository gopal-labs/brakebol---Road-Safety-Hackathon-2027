package com.brakebol.app.ui.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.TwoWheeler
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Assessment
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.brakebol.app.data.prefs.AppSettings
import com.brakebol.app.ui.afterride.AfterRideScreen
import com.brakebol.app.ui.map.MapScreen
import com.brakebol.app.ui.onboarding.OnboardingScreen
import com.brakebol.app.ui.profile.AboutScreen
import com.brakebol.app.ui.profile.ProfileScreen
import com.brakebol.app.ui.report.ManualReportScreen
import com.brakebol.app.ui.reportcard.ReportScreen
import com.brakebol.app.ui.ride.RideScreen
import com.brakebol.app.ui.riding.RidingScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

object Routes {
    const val ONBOARDING = "onboarding"
    const val MAIN = "main"
    const val RIDING = "riding"
    const val AFTER_RIDE = "after_ride/{rideId}"
    const val REPORT_SPOT = "report_spot"
    const val ABOUT = "about"
    fun afterRide(id: String) = "after_ride/$id"
}

enum class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    RIDE("tab_ride", "Ride", Icons.Outlined.TwoWheeler, Icons.Rounded.TwoWheeler),
    MAP("tab_map", "Map", Icons.Outlined.Map, Icons.Rounded.Map),
    REPORT("tab_report", "Report", Icons.Outlined.Assessment, Icons.Rounded.Assessment),
    PROFILE("tab_profile", "Profile", Icons.Outlined.AccountCircle, Icons.Rounded.AccountCircle),
}

@Composable
fun BrakeBolRoot(settingsFlow: StateFlow<AppSettings?>, openRiding: MutableStateFlow<Boolean>) {
    val settings by settingsFlow.collectAsStateWithLifecycle()
    val s = settings ?: return // splash screen is still showing
    val nav = rememberNavController()
    val wantRiding by openRiding.collectAsStateWithLifecycle()
    LaunchedEffect(wantRiding) {
        if (wantRiding && s.onboardingDone) { nav.navigate(Routes.RIDING) { launchSingleTop = true }; openRiding.value = false }
    }
    NavHost(nav, startDestination = if (s.onboardingDone) Routes.MAIN else Routes.ONBOARDING) {
        composable(Routes.ONBOARDING) {
            OnboardingScreen(onDone = { nav.navigate(Routes.MAIN) { popUpTo(Routes.ONBOARDING) { inclusive = true } } })
        }
        composable(Routes.MAIN) {
            MainTabs(
                onOpenRiding = { nav.navigate(Routes.RIDING) { launchSingleTop = true } },
                onOpenAfterRide = { nav.navigate(Routes.afterRide(it)) { launchSingleTop = true } },
                onAbout = { nav.navigate(Routes.ABOUT) },
            )
        }
        composable(Routes.RIDING) {
            RidingScreen(
                onFinished = { id -> nav.navigate(Routes.afterRide(id)) { popUpTo(Routes.MAIN) } },
                onClose = { nav.popBackStack() },
                onReport = { nav.navigate(Routes.REPORT_SPOT) },
            )
        }
        composable(Routes.AFTER_RIDE, arguments = listOf(navArgument("rideId") { type = NavType.StringType })) {
            AfterRideScreen(onDone = { if (!nav.popBackStack(Routes.MAIN, false)) nav.navigate(Routes.MAIN) })
        }
        composable(Routes.REPORT_SPOT) { ManualReportScreen(onDone = { nav.popBackStack() }) }
        composable(Routes.ABOUT) { AboutScreen(onBack = { nav.popBackStack() }) }
    }
}

@Composable
fun MainTabs(onOpenRiding: () -> Unit, onOpenAfterRide: (String) -> Unit, onAbout: () -> Unit) {
    val tabs = rememberNavController()
    val entry by tabs.currentBackStackEntryAsState()
    val current = entry?.destination?.route
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    val selected = current == t.route
                    NavigationBarItem(
                        selected = selected,
                        onClick = {
                            tabs.navigate(t.route) {
                                popUpTo(tabs.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true; restoreState = true
                            }
                        },
                        icon = { Icon(if (selected) t.selectedIcon else t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { pad ->
        NavHost(tabs, startDestination = Tab.RIDE.route, modifier = Modifier.padding(pad).consumeWindowInsets(pad)) {
            composable(Tab.RIDE.route) { RideScreen(onOpenRiding = onOpenRiding, onOpenAfterRide = onOpenAfterRide) }
            composable(Tab.MAP.route) { MapScreen() }
            composable(Tab.REPORT.route) { ReportScreen() }
            composable(Tab.PROFILE.route) { ProfileScreen(onAbout = onAbout) }
        }
    }
}
