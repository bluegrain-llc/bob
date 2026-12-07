import hashlib
import json
from pathlib import Path
import sqlite3
import struct
import tempfile
import unittest

from diagnostics import firmware, mcp


def profile_fixture():
    """Generated compact layout; does not represent a physical ECU image."""
    blocks = []
    for i, name in enumerate(firmware.FORMATS[1:], 1):
        block = {"number": i, "name": name, "base_address": 0x80000000 + i * 0x10000,
                 "length": 0x2000, "bin_offset": (i - 1) * 0x2000,
                 "software_version_range": [0x80, 0x88], "box_code_range": [0x60, 0x6B] if name == "CAL" else [0, 0],
                 "crc_headers": [{"offset": 0x300, "base_address": 0x80000000 + i * 0x10000}]}
        if name == "CBOOT":
            block["crc_headers"].append({"offset": 0x340, "base_address": 0x80840000})
        blocks.append(block)
    return {"definition": {"family": "simos18", "project_prefix": "TST", "blocks": blocks, "full_binary_size": 0xA000},
            "provenance": {"repository": "test-generated", "license": "test-generated"}}


def binary_fixture(profile):
    data = bytearray(profile["definition"]["full_binary_size"])
    for block in profile["definition"]["blocks"]:
        start = block["bin_offset"]
        a, b = block["software_version_range"]
        data[start + a:start + b] = b"TST00001"
        data[start + 0x1100:start + 0x1109] = b"123456789"
        for header in block["crc_headers"]:
            off = start + header["offset"]
            struct.pack_into("<II", data, off, 0, 0x89A1897F)
            data[off + 8] = 1
            struct.pack_into("<II", data, off + 12, header["base_address"] + 0x1100, header["base_address"] + 0x1108)
        if block["name"] == "CAL":
            data[start + 0x60:start + 0x6B] = b"TESTBOX0001"
            struct.pack_into("<IIII", data, start + 0x1000, 1, 2, 3, 4)
            # Initial 0xFFFFFFFE plus ten crosses the low-word boundary.
            struct.pack_into("<IIIII", data, start + 0x400, 1, 8, 0, 0xFFFFFFFE, 1)
            struct.pack_into("<II", data, start + 0x418, block["base_address"] + 0x1000, block["base_address"] + 0x1010)
    return bytes(data)


class FirmwareTests(unittest.TestCase):
    def test_selected_literals_never_import_or_execute_source(self):
        code = b'import nonexistent_module\nraise RuntimeError("must not execute")\nlayout = {1: 0x300}\n'
        self.assertEqual(firmware.literals(code, ["layout"]), {"layout": {1: 0x300}})
        with self.assertRaises(ValueError):
            firmware.literals(b'layout = dangerous_call()', ["layout"])
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            firmware.literals(b'layout = {}\nlayout = {}', ["layout"])

    def test_crc_vector_and_ordered_discontinuous_ranges(self):
        self.assertEqual(firmware.crc32_simos([b"123456789"]), 0x89A1897F)
        self.assertEqual(firmware.crc32_simos([b"123", b"456789"]), 0x89A1897F)
        self.assertNotEqual(firmware.crc32_simos([b"456789", b"123"]), 0x89A1897F)
        data = bytearray(128)
        struct.pack_into("<II", data, 0, 0, 0x89A1897F)
        data[8] = 2
        struct.pack_into("<IIII", data, 12, 0x1040, 0x1042, 0x1060, 0x1065)
        data[0x40:0x43], data[0x60:0x66] = b"123", b"456789"
        result = firmware.crc_header(data, 0, 0x1000)
        self.assertEqual(result["status"], "valid")
        self.assertEqual(result["bytes_checked"], 9)
        struct.pack_into("<I", data, 12, 0xFFFF)
        with self.assertRaisesRegex(ValueError, "outside"):
            firmware.crc_header(data, 0, 0x1000)

    def test_full_checks_include_secondary_boot_crc_and_ecm3(self):
        profile = profile_fixture()
        image = binary_fixture(profile)
        before = hashlib.sha256(image).digest()
        result = firmware.inspect_binary(profile, image)
        self.assertTrue(result["all_supported_checks_passed"])
        self.assertEqual(len(result["blocks"][0]["crc_checks"]), 2)
        self.assertEqual(result["ecm3"]["calculated"], "0000000100000008")
        self.assertFalse(result["programming_supported"])
        self.assertFalse(result["manufacturer_signature_verified"])
        self.assertEqual(result["ecu_compatibility"], "unknown")
        self.assertEqual(hashlib.sha256(image).digest(), before)
        changed = bytearray(image)
        changed[0x340 + 4] ^= 1
        result = firmware.inspect_binary(profile, bytes(changed))
        self.assertFalse(result["all_supported_checks_passed"])
        self.assertEqual([c["status"] for c in result["blocks"][0]["crc_checks"]], ["valid", "mismatch"])

    def test_valid_block_crc_does_not_hide_broken_monitor_checksum(self):
        profile = profile_fixture()
        data = bytearray(binary_fixture(profile))
        cal = next(b for b in profile["definition"]["blocks"] if b["name"] == "CAL")
        data[cal["bin_offset"] + 0x1000] ^= 1
        result = firmware.inspect_binary(profile, bytes(data))
        self.assertTrue(all(c["status"] == "valid" for b in result["blocks"] for c in b["crc_checks"]))
        self.assertEqual(result["ecm3"]["status"], "mismatch")
        self.assertFalse(result["all_supported_checks_passed"])

    def test_missing_monitor_addresses_and_source_asw_table_priority(self):
        profile = profile_fixture()
        block = profile["definition"]["blocks"][-1]
        cal = bytearray(binary_fixture(profile)[block["bin_offset"]:])
        struct.pack_into("<II", cal, 0x418, 0, 0)
        self.assertEqual(firmware.ecm3(cal, None, block["base_address"])["status"], "addresses_not_established")
        asw = bytearray(0x1000)
        for table, start in ((0x520, 0x1000), (0x540, 0x1100)):
            # Cached source addresses need the documented alias adjustment.
            struct.pack_into("<II", asw, table, block["base_address"] - 0x20000000 + start, block["base_address"] - 0x20000000 + start + 16)
        result = firmware.ecm3(cal, asw, block["base_address"])
        self.assertEqual(result["status"], "valid")
        self.assertEqual(result["address_sources"], ["asw1_520"])
        struct.pack_into("<II", asw, 0x520, 0, 0)
        struct.pack_into("<II", asw, 0x540, block["base_address"] + 0x1000, block["base_address"] + 0x1010)
        result = firmware.ecm3(cal, asw, block["base_address"])
        self.assertEqual(result["status"], "valid")
        self.assertEqual(result["address_sources"], ["asw1_540"])

    def test_invalid_sizes_headers_and_project_are_not_accepted(self):
        profile = profile_fixture()
        data = binary_fixture(profile)
        with self.assertRaisesRegex(ValueError, "size"):
            firmware.inspect_binary(profile, data[:-1])
        for change in ("initial", "count", "project"):
            bad = bytearray(data)
            if change == "initial": bad[0x300] = 1
            elif change == "count": bad[0x308] = 0
            else: bad[0x80:0x83] = b"BAD"
            with self.subTest(change=change):
                self.assertFalse(firmware.inspect_binary(profile, bytes(bad))["all_supported_checks_passed"])
        with self.assertRaisesRegex(ValueError, "Truncated"):
            firmware.ecm3(bytes(32), None, 0)

    def test_calibration_csv_requires_exact_part_version_and_unique_offsets(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            profile = profile_fixture()
            block = profile["definition"]["blocks"][-1]
            cal = bytearray(binary_fixture(profile)[block["bin_offset"]:])
            struct.pack_into("<II", cal, 0x418, 0, 0)
            folder = root / "firmware-inputs"
            folder.mkdir()
            (folder / "cal.bin").write_bytes(cal)
            with sqlite3.connect(root / "references.sqlite3") as db:
                db.execute("CREATE TABLE records(kind TEXT,key TEXT,definition TEXT)")
                db.execute("INSERT INTO records VALUES(?,?,?)", ("ecu_firmware_layout", "simos18", json.dumps(profile)))
                def insert(key, part, offsets):
                    record = {"definition": {"source_fields": {"box_code": part, "cal_version": "TST00001"},
                                              "ecm3_offsets": offsets, "address_issue": None},
                              "provenance": {"license": "test-generated", "line": key}}
                    db.execute("INSERT INTO records VALUES(?,?,?)", ("ecu_calibration_reference", str(key), json.dumps(record)))
                    db.commit()
                insert(1, "OTHERBOX001", [0x1000, 0x1010])
                result = firmware.inspect_artifact(root, "simos18", "cal.bin", "CAL")
                self.assertEqual(result["ecm3"]["status"], "addresses_not_established")
                insert(2, "TESTBOX0001", [0x1000, 0x1010])
                result = firmware.inspect_artifact(root, "simos18", "cal.bin", "CAL")
                self.assertEqual(result["ecm3"]["status"], "valid")
                insert(3, "TESTBOX0001", [0x1100, 0x1110])
                result = firmware.inspect_artifact(root, "simos18", "cal.bin", "CAL")
                self.assertEqual(result["ecm3"]["status"], "ambiguous_address_tables")
                self.assertFalse(result["all_supported_checks_passed"])

    def test_mcp_uses_only_server_owned_regular_input_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            profile = profile_fixture()
            with sqlite3.connect(root / "references.sqlite3") as db:
                db.execute("CREATE TABLE records(kind TEXT,key TEXT,definition TEXT)")
                db.execute("INSERT INTO records VALUES(?,?,?)", ("ecu_firmware_layout", "simos18", json.dumps(profile)))
            folder = root / "firmware-inputs"
            folder.mkdir()
            path = folder / "generated.bin"
            path.write_bytes(binary_fixture(profile))
            result = mcp.call("diagnostic_simos_firmware", {"family": "simos18", "file_name": "generated.bin"}, root)
            self.assertTrue(result["all_supported_checks_passed"])
            self.assertFalse(result["programming_supported"])
            for name in ("../generated.bin", str(path), ".", "sub/file.bin"):
                with self.subTest(name=name), self.assertRaises(ValueError):
                    firmware.inspect_artifact(root, "simos18", name)
            (folder / "linked.bin").symlink_to(path)
            with self.assertRaises(OSError):
                firmware.inspect_artifact(root, "simos18", "linked.bin")
            self.assertFalse(firmware.inspect_artifact(root, "simos18")["file_inspected"])


if __name__ == "__main__":
    unittest.main()
