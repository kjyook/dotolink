import { describe, expect, it } from 'vitest';

import {
  MAX_SHARED_TEXT_BYTES,
  MAX_SHARED_URL_BYTES,
  normalizeSharedPayloads,
  type ExpoRawSharedPayload,
} from './share-intake';

const ACCEPTED_URL = 'https://www.instagram.com/p/pinpop_share_fixture_01/';

function normalize(payloads: readonly ExpoRawSharedPayload[]) {
  return normalizeSharedPayloads(payloads);
}

describe('share intent pure intake', () => {
  it.each(['https://youtu.be/DemoPlace3X?si=one', 'https://m.youtube.com/shorts/DemoPlace3X',
    'https://www.youtube.com/watch?v=DemoPlace3X'])('accepts one Android video share without rewriting the submitted URL (%s)', url => {
    expect(normalize([{shareType: 'text', value: '공유 링크\n' + url}])).toEqual({kind: 'ACCEPTED_URL', url});
    expect(normalize([{shareType: 'text', value: url + ' ' + ACCEPTED_URL}])).toEqual({kind: 'REJECTED', reason: 'MULTIPLE_URLS'});
  });

  it.each(['https://www.youtube.com/watch?v=DemoPlace3X&v=aaaaaaaaaaa', 'https://youtu.be/DemoPlace3X/foo',
    'https://www.youtube.com/playlist?list=foo'])('rejects an invalid YouTube video share (%s)', url => {
    expect(normalize([{shareType: 'url', value: url}])).toEqual({kind: 'REJECTED', reason: 'INVALID_URL'});
  });

  it.each([
    'https://www.tiktok.com/@pinpop/video/1234',
    'https://www.tiktok.com/@pinpop/photo/1234',
    'https://vt.tiktok.com/AbC9/',
  ])('prefills a single Android TikTok link from a share message (%s)', url => {
    expect(normalize([{shareType: 'text', value: 'TikTok 게시물 보기\n' + url}]))
      .toEqual({kind: 'ACCEPTED_URL', url});
    expect(normalize([{shareType: 'text', value: url + ' ' + ACCEPTED_URL}]))
      .toEqual({kind: 'REJECTED', reason: 'MULTIPLE_URLS'});
  });

  it('classifies zero and multiple raw payloads before field inspection', () => {
    expect(normalize([])).toEqual({ kind: 'REJECTED', reason: 'EMPTY_PAYLOAD' });
    expect(
      normalize([
        { shareType: 'url', value: ACCEPTED_URL },
        { shareType: 'url', value: 'not-a-url' },
      ]),
    ).toEqual({ kind: 'REJECTED', reason: 'MULTIPLE_URLS' });
  });

  it('uses the documented text default and rejects missing or empty values', () => {
    expect(normalize([{ value: `공유 ${ACCEPTED_URL}` }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: ACCEPTED_URL,
    });
    expect(normalize([{}])).toEqual({ kind: 'REJECTED', reason: 'UNSUPPORTED_PAYLOAD' });
    expect(normalize([{ shareType: 'url', value: ' \t\n ' }])).toEqual({
      kind: 'REJECTED',
      reason: 'UNSUPPORTED_PAYLOAD',
    });
  });

  it.each(['file', 'image', 'video', 'audio', 'unknown', null, 7])(
    'rejects unsupported share type %s without interpreting its value',
    (shareType) => {
      expect(normalize([{ shareType, value: ACCEPTED_URL }])).toEqual({
        kind: 'REJECTED',
        reason: 'UNSUPPORTED_PAYLOAD',
      });
    },
  );

  it('trims URL payload outer whitespace but preserves the exact accepted candidate', () => {
    expect(normalize([{ shareType: 'url', value: ` \n${ACCEPTED_URL}\t` }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: ACCEPTED_URL,
    });

    const punctuated = 'https://example.com/path).';
    expect(normalize([{ shareType: 'url', value: punctuated }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: punctuated,
    });
  });

  it('tokenizes text only on ECMAScript whitespace and never repairs punctuation', () => {
    expect(normalize([{ shareType: 'text', value: `설명\t${ACCEPTED_URL}\n끝` }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: ACCEPTED_URL,
    });
    expect(normalize([{ shareType: 'text', value: `설명 (${ACCEPTED_URL})` }])).toEqual({
      kind: 'REJECTED',
      reason: 'NO_URL_FOUND',
    });
  });

  it('counts scheme-shaped tokens before validating an individual candidate', () => {
    expect(
      normalize([
        {
          shareType: 'text',
          value: `http://not-allowed.test ${ACCEPTED_URL}`,
        },
      ]),
    ).toEqual({ kind: 'REJECTED', reason: 'MULTIPLE_URLS' });
    expect(normalize([{ shareType: 'text', value: 'plain text only' }])).toEqual({
      kind: 'REJECTED',
      reason: 'NO_URL_FOUND',
    });
  });

  it('enforces the raw text UTF-8 byte boundary before tokenization', () => {
    expect(normalize([{ shareType: 'text', value: 'a'.repeat(MAX_SHARED_TEXT_BYTES) }])).toEqual({
      kind: 'REJECTED',
      reason: 'NO_URL_FOUND',
    });
    expect(
      normalize([{ shareType: 'text', value: 'a'.repeat(MAX_SHARED_TEXT_BYTES + 1) }]),
    ).toEqual({ kind: 'REJECTED', reason: 'PAYLOAD_TOO_LARGE' });
    expect(
      normalize([
        { shareType: 'text', value: '가'.repeat(Math.floor(MAX_SHARED_TEXT_BYTES / 3) + 1) },
      ]),
    ).toEqual({ kind: 'REJECTED', reason: 'PAYLOAD_TOO_LARGE' });
  });

  it('enforces URL byte, scheme, credential, absolute and parseability rules', () => {
    const prefix = 'https://example.com/';
    const exactMax = `${prefix}${'a'.repeat(MAX_SHARED_URL_BYTES - prefix.length)}`;
    const overMax = `${exactMax}a`;

    expect(normalize([{ shareType: 'url', value: exactMax }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: exactMax,
    });
    expect(normalize([{ shareType: 'url', value: overMax }])).toEqual({
      kind: 'REJECTED',
      reason: 'INVALID_URL',
    });

    for (const value of [
      'x',
      'http://example.com/path',
      'https://user@example.com/path',
      'https://user:password@example.com/path',
      '/relative/path',
      'https://',
      'not a URL',
    ]) {
      expect(normalize([{ shareType: 'url', value }])).toEqual({
        kind: 'REJECTED',
        reason: 'INVALID_URL',
      });
    }
  });

  it('accepts a parseable Unicode HTTPS URL without serializing it', () => {
    const unicodeUrl = 'https://例え.テスト/장소';
    expect(normalize([{ shareType: 'url', value: unicodeUrl }])).toEqual({
      kind: 'ACCEPTED_URL',
      url: unicodeUrl,
    });
  });
});
