import type { EnglishCopy } from '../../components/ui/localization';

/**
 * `community-village`(도토리 마을 화면)의 영어 표시 사전. 형식과 사용법은
 * `components/ui/localization/runtime.ts`를 따른다. 간판 문구(`커뮤니티`, `미니게임`, `공지사항`, `랭킹`,
 * `꾸미기상점`)는 화면이 옮겨서 Skia로 그린다. `공지사항`은 공용 사전의 용어를 쓴다.
 */
export const englishCopy: EnglishCopy = {
  owner: 'community-village',
  status: 'complete',
  entries: {
    '도토리 마을': 'Acorn village',
    // 간판
    커뮤니티: 'Community',
    미니게임: 'Mini games',
    랭킹: 'Rankings',
    꾸미기상점: 'Decor shop',
    // 눌러 볼 수 있는 곳의 이름
    덤불: 'Bush',
    '깃발 줄': 'Bunting',
    분수: 'Fountain',
    우체통: 'Mailbox',
    가로등: 'Street lamp',
    개울: 'Stream',
    // 눌렀을 때의 VoiceOver 안내
    '다람쥐가 고개를 내밀었어요': 'A squirrel peeked out',
    '깃발이 펄럭여요': 'The flags are fluttering',
    '분수가 퐁 튀어요': 'The fountain splashes',
    '편지가 날아가요': 'A letter flies off',
    '가로등이 환해져요': 'The street lamp lights up',
    '개울에서 물고기가 뛰어요': 'A fish jumps in the stream',
    '마을회관 건물이 빛나요': 'The village hall glows',
    '공지사항 건물이 빛나요': 'The announcements building glows',
    '랭킹 건물이 빛나요': 'The rankings building glows',
    '놀이터 건물이 빛나요': 'The Playground glows',
    '꾸미기상점 건물이 빛나요': 'The decor shop glows',
    // 공지사항·꾸미기상점 시트
    '도토리 마을 소식': 'Acorn village news',
    '도토리 상점': 'Acorn shop',
    '새 기능과 운영 소식을 확인해요.': 'Check new features and service news.',
    '공지사항 보기': 'View announcements',
    '모은 도토리로 마이룸 소품과 옷을 사요.': 'Spend your acorns on My Room items and outfits.',
    '상점 구경하기': 'Browse the shop',
    '명예의 전당 건물이 빛나요': 'The hall of fame glows',
  },
  excluded: {
    '{0} 건물이 빛나요': '자리 값이 건물 여섯 곳의 이름뿐이라 완성 문구를 entries에 적었다',
  },
};
