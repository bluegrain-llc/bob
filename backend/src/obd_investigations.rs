use super::*;
use serde_json::{Value, json};
use std::io::Read;

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Target {
    installation_id: Uuid,
    adapter_sha256: String,
    adapter: String,
    transport: String,
    access: String,
    package_sha256: Option<String>,
    definition_sha256: Option<String>,
    request: Option<String>,
    protocol: Option<u8>,
    ecu: Option<String>,
    window_start: Option<String>,
    window_end: Option<String>,
    usb_descriptor: Option<UsbDescriptor>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub setup: Option<obd_adapter_setup::Setup>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct UsbDescriptor {
    vendor: u16,
    product: u16,
    interfaces: Vec<UsbInterface>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct UsbInterface {
    #[serde(rename = "class")]
    class_code: u8,
    subclass: u8,
    protocol: u8,
    endpoints: Vec<UsbEndpoint>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct UsbEndpoint {
    #[serde(rename = "type")]
    transfer_type: u8,
    direction: u8,
    packet_size: u16,
}

fn instant(s: &str) -> Option<chrono::DateTime<chrono::FixedOffset>> {
    (s.len() <= 40)
        .then(|| chrono::DateTime::parse_from_rfc3339(s).ok())
        .flatten()
}

impl Target {
    pub fn validate(&self) -> bool {
        let digest = |s: &str| {
            s.len() == 64
                && s.bytes()
                    .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
        };
        let window = match (&self.window_start, &self.window_end) {
            (None, None) => true,
            (Some(a), Some(b)) => instant(a).zip(instant(b)).is_some_and(|(a, b)| a <= b),
            _ => false,
        };
        let route = match (&self.ecu, self.protocol) {
            (None, None | Some(1..=9)) => true,
            (Some(ecu), Some(protocol @ 1..=9)) => {
                let (width, max) = match protocol {
                    1..=5 => (6, 0xff_ffff),
                    6 | 8 => (3, 0x7ff),
                    _ => (8, 0x1fff_ffff),
                };
                ecu.len() == width
                    && ecu
                        .bytes()
                        .all(|b| b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
                    && u32::from_str_radix(ecu, 16).is_ok_and(|id| id <= max)
            }
            _ => false,
        };
        !self.installation_id.is_nil()
            && digest(&self.adapter_sha256)
            && self.package_sha256.as_deref().is_none_or(digest)
            && self.definition_sha256.as_deref().is_none_or(digest)
            && !self.adapter.trim().is_empty()
            && self.adapter.len() <= 256
            && !self.adapter.chars().any(char::is_control)
            && ["classic", "ble", "tcp", "udp", "usb", "unknown"].contains(&self.transport.as_str())
            && ["granted", "denied", "unknown", "unidentified"].contains(&self.access.as_str())
            && self
                .request
                .as_deref()
                .is_none_or(core_readings::Snapshot::selected)
            && route
            && window
            && self.setup.as_ref().is_none_or(|setup| {
                self.adapter
                    == match self.transport.as_str() {
                        "ble" => "Bluetooth LE adapter",
                        "classic" => "Bluetooth Classic adapter",
                        "usb" => "USB adapter",
                        "tcp" | "udp" => "Wi-Fi adapter",
                        _ => "",
                    }
                    && self.request.is_none()
                    && self.definition_sha256.is_none()
                    && self.protocol.is_none()
                    && self.ecu.is_none()
                    && self.window_start.is_none()
                    && setup.valid(&self.transport, self.package_sha256.as_deref())
            })
            && self.usb_descriptor.as_ref().is_none_or(|usb| {
                self.transport == "usb"
                    && usb.interfaces.len() <= 8
                    && usb.interfaces.iter().all(|i| {
                        i.endpoints.len() <= 8
                            && i.endpoints.iter().all(|e| {
                                e.transfer_type <= 3
                                    && [0, 128].contains(&e.direction)
                                    && e.packet_size <= 8192
                            })
                    })
            })
    }
}

// The private origin is provisioned by the separate signing service. It never signs,
// fetches from the public catalog, or resolves an object using any client-supplied path.
pub(super) fn trial_bytes(owner: &str, case: &Value, candidate: Option<&str>) -> Option<Vec<u8>> {
    let (envelope, expired) = private_trial(owner, case, candidate)?;
    (!expired).then_some(envelope)
}

pub(super) fn trial_expired(owner: &str, case: &Value, candidate: Option<&str>) -> bool {
    private_trial(owner, case, candidate).is_some_and(|(_, expired)| expired)
}

fn private_trial(owner: &str, case: &Value, candidate: Option<&str>) -> Option<(Vec<u8>, bool)> {
    use base64::Engine as _;
    const LIMIT: u64 = 1024 * 1024;
    let directory = std::path::PathBuf::from(crate::environment::var_os(
        "GARAGEAID_OBD_PRIVATE_TRIAL_ROOT",
    )?)
    .canonicalize()
    .ok()?;
    let owner_sha = format!("{:x}", Sha256::digest(owner.as_bytes()));
    let id = Uuid::parse_str(case["id"].as_str()?).ok()?;
    let path = directory.join(&owner_sha).join(format!("{id}.gaobd"));
    if path.canonicalize().ok()? != path || !path.is_file() {
        return None;
    }
    let mut envelope = Vec::new();
    std::fs::File::open(path)
        .ok()?
        .take(LIMIT + 1)
        .read_to_end(&mut envelope)
        .ok()?;
    if envelope.len() as u64 > LIMIT {
        return None;
    }
    let signed: Value = serde_json::from_slice(&envelope).ok()?;
    let payload = base64::engine::general_purpose::STANDARD
        .decode(signed["payload"].as_str()?)
        .ok()?;
    let grant: Value = serde_json::from_slice(&payload).ok()?;
    let now = chrono::DateTime::<chrono::Utc>::from(std::time::SystemTime::now());
    let issued = instant(grant["issued_at"].as_str()?)?;
    let expires = instant(grant["expires"].as_str()?)?;
    let target = &case["target"];
    if grant["schema"] != 1
        || grant["owner_sha256"] != owner_sha
        || grant["case_id"] != case["id"]
        || grant["installation_id"] != target["installation_id"]
        || grant["adapter_sha256"] != target["adapter_sha256"]
        || grant["evidence_sha256"] != case["evidence_sha256"]
        || issued > now
        || expires <= issued
        || expires - issued > chrono::Duration::days(7)
    {
        return None;
    }
    match grant["kind"].as_str()? {
        "bridge"
            if target["request"].is_null()
                && target["package_sha256"].is_string()
                && grant["baseline_sha256"] == target["package_sha256"]
                && candidate.is_some_and(|digest| {
                    grant["candidate_sha256"] == digest
                        && grant["candidate"]
                            .as_str()
                            .and_then(|s| base64::engine::general_purpose::STANDARD.decode(s).ok())
                            .is_some_and(|bytes| {
                                bytes.len() <= 512 * 1024
                                    && format!("{:x}", Sha256::digest(bytes)) == digest
                            })
                }) =>
        {
            Some((envelope, expires <= now))
        }
        "definitions"
            if target["request"].is_string()
                && target["protocol"].is_number()
                && target["ecu"].is_string()
                && target["definition_sha256"].is_string()
                && grant["baseline_sha256"] == target["definition_sha256"]
                && ["request", "protocol", "ecu"]
                    .iter()
                    .all(|key| grant[key] == target[key]) =>
        {
            Some((envelope, expires <= now))
        }
        _ => None,
    }
}

pub(super) fn repair_baseline<'a>(doc: &'a Value, capture: &'a Value) -> Option<&'a str> {
    let case = &doc["investigation"];
    if let Some(setup) = case["target"].get("setup") {
        let typed: obd_adapter_setup::Setup = serde_json::from_value(setup.clone()).ok()?;
        return typed
            .repairable()
            .then(|| setup["attempt"]["source_sha256"].as_str())
            .flatten();
    }
    if case["finding"]["status"] != "no_verified_support_reply"
        || !case["target"]["package_sha256"].is_string()
    {
        return None;
    }
    let setup = capture["acquisition"]["setup_events"].as_array()?;
    let evidence = &setup.last()?["adapter_evidence"];
    let digest = evidence["source_sha256"].as_str()?;
    if setup.iter().all(|event| {
        event["adapter_evidence"]["source_sha256"] == digest
            && event["adapter_evidence"]["package_sha256"] == case["target"]["package_sha256"]
            && event["adapter_evidence"]["write_completed"] == true
            && event["complete"] == true
    }) {
        Some(digest)
    } else {
        None
    }
}

pub(super) struct Definition {
    pub digest: String,
    pub request: String,
    pub protocol: u8,
    pub ecu: String,
    width: usize,
    multiplier: f64,
    divisor: f64,
    offset: f64,
    unit: String,
}

impl Definition {
    // Only load definitions from the maintainer-provisioned signing service's
    // private origin. A phone-supplied definition or normalized reply is not used.
    pub fn from_origin(bytes: &[u8]) -> Option<Self> {
        use base64::Engine as _;
        let grant = content(bytes)?;
        let envelope = base64::engine::general_purpose::STANDARD
            .decode(grant["candidate"].as_str()?)
            .ok()?;
        let digest = format!("{:x}", Sha256::digest(&envelope));
        if grant["kind"] != "definitions" || grant["candidate_sha256"] != digest {
            return None;
        }
        Self::from_candidate(&envelope, &grant)
    }

    fn from_candidate(envelope: &[u8], target: &Value) -> Option<Self> {
        let data = content(envelope)?;
        let request = data["request"].as_str()?.to_owned();
        let width = data["width"].as_u64()? as usize;
        let multiplier = data["multiplier"].as_f64()?;
        let divisor = data["divisor"].as_f64()?;
        let offset = data["offset"].as_f64()?;
        let unit = data["unit"].as_str()?.to_owned();
        if data["schema"] != 1
            || target["request"] != request
            || !core_readings::Snapshot::selected(&request)
            || data["version"].as_u64().is_none_or(|v| v == 0)
            || !(1..=4).contains(&width)
            || divisor == 0.0
            || !(multiplier * (256_f64.powi(width as i32) - 1.0) / divisor + offset).is_finite()
            || unit.is_empty()
            || unit.len() > 40
            || unit.chars().any(char::is_control)
        {
            return None;
        }
        Some(Self {
            digest: format!("{:x}", Sha256::digest(envelope)),
            request,
            protocol: u8::try_from(target["protocol"].as_u64()?).ok()?,
            ecu: target["ecu"].as_str()?.to_owned(),
            width,
            multiplier,
            divisor,
            offset,
            unit,
        })
    }

    fn payload(&self, event: &Value) -> Option<Vec<u8>> {
        if event["protocol"] != self.protocol || event["request"] != self.request {
            return None;
        }
        let parsed = replies(event, self.protocol, &self.request).ok()?;
        let mut rows = parsed["messages"]
            .as_array()?
            .iter()
            .filter(|row| row["ecu"] == self.ecu);
        let row = rows.next()?;
        if rows.next().is_some() || row["status"] != "positive_response" {
            return None;
        }
        elm_capture::bytes(row["payload"].as_str()?).ok()
    }

    fn interpret(&self, payload: &[u8]) -> Option<f64> {
        if payload.len() != self.width + 2 {
            return None;
        }
        let raw = payload[2..]
            .iter()
            .fold(0_u32, |n, b| n * 256 + u32::from(*b));
        let value = f64::from(raw) * self.multiplier / self.divisor + self.offset;
        value.is_finite().then_some(value)
    }

    pub fn improves(
        &self,
        capture: &Value,
        target: &Value,
        catalog: Option<&std::path::Path>,
    ) -> bool {
        let Some(baseline) = catalog.and_then(|root| core_readings::Snapshot::open(root).ok())
        else {
            return false;
        };
        let pinned = format!(
            "{:x}",
            Sha256::digest(include_bytes!(
                "../../diagnostics/standard-core-reviews.json"
            ))
        );
        if target["definition_sha256"] != pinned {
            return false;
        }
        self.improves_on(capture, target, &baseline)
    }

    fn improves_on(
        &self,
        capture: &Value,
        target: &Value,
        baseline: &core_readings::Snapshot,
    ) -> bool {
        capture["events"]
            .as_array()
            .into_iter()
            .flatten()
            .any(|event| {
                let time = event["observed_at"].as_str().and_then(instant);
                let inside = (target["window_start"]
                    .as_str()
                    .and_then(instant)
                    .is_none_or(|start| time.is_some_and(|t| t >= start)))
                    && target["window_end"]
                        .as_str()
                        .and_then(instant)
                        .is_none_or(|end| time.is_some_and(|t| t <= end));
                if !inside {
                    return false;
                }
                let Some(payload) = self.payload(event) else {
                    return false;
                };
                let Some(value) = self.interpret(&payload) else {
                    return false;
                };
                match baseline.interpret(&self.request, &payload) {
                    Err(_) => true,
                    Ok(previous) => {
                        previous["value"].as_f64() != Some(value) || previous["unit"] != self.unit
                    }
                }
            })
    }

    pub fn verify_sample(&self, sample: &Value, check: &mut Value) {
        if sample["ecu"] != self.ecu
            || sample["definition_sha256"] != self.digest
            || sample["decoder_version"] != self.digest
        {
            return;
        }
        let mut event = sample.clone();
        event["text"] = sample["raw_reply"].clone();
        let Some(value) = self
            .payload(&event)
            .and_then(|payload| self.interpret(&payload))
        else {
            return;
        };
        let verified = sample["reading"]["value"]
            .as_f64()
            .is_some_and(|v| (v - value).abs() <= 1e-9 * value.abs().max(1.0))
            && sample["reading"]["unit"] == self.unit
            && sample["reading"]["status"] == "decoded";
        check["arithmetic_verified"] = json!(verified);
        check["status"] = json!(if verified {
            "matches_pinned_definition"
        } else {
            "decoder_mismatch"
        });
        check["recomputed"] = json!({"value":value,"unit":self.unit,"status":"decoded"});
    }
}

fn content(bytes: &[u8]) -> Option<Value> {
    use base64::Engine as _;
    let envelope: Value = serde_json::from_slice(bytes).ok()?;
    let data = base64::engine::general_purpose::STANDARD
        .decode(envelope["payload"].as_str()?)
        .ok()?;
    serde_json::from_slice(&data).ok()
}

#[doc(hidden)]
pub fn review_obd_definition(
    case: &[u8],
    capture: &[u8],
    candidate: &[u8],
    catalog: &std::path::Path,
) -> anyhow::Result<()> {
    let case: Value = serde_json::from_slice(case)?;
    let capture_id = format!("{:x}", Sha256::digest(capture));
    let capture: Value = serde_json::from_slice(capture)?;
    let owner = capture["owner"]
        .as_str()
        .ok_or_else(|| anyhow::anyhow!("Capture owner missing"))?;
    anyhow::ensure!(
        case["evidence_sha256"] == capture_id
            && case["owner_sha256"] == format!("{:x}", Sha256::digest(owner)),
        "Capture differs from the private case evidence"
    );
    let target = &case["target"];
    let validated: Target = serde_json::from_value(target.clone())?;
    anyhow::ensure!(validated.validate(), "Invalid metric route");
    let definition = Definition::from_candidate(candidate, target)
        .ok_or_else(|| anyhow::anyhow!("Invalid reviewed Service 01 definition"))?;
    anyhow::ensure!(
        definition.improves(&capture, target, Some(catalog)),
        "No reproducible difference on the pinned ECU reply"
    );
    Ok(())
}

// Script-produced canonical text is a claim. Replay the actual broker bytes.
fn replies(event: &Value, protocol: u8, request: &str) -> Result<Value, ()> {
    use base64::Engine as _;
    let text = if let Some(wire) = event["adapter_evidence"].as_object() {
        if wire["write_completed"] != true {
            return Err(());
        }
        let bytes = base64::engine::general_purpose::STANDARD
            .decode(wire["wire_reply_base64"].as_str().ok_or(())?)
            .map_err(|_| ())?;
        let mut text = String::from_utf8(bytes).map_err(|_| ())?;
        if text.pop() != Some('>') {
            return Err(());
        }
        text
    } else {
        event["text"].as_str().ok_or(())?.to_owned()
    };
    if text.contains('>') {
        return Err(());
    }
    let result = elm_capture::parse(&text, protocol, request).map_err(|_| ())?;
    (result["capture_complete"] == true)
        .then_some(result)
        .ok_or(())
}

fn support(events: &[&Value], protocol: u8, request: &str, ecu: &str) -> Option<bool> {
    let pid = u8::from_str_radix(&request[2..], 16).ok()?.checked_sub(1)?;
    let probe = format!("01{:02X}", pid / 32 * 32);
    let mut observed = None;
    for event in events {
        if event["request"] != probe && !(event["command"] == probe && event["complete"] == true)
            || event["protocol"]
                .as_u64()
                .is_some_and(|p| p != u64::from(protocol))
        {
            continue;
        }
        let Ok(parsed) = replies(event, protocol, &probe) else {
            continue;
        };
        for row in parsed["messages"]
            .as_array()?
            .iter()
            .filter(|m| m["ecu"] == ecu && m["status"] == "positive_response")
        {
            let bits = row["signal_bytes"]
                .as_str()
                .filter(|v| v.len() == 8)
                .and_then(|v| u32::from_str_radix(v, 16).ok());
            if let Some(bits) = bits {
                let present = bits & (1 << (31 - pid % 32)) != 0;
                if observed.is_some_and(|prior| prior != present) {
                    return None;
                }
                observed = Some(present);
            }
        }
    }
    observed
}

pub(super) fn analyze(
    target: &Target,
    capture: &Value,
    catalog: Option<&std::path::Path>,
) -> Value {
    let decoder = target
        .request
        .as_ref()
        .and(catalog)
        .and_then(|root| core_readings::Snapshot::open(root).ok());
    analyze_with_decoder(target, capture, decoder.as_ref())
}

fn analyze_with_decoder(
    target: &Target,
    capture: &Value,
    decoder: Option<&core_readings::Snapshot>,
) -> Value {
    if let Some(setup) = &target.setup {
        return setup.finding();
    }
    let events = capture["events"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    let setup = capture["acquisition"]["setup_events"]
        .as_array()
        .map(Vec::as_slice)
        .unwrap_or_default();
    let protocol = target
        .protocol
        .or_else(|| capture["acquisition"]["protocol"].as_u64().map(|n| n as u8));
    let finding = |layer: &str, status: &str, next: &str, results: Vec<Value>| {
        json!({"layer":layer,"status":status,"next_action":next,"hardware_verified":false,
            "scope":"submitted_session_only","evidence":{"setup_attempts":setup.len(),"protocol":protocol,
            "request":target.request,"ecu":target.ecu,"window_start":target.window_start,"window_end":target.window_end,"results":results}})
    };
    if target.access == "denied" {
        return finding(
            "transport",
            "access_needed",
            "Grant access from the selected adapter's Android access control.",
            vec![],
        );
    }
    if events.is_empty() && setup.is_empty() {
        if target.request.is_some() {
            return finding(
                "metric_selection",
                "not_requested",
                "Select this metric in a new recording to collect a reply.",
                vec![],
            );
        }
        return finding(
            "transport",
            "no_adapter_exchange",
            "Review the selected adapter and run a vehicle test when available.",
            vec![],
        );
    }
    let mut probes: Vec<_> = events.iter().collect();
    // Earlier probes during an automatic protocol search can belong to another protocol.
    probes.extend(
        setup
            .iter()
            .rev()
            .find(|v| v["command"] == "0100" && v["complete"] == true),
    );
    let Some(request) = target.request.as_deref() else {
        if protocol.is_some_and(|p| {
            probes.iter().any(|v| {
                (v["request"] == "0100" || v["command"] == "0100")
                    && replies(v, p, "0100").ok().and_then(|parsed| {
                        Some(parsed["messages"].as_array()?.iter().any(|m| {
                            m["status"] == "positive_response"
                                && m["signal_bytes"].as_str().is_some_and(|s| s.len() == 8)
                        }))
                    }) == Some(true)
            })
        }) {
            return finding(
                "ecu",
                "support_reply_observed",
                "Review the saved support reply.",
                vec![],
            );
        }
        return finding(
            "adapter_initialization",
            "no_verified_support_reply",
            "Check ignition and review the adapter initialization attempts.",
            vec![],
        );
    };
    let mut results = vec![];
    for (index, event) in events.iter().enumerate() {
        let time = event["observed_at"].as_str().and_then(instant);
        let p = event["protocol"].as_u64().unwrap_or_default() as u8;
        if event["request"] != request
            || protocol.is_some_and(|protocol| p != protocol)
            || target
                .window_start
                .as_deref()
                .and_then(instant)
                .is_some_and(|start| time.is_none_or(|t| t < start))
            || target
                .window_end
                .as_deref()
                .and_then(instant)
                .is_some_and(|end| time.is_none_or(|t| t > end))
        {
            continue;
        }
        let Ok(parsed) = replies(event, p, request) else {
            results.push(json!({"event_index":index,"status":"invalid_reply"}));
            continue;
        };
        let previous = results.len();
        for row in parsed["messages"]
            .as_array()
            .into_iter()
            .flatten()
            .filter(|m| target.ecu.as_deref().is_none_or(|ecu| m["ecu"] == ecu))
        {
            let status = match row["status"].as_str() {
                Some("positive_response") => match &decoder {
                    Some(decoder) => {
                        let value = row["payload"]
                            .as_str()
                            .and_then(|s| elm_capture::bytes(s).ok())
                            .and_then(|payload| decoder.interpret(request, &payload).ok());
                        match value.as_ref().and_then(|value| value["status"].as_str()) {
                            Some("decoded") => "value_observed",
                            Some("source_null") => "source_null",
                            Some("outside_source_encoding_range") => {
                                "outside_source_encoding_range"
                            }
                            _ => "decoder_failure",
                        }
                    }
                    None => "decoder_unavailable",
                },
                Some("negative_response") => "negative_reply",
                _ => "invalid_reply",
            };
            results.push(json!({"event_index":index,"ecu":row["ecu"],"status":status}));
        }
        if results.len() == previous {
            results.push(json!({"event_index":index,"status":"no_reply"}));
        }
    }
    if results.is_empty() {
        if protocol
            .zip(target.ecu.as_deref())
            .is_some_and(|(p, ecu)| support(&probes, p, request, ecu) == Some(false))
        {
            return finding(
                "ecu",
                "unsupported",
                "The selected ECU's saved support reply did not advertise this metric.",
                results,
            );
        }
        return finding(
            "metric_selection",
            "not_requested",
            "Select this metric in a new recording to collect a reply.",
            results,
        );
    }
    let (status, layer, next) = [
        (
            "invalid_reply",
            "ecu",
            "Review the reply format and repeat the read when the connection is stable.",
        ),
        (
            "negative_reply",
            "ecu",
            "Review the ECU's negative reply for this request.",
        ),
        (
            "no_reply",
            "ecu",
            "Check ignition and repeat the read for the selected ECU.",
        ),
        (
            "decoder_failure",
            "decoder",
            "Review the exact payload against the source definition.",
        ),
        (
            "decoder_unavailable",
            "decoder",
            "A reviewed definition is needed to check the saved reply.",
        ),
        (
            "source_null",
            "decoder",
            "The saved bytes contain a source-defined missing value.",
        ),
        (
            "outside_source_encoding_range",
            "decoder",
            "The saved value falls outside the source definition’s encoding range.",
        ),
        (
            "value_observed",
            "decoder",
            "Compare the observed value and units with the expected reading.",
        ),
    ]
    .into_iter()
    .find(|(status, _, _)| results.iter().any(|v| v["status"] == *status))
    .unwrap_or(("no_reply", "ecu", "Collect a reply from the intended ECU."));
    finding(layer, status, next, results)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn metric() -> Target {
        serde_json::from_value(json!({"installation_id":Uuid::new_v4(),"adapter_sha256":"a".repeat(64),
            "adapter":"ELM","transport":"tcp","access":"granted","request":"0105","protocol":6,"ecu":"7E8"})).unwrap()
    }

    fn event(request: &str, text: &str) -> Value {
        json!({"request":request,"protocol":6,"observed_at":"2026-12-08T12:00:00Z","text":text})
    }

    #[test]
    fn classifies_request_support_reply_and_decoder_separately() {
        let target = metric();
        assert!(target.validate());
        let (_root, decoder) = core_readings::Snapshot::fixture();
        let classify = |events: Vec<Value>| {
            analyze_with_decoder(&target, &json!({"events":events}), Some(&decoder))["status"]
                .clone()
        };
        for (events, expected) in [
            (
                vec![event("0100", "7E8 06 41 00 08 00 00 00")],
                "not_requested",
            ),
            (
                vec![event("0100", "7E8 06 41 00 00 00 00 00")],
                "unsupported",
            ),
            (vec![event("0105", "7E9 03 41 05 82")], "no_reply"),
            (vec![event("0105", "NO DATA")], "no_reply"),
            (vec![event("0105", "???")], "invalid_reply"),
            (vec![event("0105", "7E8 02 41 05")], "decoder_failure"),
            (vec![event("0105", "7E8 03 41 05 82")], "value_observed"),
        ] {
            assert_eq!(classify(events), expected);
        }
    }

    #[test]
    fn ignores_forged_script_output_and_samples_outside_the_selected_window() {
        use base64::Engine as _;
        let mut target = metric();
        let mut row = event("0105", "7E8 03 41 05 82");
        row["adapter_evidence"] = json!({"write_completed":true,
            "wire_reply_base64":base64::engine::general_purpose::STANDARD.encode("NO DATA\r>")});
        let capture = json!({"events":[row]});
        assert_eq!(analyze(&target, &capture, None)["status"], "no_reply");
        target.window_start = Some("2026-12-08T12:01:00Z".into());
        target.window_end = target.window_start.clone();
        assert_eq!(analyze(&target, &capture, None)["status"], "not_requested");
    }

    #[test]
    fn reviewed_definition_repairs_a_width_mismatch_for_the_exact_ecu_and_window() {
        let mut target = serde_json::to_value(metric()).unwrap();
        target["window_start"] = json!("2026-12-08T12:00:00Z");
        target["window_end"] = target["window_start"].clone();
        let definition = Definition {
            digest: "a".repeat(64),
            request: "0105".into(),
            protocol: 6,
            ecu: "7E8".into(),
            width: 2,
            multiplier: 1.0,
            divisor: 10.0,
            offset: -40.0,
            unit: "degC".into(),
        };
        let (_root, baseline) = core_readings::Snapshot::fixture();
        let capture = |text| json!({"events":[event("0105",text)]});
        assert!(definition.improves_on(&capture("7E8 04 41 05 05 14"), &target, &baseline));
        assert!(!definition.improves_on(&capture("7E9 04 41 05 05 14"), &target, &baseline));
        assert!(!definition.improves_on(&capture("7E8 03 41 05 82"), &target, &baseline));
        let mut sample = json!({"ecu":"7E8","protocol":6,"request":"0105","raw_reply":"7E8 04 41 05 05 14",
            "definition_sha256":definition.digest,"decoder_version":definition.digest,
            "reading":{"value":90.0,"unit":"degC","status":"decoded"}});
        let mut result = json!({});
        definition.verify_sample(&sample, &mut result);
        assert_eq!(result["arithmetic_verified"], true);
        sample["reading"]["value"] = json!(100);
        definition.verify_sample(&sample, &mut result);
        assert_eq!(result["arithmetic_verified"], false);
    }
}
