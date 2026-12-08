from contextlib import closing, contextmanager
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, coverage_cards, mcp, standard_core


@contextmanager
def standard_fixture(root):
    """Generated evidence exercises contracts; no upstream program is executed."""
    review = deepcopy(standard_core.REVIEW)
    commands = [{'cmd': {}, 'signals': []} for _ in range(80)]
    source_lines = [''] * 160
    for row in review['metrics']:
        rule = row['reference_arithmetic']
        fmt = {'len': row['byte_width'] * 8, 'mul': rule['mul'], 'div': rule['div'],
               'add': rule['add'], 'unit': row['expected_source_unit']}
        if row['id'] == '010C': fmt['nullmax'] = 16383.5
        if row['id'] == '010D': fmt['nullmax'] = 255
        if row['id'] == '012F': fmt['nullmin'] = 0
        ci = int(row['pointer'].split('/')[2])
        signals = [{'id': row['signal_id'], 'fmt': fmt}]
        if row['id'] in ('0108', '0109'):
            signals.append({'id': 'UNSELECTED_OTHER_BANK', 'fmt': dict(fmt, bix=8)})
        commands[ci] = {'hdr': '7E0', 'rax': '7E8', 'cmd': {'01': row['id'][2:]}, 'signals': signals}
        c = row['python_command']
        source_lines[c['line'] - 1] = f'OBDCommand({c["name"]!r}, "generated", {row["id"].encode()!r}, {c["response_bytes"]}, {c["decoder"]}, 0, True)'
    data = json.dumps({'commands': commands}).encode()
    pyfiles = {'LICENSE': b'Generated license fixture', 'obd/commands.py': '\n'.join(source_lines).encode(),
               'obd/decoders.py': b'# Generated, never imported', 'obd/UnitsAndScaling.py': b'# Generated, never imported'}
    license_data = b'Generated CC test license'
    review['sources']['obdb']['hashes'] = {'default.json': hashlib.sha256(data).hexdigest(), 'LICENSE': hashlib.sha256(license_data).hexdigest()}
    review['sources']['python_obd']['hashes'] = {k: hashlib.sha256(v).hexdigest() for k, v in pyfiles.items()}
    folder = root / 'sources/SAEJ1979'
    catalog.save(folder / 'default.json', data)
    catalog.save(folder / 'LICENSE', license_data)
    meta = {'id': 'obdb:SAEJ1979', 'dataset': 'SAEJ1979', 'provider': 'generated',
            'commit': review['sources']['obdb']['commit'], 'license': 'CC-BY-SA-4.0',
            'license_url': 'https://example.invalid/license', 'url': 'https://example.invalid/standard',
            'hashes': review['sources']['obdb']['hashes'], 'commands': len(commands),
            'signals': sum(len(c['signals']) for c in commands)}
    catalog.save(folder / 'provenance.json', meta)
    for name, payload in pyfiles.items():
        catalog.save(root / 'references/brendan-w--python-OBD' / name, payload)
    review_path = root / 'test-review.json'
    catalog.save(review_path, review)
    catalog.build(root)
    with patch.object(standard_core, 'REVIEW', review), patch.object(standard_core, 'REVIEW_PATH', review_path):
        yield review


def card_fixture(root):
    rows = list(standard_core.records(root))
    for dataset, year, identifier in [('Ford-F-150', '2000', '100'), ('Toyota-Camry', '2005', '200'),
                                      ('Ford-F-150', '2001', '300')]:
        rows.append({'kind': 'us_test_vehicle_configuration', 'scope': dataset, 'key': identifier,
                     'definition': {'priority_dataset': dataset, 'source_fields': {'id': identifier,
                       'year': year, 'model': 'Generated configuration', 'displ': '2.0',
                       'cylinders': '4', 'trany': 'Unknown test transmission', 'drive': '', 'engId': '0'}},
                     'provenance': {'url': 'https://example.invalid/' + identifier}})
    with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
        db.execute('CREATE TABLE records(kind TEXT,scope TEXT,key TEXT,definition TEXT,search_text TEXT)')
        for r in rows:
            raw = json.dumps(r)
            db.execute('INSERT INTO records VALUES(?,?,?,?,?)', (r['kind'], r['scope'], r['key'], raw, raw))
    with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
        db.execute('CREATE TABLE plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,search_text TEXT,plan TEXT)')
        p = {'dataset': 'Toyota-Camry', 'year': 2005, 'definition': {'dataset': 'SAEJ1979', 'request': {'cmd': {'01': '0C'}}}}
        db.execute('INSERT INTO plans VALUES(?,?,?,?,?,?)', ('Toyota-Camry', 2005, 'RPM', '7E0.010C', 'RPM', json.dumps(p)))


class StandardCoreTests(unittest.TestCase):
    def test_all_24_arithmetic_audits_preserve_four_independent_source_issues(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                rows, hashes = standard_core.audit(root)
                self.assertEqual(len(rows), 24)
                self.assertEqual(len({r['request'] for r in rows}), 24)
                self.assertEqual(sum(r['preparation_status'] == 'needs_source_review' for r in rows), 4)
                self.assertTrue(all(r['source_template_addresses_are_vehicle_binding'] is False for r in rows))
                self.assertEqual(len(hashes), 7)
                self.assertEqual(len(list(standard_core.records(root))), 28)

    def test_supplied_values_use_source_policy_without_replacing_disputed_edges(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                self.assertEqual(standard_core.inspect(root, '010C', '410C1AF8')['value'], 1726)
                self.assertEqual(standard_core.inspect(root, '0105', '41057B')['value'], 83)
                for request, payload, alternative in [('012F', '412F00', 0), ('010D', '410DFF', 255),
                                                       ('010C', '410CFFFF', 16383.75)]:
                    r = standard_core.inspect(root, request, payload)
                    self.assertIsNone(r['value'])
                    self.assertEqual(r['reference_arithmetic_alternative'], alternative)
                    self.assertFalse(r['alternative_is_selected_value'])
                    self.assertTrue(r['source_review_required'])
                    self.assertIsNone(r['healthy_assessment'])
                timing = standard_core.inspect(root, '010E', '410E80')
                self.assertEqual(timing['value'], 0)
                self.assertIn('standard-timing-direction-prose', timing['source_issue_ids'])

    def test_other_bank_byte_is_retained_but_never_used_for_selected_bank(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                d = standard_core.inspect(root, '0108', '410880FF')
                self.assertEqual(d['value'], 0)
                self.assertEqual(d['remaining_data_hex'], 'FF')
                for request, payload in [('0105', '410580FF'), ('010C', '410C01'), ('0108', '410880FFFF')]:
                    with self.assertRaises(ValueError): standard_core.inspect(root, request, payload)

    def test_echo_framing_negative_and_request_scope_are_explicit(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                d = standard_core.inspect(root, '0105', '7F0112')
                self.assertEqual(d['status'], 'negative_response')
                self.assertIsNone(d['value'])
                for request, payload in [('0105', '41067B'), ('0105', '0341057B'), ('0105', '7F0212'),
                                         ('0105', '7F01'), ('0205', '4205007B'), ('0101', '410100000000')]:
                    with self.assertRaises(ValueError): standard_core.inspect(root, request, payload)

    def test_source_license_and_compiled_row_changes_fail_before_decoding(self):
        for target in ('source', 'license', 'cache', 'metadata'):
            with self.subTest(target=target), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                with standard_fixture(root):
                    if target in ('source', 'license'):
                        p = root / 'sources/SAEJ1979' / ('default.json' if target == 'source' else 'LICENSE')
                        p.write_bytes(p.read_bytes() + b'changed')
                    elif target == 'cache':
                        with closing(sqlite3.connect(root / 'catalog.sqlite3')) as db, db:
                            db.execute("UPDATE definitions SET definition='{}' WHERE signal_id='ECT'")
                    else:
                        p = root / 'sources/SAEJ1979/provenance.json'
                        d = json.loads(p.read_text());d['commit'] = 'f' * 40;catalog.save(p, d)
                    with self.assertRaises(ValueError): standard_core.inspect(root, '0105', '41057B')

    def test_reviewed_command_layout_and_arithmetic_cannot_be_promoted_by_a_hash_alone(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root) as review:
                selected = next(r for r in review['metrics'] if r['id'] == '0105')
                selected['reference_arithmetic']['add'] = -41
                catalog.save(standard_core.REVIEW_PATH, review)
                with self.assertRaisesRegex(ValueError, 'arithmetic'):
                    standard_core.audit(root)


class CoverageCardTests(unittest.TestCase):
    def test_legacy_honda_source_lead_does_not_assign_requests_to_US_year_cards(self):
        from diagnostics import honda_legacy
        from diagnostics.test_honda_legacy import fixture
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root), fixture(root):
                card_fixture(root)
                records = list(honda_legacy.records(root))
                with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
                    for row in records:
                        raw = json.dumps(row)
                        db.execute('INSERT INTO records VALUES(?,?,?,?,?)', (row['kind'],row['scope'],row['key'],raw,raw))
                coverage_cards.build(root)
                with closing(sqlite3.connect(root / 'coverage-cards.sqlite3')) as db:
                    cards = [json.loads(raw) for raw, in db.execute('SELECT card FROM cards')]
                leads = [c for c in cards if c['legacy_honda_reader_research_lead']]
                self.assertEqual({(c['dataset'],c['year']) for c in leads}, {('Honda-Civic',2000),('Honda-CR-V',2000)})
                for card in leads:
                    self.assertEqual(card['installed_engine_ECU_binding'], 'not_established')
                    self.assertIsNone(card['legacy_honda_reader_research_lead']['model_year_engine_binding'])
                    self.assertFalse(card['legacy_honda_reader_research_lead']['generic_ELM_vehicle_access_established'])
                with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
                    db.execute("DELETE FROM records WHERE key='honda-legacy:protocol'")
                with self.assertRaisesRegex(ValueError, 'compiled facts'):
                    coverage_cards.build(root)

    def test_named_years_and_configuration_rows_do_not_imply_all_year_or_ECU_support(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root)
                with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
                    for dataset, year, market in [('Toyota-Corolla', 2005, 'unspecified'),
                                                  ('Toyota-Corolla', 2000, 'US_vendor_label_only'),
                                                  ('Toyota-Camry', 2005, 'US_vendor_label_only')]:
                        row = {'kind': 'reader_app_vehicle_scope_reference', 'key': dataset + str(year),
                               'scope': 'Generated author claim', 'provenance': {'id': 'generated'},
                               'definition': {'vehicle_scope': {'dataset': dataset, 'model_years': [year],
                                                               'engine': None, 'market': market},
                                              'scope': 'Author report', 'facts': {'protocol': 'ISO9141'},
                                              'limits': 'No enhanced formula or exact ECU binding'}}
                        raw = json.dumps(row)
                        db.execute('INSERT INTO records VALUES(?,?,?,?,?)', (row['kind'], row['scope'], row['key'], raw, raw))
                summary = coverage_cards.build(root)
                self.assertEqual(summary['card_count'], 73)
                self.assertEqual([c['cards'] for c in summary['cohorts']], [18, 18, 18, 19])
                montero = mcp.call('diagnostic_coverage_card', {'dataset': 'Mitsubishi-Montero', 'year': 2000}, root)
                self.assertEqual(montero['installed_engine_ECU_binding'], 'not_established')
                self.assertEqual(montero['source_replayed_OEM_data']['enhanced_source_year_candidate_count'], 0)
                self.assertIsNone(coverage_cards.query(root, 'Mitsubishi-Montero', 2010))
                for dataset, years in [('Mitsubishi-Montero', range(2000, 2007)), ('Chevrolet-Traverse', range(2009, 2027))]:
                    for year in years:
                        self.assertEqual(coverage_cards.query(root, dataset, year)['year'], year)
                self.assertIsNone(coverage_cards.query(root, 'Chevrolet-Traverse', 2005))
                self.assertEqual(mcp.call('diagnostic_coverage_card', {'dataset': 'Chevrolet-Traverse', 'year': 2010}, root)['dataset'], 'Chevrolet-Traverse')
                self.assertEqual(summary['shared_standard_formula_count'], 24)
                self.assertEqual(summary['cohorts'][0]['EPA_configuration_rows'], 2)
                first = coverage_cards.query(root, 'Ford-F-150', 2000)
                self.assertEqual(first['configuration_count'], 1)
                self.assertEqual(first['configurations'][0]['engId'], '0')
                self.assertEqual(first['installed_engine_ECU_binding'], 'not_established')
                self.assertIsNone(coverage_cards.query(root, 'Ford-F-150', 2001))
                self.assertEqual(first['core_quantity_count'], 24)
                self.assertFalse(first['physical_validation_required_for_preparation'])
                self.assertIsNone(first['percentage_target'])
                self.assertEqual(first['selected_ECU_support'], 'unknown_until_same_ECU_bitmap_and_reply')
                self.assertEqual(first['adapter']['phone_acquisition_driver'], 'selected_ECU_conditional_core_TCP_SPP_CX_BLE_FTDI_USB_simulator_tested')
                self.assertIn('conditional', first['adapter']['phone_acquisition_limits'])
                profiles = first['adapter']['phone_transport_profiles']
                self.assertEqual([p['id'] for p in profiles[3:]], ['ftdi_6001', 'ftdi_6015'])
                self.assertEqual(profiles[3]['uart_baud_rates'], [115200, 38400, 9600])
                self.assertEqual(profiles[4]['protocols'], list(range(1, 10)))
                self.assertEqual([p['id'] for p in profiles], ['tcp_elm', 'classic_spp_elm', 'obdlink_cx_fff0', 'ftdi_6001', 'ftdi_6015'])
                self.assertEqual(profiles[1]['protocols'], list(range(1, 10)))
                self.assertEqual(profiles[2]['protocols'], list(range(3, 10)))
                self.assertIn('FFF1', profiles[2]['requires'])
                core = next(row for row in first['workflows'] if row['id'] == 'selected_core_measurements')
                self.assertIn('all24 quantities from one selected ECU support chain', core['implemented'])
                self.assertEqual(first['reader_source_vehicle_claims'], [])
                corolla = coverage_cards.query(root, 'Toyota-Corolla', 2005)
                claims = corolla['reader_source_vehicle_claims']
                self.assertEqual([c['reference'] for c in claims], ['Toyota-Corolla2005'])
                self.assertEqual(claims[0]['vehicle_scope']['market'], 'unspecified')
                self.assertIsNone(claims[0]['vehicle_scope']['engine'])
                self.assertFalse(claims[0]['vehicle_verified'])
                self.assertEqual(corolla['installed_engine_ECU_binding'], 'not_established')
                self.assertEqual(corolla['OEM_live_data']['candidate_count'], 0)
                for name, digest in summary['input_sha256'].items():
                    self.assertEqual(coverage_cards.sha(coverage_cards.input_path(root, name)), digest)

    def test_source_year_candidates_and_workflow_implementation_gaps_remain_separate(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root);coverage_cards.build(root)
                card = coverage_cards.query(root, 'Toyota-Camry', 2005)
                rpm = next(r for r in card['core_measurements'] if r['request'] == '010C')
                ect = next(r for r in card['core_measurements'] if r['request'] == '0105')
                self.assertEqual(rpm['recorded_year_read_candidates_for_request'], 1)
                self.assertEqual(ect['recorded_year_read_candidates_for_request'], 0)
                statuses = {r['id']: r['status'] for r in card['workflows']}
                self.assertEqual(statuses['stored_DTCs'], 'implemented_read_only')
                self.assertEqual(statuses['freeze_frame'], 'implemented_with_source_review_items')
                self.assertEqual(statuses['same_ECU_supported_PIDs'], 'implemented_read_only')
                self.assertTrue(all(m['standard_emissions_does_not_establish_module_support'] for m in card['additional_modules']))

    def test_failed_rebuild_preserves_published_cards_and_queries_are_read_only(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root);coverage_cards.build(root)
                path = root / 'coverage-cards.sqlite3';before = path.read_bytes()
                mcp.call('diagnostic_coverage_card', {'dataset': 'Toyota-Camry', 'year': 2005}, root)
                self.assertEqual(path.read_bytes(), before)
                (root / 'references/brendan-w--python-OBD/LICENSE').write_bytes(b'changed')
                with self.assertRaises(ValueError): coverage_cards.build(root)
                self.assertEqual(path.read_bytes(), before)

    def test_query_arguments_and_AI_definition_access_are_bounded(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root);coverage_cards.build(root)
                for dataset, year in [('Ford-F-150', True), ('all', 2000), ('Ford-F-150', 1999)]:
                    with self.assertRaises(ValueError): coverage_cards.query(root, dataset, year)
                d = mcp.call('diagnostic_core_metric', {'request': '0105', 'application_response': '41057B'}, root)
                self.assertEqual(d['value'], 83)
                self.assertFalse(d['live_vehicle_connection'])
                with self.assertRaises(ValueError):
                    mcp.call('diagnostic_core_metric', {'request': '0105', 'application_response': '41057B', 'owner': 'injected'}, root)


if __name__ == '__main__':
    unittest.main()
