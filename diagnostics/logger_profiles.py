"""Pinned reader-app profiles and offline interpretation of supplied replies.

These are source-reported empirical candidates, not verified US ECU bindings.
No source code is executed and no diagnostic session or connection is opened.
"""
import argparse
import ast
import hashlib
import json
from pathlib import Path
import re

from . import catalog, expressions

REPOSITORY = "NathanNam/obd2-logger"
COMMIT = "f93d7a0afb1cfb8aff9681a7db33db46d55804a2"
REVIEW_POLICY = "reader_profile_review_v1"
FILES = {
    "LICENSE": "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4",
    "src/profiles/builtin/lexus-rx450hl-2020.json": "8109db2ef0164a199d08afb2c6cfc2c419801d0a508cbfcaa52e657e0e46d29c",
    "src/profiles/builtin/kia-niro-hybrid-2023plus.json": "72af7ae15164d6eae8f8c7994b6d3e344e839745e34ceab66540c0996640df7c",
    "src/profiles/types.ts": "d22d3ff42dc02a1e25ad624655b7cac4d782f8a06f40ebcc1d39a4c7e7d6a919",
}
REVIEW = {
    "lexus-rx450hl-2020": {
        "source_tested_vehicle": "2020 Lexus RX450hL",
        "source_tested_year": 2020,
        "priority_dataset": "Lexus-RX",
        "profile_note_issues": [],
        "session_requirement": "No session entry established for the retained Mode 21 subset",
        "blocked": {
            "hv_voltage": "Source validation notes contradict the shipped formula: AB/100 produced 409.26 V at idle and the layout remains unresolved. Earlier plausible values do not resolve that conflict."
        },
    },
    "kia-niro-hybrid-2023plus": {
        "source_tested_vehicle": "2026 Kia Niro LX Hybrid rental",
        "source_tested_year": 2026,
        "priority_dataset": None,
        "profile_note_issues": [{
            "id": "standard_pid_5C_mislabeled_as_HV_voltage",
            "finding": "The profile notes call standard Mode 01 PID 5C HV system voltage. The pinned python-OBD command table identifies 015C as engine oil temperature. That profile-note claim is not adopted, and this importer adds no custom 015C metric.",
            "contradicting_reference_url": "https://github.com/brendan-w/python-OBD/blob/a378bdd81d58c67d08050e4244173a9a7dbda73d/obd/commands.py#L149",
            "contradicting_reference_sha256": "4d84fc4deacae80de2fffdb7ed4a2547789da447b454595389e580eead250a1d",
        }],
        "session_requirement": "Source reports UDS extended diagnostic session 1003 before Mode 22; no session entry or keepalive is performed here",
        "blocked": {
            "hv_pack_current": "Source calls signed16 interpretation a hypothesis without raw bytes for the problematic spike; sign/scale not independently established.",
            "inverter_coolant_temp": "Source describes unavailable values 250..255 but its nullIfGte(T,254) retains 250..253; byte identity and sentinel boundary require review.",
        },
    },
}
LIMITS = ("Source-reported vehicle and formula candidates only. Declared model/year ranges "
          "exceed the single vehicle tested by the author. Market, engine code, ECU software "
          "and adapter compatibility are not established. Raw empirical captures named in "
          "the notes were not supplied. No physical validation here, health verdict, "
          "automatic polling, session entry or programming support.")


def snapshot(root):
    folder = root / "references" / REPOSITORY.replace("/", "--")
    if folder.is_symlink():
        raise ValueError("Invalid logger profile evidence folder")
    if not folder.exists():
        return []
    profiles = []
    for name, digest in FILES.items():
        path = folder / name
        if (folder.is_symlink() or any(p.is_symlink() for p in path.parents if p != folder.parent)
                or path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024):
            raise ValueError("Missing or invalid logger profile evidence")
        payload = path.read_bytes()
        if hashlib.sha256(payload).hexdigest() != digest:
            raise ValueError("Logger profile evidence integrity failure")
        if name.endswith(".json"):
            profiles.append((name, json.loads(payload)))
    return profiles


def provenance(name):
    return {"repository": REPOSITORY, "commit": COMMIT, "path": name,
            "url": f"https://github.com/{REPOSITORY}/blob/{COMMIT}/{name}",
            "sha256": FILES[name], "license": "Apache-2.0",
            "license_sha256": FILES["LICENSE"]}


def records(root):
    implementation_sha256 = hashlib.sha256(Path(__file__).read_bytes()).hexdigest()
    for name, profile in snapshot(root):
        pid = profile["profile_id"]
        review = REVIEW[pid]
        yield {"kind": "reader_profile_reference", "scope": pid, "key": pid,
               "definition": {"source_profile": profile, "review": review,
                              "priority_dataset": review["priority_dataset"],
                              "source_tested_year": review["source_tested_year"],
                              "context_attachment_basis": "source_tested_vehicle_only; not all nameplate variants",
                              "review_policy": REVIEW_POLICY, "review_implementation_sha256": implementation_sha256,
                              "market": "unspecified in empirical vehicle notes",
                              "ecu_software_identity": None, "physical_tests_here": 0,
                              "limits": LIMITS},
               "provenance": provenance(name), "vehicle_verified": False}
        for i, signal in enumerate(profile["pids"]):
            ecu = profile["ecus"][signal["ecu"]]
            reason = review["blocked"].get(signal["id"])
            if signal["id"].startswith("bms_did_"):
                reason = "Unidentified raw DID placeholder; formula A is not an identified physical measurement"
            yield {"kind": "reader_profile_metric", "scope": pid, "key": pid + ":" + signal["id"],
                   "definition": {"signal": signal, "source_pointer": f"/pids/{i}",
                                  "review_policy": REVIEW_POLICY, "review_implementation_sha256": implementation_sha256,
                                  "vehicle_match_claim": profile["vehicle_match"],
                                  "source_tested_vehicle": review["source_tested_vehicle"],
                                  "source_tested_year": review["source_tested_year"],
                                  "read_request": {"hex": signal["mode"] + signal["pid"], **ecu},
                                  "session_requirement": review["session_requirement"],
                                  "profile_note_issues": review["profile_note_issues"],
                                  "status": "blocked_source_review" if reason else "source_formula_candidate",
                                  "blocked_reason": reason,
                                  "source_display_range": {k: signal[k] for k in ("min", "max") if k in signal},
                                  "healthy_reference": None, "auto_execute": False, "limits": LIMITS},
                   "provenance": provenance(name), "vehicle_verified": False}


def arithmetic(formula, payload):
    """Substitute byte names into the existing bounded arithmetic interpreter."""
    # Validate the full expression before touching supplied bytes. Calls,
    # attributes, indexing and other Python constructs are outside this grammar.
    if not isinstance(formula, str) or not 1 <= len(formula) <= 256:
        raise ValueError("Profile formula outside bounds")
    try:
        tree = ast.parse(formula, mode="eval")
    except SyntaxError as error:
        raise ValueError("Invalid profile formula") from error
    names = {n.id for n in ast.walk(tree) if isinstance(n, ast.Name)}
    if any(not re.fullmatch(r"[A-Z]", n) for n in names):
        raise ValueError("Unsupported profile formula name")
    class Substitute(ast.NodeTransformer):
        def __init__(self, values):
            self.values = values

        def visit_Name(self, node):
            return ast.copy_location(self.values[node.id], node)
    validation = Substitute({n: ast.Name(id="x", ctx=ast.Load()) for n in names}).visit(ast.parse(formula, mode="eval"))
    expressions.parse(ast.unparse(validation))
    if any(ord(n) - ord("A") >= len(payload) for n in names):
        raise ValueError("Profile reply is shorter than formula byte requirements")
    substituted = Substitute({n: ast.Constant(payload[ord(n) - ord("A")]) for n in names}).visit(tree)
    return expressions.evaluate(ast.unparse(substituted), 0)


def decode_reply(root, profile_id, signal_id, response_ecu, application_response):
    if not all(isinstance(x, str) and 1 <= len(x) <= 128 for x in (profile_id, signal_id)):
        raise ValueError("Invalid profile or signal ID")
    if not isinstance(response_ecu, str) or not re.fullmatch(r"[0-9A-Fa-f]{3}|[0-9A-Fa-f]{8}", response_ecu):
        raise ValueError("Expected explicit response CAN identifier")
    if (not isinstance(application_response, str) or len(application_response) > 8190
            or not re.fullmatch(r"(?:[0-9A-Fa-f]{2}\s*)+", application_response)):
        raise ValueError("Expected bounded hexadecimal application response")
    record = next((r for r in records(root) if r["kind"] == "reader_profile_metric"
                   and r["scope"] == profile_id and r["definition"]["signal"]["id"] == signal_id), None)
    if record is None:
        raise ValueError("Unknown or unavailable pinned profile metric")
    definition = record["definition"]
    signal, request = definition["signal"], definition["read_request"]
    if response_ecu.upper() != request["response_header"]:
        raise ValueError("Response ECU disagrees with source profile")
    raw = bytes.fromhex(application_response)
    prefix = bytes([int(signal["mode"], 16) + 0x40]) + bytes.fromhex(signal["pid"])
    result = {"profile_id": profile_id, "signal_id": signal_id, "response_ecu": response_ecu.upper(),
              "application_response_hex": raw.hex().upper(), "value": None, "unit": signal["unit"],
              "record": record, "healthy_assessment": None, "vehicle_fitment_verified": False,
              "decoder": {"policy": REVIEW_POLICY,
                          "implementation_sha256": hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
                          "arithmetic_sha256": hashlib.sha256(Path(expressions.__file__).read_bytes()).hexdigest()},
              "observation_origin": "supplied_unverified", "limits": LIMITS}
    if len(raw) == 3 and raw[:2] == bytes([0x7F, int(signal["mode"], 16)]):
        return {**result, "status": "negative_response", "negative_response_code": raw[2]}
    if not raw.startswith(prefix) or len(raw) <= len(prefix):
        raise ValueError("Reply service/PID echo or data length disagrees with source")
    if definition["blocked_reason"]:
        return {**result, "status": "blocked_source_review", "blocked_reason": definition["blocked_reason"]}
    return {**result, "status": "source_formula_candidate", "value": arithmetic(signal["formula"], raw[len(prefix):])}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=catalog.DEFAULT_ROOT)
    parser.add_argument("profile_id")
    parser.add_argument("signal_id")
    parser.add_argument("response_ecu")
    parser.add_argument("application_response")
    args = vars(parser.parse_args())
    print(json.dumps(decode_reply(**args), indent=2))
