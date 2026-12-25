import { invoke } from '@tauri-apps/api/core';

// The native side deduplicates signals, including a retry after a lost reply.
export function windowReady(ok = true) {
  const retry = window.setInterval(announce, 2000);
  function announce() {
    void invoke('window_ready', { ok }).then(() => window.clearInterval(retry)).catch(() => {});
  }
  announce();
}

export type Note = {
  id: string;
  change_id: string;
  body: string;
  pinned: boolean;
  checklist: boolean;
  conflict_of: string | null;
};
