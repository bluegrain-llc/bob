use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, Delivery, GapKind, Provenance, ProviderProcedure, RegisteredSource,
        ReviewCandidate, VehicleApplicability, VehicleVariant, intake,
    },
};
use serde::Deserialize;
use serde_json::json;

#[derive(Deserialize)]
struct CommercialFixture {
    document_number: String,
    document_revision: String,
    document_link: String,
    original_manufacturer: String,
    fitment: FixtureFitment,
    procedure: ProviderProcedure,
}

#[derive(Deserialize)]
struct FixtureFitment {
    make: String,
    model: String,
    model_year: u16,
    country: String,
    vehicle_type: String,
    engine_code: String,
}

fn candidate(market: &str, engine: &str) -> ReviewCandidate {
    let fixture: CommercialFixture =
        serde_json::from_str(include_str!("fixtures/alldata-commercial.json")).unwrap();
    let mut procedure = fixture.procedure;
    procedure.provenance = Provenance {
        document_id: Some(fixture.document_number),
        revision: Some(fixture.document_revision),
        citation: Some(fixture.document_link),
        original_oem: Some(fixture.original_manufacturer),
    };
    procedure.applicability = Some(vec![VehicleApplicability {
        make: Some(fixture.fitment.make),
        model: Some(fixture.fitment.model),
        year: Some(fixture.fitment.model_year),
        market: Some(fixture.fitment.country),
        kind: Some(fixture.fitment.vehicle_type),
        variant: VehicleVariant {
            engine: Some(fixture.fitment.engine_code),
            ..VehicleVariant::default()
        },
        ..VehicleApplicability::default()
    }]);
    intake(
        Delivery::AuthorizedApiResponse,
        RegisteredSource {
            source_id: "fixture-alldata-commercial".into(),
            source_revision: 7,
        },
        procedure,
        &Scope {
            id: "fixture-wagon".into(),
            year: "2024".into(),
            make: "Example Motors".into(),
            model: "Fixture Wagon".into(),
            kind: "Car".into(),
            market: market.into(),
            context: vec![],
        },
        &VehicleVariant {
            engine: Some(engine.into()),
            ..VehicleVariant::default()
        },
        None,
    )
    .unwrap()
}

#[test]
fn commercial_sample_distinguishes_delivery_source_and_original_oem() {
    let candidate = candidate("United States", "EXAMPLE-A");
    assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());
    let review = serde_json::to_value(&candidate).unwrap();
    assert_eq!(
        review["source"],
        json!({
            "source_id": "fixture-alldata-commercial",
            "source_revision": 7,
        })
    );
    let provenance = json!({
        "document_id": "AD-FIXTURE-27",
        "revision": "fixture-r2",
        "citation": "https://example.invalid/alldata-commercial/AD-FIXTURE-27",
        "original_oem": "Sample Automotive",
    });
    assert_eq!(review["procedure"]["provenance"], provenance);

    let record = candidate.complete_record().unwrap();
    assert_eq!(record.delivery, Delivery::AuthorizedApiResponse);
    assert_eq!(record.vehicle_id, "fixture-wagon");
    assert_eq!(record.source.source_id, "fixture-alldata-commercial");
    assert_eq!(record.source.source_revision, 7);
    assert_eq!(
        serde_json::to_value(&record.procedure.provenance).unwrap(),
        provenance
    );
    assert_eq!(
        record.summary.citation,
        provenance["citation"].as_str().unwrap()
    );
    let fitment = &record.procedure.applicability.as_ref().unwrap()[record.applicability_index];
    assert_eq!(fitment.make.as_deref(), Some("Example Motors"));
    assert_eq!(fitment.model.as_deref(), Some("Fixture Wagon"));
    assert_eq!(fitment.year, Some(2024));
    assert_eq!(fitment.market.as_deref(), Some("United States"));
    assert_eq!(fitment.kind.as_deref(), Some("Car"));
    assert_eq!(fitment.variant.engine.as_deref(), Some("EXAMPLE-A"));
}

#[test]
fn commercial_sample_cannot_complete_for_another_engine_or_market() {
    for (market, engine, differing_field) in [
        ("United States", "EXAMPLE-B", "variant.engine"),
        ("Canada", "EXAMPLE-A", "market"),
    ] {
        let candidate = candidate(market, engine);
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Mismatch);
        assert!(
            candidate.gaps().iter().any(|gap| {
                gap.kind == GapKind::Mismatch && gap.reason.contains(differing_field)
            })
        );
        assert!(candidate.complete_record().is_none());
    }
}
