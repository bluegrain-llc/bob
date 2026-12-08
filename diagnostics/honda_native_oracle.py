"""Emit bounded numeric-only cases from the pinned local HDS facts; no source execution."""
import argparse
import json
from pathlib import Path

from . import honda_suite


def cases(root):
    with honda_suite.source(root) as (db, review):
        selectors = db.execute('SELECT DISTINCT p.system,p.did,p.signal,s.family FROM can_signal_parts p JOIN systems s ON s.name=p.system ORDER BY p.system,p.did,p.signal').fetchall()
        for system, did, signal, family in selectors:
            protocol = 6 if family == 'VCAN' else 5
            request = bytes([0x22,did >> 8,did & 255]) if family == 'VCAN' else bytes([0x21,did & 255])
            sizes = [v for v, in db.execute('SELECT size FROM can_packets WHERE system=? AND did=?',[system,did])]
            size = max(sizes, default=1 + db.execute('SELECT MAX(offset) FROM can_signal_parts WHERE system=? AND did=? AND signal=?',[system,did,signal]).fetchone()[0])
            if not 0 <= size <= 4090:
                raise ValueError('Unreviewed oracle packet size')
            ids = set(db.execute('SELECT converters FROM can_signal_parts WHERE system=? AND did=? AND signal=?',[system,did,signal]).fetchone()[0].split())
            converters = [None] + sorted(map(int, ids))
            for raw in (0,127,255):
                reply = bytes([request[0] + 0x40]) + request[1:] + bytes([raw]) * size
                for converter in converters:
                    result = honda_suite._inspect(db, review, system, did, signal, protocol, reply.hex(), converter)
                    yield {'recipe':f'{system}:{did}:{signal}','protocol':protocol,'request':request.hex().upper(),
                           'reply':reply.hex().upper(),'converter':converter,
                           'expected':{k:result.get(k) for k in ('status','blocked_reasons','decoded','raw')}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root',type=Path,required=True)
    args = parser.parse_args()
    for row in cases(args.root):
        print(json.dumps(row,separators=(',',':'),allow_nan=False))
