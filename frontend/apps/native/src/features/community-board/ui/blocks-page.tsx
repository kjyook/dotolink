import { FlatList, Pressable, StyleSheet, View } from 'react-native';
import type { CommunityBlock } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { AppBar, Avatar, Spinner, StateCard } from './parts';
import { B } from './theme';
import { translateText } from '../../../components/ui/localization';

/** D4 차단한 이웃: newest first, 30 per page, each with "차단 해제". */
export function CommunityBlocksPage({ session, snapshot, epoch, onBack }: {
  session: CommunitySession; snapshot: CommunitySnapshot; epoch: number; onBack: () => void;
}) {
  const blocks = snapshot.blocks;
  return (
    <View style={styles.page} testID="community-blocks">
      <AppBar title="차단한 이웃" onBack={onBack} />
      <FlatList
        data={blocks.phase === 'ready' ? blocks.items : []}
        keyExtractor={item => item.blockId}
        contentContainerStyle={styles.content}
        ListHeaderComponent={<Text style={styles.guide}>차단한 이웃의 글과 댓글은 동네 게시판에서 보이지 않아요. 최대 500명까지 차단할 수 있어요.</Text>}
        renderItem={({ item }) => <BlockRow block={item} epoch={epoch} busy={!!snapshot.pending[`unblock:${item.blockId}`]}
          onUnblock={() => void session.unblock(item.blockId)} />}
        ItemSeparatorComponent={() => <View style={styles.divider} />}
        ListEmptyComponent={blocks.phase === 'loading' ? <Spinner /> : blocks.phase === 'error' ? (
          <StateCard icon="alert" title="목록을 불러오지 못했어요" body="연결이 잠시 불안정해요. 잠시 후 다시 시도해 주세요." action="다시 시도"
            onAction={() => void session.loadBlocks()} />
        ) : <Text style={styles.empty} testID="community-blocks-empty">차단한 이웃이 없어요</Text>}
        ListFooterComponent={blocks.loadingMore ? <Spinner /> : null}
        onEndReached={() => void session.loadMoreBlocks()}
      />
    </View>
  );
}

function BlockRow({ block, epoch, busy, onUnblock }: { block: CommunityBlock; epoch: number; busy: boolean; onUnblock: () => void }) {
  return (
    <View style={styles.row}>
      <Avatar author={block} epoch={epoch} size={40} />
      <Text style={styles.name} numberOfLines={1} translate={false}>{block.displayName}</Text>
      <Pressable onPress={onUnblock} disabled={busy} style={[styles.unblock, busy ? styles.busy : null]} accessibilityRole="button"
        accessibilityLabel={`${block.displayName} ${translateText('차단 해제')}`} accessibilityState={{ disabled: busy, busy }} testID={`community-unblock-${block.blockId}`}>
        <Text style={styles.unblockText}>차단 해제</Text>
      </Pressable>
    </View>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: B.card },
  content: { paddingHorizontal: 20, paddingTop: 8, paddingBottom: 40 },
  guide: { fontSize: 13, lineHeight: 20, color: B.sub, paddingBottom: 4 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, paddingVertical: 16 },
  name: { flex: 1, fontSize: 15, fontWeight: '700', color: B.ink },
  unblock: { borderRadius: 999, borderWidth: 1.5, borderColor: B.line, backgroundColor: B.card, paddingHorizontal: 14, minHeight: 44, justifyContent: 'center' },
  busy: { opacity: 0.45 },
  unblockText: { fontSize: 13, fontWeight: '700', color: B.brown },
  divider: { height: 1, backgroundColor: '#F1EBE3' },
  empty: { fontSize: 13, color: B.sub, paddingVertical: 32, textAlign: 'center' },
});
