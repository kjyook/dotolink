package com.pinpop.support.bootstrap;

import com.pinpop.auth.bootstrap.database.AuthSchemaRequirement;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The Approved V34 metadata seam; it neither owns nor constructs an Auth pool. */
public final class SupportDatabaseReadiness implements AuthSchemaRequirement,HealthIndicator {
    private static final Map<String,Set<String>> ACL=inventory();
    private static final String CATALOG_SHA="84c14ca32e20d122562f1603afcf92f2b8e198ea8d843886e34d627e9c5728df";
    private final JdbcClient jdbc;private final JdbcTransactionManager manager;private final TransactionTemplate tx;private final String catalog;
    public SupportDatabaseReadiness(JdbcClient jdbc,JdbcTransactionManager manager) {
        this.jdbc=jdbc;this.manager=manager;tx=new TransactionTemplate(manager);tx.setTimeout(3);
        try(var in=SupportDatabaseReadiness.class.getResourceAsStream("/support/v34-catalog.sql")) { if(in==null) throw new IllegalStateException();catalog=new String(in.readAllBytes(),StandardCharsets.UTF_8); }
        catch(Exception f) { throw new IllegalStateException("support schema metadata unavailable"); }
        requireReady();
    }
    public void requireReady() {
        try { if(!Boolean.TRUE.equals(tx.execute(ignored->check()))) throw new IllegalStateException(); }
        catch(RuntimeException f) { throw new IllegalStateException("announcement/support database readiness failed"); }
    }
    @Override public Health health() { try { requireReady();return Health.up().build(); } catch(RuntimeException f) { return Health.down().build(); } }
    private boolean check() {
        SupportTransactionBudget.install(manager,jdbc);jdbc.sql("SET LOCAL search_path=pg_catalog").update();
        boolean identity=jdbc.sql("""
            SELECT current_user='pinpop_auth_runtime' AND session_user='pinpop_auth_runtime'
                AND NOT (rolsuper OR rolinherit OR rolcreaterole OR rolcreatedb OR rolreplication OR rolbypassrls)
                AND NOT has_schema_privilege(current_user,'pinpop','CREATE')
                AND NOT EXISTS(SELECT 1 FROM pg_auth_members WHERE member=(SELECT oid FROM pg_roles WHERE rolname=current_user))
            FROM pg_roles WHERE rolname=current_user
            """).query(Boolean.class).single();
        boolean history=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM public.flyway_schema_history WHERE version='34' AND success
                AND script='V34__create_announcements_and_support.sql' AND checksum=563745809)
                AND (SELECT count(*) FROM public.flyway_schema_history WHERE success AND version::integer BETWEEN 1 AND 34)=34
            """).query(Boolean.class).single();
        if(!identity||!history||!CATALOG_SHA.equals(jdbc.sql(catalog).query(String.class).single())) return false;
        String values=ACL.entrySet().stream().map(e->"('"+e.getKey()+"',ARRAY["+e.getValue().stream().sorted().map(p->"'"+p+"'").collect(java.util.stream.Collectors.joining(","))+"]::text[])").collect(java.util.stream.Collectors.joining(","));
        boolean privileges=jdbc.sql("SELECT NOT EXISTS(SELECT 1 FROM (VALUES "+values+") r(name,privileges) CROSS JOIN (VALUES ('SELECT'),('INSERT'),('UPDATE'),('DELETE'),('TRUNCATE'),('REFERENCES'),('TRIGGER'),('MAINTAIN')) p(privilege) WHERE has_table_privilege(current_user,'pinpop.'||r.name,p.privilege) IS DISTINCT FROM (p.privilege=ANY(r.privileges)))").query(Boolean.class).single();
        if(!privileges) return false;
        boolean unsafe=jdbc.sql("""
            SELECT EXISTS(SELECT 1 FROM pg_class c CROSS JOIN LATERAL aclexplode(coalesce(c.relacl,acldefault('r',c.relowner))) a
                WHERE c.relnamespace='pinpop'::regnamespace AND c.relname IN (:tables)
                    AND (a.grantee=0 OR (a.grantee=(SELECT oid FROM pg_roles WHERE rolname=current_user) AND a.is_grantable)))
                OR EXISTS(SELECT 1 FROM pg_class c JOIN pg_roles owner ON owner.oid=c.relowner WHERE c.relnamespace='pinpop'::regnamespace AND c.relname IN (:tables) AND owner.rolname<>'pinpop_migrator')
                OR EXISTS(SELECT 1 FROM pg_attribute a JOIN pg_class c ON c.oid=a.attrelid WHERE c.relnamespace='pinpop'::regnamespace AND c.relname IN (:tables) AND a.attacl IS NOT NULL)
            """).param("tables",List.copyOf(ACL.keySet())).query(Boolean.class).single();
        return !unsafe&&jdbc.sql("SELECT count(*) FROM pinpop.support_delivery_control WHERE singleton_id=1").query(Integer.class).single()==1;
    }
    @Override public List<String> requiredRelations() { return ACL.keySet().stream().map(n->"pinpop."+n).toList(); }
    @Override public List<String> requiredMigrationVersions() { return List.of("34"); }
    @Override public List<TablePrivilege> requiredTablePrivileges() { return ACL.entrySet().stream().flatMap(e->e.getValue().stream().map(p->new TablePrivilege("pinpop."+e.getKey(),p))).toList(); }
    private static Map<String,Set<String>> inventory() {
        var m=new LinkedHashMap<String,Set<String>>();
        m.put("announcements",Set.of("SELECT","INSERT","UPDATE"));m.put("support_tickets",Set.of("SELECT","INSERT","UPDATE","DELETE"));
        m.put("support_replies",Set.of("SELECT","INSERT"));m.put("support_notification_outbox",Set.of("SELECT","INSERT","UPDATE"));
        for(String n:List.of("support_mutation_receipts","support_audit_events","announcement_audit_events")) m.put(n,Set.of("SELECT","INSERT","UPDATE","DELETE"));
        m.put("auth_operator_capabilities",Set.of("SELECT"));m.put("auth_operator_capability_audit",Set.of("SELECT","DELETE"));m.put("support_delivery_control",Set.of("SELECT","UPDATE"));
        return java.util.Collections.unmodifiableMap(m);
    }
}
