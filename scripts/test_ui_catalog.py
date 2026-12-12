import json
from pathlib import Path
import re
import tempfile
import unittest
import ui_catalog


class UiCatalogTest(unittest.TestCase):
    def test_committed_catalog_covers_current_native_sources(self):
        self.assertEqual(json.loads((ui_catalog.ROOT/ui_catalog.ASSET).read_text()), ui_catalog.catalog())

    def test_new_native_widgets_are_indexed_without_a_manual_widget_list(self):
        source = '''@Composable fun Page() {
            // Button({ explode() }) { Text("Not a widget") }
            /* nested /* Button({}) */ comment */
            Button({open()}) { Text("Open readings") }
            OutlinedTextField(value,{change(it)}, label={Text("Time limit")})
            Text("A string with a fake Button( and } brace")
        }'''
        before = ui_catalog.definitions(source,'/diagnostics','NewPage.kt')
        self.assertEqual([r['widget_type'] for r in before].count('button'),1)
        self.assertTrue(any(r['widget_type']=='field' and r['name']=='Time limit' for r in before))
        after = ui_catalog.definitions(source+'\nButton({}) { Text("New control") }','/diagnostics','NewPage.kt')
        self.assertGreater(len(after),len(before))
        self.assertTrue(any(r['name']=='New control' for r in after))
        self.assertTrue(all(r['path'].startswith('/diagnostics/') and r['description'] for r in after))
        self.assertFalse(any('Not a widget' in r['name'] for r in after))

    def test_new_ui_file_requires_page_classification(self):
        with tempfile.TemporaryDirectory() as root:
            source = Path(root)/ui_catalog.SOURCE
            source.mkdir(parents=True)
            (source/'UnknownNativePage.kt').write_text('@Composable fun NewPage() { Button({}) { Text("New") } }')
            with self.assertRaisesRegex(ValueError,'Unclassified native UI file'):
                ui_catalog.catalog(Path(root))

    def test_nested_helpers_do_not_steal_the_enclosing_page_identity(self):
        source = '''@Composable fun Configuration() {
            fun localHelper() { }
            Button({}) { Text("Native setting") }
        }'''
        rows = ui_catalog.definitions(source,'/shared','GarageAidUi.kt')
        self.assertTrue(all(r['open_path']=='/settings' and '/configuration/' in r['path'] for r in rows))
        catalog = ui_catalog.catalog()['definitions']
        self.assertTrue(any(r['name']=='Add client' and r['open_path']=='/clients' for r in catalog))
        self.assertTrue(any(r['name']=='Maximum duration' and r['open_path']=='/settings/video-limits' for r in catalog))
        self.assertFalse(any(r['source']=='MainActivity.kt' and '/settingsheet/' in r['path'] and r['open_path']=='/home' for r in catalog))

    def test_workshop_control_on_shared_page_requires_a_mode_guard(self):
        source = """
            @Composable fun VehiclesScreen(view: AppView) {
                WorkshopChoice("Client (optional)", "", emptyList()) {}
            }
        """
        rows = ui_catalog.definitions(source, '/cars', 'VehiclesScreen.kt')
        with self.assertRaisesRegex(ValueError, 'Workshop control exposed in Personal'):
            ui_catalog.check_availability(rows)

        gated = source.replace('WorkshopChoice', 'if (UiAvailability.WORKSHOP_ONLY.allows(view)) { WorkshopChoice')
        gated = gated.replace('emptyList()) {}', 'emptyList()) {} }')
        rows = ui_catalog.definitions(gated, '/cars', 'VehiclesScreen.kt')
        ui_catalog.check_availability(rows)
        self.assertEqual('WORKSHOP_ONLY', rows[0]['availability'])
        for condition in ('allows(view) || true)', 'allows(AppView.WORKSHOP))'):
            with self.subTest(condition=condition), self.assertRaisesRegex(ValueError, 'Workshop control exposed in Personal'):
                permissive = gated.replace('allows(view))', condition)
                ui_catalog.check_availability(ui_catalog.definitions(permissive, '/cars', 'VehiclesScreen.kt'))
        otherwise = source.replace('WorkshopChoice',
            'if (UiAvailability.WORKSHOP_ONLY.allows(view)) Text("Workshop") else WorkshopChoice')
        with self.assertRaisesRegex(ValueError, 'Workshop control exposed in Personal'):
            ui_catalog.check_availability(ui_catalog.definitions(otherwise, '/cars', 'VehiclesScreen.kt'))

    def test_source_names_and_parent_pages_match_native_controls(self):
        catalog = ui_catalog.catalog()['definitions']
        for name, parent in (
            ('Voice assistance', '/settings/voice-helper'),
            ('Linked cars', '/clients'),
            ('Take photo', '/capture'),
        ):
            self.assertTrue(any(row['name'] == name and row['open_path'] == parent for row in catalog), name)
        self.assertTrue(any(row['name'] == 'Register adapter' and row['availability'] == 'WORKSHOP_ONLY' for row in catalog))
        self.assertTrue(any(row['open_path'] == '/shared' for row in catalog))
        self.assertTrue(all(row['open_path'] != '/capture/video' for row in catalog))

    def test_page_and_setting_routes_cannot_silently_escape_discovery(self):
        source = ui_catalog.ROOT/ui_catalog.SOURCE
        catalog = (source/'UiCatalog.kt').read_text()
        routes = set(re.findall(r'UiPage\("[^"\n]+", (?:"[^"\n]+"|[A-Z_]+), "[^"\n]+", "([^"\n]+)"',catalog))
        settings = set(re.findall(r'setting = "([^"]+)"',catalog))
        aliases = {'typing','obd','obd-metrics','media','voice-config','local-voice','tools','activity-metrics','video-status'}
        for path in sorted(source.rglob('*.kt')):
            filename = path.relative_to(source)
            if path.name not in ui_catalog.PAGES and path.name != 'MainActivity.kt':
                continue
            text = path.read_text()
            for route in re.findall(r'\b(?:navigate|onSetting)\("([a-z][a-z-]+)"\)',text):
                self.assertIn(route,routes|settings|aliases,f'{filename}: {route} needs a UI directory')

    def test_only_top_level_catalog_metadata_enters_initial_context(self):
        source = (ui_catalog.ROOT/ui_catalog.SOURCE/'UiFilesystem.kt').read_text()
        summary = source.split('fun summary(',1)[1].split('private data class',1)[0]
        self.assertNotIn('definitions(',summary)
        self.assertNotIn('snapshot(',summary)
        self.assertIn('count { c -> c ==',summary)

if __name__ == '__main__': unittest.main()
