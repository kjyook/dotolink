package com.pinpop.myhome.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Java generator and replay must match the Shared TypeScript golden vectors exactly. */
class AcornTenGoldenParityTest {
    private static JsonNode golden() throws IOException {
        try (var stream = AcornTenGoldenParityTest.class.getResourceAsStream("/myhome/playground/acorn-ten-golden-v1.json")) {
            assertThat(stream).isNotNull();
            return JsonMapper.builder().build().readTree(stream);
        }
    }

    @Test void boardsMatchByteForByte() throws IOException {
        var root = golden();
        assertThat(root.get("generatorVersion").stringValue()).isEqualTo(AcornTenGenerator.VERSION);
        assertThat(root.get("boards").size()).isEqualTo(20);
        for (var board : root.get("boards")) {
            var actual = AcornTenGenerator.generate(AcornTenGenerator.seed(board.get("seed").stringValue()), board.get("boardIndex").longValue());
            var cells = new StringBuilder();
            for (int value : actual.cells()) cells.append(value);
            assertThat(cells.toString()).as(board.toString()).isEqualTo(board.get("cells").stringValue());
            assertThat(actual.attempt()).isEqualTo(board.get("attempt").intValue());
            assertThat(actual.validRectangles()).isEqualTo(board.get("validRectangles").intValue());
            assertThat(AcornTenGenerator.countValidRectangles(actual.cells())).isEqualTo(actual.validRectangles());
        }
    }

    @Test void fullBoardClearAndStuckTransitionsMatchShared() throws IOException {
        JsonNode clear;
        try (var stream = AcornTenGoldenParityTest.class.getResourceAsStream("/myhome/playground/acorn-ten-clear-v1.json")) {
            assertThat(stream).isNotNull();
            clear = JsonMapper.builder().build().readTree(stream);
        }
        var moves = new ArrayList<AcornTenReplay.Move>();
        for (var move : clear.get("moves")) moves.add(new AcornTenReplay.Move(move.get(0).longValue(), move.get(1).intValue(),
            move.get(2).intValue(), move.get(3).intValue(), move.get(4).intValue(), move.get(5).intValue()));
        var result = AcornTenReplay.replay(AcornTenGenerator.seed(clear.get("seed").stringValue()), moves, clear.get("maxT").intValue());
        var expected = clear.get("result");
        assertThat(result.boardsCleared()).isEqualTo(1).isEqualTo(expected.get("boardsCleared").intValue());
        assertThat(result.score()).isEqualTo(expected.get("score").intValue());
        assertThat(result.boardIndex()).isEqualTo(expected.get("boardIndex").longValue());
        assertThat(result.truncatedAt()).isNull();
    }

    @Test void replayScoresMatch() throws IOException {
        for (var replay : golden().get("replays")) {
            var moves = new ArrayList<AcornTenReplay.Move>();
            for (var move : replay.get("moves")) moves.add(new AcornTenReplay.Move(move.get(0).longValue(), move.get(1).intValue(),
                move.get(2).intValue(), move.get(3).intValue(), move.get(4).intValue(), move.get(5).intValue()));
            var result = AcornTenReplay.replay(AcornTenGenerator.seed(replay.get("seed").stringValue()), moves, replay.get("maxT").intValue());
            var expected = replay.get("result");
            assertThat(result.score()).as(replay.get("name").stringValue()).isEqualTo(expected.get("score").intValue());
            assertThat(result.boardsCleared()).isEqualTo(expected.get("boardsCleared").intValue());
            assertThat(result.boardIndex()).isEqualTo(expected.get("boardIndex").longValue());
            assertThat(result.truncatedAt()).isEqualTo(expected.get("truncatedAt").isNull() ? null : expected.get("truncatedAt").intValue());
        }
    }
}
