package com.pinpop.myhome.domain;

import java.util.HexFormat;

/** Deterministic {@code acorn-ten-gen-v1}; byte-identical to the Shared TypeScript generator. */
public final class AcornTenGenerator {
    public static final String VERSION = "acorn-ten-gen-v1";
    public static final int COLUMNS = 6;
    public static final int ROWS = 9;
    public static final int CELLS = COLUMNS * ROWS;
    public static final int TARGET = 10;
    static final int MIN_VALID_RECTANGLES = 12;
    static final int MAX_ATTEMPTS = 32;
    private static final long REJECTION_LIMIT = 4_294_967_292L; // floor(2^32 / 9) * 9

    /** Cells are row-major (r=0..8, c=0..5); 0 marks an emptied cell. */
    public record Board(int[] cells, int validRectangles, int attempt) {
        public Board { cells = cells.clone(); }
        @Override public int[] cells() { return cells.clone(); }
    }
    public record Rect(int c0, int r0, int c1, int r1) {}

    private AcornTenGenerator() {}

    public static byte[] seed(String hex) {
        if (hex == null || !hex.matches("[0-9a-f]{32}")) throw new IllegalArgumentException("seed must be 32 lowercase hex");
        return HexFormat.of().parseHex(hex);
    }

    public static Board generate(byte[] seed, long boardIndex) {
        if (seed == null || seed.length != 16) throw new IllegalArgumentException("seed must be 16 bytes");
        if (boardIndex < 0 || boardIndex > 0xffff_ffffL) throw new IllegalArgumentException("boardIndex must be uint32");
        int words = 0;
        for (int i = 0; i < 4; i++) words ^= ((seed[i * 4] & 0xff) << 24) | ((seed[i * 4 + 1] & 0xff) << 16) | ((seed[i * 4 + 2] & 0xff) << 8) | (seed[i * 4 + 3] & 0xff);
        Board best = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            int[] cells = fill(words ^ ((int) boardIndex * 0x9e3779b9) ^ (attempt * 0x85ebca6b));
            var board = new Board(cells, countValidRectangles(cells), attempt);
            if (board.validRectangles() >= MIN_VALID_RECTANGLES) return board;
            if (best == null || board.validRectangles() > best.validRectangles()) best = board;
        }
        return best;
    }

    private static int[] fill(int state) {
        int[] s = new int[4];
        int split = state;
        for (int i = 0; i < 4; i++) {
            split += 0x9e3779b9;
            int z = split;
            z = (z ^ (z >>> 16)) * 0x21f0aaad;
            z = (z ^ (z >>> 15)) * 0x735a2d97;
            s[i] = z ^ (z >>> 15);
        }
        if ((s[0] | s[1] | s[2] | s[3]) == 0) s[0] = 1;
        int[] cells = new int[CELLS];
        int filled = 0;
        while (filled < CELLS) {
            int result = Integer.rotateLeft(s[1] * 5, 7) * 9;
            int t = s[1] << 9;
            s[2] ^= s[0]; s[3] ^= s[1]; s[1] ^= s[2]; s[0] ^= s[3]; s[2] ^= t; s[3] = Integer.rotateLeft(s[3], 11);
            long value = Integer.toUnsignedLong(result);
            if (value >= REJECTION_LIMIT) continue;
            cells[filled++] = 1 + (int) (value % 9);
        }
        return cells;
    }

    /** Value and non-empty-count prefix sums, each (rows+1) x (columns+1). */
    private static int[][] prefix(int[] cells) {
        int width = COLUMNS + 1;
        int[] sum = new int[(ROWS + 1) * width];
        int[] filled = new int[(ROWS + 1) * width];
        for (int r = 0; r < ROWS; r++) for (int c = 0; c < COLUMNS; c++) {
            int value = cells[r * COLUMNS + c];
            int at = (r + 1) * width + c + 1;
            sum[at] = value + sum[r * width + c + 1] + sum[(r + 1) * width + c] - sum[r * width + c];
            filled[at] = (value > 0 ? 1 : 0) + filled[r * width + c + 1] + filled[(r + 1) * width + c] - filled[r * width + c];
        }
        return new int[][]{sum, filled};
    }

    private static int query(int[] table, int c0, int r0, int c1, int r1) {
        int width = COLUMNS + 1;
        return table[(r1 + 1) * width + c1 + 1] - table[r0 * width + c1 + 1] - table[(r1 + 1) * width + c0] + table[r0 * width + c0];
    }

    public static int countValidRectangles(int[] cells) {
        int[][] p = prefix(cells);
        int count = 0;
        for (int r0 = 0; r0 < ROWS; r0++) for (int r1 = r0; r1 < ROWS; r1++)
            for (int c0 = 0; c0 < COLUMNS; c0++) for (int c1 = c0; c1 < COLUMNS; c1++)
                if (query(p[1], c0, r0, c1, r1) > 0 && query(p[0], c0, r0, c1, r1) == TARGET) count++;
        return count;
    }

    public static boolean hasValidRectangle(int[] cells) {
        int[][] p = prefix(cells);
        for (int r0 = 0; r0 < ROWS; r0++) for (int r1 = r0; r1 < ROWS; r1++)
            for (int c0 = 0; c0 < COLUMNS; c0++) for (int c1 = c0; c1 < COLUMNS; c1++)
                if (query(p[1], c0, r0, c1, r1) > 0 && query(p[0], c0, r0, c1, r1) == TARGET) return true;
        return false;
    }
}
