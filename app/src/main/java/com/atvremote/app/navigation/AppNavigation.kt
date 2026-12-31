package com.atvremote.app.navigation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.atvremote.app.ui.airplay.AirPlayScreen
import com.atvremote.app.ui.findremote.FindRemoteScreen
import com.atvremote.app.ui.remote.RemoteScreen
import com.atvremote.app.viewmodel.AirPlayViewModel
import com.atvremote.app.viewmodel.FindRemoteViewModel
import com.atvremote.app.viewmodel.RemoteViewModel

/**
 * Top-level navigation routes for the app.
 */
object AppRoutes {
    const val REMOTE = "remote"
    const val FIND_REMOTE = "find_remote"
    const val AIRPLAY = "airplay"
}

/**
 * Main navigation graph hosting the Apple TV remote, AirPlay casting, and Find Remote radar screens.
 */
@Composable
fun AppNavigation(
    remoteViewModel: RemoteViewModel,
    findRemoteViewModel: FindRemoteViewModel,
    airPlayViewModel: AirPlayViewModel,
    onRouteChanged: (String) -> Unit,
    modifier: Modifier = Modifier,
    openAirPlayRequestCount: Int = 0,
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AppRoutes.REMOTE
    val remoteUiState by remoteViewModel.uiState.collectAsStateWithLifecycle()
    val airPlayUiState by airPlayViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(currentRoute) {
        onRouteChanged(currentRoute)
    }

    LaunchedEffect(openAirPlayRequestCount) {
        if (openAirPlayRequestCount > 0) {
            navController.navigate(AppRoutes.AIRPLAY) {
                launchSingleTop = true
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = AppRoutes.REMOTE,
        modifier = modifier,
    ) {
        composable(
            route = AppRoutes.REMOTE,
            enterTransition = {
                fadeIn(animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
            },
            exitTransition = {
                fadeOut(animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing))
            },
        ) {
            RemoteScreen(
                viewModel = remoteViewModel,
                onOpenFindRemote = {
                    navController.navigate(AppRoutes.FIND_REMOTE) {
                        launchSingleTop = true
                    }
                },
                onOpenAirPlay = {
                    navController.navigate(AppRoutes.AIRPLAY) {
                        launchSingleTop = true
                    }
                },
                isAirPlayCasting = airPlayUiState.isActivelyCasting,
            )
        }

        composable(
            route = AppRoutes.FIND_REMOTE,
            enterTransition = {
                slideInVertically(
                    animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                    initialOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeIn(animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
            },
            exitTransition = {
                slideOutVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
            },
            popEnterTransition = {
                slideInVertically(
                    animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                    initialOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeIn(animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
            },
            popExitTransition = {
                slideOutVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
            },
        ) {
            FindRemoteScreen(
                viewModel = findRemoteViewModel,
                activeDevice = remoteUiState.activeDevice,
                onClose = { navController.popBackStack() },
            )
        }

        composable(
            route = AppRoutes.AIRPLAY,
            enterTransition = {
                slideInVertically(
                    animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                    initialOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeIn(animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
            },
            exitTransition = {
                slideOutVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
            },
            popEnterTransition = {
                slideInVertically(
                    animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
                    initialOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeIn(animationSpec = tween(durationMillis = 260, easing = FastOutSlowInEasing))
            },
            popExitTransition = {
                slideOutVertically(
                    animationSpec = tween(durationMillis = 300, easing = FastOutSlowInEasing),
                    targetOffsetY = { fullHeight -> fullHeight / 2 },
                ) + fadeOut(animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing))
            },
        ) {
            AirPlayScreen(
                viewModel = airPlayViewModel,
                activePairedDevice = remoteUiState.activeDevice,
                isRemoteDemoMode = remoteUiState.isDemoMode,
                onClose = { navController.popBackStack() },
            )
        }
    }
}
