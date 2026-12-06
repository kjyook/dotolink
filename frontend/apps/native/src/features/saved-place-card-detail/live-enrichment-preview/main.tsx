import {useState, type ReactNode} from 'react';
const {createRoot} = require('react-dom/client') as {createRoot(container: Element): {render(node: ReactNode): void}};
import {SafeAreaProvider} from 'react-native-safe-area-context';
import {PreviewDetail, type Bootstrap, type PreviewObservation} from './preview-detail';
declare global {interface Window {__PINPOP_LIVE_PREVIEW__?: PreviewObservation}}
const observe=(value: PreviewObservation | null)=>{if(value)window.__PINPOP_LIVE_PREVIEW__=value;else delete window.__PINPOP_LIVE_PREVIEW__;};

function Preview({boot}: {readonly boot: Bootstrap}) {
  const [index, setIndex] = useState(0), [mode, setMode] = useState('full'), [visible, setVisible] = useState(true);
  const card = boot.cards[index]!;
  return <SafeAreaProvider initialMetrics={{frame: {x: 0, y: 0, width: 390, height: 844}, insets: {top: 0, right: 0, bottom: 0, left: 0}}}>
    <div style={{display: 'flex', flexDirection: 'column', height: '100vh', background: 'white'}}>
      <div style={{position: 'relative', zIndex: 10000, flexShrink: 0, padding: 6, display: 'flex', gap: 4, flexWrap: 'wrap'}}>
        {boot.cards.map((value, i) => <button key={value.key} data-case={value.key} onClick={() => setIndex(i)}>{value.label}</button>)}
        <button data-mode="full" onClick={() => setMode('full')}>전체 상세</button>
        <button data-mode="sheet" onClick={() => setMode('sheet')}>지도 상세</button>
        <button data-sheet-visible={visible} onClick={() => setVisible(value => !value)}>지도 상세 열기/닫기</button>
      </div>
      <div style={{position: 'relative', display: 'flex', flex: 1, minHeight: 0}}><PreviewDetail onObservation={observe} key={card.cardId} boot={boot} card={card} mode={mode} visible={visible} /></div>
    </div>
  </SafeAreaProvider>;
}

const response = await fetch('/bootstrap', {cache: 'no-store', credentials: 'omit', redirect: 'error'});
if (!response.ok) throw new Error('Preview bootstrap unavailable');
// This no-store in-memory bootstrap carries only actual issued credentials and input locators.
// Enrichment facts, citations, status and image URLs always come from the existing requesters.
const boot = await response.json() as Bootstrap;
if (boot.mode !== undefined && !['private', 'shared'].includes(boot.mode)) throw new Error('Unknown preview mode');
if (boot.origin !== location.origin || !boot.cards.length || boot.cards.some(card => !/^[0-9a-f-]{36}$/.test(card.cardId))) throw new Error('Preview origin/locators rejected');
createRoot(document.getElementById('root')!).render(<Preview boot={boot} />);
