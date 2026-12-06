import type { SavedPlaceCardListItem } from "../saved-place-card-query";
import type {
  SavedPlaceLibraryCardPresentation,
  SavedPlaceLibraryCategoryPresentation,
  SavedPlaceLibraryCategoryVariant,
  SavedPlaceLibraryNavigationIntent,
} from "./types";

const FOOD_PATH_SEGMENTS = new Set([
  "음식점",
  "술집",
  "주점",
  "호프",
  "요리주점",
  "이자카야",
  "와인바",
  "칵테일바",
  "포장마차",
]);

export function classifySavedPlaceLibraryCategory(
  category: SavedPlaceCardListItem["category"],
): SavedPlaceLibraryCategoryVariant {
  if (category.groupCode !== null) {
    if (category.groupCode === "CE7") return "cafe";
    if (category.groupCode === "FD6") return "food";
    return "neutral";
  }

  if (category.groupName !== null) {
    if (category.groupName === "카페") return "cafe";
    if (["음식점", "술집", "주점"].includes(category.groupName)) return "food";
    return "neutral";
  }

  if (category.name === null) return "neutral";
  const segments = category.name.split(" > ");
  if (segments.includes("카페")) return "cafe";
  if (segments.some((segment) => FOOD_PATH_SEGMENTS.has(segment)))
    return "food";
  return "neutral";
}

export function projectSavedPlaceLibraryCategory(
  category: SavedPlaceCardListItem["category"],
): SavedPlaceLibraryCategoryPresentation {
  const variant = classifySavedPlaceLibraryCategory(category);
  if (variant === "cafe") {
    return Object.freeze({
      variant,
      label: "카페",
      cardBackgroundToken: "categoryCafeSoft",
      badgeBackgroundToken: "categoryCafeFill",
      badgeBorderToken: "transparent",
      badgeInkToken: "categoryCafeInk",
    });
  }
  if (variant === "food") {
    return Object.freeze({
      variant,
      label: "맛집",
      cardBackgroundToken: "categoryFoodSoft",
      badgeBackgroundToken: "categoryFoodFill",
      badgeBorderToken: "transparent",
      badgeInkToken: "categoryFoodInk",
    });
  }
  return Object.freeze({
    variant,
    label: category.displayLabel ?? "장소",
    cardBackgroundToken: "surface",
    badgeBackgroundToken: "surface",
    badgeBorderToken: "borderSubtle",
    badgeInkToken: "contentSecondary",
  });
}

export function projectSavedPlaceLibraryCard(
  item: SavedPlaceCardListItem,
): SavedPlaceLibraryCardPresentation {
  return Object.freeze({
    cardId: item.cardId,
    title: item.displayName,
    address: item.address.displayLabel ?? "주소 정보 없음",
    category: projectSavedPlaceLibraryCategory(item.category),
    thumbnail:
      item.thumbnail === null
        ? Object.freeze({
            kind: "fallback" as const,
            decorative: true as const,
          })
        : Object.freeze({
            kind: "remote" as const,
            url: item.thumbnail.url,
            decorative: true as const,
          }),
  });
}

export function fallbackSavedPlaceLibraryThumbnail(): Readonly<{
  kind: "fallback";
  decorative: true;
}> {
  return Object.freeze({ kind: "fallback", decorative: true });
}

export function openSavedPlaceLibraryCard(
  cardId: string,
): SavedPlaceLibraryNavigationIntent {
  return Object.freeze({ type: "open-card-detail", cardId });
}
