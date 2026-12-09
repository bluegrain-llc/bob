//! Source-checked local Toyota P5 lookup and supplied application-byte arithmetic.
//! No subprocess, adapter, network, source-code execution or catalog mutation.
use super::*;
use rusqlite::{
    Connection, OpenFlags, OptionalExtension, params_from_iter, types::Value as SqlValue,
};
use serde_json::{Value, json};
use std::io::Read;
use std::os::unix::ffi::OsStrExt;
use std::path::{Component, Path};

const BASE: &[u8] = include_bytes!("../../diagnostics/toyota-catalog-reviews.json");
const REVIEW: &[u8] = include_bytes!("../../diagnostics/toyota-did-reviews.json");
const SMALL: u64 = 2 * 1024 * 1024;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    operation: String,
    region: String,
    category_id: u16,
    did: Option<u16>,
    definition_id: Option<u32>,
    protocol: Option<u8>,
    application_response: Option<String>,
    query: Option<String>,
    limit: Option<u8>,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "toyota_source_unavailable",
        "Local Toyota sources are unavailable or failed verification. No vehicle connection was made",
    )
}

fn digest(bytes: &[u8]) -> String {
    format!("{:x}", Sha256::digest(bytes))
}

fn text<'a>(value: &'a Value, key: &str) -> Result<&'a str, ApiError> {
    value[key].as_str().ok_or_else(unavailable)
}

pub(super) fn safe_relative(name: &str) -> Result<&Path, ApiError> {
    let path = Path::new(name);
    if name.is_empty() || !path.components().all(|c| matches!(c, Component::Normal(_))) {
        return Err(unavailable());
    }
    Ok(path)
}

fn regular(path: &Path, limit: u64) -> Result<std::fs::File, ApiError> {
    for ancestor in path.ancestors() {
        if ancestor.as_os_str().is_empty() {
            continue;
        }
        if std::fs::symlink_metadata(ancestor)
            .map_err(|_| unavailable())?
            .is_symlink()
        {
            return Err(unavailable());
        }
    }
    let file = std::fs::File::open(path).map_err(|_| unavailable())?;
    let meta = file.metadata().map_err(|_| unavailable())?;
    if !meta.is_file() || meta.len() > limit {
        return Err(unavailable());
    }
    Ok(file)
}

pub(super) fn pinned(path: &Path, expected: &str, limit: u64) -> Result<Vec<u8>, ApiError> {
    let mut file = regular(path, limit)?;
    let mut hash = Sha256::new();
    let mut buf = vec![0; 1024 * 1024];
    let mut bytes = Vec::new();
    let mut total = 0;
    loop {
        let count = file.read(&mut buf).map_err(|_| unavailable())?;
        if count == 0 {
            break;
        }
        total += count as u64;
        if total > limit {
            return Err(unavailable());
        }
        hash.update(&buf[..count]);
        if limit <= SMALL {
            bytes.extend_from_slice(&buf[..count]);
        }
    }
    if format!("{:x}", hash.finalize()) != expected {
        return Err(unavailable());
    }
    Ok(bytes)
}

struct Catalog {
    db: Connection,
    memberships: Value,
    provenance: Value,
    limits: Value,
}

impl Catalog {
    // Review arguments are compiled constants in production; tests use generated evidence.
    fn open(root: &Path, base_bytes: &[u8], review_bytes: &[u8]) -> Result<Self, ApiError> {
        let base: Value = serde_json::from_slice(base_bytes).map_err(|_| unavailable())?;
        let review: Value = serde_json::from_slice(review_bytes).map_err(|_| unavailable())?;
        if review["base_review_sha256"] != digest(base_bytes)
            || review["decoder"] != "p5-linear-msb0-v1"
            || review["allowed_protocols"] != json!([6, 7, 8, 9])
            || review["integer_division"] != "truncate_toward_zero_before_offset_and_decimal_point"
            || ["repository", "commit", "folder"]
                .iter()
                .any(|k| base[k] != review[k])
        {
            return Err(unavailable());
        }
        let folder = root.join(safe_relative(text(&base, "folder")?)?);
        let database = text(&base, "database")?;
        text(&base["hashes"], database)?;
        for (name, hash) in base["hashes"].as_object().ok_or_else(unavailable)? {
            pinned(
                &folder.join(safe_relative(name)?),
                hash.as_str().ok_or_else(unavailable)?,
                if name == database {
                    400 * 1024 * 1024
                } else {
                    SMALL
                },
            )?;
        }
        let mut metadata = Vec::new();
        regular(&folder.join("metadata.json"), SMALL)?
            .take(SMALL + 1)
            .read_to_end(&mut metadata)
            .map_err(|_| unavailable())?;
        if metadata.len() > SMALL as usize {
            return Err(unavailable());
        }
        let metadata: Value = serde_json::from_slice(&metadata).map_err(|_| unavailable())?;
        if ["repository", "commit", "hashes"]
            .iter()
            .any(|k| metadata[k] != base[k])
        {
            return Err(unavailable());
        }
        let mut memberships = Value::Null;
        for (manifest, additional) in [(&base, false), (&review, true)] {
            if additional {
                for (name, hash) in manifest["additional_hashes"]
                    .as_object()
                    .ok_or_else(unavailable)?
                {
                    pinned(
                        &folder.join(safe_relative(name)?),
                        hash.as_str().ok_or_else(unavailable)?,
                        SMALL,
                    )?;
                }
            }
            let bytes = pinned(
                &folder.join(safe_relative(text(manifest, "membership_file")?)?),
                text(manifest, "membership_sha256")?,
                SMALL,
            )?;
            let document: Value = serde_json::from_slice(&bytes).map_err(|_| unavailable())?;
            let categories = document["categories"].as_object().ok_or_else(unavailable)?;
            if document["schema_version"] != 1
                || document["source_db_sha256"] != base["hashes"][database]
                || Some(categories.len() as u64) != manifest["membership_categories"].as_u64()
            {
                return Err(unavailable());
            }
            if additional {
                memberships = document["categories"].clone();
            }
        }
        // The review pins the main image only. Ignore mutable WAL sidecars.
        let absolute = std::fs::canonicalize(folder.join(safe_relative(database)?))
            .map_err(|_| unavailable())?;
        let encoded: String = absolute
            .as_os_str()
            .as_bytes()
            .iter()
            .map(|byte| {
                if byte.is_ascii_alphanumeric() || b"/._-".contains(byte) {
                    char::from(*byte).to_string()
                } else {
                    format!("%{byte:02X}")
                }
            })
            .collect();
        let db = Connection::open_with_flags(
            format!("file:{encoded}?immutable=1"),
            OpenFlags::SQLITE_OPEN_READ_ONLY
                | OpenFlags::SQLITE_OPEN_NO_MUTEX
                | OpenFlags::SQLITE_OPEN_URI,
        )
        .map_err(|_| unavailable())?;
        db.execute_batch("PRAGMA trusted_schema=OFF; PRAGMA query_only=ON;")
            .map_err(|_| unavailable())?;
        for (key, expected) in [
            ("schema", &base["database_schema"]),
            ("release", &base["source_release"]),
        ] {
            let actual: String = db
                .query_row("SELECT value FROM meta WHERE key=?", [key], |r| r.get(0))
                .map_err(|_| unavailable())?;
            if Some(actual.as_str()) != expected.as_str() {
                return Err(unavailable());
            }
        }
        let provenance = json!({"id":base["source_id"],"repository":base["repository"],"commit":base["commit"],
            "url":format!("https://github.com/{}/tree/{}", text(&base,"repository")?, text(&base,"commit")?),
            "database_sha256":base["hashes"][database],"membership_sha256":base["membership_sha256"],
            "review_sha256":digest(base_bytes),"reuse":base["reuse"],"did_review_sha256":digest(review_bytes),
            "did_membership_sha256":review["membership_sha256"],"did_limits":review["limits"],"did_reuse":review["reuse"]});
        Ok(Self {
            db,
            memberships,
            provenance,
            limits: review["limits"].clone(),
        })
    }

    fn rows(&self, q: &Query, limit: u8) -> Result<Vec<Value>, ApiError> {
        let category = self
            .db
            .query_row(
                "SELECT key,database_name,generation FROM ecus WHERE region=? AND category_id=?",
                rusqlite::params![q.region, q.category_id],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, i64>(2)?,
                    ))
                },
            )
            .optional()
            .map_err(|_| unavailable())?
            .ok_or_else(ApiError::invalid)?;
        let Some(set) = self
            .memberships
            .get(format!("{}:{}", q.region, q.category_id))
        else {
            return Ok(vec![]);
        };
        let set = set.as_i64().filter(|n| *n > 0).ok_or_else(unavailable)?;
        let mut clauses = vec!["g.set_id=?".to_owned()];
        let mut args = vec![SqlValue::Integer(set)];
        if let Some(did) = q.did {
            clauses.push("g.key=?".into());
            args.push(format!("0x{did:04X}").into());
        }
        if let Some(id) = q.definition_id {
            clauses.push("d.id=?".into());
            args.push(i64::from(id).into());
        }
        for word in q.query.as_deref().unwrap_or("").split_whitespace() {
            clauses.push("n.value LIKE ? ESCAPE '\\'".into());
            args.push(
                format!(
                    "%{}%",
                    word.replace('\\', "\\\\")
                        .replace('%', "\\%")
                        .replace('_', "\\_")
                )
                .into(),
            );
        }
        args.push(i64::from(limit).into());
        let sql = format!("SELECT d.id,g.key,d.generation,decoder.value,l.monitor_key,n.value,l.bit_start,l.bit_end,
            d.alternate_did,d.mul,d.div,d.offset,d.decimal_point_count,d.signed,u.value,p.entry_count
            FROM did_membership_groups g JOIN did_membership_rows m ON m.set_id=g.set_id AND m.group_position=g.position
            JOIN signal_definitions d ON d.id=m.definition_id JOIN text_values decoder ON decoder.id=d.decoder_id
            LEFT JOIN signal_monitors sm ON sm.id=d.monitor_id LEFT JOIN signal_labels l ON l.id=COALESCE(d.label_id,sm.label_id)
            LEFT JOIN text_values n ON n.id=l.name_id LEFT JOIN text_values u ON u.id=d.unit_id
            LEFT JOIN signal_pattern_sets p ON p.id=d.pattern_id WHERE {} ORDER BY g.key,m.position LIMIT ?", clauses.join(" AND "));
        let names = [
            "definition_id",
            "source_DID_key",
            "signal_generation",
            "decoder",
            "monitor_key",
            "name",
            "bit_start",
            "bit_end",
            "alternate_did",
            "mul",
            "div",
            "offset",
            "decimal_point_count",
            "signed",
            "source_unit",
            "pattern_count",
        ];
        let mut stmt = self.db.prepare(&sql).map_err(|_| unavailable())?;
        let mut rows = stmt
            .query(params_from_iter(args.iter()))
            .map_err(|_| unavailable())?;
        let mut out = vec![];
        while let Some(row) = rows.next().map_err(|_| unavailable())? {
            let mut fact = serde_json::Map::new();
            for (i, name) in names.iter().enumerate() {
                let value = match row.get::<_, SqlValue>(i).map_err(|_| unavailable())? {
                    SqlValue::Null => Value::Null,
                    SqlValue::Integer(n) => json!(n),
                    SqlValue::Real(n) => json!(n),
                    SqlValue::Text(s) => json!(s),
                    _ => return Err(unavailable()),
                };
                fact.insert((*name).into(), value);
            }
            let mut fact = Value::Object(fact);
            let key = fact["source_DID_key"].as_str().ok_or_else(unavailable)?;
            if key.len() != 6
                || !key.starts_with("0x")
                || !key[2..]
                    .bytes()
                    .all(|b| b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
            {
                return Err(unavailable());
            }
            let did = u16::from_str_radix(&key[2..], 16).map_err(|_| unavailable())?;
            for name in ["name", "source_unit"] {
                if !fact[name].is_null()
                    && fact[name].as_str().is_none_or(|s| s.chars().count() > 256)
                {
                    return Err(unavailable());
                }
            }
            for (key,value) in json!({"region":q.region,"category_id":q.category_id,"category_key":category.0,
                "category_database":category.1,"source_generation":category.2,"did":did,
                "source_application_request":format!("22{did:04X}"),"positive_prefix":format!("62{did:04X}"),
                "alternate_DID_is_request":false,"route_binding":null,"session_binding":null,
                "metric_configuration_binding":"not_established","model_year_binding":null,"auto_execute":false,
                "value":null,"healthy_assessment":null,"vehicle_verified":false,
                "status":"source_arithmetic_descriptor_not_installed_sensor","source":self.provenance}).as_object().unwrap() {
                fact[key] = value.clone();
            }
            out.push(fact);
        }
        Ok(out)
    }

    fn inspect(&self, q: &Query, payload: &[u8]) -> Result<Value, ApiError> {
        let rows = self.rows(q, 2)?;
        let did = q.did.ok_or_else(ApiError::invalid)?;
        let mut result = json!({"region":q.region,"category_id":q.category_id,"did":did,"definition_id":q.definition_id,
            "application_response":q.application_response.as_deref().unwrap_or("").to_ascii_uppercase(),"decoded":null,
            "metric_configuration_binding":"not_established","healthy_assessment":null,"native_equivalence_established":false,
            "vehicle_verified":false,"live_vehicle_connection":false,"source":self.provenance,"limits":self.limits});
        let (status, value) = if rows.len() != 1 {
            (
                if rows.is_empty() {
                    "selector_not_found"
                } else {
                    "ambiguous_source_membership"
                },
                Value::Null,
            )
        } else {
            result["definition"] = rows[0].clone();
            if !matches!(q.protocol, Some(6..=9)) {
                ("unsupported_protocol", Value::Null)
            } else if payload[0] == 0x7F {
                if payload.len() != 3 || payload[1] != 0x22 {
                    ("malformed_or_unrelated_negative_response", Value::Null)
                } else {
                    result["negative_response_code"] = json!(format!("{:02X}", payload[2]));
                    (
                        if payload[2] == 0x78 {
                            "response_pending"
                        } else {
                            "negative_response"
                        },
                        Value::Null,
                    )
                }
            } else if !payload.starts_with(&[0x62, (did >> 8) as u8, did as u8]) {
                ("response_echo_mismatch", Value::Null)
            } else {
                calculate(&rows[0], &payload[3..])
            }
        };
        result["status"] = json!(status);
        result["decoded"] = value;
        Ok(result)
    }
}

fn calculate(row: &Value, payload: &[u8]) -> (&'static str, Value) {
    let hold = |reason| (reason, Value::Null);
    if row["signal_generation"] != 5 || row["decoder"] != "p5-linear-msb0-v1" {
        return hold("unreviewed_decoder");
    }
    let names = [
        "bit_start",
        "bit_end",
        "mul",
        "div",
        "offset",
        "decimal_point_count",
        "signed",
        "pattern_count",
    ];
    let values: Option<Vec<i64>> = names.iter().map(|k| row[k].as_i64()).collect();
    let Some(n) = values else {
        return hold("missing_or_invalid_physical_metadata");
    };
    let [start, end, mul, div, offset, decimals, signed, patterns] = n.as_slice() else {
        unreachable!();
    };
    if *start < 0 || end < start || end - start >= 64 || *end > 32759 {
        return hold("unreviewed_field_width");
    }
    if *patterns != 0 {
        return hold("state_mapping_held_no_engineering_value");
    }
    let Some(unit) = row["source_unit"].as_str().filter(|s| !s.trim().is_empty()) else {
        return hold("missing_engineering_unit");
    };
    if *div <= 0
        || ![0, 1].contains(signed)
        || !(0..=8).contains(decimals)
        || [mul, div, offset].iter().any(|n| **n == i64::MIN)
    {
        return hold("unreviewed_physical_metadata");
    }
    if *end as usize >= payload.len() * 8 {
        return hold("short_signal_data");
    }
    let mut raw = 0_u64;
    for bit in *start as usize..=*end as usize {
        raw = (raw << 1) | u64::from((payload[bit / 8] >> (7 - bit % 8)) & 1);
    }
    let width = end - start + 1;
    let integer = if *signed == 1 && raw & (1_u64 << (width - 1)) != 0 {
        i128::from(raw) - (1_i128 << width)
    } else {
        i128::from(raw)
    };
    // Bounds above make this exact within i128, including unsigned 64-bit fields.
    let scaled = integer * i128::from(*mul) / i128::from(*div) + i128::from(*offset);
    let mut number = format!("{:0>width$}", scaled.abs(), width = *decimals as usize + 1);
    if *decimals > 0 {
        number.insert(number.len() - *decimals as usize, '.');
    }
    if scaled < 0 {
        number.insert(0, '-');
    }
    let numeric = number.parse::<f64>().ok().filter(|n| n.is_finite());
    let Some(numeric) = numeric else {
        return hold("unreviewed_physical_metadata");
    };
    // Raw/scaled integers can exceed JSON's i64/u64 range; emit exact JSON numbers.
    let (Some(signed_json), Some(scaled_json)) = (
        serde_json::Number::from_i128(integer),
        serde_json::Number::from_i128(scaled),
    ) else {
        return hold("unreviewed_physical_metadata");
    };
    (
        "decoded_source_candidate",
        json!({"raw_unsigned":raw,"raw_signed":signed_json,"converted_integer":scaled_json,
        "value_decimal":number,"value":numeric,"unit":if ["℃","°C"].contains(&unit) {"degC"} else {unit},
        "division":"truncate_toward_zero_before_offset_and_decimal_point"}),
    )
}

fn validated(args: &Value) -> Result<(Query, Vec<u8>), ApiError> {
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if !["NA", "EU", "JP"].contains(&q.region.as_str())
        || q.category_id == 0
        || q.query
            .as_deref()
            .is_some_and(|s| s.chars().count() > 128 || s.split_whitespace().count() > 8)
        || q.limit.is_some_and(|n| !(1..=20).contains(&n))
        || q.definition_id
            .is_some_and(|id| !(1..=10000000).contains(&id))
    {
        return Err(ApiError::invalid());
    }
    let mut bytes = vec![];
    match q.operation.as_str() {
        "search"
            if q.definition_id.is_none()
                && q.protocol.is_none()
                && q.application_response.is_none() => {}
        "decode"
            if q.did.is_some()
                && q.definition_id.is_some()
                && q.protocol.is_some()
                && q.query.is_none()
                && q.limit.is_none() =>
        {
            let value = q
                .application_response
                .as_deref()
                .ok_or_else(ApiError::invalid)?;
            if value.is_empty()
                || value.len() > 8196
                || value.len() % 2 != 0
                || !value.bytes().all(|b| b.is_ascii_hexdigit())
            {
                return Err(ApiError::invalid());
            }
            for i in (0..value.len()).step_by(2) {
                bytes.push(
                    u8::from_str_radix(&value[i..i + 2], 16).map_err(|_| ApiError::invalid())?,
                );
            }
        }
        _ => return Err(ApiError::invalid()),
    }
    Ok((q, bytes))
}

pub(super) fn checked_vehicle_catalog(
    root: &Path,
    extra_bytes: &[u8],
) -> Result<(Connection, Value), ApiError> {
    checked_vehicle_catalog_reviews(root, BASE, REVIEW, extra_bytes)
}

pub(super) fn checked_legacy_catalog(
    root: &Path,
    extra: &[u8],
) -> Result<(Connection, Value, Value), ApiError> {
    checked_legacy_catalog_reviews(root, BASE, REVIEW, extra)
}

pub(super) fn checked_legacy_catalog_reviews(
    root: &Path,
    base_bytes: &[u8],
    did_bytes: &[u8],
    extra_bytes: &[u8],
) -> Result<(Connection, Value, Value), ApiError> {
    let base: Value = serde_json::from_slice(base_bytes).map_err(|_| unavailable())?;
    let extra: Value = serde_json::from_slice(extra_bytes).map_err(|_| unavailable())?;
    if extra["kind"] != "legacy-p3-p4-supplied-read-v2"
        || extra["base_review_sha256"] != digest(base_bytes)
    {
        return Err(unavailable());
    }
    let source = Catalog::open(root, base_bytes, did_bytes)?;
    let legacy = pinned(
        &root
            .join(safe_relative(text(&base, "folder")?)?)
            .join(safe_relative(text(&base, "membership_file")?)?),
        text(&base, "membership_sha256")?,
        SMALL,
    )?;
    let membership: Value = serde_json::from_slice(&legacy).map_err(|_| unavailable())?;
    if membership["schema_version"] != 1
        || membership["source_db_sha256"] != base["hashes"][text(&base, "database")?]
        || membership["categories"].as_object().map(|m| m.len() as u64)
            != base["membership_categories"].as_u64()
    {
        return Err(unavailable());
    }
    let folder = root.join(safe_relative(text(&extra, "folder")?)?);
    for (name, hash) in extra["hashes"].as_object().ok_or_else(unavailable)? {
        pinned(
            &folder.join(safe_relative(name)?),
            hash.as_str().ok_or_else(unavailable)?,
            SMALL,
        )?;
    }
    // This lane uses base catalog provenance; its P5 preparation dependency is not a P5 decoder binding.
    let mut provenance = source.provenance;
    for key in [
        "did_review_sha256",
        "did_membership_sha256",
        "did_limits",
        "did_reuse",
    ] {
        provenance
            .as_object_mut()
            .ok_or_else(unavailable)?
            .remove(key);
    }
    provenance["legacy_read_review_sha256"] = json!(digest(extra_bytes));
    let frame_bytes = pinned(
        &root
            .join(safe_relative(text(&base, "folder")?)?)
            .join(safe_relative(text(&extra, "frame_membership_file")?)?),
        text(&extra, "frame_membership_sha256")?,
        SMALL,
    )?;
    let frames: Value = serde_json::from_slice(&frame_bytes).map_err(|_| unavailable())?;
    if frames["schema_version"] != 1
        || frames["source_db_sha256"] != base["hashes"][text(&base, "database")?]
    {
        return Err(unavailable());
    }
    let mut members = membership["categories"].clone();
    members["_frames"] = frames;
    provenance["frame_membership_sha256"] = extra["frame_membership_sha256"].clone();
    let mut decoder = json!({});
    for key in [
        "decoder_source_id",
        "repository",
        "commit",
        "hashes",
        "reuse",
    ] {
        decoder[key] = extra[key].clone();
    }
    provenance["decoder_source"] = decoder;
    Ok((source.db, members, provenance))
}

pub(super) fn checked_vehicle_catalog_reviews(
    root: &Path,
    base_bytes: &[u8],
    did_bytes: &[u8],
    extra_bytes: &[u8],
) -> Result<(Connection, Value), ApiError> {
    let base: Value = serde_json::from_slice(base_bytes).map_err(|_| unavailable())?;
    let extra: Value = serde_json::from_slice(extra_bytes).map_err(|_| unavailable())?;
    if extra["kind"] != "vehicle-install-route-v1"
        || extra["base_review_sha256"] != digest(base_bytes)
        || extra["did_review_sha256"] != digest(did_bytes)
        || ["source_id", "repository", "commit", "folder"]
            .iter()
            .any(|k| extra[k] != base[k])
    {
        return Err(unavailable());
    }
    let source = Catalog::open(root, base_bytes, did_bytes)?;
    let folder = root.join(safe_relative(text(&base, "folder")?)?);
    for (name, hash) in extra["additional_hashes"]
        .as_object()
        .ok_or_else(unavailable)?
    {
        pinned(
            &folder.join(safe_relative(name)?),
            hash.as_str().ok_or_else(unavailable)?,
            SMALL,
        )?;
    }
    let mut provenance = source.provenance;
    provenance["vehicle_review_sha256"] = json!(digest(extra_bytes));
    provenance["vehicle_evidence_sha256"] = extra["additional_hashes"].clone();
    Ok((source.db, provenance))
}

pub(super) fn query(root: Option<&Path>, args: &Value) -> Result<Value, ApiError> {
    let (q, payload) = validated(args)?;
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    let source = Catalog::open(root, BASE, REVIEW)?;
    let results = if q.operation == "search" {
        source.rows(&q, q.limit.unwrap_or(10))?
    } else {
        vec![source.inspect(&q, &payload)?]
    };
    let result = json!({"available":true,"operation":q.operation,"results":results,
        "source_integrity":"checked_against_compiled_review","live_vehicle_connection":false});
    if result.to_string().len() > 512 * 1024 {
        return Err(unavailable());
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        let script = r#"
import json,sys,shutil
from pathlib import Path
from diagnostics import toyota_did
from diagnostics.test_toyota_did import fixture
destination=Path(sys.argv[1])
with fixture() as (root,folder,review,path,_):
    cases=[]
    def args(operation,**changes):
        return dict(operation=operation,region='NA',category_id=372,did=None,definition_id=None,
                    protocol=None,application_response=None,query=None,limit=None)|changes
    for change in [{},{'region':'EU'},{'category_id':395},{'query':'%_'},{'query':"' OR 1=1 --"},
                   {'did':0x1234,'limit':2},{'category_id':1}]:
        a=args('search',**change)
        result=toyota_did.search(root,a['region'],a['category_id'],a['did'],a['query'] or '',a['limit'] or 10)
        cases.append(dict(args=a,expected=result))
    for change in [{},{'definition_id':102,'application_response':'621234FFFF'},
                   {'definition_id':103,'application_response':'621234ABCD'},
                   {'definition_id':104},{'definition_id':105},{'definition_id':106},
                   {'protocol':3},{'application_response':'7F2278'},{'application_response':'7F2231'},
                   {'application_response':'7F2131'},{'application_response':'7F22'},
                   {'application_response':'62123478'},{'application_response':'6232347800'},
                   {'region':'EU'},{'category_id':395}]:
        a=args('decode',did=0x1234,definition_id=101,protocol=6,application_response='6212347800')|change
        result=toyota_did.inspect(root,**{k:a[k] for k in ['region','category_id','did','definition_id','protocol','application_response']})
        cases.append(dict(args=a,expected=[result]))
    shutil.copytree(root,destination,dirs_exist_ok=True)
    (destination/'cases.json').write_text(json.dumps(cases,ensure_ascii=False))
"#;
        let output = std::process::Command::new("python3")
            .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
            .args(["-c", script, dir.path().to_str().unwrap()])
            .output()
            .unwrap();
        assert!(
            output.status.success(),
            "{}",
            String::from_utf8_lossy(&output.stderr)
        );
        dir
    }

    fn open(root: &Path) -> Result<Catalog, ApiError> {
        Catalog::open(
            root,
            &std::fs::read(root.join("review.json")).unwrap(),
            &std::fs::read(root.join("did-review.json")).unwrap(),
        )
    }

    fn descriptor() -> Value {
        json!({"signal_generation":5,"decoder":"p5-linear-msb0-v1","bit_start":0,"bit_end":15,
            "mul":5,"div":128,"offset":-400,"decimal_point_count":1,"signed":0,"source_unit":"℃","pattern_count":0})
    }

    #[test]
    fn toyota_native_source_queries_and_decoding_match_python_for_generated_evidence() {
        let dir = fixture();
        let source = open(dir.path()).unwrap();
        let before = digest(&std::fs::read(dir.path().join("source/catalog.sqlite")).unwrap());
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("cases.json")).unwrap()).unwrap();
        assert_eq!(cases.len(), 22);
        for case in cases {
            let (q, payload) = validated(&case["args"]).unwrap();
            let actual = if q.operation == "search" {
                source.rows(&q, q.limit.unwrap_or(10)).unwrap()
            } else {
                vec![source.inspect(&q, &payload).unwrap()]
            };
            assert_eq!(json!(actual), case["expected"], "{}", case["args"]);
        }
        assert_eq!(
            before,
            digest(&std::fs::read(dir.path().join("source/catalog.sqlite")).unwrap())
        );
        assert!(
            source
                .db
                .execute("DELETE FROM signal_definitions", [])
                .is_err()
        );
        let (q, _) =
            validated(&json!({"operation":"search","region":"NA","category_id":65535})).unwrap();
        assert!(source.rows(&q, 10).is_err());
    }

    #[test]
    fn toyota_native_evidence_changes_and_symlinks_are_rejected() {
        let dir = fixture();
        for name in [
            "catalog.sqlite",
            "readme.txt",
            "memberships.json",
            "did-memberships.json",
            "wire.txt",
            "metadata.json",
        ] {
            let path = dir.path().join("source").join(name);
            let bytes = std::fs::read(&path).unwrap();
            std::fs::write(&path, [bytes.as_slice(), b"changed"].concat()).unwrap();
            assert!(open(dir.path()).is_err(), "{name}");
            std::fs::write(&path, bytes).unwrap();
        }
        let path = dir.path().join("source/wire.txt");
        std::fs::rename(&path, dir.path().join("wire-original")).unwrap();
        std::os::unix::fs::symlink(dir.path().join("wire-original"), &path).unwrap();
        assert!(open(dir.path()).is_err());
        assert!(safe_relative("../source").is_err());
        assert!(safe_relative("/source").is_err());
    }

    #[test]
    fn toyota_native_review_policy_and_schema_are_not_inferred() {
        let dir = fixture();
        let base = std::fs::read(dir.path().join("review.json")).unwrap();
        let review: Value =
            serde_json::from_slice(&std::fs::read(dir.path().join("did-review.json")).unwrap())
                .unwrap();
        for (key, value) in [
            ("decoder", json!("p6-native")),
            ("allowed_protocols", json!([3])),
            ("base_review_sha256", json!("changed")),
            ("commit", json!("changed")),
            ("membership_categories", json!(4)),
        ] {
            let mut changed = review.clone();
            changed[key] = value;
            assert!(
                Catalog::open(dir.path(), &base, &serde_json::to_vec(&changed).unwrap()).is_err(),
                "{key}"
            );
        }
        let mut base: Value = serde_json::from_slice(&base).unwrap();
        base["database_schema"] = json!("unreviewed-schema");
        let bytes = serde_json::to_vec(&base).unwrap();
        let mut review = review;
        review["base_review_sha256"] = json!(digest(&bytes));
        assert!(Catalog::open(dir.path(), &bytes, &serde_json::to_vec(&review).unwrap()).is_err());
    }

    #[test]
    fn toyota_native_catalog_ignores_unpinned_wal_pages() {
        let dir = fixture();
        let root = dir.path();
        let database = root.join("source/catalog.sqlite");
        let writer = Connection::open(&database).unwrap();
        writer.execute_batch("PRAGMA journal_mode=WAL; PRAGMA wal_autocheckpoint=0; PRAGMA wal_checkpoint(TRUNCATE);").unwrap();
        // Pin the main image after enabling WAL, before any sidecar-only change.
        let main_hash = digest(&std::fs::read(&database).unwrap());
        let mut base: Value =
            serde_json::from_slice(&std::fs::read(root.join("review.json")).unwrap()).unwrap();
        let mut review: Value =
            serde_json::from_slice(&std::fs::read(root.join("did-review.json")).unwrap()).unwrap();
        base["hashes"]["catalog.sqlite"] = json!(main_hash);
        for (manifest, file) in [
            (&mut base, "memberships.json"),
            (&mut review, "did-memberships.json"),
        ] {
            let path = root.join("source").join(file);
            let mut doc: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
            doc["source_db_sha256"] = json!(main_hash);
            let bytes = serde_json::to_vec(&doc).unwrap();
            std::fs::write(path, &bytes).unwrap();
            manifest["membership_sha256"] = json!(digest(&bytes));
        }
        let metadata = json!({"repository":base["repository"],"commit":base["commit"],"hashes":base["hashes"]});
        std::fs::write(root.join("source/metadata.json"), metadata.to_string()).unwrap();
        let base_bytes = serde_json::to_vec(&base).unwrap();
        review["base_review_sha256"] = json!(digest(&base_bytes));
        writer
            .execute(
                "UPDATE meta SET value='unpinned-release' WHERE key='release'",
                [],
            )
            .unwrap();
        assert!(
            std::fs::metadata(root.join("source/catalog.sqlite-wal"))
                .unwrap()
                .len()
                > 0
        );
        assert_eq!(digest(&std::fs::read(&database).unwrap()), main_hash);
        let ordinary =
            Connection::open_with_flags(&database, OpenFlags::SQLITE_OPEN_READ_ONLY).unwrap();
        assert_eq!(
            ordinary
                .query_row("SELECT value FROM meta WHERE key='release'", [], |r| r
                    .get::<_, String>(
                    0
                ))
                .unwrap(),
            "unpinned-release"
        );
        let checked =
            Catalog::open(root, &base_bytes, &serde_json::to_vec(&review).unwrap()).unwrap();
        assert_eq!(
            checked
                .db
                .query_row("SELECT value FROM meta WHERE key='release'", [], |r| r
                    .get::<_, String>(
                    0
                ))
                .unwrap(),
            base["source_release"].as_str().unwrap()
        );
        assert_eq!(checked.provenance["database_sha256"], main_hash);
    }

    #[test]
    fn toyota_native_duplicate_membership_does_not_choose_a_definition() {
        let dir = fixture();
        let root = dir.path();
        let database = root.join("source/catalog.sqlite");
        let db = Connection::open(&database).unwrap();
        db.execute("INSERT INTO did_membership_rows VALUES(10,0,99,101)", [])
            .unwrap();
        drop(db);
        let mut base: Value =
            serde_json::from_slice(&std::fs::read(root.join("review.json")).unwrap()).unwrap();
        let mut review: Value =
            serde_json::from_slice(&std::fs::read(root.join("did-review.json")).unwrap()).unwrap();
        base["hashes"]["catalog.sqlite"] = json!(digest(&std::fs::read(database).unwrap()));
        for (manifest, file) in [
            (&mut base, "memberships.json"),
            (&mut review, "did-memberships.json"),
        ] {
            let path = root.join("source").join(file);
            let mut doc: Value = serde_json::from_slice(&std::fs::read(&path).unwrap()).unwrap();
            // Filled below with the changed source digest before review publication.
            doc["source_db_sha256"] = json!(digest(
                &std::fs::read(root.join("source/catalog.sqlite")).unwrap()
            ));
            let bytes = serde_json::to_vec(&doc).unwrap();
            std::fs::write(path, &bytes).unwrap();
            manifest["membership_sha256"] = json!(digest(&bytes));
        }
        let metadata = json!({"repository":base["repository"],"commit":base["commit"],"hashes":base["hashes"]});
        std::fs::write(root.join("source/metadata.json"), metadata.to_string()).unwrap();
        let base = serde_json::to_vec(&base).unwrap();
        review["base_review_sha256"] = json!(digest(&base));
        let source = Catalog::open(root, &base, &serde_json::to_vec(&review).unwrap()).unwrap();
        let (q, payload) = validated(
            &json!({"operation":"decode","region":"NA","category_id":372,"did":4660,
            "definition_id":101,"protocol":6,"application_response":"6212347800"}),
        )
        .unwrap();
        let result = source.inspect(&q, &payload).unwrap();
        assert_eq!(result["status"], "ambiguous_source_membership");
        assert!(result["decoded"].is_null());
    }

    #[test]
    fn toyota_native_numeric_bounds_preserve_exact_large_integers() {
        let mut row = descriptor();
        row["bit_end"] = json!(63);
        row["mul"] = json!(i64::MAX);
        row["div"] = json!(1);
        row["offset"] = json!(i64::MAX);
        row["decimal_point_count"] = json!(8);
        let (status, result) = calculate(&row, &[0xFF; 8]);
        let expected = i128::from(u64::MAX) * i128::from(i64::MAX) + i128::from(i64::MAX);
        assert_eq!(status, "decoded_source_candidate");
        assert_eq!(result["raw_unsigned"], json!(u64::MAX));
        assert_eq!(
            result["converted_integer"].to_string(),
            expected.to_string()
        );
        assert_eq!(
            result["value_decimal"],
            "1701411834604692317132405596421.74554112"
        );
        let serialized = serde_json::to_string(&result).unwrap();
        let restored: Value = serde_json::from_str(&serialized).unwrap();
        assert_eq!(
            restored["converted_integer"].to_string(),
            expected.to_string()
        );
        row["signed"] = json!(1);
        row["mul"] = json!(3);
        row["div"] = json!(2);
        row["offset"] = json!(0);
        row["decimal_point_count"] = json!(1);
        assert_eq!(calculate(&row, &[0xFF; 8]).1["value_decimal"], "-0.1");
        for (key, value, status) in [
            ("div", json!(0), "unreviewed_physical_metadata"),
            ("mul", json!(i64::MIN), "unreviewed_physical_metadata"),
            ("bit_end", json!(64), "unreviewed_field_width"),
            ("mul", Value::Null, "missing_or_invalid_physical_metadata"),
            ("mul", json!(true), "missing_or_invalid_physical_metadata"),
        ] {
            let mut bad = row.clone();
            bad[key] = value;
            assert_eq!(calculate(&bad, &[0xFF; 9]), (status, Value::Null));
        }
    }

    #[test]
    fn toyota_native_arguments_never_accept_transmit_owner_or_implicit_selectors() {
        let valid = json!({"operation":"decode","region":"NA","category_id":395,"did":4289,"definition_id":3625,
            "protocol":6,"application_response":"6210C17800","query":null,"limit":null});
        assert!(validated(&valid).is_ok());
        for (key, value) in [
            ("owner", json!("someone")),
            ("execute", json!(true)),
            ("transmit_id", json!("7E0")),
            ("region", json!("US")),
            ("category_id", json!(true)),
            ("did", json!(null)),
            ("definition_id", json!(0)),
            ("protocol", json!(true)),
            ("application_response", json!("0")),
            ("application_response", json!("00".repeat(4099))),
            ("query", json!("anything")),
            ("limit", json!(1)),
        ] {
            let mut args = valid.clone();
            args[key] = value;
            assert!(validated(&args).is_err(), "{key}");
        }
        assert_eq!(query(None, &valid).unwrap()["available"], false);
        let dir = tempfile::tempdir().unwrap();
        assert!(query(Some(dir.path()), &valid).is_err());
    }

    #[test]
    #[ignore = "Requires prepared source and freshly generated toyota-native-oracle.jsonl; run explicitly"]
    fn toyota_native_prepared_catalog_matches_python_across_all_source_definitions() {
        use std::io::BufRead;
        let repo = Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap();
        let root = repo.join("artifacts/obd-catalog");
        let started = std::time::Instant::now();
        let source = Catalog::open(&root, BASE, REVIEW).unwrap();
        println!("Toyota retained-source hash check: {:?}", started.elapsed());
        let file = std::fs::File::open(root.join("toyota-native-oracle.jsonl")).unwrap();
        let mut lines = std::io::BufReader::new(file).lines();
        let header: Value = serde_json::from_str(&lines.next().unwrap().unwrap()).unwrap();
        assert_eq!(header["schema_version"], 1);
        assert_eq!(
            header["database_sha256"],
            source.provenance["database_sha256"]
        );
        assert_eq!(
            header["python_module_sha256"],
            digest(&std::fs::read(repo.join("diagnostics/toyota_did.py")).unwrap())
        );
        let fields = [
            "definition_id",
            "signal_generation",
            "decoder",
            "bit_start",
            "bit_end",
            "mul",
            "div",
            "offset",
            "decimal_point_count",
            "signed",
            "source_unit",
            "pattern_count",
        ];
        let mut stmt=source.db.prepare("SELECT d.id,d.generation,decoder.value,l.bit_start,l.bit_end,d.mul,d.div,
            d.offset,d.decimal_point_count,d.signed,u.value,p.entry_count FROM signal_definitions d
            JOIN text_values decoder ON decoder.id=d.decoder_id LEFT JOIN signal_monitors sm ON sm.id=d.monitor_id
            LEFT JOIN signal_labels l ON l.id=COALESCE(d.label_id,sm.label_id) LEFT JOIN text_values u ON u.id=d.unit_id
            LEFT JOIN signal_pattern_sets p ON p.id=d.pattern_id ORDER BY d.id").unwrap();
        let mut rows = stmt.query([]).unwrap();
        let mut definitions = 0;
        let mut probes = 0;
        let mut numeric = 0;
        while let Some(row) = rows.next().unwrap() {
            let mut fact = serde_json::Map::new();
            for (i, name) in fields.iter().enumerate() {
                let value = match row.get::<_, SqlValue>(i).unwrap() {
                    SqlValue::Null => Value::Null,
                    SqlValue::Integer(n) => json!(n),
                    SqlValue::Real(n) => json!(n),
                    SqlValue::Text(s) => json!(s),
                    _ => panic!("unexpected source blob"),
                };
                fact.insert((*name).into(), value);
            }
            let fact = Value::Object(fact);
            let expected: Value = serde_json::from_str(&lines.next().unwrap().unwrap()).unwrap();
            assert_eq!(fact["definition_id"], expected["id"]);
            let size = fact["bit_end"]
                .as_i64()
                .filter(|n| (0..=32759).contains(n))
                .map_or(1, |n| n as usize / 8 + 1);
            for (i, pattern) in [0x00, 0xA5].into_iter().enumerate() {
                let (status, value) = calculate(&fact, &vec![pattern; size]);
                let expected = &expected["probes"][i];
                assert_eq!(
                    status,
                    expected["status"].as_str().unwrap(),
                    "{}",
                    fact["definition_id"]
                );
                if value.is_null() {
                    assert!(expected["decoded"].is_null());
                } else {
                    numeric += 1;
                    for name in [
                        "raw_unsigned",
                        "raw_signed",
                        "converted_integer",
                        "value_decimal",
                        "unit",
                        "division",
                    ] {
                        assert_eq!(
                            value[name], expected["decoded"][name],
                            "{}:{name}",
                            fact["definition_id"]
                        );
                    }
                    assert_eq!(
                        value["value"].as_f64(),
                        expected["decoded"]["value"].as_f64(),
                        "{}",
                        fact["definition_id"]
                    );
                }
                probes += 1;
            }
            definitions += 1;
        }
        assert!(lines.next().is_none());
        assert_eq!((definitions, probes, numeric), (68180, 136360, 18198));
        let mut categories = 0;
        for key in source.memberships.as_object().unwrap().keys() {
            let (region, category) = key.split_once(':').unwrap();
            let (q,_)=validated(&json!({"operation":"search","region":region,"category_id":category.parse::<u16>().unwrap()})).unwrap();
            let rows = source.rows(&q, 1).unwrap();
            assert_eq!(rows.len(), 1);
            assert!(rows[0]["value"].is_null());
            assert!(rows[0]["route_binding"].is_null());
            categories += 1;
        }
        assert_eq!(categories, 703);
        println!(
            "native Toyota source audit: {definitions} definitions, {probes} synthetic probes, {numeric} numeric results, {categories} category queries"
        );
    }
}
