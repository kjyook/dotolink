import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from 'react';
import { AccessibilityInfo, AppState, Pressable, StyleSheet, View, useWindowDimensions } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

import { useSquirrelReducedMotion } from '../../../components/ui';
import { classifyPetQuestion } from '../intent/pet-rule-ko-v1';
import { recommendationRegionText, type PetIntentDecision } from '../intent/pet-intent-contract';
import {
  DRAFT_BUSY_CARD,
  EMPTY_LIBRARY_CARD,
  PET_CARD_VISIBLE_LIMIT,
  RECOMMEND_HANDOFF_CARD,
  RECOMMEND_HANDOFF_TEXT,
  SCHEDULE_DONE_CARD,
  entryPetCard,
  extractionPetCards,
  liveCards,
  visiblePetCards,
  type PetCard,
  type PetExtractionRowView,
} from '../model/pet-cards';
import type { PetQuota } from '@pinpop/shared/pet-companion';

import {
  PET_DAILY_LIMIT,
  PET_PRICE,
  askPetAi,
  petChargeLine,
  petRefundText,
  preparePetQuestion,
  readPetAiQuota,
  type PetAiPort,
  type PetPendingQuestion,
} from '../model/pet-ai';
import { petRefundTraceLine, petTraceLine, type PetChip, type PetTier } from '../model/pet-chips';
import type { PetDataPort } from '../model/pet-data-port';
import { cardPlacement, petSafeRect, type PetPoint } from '../model/pet-geometry';
import { runPetIntent, type PetHandlerOutcome, type PetPlaceRow } from '../model/pet-handlers';
import { addKstDays, kstDate, msUntilNextKstDay, plannedDateForTime } from '../model/pet-kst';
import { PET_SIZE_SCALE, petResting, type PetPreferencesStore } from '../model/pet-preferences';
import { installedPetPreferencesStore } from '../model/pet-preferences-installed';
import type { PetPose } from './pet-assets';
import { PetAvatar } from './pet-avatar';
import type { PetBurst } from './pet-flourish';
import type { PetReaction, PetReactionKind } from './pet-motion';
import { PET_BAR_SIZE, PET_CARD_HEIGHT, PetBar, PetCardStack, PetPeek } from './pet-overlay-parts';
import { PetSettingsSheet, PetTalkSheet, type PetTalkState } from './pet-sheets';
import { PET_BASE_SIZE, PET_EDGE_MARGIN, PET_PEEK_SIZE } from './pet-theme';

export type PetScheduleSeed =
  | Readonly<{
      kind: 'COURSE_FROM_PLACES';
      key: string;
      places: readonly Readonly<{ cardId: string; displayName: string; address: string | null }>[];
    }>
  | Readonly<{ kind: 'DAY_QUERY'; key: string; query: string; plannedForDate: string | null }>
  /** `pet-ai-recommend-handoff` R4: prefill the existing recommendation input; the user presses "추천받기". */
  | Readonly<{ kind: 'PLACE_QUERY'; key: string; query: string; region: string | null; plannedForDate: string | null }>;

export type PetSeedEvent = Readonly<{ key: string; status: 'busy' | 'created' }>;

export type PetCompanionHostProps = Readonly<{
  /** Root-screen eligibility computed by App (R1). */
  eligible: boolean;
  /** Changes on logout/owner switch; all conversation, seed and card state is dropped. */
  ownerKey: string;
  /** Height the pet must keep clear at the bottom (navigation, FAB group, sheet handle). */
  bottomBand: number;
  /** Current root tab, used only for the pet's one-line greeting when the tab changes. */
  route?: string;
  data: PetDataPort | null;
  /**
   * `squirrel-pet-ai-questions` paid step. App passes null when the My Home client flag is off or nobody is signed in;
   * then no paid surface shows (R1).
   */
  ai?: PetAiPort | null;
  extractionRows: readonly PetExtractionRowView[];
  /** `candidate`: the highlight is a candidate choice (`READY`), which alone gets the candidate wording. */
  entryPending: Readonly<{ count: number; revision: string; candidate: boolean }> | null;
  seedEvent: PetSeedEvent | null;
  /**
   * `pet-ai-recommend-handoff` R4: App computes it with the same rule as the Native day mode. False sends a paid
   * `RECOMMEND_NEW` answer to the unvisited saved places instead of a `PLACE_QUERY` seed.
   */
  recommendationHandoff?: boolean;
  preferences?: PetPreferencesStore;
  onOpenNotifications: () => void;
  onOpenResult: (jobId: string) => void;
  onOpenShareGuide: () => void;
  /** `me` is the My Page tab, where quests collect acorns (R11). */
  onSelectRoute: (route: 'map' | 'archive' | 'queue' | 'me') => void;
  onScheduleSeed: (seed: PetScheduleSeed) => void;
}>;

const BLINK_EVERY_MS = 7000;
const BLINK_MS = 240;
const SLEEP_AFTER_MS = 12000;
const TOP_BAND = 56;
/** The pet "goes off to look" for at least this long so the progress card is readable (prototype 1.4s). */
const ASK_MIN_MS = 1200;
const TRIPLE_TAP_WINDOW_MS = 700;
const ROUTE_LINES: Readonly<Record<string, string>> = {
  map: '이 근처도 볼래?',
  archive: '보관함 구경하자!',
  queue: '일정 짜볼까?',
  community: '둘러보는 중',
  me: '내 방이다!',
};

const NO_NOTES_CARD: PetCard = {
  key: 'info:no-notes',
  kind: 'info',
  title: '새 알림이 없어요',
  subtitle: '다람쥐가 하던 일이 여기 모여요',
  action: { kind: 'none' },
};

let seedSequence = 0;
const nextSeedKey = () => `pet-${Date.now().toString(36)}-${(seedSequence += 1)}`;

type AskJob = Readonly<{
  key: string;
  question: string;
  trace: string;
  outcome: PetHandlerOutcome | null;
}>;

function answerSummary(outcome: PetHandlerOutcome): string {
  switch (outcome.kind) {
    case 'places': return outcome.places.length > 0 ? `${outcome.places.length}곳을 찾았어요` : '찾은 곳이 없어요';
    case 'visits': return `다녀온 곳 ${outcome.visits.length}곳이에요`;
    case 'message':
    case 'error': return outcome.text;
    default: return '다 찾았어요';
  }
}

export function PetCompanionHost(props: PetCompanionHostProps) {
  const store = props.preferences ?? installedPetPreferencesStore();
  const snapshot = useSyncExternalStore(store.subscribe, store.getSnapshot, store.getSnapshot);
  useEffect(() => { void store.load(); }, [store]);
  if (!snapshot.loaded || !snapshot.value.enabled) return null;
  return <PetCompanionSession key={props.ownerKey} {...props} store={store} />;
}

function PetCompanionSession({
  eligible,
  bottomBand,
  route,
  data,
  ai = null,
  extractionRows,
  entryPending,
  seedEvent,
  recommendationHandoff = false,
  store,
  onOpenNotifications,
  onOpenResult,
  onOpenShareGuide,
  onSelectRoute,
  onScheduleSeed,
}: PetCompanionHostProps & { store: PetPreferencesStore }) {
  const { value: preferences, persistFailed } = useSyncExternalStore(store.subscribe, store.getSnapshot, store.getSnapshot);
  const reducedMotion = useSquirrelReducedMotion();
  const insets = useSafeAreaInsets();
  const window = useWindowDimensions();
  const size = Math.round(PET_BASE_SIZE * PET_SIZE_SCALE[preferences.size]);
  const rect = useMemo(
    () => petSafeRect({ width: window.width, height: window.height, topBand: insets.top + TOP_BAND, bottomBand, size, margin: PET_EDGE_MARGIN }),
    [bottomBand, insets.top, size, window.height, window.width],
  );
  const [now, setNow] = useState(() => Date.now());
  const hidden = preferences.hidden || petResting(preferences, kstDate(now));
  // Resting ends at the next KST day even if the app stays in the foreground across midnight.
  const restingNow = petResting(preferences, kstDate(now));
  useEffect(() => {
    if (!restingNow) return;
    const wake = setTimeout(() => setNow(Date.now()), msUntilNextKstDay(Date.now()) + 50);
    return () => clearTimeout(wake);
  }, [now, restingNow]);

  // ── pose clock (R3) ──
  const [base, setBase] = useState<'idle' | 'sleeping'>('idle');
  const [transient, setTransient] = useState<{ pose: PetPose; until: number } | null>(null);
  const [blink, setBlink] = useState(false);
  const [lifted, setLifted] = useState(false);
  const [talk, setTalk] = useState<PetTalkState>({ phase: 'idle' });
  const [talkOpen, setTalkOpen] = useState(false);
  const [privacyFailed, setPrivacyFailed] = useState(false);
  const privacyFlight = useRef(false);
  const privacyGeneration = useRef(0);
  useEffect(() => {
    privacyGeneration.current += 1;
    setPrivacyFailed(false);
  }, [talk.phase, talkOpen]);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const [barOpen, setBarOpen] = useState(false);
  const [cardsExpanded, setCardsExpanded] = useState(false);
  const [foreground, setForeground] = useState(AppState.currentState === 'active');
  const [touchedAt, setTouchedAt] = useState(() => Date.now());
  const [leaving, setLeaving] = useState(false);
  const active = eligible && foreground && !hidden;

  // ── prototype flourishes: speech bubble, body reaction, particles ──
  const [bubble, setBubble] = useState<{ text: string; until: number } | null>(null);
  const [reaction, setReaction] = useState<PetReaction | null>(null);
  const [burst, setBurst] = useState<PetBurst | null>(null);
  const nonce = useRef(0);
  const say = useCallback((text: string, ms: number) => setBubble({ text, until: Date.now() + ms }), []);
  const react = useCallback((kind: PetReactionKind) => setReaction({ kind, nonce: (nonce.current += 1) }), []);
  const sparkle = useCallback((glyphs: readonly string[]) => setBurst({ glyphs, nonce: (nonce.current += 1) }), []);
  useEffect(() => {
    if (bubble === null) return;
    const clear = setTimeout(() => setBubble(null), Math.max(0, bubble.until - Date.now()));
    return () => clearTimeout(clear);
  }, [bubble]);

  const sleeping = useRef(false);
  sleeping.current = base === 'sleeping';
  const touch = useCallback(() => {
    if (sleeping.current) say('으응…?', 1400);
    setTouchedAt(Date.now());
    setBase('idle');
  }, [say]);
  const flash = useCallback((pose: PetPose, ms: number) => {
    // Reduced Motion still switches poses, just without motion (static first frames, R3).
    setTransient({ pose, until: Date.now() + ms });
  }, []);

  useEffect(() => {
    const subscription = AppState.addEventListener('change', (state) => {
      const next = state === 'active';
      setForeground(next);
      if (next) { setNow(Date.now()); setTransient(null); setBlink(false); setTouchedAt(Date.now()); setBase('idle'); }
    });
    return () => subscription.remove();
  }, []);

  // Sleep is a posture change, not motion: under Reduced Motion it still happens, as an instant switch (R3).
  useEffect(() => {
    if (!active || barOpen) return;
    const sleep = setTimeout(() => setBase('sleeping'), Math.max(0, SLEEP_AFTER_MS - (Date.now() - touchedAt)));
    return () => clearTimeout(sleep);
  }, [active, barOpen, touchedAt]);

  useEffect(() => {
    if (!active || reducedMotion || base !== 'idle') return;
    let off: ReturnType<typeof setTimeout> | null = null;
    const every = setInterval(() => {
      setBlink(true);
      off = setTimeout(() => setBlink(false), BLINK_MS);
    }, BLINK_EVERY_MS);
    return () => { clearInterval(every); if (off !== null) clearTimeout(off); };
  }, [active, base, reducedMotion]);

  useEffect(() => {
    if (transient === null) return;
    const clear = setTimeout(() => setTransient(null), Math.max(0, transient.until - Date.now()));
    return () => clearTimeout(clear);
  }, [transient]);

  // First appearance: wave and say hello (prototype `init`).
  const greeted = useRef(false);
  useEffect(() => {
    if (!active || greeted.current) return;
    greeted.current = true;
    flash('greeting', 2600);
    const hello = setTimeout(() => say('나 여기 있어', 2200), 700);
    return () => clearTimeout(hello);
  }, [active, flash, say]);

  // Tab changes: a one-liner for the new root screen (prototype `go`).
  const lastRoute = useRef(route);
  useEffect(() => {
    if (lastRoute.current === route) return;
    lastRoute.current = route;
    if (!active || route === undefined || ROUTE_LINES[route] === undefined) return;
    say(ROUTE_LINES[route]!, 1800);
  }, [active, route, say]);

  // ── answers: the pet takes the question away and comes back with a card (Figma 05→06→07) ──
  const [askJobs, setAskJobs] = useState<readonly AskJob[]>([]);
  const working = askJobs.some((job) => job.outcome === null);

  const pose: PetPose = lifted ? 'lifted'
      : transient !== null ? transient.pose
        : working ? 'thinking'
          : base === 'sleeping' ? 'sleeping'
            : blink ? 'blink' : 'idle';

  // ── cards (R4/R5) ──
  const [dismissed, setDismissed] = useState<ReadonlySet<string>>(new Set());
  const [readKeys, setReadKeys] = useState<ReadonlySet<string>>(new Set());
  const [extraCards, setExtraCards] = useState<readonly PetCard[]>([]);
  const [libraryEmpty, setLibraryEmpty] = useState(false);
  const entryShown = useRef(new Set<string>());
  const handledSeedEvents = useRef(new Set<string>());
  const pendingSeedKeys = useRef(new Set<string>());
  const firstSeen = useRef(new Map<string, number>());

  useEffect(() => {
    if (!seedEvent || handledSeedEvents.current.has(`${seedEvent.key}:${seedEvent.status}`) || !pendingSeedKeys.current.has(seedEvent.key)) return;
    handledSeedEvents.current.add(`${seedEvent.key}:${seedEvent.status}`);
    const card = seedEvent.status === 'created' ? SCHEDULE_DONE_CARD(seedEvent.key) : DRAFT_BUSY_CARD(seedEvent.key);
    if (seedEvent.status === 'created') {
      pendingSeedKeys.current.delete(seedEvent.key);
      flash('excited', 2400);
      sparkle(['✨', '🌰']);
    }
    // A busy or finished seed replaces its "추천 입력을 채워 뒀어요" card.
    const handoff = RECOMMEND_HANDOFF_CARD(seedEvent.key, null).key;
    setExtraCards((cards) => [card, ...cards.filter((existing) => existing.key !== card.key && existing.key !== handoff)]);
  }, [flash, seedEvent, sparkle]);

  // While the library looks empty, a finished extraction (a save may have landed) or a return to the
  // foreground re-reads it, so the empty-library card does not linger after the first save.
  const librarySignal = libraryEmpty ? extractionRows.map((row) => `${row.jobId}:${row.status}`).join('|') : '';
  useEffect(() => {
    if (!eligible || hidden || data === null || !foreground) return;
    const abort = new AbortController();
    void data.readLibrary({ execution: 'ALL', category: null, q: null, cursor: null }, abort.signal).then((page) => {
      if (!abort.signal.aborted && page !== null) setLibraryEmpty(page.activeTotal === 0);
    });
    return () => abort.abort();
  }, [data, eligible, foreground, hidden, librarySignal]);

  const entryCard = entryPending ? entryPetCard(entryPending.count, entryPending.revision, entryPending.candidate) : null;
  useEffect(() => {
    if (!entryCard || !active || entryShown.current.has(entryCard.key)) return;
    entryShown.current.add(entryCard.key);
    flash('greeting', 1800);
  }, [active, entryCard, flash]);

  const askCards = useMemo<readonly PetCard[]>(() => askJobs.map((job) => (job.outcome === null
    ? { key: job.key, kind: 'progress', title: job.question, subtitle: '찾아보는 중…', action: { kind: 'none' } }
    : { key: job.key, kind: 'done', title: job.question, subtitle: answerSummary(job.outcome), action: { kind: 'open-answer', key: job.key } })), [askJobs]);

  const allCards = useMemo(() => [
    ...askCards,
    ...extraCards,
    ...extractionPetCards(extractionRows),
    ...(entryCard ? [entryCard] : []),
    ...(libraryEmpty ? [EMPTY_LIBRARY_CARD] : []),
  ].filter((card) => !dismissed.has(card.key)), [askCards, dismissed, entryCard, extraCards, extractionRows, libraryEmpty]);
  // A card's time on screen starts only once the pet can actually show it.
  if (active) for (const card of allCards) if (!firstSeen.current.has(card.key)) firstSeen.current.set(card.key, Date.now());

  // Re-check expiry while something is floating with a timer.
  const [tick, setTick] = useState(() => Date.now());
  const timedCount = allCards.filter((card) => card.kind !== 'progress').length;
  useEffect(() => {
    if (timedCount === 0) return;
    const every = setInterval(() => setTick(Date.now()), 1000);
    return () => clearInterval(every);
  }, [timedCount]);
  const floating = cardsExpanded ? allCards : liveCards(allCards, firstSeen.current, Math.max(tick, Date.now()));
  const shown = visiblePetCards(floating, new Set());
  const unread = allCards.filter((card) => card.kind !== 'progress' && !readKeys.has(card.key));

  // A new note makes the pet look up (prototype `pushNote` → alert pose).
  const noticed = useRef(new Set<string>());
  useEffect(() => {
    let fresh = false;
    for (const card of unread) {
      if (noticed.current.has(card.key)) continue;
      noticed.current.add(card.key);
      if (card.action.kind !== 'open-answer' && card.kind !== 'done') fresh = true;
    }
    if (fresh && active) flash('alert', 1200);
  }, [active, flash, unread]);

  const announced = useRef(new Set<string>());
  useEffect(() => {
    if (!active) return;
    for (const card of shown.cards) {
      if (announced.current.has(card.key)) continue;
      announced.current.add(card.key);
      AccessibilityInfo.announceForAccessibility(`${card.title}. ${card.subtitle}`);
    }
  }, [active, shown.cards]);

  const markRead = (keys: readonly string[]) => setReadKeys((current) => new Set([...current, ...keys]));
  const pressCard = (card: PetCard) => {
    touch();
    markRead([card.key]);
    switch (card.action.kind) {
      case 'open-result': onOpenResult(card.action.jobId); break;
      case 'open-notifications': onOpenNotifications(); break;
      case 'share-guide': onOpenShareGuide(); break;
      case 'open-queue': onSelectRoute('queue'); break;
      case 'open-answer': {
        const answerKey = (card.action as { key: string }).key;
        const job = askJobs.find((entry) => entry.key === answerKey) ?? handoffAnswers.current.get(answerKey);
        if (job?.outcome) {
          setTalk({ phase: 'result', question: job.question, trace: job.trace, outcome: job.outcome });
          setBarOpen(false);
          setTalkOpen(true);
        }
        break;
      }
      case 'none': return;
    }
    if (card.kind !== 'progress') setDismissed((keys) => new Set([...keys, card.key]));
  };
  const toggleCards = () => {
    touch();
    setCardsExpanded((open) => {
      if (!open) markRead(allCards.map((card) => card.key));
      return !open;
    });
  };

  // ── talk (R7–R12) ──
  const flights = useRef(new Set<AbortController>());
  /** `pet-ai-recommend-handoff` R4: the trace behind each "추천 입력을 채워 뒀어요" card. */
  const handoffAnswers = useRef(new Map<string, AskJob>());
  useEffect(() => () => { for (const flight of flights.current) flight.abort(); }, []);
  const ask = useCallback((question: string, decision: PetIntentDecision, tier: PetTier, charge: string | null = null) => {
    const trace = petTraceLine(question, decision, tier, charge);
    if (decision.intent === 'PLAN_DAY') {
      setTalk({ phase: 'idle' });
      setTalkOpen(false);
      const seed: PetScheduleSeed = {
        kind: 'DAY_QUERY',
        key: nextSeedKey(),
        query: question,
        plannedForDate: plannedDateForTime(decision.slots.time, Date.now()),
      };
      pendingSeedKeys.current.add(seed.key);
      onScheduleSeed(seed);
      return;
    }
    if (decision.intent === 'RECOMMEND_NEW' && recommendationHandoff) {
      setTalk({ phase: 'idle' });
      setTalkOpen(false);
      const seed: PetScheduleSeed = {
        kind: 'PLACE_QUERY',
        key: nextSeedKey(),
        query: question,
        region: recommendationRegionText(question, decision.slots.region),
        plannedForDate: plannedDateForTime(decision.slots.time, Date.now()),
      };
      pendingSeedKeys.current.add(seed.key);
      const card = RECOMMEND_HANDOFF_CARD(seed.key, charge);
      if (card.action.kind === 'open-answer') {
        handoffAnswers.current.set(card.action.key, { key: card.action.key, question, trace, outcome: { kind: 'message', text: RECOMMEND_HANDOFF_TEXT, action: null } });
      }
      setExtraCards((cards) => [card, ...cards.filter((existing) => existing.key !== card.key)]);
      onScheduleSeed(seed);
      return;
    }
    if (decision.intent === 'SHOW_JOBS') {
      setTalkOpen(false);
      setBarOpen(false);
      setCardsExpanded(true);
      return;
    }
    if (decision.intent === 'HELP') {
      setTalk({ phase: 'result', question, trace, outcome: { kind: 'help' } as PetHandlerOutcome });
      return;
    }
    if (data === null) {
      setTalk({ phase: 'result', question, trace, outcome: { kind: 'message', text: '로그인하면 저장한 장소로 도와줄 수 있어요.', action: null } });
      return;
    }
    // Close the sheet; the pet carries the question off and returns with a card.
    const key = `ask:${nextSeedKey()}`;
    setTalk({ phase: 'idle' });
    setTalkOpen(false);
    setAskJobs((jobs) => [...jobs, { key, question, trace, outcome: null }]);
    const abort = new AbortController();
    flights.current.add(abort);
    const started = Date.now();
    const finish = (outcome: PetHandlerOutcome) => {
      if (abort.signal.aborted) return;
      setTimeout(() => {
        if (abort.signal.aborted) return;
        flights.current.delete(abort);
        setAskJobs((jobs) => jobs.map((job) => (job.key === key ? { ...job, outcome } : job)));
        // The done card shares the progress card's key; its 10s on screen starts now, not when the lookup began.
        firstSeen.current.delete(key);
        if (outcome.kind === 'places' || outcome.kind === 'visits') {
          flash('excited', 1800);
          sparkle(['✨', '🌰']);
          say('다 찾았어!', 1800);
        }
      }, Math.max(0, ASK_MIN_MS - (Date.now() - started)));
    };
    void runPetIntent(question, decision, data, abort.signal).then(
      finish,
      () => finish({ kind: 'error', text: '지금은 불러오지 못했어요. 잠시 뒤 다시 물어봐 주세요.' }),
    );
  }, [data, flash, onScheduleSeed, recommendationHandoff, say, sparkle]);

  // ── paid step (`squirrel-pet-ai-questions` R1, R5, R6, R11) ──
  const [quota, setQuota] = useState<PetQuota | null>(null);
  // R1: a 503 hides the offer for this owner epoch (this session lives for one owner); a 429 for that KST day.
  const [aiUnavailable, setAiUnavailable] = useState(false);
  const [aiHiddenDay, setAiHiddenDay] = useState<string | null>(null);
  const pending = useRef<PetPendingQuestion | null>(null);
  const today = kstDate(Date.now());
  const aiOpen = ai !== null && !aiUnavailable && aiHiddenDay !== today;
  const aiOffer = aiOpen && (quota === null || quota.used < PET_DAILY_LIMIT);
  const hideForToday = useCallback(() => setAiHiddenDay(kstDate(Date.now())), []);

  // Figma 03: the talk sheet shows the balance card once the quota answers. Reading it never charges.
  useEffect(() => {
    if (!talkOpen || ai === null || aiUnavailable) return;
    const abort = new AbortController();
    void readPetAiQuota(ai, abort.signal).then((result) => {
      if (abort.signal.aborted) return;
      if (result.kind === 'quota') setQuota(result.quota);
      else if (result.kind === 'unavailable') setAiUnavailable(true);
    });
    return () => abort.abort();
  }, [ai, aiUnavailable, talkOpen]);

  const message = (question: string, text: string) =>
    setTalk({ phase: 'result', question, trace: '', outcome: { kind: 'message', text, action: null } });

  const offerAi = (question: string) => {
    if (ai === null) return;
    touch();
    setTalk({ phase: 'ai-checking', question });
    const abort = new AbortController();
    flights.current.add(abort);
    void readPetAiQuota(ai, abort.signal).then((result) => {
      flights.current.delete(abort);
      if (abort.signal.aborted) return;
      switch (result.kind) {
        case 'quota': {
          setQuota(result.quota);
          if (result.quota.used >= PET_DAILY_LIMIT) {
            hideForToday();
            message(question, '오늘은 AI에게 더 물어볼 수 없어요. 내일 다시 물어봐 주세요.');
          } else if (result.quota.inFlight) message(question, '앞의 질문을 아직 찾는 중이에요. 잠시 뒤에 다시 물어봐 주세요.');
          else if (result.quota.balance < PET_PRICE) setTalk({ phase: 'ai-insufficient', question, balance: result.quota.balance });
          else setTalk({ phase: 'ai-confirm', question, quota: result.quota });
          return;
        }
        case 'unavailable':
          setAiUnavailable(true);
          message(question, '지금은 AI에게 물어볼 수 없어요.');
          return;
        case 'offline':
          message(question, '인터넷 연결을 확인해 주세요.');
          return;
        case 'signed-out':
          setTalk({ phase: 'idle' });
          setTalkOpen(false);
      }
    });
  };

  const runPaid = (question: PetPendingQuestion) => {
    if (ai === null) return;
    const key = `ask:${nextSeedKey()}`;
    setTalk({ phase: 'idle' });
    setTalkOpen(false);
    setAskJobs((jobs) => [...jobs, { key, question: question.question, trace: '', outcome: null }]);
    const abort = new AbortController();
    flights.current.add(abort);
    const started = Date.now();
    const drop = () => {
      flights.current.delete(abort);
      setAskJobs((jobs) => jobs.filter((job) => job.key !== key));
    };
    const reopen = (state: PetTalkState) => { drop(); setBarOpen(false); setTalk(state); setTalkOpen(true); };
    const finish = (outcome: PetHandlerOutcome, trace: string) => {
      if (abort.signal.aborted) return;
      setTimeout(() => {
        if (abort.signal.aborted) return;
        flights.current.delete(abort);
        setAskJobs((jobs) => jobs.map((job) => (job.key === key ? { ...job, trace, outcome } : job)));
        firstSeen.current.delete(key);
        if (outcome.kind === 'places' || outcome.kind === 'visits') {
          flash('excited', 1800);
          sparkle(['✨', '🌰']);
          say('다 찾았어!', 1800);
        }
      }, Math.max(0, ASK_MIN_MS - (Date.now() - started)));
    };
    void askPetAi(ai, question, abort.signal).then((result) => {
      if (abort.signal.aborted) return;
      switch (result.kind) {
        case 'answer': {
          pending.current = null;
          const { interpretation } = result.answer;
          setQuota((current) => (current === null ? current : { ...current, kstDate: interpretation.kstDate, balance: interpretation.balance, used: interpretation.used, inFlight: false }));
          const charge = petChargeLine(interpretation);
          if (result.answer.kind === 'refunded') {
            finish({ kind: 'message', text: petRefundText(result.answer), action: null }, petRefundTraceLine(charge));
            return;
          }
          const decision: PetIntentDecision = { intent: result.answer.intent, slots: result.answer.slots };
          const trace = petTraceLine(question.question, decision, 'ai', charge);
          if (decision.intent === 'PLAN_DAY' || decision.intent === 'SHOW_JOBS' || (decision.intent === 'RECOMMEND_NEW' && recommendationHandoff)) {
            drop();
            ask(question.question, decision, 'ai', charge);
            return;
          }
          if (data === null) {
            finish({ kind: 'message', text: '로그인하면 저장한 장소로 도와줄 수 있어요.', action: null }, trace);
            return;
          }
          void runPetIntent(question.question, decision, data, abort.signal).then(
            (outcome) => finish(outcome, trace),
            () => finish({ kind: 'error', text: '지금은 불러오지 못했어요. 잠시 뒤 다시 물어봐 주세요.' }, trace),
          );
          return;
        }
        case 'insufficient':
          pending.current = null;
          reopen({ phase: 'ai-insufficient', question: question.question, balance: result.balance });
          return;
        case 'daily-limit':
          pending.current = null;
          hideForToday();
          finish({ kind: 'error', text: '오늘은 AI에게 더 물어볼 수 없어요. 내일 다시 물어봐 주세요.' }, '');
          return;
        case 'unavailable':
          // The request left: a settlement may sit behind this 503, so keep the id for "다시 확인" (R5).
          setAiUnavailable(true);
          reopen({ phase: 'ai-unknown', question: question.question });
          return;
        case 'in-progress':
          reopen({ phase: 'ai-unknown', question: question.question, reason: 'in-progress' });
          return;
        case 'unknown':
          reopen({ phase: 'ai-unknown', question: question.question, reason: 'unknown' });
          return;
        case 'retry-later':
          pending.current = null;
          finish({ kind: 'error', text: '잠시 뒤 다시 물어봐 주세요. 도토리는 빠지지 않았어요.' }, '');
          return;
        case 'rejected':
          pending.current = null;
          finish({ kind: 'error', text: '지금은 AI에게 물어볼 수 없어요. 도토리는 빠지지 않았어요.' }, '');
          return;
        case 'signed-out':
          pending.current = null;
          drop();
          return;
        case 'stale':
          drop();
      }
    });
  };

  const confirmAi = () => {
    if (ai === null || talk.phase !== 'ai-confirm') return;
    touch();
    const question = talk.question;
    setTalk({ phase: 'ai-checking', question });
    void preparePetQuestion(ai, question).then((prepared) => {
      if (prepared === null) { message(question, '지금은 AI에게 물어볼 수 없어요.'); return; }
      pending.current = prepared;
      runPaid(prepared);
    });
  };
  const recheckAi = () => {
    touch();
    const kept = pending.current;
    if (kept === null) { setTalk({ phase: 'idle' }); return; }
    runPaid(kept);
  };
  // `pet-ai-gemini-notice` R3: the link never touches the paid request; a failure only shows an inline note.
  const openPrivacy = () => {
    if (ai === null || privacyFlight.current) return;
    touch();
    privacyFlight.current = true;
    const generation = privacyGeneration.current;
    setPrivacyFailed(false);
    void ai.openPrivacyPolicy()
      .then((result) => result === 'opened', () => false)
      .then((opened) => {
        privacyFlight.current = false;
        if (!opened && generation === privacyGeneration.current) setPrivacyFailed(true);
      });
  };
  const talkAi = ai === null ? undefined : {
    offer: aiOffer,
    quota: aiOpen ? quota : null,
    onOffer: offerAi,
    onConfirm: confirmAi,
    onCancel: () => setTalk(talk.phase === 'ai-confirm' ? { phase: 'cliff', question: talk.question } : { phase: 'idle' }),
    onCollect: () => { setTalk({ phase: 'idle' }); setTalkOpen(false); onSelectRoute('me'); },
    onRecheck: recheckAi,
    onOpenPrivacy: openPrivacy,
    privacyUnavailable: privacyFailed,
  };

  const submit = (text: string) => {
    touch();
    const result = classifyPetQuestion(text);
    if (result.kind === 'invalid') return;
    if (result.kind === 'cliff') {
      setTalk({ phase: 'cliff', question: result.question });
      return;
    }
    ask(result.question, { intent: result.intent, slots: result.slots }, 'rule');
  };
  const chip = (selected: PetChip) => { touch(); ask(selected.question, selected.decision, 'chip'); };
  const closeTalk = () => { setTalkOpen(false); setTalk({ phase: 'idle' }); };
  const schedule = (rows: readonly PetPlaceRow[]) => {
    const seed: PetScheduleSeed = {
      kind: 'COURSE_FROM_PLACES',
      key: nextSeedKey(),
      places: rows.slice(0, 10).map((row) => ({ cardId: row.cardId, displayName: row.displayName, address: row.address })),
    };
    pendingSeedKeys.current.add(seed.key);
    setTalkOpen(false);
    onScheduleSeed(seed);
  };
  const browse = (target: 'map' | 'archive') => { setTalkOpen(false); onSelectRoute(target); };
  const talkAction = (action: 'map' | 'archive' | 'share-guide') => {
    setTalkOpen(false);
    if (action === 'share-guide') onOpenShareGuide();
    else onSelectRoute(action);
  };

  // ── gestures ──
  const [point, setPoint] = useState<PetPoint | null>(null);
  const taps = useRef({ count: 0, at: 0 });
  const tap = () => {
    touch();
    const at = Date.now();
    taps.current = { count: at - taps.current.at < TRIPLE_TAP_WINDOW_MS ? taps.current.count + 1 : 1, at };
    if (taps.current.count >= 3) {
      taps.current = { count: 0, at: 0 };
      react('tickle');
      flash('petted', 1100);
      say('간지러워!', 1200);
      sparkle(['💫', '💫']);
      return;
    }
    react('hop');
    flash('petted', 900);
    sparkle(['💛', '✨']);
    setBarOpen((open) => !open);
  };
  const recall = () => {
    store.update({ hidden: false, restUntil: null });
    setTouchedAt(Date.now());
    setBase('idle');
    react('land');
    flash('greeting', 1600);
    say('불렀어?', 1600);
  };
  const restTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  useEffect(() => () => { if (restTimer.current !== null) clearTimeout(restTimer.current); }, []);

  // An open pet sheet stays while root eligibility drops: App's eligibility follows the navigation bar, which hides
  // under the software keyboard, so typing in the talk sheet must not unmount the sheet that raised the keyboard.
  const sheetOpen = talkOpen || settingsOpen;
  if (!eligible && !sheetOpen) return null;
  if (rect === null) return null;
  const petY = point?.y ?? rect.top + (rect.bottom - rect.top) * (preferences.position?.y ?? 0.62);
  const petX = point?.x ?? rect.right;

  if (hidden) {
    const peekTop = Math.min(window.height - bottomBand - PET_PEEK_SIZE.height, Math.max(insets.top + TOP_BAND, petY + size / 2 - PET_PEEK_SIZE.height / 2));
    return (
      <View pointerEvents="box-none" style={StyleSheet.absoluteFill} testID="pet-layer">
        <PetPeek top={peekTop} reducedMotion={reducedMotion} onPress={recall} />
      </View>
    );
  }

  // Figma 02/08: the bar and the cards share one right edge, 24pt past the pet's right side.
  const trailingEdge = petX + size + 24;
  const barBelow = petY + size + 8 + PET_BAR_SIZE.height <= window.height - bottomBand;
  const barTop = barBelow ? petY + size + 8 : petY - PET_BAR_SIZE.height - 8;
  const barLeft = Math.min(window.width - PET_BAR_SIZE.width - PET_EDGE_MARGIN, Math.max(PET_EDGE_MARGIN, trailingEdge - PET_BAR_SIZE.width));
  // The bell always answers: with nothing to show it says so instead of doing nothing.
  const allShown = cardsExpanded ? (allCards.length > 0 ? allCards : [NO_NOTES_CARD]) : shown.cards;
  const overflowRow = (overflow: number) => (overflow > 0 && !cardsExpanded ? 20 : 0);
  const stackHeight = Math.min(allShown.length, cardsExpanded ? allShown.length : PET_CARD_VISIBLE_LIMIT) * PET_CARD_HEIGHT + overflowRow(shown.overflow);
  const cardWidth = Math.min(224, window.width - PET_EDGE_MARGIN * 2);
  const topLimit = insets.top + TOP_BAND;
  const bottomLimit = window.height - bottomBand;
  const placement = cardPlacement(petY, size, stackHeight, topLimit, bottomLimit);
  const belowTop = barOpen && barBelow ? barTop + PET_BAR_SIZE.height + 8 : petY + size + 8;
  const room = Math.max(0, placement === 'above' ? petY - topLimit - 8 : bottomLimit - belowTop);
  // A short viewport may not hold the collapsed stack on either side: keep what fits and fold the rest into +N.
  // Reserve the +N row only when something actually has to fold.
  const fitting = cardsExpanded || stackHeight <= room ? allShown.length : Math.max(1, Math.min(allShown.length, Math.floor((room - overflowRow(1)) / PET_CARD_HEIGHT)));
  const cards = allShown.slice(0, fitting);
  const hiddenCount = cardsExpanded ? 0 : shown.overflow + allShown.length - fitting;
  // The +N row only shows when it fits too; the bell list still holds every card.
  const overflowCount = room >= cards.length * PET_CARD_HEIGHT + overflowRow(hiddenCount) ? hiddenCount : 0;
  const usedHeight = Math.min(cardsExpanded ? Math.max(PET_CARD_HEIGHT, room) : Number.POSITIVE_INFINITY, cards.length * PET_CARD_HEIGHT + overflowRow(overflowCount));
  const cardsTop = placement === 'above' ? petY - usedHeight - 8 : belowTop;
  const cardsLeft = Math.min(window.width - cardWidth - PET_EDGE_MARGIN, Math.max(PET_EDGE_MARGIN, trailingEdge - cardWidth));
  const maxHeight = Math.max(PET_CARD_HEIGHT, room);
  const badge = lifted ? 0 : unread.length;

  return (
    <View pointerEvents="box-none" style={StyleSheet.absoluteFill} testID="pet-layer">
      {(barOpen || cardsExpanded) && !sheetOpen ? (
        // Tapping anywhere else folds the bar and the bell list away (prototype outside tap).
        <Pressable
          cssInterop={false}
          testID="pet-dismiss-catcher"
          accessible={false}
          style={StyleSheet.absoluteFill}
          onPress={() => { setBarOpen(false); setCardsExpanded(false); }}
        />
      ) : null}
      {!sheetOpen && !lifted && !leaving && (cardsExpanded || !barOpen || placement === 'above') ? (
        <PetCardStack
          cards={cards}
          overflow={overflowCount}
          expanded={cardsExpanded}
          left={cardsLeft}
          top={cardsTop}
          width={cardWidth}
          maxHeight={maxHeight}
          reducedMotion={reducedMotion}
          onPress={pressCard}
          onDismiss={(card) => { markRead([card.key]); setDismissed((keys) => new Set([...keys, card.key])); }}
        />
      ) : null}
      {/* Figma 03/07/09: while a sheet is open the pet sits on the sheet instead. */}
      {!sheetOpen ? <PetAvatar
        size={size}
        rect={rect}
        position={preferences.position}
        pose={pose}
        reducedMotion={reducedMotion}
        badge={badge}
        reaction={reaction}
        bubble={bubble?.text ?? null}
        burst={burst}
        working={working}
        leaving={leaving}
        onLeft={() => { setLeaving(false); store.update({ hidden: true }); }}
        onTap={tap}
        onLiftChange={(next) => {
          touch();
          setLifted(next);
          if (next) { setBarOpen(false); setCardsExpanded(false); say('으아!', 900); }
        }}
        onDrop={(position) => {
          store.update({ position });
          say('여기 좋다', 1500);
          flash('petted', 900);
        }}
        onPointChange={setPoint}
        onAccessibilityMove={(direction) => store.update({ position: { x: direction === 'left' ? 0 : 1, y: preferences.position?.y ?? 0.62 } })}
      /> : null}
      {barOpen && !lifted && !sheetOpen && !leaving ? (
        <PetBar
          left={barLeft}
          top={barTop}
          badge={unread.length}
          cardsExpanded={cardsExpanded}
          reducedMotion={reducedMotion}
          onTalk={() => { touch(); setBarOpen(false); setCardsExpanded(false); setTalkOpen(true); }}
          onToggleCards={toggleCards}
          onMore={() => { touch(); setBarOpen(false); setCardsExpanded(false); setSettingsOpen(true); }}
        />
      ) : null}
      <PetTalkSheet
        visible={talkOpen}
        state={talk}
        showTrace={preferences.showTrace}
        onClose={closeTalk}
        onSubmit={submit}
        onChip={chip}
        onSchedule={schedule}
        onBrowse={browse}
        onAction={talkAction}
        onAskAgain={() => setTalk({ phase: 'idle' })}
        reducedMotion={reducedMotion}
        ai={talkAi}
      />
      <PetSettingsSheet
        visible={settingsOpen}
        preferences={preferences}
        persistFailed={persistFailed}
        reducedMotion={reducedMotion}
        onClose={() => setSettingsOpen(false)}
        onHide={() => { setSettingsOpen(false); setBarOpen(false); setCardsExpanded(false); setLeaving(true); }}
        onResetPosition={() => { setSettingsOpen(false); setPoint(null); store.update({ position: null }); react('land'); }}
        onSize={(next) => store.update({ size: next })}
        onTrace={(show) => store.update({ showTrace: show })}
        onRest={() => {
          setSettingsOpen(false);
          setBarOpen(false);
          say('잘자…', 1400);
          flash('sleeping', 1500);
          restTimer.current = setTimeout(() => {
            restTimer.current = null;
            store.update({ restUntil: addKstDays(kstDate(Date.now()), 1) });
            setNow(Date.now());
          }, reducedMotion ? 0 : 1500);
        }}
      />
    </View>
  );
}
