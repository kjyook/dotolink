package com.pinpop.placeenrichment.domain.persistence;
import com.pinpop.placeenrichment.infrastructure.persistence.NeutralEnrichmentJsonCodec;
import java.nio.file.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
/** Both runtimes consume the same explicit status/reason/field fixtures. */
class NeutralEnrichmentWireParityTest {
    @Test void sharedStatusAndGraphFixturesMatchJava()throws Exception{
        var fixtures=JsonMapper.builder().build().readTree(Files.readString(Path.of("..","frontend","packages","shared","src","saved-place-card-query","fixtures","naver-direct-result-cases.json")));
        var codec=new NeutralEnrichmentJsonCodec();
        for(var row:fixtures.get("valid"))assertThatCode(()->codec.readResult(row.get("result").toString())).as(row.get("name").asString()).doesNotThrowAnyException();
        for(var row:fixtures.get("invalid"))assertThatThrownBy(()->codec.readResult(row.get("result").toString())).as(row.get("name").asString()).isInstanceOf(IllegalArgumentException.class);
        var value=codec.readResult(fixtures.get("ready").toString());
        assertThatThrownBy(()->value.requireTerminalAt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->value.requireTerminalAt(value.researchedAt().plusSeconds(1))).isInstanceOf(IllegalArgumentException.class);
    }
}
