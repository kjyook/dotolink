import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  AccessibilityInfo,
  Linking,
  Platform,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
} from 'react-native';
import { nativeLightTokens, resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import {
  warningDisplayKey,
  type ExtractionPreviewResponse,
  type PlaceCandidate,
  type PlaceCandidateField,
  type StageOutcome,
} from '@pinpop/shared';

import { Button, Surface, Text } from '../../components/ui';
import { useNativeAuth } from '../auth';
import type { NativeDevFixtureOption } from './dev-fixture-options';
import type { NativeDevFixtureId } from './dev-fixtures';
import type { PreviewEntryRejectionReason, PreviewEntrySnapshot } from './preview-entry-contract';
import {
  CANDIDATE_LIMIT_NOTICE,
  PUBLIC_PROCESSING_NOTICE,
  createPreviewPresentation,
  createStagePresentation,
  diagnosticMessage,
} from './preview-model';
import {
  PreviewTransportError,
  isAbortError,
  requestExtractionPreview,
  resolveNativePreviewEndpoint,
  type PreviewRequestCoordinator,
} from './preview-request';
import { translateText } from '../../components/ui/localization';

const IS_NATIVE_DEVELOPMENT = typeof __DEV__ !== 'undefined' && __DEV__;
const NATIVE_API_BASE_URL = process.env.EXPO_PUBLIC_PINPOP_API_BASE_URL;
const NATIVE_PREVIEW_ENDPOINT = resolveNativePreviewEndpoint(
  NATIVE_API_BASE_URL,
);

const SOURCE_LINK_ERROR_MESSAGE = '원본 링크를 열지 못했습니다. 잠시 후 다시 시도해 주세요.';
export const SHARED_URL_ACCEPTED_MESSAGE =
  '공유한 URL을 불러왔습니다. 내용을 확인한 뒤 장소 후보 보기를 선택하세요.';
export const SHARED_URL_REJECTED_TITLE = '공유한 URL을 사용할 수 없습니다';

const SHARED_URL_REJECTED_MESSAGES: Readonly<Record<PreviewEntryRejectionReason, string>> = {
  CLEAR_FAILED:
    '공유한 내용을 안전하게 정리하지 못했습니다. 앱을 다시 열거나 HTTPS URL을 직접 입력해 주세요.',
  EMPTY_PAYLOAD:
    '공유한 내용을 전달받지 못했습니다. 다시 공유하거나 HTTPS URL을 직접 입력해 주세요.',
  INVALID_URL: '유효한 HTTPS URL을 확인하지 못했습니다. URL을 직접 입력해 주세요.',
  MULTIPLE_URLS: 'URL은 한 번에 하나만 공유할 수 있습니다. HTTPS URL을 직접 입력해 주세요.',
  NO_URL_FOUND: '공유한 내용에서 URL을 찾지 못했습니다. HTTPS URL을 직접 입력해 주세요.',
  PAYLOAD_TOO_LARGE: '공유한 텍스트가 너무 깁니다. HTTPS URL을 직접 입력해 주세요.',
  READ_FAILED: '공유한 내용을 읽지 못했습니다. 다시 공유하거나 URL을 직접 입력해 주세요.',
  UNSUPPORTED_PAYLOAD: '지원하지 않는 공유 형식입니다. HTTPS URL 하나를 직접 입력해 주세요.',
};

export function sharedUrlRejectedMessage(reason: PreviewEntryRejectionReason): string {
  return SHARED_URL_REJECTED_MESSAGES[reason];
}

const CANDIDATE_FIELDS: readonly Readonly<{
  key: 'placeName' | 'address' | 'businessHours' | 'description';
  label: string;
}>[] = [
  { key: 'placeName', label: '장소명' },
  { key: 'address', label: '주소' },
  { key: 'businessHours', label: '영업시간' },
  { key: 'description', label: '설명' },
];

const styles = StyleSheet.create({
  actionRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
  },
  badge: {
    alignSelf: 'flex-start',
    backgroundColor: nativeLightTokens.color.canvas,
    borderRadius: nativeLightTokens.radius.full,
    paddingHorizontal: nativeLightTokens.spacing.md,
    paddingVertical: nativeLightTokens.spacing.xs,
  },
  candidate: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.md,
    padding: nativeLightTokens.spacing.lg,
  },
  candidateHeader: {
    alignItems: 'flex-start',
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'space-between',
    rowGap: nativeLightTokens.spacing.sm,
  },
  caption: {
    backgroundColor: nativeLightTokens.color.canvas,
    borderRadius: nativeLightTokens.radius.md,
    marginTop: nativeLightTokens.spacing.md,
    padding: nativeLightTokens.spacing.md,
  },
  content: {
    gap: nativeLightTokens.spacing.lg,
    padding: nativeLightTokens.spacing.lg,
    paddingBottom: nativeLightTokens.spacing.xxl,
  },
  error: {
    backgroundColor: nativeLightTokens.color.errorSurface,
    borderRadius: nativeLightTokens.radius.md,
    padding: nativeLightTokens.spacing.md,
  },
  evidence: {
    backgroundColor: nativeLightTokens.color.canvas,
    borderRadius: nativeLightTokens.radius.sm,
    marginTop: nativeLightTokens.spacing.sm,
    padding: nativeLightTokens.spacing.md,
  },
  field: {
    borderTopColor: nativeLightTokens.color.borderSubtle,
    borderTopWidth: 1,
    paddingTop: nativeLightTokens.spacing.md,
  },
  fixtureGrid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.sm,
  },
  form: {
    gap: nativeLightTokens.spacing.md,
  },
  header: {
    gap: nativeLightTokens.spacing.sm,
  },
  input: {
    backgroundColor: nativeLightTokens.color.surface,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.md,
    borderWidth: 1,
    color: nativeLightTokens.color.contentPrimary,
    fontFamily: resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400'),
    fontSize: 16,
    minHeight: 52,
    paddingHorizontal: nativeLightTokens.spacing.lg,
    paddingVertical: nativeLightTokens.spacing.md,
  },
  limitNotice: {
    backgroundColor: nativeLightTokens.color.successSurface,
    borderRadius: nativeLightTokens.radius.md,
    padding: nativeLightTokens.spacing.md,
  },
  notice: {
    backgroundColor: nativeLightTokens.color.successSurface,
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.md,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.sm,
    padding: nativeLightTokens.spacing.md,
  },
  panel: {
    borderColor: nativeLightTokens.color.borderSubtle,
    borderRadius: nativeLightTokens.radius.lg,
    borderWidth: 1,
    gap: nativeLightTokens.spacing.md,
    padding: nativeLightTokens.spacing.lg,
  },
  result: {
    gap: nativeLightTokens.spacing.md,
  },
  routeGrid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: nativeLightTokens.spacing.lg,
  },
  routeItem: {
    flexGrow: 1,
    minWidth: 130,
  },
  screen: {
    backgroundColor: nativeLightTokens.color.canvas,
    flex: 1,
  },
  stageGrid: {
    gap: nativeLightTokens.spacing.sm,
  },
  warning: {
    color: nativeLightTokens.color.errorContent,
    marginTop: nativeLightTokens.spacing.sm,
  },
});

function StageCard({
  label,
  outcome,
}: {
  readonly label: string;
  readonly outcome: StageOutcome<string>;
}) {
  const presentation = createStagePresentation(outcome);

  return (
    <Surface style={styles.panel}>
      <View style={styles.candidateHeader}>
        <Text textRole="label">{label}</Text>
        <View style={styles.badge}>
          <Text color="focusRing" textRole="caption">
            {presentation.status}
          </Text>
        </View>
      </View>
      {presentation.reason === null ? null : (
        <Text color="contentSecondary" textRole="body">
          {presentation.reason}
        </Text>
      )}
      {presentation.warnings.map((warning) => (
        <Text key={warning} color="errorContent" textRole="caption">
          {warning}
        </Text>
      ))}
    </Surface>
  );
}

function CandidateField({
  field,
  label,
}: {
  readonly field: PlaceCandidateField;
  readonly label: string;
}) {
  return (
    <View style={styles.field}>
      <Text color="contentSecondary" textRole="caption">
        {label}
      </Text>
      {field.value === null ? (
        <Text color="contentSecondary" textRole="body">
          표시할 근거가 없어 비워 두었습니다.
        </Text>
      ) : (
        <>
          <Text selectable textRole="body" translate={false}>
            {field.value}
          </Text>
          {field.evidence === null ? null : (
            <View style={styles.evidence}>
              <Text selectable color="contentSecondary" textRole="caption" translate={false}>
                {translateText('Caption 근거: “')}{field.evidence.quote}”
              </Text>
            </View>
          )}
        </>
      )}
      {field.warningCodes.map((warning) => (
        <Text key={warning} color="errorContent" style={styles.warning} textRole="caption">
          {diagnosticMessage(warningDisplayKey(warning))}
        </Text>
      ))}
    </View>
  );
}

function CandidateCard({
  candidate,
  index,
}: {
  readonly candidate: PlaceCandidate;
  readonly index: number;
}) {
  return (
    <Surface style={styles.candidate}>
      <View style={styles.candidateHeader}>
        <View>
          <Text color="focusRing" textRole="caption">
            검증되지 않은 초안
          </Text>
          <Text textRole="title">장소 후보 {index + 1}</Text>
        </View>
        <View style={styles.badge}>
          <Text color="contentSecondary" textRole="caption">
            {candidate.candidateId}
          </Text>
        </View>
      </View>
      {CANDIDATE_FIELDS.map(({ key, label }) => (
        <CandidateField key={key} field={candidate[key]} label={label} />
      ))}
    </Surface>
  );
}

function ResponseDetails({ response }: { readonly response: ExtractionPreviewResponse }) {
  const caption = response.document?.caption ?? null;

  return (
    <>
      <Surface style={styles.panel}>
        <View style={styles.routeGrid}>
          <View style={styles.routeItem}>
            <Text color="contentSecondary" textRole="caption">
              입력 경로
            </Text>
            <Text textRole="label">{response.input.inputRouteKind}</Text>
          </View>
          <View style={styles.routeItem}>
            <Text color="contentSecondary" textRole="caption">
              획득된 콘텐츠 유형
            </Text>
            <Text textRole="label">{response.document?.resolvedContentType ?? '확인 전'}</Text>
          </View>
        </View>
      </Surface>

      <View accessibilityLabel={translateText('처리 단계 상태')} style={styles.stageGrid}>
        <StageCard label="획득" outcome={response.acquisition} />
        <StageCard label="정리" outcome={response.cleanup} />
        <StageCard label="추출" outcome={response.extraction} />
      </View>

      <Surface style={styles.panel}>
        <View style={styles.candidateHeader}>
          <Text textRole="title">원본 Caption</Text>
          <View style={styles.badge}>
            <Text color="contentSecondary" textRole="caption">
              {caption?.status ?? 'NOT_COLLECTED'}
            </Text>
          </View>
        </View>
        {caption?.text == null ? (
          <Text color="contentSecondary" textRole="body">
            Caption을 표시할 수 없습니다.
          </Text>
        ) : (
          <View style={styles.caption}>
            <Text selectable textRole="body" translate={false}>
              {caption.text}
            </Text>
          </View>
        )}
      </Surface>

      {response.warningCodes.map((warning) => (
        <Surface key={warning} style={styles.panel}>
          <Text textRole="body">{diagnosticMessage(warningDisplayKey(warning))}</Text>
        </Surface>
      ))}

      {response.places.map((candidate, index) => (
        <CandidateCard
          key={`${response.requestId}:${candidate.candidateId}`}
          candidate={candidate}
          index={index}
        />
      ))}
    </>
  );
}

export interface UrlPreviewScreenProps {
  readonly initialSnapshot: PreviewEntrySnapshot;
  readonly onClose: () => void;
  readonly onManualInteraction: () => void;
  readonly requestCoordinator: PreviewRequestCoordinator;
}

export function UrlPreviewScreen({
  initialSnapshot,
  onClose,
  onManualInteraction,
  requestCoordinator,
}: UrlPreviewScreenProps) {
  const auth = useNativeAuth();
  const inputRef = useRef<TextInput>(null);
  const resultRef = useRef<View>(null);
  const [rawUrl, setRawUrl] = useState(() =>
    initialSnapshot.kind === 'ACCEPTED_URL' ? initialSnapshot.url : '',
  );
  const [shareState, setShareState] = useState<
    'MANUAL_EMPTY' | 'ACCEPTED_URL' | 'REJECTED' | 'MANUAL_DRAFT'
  >(initialSnapshot.kind);
  const [isShareDerivedFlow] = useState(() => initialSnapshot.kind !== 'MANUAL_EMPTY');
  const [localState, setLocalState] = useState<'EMPTY' | 'LOADING' | 'SOURCE_FAILED'>('EMPTY');
  const [response, setResponse] = useState<ExtractionPreviewResponse | null>(null);
  const [transportErrorKey, setTransportErrorKey] = useState<string | null>(null);
  const [transportRetryable, setTransportRetryable] = useState(false);
  const [fixtureId, setFixtureId] = useState<'live' | NativeDevFixtureId>('live');
  const [devFixtureOptions, setDevFixtureOptions] = useState<readonly NativeDevFixtureOption[]>([]);
  const [sourceLinkError, setSourceLinkError] = useState(false);

  const presentation = useMemo(
    () => createPreviewPresentation(localState, response, transportErrorKey, transportRetryable),
    [localState, response, transportErrorKey, transportRetryable],
  );

  useEffect(() => {
    let active = true;
    void (IS_NATIVE_DEVELOPMENT
      ? import('./dev-fixture-options')
          .then(({ NATIVE_DEV_FIXTURE_OPTIONS }) => {
            if (active) {
              setDevFixtureOptions(NATIVE_DEV_FIXTURE_OPTIONS);
            }
          })
          .catch(() => {
            if (active) {
              setDevFixtureOptions([]);
            }
          })
      : Promise.resolve());

    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (presentation.state === 'EMPTY') {
      return;
    }

    AccessibilityInfo.announceForAccessibility(
      `${translateText(presentation.title)}. ${translateText(presentation.message)}`,
    );

    if (presentation.state !== 'LOADING' && resultRef.current != null) {
      AccessibilityInfo.sendAccessibilityEvent(resultRef.current, 'focus');
    }
  }, [presentation.message, presentation.state, presentation.title]);

  useEffect(() => {
    if (sourceLinkError) {
      AccessibilityInfo.announceForAccessibility(translateText(SOURCE_LINK_ERROR_MESSAGE));
    }
  }, [sourceLinkError]);

  useEffect(() => {
    // PP-63 R28/R33: share outcome은 announcement만 담당하고 focus 위치를 계약하지 않는다.
    // 새 화면 진입이므로 focus는 platform 기본 위치에서 시작하고, screen reader 사용자가
    // 상단의 제출 전 공개 처리 안내부터 순서대로 읽을 수 있게 둔다.
    if (initialSnapshot.kind === 'ACCEPTED_URL') {
      AccessibilityInfo.announceForAccessibility(translateText(SHARED_URL_ACCEPTED_MESSAGE));
      return;
    }

    if (initialSnapshot.kind === 'REJECTED') {
      const message = sharedUrlRejectedMessage(initialSnapshot.reason);
      AccessibilityInfo.announceForAccessibility(
        `${translateText(SHARED_URL_REJECTED_TITLE)}. ${translateText(message)}`,
      );
    }
  }, [initialSnapshot]);

  const clearPreview = useCallback(() => {
    requestCoordinator.invalidate();
    setRawUrl('');
    setResponse(null);
    setTransportErrorKey(null);
    setTransportRetryable(false);
    setLocalState('EMPTY');
    setSourceLinkError(false);
  }, [requestCoordinator]);

  const submit = useCallback(
    async (submittedUrl: string) => {
      if (submittedUrl.trim().length === 0) {
        return;
      }

      const lease = requestCoordinator.begin();
      const principalEpoch = auth.currentSavedPlacePrincipalEpoch();
      setResponse(null);
      setTransportErrorKey(null);
      setTransportRetryable(false);
      setLocalState('LOADING');
      setSourceLinkError(false);

      try {
        const canLoadDevelopmentFixture =
          IS_NATIVE_DEVELOPMENT && !isShareDerivedFlow && fixtureId !== 'live';

        if (NATIVE_PREVIEW_ENDPOINT === null && !canLoadDevelopmentFixture) {
          setTransportErrorKey('MISSING_CONFIGURATION');
          setTransportRetryable(false);
          setLocalState('SOURCE_FAILED');
          return;
        }

        const nextResponse = canLoadDevelopmentFixture
          ? await import('./dev-fixtures').then(({ loadNativeDevFixture }) =>
              loadNativeDevFixture(fixtureId, lease.signal),
            )
          : await requestExtractionPreview(
              submittedUrl,
              lease.signal,
              fetch,
              NATIVE_API_BASE_URL,
              auth.currentAccessToken(),
            );

        const requestIsCurrent = requestCoordinator.canCommit(lease.token);
        if (auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearPreview();
          return;
        }
        if (!requestIsCurrent) {
          return;
        }
        setResponse(nextResponse);
        setRawUrl('');
        setLocalState('EMPTY');
      } catch (error) {
        const requestIsCurrent = requestCoordinator.canCommit(lease.token);
        if (auth.currentSavedPlacePrincipalEpoch() !== principalEpoch) {
          if (requestIsCurrent) clearPreview();
          return;
        }
        if (isAbortError(error) || !requestIsCurrent) {
          return;
        }
        setResponse(null);
        setTransportErrorKey(
          error instanceof PreviewTransportError ? error.displayKey : 'UNKNOWN_DIAGNOSTIC',
        );
        setTransportRetryable(error instanceof PreviewTransportError ? error.retryable : true);
        setLocalState('SOURCE_FAILED');
      }
    },
    [auth, clearPreview, fixtureId, isShareDerivedFlow, requestCoordinator],
  );

  const handleSubmit = useCallback(() => {
    if (rawUrl.trim().length === 0) {
      return;
    }
    onManualInteraction();
    setShareState('MANUAL_DRAFT');
    void submit(rawUrl);
  }, [onManualInteraction, rawUrl, submit]);

  const handleRetry = useCallback(() => {
    const retryUrl = response?.input.normalizedUrl ?? rawUrl;
    if (retryUrl == null) {
      return;
    }
    onManualInteraction();
    void submit(retryUrl);
  }, [onManualInteraction, rawUrl, response, submit]);

  const handleClose = useCallback(() => {
    onClose();
  }, [onClose]);

  const handleChangeText = useCallback(
    (nextValue: string) => {
      onManualInteraction();
      if (
        (shareState === 'ACCEPTED_URL' && nextValue !== rawUrl) ||
        ((shareState === 'MANUAL_EMPTY' || shareState === 'REJECTED') && nextValue.length > 0)
      ) {
        setShareState('MANUAL_DRAFT');
      }
      setRawUrl(nextValue);
    },
    [onManualInteraction, rawUrl, shareState],
  );

  const handleChangeUrl = useCallback(() => {
    onManualInteraction();
    setShareState('MANUAL_DRAFT');
    clearPreview();
  }, [clearPreview, onManualInteraction]);

  const handleOpenSource = useCallback(async () => {
    const sourceUrl = response?.input.normalizedUrl;
    if (sourceUrl == null) {
      return;
    }

    setSourceLinkError(false);
    try {
      await Linking.openURL(sourceUrl);
    } catch {
      setSourceLinkError(true);
    }
  }, [response]);

  const actions = new Set(presentation.actions);
  const isLoading = presentation.state === 'LOADING';
  const terminal = presentation.state !== 'EMPTY' && presentation.state !== 'LOADING';
  const livePreviewUnavailable =
    (isShareDerivedFlow || fixtureId === 'live') && NATIVE_PREVIEW_ENDPOINT === null;
  const rejectedMessage =
    initialSnapshot.kind === 'REJECTED' ? sharedUrlRejectedMessage(initialSnapshot.reason) : null;

  return (
    <ScrollView
      keyboardShouldPersistTaps="handled"
      style={styles.screen}
      contentContainerStyle={styles.content}
    >
      <View style={styles.header}>
        <Text color="focusRing" textRole="caption">
          PINPOP URL PREVIEW
        </Text>
        <Text accessibilityRole="header" textRole="title">
          Instagram 장소 후보 Preview
        </Text>
      </View>

      <Surface
        accessible
        accessibilityLabel={`${translateText('제출 전 공개 처리 안내')}. ${translateText(PUBLIC_PROCESSING_NOTICE)}`}
        style={styles.notice}
      >
        <Text textRole="label">제출 전 공개 처리 안내</Text>
        <Text color="contentSecondary" textRole="body">
          {PUBLIC_PROCESSING_NOTICE}
        </Text>
      </Surface>

      <View style={styles.form}>
        {shareState === 'ACCEPTED_URL' ? (
          <Surface
            accessible
            accessibilityLabel={translateText(SHARED_URL_ACCEPTED_MESSAGE)}
            accessibilityRole="summary"
            style={styles.notice}
          >
            <Text textRole="body">{SHARED_URL_ACCEPTED_MESSAGE}</Text>
          </Surface>
        ) : null}

        {shareState === 'REJECTED' && rejectedMessage !== null ? (
          <View
            accessible
            accessibilityLabel={`${translateText(SHARED_URL_REJECTED_TITLE)}. ${translateText(rejectedMessage)}`}
            accessibilityRole="alert"
            style={styles.error}
          >
            <Text color="errorContent" textRole="label">
              {SHARED_URL_REJECTED_TITLE}
            </Text>
            <Text color="errorContent" textRole="body">
              {rejectedMessage}
            </Text>
          </View>
        ) : null}

        <Text nativeID="url-preview-input-label" textRole="label">
          공개 Instagram 게시물 또는 릴스 URL
        </Text>
        <TextInput
          ref={inputRef}
          accessibilityLabelledBy="url-preview-input-label"
          autoCapitalize="none"
          autoCorrect={false}
          inputMode="url"
          keyboardType="url"
          placeholder="https://www.instagram.com/reel/..."
          placeholderTextColor={nativeLightTokens.color.contentSecondary}
          style={styles.input}
          value={rawUrl}
          onChangeText={handleChangeText}
          onSubmitEditing={handleSubmit}
        />

        {IS_NATIVE_DEVELOPMENT && !isShareDerivedFlow ? (
          <>
            <Text color="contentSecondary" textRole="caption">
              개발 전용 offline fixture
            </Text>
            <View style={styles.fixtureGrid}>
              <Button
                accessibilityHint="실제 API의 provider default-off 상태를 확인합니다."
                accessibilityState={{ selected: fixtureId === 'live' }}
                label="실제 API"
                variant={fixtureId === 'live' ? 'primary' : 'secondary'}
                onPress={() => setFixtureId('live')}
              />
              {devFixtureOptions.map((option) => (
                <Button
                  key={option.id}
                  accessibilityState={{ selected: fixtureId === option.id }}
                  label={option.label}
                  variant={fixtureId === option.id ? 'primary' : 'secondary'}
                  onPress={() => setFixtureId(option.id)}
                />
              ))}
            </View>
          </>
        ) : null}

        {livePreviewUnavailable ? (
          <View
            accessible
            accessibilityLabel={translateText('URL Preview 비활성화. 안전한 처리를 위한 설정이 준비되지 않았습니다.')}
            style={styles.error}
          >
            <Text color="errorContent" textRole="body">
              안전한 처리를 위한 설정이 준비되지 않았습니다.
            </Text>
          </View>
        ) : null}

        <View style={styles.actionRow}>
          <Button
            accessibilityHint={translateText(
              livePreviewUnavailable
                ? 'API 설정이 없어 URL Preview를 요청할 수 없습니다.'
                : isLoading
                  ? '현재 요청을 중단하고 입력한 공개 URL로 새 Preview를 요청합니다.'
                  : '입력한 공개 URL의 장소 후보 Preview를 요청합니다.',
            )}
            disabled={rawUrl.trim().length === 0 || livePreviewUnavailable}
            label={isLoading ? '새 URL로 다시 요청' : '장소 후보 보기'}
            size="lg"
            onPress={handleSubmit}
          />
          <Button label="닫기" size="lg" variant="tertiary" onPress={handleClose} />
        </View>
      </View>

      <Surface
        ref={resultRef}
        accessible
        accessibilityLiveRegion="polite"
        accessibilityRole="summary"
        style={[styles.panel, styles.result]}
      >
        <Text accessibilityRole="header" textRole="title">
          {presentation.title}
        </Text>
        <Text color="contentSecondary" textRole="body">
          {presentation.message}
        </Text>
        {transportErrorKey === null ? null : (
          <View style={styles.error}>
            <Text color="errorContent" textRole="body">
              {diagnosticMessage(transportErrorKey)}
            </Text>
          </View>
        )}
        {presentation.limitReached ? (
          <View style={styles.limitNotice}>
            <Text textRole="body">{CANDIDATE_LIMIT_NOTICE}</Text>
          </View>
        ) : null}
      </Surface>

      {response === null ? null : <ResponseDetails response={response} />}

      {sourceLinkError ? (
        <View
          accessible
          accessibilityRole="alert"
          accessibilityLabel={translateText(SOURCE_LINK_ERROR_MESSAGE)}
          style={styles.error}
        >
          <Text color="errorContent" textRole="body">
            {SOURCE_LINK_ERROR_MESSAGE}
          </Text>
        </View>
      ) : null}

      {terminal ? (
        <View
          accessibilityLabel={translateText('Preview 동작')}
          accessibilityRole="toolbar"
          style={styles.actionRow}
        >
          {actions.has('RETRY') ? <Button label="다시 시도" onPress={handleRetry} /> : null}
          {actions.has('CHANGE_URL') ? (
            <Button label="URL 바꾸기" variant="secondary" onPress={handleChangeUrl} />
          ) : null}
          {actions.has('OPEN_SOURCE') && response !== null ? (
            <Button
              accessibilityHint={translateText('검증된 정규화 URL을 운영체제 브라우저에서 엽니다.')}
              label="원본 열기"
              variant="secondary"
              onPress={() => void handleOpenSource()}
            />
          ) : null}
          <Button label="닫기" variant="tertiary" onPress={handleClose} />
        </View>
      ) : null}
    </ScrollView>
  );
}
