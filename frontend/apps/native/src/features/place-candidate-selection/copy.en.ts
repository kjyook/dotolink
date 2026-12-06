import { plural, type EnglishCopy } from '../../components/ui/localization';

const places = (count: string) => `${count} ${plural(count, 'place', 'places')}`;
const saveOutcome = ([total = '', created = '', attached = '', already = '']: readonly string[]) =>
  `${places(total)} saved. ${created} new, ${attached} with a source added, ${already} already saved`;

/**
 * `place-candidate-selection`의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다. 장소 이름·주소·게시글 제목·태그는 콘텐츠라서
 * 번역하지 않는다. Shared `place-resolution`이 만든 안내 문구와 연습용 예시는 이 사전이 가진다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'place-candidate-selection',
  status: 'complete',
  entries: {
    '현재 YouTube 링크를 가져올 수 없어요.': "YouTube links can't be imported right now.",
    'YouTube 영상': 'YouTube video',
    'YouTube 원본 영상 열기': 'Open original YouTube video',
    'YouTube 원본 영상을 열 수 없어요': "Can't open the original YouTube video",
    '장소 {0}곳을 저장했어요. 나머지 장소의 저장 상태를 확인해 주세요.': 'Saved {0} places. Check the save status of the remaining places.',
    // 출처 요약
    '인스타 게시물': 'Instagram post',
    '인스타 릴스': 'Instagram reel',
    인스타그램: 'Instagram',
    'TikTok 사진': 'TikTok photo',
    'TikTok 영상': 'TikTok video',
    '장소 {0:n}곳': ([count = '']) => places(count),
    '출처 유형, {0}': 'Source type, {0:t}',
    '출처 태그,': 'Source tags,',
    'Instagram 원본 게시물 열기': 'Open original Instagram post',
    'Instagram 원본 게시물을 열 수 없어요': "Can't open the original Instagram post",
    'TikTok 원본 게시물을 열 수 없어요': "Can't open the original TikTok post",

    // URL 입력
    '공개 게시물 링크 입력': 'Enter a public post link',
    'YouTube 영상, TikTok 영상·사진 또는 Instagram 게시물 링크 하나를 입력해 주세요.':
      'Enter one link to a YouTube video, TikTok video or photo, or Instagram post.',
    '공개 Instagram URL 입력': 'Enter a public Instagram URL',
    '정보를 추출할 공개 Instagram 게시물 또는 릴스 URL 하나를 입력해 주세요.':
      'Enter one public Instagram post or reel URL to extract from.',
    'URL 입력 닫기': 'Close URL entry',
    '공개 게시물 링크': 'Public post link',
    '공개 Instagram URL': 'Public Instagram URL',
    'URL에서 정보 추출하기': 'Extract details from URL',
    '정보 추출하기': 'Extract details',
    '새 URL 입력': 'Enter a new URL',
    '이전 화면': 'Previous screen',
    '현재 TikTok 링크를 가져올 수 없어요.': "TikTok links can't be fetched right now.",
    '공유한 URL을 불러왔습니다. 내용을 확인한 뒤 정보 추출하기를 선택하세요.':
      'Your shared URL is loaded. Check it, then choose Extract details.',
    '공유한 URL을 사용할 수 없습니다. {0}': "The shared URL can't be used. {0:t}",

    // 추출 상태
    '잠시만 기다려 주세요': 'Just a moment',
    '장소 후보 결과를 준비하고 있어요. 이 흐름을 나가면 결과는 보존되지 않아요.':
      "Preparing place candidates. If you leave this flow, the results aren't kept.",
    '정보 추출 결과': 'Extraction results',
    '아래 장소 후보는 제안이며 아직 저장되거나 확정된 정보가 아니에요.':
      "The place candidates below are suggestions. They aren't saved or confirmed yet.",
    '일부 정보 추출 결과': 'Partial extraction results',
    '일부 결과만 확인됐어요. 현재 보이는 후보 중 맞는 장소만 선택할 수 있어요.':
      'Only some results came through. Select the right places from the candidates shown.',
    '이번 처리에서는 장소 후보를 만들지 못했어요. 게시물에 장소가 없다는 뜻은 아니에요.':
      "We couldn't make place candidates this time. That doesn't mean the post has no places.",
    '장소 후보 결과를 만들지 못했어요. 재시도 가능 여부를 확인해 주세요.':
      "Couldn't make place candidates. Check whether you can retry.",
    '후보 1곳을 제안했어요': 'We suggested 1 candidate',
    '맞는 장소가 아니면 선택을 해제할 수 있어요.': "If it isn't the right place, you can deselect it.",
    '후보가 여러 곳이에요': 'There are several candidates',
    '후보 중 맞는 장소를 직접 골라 주세요.': 'Pick the right place from the candidates.',
    '아직 후보를 찾지 못했어요': 'No candidates found yet',
    '장소가 없다는 뜻은 아니에요.': "That doesn't mean there's no place.",
    '후보 조회를 완료하지 못했어요': "Couldn't finish looking up candidates",
    '재시도 가능 여부를 확인해 주세요.': 'Check whether you can retry.',

    // 추출 요청 오류
    'URL이 허용된 길이를 초과했어요.': 'The URL is too long.',
    '지원되는 Instagram host의 URL만 사용할 수 있어요.': 'Only URLs from supported Instagram hosts can be used.',
    'Instagram 게시물 또는 릴스의 직접 URL을 입력해 주세요.': 'Enter the direct URL of an Instagram post or reel.',
    '요청 형식을 안전하게 확인하지 못했어요.': "Couldn't safely verify the request format.",
    '요청이 안전한 크기 제한을 초과했어요.': 'The request is over the safe size limit.',
    'JSON 요청만 지원해요.': 'Only JSON requests are supported.',
    '정보 추출 기능 설정이 준비되지 않았어요.': "Extraction isn't set up yet.",
    '요청을 안전하게 완료하지 못했어요.': "Couldn't safely complete the request.",
    '이번 시간의 추출 사용량을 모두 사용했어요. 잠시 후 다시 시도해 주세요.':
      "You've used all extractions for this hour. Please try again in a moment.",
    '다른 추출 요청을 처리 중이에요.': 'Another extraction request is in progress.',
    '현재 전체 추출 사용량이 가득 찼어요.': 'Extraction is at full capacity right now.',
    '정보 추출 기능이 잠시 중단되어 있어요.': 'Extraction is paused for now.',
    '정보 추출 요청이 많아요. 잠시 후 다시 시도해 주세요.':
      'There are many extraction requests. Please try again in a moment.',
    '요청을 완료하지 못했어요. 입력과 현재 상태만 확인해 주세요.':
      "Couldn't complete the request. Check your input and the current status.",
    '새 추출 요청이 비활성화되어 있어요. 기존 결과는 알림 목록에서 확인해 주세요.':
      'New extraction requests are turned off. Check earlier results in your notifications.',
    '장소 조회 상태를 확인하지 못했어요. 다시 확인해 주세요.': "Couldn't check the place lookup status. Please check again.",
    '이전 요청의 접수 여부를 먼저 확인해 주세요. 같은 URL로 다시 확인할 수 있어요.':
      'First check whether the earlier request was received. You can check again with the same URL.',
    '요청의 접수 여부를 확인하지 못했어요. 다시 확인하면 같은 요청으로 접수 상태를 확인해요.':
      "Couldn't confirm whether the request was received. Checking again uses the same request.",
    '추출 요청을 접수하지 못했어요. 현재 상태를 확인한 뒤 다시 시도해 주세요.':
      "Couldn't receive the extraction request. Check the current status and try again.",

    // 결과 화면
    '추출 결과 닫기': 'Close extraction results',
    '링크가 자동으로 정리되었어요': 'Your link was organized automatically',
    '게시물 표기 {0:n}곳 중 현재 {1:n}곳을 확인했어요.': ([declared = '', found = '']) =>
      `Found ${found} of the ${declared} places mentioned in the post so far.`,
    '추출된 장소': 'Extracted places',
    '일치하는 장소를 찾지 못했어요': "Couldn't find a matching place",
    '장소 조회에 실패했어요': 'Place lookup failed',

    // 후보 행
    후보: 'candidate',
    '후보 1곳': '1 candidate',
    '후보 {0:n}곳 · 선택 필요': '{0} candidates · Choose one',
    '후보 그룹': 'candidate group',
    '후보 선택': 'Select candidate',
    '후보 선택 해제': 'Deselect candidate',
    '후보 비교하기': 'Compare candidates',
    '후보 비교': 'candidate comparison',
    '선택 완료': 'Selection complete',
    '조회 실패': 'Lookup failed',
    '직접 선택': 'Chosen manually',
    '장소 변경': 'Change place',
    '전체 다시 시도': 'Retry all',
    '지역 확인 필요': 'Check the area',
    '층/호 확인 필요': 'Check the floor or unit',
    '원문과 층/호 다름': 'Floor or unit differs from the post',
    '장소 직접 찾기': 'Search for the place manually',
    '상호명 없음': 'No place name',

    // 지도 앱 연결
    'Kakao 장소 열기': 'Open Kakao place',
    '카카오맵에서 보기': 'View in KakaoMap',
    '네이버 지도에서 보기': 'View in Naver Map',
    '네이버 지도에서 검색': 'Search in Naver Map',
    '네이버 지도에서 위치 보기': 'View location in Naver Map',
    'Kakao 장소 링크를 안전하게 열지 못했습니다.': "Couldn't safely open the Kakao place link.",
    'Kakao 장소 링크를 열지 못했습니다.': "Couldn't open the Kakao place link.",
    '지도 링크를 열지 못했어요.': "Couldn't open the map link.",

    // 후보 비교
    '정확한 장소를 골라주세요': 'Pick the exact place',
    '후보 선택 닫기': 'Close candidate selection',
    '저장하고자 하는 정확한 장소를 골라 주세요.': 'Pick the exact place you want to save.',
    '이 장소 선택하기': 'Select this place',

    // 저장
    '장소를 선택해주세요': 'Select a place',
    '{0:n}곳 저장하기': ([count = '']) => `Save ${places(count)}`,
    '정보 다시 비교': 'Compare details again',
    '장소 다시 확인': 'Recheck place',
    '선택 {0:n}곳, 선택 가능 {1:n}곳, {2}': '{0} selected, {1} selectable, {2:t}',
    '선택한 장소만 보관함에 저장돼요': 'Only the places you select go to Saved',
    '{0:n}곳이 저장되었어요': ([count = '']) => `${places(count)} saved`,
    '{0:n}곳이 저장되었어요. 새 카드 {1:n}곳, 출처 추가 {2:n}곳, 이미 저장됨 {3:n}곳': saveOutcome,
    '장소 {0:n}곳을 저장했어요. 새 카드 {1:n}곳, 출처 추가 {2:n}곳, 이미 저장됨 {3:n}곳이에요.': (slots) =>
      `${saveOutcome(slots)}.`,
    '장소 {0:n}곳을 저장했어요.': ([count = '']) => `${places(count)} saved.`,
    '선택한 장소를 저장하고 있어요.': 'Saving the places you selected.',
    '선택을 확정했습니다. 현재 결과 화면을 유지합니다.': 'Selection confirmed. Staying on the results screen.',
    '선택 완료를 눌러 최신 정보를 다시 비교해 주세요.': 'Tap Selection complete to compare the latest details again.',
    '저장된 정보가 바뀌었어요. 최신 정보를 다시 비교해 주세요.':
      'The saved details changed. Compare the latest details again.',

    // 저장 오류
    '로그인 상태를 확인할 수 없어 장소를 저장할 수 없어요.': "Can't save places because your login status couldn't be checked.",
    '장소를 저장하려면 최신 약관 확인이 필요해요.': 'Review the latest terms to save places.',
    '저장하려면 최신 약관 확인이 필요해요.': 'Review the latest terms to save.',
    '장소를 저장하려면 로그인이 필요해요.': 'Log in to save places.',
    '로그인 상태를 다시 확인해 주세요.': 'Check your login status again.',
    '로그인 상태를 확인한 뒤 다시 저장해 주세요.': 'Check your login status, then save again.',
    '로그인 상태를 다시 불러온 뒤 저장해 주세요.': 'Reload your login status, then save.',
    '비활성화된 계정은 장소를 저장할 수 없어요.': "Deactivated accounts can't save places.",
    '저장 결과를 확인하지 못했어요. 같은 요청으로 다시 시도해 주세요.':
      "Couldn't confirm the save result. Try again with the same request.",
    '장소를 저장하지 못했어요. 잠시 후 다시 시도해 주세요.': "Couldn't save the places. Please try again in a moment.",
    '잠시 후 다시 시도할 수 있어요.': 'You can try again in a moment.',
    '현재 장소 정보를 저장할 수 없어요. 장소를 다시 확인해 주세요.':
      "These place details can't be saved right now. Check the place again.",
    '장소와 로그인 상태를 다시 확인해 주세요.': 'Check the place and your login status again.',
    '저장 확인 정보가 없어 장소를 다시 확인해야 해요.': 'Save confirmation is missing, so the place needs to be checked again.',
    '로그인 상태를 확인할 수 없어 장소를 다시 확인해 주세요.':
      "Your login status couldn't be checked. Check the place again.",
    '장소 결과를 다시 열어 주세요.': 'Open the place results again.',
    '장소와 저장 정보를 다시 확인해 주세요.': 'Check the place and saved details again.',
    '선택한 장소를 다시 확인해 주세요.': 'Check the places you selected again.',
    '요청이 많아요. 잠시 후 정보를 다시 확인해 주세요.': 'Too many requests. Check the details again in a moment.',
    '저장할 정보를 확인하지 못했어요. 잠시 후 다시 시도해 주세요.':
      "Couldn't check the details to save. Please try again in a moment.",

    // 직접 찾기
    '직접 찾기 닫기': 'Close manual search',
    '상호명 또는 주소': 'Place name or address',
    '상호명이나 주소 검색': 'Search by place name or address',
    '검색어 지우기': 'Clear search text',
    검색: 'Search',
    '검색 지역': 'Search area',
    '검색 지역 조건': 'Search area filter',
    '지역 입력': 'Enter an area',
    '지역 조건 지우기': 'Clear area filter',
    '검색 결과 {0:n}': 'Results {0}',
    '네이버 지도': 'Naver Map',
    카카오맵: 'KakaoMap',
    '전체 결과': 'All results',
    '장소를 찾고 있어요…': 'Finding places…',
    '검색을 완료하지 못했어요': "Couldn't finish the search",
    '상호명으로 안 나오면\n주소로 찾아보세요': "If the name doesn't show up,\ntry the address",
    '상호명이나 주소를 조금 바꿔서\n다시 검색해 보세요.': 'Change the name or address a little\nand search again.',
    '검색 결과가 너무 커요. 상호명에 지역을 더해 다시 검색해 주세요.':
      'Too many results. Add an area to the place name and search again.',
    '지금은 직접 찾기를 사용할 수 없어요.': "Manual search isn't available right now.",
    '이전 검색이 만료됐어요. 닫고 다시 시작해 주세요.': 'The earlier search expired. Close and start again.',
    '검색어와 지역 조건을 확인하고 다시 검색해 주세요.': 'Check the search text and area filter, then search again.',
    '검색 조건을 바꾸거나 닫고 다시 시작해 주세요.': 'Change the search, or close and start again.',
    '검색어는 그대로 있어요. 잠시 후 다시 시도해 주세요.': 'Your search text is still here. Please try again in a moment.',
    '게시글에 나온 주소를 참고해 검색할 수 있어요.': 'You can search using the address from the post.',
    '게시글에 나온 주소': 'Address from the post',
    '상호명이나 주소를 512바이트 이내로 입력해 주세요.': 'Enter a place name or address within 512 bytes.',
    '검색 요청이 많아요. 잠시 후 다시 검색해 주세요.': 'Too many search requests. Search again in a moment.',
    '한 번에 최대 10곳을 선택할 수 있어요.': 'You can select up to 10 places at a time.',
    '이미 선택한 장소이거나 검색 시간이 지났어요. 다시 확인해 주세요.':
      "You've already selected this place, or the search timed out. Please check again.",
    '이 장소로 바꿀까요?': 'Change to this place?',
    '이 장소를 선택할까요?': 'Select this place?',
    '게시글에 나온 주소와 일치할 때만 소개가 함께 연결돼요.':
      'The description is linked only when the address matches the one in the post.',
    '이 추출 결과의 장소명과 주소가 일치하면 게시글 소개도 함께 연결돼요.':
      "If the place name and address match this extraction result, the post's description is linked too.",
    '직접 찾은 장소에는 게시글 속 소개가 자동으로 연결되지 않아요.':
      "Places you find manually aren't linked to the post's description automatically.",
    '다시 고르기': 'Choose again',
    '이 장소로 바꾸기': 'Change to this place',
    '추출 결과로 돌아가 선택한 장소를 최종 저장해요': 'Go back to the extraction results to save the selected place',

    // 지도 안내
    '지도를 불러오는 중이에요': 'Loading the map',
    '지도를 표시하지 못했어요': "Couldn't show the map",
    '주소 검색 결과를 선택하고 위치를 확인할 수 있어요': 'Select an address result to check its location',
    '아래 검색 결과에서 계속 선택할 수 있어요': 'You can keep selecting from the results below',

    // 게시글 정보 선택
    '기존 게시글': 'Existing post',
    '새 게시글': 'New post',
    '게시글 정보 선택': 'Choose post details',
    '정보 선택 취소': 'Cancel choosing details',
    '어떤 정보를 남길까요?': 'Which details should we keep?',
    '이미 저장한 장소예요.\n카드에 보여줄 정보를 골라 주세요.': "You've already saved this place.\nChoose the details to show on the card.",
    '정보 선택 {0:n} / {1:n}': 'Choice {0} of {1}',
    '기존 게시글 속 정보': 'Details from the existing post',
    '새 게시글 속 정보': 'Details from the new post',
    '기존 게시글\n속 정보': 'Details from\nthe existing post',
    '새 게시글\n속 정보': 'Details from\nthe new post',
    '기존 게시글 보기': 'View existing post',
    '새 게시글 보기': 'View new post',
    '게시글을 열지 못했어요. 다시 눌러 주세요.': "Couldn't open the post. Tap again.",
    '게시글 보기 ↗': 'View post ↗',
    '기존 게시글 정보 선택됨': 'Existing post details, selected',
    '기존 게시글 정보 선택': 'Select existing post details',
    '새 게시글 정보 선택됨': 'New post details, selected',
    '새 게시글 정보 선택': 'Select new post details',
    선택: 'Select',
    선택됨: 'Selected',
    '이 정보 선택': 'Select these details',
    '적용하고 다음': 'Apply and continue',
    '선택한 정보로 저장': 'Save with selected details',
    '모두 새 정보로 저장': 'Save all with new details',
    '앞서 고른 기존 정보도 포함해 충돌 {0:n}곳을 모두 새 정보로 저장해요':
      'Saves all {0} conflicting places with the new details, including ones where you chose existing details',
    '앞서 고른 기존 정보도 포함해\n충돌 {0:n}곳을 모두 새 정보로 저장해요':
      'Saves all {0} conflicting places with the new details,\nincluding ones where you chose existing details',
    '선택을 마치면 바로 저장돼요': "It's saved as soon as you finish choosing",

    // 시연용 화면
    '찜한 장소': 'Picked place',
    '지도에서 선택한 장소를 확인해 보세요.': 'See the place you selected on the map.',
    '선택 정보': 'selection details',
    '이 시연 선택은 현재 앱 메모리에만 남으며 저장되지 않습니다.':
      "This demo selection stays only in the app's memory and isn't saved.",
    '지도로 돌아가기': 'Back to map',

    // 공유 연습용 미리보기
    'DotoLink 정보 추출 연습 미리보기': 'Dotolink extraction practice preview',
    '연습용 릴스: 성수에서 찾은 카페와 맛집 3곳': 'Practice reel: 3 cafes and food spots found in Seongsu',
    '▶ 인스타 릴스': '▶ Instagram reel',
    '성수에서 찾은\n카페와 맛집 3곳': '3 cafes and food spots\nfound in Seongsu',
    '연습용 예시': 'Practice example',
    ', 선택됨': ', selected',
    '정보 추출 완료': 'Extraction complete',
    '이 장소의 연습용 선택을 바꿉니다. 실제 장소는 저장되지 않습니다.':
      "Changes the practice selection for this place. No real place is saved.",
    '실제 저장 없이 공유 연습 완료 화면으로 이동합니다.': 'Goes to the share practice finish screen without saving anything.',
    '공유 연습 완료하기': 'Finish share practice',
    '선택하고 연습 완료': 'Select and finish practice',
    '연습용 예시예요. 실제 장소는 저장되지 않아요.': 'This is a practice example. No real place is saved.',
    '{0:n}개 중 {1:n}번째 장소. Instagram 연습용 콘텐츠, {2}. 장소 {3}, {4}. 메모 {5}. 컬렉션 {6}.':
      'Place {1} of {0}. Instagram practice content, {2:t}. Place: {3:t}, {4:t}. Note: {5:t}. Collection: {6:t}.',
    'Instagram · 연습용': 'Instagram · Practice',
    컬렉션: 'Collection',

    // 연습용 예시 콘텐츠
    '느린 오후 카페': 'Slow Afternoon Cafe',
    '서울 성동구 연무장길 18': '18 Yeonmujang-gil, Seongdong-gu, Seoul',
    '가보고 싶은 곳': 'Want to go',
    '햇살 좋은 오후에 들르기': 'Stop by on a sunny afternoon',
    '그린 브레드 작업실': 'Green Bread Studio',
    '서울 성동구 성수이로 24': '24 Seongsui-ro, Seongdong-gu, Seoul',
    '주말 브런치': 'Weekend brunch',
    '오전 식빵 나오는 시간 확인': 'Check when the morning loaves come out',
    '유칼 테이블': 'Eucal Table',
    '서울 성동구 서울숲길 11': '11 Seoulsup-gil, Seongdong-gu, Seoul',
    '창가 좌석을 미리 예약하기': 'Book a window seat ahead',
    레스토랑: 'Restaurant',
    '저녁 약속': 'Dinner plans',
  },
  excluded: {
    음식점: '후보 아이콘을 고르는 분류 값이며 화면에 표시되지 않는다',
    '{0} 속 정보': '자리 값이 `기존 게시글`과 `새 게시글` 둘뿐이라 완성 문구를 entries에 적었다',
    '{0}\n속 정보': '자리 값이 `기존 게시글`과 `새 게시글` 둘뿐이라 완성 문구를 entries에 적었다',
    '{0} 보기': '자리 값이 `기존 게시글`과 `새 게시글` 둘뿐이라 완성 문구를 entries에 적었다',
    '{0} 정보 {1}': '자리 값의 조합이 네 가지뿐이라 완성 문구를 entries에 적었다',
  },
};
