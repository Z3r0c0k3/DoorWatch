import { invoke } from '@tauri-apps/api/core';
import { listen } from '@tauri-apps/api/event';
import { enable, disable, isEnabled } from '@tauri-apps/plugin-autostart';
import { renderLayout, type MacDisplay } from './display';
import { setupUpdates } from './updates';
import './style.css';

import { windowReady, type Note } from './notes';
type Status = { connected: boolean; pending: number; address: string };
type Clip = { id: string; kind: 'text' | 'image' | 'files'; sender: string; count: number; size: number; expires_at: number };
type Portal = {
  online: boolean; name: string; platform: string; media_enabled: boolean;
  clipboard_sync: boolean; clipboard_uploading: boolean;
  clipboard_message: string | null; clipboard_error: string | null;
  clip: Clip | null; error: string | null; media_error: string | null;
  display: MacDisplay | null;
};

const el = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById(id) as T;
const button = (id: string) => el<HTMLButtonElement>(id);
const input = (id: string) => el<HTMLInputElement>(id);
const editor = el<HTMLDialogElement>('editor');
const body = el<HTMLTextAreaElement>('body');
let selected: Note | null = null;
let status: Status = { connected: false, pending: 0, address: '' };
let portal: Portal | undefined;
let syncing = false;
let working = false;
let lastSync = '';
let latestRequest = 0;
let notesRequest = 0;

function message(id: string, text = '', error = false) {
  const target = el(id);
  if (target.textContent !== text) target.textContent = text;
  target.classList.toggle('error', error);
}

const tabs = document.querySelectorAll<HTMLButtonElement>('[data-tab]');
function showTab(id: string) {
  if (id !== 'settings') input('update-token').value = '';
  tabs.forEach(tab => {
    const key = tab.dataset.tab!;
    el(key).hidden = key !== id;
    tab.setAttribute('aria-pressed', String(key === id));
  });
  if (id === 'infra') void refreshPortal();
}
tabs.forEach(tab => tab.onclick = () => showTab(tab.dataset.tab!));
button('status').onclick = () => showTab('settings');

function renderNotes(notes: Note[]) {
  el('empty').hidden = notes.length > 0;
  el('list').replaceChildren(...notes.map(note => {
    const card = document.createElement('button');
    card.className = 'note';
    const content = document.createElement('span');
    content.textContent = (note.pinned ? '● ' : '') + note.body.slice(0, 120);
    card.append(content);
    if (note.conflict_of) {
      const badge = document.createElement('small');
      badge.textContent = '충돌 사본';
      card.append(badge);
    }
    card.onclick = () => openEditor(note);
    return card;
  }));
}

function formatSize(bytes: number) {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MiB`;
}

function renderDisplay(display: MacDisplay | null | undefined, paired: boolean) {
  el('mac-display').hidden = !display;
  if (!display) return;
  for (const target of ['builtin', 'right'] as const) {
    const control = button(`display-${target}`);
    const selected = display.main === target;
    control.setAttribute('aria-pressed', String(selected));
    control.disabled = working || selected || !display[target];
  }
  const enabled = input('display-enabled');
  enabled.disabled = working || !paired;
  if (!working) enabled.checked = display.enabled;
  message('display-hint', renderLayout(display, working));
  message('display-remote', !paired ? '페어링 후 프론트2에서도 전환할 수 있어요.'
    : display.enabled ? '창을 닫아도 메뉴 막대에서 전환 요청을 받아요.' : '');
  message('display-error', display.error ?? '', true);
}

// Update only status fields. An in-progress pairing, edit or text selection survives each poll.
function renderStatus() {
  const paired = status.connected;
  const online = paired && !!portal?.online;
  message('status', !paired ? '연결 전' : online ? '연결됨' : portal?.error ? '연결 확인' : '연결 중');
  button('status').classList.toggle('online', online);
  message('summary', status.pending ? `동기화 대기 ${status.pending}건` :
    !paired ? '프론트2에 연결하면 메모가 공유돼요.' : lastSync ? `${lastSync} 동기화` : '이 컴퓨터에 저장됨');
  button('sync').disabled = !paired || syncing || working;
  message('sync', syncing ? '동기화 중…' : '지금 동기화');
  message('paired', paired ? `저장된 프론트2 주소 · ${status.address}` : '');
  button('unlink').disabled = working || syncing || !paired;
  button('pair').disabled = working || syncing;
  button('rename').disabled = working || !portal;
  message('device-title', portal?.name || '이 컴퓨터');
  message('hub', paired ? `프론트2 · ${status.address}` : '연결 설정에서 프론트2와 페어링해 주세요.');
  button('retry').hidden = !paired || !portal?.error;
  message('portal-error', portal?.error ?? '', true);
  renderDisplay(portal?.platform === 'macos' ? portal.display : null, paired);
  message('media-error', portal?.media_error ?? '', true);
  el('mac-hint').hidden = portal?.platform !== 'macos';
  input('media').disabled = working || !portal;
  if (!working) input('media').checked = !!portal?.media_enabled;

  const automatic = !!portal?.clipboard_sync;
  const uploading = automatic && online && !!portal?.clipboard_uploading;
  const problem = automatic && online && !uploading ? portal?.clipboard_error : null;
  const toggle = input('clip-sync');
  toggle.disabled = working || !portal || (!paired && !automatic);
  if (!working) toggle.checked = automatic;
  message('clip-mode', !portal ? '확인 중' : !paired ? '페어링 필요' : !automatic ? '수동 전송'
    : !online ? '연결 대기 중' : uploading ? '전송 중' : problem ? '확인 필요' : '양방향 동기화 중');
  el('clip-mode').classList.toggle('online', automatic && online && !problem);
  const clipStatus = !online ? '' : !automatic
    ? '자동 동기화가 꺼져 있어요. 이미 복사한 파일은 ‘내 클립보드 보내기’를 누르세요.'
    : uploading ? '프론트2로 보내고 있어요. 완료되면 아래 공유 항목에 표시돼요.'
    : problem || portal?.clipboard_message || '연결을 준비하고 있어요. 잠시 후 복사해 주세요.';
  message('clip-auto-status', clipStatus, !!problem);
  el('clip-background').hidden = !automatic;
  const tray = portal?.platform === 'macos' ? '메뉴 막대' : '트레이';
  message('clip-background', `창을 닫아도 ${tray}에서 동기화해요. 재시작 후에도 사용하려면 연결 설정에서 ‘로그인 시 실행’을 켜세요.`);

  const clip = portal?.clip;
  if (clip) {
    const kind = { text: '텍스트', image: '이미지', files: `파일 ${clip.count}개` }[clip.kind];
    const expires = new Date(clip.expires_at).toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' });
    message('clip-title', `${clip.sender} · ${kind}`);
    message('clip-info', `${formatSize(clip.size)} · ${expires} 만료`);
  } else {
    message('clip-title', online ? '공유된 항목이 없어요' : '연결을 기다리고 있어요');
    message('clip-info', 'Mac과 Windows 사이에서 공유하세요.');
  }
  button('send').disabled = working || !online || uploading;
  button('receive').disabled = working || !online || uploading || !clip;
  button('clear').disabled = working || !online || uploading;
  button('clear').hidden = !clip;
}

async function refreshPortal(resetName = false) {
  const request = ++latestRequest;
  try {
    const next = await invoke<Portal>('portal_status');
    if (request !== latestRequest) return;
    if (!portal || resetName) input('name').value = next.name;
    portal = next;
    renderStatus();
  } catch (error) {
    if (request !== latestRequest) return;
    portal = undefined;
    renderStatus();
    message('portal-error', String(error), true);
  }
}

async function refreshNotes() {
  const request = ++notesRequest;
  const [notes, current] = await Promise.all([invoke<Note[]>('list_notes'), invoke<Status>('status')]);
  if (request !== notesRequest) return;
  status = current;
  renderNotes(notes);
  renderStatus();
}

async function sync(periodic = false) {
  if (syncing || working || !status.connected || editor.open || el<HTMLDialogElement>('update-progress').open) return;
  syncing = true;
  renderStatus();
  try {
    if (!await invoke<boolean>('sync_now', { periodic })) return;
    lastSync = new Date().toLocaleTimeString('ko-KR', { hour: '2-digit', minute: '2-digit' });
    message('note-error');
    await refreshNotes();
  } catch (error) { message('note-error', `동기화를 마치지 못했어요. ${error}`, true); }
  finally { syncing = false; renderStatus(); }
}

function openEditor(note: Note | null) {
  selected = note;
  button('save-copy').hidden = true;
  message('editor-title', note ? '메모 편집' : '새 메모');
  message('edit-error');
  body.value = note?.body ?? '';
  input('pinned').checked = !!note?.pinned;
  input('checklist').checked = !!note?.checklist;
  button('delete').hidden = !note;
  editor.showModal();
  body.focus();
}

async function finishEdit(remove: boolean, copy = false) {
  if (button('save').disabled) return;
  body.readOnly = input('pinned').disabled = input('checklist').disabled = button('cancel').disabled = true;
  button('save').disabled = button('delete').disabled = button('save-copy').disabled = true;
  try {
    if (remove && selected) await invoke('delete_note', { id: selected.id, expectedChange: selected.change_id });
    else await invoke('save_note', {
      id: copy ? null : selected?.id ?? null, expectedChange: copy ? null : selected?.change_id ?? null,
      body: body.value, pinned: input('pinned').checked, checklist: input('checklist').checked,
    });
    editor.close();
    await refreshNotes();
    void sync();
  } catch (error) {
    button('save-copy').hidden = !selected;
    message(editor.open ? 'edit-error' : 'note-error', String(error), true);
  } finally {
    body.readOnly = input('pinned').disabled = input('checklist').disabled = button('cancel').disabled = false;
    button('save').disabled = button('delete').disabled = button('save-copy').disabled = false;
  }
}
editor.oncancel = event => { if (button('save').disabled) event.preventDefault(); };
button('save-copy').onclick = () => void finishEdit(false, true);
button('show-widget').onclick = async () => {
  try { await invoke('show_widget'); }
  catch (error) { message('note-error', String(error), true); }
};
button('new').onclick = () => openEditor(null);
button('cancel').onclick = () => editor.close();
button('delete').onclick = () => void finishEdit(true);
el('edit-form').onsubmit = event => { event.preventDefault(); void finishEdit(false); };
button('sync').onclick = () => void sync();

async function action(target: string, operation: () => Promise<void>) {
  if (working) return;
  working = true;
  renderStatus();
  message(target, '처리 중…');
  try {
    await operation();
    await refreshPortal(target === 'preferences-result');
  } catch (error) { message(target, String(error), true); }
  finally { working = false; renderStatus(); }
}

el('pair-form').onsubmit = async event => {
  event.preventDefault();
  await action('pair-result', async () => {
    await invoke('pair_device', {
      address: input('address').value.trim(), fingerprint: input('fingerprint').value.trim(), code: input('code').value.trim(),
    });
    input('code').value = '';
    input('fingerprint').value = '';
    message('pair-result', '프론트2에 연결했어요. 파일을 자동으로 보내려면 인프라 제어 → 공유 클립보드에서 자동 동기화를 켜세요.');
    message('display-result');
    message('clip-sync-result');
    message('clip-result');
    await refreshNotes();
  });
  void sync();
};
button('unlink').onclick = () => void action('pair-result', async () => {
  await invoke('unlink_device');
  lastSync = '';
  message('pair-result', '연결을 해제했어요. 메모는 이 컴퓨터에 남아 있어요.');
  message('display-result');
  message('clip-sync-result');
  message('clip-result');
  message('note-error');
  await refreshNotes();
});
button('retry').onclick = () => void invoke('retry_control').catch(error => message('portal-error', String(error), true));
function displayAction(command: string, args: Record<string, unknown>) {
  void action('display-result', async () => {
    await invoke(command, args);
    message('display-result');
  });
}
for (const target of ['builtin', 'right'] as const) {
  button(`display-${target}`).onclick = () => displayAction('switch_display', { target });
}
const displayTarget = el<HTMLSelectElement>('display-target');
displayTarget.onchange = () => displayAction('set_display_target', { key: displayTarget.value || null });
input('display-enabled').onchange = () => displayAction('set_display_enabled', { enabled: input('display-enabled').checked });

input('media').onchange = () => void action('media-result', async () => {
  await invoke('set_controls', { name: portal?.name, enabled: input('media').checked });
  message('media-result');
});
el('name-form').onsubmit = event => {
  event.preventDefault();
  void action('preferences-result', async () => {
    await invoke('set_controls', { name: input('name').value, enabled: portal?.media_enabled });
    message('preferences-result', '기기 이름을 저장했어요.');
  });
};
input('autostart').onchange = async () => {
  const checked = input('autostart').checked;
  try { if (checked) await enable(); else await disable(); }
  catch (error) {
    input('autostart').checked = !checked;
    message('preferences-result', String(error), true);
  }
};

// The webview receives only metadata. Clipboard content stays in native code.
input('clip-sync').onchange = () => void action('clip-sync-result', async () => {
  await invoke('set_clipboard_sync', { enabled: input('clip-sync').checked });
  message('clip-sync-result');
  message('clip-result');
});
button('send').onclick = () => void action('clip-result', async () => {
  message('clip-result', '내 클립보드를 보내고 있어요…');
  await invoke('send_clipboard');
  message('clip-result', '프론트2에 보냈어요.');
});
button('receive').onclick = () => void action('clip-result', async () => {
  const id = portal?.clip?.id;
  message('clip-result', '클립보드로 가져오고 있어요…');
  await invoke('receive_clipboard', { id });
  message('clip-result', '가져왔어요. 원하는 곳에 붙여넣으세요.');
});
button('clear').onclick = () => void action('clip-result', async () => {
  await invoke('clear_clipboard_share', { id: portal?.clip?.id });
  message('clip-result', '프론트2에서 공유 항목을 지웠어요.');
});

async function start() {
  await listen<boolean>('widget-available', ({ payload }) => {
    button('show-widget').disabled = !payload;
    el('startup-warning').hidden = payload;
  });
  await listen('open-notes', () => showTab('notes'));
  await listen('widget-restore-failed', () => {
    message('note-error', '메모 위젯을 복원하지 못했어요. 위젯 열기를 다시 눌러 주세요.', true);
  });
  await listen('widget-show-failed', () => {
    showTab('notes');
    message('note-error', '작성 중인 위젯 메모가 있어 종료를 멈췄어요. 위젯 열기를 다시 눌러 저장하거나 취소해 주세요.', true);
  });
  await listen('notes-changed', () => void refreshNotes().catch(e => message('note-error', String(e), true)));
  setupUpdates(() => !working && !syncing && !editor.open && !button('save').disabled);
  try { input('autostart').checked = await isEnabled(); } catch { input('autostart').checked = false; }
  try { await Promise.all([refreshNotes(), refreshPortal()]); }
  catch (error) { message('note-error', String(error), true); }
  input('address').value = status.address;
  void sync();
  setInterval(() => void sync(true), 30_000);
  setInterval(() => {
    const localDisplay = !el('infra').hidden && (!portal || portal.platform === 'macos');
    if (!document.hidden && (status.connected || localDisplay)) void refreshPortal();
  }, 1500);
  document.addEventListener('visibilitychange', () => { if (!document.hidden) void refreshPortal(); });
}
void start().then(() => windowReady(), error => {
  message('note-error', String(error), true);
  windowReady(false);
});
