"""Recalculate all metrics from stored detections and reviewed rectangles."""
import hashlib
import json
from pathlib import Path
from engine import bench, detect
from engine.graph import cells, evaluate, optimize, utility_regions

ROOT = Path(__file__).resolve().parent
report = json.loads((ROOT/'idspace-results.json').read_text())
manifest = json.loads((ROOT/'idspace-manifest.json').read_text())
records = {r['image']: r for r in manifest['records']}
assert len(records) == len(report['rows']) == 50
assert {r['image'] for r in report['rows']} == set(records)
for path, digest in report['revision'].items():
    assert hashlib.sha256(Path(path).read_bytes()).hexdigest() == digest, path
for row in report['rows']:
    record = records[row['image']]
    assert hashlib.sha256((ROOT/row['image']).read_bytes()).hexdigest() == row['sha256']
    truth = [{**t, 'id': f't{i}', 'confidence': 1} for i,t in enumerate(record['truth'])]
    ref = [{**u,'value':2} for u in record['utility']]
    valued = sum((u['box'][2]-u['box'][0])*(u['box'][3]-u['box'][1]) for u in ref)
    assert len({(m['method'],m['threshold']) for m in row['measurements']}) == 20
    for m in row['measurements']:
        algo, order = bench.METHODS[m['method']]
        found = row['detections']
        cut = optimize(found, 'conference', m['threshold'], algo, utility_regions(found), order)
        masks = [f for f in found if f['id'] in cut['selected']]
        hidden = evaluate(truth+masks,[f['id'] for f in masks],'conference',m['threshold'])['hidden']
        oracle = evaluate(truth,[t['id'] for t in truth if t['id'] in hidden],'conference',m['threshold'])
        loss = sum(cost-area for area,cost in cells({f['id']:f['box'] for f in masks if f['box']},ref).values())
        for key,actual in {'leakage':sum(t['id'] not in hidden for t in truth),'protected':int(oracle['feasible']),
                           'residual':oracle['residual'],'masked':cut['area']/1024**2,'utility':1-loss/valued}.items():
            assert abs(actual-m[key]) < 1e-10, (row['image'],m['threshold'],m['method'],key,actual,m[key])
print('Verified 50 source hashes and 1000 paired measurements')
