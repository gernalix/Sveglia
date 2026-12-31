import base64
import gzip
import json
import unittest

from tools.calendar_acceptance import desktop, encoded, scenario


class PhysicalFixtures(unittest.TestCase):
    def test_calendar_edits_match_expected_runs_and_cross_the_transport_unchanged(self):
        data = scenario(1_800_000_000_000)
        wire = encoded(data)
        self.assertLess(len(wire), 7000)
        decoded = json.loads(gzip.decompress(base64.urlsafe_b64decode(wire)))
        self.assertEqual(data, decoded)
        self.assertEqual([1, 1, 0, 2, 2, 2, 2, 0], [len(s["expected"]) for s in decoded["steps"]])
        self.assertEqual(8, desktop(decoded))
