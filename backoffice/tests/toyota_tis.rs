use garageaid_backoffice::{
    Scope,
    procedure::{
        ApplicabilityMatch, Delivery, GapKind, Provenance, ProviderProcedure, RegisteredSource,
        ReviewCandidate, VehicleApplicability, VehicleVariant, intake,
    },
};
use serde::Deserialize;
use serde_json::Value;

#[derive(Deserialize)]
struct ToyotaTisFixture {
    document_number: String,
    document_revision: String,
    document_link: String,
    vehicles: Vec<FixtureVehicle>,
    procedure: ProviderProcedure,
}

#[derive(Deserialize)]
struct FixtureVehicle {
    vehicle_code: String,
    market_code: String,
    engine_code: String,
}

impl FixtureVehicle {
    fn applicability(&self) -> VehicleApplicability {
        let (make, model, year) = match self.vehicle_code.as_str() {
            "FIX-TOYOTA-SEDAN" => ("Toyota", "Fixture Sedan", 2024),
            "FIX-LEXUS-COUPE" => ("Lexus", "Fixture Coupe", 2024),
            "FIX-SCION-HATCHBACK" => ("Scion", "Fixture Hatchback", 2016),
            code => panic!("Unknown fixture vehicle code {code}"),
        };
        let market = match self.market_code.as_str() {
            "US" => "United States",
            "CA" => "Canada",
            "MX" => "Mexico",
            code => panic!("Unknown fixture market code {code}"),
        };
        let engine = match self.engine_code.as_str() {
            "SEDAN-A" => Some("FIXTURE-A"),
            "SEDAN-B" => Some("FIXTURE-B"),
            "COUPE-C" => Some("FIXTURE-C"),
            "HATCH-D" => Some("FIXTURE-D"),
            _ => None,
        };
        VehicleApplicability {
            make: Some(make.into()),
            model: Some(model.into()),
            year: Some(year),
            market: Some(market.into()),
            kind: Some("Car".into()),
            variant: VehicleVariant {
                engine: engine.map(str::to_owned),
                ..VehicleVariant::default()
            },
            ..VehicleApplicability::default()
        }
    }
}

fn fixture() -> ToyotaTisFixture {
    serde_json::from_str(include_str!("fixtures/toyota-tis.json")).unwrap()
}

fn scope(id: &str, make: &str, model: &str, year: &str, market: &str) -> Scope {
    Scope {
        id: id.into(),
        year: year.into(),
        make: make.into(),
        model: model.into(),
        kind: "Car".into(),
        market: market.into(),
        context: vec![],
    }
}

fn toyota_scope(id: &str, market: &str) -> Scope {
    scope(id, "Toyota", "Fixture Sedan", "2024", market)
}

fn candidate(
    fixture: ToyotaTisFixture,
    scope: &Scope,
    confirmed_engine: Option<&str>,
) -> ReviewCandidate {
    let mut procedure = fixture.procedure;
    procedure.provenance = Provenance {
        document_id: Some(fixture.document_number),
        revision: Some(fixture.document_revision),
        citation: Some(fixture.document_link),
        original_oem: Some("Toyota".into()),
    };
    procedure.applicability = Some(
        fixture
            .vehicles
            .iter()
            .map(FixtureVehicle::applicability)
            .collect(),
    );
    intake(
        Delivery::ApprovedImportFile,
        RegisteredSource {
            source_id: "toyota".into(),
            source_revision: 1,
        },
        procedure,
        scope,
        &VehicleVariant {
            engine: confirmed_engine.map(str::to_owned),
            ..VehicleVariant::default()
        },
        None,
    )
    .unwrap()
}

#[test]
fn toyota_tis_reader_is_reference_only() {
    let catalog: Value = serde_json::from_str(include_str!("../src/catalog.json")).unwrap();
    let source = &catalog["sources"]["toyota"];
    assert_eq!(source["name"], "Toyota TIS");
    assert_eq!(source["mode"], "Reference only");
    assert_eq!(source["status"], "inactive");
    for permission in [
        "procedure_api",
        "procedure_file",
        "retain_raw",
        "retain_derived",
        "publish",
        "ai",
    ] {
        if let Some(value) = source.get(permission) {
            assert_eq!(value.as_bool(), Some(false), "{permission}");
        }
    }
}

#[test]
fn toyota_tis_intake_keeps_exact_fitment_and_document_identity() {
    let expected_scopes = [
        (
            toyota_scope("toyota-a", "United States"),
            "SEDAN-A",
            "FIXTURE-A",
        ),
        (
            toyota_scope("toyota-b", "United States"),
            "SEDAN-B",
            "FIXTURE-B",
        ),
        (
            scope("lexus", "Lexus", "Fixture Coupe", "2024", "Canada"),
            "COUPE-C",
            "FIXTURE-C",
        ),
        (
            scope("scion", "Scion", "Fixture Hatchback", "2016", "Mexico"),
            "HATCH-D",
            "FIXTURE-D",
        ),
    ];
    for (scope, engine_code, engine) in expected_scopes {
        let document = fixture();
        let index = document
            .vehicles
            .iter()
            .position(|vehicle| vehicle.engine_code == engine_code)
            .unwrap();
        let candidate = candidate(document, &scope, Some(engine));
        assert_eq!(
            candidate.applicability(),
            ApplicabilityMatch::Matched { index }
        );
        assert!(candidate.gaps().is_empty(), "{:?}", candidate.gaps());
        let record = candidate.complete_record().unwrap();
        assert_eq!(record.vehicle_id, scope.id);
        assert_eq!(record.source.source_id, "toyota");
        assert_eq!(record.applicability_index, index);
        let fitment = &record.procedure.applicability.as_ref().unwrap()[record.applicability_index];
        assert_eq!(fitment.variant.engine.as_deref(), Some(engine));
        assert_eq!(fitment.make.as_deref(), Some(scope.make.as_str()));
        assert_eq!(fitment.model.as_deref(), Some(scope.model.as_str()));
        assert_eq!(fitment.year, Some(scope.year.parse().unwrap()));
        assert_eq!(fitment.market.as_deref(), Some(scope.market.as_str()));
        assert_eq!(fitment.kind.as_deref(), Some(scope.kind.as_str()));
        let provenance = &record.procedure.provenance;
        assert_eq!(provenance.document_id.as_deref(), Some("TIS-FIXTURE-17"));
        assert_eq!(provenance.revision.as_deref(), Some("fixture-r3"));
        assert_eq!(
            record.summary.citation,
            "https://example.invalid/toyota-tis/TIS-FIXTURE-17"
        );
        assert_eq!(
            provenance.citation.as_deref(),
            Some(record.summary.citation.as_str())
        );
    }
}

#[test]
fn toyota_tis_intake_rejects_another_engine_or_market() {
    for (market, engine, differing_field) in [
        ("United States", "FIXTURE-X", "variant.engine"),
        ("Canada", "FIXTURE-A", "market"),
    ] {
        let candidate = candidate(fixture(), &toyota_scope("wrong", market), Some(engine));
        assert_eq!(candidate.applicability(), ApplicabilityMatch::Mismatch);
        assert!(
            candidate.gaps().iter().any(|gap| {
                gap.kind == GapKind::Mismatch && gap.reason.contains(differing_field)
            })
        );
        assert!(candidate.complete_record().is_none());
    }
}

#[test]
fn toyota_tis_intake_reports_ambiguous_engines_as_gaps() {
    let scope = toyota_scope("toyota-a", "United States");
    let unconfirmed = candidate(fixture(), &scope, None);
    assert_eq!(unconfirmed.applicability(), ApplicabilityMatch::Unresolved);
    assert!(
        unconfirmed
            .gaps()
            .iter()
            .any(|gap| { gap.kind == GapKind::Unresolved && gap.field == "applicability" })
    );
    assert!(unconfirmed.complete_record().is_none());

    let mut ambiguous = fixture();
    let index = ambiguous
        .vehicles
        .iter()
        .position(|vehicle| vehicle.engine_code == "SEDAN-A")
        .unwrap();
    ambiguous.vehicles[index].engine_code = "SEDAN-A/SEDAN-B".into();
    let field = format!("applicability[{index}].variant.engine");
    let ambiguous = candidate(ambiguous, &scope, Some("FIXTURE-B"));
    assert_eq!(ambiguous.applicability(), ApplicabilityMatch::Unresolved);
    assert!(
        ambiguous
            .gaps()
            .iter()
            .any(|gap| gap.kind == GapKind::Unresolved && gap.field == field)
    );
    assert!(ambiguous.complete_record().is_none());
}
