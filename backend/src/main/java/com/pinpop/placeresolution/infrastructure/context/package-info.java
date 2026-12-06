/**
 * Adapter-side pieces of the collection-context stage: the tracked prompt profile materials, the
 * strict reader for model output, and the evidence validation that turns that output into the
 * outbound port's values. Nothing here speaks a provider protocol or reaches another feature; the
 * composition root binds these pieces to whichever capability runs the profile.
 */
package com.pinpop.placeresolution.infrastructure.context;
