import { FeedbackModal, FeedbackScrollView } from '../../components/ui/feedback-modal';
import { useState, type ReactNode } from 'react';
import {
  Pressable,
  StyleSheet,
  View,
  useWindowDimensions,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Image } from 'expo-image';
import { getMyHomeCatalogItem, type MyHomeItemId } from '@pinpop/shared/my-home-customization';
import type { MyHomeQuest } from '@pinpop/shared/my-home-economy';
import { Text } from '../../components/ui';
import { getMyHomeThumbnail } from './assets';
import { VerifiedArtworkImage } from './assets/verified-artwork';
import { NativeMyHomeController, type MyHomeSnapshot } from './home-controller';
import { roomItemName } from './home-art';
import { isCurrentMyHomeQuest, isMyHomeQuestClaimable, myHomeClaimTime } from './quest-time';
import { translateText } from '../../components/ui/localization';
import {
  HomeAction,
  HomeCoin,
  HomeMoney,
  HomeNotice,
  HomeProgress,
  HomeStatus,
  homeStyles as styles,
  homeColors,
} from './home-ui';

export const questLabels: Record<string, string> = {
  'onboarding.check-in': '첫 출석',
  'onboarding.save': '네이버 장소 첫 저장',
  'onboarding.visit': '네이버 장소 첫 방문',
  'daily.check-in': '일일 출석',
  'daily.save': '장소 저장',
  'daily.visit': '장소 방문',
  'weekly-v2.check-in': '이번 주 5일 접속',
  'weekly-v2.save': '10곳 저장',
  'weekly-v2.visit': '3곳 방문하기',
  'weekly.check-in': '이번 주 3일 접속하기',
  'weekly.save': '네이버 장소 3곳 새로 저장하기',
  'weekly.visit': '네이버 장소 2곳 처음 방문하기',
};
function particle(name: string, withFinal: string, withoutFinal: string) {
  const last = name.charCodeAt(name.length - 1);
  return last >= 0xac00 && last <= 0xd7a3 && (last - 0xac00) % 28 !== 0 ? withFinal : withoutFinal;
}
function claimEnabled(state: MyHomeSnapshot, quest: MyHomeQuest, now: number) {
  return (
    state.mutation === 'idle' &&
    state.waitingOperation === null &&
    !state.refreshFailed &&
    !state.invalidResponse &&
    state.home?.syncPendingReason === 'NONE' &&
    isMyHomeQuestClaimable(quest, now)
  );
}
export function QuestCard({
  quest,
  state,
  controller,
  serverNow,
}: {
  quest: MyHomeQuest;
  state: MyHomeSnapshot;
  controller: NativeMyHomeController;
  serverNow: number;
}) {
  const { fontScale } = useWindowDimensions();
  const expired =
    quest.status === 'EXPIRED' ||
    (quest.claimUntil !== null && Date.parse(quest.claimUntil) <= serverNow);
  const status =
    quest.status === 'CLAIMED'
      ? '수령 완료'
      : expired
        ? '기간 종료'
        : quest.status === 'CLAIMABLE'
          ? '보상 받기'
          : '진행 중';
  return (
    <View
      style={[
        questStyles.card,
        quest.status === 'CLAIMABLE' && !expired && questStyles.claimable,
        expired && quest.status !== 'CLAIMED' && styles.expiredCard,
      ]}
    >
      <View style={styles.alignedRow}>
        <Text style={[questStyles.title, { flex: 1 }]}>{questLabels[quest.questId]}</Text>
        <HomeMoney amount={quest.rewardAmount} reward />
      </View>
      <View
        style={[
          questStyles.progressRow,
          fontScale > 1.3 && { flexDirection: 'column', alignItems: 'stretch' },
        ]}
      >
        <View style={{ flex: 1, gap: 8 }}>
          <Text style={[styles.caption, styles.ink]}>
            {quest.progress} / {quest.goal}
            {quest.questId.endsWith('check-in') ? '회' : '곳'}
          </Text>
          <HomeProgress progress={quest.progress} goal={quest.goal} />
        </View>
        <View style={questStyles.statusSlot}>
          {quest.status === 'CLAIMABLE' && !expired ? (
            <HomeAction
              compact
              label="보상 받기"
              accessibilityHint={translateText(`도토리 ${quest.rewardAmount} 받기`)}
              disabled={!claimEnabled(state, quest, serverNow)}
              onPress={() => void controller.claim(quest)}
            />
          ) : (
            <View
              style={[questStyles.status, quest.status !== 'CLAIMED' && questStyles.inProgress]}
            >
              <Text
                style={[
                  questStyles.statusText,
                  quest.status !== 'CLAIMED' && { color: homeColors.textSecondary },
                ]}
              >
                {status}
              </Text>
            </View>
          )}
        </View>
      </View>
      {quest.periodKey !== 'once' && (
        <Text style={styles.caption}>{myHomeClaimTime(quest.claimUntil, serverNow)}</Text>
      )}
    </View>
  );
}
export function ExplorationContent({
  state,
  controller,
  serverNow,
}: {
  state: MyHomeSnapshot;
  controller: NativeMyHomeController;
  serverNow: number;
}) {
  const [tab, setTab] = useState<'daily' | 'weekly'>('daily');
  const clockValid = Number.isFinite(serverNow);
  const quests = state.home?.quests ?? [];
  const current = quests.filter((q) =>
    isCurrentMyHomeQuest(q, serverNow) && (tab === 'daily' ? q.questId.startsWith('daily.') : q.questId.startsWith('weekly-v2.')),
  );
  const receipt = state.message?.match(/^(\d+)도토리를 받았어요\.$/);
  const claimableTotal = quests
    .filter((q) => isMyHomeQuestClaimable(q, serverNow))
    .reduce((sum, q) => sum + q.rewardAmount, 0);
  return (
    <>
      <View style={questStyles.summary}>
        <View style={{ flex: 1, gap: 8 }}>
          <Text style={styles.body}>{receipt ? state.message : '받을 수 있는 보상'}</Text>
          <HomeMoney
            amount={state.home ? (receipt ? Number(receipt[1]) : claimableTotal) : undefined}
          />
        </View>
        <Image
          source={require('../../../assets/my-page-ui/quest.webp')}
          style={{ width: 76, height: 76 }}
          contentFit="contain"
          accessible={false}
        />
      </View>
      <View style={questStyles.tabs}>
        {(['daily', 'weekly'] as const).map((value) => (
          <Pressable
            key={value}
            accessibilityRole="tab"
            accessibilityState={{ selected: tab === value }}
            onPress={() => setTab(value)}
            style={questStyles.tab}
          >
            <Text style={[styles.tabText, tab === value && { color: homeColors.brand }]}>
              {value === 'daily' ? '일일 퀘스트' : '주간 퀘스트'}
            </Text>
            {tab === value && <View style={questStyles.tabUnderline} />}
          </Pressable>
        ))}
      </View>
      {current.map((quest) => (
        <QuestCard
          key={`${quest.questId}:${quest.periodKey}`}
          {...{ quest, state, controller, serverNow }}
        />
      ))}
      {!clockValid && (
        <HomeNotice title="서버 시간을 다시 확인해 주세요.">
          <HomeAction label="새로고침" onPress={() => void controller.refresh(false)} />
        </HomeNotice>
      )}
      {clockValid && !current.length && (
        <HomeNotice title="퀘스트 기록을 준비하고 있어요.">
          <HomeAction
            label="새로고침"
            disabled={state.mutation === 'pending'}
            onPress={() => void controller.refresh(false)}
          />
        </HomeNotice>
      )}
      <Text style={styles.caption}>
        처음 저장하면 5도토리, 첫 방문은 20도토리를 받아요. 각각 하루 3곳까지 지급돼요.
        {'\n'}장소 저장·방문 보상은 네이버 장소 활동으로 모아요. 직접 입력한 장소는 방문 기록에
        반영돼요. 방문은 직접 남긴 기록이며 GPS 인증이 아니에요.
      </Text>
    </>
  );
}

const questStyles = StyleSheet.create({
  summary: {
    backgroundColor: homeColors.warningSoft,
    minHeight: 100,
    borderRadius: 24,
    paddingVertical: 12,
    paddingLeft: 16,
    paddingRight: 12,
    flexDirection: 'row',
    alignItems: 'center',
    gap: 10,
  },
  tabs: { flexDirection: 'row', marginVertical: 4 },
  tab: { flex: 1, minHeight: 44, alignItems: 'center', justifyContent: 'center' },
  tabUnderline: {
    position: 'absolute',
    bottom: 0,
    width: 40,
    height: 3,
    borderRadius: 2,
    backgroundColor: homeColors.brand,
  },
  card: {
    padding: 16,
    borderWidth: 1,
    borderColor: homeColors.borderSubtle,
    backgroundColor: homeColors.surface,
    borderRadius: 20,
    gap: 14,
    minHeight: 116,
  },
  claimable: { borderColor: homeColors.brand, borderWidth: 1.5 },
  title: {
    fontSize: 15,
    lineHeight: 23,
    fontWeight: '700',
    letterSpacing: -0.35,
    color: homeColors.textPrimary,
  },
  progressRow: { flexDirection: 'row', alignItems: 'center', gap: 16 },
  statusSlot: { width: 104, minHeight: 40 },
  status: {
    minHeight: 40,
    borderRadius: 16,
    backgroundColor: homeColors.accentSoft,
    alignItems: 'center',
    justifyContent: 'center',
    paddingHorizontal: 8,
  },
  statusText: { fontSize: 14, lineHeight: 20, fontWeight: '700', color: homeColors.brand },
  inProgress: { backgroundColor: homeColors.page },
});
export function PurchaseDialog({
  state,
  controller,
  onDismiss,
}: {
  state: MyHomeSnapshot;
  controller: NativeMyHomeController;
  onDismiss: () => void;
}) {
  const insets = useSafeAreaInsets();
  const id = state.purchaseConfirmation;
  const item = id ? getMyHomeCatalogItem(id) : null;
  const offer = state.offers.find((o) => o.itemId === id);
  const balance = state.home?.wallet.balance;
  const visible = !!id && !!item && !!offer && balance !== undefined;
  const close = () => controller.confirmPurchase(null);
  return (
    <FeedbackModal
      transparent
      motion="dialog"
      visible={visible}
      onRequestClose={close}
      onDismiss={() => {
        if (!visible) onDismiss();
      }}
    >
      {id && item && offer && balance !== undefined && (
        <View
          style={[styles.modalRoot, { paddingBottom: Math.max(24, insets.bottom) }]}
          accessibilityViewIsModal
        >
          <FeedbackScrollView style={styles.modalScroll} contentContainerStyle={styles.modalCard}>
            <VerifiedArtworkImage
              id={getMyHomeThumbnail(id)}
              active={visible}
              style={styles.confirmationImage}
            />
            <Text accessibilityRole="header" style={styles.heading}>
              {roomItemName(item)}
              {particle(roomItemName(item), '을', '를')} 구매할까요?
            </Text>
            <Text style={styles.caption}>보유함에 추가돼요. 착용과 저장은 따로 선택해요.</Text>
            <View style={styles.priceSummary}>
              <View style={styles.alignedRow}>
                <Text style={styles.body}>상품 가격</Text>
                <HomeMoney amount={offer.price} price />
              </View>
              <View style={styles.alignedRow}>
                <Text style={styles.caption}>내 도토리</Text>
                <HomeMoney amount={balance} />
              </View>
              <View style={styles.alignedRow}>
                <Text style={styles.caption}>구매 후 남은 도토리</Text>
                <HomeMoney amount={Math.max(0, balance - offer.price)} />
              </View>
            </View>
            <View style={styles.actions}>
              <View style={styles.cancel}>
                <HomeAction label="취소" variant="secondary" onPress={close} />
              </View>
              <View style={styles.grow}>
                <HomeAction
                  label="구매하기"
                  disabled={
                    !controller.canPurchase() ||
                    controller.owned(id) ||
                    !offer.purchasable ||
                    balance < offer.price
                  }
                  onPress={() => void controller.purchase(id)}
                />
              </View>
            </View>
          </FeedbackScrollView>
        </View>
      )}
    </FeedbackModal>
  );
}
export function PurchaseReceipt({ state, stage }: { state: MyHomeSnapshot; stage: ReactNode }) {
  const item = getMyHomeCatalogItem(state.confirmedItem as MyHomeItemId);
  if (!item) return null;
  const room = item.category === 'THEME';
  return (
    <>
      <View style={styles.receiptHeading}>
        <Text style={styles.caption}>내 공간을 위한 새로운 선택</Text>
        <Text accessibilityRole="header" style={styles.receiptTitle}>
          {roomItemName(item)}
          {particle(roomItemName(item), '이', '가')} 내 것이 됐어요
        </Text>
      </View>
      {stage}
      <Text style={styles.receiptHint}>
        {room ? '꾸미기에서 배치하고 저장하면' : '꾸미기에서 입어보고 저장하면'}
        {'\n'}내 마이룸에 적용돼요.
      </Text>
      <View style={styles.receiptBalance}>
        <View style={styles.alignedRow}>
          <Text style={styles.hint}>남은 도토리</Text>
          <HomeMoney amount={state.refreshFailed ? undefined : state.home?.wallet.balance} hero />
        </View>
        {state.refreshFailed && (
          <Text style={styles.caption}>구매는 완료됐어요. 최신 잔액은 다시 확인해 주세요.</Text>
        )}
      </View>
    </>
  );
}
