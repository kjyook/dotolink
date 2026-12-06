import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `auth`의 영어 표시 사전. 형식과 사용법은 `components/ui/localization/runtime.ts`를 따른다.
 * `{0:t}` 자리는 로그인 제공자 이름(`Apple`, `카카오`)이다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'auth',
  status: 'complete',
  entries: {
    // 로그인 제공자
    카카오: 'Kakao',

    // 로그인 화면
    'DotoLink 로그인': 'Dotolink login',
    'SNS에서 발견한 장소들을 도토링크로 수집하세요': 'Collect places you find on social media with Dotolink',
    'SNS에서 발견한 장소들을\n도토링크로 수집하세요': 'Collect places you find\non social media with Dotolink',
    '게시글 속 정보와 방문에 필요한\n정보를 알아서 채워줘요.':
      'We fill in details from the post\nand what you need for your visit.',
    '로그인하면 저장한 장소와 계정 설정을 이어서 사용할 수 있습니다.':
      'Log in to pick up your saved places and account settings.',
    '로그인 상태 확인을 마친 뒤 시작할 수 있어요.': 'You can start once the login status check is done.',
    'Apple로 계속하기': 'Continue with Apple',
    'Apple 인증 후 도토링크 가입 또는 로그인을 진행합니다.':
      'After Apple verification, you sign up for or log in to Dotolink.',
    '카카오로 시작하기': 'Start with Kakao',
    '카카오로 이동 중': 'Opening Kakao',
    '로그인 완료 중': 'Finishing login',
    '카카오톡 또는 브라우저에서 카카오 인증을 진행합니다.':
      'Kakao verification continues in KakaoTalk or your browser.',
    '처음이라면 로그인 후 가입을 이어서 진행해요.': 'New here? You can sign up right after logging in.',
    '{0}에서 인증을 마치면 앱으로 돌아와요.': "You'll return to the app after verifying with {0:t}.",
    '{0} 인증을 진행합니다.': 'Continuing with {0:t} verification.',
    '로그인을 완료하고 있습니다.': 'Finishing login.',
    '로그인을 완료하지 못했습니다. 다시 시도해 주세요.': "Couldn't finish logging in. Please try again.",
    '로그인 취소': 'Cancel login',
    '다시 로그인': 'Log in again',
    '브라우저로 로그인': 'Log in with browser',
    '잠시 후 재시도': 'Retry in a moment',

    // 로그인 화면의 예시 카드
    '테라스 카페': 'Terrace cafe',
    '초록이 머무는 곳': 'Where the green lingers',
    '골목 카페': 'Alley cafe',
    '골목에서 만난 여유': 'A quiet moment in the alley',
    '정원 카페': 'Garden cafe',
    '정원이 있는 오후': 'An afternoon in the garden',
    '게시글 링크를 공유하면': 'Share a post link',
    '내 장소에 차곡차곡': 'and your places stack up',

    // 약관 동의
    '약관 동의': 'Agree to terms',
    '이용약관 보기': 'View Terms of Service',
    '개인정보 처리방침 보기': 'View Privacy Policy',
    '이용약관과 개인정보 처리방침에 동의합니다.': 'I agree to the Terms of Service and Privacy Policy.',
    '처리 중': 'Processing',
    '동의하고 계속': 'Agree and continue',
    '가입 취소': 'Cancel sign-up',
    '변경된 약관 동의': 'Agree to updated terms',
    '로그인 상태는 유지됩니다. 현재 약관에 동의해야 계정 기능을 계속 사용할 수 있습니다.':
      'You stay logged in. Agree to the current terms to keep using account features.',
    '시작하기 전에 약관을 확인해 주세요': 'Review the terms before you start',
    '시작하기 전에\n약관을 확인해 주세요': 'Review the terms\nbefore you start',
    '{0} 인증이 완료됐어요.\n서비스 이용을 위한 약관을 확인해 주세요.':
      '{0:t} verification is complete.\nReview the terms to use the service.',
    '현재 Apple 가입을 완료할 수 없습니다. 가입을 취소하고 나중에 다시 시작해 주세요.':
      "Apple sign-up can't be completed right now. Cancel sign-up and start again later.",

    // 로그인 안내와 결과
    '{0} 로그인을 취소했습니다.': '{0:t} login was cancelled.',
    '가입 확인 시간이 만료되었습니다. {0} 로그인부터 다시 시작해 주세요.':
      'Sign-up confirmation timed out. Start again from {0:t} login.',
    '로그아웃했습니다.': 'Logged out.',
    '계정과 로그인 세션을 삭제했습니다.': 'Your account and login sessions were deleted.',
    'Apple 인증이 해제되었습니다. 다시 로그인해 주세요.': 'Apple authorization was revoked. Please log in again.',
    'Apple 인증이 해제되었습니다. 기기의 저장된 로그인 정보를 지운 뒤 다시 로그인해 주세요.':
      'Apple authorization was revoked. Clear the login info saved on this device, then log in again.',
    '도토링크 계정과 세션은 삭제됐습니다. Apple 설정에서 도토링크 연결을 직접 해제해 주세요.':
      'Your Dotolink account and sessions were deleted. Remove the Dotolink connection yourself in Apple settings.',
    '탈퇴 요청의 최종 결과를 확인하지 못했습니다. 이 기기의 로그인 정보는 정리했습니다. Apple 설정에서 연결 상태를 확인하고, 연결이 남아 있으면 직접 해제해 주세요.':
      "We couldn't confirm the final result of your deletion request. Login info on this device was cleared. Check the connection in Apple settings and remove it yourself if it's still there.",

    // 로그인 정보 정리
    '로그인 정보 삭제': 'Delete login info',
    '로그인을 마무리하지 못했어요': "Couldn't finish logging in",
    '로그인 정보 정리가 필요해요': 'Login info needs to be cleared',
    '로그인 정보를 정리한 뒤\n다시 시작할 수 있어요.': 'You can start again\nafter login info is cleared.',
    '이 기기의 로그인 정보를 정리하고\n다시 로그인해 주세요.': 'Clear the login info on this device\nand log in again.',
    '정리 재시도': 'Retry clearing',
    'Apple 로그인 정보 정리 다시 시도': 'Retry clearing Apple login info',
    '로그인을 다시 시작하거나\n취소할 수 있어요.': 'You can restart login\nor cancel it.',
    '이전 로그인이 남아 있어요': 'An earlier login is still open',

    // 로그인 오류
    '이 기기의 로그인 정보를 삭제한 뒤\n다시 로그인해 주세요.': 'Delete the login info on this device,\nthen log in again.',
    '다시 시도해 주세요. 계속 실패하면\n이 기기의 로그인 정보를 삭제해 주세요.':
      'Please try again. If it keeps failing,\ndelete the login info on this device.',
    '기기 잠금을 해제한 뒤\n다시 시도해 주세요.': 'Unlock your device\nand try again.',
    '로그인 정보를 저장하지 못했어요': "Couldn't save login info",
    '로그인 정보를 불러올 수 없어요': "Can't load login info",
    '요청이 많아 잠시 기다려야 해요.': 'Too many requests. Please wait a moment.',
    '로그인 결과를 확인하지 못했어요.\n로그인을 새로 시작해 주세요.':
      "Couldn't confirm the login result.\nStart logging in again.",
    '로그인 링크를 확인하지 못했어요.\n로그인을 다시 시작해 주세요.':
      "Couldn't verify the login link.\nStart logging in again.",
    '연결을 확인한 뒤 다시 시도해 주세요.': 'Check your connection and try again.',
    '로그인 상태를 확인하지 못했어요': "Couldn't check login status",
    '계정 상태를 확인해 주세요.': 'Check your account status.',
    '로그인 정보를 확인할 수 없어요.\n잠시 후 다시 접속해 주세요.': "Can't verify login info.\nPlease come back in a moment.",
    '이 계정으로 로그인할 수 없어요': "Can't log in with this account",
    '로그인을 완료하지 못했어요': "Couldn't finish logging in",

    // 계정 관리
    '내 계정, 안전하게': 'Your account, kept safe',
    '로그인 상태와 연결된 계정을 관리해요.': 'Manage your login and connected account.',
    'Apple 계정': 'Apple account',
    '카카오 계정': 'Kakao account',
    '{0}로 로그인했어요': 'Logged in with {0:t}',
    '{0} 로그인 및 계정 관리': '{0:t} login and account',
    '로그인 및 계정 관리 닫기': 'Close login and account',
    '로그인 관리': 'Login',
    '이 기기에서 로그아웃': 'Log out on this device',
    '지금 사용 중인 기기의 로그인만 종료해요.': 'Ends the login on this device only.',
    '모든 기기에서 로그아웃': 'Log out on all devices',
    '다른 기기를 포함해 모든 로그인을 종료해요.': 'Ends every login, including other devices.',
    '로그아웃해도 계정은 유지돼요.\n다시 로그인하면 서비스를 이용할 수 있어요.':
      'Logging out keeps your account.\nLog in again to use the service.',
    '모든 기기의 도토링크 로그인 세션을 종료하고 있습니다.': 'Ending Dotolink login sessions on all devices.',
    '이 기기의 도토링크 로그인 세션을 종료하고 있습니다.': 'Ending the Dotolink login session on this device.',
    '로그아웃 중': 'Logging out',
    '가입 완료 중': 'Finishing sign-up',
    '동의한 약관으로 가입과 로그인을 완료하고 있습니다.': 'Finishing sign-up and login with the terms you agreed to.',

    // 계정 삭제
    '계정 삭제': 'Delete account',
    '계정 탈퇴': 'Delete account',
    '계정 탈퇴 확인': 'Review account deletion',
    '계정 삭제 전, 내용을 먼저 확인해요.': 'Review the details before deleting your account.',
    '떠나기 전에,\n한 번 더 확인해 주세요': 'Before you go,\nplease check once more',
    '계정을 삭제하기 전, 아래 내용을 확인해 주세요.': 'Review the details below before deleting your account.',
    '계정과 로그인 세션이 삭제돼요': 'Your account and login sessions will be deleted',
    '탈퇴하면 도토링크 계정과\n모든 로그인 세션이 즉시 삭제돼요.':
      'Deleting removes your Dotolink account\nand all login sessions right away.',
    '계정 관리로 돌아가기': 'Back to account',
    '탈퇴 취소': 'Cancel deletion',
    '계정 상태 확인 중': 'Checking account status',
    '탈퇴 전 현재 로그인 계정을 다시 확인하고 있습니다.': 'Rechecking the logged-in account before deletion.',
    '탈퇴 처리 중': 'Deleting account',
    '로컬 계정과 로그인 세션을 삭제하고 있습니다.': 'Deleting the local account and login sessions.',
    '계정 삭제 처리 중': 'Deleting account',
    '계정 삭제 결과를 확인했습니다.': 'I have read the account deletion result.',
    '도토링크 계정과 세션은 삭제됐습니다. Apple 연결 해제는 최대 30일 동안 재시도합니다. 완료되지 않으면 Apple 설정에서 직접 연결을 해제해 주세요.':
      "Your Dotolink account and sessions were deleted. We'll keep retrying to remove the Apple connection for up to 30 days. If it doesn't finish, remove the connection yourself in Apple settings.",
    '도토링크 계정과 세션은 삭제됐습니다. 카카오 연결 해제는 서버에서 계속 처리합니다.':
      'Your Dotolink account and sessions were deleted. The server keeps working on removing the Kakao connection.',

    // 장소 정보 보강 상태. 장소 상세가 이 문구를 표시한다.
    '정보 보강 결과를 확인하지 못했어요.': "Couldn't check whether details were added.",
    '요청이 많아 지연되고 있어요. 자동으로 처리할게요': "It's delayed by high demand. We'll handle it automatically",
    '정보 보강 대기 중': 'Waiting to add details',
    '장소 정보는 준비됐고 사진을 가져오는 중': 'Place details are ready. Fetching photos',
    '일부 정보만 준비됐어요.': 'Only some details are ready.',
    '정보 보강 중': 'Adding details',
    '정보 보강 완료': 'Details added',
    '정보 보강이 접수되지 않았어요.': "The request to add details wasn't accepted.",
    '정보 보강 대기가 끝났어요.': 'The wait to add details has ended.',
    '정보 보강을 완료하지 못했어요.': "Couldn't finish adding details.",
    '정보 보강을 진행할 수 없어요.': "Details can't be added.",
    '정보 보강이 종료됐어요.': 'Adding details was stopped.',
  },
  excluded: {
    '{0} 계정': '자리 값이 `Apple`과 `카카오` 둘뿐이라 완성 문구를 entries에 적었다',
  },
};
