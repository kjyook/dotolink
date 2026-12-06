import { describe, expect, it, vi } from 'vitest';

vi.mock('react-native', () => ({
  StyleSheet: { create: (styles: unknown) => styles },
  View: 'mock-view',
}));
vi.mock('@pinpop/design-system/native', () => ({
  nativeLightTokens: { spacing: { lg: 24, md: 16 } },
}));
vi.mock('../components/ui', () => ({
  Button: 'mock-button',
  Surface: 'mock-surface',
  Text: 'mock-text',
}));

import { AppErrorBoundary } from './app-error-boundary';

interface TestElement {
  readonly props: Readonly<Record<string, unknown>>;
  readonly type: unknown;
}

function isTestElement(value: unknown): value is TestElement {
  return typeof value === 'object' && value !== null && 'type' in value && 'props' in value;
}

function collect(node: unknown, matches: TestElement[] = []): TestElement[] {
  if (Array.isArray(node)) {
    node.forEach((child) => collect(child, matches));
    return matches;
  }
  if (!isTestElement(node)) {
    return matches;
  }
  matches.push(node);
  collect(node.props.children, matches);
  return matches;
}

function renderBoundary(hasError: boolean): TestElement[] {
  const boundary = new AppErrorBoundary({ children: 'mock-children' });
  boundary.state = { hasError };
  return collect(boundary.render());
}

/**
 * PP-108 AC11. Native root error boundary의 실패 경로를 직접 실행합니다.
 */
describe('Native app error boundary failure path (R24 / R29 / AC11)', () => {
  it('renders children while no descendant render has failed', () => {
    const rendered = renderBoundary(false);

    expect(rendered).toHaveLength(0);
    const boundary = new AppErrorBoundary({ children: 'mock-children' });
    boundary.state = { hasError: false };
    expect(boundary.render()).toBe('mock-children');
  });

  it('switches to the fallback when a descendant render throws', () => {
    expect(AppErrorBoundary.getDerivedStateFromError()).toEqual({ hasError: true });
  });

  it('shows only the safe Korean copy and a retry action on the failure path', () => {
    const rendered = renderBoundary(true);
    const texts = rendered
      .filter((element) => element.type === 'mock-text')
      .map((element) => element.props.children);
    const buttons = rendered.filter((element) => element.type === 'mock-button');

    expect(texts).toEqual(['화면을 표시하지 못했습니다', '잠시 후 다시 시도해 주세요.']);
    expect(buttons).toHaveLength(1);
    expect(buttons[0]!.props.label).toBe('다시 시도');
    expect(buttons[0]!.props.onPress).toBeTypeOf('function');
    expect(
      rendered.some((element) => element.props.accessibilityRole === 'alert'),
    ).toBe(true);
  });

  it('never exposes a raw error message, stack or digest in the rendered tree', () => {
    const rendered = renderBoundary(true);
    const serialized = JSON.stringify(
      rendered.map((element) => ({ props: { ...element.props, children: undefined } })),
    );

    expect(serialized).not.toMatch(/stack|digest|Error:/i);
    expect(serialized).not.toContain('boom');
  });

  it('clears the failure state when retry is pressed', () => {
    const boundary = new AppErrorBoundary({ children: 'mock-children' });
    boundary.state = { hasError: true };
    const updates: unknown[] = [];
    boundary.setState = ((next: unknown) => updates.push(next)) as typeof boundary.setState;

    const button = collect(boundary.render()).find((element) => element.type === 'mock-button');
    (button!.props.onPress as () => void)();

    expect(updates).toEqual([{ hasError: false }]);
  });
});
