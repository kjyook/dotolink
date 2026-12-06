export const lightTokens = {
  color: {
    canvas: "#F7F3EC",
    surface: "#FFFDF8",
    contentPrimary: "#2C3B37",
    contentSecondary: "#5E6A66",
    navigationContent: "#8B8377",
    navigationLabel: "#6A635A",
    navigationSelected: "#2C8A7B",
    navigationSelectedSurface: "#EFFAF7",
    navigationSurface: "#FFFFFF",
    navigationBorder: "#EDE6DC",
    navigationFab: "#38A897",
    navigationOnFab: "#FFFFFF",
    navigationShadow: "#4A3D30",
    headerContent: "#1E1B18",
    borderSubtle: "#D9D2C6",
    primary: "#38A897",
    primaryPressed: "#2F9586",
    onPrimary: "#061C18",
    secondaryPressedSurface: "#D9EEE9",
    tertiaryPressedSurface: "#E6F3F0",
    disabledSurface: "#D8E2DE",
    disabledContent: "#52605C",
    focusRing: "#167B6D",
    successSurface: "#E4F5EE",
    successContent: "#206B56",
    errorSurface: "#FDEBE7",
    errorContent: "#9D3C32",
    categoryCafeSoft: "#F3E9E0",
    categoryCafeFill: "#DCC0A6",
    categoryCafeInk: "#6E2020",
    categoryFoodSoft: "#FFE9E9",
    categoryFoodFill: "#F8B4B4",
    categoryFoodInk: "#6E2020",
    transparent: "transparent",
  },
  spacing: {
    zero: 0,
    xs: 4,
    sm: 8,
    md: 12,
    lg: 16,
    xl: 24,
    xxl: 32,
  },
  radius: {
    sm: 8,
    md: 16,
    lg: 24,
    full: 999,
  },
  font: {
    family: {
      sans: "KakaoOTF",
    },
  },
  typography: {
    caption: {
      fontFamily: "font.family.sans",
      fontSize: 12,
      lineHeight: 18,
      fontWeight: "600",
    },
    body: {
      fontFamily: "font.family.sans",
      fontSize: 16,
      lineHeight: 24,
      fontWeight: "400",
    },
    label: {
      fontFamily: "font.family.sans",
      fontSize: 14,
      lineHeight: 20,
      fontWeight: "700",
    },
    title: {
      fontFamily: "font.family.sans",
      fontSize: 18,
      lineHeight: 26,
      fontWeight: "700",
    },
  },
} as const;

export const placeCandidateTokens = {
  page: "#F7F3EC",
  surface: "#FFFFFF",
  textPrimary: "#1E1B18",
  textSecondary: "#6A635A",
  textTertiary: "#8B8377",
  brand: "#2C8A7B",
  accent: "#38A897",
  accentSoft: "#EFFAF7",
  border: "#DCD3C6",
  borderSubtle: "#EDE6DC",
  disabledSurface: "#EDE6DC",
  disabledContent: "#B7ADA0",
  cta: "#246E62",
  onCta: "#FFFFFF",
  success: "#4E9C80",
  successSoft: "#E4F5EC",
  successInk: "#1E4536",
  successFill: "#A9DCC4",
  warning: "#D2731F",
  warningSoft: "#FFEEDC",
  warningInk: "#5E3208",
  warningFill: "#FCC38C",
  error: "#D45252",
  errorSoft: "#FFE9E9",
  errorInk: "#6E2020",
  errorFill: "#F8B4B4",
  heroStart: "#4D665E",
  heroEnd: "#1C211F",
} as const;

export type LightTokens = typeof lightTokens;
export type PlaceCandidateTokens = typeof placeCandidateTokens;
export type ColorTokenName = keyof LightTokens["color"];
export type SpacingTokenName = keyof LightTokens["spacing"];
export type RadiusTokenName = keyof LightTokens["radius"];
export type FontFamilyTokenName = keyof LightTokens["font"]["family"];
export type TypographyTokenName = keyof LightTokens["typography"];

export type TextRole = "title" | "body" | "label" | "caption";
export type SurfaceVariant = "canvas" | "panel";
export type ButtonVariant = "primary" | "secondary" | "tertiary";
export type ButtonSize = "md" | "lg";
export type ButtonState = "default" | "pressed" | "disabled";

export const kakaoOtfContract = {
  logicalFamily: "KakaoOTF",
  androidFamily: "sans-serif",
  iosRegularFace: "System",
  iosBoldFace: "System",
  regularWeightRange: [100, 500],
  boldWeightRange: [600, 900],
} as const;

export type KakaoOtfRequestedWeight =
  | "normal"
  | "bold"
  | "ultralight"
  | "thin"
  | "light"
  | "regular"
  | "medium"
  | "semibold"
  | "condensed"
  | "condensedBold"
  | "heavy"
  | "black"
  | "100"
  | "200"
  | "300"
  | "400"
  | "500"
  | "600"
  | "700"
  | "800"
  | "900"
  | number
  | null
  | undefined;

export type KakaoOtfFace = "regular" | "bold";

export function resolveKakaoOtfFace(
  weight: KakaoOtfRequestedWeight,
): KakaoOtfFace {
  if (
    ["bold", "semibold", "condensedBold", "heavy", "black"].includes(
      weight as string,
    )
  ) {
    return "bold";
  }

  if (
    typeof weight !== "number" &&
    (weight == null || Number.isNaN(Number.parseInt(weight, 10)))
  ) {
    return "regular";
  }

  const numericWeight =
    typeof weight === "number" ? weight : Number.parseInt(weight, 10);
  return Number.isFinite(numericWeight) && numericWeight >= 600
    ? "bold"
    : "regular";
}

export type ButtonTokenState = Readonly<{
  foreground: ColorTokenName;
  background: ColorTokenName;
  border: ColorTokenName;
  borderWidth: 1;
  pressedInset: ColorTokenName | null;
}>;

export const buttonTokenMatrix: Readonly<
  Record<ButtonVariant, Readonly<Record<ButtonState, ButtonTokenState>>>
> = {
  primary: {
    default: {
      foreground: "onPrimary",
      background: "primary",
      border: "focusRing",
      borderWidth: 1,
      pressedInset: null,
    },
    pressed: {
      foreground: "onPrimary",
      background: "primaryPressed",
      border: "focusRing",
      borderWidth: 1,
      pressedInset: "onPrimary",
    },
    disabled: {
      foreground: "disabledContent",
      background: "disabledSurface",
      border: "disabledContent",
      borderWidth: 1,
      pressedInset: null,
    },
  },
  secondary: {
    default: {
      foreground: "contentPrimary",
      background: "surface",
      border: "focusRing",
      borderWidth: 1,
      pressedInset: null,
    },
    pressed: {
      foreground: "contentPrimary",
      background: "secondaryPressedSurface",
      border: "focusRing",
      borderWidth: 1,
      pressedInset: "focusRing",
    },
    disabled: {
      foreground: "disabledContent",
      background: "disabledSurface",
      border: "disabledContent",
      borderWidth: 1,
      pressedInset: null,
    },
  },
  tertiary: {
    default: {
      foreground: "focusRing",
      background: "transparent",
      border: "transparent",
      borderWidth: 1,
      pressedInset: null,
    },
    pressed: {
      foreground: "focusRing",
      background: "tertiaryPressedSurface",
      border: "transparent",
      borderWidth: 1,
      pressedInset: "focusRing",
    },
    disabled: {
      foreground: "disabledContent",
      background: "transparent",
      border: "transparent",
      borderWidth: 1,
      pressedInset: null,
    },
  },
};

export const buttonSizeMatrix: Readonly<
  Record<
    ButtonSize,
    Readonly<{
      minHeight: 44 | 52;
      paddingInline: "spacing.lg" | "spacing.xl";
      radius: "radius.md";
    }>
  >
> = {
  md: {
    minHeight: 44,
    paddingInline: "spacing.lg",
    radius: "radius.md",
  },
  lg: {
    minHeight: 52,
    paddingInline: "spacing.xl",
    radius: "radius.md",
  },
};

export const buttonFocusStyle: Readonly<{
  ring: "focusRing";
  width: 2;
  offset: 2;
}> = {
  ring: "focusRing",
  width: 2,
  offset: 2,
};
