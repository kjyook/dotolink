import { translateText } from '../../components/ui/localization';

/**
 * 상세 화면의 값 자리에는 서버가 준 콘텐츠(주소, 메뉴, 영업·편의 정보 문장)와 Shared 상세 표시
 * 모델이나 이 feature가 만든 문구가 같은 필드로 들어온다. 콘텐츠는 그대로 두고 만든 문구만 표시
 * 언어로 바꾼다. 값만 보고는 둘을 가를 수 없어서(서버도 `주차 불가`, `5,000원`을 문장으로 준다)
 * 부르는 쪽이 값의 출처를 넘긴다. 결과를 공통 `Text`에 넣을 때는 `translate={false}`를 준다.
 */

/** 주소가 없을 때 Shared가 주소 자리에 넣는 안내. */
const NO_ADDRESS = '주소 정보 없음';
/** 값이 없거나 아직 모를 때 넣는 안내와, Shared가 정해진 값으로 만드는 주차 여부·종일 상태. */
const GENERATED_VALUES: ReadonlySet<string> = new Set([
  '영업시간 정보 없음',
  '가격 정보 없음',
  '주차 정보 없음',
  '메뉴 정보 없음',
  '확인하지 못함',
  '확인 중…',
  '확인 지연',
  '확인중',
  '영업시간 확인 중',
  '확인된 정보 없음',
  '해당 없음',
  '정보 없음',
  '주차 가능',
  '주차 불가',
  '휴무',
  '24시간',
]);

// 정규식은 리터럴로 적는다. 문자열로 적으면 누락 검사가 표시 문구로 센다.
const INTERVAL = /\d{1,2}:\d{2} – \d{1,2}:\d{2}(?: \(\+1일\))?/.source;
const BREAK = / · 휴게 /;
const INTERVALS = `${INTERVAL}(?:, ${INTERVAL})*`;
const HOURS = `${INTERVALS}(?:${BREAK.source}${INTERVALS})?`;
const HOURS_ONLY = new RegExp(`^${HOURS}$`);
const TODAY = /^오늘\(([월화수목금토일])\) (.+)$/;
const LABELLED_HOURS = new RegExp(`^(.+?) (${HOURS})$`);
/** Shared가 숫자로 만든 가격·경과 시간·저장일 형식. 가격은 세 자리마다 쉼표를 넣는다. */
const NUMERIC_FORMATS: readonly RegExp[] = [
  /^[0-9]{1,3}(?:,[0-9]{3})*원$/,
  /^[0-9]{1,3}(?:,[0-9]{3})* ~ [0-9]{1,3}(?:,[0-9]{3})*원$/,
  /^[0-9]{1,3}(?:,[0-9]{3})*원 (?:이상|이하)$/,
  /^[0-9]+초(?: 경과)?$/,
  /^저장일 \d{2}\.\d{2}\.\d{2}$/,
];
const DAYS: ReadonlySet<string> = new Set(['월', '화', '수', '목', '금', '토', '일']);
const CLOSED_STATES = ['휴무', '24시간', '영업시간 정보 없음'] as const;
const HOURS_NOTICES: ReadonlySet<string> = new Set([
  '웹 출처의 영업시간 · 게시일 확인 안 됨',
  '카카오맵에서 수집한 영업시간',
  '저장된 조사 결과이며 현재 영업시간과 다를 수 있어요.',
  '예외 일정 있음',
]);
const DATED_HOURS_NOTICE = /^웹 출처의 영업시간 · 게시일 \d{4}-\d{2}-\d{2} \(조사 자료 중 최신\)$/;
/** 정보 한 칸 아래에 Shared와 이 feature가 붙이는 안내. */
const FIELD_NOTICES: ReadonlySet<string> = new Set([
  '일부만 확인됐어요',
  '출처마다 정보가 달라요',
  '오래된 정보일 수 있어요',
  '출처 간 차이가 있어요. 방문 전에 확인해 주세요.',
  '일부 자료를 확인하지 못했어요.',
]);
const UNRESOLVED = '미해결 후보: ';
/**
 * 카테고리 원문이 없을 때 Shared가 넣는 다섯 가지 표시 값과 광역 지역 이름. provider가 준 그 밖의
 * 카테고리 원문(`호텔`, `한식` 등)과 구·동 이름은 콘텐츠다.
 */
const FIXED_LABELS: ReadonlySet<string> = new Set([
  ...['카페', '맛집', '전시', '팝업', '기타'],
  ...['서울', '부산', '대구', '인천', '광주', '대전', '울산', '세종', '경기'],
  ...['강원', '충북', '충남', '전북', '전남', '경북', '경남', '제주'],
]);

/** `09:00 – 18:00 · 휴게 15:00 – 16:00 (+1일)`처럼 시각만으로 된 영업시간. */
function displayHours(value: string): string {
  return value
    .replaceAll('(+1일)', translateText('(+1일)'))
    .replace(BREAK, ` · ${translateText('휴게')} `);
}

/** Shared나 이 feature가 만든 값. 안내 문구와 가격·영업시간 형식을 표시 언어로 바꾼다. */
function displayGenerated(value: string): string {
  if (GENERATED_VALUES.has(value) || NUMERIC_FORMATS.some((format) => format.test(value))) {
    return translateText(value);
  }
  if (HOURS_ONLY.test(value)) return displayHours(value);
  const today = TODAY.exec(value);
  if (today && (CLOSED_STATES.includes(today[2] as never) || HOURS_ONLY.test(today[2]!))) {
    return `${translateText(`오늘(${today[1]!})`)} ${displayGenerated(today[2]!)}`;
  }
  return value;
}

/**
 * 정보 한 칸의 값. `serverText`는 값이 서버가 준 문장일 때 참이다. 그런 값은 만든 문구와 글자가
 * 같아도 그대로 두고, Shared나 이 feature가 만든 값만 표시 언어로 바꾼다.
 */
export function displayCellValue(value: string, serverText: boolean): string {
  return serverText ? value : displayGenerated(value);
}

/** 주소. 주소가 없을 때의 안내만 표시 언어로 바꾼다. */
export function displayAddress(value: string): string {
  return value === NO_ADDRESS ? translateText(value) : value;
}

/** 요일 이름이면 표시 언어로 바꾼다. 서버가 준 예외 일정 이름은 그대로 둔다. */
export function displayDay(label: string): string {
  return DAYS.has(label) ? translateText(label) : label;
}

/** Shared가 만든 영업시간 한 줄(`월 09:00 – 18:00`, `설 연휴 휴무`)과 그 아래의 출처 안내. */
export function displayHoursLine(line: string): string {
  if (HOURS_NOTICES.has(line) || DATED_HOURS_NOTICE.test(line)) return translateText(line);
  for (const state of CLOSED_STATES) {
    if (line.endsWith(` ${state}`)) {
      return `${displayDay(line.slice(0, -state.length - 1))} ${translateText(state)}`;
    }
  }
  const hours = LABELLED_HOURS.exec(line);
  return hours ? `${displayDay(hours[1]!)} ${displayHours(hours[2]!)}` : displayGenerated(line);
}

/**
 * 정보 시트의 한 줄. 앱이 붙인 안내와 `미해결 후보:` 머리말만 바꾸고 그 밖의 줄은 서버가 준
 * 문장으로 보고 그대로 둔다. `serverText`가 거짓이면 그 밖의 줄도 만든 값으로 보고 바꾼다.
 */
export function displayInformationLine(line: string, serverText = true): string {
  if (line.startsWith(UNRESOLVED)) {
    return `${translateText(UNRESOLVED)}${line.slice(UNRESOLVED.length)}`;
  }
  if (line.split(' · ').every((part) => FIELD_NOTICES.has(part))) return translateText(line);
  return displayCellValue(line, serverText);
}

const SOURCE_LABELS: ReadonlySet<string> = new Set(['네이버 장소 정보', '네이버 블로그', '티스토리', '웹 자료']);
const NUMBERED_SOURCE = /^(?:웹 출처|카카오맵 출처) \d+$/;

/** 정보 출처 이름. 앱이 붙인 이름만 바꾸고 웹 문서의 제목은 그대로 둔다. */
export function displaySourceLabel(label: string): string {
  return SOURCE_LABELS.has(label) || NUMBERED_SOURCE.test(label) ? translateText(label) : label;
}

/** `카테고리 · 지역` 한 줄. 종류가 정해진 값만 바꾸고 provider 원문과 구·동 이름은 그대로 둔다. */
export function displayCategoryLine(label: string): string {
  return label
    .split(' · ')
    .map((part) => (FIXED_LABELS.has(part) ? translateText(part) : part))
    .join(' · ');
}
