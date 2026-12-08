//! Named, reviewed module functions over caller-supplied application replies.
//! The compiled facts are source examples; this module opens no transport or store.
use super::*;
use serde_json::{Value, json};

const FACTS: &[u8] = include_bytes!("../../diagnostics/module-read-functions.json");
const MODULES: [&str; 4] = [
    "transmission_temperature",
    "ABS_ESC",
    "SRS",
    "body_electrical",
];
const FIELDS: [&str; 9] = [
    "operation",
    "recipe_id",
    "protocol",
    "transmit_id",
    "response_ecu",
    "session_action",
    "application_response",
    "outcome",
    "prerequisites",
];

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    operation: String,
    recipe_id: Option<String>,
    protocol: Option<u8>,
    transmit_id: Option<String>,
    response_ecu: Option<String>,
    session_action: Option<String>,
    application_response: Option<String>,
    outcome: Option<String>,
    prerequisites: Option<Vec<Proof>>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Proof {
    request: String,
    outcome: String,
    application_response: String,
    protocol: u8,
    transmit_id: String,
    response_ecu: String,
}

pub(super) fn valid_argument_structure(raw: &str) -> bool {
    serde_json::from_str::<Query>(raw).is_ok()
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "module_source_unavailable",
        "Reviewed module facts are unavailable",
    )
}

fn hex(raw: &str) -> Option<Vec<u8>> {
    if raw.len() > 16384
        || !raw.len().is_multiple_of(2)
        || !raw.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return None;
    }
    raw.as_bytes()
        .chunks_exact(2)
        .map(|p| Some((p[0] as char).to_digit(16)? as u8 * 16 + (p[1] as char).to_digit(16)? as u8))
        .collect()
}

pub(super) fn report_requests(recipe_id: &str) -> Vec<String> {
    let Ok(facts) = serde_json::from_slice::<Value>(FACTS) else {
        return Vec::new();
    };
    let Some(recipe) = facts["operations"]
        .as_array()
        .and_then(|operations| operations.iter().find(|recipe| recipe["id"] == recipe_id))
    else {
        return Vec::new();
    };
    let mut requests = Vec::new();
    if let Some(request) = recipe["request"].as_str() {
        requests.push(request.to_owned());
    }
    if let Some(predicates) = recipe["prerequisites"].as_array() {
        for predicate in predicates {
            if let Some(request) = predicate["request"].as_str()
                && !requests.iter().any(|prior| prior == request)
            {
                requests.push(request.to_owned());
            }
        }
    }
    requests
}

pub(super) fn query(args: &Value) -> Result<Value, ApiError> {
    let fields = args.as_object().ok_or_else(ApiError::invalid)?;
    if fields.len() != FIELDS.len() || FIELDS.iter().any(|k| !fields.contains_key(*k)) {
        return Err(ApiError::invalid());
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    let facts: Value = serde_json::from_slice(FACTS).map_err(|_| unavailable())?;
    let functions = facts["operations"].as_array().ok_or_else(unavailable)?;
    if q.operation == "cards" {
        if FIELDS[1..].iter().any(|k| !args[*k].is_null()) {
            return Err(ApiError::invalid());
        }
        let cards: Vec<Value> = MODULES.iter().map(|module| {
            let recipes: Vec<Value> = functions.iter().filter(|r| r["module"] == *module).cloned().collect();
            json!({"module":module,"recipes":recipes,"installed_binding":null,"selected_value":null,"physical_validation_required_for_preparation":false,"remaining":if ["SRS","body_electrical"].contains(module) {"SRS data quantities and BCM-specific reads are unprepared; gateway and meter are separate electrical modules."} else {"Source roles, exact installed fitment and live access remain separate."}})
        }).collect();
        return Ok(
            json!({"status":"source_functions_prepared_installed_support_unresolved","cards":cards,"live_vehicle_connection":false,"limits":facts["limits"],"reference_errata":facts["reference_errata"],"source_functions_sha256":format!("{:x}",Sha256::digest(FACTS))}),
        );
    }
    if q.operation != "decode" || FIELDS[1..].iter().any(|k| args[*k].is_null()) {
        return Err(ApiError::invalid());
    }
    let id = q.recipe_id.as_deref().ok_or_else(ApiError::invalid)?;
    if id.is_empty() || id.len() > 128 {
        return Err(ApiError::invalid());
    }
    let recipe = functions
        .iter()
        .find(|r| r["id"] == id)
        .ok_or_else(ApiError::invalid)?;
    let mut result = decode(recipe, &q, &facts["limits"])?;
    result["reference_errata"] = facts["reference_errata"].clone();
    Ok(result)
}

fn proofs(recipe: &Value, q: &Query) -> Result<bool, ApiError> {
    let supplied = q.prerequisites.as_ref().ok_or_else(ApiError::invalid)?;
    if supplied.len() > 16 {
        return Err(ApiError::invalid());
    }
    let required = recipe["prerequisites"].as_array().ok_or_else(unavailable)?;
    if supplied.len() != required.len() {
        return Ok(false);
    }
    for predicate in required {
        let matches: Vec<&Proof> = supplied
            .iter()
            .filter(|p| p.request == predicate["request"])
            .collect();
        if matches.len() != 1 {
            return Ok(false);
        }
        let proof = matches[0];
        if !["reply", "no_data", "timeout"].contains(&proof.outcome.as_str())
            || proof.request.len() != 6
            || proof.transmit_id.len() > 8
            || proof.response_ecu.len() > 8
        {
            return Err(ApiError::invalid());
        }
        if Some(proof.protocol) != q.protocol
            || Some(&proof.transmit_id) != q.transmit_id.as_ref()
            || Some(&proof.response_ecu) != q.response_ecu.as_ref()
        {
            return Ok(false);
        }
        let raw = hex(&proof.application_response).ok_or_else(ApiError::invalid)?;
        let request = hex(&proof.request).ok_or_else(ApiError::invalid)?;
        if request.len() != 3 || request[0] != 0x22 {
            return Ok(false);
        }
        let echo = [0x62, request[1], request[2]];
        let positive = proof.outcome == "reply" && raw.starts_with(&echo) && raw.len() > echo.len();
        match predicate["outcome"].as_str() {
            Some("positive_reply") if !positive => return Ok(false),
            Some("no_positive_reply") => {
                let absent =
                    ["no_data", "timeout"].contains(&proof.outcome.as_str()) && raw.is_empty();
                let refused = proof.outcome == "reply"
                    && raw.len() == 3
                    && raw[..2] == [0x7F, 0x22]
                    && ![0x33, 0x78, 0x7E, 0x7F].contains(&raw[2]);
                if !absent && !refused {
                    return Ok(false);
                }
            }
            Some("positive_reply") => (),
            _ => return Err(unavailable()),
        }
    }
    Ok(true)
}

fn decode(recipe: &Value, q: &Query, limits: &Value) -> Result<Value, ApiError> {
    let raw = hex(q
        .application_response
        .as_deref()
        .ok_or_else(ApiError::invalid)?)
    .ok_or_else(ApiError::invalid)?;
    let mut result = json!({"recipe":recipe,"raw_hex":elm_capture::hex(&raw),"status":null,
        "selected_value":null,"installed_binding":null,"trusted_physical":false,"live_vehicle_connection":false,
        "session_verified":false,"limits":limits,"source_functions_sha256":format!("{:x}",Sha256::digest(FACTS))});
    macro_rules! held {
        ($status:expr) => {{
            result["status"] = json!($status);
            return Ok(result);
        }};
    }
    let protocol = q.protocol.ok_or_else(ApiError::invalid)?;
    if !recipe["protocols"]
        .as_array()
        .ok_or_else(unavailable)?
        .contains(&json!(protocol))
    {
        held!("held_wrong_protocol");
    }
    if q.transmit_id.as_deref() != recipe["transmit_id"].as_str()
        || q.response_ecu.as_deref() != recipe["response_ecu"].as_str()
    {
        held!("held_wrong_address");
    }
    if q.session_action.as_deref() != Some("none") {
        held!("held_session_not_reviewed");
    }
    let outcome = q.outcome.as_deref().ok_or_else(ApiError::invalid)?;
    if !["reply", "no_data", "timeout", "gateway_restricted"].contains(&outcome) {
        return Err(ApiError::invalid());
    }
    if outcome != "reply" {
        held!(if raw.is_empty() {
            outcome
        } else {
            "held_conflicting_outcome"
        });
    }
    let request =
        hex(recipe["request"].as_str().ok_or_else(unavailable)?).ok_or_else(unavailable)?;
    if raw.first() == Some(&0x7F) {
        if raw.len() != 3 || request.first() != raw.get(1) {
            held!("malformed_negative_response");
        }
        result["negative_response_code"] = json!(raw[2]);
        held!(match raw[2] {
            0x78 => "pending",
            0x33 => "security_restricted",
            0x7E | 0x7F => "session_restricted",
            _ => "negative_response",
        });
    }
    let echo =
        hex(recipe["positive_echo"].as_str().ok_or_else(unavailable)?).ok_or_else(unavailable)?;
    if !raw.starts_with(&echo) {
        held!("malformed_or_wrong_echo");
    }
    let data = &raw[echo.len()..];
    if !proofs(recipe, q)? {
        held!("held_module_role_unresolved");
    }
    let layout = &recipe["layout"];
    match layout["kind"].as_str() {
        Some("firmware") => {
            if data.is_empty() || data.len() > 128 {
                held!("malformed_identity_extent");
            }
            let firmware = elm_capture::hex(data);
            let matched = recipe["source_firmware_hex"]
                .as_array()
                .ok_or_else(unavailable)?
                .contains(&json!(firmware));
            result["firmware_hex"] = json!(firmware);
            result["source_firmware_match"] = json!(matched);
            held!(if matched {
                "source_firmware_example_match"
            } else {
                "unknown_source_firmware"
            });
        }
        Some("dtc4") => {
            if data.is_empty() || !(data.len() - 1).is_multiple_of(4) {
                held!("partial_or_malformed_dtc_records");
            }
            let mask = data[0];
            let records: Vec<Value> = data[1..].chunks_exact(4).map(|r| json!({
                "raw_identifier_hex":elm_capture::hex(&r[..3]),"base_code_bytes_hex":elm_capture::hex(&r[..2]),
                "failure_type":r[2],"status_mask":r[3]
            })).collect();
            result["availability_mask"] = json!(mask);
            result["faults"] = json!(records);
            if data[1..].chunks_exact(4).any(|r| r[3] & !mask != 0) {
                held!("held_status_outside_availability_mask");
            }
            result["complete_list_in_this_application_reply"] = json!(true);
            held!("source_dtc_reply");
        }
        Some("numeric") => (),
        _ => return Err(unavailable()),
    }
    if Some(data.len() as u64) != layout["data_bytes"].as_u64() {
        held!("partial_or_unreviewed_metric_extent");
    }
    let mut candidates = Vec::new();
    for metric in layout["metrics"].as_array().ok_or_else(unavailable)? {
        let offset = metric["offset"].as_u64().ok_or_else(unavailable)? as usize;
        let width = metric["width"].as_u64().ok_or_else(unavailable)? as usize;
        if !(1..=4).contains(&width) || offset.checked_add(width).is_none_or(|end| end > data.len())
        {
            return Err(unavailable());
        }
        let mut unsigned = 0i64;
        for byte in &data[offset..offset + width] {
            unsigned = (unsigned << 8) | *byte as i64;
        }
        let raw = if metric["signed"] == true && unsigned & (1 << (width * 8 - 1)) != 0 {
            unsigned - (1 << (width * 8))
        } else {
            unsigned
        };
        let multiplier = metric["mul"].as_f64().ok_or_else(unavailable)?;
        let divisor = metric["div"].as_f64().ok_or_else(unavailable)?;
        let add = metric["add"].as_f64().ok_or_else(unavailable)?;
        if divisor == 0.0 {
            return Err(unavailable());
        }
        let value = raw as f64 * multiplier / divisor + add;
        let null = metric["nullmin"].as_f64().is_some_and(|n| value <= n)
            || metric["nullmax"].as_f64().is_some_and(|n| value >= n);
        let outside = metric["min"].as_f64().is_some_and(|n| value < n)
            || metric["max"].as_f64().is_some_and(|n| value > n);
        candidates.push(json!({"id":metric["id"],"raw":raw,"value":if null {None}else{Some(value)},
            "unit":metric["unit"],"status":if null {"source_null"}else if outside {"outside_source_encoding_range"}else{"decoded"}}));
    }
    result["numerical_candidates"] = json!(candidates);
    held!("source_metric_reply");
}

#[cfg(test)]
mod tests {
    use super::*;

    fn same_json_value(actual: &Value, expected: &Value) -> bool {
        match (actual, expected) {
            (Value::Number(a), Value::Number(b)) => a.as_f64() == b.as_f64(),
            (Value::Array(a), Value::Array(b)) => {
                a.len() == b.len() && a.iter().zip(b).all(|(a, b)| same_json_value(a, b))
            }
            (Value::Object(a), Value::Object(b)) => {
                a.len() == b.len()
                    && a.iter().all(|(key, value)| {
                        b.get(key)
                            .is_some_and(|other| same_json_value(value, other))
                    })
            }
            _ => actual == expected,
        }
    }

    #[test]
    fn source_and_simulator_vectors_preserve_exact_route_role_and_response_outcomes() {
        let vectors: Value =
            serde_json::from_slice(include_bytes!("../../diagnostics/module-read-vectors.json"))
                .unwrap();
        let cases = vectors["cases"].as_array().unwrap();
        assert_eq!(cases.len(), 53);
        for case in cases {
            let actual = query(&case["arguments"])
                .unwrap_or_else(|_| panic!("native query failed: {}", case["name"]));
            for (key, expected) in case["expected"].as_object().unwrap() {
                if key == "candidate_values" {
                    for (id, value) in expected.as_object().unwrap() {
                        let candidate = actual["numerical_candidates"]
                            .as_array()
                            .unwrap()
                            .iter()
                            .find(|r| r["id"] == id.as_str())
                            .unwrap();
                        if value.is_null() {
                            assert!(candidate["value"].is_null(), "{}:{id}", case["name"]);
                        } else {
                            assert!(
                                (candidate["value"].as_f64().unwrap() - value.as_f64().unwrap())
                                    .abs()
                                    < 1e-10,
                                "{}:{id}",
                                case["name"]
                            );
                        }
                    }
                } else {
                    assert!(
                        same_json_value(&actual[key], expected),
                        "{}:{key}: actual {} expected {expected}",
                        case["name"],
                        actual[key]
                    );
                }
            }
            assert!(actual["selected_value"].is_null());
            assert!(actual["installed_binding"].is_null());
            assert_eq!(actual["trusted_physical"], false);
            assert_eq!(actual["session_verified"], false);
            let facts: Value = serde_json::from_slice(FACTS).unwrap();
            assert_eq!(actual["reference_errata"], facts["reference_errata"]);
            assert_eq!(
                actual["reference_errata"]["entries"]
                    .as_array()
                    .unwrap()
                    .len(),
                3
            );
            assert_eq!(
                actual["source_functions_sha256"],
                format!("{:x}", Sha256::digest(FACTS))
            );
        }
    }

    #[test]
    fn reports_allow_only_the_exact_named_read_and_its_source_discovery_requests() {
        assert_eq!(
            report_requests("honda_vcan_cansrs_dtcs"),
            vec!["1902FF", "228000"]
        );
        assert_eq!(
            report_requests("honda_civic_transmission_identity"),
            vec!["22F181"]
        );
        for unknown in [
            "",
            "04",
            "22F190",
            "honda_vcan_cansrs_dtcs/../../04",
            "invented_recipe",
        ] {
            assert!(report_requests(unknown).is_empty());
        }
    }

    #[test]
    fn native_module_requests_require_complete_explicit_fields_and_bound_raw_hex() {
        let mut args = json!({"operation":"cards","recipe_id":null,"protocol":null,"transmit_id":null,"response_ecu":null,
            "session_action":null,"application_response":null,"outcome":null,"prerequisites":null});
        let cards = query(&args).unwrap();
        assert_eq!(cards["cards"].as_array().unwrap().len(), 4);
        args.as_object_mut().unwrap().remove("prerequisites");
        assert!(query(&args).is_err());
        let vectors: Value =
            serde_json::from_slice(include_bytes!("../../diagnostics/module-read-vectors.json"))
                .unwrap();
        let valid = &vectors["cases"][0]["arguments"];
        for (key, value) in [
            ("protocol", json!(true)),
            ("application_response", json!("62 F181")),
            ("application_response", json!("0")),
            ("application_response", json!("00".repeat(8193))),
            ("prerequisites", json!([{}, {}])),
            ("execute", json!(true)),
        ] {
            let mut bad = valid.clone();
            bad[key] = value;
            assert!(query(&bad).is_err(), "{key}");
        }
        for (bytes, status) in [
            (128, "unknown_source_firmware"),
            (129, "malformed_identity_extent"),
        ] {
            let mut args = valid.clone();
            args["application_response"] = json!(format!("62F181{}", "AA".repeat(bytes)));
            assert_eq!(query(&args).unwrap()["status"], status);
        }
    }
}
