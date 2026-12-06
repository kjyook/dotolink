package com.pinpop.auth.bootstrap.database;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The seam through which the persistence work adds its own schema objects to this runtime's
 * readiness check.
 *
 * <p>This work owns the identity, search path and migration-history half of readiness, which is
 * true of any auth database regardless of which tables the schema happens to contain. The table
 * inventory belongs to whoever creates the tables, so it arrives here as a contributed requirement
 * instead of being hard-coded next to the identity checks.
 *
 * <p>Names must be fully qualified. An unqualified name resolves through the connection's search
 * path, so a table that only exists in {@code public} would satisfy a check that meant to assert it
 * exists in {@code pinpop}. Qualifying the name is what makes the check say what it means.
 *
 * <p>Zero implementations is a valid state and yields the base readiness check alone. It is what
 * this runtime looks like before any schema exists.
 */
public interface AuthSchemaRequirement {

	/**
	 * Fully-qualified relation names that must resolve, for example {@code pinpop.auth_sessions}.
	 * Sequences are relations too and belong here.
	 */
	List<String> requiredRelations();

	/** Additional successful Flyway versions required by this contributed schema. */
	default List<String> requiredMigrationVersions() {
		return List.of();
	}

    /** Captured once per health call; contextual implementations must not evaluate JDBC getters. */
    default Snapshot snapshot(ReadinessContext context) throws java.sql.SQLException {
        return Snapshot.of(this);
    }

    /** Read-only, call-scoped schema metadata. No connection, arbitrary SQL or business rows. */
    interface ReadinessContext {
        boolean migrationSucceeded(String version);
        CatalogProbeResult probe(CatalogProbeRequest request) throws java.sql.SQLException;
    }

    record ColumnKey(String relation, String column) {
        public ColumnKey {
            relation = requireCatalogRelation(relation);
            column = requireIdentifier(column, "column");
        }
        public String token() { return relation + "|" + column; }
    }

    record CheckKey(String relation, String constraint) {
        public CheckKey {
            relation = requireCatalogRelation(relation);
            constraint = requireIdentifier(constraint, "constraint");
        }
        public String token() { return relation + "|" + constraint; }
    }

    record CatalogProbeRequest(List<String> relations, List<ColumnKey> columns, List<CheckKey> checks) {
        public CatalogProbeRequest {
            relations = List.copyOf(relations);
            columns = List.copyOf(columns);
            checks = List.copyOf(checks);
            if (relations.size() > 32 || columns.size() > 512 || checks.size() > 128
                    || relations.size() != new java.util.HashSet<>(relations).size()
                    || columns.size() != new java.util.HashSet<>(columns).size()
                    || checks.size() != new java.util.HashSet<>(checks).size()) {
                throw new IllegalArgumentException("invalid catalog probe inventory");
            }
            relations.forEach(AuthSchemaRequirement::requireCatalogRelation);
        }
    }

    record ColumnMetadata(ColumnKey key, String formattedType, boolean notNull,
            String defaultExpression, boolean updateGranted) {}
    record CheckMetadata(CheckKey key, String kind, boolean validated, boolean enforced,
            String definitionSha256) {}
    record RelationMetadata(String relation,String kind,String owner,boolean rowSecurity,boolean forceRowSecurity,
            long columnCount,long constraintCount,long indexCount,long invalidIndexCount,long userTriggerCount) {}
    record CatalogProbeResult(List<String> relations, List<ColumnMetadata> columns,
            List<CheckMetadata> checks,List<RelationMetadata> relationMetadata) {
        public CatalogProbeResult(List<String> relations,List<ColumnMetadata> columns,List<CheckMetadata> checks){this(relations,columns,checks,List.of());}
        public CatalogProbeResult {
            relations = List.copyOf(relations);
            columns = List.copyOf(columns);
            checks = List.copyOf(checks);
            relationMetadata=List.copyOf(relationMetadata);
        }
        public java.util.Optional<ColumnMetadata> column(String relation, String name) {
            var key = new ColumnKey(relation, name);
            return columns.stream().filter(column -> column.key().equals(key)).findFirst();
        }
        public boolean isEmpty() { return relations.isEmpty() && columns.isEmpty() && checks.isEmpty(); }
    }

    /** Static routine contributions keep their existing independently bounded evaluator. */
    record Snapshot(List<String> requiredRelations, List<String> requiredMigrationVersions,
            List<ColumnRequirement> requiredColumns,
            List<RelationalConstraintRequirement> requiredRelationalConstraints,
            List<TablePrivilege> requiredTablePrivileges, List<ColumnPrivilege> requiredColumnPrivileges,
            List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges,
            List<IndexRequirement> requiredIndexes,
            List<CheckConstraintRequirement> requiredCheckConstraints) implements AuthSchemaRequirement {
        public Snapshot {
            requiredRelations = List.copyOf(requiredRelations);
            requiredMigrationVersions = List.copyOf(requiredMigrationVersions);
            requiredColumns = List.copyOf(requiredColumns);
            requiredRelationalConstraints = List.copyOf(requiredRelationalConstraints);
            requiredTablePrivileges = List.copyOf(requiredTablePrivileges);
            requiredColumnPrivileges = List.copyOf(requiredColumnPrivileges);
            requiredMigrationVersionedColumnPrivileges = List.copyOf(requiredMigrationVersionedColumnPrivileges);
            requiredIndexes = List.copyOf(requiredIndexes);
            requiredCheckConstraints = List.copyOf(requiredCheckConstraints);
        }
        public static Snapshot of(AuthSchemaRequirement requirement) {
            return new Snapshot(requirement.requiredRelations(), requirement.requiredMigrationVersions(),
                    requirement.requiredColumns(), requirement.requiredRelationalConstraints(),
                    requirement.requiredTablePrivileges(), requirement.requiredColumnPrivileges(),
                    requirement.requiredMigrationVersionedColumnPrivileges(), requirement.requiredIndexes(),
                    requirement.requiredCheckConstraints());
        }
        @Override public Snapshot snapshot(ReadinessContext context) { return this; }
    }

    final class SchemaProbeException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public SchemaProbeException() { super(null, null, false, false); }
    }

    private static String requireCatalogRelation(String relation) {
        relation = requireRelation(relation);
        if (!relation.startsWith("pinpop.")) throw new IllegalArgumentException("invalid catalog relation");
        return relation;
    }

    default List<ColumnRequirement> requiredColumns() { return List.of(); }
    default List<RelationalConstraintRequirement> requiredRelationalConstraints() { return List.of(); }

    record ColumnRequirement(String relation, String column, String formattedType, boolean notNull, String defaultExpression) {
        public ColumnRequirement {
            relation = requireRelation(relation);
            column = requireIdentifier(column, "column");
            boolean legacy = List.of("text", "bytea", "uuid", "timestamp with time zone").contains(formattedType)
                    && (defaultExpression == null || "'kakao'::text".equals(defaultExpression));
            boolean diagnostic = "boolean".equals(formattedType) && defaultExpression == null;
            boolean admission = "integer".equals(formattedType) && "0".equals(defaultExpression);
            // V55 TikTok source: extraction_jobs.source_platform and tiktok_admission_state.enabled.
            boolean sourcePlatform = "text".equals(formattedType) && "'INSTAGRAM'::text".equals(defaultExpression);
            boolean disabledFlag = "boolean".equals(formattedType) && "false".equals(defaultExpression);
            if (!legacy && !diagnostic && !admission && !sourcePlatform && !disabledFlag) {
                throw new IllegalArgumentException("unsupported exact column shape");
            }
        }
        public String token() { return relation + "|" + column + "|" + formattedType + "|" + notNull + "|" + (defaultExpression == null ? "" : defaultExpression); }
    }

    record RelationalConstraintRequirement(String relation, String constraint, String kind, String definitionSha256, String qualifiedDefinitionSha256) {
        public RelationalConstraintRequirement(String relation, String constraint, String kind, String definitionSha256) {
            this(relation, constraint, kind, definitionSha256, definitionSha256);
        }
        public RelationalConstraintRequirement {
            relation = requireRelation(relation);
            constraint = requireIdentifier(constraint, "constraint");
            if (!List.of("f", "u").contains(kind) || definitionSha256 == null || !definitionSha256.matches("[0-9a-f]{64}")
                    || qualifiedDefinitionSha256 == null || !qualifiedDefinitionSha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("invalid relational constraint shape");
            }
        }
        public String token() { return relation + "|" + constraint + "|" + kind + "|" + definitionSha256 + "," + qualifiedDefinitionSha256; }
    }

	/** Exact effective table-level privileges required on contributed relations. */
	default List<TablePrivilege> requiredTablePrivileges() {
		return List.of();
	}

	/** Exact effective column-level privileges required on contributed relations. */
	default List<ColumnPrivilege> requiredColumnPrivileges() {
		return List.of();
	}

	/** Column privileges that become part of the exact runtime ACL after a migration succeeds. */
	default List<MigrationVersionedColumnPrivilege> requiredMigrationVersionedColumnPrivileges() {
		return List.of();
	}

	/** Exact ready and valid indexes required on their owning relations. */
	default List<IndexRequirement> requiredIndexes() {
		return List.of();
	}

	/** Exact named, validated, and PostgreSQL-canonical CHECK definitions. */
	default List<CheckConstraintRequirement> requiredCheckConstraints() {
		return List.of();
	}

	/** Exact routine privileges activated by successful migration history. */
	default List<RoutinePrivilege> requiredRoutinePrivileges() {
		return List.of();
	}

	record TablePrivilege(String relation, String privilege) {

		public TablePrivilege {
			relation = requireRelation(relation);
			privilege = requirePrivilege(privilege,
					"SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES",
					"TRIGGER", "MAINTAIN");
		}

	}

	record ColumnPrivilege(String relation, String column, String privilege) {

		public ColumnPrivilege {
			relation = requireRelation(relation);
			column = Objects.requireNonNull(column, "column");
			if (!column.matches("[a-z][a-z0-9_]*")) {
				throw new IllegalArgumentException("column must be a canonical SQL identifier");
			}
			privilege = requirePrivilege(privilege, "UPDATE", "REFERENCES");
		}

	}

	record MigrationVersionedColumnPrivilege(
			ColumnPrivilege columnPrivilege,
			String activationMigrationVersion) {

		public MigrationVersionedColumnPrivilege {
			columnPrivilege = Objects.requireNonNull(columnPrivilege, "columnPrivilege");
			activationMigrationVersion = Objects.requireNonNull(
					activationMigrationVersion, "activationMigrationVersion");
			if (!activationMigrationVersion.matches("[1-9][0-9]*")) {
				throw new IllegalArgumentException(
						"activation migration version must be a positive integer");
			}
		}
	}

	record IndexRequirement(String index, String relation) {

		public IndexRequirement {
			index = requireRelation(index);
			relation = requireRelation(relation);
		}

	}

	record CheckConstraintRequirement(
			String constraint,
			String relation,
			String definitionSha256,
			List<String> alternativeDefinitionSha256) {

		public CheckConstraintRequirement(String constraint, String relation,
				String definitionSha256) {
			this(constraint, relation, definitionSha256, List.of());
		}

		public CheckConstraintRequirement {
			constraint = requireIdentifier(constraint, "constraint");
			relation = requireRelation(relation);
			definitionSha256 = requireSha256(definitionSha256);
			alternativeDefinitionSha256 = List.copyOf(Objects.requireNonNull(
					alternativeDefinitionSha256, "alternativeDefinitionSha256"));
			for (String alternative : alternativeDefinitionSha256) {
				requireSha256(alternative);
				if (definitionSha256.equals(alternative)) {
					throw new IllegalArgumentException("alternative constraint hash must differ");
				}
			}
			if (alternativeDefinitionSha256.size()
					!= new java.util.LinkedHashSet<>(alternativeDefinitionSha256).size()) {
				throw new IllegalArgumentException("alternative constraint hashes must be unique");
			}
		}

		public String acceptedDefinitionSha256Token() {
			return String.join(",", java.util.stream.Stream.concat(
					java.util.stream.Stream.of(this.definitionSha256),
					this.alternativeDefinitionSha256.stream()).toList());
		}

		private static String requireSha256(String value) {
			value = Objects.requireNonNull(value, "definitionSha256");
			if (!value.matches("[0-9a-f]{64}")) {
				throw new IllegalArgumentException(
						"constraint definitionSha256 must be canonical lowercase hex");
			}
			return value;
		}
	}

	record RoutinePrivilege(
			String schema,
			String name,
			String identityArguments,
			String privilege,
			String activationMigrationVersion
	) {

		private static final String TYPE =
				"[a-z][a-z0-9_]*(?:\\.[a-z][a-z0-9_]*)?(?: [a-z][a-z0-9_]*)*(?:\\[\\])*";

		public RoutinePrivilege {
			schema = requireIdentifier(schema, "schema");
			name = requireIdentifier(name, "routine name");
			identityArguments = Objects.requireNonNull(
					identityArguments, "identityArguments");
			if (!identityArguments.isEmpty()
					&& !identityArguments.matches(TYPE + "(?:, " + TYPE + ")*")) {
				throw new IllegalArgumentException(
						"identity arguments must be canonical PostgreSQL types");
			}
			privilege = requirePrivilege(privilege, "EXECUTE");
			activationMigrationVersion = Objects.requireNonNull(
					activationMigrationVersion, "activationMigrationVersion");
			if (!activationMigrationVersion.matches("[1-9][0-9]*")) {
				throw new IllegalArgumentException(
						"activation migration version must be a positive integer");
			}
		}

		String signature() {
			return this.schema + "." + this.name + "(" + this.identityArguments + ")";
		}

	}

	private static String requireRelation(String relation) {
		relation = Objects.requireNonNull(relation, "relation");
		if (!relation.matches("[a-z][a-z0-9_]*\\.[a-z][a-z0-9_]*")) {
			throw new IllegalArgumentException("relation must be fully qualified");
		}
		return relation;
	}

	private static String requireIdentifier(String identifier, String label) {
		identifier = Objects.requireNonNull(identifier, label);
		if (!identifier.matches("[a-z][a-z0-9_]*")) {
			throw new IllegalArgumentException(label + " must be a canonical SQL identifier");
		}
		return identifier;
	}

	private static String requirePrivilege(String privilege, String... allowlist) {
		privilege = Objects.requireNonNull(privilege, "privilege").toUpperCase(Locale.ROOT);
		for (String allowed : allowlist) {
			if (allowed.equals(privilege)) {
				return privilege;
			}
		}
		throw new IllegalArgumentException("privilege is outside the readiness allowlist");
	}

}
