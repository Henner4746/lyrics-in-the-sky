package de.henner.lyricsinthesky.render;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix4f;

/**
 * One line in the sky in the look the mod is modelled on: word groups of different sizes on staggered,
 * gently rising rows, each group fading in when it is sung, and the whole line turned a little away from the
 * viewer so it reads with depth – one end nearer and bigger than the other. When the next line starts, this
 * one fades out softly.
 */
final class ArcLine {
    private static final long FADE_IN_MS = 260;
    /** Words start fading in this much before they are sung, so they are readable right on the beat. */
    private static final long LEAD_MS = 80;
    /** Wobble on the beat at full strength: growth, tilt in degrees, lift in font pixels. */
    private static final float KICK_SCALE = 0.05f;
    private static final float KICK_TILT_DEG = 1.6f;
    private static final float KICK_LIFT_PX = 1.2f;
    static final long EXIT_MS = 520;
    private static final float ROW_WIDTH_PX = 104f;
    private static final float ROW_INDENT_PX = 20f;
    private static final float ROW_SPACING_PX = 2f;
    private static final float GROUP_GAP_PX = 5f;
    private static final float RISE_PX = 3.5f;
    /** How far the line is turned away from the viewer, degrees, at most. */
    private static final float MAX_TWIST = 34f;
    /** The lowest row keeps at least this many degrees above the horizon, so the ground does not cover it. */
    static final float HORIZON_MARGIN_DEG = 2.5f;
    /** Closer for the lines sitting right above the hills ("natural" style). */
    static final float LOW_HORIZON_MARGIN_DEG = 1f;

    private static final class Piece {
        final FormattedCharSequence text;
        final float width;
        final float scale;
        final long appearMs;
        final float jitterY;
        final float rotation;
        /** How opaque compared with the line: 1, or less for a line under it ({@link SubLines}). */
        final float alpha;
        float x;
        float y;

        Piece(FormattedCharSequence text, float width, float scale, long appearMs, float jitterY, float rotation) {
            this(text, width, scale, appearMs, jitterY, rotation, 1f);
        }

        Piece(FormattedCharSequence text, float width, float scale, long appearMs, float jitterY, float rotation,
                float alpha) {
            this.text = text;
            this.width = width;
            this.scale = scale;
            this.appearMs = appearMs;
            this.jitterY = jitterY;
            this.rotation = rotation;
            this.alpha = alpha;
        }
    }

    /** Room between the line and a line under it, and between two lines under it, in font pixels. */
    private static final float SUB_GAP_PX = 2.5f;

    final String key;
    private Placements.Placement placement;
    private final SkyLine.Look look;
    private final Palette palette;
    private final float twist;
    private final float slope;
    private final List<Piece> pieces;
    private final float horizonMargin;
    /** Half the size of the laid-out line in font pixels. */
    private final float halfWidth;
    private final float halfHeight;
    private final List<TextRenderable> glyphs = new ArrayList<>();
    private long exitStartNanos = -1;
    private long frozenSongMs;
    /** Degrees above the horizon the ground reaches in the line's direction, measured when it appeared. */
    private float groundDeg;

    private ArcLine(String key, Placements.Placement placement, SkyLine.Look look, Palette palette, long seed,
            List<Piece> pieces, float lineHeight, float horizonMargin) {
        this.key = key;
        this.placement = placement;
        this.look = look;
        this.palette = palette;
        this.pieces = pieces;
        this.horizonMargin = horizonMargin;
        float w = 0f;
        float h = 0f;
        for (Piece piece : pieces) {
            w = Math.max(w, Math.max(Math.abs(piece.x), Math.abs(piece.x + piece.width * piece.scale)));
            h = Math.max(h, Math.max(Math.abs(piece.y), Math.abs(piece.y + lineHeight * piece.scale)));
        }
        this.halfWidth = w;
        this.halfHeight = h;
        // Turned to the left or right by a different amount every line, rows rising slightly to the right.
        float side = Easing.hash(seed, 21) < 0.5f ? -1f : 1f;
        this.twist = side * (MAX_TWIST * (0.55f + 0.45f * Easing.hash(seed, 22)));
        this.slope = -2f - 7f * Easing.hash(seed, 23);
    }

    /** @param horizonMargin degrees the lowest row keeps above the horizon */
    static ArcLine create(String key, String text, long[] wordTimes, Placements.Placement placement, SkyLine.Look look,
            Palette palette, long seed, Font font, Style style, float horizonMargin) {
        return create(key, text, wordTimes, List.of(), placement, look, palette, seed, font, style, horizonMargin);
    }

    /** @param subs smaller, fainter lines under it ({@link SubLines}), centred below the line's rows */
    static ArcLine create(String key, String text, long[] wordTimes, List<SubLines.Sub> subs,
            Placements.Placement placement, SkyLine.Look look, Palette palette, long seed, Font font, Style style,
            float horizonMargin) {
        String[] words = text.trim().split("\\s+");
        List<Piece> pieces = new ArrayList<>();
        for (VideoLayout.Group group : VideoLayout.groups(words, seed)) {
            StringBuilder joined = new StringBuilder();
            for (int w = group.first(); w < group.first() + group.count(); w++) {
                joined.append(w > group.first() ? " " : "").append(words[w]);
            }
            Component component = Component.literal(joined.toString()).withStyle(style);
            long appear = group.first() < wordTimes.length ? wordTimes[group.first()]
                    : wordTimes.length > 0 ? wordTimes[wordTimes.length - 1] : 0;
            int index = pieces.size();
            pieces.add(new Piece(component.getVisualOrderText(), font.width(component), group.scale(), appear,
                    (Easing.hash(seed, 300 + index) - 0.5f) * 2.4f, (Easing.hash(seed, 400 + index) - 0.5f) * 5f));
        }
        layout(pieces, font.lineHeight);
        pieces.addAll(below(pieces, subs, wordTimes.length > 0 ? wordTimes[0] : 0, font, style));
        return new ArcLine(key, placement, look, palette, seed, pieces, font.lineHeight, horizonMargin);
    }

    /**
     * The lines under the line as pieces of their own, one per word so background vocals come in word by word: each line
     * centred under the line's rows, which are already laid out around 0/0, a row more where one is too wide.
     */
    private static List<Piece> below(List<Piece> line, List<SubLines.Sub> subs, long lineStartMs, Font font, Style style) {
        List<Piece> pieces = new ArrayList<>();
        if (subs.isEmpty()) {
            return pieces;
        }
        float top = 0f;
        for (Piece piece : line) {
            top = Math.max(top, piece.y + font.lineHeight * piece.scale);
        }
        float gap = GROUP_GAP_PX * SkyLine.wordSpacing * 0.6f;
        for (SubLines.Sub sub : subs) {
            top += SUB_GAP_PX;
            String[] words = sub.words();
            List<Piece> row = new ArrayList<>();
            float rowWidth = 0f;
            for (int i = 0; i < words.length; i++) {
                Component component = Component.literal(words[i]).withStyle(style);
                Piece piece = new Piece(component.getVisualOrderText(), font.width(component), sub.scale(),
                        sub.timeOf(i, lineStartMs), 0f, 0f, sub.alpha());
                float width = piece.width * piece.scale;
                if (!row.isEmpty() && rowWidth + width > ROW_WIDTH_PX * 1.2f) {
                    top += centre(row, rowWidth - gap, top, font.lineHeight);
                    pieces.addAll(row);
                    row = new ArrayList<>();
                    rowWidth = 0f;
                }
                row.add(piece);
                rowWidth += width + gap;
            }
            top += centre(row, rowWidth - gap, top, font.lineHeight);
            pieces.addAll(row);
        }
        return pieces;
    }

    /** Places one row of pieces centred at {@code top}; returns its height. */
    private static float centre(List<Piece> row, float width, float top, float lineHeight) {
        float x = -width / 2f;
        float height = 0f;
        for (Piece piece : row) {
            piece.x = x;
            piece.y = top;
            x += piece.width * piece.scale + GROUP_GAP_PX * SkyLine.wordSpacing * 0.6f;
            height = Math.max(height, lineHeight * piece.scale);
        }
        return height;
    }

    /** Fills rows left to right, each row indented a little more, groups standing on a common baseline. */
    private static void layout(List<Piece> pieces, float lineHeight) {
        List<List<Piece>> rows = new ArrayList<>();
        List<Piece> row = new ArrayList<>();
        float cursor = 0f;
        for (Piece piece : pieces) {
            float width = piece.width * piece.scale;
            if (!row.isEmpty() && cursor + width > ROW_WIDTH_PX) {
                rows.add(row);
                row = new ArrayList<>();
                cursor = 0f;
            }
            row.add(piece);
            cursor += width + (GROUP_GAP_PX * SkyLine.wordSpacing);
        }
        if (!row.isEmpty()) {
            rows.add(row);
        }
        float top = 0f;
        float minX = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        for (int r = 0; r < rows.size(); r++) {
            float rowHeight = 0f;
            for (Piece piece : rows.get(r)) {
                rowHeight = Math.max(rowHeight, lineHeight * piece.scale);
            }
            float x = r * ROW_INDENT_PX;
            for (Piece piece : rows.get(r)) {
                piece.x = x;
                // Bottom-aligned: small words sit on the same line as the big ones.
                piece.y = top + rowHeight - lineHeight * piece.scale + piece.jitterY;
                x += piece.width * piece.scale + (GROUP_GAP_PX * SkyLine.wordSpacing);
                minX = Math.min(minX, piece.x);
                maxX = Math.max(maxX, x - (GROUP_GAP_PX * SkyLine.wordSpacing));
            }
            top += rowHeight + ROW_SPACING_PX;
        }
        float centerX = (minX + maxX) / 2f;
        float centerY = (top - ROW_SPACING_PX) / 2f;
        for (Piece piece : pieces) {
            piece.x -= centerX;
            piece.y -= centerY;
        }
    }

    void startExit(long nowNanos, long songPositionMs) {
        if (exitStartNanos < 0) {
            exitStartNanos = nowNanos;
            frozenSongMs = songPositionMs;
        }
    }

    boolean isExiting() {
        return exitStartNanos >= 0;
    }

    /** The laid-out line's width in font pixels. */
    float widthPx() {
        return halfWidth * 2f;
    }

    /**
     * Where the line goes, chosen once it is laid out, and how many degrees above the horizon the ground reaches in that
     * direction; the line keeps above it.
     */
    void place(Placements.Placement placement, float groundDeg) {
        this.placement = placement;
        this.groundDeg = groundDeg;
    }

    boolean isFinished(long nowNanos) {
        return exitStartNanos >= 0 && (nowNanos - exitStartNanos) / 1_000_000L > EXIT_MS;
    }

    void render(SkyLine.Frame frame, List<SkyGlyph> out) {
        float exitU = exitStartNanos < 0 ? 0f : Easing.clamp01((frame.nowNanos() - exitStartNanos) / 1e6f / EXIT_MS);
        float leave = Easing.inOutSine(exitU);
        long song = exitStartNanos >= 0 ? frozenSongMs : frame.songPositionMs();
        float atDistance = look.distance() / 100f;
        float blocksPerPixel = frame.blocksPerPixelAt100() * look.size() * atDistance;
        // A touch lighter at night, so the rose still reads against a dark sky.
        int top = ARGB.srgbLerp(0.22f * frame.nightness(), palette.text, 0xFFFFFF);
        int bottom = ARGB.srgbLerp(0.22f * frame.nightness(), palette.textBottom, 0xFFFFFF);
        // The line stands behind everything, so a row dipping below the horizon, or below the hills in its direction,
        // would vanish behind the ground. Its lowest point: the rotated half extents, a little more for the nearer,
        // bigger end of the turned line.
        double tilt = Math.toRadians(Math.abs(slope + placement.roll()));
        float drop = (float) (halfWidth * Math.sin(tilt) + halfHeight * Math.cos(tilt)) * blocksPerPixel * 1.15f;
        float elevation = GroundClearance.clear(placement.elevation(), groundDeg, drop, look.distance(), horizonMargin);
        // On the beat: the line being sung swells, lifts and tilts a little around its middle; one fading out stays calm.
        Beat.Kick kick = exitStartNanos < 0 ? frame.kick() : Beat.Kick.NONE;
        Matrix4f base = SkyLine.bannerBasis(placement.yaw() + frame.alongShift(placement), elevation, look.distance())
                .rotateY((float) Math.toRadians(twist))
                .rotateZ((float) Math.toRadians(slope + placement.roll() + KICK_TILT_DEG * kick.tilt()))
                .scale(blocksPerPixel * (1f + KICK_SCALE * kick.strength()))
                .translate(0f, -6f * leave - KICK_LIFT_PX * kick.strength(), 0f);
        for (Piece piece : pieces) {
            float t = song + LEAD_MS - piece.appearMs;
            if (t < 0f) {
                continue;
            }
            float in = Easing.outCubic(t / FADE_IN_MS);
            float alpha = frame.opacity() * in * (1f - leave) * piece.alpha;
            if (alpha < 0.01f) {
                continue;
            }
            Matrix4f pose = new Matrix4f(base)
                    .translate(piece.x, piece.y + (1f - in) * RISE_PX, 0f)
                    .rotateZ((float) Math.toRadians(piece.rotation))
                    .scale(piece.scale * (0.94f + 0.06f * in));
            float blur = (1f - in) * 1.4f + 2f * leave;
            glyphs.clear();
            GlyphEffects.collect(frame.font(), piece.text, glyphs);
            for (TextRenderable glyph : glyphs) {
                GlyphEffects.emitPlain(glyph, pose, top, bottom, alpha, 0f, blur, look.overlay(), false, out);
            }
        }
    }
}
