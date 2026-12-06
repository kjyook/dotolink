import {
  usePageBack,
  type PageNavigation,
  type PageStackComponent,
} from '../../components/layout/page-navigation';
import {
  memo,
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
  type Ref,
} from 'react';
import {
  AccessibilityInfo,
  Alert,
  BackHandler,
  findNodeHandle,
  FlatList,
  Pressable,
  ScrollView,
  useWindowDimensions,
  View,
  type View as NativeView,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { Image } from 'expo-image';
import {
  MY_HOME_CATALOG,
  getMyHomeCatalogItem,
  getMyHomeSelectedItemIds,
  transitionMyHomeDraft,
  type MyHomeCatalogItem,
  type MyHomeItemId,
  type MyHomeSlot,
} from '@pinpop/shared/my-home-customization';
import { Surface, Text } from '../../components/ui';
import { FeatureHeader } from '../../components/layout/feature-header';
import { MyHomeSettingsContent, type MyHomeDisplayLanguageSetting } from './home-settings';
import { HomeLanding } from './home-landing';
import { MyRoomToast, myRoomToastMessage } from './home-toast';
import { getRoomBackground, roomItemName } from './home-art';
import { HomeCatalogFilters } from './home-filters';
import { isMyHomeQuestClaimable, myHomeDay } from './quest-time';
import {
  HomeAction as Button,
  HomeMoney,
  HomeStatus,
  homeColors,
  HomeChevron,
  HomeNotice,
  homeStyles as styles,
} from './home-ui';
import { RecentVisitsContent } from './home-visits';
import { getMyHomeThumbnail } from './assets';
import { VerifiedArtworkImage } from './assets/verified-artwork';
import { NativeHomeScene } from './home-scene';
import { ExplorationContent, PurchaseDialog, PurchaseReceipt } from './home-content';
import { NativeMyHomeController, type HomePage, type MyHomePort } from './home-controller';
import { displayLocale, translateText } from '../../components/ui/localization';

export interface NativeMyHomeFeatureProps {
  readonly PageStack?: PageStackComponent;
  readonly topInset?: number;
  readonly navigationFooter?: ReactNode;
  readonly epoch: number;
  readonly port: MyHomePort;
  readonly active: boolean;
  readonly fallback: ReactNode;
  readonly onOpenAuth: () => void;
  readonly onOpenAnnouncements?: (entry: NativeView | null) => void;
  readonly onOpenSupport?: (entry: NativeView | null) => void;
  readonly onGuide: () => void;
  readonly onShareSetupGuide?: () => void;
  readonly shareSetupGuideEntryRef?: Ref<NativeView>;
  readonly onLogout: () => void;
  readonly onOpenVisit?: (cardId: string) => void;
  readonly notifications?: ReactNode;
  readonly onOpenSettings?: () => void;
  readonly settingsEntryRef?: Ref<NativeView>;
  readonly headerTrailing?: ReactNode;
  readonly authEntryRef?: Ref<NativeView>;
  /** 영어 모드를 쓸 수 있을 때만 받는다. 설정 메뉴가 언어 항목을 보인다. */
  readonly displayLanguage?: MyHomeDisplayLanguageSetting;
  readonly guideEntryRef?: Ref<NativeView>;
  readonly onSubpageChange?: (open: boolean) => void;
  readonly refreshEpoch?: number;
  readonly controller?: NativeMyHomeController;
}
const Tile = memo(function Tile({
  item,
  selected,
  label,
  onPress,
  disabled,
  width,
  visible,
  owned,
  equipped,
  price,
}: {
  readonly item: MyHomeCatalogItem;
  readonly selected: boolean;
  readonly label: string;
  readonly onPress: (id: MyHomeItemId) => void;
  readonly disabled: boolean;
  readonly width: number;
  readonly visible: boolean;
  readonly owned: boolean;
  readonly equipped: boolean;
  readonly price?: number;
}) {
  return (
    <Pressable
      accessibilityRole="button"
      accessibilityLabel={`${translateText(roomItemName(item))}, ${translateText(label)}`}
      accessibilityState={{ selected, disabled }}
      disabled={disabled}
      onPress={() => onPress(item.id)}
      style={[
        styles.tile,
        { width },
        equipped && styles.equippedTile,
        selected && styles.selectedTile,
      ]}
      testID={`home-item-${item.id}`}
    >
      <VerifiedArtworkImage
        id={item.category === 'THEME' ? getRoomBackground(item.id) : getMyHomeThumbnail(item.id)}
        active={visible}
        style={[styles.thumbnail, item.category === 'THEME' && { height: 76, borderRadius: 8 }]}
        contentFit={item.category === 'THEME' ? 'cover' : 'contain'}
      />
      <Text style={styles.tileName}>{roomItemName(item)}</Text>
      {equipped ? (
        <HomeStatus label="착용 중" kind="equipped" />
      ) : selected && owned ? (
        <HomeStatus label={item.category === 'THEME' ? '미리 배치' : '미리 착용'} kind="preview" />
      ) : owned ? (
        <HomeStatus label="보유" />
      ) : (
        <HomeMoney amount={price} price />
      )}
    </Pressable>
  );
});
export function NativeMyHomeFeature(props: NativeMyHomeFeatureProps) {
  return props.PageStack ? (
    <MyHomeStack {...props} PageStack={props.PageStack} />
  ) : (
    <NativeMyHomePage {...props} />
  );
}

function useHomePresentation() {
  const [slot, setSlot] = useState<MyHomeSlot>('body');
  const [shopCategory, setShopCategory] = useState<MyHomeCatalogItem['category']>('BODY');
  const [roomCategory, setRoomCategory] = useState<'THEME'>('THEME');
  const [ownedOnly, setOwnedOnly] = useState(false);
  const [shopPreview, setShopPreview] = useState<MyHomeItemId | null>(null);
  return {
    slot,
    setSlot,
    shopCategory,
    setShopCategory,
    roomCategory,
    setRoomCategory,
    ownedOnly,
    setOwnedOnly,
    shopPreview,
    setShopPreview,
  };
}

function MyHomeStack(props: NativeMyHomeFeatureProps & { PageStack: PageStackComponent }) {
  const [controller] = useState(
    () => props.controller ?? new NativeMyHomeController(props.epoch, props.port),
  );
  controller.updatePort(props.port);
  const state = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const questFromShop = useRef(false);
  const lastEntry = useRef<Ref<NativeView> | null>(null);
  const presentation = useHomePresentation();
  const [homeReturnEpoch, setHomeReturnEpoch] = useState(0);
  const previousPage = useRef<HomePage>('home');
  useEffect(() => {
    if (previousPage.current !== 'home' && state.page === 'home')
      setHomeReturnEpoch((epoch) => epoch + 1);
    if (previousPage.current === 'home') {
      if (state.page === 'avatar') presentation.setSlot('body');
      if (state.page === 'room') {
        presentation.setSlot('theme');
        presentation.setRoomCategory('THEME');
      }
      presentation.setOwnedOnly(false);
      if (state.page === 'shop') presentation.setShopPreview(null);
    }
    previousPage.current = state.page;
  }, [state.page]);
  useEffect(() => {
    if (!props.controller) void controller.activate(props.active);
  }, [controller, props.active, props.controller]);
  useLayoutEffect(
    () => () => {
      if (!props.controller) controller.dispose();
    },
    [controller, props.controller],
  );
  useEffect(() => {
    props.onSubpageChange?.(state.page !== 'home');
    return () => props.onSubpageChange?.(false);
  }, [props.onSubpageChange, state.page]);
  const pages: HomePage[] = ['home'];
  const shopParent = useRef<'avatar' | 'room' | null>(null);
  if (state.page === 'shop') shopParent.current = controller.shopReturnTarget();
  const editor = state.page === 'quests' ? shopParent.current : controller.shopReturnTarget();
  if (state.mutation === 'idle' && state.page === 'shop' && editor) pages.push(editor);
  if (state.mutation === 'idle' && state.page === 'quests' && questFromShop.current) {
    if (editor) pages.push(editor);
    pages.push('shop');
  }
  if (state.page !== 'home') pages.push(state.page);
  return (
    <props.PageStack
      key={props.epoch}
      active={props.active}
      pages={pages.map((page) => ({
        id: page === 'avatar' || page === 'room' ? 'editor' : page,
        render: (navigation) => (
          <NativeMyHomePage
            {...props}
            controller={controller}
            onSubpageChange={undefined}
            page={page}
            navigation={navigation}
            questOrigin={questFromShop}
            entryOrigin={lastEntry}
            presentation={presentation}
            homeReturnEpoch={homeReturnEpoch}
            active={props.active && page === state.page}
          />
        ),
      }))}
    />
  );
}

export function NativeMyHomePage(
  props: NativeMyHomeFeatureProps & {
    page?: HomePage;
    homeReturnEpoch?: number;
    navigation?: PageNavigation;
    questOrigin?: { current: boolean };
    entryOrigin?: { current: Ref<NativeView> | null };
    presentation?: ReturnType<typeof useHomePresentation>;
  },
) {
  const { epoch, port, active, onSubpageChange, refreshEpoch } = props;
  const [controller] = useState(() => props.controller ?? new NativeMyHomeController(epoch, port));
  controller.updatePort(port);
  const liveState = useSyncExternalStore(
    controller.subscribe,
    controller.snapshot,
    controller.snapshot,
  );
  const retained = useRef({ ...liveState, page: props.page ?? liveState.page });
  if (!props.page || liveState.page === props.page) retained.current = liveState;
  const state = props.page ? retained.current : liveState;
  const [previewIdentity, setPreviewIdentity] = useState<string | null>(null);
  const [reduceMotion, setReduceMotion] = useState(true);
  const [interactionEpoch, setInteractionEpoch] = useState(0);
  const [tickleEpoch, setTickleEpoch] = useState(0);
  const resetIdle = useCallback(() => setInteractionEpoch((value) => value + 1), []);
  const userAction = (action: () => void) => () => {
    if (active && state.page === 'home') resetIdle();
    action();
  };
  const ownPresentation = useHomePresentation();
  const {
    slot,
    setSlot,
    shopCategory,
    setShopCategory,
    roomCategory,
    setRoomCategory,
    ownedOnly,
    setOwnedOnly,
    shopPreview,
    setShopPreview,
  } = props.presentation ?? ownPresentation;
  const ownQuestOrigin = useRef(false);
  const questFromShop = props.questOrigin ?? ownQuestOrigin;
  const purchaseEntry = useRef<NativeView>(null);
  const restorePurchaseFocus = useCallback(() => {
    if (!active) return;
    const handle = findNodeHandle(purchaseEntry.current);
    if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
  }, [active]);
  const { fontScale, height, width } = useWindowDimensions();
  const previousPage = useRef<HomePage>('home');
  const avatarEntry = useRef<NativeView>(null),
    roomEntry = useRef<NativeView>(null);
  const notificationsEntry = useRef<NativeView>(null);
  const settingsEntry = useRef<NativeView>(null);
  const visitsEntry = useRef<NativeView>(null);
  const questEntry = useRef<NativeView>(null),
    shopEntry = useRef<NativeView>(null);
  const ownEntry = useRef<Ref<NativeView> | null>(avatarEntry);
  const lastEntry = props.entryOrigin ?? ownEntry;
  const restoredHomeReturn = useRef(props.homeReturnEpoch);
  useEffect(() => {
    if (
      props.page !== 'home' ||
      !active ||
      props.homeReturnEpoch === undefined ||
      restoredHomeReturn.current === props.homeReturnEpoch
    )
      return;
    restoredHomeReturn.current = props.homeReturnEpoch;
    const target = lastEntry.current;
    if (target && typeof target === 'object' && target.current) {
      const handle = findNodeHandle(target.current);
      if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
    }
  }, [active, props.page, props.homeReturnEpoch, lastEntry]);
  const insets = useSafeAreaInsets();
  useEffect(() => {
    if (!props.controller) void controller.activate(active);
    else if (active && controller.snapshot().phase === 'unavailable') void controller.refresh();
  }, [active, controller, props.controller]);
  useLayoutEffect(
    () => () => {
      if (!props.controller) {
        void controller.activate(false);
        controller.dispose();
      }
    },
    [controller, props.controller],
  );
  useEffect(() => {
    let current = true;
    const apply = (value: boolean) => {
      if (current) setReduceMotion(value);
    };
    let listenerObserved = false;
    const sub = AccessibilityInfo.addEventListener('reduceMotionChanged', (value) => {
      listenerObserved = true;
      apply(value);
    });
    const applyInitial = (value: boolean) => {
      if (!listenerObserved) apply(value);
    };
    void AccessibilityInfo.isReduceMotionEnabled().then(applyInitial, () => applyInitial(true));
    return () => {
      current = false;
      sub.remove();
    };
  }, []);
  const previousRefreshEpoch = useRef(refreshEpoch);
  useEffect(() => {
    if (previousRefreshEpoch.current === refreshEpoch) return;
    previousRefreshEpoch.current = refreshEpoch;
    if (active) void controller.refresh();
  }, [active, controller, refreshEpoch]);
  useEffect(() => {
    onSubpageChange?.(state.page !== 'home');
    return () => onSubpageChange?.(false);
  }, [onSubpageChange, state.page]);
  useEffect(() => {
    if (!props.presentation && previousPage.current === 'home') {
      if (state.page === 'avatar') setSlot('body');
      if (state.page === 'room') {
        setSlot('theme');
        setRoomCategory('THEME');
      }
      setOwnedOnly(false);
      if (state.page === 'shop') setShopPreview(null);
    }
    if (state.page === 'home' && previousPage.current !== 'home') {
      const target = lastEntry.current;
      if (target && typeof target === 'object' && 'current' in target) {
        const handle = findNodeHandle(target.current);
        if (handle !== null) AccessibilityInfo.setAccessibilityFocus(handle);
      }
    }
    previousPage.current = state.page;
  }, [state.page]);
  const close = useCallback(() => {
    if (state.purchaseConfirmation) {
      controller.confirmPurchase(null);
      return;
    }
    if (state.mutation !== 'idle') {
      questFromShop.current = false;
      controller.returnHomeWithPending();
      return;
    }
    if (state.page === 'quests' && questFromShop.current) {
      questFromShop.current = false;
      controller.open('shop');
      return;
    }
    if (controller.returnFromShop()) return;
    if (controller.dirty())
      Alert.alert(translateText('변경한 내용을 버릴까요?'), translateText('아직 저장하지 않은 모습이나 배치가 있어요.'), [
        { text: translateText('계속 편집'), style: 'cancel' },
        { text: translateText('변경 버리기'), style: 'destructive', onPress: () => controller.discard() },
      ]);
    else controller.discard();
  }, [controller, state.mutation, state.page, state.purchaseConfirmation]);
  useEffect(() => {
    if (props.navigation || !active || state.page === 'home') return;
    const sub = BackHandler.addEventListener('hardwareBackPress', () => {
      close();
      return true;
    });
    return () => sub.remove();
  }, [active, close, state.page, props.navigation]);
  const back = usePageBack(props.navigation, {
    onBack: close,
    disabled: !active || state.mutation === 'pending' || !!state.purchaseConfirmation,
    confirmBack: (accept, cancel) =>
      Alert.alert(
        translateText('변경한 내용을 버릴까요?'),
        translateText('아직 저장하지 않은 모습이나 배치가 있어요.'),
        [
          { text: translateText('계속 편집'), style: 'cancel', onPress: cancel },
          {
            text: translateText('변경 버리기'),
            style: 'destructive',
            onPress: () => accept(() => controller.discard()),
          },
        ],
        { onDismiss: cancel },
      ),
    guarded:
      state.mutation === 'idle' &&
      controller.dirty() &&
      !controller.shopReturnTarget() &&
      !(state.page === 'quests' && questFromShop.current),
  });
  const open = (page: HomePage, entry: Ref<NativeView>) => {
    resetIdle();
    lastEntry.current = entry;
    controller.open(page);
  };
  const home = state.home;
  const [, setClockTick] = useState(0);
  const serverNow = controller.serverNow();
  useEffect(() => {
    if (!home || !active || !['home', 'quests'].includes(state.page)) return;
    const timer = setInterval(() => setClockTick(performance.now()), 1000);
    return () => clearInterval(timer);
  }, [active, home?.serverTime, state.page]);
  const currentDay = Number.isFinite(serverNow) ? myHomeDay(new Date(serverNow).toISOString()) : null;
  useEffect(() => {
    if (active && ['home', 'quests'].includes(state.page)) controller.refreshCurrentQuestPeriod();
  }, [active, home, currentDay, state.page, state.mutation, controller]);
  const editor = state.page === 'avatar' || state.page === 'room';
  const titles: Record<HomePage, string> = {
    home: '마이페이지',
    avatar: '다람쥐 꾸미기',
    room: '집 꾸미기',
    shop: '도토리 상점',
    quests: '도토리 퀘스트',
    visits: '내 방문 발자국',
    notifications: '알림 및 권한',
    settings: '설정',
  };
  const currentSelection = editor
    ? state.draft
    : state.page === 'shop' && shopPreview && home
      ? transitionMyHomeDraft(state.tryOnRestore ?? state.draft ?? home.customization.selection, {
          type: 'select',
          itemId: shopPreview,
        }).selection
      : home?.customization.selection;
  const previewReady = previewIdentity === JSON.stringify(currentSelection);
  const stage = currentSelection && (
    <NativeHomeScene
      key={`${props.epoch}:${state.page === 'home' ? 'room-home' : 'room-preview'}`}
      ownerEpoch={props.epoch}
      screenKey={state.page === 'home' ? 'room-home' : 'room-preview'}
      selection={currentSelection}
      portrait={false}
      immersive={state.page === 'home'}
      previewLayout={state.confirmedItem ? 'receipt' : 'catalog'}
      active={active}
      reduceMotion={reduceMotion}
      ambientMotion={state.page === 'home'}
      interactionEpoch={interactionEpoch}
      tickleEpoch={tickleEpoch}
      onReady={(ready) => setPreviewIdentity(ready ? JSON.stringify(currentSelection) : null)}
    />
  );
  const selectedIds = editor && state.draft ? getMyHomeSelectedItemIds(state.draft) : [];
  const equippedIds = home ? getMyHomeSelectedItemIds(home.customization.selection) : [];
  const portrait =
    state.page === 'avatar' || (state.page === 'shop' && ['BODY', 'OUTFIT'].includes(shopCategory));
  const tryOnId =
    state.tryOnRestore && state.draft
      ? (selectedIds.find((id) => !controller.owned(id)) ?? null)
      : null;
  const tryOnItem = tryOnId ? getMyHomeCatalogItem(tryOnId) : null;
  const focusedItem =
    tryOnItem ??
    (editor
      ? MY_HOME_CATALOG.find((item) => item.slot === slot && selectedIds.includes(item.id))
      : null);
  const shopItem = shopPreview ? getMyHomeCatalogItem(shopPreview) : null;
  const shopOffer = state.offers.find((offer) => offer.itemId === shopPreview);
  const previewOffer = state.offers.find((offer) => offer.itemId === tryOnId);
  const balance = home?.wallet.balance;
  const insufficient =
    !!shopItem &&
    !controller.owned(shopItem.id) &&
    !!shopOffer &&
    balance !== undefined &&
    shopOffer.price > balance;
  const themeGrid = editor
    ? state.page === 'room' && roomCategory === 'THEME'
    : shopCategory === 'THEME';
  const columns = themeGrid || fontScale >= 1.5 ? 2 : 3;
  const scrollPreview =
    fontScale > 1.3 ||
    height < 700 ||
    state.refreshFailed ||
    state.mutation === 'retry' ||
    !!state.waitingOperation ||
    !!home?.syncPending ||
    controller.hasConflict();
  const items = MY_HOME_CATALOG.filter(
    (item) =>
      (editor
        ? state.page === 'avatar'
          ? item.slot === slot
          : item.category === roomCategory
        : item.category === shopCategory) &&
      (!ownedOnly || controller.owned(item.id)),
  );
  const choose = useCallback(
    (id: MyHomeItemId) => {
      if (state.mutation !== 'idle' || state.invalidResponse) return;
      if (editor) {
        const item = getMyHomeCatalogItem(id)!;
        setSlot(item.slot);
        controller.select({ type: 'select', itemId: id });
      } else setShopPreview(id);
    },
    [controller, editor, state.draft, state.mutation, state.invalidResponse],
  );
  const openPreviewShop = () => {
    if (!tryOnItem || state.mutation !== 'idle') return;
    setShopCategory(tryOnItem.category);
    setShopPreview(tryOnItem.id);
    controller.open('shop');
  };
  const openExploration = () => {
    questFromShop.current = state.page === 'shop';
    controller.open('quests');
  };
  const retryLabel =
    state.mutationOperation === 'purchase'
      ? '구매 결과 다시 확인'
      : state.mutationOperation === 'save'
        ? '저장 결과 다시 확인'
        : '보상 결과 다시 확인';
  const toastMessage = myRoomToastMessage(state.message);
  const toast = (
    <MyRoomToast message={toastMessage} revision={state.messageRevision} active={active} />
  );
  const showPersistentMessage =
    !!state.message && !toastMessage && !(state.confirmedItem && state.page === 'shop');
  const hasNotice =
    showPersistentMessage ||
    state.refreshFailed ||
    home?.syncPendingReason === 'BALANCE_LIMIT' ||
    home?.syncPendingReason === 'BACKLOG' ||
    state.mutation === 'retry' ||
    !!state.waitingOperation;
  const notice = hasNotice ? (
    <>
      {showPersistentMessage && <HomeNotice title={state.message!} />}
      {state.refreshFailed && (
        <HomeNotice
          title={
            state.invalidResponse
              ? '이 앱에서 읽을 수 없는 상태예요.'
              : state.confirmedItem
                ? '구매는 완료됐어요. 최신 잔액을 다시 확인해 주세요.'
                : '최신 상태를 확인하지 못했어요.'
          }
          warning
        >
          <View style={styles.noticeActions}>
            <Text style={styles.caption}>
              마지막 미리보기를 유지하고 있어요. 표시된 잔액은 마지막 확인 값이에요.
            </Text>
            <Button
              label="최신 상태 다시 확인"
              variant="secondary"
              onPress={userAction(() => void controller.refresh())}
              disabled={state.mutation === 'pending'}
            />
          </View>
        </HomeNotice>
      )}
      {home?.syncPendingReason === 'BALANCE_LIMIT' && (
        <HomeNotice title="도토리 보관 한도에 도달했어요." warning>
          활동 보상은 보관 중이에요. 상점에서 아이템을 구매하면 남은 보상을 받을 수 있어요.
        </HomeNotice>
      )}
      {home?.syncPendingReason === 'BACKLOG' && (
        <HomeNotice title="활동 보상을 정리하고 있어요.">
          꾸미기는 계속할 수 있어요. 구매와 보상 받기는 정산이 끝나면 이용할 수 있어요.
        </HomeNotice>
      )}
      {state.mutation === 'retry' && (
        <HomeNotice title="결과를 아직 확인하지 못했어요." warning>
          <View style={styles.noticeActions}>
            <Text style={styles.caption}>중복 요청을 새로 보내지 않고 기존 결과를 확인해요.</Text>
            <Button
              label={retryLabel}
              variant="secondary"
              onPress={userAction(() => void controller.retry())}
            />
          </View>
        </HomeNotice>
      )}
      {state.waitingOperation && (
        <HomeNotice title="활동 보상 요청을 보관하고 있어요.">
          <View style={styles.noticeActions}>
            <Text style={styles.caption}>
              최신 상태를 확인한 뒤 이전 요청의 결과를 다시 확인할 수 있어요.
            </Text>
            <Button
              label="보상 결과 다시 확인"
              variant="secondary"
              disabled={state.mutation !== 'idle' || state.invalidResponse}
              onPress={userAction(() => void controller.retry())}
            />
          </View>
        </HomeNotice>
      )}
    </>
  ) : null;
  const settings = (
    <MyHomeSettingsContent
      {...props}
      settingsEntryRef={props.settingsEntryRef ?? notificationsEntry}
      onOpenSettings={
        props.onOpenSettings ??
        (props.notifications ? () => open('notifications', notificationsEntry) : undefined)
      }
    />
  );
  const category = editor
    ? state.page === 'avatar'
      ? slot === 'body'
        ? 'BODY'
        : 'OUTFIT'
      : roomCategory
    : shopCategory;
  const previewItem = editor
    ? focusedItem
    : (shopItem ??
      MY_HOME_CATALOG.find(
        (item) => item.category === shopCategory && equippedIds.includes(item.id),
      ));
  const previewLabel = `${(previewItem ? roomItemName(previewItem) : undefined) ?? (slot === 'outfit' ? '잠옷 미착용' : '내 작은 숲')} · ${editor ? (tryOnItem ? '미리보기' : '보유') : shopItem && !controller.owned(shopItem.id) ? '미리보기' : '착용 중'}`;
  const switchCategory = (value: string) => {
    setOwnedOnly(false);
    if (!editor) {
      setShopCategory(value === 'SQUIRREL' ? 'BODY' : (value as MyHomeCatalogItem['category']));
      setShopPreview(null);
      return;
    }
    const target = value === 'SQUIRREL' ? 'avatar' : 'room';
    if (state.page !== target) controller.open(target);
    if (target === 'avatar') setSlot('body');
    else {
      setRoomCategory('THEME');
      setSlot('theme');
    }
  };
  const primaryTabs = [
    ['THEME', '테마'],
    ['SQUIRREL', '다람쥐'],
  ];
  const editorHeader = (
    <View style={styles.previewHeader}>
      <View style={styles.hero}>
        {stage}
        {((editor && tryOnItem) || (shopItem && !controller.owned(shopItem.id))) && (
          <View style={styles.previewBadgeRow}>
            <HomeStatus label="미리보기" kind="preview" />
          </View>
        )}
      </View>
      {notice}
      {controller.hasConflict() && editor && (
        <HomeNotice title="다른 곳에서 모습이 바뀌었어요." warning>
          <Text style={styles.caption}>
            미리보기는 계속할 수 있어요. 저장하려면 최신 모습을 불러오세요.
          </Text>
          <Button
            label="최신 모습 불러오기"
            variant="secondary"
            onPress={() => void controller.loadLatest()}
          />
        </HomeNotice>
      )}
      {insufficient && state.page === 'shop' && (
        <HomeNotice
          title="도토리가 조금 더 필요해요."
          warning
        >{`${(shopOffer?.price ?? 0) - (balance ?? 0)} 도토리를 더 모으면 구매할 수 있어요.`}</HomeNotice>
      )}
      <View style={styles.catalogControls}>
        <View style={styles.primaryTabs}>
          {primaryTabs.map(([value, label]) => {
            const selected = editor
              ? state.page === 'avatar'
                ? value === 'SQUIRREL'
                : roomCategory === value
              : value === 'SQUIRREL'
                ? ['BODY', 'OUTFIT'].includes(shopCategory)
                : shopCategory === value;
            const disabled = state.mutation !== 'idle' || state.invalidResponse;
            return (
              <Pressable
                key={value}
                accessibilityRole="tab"
                accessibilityLabel={label === undefined ? undefined : translateText(label)}
                accessibilityState={{ selected, disabled }}
                disabled={disabled}
                onPress={() => switchCategory(value!)}
                style={[styles.tab, styles.primaryTab, selected && styles.selectedTab]}
              >
                <Text style={[styles.tabText, selected && styles.selectedTabText]}>{label}</Text>
                {selected && <View style={styles.tabUnderline} />}
              </Pressable>
            );
          })}
        </View>
        {(state.page === 'shop' || state.page === 'avatar') && (
          <HomeCatalogFilters
            category={category}
            ownedOnly={ownedOnly}
            disabled={state.mutation !== 'idle' || state.invalidResponse}
            onCategory={(value) => {
              if (state.page === 'avatar') setSlot(value.toLowerCase() as 'body' | 'outfit');
              else {
                setShopCategory(value);
                setShopPreview(null);
              }
              setOwnedOnly(false);
            }}
            onOwnedOnly={() => setOwnedOnly(!ownedOnly)}
          />
        )}
      </View>
    </View>
  );
  const removeSlot =
    editor && slot === 'outfit' ? (
      <Pressable
        accessibilityRole="button"
        accessibilityLabel={translateText('잠옷 미착용')}
        disabled={state.mutation !== 'idle' || state.invalidResponse}
        style={styles.removeAction}
        onPress={() => controller.select({ type: 'unequip', slot: 'outfit' })}
      >
        <Text style={styles.removeLabel}>잠옷 미착용</Text>
      </Pressable>
    ) : null;
  const [visibleItems, setVisibleItems] = useState<ReadonlySet<string>>(() => new Set());
  const viewability = useRef({ itemVisiblePercentThreshold: 1 }).current;
  const onViewableItemsChanged = useRef(
    ({ viewableItems }: { viewableItems: readonly { item: { id: string } }[] }) => {
      setVisibleItems(new Set(viewableItems.map((token) => token.item.id)));
    },
  ).current;
  const list = (
    <FlatList
      key={`my-home-${columns}-columns`}
      data={items}
      extraData={visibleItems}
      viewabilityConfig={viewability}
      onViewableItemsChanged={onViewableItemsChanged}
      numColumns={columns}
      style={styles.editor}
      keyExtractor={(item) => item.id}
      contentContainerStyle={styles.list}
      columnWrapperStyle={styles.listRow}
      initialNumToRender={9}
      maxToRenderPerBatch={6}
      windowSize={3}
      ListHeaderComponent={
        scrollPreview ? (
          <View style={{ marginHorizontal: -24 }}>
            {editorHeader}
            <View style={{ paddingHorizontal: 24 }}>{removeSlot}</View>
          </View>
        ) : (
          removeSlot
        )
      }
      ListEmptyComponent={<Text style={styles.hint}>이 분류에 보유한 아이템이 없어요.</Text>}
      renderItem={({ item }) => {
        const owned = controller.owned(item.id);
        const selected = editor ? selectedIds.includes(item.id) : shopPreview === item.id;
        const offer = state.offers.find((value) => value.itemId === item.id);
        return (
          <Tile
            {...{ item, selected }}
            visible={active && visibleItems.has(item.id)}
            width={(width - 48 - 12 * (columns - 1)) / columns}
            owned={owned}
            equipped={equippedIds.includes(item.id) && (!editor || selected)}
            price={offer?.price}
            onPress={choose}
            disabled={state.mutation !== 'idle' || state.invalidResponse}
            label={
              selected && !owned
                ? '미리보기'
                : equippedIds.includes(item.id) && (!editor || selected)
                  ? '착용 중'
                  : selected && owned
                    ? '미리 착용, 저장 전'
                    : owned
                      ? '보유'
                      : `${offer?.price.toLocaleString(displayLocale()) ?? '미확인'} 도토리`
            }
          />
        );
      }}
    />
  );
  const dirty = controller.dirty();
  const shopReturnTarget = controller.shopReturnTarget();
  const backLabel =
    state.mutation !== 'idle'
      ? '내 집으로'
      : state.page === 'quests' && questFromShop.current
        ? '상점으로'
        : shopReturnTarget === 'room'
          ? '집 꾸미기로'
          : shopReturnTarget === 'avatar'
            ? '다람쥐 꾸미기로'
            : '내 집으로';
  const footer = (editor || (state.page === 'shop' && shopItem && !state.confirmedItem)) && (
    <View style={[styles.footer, { paddingBottom: Math.max(insets.bottom, 16) }]}>
      <View style={styles.alignedRow}>
        <Text style={styles.footerCopy}>
          {editor
            ? tryOnItem
              ? `${tryOnItem.name} · 미보유`
              : dirty
                ? '내 취향대로 골랐어요. 저장하면 적용돼요.'
                : '지금 저장된 모습이에요.'
            : controller.owned(shopItem!.id)
              ? '꾸미기에서 골라 적용할 수 있어요.'
              : portrait
                ? '구매 후 꾸미기에서 입힐 수 있어요.'
                : '구매 후 꾸미기에서 배치할 수 있어요.'}
        </Text>
        {tryOnItem && <HomeMoney amount={editor ? previewOffer?.price : shopOffer?.price} price />}
      </View>
      {editor ? (
        <Button
          label={
            tryOnItem
              ? '상점에서 구매'
              : state.mutation === 'pending'
                ? '저장 확인 중'
                : state.page === 'avatar'
                  ? '이 모습으로 저장'
                  : '이 배치로 저장'
          }
          disabled={
            tryOnItem
              ? state.mutation !== 'idle' || state.invalidResponse
              : !previewReady ||
                !dirty ||
                !controller.draftOwned() ||
                !!state.tryOnRestore ||
                state.mutation !== 'idle' ||
                state.invalidResponse ||
                controller.hasConflict()
          }
          onPress={() =>
            tryOnItem
              ? openPreviewShop()
              : void controller.save(previewReady, currentSelection ?? undefined)
          }
        />
      ) : (
        <Button
          buttonRef={purchaseEntry}
          coin={!insufficient && state.mutation !== 'pending' && !controller.owned(shopItem!.id)}
          accessibilityLabel={
            !insufficient && state.mutation !== 'pending' && !controller.owned(shopItem!.id)
              ? translateText(`${shopOffer?.price ?? '미확인'} 도토리로 구매`)
              : undefined
          }
          label={
            insufficient
              ? '퀘스트에서 도토리 모으기'
              : state.mutation === 'pending'
                ? '구매 확인 중'
                : controller.owned(shopItem!.id)
                  ? '꾸미기에서 적용하기'
                  : `${shopOffer?.price ?? '미확인'} 구매하기`
          }
          disabled={
            insufficient
              ? state.mutation !== 'idle'
              : controller.owned(shopItem!.id)
                ? state.mutation !== 'idle' || state.invalidResponse
                : !controller.canPurchase() || !shopOffer?.purchasable
          }
          onPress={() => {
            if (insufficient) openExploration();
            else if (controller.owned(shopItem!.id)) {
              const item = shopItem!;
              controller.equipOwned(item.id);
              setSlot(item.slot);
              if (item.category === 'THEME') setRoomCategory(item.category);
            } else controller.confirmPurchase(shopItem!.id);
          }}
        />
      )}
    </View>
  );
  if (state.phase === 'unavailable') return <>{props.fallback}</>;
  return (
    <Surface
      variant="canvas"
      style={[
        styles.root,
        state.page !== 'home' && { paddingTop: props.topInset ?? 0 },
        state.page === 'settings' && { backgroundColor: homeColors.surface },
      ]}
    >
      {state.page !== 'home' && (
        <FeatureHeader
          appearance="my-room"
          compact={editor || state.page === 'shop' || state.page === 'visits'}
          title={
            state.page === 'shop' && state.confirmedItem
              ? '구매 완료'
              : editor
                ? '꾸미기'
                : titles[state.page]
          }
          leading={
            <Pressable
              accessibilityRole="button"
              accessibilityLabel={translateText(backLabel)}
              onPress={back}
              disabled={state.mutation === 'pending'}
              style={styles.back}
            >
              <HomeChevron back />
            </Pressable>
          }
          trailing={
            !['visits', 'notifications', 'settings'].includes(state.page) &&
            !state.confirmedItem && <HomeMoney amount={balance} />
          }
        />
      )}
      {state.page === 'home' ? (
        <HomeLanding
          onInteraction={active ? resetIdle : undefined}
          onSquirrelPress={
            active && previewReady && !reduceMotion
              ? () => {
                  resetIdle();
                  setTickleEpoch((value) => value + 1);
                }
              : undefined
          }
          topInset={props.topInset ?? 0}
          stage={stage}
          trailing={props.headerTrailing}
          settingsRef={settingsEntry}
          onSettings={() => open('settings', settingsEntry)}
          onDecorate={() => open('room', roomEntry)}
          decorateRef={roomEntry}
          onVisits={() => open('visits', visitsEntry)}
          visitsRef={visitsEntry}
          onQuests={() => open('quests', questEntry)}
          questRef={questEntry}
          onShop={() => open('shop', shopEntry)}
          shopRef={shopEntry}
          disabled={!home || state.invalidResponse || state.mutation !== 'idle'}
          rewardAvailable={!!home?.quests.some((q) => isMyHomeQuestClaimable(q, serverNow))}
          notice={notice}
          onOpenAnnouncements={props.onOpenAnnouncements}
          toast={toast}
        />
      ) : editor || state.page === 'shop' ? (
        state.confirmedItem && state.page === 'shop' ? (
          <ScrollView contentContainerStyle={styles.receiptScroll}>
            {notice}
            <PurchaseReceipt
              stage={
                <View
                  style={
                    portrait
                      ? { width: 220, maxWidth: '100%', alignSelf: 'center' }
                      : { width: '100%' }
                  }
                >
                  {stage}
                </View>
              }
              state={state}
            />
          </ScrollView>
        ) : scrollPreview ? (
          list
        ) : (
          <View style={styles.editor}>
            {editorHeader}
            {list}
          </View>
        )
      ) : (
        <ScrollView
          contentContainerStyle={[
            styles.scroll,
            state.page === 'visits' && { paddingTop: 12, gap: 16 },
          ]}
        >
          {state.page === 'settings' ? (
            settings
          ) : state.page === 'visits' ? (
            <RecentVisitsContent
              state={state}
              controller={controller}
              onOpenCard={props.onOpenVisit}
            />
          ) : state.page === 'notifications' ? (
            props.notifications
          ) : (
            <>
              {notice}
              <ExplorationContent {...{ state, controller, serverNow }} />
            </>
          )}
        </ScrollView>
      )}
      {footer}
      {state.page === 'shop' && state.confirmedItem && (
        <View
          style={[
            styles.footer,
            styles.receiptFooter,
            { paddingBottom: Math.max(insets.bottom, 16) },
          ]}
        >
          <Button
            label={portrait ? '꾸미기에서 입어보기' : '꾸미기에서 배치하기'}
            disabled={state.invalidResponse || state.mutation !== 'idle'}
            onPress={() => {
              const item = getMyHomeCatalogItem(state.confirmedItem!);
              if (item) {
                setSlot(item.slot);
                if (item.category === 'THEME') setRoomCategory(item.category);
              }
              controller.equipConfirmed();
            }}
          />
          <Button
            label="계속 둘러보기"
            variant="secondary"
            onPress={() => controller.continueShopping()}
          />
        </View>
      )}
      {state.page === 'quests' && (
        <View style={[styles.footer, { paddingBottom: Math.max(insets.bottom, 16) }]}>
          <Button
            label={
              questFromShop.current || state.message?.match(/^\d+도토리를 받았어요\.$/)
                ? '상점으로 돌아가기'
                : '도토리 상점'
            }
            variant="primary"
            onPress={() => {
              questFromShop.current = false;
              controller.open('shop');
            }}
          />
        </View>
      )}
      {state.page === 'home' && props.navigationFooter}
      {state.page !== 'home' && (
        <View
          pointerEvents="none"
          style={{
            position: 'absolute',
            left: 24,
            right: 24,
            bottom: Math.max(insets.bottom, 16) + 84,
          }}
        >
          {toast}
        </View>
      )}
      <PurchaseDialog {...{ state, controller }} onDismiss={restorePurchaseFocus} />
    </Surface>
  );
}
