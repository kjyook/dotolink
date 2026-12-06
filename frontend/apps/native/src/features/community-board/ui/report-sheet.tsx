import { useEffect, useState } from 'react';
import { Modal, Pressable, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { COMMUNITY_REPORT_REASONS, type CommunityReportReason } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import { REPORT_REASON_LABELS } from '../model/copy';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { BrownButton } from './parts';
import { TitleText } from './title-text';
import { B } from './theme';

/** C11 / D1 report sheet: six closed reasons (no free text), one pick, then "신고하기". */
export function ReportSheet({ session, snapshot }: { session: CommunitySession; snapshot: CommunitySnapshot }) {
  const insets = useSafeAreaInsets();
  const [reason, setReason] = useState<CommunityReportReason | null>(null);
  const target = snapshot.report;
  useEffect(() => { if (!target) setReason(null); }, [target]);
  return (
    <Modal visible={target !== null} transparent animationType="slide" onRequestClose={() => session.closeReport()}>
      <Pressable style={styles.dim} onPress={() => session.closeReport()} accessible={false} />
      <View style={[styles.sheet, { paddingBottom: insets.bottom + 16 }]} accessibilityViewIsModal testID="community-report-sheet">
        <View style={styles.grabber} />
        <View style={styles.head}>
          <TitleText style={styles.title} accessibilityRole="header">신고 사유를 골라 주세요</TitleText>
          <Text style={styles.sub}>서로 다른 이웃 3명이 신고하면 바로 가려지고 운영자가 확인해요.</Text>
        </View>
        {COMMUNITY_REPORT_REASONS.map(item => {
          const picked = reason === item;
          return (
            <Pressable key={item} onPress={() => setReason(item)} style={[styles.row, picked ? styles.rowPicked : null]} accessibilityRole="radio"
              accessibilityState={{ checked: picked }} testID={`community-report-${item}`}>
              <View style={[styles.radio, picked ? styles.radioPicked : null]} />
              <Text style={[styles.label, picked ? styles.labelPicked : null]}>{REPORT_REASON_LABELS[item]}</Text>
            </Pressable>
          );
        })}
        <BrownButton label="신고하기" disabled={reason === null} busy={!!snapshot.pending.report} style={styles.submit}
          onPress={() => { if (reason) void session.submitReport(reason); }} testID="community-report-submit" />
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  dim: { flex: 1, backgroundColor: B.dim },
  sheet: { backgroundColor: B.card, borderTopLeftRadius: 28, borderTopRightRadius: 28, paddingTop: 10, paddingHorizontal: 16, gap: 2 },
  grabber: { alignSelf: 'center', width: 40, height: 5, borderRadius: 3, backgroundColor: B.line },
  head: { paddingTop: 14, paddingBottom: 10, paddingHorizontal: 4, gap: 4 },
  title: { fontSize: 20, color: B.ink },
  sub: { fontSize: 12, color: B.sub },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 8, minHeight: 50, borderRadius: 14 },
  rowPicked: { backgroundColor: B.picked },
  radio: { width: 22, height: 22, borderRadius: 11, borderWidth: 1.5, borderColor: B.line, backgroundColor: B.card },
  radioPicked: { borderWidth: 6, borderColor: B.brown },
  label: { fontSize: 15, color: B.ink },
  labelPicked: { fontWeight: '700' },
  submit: { marginTop: 12, borderRadius: 16, minHeight: 52 },
});
