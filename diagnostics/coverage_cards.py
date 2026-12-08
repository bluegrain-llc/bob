"""Materialize named coverage cards with source and implementation gaps.

The common formula audit is shared by all cards. Repetition across vehicle
years does not establish compatibility or count as new metric definitions.
"""
import argparse
from collections import Counter
from contextlib import closing
import hashlib
import json
import os
from pathlib import Path
import sqlite3

from . import catalog, honda_legacy, honda_suite, oem_cohorts, plan_metrics, standard_core, toyota_catalog, toyota_vehicle, toyota_vin
from . import traverse_recipes, montero_recipes, honda_recipes, ford_recipes, silverado_recipes, toyota_recipes, toyota_legacy_read
from . import module_reads

PLAN_PATH = catalog.PACKAGE / 'coverage-plan.json'
LIMITS = ('Planning/source matrix, not completed vehicle support. EPA rows are retained configuration '
          'inventory, not ECU identities or an exhaustive production census. The same 24 formula audits '
          'are shared across cards. Source-year examples remain separate. Missing or unsupported ECU '
          'capabilities require explicit live outcomes; none is inferred from a model/year or absence '
          'of a capture. Physical validation is deferred to user connections and does not gate preparation. '
          'No vehicle connection, active control, clearing or programming.')

WORKFLOWS = [
    {'id': 'adapter_protocol', 'status': 'partial_implementation',
     'implemented': 'Explicit TCP ELM connection, protocol initialization/detection and bounded read configuration. Android TCP, Classic SPP, named OBDLink CX BLE and prepared FTDI USB serial snapshots save raw replies locally and support authenticated owner upload; simulator-tested, not physically validated.',
     'remaining': 'Additional named BLE/USB profiles, reliable adapter hardware/capability classification and physical validation of the prepared profiles.',
     'evidence': ['elm.py']},
    {'id': 'same_ECU_supported_PIDs', 'status': 'implemented_read_only',
     'implemented': 'Service01 bitmap collection and selected-ECU retained bitmap-chain audit; never union different ECU replies.',
     'remaining': 'Actual selected-ECU observation during later live connection.',
     'evidence': ['elm.py', 'standard_obd.py']},
    {'id': 'VIN_and_ECU_identity', 'status': 'partial_implementation',
     'implemented': 'Owner-scoped native/helper Service09 VIN/CALID/CVN interpretation for reviewed CAN and legacy layouts, full-header counts/sequences and explicit held evidence. Exact historical Toyota CALID source candidates preserve separate claims; online VIN lookup is separate.',
     'remaining': 'Exact installed ECU/engine binding and further source identity bridges remain unestablished; source candidates never select fitment. Legacy checksums and physical acquisition remain unverified.',
     'evidence': ['elm.py', 'standard_identity.py', 'standard-identity-reviews.json', 'vehicle_info.py']},
    {'id': 'stored_DTCs', 'status': 'implemented_read_only', 'read_request': '03',
     'implemented': 'Per-reply CAN count validation and legacy three-slot fragments, raw identifiers, duplicates, malformed/negative/pending replies and compact owner observations.',
     'remaining': 'Selected-ECU live observation. Legacy fragments have no count/sequence completeness proof; checksum remains adapter-dependent.',
     'evidence': ['elm.py', 'decode.py', 'emission_faults.py', 'emission-fault-reviews.json', 'captures.py']},
    {'id': 'pending_DTCs', 'status': 'implemented_read_only', 'read_request': '07',
     'implemented': 'CAN counted lists and legacy pending-fault fragments retain separate ECU/category/negative/no-data states.',
     'remaining': 'Selected-ECU live observation; no reply is unknown rather than a zero-fault report.',
     'evidence': ['elm.py', 'emission_faults.py', 'emission-fault-reviews.json', 'captures.py']},
    {'id': 'permanent_DTCs', 'status': 'partial_implementation', 'read_request': '0A',
     'implemented': 'Read transport and strict CAN counted-list interpretation; source/category/raw/negative states retained.',
     'remaining': 'Legacy Service0A layout is unreviewed. Availability must be observed for the selected ECU, particularly on older cars.',
     'evidence': ['elm.py', 'emission_faults.py', 'emission-fault-reviews.json']},
    {'id': 'freeze_frame', 'status': 'implemented_with_source_review_items',
     'implemented': 'Exact42/PID/frame echo; frame00 cause-DTC, bitmap and 24 pinned core formulas through supplied-response MCP; compact owner captures retain frame/raw/storage state.',
     'remaining': 'Four shared source issues; automated same-ECU/frame/route cause/support/quantity joins, direct native freeze-frame formula execution and manufacturer additional frames require work. Capture presence does not establish stored-frame validity.',
     'evidence': ['elm.py', 'emission_faults.py', 'emission-fault-reviews.json', 'standard_core.py', 'captures.py']},
    {'id': 'MIL_and_readiness', 'status': 'implemented_read_only', 'read_request': '0101',
     'implemented': 'Per-ECU Service01 PID01 MIL/count/spark-or-compression readiness interpretation.',
     'remaining': 'PID41/current-drive-cycle interpretation and live ECU evidence; no inspection eligibility or healthy verdict.',
     'evidence': ['standard_obd.py', 'captures.py']},
    {'id': 'selected_core_measurements', 'status': 'implemented_with_source_review_items',
     'implemented': 'Pinned-source selected Service01 response interpreter and attributed capture-metric binding. Native AI/helper diagnostics.phone_analysis now checks owner/raw/source integrity, reassembles CAN or legacy ATH1 replies and interprets the24 reviewed formulas. Earlier same-address/protocol bitmap chains and unambiguous replies gate selected values; unselected candidates and source-null policies remain visible. Android conditionally acquires all24 quantities from one selected ECU support chain.',
     'remaining': 'Four source-policy/prose review items, exact vehicle/engine/ECU identity and live evidence. Analysis does not initiate reads or infer other module support.',
     'evidence': ['standard_core.py', 'capture_metrics.py']},
]


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def input_path(root, name):
    if name.startswith('repo/'):
        return catalog.PACKAGE.parent / name.removeprefix('repo/')
    if name == 'standard-core-reviews.json':
        return standard_core.REVIEW_PATH
    if name == 'coverage-plan.json':
        return PLAN_PATH
    return root / name if '/' in name or name.endswith('.sqlite3') else catalog.PACKAGE / name


def build(root):
    plan = json.loads(PLAN_PATH.read_bytes())
    formulae, inputs = standard_core.audit(root)
    if {r['request'] for r in formulae} != {r['id'] for r in plan['core_standard_measurements']}:
        raise ValueError('Concrete plan and reviewed standard quantity set disagree')
    inputs.update({'references.sqlite3': sha(root / 'references.sqlite3'),
                   'read-plans.sqlite3': sha(root / 'read-plans.sqlite3'),
                   'coverage-plan.json': sha(PLAN_PATH), 'coverage_cards.py': sha(Path(__file__)),
                   'catalog.py': sha(catalog.PACKAGE / 'catalog.py'),
                   'oem_cohorts.py': sha(catalog.PACKAGE / 'oem_cohorts.py'),
                   'vendor_readers.py': sha(catalog.PACKAGE / 'vendor_readers.py'),
                   'vendor-reader-reviews.json': sha(catalog.PACKAGE / 'vendor-reader-reviews.json'),
                   'elm_parameters.py': sha(catalog.PACKAGE / 'elm_parameters.py'),
                   'elm-parameter-reviews.json': sha(catalog.PACKAGE / 'elm-parameter-reviews.json'),
                   'standard-core-reviews.json': sha(standard_core.REVIEW_PATH)})
    module_functions = module_reads.definitions()
    for path in [module_reads.FUNCTIONS, catalog.PACKAGE / 'module_reads.py',
                 *sorted(module_reads.EVIDENCE.rglob('*'))]:
        if path.is_file():
            inputs['repo/' + path.relative_to(catalog.PACKAGE.parent).as_posix()] = sha(path)
    for name in ('plan_metrics.py', 'oem-measurement-selection.json', 'readiness.py',
                 'catalog-readiness-policy.json', 'commands.py', 'year_filters.py', 'decode.py',
                 'honda_suite.py', 'honda-suite-reviews.json', 'honda_legacy.py', 'honda-legacy-reviews.json',
                 'reader-app-reviews.json', 'sources.json'):
        inputs[name] = sha(catalog.PACKAGE / name)
    for name in ('silverado_recipes.py', 'silverado-configuration-reviews.json', 'gm.py', 'gm_identity.py', 'gm-class2-monitor-reviews.json', 'gm-can-monitor-reviews.json'):
        inputs[name] = sha(catalog.PACKAGE / name)
    inputs['repo/diagnostics/silverado-evidence/manifest.json'] = sha(silverado_recipes.EVIDENCE / 'manifest.json')
    silverado_manifest, _, _ = silverado_recipes.inputs()
    for name, spec in silverado_manifest['files'].items():
        inputs['repo/diagnostics/silverado-evidence/' + name] = spec['sha256']
    for name in ('traverse_recipes.py', 'traverse-reviews.json'):
        inputs[name] = sha(catalog.PACKAGE / name)
    inputs['repo/diagnostics/traverse-evidence/manifest.json'] = sha(traverse_recipes.EVIDENCE / 'manifest.json')
    traverse_manifest, _, _ = traverse_recipes.inputs()
    for name, spec in traverse_manifest['files'].items():
        inputs['repo/diagnostics/traverse-evidence/' + name] = spec['sha256']
    inputs['montero_recipes.py'] = sha(catalog.PACKAGE / 'montero_recipes.py')
    inputs['repo/diagnostics/montero-evidence/manifest.json'] = sha(montero_recipes.EVIDENCE / 'manifest.json')
    montero_manifest, _ = montero_recipes.inputs()
    for name, spec in montero_manifest['files'].items():
        inputs['repo/diagnostics/montero-evidence/' + name] = spec['sha256']
    inputs['honda_recipes.py'] = sha(catalog.PACKAGE / 'honda_recipes.py')
    inputs['repo/diagnostics/honda-evidence/manifest.json'] = sha(honda_recipes.EVIDENCE / 'manifest.json')
    honda_manifest, _ = honda_recipes.inputs()
    for name, spec in honda_manifest['files'].items():
        inputs['repo/diagnostics/honda-evidence/' + name] = spec['sha256']
    for name in ('ford_recipes.py', 'ford-configuration-reviews.json'):
        inputs[name] = sha(catalog.PACKAGE / name)
    inputs['repo/diagnostics/ford-evidence/manifest.json'] = sha(ford_recipes.EVIDENCE / 'manifest.json')
    ford_manifest, _, _ = ford_recipes.inputs()
    for name, spec in ford_manifest['files'].items():
        inputs['repo/diagnostics/ford-evidence/' + name] = spec['sha256']
    for name in ('toyota_catalog.py', 'toyota-catalog-reviews.json', 'toyota_did.py', 'toyota-did-reviews.json',
                 'toyota_vehicle.py', 'toyota-vehicle-reviews.json', 'toyota_vin.py', 'toyota-vin-reviews.json',
                 'toyota_recipes.py', 'toyota_legacy_read.py', 'toyota-legacy-read-reviews.json'):
        inputs[name] = sha(catalog.PACKAGE / name)
    toyota_manifest, _, _ = toyota_recipes.inputs()
    inputs['repo/diagnostics/toyota-checkpoint-evidence/manifest.json'] = sha(toyota_recipes.EVIDENCE / 'manifest.json')
    for name, spec in toyota_manifest['files'].items():
        inputs['repo/diagnostics/toyota-checkpoint-evidence/' + name] = spec['sha256']
    for name in sorted({name for w in WORKFLOWS for name in w['evidence']}):
        inputs[name] = sha(catalog.PACKAGE / name)
    for name in ('android/app/src/main/java/com/bluegrain/garageaid/ObdReader.kt',
                 'android/app/src/main/java/com/bluegrain/garageaid/ObdCaptureStore.kt',
                 'android/app/src/main/java/com/bluegrain/garageaid/ObdSettings.kt',
                 'backend/src/honda_read.rs', 'backend/src/honda_suite_read.rs', 'backend/src/phone_diagnostics.rs', 'backend/src/toyota_did.rs', 'backend/src/toyota_legacy_read.rs',
                 'backend/src/openai_tools.json', 'backend/src/answer_schema.json',
                 'backend/src/conversation.rs', 'backend/src/openai.rs', 'backend/Cargo.toml',
                 'backend/src/core_readings.rs', 'backend/src/elm_capture.rs',
                 'backend/src/phone_analysis.rs', 'backend/src/lib.rs', 'backend/src/toyota_vehicle.rs', 'backend/src/toyota_vin.rs'):
        inputs['repo/' + name] = sha(catalog.PACKAGE.parent / name)
    with closing(sqlite3.connect((root / 'references.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        epa = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind='us_test_vehicle_configuration'")]
        honda_inventory = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind='honda_source_inventory_reference'")]
        reader_claims = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind='reader_app_vehicle_scope_reference' ORDER BY key")]
        toyota_inventory = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind='toyota_catalog_inventory_reference'")]
        legacy_honda_records = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind GLOB 'honda_legacy_*'")]
        vehicle_route_records = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind IN ('toyota_vehicle_route_inventory_reference','toyota_vehicle_route_reference')")]
        vin_records = [json.loads(raw) for raw, in db.execute("SELECT definition FROM records WHERE kind='toyota_vin_inventory_reference'")]
    vin_review = json.loads(toyota_vin.REVIEW_PATH.read_bytes())
    vin_path = root / vin_review['folder'] / vin_review['decision_file']
    vin_prepared = vin_path.exists()
    if vin_prepared:
        expected_vin = list(toyota_vin.records(root))
        if vin_records != expected_vin:
            raise ValueError('Toyota VIN inventory disagrees with retained evidence')
        inputs[vin_review['folder'] + '/' + vin_review['decision_file']] = vin_review['decision_sha256']
    vehicle_route_leads = {}
    vehicle_review = json.loads(toyota_vehicle.REVIEW_PATH.read_bytes())
    if (root / vehicle_review['folder']).exists():
        expected_vehicle_records = list(toyota_vehicle.records(root))
        if (len(vehicle_route_records) != len(expected_vehicle_records)
                or {r['key']:r for r in vehicle_route_records} != {r['key']:r for r in expected_vehicle_records}):
            raise ValueError('Toyota vehicle route facts disagree with retained evidence')
        for name,digest in vehicle_review['additional_hashes'].items():
            inputs[vehicle_review['folder']+'/'+name] = digest
        for example in vehicle_review['selected_examples']:
            key = f'toyota-source-vehicle:{example["region"]}:{example["vehicle_type"]}'
            row = next(r['definition'] for r in expected_vehicle_records if r['key']==key)
            vehicle_route_leads[example['dataset_research_lead']] = {
                'reference':key,'source_example_region':example['region'],'source_example_vehicle_type':example['vehicle_type'],
                'source_name':row['vehicle']['source_name'],'source_connection_entries':row['total_entries'],
                'local_source_lookup_tool':'diagnostic_toyota_vehicle','native_source_lookup_tool':'diagnostics.toyota_vehicle',
                'VIN_source_candidate_research': {'prepared':vin_prepared,'inventory_reference':'toyota-source-vin:inventory' if vin_prepared else None,
                    'MCP_tool':'diagnostic_toyota_vin','native_tool':'diagnostics.toyota_vin','installed_ECU_binding':None,
                    'limits':'VIN11 source candidates only; no check-digit/year/engine validation or observed ECU identity'},
                'vehicle_type_is_model_year':False,'installed_ECU_binding':None,
                'scope':'Selected source example for research, not assigned to this US model/year/engine. Missing/unrecovered route semantics remain held.'}
    toyota_lead = None
    if toyota_inventory:
        if len(toyota_inventory) != 1:
            raise ValueError('Ambiguous Toyota source inventory')
        actual = toyota_catalog.inventory(root)
        if toyota_inventory[0]['definition'] != actual:
            raise ValueError('Toyota source inventory disagrees with retained evidence')
        review = json.loads(toyota_catalog.REVIEW_PATH.read_bytes())
        for name, digest in {**review['hashes'], review['membership_file']: review['membership_sha256']}.items():
            inputs[review['folder'] + '/' + name] = digest
        toyota_lead = {'reference': 'toyota-catalog:inventory',
            'local_layout_query_tool': 'diagnostic_toyota_legacy_signals',
            'model_year_or_engine_binding': 'not_established',
            'source_PID_is_not_a_service_or_request': True,
            'scope': 'Local source layout metadata only; no prepared value or selector is assigned to this vehicle.'}
        runtime_review = json.loads(toyota_legacy_read.REVIEW_PATH.read_bytes())
        runtime_frame = root / review['folder'] / runtime_review['frame_membership_file']
        if runtime_frame.exists():
            runtime = toyota_legacy_read.inventory(root)
            for name, digest in runtime_review['hashes'].items():
                inputs[runtime_review['folder'] + '/' + name] = digest
            inputs[review['folder'] + '/' + runtime_review['frame_membership_file']] = runtime_review['frame_membership_sha256']
            toyota_lead['supplied_P3_P4_read'] = {'reference':'toyota-legacy-runtime:inventory',
                'MCP_tool':'diagnostic_toyota_legacy_read','native_tool':'diagnostics.toyota_legacy_read',
                'source_frame_categories':runtime['source_frame_categories'],'installed_ECU_binding':None,
                'scope':'Exact source frame/entry arithmetic on supplied bytes; checkpoint recipes remain separate from installed engine/ECU joins.'}
        did_review = json.loads((catalog.PACKAGE / 'toyota-did-reviews.json').read_bytes())
        did_membership = root / did_review['folder'] / did_review['membership_file']
        if did_membership.exists():
            for name, digest in {**did_review['additional_hashes'], did_review['membership_file']: did_review['membership_sha256']}.items():
                inputs[did_review['folder'] + '/' + name] = digest
    honda_lead = None
    if honda_inventory:
        if len(honda_inventory) != 1: raise ValueError('Ambiguous Honda source inventory')
        actual = honda_suite.inventory(root)
        if honda_inventory[0]['definition'] != {k: v for k, v in actual.items() if k != 'systems'}:
            raise ValueError('Honda source inventory disagrees with retained evidence')
        review = json.loads(honda_suite.REVIEW_PATH.read_bytes())
        for name, digest in review['hashes'].items():
            inputs[review['folder'] + '/' + name] = digest
        honda_lead = {'reference': 'honda-suite:inventory', 'families': actual['families'],
            'source_wire_selectors': actual['unique_wire_selectors'],
            'model_year_or_engine_binding': 'not_established',
            'HONDA_DIAG_H_engine_is_not_VKWP_body_protocol': True,
            'scope': 'family research lead only; no selector is assigned to this model/year',
            'numeric_supplied_response_tool': 'diagnostic_honda_signal'}
    legacy_honda_lead = None
    legacy_review = json.loads(honda_legacy.REVIEW_PATH.read_bytes())
    if (root / legacy_review['folder']).exists():
        legacy = honda_legacy.inventory(root)
        expected_legacy_records = list(honda_legacy.records(root))
        if (len(legacy_honda_records) != len(expected_legacy_records)
                or {r['key']: r for r in legacy_honda_records} != {r['key']: r for r in expected_legacy_records}):
            raise ValueError('Honda legacy compiled facts disagree with retained evidence')
        for name, digest in legacy_review['hashes'].items():
            inputs[legacy_review['folder'] + '/' + name] = digest
        inputs[legacy_review['folder'] + '/metadata.json'] = sha(root / legacy_review['folder'] / 'metadata.json')
        legacy_honda_lead = {'reference': 'honda-legacy:protocol', 'source_id': legacy_review['source_id'],
            'source_scope_claim': legacy['source_scope_claim'], 'selected_source_channel_definitions': len(legacy['metrics']),
            'private_emulator_bit_claims': len(legacy['emulator_bits']),
            'source_numeric_tool': 'diagnostic_honda_legacy_reply',
            'generic_ELM_vehicle_access_established': False, 'model_year_engine_binding': None,
            'scope': 'Research lead only. Pre2002 author scope does not identify this US2000 configuration; no request or metric is assigned to its installed ECU.'}
    totals, request_counts = Counter(), {}
    with closing(sqlite3.connect((root / 'read-plans.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        for dataset, year, raw in db.execute('SELECT dataset,year,json_extract(plan,\'$.definition.request.cmd\') FROM plans'):
            if dataset not in plan['initial_nameplates']:
                continue
            key = (dataset, year)
            totals[key] += 1
            command = json.loads(raw) if raw is not None else {}
            if isinstance(command, dict) and len(command) == 1:
                request_counts.setdefault(key, Counter()).update([next(k + v for k, v in command.items())])
    source_year_inventory, source_year_hashes = plan_metrics.inventory(
        root, plan['initial_nameplates'], {y for c in plan['cohorts'] for y in c['model_years']})
    inputs.update(source_year_hashes)
    input_digest = hashlib.sha256(json.dumps(inputs, sort_keys=True).encode()).hexdigest()
    oem_inventory = oem_cohorts.inventory(root)
    formula_statuses = Counter(r['preparation_status'] for r in formulae)
    cards, summaries = [], []
    for cohort in plan['cohorts']:
        cohort_rows = 0
        cohort_cards = 0
        for dataset in cohort.get('nameplates', plan['initial_nameplates']):
            for year in cohort['model_years']:
                if year not in plan.get('nameplate_model_years', {}).get(dataset, cohort['model_years']):
                    continue
                cohort_cards += 1
                configurations = []
                for r in epa:
                    d = r['definition']
                    if d.get('priority_dataset') != dataset or d.get('source_fields', {}).get('year') != str(year):
                        continue
                    source = d['source_fields']
                    configurations.append({'EPA_id': source.get('id'), **{k: source.get(k) for k in (
                        'model', 'cylinders', 'displ', 'trany', 'drive', 'fuelType', 'engId', 'eng_dscr')}})
                cohort_rows += len(configurations)
                # Counts are exact source-replayed candidates, never installed
                # ECU claims or generic formula-to-model bindings.
                command_counts = request_counts.get((dataset, year), Counter())
                metrics = [{'request': r['request'], 'name': r['label'], 'unit': r['unit'],
                            'formula_reference': r['key'], 'formula_preparation': r['preparation_status'],
                            'source_issue_ids': r['source_issue_ids'],
                            'recorded_year_read_candidates_for_request': command_counts[r['request']]}
                           for r in formulae]
                card = {'dataset': dataset, 'year': year, 'cohort': cohort['id'], 'plan_id': plan['id'],
                        'status': 'source_and_implementation_matrix_prepared_runtime_support_unknown',
                        'configuration_count': len(configurations), 'configurations': configurations,
                        'configuration_source_url_template': 'https://www.fueleconomy.gov/ws/rest/vehicle/{EPA_id}',
                        'configuration_inventory_status': 'retained_EPA_rows' if configurations else 'source_missing',
                        'installed_engine_ECU_binding': 'not_established',
                        'traverse_configuration_preparation': traverse_recipes.card(dataset, year, configurations),
                        'montero_configuration_preparation': montero_recipes.card(dataset, year, configurations),
                        'honda_configuration_preparation': honda_recipes.card(dataset, year, configurations),
                        'ford_configuration_preparation': ford_recipes.card(dataset, year, configurations),
                        'silverado_configuration_preparation': silverado_recipes.card(dataset, year, configurations),
                        'toyota_configuration_preparation': toyota_recipes.card(dataset, year, configurations),
                        'core_quantity_count': len(metrics), 'core_measurements': metrics,
                        'formula_status_counts': dict(formula_statuses),
                        'formula_audit_is_shared_not_repeated_validation': True,
                        'selected_ECU_support': 'unknown_until_same_ECU_bitmap_and_reply',
                        'protocol_assignment': 'detect_actual_protocol_do_not_infer_from_model_year',
                        'adapter': {'generic_lane': 'ELM-compatible read-only interface supporting actual vehicle protocol',
                                    'possible_classic_protocols': list(range(1, 10)),
                                    'list_is_not_a_claim_vehicle_uses_every_protocol': True,
                                    'phone_acquisition_driver': 'selected_ECU_conditional_core_TCP_SPP_CX_BLE_FTDI_USB_simulator_tested',
                                    'phone_acquisition_limits': 'Explicit user discovery and ECU selection, bounded reads conditional on that complete address support chain; no continuous polling, other USB bridges, arbitrary BLE layouts, OEM routes or physical validation.',
                                    'phone_transport_profiles': [{'id': 'tcp_elm', 'protocols': list(range(1, 10))},
                                                                 {'id': 'classic_spp_elm', 'protocols': list(range(1, 10))},
                                                                 {'id': 'obdlink_cx_fff0', 'protocols': list(range(3, 10)), 'requires': 'FFF1 notify/CCCD and FFF2 acknowledged write'},
                                                                 {'id': 'ftdi_6001', 'vendor_id': '0403', 'product_id': '6001', 'protocols': list(range(1, 10)), 'uart_baud_rates': [115200, 38400, 9600], 'requires': 'one vendor serial interface, full-speed bulk endpoints, user-selected ELM-compatible adapter; bridge ID is not protocol evidence'},
                                                                 {'id': 'ftdi_6015', 'vendor_id': '0403', 'product_id': '6015', 'protocols': list(range(1, 10)), 'uart_baud_rates': [115200, 38400, 9600], 'requires': 'same single-interface FTDI constraints; camera/composite devices excluded'}],
                                    'enhanced_lane': 'Separate source-qualified hardware requirements for raw/multi-bus or newer transports.'},
                        'workflows': WORKFLOWS,
                        'OEM_live_data': oem_cohorts.card(dataset, year, oem_inventory),
                        'reader_source_vehicle_claims': [
                            {'reference': r['key'], 'source_id': r['provenance']['id'],
                             'vehicle_scope': r['definition']['vehicle_scope'],
                             'scope': r['definition']['scope'], 'facts': r['definition']['facts'],
                             'limits': r['definition']['limits'], 'vehicle_verified': False,
                             'status': 'source_claim_not_configuration_or_metric_binding'}
                            for r in reader_claims
                            if r['definition']['vehicle_scope']['dataset'] == dataset
                            and year in r['definition']['vehicle_scope']['model_years']],
                        'honda_source_family_research_lead': honda_lead if dataset.startswith('Honda-') else None,
                        'legacy_honda_reader_research_lead': legacy_honda_lead if dataset.startswith('Honda-') and year == 2000 else None,
                        'toyota_source_family_research_lead': toyota_lead if dataset.startswith('Toyota-') and year in (2000, 2005) else None,
                        'toyota_vehicle_route_research_lead': vehicle_route_leads.get(dataset) if year in (2000,2005) else None,
                        'source_replayed_OEM_data': source_year_inventory[dataset, year],
                        'additional_modules': [{'module': m, 'status': 'configuration_specific_source_and_transport_audit_required',
                                                'standard_emissions_does_not_establish_module_support': True}
                                               for m in plan['additional_modules']],
                        'named_module_function_cards': {
                            'MCP_tool': 'diagnostic_module_reads', 'native_tool': 'diagnostics.module_reads',
                            'reference_keys': ['named-module:' + m for m in module_reads.MODULES],
                            'source_examples_for_exact_dataset_year': [r['id'] for r in module_functions['operations']
                                if r['dataset'] == dataset and r['source_year'] == year],
                            'source_identity_years_are_not_assigned': True,
                            'installed_configuration_binding': None,
                            'scope': 'Separate named source cards. No identity/DTC/metric join or adjacent-year/whole-make fitment follows.'},
                        'existing_OBDb_source_year_read_candidates': totals[(dataset, year)],
                        'physical_validation_required_for_preparation': False,
                        'percentage_target': None, 'healthy_assessment': None,
                        'build_input_digest': input_digest, 'limits': LIMITS}
                cards.append(card)
        summaries.append({'cohort': cohort['id'], 'cards': cohort_cards,
                          'EPA_configuration_rows': cohort_rows})
    report = {'status': 'named_source_matrices_prepared_not_vehicle_support', 'plan_id': plan['id'],
              'card_count': len(cards), 'cohorts': summaries,
              'shared_standard_formula_count': len(formulae), 'shared_formula_statuses': dict(formula_statuses),
              'shared_arithmetic_probe_count': sum(r['cross_source_arithmetic']['synthetic_probe_count'] for r in formulae),
              'workflow_statuses': dict(Counter(w['status'] for w in WORKFLOWS)),
              'OEM_live_data_inventory': {
                  'older_cards_with_conditional_references': sum(c['cohort'] == 'older-first' and bool(c['OEM_live_data']['candidate_count']) for c in cards),
                  'older_card_reference_appearances': sum(c['OEM_live_data']['candidate_count'] for c in cards if c['cohort'] == 'older-first'),
                  'unique_referenced_recipes': len({r['reference'] for c in cards for g in c['OEM_live_data']['groups'] for r in g['references']}),
                  'is_configuration_fitment_or_completion_measure': False},
              'source_replayed_OEM_inventory': {
                  'enhanced_metric_year_candidates': sum(c['source_replayed_OEM_data']['enhanced_source_year_candidate_count'] for c in cards),
                  'prepared_data_candidates': sum(c['source_replayed_OEM_data']['prepared_data_candidate_count'] for c in cards),
                  'selected_temperature_metric_year_candidates': sum(len(c['source_replayed_OEM_data']['selected_transmission_temperature']) for c in cards),
                  'cards_with_selected_temperature_candidates': sum(bool(c['source_replayed_OEM_data']['selected_transmission_temperature']) for c in cards),
                  'is_configuration_fitment_or_completion_measure': False},
              'percentage_target': None, 'physical_validation_required_for_preparation': False,
              'input_sha256': inputs, 'input_digest': input_digest, 'limits': LIMITS}
    # A complete database is published only if none of its reviewed inputs changed.
    for name, digest in inputs.items():
        path = input_path(root, name)
        if sha(path) != digest:
            raise ValueError('Coverage matrix input changed while building: ' + name)
    temporary = root / 'coverage-cards.build.sqlite3'
    temporary.unlink(missing_ok=True)
    with closing(sqlite3.connect(temporary)) as db, db:
        db.executescript('CREATE TABLE cards(dataset TEXT,year INTEGER,card TEXT,search_text TEXT,PRIMARY KEY(dataset,year));'
                         'CREATE TABLE metadata(summary TEXT);')
        for card in cards:
            text = json.dumps(card, ensure_ascii=False)
            db.execute('INSERT INTO cards VALUES(?,?,?,?)', (card['dataset'], card['year'], text, text))
        db.execute('INSERT INTO metadata VALUES(?)', (json.dumps(report),))
    os.replace(temporary, root / 'coverage-cards.sqlite3')
    catalog.save(root / 'coverage-card-summary.json', report)
    return report


def query(root, dataset, year):
    plan = json.loads(PLAN_PATH.read_bytes())
    if dataset not in plan['initial_nameplates'] or type(year) is not int or not 2000 <= year <= 2026:
        raise ValueError('Expected a named initial vehicle and model year')
    with closing(sqlite3.connect((root / 'coverage-cards.sqlite3').resolve().as_uri() + '?mode=ro', uri=True)) as db:
        row = db.execute('SELECT card FROM cards WHERE dataset=? AND year=?', (dataset, year)).fetchone()
    return json.loads(row[0]) if row else None


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=Path, default=catalog.DEFAULT_ROOT)
    sub = parser.add_subparsers(dest='operation', required=True)
    sub.add_parser('build')
    find = sub.add_parser('query')
    find.add_argument('dataset')
    find.add_argument('year', type=int)
    args = parser.parse_args()
    print(json.dumps(build(args.root) if args.operation == 'build' else query(args.root, args.dataset, args.year), indent=2))
