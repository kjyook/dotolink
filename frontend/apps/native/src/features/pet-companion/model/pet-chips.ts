import {
  EMPTY_PET_SLOTS,
  libraryQueryText,
  regionText,
  type PetCategory,
  type PetDecisionIntent,
  type PetIntent,
  type PetIntentDecision,
  type PetPeriod,
  type PetTime,
} from '../intent/pet-intent-contract';

/** Tier 1 chips: fixed intent and slots, no inference and no network (R7). */
export type PetChip = Readonly<{ id: string; label: string; question: string; decision: PetIntentDecision }>;

const chip = (id: string, label: string, question: string, intent: PetIntent, slots: Partial<PetIntentDecision['slots']> = {}): PetChip =>
  Object.freeze({ id, label, question, decision: Object.freeze({ intent, slots: Object.freeze({ ...EMPTY_PET_SLOTS, ...slots }) }) });

export const PET_CHIPS: readonly PetChip[] = Object.freeze([
  chip('nearby', '이 근처 저장한 곳', '이 근처 저장한 곳', 'NEARBY_SAVED'),
  chip('unvisited', '안 가본 곳 중에 추천받기', '안 가본 곳 중에 추천받기', 'RECOMMEND_UNVISITED'),
  chip('weekend', '이번 주말 일정 짜기', '이번 주말 일정 짜줘', 'PLAN_DAY', { time: 'THIS_WEEKEND' }),
  chip('visits', '최근에 다녀온 곳', '최근에 다녀온 곳', 'RECALL_VISITS'),
  chip('jobs', '하던 일 보기', '하던 일 보기', 'SHOW_JOBS'),
  chip('help', '뭘 할 수 있어요?', '뭘 할 수 있어요?', 'HELP'),
]);

const INTENT_LABELS: Readonly<Record<PetDecisionIntent, string>> = {
  NEARBY_SAVED: '근처 저장한 곳',
  PLAN_DAY: '하루 일정',
  RECOMMEND_UNVISITED: '안 가본 곳 추천',
  SEARCH_LIBRARY: '보관함 찾기',
  RECALL_VISITS: '방문 되짚기',
  SHOW_JOBS: '하던 일',
  HELP: '도움말',
  RECOMMEND_NEW: '새 장소 추천',
};
const TIME_LABELS: Readonly<Record<PetTime, string>> = {
  TODAY: '오늘', TONIGHT: '오늘 저녁', TOMORROW: '내일', THIS_WEEKEND: '이번 주말', NEXT_WEEKEND: '다음 주말',
};
const CATEGORY_LABELS: Readonly<Record<PetCategory, string>> = {
  CAFE: '카페', FOOD: '맛집', EXHIBITION: '전시', POPUP: '팝업',
};
const PERIOD_LABELS: Readonly<Record<PetPeriod, string>> = { LAST_WEEK: '최근 일주일', LAST_MONTH: '최근 한 달' };

export type PetTier = 'chip' | 'rule' | 'ai';

const TIER_LABELS: Readonly<Record<PetTier, string>> = { chip: '버튼', rule: '규칙', ai: 'AI' };

/**
 * "이렇게 이해했어요: 보관함 찾기 · 카페 · 성수 (규칙)" (R12). The paid step adds its charge after the tier
 * (`squirrel-pet-ai-questions` R6): "… (AI · 도토리 10개 사용)".
 */
export function petTraceLine(question: string, decision: PetIntentDecision, tier: PetTier, charge: string | null = null): string {
  const { slots } = decision;
  const parts = [INTENT_LABELS[decision.intent]];
  if (slots.time) parts.push(TIME_LABELS[slots.time]);
  if (slots.category) parts.push(CATEGORY_LABELS[slots.category]);
  if (slots.region?.kind === 'NEARBY') parts.push('근처');
  const region = decision.intent === 'SEARCH_LIBRARY' ? libraryQueryText(question, slots.region) : regionText(question, slots.region);
  if (region) parts.push(region);
  if (slots.period) parts.push(PERIOD_LABELS[slots.period]);
  if (slots.visit) parts.push(slots.visit === 'UNVISITED' ? '안 가본 곳' : '가본 곳');
  return `이렇게 이해했어요: ${parts.join(' · ')} (${[TIER_LABELS[tier], charge].filter(Boolean).join(' · ')})`;
}

export const PET_HELP_TEXT =
  '근처 저장한 곳, 안 가본 곳 추천, 보관함 찾기, 다녀온 곳, 하루 일정 짜기를 도와줄 수 있어요.';
export const PET_CLIFF_TEXT = '아직 그건 잘 몰라요. 아래 버튼으로 물어봐 주세요.';
/** `squirrel-pet-ai-questions` R1: the paid offer under the cliff answer. Never taken automatically. */
export const PET_AI_OFFER_LABEL = 'AI에게 물어보기(도토리 10개)';
/** R6: the paid step's trace when nothing was understood. */
export const petRefundTraceLine = (charge: string): string => `AI에게 물어봤어요 (AI · ${charge})`;
