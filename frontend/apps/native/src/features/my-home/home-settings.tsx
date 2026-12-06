import { useEffect, useState, type Ref } from 'react';
import { Alert, BackHandler, Pressable, ScrollView, StyleSheet, View } from 'react-native';
import { Text } from '../../components/ui';
import { DpIcon, type DpIconName } from '../../components/ui/dp-icon';
import { ListSeparator } from '../../components/ui/list-separator';
import {
  DISPLAY_LANGUAGE_RESTART_NOTICE_EN,
  translateText,
} from '../../components/ui/localization';
import { FeatureHeader } from '../../components/layout/feature-header';
import { usePageBack, type PageNavigation } from '../../components/layout/page-navigation';
import { HomeChevron, homeColors, homeStyles as styles } from './home-ui';
type NativeView = View;

export type MyHomeDisplayLanguageSelection = 'auto' | 'ko' | 'en';

/** 언어 항목이 쓰는 port. App root가 영어 모드를 쓸 수 있을 때만 넘긴다. */
export interface MyHomeDisplayLanguageSetting {
  readonly selection: () => MyHomeDisplayLanguageSelection;
  /** 선택이 가리키는 언어가 현재 표시 언어와 달라 앱을 다시 실행해야 적용되는지. */
  readonly restartRequired: () => boolean;
  /** 선택을 기기에만 저장한다. 현재 표시 언어는 바꾸지 않는다. */
  readonly select: (selection: MyHomeDisplayLanguageSelection) => void;
}

// 항목 제목과 언어 이름은 표시 언어와 무관하게 그대로 보인다. 한국어를 읽지 못해도 찾을 수 있어야 한다.
const LANGUAGE_TITLE = '언어 / Language';
const LANGUAGE_NAMES = { ko: '한국어', en: 'English' } as const;
const LANGUAGE_RESTART_NOTICE = '앱을 다시 실행하면 적용돼요.';

export interface MyHomeSettingsProps {
  onGuide: () => void;
  onShareSetupGuide?: () => void;
  shareSetupGuideEntryRef?: Ref<View>;
  onOpenSettings?: () => void;
  onOpenAuth: () => void;
  onOpenSupport?: (entry: View | null) => void;
  onLogout?: () => void;
  guideEntryRef?: Ref<View>;
  settingsEntryRef?: Ref<View>;
  authEntryRef?: Ref<View>;
  /** 있을 때만 언어 항목을 보인다. */
  displayLanguage?: MyHomeDisplayLanguageSetting;
}
function Row({
  title,
  subtitle,
  onPress,
  entryRef,
  disabled = false,
  highlighted = false,
  quiet = false,
  icon,
  translate = true,
}: {
  readonly highlighted?: boolean;
  readonly quiet?: boolean;
  readonly icon?: DpIconName;
  readonly title: string;
  readonly subtitle?: string;
  readonly onPress?: () => void;
  readonly entryRef?: Ref<NativeView>;
  readonly disabled?: boolean;
  /** `false`면 제목과 부제를 번역하지 않고 받은 그대로 표시한다. */
  readonly translate?: boolean;
}) {
  /** 접근성 label도 화면의 글자와 같은 규칙으로 번역한다. */
  const shown = (value: string) => (translate === false ? value : translateText(value));
  const content = (
    <>
      {icon &&
        (quiet ? (
          <DpIcon name={icon} size={20} />
        ) : (
          <View
            style={{
              width: 40,
              height: 40,
              backgroundColor: homeColors.page,
              borderRadius: 14,
              alignItems: 'center',
              justifyContent: 'center',
            }}
          >
            <DpIcon name={icon} size={21} />
          </View>
        ))}
      <View style={styles.rowCopy}>
        <Text textRole="label" style={styles.ink} translate={translate}>
          {title}
        </Text>
        {subtitle && (
          <Text style={[styles.caption, { fontSize: 13, lineHeight: 20 }]} translate={translate}>
            {subtitle}
          </Text>
        )}
      </View>
      {!disabled && !quiet && <HomeChevron />}
    </>
  );
  const row = disabled ? (
    <View
      accessible
      accessibilityLabel={`${shown(title)}. ${shown(String(subtitle))}`}
      accessibilityState={{ disabled: true }}
      style={[styles.row, menuStyles.row]}
    >
      {content}
    </View>
  ) : (
    <Pressable
      ref={entryRef}
      accessibilityRole="button"
      accessibilityLabel={shown(title)}
      testID={`home-menu-${title}`}
      onPress={onPress}
      style={[
        styles.row,
        menuStyles.row,
        quiet && { marginTop: 32, borderBottomWidth: 0, minHeight: 44 },
        highlighted && { backgroundColor: homeColors.accentSoft },
      ]}
    >
      {content}
    </Pressable>
  );
  return (
    <View style={menuStyles.fullWidthRow}>
      {row}
      {!quiet && <ListSeparator />}
    </View>
  );
}

/**
 * 표시 언어 선택. 선택은 기기에 저장만 하고 다음 앱 실행부터 적용된다. 제목과 언어 이름,
 * 재시작 안내는 두 언어를 함께 보여 어느 언어 화면에서도 읽을 수 있게 한다.
 */
function LanguageRow({ setting }: { readonly setting: MyHomeDisplayLanguageSetting }) {
  const [, setRevision] = useState(0);
  const selection = setting.selection();
  const selected = selection === 'auto' ? translateText('기기 설정 따름') : LANGUAGE_NAMES[selection];
  const subtitle = setting.restartRequired()
    ? `${selected} · ${translateText('앱을 다시 실행하면 적용돼요')}`
    : selected;
  const choose = (next: MyHomeDisplayLanguageSelection) => {
    setting.select(next);
    setRevision((revision) => revision + 1);
    Alert.alert(LANGUAGE_TITLE, `${LANGUAGE_RESTART_NOTICE}\n${DISPLAY_LANGUAGE_RESTART_NOTICE_EN}`);
  };
  return (
    <Row
      icon="settings"
      title={LANGUAGE_TITLE}
      subtitle={subtitle}
      translate={false}
      onPress={() =>
        Alert.alert(LANGUAGE_TITLE, undefined, [
          { text: translateText('기기 설정 따름'), onPress: () => choose('auto') },
          { text: LANGUAGE_NAMES.ko, onPress: () => choose('ko') },
          { text: LANGUAGE_NAMES.en, onPress: () => choose('en') },
          { text: translateText('취소'), style: 'cancel' },
        ])
      }
    />
  );
}

const menuStyles = StyleSheet.create({
  fullWidthRow: { marginHorizontal: -24 },
  row: { paddingHorizontal: 24, borderBottomWidth: 0 },
});

export function MyHomeSettingsContent(props: MyHomeSettingsProps) {
  const supportEntry={current:null as View|null};
  return (
    <View style={styles.settings}>
      <View style={{ gap: 4, marginBottom: 32, marginTop: 12 }}>
        <Text style={styles.sectionTitle}>내 공간은 편안하게,</Text>
        <Text style={styles.hint}>앱 관리는 여기서 간단하게.</Text>
      </View>
      <Row
        icon="guide"
        title="사용 가이드"
        subtitle="DotoLink를 더 즐겁게 쓰는 방법"
        entryRef={props.guideEntryRef}
        onPress={props.onGuide}
      />
      {props.onShareSetupGuide && (
        <Row
          icon="share"
          title="안내 보기"
          subtitle="공유 메뉴에 도토링크 추가하는 방법"
          entryRef={props.shareSetupGuideEntryRef}
          onPress={props.onShareSetupGuide}
        />
      )}
      {props.onOpenSettings && (
        <Row
          icon="bell"
          title="알림 및 권한 설정"
          subtitle="알림과 위치 사용을 관리해요"
          entryRef={props.settingsEntryRef}
          onPress={props.onOpenSettings}
        />
      )}
      {props.onOpenSupport && (
        <Row
          icon="support"
          title="문의하기"
          subtitle="내 문의와 운영팀 답변 확인"
          entryRef={supportEntry}
          onPress={() => props.onOpenSupport?.(supportEntry.current)}
        />
      )}
      {props.displayLanguage && <LanguageRow setting={props.displayLanguage} />}
      <Row
        icon="account"
        title="계정 관리"
        subtitle="내 계정 정보와 연결 상태"
        entryRef={props.authEntryRef}
        onPress={props.onOpenAuth}
      />
      {props.onLogout && (
        <Row
          icon="logout"
          quiet
          title="로그아웃"
          onPress={() =>
            Alert.alert(translateText('로그아웃할까요?'), translateText('현재 기기에서 로그아웃해요.'), [
              { text: translateText('취소'), style: 'cancel' },
              { text: translateText('로그아웃'), style: 'destructive', onPress: props.onLogout },
            ])
          }
        />
      )}
    </View>
  );
}

export function NativeMyHomeSettingsScreen(
  props: MyHomeSettingsProps & {
    navigation?: PageNavigation;
    onClose: () => void;
    active: boolean;
  },
) {
  const back = usePageBack(props.navigation, { onBack: props.onClose, disabled: !props.active });
  useEffect(() => {
    if (!props.active || props.navigation) return;
    const subscription = BackHandler.addEventListener('hardwareBackPress', () => {
      back();
      return true;
    });
    return () => subscription.remove();
  }, [props.active, props.navigation, back]);
  return (
    <View style={{ flex: 1, backgroundColor: homeColors.surface }}>
      <FeatureHeader
        appearance="my-room"
        title="설정"
        leading={
          <Pressable
            accessibilityRole="button"
            accessibilityLabel={translateText('설정 닫기')}
            onPress={back}
            style={styles.back}
          >
            <HomeChevron back />
          </Pressable>
        }
      />
      <ScrollView contentContainerStyle={styles.scroll}>
        <MyHomeSettingsContent {...props} />
      </ScrollView>
    </View>
  );
}
