"""Rebuild an allowed Speeduino artifact from a clean exact source checkout.

Requires PlatformIO Core6.2.0 already installed. Never uploads or opens serial.
Dependency versions are pinned; the final normalized digest must match our profile.
"""
import argparse
from pathlib import Path
import shutil
import subprocess
import tempfile
from .programming import profile, ihex, validate_image


def build(source, version, output):
    item = next(i for i in profile()['images'] if i['version'] == version)
    source = source.resolve()
    revision = subprocess.check_output(['git', '-C', str(source), 'rev-parse', 'HEAD'], text=True).strip()
    status = subprocess.check_output(['git', '-C', str(source), 'status', '--porcelain', '--untracked-files=normal'], text=True)
    if revision != item['revision'] or status:
        raise ValueError('Clean exact pinned Speeduino checkout required')
    if subprocess.check_output(['pio', '--version'], text=True).strip() != 'PlatformIO Core, version 6.2.0':
        raise ValueError('PlatformIO6.2.0 required')
    if output.exists():
        raise ValueError('Output already exists')
    with tempfile.TemporaryDirectory(prefix='garageaid-speeduino-build-') as temporary:
        project = Path(temporary)
        # git archive excludes ignored build outputs and local executable hooks.
        archive = subprocess.check_output(['git', '-C', str(source), 'archive', '--format=tar', item['revision']])
        import io
        import tarfile
        with tarfile.open(fileobj=io.BytesIO(archive)) as tar:
            tar.extractall(project, filter='data')
        config = (project / 'platformio.ini').read_text()
        config = config.replace('platform=atmelavr', 'platform=atmelavr@5.3.0', 1)
        config = config.replace('lib_deps = EEPROM, Time, fp64lib, simplyatomic',
                                'lib_deps = EEPROM, paulstoffregen/Time@1.6.1, fp64lib/fp64lib@1.1.33, wizard97/SimplyAtomic@1.0.0')
        config = config.replace('framework=arduino', 'framework=arduino\nplatform_packages = platformio/framework-arduino-avr@5.4.0, platformio/toolchain-atmelavr@1.70300.191015', 1)
        (project / 'platformio.ini').write_text(config)
        subprocess.run(['pio', 'run', '-e', 'megaatmega2560'], cwd=project, check=True, timeout=600)
        artifact = project / '.pio/build/megaatmega2560/firmware.hex'
        verified = validate_image(ihex(artifact.read_bytes()))
        if verified['version'] != version:
            raise ValueError('Build output version mismatch')
        output.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(artifact, output)
    return verified


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--source', type=Path, required=True)
    p.add_argument('--version', choices=[i['version'] for i in profile()['images']], required=True)
    p.add_argument('--output', type=Path, required=True)
    args = p.parse_args()
    print(build(args.source, args.version, args.output))


if __name__ == '__main__':
    main()
