import { projectNaverCandidate, type PublicNeutralCandidate } from '@pinpop/shared';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AccessibilityInfo, StyleSheet } from 'react-native';

const hooks = vi.hoisted(() => {
  interface EffectSlot {
    cleanup?: () => void;
    deps?: readonly unknown[];
  }
  const runtime = {
    effectIndex: 0,
    effectSlots: [] as EffectSlot[],
    refIndex: 0,
    refSlots: [] as Array<{ current: unknown }>,
    stateIndex: 0,
    stateSlots: [] as unknown[],
    beginRender() {
      runtime.effectIndex = 0;
      runtime.refIndex = 0;
      runtime.stateIndex = 0;
    },
    reset() {
      for (const effect of runtime.effectSlots) effect.cleanup?.();
      runtime.effectSlots = [];
      runtime.refSlots = [];
      runtime.stateSlots = [];
      runtime.beginRender();
    },
    useEffect(effect: () => void | (() => void), deps?: readonly unknown[]) {
      const index = runtime.effectIndex++;
      const previous = runtime.effectSlots[index];
      const unchanged =
        previous?.deps !== undefined &&
        deps !== undefined &&
        previous.deps.length === deps.length &&
        previous.deps.every((value, dependencyIndex) => value === deps[dependencyIndex]);
      if (unchanged) return;
      previous?.cleanup?.();
      const cleanup = effect();
      runtime.effectSlots[index] = {
        cleanup: typeof cleanup === 'function' ? cleanup : undefined,
        deps,
      };
    },
    useRef<T>(initialValue: T) {
      const index = runtime.refIndex++;
      runtime.refSlots[index] ??= { current: initialValue };
      return runtime.refSlots[index] as { current: T };
    },
    useState<T>(initialValue: T | (() => T)) {
      const index = runtime.stateIndex++;
      if (!(index in runtime.stateSlots)) {
        runtime.stateSlots[index] =
          typeof initialValue === 'function' ? (initialValue as () => T)() : initialValue;
      }
      const setValue = (nextValue: T | ((previous: T) => T)) => {
        const previous = runtime.stateSlots[index] as T;
        runtime.stateSlots[index] =
          typeof nextValue === 'function' ? (nextValue as (value: T) => T)(previous) : nextValue;
      };
      return [runtime.stateSlots[index] as T, setValue] as const;
    },
  };
  return runtime;
});

const interactions = vi.hoisted(() => {
  const runtime = {
    deferred: false,
    tasks: [] as Array<{ cancelled: boolean; task: () => void }>,
    reset() {
      runtime.deferred = false;
      runtime.tasks = [];
    },
    runAfterInteractions(task: () => void) {
      if (!runtime.deferred) {
        task();
        return { cancel: vi.fn() };
      }
      const pending = { cancelled: false, task };
      runtime.tasks.push(pending);
      return {
        cancel: () => {
          pending.cancelled = true;
        },
      };
    },
    flush() {
      const pending = runtime.tasks;
      runtime.tasks = [];
      for (const entry of pending) {
        if (!entry.cancelled) entry.task();
      }
    },
  };
  return runtime;
});

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useRef: hooks.useRef,
    useState: hooks.useState,
  };
});

vi.mock('react-native-safe-area-context', () => ({
  useSafeAreaInsets: () => ({ bottom: 34, left: 0, right: 0, top: 47 }),
}));

vi.mock('react-native', async () => {
  const actual = await import('react-native-web');
  return {
    ...actual,
    AccessibilityInfo: {
      announceForAccessibility: vi.fn(),
      sendAccessibilityEvent: vi.fn(),
      setAccessibilityFocus: vi.fn(),
    },
    findNodeHandle: () => 1,
    InteractionManager: {
      runAfterInteractions: interactions.runAfterInteractions,
    },
  };
});

import { createNativePlaceResolutionDevFixtureV3 } from './dev-fixtures';
import {
  PlaceResolutionFailureScreen,
  UrlEntryBottomSheet,
  PlaceCandidateRowView,
  PlaceCandidateSelectionScreen,
} from './place-candidate-selection-screen';
import { createPlaceCandidateSelectionPresentation } from './resolution-model';
import { createPlaceCandidateSelectionState, togglePlaceCandidateSelection } from './selection-state';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function findElements(root: unknown, predicate: (element: TestElement) => boolean): TestElement[] {
  const matches: TestElement[] = [];
  const visit = (node: unknown): void => {
    if (Array.isArray(node)) {
      node.forEach(visit);
      return;
    }
    if (!isTestElement(node)) return;
    if (predicate(node)) matches.push(node);
    visit(node.props.children);
  };
  visit(root);
  return matches;
}

const componentName = (element: TestElement) =>
  typeof element.type === 'function' ? element.type.name : '';

const renderComponent = PlaceCandidateSelectionScreen as unknown as (
  props: Parameters<typeof PlaceCandidateSelectionScreen>[0],
) => TestElement;

function fixture(principalEpoch = 1) {
  const response = createNativePlaceResolutionDevFixtureV3('ready', true);
  const first = createPlaceCandidateSelectionPresentation(response, {});
  const selections = createPlaceCandidateSelectionState(first.view.rows);
  const presentation = createPlaceCandidateSelectionPresentation(response, selections);
  const onToggle = vi.fn();
  return {
    onToggle,
    response,
    props: {
      headingRef: null,
      onCommit: vi.fn(),
      onOpenProviderLink: vi.fn(),
      onOpenUrlModal: vi.fn(),
      onRetry: vi.fn(),
      onSaveAction: vi.fn(),
      onReturnToPrimary: vi.fn(),
      onToggle,
      presentation,
      principalEpoch,
      saveFeedbackRef: null,
      savePresentation: {
        action: null,
        busy: false,
        buttonLabel: '선택 완료' as const,
        message: null,
        outcomeCounts: null,
        phase: 'idle' as const,
        tone: 'neutral' as const,
      },
      selections,
      sessionIdentity: Object.freeze({}),
      summary: presentation.source,
    },
  };
}

function render(props: Parameters<typeof PlaceCandidateSelectionScreen>[0]) {
  hooks.beginRender();
  return renderComponent(props);
}

function comparison(root: TestElement): TestElement | null {
  return (
    findElements(root, (element) => componentName(element) === 'CandidateComparisonSheet')[0] ??
    null
  );
}

function choiceRow(root: TestElement): TestElement {
  const rows = findElements(root, (element) => element.type === PlaceCandidateRowView);
  const target = rows.find(
    (element) => (element.props.row as { state?: string }).state === 'NEEDS_CHOICE',
  );
  expect(target).toBeDefined();
  return target!;
}

describe('Native candidate comparison interaction', () => {
  beforeEach(() => {
    hooks.reset();
    interactions.reset();
    vi.mocked(AccessibilityInfo.sendAccessibilityEvent).mockClear();
  });

  it('uses the App-owned top safe area exactly once', () => {
    const root = render(fixture().props);
    const contentContainers = findElements(root, (element) => {
      if (element.props.contentContainerStyle === undefined) return false;
      const style = StyleSheet.flatten(element.props.contentContainerStyle as never) as
        { paddingTop?: number } | undefined;
      return style?.paddingTop === 8;
    });
    expect(contentContainers).toHaveLength(1);
  });

  it('keeps a confirmation singleton labeled and toggles directly without opening comparison', () => {
    const base=fixture().props.presentation.view.rows[0]!;
    const neutral={candidateId:`${base.placeContextId}:naver:confirmation:1`,sourceEntryId:base.placeContextId,name:'샤론 성수',
      providerCategoryRaw:'음식점>카페',libraryCategory:'CAFE',categoryPolicyVersion:'saved-place-library-category.v2',roadAddress:'서울 성동구 왕십리로 10',lotAddress:null,
      regionMatch:'UNVERIFIABLE',floorUnitMatch:{floor:'NOT_CONSTRAINED',unit:'NOT_CONSTRAINED'},coordinate:null,externalAlias:null,websiteUrl:null,observedPlaceUrl:null,
      savedCardId:null,identitySelection:'NEW',identityOptions:[],mapAction:{provider:'NAVER',mode:'SEARCH',provenance:'NAME_ADDRESS',url:'https://map.naver.com/p/search/test'},
      placeId:'592e3147-99a1-5b88-bf1b-0fd02df7bdfc',identityScheme:'NAVER_LOCAL_PUBLIC_V1',mapActionEvidenceKind:'NAVER_LOCAL',evidenceKind:'NAVER_LOCAL',
      observationDigest:'a'.repeat(64),rightsProfileId:'fixture-1',dataEpoch:'10000000-0000-4000-8000-000000000001'} as const satisfies PublicNeutralCandidate;
    const row={...base,state:'NEEDS_CHOICE' as const,candidates:[projectNaverCandidate(neutral)]};
    const onToggle=vi.fn(),onExpandedChange=vi.fn();
    for(const selected of [true,false]){
      hooks.beginRender();
      const view=PlaceCandidateRowView({expanded:false,onExpandedChange,onOpenProviderLink:vi.fn(),onToggle,row,
        selections:{[row.placeContextId]:selected?neutral.candidateId:null}});
      expect(findElements(view,node=>node.props.children==='확인 필요')).toHaveLength(1);
      expect(findElements(view,node=>node.props.children==='지역 확인 필요')).toHaveLength(0);
      const button=findElements(view,node=>node.props.accessibilityLabel===`${row.captionPlaceName} 후보 ${selected?'선택 해제':'선택'}`)[0]!;
      (button.props.onPress as ()=>void)();
      expect(onToggle).toHaveBeenCalledWith(row.placeContextId,neutral.candidateId);
    }
    expect(onExpandedChange).not.toHaveBeenCalled();
  });

  it('renders a selected v2 card as identity plus status/action and keeps the link separate from selection', () => {
    const current = fixture();
    const row = current.props.presentation.view.rows.find(
      ({ state }) => state === 'SINGLE_CANDIDATE',
    )!;
    const candidate = row.candidates[0]!;
    const onOpenProviderLink = vi.fn();
    hooks.beginRender();
    const root = PlaceCandidateRowView({
      expanded: false,
      onExpandedChange: vi.fn(),
      onOpenProviderLink,
      onToggle: current.onToggle,
      row,
      selections: { [row.placeContextId]: candidate.candidateId },
    });
    expect(StyleSheet.flatten(root.props.style)).toMatchObject({
      backgroundColor: '#EFFAF7',
      borderColor: '#A6E1D4',
      borderRadius: 20,
      minHeight: 96,
    });
    const children = root.props.children as TestElement[];
    expect(children).toHaveLength(2);
    expect(StyleSheet.flatten(children[0]!.props.style as never)).toMatchObject({
      minHeight: 44,
      flexDirection: 'row',
    });
    expect(StyleSheet.flatten(children[1]!.props.style as never)).toMatchObject({
      minHeight: 28,
      justifyContent: 'space-between',
    });
    const link = findElements(
      children[1],
      (element) => element.props.accessibilityRole === 'link',
    )[0]!;
    expect(StyleSheet.flatten(link.props.style as never)).toMatchObject({ minHeight: 44 });
    (link.props.onPress as () => void)();
    expect(onOpenProviderLink).toHaveBeenCalledWith(candidate.placeUrl);
    expect(current.onToggle).not.toHaveBeenCalled();
    const toggle = findElements(
      children[0],
      (element) => element.props.accessibilityState !== undefined,
    )[0]!;
    (toggle.props.onPress as () => void)();
    expect(current.onToggle).toHaveBeenCalledWith(row.placeContextId, candidate.candidateId);
  });

  it.each(['confirm', 'reload'] as const)(
    'keeps the %s auth recovery action reachable from the fixed save CTA',
    (action) => {
      const current = fixture();
      const root = render({
        ...current.props,
        savePresentation: {
          action,
          busy: false,
          buttonLabel: '선택 완료',
          message: '로그인 상태를 확인한 뒤 다시 저장해 주세요.',
          outcomeCounts: null,
          phase: 'retryable-failed',
          tone: 'error',
        },
      });
      const confirmationBar = findElements(
        root,
        (element) => componentName(element) === 'ConfirmationBar',
      )[0]!;
      expect(confirmationBar).toBeDefined();
      hooks.beginRender();
      const barTree = (
        confirmationBar.type as (props: typeof confirmationBar.props) => TestElement
      )(confirmationBar.props);
      const cta = findElements(
        barTree,
        (element) =>
          element.props.accessibilityRole === 'button' &&
          String(element.props.accessibilityLabel).endsWith('로그인 상태 확인'),
      )[0]!;

      expect(cta).toBeDefined();
      expect(cta.props.disabled).toBe(false);
      expect(cta.props.accessibilityState).toMatchObject({ disabled: false });
      (cta.props.onPress as () => void)();
      expect(current.props.onSaveAction).toHaveBeenCalledOnce();
      expect(current.props.onCommit).not.toHaveBeenCalled();
    },
  );

  it('keeps every failure action reachable in a vertical scroll container', () => {
    hooks.beginRender();
    const tree = PlaceResolutionFailureScreen({
      canRetry: true,
      headingRef: null,
      message: '다시 확인해 주세요.',
      onOpenUrlModal: vi.fn(),
      onRetry: vi.fn(),
      onReturnToPrimary: vi.fn(),
    });
    const scroll = findElements(
      tree,
      (element) => element.props.showsVerticalScrollIndicator === false,
    )[0]!;
    expect(scroll).toBeDefined();
    expect(
      findElements(scroll, (element) =>
        ['다시 시도', '새 URL 입력', '이전 화면'].includes(String(element.props.label)),
      ),
    ).toHaveLength(3);
  });

  it('keeps draft changes local, cancels without selection, and confirms one changed member', () => {
    const current = fixture();
    let root = render(current.props);
    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(current.props);
    let sheet = comparison(root)!;
    const row = sheet.props.row as {
      candidates: readonly { candidateId: string }[];
      placeContextId: string;
    };
    const candidateId = row.candidates[1]!.candidateId;
    (sheet.props.onDraft as (candidateId: string) => void)(candidateId);
    root = render(current.props);
    sheet = comparison(root)!;
    expect(current.onToggle).not.toHaveBeenCalled();
    (sheet.props.onClose as () => void)();
    root = render(current.props);
    expect(comparison(root)).toBeNull();
    expect(current.onToggle).not.toHaveBeenCalled();
    expect(choiceRow(root).props.restoreFocusOnCollapse).toBe(true);

    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(current.props);
    sheet = comparison(root)!;
    (sheet.props.onDraft as (candidateId: string) => void)(candidateId);
    root = render(current.props);
    (comparison(root)!.props.onConfirm as () => void)();
    const changedSelections = { ...current.props.selections, [row.placeContextId]: candidateId };
    const changedPresentation = createPlaceCandidateSelectionPresentation(
      current.response,
      changedSelections,
    );
    root = render({
      ...current.props,
      presentation: changedPresentation,
      selections: changedSelections,
    });
    expect(current.onToggle).toHaveBeenCalledOnce();
    expect(current.onToggle).toHaveBeenCalledWith(row.placeContextId, candidateId);
    expect(choiceRow(root).props.restoreFocusOnCollapse).toBe(true);
    expect(
      findElements(
        root,
        (element) =>
          Array.isArray(element.props.children) &&
          element.props.children[0] === 2 &&
          element.props.children[1] === '곳 선택',
      ),
    ).toHaveLength(1);
  });

  it('uses one header button for compare, selected check, deselect and compare again', () => {
    const current = fixture();
    const rows = current.props.presentation.view.rows;
    const row = rows.find(row => row.state === 'NEEDS_CHOICE')!;
    expect(row.candidates.length).toBeGreaterThan(1);
    let selections = current.props.selections;
    const open = vi.fn();
    const toggle = (contextId: string, candidateId: string) => {
      selections = togglePlaceCandidateSelection(rows, selections, contextId, candidateId);
    };
    const renderRow = () => {
      hooks.beginRender();
      return PlaceCandidateRowView({row, selections, expanded: false,
        onExpandedChange: open, onOpenProviderLink: vi.fn(), onToggle: toggle});
    };
    const headerAction = (tree: ReturnType<typeof renderRow>, icon: string) => {
      const header = (tree.props.children as TestElement[])[0]!;
      const buttons = findElements(header, node => node.props.accessibilityRole === 'button');
      expect(buttons).toHaveLength(1);
      expect(findElements(buttons[0], node => icon === 'check' ? node.props.checked === true : node.props.name === icon)).toHaveLength(1);
      expect(StyleSheet.flatten(buttons[0]!.props.style as never)).toMatchObject({height: 44, width: 44});
      return buttons[0]!;
    };
    (headerAction(renderRow(), 'chevron').props.onPress as () => void)();
    expect(open).toHaveBeenCalledExactlyOnceWith(true);
    expect(selections[row.placeContextId]).toBeNull();
    // A confirmed comparison choice uses the same production selection reducer.
    const chosen = row.candidates[1]!;
    toggle(row.placeContextId, chosen.candidateId);
    const check = headerAction(renderRow(), 'check');
    expect(check.props.accessibilityLabel).toBe(`${row.captionPlaceName} 후보 선택 해제`);
    (check.props.onPress as () => void)();
    expect(selections[row.placeContextId]).toBeNull();
    expect(open).toHaveBeenCalledTimes(1);
    (headerAction(renderRow(), 'chevron').props.onPress as () => void)();
    expect(open).toHaveBeenCalledTimes(2);
  });

  it('keeps dimmer tap-to-close out of accessibility traversal', () => {
    const current = fixture();
    let root = render(current.props);
    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(current.props);
    const sheet = comparison(root)!;
    hooks.beginRender();
    const sheetTree = (sheet.type as (props: typeof sheet.props) => TestElement)(sheet.props);
    const backdrop = findElements(
      sheetTree,
      (element) => element.props.onPress === sheet.props.onClose,
    )[0]!;

    expect(backdrop.props.accessible).toBe(false);
    expect(backdrop.props.accessibilityRole).toBeUndefined();
    expect(backdrop.props.accessibilityLabel).toBeUndefined();
    (backdrop.props.onPress as () => void)();
    expect(choiceRow(render(current.props)).props.restoreFocusOnCollapse).toBe(true);
  });

  it('offers an explicit 44dp close control that discards the draft and restores row focus', () => {
    const current = fixture();
    let root = render(current.props);
    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(current.props);
    let sheet = comparison(root)!;
    const row = sheet.props.row as { candidates: readonly { candidateId: string }[] };
    (sheet.props.onDraft as (candidateId: string) => void)(row.candidates[1]!.candidateId);
    root = render(current.props);
    sheet = comparison(root)!;
    hooks.beginRender();
    const sheetTree = (sheet.type as (props: typeof sheet.props) => TestElement)(sheet.props);
    const close = findElements(
      sheetTree,
      (element) => element.props.accessibilityLabel === '후보 선택 닫기',
    )[0]!;

    expect(close.props.accessibilityRole).toBe('button');
    expect((close.props.style as { height?: number }).height).toBe(44);
    (close.props.onPress as () => void)();
    root = render(current.props);
    expect(comparison(root)).toBeNull();
    expect(current.onToggle).not.toHaveBeenCalled();
    expect(choiceRow(root).props.restoreFocusOnCollapse).toBe(true);
  });

  it('hides the old sheet in the render that replaces rows or principal ownership', () => {
    const current = fixture();
    let root = render(current.props);
    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(current.props);
    expect(comparison(root)).not.toBeNull();

    root = render({ ...current.props, principalEpoch: 2 });
    expect(comparison(root)).toBeNull();
    root = render({ ...current.props, principalEpoch: 2 });
    expect(choiceRow(root).props.restoreFocusOnCollapse).toBe(false);

    hooks.reset();
    const replacementBase = fixture();
    root = render(replacementBase.props);
    (choiceRow(root).props.onExpandedChange as (open: boolean) => void)(true);
    root = render(replacementBase.props);
    const replacement = fixture();
    root = render({
      ...replacementBase.props,
      presentation: replacement.props.presentation,
      selections: replacement.props.selections,
      sessionIdentity: replacement.props.sessionIdentity,
    });
    expect(comparison(root)).toBeNull();
    root = render({
      ...replacementBase.props,
      presentation: replacement.props.presentation,
      selections: replacement.props.selections,
      sessionIdentity: replacement.props.sessionIdentity,
    });
    expect(choiceRow(root).props.restoreFocusOnCollapse).toBe(false);
  });

  it('restores the initiating row focus only for an explicitly accepted collapse', () => {
    const current = fixture();
    const row = current.props.presentation.view.rows.find(({ state }) => state === 'NEEDS_CHOICE')!;
    const common = {
      onExpandedChange: vi.fn(),
      onFocusRestored: vi.fn(),
      onOpenProviderLink: vi.fn(),
      onToggle: vi.fn(),
      row,
      selections: current.props.selections,
    };

    hooks.reset();
    hooks.beginRender();
    const expanded = PlaceCandidateRowView({
      ...common,
      expanded: true,
      restoreFocusOnCollapse: false,
    }) as TestElement;
    const trigger = findElements(
      expanded,
      (element) => element.props.accessibilityLabel === `${row.captionPlaceName} 후보 비교하기`,
    )[0]!;
    (trigger.props.ref as { current: unknown }).current = {};

    hooks.beginRender();
    PlaceCandidateRowView({
      ...common,
      expanded: false,
      restoreFocusOnCollapse: true,
    });

    expect(AccessibilityInfo.sendAccessibilityEvent).toHaveBeenCalledWith({}, 'focus');
    expect(common.onFocusRestored).toHaveBeenCalledOnce();
  });

  it('keeps a deferred accepted focus restore across an unrelated same-session render', () => {
    const current = fixture();
    const row = current.props.presentation.view.rows.find(({ state }) => state === 'NEEDS_CHOICE')!;
    const firstCompletion = vi.fn();
    const latestCompletion = vi.fn();
    const common = {
      onExpandedChange: vi.fn(),
      onOpenProviderLink: vi.fn(),
      onToggle: vi.fn(),
      row,
      selections: current.props.selections,
    };

    hooks.reset();
    hooks.beginRender();
    const expanded = PlaceCandidateRowView({
      ...common,
      expanded: true,
      onFocusRestored: firstCompletion,
      restoreFocusOnCollapse: false,
    }) as TestElement;
    const trigger = findElements(
      expanded,
      (element) => element.props.accessibilityLabel === `${row.captionPlaceName} 후보 비교하기`,
    )[0]!;
    const triggerNode = {};
    (trigger.props.ref as { current: unknown }).current = triggerNode;

    interactions.deferred = true;
    hooks.beginRender();
    PlaceCandidateRowView({
      ...common,
      expanded: false,
      onFocusRestored: firstCompletion,
      restoreFocusOnCollapse: true,
    });
    hooks.beginRender();
    PlaceCandidateRowView({
      ...common,
      expanded: false,
      onFocusRestored: latestCompletion,
      restoreFocusOnCollapse: true,
    });
    interactions.flush();

    expect(AccessibilityInfo.sendAccessibilityEvent).toHaveBeenCalledWith(triggerNode, 'focus');
    expect(firstCompletion).not.toHaveBeenCalled();
    expect(latestCompletion).toHaveBeenCalledOnce();
  });
});

describe('Android shared URL sheet accessibility', () => {
  it('suppresses shared autofocus, exposes a safe alert and routes native system Back to dismissal', () => {
    hooks.reset();
    const dismiss = vi.fn();
    const props = {draft: '', inlineError: null, visible: true, sharedInput: true,
      sharedNotice: {message: '공유한 URL을 사용할 수 없습니다. URL을 직접 입력해 주세요.', rejected: true},
      onChangeDraft: vi.fn(), onDismiss: dismiss, onDismissed: vi.fn(), onSubmit: vi.fn()};
    const root = UrlEntryBottomSheet(props);
    const input = findElements(root, node => node.props.accessibilityLabel === '공개 Instagram URL')[0]!;
    expect(input.props.autoFocus).toBe(false);
    const alerts = findElements(root, node => node.props.accessibilityRole === 'alert');
    expect(alerts).toHaveLength(1);
    expect(alerts[0]!.props.accessibilityLabel).toBe(props.sharedNotice.message);
    const modal = findElements(root, node => typeof node.props.onRequestClose === 'function')[0]!;
    (modal.props.onRequestClose as () => void)(); expect(dismiss).toHaveBeenCalledOnce();
    hooks.beginRender();
    expect(findElements(UrlEntryBottomSheet({...props, sharedInput: false, sharedNotice: null}),
      node => node.props.accessibilityLabel === '공개 Instagram URL')[0]!.props.autoFocus).toBe(true);
  });
});
