package com.radiofill.dl

import com.radiofill.dl.core.data.Settings
import com.radiofill.dl.core.data.Station
import com.radiofill.dl.core.player.AppVolume
import com.radiofill.dl.feature.radio.Metadata
import com.radiofill.dl.feature.radio.PlaylistParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Перенос app/radio/metadata.py: ожидаемые ответы получены от самой ПК-версии
 * (src/test/resources/metadata_cases.json), поэтому телефон и компьютер разбирают названия одинаково.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MetadataTest {
    private val cases = JSONObject(javaClass.classLoader!!.getResource("metadata_cases.json")!!.readText())

    @Test
    fun parseTitleMatchesDesktop() {
        val arr = cases.getJSONArray("parse")
        val fails = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            val got = Metadata.parseTitle(c.getString("raw"), c.getString("station"))
            val wantArtist = if (c.isNull("artist")) null else c.getString("artist")
            val wantTitle = if (c.isNull("title")) null else c.getString("title")
            if (got?.first != wantArtist || got?.second != wantTitle) {
                fails += "${c.getString("raw")} [${c.getString("station")}] → $got, ожидалось $wantArtist / $wantTitle"
            }
        }
        assertEquals(fails.joinToString("\n"), 0, fails.size)
    }

    @Test
    fun songKeyMatchesDesktop() {
        val arr = cases.getJSONArray("keys")
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            assertEquals(c.getString("key"), Metadata.songKey(c.getString("artist"), c.getString("title")))
        }
    }

    @Test
    fun playlists() {
        assertEquals("http://a.b/stream", PlaylistParser.firstStream("[playlist]\nNumberOfEntries=1\nFile1=http://a.b/stream\nTitle1=x"))
        assertEquals("https://c.d/live.mp3", PlaylistParser.firstStream("#EXTM3U\n#EXTINF:-1,Radio\nhttps://c.d/live.mp3\n"))
        assertEquals("http://e.f/x", PlaylistParser.firstStream("<asx><entry><ref href=\"http://e.f/x\"/></entry></asx>"))
        assertNull(PlaylistParser.firstStream("#EXTM3U\n"))
    }

    @Test
    fun stationJsonRoundTrip() {
        val st = Station("u1", "Джаз", "http://x", tags = listOf("jazz", "swing"), codec = "MP3", bitrate = 128, hls = false)
        assertEquals(st, Station.fromJson(st.toJson()))
        assertEquals("MP3 128", st.formatBadge)
        assertEquals("HLS", Station("u", "n", "u", hls = true).formatBadge)
    }

    @Test
    fun settingsEncodingLikeDesktopJson() {
        assertEquals("\"dark\"", Settings.encode("dark"))
        assertEquals("37.5", Settings.encode(37.5))
        assertEquals("true", Settings.encode(true))
        assertEquals("dark", Settings.decode("\"dark\""))
        assertEquals(listOf("a", "b"), Settings.decode("[\"a\",\"b\"]"))
        assertNull(Settings.decode("null"))
    }

    @Test
    fun volume() {
        assertEquals(37.5, AppVolume.round(37.4), 1e-9)
        assertEquals(100.0, AppVolume.round(120.0), 1e-9)
        assertEquals(0.125f, AppVolume.gain(50.0, "natural"), 1e-6f)
        assertEquals(0.5f, AppVolume.gain(50.0, "linear"), 1e-6f)
    }
}
