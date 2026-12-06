import {
  EMPTY_PET_SLOTS,
  PET_INTENTS,
  normalizePetQuestion,
  sanitizeSlots,
  type PetCategory,
  type PetIntent,
  type PetPeriod,
  type PetRegion,
  type PetSlots,
  type PetTime,
  type PetVisit,
} from './pet-intent-contract';
import { PET_REGIONS_KO_V1 } from './pet-regions-ko-v1';

/**
 * `pet-rule-ko-v1` — on-device Korean intent classifier (squirrel-pet-companion R9).
 * Deterministic and network-free. Keyword lists are versioned with this module; changing them
 * requires a new version name and golden table update.
 */
export const PET_RULE_VERSION = 'pet-rule-ko-v1';

const ANCHOR = 3;
const SUPPORT = 1;
const ACCEPT_MIN = 3;
const ACCEPT_MARGIN = 2;

/** Longest first so `에서` wins over `서`-free `에`. */
const PARTICLES = [
  '이랑', '에서', '으로', '한테', '에게', '부터', '까지', '처럼', '하고',
  '은', '는', '이', '가', '을', '를', '에', '로', '와', '과', '도', '만', '의', '랑', '요',
] as const;

/** Negated visit phrases. They score `RECOMMEND_UNVISITED` and are masked before other intents. */
const NEGATED_VISIT = ['아직안간', '못가본', '안가본', '가보지', '안간'] as const;

type Lexicon = Readonly<{ anchors: readonly string[]; support: readonly string[] }>;
const LEXICON: Readonly<Record<PetIntent, Lexicon>> = Object.freeze({
  NEARBY_SAVED: { anchors: ['근처', '주변', '가까운', '여기'], support: ['저장한', '뭐있'] },
  PLAN_DAY: { anchors: ['일정', '코스', '동선', '하루', '계획', '짜줘', '짜봐', '짜자', '짜볼'], support: ['데이트', '놀러', '갈래'] },
  RECOMMEND_UNVISITED: { anchors: [...NEGATED_VISIT, '깨워', '잊어버린', '잊은', '묵혀'], support: ['추천', '골라', '가볼', '갈만한', '오래된'] },
  SEARCH_LIBRARY: { anchors: ['찾아', '찾기', '검색', '보관함'], support: ['저장', '어디', '목록'] },
  RECALL_VISITS: { anchors: ['다녀온', '다녀왔', '갔던', '갔었', '가본곳', '방문기록', '방문한'], support: ['지난', '최근', '저번'] },
  SHOW_JOBS: { anchors: ['진행', '처리중', '작업', '추출', '후보'], support: ['알림', '기다리'] },
  HELP: { anchors: ['도움말', '뭐할수', '사용법', '뭐해줄'], support: ['어떻게'] },
});

const TIME_RULES: readonly (readonly [string, PetTime])[] = [
  ['다음주말', 'NEXT_WEEKEND'],
  ['이번주말', 'THIS_WEEKEND'],
  ['주말', 'THIS_WEEKEND'],
  ['오늘밤', 'TONIGHT'],
  // A day word wins over a bare evening word: "내일 밤" is tomorrow, not tonight.
  ['내일', 'TOMORROW'],
  ['저녁', 'TONIGHT'],
  ['밤', 'TONIGHT'],
  ['오늘', 'TODAY'],
];
const CATEGORY_RULES: readonly (readonly [string, PetCategory])[] = [
  ['카페', 'CAFE'], ['커피', 'CAFE'], ['디저트', 'CAFE'],
  ['맛집', 'FOOD'], ['식당', 'FOOD'], ['밥', 'FOOD'],
  ['전시', 'EXHIBITION'], ['미술관', 'EXHIBITION'], ['갤러리', 'EXHIBITION'],
  ['팝업', 'POPUP'],
];
const PERIOD_RULES: readonly (readonly [string, PetPeriod])[] = [
  ['지난주', 'LAST_WEEK'],
  ['저번주', 'LAST_WEEK'],
  ['지난달', 'LAST_MONTH'],
  ['저번달', 'LAST_MONTH'],
];
const NEARBY_WORDS = ['근처', '주변', '가까운'] as const;
const VISITED_WORDS = ['가본', '다녀온'] as const;

/** Words that may precede `에서/쪽` but are never a place name. */
const NON_REGION_STEMS = new Set([
  ...NEARBY_WORDS, '여기', '거기', '어디', '보관함', '저장', '일정', '코스', '지도', '오늘', '내일', '주말',
  ...CATEGORY_RULES.map(([word]) => word),
]);

export type PetToken = Readonly<{ raw: string; stem: string; start: number }>;

export type PetRuleResult =
  | Readonly<{ kind: 'invalid' }>
  | Readonly<{
      kind: 'accepted';
      question: string;
      intent: PetIntent;
      slots: PetSlots;
      score: number;
      runnerUp: number;
    }>
  | Readonly<{ kind: 'cliff'; question: string; best: PetIntent | null; score: number; runnerUp: number }>;

const TRAILING_PUNCTUATION = /[?!.,~…·]+$/u;

export function stripParticle(token: string): string {
  const bare = token.replace(TRAILING_PUNCTUATION, '');
  for (const particle of PARTICLES) {
    if (bare.length > particle.length && bare.endsWith(particle)) return bare.slice(0, -particle.length);
  }
  return bare;
}

export function tokenizePetQuestion(question: string): readonly PetToken[] {
  const tokens: PetToken[] = [];
  const pattern = /\S+/gu;
  for (let match = pattern.exec(question); match !== null; match = pattern.exec(question)) {
    tokens.push({ raw: match[0], stem: stripParticle(match[0]), start: match.index });
  }
  return tokens;
}

function scoreLexicon(text: string, lexicon: Lexicon): number {
  let score = 0;
  for (const word of lexicon.anchors) if (text.includes(word)) score += ANCHOR;
  for (const word of lexicon.support) if (text.includes(word)) score += SUPPORT;
  return score;
}

function hasAnchor(text: string, intent: PetIntent): boolean {
  return LEXICON[intent].anchors.some((word) => text.includes(word));
}

function maskNegatedVisits(compact: string): string {
  let masked = compact;
  for (const phrase of NEGATED_VISIT) masked = masked.split(phrase).join('#'.repeat(phrase.length));
  return masked;
}

function firstRule<T>(text: string, rules: readonly (readonly [string, T])[]): T | null {
  for (const [word, value] of rules) if (text.includes(word)) return value;
  return null;
}

function extractRegion(tokens: readonly PetToken[], compact: string): PetRegion | null {
  if (NEARBY_WORDS.some((word) => compact.includes(word))) return { kind: 'NEARBY' };
  for (const token of tokens) {
    const stem = token.stem;
    if (stem.length === 0 || NON_REGION_STEMS.has(stem)) continue;
    const bare = token.raw.replace(TRAILING_PUNCTUATION, '');
    const marked = bare.endsWith('에서') || bare.endsWith('쪽');
    const markedStem = bare.endsWith('쪽') ? bare.slice(0, -1) : stem;
    // A region name may end in a syllable that also reads as a particle (여의도, 종로): match it whole first.
    if (bare !== stem && PET_REGIONS_KO_V1.has(bare)) return { kind: 'SPAN', start: token.start, end: token.start + bare.length };
    if (PET_REGIONS_KO_V1.has(stem)) return { kind: 'SPAN', start: token.start, end: token.start + stem.length };
    if (marked && markedStem.length > 0 && !NON_REGION_STEMS.has(markedStem))
      return { kind: 'SPAN', start: token.start, end: token.start + markedStem.length };
  }
  return null;
}

function extractVisit(compact: string): PetVisit | null {
  if (NEGATED_VISIT.some((phrase) => compact.includes(phrase))) return 'UNVISITED';
  const masked = maskNegatedVisits(compact);
  return VISITED_WORDS.some((word) => masked.includes(word)) ? 'VISITED' : null;
}

export function classifyPetQuestion(text: string): PetRuleResult {
  const question = normalizePetQuestion(text);
  if (question === null) return { kind: 'invalid' };
  const tokens = tokenizePetQuestion(question);
  const compact = tokens.map((token) => token.stem).join('');
  const masked = maskNegatedVisits(compact);
  const scores = PET_INTENTS.map((intent) => ({
    intent,
    score: scoreLexicon(intent === 'RECOMMEND_UNVISITED' ? compact : masked, LEXICON[intent]),
  }));
  const ranked = [...scores].sort((a, b) => b.score - a.score || PET_INTENTS.indexOf(a.intent) - PET_INTENTS.indexOf(b.intent));
  const first = ranked[0]!;
  const second = ranked[1]!;
  let intent: PetIntent = first.intent;
  const bothNearbyAndUnvisited = hasAnchor(masked, 'NEARBY_SAVED') && hasAnchor(compact, 'RECOMMEND_UNVISITED');
  if (bothNearbyAndUnvisited) intent = 'RECOMMEND_UNVISITED';
  const accepted =
    bothNearbyAndUnvisited || (first.score >= ACCEPT_MIN && first.score - second.score >= ACCEPT_MARGIN);
  if (!accepted) {
    return { kind: 'cliff', question, best: first.score > 0 ? first.intent : null, score: first.score, runnerUp: second.score };
  }
  const region = extractRegion(tokens, compact);
  let slots: PetSlots = {
    ...EMPTY_PET_SLOTS,
    time: firstRule(compact, TIME_RULES),
    category: firstRule(compact, CATEGORY_RULES),
    region,
    period: firstRule(compact, PERIOD_RULES),
    visit: null,
  };
  if (intent === 'RECOMMEND_UNVISITED' && region?.kind === 'SPAN') {
    intent = 'SEARCH_LIBRARY';
    slots = { ...slots, visit: 'UNVISITED' };
  } else if (intent === 'SEARCH_LIBRARY') {
    slots = { ...slots, visit: extractVisit(compact) };
  }
  const score = Math.max(first.score, scores.find((entry) => entry.intent === intent)?.score ?? 0);
  return { kind: 'accepted', question, intent, slots: sanitizeSlots(intent, slots), score, runnerUp: second.score };
}
