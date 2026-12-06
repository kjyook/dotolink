export interface AnnouncementEntryInput {
  readonly owner: number | null;
  readonly ready: boolean;
  readonly acceptedLogin: number;
}
interface EntryState {
  readonly owner: number | null;
  readonly entry: string | null;
  readonly generation: number;
  readonly acceptedLogin: number;
  readonly absorbedLogin: boolean;
}
const initial: EntryState = { owner: null, entry: null, generation: 0, acceptedLogin: 0, absorbedLogin: false };
function advance(state: EntryState, input: AnnouncementEntryInput): EntryState {
  let next = state.owner === input.owner ? state : { ...state, owner: input.owner, entry: null, absorbedLogin: false };
  if (input.owner === null) return { ...next, acceptedLogin: input.acceptedLogin };
  if (!input.ready) return next; // Refresh and policy waits do not create or replace entries.
  const login = input.acceptedLogin > next.acceptedLogin;
  if (next.entry === null || login && next.absorbedLogin) {
    const generation = next.generation + 1;
    next = { ...next, entry: `announcement-entry-${generation}`, generation };
  }
  return { ...next, acceptedLogin: input.acceptedLogin, absorbedLogin: next.absorbedLogin || login };
}
/** Only cold readiness and router-accepted login revisions create entries. */
export function createAnnouncementEntryCoordinator() {
  let committed = initial;
  return {
    preview: (input: AnnouncementEntryInput) => advance(committed, input).entry,
    commit(input: AnnouncementEntryInput) { committed = advance(committed, input); },
    seal(entry: string) {
      if (committed.entry === entry) committed = { ...committed, absorbedLogin: true };
    },
  };
}
export type AnnouncementEntryCoordinator = ReturnType<typeof createAnnouncementEntryCoordinator>;
