import type { ReactNode, Ref } from 'react';
import { Pressable, ScrollView, StyleSheet, View, type View as NativeView } from 'react-native';

import { Surface, Text } from '../../components/ui';
import { DpIcon, type DpIconName } from '../../components/ui/dp-icon';
import { myRoomColors as colors } from '../../components/ui/my-room-colors';
import { DotoLinkLogo, FeatureHeader } from '../../components/layout/feature-header';
import { translateText } from '../../components/ui/localization';

export interface MyInfoScreenProps {
  readonly authEntryRef?: Ref<NativeView>;
  readonly children?: ReactNode;
  readonly onOpenSettings?: () => void;
  readonly settingsEntryRef?: Ref<NativeView>;
  readonly onOpenAuth: () => void;
  readonly onOpenSupport?: (entry: NativeView | null) => void;
  readonly onOpenShareTutorial: () => void;
  readonly shareTutorialEntryRef?: Ref<NativeView>;
  readonly onRetryMyHome?: () => void;
}

function MenuEntry({
  title,
  description,
  icon,
  entryRef,
  onPress,
  testID,
  last = false,
}: {
  readonly title: string;
  readonly description: string;
  readonly icon: DpIconName;
  readonly entryRef?: Ref<NativeView>;
  readonly onPress: () => void;
  readonly testID: string;
  readonly last?: boolean;
}) {
  return (
    <Pressable
      ref={entryRef}
      accessibilityRole="button"
      accessibilityLabel={translateText(title)}
      accessibilityHint={translateText(description)}
      onPress={onPress}
      style={({ pressed }) => [
        styles.menuEntry,
        !last && styles.divider,
        pressed && styles.pressed,
      ]}
      testID={testID}
    >
      <View
        style={styles.menuIcon}
        accessibilityElementsHidden
        importantForAccessibility="no-hide-descendants"
      >
        <DpIcon name={icon} size={21} />
      </View>
      <View style={styles.menuCopy}>
        <Text style={styles.menuTitle}>{title}</Text>
        <Text style={styles.description}>{description}</Text>
      </View>
      <DpIcon name="chevron" size={16} />
    </Pressable>
  );
}

/** Existing account, settings and help entries also remain available during My Home rollback. */
export function MyInfoScreen({
  authEntryRef,
  children,
  onOpenAuth,
  onOpenSupport,
  onOpenSettings,
  settingsEntryRef,
  onOpenShareTutorial,
  shareTutorialEntryRef,
  onRetryMyHome,
}: MyInfoScreenProps) {
  const supportEntry = { current: null as NativeView | null };
  return (
    <Surface style={styles.root} variant="canvas">
      <FeatureHeader appearance="my-room" leading={<DotoLinkLogo />} title="내 정보" />
      <ScrollView style={styles.scroll} contentContainerStyle={styles.content}>
        <View style={styles.intro}>
          <Text accessibilityRole="header" style={styles.heading}>
            나의 도토링크
          </Text>
          <Text style={styles.description}>앱 설정과 이용 안내를 한곳에서 확인하세요.</Text>
        </View>
        {onRetryMyHome && (
          <View style={styles.notice} testID="my-info-home-unavailable">
            <Text style={styles.menuTitle}>마이룸을 불러올 수 없어요.</Text>
            <Text style={styles.description}>아래 메뉴는 계속 이용할 수 있어요.</Text>
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText('마이룸 다시 불러오기')}
              onPress={onRetryMyHome}
              style={({ pressed }) => [styles.retryAction, pressed && styles.pressed]}
              testID="my-info-home-retry"
            >
              <Text style={styles.actionLabel}>다시 불러오기</Text>
            </Pressable>
          </View>
        )}
        <View style={styles.section}>
          <Text accessibilityRole="header" style={styles.sectionTitle}>
            앱 관리
          </Text>
          <View style={styles.menuCard}>
            {onOpenSettings && (
              <MenuEntry
                title="알림 및 권한 설정"
                description="알림과 위치 사용을 관리해요."
                icon="settings"
                entryRef={settingsEntryRef}
                onPress={onOpenSettings}
                testID="my-info-settings-entry"
              />
            )}
            {onOpenSupport && (
              <MenuEntry
                title="문의하기"
                description="내 문의와 운영팀 답변을 확인해요."
                icon="info"
                entryRef={supportEntry}
                onPress={() => onOpenSupport(supportEntry.current)}
                testID="my-info-support-entry"
              />
            )}
            <MenuEntry
              title="로그인 및 계정 관리"
              description="내 계정 정보와 연결 상태를 확인해요."
              icon="account"
              entryRef={authEntryRef}
              onPress={onOpenAuth}
              testID="my-info-auth-entry"
              last
            />
          </View>
        </View>
        <View style={styles.guideCard}>
          <View style={styles.guideHeading}>
            <View
              style={styles.guideIcon}
              accessibilityElementsHidden
              importantForAccessibility="no-hide-descendants"
            >
              <DpIcon name="guide" size={24} />
            </View>
            <Text accessibilityRole="header" style={styles.guideTitle}>
              공유하는 방법
            </Text>
          </View>
          <Text style={styles.guideDescription}>
            소셜 앱에서 도토링크로 공유하는 과정을 직접 연습해 보세요.
          </Text>
          <Pressable
            ref={shareTutorialEntryRef}
            accessibilityHint={translateText('앱 안에서 공유 과정을 단계별로 연습합니다.')}
            accessibilityLabel={translateText('공유하는 방법 연습 시작')}
            accessibilityRole="button"
            onPress={onOpenShareTutorial}
            style={({ pressed }) => [styles.guideAction, pressed && styles.pressed]}
            testID="my-info-share-tutorial-entry"
          >
            <Text style={styles.actionLabel}>직접 연습하기</Text>
            <DpIcon name="chevron" size={16} />
          </Pressable>
        </View>
        {children && <View style={styles.feature}>{children}</View>}
      </ScrollView>
    </Surface>
  );
}

const styles = StyleSheet.create({
  root: { flex: 1, minHeight: 0, backgroundColor: colors.page },
  scroll: { flex: 1 },
  content: { paddingHorizontal: 20, paddingTop: 16, paddingBottom: 32, gap: 24 },
  intro: { gap: 8 },
  heading: {
    color: colors.ink,
    fontSize: 26,
    lineHeight: 35,
    fontWeight: '700',
    letterSpacing: -0.5,
  },
  description: { color: '#776457', fontSize: 13, lineHeight: 21, letterSpacing: -0.2 },
  section: { gap: 12 },
  feature: { gap: 12 },
  sectionTitle: {
    color: colors.ink,
    fontSize: 14,
    lineHeight: 22,
    fontWeight: '700',
    paddingHorizontal: 4,
  },
  guideCard: {
    backgroundColor: '#EFE4D5',
    borderColor: colors.line,
    borderWidth: 1,
    borderRadius: 24,
    padding: 20,
    gap: 14,
  },
  guideHeading: { flexDirection: 'row', alignItems: 'center', gap: 12 },
  guideIcon: {
    width: 42,
    height: 42,
    borderRadius: 15,
    backgroundColor: colors.page,
    alignItems: 'center',
    justifyContent: 'center',
  },
  guideTitle: { color: colors.ink, fontSize: 18, lineHeight: 27, fontWeight: '700', flex: 1 },
  guideDescription: { color: colors.ink, fontSize: 14, lineHeight: 23, letterSpacing: -0.2 },
  guideAction: {
    minHeight: 48,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    gap: 12,
    backgroundColor: colors.paper,
    borderRadius: 14,
    paddingVertical: 12,
    paddingHorizontal: 16,
  },
  actionLabel: {
    color: colors.ink,
    fontSize: 14,
    lineHeight: 22,
    fontWeight: '700',
    flexShrink: 1,
  },
  menuCard: {
    backgroundColor: colors.paper,
    borderColor: colors.line,
    borderWidth: 1,
    borderRadius: 20,
    overflow: 'hidden',
  },
  menuEntry: { minHeight: 80, flexDirection: 'row', alignItems: 'center', gap: 12, padding: 16 },
  menuIcon: {
    width: 38,
    height: 38,
    borderRadius: 13,
    backgroundColor: colors.page,
    alignItems: 'center',
    justifyContent: 'center',
    flexShrink: 0,
  },
  menuCopy: { flex: 1, gap: 4 },
  menuTitle: {
    color: colors.ink,
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    letterSpacing: -0.25,
  },
  divider: { borderBottomColor: colors.line, borderBottomWidth: StyleSheet.hairlineWidth },
  pressed: { backgroundColor: '#E9DDCD' },
  notice: {
    backgroundColor: colors.paper,
    borderColor: colors.line,
    borderWidth: 1,
    borderRadius: 20,
    padding: 16,
    gap: 6,
  },
  retryAction: {
    alignSelf: 'flex-start',
    minHeight: 44,
    justifyContent: 'center',
    paddingHorizontal: 14,
    paddingVertical: 10,
    marginTop: 6,
    borderRadius: 12,
    backgroundColor: colors.page,
  },
});
