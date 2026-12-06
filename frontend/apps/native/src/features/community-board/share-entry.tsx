import { useEffect } from 'react';
import { AccessibilityInfo, Modal, Pressable, StyleSheet, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Text } from '../../components/ui';
import { TitleText } from './ui/title-text';
import { useCommunitySnapshot } from './model/use-snapshot';
import type { CommunitySession } from './model/session';
import { Icon } from './ui/icons';
import { BrownButton, placeLabel } from './ui/parts';
import { B } from './ui/theme';
import { BoardToast } from './ui/board-toast';
import { translateText } from '../../components/ui/localization';

export interface CommunityOverlayProps {
  readonly session: CommunitySession;
  /** The toast sits just above the tab bar on the board home, otherwise above the safe area. */
  readonly aboveTabBar?: boolean;
}

/** The bottom navigation bar's height above the safe area (64 pt items plus padding). */
const TAB_BAR = 72;

/**
 * App-level overlay: the S1 share confirmation for a saved-place detail (drawn only from values the detail already has; no
 * request of any kind when it opens) and the dark board toasts, announced once.
 */
export function CommunityOverlay({ session, aboveTabBar = false }: CommunityOverlayProps) {
  const snapshot = useCommunitySnapshot(session);
  const insets = useSafeAreaInsets();
  const card = snapshot.share;
  useEffect(() => { if (card) AccessibilityInfo.announceForAccessibility(translateText('이 카드를 커뮤니티에 공유할까요?')); }, [card]);
  return (
    <>
      <Modal visible={card !== null} transparent animationType="slide" onRequestClose={() => session.cancelShare()}>
        <Pressable style={styles.dim} onPress={() => session.cancelShare()} accessible={false} testID="community-share-scrim" />
        {card ? (
          <View style={[styles.sheet, { paddingBottom: insets.bottom + 16 }]} accessibilityViewIsModal testID="community-share-sheet">
            <View style={styles.grabber} />
            <TitleText style={styles.title} accessibilityRole="header">이 카드를 커뮤니티에 공유할까요?</TitleText>
            <Text style={styles.subtitle}>동네 게시판에 장소 이야기로 올라가요.</Text>
            {/* R22: drawn only from what the detail already has; opening the sheet makes no request, so no photo here. */}
            <View style={styles.card}>
              <View style={styles.cardThumb}><Icon name="pin" size={22} color={B.sub} /></View>
              <View style={styles.cardText}>
                <Text style={styles.cardName} numberOfLines={1} translate={false}>{card.name}</Text>
                <Text style={styles.cardMeta} numberOfLines={1} translate={false}>{placeLabel(card)}</Text>
              </View>
            </View>
            <View style={styles.privacy}>
              <Icon name="lock" size={15} color={B.sub} />
              <Text style={styles.privacyText}>내 메모·태그와 원본 링크는 공유되지 않아요</Text>
            </View>
            <View style={styles.actions}>
              <BrownButton variant="soft" label="취소" onPress={() => session.cancelShare()} style={styles.cancel} />
              <BrownButton label="글 쓰러 가기" busy={!!snapshot.pending.share} onPress={() => void session.confirmShare()}
                style={styles.confirm} testID="community-share-confirm" />
            </View>
          </View>
        ) : null}
      </Modal>
      <BoardToast notice={snapshot.notice} bottom={aboveTabBar ? insets.bottom + TAB_BAR + 8 : insets.bottom + 16} onAction={() => session.noticeAction()} onHide={() => session.dismissNotice()} />
    </>
  );
}

const styles = StyleSheet.create({
  dim: { flex: 1, backgroundColor: B.dim },
  sheet: { position: 'absolute', left: 0, right: 0, bottom: 0, backgroundColor: B.card, borderTopLeftRadius: 28, borderTopRightRadius: 28,
    paddingHorizontal: 20, paddingTop: 10, gap: 14 },
  grabber: { alignSelf: 'center', width: 40, height: 5, borderRadius: 3, backgroundColor: B.line },
  title: { fontSize: 22, color: B.ink, textAlign: 'center', marginTop: 6 },
  subtitle: { fontSize: 13, color: B.brown, textAlign: 'center', marginTop: -6 },
  card: { flexDirection: 'row', alignItems: 'center', gap: 12, backgroundColor: B.cream, borderRadius: 18, padding: 10 },
  cardThumb: { width: 52, height: 52, borderRadius: 12, backgroundColor: B.empty, alignItems: 'center', justifyContent: 'center' },
  cardText: { flex: 1, gap: 3 },
  cardName: { fontSize: 15, fontWeight: '700', color: B.ink },
  cardMeta: { fontSize: 12, color: B.sub },
  privacy: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6 },
  privacyText: { fontSize: 12, color: B.sub },
  actions: { flexDirection: 'row', gap: 10 },
  cancel: { flex: 1, borderRadius: 16, minHeight: 52 },
  confirm: { flex: 2, borderRadius: 16, minHeight: 52 },
});
