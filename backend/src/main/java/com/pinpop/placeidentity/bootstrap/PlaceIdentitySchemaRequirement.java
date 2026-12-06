package com.pinpop.placeidentity.bootstrap;

import java.util.List;
import java.util.Objects;
import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** Fixed V26 physical schema, recorded from disposable PostgreSQL 18.4 with the checked-in SQL. */
public final class PlaceIdentitySchemaRequirement implements AuthSchemaRequirement {
    private static final List<String> TABLES=List.of("pinpop.place_runtime_state","pinpop.place_observation_rights","pinpop.place_reward_groups","pinpop.place_identities","pinpop.place_observations","pinpop.place_external_aliases","pinpop.place_identity_bindings","pinpop.place_reward_bindings","pinpop.place_selection_bindings","pinpop.place_rights_purge_tombstones","pinpop.place_cutover_retirements");
    private record Shape(String relation,String name,String type,boolean notNull,String defaultExpression){}
    private record Constraint(String relation,String name,String kind,String hash,String qualifiedHash){}
    private static final List<Shape> SHAPES=List.of(
        new Shape("pinpop.extraction_job_results","data_epoch","uuid",false,null),
        new Shape("pinpop.extraction_job_results","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.extraction_jobs","data_epoch","uuid",false,null),
        new Shape("pinpop.extraction_jobs","failure_diagnostic_stage","text",false,null),
        new Shape("pinpop.extraction_jobs","failure_diagnostic_code","text",false,null),
        new Shape("pinpop.extraction_jobs","failure_diagnostic_retryable","boolean",false,null),
        new Shape("pinpop.myhome_activity","neutral_reward_group_id","uuid",false,null),
        new Shape("pinpop.place_cutover_retirements","entity_kind","text",true,null),
        new Shape("pinpop.place_cutover_retirements","entity_id","uuid",true,null),
        new Shape("pinpop.place_cutover_retirements","owner_id","uuid",false,null),
        new Shape("pinpop.place_cutover_retirements","retired_epoch","uuid",true,null),
        new Shape("pinpop.place_cutover_retirements","retired_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_cutover_retirements","manifest_digest","bytea",true,null),
        new Shape("pinpop.place_external_aliases","id","uuid",true,null),
        new Shape("pinpop.place_external_aliases","owner_id","uuid",true,null),
        new Shape("pinpop.place_external_aliases","data_epoch","uuid",true,null),
        new Shape("pinpop.place_external_aliases","place_id","uuid",true,null),
        new Shape("pinpop.place_external_aliases","observation_id","uuid",true,null),
        new Shape("pinpop.place_external_aliases","rights_id","uuid",true,null),
        new Shape("pinpop.place_external_aliases","provider","text",true,null),
        new Shape("pinpop.place_external_aliases","external_id","text",true,null),
        new Shape("pinpop.place_external_aliases","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_identities","id","uuid",true,null),
        new Shape("pinpop.place_identities","owner_id","uuid",true,null),
        new Shape("pinpop.place_identities","data_epoch","uuid",true,null),
        new Shape("pinpop.place_identities","status","text",true,null),
        new Shape("pinpop.place_identities","current_observation_id","uuid",false,null),
        new Shape("pinpop.place_identities","reward_group_id","uuid",false,null),
        new Shape("pinpop.place_identities","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_identities","updated_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_identity_bindings","id","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","owner_id","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","data_epoch","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","place_id","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","observation_id","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","rights_id","uuid",true,null),
        new Shape("pinpop.place_identity_bindings","key_version","text",true,null),
        new Shape("pinpop.place_identity_bindings","binding_key","bytea",true,null),
        new Shape("pinpop.place_identity_bindings","normalized_name","text",true,null),
        new Shape("pinpop.place_identity_bindings","address_kind","text",true,null),
        new Shape("pinpop.place_identity_bindings","address_tuple","text",true,null),
        new Shape("pinpop.place_identity_bindings","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_observation_rights","id","uuid",true,null),
        new Shape("pinpop.place_observation_rights","owner_id","uuid",true,null),
        new Shape("pinpop.place_observation_rights","data_epoch","uuid",true,null),
        new Shape("pinpop.place_observation_rights","binding_digest","bytea",true,null),
        new Shape("pinpop.place_observation_rights","bindings","jsonb",true,null),
        new Shape("pinpop.place_observation_rights","valid_until","timestamp with time zone",true,null),
        new Shape("pinpop.place_observation_rights","retention_deadline","timestamp with time zone",true,null),
        new Shape("pinpop.place_observation_rights","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_observations","id","uuid",true,null),
        new Shape("pinpop.place_observations","owner_id","uuid",true,null),
        new Shape("pinpop.place_observations","data_epoch","uuid",true,null),
        new Shape("pinpop.place_observations","place_id","uuid",true,null),
        new Shape("pinpop.place_observations","rights_id","uuid",true,null),
        new Shape("pinpop.place_observations","evidence_kind","text",true,null),
        new Shape("pinpop.place_observations","observation_digest","bytea",true,null),
        new Shape("pinpop.place_observations","observed_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_observations","name","text",true,null),
        new Shape("pinpop.place_observations","road_address","text",false,null),
        new Shape("pinpop.place_observations","lot_address","text",false,null),
        new Shape("pinpop.place_observations","provider_category_raw","text",false,null),
        new Shape("pinpop.place_observations","library_category","text",true,null),
        new Shape("pinpop.place_observations","category_policy_version","text",true,null),
        new Shape("pinpop.place_observations","longitude","numeric(18,15)",false,null),
        new Shape("pinpop.place_observations","latitude","numeric(18,15)",false,null),
        new Shape("pinpop.place_observations","coordinate_kind","text",false,null),
        new Shape("pinpop.place_observations","website_url","text",false,null),
        new Shape("pinpop.place_observations","observed_place_url","text",false,null),
        new Shape("pinpop.place_observations","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_reward_bindings","id","uuid",true,null),
        new Shape("pinpop.place_reward_bindings","owner_id","uuid",true,null),
        new Shape("pinpop.place_reward_bindings","data_epoch","uuid",true,null),
        new Shape("pinpop.place_reward_bindings","reward_group_id","uuid",true,null),
        new Shape("pinpop.place_reward_bindings","rights_id","uuid",true,null),
        new Shape("pinpop.place_reward_bindings","key_version","text",true,null),
        new Shape("pinpop.place_reward_bindings","reward_key","bytea",true,null),
        new Shape("pinpop.place_reward_bindings","normalized_name","text",true,null),
        new Shape("pinpop.place_reward_bindings","address_kind","text",true,null),
        new Shape("pinpop.place_reward_bindings","building_address","text",true,null),
        new Shape("pinpop.place_reward_bindings","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_reward_groups","id","uuid",true,null),
        new Shape("pinpop.place_reward_groups","owner_id","uuid",true,null),
        new Shape("pinpop.place_reward_groups","data_epoch","uuid",true,null),
        new Shape("pinpop.place_reward_groups","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_rights_purge_tombstones","owner_id","uuid",true,null),
        new Shape("pinpop.place_rights_purge_tombstones","data_epoch","uuid",true,null),
        new Shape("pinpop.place_rights_purge_tombstones","purged_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_rights_purge_tombstones","revalidated_at","timestamp with time zone",false,null),
        new Shape("pinpop.place_runtime_state","singleton","boolean",true,null),
        new Shape("pinpop.place_runtime_state","epoch","uuid",true,null),
        new Shape("pinpop.place_runtime_state","generation","bigint",true,null),
        new Shape("pinpop.place_runtime_state","contract_profile","text",true,null),
        new Shape("pinpop.place_runtime_state","producer_enabled","boolean",true,"false"),
        new Shape("pinpop.place_selection_bindings","id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","owner_id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","data_epoch","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","selection_context_kind","text",true,null),
        new Shape("pinpop.place_selection_bindings","selection_context_id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","selection_context_revision","bigint",true,null),
        new Shape("pinpop.place_selection_bindings","candidate_id","text",true,null),
        new Shape("pinpop.place_selection_bindings","candidate_selection_digest","bytea",true,null),
        new Shape("pinpop.place_selection_bindings","place_id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","observation_id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","rights_id","uuid",true,null),
        new Shape("pinpop.place_selection_bindings","source_entry_id","text",false,null),
        new Shape("pinpop.place_selection_bindings","region_match","text",true,null),
        new Shape("pinpop.place_selection_bindings","floor_match","text",true,null),
        new Shape("pinpop.place_selection_bindings","unit_match","text",true,null),
        new Shape("pinpop.place_selection_bindings","created_at","timestamp with time zone",true,null),
        new Shape("pinpop.place_selection_bindings","source_job_id","uuid",false,"\nCASE\n    WHEN (selection_context_kind = 'SOURCE_RESULT'::text) THEN selection_context_id\n    ELSE NULL::uuid\nEND"),
        new Shape("pinpop.saved_place_card_batch_requests","data_epoch","uuid",false,null),
        new Shape("pinpop.saved_place_card_batch_requests","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.saved_place_card_batch_requests","contract_profile","text",true,"'LEGACY_V1'::text"),
        new Shape("pinpop.saved_place_library_mutation_requests","data_epoch","uuid",false,null),
        new Shape("pinpop.saved_place_library_mutation_requests","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.saved_place_library_mutation_requests","contract_profile","text",true,"'LEGACY_V1'::text"),
        new Shape("pinpop.user_place_card_sources","data_epoch","uuid",false,null),
        new Shape("pinpop.user_place_card_sources","neutral_place_id","uuid",false,null),
        new Shape("pinpop.user_place_card_sources","neutral_observation_id","uuid",false,null),
        new Shape("pinpop.user_place_card_sources","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.user_place_cards","data_epoch","uuid",false,null),
        new Shape("pinpop.user_place_cards","neutral_place_id","uuid",false,null),
        new Shape("pinpop.user_place_cards","neutral_observation_id","uuid",false,null),
        new Shape("pinpop.user_place_cards","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.user_place_course_requests","data_epoch","uuid",false,null),
        new Shape("pinpop.user_place_course_requests","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.user_place_course_requests","contract_profile","text",true,"'LEGACY_V1'::text"),
        new Shape("pinpop.user_place_visit_daily_claims","neutral_place_id","uuid",false,null),
        new Shape("pinpop.user_place_visit_daily_claims","neutral_reward_group_id","uuid",false,null),
        new Shape("pinpop.user_place_visit_daily_claims","card_origin","text",false,"\nCASE\n    WHEN (place_kind = 'NEUTRAL'::text) THEN 'NAVER'::text\n    ELSE place_kind\nEND"),
        new Shape("pinpop.user_place_visit_mutation_requests","data_epoch","uuid",false,null),
        new Shape("pinpop.user_place_visit_mutation_requests","neutral_rights_id","uuid",false,null),
        new Shape("pinpop.user_place_visit_mutation_requests","contract_profile","text",true,"'LEGACY_V1'::text"),
        new Shape("pinpop.user_sources","source_event_key","text",false,null),
        new Shape("pinpop.user_sources","data_epoch","uuid",false,null),
        new Shape("pinpop.user_sources","neutral_place_id","uuid",false,null));
    private static final List<Constraint> CONSTRAINTS=List.of(
        new Constraint("pinpop.extraction_job_results","extraction_job_results_neutral_epoch_check","c","f0a77e06787c6cc35d6b7d1f7c190a3991f6519645b1aa4b0b1e133a2be88f66","f0a77e06787c6cc35d6b7d1f7c190a3991f6519645b1aa4b0b1e133a2be88f66"),
        new Constraint("pinpop.extraction_job_results","extraction_job_results_neutral_job_fk","f","cd179df3e14e3b607b1bf1d60c31058f7b3d148e4b073ad9b04f6153d5d772c2","be27836f4a293286ab56ba8aec4a7bf6df98af154d1f29e7885ec723eacf8f1c"),
        new Constraint("pinpop.extraction_job_results","extraction_job_results_neutral_rights_fk","f","849631066cfa98863b21bb4f1d899f10ee9e4c91a0bf3154dc12f562e99aa041","1448e27679f0a6de783fc103daf9664b51e570bd0d3bf18441df7f1e5b807dca"),
        new Constraint("pinpop.extraction_job_results","extraction_job_results_profile_check","c","1635e1c4f38242ef396d98ce6965a34799ec3dffb3bb95a4e855abdd38cc7ec8","1635e1c4f38242ef396d98ce6965a34799ec3dffb3bb95a4e855abdd38cc7ec8"),
        new Constraint("pinpop.extraction_jobs","extraction_jobs_failure_diagnostic_check","c","e426a01fa09fae809ca255d34bcd41b2745e8f5d7b43421b71147f35c6ee2730","e426a01fa09fae809ca255d34bcd41b2745e8f5d7b43421b71147f35c6ee2730"),
        new Constraint("pinpop.extraction_jobs","extraction_jobs_neutral_epoch_check","c","0acd38da2ac126feef747fa0da4a74a0729c486f737d71b04320c4811b4ac455","0acd38da2ac126feef747fa0da4a74a0729c486f737d71b04320c4811b4ac455"),
        new Constraint("pinpop.extraction_jobs","extraction_jobs_neutral_identity_uq","u","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee"),
        new Constraint("pinpop.extraction_jobs","extraction_jobs_result_profile_check","c","278a6ec44219d088bb98fb3efbbf868de7d92910427117ac7b49b5d6eb7b67f4","278a6ec44219d088bb98fb3efbbf868de7d92910427117ac7b49b5d6eb7b67f4"),
        new Constraint("pinpop.myhome_activity","myhome_activity_neutral_reward_fk","f","b2ad78113eed6a069261120ff16a651b420277f4e5a60ca8cdc1beec118d9b34","9a7b643f95b664388921858d63eb4b15e66dd8854f71d7d5d85762248cfac8d1"),
        new Constraint("pinpop.myhome_activity","myhome_activity_source","c","4f8696fc2b9fe4766765f51f853ca9afe54aad7d375f89aa24612984253080bb","4f8696fc2b9fe4766765f51f853ca9afe54aad7d375f89aa24612984253080bb"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_entity_id_not_null","n","365a8c4bfd4a4fac9c98e69f300eb839c4e8835db20f8005eabfb0c3151d0c69","365a8c4bfd4a4fac9c98e69f300eb839c4e8835db20f8005eabfb0c3151d0c69"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_entity_kind_check","c","f70201f2da4acbb9c93471a4b88ac9a3b67d0771fa453106506cfc73c86898a3","f70201f2da4acbb9c93471a4b88ac9a3b67d0771fa453106506cfc73c86898a3"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_entity_kind_not_null","n","71610659aed6fb3591905728f99a018c228c91ec448262a88207c5c24780dc4e","71610659aed6fb3591905728f99a018c228c91ec448262a88207c5c24780dc4e"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_manifest_digest_check","c","178049c51a2e44c941912ca213f10eb2ec3a86ac790af4a1726a550f41e4004f","178049c51a2e44c941912ca213f10eb2ec3a86ac790af4a1726a550f41e4004f"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_manifest_digest_not_null","n","b4381585b77c56885eeff917ec164026708f7fae391097960e39f5b8ab924c9b","b4381585b77c56885eeff917ec164026708f7fae391097960e39f5b8ab924c9b"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_pkey","p","d6817a2acb884e22b5a74d526963a45232673837452df9e7d884e0533e1c177d","d6817a2acb884e22b5a74d526963a45232673837452df9e7d884e0533e1c177d"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_retired_at_check","c","72774197b50b3c38fb3d2e3cb7f6e75bfb3d6f8c4edba74e8b1985d21c8e9fa2","72774197b50b3c38fb3d2e3cb7f6e75bfb3d6f8c4edba74e8b1985d21c8e9fa2"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_retired_at_not_null","n","1d4f18a21672bc429ef1fbc785ec298c553f10824cdbad30345146222a949035","1d4f18a21672bc429ef1fbc785ec298c553f10824cdbad30345146222a949035"),
        new Constraint("pinpop.place_cutover_retirements","place_cutover_retirements_retired_epoch_not_null","n","8803d7e518be15ec1b6c832fb0c9a7731e1dbb2082526ff364a60cac67a29556","8803d7e518be15ec1b6c832fb0c9a7731e1dbb2082526ff364a60cac67a29556"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_external_id_check","c","1fab808e25ef050467c3262582cd88bea003dded47ca08ac19794bfa4451a35c","1fab808e25ef050467c3262582cd88bea003dded47ca08ac19794bfa4451a35c"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_external_id_not_null","n","dbe8af172ac98bcb100a875fd6a129c75615e56eb19d77c244330e0d55da8005","dbe8af172ac98bcb100a875fd6a129c75615e56eb19d77c244330e0d55da8005"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_identity_uq","u","271927857c0796c477fc0e81d94f75b36893b0c6be3dedaddfea6d261a6624aa","271927857c0796c477fc0e81d94f75b36893b0c6be3dedaddfea6d261a6624aa"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_observation_fk","f","c3b885df4b991fe319bfd9d989115e00b02ec7f070bfea9b0904553a7299f242","f8dbb814957f803e99173ae4581b14fe353cb46b2ee0331681802f735157ae20"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_observation_id_not_null","n","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_place_fk","f","de053ed05365527d65a7572833cb492cfe1885b3e55629be3907f9499561d3f5","b42c5feaffa77ed187e95f26396fb908bd445929e6cc3031fb904956146c72f5"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_place_id_not_null","n","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_provider_check","c","f69077bf103619b4e55556b1e0305fbbb3f51253ce90c160630185875f87d1af","f69077bf103619b4e55556b1e0305fbbb3f51253ce90c160630185875f87d1af"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_provider_not_null","n","1501ac962b50546ee355afb75ab6b4b2b31067cf477093c6f3b8a7d89ec4d5f6","1501ac962b50546ee355afb75ab6b4b2b31067cf477093c6f3b8a7d89ec4d5f6"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_rights_fk","f","e92e7d05828517209e2d15b8c7be88108b35ad756070bf653d1734e315c91812","42c5b762805239a0ae6b2e0ded9362a0662666b98d0baf9e610049615a9b08b6"),
        new Constraint("pinpop.place_external_aliases","place_external_aliases_rights_id_not_null","n","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a"),
        new Constraint("pinpop.place_identities","place_identities_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_identities","place_identities_current_observation_fk","f","d4f1a2a5c309d226721bdb1de987887f30e3118c03ff0c513f551ad847e02b45","00403e4ccdd4ef0ea7189204b87e09f91128639c41253091f597562594804734"),
        new Constraint("pinpop.place_identities","place_identities_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_identities","place_identities_epoch_uq","u","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee"),
        new Constraint("pinpop.place_identities","place_identities_id_check","c","45373f4cdd0a89fad57bfc5dcb876e4ff03645f6e15b52180ae941decaa1a52c","45373f4cdd0a89fad57bfc5dcb876e4ff03645f6e15b52180ae941decaa1a52c"),
        new Constraint("pinpop.place_identities","place_identities_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_identities","place_identities_owner_id_fkey","f","1db4c9f016bf3c2d579a4c102c342247a609225830ad2c181b5a543f8b6f0305","9caa1f3da327e2b621e71b36ed8bd8623de7e6e51408e6c7e3ecec75d4055514"),
        new Constraint("pinpop.place_identities","place_identities_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_identities","place_identities_owner_uq","u","6ed9059662b27022357d68b4cad8609222b5fdd183908a56404ba8cef691f21f","6ed9059662b27022357d68b4cad8609222b5fdd183908a56404ba8cef691f21f"),
        new Constraint("pinpop.place_identities","place_identities_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_identities","place_identities_reward_fk","f","34e7c7fb998f2167640c527f9a525206fe0113938f8d4764b5757a9ccbfea2c6","b0d66ce0641dc739957bb4f7987bb985d94fc991f9625a20048169fc4ace0510"),
        new Constraint("pinpop.place_identities","place_identities_reward_uq","u","b9e1089abff707e498523ca4cb95df84aad9da763d732068e481d867e948a055","b9e1089abff707e498523ca4cb95df84aad9da763d732068e481d867e948a055"),
        new Constraint("pinpop.place_identities","place_identities_status_check","c","9bb0719cebf97a5181e0ea7850f35b4ef679827197ced147ba779ae3c51a9938","9bb0719cebf97a5181e0ea7850f35b4ef679827197ced147ba779ae3c51a9938"),
        new Constraint("pinpop.place_identities","place_identities_status_not_null","n","777d325c7cfc2c75fd337658016e00da904d9de1198da80cc973f0654a473621","777d325c7cfc2c75fd337658016e00da904d9de1198da80cc973f0654a473621"),
        new Constraint("pinpop.place_identities","place_identities_time_check","c","66ad09edbb0bdc24d4aa076b0b23fcbf10b4b1cd6a356a7664203de126e9145b","66ad09edbb0bdc24d4aa076b0b23fcbf10b4b1cd6a356a7664203de126e9145b"),
        new Constraint("pinpop.place_identities","place_identities_updated_at_not_null","n","85acee4d0e8f8bc395e6bac7d6c61b52547b7b9a33e62132df1d5ddaa61479c8","85acee4d0e8f8bc395e6bac7d6c61b52547b7b9a33e62132df1d5ddaa61479c8"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_address_kind_check","c","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_address_kind_not_null","n","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_address_tuple_check","c","f8561be08c653f4cbc4071ef219a9eea4f81362cdce58996a36ff7c5b6916e85","f8561be08c653f4cbc4071ef219a9eea4f81362cdce58996a36ff7c5b6916e85"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_address_tuple_not_null","n","b5970534ac27e77a704cd2f82a4905e8f850d14556419ded96819e52d687c96b","b5970534ac27e77a704cd2f82a4905e8f850d14556419ded96819e52d687c96b"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_binding_key_check","c","4deb8c2ead3ceebb62d4249069fc6da4daf1820c00b9da6b149673fcdbb889b3","4deb8c2ead3ceebb62d4249069fc6da4daf1820c00b9da6b149673fcdbb889b3"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_binding_key_not_null","n","54bd02cb9a1247aa07bbcc15e4de67d9c3a941e53f7cba66c957833f7868ed1b","54bd02cb9a1247aa07bbcc15e4de67d9c3a941e53f7cba66c957833f7868ed1b"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_key_uq","u","55a5a125a578afd4dc57d8285e88d21adf3c6e4f22bc0524e479a2b005dd19ce","55a5a125a578afd4dc57d8285e88d21adf3c6e4f22bc0524e479a2b005dd19ce"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_key_version_check","c","f85381c21ebe445391a7b5b871f07a15603b2a56fef58a828366008564a61ea1","f85381c21ebe445391a7b5b871f07a15603b2a56fef58a828366008564a61ea1"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_key_version_not_null","n","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_normalized_name_check","c","5dd63d6b1a2dfa22e9cc11aa2b5b3e59996ab0e81452d1855c39ba81851366a6","5dd63d6b1a2dfa22e9cc11aa2b5b3e59996ab0e81452d1855c39ba81851366a6"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_normalized_name_not_null","n","3bc0f62cd87c68a0dbe41fa4a1876c6dacc4f60bfede79ff59e55cf2fd995b5d","3bc0f62cd87c68a0dbe41fa4a1876c6dacc4f60bfede79ff59e55cf2fd995b5d"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_observation_fk","f","c3b885df4b991fe319bfd9d989115e00b02ec7f070bfea9b0904553a7299f242","f8dbb814957f803e99173ae4581b14fe353cb46b2ee0331681802f735157ae20"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_observation_id_not_null","n","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_place_fk","f","de053ed05365527d65a7572833cb492cfe1885b3e55629be3907f9499561d3f5","b42c5feaffa77ed187e95f26396fb908bd445929e6cc3031fb904956146c72f5"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_place_id_not_null","n","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_rights_fk","f","e92e7d05828517209e2d15b8c7be88108b35ad756070bf653d1734e315c91812","42c5b762805239a0ae6b2e0ded9362a0662666b98d0baf9e610049615a9b08b6"),
        new Constraint("pinpop.place_identity_bindings","place_identity_bindings_rights_id_not_null","n","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_binding_digest_check","c","f39ac7bc504d459b5cd9ed676c8007591e7f882182fab0f0aec8bf56f28bbf0b","f39ac7bc504d459b5cd9ed676c8007591e7f882182fab0f0aec8bf56f28bbf0b"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_binding_digest_not_null","n","92259b99a7cac4da2bd11ccbe4e37e6050a2627c7f4061f6e1e617f87f766a70","92259b99a7cac4da2bd11ccbe4e37e6050a2627c7f4061f6e1e617f87f766a70"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_bindings_not_null","n","5aef7a4177c5b65afece3dde8ea44f2f60ae6538f242b3111282c78c4dcd18ba","5aef7a4177c5b65afece3dde8ea44f2f60ae6538f242b3111282c78c4dcd18ba"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_bundle_check","c","9aee5cbd2dce829f5569eeec1273be080a8349574878784b0fbb62f19a779100","9aee5cbd2dce829f5569eeec1273be080a8349574878784b0fbb62f19a779100"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_owner_epoch_uq","u","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_owner_id_fkey","f","1db4c9f016bf3c2d579a4c102c342247a609225830ad2c181b5a543f8b6f0305","9caa1f3da327e2b621e71b36ed8bd8623de7e6e51408e6c7e3ecec75d4055514"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_retention_deadline_not_null","n","619885d5afa5e2876803f9ff1c8a2081fc691140172971641ea6effd2c010e41","619885d5afa5e2876803f9ff1c8a2081fc691140172971641ea6effd2c010e41"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_time_check","c","4d0e448f9874a3ce9048335c922f51e92550e8d758961838a028d99275ed71d9","4d0e448f9874a3ce9048335c922f51e92550e8d758961838a028d99275ed71d9"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_valid_until_not_null","n","0e00c2a74e27aa7bfb653692239ce7816cbf92e928285d2cba48a7070799558d","0e00c2a74e27aa7bfb653692239ce7816cbf92e928285d2cba48a7070799558d"),
        new Constraint("pinpop.place_observations","place_observations_address_check","c","6438d5882047124a3e202912d7fc682042fe6285e68f17ba65310c2ce22cce30","6438d5882047124a3e202912d7fc682042fe6285e68f17ba65310c2ce22cce30"),
        new Constraint("pinpop.place_observations","place_observations_category_check","c","dda137e35c468286743aaf9c2e4ea2bba2ac56d600256226a94023287723f108","dda137e35c468286743aaf9c2e4ea2bba2ac56d600256226a94023287723f108"),
        new Constraint("pinpop.place_observations","place_observations_category_policy_version_check","c","ccc5f9ce5e156d2d3bb2d0452747bb88f41693202ecf6bd88dc7387d1047ee96","ccc5f9ce5e156d2d3bb2d0452747bb88f41693202ecf6bd88dc7387d1047ee96"),
        new Constraint("pinpop.place_observations","place_observations_category_policy_version_not_null","n","75da0dbcdb2586eff412bf0a9616fb9c96a4f53df2fa2eaad06c660afd7ce120","75da0dbcdb2586eff412bf0a9616fb9c96a4f53df2fa2eaad06c660afd7ce120"),
        new Constraint("pinpop.place_observations","place_observations_coordinate_check","c","75510052fcd258f7cc9bbca06f3f500cb730cb1166f878804fecf909945f7f1e","75510052fcd258f7cc9bbca06f3f500cb730cb1166f878804fecf909945f7f1e"),
        new Constraint("pinpop.place_observations","place_observations_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_observations","place_observations_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_observations","place_observations_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_observations","place_observations_evidence_kind_check","c","7f5ab1c0dac625995755ed5dc8b7c7887c4032aef247beec9d9081c50ae29536","7f5ab1c0dac625995755ed5dc8b7c7887c4032aef247beec9d9081c50ae29536"),
        new Constraint("pinpop.place_observations","place_observations_evidence_kind_not_null","n","c6fe7ce6569a46bef7d548863a5797b2dd884f904a5bb10e098d7e4546882117","c6fe7ce6569a46bef7d548863a5797b2dd884f904a5bb10e098d7e4546882117"),
        new Constraint("pinpop.place_observations","place_observations_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_observations","place_observations_identity_fk","f","de053ed05365527d65a7572833cb492cfe1885b3e55629be3907f9499561d3f5","b42c5feaffa77ed187e95f26396fb908bd445929e6cc3031fb904956146c72f5"),
        new Constraint("pinpop.place_observations","place_observations_identity_uq","u","95011e7ea828b81d0d447da9bbbcf46cc72c275270e70955f7ad90a016546ce0","95011e7ea828b81d0d447da9bbbcf46cc72c275270e70955f7ad90a016546ce0"),
        new Constraint("pinpop.place_observations","place_observations_library_category_check","c","d84c345aaad985a699552259064bf81afb3385cb0d11853d5f9189b1a0e92970","d84c345aaad985a699552259064bf81afb3385cb0d11853d5f9189b1a0e92970"),
        new Constraint("pinpop.place_observations","place_observations_library_category_not_null","n","38f1aa038a60e60c38debe5e260d570637a1adb42af4df5ecaf0353e5c8937e8","38f1aa038a60e60c38debe5e260d570637a1adb42af4df5ecaf0353e5c8937e8"),
        new Constraint("pinpop.place_observations","place_observations_name_check","c","3d07464e6d49007ddc328f93a539e4ce0effb28d78968a4c67cd15fad5e43156","3d07464e6d49007ddc328f93a539e4ce0effb28d78968a4c67cd15fad5e43156"),
        new Constraint("pinpop.place_observations","place_observations_name_not_null","n","2de18fe30b89709c9ff79c7f93fabe08ce27ba81484cce0371766fa6549377a4","2de18fe30b89709c9ff79c7f93fabe08ce27ba81484cce0371766fa6549377a4"),
        new Constraint("pinpop.place_observations","place_observations_observation_digest_check","c","e14ba866bceb6d52b8eebdefc28d7d0f8761c8bee7ba08e8bf6f8e77877445f7","e14ba866bceb6d52b8eebdefc28d7d0f8761c8bee7ba08e8bf6f8e77877445f7"),
        new Constraint("pinpop.place_observations","place_observations_observation_digest_not_null","n","f800678f1f1c0afd2ae75cf862fb07a780ae586edc7808fbe9eec082d2ea3c24","f800678f1f1c0afd2ae75cf862fb07a780ae586edc7808fbe9eec082d2ea3c24"),
        new Constraint("pinpop.place_observations","place_observations_observed_at_check","c","4bb3dc340115a09fe7fd68598d37ff970db6a0c60161a6ec0dc21df18ef912d9","4bb3dc340115a09fe7fd68598d37ff970db6a0c60161a6ec0dc21df18ef912d9"),
        new Constraint("pinpop.place_observations","place_observations_observed_at_not_null","n","df54c3ea482b76e67adaecdcbc03c5e9b6bc0450b10b130dfbee14b158668e77","df54c3ea482b76e67adaecdcbc03c5e9b6bc0450b10b130dfbee14b158668e77"),
        new Constraint("pinpop.place_observations","place_observations_owner_epoch_uq","u","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee"),
        new Constraint("pinpop.place_observations","place_observations_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_observations","place_observations_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_observations","place_observations_place_id_not_null","n","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534"),
        new Constraint("pinpop.place_observations","place_observations_projection_uq","u","5fa1d0c01eaf17070f012506445e0f14c92162bc09e2caa978a486d637f86fff","5fa1d0c01eaf17070f012506445e0f14c92162bc09e2caa978a486d637f86fff"),
        new Constraint("pinpop.place_observations","place_observations_rights_fk","f","e92e7d05828517209e2d15b8c7be88108b35ad756070bf653d1734e315c91812","42c5b762805239a0ae6b2e0ded9362a0662666b98d0baf9e610049615a9b08b6"),
        new Constraint("pinpop.place_observations","place_observations_rights_id_not_null","n","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a"),
        new Constraint("pinpop.place_observations","place_observations_url_check","c","866a407762294e1b012ff0b38917e5f6dfbf23a680a6184ad83c8387d5c417ca","866a407762294e1b012ff0b38917e5f6dfbf23a680a6184ad83c8387d5c417ca"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_address_kind_check","c","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_address_kind_not_null","n","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_building_address_check","c","be711660cd30c7421942e52f38fcab66b6ebb5b1d35f4d0d77d3bdd966fb27ba","be711660cd30c7421942e52f38fcab66b6ebb5b1d35f4d0d77d3bdd966fb27ba"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_building_address_not_null","n","625a99d6a31442f31724c3c972ff84b3e8774bc2eefe1089fc3bd9272698102a","625a99d6a31442f31724c3c972ff84b3e8774bc2eefe1089fc3bd9272698102a"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_group_fk","f","4d9035020e32dc9999c2882551199dbbd0d319d3012ccd8f7d846f8b6eec7d97","ae15bc527289b04116be2ce630325a56f1ff84d032863dc69e90730839412caa"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_key_uq","u","40817916ff73b90044a01118b605fac57960e1c7eedc8ee01cbe9dffd2bf049c","40817916ff73b90044a01118b605fac57960e1c7eedc8ee01cbe9dffd2bf049c"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_key_version_check","c","1ff8dd251469b9662c44e5c166be69f0e65298f59afcff687924d95abfdffbdf","1ff8dd251469b9662c44e5c166be69f0e65298f59afcff687924d95abfdffbdf"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_key_version_not_null","n","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_normalized_name_check","c","5dd63d6b1a2dfa22e9cc11aa2b5b3e59996ab0e81452d1855c39ba81851366a6","5dd63d6b1a2dfa22e9cc11aa2b5b3e59996ab0e81452d1855c39ba81851366a6"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_normalized_name_not_null","n","3bc0f62cd87c68a0dbe41fa4a1876c6dacc4f60bfede79ff59e55cf2fd995b5d","3bc0f62cd87c68a0dbe41fa4a1876c6dacc4f60bfede79ff59e55cf2fd995b5d"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_reward_group_id_not_null","n","6e8a88c6600ed8958e32ed54effa84eef4503375183a520dd5739277b9389ded","6e8a88c6600ed8958e32ed54effa84eef4503375183a520dd5739277b9389ded"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_reward_key_check","c","97ef27434031470e8aead8ec9e9f8c6c7ee9f8aaeabbea0fc4094eb4d8c6ec1c","97ef27434031470e8aead8ec9e9f8c6c7ee9f8aaeabbea0fc4094eb4d8c6ec1c"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_reward_key_not_null","n","d13240f3b736ff6013921caeed6d10a917b11a1478bdfc6e75dc375b74213cb5","d13240f3b736ff6013921caeed6d10a917b11a1478bdfc6e75dc375b74213cb5"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_rights_fk","f","e92e7d05828517209e2d15b8c7be88108b35ad756070bf653d1734e315c91812","42c5b762805239a0ae6b2e0ded9362a0662666b98d0baf9e610049615a9b08b6"),
        new Constraint("pinpop.place_reward_bindings","place_reward_bindings_rights_id_not_null","n","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_epoch_uq","u","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee","01e5b1319f0b04de45b94e4ec315a10e8780d64f25a6d49f10dea7d49d0405ee"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_owner_id_fkey","f","1db4c9f016bf3c2d579a4c102c342247a609225830ad2c181b5a543f8b6f0305","9caa1f3da327e2b621e71b36ed8bd8623de7e6e51408e6c7e3ecec75d4055514"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_owner_uq","u","6ed9059662b27022357d68b4cad8609222b5fdd183908a56404ba8cef691f21f","6ed9059662b27022357d68b4cad8609222b5fdd183908a56404ba8cef691f21f"),
        new Constraint("pinpop.place_reward_groups","place_reward_groups_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_check","c","b1747dfce2674ffbc427d8d4ec3e50c3db82f76af3ee03df2f3c4f2b7bdef8dc","b1747dfce2674ffbc427d8d4ec3e50c3db82f76af3ee03df2f3c4f2b7bdef8dc"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_owner_id_fkey","f","1db4c9f016bf3c2d579a4c102c342247a609225830ad2c181b5a543f8b6f0305","9caa1f3da327e2b621e71b36ed8bd8623de7e6e51408e6c7e3ecec75d4055514"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_pkey","p","d810eb4988f6bd2234306f30f73c4b596f7b67d0dfe5497c0955174a9707e31b","d810eb4988f6bd2234306f30f73c4b596f7b67d0dfe5497c0955174a9707e31b"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_purged_at_check","c","dd006f06a9fbd6f958f88522ce4aa2e2cd5fa69c6cbbbb2eaac838b6b4f1d435","dd006f06a9fbd6f958f88522ce4aa2e2cd5fa69c6cbbbb2eaac838b6b4f1d435"),
        new Constraint("pinpop.place_rights_purge_tombstones","place_rights_purge_tombstones_purged_at_not_null","n","0abc3938d55d1f7c7e37f8c6c82b4f55371a77683929d6ceafd110ae47ec642b","0abc3938d55d1f7c7e37f8c6c82b4f55371a77683929d6ceafd110ae47ec642b"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_contract_profile_check","c","9ce7994159245a2304a97642eeb908073b83325a69aafd41ecc23b18f5d621f1","9ce7994159245a2304a97642eeb908073b83325a69aafd41ecc23b18f5d621f1"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_contract_profile_not_null","n","1701cd8ef9717259d669cc1340deb9a0e0f2328d6a2b4f23e3903895417e2016","1701cd8ef9717259d669cc1340deb9a0e0f2328d6a2b4f23e3903895417e2016"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_epoch_key","u","81d1b16b7e17f1d6d3bd1216b4eedb017a34e28374e34357bfc345441ca35ace","81d1b16b7e17f1d6d3bd1216b4eedb017a34e28374e34357bfc345441ca35ace"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_epoch_not_null","n","c5e6005b185f225e1a283596c31b9314970a60fc05e0fb3c7d7fbb69ce8daede","c5e6005b185f225e1a283596c31b9314970a60fc05e0fb3c7d7fbb69ce8daede"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_generation_check","c","e7efeb0d5f9ee48b80a54b689a67ff2c328521bd41d7691054a72886355449b5","e7efeb0d5f9ee48b80a54b689a67ff2c328521bd41d7691054a72886355449b5"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_generation_not_null","n","718fc335c083f4ad6e204710c7c39ceee255d271f30cacad05398924d8dcd31a","718fc335c083f4ad6e204710c7c39ceee255d271f30cacad05398924d8dcd31a"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_pkey","p","d004b3efcdc4a0108ecbe83c93408f63eebecc563529a3941a4c59667835f25b","d004b3efcdc4a0108ecbe83c93408f63eebecc563529a3941a4c59667835f25b"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_producer_enabled_not_null","n","a433679bac80cfc443d2e5f44edf850fa11895b12c66e71f88f1af2880096994","a433679bac80cfc443d2e5f44edf850fa11895b12c66e71f88f1af2880096994"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_singleton_check","c","0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41","0a780c77dfabbc15def3d17957997d352de196c1233a0d25fccc97a40d2d6f41"),
        new Constraint("pinpop.place_runtime_state","place_runtime_state_singleton_not_null","n","130a2500acd375ac0c5182b6bc4179054abff47f3f3c39890164a24dfa3f27ac","130a2500acd375ac0c5182b6bc4179054abff47f3f3c39890164a24dfa3f27ac"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_candidate_id_check","c","68ce299575abfbae11bbd20a7bf19c730aba4c847e102484762c0e0113a1faca","68ce299575abfbae11bbd20a7bf19c730aba4c847e102484762c0e0113a1faca"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_candidate_id_not_null","n","83adc890b9f1cc363c71c88c6b0abc9e4b521aafb55884f90653ee305527e8dc","83adc890b9f1cc363c71c88c6b0abc9e4b521aafb55884f90653ee305527e8dc"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_candidate_selection_digest_check","c","2c0be51030fc68b6a04a359c878b8b0aa6628e3104ad8bad128cd9acd05c6685","2c0be51030fc68b6a04a359c878b8b0aa6628e3104ad8bad128cd9acd05c6685"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_candidate_selection_digest_not_null","n","0512f65cad70b21df460de23e2fbabf9899004b17f6f84b71e499b464f37375d","0512f65cad70b21df460de23e2fbabf9899004b17f6f84b71e499b464f37375d"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_context_check","c","4c76752f4eece0e076d788f5acc0425de686a6d52c6a8203424fbd0689c955a0","4c76752f4eece0e076d788f5acc0425de686a6d52c6a8203424fbd0689c955a0"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_context_uq","u","ebe9f5236cce7e5a905f37108402b3b8fab01520813d16f97e5cf50352262846","ebe9f5236cce7e5a905f37108402b3b8fab01520813d16f97e5cf50352262846"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_created_at_check","c","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a","389ec26d62fe3913316947340eb007fd9f9be188279793063b7c32dc3cd8214a"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_created_at_not_null","n","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b","2af743a020ee4a6018285c0ec6165c67ece56507fc3276ac26cc9ac85ac9e55b"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_data_epoch_not_null","n","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc","2166dcdf53649c55e74762e10e763d2da0d14c712e80cc5f6fb142205c470dbc"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_floor_match_not_null","n","59ee890efdb1e342d51d6352e34cbbc706388b84b4b8ab09a7a423635f93221d","59ee890efdb1e342d51d6352e34cbbc706388b84b4b8ab09a7a423635f93221d"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_match_check","c","2e26515f8219acd2a37b6c90c844a24eed9fa9ef2536fb3f25b73e212bc649e2","2e26515f8219acd2a37b6c90c844a24eed9fa9ef2536fb3f25b73e212bc649e2"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_observation_fk","f","c3b885df4b991fe319bfd9d989115e00b02ec7f070bfea9b0904553a7299f242","f8dbb814957f803e99173ae4581b14fe353cb46b2ee0331681802f735157ae20"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_observation_id_not_null","n","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95","795524d86c8b827b2c9c048ac90c50f82aac562d912085a0fe3c178ef4735e95"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_owner_id_not_null","n","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753","135212eba2d2238001cf8fbd35efb38796adefa25da6cf660750585b752a3753"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_place_fk","f","de053ed05365527d65a7572833cb492cfe1885b3e55629be3907f9499561d3f5","b42c5feaffa77ed187e95f26396fb908bd445929e6cc3031fb904956146c72f5"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_place_id_not_null","n","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534","65181f33b7f975ba6ed7d6c6aeb2b23defaebbe2b285745883287b742b341534"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_region_match_not_null","n","37fc217a675f7b66f71fe2321cadc1c37cb5094754fe2182d38da77c2bc6568e","37fc217a675f7b66f71fe2321cadc1c37cb5094754fe2182d38da77c2bc6568e"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_rights_fk","f","e92e7d05828517209e2d15b8c7be88108b35ad756070bf653d1734e315c91812","42c5b762805239a0ae6b2e0ded9362a0662666b98d0baf9e610049615a9b08b6"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_rights_id_not_null","n","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a","66f107e6211bd67b75be4f6f3681b84787a0a1d15708bbc2cf17de148aa5184a"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_selection_context_id_not_null","n","64311730bc2da5cdafb6b02adac7af00cd78cc23a1cd2addcd31c171ae834633","64311730bc2da5cdafb6b02adac7af00cd78cc23a1cd2addcd31c171ae834633"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_selection_context_kind_not_null","n","dabb690a0f81f2006661d72f1057d548ff241d144dd1935806f094384ec7a32d","dabb690a0f81f2006661d72f1057d548ff241d144dd1935806f094384ec7a32d"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_selection_context_revision_not_null","n","c19e816d49f5e35220bc75a241df6f07d09ea132a14370f16b6486fbfcd295b9","c19e816d49f5e35220bc75a241df6f07d09ea132a14370f16b6486fbfcd295b9"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_source_job_fk","f","faf6faf0d49a215a171cea62f93df485e3a06c08f31feaeee3af16b5ad3f7753","3f58b37504345b389218ec90c3380d3da7782df2311904a42a101d9b59bdde48"),
        new Constraint("pinpop.place_selection_bindings","place_selection_bindings_unit_match_not_null","n","58f8ed16a334f554009d3575110de93abe8c2eee07adac505db47e96eed9b580","58f8ed16a334f554009d3575110de93abe8c2eee07adac505db47e96eed9b580"),
        new Constraint("pinpop.saved_place_card_batch_requests","saved_place_card_batch_requests_neutral_rights_fk","f","3e9f156209e0d842b0190fb31af152c915160baf1290f69373a7d37cd820f003","8cfdf8a83af8e4c46835c2dfe615a5b20e6f12cbc4c2149c208028f79f91ebb8"),
        new Constraint("pinpop.saved_place_card_batch_requests","saved_place_card_batch_requests_schema_check","c","432c3bdaee8b30c33ea67eecd3d2bc911c77cc69ee267642466e8d3bb80b9bc2","432c3bdaee8b30c33ea67eecd3d2bc911c77cc69ee267642466e8d3bb80b9bc2"),
        new Constraint("pinpop.saved_place_library_mutation_requests","saved_place_library_mutation_requests_neutral_rights_fk","f","3e9f156209e0d842b0190fb31af152c915160baf1290f69373a7d37cd820f003","8cfdf8a83af8e4c46835c2dfe615a5b20e6f12cbc4c2149c208028f79f91ebb8"),
        new Constraint("pinpop.saved_place_library_mutation_requests","saved_place_library_mutation_requests_neutral_shape","c","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799"),
        new Constraint("pinpop.user_place_card_sources","user_place_card_sources_annotation_check","c","93d549103df0e3b9eb6d7e42d09d263c3367ae70fcd8162261f9680eb43039cd","93d549103df0e3b9eb6d7e42d09d263c3367ae70fcd8162261f9680eb43039cd"),
        new Constraint("pinpop.user_place_card_sources","user_place_card_sources_neutral_card_fk","f","d08a2c5b9ab425b761787f473d5e6914ba92264f81aa41bbbdd781fb725f58a0","abdcbb4941053d776621af0b9dc345b3952b23af494fc2d9990c827c7788e044"),
        new Constraint("pinpop.user_place_card_sources","user_place_card_sources_neutral_observation_fk","f","0255d3637c8b38ca433c8a3822f1dfb270add2ff8a69b94f823b1a43b123e133","35655bd64388fbc45b2dad0bd5fe1389f4bd3f6f1a0e9eb2ebfafcec550e0ca4"),
        new Constraint("pinpop.user_place_card_sources","user_place_card_sources_origin_check","c","ccd088b11845b8a11b03748453d4ee4e1627d910f845549aeecb5548079b5893","ccd088b11845b8a11b03748453d4ee4e1627d910f845549aeecb5548079b5893"),
        new Constraint("pinpop.user_place_cards","user_place_cards_neutral_card_uq","u","578484c84103d7f21d1669b1553560db85f5ef37ed77355ee0dd2b156136d830","578484c84103d7f21d1669b1553560db85f5ef37ed77355ee0dd2b156136d830"),
        new Constraint("pinpop.user_place_cards","user_place_cards_neutral_identity_uq","u","ac11819e4ebc366c8a1c3d787d7ada455b6b6c89500c3a6a1e760540fb99dc26","ac11819e4ebc366c8a1c3d787d7ada455b6b6c89500c3a6a1e760540fb99dc26"),
        new Constraint("pinpop.user_place_cards","user_place_cards_neutral_observation_fk","f","0255d3637c8b38ca433c8a3822f1dfb270add2ff8a69b94f823b1a43b123e133","35655bd64388fbc45b2dad0bd5fe1389f4bd3f6f1a0e9eb2ebfafcec550e0ca4"),
        new Constraint("pinpop.user_place_cards","user_place_cards_neutral_place_fk","f","2c14cb895102c4dbdbc8a3a23cb062fd3ea2a973c231b1be14c636d80373d639","3872c62ad2fe083544d0d5170f32093345bd2d2dde1cba8c22b7855464aa255b"),
        new Constraint("pinpop.user_place_cards","user_place_cards_origin_check","c","15d58ddafb7b34ebcb104324b9f5445481c65decaf46c5b196754b75161ff2b8","15d58ddafb7b34ebcb104324b9f5445481c65decaf46c5b196754b75161ff2b8"),
        new Constraint("pinpop.user_place_cards","user_place_cards_selected_information_origin_check","c","83174cca27a01f474509a76d70fd4120ff2d8b76753a6e0346ce7e0c13cd71d7","83174cca27a01f474509a76d70fd4120ff2d8b76753a6e0346ce7e0c13cd71d7"),
        new Constraint("pinpop.user_place_course_requests","user_place_course_requests_neutral_rights_fk","f","3e9f156209e0d842b0190fb31af152c915160baf1290f69373a7d37cd820f003","8cfdf8a83af8e4c46835c2dfe615a5b20e6f12cbc4c2149c208028f79f91ebb8"),
        new Constraint("pinpop.user_place_course_requests","user_place_course_requests_neutral_shape","c","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799"),
        new Constraint("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_card_origin_fk","f","354ac1be77f62d969f0e8ef91c42875f60609662ea986a383539fd8d7b83b89a","086bb48368a6b562567940be2fb07dcbd68e9e704980c03b8625a32718859a02"),
        new Constraint("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_neutral_card_fk","f","d08a2c5b9ab425b761787f473d5e6914ba92264f81aa41bbbdd781fb725f58a0","abdcbb4941053d776621af0b9dc345b3952b23af494fc2d9990c827c7788e044"),
        new Constraint("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_neutral_reward_fk","f","ac9f02f4dd9b3fb9dcf9dd73b425607657fcca706240b0fff962ad59e35ef151","23a810053bc27c0c56657acb2c1842d7bd10b7d31a100c56b508230572826c9c"),
        new Constraint("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_place_check","c","655160c3f6a42ba428af633f9bd1b695974e100480a7eaba8fc642196c1ac8df","655160c3f6a42ba428af633f9bd1b695974e100480a7eaba8fc642196c1ac8df"),
        new Constraint("pinpop.user_place_visit_mutation_requests","user_place_visit_mutation_requests_neutral_rights_fk","f","3e9f156209e0d842b0190fb31af152c915160baf1290f69373a7d37cd820f003","8cfdf8a83af8e4c46835c2dfe615a5b20e6f12cbc4c2149c208028f79f91ebb8"),
        new Constraint("pinpop.user_place_visit_mutation_requests","user_place_visit_mutation_requests_neutral_shape","c","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799","bbd8470bcaeb1333c45b8d14574010451c4f19218f6dff0b7bac463a9a04a799"),
        new Constraint("pinpop.user_sources","user_sources_content_type_check","c","5eabc0c9c13bf679de68f877ef86da86fbe6c9860857a152afd77edee70287f9","5eabc0c9c13bf679de68f877ef86da86fbe6c9860857a152afd77edee70287f9"),
        new Constraint("pinpop.user_sources","user_sources_event_uq","u","68d05a37842605abdf12967d0efc645a4d19e7db3018e74ac3c74103f207cf6b","68d05a37842605abdf12967d0efc645a4d19e7db3018e74ac3c74103f207cf6b"),
        new Constraint("pinpop.user_sources","user_sources_neutral_place_fk","f","2c14cb895102c4dbdbc8a3a23cb062fd3ea2a973c231b1be14c636d80373d639","3872c62ad2fe083544d0d5170f32093345bd2d2dde1cba8c22b7855464aa255b"),
        new Constraint("pinpop.user_sources","user_sources_normalized_url_check","c","7e37221c425a3bab61349c0a7ea7a9f0bd497ee2d180d4801c85d7f663e64823","7e37221c425a3bab61349c0a7ea7a9f0bd497ee2d180d4801c85d7f663e64823"),
        new Constraint("pinpop.user_sources","user_sources_platform_check","c","386f23e089cf104be241fe25e4d2c5ce9faef79e8fc70016c336f46c3c1d2025","386f23e089cf104be241fe25e4d2c5ce9faef79e8fc70016c336f46c3c1d2025"),
        new Constraint("pinpop.user_sources","user_sources_preview_shape_check","c","8ede8d376d73d07e312b7cf18cc766f8d856f48f6b9616224ba503c9b9b3839f","8ede8d376d73d07e312b7cf18cc766f8d856f48f6b9616224ba503c9b9b3839f"));
    private record LegacyConstraint(String version,String hash,String qualifiedHash) {}
    // Static predecessor fingerprints measured from the immutable V1..V25 SQL on PostgreSQL 18.4.
    // New V26 names are markers; existing names must retain the definition for successful history.
    private static final java.util.Map<CheckKey,List<LegacyConstraint>> PRE_V26_CONSTRAINTS=java.util.Map.ofEntries(
        java.util.Map.entry(new CheckKey("pinpop.extraction_job_results","extraction_job_results_profile_check"),List.of(new LegacyConstraint("13","032bada4d76b977bcacd4d695487cd1448ba72e7bd3c63ca4dba734947a6a442","032bada4d76b977bcacd4d695487cd1448ba72e7bd3c63ca4dba734947a6a442"))),
        java.util.Map.entry(new CheckKey("pinpop.extraction_jobs","extraction_jobs_result_profile_check"),List.of(new LegacyConstraint("13","a1a761ab37197a9fc16e7ec37231dfe00351ecdfc86c6fb542862ea663098178","a1a761ab37197a9fc16e7ec37231dfe00351ecdfc86c6fb542862ea663098178"))),
        java.util.Map.entry(new CheckKey("pinpop.myhome_activity","myhome_activity_source"),List.of(new LegacyConstraint("16","8aa4715f8d7f46115318bdd271b09425ead4bc150659508cf063685c52f98207","8aa4715f8d7f46115318bdd271b09425ead4bc150659508cf063685c52f98207"))),
        java.util.Map.entry(new CheckKey("pinpop.saved_place_card_batch_requests","saved_place_card_batch_requests_schema_check"),List.of(new LegacyConstraint("3","4ca000cd9bf2d8a5e059ead94d8140d1d6ef347d5a2ede2f502d982d538da3bd","4ca000cd9bf2d8a5e059ead94d8140d1d6ef347d5a2ede2f502d982d538da3bd"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_card_sources","user_place_card_sources_annotation_check"),List.of(new LegacyConstraint("20","ee216c220e70ed76be0ddf9c0b6c2ed4db70a237284456b07e4bde365eb133a2","ee216c220e70ed76be0ddf9c0b6c2ed4db70a237284456b07e4bde365eb133a2"),new LegacyConstraint("14","4c0c9ef2704b5567716f88da6d857f803890ca1c0598b0e77ee43e260459a421","4c0c9ef2704b5567716f88da6d857f803890ca1c0598b0e77ee43e260459a421"),new LegacyConstraint("13","2791e315cd1601f5b07583dddfc038c03c9cf2034175056ce2052724cb79cbc6","2791e315cd1601f5b07583dddfc038c03c9cf2034175056ce2052724cb79cbc6"),new LegacyConstraint("5","0362d5a3b1b95e8954d07b365212a214af4d3e0b63a364faadedb3cbc6d6eacf","0362d5a3b1b95e8954d07b365212a214af4d3e0b63a364faadedb3cbc6d6eacf"),new LegacyConstraint("3","035eb89c198682ce8dd1f10d34c76f103439d4245ac5a49b82f1bdd6abd31a98","035eb89c198682ce8dd1f10d34c76f103439d4245ac5a49b82f1bdd6abd31a98"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_card_sources","user_place_card_sources_origin_check"),List.of(new LegacyConstraint("14","ee29c4224f692e9b1aee071125fc89042e5df89c08b38ffd308db8dc46425c22","ee29c4224f692e9b1aee071125fc89042e5df89c08b38ffd308db8dc46425c22"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_cards","user_place_cards_origin_check"),List.of(new LegacyConstraint("14","68d3f311af4ceea9944cac3000743869412cfa7bd8bf285ee854a5618bf0f202","68d3f311af4ceea9944cac3000743869412cfa7bd8bf285ee854a5618bf0f202"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_cards","user_place_cards_selected_information_origin_check"),List.of(new LegacyConstraint("15","57f614c9c301c1de0923db18ea4eabb3076f507f181ea1cad9079d0266f60971","57f614c9c301c1de0923db18ea4eabb3076f507f181ea1cad9079d0266f60971"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_card_origin_fk"),List.of(new LegacyConstraint("19","aca21bae3f2e717c092572b8dfc109fdb2674345237124f6a56e273a193a61a1","280b66258c5a8b6707b63c31c5c39cea2f12bcf400d28a7e7dae05587e1757af"))),
        java.util.Map.entry(new CheckKey("pinpop.user_place_visit_daily_claims","user_place_visit_daily_claims_place_check"),List.of(new LegacyConstraint("19","e56bf830d480142246c5355184cd5edb1d30ca2640a4a140f98cfe7084defb5d","e56bf830d480142246c5355184cd5edb1d30ca2640a4a140f98cfe7084defb5d"))),
        java.util.Map.entry(new CheckKey("pinpop.user_sources","user_sources_content_type_check"),List.of(new LegacyConstraint("19","386bffce80eb3385a91cc5fcc2abd56053583f9a48aedcb7ec5b2db2a1d0174b","386bffce80eb3385a91cc5fcc2abd56053583f9a48aedcb7ec5b2db2a1d0174b"),new LegacyConstraint("3","a93796ac257ad4adf7e217a2391443308adc1e2d36d7b314cbd8ca772a9f486d","a93796ac257ad4adf7e217a2391443308adc1e2d36d7b314cbd8ca772a9f486d"))),
        java.util.Map.entry(new CheckKey("pinpop.user_sources","user_sources_normalized_url_check"),List.of(new LegacyConstraint("19","bddf68d6ec5e8a2c8b37fdc86916c333d68843be46f15d222227146bdaa8dba5","bddf68d6ec5e8a2c8b37fdc86916c333d68843be46f15d222227146bdaa8dba5"),new LegacyConstraint("3","952e147ec377a3990ef48d514bb95a3c76cc5471de63f19d4c426b88aa603ba8","952e147ec377a3990ef48d514bb95a3c76cc5471de63f19d4c426b88aa603ba8"))),
        java.util.Map.entry(new CheckKey("pinpop.user_sources","user_sources_platform_check"),List.of(new LegacyConstraint("19","1ff1355edf054edf0973544ebd0d4bfcea0825d10d368bf7a167a28d08f10a62","1ff1355edf054edf0973544ebd0d4bfcea0825d10d368bf7a167a28d08f10a62"),new LegacyConstraint("3","5dc32f48c2761b58d5d265a82cab85adbbd3f2621f45a30eddba759094478664","5dc32f48c2761b58d5d265a82cab85adbbd3f2621f45a30eddba759094478664"))),
        java.util.Map.entry(new CheckKey("pinpop.user_sources","user_sources_preview_shape_check"),List.of(new LegacyConstraint("19","c16b17f6984d4780dd912f16eed08c3043d9e232fcc03e87f86290aebbb6fca4","c16b17f6984d4780dd912f16eed08c3043d9e232fcc03e87f86290aebbb6fca4"),new LegacyConstraint("3","9b0463c94f3d1c1230d0dcfb53ea36fb2f50ffc86884928d1b6e84380097974f","9b0463c94f3d1c1230d0dcfb53ea36fb2f50ffc86884928d1b6e84380097974f"))));
    private static final List<String> SHARED_TABLES=List.of("pinpop.naver_public_places","pinpop.naver_public_place_observations");
    private static final List<Shape> SHARED_SHAPES=List.of(
        new Shape("pinpop.naver_public_place_observations","id","uuid",true,null),
        new Shape("pinpop.naver_public_place_observations","public_place_id","uuid",true,null),
        new Shape("pinpop.naver_public_place_observations","name","text",true,null),
        new Shape("pinpop.naver_public_place_observations","road_address","text",false,null),
        new Shape("pinpop.naver_public_place_observations","lot_address","text",false,null),
        new Shape("pinpop.naver_public_place_observations","provider_category_raw","text",false,null),
        new Shape("pinpop.naver_public_place_observations","library_category","text",true,null),
        new Shape("pinpop.naver_public_place_observations","category_policy_version","text",true,null),
        new Shape("pinpop.naver_public_place_observations","longitude","numeric(18,15)",false,null),
        new Shape("pinpop.naver_public_place_observations","latitude","numeric(18,15)",false,null),
        new Shape("pinpop.naver_public_place_observations","coordinate_kind","text",false,null),
        new Shape("pinpop.naver_public_place_observations","website_url","text",false,null),
        new Shape("pinpop.naver_public_place_observations","observed_place_url","text",false,null),
        new Shape("pinpop.naver_public_place_observations","observation_digest","bytea",true,null),
        new Shape("pinpop.naver_public_place_observations","observed_at","timestamp with time zone",true,null),
        new Shape("pinpop.naver_public_place_observations","rights_profile_id","text",true,null),
        new Shape("pinpop.naver_public_place_observations","rights_profile_digest","bytea",true,null),
        new Shape("pinpop.naver_public_place_observations","effective_field_allowlist","text[]",true,null),
        new Shape("pinpop.naver_public_place_observations","valid_until","timestamp with time zone",true,null),
        new Shape("pinpop.naver_public_place_observations","retention_deadline","timestamp with time zone",true,null),
        new Shape("pinpop.naver_public_places","id","uuid",true,null),
        new Shape("pinpop.naver_public_places","key_version","text",true,null),
        new Shape("pinpop.naver_public_places","normalized_title","text",true,null),
        new Shape("pinpop.naver_public_places","address_kind","text",true,null),
        new Shape("pinpop.naver_public_places","normalized_full_address","text",true,null),
        new Shape("pinpop.naver_public_places","current_observation_id","uuid",false,null),
        new Shape("pinpop.naver_public_places","current_observed_at","timestamp with time zone",false,null),
        new Shape("pinpop.place_identities","public_place_id","uuid",false,null),
        new Shape("pinpop.place_observations","public_observation_id","uuid",false,null),
        new Shape("pinpop.place_observations","map_action_evidence_kind","text",false,null),
        new Shape("pinpop.place_observations","identity_scheme","text",false,null)
    );
    private static final List<Constraint> SHARED_CONSTRAINTS=List.of(
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_address_check","c","6438d5882047124a3e202912d7fc682042fe6285e68f17ba65310c2ce22cce30","6438d5882047124a3e202912d7fc682042fe6285e68f17ba65310c2ce22cce30"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_category_check","c","dda137e35c468286743aaf9c2e4ea2bba2ac56d600256226a94023287723f108","dda137e35c468286743aaf9c2e4ea2bba2ac56d600256226a94023287723f108"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_coordinate_check","c","f941bbe520206010f35964abf2ce89d4083c87ce32f1c46a5efa283c6d447087","f941bbe520206010f35964abf2ce89d4083c87ce32f1c46a5efa283c6d447087"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_fields_check","c","101141fa4b82969f9342650af919849e0ec40e5342f5fba50766d0f4b33df468","101141fa4b82969f9342650af919849e0ec40e5342f5fba50766d0f4b33df468"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_identity_uq","u","56644fbffd6eedb21cb186f2b9706b51ef70da745e7181356998a65dde74f88c","56644fbffd6eedb21cb186f2b9706b51ef70da745e7181356998a65dde74f88c"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_snapshot_uq","u","a6e69aa683533f04977e94ac7334bd9b8cf031a6eba3d9eebe466eed2a626a35","a6e69aa683533f04977e94ac7334bd9b8cf031a6eba3d9eebe466eed2a626a35"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_time_check","c","1f4439c59579ccb496aa79d9022422cbed87452f3e4e23bb09259324ded81a5f","1f4439c59579ccb496aa79d9022422cbed87452f3e4e23bb09259324ded81a5f"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_observations_url_check","c","866a407762294e1b012ff0b38917e5f6dfbf23a680a6184ad83c8387d5c417ca","866a407762294e1b012ff0b38917e5f6dfbf23a680a6184ad83c8387d5c417ca"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observati_effective_field_allowlist_not_null","n","3448958f3c651ca6762a4cf215f9510c4d4602d759243fb30523a1899b9e4712","3448958f3c651ca6762a4cf215f9510c4d4602d759243fb30523a1899b9e4712"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observation_category_policy_version_not_null","n","75da0dbcdb2586eff412bf0a9616fb9c96a4f53df2fa2eaad06c660afd7ce120","75da0dbcdb2586eff412bf0a9616fb9c96a4f53df2fa2eaad06c660afd7ce120"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_category_policy_version_check","c","ccc5f9ce5e156d2d3bb2d0452747bb88f41693202ecf6bd88dc7387d1047ee96","ccc5f9ce5e156d2d3bb2d0452747bb88f41693202ecf6bd88dc7387d1047ee96"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_library_category_check","c","d84c345aaad985a699552259064bf81afb3385cb0d11853d5f9189b1a0e92970","d84c345aaad985a699552259064bf81afb3385cb0d11853d5f9189b1a0e92970"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_library_category_not_null","n","38f1aa038a60e60c38debe5e260d570637a1adb42af4df5ecaf0353e5c8937e8","38f1aa038a60e60c38debe5e260d570637a1adb42af4df5ecaf0353e5c8937e8"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_name_check","c","3d07464e6d49007ddc328f93a539e4ce0effb28d78968a4c67cd15fad5e43156","3d07464e6d49007ddc328f93a539e4ce0effb28d78968a4c67cd15fad5e43156"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_name_not_null","n","2de18fe30b89709c9ff79c7f93fabe08ce27ba81484cce0371766fa6549377a4","2de18fe30b89709c9ff79c7f93fabe08ce27ba81484cce0371766fa6549377a4"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_observation_digest_check","c","e14ba866bceb6d52b8eebdefc28d7d0f8761c8bee7ba08e8bf6f8e77877445f7","e14ba866bceb6d52b8eebdefc28d7d0f8761c8bee7ba08e8bf6f8e77877445f7"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_observation_digest_not_null","n","f800678f1f1c0afd2ae75cf862fb07a780ae586edc7808fbe9eec082d2ea3c24","f800678f1f1c0afd2ae75cf862fb07a780ae586edc7808fbe9eec082d2ea3c24"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_observed_at_check","c","4bb3dc340115a09fe7fd68598d37ff970db6a0c60161a6ec0dc21df18ef912d9","4bb3dc340115a09fe7fd68598d37ff970db6a0c60161a6ec0dc21df18ef912d9"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_observed_at_not_null","n","df54c3ea482b76e67adaecdcbc03c5e9b6bc0450b10b130dfbee14b158668e77","df54c3ea482b76e67adaecdcbc03c5e9b6bc0450b10b130dfbee14b158668e77"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_public_place_id_fkey","f","e62c8ba3bfd48a112767c2e1a960d7b49680329b948d7ffe40db80d0815f793b","82a5a0eb20128746076674804aca48e7266ee618a08c74be8c1fefb9cbada36b"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_public_place_id_not_null","n","126fa98ff5a66a57d5ca26129dd3c0a2fd4df56717b4f141d1f20526c89f5d6c","126fa98ff5a66a57d5ca26129dd3c0a2fd4df56717b4f141d1f20526c89f5d6c"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_retention_deadline_not_null","n","619885d5afa5e2876803f9ff1c8a2081fc691140172971641ea6effd2c010e41","619885d5afa5e2876803f9ff1c8a2081fc691140172971641ea6effd2c010e41"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_rights_profile_digest_check","c","66a12b7d1bd299106d67d66002259ca52115b78af2fd837d2c12af39315f3af4","66a12b7d1bd299106d67d66002259ca52115b78af2fd837d2c12af39315f3af4"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_rights_profile_digest_not_null","n","75572f9b58680d226a42f64f915d4346207b7b11228e5580d1c4f0457b3ba408","75572f9b58680d226a42f64f915d4346207b7b11228e5580d1c4f0457b3ba408"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_rights_profile_id_check","c","c8c27ad75b2bff41edb40186113d32c2b4ac1c31b8e2d528730a7a7cc776dee1","c8c27ad75b2bff41edb40186113d32c2b4ac1c31b8e2d528730a7a7cc776dee1"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_rights_profile_id_not_null","n","af12e9efb51080aecbed43b75b88c5573764869e8c6a2c5a90544bac48262876","af12e9efb51080aecbed43b75b88c5573764869e8c6a2c5a90544bac48262876"),
        new Constraint("pinpop.naver_public_place_observations","naver_public_place_observations_valid_until_not_null","n","0e00c2a74e27aa7bfb653692239ce7816cbf92e928285d2cba48a7070799558d","0e00c2a74e27aa7bfb653692239ce7816cbf92e928285d2cba48a7070799558d"),
        new Constraint("pinpop.naver_public_places","naver_public_places_address_kind_check","c","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5","03f442c36ff365a31288ff9e3e492f5efd3c396bb07ac960bc05b3fc2bdb31e5"),
        new Constraint("pinpop.naver_public_places","naver_public_places_address_kind_not_null","n","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475","3a9b319ee711169b080ff73aa0fe3b17d6dc37ca6f51e918a495ac9517bf1475"),
        new Constraint("pinpop.naver_public_places","naver_public_places_current_check","c","0c7f5aeff7f7f57ffe5878657f48c01b26b6527df279a758e2b77f9fa760077a","0c7f5aeff7f7f57ffe5878657f48c01b26b6527df279a758e2b77f9fa760077a"),
        new Constraint("pinpop.naver_public_places","naver_public_places_current_fk","f","163714f4515ef3db50d15f61c37cd3ab85907748e4b708dfc4f43593e12677bb","a5f3098f354b16aa8b66583880ebae49df4efecb2b9c4398d01bb6eb77ab2cc6"),
        new Constraint("pinpop.naver_public_places","naver_public_places_id_check","c","ae327232e40e00399dae7e2351c6218ca46c3eb0512337fd7ae92f00fb93b1e0","ae327232e40e00399dae7e2351c6218ca46c3eb0512337fd7ae92f00fb93b1e0"),
        new Constraint("pinpop.naver_public_places","naver_public_places_id_not_null","n","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a","6d7506d8233cbea9d9fe6b8d8f27f360db0fbffb967f9b95f57bf6ecda6cbe3a"),
        new Constraint("pinpop.naver_public_places","naver_public_places_key_version_check","c","64bcc7eb539720fe6ff780fd13fe67d1bc39bf12c2f87e721795c292ce254ebe","64bcc7eb539720fe6ff780fd13fe67d1bc39bf12c2f87e721795c292ce254ebe"),
        new Constraint("pinpop.naver_public_places","naver_public_places_key_version_not_null","n","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10","e098a9570ada1e923f4a04a0027990a7f14814a47bfd56c016af007cb4735d10"),
        new Constraint("pinpop.naver_public_places","naver_public_places_normalized_full_address_check","c","79f53b36409a75c7cf005baedb82e35a712e2d075d890a751f415ea1c752a19e","79f53b36409a75c7cf005baedb82e35a712e2d075d890a751f415ea1c752a19e"),
        new Constraint("pinpop.naver_public_places","naver_public_places_normalized_full_address_not_null","n","200ec0cf69de15c65abf28b80db8f126f26a9f110216da1f1b1ced7a3f8235bf","200ec0cf69de15c65abf28b80db8f126f26a9f110216da1f1b1ced7a3f8235bf"),
        new Constraint("pinpop.naver_public_places","naver_public_places_normalized_title_check","c","dd8bb5d4411951086efb7b1e9100b2248511bf5cc66eccab04b30d81ffaccd00","dd8bb5d4411951086efb7b1e9100b2248511bf5cc66eccab04b30d81ffaccd00"),
        new Constraint("pinpop.naver_public_places","naver_public_places_normalized_title_not_null","n","a05b24a67128c1830ed336477a9cf2bf611e10d605983b2e7854fb9f13884e6e","a05b24a67128c1830ed336477a9cf2bf611e10d605983b2e7854fb9f13884e6e"),
        new Constraint("pinpop.naver_public_places","naver_public_places_pkey","p","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5","8c8464f42472e42ee190fc91ca8db79b5351d3a4609040516578d229c56f6fa5"),
        new Constraint("pinpop.naver_public_places","naver_public_places_tuple_uq","u","7276c7ecd3e9c0750466872cc5565eda64f82dfba84625c10be5d459846c26c8","7276c7ecd3e9c0750466872cc5565eda64f82dfba84625c10be5d459846c26c8"),
        new Constraint("pinpop.place_identities","place_identities_public_owner_uq","u","dee59cc04127a46a4ff99bd0b7c212e3fabfb622fb7830d0ba3a409d9f0f70d1","dee59cc04127a46a4ff99bd0b7c212e3fabfb622fb7830d0ba3a409d9f0f70d1"),
        new Constraint("pinpop.place_identities","place_identities_public_place_id_fkey","f","ee87b33494289c6afc6cb74c1b0568edd7cd8bcb936e66746bcb0a190f9c90ed","6d25fed75ec4775000221c60218cd02c84c4ee0b9e11eb615a28f043656c1695"),
        new Constraint("pinpop.place_observations","place_observations_identity_scheme_check","c","f6484a7aa8ada66bad6a707f7fa49b6d6295b329a74b2f0208b792f4c4155028","f6484a7aa8ada66bad6a707f7fa49b6d6295b329a74b2f0208b792f4c4155028"),
        new Constraint("pinpop.place_observations","place_observations_map_action_evidence_kind_check","c","1e2ce2cca87ab04faa67c633edbfe09ba38404296c60530f7d15bb5a24978288","1e2ce2cca87ab04faa67c633edbfe09ba38404296c60530f7d15bb5a24978288"),
        new Constraint("pinpop.place_observations","place_observations_public_observation_id_fkey","f","367b3c51d4236919a86ecec04cd6df0f83c97149b5e326e2e4ca921c327e2e89","92c9a2b2d97244a93d8052324bc038976b85d4e863aea5f3ccb9de07ada9c2b1")
    );
    private static final List<Shape> BOOKMARK_SHAPES = List.of(
        new Shape("pinpop.place_observation_rights","bookmark_policy_revision","text",false,null),
        new Shape("pinpop.place_observations","bookmark_policy_revision","text",false,null),
        new Shape("pinpop.place_observations","bookmark_public_observation_id","uuid",false,null),
        new Shape("pinpop.saved_place_card_batch_requests","bookmark_policy_revision","text",false,null)
    );
    private static final List<Constraint> BOOKMARK_CONSTRAINTS = List.of(
        new Constraint("pinpop.place_observation_rights","place_observation_rights_bookmark_policy_revision_fkey","f","3e866a00acd862c1284721aed9a4999fee7632914448bbaf190e3207a50d2b86","6f8d4e5723449fb8e9a61d34d3d562008b5367560cec0d9b47c4c0632606a9a5"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_bookmark_uq","u","bd8df14c71a9b7bde575e6d9b3557b650608eb2762c595b8311d4cd907dfbdad","bd8df14c71a9b7bde575e6d9b3557b650608eb2762c595b8311d4cd907dfbdad"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_bundle_check","c","5cdb5cdec386e9046973cbab516ab088f1b8037080408d87774e0575061fcd6d","5cdb5cdec386e9046973cbab516ab088f1b8037080408d87774e0575061fcd6d"),
        new Constraint("pinpop.place_observation_rights","place_observation_rights_time_check","c","456c75a7754c0bc16dced3c894cd36888ad584aa97e0e6cb0ff01507c0d4bcb5","456c75a7754c0bc16dced3c894cd36888ad584aa97e0e6cb0ff01507c0d4bcb5"),
        new Constraint("pinpop.place_observations","place_observations_bookmark_public_fk","f","676e5c384a5ce632ffdac30771730cc47f63786b2e72d0c5b8a4c44fc8a4a3d8","845713beddf28642b95e32ac9b8193cffd617cee96b22e033e87e95f951dac65"),
        new Constraint("pinpop.place_observations","place_observations_bookmark_rights_fk","f","c0ac665c4239f8ca11bb64888606be6edc7e2b5343e005ca9c9a9b07f8a7b3ce","a3538584c8ce51dd833b3396ab87b1ce3bd3fd42cb324e3057614e46c7ebf9c8"),
        new Constraint("pinpop.place_observations","place_observations_bookmark_shape","c","a511699dc80ff0c2a6311b8ee9ed1905536c97322c80743a0b734a9096a69b7b","a511699dc80ff0c2a6311b8ee9ed1905536c97322c80743a0b734a9096a69b7b"),
        new Constraint("pinpop.place_observations","place_observations_evidence_kind_check","c","58a70901dbdcbb25d01b3701a78c305f6e75cf9fbc85d4c830ac05563dbe23b4","58a70901dbdcbb25d01b3701a78c305f6e75cf9fbc85d4c830ac05563dbe23b4"),
        new Constraint("pinpop.place_observations","place_observations_identity_scheme_check","c","a8c56812d8449f99875a645e04fac90119b989ae17728352bf33facf0b728c86","a8c56812d8449f99875a645e04fac90119b989ae17728352bf33facf0b728c86"),
        new Constraint("pinpop.place_observations","place_observations_map_action_evidence_kind_check","c","1f86b2db2b9c70b4b85c09bc45bfadf02b119201e6b71e20a70704814ef6562a","1f86b2db2b9c70b4b85c09bc45bfadf02b119201e6b71e20a70704814ef6562a"),
        new Constraint("pinpop.saved_place_card_batch_requests","saved_place_card_batch_requests_schema_check","c","ae7fe62cc751f86e2f5bcb165e1b9a8d1fb3b652a3f33dc5106889b6a7490273","ae7fe62cc751f86e2f5bcb165e1b9a8d1fb3b652a3f33dc5106889b6a7490273"),
        new Constraint("pinpop.saved_place_card_batch_requests","saved_place_card_requests_bookmark_rights_fk","f","a403d29db3f4ee307bc923990a5d5b436542c8d91533506cda85f9ddad2940fa","f5f573f6abecccd91acb6f5d6dd586c9a67341564c6cd229dda90dbbf7654902")
    );
    @Override public List<String> requiredRelations(){return List.of();}
    @Override public Snapshot snapshot(ReadinessContext context)throws java.sql.SQLException {
        boolean migrated=context.migrationSucceeded("26");
        boolean courseEpoch=context.migrationSucceeded("29");
        boolean shared=context.migrationSucceeded("30");
        boolean servicePolicy=context.migrationSucceeded("32");
        boolean bookmark=context.migrationSucceeded("52");
        if (bookmark && (!servicePolicy || !context.migrationSucceeded("51"))) throw new SchemaProbeException();
        if(servicePolicy&&(!shared||!context.migrationSucceeded("31")))throw new SchemaProbeException();
        if(shared&&!courseEpoch)throw new SchemaProbeException();
        if(!shared&&!context.probe(new CatalogProbeRequest(SHARED_TABLES,SHARED_SHAPES.stream().filter(c->!SHARED_TABLES.contains(c.relation())).map(c->new ColumnKey(c.relation(),c.name())).toList(),List.of())).isEmpty())throw new SchemaProbeException();
        if(courseEpoch&&(!migrated||!context.migrationSucceeded("27")||!context.migrationSucceeded("28")))throw new SchemaProbeException();
        if(!migrated) {
            var marker=context.probe(new CatalogProbeRequest(TABLES,
                SHAPES.stream().filter(s->!TABLES.contains(s.relation())).map(s->new ColumnKey(s.relation(),s.name())).toList(),
                CONSTRAINTS.stream().filter(c->!TABLES.contains(c.relation())).map(c->new CheckKey(c.relation(),c.name())).toList()));
            if(!marker.relations().isEmpty()||!marker.columns().isEmpty())throw new SchemaProbeException();
            for(var entry:PRE_V26_CONSTRAINTS.entrySet()) {
                if(entry.getValue().stream().anyMatch(c->context.migrationSucceeded(c.version()))&&marker.checks().stream().noneMatch(c->c.key().equals(entry.getKey())))throw new SchemaProbeException();
            }
            for(var actual:marker.checks()) {
                var history=PRE_V26_CONSTRAINTS.get(actual.key());
                if(history==null)throw new SchemaProbeException();
                var expected=history.stream().filter(c->context.migrationSucceeded(c.version())).findFirst().orElseThrow(SchemaProbeException::new);
                var kind=CONSTRAINTS.stream().filter(c->c.relation().equals(actual.key().relation())&&c.name().equals(actual.key().constraint())).findFirst().orElseThrow(SchemaProbeException::new).kind();
                if(!kind.equals(actual.kind())||!actual.validated()||!actual.enforced()||(!expected.hash().equals(actual.definitionSha256())&&!expected.qualifiedHash().equals(actual.definitionSha256())))throw new SchemaProbeException();
            }
            return Snapshot.of(this);
        }
        var priorConstraints=java.util.stream.Stream.concat(CONSTRAINTS.stream(),shared?SHARED_CONSTRAINTS.stream():java.util.stream.Stream.<Constraint>empty()).map(c->courseEpoch
            &&c.relation().equals("pinpop.user_place_course_requests")&&c.name().equals("user_place_course_requests_neutral_shape")
            ?new Constraint(c.relation(),c.name(),c.kind(),"12fd2451958ef2e87242c07148e8f24355db5efcc369bf1e824a1aa4acb106c1","12fd2451958ef2e87242c07148e8f24355db5efcc369bf1e824a1aa4acb106c1"):shared&&c.relation().equals("pinpop.saved_place_card_batch_requests")&&c.name().equals("saved_place_card_batch_requests_schema_check")
            ?new Constraint(c.relation(),c.name(),c.kind(),"97a2341f772bd8d0f46229f4f28ea0716f0fc9c4e1ede45694701c61fce7b120","97a2341f772bd8d0f46229f4f28ea0716f0fc9c4e1ede45694701c61fce7b120"):c).map(c->{
            if(!servicePolicy)return c;
            String hash=switch(c.name()){case "place_observation_rights_time_check"->"1c990e82fd48ee7f93a8af8cdd9486745368b93c7ccadcee912e230347bd5784";case "naver_public_observations_time_check"->"f1e7f7503c786e0d28dda5cb146392ca6117c15bbc2f3b5bb659a4f95580062c";default->null;};
            return hash==null?c:new Constraint(c.relation(),c.name(),c.kind(),hash,hash);
        }).toList();
        var bookmarkNames=BOOKMARK_CONSTRAINTS.stream().map(Constraint::name).collect(java.util.stream.Collectors.toSet());
        var activeConstraints=bookmark ? java.util.stream.Stream.concat(
                priorConstraints.stream().filter(c->!bookmarkNames.contains(c.name())),BOOKMARK_CONSTRAINTS.stream()).toList() : priorConstraints;
        boolean youtube = context.migrationSucceeded("63");
        boolean tiktok = context.migrationSucceeded("55");
        if (youtube && !tiktok) throw new SchemaProbeException();
        if (tiktok) {
            if (!bookmark || !context.migrationSucceeded("54")) throw new SchemaProbeException();
            activeConstraints = activeConstraints.stream().map(constraint -> {
                String hash = switch (constraint.name()) {
                    case "saved_place_card_batch_requests_schema_check" -> youtube ? "7aa538eaf1a8f7309e085419d1e67e5ea41a3aa486902e18a59cc50a0698d9e8" : "2e77beb38241c204d4b46741d94978eedcecb20ebc151fcb1239f7e49e251d5c";
                    case "user_sources_content_type_check" -> youtube ? "db7212323898b63446a57e158d1f9bbff215abb54c175993fe667ce3d1cefb12" : "e933a9eda798e6e0346c3632b8fd44554c3151b5c2f6b456d1328f429bc73d5d";
                    case "user_sources_normalized_url_check" -> youtube ? "431fe29379a5063a3c7b0736cffd502efba07284792f493ffc55ca8de95c5f29" : "9259c1b4c38c5daeda8182534776015902bd9c5f5cccfa5ded918e115f2967ff";
                    case "user_sources_platform_check" -> youtube ? "e5225c9b20c57a6b88ed61c4e4b163ac90d6e5c70f8cc5b6cc9526622837c5e2" : "386f6d87ab7ff7c2c7dc2e2cff1590aaf6aed5b750123a0a7621328e21f0b4c6";
                    case "user_sources_preview_shape_check" -> youtube ? "9c9d52c5697910e94b4008a362f7e2d90100e6c0d464b3f7127b5897f2c811fc" : "2a4cf18caab46a3e389c765caca37c46c5c8d868795be841275995d7029f2c8c";
                    default -> null;
                };
                return hash == null ? constraint
                        : new Constraint(constraint.relation(), constraint.name(), constraint.kind(), hash, hash);
            }).toList();
        }
        var activeTables=java.util.stream.Stream.concat(TABLES.stream(),shared?SHARED_TABLES.stream():java.util.stream.Stream.<String>empty()).toList();
        var activeShapes=java.util.stream.Stream.of(SHAPES,shared?SHARED_SHAPES:List.<Shape>of(),bookmark?BOOKMARK_SHAPES:List.<Shape>of()).flatMap(List::stream).toList();
        var observed=context.probe(new CatalogProbeRequest(activeTables,activeShapes.stream().map(s->new ColumnKey(s.relation(),s.name())).toList(),List.of()));
        if(observed.relations().size()!=activeTables.size()||observed.columns().size()!=activeShapes.size())throw new SchemaProbeException();
        for(var table:activeTables){var meta=observed.relationMetadata().stream().filter(m->m.relation().equals(table)).findFirst().orElseThrow(SchemaProbeException::new);
            if(!meta.kind().equals("r")||!meta.owner().equals("pinpop_migrator")||meta.rowSecurity()||meta.forceRowSecurity()||meta.userTriggerCount()!=0||meta.invalidIndexCount()!=0)throw new SchemaProbeException();
            long columns=activeShapes.stream().filter(c->c.relation().equals(table)).count(),constraints=activeConstraints.stream().filter(c->c.relation().equals(table)).count();
            long indexes=activeConstraints.stream().filter(c->c.relation().equals(table)&&List.of("p","u").contains(c.kind())).count()+(table.equals("pinpop.naver_public_place_observations")?1:0)
                    +(bookmark&&List.of("pinpop.place_observations","pinpop.place_observation_rights").contains(table)?1:0);
            if(meta.columnCount()!=columns||meta.constraintCount()!=constraints||meta.indexCount()!=indexes)throw new SchemaProbeException();
        }
        for(var shape:activeShapes){var actual=observed.column(shape.relation(),shape.name()).orElseThrow(SchemaProbeException::new);
            if(!shape.type().equals(actual.formattedType())||shape.notNull()!=actual.notNull()||!Objects.equals(shape.defaultExpression(),actual.defaultExpression()))throw new SchemaProbeException();}
        // Bounded batches keep the finite probe inventory below its fixed per-request limit.
        for(int offset=0;offset<activeConstraints.size();offset+=128){var batch=activeConstraints.subList(offset,Math.min(offset+128,activeConstraints.size()));
            var actual=context.probe(new CatalogProbeRequest(List.of(),List.of(),batch.stream().map(c->new CheckKey(c.relation(),c.name())).toList()));
            if(actual.checks().size()!=batch.size())throw new SchemaProbeException();
            for(var expected:batch){var check=actual.checks().stream().filter(c->c.key().relation().equals(expected.relation())&&c.key().constraint().equals(expected.name())).findFirst().orElseThrow(SchemaProbeException::new);
                if(!expected.kind().equals(check.kind())||!check.validated()||!check.enforced()||(!expected.hash().equals(check.definitionSha256())&&!expected.qualifiedHash().equals(check.definitionSha256())))throw new SchemaProbeException();}
        }
        var tables=new java.util.ArrayList<TablePrivilege>();
        for(var table:activeTables){tables.add(new TablePrivilege(table,"SELECT"));if(!List.of("pinpop.place_runtime_state","pinpop.place_cutover_retirements","pinpop.place_rights_purge_tombstones").contains(table))tables.add(new TablePrivilege(table,"INSERT"));}
        var privileges=new java.util.ArrayList<>(List.of("current_observation_id","status","reward_group_id","updated_at").stream().map(c->new ColumnPrivilege("pinpop.place_identities",c,"UPDATE")).toList());
        if(shared){privileges.add(new ColumnPrivilege("pinpop.place_identities","public_place_id","UPDATE"));
            privileges.add(new ColumnPrivilege("pinpop.naver_public_places","current_observation_id","UPDATE"));
            privileges.add(new ColumnPrivilege("pinpop.naver_public_places","current_observed_at","UPDATE"));}
        var checks=activeConstraints.stream().filter(c->c.kind().equals("c")).map(c->new CheckConstraintRequirement(c.name(),c.relation(),c.hash(),c.hash().equals(c.qualifiedHash())?List.of():List.of(c.qualifiedHash()))).toList();
        var relations=activeConstraints.stream().filter(c->c.kind().equals("u")||c.kind().equals("f")).map(c->new RelationalConstraintRequirement(c.relation(),c.name(),c.kind(),c.hash(),c.qualifiedHash())).toList();
        return new Snapshot(activeTables,servicePolicy?List.of("26","27","28","29","30","31","32"):shared?List.of("26","27","28","29","30"):courseEpoch?List.of("26","27","28","29"):List.of("26"),List.of(),relations,tables,privileges,List.of(),List.of(),checks);
    }
}
