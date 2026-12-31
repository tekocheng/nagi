package com.dev.nagi

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.dev.nagi.ui.NagiScreen
import com.dev.nagi.ui.NagiViewModel
import com.dev.nagi.ui.theme.NagiTheme

class MainActivity : ComponentActivity() {
    private val viewModel: NagiViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by viewModel.state.collectAsState()
            val darkTheme = state.darkTheme ?: isSystemInDarkTheme()
            NagiTheme(darkTheme = darkTheme) {
                NagiScreen(state = state, vm = viewModel)
            }
        }
    }
}
