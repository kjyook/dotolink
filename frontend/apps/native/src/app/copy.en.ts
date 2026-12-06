import type { EnglishCopy } from '../components/ui/localization';

/**
 * Shell(`App.tsx`, `src/app`, `src/components`)의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'shell',
  status: 'complete',
  entries: {
    // 하단 탭
    '주요 메뉴': 'Main menu',
    '지도 홈': 'Map home',
    보관함: 'Saved',
    일정: 'Plans',
    마을: 'Village',
    마이룸: 'My Room',

    // 오류 화면
    '화면을 표시하지 못했습니다': "Couldn't show this screen",

    // 이미지
    '이미지 불러오는 중': 'Loading image',
    '대표 이미지 없음': 'No image',
    '이미지를 확인하지 못했어요. 새로고침해 주세요.': "Couldn't load the image. Please refresh.",
    '새로고침해 주세요': 'Please refresh',
  },
  excluded: {
    'Validation mode 선택': '개발용 validation 전환 스위치라 번역하지 않는다',
    'MAP 지도 모드': '개발용 validation 전환 스위치라 번역하지 않는다',
    '기존 지도 validation 화면으로 전환합니다.': '개발용 validation 전환 스위치라 번역하지 않는다',
    'URL_PREVIEW URL Preview 모드': '개발용 validation 전환 스위치라 번역하지 않는다',
    '공개 URL 장소 후보 Preview 화면으로 전환합니다.':
      '개발용 validation 전환 스위치라 번역하지 않는다',
    '장소 요약 접기': 'Android 전용 화면이라 영어 모드에서 표시되지 않는다',
    '장소 요약 펼치기': 'Android 전용 화면이라 영어 모드에서 표시되지 않는다',
  },
};
