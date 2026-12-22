package com.volna.music.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.volna.music.domain.AudioOutputKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioRouteMonitorTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val shadow = shadowOf(audio)
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()

    private fun device(type: Int): AudioDeviceInfo = org.robolectric.shadows.AudioDeviceInfoBuilder.newBuilder().setType(type).build()

    @Test fun `bluetooth added while attributes still say speaker - connected device wins when router has no answer`() {
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(speaker))
        var changes = 0
        val monitor = AudioRouteMonitor(context, routerProbe = { Probe.None("test") }, onChanged = { changes++ })
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        monitor.start()

        shadow.addOutputDevice(bt, true)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.BLUETOOTH, monitor.current().kind)
        assertTrue("onChanged должен сработать при смене маршрута", changes > 0)
    }

    @Test fun `router says speaker while bluetooth connected and no track - speaker`() {
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(speaker))
        shadow.addOutputDevice(bt, false)
        val monitor = AudioRouteMonitor(context, routerProbe = { Probe.Devices(listOf(Dev(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, null))) }, onChanged = {})
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
    }

    private class FakeTrack(var routed: AudioDeviceInfo?) : RouteTrack {
        var released = false
        var listeners = 0
        var cb: (() -> Unit)? = null
        override fun isReleased() = released
        override fun routedDevice() = if (released) null else routed
        override fun listen(handler: android.os.Handler, onChange: () -> Unit): AutoCloseable {
            listeners++; cb = onChange
            return AutoCloseable { listeners--; cb = null }
        }
    }

    private fun monitorWith(tap: AudioTrackTap, onChanged: () -> Unit = {}) =
        AudioRouteMonitor(context, tap = tap, routerProbe = { Probe.None("test") }, onChanged = onChanged)

    @Test fun `routed bluetooth wins while attributes say speaker`() {
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        val tap = AudioTrackTap()
        val monitor = monitorWith(tap).also { it.start() }
        tap.capture(FakeTrack(device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)))
        ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.BLUETOOTH, monitor.current().kind)
    }

    @Test fun `routed speaker wins while bluetooth is connected`() {
        val bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(bt))
        shadow.addOutputDevice(bt, false)
        val tap = AudioTrackTap()
        val monitor = monitorWith(tap).also { it.start() }
        tap.capture(FakeTrack(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
    }

    @Test fun `empty attributes list with bluetooth connected - bluetooth`() {
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of())
        shadow.addOutputDevice(device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP), false)
        val out = monitorWith(AudioTrackTap()).current()
        assertEquals(AudioOutputKind.BLUETOOTH, out.kind)
        assertEquals("Bluetooth-наушники", out.name)
    }

    @Test fun `exception in attributes source with bluetooth present - bluetooth`() {
        val bt = Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds")
        val c = chooseRoute(Probe.None("no track"), Probe.Failed("SecurityException"), Probe.Devices(listOf(bt)), Probe.None("x"))
        assertEquals(AudioOutputKind.BLUETOOTH, c.dev?.let { kindOfType(it.type) })
        assertEquals("Buds", outputOf(c, listOf(bt), Probe.None("x"), setOf("nic-lx1")).name)
    }

    @Test fun `all sources failed is not presented as speaker`() {
        val c = chooseRoute(Probe.None("a"), Probe.Failed("e"), Probe.Failed("e"), Probe.Failed("e"))
        assertEquals(null, c.dev)
        assertEquals(AudioOutputKind.OTHER, outputOf(c, emptyList(), Probe.None("x"), emptySet()).kind)
    }

    @Test fun `product name equal to phone model is no name`() {
        val bt = Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "NIC-LX1")
        val c = chooseRoute(Probe.Devices(listOf(bt)), Probe.None("x"), Probe.None("x"), Probe.None("x"))
        assertEquals("Bluetooth-наушники", outputOf(c, emptyList(), Probe.None("x"), setOf("nic-lx1")).name)
    }

    @Test fun `empty bluetooth name does not borrow the name of another device`() {
        val active = Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "", id = 1)
        val other = Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Чужие уши", id = 2)
        val c = RouteChoice(active, "routed")
        assertEquals("Bluetooth-наушники", outputOf(c, listOf(active, other), Probe.Devices(listOf(Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Чужие уши"))), emptySet()).name)
        val same = Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds", id = 1)
        assertEquals("Buds", outputOf(c, listOf(same, other), Probe.None("x"), emptySet()).name)
    }

    @Test fun `released track falls back and listener is closed`() {
        val bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        val tap = AudioTrackTap()
        val monitor = monitorWith(tap).also { it.start() }
        val track = FakeTrack(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        tap.capture(track)
        ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
        assertEquals(1, track.listeners)
        shadow.addOutputDevice(bt, false)
        track.released = true
        monitor.onAudioTrackEvent()
        assertEquals(0, track.listeners)
        assertEquals(null, tap.track)
        assertEquals(AudioOutputKind.BLUETOOTH, monitor.current().kind) // фолбэк: трека нет, динамик в атрибутах, BT подключён
    }

    @Test fun `routing change event updates state and re-creation moves the listener`() {
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)))
        val tap = AudioTrackTap()
        var changes = 0
        val monitor = monitorWith(tap) { changes++ }.also { it.start() }
        val t1 = FakeTrack(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        tap.capture(t1)
        ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        val before = changes
        t1.routed = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        t1.cb!!.invoke()
        assertEquals(AudioOutputKind.BLUETOOTH, monitor.current().kind)
        assertTrue(changes > before)

        val t2 = FakeTrack(device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        tap.capture(t2)
        ShadowLooper.idleMainLooper(10, TimeUnit.MILLISECONDS)
        assertEquals(0, t1.listeners)
        assertEquals(1, t2.listeners)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        monitor.stop()
        assertEquals(0, t2.listeners)
    }

    @Test fun `headphones already connected at start are detected, and removal updates while idle`() {
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val wired = device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(wired, speaker))
        var changes = 0
        shadow.addOutputDevice(wired, false)
        val monitor = AudioRouteMonitor(context, routerProbe = { Probe.None("test") }, onChanged = { changes++ })
        monitor.start()
        assertEquals(AudioOutputKind.WIRED, monitor.current().kind)

        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(speaker))
        shadow.removeOutputDevice(wired, true)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        assertTrue(changes > 0)
    }

    @Test fun `log text contains no device names`() {
        val names = setOf("nic-lx1")
        val probes = listOf(
            Probe.Devices(listOf(Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Ivan's Buds"), Dev(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "NIC-LX1"))),
            Probe.Devices(listOf(Dev(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, null))),
        )
        val text = probes.joinToString { it.describe(names) }
        assertTrue(text, !text.contains("Ivan") && !text.contains("Buds") && !text.contains("NIC-LX1"))
        assertTrue(text, text.contains("имя есть") && text.contains("имя=модель телефона") && text.contains("имя пусто"))
    }
}
