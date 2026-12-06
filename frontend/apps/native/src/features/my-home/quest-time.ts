import type { MyHomeQuest } from '@pinpop/shared/my-home-economy';

export function isCurrentMyHomeQuest(quest: MyHomeQuest, serverNow: number): boolean {
  if (!Number.isFinite(serverNow) || !Number.isFinite(new Date(serverNow).getTime())) return false;
  const instant = new Date(serverNow).toISOString();
  return quest.questId.startsWith('daily.') ? quest.periodKey === myHomeDay(instant)
    : quest.questId.startsWith('weekly-v2.') && quest.periodKey === myHomeWeek(instant);
}

export function myHomeServerNow(serverTime: string | undefined, started: number, monotonicNow: number): number {
  const server = serverTime === undefined ? NaN : Date.parse(serverTime);
  const value = server + monotonicNow - started;
  return Number.isFinite(server) && Number.isFinite(started) && Number.isFinite(monotonicNow) && monotonicNow >= started
    && Number.isFinite(new Date(value).getTime()) ? value : NaN;
}

export function isMyHomeQuestClaimable(quest: MyHomeQuest, serverNow: number): boolean {
  return (
    isCurrentMyHomeQuest(quest, serverNow) && quest.status === 'CLAIMABLE' &&
    (quest.claimUntil === null || Date.parse(quest.claimUntil) > serverNow)
  );
}

/** UTC arithmetic over the server clock; local phone time never selects the reward week. */
export function myHomeWeek(serverTime: string): string {
  const date = new Date(Date.parse(serverTime) + 9 * 60 * 60 * 1000);
  const daysSinceMonday = (date.getUTCDay() + 6) % 7;
  date.setUTCDate(date.getUTCDate() - daysSinceMonday);
  return date.toISOString().slice(0, 10);
}
export function myHomeClaimTime(claimUntil: string | null, serverNow: number): string | null {
  if (claimUntil === null) return null;
  const remaining = Math.max(0, Date.parse(claimUntil) - serverNow);
  if (remaining === 0) return '수령 기간이 끝났어요.';
  const hours = Math.ceil(remaining / 3_600_000);
  return hours >= 24
    ? `수령 기한까지 ${Math.floor(hours / 24)}일 ${hours % 24}시간 남음`
    : `수령 기한까지 ${hours}시간 남음`;
}

export function myHomeDay(serverTime: string): string {
  return new Date(Date.parse(serverTime) + 9 * 3_600_000).toISOString().slice(0, 10);
}
