import {useState} from 'react';
import {Pressable, StyleSheet, View} from 'react-native';
import {Text} from '../../components/ui';
import {DpIcon} from '../../components/ui/dp-icon';
import type {NativeInformationSource} from './native-detail-presentation';
import { translateText } from '../../components/ui/localization';
import { displaySourceLabel } from './display-content';

interface Props {readonly sources: readonly NativeInformationSource[]; readonly contextKey: string}

/** The keyed child unmounts on empty/context change; ordinary renders preserve its local disclosure. */
export function PlaceInformationSources({sources, contextKey}: Props) {
  if (sources.length === 0) return null;
  return <SourcesDisclosure key={contextKey} sources={sources} />;
}
function SourcesDisclosure({sources}: Omit<Props, 'contextKey'>) {
  const [expanded, setExpanded] = useState(false);
  return <View style={styles.section} testID="place-information-sources">
    <Pressable accessibilityRole="button" accessibilityLabel={translateText(expanded ? '정보 출처 접기' : '정보 출처 펼치기')}
      accessibilityState={{expanded}} onPress={() => setExpanded(value => !value)} style={styles.header}>
      <Text style={styles.title}>정보 출처</Text>
      <View accessible={false} accessibilityElementsHidden importantForAccessibility="no-hide-descendants"
        style={{transform: [{rotate: expanded ? '-90deg' : '90deg'}]}}>
        <DpIcon name="chevron" size={20} />
      </View>
    </Pressable>
    {expanded ? <View style={styles.list}>{sources.map(source => <View key={source.id} style={styles.row}>
      <Text style={styles.label} translate={false}>{displaySourceLabel(source.label)}</Text>
      <Text style={styles.detail}>{source.domain}</Text>
      {source.items.length ? <Text style={styles.detail} translate={false}>{translateText('참고 항목: ')}{source.items.map(translateText).join(' · ')}</Text> : null}
      {source.checkedOn ? <Text style={styles.detail}>최근 확인일: {source.checkedOn}</Text> : null}
    </View>)}</View> : null}
  </View>;
}
const styles = StyleSheet.create({section: {paddingHorizontal: 20, paddingBottom: 20},
  header: {minHeight: 44, flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between'},
  title: {fontSize: 15, fontWeight: '600', color: '#303943'},
  list: {gap: 12, paddingTop: 8}, row: {gap: 3}, label: {fontSize: 13, fontWeight: '600', color: '#303943'},
  detail: {fontSize: 12, lineHeight: 18, color: '#66717e'}});
