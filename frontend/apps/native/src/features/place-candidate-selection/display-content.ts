import { translateText } from '../../components/ui/localization';

/**
 * 값이 없을 때 장소 이름·주소 자리에 대신 들어가는 안내 문구. Shared의 장소 후보 표시 모델과
 * 이 feature가 넣는다. 실제 이름·주소와 같은 필드로 오므로 문구 자체로만 구분할 수 있다.
 */
const PLACEHOLDER_COPY: ReadonlySet<string> = new Set([
  '주소 정보 없음',
  '장소 직접 찾기',
  '상호명 없음',
  '장소 조회에 실패했어요',
  '일치하는 장소를 찾지 못했어요',
]);

/**
 * 장소 이름·주소 같은 콘텐츠는 그대로 돌려주고, 그 자리에 대신 들어온 안내 문구만 표시 언어로
 * 바꾼다. 결과를 공통 `Text`에 넣을 때는 `translate={false}`를 준다.
 */
export function displayContent(value: string): string {
  return PLACEHOLDER_COPY.has(value) ? translateText(value) : value;
}
