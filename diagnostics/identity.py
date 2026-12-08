"""Exact ECU firmware evidence from pinned MIT opendbc data; no source execution.

Versions are the final ISO-TP application response after the query's expected
response prefix is removed, as stored by upstream IsoTpParallelQuery. Preserve
leading format bytes, embedded padding and NULs. These are not firmware images.
"""
import argparse
import ast
from collections import defaultdict
from contextlib import closing
import hashlib
import json
from pathlib import Path
import re
import sqlite3
import tarfile

from . import catalog

REPOSITORY = "commaai/opendbc"
BRANDS = ("chrysler", "ford", "gm", "honda", "hyundai", "mazda", "nissan", "subaru", "tesla", "toyota", "volkswagen", "rivian")


def _target(node, name):
    targets = node.targets if isinstance(node, ast.Assign) else [node.target] if isinstance(node, ast.AnnAssign) else []
    return any(isinstance(t, ast.Name) and t.id == name for t in targets)


def _symbol(node, base):
    if not isinstance(node, ast.Attribute) or not isinstance(node.value, ast.Name) or node.value.id != base:
        raise ValueError("Expected literal " + base + " symbol")
    return node.attr


def _constant(node):
    if not isinstance(node, ast.Constant):
        raise ValueError("Expected literal constant")
    return node.value


def parse_fingerprints(payload):
    tree = ast.parse(payload)
    definitions = [n.value for n in tree.body if _target(n, "FW_VERSIONS")]
    if len(definitions) != 1 or not isinstance(definitions[0], ast.Dict):
        raise ValueError("Expected one literal FW_VERSIONS dictionary")
    platforms = {}
    for platform_node, ecus in zip(definitions[0].keys, definitions[0].values):
        platform = _symbol(platform_node, "CAR")
        if platform in platforms or not isinstance(ecus, ast.Dict):
            raise ValueError("Duplicate platform or nonliteral ECU dictionary")
        entries, seen = [], set()
        for key, versions in zip(ecus.keys, ecus.values):
            if not isinstance(key, ast.Tuple) or len(key.elts) != 3 or not isinstance(versions, ast.List):
                raise ValueError("Expected literal ECU tuple and firmware list")
            ecu = _symbol(key.elts[0], "Ecu")
            address, subaddress = map(_constant, key.elts[1:])
            if type(address) is not int or not 0 <= address <= 0x1FFFFFFF or (subaddress is not None and (type(subaddress) is not int or not 0 <= subaddress <= 255)):
                raise ValueError("Invalid firmware ECU address")
            identity = ecu, address, subaddress
            if identity in seen:
                raise ValueError("Duplicate source ECU identity")
            seen.add(identity)
            for index, value in enumerate(versions.elts):
                version = _constant(value)
                if not isinstance(version, bytes) or not 1 <= len(version) <= 16384:
                    raise ValueError("Invalid literal firmware version")
                entries.append({"ecu": ecu, "address": address, "subaddress": subaddress,
                                "version_hex": version.hex().upper(), "version_sha256": hashlib.sha256(version).hexdigest(),
                                "source_list_index": index, "source_line": value.lineno})
        platforms[platform] = entries
    return platforms


def parse_platforms(payload):
    """Extract explicit CarDocs literals only; no inheritance/init evaluation."""
    tree = ast.parse(payload)
    classes = [n for n in tree.body if isinstance(n, ast.ClassDef) and n.name == "CAR"]
    if len(classes) != 1:
        raise ValueError("Expected one CAR platform class")
    profiles = {}
    for node in classes[0].body:
        if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
            platform = node.targets[0].id
            value = node.value
        elif isinstance(node, ast.AnnAssign) and isinstance(node.target, ast.Name):
            platform, value = node.target.id, node.value
        else:
            continue
        if value is None:
            continue
        if platform in profiles:
            raise ValueError("Duplicate CAR platform")
        docs = []
        for child in ast.walk(value):
            if not isinstance(child, ast.Call) or not isinstance(child.func, ast.Name) or not child.func.id.endswith("CarDocs"):
                continue
            if not child.args or not isinstance(child.args[0], ast.Constant) or not isinstance(child.args[0].value, str):
                continue
            name = child.args[0].value
            match = re.fullmatch(r"(.+?) (20\d{2})(?:-(20\d{2}|\d{2}))?", name)
            years, label = [], None
            if match:
                label, start, end = match.groups()
                start = int(start)
                end = int(end) if end and len(end) == 4 else 2000 + int(end) if end else start
                if not re.search(r"\b20\d{2}\b", label) and 2000 <= start <= end:
                    years = list(range(start, min(end, 2026) + 1))
            normalize = lambda s: re.sub(r"[^a-z0-9]", "", s.lower())
            targets = {normalize(s): s for s in catalog.scope()["nameplates"]}
            docs.append({"name": name, "source_year_claims": years,
                         "exact_priority_label": targets.get(normalize(label)) if label else None,
                         "literal_source_call": ast.get_source_segment(payload.decode(), child), "source_line": child.lineno,
                         "market": "not_established", "limits": "Explicit upstream CarDocs only; packages, footnotes, regional variants and class initialization may change scope. Years are not ECU/metric compatibility."})
        profiles[platform] = {"source_line": node.lineno, "explicit_car_docs": docs,
                              "constructor": value.func.id if isinstance(value, ast.Call) and isinstance(value.func, ast.Name) else None,
                              "runtime_initializers_evaluated": False}
    return profiles


def compile_records(folder):
    meta = json.loads((folder / "metadata.json").read_text())
    if meta["repository"] != REPOSITORY or not re.fullmatch(r"[a-f0-9]{40}", meta["commit"]):
        raise ValueError("Invalid opendbc snapshot identity")
    archive = folder / "source.tar.gz"
    if hashlib.sha256(archive.read_bytes()).hexdigest() != meta["hashes"]["source.tar.gz"] or hashlib.sha256((folder / "LICENSE").read_bytes()).hexdigest() != meta["hashes"]["LICENSE"]:
        raise ValueError("opendbc firmware snapshot integrity failure")
    files = {}
    names = {f"opendbc/car/{brand}/{name}.py" for brand in BRANDS for name in ("fingerprints", "values")}
    names.update(("opendbc/car/fw_versions.py", "opendbc/car/isotp_parallel_query.py", "opendbc/car/fw_query_definitions.py"))
    with tarfile.open(archive, "r:gz") as tar:
        for member in tar:
            prefix, _, path = member.name.partition("/")
            if prefix != "opendbc-" + meta["commit"] or path not in names:
                continue
            if not member.isfile() or member.size > 2 * 1024 * 1024 or path in files:
                raise ValueError("Invalid fingerprint archive member")
            files[path] = tar.extractfile(member).read()
            catalog.save(folder / path, files[path])
    if set(files) != names:
        raise ValueError("Incomplete opendbc fingerprint archive")
    def provenance(path, line=None):
        return {"repository": REPOSITORY, "commit": meta["commit"], "path": path, "line": line,
                "url": f"https://github.com/{REPOSITORY}/blob/{meta['commit']}/{path}",
                "sha256": hashlib.sha256(files[path]).hexdigest(), "license": "MIT", "license_url": f"https://github.com/{REPOSITORY}/blob/{meta['commit']}/LICENSE",
                "archive_sha256": meta["hashes"]["source.tar.gz"]}
    records, summary = [], {}
    for brand in BRANDS:
        fw_path, value_path = (f"opendbc/car/{brand}/{name}.py" for name in ("fingerprints", "values"))
        firmware, profiles = parse_fingerprints(files[fw_path]), parse_platforms(files[value_path])
        summary[brand] = {"fingerprint_platforms": len(firmware), "firmware_records": sum(map(len, firmware.values())), "explicit_platforms": len(profiles)}
        tree = ast.parse(files[value_path])
        configs = [n for n in tree.body if _target(n, "FW_QUERY_CONFIG")]
        if len(configs) != 1:
            raise ValueError("Expected one firmware query config")
        constants = [ast.get_source_segment(files[value_path].decode(), n) for n in tree.body
                     if isinstance(n, (ast.Assign, ast.AnnAssign)) and any(isinstance(t, ast.Name) and ("REQUEST" in t.id or "RESPONSE" in t.id) for t in (n.targets if isinstance(n, ast.Assign) else [n.target]))]
        records.append({"kind": "ecu_identity_query_reference", "scope": brand, "key": brand + ":FW_QUERY_CONFIG",
                        "definition": {"brand": brand, "source_config": ast.get_source_segment(files[value_path].decode(), configs[0]),
                                       "source_request_response_constants": constants,
                                       "standard_queries_reference": provenance("opendbc/car/fw_query_definitions.py"),
                                       "prefix_stripping_reference": provenance("opendbc/car/isotp_parallel_query.py"),
                                       "expressions_evaluated": False, "auto_execute": False,
                                       "limits": "Symbolic source reference only. Requests, response prefixes, ECU whitelist, buses, multiplexing, session setup and platform overrides must be resolved together. No live driver or generic adapter compatibility is established."},
                        "provenance": provenance(value_path, configs[0].lineno), "vehicle_verified": False})
        for platform, profile in profiles.items():
            data = {"brand": brand, "platform": platform, **profile, "firmware_entries": len(firmware.get(platform, [])),
                    "limits": "Source platform reference, not all-engine/year/US coverage or an OBD metric binding. No control code is imported or executed."}
            records.append({"kind": "ecu_fingerprint_platform", "scope": brand, "key": brand + ":" + platform,
                            "definition": data, "provenance": provenance(value_path, profile["source_line"]), "vehicle_verified": False})
        for platform, entries in firmware.items():
            if platform not in profiles:
                raise ValueError("Fingerprint platform lacks source CAR definition")
            for entry in entries:
                key = f"{brand}:{platform}:{entry['ecu']}:{entry['address']:X}:{entry['subaddress']}:{entry['source_list_index']}"
                records.append({"kind": "ecu_firmware_fingerprint", "scope": brand, "key": key,
                                "definition": {"brand": brand, "platform": platform, **entry,
                                               "bytes_contract": "Final application response after the source query's expected prefix is removed. Preserve every byte, including NUL padding and format/count bytes.",
                                               "metric_binding": "not_established", "query_acquisition_verified_here": False},
                                "provenance": provenance(fw_path, entry["source_line"]), "vehicle_verified": False})
    catalog.save(folder / "firmware-index-manifest.json", {"repository": REPOSITORY, "commit": meta["commit"],
                 "archive_sha256": meta["hashes"]["source.tar.gz"], "files": {p: hashlib.sha256(b).hexdigest() for p, b in files.items()},
                 "counts_by_brand": summary, "matching_semantics": "Independent conservative exact-key/byte evidence matcher; not upstream essential-ECU, fuzzy, VIN or driving-support algorithms"})
    return records


def match(root, brand, observations, limit=20):
    if brand not in BRANDS or type(limit) is not int or not 1 <= limit <= 100 or not isinstance(observations, list) or not 1 <= len(observations) <= 64:
        raise ValueError("Invalid brand, observations or limit")
    supplied = {}
    for o in observations:
        if not isinstance(o, dict) or set(o) - {"ecu", "address", "subaddress", "version_hex"}:
            raise ValueError("Invalid observation fields")
        if not isinstance(o.get("ecu"), str) or not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]{0,31}", o["ecu"]):
            raise ValueError("Invalid ECU type")
        address, subaddress = o.get("address"), o.get("subaddress")
        if type(address) is not int or not 0 <= address <= 0x1FFFFFFF or (subaddress is not None and (type(subaddress) is not int or not 0 <= subaddress <= 255)):
            raise ValueError("Invalid ECU address")
        raw = o.get("version_hex")
        if not isinstance(raw, str) or not 2 <= len(raw) <= 32768 or not re.fullmatch(r"(?:[A-Fa-f0-9]{2})+", raw):
            raise ValueError("Version must be nonempty unframed hex bytes; no spaces or stripping")
        key = o["ecu"], address, subaddress
        if key in supplied and supplied[key] != raw.upper():
            raise ValueError("Conflicting observations: provide one response format per ECU identity")
        supplied[key] = raw.upper()
    versions, profiles = defaultdict(lambda: defaultdict(dict)), {}
    with closing(sqlite3.connect((root / "references.sqlite3").resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=?", ("ecu_fingerprint_platform", brand)):
            record = json.loads(raw)
            profiles[record["definition"]["platform"]] = record
        for (raw,) in db.execute("SELECT definition FROM records WHERE kind=? AND scope=?", ("ecu_firmware_fingerprint", brand)):
            record = json.loads(raw)
            d = record["definition"]
            versions[d["platform"]][(d["ecu"], d["address"], d["subaddress"])][d["version_hex"]] = record
    def identity(key):
        return {"ecu": key[0], "address": key[1], "subaddress": key[2]}
    candidates, contradictions, matched_inputs = [], [], set()
    for platform, ecus in versions.items():
        hits, misses, unknown = [], [], []
        for key, version in supplied.items():
            if key not in ecus:
                unknown.append(identity(key))
            elif version in ecus[key]:
                hits.append(ecus[key][version])
                matched_inputs.add(key)
            else:
                misses.append(identity(key))
        if not hits:
            continue
        item = {"platform": platform, "source_platform": profiles[platform], "matched_firmware_records": hits,
                "unknown_ECU_identities": unknown, "contradicting_observations": misses,
                "all_supplied_observations_matched": not misses and not unknown,
                "unobserved_source_ECU_identities": [identity(k) for k in ecus if k not in supplied],
                "status": "contradicted_source_candidate" if misses else "consistent_partial_source_candidate"}
        (contradictions if misses else candidates).append(item)
    order = lambda item: (-len(item["matched_firmware_records"]), len(item["unknown_ECU_identities"]), item["platform"])
    candidates.sort(key=order)
    contradictions.sort(key=order)
    return {"brand": brand, "observation_count": len(supplied), "candidate_count": len(candidates),
            "candidates": candidates[:limit], "candidates_truncated": len(candidates) > limit,
            "contradicted_candidate_count": len(contradictions), "contradicted_candidates": contradictions[:limit],
            "contradicted_candidates_truncated": len(contradictions) > limit,
            "observations_without_any_exact_source_match": [identity(k) for k in supplied if k not in matched_inputs],
            "vehicle_identity_verified": False, "metric_configuration_binding": "not_established", "catalog_ready": False,
            "limits": "Exact caller-supplied byte matches only; no acquisition/prefix verification here. Missing ECUs, new firmware, swaps, optional hardware and regional variants remain possible. A single remaining source candidate is not verified identity, PID support, programming compatibility or driving support. No requests, sessions or writes are executed."}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("brand", choices=BRANDS)
    parser.add_argument("observations_json", help="JSON array of ecu/address/optional subaddress/version_hex observations")
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(match(args.root, args.brand, json.loads(args.observations_json)), indent=2))
