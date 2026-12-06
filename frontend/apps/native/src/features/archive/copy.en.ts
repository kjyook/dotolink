import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `archive`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * 장소 이름·주소·키워드는 콘텐츠라서 번역하지 않는다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'archive',
  status: 'complete',
  entries: {
    'YouTube 영상 썸네일': 'YouTube video thumbnail',
    // 목록
    '보관함 목록': 'Saved list',
    '보관함을 불러오고 있어요': 'Loading Saved',
    '저장한 장소 {0}': 'Saved places {0}',
    이름순: 'By name',
    정렬: 'Sort',
    '장소 가져오기': 'Import places',
    '상세 보기': 'View details',
    'TikTok 썸네일': 'TikTok thumbnail',
    찜: 'Favorite',
    '찜 해제': 'Remove favorite',
    호텔: 'Hotel',
    여가: 'Leisure',

    // 검색
    '장소명, 주소, 키워드 검색': 'Search by place name, address or keyword',
    '검색 취소': 'Cancel search',
    '검색 결과를 확인하고 있어요': 'Checking search results',
    '장소명, 주소, 키워드로\n찾고 싶은 장소를 검색해 보세요.': 'Search for a place\nby name, address or keyword.',
    '두 글자 이상 입력해주세요.': 'Enter at least two characters.',
    '검색어를 64자 이내로 입력해주세요.': 'Enter a search of 64 characters or fewer.',
    '검색어를 다시 확인해주세요.': 'Check your search text again.',

    // 빈 상태와 오류
    '보관함을 불러오지 못했어요': "Couldn't load Saved",
    '네트워크 상태를 확인한 뒤 다시 시도해 주세요.': 'Check your network and try again.',
    '요청이 많아요. 잠시 후 다시 시도해 주세요.': 'Too many requests. Please try again in a moment.',
    '아직 저장한 장소가 없어요': 'No saved places yet',
    '인스타그램 링크에서 장소를 찾아 보관함에 저장해 보세요.': 'Find places from an Instagram link and add them to Saved.',
    '검색어를 바꾸거나 전체 장소를 확인해 보세요.': 'Change your search or view all places.',
    '필터를 바꾸거나 전체 장소를 확인해 보세요.': 'Change the filter or view all places.',
    '가져오는 방법 보기': 'See how to import',
    '다음 장소를 불러오고 있어요': 'Loading more places',
    '다음 장소를 불러오지 못했어요.': "Couldn't load more places.",
    '목록이 변경되었어요.': 'The list has changed.',
    '최신 보관함 정보를 확인하지 못했어요.': "Couldn't check the latest Saved details.",

    // 로그인과 약관
    '세션 확인': 'Check session',
    '계속하려면 현재 로그인 세션을 확인해 주세요.': 'Check your current login session to continue.',
    '세션 확인이 필요해요': 'Session check needed',
    '저장한 장소를 보려면 다시 로그인해 주세요.': 'Log in again to see your saved places.',
    '저장한 장소를 보려면 로그인해 주세요.': 'Log in to see your saved places.',
    '로그인이 필요해요': 'Login needed',
    '보관함을 계속 사용하려면 약관을 확인해 주세요.': 'Review the terms to keep using Saved.',
    '보관함을 사용하려면 약관을 확인해 주세요.': 'Review the terms to use Saved.',
    '약관 확인이 필요해요': 'Terms review needed',
    '인증 상태를 확인할 수 없어요. 잠시 후 다시 이용해 주세요.':
      "Can't check your sign-in status. Please try again in a moment.",
    '보관함을 표시할 수 없어요': "Can't show Saved",
    '잠시 후 다시 이용해 주세요.': 'Please try again in a moment.',

    // 정렬·키워드·삭제 시트
    '전체 키워드': 'All keywords',
    '장소 관리': 'Manage place',
    '최근 저장순': 'Recently saved',
    '장소 이름순': 'By place name',
    '전체 키워드 보기': 'View all keywords',
    '전체 키워드 보기 ({0:n})': 'View all keywords ({0})',
    '키워드를 불러오지 못했어요.': "Couldn't load keywords.",
    '보관함에서 삭제': 'Delete from Saved',
    '이 장소를 개인 보관함에서 삭제할까요? 저장 관계만 제거되며 취소할 수 없어요.':
      "Delete this place from Saved? Only your saved link is deleted, and this can't be undone.",
    '삭제 중…': 'Deleting…',
    '결과 다시 확인': 'Check result again',

    // 찜과 삭제의 결과
    '최신 상태를 유지했어요.': 'Kept the latest state.',
    '보관함에서 삭제했어요.': 'Deleted from Saved.',
    '찜했어요.': 'Added to favorites.',
    '찜을 해제했어요.': 'Removed from favorites.',
    '인증을 마친 뒤 처리 결과를 확인해 주세요.': 'Check the result after you finish signing in.',
    '세션 확인 후 처리 결과를 다시 확인해 주세요.': 'Check the result again after the session check.',
    '잠시 후 처리 결과를 다시 확인해 주세요.': 'Check the result again in a moment.',
    '이 요청의 인증 상태를 확인할 수 없어요.': "Can't check the sign-in status for this request.",
    '결과를 확인하지 못했어요.': "Couldn't check the result.",
    '이미 보관함에서 제거된 장소예요.': 'This place was already removed from Saved.',
    '목록이 변경되어 최신 상태를 불러왔어요.': 'The list changed, so we loaded the latest state.',
    '같은 요청을 다시 사용할 수 없어요.': "The same request can't be used again.",
    '요청을 완료하지 못했어요.': "Couldn't complete the request.",
    '처리 결과를 다시 확인해 주세요': 'Check the result again',
    '찜 변경 결과 다시 시도': 'Retry favorite change',
    '삭제 결과를 먼저 확인해 주세요': 'Check the deletion result first',
    // 장소 이름 뒤에 붙는 조각
    '의 찜 변경 결과를 확인하지 못했어요.': ": couldn't check the favorite change.",
    '의 삭제 결과를 확인하지 못했어요.': ": couldn't check the deletion.",
    '찜 변경 결과 다시 확인': 'Check favorite change again',
    '삭제 결과 다시 확인': 'Check deletion again',
  },
};
