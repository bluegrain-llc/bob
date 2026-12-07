"""Read-only Simos firmware layout and checksum inspection.

Protocol/layout reference: bri3d/VW_Flash, BSD-2-Clause, registered pinned
revision. Independent implementation; source modules are parsed as data and
never imported. This module does not patch, encrypt, unlock or flash an ECU.
See NOTICE-VW_Flash.txt for the preserved upstream BSD notice.
"""
import ast
from contextlib import closing
import csv
import hashlib
import io
import json
import os
from pathlib import Path
import re
import sqlite3
import stat
import struct

REPOSITORY = "bri3d/VW_Flash"
COMMIT = "293f46d782bae2ced930497889b71eb782f122cb"
FAMILIES = {"simos18": ("s18", "Simos18.1/18.6"), "simos1810": ("s1810", "Simos18.10")}
FORMATS = ("full", "CBOOT", "ASW1", "ASW2", "ASW3", "CAL")
MAX_FILE = 4 * 1024 * 1024


def literals(payload, names):
    """Only selected literal assignments; ignore imports, calls and functions."""
    values = {}
    for node in ast.parse(payload).body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            name = node.targets[0].id
            if name in names:
                if name in values:
                    raise ValueError("Duplicate firmware source field: " + name)
                values[name] = ast.literal_eval(node.value)
    if set(values) != set(names):
        raise ValueError("Missing firmware source fields")
    return values


def compile_records(folder):
    """Import the two inspected layouts and the separate software reference CSV."""
    meta = json.loads((folder / "metadata.json").read_text())
    if meta["repository"] != REPOSITORY or meta["commit"] != COMMIT:
        raise ValueError("Firmware layout revision has not been reviewed")

    def read(path):
        data = (folder / path).read_bytes()
        if hashlib.sha256(data).hexdigest() != meta["hashes"][path]:
            raise ValueError("Firmware source integrity failure: " + path)
        return data

    def origin(path):
        return {"repository": REPOSITORY, "commit": COMMIT, "path": path,
                "url": f"https://github.com/{REPOSITORY}/blob/{COMMIT}/{path}",
                "sha256": meta["hashes"][path], "license": "BSD-2-Clause"}

    shared_path = "lib/modules/simosshared.py"
    shared = literals(read(shared_path), ("software_version_location_simos", "box_code_location_simos",
                                        "checksum_block_location", "block_name_to_int"))
    records = []
    for family, (prefix, label) in FAMILIES.items():
        path = f"lib/modules/{family}.py"
        fields = (f"base_addresses_{prefix}", f"block_lengths_{prefix}", f"{prefix}_binfile_offsets",
                  f"{prefix}_binfile_size", f"{prefix}_project_name", f"block_names_frf_{prefix}")
        values = literals(read(path), fields)
        base, lengths, offsets, size, project, frf = (values[name] for name in fields)
        if type(size) is not int or not 0 < size <= MAX_FILE or not isinstance(project, str):
            raise ValueError("Invalid inspected firmware layout")
        blocks = []
        for number in range(1, 6):
            block = {"number": number, "name": next(k for k, v in shared["block_name_to_int"].items() if v == number),
                     "base_address": base[number], "length": lengths[number], "bin_offset": offsets[number],
                     "software_version_range": shared["software_version_location_simos"][number],
                     "box_code_range": shared["box_code_location_simos"][number], "container_name": frf[number],
                     "crc_headers": [{"offset": shared["checksum_block_location"][number], "base_address": base[number]}]}
            if number == 1:
                block["crc_headers"].append({"offset": shared["checksum_block_location"][6], "base_address": base[6]})
            if any(type(block[k]) is not int or block[k] < 0 for k in ("base_address", "length", "bin_offset")) or block["length"] <= 0 or block["bin_offset"] + block["length"] > size:
                raise ValueError("Firmware block exceeds inspected container")
            blocks.append(block)
        definition = {"family": family, "label": label, "project_prefix": project, "full_binary_size": size, "blocks": blocks,
                      "applicability": "User-selected source layout only; project prefix/size do not establish engine, vehicle, ECU or software compatibility",
                      "crc": {"polynomial": "04C11DB7", "initial": 0, "xor_out": 0, "reflected": False, "range_end": "inclusive"},
                      "ecm3": {"checksum_offset": 0x400, "asw1_tables": [0x520, 0x540], "range_end": "exclusive", "cached_alias_delta": 0x20000000},
                      "auto_execute": False, "programming_supported": False}
        records.append({"kind": "ecu_firmware_layout", "scope": "VAG:" + label, "key": family,
                        "definition": definition, "provenance": {**origin(path), "related_sources": [origin(shared_path), origin("lib/checksum.py")]},
                        "vehicle_verified": False})
    path = "data/box_codes.csv"
    for line, row in enumerate(csv.DictReader(io.StringIO(read(path).decode("utf-8-sig"))), 2):
        try:
            start, end = int(row["ecm3_address_start"]), int(row["ecm3_address_end"])
            issue = None if 0 <= start < end <= MAX_FILE and not start % 4 and not end % 4 else "invalid_or_unreviewed_address_range"
        except (ValueError, KeyError):
            start = end = None
            issue = "noninteger_or_missing_address_range"
        records.append({"kind": "ecu_calibration_reference", "scope": "VAG:source_market_unknown",
                        "key": f"{row['box_code']}:{row['box_version']}:{line}",
                        "definition": {"source_fields": row, "ecm3_offsets": [start, end], "address_issue": issue,
                                       "fitment_verified": False, "vehicle_year": None, "market": None,
                                       "limits": "Software/box-code source claims only; allowed_boxcodes is retained as text, not permission or verified interchangeability"},
                        "provenance": {**origin(path), "line": line}, "vehicle_verified": False})
    return records


def load_profile(root, family):
    if family not in FAMILIES:
        raise ValueError("Choose an inspected Simos family")
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT definition FROM records WHERE kind=? AND key=?", ("ecu_firmware_layout", family)).fetchall()
    if len(rows) != 1:
        raise ValueError("Build the inspected firmware reference index first")
    return json.loads(rows[0][0])


def _table():
    table = []
    for byte in range(256):
        remainder = byte << 24
        for _ in range(8):
            remainder = ((remainder << 1) ^ (0x04C11DB7 if remainder & 0x80000000 else 0)) & 0xFFFFFFFF
        table.append(remainder)
    return table


CRC_TABLE = _table()


def crc32_simos(parts):
    """Non-reflected CRC over ordered chunks, initial/xor-out both zero."""
    crc = 0
    for part in parts:
        for byte in part:
            crc = ((crc << 8) & 0xFFFFFFFF) ^ CRC_TABLE[(crc >> 24) ^ byte]
    return crc


def _u32(data, offset):
    if not 0 <= offset <= len(data) - 4:
        raise ValueError("Truncated firmware metadata")
    return struct.unpack_from("<I", data, offset)[0]


def crc_header(data, offset, base_address):
    if not 0 <= offset <= len(data) - 12:
        raise ValueError("Truncated Simos checksum header")
    initial, stored, count = _u32(data, offset), _u32(data, offset + 4), data[offset + 8]
    if initial != 0:
        return {"status": "unsupported_initial_crc_value", "header_offset": offset, "initial_value": initial}
    if not 1 <= count <= 16 or offset + 12 + count * 8 > len(data):
        raise ValueError("Invalid Simos checksum area count")
    ranges = []
    for i in range(count):
        start = _u32(data, offset + 12 + i * 8) - base_address
        end = _u32(data, offset + 16 + i * 8) - base_address
        if not 0 <= start <= end < len(data):
            raise ValueError("Simos checksum addresses outside the supplied block")
        ranges.append([start, end])
    actual = crc32_simos(memoryview(data)[start:end + 1] for start, end in ranges)
    return {"status": "valid" if actual == stored else "mismatch", "header_offset": offset,
            "stored": f"{stored:08X}", "calculated": f"{actual:08X}", "ranges": ranges,
            "range_end": "inclusive", "bytes_checked": sum(end - start + 1 for start, end in ranges)}


def _ascii(data, area):
    start, end = area
    raw = data[start:end]
    return {"raw_hex": raw.hex().upper(), "text": raw.decode("ascii") if raw and all(32 <= c <= 126 for c in raw) else None}


def ecm3(cal, asw1, base_address, csv_candidates=()):
    """Honor source ASW-table selection; reject conflicting CSV references."""
    location = 0x400
    if len(cal) < location + 64:
        raise ValueError("Truncated ECM3 header")
    count = _u32(cal, location + 16)
    if not 1 <= count <= 16:
        raise ValueError("Invalid ECM3 area count")

    def areas(data, offset):
        ranges = []
        for i in range(count):
            pair = []
            for j in range(2):
                value = _u32(data, offset + i * 8 + j * 4) - base_address
                if value < 0:
                    value += 0x20000000
                pair.append(value)
            ranges.append(pair)
        return ranges

    candidates = []
    used_csv = []
    if _u32(cal, location + 24):
        candidates.append(("cal_header", areas(cal, location + 24)))
    elif asw1 is not None:
        ranges = areas(asw1, 0x520)
        offset = 0x520
        # The pinned source starts with the normal table and falls back to
        # the early table only when its first adjusted offset stays negative.
        # Try the fallback once, rather than reproducing upstream recursion.
        if ranges[0][0] < 0:
            ranges, offset = areas(asw1, 0x540), 0x540
        candidates.append((f"asw1_{offset:X}", ranges))
    else:
        # The upstream CSV describes one start/end range. Never fill additional
        # areas or use a different part/version when an exact match is absent.
        for item in csv_candidates:
            start, end = item["definition"]["ecm3_offsets"]
            if count == 1 and item["definition"]["address_issue"] is None and 0 <= start < end <= len(cal):
                candidates.append(("exact_box_and_cal_version_source_csv", [[start, end]]))
                used_csv.append(item["provenance"])
    if not candidates:
        return {"status": "addresses_not_established", "requires": "Matching ASW1 or exact box-code/cal-version reference"}
    unique = {json.dumps(ranges) for _, ranges in candidates}
    if len(unique) != 1:
        return {"status": "ambiguous_address_tables", "candidates": [{"source": name, "ranges": ranges} for name, ranges in candidates]}
    ranges = candidates[0][1]
    if any(not 0 <= start < end <= len(cal) or start % 4 or end % 4 for start, end in ranges):
        raise ValueError("ECM3 addresses outside CAL or not word aligned")
    calculated = (_u32(cal, location + 8) << 32) | _u32(cal, location + 12)
    for start, end in ranges:
        calculated += sum(v[0] for v in struct.iter_unpack("<I", memoryview(cal)[start:end]))
    if calculated > 0xFFFFFFFFFFFFFFFF:
        return {"status": "unsupported_64bit_overflow", "ranges": ranges}
    # Preserve the inspected source's legacy selector, without claiming it is
    # a complete discriminator for every Simos software revision.
    stored_location = location + 56 if cal[location + 56] else location
    stored = (_u32(cal, stored_location) << 32) | _u32(cal, stored_location + 4)
    return {"status": "valid" if stored == calculated else "mismatch", "stored": f"{stored:016X}",
            "calculated": f"{calculated:016X}", "stored_offset": stored_location, "ranges": ranges,
            "range_end": "exclusive", "address_sources": [name for name, _ in candidates],
            "source_references": used_csv}


def inspect_binary(profile, data, input_format="full", csv_candidates=()):
    if input_format not in FORMATS or not isinstance(data, bytes):
        raise ValueError("Expected an inspected firmware format and binary bytes")
    layout = profile["definition"]
    selected = [b for b in layout["blocks"] if input_format == "full" or b["name"] == input_format]
    expected_length = layout["full_binary_size"] if input_format == "full" else selected[0]["length"]
    if len(data) != expected_length:
        raise ValueError("Firmware size does not match the selected source layout/format")
    blocks, results = {}, []
    for block in selected:
        start = block["bin_offset"] if input_format == "full" else 0
        binary = data[start:start + block["length"]]
        blocks[block["name"]] = binary
        version = _ascii(binary, block["software_version_range"])
        result = {"name": block["name"], "number": block["number"], "bytes": len(binary),
                  "sha256": hashlib.sha256(binary).hexdigest(), "software_version": version,
                  "source_project_prefix_matches": bool(version["text"] and version["text"].startswith(layout["project_prefix"])),
                  "box_code": _ascii(binary, block["box_code_range"]), "crc_checks": []}
        for header in block["crc_headers"]:
            try:
                result["crc_checks"].append(crc_header(binary, header["offset"], header["base_address"]))
            except ValueError as error:
                result["crc_checks"].append({"status": "invalid_header", "reason": str(error), "header_offset": header["offset"]})
        results.append(result)
    monitor = {"status": "not_included"}
    if "CAL" in blocks:
        cal_layout = next(b for b in selected if b["name"] == "CAL")
        try:
            monitor = ecm3(blocks["CAL"], blocks.get("ASW1"), cal_layout["base_address"], csv_candidates)
        except ValueError as error:
            monitor = {"status": "invalid_header", "reason": str(error)}
    checks_passed = all(r["source_project_prefix_matches"] and all(c["status"] == "valid" for c in r["crc_checks"]) for r in results)
    checks_passed = checks_passed and monitor["status"] in ("valid", "not_included")
    return {"family": layout["family"], "input_format": input_format, "bytes": len(data),
            "sha256": hashlib.sha256(data).hexdigest(), "blocks": results, "ecm3": monitor,
            "all_supported_checks_passed": checks_passed, "provenance": profile["provenance"],
            "ecu_compatibility": "unknown", "manufacturer_signature_verified": False, "programming_supported": False,
            "limits": ["Source layout/checksums only; not a vehicle or ECU compatibility decision",
                       "SBOOT, padding and bytes outside checksum ranges are not validated",
                       "No signature validation, patching, encryption, ECU connection or flash operation"]}


def _read_input(root, file_name):
    if not isinstance(file_name, str) or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,127}", file_name):
        raise ValueError("Expected a basename in the server-owned firmware-inputs directory")
    if os.open not in os.supports_dir_fd or not hasattr(os, "O_NOFOLLOW"):
        raise ValueError("Artifact inspection requires directory-relative no-follow file access")
    directory = os.open(root / "firmware-inputs", os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        descriptor = os.open(file_name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=directory)
    finally:
        os.close(directory)
    with os.fdopen(descriptor, "rb") as file:
        info = os.fstat(file.fileno())
        if not stat.S_ISREG(info.st_mode) or not 0 < info.st_size <= MAX_FILE:
            raise ValueError("Expected a regular firmware file of at most 4 MiB")
        payload = file.read(MAX_FILE + 1)
    if len(payload) > MAX_FILE:
        raise ValueError("Firmware input exceeds limit")
    return payload


def inspect_artifact(root, family, file_name=None, input_format="full"):
    profile = load_profile(root, family)
    if input_format not in FORMATS:
        raise ValueError("Unsupported firmware input format")
    if file_name is None:
        return {"profile": profile, "file_inspected": False, "programming_supported": False}
    data = _read_input(root, file_name)
    candidates = []
    # CSV fallback is for CAL-only files. Full containers use their own ASW.
    if input_format == "CAL":
        block = next(b for b in profile["definition"]["blocks"] if b["name"] == "CAL")
        version = _ascii(data, block["software_version_range"])["text"]
        box = _ascii(data, block["box_code_range"])["text"]
        if version and box:
            with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
                candidates = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind=? AND json_extract(definition,'$.definition.source_fields.cal_version')=? AND json_extract(definition,'$.definition.source_fields.box_code')=?", ("ecu_calibration_reference", version, box))]
    return {"file_name": file_name, **inspect_binary(profile, data, input_format, candidates)}


if __name__ == "__main__":
    import argparse
    from .catalog import DEFAULT_ROOT
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("family", choices=FAMILIES)
    parser.add_argument("file_name", nargs="?")
    parser.add_argument("--input-format", choices=FORMATS, default="full")
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(inspect_artifact(args.root, args.family, args.file_name, args.input_format), indent=2))
