import type { DoubleUpBlockedReason, LeagueTier, PlaygroundErrorCode } from '@pinpop/shared/acorn-playground';
import type { BuildingSheet } from './session';

/** Village building CTA sheet copy (Native constants, R19). */
export const BUILDING_SHEET_COPY: Readonly<
  Record<BuildingSheet, Readonly<{ buildingLabel: string; title: string; description: string; ctaLabel: string }>>
> = {
  playground: {
    buildingLabel: '놀이터',
    title: '도토리 놀이터',
    description: '도토리 텐 같은 미니게임을 하고 랭킹에 도전해요.',
    ctaLabel: '놀이터 가기',
  },
  league: {
    buildingLabel: '랭킹',
    title: '주간 리그',
    description: '이번 주 도토리 랭킹과 내 티어를 확인해요.',
    ctaLabel: '리그 보기',
  },
};

export const TIER_LABEL: Readonly<Record<LeagueTier, string>> = {
  SPROUT: '새싹',
  LEAF: '잎새',
  BRANCH: '가지',
  ACORN: '도토리',
  GOLDEN_ACORN: '황금 도토리',
  OAK: '참나무',
};

export const BLOCKED_REASON_COPY: Readonly<Record<DoubleUpBlockedReason, string>> = {
  ODD_EVEN_CLOSED: '오늘 홀짝은 여기까지예요.',
  INSUFFICIENT_BALANCE: '도토리가 부족해요.',
  BALANCE_LIMIT: '도토리 지갑이 가득 찼어요.',
  DAILY_LOSS_LIMIT: '오늘 잃을 수 있는 도토리 한도(60개)를 넘게 돼요.',
  DOUBLE_UP_LIMIT: '더블업은 연속 3번까지예요.',
  CHAIN_EXPIRED: '더블업 시간이 지났어요.',
};

/** User-facing copy for closed-union playground errors; anything else is a generic retry. */
export function errorCopy(code: PlaygroundErrorCode | string): string {
  switch (code) {
    case 'NO_TICKET':
      return '남은 복권이 없어요.';
    case 'DAILY_PLAY_LIMIT':
      return '오늘 도토리 텐은 다 했어요.';
    case 'INSUFFICIENT_BALANCE':
    case 'BALANCE_LIMIT':
    case 'DAILY_LOSS_LIMIT':
    case 'ODD_EVEN_CLOSED':
    case 'CHAIN_EXPIRED':
      return BLOCKED_REASON_COPY[code];
    case 'ACTIVITY_SYNC_PENDING':
      return '도토리를 정리하고 있어요. 잠시 뒤 다시 해 주세요.';
    case 'PLAY_EXPIRED':
      return '시간이 지나 이번 판이 끝났어요.';
    default:
      return '잠시 문제가 있어요. 다시 시도해 주세요.';
  }
}

/** Remaining time until the next Monday 00:00 KST, e.g. "3일 4시간 남음". */
export function weekRemaining(serverTimeMs: number): string {
  const kst = serverTimeMs + 9 * 3_600_000;
  const day = new Date(kst).getUTCDay();
  const midnight = Math.floor(kst / 86_400_000) * 86_400_000;
  const nextMonday = midnight + ((8 - day) % 7 || 7) * 86_400_000;
  const left = Math.max(0, nextMonday - kst);
  const days = Math.floor(left / 86_400_000);
  const hours = Math.floor((left % 86_400_000) / 3_600_000);
  return days > 0 ? `${days}일 ${hours}시간 남음` : `${hours}시간 남음`;
}
