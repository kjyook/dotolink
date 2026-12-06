import { readFileSync } from 'node:fs';
import { enumerateExpectedAvatars, type LaunchFixture } from './fixtures/enumerate';
import { describe, expect, it } from 'vitest';
import {
  MY_HOME_CATALOG,
  MY_HOME_CATALOG_VERSION,
  MY_HOME_STARTER_ITEM_IDS,
  MyHomeContractViolation,
  MyHomeUnsupportedCatalog,
  createDefaultMyHomeSelection,
  decodeMyHomeJson,
  getMyHomeCatalogItem,
  getMyHomeSelectedItemIds,
  parseMyHomeCustomizationRequest,
  readMyHomeCustomization,
  readMyHomeCustomizationRequest,
  readMyHomeCustomizationResponse,
  readMyHomeOwnedItemIds,
  readMyHomeSelection,
  requireMyHomeSelectionOwned,
} from './index';

const fixture = JSON.parse(
  readFileSync(new URL('./fixtures/launch-v4.json', import.meta.url), { encoding: 'utf8' }),
) as LaunchFixture;
const requestId = 'b1f4548c-0f1d-4e31-b273-a1a5c7662fd9';
const selection = () => createDefaultMyHomeSelection();
const request = () => ({
  requestId,
  catalogVersion: MY_HOME_CATALOG_VERSION,
  expectedRevision: 0,
  selection: selection(),
});
const bytes = (text: string) =>
  Uint8Array.from(
    [...encodeURIComponent(text).matchAll(/%([0-9A-F]{2})|([^%])/g)].map((match) =>
      match[1] === undefined ? match[2]!.charCodeAt(0) : Number.parseInt(match[1], 16),
    ),
  );

describe('my-home catalog and full selection contract', () => {
  it('pins the approved 29 IDs, categories and two starter items independently', () => {
    expect(MY_HOME_CATALOG.map((i) => i.id).sort()).toEqual(
      [
        ...fixture.bodies,
        ...fixture.outfits.filter(Boolean),
        ...fixture.furniture.map((i) => i.id),
        ...fixture.themes,
      ].sort(),
    );
    expect(new Set(MY_HOME_CATALOG.map((i) => i.id)).size).toBe(29);
    expect(
      ['BODY', 'OUTFIT', 'THEME'].map(
        (c) => MY_HOME_CATALOG.filter((i) => i.category === c).length,
      ),
    ).toEqual([12, 12, 5]);
    for (const item of fixture.furniture)
      expect(getMyHomeCatalogItem(item.id)?.slot).toBe(item.slot);
    expect([...getMyHomeSelectedItemIds(selection())].sort()).toEqual(
      [...MY_HOME_STARTER_ITEM_IDS].sort(),
    );
    expect(getMyHomeCatalogItem('__proto__')).toBeUndefined();
    expect(MY_HOME_CATALOG.every((i) => i.id.length <= 64 && /^[a-z.-]+$/.test(i.id))).toBe(true);
  });
  it('accepts all 156 color/pajama selections without changing any value', () => {
    const seen = new Set<string>();
    for (const avatar of enumerateExpectedAvatars(fixture)) {
      const input = { ...selection(), ...avatar };
      expect(readMyHomeSelection(input)).toEqual(input);
      seen.add(JSON.stringify(avatar));
    }
    expect(seen.size).toBe(fixture.expectedAvatarCount);
    expect(seen.size).toBe(156);
  });
  it('appends the six approved outfits after the existing six with their Korean names', () => {
    const outfits = MY_HOME_CATALOG.filter((i) => i.category === 'OUTFIT');
    expect(outfits.map((i) => i.id)).toEqual(fixture.outfits.filter(Boolean));
    expect(outfits.slice(6).map((i) => [i.id, i.name])).toEqual(Object.entries(fixture.outfitNames!));
    expect(outfits.slice(6).map((i) => i.name)).toEqual([
      '복숭아모찌후드',
      '아기공룡한벌잠옷',
      '꿀벌포근잠옷',
      '딸기찹쌀후드',
      '아기펭귄한벌잠옷',
      '라벤더양후드잠옷',
    ]);
    expect(MY_HOME_CATALOG_VERSION).toBe(fixture.catalogVersion);
  });
  it('rejects all 27 retired item IDs in selections and inventory', () => {
    expect(fixture.retiredItemIds).toHaveLength(27);
    for (const id of fixture.retiredItemIds) {
      expect(getMyHomeCatalogItem(id)).toBeUndefined();
      expect(() => readMyHomeSelection({ ...selection(), outfitId: id })).toThrow(
        MyHomeContractViolation,
      );
      expect(() => readMyHomeOwnedItemIds([id])).toThrow(MyHomeContractViolation);
    }
  });
  it.each(['accessories', 'head', 'face', 'neck', 'back', 'tail'])(
    'rejects removed field %s even when null/empty',
    (key) => {
      for (const value of [
        null,
        {},
        { head: null, face: null, neck: null, back: null, tail: null },
      ]) {
        expect(() => readMyHomeSelection({ ...selection(), [key]: value })).toThrow(
          MyHomeContractViolation,
        );
        expect(() =>
          readMyHomeCustomizationRequest({
            ...request(),
            selection: { ...selection(), [key]: value },
          }),
        ).toThrow(MyHomeContractViolation);
      }
    },
  );
  it.each([
    { ...selection(), ownerId: 'other' },
    { ...selection(), bodyId: null },
    { ...selection(), bodyId: 'body.future' },
    { ...selection(), bodyId: 'https://example.com/avatar.png' },
    { ...selection(), outfitId: 'body.acorn' },
    { ...selection(), outfitId: [] },
    { ...selection(), home: { ...selection().home, themeId: null } },
    {
      ...selection(),
      home: {
        ...selection().home,
        slots: { ...selection().home.slots, floor: 'furniture.bed' },
      },
    },
    {
      ...selection(),
      home: {
        ...selection().home,
        slots: { ...selection().home.slots, head: null },
      },
    },
    { bodyId: 'body.acorn' },
  ])('rejects partial, foreign, unknown and wrong-slot selections %#', (value) => {
    expect(() => readMyHomeSelection(value)).toThrow(MyHomeContractViolation);
  });
  it('separates unowned preview from save validation and bounds inventory', () => {
    const preview = readMyHomeSelection({
      ...selection(),
      outfitId: 'outfit.moonlight-pajamas',
    });
    expect(() => requireMyHomeSelectionOwned(preview, MY_HOME_STARTER_ITEM_IDS)).toThrow();
    expect(() =>
      requireMyHomeSelectionOwned(preview, [
        ...MY_HOME_STARTER_ITEM_IDS,
        'outfit.moonlight-pajamas',
      ]),
    ).not.toThrow();
    expect(() => readMyHomeOwnedItemIds(['body.acorn', 'body.acorn'])).toThrow();
    expect(() => readMyHomeOwnedItemIds(Array(22).fill('body.acorn'))).toThrow();
    expect(() => readMyHomeOwnedItemIds(['body.unknown'])).toThrow();
    expect(readMyHomeOwnedItemIds(MY_HOME_CATALOG.map((i) => i.id))).toHaveLength(29);
  });
  it('does not share nested defaults or decoded references', () => {
    const first = selection();
    const second = selection();
    expect(first.home.slots).not.toBe(second.home.slots);
    expect(readMyHomeSelection(first).home.slots).not.toBe(first.home.slots);
    expect(Object.isFrozen(MY_HOME_CATALOG)).toBe(true);
    expect(Object.isFrozen(MY_HOME_CATALOG[0])).toBe(true);
  });
  it('validates CAS/request correlation and never silently replaces an unsupported catalog', () => {
    expect(readMyHomeCustomizationRequest(request())).toEqual(request());
    expect(() =>
      readMyHomeCustomizationRequest({
        ...request(),
        catalogVersion: 'my-home-v1',
      }),
    ).toThrow(MyHomeUnsupportedCatalog);
    expect(() =>
      readMyHomeCustomizationRequest({ ...request(), requestId: 'not-a-uuid' }),
    ).toThrow();
    expect(() =>
      readMyHomeCustomizationRequest({
        ...request(),
        requestId: requestId.replace('4e31', '1e31'),
      }),
    ).toThrow();
    for (const revision of [-1, -0, 1.1, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1, '1']) {
      expect(() => readMyHomeCustomization({ revision, selection: selection() })).toThrow();
    }
    expect(
      readMyHomeCustomization({
        revision: Number.MAX_SAFE_INTEGER,
        selection: selection(),
      }).revision,
    ).toBe(Number.MAX_SAFE_INTEGER);
    const response = {
      requestId,
      outcome: 'SAVED',
      customization: { revision: 1, selection: selection() },
    };
    expect(readMyHomeCustomizationResponse(response, requestId)).toEqual(response);
    expect(() =>
      readMyHomeCustomizationResponse(response, 'f1f4548c-0f1d-4e31-b273-a1a5c7662fd9'),
    ).toThrow();
    expect(() =>
      readMyHomeCustomizationResponse({ ...response, outcome: 'PENDING' }, requestId),
    ).toThrow();
  });
});

describe('bounded UTF-8 JSON', () => {
  it('decodes a whole request and normal Unicode without browser globals', () => {
    expect(parseMyHomeCustomizationRequest(bytes(JSON.stringify(request())))).toEqual(request());
    expect(decodeMyHomeJson(bytes('{"가":"🌰", "array":[{"가":1},{"가":2}]}'))).toEqual({
      가: '🌰',
      array: [{ 가: 1 }, { 가: 2 }],
    });
  });
  it.each([
    '{"requestId":1,"requestId":2}',
    '{"a":{"x":1,"\\u0078":2}}',
    '{"a":1,"a":2}',
    '{}{}',
    '{',
    '\ufeff{}',
    '',
  ])('rejects duplicate members and invalid documents %#', (text) => {
    expect(() => decodeMyHomeJson(bytes(text))).toThrow(MyHomeContractViolation);
  });
  it('checks byte limits, not character count, and rejects malformed UTF-8', () => {
    expect(() => decodeMyHomeJson(bytes('"' + '가'.repeat(3000) + '"'))).toThrow();
    expect(decodeMyHomeJson(bytes(' '.repeat(8190) + '{}'))).toEqual({});
    expect(() => decodeMyHomeJson(bytes(' '.repeat(8191) + '{}'))).toThrow();
    for (const invalid of [
      [0xc0, 0x80],
      [0xed, 0xa0, 0x80],
      [0xf4, 0x90, 0x80, 0x80],
      [0xe2, 0x82],
      [0x80],
    ]) {
      expect(() => decodeMyHomeJson(Uint8Array.from(invalid))).toThrow();
    }
  });
});
