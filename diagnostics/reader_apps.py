"""Selected vendor facts, kept separate from diagnostic metric definitions."""
import argparse
import hashlib
import json
from pathlib import Path
import re

from . import catalog


def unit_routes(profile, provenance):
    """Mearman profile route claims only; no module/year or session promotion."""
    models = {"ford-focus": "Ford-Focus", "ford-ranger": "Ford-Ranger"}
    name = profile.get("name")
    if name not in models or profile.get("bus") != {"id_bits": 11, "bitrate": 500000}:
        raise ValueError("Unreviewed app module profile/bus")
    for unit, definition in profile.get("units", {}).items():
        tx, rx = definition.get("request"), definition.get("response")
        if (not isinstance(unit, str) or not re.fullmatch(r"[a-z0-9-]{1,64}", unit)
                or any(type(v) is not int or not 0 <= v <= 0x7FF for v in (tx, rx))):
            raise ValueError("Invalid app route claim")
        yield {"kind": "reader_app_unit_route_reference", "scope": "Mearman OBD:" + name,
               "key": "mearman-obd:" + name + ":" + unit,
               "definition": {"dataset_claim": models[name], "profile_id": name, "unit": unit,
                              "description": definition.get("description"),
                              "transmit_id": f"{tx:03X}", "receive_id": f"{rx:03X}",
                              "source_bus_claim": profile["bus"], "source_diagnostics_claim": profile.get("diagnostics"),
                              "upstream_origin_note": definition.get("source"),
                              "model_year_scope": None, "engine_scope": None,
                              "bus_assignment_established": False, "session_requirement_established": False,
                              "response_route_observed": False, "auto_execute": False,
                              "status": "unconfirmed_source_profile_route_claim",
                              "limits": "Per-unit source/inference notes retained. No model-year support, installed module, automatic scan/session, metric definition, physical validation or readiness promotion."},
               "provenance": provenance, "vehicle_verified": False}


def records(root, fetch=False):
    review_path = catalog.PACKAGE / "reader-app-reviews.json"
    payload = review_path.read_bytes()
    reviews = json.loads(payload)
    sources = {s["id"]: s for s in json.loads((catalog.PACKAGE / "sources.json").read_text())["sources"]}
    folder = root / "reader-app-references"
    for review in reviews["reviews"]:
        source = sources[review["source_id"]]
        if not (folder / source["id"]).exists() and not fetch:
            continue
        evidence = []
        for name in review["evidence_filenames"]:
            if not re.fullmatch(r"[a-z0-9.-]+", name):
                raise ValueError("Invalid reader-app evidence filename")
            spec = next(d for d in source["evidence_documents"] if d["filename"] == name)
            path = folder / source["id"] / name
            if fetch and not path.exists():
                data = catalog.download(spec["url"])
                if hashlib.sha256(data).hexdigest() != spec["sha256"]:
                    raise ValueError("Vendor page changed; inspect and review before replacing the pinned evidence")
                catalog.save(path, data)
            if path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024:
                raise ValueError("Invalid reader-app evidence file")
            if hashlib.sha256(path.read_bytes()).hexdigest() != spec["sha256"]:
                raise ValueError("Reader-app evidence integrity failure")
            evidence.append(spec)
        kind = review.get("kind", "reader_app_capability_reference")
        if kind not in ("reader_app_capability_reference", "reader_app_vehicle_scope_reference"):
            raise ValueError("Unknown reader-app reference kind")
        if kind == "reader_app_vehicle_scope_reference":
            vehicle = review["vehicle_scope"]
            if vehicle["dataset"] not in catalog.scope()["nameplates"] or not vehicle["model_years"] or any(type(y) is not int or not 2000 <= y <= 2026 for y in vehicle["model_years"]):
                raise ValueError("Invalid literal reader-app vehicle/year scope")
        yield {"kind": kind, "scope": review["application"], "key": review["id"],
               "definition": review, "vehicle_verified": False,
               "provenance": {"id": source["id"], "url": source["url"], "evidence": evidence,
                              "reviewed_at": reviews["reviewed_at"], "review_file": review_path.name,
                              "review_sha256": hashlib.sha256(payload).hexdigest(), "reuse": source["reuse"]}}
        if review["id"] == "mearman-ford-profile-scope":
            for filename in ("ford-focus.json", "ford-ranger.json"):
                spec = next(e for e in evidence if e["filename"] == filename)
                yield from unit_routes(json.loads((folder / source["id"] / filename).read_bytes()),
                                       {"id": source["id"], "url": spec["url"], "sha256": spec["sha256"],
                                        "license": "MIT", "license_evidence": next(e for e in evidence if e["filename"] == "license.txt"),
                                        "research_commit": source["research_commit"]})


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("audit", "fetch"))
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(list(records(args.root, fetch=args.command == "fetch")), indent=2))
