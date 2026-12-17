package com.example.todoceria.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.todoceria.data.TodoViewModel
import com.example.todoceria.ui.theme.Palette
import kotlinx.coroutines.launch

@Composable
fun AppRoot(vm: TodoViewModel = viewModel()) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val syncError by vm.syncError.collectAsStateCompat()

    LaunchedEffect(syncError) {
        val message = syncError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(message)
        vm.clearSyncError()
    }

    fun go(route: String) {
        navController.navigate(route) { launchSingleTop = true }
    }

    Scaffold(
        containerColor = Color.White,
        snackbarHost = {
            SnackbarHost(snackbarHostState) { data ->
                Snackbar(
                    snackbarData = data,
                    containerColor = Palette.Green,
                    contentColor = Color.White
                )
            }
        },
        bottomBar = {
            if (currentRoute == ROUTE_HOME || currentRoute == ROUTE_PROFILE) {
                BottomBar(
                    selectedRoute = currentRoute,
                    onHome = { go(ROUTE_HOME) },
                    onAdd = { go(ROUTE_ADD) },
                    onProfile = { go(ROUTE_PROFILE) }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = ROUTE_LOGIN,
            modifier = Modifier.padding(innerPadding)
        ) {
            composable(ROUTE_LOGIN) {
                LoginScreen(vm) {
                    navController.navigate(ROUTE_HOME) {
                        popUpTo(ROUTE_LOGIN) { inclusive = true }
                    }
                }
            }
            composable(ROUTE_HOME) {
                HomeScreen(
                    vm = vm,
                    onProfileClick = { go(ROUTE_PROFILE) }
                )
            }
            composable(ROUTE_ADD) {
                AddTaskScreen(
                    vm = vm,
                    onBack = { navController.popBackStack() },
                    onSavedSuccess = { message ->
                        navController.popBackStack()
                        scope.launch {
                            snackbarHostState.showSnackbar(message)
                        }
                    }
                )
            }
            composable(ROUTE_PROFILE) {
                ProfileScreen(vm, onLogout = {
                    navController.navigate(ROUTE_LOGIN) {
                        popUpTo(navController.graph.id) { inclusive = true }
                    }
                })
            }
        }
    }
}
