import type { DreamRepo } from '@shared/db';

/**
 * 시연용 꿈 기록(최종 데모 12/3, 이슈 #201 · #205). **실제 사용 기록이 아니다** — 데모에서 「시연용으로 미리 넣은 기록」이라고
 * 밝히는 것을 전제로 넣는다(사용자 결정 2026-11-29). 개발용 줄의 진단 화면에서만 넣을 수 있고, 최종 번들은 그 줄을 숨긴다.
 *
 * **누를 때마다 20건을 새로 넣는다**(2026-11-30 사용자: 「언제든 다시 넣을 수 있도록」 · 「중복되어 들어가도 내가 다시
 * 삭제하면 되니까」). 전에는 한 번만 들어가게 막았는데, 지운 뒤 다시 넣을 수 없어 막는 것을 뺐다. 날짜는 누른 날까지
 * 거꾸로 7일 — 12/2에 누르면 데모 날(12/3) 어제까지 연속 7일이 된다.
 *
 * 무엇을 보이려는 재료인가(플래너 118 flow 2장)
 * - 마이 탭 통계 — 누른 날까지 7일, 하루도 빠지지 않게(연속 기록일)
 * - 꿈 로그 검색 — 「바다」 · 「고양이」 · 「할머니」가 두 번 이상 걸리게
 * - 여러 개 지우기 — 지워도 되는 짧은 메모 넷(「메모 —」로 시작)
 * - 미확인 표시 — 누른 날 것 둘은 확인하지 않은 채
 *
 * 녹음은 넣지 않는다. 받아쓴 글 + 원본 녹음 장면은 실제로 말해서 남긴 기록으로 보인다.
 * 서버에 올라가도 꿈 나눔에는 나가지 않는다(나눔은 사용자가 고를 때만).
 */
export type SeedDream = {
  /** 누른 날에서 며칠 전인가(0 = 누른 날) */
  daysAgo: number;
  /** 그날의 시각(기기 시간대) */
  hour: number;
  minute: number;
  title: string | null;
  text: string;
  reviewed: boolean;
};

export const SEED_DREAMS: SeedDream[] = [
  { daysAgo: 6, hour: 6, minute: 12, reviewed: true, title: '바다 위를 걷는 꿈',
    text: '파도가 발밑에서 유리처럼 단단했다. 멀리 등대가 깜빡였고, 걸을수록 바다 색이 연해졌다. 끝까지 가 보려다 깼다.' },
  { daysAgo: 6, hour: 6, minute: 40, reviewed: true, title: null,
    text: '메모 — 아까 꿈에 우산이 나왔는데 색이 기억 안 남' },
  { daysAgo: 6, hour: 7, minute: 5, reviewed: true, title: '구름 위 운동장',
    text: '학교 운동장이 구름 위에 떠 있었다. 공을 차면 천천히 떠올라 돌아오지 않았다.' },
  { daysAgo: 5, hour: 5, minute: 58, reviewed: true, title: '고양이가 운전하는 버스',
    text: '노란 버스를 탔는데 운전석에 회색 고양이가 앉아 있었다. 정류장마다 고양이가 꼬리로 문을 열어 줬다. 내릴 곳을 몰라서 계속 탔다.' },
  { daysAgo: 5, hour: 6, minute: 33, reviewed: true, title: null,
    text: '오래된 엘리베이터가 층마다 다른 계절에 멈췄다. 겨울 층에서 내렸다.' },
  { daysAgo: 5, hour: 7, minute: 20, reviewed: true, title: '기차 안의 정원',
    text: '기차 한 칸이 통째로 정원이었다. 창밖은 밤인데 안은 햇빛이 들었다.' },
  { daysAgo: 4, hour: 5, minute: 56, reviewed: true, title: '할머니 집 마당',
    text: '어릴 때 살던 할머니 집 마당에 감나무가 그대로 있었다. 할머니가 평상에서 옥수수를 쪄 주셨고, 마당 끝에 처음 보는 문이 하나 있었다.' },
  { daysAgo: 4, hour: 6, minute: 30, reviewed: true, title: null,
    text: '메모 — 문 너머가 궁금했는데 못 열어 봄' },
  { daysAgo: 4, hour: 7, minute: 2, reviewed: true, title: '빈 극장의 피아노',
    text: '아무도 없는 극장 무대에 피아노가 혼자 연주하고 있었다. 객석에 앉자 곡이 내가 좋아하던 노래로 바뀌었다.' },
  { daysAgo: 3, hour: 6, minute: 20, reviewed: true, title: null,
    text: '친구와 우산을 같이 썼는데 우산 안에서만 눈이 내렸다.' },
  { daysAgo: 3, hour: 6, minute: 50, reviewed: true, title: '도서관 계단',
    text: '도서관 계단을 내려가는데 끝이 없었다. 층마다 같은 사서가 같은 책을 건네줬다.' },
  { daysAgo: 3, hour: 7, minute: 12, reviewed: true, title: '시험지가 백지',
    text: '시험 시작 종이 울렸는데 시험지에 아무것도 적혀 있지 않았다. 다들 열심히 쓰고 있어서 손을 들었는데 선생님이 고양이 소리로 대답했다.' },
  { daysAgo: 2, hour: 6, minute: 5, reviewed: true, title: '하늘을 나는 자전거',
    text: '동네 언덕을 자전거로 내려가다가 바퀴가 땅에서 떴다. 지붕들 위로 날아서 바다가 보이는 데까지 갔다. 브레이크를 잡으니 천천히 내려왔다.' },
  { daysAgo: 2, hour: 6, minute: 22, reviewed: true, title: null,
    text: '메모 — 자전거 꿈 또 꾸고 싶다' },
  { daysAgo: 2, hour: 7, minute: 15, reviewed: true, title: '이사 가는 집',
    text: '이삿짐을 싸는데 상자를 열 때마다 어릴 때 장난감이 나왔다. 엄마가 다 가져가도 된다고 했다.' },
  { daysAgo: 1, hour: 6, minute: 15, reviewed: true, title: '눈 오는 놀이공원',
    text: '한여름인데 놀이공원에 눈이 내렸다. 회전목마가 썰매로 바뀌어 눈밭을 돌았다.' },
  { daysAgo: 1, hour: 6, minute: 44, reviewed: true, title: '할머니와 구름 시장',
    text: '할머니랑 시장에 갔는데 가게마다 파는 게 전부 구름이었다. 할머니가 제일 큰 구름을 골라 주셨다.' },
  { daysAgo: 1, hour: 7, minute: 8, reviewed: true, title: null,
    text: '메모 — 구름 시장 꿈, 할머니 목소리가 또렷했음' },
  { daysAgo: 0, hour: 6, minute: 48, reviewed: false, title: null,
    text: '바닷속 도서관에서 책을 빌렸다. 책장을 넘기면 물고기가 튀어나왔다.' },
  { daysAgo: 0, hour: 7, minute: 3, reviewed: false, title: null,
    text: '고양이 여러 마리가 우리 집 거실에서 회의를 하고 있었다. 내가 들어가자 다들 조용해졌다.' },
];

/** 그날 그 시각(기기 시간대)을 ISO로 */
export function seedTime(d: SeedDream, now: Date): string {
  const t = new Date(now);
  t.setDate(t.getDate() - d.daysAgo);
  t.setHours(d.hour, d.minute, 0, 0);
  // 그날 아침 그 시각 전에 누르면 미래 시각이 된다 — 누른 시각 바로 앞으로 당긴다
  if (t.getTime() >= now.getTime()) return new Date(now.getTime() - 60_000).toISOString();
  return t.toISOString();
}

/** 넣은 수를 돌려준다. 누를 때마다 새로 넣는다(중복은 사용자가 지운다) */
export async function seedDemoDreams(
  repo: Pick<DreamRepo, 'create' | 'update'>,
  now: Date = new Date(),
): Promise<number> {
  let n = 0;
  for (const d of SEED_DREAMS) {
    const at = seedTime(d, now);
    const created = await repo.create({ recordedAt: at, title: d.title, text: d.text });
    if (d.reviewed) await repo.update(created.id, { reviewedAt: at });
    n += 1;
  }
  return n;
}
