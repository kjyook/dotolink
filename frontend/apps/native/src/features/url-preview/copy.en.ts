import type { EnglishCopy } from '../../components/ui/localization';

const DEV_FIXTURE = '개발 빌드(`__DEV__`)에서만 그려지는 fixture 선택 영역의 문구라 번역하지 않는다';

/**
 * `url-preview`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * caption 원문과 그 근거 인용, 후보의 장소명·주소·영업시간·설명 값은 콘텐츠라서 번역하지 않는다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'url-preview',
  status: 'complete',
  entries: {
    // 공유한 URL 안내. 장소 후보 선택의 URL 입력 화면도 표시한다.
    '공유한 URL을 불러왔습니다. 내용을 확인한 뒤 장소 후보 보기를 선택하세요.':
      'Your shared URL is loaded. Check it, then choose View place candidates.',
    '공유한 내용을 안전하게 정리하지 못했습니다. 앱을 다시 열거나 HTTPS URL을 직접 입력해 주세요.':
      "Couldn't safely clear the shared content. Reopen the app or enter an HTTPS URL yourself.",
    '공유한 내용을 전달받지 못했습니다. 다시 공유하거나 HTTPS URL을 직접 입력해 주세요.':
      "The shared content didn't arrive. Share again or enter an HTTPS URL yourself.",
    '유효한 HTTPS URL을 확인하지 못했습니다. URL을 직접 입력해 주세요.': "Couldn't find a valid HTTPS URL. Enter the URL yourself.",
    'URL은 한 번에 하나만 공유할 수 있습니다. HTTPS URL을 직접 입력해 주세요.':
      'You can share only one URL at a time. Enter an HTTPS URL yourself.',
    '공유한 내용에서 URL을 찾지 못했습니다. HTTPS URL을 직접 입력해 주세요.':
      "Couldn't find a URL in the shared content. Enter an HTTPS URL yourself.",
    '공유한 텍스트가 너무 깁니다. HTTPS URL을 직접 입력해 주세요.': 'The shared text is too long. Enter an HTTPS URL yourself.',
    '공유한 내용을 읽지 못했습니다. 다시 공유하거나 URL을 직접 입력해 주세요.':
      "Couldn't read the shared content. Share again or enter the URL yourself.",
    '지원하지 않는 공유 형식입니다. HTTPS URL 하나를 직접 입력해 주세요.':
      "This share format isn't supported. Enter one HTTPS URL yourself.",

    // 화면 머리말과 입력
    'Instagram 장소 후보 Preview': 'Instagram place candidate preview',
    '제출 전 공개 처리 안내': 'Public processing notice before you submit',
    '공개 caption은 Apify와 Gemini에서 일시 처리되며 외부 사업자의 보존 정책이 적용될 수 있습니다. 처리할 수 있는 공개 URL만 제출해 주세요.':
      "Public captions are processed temporarily by Apify and Gemini, and those providers' retention policies may apply. Submit only public URLs that can be processed.",
    '공개 Instagram 게시물 또는 릴스 URL': 'Public Instagram post or reel URL',
    'URL Preview 비활성화. 안전한 처리를 위한 설정이 준비되지 않았습니다.':
      "URL Preview is off. The settings for safe processing aren't ready.",
    'API 설정이 없어 URL Preview를 요청할 수 없습니다.': "URL Preview can't be requested because the API isn't set up.",
    '현재 요청을 중단하고 입력한 공개 URL로 새 Preview를 요청합니다.':
      'Stops the current request and requests a new preview for the public URL you entered.',
    '입력한 공개 URL의 장소 후보 Preview를 요청합니다.':
      'Requests a place candidate preview for the public URL you entered.',
    '새 URL로 다시 요청': 'Request again with new URL',
    '장소 후보 보기': 'View place candidates',
    'Preview 동작': 'Preview actions',
    'URL 바꾸기': 'Change URL',
    '검증된 정규화 URL을 운영체제 브라우저에서 엽니다.': 'Opens the verified, normalized URL in the system browser.',
    '원본 열기': 'Open original',
    '원본 링크를 열지 못했습니다. 잠시 후 다시 시도해 주세요.': "Couldn't open the original link. Please try again in a moment.",

    // 결과 상태
    '공개 URL에서 장소 후보 살펴보기': 'Look for place candidates in a public URL',
    '지원되는 Instagram 게시물 또는 릴스 URL 하나를 입력해 주세요.': 'Enter one supported Instagram post or reel URL.',
    '공개 caption을 확인하고 있어요': 'Checking the public caption',
    '획득, 정리, 추출 단계를 순서대로 처리합니다. 이 화면을 닫아도 이전 결과가 복원되지 않습니다.':
      "The fetch, cleanup and extraction stages run in order. Earlier results aren't restored if you close this screen.",
    '공개 콘텐츠를 가져오지 못했어요': "Couldn't fetch the public content",
    '접근 제한을 우회하지 않았습니다. 상태와 재시도 가능 여부를 확인해 주세요.':
      "Access restrictions weren't bypassed. Check the status and whether you can retry.",
    '외부 처리 자료 정리를 확인하지 못했어요': "Couldn't confirm cleanup of externally processed data",
    '장소 추출을 진행하지 않았습니다. 이 결과에서는 재시도할 수 없습니다.':
      "Place extraction didn't run. You can't retry from this result.",
    '장소 후보를 만들지 못했어요': "Couldn't make place candidates",
    '획득된 caption은 확정 정보가 아니며, 실패 상태와 재시도 가능 여부를 확인해 주세요.':
      "The fetched caption isn't confirmed information. Check the failure status and whether you can retry.",
    '근거 가능한 장소 후보가 없어요': 'No place candidates with evidence',
    '확인한 caption 범위에서 근거를 가진 후보를 만들지 못했습니다. 게시물 전체에 장소가 없다는 뜻은 아닙니다.':
      "No candidates with evidence could be made from the caption we checked. That doesn't mean the post has no places.",
    '검토할 장소 후보가 준비됐어요': 'Place candidates are ready to review',
    '아래 내용은 caption 근거만 가진 읽기 전용 초안이며 확정된 장소 정보가 아닙니다.':
      "What's below is a read-only draft based only on the caption. It isn't confirmed place information.",
    'URL Preview 요청을 완료하지 못했어요': "Couldn't complete the URL Preview request",
    'Caption 없이 추출을 종료했어요': 'Extraction ended without a caption',
    '안전한 진단을 확인하고 URL을 바꿔 다시 제출해 주세요.': 'Check the diagnostics, then change the URL and submit again.',
    'caption이 없어 장소 추출을 진행하지 않았습니다. 게시물 전체에 장소가 없다는 뜻은 아닙니다.':
      "There's no caption, so place extraction didn't run. That doesn't mean the post has no places.",
    '최대 표시 개수에 도달해 게시물의 다른 장소가 누락됐을 수 있습니다.':
      'The display limit was reached, so other places in the post may be missing.',

    // 결과 상세
    '검증되지 않은 초안': 'Unverified draft',
    '장소 후보 {0:n}': 'Place candidate {0}',
    장소명: 'Place name',
    주소: 'Address',
    영업시간: 'Opening hours',
    설명: 'Description',
    '표시할 근거가 없어 비워 두었습니다.': 'Left empty because there is no evidence to show.',
    'Caption 근거: “': 'Caption evidence: “',
    '입력 경로': 'Input route',
    '획득된 콘텐츠 유형': 'Fetched content type',
    '확인 전': 'Not checked yet',
    '처리 단계 상태': 'Processing stage status',
    획득: 'Fetch',
    정리: 'Cleanup',
    추출: 'Extraction',
    '원본 Caption': 'Original caption',
    'Caption을 표시할 수 없습니다.': "The caption can't be shown.",

    // 진단 문구
    'URL이 허용된 길이를 초과했습니다.': 'The URL is too long.',
    '지원되는 Instagram host의 URL만 사용할 수 있습니다.': 'Only URLs from supported Instagram hosts can be used.',
    'Instagram 게시물 또는 릴스의 직접 URL만 지원합니다.': 'Only direct URLs of Instagram posts or reels are supported.',
    '요청 형식을 안전하게 확인하지 못했습니다.': "Couldn't safely verify the request format.",
    '요청이 안전한 크기 제한을 초과했습니다.': 'The request is over the safe size limit.',
    'JSON 요청만 지원합니다.': 'Only JSON requests are supported.',
    'URL Preview 기능이 현재 비활성화되어 있습니다.': 'URL Preview is turned off right now.',
    '외부 처리 provider가 현재 비활성화되어 있습니다.': 'The external processing provider is turned off right now.',
    '안전한 처리를 위한 설정이 준비되지 않았습니다.': "The settings for safe processing aren't ready.",
    '다른 요청을 처리 중입니다. 잠시 후 다시 시도해 주세요.': 'Another request is in progress. Please try again in a moment.',
    '이번 시간의 추출 사용량을 모두 사용했습니다. 잠시 후 다시 시도해 주세요.':
      "You've used all extractions for this hour. Please try again in a moment.",
    '현재 전체 추출 사용량이 가득 찼습니다. 잠시 후 다시 시도해 주세요.':
      'Extraction is at full capacity right now. Please try again in a moment.',
    '정보 추출 기능이 잠시 중단되어 있습니다.': 'Extraction is paused for now.',
    '정보 추출 요청이 많습니다. 잠시 후 다시 시도해 주세요.':
      'There are many extraction requests. Please try again in a moment.',
    '로그인이 필요한 콘텐츠는 처리하지 않습니다.': "Content that requires login isn't processed.",
    '비공개 콘텐츠는 처리하지 않습니다.': "Private content isn't processed.",
    '삭제된 콘텐츠로 확인되었습니다.': 'This content has been deleted.',
    '지역 제한이 있는 콘텐츠는 처리하지 않습니다.': "Region-restricted content isn't processed.",
    '추가 인증이 필요한 콘텐츠는 우회하지 않습니다.': "Content that needs extra verification isn't bypassed.",
    '처리 정책상 지원하지 않는 콘텐츠입니다.': "This content isn't supported under the processing policy.",
    '승인된 획득 provider 버전을 사용할 수 없습니다.': "The approved fetch provider version isn't available.",
    '획득 provider 버전을 확인하지 못했습니다.': "Couldn't verify the fetch provider version.",
    '승인된 비용 상한을 보장할 수 없어 중단했습니다.': "Stopped because the approved cost limit couldn't be guaranteed.",
    '공개 caption 획득에 실패했습니다.': 'Fetching the public caption failed.',
    '획득 요청 상태를 확인하지 못해 중단했습니다.': "Stopped because the fetch request status couldn't be checked.",
    '공개 caption 획득 시간이 초과되었습니다.': 'Fetching the public caption timed out.',
    '획득 provider 요청 한도에 도달했습니다.': 'The fetch provider request limit was reached.',
    '공개 caption 결과가 비어 있습니다.': 'The public caption result is empty.',
    '요청한 게시물 하나에 정확히 대응하는 결과를 확인하지 못했습니다.':
      "Couldn't confirm a result that matches exactly the one requested post.",
    '획득 결과 형식을 안전하게 확인하지 못했습니다.': "Couldn't safely verify the format of the fetched result.",
    '요청한 URL과 획득 결과가 정확히 일치하지 않습니다.': "The fetched result doesn't exactly match the requested URL.",
    '외부 처리 응답이 안전한 크기 제한을 초과했습니다.': 'The external processing response is over the safe size limit.',
    'caption이 없어 장소 추출을 진행하지 않았습니다.': "There's no caption, so place extraction didn't run.",
    '외부 처리 자료 정리에 실패했습니다.': 'Cleanup of externally processed data failed.',
    '외부 처리 자료가 정리되었는지 확인하지 못했습니다.': "Couldn't confirm that externally processed data was cleaned up.",
    '모델 안전 정책에 따라 장소 추출을 중단했습니다.': "Place extraction was stopped under the model's safety policy.",
    '모델 응답을 안전한 장소 후보 형식으로 읽지 못했습니다.':
      "Couldn't read the model response as a safe place candidate format.",
    '모델 응답이 승인된 장소 후보 형식과 일치하지 않습니다.':
      "The model response doesn't match the approved place candidate format.",
    '모델 응답이 승인된 출력 상한에 도달했습니다.': 'The model response reached the approved output limit.',
    '장소 후보 추출 시간이 초과되었습니다.': 'Place candidate extraction timed out.',
    '장소 후보 추출 요청 한도에 도달했습니다.': 'The place candidate extraction request limit was reached.',
    '모델 응답을 안전하게 확인하지 못했습니다.': "Couldn't safely verify the model response.",
    'caption에서 정확한 근거를 확인하지 못한 값은 비워 두었습니다.':
      'Values without exact evidence in the caption were left empty.',
    'caption에서 근거 가능한 장소 후보를 찾지 못했습니다.': "Couldn't find place candidates with evidence in the caption.",
    '외부 처리 서비스에 일시적으로 연결할 수 없습니다.': "Can't connect to the external processing service right now.",
    '요청을 안전하게 완료하지 못했습니다.': "Couldn't safely complete the request.",
    '획득된 콘텐츠 유형을 확정하지 못했습니다.': "Couldn't determine the type of the fetched content.",
    '추가 진단 정보가 있습니다. 현재 상태와 허용된 동작만 따라 주세요.':
      'There is more diagnostic information. Follow only the current status and allowed actions.',
  },
  excluded: {
    '개발 전용 offline fixture': DEV_FIXTURE,
    '실제 API의 provider default-off 상태를 확인합니다.': DEV_FIXTURE,
    '실제 API': DEV_FIXTURE,
  },
};
