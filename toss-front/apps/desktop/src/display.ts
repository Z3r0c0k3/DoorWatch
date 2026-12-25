type Monitor = {
  key: string; builtin: boolean; main: boolean;
  x: number; y: number; width: number; height: number;
};
export type MacDisplay = {
  enabled: boolean; main: 'builtin' | 'right' | 'other'; builtin: boolean; right: boolean;
  options: Monitor[]; preferred: string | null; right_key: string | null; error: string | null;
};

const layout = document.getElementById('display-layout')!;
const picker = document.getElementById('display-target') as HTMLSelectElement;
const current = document.getElementById('display-current')!;
let previousLayout = '';

function svg(tag: 'rect' | 'line' | 'text' | 'g', attributes: Record<string, number> = {}) {
  const node = document.createElementNS('http://www.w3.org/2000/svg', tag);
  for (const [key, value] of Object.entries(attributes)) node.setAttribute(key, String(value));
  return node;
}

// The primary display is at (0, 0). Translate the whole desktop so a switch
// changes the highlight without moving the diagrams on screen.
function drawLayout(screens: Monitor[], name: (screen: Monitor) => string) {
  layout.replaceChildren();
  if (!screens.length) return;
  const left = Math.min(...screens.map(s => s.x));
  const top = Math.min(...screens.map(s => s.y));
  const spanX = Math.max(...screens.map(s => s.x + s.width)) - left;
  const spanY = Math.max(...screens.map(s => s.y + s.height)) - top;
  const scale = Math.min(280 / spanX, 72 / spanY);
  for (const screen of screens) {
    const x = (280 - spanX * scale) / 2 + (screen.x - left) * scale + 3;
    const y = (72 - spanY * scale) / 2 + (screen.y - top) * scale + 3;
    const width = Math.max(2, screen.width * scale - 6);
    const height = Math.max(2, screen.height * scale - 6);
    const group = svg('g');
    group.append(svg('rect', { x, y, width, height, rx: 5 }));
    if (screen.main) {
      group.classList.add('primary');
      if (width > 20 && height > 14) group.append(svg('line', { x1: x + 6, x2: x + width - 6, y1: y + 6, y2: y + 6 }));
    }
    if (width >= 42 && height >= 26) {
      const label = svg('text', { x: x + width / 2, y: y + height / 2 + 5 });
      label.textContent = name(screen);
      group.append(label);
    }
    layout.append(group);
  }
}

export function renderLayout(display: MacDisplay, working: boolean) {
  const { options, preferred, right_key } = display;
  const externals = options.filter(s => !s.builtin);
  const name = (s: Monitor) => s.builtin ? '내장' : `외장 ${externals.indexOf(s) + 1}`;
  const primary = options.find(s => s.main);
  const label = primary ? `현재 · ${name(primary)}` : '주 화면 확인 불가';
  if (current.textContent !== label) current.textContent = label;

  // Leave the native macOS menu intact while polling an unchanged layout.
  const layoutKey = JSON.stringify([options, preferred, right_key]);
  if (previousLayout !== layoutKey) {
    previousLayout = layoutKey;
    drawLayout(options, name);
    const right = externals.find(s => s.key === right_key);
    picker.replaceChildren(new Option(`자동 · 가장 오른쪽${!preferred && right ? ' (' + name(right) + ')' : ''}`, ''));
    if (preferred && !externals.some(s => s.key === preferred)) {
      const missing = new Option('지정한 모니터 연결 끊김', preferred);
      missing.disabled = true;
      picker.add(missing);
    }
    for (const s of externals) picker.add(new Option(`${name(s)} · ${s.width} × ${s.height}`, s.key));
  }
  picker.disabled = working || (!externals.length && !preferred);
  if (!working && picker.value !== (preferred ?? '')) picker.value = preferred ?? '';

  if (display.error) return '';
  if (preferred && !display.right) return '지정한 모니터를 다시 연결하거나 다른 모니터를 선택해 주세요.';
  if (!externals.length) return '외장 모니터를 연결하면 주 화면을 전환할 수 있어요.';
  if (!display.right) return '오른쪽 버튼으로 전환할 모니터를 직접 선택해 주세요.';
  if (!display.builtin) return 'MacBook 내장 화면을 현재 사용할 수 없어요.';
  return '';
}
