import unittest

from companion.identity import execution_id, local_day, occurrence_id, retry_delay


class IdentityTests(unittest.TestCase):
    def test_move(self):
        a = occurrence_id("test", "id", "series", "123")
        self.assertEqual(a, occurrence_id("test", "new", "series", "123"))
        self.assertNotEqual(execution_id(a, 1), execution_id(a, 2))
        self.assertEqual(3600000, retry_delay(20))

    def test_dst(self):
        self.assertEqual(
            23, (local_day("2026-03-30", "Europe/Rome") - local_day("2026-03-29", "Europe/Rome")) / 3600000
        )
