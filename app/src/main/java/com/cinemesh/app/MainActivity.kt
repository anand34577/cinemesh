package com.cinemesh.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.cinemesh.app.ui.CineMeshApp
import com.cinemesh.core.designsystem.theme.CineMeshTheme
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** A `cinemesh://join` invite the phone's camera opened this app with, waiting to be used. */
    private val incomingLink = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        linkOf(intent)?.let { incomingLink.value = it }
    }

    private fun linkOf(intent: android.content.Intent?): String? =
        intent?.data?.takeIf { it.scheme == com.cinemesh.core.domain.InviteLink.SCHEME }?.toString()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        // A cinema app is dark: light system bars over a black page would be a white stripe.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val container = (application as CineMeshApplication).container
        if (savedInstanceState == null) incomingLink.value = linkOf(intent)

        // While this phone is in a group, a foreground service keeps it reachable with the screen
        // off; it is started from here, with an activity on screen, which every Android allows.
        lifecycleScope.launch {
            container.hub.state
                .combine(container.party.state) { hub, party -> hub to party }
                .combine(container.viewing.live) { (hub, party), live -> sharingLine(hub, party, live) }
                .distinctUntilChanged()
                .collect { line ->
                    if (line == null) SharingService.stop(this@MainActivity) else SharingService.update(this@MainActivity, line)
                }
        }

        setContent {
            CineMeshTheme(darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize(), color = CineMeshTheme.colors.background) {
                    val link by incomingLink.collectAsState()
                    CineMeshApp(container, incomingLink = link, onLinkConsumed = { incomingLink.value = null })
                }
            }
        }
    }

    private fun sharingLine(
        hub: com.cinemesh.app.data.SharingHub.HubState,
        party: com.cinemesh.app.data.WatchParty.PartyState,
        live: List<com.cinemesh.app.data.ViewingActivity.Viewing>,
    ): String? {
        if (!hub.hosting && !hub.joined) return null
        val online = hub.peers.count { it.online && it.deviceId != hub.selfDeviceId }
        val friends = when (online) {
            0 -> "Waiting for friends"
            1 -> "Connected to 1 friend"
            else -> "Connected to $online friends"
        }
        val room = party.room?.let { " · Watching ${it.title} together" } ?: ""
        val watching = when (live.size) {
            0 -> ""
            1 -> " · ${live[0].viewerName} is watching ${live[0].title}"
            else -> " · ${live.size} friends watching from you"
        }
        return friends + room + watching
    }
}
