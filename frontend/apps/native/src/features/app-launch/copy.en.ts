import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `app-launch`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * 시작 화면의 이미지 속 문구는 그대로 두고 접근성 label만 번역한다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'app-launch',
  status: 'complete',
  entries: {
    '도토링크. 공유 한 번으로 방문 준비까지': 'Dotolink. From one share to ready to visit',
  },
};
