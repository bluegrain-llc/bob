"""Operator-only compact synthetic/source lookup parity evidence, no vehicle I/O."""
import argparse
import hashlib
import json
import os
from pathlib import Path

from . import catalog, toyota_catalog, toyota_vehicle


def build(root):
    path=root/'toyota-vehicle-oracle.jsonl'
    temporary=path.with_suffix('.build.jsonl')
    cases=0
    with toyota_vehicle.source(root) as (db,review,provenance),temporary.open('w',encoding='utf-8') as stream:
        vehicles=list(db.execute('SELECT r.name,v.vehicle_type FROM vehicle_definitions v JOIN search_regions r ON r.id=v.region_id ORDER BY r.name,v.vehicle_type'))
        def record(args):
            nonlocal cases
            result=toyota_vehicle.lookup(db,review,provenance,**args)
            raw=json.dumps(result,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode()
            stream.write(json.dumps({'args':args,'expected_sha256':hashlib.sha256(raw).hexdigest()},separators=(',',':'))+'\n')
            cases+=1
            return result['next_offset']
        for region,identifier in vehicles:
            offset=0
            while offset is not None:
                offset=record(dict(operation='connections',region=region,query='',vehicle_type=identifier,offset=offset))
        for region in ('NA','EU','JP'):
            for query in ('Camry','Corolla','Rav4','%_',''):
                offset=0
                while offset is not None:
                    offset=record(dict(operation='vehicles',region=region,query=query,vehicle_type=None,offset=offset))
    os.replace(temporary,path)
    result={'source_vehicle_records':len(vehicles),'cases':cases,'sha256':toyota_catalog.sha(path),
        'review_sha256':toyota_catalog.sha(toyota_vehicle.REVIEW_PATH),
        'python_sha256':toyota_catalog.sha(Path(toyota_vehicle.__file__)),
        'vehicle_IO':False,'source_code_executed':False,'vehicle_fitment_established':False}
    catalog.save(root/'toyota-vehicle-oracle-build.json',result)
    return result


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root',type=Path,default=catalog.DEFAULT_ROOT)
    args=parser.parse_args()
    print(json.dumps(build(args.root),indent=2))
