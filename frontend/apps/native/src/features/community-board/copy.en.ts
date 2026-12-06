import { plural, type EnglishCopy } from '../../components/ui/localization';

/**
 * `community-board`(동네 게시판)의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다. 글·댓글·닉네임·장소 이름은 콘텐츠라 여기 없다.
 */
const places = (count: string) => `${count} ${plural(count, 'place', 'places')}`;
const TOPIC_SLOT = '자리 값이 주제 이름뿐이라 완성 문구를 entries에 적었다';

export const englishCopy: EnglishCopy = {
  owner: 'community-board',
  status: 'complete',
  entries: {
    // 마을회관 안내
    '동네 게시판': 'Neighborhood board',
    '내가 저장한 장소를 이웃과 나누고 구경해요.': 'Share your saved places with neighbors and see theirs.',
    '게시판 들어가기': 'Enter the board',

    // 주제와 신고 사유
    놀거리: 'Things to do',
    자유: 'Free talk',
    '스팸·광고': 'Spam or ads',
    '욕설·비하': 'Abuse or insults',
    '음란·선정적인 내용': 'Sexual content',
    '개인정보 노출': 'Personal information',
    '사실과 다른 정보': 'False information',

    // 공유할 수 없는 장소
    '직접 등록한 장소 등은 공유할 수 없어요': "Places you added manually can't be shared",
    '공유할 수 없는 장소예요': "This place can't be shared",
    '지금은 공유할 수 없는 장소예요': "This place can't be shared right now",
    '볼 수 없는 장소': 'Unavailable place',

    // 안내(toast)
    '커뮤니티를 준비 중이에요': 'Community is getting ready',
    '커뮤니티에 올렸어요': 'Posted to Community',
    '장소 이야기를 올렸어요': 'Place story posted',
    '조금 뒤에 다시 올릴 수 있어요': 'You can post again a little later',
    '장소 이야기는 1분에 1개, 하루 20개까지 올릴 수 있어요.': 'You can post 1 place story a minute, up to 20 a day.',
    '글을 고쳤어요': 'Post updated',
    '글을 지웠어요': 'Post deleted',
    '내 보관함에 담았어요': 'Added to Saved',
    '이미 보관함에 있는 장소예요': 'This place is already in Saved',
    '보관함 보기': 'View Saved',
    '결과를 확인하지 못했어요. 다시 눌러 주세요': "Couldn't confirm the result. Tap again",
    '다른 곳에서 글이 바뀌었어요. 최신 내용으로 다시 불러왔어요': 'The post was changed elsewhere. Reloaded the latest version',
    '조금 뒤에 다시 쓸 수 있어요': 'You can write again a little later',
    '댓글은 10초에 1개, 하루 200개까지 쓸 수 있어요.': 'You can write 1 comment every 10 seconds, up to 200 a day.',
    '댓글을 고쳤어요': 'Comment updated',
    '댓글을 지웠어요': 'Comment deleted',
    '다른 곳에서 댓글이 바뀌었어요. 최신 댓글을 다시 불러왔어요': 'The comment was changed elsewhere. Reloaded the latest comments',
    '신고했어요. 운영자가 확인할게요': 'Reported. A moderator will check it',
    '신고는 하루 30건까지 할 수 있어요': 'You can report up to 30 times a day',
    '차단을 해제했어요': 'Unblocked',
    '{0}님을 차단했어요': 'Blocked {0}',

    // 오류 안내
    '조금 천천히 올려 주세요. 잠시 후 다시 시도해 주세요': 'Please slow down. Try again shortly',
    '공유할 수 없는 장소가 있어요. 장소를 다시 골라 주세요': "Some places can't be shared. Choose the places again",
    '지금은 볼 수 없는 장소예요': "This place can't be viewed right now",
    '검토 중인 글이라 지금은 할 수 없어요': "This post is under review, so you can't do that now",
    '글을 찾을 수 없어요': 'Post not found',
    '장소를 찾을 수 없어요': 'Place not found',
    '글이 너무 길어요': 'The post is too long',
    '입력한 내용을 다시 확인해 주세요': 'Check what you entered again',
    '댓글을 찾을 수 없어요': 'Comment not found',
    '내 글이나 댓글에는 할 수 없어요': "You can't do this on your own post or comment",
    '최대 500명까지 차단할 수 있어요': 'You can block up to 500 people',
    '이미 차단을 해제한 이웃이에요': 'This neighbor is already unblocked',

    // 시간과 개수
    '방금 전': 'Just now',
    '{0:n}일 전': ([days = '']) => `${days} ${plural(days, 'day', 'days')} ago`,
    '{0:n}만': ([value = '']) => (Number(value) >= 100 ? `${Math.round(Number(value)) / 100}M` : `${Math.round(Number(value) * 10)}K`),

    // 카드 공유
    '이 카드를 커뮤니티에 공유할까요?': 'Share this card to Community?',
    '동네 게시판에 장소 이야기로 올라가요.': 'It goes up on the neighborhood board as a place story.',
    '내 메모·태그와 원본 링크는 공유되지 않아요': "Your notes, tags and the original link aren't shared",
    '글 쓰러 가기': 'Go write',

    // 게시판 홈
    '게시판 메뉴': 'Board menu',
    글쓰기: 'Write',
    '이웃 다람쥐들이 다녀온 장소 이야기': 'Stories of places your squirrel neighbors visited',
    '새로 올라온 이야기': 'New stories',
    '동네 게시판을 준비 중이에요': 'The neighborhood board is getting ready',
    '조금만 기다려 주세요. 준비가 끝나면 마을회관에서 바로 들어올 수 있어요.': "Please wait a little. Once it's ready, you can come in from the village hall.",
    '게시판을 불러오지 못했어요': "Couldn't load the board",
    '연결이 잠시 불안정해요. 잠시 후 다시 시도해 주세요.': 'The connection is unstable. Try again shortly.',
    '아직 올라온 이야기가 없어요': 'No stories yet',
    '아직 맛집 이야기가 없어요': 'No food stories yet',
    '아직 카페 이야기가 없어요': 'No cafe stories yet',
    '아직 놀거리 이야기가 없어요': 'No things-to-do stories yet',
    '아직 자유 이야기가 없어요': 'No free-talk stories yet',
    '내가 다녀온 장소를 처음으로 나눠 보세요.': 'Be the first to share a place you visited.',
    '동네 이야기를 처음으로 나눠 보세요.': 'Be the first to share a neighborhood story.',
    '내가 다녀온 맛집을 처음으로 나눠 보세요.': 'Be the first to share a restaurant you visited.',
    '내가 다녀온 카페를 처음으로 나눠 보세요.': 'Be the first to share a cafe you visited.',
    '내가 다녀온 놀거리를 처음으로 나눠 보세요.': 'Be the first to share something fun you did.',
    '첫 이야기 쓰기': 'Write the first story',
    '이번 주 BEST 장소': "This week's BEST places",
    '공감 많이 받은 글': 'Most liked posts',
    '이번 주 1위': 'No. 1 this week',
    '이번 주 2위': 'No. 2 this week',
    '이번 주 3위': 'No. 3 this week',
    '장소 정보를 볼 수 없어요': "Place information isn't available",
    // 카드의 VoiceOver label에서 주제 이름 뒤, 글 제목 앞에 붙는 조각
    이야기: 'story',
    '가보고 싶어요': 'Want to go',
    '가보고 싶어요 {0:n}': 'Want to go {0}',
    '가보고 싶어요 {0:n}개': 'Want to go: {0}',

    // 글과 댓글
    '내 글': 'my post',
    '공감 {0:n}개, 댓글 {1:n}개': ([likes = '', comments = '']) =>
      `${likes} ${plural(likes, 'like', 'likes')}, ${comments} ${plural(comments, 'comment', 'comments')}`,
    보관됨: 'Saved',
    '내 보관함에 담기': 'Add to Saved',
    보관: 'Save',
    '내 글 메뉴': 'My post menu',
    '이웃 글 메뉴': "Neighbor's post menu",
    '글을 불러오지 못했어요': "Couldn't load the post",
    수정하기: 'Edit',
    삭제하기: 'Delete',
    신고하기: 'Report',
    '이 이웃 차단하기': 'Block this neighbor',
    수정: 'Edit',
    '신고가 접수돼 검토 중이에요. 확인이 끝날 때까지 다른 이웃에게는 보이지 않아요.': "This was reported and is under review. Other neighbors can't see it until the check is done.",
    '댓글 {0:n}': 'Comments {0}',
    '댓글을 불러오지 못했어요': "Couldn't load comments",
    '아직 댓글이 없어요': 'No comments yet',
    '장소 이야기를 삭제할까요?': 'Delete this place story?',
    '삭제하면 댓글과 공감도 함께 사라지고 되돌릴 수 없어요.': "Its comments and likes are deleted too, and this can't be undone.",
    '댓글을 삭제할까요?': 'Delete this comment?',
    '삭제한 댓글은 되돌릴 수 없어요.': "A deleted comment can't be restored.",
    '{0}님을 차단할까요?': 'Block {0}?',
    '이 이웃의 장소 이야기와 댓글이 내 화면에서 보이지 않아요. 상대에게는 알리지 않아요.': "You won't see this neighbor's place stories and comments. They aren't told.",
    차단하기: 'Block',
    '장소 정보 제공이 끝났거나 더 이상 공개하지 않는 장소예요.': 'Information for this place has ended or the place is no longer public.',
    공감: 'Like',
    '공감 {0:n}': 'Like {0}',
    '내 댓글 메뉴': 'My comment menu',
    '댓글 신고·차단 메뉴': 'Report or block menu for the comment',
    작성자: 'Author',
    '검토 중인 댓글이에요. 나에게만 보여요.': 'This comment is under review. Only you can see it.',

    // 댓글 입력
    '댓글 수정 중': 'Editing comment',
    '댓글 수정 취소': 'Cancel comment edit',
    '따뜻한 댓글을 남겨 주세요': 'Leave a kind comment',
    '댓글 수정': 'Edit comment',
    '댓글 입력': 'Write a comment',
    '댓글 수정 등록': 'Submit comment edit',
    '댓글 등록': 'Submit comment',
    등록: 'Post',

    // 글쓰기
    '장소 이름·카테고리·지역·대표 사진만 보여요. 내 메모와 원본 링크는 공유되지 않아요.': "Only the place name, category, area and main photo are shown. Your notes and the original link aren't shared.",
    '장소 이야기 수정': 'Edit place story',
    '장소 이야기 쓰기': 'Write a place story',
    저장: 'Save',
    올리기: 'Post',
    '올리는 중': 'Posting',
    '어떤 이야기인가요?': 'What kind of story is it?',
    '공유할 장소': 'Places to share',
    '공유할 장소(선택)': 'Places to share (optional)',
    '보관함에서 장소 담기': 'Add places from Saved',
    '장소는 바꿀 수 없어요. 바꾸려면 삭제한 뒤 새로 올려 주세요.': "Places can't be changed. To change them, delete this and post again.",
    '보관함에서 장소 더 담기': 'Add more places from Saved',
    '이웃에게 들려주고 싶은 이야기를 적어 주세요.\n첫 줄은 카드에서 굵게 보여요.': 'Write what you want to tell your neighbors.\nThe first line shows in bold on the card.',
    '이야기 본문. 첫 줄은 카드에서 굵게 보여요': 'Story text. The first line shows in bold on the card',
    '작성을 그만둘까요?': 'Stop writing?',
    '쓰던 내용은 저장되지 않아요.': "What you wrote won't be saved.",
    그만두기: 'Stop',
    '내 보관함에서 고르기': 'Choose from Saved',
    '최근 저장한 순서예요. 공개 장소만 공유할 수 있어요.': 'Most recently saved first. Only public places can be shared.',
    '보관한 장소가 없어요': 'No saved places',
    '{0:n}곳 담기': ([count = '']) => `Add ${places(count)}`,
    '장소를 골라 주세요': 'Choose places',
    '이미 담음': 'already added',
    빼기: 'Remove',

    // 차단한 이웃
    '차단한 이웃': 'Blocked neighbors',
    '차단한 이웃의 글과 댓글은 동네 게시판에서 보이지 않아요. 최대 500명까지 차단할 수 있어요.': "Posts and comments from blocked neighbors don't appear on the neighborhood board. You can block up to 500 people.",
    '목록을 불러오지 못했어요': "Couldn't load the list",
    '차단한 이웃이 없어요': 'No blocked neighbors',
    '차단 해제': 'Unblock',

    // 신고
    '신고 사유를 골라 주세요': 'Choose a reason for the report',
    '서로 다른 이웃 3명이 신고하면 바로 가려지고 운영자가 확인해요.': 'If 3 different neighbors report it, it is hidden right away and a moderator checks it.',
  },
  excluded: {
    '아직 {0} 이야기가 없어요': TOPIC_SLOT,
    '내가 다녀온 {0} 처음으로 나눠 보세요.': TOPIC_SLOT,
    '맛집을': '`내가 다녀온 … 처음으로 나눠 보세요.`에 끼우는 조각이다. 완성 문구를 entries에 적었다',
    '카페를': '`내가 다녀온 … 처음으로 나눠 보세요.`에 끼우는 조각이다. 완성 문구를 entries에 적었다',
    '놀거리를': '`내가 다녀온 … 처음으로 나눠 보세요.`에 끼우는 조각이다. 완성 문구를 entries에 적었다',
  },
};
