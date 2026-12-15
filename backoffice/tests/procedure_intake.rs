use garageaid_backoffice::{
    EvidenceSummary, Scope,
    procedure::{
        ApplicabilityMatch, CoverageGap, Delivery, GapKind, IntakeError, MAX_PROCEDURE_JSON_BYTES,
        ProductionConditions, ProductionValue, ProviderProcedure, RegisteredSource, Restriction,
        ReviewCandidate, VehicleVariant, decode_json, intake,
    },
};
use serde_json::{Value, json};

fn fixture() -> Value {
    serde_json::from_str(include_str!("fixtures/provider-procedure.json")).unwrap()
}

fn source() -> RegisteredSource {
    RegisteredSource {
        source_id: "synthetic-provider-feed".into(),
        source_revision: 4,
    }
}

fn scope() -> Scope {
    Scope {
        id: "fixture-vehicle".into(),
        year: "2024".into(),
        make: "Example Motors".into(),
        model: "Model A".into(),
        kind: "Car".into(),
        market: "United States".into(),
        context: vec!["ENGINE-A".into()],
    }
}

fn variant(engine: Option<&str>) -> VehicleVariant {
    VehicleVariant {
        engine: engine.map(str::to_owned),
        transmission: Restriction::Specified("GEARBOX-A".into()),
        ..VehicleVariant::default()
    }
}

fn candidate(value: Value, variant: &VehicleVariant, date: Option<&str>) -> ReviewCandidate {
    intake(
        Delivery::ApprovedImportFile,
        source(),
        serde_json::from_value(value).unwrap(),
        &scope(),
        variant,
        date,
    )
    .unwrap()
}

fn assert_gap<'candidate>(
    candidate: &'candidate ReviewCandidate,
    field: &str,
    kind: GapKind,
) -> &'candidate CoverageGap {
    let gap = candidate
        .gaps()
        .iter()
        .find(|gap| gap.field == field)
        .unwrap_or_else(|| panic!("Expected gap for {field}: {:?}", candidate.gaps()));
    assert_eq!(gap.kind, kind);
    assert!(!gap.reason.is_empty());
    assert!(!gap.next_action.is_empty());
    gap
}

fn assert_preserves_fixture(actual: &Value, expected: &Value, path: &str) {
    match expected {
        Value::Object(fields) => {
            let actual = actual
                .as_object()
                .unwrap_or_else(|| panic!("{path} must be an object"));
            for (field, value) in fields {
                let path = format!("{path}.{field}");
                let actual = actual
                    .get(field)
                    .unwrap_or_else(|| panic!("Missing {path}"));
                assert_preserves_fixture(actual, value, &path);
            }
        }
        Value::Array(items) => {
            let actual = actual
                .as_array()
                .unwrap_or_else(|| panic!("{path} must be an array"));
            assert_eq!(actual.len(), items.len(), "{path}");
            for (index, (actual, item)) in actual.iter().zip(items).enumerate() {
                assert_preserves_fixture(actual, item, &format!("{path}[{index}]"));
            }
        }
        Value::Number(number) if actual.is_f64() => {
            assert_eq!(actual.as_f64(), number.as_f64(), "{path}");
        }
        _ => assert_eq!(actual, expected, "{path}"),
    }
}

#[test]
fn both_delivery_routes_preserve_provenance_and_complete_evidence() {
    for (delivery, json_route) in [
        (Delivery::ApprovedImportFile, "approved_import_file"),
        (Delivery::AuthorizedApiResponse, "authorized_api_response"),
    ] {
        let expected = fixture();
        let procedure = match delivery {
            Delivery::ApprovedImportFile => {
                decode_json(include_bytes!("fixtures/provider-procedure.json"))
            }
            Delivery::AuthorizedApiResponse => serde_json::from_value(expected.clone()),
        }
        .unwrap();
        let candidate = intake(
            delivery,
            source(),
            procedure,
            &scope(),
            &variant(Some("ENGINE-A")),
            Some("2024-02-29"),
        )
        .unwrap();
        assert_eq!(
            candidate.applicability(),
            ApplicabilityMatch::Matched { index: 0 }
        );
        assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());
        let record = serde_json::to_value(candidate.complete_record().unwrap()).unwrap();
        assert_eq!(record["delivery"], json_route);
        assert_eq!(record["source_id"], "synthetic-provider-feed");
        assert_eq!(record["source_revision"], 4);
        assert_eq!(record["vehicle_id"], "fixture-vehicle");
        assert_preserves_fixture(&record["procedure"], &expected, "procedure");
        let summary: EvidenceSummary = serde_json::from_value(record).unwrap();
        assert_eq!(summary.title, expected["title"]);
        assert_eq!(summary.text, expected["text"]);
        assert_eq!(summary.citation, expected["provenance"]["citation"]);
        assert_eq!(
            summary.steps,
            ["Synthetic first step", "Synthetic second step"]
        );
        assert!(summary.valid(true));
    }
}

#[test]
fn standalone_intake_accepts_documents_without_an_operation_code() {
    let mut previous = fixture();
    previous.as_object_mut().unwrap().remove("operation");
    let candidate = candidate(previous, &variant(Some("ENGINE-A")), Some("2024-02-29"));
    assert!(candidate.complete_record().is_some());
    assert!(candidate.procedure().operation.is_none());
}

#[test]
fn same_year_engine_does_not_match_and_free_text_does_not_count() {
    for (engine, expected, field, kind) in [
        (
            Some("ENGINE-B"),
            ApplicabilityMatch::Mismatch,
            "applicability",
            GapKind::Mismatch,
        ),
        (
            Some("engine-a"),
            ApplicabilityMatch::Mismatch,
            "applicability",
            GapKind::Mismatch,
        ),
        (
            None,
            ApplicabilityMatch::Unresolved,
            "applicability[0].variant.engine",
            GapKind::Unresolved,
        ),
    ] {
        let candidate = candidate(fixture(), &variant(engine), Some("2024-04-15"));
        assert_eq!(candidate.applicability(), expected);
        assert_gap(&candidate, field, kind);
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn unknown_provider_engine_and_overlapping_options_remain_unresolved() {
    let mut evidence = fixture();
    evidence["applicability"][0]["variant"]["engine"] = Value::Null;
    let unresolved = candidate(
        evidence.clone(),
        &variant(Some("ENGINE-A")),
        Some("2024-04-15"),
    );
    assert_eq!(unresolved.applicability(), ApplicabilityMatch::Unresolved);
    assert_gap(
        &unresolved,
        "applicability[0].variant.engine",
        GapKind::Unresolved,
    );

    evidence["applicability"]
        .as_array_mut()
        .unwrap()
        .push(fixture()["applicability"][0].clone());
    let ambiguous = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_eq!(ambiguous.applicability(), ApplicabilityMatch::Unresolved);
    assert_gap(&ambiguous, "applicability", GapKind::Unresolved);
    assert!(ambiguous.complete_record().is_none());

    let mut evidence = fixture();
    let mut second_row = evidence["applicability"][0].clone();
    second_row["variant"]["transmission"] = json!("GEARBOX-B");
    evidence["applicability"]
        .as_array_mut()
        .unwrap()
        .push(second_row);
    let mut selection = variant(Some("ENGINE-A"));
    selection.transmission = Restriction::Unrestricted;
    let undecided = candidate(evidence, &selection, Some("2024-04-15"));
    assert_eq!(undecided.applicability(), ApplicabilityMatch::Unresolved);
    let overlap = assert_gap(&undecided, "applicability", GapKind::Unresolved);
    assert!(overlap.next_action.contains("overlapping"));
    for field in [
        "applicability[0].variant.transmission",
        "applicability[1].variant.transmission",
    ] {
        assert_gap(&undecided, field, GapKind::Unresolved);
    }
}

#[test]
fn confirmed_build_date_must_be_valid_and_within_the_documented_range() {
    for (date, expected) in [
        (Some("2024-08-31"), ApplicabilityMatch::Matched { index: 0 }),
        (Some("2024-09-01"), ApplicabilityMatch::Mismatch),
        (Some("2024-02-30"), ApplicabilityMatch::Unresolved),
        (None, ApplicabilityMatch::Unresolved),
    ] {
        let candidate = candidate(fixture(), &variant(Some("ENGINE-A")), date);
        assert_eq!(candidate.applicability(), expected);
        if expected == ApplicabilityMatch::Unresolved {
            assert_gap(
                &candidate,
                "applicability[0].build_period",
                GapKind::Unresolved,
            );
        }
    }
}

#[test]
fn a_known_bound_can_exclude_a_variant_with_an_unresolved_other_bound() {
    let mut selected = variant(Some("ENGINE-A"));
    selected.production = serde_json::from_value(json!({"serial": "105"})).unwrap();
    let matched = ApplicabilityMatch::Matched { index: 0 };
    let unresolved = ApplicabilityMatch::Unresolved;
    for (date_range, serial_range, expected) in [
        (
            json!({"from": null, "through": "2024-03-31"}),
            json!({"from": null, "through": 104}),
            matched,
        ),
        (
            json!({"from": "2024-05-01", "through": null}),
            json!({"from": 106, "through": null}),
            matched,
        ),
        (
            json!({"from": null, "through": "2024-04-15"}),
            json!({"from": null, "through": 105}),
            unresolved,
        ),
        (
            json!({"from": "2024-05-01", "through": "2024-03-31"}),
            json!({"from": 106, "through": 104}),
            unresolved,
        ),
    ] {
        for (field, use_build_date) in [
            ("applicability[1].build_period", true),
            ("applicability[1].variant.production.serial", false),
        ] {
            let mut evidence = fixture();
            let mut row = evidence["applicability"][0].clone();
            if use_build_date {
                row["build_period"] = date_range.clone();
            } else {
                row["variant"]["production"] = json!({"serial": serial_range});
            }
            evidence["applicability"].as_array_mut().unwrap().push(row);
            let review = candidate(evidence, &selected, Some("2024-04-15"));
            assert_eq!(review.applicability(), expected, "{field}");
            let bound = assert_gap(&review, field, GapKind::Unresolved);
            assert!(bound.next_action.contains("Verify the condition"));
            if expected == unresolved {
                assert_gap(&review, "applicability", GapKind::Unresolved);
            } else {
                assert_eq!(review.gaps().len(), 1);
            }
            assert!(review.complete_record().is_none());
        }
    }
}

#[test]
fn reports_missing_fields_unresolved_links_and_incomplete_tightening() {
    let mut evidence = fixture();
    evidence["provenance"]["revision"] = Value::Null;
    evidence["prerequisites"] = Value::Null;
    evidence["links"][0]["target"] = Value::Null;
    evidence["steps"][0]["torque"][0]["passes"][0]["unit"] = Value::Null;
    evidence["steps"][0]["torque"][0]["passes"][0]["fastener_order"] = Value::Null;
    evidence["steps"][0]["torque"][0]["passes"]
        .as_array_mut()
        .unwrap()
        .pop();
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_eq!(
        candidate.applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
    assert_gap(&candidate, "provenance.revision", GapKind::Missing);
    assert_gap(&candidate, "prerequisites", GapKind::Missing);
    assert_gap(&candidate, "links[0].target", GapKind::Unresolved);
    for (field, kind) in [
        ("steps[0].torque[0].passes", GapKind::Unresolved),
        ("steps[0].torque[0].passes[0].unit", GapKind::Missing),
        (
            "steps[0].torque[0].passes[0].fastener_order",
            GapKind::Unresolved,
        ),
    ] {
        let gap = assert_gap(&candidate, field, kind);
        assert_eq!(
            gap.citation.as_deref(),
            Some("https://example.invalid/fixtures/document-12#sequence")
        );
    }
    assert_eq!(candidate.gaps().len(), 6);
    assert_eq!(candidate.procedure().steps.as_ref().unwrap().len(), 2);
    assert!(candidate.complete_record().is_none());
}

#[test]
fn registry_identity_is_separate_from_provider_payload_and_schema_is_versioned() {
    let mut evidence = fixture();
    evidence["schema_version"] = json!(2);
    let result = intake(
        Delivery::AuthorizedApiResponse,
        source(),
        serde_json::from_value(evidence.clone()).unwrap(),
        &scope(),
        &variant(Some("ENGINE-A")),
        Some("2024-05-01"),
    );
    assert_eq!(
        result.unwrap_err(),
        IntakeError::UnsupportedSchemaVersion(2)
    );
    evidence["source_id"] = json!("spoofed-provider");
    assert!(serde_json::from_value::<ProviderProcedure>(evidence).is_err());
}

#[test]
fn missing_tightening_direction_blocks_an_otherwise_complete_record() {
    let mut evidence = fixture();
    let pass = evidence.pointer_mut("/steps/0/torque/0/passes/1").unwrap();
    pass.as_object_mut().unwrap().remove("action");
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_eq!(candidate.gaps().len(), 1);
    assert_gap(
        &candidate,
        "steps[0].torque[0].passes[1].action",
        GapKind::Missing,
    );
    assert!(candidate.complete_record().is_none());
}

#[test]
fn omitted_nested_evidence_reaches_review_as_field_gaps() {
    let mut evidence = fixture();
    for (item, field) in [
        ("/steps/1", "instruction"),
        ("/parts/0", "description"),
        ("/links/0", "kind"),
    ] {
        evidence
            .pointer_mut(item)
            .unwrap()
            .as_object_mut()
            .unwrap()
            .remove(field);
    }
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_eq!(candidate.gaps().len(), 3);
    for field in [
        "steps[1].instruction",
        "parts[0].description",
        "links[0].kind",
    ] {
        assert_gap(&candidate, field, GapKind::Missing);
    }
    assert!(candidate.complete_record().is_none());
}

#[test]
fn malformed_nested_evidence_is_a_schema_error() {
    for (field, value) in [
        ("/steps/1/instruction", json!("invalid instruction data")),
        ("/parts/0/description", json!(20)),
        ("/links/0/kind", json!(["procedure"])),
        ("/steps/0/torque/0/passes/1/action", json!("clockwise")),
    ] {
        let mut evidence = fixture();
        *evidence.pointer_mut(field).unwrap() = value;
        assert!(
            serde_json::from_value::<ProviderProcedure>(evidence).is_err(),
            "{field}"
        );
    }
}

#[test]
fn optional_restrictions_distinguish_an_omitted_condition_from_null() {
    let mut selected = variant(Some("ENGINE-A"));
    selected.transmission = Restriction::Specified("GEARBOX-B".into());
    for (field, value, expected) in [
        (
            Some("transmission"),
            json!("GEARBOX-A"),
            ApplicabilityMatch::Mismatch,
        ),
        (
            Some("transmission"),
            Value::Null,
            ApplicabilityMatch::Unresolved,
        ),
        (None, Value::Null, ApplicabilityMatch::Matched { index: 0 }),
    ] {
        let mut evidence = fixture();
        let variant = evidence["applicability"][0]["variant"]
            .as_object_mut()
            .unwrap();
        variant.remove("transmission");
        if let Some(field) = field {
            variant.insert(field.into(), value);
        }
        let candidate = candidate(evidence, &selected, Some("2024-04-15"));
        assert_eq!(candidate.applicability(), expected);
        if expected == ApplicabilityMatch::Unresolved {
            assert_gap(
                &candidate,
                "applicability[0].variant.transmission",
                GapKind::Unresolved,
            );
            assert!(
                serde_json::to_value(candidate.procedure()).unwrap()["applicability"][0]["variant"]
                    .as_object()
                    .unwrap()
                    .contains_key("transmission")
            );
        }
    }
}

#[test]
fn missing_applicability_and_unknown_date_bounds_reach_review() {
    for applicability in [None, Some(Value::Null), Some(json!([]))] {
        let mut evidence = fixture();
        let object = evidence.as_object_mut().unwrap();
        object.remove("applicability");
        if let Some(value) = applicability {
            object.insert("applicability".into(), value);
        }
        let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
        assert_gap(&candidate, "applicability", GapKind::Unresolved);
    }

    let mut evidence = fixture();
    evidence["applicability"][0]["build_period"]["from"] = Value::Null;
    let unresolved = candidate(
        evidence.clone(),
        &variant(Some("ENGINE-A")),
        Some("2024-04-15"),
    );
    assert_eq!(unresolved.applicability(), ApplicabilityMatch::Unresolved);
    evidence["applicability"][0]["build_period"]
        .as_object_mut()
        .unwrap()
        .remove("from");
    assert_eq!(
        candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15")).applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
}

#[test]
fn production_conditions_need_independently_confirmed_codes() {
    let mut evidence = fixture();
    evidence["applicability"][0]["variant"]["production"] = json!({
        "plant": "Plant-A",
        "serial": {"from": 100, "through": 110}
    });
    for (facts, expected) in [
        (
            json!({"plant": "Plant-A", "serial": "00110"}),
            ApplicabilityMatch::Matched { index: 0 },
        ),
        (
            json!({"plant": "Plant-B", "serial": "00110"}),
            ApplicabilityMatch::Mismatch,
        ),
        (
            json!({"plant": "plant-a", "serial": "00110"}),
            ApplicabilityMatch::Mismatch,
        ),
        (
            json!({"plant": "Plant-A", "serial": "00111"}),
            ApplicabilityMatch::Mismatch,
        ),
        (json!({"plant": "Plant-A"}), ApplicabilityMatch::Unresolved),
        (
            json!({"plant": "Plant-A", "serial": {"from": 100, "through": 110}}),
            ApplicabilityMatch::Unresolved,
        ),
    ] {
        let mut selected = variant(Some("ENGINE-A"));
        selected.production = serde_json::from_value(facts).unwrap();
        let candidate = candidate(evidence.clone(), &selected, Some("2024-04-15"));
        assert_eq!(candidate.applicability(), expected);
        if expected == ApplicabilityMatch::Unresolved {
            assert_gap(
                &candidate,
                "applicability[0].variant.production.serial",
                GapKind::Unresolved,
            );
        }
    }

    evidence["applicability"][0]["variant"]["production"]["plant"] = Value::Null;
    let mut selected = variant(Some("ENGINE-A"));
    selected.production =
        serde_json::from_value(json!({"plant": "Plant-A", "serial": "00110"})).unwrap();
    let candidate = candidate(evidence, &selected, Some("2024-04-15"));
    assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
    assert_gap(
        &candidate,
        "applicability[0].variant.production.plant",
        GapKind::Unresolved,
    );
}

#[test]
fn an_incomplete_nonmatching_row_remains_visible_to_review() {
    let mut evidence = fixture();
    let mut canada = evidence["applicability"][0].clone();
    canada["market"] = json!("Canada");
    canada["variant"].as_object_mut().unwrap().remove("engine");
    evidence["applicability"]
        .as_array_mut()
        .unwrap()
        .push(canada);
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_eq!(
        candidate.applicability(),
        ApplicabilityMatch::Matched { index: 0 }
    );
    assert_gap(
        &candidate,
        "applicability[1].variant.engine",
        GapKind::Unresolved,
    );
    assert!(candidate.complete_record().is_none());
}

#[test]
fn complete_procedure_respects_the_shared_step_limit() {
    let mut evidence = fixture();
    let steps = evidence["steps"].as_array_mut().unwrap();
    for id in 3..=32 {
        let mut step = steps[1].clone();
        step["id"] = json!(format!("step-{id}"));
        steps.push(step);
    }
    let at_limit = candidate(
        evidence.clone(),
        &variant(Some("ENGINE-A")),
        Some("2024-04-15"),
    );
    assert!(at_limit.complete_record().unwrap().summary.valid(true));
    evidence["steps"].as_array_mut().unwrap().push(json!({}));
    let over_limit = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_gap(&over_limit, "steps", GapKind::Invalid);
    assert_eq!(over_limit.gaps().len(), 1);
    assert!(over_limit.complete_record().is_none());
}

#[test]
fn tightening_range_reports_only_the_invalid_measurement_fields() {
    const SEQUENCE_CITATION: &str = "https://example.invalid/fixtures/document-12#sequence";
    for (lower, upper, fields) in [
        (Some(11), Some(json!(10)), &["max_value"][..]),
        (Some(11), Some(json!(0)), &["max_value"]),
        (None, Some(json!(10)), &["value"]),
        (Some(0), Some(json!(-1)), &["value", "max_value"]),
        (Some(11), Some(Value::Null), &["max_value"]),
        (Some(11), Some(json!(11)), &[]),
        (Some(11), None, &[]),
    ] {
        let mut evidence = fixture();
        let pass = &mut evidence["steps"][0]["torque"][0]["passes"][0];
        pass["value"] = json!(lower);
        if let Some(upper) = &upper {
            pass["max_value"] = upper.clone();
        } else {
            pass.as_object_mut().unwrap().remove("max_value");
        }
        let procedure = serde_json::from_str(&evidence.to_string()).unwrap();
        let candidate = intake(
            Delivery::ApprovedImportFile,
            source(),
            procedure,
            &scope(),
            &variant(Some("ENGINE-A")),
            Some("2024-04-15"),
        )
        .unwrap();
        let normalized = serde_json::to_value(candidate.procedure()).unwrap();
        let pass = &normalized["steps"][0]["torque"][0]["passes"][0];
        assert_eq!(
            pass.get("max_value").map(Value::as_f64),
            upper.as_ref().map(Value::as_f64)
        );
        assert_eq!(pass["value"].as_f64(), lower.map(f64::from));
        assert_eq!(candidate.gaps().len(), fields.len(), "{lower:?}, {upper:?}");
        assert_eq!(candidate.complete_record().is_some(), fields.is_empty());
        for field in fields {
            let path = format!("steps[0].torque[0].passes[0].{field}");
            let unresolved_upper = *field == "max_value" && upper == Some(Value::Null);
            let kind = if unresolved_upper {
                GapKind::Missing
            } else {
                GapKind::Unresolved
            };
            let gap = assert_gap(&candidate, &path, kind);
            assert_eq!(gap.citation.as_deref(), Some(SEQUENCE_CITATION));
            if *field == "max_value" {
                assert!(gap.next_action.contains("upper value"));
                if !unresolved_upper {
                    assert!(
                        gap.next_action
                            .contains("at least as large as the lower value")
                    );
                }
            }
        }
    }
}

#[test]
fn torque_gap_remains_visible_after_prerequisite_or_earlier_torque_flood() {
    const SEQUENCE: &str = "https://example.invalid/fixtures/document-12#sequence";
    const LATER_PASS: &str = "https://example.invalid/fixtures/document-12#later-pass";
    for earlier_torque_flood in [false, true] {
        let mut evidence = fixture();
        let flooded_fields = json!(vec![json!({}); 128]);
        let affected_step = if earlier_torque_flood {
            let mut later = evidence["steps"][0]["torque"].clone();
            later[0]["passes"][0]["citation"] = json!(LATER_PASS);
            evidence["steps"][1]["torque"] = later;
            evidence["steps"][0]["torque"][0]["conditions"] = flooded_fields;
            1
        } else {
            evidence["prerequisites"] = flooded_fields;
            0
        };
        evidence["steps"][affected_step]["torque"][0]["passes"][0]["max_value"] = Value::Null;
        let review = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        let upper = assert_gap(
            &review,
            &format!("steps[{affected_step}].torque[0].passes[0].max_value"),
            GapKind::Missing,
        );
        assert!(upper.next_action.contains("Confirm the upper value"));
        assert_eq!(
            upper.citation.as_deref(),
            Some(if earlier_torque_flood {
                LATER_PASS
            } else {
                SEQUENCE
            })
        );
        if earlier_torque_flood {
            let earlier = assert_gap(
                &review,
                "steps[0].torque[0].conditions[0].text",
                GapKind::Missing,
            );
            assert_eq!(earlier.citation.as_deref(), Some(SEQUENCE));
        } else {
            assert_gap(&review, "prerequisites[0].text", GapKind::Missing);
        }
        assert_eq!(review.gaps().len(), 129);
        assert_eq!(review.gaps().last().unwrap().field, "procedure");
        assert!(review.complete_record().is_none());
    }
}

#[test]
fn citation_gaps_use_the_nearest_valid_source_and_report_length() {
    const VALUE: &str = "steps[0].torque[0].passes[0].value";
    const CITATION: &str = "steps[0].torque[0].passes[0].citation";
    const SEQUENCE: &str = "https://example.invalid/fixtures/document-12#sequence";
    const STEP: &str = "https://example.invalid/fixtures/document-12#step";
    const PASS: &str = "https://example.invalid/fixtures/document-12#pass";
    let mut evidence = fixture();
    evidence["steps"][0]["instruction"]["citation"] = json!(STEP);
    evidence["steps"][0]["torque"][0]["passes"][0]["value"] = Value::Null;
    for (pass, sequence, expected) in [
        (Some(PASS), Some(SEQUENCE), PASS),
        (None, Some(SEQUENCE), SEQUENCE),
        (Some("invalid"), Some(SEQUENCE), SEQUENCE),
        (Some("invalid"), Some("invalid"), STEP),
    ] {
        evidence["steps"][0]["torque"][0]["passes"][0]["citation"] = json!(pass);
        evidence["steps"][0]["torque"][0]["citation"] = json!(sequence);
        let candidate = candidate(
            evidence.clone(),
            &variant(Some("ENGINE-A")),
            Some("2024-04-15"),
        );
        let gap = assert_gap(&candidate, VALUE, GapKind::Unresolved);
        assert_eq!(gap.citation.as_deref(), Some(expected));
    }
    evidence["steps"][0]["torque"][0]["passes"][0]["citation"] =
        json!(format!("https://example.invalid/{}", "x".repeat(2048)));
    evidence["steps"][0]["instruction"]["citation"] = json!("invalid");
    evidence["steps"][0]["torque"][0]["citation"] = Value::Null;
    let doc = evidence["provenance"]["citation"]
        .as_str()
        .unwrap()
        .to_owned();
    let valid_document = candidate(
        evidence.clone(),
        &variant(Some("ENGINE-A")),
        Some("2024-04-15"),
    );
    let gap = assert_gap(&valid_document, CITATION, GapKind::Invalid);
    assert!(gap.reason.contains("2048-byte limit"));
    assert_eq!(gap.citation.as_deref(), Some(doc.as_str()));
    assert_eq!(
        assert_gap(&valid_document, VALUE, GapKind::Unresolved)
            .citation
            .as_deref(),
        Some(doc.as_str())
    );

    evidence["provenance"]["citation"] = json!("invalid");
    let invalid_document = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_gap(&invalid_document, "provenance.citation", GapKind::Invalid);
    assert_eq!(
        assert_gap(&invalid_document, CITATION, GapKind::Invalid).citation,
        None
    );
    assert_eq!(
        assert_gap(&invalid_document, VALUE, GapKind::Unresolved).citation,
        None
    );
}

#[test]
fn duplicate_production_condition_names_fail_direct_file_decoding() {
    let raw = include_str!("fixtures/provider-procedure.json").replace(
        r#""engine": "ENGINE-A""#,
        r#""engine": "ENGINE-A", "production": {"plant": null, "plant": "Plant-A"}"#,
    );
    let error = serde_json::from_str::<ProviderProcedure>(&raw).unwrap_err();
    assert!(
        error
            .to_string()
            .contains("duplicate production condition name")
    );
}

#[test]
fn declared_count_controls_whether_incomplete_passes_are_inspected() {
    for (declared, extra, missing_value) in [
        (Some(2), true, true),
        (Some(2), true, false),
        (None, false, true),
        (Some(17), false, false),
    ] {
        let mut evidence = fixture();
        let sequence = &mut evidence["steps"][0]["torque"][0];
        sequence["pass_count"] = json!(declared);
        if missing_value {
            sequence["passes"][0]["value"] = Value::Null;
        }
        if extra {
            sequence["passes"].as_array_mut().unwrap().push(json!({}));
        }
        let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        let count = if declared == Some(17) {
            let gap = assert_gap(
                &candidate,
                "steps[0].torque[0].pass_count",
                GapKind::Invalid,
            );
            assert!(gap.reason.contains("16-pass limit"));
            assert!(gap.next_action.contains("manual review"));
            gap
        } else {
            let gap = assert_gap(&candidate, "steps[0].torque[0].passes", GapKind::Unresolved);
            if extra {
                assert!(gap.next_action.contains("which captured passes belong"));
            }
            gap
        };
        assert_eq!(
            count.citation.as_deref(),
            Some("https://example.invalid/fixtures/document-12#sequence")
        );
        if missing_value {
            let value = assert_gap(
                &candidate,
                "steps[0].torque[0].passes[0].value",
                GapKind::Unresolved,
            );
            assert!(value.next_action.contains("measurement value"));
            assert_eq!(value.citation, count.citation);
        }
        assert_eq!(candidate.gaps().len(), if missing_value { 2 } else { 1 });
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn applicability_summary_survives_full_coverage_gap_budget() {
    for (matching_row, expected, kind, reason, action) in [
        (
            true,
            ApplicabilityMatch::Unresolved,
            GapKind::Unresolved,
            "More than one provider variant",
            "overlapping provider variants",
        ),
        (
            false,
            ApplicabilityMatch::Mismatch,
            GapKind::Mismatch,
            "differs from every provider variant (make)",
            "obtain a procedure for the selected vehicle",
        ),
    ] {
        let mut evidence = fixture();
        let mut row = evidence["applicability"][0].clone();
        row["variant"]["production"] = Value::Object(
            (0..128)
                .map(|index| (format!("condition-{index:03}"), Value::Null))
                .collect(),
        );
        if matching_row {
            evidence["applicability"].as_array_mut().unwrap().push(row);
        } else {
            row["make"] = json!("Other Motors");
            evidence["applicability"][0] = row;
        }
        let review = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        assert_eq!(review.applicability(), expected);
        let summary = assert_gap(&review, "applicability", kind);
        assert!(summary.reason.contains(reason));
        assert!(summary.next_action.contains(action));
        assert_eq!(review.gaps().len(), 129);
        let index = usize::from(matching_row);
        assert_gap(
            &review,
            &format!("applicability[{index}].variant.production.condition-000"),
            GapKind::Unresolved,
        );
        let notice = review.gaps().last().unwrap();
        assert_eq!(notice.field, "procedure");
        assert!(notice.reason.contains("Additional coverage gaps"));
        assert!(review.complete_record().is_none());
    }
}

#[test]
fn applicability_mismatch_reason_keeps_a_bounded_sample_of_actual_fields() {
    let mut evidence = fixture();
    let mut selected_facts = std::collections::BTreeMap::new();
    let condition_name = |group, index| format!("{group}-{index:03}-{}", "é".repeat(47));
    let applications = ['b', 'a'].map(|group| {
        let mut row = evidence["applicability"][0].clone();
        row["variant"]["production"] = Value::Object(
            (0..128)
                .map(|index| {
                    let name = condition_name(group, index);
                    selected_facts.insert(
                        name.clone(),
                        Some(ProductionValue::Exact("Selection".into())),
                    );
                    (name, json!("Provider"))
                })
                .collect(),
        );
        row
    });
    let mut selected = variant(Some("ENGINE-A"));
    selected.production = Restriction::Specified(ProductionConditions(selected_facts));
    let mut previous = None;
    for applications in [
        applications.to_vec(),
        applications.into_iter().rev().collect(),
    ] {
        evidence["applicability"] = json!(applications);
        let review = candidate(evidence.clone(), &selected, Some("2024-04-15"));
        assert_eq!(review.applicability(), ApplicabilityMatch::Mismatch);
        let summary = assert_gap(&review, "applicability", GapKind::Mismatch);
        assert!(summary.reason.len() <= 832);
        assert_eq!(summary.reason.matches("variant.production.").count(), 6);
        for index in 0..6 {
            let name = condition_name('a', index);
            assert!(
                summary
                    .reason
                    .contains(&format!("variant.production.{name}"))
            );
        }
        assert!(
            summary
                .reason
                .contains("Additional mismatch fields were omitted.")
        );
        assert_eq!(review.gaps().len(), 1);
        assert!(review.complete_record().is_none());
        if let Some(previous) = previous {
            assert_eq!(summary.reason, previous);
        }
        previous = Some(summary.reason.clone());
    }
}

#[test]
fn lone_possible_row_keeps_actionable_gaps_when_coverage_details_fill_the_budget() {
    let row_citation = "https://example.invalid/fixtures/document-12#possible-variant";
    for (missing_provider, possible_has_many_gaps) in [(false, false), (true, false), (false, true)]
    {
        for possible_index in [0, 1] {
            let mut evidence = fixture();
            let mut possible = evidence["applicability"][0].clone();
            let mut ruled_out = possible.clone();
            ruled_out["make"] = json!("Other Motors");
            let many_gaps = if possible_has_many_gaps {
                &mut possible
            } else {
                &mut ruled_out
            };
            many_gaps["variant"]["production"] = Value::Object(
                (0..128)
                    .map(|index| (format!("condition-{index:03}"), Value::Null))
                    .collect(),
            );
            possible["citation"] = json!(row_citation);
            possible["variant"]["ecu"] = Value::Null;
            let mut selected = variant(Some("ENGINE-A"));
            let action = if missing_provider {
                possible["variant"]["transmission"] = Value::Null;
                "Verify the condition against the provider document."
            } else {
                selected.transmission = Restriction::Unrestricted;
                "Confirm the selected vehicle condition independently of the provider document."
            };
            let mut rows = [possible, ruled_out];
            rows.swap(0, possible_index);
            evidence["applicability"] = json!(rows);
            evidence["steps"][0]["torque"][0]["passes"][0]["max_value"] = Value::Null;
            let review = candidate(evidence, &selected, Some("2024-04-15"));
            assert_eq!(review.applicability(), ApplicabilityMatch::Unresolved);
            let blocker = assert_gap(
                &review,
                &format!("applicability[{possible_index}].variant.transmission"),
                GapKind::Unresolved,
            );
            assert_eq!(blocker.next_action, action);
            assert_eq!(blocker.citation.as_deref(), Some(row_citation));
            let provider_gap = assert_gap(
                &review,
                &format!("applicability[{possible_index}].variant.ecu"),
                GapKind::Unresolved,
            );
            assert_eq!(
                provider_gap.next_action,
                "Verify the condition against the provider document."
            );
            assert_eq!(provider_gap.citation.as_deref(), Some(row_citation));
            let upper = assert_gap(
                &review,
                "steps[0].torque[0].passes[0].max_value",
                GapKind::Missing,
            );
            assert!(upper.next_action.contains("Confirm the upper value"));
            assert_eq!(
                upper.citation.as_deref(),
                Some("https://example.invalid/fixtures/document-12#sequence")
            );
            assert_eq!(review.gaps().len(), 129);
            let omission = review.gaps().last().unwrap();
            assert_eq!(omission.field, "procedure");
            assert!(omission.reason.contains("Additional coverage gaps"));
            assert!(review.complete_record().is_none());
        }
    }
}

#[test]
fn extensive_missing_evidence_has_a_bounded_review_summary() {
    let mut evidence = fixture();
    evidence["title"] = Value::Null;
    evidence["steps"] = json!(vec![json!({}); 32]);
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    assert_gap(&candidate, "title", GapKind::Missing);
    for index in 0..32 {
        assert_gap(
            &candidate,
            &format!("steps[{index}].torque"),
            GapKind::Missing,
        );
    }
    assert_eq!(candidate.gaps().len(), 129);
    assert!(
        candidate
            .gaps()
            .last()
            .unwrap()
            .reason
            .contains("Additional coverage gaps")
    );
    assert!(candidate.complete_record().is_none());
}

#[test]
fn linked_target_citation_has_its_own_length_diagnostic() {
    let mut evidence = fixture();
    let root = "https://example.invalid/fixtures/";
    let at_limit = format!("{root}{}", "x".repeat(2048 - root.len()));
    evidence["links"][0]["target"]["citation"] = json!(at_limit);
    let acceptable = candidate(
        evidence.clone(),
        &variant(Some("ENGINE-A")),
        Some("2024-04-15"),
    );
    assert!(acceptable.complete_record().is_some());
    evidence["links"][0]["target"]["citation"] = json!(format!("{at_limit}x"));
    let overlength = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    let gap = assert_gap(&overlength, "links[0].target.citation", GapKind::Invalid);
    assert!(gap.reason.contains("2048-byte limit"));
    assert_eq!(overlength.gaps().len(), 1);
    assert!(overlength.complete_record().is_none());
}

#[test]
fn missing_linked_document_id_prefers_verified_target_citation() {
    const REFERRING: &str = "https://example.invalid/fixtures/document-12#link";
    const TARGET: &str = "https://example.invalid/fixtures/prerequisite";
    const DOCUMENT: &str = "https://example.invalid/fixtures/document-12";
    for (referring, target, expected, url_gap) in [
        (Some(REFERRING), Some(TARGET), TARGET, None),
        (Some(REFERRING), None, REFERRING, Some(GapKind::Missing)),
        (
            Some(REFERRING),
            Some("invalid"),
            REFERRING,
            Some(GapKind::Invalid),
        ),
        (None, None, DOCUMENT, Some(GapKind::Missing)),
    ] {
        let mut evidence = fixture();
        evidence["links"][0]["citation"] = json!(referring);
        evidence["links"][0]["target"]["citation"] = json!(target);
        evidence["links"][0]["target"]["document_id"] = Value::Null;
        let review = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        let missing = assert_gap(&review, "links[0].target.document_id", GapKind::Missing);
        assert_eq!(missing.citation.as_deref(), Some(expected));
        assert_eq!(review.gaps().len(), if url_gap.is_some() { 2 } else { 1 });
        if let Some(kind) = url_gap {
            let url = assert_gap(&review, "links[0].target.citation", kind);
            assert_eq!(url.citation.as_deref(), Some(expected));
        }
        assert!(review.complete_record().is_none());
    }
}

#[test]
fn provider_and_legacy_summaries_share_text_byte_limits() {
    for (location, field, maximum) in [
        ("/title", "title", 160),
        ("/text", "text", 16_000),
        (
            "/steps/0/instruction/text",
            "steps[0].instruction.text",
            2000,
        ),
    ] {
        let limit = "é".repeat(maximum / 2);
        for (input, gap) in [
            (limit.clone(), None),
            (format!("{limit}x"), Some(GapKind::Invalid)),
            (" ".into(), Some(GapKind::Missing)),
        ] {
            let mut evidence = fixture();
            *evidence.pointer_mut(location).unwrap() = json!(&input);
            let mut summary = EvidenceSummary {
                title: "Fixture".into(),
                text: "Fixture".into(),
                citation: "https://example.invalid/fixture".into(),
                steps: vec!["Fixture step".into()],
            };
            match location {
                "/title" => summary.title = input,
                "/text" => summary.text = input,
                _ => summary.steps[0] = input,
            }
            let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
            assert_eq!(summary.valid(true), gap.is_none(), "{location}");
            if let Some(kind) = gap {
                assert_gap(&candidate, field, kind);
                assert!(candidate.complete_record().is_none());
            } else {
                assert!(candidate.complete_record().unwrap().summary.valid(true));
            }
        }
    }
}

#[test]
fn canonical_json_rejects_complete_positional_arrays_in_place_of_objects() {
    for (location, model, malformed) in [
        (
            "",
            "ProviderProcedure",
            json!([1, {}, [], null, null, [], [], [], [], [], [], []]),
        ),
        (
            "/provenance",
            "Provenance",
            json!(["synthetic-document-12", "rev-B", null, null]),
        ),
        (
            "/applicability/0",
            "VehicleApplicability",
            json!([
                "Example Motors",
                "Model A",
                2024,
                "United States",
                "Car",
                {},
                null,
                null
            ]),
        ),
        (
            "/applicability/0/variant",
            "VehicleVariant",
            json!(["ENGINE-A", "GEARBOX-A", null, null, null, null, null]),
        ),
        (
            "/applicability/0/build_period",
            "BoundRange",
            json!(["2024-02-29", "2024-08-31"]),
        ),
        (
            "/applicability/0/variant/production",
            "production code or a range object",
            json!({"serial": [100, 110]}),
        ),
        (
            "/prerequisites/0",
            "SourcedText",
            json!(["Synthetic prerequisite", null]),
        ),
        (
            "/parts/0",
            "Part",
            json!([{"text": "Fixture part"}, "SYN-1"]),
        ),
        (
            "/steps/1",
            "Step",
            json!(["step-B", {"text": "Synthetic second step"}, [], []]),
        ),
        (
            "/steps/1/instruction",
            "SourcedText",
            json!(["Synthetic second step", null]),
        ),
        (
            "/links/0",
            "SupportLink",
            json!(["procedure", "fixture reference", null, {"document_id":"fixture target"}]),
        ),
        (
            "/links/0/target",
            "LinkTarget",
            json!(["fixture target", "https://example.invalid/fixture"]),
        ),
        (
            "/steps/0/torque/0",
            "TighteningSequence",
            json!([
                "fastener",
                "location",
                "application",
                [],
                "required",
                null,
                0,
                []
            ]),
        ),
        (
            "/steps/0/torque/0/passes/0",
            "TighteningPass",
            json!([1, 11, 12, "newton_metre", "tighten", [], null]),
        ),
    ] {
        let mut evidence = fixture();
        if location.ends_with("/production") {
            evidence["applicability"][0]["variant"]["production"] = malformed;
        } else {
            *evidence.pointer_mut(location).unwrap() = malformed;
        }
        let raw = serde_json::from_str::<ProviderProcedure>(&evidence.to_string()).unwrap_err();
        let value = serde_json::from_value::<ProviderProcedure>(evidence).unwrap_err();
        for error in [raw, value] {
            assert!(error.to_string().contains(model), "{location}: {error}");
        }
    }
}

#[test]
fn canonical_file_byte_limit_accepts_the_boundary_and_rejects_larger_input() {
    let mut raw = include_bytes!("fixtures/provider-procedure.json").to_vec();
    raw.resize(MAX_PROCEDURE_JSON_BYTES, b' ');
    assert!(decode_json(&raw).is_ok());
    raw.push(b' ');
    let error = decode_json(&raw).unwrap_err();
    assert!(error.to_string().contains("524288-byte limit"));
}

#[test]
fn canonical_decode_bounds_steps_sequences_and_passes() {
    for (path, max) in [
        ("/steps", 48),
        ("/steps/0/torque", 8),
        ("/steps/0/torque/0/passes", 16),
    ] {
        let mut evidence = fixture();
        *evidence.pointer_mut(path).unwrap() = json!(vec![json!({}); max]);
        let parsed = decode_json(evidence.to_string().as_bytes()).unwrap();
        if path == "/steps" {
            let reviewed = intake(
                Delivery::ApprovedImportFile,
                source(),
                parsed,
                &scope(),
                &variant(Some("ENGINE-A")),
                Some("2024-04-15"),
            )
            .unwrap();
            assert_gap(&reviewed, "steps", GapKind::Invalid);
            assert_eq!(reviewed.gaps().len(), 1);
        }
        evidence
            .pointer_mut(path)
            .unwrap()
            .as_array_mut()
            .unwrap()
            .push(json!({}));
        let raw = evidence.to_string();
        for error in [
            decode_json(raw.as_bytes()).unwrap_err(),
            serde_json::from_str::<ProviderProcedure>(&raw).unwrap_err(),
        ] {
            assert!(
                error.to_string().contains(&format!("at most {max} items")),
                "{path}: {error}"
            );
        }
    }
}

#[test]
fn direct_typed_intake_validates_excess_torque_sequences_and_passes_before_entries() {
    for (limit, field) in [(8, "steps[0].torque"), (16, "steps[0].torque[0].passes")] {
        let mut procedure: ProviderProcedure = serde_json::from_value(fixture()).unwrap();
        let sequences = procedure.steps.as_mut().unwrap()[0]
            .torque
            .as_mut()
            .unwrap();
        if limit == 8 {
            sequences.resize_with(limit + 1, || serde_json::from_str("{}").unwrap());
        } else {
            sequences[0]
                .passes
                .as_mut()
                .unwrap()
                .resize_with(limit + 1, || serde_json::from_str("{}").unwrap());
        }
        let candidate = intake(
            Delivery::ApprovedImportFile,
            source(),
            procedure,
            &scope(),
            &variant(Some("ENGINE-A")),
            Some("2024-04-15"),
        )
        .unwrap();
        let gap = assert_gap(&candidate, field, GapKind::Invalid);
        assert!(gap.reason.contains(&format!("{limit}-item limit")));
        assert_eq!(candidate.gaps().len(), 1);
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn production_map_limits_hold_for_raw_imports_and_typed_intake() {
    let mut evidence = fixture();
    let values = (0..128)
        .map(|index| (format!("code-{index}"), json!("A")))
        .collect::<serde_json::Map<_, _>>();
    evidence["applicability"][0]["variant"]["production"] = json!(values);
    let production = &evidence["applicability"][0]["variant"]["production"];
    let mut selected = variant(Some("ENGINE-A"));
    selected.production = serde_json::from_value(production.clone()).unwrap();
    let mut typed = decode_json(evidence.to_string().as_bytes()).unwrap();
    let accepted = decode_json(evidence.to_string().as_bytes()).unwrap();
    let valid = intake(
        Delivery::ApprovedImportFile,
        source(),
        accepted,
        &scope(),
        &selected,
        Some("2024-04-15"),
    )
    .unwrap();
    assert!(valid.complete_record().is_some());

    let boundary = production.to_string();
    let before_close = boundary.strip_suffix('}').unwrap();
    for (name, diagnostic) in [
        ("code-127", "duplicate production condition name"),
        ("excess", "at most 128 unique production condition names"),
    ] {
        let extra = format!(r#"{before_close},"{name}":"B"}}"#);
        let raw = evidence.to_string().replacen(&boundary, &extra, 1);
        let error = decode_json(raw.as_bytes()).unwrap_err();
        assert!(error.to_string().contains(diagnostic), "{error}");
    }

    let map = &mut typed.applicability.as_mut().unwrap()[0].variant.production;
    let Restriction::Specified(ProductionConditions(values)) = map else {
        panic!("expected a production map");
    };
    values.insert("excess".into(), Some(ProductionValue::Exact("A".into())));
    let invalid = intake(
        Delivery::ApprovedImportFile,
        source(),
        typed,
        &scope(),
        &selected,
        Some("2024-04-15"),
    )
    .unwrap();
    let gap = assert_gap(
        &invalid,
        "applicability[0].variant.production",
        GapKind::Invalid,
    );
    assert!(gap.reason.contains("128-item limit"));
    assert_eq!(invalid.gaps().len(), 1);
    assert!(invalid.complete_record().is_none());
}

#[test]
fn null_provenance_and_variants_reach_review_like_omission() {
    for (location, field, gaps) in [
        (
            "",
            "provenance",
            &[
                "provenance.document_id",
                "provenance.revision",
                "provenance.citation",
            ][..],
        ),
        (
            "/applicability/0",
            "variant",
            &["applicability[0].variant.engine"],
        ),
    ] {
        for explicit_null in [false, true] {
            let mut evidence = fixture();
            let object = evidence
                .pointer_mut(location)
                .unwrap()
                .as_object_mut()
                .unwrap();
            if explicit_null {
                object.insert(field.into(), Value::Null);
            } else {
                object.remove(field);
            }
            let decoded = decode_json(evidence.to_string().as_bytes()).unwrap();
            let candidate = intake(
                Delivery::ApprovedImportFile,
                source(),
                decoded,
                &scope(),
                &variant(Some("ENGINE-A")),
                Some("2024-04-15"),
            )
            .unwrap();
            let kind = || {
                if field == "provenance" {
                    GapKind::Missing
                } else {
                    GapKind::Unresolved
                }
            };
            for gap in gaps {
                assert_gap(&candidate, gap, kind());
            }
            assert_eq!(candidate.gaps().len(), gaps.len());
            assert!(candidate.complete_record().is_none());
        }
    }
}

#[test]
fn catalog_names_match_case_insensitively_but_variant_codes_are_exact() {
    let mut evidence = fixture();
    let application = &mut evidence["applicability"][0];
    application["make"] = json!("EXAMPLE MOTORS");
    application["model"] = json!("MODEL A");
    application["market"] = json!("UNITED STATES");
    application["type"] = json!("CAR");
    let selected = variant(Some("ENGINE-A"));
    assert!(
        candidate(evidence.clone(), &selected, Some("2024-04-15"))
            .complete_record()
            .is_some()
    );
    evidence["applicability"][0]["variant"]["transmission"] = json!("gearbox-a");
    let wrong_transmission = candidate(evidence, &selected, Some("2024-04-15"));
    assert_eq!(
        wrong_transmission.applicability(),
        ApplicabilityMatch::Mismatch
    );
    assert!(wrong_transmission.complete_record().is_none());
}

#[test]
fn invalid_catalog_values_cannot_exclude_an_otherwise_matching_row() {
    for (field, invalid) in [
        ("make", json!("Example Motors ")),
        ("model", json!("")),
        ("market", json!("é".repeat(41))),
        ("type", json!(" CAR")),
        ("type", json!("Bus")),
    ] {
        let mut evidence = fixture();
        let mut row = evidence["applicability"][0].clone();
        row[field] = invalid;
        evidence["applicability"].as_array_mut().unwrap().push(row);
        let review = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
        assert_eq!(review.applicability(), ApplicabilityMatch::Unresolved);
        let invalid_field = assert_gap(
            &review,
            &format!("applicability[1].{field}"),
            GapKind::Unresolved,
        );
        assert!(invalid_field.next_action.contains("provider document"));
        assert_gap(&review, "applicability", GapKind::Unresolved);
        assert!(review.complete_record().is_none());
    }
}

#[test]
fn invalid_production_names_do_not_expand_review_field_paths() {
    let mut evidence = fixture();
    let name = "x".repeat(101);
    evidence["applicability"][0]["variant"]["production"] = json!({(&name): "Fixture-A"});
    let candidate = candidate(evidence, &variant(Some("ENGINE-A")), Some("2024-04-15"));
    let gap = assert_gap(
        &candidate,
        "applicability[0].variant.production",
        GapKind::Invalid,
    );
    assert!(gap.reason.contains("100 bytes"));
    assert!(
        candidate
            .gaps()
            .iter()
            .all(|gap| !gap.field.contains(&name))
    );
    assert!(candidate.complete_record().is_none());
}
