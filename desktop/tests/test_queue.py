"""Тесты очереди воспроизведения (этап 3)."""

import random
import unittest

from app.core.queue import REPEAT_ALL, REPEAT_OFF, REPEAT_ONE, PlayQueue


def tr(n):
    return [{"videoId": f"v{i}", "title": f"T{i}"} for i in range(n)]


def ids(tracks):
    return [t["videoId"] for t in tracks]


class QueueTest(unittest.TestCase):
    def setUp(self):
        self.q = PlayQueue(random.Random(7))

    def test_set_and_next_prev(self):
        q = self.q
        self.assertEqual(q.set(tr(3), 1)["videoId"], "v1")
        self.assertTrue(q.has_prev() and q.has_next())
        self.assertEqual(q.next()["videoId"], "v2")
        self.assertIsNone(q.next())          # конец, повтор выключен
        self.assertEqual(q.prev()["videoId"], "v1")
        self.assertEqual(q.prev()["videoId"], "v0")
        self.assertIsNone(q.prev())

    def test_empty(self):
        q = self.q
        self.assertIsNone(q.set([], 0))
        self.assertIsNone(q.next())
        self.assertIsNone(q.prev())
        self.assertFalse(q.has_next())
        self.assertEqual(q.add(tr(2)), 2)
        self.assertEqual(q.current()["videoId"], "v0")

    def test_repeat_all_wraps(self):
        q = self.q
        q.set(tr(3), 2)
        q.repeat = REPEAT_ALL
        self.assertTrue(q.has_next())
        self.assertEqual(q.next(auto=True)["videoId"], "v0")
        self.assertEqual(q.prev()["videoId"], "v2")

    def test_repeat_one(self):
        q = self.q
        q.set(tr(3), 0)
        q.repeat = REPEAT_ONE
        self.assertEqual(q.next(auto=True)["videoId"], "v0")   # доиграл сам — тот же трек
        self.assertEqual(q.next()["videoId"], "v1")            # кнопка «следующий» — дальше

    def test_cycle_repeat(self):
        q = self.q
        self.assertEqual([q.cycle_repeat() for _ in range(3)], [REPEAT_ALL, REPEAT_ONE, REPEAT_OFF])

    def test_shuffle_keeps_current_and_restores_order(self):
        q = self.q
        q.set(tr(20), 5)
        q.set_shuffle(True)
        self.assertEqual(q.current()["videoId"], "v5")
        self.assertEqual(sorted(ids(q.ordered())), sorted(ids(tr(20))))
        self.assertNotEqual(ids(q.upcoming()), ids(tr(20))[6:])
        q.set_shuffle(False)
        self.assertEqual(ids(q.ordered()), ids(tr(20)))
        self.assertEqual(q.current()["videoId"], "v5")

    def test_set_with_shuffle_random_start(self):
        q = self.q
        q.set(tr(30), 0, shuffle=True)
        self.assertEqual(len(q), 30)
        self.assertEqual(len(set(ids(q.ordered()))), 30)
        self.assertEqual(q.position, 0)

    def test_set_with_shuffle_clicked_track_first(self):
        q = self.q
        q.shuffle = True
        self.assertEqual(q.set(tr(10), 4)["videoId"], "v4")
        self.assertEqual(q.position, 0)

    def test_play_next_and_add(self):
        q = self.q
        q.set(tr(3), 0)
        q.play_next([{"videoId": "x"}])
        q.add([{"videoId": "y"}])
        self.assertEqual(ids(q.ordered()), ["v0", "x", "v1", "v2", "y"])
        self.assertEqual(q.next()["videoId"], "x")

    def test_duplicates_have_distinct_qid(self):
        q = self.q
        q.set(tr(1), 0)
        q.add(tr(1))
        a, b = q.ordered()
        self.assertEqual(a["videoId"], b["videoId"])
        self.assertNotEqual(a["qid"], b["qid"])

    def test_remove(self):
        q = self.q
        q.set(tr(5), 2)
        self.assertFalse(q.remove(2))       # текущий не удаляется
        self.assertTrue(q.remove(0))
        self.assertEqual(q.current()["videoId"], "v2")
        self.assertEqual(q.position, 1)
        self.assertTrue(q.remove(3))
        self.assertEqual(ids(q.ordered()), ["v1", "v2", "v3"])
        self.assertFalse(q.remove(10))

    def test_move_tracks_current(self):
        q = self.q
        q.set(tr(5), 2)
        q.move(4, 0)                         # перенос перед текущим
        self.assertEqual(q.current()["videoId"], "v2")
        self.assertEqual(q.position, 3)
        q.move(3, 0)                         # сам текущий
        self.assertEqual(q.position, 0)
        self.assertEqual(q.current()["videoId"], "v2")
        q.move(1, 4)
        self.assertEqual(q.current()["videoId"], "v2")
        self.assertFalse(q.move(0, 0))
        self.assertFalse(q.move(0, 9))

    def test_jump(self):
        q = self.q
        q.set(tr(4), 0)
        self.assertEqual(q.jump(3)["videoId"], "v3")
        self.assertIsNone(q.jump(9))
        self.assertEqual(q.position, 3)

    def test_clear_upcoming(self):
        q = self.q
        q.set(tr(5), 1)
        q.clear_upcoming()
        self.assertEqual(ids(q.ordered()), ["v0", "v1"])
        self.assertFalse(q.has_next())

    def test_shuffle_off_does_not_return_removed(self):
        q = self.q
        q.set(tr(6), 0)
        q.set_shuffle(True)
        victim = q.upcoming()[0]["videoId"]
        q.remove(1)
        q.set_shuffle(False)
        self.assertNotIn(victim, ids(q.ordered()))
        self.assertEqual(len(q), 5)

    def test_repeat_all_shuffle_no_immediate_repeat(self):
        for seed in range(30):
            q = PlayQueue(random.Random(seed))
            q.set(tr(5), 0, shuffle=True)
            q.repeat = REPEAT_ALL
            for _ in range(4):
                q.next()
            last = q.current()["videoId"]
            self.assertNotEqual(q.next()["videoId"], last)

    def test_snapshot_restore(self):
        q = self.q
        q.set(tr(5), 3, source={"kind": "album", "id": "A", "title": "Альбом"})
        q.repeat = REPEAT_ALL
        snap = q.snapshot()
        self.assertNotIn("qid", snap["tracks"][0])
        q2 = PlayQueue()
        self.assertEqual(q2.restore(snap)["videoId"], "v3")
        self.assertEqual(q2.repeat, REPEAT_ALL)
        self.assertEqual(q2.source["title"], "Альбом")
        self.assertIsNone(PlayQueue().restore(None))
        self.assertIsNone(PlayQueue().restore({"tracks": [{"bad": 1}], "repeat": "zzz"}))

    def test_snapshot_window(self):
        q = self.q
        q.set(tr(1000), 900)
        snap = q.snapshot(limit=300)
        self.assertEqual(len(snap["tracks"]), 300)
        self.assertEqual(snap["tracks"][snap["pos"]]["videoId"], "v900")
        self.assertEqual(q.repeat, REPEAT_OFF)


if __name__ == "__main__":
    unittest.main()
