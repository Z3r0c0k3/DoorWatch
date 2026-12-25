import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { getCurrentWindow } from '@tauri-apps/api/window';
import { windowReady, type Note } from './notes';
import './widget.css';

interface Snapshot {
  edit_revision: number;
  visible: boolean;
  on_top: boolean;
  connected: boolean;
  pending: number;
  notes: Note[];
}
const el = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const button = (id: string) => el<HTMLButtonElement>(id);
const input = (id: string) => el<HTMLInputElement>(id);
const body = el<HTMLTextAreaElement>('body');
const form = el<HTMLFormElement>('edit');
let snapshot: Snapshot | undefined;
let selected: Note | null = null;
type Phase = 'closed' | 'opening' | 'editing' | 'saving' | 'closing' | 'uncertain' | 'saved';
let phase: Phase = 'closed';
let revision = 0;
let pinnedOnly = false;
let syncing = false;
let request = 0;
let errorKind = '';

function report(value: unknown, kind = 'window') {
  errorKind = value ? kind : '';
  el('error').textContent = value ? String(value) : '';
  el('error').hidden = !value;
}

function date() {
  const now = new Date();
  el('month').textContent = (now.getMonth() + 1) + '월';
  el('day').textContent = String(now.getDate());
  el('weekday').textContent = now.toLocaleDateString('ko-KR', { weekday: 'long' });
  el('date').setAttribute('aria-label', now.toLocaleDateString('ko-KR', { dateStyle: 'full' }));
}

function icon(id: 'pin' | 'check') {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  const use = document.createElementNS(ns, 'use');
  use.setAttribute('href', '#' + id);
  svg.setAttribute('aria-hidden', 'true');
  svg.append(use);
  return svg;
}

function row(note: Note) {
  const card = document.createElement('button');
  card.className = 'note';
  card.dataset.id = note.id;
  const [first, ...rest] = note.body.trim().split(/\r?\n/);
  const title = document.createElement('strong');
  title.textContent = first;
  const excerpt = document.createElement('span');
  excerpt.className = 'excerpt';
  excerpt.append(title);
  const second = rest.find(line => line.trim());
  if (second) {
    const preview = document.createElement('small');
    preview.textContent = second.trim();
    excerpt.append(preview);
  }
  if (note.conflict_of) {
    const badge = document.createElement('em');
    badge.textContent = '충돌 사본';
    excerpt.append(badge);
  }
  if (note.pinned) card.append(icon('pin'));
  else if (note.checklist) card.append(icon('check'));
  else {
    const dot = document.createElement('span');
    dot.className = 'dot';
    card.append(dot);
  }
  card.append(excerpt);
  if (note.pinned && note.checklist) card.append(icon('check'));
  card.setAttribute('aria-label', (note.pinned ? '고정 ' : '') + (note.checklist ? '체크리스트 ' : '') + first);
  card.onclick = () => edit(note);
  return card;
}

function render() {
  if (!snapshot) return;
  button('top').setAttribute('aria-pressed', String(snapshot.on_top));
  const notes = snapshot.notes;
  const pinned = notes.filter(note => note.pinned);
  el('total').textContent = String(notes.length);
  el('pinned-total').textContent = String(pinned.length);
  button('all').setAttribute('aria-pressed', String(!pinnedOnly));
  button('pinned-only').setAttribute('aria-pressed', String(pinnedOnly));
  const shown = pinnedOnly ? pinned : notes;
  const list = el('list');
  const focusId = document.activeElement instanceof HTMLElement ? document.activeElement.dataset.id : null;
  const scrollTop = list.scrollTop;
  const cards = shown.map(row);
  list.replaceChildren(...cards);
  list.scrollTop = scrollTop;
  if (focusId) cards.find(card => card.dataset.id === focusId)?.focus({ preventScroll: true });
  el('empty').hidden = shown.length !== 0;
  el('empty-title').textContent = pinnedOnly ? '고정한 메모가 없어요' : '첫 메모를 남겨보세요';
  el('empty-detail').textContent = pinnedOnly ? '메모를 열고 고정을 선택하세요.' : '오프라인에서도 이 컴퓨터에 저장돼요.';
  button('sync').disabled = syncing || !snapshot.connected;
  button('sync').dataset.pending = String(snapshot.connected && snapshot.pending > 0);
  el('status').textContent = !snapshot.connected ? '이 컴퓨터에 저장됨' : syncing ? '동기화 중'
    : snapshot.pending ? '동기화 대기 ' + snapshot.pending + '건' : '지금 동기화';
  if (selected && phase === 'editing' && !notes.some(n => n.id === selected?.id && n.change_id === selected?.change_id)) {
    button('copy').hidden = false;
    button('save').disabled = true;
    report('다른 창에서 변경된 메모예요. 수정한 내용을 새 메모로 저장할 수 있어요.', 'edit');
  }
}

async function refresh() {
  const id = ++request;
  try {
    const next = await invoke<Snapshot>('widget_notes');
    revision = Math.max(revision, next.edit_revision);
    if (id !== request) return;
    snapshot = next;
    render();
    if (errorKind === 'read') report(null);
  } catch (error) {
    if (id === request) report(error, 'read');
  }
}

function filter(pinned: boolean) {
  pinnedOnly = pinned;
  el('list').scrollTop = 0;
  render();
}

function setPhase(next: Phase) {
  phase = next;
  const editable = next === 'editing';
  body.readOnly = input('pinned').disabled = input('checklist').disabled = !editable;
  button('save').hidden = button('save').disabled = button('copy').disabled = !editable;
  button('copy').hidden = true;
  button('retry').hidden = next !== 'uncertain';
  button('cancel').disabled = !editable && next !== 'uncertain' && next !== 'saved';
  button('cancel').textContent = next === 'saved' ? '닫기 재시도' : '취소';
}

// A timeout does not tell us whether the command ran. Only an explicit
// acknowledgement for this request allows editing or discarding the draft.
async function protection(editing: boolean): Promise<boolean> {
  let timer: number | undefined;
  try {
    const reply = await Promise.race([
      invoke<boolean>('widget_editing', { editing, revision: ++revision }),
      new Promise<never>((_, reject) => {
        timer = window.setTimeout(() => reject(new Error('편집 상태 확인 시간 초과')), 4000);
      }),
    ]);
    if (typeof reply !== 'boolean') throw new Error('편집 상태 응답 오류');
    return reply;
  } finally {
    window.clearTimeout(timer);
  }
}

function edit(note: Note | null) {
  if (phase !== 'closed') return;
  selected = note;
  body.value = note?.body ?? '';
  input('pinned').checked = note?.pinned ?? pinnedOnly;
  input('checklist').checked = note?.checklist ?? false;
  void beginEdit();
}

async function beginEdit() {
  if (phase !== 'closed' && phase !== 'uncertain') return;
  setPhase('opening');
  report(null);
  try {
    if (!await protection(true)) {
      if (form.hidden) clearEditor();
      else setPhase('uncertain');
      report('업데이트 설치나 종료가 진행 중이면 편집할 수 없어요.', 'edit');
      return;
    }
    setPhase('editing');
  } catch {
    setPhase('uncertain');
    report('편집 보호를 확인하지 못했어요. 다시 시도하거나 취소해 주세요.', 'edit');
    void refresh();
  }
  el('browse').hidden = true;
  form.hidden = false;
  render();
  (body.readOnly ? button('retry') : body).focus();
}

function clearEditor() {
  const id = selected?.id;
  setPhase('closed');
  selected = null;
  form.hidden = true;
  el('browse').hidden = false;
  body.value = '';
  report(null);
  const prior = Array.from(el('list').children).find(c => (c as HTMLElement).dataset.id === id);
  ((prior as HTMLElement | undefined) ?? button('new')).focus({ preventScroll: true });
}

async function closeEditor() {
  const saved = phase === 'saved' || phase === 'saving';
  if (!saved && phase !== 'editing' && phase !== 'uncertain') return;
  setPhase('closing');
  try {
    if (await protection(false)) throw new Error('편집 해제 실패');
  } catch {
    // A cancel may have reached Rust even though its reply was lost.
    // Reassert protection, but require a fresh acknowledgement to resume.
    if (!saved) await protection(true).catch(() => false);
    setPhase(saved ? 'saved' : 'uncertain');
    report(saved ? '메모는 저장됐어요. 닫기만 다시 시도해 주세요.'
      : '취소를 확인하지 못해 초안을 유지했어요. 편집을 재시도하거나 다시 취소해 주세요.', 'edit');
    void refresh();
    return;
  }
  clearEditor();
  if (saved) {
    await refresh();
    void sync();
  }
}

async function sync(periodic = false) {
  if (syncing || !snapshot?.visible || !snapshot.connected || !form.hidden) return;
  syncing = true;
  render();
  try {
    const completed = await invoke<boolean>('sync_now', { periodic });
    if (completed && errorKind === 'sync') report(null);
  } catch (error) {
    if (form.hidden) report('동기화 실패 · ' + String(error), 'sync');
  } finally {
    syncing = false;
    await refresh();
  }
}

async function save(copy = false) {
  if (phase !== 'editing' || (copy ? button('copy').hidden : button('save').disabled)) return;
  if (!body.value.trim()) {
    report('내용을 입력하세요.', 'edit');
    return;
  }
  setPhase('saving');
  try {
    const pinned = input('pinned').checked;
    await invoke('save_note', {
      id: copy ? null : selected?.id ?? null,
      expectedChange: copy ? null : selected?.change_id ?? null,
      body: body.value, pinned, checklist: input('checklist').checked,
    });
    if (!pinned) pinnedOnly = false;
  } catch (error) {
    setPhase('editing');
    render();
    if (selected) button('copy').hidden = false;
    report(error, 'edit');
    return;
  }
  await closeEditor();
}

async function control(command: string, args?: Record<string, unknown>) {
  try {
    await invoke(command, args);
    if (errorKind === 'window') report(null);
    await refresh();
  } catch (e) { report(e); }
}

button('hide').onclick = () => void control('hide_widget');
button('open').onclick = () => void control('open_notes');
button('top').onclick = () => void control('widget_on_top', { enabled: !snapshot?.on_top });
button('new').onclick = () => edit(null);
button('all').onclick = () => filter(false);
button('pinned-only').onclick = () => filter(true);
button('sync').onclick = () => void sync();
button('copy').onclick = () => void save(true);
button('retry').onclick = () => void beginEdit();
button('cancel').onclick = () => { if (phase !== 'saving') void closeEditor(); };
form.onsubmit = event => { event.preventDefault(); void save(); };
el('resize').onmousedown = event => {
  if (event.button !== 0) return;
  event.preventDefault();
  void getCurrentWindow().startResizeDragging('SouthEast').catch(e => report(e));
};
document.addEventListener('keydown', event => {
  if (event.isComposing) return;
  if (event.key === 'Escape' && phase === 'editing') {
    if (body.value === (selected?.body ?? '') && input('pinned').checked === (selected?.pinned ?? pinnedOnly)
        && input('checklist').checked === (selected?.checklist ?? false)) closeEditor();
    else button('cancel').focus();
  }
  if (!event.ctrlKey && !event.metaKey) return;
  if (event.key.toLowerCase() === 'n' && form.hidden) { event.preventDefault(); edit(null); }
  if ((event.key === 'Enter' || event.key.toLowerCase() === 's') && !form.hidden) {
    event.preventDefault();
    void save();
  }
});

async function start() {
  date();
  await listen('notes-changed', () => void refresh());
  await listen('widget-changed', () => { date(); void refresh(); });
  await listen('widget-before-exit', () => {
    if (phase === 'editing') {
      report('종료하기 전에 메모를 저장하거나 취소해 주세요.', 'edit');
      body.focus();
    }
  });
  window.addEventListener('focus', () => { date(); void refresh(); });
  await refresh();
  if (!snapshot) throw new Error('위젯 메모를 불러오지 못했어요.');
  setInterval(() => { date(); void sync(true); }, 30_000);
}
setPhase('closed');
void start().then(() => windowReady(), error => {
  report(error);
  windowReady(false);
});
