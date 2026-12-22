package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.navigation.NexusAppRoot
import com.example.ui.theme.NexusLocalTheme
import com.example.ui.viewmodel.MainViewModel
import com.example.ui.viewmodel.OperationsViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val mainViewModel: MainViewModel = viewModel()
            val opsViewModel: OperationsViewModel = viewModel()
            val settings by mainViewModel.settings.collectAsStateWithLifecycle()

            NexusLocalTheme(themeMode = settings.themeMode) {
                NexusAppRoot(
                    mainViewModel = mainViewModel,
                    opsViewModel = opsViewModel,
                )
            }
        }
    }
}
