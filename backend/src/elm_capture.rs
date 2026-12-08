//! Bounded ATH1 text interpretation, independently expressed from our Python parser.
//! Classic CAN/ISO-TP and complete legacy headers; no socket or vehicle operation.
use serde_json::{Value, json};

pub(super) fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02X}")).collect()
}

pub(super) fn bytes(text: &str) -> Result<Vec<u8>, String> {
    if text.is_empty()
        || !text.len().is_multiple_of(2)
        || !text.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return Err("invalid_hex_bytes".into());
    }
    (0..text.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&text[i..i + 2], 16).map_err(|_| "invalid_hex_bytes".into()))
        .collect()
}

struct Pending {
    size: usize,
    data: Vec<u8>,
    next: u8,
    frames: Vec<String>,
}

pub(super) fn parse(text: &str, protocol: u8, request: &str) -> Result<Value, String> {
    if text.len() > 8192
        || !(1..=9).contains(&protocol)
        || !text
            .bytes()
            .all(|b| (9..=13).contains(&b) || (32..=126).contains(&b))
    {
        return Err("invalid_capture_bounds_or_protocol".into());
    }
    if text
        .split_once('>')
        .is_some_and(|(_, tail)| !tail.trim().is_empty())
    {
        return Err("multiple_prompt_delimited_ELM_exchanges".into());
    }
    let requested = bytes(request)?;
    if !matches!(
        (requested[0], requested.len()),
        (1, 2) | (2, 3) | (3, 1) | (7, 1) | (9, 2) | (10, 1)
    ) {
        return Err("outside_standard_capture_read_scope".into());
    }
    let mut messages = vec![];
    let mut adapter = vec![];
    let mut pending: Vec<(String, Pending)> = vec![];
    for line in text.split(['\r', '\n', '\x0b', '\x0c', '>']) {
        let line = line.trim().to_ascii_uppercase();
        if line.is_empty() || line.replace(' ', "") == request {
            continue;
        }
        if ["NO DATA", "OK", "BUS INIT: OK"].contains(&line.as_str())
            || line.starts_with("SEARCHING")
        {
            adapter.push(line);
            continue;
        }
        if [
            "UNABLE TO CONNECT",
            "CAN ERROR",
            "BUS ERROR",
            "BUS INIT: ERROR",
            "BUFFER FULL",
            "STOPPED",
            "DATA ERROR",
            "RX ERROR",
            "LV RESET",
            "?",
        ]
        .iter()
        .any(|e| line.contains(e))
        {
            return Err("adapter_error".into());
        }
        let compact: String = line.split_whitespace().collect();
        if !compact.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err("unrecognized_response_line".into());
        }
        if protocol >= 6 {
            let width = if [6, 8].contains(&protocol) { 3 } else { 8 };
            if compact.len() <= width || !(compact.len() - width).is_multiple_of(2) {
                return Err("missing_CAN_header_or_malformed_data".into());
            }
            let ecu = &compact[..width];
            let address = u32::from_str_radix(ecu, 16).map_err(|_| "invalid_CAN_ID")?;
            if address > if width == 3 { 0x7FF } else { 0x1FFFFFFF } {
                return Err("CAN_ID_outside_protocol_range".into());
            }
            let data = bytes(&compact[width..])?;
            if !(1..=8).contains(&data.len()) {
                return Err("outside_classic_CAN_frame_bounds".into());
            }
            let index = pending.iter().position(|(id, _)| id == ecu);
            match data[0] >> 4 {
                0 => {
                    let size = (data[0] & 15) as usize;
                    if !(1..8).contains(&size) || data.len() < size + 1 || index.is_some() {
                        return Err("invalid_or_overlapping_ISOTP_single_frame".into());
                    }
                    messages.push(
                        json!({"ecu":ecu,"payload":hex(&data[1..size+1]),"raw_frames":[line]}),
                    );
                }
                1 => {
                    if data.len() != 8 || index.is_some() {
                        return Err("invalid_or_overlapping_ISOTP_first_frame".into());
                    }
                    let size = usize::from(data[0] & 15) * 256 + usize::from(data[1]);
                    if !(8..=4095).contains(&size) {
                        return Err("unsupported_ISOTP_length".into());
                    }
                    pending.push((
                        ecu.into(),
                        Pending {
                            size,
                            data: data[2..].to_vec(),
                            next: 1,
                            frames: vec![line],
                        },
                    ));
                }
                2 => {
                    let index = index.ok_or("missing_ISOTP_first_frame")?;
                    let state = &mut pending[index].1;
                    if data[0] & 15 != state.next {
                        return Err("ISOTP_sequence_mismatch".into());
                    }
                    if data.len() < 2 || data.len() - 1 < (state.size - state.data.len()).min(7) {
                        return Err("truncated_ISOTP_consecutive_frame".into());
                    }
                    state.data.extend_from_slice(&data[1..]);
                    state.frames.push(line);
                    state.next = (state.next + 1) % 16;
                    if state.data.len() >= state.size {
                        messages.push(json!({"ecu":ecu,"payload":hex(&state.data[..state.size]),"raw_frames":state.frames}));
                        pending.remove(index);
                    }
                }
                3 => adapter.push(format!("FLOW_CONTROL {line}")),
                _ => return Err("unsupported_CAN_PCI_type".into()),
            }
        } else {
            let data = bytes(&compact)?;
            if data.len() < 5 {
                return Err("missing_legacy_header_payload_or_checksum".into());
            }
            messages.push(json!({"ecu":hex(&data[..3]),"payload":hex(&data[3..data.len()-1]),"checksum_byte":hex(&data[data.len()-1..]),
                "checksum_checked_by_this_module":false,"raw_frames":[line]}));
        }
    }
    for message in &mut messages {
        message["protocol"] = json!(protocol);
        let payload = bytes(message["payload"].as_str().ok_or("missing_payload")?)?;
        if payload.starts_with(&[0x7F, requested[0]]) {
            if payload.len() != 3 {
                if [2, 3, 7, 10].contains(&requested[0]) {
                    message["status"] = json!("malformed_negative_response");
                    continue;
                }
                return Err("malformed_negative_response".into());
            }
            message["status"] = json!("negative_response");
            message["negative_response_code"] = json!(hex(&payload[2..]));
        } else {
            let mut expected = vec![requested[0] + 0x40];
            expected.extend_from_slice(&requested[1..]);
            if !payload.starts_with(&expected) {
                message["status"] = json!("does_not_match_request");
            } else {
                message["status"] = json!("positive_response");
                if [1, 2].contains(&requested[0]) {
                    message["signal_bytes"] = json!(hex(&payload[expected.len()..]));
                }
            }
        }
    }
    let incomplete:Vec<_>=pending.iter().map(|(ecu,state)|json!({"ecu":ecu,"expected_bytes":state.size,"received_bytes":state.data.len()})).collect();
    Ok(
        json!({"messages":messages,"adapter_messages":adapter,"capture_complete":incomplete.is_empty(),"incomplete":incomplete,"vehicle_verified":false}),
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn prompt_ends_one_exchange_without_reusing_pending_or_legacy_frames() {
        for (protocol, text) in [
            (
                6,
                "7E81014490201314731\r>7E8214A433534343452\r7E82237323532333637\r",
            ),
            (2, "486B104906011791BC8200\r>486B104906021791BC8200\r"),
            (6, "NO DATA\r>>"),
        ] {
            assert_eq!(
                parse(text, protocol, if protocol == 2 { "0906" } else { "0902" }).unwrap_err(),
                "multiple_prompt_delimited_ELM_exchanges"
            );
        }
        assert_eq!(
            parse("7E8074906011791BC82\r>\r ", 6, "0906").unwrap()["messages"][0]["payload"],
            "4906011791BC82"
        );
    }
    #[test]
    fn classic_can_legacy_and_distinct_responders_preserve_exact_bytes() {
        for protocol in 1..=9 {
            let text = if protocol < 6 {
                "48 6B 10 41 0C 1A F8 00\r"
            } else if [6, 8].contains(&protocol) {
                "7E8 04 41 0C 1A F8\r7E9 04 41 0C 00 00\r"
            } else {
                "18DAF110 04 41 0C 1A F8\r18DAF118 04 41 0C 00 00\r"
            };
            let p = parse(text, protocol, "010C").unwrap();
            assert_eq!(p["messages"][0]["payload"], "410C1AF8");
            assert_eq!(p["messages"][0]["signal_bytes"], "1AF8");
            assert_eq!(p["messages"][0]["status"], "positive_response");
            if protocol < 6 {
                assert_eq!(p["messages"][0]["checksum_checked_by_this_module"], false);
            } else {
                assert_eq!(p["messages"].as_array().unwrap().len(), 2);
            }
        }
    }
    #[test]
    fn interleaved_isotp_and_incomplete_streams_are_not_combined() {
        let p = parse(
            "7E8 10 0A 49 02 01 31 32 33\r7E9 03 7F 09 78\r7E8 21 34 35 36 37 00 00 00\r",
            6,
            "0902",
        )
        .unwrap();
        assert_eq!(p["messages"][0]["ecu"], "7E9");
        assert_eq!(p["messages"][0]["status"], "negative_response");
        assert_eq!(p["messages"][1]["payload"], "49020131323334353637");
        let p = parse("7E8 10 0A 49 02 01 31 32 33\r7E9 03 7F 09 78\r", 6, "0902").unwrap();
        assert_eq!(p["capture_complete"], false);
        assert_eq!(p["incomplete"][0]["ecu"], "7E8");
        assert_eq!(p["messages"].as_array().unwrap().len(), 1);
    }
    #[test]
    fn errors_wrong_sequence_missing_headers_and_malformed_replies_never_produce_values() {
        for text in [
            "CAN ERROR\r",
            "410C1AF8\r",
            "7E8 21 00 00\r",
            "7E8 10 0A 41 0C 00 00 00 00\r7E8 22 00 00 00 00\r",
            "7E8 04 7F 01 11 00\r",
            "800 04 41 0C 00 00\r",
        ] {
            assert!(parse(text, 6, "010C").is_err(), "{text}");
        }
        let p = parse("010C\rSEARCHING...\rNO DATA\r>", 6, "010C").unwrap();
        assert_eq!(p["messages"], json!([]));
        assert_eq!(p["adapter_messages"], json!(["SEARCHING...", "NO DATA"]));
        assert_eq!(
            parse("7E8 04 41 0D 00 00\r", 6, "010C").unwrap()["messages"][0]["status"],
            "does_not_match_request"
        );
    }
}
