import { Image } from 'expo-image';
import { useState, type ReactNode } from 'react';
import {
  KeyboardAvoidingView,
  Modal,
  Platform,
  Pressable,
  ScrollView,
  StyleSheet,
  TextInput,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { Text } from '../../../components/ui';
import { PET_QUESTION_MAX_CODE_POINTS } from '../intent/pet-intent-contract';
import type { PetQuota } from '@pinpop/shared/pet-companion';

import { PET_PRICE } from '../model/pet-ai';
import { PET_AI_OFFER_LABEL, PET_CHIPS, PET_CLIFF_TEXT, PET_HELP_TEXT, type PetChip } from '../model/pet-chips';
import type { PetHandlerOutcome, PetPlaceRow } from '../model/pet-handlers';
import { PET_SIZE_LABEL, type PetPreferences, type PetSize } from '../model/pet-preferences';
import { PET_SPRITES, type PetPose } from './pet-assets';
import { PetAcornBalanceCard, PetAskedQuestion, PetTwoButtons } from './pet-ai-parts';
import { PetIcon, type PetIconName } from './pet-icons';
import { PET_COLORS, PET_MIN_TOUCH } from './pet-theme';

export type PetTalkState =
  | Readonly<{ phase: 'idle' }>
  | Readonly<{ phase: 'thinking'; question: string }>
  | Readonly<{ phase: 'cliff'; question: string }>
  | Readonly<{ phase: 'result'; question: string; trace: string; outcome: PetHandlerOutcome }>
  // `squirrel-pet-ai-questions` R11: the paid step. Nothing is charged before `ai-confirm`'s primary button.
  | Readonly<{ phase: 'ai-checking'; question: string }>
  | Readonly<{ phase: 'ai-confirm'; question: string; quota: PetQuota }>
  | Readonly<{ phase: 'ai-insufficient'; question: string; balance: number }>
  /**
   * R5: sent but the result is unknown, or an earlier question is still being answered (`in-progress`); the same
   * requestId is kept for "다시 확인".
   */
  | Readonly<{ phase: 'ai-unknown'; question: string; reason?: 'unknown' | 'in-progress' }>;

/** Paid-step inputs from the host. Absent or `offer: false` keeps the free sheet exactly as before. */
export type PetTalkAi = Readonly<{
  /** R1: show "AI에게 물어보기" under the cliff answer. */
  offer: boolean;
  /** Figma 03 balance card; null until the quota read answers. */
  quota: PetQuota | null;
  onOffer: (question: string) => void;
  onConfirm: () => void;
  onCancel: () => void;
  onCollect: () => void;
  onRecheck: () => void;
  /** `pet-ai-gemini-notice` R1/R3: the confirm sheet's privacy policy link. */
  onOpenPrivacy: () => void;
  privacyUnavailable: boolean;
}>;

export const PET_INSUFFICIENT_TITLE = '도토리가 조금 더 필요해요.';
export const PET_COLLECT_LABEL = '퀘스트에서 도토리 모으기';
export const PET_REFUND_NOTE = '못 알아들으면 도토리를 돌려드려요';
// `pet-ai-gemini-notice` R1: tapping the primary button is the explicit permission for each question.
export const PET_AI_PROVIDER_NOTE = `‘${PET_PRICE}개 쓰고 찾기’를 누르면 질문 문장이 AI 해석을 위해 Google Gemini로 전송돼요. 기기 위치·계정 정보는 보내지 않아요.`;
export const PET_PRIVACY_LINK_LABEL = '개인정보 처리방침';
export const PET_PRIVACY_UNAVAILABLE = '지금은 처리방침을 열 수 없어요. 잠시 뒤 다시 눌러 주세요.';

const SHEET_PET_SIZE = 92;

/** Figma `Import / Bottom sheet`: white sheet, 22pt title, 13pt lead, one full-width CTA, pet resting on top. */
function SheetFrame({ visible, title, subtitle, pose, reducedMotion, onClose, footer, children, testID }: Readonly<{
  visible: boolean;
  title: string;
  subtitle: string | null;
  pose: PetPose;
  reducedMotion: boolean;
  onClose: () => void;
  footer: ReactNode;
  children: ReactNode;
  testID: string;
}>) {
  const insets = useSafeAreaInsets();
  return (
    <Modal visible={visible} transparent animationType="slide" onRequestClose={onClose} statusBarTranslucent>
      <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : undefined} style={styles.modalRoot}>
        <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel="닫기" style={styles.scrim} onPress={onClose} />
        <View testID={testID} accessibilityViewIsModal style={[styles.sheet, { paddingBottom: insets.bottom + 24 }]}>
          <View pointerEvents="none" style={styles.sheetPet}>
            <View style={styles.sheetPetShadow} />
            <Image source={PET_SPRITES[reducedMotion ? 'idle' : pose]} autoplay={!reducedMotion} contentFit="contain" accessible={false} style={styles.sheetPetImage} />
          </View>
          <View style={styles.handle} />
          <View style={styles.heading}>
            <View style={styles.titleRow}>
              <Text textRole="title" style={styles.title} accessibilityRole="header" numberOfLines={2}>{title}</Text>
              <Pressable cssInterop={false} accessibilityRole="button" accessibilityLabel="닫기" onPress={onClose} style={styles.close}>
                <PetIcon name="close-ink" size={22} />
              </Pressable>
            </View>
            {subtitle ? <Text textRole="body" style={styles.subtitle} accessibilityLiveRegion="polite">{subtitle}</Text> : null}
          </View>
          {children}
          {footer}
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}

function PrimaryButton({ label, onPress, disabled = false, testID }: Readonly<{ label: string; onPress: () => void; disabled?: boolean; testID?: string }>) {
  return (
    <Pressable cssInterop={false} testID={testID} accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ disabled }} disabled={disabled} onPress={onPress}
      style={({ pressed }) => [styles.primary, pressed && styles.pressed, disabled && styles.disabled]}>
      <Text textRole="label" style={styles.primaryLabel}>{label}</Text>
    </Pressable>
  );
}

function TextLink({ label, onPress }: Readonly<{ label: string; onPress: () => void }>) {
  return (
    <Pressable cssInterop={false} accessibilityRole="button" onPress={onPress} style={({ pressed }) => [styles.link, pressed && styles.pressed]}>
      <Text textRole="label" style={styles.linkLabel}>{label}</Text>
    </Pressable>
  );
}

/** Figma `Import / Place row / selected`. */
function PlaceRows({ rows }: Readonly<{ rows: readonly PetPlaceRow[] }>) {
  return (
    <View style={styles.rows}>
      {rows.map((row) => (
        <View key={row.cardId} style={styles.placeRow} accessible accessibilityLabel={`${row.displayName}, ${row.detail}`}>
          <View style={styles.pin}><PetIcon name="pin-action" size={18} /></View>
          <View style={styles.placeCopy}>
            <Text textRole="label" style={styles.placeName} numberOfLines={1}>{row.displayName}</Text>
            <Text textRole="caption" style={styles.placeMeta} numberOfLines={1}>
              {[row.detail, row.address].filter(Boolean).join(' · ')}
            </Text>
          </View>
          <View style={styles.selected}><PetIcon name="check-white" size={15} /></View>
        </View>
      ))}
    </View>
  );
}

function TraceBox({ lines }: Readonly<{ lines: readonly (string | null | undefined)[] }>) {
  const shown = lines.filter((line): line is string => typeof line === 'string' && line.length > 0);
  if (shown.length === 0) return null;
  return (
    <View style={styles.trace}>
      {shown.map((line) => <Text key={line} textRole="caption" style={styles.traceText}>{line}</Text>)}
    </View>
  );
}

function actionLabel(action: 'map' | 'archive' | 'share-guide'): string {
  return action === 'map' ? '지도에서 보기' : action === 'archive' ? '보관함에서 보기' : '공유 설정 안내 보기';
}

export function PetTalkSheet({
  visible,
  state,
  showTrace,
  reducedMotion = false,
  onClose,
  onSubmit,
  onChip,
  onSchedule,
  onBrowse,
  onAction,
  onAskAgain,
  ai,
}: Readonly<{
  visible: boolean;
  state: PetTalkState;
  ai?: PetTalkAi;
  showTrace: boolean;
  reducedMotion?: boolean;
  onClose: () => void;
  onSubmit: (text: string) => void;
  onChip: (chip: PetChip) => void;
  onSchedule: (rows: readonly PetPlaceRow[]) => void;
  onBrowse: (target: 'archive' | 'map') => void;
  onAction: (action: 'map' | 'archive' | 'share-guide') => void;
  onAskAgain?: () => void;
}>) {
  const [draft, setDraft] = useState('');
  if (ai && (state.phase === 'ai-confirm' || state.phase === 'ai-insufficient' || state.phase === 'ai-unknown')) {
    // Called as a function, not mounted as a component: every phase must share this one SheetFrame Modal. Swapping
    // Modal instances while one is presented can leave an invisible iOS modal that swallows every touch.
    return renderPetAiSheet({ visible, state, ai, reducedMotion, onClose });
  }
  const busy = state.phase === 'thinking' || state.phase === 'ai-checking';
  const submit = () => {
    if (busy || draft.trim().length === 0) return;
    onSubmit(draft);
    setDraft('');
  };

  if (state.phase === 'result') {
    const { outcome } = state;
    const places = outcome.kind === 'places' ? outcome : null;
    // "왜 골랐는지" belongs to the judgement trace and hides with it (R12).
    const subtitle = outcome.kind === 'places' ? ((showTrace ? outcome.why : null) ?? outcome.title)
      : outcome.kind === 'visits' ? `${outcome.title} · ${outcome.summary}`
        : outcome.kind === 'help' ? PET_HELP_TEXT
          : outcome.kind === 'message' || outcome.kind === 'error' ? outcome.text
            : null;
    const messageAction = outcome.kind === 'message' ? outcome.action : null;
    const footer = places
      ? <PrimaryButton label="일정에 담기" onPress={() => onSchedule(places.places)} />
      : messageAction
        ? <PrimaryButton label={actionLabel(messageAction)} onPress={() => onAction(messageAction)} />
        : <PrimaryButton label="다른 거 물어보기" onPress={() => onAskAgain?.()} />;
    return (
      <SheetFrame visible={visible} title={state.question} subtitle={subtitle} pose="excited" reducedMotion={reducedMotion} onClose={onClose} footer={footer} testID="pet-talk-sheet">
        <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent}>
          {places ? <PlaceRows rows={places.places} /> : null}
          {outcome.kind === 'visits' ? <PlaceRows rows={outcome.visits} /> : null}
          {showTrace ? <TraceBox lines={[state.trace]} /> : null}
          <View style={styles.links}>
            {places?.browse ? <TextLink label={places.browse === 'map' ? '지도에서 보기' : '보관함에서 보기'} onPress={() => onBrowse(places.browse!)} /> : null}
            {places || outcome.kind === 'visits' || messageAction ? <TextLink label="다른 거 물어보기" onPress={() => onAskAgain?.()} /> : null}
          </View>
        </ScrollView>
      </SheetFrame>
    );
  }

  const busyPaid = state.phase === 'ai-checking';
  const subtitle = state.phase === 'thinking' || busyPaid ? '찾아보는 중…'
    : state.phase === 'cliff' ? PET_CLIFF_TEXT
      : '묻고 싶은 걸 고르거나 그냥 적어 주세요.';
  const question = state.phase === 'idle' ? null : state.question;
  return (
    <SheetFrame
      visible={visible}
      title="다람쥐한테 말 걸기"
      subtitle={subtitle}
      pose="thinking"
      reducedMotion={reducedMotion}
      onClose={onClose}
      testID="pet-talk-sheet"
      footer={<PrimaryButton testID="pet-talk-send" label="물어보기" disabled={busy || draft.trim().length === 0} onPress={submit} />}
    >
      <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent} keyboardShouldPersistTaps="handled">
        {question !== null ? <Text textRole="caption" style={styles.question}>{`“${question}”`}</Text> : null}
        {ai?.quota && state.phase === 'idle' ? <PetAcornBalanceCard mode="balance" balance={ai.quota.balance} used={ai.quota.used} testID="pet-acorn-balance" /> : null}
        {(state.phase === 'cliff' || busyPaid) && ai?.offer ? (
          <Pressable cssInterop={false}
            testID="pet-ai-offer"
            accessibilityRole="button"
            accessibilityState={{ disabled: busyPaid }}
            disabled={busyPaid}
            onPress={() => onAiOffer(ai, question)}
            style={({ pressed }) => [styles.offer, pressed && styles.pressed, busyPaid && styles.disabled]}
          >
            <Text textRole="label" style={styles.offerLabel}>{PET_AI_OFFER_LABEL}</Text>
          </Pressable>
        ) : null}
        <View style={styles.chips}>
          {PET_CHIPS.map((chip) => (
            <Pressable cssInterop={false}
              key={chip.id}
              testID={`pet-chip-${chip.id}`}
              accessibilityRole="button"
              disabled={busy}
              hitSlop={{ top: 5, bottom: 5 }}
              onPress={() => onChip(chip)}
              style={({ pressed }) => [styles.chip, pressed && styles.pressed, busy && styles.disabled]}
            >
              <Text textRole="caption" style={styles.chipLabel}>{chip.label}</Text>
            </Pressable>
          ))}
        </View>
        <TextInput
          testID="pet-talk-input"
          accessibilityLabel="다람쥐에게 할 말"
          value={draft}
          onChangeText={setDraft}
          maxLength={PET_QUESTION_MAX_CODE_POINTS}
          placeholder="예) 성수 카페 찾아줘"
          placeholderTextColor={PET_COLORS.tertiary}
          returnKeyType="send"
          onSubmitEditing={submit}
          editable={!busy}
          style={styles.input}
        />
      </ScrollView>
    </SheetFrame>
  );
}

function onAiOffer(ai: PetTalkAi, question: string | null) {
  if (question !== null) ai.onOffer(question);
}

/**
 * Figma 04 confirm, the acorn-short sheet and the unknown-result sheet (`squirrel-pet-ai-questions` R5/R11). Returns
 * the same `SheetFrame` element type as every other talk phase so React keeps one Modal across phase changes.
 */
function renderPetAiSheet({ visible, state, ai, reducedMotion, onClose }: Readonly<{
  visible: boolean;
  state: Extract<PetTalkState, { phase: 'ai-confirm' | 'ai-insufficient' | 'ai-unknown' }>;
  ai: PetTalkAi;
  reducedMotion: boolean;
  onClose: () => void;
}>) {
  if (state.phase === 'ai-confirm') {
    return (
      <SheetFrame visible={visible} title={`도토리 ${PET_PRICE}개 쓸까요?`} subtitle="이건 혼자 못 찾겠어요. 더 찾아보려면 도토리가 필요해요."
        pose="acorn" reducedMotion={reducedMotion} onClose={ai.onCancel} testID="pet-ai-confirm-sheet"
        footer={<PetTwoButtons secondary="괜찮아요" primary={`${PET_PRICE}개 쓰고 찾기`} onSecondary={ai.onCancel} onPrimary={ai.onConfirm} primaryTestID="pet-ai-confirm" />}>
        <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent}>
          <PetAskedQuestion question={state.question} />
          <PetAcornBalanceCard mode="after" balance={state.quota.balance} used={state.quota.used} testID="pet-acorn-after" />
          <Text textRole="caption" style={styles.note}>{PET_REFUND_NOTE}</Text>
          <Text textRole="caption" style={styles.note} testID="pet-ai-provider-note">{PET_AI_PROVIDER_NOTE}</Text>
          <Pressable cssInterop={false} testID="pet-ai-privacy-link" accessibilityRole="link" accessibilityLabel="개인정보 처리방침 열기"
            onPress={ai.onOpenPrivacy} style={({ pressed }) => [styles.link, styles.privacyLink, pressed && styles.pressed]}>
            <Text textRole="label" style={styles.linkLabel}>{PET_PRIVACY_LINK_LABEL}</Text>
          </Pressable>
          {ai.privacyUnavailable ? (
            <Text textRole="caption" style={styles.note} testID="pet-ai-privacy-error" accessibilityLiveRegion="polite">{PET_PRIVACY_UNAVAILABLE}</Text>
          ) : null}
        </ScrollView>
      </SheetFrame>
    );
  }
  if (state.phase === 'ai-insufficient') {
    return (
      <SheetFrame visible={visible} title={PET_INSUFFICIENT_TITLE} subtitle={`지금 도토리가 ${state.balance}개 있어요. 퀘스트를 하면 도토리를 모을 수 있어요.`}
        pose="thinking" reducedMotion={reducedMotion} onClose={onClose} testID="pet-ai-insufficient-sheet"
        footer={<PetTwoButtons secondary="괜찮아요" primary={PET_COLLECT_LABEL} onSecondary={onClose} onPrimary={ai.onCollect} primaryTestID="pet-ai-collect" />}>
        <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent}>
          <PetAskedQuestion question={state.question} />
        </ScrollView>
      </SheetFrame>
    );
  }
  return (
    <SheetFrame visible={visible}
      title={state.reason === 'in-progress' ? '아직 찾는 중이에요' : '결과를 아직 받지 못했어요'}
      subtitle={state.reason === 'in-progress'
        ? '앞의 질문을 찾고 있어요. 잠시 뒤 다시 확인해 주세요. 같은 질문은 두 번 빠지지 않아요.'
        : '인터넷 연결을 확인하고 다시 확인해 주세요. 같은 질문은 두 번 빠지지 않아요.'}
      pose="thinking" reducedMotion={reducedMotion} onClose={onClose} testID="pet-ai-unknown-sheet"
      footer={<PrimaryButton testID="pet-ai-recheck" label="다시 확인" onPress={ai.onRecheck} />}>
      <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent}>
        <PetAskedQuestion question={state.question} />
      </ScrollView>
    </SheetFrame>
  );
}

/** Figma 09 settings row: 40pt soft icon tile, 15pt title, 12pt description, chevron. */
function SettingRow({ icon, title, description, onPress, testID, checked }: Readonly<{
  icon: PetIconName;
  title: string;
  description: string;
  onPress: () => void;
  testID: string;
  checked?: boolean;
}>) {
  return (
    <Pressable cssInterop={false}
      testID={testID}
      accessibilityRole={checked === undefined ? 'button' : 'switch'}
      accessibilityState={checked === undefined ? undefined : { checked }}
      accessibilityLabel={`${title}. ${description}`}
      onPress={onPress}
      style={({ pressed }) => [styles.settingRow, pressed && styles.pressed]}
    >
      <View style={styles.settingIcon}><PetIcon name={icon} size={21} /></View>
      <View style={styles.placeCopy}>
        <Text textRole="label" style={styles.settingTitle}>{title}</Text>
        <Text textRole="caption" style={styles.settingDescription}>{description}</Text>
      </View>
      <PetIcon name="chevron-right-setting" size={14} />
    </Pressable>
  );
}

const NEXT_SIZE: Readonly<Record<PetSize, PetSize>> = { small: 'medium', medium: 'large', large: 'small' };

/** Pet settings (Figma 09). */
export function PetSettingsSheet({
  visible,
  preferences,
  persistFailed,
  reducedMotion = false,
  onClose,
  onHide,
  onResetPosition,
  onSize,
  onTrace,
  onRest,
}: Readonly<{
  visible: boolean;
  preferences: PetPreferences;
  persistFailed: boolean;
  reducedMotion?: boolean;
  onClose: () => void;
  onHide: () => void;
  onResetPosition: () => void;
  onSize: (size: PetSize) => void;
  onTrace: (show: boolean) => void;
  onRest: () => void;
}>) {
  return (
    <SheetFrame
      visible={visible}
      title="펫 설정"
      subtitle="필요 없을 땐 잠시 치워둘 수 있어요."
      pose="idle"
      reducedMotion={reducedMotion}
      onClose={onClose}
      testID="pet-settings-sheet"
      footer={<PrimaryButton testID="pet-setting-rest" label="오늘은 쉬게 하기" onPress={onRest} />}
    >
      {/* Rows grow with the text size and scroll when the sheet runs out of height (R13). */}
      <ScrollView style={styles.body} contentContainerStyle={styles.settingList}>
        <SettingRow testID="pet-setting-hide" icon="eye-off-setting" title="펫 숨기기" description="화면 오른쪽 끝에 빼꼼 붙여둬요" onPress={onHide} />
        <SettingRow testID="pet-setting-reset" icon="rotate-setting" title="자리 되돌리기" description="처음 자리로 옮겨요" onPress={onResetPosition} />
        <SettingRow
          testID="pet-setting-size"
          icon="maximize-setting"
          title="크기"
          description={`지금은 ${PET_SIZE_LABEL[preferences.size]}이에요`}
          onPress={() => onSize(NEXT_SIZE[preferences.size])}
        />
        <SettingRow
          testID="pet-setting-trace"
          icon="compass-setting"
          title="판단 과정 보기"
          description={preferences.showTrace ? '답과 함께 어떻게 찾았는지 보여줘요' : '지금은 꺼져 있어요'}
          checked={preferences.showTrace}
          onPress={() => onTrace(!preferences.showTrace)}
        />
        {persistFailed ? <Text textRole="caption" style={styles.traceText}>설정을 기기에 저장하지 못했어요. 앱을 다시 열면 바뀔 수 있어요.</Text> : null}
      </ScrollView>
    </SheetFrame>
  );
}

const styles = StyleSheet.create({
  modalRoot: { flex: 1, justifyContent: 'flex-end' },
  scrim: { position: 'absolute', top: 0, right: 0, bottom: 0, left: 0, backgroundColor: PET_COLORS.scrim },
  sheet: {
    backgroundColor: PET_COLORS.card,
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    paddingTop: 12,
    paddingHorizontal: 20,
    gap: 12,
    maxHeight: '82%',
  },
  sheetPet: { position: 'absolute', top: -(SHEET_PET_SIZE + 16), right: 36, width: SHEET_PET_SIZE, height: SHEET_PET_SIZE + 10 },
  sheetPetShadow: { position: 'absolute', bottom: 0, left: 19, width: 54, height: 10, borderRadius: 999, backgroundColor: 'rgba(74, 61, 48, 0.18)' },
  sheetPetImage: { width: SHEET_PET_SIZE, height: SHEET_PET_SIZE },
  handle: { alignSelf: 'center', width: 36, height: 4, borderRadius: 2, backgroundColor: PET_COLORS.borderStrong },
  heading: { gap: 4 },
  titleRow: { flexDirection: 'row', alignItems: 'center', minHeight: PET_MIN_TOUCH, gap: 8 },
  title: { flex: 1, color: PET_COLORS.ink, fontSize: 22, lineHeight: 31, fontWeight: '700' },
  close: { width: PET_MIN_TOUCH, height: PET_MIN_TOUCH, alignItems: 'center', justifyContent: 'center', marginRight: -11 },
  subtitle: { color: PET_COLORS.secondary, fontSize: 13, lineHeight: 20, fontWeight: '400' },
  body: { flexGrow: 0 },
  bodyContent: { gap: 10 },
  question: { color: PET_COLORS.secondary, fontWeight: '400' },
  rows: { gap: 10 },
  placeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 12,
    padding: 14,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: PET_COLORS.borderStrong,
    backgroundColor: PET_COLORS.page,
  },
  pin: { width: 32, height: 32, borderRadius: 12, backgroundColor: PET_COLORS.sunken, alignItems: 'center', justifyContent: 'center' },
  placeCopy: { flex: 1, gap: 3 },
  placeName: { color: PET_COLORS.ink, fontSize: 16, lineHeight: 22, fontWeight: '700' },
  placeMeta: { color: PET_COLORS.secondary, fontSize: 12, lineHeight: 18, fontWeight: '400' },
  selected: { width: 22, height: 22, borderRadius: 11, backgroundColor: PET_COLORS.action, alignItems: 'center', justifyContent: 'center' },
  trace: {
    gap: 2,
    paddingHorizontal: 12,
    paddingVertical: 10,
    borderRadius: 12,
    borderWidth: 1,
    borderStyle: 'dashed',
    borderColor: PET_COLORS.border,
    backgroundColor: PET_COLORS.page,
  },
  traceText: { color: PET_COLORS.secondary, fontSize: 11, lineHeight: 15, fontWeight: '400' },
  links: { flexDirection: 'row', gap: 12, flexWrap: 'wrap' },
  link: { minHeight: PET_MIN_TOUCH, paddingHorizontal: 2, justifyContent: 'center' },
  linkLabel: { color: PET_COLORS.action, fontSize: 13, fontWeight: '700', textDecorationLine: 'underline' },
  privacyLink: { alignSelf: 'flex-start' },
  chips: { flexDirection: 'row', flexWrap: 'wrap', gap: 6 },
  chip: {
    height: 34,
    paddingHorizontal: 13,
    borderRadius: 17,
    borderWidth: 1,
    borderColor: PET_COLORS.border,
    backgroundColor: PET_COLORS.page,
    justifyContent: 'center',
  },
  chipLabel: { color: PET_COLORS.ink, fontSize: 12, lineHeight: 16, fontWeight: '400' },
  input: {
    height: 50,
    borderRadius: 14,
    borderWidth: 1,
    borderColor: PET_COLORS.border,
    backgroundColor: PET_COLORS.page,
    paddingHorizontal: 13,
    color: PET_COLORS.ink,
    fontSize: 13,
  },
  primary: { height: 52, borderRadius: 16, backgroundColor: PET_COLORS.action, alignItems: 'center', justifyContent: 'center', paddingHorizontal: 24 },
  primaryLabel: { color: PET_COLORS.onAction, fontSize: 15, lineHeight: 23, fontWeight: '700', letterSpacing: -0.35 },
  settingList: { paddingBottom: 4 },
  settingRow: { flexDirection: 'row', alignItems: 'center', minHeight: 76, paddingVertical: 8, gap: 12 },
  settingIcon: { width: 40, height: 40, borderRadius: 14, backgroundColor: PET_COLORS.page, alignItems: 'center', justifyContent: 'center' },
  settingTitle: { color: PET_COLORS.settingInk, fontSize: 15, lineHeight: 23, fontWeight: '700', letterSpacing: -0.35 },
  settingDescription: { color: PET_COLORS.settingMuted, fontSize: 12, lineHeight: 18, fontWeight: '400' },
  pressed: { opacity: 0.72 },
  disabled: { opacity: 0.4 },
  offer: {
    minHeight: PET_MIN_TOUCH,
    paddingHorizontal: 16,
    borderRadius: 16,
    borderWidth: 1,
    borderColor: PET_COLORS.action,
    backgroundColor: PET_COLORS.card,
    alignItems: 'center',
    justifyContent: 'center',
  },
  offerLabel: { color: PET_COLORS.action, fontSize: 14, fontWeight: '700' },
  note: { color: PET_COLORS.secondary, fontSize: 11, fontWeight: '400' },
});
