"""Offline KW1281 measuring-block formats from a pinned MIT reference.

Format IDs describe arithmetic/units, not named sensors or ECU applicability.
The caller supplies an already separated ECU block, without echo/complement
bytes. No K-line initialization, polling, coding or programming is performed.
"""
import argparse
from datetime import date
import hashlib
import json
from pathlib import Path
import re

from . import catalog, expressions

REPOSITORY = "gmenounos/kw1281test"
COMMIT = "ca284f0771e087ee6453637be4009a9e0336ed70"
POLICY = "kw1281_value_formats_v1"
FILES = {
    "Blocks/SensorValue.cs": "1f87531747720c850be88d4812196cc28b895dc6a5c6409b2b6ac8d1af5f4b36",
    "Blocks/Block.cs": "125b97931eef6ea74b4e454abb92e35326044e84b4c6d9282d8be4a39fe64ac0",
    "Blocks/GroupReadResponseBlock.cs": "a800e3c1ce69831e90828a3f6e44a7f3649a0ea00c4d6faadda4700c92554bd0",
    "BlockTitle.cs": "60ffa96f44ba6d71e9ff6ab22d02ce2134973336ee10c8a73b65f2ded0ec8cf2",
    "KW1281Dialog.cs": "45b1eab26804325d317bbf8adf0e77741cca5ca735d6245c4f0be3103f66154b",
    "KwpCommon.cs": "3840d194171bd49a927bc9e2ccd3e34bfdc557c286ca563d620ba8e1cc42c01d",
    "Tests/SensorValueTests.cs": "61b5c22807c1451359ce8f08135a8324184dd4cd2bd2e73712417b0f9077149b",
    "LICENSE.txt": "6643da0f8a3756988ad9505e8ad972376bc4a86acc570bdee6eb9cd0ad6a90cf",
    "README.md": "4115ee3a2562b9ffaa95d93a5a094b8098afa707635513bcce19b3b49c082c3a"
}
SENSOR_FILE = "Blocks/SensorValue.cs"
DISPLAY_IDS = {10, 16, 17, 29, 44, 63, 107, 127, 142, 161, 163}
SPECIAL_IDS = {4, 27, 32, 33, 50, 61, 164}
LIMITS = ("Source-format interpretation only, not a named sensor or US vehicle/engine/ECU "
          "binding. The block does not echo the group or controller address; supplied "
          "association is unverified. Byte complements, echo, initialization, timing and "
          "multi-block sequence are not validated by this offline decoder. Source display "
          "precision is retained as metadata; numeric values are unrounded. No health, "
          "physical adapter, coding, actuator or programming verdict follows.")


def snapshot(root):
    folder = root / "references" / REPOSITORY.replace("/", "--")
    if folder.is_symlink():
        raise ValueError("Invalid KW1281 reference folder")
    if not folder.exists():
        return None
    output = {}
    for name, expected in FILES.items():
        path = folder / name
        if (any(p.is_symlink() for p in path.parents) or path.is_symlink()
                or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024):
            raise ValueError("Missing or invalid KW1281 source evidence")
        data = path.read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError("KW1281 source evidence integrity failure")
        output[name] = data
    return output


def provenance(name, line=None):
    return {"repository": REPOSITORY, "commit": COMMIT, "path": name, "line": line,
            "url": f"https://github.com/{REPOSITORY}/blob/{COMMIT}/{name}" + (f"#L{line}" if line else ""),
            "sha256": FILES[name], "license": "MIT", "license_sha256": FILES["LICENSE.txt"]}


def formats(payload):
    """Extract switch arms as data; unsupported expressions cannot be evaluated."""
    rules = {}
    for number, line in enumerate(payload.decode("utf-8-sig").splitlines(), 1):
        match = re.fullmatch(r"\s*((?:\d+)(?: or \d+)*) => (.+)", line)
        if match is None:
            continue
        rendered = re.match(r'\$"\{([^{}]+)\}([^"{}]*)",', match[2])
        expression = precision = unit = None
        if rendered:
            expression, unit = rendered.groups()
            precision_match = re.search(r":(F[0-9]+)$", expression)
            if precision_match:
                precision = precision_match[1]
                expression = expression[:precision_match.start()]
            unit = json.loads('"' + unit.strip() + '"')
        for key in map(int, match[1].split(" or ")):
            if not 0 <= key <= 255 or key in rules:
                raise ValueError("Invalid or duplicate KW1281 format ID")
            rules[key] = {"format_id": key, "source_line": number, "source_switch_arm": match[2],
                          "source_expression": expression, "source_display_format": precision,
                          "source_unit": unit, "numeric": key not in DISPLAY_IDS,
                          "parameter_identity": None, "healthy_reference": None}
            if key not in DISPLAY_IDS | SPECIAL_IDS:
                # A schema/grammar drift fails at import, not during a read.
                numeric(expression, 1, 1)
    return rules


def numeric(expression, a, b):
    if not isinstance(expression, str) or len(expression) > 256:
        raise ValueError("Unsupported KW1281 expression")
    word = a * 256 + b
    values = {"A": a, "B": b, "U16": word, "S16": word - 65536 if word >= 32768 else word}
    substituted = expression.replace("S8(B)", str(b - 256 if b >= 128 else b))
    substituted = re.sub(r"\b(?:S16|U16|A|B)\b", lambda m: "(" + str(values[m[0]]) + ")", substituted)
    if re.search(r"[A-Za-z_]", substituted):
        raise ValueError("Unsupported KW1281 expression name")
    return expressions.evaluate(substituted, 0)


def value(rule, a, b):
    key = rule["format_id"]
    result = {"format_id": key, "A": a, "B": b, "value": None, "source_unit": rule["source_unit"],
              "display_value": None, "parameter_identity": None, "healthy_assessment": None,
              "status": "source_format_candidate", "source_display_format": rule["source_display_format"]}
    if key in (4, 27):
        phase = ("ATDC" if b > 127 else "BTDC") if key == 4 else ("ATDC" if b < 128 else "BTDC")
        result.update(value=abs(b - (127 if key == 4 else 128)) * 0.01 * a,
                      source_unit="°" + phase, crank_phase=phase)
    elif key == 32:
        result.update(value=b - 256 if b > 128 else b,
                      source_caveat="Literal source threshold is B>128; B=128 stays +128. Do not substitute signed8 semantics.")
    elif key == 33:
        result["value"] = 100.0 * b if a == 0 else 100.0 * b / a
    elif key == 50:
        result["value"] = (b - 128) / (0.01 * a) if a else (b - 128) / 0.01
    elif key == 61:
        numerator = b - 128
        # C# integer division truncates toward zero; replacing it with float
        # division would silently change the pinned source interpretation.
        result["value"] = numerator if a == 0 else (-1 if numerator < 0 else 1) * (abs(numerator) // a)
        result["source_caveat"] = "Literal source integer division, truncated toward zero"
    elif key == 164:
        result["value"] = b - 100 if 100 < b <= 200 else b
    elif key in (10, 29):
        result["display_value"] = ("Cold" if b == 0 else "Warm") if key == 10 else ("Map 1" if b < a else "Map 2")
    elif key in (16, 161):
        result.update(display_value=f"{a:08b} {b:08b}", bitfields=[f"{a:08b}", f"{b:08b}"])
    elif key in (17, 63, 142):
        result.update(display_value=chr(a) + chr(b), character_codes=[a, b])
        if key == 63:
            result["source_caveat"] = "Source appends a question mark to this character format"
    elif key in (44, 163):
        result.update(display_value=f"{a:02d}:{b:02d}", source_caveat="Formatted byte pair; not validated as a time")
    elif key == 107:
        result["display_value"] = f"{a:02X} {b:02X}"
    elif key == 127:
        year, month, day = 2000 + (b & 127), ((a & 7) << 1) | (b >> 7), a >> 3
        try:
            date(year, month, day)
            valid = True
        except ValueError:
            valid = False
        result.update(display_value=f"{year:04d}.{month:02d}.{day:02d}",
                      date_components={"year": year, "month": month, "day": day}, valid_calendar_date=valid)
    else:
        result["value"] = numeric(rule["source_expression"], a, b)
    return result


def interface_record():
    return {"kind": "kw1281_interface_reference", "scope": "legacy_VAG_KW1281", "key": "KW1281-K-line",
            "definition": {"protocol": "KW1281", "module_scope_claim": "Older VW/Audi modules speaking KW1281; source README names MKIV Golf/Jetta/Beetle/Passat cluster/comfort workflows",
                           "US_model_year_engine_ECU_fitment": None,
                           "interface_requirement": "Raw K-line interface with 5-baud wakeup, keyword handling, echo separation and per-byte complement acknowledgments; source uses dumb serial/USB KKL or legacy Ross-Tech VCP",
                           "ELM_ASCII_driver_implemented": False, "generic_ELM_compatibility": "not_established",
                           "current_helper_acquisition_driver": None, "physical_tests_here": 0,
                           "format_ids_do_not_identify_group_sensors": True, "group_zero_layout": "Separate raw-data path; not a triple-format group",
                           "writes_implemented_here": False, "limits": LIMITS},
            "provenance": provenance("README.md"), "vehicle_verified": False}


def group_claim_record():
    # Reviewed comment + named regression test, not inferred from the unit.
    return {"kind": "kw1281_group_signal_claim", "scope": "1C0907379M", "key": "1C0907379M-group-005-format-083",
            "definition": {"source_reported_module_part_number": "1C0907379M", "module_label": "ESP",
                           "group_number": 5, "format_id": 83, "parameter_label_claim": "brake pressure",
                           "cell_index": None, "controller_address": None, "US_vehicle_year_engine_fitment": None,
                           "source_test_method": "EspBrakePressureFormula83IsSigned16BitHundredths",
                           "source_test_examples": [{"A": 0, "B": 66, "value": 0.66, "source_unit": "bar"},
                                                    {"A": 255, "B": 246, "value": -0.1, "source_unit": "bar"}],
                           "evidence_status": "source_comment_and_regression_test_only",
                           "metric_cell_binding_established": False, "physical_tests_here": 0,
                           "limits": "The upstream test names ESP part 1C0907379M and group 5 but gives no cell index, model year, market, engine or session capture. It cannot label arbitrary format-83 cells or establish current installed ECU identity. No live read, health or programming claim."},
            "provenance": provenance("Tests/SensorValueTests.cs"), "vehicle_verified": False}


def records(root):
    source = snapshot(root)
    if source is None:
        return
    yield interface_record()
    yield group_claim_record()
    implementation_sha256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    for key, rule in sorted(formats(source[SENSOR_FILE]).items()):
        yield {"kind": "kw1281_value_format_reference", "scope": "legacy_VAG_KW1281", "key": f"KW1281-format-{key:03d}",
               "definition": {**rule, "review_policy": POLICY, "implementation_sha256": implementation_sha256,
                              "scope": "Format type and unit only; no group/cell/engine/ECU sensor label binding", "limits": LIMITS},
               "provenance": provenance(SENSOR_FILE, rule["source_line"]), "vehicle_verified": False}


def decode_block(root, block_hex, group_number, controller_address, expected_counter=None):
    if type(group_number) is not int or not 1 <= group_number <= 255:
        raise ValueError("Expected measuring group 1..255; group zero has a different raw layout")
    if type(controller_address) is not int or not 1 <= controller_address <= 127:
        raise ValueError("Expected supplied controller address 1..127")
    if expected_counter is not None and (type(expected_counter) is not int or not 0 <= expected_counter <= 255):
        raise ValueError("Expected block counter 0..255")
    if (not isinstance(block_hex, str) or len(block_hex) > 2048
            or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}\s*)+", block_hex)):
        raise ValueError("Expected bounded separated ECU block hex")
    raw = bytes.fromhex(block_hex)
    if not 4 <= len(raw) <= 256 or raw[0] < 3 or len(raw) != raw[0] + 1 or raw[-1] != 3:
        raise ValueError("KW1281 block length or terminator mismatch")
    if expected_counter is not None and raw[1] != expected_counter:
        raise ValueError("KW1281 block counter mismatch")
    source = snapshot(root)
    if source is None:
        raise ValueError("KW1281 reference unavailable")
    rules = formats(source[SENSOR_FILE])
    result = {"protocol": "KW1281", "group_number_claim": group_number, "controller_address_claim": controller_address,
              "block_hex": raw.hex().upper(), "counter": raw[1], "counter_checked": expected_counter is not None,
              "block_title": raw[2], "values": [], "vehicle_fitment_verified": False,
              "observation_origin": "supplied_unverified", "association_verified": False,
              "decoder": {"policy": POLICY, "implementation_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                          "arithmetic_sha256": hashlib.sha256(Path(expressions.__file__).read_bytes()).hexdigest()},
              "provenance": provenance(SENSOR_FILE), "framing_provenance": provenance("KW1281Dialog.cs"),
              "healthy_assessment": None, "limits": LIMITS}
    body = raw[3:-1]
    if raw[2] in (9, 10):
        if body:
            raise ValueError("Unexpected KW1281 ACK/NAK body")
        return {**result, "status": "negative_acknowledgment" if raw[2] == 10 else "acknowledgment_without_measurements"}
    if raw[2] != 0xE7:
        return {**result, "status": "unsupported_block_title", "uninterpreted_body_hex": body.hex().upper()}
    if len(body) % 3:
        raise ValueError("KW1281 measuring block body must contain complete triples")
    for i in range(0, len(body), 3):
        key, a, b = body[i:i+3]
        if key in rules:
            decoded = value(rules[key], a, b)
        else:
            decoded = {"format_id": key, "A": a, "B": b, "value": None,
                       "status": "unknown_source_format", "parameter_identity": None, "healthy_assessment": None}
        result["values"].append({"cell_index": i // 3, "raw_hex": body[i:i+3].hex().upper(), **decoded})
    return {**result, "status": "source_format_candidates" if body else "empty_measuring_block"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("group_number", type=int)
    parser.add_argument("controller_address", type=int)
    parser.add_argument("block_hex")
    parser.add_argument("--expected-counter", type=int)
    print(json.dumps(decode_block(**vars(parser.parse_args())), indent=2))
