package com.halo.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;

import java.nio.charset.StandardCharsets;

/**
 * Pure-Java QR Code generator (Byte mode, ECC Level L, Versions 1..4, up to 78 UTF-8 bytes)
 * with exact GF(256) Reed-Solomon error correction and 8-mask penalty selection.
 */
final class QrCode {
    private static final int[] MAX_BYTES = {17, 32, 53, 78};
    private static final int[] DATA_CW = {19, 34, 55, 80};
    private static final int[] EC_CW = {7, 10, 15, 20};
    private static final int[] ALIGN_CENTER = {0, 18, 22, 26};

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            EXP[i + 255] = x;
            LOG[x] = i;
            x <<= 1;
            if ((x & 0x100) != 0) x ^= 0x11D;
        }
    }

    private QrCode() {}

    /** Encodes {@code text} into a crisp QR bitmap of {@code sizePx} on a white rounded card. */
    static Bitmap encode(String text, int sizePx) {
        if (text == null || sizePx <= 0) return null;
        byte[] utf8 = text.getBytes(StandardCharsets.UTF_8);
        int version = selectVersion(utf8.length);
        if (version < 0) {
            throw new IllegalArgumentException("QR payload exceeds 78 UTF-8 bytes (" + utf8.length + ")");
        }

        int dataCwCount = DATA_CW[version - 1];
        int ecCwCount = EC_CW[version - 1];

        byte[] dataCodewords = encodeByteData(utf8, dataCwCount);
        byte[] ecCodewords = computeReedSolomon(dataCodewords, ecCwCount);
        byte[] allCodewords = new byte[dataCwCount + ecCwCount];
        System.arraycopy(dataCodewords, 0, allCodewords, 0, dataCwCount);
        System.arraycopy(ecCodewords, 0, allCodewords, dataCwCount, ecCwCount);

        int n = 17 + 4 * version;
        boolean[][] isFunc = new boolean[n][n];
        boolean[][] base = buildFunctionMatrix(version, n, isFunc);
        placeDataBits(base, isFunc, n, allCodewords);

        // Evaluate all 8 mask patterns and pick the one with lowest ISO penalty score.
        boolean[][] bestGrid = null;
        int bestPenalty = Integer.MAX_VALUE;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] candidate = copyGrid(base, n);
            applyMask(candidate, isFunc, n, mask);
            applyFormatInfo(candidate, n, mask);
            int penalty = computePenalty(candidate, n);
            if (penalty < bestPenalty) {
                bestPenalty = penalty;
                bestGrid = candidate;
            }
        }

        return renderBitmap(bestGrid, n, sizePx);
    }

    private static int selectVersion(int byteLen) {
        for (int i = 0; i < MAX_BYTES.length; i++) {
            if (byteLen <= MAX_BYTES[i]) return i + 1;
        }
        return -1;
    }

    private static byte[] encodeByteData(byte[] data, int dataCwCount) {
        int totalBits = dataCwCount * 8;
        BitWriter bw = new BitWriter(totalBits);
        bw.write(0b0100, 4); // Byte mode indicator
        bw.write(data.length, 8); // 8-bit char count for Versions 1..9
        for (byte b : data) {
            bw.write(b & 0xFF, 8);
        }
        int terminator = Math.min(4, totalBits - bw.bitLen);
        bw.write(0, terminator);
        while ((bw.bitLen & 7) != 0) {
            bw.write(0, 1);
        }
        boolean toggle = true;
        while (bw.bitLen < totalBits) {
            bw.write(toggle ? 0xEC : 0x11, 8);
            toggle = !toggle;
        }
        return bw.buf;
    }

    private static byte[] computeReedSolomon(byte[] data, int ecCount) {
        int[] gen = new int[ecCount + 1];
        gen[0] = 1;
        for (int i = 0; i < ecCount; i++) {
            for (int j = i + 1; j >= 1; j--) {
                gen[j] ^= gfMul(gen[j - 1], EXP[i]);
            }
        }

        int[] rem = new int[ecCount];
        for (byte b : data) {
            int factor = (b & 0xFF) ^ rem[0];
            System.arraycopy(rem, 1, rem, 0, ecCount - 1);
            rem[ecCount - 1] = 0;
            if (factor != 0) {
                for (int j = 0; j < ecCount; j++) {
                    rem[j] ^= gfMul(gen[j + 1], factor);
                }
            }
        }

        byte[] out = new byte[ecCount];
        for (int i = 0; i < ecCount; i++) out[i] = (byte) rem[i];
        return out;
    }

    private static int gfMul(int a, int b) {
        return (a == 0 || b == 0) ? 0 : EXP[LOG[a] + LOG[b]];
    }

    private static boolean[][] buildFunctionMatrix(int version, int n, boolean[][] isFunc) {
        boolean[][] grid = new boolean[n][n];

        // Finder patterns + 1-module white separators at 3 corners.
        placeFinder(grid, isFunc, n, 0, 0);
        placeFinder(grid, isFunc, n, 0, n - 7);
        placeFinder(grid, isFunc, n, n - 7, 0);

        // Alignment pattern for Versions 2..4 (center at [18], [22], [26]).
        if (version >= 2) {
            int center = ALIGN_CENTER[version - 1];
            for (int dr = -2; dr <= 2; dr++) {
                for (int dc = -2; dc <= 2; dc++) {
                    int d = Math.max(Math.abs(dr), Math.abs(dc));
                    setFunc(grid, isFunc, center + dr, center + dc, d != 1);
                }
            }
        }

        // Timing patterns on row 6 and column 6.
        for (int i = 8; i <= n - 9; i++) {
            boolean dark = (i & 1) == 0;
            setFunc(grid, isFunc, 6, i, dark);
            setFunc(grid, isFunc, i, 6, dark);
        }

        // Fixed dark module at (4*version + 9, 8).
        setFunc(grid, isFunc, 4 * version + 9, 8, true);

        // Reserve format information areas (populated after masking).
        for (int i = 0; i <= 8; i++) {
            if (i != 6) {
                isFunc[8][i] = true;
                isFunc[i][8] = true;
            }
        }
        for (int i = n - 8; i < n; i++) isFunc[8][i] = true;
        for (int i = n - 7; i < n; i++) isFunc[i][8] = true;

        return grid;
    }

    private static void placeFinder(boolean[][] grid, boolean[][] isFunc, int n, int r0, int c0) {
        for (int dr = -1; dr <= 7; dr++) {
            int r = r0 + dr;
            if (r < 0 || r >= n) continue;
            for (int dc = -1; dc <= 7; dc++) {
                int c = c0 + dc;
                if (c < 0 || c >= n) continue;
                boolean dark = false;
                if (dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6) {
                    int d = Math.max(Math.abs(dr - 3), Math.abs(dc - 3));
                    dark = (d != 2);
                }
                setFunc(grid, isFunc, r, c, dark);
            }
        }
    }

    private static void setFunc(boolean[][] grid, boolean[][] isFunc, int r, int c, boolean dark) {
        grid[r][c] = dark;
        isFunc[r][c] = true;
    }

    private static void placeDataBits(boolean[][] grid, boolean[][] isFunc, int n, byte[] codewords) {
        int totalBits = codewords.length * 8;
        int bitIdx = 0;
        boolean upward = true;

        for (int right = n - 1; right >= 1; right -= 2) {
            if (right == 6) right--;
            for (int step = 0; step < n; step++) {
                int r = upward ? (n - 1 - step) : step;
                for (int dx = 0; dx < 2; dx++) {
                    int c = right - dx;
                    if (!isFunc[r][c]) {
                        boolean dark = false;
                        if (bitIdx < totalBits) {
                            int byteIdx = bitIdx >>> 3;
                            int shift = 7 - (bitIdx & 7);
                            dark = ((codewords[byteIdx] >>> shift) & 1) != 0;
                            bitIdx++;
                        }
                        grid[r][c] = dark;
                    }
                }
            }
            upward = !upward;
        }
    }

    private static void applyMask(boolean[][] grid, boolean[][] isFunc, int n, int mask) {
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (isFunc[r][c]) continue;
                boolean flip;
                switch (mask) {
                    case 0: flip = ((r + c) & 1) == 0; break;
                    case 1: flip = (r & 1) == 0; break;
                    case 2: flip = (c % 3) == 0; break;
                    case 3: flip = ((r + c) % 3) == 0; break;
                    case 4: flip = (((r / 2) + (c / 3)) & 1) == 0; break;
                    case 5: flip = ((r * c) % 2 + (r * c) % 3) == 0; break;
                    case 6: flip = ((((r * c) % 2) + ((r * c) % 3)) & 1) == 0; break;
                    case 7: flip = ((((r + c) % 2) + ((r * c) % 3)) & 1) == 0; break;
                    default: flip = false; break;
                }
                if (flip) grid[r][c] = !grid[r][c];
            }
        }
    }

    private static void applyFormatInfo(boolean[][] grid, int n, int mask) {
        // ECC Level L (01) + 3-bit mask pattern, BCH(15, 5) with 0x537, XOR mask 0x5412.
        int data = (0b01 << 3) | (mask & 7);
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >>> i) & 1) != 0) rem ^= (0x537 << (i - 10));
        }
        int fmt = ((data << 10) | rem) ^ 0x5412;

        // Copy 1 around top-left finder (MSB bit 14 at (8,0) .. LSB bit 0 at (0,8)).
        for (int i = 0; i <= 5; i++) grid[8][i] = ((fmt >>> (14 - i)) & 1) != 0;
        grid[8][7] = ((fmt >>> 8) & 1) != 0;
        grid[8][8] = ((fmt >>> 7) & 1) != 0;
        grid[7][8] = ((fmt >>> 6) & 1) != 0;
        for (int i = 0; i <= 5; i++) grid[5 - i][8] = ((fmt >>> (5 - i)) & 1) != 0;

        // Copy 2 split across bottom-left (bits 14..8) and top-right (bits 7..0).
        for (int i = 0; i < 7; i++) grid[n - 1 - i][8] = ((fmt >>> (14 - i)) & 1) != 0;
        for (int i = 0; i < 8; i++) grid[8][n - 8 + i] = ((fmt >>> (7 - i)) & 1) != 0;
    }

    private static int computePenalty(boolean[][] grid, int n) {
        int penalty = 0;

        // Rule 1: runs of 5+ same-color modules in rows and columns.
        for (int r = 0; r < n; r++) {
            int rowRun = 1;
            int colRun = 1;
            for (int i = 1; i < n; i++) {
                if (grid[r][i] == grid[r][i - 1]) {
                    rowRun++;
                } else {
                    if (rowRun >= 5) penalty += 3 + (rowRun - 5);
                    rowRun = 1;
                }
                if (grid[i][r] == grid[i - 1][r]) {
                    colRun++;
                } else {
                    if (colRun >= 5) penalty += 3 + (colRun - 5);
                    colRun = 1;
                }
            }
            if (rowRun >= 5) penalty += 3 + (rowRun - 5);
            if (colRun >= 5) penalty += 3 + (colRun - 5);
        }

        // Rule 2: 2x2 blocks of identical color.
        for (int r = 0; r < n - 1; r++) {
            for (int c = 0; c < n - 1; c++) {
                boolean b = grid[r][c];
                if (grid[r][c + 1] == b && grid[r + 1][c] == b && grid[r + 1][c + 1] == b) {
                    penalty += 3;
                }
            }
        }

        // Rule 3: 1:1:3:1:1 finder-like ratios with 4-module white margins.
        for (int r = 0; r < n; r++) {
            for (int c = 0; c <= n - 11; c++) {
                if (matchesFinderPatternRow(grid, r, c)) penalty += 40;
                if (matchesFinderPatternCol(grid, c, r)) penalty += 40;
            }
        }

        // Rule 4: dark module ratio deviation from 50%.
        int darkCount = 0;
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (grid[r][c]) darkCount++;
            }
        }
        int total = n * n;
        int pctDiff = Math.abs(darkCount * 20 - total * 10) / total;
        penalty += pctDiff * 10;
        return penalty;
    }

    private static boolean matchesFinderPatternRow(boolean[][] g, int r, int c) {
        boolean p1 = g[r][c] && !g[r][c + 1] && g[r][c + 2] && g[r][c + 3] && g[r][c + 4]
                && !g[r][c + 5] && g[r][c + 6] && !g[r][c + 7] && !g[r][c + 8] && !g[r][c + 9] && !g[r][c + 10];
        boolean p2 = !g[r][c] && !g[r][c + 1] && !g[r][c + 2] && !g[r][c + 3]
                && g[r][c + 4] && !g[r][c + 5] && g[r][c + 6] && g[r][c + 7] && g[r][c + 8] && !g[r][c + 9] && g[r][c + 10];
        return p1 || p2;
    }

    private static boolean matchesFinderPatternCol(boolean[][] g, int r, int c) {
        boolean p1 = g[r][c] && !g[r + 1][c] && g[r + 2][c] && g[r + 3][c] && g[r + 4][c]
                && !g[r + 5][c] && g[r + 6][c] && !g[r + 7][c] && !g[r + 8][c] && !g[r + 9][c] && !g[r + 10][c];
        boolean p2 = !g[r][c] && !g[r + 1][c] && !g[r + 2][c] && !g[r + 3][c]
                && g[r + 4][c] && !g[r + 5][c] && g[r + 6][c] && g[r + 7][c] && g[r + 8][c] && !g[r + 9][c] && g[r + 10][c];
        return p1 || p2;
    }

    private static Bitmap renderBitmap(boolean[][] grid, int n, int sizePx) {
        int quiet = 4;
        int totalMods = n + quiet * 2;
        int scale = Math.max(1, sizePx / totalMods);
        int qrPx = totalMods * scale;
        int outSize = Math.max(sizePx, qrPx);
        int off = (outSize - qrPx) / 2;

        Bitmap bmp = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bmp);

        Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(Color.WHITE);
        float radius = Math.max(12f, outSize * 0.06f);
        canvas.drawRoundRect(new RectF(0, 0, outSize, outSize), radius, radius, bgPaint);

        // Sharp integer-aligned modules without anti-aliasing so camera decoders read cleanly.
        Paint darkPaint = new Paint();
        darkPaint.setAntiAlias(false);
        darkPaint.setColor(Color.BLACK);

        for (int r = 0; r < n; r++) {
            int top = off + (r + quiet) * scale;
            int bottom = top + scale;
            for (int c = 0; c < n; c++) {
                if (grid[r][c]) {
                    int left = off + (c + quiet) * scale;
                    canvas.drawRect(left, top, left + scale, bottom, darkPaint);
                }
            }
        }
        return bmp;
    }

    private static boolean[][] copyGrid(boolean[][] src, int n) {
        boolean[][] copy = new boolean[n][n];
        for (int r = 0; r < n; r++) System.arraycopy(src[r], 0, copy[r], 0, n);
        return copy;
    }

    private static final class BitWriter {
        final byte[] buf;
        int bitLen;

        BitWriter(int totalBits) {
            this.buf = new byte[(totalBits + 7) >>> 3];
        }

        void write(int val, int bits) {
            for (int i = bits - 1; i >= 0; i--) {
                if (((val >>> i) & 1) != 0) {
                    buf[bitLen >>> 3] |= (byte) (1 << (7 - (bitLen & 7)));
                }
                bitLen++;
            }
        }
    }
}
