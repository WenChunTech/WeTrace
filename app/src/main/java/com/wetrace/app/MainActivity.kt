package com.wetrace.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.wetrace.app.ui.WeTraceApp
import com.wetrace.app.ui.theme.WeTraceTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            WeTraceTheme {
                WeTraceApp()
            }
        }
    }
}
