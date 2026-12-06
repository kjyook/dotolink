import { createRef } from 'react';
import { afterEach, expect, it, vi } from 'vitest';
import { elements, hooks, renderedText } from '../../features/auth/place-images-lifecycle-test-support';

vi.mock('react', async (load) => ({
  ...await load<typeof import('react')>(),
  useState: (initial: unknown) => hooks.useState(initial),
}));
vi.mock('react-native', () => ({
  Pressable: 'Pressable',
  View: 'View',
  Text: 'Text',
  StyleSheet: { create: (styles: unknown) => styles },
}));

import { Button } from './button';
import { createNativeButtonStyle } from './styles';

afterEach(() => hooks.reset());

for (const variant of ['primary', 'secondary', 'tertiary'] as const) {
  for (const size of ['md', 'lg'] as const) {
    it(`renders the ${size} ${variant} button with common radius and states`, () => {
      const ref = createRef<import('react-native').View>();
      const onPress = vi.fn();
      const render = (disabled: boolean) => hooks.render(() => Button({
        label: '목록 다시 불러오기', variant, size, disabled, onPress, buttonRef: ref,
      }));
      const root = render(false);
      const buttons = elements(root, (node) => node.props.accessibilityRole === 'button');
      expect(buttons).toHaveLength(1);
      const [button] = buttons;
      // Model Native Pressable's event dispatch, including its disabled boundary.
      const press = (control: typeof button) => { if (!control?.props.disabled) control?.props.onPress(); };
      expect(renderedText(button)).toBe('목록 다시 불러오기');
      expect(button?.props.ref).toBe(ref);
      press(button);
      expect(onPress).toHaveBeenCalledOnce();
      expect(elements(root, (node) => node.props.style?.borderRadius === 16)).toHaveLength(1);
      button?.props.onPressIn();
      const pressed = render(false);
      const styles = createNativeButtonStyle(variant, size, 'pressed');
      expect(elements(pressed, (node) => node.props.style?.backgroundColor === styles.container.backgroundColor &&
        node.props.style.borderRadius === 16)).toHaveLength(1);
      const [inset] = elements(pressed, (node) => node.props.style?.position === 'absolute');
      if (styles.inset) expect(inset?.props.style).toMatchObject(styles.inset);
      else expect(inset).toBeUndefined();
      button?.props.onPressOut();
      const disabled = render(true);
      const [inactive] = elements(disabled, (node) => node.props.accessibilityRole === 'button');
      expect(inactive?.props.disabled).toBe(true);
      expect(inactive?.props.accessibilityState.disabled).toBe(true);
      onPress.mockClear();
      press(inactive);
      expect(onPress).not.toHaveBeenCalled();
      expect(createNativeButtonStyle(variant, size, 'disabled').container.minHeight).toBeGreaterThanOrEqual(44);
      expect(elements(disabled, (node) => node.props.style?.borderRadius === 16)).toHaveLength(1);
    });
  }
}
