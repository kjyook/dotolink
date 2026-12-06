/**
 * acorn-v1 owner-private wire contract. No transport, storage, clock, bootstrap or enablement.
 * Byte parsers share W1's strict 8 KiB UTF-8/duplicate-key decoder. Responses fail closed;
 * they never repair unknown selections with a default or initiate a cleanup PUT.
 *
 * A terminal response (including receipt replay) resolves the frozen request only. Its home
 * is the original snapshot: fetch current home before updating a live private cache. A failed
 * follow-up GET cannot undo a committed purchase. Explicit retry after timeout/nonterminal
 * failure reuses the same ID/body; a corrected terminal rejection starts a new request.
 * Process restart first reloads home; there is no persistent offline queue.
 *
 * W3 owns strict HTTP decode, authenticated ownership, locking and customization persistence.
 * W4 owns atomic inventory/ledger/receipt effects and activity/quest transactions. W5 owns
 * request epochs, UI availability and purchase -> draft equip -> explicit Save composition.
 */
export * from './policy';
export * from './requests';
export * from './responses';
export * from './errors';
export * from './historical';
