package fi.voima.thor.dual

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import fi.voima.thor.R
import fi.voima.thor.core.root.BinderTransport
import fi.voima.thor.core.root.RootClient
import fi.voima.thor.core.root.RootTransport
import fi.voima.thor.core.str
import fi.voima.thor.panel.host.HostTileId
import fi.voima.thor.panel.host.HostTilesContract
import java.net.InetAddress
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Android turns wireless debugging off again at once without Wi-Fi, and also on a network it has to ask about first. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WirelessDebuggingTileTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val networks = app.getSystemService(ConnectivityManager::class.java)

    @Before fun androidRefuses() {
        RootClient.shared.transport = RootTransport { command ->
            if (command.startsWith("settings put global adb_wifi_enabled")) Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 0)
            null
        }
        shadowOf(networks).clearAllNetworks()
        HostTilesContract.delegate = null
        HostPanelTiles.install(app)
    }

    @After fun reset() {
        HostTilesContract.delegate?.onPanelHidden()
        HostTilesContract.delegate = null
        RootClient.shared.transport = BinderTransport
    }

    private fun wifi() {
        val address = ReflectionHelpers.callConstructor(
            LinkAddress::class.java,
            ClassParameter.from(InetAddress::class.java, InetAddress.getByName("192.168.1.20")),
            ClassParameter.from(Int::class.javaPrimitiveType, 24),
        )
        val link = LinkProperties()
        ReflectionHelpers.callInstanceMethod<Any>(link, "addLinkAddress", ClassParameter.from(LinkAddress::class.java, address))
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        val network = org.robolectric.shadows.ShadowNetwork.newInstance(7)
        shadowOf(networks).addNetwork(network, null)
        shadowOf(networks).setNetworkCapabilities(network, capabilities)
        shadowOf(networks).setLinkProperties(network, link)
    }

    private fun answer(): String = runBlocking {
        val tiles = HostTilesContract.delegate!!
        val message = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { tiles.messages.first() } }
        tiles.press(HostTileId.WIRELESS_DEBUGGING)
        message.await()
    }

    @Test fun onANewNetworkItSaysToAllowIt() {
        wifi()
        assertEquals("Allow wireless debugging when Android asks", answer())
    }

    @Test fun withoutWifiItAsksForWifi() {
        assertEquals(str(R.string.wireless_debugging_needs_a_wi_fi_connection), answer())
    }
}
