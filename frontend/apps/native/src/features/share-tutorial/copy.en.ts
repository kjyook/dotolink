import type { EnglishCopy } from '../../components/ui/localization';

const REVIEW_HARNESS = '개발용 튜토리얼 검토 화면(`__DEV__`와 검토 플래그가 있을 때만 열림)이라 번역하지 않는다';

/**
 * `share-tutorial`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * 연습용 예시 콘텐츠는 앱이 만든 문구라서 번역한다. 이미지 속 문구는 그대로 둔다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'share-tutorial',
  status: 'complete',
  entries: {
    // 단계 안내
    'DotoLink 공유 방법 연습 1단계예요.': 'Step 1 of Dotolink share practice.',
    '소셜 콘텐츠 오른쪽의 강조된 공유 버튼을 눌러 보세요.':
      'Tap the highlighted share button to the right of the social content.',
    '연습용 소셜 공유 메뉴에서 강조된 공유 대상을 눌러 보세요.':
      'In the practice social share menu, tap the highlighted share target.',
    '연습용 공유 대상에서 강조된 DotoLink를 선택해 보세요.':
      'In the practice share targets, select the highlighted Dotolink.',
    '연습용 정보 추출 결과에서 공유 연습 완료하기 버튼을 눌러 보세요.':
      'In the practice extraction results, tap the Finish share practice button.',
    '공유 방법 연습을 완료했어요.': "You've finished share practice.",

    // 나가기
    '공유 방법 연습을 종료합니다.': 'Ends share practice.',
    '공유 방법 연습 나가기': 'Exit share practice',
    나가기: 'Exit',

    // 시작
    '마음에 든 장소, 공유 한 번으로.': 'Places you like, in one share.',
    '마음에 든 장소,\n공유 한 번으로.': 'Places you like,\nin one share.',
    '인스타그램에서 발견한 장소를\nDotoLink로 보내는 방법을 연습해요.':
      'Practice sending places you find\non Instagram to Dotolink.',
    '소셜 콘텐츠 공유 연습 화면을 엽니다.': 'Opens the social content share practice.',
    '공유 방법 연습 시작': 'Start share practice',
    '연습 시작하기': 'Start practice',
    '실제 게시물이나 장소는 저장되지 않아요.': 'No real posts or places are saved.',

    // 연습용 릴스
    '연습용 소셜 릴스: 성수의 느린 오후': 'Practice social reel: A slow afternoon in Seongsu',
    '성수 맛집\n3곳': '3 food spots\nin Seongsu',
    '성수 맛집 3곳': '3 food spots in Seongsu',
    'DotoLink가 만든 연습용 콘텐츠': 'Practice content made by Dotolink',
    '2.4천': '2.4K',
    '공유 버튼을 눌러보세요': 'Tap the share button',
    '마음에 든 게시물에서 시작해요.': 'Start from a post you like.',
    '연습용 소셜 공유 메뉴를 엽니다.': 'Opens the practice social share menu.',
    '연습 릴스 공유하기': 'Share practice reel',
    '다음 주말에 다시 찾고 싶은 장소': 'Places to come back to next weekend',
    '#느린오후 #그린브레드 #유칼 · 연습용 콘텐츠': '#slowafternoon #greenbread #eucal · Practice content',

    // 연습용 소셜 공유 메뉴
    '연습용 소셜 공유 메뉴': 'Practice social share menu',
    '앱으로 보내볼까요?': 'Ready to send it to the app?',
    '아래 ‘공유 대상’을 눌러주세요.': 'Tap “Share to” below.',
    '사람 또는 그룹 검색': 'Search people or groups',
    추천: 'Suggested',
    '최근 공유': 'Recently shared',
    '공유 옵션': 'Share options',
    '스토리에 추가': 'Add to story',
    'DotoLink를 고를 수 있는 연습용 공유 대상 화면을 엽니다.':
      'Opens the practice share targets where you can pick Dotolink.',
    '다른 앱으로 공유 연습하기': 'Practice sharing to another app',
    '공유 대상...': 'Share to...',
    '링크 복사': 'Copy link',
    메시지: 'Messages',
    다운로드: 'Download',

    // 연습용 공유 대상
    '연습용 공유 대상 화면': 'Practice share targets',
    'DotoLink를 선택해요': 'Select Dotolink',
    '링크 속 장소를 정리해 드릴게요.': "We'll organize the places in the link.",
    '연습용 DotoLink 정보 미리보기로 이동합니다.': 'Opens the practice Dotolink preview.',
    '연습 공유 대상 DotoLink 선택': 'Select practice share target Dotolink',
    복사: 'Copy',
    '읽기 목록에 추가': 'Add to Reading List',
    마크업: 'Markup',

    // 완료
    '발견한 장소를 내 보관함으로. DotoLink 공유 방법 연습을 완료했어요.':
      "Places you find, straight to Saved. You've finished Dotolink share practice.",
    '발견한 장소를,\n내 보관함으로.': 'Places you find,\nstraight to Saved.',
    '✓ 공유 연습을 성공적으로 마쳤어요!': '✓ You finished share practice!',
    'DotoLink 보관함 예시를 담은 아이폰': 'iPhone showing a sample Dotolink Saved tab',
    '공유 방법 연습 마치기': 'Finish share practice',
    시작하기: 'Get started',
    '공유 방법 다시 연습하기': 'Practice sharing again',
    '다시 연습하기': 'Practice again',
    '연습 · 마음에 드는 장소를 선택해 보세요': 'Practice · Select the places you like',
  },
  excluded: {
    '공유 튜토리얼 검토 화면. 연습 화면을 닫았습니다. 새 상태로 다시 실행할 수 있어요.': REVIEW_HARNESS,
    '연습 화면을 닫았습니다': REVIEW_HARNESS,
    '제품 화면으로 이동하지 않는 검토용 대기 화면입니다. 새 상태로 다시 실행할 수 있어요.': REVIEW_HARNESS,
    '공유 튜토리얼 검토 다시 시작': REVIEW_HARNESS,
    '다시 시작': REVIEW_HARNESS,
  },
};
