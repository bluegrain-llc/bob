use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, BuildPeriod, Delivery, GapKind, Provenance, ProviderProcedure,
        RegisteredSource, Restriction, ReviewCandidate, VehicleApplicability, VehicleVariant,
        intake,
    },
};
use serde::Deserialize;
use serde_json::{Value, json};

const CONFIRMED_ENGINE: &str = "FORD-FIXTURE-ENGINE-A";
const FIXTURE: &str = include_str!("fixtures/ford-motorcraft.json");
const MANUAL_CITATION: &str = "https://example.invalid/ford/52";
const FIRST_RANGE_CITATION: &str = "https://example.invalid/ford/52#range-1";
const SECOND_RANGE_CITATION: &str = "https://example.invalid/ford/52#range-2";

#[derive(Deserialize)]
struct MotorcraftFixture {
    workshop_manual_id: String,
    workshop_manual_revision: String,
    workshop_manual_citation: String,
    manufacturer: String,
    fitment: Option<FixtureFitment>,
    production_ranges: Option<Vec<FixtureRange>>,
    procedure: ProviderProcedure,
}

#[derive(Default, Deserialize)]
struct FixtureFitment {
    make: Option<String>,
    model: Option<String>,
    model_year: Option<u16>,
    market: Option<String>,
    vehicle_type: Option<String>,
    engine_code: Option<String>,
}

#[derive(Deserialize)]
struct FixtureRange {
    build_dates: Option<FixtureDateBounds>,
    citation: Option<String>,
}

#[derive(Deserialize)]
struct FixtureDateBounds {
    from: Option<String>,
    through: Option<String>,
}

fn fixture() -> MotorcraftFixture {
    serde_json::from_str(FIXTURE).unwrap()
}

fn fixture_without(object_pointer: &str, field: &str) -> MotorcraftFixture {
    let mut document: Value = serde_json::from_str(FIXTURE).unwrap();
    let object = document
        .pointer_mut(object_pointer)
        .and_then(Value::as_object_mut)
        .unwrap();
    assert!(object.remove(field).is_some(), "{object_pointer}/{field}");
    serde_json::from_value(document).unwrap()
}

fn candidate(
    fixture: MotorcraftFixture,
    confirmed_engine: &str,
    confirmed_build_date: Option<&str>,
) -> ReviewCandidate {
    let mut procedure = fixture.procedure;
    procedure.provenance = Provenance {
        document_id: Some(fixture.workshop_manual_id),
        revision: Some(fixture.workshop_manual_revision),
        citation: Some(fixture.workshop_manual_citation),
        original_oem: Some(fixture.manufacturer),
    };
    let fitment = fixture.fitment.unwrap_or_default();
    procedure.applicability = fixture.production_ranges.map(|ranges| {
        ranges
            .into_iter()
            .map(|range| VehicleApplicability {
                make: fitment.make.clone(),
                model: fitment.model.clone(),
                year: fitment.model_year,
                market: fitment.market.clone(),
                kind: fitment.vehicle_type.clone(),
                variant: VehicleVariant {
                    engine: fitment.engine_code.clone(),
                    ..VehicleVariant::default()
                },
                // The synthetic format requires each range to have both bounds.
                build_period: range.build_dates.map_or(Restriction::Unknown, |dates| {
                    Restriction::Specified(BuildPeriod {
                        from: dates
                            .from
                            .map_or(Restriction::Unknown, Restriction::Specified),
                        through: dates
                            .through
                            .map_or(Restriction::Unknown, Restriction::Specified),
                    })
                }),
                citation: range.citation,
            })
            .collect()
    });
    intake(
        Delivery::ApprovedImportFile,
        RegisteredSource {
            source_id: "fixture-ford-motorcraft".into(),
            source_revision: 6,
        },
        procedure,
        &Scope {
            id: "fixture-ford-utility".into(),
            year: "2024".into(),
            make: "Ford".into(),
            model: "Fixture Utility".into(),
            market: "United States".into(),
            kind: "Car".into(),
            context: vec![],
        },
        &VehicleVariant {
            engine: Some(confirmed_engine.into()),
            ..VehicleVariant::default()
        },
        confirmed_build_date,
    )
    .unwrap()
}

#[test]
fn motorcraft_selects_the_documented_range_at_each_inclusive_boundary() {
    let provenance = json!({
        "document_id": "FORD-FIXTURE-52",
        "revision": "fixture-r3",
        "citation": MANUAL_CITATION,
        "original_oem": "Ford Motor Company",
    });
    for (index, from, through, citation) in [
        (0, "2024-01-01", "2024-03-31", FIRST_RANGE_CITATION),
        (1, "2024-05-01", "2024-07-31", SECOND_RANGE_CITATION),
    ] {
        for date in [from, through] {
            let candidate = candidate(fixture(), CONFIRMED_ENGINE, Some(date));
            assert_eq!(
                candidate.applicability(),
                ApplicabilityMatch::Matched { index },
                "{date}"
            );
            assert!(
                candidate.gaps().is_empty(),
                "{date}: {:?}",
                candidate.gaps()
            );
            let review = serde_json::to_value(&candidate).unwrap();
            assert_eq!(review["procedure"]["provenance"], provenance);
            let record = candidate.complete_record().unwrap();
            assert_eq!(record.applicability_index, index);
            assert_eq!(record.delivery, Delivery::ApprovedImportFile);
            assert_eq!(record.vehicle_id, "fixture-ford-utility");
            assert_eq!(record.source.source_id, "fixture-ford-motorcraft");
            assert_eq!(record.source.source_revision, 6);
            assert_eq!(record.summary.citation, MANUAL_CITATION);
            assert_eq!(
                serde_json::to_value(&record.procedure.provenance).unwrap(),
                provenance
            );
            let fitment = &record.procedure.applicability.as_ref().unwrap()[index];
            assert_eq!(fitment.variant.engine.as_deref(), Some(CONFIRMED_ENGINE));
            assert_eq!(fitment.citation.as_deref(), Some(citation));
            assert_eq!(
                serde_json::to_value(&fitment.build_period).unwrap(),
                json!({
                    "from": from,
                    "through": through,
                })
            );
        }
    }
}

#[test]
fn motorcraft_rejects_dates_outside_the_ranges_and_a_different_engine() {
    for (engine, date, field) in [
        (CONFIRMED_ENGINE, "2023-12-31", "build_period"),
        (CONFIRMED_ENGINE, "2024-04-01", "build_period"),
        (CONFIRMED_ENGINE, "2024-08-01", "build_period"),
        ("FORD-FIXTURE-ENGINE-B", "2024-05-01", "variant.engine"),
    ] {
        let candidate = candidate(fixture(), engine, Some(date));
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Mismatch);
        assert!(
            candidate.gaps().iter().any(|gap| {
                gap.kind == GapKind::Mismatch
                    && gap.field == "applicability"
                    && gap.reason.contains(field)
            }),
            "{engine} {date}: {:?}",
            candidate.gaps()
        );
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn motorcraft_requires_the_selected_build_date() {
    let candidate = candidate(fixture(), CONFIRMED_ENGINE, None);
    assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
    for field in [
        "applicability[0].build_period",
        "applicability[1].build_period",
    ] {
        assert!(
            candidate
                .gaps()
                .iter()
                .any(|gap| { gap.kind == GapKind::Unresolved && gap.field == field }),
            "{field}: {:?}",
            candidate.gaps()
        );
    }
    assert!(candidate.complete_record().is_none());
}

#[test]
fn motorcraft_surfaces_cited_gaps_for_omitted_provider_dates() {
    for (object, field, date, index, citation) in [
        (
            "/production_ranges/0",
            "build_dates",
            "2024-03-31",
            0,
            FIRST_RANGE_CITATION,
        ),
        (
            "/production_ranges/1/build_dates",
            "from",
            "2024-04-01",
            1,
            SECOND_RANGE_CITATION,
        ),
        (
            "/production_ranges/0/build_dates",
            "through",
            "2024-04-01",
            0,
            FIRST_RANGE_CITATION,
        ),
    ] {
        let candidate = candidate(fixture_without(object, field), CONFIRMED_ENGINE, Some(date));
        let expected_field = format!("applicability[{index}].build_period");
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
        assert!(
            candidate.gaps().iter().any(|gap| {
                gap.kind == GapKind::Unresolved
                    && gap.field == expected_field
                    && gap.citation.as_deref() == Some(citation)
            }),
            "{object}/{field}: {:?}",
            candidate.gaps()
        );
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn motorcraft_surfaces_gaps_for_omitted_source_applicability() {
    for (object, field, expected_field, citation) in [
        ("", "production_ranges", "applicability", MANUAL_CITATION),
        (
            "",
            "fitment",
            "applicability[1].make",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "engine_code",
            "applicability[1].variant.engine",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "make",
            "applicability[1].make",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "model",
            "applicability[1].model",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "model_year",
            "applicability[1].year",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "market",
            "applicability[1].market",
            SECOND_RANGE_CITATION,
        ),
        (
            "/fitment",
            "vehicle_type",
            "applicability[1].type",
            SECOND_RANGE_CITATION,
        ),
    ] {
        let candidate = candidate(
            fixture_without(object, field),
            CONFIRMED_ENGINE,
            Some("2024-05-01"),
        );
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Unresolved);
        assert!(
            candidate.gaps().iter().any(|gap| {
                gap.kind == GapKind::Unresolved
                    && gap.field == expected_field
                    && gap.citation.as_deref() == Some(citation)
            }),
            "{object}/{field}: {:?}",
            candidate.gaps()
        );
        assert!(candidate.complete_record().is_none());
    }
}
