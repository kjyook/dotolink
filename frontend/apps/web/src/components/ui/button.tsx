import type { ButtonHTMLAttributes, CSSProperties } from 'react';
import {
  buttonFocusStyle,
  buttonSizeMatrix,
  buttonTokenMatrix,
  type ButtonSize,
  type ButtonVariant,
  type ColorTokenName,
} from '@pinpop/design-system/tokens';

type ButtonCssVariables = CSSProperties & {
  readonly [key: `--pp-button-${string}`]: string;
};

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  readonly size?: ButtonSize;
  readonly variant?: ButtonVariant;
}

function toKebabCase(value: string): string {
  return value.replace(/[A-Z]/g, (letter) => `-${letter.toLowerCase()}`);
}

function colorVariable(token: ColorTokenName): string {
  return `var(--pp-color-${toKebabCase(token)})`;
}

function tokenReference(token: string): string {
  const [group, name] = token.split('.');

  if (group == null || name == null) {
    throw new Error(`Invalid design token reference: ${token}`);
  }

  return `var(--pp-${group}-${toKebabCase(name)})`;
}

export function createWebButtonStyle(variant: ButtonVariant, size: ButtonSize): ButtonCssVariables {
  const states = buttonTokenMatrix[variant];
  const dimensions = buttonSizeMatrix[size];
  const pressedInset = states.pressed.pressedInset;

  return {
    '--pp-button-default-foreground': colorVariable(states.default.foreground),
    '--pp-button-default-background': colorVariable(states.default.background),
    '--pp-button-default-border': colorVariable(states.default.border),
    '--pp-button-pressed-foreground': colorVariable(states.pressed.foreground),
    '--pp-button-pressed-background': colorVariable(states.pressed.background),
    '--pp-button-pressed-border': colorVariable(states.pressed.border),
    '--pp-button-pressed-inset': pressedInset == null ? 'transparent' : colorVariable(pressedInset),
    '--pp-button-pressed-inset-width': pressedInset == null ? '0px' : '2px',
    '--pp-button-disabled-foreground': colorVariable(states.disabled.foreground),
    '--pp-button-disabled-background': colorVariable(states.disabled.background),
    '--pp-button-disabled-border': colorVariable(states.disabled.border),
    '--pp-button-border-width': `${states.default.borderWidth}px`,
    '--pp-button-min-height': `${dimensions.minHeight}px`,
    '--pp-button-padding-inline': tokenReference(dimensions.paddingInline),
    '--pp-button-radius': tokenReference(dimensions.radius),
    '--pp-button-focus-color': colorVariable(buttonFocusStyle.ring),
    '--pp-button-focus-width': `${buttonFocusStyle.width}px`,
    '--pp-button-focus-offset': `${buttonFocusStyle.offset}px`,
  };
}

export function Button({
  children,
  className = '',
  disabled = false,
  size = 'md',
  style,
  type = 'button',
  variant = 'primary',
  ...props
}: ButtonProps) {
  return (
    <button
      {...props}
      type={type}
      disabled={disabled}
      className={`pp-button ${className}`.trim()}
      data-pp-button-size={size}
      data-pp-button-state={disabled ? 'disabled' : 'default'}
      data-pp-button-variant={variant}
      style={{ ...style, ...createWebButtonStyle(variant, size) }}
    >
      {children}
    </button>
  );
}
