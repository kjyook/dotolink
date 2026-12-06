import { nativeLightTokens, nativePlaceCandidateTokens } from '@pinpop/design-system/native';
import { myRoomColors } from '../../components/ui/my-room-colors';

/** Figma 5145:8–5145:10. Presentation only; search and registration contracts stay unchanged. */
export const directFindColors = {
  ...nativePlaceCandidateTokens,
  ink: myRoomColors.ink,
  muted: myRoomColors.muted,
  paper: myRoomColors.paper,
  primary: nativeLightTokens.color.primary,
  primaryPressed: nativeLightTokens.color.primaryPressed,
  primarySoft: nativeLightTokens.color.secondaryPressedSurface,
  onPrimary: nativeLightTokens.color.onPrimary,
  sunken: '#EFE9DF',
  verified: '#246E62',
} as const;
