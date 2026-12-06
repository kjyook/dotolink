import { plural, type EnglishCopy } from '../../components/ui/localization';

const places = (count: string) => `${count} ${plural(count, 'place', 'places')}`;

/**
 * `naver-bookmark-import`의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다. 장소 이름·주소와 네이버 지도의 목록 이름은
 * 콘텐츠라서 번역하지 않는다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'naver-bookmark-import',
  status: 'complete',
  entries: {
    // 제목과 설명
    '네이버 장소 가져오기': 'Import Naver places',
    '모아둔 장소를 보관함으로 가져와요.': 'Bring the places you collected into Saved.',
    '이 목록을 열 수 없어요': "Can't open this list",
    '목록을 불러오고 있어요': 'Loading the list',
    '가져올 장소를 골라주세요': 'Choose places to import',
    '불러온 장소에서 원하는 곳을 고를 수 있어요.': 'Pick the ones you want from the loaded places.',
    '보관함에 담고 있어요': 'Adding to Saved',
    '{0:n}곳을 보관함에 담았어요': ([count = '']) => `Added ${places(count)} to Saved`,
    '보관함에서 바로 확인할 수 있어요.': 'You can see them in Saved right away.',
    '{0:n}곳은 저장하지 못했어요.': ([count = '']) => `${places(count)} couldn't be saved.`,
    '선택한 {0:n}곳 중 {1:n}곳 저장 완료': 'Saved {1} of the {0} selected',
    '전체 {0:n}곳': ([count = '']) => `${places(count)} in total`,

    // 링크 입력
    '네이버 지도에서 저장 목록을 열고\n공유 → 링크 복사로 링크를 가져와 주세요.':
      'Open a saved list in Naver Map,\nthen get its link with Share → Copy link.',
    '공유 링크': 'Share link',
    '네이버 지도 공유 링크': 'Naver Map share link',
    '[네이버지도] 목록이름 https://naver.me/…': '[Naver Map] List name https://naver.me/…',
    붙여넣기: 'Paste',
    '네이버 지도에서 복사한 내용을 목록 이름까지 그대로 붙여넣어 주세요.':
      'Paste what you copied from Naver Map as is, including the list name.',
    '공유 가능한 저장 목록의\n링크를 다시 붙여넣어 주세요.': 'Paste the link of a shareable\nsaved list again.',
    '목록 불러오기': 'Load list',
    '목록 다시 불러오기': 'Reload list',
    '다른 링크 붙여넣기': 'Paste another link',

    // 목록과 선택
    '{0:n}곳을 불러왔어요': ([count = '']) => `Loaded ${places(count)}`,
    '{0:n}곳 중 {1:n}곳을 불러왔어요': 'Loaded {1} of {0} places',
    '전체 개수는 확인하지 못했어요.': "Couldn't check the total count.",
    '일부 장소가 빠져 있어요.': 'Some places are missing.',
    '전체 선택': 'Select all',
    '불러온 곳 전체 선택': 'Select all loaded',
    '저장된 장소가 없어요.': 'No saved places.',
    '주소로만 저장된 핀이에요': 'This pin was saved by address only',
    '현재 가져올 수 없는 장소예요': "This place can't be imported right now",
    '장소를 다시 확인해야 해요': 'This place needs to be checked again',
    '주소를 확인하지 못했어요': "Couldn't check the address",
    '불러온 장소 중 선택한 곳만 저장해요.': 'Only the places you select are saved.',
    '가져올 수 없는 {0:n}곳은 선택할 수 없어요.': ([count = '']) =>
      `${places(count)} can't be imported, so ${plural(count, 'it', 'they')} can't be selected.`,
    '선택한 {0:n}곳 저장': ([count = '']) => `Save ${places(count)}`,

    // 저장 진행과 결과
    '선택한 장소를 확인해 저장하고 있어요.': 'Checking and saving the places you selected.',
    '잠시 멈추기': 'Pause',
    '이미 저장됨': 'Already saved',
    미시작: 'Not started',
    '결과 확인 필요': 'Result check needed',
    '새로 저장 {0:n}곳': '{0} newly saved',
    '이미 저장 {0:n}곳': '{0} already saved',
    '저장 실패 {0:n}곳': '{0} failed',
    '미시작 {0:n}곳': '{0} not started',
    '장소 확인 필요 {0:n}곳': ([count = '']) => `${places(count)} to check`,
    '저장 결과 확인 필요 {0:n}곳': ([count = '']) => `${count} ${plural(count, 'result', 'results')} to check`,
    '이전에 보낸 요청의 저장 결과를 확인할 수 있어요.': 'You can check the save result of the earlier request.',
    '저장된 장소는 그대로 두고\n실패하거나 미시작인 장소만 다시 시도할 수 있어요.':
      'Saved places stay as they are.\nYou can retry only the ones that failed or never started.',
    '확인이 필요한 장소는 네이버 지도에서 확인해 주세요.': 'Check the places that need review in Naver Map.',
    '다시 시도할 수 있는 시각 {0}': 'You can try again at {0}',
    '{0:n}곳 다시 시도': ([count = '']) => `Retry ${places(count)}`,

    // 오류
    '장소가 1,000곳 이하인 저장 목록을 공유해 주세요.': 'Share a saved list with 1,000 places or fewer.',
    '공유 가능한 네이버 지도 저장 목록의 링크를 넣어 주세요.': 'Enter the link of a shareable Naver Map saved list.',
    '네이버 지도에서 공유 상태를 확인해 주세요.': 'Check the sharing status in Naver Map.',
    '잠시 후 목록을 다시 불러와 주세요.': 'Reload the list in a moment.',
    '목록을 불러오지 못했어요. 공유 링크를 확인해 주세요.': "Couldn't load the list. Check the share link.",
    '네이버 지도에서 목록 링크를 다시 공유하거나 붙여넣어 주세요.': 'Share or paste the list link from Naver Map again.',
    '목록을 다시 불러와 주세요.': 'Reload the list.',
    '목록이 바뀌었어요. 다시 불러와 주세요.': 'The list changed. Reload it.',
    '다시 불러오지 못했어요. 이전에 불러온 장소를 확인해 주세요.': "Couldn't reload. Check the places loaded earlier.",
    '목록이 만료됐어요. 다시 불러와 주세요.': 'The list expired. Reload it.',
    '한 번에 100곳까지 선택할 수 있어요.': 'You can select up to 100 places at a time.',
    '장소 확인 요청이 많아요. 잠시 후 다시 시도해 주세요.': 'Too many place checks. Please try again in a moment.',
    '장소 정보를 다시 확인하려면 목록을 다시 불러와 주세요.': 'Reload the list to check the place details again.',
    '장소 정보가 바뀌었어요. 목록을 다시 불러와 주세요.': 'The place details changed. Reload the list.',
    '저장하지 못한 장소를 다시 확인해 주세요.': "Check the places that couldn't be saved.",
  },
};
