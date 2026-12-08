//! On-demand owner-scoped analysis of retained replies; never starts a reader.
use super::*;
use serde_json::{Value, json};
use std::path::Path;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    capture_id: String,
    event_index: u8,
    message_offset: u32,
}
const LIMITS: &str = "Owner-supplied standard OBD interpretation candidates. Reported protocol/address and vehicle labels are unverified. Source ranges are encoding limits, not healthy ranges. Legacy checksum bytes are retained but unchecked. No outgoing route/session identity, installed engine/ECU fitment, complete module scan, vehicle connection, persistent derived observation or programming operation is established. Fault/readiness observations are per reply, with explicit support and completeness; no inspection eligibility or health verdict. Retained Service02 frame00 quantities require earlier cause and support evidence from the same full ECU address/protocol/frame; outgoing routing remains unverified.";

pub(super) fn support(
    events: &[Value],
    event_index: usize,
    protocol: u8,
    ecu: &str,
    pid: u8,
) -> Value {
    let mut base = 0_u8;
    let mut last = None;
    let mut checks = vec![];
    let status = loop {
        let request = format!("01{base:02X}");
        let attempts: Vec<_> = events
            .iter()
            .take(event_index)
            .enumerate()
            .filter(|(_, e)| e["protocol"] == protocol && e["request"] == request)
            .collect();
        if attempts.len() != 1 {
            break if attempts.is_empty() {
                "missing_earlier_bitmap_request"
            } else {
                "multiple_bitmap_requests_no_selection"
            };
        }
        let (index, event) = attempts[0];
        if last.is_some_and(|last| index <= last) {
            break "bitmap_observations_out_of_chain_order";
        }
        last = Some(index);
        let parsed =
            match elm_capture::parse(event["text"].as_str().unwrap_or(""), protocol, &request) {
                Ok(p) => p,
                Err(_) => break "bitmap_parse_error",
            };
        let messages = parsed["messages"].as_array().unwrap();
        let matching: Vec<_> = messages.iter().filter(|m| m["ecu"] == ecu).collect();
        checks.push(json!({"event_index":index,"request":request,"selected_ECU_reply_count":matching.len()}));
        if parsed["incomplete"]
            .as_array()
            .unwrap()
            .iter()
            .any(|m| m["ecu"] == ecu)
        {
            break "incomplete_bitmap_reply";
        }
        if matching.len() != 1 {
            break if matching.is_empty() {
                "no_selected_ECU_bitmap_reply"
            } else {
                "multiple_bitmap_replies_no_selection"
            };
        }
        let message = matching[0];
        let payload = match elm_capture::bytes(message["payload"].as_str().unwrap_or("")) {
            Ok(p) => p,
            Err(_) => break "malformed_bitmap_reply",
        };
        if message["status"] != "positive_response"
            || payload.len() != 6
            || payload[..2] != [0x41, base]
        {
            break "bitmap_reply_not_decodable_positive";
        }
        checks.last_mut().unwrap()["payload"] = message["payload"].clone();
        let bitmap = u32::from_be_bytes(payload[2..].try_into().unwrap());
        if u16::from(pid) <= u16::from(base) + 32 {
            let bit = 32 - u32::from(pid - base);
            break if bitmap & (1 << bit) != 0 {
                "advertised_in_earlier_same_address_reply"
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
    json!({"status":status,"checks":checks,"protocol":protocol,"ecu":ecu,
        "meaning":"Earlier events from the same retained capture and reported protocol/full address only. Never unions ECUs or uses future replies. Outgoing routing and authenticated ECU identity are not recorded."})
}

pub(super) fn analyze(
    doc: &Value,
    event_index: usize,
    offset: usize,
    source: Option<&core_readings::Snapshot>,
) -> Result<Value, ApiError> {
    let events = doc["events"].as_array().ok_or_else(ApiError::invalid)?;
    let event = events.get(event_index).ok_or_else(ApiError::invalid)?;
    let protocol = event["protocol"]
        .as_u64()
        .filter(|p| (1..=9).contains(p))
        .ok_or_else(ApiError::invalid)? as u8;
    let request = event["request"].as_str().ok_or_else(ApiError::invalid)?;
    let mut result = json!({"event_index":event_index,"observed_at":event["observed_at"],"request":request,"protocol":protocol,
        "acquisition_claim":doc["acquisition"],"vehicle_claim":doc["vehicle"],"origin":doc["origin"],"adapter_claim":doc["adapter"],"results":[],
        "raw_capture_integrity_verified":true,"source_integrity_verified":source.is_some(),"derived_observation_saved":false,
        "vehicle_verified":false,"metric_configuration_binding":"not_established","healthy_assessment":null,
        "live_vehicle_connection":false,"limits":LIMITS});
    let parsed = match elm_capture::parse(
        event["text"].as_str().ok_or_else(ApiError::invalid)?,
        protocol,
        request,
    ) {
        Ok(p) => p,
        Err(issue) => {
            result["status"] = json!("capture_parse_error");
            result["parse_issue"] = json!(issue);
            return Ok(result);
        }
    };
    let messages = parsed["messages"].as_array().unwrap();
    let incomplete = parsed["incomplete"].as_array().unwrap();
    let total = messages.len().max(incomplete.len());
    if offset != 0 && offset >= total {
        return Err(ApiError::invalid());
    }
    let mut rows = vec![];
    for (index, message) in messages.iter().enumerate().skip(offset).take(20) {
        let ecu = message["ecu"].as_str().ok_or_else(ApiError::invalid)?;
        let matching = messages.iter().filter(|m| m["ecu"] == ecu).count();
        let mut row = json!({"message_index":index,"reply":message,"interpretation":null,"selected_value":null,
            "same_address_reply_count":matching,"source_integrity_verified":false,"support":null});
        if faults_readiness::selected(request) {
            row.as_object_mut().unwrap().extend(
                faults_readiness::row(
                    doc,
                    event_index,
                    message,
                    matching,
                    incomplete.iter().any(|m| m["ecu"] == ecu),
                )
                .as_object()
                .unwrap()
                .clone(),
            );
        } else if freeze_frame::selected(request) {
            row["source_integrity_verified"] = json!(source.is_some());
            let freeze = freeze_frame::row(
                doc,
                event_index,
                message,
                matching,
                incomplete.iter().any(|m| m["ecu"] == ecu),
                source,
            );
            row.as_object_mut()
                .unwrap()
                .extend(freeze.as_object().unwrap().clone());
        } else if message["status"] != "positive_response" {
            row["status"] = if message["status"] == "negative_response"
                && message["negative_response_code"] == "78"
            {
                json!("response_pending")
            } else {
                message["status"].clone()
            };
        } else if !core_readings::Snapshot::selected(request) {
            row["status"] = json!(if standard_identity::selected(request) {
                "see_standard_identity_groups"
            } else {
                "outside_selected_core_metric_scope"
            });
        } else {
            let Some(source) = source else {
                return Err(ApiError::new(
                    StatusCode::SERVICE_UNAVAILABLE,
                    "standard_source_unavailable",
                    "OBD sources are unavailable. The original capture is saved",
                ));
            };
            row["source_integrity_verified"] = json!(true);
            let payload = elm_capture::bytes(message["payload"].as_str().unwrap_or(""))
                .map_err(|_| ApiError::invalid())?;
            match source.interpret(request, &payload) {
                Err(issue) => {
                    row["status"] = json!("quantity_decode_error");
                    row["decode_issue"] = json!(issue);
                }
                Ok(interpreted) => {
                    let pid =
                        u8::from_str_radix(&request[2..], 16).map_err(|_| ApiError::invalid())?;
                    let advertised = support(events, event_index, protocol, ecu, pid);
                    let status = if matching != 1 {
                        "multiple_same_address_replies_no_selection"
                    } else if incomplete.iter().any(|m| m["ecu"] == ecu) {
                        "incomplete_same_address_stream"
                    } else if advertised["status"] != "advertised_in_earlier_same_address_reply" {
                        "support_not_established"
                    } else if interpreted["value"].is_null() {
                        "source_null"
                    } else {
                        "decoded_source_candidate"
                    };
                    let plan = &doc["acquisition"];
                    let selected = plan.is_null()
                        || (plan["protocol"] == protocol
                            && plan["ecu"] == ecu
                            && plan["results"].as_array().is_some_and(|rows| {
                                rows.iter().any(|r| {
                                    r["request"] == request
                                        && r["event_index"] == event_index
                                        && r["status"] == "reply_retained_unverified"
                                })
                            }));
                    if status == "decoded_source_candidate" && selected {
                        row["selected_value"] = interpreted["value"].clone();
                    }
                    row["acquisition_selection_matches"] = json!(selected);
                    row["status"] = json!(status);
                    row["support"] = advertised;
                    row["interpretation"] = interpreted;
                }
            }
        }
        rows.push(row);
    }
    let statuses: Vec<_> = parsed["adapter_messages"]
        .as_array()
        .unwrap()
        .iter()
        .take(20)
        .map(|v| {
            json!(
                v.as_str()
                    .unwrap_or("")
                    .chars()
                    .take(128)
                    .collect::<String>()
            )
        })
        .collect();
    result["results"] = json!(rows);
    result["adapter_messages"] = json!(statuses);
    result["adapter_messages_truncated"] = json!(
        parsed["adapter_messages"].as_array().unwrap().len() > 20
            || parsed["adapter_messages"]
                .as_array()
                .unwrap()
                .iter()
                .any(|v| v.as_str().unwrap_or("").len() > 128)
    );
    result["status"] = json!(if !messages.is_empty() {
        "event_interpreted"
    } else if !incomplete.is_empty() {
        "incomplete_response"
    } else {
        "no_complete_reply"
    });
    result["event_capture_complete"] = parsed["capture_complete"].clone();
    result["message_count"] = json!(messages.len());
    result["incomplete_count"] = json!(incomplete.len());
    result["incomplete"] = json!(incomplete.iter().skip(offset).take(20).collect::<Vec<_>>());
    result["message_offset"] = json!(offset);
    result["next_message_offset"] = if offset + 20 < total {
        json!(offset + 20)
    } else {
        Value::Null
    };
    if result.to_string().len() > 512 * 1024 {
        return Err(ApiError::invalid());
    }
    Ok(result)
}

pub(super) fn query_with_roots(
    root: Option<&Path>,
    data: &Path,
    args: &Value,
    owner: &str,
) -> Result<Value, ApiError> {
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if q.capture_id.len() != 64
        || !q
            .capture_id
            .bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        || q.event_index > 63
        || q.message_offset > 100000
    {
        return Err(ApiError::invalid());
    }
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    if !data.join("phone-captures.sqlite3").exists() {
        return Ok(json!({"available":true,"results":[],"live_vehicle_connection":false}));
    }
    let Some(detail) = phone_diagnostics::inspect(data, owner, &q.capture_id)? else {
        return Ok(json!({"available":true,"results":[],"live_vehicle_connection":false}));
    };
    let doc = &detail["capture"];
    let event = doc["events"]
        .as_array()
        .and_then(|e| e.get(q.event_index as usize))
        .ok_or_else(ApiError::invalid)?;
    let request = event["request"].as_str().ok_or_else(ApiError::invalid)?;
    // Parse errors/NO DATA do not require formula files and never invent values.
    let parsed = elm_capture::parse(
        event["text"].as_str().ok_or_else(ApiError::invalid)?,
        event["protocol"]
            .as_u64()
            .filter(|p| (1..=9).contains(p))
            .ok_or_else(ApiError::invalid)? as u8,
        request,
    );
    let needs_source = (core_readings::Snapshot::selected(request)
        || freeze_frame::core_request(request).is_some())
        && parsed.as_ref().is_ok_and(|p| {
            p["messages"].as_array().is_some_and(|m| {
                m.iter()
                    .skip(q.message_offset as usize)
                    .take(20)
                    .any(|m| m["status"] == "positive_response")
            })
        });
    let source = if needs_source {
        Some(core_readings::Snapshot::open(root)?)
    } else {
        None
    };
    let fault_source = if faults_readiness::selected(request) {
        Some(faults_readiness::audit(root, request)?)
    } else {
        None
    };
    let freeze_source = if freeze_frame::selected(request) {
        Some(freeze_frame::audit(root)?)
    } else {
        None
    };
    let mut result = analyze(
        doc,
        q.event_index as usize,
        q.message_offset as usize,
        source.as_ref(),
    )?;
    if let Some(layout) = fault_source {
        result["source_integrity_verified"] = json!(true);
        result["fault_readiness_source"] = layout;
        for row in result["results"].as_array_mut().unwrap() {
            row["source_integrity_verified"] = json!(true);
        }
    }
    if let Some(layout) = freeze_source {
        result["source_integrity_verified"] = json!(true);
        result["formula_source_integrity_verified"] = json!(source.is_some());
        result["freeze_frame_source"] = layout;
        result["freeze_frame_join_limits"] = json!(
            "Only one earlier request/reply per context from this capture is eligible. Same full reported ECU/protocol/frame only; no future evidence or Service01 support. Bitmap chain must be observed in order. Repeated attempts remain ambiguous. Outgoing routes, checksum validation and installed identity are not established."
        );
    }
    if standard_identity::selected(request) {
        result["standard_identity"] =
            standard_identity::analyze(root, doc, q.event_index as usize)?;
    }
    result["available"] = json!(true);
    result["capture_id"] = json!(q.capture_id);
    if result.to_string().len() > 512 * 1024 {
        return Err(ApiError::invalid());
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn e(request: &str, text: &str, protocol: u8) -> Value {
        json!({"request":request,"text":text,"protocol":protocol,"observed_at":"2026-12-07T12:00:00Z"})
    }
    #[test]
    fn support_never_unions_ecus_protocols_future_events_or_duplicate_attempts() {
        let base = e(
            "0100",
            "7E8 06 41 00 00 10 00 00\r7E9 06 41 00 00 00 00 00\r",
            6,
        );
        let metric = e("010C", "7E8 04 41 0C 1A F8\r", 6);
        let events = vec![base.clone(), metric.clone()];
        assert_eq!(
            support(&events, 1, 6, "7E8", 12)["status"],
            "advertised_in_earlier_same_address_reply"
        );
        assert_eq!(
            support(&events, 1, 6, "7E9", 12)["status"],
            "not_advertised"
        );
        assert_eq!(
            support(&events, 1, 8, "7E8", 12)["status"],
            "missing_earlier_bitmap_request"
        );
        assert_eq!(
            support(&[metric.clone(), base.clone()], 0, 6, "7E8", 12)["status"],
            "missing_earlier_bitmap_request"
        );
        assert_eq!(
            support(&[base.clone(), base, metric], 2, 6, "7E8", 12)["status"],
            "multiple_bitmap_requests_no_selection"
        );
    }
    #[test]
    fn bitmap_chain_stops_on_missing_continuation_bad_order_partial_and_header_changes() {
        let zero = e("0100", "7E8 06 41 00 00 00 00 01\r", 6);
        let twenty = e("0120", "7E8 06 41 20 00 00 00 01\r", 6);
        let forty = e("0140", "7E8 06 41 40 40 00 00 00\r", 6);
        assert_eq!(
            support(
                &[zero.clone(), twenty.clone(), forty.clone()],
                3,
                6,
                "7E8",
                66
            )["status"],
            "advertised_in_earlier_same_address_reply"
        );
        assert_eq!(
            support(&[twenty.clone(), zero.clone(), forty], 3, 6, "7E8", 66)["status"],
            "bitmap_observations_out_of_chain_order"
        );
        assert_eq!(
            support(&[zero, twenty], 2, 6, "7E8", 66)["status"],
            "missing_earlier_bitmap_request"
        );
        assert_eq!(
            support(
                &[e("0100", "86 F1 10 41 00 FF FF FF FF 00\r", 5)],
                1,
                5,
                "83F110",
                12
            )["status"],
            "no_selected_ECU_bitmap_reply"
        );
        assert_eq!(
            support(
                &[e("0100", "7E8 10 08 41 00 FF FF FF FF\r", 6)],
                1,
                6,
                "7E8",
                12
            )["status"],
            "incomplete_bitmap_reply"
        );
    }
    #[test]
    fn no_data_parse_error_pending_and_other_services_are_explicit_without_formulas() {
        for (request, text, status) in [
            ("010C", "NO DATA\r", "no_complete_reply"),
            ("010C", "CAN ERROR\r", "capture_parse_error"),
            (
                "0902",
                "7E8 10 0A 49 02 01 31 32 33\r",
                "incomplete_response",
            ),
        ] {
            let doc = json!({"events":[e(request,text,6)]});
            let r = analyze(&doc, 0, 0, None).unwrap();
            assert_eq!(r["status"], status);
            assert_eq!(r["results"], json!([]));
            assert!(r["healthy_assessment"].is_null());
        }
        let doc = json!({"events":[e("010C","7E8 03 7F 01 78\r",6)]});
        assert_eq!(
            analyze(&doc, 0, 0, None).unwrap()["results"][0]["status"],
            "response_pending"
        );
        let doc = json!({"events":[e("0112","7E8 03 41 12 00\r",6)]});
        assert_eq!(
            analyze(&doc, 0, 0, None).unwrap()["results"][0]["status"],
            "outside_selected_core_metric_scope"
        );
    }
    #[test]
    fn native_owner_event_analysis_keeps_conflicting_duplicates_and_source_nulls_unselected() {
        let (_dir, source) = core_readings::Snapshot::fixture();
        let bitmap = e(
            "0100",
            "7E8 06 41 00 00 10 00 00\r7E9 06 41 00 00 00 00 00\r",
            6,
        );
        let metric = e("010C", "7E8 04 41 0C 1A F8\r7E9 04 41 0C 00 00\r", 6);
        let doc = json!({"events":[bitmap.clone(),metric],"origin":"local_reader_unverified","vehicle":{"dataset":"Ford-F-150","year":2000}});
        let result = analyze(&doc, 1, 0, Some(&source)).unwrap();
        assert_eq!(result["results"][0]["selected_value"], 1726.0);
        assert_eq!(result["results"][1]["interpretation"]["value"], 0.0);
        assert!(result["results"][1]["selected_value"].is_null());
        assert_eq!(result["results"][1]["support"]["status"], "not_advertised");
        for (reply, status) in [
            ("7E8 04 41 0C FF FF\r", "source_null"),
            (
                "7E8 04 41 0C 1A F8\r7E8 04 41 0C 1A F8\r",
                "multiple_same_address_replies_no_selection",
            ),
        ] {
            let doc = json!({"events":[bitmap.clone(),e("010C",reply,6)]});
            let r = analyze(&doc, 1, 0, Some(&source)).unwrap();
            assert_eq!(r["results"][0]["status"], status);
            assert!(r["results"][0]["selected_value"].is_null());
        }
        let doc = json!({"events":[e("010C","7E8 04 41 0C 1A F8\r",6),bitmap]});
        assert_eq!(
            analyze(&doc, 0, 0, Some(&source)).unwrap()["results"][0]["status"],
            "support_not_established"
        );
        assert!(analyze(&doc, 0, 1, Some(&source)).is_err());
    }
    #[test]
    fn acquisition_selection_keeps_other_ecus_and_unfinished_events_unselected() {
        let (_dir, source) = core_readings::Snapshot::fixture();
        let mut doc = json!({"events":[e("0100","7E8 06 41 00 00 10 00 00\r7E9 06 41 00 00 10 00 00\r",6),
            e("010C","7E8 04 41 0C 1A F8\r7E9 04 41 0C 1A F8\r",6)],
            "acquisition":{"protocol":6,"ecu":"7E9","results":[{"request":"010C","event_index":1,"status":"reply_retained_unverified"}]}});
        let result = analyze(&doc, 1, 0, Some(&source)).unwrap();
        assert!(result["results"][0]["selected_value"].is_null());
        assert_eq!(result["results"][1]["selected_value"], 1726.0);
        doc["acquisition"]["results"][0]["status"] = json!("interrupted");
        assert!(
            analyze(&doc, 1, 0, Some(&source)).unwrap()["results"][1]["selected_value"].is_null()
        );
    }
    #[test]
    fn native_phone_analysis_pages_replies_without_hiding_duplicate_addresses() {
        let (_dir, source) = core_readings::Snapshot::fixture();
        let mut lines = String::new();
        let mut support_lines = String::new();
        for ecu in 0x700..0x719 {
            lines.push_str(&format!("{ecu:03X} 04 41 0C 1A F8\r"));
            support_lines.push_str(&format!("{ecu:03X} 06 41 00 00 10 00 00\r"));
        }
        // A duplicate outside page1 must still stop selection on page1.
        lines.push_str("700 04 41 0C 1A F8\r");
        let doc = json!({"events":[e("0100",&support_lines,6),e("010C",&lines,6)]});
        let first = analyze(&doc, 1, 0, Some(&source)).unwrap();
        assert_eq!(first["message_count"], 26);
        assert_eq!(first["results"].as_array().unwrap().len(), 20);
        assert_eq!(first["next_message_offset"], 20);
        assert!(first["results"][0]["selected_value"].is_null());
        assert_eq!(first["results"][1]["selected_value"], 1726.0);
        let last = analyze(&doc, 1, 20, Some(&source)).unwrap();
        assert_eq!(last["results"].as_array().unwrap().len(), 6);
        assert!(last["next_message_offset"].is_null());
        assert_eq!(last["results"][0]["message_index"], 20);
        assert!(analyze(&doc, 1, 26, Some(&source)).is_err());
    }
}
