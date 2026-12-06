import { translateText } from '../../components/ui/localization';

/**
 * 카테고리 원문이 없을 때 Shared가 넣는 다섯 가지 표시 값. 카테고리 표시 값은 provider가 준 원문의
 * 마지막 조각일 수도 있어 이 값일 때만 번역하고 그 밖의 원문(`호텔`, `한식` 등)은 그대로 둔다. 결과를
 * 공통 `Text`에 넣을 때는 `translate={false}`를 준다.
 */
const FIXED_CATEGORY_LABELS: ReadonlySet<string> = new Set(['카페', '맛집', '전시', '팝업', '기타']);

export function displayCategory(label: string): string {
  return FIXED_CATEGORY_LABELS.has(label) ? translateText(label) : label;
}
