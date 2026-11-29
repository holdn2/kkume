import { requireOptionalNativeModule } from 'expo-modules-core';

import { getAudioDownload } from '@shared/api/audio';
import { isApiError } from '@shared/api/client';
import { isExpired, loadSession } from '@shared/auth/session';
import { getDreamRepo } from '@shared/db';

import { RECORDINGS_SUBDIR } from './relocate';
import { RestoreError, restoreWith, type RestoreFs } from './restoreCore';

export { RestoreError } from './restoreCore';

/** 새 기기에서 녹음 되받기(이슈 #197) — 순수 로직과 설명은 `restoreCore.ts`. 여기는 기기 파일 시스템 · 세션 · API를 잇는다 */

const HAS_FILE_SYSTEM = requireOptionalNativeModule('ExponentFileSystem') != null;

function nativeRestoreFs(): RestoreFs | null {
  if (!HAS_FILE_SYSTEM) return null;
  // eslint-disable-next-line @typescript-eslint/no-require-imports
  const fs = require('expo-file-system/legacy');
  if (!fs.documentDirectory) return null;
  return {
    dir: fs.documentDirectory + RECORDINGS_SUBDIR,
    async ensureDir(path) {
      await fs.makeDirectoryAsync(path, { intermediates: true }).catch(() => {});
    },
    async download(url, to) {
      const res = await fs.downloadAsync(url, to);
      return res.status as number;
    },
    async size(path) {
      try {
        const info = await fs.getInfoAsync(path);
        return info?.exists ? ((info.size as number | undefined) ?? 0) : null;
      } catch {
        return null;
      }
    },
    async move(from, to) {
      await fs.moveAsync({ from, to });
    },
    async remove(path) {
      await fs.deleteAsync(path, { idempotent: true });
    },
  };
}

// 받는 중인 것은 **기록별로** 둔다 — 하나로 두면 A를 받는 사이 B에서 누른 「녹음 받기」가 A의 경로를 받아
// B에 A의 녹음을 붙였다(PR #198 리뷰). 같은 기록을 두 번 누른 것만 같은 약속을 돌려준다
const inFlight = new Map<string, Promise<string>>();

/**
 * 꿈 상세의 「녹음 받기」가 부른다. 받은 경로를 돌려준다. 실패하면 화면에 쓸 문구를 가진 오류를 던진다 —
 * `RestoreError`는 `message`, 서버 오류는 서버 문구(`errorText`)
 */
export function restoreRecording(dreamId: string): Promise<string> {
  const running = inFlight.get(dreamId);
  if (running) return running;
  const job = (async () => {
    // 첫 줄에서 한 번 넘긴다 — 곧바로 실패하면 `finally`(지우기)가 아래 `set`보다 먼저 돌아 실패한 약속이 남는다
    await Promise.resolve();
    try {
      const fs = nativeRestoreFs();
      if (!fs) throw new RestoreError('이 빌드에서는 녹음을 받을 수 없어요.');
      const s = await loadSession();
      if (!s || isExpired(s)) throw new RestoreError('로그인하면 녹음을 받을 수 있어요.');
      const repo = await getDreamRepo();
      return await restoreWith(dreamId, {
        fs,
        ask: () => getAudioDownload(s.accessToken, dreamId),
        setPath: (p) => repo.setAudioPath(dreamId, p),
      });
    } catch (e) {
      // 네트워크가 끊긴 요청은 status 0 — 서버 문구가 없으니 알아들을 말로
      if (isApiError(e) && e.status === 0) throw new RestoreError('인터넷에 연결되면 받을 수 있어요.');
      throw e;
    } finally {
      inFlight.delete(dreamId);
    }
  })();
  inFlight.set(dreamId, job);
  return job;
}
