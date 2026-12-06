import { nativeLightTokens } from '@pinpop/design-system/native';
import {
  buttonSizeMatrix,
  buttonTokenMatrix,
  type ButtonSize,
  type ButtonState,
  type ButtonVariant,
  type ColorTokenName,
  type SurfaceVariant,
  type TextRole,
} from '@pinpop/design-system/tokens';

export interface NativeTextStyle {
  readonly color: string;
  readonly fontSize: number;
  readonly fontWeight: '400' | '600' | '700';
  readonly lineHeight: number;
}

export interface NativeSurfaceStyle {
  readonly backgroundColor: string;
}

export interface NativeButtonContainerStyle {
  readonly alignItems: 'center';
  readonly backgroundColor: string;
  readonly borderColor: string;
  readonly borderRadius: number;
  readonly borderWidth: number;
  readonly justifyContent: 'center';
  readonly minHeight: number;
  readonly minWidth: number;
  readonly paddingHorizontal: number;
}

export interface NativeButtonInsetStyle {
  readonly borderColor: string;
  readonly borderRadius: number;
  readonly borderWidth: number;
  readonly bottom: number;
  readonly left: number;
  readonly position: 'absolute';
  readonly right: number;
  readonly top: number;
}

export interface NativeButtonStyles {
  readonly container: NativeButtonContainerStyle;
  readonly inset: NativeButtonInsetStyle | null;
  readonly label: NativeTextStyle;
}

function dimensionValue(reference: string): number {
  const [group, name] = reference.split('.');

  if (group === 'spacing' && name != null && name in nativeLightTokens.spacing) {
    return nativeLightTokens.spacing[name as keyof typeof nativeLightTokens.spacing];
  }

  if (group === 'radius' && name != null && name in nativeLightTokens.radius) {
    return nativeLightTokens.radius[name as keyof typeof nativeLightTokens.radius];
  }

  throw new Error(`Invalid design token reference: ${reference}`);
}

export function createNativeTextStyle(textRole: TextRole, color: ColorTokenName): NativeTextStyle {
  const typography = nativeLightTokens.typography[textRole];

  return {
    color: nativeLightTokens.color[color],
    fontSize: typography.fontSize,
    fontWeight: typography.fontWeight,
    lineHeight: typography.lineHeight,
  };
}

export function createNativeSurfaceStyle(variant: SurfaceVariant): NativeSurfaceStyle {
  return {
    backgroundColor:
      variant === 'canvas' ? nativeLightTokens.color.canvas : nativeLightTokens.color.surface,
  };
}

export function createNativeButtonStyle(
  variant: ButtonVariant,
  size: ButtonSize,
  state: ButtonState,
): NativeButtonStyles {
  const stateTokens = buttonTokenMatrix[variant][state];
  const dimensions = buttonSizeMatrix[size];
  const radius = dimensionValue(dimensions.radius);
  const pressedInset = state === 'pressed' ? buttonTokenMatrix[variant].pressed.pressedInset : null;

  return {
    container: {
      alignItems: 'center',
      backgroundColor: nativeLightTokens.color[stateTokens.background],
      borderColor: nativeLightTokens.color[stateTokens.border],
      borderRadius: radius,
      borderWidth: stateTokens.borderWidth,
      justifyContent: 'center',
      minHeight: dimensions.minHeight,
      minWidth: 44,
      paddingHorizontal: dimensionValue(dimensions.paddingInline),
    },
    inset:
      pressedInset == null
        ? null
        : {
            borderColor: nativeLightTokens.color[pressedInset],
            borderRadius: radius - stateTokens.borderWidth,
            borderWidth: 2,
            bottom: 0,
            left: 0,
            position: 'absolute',
            right: 0,
            top: 0,
          },
    label: createNativeTextStyle('label', stateTokens.foreground),
  };
}
