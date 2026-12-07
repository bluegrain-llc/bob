from contextlib import closing, contextmanager
from copy import deepcopy
import hashlib
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from diagnostics import catalog, coverage_cards, mcp, oem_cohorts, vendor_readers, xgauge
from diagnostics.test_coverage_cards import standard_fixture, card_fixture
from diagnostics.test_xgauge import generated_evidence


@contextmanager
def vendor_fixture(root):
    review = deepcopy(json.loads(vendor_readers.REVIEW_PATH.read_bytes()))
    for key, document in review['documents'].items():
        payload = ('Generated vendor fact evidence ' + key).encode()
        catalog.save(root / document['path'], payload)
        document['sha256'] = hashlib.sha256(payload).hexdigest()
    path = root / 'generated-vendor-review.json'
    catalog.save(path, review)
    with patch.object(vendor_readers, 'REVIEW_PATH', path):
        yield review


def insert_oem_rows(root):
    rows = list(xgauge.records(root)) + list(vendor_readers.records(root))
    with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
        for row in rows:
            raw = json.dumps(row)
            db.execute('INSERT INTO records VALUES(?,?,?,?,?)', (row['kind'], row['scope'], row['key'], raw, raw))
    return rows


class VendorFactsTests(unittest.TestCase):
    def test_vendor_fields_stay_nonexecutable_and_changed_source_fails(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            self.assertEqual(list(vendor_readers.records(root)), [])
            with vendor_fixture(root) as review:
                rows = list(vendor_readers.records(root))
                self.assertEqual(len(rows), 11)
                self.assertTrue(all(not r['definition']['auto_execute'] for r in rows))
                honda = next(r for r in rows if r['key'] == 'ultragauge-honda-CVT-fields')['definition']
                self.assertEqual(honda['TXD'], '00EF222301')
                self.assertTrue(honda['not_generic_ELM_request_as_written'])
                toyota = next(r for r in rows if r['key'] == 'scangauge-toyota-TFT-model-start-claims')['definition']
                self.assertEqual([toyota[k] for k in ('Camry_from', 'Corolla_from', 'RAV4_from')], [2007, 2008, 2006])
                path = root / review['documents']['ultragauge-mx14']['path']
                path.write_bytes(path.read_bytes() + b'changed')
                with self.assertRaisesRegex(ValueError, 'integrity'):
                    list(vendor_readers.records(root))


class OEMCohortTests(unittest.TestCase):
    def test_named_cards_expose_conditional_references_without_configuration_assignment(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            with standard_fixture(root), generated_evidence(root), vendor_fixture(root):
                card_fixture(root)
                insert_oem_rows(root)
                coverage_cards.build(root)
                cards = [mcp.call('diagnostic_coverage_card', {'dataset': dataset, 'year': year}, root)
                         for dataset in ('Ford-F-150', 'Ford-Explorer', 'Chevrolet-Silverado', 'Toyota-Camry',
                                         'Toyota-Corolla', 'Toyota-RAV4', 'Honda-Civic', 'Honda-CR-V')
                         for year in (2000, 2005)]
                # MCP returns the card itself, not an assumed ECU/engine selection.
                self.assertEqual(sum(c['OEM_live_data']['candidate_count'] for c in cards), 119)
                self.assertEqual(sum(bool(c['OEM_live_data']['candidate_count']) for c in cards), 6)
                for card in cards:
                    oem = card['OEM_live_data']
                    self.assertEqual(oem['configuration_binding'], 'not_established_no_EPA_row_assignment')
                    self.assertFalse(oem['physical_validation_required'])
                    self.assertFalse(any('ford-60:' in r['reference'] or 'ford-73:' in r['reference']
                                         for g in oem['groups'] for r in g['references']))
                ford = cards[1]['OEM_live_data']
                self.assertEqual(ford['candidate_count'], 32)
                self.assertEqual(ford['groups'][1]['requires_detected_protocol'], [6, 8])
                chevy = cards[5]['OEM_live_data']
                allison = next(r for g in chevy['groups'] for r in g['references'] if r['reference'] == 'gm-can:tft-allison')
                self.assertIn('Allison', allison['requires_transmission'])
                self.assertTrue(cards[6]['OEM_live_data']['missing'])
                self.assertTrue(cards[12]['OEM_live_data']['missing'])
                later = coverage_cards.query(root, 'Ford-F-150', 2010)['OEM_live_data']
                self.assertEqual(later['status'], 'source_review_not_yet_prepared_for_this_checkpoint')
                self.assertIsNone(coverage_cards.query(root, 'Ford-F-150', 2001))

    def test_missing_compiled_recipes_are_explicit(self):
        result = oem_cohorts.card('Chevrolet-Silverado', 2005, [])
        self.assertEqual(result['candidate_count'], 0)
        self.assertIn('Compiled source recipes unavailable: gm-vpw', result['missing'])
        self.assertIn('Scope reference unavailable: scangauge-gm-protocol-era-claims', result['missing'])


if __name__ == '__main__':
    unittest.main()
