import { describe, expect, it, vi } from 'vitest';

import { restoreProductSheetFocus } from './product-sheet';

describe('ProductSheet focus restoration', () => {
  it('restores a connected origin only when the owning flow accepts the close', () => {
    const origin = { focus: vi.fn(), isConnected: true };

    restoreProductSheetFocus(origin, false);
    expect(origin.focus).not.toHaveBeenCalled();

    restoreProductSheetFocus(origin, true);
    expect(origin.focus).toHaveBeenCalledOnce();
  });

  it('does not focus a detached origin even after an accepted close', () => {
    const origin = { focus: vi.fn(), isConnected: false };

    restoreProductSheetFocus(origin, true);

    expect(origin.focus).not.toHaveBeenCalled();
  });
});
