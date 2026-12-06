import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Pressable, StyleSheet } from 'react-native';
import { VillageBuildingSheet } from '../community-village';
import { COMMUNITY_BUILDING_SHEET as COPY } from './model/copy';
import type { CommunitySession, CommunitySnapshot } from './model/session';
import { translateText } from '../../components/ui/localization';

const EXIT_MS = 420;

export interface CommunityVillageEntryProps {
  readonly session: CommunitySession;
  readonly snapshot: CommunitySnapshot;
  readonly bottomOffset?: number;
}

/**
 * 마을회관 CTA sheet above the tab bar, with a transparent catcher over the scene while it is open so other targets are
 * ignored and an outside tap closes it. Same behavior as the playground sheet (Android Back, one announcement).
 */
export function CommunityVillageEntry({ session, snapshot, bottomOffset }: CommunityVillageEntryProps) {
  const [shown, setShown] = useState(snapshot.sheet);
  const [visible, setVisible] = useState(false);
  const opened = useRef(false);
  useEffect(() => {
    if (snapshot.sheet) {
      opened.current = true;
      setShown(true);
      AccessibilityInfo.announceForAccessibility(translateText(`${COPY.buildingLabel}, ${COPY.title}. ${COPY.ctaLabel} 버튼이 있어요`));
      const frame = requestAnimationFrame(() => setVisible(true));
      return () => cancelAnimationFrame(frame);
    }
    setVisible(false);
    const timer = setTimeout(() => setShown(false), EXIT_MS);
    return () => clearTimeout(timer);
  }, [snapshot.sheet]);
  if (!shown && !opened.current) return null;
  return (
    <>
      {snapshot.sheet ? (
        <Pressable accessible={false} style={StyleSheet.absoluteFill} onPress={() => session.closeSheet()} testID="community-sheet-scrim" />
      ) : null}
      <VillageBuildingSheet
        visible={visible && snapshot.sheet}
        buildingLabel={COPY.buildingLabel}
        title={COPY.title}
        description={COPY.description}
        ctaLabel={COPY.ctaLabel}
        onPress={() => session.openFromSheet()}
        onClose={() => session.closeSheet()}
        bottomOffset={bottomOffset}
        testID="community-building-sheet"
      />
    </>
  );
}
