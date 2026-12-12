import { useRef, type PointerEvent } from 'react';
import mountain from './assets/photo-809.webp';
import shore from './assets/photo-640.webp';
import fjord from './assets/photo-507.webp';

// A miniature version of the editor's mask. The lower-resolution image
// matches the original underneath, even while the selection moves.
export function PhotoStack() {
  const pixels = useRef<HTMLCanvasElement>(null);

  function track(event:PointerEvent<HTMLDivElement>) {
    if (event.pointerType !== 'mouse' || matchMedia('(prefers-reduced-motion: reduce)').matches) return;
    const rect = event.currentTarget.getBoundingClientRect();
    const x = (event.clientX - rect.left) / rect.width;
    const y = (event.clientY - rect.top) / rect.height;
    event.currentTarget.style.setProperty('--x', Math.max(19,Math.min(81,100*x))+'%');
    event.currentTarget.style.setProperty('--y', Math.max(28,Math.min(72,100*y))+'%');
  }

  return <div className="prints" aria-hidden="true">
    <img width="348" height="232" className="print coast" alt="" src={shore}/>
    <img width="348" height="232" className="print fjord" alt="" src={fjord}/>
    <div className="print mountain" onPointerMove={track} onPointerLeave={e=>{
      e.currentTarget.style.removeProperty('--x');
      e.currentTarget.style.removeProperty('--y');
    }}>
      <img width="348" height="232" alt="" src={mountain} onLoad={e=>pixels.current?.getContext('2d')?.drawImage(e.currentTarget,0,0,24,16)}/>
      <canvas ref={pixels} width="24" height="16"/>
      <svg className="finder" viewBox="0 0 80 80" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round">
        <path d="M2 19V7Q2 2 7 2H19 M61 2H73Q78 2 78 7V19 M78 61V73Q78 78 73 78H61 M19 78H7Q2 78 2 73V61"/>
      </svg>
    </div>
    <svg className="seal" viewBox="0 0 60 64" fill="none">
      <path d="M30 3Q44 10 55 11V30Q55 50 30 61Q5 50 5 30V11Q16 10 30 3Z" fill="currentColor" stroke="currentColor" strokeWidth="4" strokeLinejoin="round"/>
      <path d="M22 30V24A8 8 0 0 1 38 24V30" stroke="#102820" strokeWidth="3.5"/>
      <rect x="17" y="27" width="26" height="18" rx="4" fill="#102820"/>
      <circle cx="30" cy="35" r="2.5" fill="currentColor"/>
      <path d="M30 35V39" stroke="currentColor" strokeWidth="2.5" strokeLinecap="round"/>
    </svg>
  </div>;
}
