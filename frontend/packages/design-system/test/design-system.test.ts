import { createHash } from "node:crypto";
import { readFileSync, statSync } from "node:fs";

import { describe, expect, it } from "vitest";

import { nativeLightTokens, nativePlaceCandidateTokens } from "../src/native";
import {
  buttonFocusStyle,
  buttonSizeMatrix,
  buttonTokenMatrix,
  kakaoOtfContract,
  lightTokens,
  placeCandidateTokens,
  resolveKakaoOtfFace,
} from "../src/tokens";
import * as nativeApi from "../src/native";
import * as tokensApi from "../src/tokens";

const packageJson = JSON.parse(
  readFileSync(new URL("../package.json", import.meta.url), "utf8"),
) as {
  dependencies?: Record<string, string>;
  devDependencies?: Record<string, string>;
  exports: Record<string, unknown>;
  optionalDependencies?: Record<string, string>;
  peerDependencies?: Record<string, string>;
  sideEffects: string[];
};

const tokenSource = readFileSync(
  new URL("../src/tokens.ts", import.meta.url),
  "utf8",
);
const nativeSource = readFileSync(
  new URL("../src/native.ts", import.meta.url),
  "utf8",
);
const webCss = readFileSync(new URL("../src/web.css", import.meta.url), "utf8");

const expectedPlaceCandidateTokens = {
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

const expectedPlaceCandidateCssVariables = {
  "--pp-place-candidate-page": "#F7F3EC",
  "--pp-place-candidate-surface": "#FFFFFF",
  "--pp-place-candidate-text-primary": "#1E1B18",
  "--pp-place-candidate-text-secondary": "#6A635A",
  "--pp-place-candidate-text-tertiary": "#8B8377",
  "--pp-place-candidate-brand": "#2C8A7B",
  "--pp-place-candidate-accent": "#38A897",
  "--pp-place-candidate-accent-soft": "#EFFAF7",
  "--pp-place-candidate-border": "#DCD3C6",
  "--pp-place-candidate-border-subtle": "#EDE6DC",
  "--pp-place-candidate-disabled-surface": "#EDE6DC",
  "--pp-place-candidate-disabled-content": "#B7ADA0",
  "--pp-place-candidate-cta": "#246E62",
  "--pp-place-candidate-on-cta": "#FFFFFF",
  "--pp-place-candidate-success": "#4E9C80",
  "--pp-place-candidate-success-soft": "#E4F5EC",
  "--pp-place-candidate-success-ink": "#1E4536",
  "--pp-place-candidate-success-fill": "#A9DCC4",
  "--pp-place-candidate-warning": "#D2731F",
  "--pp-place-candidate-warning-soft": "#FFEEDC",
  "--pp-place-candidate-warning-ink": "#5E3208",
  "--pp-place-candidate-warning-fill": "#FCC38C",
  "--pp-place-candidate-error": "#D45252",
  "--pp-place-candidate-error-soft": "#FFE9E9",
  "--pp-place-candidate-error-ink": "#6E2020",
  "--pp-place-candidate-error-fill": "#F8B4B4",
  "--pp-place-candidate-hero-start": "#4D665E",
  "--pp-place-candidate-hero-end": "#1C211F",
} as const;

const expectedCssVariables = {
  "--pp-color-canvas": "#F7F3EC",
  "--pp-color-surface": "#FFFDF8",
  "--pp-color-content-primary": "#2C3B37",
  "--pp-color-content-secondary": "#5E6A66",
  "--pp-color-navigation-content": "#8B8377",
  "--pp-color-navigation-label": "#6A635A",
  "--pp-color-navigation-selected": "#2C8A7B",
  "--pp-color-navigation-selected-surface": "#EFFAF7",
  "--pp-color-navigation-surface": "#FFFFFF",
  "--pp-color-navigation-border": "#EDE6DC",
  "--pp-color-navigation-fab": "#38A897",
  "--pp-color-navigation-on-fab": "#FFFFFF",
  "--pp-color-navigation-shadow": "#4A3D30",
  "--pp-color-header-content": "#1E1B18",
  "--pp-color-border-subtle": "#D9D2C6",
  "--pp-color-primary": "#38A897",
  "--pp-color-primary-pressed": "#2F9586",
  "--pp-color-on-primary": "#061C18",
  "--pp-color-secondary-pressed-surface": "#D9EEE9",
  "--pp-color-tertiary-pressed-surface": "#E6F3F0",
  "--pp-color-disabled-surface": "#D8E2DE",
  "--pp-color-disabled-content": "#52605C",
  "--pp-color-focus-ring": "#167B6D",
  "--pp-color-success-surface": "#E4F5EE",
  "--pp-color-success-content": "#206B56",
  "--pp-color-error-surface": "#FDEBE7",
  "--pp-color-error-content": "#9D3C32",
  "--pp-category-cafe-soft": "#F3E9E0",
  "--pp-category-cafe-fill": "#DCC0A6",
  "--pp-category-cafe-ink": "#6E2020",
  "--pp-category-food-soft": "#FFE9E9",
  "--pp-category-food-fill": "#F8B4B4",
  "--pp-category-food-ink": "#6E2020",
  "--pp-color-transparent": "transparent",
  ...expectedPlaceCandidateCssVariables,
  "--pp-spacing-zero": "0px",
  "--pp-spacing-xs": "4px",
  "--pp-spacing-sm": "8px",
  "--pp-spacing-md": "12px",
  "--pp-spacing-lg": "16px",
  "--pp-spacing-xl": "24px",
  "--pp-spacing-xxl": "32px",
  "--pp-radius-sm": "8px",
  "--pp-radius-md": "16px",
  "--pp-radius-lg": "24px",
  "--pp-radius-full": "999px",
  "--pp-font-family-sans":
    '"KakaoOTF", system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif',
  "--pp-typography-caption-font-family": "var(--pp-font-family-sans)",
  "--pp-typography-caption-font-size": "12px",
  "--pp-typography-caption-line-height": "18px",
  "--pp-typography-caption-font-weight": "600",
  "--pp-typography-body-font-family": "var(--pp-font-family-sans)",
  "--pp-typography-body-font-size": "16px",
  "--pp-typography-body-line-height": "24px",
  "--pp-typography-body-font-weight": "400",
  "--pp-typography-label-font-family": "var(--pp-font-family-sans)",
  "--pp-typography-label-font-size": "14px",
  "--pp-typography-label-line-height": "20px",
  "--pp-typography-label-font-weight": "700",
  "--pp-typography-title-font-family": "var(--pp-font-family-sans)",
  "--pp-typography-title-font-size": "18px",
  "--pp-typography-title-line-height": "26px",
  "--pp-typography-title-font-weight": "700",
} as const;

const expectedLightTokens = {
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

const contrastCases = [
  ["onPrimary", "primary", 6.08, 4.5],
  ["onPrimary", "primaryPressed", 4.86, 4.5],
  ["contentPrimary", "surface", 11.55, 4.5],
  ["contentSecondary", "canvas", 5.09, 4.5],
  ["contentSecondary", "surface", 5.54, 4.5],
  ["contentPrimary", "secondaryPressedSurface", 9.71, 4.5],
  ["focusRing", "canvas", 4.64, 3],
  ["focusRing", "surface", 5.05, 3],
  ["focusRing", "secondaryPressedSurface", 4.25, 3],
  ["focusRing", "tertiaryPressedSurface", 4.51, 3],
  ["disabledContent", "disabledSurface", 4.98, 4.5],
  ["disabledContent", "canvas", 5.96, 4.5],
  ["disabledContent", "surface", 6.48, 4.5],
  ["successContent", "successSurface", 5.64, 4.5],
  ["errorContent", "errorSurface", 5.83, 4.5],
] as const;

function parseCssVariables(css: string): Record<string, string> {
  return Object.fromEntries(
    [...css.matchAll(/(--pp-[a-z0-9-]+):\s*([^;]+);/g)].map(
      ([, name, value]) => [name, value.replace(/\s+/g, " ").trim()],
    ),
  );
}

function relativeLuminance(hex: string): number {
  const channels = hex
    .slice(1)
    .match(/.{2}/g)
    ?.map((channel) => Number.parseInt(channel, 16) / 255);

  if (!channels || channels.length !== 3) {
    throw new Error(`Expected an opaque hex color, received ${hex}`);
  }

  const linear = channels.map((channel) =>
    channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4,
  );

  return 0.2126 * linear[0]! + 0.7152 * linear[1]! + 0.0722 * linear[2]!;
}

function contrastRatio(foreground: string, background: string): number {
  const foregroundLuminance = relativeLuminance(foreground);
  const backgroundLuminance = relativeLuminance(background);

  return (
    (Math.max(foregroundLuminance, backgroundLuminance) + 0.05) /
    (Math.min(foregroundLuminance, backgroundLuminance) + 0.05)
  );
}

describe("@pinpop/design-system package contract", () => {
  it("exposes only the approved subpaths and preserves the CSS side effect", () => {
    expect(packageJson.exports).toEqual({
      "./tokens": {
        types: "./src/tokens.ts",
        default: "./src/tokens.ts",
      },
      "./native": {
        types: "./src/native.ts",
        default: "./src/native.ts",
      },
      "./web.css": "./src/web.css",
    });
    expect(Object.hasOwn(packageJson.exports, ".")).toBe(false);
    expect(packageJson.sideEffects).toEqual(["./src/web.css"]);
    expect(packageJson.dependencies).toBeUndefined();
    expect(packageJson.devDependencies).toBeUndefined();
    expect(packageJson.optionalDependencies).toBeUndefined();
    expect(packageJson.peerDependencies).toBeUndefined();
  });

  it("keeps the runtime and declared public symbol allowlists exact", () => {
    expect(Object.keys(tokensApi).sort()).toEqual([
      "buttonFocusStyle",
      "buttonSizeMatrix",
      "buttonTokenMatrix",
      "kakaoOtfContract",
      "lightTokens",
      "placeCandidateTokens",
      "resolveKakaoOtfFace",
    ]);
    expect(Object.keys(nativeApi).sort()).toEqual([
      "nativeLightTokens",
      "nativePlaceCandidateTokens",
      "resolveNativeKakaoOtfFamily",
    ]);

    expect(
      [...tokenSource.matchAll(/^export type ([A-Za-z0-9_]+)/gm)]
        .map(([, name]) => name)
        .sort(),
    ).toEqual(
      [
        "ButtonSize",
        "ButtonState",
        "ButtonTokenState",
        "ButtonVariant",
        "ColorTokenName",
        "FontFamilyTokenName",
        "KakaoOtfFace",
        "KakaoOtfRequestedWeight",
        "LightTokens",
        "PlaceCandidateTokens",
        "RadiusTokenName",
        "SpacingTokenName",
        "SurfaceVariant",
        "TextRole",
        "TypographyTokenName",
      ].sort(),
    );
  });

  it("preserves canonical Web tokens and the Native backgrounds", () => {
    expect(lightTokens).toEqual(expectedLightTokens);
    expect(nativeLightTokens).toEqual({
      ...expectedLightTokens,
      color: {
        ...expectedLightTokens.color,
        primary: "#6B4632",
        primaryPressed: "#513321",
        onPrimary: "#FFFDF8",
        focusRing: "#513321",
        secondaryPressedSurface: "#F1E7DC",
        tertiaryPressedSurface: "#F1E7DC",
        disabledSurface: "#EDE6DC",
        disabledContent: "#B7ADA0",
        navigationFab: "#6B4632",
        navigationOnFab: "#FFFDF8",
      },
    });
  });

  it("preserves Web tokens while Native CTAs use the chestnut palette", () => {
    expect(placeCandidateTokens).toEqual(expectedPlaceCandidateTokens);
    expect(nativePlaceCandidateTokens).toEqual({
      ...expectedPlaceCandidateTokens,
      cta: "#6B4632",
      onCta: "#FFFDF8",
    });

    const parsedCssVariables = parseCssVariables(webCss);
    expect(
      Object.fromEntries(
        Object.keys(expectedPlaceCandidateCssVariables).map((name) => [
          name,
          parsedCssVariables[name],
        ]),
      ),
    ).toEqual(expectedPlaceCandidateCssVariables);

    for (const [name, value] of Object.entries(placeCandidateTokens)) {
      const cssName = `--pp-place-candidate-${name
        .replace(/([a-z0-9])([A-Z])/g, "$1-$2")
        .toLowerCase()}`;
      if (name !== "cta" && name !== "onCta")
        expect(nativePlaceCandidateTokens[name]).toBe(value);
      expect(parsedCssVariables[cssName]?.toUpperCase()).toBe(value);
    }
  });

  it("keeps the place candidate CTA distinct from accent and AA-safe on white", () => {
    expect(placeCandidateTokens.cta).toBe("#246E62");
    expect(placeCandidateTokens.onCta).toBe("#FFFFFF");
    expect(placeCandidateTokens.cta).not.toBe(placeCandidateTokens.accent);

    const ratio = contrastRatio(
      placeCandidateTokens.onCta,
      placeCandidateTokens.cta,
    );
    expect(Number(ratio.toFixed(2))).toBe(6.03);
    expect(ratio).toBeGreaterThanOrEqual(4.5);
  });

  it("normalizes the exact Web variables without adding another theme", () => {
    expect(parseCssVariables(webCss)).toEqual(expectedCssVariables);
    expect(webCss).toMatch(/:root\s*\{/);
    expect(webCss).not.toMatch(/@media|prefers-color-scheme|https?:\/\//i);
  });

  it("maps every supported weight to the approved static KakaoOTF face", () => {
    expect(kakaoOtfContract).toEqual({
      logicalFamily: "KakaoOTF",
      androidFamily: "KakaoOTF",
      iosRegularFace: "KakaoOTFRegular",
      iosBoldFace: "KakaoOTFBold",
      regularWeightRange: [100, 500],
      boldWeightRange: [600, 900],
    });
    for (const weight of [
      100,
      200,
      300,
      400,
      500,
      "normal",
      "ultralight",
      "thin",
      "light",
      "regular",
      "medium",
      "condensed",
    ] as const) {
      expect(resolveKakaoOtfFace(weight)).toBe("regular");
    }
    for (const weight of [
      600,
      700,
      800,
      900,
      "bold",
      "semibold",
      "condensedBold",
      "heavy",
      "black",
    ] as const) {
      expect(resolveKakaoOtfFace(weight)).toBe("bold");
    }
    expect(nativeApi.resolveNativeKakaoOtfFamily("android", "500")).toBe(
      "KakaoOTF",
    );
    expect(nativeApi.resolveNativeKakaoOtfFamily("ios", "500")).toBe(
      "KakaoOTFRegular",
    );
    expect(nativeApi.resolveNativeKakaoOtfFamily("ios", "600")).toBe(
      "KakaoOTFBold",
    );
    expect(webCss).toMatch(/font-weight:\s*100 500/);
    expect(webCss).toMatch(/font-weight:\s*600 900/);
    expect(webCss).toMatch(/font-display:\s*swap/);
    expect(webCss).not.toMatch(/https?:\/\/|local\(|data:|blob:/i);
  });

  it("keeps the exact approved font bytes and internal face names in both local bundles", () => {
    const fixtures = [
      {
        file: "KakaoOTFRegular.otf",
        bytes: 1_067_500,
        hash: "9e22d7ce89c187d76d8f237ea03a94297ff32d4072ace113657426498f79b4c5",
        postScriptName: "KakaoOTFRegular",
      },
      {
        file: "KakaoOTFBold.otf",
        bytes: 784_892,
        hash: "752245053510473a300a45cdaaeca85a4be31065d24c41e31136d70c7acbf080",
        postScriptName: "KakaoOTFBold",
      },
    ] as const;

    for (const fixture of fixtures) {
      for (const bundle of [
        "web/public/fonts",
        "native/assets/fonts",
      ] as const) {
        const url = new URL(
          `../../../apps/${bundle}/${fixture.file}`,
          import.meta.url,
        );
        const bytes = readFileSync(url);
        expect(statSync(url).size).toBe(fixture.bytes);
        expect(createHash("sha256").update(bytes).digest("hex")).toBe(
          fixture.hash,
        );
        expect(
          bytes.includes(Buffer.from(fixture.postScriptName, "ascii")),
        ).toBe(true);
      }
    }

    const notice = readFileSync(
      new URL("../licenses/kakao-otf.md", import.meta.url),
      "utf8",
    );
    expect(notice).toContain("2026-08-28T17:02:54Z");
    expect(notice).toContain("https://www.sandollcloud.com/font/216/KakaoOTF");
    expect(notice).toContain("does not grant third parties a separate license");
  });

  it("fixes the approved Button state, size and focus matrices", () => {
    expect(buttonTokenMatrix).toEqual({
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
    });
    expect(buttonSizeMatrix).toEqual({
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
    });
    expect(buttonFocusStyle).toEqual({
      ring: "focusRing",
      width: 2,
      offset: 2,
    });
  });

  it.each(contrastCases)(
    "%s on %s has the approved contrast ratio",
    (foregroundName, backgroundName, expectedRatio, minimumRatio) => {
      const ratio = contrastRatio(
        lightTokens.color[foregroundName],
        lightTokens.color[backgroundName],
      );

      expect(Number(ratio.toFixed(2))).toBe(expectedRatio);
      expect(ratio).toBeGreaterThanOrEqual(minimumRatio);
    },
  );

  it("does not import a React, platform, provider or styling runtime", () => {
    const implementationSource = `${tokenSource}\n${nativeSource}`;

    expect(implementationSource).not.toMatch(
      /(?:from|import\()\s*["'](?:react|react-dom|react-native|nativewind|tailwind|maplibre|maptiler)/i,
    );
  });
});
