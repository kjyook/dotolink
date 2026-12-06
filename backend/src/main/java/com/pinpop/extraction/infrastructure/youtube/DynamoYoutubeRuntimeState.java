package com.pinpop.extraction.infrastructure.youtube;

import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.Type.BOOL;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.Type.N;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.Type.S;
import static software.amazon.awssdk.services.dynamodb.model.AttributeValue.Type.SS;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;
import software.amazon.awssdk.services.dynamodb.model.Put;
import software.amazon.awssdk.services.dynamodb.model.TransactWriteItem;
import software.amazon.awssdk.services.dynamodb.model.Update;

/** Single-region strongly consistent rights and session state for all Worker replicas. */
public final class DynamoYoutubeRuntimeState implements YoutubeRuntimeState {
    private static final String POLICY = "policy";
    private static final String ACTIVE = "active";
    private static final Map<String, AttributeValue.Type> FIXED_POLICY = Map.of(
            "pk", S, "sk", S, "expiresAt", S, "owners", SS, "videos", SS, "normalizeText", BOOL);
    private static final Map<String, AttributeValue.Type> PUBLIC_POLICY = Map.of(
            "pk", S, "sk", S, "expiresAt", S, "owners", SS, "normalizeText", BOOL,
            "schemaVersion", N, "authorizationRef", S);
    private static final String SESSION = "session";
    private static final String ALERT = "alert";
    private static final String FENCE = "#status = :running AND attempt = :attempt";
    private static final Map<String, String> STATUS = Map.of("#status", "status");

    private final DynamoDbClient client;
    private final String table;

    public DynamoYoutubeRuntimeState(DynamoDbClient client, String table) {
        this.client = client;
        this.table = table;
    }

    @Override public Optional<Rights> rights() {
        var row = read(POLICY, ACTIVE);
        boolean publicPolicy = matches(row, PUBLIC_POLICY);
        if (!publicPolicy && !matches(row, FIXED_POLICY)) return Optional.empty();
        if (!POLICY.equals(row.get("pk").s()) || !ACTIVE.equals(row.get("sk").s())) return Optional.empty();
        var owners = row.get("owners").ss();
        var videos = publicPolicy ? List.<String>of() : row.get("videos").ss();
        String authorizationRef = publicPolicy ? row.get("authorizationRef").s() : null;
        if (!validScopes(owners) || (publicPolicy
                ? !"2".equals(row.get("schemaVersion").n()) || !Rights.validAuthorizationRef(authorizationRef)
                : !validScopes(videos))) return Optional.empty();
        try {
            return Optional.of(new Rights(Instant.parse(row.get("expiresAt").s()), Set.copyOf(owners), Set.copyOf(videos),
                    row.get("normalizeText").bool(), authorizationRef));
        } catch (DateTimeParseException invalid) {
            return Optional.empty();
        }
    }

    private static boolean matches(Map<String, AttributeValue> row, Map<String, AttributeValue.Type> schema) {
        return row.keySet().equals(schema.keySet())
                && schema.entrySet().stream().allMatch(field -> row.get(field.getKey()).type() == field.getValue());
    }

    private static boolean validScopes(List<String> scopes) {
        return !scopes.isEmpty() && scopes.size() <= 100 && scopes.stream().allMatch(DynamoYoutubeRuntimeState::validHash);
    }

    private static boolean validHash(String value) { return value != null && value.matches("[a-f0-9]{64}"); }

    @Override public SessionStatus status(String generation) {
        var row = read(SESSION, generation);
        if (row.isEmpty()) return SessionStatus.NEW;
        var status = row.get("status");
        if (status == null || status.s() == null) return SessionStatus.IN_FLIGHT;
        return switch (status.s()) {
            case "NEW" -> SessionStatus.NEW;
            case "READY" -> SessionStatus.READY;
            case "EXPIRED" -> SessionStatus.EXPIRED;
            default -> SessionStatus.IN_FLIGHT;
        };
    }

    @Override public boolean begin(String generation, SessionStatus expected, String attempt) {
        if (expected != SessionStatus.NEW && expected != SessionStatus.READY) return false;
        String condition = expected == SessionStatus.NEW
                ? "attribute_not_exists(pk) OR (#status = :expected AND attribute_not_exists(attempt))"
                : "#status = :expected AND attribute_not_exists(attempt)";
        try {
            client.updateItem(request -> request.tableName(table).key(key(SESSION, generation))
                    .conditionExpression(condition).updateExpression("SET #status = :running, attempt = :attempt")
                    .expressionAttributeNames(STATUS).expressionAttributeValues(Map.of(
                            ":running", string(SessionStatus.IN_FLIGHT.name()), ":attempt", string(attempt),
                            ":expected", string(expected.name()))));
            return true;
        } catch (ConditionalCheckFailedException changed) {
            return false;
        }
    }

    @Override public boolean finish(String generation, String attempt, SessionStatus outcome) {
        if (outcome == SessionStatus.IN_FLIGHT) throw new IllegalArgumentException("YouTube attempt still in flight");
        var values = Map.of(":next", string(outcome.name()), ":attempt", string(attempt),
                ":running", string(SessionStatus.IN_FLIGHT.name()));
        String finish = "SET #status = :next REMOVE attempt";
        if (outcome == SessionStatus.EXPIRED) {
            var expire = Update.builder().tableName(table).key(key(SESSION, generation)).conditionExpression(FENCE)
                    .updateExpression(finish).expressionAttributeNames(STATUS).expressionAttributeValues(values).build();
            var enqueue = Put.builder().tableName(table).item(key(ALERT, generation))
                    .conditionExpression("attribute_not_exists(pk)").build();
            client.transactWriteItems(request -> request.clientRequestToken(attempt).transactItems(
                    TransactWriteItem.builder().update(expire).build(), TransactWriteItem.builder().put(enqueue).build()));
            return true;
        }
        try {
            client.updateItem(request -> request.tableName(table).key(key(SESSION, generation))
                    .conditionExpression(FENCE).updateExpression(finish).expressionAttributeNames(STATUS)
                    .expressionAttributeValues(values));
            return true;
        } catch (ConditionalCheckFailedException changed) {
            return false;
        }
    }

    @Override public List<String> pendingAlerts() {
        return client.query(request -> request.tableName(table).consistentRead(true).keyConditionExpression("pk = :alert")
                .expressionAttributeValues(Map.of(":alert", string(ALERT))).limit(4)).items().stream()
                .map(item -> item.get("sk").s()).filter(DynamoYoutubeRuntimeState::validHash).toList();
    }

    @Override public void acknowledgeAlert(String generation) {
        client.deleteItem(request -> request.tableName(table).key(key(ALERT, generation)));
    }

    private Map<String, AttributeValue> read(String partition, String id) {
        return client.getItem(request -> request.tableName(table).key(key(partition, id)).consistentRead(true)).item();
    }

    private static Map<String, AttributeValue> key(String partition, String id) {
        return Map.of("pk", string(partition), "sk", string(id));
    }

    private static AttributeValue string(String value) { return AttributeValue.fromS(value); }
}
