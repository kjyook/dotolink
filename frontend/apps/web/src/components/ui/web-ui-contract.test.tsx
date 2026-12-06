import { readFileSync } from 'node:fs';

import { renderToStaticMarkup } from 'react-dom/server';
import {
  buttonFocusStyle,
  buttonSizeMatrix,
  buttonTokenMatrix,
  lightTokens,
  type ButtonSize,
  type ButtonVariant,
  type ColorTokenName,
} from '@pinpop/design-system/tokens';
import { describe, expect, it } from 'vitest';

import { Button, createWebButtonStyle } from './button';
import {
  getMapStatusAccessibility,
  getScenarioButtonVariant,
  shouldRestoreRetryFocus,
} from '../../features/map/map-validation-accessibility';
import { Surface } from './surface';
import { Text } from './text';

const globalsCss = readFileSync(new URL('../../app/globals.css', import.meta.url), 'utf8');
const mapValidationSource = readFileSync(
  new URL('../../features/map/map-validation-screen.tsx', import.meta.url),
  'utf8',
);
const localMapCanvasSource = readFileSync(
  new URL('../../features/map/local-map-canvas.tsx', import.meta.url),
  'utf8',
);
const pageSource = readFileSync(new URL('../../app/page.tsx', import.meta.url), 'utf8');

function toKebabCase(value: string): string {
  return value.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`);
}

function colorVariable(token: ColorTokenName): string {
  return `var(--pp-color-${toKebabCase(token)})`;
}

function relativeLuminance(hex: string): number {
  const [red = 0, green = 0, blue = 0] = hex
    .replace('#', '')
    .match(/../g)!
    .map((channel) => {
      const value = Number.parseInt(channel, 16) / 255;
      return value <= 0.03928 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    });

  return 0.2126 * red + 0.7152 * green + 0.0722 * blue;
}

function contrastRatio(foreground: string, background: string): number {
  const [lighter = 0, darker = 0] = [relativeLuminance(foreground), relativeLuminance(background)].sort(
    (first, second) => second - first,
  );

  return (lighter + 0.05) / (darker + 0.05);
}

describe('Web design-system primitives', () => {
  it.each(Object.keys(buttonTokenMatrix) as ButtonVariant[])(
    'maps every %s Button state to the approved token matrix',
    (variant) => {
      const style = createWebButtonStyle(variant, 'md');
      const states = buttonTokenMatrix[variant];

      for (const state of ['default', 'pressed', 'disabled'] as const) {
        expect(style[`--pp-button-${state}-foreground`]).toBe(
          colorVariable(states[state].foreground),
        );
        expect(style[`--pp-button-${state}-background`]).toBe(
          colorVariable(states[state].background),
        );
        expect(style[`--pp-button-${state}-border`]).toBe(colorVariable(states[state].border));
      }

      expect(style['--pp-button-border-width']).toBe(`${states.default.borderWidth}px`);
      expect(style['--pp-button-pressed-inset']).toBe(colorVariable(states.pressed.pressedInset!));
      expect(style['--pp-button-pressed-inset-width']).toBe('2px');
      expect(style['--pp-button-focus-color']).toBe(colorVariable(buttonFocusStyle.ring));
      expect(style['--pp-button-focus-width']).toBe(`${buttonFocusStyle.width}px`);
      expect(style['--pp-button-focus-offset']).toBe(`${buttonFocusStyle.offset}px`);
    },
  );

  it.each(Object.keys(buttonSizeMatrix) as ButtonSize[])(
    'maps the %s Button size without changing its outer target',
    (size) => {
      const style = createWebButtonStyle('primary', size);
      const dimensions = buttonSizeMatrix[size];

      expect(style['--pp-button-min-height']).toBe(`${dimensions.minHeight}px`);
      expect(style['--pp-button-padding-inline']).toBe(
        `var(--pp-${dimensions.paddingInline.replace('.', '-')})`,
      );
      expect(style['--pp-button-radius']).toBe(`var(--pp-${dimensions.radius.replace('.', '-')})`);
    },
  );

  it('renders app-local semantic primitives and preserves Button accessibility props', () => {
    const markup = renderToStaticMarkup(
      <Surface as="section" variant="panel">
        <Text as="h2" textRole="title">
          상태 재현
        </Text>
        <Button aria-pressed disabled size="lg" variant="secondary">
          선택됨
        </Button>
      </Surface>,
    );

    expect(markup).toContain('data-pp-surface-variant="panel"');
    expect(markup).toContain('data-pp-text-role="title"');
    expect(markup).toContain('data-pp-button-variant="secondary"');
    expect(markup).toContain('data-pp-button-size="lg"');
    expect(markup).toContain('data-pp-button-state="disabled"');
    expect(markup).toContain('aria-pressed="true"');
    expect(markup).toContain('disabled=""');
  });
});

describe('Web map chrome accessibility contract', () => {
  it.each(['ready', 'loading', 'empty', 'fallback'] as const)(
    'uses the persistent polite status contract for %s',
    (status) => {
      expect(getMapStatusAccessibility(status)).toEqual({
        busy: status === 'loading',
        live: 'polite',
        role: 'status',
      });
    },
  );

  it('uses an alert for renderer errors', () => {
    expect(getMapStatusAccessibility('error')).toEqual({
      busy: false,
      live: undefined,
      role: 'alert',
    });
  });

  it('restores focus only after a requested retry reaches a terminal renderer state', () => {
    expect(shouldRestoreRetryFocus(false, 'ready')).toBe(false);
    expect(shouldRestoreRetryFocus(true, 'initializing')).toBe(false);
    expect(shouldRestoreRetryFocus(true, 'ready')).toBe(true);
    expect(shouldRestoreRetryFocus(true, 'error')).toBe(true);
  });

  it('maps selected and retry scenarios to primary and other scenarios to secondary', () => {
    expect(getScenarioButtonVariant(false, true)).toBe('primary');
    expect(getScenarioButtonVariant(true, false)).toBe('primary');
    expect(getScenarioButtonVariant(false, false)).toBe('secondary');
  });

  it('wires the persistent target, retry focus and approved scenario mapping into the composite', () => {
    expect(mapValidationSource).toContain(
      "getScenarioButtonVariant(option.id === 'retry', active)",
    );
    expect(mapValidationSource).toContain('role={statusAccessibility.role}');
    expect(mapValidationSource).toContain('aria-live={statusAccessibility.live}');
    expect(mapValidationSource).toContain('aria-busy={statusAccessibility.busy}');
    expect(mapValidationSource).toContain('tabIndex={-1}');
    expect(mapValidationSource).toContain(
      '<StatusOverlay presentation={presentation} onRetry={() => retryRenderer(true)} />',
    );
    expect(mapValidationSource).toContain('retryRenderer(false)');
    expect(mapValidationSource).toContain(
      'shouldRestoreRetryFocus(retryFocusPendingRef.current, rendererStatus)',
    );
  });

  it('cancels a pending retry focus restore when a non-retry scenario is chosen', () => {
    // Provider composition adds the synthetic-failure branch after the cancel,
    // so the pinned source is updated to the new shape. The contract is
    // unchanged: the pending retry focus is cleared before any other branch and
    // before the scenario transition runs.
    expect(mapValidationSource).toMatch(
      /if \(option\.id === 'retry'\) \{\s*retryRenderer\(false\);\s*return;\s*\}\s*retryFocusPendingRef\.current = false;\s*if \(shouldInjectSyntheticProviderFailure\(/,
    );
    expect(mapValidationSource).toMatch(
      /retryFocusPendingRef\.current = false;[\s\S]*?setScenarioState\(\(current\) => transitionWebMapScenario\(current, option\.id\)\)/,
    );
  });
});

describe('Web CSS adapter consumption', () => {
  it('loads the approved light-only adapter and removes the app dark override', () => {
    expect(globalsCss).toMatch(
      /^@import '@pinpop\/design-system\/web\.css';\n@import 'tailwindcss';/,
    );
    expect(globalsCss).not.toContain('prefers-color-scheme: dark');
    expect(pageSource).toContain('var(--pp-color-canvas)');
    expect(pageSource).toContain('var(--pp-color-content-primary)');
    expect(pageSource).not.toMatch(/#[0-9a-f]{3,8}/i);
  });

  it('provides keyboard, pressed, disabled and 44px target behavior', () => {
    expect(globalsCss).toContain('min-width: 44px');
    expect(globalsCss).toContain('.pp-button:not(:disabled):active');
    expect(globalsCss).toContain('var(--pp-button-pressed-inset-width)');
    expect(globalsCss).toContain('.pp-button:focus-visible');
    expect(globalsCss).toContain('outline-offset: var(--pp-button-focus-offset)');
    expect(globalsCss).toContain('.pp-button:disabled');
    expect(globalsCss).toContain('.pp-button:disabled:focus');
    expect(globalsCss).not.toContain('transition:');
  });

  it('binds map visualization colors to Shared roles without local color literals', () => {
    expect(mapValidationSource).toContain('MAP_SEMANTIC_STYLE.localCanvasBackground');
    expect(mapValidationSource).toContain('MAP_SEMANTIC_STYLE.selectedFootprintFill');
    expect(mapValidationSource).toContain('MAP_SEMANTIC_STYLE.selectedFootprintOutline');
    expect(localMapCanvasSource).toContain('WEB_MAP_MARKER_VISUAL_STYLE.background');
    expect(localMapCanvasSource).toContain('WEB_MAP_MARKER_VISUAL_STYLE.pointerBackground');
    expect(localMapCanvasSource).toContain('WEB_MAP_MARKER_VISUAL_STYLE.content');
    expect(localMapCanvasSource).toContain('WEB_MAP_MARKER_VISUAL_STYLE.outline');
    expect(`${mapValidationSource}\n${localMapCanvasSource}`).not.toMatch(
      /#[0-9a-f]{3,8}|rgba?\(/i,
    );
  });
});

describe('Web map chrome text contrast', () => {
  it('renders the scenario and fixture badges with the approved normal-text pairs', () => {
    expect(mapValidationSource).toContain(
      'rounded-full bg-[var(--pp-color-canvas)] px-3 py-1 text-[var(--pp-color-focus-ring)]',
    );
    expect(mapValidationSource).toContain(
      'rounded-[var(--pp-radius-sm)] bg-[var(--pp-color-surface)] text-[var(--pp-color-focus-ring)]',
    );
  });

  it('keeps both badge token pairs at or above the 4.5:1 normal-text floor', () => {
    expect(contrastRatio(lightTokens.color.focusRing, lightTokens.color.canvas)).toBeGreaterThanOrEqual(4.5);
    expect(contrastRatio(lightTokens.color.focusRing, lightTokens.color.surface)).toBeGreaterThanOrEqual(4.5);
  });

  it('keeps the pressed-only secondaryPressedSurface pair out of static chrome text', () => {
    expect(
      contrastRatio(lightTokens.color.focusRing, lightTokens.color.secondaryPressedSurface),
    ).toBeLessThan(4.5);
    expect(mapValidationSource).not.toContain('bg-[var(--pp-color-secondary-pressed-surface)]');
  });
});
