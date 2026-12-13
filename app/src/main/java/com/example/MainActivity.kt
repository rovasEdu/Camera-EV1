package com.example

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.model.ActiveSheet
import com.example.ui.CameraScreen
import com.example.ui.theme.PhotonLeitzTheme
import com.example.viewmodel.CameraViewModel

class MainActivity : ComponentActivity() {

    private val cameraViewModel: CameraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemStatusBar()

        setContent {
            PhotonLeitzTheme {
                CameraScreen(viewModel = cameraViewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hideSystemStatusBar()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemStatusBar()
        }
    }

    private fun hideSystemStatusBar() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        if (cameraViewModel.uiState.value.activeSheet != ActiveSheet.NONE) {
            return super.onGenericMotionEvent(event)
        }
        if (event != null && event.action == MotionEvent.ACTION_SCROLL) {
            // If direct binary /dev/input/event* ring daemon is active, consume Android's duplicate
            // scroll dispatch so the same rotation never double-steps (0.2 EV) or flips direction!
            if (cameraViewModel.isEvdevRingStreamActive()) {
                return true
            }
            val isRotary = event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)
            val delta = when {
                isRotary -> event.getAxisValue(MotionEvent.AXIS_SCROLL)
                event.getAxisValue(MotionEvent.AXIS_VSCROLL) != 0f -> event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                else -> event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            }
            if (delta != 0f) {
                val steps = if (delta > 0f) 1 else -1
                val srcName = if (isRotary) "ROTARY" else "SCROLL"
                cameraViewModel.onHardwareRotaryEvent(steps, srcName)
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (cameraViewModel.uiState.value.activeSheet != ActiveSheet.NONE) {
            return super.onKeyDown(keyCode, event)
        }
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                cameraViewModel.onVolumeKeyStep(1)
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                cameraViewModel.onVolumeKeyStep(-1)
                true
            }
            KeyEvent.KEYCODE_CAMERA, KeyEvent.KEYCODE_FOCUS -> {
                cameraViewModel.onShutterPressed()
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }
}
