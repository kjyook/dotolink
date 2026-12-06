import { expect, it } from 'vitest';
import { validKakaoMapKey } from './kakao-map-sdk';
it('requires an exact public key without accepting origins, URLs or whitespace', () => {
  expect(validKakaoMapKey('a'.repeat(32))).toBe(true);
  for (const value of [
    undefined,
    '',
    'a'.repeat(31),
    'a'.repeat(33),
    'a'.repeat(32) + '\n',
    'https://maps.test',
  ])
    expect(validKakaoMapKey(value)).toBe(false);
});
