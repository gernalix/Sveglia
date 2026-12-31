import base64
import gzip
import json
import unittest

from tools.alert_acceptance import exercise
from tools.calendar_acceptance import desktop, encoded, scenario
from tools.paired_acceptance import overlap_ms


class PhysicalFixtures(unittest.TestCase):
    def test_two_fired_records_do_not_imply_simultaneous_playback(self):
        self.assertEqual(-500, overlap_ms(10100, 10400, 12000, 12600, 3000))
        self.assertEqual(1250, overlap_ms(10100, 13000, 12000, 14350, 3000))
        self.assertEqual(2400, overlap_ms(10100, 13000, 6000, 8400, -4500))

    def test_loopback_failure_threshold_persistence_and_recovery(self):
        counts, _ = exercise()
        self.assertEqual([0, 0, 1, 1, 1], counts)

    def test_calendar_edits_match_expected_runs_and_cross_the_transport_unchanged(self):
        data = scenario(1_800_000_000_000)
        wire = encoded(data)
        self.assertLess(len(wire), 7000)
        decoded = json.loads(gzip.decompress(base64.urlsafe_b64decode(wire)))
        self.assertEqual(data, decoded)
        self.assertEqual([1, 1, 0, 2, 2, 2, 2, 0], [len(s["expected"]) for s in decoded["steps"]])
        self.assertEqual(8, desktop(decoded))
