# Retained diagnostics and observation history

[Issue #47](https://github.com/bluegrain-llc/bob/issues/47) connects the native
identity, freeze-frame, fault/readiness and reviewed-history workflows. This
walkthrough describes the implementation present after
[PR #78](https://github.com/bluegrain-llc/bob/pull/78),
[PR #79](https://github.com/bluegrain-llc/bob/pull/79),
[PR #81](https://github.com/bluegrain-llc/bob/pull/81) and
[PR #83](https://github.com/bluegrain-llc/bob/pull/83). Their issue states alone
are not the evidence: the source paths, observable results and executable checks
below establish the completion boundary.

## Follow one owner's evidence

1. Retain and explicitly upload a capture using the
   [native acquisition workflow](obd-acquisition.md). Upload returns its capture
   SHA and an immutable `raw_pending_decode` receipt. A saved raw reply is evidence,
   not a decoded measurement. Supplied car, protocol, adapter and ECU labels are
   unverified claims. Never combine different registered cars because their
   model/year labels match.
2. In a regular dialog, ask the helper to find your saved phone captures, inspect
   one exact capture and explain an exact event. AI and the authenticated
   `/v1/tools` helper share `diagnostics.query(operation="phone_captures", ...)`
   and `diagnostics.phone_analysis(capture_id,event_index,message_offset)`.
   Event indexes are zero-based; start at offset 0 and follow
   `next_message_offset` for later pages. Neither analysis nor lookup sends a
   vehicle command. Owner identity comes from authentication, never tool arguments.
3. Check the service-specific evidence in the table below. A numerical
   `interpretation.value` is a candidate. Only `selected_value` is selected by
   that analyzer; null is never a replacement zero. Preserve units, review issues,
   source hashes, raw payloads, full ECU addresses and reported protocol. A source
   encoding range is not a healthy range. Discovery-only captures can have no
   event to analyze; retain their setup trace and use a problem report instead.
4. Open **OBD-II adapters → Review problem reports**, submit a private report for
   the saved capture, and open **Reviewed analysis history**. Select the event,
   reply page and exact reported ECU, inspect the complete JSON review, then
   explicitly confirm **I agree — save this reviewed revision privately**.
   Leaving ECU blank retains no selected numerical values. The exact review SHA
   and separate origin/outcome/note go to the server; AI cannot grant consent or
   perform the save. This creates a derived revision without changing the raw receipt.
5. Use **Look up saved revisions** and **Inspect / export revision**. Reanalyzing
   and saving appends a parent-linked revision. A stale parent or changed review
   conflicts; review again. After an uncertain response, **Retry exact save**
   reuses the stored ID and content. No pending save is automatically replayed.
   Unreadable local pending records remain retained with explicit recovery controls.
6. From a revision's private export, **Append a later outcome / correction**.
   Its explicit consent links the claim to that revision, capture and review SHA.
   Later corrections and historical lookup work without current decoder sources,
   while still checking saved record/raw integrity. `live_user_connection`,
   `simulator` and `unknown` are origin claims; a reported “worked” outcome never
   becomes trusted physical evidence. Private exports include identifiers and raw
   replies; the separate share action requires explicit user interaction.

## Observable behavior and implementation evidence

| Requirement | Inspect in the result | Native implementation and source review |
| --- | --- | --- |
| [#37 identity](obd-standard-identity.md) | `standard_identity` groups retain Service09 InfoTypes01–06, full CAN IDs/legacy headers, counts, sequences, partial/malformed states and raw fields. VIN syntax/check digit, CALID, CVN and firmware fingerprints stay distinct. Shared/conflicting identifiers remain unresolved. Historical Toyota CALID matches are candidates only, with independent model/year claims. | [standard_identity.rs](../backend/src/standard_identity.rs), [standard-identity-reviews.json](../diagnostics/standard-identity-reviews.json), [toyota-calibration-reviews.json](../diagnostics/toyota-calibration-reviews.json). The owner-scoped Python helper is `diagnostic_capture_identity`; it is distinct from native `/v1/tools`. |
| [#38 freeze-frame](../diagnostics/README.md#classic-emissions-faults-and-freeze-frames) | Original Service02 PID/frame payload, `cause`, `support`, `frame_storage_status`, source/review issues and arithmetic alternatives. Frame00 quantities use the 24 reviewed formulas. Selection requires one earlier stored-frame cause and ordered Service02 support chain from the same full ECU/protocol/frame. Missing, future, duplicate, cross-ECU and manufacturer-frame context cannot select a quantity. | [freeze_frame.rs](../backend/src/freeze_frame.rs), [core_readings.rs](../backend/src/core_readings.rs), [emission-fault-reviews.json](../diagnostics/emission-fault-reviews.json), [standard-core-reviews.json](../diagnostics/standard-core-reviews.json). |
| [#39 faults/readiness](obd-fault-readiness.md) | Per-reply Service03/07/0A categories and exact CAN counts; legacy fragments/unchecked checksums and unreviewed legacy0A remain explicit. PID01 preserves MIL/count, spark/compression layout, unsupported/incomplete/complete monitor states and separate earlier same-address/protocol support. No-data, pending and incomplete streams establish no zero-fault, health or inspection verdict. | [faults_readiness.rs](../backend/src/faults_readiness.rs), [readiness-reviews.json](../diagnostics/readiness-reviews.json), shared retained layout review above. |
| [#40 history](obd-observations.md) | `review.selection`, raw SHA, decoder/source fingerprints, full `analysis`, `numerical_candidates`, `selected_values` and `support_evidence`; separate `user_claims`, empty `trusted_outcomes` and `physical_validation=false`. Earlier reviews/raw receipts remain immutable; later outcomes append. | [obd_observations.rs](../backend/src/obd_observations.rs), [phone_analysis.rs](../backend/src/phone_analysis.rs), [phone UI](../android/app/src/main/java/com/bluegrain/garageaid/ui/phone/ObdObservations.kt), [tablet UI](../android/app/src/main/java/com/bluegrain/garageaid/ui/tablet/ObdObservations.kt). |

The saved full analysis retains identity and fault/readiness records as well as
numerical observations. A revision selects one event/page; it is not a complete
vehicle scan. AI history lookup uses read-only
`diagnostics.query(operation="obd_observations",query="",dataset="",year="")`.
An exact capture SHA lists its revisions; an exact revision UUID returns the
saved interpretation, checked raw evidence and later claims. These tools expose
retained evidence; automated tests use deterministic model stand-ins and do not
prove a live model's every explanation. The
[HTTP interface](obd-observations.md) exposes review/save/history/private export
and later outcomes. The separate [problem-report workflow](obd-problem-reports.md)
also preserves discovery-only and interrupted evidence and scoped feedback.

## Source preparation is specific to each analyzer

Keep shared sources in `GARAGEAID_DIAGNOSTICS_ROOT` and owner captures/reports in
`GARAGEAID_DIAGNOSTICS_DATA_ROOT`; see [storage and migration](vehicle-provisioning.md).
Use the exact originals, licenses, provenance and hashes named by each compiled
review. Merely creating a directory or downloading a database does not satisfy
those prerequisites. Missing or changed required evidence makes a new analysis
unavailable while keeping its raw capture. Historical reviews do not require
current source files; corrupt saved records or raw captures still fail closed.

| Analyzer | Full retained evidence | Licensed public priority pack boundary |
| --- | --- | --- |
| Service01 core quantities | Pinned OBDb/python-OBD files/licenses, SAEJ1979 provenance and matching compiled catalog definitions. | Selected standard-core evidence is included. |
| Service09 identity | Pinned Scapy/python-OBD originals/licenses. Toyota historical CALID enrichment additionally checks its original bulletin. | Identity decoding is supported with licensed files; the optional copyrighted Toyota PDF is absent, so enrichment can be explicitly held. |
| PID01 readiness | The three python-OBD files/license pinned in `readiness-reviews.json`. | These prerequisites execute successfully. |
| Service02 and Service03/07/0A | Every retained layout file/license in `emission-fault-reviews.json`, including the external SAE APR2002 PDF. Selected Service02 quantities additionally require the core formula/provenance/catalog evidence. | The external PDF and some layout inputs are absent. Unavailable analysis is expected and tested; this is not a successful decode. |

[The release guide](obd-priority-release.md) describes public pack rebuilding and
verification. A public pack is not the full retained research catalog. Do not
redistribute external SAE/OEM PDFs or proprietary catalogs to make a test pass.
Reproducible source-pack expansion is [#41](https://github.com/bluegrain-llc/bob/issues/41).
Exact installed engine/transmission/controller-to-metric bindings remain separate
open work in [the vehicle preparation audit](obd-vehicle-preparation.md); retained
identity candidates and generated arithmetic do not establish that fitment.

## Run the preparation verification

From the repository root, install the fixture dependency and run the generated
suite and default native suite:

```sh
python3 -m venv .venv-diagnostics
. .venv-diagnostics/bin/activate
python -m pip install -r diagnostics/requirements-data.txt
python -m unittest discover -s diagnostics -p 'test_*.py'
cargo test --locked --manifest-path backend/Cargo.toml
```

These suites include generated wire/formula, owner/raw/source-integrity,
ambiguity, null/status and persistence/retry checks. Default-ignored source tests
are not passes. For the following explicit source checks, prepare the full
retained sources separately under their existing access/redistribution terms;
set an absolute path to that catalog and to a verified extracted public pack.
The tests create their own temporary fixtures before source corruption checks.
Use a dedicated temporary directory and Cargo target if sharing a workspace.

```sh
export GARAGEAID_TEST_CATALOG=/absolute/path/to/full-retained-obd-catalog
export GARAGEAID_TEST_PUBLIC_CATALOG=/absolute/path/to/extracted/public/catalog
cargo test --locked --manifest-path backend/Cargo.toml --lib retained_sources_authenticated_native_and_helper_identity -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --lib retained_freeze_sources_owner_hash_and_python_parity -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --test pipeline freeze_frame_authenticated_ai_and_helper_preserve_context_and_integrity -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --test pipeline fault_readiness_authenticated_ai_and_helper_preserve_context_and_integrity -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --lib source_changes_require_fresh_review_and_leave_historical_export_intact -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --test pipeline reviewed_positive_quantity_retains_sources_selections_and_history_after_source_changes -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --lib public_pack_without_external_layout_sources_fails_closed -- --ignored
cargo test --locked --manifest-path backend/Cargo.toml --lib public_pack_fault_sources_fail_closed_while_readiness_sources_execute -- --ignored
GARAGEAID_TEST_CATALOG="$GARAGEAID_TEST_PUBLIC_CATALOG" cargo test --locked --manifest-path backend/Cargo.toml --lib retained_sources_authenticated_native_and_helper_identity -- --ignored
```

The retained freeze test compares 77 cases across the 24 formulas and nine
classic protocols. The fault/readiness authenticated test compares 207 generated
parser/semantic cases through actual owner-authenticated HTTP; its model
stand-in also traverses the AI path. Identity's retained test exercises native
and Python owner-scoped tools on the same source vectors. The populated history
HTTP test distinguishes two numerical candidates from one selected 1726 rpm
value, rejects changed sources, preserves the historical export, appends a
source-independent correction and then a fresh reanalysis. Other default tests
cover authorization, denied consent, conflicting retries, concurrent/stale
parents, corrupt evidence and immutable receipts. See
[pipeline.rs](../backend/tests/pipeline.rs) and the implementation test modules.

For the phone, [observation storage tests](../android/app/src/test/java/com/bluegrain/garageaid/ObdReportTest.kt)
exercise the production pending-request helper, including unreadable recovery.
Run `android/gradlew -p android testDebugUnitTest` with the documented
[Android build prerequisites](../README.md#build-and-install).
JVM tests and APK construction do not execute Compose interactions or physical
hardware. The walkthrough above provides the later manual interaction path.
Physical validation comes from consented live connections and problem reports;
it is not a prerequisite for generated/source preparation, and no retired
percentage target measures this epic's completion.
