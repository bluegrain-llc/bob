//! Supplied legacy P3/P4 live PID source arithmetic. No adapter or upstream execution.
//! Research attribution: diagnostics/NOTICE-Toyota-Legacy-Runtime.txt (MIT).
use super::*;
use rusqlite::{Connection, params};
use serde_json::{Value, json};
use std::path::Path;

const REVIEW: &[u8] = include_bytes!("../../diagnostics/toyota-legacy-read-reviews.json");
const SPECIAL: [i64; 8] = [6, 7, 8, 9, 10, 11, 19, 24];

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Query {
    region: String,
    category_id: u16,
    entry_id: u32,
    protocol_family: String,
    request_hex: String,
    application_response_hex: String,
    support_hex: Option<String>,
    frame_id: u32,
    conversion_context: String,
    vehicle_type: Option<u16>,
    connection_id: Option<u32>,
}

fn unavailable() -> ApiError {
    ApiError::new(
        StatusCode::SERVICE_UNAVAILABLE,
        "toyota_source_unavailable",
        "Локальные источники Toyota недоступны или не прошли проверку. Подключение к автомобилю не выполнялось",
    )
}

fn bytes(value: &str, min: usize, max: usize) -> Result<Vec<u8>, ApiError> {
    if !value.len().is_multiple_of(2)
        || !(min * 2..=max * 2).contains(&value.len())
        || !value.bytes().all(|b| b.is_ascii_hexdigit())
    {
        return Err(ApiError::invalid());
    }
    (0..value.len())
        .step_by(2)
        .map(|i| u8::from_str_radix(&value[i..i + 2], 16).map_err(|_| ApiError::invalid()))
        .collect()
}

fn hex(value: &[u8]) -> String {
    value.iter().map(|b| format!("{b:02X}")).collect()
}

fn validated(args: &Value) -> Result<Query, ApiError> {
    let fields = args.as_object().ok_or_else(ApiError::invalid)?;
    if fields.len() != 11
        || [
            "region",
            "category_id",
            "entry_id",
            "protocol_family",
            "request_hex",
            "application_response_hex",
            "support_hex",
            "frame_id",
            "conversion_context",
            "vehicle_type",
            "connection_id",
        ]
        .iter()
        .any(|k| !fields.contains_key(*k))
    {
        return Err(ApiError::invalid());
    }
    let q: Query = serde_json::from_value(args.clone()).map_err(|_| ApiError::invalid())?;
    if !["NA", "EU", "JP"].contains(&q.region.as_str())
        || q.category_id == 0
        || !(1..=10000000).contains(&q.entry_id)
        || !["p3", "p4"].contains(&q.protocol_family.as_str())
        || !(1..=10000000).contains(&q.frame_id)
        || !["live_pid", "freeze_basic"].contains(&q.conversion_context.as_str())
        || q.vehicle_type.is_some() != q.connection_id.is_some()
        || q.vehicle_type == Some(0)
        || q.connection_id
            .is_some_and(|v| !(1..=10000000).contains(&v))
    {
        return Err(ApiError::invalid());
    }
    let request = bytes(&q.request_hex, 2, 255)?;
    bytes(&q.application_response_hex, 1, 4098)?;
    if let Some(value) = &q.support_hex {
        bytes(value, 1, 255)?;
    }
    if ![1, 0x21].contains(&request[0])
        || (q.protocol_family == "p3" && q.support_hex.is_some())
        || (q.protocol_family == "p4" && (request.len() != 2 || q.support_hex.is_none()))
    {
        return Err(ApiError::invalid());
    }
    Ok(q)
}

fn number(row: &Value, key: &str) -> Result<i64, ApiError> {
    row[key].as_i64().ok_or_else(unavailable)
}

fn descriptor(db: &Connection, members: &Value, q: &Query) -> Result<Value, ApiError> {
    let key = format!("{}:{}", q.region, q.category_id);
    let entries = members[&key].as_array().ok_or_else(ApiError::invalid)?;
    if entries.len() > 8192
        || entries
            .iter()
            .any(|v| v.as_u64().is_none_or(|i| !(1..=10000000).contains(&i)))
        || entries.iter().filter(|v| **v == q.entry_id).count() != 1
    {
        return Err(ApiError::invalid());
    }
    let mut statement=db.prepare("SELECT e.id,e.record_number,e.table_number,src.value,n.value,l.value,d.monitor_key,d.pid,d.bit_start,d.bit_end,d.data_type,d.live_member,d.freeze_member,d.support_policy,d.support_condition_key,d.support_condition_resolved,d.support_count,d.dynamic_count,d.exception_handler_flag,d.exception_handler_id,d.begin_condition,d.slope_condition,p.bit_width,p.mul,p.div,p.offset,p.decimal_point_count,p.sign_mode,u.value,c.generation,c.key,c.database_name,pl.entry_count
        FROM legacy_freeze_entries e JOIN legacy_freeze_definitions d ON d.id=e.definition_id JOIN text_values src ON src.id=e.source_id LEFT JOIN text_values n ON n.id=d.name_id LEFT JOIN text_values l ON l.id=d.layout_id JOIN freeze_physical_defs p ON p.id=d.physical_id JOIN freeze_units fu ON fu.id=p.unit_id LEFT JOIN text_values u ON u.id=fu.text_id JOIN ecus c ON c.region=? AND c.category_id=? JOIN freeze_pattern_lists pl ON pl.id=p.pattern_list_id WHERE e.id=?").map_err(|_|unavailable())?;
    let mut rows = statement
        .query(params![q.region, q.category_id, q.entry_id])
        .map_err(|_| unavailable())?;
    let row = rows
        .next()
        .map_err(|_| unavailable())?
        .ok_or_else(ApiError::invalid)?;
    let keys = [
        "entry_id",
        "record",
        "table",
        "source_database",
        "name",
        "source_layout",
        "monitor_key",
        "source_pid",
        "bit_start",
        "bit_end",
        "data_type",
        "live_member",
        "freeze_member",
        "support_policy",
        "support_condition_key",
        "support_condition_resolved",
        "support_count",
        "dynamic_count",
        "exception_handler_flag",
        "exception_handler_id",
        "begin_condition",
        "slope_condition",
        "physical_bit_width",
        "mul",
        "div",
        "offset",
        "decimal_point_count",
        "sign_mode",
        "unit",
        "source_generation",
        "category_key",
        "category_database",
        "pattern_count",
    ];
    let mut result = json!({});
    for (i, key) in keys.iter().enumerate() {
        result[*key] = if [3, 4, 5, 28, 30, 31].contains(&i) {
            let text = row.get::<_, Option<String>>(i).map_err(|_| unavailable())?;
            if text.as_ref().is_some_and(|t| t.len() > 256) {
                return Err(unavailable());
            }
            json!(text)
        } else {
            json!(row.get::<_, i64>(i).map_err(|_| unavailable())?)
        };
    }
    if rows.next().map_err(|_| unavailable())?.is_some() || number(&result, "pattern_count")? < 0 {
        return Err(unavailable());
    }
    Ok(result)
}

fn frame_descriptor(members: &Value, q: &Query) -> Result<Value, ApiError> {
    let key = format!("{}:{}", q.region, q.category_id);
    let category = &members["_frames"]["categories"][&key];
    if category["protocol_family"] != q.protocol_family {
        return Err(ApiError::invalid());
    }
    let frames = category["frames"]
        .as_array()
        .ok_or_else(ApiError::invalid)?;
    let selected: Vec<_> = frames
        .iter()
        .filter(|v| v["frame_id"] == q.frame_id)
        .collect();
    if selected.len() != 1 {
        return Err(ApiError::invalid());
    }
    let frame = selected[0];
    let template = bytes(
        frame["request_template_hex"]
            .as_str()
            .ok_or_else(unavailable)?,
        2,
        255,
    )?;
    if ![1, 0x21].contains(&template[0])
        || frame["positive_check_hex"] != format!("{:02X}", template[0] + 0x40)
        || frame["response_mask_hex"] != ""
        || (q.protocol_family == "p4" && template.len() != 2)
    {
        return Err(ApiError::invalid());
    }
    Ok(frame.clone())
}

fn association(db: &Connection, q: &Query, frame: &Value) -> Result<Value, ApiError> {
    let Some(vehicle) = q.vehicle_type else {
        return Ok(Value::Null);
    };
    let mut statement = db.prepare("SELECT c.comm_set_id,c.route_selector,c.has_route,c.frame_id FROM vehicle_definitions v JOIN search_regions r ON r.id=v.region_id JOIN vehicle_install_references vr ON vr.vehicle_id=v.id JOIN install_set_owners o ON o.region_id=r.id AND o.install_set_id=vr.install_set_id JOIN install_set_members m ON m.definition_id=o.definition_id JOIN vehicle_connections c ON c.id=m.connection_id WHERE r.name=? AND v.vehicle_type=? AND c.id=? AND c.category_id=?").map_err(|_| unavailable())?;
    let rows = statement
        .query_map(
            params![q.region, vehicle, q.connection_id, q.category_id],
            |r| {
                Ok((
                    r.get::<_, i64>(0)?,
                    r.get::<_, i64>(1)?,
                    r.get::<_, i64>(2)?,
                    r.get::<_, i64>(3)?,
                ))
            },
        )
        .map_err(|_| unavailable())?
        .collect::<Result<Vec<_>, _>>()
        .map_err(|_| unavailable())?;
    if rows.is_empty() {
        return Err(ApiError::invalid());
    }
    Ok(
        json!({"vehicle_type":vehicle,"connection_id":q.connection_id,"source_occurrences":rows.len(),
        "connection_comm_set":rows[0].0,"operation_comm_set":frame["comm_set"],"comm_set_equivalence_established":false,"route_selector":rows[0].1,"has_route":rows[0].2 != 0,
        "connection_frame_id":rows[0].3,"installed_ECU_binding":null,
        "association":"exact_source_graph_only_not_engine_year_or_address_fitment"}),
    )
}

fn scalar(raw: u32, width: u32, mul: i64, div: i64, offset: i64, mode: i64) -> i32 {
    let bit = (width - 1) & 31;
    let mut value = raw as i64;
    if raw & (1u32 << bit) != 0 {
        if mode == 1 {
            value = (raw | (u32::MAX << bit)) as i32 as i64;
        } else if mode == 3 {
            value = -((raw & ((1u32 << bit) - 1)) as i64);
        }
    }
    let mut product = value.wrapping_mul(mul as i32 as i64);
    let divisor = div as i32;
    if divisor as u32 >= 2 {
        product /= divisor as i64;
    }
    product.wrapping_add(offset as i32 as i64) as i32
}

fn live(raw: u32, row: &Value, basic: i32) -> Result<i32, ApiError> {
    let kind = number(row, "data_type")?;
    let mul = number(row, "mul")? as i32;
    let div = number(row, "div")? as i32;
    let offset = number(row, "offset")? as i32;
    Ok(match kind {
        6 => {
            if raw == 0 {
                0
            } else {
                let first = 30000 / raw;
                if first < 623 {
                    (first as i64 - 50).max(0) as i32
                } else {
                    (240000 / raw) as i32 - 4400
                }
                .max(0)
            }
        }
        19 => {
            let value = scalar(raw, 32, mul.into(), div.into(), offset.into(), 0);
            let hours = value / 60;
            (value - hours * 60) | hours.wrapping_mul(256)
        }
        24 => {
            if raw < 3001 {
                (raw >> 1) as i32
            } else {
                (raw as i32).wrapping_mul(8).wrapping_sub(22500)
            }
        }
        7..=11 => {
            let width = match kind {
                7 | 9 => 10,
                8 => 12,
                10 => 8,
                _ => 16,
            };
            let signed = [7, 8, 10].contains(&kind);
            let mut value = 0i32;
            let mut negative = false;
            for bit in 0..width {
                let b = (raw >> ((bit / 8) * 8 + (7 - bit % 8))) & 1;
                if signed && bit == width - 1 {
                    negative = b != 0;
                } else {
                    value |= (b << bit) as i32;
                }
            }
            if negative {
                value = -value;
            }
            let product = value.wrapping_mul(mul);
            // i64 division also models INT_MIN/-1 before wrapped i32 return.
            let scaled = if div != 0 {
                product as i64 / div as i64
            } else {
                product as i64
            };
            scaled.wrapping_add(offset as i64) as i32
        }
        _ => basic,
    })
}

fn eligible(row: &Value, conversion_context: &str) -> Result<Option<&'static str>, ApiError> {
    let held = if row["source_layout"] != "gtsplus-104" {
        Some("unreviewed_source_layout")
    } else if number(
        row,
        if conversion_context == "live_pid" {
            "live_member"
        } else {
            "freeze_member"
        },
    )? == 0
    {
        Some(if conversion_context == "live_pid" {
            "not_a_source_live_member"
        } else {
            "not_a_source_freeze_member"
        })
    } else if number(row, "exception_handler_flag")? != 0 {
        Some("source_exception_selection_required")
    } else if number(row, "dynamic_count")? != 0 {
        Some("dynamic_LSB_requires_runtime_context")
    } else if number(row, "support_policy")? != 0
        || number(row, "support_count")? != 0
        || number(row, "support_condition_resolved")? == 0
    {
        Some("source_support_conditions_unresolved")
    } else if number(row, "pattern_count")? != 0 {
        Some("state_mapping_held")
    } else {
        let width = number(row, "bit_end")? - number(row, "bit_start")? + 1;
        if !(1..=32).contains(&width)
            || number(row, "physical_bit_width")? != width
            || number(row, "bit_start")? < 0
        {
            Some("unreviewed_scalar_geometry")
        } else if row["unit"].as_str().is_none_or(|u| u.trim().is_empty()) {
            Some("missing_engineering_unit")
        } else if !(0..=8).contains(&number(row, "decimal_point_count")?)
            || !(0..=255).contains(&number(row, "sign_mode")?)
            || ["mul", "div", "offset"]
                .iter()
                .any(|k| row[*k].as_i64().is_none_or(|v| i32::try_from(v).is_err()))
        {
            Some("unreviewed_physical_metadata")
        } else {
            None
        }
    };
    Ok(held)
}

fn interpret(
    row: Value,
    provenance: Value,
    review: &Value,
    q: &Query,
    frame: Value,
    source_association: Value,
) -> Result<Value, ApiError> {
    let request = bytes(&q.request_hex, 2, 255)?;
    let response = bytes(&q.application_response_hex, 1, 4098)?;
    let mut expected = bytes(
        frame["request_template_hex"]
            .as_str()
            .ok_or_else(unavailable)?,
        2,
        255,
    )?;
    expected[1] = u8::try_from(number(&row, "source_pid")?).map_err(|_| ApiError::invalid())?;
    if request != expected {
        return Err(ApiError::invalid());
    }
    let mut result = json!({"region":q.region,"category_id":q.category_id,"entry_id":q.entry_id,"protocol_family":q.protocol_family,
        "request_hex":hex(&request),"application_response_hex":hex(&response),"support_hex":q.support_hex.as_ref().map(|s|s.to_ascii_uppercase()),
        "definition":row,"source":provenance,"source_frame_selector":107,"source_frame":frame,"source_vehicle_association":source_association,"request_template_verified":true,"conversion_context":q.conversion_context,"transport_validated":false,
        "support_cache_association_verified":false,"decoder_context":if q.conversion_context == "live_pid" { "live_PID_source_arithmetic" } else { "freeze_basic_arithmetic_on_supplied_PID_payload_not_freeze_acquisition" },
        "decoded":null,"selected_value":null,"installed_ECU_binding":null,"healthy_assessment":null,"native_DLL_equivalence_established":false,
        "live_vehicle_connection":false,"limits":review["limits"]});
    let finish = |mut result: Value, status: &str| {
        result["status"] = json!(status);
        Ok(result)
    };
    if response[0] == 0x7F {
        if response.len() != 3 || response[1] != request[0] {
            return finish(result, "malformed_or_unrelated_negative_response");
        }
        result["negative_response_code"] = json!(format!("{:02X}", response[2]));
        return finish(
            result,
            if response[2] == 0x78 {
                "response_pending"
            } else {
                "negative_response"
            },
        );
    }
    if !response.starts_with(&[request[0] + 0x40, request[1]]) {
        return finish(result, "response_echo_mismatch");
    }
    let (payload, unused) = if q.protocol_family == "p3" {
        (
            response.get(request.len()..).unwrap_or(&[]).to_vec(),
            vec![],
        )
    } else {
        let support = bytes(
            q.support_hex.as_deref().ok_or_else(ApiError::invalid)?,
            1,
            255,
        )?;
        let compact = &response[2..];
        let needed = support.iter().filter(|b| **b != 0).count();
        if compact.is_empty() || compact.len() > support.len() || needed > compact.len() {
            return finish(result, "invalid_P4_compact_support_lengths");
        }
        let mut index = 0;
        let payload = support
            .iter()
            .map(|b| {
                if *b == 0 {
                    0
                } else {
                    let b = compact[index];
                    index += 1;
                    b
                }
            })
            .collect::<Vec<_>>();
        (payload, compact[needed..].to_vec())
    };
    result["payload_hex"] = json!(hex(&payload));
    result["unused_trailing_response_hex"] = json!(hex(&unused));
    if let Some(status) = eligible(&row, &q.conversion_context)? {
        return finish(result, status);
    }
    let start = number(&row, "bit_start")? as usize;
    let end = number(&row, "bit_end")? as usize;
    if end >= payload.len() * 8 {
        return finish(result, "short_signal_data");
    }
    let mut raw = 0u32;
    for bit in start..=end {
        raw = (raw << 1) | ((payload[bit / 8] >> (7 - bit % 8)) & 1) as u32;
    }
    let basic = scalar(
        raw,
        (end - start + 1) as u32,
        number(&row, "mul")?,
        number(&row, "div")?,
        number(&row, "offset")?,
        number(&row, "sign_mode")?,
    );
    let value = if q.conversion_context == "live_pid" {
        live(raw, &row, basic)?
    } else {
        basic
    };
    let decimals = number(&row, "decimal_point_count")? as usize;
    let mut text = format!("{:0width$}", (value as i64).abs(), width = decimals + 1);
    if decimals > 0 {
        text.insert(text.len() - decimals, '.');
    }
    if value < 0 {
        text.insert(0, '-');
    }
    let packed = if number(&row, "data_type")? == 19 && q.conversion_context == "live_pid" {
        let minutes = scalar(
            raw,
            32,
            number(&row, "mul")?,
            number(&row, "div")?,
            number(&row, "offset")?,
            0,
        ) as i64;
        let hours = minutes / 60;
        let remainder = minutes - hours * 60;
        json!({"total_minutes_before_packing":minutes,"hours":hours,"minutes":remainder,
            "packed_integer":value,"text":format!("{}{}:{:02}",if minutes < 0 { "-" } else { "" },hours.abs(),remainder.abs()),
            "GUI_GetValueEx_equivalence_established":false})
    } else {
        Value::Null
    };
    result["decoded"] = json!({"raw_unsigned":raw,"basic_converted_integer":basic,"live_converted_integer":value,
        "value_decimal":if packed.is_null() { json!(text) } else { Value::Null },"packed_time_display":packed,"unit":row["unit"],"bit_order":"MSB0_inclusive_after_protocol_placement",
        "special_live_format":q.conversion_context == "live_pid" && SPECIAL.contains(&number(&row,"data_type")?),"integer_semantics":"u32_input_i64_product_i32_result_truncate_toward_zero"});
    finish(result, "decoded_source_candidate_unselected")
}

pub(super) fn query(root: Option<&Path>, args: &Value) -> Result<Value, ApiError> {
    let q = validated(args)?;
    let Some(root) = root else {
        return Ok(
            json!({"available":false,"reason":"diagnostic_catalog_not_configured","live_vehicle_connection":false}),
        );
    };
    let (db, members, provenance) = toyota_did::checked_legacy_catalog(root, REVIEW)?;
    let review: Value = serde_json::from_slice(REVIEW).map_err(|_| unavailable())?;
    let frame = frame_descriptor(&members, &q)?;
    let source_association = association(&db, &q, &frame)?;
    interpret(
        descriptor(&db, &members, &q)?,
        provenance,
        &review,
        &q,
        frame,
        source_association,
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> tempfile::TempDir {
        let dir = tempfile::tempdir().unwrap();
        let script = r#"
import json,sys,shutil
from diagnostics import catalog,toyota_legacy_read as legacy
from diagnostics.test_toyota_legacy_read import fixture,args
with fixture() as (root,folder,review,repin):
    with legacy.source(root) as (db,base,review,members,frames,source):
        row=legacy.descriptor(db,base,members,'NA',1,1)
        cases=[]
        def record(q,r=row):
            frame=legacy.frame_descriptor(frames,'NA',1,'p3',q['frame_id'])
            cases.append(dict(args=q,row=r,frame=frame,expected=legacy.interpret(r,source,review,**q,frame=frame)))
        record(args())
        record(args(frame_id=2,request_hex='21B400',application_response_hex='61B4AA0064'))
        for reply in ['61B400','61B50064','7F2178','7F2131','7F2231','7F21']:
            record(args(application_response_hex=reply))
        for reply,support in [('61B464','0001'),('61B46412','0001'),('61B464','FFFF'),('61B4','00'),('61B46412','FF')]:
            record(args(protocol_family='p4',application_response_hex=reply,support_hex=support))
        for change in [dict(dynamic_count=1),dict(support_count=1),dict(exception_handler_flag=2),dict(pattern_count=1),
                       dict(live_member=0),dict(bit_end=40),dict(unit='')]:record(args(),row|change)
        for kind in [1,2,3,4,5,6,7,8,9,10,11,13,19,24,25]:
            for raw in [0,1,10,48,100,129,255,3000,3001,32768,65535]:
                r=row|dict(data_type=kind,bit_start=0,bit_end=15,physical_bit_width=16,mul=3,div=-2,offset=-40)
                record(args(application_response_hex='61B4'+raw.to_bytes(2,'big').hex()),r)
        for kind in [6,7,8,9,10,11,19,24]:
            for context in ['live_pid','freeze_basic']:
                for raw in [0,125,65535]:
                    r=row|dict(data_type=kind,freeze_member=1,bit_start=0,bit_end=15,physical_bit_width=16,mul=1,div=1,offset=0)
                    record(args(conversion_context=context,application_response_hex='61B4'+raw.to_bytes(2,'big').hex()),r)
        record(args(application_response_hex='61B40080'),row|dict(data_type=7,bit_start=0,bit_end=15,physical_bit_width=16,mul=-2147483648,div=-1,offset=0))
    catalog.save(root/'cases.json',cases)
    shutil.copytree(root,sys.argv[1],dirs_exist_ok=True)
"#;
        let result = std::process::Command::new("python3")
            .current_dir(Path::new(env!("CARGO_MANIFEST_DIR")).parent().unwrap())
            .args(["-c", script, dir.path().to_str().unwrap()])
            .output()
            .unwrap();
        assert!(
            result.status.success(),
            "{}",
            String::from_utf8_lossy(&result.stderr)
        );
        dir
    }

    fn open(path: &Path) -> Result<(Connection, Value, Value), ApiError> {
        toyota_did::checked_legacy_catalog_reviews(
            path,
            &std::fs::read(path.join("review.json")).unwrap(),
            &std::fs::read(path.join("did-review.json")).unwrap(),
            &std::fs::read(path.join("legacy-read-review.json")).unwrap(),
        )
    }

    #[test]
    fn legacy_read_membership_framing_gates_and_live_formats_match_python() {
        let dir = fixture();
        let (db, members, source) = open(dir.path()).unwrap();
        let review: Value = serde_json::from_slice(
            &std::fs::read(dir.path().join("legacy-read-review.json")).unwrap(),
        )
        .unwrap();
        let cases: Vec<Value> =
            serde_json::from_slice(&std::fs::read(dir.path().join("cases.json")).unwrap()).unwrap();
        assert_eq!(cases.len(), 234);
        for (i, case) in cases.iter().enumerate() {
            let q = validated(&case["args"]).unwrap();
            if i == 0 {
                assert_eq!(descriptor(&db, &members, &q).unwrap(), case["row"]);
            }
            assert_eq!(
                interpret(
                    case["row"].clone(),
                    source.clone(),
                    &review,
                    &q,
                    case["frame"].clone(),
                    Value::Null
                )
                .unwrap(),
                case["expected"],
                "{} {}",
                case["args"],
                case["row"]
            );
        }
        assert!(db.execute("DELETE FROM legacy_freeze_entries", []).is_err());
    }

    #[test]
    fn legacy_read_rejects_unknown_fields_geometry_and_changed_evidence() {
        let good = json!({"region":"NA","category_id":1,"entry_id":1,"protocol_family":"p3","request_hex":"21B4","application_response_hex":"61B40064","support_hex":null,"frame_id":1,"conversion_context":"live_pid","vehicle_type":null,"connection_id":null});
        assert!(validated(&good).is_ok());
        for (key, value) in [
            ("support_hex", json!("FF")),
            ("request_hex", json!("2FB4")),
            ("protocol_family", json!("p4")),
            ("entry_id", json!(true)),
            ("owner", json!("other")),
            ("execute", json!(true)),
            ("application_response_hex", json!("")),
        ] {
            let mut bad = good.clone();
            bad[key] = value;
            assert!(validated(&bad).is_err());
        }
        for key in good.as_object().unwrap().keys() {
            let mut bad = good.clone();
            bad.as_object_mut().unwrap().remove(key);
            assert!(validated(&bad).is_err());
        }
        let dir = fixture();
        let (db, members, _) = open(dir.path()).unwrap();
        let mut q = validated(&good).unwrap();
        q.entry_id = 3;
        assert!(descriptor(&db, &members, &q).is_err());
        q.entry_id = 1;
        let frame = frame_descriptor(&members, &q).unwrap();
        q.vehicle_type = Some(10042);
        q.connection_id = Some(11);
        let linked = association(&db, &q, &frame).unwrap();
        assert_eq!(linked["route_selector"], 33);
        assert!(linked["installed_ECU_binding"].is_null());
        q.vehicle_type = Some(10099);
        assert!(association(&db, &q, &frame).is_err());
        q.frame_id = 999;
        assert!(frame_descriptor(&members, &q).is_err());
        q.frame_id = 1;
        q.protocol_family = "p4".into();
        assert!(frame_descriptor(&members, &q).is_err());
        std::fs::write(dir.path().join("runtime-source/facts.txt"), b"changed").unwrap();
        assert!(open(dir.path()).is_err());
    }

    #[test]
    #[ignore = "requires prepared source and independent legacy-read oracle"]
    fn legacy_read_prepared_selected_engine_entries_match_python() {
        use std::io::{BufRead, BufReader};
        let root = std::env::var_os("GARAGEAID_TOYOTA_TEST_ROOT")
            .map(std::path::PathBuf::from)
            .unwrap_or_else(|| {
                Path::new(env!("CARGO_MANIFEST_DIR"))
                    .parent()
                    .unwrap()
                    .join("artifacts/obd-catalog")
            });
        let manifest: Value = serde_json::from_slice(
            &std::fs::read(root.join("toyota-legacy-read-oracle-build.json")).unwrap(),
        )
        .unwrap();
        let digest = |data: &[u8]| format!("{:x}", Sha256::digest(data));
        assert_eq!(manifest["review_sha256"], digest(REVIEW));
        assert_eq!(
            manifest["python_sha256"],
            digest(
                &std::fs::read(
                    Path::new(env!("CARGO_MANIFEST_DIR"))
                        .parent()
                        .unwrap()
                        .join("diagnostics/toyota_legacy_read.py")
                )
                .unwrap()
            )
        );
        let oracle = std::fs::read(root.join("toyota-legacy-read-oracle.jsonl")).unwrap();
        assert_eq!(manifest["sha256"], digest(&oracle));
        let (db, members, source) = toyota_did::checked_legacy_catalog(&root, REVIEW).unwrap();
        let review: Value = serde_json::from_slice(REVIEW).unwrap();
        let mut count = 0;
        for line in BufReader::new(oracle.as_slice()).lines() {
            let case: Value = serde_json::from_str(&line.unwrap()).unwrap();
            let q = validated(&case["args"]).unwrap();
            let row = descriptor(&db, &members, &q).unwrap();
            let frame = frame_descriptor(&members, &q).unwrap();
            let linked = association(&db, &q, &frame).unwrap();
            let result = interpret(row, source.clone(), &review, &q, frame, linked).unwrap();
            assert_eq!(
                digest(&serde_json::to_vec(&result).unwrap()),
                case["expected_sha256"],
                "{}",
                case["args"]
            );
            count += 1;
        }
        assert_eq!(manifest["cases"], count);
        eprintln!("legacy read audit: {count} supplied-response cases agree");
    }
}
