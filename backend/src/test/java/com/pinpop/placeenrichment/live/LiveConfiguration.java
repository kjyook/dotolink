package com.pinpop.placeenrichment.live;

import com.pinpop.placeenrichment.application.port.out.NeutralEnrichmentConfigurationPort;
import com.pinpop.placeenrichment.bootstrap.outbox.NaverDirectEnrichmentSettings;
import com.pinpop.placeenrichment.domain.persistence.*;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import com.pinpop.placeenrichment.infrastructure.tavily.TavilyEndpoint;
import com.pinpop.placeidentity.application.port.in.NeutralPlaceContracts;
import com.pinpop.placeresolution.application.port.in.NeutralPlaceAccessUseCase;
import com.pinpop.placeresolution.application.service.NeutralPlaceAccessService;
import com.pinpop.modelinference.application.port.out.ModelProviderSnapshot;
import com.pinpop.modelinference.bootstrap.ModelInferenceProperties;
import com.pinpop.modelinference.infrastructure.gemini.GeminiProtocol;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.support.SpringApplicationJsonEnvironmentPostProcessor;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.io.ClassPathResource;

/** Called only after a merged Approved Terminal check. Existing metadata is never fabricated. */
final class LiveConfiguration {
 final NeutralEnrichmentConfigurationPort settings;
 final Map<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration> rights;
 final TavilyEndpoint tavily;
 final ModelProviderSnapshot model;
 LiveConfiguration(LiveRunPlan plan)throws Exception {
  var environment=new StandardEnvironment();
  for(var source:new YamlPropertySourceLoader().load("live-existing-application",new ClassPathResource("application.yml")))environment.getPropertySources().addLast(source);
  new SpringApplicationJsonEnvironmentPostProcessor().postProcessEnvironment(environment,new SpringApplication(LiveConfiguration.class));
  var parsed=new NaverDirectEnrichmentSettings(environment);var profiles=parsed.profiles();var budget=parsed.budget().orElseThrow(()->new IllegalStateException("configured live budget missing"));
  LiveRunPlan.require(profiles.size()==2&&profiles.stream().map(EnrichmentSourceProfile::source).collect(java.util.stream.Collectors.toSet()).equals(EnumSet.allOf(EnrichmentSourceProfile.Source.class)));
  Instant now=Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
  for(var profile:profiles)LiveRunPlan.require(profile.activeAt(now)&&profile.accountBinding().equals(plan.account)&&profile.appBinding().equals(plan.app));
  LiveRunPlan.require(now.isBefore(budget.validUntil())&&budget.validUntil().isAfter(plan.deadline)
   &&budget.jobMaxUsd().multiply(java.math.BigDecimal.TEN).compareTo(plan.maxUsd)<=0);
  var codec=new NeutralEnrichmentJsonCodec();
  LiveRunPlan.require(LiveRunPlan.digest(codec.writeProfiles(profiles).getBytes(StandardCharsets.UTF_8)).equals(plan.profilesSha256));
  LiveRunPlan.require(budgetDigest(budget).equals(plan.budgetSha256));
  var bound=bindFiniteBaseRights(environment);
  LiveRunPlan.require(bound.size()==1&&bound.containsKey(NeutralPlaceContracts.Source.NAVER_LOCAL));
  var registry=new EnumMap<NeutralPlaceAccessUseCase.Source,NeutralPlaceAccessService.Configuration>(NeutralPlaceAccessUseCase.Source.class);
  var revisions=new TreeMap<String,String>();
  bound.forEach((source,value)->{
   var profile=value.profile();LiveRunPlan.require(profile.accountBinding().equals(plan.account)&&profile.appBinding().equals(plan.app)&&value.account().equals(plan.account)&&value.app().equals(plan.app));
   profile.bind(List.of("name","roadAddress"),now);
   registry.put(NeutralPlaceAccessUseCase.Source.valueOf(source.name()),new NeutralPlaceAccessService.Configuration(profile,value.account(),value.app()));revisions.put(source.name(),profile.revisionDigest());
  });
  LiveRunPlan.require(LiveRunPlan.digest(LiveRunPlan.JSON.writeValueAsBytes(revisions)).equals(plan.baseRightsSha256));rights=Map.copyOf(registry);
  settings=new NeutralEnrichmentConfigurationPort(){
   public boolean admissionEnabled(){return true;}public boolean workerEnabled(){return true;}public boolean queryEnabled(){return true;}
   public List<EnrichmentSourceProfile> profiles(){return profiles;}public Optional<NeutralEnrichmentBudget> budget(){return Optional.of(budget);}
  };
  // Credentials are resolved last, after authority, metadata, account/app, budget and expiry checks.
  URI tavilyOrigin=URI.create(environment.getProperty("pinpop.place-enrichment.tavily.base-uri","https://api.tavily.com"));
  LiveRunPlan.require(tavilyOrigin.equals(URI.create("https://api.tavily.com")));
  var modelProperties=Binder.get(environment).bind("pinpop.modelinference.gemini",Bindable.of(ModelInferenceProperties.Gemini.class)).orElseGet(ModelInferenceProperties.Gemini::new);
  URI gemini=modelProperties.getBaseUri().isBlank()?GeminiProtocol.PRODUCTION_BASE_URI:GeminiProtocol.allowedBaseUri(URI.create(modelProperties.getBaseUri()));
  LiveRunPlan.require(GeminiProtocol.PRODUCTION_BASE_URI.equals(gemini));
  tavily=new TavilyEndpoint(tavilyOrigin,environment.getProperty("TAVILY_API_KEY"));
  model=new ModelProviderSnapshot(modelProperties.getApiKey(),gemini,modelProperties.getRequestTimeout());
 }
 /** Test-only finite compatibility composition; does not replace the default fixed service policy. */
 static Map<NeutralPlaceContracts.Source,NeutralPlaceAccessService.Configuration> bindFiniteBaseRights(Environment environment) {
  return Binder.get(environment).bind("pinpop.placeresolution.naver.rights",Bindable.mapOf(NeutralPlaceContracts.Source.class,NeutralPlaceAccessService.Configuration.class)).orElse(Map.of());
 }
 /** Map.copyOf iteration is randomized across JVMs; execution plans need stable metadata bytes. */
 static String budgetDigest(NeutralEnrichmentBudget budget) {
  var value=LiveRunPlan.JSON.readTree(new NeutralEnrichmentJsonCodec().writeBudget(budget));
  var ordered=new TreeMap<String,tools.jackson.databind.JsonNode>();
  value.properties().forEach(entry->ordered.put(entry.getKey(),entry.getValue()));
  var canonical=LiveRunPlan.JSON.createObjectNode();
  ordered.forEach((name,node)->{
   if(name.equals("maxDispatchUsd")) {
    var entries=new TreeMap<String,tools.jackson.databind.JsonNode>();node.properties().forEach(entry->entries.put(entry.getKey(),entry.getValue()));
    var caps=LiveRunPlan.JSON.createObjectNode();entries.forEach(caps::set);canonical.set(name,caps);
   } else canonical.set(name,node);
  });
  return LiveRunPlan.digest(LiveRunPlan.JSON.writeValueAsBytes(canonical));
 }
 @Override public String toString(){return "LiveConfiguration[<redacted>]";}
}
