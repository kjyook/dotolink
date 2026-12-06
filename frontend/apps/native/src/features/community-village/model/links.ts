import { ANNOUNCEMENTS_BUILDING_INDEX, SHOP_BUILDING_INDEX } from './targets';

/** Existing app pages a village building sheet leads to. */
export type VillageLink = 'announcements' | 'shop';

/** Sheet copy for the buildings whose CTA opens an existing page (Native constants). */
export const VILLAGE_LINK_COPY: Readonly<
  Record<VillageLink, Readonly<{ buildingLabel: string; title: string; description: string; ctaLabel: string }>>
> = {
  announcements: {
    buildingLabel: '공지사항',
    title: '도토리 마을 소식',
    description: '새 기능과 운영 소식을 확인해요.',
    ctaLabel: '공지사항 보기',
  },
  shop: {
    buildingLabel: '꾸미기상점',
    title: '도토리 상점',
    description: '모은 도토리로 마이룸 소품과 옷을 사요.',
    ctaLabel: '상점 구경하기',
  },
};

/** 공지사항 building → announcements, 꾸미기상점 building → the My Home shop; others have no link. */
export function villageLinkForBuilding(index: number): VillageLink | null {
  if (index === ANNOUNCEMENTS_BUILDING_INDEX) return 'announcements';
  if (index === SHOP_BUILDING_INDEX) return 'shop';
  return null;
}
