//! Narrow, vehicle-independent evidence used by private adapter setup.
use super::*;
use serde_json::{Value, json};

#[derive(Clone, Copy, Deserialize, Serialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub(super) enum Step {
    Access,
    UnsupportedTransport,
    UnsupportedProtocol,
    Open,
    BleMapping,
    Initialization,
    VehicleReply,
    Ready,
    Interrupted,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct BleService {
    uuid: Uuid,
    characteristics: Vec<Characteristic>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct Characteristic {
    uuid: Uuid,
    properties: u8,
    cccd: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Exchange {
    command: String,
    reply: String,
    acknowledged: bool,
    complete: bool,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Attempt {
    pub step: Step,
    pub package_sha256: String,
    pub source_sha256: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    package_version: Option<String>,
    host_sha256: String,
    protocol: Option<u8>,
    ble_services: Vec<BleService>,
    exchanges: Vec<Exchange>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    reading: Option<LiveReading>,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
struct LiveReading {
    command: String,
    reply: String,
    ecu: String,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Setup {
    app_version: String,
    bridge_major: u8,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    verification_version: Option<u8>,
    pub attempt: Attempt,
}

#[derive(Deserialize, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct TrialResult {
    pub id: Uuid,
    pub installation_id: Uuid,
    pub adapter_sha256: String,
    pub envelope_sha256: String,
    pub baseline: Attempt,
    pub candidate: Attempt,
}

fn digest(s: &str) -> bool {
    s.len() == 64
        && s.bytes()
            .all(|b| b.is_ascii_digit() || (b'a'..=b'f').contains(&b))
}

pub(super) fn setup_command(s: &str) -> bool {
    matches!(
        s,
        "ATD" | "ATZ" | "ATE0" | "ATL0" | "ATS1" | "ATH1" | "ATCAF1" | "ATCFC1" | "ATDPN" | "0100"
    ) || (s.len() == 5 && s.starts_with("ATSP") && s.as_bytes()[4].is_ascii_digit())
}

fn support_line(line: &str) -> bool {
    let compact: String = line.chars().filter(|c| !c.is_ascii_whitespace()).collect();
    [3, 8].into_iter().any(|width| {
        (compact.len() == width + 14 || compact.len() == width + 16)
            && compact.bytes().all(|b| b.is_ascii_hexdigit())
            && compact[width..].starts_with("064100")
    })
}

impl Exchange {
    fn valid(&self, transport: &str) -> bool {
        // Some BLE adapters append this fixed adapter status to the prompt in
        // the same notification. Keep the exact bounded suffix for the replay.
        if transport == "ble"
            && self.command == "ATCAF1"
            && self.complete
            && self.reply.len() <= 20
            && self.reply.split_once('>').is_some_and(|(before, after)| {
                before.strip_prefix("OK").is_some_and(line_breaks)
                    && after.strip_prefix("SEARCHING...").is_some_and(line_breaks)
            })
        {
            return true;
        }
        setup_command(&self.command)
            && self.reply.len() <= 2048
            && self
                .reply
                .bytes()
                .all(|b| matches!(b, 9 | 10 | 13 | 32..=126))
            && self.reply.ends_with('>') == self.complete
            && !self.reply.trim_end_matches('>').contains('>')
            && self.reply.bytes().filter(|&b| b == b'>').count() <= 1
            && self
                .reply
                .trim_end_matches('>')
                .lines()
                .flat_map(|line| line.split('\r'))
                .all(|line| {
                    let line = line.trim().to_ascii_uppercase();
                    let protocol = line.strip_prefix('A').unwrap_or(&line);
                    let banner = line
                        .strip_prefix("ELM327 V")
                        .or_else(|| line.strip_prefix("ELM329 V"));
                    line.is_empty()
                        || line == self.command
                        || matches!(
                            line.as_str(),
                            "OK" | "?"
                                | "NO DATA"
                                | "UNABLE TO CONNECT"
                                | "BUS INIT: ERROR"
                                | "BUS ERROR"
                                | "CAN ERROR"
                                | "STOPPED"
                                | "SEARCHING..."
                        )
                        || (self.command == "ATDPN"
                            && protocol.len() == 1
                            && protocol.as_bytes()[0].is_ascii_digit())
                        || (matches!(self.command.as_str(), "ATZ" | "ATD")
                            && banner.is_some_and(|v| {
                                v.len() <= 8
                                    && !v.is_empty()
                                    && v.bytes().all(|b| {
                                        b.is_ascii_digit() || matches!(b, b'.' | b'A'..=b'F')
                                    })
                            }))
                        || (self.command == "0100" && support_line(&line))
                })
    }
}

fn line_breaks(text: &str) -> bool {
    !text.is_empty() && text.bytes().all(|byte| matches!(byte, b'\r' | b'\n'))
}

impl Attempt {
    pub fn valid(&self, transport: &str) -> bool {
        [&self.source_sha256, &self.package_sha256, &self.host_sha256]
            .iter()
            .all(|s| digest(s))
            && self.package_version.as_ref().is_none_or(|version| {
                version.len() <= 32
                    && version.split('.').count() == 3
                    && version
                        .split('.')
                        .all(|part| !part.is_empty() && part.bytes().all(|b| b.is_ascii_digit()))
            })
            && self.protocol.is_none_or(|p| (1..=9).contains(&p))
            && (transport == "ble" || self.ble_services.is_empty())
            && self.ble_services.len() <= 32
            && self
                .ble_services
                .iter()
                .map(|s| s.characteristics.len())
                .sum::<usize>()
                <= 128
            && self.exchanges.len() <= 32
            && self
                .exchanges
                .iter()
                .all(|exchange| exchange.valid(transport))
    }

    fn complete_exchanges(&self) -> bool {
        !self.exchanges.is_empty() && self.exchanges.iter().all(|e| e.complete && e.acknowledged)
    }

    fn support_reply(&self) -> Option<u8> {
        let protocol = self.protocol.filter(|p| (6..=9).contains(p))?;
        let protocol_reply = self.exchanges.iter().rfind(|e| e.command == "ATDPN")?;
        let number = protocol_reply
            .reply
            .trim_end_matches('>')
            .trim()
            .trim_start_matches('A');
        if number.parse::<u8>().ok()? != protocol {
            return None;
        }
        let support = self.exchanges.iter().rfind(|e| e.command == "0100")?;
        let decoded =
            elm_capture::parse(support.reply.strip_suffix('>')?, protocol, "0100").ok()?;
        (decoded["capture_complete"] == true
            && decoded["messages"].as_array().is_some_and(|rows| {
                !rows.is_empty()
                    && rows.iter().all(|row| {
                        row["status"] == "positive_response"
                            && row["signal_bytes"]
                                .as_str()
                                .is_some_and(|bytes| bytes.len() == 8)
                    })
            }))
        .then_some(protocol)
    }

    fn live_reply(&self, protocol: u8) -> Option<()> {
        let reading = self.reading.as_ref()?;
        let (pid, width) = match reading.command.as_str() {
            "010C" => (12, 4),
            "0105" => (5, 2),
            "010D" => (13, 2),
            _ => return None,
        };
        let header = if matches!(protocol, 6 | 8) { 3 } else { 8 };
        if reading.reply.len() != header + 6 + width
            || !reading.reply.bytes().all(|b| b.is_ascii_hexdigit())
        {
            return None;
        }
        let support = self.exchanges.iter().rfind(|e| e.command == "0100")?;
        let decoded =
            elm_capture::parse(support.reply.strip_suffix('>')?, protocol, "0100").ok()?;
        let mut sources = decoded["messages"]
            .as_array()?
            .iter()
            .filter(|row| row["ecu"] == reading.ecu);
        let mask = u32::from_str_radix(sources.next()?["signal_bytes"].as_str()?, 16).ok()?;
        if sources.next().is_some() || mask & (1 << (32 - pid)) == 0 {
            return None;
        }
        let live = elm_capture::parse(&reading.reply, protocol, &reading.command).ok()?;
        let [row] = live["messages"].as_array()?.as_slice() else {
            return None;
        };
        let bytes = row["signal_bytes"].as_str()?;
        let raw = u32::from_str_radix(bytes, 16).ok()?;
        // The pinned standard-core decoder treats these encodings as null.
        let decoded = match pid {
            12 => raw < 0xfffe,
            13 => raw < 0xff,
            _ => true,
        };
        (live["capture_complete"] == true
            && row["ecu"] == reading.ecu
            && row["status"] == "positive_response"
            && bytes.len() == width
            && decoded)
            .then_some(())
    }

    fn repeats(&self, original: &Self) -> bool {
        if self.step != original.step
            || self.source_sha256 != original.source_sha256
            || self.package_sha256 != original.package_sha256
            || self.host_sha256 != original.host_sha256
            || self.package_version != original.package_version
            || self.protocol != original.protocol
            || !same_inventory(&self.ble_services, &original.ble_services)
            || self.support_reply().is_some()
            || original.support_reply().is_some()
        {
            return false;
        }
        match self.step {
            Step::BleMapping => {
                self.exchanges.is_empty()
                    && original.exchanges.is_empty()
                    && !self.ble_services.is_empty()
            }
            Step::Initialization | Step::VehicleReply => {
                self.complete_exchanges()
                    && original.complete_exchanges()
                    && self
                        .exchanges
                        .iter()
                        .map(|e| (&e.command, signature(e)))
                        .eq(original
                            .exchanges
                            .iter()
                            .map(|e| (&e.command, signature(e))))
            }
            _ => false,
        }
    }
}

fn signature(e: &Exchange) -> String {
    e.reply
        .trim_end_matches('>')
        .split(['\r', '\n'])
        .map(str::trim)
        .filter(|line| !line.is_empty() && !line.eq_ignore_ascii_case(&e.command))
        .collect::<Vec<_>>()
        .join(" ")
        .to_ascii_uppercase()
}

fn same_inventory(a: &[BleService], b: &[BleService]) -> bool {
    fn inventory(rows: &[BleService]) -> Vec<(Uuid, Uuid, u8, bool)> {
        let mut result: Vec<_> = rows
            .iter()
            .flat_map(|s| {
                s.characteristics
                    .iter()
                    .map(|c| (s.uuid, c.uuid, c.properties, c.cccd))
            })
            .collect();
        result.sort_unstable();
        result
    }
    a.len() == b.len() && inventory(a) == inventory(b)
}

impl Setup {
    pub fn valid(&self, transport: &str, package: Option<&str>) -> bool {
        self.bridge_major == 1
            && matches!(self.verification_version, None | Some(2))
            && !self.app_version.is_empty()
            && self.app_version.len() <= 40
            && self
                .app_version
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'-' | b'+'))
            && package == Some(self.attempt.package_sha256.as_str())
            && self.attempt.valid(transport)
            && self.attempt.step != Step::Ready
            && self.attempt.reading.is_none()
    }

    pub fn repairable(&self) -> bool {
        self.attempt.repeats(&self.attempt)
    }

    pub fn finding(&self) -> Value {
        let (layer, status, next) = match self.attempt.step {
            Step::Access => (
                "transport",
                "access_needed",
                "Return to Connection and use the selected device’s Android access control.",
            ),
            Step::UnsupportedTransport => (
                "transport",
                "native_support_needed",
                "This device needs native transport support. A private fix cannot add a new Android transport.",
            ),
            Step::UnsupportedProtocol => (
                "ecu",
                "native_support_needed",
                "This protocol needs a native-reviewed repair. Automatic private repairs currently require a CAN support reply.",
            ),
            Step::Open => (
                "transport",
                "connection_failed",
                "Check power, pairing or the documented network or serial settings, then run a new check.",
            ),
            Step::BleMapping => (
                "transport",
                "ble_mapping_unrecognized",
                "Checking the Bluetooth service and characteristic properties.",
            ),
            Step::Initialization => (
                "adapter_initialization",
                "initialization_failed",
                "Checking the adapter’s initialization replies.",
            ),
            Step::VehicleReply => (
                "ecu",
                "no_verified_support_reply",
                "Check that the ignition is on and keep this adapter connected to the same vehicle.",
            ),
            Step::Interrupted | Step::Ready => (
                "transport",
                "more_evidence_needed",
                "Run a fresh vehicle check with the selected adapter.",
            ),
        };
        json!({"layer":layer,"status":status,"next_action":next,"hardware_verified":false,"scope":"submitted_session_only"})
    }
}

impl TrialResult {
    pub fn verify(&self, target: &Value, candidate: &str) -> Option<u8> {
        let transport = target["transport"].as_str()?;
        let original: Setup = serde_json::from_value(target["setup"].clone()).ok()?;
        if self.id.is_nil()
            || target["installation_id"] != self.installation_id.to_string()
            || target["adapter_sha256"] != self.adapter_sha256
            || !digest(&self.envelope_sha256)
            || !self.baseline.valid(transport)
            || !self.candidate.valid(transport)
            || !self.baseline.repeats(&original.attempt)
            || self.candidate.step != Step::Ready
            || self.candidate.package_sha256 != candidate
            || self.candidate.source_sha256 != candidate
            || self.candidate.host_sha256 != self.baseline.host_sha256
            || !self.candidate.complete_exchanges()
            || !same_inventory(&self.baseline.ble_services, &self.candidate.ble_services)
        {
            return None;
        }
        let protocol = self.candidate.support_reply()?;
        if original.verification_version == Some(2) || self.candidate.reading.is_some() {
            self.candidate.live_reply(protocol)?;
        }
        Some(protocol)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn attempt(step: &str, source: &str, protocol: Option<u8>, exchanges: Value) -> Value {
        json!({"step":step,"package_sha256":source,"source_sha256":source,"host_sha256":"c".repeat(64),
            "protocol":protocol,"ble_services":[],"exchanges":exchanges})
    }

    #[test]
    fn comparison_requires_reproduced_complete_baseline_and_valid_candidate_wire() {
        let baseline = "a".repeat(64);
        let candidate = "b".repeat(64);
        let installation = Uuid::new_v4();
        let failed = attempt(
            "initialization",
            &baseline,
            None,
            json!([{"command":"ATD","reply":"ELM327 v1.5\r>","acknowledged":true,"complete":true}]),
        );
        let fixed = attempt(
            "ready",
            &candidate,
            Some(6),
            json!([
                {"command":"0100","reply":"7E8 06 41 00 BE 3F A8 13\r>","acknowledged":true,"complete":true},
                {"command":"ATDPN","reply":"A6\r>","acknowledged":true,"complete":true}
            ]),
        );
        let target = json!({"transport":"tcp","installation_id":installation,"adapter_sha256":"d".repeat(64),
            "setup":{"app_version":"0.11.15","bridge_major":1,"verification_version":2,"attempt":failed}});
        let mut result = json!({"id":Uuid::new_v4(),"installation_id":installation,"adapter_sha256":"d".repeat(64),
            "envelope_sha256":"e".repeat(64),"baseline":failed,"candidate":fixed});
        let verify = |result: &Value| {
            serde_json::from_value::<TrialResult>(result.clone())
                .unwrap()
                .verify(&target, &candidate)
        };
        assert_eq!(verify(&result), None);
        result["candidate"]["reading"] =
            json!({"command":"010C","reply":"7E804410C0000","ecu":"7E8"});
        let valid = result.clone();
        assert_eq!(verify(&result), Some(6));
        result["candidate"]["reading"]["reply"] = json!("7E904410C0000");
        assert_eq!(verify(&result), None);
        result = valid.clone();
        result["candidate"]["exchanges"][0]["reply"] = json!("7E8 06 41 00 00 00 00 00\r>");
        assert_eq!(verify(&result), None);
        result = valid.clone();
        result["baseline"]["exchanges"][0]["acknowledged"] = json!(false);
        assert_eq!(verify(&result), None);
        result = valid.clone();
        result["baseline"]["step"] = json!("ready");
        assert_eq!(verify(&result), None);
        result = valid.clone();
        result["candidate"]["exchanges"][0]["reply"] = json!("7E8 06 41 00 BE 3F A8\r>");
        assert_eq!(verify(&result), None);
        result = valid.clone();
        result["candidate"]["exchanges"][0]["reply"] =
            json!("7E8 06 41 00 BE 3F A8 13\r1M8GDM9AXKP042788\r>");
        assert_eq!(verify(&result), None);
        result = valid;
        result["installation_id"] = json!(Uuid::new_v4());
        assert_eq!(verify(&result), None);
    }

    #[test]
    fn non_wire_failures_have_distinct_recovery_and_never_admit_private_repairs() {
        for (step, status) in [
            ("access", "access_needed"),
            ("unsupported_transport", "native_support_needed"),
            ("open", "connection_failed"),
            ("interrupted", "more_evidence_needed"),
        ] {
            let setup: Setup =
                serde_json::from_value(json!({"app_version":"1.0.0","bridge_major":1,
                "attempt":attempt(step,&"a".repeat(64), None,json!([]))}))
                .unwrap();
            assert_eq!(setup.finding()["status"], status);
            assert!(!setup.repairable());
        }
    }
}
