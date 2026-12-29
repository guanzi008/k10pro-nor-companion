package io.github.f0c.k10bleplus

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.f0c.k10bleplus.store.ThemeMode
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.ViewModelProvider
import io.github.f0c.k10bleplus.aprs.WorkbenchApp
import androidx.appcompat.app.AppCompatActivity
import io.github.f0c.k10bleplus.store.RadioViewModel
import io.github.f0c.k10bleplus.ui.MainScreen
import io.github.f0c.k10bleplus.ui.theme.K10BlePlusTheme
import org.osmdroid.config.Configuration

class MainActivity : AppCompatActivity() {
    private val app get() = application as WorkbenchApp
    private val viewModel by lazy { ViewModelProvider(app,ViewModelProvider.AndroidViewModelFactory.getInstance(application))[RadioViewModel::class.java] }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        viewModel.refreshPhoneLocation()
        viewModel.restoreBackground()
        viewModel.ble.attemptAutoReconnect()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app.visible=true
        enableEdgeToEdge()
        Configuration.getInstance().userAgentValue = packageName
        requestRequiredPermissions()

        setContent {
            val mode by viewModel.theme.collectAsState()
            val dark = when(mode){
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
            }
            LaunchedEffect(dark){
                val bar=if(dark) SystemBarStyle.dark(0xff0e1116.toInt())
                    else SystemBarStyle.light(0xfff2f5fa.toInt(),0xff12171f.toInt())
                enableEdgeToEdge(statusBarStyle=bar,navigationBarStyle=bar)
            }
            K10BlePlusTheme(dark) {
                MainScreen(vm = viewModel)
            }
        }
    }

    override fun onDestroy(){
        super.onDestroy()
        if(isFinishing){app.visible=false;app.releaseIfIdle()}
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        permissionLauncher.launch(perms.toTypedArray())
    }
}
