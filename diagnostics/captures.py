"""Retain attributed vehicle/ECU observations; never infer catalog fitment.

Operator CLI imports bounded JSON or an explicit ELM read saves one event.
Owner-scoped lookup is read-only. No network is opened by this module.
"""
import argparse
import base64
import binascii
from contextlib import closing
from datetime import datetime
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import tempfile
import uuid

from . import calibration_info, catalog, elm, elm_parameters, emission_faults, legacy_mode06, mode06, standard_obd, toyota_hybrid

MAX_INPUT = 1024 * 1024
MAX_EVENTS = 64
ORIGINS = ("user_supplied_unverified", "local_reader_unverified", "simulator")
LIMITS = "Vehicle/engine labels, timestamps and adapter description are supplied claims. Shared capture membership retains observations together; it does not verify vehicle identity, trusted measurements, engine/metric fitment, CVN authenticity, ECU update eligibility or programming support. No external request or car connection is opened by lookup."


def _preview(event):
    messages = []
    for message in event["capture"]["messages"][:4]:
        item = {k: message[k] for k in ("ecu", "status", "negative_response_code", "calibration_decode_issue", "checksum_byte", "checksum_checked_by_this_module") if k in message}
        for field in ("payload", "signal_bytes"):
            if field in message:
                item[field] = message[field][:256]
                item[field + "_truncated"] = len(message[field]) > 256
        calibration = message.get("calibration_information")
        if calibration is not None:
            item["calibration_observation"] = {k: calibration[k] for k in ("status", "pid", "reported_count", "negative_response_code") if k in calibration}
            item["calibration_observation"].update(records=calibration["records"][:4], records_truncated=len(calibration["records"]) > 4)
        if "standard_observation" in message:
            standard = message["standard_observation"]
            item["standard_observation"] = ({k: v for k, v in standard.items()
                                              if k not in ("reported_pids", "limits")} if standard is not None else None)
        if "standard_decode_issue" in message:
            item["standard_decode_issue"] = message["standard_decode_issue"]
        if "legacy_monitor_response" in message:
            monitor = message["legacy_monitor_response"]
            item.update({k: message[k] for k in ("checksum_byte", "checksum_checked_by_this_module") if k in message})
            item["legacy_monitor_response"] = ({k: v for k, v in monitor.items()
                                                if k not in ("limits", "layout_source")} if monitor is not None else None)
        if "legacy_monitor_decode_issue" in message:
            item["legacy_monitor_decode_issue"] = message["legacy_monitor_decode_issue"]
        if "can_monitor_response" in message:
            monitor = message["can_monitor_response"]
            item["can_monitor_response"] = ({k: v for k, v in monitor.items()
                                            if k not in ("limits", "records")} if monitor is not None else None)
            if monitor is not None:
                # Payload has its own bounded preview above. Paginated owner
                # inspection retains every raw record and the exact input hash.
                item["can_monitor_response"].pop("payload", None)
                item["can_monitor_response"].update(records=monitor["records"][:4],
                    record_count=len(monitor["records"]), records_truncated=len(monitor["records"]) > 4)
        if "can_monitor_decode_issue" in message:
            item["can_monitor_decode_issue"] = message["can_monitor_decode_issue"]
        if "toyota_hybrid_observation" in message:
            observation = message["toyota_hybrid_observation"]
            item["toyota_hybrid_observation"] = ({k: v for k, v in observation.items()
                                                  if k not in ("source", "limits", "application_response_hex", "remaining_page_payload_hex", "measurements")}
                                                 if observation is not None else None)
            if observation is not None:
                item["toyota_hybrid_observation"].update(
                    measurements=[{k: value[k] for k in ("id", "value", "unit")}
                                  for value in observation["measurements"]],
                    measurement_count=len(observation["measurements"]),
                    measurements_truncated=False,
                    measurement_details_omitted=["raw_hex", "source_request", "source_payload_offset", "formula"])
        if "toyota_hybrid_decode_issue" in message:
            item["toyota_hybrid_decode_issue"] = message["toyota_hybrid_decode_issue"]
        for field in ('dtc_observation', 'freeze_frame_observation'):
            if field not in message:
                continue
            observation = message[field]
            item[field] = ({k: v for k, v in observation.items() if k in (
                'status', 'fault_category', 'reported_count', 'decoded_count',
                'complete_list_in_this_application_reply', 'empty_fragment_does_not_prove_no_other_replies',
                'negative_response_code', 'pid', 'frame_number', 'frame_storage_status',
                'quantity_interpretation', 'kind', 'cause_dtc', 'reason')}
                if observation is not None else None)
            if observation is not None:
                if isinstance(observation.get('codes'), list):
                    item[field].update(codes=observation['codes'][:16], codes_truncated=len(observation['codes']) > 16)
                if 'data_hex' in observation:
                    item[field].update(data_hex=observation['data_hex'][:256], data_hex_truncated=len(observation['data_hex']) > 256)
        if 'emissions_decode_issue' in message:
            item['emissions_decode_issue'] = message['emissions_decode_issue']
        messages.append(item)
    return {"index": event["index"], "observed_at": event["observation"]["observed_at"],
            "protocol": event["observation"]["protocol"], "request": event["request_hex"],
            "messages": messages, "message_count": len(event["capture"]["messages"]),
            "messages_truncated": len(event["capture"]["messages"]) > 4,
            "incomplete": event["capture"]["incomplete"][:4], "incomplete_count": len(event["capture"]["incomplete"]),
            "incomplete_truncated": len(event["capture"]["incomplete"]) > 4,
            "adapter_messages": [s[:128] for s in event["capture"]["adapter_messages"][:4]],
            "adapter_messages_truncated": len(event["capture"]["adapter_messages"]) > 4 or any(len(s) > 128 for s in event["capture"]["adapter_messages"][:4]),
            "capture_complete": event["capture"]["capture_complete"]}


def owner_key(value):
    if value == "local":
        return value
    if not isinstance(value, str):
        raise ValueError("Capture owner must be local or a canonical backend owner UUID")
    try:
        if str(uuid.UUID(value)) == value:
            return value
    except ValueError:
        pass
    raise ValueError("Capture owner must be local or a canonical backend owner UUID")


def _keys(value, required, optional=()):
    if not isinstance(value, dict) or set(value) - set(required) - set(optional) or set(required) - set(value):
        raise ValueError("Missing or unexpected capture fields")


def _label(value, maximum=128):
    if not isinstance(value, str) or not 1 <= len(value) <= maximum or any(ord(c) < 32 or ord(c) == 127 for c in value):
        raise ValueError("Invalid bounded capture label")
    value.encode("utf-8", errors="strict")
    return value


def _timestamp(value):
    _label(value, 40)
    try:
        stamp = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as error:
        raise ValueError("Expected an ISO timestamp with timezone") from error
    if stamp.tzinfo is None:
        raise ValueError("Expected an ISO timestamp with timezone")
    return stamp


def _unique(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate capture JSON key")
        result[key] = value
    return result


def _adapter_evidence(value):
    _keys(value, ('package_sha256', 'source_sha256', 'host_sha256', 'bridge_major', 'rhino',
                  'normalized', 'write_may_have_been_accepted', 'write_completed', 'wire_reply_base64'),
          ('wire_command_base64',))
    if (type(value['bridge_major']) is not int or value['bridge_major'] != 1 or value['rhino'] != '1.9.2'
            or any(not isinstance(value[key], str) or not re.fullmatch('[0-9a-f]{64}', value[key])
                   for key in ('package_sha256', 'source_sha256', 'host_sha256'))
            or any(type(value[key]) is not bool
                   for key in ('normalized', 'write_may_have_been_accepted', 'write_completed'))
            or (value['write_completed'] and not value['write_may_have_been_accepted'])):
        raise ValueError('Invalid adapter evidence')
    for key, limit in (('wire_reply_base64', 65536), ('wire_command_base64', 4096)):
        if key not in value:
            continue
        encoded = value[key]
        if not isinstance(encoded, str) or len(encoded) > ((limit + 2) // 3) * 4:
            raise ValueError('Invalid bounded adapter wire evidence')
        try:
            raw = base64.b64decode(encoded, validate=True)
        except (ValueError, binascii.Error) as error:
            raise ValueError('Invalid adapter wire evidence') from error
        if len(raw) > limit or base64.b64encode(raw).decode('ascii') != encoded:
            raise ValueError('Invalid adapter wire evidence')


def _acquisition(plan, events):
    _keys(plan, ('protocol', 'ecu', 'interrupted', 'results'), ('setup_events', 'failure'))
    setup = plan.get('setup_events', [])
    if (not isinstance(setup, list) or len(setup) > 32
            or (len(setup) > 10 and any(not isinstance(event, dict) or event.get('adapter_evidence') is None
                                       for event in setup))):
        raise ValueError('Invalid bounded setup trace')
    previous = None
    for event in setup:
        _keys(event, ('observed_at', 'command', 'text', 'complete'), ('adapter_evidence',))
        if 'adapter_evidence' in event:
            _adapter_evidence(event['adapter_evidence'])
        stamp = _timestamp(event['observed_at'])
        if ((not isinstance(event['command'], str) or not 1 <= len(event['command']) <= 64
                 or any(not 32 <= ord(c) <= 126 for c in event['command']))
                or ('adapter_evidence' not in event and event['command'] not in ('ATD', 'ATE0', 'ATL0', 'ATS1', 'ATH1', 'ATCAF1', 'ATCFC1', 'ATSP0', '0100', 'ATDPN'))
                or type(event['complete']) is not bool or not isinstance(event['text'], str) or len(event['text']) > 8192
                or any(not (9 <= ord(c) <= 13 or 32 <= ord(c) <= 126) for c in event['text'])
                or (previous is not None and stamp < previous)):
            raise ValueError('Invalid setup attempt')
        previous = stamp
    if plan.get('failure') is not None:
        _label(plan['failure'], 512)
    if not events and ((plan['ecu'] is not None and not plan['interrupted']) or not setup):
        raise ValueError('Empty capture requires interrupted setup evidence')
    protocol = plan['protocol']
    if (protocol is not None and (type(protocol) is not int or not 1 <= protocol <= 9)
            or type(plan['interrupted']) is not bool or not isinstance(plan['results'], list) or len(plan['results']) != 24):
        raise ValueError('Invalid acquisition claim')
    if plan['ecu'] is None:
        if not setup:
            raise ValueError('Discovery needs bounded setup evidence')
    else:
        width = 3 if protocol in (6, 8) else 8 if protocol in (7, 9) else 6
        if (protocol is None or not isinstance(plan['ecu'], str) or not re.fullmatch('[0-9A-F]{' + str(width) + '}', plan['ecu'])
                or (width == 3 and int(plan['ecu'], 16) > 0x7FF) or (width == 8 and int(plan['ecu'], 16) > 0x1FFFFFFF)):
            raise ValueError('Invalid selected ECU acquisition claim')
    from .standard_core import REVIEW
    expected = {r['id'] for r in REVIEW['metrics']}
    seen = set()
    for row in plan['results']:
        _keys(row, ('request', 'status', 'event_index'))
        if not isinstance(row['request'], str) or row['request'] not in expected or row['request'] in seen or row['status'] not in (
                'not_attempted', 'interrupted', 'unsupported', 'support_unknown', 'no_data',
                'missing_or_malformed_selected_reply', 'ambiguous_selected_reply', 'response_pending',
                'negative_response', 'reply_retained_unverified', 'malformed_selected_reply'):
            raise ValueError('Invalid acquisition result')
        seen.add(row['request'])
        if plan['ecu'] is None and (row['status'] != 'not_attempted' or row['event_index'] is not None):
            raise ValueError('Discovery cannot select quantity evidence')
        index = row['event_index']
        if index is not None and (type(index) is not int or not 0 <= index < len(events)
                or not isinstance(events[index], dict) or events[index].get('request') != row['request']
                or events[index].get('protocol') != protocol):
            raise ValueError('Invalid acquisition event reference')
        if row['status'] in ('reply_retained_unverified', 'negative_response', 'response_pending', 'no_data', 'interrupted') and index is None:
            raise ValueError('Missing acquisition event reference')


def compile_payload(payload):
    if not isinstance(payload, bytes) or not 1 <= len(payload) <= MAX_INPUT:
        raise ValueError("Capture JSON exceeds input bounds")
    try:
        document = json.loads(payload, object_pairs_hook=_unique)
    except (UnicodeError, RecursionError) as error:
        raise ValueError("Invalid capture JSON encoding or nesting") from error
    _keys(document, ("schema_version", "owner", "origin", "vehicle", "adapter", "events"), ("adapter_parameter_snapshot", "acquisition", "provenance"))
    if type(document["schema_version"]) is not int or document["schema_version"] != 1 or document["origin"] not in ORIGINS:
        raise ValueError("Unknown capture schema/origin")
    owner_key(document["owner"])
    if "provenance" in document:
        p = document["provenance"]
        _keys(p, ("app_version", "reader_sha256", "source_review_sha256"))
        _label(p["app_version"], 32)
        if any(not isinstance(p[k], str) or not re.fullmatch(r"[a-f0-9]{64}", p[k])
               for k in ("reader_sha256", "source_review_sha256")):
            raise ValueError("Invalid capture provenance")
    vehicle = document["vehicle"]
    _keys(vehicle, ("reference", "dataset", "year"), ("engine", "drivetrain"))
    _label(vehicle["reference"], 64)
    if not isinstance(vehicle["dataset"], str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", vehicle["dataset"]):
        raise ValueError("Invalid claimed vehicle dataset")
    if type(vehicle["year"]) is not int or not 2000 <= vehicle["year"] <= 2099:
        raise ValueError("Invalid claimed US vehicle model year")
    for field in ("engine", "drivetrain"):
        if field in vehicle:
            _label(vehicle[field], 64)
    _label(document["adapter"], 256)
    events = document["events"]
    if not isinstance(events, list) or len(events) > MAX_EVENTS:
        raise ValueError("Expected at most 64 capture events")
    if 'acquisition' in document:
        _acquisition(document['acquisition'], events)
    elif not events:
        raise ValueError('Expected capture events or interrupted setup evidence')
    times = events or document['acquisition']['setup_events']
    compiled, previous_time, ecus, requests, protocols = [], None, set(), [], set()
    nondecreasing_timestamps = True
    for index, event in enumerate(events):
        _keys(event, ("observed_at", "protocol", "request", "text"), ("transmit_id", "receive_id", "receive_extension", "decoder_profile", "adapter_evidence"))
        if "adapter_evidence" in event:
            _adapter_evidence(event["adapter_evidence"])
        stamp = _timestamp(event["observed_at"])
        if previous_time is not None and stamp < previous_time:
            nondecreasing_timestamps = False
        previous_time = stamp
        request = elm.request_bytes(event["request"]).hex().upper()
        protocol = event["protocol"]
        capture = elm.parse_response(event["text"], protocol, request, event.get("receive_extension"))
        standard_obd.annotate(capture, request)
        if int(request[:2], 16) in (2, 3, 7, 10):
            emission_faults.annotate(capture, protocol, request)
        if protocol in legacy_mode06.PROTOCOLS and request.startswith("06"):
            legacy_mode06.annotate(capture, protocol, int(request[2:], 16))
        elif protocol in mode06.CAN_PROTOCOLS and request.startswith("06"):
            mode06.annotate(capture, protocol, int(request[2:], 16))
        for field in ("transmit_id", "receive_id"):
            if field in event:
                width = elm.CAN_PROTOCOLS.get(protocol)
                value = event[field]
                if width is None or not isinstance(value, str) or not re.fullmatch(r"[0-9A-F]{" + str(width) + "}", value) or int(value, 16) > (0x7FF if width == 3 else 0x1FFFFFFF):
                    raise ValueError("Invalid explicit CAN capture address")
        if event.get("receive_id") is not None and any(m["ecu"] != event["receive_id"] for m in capture["messages"]):
            raise ValueError("Capture reply disagrees with declared receive filter")
        if "decoder_profile" in event:
            if event["decoder_profile"] != toyota_hybrid.PROFILE or "receive_extension" in event:
                raise ValueError("Unsupported selected capture decoder profile or address extension")
            if event.get("receive_id") != toyota_hybrid.REQUESTS.get(request, (None, None))[1]:
                raise ValueError("Toyota profile requires its explicit receive route")
            toyota_hybrid.annotate(capture, protocol, request, event.get("transmit_id"))
        if protocol in elm.CAN_PROTOCOLS and request in ("0904", "0906"):
            for message in capture["messages"]:
                if message["status"] != "does_not_match_request":
                    try:
                        message["calibration_information"] = calibration_info.decode_payload(message["payload"], protocol, int(request[2:], 16))
                    except ValueError as error:
                        # Preserve a malformed complete reply and all other ECUs.
                        message["calibration_information"] = None
                        message["calibration_decode_issue"] = str(error)
        ecus.update(m["ecu"] for m in capture["messages"])
        ecus.update(m["ecu"] for m in capture["incomplete"])
        protocols.add(protocol)
        requests.append(request)
        compiled.append({"index": index, "observation": event, "request_hex": request, "capture": capture})
    capture_id = hashlib.sha256(payload).hexdigest()
    summary = {"capture_id": capture_id, "raw_sha256": capture_id, "schema_version": 1,
               "vehicle_claim": vehicle, "origin": document["origin"], "adapter_claim": document["adapter"],
               "first_observed_at": times[0]["observed_at"], "last_observed_at": times[-1]["observed_at"],
               "timestamps_nondecreasing_in_capture_order": nondecreasing_timestamps,
               "event_count": len(events), "requests": requests, "protocols": sorted(protocols),
               "ECU_response_addresses": sorted(ecus)[:128], "ECU_response_address_count": len(ecus), "ECU_response_addresses_truncated": len(ecus) > 128,
               "event_previews": [_preview(e) for e in compiled[:8]], "event_previews_truncated": len(compiled) > 8,
               "complete_event_count": sum(e["capture"]["capture_complete"] for e in compiled),
               "vehicle_verified": False, "trusted_measurement_validation": False, "metric_configuration_binding": "not_established",
               "programming_supported": False, "limits": LIMITS}
    if 'provenance' in document:
        summary['capture_provenance_claim'] = document['provenance']
    if 'acquisition' in document:
        claim = dict(document['acquisition'])
        if claim.get('setup_events'):
            claim['setup_event_count'] = len(claim.pop('setup_events'))
        summary['acquisition_claim'] = claim
    if 'adapter_parameter_snapshot' in document:
        snapshot = document['adapter_parameter_snapshot']
        _keys(snapshot, ('observed_at', 'text'), ('version_claim',))
        _timestamp(snapshot['observed_at'])
        if not isinstance(snapshot['text'], str) or not 1 <= len(snapshot['text']) <= 4096:
            raise ValueError('Expected bounded adapter parameter snapshot text')
        # An invalid adapter report must not discard independently retained
        # vehicle replies. The full original snapshot stays in the raw file.
        try:
            observation = elm_parameters.preview(snapshot['text'], snapshot.get('version_claim'))
        except ValueError as error:
            observation = {'status': 'malformed_adapter_parameter_report', 'decode_issue': str(error),
                           'physical_adapter_verified': False, 'active_timing_established': False}
        summary['adapter_parameter_observation'] = dict(observation, observed_at=snapshot['observed_at'])
    return document, summary, compiled


def _read(path):
    if path.is_symlink() or not path.is_file():
        raise ValueError("Capture input must be a regular file, not a symlink")
    with path.open("rb") as stream:
        payload = stream.read(MAX_INPUT + 1)
    if len(payload) > MAX_INPUT:
        raise ValueError("Capture input exceeds size limit")
    return payload


def publish_json(folder, payload):
    """Publish immutable content, also used by attributed decoding results."""
    if not isinstance(payload, bytes) or not 1 <= len(payload) <= MAX_INPUT:
        raise ValueError("Immutable JSON exceeds input bounds")
    content_id = hashlib.sha256(payload).hexdigest()
    folder.mkdir(parents=True, exist_ok=True)
    if folder.is_symlink():
        raise ValueError("Capture folder must not be a symlink")
    destination = folder / (content_id + ".json")
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as stream:
        temporary = Path(stream.name)
        try:
            stream.write(payload)
            stream.flush()
            os.fsync(stream.fileno())
            try:
                os.link(temporary, destination)
            except FileExistsError:
                if _read(destination) != payload:
                    raise ValueError("Existing capture content disagrees with immutable ID")
        finally:
            temporary.unlink(missing_ok=True)
    directory = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
    try:
        os.fsync(directory)
    finally:
        os.close(directory)
    return content_id


def retain(root, payload):
    document, summary, _ = compile_payload(payload)
    publish_json(root / "captures", payload)
    # Publish immutable evidence first. A failed index write can be retried by
    # re-importing the same bytes; duplicate imports retain a single identity.
    database = root / "captures.sqlite3"
    if database.is_symlink():
        raise ValueError("Capture index must not be a symlink")
    descriptor = os.open(database, os.O_CREAT | os.O_WRONLY, 0o600)
    os.close(descriptor)
    os.chmod(database, 0o600)
    with closing(sqlite3.connect(database)) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS captures(capture_id TEXT PRIMARY KEY,owner TEXT,dataset TEXT,year INTEGER,search_text TEXT,summary TEXT)")
        db.execute("CREATE INDEX IF NOT EXISTS captures_owner_vehicle ON captures(owner,dataset,year)")
        raw = json.dumps(summary, ensure_ascii=False)
        db.execute("INSERT OR REPLACE INTO captures VALUES(?,?,?,?,?,?)", (summary["capture_id"], document["owner"], document["vehicle"]["dataset"], document["vehicle"]["year"], raw, raw))
    return summary


def load(root, capture_id, owner):
    owner_key(owner)
    if not isinstance(capture_id, str) or not re.fullmatch(r"[a-f0-9]{64}", capture_id):
        raise ValueError("Expected a full lowercase SHA-256 capture ID")
    payload = _read(root / "captures" / (capture_id + ".json"))
    if hashlib.sha256(payload).hexdigest() != capture_id:
        raise ValueError("Capture integrity failure")
    document, summary, events = compile_payload(payload)
    if document["owner"] != owner:
        raise ValueError("Capture unavailable for configured owner")
    return summary, events


def search(root, owner, query="", dataset=None, year=None, limit=20):
    owner_key(owner)
    if not isinstance(query, str) or len(query) > 256 or len(query.split()) > 8 or type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("Invalid capture search bounds")
    if year is not None and (type(year) is not int or not 2000 <= year <= 2099):
        raise ValueError("Invalid capture year")
    if dataset is not None and (not isinstance(dataset, str) or not re.fullmatch(r"[A-Za-z0-9_.-]{1,128}", dataset)):
        raise ValueError("Invalid capture dataset")
    if not (root / "captures.sqlite3").exists():
        return []
    clauses, values = ["owner=?"], [owner]
    for field, value in (("dataset", dataset), ("year", year)):
        if value is not None:
            clauses.append(field + "=?")
            values.append(value)
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        values.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    results, result_bytes = [], 0
    with closing(sqlite3.connect((root / "captures.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for capture_id, raw in db.execute("SELECT capture_id,summary FROM captures WHERE " + " AND ".join(clauses) + " ORDER BY capture_id LIMIT ?", (*values, limit)):
            summary, _ = load(root, capture_id, owner)
            if summary != json.loads(raw):
                raise ValueError("Capture index disagrees with retained evidence; re-import to repair")
            result_bytes += len(json.dumps(summary, ensure_ascii=False).encode())
            if result_bytes > 512 * 1024:
                raise ValueError("Capture summaries exceed response bounds; narrow the query or reduce limit")
            results.append(summary)
    return results


def inspect(root, owner, capture_id, event_index=0, message_offset=0):
    summary, events = load(root, capture_id, owner)
    if type(event_index) is not int or not 0 <= event_index < len(events):
        raise ValueError("Capture event index out of range")
    if type(message_offset) is not int or not 0 <= message_offset <= 100000:
        raise ValueError("Invalid capture message offset")
    event = events[event_index]
    capture = event["capture"]
    total = max(len(capture["messages"]), len(capture["incomplete"]))
    if message_offset and message_offset >= total:
        raise ValueError("Capture message offset out of range")
    page = {**capture, "messages": capture["messages"][message_offset:message_offset + 20],
            "incomplete": capture["incomplete"][message_offset:message_offset + 20],
            "adapter_messages": [s[:128] for s in capture["adapter_messages"][:20]],
            "adapter_messages_truncated": len(capture["adapter_messages"]) > 20 or any(len(s) > 128 for s in capture["adapter_messages"][:20])}
    return {"summary": summary, "event": {**event, "capture": page}, "raw_integrity_verified": True,
            "message_count": len(capture["messages"]), "incomplete_count": len(capture["incomplete"]),
            "message_offset": message_offset, "next_message_offset": message_offset + 20 if message_offset + 20 < total else None,
            "live_vehicle_connection": False, "limits": LIMITS}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    commands = parser.add_subparsers(dest="command", required=True)
    ingest = commands.add_parser("import")
    ingest.add_argument("file", type=Path)
    lookup = commands.add_parser("search")
    lookup.add_argument("--owner", required=True, type=owner_key)
    lookup.add_argument("--query", default="")
    detail = commands.add_parser("inspect")
    detail.add_argument("capture_id")
    detail.add_argument("--owner", required=True, type=owner_key)
    detail.add_argument("--event-index", type=int, default=0)
    detail.add_argument("--message-offset", type=int, default=0)
    args = parser.parse_args()
    if args.command == "import":
        result = retain(args.root, _read(args.file))
    elif args.command == "search":
        result = search(args.root, args.owner, args.query)
    else:
        result = inspect(args.root, args.owner, args.capture_id, args.event_index, args.message_offset)
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
