import { useState } from 'react';
import { FlatList, KeyboardAvoidingView, Platform, Pressable, StyleSheet, View } from 'react-native';
import type { CommunityComment, CommunityPlace, CommunityPost, CommunityReaction } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import { TitleText } from './title-text';
import { relativeTime, splitTitle } from '../model/format';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { Icon } from './icons';
import { CommentBar } from './comment-bar';
import { ActionSheet, AppBar, AuthorRow, Avatar, BrownButton, ConfirmDialog, PlaceThumb, Spinner, StateCard, TopicBadge, placeLabel } from './parts';
import { ReportSheet } from './report-sheet';
import { B } from './theme';
import { translateText } from '../../../components/ui/localization';

type Props = { session: CommunitySession; snapshot: CommunitySnapshot; postId: string; epoch: number; onBack: () => void };

/** A neighbor to block: the author of the post, or of one of its comments. */
type BlockAsk = Readonly<{ displayName: string; commentId: string | null }>;

/** C2v2 / B2–B8, C11 / D1–D3: the story, place cards, reactions, the thread with its comment bar, and report or block. */
export function CommunityPostPage({ session, snapshot, postId, epoch, onBack }: Props) {
  const [menu, setMenu] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [commentMenu, setCommentMenu] = useState<CommunityComment | null>(null);
  const [deleteComment, setDeleteComment] = useState<CommunityComment | null>(null);
  const [blockAsk, setBlockAsk] = useState<BlockAsk | null>(null);
  const state = snapshot.posts[postId];
  const post = state?.post ?? null;
  const right = post ? (
    <Pressable onPress={() => setMenu(true)} hitSlop={11} accessibilityRole="button" accessibilityLabel={translateText(post.author.isMe ? '내 글 메뉴' : '이웃 글 메뉴')}
      testID="community-post-menu">
      <Icon name="more" size={22} color={B.ink} />
    </Pressable>
  ) : null;
  if (!post) {
    return (
      <View style={styles.page}>
        <AppBar title="동네 게시판" onBack={onBack} />
        {state?.phase === 'error'
          ? <View style={styles.stateWrap}><StateCard icon="alert" title="글을 불러오지 못했어요" body="연결이 잠시 불안정해요. 잠시 후 다시 시도해 주세요."
            action="다시 시도" onAction={() => void session.loadPost(postId)} /></View>
          : <Spinner />}
      </View>
    );
  }
  const { title: headline, rest } = splitTitle(post.body);
  const postMenu = post.author.isMe ? [
    { icon: 'pencil' as const, label: '수정하기', onPress: () => session.startEdit(post) },
    { icon: 'trash' as const, label: '삭제하기', danger: true, onPress: () => setConfirmDelete(true) },
  ] : [
    { icon: 'flag' as const, label: '신고하기', onPress: () => session.openReport({ kind: 'POST', postId }) },
    { icon: 'slash' as const, label: '이 이웃 차단하기', danger: true, onPress: () => setBlockAsk({ displayName: post.author.displayName, commentId: null }) },
  ];
  const commentItems = (comment: CommunityComment) => comment.author.isMe ? [
    { icon: 'edit' as const, label: '수정', onPress: () => session.startCommentEdit(postId, comment) },
    { icon: 'trash' as const, label: '삭제', danger: true, onPress: () => setDeleteComment(comment) },
  ] : [
    { icon: 'flag' as const, label: '신고하기', onPress: () => session.openReport({ kind: 'COMMENT', postId, commentId: comment.commentId }) },
    { icon: 'slash' as const, label: '이 이웃 차단하기', danger: true,
      onPress: () => setBlockAsk({ displayName: comment.author.displayName, commentId: comment.commentId }) },
  ];
  return (
    <KeyboardAvoidingView style={styles.page} behavior={Platform.OS === 'ios' ? 'padding' : undefined} testID="community-post">
      <AppBar title="동네 게시판" onBack={onBack} right={right} />
      <FlatList
        data={state?.commentsPhase === 'ready' ? state.comments : []}
        keyExtractor={comment => comment.commentId}
        ListHeaderComponent={
          <View style={styles.content}>
            {post.review ? (
              <View style={styles.review} accessible accessibilityLiveRegion="polite">
                <Icon name="alert" size={16} color={B.orange} />
                <Text style={styles.reviewText}>신고가 접수돼 검토 중이에요. 확인이 끝날 때까지 다른 이웃에게는 보이지 않아요.</Text>
              </View>
            ) : null}
            <TopicBadge topic={post.topic} large />
            <AuthorRow author={post.author} at={post.createdAt} serverTime={state?.serverTime ?? ''} epoch={epoch} size={32} />
            <Text style={styles.headline} selectable translate={false}>{headline}</Text>
            {rest ? <Text style={styles.body} selectable translate={false}>{rest}</Text> : null}
            {post.places.map(place => <PlaceCard key={place.position} post={post} place={place} session={session} snapshot={snapshot} />)}
            <Reactions post={post} session={session} snapshot={snapshot} />
            <View style={styles.divider} />
            <TitleText style={styles.commentsTitle} accessibilityRole="header">댓글 {post.commentCount}</TitleText>
            {state?.commentsPhase === 'loading' ? <Spinner /> : null}
            {state?.commentsPhase === 'error' ? <Text style={styles.meta}>댓글을 불러오지 못했어요</Text> : null}
            {state?.commentsPhase === 'ready' && state.comments.length === 0 ? <Text style={styles.meta}>아직 댓글이 없어요</Text> : null}
          </View>
        }
        renderItem={({ item }) => <CommentRow comment={item} postAuthor={post.author.displayName} serverTime={state?.serverTime ?? ''} epoch={epoch}
          onMenu={() => setCommentMenu(item)} />}
        keyboardShouldPersistTaps="handled"
        onEndReached={() => void session.loadMoreComments(postId)}
        ListFooterComponent={<View style={styles.footer} />}
      />
      {post.review ? null : <CommentBar session={session} snapshot={snapshot} postId={postId} epoch={epoch} />}
      <ActionSheet visible={menu} onClose={() => setMenu(false)} items={postMenu} />
      <ActionSheet visible={commentMenu !== null} onClose={() => setCommentMenu(null)} items={commentMenu ? commentItems(commentMenu) : []} />
      <ReportSheet session={session} snapshot={snapshot} />
      <ConfirmDialog visible={confirmDelete} title="장소 이야기를 삭제할까요?" body="삭제하면 댓글과 공감도 함께 사라지고 되돌릴 수 없어요."
        confirm="삭제" onCancel={() => setConfirmDelete(false)} onConfirm={() => { setConfirmDelete(false); void session.deletePost(post.postId); }} />
      <ConfirmDialog visible={deleteComment !== null} title="댓글을 삭제할까요?" body="삭제한 댓글은 되돌릴 수 없어요."
        confirm="삭제" onCancel={() => setDeleteComment(null)}
        onConfirm={() => { const target = deleteComment; setDeleteComment(null); if (target) void session.deleteComment(postId, target.commentId); }} />
      <ConfirmDialog visible={blockAsk !== null} title={`${blockAsk?.displayName ?? ''}님을 차단할까요?`}
        body="이 이웃의 장소 이야기와 댓글이 내 화면에서 보이지 않아요. 상대에게는 알리지 않아요." confirm="차단하기" onCancel={() => setBlockAsk(null)}
        onConfirm={() => {
          const target = blockAsk;
          setBlockAsk(null);
          if (target) void session.block(postId, target.commentId ? { commentId: target.commentId } : { postId });
        }} />
    </KeyboardAvoidingView>
  );
}

function PlaceCard({ post, place, session, snapshot }: { post: CommunityPost; place: CommunityPlace; session: CommunitySession; snapshot: CommunitySnapshot }) {
  if (!place.available) {
    return (
      <View style={styles.placeCard} testID="community-place-missing">
        <View style={styles.missingPhoto} />
        <View style={styles.missingBody}>
          <View style={styles.missingTitle}><Icon name="alert" size={15} color={B.sub} /><Text style={styles.missingText}>장소 정보를 볼 수 없어요</Text></View>
          <Text style={styles.missingDetail}>장소 정보 제공이 끝났거나 더 이상 공개하지 않는 장소예요.</Text>
        </View>
      </View>
    );
  }
  const busy = !!snapshot.pending[`save:${post.postId}:${place.position}`];
  return (
    <View style={styles.placeCard}>
      {place.thumbnailAvailable ? <PlaceThumb session={session} snapshot={snapshot} postId={post.postId} place={place} style={styles.photo} /> : null}
      <View style={styles.placeBody}>
        <View>
          <Text style={styles.placeName} translate={false}>{place.name}</Text>
          <Text style={styles.placeMeta} translate={false}>{placeLabel(place)}</Text>
        </View>
        {place.savedByMe
          ? <BrownButton variant="outline" icon="check" label="보관됨" disabled onPress={() => undefined} style={styles.savedButton} />
          : <BrownButton icon="bookmark" label="내 보관함에 담기" busy={busy} onPress={() => void session.savePlace(post, place.position)}
              testID={`community-save-${place.position}`} />}
      </View>
    </View>
  );
}

function Reactions({ post, session, snapshot }: { post: CommunityPost; session: CommunitySession; snapshot: CommunitySnapshot }) {
  const toggle = (kind: CommunityReaction, label: string, count: number, mine: boolean) => {
    const like = kind === 'LIKE';
    const on = mine;
    return (
      <Pressable onPress={() => void session.react(post, kind)} disabled={!!snapshot.pending[`react:${post.postId}:${kind}`]}
        style={[styles.reaction, on ? (like ? styles.likeOn : styles.wantOn) : null]} accessibilityRole="button"
        accessibilityLabel={translateText(`${label} ${count}`)} accessibilityState={{ selected: on }} testID={`community-react-${kind}`}>
        <Icon name={like ? 'heart' : 'pin'} size={15} color={like ? B.coral : B.brown} fill={on && like ? B.coral : 'none'} />
        <Text style={[styles.reactionText, { color: like ? B.coral : B.brown }]}>{label} {count}</Text>
      </Pressable>
    );
  };
  return (
    <View style={styles.reactions}>
      {toggle('LIKE', '공감', post.reactions.like.count, post.reactions.like.mine)}
      {toggle('WANT_TO_GO', '가보고 싶어요', post.reactions.wantToGo.count, post.reactions.wantToGo.mine)}
    </View>
  );
}

/** One comment; a long press (or the screen-reader action) opens its menu: mine edit/delete, a neighbor's report/block. */
function CommentRow({ comment, postAuthor, serverTime, epoch, onMenu }: {
  comment: CommunityComment; postAuthor: string; serverTime: string; epoch: number; onMenu: () => void;
}) {
  const when = relativeTime(comment.createdAt, serverTime);
  const byAuthor = comment.author.displayName === postAuthor;
  const menuLabel = comment.author.isMe ? '내 댓글 메뉴' : '댓글 신고·차단 메뉴';
  return (
    <Pressable style={styles.comment} onLongPress={onMenu} delayLongPress={350} accessible
      accessibilityLabel={`${comment.author.displayName}${byAuthor ? ', ' + translateText('작성자') : ''}, ${translateText(when)}, ${comment.body}`}
      accessibilityActions={[{ name: 'menu', label: translateText(menuLabel) }]} onAccessibilityAction={event => { if (event.nativeEvent.actionName === 'menu') onMenu(); }}
      testID={`community-comment-${comment.commentId}`}>
      <Avatar author={comment.author} epoch={epoch} size={30} />
      <View style={styles.commentText}>
        <View style={styles.commentHead}>
          <Text style={styles.commentName} translate={false}>{comment.author.displayName}</Text>
          <Text style={styles.time}>{when}</Text>
          {byAuthor ? <View style={styles.authorTag}><Text style={styles.authorTagText}>작성자</Text></View> : null}
        </View>
        {comment.review ? <Text style={styles.commentReview}>검토 중인 댓글이에요. 나에게만 보여요.</Text> : null}
        <Text style={styles.commentBody} translate={false}>{comment.body}</Text>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: B.card },
  stateWrap: { paddingTop: 24, backgroundColor: B.cream, flex: 1 },
  content: { paddingHorizontal: 20, paddingTop: 8, paddingBottom: 6, gap: 14 },
  review: { flexDirection: 'row', gap: 8, backgroundColor: B.orangeSoft, borderRadius: 14, padding: 12, alignItems: 'flex-start' },
  reviewText: { flex: 1, fontSize: 12, lineHeight: 18, color: B.brown },
  headline: { fontSize: 18, lineHeight: 26, fontWeight: '700', color: B.ink },
  body: { fontSize: 15, lineHeight: 24, color: B.body, marginTop: -6 },
  placeCard: { borderRadius: 22, backgroundColor: B.cream, overflow: 'hidden' },
  photo: { width: '100%', height: 170 },
  placeBody: { paddingHorizontal: 16, paddingTop: 14, paddingBottom: 16, gap: 12 },
  placeName: { fontSize: 17, fontWeight: '700', color: B.ink },
  placeMeta: { fontSize: 12, color: B.sub, marginTop: 3 },
  savedButton: { opacity: 1 },
  missingPhoto: { height: 120, backgroundColor: B.empty },
  missingBody: { padding: 16, gap: 4 },
  missingTitle: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  missingText: { fontSize: 13, fontWeight: '700', color: B.sub },
  missingDetail: { fontSize: 11, color: B.mute },
  reactions: { flexDirection: 'row', gap: 10, flexWrap: 'wrap' },
  reaction: { flexDirection: 'row', alignItems: 'center', gap: 5, borderRadius: 999, borderWidth: 1.5, borderColor: B.line, backgroundColor: B.card,
    paddingHorizontal: 16, minHeight: 44 },
  likeOn: { borderColor: B.coral, backgroundColor: B.coralSoft },
  wantOn: { borderColor: B.brown, backgroundColor: B.tan },
  reactionText: { fontSize: 14, fontWeight: '700' },
  divider: { height: 8, borderRadius: 4, backgroundColor: B.cream },
  commentsTitle: { fontSize: 18, color: B.ink },
  meta: { fontSize: 13, color: B.sub },
  comment: { flexDirection: 'row', gap: 10, paddingHorizontal: 20, paddingVertical: 7 },
  commentText: { flex: 1, gap: 4 },
  commentHead: { flexDirection: 'row', alignItems: 'center', gap: 6, flexWrap: 'wrap' },
  commentName: { fontSize: 13, fontWeight: '700', color: B.ink },
  time: { fontSize: 11, color: B.sub },
  authorTag: { backgroundColor: B.tan, borderRadius: 999, paddingHorizontal: 6, paddingVertical: 2 },
  authorTagText: { fontSize: 10, fontWeight: '700', color: B.brown },
  commentReview: { fontSize: 12, color: B.orange, fontWeight: '700' },
  commentBody: { fontSize: 14, lineHeight: 21, color: B.body },
  footer: { height: 40 },
});
