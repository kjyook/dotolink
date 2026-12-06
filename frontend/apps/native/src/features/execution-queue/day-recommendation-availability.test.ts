import { describe, expect, it } from 'vitest';
import { nativeDayRecommendationAvailable } from './day-recommendation-availability';

describe('nativeDayRecommendationAvailable (pet-ai-recommend-handoff R4)', () => {
  const request = async () => ({ kind: 'unavailable' as const });
  it('holds only for the Naver profile with the day recommendation request wired', () => {
    expect(nativeDayRecommendationAvailable({ placeProfile: 'NAVER_V1', requestDayRecommendation: request })).toBe(true);
    expect(nativeDayRecommendationAvailable({ placeProfile: 'NAVER_V1', requestDayRecommendation: undefined })).toBe(false);
    expect(nativeDayRecommendationAvailable({ placeProfile: 'LEGACY', requestDayRecommendation: request })).toBe(false);
    expect(nativeDayRecommendationAvailable({ placeProfile: null, requestDayRecommendation: request })).toBe(false);
  });
});
