import { CheckboxMark } from '../../components/ui/checkbox-mark';
import { lazy, Suspense, useState, type ElementRef, type ReactNode, type RefObject } from 'react';
import { Image, Pressable, ScrollView, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { nativePlaceCandidateTokens as c } from '@pinpop/design-system/native';
import { Text } from '../../components/ui';
import wordmark from '../../../assets/app-launch/wordmark.png';
import { loginVectors } from './login-vectors';
import { loginButtonStyles } from './login-button-styles';
import { LoginSaveStory } from './login-save-story';
import type { NativeAuthPolicyView } from './auth-runtime';
import { translateText } from '../../components/ui/localization';

function LoginVector({
  name,
  width,
  height,
}: {
  name: keyof typeof loginVectors;
  width: number;
  height: number;
}) {
  const { SvgXml } = require('react-native-svg') as typeof import('react-native-svg');
  return <SvgXml xml={loginVectors[name]} width={width} height={height} />;
}

export function NativeLoginAction({
  label,
  hint,
  disabled = false,
  onPress,
}: {
  label: string;
  hint: string;
  disabled?: boolean;
  onPress: () => void;
}) {
  return (
    <View style={styles.actionGroup}>
      <Pressable
        // Preserve the RN pressed-style callback instead of flattening it in NativeWind.
        cssInterop={false}
        accessibilityRole="button"
        accessibilityState={{ disabled, busy: disabled }}
        accessibilityHint={`${translateText(hint)} ${translateText('카카오톡 또는 브라우저에서 카카오 인증을 진행합니다.')}`.trim()}
        disabled={disabled}
        onPress={onPress}
        style={({ pressed }) => [
          loginButtonStyles.button,
          styles.kakaoButton,
          pressed && loginButtonStyles.pressed,
        ]}
      >
        <LoginVector name="kakao" width={20} height={20} />
        <Text style={[loginButtonStyles.label, styles.buttonLabel]}>{label}</Text>
      </Pressable>
    </View>
  );
}

const AppleLoginButton = lazy(() => import('./apple-login-button'));
export function NativeAppleLoginAction(props: {
  readonly disabled?: boolean;
  readonly onPress: () => void;
}) {
  return (
    <Suspense fallback={<View style={{ height: 56 }} />}>
      <AppleLoginButton {...props} />
    </Suspense>
  );
}

export function NativeLoginScreen({
  children,
  headingRef,
}: {
  readonly children: ReactNode;
  readonly headingRef: RefObject<ElementRef<typeof View> | null>;
  readonly onClose?: () => void;
}) {
  const { width } = useWindowDimensions();
  const { top, left, right, bottom } = useSafeAreaInsets();
  const [layoutWidth, setLayoutWidth] = useState<number | null>(null);
  const scale = Math.min(480, (layoutWidth ?? width) - left - right) / 390;
  return (
    <ScrollView
      testID="native-login-screen"
      accessibilityLabel={translateText('DotoLink 로그인')}
      contentContainerStyle={[
        styles.content,
        { paddingTop: top, paddingBottom: bottom, paddingLeft: left, paddingRight: right },
      ]}
      style={styles.root}
      onLayout={({ nativeEvent }) => setLayoutWidth(nativeEvent.layout.width)}
      bounces={false}
      showsVerticalScrollIndicator={false}
    >
      <View style={styles.brand}>
        <Image source={wordmark} resizeMode="contain" accessibilityLabel={translateText('도토링크')}
          style={{ width: 140, height: 140 * 819 / 1920 }} />
      </View>
      <View style={styles.heroArea}>
        <LoginSaveStory scale={scale} />
      </View>
      <View style={styles.intro}>
        <View
          ref={headingRef}
          accessible
          accessibilityRole="header"
          accessibilityLabel={translateText('SNS에서 발견한 장소들을 도토링크로 수집하세요')}
        >
          <Text accessibilityElementsHidden style={styles.title}>
            {'SNS에서 발견한 장소들을\n도토링크로 수집하세요'}
          </Text>
        </View>
        <Text style={styles.loginDescription}>
          {'게시글 속 정보와 방문에 필요한\n정보를 알아서 채워줘요.'}
        </Text>
      </View>
      <View style={styles.actions}>{children}</View>
    </ScrollView>
  );
}

export function NativeSignupScreen({
  provider = 'kakao',
  canComplete = true,
  headingRef,
  policy,
  accepted,
  onAccepted,
  onOpen,
  onSubmit,
  onCancel,
}: {
  readonly provider?: 'kakao' | 'apple';
  readonly canComplete?: boolean;
  readonly headingRef: RefObject<ElementRef<typeof View> | null>;
  readonly policy: NativeAuthPolicyView;
  readonly accepted: boolean;
  readonly onAccepted: (accepted: boolean) => void;
  readonly onOpen: (kind: 'terms' | 'privacy') => void;
  readonly onSubmit: () => void;
  readonly onCancel: () => void;
}) {
  const insets = useSafeAreaInsets();
  return (
    <ScrollView
      testID="native-signup-screen"
      style={styles.root}
      contentContainerStyle={[
        styles.content,
        {
          paddingTop: insets.top,
          paddingBottom: insets.bottom,
          paddingLeft: insets.left,
          paddingRight: insets.right,
        },
      ]}
      bounces={false}
      showsVerticalScrollIndicator={false}
    >
      <View style={styles.consentBody}>
        <View style={styles.consentBrand}>
          <Image
            source={wordmark}
            resizeMode="contain"
            accessibilityLabel={translateText('도토링크')}
            style={{ width: 140, height: 140 * 819 / 1920 }}
          />
        </View>
        <View style={styles.consentIntro}>
          <View
            ref={headingRef}
            accessible
            accessibilityRole="header"
            accessibilityLabel={translateText('시작하기 전에 약관을 확인해 주세요')}
          >
            <Text accessibilityElementsHidden style={styles.consentTitle}>
              {'시작하기 전에\n약관을 확인해 주세요'}
            </Text>
          </View>
          <Text style={[styles.description, styles.consentDescription]}>
            {`${provider === 'apple' ? 'Apple' : '카카오'} 인증이 완료됐어요.\n서비스 이용을 위한 약관을 확인해 주세요.`}
          </Text>
        </View>
        <View style={styles.consentCard}>
          <Pressable
            accessibilityRole="checkbox"
            accessibilityState={{ checked: accepted }}
            accessibilityLabel={translateText('이용약관과 개인정보 처리방침에 동의합니다.')}
            onPress={() => onAccepted(!accepted)}
            style={styles.consentCheckbox}
          >
            <CheckboxMark checked={accepted} />
            <Text style={styles.consentLabel}>이용약관과 개인정보 처리방침에 동의합니다.</Text>
          </Pressable>
          {(['terms', 'privacy'] as const).map((kind) => (
            <Pressable
              key={kind}
              accessibilityRole="button"
              accessibilityHint={policy[kind]}
              onPress={() => onOpen(kind)}
              style={styles.policyLink}
            >
              <Text style={styles.description}>
                {kind === 'terms' ? '이용약관 보기' : '개인정보 처리방침 보기'}
              </Text>
              <LoginVector name="chevron" width={16} height={16} />
            </Pressable>
          ))}
        </View>
      </View>
      <View style={[styles.actions, styles.consentActions]}>
        {!canComplete ? (
          <Text accessibilityRole="alert">
            현재 Apple 가입을 완료할 수 없습니다. 가입을 취소하고 나중에 다시 시작해 주세요.
          </Text>
        ) : null}
        <Pressable
          accessibilityRole="button"
          accessibilityState={{ disabled: !accepted || !canComplete }}
          disabled={!accepted || !canComplete}
          onPress={onSubmit}
          style={[styles.consentSubmit, (!accepted || !canComplete) && styles.consentDisabled]}
        >
          <Text
            style={[
              styles.consentSubmitLabel,
              (!accepted || !canComplete) && styles.consentDisabledLabel,
            ]}
          >
            동의하고 계속
          </Text>
        </Pressable>
        <Pressable accessibilityRole="button" onPress={onCancel} style={styles.consentCancel}>
          <Text style={styles.consentCancelLabel}>가입 취소</Text>
        </Pressable>
      </View>
    </ScrollView>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, backgroundColor: c.page },
  content: { flexGrow: 1, width: '100%', maxWidth: 480, alignSelf: 'center' },
  brand: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 24,
    height: 67,
    paddingVertical: 12.5,
  },
  close: {
    position: 'absolute',
    right: 24,
    top: 11,
    minWidth: 44,
    minHeight: 44,
    justifyContent: 'center',
    alignItems: 'flex-end',
  },
  closeLabel: { color: c.textSecondary, fontSize: 12, lineHeight: 19 },
  heroArea: { flexGrow: 1, justifyContent: 'center', paddingTop: 8, paddingBottom: 12 },
  intro: { paddingHorizontal: 28, paddingTop: 8, alignItems: 'center', gap: 10 },
  title: {
    fontSize: 20,
    lineHeight: 28,
    letterSpacing: -0.5,
    fontWeight: '700',
    textAlign: 'center',
    color: '#503729',
  },
  loginDescription: {
    maxWidth: 318,
    fontSize: 13,
    lineHeight: 21,
    letterSpacing: -0.25,
    color: '#8A7564',
    textAlign: 'center',
  },
  description: { fontSize: 14, lineHeight: 23, letterSpacing: -0.25, color: '#5A5A5A' },
  actions: { padding: 24, gap: 12 },
  consentActions: { gap: 8 },
  actionGroup: { gap: 12 },
  kakaoButton: {
    backgroundColor: '#FEE500',
  },
  buttonLabel: {
    color: '#191919',
  },
  consentBody: { flexGrow: 1, justifyContent: 'center', paddingVertical: 24, gap: 24 },
  consentBrand: { alignItems: 'center' },
  consentIntro: { paddingHorizontal: 24, alignItems: 'center', gap: 12 },
  consentDescription: { textAlign: 'center' },
  consentTitle: {
    fontSize: 26,
    lineHeight: 36,
    fontWeight: '700',
    letterSpacing: -0.25,
    color: '#303030',
    textAlign: 'center',
  },
  consentCard: {
    marginHorizontal: 24,
    padding: 20,
    borderRadius: 20,
    backgroundColor: c.surface,
    gap: 8,
  },
  consentCheckbox: { minHeight: 60, flexDirection: 'row', alignItems: 'center', gap: 8 },
  checkboxBox: {
    width: 22,
    height: 22,
    flexShrink: 0,
    backgroundColor: c.surface,
    borderRadius: 6,
    borderWidth: 1,
    borderColor: '#5A5A5A',
    alignItems: 'center',
    justifyContent: 'center',
  },
  checkboxSelected: { backgroundColor: c.accent },
  consentLabel: { flex: 1, color: '#303030', fontSize: 14, lineHeight: 23, letterSpacing: -0.25 },
  policyLink: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    minHeight: 44,
  },
  consentSubmit: {
    minHeight: 56,
    padding: 12,
    borderRadius: 16,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: c.cta,
  },
  consentSubmitLabel: { fontSize: 15, lineHeight: 24, fontWeight: '700', color: c.onCta },
  consentDisabled: { backgroundColor: c.disabledSurface },
  consentDisabledLabel: { color: c.disabledContent },
  consentCancel: { minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  consentCancelLabel: { fontSize: 15, lineHeight: 24, fontWeight: '700', color: c.brand },
});
