package com.cinemesh.app

import android.app.Application
import com.cinemesh.app.data.HubGroupRepository
import com.cinemesh.app.data.HubSharingController
import com.cinemesh.app.data.IdentityStore
import com.cinemesh.app.data.LiveLibraryRepository
import com.cinemesh.app.data.MediaFolders
import com.cinemesh.app.data.PeerStore
import com.cinemesh.app.data.PosterStore
import com.cinemesh.app.data.SharingHub
import com.cinemesh.core.domain.GroupRepository
import com.cinemesh.core.domain.SharingController
import com.cinemesh.core.library.CineMeshDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/**
 * The process-level container.
 *
 * Hand-written rather than Hilt: the graph is small, and a compiler plugin would cost more than it
 * saves. The seam that matters is [Container] — `:app` is the only module that knows both the ports
 * and their implementations (docs/01-module-map.md).
 *
 * Two of the three ports are now real. Group formation, the trust set, discovery and pairing run
 * against the identity key in app-private storage; the library is now the real one too — the folders
 * the user picked, scanned into the store and read back — so the demo catalogue is only used by
 * previews.
 */
class CineMeshApplication : Application() {

    lateinit var container: Container
        private set

    override fun onCreate() {
        super.onCreate()
        container = Container(
            context = this,
            identityDir = File(filesDir, "identity"),
            peerFile = File(filesDir, "peers.tsv"),
            defaultName = defaultDisplayName(),
        )
    }

    class Container(
        context: android.content.Context,
        identityDir: File,
        peerFile: File,
        defaultName: String,
    ) {

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        val identity: IdentityStore.Stored = IdentityStore(identityDir).load(defaultName)

        private val database = CineMeshDatabase(context)

        /**
         * Set once [hub] exists, because the two call each other: the library tells the hub to cut a
         * stream when the owner withdraws a title, and the hub tells the library to re-read its grid
         * when a peer's catalogue arrives. A property written in one `init` keeps that cycle honest.
         */
        private var hubRef: SharingHub? = null

        /**
         * Typed as its implementation, not as the port, because the screens need the one question a
         * port has no answer for: "which document uri opens this title on this phone".
         */
        val library: LiveLibraryRepository = LiveLibraryRepository(
            context = context,
            database = database,
            folderStore = MediaFolders(context),
            onSharingChanged = { mediaIds -> hubRef?.onSharingChanged(mediaIds) },
        )

        val hub: SharingHub = SharingHub(
            context = context,
            identity = identity,
            peerStore = PeerStore(peerFile),
            database = database,
            onLibraryChanged = { library.onPeersChanged() },
        )

        /**
         * Poster frames, extracted here and fetched from peers.
         *
         * Built after the hub because the two halves face each other: the store asks the hub for a
         * peer's frame, and the hub asks the store for its own. The `var` on the hub is what breaks
         * the cycle without pretending either one owns the other.
         */
        val posters = PosterStore(
            context = context,
            database = database,
            library = library,
            scope = scope,
            remote = { owner, mediaId -> hub.requestPoster(owner, mediaId) },
        )

        init {
            hubRef = hub
            hub.posterSource = { mediaId -> posters.bytesFor(mediaId) }
        }

        /** Who is watching what from this phone, live and over time. */
        val viewing = com.cinemesh.app.data.ViewingActivity(
            file = File(context.filesDir, "viewing.json"),
            scope = scope,
            titleOf = { mediaId -> database.ownedMediaById(mediaId)?.title },
            nameOf = { deviceId -> hub.nameOf(deviceId) },
        ).also { activity -> hub.viewingSink = { from, stats -> activity.onReport(from, stats) } }

        /** Watch-together rooms, riding the hub's control links. */
        val party = com.cinemesh.app.data.WatchParty(hub, identity.deviceId, scope)

        /** Opens a friend's film in another installed player. */
        val externalRelay = com.cinemesh.app.data.ExternalPlayerRelay()

        val identityStore = IdentityStore(identityDir)

        val prefs = com.cinemesh.app.data.AppPrefs(context).also {
            com.cinemesh.app.ui.PlayerSession.forceSoftware = it.softwareDecoding.value
        }

        val group: GroupRepository = HubGroupRepository(hub, scope)

        val sharing: SharingController = HubSharingController(hub, scope)
    }

    private fun defaultDisplayName(): String {
        val model = android.os.Build.MODEL?.takeIf { it.isNotBlank() } ?: "Android"
        // A friend's list should say "Pixel 8", not "CineMesh on Pixel 8": the app name is implied.
        val maker = android.os.Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }.orEmpty()
        return if (maker.isNotBlank() && !model.startsWith(maker, ignoreCase = true)) "$maker $model" else model
    }
}
