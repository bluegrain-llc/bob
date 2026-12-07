from contextlib import closing, contextmanager
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, mcp, supplemental_inventory, xgauge


@contextmanager
def generated_evidence(root):
    """Generated documents test integrity paths without bundling vendor pages."""
    review = deepcopy(xgauge.REVIEW)
    review['evidence_documents'] = {}
    contents = {'coding.pdf': b'Generated format evidence, not a vendor PDF'}
    for row in review['recipes']:
        cells = '<ul class="xg_data_row">' + ''.join(
            f'<li class="xg_{k}">{row[k]}</li>' for k in ('txd', 'rxf', 'rxd', 'mth')) + '</ul>'
        contents[row['evidence']] = contents.get(row['evidence'], b'') + cells.encode()
        contents[row['detail_evidence']] = cells.encode()
        for name in row.get('additional_evidence', []):
            contents.setdefault(name, b'Generated additional static comparison evidence')
    for issue in review['source_issues']:
        for name in issue['evidence']:
            contents.setdefault(name, b'Generated issue evidence')
    for name, content in contents.items():
        catalog.save(root / xgauge.FOLDER / name, content)
        review['evidence_documents'][name] = {'url': 'https://example.invalid/' + name,
                                             'sha256': hashlib.sha256(content).hexdigest(), 'bytes': len(content)}
    review_path = root / 'review.json'
    catalog.save(review_path, review)
    with patch.object(xgauge, 'REVIEW', review), patch.object(xgauge, 'REVIEW_PATH', review_path):
        yield review


def decode(recipe='ford-60:eot', payload='6213104E20', **kwargs):
    defaults = {'recipe_id': recipe, 'protocol': 1 if recipe.startswith(('ford-pwm', 'ford-73')) else 6,
                'transmit_id': 'C410F1' if recipe.startswith(('ford-pwm', 'ford-73')) else '7E0',
                'response_ecu': 'C41110' if recipe.startswith(('ford-pwm', 'ford-73')) else '7E8',
                'application_response': payload}
    defaults.update(kwargs)
    return xgauge.decode_payload(**defaults)


class XGaugeTests(unittest.TestCase):
    def test_new_profile_engineering_vectors_keep_decimal_flags_and_routes(self):
        gm = [('oil-life', '62119FFF', 100), ('engine-torque', '6219DE00C8', 100),
              ('afr', '62119E93', 14.7), ('knock-retard', '6211A664', 9),
              ('bar-v8', '62119D64', 30), ('bar-v6', '62125164', 30),
              ('engine-runtime', '6211A1012C', 300)]
        ford = [('tft-alt2', '6216740640', 200), ('tft-alt3', '6216740640', 200),
                ('gear-ratio', '62163B7F', 2), ('fuel-pressure', '41230057', 1),
                ('output-shaft-rpm', '6211B51000', 1024), ('fuel-pump-duty', '62167240', 50),
                ('egr-duty', '62113C7FFF', 100), ('fuel-pulse-1', '6211410032', 100),
                ('fuel-pulse-2', '6211420032', 100), ('converter-ratio', '6211BA4010', 1),
                ('cht', '6216240064', 200), ('converter-torque', '62163A32', 100),
                ('converter-torque-alt', '62163A32', 100), ('bar', '621127F0', 30),
                ('line-pressure', '6211C064', 50)]
        vectors = [(profile + ':' + suffix, response, expected)
                   for profile in ('gm-vpw', 'gm-can') for suffix, response, expected in gm]
        vectors += [('ford-can:' + suffix, response, expected) for suffix, response, expected in ford]
        for identifier, response, expected in vectors:
            fmt = xgauge.fields(xgauge.recipe(identifier))
            tx = fmt['transmit_id']
            ecu = tx[:2] + tx[4:6] + tx[2:4] if fmt['protocols'] == [2] else f'{int(tx, 16) + 8:03X}'
            with self.subTest(identifier=identifier):
                result = decode(identifier, response, protocol=fmt['protocols'][0], transmit_id=tx, response_ecu=ecu)
                self.assertAlmostEqual(result['value'], expected)
                self.assertFalse(result['vehicle_fitment_verified'])

    def test_GM_physical_routes_optional_suffix_and_byte_temperature(self):
        # Independent byte-minus40 Celsius reference, converted to Fahrenheit.
        for quantity in range(256):
            expected = (quantity - 40) * 9 / 5 + 32
            result = decode('gm-vpw:tft', f'621940{quantity:02X}', protocol=2,
                            transmit_id='6C10F1', response_ecu='6CF110')
            self.assertAlmostEqual(result['value'], expected)
            self.assertEqual(result['read_definition']['request_variants'], ['221940', '22194001'])
            self.assertEqual(result['read_definition']['positive_echo'], '621940')
        alternate = xgauge.fields(xgauge.recipe('gm-vpw:tft-alt'))
        self.assertEqual(alternate['transmit_id'], '6C18F1')
        self.assertEqual(decode('gm-vpw:tft-alt', '62194064', protocol=2,
                                transmit_id='6C18F1', response_ecu='6CF118')['value'], 140)
        for changes in ({'response_ecu': '6CF010'}, {'response_ecu': '6C1110'},
                        {'response_ecu': '6CF118'}, {'protocol': 1}, {'protocol': True}):
            args = dict(protocol=2, transmit_id='6C10F1', response_ecu='6CF110')
            args.update(changes)
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                decode('gm-vpw:tft', '62194064', **args)
        allison = xgauge.recipe('gm-can:tft-allison')
        self.assertIn('Allison', allison['transmission_scope'])
        self.assertNotIn('5-speed', allison['transmission_scope'])
        self.assertEqual(decode('gm-can:tft-allison', '62194064', transmit_id='7E2',
                                response_ecu='7EA')['value'], 140)

    def test_Ford_CAN_signedness_conflict_holds_high_bit_without_reinterpreting_it(self):
        for identifier in ('ford-can:tft', 'ford-can:tft-alt1'):
            fmt = xgauge.fields(xgauge.recipe(identifier))
            for raw in (0, 1, 1600, 32767):
                result = decode(identifier, f'621E1C{raw:04X}', transmit_id=fmt['transmit_id'])
                self.assertAlmostEqual(result['value'], raw / 16 * 9 / 5 + 32)
            for raw in (32768, 65535):
                result = decode(identifier, f'621E1C{raw:04X}', transmit_id=fmt['transmit_id'])
                self.assertEqual(result['status'], 'blocked_signedness_source_review')
                self.assertEqual(result['raw_unsigned'], raw)
                self.assertIsNone(result['value'])
        self.assertEqual(decode('ford-can:flv', '6216C18000')['status'], 'blocked_source_review')

    def test_additional_header_and_signedness_sources_are_integrity_gated(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with generated_evidence(root):
                row = xgauge.recipe('gm-vpw:tft')
                self.assertTrue(row['additional_evidence'])
                path = root / xgauge.FOLDER / row['additional_evidence'][0]
                path.write_bytes(path.read_bytes() + b'changed')
                with self.assertRaisesRegex(ValueError, 'integrity'):
                    xgauge.inspect(root, recipe_id=row['id'], protocol=2, transmit_id='6C10F1',
                                   response_ecu='6CF110', application_response='62194064')

    def test_decimal_flags_signed_offset_and_voltage_are_engineering_values(self):
        self.assertEqual(decode(payload='6213100000')['value'], -40)
        self.assertEqual(decode()['value'], 320)
        self.assertEqual(decode('ford-60:fmp', '6209D03000')['value'], 48)
        bar = decode('ford-pwm:bar', '621127EF')
        self.assertEqual(bar['value'], 29.875)
        self.assertEqual(bar['exact_rational'], {'numerator': 239, 'denominator': 8})
        for item in (decode(), bar):
            self.assertIsNone(item['healthy_assessment'])
            self.assertFalse(item['vehicle_fitment_verified'])
            self.assertFalse(item['live_vehicle_connection'])
            self.assertEqual(item['observation_origin'], 'supplied_unverified')

    def test_same_PID_requires_explicit_engine_recipe(self):
        old = decode('ford-73:ipr', '62143480')['value']
        new = decode('ford-60:ipr', '62143480')['value']
        self.assertAlmostEqual(old, 12800 / 255)
        self.assertEqual(new, 50)
        self.assertNotEqual(old, new)
        self.assertEqual(decode('ford-73:icp', '62144603E8')['value'], 568)
        self.assertEqual(decode('ford-60:icp', '62144603E8')['value'], 570)

    def test_MSB_bit_selection_and_extra_tail_do_not_shift_the_quantity(self):
        for byte in range(256):
            item = decode('ford-60:syc', '6209CD' + f'{byte:02X}')
            self.assertEqual(item['value'], (byte >> 1) & 1)
        self.assertEqual(decode(payload='6213104E20AABB')['value'], 320)
        self.assertEqual(decode('ford-pwm:tft', '6216740640')['value'], 200)

    def test_request_echo_short_packets_negative_responses_and_framing_are_distinct(self):
        negative = decode(payload='7F2231')
        self.assertEqual(negative['status'], 'negative_response')
        self.assertEqual(negative['negative_response_code'], '31')
        self.assertIsNone(negative['value'])
        for payload in ('6213104E', '6213114E20', '7F0131', '7F22', '056213104E20',
                        '7E8056213104E20', '62 13 10 4E 2', '', 'not hex'):
            with self.subTest(payload=payload), self.assertRaises(ValueError):
                decode(payload=payload)

    def test_transport_and_vendor_receive_filter_do_not_infer_exact_plus_eight_ECU(self):
        for ecu in ('7E8', '7E9', '7EF'):
            self.assertEqual(decode(response_ecu=ecu)['response_ecu'], ecu)
        for args in ({'response_ecu': '7E0'}, {'response_ecu': '7F8'}, {'response_ecu': 'FFF'},
                     {'response_ecu': '18DAF110'}, {'transmit_id': '7E1'}, {'protocol': 7},
                     {'protocol': True}, {'protocol': 1}):
            with self.subTest(args=args), self.assertRaises(ValueError):
                decode(**args)
        for ecu in ('C41010', '686B10', '10'):
            with self.assertRaises(ValueError):
                decode('ford-73:eot', response_ecu=ecu)
        standard = decode('ford-pwm:fuel-pressure', '41230057', transmit_id='616AF1', response_ecu='616B10')
        self.assertEqual(standard['value'], 1)

    def test_boost_requires_supplied_baseline_and_preserves_table_math(self):
        self.assertEqual(decode('ford-73:bst', '6214400190')['status'], 'requires_explicit_boost_zero_calibration')
        self.assertEqual(decode('ford-73:bst', '6214400190', boost_zero_psi=14.5)['value'], 0)
        for tenths in range(108, 151):
            item = decode('ford-60:bst', '6214400320', boost_zero_psi=tenths / 10)
            self.assertAlmostEqual(item['value'], (290 - tenths) / 10)
            self.assertEqual(item['calibration']['hex_add'], f'{(-tenths) & 65535:04X}')
        for value in (True, '14.7', 14.75, 10.7, 15.1, float('nan'), float('inf')):
            with self.subTest(value=value), self.assertRaises(ValueError):
                decode('ford-60:bst', '6214400320', boost_zero_psi=value)
        with self.assertRaises(ValueError):
            decode(boost_zero_psi=14.7)

    def test_required_year_and_unresolved_scale_units_are_never_silently_filled(self):
        for year in (None, 2003, 2004):
            result = decode('ford-60:etp', '62096C0001', year=year)
            self.assertEqual(result['status'], 'blocked_model_year_qualification')
            self.assertIsNone(result['value'])
        self.assertGreater(decode('ford-60:etp', '62096C0001', year=2005)['value'], 0)
        for recipe, payload in [('ford-pwm:flv', '6216C18000'), ('ford-60:cvi', '6211558000')]:
            item = decode(recipe, payload)
            self.assertEqual(item['status'], 'blocked_source_review')
            self.assertIsNone(item['value'])
        for year in (True, 1999, '2005', 2027):
            with self.assertRaises(ValueError):
                decode(year=year)
        self.assertEqual(decode(payload='621310FFFF')['status'], 'blocked_device_integer_range_requires_review')

    def test_unknown_format_flags_divisors_offsets_and_services_fail_closed(self):
        original = xgauge.recipe('ford-60:eot')
        for changes in ({'rxf': '446245130610'}, {'rxf': '046215130610'},
                        {'rxf': '046245138610'}, {'mth': '00090000F060'}, {'rxd': '1010'},
                        {'rxd': '3021'}, {'txd': '07E02E1310'}, {'rxf': '046245130611'},
                        {'mth': '00090005XXXX'}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                xgauge.fields(dict(original, **changes))

    def test_real_source_numbers_are_not_substituted_when_evidence_changes(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with generated_evidence(root) as review:
                args = dict(recipe_id='ford-60:eot', protocol=6, transmit_id='7E0', response_ecu='7E8', application_response='6213104E20')
                self.assertEqual(xgauge.inspect(root, **args)['value'], 320)
                row = xgauge.recipe(args['recipe_id'])
                path = root / xgauge.FOLDER / row['detail_evidence']
                path.write_bytes(path.read_bytes().replace(b'F060', b'FFD8'))
                with self.assertRaisesRegex(ValueError, 'integrity'):
                    xgauge.inspect(root, **args)
                review['evidence_documents'][row['detail_evidence']]['sha256'] = hashlib.sha256(path.read_bytes()).hexdigest()
                catalog.save(xgauge.REVIEW_PATH, review)
                with self.assertRaisesRegex(ValueError, 'original vendor row'):
                    xgauge.inspect(root, **args)

    def test_missing_optional_evidence_and_review_reload_are_explicit(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.assertEqual(list(xgauge.records(root)), [])
            with generated_evidence(root):
                row = xgauge.recipe('ford-60:eot')
                path = root / xgauge.FOLDER / row['detail_evidence']
                path.unlink()
                with self.assertRaisesRegex(ValueError, 'Missing'):
                    xgauge.verify_recipe(root, row)
                catalog.save(xgauge.REVIEW_PATH, {'changed': True})
                with self.assertRaisesRegex(ValueError, 'reload'):
                    xgauge.verify_recipe(root, row)

    def test_reference_inventory_never_assigns_engine_only_recipes_to_all_Ford_years(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with generated_evidence(root):
                rows = list(xgauge.records(root))
                self.assertEqual(len(rows), len(xgauge.REVIEW['recipes']) + len(xgauge.REVIEW['source_issues']))
                with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
                    db.execute('CREATE TABLE records(kind TEXT, definition TEXT)')
                    db.executemany('INSERT INTO records VALUES(?,?)', [(r['kind'], json.dumps(r)) for r in rows])
                by_year, summary = supplemental_inventory.collect(root, ['Ford-F-150', 'Ford-F-250'])
                self.assertFalse(by_year)
                family = summary['families']['xgauge_metric_reference']
                self.assertEqual(family['definition_records'], 83)
                self.assertEqual(family['definitions_with_supported_decode_and_quantity'], 80)
                self.assertEqual(family['records_without_priority_year_scope'], 83)
                self.assertEqual(family['source_profile_count'], 6)
                self.assertEqual(family['priority_nameplate_years_with_source_claims'], 0)
                self.assertFalse(summary['physical_validation_required'])

    def test_AI_dispatch_checks_original_source_and_preserves_unknown_fitment(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with generated_evidence(root):
                result = mcp.call('diagnostic_xgauge', dict(recipe_id='ford-60:fmp', protocol=6, transmit_id='7E0', response_ecu='7E8', application_response='6209D03000'), root)
                self.assertEqual(result['value'], 48)
                self.assertFalse(result['vehicle_fitment_verified'])
                with self.assertRaises(ValueError):
                    mcp.call('diagnostic_xgauge', dict(recipe_id='ford-60:fmp', protocol=6, transmit_id='7E0', response_ecu='7E8', application_response='6209D03000', owner='injected'), root)


if __name__ == '__main__':
    unittest.main()
