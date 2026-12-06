import { MY_HOME_DAILY_WEEKLY_QUESTS, type MyHomeQuest, type MyHomeState } from '@pinpop/shared/my-home-economy';
import { myHomeDay, myHomeWeek } from './quest-time';
export function currentQuests(serverTime = '2026-10-03T00:00:00Z'): MyHomeQuest[] {
  return MY_HOME_DAILY_WEEKLY_QUESTS.map((q) => {
    const daily = q.questId.startsWith('daily.');
    const periodKey = daily ? myHomeDay(serverTime) : myHomeWeek(serverTime);
    return { questId: q.questId as MyHomeQuest['questId'], periodKey, goal: q.goal,
      rewardAmount: q.rewardAmount, progress: 0, status: 'IN_PROGRESS',
      claimUntil: new Date(Date.parse(`${periodKey}T00:00:00+09:00`) + (daily ? 1 : 7) * 86_400_000).toISOString() };
  });
}
export const legacyHome = (home: MyHomeState): MyHomeState => ({ ...home, quests: [] });
