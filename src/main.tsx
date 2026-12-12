import { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import type { CSSProperties, KeyboardEvent, PointerEvent } from 'react';
import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { open, save } from '@tauri-apps/plugin-dialog';
import { getCurrentWindow } from '@tauri-apps/api/window';
import evaIcons from 'eva-icons/outline-icons.json';
import './style.css';

const eva = evaIcons as Record<string, string>;
function Icon({name,size=18,className}:{name:string;size?:number;className?:string}) {
  return <svg className={className} width={size} height={size} viewBox="0 0 24 24" aria-hidden="true" focusable="false"
    dangerouslySetInnerHTML={{__html:eva[`${name}-outline`] ?? eva['alert-circle-outline']}}/>;
}

type Box = [number, number, number, number];
type Feature = {id:string; kind:string; box:Box|null; confidence:number; source:string};
type Edge = {ids:string[]; score:number; label:string};
type Result = {selected:string[]; hidden:string[]; initial:number; residual:number; area:number; cost:number; feasible:boolean; edges:Edge[]; status?:string};
type Picture = {name:string; preview:string; width:number; height:number; features:Feature[]; ready:boolean; tags:string[]; notes:string[]; critical:string[]};
type Verified = {preview:string; exportable:boolean; result:Result; verification:{mode:'cached_findings'|'rescan'; passed:boolean; residual:number; findings:number|null; clean_metadata:boolean; sha256:string; notes:string[]; areas:{kind:string;box:Box}[]}};
type Bench = {count:number; scenario:string; threshold:number; split:string; precision:number; recall:number; f1:number; summary:Record<string,Record<string,number>>};
type Policy = Record<string,{label:string; threshold:number}>;
type Choice = {value:string;label:string};

const labels:Record<string,string> = {face:'Лицо', document:'Документ', name:'Имя', address:'Адрес', phone:'Телефон', plate:'Автомобильный номер', qr:'QR-код', secret:'Конфиденциальный текст', metadata:'Метаданные', school:'Учебное заведение', city:'Город', manual:'Ручная маска'};
const initialPolicy:Policy = {conference:{label:'Конференция',threshold:16}, public:{label:'Открытая публикация',threshold:12}, internal:{label:'Внутренний обмен',threshold:24}, social:{label:'Социальные сети',threshold:10}, press:{label:'СМИ и пресс-релиз',threshold:12}, education:{label:'Учебный материал',threshold:16}, archive:{label:'Долгое хранение',threshold:20}};
const maskChoices:Choice[] = [{value:'adaptive',label:'Авто по содержимому'},{value:'solid',label:'Сплошная маска'},{value:'pixelate',label:'Пикселизация'},{value:'blur',label:'Размытие'}];
const number = (value:number) => new Intl.NumberFormat('ru', {maximumFractionDigits:2}).format(value);
const percent = (value:number) => number(100*value) + '%';
const call = <T,>(action:string, args:Record<string,unknown> = {}) => invoke<T>('engine', {action,args});
const styleBox = ([l,t,r,b]:Box, image:Picture) => ({left:l/image.width*100+'%', top:t/image.height*100+'%', width:(r-l)/image.width*100+'%', height:(b-t)/image.height*100+'%'});

function Graph({features,result,active,onSelect}:{features:Feature[];result:Result;active:string;onSelect:(id:string)=>void}) {
  const svg=useRef<SVGSVGElement>(null);
  const drag=useRef<string|null>(null);
  const [positions,setPositions]=useState<Record<string,{x:number;y:number}>>({});
  const edges=result.edges.filter(e=>e.ids.length>1);
  const key=features.map(f=>f.id).join('|')+';'+edges.map(e=>e.ids.join(',')+e.label).join('|');
  useEffect(()=>{
    const nodes=[...features.map(f=>f.id),...edges.map((_,i)=>'edge-'+i)];
    const points=Object.fromEntries(nodes.map((id,i)=>[id,{x:400+160*Math.cos(i*2.4),y:200+130*Math.sin(i*2.4),vx:0,vy:0}]));
    let frame=0,steps=0;
    function tick(){
      for(const id of nodes){const p=points[id]; if(drag.current===id) continue; p.vx+=(400-p.x)*.0008;p.vy+=(200-p.y)*.0008;
        for(const other of nodes){if(id===other)continue;const q=points[other],dx=p.x-q.x,dy=p.y-q.y,d=Math.max(20,Math.hypot(dx,dy));p.vx+=dx/d*240/(d*d);p.vy+=dy/d*240/(d*d)}
      }
      edges.forEach((edge,i)=>edge.ids.forEach(id=>{const p=points[id],q=points['edge-'+i];if(!p||!q)return;const dx=q.x-p.x,dy=q.y-p.y,d=Math.max(1,Math.hypot(dx,dy)),force=(d-110)*.003;if(drag.current!==id){p.vx+=dx/d*force;p.vy+=dy/d*force}if(drag.current!=='edge-'+i){q.vx-=dx/d*force;q.vy-=dy/d*force}}));
      for(const id of nodes){const p=points[id];if(drag.current===id)continue;p.vx*=.91;p.vy*=.91;p.x=Math.max(45,Math.min(755,p.x+p.vx));p.y=Math.max(30,Math.min(370,p.y+p.vy))}
      setPositions(Object.fromEntries(nodes.map(id=>[id,{x:points[id].x,y:points[id].y}])));
      ++steps; frame=requestAnimationFrame(tick);
    }
    frame=requestAnimationFrame(tick);
    const move=(event:globalThis.PointerEvent)=>{if(!drag.current||!svg.current)return;const pt=svg.current.createSVGPoint();pt.x=event.clientX;pt.y=event.clientY;const matrix=svg.current.getScreenCTM();if(!matrix)return;const p=pt.matrixTransform(matrix.inverse()),node=points[drag.current];if(node){node.x=p.x;node.y=p.y;node.vx=0;node.vy=0;steps=0}};
    const up=()=>{drag.current=null};window.addEventListener('pointermove',move);window.addEventListener('pointerup',up);
    return ()=>{cancelAnimationFrame(frame);window.removeEventListener('pointermove',move);window.removeEventListener('pointerup',up)};
  },[key]);
  return <section className="graph-panel"><p>Перетаскивайте точки. Маленькие точки показывают связи признаков.</p><svg ref={svg} className="risk-graph" viewBox="0 0 800 400" role="img" aria-label="Граф признаков и их связей">
    {edges.flatMap((e,i)=>e.ids.map(id=>{const p=positions[id],q=positions['edge-'+i];return p&&q?<line key={i+id} x1={p.x} y1={p.y} x2={q.x} y2={q.y} className={e.ids.some(id=>result.hidden.includes(id))?'inactive':''}/>:null}))}
    {edges.map((e,i)=>{const p=positions['edge-'+i];return p&&<g key={'edge-'+i} transform={`translate(${p.x} ${p.y})`} onPointerDown={()=>{drag.current='edge-'+i}}><title>{e.label} · {number(e.score)} балл.</title><circle className="graph-edge-node" r="6"/></g>})}
    {features.map(f=>{const p=positions[f.id];return p&&<g key={f.id} transform={`translate(${p.x} ${p.y})`} tabIndex={0} role="button" aria-label={`${labels[f.kind]} ${f.id}`} onKeyDown={e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();onSelect(f.id)}}} onPointerDown={()=>{drag.current=f.id}} onClick={()=>onSelect(f.id)}><circle className={'graph-node '+(active===f.id?'active ':'')+(result.hidden.includes(f.id)?'hidden':'')} r="12"/><text y="27" textAnchor="middle">{labels[f.kind]} · {f.id}</text></g>})}
  </svg>{!edges.length&&<p>Связи не обнаружены.</p>}</section>;
}

function SelectMenu({id,label,value,options,onChange,disabled=false}:{id:string;label:string;value:string;options:Choice[];onChange:(value:string)=>void;disabled?:boolean}) {
  const [open,setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const current = Math.max(0,options.findIndex(option=>option.value===value));
  const selected = options[current];

  useEffect(()=>{
    if(!open) return;
    const closeOutside=(event:globalThis.PointerEvent)=>{if(!root.current?.contains(event.target as Node))setOpen(false)};
    document.addEventListener('pointerdown',closeOutside);
    return ()=>document.removeEventListener('pointerdown',closeOutside);
  },[open]);
  useEffect(()=>{if(disabled)setOpen(false)},[disabled]);

  function focusOption(index:number) {
    requestAnimationFrame(()=>root.current?.querySelectorAll<HTMLButtonElement>('[role="option"]')[index]?.focus());
  }
  function keyOnTrigger(event:KeyboardEvent<HTMLButtonElement>) {
    if(event.key==='ArrowDown'||event.key==='ArrowUp'){
      event.preventDefault();
      setOpen(true);
      focusOption(current);
    } else if(event.key==='Escape') setOpen(false);
  }
  function keyOnOption(event:KeyboardEvent<HTMLButtonElement>,index:number) {
    const last=options.length-1;
    const next=event.key==='ArrowDown'?Math.min(last,index+1):event.key==='ArrowUp'?Math.max(0,index-1):event.key==='Home'?0:event.key==='End'?last:-1;
    if(next>=0){event.preventDefault();focusOption(next)}
    if(event.key==='Escape'){event.preventDefault();setOpen(false);trigger.current?.focus()}
  }
  function choose(next:string) {
    onChange(next);
    setOpen(false);
    requestAnimationFrame(()=>trigger.current?.focus());
  }

  return <div className="field-control" ref={root} onBlur={event=>{if(!event.currentTarget.contains(event.relatedTarget as Node))setOpen(false)}}>
    <span className="field-label" id={id+'-label'}>{label}</span>
    <div className={'select-menu '+(open?'open':'')}>
      <button ref={trigger} id={id} type="button" className="select-trigger" role="combobox" aria-labelledby={id+'-label'} aria-haspopup="listbox" aria-expanded={open} aria-controls={id+'-menu'} disabled={disabled} onClick={()=>setOpen(!open)} onKeyDown={keyOnTrigger}>
        <span>{selected?.label ?? value}</span><Icon name="arrow-down" size={16}/>
      </button>
      {open&&<div className="select-popover" id={id+'-menu'} role="listbox" aria-label={label}>
        {options.map((option,index)=><button key={option.value} type="button" role="option" aria-selected={option.value===value} className={option.value===value?'selected':''} onClick={()=>choose(option.value)} onKeyDown={event=>keyOnOption(event,index)}>
          <span>{option.label}</span>{option.value===value&&<Icon name="checkmark" size={16}/>}
        </button>)}
      </div>}
    </div>
  </div>;
}

function App() {
  const [dark,setDark] = useState(()=>localStorage.getItem('privacy-theme') === 'dark');
  const [advanced,setAdvanced] = useState(false);
  const [metadataOpen,setMetadataOpen] = useState(false);
  const [tab,setTab] = useState<'studio'|'bench'>('studio');
  const [policy,setPolicy] = useState(initialPolicy);
  const [scenario,setScenario] = useState('conference');
  const [threshold,setThreshold] = useState(16);
  const [method,setMethod] = useState('exact');
  const [maskStyle,setMaskStyle] = useState('adaptive');
  const [image,setImage] = useState<Picture>();
  const [result,setResult] = useState<Result>();
  const [checked,setChecked] = useState<Verified>();
  const [selected,setSelected] = useState<string[]>([]);
  const [manual,setManual] = useState<Box[]>([]);
  const [active,setActive] = useState('');
  const [view,setView] = useState<'before'|'after'|'compare'>('before');
  const [inspector,setInspector] = useState<'features'|'graph'>('features');
  const [draw,setDraw] = useState(false);
  const [draft,setDraft] = useState<Box>();
  const [split,setSplit] = useState(50);
  const [busy,setBusy] = useState('');
  const [message,setMessage] = useState('');
  const [error,setError] = useState('');
  const [benchmark,setBenchmark] = useState<Bench>();
  const [progress,setProgress] = useState<{done:number;total:number}>();
  const [count,setCount] = useState(20);
  const [subset,setSubset] = useState('all');
  const [manifest,setManifest] = useState('');
  const pointer = useRef<[number,number] | null>(null);
  const features = [...(image?.features ?? []), ...manual.map((box,i)=>({id:'m'+i,kind:'manual',box,confidence:1,source:'Ручная маска'}))];
  const options = {scenario,threshold,method,mask_style:maskStyle,manual,selected};
  const sliderStyle={'--range-progress':`${Math.min(100,threshold/40*100)}%`} as CSSProperties;

  useEffect(()=>{ document.documentElement.dataset.theme=dark?'dark':'light'; localStorage.setItem('privacy-theme',dark?'dark':'light'); },[dark]);
  useEffect(()=>{ void call<Policy>('settings').then(settings=>{
    setPolicy(settings);
    setThreshold(settings.conference.threshold);
  }).catch(e=>setError(String(e))); },[]);
  useEffect(()=>{
    const unsubscribe=listen<{done:number;total:number}>('benchmark-progress',event=>setProgress(event.payload));
    void unsubscribe.catch(e=>setError(String(e)));
    return ()=>{void unsubscribe.then(unlisten=>unlisten()).catch(()=>{})};
  },[]);
  useEffect(()=>{
    if (!image) return;
    let valid = true;
    const timer = window.setTimeout(()=>{
      void call<Verified>('prepare',{scenario,threshold,selected,manual,mask_style:maskStyle}).then(value=>{
        if (!valid) return;
        setResult(value.result);
        setChecked(value);
      }).catch(e=>{if(valid) setError(String(e))});
    },180);
    return ()=>{valid=false; window.clearTimeout(timer)};
  },[image,scenario,threshold,selected,manual,maskStyle]);

  function invalidate() {
    setChecked(undefined);
    setMessage('');
  }
  async function job(label:string, action:()=>Promise<void>) {
    setError(''); setMessage(''); setBusy(label);
    try { await action(); } catch(e) { setError(String(e)); } finally {setBusy('');}
  }
  function load(path?:string) {
    return job('Анализ изображения…',async()=>{
      const picture = await call<Picture>('load',{path});
      setView('before'); setDraw(false); setImage(picture); setManual([]); setResult(undefined); setActive(''); setInspector('features');
      setSelected(picture.features.filter(f=>picture.critical.includes(f.kind)).map(f=>f.id));
      invalidate();
    });
  }
  async function choose() {
    try {
      const path = await open({multiple:false,filters:[{name:'Изображения',extensions:['png','jpg','jpeg','webp','bmp','tif','tiff']}]});
      if (typeof path==='string') void load(path);
    } catch (e) {setError(String(e))}
  }
  function optimize() {
    void job('Оптимизация масок…',async()=>{
      invalidate();
      const cut = await call<Result>('optimize',options);
      if (!cut.feasible || ['UNKNOWN','INFEASIBLE','MODEL_INVALID'].includes(cut.status ?? '')) {
        throw new Error('Решатель не нашёл допустимого набора масок. Статус '+cut.status);
      }
      setSelected(cut.selected.filter(id=>!id.startsWith('m')));
      setDraw(false); setView('after');
      setMessage(cut.status==='FEASIBLE'?'Допустимое решение найдено. Оптимальность не доказана.':'Маски рассчитаны. Проверьте результат.');
    });
  }
  function verify() {
    void job('Повторное распознавание PNG…',async()=>{
      const value = await call<Verified>('verify',options);
      setChecked(value); setView('after'); setDraw(false);
    });
  }
  async function exportFile(bench=false) {
    await job('Экспорт…',async()=>{
      const path = await save({defaultPath:bench?'privacybench.json':'privacylens.zip',filters:bench?
        [{name:'JSON',extensions:['json']},{name:'CSV',extensions:['csv']}]:
        [{name:'Изображение и отчёт',extensions:['zip']},{name:'Изображение',extensions:['png']}]});
      if (!path) return;
      await call(bench?'save_bench':'export',{path});
      setMessage('Файл сохранён.');
    });
  }

  function coordinates(event:PointerEvent<HTMLDivElement>):[number,number] {
    const rect=event.currentTarget.getBoundingClientRect();
    const relative=(value:number)=>Math.max(0,Math.min(1,value));
    return [Math.round(image!.width*relative((event.clientX-rect.left)/rect.width)),Math.round(image!.height*relative((event.clientY-rect.top)/rect.height))];
  }
  function pointerBox(event:PointerEvent<HTMLDivElement>):Box|undefined {
    if (!pointer.current) return;
    const [x,y]=coordinates(event), [a,b]=pointer.current;
    return [Math.min(x,a),Math.min(y,b),Math.max(x,a),Math.max(y,b)];
  }

  function moveEmptyGlow(event:PointerEvent<HTMLDivElement>) {
    if(image) return;
    const rect=event.currentTarget.getBoundingClientRect();
    event.currentTarget.style.setProperty('--pointer-x',`${event.clientX-rect.left}px`);
    event.currentTarget.style.setProperty('--pointer-y',`${event.clientY-rect.top}px`);
  }

  function editMask(index:number, coordinate:number, value:number) {
    if (value===manual[index][coordinate]) return;
    const box = [...manual[index]] as Box;
    box[coordinate]=Math.round(value);
    if (!image || !(0<=box[0]&&box[0]<box[2]&&box[2]<=image.width&&0<=box[1]&&box[1]<box[3]&&box[3]<=image.height)) {
      setError('Координаты маски должны задавать прямоугольник внутри изображения.');
      return;
    }
    setError('');
    invalidate();
    setManual(manual.map((mask,i)=>i===index?box:mask));
  }
  const maskIndex=manual.findIndex((_,index)=>'m'+index===active);
  const maskKeys=new Set(features.filter(f=>f.box&&(f.kind==='manual'||selected.includes(f.id))).map(f=>String(f.box)));
  const residualMasks=checked && !checked.exportable
    ? checked.verification.areas.map(area=>area.box).filter(box=>{
      const key=String(box);
      if(maskKeys.has(key)) return false;
      maskKeys.add(key);
      return true;
    })
    : [];

  return <div className="shell">
    <header className="top">
      <div className="brand" data-tauri-drag-region="true">
        <span className="logo" data-tauri-drag-region="true">
          <svg viewBox="0 0 32 32" fill="none" aria-hidden="true">
            <path className="logo-shield" d="M16 3C19.2 5.2 22.9 6.7 27 7.5v7c0 6.4-4.1 11.6-11 14.5C9.1 26.1 5 20.9 5 14.5v-7C9.1 6.7 12.8 5.2 16 3Z"/>
            <path className="logo-eye" d="M8.8 15.8s2.7-4.2 7.2-4.2 7.2 4.2 7.2 4.2-2.7 4.2-7.2 4.2-7.2-4.2-7.2-4.2Z"/>
            <circle className="logo-pupil" cx="16" cy="15.8" r="2.25"/>
          </svg>
        </span>
        <span data-tauri-drag-region="true">PrivacyLens</span>
      </div>
      <nav aria-label="Разделы"><button className={tab==='studio'?'current':''} onClick={()=>setTab('studio')}><Icon name="search" size={17}/> Анализ</button><button className={tab==='bench'?'current':''} onClick={()=>setTab('bench')}><Icon name="bar-chart" size={17}/> Исследование</button></nav>
      <div className="drag-spacer" data-tauri-drag-region="true"/>
      <div className="header-actions"><button className="theme-toggle" onClick={()=>setDark(!dark)} aria-label={dark?'Включить светлую тему':'Включить тёмную тему'} aria-pressed={dark}><span className="theme-icon"><Icon className={dark?'theme-icon-sun visible':'theme-icon-sun'} name="sun" size={18}/><Icon className={dark?'theme-icon-moon':'theme-icon-moon visible'} name="moon" size={17}/></span></button>
        <div className="window-controls" aria-label="Управление окном"><button className="window-control" aria-label="Свернуть окно" onClick={()=>void getCurrentWindow().minimize()}><Icon name="minus" size={15}/></button><button className="window-control" aria-label="Развернуть или восстановить окно" onClick={()=>void getCurrentWindow().toggleMaximize()}><Icon name="square" size={13}/></button><button className="window-control close-control" aria-label="Закрыть окно" onClick={()=>void getCurrentWindow().close()}><Icon name="close" size={15}/></button></div>
      </div>
    </header>
    <main>
      <div className="heading"><div><h1>{tab==='studio'?'Защита изображения':'Исследование'}</h1>
        <p>{tab==='studio'?'Откройте изображение, проверьте маски и сохраните результат.':'Сравнение методов на размеченных изображениях.'}</p></div>
        {tab==='studio'&&<button className="primary" disabled={!!busy} onClick={choose}><Icon name="folder" size={17}/> Открыть изображение</button>}
      </div>
      {(busy||error||message)&&<div className={'notice '+(error?'error':'')} role={error?'alert':'status'}>{error?<Icon name="alert-triangle" size={18}/>:busy?<span className="spinner"/>:<Icon name="checkmark" size={18}/>} {error||busy||message}</div>}
      {tab==='studio'?<>
        <div className="workspace">
          <section className="canvas-card">
            <div className="canvas-toolbar"><div className="file-label"><Icon name="image" size={18}/><span><b>{image?.name ?? 'Изображение'}</b><small>{image ? image.width+' × '+image.height+' px' : 'PNG, JPEG, WebP, BMP, TIFF'}</small></span></div>
            {image&&<div className="segmented" aria-label="Вид изображения">
              <button className={view==='before'?'chosen':''} aria-pressed={view==='before'} onClick={()=>setView('before')}>До</button>
              <button className={view==='after'?'chosen':''} aria-pressed={view==='after'} disabled={!checked} onClick={()=>{setView('after');setDraw(false)}}>После</button>
              <button className={view==='compare'?'chosen':''} aria-pressed={view==='compare'} disabled={!checked} onClick={()=>{setView('compare');setDraw(false)}}>Сравнить</button>
            </div>}</div>
            <div className={'canvas '+(!image?'empty-canvas':'')} onPointerMove={moveEmptyGlow} onPointerLeave={e=>{e.currentTarget.style.setProperty('--pointer-x','50%');e.currentTarget.style.setProperty('--pointer-y','50%')}}>
              {image?<div className={'image-frame '+(draw?'drawing':'')} style={{width:`min(100%, ${500*image.width/image.height}px)`}}
                onPointerDown={e=>{if(draw&&!busy&&e.button===0){pointer.current=coordinates(e);e.currentTarget.setPointerCapture(e.pointerId)}}}
                onPointerMove={e=>{if(pointer.current)setDraft(pointerBox(e))}}
                onPointerUp={e=>{const box=pointerBox(e);pointer.current=null;setDraft(undefined);if(box&&box[2]-box[0]>=3&&box[3]-box[1]>=3){invalidate();setManual([...manual,box]);setActive('m'+manual.length)}}}
                onPointerCancel={()=>{pointer.current=null;setDraft(undefined)}}>
                <img draggable={false} src={view==='after'&&checked?checked.preview:image.preview} alt={view==='after'&&checked?'Обезличенное изображение':'Исходное изображение'}/>
                {(view==='before'||!checked)&&features.filter(f=>f.box).map(f=><button key={f.id} title={labels[f.kind]} aria-label={labels[f.kind]+' '+f.id} className={'bbox '+(active===f.id?'active ':'')+(result?.hidden.includes(f.id)?'masked':'')} disabled={draw} style={styleBox(f.box!,image)} onClick={()=>setActive(f.id)}>{f.id}</button>)}
                {view==='after'&&checked?.verification.areas.map(({kind,box},index)=><span
                  key={kind+index} className="bbox residual-box" style={styleBox(box,image)}
                  title={'Повторно найдено · '+labels[kind]}>{labels[kind]}</span>)}
                {draft&&<div className="bbox draft" style={styleBox(draft,image)}/>}
                {view==='compare'&&checked&&<><img className="compare-img" style={{clipPath:`inset(0 0 0 ${split}%)`}} src={checked.preview} alt="Результат"/><span className="divider" style={{left:split+'%'}}/></>}
              </div>:<div className="empty"><span className="empty-icon"><Icon name="image" size={36}/></span><h2>Откройте изображение</h2><p>Выберите файл для проверки.</p><button className="secondary" disabled={!!busy} onClick={()=>void load()}><Icon name="camera" size={17}/> Открыть учебный пример</button></div>}
              {view==='compare'&&checked&&<input className="compare-range" type="range" min="0" max="100" value={split} aria-label="Граница сравнения" onChange={e=>setSplit(Number(e.target.value))}/>}
            </div>
            <div className="canvas-footer">
              <button className={draw?'secondary toggled':'secondary'} disabled={!image||!!busy} aria-pressed={draw} onClick={()=>{setDraw(!draw);setView('before')}}><Icon name="crop" size={17}/> Ручная маска</button>
              {maskIndex>=0&&<button className="icon-btn" aria-label="Удалить ручную маску" disabled={!!busy} onClick={()=>{invalidate();setManual(manual.filter((_,i)=>i!==maskIndex));setActive('')}}><Icon name="trash-2" size={17}/></button>}
              <small>{draw?'Протяните рамку на изображении':image?'Выберите рамку или признак в списке':''}</small>
            </div>
            {maskIndex>=0&&<div className="mask-editor" role="group" aria-label="Границы ручной маски">
              {['Слева','Сверху','Справа','Снизу'].map((label,coordinate)=><label key={label}>{label}<input
                type="number" step="1" min="0" max={coordinate%2?image?.height:image?.width} disabled={!!busy}
                key={active+':'+manual[maskIndex][coordinate]} defaultValue={manual[maskIndex][coordinate]}
                onKeyDown={event=>{if(event.key==='Enter')event.currentTarget.blur()}}
                onBlur={event=>{const input=event.currentTarget;editMask(maskIndex,coordinate,input.valueAsNumber);input.value=String(manual[maskIndex][coordinate]);}}/></label>)}
            </div>}
          </section>
          <aside className="side"><div className="workflow"><span className="workflow-label">{!image?'Начало':checked?.exportable?'Всё готово':checked?'Проверьте находки':'Следующий шаг'}</span><strong>{!image?'Откройте изображение':checked?.exportable?'Сохраните результат':checked?'Уточните маски':'Подберите маски'}</strong><p>{!image?'Поддерживаются PNG, JPEG, WebP, BMP и TIFF.':checked?.exportable?'Изображение и отчёт сохранятся вместе.':checked?(checked.verification.mode==='rescan'?'Посмотрите итог повторного сканирования.':'Проверьте порог риска и обязательные маски.'):'Выберите условия публикации и рассчитайте маски.'}</p></div>
            <section className="panel settings"><h2><Icon name="eye" size={19}/> Публикация</h2>
              <SelectMenu id="scenario-select" label="Сценарий" value={scenario} options={Object.entries(policy).map(([value,p])=>({value,label:p.label}))} disabled={!!busy} onChange={value=>{invalidate();setScenario(value);setThreshold(policy[value].threshold)}}/>
              <div className="risk-range"><div className="range-head"><label htmlFor="threshold">Допустимый риск</label><strong>{number(threshold)} баллов</strong></div><input style={sliderStyle} id="threshold" type="range" min="0" max="40" step="1" value={Math.min(40,threshold)} disabled={!!busy} onChange={e=>{invalidate();setThreshold(Number(e.target.value))}}/><div className="range-ends"><span>Строже</span><span>Мягче</span></div></div>
              <SelectMenu id="mask-style-select" label="Как скрыть" value={maskStyle} options={maskChoices} disabled={!!busy} onChange={value=>{invalidate();setMaskStyle(value)}}/><small className="mask-hint">{maskStyle==='adaptive'?'Эффект подбирается для каждой области.':maskStyle==='solid'?'Цвет заливки подбирается для каждой маски по её окружению.':'Эффект на всех масках. Проверьте, остались ли читаемые детали.'}</small>
              <button className="advanced-toggle" aria-expanded={advanced} onClick={()=>setAdvanced(!advanced)}>{advanced?'Скрыть настройки':'Алгоритм расчёта'} <span>{advanced?'−':'+'}</span></button>{advanced&&<div className="advanced-fields">

                <SelectMenu id="method-select" label="Алгоритм расчёта" value={method} options={[{value:'exact',label:'Точный · CP-SAT'},{value:'greedy',label:'Быстрый · жадный'}]} disabled={!!busy} onChange={setMethod}/>
              </div>}
              <button className="primary full" disabled={!image||!!busy} onClick={optimize}><Icon name="flash" size={16}/> Рассчитать маски</button>
            </section>
            {image&&<section className="panel risk"><h2><Icon name="shield" size={19}/> Оценка риска <span title="Сценарный балл по эвристической модели"><Icon name="question-mark-circle" size={15}/></span></h2>
              <div className="metrics"><div><small>Исходный</small><strong>{result?number(result.initial):'—'}</strong></div><div><small>После масок</small><strong className={result?.feasible?'good':''}>{result?number(result.residual):'—'}</strong></div></div>
              <div className="meter" aria-hidden="true"><i style={{width:(result?Math.min(100,result.residual/Math.max(1,threshold,result.initial)*100):0)+'%'}}/></div>
              <small>{result?(result.feasible?'Порог соблюдён по модели':'Требуется скрыть дополнительные данные'):'Оценка появится после анализа'}</small>
            </section>}
          </aside>
        </div>
        {image&&<section className="panel findings"><div className="find-head"><h2>Результаты анализа <span className="count">{features.length}</span></h2>
          <div className="segmented"><button className={inspector==='features'?'chosen':''} onClick={()=>setInspector('features')}>Признаки</button><button className={inspector==='graph'?'chosen':''} onClick={()=>setInspector('graph')}><Icon name="share" size={15}/> Гиперграф</button></div></div>
          {inspector==='graph'&&result?<Graph features={features} result={result} active={active} onSelect={id=>{setActive(id);setView('before')}}/>:<div className="feature-grid">{features.map(f=><div key={f.id} className={'feature '+(active===f.id?'active':'')}>
            <button className="feature-name" onClick={()=>{setActive(f.id);setView('before')}}><span><b>{labels[f.kind]}</b><small>{f.id} · Показать на изображении</small></span></button>
            <label className="mask-toggle"><input type="checkbox" checked={f.kind==='manual'||f.kind==='metadata'||selected.includes(f.id)} disabled={!!busy||f.kind==='manual'||f.kind==='metadata'} onChange={e=>{invalidate();setSelected(e.target.checked?[...selected,f.id]:selected.filter(id=>id!==f.id))}}/><span>{f.kind==='manual'||f.kind==='metadata'||selected.includes(f.id)?'Скрыть':'Оставить'}</span></label>
            {image.critical.includes(f.kind)&&<small className="required">Скрытие обязательно</small>}
          </div>)}{!features.length&&<p>Признаки не обнаружены. Проверьте изображение вручную.</p>}</div>}
          {!!image.tags.length&&<div className="metadata"><button className="advanced-toggle" aria-expanded={metadataOpen} onClick={()=>setMetadataOpen(!metadataOpen)}>Метаданные <span>{metadataOpen?'−':'+'}</span></button>{metadataOpen&&<p>{image.tags.join(', ')}</p>}</div>}
          {!!image.notes.length&&<p className="muted">{image.notes.join(' ')}</p>}
        </section>}
        {image&&<section className="panel output"><div><h2><Icon name="shield" size={19}/> Экспорт</h2>
          <p role="status">{!checked?'Подготавливаем результат…':checked.verification.mode==='rescan'
            ? checked.exportable?'Повторное сканирование пройдено.':'Результат не прошёл повторное сканирование. Уточните маски.'
            : checked.exportable?'PNG готов. Риск рассчитан по первому сканированию.'
            : !image.ready?'Для экспорта нужны все модели распознавания.':!checked.verification.clean_metadata?'Не удалось проверить структуру PNG.':'Закройте обязательные области и снизьте риск до допустимого.'}</p>
          {checked?.verification.mode==='rescan'&&<p>Остаточный риск: {number(checked.verification.residual)} · находок: {checked.verification.findings}</p>}</div>
          <div className="output-actions">
            {!!residualMasks.length&&<button className="secondary" disabled={!!busy} onClick={()=>{
              invalidate();
              setManual([...manual,...residualMasks]);
              setActive('m'+manual.length);
            }}><Icon name="crop" size={17}/> Закрыть повторные находки</button>}
            <button className="secondary" disabled={!checked||!!busy} onClick={verify}><Icon name="search" size={17}/> Сканировать результат</button>
            <button className="primary" disabled={!checked?.exportable||!!busy} onClick={()=>void exportFile()}><Icon name="download" size={17}/> Экспорт</button>
          </div>
        </section>}
      </>:<>
        <section className="panel bench-controls"><div><h2><Icon name="bar-chart" size={19}/> PrivacyBench</h2><p>Встроенный воспроизводимый корпус содержит 400 синтетических изображений. Можно выбрать собственный manifest.json.</p></div>
          <div className="bench-fields">
            <button className="secondary" disabled={!!busy} onClick={()=>void job('Выбор корпуса…',async()=>{const p=await open({filters:[{name:'Манифест',extensions:['json']}]}); if(typeof p==='string'){setManifest(p);setBenchmark(undefined)}})}><Icon name="folder" size={16}/> {manifest?'Сменить корпус':'Выбрать корпус'}</button>
            {manifest&&<button className="secondary" disabled={!!busy} onClick={()=>{setManifest('');setBenchmark(undefined)}}>Встроенный корпус</button>}
            <SelectMenu id="bench-scenario" label="Сценарий" value={scenario} options={Object.entries(policy).map(([value,p])=>({value,label:p.label}))} disabled={!!busy} onChange={value=>{invalidate();setScenario(value);setThreshold(policy[value].threshold)}}/>
            <label className="bench-threshold">Допустимый риск <strong>{number(threshold)}</strong><input style={sliderStyle} type="range" min="0" max="40" step="1" value={Math.min(40,threshold)} disabled={!!busy} onChange={e=>{invalidate();setThreshold(Number(e.target.value))}}/></label>
            <SelectMenu id="bench-subset" label="Выборка" value={subset} options={[{value:'all',label:'Весь корпус'},{value:'test',label:'Тестовая'},{value:'calibration',label:'Калибровочная'}]} disabled={!!busy} onChange={setSubset}/>
            <label>Лимит<input type="number" min="1" max="400" value={count} disabled={!!busy} onChange={e=>setCount(Math.max(1,Math.min(400,Number(e.target.value))))}/></label>
            <button className="primary" disabled={!!busy} onClick={()=>void job('Эксперимент выполняется…',async()=>{
              setProgress({done:0,total:count});
              try {setBenchmark(await call<Bench>('bench',{manifest,count,threshold,scenario,split:subset}));}
              finally {setProgress(undefined);}
            })}><Icon name="arrow-upward" size={17}/> Запустить</button>
          </div>
          {progress&&<div className="bench-progress"><progress value={progress.done} max={progress.total} aria-label="Прогресс эксперимента"/><span>{progress.done} / {progress.total}</span></div>}
        </section>
        {benchmark&&<section className="panel bench-results"><div className="find-head"><h2>Результаты · {benchmark.count} изображений</h2><button className="secondary" disabled={!!busy} onClick={()=>void exportFile(true)}><Icon name="download" size={16}/> Экспорт метрик</button></div>
          <p>{policy[benchmark.scenario]?.label} · порог {number(benchmark.threshold)} · {{all:'весь корпус',test:'тестовая выборка',calibration:'калибровочная выборка'}[benchmark.split]}</p>
          <div className="bench-metrics">{(['precision','recall','f1'] as const).map(key=><div key={key}><small>{{precision:'Precision',recall:'Recall',f1:'F1-score'}[key]}</small><strong>{percent(benchmark[key])}</strong></div>)}</div>
          <div className="chart-grid">{([['masked','Площадь скрытия'],['utility','Сохранённая информативность'],['protected','Защита по разметке']] as const).map(([key,title])=><div className="chart" key={key}><h3>{title}</h3>{Object.entries(benchmark.summary).map(([m,v])=><div className="bar-row" key={m}><span>{m}</span><div><i style={{width:percent(v[key]).replace(',','.')}}/></div><b>{percent(v[key])}</b></div>)}</div>)}</div>
          <div className="graph-scroll"><table><thead><tr><th>Метод</th><th>Утечки / кадр</th><th>Балл по разметке</th><th>Допустимо по модели</th><th>мс / кадр</th><th>Пик RSS, МиБ</th></tr></thead><tbody>{Object.entries(benchmark.summary).map(([m,v])=><tr key={m}><td>{m}</td><td>{number(v.leakage)}</td><td>{number(v.oracle_risk)}</td><td>{percent(v.optimizer_feasible)}</td><td>{number(v.milliseconds)}</td><td>{number(v.peak_rss_mib)}</td></tr>)}</tbody></table></div>
        </section>}

      </>}
    </main>
  </div>;
}

createRoot(document.getElementById('root')!).render(<App/>);
