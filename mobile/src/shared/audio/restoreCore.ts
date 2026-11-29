import type { AudioDownload } from '@shared/api/audio';

/**
 * 새 기기에서 녹음 되받기(이슈 #197, 서버 #190 · 문서 117 S4b · 120).
 *
 * 새 폰에 로그인하면 기록은 동기화로 내려오지만 녹음 파일은 없다 — 받기는 「서버에 녹음이 있다」(`audioUploadedAt`)만
 * 적는다. 꿈 상세에서 하나씩 받아 녹음 폴더(`documentDirectory/ExpoAudio/`)에 두고 그 경로를 기록에 적는다.
 *
 * - **주소는 저장하지 않는다.** 받을 때마다 묻는다. 서명이 서버의 임시 자격증명에 묶여 `expiresAt` 전에도 S3가 403을
 *   줄 수 있어, 403이면 **한 번** 새 주소를 받아 다시 받는다(문서 120)
 * - **크기가 다르면 버린다.** 반쯤 받은 파일을 원본처럼 두면 절대 규칙 2(원본 보관)가 거짓이 된다
 * - **경로만 적는다.** `setAudioPath`는 `updated_at`을 올리지 않는다 — 올릴 변경이 아니고, 이미 서버에 있는 녹음을
 *   다시 올리지도 않는다(`audioUploadedAt`이 그대로라서)
 */

/** 받는 쪽 파일 시스템. 테스트가 바꿔 끼운다(`scripts/audio-restore`) */
export type RestoreFs = {
  /** 녹음 폴더(끝에 `/`) */
  dir: string;
  ensureDir(path: string): Promise<void>;
  /** 헤더 없이 GET 해서 `to`에 쓴다. HTTP 상태를 돌려준다 */
  download(url: string, to: string): Promise<number>;
  /** 없으면 null */
  size(path: string): Promise<number | null>;
  move(from: string, to: string): Promise<void>;
  remove(path: string): Promise<void>;
};

export type RestoreDeps = {
  fs: RestoreFs;
  /** 서명된 주소를 묻는다(`GET /api/dreams/{id}/audio`) */
  ask(): Promise<AudioDownload>;
  setPath(path: string): Promise<void>;
};

/** 화면에 그대로 쓰는 실패 문구. 서버 오류는 서버 문구(`message`)를 그대로 쓴다 */
export class RestoreError extends Error {}

export async function restoreWith(dreamId: string, deps: RestoreDeps): Promise<string> {
  const { fs } = deps;
  let info = await deps.ask();
  await fs.ensureDir(fs.dir);
  const target = `${fs.dir}${dreamId}.${info.format}`;
  // 받다 만 파일이 녹음 자리에 남지 않게 다른 이름으로 받고, 확인한 뒤에 옮긴다
  const part = `${target}.part`;
  for (let attempt = 0; ; attempt++) {
    await fs.remove(part);
    const status = await fs.download(info.downloadUrl, part);
    if (status === 403 && attempt === 0) {
      info = await deps.ask();
      continue;
    }
    if (status < 200 || status >= 300) {
      await fs.remove(part);
      throw new RestoreError('녹음을 받지 못했어요. 잠시 뒤 다시 시도해 주세요.');
    }
    break;
  }
  const got = await fs.size(part);
  if (got == null || got !== info.bytes) {
    await fs.remove(part);
    throw new RestoreError('받은 녹음이 온전하지 않아요. 다시 시도해 주세요.');
  }
  await fs.remove(target);
  await fs.move(part, target);
  await deps.setPath(target);
  return target;
}
