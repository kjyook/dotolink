/**
 * 표시 언어 런타임. 한국어 원문을 화면에 그리기 직전에만 영어로 바꾼다.
 *
 * 이 모듈은 `react-native`, `expo`, 저장소를 import하지 않는다. 언어 결정과 저장은 app root
 * (`src/app/display-language.ts`)가 소유하고, 여기에는 결정된 언어와 사전만 설치된다.
 *
 * 사전 형식 (`EnglishCopy.entries`)
 * - key는 소스에 있는 한국어 원문 그대로다. 앞뒤 공백은 빼고 적는다.
 * - 변수가 섞인 문구는 key에 자리를 적는다. `{0}`은 아무 값, `{0:n}`은 숫자(`1,234`, `3.5`)다.
 *   예: `'총 {0:n}회 방문'`. 소스의 템플릿·연결·JSX 조합이 만든 최종 문자열과 대조한다.
 * - 값이 문자열이면 `{0}`에 자리 값이 원문 그대로 들어간다. 자리 값도 UI 문구라서 번역해야 하면
 *   `{0:t}`로 적는다. 장소 이름 같은 콘텐츠 자리는 `{0}`으로 두어 원문을 유지한다.
 * - 단·복수나 어순 계산이 필요하면 값을 함수로 적는다. 인자는 자리 값 배열이다.
 *   예: `'장소 {0:n}곳': ([n = '']) => `${n} ${plural(n, 'place', 'places')}``.
 * - `Text` 안에 다른 요소가 섞인 문구는 key에 `<0/>`로 요소 자리를 적는다.
 *   예: `'<0/>에 동의합니다'`.
 * - `거리 · 시간`처럼 가운뎃점(` · `)으로 이은 문구는 전체가 사전에 없으면 조각마다 조회한다.
 *   조각이 각각 사전에 있으면 이은 문구를 따로 적지 않아도 된다.
 * - `{0} 닫기` 같은 넓은 패턴은 `설정 닫기` 같은 고정 문구와도 맞는다. 고정 문구는 자리 값(`설정`)이
 *   사전에 있거나 문구 전체가 따로 등록돼 있어야 한다. 결과에 한글이 남으면 누락 검사가 실패한다.
 * - 번역하지 않을 한국어 리터럴은 `excluded`에 사유와 함께 적는다. 누락 검사가 이 목록을 읽는다.
 *
 * 사용법
 * - 공통 `Text`는 children을 자동으로 번역한다. 콘텐츠(장소 이름, 사용자 입력 등)를 그리는
 *   `Text`에는 `translate={false}`를 준다. 받은 문자열을 대신 그리는 공용 컴포넌트(`Button`,
 *   `PillAction`, `FeatureHeader`, `Toast`, `ContentImage`)도 같은 prop을 받는다.
 * - `translateText`의 결과를 공통 `Text`에 넣을 때는 `translate={false}`를 주어 두 번 조회하지 않는다.
 * - `Text` 밖 표시 지점(`accessibilityLabel`, `placeholder`, `Alert.alert`, announce,
 *   React Native `Text` 직접 사용, Skia 텍스트)은 그리기 직전에 `translateText(값)`을 호출한다.
 * - 표시용 날짜·숫자 형식은 `'ko-KR'` 대신 `displayLocale()`을 쓴다.
 * - 번역 함수는 렌더와 이벤트 시점에만 호출한다. 언어가 정해지기 전인 module scope에서는
 *   호출하지 않는다.
 */

export type DisplayLanguage = 'ko' | 'en';
export type DisplayLocale = 'ko-KR' | 'en-US';

/** 문자열이면 자리 치환, 함수면 자리 값 배열을 받아 영어 문구를 만든다. */
export type EnglishEntry = string | ((slots: readonly string[]) => string);

export interface EnglishCopy {
  /** 사전의 소유자. feature slug, `shell` 또는 `common`. */
  readonly owner: string;
  /** `complete`인 소유자만 누락 검사 대상이다. */
  readonly status: 'pending' | 'complete';
  readonly entries: Readonly<Record<string, EnglishEntry>>;
  /** 번역하지 않는 한국어 리터럴과 그 사유. */
  readonly excluded?: Readonly<Record<string, string>>;
}

interface Pattern {
  readonly expression: RegExp;
  /** 정규식 capture 순서대로의 자리 번호. */
  readonly order: readonly number[];
  readonly anchor: string;
  readonly literalLength: number;
  readonly entry: EnglishEntry;
}

const HANGUL = /[ㄱ-ㆎ가-힣]/;
const KEY_SLOT = /\{(\d+)(?::(n))?\}/g;
const VALUE_SLOT = /\{(\d+)(?::(t))?\}/g;
const CACHE_LIMIT = 2000;
/** 메타 정보를 잇는 구분자. 전체 문구가 사전에 없으면 이 구분자로 나눈 조각을 각각 조회한다. */
const JOINER = ' · ';

let language: DisplayLanguage = 'ko';
let statics = new Map<string, EnglishEntry>();
let patterns: Pattern[] = [];
let patternsSorted = true;
const cache = new Map<string, string>();
/** 한글(콘텐츠)이 남은 번역 결과. 다시 조회해도 다른 패턴에 맞춰 또 바꾸지 않는다. */
const settled = new Set<string>();

export function containsHangul(value: string): boolean {
  return HANGUL.test(value);
}

/** 영어 단·복수 선택. `count`는 `1,234` 같은 표시 문자열이어도 된다. */
export function plural(count: string | number, one: string, other: string): string {
  const value = typeof count === 'number' ? count : Number(count.replace(/,/g, ''));
  return value === 1 ? one : other;
}

/**
 * 프로세스의 표시 언어와 사전을 설치한다. App root가 첫 렌더 전에 한 번 호출한다.
 * `ko`에서는 사전을 넘기지 않으며 모든 번역 함수가 입력을 그대로 돌려준다.
 */
export function installDisplayLanguage(
  next: DisplayLanguage,
  copies: readonly EnglishCopy[] = [],
): void {
  language = next;
  statics = new Map();
  patterns = [];
  patternsSorted = true;
  cache.clear();
  settled.clear();
  if (next === 'en') copies.forEach(registerEnglishCopy);
}

export function registerEnglishCopy(copy: EnglishCopy): void {
  for (const [key, entry] of Object.entries(copy.entries)) {
    if (!isPatternKey(key)) {
      if (!statics.has(key)) statics.set(key, entry);
      continue;
    }
    const pattern = compilePattern(key, entry);
    if (pattern) {
      patterns.push(pattern);
      patternsSorted = false;
    }
  }
  cache.clear();
  settled.clear();
}

export function displayLanguage(): DisplayLanguage {
  return language;
}

/** 표시용 날짜·시간·숫자 형식의 locale. 로직과 요청용 형식에는 쓰지 않는다. */
export function displayLocale(): DisplayLocale {
  return language === 'en' ? 'en-US' : 'ko-KR';
}

/**
 * UI 문구를 표시 언어로 바꾼다. `ko`이거나 사전에 없으면 입력을 그대로 돌려준다.
 * 앞뒤 공백은 보존하고, 이미 번역된 결과를 다시 넣어도 달라지지 않는다.
 */
export function translateText(text: string): string {
  if (language !== 'en' || !HANGUL.test(text)) return text;
  const cached = cache.get(text);
  if (cached !== undefined) return cached;
  const start = text.length - text.trimStart().length;
  const end = text.trimEnd().length;
  const core = text.slice(start, end);
  if (settled.has(core)) return text;
  const translated = lookup(core) ?? lookupJoined(core);
  const result =
    translated === undefined ? text : text.slice(0, start) + translated + text.slice(end);
  // 두 저장소는 함께 비운다. 따로 비우면 cache에 남은 입력의 결과가 `settled`에서만 빠진다.
  if (cache.size >= CACHE_LIMIT || settled.size >= CACHE_LIMIT) {
    cache.clear();
    settled.clear();
  }
  cache.set(text, result);
  // 콘텐츠 자리의 한글이 남은 결과(`Remove 성수 닫기`)가 다시 들어와도 그대로 둔다. 비워진 뒤에는
  // 그 결과를 기억하지 못하므로, 번역한 문자열을 보관했다가 다시 조회하는 코드는 만들지 않는다.
  if (translated !== undefined && translated !== core && HANGUL.test(translated)) {
    settled.add(translated);
  }
  return result;
}

/**
 * 문구 전체가 영어로 바뀌어 한글이 남지 않는지. 누락 검사가 쓴다. 패턴에 맞더라도 자리 값의
 * 한글이 결과에 남으면(`설정 닫기` → `Close 설정`) 영어가 없는 것으로 본다.
 */
export function hasEnglish(text: string): boolean {
  if (language !== 'en') return false;
  return !HANGUL.test(translateText(text));
}

function lookupJoined(core: string): string | undefined {
  if (!core.includes(JOINER)) return undefined;
  const parts = core.split(JOINER);
  const translated = parts.map(translateText);
  return translated.some((part, index) => part !== parts[index]) ? translated.join(JOINER) : undefined;
}

function isPatternKey(key: string): boolean {
  KEY_SLOT.lastIndex = 0;
  return KEY_SLOT.test(key);
}

function lookup(core: string): string | undefined {
  const exact = statics.get(core);
  if (exact !== undefined) return render(exact, []);
  if (!patternsSorted) {
    // 고정 글자가 많은 문구를 먼저 대조해 `{0} 저장됨`이 `{0}개 저장됨`을 가로채지 않게 한다.
    patterns.sort((a, b) => b.literalLength - a.literalLength || a.order.length - b.order.length);
    patternsSorted = true;
  }
  for (const pattern of patterns) {
    if (!core.includes(pattern.anchor)) continue;
    const match = pattern.expression.exec(core);
    if (!match) continue;
    const slots: string[] = [];
    pattern.order.forEach((slot, index) => {
      slots[slot] = match[index + 1] ?? '';
    });
    return render(pattern.entry, slots);
  }
  return undefined;
}

function render(entry: EnglishEntry, slots: readonly string[]): string {
  if (typeof entry === 'function') return entry(slots);
  return entry.replace(VALUE_SLOT, (_token, index: string, mode: string | undefined) => {
    const value = slots[Number(index)] ?? '';
    return mode === 't' ? translateText(value) : value;
  });
}

function compilePattern(key: string, entry: EnglishEntry): Pattern | null {
  const order: number[] = [];
  const literals: string[] = [];
  let source = '';
  let cursor = 0;
  KEY_SLOT.lastIndex = 0;
  for (let match = KEY_SLOT.exec(key); match; match = KEY_SLOT.exec(key)) {
    const literal = key.slice(cursor, match.index);
    literals.push(literal);
    source += escapeExpression(literal);
    source += match[2] === 'n' ? '([0-9][0-9,.]*)' : '([\\s\\S]+?)';
    order.push(Number(match[1]));
    cursor = match.index + match[0].length;
  }
  const tail = key.slice(cursor);
  literals.push(tail);
  source += escapeExpression(tail);
  // 고정 글자가 없는 key는 모든 문자열과 맞으므로 등록하지 않는다.
  const anchor = literals.reduce((longest, part) => (part.length > longest.length ? part : longest), '');
  if (!HANGUL.test(literals.join(''))) return null;
  return {
    expression: new RegExp(`^${source}$`),
    order,
    anchor,
    literalLength: literals.reduce((sum, part) => sum + part.length, 0),
    entry,
  };
}

function escapeExpression(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}
