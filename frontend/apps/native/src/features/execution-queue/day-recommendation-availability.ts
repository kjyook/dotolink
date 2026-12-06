/**
 * Native day mode rule shared by the queue controller and the pet handoff (`pet-ai-recommend-handoff` R4): the Naver
 * place profile with the day recommendation request wired. The pet fills the recommendation input only when this holds.
 */
export type NativeDayRecommendationAuth = Readonly<{
  placeProfile?: string | null;
  requestDayRecommendation?: unknown;
}>;

export function nativeDayRecommendationAvailable(auth: NativeDayRecommendationAuth): boolean {
  return auth.placeProfile === 'NAVER_V1' && !!auth.requestDayRecommendation;
}
