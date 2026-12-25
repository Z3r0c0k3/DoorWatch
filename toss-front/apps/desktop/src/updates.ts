import { invoke } from '@tauri-apps/api/core';

type Version = { version: string; build: number };
type UpdateStatus = Version & { auth: 'token' | 'gh' | 'none'; supported: boolean };
type Release = Version & { available: boolean; size: number };

const node = <T extends HTMLElement = HTMLElement>(id: string) => document.getElementById('update-' + id) as T;
const button = (id: string) => node<HTMLButtonElement>(id);
const token = node<HTMLInputElement>('token');
const access = node<HTMLDetailsElement>('access');
const progress = node<HTMLDialogElement>('progress');
const interval = 6 * 60 * 60 * 1000;
let info: UpdateStatus | undefined;
let offer: Release | undefined;
let busy = false;
let lastAttempt = 0;

function version(v: Version) {
  return v.version + (v.build > 0 ? ` · 빌드 ${v.build}` : ' · 로컬 빌드');
}

function result(text: string, error = false) {
  node('result').textContent = text;
  node('result').classList.toggle('error', error);
}

function render() {
  node('current').textContent = info ? '현재 ' + version(info) : busy ? '설치 버전 확인 중…' : '설치 버전 확인 불가';
  node('source').textContent = !info ? '' : info.auth === 'token' ? '저장한 토큰' : info.auth === 'gh' ? 'GitHub CLI' : '연결 필요';
  button('check').disabled = busy || info?.supported === false;
  button('install').disabled = busy || !offer;
  button('save').disabled = token.disabled = button('clear').disabled = busy;
  button('clear').hidden = info?.auth !== 'token';
  node('badge').hidden = node('offer').hidden = !offer;
  if (offer) {
    node('version').textContent = '새 버전 ' + version(offer);
    node('size').textContent = `${(offer.size / 1048576).toFixed(1)} MiB · 설치할 때 앱이 종료돼요.`;
  }
}

async function request(operation: 'auto' | 'check' | 'save' | 'clear') {
  if (busy) return;
  busy = true;
  lastAttempt = Date.now();
  render();
  result(operation === 'save' ? 'GitHub 접근 권한 확인 중…' : operation === 'clear' ? '삭제 중…' : '새 버전 확인 중…');
  try {
    if (operation === 'save') {
      // Clear immediately, before waiting for GitHub. Only the OS credential store retains the token.
      const saving = invoke<UpdateStatus>('set_update_token', { token: token.value.trim() });
      token.value = '';
      info = await saving;
      access.open = false;
    } else if (operation === 'clear') {
      token.value = '';
      info = await invoke<UpdateStatus>('clear_update_token');
    } else {
      info = await invoke<UpdateStatus>('update_status');
    }
    offer = undefined;
    render();
    if (operation === 'clear') return result('이 PC에서 저장한 토큰을 삭제했어요.');
    if (!info.supported) return result('이 환경에서는 앱 내 업데이트를 지원하지 않아요.');
    if (info.auth === 'none') {
      if (operation === 'check') access.open = true;
      return result('GitHub에 연결하면 새 버전을 확인할 수 있어요.');
    }
    const latest = await invoke<Release>('check_update');
    if (latest.available) offer = latest;
    result(offer ? '' : '최신 버전을 사용하고 있어요.');
  } catch (error) {
    if (operation === 'save') token.value = '';
    result(String(error), true);
  } finally {
    busy = false;
    render();
  }
}

export function setupUpdates(canInstall: () => boolean) {
  button('check').onclick = () => void request('check');
  node('token-form').onsubmit = event => {
    event.preventDefault();
    void request('save');
  };
  access.ontoggle = () => { if (!access.open) token.value = ''; };
  button('clear').onclick = () => void request('clear');
  progress.oncancel = event => event.preventDefault();
  button('install').onclick = async () => {
    if (busy || !offer) return;
    if (!canInstall()) return result('메모 편집이나 진행 중인 작업을 마친 뒤 다시 눌러 주세요.');
    // The modal blocks opening another editor between download and app exit.
    busy = true;
    render();
    token.value = '';
    progress.showModal();
    try {
      await invoke('install_update', { build: offer.build });
      progress.querySelector('p')!.textContent = '설치를 시작하려고 앱을 종료하고 있어요.';
    } catch (error) {
      progress.close();
      busy = false;
      result(String(error), true);
      render();
    }
  };

  const automatic = () => {
    if (!document.hidden && Date.now() - lastAttempt >= interval) void request('auto');
  };
  void request('auto');
  document.addEventListener('visibilitychange', automatic);
  setInterval(automatic, interval);
}
