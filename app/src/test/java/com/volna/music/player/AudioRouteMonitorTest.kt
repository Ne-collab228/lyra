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

    @Test fun `bluetooth added, media route switches only after 1s - output becomes bluetooth`() {
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val bt = device(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(speaker))
        var changes = 0
        val monitor = AudioRouteMonitor(context, onChanged = { changes++ })
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        monitor.start()

        shadow.addOutputDevice(bt, true) // устройство появилось, маршрут ещё на динамике
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)

        ShadowLooper.idleMainLooper(900, TimeUnit.MILLISECONDS)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(bt)) // Android переключил медиа на A2DP
        val before = changes
        ShadowLooper.idleMainLooper(1_000, TimeUnit.MILLISECONDS) // отложенные перепроверки 1,5 с / 3 с
        assertEquals(AudioOutputKind.BLUETOOTH, monitor.current().kind)
        assertTrue("onChanged должен сработать при смене маршрута", changes > before)
    }

    @Test fun `headphones already connected at start are detected, and removal updates while idle`() {
        val speaker = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        val wired = device(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(wired, speaker))
        var changes = 0
        shadow.addOutputDevice(wired, false)
        val monitor = AudioRouteMonitor(context, onChanged = { changes++ })
        monitor.start()
        assertEquals(AudioOutputKind.WIRED, monitor.current().kind)

        shadow.setAudioDevicesForAttributes(attrs, ImmutableList.of(speaker))
        shadow.removeOutputDevice(wired, true)
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertEquals(AudioOutputKind.SPEAKER, monitor.current().kind)
        assertTrue(changes > 0)
    }
}
