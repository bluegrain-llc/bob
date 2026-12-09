"""Build stubs verify distribution inputs without compiling or downloading."""
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import unittest


class ObdPriorityBundleTests(unittest.TestCase):
    def test_cargo_output_overrides_cannot_select_a_stale_binary(self):
        script = Path(__file__).with_name('build-obd-priority-bundle.sh')
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'scripts').mkdir()
            shutil.copyfile(script, root / 'scripts' / script.name)
            old = root / 'backend/target/release/garageaid-backend'
            old.parent.mkdir(parents=True)
            old.write_bytes(b'stale backend')
            bin_dir = root / 'bin'
            bin_dir.mkdir()
            cargo = bin_dir / 'cargo'
            cargo.write_text('''#!/usr/bin/env python3
import os
from pathlib import Path
import sys
args = sys.argv[1:]
target_dir = Path(args[args.index('--target-dir') + 1]) if '--target-dir' in args else Path(os.environ['CARGO_TARGET_DIR'])
target = args[args.index('--target') + 1] if '--target' in args else os.environ.get('CARGO_BUILD_TARGET')
output = target_dir / target / 'release/garageaid-backend' if target else target_dir / 'release/garageaid-backend'
output.parent.mkdir(parents=True, exist_ok=True)
output.write_bytes(b'current backend')
''')
            cargo.chmod(0o755)
            python = bin_dir / 'fixture-python'
            python.write_text('''#!/usr/bin/env python3
from pathlib import Path
import sys
output = Path(sys.argv[sys.argv.index('--output') + 1])
output.mkdir(parents=True)
(output / 'fixture').write_bytes(b'generated catalog')
''')
            python.chmod(0o755)
            source = root / 'source'
            source.mkdir()
            archive = root / 'bundle.tar.gz'
            subprocess.run(['bash', str(root / 'scripts' / script.name), str(source), str(archive)],
                           check=True, capture_output=True, timeout=15,
                           env={**os.environ, 'PATH': str(bin_dir) + os.pathsep + os.environ['PATH'],
                                'GARAGEAID_PYTHON': str(python), 'CARGO_TARGET_DIR': str(root / 'override'),
                                'CARGO_BUILD_TARGET': 'aarch64-unknown-linux-gnu'})
            with tarfile.open(archive) as bundle:
                self.assertEqual(bundle.extractfile('./garageaid-backend-linux-x86_64').read(), b'current backend')
            self.assertEqual(old.read_bytes(), b'stale backend')
            self.assertEqual(list((root / 'artifacts').iterdir()), [])
