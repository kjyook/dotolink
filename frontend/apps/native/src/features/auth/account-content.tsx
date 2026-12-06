import type { ElementRef, ReactNode, RefObject } from 'react';
import { Pressable, StyleSheet, View } from 'react-native';
import { Text } from '../../components/ui';
import { DpIcon, type DpIconName } from '../../components/ui/dp-icon';
import { myRoomColors as c } from '../../components/ui/my-room-colors';
import { translateText } from '../../components/ui/localization';

export function AccountIntroduction({
  provider,
  headingRef,
}: {
  provider: string;
  headingRef?: RefObject<ElementRef<typeof View> | null>;
}) {
  return (
    <>
      <View
        style={s.intro}
        ref={headingRef}
        accessible
        accessibilityRole="header"
        accessibilityLabel={translateText('내 계정, 안전하게')}
      >
        <Text style={s.heading}>내 계정, 안전하게</Text>
        <Text style={s.copy}>로그인 상태와 연결된 계정을 관리해요.</Text>
      </View>
      <View style={s.summary}>
        <View style={s.avatar}>
          <DpIcon name="account" />
        </View>
        <View style={s.rowCopy}>
          <Text style={s.account}>{provider} 계정</Text>
          <Text style={s.caption}>{provider}로 로그인했어요</Text>
        </View>
      </View>
    </>
  );
}

function AccountRow({
  icon,
  label,
  description,
  onPress,
}: {
  icon: DpIconName;
  label: string;
  description: string;
  onPress: () => void;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={translateText(label)}
      onPress={onPress}
      style={s.row}
    >
      <DpIcon name={icon} />
      <View style={s.rowCopy}>
        <Text style={s.label}>{label}</Text>
        <Text style={s.detail}>{description}</Text>
      </View>
      <DpIcon name="chevron" size={20} />
    </Pressable>
  );
}

export function AccountControls({
  onCurrentLogout,
  onAllLogout,
  onWithdrawal,
}: {
  onCurrentLogout: () => void;
  onAllLogout: () => void;
  onWithdrawal: () => void;
}) {
  return (
    <>
      <View style={s.group}>
        <Text style={s.groupLabel}>로그인 관리</Text>
        <View style={s.rows}>
          <AccountRow
            icon="phone"
            label="이 기기에서 로그아웃"
            description="지금 사용 중인 기기의 로그인만 종료해요."
            onPress={onCurrentLogout}
          />
          <View style={s.divider} />
          <AccountRow
            icon="devices"
            label="모든 기기에서 로그아웃"
            description="다른 기기를 포함해 모든 로그인을 종료해요."
            onPress={onAllLogout}
          />
        </View>
      </View>
      <View style={s.note}>
        <DpIcon name="info" size={16} />
        <Text style={[s.detail, { flex: 1 }]}>
          로그아웃해도 계정은 유지돼요.{'\n'}다시 로그인하면 서비스를 이용할 수 있어요.
        </Text>
      </View>
      <View style={s.group}>
        <Text style={s.groupLabel}>계정 삭제</Text>
        <View style={s.deletion}>
          <AccountRow
            icon="trash"
            label="계정 탈퇴 확인"
            description="계정 삭제 전, 내용을 먼저 확인해요."
            onPress={onWithdrawal}
          />
        </View>
      </View>
    </>
  );
}

export function WithdrawalIntroduction({
  headingRef,
  children,
}: {
  headingRef?: RefObject<ElementRef<typeof View> | null>;
  children: ReactNode;
}) {
  return (
    <>
      <View
        ref={headingRef}
        accessible
        accessibilityRole="header"
        accessibilityLabel={translateText('계정 탈퇴 확인')}
        style={s.intro}
      >
        <Text style={s.heading}>떠나기 전에,{'\n'}한 번 더 확인해 주세요</Text>
        <Text style={s.copy}>계정을 삭제하기 전, 아래 내용을 확인해 주세요.</Text>
      </View>
      <View style={[s.deletion, s.warning]}>
        <View style={s.note}>
          <DpIcon name="trash" size={20} />
          <Text style={[s.label, { flex: 1 }]}>계정과 로그인 세션이 삭제돼요</Text>
        </View>
        <Text style={s.caption}>
          탈퇴하면 도토링크 계정과{'\n'}모든 로그인 세션이 즉시 삭제돼요.
        </Text>
      </View>
      <View style={{ marginTop: 8 }}>{children}</View>
    </>
  );
}

const s = StyleSheet.create({
  intro: { gap: 8 },
  heading: { fontSize: 24, lineHeight: 34, fontWeight: '700', color: c.ink },
  copy: { fontSize: 14, lineHeight: 20, color: c.muted },
  caption: { fontSize: 13, lineHeight: 20, color: c.muted },
  summary: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 16,
    padding: 20,
    borderRadius: 20,
    backgroundColor: c.page,
  },
  avatar: {
    width: 48,
    height: 48,
    borderRadius: 16,
    backgroundColor: c.paper,
    alignItems: 'center',
    justifyContent: 'center',
  },
  account: { fontSize: 17, lineHeight: 25, fontWeight: '700', color: c.ink },
  rowCopy: { flex: 1, minWidth: 0, gap: 4 },
  group: { gap: 12 },
  groupLabel: { fontSize: 13, lineHeight: 19, fontWeight: '700', color: c.muted },
  rows: { borderWidth: 1, borderColor: c.line, borderRadius: 20, overflow: 'hidden' },
  row: { minHeight: 84, padding: 20, gap: 12, flexDirection: 'row', alignItems: 'center' },
  label: {
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    color: c.ink,
    letterSpacing: -0.35,
  },
  detail: { fontSize: 12, lineHeight: 18, color: c.muted },
  divider: { height: 1, backgroundColor: c.line },
  note: { flexDirection: 'row', alignItems: 'flex-start', gap: 8 },
  deletion: { backgroundColor: c.page, borderRadius: 20 },
  warning: { padding: 20, gap: 16 },
});
