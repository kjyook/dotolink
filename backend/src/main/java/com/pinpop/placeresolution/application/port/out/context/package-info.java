/**
 * Outbound contract for reading place-collection context out of one caption. The values here are
 * provider-neutral and framework-independent: the caption evidence a model returned, the stage
 * outcome it projects to, and the sanitized counts telemetry and the response root are allowed to
 * see. Prompt profiles, JSON handling and any provider protocol belong to adapter packages.
 */
package com.pinpop.placeresolution.application.port.out.context;
