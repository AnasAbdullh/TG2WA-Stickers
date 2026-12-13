package com.tg2wa.stickers

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.ui.detail.PackDetailScreen
import com.tg2wa.stickers.ui.detail.PackDetailViewModel
import com.tg2wa.stickers.ui.home.AdvancedSettingsScreen
import com.tg2wa.stickers.ui.home.HomeScreen
import com.tg2wa.stickers.ui.home.HomeViewModel
import com.tg2wa.stickers.ui.preview.TelegramPackPreviewScreen
import com.tg2wa.stickers.ui.preview.TelegramPackPreviewViewModel
import com.tg2wa.stickers.ui.theme.TG2WATheme
import com.tg2wa.stickers.ui.vault.WhatsAppVaultScreen
import com.tg2wa.stickers.ui.vault.WhatsAppVaultViewModel
import com.tg2wa.stickers.util.IncomingShareAction
import com.tg2wa.stickers.util.ShareIntentParser

class MainActivity : ComponentActivity() {

    private val homeViewModel: HomeViewModel by viewModels()

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Best-effort notification permission for WorkManager foreground indicator */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        requestNotificationPermissionOnFirstLaunch()
        handleIncomingIntent(intent)

        setContent {
            val themeMode by homeViewModel.themeMode.collectAsStateWithLifecycle()
            TG2WATheme(themeMode = themeMode) {
                TG2WANavHost(
                    homeViewModel = homeViewModel,
                    onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = ShareIntentParser.parse(intent)
        clearConsumedIntent(intent)

        when (action) {
            IncomingShareAction.None -> return
            is IncomingShareAction.InvalidTelegramLink -> {
                homeViewModel.showFeedback(getString(R.string.invalid_pack_input))
            }
            is IncomingShareAction.TelegramPack -> {
                requestNotificationPermissionIfNeeded()
                homeViewModel.startImport(action.packName, fromExternalIntent = true)
            }
            is IncomingShareAction.LocalMedia -> {
                requestNotificationPermissionIfNeeded()
                homeViewModel.startLocalMediaImport(action.uris, fromExternalIntent = true)
            }
        }
    }

    private fun clearConsumedIntent(intent: Intent) {
        intent.action = null
        intent.data = null
        intent.clipData = null
        intent.removeExtra(Intent.EXTRA_TEXT)
        intent.removeExtra(Intent.EXTRA_STREAM)
    }

    private fun requestNotificationPermissionOnFirstLaunch() {
        val prefs = getSharedPreferences("tg2wa_updates", MODE_PRIVATE)
        if (prefs.getBoolean("notification_permission_prompted", false)) return
        prefs.edit().putBoolean("notification_permission_prompted", true).apply()
        requestNotificationPermissionIfNeeded()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
}

@Composable
private fun TG2WANavHost(
    homeViewModel: HomeViewModel,
    onRequestNotificationPermission: () -> Unit
) {
    val navController = rememberNavController()

    LaunchedEffect(homeViewModel, navController) {
        homeViewModel.navigateHomeEvents.collect {
            navController.popBackStack("home", inclusive = false)
        }
    }

    val slideSpec = tween<IntOffset>(durationMillis = 220, easing = FastOutSlowInEasing)
    val fadeSpec = tween<Float>(durationMillis = 150)

    NavHost(
        navController = navController,
        startDestination = "home",
        enterTransition = { slideInHorizontally(slideSpec) { it } + fadeIn(fadeSpec) },
        exitTransition = { slideOutHorizontally(slideSpec) { -it / 4 } },
        popEnterTransition = { slideInHorizontally(slideSpec) { -it / 4 } },
        popExitTransition = { slideOutHorizontally(slideSpec) { it } }
    ) {
        composable("home") {
            HomeScreen(
                viewModel = homeViewModel,
                onRequestNotificationPermission = onRequestNotificationPermission,
                onOpenPackDetail = { packId ->
                    val encoded = Uri.encode(packId)
                    navController.navigate("detail/$encoded")
                },
                onOpenWhatsAppVault = {
                    navController.navigate("whatsapp_vault")
                },
                onOpenTelegramPreview = { packName ->
                    val encoded = Uri.encode(packName)
                    navController.navigate("telegram_preview/$encoded")
                },
                onOpenAdvancedSettings = {
                    navController.navigate("advanced_settings")
                }
            )
        }

        composable("whatsapp_vault") {
            val vaultViewModel: WhatsAppVaultViewModel = viewModel()
            LaunchedEffect(Unit) {
                homeViewModel.recordScreenChange("WhatsAppVault")
            }
            WhatsAppVaultScreen(
                viewModel = vaultViewModel,
                onBack = { navController.popBackStack() },
                onOpenPackDetail = { packId ->
                    val encoded = Uri.encode(packId)
                    navController.navigate("detail/$encoded")
                }
            )
        }

        composable(
            route = "telegram_preview/{packName}",
            arguments = listOf(navArgument("packName") { type = NavType.StringType })
        ) { backStackEntry ->
            val rawName = backStackEntry.arguments?.getString("packName").orEmpty()
            val packName = Uri.decode(rawName)
            val previewViewModel: TelegramPackPreviewViewModel = viewModel()
            LaunchedEffect(packName) {
                homeViewModel.recordScreenChange("TelegramPackPreview")
            }
            TelegramPackPreviewScreen(
                packNameOrUrl = packName,
                viewModel = previewViewModel,
                onBack = { navController.popBackStack() },
                onImportFullPack = { resolvedPackName ->
                    onRequestNotificationPermission()
                    homeViewModel.startImport(resolvedPackName, fromExternalIntent = true)
                },
                onOpenPackDetail = { packId ->
                    val encoded = Uri.encode(packId)
                    navController.navigate("detail/$encoded")
                }
            )
        }

        composable("advanced_settings") {
            LaunchedEffect(Unit) {
                homeViewModel.recordScreenChange("AdvancedSettings")
            }
            AdvancedSettingsScreen(
                viewModel = homeViewModel,
                onBack = { navController.popBackStack() }
            )
        }

        composable(
            route = "detail/{packId}",
            arguments = listOf(navArgument("packId") { type = NavType.StringType })
        ) { backStackEntry ->
            val rawId = backStackEntry.arguments?.getString("packId").orEmpty()
            val packId = Uri.decode(rawId)
            val detailViewModel: PackDetailViewModel = viewModel()

            LaunchedEffect(packId) {
                homeViewModel.recordScreenChange("PackDetail")
                detailViewModel.selectPack(packId)
            }

            PackDetailScreen(
                initialPackIdentifier = packId,
                viewModel = detailViewModel,
                onBack = { navController.popBackStack() }
            )
        }
    }
}
