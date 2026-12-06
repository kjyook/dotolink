import { describe, expect, it } from 'vitest';
import { isCurrentMyHomeQuest, isMyHomeQuestClaimable, myHomeServerNow, myHomeClaimTime, myHomeWeek } from './quest-time';
describe('reward clock uses server KST week', () => {
  it('distinguishes the Monday boundary from UTC and projects an absent current quest week', () => {
    expect(myHomeWeek('2026-10-04T14:59:59Z')).toBe('2026-09-28');
    expect(myHomeWeek('2026-10-04T15:00:00Z')).toBe('2026-10-05');
  });
  it('bounds the previous-week deadline countdown and handles lifetime quests', () => {
    expect(myHomeClaimTime(null, 0)).toBeNull();
    expect(myHomeClaimTime('2026-10-04T15:00:00Z', Date.parse('2026-10-04T15:00:00Z'))).toContain(
      '끝났',
    );
    expect(myHomeClaimTime('2026-10-04T15:00:00Z', Date.parse('2026-10-04T14:00:00Z'))).toContain(
      '1시간',
    );
  });
});

it('blocks stale current-family and invalid clock claims, independently of cached deadlines', () => {
  const quest = { questId: 'daily.save', periodKey: '2026-10-26', status: 'CLAIMABLE', progress: 1, goal: 1, rewardAmount: 30, claimUntil: '2026-10-27T15:00:00Z' } as const;
  expect(isMyHomeQuestClaimable(quest, Date.parse('2026-10-26T14:59:59Z'))).toBe(true);
  expect(isMyHomeQuestClaimable(quest, Date.parse('2026-10-26T15:00:00Z'))).toBe(false);
  expect(isMyHomeQuestClaimable(quest, NaN)).toBe(false);
  expect(isCurrentMyHomeQuest({...quest, questId: 'weekly-v2.save', periodKey: '2026-10-26'}, Date.parse('2026-11-01T15:00:00Z'))).toBe(false);
  expect(myHomeServerNow('2026-10-26T14:59:59Z', 10, 1010)).toBe(Date.parse('2026-10-26T15:00:00Z'));
  expect(myHomeServerNow('2026-10-26T14:59:59Z', 10, 9)).toBeNaN();
  expect(myHomeServerNow(undefined, 0, 0)).toBeNaN();
});
