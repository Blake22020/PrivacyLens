"""Run unchanged detectors once per image and compare mask selection at fixed thresholds."""
import hashlib
import json
import statistics
import sys
import time
import tempfile
from pathlib import Path

from PIL import Image
from engine import bench, detect
from engine.graph import cells, evaluate, optimize, utility_regions

ROOT = Path(__file__).resolve().parent
MANIFEST = ROOT / 'idspace-manifest.json'
RESULT = ROOT / ('idspace-results.json' if len(sys.argv) == 1 else f'idspace-shard-{sys.argv[1]}.json')
SHARD = int(sys.argv[1]) if len(sys.argv) > 1 else None
THRESHOLDS = (0, 8, 16, 24, 40)

def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

def main():
    data = json.loads(MANIFEST.read_text())
    revision = {str(p): sha(p) for p in (MANIFEST, Path(detect.__file__), Path(bench.__file__), Path('engine/graph.py'), Path('config/risk.json'))}
    revision.update({str(p): sha(p) for p in sorted(detect.MODELS.rglob('*')) if p.is_file() and (p.suffix == '.onnx' or p.name.startswith('inference.'))})
    rows = []
    if RESULT.exists():
        saved = json.loads(RESULT.read_text())
        if saved['revision'] != revision or saved['thresholds'] != list(THRESHOLDS):
            raise ValueError('Inputs changed since checkpoint')
        rows = saved['rows']
    done = {r['image'] for r in rows}
    for index, record in enumerate(data['records']):
        if SHARD is not None and index % 2 != SHARD:
            continue
        if record['image'] in done:
            continue
        path = ROOT / record['image']
        start = time.perf_counter()
        # Pillow JPEG plugin in this environment lacks n_frames. Decode to a
        # temporary PNG with identical RGB pixels, then run the same detector.
        with tempfile.TemporaryDirectory(prefix='idspace-') as temp:
            png = Path(temp) / 'frame.png'
            with Image.open(path) as source:
                source.convert('RGB').save(png)
            image, found, _, ready, _ = detect.analyze(png)
        if not ready:
            raise RuntimeError('Detectors unavailable')
        truth = [{**item, 'id': f't{i}', 'confidence': 1} for i, item in enumerate(record['truth'])]
        ref = [{**u, 'value': 2} for u in record['utility']]
        valued = sum((u['box'][2]-u['box'][0])*(u['box'][3]-u['box'][1]) for u in ref)
        measurements = []
        for threshold in THRESHOLDS:
            for method, (algorithm, order) in bench.METHODS.items():
                cut = optimize(found, 'conference', threshold, algorithm, utility_regions(found), order)
                masks = [f for f in found if f['id'] in cut['selected']]
                hidden = evaluate(truth + masks, [f['id'] for f in masks], 'conference', threshold)['hidden']
                oracle = evaluate(truth, [t['id'] for t in truth if t['id'] in hidden], 'conference', threshold)
                loss = sum(cost-area for area, cost in cells({f['id']:f['box'] for f in masks if f['box']},ref).values())
                measurements.append(dict(threshold=threshold, method=method, leakage=sum(t['id'] not in hidden for t in truth),
                                         protected=int(oracle['feasible']), residual=oracle['residual'],
                                         masked=cut['area']/(image.width*image.height), utility=1-loss/valued,
                                         optimizer_status=cut['status'], optimizer_feasible=cut['feasible']))
        rows.append(dict(image=record['image'],sha256=sha(path),detections=found,
                         detection_seconds=time.perf_counter()-start, measurements=measurements))
        bench.save_report(RESULT, dict(revision=revision, thresholds=THRESHOLDS, rows=rows))
        print(f'{len(rows)}/{len(data["records"])}', flush=True)

if __name__ == '__main__':
    main()
