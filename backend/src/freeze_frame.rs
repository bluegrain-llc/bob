//! Retained Service02 frame context and joins; no reader, command or observation write.
use super::*;
use serde_json::{Value, json};
use std::path::Path;

const REVIEW: &[u8] = include_bytes!("../../diagnostics/emission-fault-reviews.json");
const LIMITS: &str = "Supplied classic OBD emissions observations only. Each reply/ECU remains separate; legacy replies are fragments without a total count or sequence/completeness proof. No data or a negative response is not a zero-fault report. NRC78 is response pending. Codes identify reported faults, not failed parts or repairs. No UDS three-byte DTC, ABS/SRS coverage, healthy verdict, vehicle identity, connection, clearing or writes.";

pub(super) fn selected(request: &str) -> bool {
    request.len() == 6
        && request.starts_with("02")
        && request
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
}
pub(super) fn core_request(request: &str) -> Option<String> {
    if !selected(request) || !request.ends_with("00") {
        return None;
    }
    let core = format!("01{}", &request[2..4]);
    core_readings::Snapshot::selected(&core).then_some(core)
}
fn layout_source() -> Value {
    let review: Value = serde_json::from_slice(REVIEW).unwrap();
    json!({"review_file":"emission-fault-reviews.json","review_sha256":format!("{:x}",Sha256::digest(REVIEW)),
        "sources":review["sources"],"source_sha256":review["source_sha256"],"original_evidence_rechecked_by_this_decode":false})
}
pub(super) fn audit(root: &Path) -> Result<Value, ApiError> {
    let review: Value = serde_json::from_slice(REVIEW).map_err(|_| ApiError::invalid())?;
    for (name, digest) in review["source_sha256"]
        .as_object()
        .ok_or_else(ApiError::invalid)?
    {
        core_readings::read(&root.join(name), digest.as_str(), 10 * 1024 * 1024)?;
    }
    Ok(json!({"source_integrity_verified":true,"layout_source":layout_source()}))
}

pub(super) fn interpret(
    request: &str,
    protocol: u8,
    payload: &[u8],
    source: Option<&core_readings::Snapshot>,
) -> Result<Value, String> {
    if !selected(request) || !(1..=9).contains(&protocol) {
        return Err("invalid_freeze_request_or_protocol".into());
    }
    let requested = elm_capture::bytes(request)?;
    let pid = requested[1];
    let frame = requested[2];
    let mut out = json!({"payload":elm_capture::hex(payload),"protocol":protocol,"request":request,
        "vehicle_verified":false,"healthy_assessment":null,"live_vehicle_connection":false,
        "layout_source":layout_source(),"limits":LIMITS,"pid":format!("{pid:02X}"),"frame_number":frame,
        "frame_storage_status":"not_established","quantity_interpretation":"not_selected","value":null});
    if payload.first() == Some(&0x7F) {
        if payload.len() != 3 || payload[1] != 2 {
            return Err("malformed_or_mismatched_negative_response".into());
        }
        out["status"] = json!(if payload[2] == 0x78 {
            "response_pending"
        } else {
            "negative_response"
        });
        out["negative_response_code"] = json!(format!("{:02X}", payload[2]));
        out["support_conclusion"] = json!("unknown");
        return Ok(out);
    }
    if payload.len() < 4 || payload[..3] != [0x42, pid, frame] {
        return Err("expected_exact_42_PID_frame_echo_and_data".into());
    }
    let data = &payload[3..];
    out["status"] = json!("positive_response");
    out["data_hex"] = json!(elm_capture::hex(data));
    out["quantity_interpretation"] = json!("requires_explicit_pinned_core_interpretation");
    if frame != 0 {
        out["quantity_interpretation"] = json!("manufacturer_additional_frame_layout_not_reviewed");
    } else if pid == 2 {
        if data.len() != 2 {
            return Err("cause_DTC_requires_exactly_two_bytes".into());
        }
        let raw = u16::from_be_bytes(data.try_into().unwrap());
        out["kind"] = json!("freeze_frame_cause_DTC");
        out["cause_dtc"] = if raw == 0 {
            Value::Null
        } else {
            json!(format!(
                "{}{:04X}",
                ["P", "C", "B", "U"][(raw >> 14) as usize],
                raw & 0x3fff
            ))
        };
        out["frame_storage_status"] = json!(if raw == 0 {
            "reported_not_stored"
        } else {
            "reported_stored"
        });
        out["quantity_interpretation"] = json!("cause_DTC_only");
    } else if pid.is_multiple_of(32) {
        if data.len() != 4 {
            return Err("support_bitmap_requires_exactly_four_bytes".into());
        }
        let bitmap = u32::from_be_bytes(data.try_into().unwrap());
        let pids: Vec<_> = (1..=u16::from(255 - pid).min(32))
            .filter(|offset| bitmap & (1 << (32 - offset)) != 0)
            .map(|offset| format!("{:02X}", u16::from(pid) + offset))
            .collect();
        out["kind"] = json!("freeze_frame_supported_PIDs");
        out["advertised_pids"] = json!(pids);
        out["quantity_interpretation"] = json!("Service02_bitmap_only_not_Service01_support");
        out["terminal_reserved_bit_set"] = json!(pid == 0xE0 && bitmap & 1 != 0);
    } else if let Some(core) = core_request(request) {
        out["kind"] = json!("selected_core_freeze_frame_quantity");
        return source
            .ok_or("core_source_unavailable")?
            .freeze_quantity(&core, data, out);
    } else {
        out["quantity_interpretation"] = json!("PID_formula_outside_selected_review");
    }
    Ok(out)
}

// Each join selects one earlier request and one complete same-header reply. Ambiguity
// is retained, never resolved by first/last reply, another ECU or a future event.
fn earlier(events: &[Value], index: usize, protocol: u8, ecu: &str, request: &str) -> Value {
    let attempts: Vec<_> = events
        .iter()
        .take(index)
        .enumerate()
        .filter(|(_, e)| e["protocol"] == protocol && e["request"] == request)
        .collect();
    let mut out =
        json!({"request":request,"protocol":protocol,"ecu":ecu,"status":"missing_earlier_request"});
    if attempts.len() != 1 {
        if !attempts.is_empty() {
            out["status"] = json!("multiple_requests_no_selection");
        }
        return out;
    }
    let (i, event) = attempts[0];
    out["event_index"] = json!(i);
    let parsed = match elm_capture::parse(event["text"].as_str().unwrap_or(""), protocol, request) {
        Ok(p) => p,
        Err(issue) => {
            out["status"] = json!("capture_parse_error");
            out["parse_issue"] = json!(issue);
            return out;
        }
    };
    let matching: Vec<_> = parsed["messages"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|m| m["ecu"] == ecu)
        .collect();
    out["selected_ECU_reply_count"] = json!(matching.len());
    if parsed["incomplete"]
        .as_array()
        .unwrap()
        .iter()
        .any(|m| m["ecu"] == ecu)
    {
        out["status"] = json!("incomplete_same_address_stream");
    } else if matching.len() != 1 {
        out["status"] = json!(if matching.is_empty() {
            "no_selected_ECU_reply"
        } else {
            "multiple_same_address_replies_no_selection"
        });
    } else {
        out["reply"] = matching[0].clone();
        let payload = elm_capture::bytes(matching[0]["payload"].as_str().unwrap_or("")).unwrap();
        match interpret(request, protocol, &payload, None) {
            Ok(observation) if matching[0]["status"] == "positive_response" => {
                out["status"] = json!("decoded_context");
                // Context joins need bounded wire facts, not repeated formula/source prose.
                let mut facts = observation;
                for key in ["layout_source", "limits"] {
                    facts.as_object_mut().unwrap().remove(key);
                }
                out["observation"] = facts;
            }
            Ok(observation) => {
                out["status"] = matching[0]["status"].clone();
                out["observation"] = observation;
            }
            Err(issue) => {
                out["status"] = json!("context_decode_error");
                out["decode_issue"] = json!(issue);
            }
        }
    }
    out
}
fn support(events: &[Value], index: usize, protocol: u8, ecu: &str, pid: u8, frame: u8) -> Value {
    let mut checks = vec![];
    let mut base = 0_u8;
    let mut last = None;
    let status = loop {
        let request = format!("02{base:02X}{frame:02X}");
        let check = earlier(events, index, protocol, ecu, &request);
        checks.push(check);
        let check = checks.last().unwrap();
        if check["status"] != "decoded_context" {
            break "bitmap_context_not_established";
        }
        let event = check["event_index"].as_u64().unwrap();
        if last.is_some_and(|last| event <= last) {
            break "bitmap_observations_out_of_chain_order";
        }
        last = Some(event);
        let data = elm_capture::bytes(check["observation"]["data_hex"].as_str().unwrap()).unwrap();
        let bitmap = u32::from_be_bytes(data.try_into().unwrap());
        if u16::from(pid) <= u16::from(base) + 32 {
            break if bitmap & (1 << (32 - u32::from(pid - base))) != 0 {
                "advertised_in_earlier_same_address_frame_reply"
            } else {
                "not_advertised"
            };
        }
        if bitmap & 1 == 0 {
            break "requested_range_not_advertised";
        }
        let Some(next) = base.checked_add(32) else {
            break "outside_bitmap_chain";
        };
        base = next;
    };
    json!({"status":status,"checks":checks,"protocol":protocol,"ecu":ecu,"frame_number":frame})
}

pub(super) fn row(
    doc: &Value,
    index: usize,
    message: &Value,
    matching: usize,
    incomplete: bool,
    source: Option<&core_readings::Snapshot>,
) -> Value {
    let events = doc["events"].as_array().unwrap();
    let event = &events[index];
    let request = event["request"].as_str().unwrap();
    let protocol = event["protocol"].as_u64().unwrap() as u8;
    let ecu = message["ecu"].as_str().unwrap();
    let mut out = json!({"interpretation":null,"selected_value":null,"cause":null,"support":null});
    let payload = elm_capture::bytes(message["payload"].as_str().unwrap()).unwrap();
    let observation = match interpret(request, protocol, &payload, source) {
        Ok(o) => o,
        Err(issue) => {
            out["status"] = json!("freeze_decode_error");
            out["decode_issue"] = json!(issue);
            return out;
        }
    };
    let status = if message["status"] != "positive_response" {
        message["status"].as_str().unwrap()
    } else if matching != 1 {
        "multiple_same_address_replies_no_selection"
    } else if incomplete {
        "incomplete_same_address_stream"
    } else if observation["kind"] != "selected_core_freeze_frame_quantity" {
        observation["quantity_interpretation"].as_str().unwrap()
    } else {
        let pid = u8::from_str_radix(&request[2..4], 16).unwrap();
        let cause = earlier(events, index, protocol, ecu, "020200");
        let support = support(events, index, protocol, ecu, pid, 0);
        let stored = cause["observation"]["frame_storage_status"].clone();
        out["frame_storage_status"] = if stored.is_null() {
            json!("not_established")
        } else {
            stored
        };
        let status = if cause["status"] != "decoded_context" {
            "cause_not_established"
        } else if cause["observation"]["frame_storage_status"] == "reported_not_stored" {
            "frame_reported_not_stored"
        } else if support["status"] != "advertised_in_earlier_same_address_frame_reply" {
            "support_not_established"
        } else if observation["value"].is_null() {
            "source_null"
        } else {
            "decoded_source_candidate"
        };
        out["cause"] = cause;
        out["support"] = support;
        let plan = &doc["acquisition"];
        let selection = plan.is_null()
            || (plan["protocol"] == protocol
                && plan["ecu"] == ecu
                && plan["results"].as_array().is_some_and(|rows| {
                    rows.iter().any(|r| {
                        r["request"] == request
                            && r["event_index"] == index
                            && r["status"] == "reply_retained_unverified"
                    })
                }));
        out["acquisition_selection_matches"] = json!(selection);
        if status == "decoded_source_candidate" && selection {
            out["selected_value"] = observation["value"].clone();
        }
        status
    };
    out["status"] = json!(if observation["status"] == "response_pending" {
        "response_pending"
    } else {
        status
    });
    out["interpretation"] = observation;
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    fn vectors(root: &Path, generated: bool) -> Value {
        let script = r#"
import json,sys
from pathlib import Path
from diagnostics import emission_faults as f,elm,standard_core as c
from diagnostics.freeze_frame_vectors import cases
from unittest.mock import patch
root=Path(sys.argv[1]);generated=sys.argv[2]=='true'
review=json.loads((root/'test-review.json').read_bytes()) if generated else c.REVIEW
path=root/'test-review.json' if generated else c.REVIEW_PATH
with patch.object(c,'REVIEW',review),patch.object(c,'REVIEW_PATH',path):
    out=[]
    for case in cases():
        e=case['events'][case['event_index']]
        parsed=elm.parse_response(e['text'],e['protocol'],e['request'])
        case['expected']=[]
        for m in parsed['messages']:
            try:
                o=f.interpret_freeze(root,m['payload'],e['protocol'],e['request'])
                if generated and 'source' in o:o['source']['review_file']='standard-core-reviews.json'
            except ValueError:o=None
            case['expected'].append(o)
        out.append(case)
    print(json.dumps(out))
"#;
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let output = runtime.block_on(async {
            tokio::time::timeout(
                std::time::Duration::from_secs(60),
                tokio::process::Command::new("python3")
                    .kill_on_drop(true)
                    .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
                    .args([
                        "-c",
                        script,
                        root.to_str().unwrap(),
                        if generated { "true" } else { "false" },
                    ])
                    .output(),
            )
            .await
            .expect("freeze vector generation exceeded 60 seconds")
            .unwrap()
        });
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        serde_json::from_slice(&output.stdout).unwrap()
    }
    fn check_case(doc: &Value, index: usize, result: &Value, case: &Value) {
        let rows = result["results"].as_array().unwrap();
        assert_eq!(
            rows[0]["status"], case["expected_status"],
            "{}: {result}",
            case["name"]
        );
        for (i, row) in rows.iter().enumerate() {
            assert_eq!(
                row["interpretation"], case["expected"][i],
                "{} row{i}",
                case["name"]
            );
            assert_eq!(
                row["selected_value"].is_null(),
                row["status"] != "decoded_source_candidate",
                "{}",
                case["name"]
            );
        }
        assert_eq!(result["request"], doc["events"][index]["request"]);
        if case["name"] == "mixed_ECUs" {
            assert_eq!(rows[0]["selected_value"], 1726.0);
            assert!(rows[1]["selected_value"].is_null());
            assert_eq!(rows[1]["status"], "frame_reported_not_stored");
        }
    }
    #[test]
    fn native_freeze_formulas_and_join_counterexamples_match_supplied_python() {
        let (root, source) = core_readings::Snapshot::fixture();
        let cases = vectors(root.path(), true);
        assert!(cases.as_array().unwrap().len() >= 70);
        for case in cases.as_array().unwrap() {
            let doc = json!({"events":case["events"]});
            let index = case["event_index"].as_u64().unwrap() as usize;
            let result = phone_analysis::analyze(&doc, index, 0, Some(&source)).unwrap();
            check_case(&doc, index, &result, case);
        }
    }
    #[test]
    fn owner_retention_accepts_full_freeze_context_but_rejects_write_requests() {
        let root = tempfile::tempdir().unwrap();
        let mut doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":[]});
        for request in [
            "020000", "022000", "024000", "02E000", "02FF00", "020C01", "020CFF",
        ] {
            doc["events"] = json!([{"observed_at":"2026-12-07T12:00:00Z","protocol":6,"request":request,"text":"NO DATA\r"}]);
            assert!(
                phone_diagnostics::retain_test(
                    root.path(),
                    "owner",
                    serde_json::from_value(doc.clone()).unwrap()
                )
                .is_ok(),
                "{request}"
            );
        }
        for request in ["04", "020C", "020C0000", "02ff00", "2E0000", "02../x"] {
            doc["events"][0]["request"] = json!(request);
            assert!(
                phone_diagnostics::retain_test(
                    root.path(),
                    "owner",
                    serde_json::from_value(doc.clone()).unwrap()
                )
                .is_err(),
                "{request}"
            );
        }
    }
    #[test]
    fn paging_does_not_hide_ambiguous_replies_or_override_acquisition_selection() {
        let (_root, source) = core_readings::Snapshot::fixture();
        let mut cause = String::new();
        let mut bitmap = String::new();
        let mut quantity = String::new();
        for ecu in 0x700..0x719 {
            cause.push_str(&format!("{ecu:03X} 05 42 02 00 01 30\r"));
            bitmap.push_str(&format!("{ecu:03X} 07 42 00 00 FF FF FF FF\r"));
            quantity.push_str(&format!("{ecu:03X} 05 42 0C 00 1A F8\r"));
        }
        quantity.push_str("700 05 42 0C 00 1A F8\r");
        let e = |request, text| json!({"request":request,"text":text,"protocol":6});
        let mut doc = json!({"events":[e("020200",cause),e("020000",bitmap),e("020C00",quantity)]});
        let first = phone_analysis::analyze(&doc, 2, 0, Some(&source)).unwrap();
        assert_eq!(first["message_count"], 26);
        assert_eq!(first["next_message_offset"], 20);
        assert_eq!(
            first["results"][0]["status"],
            "multiple_same_address_replies_no_selection"
        );
        assert!(first["results"][0]["selected_value"].is_null());
        assert_eq!(first["results"][1]["selected_value"], 1726.0);
        let last = phone_analysis::analyze(&doc, 2, 20, Some(&source)).unwrap();
        assert_eq!(last["results"].as_array().unwrap().len(), 6);
        assert!(last["next_message_offset"].is_null());
        assert!(last["results"][5]["selected_value"].is_null());
        doc["acquisition"] = json!({"protocol":6,"ecu":"701","results":[{"request":"020C00","event_index":2,"status":"interrupted"}]});
        assert!(phone_analysis::analyze(&doc,2,0,Some(&source)).unwrap()["results"][1]["selected_value"].is_null());
        doc["acquisition"]["results"][0]["status"] = json!("reply_retained_unverified");
        let r = phone_analysis::analyze(&doc, 2, 0, Some(&source)).unwrap();
        assert_eq!(r["results"][1]["selected_value"], 1726.0);
        assert!(r["results"][2]["selected_value"].is_null());
        assert!(phone_analysis::analyze(&doc, 2, 26, Some(&source)).is_err());
    }
    #[test]
    #[ignore = "Requires public priority pack; run explicitly with GARAGEAID_TEST_PUBLIC_CATALOG"]
    fn public_pack_without_external_layout_sources_fails_closed() {
        let public =
            std::env::var("GARAGEAID_TEST_PUBLIC_CATALOG").expect("GARAGEAID_TEST_PUBLIC_CATALOG");
        let root = Path::new(&public);
        let data = tempfile::tempdir().unwrap();
        assert!(
            !root
                .join("protocol-references/j1979-2002/j1979-2002.pdf")
                .exists()
        );
        let cases = vectors(
            Path::new(&std::env::var("GARAGEAID_TEST_CATALOG").expect("GARAGEAID_TEST_CATALOG")),
            false,
        );
        let case = &cases[0];
        let doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":case["events"]});
        let receipt = phone_diagnostics::retain_test(
            data.path(),
            "owner",
            serde_json::from_value(doc).unwrap(),
        )
        .unwrap();
        let args = json!({"capture_id":receipt["capture_id"],"event_index":2,"message_offset":0});
        let error =
            phone_analysis::query_with_roots(Some(root), data.path(), &args, "owner").unwrap_err();
        assert_eq!(error.status, StatusCode::SERVICE_UNAVAILABLE);
        assert_eq!(
            phone_diagnostics::inspect(
                data.path(),
                "owner",
                receipt["capture_id"].as_str().unwrap()
            )
            .unwrap()
            .unwrap()["status"],
            "raw_pending_decode"
        );
    }
    #[test]
    #[ignore = "Requires retained pinned catalog; run explicitly with GARAGEAID_TEST_CATALOG"]
    fn retained_freeze_sources_owner_hash_and_python_parity() {
        let root = std::env::var("GARAGEAID_TEST_CATALOG").expect("GARAGEAID_TEST_CATALOG");
        let root = Path::new(&root);
        let cases = vectors(root, false);
        let data = tempfile::tempdir().unwrap();
        let missing = tempfile::tempdir().unwrap();
        for case in cases.as_array().unwrap() {
            let doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":case["name"],"dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":case["events"]});
            let receipt = phone_diagnostics::retain_test(
                data.path(),
                "owner",
                serde_json::from_value(doc.clone()).unwrap(),
            )
            .unwrap();
            let id = receipt["capture_id"].as_str().unwrap();
            let args =
                json!({"capture_id":id,"event_index":case["event_index"],"message_offset":0});
            let index = case["event_index"].as_u64().unwrap() as usize;
            let result =
                phone_analysis::query_with_roots(Some(root), data.path(), &args, "owner").unwrap();
            check_case(&doc, index, &result, case);
            assert_eq!(
                result["freeze_frame_source"]["source_integrity_verified"],
                true
            );
            assert_eq!(result["raw_capture_integrity_verified"], true);
            assert_eq!(
                phone_analysis::query_with_roots(Some(missing.path()), data.path(), &args, "other")
                    .unwrap()["results"],
                json!([])
            );
            assert!(
                phone_analysis::query_with_roots(Some(missing.path()), data.path(), &args, "owner")
                    .is_err()
            );
            let raw = data.path().join("captures").join(format!("{id}.json"));
            let before = std::fs::read(&raw).unwrap();
            assert_eq!(
                phone_diagnostics::inspect(data.path(), "owner", id)
                    .unwrap()
                    .unwrap()["status"],
                "raw_pending_decode"
            );
            assert_eq!(std::fs::read(&raw).unwrap(), before);
            std::fs::write(&raw, b"corrupt").unwrap();
            assert!(
                phone_analysis::query_with_roots(Some(root), data.path(), &args, "owner").is_err()
            );
        }
        println!(
            "{} retained freeze join/source vectors passed",
            cases.as_array().unwrap().len()
        );
    }
}
