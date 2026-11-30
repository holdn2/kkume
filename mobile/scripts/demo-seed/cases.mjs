/**
 * 시연용 꿈 기록(`seedDemoDreams`, 이슈 #201). 저장소는 메모리로 흉내 낸다.
 */
import { SEED_DREAMS, seedDemoDreams } from '@features/demo/seed';
import { recordStats } from '@features/log/stats';

function fakeRepo() {
  const rows = [];
  const settings = new Map();
  let n = 0;
  return {
    rows,
    async create(d) {
      const row = { id: `x${++n}`, recordedAt: d.recordedAt, title: d.title ?? null, text: d.text ?? null, reviewedAt: null };
      rows.push(row);
      return row;
    },
    async update(id, patch) {
      const r = rows.find((x) => x.id === id);
      Object.assign(r, patch);
      return r;
    },
    async getSetting(k) {
      return settings.get(k) ?? null;
    },
    async setSetting(k, v) {
      settings.set(k, v);
    },
  };
}

// 12/2 저녁 6시(기기 시간대) — 최종 OTA 직전에 누른다
const NOW = new Date(2026, 11, 2, 18, 0, 0);

const cases = [
  {
    key: 'D1',
    title: '열 건을 넣고, 누른 날까지 6일 연속 — 다음 날(데모)에도 어제부터 6일로 이어진다',
    run: async () => {
      const repo = fakeRepo();
      const n = await seedDemoDreams(repo, NOW);
      const s = recordStats(repo.rows.map((r) => r.recordedAt), NOW);
      const next = recordStats(repo.rows.map((r) => r.recordedAt), new Date(2026, 11, 3, 16, 30, 0));
      return { got: [n, s.total, s.streak, next.streak], want: [SEED_DREAMS.length, 10, 6, 6] };
    },
  },
  {
    key: 'D6',
    title: '11/30에 넣고 12/2에 다시 누르면 12/1 · 12/2만 채운다 — 데모 날 어제까지 8일 연속',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, new Date(2026, 10, 30, 14, 0, 0));
      const more = await seedDemoDreams(repo, new Date(2026, 11, 2, 18, 0, 0));
      const demo = recordStats(repo.rows.map((r) => r.recordedAt), new Date(2026, 11, 3, 16, 30, 0));
      return { got: [more, repo.rows.length, demo.streak], want: [2, 12, 8] };
    },
  },
  {
    key: 'D7',
    title: '채운 것 중 다시 누른 날 것만 미확인 — 어제 것은 확인함',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, new Date(2026, 10, 30, 14, 0, 0));
      await seedDemoDreams(repo, new Date(2026, 11, 2, 18, 0, 0));
      const added = repo.rows.slice(10);
      return { got: added.map((r) => !!r.reviewedAt), want: [true, false] };
    },
  },
  {
    key: 'D2',
    title: '같은 날 두 번 눌러도 한 벌만 들어간다',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      const again = await seedDemoDreams(repo, NOW);
      return { got: [again, repo.rows.length], want: [0, 10] };
    },
  },
  {
    key: 'D3',
    title: '미확인은 둘(누른 날 것) — 나머지는 확인함',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      return { got: repo.rows.filter((r) => !r.reviewedAt).length, want: 2 };
    },
  },
  {
    key: 'D4',
    title: '검색 재료 — 「바다」 · 「고양이」 · 「할머니」가 두 건 이상, 「메모」로 시작하는 지울 기록 셋',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      const hit = (w) => repo.rows.filter((r) => `${r.title ?? ''} ${r.text ?? ''}`.includes(w)).length;
      const memo = repo.rows.filter((r) => (r.text ?? '').startsWith('메모')).length;
      return { got: [hit('바다') >= 2, hit('고양이') >= 2, hit('할머니') >= 2, memo], want: [true, true, true, 3] };
    },
  },
  {
    key: 'D5',
    title: '모든 기록이 누른 시각보다 앞이다(저녁에 누르면 미래 시각이 없다)',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      return { got: repo.rows.every((r) => new Date(r.recordedAt) < NOW), want: true };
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
