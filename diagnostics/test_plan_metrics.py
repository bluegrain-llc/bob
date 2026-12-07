from contextlib import closing
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from diagnostics import catalog, commands, coverage_cards, mcp, plan_metrics
from diagnostics.test_coverage_cards import standard_fixture, card_fixture


def add_plan_fixture(root, *, dataset='Honda-CR-V', year=2010, request=None, fmt=None):
    request = request or {'hdr': 'DA1D', 'rax': '1D', 'cmd': {'22': '2201'}, 'filter': {'from': 2007, 'to': 2011}}
    fmt = fmt or {'bix': 208, 'len': 8, 'add': -40, 'unit': 'celsius'}
    signal_id = 'CRV_ATF_T' if dataset == 'Honda-CR-V' else 'TEST'
    source = {'commands': [dict(request, signals=[{'id': signal_id, 'name': 'Generated transmission temperature', 'fmt': fmt}])]}
    folder = root / 'sources' / dataset
    payload, license_payload = json.dumps(source).encode(), b'Generated attribution/share-alike license fixture'
    meta = {'id': 'obdb:' + dataset, 'dataset': dataset, 'provider': 'generated', 'commit': '1' * 40,
            'url': 'https://example.invalid/source', 'license': 'CC-BY-SA-4.0',
            'license_url': 'https://example.invalid/LICENSE', 'signals': 1, 'commands': 1,
            'hashes': {'default.json': hashlib.sha256(payload).hexdigest(), 'LICENSE': hashlib.sha256(license_payload).hexdigest()}}
    catalog.save(folder / 'default.json', payload);catalog.save(folder / 'LICENSE', license_payload)
    catalog.save(folder / 'provenance.json', meta);catalog.build(root)
    definition = catalog.definition_record(meta, source, 0, 0)
    cid = commands.identity(request);address = commands.capture_addressing(cid)
    read = {'hex': address['request'], 'transmit_id': address['transmit_id'], 'receive_id': address['receive_id']}
    for k in ('transmit_extension', 'receive_extension'):
        if k in address: read[k] = address[k]
    if 'fc' in address['qualifiers']: read['force_flow_control'] = True
    plan = {'dataset': dataset, 'year': year, 'signal_id': signal_id, 'name': 'Generated temperature',
            'command_id': cid, 'definition': definition, 'read_request': read,
            'adapter': {'current_tcp_driver_transport_gaps': []},
            'evidence': {'passing_signal_examples': 1, 'nonnull_passing_examples': 1,
                         'observed_receive_ids': [address['receive_id']] if address['receive_id'] else [],
                         'support_reports': [{'status': 'supported'}]}}
    with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
        db.execute('CREATE TABLE IF NOT EXISTS plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,search_text TEXT,plan TEXT)')
        db.execute('INSERT INTO plans VALUES(?,?,?,?,?,?)', (dataset, year, signal_id, cid, 'generated', json.dumps(plan)))
    return plan


def arguments(plan, payload=None, **changes):
    address = commands.capture_addressing(plan['command_id'])
    result = {k: plan[k] for k in ('dataset', 'year', 'signal_id', 'command_id')}
    result.update(protocol=address['protocol'], transmit_id=address['transmit_id'],
                  response_ecu=address['receive_id'] or '7E8',
                  application_response=payload or '622201' + '00' * 26 + '55')
    result.update(changes)
    return result


class PlanMetricTests(unittest.TestCase):
    def test_exact_Honda_offset_source_policy_and_29bit_route_reach_AI(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp);plan = add_plan_fixture(root)
            result = mcp.call('diagnostic_plan_metric', arguments(plan), root)
            self.assertEqual(result['decoded']['value'], 45)
            self.assertEqual(result['decoded']['raw'], 85)
            self.assertTrue(result['source_integrity_verified'])
            self.assertFalse(result['compiled_replay_claims_reverified_here'])
            self.assertEqual(result['metric_configuration_binding'], 'not_established')
            self.assertFalse(result['live_vehicle_connection'])
            self.assertIsNone(result['healthy_assessment'])
            for changes in ({'year': 2011}, {'protocol': 6}, {'protocol': True},
                            {'transmit_id': '18DA10F1'}, {'response_ecu': '18DAF110'},
                            {'response_ecu': '38DAF11D'}, {'receive_extension': 0},
                            {'application_response': '622202' + '00' * 27},
                            {'application_response': '62220155'}, {'application_response': '1 2'}):
                with self.subTest(changes=changes), self.assertRaises(ValueError):
                    plan_metrics.inspect(root, **arguments(plan, **changes))

    def test_negative_pending_and_source_preparation_holds_remain_explicit(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp);plan = add_plan_fixture(root, request={
                'hdr': '7E0', 'rax': '7E8', 'cmd': {'22': '2201'}, 'dbg': True})
            result = plan_metrics.inspect(root, **arguments(plan))
            self.assertEqual(result['status'], 'blocked_source_data_review')
            self.assertIsNone(result['decoded'])
            self.assertIn('source_review_flags', result['data_preparation']['blocking_or_missing_data_gates'])
            for payload, status in [('7F2278', 'response_pending'), ('7F2231', 'negative_response')]:
                self.assertEqual(plan_metrics.inspect(root, **arguments(plan, payload))['status'], status)
            for payload in ('7F2178', '7F227800', '7F22'):
                with self.assertRaises(ValueError): plan_metrics.inspect(root, **arguments(plan, payload))

    def test_missing_exact_reply_filter_is_unknown_not_an_inferred_plus_eight_route(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp);plan = add_plan_fixture(root, request={'hdr': '7DF', 'cmd': {'22': '1E1C'}},
                                                     fmt={'len': 16, 'div': 16, 'sign': True, 'unit': 'celsius'})
            result = plan_metrics.inspect(root, **arguments(plan, '621E1CFFF0', response_ecu='7E9'))
            self.assertEqual(result['decoded']['value'], -1)
            self.assertEqual(result['address_status'], 'source_has_no_exact_response_route')

    def test_source_null_policies_and_duplicate_plan_rows_are_not_silently_resolved(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp);plan = add_plan_fixture(root, fmt={'bix': 208, 'len': 8, 'unit': 'celsius', 'nullmax': 85})
            result = plan_metrics.inspect(root, **arguments(plan))
            self.assertIsNone(result['decoded']['value'])
            with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
                db.execute('INSERT INTO plans SELECT * FROM plans')
            with self.assertRaisesRegex(ValueError, 'ambiguous'):
                plan_metrics.inspect(root, **arguments(plan))

    def test_recorded_replay_claim_does_not_override_year_or_support_conflict(self):
        for conflict in ('year', 'support'):
            with self.subTest(conflict=conflict), tempfile.TemporaryDirectory() as temp:
                root = Path(temp);plan = add_plan_fixture(root, year=2015 if conflict == 'year' else 2010)
                if conflict == 'support':
                    plan['evidence']['support_reports'].append({'status': 'unsupported'})
                    with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
                        db.execute('UPDATE plans SET plan=?', (json.dumps(plan),))
                result = plan_metrics.inspect(root, **arguments(plan))
                self.assertEqual(result['status'], 'blocked_source_data_review')
                self.assertIsNone(result['decoded'])
                self.assertEqual(result['gates']['source_year_claim' if conflict == 'year' else 'support_reports'], 'blocked')

    def test_original_source_license_compiled_formula_and_plan_tampering_fail(self):
        for target in ('source', 'license', 'catalog', 'plan'):
            with self.subTest(target=target), tempfile.TemporaryDirectory() as temp:
                root = Path(temp);plan = add_plan_fixture(root)
                if target in ('source', 'license'):
                    path = root / 'sources/Honda-CR-V' / ('default.json' if target == 'source' else 'LICENSE')
                    path.write_bytes(path.read_bytes() + b'changed')
                elif target == 'catalog':
                    with closing(sqlite3.connect(root / 'catalog.sqlite3')) as db, db:
                        db.execute("UPDATE definitions SET definition='{}'")
                else:
                    bad = deepcopy(plan);bad['read_request']['receive_id'] = '18DAF110'
                    with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
                        db.execute('UPDATE plans SET plan=?', (json.dumps(bad),))
                with self.assertRaises(ValueError): plan_metrics.inspect(root, **arguments(plan))

    def test_selected_card_temperature_keeps_checkpoint_and_configuration_boundaries(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root):
                card_fixture(root);add_plan_fixture(root)
                report = coverage_cards.build(root)
                self.assertEqual(report['source_replayed_OEM_inventory']['selected_temperature_metric_year_candidates'], 1)
                card = coverage_cards.query(root, 'Honda-CR-V', 2010)['source_replayed_OEM_data']
                self.assertEqual(card['enhanced_source_year_candidate_count'], 1)
                self.assertEqual(card['prepared_data_candidate_count'], 1)
                metric = card['selected_transmission_temperature'][0]
                self.assertEqual(metric['request']['transmit_id'], '18DA1DF1')
                self.assertEqual(metric['possible_classic_protocols'], [7, 9])
                self.assertEqual(metric['format']['bix'], 208)
                self.assertFalse(metric['auto_execute'])
                self.assertEqual(card['configuration_binding'], 'not_established')
                self.assertEqual(coverage_cards.query(root, 'Honda-CR-V', 2005)['source_replayed_OEM_data']['enhanced_source_year_candidate_count'], 0)
                self.assertIsNone(coverage_cards.query(root, 'Honda-CR-V', 2011))


if __name__ == '__main__':
    unittest.main()
