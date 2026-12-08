//! Reviewed retained classic emissions observations; no acquisition or writes.
use super::*;
use serde_json::{Value, json};
use std::path::Path;

const REVIEW: &[u8] = include_bytes!("../../diagnostics/readiness-reviews.json");
const LIMITS: &str = "Each retained reply/ECU remains separate. Legacy DTC replies are fragments without total count, ordering or complete-list proof; checksum bytes are retained and unchecked. Legacy Service0A is unreviewed. No data or a negative response is not zero faults or unsupported readiness. Codes identify reported faults, not failed parts or repairs. No healthy vehicle, inspection eligibility, recent code-clear proof, installed identity, complete module scan, connection, DTC clearing or writes. PID41 and OBDonUDS are outside this review.";
pub(super) fn selected(request: &str) -> bool {
    matches!(request, "03" | "07" | "0A" | "0101")
}
fn readiness_source() -> Value {
    let r: Value = serde_json::from_slice(REVIEW).unwrap();
    json!({"review_file":"readiness-reviews.json","review_sha256":format!("{:x}",Sha256::digest(REVIEW)),"sources":r["sources"],"source_sha256":r["source_sha256"],"original_evidence_rechecked_by_this_decode":false})
}
pub(super) fn audit(root: &Path, request: &str) -> Result<Value, ApiError> {
    if request != "0101" {
        return freeze_frame::audit(root);
    }
    let r: Value = serde_json::from_slice(REVIEW).map_err(|_| ApiError::invalid())?;
    for (name, digest) in r["source_sha256"]
        .as_object()
        .ok_or_else(ApiError::invalid)?
    {
        core_readings::read(&root.join(name), digest.as_str(), 10 * 1024 * 1024)?;
    }
    Ok(json!({"source_integrity_verified":true,"layout_source":readiness_source()}))
}
fn monitor(name: Option<&str>, support: bool, incomplete: bool, location: String) -> Value {
    json!({"name":name,"bit_location":location,"support_bit":support,"incomplete_bit":incomplete,
        "supported":name.map(|_|support),"complete":if name.is_some() && support {Some(!incomplete)} else {None},
        "status":if name.is_none(){"uninterpreted_bit_position"}else if !support{"not_supported"}else if incomplete{"incomplete"}else{"complete"},
        "unsupported_incomplete_bit_set":name.is_some() && !support && incomplete})
}
pub(super) fn interpret(request: &str, protocol: u8, data: &[u8]) -> Result<Value, String> {
    if !selected(request) || !(1..=9).contains(&protocol) || data.is_empty() {
        return Err("invalid_emissions_input".into());
    }
    let service = if request == "0101" {
        1
    } else {
        u8::from_str_radix(request, 16).unwrap()
    };
    let mut out = json!({"payload":elm_capture::hex(data),"vehicle_verified":false,"healthy_assessment":null,"inspection_pass":null,"live_vehicle_connection":false,"limits":LIMITS});
    if service != 1 {
        out["request"] = json!(request);
        out["protocol"] = json!(protocol);
        out["fault_category"] = json!(match service {
            3 => "stored",
            7 => "pending",
            _ => "permanent",
        });
    }
    if data[0] == 0x7f {
        if data.len() != 3 || data[1] != service {
            return Err("malformed_or_mismatched_negative_response".into());
        }
        out["status"] = json!(if data[2] == 0x78 && service != 1 {
            "response_pending"
        } else {
            "negative_response"
        });
        out["negative_response_code"] = json!(format!("{:02X}", data[2]));
        out["support_conclusion"] = json!("unknown");
        return Ok(out);
    }
    if data[0] != service + 0x40 {
        return Err("positive_service_differs_from_request".into());
    }
    out["status"] = json!("positive_response");
    if service == 1 {
        if data.len() != 6 || data[1] != 1 {
            return Err("expected_4101_and_exactly_four_data_bytes".into());
        }
        let [a, b, c, d]: [u8; 4] = data[2..].try_into().unwrap();
        let compression = b & 8 != 0;
        let mut monitors = vec![];
        for (bit, name) in ["misfire", "fuel_system", "components"]
            .into_iter()
            .enumerate()
        {
            monitors.push(monitor(
                Some(name),
                b & (1 << bit) != 0,
                b & (1 << (bit + 4)) != 0,
                format!("B{bit}/B{}", bit + 4),
            ));
        }
        let names = if compression {
            [
                Some("nmhc_catalyst"),
                Some("nox_scr_aftertreatment"),
                None,
                Some("boost_pressure"),
                None,
                Some("exhaust_gas_sensor"),
                Some("pm_filter"),
                Some("egr_vvt_system"),
            ]
        } else {
            [
                Some("catalyst"),
                Some("heated_catalyst"),
                Some("evaporative_system"),
                Some("secondary_air_system"),
                None,
                Some("oxygen_sensor"),
                Some("oxygen_sensor_heater"),
                Some("egr_vvt_system"),
            ]
        };
        for (bit, name) in names.into_iter().enumerate() {
            monitors.push(monitor(
                name,
                c & (1 << bit) != 0,
                d & (1 << bit) != 0,
                format!("C{bit}/D{bit}"),
            ));
        }
        out["kind"] = json!("monitor_status_since_DTCs_cleared");
        out["pid"] = json!(1);
        out["data_hex"] = json!(elm_capture::hex(&data[2..]));
        out["MIL_commanded_on"] = json!(a & 128 != 0);
        out["reported_emissions_DTC_count"] = json!(a & 127);
        out["monitor_layout"] = json!(if compression {
            "compression_ignition"
        } else {
            "spark_ignition"
        });
        out["reserved_B7_set"] = json!(b & 128 != 0);
        out["supported_incomplete_monitors"] = json!(
            monitors
                .iter()
                .filter(|m| m["status"] == "incomplete")
                .map(|m| m["name"].clone())
                .collect::<Vec<_>>()
        );
        out["uninterpreted_set_positions"] = json!(
            monitors
                .iter()
                .filter(|m| m["name"].is_null()
                    && (m["support_bit"] == true || m["incomplete_bit"] == true))
                .map(|m| m["bit_location"].clone())
                .collect::<Vec<_>>()
        );
        out["monitors"] = json!(monitors);
        out["layout_source"] = readiness_source();
    } else {
        if protocol < 6 && service == 10 {
            out["status"] = json!("layout_not_reviewed");
            out["codes"] = Value::Null;
            out["reason"] = json!("Legacy Service0A layout is not established by retained sources");
            return Ok(out);
        }
        let (count, body, layout) = if protocol >= 6 {
            if data.len() < 2 || data.len() != 2 + usize::from(data[1]) * 2 {
                return Err("CAN_DTC_count_length_disagrees".into());
            }
            (
                Some(data[1]),
                &data[2..],
                "CAN_count_plus_two_byte_identifiers",
            )
        } else {
            if data.len() != 7 {
                return Err("legacy_fragment_requires_three_two_byte_slots".into());
            }
            (None, &data[1..], "legacy_three_slots_without_count")
        };
        let mut codes = vec![];
        let mut slots = vec![];
        for (slot, pair) in body.chunks_exact(2).enumerate() {
            let raw = u16::from_be_bytes(pair.try_into().unwrap());
            if raw == 0 && count.is_some() {
                return Err("CAN_count_includes_empty_identifier".into());
            }
            let code = (raw != 0).then(|| {
                format!(
                    "{}{:04X}",
                    ["P", "C", "B", "U"][(raw >> 14) as usize],
                    raw & 0x3fff
                )
            });
            if let Some(c) = &code {
                codes.push(c.clone());
            }
            slots.push(json!({"slot":slot,"raw_hex":elm_capture::hex(pair),"code":code,"status":if raw==0{"empty_legacy_slot"}else{"reported_code"}}));
        }
        let duplicates: std::collections::BTreeSet<_> = codes
            .iter()
            .filter(|c| codes.iter().filter(|x| x == c).count() > 1)
            .cloned()
            .collect();
        out["layout"] = json!(layout);
        out["reported_count"] = json!(count);
        out["decoded_count"] = json!(codes.len());
        out["codes"] = json!(codes);
        out["slots"] = json!(slots);
        out["duplicate_codes"] = json!(duplicates);
        out["complete_list_in_this_application_reply"] = json!(count.is_some());
        out["empty_fragment_does_not_prove_no_other_replies"] = json!(count.is_none());
    }
    Ok(out)
}
pub(super) fn row(
    doc: &Value,
    index: usize,
    message: &Value,
    matching: usize,
    incomplete: bool,
) -> Value {
    let e = &doc["events"][index];
    let request = e["request"].as_str().unwrap();
    let mut out = json!({"status":message["status"],"interpretation":null,"selected_value":null,"same_address_stream_complete":!incomplete && matching==1 && (request=="0101" || e["protocol"].as_u64().unwrap()>=6),"complete_vehicle_fault_inventory":false});
    if message["status"] == "does_not_match_request" {
        return out;
    }
    match elm_capture::bytes(message["payload"].as_str().unwrap())
        .and_then(|p| interpret(request, e["protocol"].as_u64().unwrap() as u8, &p))
    {
        Err(issue) => {
            out["status"] = json!("emissions_decode_error");
            out["decode_issue"] = json!(issue);
        }
        Ok(observation) => {
            out["status"] = if observation["negative_response_code"] == "78" {
                json!("response_pending")
            } else {
                observation["status"].clone()
            };
            if request == "0101" {
                out["support"] = phone_analysis::support(
                    doc["events"].as_array().unwrap(),
                    index,
                    e["protocol"].as_u64().unwrap() as u8,
                    message["ecu"].as_str().unwrap(),
                    1,
                );
            }
            out["interpretation"] = observation;
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    pub(super) fn vectors() -> Value {
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap();
        let output = runtime.block_on(async {
            tokio::time::timeout(
                Duration::from_secs(30),
                tokio::process::Command::new("python3")
                    .kill_on_drop(true)
                    .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
                    .args(["-m", "diagnostics.fault_readiness_vectors"])
                    .output(),
            )
            .await
            .expect("fault/readiness vectors exceeded 30 seconds")
            .unwrap()
        });
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        serde_json::from_slice(&output.stdout).unwrap()
    }
    #[test]
    fn readiness_support_stays_with_earlier_full_address_and_protocol() {
        let bitmap = json!({"protocol":6,"request":"0100","text":"7E8 06 41 00 80 00 00 00\r7E9 06 41 00 00 00 00 00\r"});
        let readiness = json!({"protocol":6,"request":"0101","text":"7E8 06 41 01 83 07 01 01\r7E9 06 41 01 00 08 01 00\r"});
        let doc = json!({"events":[bitmap.clone(),readiness.clone()]});
        let result = phone_analysis::analyze(&doc, 1, 0, None).unwrap();
        assert_eq!(
            result["results"][0]["support"]["status"],
            "advertised_in_earlier_same_address_reply"
        );
        assert_eq!(result["results"][1]["support"]["status"], "not_advertised");
        assert_eq!(
            result["results"][0]["interpretation"]["supported_incomplete_monitors"],
            json!(["catalyst"])
        );
        assert_eq!(
            result["results"][1]["interpretation"]["monitor_layout"],
            "compression_ignition"
        );
        for events in [
            json!([readiness.clone(), bitmap.clone()]),
            json!([{"protocol":8,"request":"0100","text":bitmap["text"]},readiness.clone()]),
        ] {
            let index = if events[0]["request"] == "0101" { 0 } else { 1 };
            let result =
                phone_analysis::analyze(&json!({"events":events}), index, 0, None).unwrap();
            assert_eq!(
                result["results"][0]["support"]["status"],
                "missing_earlier_bitmap_request"
            );
        }
    }
    #[test]
    fn faults_pages_keep_stream_ambiguity_and_legacy_completeness_visible() {
        let mut text = String::new();
        for ecu in 0x700..0x719 {
            text.push_str(&format!("{ecu:03X} 02 43 00\r"));
        }
        text.push_str("700 02 43 00\r701 10 08 43 03 01 30 C1 23\r");
        let doc = json!({"events":[{"protocol":6,"request":"03","text":text}]});
        let first = phone_analysis::analyze(&doc, 0, 0, None).unwrap();
        assert_eq!(first["next_message_offset"], 20);
        assert_eq!(first["results"][0]["same_address_stream_complete"], false);
        assert_eq!(first["results"][1]["same_address_stream_complete"], false);
        assert_eq!(first["results"][2]["same_address_stream_complete"], true);
        let last = phone_analysis::analyze(&doc, 0, 20, None).unwrap();
        assert_eq!(last["results"].as_array().unwrap().len(), 6);
        assert_eq!(last["results"][5]["same_address_stream_complete"], false);
        assert!(last["next_message_offset"].is_null());
        assert!(phone_analysis::analyze(&doc, 0, 26, None).is_err());
        let doc =
            json!({"events":[{"protocol":2,"request":"03","text":"486B1043000000000000AA\r"}]});
        let result = phone_analysis::analyze(&doc, 0, 0, None).unwrap();
        assert_eq!(result["results"][0]["same_address_stream_complete"], false);
        assert_eq!(
            result["results"][0]["interpretation"]["complete_list_in_this_application_reply"],
            false
        );
        assert_eq!(
            result["results"][0]["reply"]["checksum_checked_by_this_module"],
            false
        );
    }
    #[test]
    #[ignore = "Requires public priority pack; run explicitly with GARAGEAID_TEST_PUBLIC_CATALOG"]
    fn public_pack_fault_sources_fail_closed_while_readiness_sources_execute() {
        let public =
            std::env::var("GARAGEAID_TEST_PUBLIC_CATALOG").expect("GARAGEAID_TEST_PUBLIC_CATALOG");
        let root = Path::new(&public);
        assert!(
            !root
                .join("protocol-references/j1979-2002/j1979-2002.pdf")
                .exists()
        );
        let data = tempfile::tempdir().unwrap();
        let doc = json!({"schema_version":1,"origin":"local_reader_unverified","vehicle":{"reference":"public-fault-readiness","dataset":"Ford-F-150","year":2000},"adapter":"simulator","events":[
            {"observed_at":"2026-12-07T12:00:00Z","protocol":6,"request":"03","text":"7E8 04 43 01 01 30\r"},
            {"observed_at":"2026-12-07T12:00:00Z","protocol":6,"request":"0101","text":"7E8 06 41 01 83 07 01 01\r"}]});
        let receipt = phone_diagnostics::retain_test(
            data.path(),
            "owner",
            serde_json::from_value(doc).unwrap(),
        )
        .unwrap();
        let mut args =
            json!({"capture_id":receipt["capture_id"],"event_index":0,"message_offset":0});
        let error =
            phone_analysis::query_with_roots(Some(root), data.path(), &args, "owner").unwrap_err();
        assert_eq!(error.status, StatusCode::SERVICE_UNAVAILABLE);
        args["event_index"] = json!(1);
        let r = phone_analysis::query_with_roots(Some(root), data.path(), &args, "owner").unwrap();
        assert_eq!(r["source_integrity_verified"], true);
        assert_eq!(
            r["results"][0]["interpretation"]["supported_incomplete_monitors"],
            json!(["catalyst"])
        );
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
    fn reviewed_python_fault_readiness_and_parser_parity() {
        let cases = vectors();
        for case in cases.as_array().unwrap() {
            let doc = json!({"events":case["events"]});
            let e = &doc["events"][0];
            let parsed = elm_capture::parse(
                e["text"].as_str().unwrap(),
                e["protocol"].as_u64().unwrap() as u8,
                e["request"].as_str().unwrap(),
            )
            .unwrap();
            for key in ["capture_complete", "incomplete", "adapter_messages"] {
                assert_eq!(parsed[key], case["parsed"][key], "{} {key}", case["name"]);
            }
            let result = phone_analysis::analyze(&doc, 0, 0, None).unwrap();
            assert_eq!(
                result["results"].as_array().unwrap().len(),
                case["expected"].as_array().unwrap().len(),
                "{}",
                case["name"]
            );
            for (i, expected) in case["expected"].as_array().unwrap().iter().enumerate() {
                let row = &result["results"][i];
                assert_eq!(row["reply"]["ecu"], case["parsed"]["messages"][i]["ecu"]);
                assert_eq!(
                    row["reply"]["payload"],
                    case["parsed"]["messages"][i]["payload"]
                );
                if expected.is_null() {
                    assert!(row["interpretation"].is_null(), "{}", case["name"]);
                    continue;
                }
                for (key, value) in expected.as_object().unwrap() {
                    if ["limits", "layout_source", "layout_sources", "catalog_ready"]
                        .contains(&key.as_str())
                    {
                        continue;
                    }
                    assert_eq!(&row["interpretation"][key], value, "{} {key}", case["name"]);
                }
                assert!(row["selected_value"].is_null());
            }
        }
        println!(
            "{} generated retained fault/readiness parser/semantic cases passed",
            cases.as_array().unwrap().len()
        );
    }
}
