import {Pressable, StyleSheet, Text, View} from 'react-native';
import {translateText} from '../../components/ui/localization';
import type {NaverDirectInformationView, NaverDirectText} from './naver-direct-presentation';
function EvidenceText({value}: {readonly value: NaverDirectText}) {
  return <View style={styles.item}><Text dataDetectorType="none" style={styles.text}>{value.text}</Text>
    {value.stale ? <Text style={styles.warning}>{translateText('오래된 정보일 수 있어요')}</Text> : null}
</View>;
}
export function NaverDirectInformation({value, expandedField = null, onToggleField, rowRef}: {
  readonly value: NaverDirectInformationView | null;
  readonly expandedField?: string | null;
  readonly onToggleField?: (field: string) => void;
  readonly rowRef?: (field: string, node: View | null) => void;
}) {
  if (value === null) return null;
  const practical = value.status === 'READY' || value.status === 'PARTIAL';
  return <View style={styles.section} testID="naver-direct-information">
    <Text accessibilityRole="header" style={styles.heading}>{translateText('방문 전에 확인해요')}</Text>
    {value.message ? <Text accessibilityLiveRegion="polite" style={styles.text}>{translateText(value.message)}</Text> : null}
    {practical ? <>
      {value.fields.map(field => {
        const expanded = expandedField === field.label;
        const collapsed = field.summary ?? {text: field.values.map(v => v.text).join(' · '), stale: field.values.some(v => v.stale), sources: []};
        return <View key={field.label} style={styles.item}>
          <Text accessibilityRole="header" style={styles.label}>{translateText(field.label)}</Text>
          {field.empty ? <Text style={styles.source}>{translateText(field.empty)}</Text> : null}
          {field.values.length ? <Pressable ref={node => rowRef?.(field.label, node)} accessibilityRole="button"
            accessibilityLabel={`${translateText(field.label)} ${translateText(expanded ? '접기' : '펼치기')}`} accessibilityState={{expanded}}
            onPress={() => onToggleField?.(field.label)}>
            <Text dataDetectorType="none" numberOfLines={expanded ? undefined : 1} ellipsizeMode="tail" style={styles.text}>{expanded ? translateText('상세 접기') : collapsed.text}</Text>
          </Pressable> : null}
          {expanded ? field.values.map((v, index) => <EvidenceText key={index} value={v} />) : null}
          {!expanded && collapsed.stale ? <Text style={styles.warning}>{translateText('오래된 정보일 수 있어요')}</Text> : null}
          {field.partial ? <Text style={styles.source}>{translateText('일부만 확인됐어요')}</Text> : null}
          {field.alternatives.length ? <Text style={styles.warning}>{translateText('출처마다 정보가 달라요')}</Text> : null}
          {expanded || field.values.length === 0 ? field.alternatives.map((v, index) => <EvidenceText key={`alternative:${index}`} value={v} />) : null}
        </View>;
      })}
      {value.description ? <><Text accessibilityRole="header" style={styles.label}>{translateText('장소 소개')}</Text><EvidenceText value={value.description} /></> : null}
      {value.keywords.length ? <><Text accessibilityRole="header" style={styles.label}>{translateText('장소 키워드')}</Text>{value.keywords.slice(0, 3).map((v, index) => <EvidenceText key={index} value={v} />)}</> : null}
      <Text style={styles.source}>
        {translateText(value.fields.some(field => field.label === '가격')
          ? '가격·주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.'
          : '주차·운영 정보는 달라질 수 있으니 방문 전에 확인해 주세요.')}
      </Text>
    </> : null}
  </View>;
}
const styles = StyleSheet.create({section: {padding: 20, gap: 12}, item: {gap: 4}, heading: {fontSize: 18, fontWeight: '700', color: '#20262d'},
  label: {fontSize: 15, fontWeight: '600', color: '#303943'}, text: {fontSize: 14, color: '#303943', lineHeight: 21},
  source: {fontSize: 12, color: '#66717e', lineHeight: 18}, warning: {fontSize: 12, color: '#91600d', lineHeight: 18}});
