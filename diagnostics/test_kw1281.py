import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, kw1281 as kw, mcp, references


def generated_snapshot(root):
    """Generated format evidence, not a physical vehicle capture."""
    sensor = '''
1 => $"{0.2 * A * B} rpm",
4 => $"{(Math.Abs(B - 127) * 0.01 * A):F1} °{(B > 127 ? "ATDC" : "BTDC")}",
5 => $"{(A * (B-100) * 0.1):F1} °C",
10 => $"{(B == 0 ? "Cold" : "Warm")}",
16 => $"{Convert.ToString(A, 2).PadLeft(8, '0')} {Convert.ToString(B, 2).PadLeft(8, '0')}",
17 => $"\\"{(char)A}{(char)B}\\"",
27 => $"{(Math.Abs(B - 128) * 0.01 * A):F1} °{(B < 128 ? "ATDC" : "BTDC")}",
29 => $"{(B<A ? "Map 1" : "Map 2")}",
32 => $"{(B>128 ? B-256 : B)}",
33 => $"{(A == 0 ? 100.0*B : 100.0*B/A):F1} %",
44 => $"{A:D2}:{B:D2}",
50 => $"{(A == 0 ? (B - 128) / 0.01 : (B - 128) / (0.01 * A)):F1} mbar",
58 => $"{S8(B) * 1.023:F1} /s",
61 => $"{(A==0 ? (B - 128) : (B - 128) / A):F1}",
63 => $"\\"{(char)A}{(char)B}\\"?",
67 => $"{S16 * 2.5:F1} Deg",
78 => $"{S8(B) * 1.819:F1} /s",
83 => $"{S16 * 0.01:F2} bar",
99 => $"{S16}",
107 => $"{A:X2} {B:X2}",
116 => $"{S16} rpm",
127 => $"{2000 + (B & 0x7F):D4}.{((A & 7) << 1) | (B >> 7):D2}.{A >> 3:D2}",
142 => $"\\"{(char)A}{(char)B}\\"",
161 => $"{Convert.ToString(A, 2).PadLeft(8, '0')} {Convert.ToString(B, 2).PadLeft(8, '0')}",
163 => $"{A:D2}:{B:D2}",
164 => $"{(B > 100 && B <= 200 ? B - 100 : B)} %",
170 or 171 => $"{A * B / 2560.0:F2} g",
'''.encode()
    folder = root / "references" / kw.REPOSITORY.replace("/", "--")
    hashes = {}
    for name in kw.FILES:
        payload = sensor if name == kw.SENSOR_FILE else ("Generated source evidence " + name).encode()
        catalog.save(folder / name, payload)
        hashes[name] = hashlib.sha256(payload).hexdigest()
    return hashes


def frame(body, title=0xE7, counter=1):
    data = bytes.fromhex(body)
    return (bytes([len(data) + 3, counter, title]) + data + b"\x03").hex()


class KW1281Tests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.patcher = patch.object(kw, "FILES", generated_snapshot(self.root))
        self.patcher.start()
        self.addCleanup(self.patcher.stop)

    def decode(self, body="530042", **extra):
        return kw.decode_block(self.root, frame(body), 5, 3, **extra)

    def number(self, key, a, b):
        return self.decode(bytes([key, a, b]).hex())["values"][0]

    def test_upstream_boundary_examples_keep_sign_and_unrounded_values(self):
        self.assertEqual(self.number(67, 255, 255)["value"], -2.5)
        self.assertEqual(self.number(83, 0, 66)["value"], 0.66)
        self.assertEqual(self.number(83, 255, 246)["value"], -0.1)
        self.assertEqual(self.number(116, 4, 210)["value"], 1234)
        for a, b, expected in [(0, 0, 0), (0, 1, 1), (127, 255, 32767), (128, 0, -32768), (255, 255, -1)]:
            self.assertEqual(self.number(99, a, b)["value"], expected)
        self.assertAlmostEqual(self.number(58, 0, 128)["value"], -130.944)
        self.assertEqual(self.number(58, 0, 128)["source_display_format"], "F1")
        self.assertAlmostEqual(self.number(78, 0, 255)["value"], -1.819)

    def test_source_integer_division_and_asymmetric_threshold_are_preserved(self):
        for a, b, expected in [(0, 127, -1), (2, 127, 0), (2, 125, -1), (3, 132, 1)]:
            self.assertEqual(self.number(61, a, b)["value"], expected)
        for b, expected in [(127, 127), (128, 128), (129, -127), (255, -1)]:
            self.assertEqual(self.number(32, 0, b)["value"], expected)

    def test_piecewise_formulas_zero_divisors_and_crank_phases(self):
        self.assertEqual(self.number(33, 0, 4)["value"], 400)
        self.assertEqual(self.number(33, 2, 4)["value"], 200)
        self.assertEqual(self.number(50, 0, 129)["value"], 100)
        self.assertEqual(self.number(50, 2, 129)["value"], 50)
        self.assertEqual(self.number(4, 100, 128)["crank_phase"], "ATDC")
        self.assertEqual(self.number(27, 100, 127)["crank_phase"], "ATDC")
        self.assertEqual(self.number(27, 100, 129)["crank_phase"], "BTDC")
        for b, expected in [(100, 100), (101, 1), (200, 100), (201, 201)]:
            self.assertEqual(self.number(164, 0, b)["value"], expected)

    def test_non_numeric_displays_remain_non_numeric(self):
        cases = [(10, 0, 0, "Cold"), (29, 10, 9, "Map 1"), (16, 128, 1, "10000000 00000001"),
                 (17, 65, 0, "A\x00"), (63, 65, 66, "AB"), (44, 255, 255, "255:255"),
                 (107, 255, 16, "FF 10"), (127, 0xAD, 0x9A, "2026.11.21")]
        for key, a, b, expected in cases:
            result = self.number(key, a, b)
            self.assertEqual(result["display_value"], expected)
            self.assertIsNone(result["value"])
            self.assertIsNone(result["parameter_identity"])
        self.assertFalse(self.number(127, 0, 0)["valid_calendar_date"])
        self.assertTrue(self.number(127, 0xAD, 0x9A)["valid_calendar_date"])

    def test_block_checks_length_terminator_counter_and_complete_triples(self):
        self.assertTrue(self.decode(expected_counter=1)["counter_checked"])
        for raw in ["", "06 01 E7 53 00 42 04", "07 01 E7 53 00 42 03", frame("5300"), frame("530042") + frame("530042")]:
            with self.subTest(raw=raw), self.assertRaises(ValueError):
                kw.decode_block(self.root, raw, 5, 3)
        for args in [(frame("530042"), 0, 3, None), (frame("530042"), True, 3, None),
                     (frame("530042"), 5, 128, None), (frame("530042"), 5, 3, 2),
                     (frame("530042"), 5, 3, True)]:
            with self.assertRaises(ValueError):
                kw.decode_block(self.root, *args)
        result = kw.decode_block(self.root, frame("530042" * 84, counter=255), 255, 127, 255)
        self.assertEqual(len(result["values"]), 84)
        self.assertEqual(result["values"][-1]["cell_index"], 83)

    def test_unknown_formats_other_titles_and_nak_are_not_values(self):
        result = self.decode("FA0102")["values"][0]
        self.assertEqual(result["status"], "unknown_source_format")
        self.assertEqual(result["raw_hex"], "FA0102")
        self.assertIsNone(result["value"])
        for title, status in [(10, "negative_acknowledgment"), (9, "acknowledgment_without_measurements"), (0xF6, "unsupported_block_title")]:
            result = kw.decode_block(self.root, frame("", title), 5, 3)
            self.assertEqual(result["status"], status)
            self.assertEqual(result["values"], [])
        with self.assertRaises(ValueError):
            kw.decode_block(self.root, frame("01", 10), 5, 3)
        self.assertEqual(self.decode("")["status"], "empty_measuring_block")

    def test_no_group_sensor_identity_health_or_association_is_inferred(self):
        result = self.decode("530042530042")
        self.assertEqual(len(result["values"]), 2)
        self.assertFalse(result["association_verified"])
        self.assertFalse(result["vehicle_fitment_verified"])
        self.assertFalse(result["counter_checked"])
        self.assertIsNone(result["healthy_assessment"])
        for cell in result["values"]:
            self.assertIsNone(cell["parameter_identity"])
            self.assertIsNone(cell["healthy_assessment"])
        self.assertIn("does not echo", result["limits"])

    def test_source_hash_license_missing_and_unknown_grammar_fail_closed(self):
        folder = self.root / "references" / kw.REPOSITORY.replace("/", "--")
        for name in kw.FILES:
            path = folder / name
            data = path.read_bytes()
            path.write_bytes(data + b" ")
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, "integrity"):
                self.decode()
            path.write_bytes(data)
        (folder / "LICENSE.txt").unlink()
        with self.assertRaisesRegex(ValueError, "evidence"):
            list(kw.records(self.root))
        for expression in ["x", "A.real", "__import__('os')", "A**B", "1/0", "S8(A)"]:
            with self.subTest(expression=expression), self.assertRaises(ValueError):
                kw.numeric(expression, 1, 2)
        with self.assertRaisesRegex(ValueError, "duplicate"):
            kw.formats(b'1 => $"{A} rpm",\n1 => $"{B} rpm",')

    def test_production_index_mcp_and_shared_selector_are_exposed(self):
        references.index(self.root)
        rows = references.search(self.root, "KW1281-format-083", "kw1281_value_format_reference")
        self.assertEqual(len(rows), 1)
        self.assertEqual(rows[0]["definition"]["source_unit"], "bar")
        result = mcp.call("diagnostic_decode_kw1281", {"block_hex": frame("530042"), "group_number": 5, "controller_address": 3}, self.root)
        self.assertEqual(result["values"][0]["value"], 0.66)
        self.assertEqual(self.number(170, 16, 160)["value"], self.number(171, 16, 160)["value"])
        self.assertFalse(rows[0]["vehicle_verified"])
        claim = references.search(self.root, "1C0907379M", "kw1281_group_signal_claim")[0]
        self.assertEqual(claim["definition"]["group_number"], 5)
        self.assertEqual(claim["definition"]["format_id"], 83)
        self.assertIsNone(claim["definition"]["cell_index"])
        self.assertIsNone(claim["definition"]["US_vehicle_year_engine_fitment"])
        self.assertFalse(claim["definition"]["metric_cell_binding_established"])
        with tempfile.TemporaryDirectory() as absent:
            self.assertEqual(list(kw.records(Path(absent))), [])


if __name__ == "__main__":
    unittest.main()
