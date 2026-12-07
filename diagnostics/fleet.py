"""DOE/EPA US test-vehicle references; these are not OBD compatibility data."""
import argparse
import csv
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import re
import zipfile

from . import catalog

URL = "https://www.fueleconomy.gov/feg/epadata/vehicles.csv.zip"
DOCUMENTATION = "https://www.fueleconomy.gov/feg/ws/index.shtml"
FIELDS = ("id", "year", "make", "model", "baseModel", "cylinders", "displ", "drive", "trany", "engId", "eng_dscr",
          "fuelType", "fuelType1", "fuelType2", "atvType", "VClass", "evMotor", "tCharger", "sCharger",
          "city08", "highway08", "comb08", "combE", "range", "charge120", "charge240", "modifiedOn")


def priority_dataset(row, targets=None):
    normalize = lambda value: re.sub(r"[^a-z0-9]", "", value.lower())
    if targets is None:
        targets = {normalize(n): n for n in catalog.scope()["nameplates"]}
    for field in ("baseModel", "model"):
        if name := targets.get(normalize(row["make"] + row.get(field, ""))):
            return name
    return None


def fetch(root):
    folder = root / "references" / "fueleconomy.gov"
    snapshot = folder / "snapshot.json"
    if snapshot.exists():
        old = json.loads(snapshot.read_text())
        if old["url"] == URL and all(hashlib.sha256((folder / path).read_bytes()).hexdigest() == digest for path, digest in old["hashes"].items()):
            return old
        raise ValueError("Existing EPA snapshot failed integrity checks; preserve and inspect before replacing")
    archive = catalog.download(URL)
    with zipfile.ZipFile(io.BytesIO(archive)) as z:
        info = z.getinfo("vehicles.csv")
        if info.file_size > 64 * 1024 * 1024:
            raise ValueError("EPA CSV exceeds expanded size limit")
        payload = z.read(info)
    reader = csv.DictReader(io.StringIO(payload.decode("utf-8-sig")))
    if not {"id", "year", "make", "model"} <= set(reader.fieldnames or []):
        raise ValueError("EPA CSV lacks required identity fields")
    catalog.save(folder / "vehicles.csv.zip", archive)
    catalog.save(folder / "vehicles.csv", payload)
    result = {"id": "doe-epa-fuel-economy", "url": URL, "documentation_url": DOCUMENTATION,
              "retrieved_at": datetime.now(timezone.utc).isoformat(),
              "hashes": {"vehicles.csv.zip": hashlib.sha256(archive).hexdigest(), "vehicles.csv": hashlib.sha256(payload).hexdigest()},
              "reuse": "Public DOE/EPA downloadable data; retain attribution and snapshot date; no blanket rights assertion for unrelated site content"}
    catalog.save(snapshot, result)
    return result


def records(root):
    folder = root / "references" / "fueleconomy.gov"
    if not (folder / "snapshot.json").exists():
        return
    meta = json.loads((folder / "snapshot.json").read_text())
    payload = (folder / "vehicles.csv").read_bytes()
    if hashlib.sha256(payload).hexdigest() != meta["hashes"]["vehicles.csv"]:
        raise ValueError("EPA vehicle snapshot integrity failure")
    targets = {re.sub(r"[^a-z0-9]", "", n.lower()): n for n in catalog.scope()["nameplates"]}
    for row in csv.DictReader(io.StringIO(payload.decode("utf-8-sig"))):
        year = int(row["year"])
        if not 2000 <= year <= 2026:
            continue
        dataset = priority_dataset(row, targets)
        if dataset is None:
            continue
        yield {"kind": "us_test_vehicle_configuration", "scope": f"US:{row['make']}:{row['model']}:{year}", "key": "EPA:" + row["id"],
               "definition": {"priority_dataset": dataset, "name_match": "Exact make plus source baseModel/model, ignoring punctuation only; no ECU compatibility inferred", "source_fields": {k: row.get(k, "") for k in FIELDS},
                              "units": {"city08": "US_mpg_or_MPGe_for_electric", "highway08": "US_mpg_or_MPGe_for_electric", "comb08": "US_mpg_or_MPGe_for_electric", "combE": "kWh_per_100_miles", "displ": "liters", "range": "miles", "charge120": "hours", "charge240": "hours"},
                              "limits": "EPA test/configuration and economy reference only. Not ECU identity, PID support, healthy thresholds, an individual VIN fitment guarantee or an on-road consumption target."},
               "provenance": {"id": meta["id"], "url": "https://www.fueleconomy.gov/ws/rest/vehicle/" + row["id"],
                              "snapshot_url": meta["url"], "documentation_url": DOCUMENTATION,
                              "sha256": meta["hashes"]["vehicles.csv"], "retrieved_at": meta["retrieved_at"], "reuse": meta["reuse"]},
               "vehicle_verified": False}


def inventory(root):
    from collections import defaultdict
    counts, years = defaultdict(int), defaultdict(set)
    for item in records(root):
        dataset = item["definition"]["priority_dataset"]
        counts[dataset] += 1
        years[dataset].add(int(item["definition"]["source_fields"]["year"]))
    replayed = json.loads((root / "read-plan-summary.json").read_text()).get("years_by_nameplate", {}) if (root / "read-plan-summary.json").exists() else {}
    details = {n: {"reference_rows": counts[n], "listed_years": sorted(years[n]),
                   "years_without_replayed_metric_candidates": sorted(years[n] - set(replayed.get(n, [])))} for n in catalog.scope()["nameplates"]}
    listed = sum(len(v) for v in years.values())
    with_candidates = sum(len(years[n] & set(replayed.get(n, []))) for n in years)
    buckets = {}
    for start, end in ((2000, 2007), (2008, 2015), (2016, 2020), (2021, 2026)):
        eligible = {(n, y) for n in years for y in years[n] if start <= y <= end}
        passing = {(n, y) for n, y in eligible if y in replayed.get(n, [])}
        buckets[f"{start}-{end}"] = {"listed_nameplate_years": len(eligible), "with_replayed_candidates": len(passing)}
    summary = {"source": "doe-epa-fuel-economy", "priority_rows": sum(counts.values()),
               "priority_nameplates_with_exact_label_match": sum(bool(v) for v in counts.values()),
               "listed_nameplate_years": listed, "listed_years_with_replayed_candidates": with_candidates,
               "source_year_candidate_fraction_not_catalog_readiness": with_candidates / listed if listed else 0,
               "year_buckets": buckets,
               "datasets": details,
               "limits": "EPA listed test configurations only, not an exhaustive US production census. No match is a source/name-mapping gap, not proof the vehicle did not exist. Replayed year candidates do not establish engine/ECU compatibility or catalog readiness."}
    catalog.save(root / "fleet-inventory.json", summary)
    return {k: v for k, v in summary.items() if k != "datasets"}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["fetch", "inventory"])
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    args = parser.parse_args()
    print(json.dumps(fetch(args.root) if args.command == "fetch" else inventory(args.root), indent=2))
