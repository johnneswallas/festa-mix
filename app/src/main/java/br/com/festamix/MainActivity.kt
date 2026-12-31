package br.com.festamix

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible

class MainActivity : ComponentActivity() {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    @OptIn(ExperimentalLayoutApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        if (savedInstanceState == null && Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (savedInstanceState == null) (application as App).engine.updater.check(true)
        setContent { FestaApp((application as App).engine, WindowInsets.isImeVisible) }
    }

    override fun onStart() { super.onStart(); (application as App).engine.run { log.add("App na tela"); wake() } }

    /** Daqui em diante o Android pode encerrar o app sem avisar. */
    override fun onStop() { (application as App).engine.run { log.add("App fora da tela, " + if (playing) "tocando" else "sem tocar"); flush() }; super.onStop() }
}
