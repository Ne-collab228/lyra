package com.volna.music.data.download

import com.volna.music.domain.StreamInfo
import com.volna.music.player.source.RangeTestServer
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class TrackDownloaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private val data = RangeTestServer.bytes(1000)
    private val server = RangeTestServer(data)
    private val client = OkHttpClient()

    @After fun tearDown() = server.close()

    private fun info(path: String = "/a", itag: Int = 251, length: Long? = data.size.toLong(), chunk: Long = 300) = StreamInfo(
        videoId = "vid", url = server.url(path), itag = itag, mimeType = "audio/webm; codecs=\"opus\"", bitrate = 128_000,
        contentLength = length, durationMs = 1000, expiresAtMs = Long.MAX_VALUE, client = "test",
        requestHeaders = mapOf("User-Agent" to "test"), chunkSize = chunk,
    )

    private class Delays { val list = ArrayList<Long>(); val sleeper: suspend (Long) -> Unit = { list += it } }

    @Test fun `downloads in chunks, renames part file and reports progress`() = runTest {
        val part = tmp.newFile("vid.part").also { it.delete() }
        val target = tmp.root.resolve("vid.webm")
        val progress = ArrayList<Long>()
        val r = TrackDownloader(client).download(
            resolve = { info() }, partFile = part, partialItag = null, finalFile = { target },
            onProgress = { b, _ -> progress += b },
        )
        assertEquals(target, r.file)
        assertArrayEquals(data, target.readBytes())
        assertFalse(part.exists())
        assertEquals(listOf("bytes=0-299", "bytes=300-599", "bytes=600-899", "bytes=900-999"), server.rangeHeaders)
        assertEquals(data.size.toLong(), progress.last())
        assertEquals(progress.sorted(), progress)
    }

    @Test fun `resumes from existing part file with the same itag`() = runTest {
        val part = tmp.root.resolve("vid.part").also { it.writeBytes(data.copyOfRange(0, 450)) }
        val target = tmp.root.resolve("vid.webm")
        TrackDownloader(client).download({ info() }, part, partialItag = 251, finalFile = { target })
        assertArrayEquals(data, target.readBytes())
        assertEquals("bytes=450-749", server.rangeHeaders.first())
    }

    @Test fun `part file from another itag is discarded`() = runTest {
        val part = tmp.root.resolve("vid.part").also { it.writeBytes(ByteArray(450) { 9 }) }
        val target = tmp.root.resolve("vid.webm")
        TrackDownloader(client).download({ info(itag = 251) }, part, partialItag = 140, finalFile = { target })
        assertArrayEquals(data, target.readBytes())
        assertEquals("bytes=0-299", server.rangeHeaders.first())
    }

    @Test fun `403 re-resolves with force and finishes`() = runTest {
        server.forbidden["/old"] = 100
        val forces = ArrayList<Boolean>()
        val target = tmp.root.resolve("vid.webm")
        // Без refresher-а внутри читателя нельзя: reader сам вызовет resolve(true) на 403.
        val r = TrackDownloader(client).download(
            resolve = { force -> forces += force; if (force) info("/new") else info("/old") },
            partFile = tmp.root.resolve("vid.part"), partialItag = null, finalFile = { target },
        )
        assertArrayEquals(data, target.readBytes())
        assertTrue(forces.contains(true))
        assertEquals(251, r.info.itag)
    }

    @Test fun `server errors are retried with exponential backoff and then reported`() = runTest {
        server.alwaysCode["/a"] = 503
        val d = Delays()
        val ex = assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                TrackDownloader(client, maxAttempts = 4, backoffBaseMs = 1000, sleeper = d.sleeper)
                    .download({ info() }, tmp.root.resolve("vid.part"), null, { tmp.root.resolve("vid.webm") })
            }
        }
        assertTrue(ex.message!!.contains("503"))
        assertEquals(listOf(1000L, 2000L, 4000L), d.list)
        assertEquals(4, server.requests.size)
    }

    @Test fun `transient error then success resumes and completes`() = runTest {
        var calls = 0
        val d = Delays()
        // Первый resolve указывает на «сломанный» путь (500), второй — на рабочий.
        server.alwaysCode["/bad"] = 500
        val target = tmp.root.resolve("vid.webm")
        TrackDownloader(client, sleeper = d.sleeper).download(
            resolve = { if (calls++ == 0) info("/bad") else info("/a") },
            partFile = tmp.root.resolve("vid.part"), partialItag = null, finalFile = { target },
        )
        assertArrayEquals(data, target.readBytes())
        assertEquals(1, d.list.size)
    }

    @Test fun `404 is permanent and not retried`() = runTest {
        server.alwaysCode["/a"] = 404
        val d = Delays()
        assertThrows(PermanentDownloadException::class.java) {
            kotlinx.coroutines.runBlocking {
                TrackDownloader(client, sleeper = d.sleeper).download({ info() }, tmp.root.resolve("vid.part"), null, { tmp.root.resolve("x") })
            }
        }
        assertTrue(d.list.isEmpty())
    }

    @Test fun `size mismatch with contentLength is an error and drops the partial file`() = runTest {
        val part = tmp.root.resolve("vid.part")
        val d = Delays()
        // contentLength в StreamInfo больше реального файла: сервер вернёт 416 на хвост → докачка невозможна.
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                TrackDownloader(client, maxAttempts = 1, sleeper = d.sleeper).download({ info(length = 5000) }, part, null, { tmp.root.resolve("x") })
            }
        }
        assertFalse(tmp.root.resolve("x").exists())
    }

    @Test fun `storage limit aborts without retry`() = runTest {
        assertThrows(StorageLimitException::class.java) {
            kotlinx.coroutines.runBlocking {
                TrackDownloader(client).download({ info() }, tmp.root.resolve("vid.part"), null, { tmp.root.resolve("x") }, maxBytes = 500)
            }
        }
        assertTrue(server.requests.isEmpty())
    }

    @Test fun `file extension by mime type`() {
        assertEquals("webm", TrackDownloader.extensionFor("audio/webm; codecs=\"opus\""))
        assertEquals("m4a", TrackDownloader.extensionFor("audio/mp4; codecs=\"mp4a.40.2\""))
    }

    @Test fun `unknown length without confirmed total is not marked done`() = runTest {
        server.hideTotal = true
        val part = tmp.root.resolve("vid.part")
        val target = tmp.root.resolve("vid.webm")
        assertThrows(IOException::class.java) {
            kotlinx.coroutines.runBlocking {
                TrackDownloader(client, maxAttempts = 1).download({ info(length = null) }, part, null, { target })
            }
        }
        assertFalse(target.exists())
    }

    @Test fun `cancellation stops download and does not produce final file`() = runTest {
        val big = RangeTestServer.bytes(600_000)
        RangeTestServer(big).use { srv ->
            val part = tmp.root.resolve("vid.part")
            val target = tmp.root.resolve("vid.webm")
            val inf = StreamInfo(
                videoId = "vid", url = srv.url("/a"), itag = 251, mimeType = "audio/webm", bitrate = 1, contentLength = big.size.toLong(),
                durationMs = 1, expiresAtMs = Long.MAX_VALUE, client = "t", requestHeaders = emptyMap(), chunkSize = 50_000,
            )
            lateinit var job: kotlinx.coroutines.Job
            job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
                TrackDownloader(client).download(
                    { inf }, part, null, { target },
                    onProgress = { b, _ -> if (b in 1 until big.size) job.cancel() },
                )
            }
            job.join()
            assertTrue(job.isCancelled)
            assertFalse(target.exists())
        }
    }
}
