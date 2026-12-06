import {
  useCallback,
  useEffect,
  useReducer,
  useRef,
  useState,
  type Dispatch,
  type ReactNode,
  type Ref,
  type SetStateAction,
} from 'react';
import {
  AccessibilityInfo,
  Animated,
  AppState,
  BackHandler,
  Easing,
  Image,
  Platform,
  Pressable,
  ScrollView,
  StatusBar,
  StyleSheet,
  View,
  findNodeHandle,
  useWindowDimensions,
  type AppStateStatus,
  type ImageSourcePropType,
  type LayoutChangeEvent,
  type StyleProp,
  type ViewStyle,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativeLightTokens } from '@pinpop/design-system/native';

import { Surface, Text } from '../../components/ui';
import { PillAction } from '../../components/ui/pill-action';
import { ImageScrim } from '../../components/ui/image-scrim';
import archivePhone from './assets/tutorial-a-archive-phone.png';
import {
  INITIAL_SHARE_TUTORIAL_STATE,
  reduceShareTutorial,
  type ShareTutorialStage,
} from './share-tutorial-model';
import {
  SHARE_TUTORIAL_ICON_SOURCES,
  type ShareTutorialIconName,
} from './share-tutorial-icon-assets';
import {
  SHARE_TUTORIAL_APP_ICON_SOURCES,
  type ShareTutorialAppIconName,
} from './share-tutorial-app-icon-assets';
import eucalyptusTableAvatar from './assets/recipients/eucalyptus-table.jpg';
import greenBreadAvatar from './assets/recipients/green-bread-workshop.jpg';
import seongsuCafeAvatar from './assets/recipients/seongsu-garden-cafe.jpg';
import tutorialPoster from './assets/social-background/production/tutorial-social-background-poster.png';
import {
  ShareTutorialSocialBackgroundLayer,
  type ShareTutorialSocialBackground,
} from './share-tutorial-social-background';
import { translateText } from '../../components/ui/localization';

export const SHARE_TUTORIAL_MINIMUM_TOUCH_TARGET = 44;
const TUTORIAL_TOP_BAR_MIN_HEIGHT = 56;
const SHARE_TUTORIAL_LARGE_TEXT_SCALE = 1.5;
const RESPONSIVE_COPY_BREAKS = {
  lineBreakStrategyIOS: 'hangul-word' as const,
  textBreakStrategy: 'balanced' as const,
};

export interface ShareTutorialResultPreviewRenderProps {
  readonly onShare: () => void;
}

export type ShareTutorialResultPreviewRenderer = (
  props: ShareTutorialResultPreviewRenderProps,
) => ReactNode;

const STAGE_ANNOUNCEMENT: Readonly<Record<ShareTutorialStage, string>> = {
  INTRODUCTION: 'DotoLink 공유 방법 연습 1단계예요.',
  SOCIAL_CONTENT: '소셜 콘텐츠 오른쪽의 강조된 공유 버튼을 눌러 보세요.',
  SOURCE_SHARE_SURFACE: '연습용 소셜 공유 메뉴에서 강조된 공유 대상을 눌러 보세요.',
  SIMULATED_CHOOSER: '연습용 공유 대상에서 강조된 DotoLink를 선택해 보세요.',
  RESULT_PREVIEW: '연습용 정보 추출 결과에서 공유 연습 완료하기 버튼을 눌러 보세요.',
  PRACTICE_COMPLETE: '공유 방법 연습을 완료했어요.',
};

const COMPLETION_CONFETTI_COLORS = [
  '#F9CE34',
  '#EE2A7B',
  '#8A3AB9',
  '#4DE1C1',
  '#F78B45',
  '#5B8CFF',
] as const;

const COMPLETION_BURST_CONFETTI_PIECES = [
  { dx: -0.39, fall: 0.43, height: 11, rise: 0.17, spin: -540, width: 4 },
  { dx: -0.35, fall: 0.51, height: 7, rise: 0.23, spin: 620, width: 5 },
  { dx: -0.32, fall: 0.37, height: 14, rise: 0.2, spin: -680, width: 5 },
  { dx: -0.29, fall: 0.46, height: 9, rise: 0.26, spin: 520, width: 4 },
  { dx: -0.26, fall: 0.55, height: 13, rise: 0.18, spin: -720, width: 5 },
  { dx: -0.23, fall: 0.4, height: 8, rise: 0.28, spin: 580, width: 4 },
  { dx: -0.2, fall: 0.5, height: 12, rise: 0.22, spin: -460, width: 5 },
  { dx: -0.17, fall: 0.57, height: 6, rise: 0.25, spin: 760, width: 6 },
  { dx: -0.14, fall: 0.42, height: 15, rise: 0.29, spin: -640, width: 5 },
  { dx: -0.11, fall: 0.53, height: 9, rise: 0.19, spin: 500, width: 4 },
  { dx: -0.08, fall: 0.47, height: 13, rise: 0.27, spin: 690, width: 5 },
  { dx: -0.05, fall: 0.58, height: 8, rise: 0.21, spin: -560, width: 4 },
  { dx: -0.02, fall: 0.44, height: 11, rise: 0.3, spin: 740, width: 5 },
  { dx: 0.01, fall: 0.54, height: 7, rise: 0.24, spin: -620, width: 5 },
  { dx: 0.04, fall: 0.39, height: 14, rise: 0.2, spin: 540, width: 5 },
  { dx: 0.07, fall: 0.49, height: 8, rise: 0.28, spin: -700, width: 4 },
  { dx: 0.1, fall: 0.56, height: 12, rise: 0.23, spin: 660, width: 5 },
  { dx: 0.13, fall: 0.43, height: 9, rise: 0.31, spin: -520, width: 4 },
  { dx: 0.16, fall: 0.52, height: 13, rise: 0.18, spin: 600, width: 5 },
  { dx: 0.19, fall: 0.38, height: 7, rise: 0.26, spin: -760, width: 5 },
  { dx: 0.22, fall: 0.48, height: 15, rise: 0.22, spin: 560, width: 5 },
  { dx: 0.25, fall: 0.57, height: 6, rise: 0.29, spin: -640, width: 6 },
  { dx: 0.28, fall: 0.41, height: 12, rise: 0.19, spin: 700, width: 5 },
  { dx: 0.31, fall: 0.5, height: 8, rise: 0.27, spin: -580, width: 4 },
  { dx: 0.34, fall: 0.45, height: 14, rise: 0.21, spin: 740, width: 5 },
  { dx: 0.37, fall: 0.55, height: 9, rise: 0.25, spin: -520, width: 4 },
  { dx: -0.28, fall: 0.59, height: 6, rise: 0.16, spin: 680, width: 6 },
  { dx: 0.29, fall: 0.6, height: 6, rise: 0.17, spin: -680, width: 6 },
  { dx: -0.37, fall: 0.48, height: 8, rise: 0.27, spin: 600, width: 4 },
  { dx: -0.33, fall: 0.56, height: 12, rise: 0.15, spin: -720, width: 5 },
  { dx: -0.3, fall: 0.42, height: 6, rise: 0.24, spin: 540, width: 6 },
  { dx: -0.25, fall: 0.52, height: 10, rise: 0.3, spin: -660, width: 4 },
  { dx: -0.21, fall: 0.45, height: 14, rise: 0.2, spin: 760, width: 5 },
  { dx: -0.16, fall: 0.58, height: 7, rise: 0.26, spin: -500, width: 5 },
  { dx: -0.1, fall: 0.41, height: 11, rise: 0.32, spin: 680, width: 4 },
  { dx: -0.04, fall: 0.54, height: 8, rise: 0.18, spin: -620, width: 5 },
  { dx: 0.05, fall: 0.46, height: 13, rise: 0.3, spin: 720, width: 5 },
  { dx: 0.11, fall: 0.59, height: 6, rise: 0.21, spin: -560, width: 6 },
  { dx: 0.17, fall: 0.43, height: 10, rise: 0.28, spin: 640, width: 4 },
  { dx: 0.22, fall: 0.55, height: 14, rise: 0.19, spin: -740, width: 5 },
  { dx: 0.27, fall: 0.47, height: 7, rise: 0.31, spin: 520, width: 5 },
  { dx: 0.31, fall: 0.57, height: 11, rise: 0.23, spin: -680, width: 4 },
  { dx: 0.35, fall: 0.4, height: 8, rise: 0.26, spin: 700, width: 5 },
  { dx: 0.39, fall: 0.5, height: 12, rise: 0.16, spin: -600, width: 5 },
] as const;

const styles = StyleSheet.create({
  coachmarkTitle: { color: '#1E1B18', fontSize: 16, lineHeight: 23, fontWeight: '700' },
  coachmarkBody: { color: '#6A635A', fontSize: 12, lineHeight: 17 },
  sheetCoach: {
    alignSelf: 'flex-start',
    marginLeft: 24,
    marginBottom: 36,
    width: 260,
    maxWidth: '85%',
  },
  resultHeader: {
    flexDirection: 'row',
    paddingHorizontal: 16,
    paddingBottom: 13,
    backgroundColor: '#F7F3EC',
    alignItems: 'flex-start',
  },
  resultTitle: { color: '#1E1B18', fontSize: 24, lineHeight: 35, fontWeight: '700' },
  resultSubtitle: { color: '#6A635A', fontSize: 14, lineHeight: 20, marginTop: 4 },
  resultClose: { color: '#6A635A', fontSize: 28, lineHeight: 41 },
  coachmark: {
    backgroundColor: 'white',
    borderRadius: 16,
    gap: 4,
    paddingHorizontal: 16,
    paddingVertical: 14,
  },
  coachmarkDark: {
    alignSelf: 'flex-end',
    maxWidth: 260,
  },
  completeActions: {
    marginTop: 28,
    gap: 0,
    width: '100%',
  },
  completeBackdrop: {
    backgroundColor: 'rgba(0, 0, 0, 0.58)',
    flex: 1,
  },
  completeCard: {
    alignItems: 'center',
    alignSelf: 'center',
    borderRadius: nativeLightTokens.radius.lg,
    gap: nativeLightTokens.spacing.lg,
    maxWidth: 520,
    padding: nativeLightTokens.spacing.xl,
    width: '100%',
  },
  completeCopy: {
    alignItems: 'center',
    gap: nativeLightTokens.spacing.sm,
  },
  completeIcon: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.successSurface,
    borderRadius: nativeLightTokens.radius.full,
    height: 84,
    justifyContent: 'center',
    width: 84,
  },
  completeScroll: {
    flex: 1,
    zIndex: 1,
  },
  completeScrollContent: {
    flexGrow: 1,
    justifyContent: 'center',
    paddingHorizontal: nativeLightTokens.spacing.lg,
  },
  darkScreen: {
    backgroundColor: 'black',
    flex: 1,
  },
  exitAction: {
    alignItems: 'center',
    borderRadius: nativeLightTokens.radius.md,
    flexShrink: 0,
    justifyContent: 'center',
    minHeight: SHARE_TUTORIAL_MINIMUM_TOUCH_TARGET,
    minWidth: SHARE_TUTORIAL_MINIMUM_TOUCH_TARGET,
    paddingHorizontal: nativeLightTokens.spacing.sm,
  },
  exitActionDark: {},
  exitActionPressed: {
    opacity: 0.7,
  },
  introBody: {
    color: '#F7F3EC',
    fontSize: 16,
    lineHeight: 23,
    flexShrink: 1,
  },
  introContent: {
    gap: nativeLightTokens.spacing.xl,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingTop: nativeLightTokens.spacing.lg,
  },
  introCopy: {
    gap: nativeLightTokens.spacing.md,
  },
  introFooter: {
    color: '#DEDAD2',
    fontSize: 12,
    lineHeight: 17,
    textAlign: 'center',
  },
  introTitle: {
    color: 'white',
    flexShrink: 1,
    fontSize: 34,
    fontWeight: '700',
    lineHeight: 49,
  },
  introTitleLargeText: {
    fontSize: 28,
    letterSpacing: -0.4,
    lineHeight: 34,
  },
  introVisual: {
    alignItems: 'center',
    backgroundColor: 'rgb(18, 19, 21)',
    borderColor: 'rgba(255, 255, 255, 0.12)',
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.lg,
    overflow: 'hidden',
    padding: nativeLightTokens.spacing.xl,
  },
  introVisualApps: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: nativeLightTokens.spacing.lg,
    justifyContent: 'center',
    width: '100%',
  },
  introVisualAppsLargeText: {
    flexDirection: 'column',
  },
  introVisualArrow: {
    color: nativeLightTokens.color.surface,
    fontSize: 28,
    lineHeight: 36,
    textAlign: 'center',
  },
  introVisualIcon: {
    alignItems: 'center',
    borderRadius: 18,
    height: 72,
    justifyContent: 'center',
    position: 'relative',
    width: 72,
  },
  introInstagramAccent: {
    backgroundColor: 'rgb(252, 175, 69)',
    borderRadius: nativeLightTokens.radius.full,
    bottom: -8,
    height: 52,
    position: 'absolute',
    right: -8,
    width: 52,
  },
  introInstagramDot: {
    backgroundColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    height: 6,
    position: 'absolute',
    right: 6,
    top: 6,
    width: 6,
  },
  introInstagramFrame: {
    alignItems: 'center',
    borderColor: 'white',
    borderRadius: 12,
    borderWidth: 3,
    height: 40,
    justifyContent: 'center',
    width: 40,
    zIndex: 1,
  },
  introInstagramIcon: {
    backgroundColor: 'rgb(214, 41, 118)',
    borderColor: 'rgba(255, 255, 255, 0.36)',
  },
  introInstagramLens: {
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 3,
    height: 17,
    width: 17,
  },
  introVisualLabel: {
    color: 'rgba(255, 255, 255, 0.66)',
    fontSize: 11,
    lineHeight: 14,
    textAlign: 'center',
  },
  introVisualLargeText: {
    alignItems: 'stretch',
  },
  introVisualOrbLarge: {
    backgroundColor: nativeLightTokens.color.successContent,
    borderRadius: nativeLightTokens.radius.full,
    height: 150,
    left: -54,
    opacity: 0.55,
    position: 'absolute',
    top: 42,
    width: 150,
  },
  introVisualOrbSmall: {
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: nativeLightTokens.radius.full,
    bottom: -48,
    height: 128,
    opacity: 0.48,
    position: 'absolute',
    right: -32,
    width: 128,
  },
  introVisualPinPop: {
    backgroundColor: 'rgb(30, 30, 32)',
    borderColor: 'rgba(255, 255, 255, 0.34)',
  },
  introPinPopAccentLarge: {
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: 7,
    height: 26,
    position: 'absolute',
    right: 8,
    top: 8,
    transform: [{ rotate: '9deg' }],
    width: 26,
  },
  introPinPopAccentSmall: {
    backgroundColor: 'rgb(181, 142, 255)',
    borderRadius: 5,
    bottom: 8,
    height: 17,
    left: 8,
    transform: [{ rotate: '-8deg' }],
    width: 17,
  },
  introPinPopLetter: {
    color: 'white',
    fontSize: 28,
    fontWeight: '700',
    lineHeight: 34,
    zIndex: 1,
  },
  introVisualShareBadge: {
    alignItems: 'center',
    backgroundColor: 'white',
    borderColor: 'rgba(255, 255, 255, 0.72)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 3,
    bottom: -6,
    height: 34,
    justifyContent: 'center',
    position: 'absolute',
    right: -6,
    width: 34,
  },
  introVisualStep: {
    alignItems: 'center',
    gap: 16,
    width: 92,
    zIndex: 1,
  },
  introVisualStepLargeText: {
    maxWidth: 200,
    width: '100%',
  },
  introVisualTopLabel: {
    color: 'white',
    fontSize: 14,
    fontWeight: '700',
    lineHeight: 19,
    textAlign: 'center',
    zIndex: 1,
  },
  introVisualCaption: {
    textAlign: 'center',
  },
  introViewport: {
    flex: 1,
    minHeight: 0,
  },
  instagramShareGlyphCanvas: {
    height: 30,
    position: 'absolute',
    width: 30,
  },
  instagramShareGlyphLine: {
    borderRadius: nativeLightTokens.radius.full,
    position: 'absolute',
  },
  iosAirDropCore: {
    borderBottomColor: 'white',
    borderBottomWidth: 13,
    borderLeftColor: 'transparent',
    borderLeftWidth: 8,
    borderRightColor: 'transparent',
    borderRightWidth: 8,
    bottom: 5,
    height: 0,
    left: 19,
    position: 'absolute',
    width: 0,
  },
  iosAirDropRingLarge: {
    borderColor: 'rgba(255, 255, 255, 0.92)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 38,
    left: 8,
    position: 'absolute',
    top: 8,
    width: 38,
  },
  iosAirDropRingMedium: {
    borderColor: 'rgba(255, 255, 255, 0.82)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 27,
    left: 13.5,
    position: 'absolute',
    top: 13.5,
    width: 27,
  },
  iosAirDropRingSmall: {
    borderColor: 'rgba(255, 255, 255, 0.72)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 16,
    left: 19,
    position: 'absolute',
    top: 19,
    width: 16,
  },
  iosAction: {
    alignItems: 'center',
    gap: 8,
    width: 92,
  },
  iosActionGlyph: {
    color: 'white',
    fontSize: 23,
    fontWeight: '400',
    lineHeight: 28,
  },
  iosActionIcon: {
    alignItems: 'center',
    backgroundColor: 'rgba(83, 83, 88, 0.72)',
    borderRadius: nativeLightTokens.radius.full,
    height: 52,
    justifyContent: 'center',
    width: 52,
  },
  iosActionLabel: {
    color: 'rgba(255, 255, 255, 0.86)',
    fontSize: 11,
    lineHeight: 14,
    textAlign: 'center',
  },
  iosActions: {
    minHeight: 107,
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingHorizontal: 14,
    paddingTop: 15,
  },
  iosAppChoice: {
    alignItems: 'center',
    gap: 7,
    minHeight: 94,
    width: 74,
  },
  iosAppChoiceIcon: {
    alignItems: 'center',
    backgroundColor: 'rgb(58, 58, 60)',
    borderRadius: 16,
    height: 60,
    justifyContent: 'center',
    overflow: 'hidden',
    width: 60,
  },
  iosAppChoiceLabel: {
    color: 'white',
    fontSize: 11,
    lineHeight: 14,
    textAlign: 'center',
  },
  iosAppGlyph: {
    color: 'white',
    fontSize: 22,
    fontWeight: '700',
    lineHeight: 27,
  },
  iosAppChoices: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingHorizontal: 2,
    paddingTop: 17,
  },
  iosAppIconAirDrop: {
    backgroundColor: 'rgb(58, 142, 255)',
    borderRadius: nativeLightTokens.radius.full,
  },
  iosAppIconMessages: {
    backgroundColor: 'rgb(52, 199, 89)',
  },
  iosAppIconNotes: {
    backgroundColor: 'rgb(255, 255, 255)',
    borderTopColor: 'rgb(255, 214, 10)',
    borderTopWidth: 15,
  },
  iosAppIconPinPop: {
    backgroundColor: nativeLightTokens.color.contentPrimary,
    borderColor: 'rgba(255, 255, 255, 0.22)',
    borderWidth: 1,
  },
  iosMessageBubble: {
    backgroundColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    height: 30,
    left: 10,
    position: 'absolute',
    top: 10,
    width: 36,
  },
  iosMessageBubbleTail: {
    backgroundColor: 'white',
    bottom: 10,
    height: 10,
    left: 14,
    position: 'absolute',
    transform: [{ rotate: '28deg' }],
    width: 10,
  },
  iosNotesLine: {
    backgroundColor: 'rgb(172, 172, 178)',
    borderRadius: nativeLightTokens.radius.full,
    height: 2,
    left: 10,
    position: 'absolute',
    right: 10,
  },
  iosPinPopAccent: {
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: 5,
    height: 18,
    position: 'absolute',
    right: 7,
    top: 7,
    transform: [{ rotate: '10deg' }],
    width: 18,
  },
  iosAppTarget: {
    alignItems: 'center',
    borderRadius: 22,
    gap: 5,
    minHeight: 104,
    paddingTop: 1,
    width: 74,
  },
  iosBackdrop: {
    backgroundColor: 'rgba(0, 0, 0, 0.48)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  iosHighlightDot: {
    backgroundColor: '#54C7B4',
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 11,
    position: 'absolute',
    right: 1,
    top: 1,
    width: 11,
  },
  iosHighlightGlow: {
    backgroundColor: 'rgba(84, 199, 180, 0.17)',
    borderRadius: 23,
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    shadowColor: '#54C7B4',
    shadowOffset: { height: 0, width: 0 },
    shadowOpacity: 0.75,
    shadowRadius: 13,
    top: 0,
  },
  iosHighlightLayer: {
    bottom: -5,
    left: -5,
    position: 'absolute',
    right: -5,
    top: -5,
    zIndex: 3,
  },
  iosHighlightOutline: {
    borderColor: 'rgba(177, 255, 241, 0.96)',
    borderRadius: 21,
    borderWidth: 2,
    bottom: 3,
    left: 3,
    position: 'absolute',
    right: 3,
    top: 3,
  },
  iosTargetIconStage: {
    alignItems: 'center',
    height: 68,
    justifyContent: 'center',
    position: 'relative',
    width: 68,
  },
  iosDivider: {
    backgroundColor: 'rgba(255, 255, 255, 0.14)',
    height: 1,
    marginTop: 10,
  },
  iosPreviewArtwork: {
    alignItems: 'center',
    backgroundColor: nativeLightTokens.color.successContent,
    borderRadius: 10,
    height: 54,
    justifyContent: 'center',
    overflow: 'hidden',
    width: 54,
  },
  iosPreviewArtworkAccent: {
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: nativeLightTokens.radius.full,
    height: 38,
    opacity: 0.82,
    position: 'absolute',
    right: -9,
    top: 14,
    width: 38,
  },
  iosPreviewCopy: {
    flex: 1,
    gap: 2,
  },
  iosPreviewMeta: {
    color: 'rgba(255, 255, 255, 0.58)',
    fontSize: 11,
    lineHeight: 14,
  },
  iosPreviewRow: {
    alignItems: 'center',
    flexDirection: 'row',
    gap: 11,
    minHeight: 70,
  },
  iosPreviewTitle: {
    color: 'white',
    fontSize: 13,
    fontWeight: '600',
    lineHeight: 17,
  },
  iosShareSheet: {
    height: 345,
    backgroundColor: 'rgba(30, 30, 32, 0.98)',
    borderColor: 'rgba(255, 255, 255, 0.13)',
    borderRadius: 28,
    borderWidth: 1,
    marginBottom: 8,
    marginHorizontal: 8,
    shadowColor: 'black',
    shadowOffset: { height: 10, width: 0 },
    shadowOpacity: 0.34,
    shadowRadius: 28,
  },
  iosShareSheetContent: {
    paddingHorizontal: 17,
    paddingTop: 7,
  },
  lightScreen: {
    flex: 1,
  },
  passiveActionLabel: {
    color: 'white',
    fontSize: 11,
    fontWeight: '600',
    lineHeight: 15,
  },
  passiveActionVisual: {
    alignItems: 'center',
    backgroundColor: 'rgba(0, 0, 0, 0.28)',
    borderRadius: nativeLightTokens.radius.full,
    height: 48,
    justifyContent: 'center',
    width: 48,
  },
  reelCommentBubble: {
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 21,
    width: 21,
  },
  reelCommentTail: {
    borderBottomColor: 'transparent',
    borderBottomWidth: 3,
    borderLeftColor: 'white',
    borderLeftWidth: 5,
    borderTopColor: 'transparent',
    borderTopWidth: 3,
    bottom: 11,
    height: 0,
    position: 'absolute',
    right: 12,
    transform: [{ rotate: '34deg' }],
    width: 0,
  },
  reelMoreDot: {
    backgroundColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    height: 3,
    width: 3,
  },
  reelMoreGlyph: {
    alignItems: 'center',
    gap: 3,
  },
  previewContent: {
    flex: 1,
  },
  reelAction: {
    alignItems: 'center',
    gap: nativeLightTokens.spacing.xs,
    minHeight: 70,
    minWidth: 56,
  },
  reelActionRail: {
    alignItems: 'flex-end',
    flexShrink: 0,
    gap: nativeLightTokens.spacing.md,
  },
  reelActionRailLargeText: {
    alignSelf: 'stretch',
  },
  reelActionRailInactive: {
    position: 'absolute',
    top: 207,
    right: 12,
  },
  reelArtwork: {
    backgroundColor: 'black',
    flexGrow: 1,
    justifyContent: 'space-between',
    minHeight: 0,
    overflow: 'hidden',
  },
  reelArtworkLargeText: {
    flexGrow: 0,
  },
  reelArtworkInactive: {
    justifyContent: 'center',
  },
  reelArtworkCopy: {
    gap: nativeLightTokens.spacing.sm,
  },
  reelArtworkCopyActive: {
    alignItems: 'flex-start',
    alignSelf: 'stretch',
    gap: 0,
  },
  reelArtworkCopyInactive: {
    alignItems: 'center',
    alignSelf: 'auto',
    bottom: 160,
    left: nativeLightTokens.spacing.md,
    maxWidth: 250,
    paddingHorizontal: 0,
    paddingTop: 0,
    position: 'absolute',
    right: 82,
  },
  reelArtworkHeadline: {
    color: 'white',
    fontSize: 30,
    fontWeight: '700',
    letterSpacing: -0.4,
    lineHeight: 38,
    textAlign: 'center',
  },
  reelArtworkHeadlineActive: {
    fontSize: 16,
    letterSpacing: 0,
    lineHeight: 21,
    textAlign: 'left',
  },
  reelArtworkPracticeContext: {
    color: 'rgba(255, 255, 255, 0.56)',
    fontSize: 11,
    lineHeight: 15,
  },
  reelArtworkOrbLarge: {
    backgroundColor: nativeLightTokens.color.successContent,
    borderRadius: nativeLightTokens.radius.full,
    height: 240,
    left: -70,
    opacity: 0.72,
    position: 'absolute',
    top: 88,
    width: 240,
  },
  reelArtworkOrbSmall: {
    backgroundColor: nativeLightTokens.color.primary,
    borderRadius: nativeLightTokens.radius.full,
    height: 160,
    opacity: 0.68,
    position: 'absolute',
    right: -32,
    top: 220,
    width: 160,
  },
  reelBottomNavigation: {
    position: 'absolute',
    left: 0,
    right: 0,
    bottom: 0,
    height: 60,
    paddingBottom: 5,
    alignItems: 'center',
    backgroundColor: 'black',
    borderTopColor: 'rgba(255, 255, 255, 0.16)',
    borderTopWidth: 1,
    flexDirection: 'row',
    justifyContent: 'space-around',
    minHeight: 54,
  },
  reelCoachmark: {
    alignItems: 'center',
    flexShrink: 1,
    maxWidth: 260,
    width: 260,
    minWidth: 0,
  },
  reelCoachmarkCard: {
    width: '100%',
    flexShrink: 1,
  },
  reelCoachmarkCardLargeText: {
    alignSelf: 'stretch',
    maxWidth: '100%',
  },
  reelCoachmarkLargeText: {
    alignSelf: 'stretch',
    flexDirection: 'column',
    maxWidth: '100%',
    width: '100%',
  },
  reelFooter: {
    gap: 5,
    paddingBottom: 75,
    paddingHorizontal: 16,
  },
  reelFooterLargeText: {
    flexShrink: 0,
  },
  reelFooterInactive: {
    bottom: nativeLightTokens.spacing.lg,
    left: nativeLightTokens.spacing.md,
    paddingBottom: 0,
    paddingHorizontal: 0,
    position: 'absolute',
    right: 82,
  },
  reelInteractionRow: {
    alignItems: 'center',
    alignSelf: 'stretch',
    flexDirection: 'row',
    gap: 12,
    justifyContent: 'flex-end',
    paddingHorizontal: 12,
  },
  reelInteractionRegion: {
    alignSelf: 'stretch',
    flexGrow: 1,
    justifyContent: 'flex-end',
    minHeight: 0,
    paddingBottom: 42,
  },
  reelInteractionRegionLargeText: {
    flexGrow: 0,
    paddingTop: nativeLightTokens.spacing.lg,
  },
  reelInteractionRowLargeText: {
    alignItems: 'stretch',
    flexDirection: 'column',
  },
  reelSharePromptRow: {
    alignItems: 'center',
    alignSelf: 'flex-end',
    flexDirection: 'row',
    gap: 12,
  },
  reelSharePromptRowLargeText: {
    alignItems: 'flex-end',
    alignSelf: 'stretch',
    flexDirection: 'column',
    gap: 0,
  },
  reelTopBar: {
    alignItems: 'center',
    flexDirection: 'row',
    justifyContent: 'space-between',
    minHeight: TUTORIAL_TOP_BAR_MIN_HEIGHT,
    paddingHorizontal: nativeLightTokens.spacing.lg,
  },
  reelViewport: {
    flex: 1,
    minHeight: 0,
  },
  reelViewportContent: {
    backgroundColor: 'black',
    flexGrow: 1,
  },
  reelViewportContentLargeText: {
    flexGrow: 0,
  },
  shareTargetVisual: {
    alignItems: 'center',
    backgroundColor: 'rgba(255, 255, 255, 0.12)',
    borderColor: 'rgba(255, 255, 255, 0.28)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    height: 68,
    justifyContent: 'center',
    width: 68,
  },
  shareTargetPulseLayer: {
    bottom: -7,
    left: -7,
    position: 'absolute',
    right: -7,
    top: -7,
  },
  shareTargetVisualMiddle: {
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    bottom: 7,
    left: 7,
    position: 'absolute',
    right: 7,
    top: 7,
  },
  shareTargetVisualInner: {
    alignItems: 'center',
    backgroundColor: 'white',
    borderColor: 'rgba(255, 255, 255, 0.54)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 5,
    height: 52,
    justifyContent: 'center',
    width: 52,
  },
  shareTargetVisualOuter: {
    borderColor: 'rgba(255, 255, 255, 0.74)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 3,
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  sheetHandle: {
    alignSelf: 'center',
    backgroundColor: 'rgba(142,142,147,0.55)',
    borderRadius: nativeLightTokens.radius.full,
    height: 5,
    width: 44,
  },
  sourceBackdrop: {
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: TUTORIAL_TOP_BAR_MIN_HEIGHT,
  },
  sourceBackdropDim: {
    backgroundColor: 'rgba(0, 0, 0, 0.52)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  sourceAction: {
    alignItems: 'center',
    gap: 7,
    minHeight: 88,
    width: 66,
  },
  sourceActionIcon: {
    alignItems: 'center',
    backgroundColor: 'rgb(35, 39, 44)',
    borderRadius: nativeLightTokens.radius.full,
    height: 54,
    justifyContent: 'center',
    width: 54,
  },
  sourceActionIconBrand: {
    backgroundColor: 'transparent',
    overflow: 'hidden',
  },
  sourceActionGlyph: {
    color: 'white',
    fontSize: 22,
    fontWeight: '600',
    lineHeight: 27,
  },
  sourceDownloadTray: {
    borderBottomColor: 'white',
    borderBottomWidth: 2,
    borderLeftColor: 'white',
    borderLeftWidth: 2,
    borderRightColor: 'white',
    borderRightWidth: 2,
    borderBottomLeftRadius: 4,
    borderBottomRightRadius: 4,
    bottom: 12,
    height: 7,
    left: 15,
    position: 'absolute',
    width: 24,
  },
  sourceLinkLoop: {
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 10,
    position: 'absolute',
    transform: [{ rotate: '-38deg' }],
    width: 21,
  },
  sourceMessageBubble: {
    backgroundColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    height: 27,
    width: 32,
  },
  sourceMessageBubbleTail: {
    backgroundColor: 'white',
    bottom: 11,
    height: 9,
    left: 14,
    position: 'absolute',
    transform: [{ rotate: '28deg' }],
    width: 9,
  },
  sourceSearchGlyph: {
    height: 18,
    position: 'relative',
    width: 18,
  },
  sourceSearchGlyphCircle: {
    borderColor: 'rgba(255, 255, 255, 0.42)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1.5,
    height: 10,
    left: 2,
    position: 'absolute',
    top: 2,
    width: 10,
  },
  sourceSearchGlyphHandle: {
    backgroundColor: 'rgba(255, 255, 255, 0.42)',
    borderRadius: nativeLightTokens.radius.full,
    height: 1.5,
    left: 10,
    position: 'absolute',
    top: 12,
    transform: [{ rotate: '45deg' }],
    width: 6,
  },
  sourceShareTray: {
    borderBottomColor: 'white',
    borderBottomWidth: 2,
    borderBottomLeftRadius: 4,
    borderBottomRightRadius: 4,
    borderLeftColor: 'white',
    borderLeftWidth: 2,
    borderRightColor: 'white',
    borderRightWidth: 2,
    bottom: 12,
    height: 17,
    left: 16,
    position: 'absolute',
    width: 22,
  },
  sourceStoryCore: {
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 11,
    width: 11,
  },
  sourceStoryRing: {
    alignItems: 'center',
    borderColor: 'rgba(255, 255, 255, 0.9)',
    borderRadius: nativeLightTokens.radius.full,
    borderStyle: 'dashed',
    borderWidth: 2,
    height: 27,
    justifyContent: 'center',
    width: 27,
  },
  sourceActionLabel: {
    color: 'rgba(255, 255, 255, 0.68)',
    fontSize: 10,
    lineHeight: 13,
    textAlign: 'center',
  },
  sourceActionTarget: {
    alignItems: 'center',
    borderRadius: 18,
    gap: 4,
    minHeight: 96,
    paddingTop: 1,
    width: 70,
  },
  sourceActionTargetIcon: {
    backgroundColor: 'rgb(236, 251, 247)',
    borderColor: 'rgba(255, 255, 255, 0.9)',
    borderWidth: 1,
    shadowColor: '#54C7B4',
    shadowOffset: { height: 0, width: 0 },
    shadowOpacity: 0.42,
    shadowRadius: 8,
  },
  sourceActionTargetLabel: {
    color: 'rgb(189, 241, 232)',
    fontSize: 10,
    fontWeight: '700',
    lineHeight: 13,
    textAlign: 'center',
  },
  sourceActions: {
    alignItems: 'flex-start',
    flexDirection: 'row',
    justifyContent: 'space-between',
    paddingTop: 3,
  },
  sourceHighlightDot: {
    backgroundColor: '#54C7B4',
    borderColor: 'white',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    height: 10,
    position: 'absolute',
    right: 0,
    top: 0,
    width: 10,
  },
  sourceHighlightGlow: {
    backgroundColor: 'rgba(84, 199, 180, 0.16)',
    borderRadius: nativeLightTokens.radius.full,
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    shadowColor: '#54C7B4',
    shadowOffset: { height: 0, width: 0 },
    shadowOpacity: 0.72,
    shadowRadius: 12,
    top: 0,
  },
  sourceHighlightLayer: {
    bottom: -4,
    left: -4,
    position: 'absolute',
    right: -4,
    top: -4,
    zIndex: 3,
  },
  sourceHighlightOutline: {
    borderColor: 'rgba(177, 255, 241, 0.96)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    bottom: 3,
    left: 3,
    position: 'absolute',
    right: 3,
    top: 3,
  },
  sourceTargetIconStage: {
    alignItems: 'center',
    height: 62,
    justifyContent: 'center',
    position: 'relative',
    width: 62,
  },
  sourceDivider: {
    marginTop: 2,
    backgroundColor: 'rgba(255, 255, 255, 0.13)',
    height: 1,
  },
  sourceRecipient: {
    alignItems: 'center',
    gap: 1,
    width: 66,
  },
  sourceRecipientAvatar: {
    borderColor: 'rgba(255, 255, 255, 0.3)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    height: 58,
    overflow: 'hidden',
    position: 'relative',
    width: 58,
  },
  sourceRecipientImage: {
    height: '100%',
    width: '100%',
  },
  sourceRecipientLabel: {
    color: 'white',
    fontSize: 10,
    fontWeight: '400',
    lineHeight: 14,
    textAlign: 'center',
  },
  sourceRecipientStatus: {
    backgroundColor: '#36C98F',
    borderColor: 'rgb(26, 26, 28)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 2,
    top: 45,
    height: 12,
    position: 'absolute',
    left: 51,
    width: 12,
  },
  sourceRecipients: {
    gap: 17,
    paddingBottom: 2,
    paddingHorizontal: 2,
  },
  sourceRecipientsViewport: {
    flexGrow: 0,
    minHeight: 75,
    marginTop: -1,
  },
  sourceSearch: {
    alignItems: 'center',
    alignSelf: 'stretch',
    backgroundColor: 'rgba(118, 118, 128, 0.2)',
    borderRadius: 12,
    flexDirection: 'row',
    gap: 9,
    minHeight: 42,
    paddingHorizontal: 13,
  },
  sourceSearchContent: {
    alignItems: 'center',
    flex: 1,
    flexDirection: 'row',
    gap: 9,
    minWidth: 0,
  },
  sourceSearchIcon: {
    color: 'rgba(255, 255, 255, 0.42)',
    fontSize: 18,
    lineHeight: 22,
  },
  sourceSearchText: {
    color: 'rgba(255, 255, 255, 0.46)',
    opacity: 0.46,
    flex: 1,
    fontSize: 15,
    lineHeight: 19,
  },
  sourceSectionHeader: {
    minHeight: 18,
    alignItems: 'center',
    flexDirection: 'row',
    justifyContent: 'space-between',
  },
  sourceSectionMeta: {
    color: 'rgba(255, 255, 255, 0.42)',
    fontSize: 11,
    lineHeight: 14,
  },
  sourceSectionTitle: {
    color: 'rgba(255, 255, 255, 0.9)',
    fontSize: 13,
    fontWeight: '700',
    lineHeight: 17,
  },
  sourceSheet: {
    height: 397,
    backgroundColor: 'rgba(26, 26, 28, 0.99)',
    borderColor: 'rgba(255, 255, 255, 0.13)',
    borderRadius: 30,
    borderWidth: 1,
    shadowColor: 'black',
    shadowOffset: { height: -8, width: 0 },
    shadowOpacity: 0.34,
    shadowRadius: 24,
  },
  sourceSheetContent: {
    gap: 12,
    paddingHorizontal: 15,
    paddingTop: 7,
  },
  sourceSheetTitle: {
    alignSelf: 'center',
    color: 'white',
    fontSize: 17,
    fontWeight: '700',
    lineHeight: 22,
  },
  topBar: {
    alignItems: 'center',
    flexDirection: 'row',
    justifyContent: 'space-between',
    minHeight: TUTORIAL_TOP_BAR_MIN_HEIGHT,
    paddingHorizontal: nativeLightTokens.spacing.lg,
  },
  topBarExitOnly: {
    justifyContent: 'flex-end',
    paddingRight: 12,
  },
  topBarOverlay: {
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
    zIndex: 20,
  },
  tutorialSheetScroll: {
    flexGrow: 0,
    flexShrink: 1,
  },
  tutorialSheetSurface: {
    flexShrink: 1,
    maxHeight: '100%',
    overflow: 'hidden',
  },
  tutorialSheetViewport: {
    bottom: 0,
    justifyContent: 'flex-end',
    left: 0,
    position: 'absolute',
    right: 0,
  },
  cinematicBackdrop: {
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  cinematicFullScrim: {
    backgroundColor: 'rgba(0, 0, 0, 0.16)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
  },
  introBrandIcon: {
    borderRadius: 11,
    height: 44,
    overflow: 'hidden',
    width: 44,
  },
  introBrandLockup: {
    alignItems: 'center',
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 10,
  },
  introCinematicContent: {
    flexGrow: 1,
    gap: 24,
    justifyContent: 'flex-end',
    paddingHorizontal: 24,
    paddingTop: 32,
    width: '100%',
  },
  introCinematicContentLargeText: {
    justifyContent: 'flex-start',
    paddingTop: 96,
  },
  introCinematicCopy: {
    alignSelf: 'stretch',
    gap: 16,
    minWidth: 0,
  },
  introCinematicFooter: {
    gap: 16,
  },
  completeScreen: {
    backgroundColor: 'rgb(7, 9, 9)',
    bottom: 0,
    left: 0,
    position: 'absolute',
    right: 0,
    top: 0,
    zIndex: 50,
  },
  completeScreenContent: {
    flexGrow: 1,
    paddingHorizontal: 16,
  },
  resultStageBase: {
    flex: 1,
  },
  completeStagePill: {
    alignSelf: 'center',
    backgroundColor: 'rgba(56, 168, 151, 0.16)',
    borderColor: 'rgba(89, 199, 178, 0.38)',
    borderRadius: nativeLightTokens.radius.full,
    borderWidth: 1,
    paddingHorizontal: 13,
    paddingVertical: 6,
    minHeight: 34,
    justifyContent: 'center',
    width: 198,
  },
  completeHeadline: {
    color: 'white',
    fontSize: 34,
    fontWeight: '700',
    lineHeight: 41,
    textAlign: 'center',
  },
  completeBody: {
    color: 'rgb(189, 241, 232)',
    fontSize: 12.2,
    fontWeight: '700',
    lineHeight: 18,
    textAlign: 'center',
  },
  completeHero: {
    alignItems: 'center',
    gap: 5,
  },
  completePhone: {
    // Export includes the Figma shadow: frame inset is x=25, y=14.
    marginTop: 13,
    marginBottom: -34,
    alignSelf: 'center',
    width: 236,
    height: 436.019,
    maxWidth: '100%',
  },
  completeRepeatAction: {
    alignItems: 'center',
    borderRadius: nativeLightTokens.radius.full,
    justifyContent: 'center',
    minHeight: SHARE_TUTORIAL_MINIMUM_TOUCH_TARGET,
  },
  completeRepeatText: {
    color: 'rgba(255, 255, 255, 0.7)',
    fontSize: 13,
    fontWeight: '700',
    lineHeight: 18,
  },
  completeConfettiLayer: {
    bottom: 0,
    left: 0,
    overflow: 'hidden',
    position: 'absolute',
    right: 0,
    top: 0,
    zIndex: 0,
  },
  completeConfettiPiece: {
    position: 'absolute',
  },
});

function PulsingHighlight({
  children,
  style,
}: {
  readonly children: ReactNode;
  readonly style: StyleProp<ViewStyle>;
}) {
  const pulse = useRef(new Animated.Value(1)).current;
  const [reduceMotionEnabled, setReduceMotionEnabled] = useState<boolean | null>(null);

  useEffect(() => {
    let active = true;
    const subscription = AccessibilityInfo.addEventListener(
      'reduceMotionChanged',
      setReduceMotionEnabled,
    );

    void AccessibilityInfo.isReduceMotionEnabled()
      .then((enabled) => {
        if (active) {
          setReduceMotionEnabled(enabled);
        }
      })
      .catch(() => {
        if (active) {
          setReduceMotionEnabled(true);
        }
      });

    return () => {
      active = false;
      subscription.remove();
    };
  }, []);

  useEffect(() => {
    if (reduceMotionEnabled !== false) {
      pulse.stopAnimation();
      pulse.setValue(1);
      return;
    }

    pulse.setValue(0);
    const animation = Animated.loop(
      Animated.sequence([
        Animated.timing(pulse, {
          duration: 560,
          easing: Easing.inOut(Easing.quad),
          toValue: 1,
          useNativeDriver: true,
        }),
        Animated.timing(pulse, {
          duration: 560,
          easing: Easing.inOut(Easing.quad),
          toValue: 0,
          useNativeDriver: true,
        }),
      ]),
    );
    animation.start();

    return () => {
      animation.stop();
      pulse.stopAnimation();
    };
  }, [pulse, reduceMotionEnabled]);

  return (
    <Animated.View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      pointerEvents="none"
      style={[
        style,
        {
          opacity: pulse.interpolate({ inputRange: [0, 1], outputRange: [0.24, 1] }),
          transform: [
            {
              scale: pulse.interpolate({ inputRange: [0, 1], outputRange: [0.97, 1.07] }),
            },
          ],
        },
      ]}
    >
      {children}
    </Animated.View>
  );
}

export function CompletionConfettiBurst() {
  const celebration = useRef(new Animated.Value(1)).current;
  const [appState, setAppState] = useState<AppStateStatus>(AppState.currentState);
  const [reduceMotionEnabled, setReduceMotionEnabled] = useState<boolean | null>(null);
  const [layerSize, setLayerSize] = useState<{ readonly height: number; readonly width: number }>();
  const { height = 0, width = 0 } = layerSize ?? {};
  const layerMeasured = width > 0 && height > 0;

  const handleLayerLayout = (event: LayoutChangeEvent) => {
    const { height: measuredHeight, width: measuredWidth } = event.nativeEvent.layout;
    setLayerSize((currentSize) =>
      currentSize?.height === measuredHeight && currentSize.width === measuredWidth
        ? currentSize
        : { height: measuredHeight, width: measuredWidth },
    );
  };

  useEffect(() => {
    let active = true;
    const subscription = AccessibilityInfo.addEventListener(
      'reduceMotionChanged',
      setReduceMotionEnabled,
    );

    void AccessibilityInfo.isReduceMotionEnabled()
      .then((enabled) => {
        if (active) {
          setReduceMotionEnabled(enabled);
        }
      })
      .catch(() => {
        if (active) {
          setReduceMotionEnabled(true);
        }
      });

    return () => {
      active = false;
      subscription.remove();
    };
  }, []);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', setAppState);
    return () => subscription.remove();
  }, []);

  useEffect(() => {
    if (reduceMotionEnabled !== false || appState !== 'active') {
      celebration.stopAnimation();
      celebration.setValue(0.52);
      return;
    }

    let active = true;
    let restartTimer: ReturnType<typeof setTimeout> | undefined;

    const runCycle = () => {
      celebration.setValue(0);
      Animated.timing(celebration, {
        duration: 2_250,
        easing: Easing.linear,
        toValue: 1,
        useNativeDriver: true,
      }).start(({ finished }) => {
        if (active && finished) {
          restartTimer = setTimeout(runCycle, 420);
        }
      });
    };

    runCycle();

    return () => {
      active = false;
      if (restartTimer != null) {
        clearTimeout(restartTimer);
      }
      celebration.stopAnimation();
    };
  }, [appState, celebration, reduceMotionEnabled]);

  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      onLayout={handleLayerLayout}
      pointerEvents="none"
      style={styles.completeConfettiLayer}
      testID="share-tutorial-completion-confetti"
    >
      {COMPLETION_BURST_CONFETTI_PIECES.map((piece, index) => {
        const launchStart = 0.012 + (index % 7) * 0.006;
        const peak = 0.18 + (index % 4) * 0.015;
        const driftStart = 0.48 + (index % 3) * 0.025;
        const fadeStart = 0.63 + (index % 5) * 0.025;
        const fadeEnd = 0.88 + (index % 4) * 0.025;
        const originX = index % 2 === 0 ? 0.485 : 0.515;
        const originY = 0.55 + ((index % 3) - 1) * 0.004;
        const isDot = index % 9 === 0;
        const isDiamond = !isDot && index % 7 === 0;
        const renderedHeight = isDot ? piece.width : piece.height;
        const initialAngle = ((index * 47) % 96) - 48 + (isDiamond ? 45 : 0);
        const color = COMPLETION_CONFETTI_COLORS[(index * 5) % COMPLETION_CONFETTI_COLORS.length];

        return (
          <Animated.View
            key={`burst-${index}`}
            style={[
              styles.completeConfettiPiece,
              {
                backgroundColor: color,
                borderRadius: isDot ? piece.width / 2 : 1.5,
                height: renderedHeight,
                left: Math.round(originX * width - piece.width / 2),
                opacity: layerMeasured
                  ? celebration.interpolate({
                      inputRange: [0, launchStart, launchStart + 0.035, fadeStart, fadeEnd, 1],
                      outputRange: [0, 0, 1, 1, 0, 0],
                    })
                  : 0,
                top: Math.round(originY * height - renderedHeight / 2),
                transform: [
                  {
                    translateX: celebration.interpolate({
                      inputRange: [0, peak, 1],
                      outputRange: [0, piece.dx * width, piece.dx * width * 1.08],
                    }),
                  },
                  {
                    translateY: celebration.interpolate({
                      inputRange: [0, peak, driftStart, 1],
                      outputRange: [
                        0,
                        -piece.rise * height,
                        -piece.rise * height * 0.4,
                        piece.fall * height,
                      ],
                    }),
                  },
                  {
                    scale: celebration.interpolate({
                      inputRange: [0, launchStart, launchStart + 0.04, peak, 1],
                      outputRange: [0.3, 0.3, 1, 1, 0.82],
                    }),
                  },
                  {
                    rotate: celebration.interpolate({
                      inputRange: [0, 1],
                      outputRange: [`${initialAngle}deg`, `${initialAngle + piece.spin}deg`],
                    }),
                  },
                ],
                width: piece.width,
              },
            ]}
          />
        );
      })}
    </View>
  );
}

function TutorialIcon({
  color,
  name,
  size,
}: {
  readonly color: string;
  readonly name: ShareTutorialIconName;
  readonly size: number;
}) {
  return (
    <Image
      cssInterop={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      resizeMode="contain"
      source={SHARE_TUTORIAL_ICON_SOURCES[name]}
      style={{ height: size, tintColor: color, width: size }}
    />
  );
}

function TutorialAppIcon({
  name,
  size,
}: {
  readonly name: ShareTutorialAppIconName;
  readonly size: number;
}) {
  return (
    <Image
      cssInterop={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      resizeMode="cover"
      source={SHARE_TUTORIAL_APP_ICON_SOURCES[name]}
      style={{ borderRadius: Math.round(size * 0.24), height: size, width: size }}
    />
  );
}

function TutorialRasterGlyph({
  color,
  name,
  size,
}: {
  readonly color: string;
  readonly name: ShareTutorialAppIconName;
  readonly size: number;
}) {
  return (
    <Image
      cssInterop={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      resizeMode="contain"
      source={SHARE_TUTORIAL_APP_ICON_SOURCES[name]}
      style={{ height: size, tintColor: color, width: size }}
    />
  );
}

function InstagramShareGlyph({ color, size }: { readonly color: string; readonly size: number }) {
  return <TutorialRasterGlyph color={color} name="directMessage" size={size} />;
}

function SearchGlyph() {
  return <TutorialIcon color="rgba(255, 255, 255, 0.42)" name="search" size={18} />;
}

type SourceActionKind = 'download' | 'link' | 'message' | 'share' | 'story';

const SOURCE_ACTION_ICON_NAME: Readonly<Record<'download' | 'link', ShareTutorialIconName>> = {
  download: 'download',
  link: 'link',
};

function SourceActionGlyph({ kind }: { readonly kind: SourceActionKind }) {
  if (kind === 'story') {
    return <TutorialAppIcon name="social" size={86} />;
  }

  if (kind === 'message') {
    return <TutorialAppIcon name="message" size={54} />;
  }

  if (kind === 'share') {
    return <TutorialRasterGlyph color="rgb(20, 40, 36)" name="directMessage" size={30} />;
  }

  return <TutorialIcon color="white" name={SOURCE_ACTION_ICON_NAME[kind]} size={30} />;
}

type IosAppKind = 'airdrop' | 'messages' | 'notes';

function IosAppIcon({ kind }: { readonly kind: IosAppKind }) {
  const iconName: ShareTutorialAppIconName =
    kind === 'airdrop' ? 'nearbyShare' : kind === 'messages' ? 'message' : 'note';

  return (
    <View importantForAccessibility="no" style={styles.iosAppChoiceIcon}>
      <TutorialAppIcon name={iconName} size={60} />
    </View>
  );
}

type IosActionKind = 'copy' | 'markup' | 'reading-list';

const IOS_ACTION_ICON_NAME: Readonly<Record<IosActionKind, ShareTutorialIconName>> = {
  copy: 'copy',
  markup: 'markup',
  'reading-list': 'readingList',
};

function IosActionGlyph({ kind }: { readonly kind: IosActionKind }) {
  return <TutorialIcon color="white" name={IOS_ACTION_ICON_NAME[kind]} size={28} />;
}
function TutorialTopBar({
  dark = false,
  onHeightChange,
  onExit,
  overlay = false,
}: {
  readonly dark?: boolean;
  readonly onHeightChange?: (height: number) => void;
  readonly onExit: () => void;
  readonly overlay?: boolean;
}) {
  const insets = useSafeAreaInsets();

  const exitAction = (
    <Pressable
      cssInterop={false}
      accessibilityHint={translateText('공유 방법 연습을 종료합니다.')}
      accessibilityLabel={translateText('공유 방법 연습 나가기')}
      accessibilityRole="button"
      onPress={onExit}
      style={({ pressed }) => [
        styles.exitAction,
        dark ? styles.exitActionDark : null,
        pressed ? styles.exitActionPressed : null,
      ]}
      testID="share-tutorial-exit"
    >
      <Text color={dark ? 'surface' : 'focusRing'} textRole="label">
        나가기
      </Text>
    </Pressable>
  );

  return (
    <View
      onLayout={({ nativeEvent }) => onHeightChange?.(nativeEvent.layout.height)}
      style={[
        dark ? styles.reelTopBar : styles.topBar,
        styles.topBarExitOnly,
        overlay ? styles.topBarOverlay : null,
        {
          minHeight: TUTORIAL_TOP_BAR_MIN_HEIGHT + insets.top,
          paddingTop: insets.top,
        },
      ]}
      testID="share-tutorial-top-bar"
    >
      {dark ? (
        <View
          pointerEvents="none"
          style={{
            position: 'absolute',
            top: insets.top,
            bottom: 0,
            left: 0,
            right: 0,
            backgroundColor: 'rgba(0,0,0,0.36)',
          }}
        />
      ) : null}
      {exitAction}
    </View>
  );
}

function TutorialReelBackdrop({
  dimStyle,
  socialBackground,
  topOffset,
}: {
  readonly dimStyle: StyleProp<ViewStyle>;
  readonly socialBackground?: ShareTutorialSocialBackground;
  readonly topOffset: number;
}) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      pointerEvents="none"
      style={[styles.sourceBackdrop, { top: topOffset }]}
      testID="share-tutorial-inactive-backdrop"
    >
      <ReelArtwork
        shareEnabled={false}
        socialBackground={resolveStaticTutorialBackground(socialBackground)}
      />
      <ReelBottomNavigation />
      <View importantForAccessibility="no" style={dimStyle} />
    </View>
  );
}

function TutorialSheetViewport({
  accessibilityLabel,
  coach,
  bottomPadding,
  children,
  contentContainerStyle,
  sheetStyle,
  testID,
  topOffset,
}: {
  readonly accessibilityLabel: string;
  readonly coach: readonly [string, string];
  readonly bottomPadding: number;
  readonly children: ReactNode;
  readonly contentContainerStyle: StyleProp<ViewStyle>;
  readonly sheetStyle: StyleProp<ViewStyle>;
  readonly testID: string;
  readonly topOffset: number;
}) {
  const chooser = testID === 'share-tutorial-chooser-sheet';

  return (
    <View pointerEvents="box-none" style={[styles.tutorialSheetViewport, { top: topOffset }]}>
      <View
        style={[styles.coachmark, styles.sheetCoach, chooser && { marginBottom: 40 }]}
        accessibilityRole="header"
      >
        <Text style={styles.coachmarkTitle}>{coach[0]}</Text>
        <Text style={styles.coachmarkBody}>{coach[1]}</Text>
      </View>
      <Surface
        accessibilityLabel={translateText(accessibilityLabel)}
        accessibilityLiveRegion="polite"
        style={[styles.tutorialSheetSurface, sheetStyle]}
        testID={testID}
      >
        <ScrollView
          bounces={false}
          contentContainerStyle={[contentContainerStyle, { paddingBottom: bottomPadding }]}
          showsVerticalScrollIndicator={false}
          style={styles.tutorialSheetScroll}
        >
          {children}
        </ScrollView>
      </Surface>
    </View>
  );
}

function TutorialOverlayStageFrame({
  bottomPadding,
  coach,
  children,
  contentContainerStyle,
  dimStyle,
  onExit,
  sheetAccessibilityLabel,
  sheetStyle,
  socialBackground,
  testID,
}: {
  readonly bottomPadding: number;
  readonly children: ReactNode;
  readonly contentContainerStyle: StyleProp<ViewStyle>;
  readonly dimStyle: StyleProp<ViewStyle>;
  readonly onExit: () => void;
  readonly coach: readonly [string, string];
  readonly sheetAccessibilityLabel: string;
  readonly sheetStyle: StyleProp<ViewStyle>;
  readonly socialBackground?: ShareTutorialSocialBackground;
  readonly testID: string;
}) {
  const insets = useSafeAreaInsets();
  const [topBarHeight, setTopBarHeight] = useState(TUTORIAL_TOP_BAR_MIN_HEIGHT + insets.top);

  return (
    <View accessibilityViewIsModal style={styles.darkScreen}>
      <StatusBar barStyle="light-content" />
      <TutorialTopBar dark onExit={onExit} onHeightChange={setTopBarHeight} overlay />
      <TutorialReelBackdrop dimStyle={dimStyle} socialBackground={socialBackground} topOffset={0} />
      <TutorialSheetViewport
        accessibilityLabel={sheetAccessibilityLabel}
        coach={coach}
        bottomPadding={bottomPadding}
        contentContainerStyle={contentContainerStyle}
        sheetStyle={sheetStyle}
        testID={testID}
        topOffset={topBarHeight}
      >
        {children}
      </TutorialSheetViewport>
    </View>
  );
}

function resolveStaticTutorialBackground(
  background?: ShareTutorialSocialBackground,
): ShareTutorialSocialBackground | undefined {
  if (background?.kind === 'bundled-video') {
    return { kind: 'bundled-image', source: background.posterSource };
  }
  return background;
}

function IntroductionStage({
  headingRef,
  largeText,
  onExit,
  onStart,
  onTargetLayout,
  socialBackground,
}: {
  readonly headingRef: Ref<View>;
  readonly largeText: boolean;
  readonly onExit: () => void;
  readonly onStart: () => void;
  readonly onTargetLayout: () => void;
  readonly socialBackground?: ShareTutorialSocialBackground;
}) {
  const insets = useSafeAreaInsets();

  return (
    <View style={styles.darkScreen}>
      <StatusBar barStyle="light-content" />
      <View
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
        pointerEvents="none"
        style={styles.cinematicBackdrop}
      >
        <ShareTutorialSocialBackgroundLayer
          background={resolveStaticTutorialBackground(socialBackground)}
          fallback={<SyntheticReelArtworkBackground />}
          contrastOpacity={0}
        />
        <ImageScrim cinematic />
      </View>
      <TutorialTopBar dark onExit={onExit} />
      <ScrollView
        contentContainerStyle={[
          styles.introCinematicContent,
          largeText ? styles.introCinematicContentLargeText : null,
          { paddingBottom: Math.max(25, insets.bottom - 9) },
        ]}
        showsVerticalScrollIndicator={false}
        style={styles.introViewport}
        testID="share-tutorial-introduction-scroll"
      >
        <View
          ref={headingRef}
          accessible
          accessibilityRole="header"
          onLayout={onTargetLayout}
          style={styles.introCinematicCopy}
        >
          <View style={styles.introBrandLockup}>
            <View importantForAccessibility="no" style={styles.introBrandIcon}>
              <TutorialAppIcon name="pinpop" size={44} />
            </View>
          </View>
          <Text
            {...RESPONSIVE_COPY_BREAKS}
            accessibilityLabel={translateText('마음에 든 장소, 공유 한 번으로.')}
            style={[styles.introTitle, largeText ? styles.introTitleLargeText : null]}
            testID="share-tutorial-introduction-title"
          >
            {'마음에 든 장소,\n공유 한 번으로.'}
          </Text>
          <Text {...RESPONSIVE_COPY_BREAKS} style={styles.introBody}>
            {'인스타그램에서 발견한 장소를\nDotoLink로 보내는 방법을 연습해요.'}
          </Text>
        </View>
        <View style={styles.introCinematicFooter}>
          <PillAction
            accessibilityHint={translateText('소셜 콘텐츠 공유 연습 화면을 엽니다.')}
            accessibilityLabel={translateText('공유 방법 연습 시작')}
            label="연습 시작하기"
            onPress={onStart}
            testID="share-tutorial-start-action"
          />
          <Text {...RESPONSIVE_COPY_BREAKS} style={styles.introFooter} textRole="caption">
            실제 게시물이나 장소는 저장되지 않아요.
          </Text>
        </View>
      </ScrollView>
    </View>
  );
}

type PassiveSocialActionKind = 'comment' | 'like' | 'more';

function PassiveSocialAction({
  kind,
  label,
}: {
  readonly kind: PassiveSocialActionKind;
  readonly label: string;
}) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.reelAction}
    >
      <View style={styles.passiveActionVisual}>
        <TutorialIcon
          color="white"
          name={kind === 'like' ? 'heart' : kind === 'comment' ? 'comment' : 'more'}
          size={kind === 'more' ? 27 : 29}
        />
      </View>
      <Text style={styles.passiveActionLabel}>{label}</Text>
    </View>
  );
}

function ReelArtwork({
  headingRef,
  largeText = false,
  onShare,
  onTargetLayout,
  shareEnabled,
  socialBackground,
}: {
  readonly headingRef?: Ref<View>;
  readonly largeText?: boolean;
  readonly onShare?: () => void;
  readonly onTargetLayout?: () => void;
  readonly shareEnabled: boolean;
  readonly socialBackground?: ShareTutorialSocialBackground;
}) {
  const { width: viewportWidth, height: viewportHeight } = useWindowDimensions();
  const [largeTextInteractionHeight, setLargeTextInteractionHeight] = useState(0);
  const [largeTextFooterHeight, setLargeTextFooterHeight] = useState(0);
  const largeTextContentHeight =
    largeText && largeTextInteractionHeight > 0 && largeTextFooterHeight > 0
      ? largeTextInteractionHeight + largeTextFooterHeight
      : undefined;

  const recordLargeTextHeight =
    (setHeight: Dispatch<SetStateAction<number>>) =>
    ({ nativeEvent }: LayoutChangeEvent) => {
      if (!largeText) return;
      const nextHeight = Math.ceil(nativeEvent.layout.height);
      setHeight((current) => (current === nextHeight ? current : nextHeight));
    };

  return (
    <View
      style={[
        styles.reelArtwork,
        shareEnabled && !largeText ? { minHeight: viewportHeight } : null,
        shareEnabled ? null : styles.reelArtworkInactive,
        largeText ? styles.reelArtworkLargeText : null,
        largeTextContentHeight == null ? null : { minHeight: largeTextContentHeight },
      ]}
      testID="share-tutorial-social-artwork"
    >
      <ShareTutorialSocialBackgroundLayer
        background={socialBackground}
        fallback={<SyntheticReelArtworkBackground />}
      />
      {shareEnabled ? null : (
        <View
          accessibilityLabel={translateText('연습용 소셜 릴스: 성수의 느린 오후')}
          accessibilityRole="image"
          style={[styles.reelArtworkCopy, styles.reelArtworkCopyInactive]}
          testID="share-tutorial-social-copy"
        >
          <Text style={styles.reelArtworkHeadline}>성수 맛집{`\n`}3곳</Text>
          <Text {...RESPONSIVE_COPY_BREAKS} color="surface" textRole="caption">
            DotoLink가 만든 연습용 콘텐츠
          </Text>
        </View>
      )}
      {shareEnabled ? (
        <View
          onLayout={recordLargeTextHeight(setLargeTextInteractionHeight)}
          style={[
            styles.reelInteractionRegion,
            largeText ? styles.reelInteractionRegionLargeText : null,
          ]}
          testID="share-tutorial-social-interaction-region"
        >
          <View
            style={[
              styles.reelInteractionRow,
              largeText ? styles.reelInteractionRowLargeText : null,
            ]}
            testID="share-tutorial-social-interaction"
          >
            <View
              style={[styles.reelActionRail, largeText ? styles.reelActionRailLargeText : null]}
              testID="share-tutorial-social-action-rail"
            >
              <PassiveSocialAction kind="like" label="2.4천" />
              <PassiveSocialAction kind="comment" label="128" />
              <View
                style={[
                  styles.reelSharePromptRow,
                  largeText ? styles.reelSharePromptRowLargeText : null,
                ]}
                testID="share-tutorial-social-share-prompt"
              >
                <View
                  ref={headingRef}
                  accessible
                  accessibilityRole="header"
                  onLayout={onTargetLayout}
                  style={[
                    styles.reelCoachmark,
                    { width: Math.min(260, viewportWidth - 104) },
                    !largeText && { alignSelf: 'flex-start', marginTop: -2 },
                    largeText ? styles.reelCoachmarkLargeText : null,
                  ]}
                  testID="share-tutorial-social-coachmark"
                >
                  <View
                    style={[
                      styles.coachmark,
                      styles.coachmarkDark,
                      styles.reelCoachmarkCard,
                      largeText ? styles.reelCoachmarkCardLargeText : null,
                    ]}
                  >
                    <Text {...RESPONSIVE_COPY_BREAKS} style={styles.coachmarkTitle}>
                      공유 버튼을 눌러보세요
                    </Text>
                    <Text {...RESPONSIVE_COPY_BREAKS} style={styles.coachmarkBody}>
                      마음에 든 게시물에서 시작해요.
                    </Text>
                  </View>
                </View>
                <View style={styles.reelAction}>
                  <Pressable
                    cssInterop={false}
                    accessibilityHint={translateText('연습용 소셜 공유 메뉴를 엽니다.')}
                    accessibilityLabel={translateText('연습 릴스 공유하기')}
                    accessibilityRole="button"
                    onPress={onShare}
                    style={({ pressed }) => [
                      styles.shareTargetVisual,
                      pressed ? styles.exitActionPressed : null,
                    ]}
                    testID="share-tutorial-social-share-action"
                  >
                    <PulsingHighlight style={styles.shareTargetPulseLayer}>
                      <View style={styles.shareTargetVisualOuter} />
                      <View style={styles.shareTargetVisualMiddle} />
                    </PulsingHighlight>
                    <View importantForAccessibility="no" style={styles.shareTargetVisualInner}>
                      <InstagramShareGlyph color="black" size={27} />
                    </View>
                  </Pressable>
                  <Text style={styles.passiveActionLabel}>공유</Text>
                </View>
              </View>
              <PassiveSocialAction kind="more" label="더보기" />
            </View>
          </View>
        </View>
      ) : (
        <View style={[styles.reelActionRail, styles.reelActionRailInactive]}>
          <PassiveSocialAction kind="like" label="2.4천" />
          <PassiveSocialAction kind="comment" label="128" />
          <View style={styles.reelAction}>
            <View style={styles.passiveActionVisual}>
              <InstagramShareGlyph color="white" size={26} />
            </View>
            <Text style={styles.passiveActionLabel}>공유</Text>
          </View>
          <PassiveSocialAction kind="more" label="더보기" />
        </View>
      )}
      <View
        onLayout={recordLargeTextHeight(setLargeTextFooterHeight)}
        style={[
          styles.reelFooter,
          shareEnabled ? null : styles.reelFooterInactive,
          shareEnabled && largeText ? styles.reelFooterLargeText : null,
        ]}
        testID="share-tutorial-social-footer"
      >
        <Text color="surface" textRole="label">
          @dotolink_practice
        </Text>
        {shareEnabled ? (
          <View
            accessibilityLabel={translateText('연습용 소셜 릴스: 성수의 느린 오후')}
            accessibilityRole="image"
            style={[styles.reelArtworkCopy, styles.reelArtworkCopyActive]}
            testID="share-tutorial-social-copy"
          >
            <Text style={[styles.reelArtworkHeadline, styles.reelArtworkHeadlineActive]}>
              성수 맛집 3곳
            </Text>
          </View>
        ) : null}
        <Text
          {...RESPONSIVE_COPY_BREAKS}
          style={{ color: 'rgba(255,255,255,0.78)', fontSize: 11, lineHeight: 15 }}
        >
          다음 주말에 다시 찾고 싶은 장소
        </Text>
        {shareEnabled ? (
          <Text {...RESPONSIVE_COPY_BREAKS} style={styles.reelArtworkPracticeContext}>
            #느린오후 #그린브레드 #유칼 · 연습용 콘텐츠
          </Text>
        ) : null}
      </View>
    </View>
  );
}

function SyntheticReelArtworkBackground() {
  return (
    <>
      <View importantForAccessibility="no" style={styles.reelArtworkOrbLarge} />
      <View importantForAccessibility="no" style={styles.reelArtworkOrbSmall} />
    </>
  );
}

function ReelBottomNavigation() {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.reelBottomNavigation}
    >
      <View style={{ flex: 1, height: 25, alignItems: 'center', justifyContent: 'center' }}>
        <ReelBottomGlyph kind="home" />
      </View>
      <View style={{ flex: 1, height: 25, alignItems: 'center', justifyContent: 'center' }}>
        <ReelBottomGlyph kind="search" />
      </View>
      <View style={{ flex: 1, height: 25, alignItems: 'center', justifyContent: 'center' }}>
        <ReelBottomGlyph kind="create" />
      </View>
      <View style={{ flex: 1, height: 25, alignItems: 'center', justifyContent: 'center' }}>
        <ReelBottomGlyph kind="reels" />
      </View>
      <View style={{ flex: 1, height: 25, alignItems: 'center', justifyContent: 'center' }}>
        <ReelBottomGlyph kind="profile" />
      </View>
    </View>
  );
}

type ReelBottomGlyphKind = 'create' | 'home' | 'profile' | 'reels' | 'search';

const REEL_BOTTOM_ICON_NAME: Readonly<
  Record<Exclude<ReelBottomGlyphKind, 'profile'>, ShareTutorialIconName>
> = {
  create: 'add',
  home: 'home',
  reels: 'reels',
  search: 'search',
};

function ReelBottomGlyph({ kind }: { readonly kind: ReelBottomGlyphKind }) {
  return kind === 'profile' ? (
    <View
      style={{
        backgroundColor: 'white',
        borderRadius: nativeLightTokens.radius.full,
        height: 18,
        width: 18,
      }}
    />
  ) : (
    <TutorialIcon color="white" name={REEL_BOTTOM_ICON_NAME[kind]} size={25} />
  );
}
function SocialContentStage({
  headingRef,
  largeText,
  onExit,
  onShare,
  onTargetLayout,
  socialBackground,
}: {
  readonly headingRef: Ref<View>;
  readonly largeText: boolean;
  readonly onExit: () => void;
  readonly onShare: () => void;
  readonly onTargetLayout: () => void;
  readonly socialBackground?: ShareTutorialSocialBackground;
}) {
  return (
    <View style={styles.darkScreen}>
      <StatusBar barStyle="light-content" />
      <TutorialTopBar dark onExit={onExit} overlay />
      <ScrollView
        bounces={false}
        contentContainerStyle={[
          styles.reelViewportContent,
          largeText ? styles.reelViewportContentLargeText : null,
        ]}
        showsVerticalScrollIndicator={false}
        style={styles.reelViewport}
        testID="share-tutorial-social-scroll"
      >
        <ReelArtwork
          headingRef={headingRef}
          largeText={largeText}
          onShare={onShare}
          onTargetLayout={onTargetLayout}
          shareEnabled
          socialBackground={socialBackground}
        />
      </ScrollView>
      <ReelBottomNavigation />
    </View>
  );
}

function PassiveSourceRecipient({
  image,
  label,
  online = false,
}: {
  readonly image: ImageSourcePropType;
  readonly label: string;
  readonly online?: boolean;
}) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.sourceRecipient}
    >
      <View style={styles.sourceRecipientAvatar}>
        <Image
          cssInterop={false}
          resizeMode="cover"
          source={image}
          style={styles.sourceRecipientImage}
        />
      </View>
      {online ? <View style={styles.sourceRecipientStatus} /> : null}
      <Text numberOfLines={1} style={styles.sourceRecipientLabel}>
        {label}
      </Text>
    </View>
  );
}

function PassiveSourceAction({
  accent = 'rgb(35, 39, 44)',
  kind,
  label,
}: {
  readonly accent?: string;
  readonly kind: SourceActionKind;
  readonly label: string;
}) {
  const usesBrandIcon = kind === 'story' || kind === 'message';

  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.sourceAction}
    >
      <View
        style={[
          styles.sourceActionIcon,
          { backgroundColor: accent },
          usesBrandIcon ? styles.sourceActionIconBrand : null,
        ]}
      >
        <SourceActionGlyph kind={kind} />
      </View>
      <Text numberOfLines={2} style={styles.sourceActionLabel}>
        {label}
      </Text>
    </View>
  );
}

function SourceShareSurfaceStage({
  headingRef,
  onExit,
  onOpenChooser,
  onTargetLayout,
  socialBackground,
}: {
  readonly headingRef: Ref<View>;
  readonly onExit: () => void;
  readonly onOpenChooser: () => void;
  readonly onTargetLayout: () => void;
  readonly socialBackground?: ShareTutorialSocialBackground;
}) {
  return (
    <TutorialOverlayStageFrame
      bottomPadding={20}
      contentContainerStyle={styles.sourceSheetContent}
      dimStyle={styles.sourceBackdropDim}
      onExit={onExit}
      sheetAccessibilityLabel="연습용 소셜 공유 메뉴"
      sheetStyle={styles.sourceSheet}
      socialBackground={socialBackground}
      coach={['앱으로 보내볼까요?', '아래 ‘공유 대상’을 눌러주세요.']}
      testID="share-tutorial-source-sheet"
    >
      <View importantForAccessibility="no" style={styles.sheetHandle} />
      <Text style={styles.sourceSheetTitle}>공유</Text>
      <View style={styles.sourceSearch} testID="share-tutorial-source-search">
        <View
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
          style={styles.sourceSearchContent}
        >
          <SearchGlyph />
          <Text style={styles.sourceSearchText}>사람 또는 그룹 검색</Text>
        </View>
      </View>
      <View style={styles.sourceSectionHeader}>
        <Text style={styles.sourceSectionTitle}>추천</Text>
        <Text style={styles.sourceSectionMeta}>최근 공유</Text>
      </View>
      <ScrollView
        contentContainerStyle={styles.sourceRecipients}
        horizontal
        showsHorizontalScrollIndicator={false}
        style={styles.sourceRecipientsViewport}
      >
        <PassiveSourceRecipient image={seongsuCafeAvatar} label="seongsu.zip" online />
        <PassiveSourceRecipient image={greenBreadAvatar} label="bread.journal" />
        <PassiveSourceRecipient image={eucalyptusTableAvatar} label="weekend.table" online />
        <PassiveSourceRecipient image={tutorialPoster} label="slow.seoul" />
      </ScrollView>
      <View importantForAccessibility="no" style={styles.sourceDivider} />
      <View style={styles.sourceSectionHeader}>
        <Text style={styles.sourceSectionTitle}>공유 옵션</Text>
      </View>
      <ScrollView
        horizontal
        showsHorizontalScrollIndicator={false}
        style={{ flexGrow: 0, marginTop: -3, overflow: 'visible' }}
        contentContainerStyle={[styles.sourceActions, { minWidth: '100%', paddingTop: 7 }]}
      >
        <PassiveSourceAction kind="story" label="스토리에 추가" />
        <Pressable
          cssInterop={false}
          ref={headingRef}
          accessibilityHint={translateText('DotoLink를 고를 수 있는 연습용 공유 대상 화면을 엽니다.')}
          accessibilityLabel={translateText('다른 앱으로 공유 연습하기')}
          accessibilityRole="button"
          onLayout={onTargetLayout}
          onPress={onOpenChooser}
          style={({ pressed }) => [
            styles.sourceActionTarget,
            pressed ? styles.exitActionPressed : null,
          ]}
          testID="share-tutorial-source-share-action"
        >
          <View style={styles.sourceTargetIconStage}>
            <PulsingHighlight style={styles.sourceHighlightLayer}>
              <View style={styles.sourceHighlightGlow} />
              <View style={styles.sourceHighlightOutline} />
              <View style={styles.sourceHighlightDot} />
            </PulsingHighlight>
            <View style={[styles.sourceActionIcon, styles.sourceActionTargetIcon]}>
              <SourceActionGlyph kind="share" />
            </View>
          </View>
          <Text style={styles.sourceActionTargetLabel}>공유 대상...</Text>
        </Pressable>
        <PassiveSourceAction kind="link" label="링크 복사" />
        <PassiveSourceAction kind="message" label="메시지" />
        <PassiveSourceAction kind="download" label="다운로드" />
      </ScrollView>
    </TutorialOverlayStageFrame>
  );
}

function PassiveIosAppChoice({
  kind,
  label,
}: {
  readonly kind: IosAppKind;
  readonly label: string;
}) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.iosAppChoice}
    >
      <IosAppIcon kind={kind} />
      <Text numberOfLines={1} style={styles.iosAppChoiceLabel}>
        {label}
      </Text>
    </View>
  );
}

function PassiveIosAction({
  kind,
  label,
}: {
  readonly kind: IosActionKind;
  readonly label: string;
}) {
  return (
    <View
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={styles.iosAction}
    >
      <View style={styles.iosActionIcon}>
        <IosActionGlyph kind={kind} />
      </View>
      <Text numberOfLines={2} style={styles.iosActionLabel}>
        {label}
      </Text>
    </View>
  );
}

function SimulatedChooserStage({
  headingRef,
  onExit,
  onSelectPinPop,
  onTargetLayout,
  socialBackground,
}: {
  readonly headingRef: Ref<View>;
  readonly onExit: () => void;
  readonly onSelectPinPop: () => void;
  readonly onTargetLayout: () => void;
  readonly socialBackground?: ShareTutorialSocialBackground;
}) {
  return (
    <TutorialOverlayStageFrame
      bottomPadding={16}
      contentContainerStyle={styles.iosShareSheetContent}
      dimStyle={styles.iosBackdrop}
      onExit={onExit}
      sheetAccessibilityLabel="연습용 공유 대상 화면"
      sheetStyle={styles.iosShareSheet}
      socialBackground={socialBackground}
      coach={['DotoLink를 선택해요', '링크 속 장소를 정리해 드릴게요.']}
      testID="share-tutorial-chooser-sheet"
    >
      <View
        importantForAccessibility="no"
        style={[styles.sheetHandle, { backgroundColor: '#80858C' }]}
      />
      <View style={styles.iosPreviewRow}>
        <View importantForAccessibility="no" style={styles.iosPreviewArtwork}>
          <View style={styles.iosPreviewArtworkAccent} />
          <Text style={{ color: 'white', fontSize: 18, fontWeight: '700', lineHeight: 23 }}>▶</Text>
        </View>
        <View style={styles.iosPreviewCopy}>
          <Text numberOfLines={1} style={styles.iosPreviewTitle}>
            성수의 느린 오후
          </Text>
          <Text numberOfLines={1} style={styles.iosPreviewMeta}>
            instagram.com · 연습용 콘텐츠
          </Text>
        </View>
        <Text
          style={{ color: 'rgba(255,255,255,0.58)', width: 20, fontSize: 14, textAlign: 'center' }}
        >
          ⌄
        </Text>
      </View>
      <View importantForAccessibility="no" style={styles.iosDivider} />
      <View style={styles.iosAppChoices}>
        <PassiveIosAppChoice kind="airdrop" label="AirDrop" />
        <Pressable
          cssInterop={false}
          ref={headingRef}
          accessibilityHint={translateText('연습용 DotoLink 정보 미리보기로 이동합니다.')}
          accessibilityLabel={translateText('연습 공유 대상 DotoLink 선택')}
          accessibilityRole="button"
          onLayout={onTargetLayout}
          onPress={onSelectPinPop}
          style={({ pressed }) => [styles.iosAppTarget, pressed ? styles.exitActionPressed : null]}
          testID="share-tutorial-pinpop-target"
        >
          <View style={styles.iosTargetIconStage}>
            <PulsingHighlight style={styles.iosHighlightLayer}>
              <View style={styles.iosHighlightGlow} />
              <View style={styles.iosHighlightOutline} />
              <View style={styles.iosHighlightDot} />
            </PulsingHighlight>
            <View style={styles.iosAppChoiceIcon}>
              <TutorialAppIcon name="pinpop" size={60} />
            </View>
          </View>
          <Text style={styles.iosAppChoiceLabel}>DotoLink</Text>
        </Pressable>
        <PassiveIosAppChoice kind="notes" label="메모" />
        <PassiveIosAppChoice kind="messages" label="메시지" />
      </View>
      <View importantForAccessibility="no" style={[styles.iosDivider, { marginTop: 5 }]} />
      <View style={styles.iosActions}>
        <PassiveIosAction kind="copy" label="복사" />
        <PassiveIosAction kind="reading-list" label="읽기 목록에 추가" />
        <PassiveIosAction kind="markup" label="마크업" />
      </View>
    </TutorialOverlayStageFrame>
  );
}

function CompletionFeedback({
  headingRef,
  onExit,
  onRepeat,
  onShown,
}: {
  readonly headingRef: Ref<View>;
  readonly onExit: () => void;
  readonly onRepeat: () => void;
  readonly onShown: () => void;
}) {
  const insets = useSafeAreaInsets();
  const { height: viewportHeight } = useWindowDimensions();
  const shownRef = useRef(false);

  useEffect(() => {
    if (!shownRef.current) {
      shownRef.current = true;
      onShown();
    }
  }, [onShown]);

  return (
    <View accessibilityViewIsModal style={styles.completeScreen}>
      <StatusBar barStyle="light-content" />
      <CompletionConfettiBurst />
      <ScrollView
        contentContainerStyle={[
          styles.completeScreenContent,
          {
            paddingBottom: Math.max(insets.bottom, nativeLightTokens.spacing.lg),
            paddingTop: Math.max(insets.top + 16, 130 + (viewportHeight - 874) / 2),
          },
        ]}
        showsVerticalScrollIndicator={false}
        style={styles.completeScroll}
      >
        <View style={styles.completeHero}>
          <View
            ref={headingRef}
            accessible
            accessibilityLabel={translateText('발견한 장소를 내 보관함으로. DotoLink 공유 방법 연습을 완료했어요.')}
            accessibilityLiveRegion="polite"
            accessibilityRole="header"
            style={styles.completeCopy}
            testID="share-tutorial-complete"
          >
            <Text style={styles.completeHeadline}>발견한 장소를,{`\n`}내 보관함으로.</Text>
          </View>
          <View style={styles.completeStagePill}>
            <Text style={styles.completeBody}>✓ 공유 연습을 성공적으로 마쳤어요!</Text>
          </View>
        </View>
        <Image
          cssInterop={false}
          accessibilityLabel={translateText('DotoLink 보관함 예시를 담은 아이폰')}
          accessibilityRole="image"
          source={archivePhone}
          resizeMode="contain"
          style={styles.completePhone}
          testID="share-tutorial-archive-phone"
        />
        <View style={styles.completeActions}>
          <PillAction
            accessibilityLabel={translateText('공유 방법 연습 마치기')}
            label="시작하기"
            onPress={onExit}
            inverse
          />
          <Pressable
            cssInterop={false}
            accessibilityLabel={translateText('공유 방법 다시 연습하기')}
            accessibilityRole="button"
            onPress={onRepeat}
            style={({ pressed }) => [
              styles.completeRepeatAction,
              pressed ? styles.exitActionPressed : null,
            ]}
            testID="share-tutorial-repeat-action"
          >
            <Text style={styles.completeRepeatText}>다시 연습하기</Text>
          </Pressable>
        </View>
      </ScrollView>
    </View>
  );
}

function ResultPreviewStage({
  complete,
  headingRef,
  onCompletionShown,
  onExit,
  onRepeat,
  onShare,
  onTargetLayout,
  renderResultPreview,
}: {
  readonly complete: boolean;
  readonly headingRef: Ref<View>;
  readonly onCompletionShown: () => void;
  readonly onExit: () => void;
  readonly onRepeat: () => void;
  readonly onShare: () => void;
  readonly onTargetLayout: () => void;
  readonly renderResultPreview: ShareTutorialResultPreviewRenderer;
}) {
  const insets = useSafeAreaInsets();
  return (
    <Surface style={styles.lightScreen} variant="canvas">
      <View
        accessibilityElementsHidden={complete}
        importantForAccessibility={complete ? 'no-hide-descendants' : 'auto'}
        pointerEvents={complete ? 'none' : 'auto'}
        style={styles.resultStageBase}
        testID="share-tutorial-result-stage-base"
      >
        <StatusBar barStyle="dark-content" />
        <View style={[styles.resultHeader, { paddingTop: Math.max(insets.top + 8, 72) }]}>
          <View
            ref={complete ? undefined : headingRef}
            accessible
            accessibilityRole="header"
            onLayout={complete ? undefined : onTargetLayout}
            style={{ flex: 1 }}
          >
            <Text style={styles.resultTitle}>추출 결과</Text>
            <Text style={styles.resultSubtitle}>연습 · 마음에 드는 장소를 선택해 보세요</Text>
          </View>
          <Pressable
            cssInterop={false}
            accessibilityRole="button"
            accessibilityLabel={translateText('공유 방법 연습 나가기')}
            onPress={onExit}
            style={[styles.exitAction, { marginRight: -4, marginTop: -8 }]}
            testID="share-tutorial-exit-action"
          >
            <Text style={styles.resultClose}>×</Text>
          </Pressable>
        </View>
        <View style={styles.previewContent}>{renderResultPreview({ onShare })}</View>
      </View>
      {complete ? (
        <CompletionFeedback
          headingRef={headingRef}
          onExit={onExit}
          onRepeat={onRepeat}
          onShown={onCompletionShown}
        />
      ) : null}
    </Surface>
  );
}

export interface ShareTutorialScreenProps {
  readonly onExit: () => void;
  readonly renderResultPreview: ShareTutorialResultPreviewRenderer;
  readonly socialBackground?: ShareTutorialSocialBackground;
}

/** Navigation-neutral, memory-only guided rehearsal. The caller owns only preview composition and exit. */
export function ShareTutorialScreen({
  onExit,
  renderResultPreview,
  socialBackground,
}: ShareTutorialScreenProps) {
  const [state, dispatch] = useReducer(reduceShareTutorial, INITIAL_SHARE_TUTORIAL_STATE);
  const { fontScale } = useWindowDimensions();
  const largeText = fontScale >= SHARE_TUTORIAL_LARGE_TEXT_SCALE;
  const stageHeadingRef = useRef<View>(null);
  const focusedStageRef = useRef<ShareTutorialStage | null>(null);

  useEffect(() => {
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      onExit();
      return true;
    });
    return () => subscription.remove();
  }, [onExit]);

  const focusStageHeading = useCallback(() => {
    if (state.stage === 'PRACTICE_COMPLETE' || focusedStageRef.current === state.stage) {
      return;
    }
    if (Platform.OS === 'web') {
      stageHeadingRef.current?.focus();
      return;
    }
    const target = findNodeHandle(stageHeadingRef.current);
    if (target !== null) {
      focusedStageRef.current = state.stage;
      AccessibilityInfo.announceForAccessibility(translateText(STAGE_ANNOUNCEMENT[state.stage]));
      AccessibilityInfo.setAccessibilityFocus(target);
    }
  }, [state.stage]);

  if (state.stage === 'INTRODUCTION') {
    return (
      <IntroductionStage
        headingRef={stageHeadingRef}
        largeText={largeText}
        onExit={onExit}
        onStart={() => dispatch({ type: 'START_PRACTICE' })}
        onTargetLayout={focusStageHeading}
        socialBackground={socialBackground}
      />
    );
  }

  if (state.stage === 'SOCIAL_CONTENT') {
    return (
      <SocialContentStage
        headingRef={stageHeadingRef}
        largeText={largeText}
        onExit={onExit}
        onShare={() => dispatch({ type: 'PRESS_SOCIAL_SHARE' })}
        onTargetLayout={focusStageHeading}
        socialBackground={socialBackground}
      />
    );
  }

  if (state.stage === 'SOURCE_SHARE_SURFACE') {
    return (
      <SourceShareSurfaceStage
        headingRef={stageHeadingRef}
        onExit={onExit}
        onOpenChooser={() => dispatch({ type: 'OPEN_SIMULATED_CHOOSER' })}
        onTargetLayout={focusStageHeading}
        socialBackground={socialBackground}
      />
    );
  }

  if (state.stage === 'SIMULATED_CHOOSER') {
    return (
      <SimulatedChooserStage
        headingRef={stageHeadingRef}
        onExit={onExit}
        onSelectPinPop={() => dispatch({ type: 'SELECT_PINPOP_TARGET' })}
        onTargetLayout={focusStageHeading}
        socialBackground={socialBackground}
      />
    );
  }

  return (
    <ResultPreviewStage
      complete={state.stage === 'PRACTICE_COMPLETE'}
      headingRef={stageHeadingRef}
      onCompletionShown={() => {
        AccessibilityInfo.announceForAccessibility(translateText(STAGE_ANNOUNCEMENT.PRACTICE_COMPLETE));
        if (Platform.OS === 'web') {
          stageHeadingRef.current?.focus();
          return;
        }
        const target = findNodeHandle(stageHeadingRef.current);
        if (target !== null) {
          AccessibilityInfo.setAccessibilityFocus(target);
        }
      }}
      onExit={onExit}
      onRepeat={() => dispatch({ type: 'REPEAT_PRACTICE' })}
      onShare={() => dispatch({ type: 'PRESS_TUTORIAL_SHARE' })}
      onTargetLayout={focusStageHeading}
      renderResultPreview={renderResultPreview}
    />
  );
}
