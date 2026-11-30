/**
 * 시연용 꿈 기록(`seedDemoDreams`, 이슈 #201 · #205). 저장소는 메모리로 흉내 낸다.
 */
import { SEED_DREAMS, seedDemoDreams } from '@features/demo/seed';
import { recordStats } from '@features/log/stats';

function fakeRepo() {
  const rows = [];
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
  };
}

// 12/2 저녁 6시(기기 시간대) — 최종 OTA 직전에 누른다
const NOW = new Date(2026, 11, 2, 18, 0, 0);

const cases = [
  {
    key: 'D1',
    title: '20건을 넣고, 누른 날까지 7일 연속 — 다음 날(데모)에도 어제부터 7일로 이어진다',
    run: async () => {
      const repo = fakeRepo();
      const n = await seedDemoDreams(repo, NOW);
      const s = recordStats(repo.rows.map((r) => r.recordedAt), NOW);
      const next = recordStats(repo.rows.map((r) => r.recordedAt), new Date(2026, 11, 3, 16, 30, 0));
      return { got: [n, SEED_DREAMS.length, s.streak, next.streak], want: [20, 20, 7, 7] };
    },
  },
  {
    key: 'D2',
    title: '다시 누르면 또 20건 — 지운 뒤에도 다시 넣을 수 있다(사용자 요청 #205)',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      const again = await seedDemoDreams(repo, NOW);
      return { got: [again, repo.rows.length], want: [20, 40] };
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
    title: '검색 재료 — 「바다」 · 「고양이」 · 「할머니」가 두 건 이상, 「메모」로 시작하는 지울 기록 넷',
    run: async () => {
      const repo = fakeRepo();
      await seedDemoDreams(repo, NOW);
      const hit = (w) => repo.rows.filter((r) => `${r.title ?? ''} ${r.text ?? ''}`.includes(w)).length;
      const memo = repo.rows.filter((r) => (r.text ?? '').startsWith('메모')).length;
      return { got: [hit('바다') >= 2, hit('고양이') >= 2, hit('할머니') >= 2, memo], want: [true, true, true, 4] };
    },
  },
  {
    key: 'D5',
    title: '모든 기록이 누른 시각보다 앞이다 — 아침 6시에 눌러도 미래 시각이 없다',
    run: async () => {
      const early = new Date(2026, 11, 2, 6, 0, 0);
      const a = fakeRepo();
      await seedDemoDreams(a, NOW);
      const b = fakeRepo();
      await seedDemoDreams(b, early);
      return {
        got: [a.rows.every((r) => new Date(r.recordedAt) < NOW), b.rows.every((r) => new Date(r.recordedAt) < early)],
        want: [true, true],
      };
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
