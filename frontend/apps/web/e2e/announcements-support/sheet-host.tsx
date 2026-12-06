import * as React from 'react';
import { createRoot } from 'react-dom/client';
import { ProductSheet } from '../../src/components/layout/product-sheet';
function Host() {
  const [outer, setOuter] = React.useState(false),
    [inner, setInner] = React.useState(false);
  React.useEffect(() => {
    Object.assign(window, { removeOuter: () => setOuter(false) });
    return () => {
      delete (window as typeof window & { removeOuter?: () => void }).removeOuter;
    };
  }, []);
  return (
    <React.StrictMode>
      <button id="sheet-origin" onClick={() => setOuter(true)}>
        첫 창 열기
      </button>
      {outer ? (
        <ProductSheet blockBackground label="첫 창" onClose={() => setOuter(false)}>
          <button onClick={() => setInner(true)}>중첩 열기</button>
          <textarea aria-label="첫 창 입력" />
          <button onClick={() => setOuter(false)}>첫 창 닫기</button>
        </ProductSheet>
      ) : null}
      {inner ? (
        <ProductSheet
          blockBackground={
            !(window as typeof window & { unisolatedInner?: boolean }).unisolatedInner
          }
          label="중첩 창"
          onClose={() => setInner(false)}
        >
          <select aria-label="중첩 선택">
            <option>첫 항목</option>
            <option>두 번째</option>
          </select>
          <textarea aria-label="중첩 입력" />
          <button onClick={() => setInner(false)}>중첩 닫기</button>
        </ProductSheet>
      ) : null}
    </React.StrictMode>
  );
}
createRoot(document.getElementById('host')!).render(<Host />);
