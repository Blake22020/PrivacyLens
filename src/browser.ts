// The Vite preview has no Tauri IPC. It supports manual opaque masks only.
import sample from '../docs/media/sample-before.png';

type Box = [number,number,number,number];

export async function openBrowserImage(file?:File) {
  const source = new Image();
  source.src = file ? URL.createObjectURL(file) : sample;
  try {
    await source.decode();
    const width = source.naturalWidth, height = source.naturalHeight;
    if (width * height > 16777216 || Math.max(width,height) > 8192) {
      throw new RangeError('Для большого изображения откройте настольную версию.');
    }
    const canvas = document.createElement('canvas');
    canvas.width = width;
    canvas.height = height;
    canvas.getContext('2d')!.drawImage(source,0,0);
    const preview = canvas.toDataURL();
    if (!preview.startsWith('data:image/png')) throw new Error();
    // Cover the personal details on the delivery slip in the bundled 1200 × 900 photo.
    const boxes:Box[] = file ? [] : [[728,641,1154,825]];
    return {picture:{name:file?.name ?? 'Пример.png', width,height,preview,
      features:[],critical:[],ready:false,tags:[],notes:[]}, boxes};
  } catch(e) {
    if (e instanceof RangeError) throw e;
    throw new Error('Не удалось открыть изображение. Выберите файл PNG, JPEG или WebP.');
  } finally {
    if (file) URL.revokeObjectURL(source.src);
  }
}

export async function renderBrowserImage(preview:string, boxes:Box[]) {
  const source = new Image();
  source.src = preview;
  await source.decode();
  const canvas = document.createElement('canvas');
  canvas.width = source.naturalWidth;
  canvas.height = source.naturalHeight;
  const context = canvas.getContext('2d')!;
  context.drawImage(source,0,0);
  context.fillStyle = '#141619';
  for (const [left,top,right,bottom] of boxes) context.fillRect(left,top,right-left,bottom-top);
  const png = canvas.toDataURL();
  if (!png.startsWith('data:image/png')) throw new Error('Не удалось подготовить PNG.');
  return png;
}
