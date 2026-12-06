import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Pressable, StyleSheet } from 'react-native';
import { VillageBuildingSheet } from './building-sheet/building-sheet';
import { VILLAGE_LINK_COPY, type VillageLink } from './model/links';
import { translateText } from '../../components/ui/localization';

const EXIT_MS = 420;

export interface VillageLinkEntryProps {
  /** Open sheet, or null when closed. */
  readonly link: VillageLink | null;
  readonly onOpen: (link: VillageLink) => void;
  readonly onClose: () => void;
  readonly bottomOffset?: number;
}

/**
 * 공지사항·꾸미기상점 building sheet above the tab bar, with a transparent catcher over the scene while
 * it is open. Same behavior as the board and playground sheets (outside tap, Android Back, one announcement).
 */
export function VillageLinkEntry({ link, onOpen, onClose, bottomOffset }: VillageLinkEntryProps) {
  const [shown, setShown] = useState<VillageLink | null>(link);
  const [visible, setVisible] = useState(false);
  const last = useRef<VillageLink | null>(link);
  useEffect(() => {
    if (link) {
      last.current = link;
      setShown(link);
      const copy = VILLAGE_LINK_COPY[link];
      AccessibilityInfo.announceForAccessibility(translateText(`${copy.buildingLabel}, ${copy.title}. ${copy.ctaLabel} 버튼이 있어요`));
      const frame = requestAnimationFrame(() => setVisible(true));
      return () => cancelAnimationFrame(frame);
    }
    setVisible(false);
    const timer = setTimeout(() => setShown(null), EXIT_MS);
    return () => clearTimeout(timer);
  }, [link]);
  const sheet = shown ?? last.current;
  if (!sheet) return null;
  const copy = VILLAGE_LINK_COPY[sheet];
  return (
    <>
      {link ? (
        <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={onClose} testID="village-link-sheet-scrim" />
      ) : null}
      <VillageBuildingSheet
        visible={visible && link !== null}
        buildingLabel={copy.buildingLabel}
        title={copy.title}
        description={copy.description}
        ctaLabel={copy.ctaLabel}
        onPress={() => onOpen(sheet)}
        onClose={onClose}
        bottomOffset={bottomOffset}
        testID={`village-${sheet}-sheet`}
      />
    </>
  );
}
