import {describe, expect, it} from 'vitest';
import {informationListLines} from './information-list';

describe('native information display lines', () => {
  it('splits complete menu lists without splitting parenthesized options or dropping later entries', () => {
    expect(informationListLines(['수제쿠키, 라떼(따뜻한, 차가운), 이슬(수국잎), 티라미수']))
      .toEqual(['수제쿠키', '라떼(따뜻한, 차가운)', '이슬(수국잎)', '티라미수']);
  });
  it('keeps thousands separators and ranges intact while separating menu prices', () => {
    expect(informationListLines(['커피 7,000원, 케이크 9,000~10,000원; 1인 10,000원\n주말 가격 별도']))
      .toEqual(['커피 7,000원', '케이크 9,000~10,000원', '1인 10,000원', '주말 가격 별도']);
  });
  it('preserves an unstructured description and removes only empty separators', () => {
    expect(informationListLines([' , ', '가격은 매장에 문의해 주세요.']))
      .toEqual(['가격은 매장에 문의해 주세요.']);
  });
});
