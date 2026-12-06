import { CheckboxMark } from '../../components/ui/checkbox-mark';
import { ContentImage } from '../../components/ui/content-image';
import {naverMapActionLabel} from '@pinpop/shared';
import type { ClientPlaceRow as PlaceResolutionRowViewModel } from '@pinpop/shared';
import { createElement, useEffect, useRef, useState, type Ref } from 'react';
import {
  AccessibilityInfo,
  ActivityIndicator,
  Image,
  ImageBackground,
  InteractionManager,
  KeyboardAvoidingView,
  Linking,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
  findNodeHandle,
  type ImageBackgroundProps,
  type ImageProps,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import {
  nativeLightTokens,
  nativePlaceCandidateTokens,
  resolveNativeKakaoOtfFamily,
} from '@pinpop/design-system/native';
import { isTikTokPreviewUrl, isYoutubePreviewUrl, parseCanonicalYoutubeVideoUrl, parseCanonicalTikTokPostUrl, isPlaceResolutionSourcePreviewUrl, parseCanonicalInstagramUrl, projectPlaceResolutionHero, type PlaceCandidateResolutionResponse, type ClientPlaceCandidate as PlaceCandidateViewModel } from '@pinpop/shared';

import { Button, Surface, Text } from '../../components/ui';
import { Toast, TransientToast } from '../../components/ui/toast';
import cafeIcon from './assets/category-cafe.png';
import foodIcon from './assets/category-restaurant.png';
import popupIcon from './assets/category-popup.png';
import checkIcon from './assets/check.png';
import heroGradient from './assets/hero-gradient.png';
import loadingIcon from './assets/loading.png';
import mapIcon from './assets/map.png';
import { CandidateV2Icon } from './candidate-v2-icon';
import {
  RESOLUTION_STATE_COPY,
  type NativePlaceResolutionSourceSummary,
  type PlaceCandidateSelectionPresentation,
} from './resolution-model';
import { isConfirmationCandidateRow, type PlaceSelectionState } from './selection-state';
import type { NativeSavedPlaceSaveSnapshot } from './saved-place-save-controller';
import { translateText } from '../../components/ui/localization';
import { displayContent } from './display-content';

// Figma v2 shades not present in the shared, cross-platform candidate palette.
const candidateV2Tokens = { selectedBorder: '#A6E1D4', selectedBadge: '#D2F0E9' } as const;

/**
 * NativeWind's JSX runtime wraps React Native Image components with CssInterop.
 * These bundled PNGs do not consume className, so render them through React's raw
 * createElement path and keep their native source/style contract intact.
 */
function StaticAssetImage(props: ImageProps) {
  return createElement(Image, props);
}

function StaticAssetImageBackground({ children, ...props }: ImageBackgroundProps) {
  return createElement(ImageBackground, props, children);
}

export interface PlaceResolutionSourceSummary extends Omit<
  NativePlaceResolutionSourceSummary,
  'sourcePresentation'
> {
  readonly sourcePresentation?: NativePlaceResolutionSourceSummary['sourcePresentation'];
}

export interface SourceHeroPresentation {
  readonly badge: '인스타 게시물' | '인스타 릴스' | '인스타그램' | 'TikTok 사진' | 'TikTok 영상' | 'YouTube 영상';
  readonly tags: readonly {
    readonly text: string;
    readonly type: 'CATEGORY' | 'REGION' | 'THEME' | 'USE_CASE';
  }[];
  readonly title: string;
}

export function createSourceHeroPresentation(
  summary: PlaceResolutionSourceSummary,
): SourceHeroPresentation {
  const derivedTitle = `${summary.region === null ? '' : `${summary.region}\n`}${summary.category ?? '장소'} · 장소 ${summary.placeCount}곳`;
  const sourceTags = summary.sourcePresentation?.tags ?? [];
  return {
    badge:
      summary.platform === 'YOUTUBE' ? 'YouTube 영상'
      : summary.platform === 'TIKTOK' ? summary.contentType === 'PHOTO' ? 'TikTok 사진' : 'TikTok 영상' : summary.contentType === 'POST'
        ? '인스타 게시물'
        : summary.contentType === 'REEL'
          ? '인스타 릴스'
          : '인스타그램',
    tags:
      sourceTags.length > 0
        ? sourceTags.map((tag) => ({ text: tag.text, type: tag.type }))
        : [
            summary.category === null
              ? null
              : { text: summary.category, type: 'CATEGORY' as const },
            summary.region === null ? null : { text: summary.region, type: 'REGION' as const },
          ].filter((tag): tag is NonNullable<typeof tag> => tag !== null),
    title: summary.sourcePresentation?.title ?? summary.titleExcerpt ?? derivedTitle,
  };
}

function mostFrequentCategory(response: PlaceCandidateResolutionResponse): string | null {
  const counts = new Map<string, number>();
  for (const place of response.places) {
    for (const candidate of place.lookup.candidates) {
      if (candidate.categoryName !== null) {
        counts.set(candidate.categoryName, (counts.get(candidate.categoryName) ?? 0) + 1);
      }
    }
  }
  return [...counts.entries()].sort((left, right) => right[1] - left[1])[0]?.[0] ?? null;
}

export function createPlaceResolutionSourceSummary(
  response: PlaceCandidateResolutionResponse,
): PlaceResolutionSourceSummary {
  const hero = projectPlaceResolutionHero(response);
  return {
    category: mostFrequentCategory(response),
    contentType: response.document?.resolvedContentType ?? null,
    placeCount: response.places.length,
    previewImageUrl: hero.previewImageUrl,
    region: response.collectionContext?.regionText.value ?? null,
    sourceUrl: hero.sourceUrl,
  };
}

export function isVerifiedKakaoPlaceUrl(placeUrl: string): boolean {
  try {
    const parsed = new URL(placeUrl);
    return (
      parsed.protocol === 'https:' &&
      parsed.hostname === 'place.map.kakao.com' &&
      parsed.port.length === 0 &&
      parsed.username.length === 0 &&
      parsed.password.length === 0 &&
      parsed.search.length === 0 &&
      parsed.hash.length === 0 &&
      /^\/[0-9]+\/?$/.test(parsed.pathname)
    );
  } catch {
    return false;
  }
}

function createStyles() {
  return StyleSheet.create({
    actionGrid: {
      flexDirection: 'row',
      flexWrap: 'wrap',
      gap: nativeLightTokens.spacing.sm,
    },
    backdrop: {
      backgroundColor: nativeLightTokens.color.contentPrimary,
      flex: 1,
      justifyContent: 'flex-end',
      opacity: 0.42,
    },
    candidate: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.surface,
      borderColor: nativePlaceCandidateTokens.borderSubtle,
      borderRadius: 20,
      borderWidth: 1,
      flexDirection: 'row',
      gap: 8,
      minHeight: 72,
      overflow: 'hidden',
      paddingHorizontal: 12,
    },
    candidateSelected: {
      backgroundColor: nativePlaceCandidateTokens.accentSoft,
      borderColor: candidateV2Tokens.selectedBorder,
    },
    candidateBody: {
      flex: 1,
      gap: 2,
      minWidth: 0,
    },
    candidateChoice: {
      alignItems: 'center',
      flexDirection: 'row',
      flex: 1,
      gap: 12,
      minHeight: 70,
      minWidth: 0,
    },
    candidateList: {
      gap: 8,
    },
    candidateLink: {
      alignItems: 'center',
      justifyContent: 'center',
      minHeight: 44,
      minWidth: 44,
    },
    closeButton: {
      alignItems: 'center',
      height: 44,
      justifyContent: 'center',
      width: 44,
    },
    closeVisual: {
      alignItems: 'center',
      height: 36,
      justifyContent: 'center',
      width: 36,
    },
    content: {
      alignSelf: 'center',
      maxWidth: 390,
      paddingHorizontal: 20,
      width: '100%',
    },
    failure: {
      flexGrow: 1,
      gap: nativeLightTokens.spacing.xl,
      justifyContent: 'center',
      padding: nativeLightTokens.spacing.xl,
    },
    failureScroll: { flex: 1 },
    failureSurface: { flex: 1 },
    saveFeedback: {
      alignItems: 'center',
      alignSelf: 'center',
      backgroundColor: nativePlaceCandidateTokens.surface,
      borderColor: nativePlaceCandidateTokens.borderSubtle,
      borderRadius: 18,
      borderWidth: 1,
      bottom: 110,
      flexDirection: 'row',
      gap: 10,
      left: 20,
      maxWidth: 350,
      minHeight: 64,
      paddingHorizontal: 14,
      paddingVertical: 12,
      position: 'absolute',
      right: 20,
      shadowColor: nativePlaceCandidateTokens.textPrimary,
      shadowOffset: { height: 8, width: 0 },
      shadowOpacity: 0.08,
      shadowRadius: 12,
    },
    saveFeedbackAction: {
      alignItems: 'center',
      alignSelf: 'flex-start',
      justifyContent: 'center',
      minHeight: 44,
      paddingHorizontal: 12,
    },
    saveFeedbackActionVisual: {
      borderColor: nativeLightTokens.color.focusRing,
      borderRadius: nativeLightTokens.radius.full,
      borderWidth: 1,
      paddingHorizontal: 12,
      paddingVertical: 7,
    },
    handle: {
      alignSelf: 'center',
      backgroundColor: nativeLightTokens.color.borderSubtle,
      borderRadius: nativeLightTokens.radius.full,
      height: 5,
      width: 48,
    },
    header: {
      alignItems: 'center',
      flexDirection: 'row',
      gap: nativeLightTokens.spacing.sm,
      justifyContent: 'space-between',
      minHeight: 52,
    },
    headerTitle: {
      flex: 1,
      textAlign: 'center',
    },
    hero: {
      alignSelf: 'stretch',
      borderRadius: 20,
      minHeight: 196,
      justifyContent: 'space-between',
      overflow: 'hidden',
      padding: 16,
    },
    heroImage: {
      borderRadius: 20,
    },
    heroBadge: {
      alignItems: 'center',
      alignSelf: 'flex-start',
      flexDirection: 'row',
      gap: 4,
    },
    heroBadgeText: {
      color: nativePlaceCandidateTokens.onCta,
    },
    heroCopy: {
      gap: 10,
      width: '100%',
      zIndex: 1,
    },
    heroHeadline: {
      color: nativePlaceCandidateTokens.onCta,
      fontSize: 17,
      fontWeight: '700',
      letterSpacing: -0.17,
      lineHeight: 24,
    },
    heroGroup: {
      alignSelf: 'stretch',
      gap: 20,
      position: 'relative',
    },
    heroFrame: {
      position: 'relative',
      alignSelf: 'stretch',
    },
    heroLinkOverlay: {
      bottom: 0,
      left: 0,
      position: 'absolute',
      top: 0,
      right: 0,
      zIndex: 2,
    },
    heroTags: {
      alignItems: 'center',
      flexDirection: 'row',
      flexWrap: 'wrap',
      gap: 8,
    },
    heroTag: {
      backgroundColor: nativePlaceCandidateTokens.disabledSurface,
      borderRadius: 999,
      paddingHorizontal: 12,
      paddingVertical: 4,
    },
    heroTagCategory: {
      backgroundColor: nativeLightTokens.color.categoryCafeSoft,
    },
    heroTagCategoryText: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontWeight: '700',
    },
    heroTagText: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontWeight: '700',
    },
    heroOverlay: {
      bottom: 0,
      left: 0,
      position: 'absolute',
      right: 0,
      top: 0,
      backgroundColor: 'rgba(0, 0, 0, 0.28)',
      borderRadius: 20,
    },
    heroPreview: {
      bottom: 0,
      left: 0,
      position: 'absolute',
      right: 0,
      top: 0,
      borderRadius: 20,
      // Insets fill the padding box. Percentage sizes instead resolve against
      // the padded content box and leave a strip at the right/bottom on iOS.
    },
    heroPreviewHidden: {
      opacity: 0,
    },
    heroPreviewVisible: {
      opacity: 1,
    },
    heroTop: {
      height: 22,
      zIndex: 1,
    },
    inlineError: {
      backgroundColor: nativeLightTokens.color.errorSurface,
      borderRadius: nativeLightTokens.radius.md,
      padding: nativeLightTokens.spacing.sm,
    },
    input: {
      backgroundColor: nativeLightTokens.color.surface,
      borderColor: nativeLightTokens.color.focusRing,
      borderRadius: nativeLightTokens.radius.md,
      borderWidth: 1,
      color: nativeLightTokens.color.contentPrimary,
      fontSize: nativeLightTokens.typography.body.fontSize,
      fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'),
      lineHeight: nativeLightTokens.typography.body.lineHeight,
      minHeight: 52,
      paddingHorizontal: nativeLightTokens.spacing.lg,
      paddingVertical: nativeLightTokens.spacing.md,
    },
    loading: {
      alignItems: 'center',
      flex: 1,
      gap: nativeLightTokens.spacing.lg,
      justifyContent: 'center',
      padding: nativeLightTokens.spacing.xl,
    },
    loadingCopy: {
      gap: nativeLightTokens.spacing.sm,
      maxWidth: 320,
    },
    row: {
      backgroundColor: nativePlaceCandidateTokens.surface,
      borderColor: nativePlaceCandidateTokens.borderSubtle,
      borderRadius: 20,
      borderWidth: 1,
      gap: 8,
      minHeight: 96,
      paddingHorizontal: 12,
      // RN includes the 1dp border in layout: 2 + 14 + 44 + 8 + 28 = 96.
      paddingVertical: 7,
    },
    rowSelected: {
      backgroundColor: nativePlaceCandidateTokens.accentSoft,
      borderColor: candidateV2Tokens.selectedBorder,
    },
    rowHeader: {
      alignItems: 'center',
      flexDirection: 'row',
      gap: 12,
      minHeight: 44,
    },
    rowHeaderCopy: {
      flex: 1,
      gap: 2,
      minWidth: 0,
    },
    rowHeaderMeta: {
      alignItems: 'center',
      flexDirection: 'row',
      flexWrap: 'wrap',
      justifyContent: 'space-between',
      gap: 8,
      minHeight: 28,
    },
    rowRecoveryGroup: {
      alignItems: 'center',
      flexDirection: 'row',
      gap: 8,
      minHeight: 28,
    },
    rowDirectFind: {
      alignItems: 'flex-start',
      justifyContent: 'center',
      minHeight: 44,
      minWidth: 64,
      marginVertical: -8,
    },
    rowIcon: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.page,
      borderRadius: 14,
      height: 40,
      justifyContent: 'center',
      width: 40,
    },
    rowIconSelected: {
      backgroundColor: nativePlaceCandidateTokens.surface,
    },
    categoryIcon: {
      height: 30,
      width: 30,
    },
    rowTitle: {
      color: nativePlaceCandidateTokens.textPrimary,
      fontSize: 17,
      fontWeight: '700',
      letterSpacing: -0.25,
      lineHeight: 24,
    },
    rowAddress: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontSize: 12,
      fontWeight: '400',
      lineHeight: 18,
    },
    rowMetaText: {
      fontSize: 12,
      fontWeight: '400',
      lineHeight: 18,
    },
    rowStateText: {
      fontSize: 11,
      fontWeight: '400',
      lineHeight: 16,
    },
    readOnlyStatus: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.successSoft,
      borderRadius: nativeLightTokens.radius.full,
      height: 36,
      justifyContent: 'center',
      width: 36,
    },
    rowRetryTarget: {
      alignItems: 'center',
      justifyContent: 'center',
      minHeight: 44,
      minWidth: 67,
      marginVertical: -8,
    },
    rowRetryVisual: {
      backgroundColor: nativePlaceCandidateTokens.accentSoft,
      borderRadius: 9,
      paddingHorizontal: 10,
      paddingVertical: 5,
    },
    rowToggle: {
      alignItems: 'center',
      minHeight: 44,
      minWidth: 44,
      justifyContent: 'center',
    },
    rowToggleVisual: {
      alignItems: 'center',
      height: 22,
      justifyContent: 'center',
      width: 22,
    },
    providerLink: {
      alignItems: 'flex-end',
      marginLeft: 'auto',
      minHeight: 44,
      justifyContent: 'center',
      minWidth: 124,
      marginVertical: -8,
    },
    providerLinkVisual: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.page,
      borderRadius: 9,
      paddingHorizontal: 10,
      paddingVertical: 5,
    },
    providerLinkSelected: {
      backgroundColor: nativePlaceCandidateTokens.surface,
    },
    singleSelectTarget: {
      alignItems: 'center',
      height: 44,
      justifyContent: 'center',
      width: 44,
    },
    singleSelectVisual: {
      alignItems: 'center',
      borderColor: nativePlaceCandidateTokens.border,
      borderRadius: nativeLightTokens.radius.full,
      borderWidth: 1.5,
      height: 22,
      justifyContent: 'center',
      width: 22,
    },
    singleSelectVisualSelected: {
      backgroundColor: nativePlaceCandidateTokens.brand,
      borderColor: nativePlaceCandidateTokens.brand,
    },
    screen: {
      backgroundColor: nativePlaceCandidateTokens.page,
      flex: 1,
    },
    sheet: {
      backgroundColor: nativeLightTokens.color.surface,
      borderTopLeftRadius: nativeLightTokens.radius.lg,
      borderTopRightRadius: nativeLightTokens.radius.lg,
      gap: nativeLightTokens.spacing.lg,
      padding: nativeLightTokens.spacing.lg,
      shadowColor: nativeLightTokens.color.contentPrimary,
      shadowOffset: { height: -8, width: 0 },
      shadowOpacity: 0.18,
      shadowRadius: 18,
    },
    comparisonSheet: {
      backgroundColor: nativePlaceCandidateTokens.surface,
      borderTopLeftRadius: 24,
      borderTopRightRadius: 24,
      maxHeight: '82%',
      overflow: 'hidden',
      paddingTop: 20,
      shadowColor: nativeLightTokens.color.contentPrimary,
      shadowOffset: { height: -8, width: 0 },
      shadowOpacity: 0.18,
      shadowRadius: 18,
    },
    comparisonHandle: {
      alignSelf: 'center',
      backgroundColor: nativePlaceCandidateTokens.border,
      borderRadius: 2,
      height: 4,
      width: 32,
    },
    comparisonContent: {
      gap: 12,
      padding: 20,
      paddingTop: 16,
      paddingBottom: 28,
    },
    comparisonHeader: {
      alignItems: 'center',
      flexDirection: 'row',
      gap: 8,
      justifyContent: 'space-between',
      minHeight: 44,
    },
    comparisonTitle: {
      color: nativePlaceCandidateTokens.textPrimary,
      fontSize: 18,
      fontWeight: '700',
      lineHeight: 24,
    },
    comparisonCaption: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontSize: 12,
      lineHeight: 18,
    },
    comparisonConfirm: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.cta,
      borderRadius: nativeLightTokens.radius.full,
      justifyContent: 'center',
      minHeight: 52,
    },
    comparisonConfirmDisabled: {
      backgroundColor: nativePlaceCandidateTokens.disabledSurface,
    },
    sheetFrame: {
      flex: 1,
      justifyContent: 'flex-end',
    },
    resultHeader: {
      alignItems: 'center',
      flexDirection: 'row',
      justifyContent: 'space-between',
      minHeight: 72,
    },
    resultTitle: {
      flex: 1,
      gap: 4,
    },
    resultHeading: {
      color: nativePlaceCandidateTokens.textPrimary,
      fontSize: 22,
      fontWeight: '700',
      letterSpacing: -0.22,
      lineHeight: 28,
    },
    resultSubtitle: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontSize: 12,
      fontWeight: '400',
      lineHeight: 18,
    },
    sectionHeader: {
      alignItems: 'center',
      flexDirection: 'row',
      gap: 8,
      minHeight: 24,
    },
    sectionTitle: {
      color: nativePlaceCandidateTokens.textPrimary,
      fontSize: 12,
      fontWeight: '700',
      letterSpacing: -0.075,
      lineHeight: 18,
    },
    chipText: {
      fontSize: 12,
      fontWeight: '700',
      lineHeight: 18,
    },
    places: {
      gap: 12,
      width: '100%',
    },
    countChip: {
      flex: 1,
    },
    countText: {
      color: nativePlaceCandidateTokens.cta,
    },
    stateChip: {
      backgroundColor: candidateV2Tokens.selectedBadge,
      borderRadius: 7,
      paddingHorizontal: 8,
      paddingVertical: 3,
    },
    stateChipNeutral: {
      backgroundColor: nativePlaceCandidateTokens.page,
      paddingVertical: 3,
    },
    stateChipWarning: {
      backgroundColor: nativePlaceCandidateTokens.warningSoft,
      paddingVertical: 3,
    },
    stateChipError: {
      backgroundColor: nativePlaceCandidateTokens.errorSoft,
      paddingVertical: 3,
    },
    stateTextSuccess: {
      color: nativePlaceCandidateTokens.cta,
    },
    stateTextNeutral: {
      color: nativePlaceCandidateTokens.textSecondary,
    },
    stateTextWarning: {
      color: nativePlaceCandidateTokens.warningInk,
    },
    stateTextError: {
      color: nativePlaceCandidateTokens.errorInk,
    },
    toolbarSpacer: {
      minWidth: 72,
    },
    stickyBar: {
      backgroundColor: nativePlaceCandidateTokens.page,
      bottom: 0,
      left: 0,
      paddingHorizontal: 20,
      paddingTop: 12,
      position: 'absolute',
      right: 0,
      gap: 8,
    },
    confirmationButton: {
      alignItems: 'center',
      alignSelf: 'center',
      backgroundColor: nativePlaceCandidateTokens.cta,
      borderRadius: nativeLightTokens.radius.full,
      justifyContent: 'center',
      maxWidth: 350,
      minHeight: 52,
      paddingVertical: 8,
      width: '100%',
    },
    confirmationButtonDisabled: {
      backgroundColor: nativePlaceCandidateTokens.disabledSurface,
    },
    confirmationLabel: {
      fontSize: 15,
      fontWeight: '700',
      lineHeight: 24,
    },
    ctaText: {
      color: nativePlaceCandidateTokens.onCta,
    },
    disabledCtaText: {
      color: nativePlaceCandidateTokens.disabledContent,
    },
    directFind: {
      alignItems: 'center',
      alignSelf: 'stretch',
      flexDirection: 'row',
      gap: 5,
      justifyContent: 'center',
      minHeight: 44,
      paddingHorizontal: 10,
    },
    directFindRow: {
      alignItems: 'center',
      justifyContent: 'center',
      minHeight: 44,
      minWidth: 70,
      marginVertical: -8,
    },
    directFindRowVisual: {
      alignItems: 'center',
      backgroundColor: nativePlaceCandidateTokens.page,
      borderRadius: 9,
      justifyContent: 'center',
      minHeight: 28,
      minWidth: 64,
      paddingHorizontal: 10,
    },
    directFindText: {
      color: nativePlaceCandidateTokens.disabledContent,
    },
    saveHelper: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontSize: 12,
      lineHeight: 18,
      textAlign: 'center',
    },
    emptyPanel: {
      alignSelf: 'stretch',
      backgroundColor: nativePlaceCandidateTokens.surface,
      borderRadius: 16,
      gap: 16,
      justifyContent: 'center',
      minHeight: 180,
      paddingHorizontal: 20,
      paddingVertical: 24,
    },
    emptyState: {
      alignItems: 'center',
      gap: 8,
    },
    emptyCopy: {
      color: nativePlaceCandidateTokens.textSecondary,
      fontSize: 13,
      lineHeight: 20,
      maxWidth: 286,
      textAlign: 'center',
    },
    emptyTitle: {
      color: nativePlaceCandidateTokens.textPrimary,
      fontSize: 16,
      fontWeight: '700',
      lineHeight: 24,
      textAlign: 'center',
    },
    feedbackMessage: {
      color: nativePlaceCandidateTokens.textPrimary,
      flex: 1,
      fontSize: 13,
      fontWeight: '700',
      lineHeight: 20,
    },
  });
}

let cachedStyles: ReturnType<typeof createStyles> | null = null;

function screenStyles(): ReturnType<typeof createStyles> {
  cachedStyles ??= createStyles();
  return cachedStyles;
}

export function UrlEntryBottomSheet({
  draft,
  acceptsTikTok = false,
  sharedInput = false,
  sharedNotice = null,
  inlineError,
  onChangeDraft,
  onDismiss,
  onDismissed,
  onSubmit,
  visible,
}: {
  readonly draft: string;
  readonly acceptsTikTok?: boolean;
  readonly sharedInput?: boolean;
  readonly sharedNotice?: { readonly message: string; readonly rejected: boolean } | null;
  readonly inlineError: string | null;
  readonly onChangeDraft: (value: string) => void;
  readonly onDismiss: () => void;
  readonly onDismissed: () => void;
  readonly onSubmit: () => void;
  readonly visible: boolean;
}) {
  const styles = screenStyles();
  const insets = useSafeAreaInsets();
  const copy = acceptsTikTok ? {
    title: '공개 게시물 링크 입력',
    message: 'YouTube 영상, TikTok 영상·사진 또는 Instagram 게시물 링크 하나를 입력해 주세요.',
  } : RESOLUTION_STATE_COPY.URL_ENTRY_MODAL;

  return (
    <Modal
      animationType="slide"
      onDismiss={onDismissed}
      onRequestClose={onDismiss}
      presentationStyle="overFullScreen"
      transparent
      visible={visible}
    >
      <View style={styles.sheetFrame}>
        <View pointerEvents="none" style={StyleSheet.absoluteFill}>
          <View style={styles.backdrop} />
        </View>
        <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : 'height'}>
          <Surface
            accessibilityLabel={translateText(copy.title)}
            accessibilityViewIsModal
            style={[styles.sheet, { paddingBottom: insets.bottom + nativeLightTokens.spacing.lg }]}
          >
            <View style={styles.handle} />
            <View style={styles.header}>
              <View style={styles.toolbarSpacer} />
              <Text accessibilityRole="header" style={styles.headerTitle} textRole="title">
                {copy.title}
              </Text>
              <Button
                accessibilityLabel={translateText('URL 입력 닫기')}
                label="닫기"
                variant="tertiary"
                onPress={onDismiss}
              />
            </View>
            <Text color="contentSecondary">{copy.message}</Text>
            {sharedNotice === null ? null : (
              <View accessible accessibilityLabel={translateText(sharedNotice.message)}
                accessibilityRole={sharedNotice.rejected ? 'alert' : undefined}>
                <Text color={sharedNotice.rejected ? 'errorContent' : 'contentSecondary'}>
                  {sharedNotice.message}
                </Text>
              </View>
            )}
            <TextInput
              accessibilityLabel={translateText(acceptsTikTok ? '공개 게시물 링크' : '공개 Instagram URL')}
              autoCapitalize="none"
              autoCorrect={false}
              autoFocus={!sharedInput}
              keyboardType="url"
              placeholder="https://www.instagram.com/p/..."
              placeholderTextColor={nativeLightTokens.color.contentSecondary}
              returnKeyType="go"
              style={styles.input}
              value={draft}
              onChangeText={onChangeDraft}
              onSubmitEditing={onSubmit}
            />
            {inlineError === null ? null : (
              <View accessibilityRole="alert" style={styles.inlineError}>
                <Text color="errorContent">{inlineError}</Text>
              </View>
            )}
            <Button
              accessibilityLabel={translateText('URL에서 정보 추출하기')}
              label="정보 추출하기"
              size="lg"
              onPress={onSubmit}
            />
          </Surface>
        </KeyboardAvoidingView>
      </View>
    </Modal>
  );
}

export function PlaceResolutionLoadingScreen({ onCancel }: { readonly onCancel: () => void }) {
  const styles = screenStyles();
  const copy = RESOLUTION_STATE_COPY.LOADING;
  return (
    <Surface style={styles.loading} variant="canvas">
      <ActivityIndicator
        accessibilityElementsHidden
        color={nativeLightTokens.color.primary}
        importantForAccessibility="no-hide-descendants"
        size="large"
      />
      <View accessibilityLiveRegion="polite" style={styles.loadingCopy}>
        <Text accessibilityRole="header" style={{ textAlign: 'center' }} textRole="title">
          {copy.title}
        </Text>
        <Text color="contentSecondary" style={{ textAlign: 'center' }}>
          {copy.message}
        </Text>
      </View>
      <Button label="취소" variant="secondary" onPress={onCancel} />
    </Surface>
  );
}

export type SourcePreviewLoadPhase = 'LOADING' | 'LOADED' | 'ERROR';

export interface SourcePreviewLoadState {
  readonly phase: SourcePreviewLoadPhase;
  readonly url: string | null;
}

export type HeroMediaState = 'VALID_PREVIEW' | 'PLACEHOLDER';

export function resolveHeroMediaState(
  previewImageUrl: string | null,
  loadState: SourcePreviewLoadState,
): HeroMediaState {
  return isPlaceResolutionSourcePreviewUrl(previewImageUrl) &&
    loadState.url === previewImageUrl &&
    loadState.phase === 'LOADED'
    ? 'VALID_PREVIEW'
    : 'PLACEHOLDER';
}

export async function openInstagramSourceUrl(sourceUrl: string): Promise<void> {
  if (parseCanonicalInstagramUrl(sourceUrl) === null) {
    return;
  }
  try {
    await Linking.openURL(sourceUrl);
  } catch {
    AccessibilityInfo.announceForAccessibility(translateText('Instagram 원본 게시물을 열 수 없어요'));
  }
}

function SourceSummaryHeroMedia({
  badge,
  previewImageUrl,
  title,
}: {
  readonly badge: SourceHeroPresentation['badge'];
  readonly previewImageUrl: string | null;
  readonly title: string;
}) {
  const styles = screenStyles();
  return (
    <View style={styles.hero}>
      <ContentImage uri={previewImageUrl} label="게시글 썸네일" accessible={false} style={StyleSheet.absoluteFill} />
      <View pointerEvents="none" style={styles.heroOverlay} />
      <View style={styles.heroTop}>
        <View accessible accessibilityLabel={translateText(`출처 유형, ${badge}`)} style={styles.heroBadge}>
          <Text style={[styles.heroBadgeText, { fontSize: 9, lineHeight: 11 }]}>▶</Text>
          <Text style={[styles.rowMetaText, styles.heroBadgeText]}>{badge}</Text>
        </View>
      </View>
      <View style={styles.heroCopy}>
        <Text accessibilityRole="header" color="surface" style={styles.heroHeadline} translate={false}>
          {title}
        </Text>
      </View>
    </View>
  );
}

/**
 * 표시 직전의 hero 제목. 게시글에서 온 제목과 지역·카테고리는 콘텐츠라서 그대로 두고, 제목이 없어
 * 앱이 만든 문구(`createSourceHeroPresentation`의 조합과 같다)는 UI 조각만 번역한다.
 */
function displayedSourceHeroTitle(summary: PlaceResolutionSourceSummary, title: string): string {
  if ((summary.sourcePresentation?.title ?? summary.titleExcerpt) != null) return title;
  return `${summary.region === null ? '' : `${summary.region}\n`}${summary.category ?? translateText('장소')} · ${translateText(`장소 ${summary.placeCount}곳`)}`;
}

export function SourceSummaryHero({ summary }: { readonly summary: PlaceResolutionSourceSummary }) {
  const styles = screenStyles();
  const tiktok = summary.platform === 'TIKTOK';
  const video = summary.platform === 'YOUTUBE' ? parseCanonicalYoutubeVideoUrl(summary.sourceUrl) : null;
  const previewImageUrl = (summary.platform === 'YOUTUBE' ? video !== null && isYoutubePreviewUrl(summary.previewImageUrl, video.videoId)
    : tiktok ? isTikTokPreviewUrl(summary.previewImageUrl) : isPlaceResolutionSourcePreviewUrl(summary.previewImageUrl))
    ? summary.previewImageUrl
    : null;
  const sourceUrl =
    (summary.platform === 'YOUTUBE' ? video : tiktok ? parseCanonicalTikTokPostUrl(summary.sourceUrl) : parseCanonicalInstagramUrl(summary.sourceUrl)) === null ? null : summary.sourceUrl;
  const source = createSourceHeroPresentation(summary);

  return (
    <View style={[styles.heroGroup, { marginBottom: 20 }]}>
      <View style={styles.heroFrame}>
        <SourceSummaryHeroMedia
          key={previewImageUrl ?? 'placeholder'}
          badge={source.badge}
          previewImageUrl={previewImageUrl}
          title={displayedSourceHeroTitle(summary, source.title)}
        />
        {sourceUrl === null ? null : (
          <Pressable
            accessibilityLabel={translateText(video ? 'YouTube 원본 영상 열기' : tiktok ? 'TikTok 원본 게시물 열기' : 'Instagram 원본 게시물 열기')}
            accessibilityRole="link"
            style={styles.heroLinkOverlay}
            onPress={() => {
              if (!tiktok && !video) { void openInstagramSourceUrl(sourceUrl); return; }
              void Linking.openURL(sourceUrl).catch(() => {
                AccessibilityInfo.announceForAccessibility(translateText(video ? 'YouTube 원본 영상을 열 수 없어요' : 'TikTok 원본 게시물을 열 수 없어요'));
              });
            }}
          />
        )}
      </View>
      {source.tags.length === 0 ? null : (
        <View
          accessible
          accessibilityLabel={`${translateText('출처 태그, ')}${source.tags.map((tag) => tag.text).join(', ')}`}
          style={styles.heroTags}
        >
          {source.tags.map((tag, index) => (
            <View
              key={`${index}:${tag.type}:${tag.text}`}
              style={
                tag.type === 'CATEGORY' ? [styles.heroTag, styles.heroTagCategory] : styles.heroTag
              }
            >
              <Text
                style={[
                  styles.chipText,
                  tag.type === 'CATEGORY' ? styles.heroTagCategoryText : styles.heroTagText,
                ]}
                translate={false}
              >
                {tag.text}
              </Text>
            </View>
          ))}
        </View>
      )}
    </View>
  );
}

function rowStateLabel(row: PlaceResolutionRowViewModel, selected: boolean): string {
  if (isConfirmationCandidateRow(row)) return '확인 필요';
  if (row.state === 'SINGLE_CANDIDATE') {
    return '후보 1곳';
  }
  if (selected) {
    return '선택 완료';
  }
  if (row.state === 'NEEDS_CHOICE') {
    return `후보 ${row.candidates.length}곳 · 선택 필요`;
  }
  if (row.state === 'LOOKUP_FAILED') {
    return '조회 실패';
  }
  return '후보 없음';
}

function DirectFindAffordance({
  compact = false,
  onPress,
  label = '직접 찾기',
}: {
  readonly compact?: boolean;
  readonly onPress?: () => void;
  readonly label?: string;
}) {
  const styles = screenStyles();
  return (
    <Pressable
      accessibilityLabel={translateText(label)}
      accessibilityRole="button"
      accessibilityState={{ disabled: onPress === undefined }}
      disabled={onPress === undefined}
      onPress={onPress}
      style={[
        compact ? styles.rowDirectFind : styles.directFind,
        onPress === undefined ? { opacity: 0.5 } : null,
      ]}
    >
      <View style={styles.rowRetryVisual}>
        <Text style={[styles.chipText, styles.countText]}>{label}</Text>
      </View>
    </Pressable>
  );
}

function CandidateChoice({
  candidate,
  captionPlaceName,
  onOpenProviderLink,
  onToggle,
  selected,
}: {
  readonly candidate: PlaceCandidateViewModel;
  readonly captionPlaceName: string;
  readonly onOpenProviderLink: (placeUrl: string) => void;
  readonly onToggle: () => void;
  readonly selected: boolean;
}) {
  const styles = screenStyles();
  return (
    <View style={selected ? [styles.candidate, styles.candidateSelected] : styles.candidate}>
      <Pressable
        accessibilityLabel={`${candidate.providerPlaceName} ${translateText(candidate.provider === 'NAVER' ? naverMapActionLabel(candidate.neutral.mapAction) : 'Kakao 장소 열기')}`}
        accessibilityRole="link"
        style={styles.candidateLink}
        onPress={() => {
          if (candidate.provider === 'KAKAO' || candidate.provider === 'NAVER') onOpenProviderLink(candidate.placeUrl);
        }}
        disabled={candidate.provider !== 'KAKAO' && candidate.provider !== 'NAVER'}
      >
        <CategoryThumbnail categoryName={candidate.categoryName} libraryCategory={'neutral' in candidate ? candidate.neutral.libraryCategory : undefined} selected={selected} />
      </Pressable>
      <Pressable
        accessibilityLabel={`${displayContent(captionPlaceName)} ${translateText('후보')} ${candidate.providerPlaceName}`}
        accessibilityRole="button"
        accessibilityState={{ selected }}
        style={styles.candidateChoice}
        onPress={onToggle}
      >
        <View style={styles.candidateBody}>
          <Text numberOfLines={1} style={styles.rowTitle} translate={false}>
            {candidate.providerPlaceName}
          </Text>
          <Text numberOfLines={1} style={styles.rowAddress} translate={false}>
            {displayContent(candidate.displayAddress)}
          </Text>
          {'safetyWarnings' in candidate && candidate.safetyWarnings.map(warning => <Text key={warning} style={styles.rowAddress}>{warning}</Text>)}
        </View>
        <View style={styles.singleSelectTarget}>
          <CheckboxMark checked={selected} />
        </View>
      </Pressable>
    </View>
  );
}

/** Display-only mapping; never used to select, filter or save a provider candidate. */
export function resolveCandidateIconCategory(
  categoryName: string | null | undefined,
  libraryCategory?: import('@pinpop/shared').NeutralLibraryCategory,
): 'CAFE' | 'FOOD' | 'POPUP' | 'OTHER' {
  const segments = (categoryName ?? '').toLocaleLowerCase().split('>')
    .map(value => value.replace(/[\s,_-]+/g, ''));
  if (libraryCategory === 'CAFE' || segments.some(value => value.includes('카페') ||
      /^(?:커피숍|커피전문점|커피|coffee|coffeeshop|cafe|café)$/.test(value))) return 'CAFE';
  if (libraryCategory === 'FOOD' || segments.some(value =>
      /^(?:음식점|일반음식점|식당|맛집|푸드|레스토랑|restaurant|이자카야|술집|주점|요리주점|한식|한식당|일식|일식당|중식|중식당|중국집|양식|양식당|분식|브런치|브런치식당|뷔페|패밀리레스토랑|돈가스|돈까스|초밥|스시|라멘|우동|국수|고기집|육류고기요리|돼지고기구이|소고기구이|치킨|피자|햄버거|이탈리아음식|프랑스음식|태국음식|베트남음식|해산물요리|생선회|포장마차|호프요리주점|맥주호프|와인|바)$/.test(value))) return 'FOOD';
  return 'OTHER';
}

function CategoryThumbnail({
  categoryName,
  libraryCategory,
  selected = false,
}: {
  readonly categoryName: string | null | undefined;
  readonly libraryCategory?: import('@pinpop/shared').NeutralLibraryCategory;
  readonly selected?: boolean;
}) {
  const styles = screenStyles();
  const category = resolveCandidateIconCategory(categoryName, libraryCategory);
  const source =
    category === 'CAFE'
      ? cafeIcon
      : category === 'FOOD'
        ? foodIcon
        : category === 'POPUP'
          ? popupIcon
          : mapIcon;
  return (
    <View
      accessible={false}
      accessibilityElementsHidden
      importantForAccessibility="no-hide-descendants"
      style={selected ? [styles.rowIcon, styles.rowIconSelected] : styles.rowIcon}
    >
      <StaticAssetImage
        testID={`candidate-category-${category.toLowerCase()}`}
        resizeMode="contain"
        source={source}
        style={category === 'OTHER' ? { height: 20, width: 20 } : styles.categoryIcon}
      />
    </View>
  );
}

export interface PlaceCandidateReadOnlyCardData {
  readonly address: string;
  readonly category: 'CAFE' | 'FOOD';
  readonly name: string;
}

/**
 * Read-only projection of the production result row. It intentionally has no provider link,
 * selection, retry, or commit callback, so tutorial fixtures cannot cross the product boundary.
 */
export function PlaceCandidateReadOnlyCard({
  place,
  presentation = 'extracted',
  selected = false,
}: {
  readonly place: PlaceCandidateReadOnlyCardData;
  readonly presentation?: 'extracted' | 'tutorial-candidate';
  readonly selected?: boolean;
}) {
  const styles = screenStyles();

  if (presentation === 'tutorial-candidate') {
    return (
      <View
        accessible
        accessibilityLabel={`${translateText(place.name)}, ${translateText(place.address)}, ${translateText('후보 1곳')}${selected ? translateText(', 선택됨') : ''}. ${translateText('연습용 예시')}`}
        style={[styles.row, selected && styles.rowSelected]}
      >
        <View style={styles.rowHeader}>
          <CategoryThumbnail
            categoryName={place.category === 'FOOD' ? '음식점' : '카페'}
            selected={selected}
          />
          <View style={styles.rowHeaderCopy}>
            <Text style={styles.rowTitle}>{place.name}</Text>
            <Text style={styles.rowAddress}>{place.address}</Text>
          </View>
          <View style={[styles.singleSelectTarget, { marginRight: 20 }]}>
            <CheckboxMark checked={selected} />
          </View>
        </View>
        <View
          style={styles.rowHeaderMeta}
          accessibilityElementsHidden
          importantForAccessibility="no-hide-descendants"
        >
          <View style={styles.rowRecoveryGroup}>
            <View style={[styles.stateChip, selected ? styles.stateChip : styles.stateChipNeutral]}>
              <Text
                style={[
                  styles.rowStateText,
                  selected ? styles.stateTextSuccess : styles.stateTextNeutral,
                ]}
              >
                후보 1곳
              </Text>
            </View>
            <View style={styles.rowDirectFind}>
              <View style={styles.rowRetryVisual}>
                <Text style={[styles.chipText, styles.countText]}>직접 찾기</Text>
              </View>
            </View>
          </View>
          <View style={styles.providerLink}>
            <View style={[styles.providerLinkVisual, selected && styles.providerLinkSelected]}>
              <Text style={[styles.rowMetaText, styles.stateTextNeutral]}>카카오맵에서 보기</Text>
            </View>
          </View>
        </View>
      </View>
    );
  }

  return (
    <View accessibilityLabel={`${translateText(place.name)}, ${translateText(place.address)}, ${translateText('정보 추출 완료')}`} style={styles.row}>
      <View style={styles.rowHeader}>
        <CategoryThumbnail categoryName={place.category === 'FOOD' ? '음식점' : '카페'} />
        <View style={styles.rowHeaderCopy}>
          <Text numberOfLines={2} style={styles.rowTitle}>
            {place.name}
          </Text>
          <Text color="contentSecondary" numberOfLines={2} style={styles.rowAddress}>
            {place.address}
          </Text>
        </View>
        <View importantForAccessibility="no" style={styles.readOnlyStatus}>
          <StaticAssetImage source={checkIcon} style={{ height: 18, width: 18 }} />
        </View>
      </View>
      <View style={styles.rowHeaderMeta}>
        <View style={styles.stateChip}>
          <Text style={[styles.rowStateText, styles.stateTextSuccess]}>정보 추출 완료</Text>
        </View>
      </View>
    </View>
  );
}

export function PlaceCandidateRowView({
  expanded,
  onExpandedChange,
  onFocusRestored,
  onOpenProviderLink,
  onRetry,
  onDirectFind,
  onToggle,
  restoreFocusOnCollapse = false,
  row,
  selections,
}: {
  readonly expanded: boolean;
  readonly onExpandedChange: (expanded: boolean) => void;
  readonly onFocusRestored?: () => void;
  readonly onOpenProviderLink: (placeUrl: string) => void;
  readonly onRetry?: () => void;
  readonly onDirectFind?: () => void;
  readonly onToggle: (placeContextId: string, candidateId: string) => void;
  readonly restoreFocusOnCollapse?: boolean;
  readonly row: PlaceResolutionRowViewModel;
  readonly selections: PlaceSelectionState;
}) {
  const styles = screenStyles();
  const triggerRef = useRef<View | null>(null);
  const onFocusRestoredRef = useRef(onFocusRestored);
  onFocusRestoredRef.current = onFocusRestored;
  const wasExpandedRef = useRef(expanded);
  useEffect(() => {
    if (
      wasExpandedRef.current &&
      !expanded &&
      restoreFocusOnCollapse &&
      triggerRef.current !== null
    ) {
      const task = InteractionManager.runAfterInteractions(() => {
        if (triggerRef.current !== null) {
          AccessibilityInfo.sendAccessibilityEvent(triggerRef.current, 'focus');
          onFocusRestoredRef.current?.();
        }
      });
      wasExpandedRef.current = expanded;
      return () => task.cancel();
    }
    wasExpandedRef.current = expanded;
    return undefined;
  }, [expanded, restoreFocusOnCollapse]);
  const selectedCandidateId = selections[row.placeContextId];
  const selectedCandidate = row.candidates.find(
    (candidate) => candidate.candidateId === selectedCandidateId,
  );
  const selected = selectedCandidate !== undefined;
  const confirmation = isConfirmationCandidateRow(row);
  const singleCandidate = row.state === 'SINGLE_CANDIDATE' || confirmation ? row.candidates[0] : undefined;
  const displayedCandidate = selectedCandidate ?? singleCandidate;
  const privatePlace = displayedCandidate?.provider === 'USER_CONFIRMED';
  const manual = privatePlace || displayedCandidate?.candidateId.startsWith('ms:') === true;
  const title = displayedCandidate?.providerPlaceName ?? row.captionPlaceName;
  const address =
    displayedCandidate?.displayAddress ??
    row.addressHint ??
    row.candidates[0]?.displayAddress ??
    (row.state === 'LOOKUP_FAILED'
      ? '장소 조회에 실패했어요'
      : row.state === 'UNRESOLVED'
        ? '일치하는 장소를 찾지 못했어요'
        : '주소 정보 없음');
  const stateStyle = confirmation ? [styles.stateChip, styles.stateChipWarning] : selected
    ? styles.stateChip
    : row.state === 'UNRESOLVED' || row.state === 'SINGLE_CANDIDATE'
      ? [styles.stateChip, styles.stateChipNeutral]
      : row.state === 'LOOKUP_FAILED'
        ? [styles.stateChip, styles.stateChipError]
        : [styles.stateChip, styles.stateChipWarning];
  const stateTextStyle = confirmation ? styles.stateTextWarning : selected
    ? styles.stateTextSuccess
    : row.state === 'LOOKUP_FAILED'
      ? styles.stateTextError
      : row.state === 'NEEDS_CHOICE'
        ? styles.stateTextWarning
        : styles.stateTextNeutral;

  return (
    <View
      accessibilityLabel={`${displayContent(row.captionPlaceName)} ${translateText('후보 그룹')}`}
      style={selected ? [styles.row, styles.rowSelected] : styles.row}
    >
      <View style={styles.rowHeader}>
        <CategoryThumbnail
          categoryName={displayedCandidate?.categoryName ?? row.candidates[0]?.categoryName}
          libraryCategory={displayedCandidate && 'neutral' in displayedCandidate ? displayedCandidate.neutral.libraryCategory : undefined}
          selected={selected}
        />
        <View style={styles.rowHeaderCopy}>
          <Text numberOfLines={1} style={styles.rowTitle} translate={false}>
            {displayContent(title)}
          </Text>
          <Text numberOfLines={1} style={styles.rowAddress} translate={false}>
            {displayContent(address)}
          </Text>
          {displayedCandidate && 'safetyWarnings' in displayedCandidate && displayedCandidate.safetyWarnings.filter(warning => !confirmation || warning !== '지역 확인 필요').map(warning => <Text key={warning} style={styles.rowAddress}>{warning}</Text>)}
        </View>
        {row.state === 'NEEDS_CHOICE' && !confirmation ? (
          <Pressable
            accessibilityLabel={`${displayContent(row.captionPlaceName)} ${translateText(selected ? '후보 선택 해제' : '후보 비교하기')}`}
            accessibilityRole="button"
            accessibilityState={{ selected, expanded: selected ? undefined : expanded }}
            ref={triggerRef}
            style={styles.singleSelectTarget}
            onPress={() => {
              if (selectedCandidate) onToggle(row.placeContextId, selectedCandidate.candidateId);
              else onExpandedChange(true);
            }}
          >
            {selected ? <CheckboxMark checked /> : <View style={styles.rowToggleVisual}><CandidateV2Icon name="chevron" /></View>}
          </Pressable>
        ) : singleCandidate === undefined ? null : (
          <Pressable
            accessibilityLabel={`${displayContent(row.captionPlaceName)} ${translateText(selected ? '후보 선택 해제' : '후보 선택')}`}
            accessibilityRole="button"
            accessibilityState={{ selected }}
            style={styles.singleSelectTarget}
            onPress={() => onToggle(row.placeContextId, singleCandidate.candidateId)}
          >
            <CheckboxMark checked={selected} />
          </Pressable>
        )}
      </View>
      <View style={styles.rowHeaderMeta}>
        <View style={styles.rowRecoveryGroup}>
          <View style={stateStyle}>
            <Text style={[styles.rowStateText, stateTextStyle]}>
              {privatePlace ? '직접 등록' : manual ? '직접 선택' : rowStateLabel(row, selected)}
            </Text>
          </View>
          <DirectFindAffordance
            compact
            onPress={onDirectFind}
            label={manual ? '장소 변경' : '직접 찾기'}
          />
        </View>
        {displayedCandidate?.provider === 'KAKAO' || displayedCandidate?.provider === 'NAVER' ? (
          <Pressable
            accessibilityLabel={`${displayedCandidate.providerPlaceName} ${translateText(displayedCandidate.provider === 'NAVER' ? naverMapActionLabel(displayedCandidate.neutral.mapAction) : '카카오맵에서 보기')}`}
            accessibilityRole="link"
            style={styles.providerLink}
            onPress={() => onOpenProviderLink(displayedCandidate.placeUrl)}
          >
            <View
              style={
                selected
                  ? [styles.providerLinkVisual, styles.providerLinkSelected]
                  : styles.providerLinkVisual
              }
            >
              <Text style={[styles.rowMetaText, styles.stateTextNeutral]}>{displayedCandidate.provider === 'NAVER' ? naverMapActionLabel(displayedCandidate.neutral.mapAction) : '카카오맵에서 보기'}</Text>
            </View>
          </Pressable>
        ) : row.state === 'NEEDS_CHOICE' ? (
          <Pressable
            accessibilityLabel={`${displayContent(row.captionPlaceName)} ${translateText('후보 선택')}`}
            accessibilityRole="button"
            style={styles.rowRetryTarget}
            onPress={() => onExpandedChange(true)}
          >
            <View style={styles.rowRetryVisual}>
              <Text style={[styles.chipText, styles.countText]}>후보 선택</Text>
            </View>
          </Pressable>
        ) : row.state === 'LOOKUP_FAILED' && row.retryable && onRetry !== undefined ? (
          <Pressable
            accessibilityLabel={translateText('전체 다시 시도')}
            accessibilityRole="button"
            style={styles.rowRetryTarget}
            onPress={onRetry}
          >
            <View style={styles.rowRetryVisual}>
              <Text style={[styles.chipText, styles.countText]}>다시 시도</Text>
            </View>
          </Pressable>
        ) : null}
      </View>
    </View>
  );
}

interface NativeCandidateComparisonState {
  readonly draftCandidateId: string | null;
  readonly instance: number;
  readonly placeContextId: string;
  readonly principalEpoch: number;
  readonly sessionIdentity: object;
}

function CandidateComparisonSheet({
  draftCandidateId,
  onClose,
  onDirectFind,
  onConfirm,
  onDraft,
  onOpenProviderLink,
  row,
}: {
  readonly draftCandidateId: string | null;
  readonly onClose: () => void;
  readonly onDirectFind?: () => void;
  readonly onConfirm: () => void;
  readonly onDraft: (candidateId: string) => void;
  readonly onOpenProviderLink: (placeUrl: string) => void;
  readonly row: PlaceResolutionRowViewModel;
}) {
  const styles = screenStyles();
  const insets = useSafeAreaInsets();
  const headingRef = useRef<View | null>(null);
  useEffect(() => {
    const task = InteractionManager.runAfterInteractions(() => {
      const target = findNodeHandle(headingRef.current);
      if (target !== null) AccessibilityInfo.setAccessibilityFocus(target);
    });
    return () => task.cancel();
  }, []);
  return (
    <Modal
      accessibilityViewIsModal
      animationType="slide"
      onRequestClose={onClose}
      presentationStyle="overFullScreen"
      transparent
      visible
    >
      <View style={styles.sheetFrame}>
        <Pressable accessible={false} onPress={onClose} style={styles.backdrop} />
        <View
          accessibilityLabel={`${displayContent(row.captionPlaceName)} ${translateText('후보 비교')}`}
          accessibilityViewIsModal
          style={[styles.comparisonSheet, { paddingBottom: Math.max(insets.bottom, 8) }]}
        >
          <View style={styles.comparisonHandle} />
          <ScrollView
            contentContainerStyle={styles.comparisonContent}
            keyboardShouldPersistTaps="handled"
            showsVerticalScrollIndicator={false}
          >
            <View style={styles.comparisonHeader}>
              <View ref={headingRef} accessible accessibilityRole="header" style={{ flex: 1 }}>
                <Text style={styles.comparisonTitle}>정확한 장소를 골라주세요</Text>
              </View>
              <Pressable
                accessibilityLabel={translateText('후보 선택 닫기')}
                accessibilityRole="button"
                hitSlop={4}
                onPress={onClose}
                style={styles.closeButton}
              >
                <View style={styles.closeVisual}>
                  <CandidateV2Icon name="close" />
                </View>
              </Pressable>
            </View>
            <Text style={styles.comparisonCaption}>저장하고자 하는 정확한 장소를 골라 주세요.</Text>
            <View style={styles.candidateList}>
              {row.candidates.map((candidate) => (
                <CandidateChoice
                  candidate={candidate}
                  captionPlaceName={row.captionPlaceName}
                  key={candidate.candidateId}
                  onOpenProviderLink={onOpenProviderLink}
                  onToggle={() => onDraft(candidate.candidateId)}
                  selected={draftCandidateId === candidate.candidateId}
                />
              ))}
            </View>
            <DirectFindAffordance onPress={onDirectFind} />
            <Pressable
              accessibilityRole="button"
              accessibilityState={{ disabled: draftCandidateId === null }}
              disabled={draftCandidateId === null}
              onPress={onConfirm}
              style={
                draftCandidateId === null
                  ? [styles.comparisonConfirm, styles.comparisonConfirmDisabled]
                  : styles.comparisonConfirm
              }
            >
              <Text
                style={
                  draftCandidateId === null
                    ? [styles.confirmationLabel, styles.disabledCtaText]
                    : [styles.confirmationLabel, styles.ctaText]
                }
              >
                이 장소 선택하기
              </Text>
            </Pressable>
          </ScrollView>
        </View>
      </View>
    </Modal>
  );
}

export interface NativeSaveCtaPresentation {
  readonly enabled: boolean;
  readonly label: string;
  readonly useSaveAction: boolean;
}

export function createNativeSaveCtaPresentation(
  savePresentation: NativeSavedPlaceSaveSnapshot,
  canCommit: boolean,
  selected: number,
): NativeSaveCtaPresentation {
  if (savePresentation.phase === 'idle') {
    return {
      enabled: selected > 0 && canCommit,
      label: selected === 0 ? '장소를 선택해주세요' : `${selected}곳 저장하기`,
      useSaveAction: false,
    };
  }
  if (savePresentation.phase === 'saving') {
    return { enabled: false, label: '저장 중…', useSaveAction: false };
  }
  if (savePresentation.phase === 'succeeded') {
    return { enabled: false, label: '저장 완료', useSaveAction: false };
  }
  const actionLabel =
    savePresentation.action === 'compare-again'
      ? '정보 다시 비교'
      : savePresentation.action === 'retry'
        ? '다시 시도'
        : savePresentation.action === 'recheck'
          ? '장소 다시 확인'
          : savePresentation.action === 'login'
            ? '로그인'
            : savePresentation.action === 'policy'
              ? '약관 확인'
              : savePresentation.action === 'confirm' || savePresentation.action === 'reload'
                ? '로그인 상태 확인'
                : savePresentation.buttonLabel;
  if (savePresentation.phase === 'retryable-failed') {
    return {
      enabled: savePresentation.action !== null && !savePresentation.busy,
      label: savePresentation.action === null ? '다시 시도' : actionLabel,
      useSaveAction: true,
    };
  }
  return {
    enabled: savePresentation.action !== null && !savePresentation.busy,
    label: actionLabel,
    useSaveAction: true,
  };
}

function SaveFeedback({
  saveFeedbackRef,
  savePresentation,
}: {
  readonly saveFeedbackRef: Ref<View>;
  readonly savePresentation: NativeSavedPlaceSaveSnapshot;
}) {
  const styles = screenStyles();
  if (savePresentation.phase === 'succeeded') {
    const counts = savePresentation.outcomeCounts;
    if (counts === null || counts.total === 0) return null;
    return (
      <TransientToast
        toastRef={saveFeedbackRef}
        accessibilityHint={savePresentation.message ?? undefined}
        accessibilityLabel={`${counts.total}곳이 저장되었어요. 새 카드 ${counts.created}곳, 출처 추가 ${counts.sourceAttached}곳, 이미 저장됨 ${counts.alreadySaved}곳`}
        message={`${counts.total}곳이 저장되었어요`}
      />
    );
  }
  if (savePresentation.message === null) return null;
  const isError = savePresentation.tone === 'error';
  if (isError)
    return (
      <Toast
        toastRef={saveFeedbackRef}
        message={savePresentation.message}
        tone="error"
      />
    );
  return (
    <View
      ref={saveFeedbackRef}
      accessible
      accessibilityLiveRegion={isError ? 'assertive' : 'polite'}
      accessibilityRole={isError ? 'alert' : 'text'}
      style={styles.saveFeedback}
    >
      <Text style={styles.feedbackMessage}>{savePresentation.message}</Text>
    </View>
  );
}

function ConfirmationBar({
  blockedByModal,
  canCommit,
  onCommit,
  onHeightChange,
  onSaveAction,
  saveFeedbackRef,
  savePresentation,
  selectable,
  selected,
}: {
  readonly blockedByModal: boolean;
  readonly canCommit: boolean;
  readonly onCommit: () => void;
  readonly onHeightChange: (height: number) => void;
  readonly onSaveAction: () => void;
  readonly saveFeedbackRef: Ref<View>;
  readonly savePresentation: NativeSavedPlaceSaveSnapshot;
  readonly selectable: number;
  readonly selected: number;
}) {
  const styles = screenStyles();
  const insets = useSafeAreaInsets();
  const cta = createNativeSaveCtaPresentation(savePresentation, canCommit, selected);
  return (
    <View
      accessibilityElementsHidden={blockedByModal}
      importantForAccessibility={blockedByModal ? 'no-hide-descendants' : 'auto'}
      onLayout={(event) => onHeightChange(event.nativeEvent.layout.height)}
      pointerEvents={blockedByModal ? 'none' : 'auto'}
      style={[styles.stickyBar, { paddingBottom: Math.max(insets.bottom, 24) }]}
      testID="place-selection-confirmation-bar"
    >
      <Pressable
        accessibilityLabel={translateText(`선택 ${selected}곳, 선택 가능 ${selectable}곳, ${cta.label}`)}
        accessibilityRole="button"
        accessibilityState={{
          busy: savePresentation.busy,
          disabled: !cta.enabled,
        }}
        disabled={!cta.enabled}
        style={
          cta.enabled
            ? styles.confirmationButton
            : [styles.confirmationButton, styles.confirmationButtonDisabled]
        }
        onPress={cta.useSaveAction ? onSaveAction : onCommit}
      >
        <View style={{ alignItems: 'center', flexDirection: 'row', gap: 8 }}>
          {savePresentation.phase === 'saving' ? (
            <StaticAssetImage
              accessibilityElementsHidden
              importantForAccessibility="no-hide-descendants"
              source={loadingIcon}
              style={{ height: 18, width: 18 }}
            />
          ) : null}
          <Text
            style={[
              styles.confirmationLabel,
              cta.enabled ? styles.ctaText : styles.disabledCtaText,
            ]}
          >
            {cta.label}
          </Text>
        </View>
      </Pressable>
      <Text style={styles.saveHelper}>선택한 장소만 보관함에 저장돼요</Text>
      <SaveFeedback saveFeedbackRef={saveFeedbackRef} savePresentation={savePresentation} />
    </View>
  );
}

export function PlaceCandidateSelectionScreen({
  headingRef,
  onCommit,
  onDirectFind,
  onOpenProviderLink,
  onOpenUrlModal,
  onRetry,
  onSaveAction,
  onReturnToPrimary,
  onToggle,
  principalEpoch,
  presentation,
  saveFeedbackRef,
  savePresentation,
  selections,
  sessionIdentity,
  summary,
}: {
  readonly headingRef: Ref<View>;
  readonly onCommit: () => void;
  readonly onDirectFind?: (row: PlaceResolutionRowViewModel | null) => void;
  readonly onOpenProviderLink: (placeUrl: string) => void;
  readonly onOpenUrlModal: () => void;
  readonly onRetry: () => void;
  readonly onSaveAction: () => void;
  readonly onReturnToPrimary: () => void;
  readonly onToggle: (placeContextId: string, candidateId: string) => void;
  readonly principalEpoch: number;
  readonly presentation: PlaceCandidateSelectionPresentation;
  readonly saveFeedbackRef: Ref<View>;
  readonly savePresentation: NativeSavedPlaceSaveSnapshot;
  readonly selections: PlaceSelectionState;
  readonly sessionIdentity: object;
  readonly summary: PlaceResolutionSourceSummary;
}) {
  const styles = screenStyles();
  const insets = useSafeAreaInsets();
  const [confirmationBarHeight, setConfirmationBarHeight] = useState(
    82 + Math.max(insets.bottom, 24),
  );
  const comparisonInstanceRef = useRef(0);
  const comparisonFocusRestoreRef = useRef<NativeCandidateComparisonState | null>(null);
  const [comparison, setComparison] = useState<NativeCandidateComparisonState | null>(null);
  const showBar =
    (presentation.view.state === 'READY' || presentation.view.state === 'PARTIAL') &&
    presentation.counts.selectable > 0;
  const canRetry = presentation.actions.includes('RETRY');
  const selectionLocked =
    savePresentation.selectionFrozen === true ||
    savePresentation.busy ||
    savePresentation.phase === 'succeeded' ||
    savePresentation.phase === 'terminal-failed';
  const comparisonRow = (() => {
    if (
      comparison === null ||
      selectionLocked ||
      comparison.principalEpoch !== principalEpoch ||
      comparison.sessionIdentity !== sessionIdentity
    ) {
      return null;
    }
    const row =
      presentation.view.rows.find(
        ({ placeContextId }) => placeContextId === comparison.placeContextId,
      ) ?? null;
    if (
      row?.state !== 'NEEDS_CHOICE' ||
      (comparison.draftCandidateId !== null &&
        !row.candidates.some(({ candidateId }) => candidateId === comparison.draftCandidateId))
    ) {
      return null;
    }
    return row;
  })();
  useEffect(() => {
    if (comparison === null) return;
    if (comparisonRow === null) {
      comparisonFocusRestoreRef.current = null;
      setComparison(null);
    }
  }, [comparison, comparisonRow]);
  const closeComparison = (restoreFocus: boolean) => {
    comparisonFocusRestoreRef.current =
      restoreFocus &&
      comparison !== null &&
      comparisonRow !== null &&
      comparison.principalEpoch === principalEpoch &&
      comparison.sessionIdentity === sessionIdentity
        ? comparison
        : null;
    setComparison(null);
  };
  if (presentation.view.state === 'FAILED') {
    return (
      <PlaceResolutionFailureScreen
        canRetry={presentation.actions.includes('RETRY')}
        headingRef={headingRef}
        message={RESOLUTION_STATE_COPY.FAILED.message}
        onOpenUrlModal={onOpenUrlModal}
        onRetry={onRetry}
        onReturnToPrimary={onReturnToPrimary}
      />
    );
  }
  const contentBottom = showBar
    ? confirmationBarHeight + nativeLightTokens.spacing.xl
    : nativeLightTokens.spacing.xxl;
  const subtitle = '링크가 자동으로 정리되었어요';

  return (
    <Surface style={styles.screen} variant="canvas">
      <View
        accessibilityElementsHidden={comparison !== null}
        importantForAccessibility={comparison !== null ? 'no-hide-descendants' : 'auto'}
        pointerEvents={comparison !== null ? 'none' : 'auto'}
        style={styles.screen}
      >
        <View style={[styles.content, styles.resultHeader]}>
          <View ref={headingRef} accessible accessibilityRole="header" style={styles.resultTitle}>
            <Text style={styles.resultHeading}>추출 결과</Text>
            <Text color="contentSecondary" style={styles.resultSubtitle}>
              {subtitle}
            </Text>
          </View>
          <Pressable
            accessibilityLabel={translateText('추출 결과 닫기')}
            accessibilityRole="button"
            style={styles.closeButton}
            onPress={onReturnToPrimary}
          >
            <View style={styles.closeVisual}>
              <CandidateV2Icon name="close" />
            </View>
          </Pressable>
        </View>
        <ScrollView
          contentContainerStyle={[styles.content, { paddingBottom: contentBottom, paddingTop: 8 }]}
          showsVerticalScrollIndicator={false}
        >
          <SourceSummaryHero summary={summary} />
          {presentation.view.countMismatch === null ? null : (
            <View accessibilityRole="alert" style={styles.inlineError}>
              <Text color="errorContent">
                게시물 표기 {presentation.view.countMismatch.declared}곳 중 현재{' '}
                {presentation.view.countMismatch.extracted}곳을 확인했어요.
              </Text>
            </View>
          )}
          <View
            accessibilityElementsHidden={selectionLocked || comparison !== null}
            importantForAccessibility={
              selectionLocked || comparison !== null ? 'no-hide-descendants' : 'auto'
            }
            pointerEvents={selectionLocked || comparison !== null ? 'none' : 'auto'}
            style={styles.places}
          >
            <View style={styles.sectionHeader}>
              <Text style={styles.sectionTitle}>추출된 장소</Text>
              <View style={styles.countChip}>
                <Text style={[styles.chipText, styles.countText]}>
                  {presentation.view.rows.length}
                </Text>
              </View>
              <Text style={[styles.rowMetaText, styles.stateTextNeutral]}>
                {presentation.counts.selected}곳 선택
              </Text>
            </View>
            {presentation.view.state === 'NO_PLACES' && presentation.view.rows.length === 0 ? (
              <View style={styles.emptyPanel}>
                <View style={styles.emptyState}>
                  <Text accessibilityRole="header" style={styles.emptyTitle}>
                    일치하는 장소를 찾지 못했어요
                  </Text>
                  <Text style={styles.emptyCopy}>
                    이번 처리에서는 장소 후보를 만들지 못했어요. 게시물에 장소가 없다는 뜻은
                    아니에요.
                  </Text>
                </View>
                <DirectFindAffordance
                  onPress={onDirectFind ? () => onDirectFind(null) : undefined}
                />
              </View>
            ) : (
              presentation.view.rows.map((row) => (
                <PlaceCandidateRowView
                  expanded={comparison?.placeContextId === row.placeContextId}
                  key={row.placeContextId}
                  row={row}
                  onDirectFind={onDirectFind ? () => onDirectFind(row) : undefined}
                  selections={selections}
                  restoreFocusOnCollapse={
                    comparisonFocusRestoreRef.current?.placeContextId === row.placeContextId &&
                    comparisonFocusRestoreRef.current.principalEpoch === principalEpoch &&
                    comparisonFocusRestoreRef.current.sessionIdentity === sessionIdentity
                  }
                  onExpandedChange={(open) => {
                    if (!open || row.state !== 'NEEDS_CHOICE' || selectionLocked) {
                      closeComparison(open === false);
                      return;
                    }
                    comparisonFocusRestoreRef.current = null;
                    const instance = comparisonInstanceRef.current + 1;
                    comparisonInstanceRef.current = instance;
                    setComparison({
                      draftCandidateId: selections[row.placeContextId] ?? null,
                      instance,
                      placeContextId: row.placeContextId,
                      principalEpoch,
                      sessionIdentity,
                    });
                  }}
                  onFocusRestored={() => {
                    if (comparisonFocusRestoreRef.current?.placeContextId === row.placeContextId) {
                      comparisonFocusRestoreRef.current = null;
                    }
                  }}
                  onOpenProviderLink={onOpenProviderLink}
                  onRetry={canRetry ? onRetry : undefined}
                  onToggle={onToggle}
                />
              ))
            )}
          </View>
        </ScrollView>
        {showBar ? (
          <ConfirmationBar
            blockedByModal={comparison !== null}
            canCommit={presentation.canCommit}
            onHeightChange={setConfirmationBarHeight}
            onSaveAction={onSaveAction}
            saveFeedbackRef={saveFeedbackRef}
            savePresentation={savePresentation}
            selectable={presentation.counts.selectable}
            selected={presentation.counts.selected}
            onCommit={onCommit}
          />
        ) : null}
      </View>
      {comparison !== null && !selectionLocked && comparisonRow?.state === 'NEEDS_CHOICE' ? (
        <CandidateComparisonSheet
          draftCandidateId={comparison.draftCandidateId}
          onClose={() => closeComparison(true)}
          onConfirm={() => {
            const candidateId = comparison.draftCandidateId;
            if (
              !selectionLocked &&
              candidateId !== null &&
              comparison.sessionIdentity === sessionIdentity &&
              comparisonRow.candidates.some((candidate) => candidate.candidateId === candidateId)
            ) {
              if (selections[comparison.placeContextId] !== candidateId) {
                onToggle(comparison.placeContextId, candidateId);
              }
              closeComparison(true);
            }
          }}
          onDraft={(draftCandidateId) =>
            setComparison((current) =>
              current === null || current.instance !== comparison.instance
                ? current
                : { ...current, draftCandidateId },
            )
          }
          onOpenProviderLink={onOpenProviderLink}
          row={comparisonRow}
          onDirectFind={
            onDirectFind
              ? () => {
                  closeComparison(false);
                  onDirectFind(comparisonRow);
                }
              : undefined
          }
        />
      ) : null}
    </Surface>
  );
}

export function PlaceResolutionFailureScreen({
  canRetry,
  headingRef,
  message,
  onOpenUrlModal,
  onDirectFind,
  onRetry,
  onReturnToPrimary,
}: {
  readonly canRetry: boolean;
  readonly headingRef: Ref<View>;
  readonly message: string;
  readonly onOpenUrlModal: () => void;
  readonly onDirectFind?: () => void;
  readonly onRetry: () => void;
  readonly onReturnToPrimary: () => void;
}) {
  const styles = screenStyles();
  const copy = RESOLUTION_STATE_COPY.FAILED;
  return (
    <Surface style={styles.failureSurface} variant="canvas">
      <ScrollView
        contentContainerStyle={styles.failure}
        showsVerticalScrollIndicator={false}
        style={styles.failureScroll}
      >
        <View ref={headingRef} accessible accessibilityRole="header">
          <Text textRole="title">{copy.title}</Text>
        </View>
        <View accessibilityRole="alert" style={styles.inlineError}>
          <Text color="errorContent">{message}</Text>
        </View>
        <View style={styles.actionGrid}>
          {onDirectFind ? <Button label="직접 찾기" onPress={onDirectFind} /> : null}
          {canRetry ? <Button label="다시 시도" onPress={onRetry} /> : null}
          <Button label="새 URL 입력" variant="secondary" onPress={onOpenUrlModal} />
          <Button label="이전 화면" variant="tertiary" onPress={onReturnToPrimary} />
        </View>
      </ScrollView>
    </Surface>
  );
}
