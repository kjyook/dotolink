import { describe, expect, it } from 'vitest';
import type { SavedPlaceCardDetailV2Response, SavedPlaceCardDetailV3Response } from '@pinpop/shared/saved-place-card-query';
import {
  createSavedPlaceCardDetailR26Fixtures,
  projectSavedPlaceCardDetailPresentation,
} from '@pinpop/shared/saved-place-card-detail-client';

import {
  collectWebDetailCitations,
  projectSignatureWebInformation,
  projectWebDetailPresentation,
} from './web-detail-presentation';

const FIXTURE = createSavedPlaceCardDetailR26Fixtures().maximumKakao.response;

function presentation(response: SavedPlaceCardDetailV2Response) {
  return projectSavedPlaceCardDetailPresentation(response, {
    currentEpochMs: Date.parse('2026-01-01T00:00:00.000Z'),
    reduceMotion: false,
    thumbnailLoadFailed: false,
  });
}

describe('Web detail SIGNATURE projection', () => {
  it('keeps the address copy value for a personal v3 detail', () => {
    const personal: SavedPlaceCardDetailV3Response = {
      schemaVersion: 'pinpop-saved-place-card-detail.v3',
      origin: 'USER_CONFIRMED',
      sourceInformation: null,
      detail: {
        card: FIXTURE.card,
        source: { url: 'https://www.instagram.com/p/Daegu123/', platform: 'INSTAGRAM' },
        place: { kind: 'USER_CONFIRMED', name: '느린꿈', address: '대구 남구 동덕로 84-7', longitude: '128.000000000000000', latitude: '35.000000000000000', confirmedAt: FIXTURE.card.savedAt },
        privateNote: null,
      },
    };
    expect(projectWebDetailPresentation(personal)).toMatchObject({
      addressCopyValue: '대구 남구 동덕로 84-7',
      categoryLabel: null,
      citations: [],
    });
  });
  it('keeps only typed SIGNATURE units while preserving the complete ordered citation set', () => {
    const original = presentation(FIXTURE);
    const details = projectWebDetailPresentation(FIXTURE);
    const before = JSON.stringify(FIXTURE);
    const projected = projectSignatureWebInformation(original, details);
    const paired = original.webInformation.units.map((unit, index) => ({
      unit,
      topic: details.summaryTopics[index],
    }));

    expect(projected.units).toEqual(
      paired.filter(({ topic }) => topic === 'SIGNATURE').map(({ unit }) => unit),
    );
    expect(projected.units.every((unit) => original.webInformation.units.includes(unit))).toBe(
      true,
    );
    expect(projected.units.map((unit) => unit.text)).not.toContain(
      paired.find(({ topic }) => topic === 'MENU')?.unit.text,
    );

    const expectedUrls = [
      ...new Set(original.webInformation.units.flatMap((unit) => unit.citations.map((c) => c.url))),
    ];
    expect(collectWebDetailCitations(original, details).map((citation) => citation.url)).toEqual(
      expectedUrls,
    );
    expect(JSON.stringify(FIXTURE)).toBe(before);
  });

  it('does not reinsert MENU, PARKING, or PRICE content when no SIGNATURE unit remains', () => {
    const details = projectWebDetailPresentation(FIXTURE);
    const original = presentation(FIXTURE);
    const projected = projectSignatureWebInformation(original, {
      ...details,
      summaryTopics: details.summaryTopics.map((topic) => (topic === 'SIGNATURE' ? 'MENU' : topic)),
    });

    expect(projected.kind).toBe('EMPTY');
    expect(projected.units).toEqual([]);
    expect(projected.body).toBeNull();
    expect(collectWebDetailCitations(original, details)).not.toEqual([]);
  });

  it('keeps an original SIGNATURE atomic fallback and suppresses a non-signature fallback', () => {
    const enrichment = FIXTURE.placeEnrichment!;
    const withoutSummary = (facts: typeof enrichment.facts): SavedPlaceCardDetailV2Response => ({
      ...FIXTURE,
      placeEnrichment: { ...enrichment, summaryItems: [], facts },
    });
    const signatureResponse = withoutSummary(
      enrichment.facts.filter((fact) => fact.type === 'SIGNATURE_FEATURE'),
    );
    const menuResponse = withoutSummary(
      enrichment.facts.filter((fact) => fact.type === 'REPRESENTATIVE_MENU'),
    );

    const signatureBody = presentation(signatureResponse);
    expect(signatureBody.webInformation.kind).toBe('ATOMIC_FALLBACK');
    expect(
      projectSignatureWebInformation(
        signatureBody,
        projectWebDetailPresentation(signatureResponse),
      ),
    ).toBe(signatureBody.webInformation);

    const menuBody = presentation(menuResponse);
    const projectedMenu = projectSignatureWebInformation(
      menuBody,
      projectWebDetailPresentation(menuResponse),
    );
    expect(menuBody.webInformation.kind).toBe('ATOMIC_FALLBACK');
    expect(projectedMenu.kind).toBe('EMPTY');
    expect(projectedMenu.units).toEqual([]);
    expect(projectedMenu.body).toBeNull();
  });
});
