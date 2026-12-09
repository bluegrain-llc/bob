"""Index inspected secondary sources without executing their code or formulas."""
import ast
from contextlib import closing, contextmanager
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import sqlite3
import shutil
import tempfile
import tarfile
import xml.etree.ElementTree as ET

from .catalog import DEFAULT_ROOT, PACKAGE, download, save, database_build
from . import emission_faults
from . import vendor_readers
from . import applicability, chrysler, firmware, fleet, ford, gm, gm_can_monitors, gm_identity, gm_monitors, gm_parameters, identity, kw1281, legacy_mode06, logger_profiles, mode06, nissan_ecm, reader_apps, ssm, standard_core, subaru_calibrations, toyota_calibrations, toyota_hybrid, xgauge, year_filters

US_DBC_PREFIXES = ("acura", "bmw", "cadillac", "chevrolet", "chrysler", "fca", "ford", "FORD", "gm_", "honda", "hyundai", "kia", "lexus", "mazda", "nissan", "subaru", "tesla", "toyota", "vw_", "volkswagen", "_stellantis", "_community", "_toyota", "_hyundai", "_gm", "_honda")
MESSAGE = re.compile(r"^BO_\s+(\d+)\s+(\w+)\s*:\s*(\d+)\s+(\S+)")
SIGNAL = re.compile(r'^\s*SG_\s+(\w+)(?:\s+(\w+))?\s*:\s*(\d+)\|(\d+)@([01])([+-])\s*\(([^,]+),([^)]*)\)\s*\[([^|]+)\|([^]]*)\]\s*"([^"]*)"\s*(.*)$')

EXTRA_FILES = {
    "python-obd": ["obd/codes.py", "obd/commands.py", "obd/decoders.py", "obd/UnitsAndScaling.py", "tests/test_decoders.py", "obd/protocols/protocol_can.py", "obd/protocols/protocol_legacy.py"],
    "romraider": ["definitions/log_defs.xml", "docs/ssm_info.txt"],
    "ovms": [f"vehicle/OVMS.V3/components/vehicle_{v}/src/vehicle_{v}.cpp" for v in ("kianiroev", "nissanleaf", "boltev")],
    "opendbc": [f"opendbc/car/{make}/values.py" for make in ("hyundai", "toyota", "ford", "gm", "tesla")],
    "pcm-hammer": ["Apps/UI/WindowsForms/PcmLogger/Parameters.Standard.xml", "Apps/UI/WindowsForms/PcmLogger/Parameters.RAM.xml",
                   "Apps/UI/WindowsForms/PcmLogger/Parameters.12587603.xml", "Apps/PcmLibrary/Logging/Parameter.cs",
                   "Apps/PcmLibrary/Logging/ParameterDatabase.cs", "Apps/PcmLibrary/Messages/Protocol.Logging.cs",
                   "Apps/PcmLibrary/Logging/ValueConverter.cs",
                   "Apps/PcmLibrary/Messages/Protocol.cs", "Apps/PcmLibrary/Messages/VPW.cs", "Kernels/LICENSE",
                   "Apps/PcmLibrary/Misc/PcmInfo.cs", "Apps/PcmLibrary/Messages/Protocol.Properties.cs",
                   "Apps/PcmLibrary/Messages/BlockId.cs", "Apps/PcmLibrary/Messages/Target.cs",
                   "Apps/PcmLibrary/Vehicle.Properties.cs", "Apps/PcmLibrary/Vehicle.Identity.cs",
                   "Apps/PcmLibrary/Misc/PcmIdentity.cs", "Apps/PcmLibrary/Messages/Protocol.ReadWrite.cs"],
}


@contextmanager
def _snapshot_lock(root):
    try:
        import fcntl
    except ImportError as error:
        raise ValueError('Reference fetch and index writes require Unix file locking') from error
    root.mkdir(parents=True, exist_ok=True)
    refs = root / 'references'
    refs.mkdir(exist_ok=True)
    with (root / '.references.lock').open('a') as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        # Recover an interrupted directory switch before any indexed reads.
        for backup in root.glob('.reference-previous-*'):
            folder = refs / backup.name.removeprefix('.reference-previous-')
            if folder.exists():
                shutil.rmtree(backup)
            else:
                os.replace(backup, folder)
        yield


def fetch(root=DEFAULT_ROOT):
    with _snapshot_lock(root):
        results = _fetch(root)
    return {"snapshots": len(results), "indexed": index(root)}


def _fetch(root):
    """Reproduce the pinned inspected references listed in the tracked registry."""
    results = []
    for source in json.loads((PACKAGE / "sources.json").read_text())["sources"]:
        if "inspected_commit" not in source or not source["url"].startswith("https://github.com/"):
            continue
        repo = source["url"].removeprefix("https://github.com/")
        commit = source["inspected_commit"]
        folder = root / "references" / repo.replace("/", "--")
        with tempfile.TemporaryDirectory(dir=root, prefix='.reference-refresh-') as temporary:
            staged = Path(temporary) / 'snapshot'
            files, hashes = [], {}
            for path in source.get("evidence_files", []) + EXTRA_FILES.get(source["id"], []):
                data = download(f"https://raw.githubusercontent.com/{repo}/{commit}/{path}")
                save(staged / path, data)
                files.append(path)
                hashes[path] = hashlib.sha256(data).hexdigest()
            if source["id"] == "opendbc":
                data = download(f"https://codeload.github.com/{repo}/tar.gz/{commit}")
                save(staged / "source.tar.gz", data)
                hashes["source.tar.gz"] = hashlib.sha256(data).hexdigest()
            meta = {"repository": repo, "commit": commit, "files": files, "hashes": hashes, "reuse": source["reuse"]}
            save(staged / "metadata.json", meta)
            backup = root / ('.reference-previous-' + folder.name)
            if folder.exists():
                os.replace(folder, backup)
            try:
                os.replace(staged, folder)
            except BaseException:
                if backup.exists():
                    os.replace(backup, folder)
                raise
            if backup.exists():
                shutil.rmtree(backup)
        results.append(meta)
    save(root / "references" / "fetch-results.json", results)
    return results


def parse_dbc(text):
    messages, unparsed = [], []
    current = None
    for line_no, line in enumerate(text.splitlines(), 1):
        if match := MESSAGE.match(line):
            raw_id, name, length, sender = match.groups()
            raw_id = int(raw_id)
            current = {"raw_id": raw_id, "can_id": raw_id & 0x1FFFFFFF, "extended": bool(raw_id & 0x80000000),
                       "name": name, "length": int(length), "sender": sender, "line": line_no, "signals": []}
            messages.append(current)
        elif match := SIGNAL.match(line):
            if current is None:
                unparsed.append(line_no)
                continue
            name, mux, start, length, endian, sign, factor, offset, minimum, maximum, unit, receivers = match.groups()
            try:
                current["signals"].append({"name": name, "multiplexer": mux, "start_bit": int(start),
                    "bit_length": int(length), "byte_order": "little" if endian == "1" else "motorola",
                    "signed": sign == "-", "factor": float(factor), "offset": float(offset),
                    "minimum": float(minimum), "maximum": float(maximum), "unit": unit,
                    "receivers": receivers, "line": line_no})
            except ValueError:
                unparsed.append(line_no)
        elif line.lstrip().startswith("SG_ "):
            unparsed.append(line_no)
    return messages, unparsed


def index(root=DEFAULT_ROOT):
    with _snapshot_lock(root):
        return _index(root)


def _index(root):
    refs = root / "references"
    records, evidence, rejected_files = [], [], []
    from . import reader_capabilities
    capability_records = list(reader_capabilities.records())
    records.extend(capability_records)
    evidence.extend(r['provenance'] for r in capability_records)
    from . import module_reads
    module_records = list(module_reads.records())
    records.extend(module_records)
    evidence.extend(r['provenance'] for r in module_records)
    from . import traverse_recipes
    traverse_records = list(traverse_recipes.records())
    records.extend(traverse_records)
    evidence.extend(r['provenance'] for r in traverse_records)
    from . import montero_recipes
    montero_records = list(montero_recipes.records())
    records.extend(montero_records)
    evidence.extend(r['provenance'] for r in montero_records)
    from . import honda_recipes
    honda_preparation_records = list(honda_recipes.records())
    records.extend(honda_preparation_records)
    evidence.extend(r["provenance"] for r in honda_preparation_records)
    from . import silverado_recipes
    silverado_records = list(silverado_recipes.records())
    records.extend(silverado_records)
    evidence.extend(r["provenance"] for r in silverado_records)
    from . import ford_recipes
    ford_configuration_records = list(ford_recipes.records())
    records.extend(ford_configuration_records)
    evidence.extend(r['provenance'] for r in ford_configuration_records)
    from . import toyota_recipes
    toyota_preparation_records = list(toyota_recipes.records())
    records.extend(toyota_preparation_records)
    evidence.extend(r["provenance"] for r in toyota_preparation_records)
    from . import toyota_legacy_read
    legacy_runtime_records = list(toyota_legacy_read.records(root))
    records.extend(legacy_runtime_records)
    evidence.extend(r["provenance"] for r in legacy_runtime_records)
    from . import toyota_catalog, toyota_did
    toyota_catalog_records = list(toyota_catalog.records(root))
    records.extend(toyota_catalog_records)
    evidence.extend(r['provenance'] for r in toyota_catalog_records)
    toyota_did_records = list(toyota_did.records(root))
    records.extend(toyota_did_records)
    evidence.extend(r['provenance'] for r in toyota_did_records)
    from . import toyota_vehicle
    vehicle_records = list(toyota_vehicle.records(root))
    records.extend(vehicle_records)
    evidence.extend(r['provenance'] for r in vehicle_records)
    from . import toyota_vin
    vin_records = list(toyota_vin.records(root))
    records.extend(vin_records)
    evidence.extend(r['provenance'] for r in vin_records)
    from . import honda_suite
    honda_records = list(honda_suite.records(root))
    records.extend(honda_records)
    evidence.extend(r['provenance'] for r in honda_records)
    from . import honda_legacy
    honda_legacy_records = list(honda_legacy.records(root))
    records.extend(honda_legacy_records)
    evidence.extend(r['provenance'] for r in honda_legacy_records)
    from . import elm_parameters
    adapter_records = list(elm_parameters.records(root))
    records.extend(adapter_records)
    evidence.extend(r['provenance'] for r in adapter_records)
    vendor_records = list(vendor_readers.records(root))
    records.extend(vendor_records)
    evidence.extend(r['provenance'] for r in vendor_records)
    fault_records = list(emission_faults.records(root))
    records.extend(fault_records)
    evidence.extend(r['provenance'] for r in fault_records)
    core_records = list(standard_core.records(root))
    records.extend(core_records)
    evidence.extend(r["provenance"] for r in core_records)
    xgauge_records = list(xgauge.records(root))
    records.extend(xgauge_records)
    evidence.extend(r["provenance"] for r in xgauge_records)
    app_records = list(reader_apps.records(root))
    records.extend(app_records)
    evidence.extend(r["provenance"] for r in app_records)
    filter_records = list(year_filters.records(root))
    records.extend(filter_records)
    evidence.extend(r["provenance"] for r in filter_records)
    profile_records = list(logger_profiles.records(root))
    records.extend(profile_records)
    evidence.extend(r["provenance"] for r in profile_records)
    toyota_records = list(toyota_hybrid.records(root))
    records.extend(toyota_records)
    evidence.extend(r["provenance"] for r in toyota_records)
    kw_records = list(kw1281.records(root))
    records.extend(kw_records)
    evidence.extend(r["provenance"] for r in kw_records)
    legacy_monitor_records = list(legacy_mode06.records(root))
    records.extend(legacy_monitor_records)
    evidence.extend(r["provenance"] for r in legacy_monitor_records)
    gm_parameter_records = list(gm_parameters.records(root))
    records.extend(gm_parameter_records)
    evidence.extend(r["provenance"] for r in gm_parameter_records)
    gm_can_records = list(gm_can_monitors.records(root))
    records.extend(gm_can_records)
    evidence.extend(r["provenance"] for r in gm_can_records)
    gm_monitor_records = list(gm_monitors.records(root))
    records.extend(gm_monitor_records)
    evidence.extend(r["provenance"] for r in gm_monitor_records)
    ford_records = ford.compile_records()
    records.extend(ford_records)
    evidence.extend(r["provenance"] for r in ford_records)
    monitor_records = mode06.compile_records(root)
    records.extend(monitor_records)
    evidence.extend(r["provenance"] for r in monitor_records)
    calibration_records = list(subaru_calibrations.records(root)) + list(toyota_calibrations.records(root)) + list(nissan_ecm.records(root))
    records.extend(calibration_records)
    evidence.extend(r["provenance"] for r in calibration_records)
    for path in refs.glob("*/metadata.json"):
        meta = json.loads(path.read_text())
        for file, digest in meta.get("hashes", {}).items():
            if hashlib.sha256((path.parent / file).read_bytes()).hexdigest() != digest:
                raise ValueError(f"Reference integrity failure: {meta['repository']}/{file}")

    def record(repo, path, payload, kind, scope, key, data, license_name, line=None):
        meta = json.loads((refs / repo.replace("/", "--") / "metadata.json").read_text())
        digest = hashlib.sha256(payload).hexdigest()
        provenance = {"repository": repo, "commit": meta["commit"], "path": path,
                      "url": f"https://github.com/{repo}/blob/{meta['commit']}/{path}",
                      "sha256": digest, "license": license_name, "line": line}
        records.append({"kind": kind, "scope": scope, "key": key, "definition": data,
                        "provenance": provenance, "vehicle_verified": False})
        evidence.append({k: v for k, v in provenance.items() if k != "line"})

    repo = "commaai/opendbc"
    folder = refs / repo.replace("/", "--")
    archive = folder / "source.tar.gz"
    dbc_report = []
    if archive.exists():
        with tarfile.open(archive, "r:gz") as tar:
            for member in tar:
                path = member.name.partition("/")[2]
                if not member.isfile() or not path.startswith("opendbc/dbc/") or not path.endswith(".dbc"):
                    continue
                if PurePosixPath(path).is_absolute() or ".." in PurePosixPath(path).parts:
                    raise ValueError("Unsafe DBC archive path")
                if not Path(path).stem.startswith(US_DBC_PREFIXES) or member.size > 4 * 1024 * 1024:
                    continue
                payload = tar.extractfile(member).read()
                messages, unparsed = parse_dbc(payload.decode("utf-8", errors="replace"))
                # Preserve all comments, enumerations, generator includes and extended
                # multiplexing in the source; parsed fields are a searchable index.
                dest = folder / path
                if not dest.resolve().is_relative_to(folder.resolve()):
                    raise ValueError("DBC archive path escapes the catalog root")
                dest.parent.mkdir(parents=True, exist_ok=True)
                dest.write_bytes(payload)
                dbc_report.append({"path": path, "messages": len(messages), "signals": sum(len(m["signals"]) for m in messages), "unparsed_signal_lines": unparsed})
                for message in messages:
                    for signal in message["signals"]:
                        record(repo, path, payload, "can_broadcast_signal", Path(path).stem,
                               message["name"] + "." + signal["name"],
                               {"message": {k: v for k, v in message.items() if k != "signals"}, "signal": signal,
                                "not_an_obd_request": True, "platform_mapping": "Requires matching car/platform/network; filename alone is insufficient",
                                "index_limits": "Raw DBC retained; enumerations, includes and extended multiplexing not resolved here"},
                               "MIT", signal["line"])
    if archive.exists():
        identity_records = identity.compile_records(folder)
        records.extend(identity_records)
        evidence.extend({k: v for k, v in r["provenance"].items() if k != "line"} for r in identity_records)
    repo = "brendan-w/python-OBD"
    path = "obd/codes.py"
    filename = refs / repo.replace("/", "--") / path
    if filename.exists():
        payload = filename.read_bytes()
        tree = ast.parse(payload)
        for node in tree.body:
            if isinstance(node, ast.Assign) and any(isinstance(t, ast.Name) and t.id == "DTC" for t in node.targets):
                codes = ast.literal_eval(node.value)
                for code, description in codes.items():
                    record(repo, path, payload, "dtc_description", "SAE_or_source_specific_no_fitment_guarantee", code,
                           {"code": code, "description": description, "repair_diagnosis": None}, "GPL-2.0-or-later")
    repo = "RomRaider/RomRaider"
    path = "definitions/log_defs.xml"
    filename = refs / repo.replace("/", "--") / path
    if filename.exists():
        payload = filename.read_bytes()
        tree = ET.fromstring(payload)
        meta = json.loads((filename.parents[1] / "metadata.json").read_text())
        ssm_provenance = {"repository": repo, "commit": meta["commit"], "path": path,
                          "url": f"https://github.com/{repo}/blob/{meta['commit']}/{path}",
                          "sha256": hashlib.sha256(payload).hexdigest(), "license": "GPL-2.0-family",
                          "protocol_reference": {"url": f"https://github.com/{repo}/blob/{meta['commit']}/docs/ssm_info.txt",
                                                 "sha256": meta["hashes"].get("docs/ssm_info.txt")}}
        records.extend(ssm.compile_records(payload, ssm_provenance))
        for protocol in tree.findall("./logprotocols/logprotocol"):
            for ecu in protocol.findall("ecu"):
                for parameter in ecu.findall("parameter"):
                    record(repo, path, payload, "ssm_logger_parameter", "Subaru:" + ecu.get("id", "unknown"), parameter.get("id", ""),
                           {"protocol": dict(protocol.attrib), "ecu": dict(ecu.attrib), "parameter": dict(parameter.attrib),
                            "source_xml": ET.tostring(parameter, encoding="unicode"), "expression_executed": False}, "GPL-2.0-family")
    repo = "openvehicles/Open-Vehicle-Monitoring-System-3"
    folder = refs / repo.replace("/", "--")
    poll = re.compile(r"^\s*\{\s*(0x[0-9a-fA-F]+),\s*(0x[0-9a-fA-F]+),\s*(VEHICLE_POLL_TYPE_\w+),\s*(0x[0-9a-fA-F]+),.*?(?://\s*(.*))?$")
    for filename in sorted(folder.glob("vehicle/OVMS.V3/components/vehicle_*/src/*.cpp")):
        path = filename.relative_to(folder).as_posix()
        meta = json.loads((folder / "metadata.json").read_text())
        if path not in meta.get("hashes", {}):
            continue
        payload = filename.read_bytes()
        for line_no, line in enumerate(payload.decode(errors="replace").splitlines(), 1):
            if match := poll.match(line):
                tx, rx, poll_type, pid, _ = match.groups()
                record(repo, path, payload, "ovms_poll_reference", filename.parent.parent.name, f"{tx}:{pid}:{line_no}",
                       {"transmit_id": tx, "receive_id": rx, "poll_type_symbol": poll_type, "parameter_id": pid,
                        "source_line": line, "decoder": "Requires callback/source inspection; poll alone is not a complete measurement definition"},
                       "MIT-majority-check-file-header", line_no)
    repo = "PcmHammer/PcmHammer"
    folder = refs / repo.replace("/", "--")
    if (folder / gm_identity.PATH).exists():
        os_records = gm_identity.compile_records(folder)
        records.extend(os_records)
        evidence.extend(r["provenance"] for r in os_records)
    for filename in sorted(folder.glob("Apps/UI/WindowsForms/PcmLogger/Parameters.*.xml")):
        path = filename.relative_to(folder).as_posix()
        meta = json.loads((folder / "metadata.json").read_text())
        if path not in meta.get("hashes", {}):
            continue
        payload = filename.read_bytes()
        try:
            tree = ET.fromstring(payload)
        except ET.ParseError as error:
            rejected_files.append({"repository": repo, "path": path, "reason": str(error)})
            continue
        if filename.name == "Parameters.Standard.xml":
            meta = json.loads((folder / "metadata.json").read_text())
            provenance = {"repository": repo, "commit": meta["commit"], "path": path,
                          "url": f"https://github.com/{repo}/blob/{meta['commit']}/{path}",
                          "sha256": hashlib.sha256(payload).hexdigest(), "license": "GPL-3.0-only",
                          "protocol_reference": {"url": f"https://github.com/{repo}/blob/{meta['commit']}/Apps/PcmLibrary/Messages/Protocol.Logging.cs",
                                                 "sha256": meta["hashes"].get("Apps/PcmLibrary/Messages/Protocol.Logging.cs")}}
            records.extend(gm.compile_records(payload, provenance))
        for parameter in list(tree):
            if parameter.tag not in ("Parameter", "RamParameter"):
                continue
            data = {"parameter": dict(parameter.attrib), "conversions": [dict(c.attrib) for c in parameter.findall("Conversion")],
                    "operating_systems": [dict(c.attrib) for c in parameter.findall("OS")],
                    "locations": [dict(c.attrib) for c in parameter.findall("Location")],
                    "source_xml": ET.tostring(parameter, encoding="unicode"), "expression_executed": False,
                    "applicability": "Source OS=all refers to upstream logger's controller scope, not all GM cars or all years",
                    "request_protocol": "Inspect PCM Hammer protocol source; a PID number is not automatically a standard mode-01 request"}
            kind = "gm_ram_logger_parameter" if parameter.tag == "RamParameter" else "gm_pid_logger_parameter"
            record(repo, path, payload, kind, "GM-PCM:" + filename.stem, parameter.get("id", ""), data, "GPL-3.0-only")
    repo = chrysler.REPOSITORY
    folder = refs / repo.replace("/", "--")
    for name in chrysler.LAYOUTS:
        path = chrysler.BASE + name
        filename = folder / path
        if not filename.exists():
            continue
        payload = filename.read_bytes()
        meta = json.loads((folder / "metadata.json").read_text())
        provenance = {"repository": repo, "commit": meta["commit"], "path": path,
                      "url": f"https://github.com/{repo}/blob/{meta['commit']}/{path}",
                      "sha256": hashlib.sha256(payload).hexdigest(), "license": "GPL-3.0"}
        records.extend(chrysler.compile_records(payload, provenance))
        evidence.append(provenance)
    folder = refs / firmware.REPOSITORY.replace("/", "--")
    if (folder / "lib/modules/simosshared.py").exists():
        firmware_records = firmware.compile_records(folder)
        records.extend(firmware_records)
        evidence.extend({k: v for k, v in r["provenance"].items() if k != "line"} for r in firmware_records)
    records.extend(fleet.records(root))
    records.extend(applicability.records(root))
    records.extend(applicability.review_records())
    root.mkdir(parents=True, exist_ok=True)
    with database_build(root / "references.sqlite3") as db:
        db.executescript("DROP TABLE IF EXISTS records; CREATE TABLE records(kind TEXT, scope TEXT, key TEXT, search_text TEXT, definition TEXT); CREATE INDEX lookup ON records(kind,key);")
        for item in records:
            encoded = json.dumps(item, ensure_ascii=False)
            db.execute("INSERT INTO records VALUES(?,?,?,?,?)", (item["kind"], item["scope"], item["key"], encoded, encoded))
        db.commit()
    with (root / "reference-definitions.jsonl").open("w") as f:
        for item in records:
            f.write(json.dumps(item, ensure_ascii=False) + "\n")
    counts = {kind: sum(r["kind"] == kind for r in records) for kind in sorted({r["kind"] for r in records})}
    summary = {"records": len(records), "counts": counts, "dbc_files": dbc_report, "rejected_files": rejected_files,
               "evidence": list({json.dumps(p, sort_keys=True): p for p in evidence}.values()),
               "limits": "Separate reference types; these records do not establish catalog-ready year/ECU or generic ELM coverage."}
    save(root / "reference-summary.json", summary)
    return {"records": len(records), "counts": counts, "dbc_files": len(dbc_report)}


def search(root, query, kind=None, limit=20):
    if type(limit) is not int or not 1 <= limit <= 100:
        raise ValueError("limit must be 1..100")
    clauses, args = [], []
    for word in query.split():
        clauses.append("search_text LIKE ? ESCAPE '\\'")
        args.append("%" + word.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
    if kind:
        clauses.append("kind=?")
        args.append(kind)
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        return [json.loads(row[0]) for row in db.execute("SELECT definition FROM records WHERE " + (" AND ".join(clauses) or "1") + " ORDER BY kind,scope,key LIMIT ?", (*args, limit))]


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["fetch", "index"], default="index", nargs="?")
    parser.add_argument("--root", type=Path, default=DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command == "fetch" else index(args.root), indent=2))
