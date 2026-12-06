package com.pinpop.savedplacecard.bootstrap.database.visitv1;

import java.util.ArrayList;
import java.util.List;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;

/** V3 owner-card and V7 visit relation readiness for the shared JDBC runtime. */
public final class SavedPlaceVisitSchemaRequirement implements AuthSchemaRequirement {

	private static final String CARDS = "pinpop.user_place_cards";

	private static final List<String> VISIT_RELATIONS = List.of(
			"pinpop.user_place_visit_mutation_requests",
			"pinpop.user_place_visit_plans",
			"pinpop.user_place_visit_records",
			"pinpop.user_place_visit_mutation_results");

	private static final List<String> RELATIONS = relations();

	private static final List<TablePrivilege> TABLE_PRIVILEGES = tablePrivileges();

	private static final List<ColumnPrivilege> COLUMN_PRIVILEGES = List.of(
			new ColumnPrivilege(CARDS, "last_saved_at", "UPDATE"),
			new ColumnPrivilege(CARDS, "updated_at", "UPDATE"),
			new ColumnPrivilege(CARDS, "revision", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.user_place_visit_plans", "status", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.user_place_visit_plans", "planned_for_date", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.user_place_visit_plans", "revision", "UPDATE"),
			new ColumnPrivilege(
					"pinpop.user_place_visit_plans", "updated_at", "UPDATE"));

	private static final List<MigrationVersionedColumnPrivilege> VERSIONED_COLUMN_PRIVILEGES =
			List.of(
					new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
							CARDS, "storage_state", "UPDATE"), "9"),
					new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
							CARDS, "is_favorite", "UPDATE"), "9"),
					new MigrationVersionedColumnPrivilege(new ColumnPrivilege(
							CARDS, "removed_at", "UPDATE"), "9"));

	private static final List<IndexRequirement> INDEXES = List.of(
			new IndexRequirement(
					"pinpop.user_place_visit_plans_one_scheduled_idx",
					"pinpop.user_place_visit_plans"),
			new IndexRequirement(
					"pinpop.user_place_visit_plans_owner_week_idx",
					"pinpop.user_place_visit_plans"),
			new IndexRequirement(
					"pinpop.user_place_visit_plans_owner_card_history_idx",
					"pinpop.user_place_visit_plans"),
			new IndexRequirement(
					"pinpop.user_place_visit_records_owner_card_recent_idx",
					"pinpop.user_place_visit_records"),
			new IndexRequirement(
					"pinpop.user_place_visit_mutation_requests_owner_card_idx",
					"pinpop.user_place_visit_mutation_requests"),
			new IndexRequirement(
					"pinpop.user_place_visit_mutation_results_owner_card_idx",
					"pinpop.user_place_visit_mutation_results"),
			new IndexRequirement(
					"pinpop.user_place_visit_mutation_results_plan_fk_idx",
					"pinpop.user_place_visit_mutation_results"),
			new IndexRequirement(
					"pinpop.user_place_visit_mutation_results_visit_record_fk_idx",
					"pinpop.user_place_visit_mutation_results"),
			new IndexRequirement(
					"pinpop.user_place_visit_mutation_results_completed_plan_fk_idx",
					"pinpop.user_place_visit_mutation_results"));

	@Override
	public List<String> requiredRelations() {
		return RELATIONS;
	}

	@Override
	public List<String> requiredMigrationVersions() {
		return List.of("3", "7");
	}

	@Override
	public List<TablePrivilege> requiredTablePrivileges() {
		return TABLE_PRIVILEGES;
	}

	@Override
	public List<ColumnPrivilege> requiredColumnPrivileges() {
		return COLUMN_PRIVILEGES;
	}

	@Override
	public List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		return VERSIONED_COLUMN_PRIVILEGES;
	}

	@Override
	public List<IndexRequirement> requiredIndexes() {
		return INDEXES;
	}

	private static List<String> relations() {
		List<String> relations = new ArrayList<>();
		relations.add(CARDS);
		relations.addAll(VISIT_RELATIONS);
		return List.copyOf(relations);
	}

	private static List<TablePrivilege> tablePrivileges() {
		List<TablePrivilege> privileges = new ArrayList<>();
		privileges.add(new TablePrivilege(CARDS, "SELECT"));
		privileges.add(new TablePrivilege(CARDS, "INSERT"));
		for (String relation : VISIT_RELATIONS) {
			privileges.add(new TablePrivilege(relation, "SELECT"));
			privileges.add(new TablePrivilege(relation, "INSERT"));
		}
		return List.copyOf(privileges);
	}

}
