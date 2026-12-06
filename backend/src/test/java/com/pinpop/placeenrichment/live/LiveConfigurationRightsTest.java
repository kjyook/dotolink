package com.pinpop.placeenrichment.live;

import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeidentity.application.port.in.PlaceRightsProfile;
import java.time.Instant;
import java.util.EnumSet;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.*;

class LiveConfigurationRightsTest {
 private static final String PREFIX="pinpop.placeresolution.naver.rights.NAVER_LOCAL.";
 private static final PlaceRightsProfile PROFILE=new PlaceRightsProfile(NeutralPlaceContracts.Source.NAVER_LOCAL,
  "finite-metadata-probe","probe-account","probe-app","local-test-only","a".repeat(64),
  EnumSet.allOf(NeutralPlaceContracts.Capability.class),NeutralPlaceContracts.PROJECTION_FIELDS.stream().sorted().toList(),
  Instant.parse("2026-10-19T00:00:00Z"),Instant.parse("2026-10-26T15:00:00Z"),Instant.parse("2026-11-18T00:00:00Z"),
  "delete-owned-test-output",false,false);
 private static MockEnvironment metadata() {
  var environment=new MockEnvironment();
  environment.setProperty(PREFIX+"account",PROFILE.accountBinding());environment.setProperty(PREFIX+"app",PROFILE.appBinding());
  String profile=PREFIX+"profile.";
  environment.setProperty(profile+"source",PROFILE.source().name());environment.setProperty(profile+"id",PROFILE.id());
  environment.setProperty(profile+"account-binding",PROFILE.accountBinding());environment.setProperty(profile+"app-binding",PROFILE.appBinding());
  environment.setProperty(profile+"evidence-reference",PROFILE.evidenceReference());environment.setProperty(profile+"evidence-digest",PROFILE.evidenceDigest());
  environment.setProperty(profile+"capabilities",PROFILE.capabilities().stream().map(Enum::name).sorted().collect(Collectors.joining(",")));
  environment.setProperty(profile+"field-allowlist",String.join(",",PROFILE.fieldAllowlist()));
  environment.setProperty(profile+"valid-from",PROFILE.validFrom().toString());environment.setProperty(profile+"valid-until",PROFILE.validUntil().toString());
  environment.setProperty(profile+"retention-deadline",PROFILE.retentionDeadline().toString());environment.setProperty(profile+"deletion-obligation",PROFILE.deletionObligation());
  environment.setProperty(profile+"model-input","false");environment.setProperty(profile+"raw-persistence","false");
  return environment;
 }
 @Test void bindsExistingFiniteMetadataWithoutChangingItsAuthorityOrDigest() {
  var bound=LiveConfiguration.bindFiniteBaseRights(metadata());
  assertThat(bound).containsOnlyKeys(NeutralPlaceContracts.Source.NAVER_LOCAL);
  var configuration=bound.get(NeutralPlaceContracts.Source.NAVER_LOCAL);
  assertThat(configuration.profile()).isEqualTo(PROFILE);
  assertThat(configuration.profile().revisionDigest()).isEqualTo(PROFILE.revisionDigest());
  assertThat(configuration.account()).isEqualTo(PROFILE.accountBinding());assertThat(configuration.app()).isEqualTo(PROFILE.appBinding());
  assertThat(configuration.toString()).doesNotContain(PROFILE.id(),PROFILE.accountBinding(),PROFILE.appBinding());
 }
 @Test void doesNotTreatFixedPolicyEpochMarkersAsFiniteProfileMetadata() {
  var environment=metadata();environment.setProperty(PREFIX+"profile.valid-until",Instant.EPOCH.toString());
  assertThatThrownBy(()->LiveConfiguration.bindFiniteBaseRights(environment)).isInstanceOf(BindException.class);
  assertThat(LiveConfiguration.bindFiniteBaseRights(new MockEnvironment())).isEmpty();
 }
}
