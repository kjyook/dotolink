import { useFonts } from 'expo-font';
import type { CommunityTopic } from '@pinpop/shared/community-board';

/** Same runtime title face as the village sheet (Jua, SIL OFL 1.1), registered under the same family name. */
const TITLE_FONT = 'PinPopJua';
const TITLE_FONT_SOURCE = { [TITLE_FONT]: require('../../../../assets/fonts/Jua-Regular.ttf') as number };

/** Board tokens from Figma 커뮤니티 1차 (C1v2·A–E). */
export const B = Object.freeze({
  cream: '#F7F3EC',
  card: '#FFFFFF',
  brown: '#6B4632',
  ink: '#3B2A1F',
  body: '#5E4A3D',
  sub: '#8A6650',
  mute: '#A89382',
  hint: '#C9B8A8',
  line: '#EADFD0',
  tan: '#F3E6D6',
  guide: '#F4EFE8',
  picked: '#FBF4EC',
  empty: '#EFE8DE',
  onBrown: '#FFF7EC',
  coral: '#E85D5D',
  coralSoft: '#FDE8E8',
  orange: '#E8773F',
  orangeSoft: '#FFEBDD',
  mintSoft: '#E6F2E3',
  mint: '#5E8C5A',
  mintText: '#4E7A4A',
  mintBody: '#5E7A5A',
  toast: '#3B2A1F',
  toastAction: '#F3C9A0',
  dim: 'rgba(42,28,18,0.45)',
});

export const TOPIC_TONE: Readonly<Record<CommunityTopic, Readonly<{ background: string; color: string }>>> = Object.freeze({
  FOOD: { background: B.orangeSoft, color: B.orange },
  CAFE: { background: B.tan, color: B.brown },
  PLAY: { background: B.mintSoft, color: B.mintText },
  FREE: { background: B.empty, color: B.sub },
});

/** Jua for board titles when it loads; otherwise the app font in bold. */
export function useTitleFont(): Readonly<{ fontFamily?: string; fontWeight: '400' | '700' }> {
  const [loaded] = useFonts(TITLE_FONT_SOURCE);
  return loaded ? { fontFamily: TITLE_FONT, fontWeight: '400' } : { fontWeight: '700' };
}

export const DEFAULT_AVATAR = require('../../../../assets/app-launch/squirrel.png') as number;
