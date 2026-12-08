"""Replay exact source-built Speeduino artifacts through the transport simulator.

No serial import/connection, no owner live consent, and no physical programming.
Artifacts stay in the owner-selected directory; summary is reproducible evidence.
"""
import argparse
import json
from pathlib import Path
from . import programming as p
from .programming_transport import APP, FLASH, Simulator


def replay(before_hex, target_hex, boot_hex, folder):
    before = p.ihex(before_hex.read_bytes())
    target = p.ihex(target_hex.read_bytes())
    bootloader = p.ihex(boot_hex.read_bytes(), size=FLASH, start_address=APP)[APP:]
    images = p.profile()['images']
    identities = {item['sha256']: item['runtime'] for item in images}
    # Generated bench calibration bytes: schema24 / v0.4 mapping3. This is not a tune.
    eeprom = bytes((24,)) + b'\x00' * 305 + b'\x03' + b'\x00' * (4096 - 307)
    link = Simulator(before, bootloader, eeprom, identities)
    p.prepare(folder, target, link, 'GENERATED Speeduino v0.4 bench', 'simulator-only', p.PREREQUISITES)
    evidence = p.simulate(folder)
    plan, _ = p.load(folder)
    return {'scope': evidence['scope'], 'plan_sha256': plan['sha256'],
            'profile_sha256': plan['plan']['profile_sha256'], 'before': p.validate_image(before), 'target': p.validate_image(target),
            'changed_pages': len(plan['plan']['changed_pages']),
            'changed_bytes': sum(page['changed_bytes'] for page in plan['plan']['changed_pages']),
            'full_flash_bytes_verified': FLASH, 'EEPROM_bytes_verified': len(eeprom),
            'pages_written_per_attempt': 960, 'bootloader_sha256': p.digest(bootloader),
            'evidence': evidence, 'physical_validation': False, 'live_authorization': False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before-hex', required=True, type=Path)
    parser.add_argument('--target-hex', required=True, type=Path)
    parser.add_argument('--boot-hex', required=True, type=Path)
    parser.add_argument('--session', required=True, type=Path)
    args = parser.parse_args()
    print(json.dumps(replay(args.before_hex, args.target_hex, args.boot_hex, args.session), indent=2))


if __name__ == '__main__':
    main()
