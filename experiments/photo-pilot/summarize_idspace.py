"""Summarize paired benchmark runs and produce a self-contained SVG chart."""
import json
from pathlib import Path
from statistics import mean

HERE = Path(__file__).resolve().parent
report = json.loads((HERE / 'idspace-results.json').read_text())
if len(report['rows']) != 50 or len({r['image'] for r in report['rows']}) != 50:
    raise SystemExit('The report must contain all 50 distinct images')
methods = ['M1','M2','M3','M4']
summary=[]
for threshold in report['thresholds']:
    for method in methods:
        data=[m for row in report['rows'] for m in row['measurements'] if m['threshold']==threshold and m['method']==method]
        if len(data)!=50: raise ValueError('Missing paired results')
        summary.append({'threshold':threshold,'method':method,'n':len(data), **{key:mean(m[key] for m in data) for key in ('leakage','masked','utility','protected','residual','optimizer_feasible')}})
(HERE/'idspace-summary.json').write_text(json.dumps(summary,indent=2)+'\n')
colors={'M1':'#284b82','M2':'#bc6540','M3':'#399264','M4':'#965eab'}
svg=['<svg xmlns="http://www.w3.org/2000/svg" width="1000" height="570" viewBox="0 0 1000 570">',
     '<rect width="1000" height="570" fill="white"/>',
     '<g font-family="sans-serif" fill="#172238"><text x="70" y="35" font-size="21">IDSpace: маски и полное покрытие документа</text>',
     '<text x="70" y="60" font-size="13">50 снимков · один целый документ на кадр · полезность фона</text>',
     '<path d="M80 90 V460 H760" stroke="#344050" fill="none"/>',
     '<text x="250" y="515" font-size="15">Средняя площадь масок, % изображения</text>',
     '<text transform="translate(22,400) rotate(-90)" font-size="15">Документы полностью закрыты, %</text>']
maxx=max(10, max(x['masked']*100 for x in summary)*1.12)
for i in range(6):
    y=460-i*74; svg.append(f'<path d="M80 {y} H760" stroke="#ddd"/><text x="45" y="{y+4}" font-size="12">{i*20}</text>')
for i in range(6):
    x=80+i*136; svg.append(f'<text x="{x-8}" y="480" font-size="12">{maxx*i/5:.1f}</text>')
for row in summary:
    x=80+680*row['masked']*100/maxx; y=460-370*(1-row['leakage'])
    svg.append(f'<circle cx="{x:.2f}" cy="{y:.2f}" r="7" fill="{colors[row["method"]]}" fill-opacity="0.7"><title>{row["method"]}, τ={row["threshold"]}, маска {row["masked"]*100:.2f}%, документы {(1-row["leakage"])*100:.0f}%</title></circle>')
for i,m in enumerate(methods):
    svg.append(f'<circle cx="800" cy="{110+i*30}" r="6" fill="{colors[m]}"/><text x="815" y="{115+i*30}" font-size="14">{m}</text>')
svg.append('</g></svg>')
(HERE/'idspace-results.svg').write_text('\n'.join(svg)+'\n')
print(json.dumps(summary,ensure_ascii=False,indent=2))
svg=['<svg xmlns="http://www.w3.org/2000/svg" width="1000" height="600" viewBox="0 0 1000 600">',
     '<rect width="1000" height="600" fill="white"/><g font-family="sans-serif" fill="#172238">',
     '<text x="60" y="38" font-size="21">IDSpace: площадь масок при разных порогах</text>',
     '<text x="60" y="62" font-size="13">На каждом пороге во всех методах осталось 50/50 неполностью закрытых рамок</text>',
     '<path d="M80 90 V470 H780" stroke="#344050" fill="none"/>',
     '<text x="300" y="530" font-size="15">Порог риска τ</text>',
     '<text transform="translate(23,385) rotate(-90)" font-size="15">Средняя площадь масок, % изображения</text>']
for i in range(6):
 y=470-i*70; svg.append(f'<path d="M80 {y} H780" stroke="#ddd"/><text x="50" y="{y+4}" font-size="12">{i}</text>')
for threshold in report['thresholds']:
 x=80+700*threshold/40; svg.append(f'<text x="{x-6}" y="490" font-size="12">{threshold}</text>')
for m in methods:
 points=' '.join(f'{80+700*r["threshold"]/40:.1f},{470-70*r["masked"]*100:.1f}' for r in summary if r['method']==m)
 svg.append(f'<polyline points="{points}" fill="none" stroke="{colors[m]}" stroke-width="3" opacity=".8"/>')
 for r in [x for x in summary if x['method']==m]:
  x=80+700*r['threshold']/40; y=470-70*r['masked']*100
  svg.append(f'<circle cx="{x:.1f}" cy="{y:.1f}" r="5" fill="{colors[m]}"><title>{m}, τ={r["threshold"]}: {r["masked"]*100:.3f}%</title></circle>')
for i,m in enumerate(methods):
 svg.append(f'<circle cx="825" cy="{110+i*30}" r="6" fill="{colors[m]}"/><text x="840" y="{115+i*30}" font-size="14">{m}</text>')
svg.append('</g></svg>')
(HERE/'idspace-area.svg').write_text('\n'.join(svg)+'\n')
