import { afterEach, describe, expect, it } from 'vitest';

import {
  displayLanguage,
  displayLocale,
  hasEnglish,
  installDisplayLanguage,
  plural,
  registerEnglishCopy,
  translateText,
  type EnglishCopy,
} from './runtime';

const copy: EnglishCopy = {
  owner: 'test',
  status: 'complete',
  entries: {
    저장: 'Save',
    카페: 'Cafe',
    '저장했어요.': 'Saved.',
    '총 {0:n}회 방문': ([count = '']) => `Visited ${count} ${plural(count, 'time', 'times')}`,
    '{0} 저장됨': '{0} saved',
    '{0:n}개 저장됨': '{0} items saved',
    '{0} 닫기': 'Close {0:t}',
    '{1}에서 {0} 찾기': 'Find {0} in {1}',
  },
};

afterEach(() => installDisplayLanguage('ko'));

describe('display language runtime', () => {
  it('returns every input unchanged before installation and in Korean', () => {
    expect(displayLanguage()).toBe('ko');
    expect(displayLocale()).toBe('ko-KR');
    expect(translateText('저장')).toBe('저장');
    installDisplayLanguage('ko', [copy]);
    for (const value of ['저장', '총 3회 방문', '  저장  ', '', 'Save'])
      expect(translateText(value)).toBe(value);
  });

  it('reports the English display locale', () => {
    installDisplayLanguage('en', [copy]);
    expect(displayLanguage()).toBe('en');
    expect(displayLocale()).toBe('en-US');
  });

  it('translates registered phrases and keeps unregistered ones', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('저장')).toBe('Save');
    expect(translateText('저장했어요.')).toBe('Saved.');
    expect(translateText('등록되지 않은 문구')).toBe('등록되지 않은 문구');
    expect(translateText('Seongsu Coffee')).toBe('Seongsu Coffee');
  });

  it('fills variable phrases in English order with singular and plural forms', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('총 1회 방문')).toBe('Visited 1 time');
    expect(translateText('총 1,204회 방문')).toBe('Visited 1,204 times');
    expect(translateText('서울에서 카페 찾기')).toBe('Find 카페 in 서울');
  });

  it('prefers the phrase with more fixed text when several match', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('3개 저장됨')).toBe('3 items saved');
    expect(translateText('Blue Bottle 저장됨')).toBe('Blue Bottle saved');
  });

  it('keeps a content slot verbatim even when it equals a UI phrase', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('카페 저장됨')).toBe('카페 saved');
  });

  it('translates a slot only when the entry marks it as a UI phrase', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('카페 닫기')).toBe('Close Cafe');
    expect(translateText('성수 다락 닫기')).toBe('Close 성수 다락');
  });

  it('preserves surrounding whitespace and is idempotent', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('  저장\n')).toBe('  Save\n');
    for (const value of ['저장', '총 2회 방문', '카페 저장됨', '등록되지 않은 문구']) {
      const once = translateText(value);
      expect(translateText(once)).toBe(once);
    }
  });

  it('does not match a translated result against another pattern when it is translated again', () => {
    installDisplayLanguage('en', [copy]);
    // 콘텐츠 자리의 한글이 남은 결과가 `{0} 닫기`에 다시 맞아 `Close Find 카페 in 성수`가 되면 안 된다.
    const once = translateText('성수 닫기에서 카페 찾기');
    expect(once).toBe('Find 카페 in 성수 닫기');
    expect(translateText(once)).toBe(once);
    expect(translateText(`  ${once}\n`)).toBe(`  ${once}\n`);
    // 번역된 적 없는 같은 모양의 원문은 평소대로 조회한다.
    expect(translateText('카페 닫기')).toBe('Close Cafe');
  });

  it('keeps a cached phrase and its translated result consistent when the stores fill up', () => {
    installDisplayLanguage('en', [copy]);
    const input = '성수 닫기에서 카페 찾기';
    const once = translateText(input);
    // 결과 저장소만 먼저 한도에 닿게 만든다. 원문 cache에는 `input`이 남아 있는 상태다.
    for (let index = 0; index < 1000; index += 1) translateText(`가게${index} 저장됨`);
    for (let index = 0; index < 1000; index += 1) translateText(`미등록 문구 ${index}`);
    translateText(input);
    for (let index = 0; index < 1000; index += 1) translateText(`식당${index} 저장됨`);
    expect(translateText(input)).toBe(once);
    expect(translateText(once)).toBe(once);
  });

  it('translates middle-dot joined parts separately when the whole phrase is not registered', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('카페 · 총 2회 방문')).toBe('Cafe · Visited 2 times');
    expect(translateText('850m · 총 1회 방문')).toBe('850m · Visited 1 time');
    expect(translateText('성수 다락 · 저장')).toBe('성수 다락 · Save');
    expect(translateText('성수 다락 · 연무장길')).toBe('성수 다락 · 연무장길');
  });

  it('reports whether a whole phrase has English', () => {
    expect(hasEnglish('저장')).toBe(false);
    installDisplayLanguage('en', [copy]);
    expect(hasEnglish('저장')).toBe(true);
    expect(hasEnglish('850m · 총 1회 방문')).toBe(true);
    expect(hasEnglish('성수 다락 · 저장')).toBe(false);
    expect(hasEnglish('등록되지 않은 문구')).toBe(false);
  });

  it('does not count a pattern match that leaves Korean in the result', () => {
    installDisplayLanguage('en', [copy]);
    // `{0} 닫기`에 맞지만 자리 값 `설정`의 영어가 없어 `Close 설정`이 된다.
    expect(translateText('설정 닫기')).toBe('Close 설정');
    expect(hasEnglish('설정 닫기')).toBe(false);
    expect(hasEnglish('필터 저장됨')).toBe(false);
    // 자리 값이 사전에 있거나 문구 전체가 등록되면 영어가 있다.
    expect(hasEnglish('카페 닫기')).toBe(true);
    registerEnglishCopy({ owner: 'later', status: 'complete', entries: { '설정 닫기': 'Close settings' } });
    expect(hasEnglish('설정 닫기')).toBe(true);
    // 누락 검사는 변수 자리를 숫자 sample로 채워 조회한다.
    expect(hasEnglish('7 닫기')).toBe(true);
  });

  it('does not let a numeric slot match text', () => {
    installDisplayLanguage('en', [copy]);
    expect(translateText('총 여러회 방문')).toBe('총 여러회 방문');
  });

  it('ignores a key without fixed Korean text', () => {
    installDisplayLanguage('en', [{ owner: 'bad', status: 'pending', entries: { '{0}': 'x' } }]);
    expect(translateText('장소 이름')).toBe('장소 이름');
  });

  it('keeps the first registered English for a duplicated key and accepts later registration', () => {
    installDisplayLanguage('en', [copy]);
    registerEnglishCopy({ owner: 'later', status: 'pending', entries: { 저장: 'Store', 취소: 'Cancel' } });
    expect(translateText('저장')).toBe('Save');
    expect(translateText('취소')).toBe('Cancel');
  });

  it('does not load dictionaries passed with Korean', () => {
    installDisplayLanguage('en', [copy]);
    installDisplayLanguage('ko', [copy]);
    expect(translateText('저장')).toBe('저장');
  });
});
