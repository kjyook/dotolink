import type { NativeAuthReturnRoutingDecision } from './post-login-tutorial-routing';

/** Share the router's accepted decision; this feature never interprets raw auth state. */
export function acceptNotificationEducationLogin(
  decision: NativeAuthReturnRoutingDecision,
  suppressed: boolean,
  education: { acceptLogin(): void },
): boolean {
  if (
    decision.kind === 'ignored' ||
    (decision.kind === 'return-from-auth' && decision.origin === 'NONE' && suppressed)
  )
    return false;
  education.acceptLogin();
  return true;
}
