import json
from pathlib import Path
import shutil
import sqlite3
import tempfile
import unittest
from contextlib import closing

from diagnostics import catalog, knowledge_pack


def fixture(root):
    shutil.copytree(catalog.PACKAGE / 'public-standard-v1/sources', root / 'sources')
    catalog.build(root)
    for filename, table, column in (
            ('coverage-cards.sqlite3', 'cards', 'card'),
            ('vehicle-context.sqlite3', 'contexts', 'context'),
            ('readiness.sqlite3', 'readiness', 'audit')):
        with closing(sqlite3.connect(root / filename)) as db, db:
            db.execute(f'CREATE TABLE {table}(dataset TEXT,year INTEGER,{column} TEXT)')
            for dataset in ('Brand-First', 'Brand-Second'):
                db.execute(f'INSERT INTO {table} VALUES(?,?,?)', (dataset, 2026, json.dumps({'dataset': dataset, 'year': 2026, 'status': 'unverified'})))
    with closing(sqlite3.connect(root / 'read-plans.sqlite3')) as db, db:
        db.execute('CREATE TABLE plans(dataset TEXT,year INTEGER,signal_id TEXT,command_id TEXT,plan TEXT)')
    with closing(sqlite3.connect(root / 'references.sqlite3')) as db, db:
        db.execute('CREATE TABLE records(scope TEXT,kind TEXT,key TEXT,definition TEXT)')
        db.execute('INSERT INTO records VALUES(?,?,?,?)', ('SAEJ1979', 'reference', 'standard', '{"id":"standard","provenance":{"source":"generated fixture"}}'))
    bindings = root / 'bindings.json'
    catalog.save(bindings, {'schema_version': 1, 'components': [
        {'id': 'engine-shared', 'kind': 'engine', 'records': [{'signal': 'generated'}], 'provenance': {'source': 'generated fixture'}},
        *[{'id': 'transmission-' + name, 'kind': 'transmission', 'records': [{'signal': name}], 'provenance': {'source': 'generated fixture'}} for name in ('A', 'B')]],
        'bindings': [{'dataset': dataset, 'year': 2026, 'component': 'engine-shared', 'requires': {'engine': 'EXACT_TEST_ENGINE', 'ecu': 'EXACT_TEST_ECU'}}
                     for dataset in ('Brand-First', 'Brand-Second')] + [
                         {'dataset': dataset, 'year': 2026, 'component': 'transmission-' + name,
                          'requires': {'transmission': name, 'ecu': 'EXACT_TCU'}} for dataset, name in (('Brand-First', 'A'), ('Brand-Second', 'B'))]})
    return knowledge_pack.build(root, root / 'knowledge', bindings)


class KnowledgePackTests(unittest.TestCase):
    def test_alternative_conditions_reuse_a_component_without_losing_bindings(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); fixture(root)
            path = root / 'bindings.json'; doc = json.loads(path.read_bytes())
            doc['bindings'].append(dict(doc['bindings'][0], requires={'engine': 'EXACT_TEST_ENGINE', 'ecu': 'ALTERNATE_ECU'}))
            catalog.save(path, doc)
            index = knowledge_pack.build(root, root / 'knowledge', path)
            manifest = json.loads((root / 'knowledge/objects' / (index['packages'][0]['sha256'] + '.json')).read_bytes())
            engines = [r for r in manifest['components'] if r['kind'] == 'engine']
            self.assertEqual(len(engines), 2)
            self.assertEqual(engines[0]['sha256'], engines[1]['sha256'])
            self.assertNotEqual(engines[0]['requires'], engines[1]['requires'])

    def test_shared_engine_and_standard_definitions_are_single_objects(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); index = fixture(root)
            manifests = [json.loads((root / 'knowledge/objects' / (r['sha256'] + '.json')).read_bytes()) for r in index['packages']]
            shared = lambda m, kind: next(r for r in m['components'] if r['kind'] == kind)
            for kind in ('engine', 'standard_core', 'definitions', 'references'):
                self.assertEqual(shared(manifests[0], kind)['sha256'], shared(manifests[1], kind)['sha256'])
            self.assertEqual(shared(manifests[0], 'engine')['requires']['ecu'], 'EXACT_TEST_ECU')
            self.assertNotEqual(shared(manifests[0], 'transmission')['sha256'], shared(manifests[1], 'transmission')['sha256'])
            self.assertEqual(index, knowledge_pack.build(root, root / 'knowledge', root / 'bindings.json'))

    def test_failed_build_keeps_published_catalog_and_changed_data_changes_only_affected_package(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); before = fixture(root)
            with closing(sqlite3.connect(root / 'coverage-cards.sqlite3')) as db, db:
                db.execute('UPDATE cards SET card=? WHERE dataset=?', ('{"status":"changed"}', 'Brand-First'))
            after = knowledge_pack.build(root, root / 'knowledge', root / 'bindings.json')
            self.assertEqual(after['sequence'], before['sequence'] + 1)
            self.assertNotEqual(before['packages'][0]['sha256'], after['packages'][0]['sha256'])
            self.assertEqual(before['packages'][1], after['packages'][1])
            (root / 'sources/SAEJ1979/default.json').write_text('{}')
            with self.assertRaises(ValueError): knowledge_pack.build(root, root / 'knowledge')
            self.assertEqual(after, json.loads((root / 'knowledge/catalog.json').read_bytes()))

    def test_binding_without_applicability_conditions_is_not_silently_universal(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp); fixture(root)
            path = root / 'bindings.json'; doc = json.loads(path.read_bytes()); doc['bindings'][0]['requires'] = {}
            catalog.save(path, doc)
            with self.assertRaises(ValueError): knowledge_pack.build(root, root / 'knowledge', path)


if __name__ == '__main__':
    unittest.main()
