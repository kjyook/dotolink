import { useEffect, useRef, useState } from 'react';
import { Pressable, StyleSheet, TextInput, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { COMMUNITY_LIMITS } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import { commentBodyProblem } from '../model/format';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { Avatar } from './parts';
import { B } from './theme';
import { translateText } from '../../../components/ui/localization';

const ME = { avatar: null } as const;

/**
 * B8 comment bar under the thread: a cream pill input and "등록". Editing my comment loads its text with a "수정 중" strip.
 * The input is uncontrolled (keyed on `commentInput`) so Korean IME composition is never rewritten mid-word.
 */
export function CommentBar({ session, snapshot, postId, epoch }: {
  session: CommunitySession; snapshot: CommunitySnapshot; postId: string; epoch: number;
}) {
  const insets = useSafeAreaInsets();
  const edit = snapshot.commentEdit?.postId === postId ? snapshot.commentEdit : null;
  const text = useRef(edit?.body ?? '');
  const [ready, setReady] = useState(false);
  useEffect(() => { text.current = edit?.body ?? ''; setReady(false); }, [snapshot.commentInput]); // eslint-disable-line react-hooks/exhaustive-deps
  const busy = !!snapshot.pending[edit ? `comment-edit:${edit.commentId}` : `comment:${postId}`];
  const canSend = ready && !busy;
  const send = async () => {
    if (!canSend) return;
    if (await session.submitComment(postId, text.current)) setReady(false);
  };
  return (
    <View style={[styles.bar, { paddingBottom: Math.max(insets.bottom, 10) }]} testID="community-comment-bar">
      {edit ? (
        <View style={styles.editing}>
          <Text style={styles.editingText}>댓글 수정 중</Text>
          <Pressable onPress={() => session.cancelCommentEdit()} hitSlop={10} style={styles.editingCancelTarget} accessibilityRole="button"
            accessibilityLabel={translateText('댓글 수정 취소')} testID="community-comment-cancel">
            <Text style={styles.editingCancel}>취소</Text>
          </Pressable>
        </View>
      ) : null}
      <View style={styles.row}>
        <Avatar author={ME} epoch={epoch} size={32} />
        <TextInput
          key={`${postId}:${snapshot.commentInput}`}
          defaultValue={edit?.body ?? ''}
          onChangeText={value => { text.current = value; setReady(commentBodyProblem(value) === null && value.trim() !== (edit?.body ?? '').trim()); }}
          placeholder={translateText('따뜻한 댓글을 남겨 주세요')}
          placeholderTextColor={B.mute}
          multiline
          maxLength={COMMUNITY_LIMITS.commentBodyCodePoints}
          style={styles.input}
          accessibilityLabel={translateText(edit ? '댓글 수정' : '댓글 입력')}
          testID="community-comment-input"
        />
        <Pressable onPress={() => void send()} disabled={!canSend} hitSlop={8} style={styles.send} accessibilityRole="button"
          accessibilityLabel={translateText(edit ? '댓글 수정 등록' : '댓글 등록')} accessibilityState={{ disabled: !canSend, busy }} testID="community-comment-send">
          <Text style={[styles.sendText, { color: canSend ? B.brown : B.hint }]}>등록</Text>
        </Pressable>
      </View>
    </View>
  );
}

const styles = StyleSheet.create({
  bar: { backgroundColor: B.card, borderTopWidth: 1, borderTopColor: B.line, paddingTop: 10, paddingHorizontal: 16 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 10 },
  input: { flex: 1, backgroundColor: B.cream, borderRadius: 20, paddingHorizontal: 14, paddingTop: 11, paddingBottom: 11, fontSize: 14,
    color: B.ink, maxHeight: 110, minHeight: 40 },
  send: { minWidth: 44, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  sendText: { fontSize: 14, fontWeight: '700' },
  editing: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between' },
  editingText: { fontSize: 12, fontWeight: '700', color: B.sub },
  editingCancelTarget: { minHeight: 44, minWidth: 44, alignItems: 'flex-end', justifyContent: 'center' },
  editingCancel: { fontSize: 12, fontWeight: '700', color: B.brown },
});
