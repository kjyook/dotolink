import { beforeEach, describe, expect, it, vi } from 'vitest';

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

vi.mock('react', async (importOriginal) => {
  const actual = await importOriginal<typeof import('react')>();
  return {
    ...actual,
    useEffect: hooks.useEffect,
    useRef: hooks.useRef,
    useState: hooks.useState,
  };
});

import { ProductSheet } from '../../components/layout/product-sheet';
import { createWebPlaceResolutionDevFixture } from './dev-fixtures';
import {
  PlaceCandidateSelectionScreen,
  createPlaceResolutionSourceSummary,
} from './place-candidate-selection-screen';
import type { SavedPlaceSavePresentation } from './saved-place-save-controller';
import { createPlaceCandidateSelectionPresentation } from './selection-model';
import { createPlaceCandidateSelectionState } from './selection-state';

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

function componentName(element: TestElement): string {
  return typeof element.type === 'function' ? element.type.name : '';
}

function renderedText(node: unknown): string {
  if (typeof node === 'string' || typeof node === 'number') return String(node);
  if (Array.isArray(node)) return node.map(renderedText).join('');
  return isTestElement(node) ? renderedText(node.props.children) : '';
}

const idleSave: SavedPlaceSavePresentation = {
  action: null,
  busy: false,
  buttonLabel: '선택 완료',
  message: null,
  phase: 'idle' as const,
  tone: 'neutral' as const,
};

function fixture(principalEpoch = 1) {
  const response = createWebPlaceResolutionDevFixture('ready', 'test');
  const first = createPlaceCandidateSelectionPresentation(response, {});
  const selections = createPlaceCandidateSelectionState(first.view.rows);
  const presentation = createPlaceCandidateSelectionPresentation(response, selections);
  const onToggle = vi.fn();
  return {
    onToggle,
    props: {
      headingRef: { current: null },
      onCommit: vi.fn(),
      onOpenUrlModal: vi.fn(),
      onRetry: vi.fn(),
      onSaveAction: vi.fn(),
      onReturnToPrimary: vi.fn(),
      onToggle,
      presentation,
      principalEpoch,
      savePresentation: idleSave,
      selections,
      summary: createPlaceResolutionSourceSummary(response),
    } satisfies Parameters<typeof PlaceCandidateSelectionScreen>[0],
  };
}

function render(props: Parameters<typeof PlaceCandidateSelectionScreen>[0]): TestElement {
  hooks.beginRender();
  return PlaceCandidateSelectionScreen(props) as TestElement;
}

function choiceRow(root: TestElement): TestElement {
  const row = findElements(
    root,
    (element) =>
      componentName(element) === 'PlaceCandidateRow' &&
      (element.props.row as { state?: string }).state === 'NEEDS_CHOICE',
  )[0];
  expect(row).toBeDefined();
  return row!;
}

function sheet(root: TestElement): TestElement | null {
  return findElements(root, (element) => element.type === ProductSheet)[0] ?? null;
}

function openChoice(root: TestElement): void {
  const row = choiceRow(root);
  (row.props.onOpenChoice as (value: unknown) => void)(row.props.row);
}

describe('Web candidate comparison interaction', () => {
  beforeEach(() => hooks.reset());

  it('keeps a draft local, cancels it, and confirms exactly one replacement', () => {
    const current = fixture();
    let root = render(current.props);
    openChoice(root);
    root = render(current.props);
    let modal = sheet(root)!;
    const restoreFocusWhen = modal.props.restoreFocusWhen as () => boolean;
    expect(restoreFocusWhen()).toBe(false);

    const choices = findElements(modal, (element) => componentName(element) === 'CandidateChoice');
    (choices[1]!.props.onToggle as () => void)();
    root = render(current.props);
    expect(current.onToggle).not.toHaveBeenCalled();
    modal = sheet(root)!;
    (modal.props.onClose as () => void)();
    expect(restoreFocusWhen()).toBe(true);
    expect(sheet(render(current.props))).toBeNull();
    expect(current.onToggle).not.toHaveBeenCalled();

    root = render(current.props);
    openChoice(root);
    root = render(current.props);
    modal = sheet(root)!;
    const selected = findElements(
      modal,
      (element) => componentName(element) === 'CandidateChoice',
    )[1]!;
    (selected.props.onToggle as () => void)();
    root = render(current.props);
    modal = sheet(root)!;
    const confirm = findElements(
      modal,
      (element) => element.type === 'button' && renderedText(element) === '이 장소 선택하기',
    )[0]!;
    (confirm.props.onClick as () => void)();

    expect(current.onToggle).toHaveBeenCalledOnce();
    expect(sheet(render(current.props))).toBeNull();
  });

  it('does not restore stale focus after principal, save, or membership invalidation', () => {
    const current = fixture();
    let root = render(current.props);
    openChoice(root);
    root = render(current.props);
    let modal = sheet(root)!;
    let restoreFocusWhen = modal.props.restoreFocusWhen as () => boolean;

    expect(sheet(render({ ...current.props, principalEpoch: 2 }))).toBeNull();
    expect(restoreFocusWhen()).toBe(false);

    root = render(current.props);
    openChoice(root);
    root = render(current.props);
    modal = sheet(root)!;
    restoreFocusWhen = modal.props.restoreFocusWhen as () => boolean;
    expect(sheet(render({ ...current.props, savePresentation: { ...idleSave } }))).toBeNull();
    expect(restoreFocusWhen()).toBe(false);

    root = render(current.props);
    openChoice(root);
    root = render(current.props);
    modal = sheet(root)!;
    restoreFocusWhen = modal.props.restoreFocusWhen as () => boolean;
    const changedRows = current.props.presentation.view.rows.map((row, rowIndex) =>
      rowIndex === 1
        ? {
            ...row,
            candidates: row.candidates.map((candidate, candidateIndex) =>
              candidateIndex === 0
                ? { ...candidate, candidateId: `${candidate.candidateId}-replacement` }
                : candidate,
            ),
          }
        : row,
    );
    const changedPresentation = {
      ...current.props.presentation,
      view: { ...current.props.presentation.view, rows: changedRows },
    };
    expect(sheet(render({ ...current.props, presentation: changedPresentation }))).toBeNull();
    expect(restoreFocusWhen()).toBe(false);
  });
});
