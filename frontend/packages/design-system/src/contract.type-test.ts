import { nativeLightTokens, nativePlaceCandidateTokens } from "./native";
import {
  buttonFocusStyle,
  buttonSizeMatrix,
  buttonTokenMatrix,
  lightTokens,
  placeCandidateTokens,
  type ButtonSize,
  type ButtonState,
  type ButtonTokenState,
  type ButtonVariant,
  type ColorTokenName,
  type FontFamilyTokenName,
  type LightTokens,
  type PlaceCandidateTokens,
  type RadiusTokenName,
  type SpacingTokenName,
  type SurfaceVariant,
  type TextRole,
  type TypographyTokenName,
} from "./tokens";

type Equal<Left, Right> =
  (<Value>() => Value extends Left ? 1 : 2) extends <
    Value,
  >() => Value extends Right ? 1 : 2
    ? true
    : false;

type Expect<Value extends true> = Value;

type ExpectedColorTokenName =
  | "canvas"
  | "surface"
  | "contentPrimary"
  | "contentSecondary"
  | "navigationContent"
  | "navigationLabel"
  | "navigationSelected"
  | "navigationSelectedSurface"
  | "navigationSurface"
  | "navigationBorder"
  | "navigationFab"
  | "navigationOnFab"
  | "navigationShadow"
  | "headerContent"
  | "borderSubtle"
  | "primary"
  | "primaryPressed"
  | "onPrimary"
  | "secondaryPressedSurface"
  | "tertiaryPressedSurface"
  | "disabledSurface"
  | "disabledContent"
  | "focusRing"
  | "successSurface"
  | "successContent"
  | "errorSurface"
  | "errorContent"
  | "categoryCafeSoft"
  | "categoryCafeFill"
  | "categoryCafeInk"
  | "categoryFoodSoft"
  | "categoryFoodFill"
  | "categoryFoodInk"
  | "transparent";

type ExpectedPlaceCandidateTokenName =
  | "page"
  | "surface"
  | "textPrimary"
  | "textSecondary"
  | "textTertiary"
  | "brand"
  | "accent"
  | "accentSoft"
  | "border"
  | "borderSubtle"
  | "disabledSurface"
  | "disabledContent"
  | "cta"
  | "onCta"
  | "success"
  | "successSoft"
  | "successInk"
  | "successFill"
  | "warning"
  | "warningSoft"
  | "warningInk"
  | "warningFill"
  | "error"
  | "errorSoft"
  | "errorInk"
  | "errorFill"
  | "heroStart"
  | "heroEnd";

type ContractAssertions = [
  Expect<
    Equal<keyof typeof nativeLightTokens.color, keyof LightTokens["color"]>
  >,
  Expect<
    Equal<Omit<typeof nativeLightTokens, "color">, Omit<LightTokens, "color">>
  >,
  Expect<
    Equal<keyof typeof nativePlaceCandidateTokens, keyof PlaceCandidateTokens>
  >,
  Expect<Equal<typeof lightTokens, LightTokens>>,
  Expect<Equal<typeof placeCandidateTokens, PlaceCandidateTokens>>,
  Expect<Equal<keyof PlaceCandidateTokens, ExpectedPlaceCandidateTokenName>>,
  Expect<Equal<ColorTokenName, ExpectedColorTokenName>>,
  Expect<
    Equal<SpacingTokenName, "zero" | "xs" | "sm" | "md" | "lg" | "xl" | "xxl">
  >,
  Expect<Equal<RadiusTokenName, "sm" | "md" | "lg" | "full">>,
  Expect<Equal<FontFamilyTokenName, "sans">>,
  Expect<Equal<TypographyTokenName, "caption" | "body" | "label" | "title">>,
  Expect<Equal<TextRole, "title" | "body" | "label" | "caption">>,
  Expect<Equal<SurfaceVariant, "canvas" | "panel">>,
  Expect<Equal<ButtonVariant, "primary" | "secondary" | "tertiary">>,
  Expect<Equal<ButtonSize, "md" | "lg">>,
  Expect<Equal<ButtonState, "default" | "pressed" | "disabled">>,
  Expect<
    Equal<
      typeof buttonTokenMatrix,
      Readonly<
        Record<ButtonVariant, Readonly<Record<ButtonState, ButtonTokenState>>>
      >
    >
  >,
  Expect<
    Equal<
      typeof buttonSizeMatrix,
      Readonly<
        Record<
          ButtonSize,
          Readonly<{
            minHeight: 44 | 52;
            paddingInline: "spacing.lg" | "spacing.xl";
            radius: "radius.md";
          }>
        >
      >
    >
  >,
  Expect<
    Equal<
      typeof buttonFocusStyle,
      Readonly<{
        ring: "focusRing";
        width: 2;
        offset: 2;
      }>
    >
  >,
];

export type { ContractAssertions };
