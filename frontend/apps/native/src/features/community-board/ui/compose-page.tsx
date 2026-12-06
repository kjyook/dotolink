import { useEffect, useState } from 'react';
import { AccessibilityInfo, FlatList, KeyboardAvoidingView, Modal, Platform, Pressable, ScrollView, StyleSheet, TextInput, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { resolveNativeKakaoOtfFamily } from '@pinpop/design-system/native';
import { COMMUNITY_LIMITS, COMMUNITY_TOPICS, type CommunityAttachablePlace } from '@pinpop/shared/community-board';
import { usePageBack, type PageNavigation } from '../../../components/layout/page-navigation';
import { Text } from '../../../components/ui';
import { TitleText } from './title-text';
import { TOPIC_LABELS, UNSHAREABLE_COPY } from '../model/copy';
import { codePoints } from '../model/format';
import type { CommunitySession, CommunitySnapshot, ComposePlace } from '../model/session';
import { CardThumb, CardThumbs } from './card-thumbs';
import { Icon } from './icons';
import { AppBar, BrownButton, ConfirmDialog, PlaceThumb, Spinner, TopicPick, placeLabel } from './parts';
import { B } from './theme';
import { translateText } from '../../../components/ui/localization';

const REGULAR = resolveNativeKakaoOtfFamily(Platform.OS === 'ios' ? 'ios' : 'android', '400');
/** 수정 화면에서 더는 볼 수 없는 장소에는 session이 이름 자리에 이 안내를 넣는다. 그 밖의 이름은 콘텐츠다. */
const displayPlaceName = (name: string) => (name === '볼 수 없는 장소' ? translateText(name) : name);
const GUIDE = '장소 이름·카테고리·지역·대표 사진만 보여요. 내 메모와 원본 링크는 공유되지 않아요.';
/** R10: a story may carry no place, so the body prompt does not assume one. */
const BODY_PLACEHOLDER = '이웃에게 들려주고 싶은 이야기를 적어 주세요.\n첫 줄은 카드에서 굵게 보여요.';

type Props = { session: CommunitySession; snapshot: CommunitySnapshot; epoch: number; navigation?: PageNavigation };

/** C4b/C4c/S2/S4: topic chips, optional attached places (0–5), one body whose first line is bold, the guide and a counter. */
export function CommunityComposePage({ session, snapshot, epoch, navigation }: Props) {
  const compose = snapshot.compose;
  const [leaving, setLeaving] = useState<null | ((commit: () => void) => void)>(null);
  const dirty = !!compose && (compose.mode === 'edit' || compose.body.trim().length > 0 || compose.places.length > (compose.origin === 'share' ? 1 : 0));
  const back = usePageBack(navigation, {
    onBack: () => session.back(),
    guarded: dirty,
    confirmBack: accept => setLeaving(() => accept),
    disabled: compose?.submitting,
  });
  useEffect(() => { if (compose?.error) AccessibilityInfo.announceForAccessibility(translateText(compose.error)); }, [compose?.error]);
  if (!compose) return <View style={styles.page} />;
  const edit = compose.mode === 'edit';
  const count = codePoints(compose.body.trim());
  const canSubmit = session.canSubmit();
  const canAdd = !edit && compose.places.length < COMMUNITY_LIMITS.placesPerPost;
  return (
    <KeyboardAvoidingView style={styles.page} behavior={Platform.OS === 'ios' ? 'padding' : undefined} testID="community-compose">
      <AppBar title={edit ? '장소 이야기 수정' : '장소 이야기 쓰기'} leading="x" onBack={back} right={
        <Pressable onPress={() => void session.submit()} disabled={!canSubmit} hitSlop={6}
          style={[styles.submit, canSubmit ? null : styles.submitOff]} accessibilityRole="button" accessibilityLabel={translateText(edit ? '저장' : '올리기')}
          accessibilityState={{ disabled: !canSubmit, busy: compose.submitting }} testID="community-submit">
          <Text style={styles.submitText}>{compose.submitting ? (edit ? '저장 중' : '올리는 중') : edit ? '저장' : '올리기'}</Text>
        </Pressable>
      } />
      <CardThumbs cardIds={compose.places.flatMap(place => (place.cardId ? [place.cardId] : []))} epoch={epoch}>
        <ScrollView contentContainerStyle={styles.content} keyboardShouldPersistTaps="handled">
          <Text style={styles.label}>어떤 이야기인가요?</Text>
          <View style={styles.chips}>
            {COMMUNITY_TOPICS.map(topic => (
              <TopicPick key={topic} label={TOPIC_LABELS[topic]} selected={compose.topic === topic} onPress={() => session.editCompose({ topic })} />
            ))}
          </View>
          {/* R10: places are optional; an edit keeps its places, so a story posted without one shows no place section. */}
          {!edit ? <Text style={styles.label}>공유할 장소(선택)</Text> : compose.places.length > 0 ? <Text style={styles.label}>공유할 장소</Text> : null}
          {compose.places.map((place, index) => (
            <AttachedPlace key={place.cardId ?? `edit-${index}`} place={place} removable={!edit} onRemove={() => session.removePlace(index)}
              thumb={edit && compose.postId && snapshot.posts[compose.postId]?.post?.places[index]
                ? <PlaceThumb session={session} snapshot={snapshot} postId={compose.postId} place={snapshot.posts[compose.postId]!.post!.places[index]!} style={styles.thumb} />
                : <CardThumb cardId={place.cardId} style={styles.thumb} muted={!place.shareable} />} />
          ))}
          {edit && compose.places.length > 0 ? (
            <View style={styles.info}>
              <Icon name="alert" size={15} color={B.sub} />
              <Text style={styles.infoText}>장소는 바꿀 수 없어요. 바꾸려면 삭제한 뒤 새로 올려 주세요.</Text>
            </View>
          ) : null}
          {canAdd ? (
            <Pressable onPress={() => void session.openAttach()} style={styles.add} accessibilityRole="button" testID="community-attach">
              <Icon name="plus" size={15} color={B.brown} />
              <Text style={styles.addText}>{compose.places.length === 0 ? '보관함에서 장소 담기' : '보관함에서 장소 더 담기'}</Text>
            </Pressable>
          ) : null}
          {/* Uncontrolled so Korean IME composition is never interrupted; a refetched revision remounts it. */}
          <TextInput
            key={`${compose.postId ?? 'new'}:${compose.revision}`}
            defaultValue={compose.body}
            onChangeText={body => session.editCompose({ body })}
            placeholder={translateText(BODY_PLACEHOLDER)}
            placeholderTextColor={B.hint}
            multiline
            editable={!compose.submitting}
            maxLength={COMMUNITY_LIMITS.postBodyCodePoints * 2}
            style={[styles.input, { fontFamily: REGULAR }]}
            accessibilityLabel={translateText('이야기 본문. 첫 줄은 카드에서 굵게 보여요')}
            testID="community-body"
          />
          <View style={styles.guide}>
            <Icon name="lock" size={15} color={B.sub} />
            <Text style={styles.guideText}>{GUIDE}</Text>
          </View>
          <Text style={[styles.counter, count > COMMUNITY_LIMITS.postBodyCodePoints ? styles.over : null]}>
            {count} / {COMMUNITY_LIMITS.postBodyCodePoints}
          </Text>
        </ScrollView>
      </CardThumbs>
      <AttachSheet session={session} snapshot={snapshot} epoch={epoch} />
      <ConfirmDialog visible={leaving !== null} title="작성을 그만둘까요?" body="쓰던 내용은 저장되지 않아요." confirm="그만두기"
        onCancel={() => setLeaving(null)} onConfirm={() => { const accept = leaving; setLeaving(null); accept?.(() => session.back()); }} />
    </KeyboardAvoidingView>
  );
}

function AttachedPlace({ place, removable, onRemove, thumb }: { place: ComposePlace; removable: boolean; onRemove: () => void; thumb: React.ReactNode }) {
  const blocked = !place.shareable;
  return (
    <View style={[styles.place, blocked ? styles.placeBlocked : null]}>
      {thumb}
      <View style={styles.placeText}>
        <Text style={[styles.placeName, blocked ? styles.placeNameBlocked : null]} numberOfLines={1} translate={false}>{displayPlaceName(place.name)}</Text>
        <Text style={[styles.placeMeta, blocked ? styles.reason : null]} numberOfLines={1} translate={false}>
          {place.reason ? translateText(UNSHAREABLE_COPY[place.reason]) : placeLabel(place)}
        </Text>
      </View>
      {removable ? (
        <Pressable onPress={onRemove} hitSlop={11} accessibilityRole="button" accessibilityLabel={`${displayPlaceName(place.name)} ${translateText('빼기')}`}>
          <Icon name="x" size={22} color={B.ink} />
        </Pressable>
      ) : null}
    </View>
  );
}

/** C5v2: tick saved places (newest first); unshareable ones are locked; "n곳 담기" adds them together. */
function AttachSheet({ session, snapshot, epoch }: { session: CommunitySession; snapshot: CommunitySnapshot; epoch: number }) {
  const insets = useSafeAreaInsets();
  const attach = snapshot.attach;
  const attached = new Set(snapshot.compose?.places.map(place => place.cardId));
  const picked = new Set(attach.selected.map(item => item.cardId));
  const total = (snapshot.compose?.places.length ?? 0) + attach.selected.length;
  useEffect(() => { if (attach.open) AccessibilityInfo.announceForAccessibility(translateText('내 보관함에서 고르기')); }, [attach.open]);
  return (
    <Modal visible={attach.open} transparent animationType="slide" onRequestClose={() => session.closeAttach()}>
      <Pressable style={styles.dim} onPress={() => session.closeAttach()} accessible={false} />
      <View style={styles.sheet} accessibilityViewIsModal testID="community-attach-sheet">
        <View style={styles.grabber} />
        <View style={styles.sheetHead}>
          <TitleText style={styles.sheetTitle} accessibilityRole="header">내 보관함에서 고르기</TitleText>
          <Text style={styles.sheetCount}>{total} / {COMMUNITY_LIMITS.placesPerPost}</Text>
        </View>
        <Text style={styles.sheetHint}>최근 저장한 순서예요. 공개 장소만 공유할 수 있어요.</Text>
        <CardThumbs cardIds={attach.items.map(item => item.cardId)} epoch={epoch} active={attach.open}>
          <FlatList
            data={attach.phase === 'ready' ? attach.items : []}
            keyExtractor={item => item.cardId}
            renderItem={({ item }) => (
              <AttachRow item={item} attached={attached.has(item.cardId)} picked={picked.has(item.cardId)} onToggle={() => session.togglePick(item)} />
            )}
            ListEmptyComponent={attach.phase === 'loading' ? <Spinner /> : (
              <Text style={styles.sheetEmpty}>{attach.phase === 'error' ? '장소를 불러오지 못했어요' : '보관한 장소가 없어요'}</Text>
            )}
            onEndReached={() => void session.loadMoreAttachable()}
            style={styles.sheetList}
          />
        </CardThumbs>
        <View style={[styles.sheetFoot, { paddingBottom: insets.bottom + 14 }]}>
          <BrownButton label={attach.selected.length > 0 ? `${attach.selected.length}곳 담기` : '장소를 골라 주세요'} disabled={attach.selected.length === 0}
            onPress={() => session.confirmPicks()} style={styles.sheetButton} testID="community-attach-confirm" />
        </View>
      </View>
    </Modal>
  );
}

function AttachRow({ item, attached, picked, onToggle }: { item: CommunityAttachablePlace; attached: boolean; picked: boolean; onToggle: () => void }) {
  const locked = !item.shareable;
  const on = picked || attached;
  return (
    <Pressable onPress={onToggle} disabled={locked || attached} style={[styles.row, on ? styles.rowOn : null]} accessibilityRole="checkbox"
      accessibilityState={{ checked: on, disabled: locked || attached }}
      accessibilityLabel={`${item.name}${item.reason ? `, ${translateText(UNSHAREABLE_COPY[item.reason])}` : attached ? ', ' + translateText('이미 담음') : ''}`}>
      <CardThumb cardId={item.cardId} style={styles.rowThumb} muted={locked} />
      <View style={styles.placeText}>
        <Text style={[styles.placeName, locked ? styles.lockedName : null]} numberOfLines={1} translate={false}>{item.name}</Text>
        <Text style={[styles.placeMeta, locked ? styles.lockedMeta : null]} numberOfLines={1} translate={false}>{item.reason ? translateText(UNSHAREABLE_COPY[item.reason]) : placeLabel(item)}</Text>
      </View>
      {locked ? <Icon name="lock" size={18} color={B.hint} /> : (
        <View style={[styles.check, on ? styles.checkOn : null]}>{on ? <Icon name="check" size={16} color="#FFFFFF" strokeWidth={3} /> : null}</View>
      )}
    </Pressable>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: B.card },
  content: { paddingHorizontal: 20, paddingTop: 12, paddingBottom: 40, gap: 16 },
  label: { fontSize: 13, fontWeight: '700', color: B.sub },
  chips: { flexDirection: 'row', gap: 8, flexWrap: 'wrap' },
  submit: { backgroundColor: B.brown, borderRadius: 999, paddingHorizontal: 16, paddingVertical: 8 },
  submitOff: { backgroundColor: B.line },
  submitText: { fontSize: 14, fontWeight: '700', color: '#FFFFFF' },
  place: { flexDirection: 'row', alignItems: 'center', gap: 12, backgroundColor: B.cream, borderRadius: 18, paddingLeft: 10, paddingRight: 14, paddingVertical: 10 },
  placeBlocked: { backgroundColor: B.coralSoft },
  thumb: { width: 56, height: 56, borderRadius: 14 },
  placeText: { flex: 1, gap: 3 },
  placeName: { fontSize: 15, fontWeight: '700', color: B.ink },
  placeNameBlocked: { color: B.hint },
  placeMeta: { fontSize: 12, color: B.sub },
  reason: { color: B.coral, fontWeight: '700' },
  info: { flexDirection: 'row', gap: 6, alignItems: 'center', backgroundColor: B.guide, borderRadius: 14, paddingHorizontal: 14, paddingVertical: 12 },
  infoText: { flex: 1, fontSize: 12, color: B.sub, lineHeight: 18 },
  add: { flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 5, minHeight: 46, borderRadius: 18, borderWidth: 1.5,
    borderStyle: 'dashed', borderColor: B.line },
  addText: { fontSize: 14, fontWeight: '700', color: B.brown },
  input: { minHeight: 170, fontSize: 15, lineHeight: 24, color: B.ink, textAlignVertical: 'top', padding: 0 },
  guide: { flexDirection: 'row', gap: 5, alignItems: 'center', backgroundColor: B.guide, borderRadius: 14, paddingHorizontal: 14, paddingVertical: 12 },
  guideText: { flex: 1, fontSize: 12, lineHeight: 18, color: B.sub },
  counter: { fontSize: 12, color: B.mute },
  over: { color: B.coral, fontWeight: '700' },
  dim: { flex: 1, backgroundColor: B.dim },
  sheet: { position: 'absolute', left: 0, right: 0, bottom: 0, height: '83%', backgroundColor: B.card, borderTopLeftRadius: 28,
    borderTopRightRadius: 28, paddingTop: 10, alignItems: 'stretch' },
  grabber: { alignSelf: 'center', width: 40, height: 5, borderRadius: 3, backgroundColor: B.line },
  sheetHead: { flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', paddingHorizontal: 20, paddingTop: 16, paddingBottom: 8 },
  sheetTitle: { fontSize: 20, color: B.ink },
  sheetCount: { fontSize: 14, fontWeight: '700', color: B.brown },
  sheetHint: { fontSize: 12, color: B.sub, paddingHorizontal: 20, paddingBottom: 10 },
  sheetList: { flex: 1, paddingHorizontal: 12 },
  sheetEmpty: { fontSize: 13, color: B.sub, textAlign: 'center', paddingVertical: 32 },
  sheetFoot: { paddingHorizontal: 20, paddingTop: 12 },
  sheetButton: { borderRadius: 16, minHeight: 52 },
  row: { flexDirection: 'row', alignItems: 'center', gap: 12, borderRadius: 16, paddingHorizontal: 8, paddingVertical: 10 },
  rowOn: { backgroundColor: B.picked },
  rowThumb: { width: 52, height: 52, borderRadius: 12 },
  lockedName: { color: B.hint },
  lockedMeta: { color: '#B59C88' },
  check: { width: 24, height: 24, borderRadius: 8, borderWidth: 1.5, borderColor: B.line, backgroundColor: B.card, alignItems: 'center', justifyContent: 'center' },
  checkOn: { backgroundColor: B.brown, borderColor: B.brown },
});
