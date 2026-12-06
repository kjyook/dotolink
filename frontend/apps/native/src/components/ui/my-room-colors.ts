import { nativeLightTokens } from '@pinpop/design-system/native';

/** Figma MyRoom surfaces and copy; paw artwork keeps its own original palette. */
export const myRoomColors = {
  paper: nativeLightTokens.color.surface,
  page: nativeLightTokens.color.canvas,
  ink: '#4B342A',
  muted: '#8A7664',
  line: '#EAE1D5',
  primary: nativeLightTokens.color.primary,
  primaryPressed: nativeLightTokens.color.primaryPressed,
  onPrimary: nativeLightTokens.color.onPrimary,
  primarySoft: nativeLightTokens.color.secondaryPressedSurface,
} as const;
