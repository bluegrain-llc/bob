//! Independently expressed Service09 wire facts; source/license pins in the review.
use super::*;
use serde_json::{Value, json};
use std::{collections::BTreeSet, io::Read, path::Path};

const REVIEW: &[u8] = include_bytes!("../../diagnostics/standard-identity-reviews.json");
const CAL_REVIEW: &[u8] = include_bytes!("../../diagnostics/toyota-calibration-reviews.json");
const LIMITS: &str = "Reported full headers/protocol and user model/year claims remain unverified. Legacy checksums are retained but unchecked. VIN syntax/check digit, CALID, opaque CVN and prefix-stripped firmware fingerprints are distinct. No CALID/CVN pairing, installed engine/ECU binding, update eligibility, programming or vehicle selection is established.";
fn hash(raw: &[u8]) -> String {
    format!("{:x}", Sha256::digest(raw))
}
fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "identity_source_unavailable",
        "Identity sources are unavailable or failed verification. The original capture is saved",
    )
}
pub(super) fn selected(request: &str) -> bool {
    matches!(request, "0901" | "0902" | "0903" | "0904" | "0905" | "0906")
}
fn verified(root: &Path, path: &str, digest: &str) -> Result<(), ApiError> {
    let path = root.join(path);
    for parent in path.ancestors().filter(|p| !p.as_os_str().is_empty()) {
        if std::fs::symlink_metadata(parent)
            .map_err(|_| unavailable())?
            .is_symlink()
        {
            return Err(unavailable());
        }
    }
    let file = std::fs::File::open(path).map_err(|_| unavailable())?;
    if !file.metadata().map_err(|_| unavailable())?.is_file() {
        return Err(unavailable());
    }
    let mut bytes = Vec::new();
    file.take(16 * 1024 * 1024 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| unavailable())?;
    if bytes.len() > 16 * 1024 * 1024 || hash(&bytes) != digest {
        return Err(unavailable());
    }
    Ok(())
}
fn sources(root: &Path, review_bytes: &[u8]) -> Result<Value, ApiError> {
    let review: Value = serde_json::from_slice(review_bytes).map_err(|_| unavailable())?;
    for (path, digest) in review["source_sha256"]
        .as_object()
        .ok_or_else(unavailable)?
    {
        verified(root, path, digest.as_str().ok_or_else(unavailable)?)?;
    }
    Ok(
        json!({"review_sha256":hash(review_bytes),"source_hashes":review["source_sha256"],"references":review["sources"],"source_integrity_verified":true}),
    )
}
fn vin(raw: &[u8]) -> Value {
    let text = std::str::from_utf8(raw).ok().filter(|_| raw.is_ascii());
    let syntax = raw.len() == 17
        && raw
            .iter()
            .all(|c| c.is_ascii_digit() || (c.is_ascii_uppercase() && !b"IOQ".contains(c)));
    let expected = if syntax {
        let weights = [8, 7, 6, 5, 4, 3, 2, 10, 0, 9, 8, 7, 6, 5, 4, 3, 2];
        let sum: u32 = raw
            .iter()
            .zip(weights)
            .map(|(c, w)| {
                let value = if c.is_ascii_digit() {
                    u32::from(c - b'0')
                } else {
                    let chars = b"ABCDEFGHJKLMNPRSTUVWXYZ";
                    let values = [
                        1, 2, 3, 4, 5, 6, 7, 8, 1, 2, 3, 4, 5, 7, 9, 2, 3, 4, 5, 6, 7, 8, 9,
                    ];
                    values[chars.iter().position(|b| b == c).unwrap()]
                };
                value * w
            })
            .sum();
        Some(if sum % 11 == 10 {
            "X".into()
        } else {
            (sum % 11).to_string()
        })
    } else {
        None
    };
    json!({"vin":text,"syntax_valid":syntax,"check_digit_status":if !syntax {"not_evaluated_invalid_syntax"} else if expected.as_deref()==text.map(|s| &s[8..9]) {"matches"}else{"mismatch"},
      "expected_check_digit":expected,"check_digit_applicability":"US_algorithm_only_market_not_established","vehicle_identity_verified":false})
}
fn records(pid: u8, data: &[u8]) -> Vec<Value> {
    let width = match pid {
        2 => 17,
        4 => 16,
        _ => 4,
    };
    data.chunks_exact(width)
        .enumerate()
        .map(|(i, block)| {
            let mut row = json!({"index":i,"raw_hex":elm_capture::hex(block)});
            if pid == 2 {
                row.as_object_mut()
                    .unwrap()
                    .extend(vin(block).as_object().unwrap().clone());
            } else if pid == 4 {
                let len = block.iter().rposition(|b| *b != 0).map_or(0, |n| n + 1);
                let text = &block[..len];
                row["calibration_id"] =
                    if !text.is_empty() && text.iter().all(|b| (32..=126).contains(b)) {
                        json!(std::str::from_utf8(text).unwrap())
                    } else {
                        Value::Null
                    };
                row["trailing_NUL_padding_bytes"] = json!(block.len() - len);
            } else {
                row["calibration_verification_number_hex"] = json!(elm_capture::hex(block));
            }
            row
        })
        .collect()
}
fn parse(event: &Value) -> Result<Value, String> {
    elm_capture::parse(
        event["text"].as_str().unwrap_or(""),
        event["protocol"].as_u64().unwrap_or(0) as u8,
        event["request"].as_str().unwrap_or(""),
    )
}
fn count(events: &[Value], index: usize, protocol: u8, ecu: &str, pid: u8) -> Value {
    let request = format!("09{:02X}", pid - 1);
    let mut attempts = vec![];
    let mut unattributed = vec![];
    for (i, event) in events
        .iter()
        .take(index)
        .enumerate()
        .filter(|(_, e)| e["protocol"] == protocol && e["request"] == request)
    {
        match parse(event) {
            Err(_) => unattributed.push(i),
            Ok(parsed) => {
                if parsed["messages"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .chain(parsed["incomplete"].as_array().unwrap())
                    .any(|m| m["ecu"] == ecu)
                {
                    attempts.push((i, parsed));
                }
            }
        }
    }
    let mut out = json!({"status":"missing_earlier_count","event_indices":attempts.iter().map(|(i,_)|i).collect::<Vec<_>>(),"unattributed_count_event_indices":unattributed,"value":null});
    if !unattributed.is_empty() {
        out["status"] = json!("unattributed_earlier_count_parse_error");
        return out;
    }
    if attempts.len() != 1 {
        if !attempts.is_empty() {
            out["status"] = json!("multiple_earlier_count_events");
        }
        return out;
    }
    let parsed = &attempts[0].1;
    let replies: Vec<_> = parsed["messages"]
        .as_array()
        .unwrap()
        .iter()
        .filter(|m| m["ecu"] == ecu)
        .collect();
    if replies.len() != 1
        || parsed["incomplete"]
            .as_array()
            .unwrap()
            .iter()
            .any(|m| m["ecu"] == ecu)
    {
        out["status"] = json!("count_reply_missing_ambiguous_or_partial");
    } else {
        let data =
            elm_capture::bytes(replies[0]["payload"].as_str().unwrap_or("")).unwrap_or_default();
        if data.len() != 3 || data[..2] != [0x49, pid - 1] {
            out["status"] = json!("count_reply_not_positive_or_malformed");
        } else {
            out["status"] = json!("observed_earlier_count");
            out["value"] = json!(data[2]);
        }
    }
    out
}
fn relationships(groups: &[Value]) -> Value {
    let mut identifiers: std::collections::BTreeMap<String, BTreeSet<String>> =
        std::collections::BTreeMap::new();
    let mut vins = BTreeSet::new();
    for group in groups {
        for row in group["records"].as_array().unwrap() {
            identifiers
                .entry(row["raw_hex"].as_str().unwrap().into())
                .or_default()
                .insert(group["ecu"].as_str().unwrap().into());
            if row["syntax_valid"] == true {
                vins.insert(row["vin"].as_str().unwrap());
            }
        }
    }
    let shared: Vec<_> = identifiers
        .iter()
        .filter(|(_, ecus)| ecus.len() > 1)
        .map(|(raw, ecus)| json!({"raw_hex":raw,"ecus":ecus}))
        .collect();
    json!({"shared_observed_identifiers":shared,"VIN_conflict_status":if vins.len()>1{"conflicting_observed_VINs"}else if vins.is_empty(){"no_syntax_valid_VIN_observed"}else{"no_conflict_in_this_event"},"comparison_scope":"this_event_only_no_cross_event_or_ECU_identity_selection"})
}
pub(super) fn interpret(events: &[Value], index: usize) -> Value {
    let event = &events[index];
    let request = event["request"].as_str().unwrap();
    let pid = u8::from_str_radix(&request[2..], 16).unwrap();
    let protocol = event["protocol"].as_u64().unwrap() as u8;
    let parsed = match parse(event) {
        Ok(p) => p,
        Err(e) => {
            return json!({"request":request,"protocol":protocol,"status":"capture_parse_error","groups":[],"identity_relationships":relationships(&[]),"parse_issue":e,"incomplete":[],"vehicle_verified":false,"limits":LIMITS});
        }
    };
    let messages = parsed["messages"].as_array().unwrap();
    let incomplete = parsed["incomplete"].as_array().unwrap();
    let ecus: BTreeSet<_> = messages
        .iter()
        .chain(incomplete.iter())
        .filter_map(|m| m["ecu"].as_str())
        .collect();
    let mut groups = vec![];
    for ecu in ecus {
        let replies: Vec<_> = messages
            .iter()
            .enumerate()
            .filter(|(_, m)| m["ecu"] == ecu)
            .collect();
        let positives: Vec<_> = replies
            .iter()
            .filter(|(_, m)| m["status"] == "positive_response")
            .collect();
        let mut row = json!({"ecu":ecu,"message_indices":replies.iter().map(|(i,_)|i).collect::<Vec<_>>(),"status":"identity_reply_missing","records":[],"reported_count":null,"count_evidence":null,"sequence_observed":[],"sequence_reordered":false});
        let mut issues = vec![];
        if incomplete.iter().any(|m| m["ecu"] == ecu) {
            issues.push("incomplete_same_address_stream");
        }
        if positives.len() != replies.len() {
            issues.push("nonpositive_or_mismatched_same_address_reply");
        }
        let payloads: Vec<_> = positives
            .iter()
            .map(|(_, m)| elm_capture::bytes(m["payload"].as_str().unwrap()).unwrap())
            .collect();
        let mut data = None;
        if pid % 2 == 1 {
            if payloads.len() != 1 || payloads[0].len() != 3 {
                issues.push("malformed_or_duplicate_count_reply");
            } else {
                let n = payloads[0][2];
                row["reported_count"] = json!(n);
                let valid = if protocol >= 6 {
                    n == 1
                } else if pid == 1 {
                    n == 5
                } else {
                    n > 0 && (pid != 3 || n % 4 == 0)
                };
                if !valid {
                    issues.push("invalid_message_count");
                }
            }
        } else if protocol >= 6 {
            if payloads.len() != 1 || payloads[0].len() < 3 {
                issues.push("malformed_or_duplicate_CAN_identity_reply");
            } else {
                let p = &payloads[0];
                let n = p[2] as usize;
                let width = match pid {
                    2 => 17,
                    4 => 16,
                    _ => 4,
                };
                row["reported_count"] = json!(n);
                if n == 0 || (pid == 2 && n != 1) || p.len() != 3 + n * width {
                    issues.push("CAN_item_count_length_mismatch");
                } else {
                    data = Some(p[3..].to_vec());
                }
            }
        } else {
            let c = count(events, index, protocol, ecu, pid);
            let n = c["value"].as_u64().map(|v| v as usize);
            row["reported_count"] = c["value"].clone();
            row["count_evidence"] = c.clone();
            if c["status"] != "observed_earlier_count" {
                issues.push(match c["status"].as_str().unwrap() {
                    "missing_earlier_count" => "missing_earlier_count",
                    "unattributed_earlier_count_parse_error" => {
                        "unattributed_earlier_count_parse_error"
                    }
                    "multiple_earlier_count_events" => "multiple_earlier_count_events",
                    "count_reply_not_positive_or_malformed" => {
                        "count_reply_not_positive_or_malformed"
                    }
                    _ => "count_reply_missing_ambiguous_or_partial",
                });
            }
            if n.is_some_and(|n| {
                !(if pid == 2 {
                    n == 5
                } else {
                    n > 0 && (pid != 4 || n % 4 == 0)
                })
            }) {
                issues.push("invalid_message_count");
            }
            if payloads.iter().any(|p| p.len() != 7) {
                issues.push("legacy_block_length_mismatch");
            }
            let sequence: Vec<_> = payloads.iter().filter_map(|p| p.get(2).copied()).collect();
            let mut ordered = sequence.clone();
            ordered.sort();
            row["sequence_observed"] = json!(sequence);
            if n.is_none_or(|n| {
                ordered.iter().map(|v| usize::from(*v)).collect::<Vec<_>>()
                    != (1..=n).collect::<Vec<_>>()
            }) {
                issues.push("legacy_sequence_missing_duplicate_or_outside_count");
            }
            if issues.is_empty() {
                row["sequence_reordered"] = json!(sequence != ordered);
                let mut sorted = payloads.iter().collect::<Vec<_>>();
                sorted.sort_by_key(|p| p[2]);
                let mut bytes: Vec<_> =
                    sorted.iter().flat_map(|p| p[3..].iter().copied()).collect();
                if pid == 2 {
                    if bytes[..3] != [0, 0, 0] {
                        issues.push("legacy_VIN_fill_not_zero");
                    }
                    bytes.drain(..3);
                }
                data = Some(bytes);
            }
        }
        row["issues"] = json!(issues);
        row["status"] = json!(if !issues.is_empty() {
            "identity_held"
        } else if pid % 2 == 1 {
            "message_count_observed"
        } else {
            "identity_observed_unverified"
        });
        if issues.is_empty()
            && let Some(data) = data
        {
            row["records"] = json!(records(pid, &data));
        }
        groups.push(row);
    }
    let status = if groups.is_empty() {
        "missing_identity_reply"
    } else if groups
        .iter()
        .any(|g| g["status"] == "identity_observed_unverified")
    {
        "identity_observed_unverified"
    } else if groups
        .iter()
        .any(|g| g["status"] == "message_count_observed")
    {
        "message_count_observed"
    } else {
        "identity_held"
    };
    json!({"status":status,"request":request,"protocol":protocol,"identity_relationships":relationships(&groups),"groups":groups,"parse_issue":null,"incomplete":incomplete,"vehicle_verified":false,"limits":LIMITS})
}
fn calibration_matches(root: &Path, groups: &[Value], claim: &Value) -> Result<Value, ApiError> {
    let review: Value = serde_json::from_slice(CAL_REVIEW).map_err(|_| unavailable())?;
    let doc = &review["document"];
    verified(
        root,
        &format!(
            "manufacturer-references/toyota-calibrations/{}",
            doc["file"].as_str().ok_or_else(unavailable)?
        ),
        doc["sha256"].as_str().ok_or_else(unavailable)?,
    )?;
    Ok(calibration_candidates(&review, groups, claim))
}
fn calibration_candidates(review: &Value, groups: &[Value], claim: &Value) -> Value {
    let doc = &review["document"];
    let configs = review["configurations"].as_array().unwrap();
    let mut results = vec![];
    for group in groups {
        let ids: Vec<_> = group["records"]
            .as_array()
            .unwrap()
            .iter()
            .filter_map(|r| r["calibration_id"].as_str())
            .collect();
        let mut matches = vec![];
        let mut sets = vec![];
        for id in &ids {
            let mut candidates = vec![];
            let mut set = BTreeSet::new();
            for (i, row) in configs.iter().enumerate() {
                if row["previous_calibration_ids"]
                    .as_array()
                    .unwrap()
                    .iter()
                    .chain(row["new_calibration_ids"].as_array().unwrap())
                    .any(|v| v == id)
                {
                    set.insert(i);
                    candidates.push(json!({"source_row":i,"configuration":row,"claim_dataset_matches":claim["dataset"]==row["dataset"],"claim_year_matches":row["model_years"].as_array().unwrap().contains(&claim["year"])}));
                }
            }
            sets.push(set);
            matches.push(json!({"calibration_id":id,"candidates":candidates}));
        }
        let common = sets
            .iter()
            .cloned()
            .reduce(|a, b| a.intersection(&b).copied().collect())
            .unwrap_or_default();
        let status = if ids.is_empty() {
            "missing_identity"
        } else if sets.iter().any(BTreeSet::is_empty) {
            "missing_source_match"
        } else if common.is_empty() {
            "conflicting_source_matches"
        } else if common.len() > 1 {
            "shared_source_candidates"
        } else {
            "single_source_candidate_unverified"
        };
        results.push(json!({"ecu":group["ecu"],"status":status,"observations":matches,"common_source_rows":common}));
    }
    json!({"scope":"Toyota_T-SB-0247-12_Rev1_only","groups":results,"review_sha256":hash(CAL_REVIEW),"source":doc,"vehicle_verified":false,"selected_vehicle":null,"selected_engine":null,"firmware_fingerprints":"not_compared_no_standard_to_source_prefix_contract","CVN_matching":"not_established"})
}
pub(super) fn analyze(root: &Path, doc: &Value, index: usize) -> Result<Value, ApiError> {
    let events = doc["events"].as_array().ok_or_else(ApiError::invalid)?;
    let source = sources(root, REVIEW)?;
    let mut out = interpret(events, index);
    out["source"] = source;
    out["decoder_sha256"] = json!(hash(include_bytes!("standard_identity.rs")));
    out["transport_decoder_sha256"] = json!(hash(include_bytes!("elm_capture.rs")));
    if events[index]["request"] == "0904" {
        out["source_candidates"] = match calibration_matches(
            root,
            out["groups"].as_array().unwrap(),
            &doc["vehicle"],
        ) {
            Ok(candidates) => candidates,
            Err(_) => json!({"status":"calibration_reference_unavailable","available":false,
                    "source_issue":"missing_or_failed_reference_integrity","source":serde_json::from_slice::<Value>(CAL_REVIEW).map_err(|_|unavailable())?["document"],"review_sha256":hash(CAL_REVIEW),
                    "selected_vehicle":null,"selected_engine":null,"vehicle_verified":false,"scope":"Toyota_T-SB-0247-12_Rev1_only"}),
        };
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn vectors() -> Value {
        serde_json::from_str(include_str!(
            "../../diagnostics/standard-identity-vectors.json"
        ))
        .unwrap()
    }
    #[test]
    fn reviewed_source_vectors_and_python_parity() {
        let output=std::process::Command::new("python3").current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
            .args(["-c","import json;from diagnostics import standard_identity as s;v=json.load(open('diagnostics/standard-identity-vectors.json'));print(json.dumps([s.interpret(c['events'],c['event_index']) for c in v['cases']]))"]).output().unwrap();
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        let expected: Vec<Value> = serde_json::from_slice(&output.stdout).unwrap();
        for (case, mut python) in vectors()["cases"].as_array().unwrap().iter().zip(expected) {
            let mut result = interpret(
                case["events"].as_array().unwrap(),
                case["event_index"].as_u64().unwrap() as usize,
            );
            if case["transport_error"] == true {
                assert_eq!(result["status"], case["expected_status"]);
                assert_eq!(result["groups"], json!([]));
                assert!(!result["parse_issue"].is_null());
                assert!(!python["parse_issue"].is_null());
                result["parse_issue"] = Value::Null;
                python["parse_issue"] = Value::Null;
            } else {
                assert_eq!(
                    result["groups"][0]["status"], case["expected_status"],
                    "{}",
                    case["name"]
                );
            }
            if !case["expected_raw_hex"].is_null() {
                assert_eq!(
                    result["groups"][0]["records"][0]["raw_hex"],
                    case["expected_raw_hex"]
                );
            }
            assert_eq!(result, python, "{}", case["name"]);
        }
    }
    #[test]
    fn earlier_counts_are_scoped_to_complete_responder_before_ambiguity() {
        let vectors = vectors();
        for case in vectors["cases"].as_array().unwrap().iter().filter(|c| {
            c["name"]
                .as_str()
                .unwrap()
                .starts_with("independent_responder_count_")
        }) {
            let r = interpret(case["events"].as_array().unwrap(), 2);
            let group = &r["groups"][0];
            assert_eq!(group["status"], "identity_observed_unverified");
            assert_eq!(group["count_evidence"]["event_indices"], json!([0]));
            assert_eq!(group["records"][0]["raw_hex"], case["expected_raw_hex"]);
        }
        let case = vectors["cases"]
            .as_array()
            .unwrap()
            .iter()
            .find(|c| c["name"] == "unattributable_malformed_count")
            .unwrap();
        let r = interpret(case["events"].as_array().unwrap(), 2);
        assert_eq!(
            r["groups"][0]["count_evidence"]["status"],
            "unattributed_earlier_count_parse_error"
        );
        assert_eq!(
            r["groups"][0]["count_evidence"]["unattributed_count_event_indices"],
            json!([1])
        );
        assert_eq!(r["groups"][0]["records"], json!([]));
    }
    #[test]
    fn source_matching_missing_shared_conflicting_and_claims_are_independent() {
        let mut review: Value = serde_json::from_slice(CAL_REVIEW).unwrap();
        for i in 0..2 {
            review["configurations"][i]["previous_calibration_ids"]
                .as_array_mut()
                .unwrap()
                .push(json!("SHARED"));
        }
        for (ids, status) in [
            (vec![], "missing_identity"),
            (vec!["UNKNOWN"], "missing_source_match"),
            (vec!["SHARED"], "shared_source_candidates"),
            (vec!["30717000", "30677000"], "conflicting_source_matches"),
            (vec!["30677000"], "single_source_candidate_unverified"),
        ] {
            let groups = json!([{"ecu":"7E8","records":ids.iter().map(|id|json!({"calibration_id":id})).collect::<Vec<_>>()}]);
            let r = calibration_candidates(
                &review,
                groups.as_array().unwrap(),
                &json!({"dataset":"Ford-F-150","year":2000}),
            );
            assert_eq!(r["groups"][0]["status"], status);
            assert!(r["selected_vehicle"].is_null());
            assert!(r["selected_engine"].is_null());
            if ids == vec!["30677000"] {
                assert_eq!(
                    r["groups"][0]["observations"][0]["candidates"][0]["claim_dataset_matches"],
                    false
                );
                assert_eq!(
                    r["groups"][0]["observations"][0]["candidates"][0]["claim_year_matches"],
                    false
                );
            }
        }
    }
    #[test]
    fn vin_checkdigit_syntax_and_unknown_calibration_bytes_are_distinct() {
        for (raw, syntax, status) in [
            ("1M8GDM9AXKP042788", true, "matches"),
            ("1M8GDM9A0KP042788", true, "mismatch"),
            ("1M8GDM9AIKP042788", false, "not_evaluated_invalid_syntax"),
            ("1m8GDM9AXKP042788", false, "not_evaluated_invalid_syntax"),
        ] {
            let r = vin(raw.as_bytes());
            assert_eq!(r["syntax_valid"], syntax);
            assert_eq!(r["check_digit_status"], status);
            assert_eq!(r["vehicle_identity_verified"], false);
        }
        assert!(records(4, b"A\0B\0\0\0\0\0\0\0\0\0\0\0\0\0")[0]["calibration_id"].is_null());
        assert_eq!(
            records(6, &[0, 0, 0, 0])[0]["calibration_verification_number_hex"],
            "00000000"
        );
    }
    #[test]
    fn missing_shared_and_conflicting_observed_identifiers_remain_explicit() {
        let vector = vectors();
        let mut event = vector["cases"][10]["events"][0].clone();
        let text = event["text"].as_str().unwrap().to_owned();
        event["text"] = json!(text.clone() + &text.replace("7E8", "7E9"));
        let r = interpret(&[event.clone()], 0);
        assert_eq!(
            r["identity_relationships"]["shared_observed_identifiers"]
                .as_array()
                .unwrap()
                .len(),
            1
        );
        event["text"] =
            json!(text.clone() + &text.replace("7E8", "7E9").replace("32333637", "32333638"));
        assert_eq!(
            interpret(&[event], 0)["identity_relationships"]["VIN_conflict_status"],
            "conflicting_observed_VINs"
        );
    }
    #[test]
    fn source_hash_and_symlink_corruption_are_rejected() {
        let root = tempfile::tempdir().unwrap();
        let file = root.path().join("source");
        std::fs::write(&file, b"source").unwrap();
        let review = json!({"source_sha256":{"source":hash(b"source")},"sources":[]}).to_string();
        assert!(sources(root.path(), review.as_bytes()).is_ok());
        std::fs::write(&file, b"corrupt").unwrap();
        assert!(sources(root.path(), review.as_bytes()).is_err());
        std::fs::remove_file(&file).unwrap();
        let actual = root.path().join("actual");
        std::fs::write(&actual, b"source").unwrap();
        std::os::unix::fs::symlink(actual, file).unwrap();
        assert!(sources(root.path(), review.as_bytes()).is_err());
    }
    #[test]
    fn native_owner_and_raw_hash_gate_precedes_source_access() {
        let data = tempfile::tempdir().unwrap();
        let absent_source = tempfile::tempdir().unwrap();
        let doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"car","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":vectors()["cases"][10]["events"]});
        let receipt = phone_diagnostics::retain_test(
            data.path(),
            "owner",
            serde_json::from_value(doc).unwrap(),
        )
        .unwrap();
        let id = receipt["capture_id"].as_str().unwrap();
        let args = json!({"capture_id":id,"event_index":0,"message_offset":0});
        let r = phone_analysis::query_with_roots(
            Some(absent_source.path()),
            data.path(),
            &args,
            "other-owner",
        )
        .unwrap();
        assert_eq!(r["results"], json!([]));
        assert!(
            phone_analysis::query_with_roots(
                Some(absent_source.path()),
                data.path(),
                &args,
                "owner"
            )
            .is_err()
        );
        let mut injected = args.clone();
        injected["owner"] = json!("owner");
        assert!(
            phone_analysis::query_with_roots(
                Some(absent_source.path()),
                data.path(),
                &injected,
                "other-owner"
            )
            .is_err()
        );
        std::fs::write(
            data.path().join("captures").join(format!("{id}.json")),
            b"{}",
        )
        .unwrap();
        assert!(
            phone_analysis::query_with_roots(
                Some(absent_source.path()),
                data.path(),
                &args,
                "owner"
            )
            .is_err()
        );
    }
    #[test]
    #[ignore = "Requires retained pinned source catalog; run explicitly with GARAGEAID_TEST_CATALOG"]
    fn retained_sources_authenticated_native_and_helper_identity() {
        let source = std::env::var("GARAGEAID_TEST_CATALOG").expect("GARAGEAID_TEST_CATALOG");
        let source = Path::new(&source);
        let data = tempfile::tempdir().unwrap();
        sources(source, REVIEW).unwrap();
        let public_sources = tempfile::tempdir().unwrap();
        let review: Value = serde_json::from_slice(REVIEW).unwrap();
        for path in review["source_sha256"].as_object().unwrap().keys() {
            let destination = public_sources.path().join(path);
            std::fs::create_dir_all(destination.parent().unwrap()).unwrap();
            std::fs::copy(source.join(path), destination).unwrap();
        }

        for case in vectors()["cases"].as_array().unwrap() {
            let doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"one-car","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":case["events"]});
            let owner = "12345678-1234-4234-8234-123456789abc";
            let receipt = phone_diagnostics::retain_test(
                data.path(),
                owner,
                serde_json::from_value(doc.clone()).unwrap(),
            )
            .unwrap();
            let id = receipt["capture_id"].as_str().unwrap();
            let args =
                json!({"capture_id":id,"event_index":case["event_index"],"message_offset":0});
            let result =
                phone_analysis::query_with_roots(Some(source), data.path(), &args, owner).unwrap();
            if case["transport_error"] == true {
                assert_eq!(result["status"], "capture_parse_error");
                assert_eq!(
                    result["standard_identity"]["status"],
                    case["expected_status"]
                );
                assert_eq!(result["standard_identity"]["groups"], json!([]));
            } else {
                assert_eq!(
                    result["standard_identity"]["groups"][0]["status"], case["expected_status"],
                    "{}",
                    case["name"]
                );
            }
            assert_eq!(result["vehicle_claim"], doc["vehicle"]);
            assert_eq!(result["raw_capture_integrity_verified"], true);
            assert_eq!(result["capture_id"], id);
            assert_eq!(
                result["standard_identity"]["source"]["source_integrity_verified"],
                true
            );
            let output=std::process::Command::new("python3").current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap()).args(["-c", "import json,sys;from pathlib import Path;from diagnostics import mcp;print(json.dumps(mcp.call('diagnostic_capture_identity',{'capture_id':sys.argv[3],'event_index':int(sys.argv[4])},Path(sys.argv[1]),capture_root=Path(sys.argv[2]),capture_owner=sys.argv[5])))",source.to_str().unwrap(),data.path().to_str().unwrap(),id,&case["event_index"].to_string(),owner]).output().unwrap();
            assert!(
                output.status.success(),
                "{}",
                String::from_utf8_lossy(&output.stderr)
            );
            let helper: Value = serde_json::from_slice(&output.stdout).unwrap();
            assert_eq!(result["standard_identity"]["groups"], helper["groups"]);
            assert_eq!(
                result["standard_identity"]["source_candidates"],
                helper["source_candidates"]
            );
            assert_eq!(
                result["standard_identity"]["identity_relationships"],
                helper["identity_relationships"]
            );
            if case["name"] == "retained_Toyota_exact_CALID" {
                let r = phone_analysis::query_with_roots(
                    Some(public_sources.path()),
                    data.path(),
                    &args,
                    owner,
                )
                .unwrap();
                assert_eq!(
                    r["standard_identity"]["groups"][0]["records"][0]["calibration_id"],
                    "30677000"
                );
                assert_eq!(
                    r["standard_identity"]["source_candidates"]["status"],
                    "calibration_reference_unavailable"
                );
                let cal: Value = serde_json::from_slice(CAL_REVIEW).unwrap();
                let file = public_sources
                    .path()
                    .join("manufacturer-references/toyota-calibrations")
                    .join(cal["document"]["file"].as_str().unwrap());
                std::fs::create_dir_all(file.parent().unwrap()).unwrap();
                std::fs::write(file, b"corrupt").unwrap();
                let r = phone_analysis::query_with_roots(
                    Some(public_sources.path()),
                    data.path(),
                    &args,
                    owner,
                )
                .unwrap();
                assert_eq!(
                    r["standard_identity"]["groups"][0]["records"][0]["calibration_id"],
                    "30677000"
                );
                assert_eq!(
                    r["standard_identity"]["source_candidates"]["status"],
                    "calibration_reference_unavailable"
                );
            }
        }
    }
}
