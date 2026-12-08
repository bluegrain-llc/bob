//! Independent numeric interpretation of reviewed local HDS-family facts. No OEM text export.
use super::*;
use rusqlite::{Connection, OpenFlags, OptionalExtension, params};
use serde_json::{Value, json};
use std::{
    os::unix::ffi::OsStrExt,
    path::{Component, Path},
};
pub(super) const MAX_RECIPE_BYTES: usize = 78;
const REVIEW: &[u8] = include_bytes!("../../diagnostics/honda-suite-reviews.json");
fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "honda_source_unavailable",
        "Local Honda source facts are unavailable or failed integrity checks. No connection was made",
    )
}
fn relative(text: &str) -> Result<&Path, ApiError> {
    let p = Path::new(text);
    if text.is_empty() || p.components().any(|v| !matches!(v, Component::Normal(_))) {
        return Err(unavailable());
    }
    Ok(p)
}
fn read(path: &Path, max: usize) -> Result<Vec<u8>, ApiError> {
    if path
        .ancestors()
        .any(|p| std::fs::symlink_metadata(p).is_ok_and(|m| m.file_type().is_symlink()))
    {
        return Err(unavailable());
    }
    let f = std::fs::File::open(path).map_err(|_| unavailable())?;
    if !f
        .metadata()
        .is_ok_and(|m| m.is_file() && m.len() <= max as u64)
    {
        return Err(unavailable());
    }
    use std::io::Read;
    let mut bytes = vec![];
    f.take(max as u64 + 1)
        .read_to_end(&mut bytes)
        .map_err(|_| unavailable())?;
    if bytes.len() > max {
        return Err(unavailable());
    }
    Ok(bytes)
}
fn source(root: &Path, review_bytes: &[u8]) -> Result<(Connection, Value), ApiError> {
    let review: Value = serde_json::from_slice(review_bytes).map_err(|_| unavailable())?;
    let folder = root.join(relative(
        review["folder"].as_str().ok_or_else(unavailable)?,
    )?);
    for (name, digest) in review["hashes"].as_object().ok_or_else(unavailable)? {
        let bytes = read(&folder.join(relative(name)?), 32 * 1024 * 1024)?;
        if format!("{:x}", Sha256::digest(&bytes)) != digest.as_str().ok_or_else(unavailable)? {
            return Err(unavailable());
        }
    }
    let metadata: Value = serde_json::from_slice(&read(&folder.join("metadata.json"), 64 * 1024)?)
        .map_err(|_| unavailable())?;
    if ["repository", "commit", "hashes"]
        .iter()
        .any(|k| metadata[*k] != review[*k])
    {
        return Err(unavailable());
    }
    let database = folder.join(relative(
        review["database"].as_str().ok_or_else(unavailable)?,
    )?);
    // Read only the checked main image; ordinary read-only opens can consume unpinned WAL pages.
    let absolute = std::fs::canonicalize(database).map_err(|_| unavailable())?;
    let encoded: String = absolute
        .as_os_str()
        .as_bytes()
        .iter()
        .map(|b| {
            if b.is_ascii_alphanumeric() || b"/._-".contains(b) {
                char::from(*b).to_string()
            } else {
                format!("%{b:02X}")
            }
        })
        .collect();
    let db = Connection::open_with_flags(
        format!("file:{encoded}?immutable=1"),
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_URI,
    )
    .map_err(|_| unavailable())?;
    db.execute_batch("PRAGMA trusted_schema=OFF; PRAGMA query_only=ON")
        .map_err(|_| unavailable())?;
    Ok((db, review))
}
#[derive(Clone)]
struct Part {
    symbol: String,
    unit: String,
    part: i64,
    offset: i64,
    mask: i64,
    converters: String,
}
fn blocked(mut result: Value, reason: &str) -> Value {
    result["blocked_reasons"] = json!([reason]);
    result
}
fn convert(eq: i64, c: &[f64], points: &[(f64, f64)], inputs: &[f64]) -> Result<f64, &'static str> {
    if inputs.is_empty()
        || inputs
            .iter()
            .chain(c)
            .chain(points.iter().flat_map(|(x, y)| [x, y]))
            .any(|v| !v.is_finite())
    {
        return Err("nonfinite_or_missing_numeric_input");
    }
    let value = match (eq, c.len(), inputs.len()) {
        (0, 2, 1) => c[0] * inputs[0] + c[1],
        (1, 3, 1) => {
            let d = c[0] * inputs[0] + c[1];
            if d == 0.0 {
                return Err("zero_denominator");
            }
            c[2] / d
        }
        (2, 3, 2) => c[0] * inputs[0] + c[1] * inputs[1] + c[2],
        (-1, _, 1) if points.len() >= 2 => {
            if points.windows(2).any(|p| p[0].0 > p[1].0) {
                return Err("nonmonotonic_source_map");
            }
            let x = inputs[0];
            if x < points[0].0 || x > points[points.len() - 1].0 {
                return Err("outside_source_map_domain");
            }
            let right = points.partition_point(|p| p.0 <= x);
            if right == points.len() {
                points[points.len() - 1].1
            } else {
                let (x0, y0) = points[right - 1];
                let (x1, y1) = points[right];
                y0 + (x - x0) * (y1 - y0) / (x1 - x0)
            }
        }
        _ => return Err("unreviewed_equation_or_coefficient_input_count"),
    };
    if !value.is_finite() {
        return Err("nonfinite_numeric_result");
    }
    Ok(value)
}
fn selector(recipe: &str) -> Result<(&str, u16, u32), ApiError> {
    if recipe.len() > MAX_RECIPE_BYTES {
        return Err(ApiError::invalid());
    }
    let mut pieces = recipe.split(':');
    let system = pieces.next().ok_or_else(ApiError::invalid)?;
    let identifier = pieces.next().ok_or_else(ApiError::invalid)?;
    let signal = pieces.next().ok_or_else(ApiError::invalid)?;
    if pieces.next().is_some()
        || system.is_empty()
        || system.len() > 64
        || !system
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"_()-".contains(&b))
    {
        return Err(ApiError::invalid());
    }
    let did: u16 = identifier.parse().map_err(|_| ApiError::invalid())?;
    let signal: u32 = signal.parse().map_err(|_| ApiError::invalid())?;
    if signal > 1000000 || recipe != format!("{system}:{did}:{signal}") {
        return Err(ApiError::invalid());
    }
    Ok((system, did, signal))
}

#[allow(clippy::too_many_arguments)]
fn interpret(
    db: &Connection,
    review: &Value,
    recipe: &str,
    protocol: u8,
    request: &[u8],
    reply: &[u8],
    converter: Option<u64>,
) -> Result<Value, ApiError> {
    let (system, did, signal) = selector(recipe)?;
    let family: Option<String> = db
        .query_row("SELECT family FROM systems WHERE name=?", [system], |r| {
            r.get(0)
        })
        .optional()
        .map_err(|_| unavailable())?;
    let family = family.ok_or_else(ApiError::invalid)?;
    let mut statement=db.prepare("SELECT symbol,unit,part,offset,mask,converters FROM can_signal_parts WHERE system=? AND did=? AND signal=? ORDER BY part LIMIT 4097").map_err(|_|unavailable())?;
    let rows = statement
        .query_map(params![system, did, signal], |r| {
            Ok(Part {
                symbol: r.get(0)?,
                unit: r.get(1)?,
                part: r.get(2)?,
                offset: r.get(3)?,
                mask: r.get(4)?,
                converters: r.get(5)?,
            })
        })
        .map_err(|_| unavailable())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| unavailable())?;
    if rows.is_empty() {
        return Err(ApiError::invalid());
    }
    if rows.len() > 4096
        || rows
            .iter()
            .any(|r| r.symbol.len() > 256 || r.unit.len() > 256 || r.converters.len() > 4096)
    {
        return Err(unavailable());
    }
    let mut result = json!({"selector":{"system":system,"identifier":did,"signal":signal},"family":family,"symbol":rows[0].symbol,"protocol_claim":protocol,"decoded":null,"status":"blocked_source_review","blocked_reasons":[],"metric_configuration_binding":"not_established","healthy_assessment":null,"live_vehicle_connection":false,
        "source":{"repository":review["repository"],"commit":review["commit"],"database_sha256":review["hashes"][review["database"].as_str().ok_or_else(unavailable)?],"review_sha256":format!("{:x}",Sha256::digest(REVIEW)),"reuse":review["reuse"]}});
    if !((family == "VCAN" && (6..=9).contains(&protocol))
        || (family == "VKWP" && [4, 5].contains(&protocol) && did <= 255))
    {
        return Ok(blocked(
            result,
            "source_family_or_protocol_not_implemented_DIAG_H_is_separate",
        ));
    }
    let expected = if family == "VCAN" {
        vec![0x22, (did >> 8) as u8, did as u8]
    } else {
        vec![0x21, did as u8]
    };
    if request != expected || reply.is_empty() {
        return Err(ApiError::invalid());
    }
    result["request"] = json!(
        request
            .iter()
            .map(|b| format!("{b:02X}"))
            .collect::<String>()
    );
    if reply[0] == 0x7f {
        if reply.len() != 3 || reply[1] != request[0] {
            return Err(ApiError::invalid());
        }
        result["status"] = json!(if reply[2] == 0x78 {
            "response_pending"
        } else {
            "negative_response"
        });
        result["negative_response_code"] = json!(reply[2]);
        return Ok(result);
    }
    let mut echo = expected;
    echo[0] += 0x40;
    if !reply.starts_with(&echo) {
        return Err(ApiError::invalid());
    }
    let data = &reply[echo.len()..];
    let mut stmt = db
        .prepare(
            "SELECT DISTINCT size FROM can_packets WHERE system=? AND did=? ORDER BY size LIMIT 3",
        )
        .map_err(|_| unavailable())?;
    let sizes = stmt
        .query_map(params![system, did], |r| r.get::<_, i64>(0))
        .map_err(|_| unavailable())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| unavailable())?;
    result["source_packet_sizes"] = json!(sizes);
    if sizes.len() > 1 {
        return Ok(blocked(result, "ambiguous_source_packet_size"));
    }
    if sizes.first().is_some_and(|v| *v != data.len() as i64) {
        return Ok(blocked(result, "source_packet_length_mismatch"));
    }
    if rows.iter().enumerate().any(|(i, r)| {
        r.part != i as i64
            || r.symbol != rows[0].symbol
            || r.unit != rows[0].unit
            || r.converters != rows[0].converters
    }) {
        return Ok(blocked(result, "ambiguous_or_noncontiguous_source_parts"));
    }
    let mut parts = vec![];
    let mut raw = Some(0_u64);
    for row in &rows {
        if row.offset < 0 || row.offset as usize >= data.len() {
            return Ok(blocked(result, "short_or_invalid_source_offset"));
        }
        if !(1..=255).contains(&row.mask) {
            return Ok(blocked(result, "invalid_source_mask"));
        }
        let mask = row.mask as u8;
        let shift = mask.trailing_zeros();
        let normal = u16::from(mask >> shift);
        if normal & (normal + 1) != 0 {
            return Ok(blocked(result, "noncontiguous_source_mask_requires_review"));
        }
        let value = (data[row.offset as usize] & mask) >> shift;
        parts.push(f64::from(value));
        raw = raw
            .and_then(|v| v.checked_mul(1_u64 << mask.count_ones()))
            .and_then(|v| v.checked_add(u64::from(value)));
    }
    result["raw"] = json!(raw);
    result["layout"] = json!(
        rows.iter()
            .map(|r| json!({"offset":r.offset,"mask":r.mask}))
            .collect::<Vec<_>>()
    );
    let ids = rows[0].converters.split_whitespace().collect::<Vec<_>>();
    if ids.is_empty() {
        return Ok(blocked(
            result,
            "no_converter_raw_only_not_engineering_value",
        ));
    }
    let mut converters = vec![];
    let mut seen = std::collections::HashSet::new();
    for id in ids {
        if id.len() > 10 || !id.bytes().all(|b| b.is_ascii_digit()) {
            return Ok(blocked(result, "invalid_source_converter_id"));
        }
        let id: u64 = id.parse().map_err(|_| unavailable())?;
        if !seen.insert(id) {
            continue;
        }
        let item:Option<(i64,String)>=db.query_row("SELECT c.equation,COALESCE(u.name,'') FROM converters c LEFT JOIN units u ON u.id=c.out_unit WHERE c.id=?",[id],|r|Ok((r.get(0)?,r.get(1)?))).optional().map_err(|_|unavailable())?;
        let Some((eq, unit)) = item else {
            return Ok(blocked(result, "missing_source_converter"));
        };
        converters.push((id, eq, unit));
    }
    let mut choices = converters
        .iter()
        .filter(|c| converter.map_or(c.2 == rows[0].unit, |id| c.0 == id))
        .collect::<Vec<_>>();
    if choices.is_empty() && converter.is_none() && converters.len() == 1 {
        choices = converters.iter().collect();
    }
    if choices.len() != 1 {
        return Ok(blocked(result, "explicit_converter_selection_required"));
    }
    let (id, eq, unit) = choices[0];
    let states: bool = db
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM converter_states WHERE converter=?)",
            [id],
            |r| r.get(0),
        )
        .map_err(|_| unavailable())?;
    if states {
        return Ok(blocked(
            result,
            "state_definition_held_no_engineering_number",
        ));
    }
    let mut stmt = db
        .prepare(
            "SELECT value FROM converter_coefficients WHERE converter=? ORDER BY idx LIMIT 4097",
        )
        .map_err(|_| unavailable())?;
    let coefficients = stmt
        .query_map([id], |r| r.get::<_, f64>(0))
        .map_err(|_| unavailable())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| unavailable())?;
    let mut stmt = db
        .prepare("SELECT x,y FROM converter_map WHERE converter=? ORDER BY idx LIMIT 16385")
        .map_err(|_| unavailable())?;
    let points = stmt
        .query_map([id], |r| Ok((r.get::<_, f64>(0)?, r.get::<_, f64>(1)?)))
        .map_err(|_| unavailable())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| unavailable())?;
    if coefficients.len() > 4096 || points.len() > 16384 || unit.len() > 256 {
        return Err(unavailable());
    }
    result["conversion"] =
        json!({"id":id,"equation":eq,"coefficients":coefficients,"points":points});
    if *eq != 2 && raw.is_none_or(|v| v >= (1_u64 << 53)) {
        return Ok(blocked(result, "wide_numeric_input_requires_review"));
    }
    if ["", "-1", "<no units>"].contains(&unit.as_str()) {
        return Ok(blocked(result, "missing_engineering_unit"));
    }
    let inputs = if *eq == 2 {
        parts
    } else {
        vec![raw.ok_or_else(unavailable)? as f64]
    };
    match convert(*eq, &coefficients, &points, &inputs) {
        Ok(value) => {
            result["status"] = json!("decoded_source_candidate");
            result["decoded"] = json!({"value":value,"unit":unit});
        }
        Err(reason) => return Ok(blocked(result, reason)),
    }
    Ok(result)
}
pub(super) fn inspect(
    root: Option<&Path>,
    recipe: &str,
    protocol: u8,
    request: &[u8],
    reply: &[u8],
    converter: Option<u64>,
) -> Result<Value, ApiError> {
    selector(recipe)?;
    if !(1..=9).contains(&protocol)
        || request.len() > 5
        || reply.len() > 4096
        || reply.is_empty()
        || converter.is_some_and(|v| v > 9999999999)
    {
        return Err(ApiError::invalid());
    }
    let (db, review) = source(root.ok_or_else(unavailable)?, REVIEW)?;
    interpret(&db, &review, recipe, protocol, request, reply, converter)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn fixture() -> Connection {
        let db = Connection::open_in_memory().unwrap();
        db.execute_batch("CREATE TABLE systems(name TEXT,family TEXT);CREATE TABLE can_signal_parts(system TEXT,did INTEGER,signal INTEGER,symbol TEXT,unit TEXT,part INTEGER,offset INTEGER,mask INTEGER,converters TEXT);CREATE TABLE can_packets(system TEXT,did INTEGER,size INTEGER);CREATE TABLE converters(id INTEGER,equation INTEGER,out_unit INTEGER);CREATE TABLE units(id INTEGER,name TEXT);CREATE TABLE converter_coefficients(converter INTEGER,idx INTEGER,value REAL);CREATE TABLE converter_map(converter INTEGER,idx INTEGER,x REAL,y REAL);CREATE TABLE converter_states(converter INTEGER,low REAL,high REAL,text TEXT);
        INSERT INTO systems VALUES('CAN_TEST','VCAN'),('KWP_TEST','VKWP'),('OLD_TEST','HONDA');INSERT INTO units VALUES(1,'degC');INSERT INTO converters VALUES(7,0,1);INSERT INTO converter_coefficients VALUES(7,0,1),(7,1,-40);
        INSERT INTO can_signal_parts VALUES('CAN_TEST',4660,1,'TEMP','degC',0,0,255,'7'),('KWP_TEST',16,1,'TEMP','degC',0,0,255,'7'),('OLD_TEST',16,1,'TEMP','degC',0,0,255,'7');INSERT INTO can_packets VALUES('CAN_TEST',4660,1);").unwrap();
        db
    }
    fn call(
        db: &Connection,
        recipe: &str,
        protocol: u8,
        request: &[u8],
        reply: &[u8],
        converter: Option<u64>,
    ) -> Result<Value, ApiError> {
        interpret(
            db,
            &json!({"database":"generated.db","hashes":{"generated.db":"generated"}}),
            recipe,
            protocol,
            request,
            reply,
            converter,
        )
    }
    fn can(db: &Connection) -> Value {
        call(
            db,
            "CAN_TEST:4660:1",
            6,
            &[0x22, 0x12, 0x34],
            &[0x62, 0x12, 0x34, 123],
            None,
        )
        .unwrap()
    }
    #[test]
    fn generic_vcan_vkwp_and_honda_keep_exact_selectors_and_families() {
        let db = fixture();
        assert_eq!(can(&db)["decoded"]["value"], 83.0);
        assert_eq!(
            call(
                &db,
                "KWP_TEST:16:1",
                5,
                &[0x21, 0x10],
                &[0x61, 0x10, 123],
                None
            )
            .unwrap()["decoded"]["value"],
            83.0
        );
        assert_eq!(
            call(
                &db,
                "OLD_TEST:16:1",
                5,
                &[0x21, 0x10],
                &[0x61, 0x10, 123],
                None
            )
            .unwrap()["blocked_reasons"],
            json!(["source_family_or_protocol_not_implemented_DIAG_H_is_separate"])
        );
        for (request, reply) in [
            (vec![0x21, 0x10], vec![0x62, 0x12, 0x34, 123]),
            (vec![0x22, 0x12, 0x34], vec![0x62, 0x12, 0x35, 123]),
            (vec![0x22, 0x12, 0x34], vec![0x7f, 0x21, 0x78]),
        ] {
            assert!(call(&db, "CAN_TEST:4660:1", 6, &request, &reply, None).is_err());
        }
        for reply in [vec![0x62, 0x12, 0x34], vec![0x62, 0x12, 0x34, 123, 0]] {
            assert_eq!(
                call(&db, "CAN_TEST:4660:1", 6, &[0x22, 0x12, 0x34], &reply, None).unwrap()["blocked_reasons"],
                json!(["source_packet_length_mismatch"])
            );
        }
        assert_eq!(
            call(
                &db,
                "CAN_TEST:4660:1",
                6,
                &[0x22, 0x12, 0x34],
                &[0x7f, 0x22, 0x78],
                None
            )
            .unwrap()["status"],
            "response_pending"
        );
    }
    #[test]
    fn default_zero_missing_state_ambiguity_and_masks_are_held() {
        for (mutation, reason) in [
            (
                "DELETE FROM converter_coefficients WHERE idx=1",
                "unreviewed_equation_or_coefficient_input_count",
            ),
            (
                "INSERT INTO converter_states VALUES(7,0,255,'private OEM text')",
                "state_definition_held_no_engineering_number",
            ),
            ("DELETE FROM converters", "missing_source_converter"),
            (
                "UPDATE can_signal_parts SET converters=''",
                "no_converter_raw_only_not_engineering_value",
            ),
            (
                "UPDATE converters SET equation=3",
                "unreviewed_equation_or_coefficient_input_count",
            ),
            (
                "UPDATE can_signal_parts SET mask=5",
                "noncontiguous_source_mask_requires_review",
            ),
            (
                "UPDATE can_signal_parts SET offset=2",
                "short_or_invalid_source_offset",
            ),
            (
                "INSERT INTO converters VALUES(8,0,1);INSERT INTO converter_coefficients VALUES(8,0,2),(8,1,0);UPDATE can_signal_parts SET converters='7 8'",
                "explicit_converter_selection_required",
            ),
        ] {
            let db = fixture();
            db.execute_batch(mutation).unwrap();
            let out = can(&db);
            assert!(out["decoded"].is_null());
            assert_eq!(out["blocked_reasons"], json!([reason]));
            assert!(!out.to_string().contains("private OEM text"));
            if reason == "explicit_converter_selection_required" {
                assert_eq!(
                    call(
                        &db,
                        "CAN_TEST:4660:1",
                        6,
                        &[0x22, 0x12, 0x34],
                        &[0x62, 0x12, 0x34, 123],
                        Some(8)
                    )
                    .unwrap()["decoded"]["value"],
                    246.0
                );
            }
        }
    }
    #[test]
    fn rational_two_input_maps_duplicate_steps_domains_and_nonfinite_stay_explicit() {
        assert_eq!(convert(1, &[2.0, -5.0, 30.0], &[], &[10.0]), Ok(2.0));
        assert_eq!(
            convert(2, &[256.0, 1.0, -40.0], &[], &[1.0, 2.0]),
            Ok(218.0)
        );
        let points = [(0.0, 0.0), (10.0, 10.0), (10.0, 20.0), (20.0, 40.0)];
        for (x, y) in [
            (0.0, 0.0),
            (5.0, 5.0),
            (10.0, 20.0),
            (15.0, 30.0),
            (20.0, 40.0),
        ] {
            assert_eq!(convert(-1, &[], &points, &[x]), Ok(y));
        }
        for args in [
            (0, vec![], vec![], vec![0.0]),
            (1, vec![1.0, 0.0, 1.0], vec![], vec![0.0]),
            (-1, vec![], points.to_vec(), vec![-1.0]),
            (-1, vec![], points.to_vec(), vec![21.0]),
            (0, vec![f64::NAN, 0.0], vec![], vec![1.0]),
        ] {
            assert!(convert(args.0, &args.1, &args.2, &args.3).is_err());
        }
        let db = fixture();
        db.execute_batch("UPDATE can_packets SET size=2;UPDATE converters SET equation=2;DELETE FROM converter_coefficients;INSERT INTO converter_coefficients VALUES(7,0,256),(7,1,1),(7,2,-40);INSERT INTO can_signal_parts VALUES('CAN_TEST',4660,1,'TEMP','degC',1,1,255,'7')").unwrap();
        let out = call(
            &db,
            "CAN_TEST:4660:1",
            6,
            &[0x22, 0x12, 0x34],
            &[0x62, 0x12, 0x34, 1, 2],
            None,
        )
        .unwrap();
        assert_eq!(out["raw"], 258);
        assert_eq!(out["decoded"]["value"], 218.0);
    }
    #[test]
    fn selector_limits_keep_maximum_canonical_source_identity() {
        let system = "A".repeat(64);
        let maximum = format!("{system}:65535:1000000");
        assert_eq!(maximum.len(), MAX_RECIPE_BYTES);
        assert_eq!(
            selector(&maximum).unwrap(),
            (system.as_str(), 65535, 1000000)
        );
        for invalid in [
            format!("{maximum}:"),
            "A:1:1:extra".into(),
            "A:01:1".into(),
            "A:1:1000001".into(),
            "A:65536:1".into(),
            "é:1:1".into(),
        ] {
            assert!(selector(&invalid).is_err());
        }
    }
    #[test]
    #[cfg(target_os = "linux")]
    fn oversized_selector_stays_within_memory_limit() {
        const CHILD: &str = "GARAGEAID_HONDA_SELECTOR_MEMORY_CHILD";
        if std::env::var(CHILD).as_deref() == Ok("1") {
            let attack = ":".repeat(64 * 1024 * 1024);
            assert!(selector(&attack).is_err());
            return;
        }
        use std::os::unix::process::CommandExt;
        struct ChildGuard(std::process::Child);
        impl Drop for ChildGuard {
            fn drop(&mut self) {
                let _ = self.0.kill();
                let _ = self.0.wait();
            }
        }
        let mut command = std::process::Command::new(std::env::current_exe().unwrap());
        command
            .args([
                "--exact",
                "honda_suite_read::tests::oversized_selector_stays_within_memory_limit",
                "--nocapture",
            ])
            .env(CHILD, "1");
        // Apply the process-local address-space quota before the child executable starts.
        unsafe {
            command.pre_exec(|| {
                let no_core = libc::rlimit {
                    rlim_cur: 0,
                    rlim_max: 0,
                };
                if libc::setrlimit(libc::RLIMIT_CORE, &no_core) != 0 {
                    return Err(std::io::Error::last_os_error());
                }
                let limit = libc::rlimit {
                    rlim_cur: 256 * 1024 * 1024,
                    rlim_max: 256 * 1024 * 1024,
                };
                if libc::setrlimit(libc::RLIMIT_AS, &limit) != 0 {
                    return Err(std::io::Error::last_os_error());
                }
                Ok(())
            });
        }
        let mut child = ChildGuard(command.spawn().unwrap());
        let deadline = std::time::Instant::now() + Duration::from_secs(10);
        loop {
            if let Some(status) = child.0.try_wait().unwrap() {
                assert!(
                    status.success(),
                    "memory-limited selector child failed: {status}"
                );
                break;
            }
            assert!(
                std::time::Instant::now() < deadline,
                "selector child exceeded ten seconds"
            );
            std::thread::sleep(Duration::from_millis(10));
        }
    }
    #[test]
    fn source_loader_rechecks_hashes_metadata_and_symlink_ancestors() {
        let root = tempfile::tempdir().unwrap();
        let folder = root.path().join("facts");
        std::fs::create_dir(&folder).unwrap();
        let path = folder.join("generated.db");
        let db = Connection::open(&path).unwrap();
        db.execute("CREATE TABLE example(id INTEGER)", []).unwrap();
        drop(db);
        std::fs::write(folder.join("LICENSE"), "Generated source facts").unwrap();
        let mut hashes = json!({});
        for name in ["generated.db", "LICENSE"] {
            hashes[name] = json!(format!(
                "{:x}",
                Sha256::digest(std::fs::read(folder.join(name)).unwrap())
            ));
        }
        let review = json!({"folder":"facts","database":"generated.db","repository":"generated/test","commit":"generated","hashes":hashes});
        std::fs::write(
            folder.join("metadata.json"),
            serde_json::to_vec(&review).unwrap(),
        )
        .unwrap();
        let bytes = serde_json::to_vec(&review).unwrap();
        assert!(source(root.path(), &bytes).is_ok());
        std::fs::write(folder.join("LICENSE"), "changed").unwrap();
        assert!(source(root.path(), &bytes).is_err());
        std::fs::write(folder.join("LICENSE"), "Generated source facts").unwrap();
        let target = root.path().join("target");
        std::fs::rename(folder.join("LICENSE"), &target).unwrap();
        std::os::unix::fs::symlink(target, folder.join("LICENSE")).unwrap();
        assert!(source(root.path(), &bytes).is_err());
    }
    #[test]
    fn pinned_main_image_excludes_unpinned_committed_wal_pages() {
        let root = tempfile::tempdir().unwrap();
        let folder = root.path().join("facts with space?#");
        std::fs::create_dir(&folder).unwrap();
        let path = folder.join("facts.db");
        let writer = Connection::open(&path).unwrap();
        writer.execute_batch("CREATE TABLE coefficients(value REAL); INSERT INTO coefficients VALUES(1); PRAGMA journal_mode=WAL; PRAGMA wal_checkpoint(TRUNCATE)").unwrap();
        let digest = format!("{:x}", Sha256::digest(std::fs::read(&path).unwrap()));
        let review = json!({"folder":"facts with space?#","database":"facts.db","repository":"generated/test","commit":"generated","hashes":{"facts.db":digest}});
        std::fs::write(
            folder.join("metadata.json"),
            serde_json::to_vec(&review).unwrap(),
        )
        .unwrap();
        writer
            .execute("UPDATE coefficients SET value=9", [])
            .unwrap();
        assert_eq!(
            format!("{:x}", Sha256::digest(std::fs::read(&path).unwrap())),
            digest
        );
        let ordinary =
            Connection::open_with_flags(&path, OpenFlags::SQLITE_OPEN_READ_ONLY).unwrap();
        assert_eq!(
            ordinary
                .query_row("SELECT value FROM coefficients", [], |r| r.get::<_, f64>(0))
                .unwrap(),
            9.0
        );
        let (checked, _) = source(root.path(), &serde_json::to_vec(&review).unwrap()).unwrap();
        assert_eq!(
            checked
                .query_row("SELECT value FROM coefficients", [], |r| r.get::<_, f64>(0))
                .unwrap(),
            1.0
        );
    }
    #[test]
    #[ignore = "requires pinned local Honda source and independently generated full-selector Python oracle"]
    fn native_retained_honda_suite_matches_python_oracle() {
        use std::io::BufRead;
        let root = std::env::var("GARAGEAID_HONDA_SOURCE_ROOT").unwrap();
        let oracle = std::env::var("GARAGEAID_HONDA_ORACLE").unwrap();
        let (db, review) = source(Path::new(&root), REVIEW).unwrap();
        let file = std::fs::File::open(oracle).unwrap();
        let mut count = 0;
        for line in std::io::BufReader::new(file).lines() {
            let row: Value = serde_json::from_str(&line.unwrap()).unwrap();
            let request = super::super::honda_read::test_bytes(row["request"].as_str().unwrap());
            let reply = super::super::honda_read::test_bytes(row["reply"].as_str().unwrap());
            let out = interpret(
                &db,
                &review,
                row["recipe"].as_str().unwrap(),
                row["protocol"].as_u64().unwrap() as u8,
                &request,
                &reply,
                row["converter"].as_u64(),
            )
            .unwrap();
            let expected = &row["expected"];
            assert_eq!(out["status"], expected["status"], "{row}");
            assert_eq!(out["blocked_reasons"], expected["blocked_reasons"], "{row}");
            if let Some(value) = expected["decoded"]["value"].as_f64() {
                let native = out["decoded"]["value"].as_f64().unwrap();
                assert!(
                    (native - value).abs() <= 1e-10 * value.abs().max(1.0),
                    "{row}: {out}"
                );
                assert_eq!(out["decoded"]["unit"], expected["decoded"]["unit"]);
            } else {
                assert!(out["decoded"].is_null(), "{row}: {out}");
            }
            if let Some(raw) = expected["raw"].as_u64() {
                assert_eq!(out["raw"], raw, "{row}");
            }
            count += 1;
        }
        assert!(count >= 55000, "incomplete selector oracle: {count}");
        eprintln!("Honda native/Python source cases: {count}");
    }
}
