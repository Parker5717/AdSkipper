package com.adskipper

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.adskipper.data.AdSkipperSettings
import com.adskipper.data.SettingsRepository
import com.adskipper.service.AdSkipperAccessibilityService
import com.adskipper.ui.MainScreen
import com.adskipper.ui.settings.SettingsScreen
import com.adskipper.ui.theme.AdSkipperTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val repository: SettingsRepository by lazy {
        SettingsRepository(applicationContext)
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermission()

        setContent {
            AdSkipperTheme {
                val settings by repository.settingsFlow.collectAsStateWithLifecycle(
                    initialValue = AdSkipperSettings(),
                )
                var showSettings by rememberSaveable { mutableStateOf(false) }

                BackHandler(enabled = showSettings) {
                    showSettings = false
                }

                if (showSettings) {
                    SettingsScreen(
                        settings = settings,
                        onBack = { showSettings = false },
                        onDetectionEnabledChange = { enabled ->
                            lifecycleScope.launch { repository.setDetectionEnabled(enabled) }
                        },
                        onIgnoreHashtagsChange = { enabled ->
                            lifecycleScope.launch { repository.setIgnoreHashtags(enabled) }
                        },
                        onBannerCaptureButtonChange = { enabled ->
                            lifecycleScope.launch {
                                repository.setBannerCaptureButtonEnabled(enabled)
                            }
                        },
                        onRequiredFramesChange = { frames ->
                            lifecycleScope.launch {
                                repository.setRequiredConsecutiveFrames(frames)
                            }
                        },
                        onSeekStepChange = { step ->
                            lifecycleScope.launch { repository.setSeekStep(step) }
                        },
                        onAddKeyword = { keyword ->
                            lifecycleScope.launch { repository.addKeyword(keyword) }
                        },
                        onRemoveKeyword = { keyword ->
                            lifecycleScope.launch { repository.removeKeyword(keyword) }
                        },
                        onResetKeywords = {
                            lifecycleScope.launch { repository.resetKeywords() }
                        },
                        onAddExcludedKeyword = { keyword ->
                            lifecycleScope.launch { repository.addExcludedKeyword(keyword) }
                        },
                        onRemoveExcludedKeyword = { keyword ->
                            lifecycleScope.launch { repository.removeExcludedKeyword(keyword) }
                        },
                        onResetExcludedKeywords = {
                            lifecycleScope.launch { repository.resetExcludedKeywords() }
                        },
                        onResetStats = {
                            lifecycleScope.launch { repository.resetStats() }
                        },
                    )
                } else {
                    MainScreen(
                        autoStartEnabled = settings.autoStartEnabled,
                        calibration = settings.verticalCalibration,
                        onAutoStartChange = { enabled ->
                            lifecycleScope.launch { repository.setAutoStart(enabled) }
                        },
                        onCalibrate = ::startCalibration,
                        onOpenSettings = { showSettings = true },
                        onOpenAccessibilitySettings = ::openAccessibilitySettings,
                        onRequestBatteryOptimization = ::requestIgnoreBatteryOptimization,
                    )
                }
            }
        }
    }

    /**
     * Android 13+ не показывает уведомления без разрешения. Уведомление нужно
     * для кнопки отключения разметки, поэтому просим его сразу при запуске.
     */
    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun startCalibration() {
        val service = AdSkipperAccessibilityService.instance
        if (service == null) {
            Toast.makeText(
                this,
                R.string.calibration_service_disabled,
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        val launchIntent = AdSkipperAccessibilityService.TIKTOK_PACKAGES
            .asSequence()
            .mapNotNull { packageManager.getLaunchIntentForPackage(it) }
            .firstOrNull()

        if (launchIntent == null) {
            Toast.makeText(
                this,
                R.string.calibration_tiktok_not_found,
                Toast.LENGTH_LONG,
            ).show()
            return
        }

        service.expectTikTokForCalibration()
        try {
            startActivity(launchIntent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                this,
                R.string.calibration_tiktok_open_failed,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(
                    this,
                    R.string.accessibility_settings_unavailable,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun requestIgnoreBatteryOptimization() {
        val powerManager = getSystemService(PowerManager::class.java)
        if (powerManager?.isIgnoringBatteryOptimizations(packageName) == true) {
            Toast.makeText(
                this,
                R.string.battery_optimization_already_disabled,
                Toast.LENGTH_SHORT,
            ).show()
            return
        }

        val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))

        try {
            startActivity(request)
        } catch (_: ActivityNotFoundException) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(
                    this,
                    R.string.battery_optimization_unavailable,
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}
