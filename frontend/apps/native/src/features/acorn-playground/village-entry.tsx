import { useEffect, useRef, useState } from 'react';
import { AccessibilityInfo, Pressable, StyleSheet } from 'react-native';
import { VillageBuildingSheet } from '../community-village';
import { BUILDING_SHEET_COPY } from './model/copy';
import type { BuildingSheet, PlaygroundSession, PlaygroundSnapshot } from './model/session';
import { translateText } from '../../components/ui/localization';

const EXIT_MS = 420;

/**
 * Village entry: the building CTA sheet above the tab bar and a transparent catcher over the
 * scene while it is open, so other targets are ignored and an outside tap closes the sheet.
 * Mounted from the first open; it stays briefly after close so the sheet can slide away.
 */
export interface PlaygroundVillageEntryProps {
  readonly session: PlaygroundSession;
  readonly snapshot: PlaygroundSnapshot;
  readonly bottomOffset?: number;
}

export function PlaygroundVillageEntry({ session, snapshot, bottomOffset }: PlaygroundVillageEntryProps) {
  const [shown, setShown] = useState<BuildingSheet | null>(snapshot.sheet);
  const [visible, setVisible] = useState(false);
  const last = useRef<BuildingSheet | null>(snapshot.sheet);
  useEffect(() => {
    if (snapshot.sheet) {
      last.current = snapshot.sheet;
      setShown(snapshot.sheet);
      const copy = BUILDING_SHEET_COPY[snapshot.sheet];
      AccessibilityInfo.announceForAccessibility(translateText(`${copy.buildingLabel}, ${copy.title}. ${copy.ctaLabel} 버튼이 있어요`));
      const frame = requestAnimationFrame(() => setVisible(true));
      return () => cancelAnimationFrame(frame);
    }
    setVisible(false);
    const timer = setTimeout(() => setShown(null), EXIT_MS);
    return () => clearTimeout(timer);
  }, [snapshot.sheet]);
  const sheet = shown ?? last.current;
  if (!sheet) return null;
  const copy = BUILDING_SHEET_COPY[sheet];
  return (
    <>
      {snapshot.sheet ? (
        <Pressable
          accessible={false}
          style={StyleSheet.absoluteFill}
          onPress={() => session.closeSheet()}
          testID="playground-sheet-scrim"
        />
      ) : null}
      <VillageBuildingSheet
        visible={visible && snapshot.sheet !== null}
        buildingLabel={copy.buildingLabel}
        title={copy.title}
        description={copy.description}
        ctaLabel={copy.ctaLabel}
        onPress={() => session.openFromSheet()}
        onClose={() => session.closeSheet()}
        bottomOffset={bottomOffset}
      />
    </>
  );
}
