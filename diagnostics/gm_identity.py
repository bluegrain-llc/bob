"""GM OS-ID source references and supplied VPW property-message decoding.

Only literal switch cases are resolved. No C# execution, OS-number heuristics,
security algorithm, kernel upload, bus operation or programming is included.
"""
from collections import Counter
from contextlib import closing
import hashlib
import json
import re
import sqlite3

from . import catalog

REPOSITORY = "PcmHammer/PcmHammer"
PATH = "Apps/PcmLibrary/Misc/PcmInfo.cs"
PROPERTIES = {"os_id": 0x0A, "hardware_id": 0x04, "calibration_id": 0x08, "engine_calibration_id": 0x0B}
PROPERTY_SOURCES = {
    "Apps/PcmLibrary/Messages/Protocol.Properties.cs": "467f7011d86cab8189bf2b9da8538f0fae622284b296153db52c9f77200be978",
    "Apps/PcmLibrary/Messages/BlockId.cs": "8d56cd54edc2427380d4f650c3b02cef201b17c3640646d07dc098652ac7542a",
    "Apps/PcmLibrary/Messages/VPW.cs": "5db322512f4334d5513f1d9a46ce62b82b88c173ad120b2bd069a0ed9cee513a",
    "Apps/PcmLibrary/Vehicle.Properties.cs": "b197adb9b1fa02df17c3cc6e5afed012e09a0262f9a58bf259b0f5d198c33abd",
}
TOKEN = re.compile(r'//[^\n]*|/\*[\s\S]*?\*/|"(?:\\.|[^"\\])*"|\x27(?:\\.|[^\x27\\])*\x27|0[xX][0-9A-Fa-f]+|\d+|[A-Za-z_]\w*|\S')


def parse_os_cases(payload):
    text = payload.decode("utf-8-sig")
    tokens = [m for m in TOKEN.finditer(text) if not m.group().startswith(("//", "/*"))]
    words = [m.group() for m in tokens]
    starts = [i + 5 for i in range(len(words) - 4) if words[i:i + 5] == ["switch", "(", "osid", ")", "{"]]
    if len(starts) != 1:
        raise ValueError("Expected exactly one switch(osid)")
    start, depth, labels = starts[0], 1, []
    for i in range(start, len(words)):
        if depth == 1 and words[i] in ("case", "default"):
            if words[i] == "case":
                if i + 2 >= len(words) or not re.fullmatch(r"\d+", words[i + 1]) or words[i + 2] != ":":
                    raise ValueError("Nonliteral top-level OS case")
                labels.append((i, i + 3, int(words[i + 1])))
            else:
                if words[i + 1] != ":":
                    raise ValueError("Malformed default case")
                labels.append((i, i + 2, None))
        depth += (words[i] == "{") - (words[i] == "}")
        if depth == 0:
            end = i
            break
    else:
        raise ValueError("Unclosed OS switch")
    records, pending, seen = [], [], set()
    for index, (label_start, body_start, osid) in enumerate(labels):
        if osid is not None:
            if not 0 < osid <= 0xFFFFFFFF or osid in seen:
                raise ValueError("Invalid or duplicate OS case")
            seen.add(osid)
            pending.append((osid, text.count("\n", 0, tokens[label_start].start()) + 1))
        next_start = labels[index + 1][0] if index + 1 < len(labels) else end
        body = words[body_start:next_start]
        if not body:
            continue
        family, fields, issues = None, {}, []
        cursor = 0
        while cursor < len(body):
            rest = body[cursor:]
            if len(rest) >= 7 and rest[:4] == ["PCMInfo", "(", "PcmType", "."] and rest[5:7] == [")", ";"] and re.fullmatch(r"[A-Za-z_]\w*", rest[4]):
                if family is not None:
                    issues.append("multiple_controller_initializers")
                family = rest[4]
                cursor += 7
            elif len(rest) >= 6 and rest[:2] == ["this", "."] and rest[3] == "=" and rest[5] == ";":
                value = rest[4]
                if re.fullmatch(r"\d+|0[xX][0-9A-Fa-f]+", value):
                    value = int(value, 16 if value.lower().startswith("0x") else 10)
                elif value in ("true", "false"):
                    value = value == "true"
                elif value.startswith('"'):
                    try:
                        value = json.loads(value)
                    except ValueError:
                        issues.append("unsupported_string_escape")
                else:
                    issues.append("nonliteral_assignment")
                if rest[2] in fields:
                    issues.append("repeated_assignment_requires_review")
                fields[rest[2]] = value
                cursor += 6
            elif rest == ["break", ";"]:
                cursor += 2
            else:
                issues.append("source_control_flow_requires_review")
                break
        if not family or body[-2:] != ["break", ";"] or osid is None:
            issues.append("literal_mapping_not_established")
        if issues:
            family = None
        description = fields.get("Description")
        service = fields.get("ServiceNumber")
        service_in_description = re.search(r"Service No (\d+)", description) if isinstance(description, str) else None
        described_service = int(service_in_description.group(1)) if service_in_description else None
        if service is not None and described_service is not None and service != described_service:
            issues.append("source_description_and_service_number_disagree")
        if family == "Undefined":
            issues.append("source_explicitly_undefined_controller")
        source_body = text[tokens[body_start].start():tokens[next_start].start()]
        for number, line in pending:
            records.append({"os_id": str(number), "controller_family": family,
                            "mapping_status": "literal_source_mapping" if family is not None else "source_control_flow_requires_review",
                            "source_description": description, "source_service_number_claim": service,
                            "description_service_number_claim": described_service, "issues": sorted(set(issues)),
                            "source_line": line, "source_case_body": source_body,
                            "upstream_number_heuristics_applied": False,
                            "limits": "Exact source OS case only. Service numbers/descriptions are code claims, not measured hardware or engine/year fitment. Not firmware interchangeability, logger compatibility or programming permission."})
        pending = []
    return records


def compile_records(folder):
    meta = json.loads((folder / "metadata.json").read_text())
    if meta["repository"] != REPOSITORY or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"]):
        raise ValueError("Invalid GM source snapshot")
    payload = (folder / PATH).read_bytes()
    digest = hashlib.sha256(payload).hexdigest()
    if digest != meta["hashes"][PATH]:
        raise ValueError("GM OS source integrity failure")
    counts, result = Counter(), []
    for item in parse_os_cases(payload):
        counts[item["controller_family"] or "unresolved"] += 1
        result.append({"kind": "gm_os_controller_reference", "scope": "GM:" + (item["controller_family"] or "unresolved"),
                       "key": item["os_id"], "definition": item, "vehicle_verified": False,
                       "provenance": {"repository": REPOSITORY, "commit": meta["commit"], "path": PATH,
                                      "url": f"https://github.com/{REPOSITORY}/blob/{meta['commit']}/{PATH}",
                                      "sha256": digest, "line": item["source_line"], "license": "GPL-3.0-only"}})
    catalog.save(folder / "os-controller-summary.json", {"cases": len(result), "counts_by_controller": dict(counts),
                 "code_heuristics_executed": False, "catalog_ready_added": 0})
    if (folder / next(iter(PROPERTY_SOURCES))).exists():
        provenance = []
        for path, reviewed_hash in PROPERTY_SOURCES.items():
            digest = hashlib.sha256((folder / path).read_bytes()).hexdigest()
            if digest != reviewed_hash or digest != meta["hashes"][path]:
                raise ValueError("Reviewed GM property source changed; inspect before enabling layouts")
            provenance.append({"repository": REPOSITORY, "commit": meta["commit"], "path": path,
                               "url": f"https://github.com/{REPOSITORY}/blob/{meta['commit']}/{path}",
                               "sha256": digest, "license": "GPL-3.0-only"})
        for property in PROPERTIES:
            result.append({"kind": "gm_identity_property_reference", "scope": "GM:VPW:P01_P59_label_convention", "key": property,
                           "definition": {"property": property, "read_request": request(property),
                                          "response_prefix_without_crc": f"6CF0107C{PROPERTIES[property]:02X}",
                                          "value_bytes": [3, 4], "byte_order": "big", "source_evidence": provenance,
                                          "fallback_scope": "Source retries 3C0B only after 3C0A returns FFFFFFFF; block labels vary on other controller families",
                                          "hardware_id_limit": "The source warns hardware ID is a software variable and may not represent the actual hardware"},
                           "provenance": provenance[0], "vehicle_verified": False})
    return result


def request(property):
    if property not in PROPERTIES:
        raise ValueError("Unknown GM property")
    return {"bus": "J1850_VPW", "transmit_header": "6C10F0", "message_without_crc": f"6C10F03C{PROPERTIES[property]:02X}",
            "property": property, "block_id": PROPERTIES[property], "auto_execute": False,
            "limits": "P01/P59 block-label convention; other controllers can reuse IDs. Request CRC is supplied by the interface. Explicit TCP ELM read_gm_property requires detected VPW protocol 2 and verifies reply CRC; physical hardware remains unverified."}


def decode_property(response_without_crc, property):
    request(property)
    if not isinstance(response_without_crc, str) or len(response_without_crc) > 128:
        raise ValueError("Expected one short GM property response without CRC")
    raw = bytes.fromhex(response_without_crc)
    prefix = bytes.fromhex(f"6CF0107C{PROPERTIES[property]:02X}")
    if not raw.startswith(prefix) or len(raw) not in (8, 9):
        raise ValueError("GM property response header, block echo or 24/32-bit length disagrees")
    value = int.from_bytes(raw[5:], "big")
    return {"property": property, "block_id": PROPERTIES[property], "value": value, "value_hex": raw[5:].hex().upper(),
            "data_bytes": len(raw) - 5, "crc_checked_here": False, "measured_hardware_identity_established": False}


def j1850_crc(data):
    """CRC-8/SAE-J1850, independently implemented from AUTOSAR's parameters."""
    if not isinstance(data, bytes) or len(data) > 4096:
        raise ValueError("Expected bounded bytes for J1850 CRC")
    crc = 0xFF
    for value in data:
        crc ^= value
        for _ in range(8):
            crc = ((crc << 1) ^ (0x1D if crc & 0x80 else 0)) & 0xFF
    return crc ^ 0xFF


def decode_elm_capture(text, property="os_id"):
    """Decode ATH1 VPW replies with CRC present; no socket or bus is opened."""
    from .elm import MAX_REPLY, parse_response
    read_request = request(property)
    command = f"3C{PROPERTIES[property]:02X}"
    # This separate codec does not broaden the general ELM service allowlist.
    if not isinstance(text, str) or len(text.encode()) > MAX_REPLY:
        raise ValueError("Expected a bounded ELM capture")
    cleaned = "\n".join(line for line in text.replace("\r", "\n").replace(">", "\n").splitlines() if line.strip().replace(" ", "").upper() != command)
    capture = parse_response(cleaned, 2)
    for message in capture["messages"]:
        raw = bytes.fromhex(message["ecu"] + message["payload"])
        if j1850_crc(raw) != int(message["checksum_byte"], 16):
            raise ValueError("GM VPW response CRC disagrees")
        if message["ecu"] != "6CF010":
            raise ValueError("Unexpected GM VPW response header")
        message.update(checksum_checked_by_this_module=True, checksum_valid=True)
        payload = bytes.fromhex(message["payload"])
        if payload.startswith(b"\x7F\x3C"):
            if len(payload) != 3:
                raise ValueError("Malformed GM property negative response")
            message.update(status="negative_response", negative_response_code=f"{payload[2]:02X}")
        elif payload[:2] != bytes([0x7C, PROPERTIES[property]]):
            message["status"] = "does_not_match_request"
        else:
            decoded = decode_property(raw.hex(), property)
            decoded["crc_checked_here"] = True
            message.update(status="positive_response", response_without_crc=raw.hex().upper(), decoded=decoded)
    messages = capture["messages"]
    status = messages[0]["status"] if len(messages) == 1 else "ambiguous_response" if messages else "no_data" if "NO DATA" in capture["adapter_messages"] else "no_response"
    return {"protocol": 2, "request": command, "read_request": read_request, "status": status,
            "capture": capture, "decoded": messages[0].get("decoded") if len(messages) == 1 else None,
            "response_without_crc": messages[0].get("response_without_crc") if len(messages) == 1 else None,
            "vehicle_verified": False, "physical_adapter_verified": False,
            "limits": "ATH1 VPW CRC, header and block validation only. Multiple replies remain ambiguous. A valid frame does not prove physical acquisition, controller/engine fitment or programming compatibility."}


def inspect(root, os_id=None, property="os_id", response_without_crc=None, fallback_response_without_crc=None, limit=20):
    read_request = request(property)
    if type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid limit")
    if os_id is not None and (property != "os_id" or not isinstance(os_id, str) or not re.fullmatch(r"[0-9]{1,10}", os_id) or not 0 <= int(os_id) <= 0xFFFFFFFF):
        raise ValueError("Expected a 32-bit decimal source OS ID for os_id property only")
    decoded = decode_property(response_without_crc, property) if response_without_crc is not None else None
    if decoded and os_id is not None and int(os_id) != decoded["value"]:
        raise ValueError("Supplied OS ID and response value disagree")
    value = decoded["value"] if decoded and property == "os_id" else int(os_id) if os_id is not None else None
    fallback, origin = None, "supplied_decimal_id" if os_id is not None else "decoded_3C0A_response" if value is not None else None
    if fallback_response_without_crc is not None:
        if property != "os_id" or decoded is None or decoded["value"] != 0xFFFFFFFF:
            raise ValueError("Fallback requires a supplied primary OS response containing FFFFFFFF")
        fallback = decode_property(fallback_response_without_crc, "engine_calibration_id")
        value, origin = fallback["value"], "source_3C0B_fallback_after_3C0A_FFFFFFFF"
    source_rows, logger_rows, protocol_reference = [], [], None
    if (root / "references.sqlite3").is_file():
        with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
            refs = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind=? AND key=? LIMIT 2", ("gm_identity_property_reference", property))]
            if len(refs) == 1:
                protocol_reference = refs[0]
    if value is not None and value not in (0, 0xFFFFFFFF):
        with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
            source_rows = [json.loads(r[0]) for r in db.execute("SELECT definition FROM records WHERE kind=? AND key=?", ("gm_os_controller_reference", str(value)))]
            for (raw,) in db.execute("SELECT definition FROM records WHERE kind IN ('gm_ram_logger_parameter','gm_vpw_pid_metric') ORDER BY kind,key"):
                row = json.loads(raw)
                definition = row["definition"]
                locations = [v for v in definition.get("locations", []) if v.get("os") == str(value)]
                if locations or str(value) in definition.get("source_os_ids", []):
                    logger_rows.append({"source": row, "matching_source_locations": locations,
                                        "binding_status": "exact_source_OS_filter_only", "auto_execute": False,
                                        "limits": "No acquisition or hardware fitment established. RAM references require controller-specific access and may require separately restricted kernels; no kernel integration or arbitrary memory reader exists here."})
    warnings = ["not_vehicle_verified", "OS_identity_does_not_establish_model_engine_or_metric_fitment"]
    if property == "hardware_id":
        warnings.append("hardware_ID_can_be_a_software_variable")
    if value not in (None, 0, 0xFFFFFFFF) and not source_rows:
        warnings.append("OS_ID_not_in_exact_source_case_table")
    if any(r["definition"]["controller_family"] is None for r in source_rows):
        warnings.append("source_controller_mapping_requires_review")
    if any(r["definition"]["controller_family"] == "Undefined" for r in source_rows):
        warnings.append("source_controller_explicitly_undefined")
    if any("source_description_and_service_number_disagree" in r["definition"]["issues"] for r in source_rows):
        warnings.append("source_service_number_conflict")
    if fallback is not None:
        warnings.append("engine_calibration_value_used_only_under_source_fallback_workflow")
    return {"read_request": read_request, "protocol_reference": protocol_reference, "decoded_primary": decoded, "decoded_fallback": fallback,
            "os_id": str(value) if value is not None else None, "os_id_origin": origin,
            "os_id_unavailable": value in (0, 0xFFFFFFFF) if value is not None else None,
            "fallback_read_candidate": request("engine_calibration_id") if decoded and property == "os_id" and decoded["value"] == 0xFFFFFFFF and fallback is None else None,
            "source_controller_matches": source_rows, "exact_os_logger_reference_count": len(logger_rows),
            "exact_os_logger_references": logger_rows[:limit], "logger_references_truncated": len(logger_rows) > limit,
            "live_vehicle_connection": False, "vehicle_engine_fitment_verified": False, "programming_supported": False,
            "catalog_ready": False, "warnings": warnings,
            "limits": "Source OS/controller candidates and supplied-response decoding only. Prefix/block/length checks do not validate acquisition or CRC. Hardware-ID values may be software variables. No OS-digit heuristic, kernel, security access, write or vehicle compatibility claim."}
