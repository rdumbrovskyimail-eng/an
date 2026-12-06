package an

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.core.view.WindowInsetsControllerCompat
import an.session.Thera60SessionController
import an.ui.TherapeuticSessionScreen

class MainActivity : ComponentActivity() {

    private val sessionController: Thera60SessionController by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        sessionController.bindActivityDisplayLock(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = androidx.compose.ui.graphics.Color(0xFF080B10),
                    surface = androidx.compose.ui.graphics.Color(0xFF11161F),
                    primary = androidx.compose.ui.graphics.Color(0xFFE0B482),
                    onPrimary = androidx.compose.ui.graphics.Color(0xFF14181F)
                )
            ) {
                TherapeuticSessionScreen(controller = sessionController)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sessionController.bindActivityDisplayLock(this)
        sessionController.onActivityResume()
    }

    override fun onPause() {
        sessionController.onActivityPause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            sessionController.bindActivityDisplayLock(this)
        }
    }
}