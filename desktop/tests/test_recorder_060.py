"""Этап 5.2 — запись эфира: кадры, ICY, разрез по песням, теги, расписание, БД v6, плейлисты, имена файлов."""

import io
import os
import sqlite3
import tempfile
import unittest
from datetime import datetime
from pathlib import Path

from app.core.db import SCHEMA_VERSION, Database
from app.recorder import frames, schedule
from app.recorder.files import folder_for, render, sanitize, song_tags, unique_path, values_for
from app.recorder.session import Part, Splitter
from app.recorder.stream import looks_like_playlist, parse_icy_title, parse_master, parse_media, parse_playlist
from app.recorder.tags import build_id3, read_id3_text

# MPEG-1 Layer III, 128 кбит/с, 44,1 кГц, без padding: 144*128000/44100 = 417 байт
MP3_HDR = b"\xff\xfb\x90\x00"
MP3_FRAME_LEN = 417


def mp3_frames(n: int, fill: int = 0x11) -> bytes:
    return (MP3_HDR + bytes([fill]) * (MP3_FRAME_LEN - 4)) * n


def adts_frame(length: int = 300, sr_idx: int = 4) -> bytes:
    """AAC LC ADTS без CRC."""
    h = bytearray(7)
    h[0] = 0xFF
    h[1] = 0xF1
    h[2] = (1 << 6) | (sr_idx << 2) | 0
    h[3] = (2 << 6) | ((length >> 11) & 3)
    h[4] = (length >> 3) & 0xFF
    h[5] = ((length & 7) << 5) | 0x1F
    h[6] = 0xFC
    return bytes(h) + b"\x22" * (length - 7)


class FakeSink:
    def __init__(self):
        self.parts = []

    def open_part(self, meta, start_complete, stream_pos):
        p = Part(n=len(self.parts) + 1, path="", fmt="mp3", bps=16000, stream_pos=stream_pos,
                 start_complete=start_complete)
        if meta:
            p.artist, p.title, p.raw = meta
            p.is_song = True
        p.fh = io.BytesIO()
        p.closed = False
        self.parts.append(p)
        return p

    def close_part(self, part):
        part.closed = True
        part.data = part.fh.getvalue()


class FramesTest(unittest.TestCase):
    def test_mp3_frame(self):
        self.assertEqual(frames.mp3_frame(MP3_HDR + b"\0" * 500, 0), (MP3_FRAME_LEN, 44100, 1152))
        self.assertIsNone(frames.mp3_frame(b"\xff\x00\x00\x00", 0))
        self.assertIsNone(frames.mp3_frame(b"\xff\xfb\xf0\x00", 0))     # bitrate index 15 — недопустим

    def test_adts_frame(self):
        self.assertEqual(frames.adts_frame(adts_frame(300), 0), (300, 44100, 1024))

    def test_find_sync_skips_garbage(self):
        data = b"\x00\xff\x12garbage" + mp3_frames(4)
        i = frames.find_sync(data, 0, "mp3")
        self.assertEqual(data[i:i + 4], MP3_HDR)
        aac = b"zz" + adts_frame() * 3
        self.assertEqual(frames.find_sync(aac, 0, "aac"), 2)

    def test_estimate_bps(self):
        self.assertAlmostEqual(frames.estimate_bps(mp3_frames(40), "mp3"), 16000, delta=200)

    def test_sniff(self):
        self.assertEqual(frames.sniff_format("audio/mpeg", b""), "mp3")
        self.assertEqual(frames.sniff_format("audio/aacp", b""), "aac")
        self.assertEqual(frames.sniff_format("application/octet-stream", mp3_frames(3)), "mp3")
        self.assertEqual(frames.sniff_format("", b"OggS" + b"\0" * 40), "ogg")


class IcyTest(unittest.TestCase):
    def test_title(self):
        self.assertEqual(parse_icy_title(b"StreamTitle='Kino - Gruppa krovi';StreamUrl='';\0\0"), "Kino - Gruppa krovi")
        self.assertEqual(parse_icy_title("StreamTitle='Кино - Звезда';".encode("cp1251")), "Кино - Звезда")
        self.assertEqual(parse_icy_title("StreamTitle='Сплин - Выхода нет';".encode()), "Сплин - Выхода нет")
        self.assertEqual(parse_icy_title(b"StreamTitle='Guns N' Roses - Don't Cry';"), "Guns N' Roses - Don't Cry")
        self.assertIsNone(parse_icy_title(b"\0\0\0"))
        self.assertEqual(parse_icy_title(b"StreamTitle='';"), "")


class SplitterTest(unittest.TestCase):
    def run_split(self, offset=0.0, chunk=1000):
        sink = FakeSink()
        sp = Splitter("mp3", 16000, offset, True, sink)
        a, b, c = mp3_frames(60, 0x11), mp3_frames(80, 0x22), mp3_frames(50, 0x33)
        sp.title(("A", "One", "A - One"))
        for blob, nxt in ((a, ("B", "Two", "B - Two")), (b, ("C", "Three", "C - Three")), (c, None)):
            for i in range(0, len(blob), chunk):
                sp.feed(blob[i:i + chunk])
            if nxt:
                sp.title(nxt)
        sp.finish()
        return sink, (a, b, c)

    def test_cut_on_title_change(self):
        sink, (a, b, c) = self.run_split()
        songs = [p for p in sink.parts if p.bytes]
        self.assertEqual([p.title for p in songs], ["One", "Two", "Three"])
        self.assertEqual([len(p.data) for p in songs], [len(a), len(b), len(c)])
        self.assertTrue(all(p.data.startswith(MP3_HDR) for p in songs))
        self.assertEqual(set(songs[1].data[4:MP3_FRAME_LEN]), {0x22})
        # первая и последняя — неполные, средняя полная
        self.assertFalse(songs[0].start_complete)
        self.assertTrue(songs[1].complete)
        self.assertFalse(songs[2].end_complete)
        self.assertTrue(all(p.closed for p in sink.parts))

    def test_negative_offset_cuts_earlier_on_frame(self):
        sink, (a, b, c) = self.run_split(offset=-1.0)   # 1 с = 16000 байт раньше
        songs = [p for p in sink.parts if p.bytes]
        self.assertEqual(len(songs), 3)
        self.assertTrue(all(p.data.startswith(MP3_HDR) for p in songs))
        shift = len(a) - len(songs[0].data)
        self.assertGreater(shift, 15000)
        self.assertLess(shift, 16000 + MP3_FRAME_LEN)
        self.assertEqual(shift % MP3_FRAME_LEN, 0)
        self.assertEqual(sum(len(p.data) for p in songs), len(a) + len(b) + len(c))

    def test_positive_offset(self):
        sink, (a, _b, _c) = self.run_split(offset=0.5)    # резать на 0,5 с (8000 байт) позже
        pre = [p for p in sink.parts if p.bytes and not p.is_song]
        songs = [p for p in sink.parts if p.is_song and p.bytes]
        self.assertEqual([p.title for p in songs], ["One", "Two", "Three"])
        self.assertEqual(len(pre), 1)                      # хвост до первого названия — отдельный обрывок
        self.assertGreaterEqual(songs[1].stream_pos, len(a) + 8000)
        self.assertLess(songs[1].stream_pos, len(a) + 8000 + MP3_FRAME_LEN)
        self.assertTrue(all(p.data.startswith(MP3_HDR) for p in songs))

    def test_gap_marks_part(self):
        sink = FakeSink()
        sp = Splitter("mp3", 16000, 0, True, sink)
        sp.title(("A", "One", "A - One"))
        sp.feed(mp3_frames(30))
        sp.title(("B", "Two", "B - Two"))
        sp.feed(mp3_frames(30))
        sp.gap()
        sp.feed(b"\x01\x02junk" + mp3_frames(30))       # после переподключения — мусор до кадра
        sp.finish()
        two = [p for p in sink.parts if p.title == "Two"][0]
        self.assertTrue(two.gap)
        self.assertFalse(two.complete)
        self.assertEqual(len(two.fh.getvalue()), MP3_FRAME_LEN * 60)

    def test_full_mode_timeline(self):
        sink = FakeSink()
        sp = Splitter("ogg", 16000, 0, False, sink)      # без поиска кадров — время считается по байтам
        sp.title(("A", "One", "A - One"))
        sp.feed(b"\0" * 32000)
        sp.title(None)                     # реклама
        sp.feed(b"\0" * 16000)
        sp.title(("B", "Two", "B - Two"))
        sp.finish()
        self.assertEqual(len([p for p in sink.parts if p.bytes]), 1)
        self.assertEqual([(x["t"], x["title"]) for x in sp.timeline], [(0.0, "One"), (2.0, ""), (3.0, "Two")])


class TagsTest(unittest.TestCase):
    def test_roundtrip(self):
        tags = song_tags("Кино", "Группа крови", "Наше Радио", datetime(2026, 11, 30, 20, 5).timestamp(),
                         url="http://x", incomplete=True)
        blob = build_id3(tags, cover=b"\xff\xd8\xff\xe0JPEGDATA")
        self.assertTrue(blob.startswith(b"ID3\x03"))
        t = read_id3_text(blob + mp3_frames(2))
        self.assertEqual(t["TPE1"], "Кино")
        self.assertEqual(t["TIT2"], "Группа крови")
        self.assertEqual(t["TALB"], "Наше Радио")
        self.assertEqual(t["TYER"], "2026")
        self.assertIn("APIC", t)
        self.assertIn("неполная", t.get("COMM", ""))

    def test_no_tag(self):
        self.assertEqual(read_id3_text(mp3_frames(2)), {})


class FilesTest(unittest.TestCase):
    def test_sanitize(self):
        self.assertEqual(sanitize('AC/DC: "Back" in <Black>?'), "AC DC Back in Black")
        self.assertEqual(sanitize("CON"), "_CON")
        self.assertEqual(sanitize("..."), "Без названия")
        self.assertEqual(sanitize("trail. "), "trail")
        self.assertLessEqual(len(sanitize("x" * 500)), 120)

    def test_render(self):
        when = datetime(2026, 11, 30, 20, 5).timestamp()
        v = values_for("Radio", when, "Кино", "Звезда")
        self.assertEqual(render("{artist} - {title}", v), "Кино - Звезда")
        self.assertEqual(render("{station} {date} {time}", v), "Radio 2026-11-30 20-05")
        self.assertEqual(render("{unknown} x", v), "{unknown} x")
        v2 = values_for("Radio", when)
        self.assertEqual(render("{artist} - {title}", v2), "Неизвестный исполнитель - Без названия")

    def test_folder_and_unique(self):
        d = tempfile.mkdtemp()
        f = folder_for(d, "Радио: Рекорд", datetime(2026, 11, 30, 1, 0).timestamp())
        self.assertEqual(f, Path(d) / "Радио Рекорд" / "2026-11-30")
        f.mkdir(parents=True)
        p = f / "a.mp3"
        self.assertEqual(unique_path(p), p)
        p.write_bytes(b"1")
        self.assertEqual(unique_path(p).name, "a (2).mp3")


class ScheduleTest(unittest.TestCase):
    def test_daily_window(self):
        s = {"start_min": 20 * 60, "end_min": 22 * 60, "days": schedule.ALL_DAYS, "enabled": 1}
        now = datetime(2026, 11, 30, 20, 30)          # понедельник
        key, end = schedule.occurrence(s, now)
        self.assertEqual(key, "2026-11-30")
        self.assertEqual(datetime.fromtimestamp(end), datetime(2026, 11, 30, 22, 0))
        self.assertIsNone(schedule.occurrence(dict(s, last_run=key), now))     # уже запускали
        self.assertIsNone(schedule.occurrence(s, datetime(2026, 11, 30, 22, 0)))
        self.assertIsNone(schedule.occurrence(dict(s, enabled=0), now))

    def test_over_midnight_and_weekdays(self):
        s = {"start_min": 23 * 60, "end_min": 60, "days": 0b0011111, "enabled": 1}   # будни 23:00–01:00
        key, _ = schedule.occurrence(s, datetime(2026, 12, 5, 0, 30))   # сб 00:30 → окно пятницы
        self.assertEqual(key, "2026-12-04")
        self.assertIsNone(schedule.occurrence(s, datetime(2026, 12, 6, 0, 30)))   # вс 00:30 — окно субботы, нет
        self.assertEqual(schedule.next_start(s, datetime(2026, 12, 5, 12, 0)), datetime(2026, 12, 7, 23, 0))

    def test_once(self):
        s = {"start_min": 600, "end_min": 660, "days": 0, "once_date": "2026-12-01", "enabled": 1}
        self.assertIsNone(schedule.occurrence(s, datetime(2026, 11, 30, 10, 30)))
        self.assertIsNotNone(schedule.occurrence(s, datetime(2026, 12, 1, 10, 30)))
        self.assertIsNone(schedule.next_start(s, datetime(2026, 12, 2, 9, 0)))

    def test_describe(self):
        self.assertEqual(schedule.describe({"start_min": 1200, "end_min": 1320, "days": 127}), "ежедневно, 20:00–22:00")
        self.assertEqual(schedule.describe({"start_min": 0, "end_min": 60, "days": 0b0011111}), "по будням, 00:00–01:00")
        self.assertEqual(schedule.describe({"start_min": 0, "end_min": 60, "days": 0b101}), "Пн, Ср, 00:00–01:00")
        self.assertEqual(schedule.describe({"start_min": 0, "end_min": 60, "days": 0, "once_date": "2026-12-31"}),
                         "31.12, 00:00–01:00")


class PlaylistTest(unittest.TestCase):
    def test_pls_m3u(self):
        pls = "[playlist]\nNumberOfEntries=2\nFile1=https://ice1.somafm.com/gs-128-mp3\nTitle1=x\nFile2=http://b/s\n"
        self.assertEqual(parse_playlist(pls, "https://somafm.com/x.pls"), ["https://ice1.somafm.com/gs-128-mp3", "http://b/s"])
        m3u = "#EXTM3U\n#EXTINF:-1,Radio\nhttp://a/stream\nrelative/path\n"
        self.assertEqual(parse_playlist(m3u, "http://h/dir/list.m3u"), ["http://a/stream", "http://h/dir/relative/path"])
        self.assertTrue(looks_like_playlist("audio/x-scpls", "http://a", b""))
        self.assertTrue(looks_like_playlist("text/plain", "http://a/x", b"#EXTM3U\n"))
        self.assertFalse(looks_like_playlist("audio/mpeg", "http://a/stream", MP3_HDR))

    def test_hls(self):
        master = ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=64000\nlow/index.m3u8\n"
                  "#EXT-X-STREAM-INF:BANDWIDTH=128000,CODECS=\"mp4a.40.2\"\nhigh/index.m3u8\n")
        self.assertEqual(parse_master(master, "https://h/live/master.m3u8"), "https://h/live/high/index.m3u8")
        media = ("#EXTM3U\n#EXT-X-TARGETDURATION:10\n#EXT-X-MEDIA-SEQUENCE:41\n#EXTINF:9.9,\nseg41.aac\n"
                 "#EXTINF:10.0,\nseg42.aac\n")
        m = parse_media(media, "https://h/live/high/index.m3u8")
        self.assertEqual([s[0] for s in m["segments"]], [41, 42])
        self.assertEqual(m["segments"][1][1], "https://h/live/high/seg42.aac")
        self.assertFalse(m["end"])
        self.assertFalse(m["encrypted"])
        self.assertIsNone(parse_master(media, "https://h/"))


class DbV6Test(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()
        self.db = Database(os.path.join(self.dir, "t.db"))

    def tearDown(self):
        self.db.close()

    def test_recordings_crud(self):
        rid = self.db.add_recording(kind="song", path="/x/a.mp3", station={"uuid": "u", "name": "R"}, station_name="R",
                                    artist="A", title="T", key="a|t", started_at=100.0, duration=200.0, size=3000,
                                    fmt="mp3", incomplete=True, songs=[], state="recording")
        self.assertEqual(len(self.db.unfinished_recordings()), 1)
        self.db.update_recording(rid, state="done", songs=[{"t": 0, "title": "T"}])
        r = self.db.get_recording(rid)
        self.assertEqual(r["station"]["name"], "R")
        self.assertEqual(r["songs"][0]["title"], "T")
        self.assertEqual(r["incomplete"], 1)
        self.assertEqual(self.db.unfinished_recordings(), [])
        self.assertEqual(len(self.db.find_song_recordings("a|t")), 1)
        self.db.delete_recording(rid)
        self.assertIsNone(self.db.get_recording(rid))

    def test_schedules_crud(self):
        sid = self.db.add_schedule(station={"uuid": "u", "name": "R", "url": "http://x"}, station_name="R",
                                   start_min=1200, end_min=1320, days=127, mode="full", enabled=1)
        self.db.update_schedule(sid, last_run="2026-11-30")
        s = self.db.list_schedules()[0]
        self.assertEqual(s["station"]["url"], "http://x")
        self.assertEqual(s["last_run"], "2026-11-30")
        self.db.delete_schedule(sid)
        self.assertEqual(self.db.list_schedules(), [])

    def test_migration_from_v5(self):
        path = os.path.join(self.dir, "old.db")
        c = sqlite3.connect(path)
        c.execute("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT)")
        c.execute("PRAGMA user_version=5")
        c.commit()
        c.close()
        db = Database(path)
        try:
            self.assertEqual(db.conn.execute("PRAGMA user_version").fetchone()[0], SCHEMA_VERSION)
            db.add_recording(kind="full", path="/x", started_at=1.0)
            self.assertEqual(len(db.list_recordings()), 1)
        finally:
            db.close()


class SizeFmtTest(unittest.TestCase):
    def test_fmt_size(self):
        from app.ui.bridge.recorder_controller import fmt_size
        self.assertEqual(fmt_size(46236), "45 КБ")
        self.assertEqual(fmt_size(0), "0 КБ")
        self.assertEqual(fmt_size(5 * 1024 * 1024), "5,0 МБ")
        self.assertEqual(fmt_size(250 * 1024 * 1024), "250 МБ")
        self.assertEqual(fmt_size(3 * 1024 ** 3), "3,0 ГБ")


if __name__ == "__main__":
    unittest.main()


class SaveSongTest(unittest.TestCase):
    """Правила сохранения песни: неполные (mark/delete/keep), повторы (skip/number), замена неполной полной."""

    def setUp(self):
        from unittest import mock

        from app.recorder import ffmpeg
        self.dir = tempfile.mkdtemp()
        self.db = Database(os.path.join(self.dir, "t.db"))
        self.base = os.path.join(self.dir, "rec")
        self._p = mock.patch.object(ffmpeg, "find", return_value=None)
        self._p.start()

    def tearDown(self):
        self._p.stop()
        self.db.close()

    def part(self, complete=True, artist="Кино", title="Звезда"):
        tmp = os.path.join(self.dir, f"tmp{len(os.listdir(self.dir))}.part")
        data = mp3_frames(100)
        Path(tmp).write_bytes(data)
        return Part(n=1, path=tmp, artist=artist, title=title, is_song=True, start_complete=complete,
                    end_complete=True, bytes=len(data), fmt="mp3", bps=16000,
                    started_at=datetime(2026, 11, 30, 20, 5).timestamp())

    def save(self, part, incomplete="mark", dups="skip"):
        from app.ui.bridge.recorder_controller import save_song
        ctx = {"station": {"name": "Наше Радио", "uuid": "u", "url": "http://x"}, "base": self.base,
               "template": "{artist} - {title}", "incomplete": incomplete, "dups": dups, "format": "original",
               "no_cover": True}
        return save_song(self.db, None, part, ctx)

    def files(self):
        return sorted(p.name for p in Path(self.base).rglob("*.mp3"))

    def test_complete_song_with_tags(self):
        res = self.save(self.part())
        self.assertIn("id", res)
        self.assertEqual(self.files(), ["Кино - Звезда.mp3"])
        p = next(Path(self.base).rglob("*.mp3"))
        self.assertEqual(p.parent.name, "2026-11-30")
        self.assertEqual(p.parent.parent.name, "Наше Радио")
        t = read_id3_text(p.read_bytes())
        self.assertEqual((t["TPE1"], t["TIT2"], t["TALB"]), ("Кино", "Звезда", "Наше Радио"))
        self.assertTrue(p.read_bytes()[10 + 0:].find(MP3_HDR) > 0)

    def test_incomplete_modes(self):
        self.save(self.part(complete=False))
        self.assertEqual(self.files(), ["Кино - Звезда (неполная).mp3"])
        res = self.save(self.part(complete=False, title="Другая"), incomplete="delete")
        self.assertEqual(res, {"skip": "incomplete"})
        self.save(self.part(complete=False, title="Третья"), incomplete="keep")
        self.assertIn("Кино - Третья.mp3", self.files())
        self.assertEqual(len(self.db.list_recordings()), 2)

    def test_duplicates(self):
        self.save(self.part())
        self.assertEqual(self.save(self.part()), {"skip": "duplicate"})
        self.assertEqual(self.files(), ["Кино - Звезда.mp3"])
        self.save(self.part(), dups="number")
        self.assertEqual(self.files(), ["Кино - Звезда (2).mp3", "Кино - Звезда.mp3"])

    def test_complete_replaces_incomplete(self):
        self.save(self.part(complete=False))
        self.save(self.part(complete=True))
        self.assertEqual(self.files(), ["Кино - Звезда.mp3"])
        rows = self.db.list_recordings()
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["incomplete"], 0)
        # а неполная поверх полной — не сохраняется
        self.assertEqual(self.save(self.part(complete=False)), {"skip": "duplicate"})

    def test_temp_files_cleaned(self):
        self.save(self.part())
        self.save(self.part())        # повтор — временный файл тоже удаляется
        self.assertEqual([f for f in os.listdir(self.dir) if f.endswith(".part")], [])
