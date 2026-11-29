/**
 * 새 기기에서 녹음 되받기(`restoreWith`, 이슈 #197). 파일 시스템과 서버를 손으로 돌린다.
 */
import { RestoreError, restoreWith } from '@shared/audio/restoreCore';

const DIR = 'file:///docs/ExpoAudio/';

/** statuses: 받기마다 돌려줄 HTTP 상태. sizes: 받은 파일 크기(받기마다) */
function rig({ statuses = [200], sizes = [1000], bytes = 1000, format = 'wav', askFails = null } = {}) {
  const files = new Map();
  const log = [];
  let asks = 0;
  let downloads = 0;
  let saved = null;
  const fs = {
    dir: DIR,
    async ensureDir(p) {
      log.push(`mkdir ${p}`);
    },
    async download(url, to) {
      const status = statuses[Math.min(downloads, statuses.length - 1)];
      const size = sizes[Math.min(downloads, sizes.length - 1)];
      downloads += 1;
      log.push(`get ${url}`);
      if (status >= 200 && status < 300) files.set(to, size);
      return status;
    },
    async size(p) {
      return files.has(p) ? files.get(p) : null;
    },
    async move(from, to) {
      files.set(to, files.get(from));
      files.delete(from);
    },
    async remove(p) {
      files.delete(p);
    },
  };
  const deps = {
    fs,
    async ask() {
      asks += 1;
      if (askFails) throw askFails;
      return { downloadUrl: `https://s3/sig${asks}`, format, bytes, expiresAt: '2026-12-01T00:00:00Z' };
    },
    async setPath(p) {
      saved = p;
    },
  };
  return { deps, files, log, asks: () => asks, saved: () => saved };
}

const run = async (r) => {
  try {
    return { ok: await restoreWith('d1', r.deps) };
  } catch (e) {
    return { err: e instanceof RestoreError ? 'RestoreError' : (e?.code ?? String(e)) };
  }
};

export const cases = [
  {
    key: 'R1',
    title: '받으면 녹음 폴더에 <id>.<format>으로 두고 경로를 적는다 — 받다 만 이름(.part)은 남지 않는다',
    run: async () => {
      const r = rig();
      const out = await run(r);
      return {
        got: [out.ok, r.saved(), [...r.files.keys()]],
        want: [`${DIR}d1.wav`, `${DIR}d1.wav`, [`${DIR}d1.wav`]],
      };
    },
  },
  {
    key: 'R2',
    title: 'm4a 로 올라간 녹음은 m4a 로 둔다',
    run: async () => {
      const r = rig({ format: 'm4a' });
      return { got: (await run(r)).ok, want: `${DIR}d1.m4a` };
    },
  },
  {
    key: 'R3',
    title: 'S3 가 403 이면 주소를 한 번 새로 받아 다시 받는다(서명이 임시 자격증명에 묶임, 문서 120)',
    run: async () => {
      const r = rig({ statuses: [403, 200] });
      const out = await run(r);
      return { got: [out.ok, r.asks(), r.log.filter((l) => l.startsWith('get'))], want: [`${DIR}d1.wav`, 2, ['get https://s3/sig1', 'get https://s3/sig2']] };
    },
  },
  {
    key: 'R4',
    title: '403 이 두 번이면 실패 — 끝없이 다시 묻지 않는다. 경로를 적지 않는다',
    run: async () => {
      const r = rig({ statuses: [403, 403, 403] });
      const out = await run(r);
      return { got: [out.err, r.asks(), r.saved(), r.files.size], want: ['RestoreError', 2, null, 0] };
    },
  },
  {
    key: 'R5',
    title: '받은 크기가 bytes 와 다르면 버리고 실패 — 반쯤 받은 파일을 원본으로 두지 않는다',
    run: async () => {
      const r = rig({ sizes: [400], bytes: 1000 });
      const out = await run(r);
      return { got: [out.err, r.saved(), r.files.size], want: ['RestoreError', null, 0] };
    },
  },
  {
    key: 'R6',
    title: '서버 오류(no_audio 등)는 그대로 던진다 — 화면이 서버 문구를 보인다. 파일을 만들지 않는다',
    run: async () => {
      const r = rig({ askFails: { code: 'no_audio', status: 404, message: '올라간 녹음이 없어요.' } });
      const out = await run(r);
      return { got: [out.err, r.files.size, r.saved()], want: ['no_audio', 0, null] };
    },
  },
  {
    key: 'R7',
    title: 'S3 500 이면 실패, 받다 만 파일을 지운다',
    run: async () => {
      const r = rig({ statuses: [500] });
      const out = await run(r);
      return { got: [out.err, r.files.size, r.asks()], want: ['RestoreError', 0, 1] };
    },
  },
  {
    key: 'R8',
    title: '이미 같은 이름 파일이 있으면(전에 받다 실패) 새로 받은 것으로 바꾼다',
    run: async () => {
      const r = rig({ sizes: [1000] });
      r.files.set(`${DIR}d1.wav`, 3);
      r.files.set(`${DIR}d1.wav.part`, 7);
      const out = await run(r);
      return { got: [out.ok, r.files.get(`${DIR}d1.wav`), r.files.has(`${DIR}d1.wav.part`)], want: [`${DIR}d1.wav`, 1000, false] };
    },
  },
];

let failed = 0;
for (const c of cases) {
  let got;
  let want;
  let error = null;
  try {
    ({ got, want } = await c.run());
  } catch (e) {
    error = e;
  }
  const pass = !error && JSON.stringify(got) === JSON.stringify(want);
  if (!pass) failed += 1;
  console.log(`${c.key}  ${pass ? '정상' : '실패'} ${c.title}`);
  if (!pass) console.log(`            ${error ? `예외 ${error.message}` : `받음 ${JSON.stringify(got)}\n            기대 ${JSON.stringify(want)}`}`);
}
console.log(`\n${cases.length}개 중 실패 ${failed}개`);
if (failed) process.exitCode = 1;
