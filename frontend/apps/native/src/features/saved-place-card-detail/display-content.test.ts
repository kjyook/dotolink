import { afterEach, describe, expect, it } from 'vitest';

import { installEnglishMode, restoreKoreanMode } from '../../app/english-mode.test-support';
import { englishCopy } from './copy.en';
import {
  displayAddress,
  displayCategoryLine,
  displayCellValue,
  displayDay,
  displayHoursLine,
  displayInformationLine,
  displaySourceLabel,
} from './display-content';

/** Shared 상세 표시 모델이 만드는 값. 서버도 같은 글자를 문장으로 줄 수 있다. */
const GENERATED = [
  ['주차 불가', 'No parking'],
  ['주차 가능', 'Parking available'],
  ['휴무', 'Closed'],
  ['24시간', 'Open 24 hours'],
  ['5,000원', '₩5,000'],
  ['12,000 ~ 15,000원', '₩12,000 – ₩15,000'],
  ['8,000원 이상', '₩8,000 or more'],
  ['정보 없음', 'No information'],
  ['확인하지 못함', "Couldn't check"],
  ['09:00 – 18:00 · 휴게 15:00 – 16:00', '09:00 – 18:00 · Break 15:00 – 16:00'],
  ['오늘(목) 휴무', 'Today (Thu) Closed'],
  ['오늘(월) 09:00 – 18:00', 'Today (Mon) 09:00 – 18:00'],
] as const;
/** 만든 값과 닮았지만 서버만 주는 문장. 출처와 관계없이 그대로다. */
const SENTENCES = ['월 휴무', '인근 유료주차 가능', '아메리카노 5,000원', '오늘(목) 재료 소진 시 마감', '5000원'];

afterEach(() => restoreKoreanMode());

describe('saved place detail value display', () => {
  it('leaves every value as written in Korean', () => {
    for (const [value] of GENERATED) {
      expect(displayCellValue(value, false)).toBe(value);
      expect(displayCellValue(value, true)).toBe(value);
      expect(displayInformationLine(value, false)).toBe(value);
    }
    expect(displayAddress('주소 정보 없음')).toBe('주소 정보 없음');
    expect(displayHoursLine('월 09:00 – 18:00')).toBe('월 09:00 – 18:00');
    expect(displayInformationLine('미해결 후보: 주차 불가')).toBe('미해결 후보: 주차 불가');
  });

  it('translates a value Shared made and keeps the same text from the server as written', () => {
    installEnglishMode([englishCopy]);

    for (const [value, english] of GENERATED) {
      expect(displayCellValue(value, false)).toBe(english);
      expect(displayCellValue(value, true)).toBe(value);
    }
    for (const sentence of SENTENCES) {
      expect(displayCellValue(sentence, false)).toBe(sentence);
      expect(displayCellValue(sentence, true)).toBe(sentence);
    }
  });

  it('treats an information sheet line as a server sentence unless told the value was made', () => {
    installEnglishMode([englishCopy]);

    for (const [value, english] of GENERATED) {
      expect(displayInformationLine(value)).toBe(value);
      expect(displayInformationLine(value, false)).toBe(english);
    }
    expect(displayInformationLine('미해결 후보: 주차 불가')).toBe('Unresolved candidate: 주차 불가');
    expect(displayInformationLine('일부만 확인됐어요 · 출처마다 정보가 달라요')).toBe('Only partly confirmed · Sources disagree');
    expect(displayInformationLine('출처 간 차이가 있어요. 방문 전에 확인해 주세요.')).toBe('Sources differ. Check before you visit.');
    expect(displayInformationLine('일부만 확인됐어요 · 휴무')).toBe('일부만 확인됐어요 · 휴무');
  });

  it('translates only the no-address notice in an address', () => {
    installEnglishMode([englishCopy]);

    expect(displayAddress('주소 정보 없음')).toBe('No address');
    for (const address of ['휴무', '24시간', '주차 불가', '정보 없음', '서울 성동구 서울숲길 1']) {
      expect(displayAddress(address)).toBe(address);
    }
  });

  it('translates weekday hours Shared made and keeps a schedule name from the server', () => {
    installEnglishMode([englishCopy]);

    expect(displayDay('월')).toBe('Mon');
    expect(displayDay('설 연휴')).toBe('설 연휴');
    expect(displayHoursLine('월 09:00 – 18:00')).toBe('Mon 09:00 – 18:00');
    expect(displayHoursLine('일 휴무')).toBe('Sun Closed');
    expect(displayHoursLine('설 연휴 휴무')).toBe('설 연휴 Closed');
    expect(displayHoursLine('토 22:00 – 02:00 (+1일)')).toBe('Sat 22:00 – 02:00 (+1 day)');
    expect(displayHoursLine('예외 일정 있음')).toBe('Special hours planned');
  });

  it('translates fixed categories, metro regions and app-made source names only', () => {
    installEnglishMode([englishCopy]);

    expect(displayCategoryLine('카페 · 서울')).toBe('Cafe · Seoul');
    expect(displayCategoryLine('검색 · 성수')).toBe('검색 · 성수');
    // provider가 준 카테고리 원문은 다른 화면의 필터 문구와 같아도 그대로 둔다.
    expect(displayCategoryLine('호텔 · 서울')).toBe('호텔 · Seoul');
    expect(displayCategoryLine('여가 · 한식')).toBe('여가 · 한식');
    expect(displaySourceLabel('네이버 블로그')).toBe('Naver Blog');
    expect(displaySourceLabel('웹 출처 2')).toBe('Web source 2');
    expect(displaySourceLabel('저장됨')).toBe('저장됨');
  });
});
