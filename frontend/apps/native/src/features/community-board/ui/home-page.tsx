import { useState } from 'react';
import { FlatList, Pressable, ScrollView, StyleSheet, View, type StyleProp, type TextStyle, type ViewStyle } from 'react-native';
import { Image } from 'expo-image';
import Svg, { Defs, LinearGradient, Rect, Stop } from 'react-native-svg';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { COMMUNITY_TOPICS, type CommunityBest, type CommunityPost } from '@pinpop/shared/community-board';
import { Text } from '../../../components/ui';
import { TitleText } from './title-text';
import { TOPIC_LABELS } from '../model/copy';
import { splitTitle } from '../model/format';
import type { CommunitySession, CommunitySnapshot } from '../model/session';
import { Icon } from './icons';
import { ActionSheet, AuthorRow, FeedSkeleton, FilterChip, KeepPill, PlaceThumb, RoundButton, StateCard, Stats, TopicBadge, placeLabel } from './parts';
import { B, TOPIC_TONE } from './theme';
import { translateText } from '../../../components/ui/localization';

const HERO = require('../../../../assets/community-board/board-hero.jpg') as number;
const HERO_HEIGHT = 330;

type Props = { session: CommunitySession; snapshot: CommunitySnapshot; epoch: number; onBack: () => void; bottomInset: number };

/** C1v2 / A2–A7: village hero, this week's BEST (0–3), topic chips and the newest-first feed above the tab bar. */
export function CommunityHomePage({ session, snapshot, epoch, onBack, bottomInset }: Props) {
  const insets = useSafeAreaInsets();
  const [menu, setMenu] = useState(false);
  const home = snapshot.home;
  const topic = home.topic;
  const header = (
    <View>
      <View style={styles.heroBackground} pointerEvents="none">
        <Image source={HERO} style={StyleSheet.absoluteFill} contentFit="cover" accessible={false} />
        <Svg style={StyleSheet.absoluteFill} width="100%" height="100%">
          <Defs>
            <LinearGradient id="community-hero-fade" x1="0" y1="0" x2="0" y2="1">
              <Stop offset="0" stopColor={B.cream} stopOpacity={0.15} />
              <Stop offset="0.55" stopColor={B.cream} stopOpacity={0.35} />
              <Stop offset="1" stopColor={B.cream} stopOpacity={1} />
            </LinearGradient>
          </Defs>
          <Rect x="0" y="0" width="100%" height="100%" fill="url(#community-hero-fade)" />
        </Svg>
      </View>
      <View style={[styles.topBar, { marginTop: insets.top + 8 }]}>
        <RoundButton icon="left" label="마을로 돌아가기" onPress={onBack} testID="community-back" />
        <View style={styles.topRight}>
        <RoundButton icon="more" label="게시판 메뉴" onPress={() => setMenu(true)} testID="community-home-menu" />
        <Pressable onPress={() => session.startCompose()} style={styles.write} accessibilityRole="button" accessibilityLabel={translateText('글쓰기')}
          hitSlop={6} testID="community-write">
          <Icon name="edit" size={15} color="#FFFFFF" />
          <Text style={styles.writeText}>글쓰기</Text>
        </Pressable>
        </View>
      </View>
      <Outlined text="동네 게시판" textStyle={styles.title} stroke={B.brown} width={2.5} style={styles.titleWrap} header />
      <Outlined text="이웃 다람쥐들이 다녀온 장소 이야기" textStyle={styles.subtitle} stroke={B.onBrown} width={1.5} style={styles.subtitleWrap} />
      {!snapshot.unavailable && home.best.length > 0 ? <BestSection best={home.best} session={session} snapshot={snapshot} epoch={epoch} /> : null}
      {snapshot.unavailable ? null : (
        <>
          <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={styles.chips}>
            <FilterChip label="전체" selected={topic === null} onPress={() => session.setTopic(null)} />
            {COMMUNITY_TOPICS.map(item => <FilterChip key={item} label={TOPIC_LABELS[item]} selected={topic === item} onPress={() => session.setTopic(item)} />)}
          </ScrollView>
          <View style={styles.sectionRow}>
            <TitleText style={styles.section} accessibilityRole="header">새로 올라온 이야기</TitleText>
            <View style={styles.sort} accessible accessibilityLabel={translateText('최신순')}>
              <Text style={styles.sortText}>최신순</Text>
              <Icon name="down" size={15} color={B.sub} />
            </View>
          </View>
        </>
      )}
    </View>
  );
  const topicLabel = topic ? TOPIC_LABELS[topic] : null;
  const empty = snapshot.unavailable ? (
    <StateCard testID="community-unavailable" icon="clock" title="동네 게시판을 준비 중이에요"
      body={'조금만 기다려 주세요. 준비가 끝나면 마을회관에서 바로 들어올 수 있어요.'} action="마을로 돌아가기" onAction={() => session.leave()} />
  ) : home.phase === 'loading' ? <FeedSkeleton />
    : home.phase === 'error' ? (
      <StateCard testID="community-error" icon="alert" title="게시판을 불러오지 못했어요" body="연결이 잠시 불안정해요. 잠시 후 다시 시도해 주세요."
        action="다시 시도" onAction={() => void session.refreshHome(true)} />
    ) : (
      <StateCard testID="community-empty" title={topicLabel ? `아직 ${topicLabel} 이야기가 없어요` : '아직 올라온 이야기가 없어요'}
        body={topic === null ? '내가 다녀온 장소를 처음으로 나눠 보세요.' : topic === 'FREE' ? '동네 이야기를 처음으로 나눠 보세요.'
          : `내가 다녀온 ${({ FOOD: '맛집을', CAFE: '카페를', PLAY: '놀거리를' } as const)[topic]} 처음으로 나눠 보세요.`}
        action="첫 이야기 쓰기" onAction={() => session.startCompose()} />
    );
  return (
    <>
    <FlatList
      style={styles.page}
      contentContainerStyle={{ paddingBottom: bottomInset + 24 }}
      data={!snapshot.unavailable && home.phase === 'ready' ? home.feed : []}
      keyExtractor={post => post.postId}
      ListHeaderComponent={header}
      renderItem={({ item }) => <FeedCard post={item} session={session} snapshot={snapshot} epoch={epoch} />}
      ListEmptyComponent={empty}
      ListFooterComponent={home.loadingMore ? <FeedSkeleton /> : null}
      onEndReached={() => void session.loadMore()}
      onEndReachedThreshold={0.6}
      testID="community-home"
    />
    <ActionSheet visible={menu} onClose={() => setMenu(false)} items={[{ icon: 'slash', label: '차단한 이웃', onPress: () => session.openBlocks() }]} />
    </>
  );
}

/** Sign-style Jua text with an outline (Figma: cream title with a chestnut stroke, ink subtitle with a cream stroke). */
function Outlined({ text, textStyle, stroke, width, style, header }: {
  text: string; textStyle: StyleProp<TextStyle>; stroke: string; width: number; style: StyleProp<ViewStyle>; header?: boolean;
}) {
  const steps = 16;
  return (
    <View style={style} accessible accessibilityRole={header ? 'header' : 'text'} accessibilityLabel={translateText(text)}>
      {Array.from({ length: steps }, (_, index) => {
        const angle = (index / steps) * Math.PI * 2;
        return (
          <TitleText key={index} accessible={false} importantForAccessibility="no"
            style={[textStyle, styles.stroke, { color: stroke, transform: [{ translateX: Math.cos(angle) * width }, { translateY: Math.sin(angle) * width }] }]}>
            {text}
          </TitleText>
        );
      })}
      <TitleText accessible={false} style={textStyle}>{text}</TitleText>
    </View>
  );
}

function BestSection({ best, session, snapshot, epoch }: { best: CommunityBest['items']; session: CommunitySession; snapshot: CommunitySnapshot; epoch: number }) {
  const [first, second, third] = best;
  if (!first) return null;
  return (
    <View style={styles.best} testID="community-best">
      <View style={styles.bestHead}>
        <TitleText style={styles.bestTitle} accessibilityRole="header">이번 주 BEST 장소</TitleText>
        <Text style={styles.meta12}>공감 많이 받은 글</Text>
      </View>
      <Pressable style={styles.bestFirst} onPress={() => session.openPost(first.post.postId)} accessibilityRole="button"
        accessibilityLabel={`${translateText('이번 주 1위')}, ${splitTitle(first.post.body).title}`}>
        <View style={styles.badges}>
          <View style={styles.rankPill}><Text style={styles.rankPillText}>이번 주 1위</Text></View>
          <TopicBadge topic={first.post.topic} large onCard />
        </View>
        <Text style={styles.bestFirstTitle} numberOfLines={2} translate={false}>{splitTitle(first.post.body).title}</Text>
        {splitTitle(first.post.body).rest ? <Text style={styles.body13} numberOfLines={2} translate={false}>{splitTitle(first.post.body).rest}</Text> : null}
        <PlaceRow post={first.post} session={session} snapshot={snapshot} white />
        <AuthorRow author={first.post.author} at={first.post.createdAt} serverTime={snapshot.home.serverTime} epoch={epoch}
          right={<Stats likes={first.post.reactions.like.count} comments={first.post.commentCount} liked={first.post.reactions.like.mine} />} />
      </Pressable>
      {second || third ? (
        <View style={styles.bestRest}>
          {second ? (
            <Pressable style={styles.bestSecond} onPress={() => session.openPost(second.post.postId)} accessibilityRole="button"
              accessibilityLabel={`${translateText('이번 주 2위')}, ${splitTitle(second.post.body).title}`}>
              <View style={styles.secondPhoto}>
                {second.post.places[0] ? (
                  <PlaceThumb session={session} snapshot={snapshot} postId={second.post.postId} place={second.post.places[0]} style={StyleSheet.absoluteFill} />
                ) : (
                  // BEST only ranks stories with a place (D4); a story without one still draws its topic instead of a photo.
                  <View style={[StyleSheet.absoluteFill, styles.secondTopic, { backgroundColor: TOPIC_TONE[second.post.topic].background }]}
                    testID="community-best-second-topic">
                    <Icon name="message" size={28} color={TOPIC_TONE[second.post.topic].color} />
                  </View>
                )}
                <View style={[styles.rankCircle, styles.rankCircleOnPhoto]}><Text style={styles.rankCircleText}>2</Text></View>
              </View>
              <View style={styles.secondBody}>
                <TopicBadge topic={second.post.topic} />
                <Text style={styles.smallTitle} numberOfLines={2} translate={false}>{splitTitle(second.post.body).title}</Text>
                <Stats likes={second.post.reactions.like.count} comments={second.post.commentCount} liked={second.post.reactions.like.mine} />
              </View>
            </Pressable>
          ) : <View style={styles.bestSlot} />}
          {third ? (
            <Pressable style={styles.bestThird} onPress={() => session.openPost(third.post.postId)} accessibilityRole="button"
              accessibilityLabel={`${translateText('이번 주 3위')}, ${splitTitle(third.post.body).title}`}>
              <View style={[styles.rankCircle, { backgroundColor: B.mint }]}><Text style={styles.rankCircleText}>3</Text></View>
              <TopicBadge topic={third.post.topic} onCard />
              <Text style={styles.smallTitle} numberOfLines={3} translate={false}>{splitTitle(third.post.body).title}</Text>
              {third.post.places[0]?.available ? <Text style={styles.thirdMeta} numberOfLines={2} translate={false}>{placeLabel(third.post.places[0])}</Text> : null}
              <View style={styles.grow} />
              <Stats likes={third.post.reactions.like.count} comments={third.post.commentCount} liked={third.post.reactions.like.mine} />
            </Pressable>
          ) : <View style={styles.bestSlot} />}
        </View>
      ) : null}
    </View>
  );
}

/** First attached place with the "+ 보관" pill (feed and BEST #1). */
function PlaceRow({ post, session, snapshot, white }: { post: CommunityPost; session: CommunitySession; snapshot: CommunitySnapshot; white?: boolean }) {
  const place = post.places[0];
  if (!place) return null;
  return (
    <View style={[styles.place, white ? styles.placeWhite : null]}>
      <PlaceThumb session={session} snapshot={snapshot} postId={post.postId} place={place} style={styles.placeThumb} />
      <View style={styles.placeText}>
        <Text style={styles.placeName} numberOfLines={1} translate={false}>{place.available ? place.name : translateText('장소 정보를 볼 수 없어요')}</Text>
        {place.available ? <Text style={styles.meta11} numberOfLines={1} translate={false}>{placeLabel(place)}{post.places.length > 1 ? ' ' + translateText(`외 ${post.places.length - 1}곳`) : ''}</Text> : null}
      </View>
      {place.available ? (
        <KeepPill saved={place.savedByMe} busy={!!snapshot.pending[`save:${post.postId}:${place.position}`]} name={place.name ?? ''}
          onPress={() => void session.savePlace(post, place.position)} />
      ) : null}
    </View>
  );
}

function FeedCard({ post, session, snapshot, epoch }: { post: CommunityPost; session: CommunitySession; snapshot: CommunitySnapshot; epoch: number }) {
  const { title, rest } = splitTitle(post.body);
  return (
    <Pressable style={styles.card} onPress={() => session.openPost(post.postId)} accessibilityRole="button"
      accessibilityLabel={`${translateText(TOPIC_LABELS[post.topic])} ${translateText('이야기')}, ${title}`} testID={`community-post-${post.postId}`}>
      <AuthorRow author={post.author} at={post.createdAt} serverTime={snapshot.home.serverTime} epoch={epoch} right={<TopicBadge topic={post.topic} />} />
      <Text style={styles.cardTitle} numberOfLines={2} translate={false}>{title}</Text>
      {rest ? <Text style={styles.body13} numberOfLines={2} translate={false}>{rest}</Text> : null}
      <PlaceRow post={post} session={session} snapshot={snapshot} />
      <View style={styles.cardFoot}>
        <Stats likes={post.reactions.like.count} comments={post.commentCount} liked={post.reactions.like.mine} />
        <View style={styles.wantToGo} accessible accessibilityLabel={translateText(`가보고 싶어요 ${post.reactions.wantToGo.count}개`)}>
          <Icon name="pin" size={15} color={B.brown} />
          <Text style={styles.wantToGoText}>가보고 싶어요</Text>
        </View>
      </View>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  page: { flex: 1, backgroundColor: B.cream },
  heroBackground: { position: 'absolute', top: 0, left: 0, right: 0, height: HERO_HEIGHT },
  topBar: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', paddingHorizontal: 16 },
  topRight: { flexDirection: 'row', alignItems: 'center', gap: 8 },
  write: { flexDirection: 'row', alignItems: 'center', gap: 4, backgroundColor: B.brown, borderRadius: 999, paddingLeft: 12, paddingRight: 14, paddingVertical: 8 },
  writeText: { fontSize: 13, fontWeight: '700', color: '#FFFFFF' },
  titleWrap: { marginTop: 16, marginLeft: 22, alignSelf: 'flex-start' },
  title: { fontSize: 40, lineHeight: 50, color: B.onBrown },
  stroke: { position: 'absolute', left: 0, top: 0 },
  subtitleWrap: { marginLeft: 24, marginTop: 4, alignSelf: 'flex-start' },
  subtitle: { fontSize: 16, lineHeight: 22, color: B.ink },
  chips: { gap: 8, paddingHorizontal: 16, paddingTop: 22 },
  sectionRow: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', marginHorizontal: 16, marginTop: 17, marginBottom: 14 },
  section: { fontSize: 18, color: B.ink },
  sort: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  sortText: { fontSize: 12, color: B.sub },
  best: { marginHorizontal: 12, marginTop: 22, backgroundColor: B.card, borderRadius: 28, paddingHorizontal: 14, paddingVertical: 16, gap: 12,
    shadowColor: B.brown, shadowOpacity: 0.1, shadowRadius: 10, shadowOffset: { width: 0, height: 6 }, elevation: 3 },
  bestHead: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' },
  bestTitle: { fontSize: 20, color: B.ink },
  bestFirst: { backgroundColor: B.orangeSoft, borderRadius: 20, padding: 14, gap: 10 },
  badges: { flexDirection: 'row', alignItems: 'center', gap: 6 },
  rankPill: { backgroundColor: B.orange, borderRadius: 999, paddingHorizontal: 10, paddingVertical: 4 },
  rankPillText: { fontSize: 12, fontWeight: '700', color: '#FFFFFF' },
  bestFirstTitle: { fontSize: 17, fontWeight: '700', color: B.ink },
  bestRest: { flexDirection: 'row', gap: 10 },
  bestSlot: { flex: 1 },
  bestSecond: { flex: 1, borderRadius: 20, borderWidth: 1, borderColor: B.line, backgroundColor: B.card, overflow: 'hidden' },
  secondPhoto: { height: 112, backgroundColor: B.empty },
  secondTopic: { alignItems: 'center', justifyContent: 'center' },
  secondBody: { paddingHorizontal: 12, paddingTop: 10, paddingBottom: 12, gap: 6 },
  bestThird: { flex: 1, borderRadius: 20, backgroundColor: B.mintSoft, padding: 12, gap: 8 },
  rankCircle: { width: 26, height: 26, borderRadius: 13, backgroundColor: B.brown, alignItems: 'center', justifyContent: 'center' },
  rankCircleOnPhoto: { position: 'absolute', left: 8, top: 8 },
  rankCircleText: { fontSize: 13, fontWeight: '700', color: '#FFFFFF' },
  smallTitle: { fontSize: 14, lineHeight: 19, fontWeight: '700', color: B.ink },
  thirdMeta: { fontSize: 12, lineHeight: 17, color: B.mintBody },
  grow: { flex: 1 },
  card: { marginHorizontal: 12, marginBottom: 12, backgroundColor: B.card, borderRadius: 22, paddingHorizontal: 16, paddingTop: 16, paddingBottom: 14, gap: 10 },
  cardTitle: { fontSize: 16, lineHeight: 22, fontWeight: '700', color: B.ink },
  body13: { fontSize: 13, lineHeight: 20, color: B.body },
  place: { flexDirection: 'row', alignItems: 'center', backgroundColor: B.cream, borderRadius: 16, padding: 8, gap: 10 },
  placeWhite: { backgroundColor: B.card },
  placeThumb: { width: 44, height: 44, borderRadius: 12 },
  placeText: { flex: 1, gap: 2 },
  placeName: { fontSize: 14, fontWeight: '700', color: B.ink },
  meta11: { fontSize: 11, color: B.sub },
  meta12: { fontSize: 12, color: B.sub },
  cardFoot: { flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center' },
  wantToGo: { flexDirection: 'row', alignItems: 'center', gap: 4 },
  wantToGoText: { fontSize: 12, fontWeight: '700', color: B.brown },
});
