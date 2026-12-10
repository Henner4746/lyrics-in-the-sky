package de.henner.lyricsinthesky.gui;

import de.henner.lyricsinthesky.Lang;
import de.henner.lyricsinthesky.Recap;
import de.henner.lyricsinthesky.render.SkyLyricsRenderer;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

/**
 * "Dein Monat in Lyrics": the songs played most this month, how many songs there were, how many had lyrics and ran word
 * by word, and what Hoergenau learned. Counted on this PC only ({@link Recap}). The arrows go to the months before; in the
 * menu's calm look, like the question for the language.
 */
public final class RecapScreen extends Screen {
    private static final int SHADE = 0x99000000;
    private static final int PANEL = 0xE6101012;
    private static final int FRAME = 0x33FFFFFF;
    private static final int TITLE = 0xFFFFFFFF;
    private static final int BODY = 0xFFCFCFCF;
    private static final int HINT = 0xFF8E8E8E;
    private static final int ACCENT = 0xFFC9B6FF;
    private static final int PAD = 12;
    private static final int LINE = 11;
    private static final int GAP = 6;
    private static final int BUTTON_GAP = 6;

    private final Screen parent;
    private final Recap recap;
    private final Style text = SkyLyricsRenderer.regularStyle("sans");
    private YearMonth month = YearMonth.now();
    private Recap.Summary summary;
    private List<FormattedCharSequence> empty = List.of();
    private List<FormattedCharSequence> hint = List.of();
    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    public RecapScreen(Screen parent, Recap recap) {
        super(Component.literal(Lang.t("Dein Monat in Lyrics")));
        this.parent = parent;
        this.recap = recap;
    }

    private Component text(String value) {
        return Component.literal(value).withStyle(text);
    }

    @Override
    protected void init() {
        summary = recap.summary(month);
        panelWidth = Math.min(320, width - 16);
        int inner = panelWidth - 2 * PAD;
        empty = font.split(text(Lang.t("Noch kein Song in diesem Monat. Ein Song zählt, wenn er 30 Sekunden lief.")), inner);
        hint = font.split(text(Lang.t("Nur auf deinem PC gezählt, nie verschickt.")), inner);
        int list = summary.top().isEmpty() ? empty.size() * LINE : summary.top().size() * LINE;
        panelHeight = PAD + 14 + LINE + GAP + LINE + list + GAP + 4 * LINE + GAP + hint.size() * LINE + GAP + 14 + PAD;
        panelLeft = (width - panelWidth) / 2;
        panelTop = Math.max(4, (height - panelHeight) / 2);
        int y = panelTop + panelHeight - PAD - 14;
        int x = panelLeft + PAD;
        int arrow = 24;
        int close = inner - 2 * (arrow + BUTTON_GAP);
        List<YearMonth> kept = recap.months();
        boolean earlier = kept.stream().anyMatch(other -> other.isBefore(month));
        boolean later = month.isBefore(YearMonth.now());
        addRenderableWidget(new OutlineButton(font, text, x, y, arrow, text("‹"), false, () -> show(month.minusMonths(1)),
                () -> false, () -> false)).active = earlier;
        addRenderableWidget(new OutlineButton(font, text, x + arrow + BUTTON_GAP, y, close, text(Lang.t("Schließen")),
                true, this::onClose, () -> false, () -> false));
        addRenderableWidget(new OutlineButton(font, text, x + arrow + BUTTON_GAP + close + BUTTON_GAP, y, arrow,
                text("›"), false, () -> show(month.plusMonths(1)), () -> false, () -> false)).active = later;
    }

    private void show(YearMonth other) {
        month = other;
        rebuildWidgets();
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        graphics.fill(0, 0, width, height, SHADE);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, PANEL);
        graphics.outline(panelLeft, panelTop, panelWidth, panelHeight, FRAME);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        int x = panelLeft + PAD;
        int inner = panelWidth - 2 * PAD;
        int y = panelTop + PAD;
        graphics.pose().pushMatrix();
        graphics.pose().translate(x, y);
        graphics.pose().scale(1.3f, 1.3f);
        graphics.text(font, text(Lang.t("Dein Monat in Lyrics")), 0, 0, TITLE, false);
        graphics.pose().popMatrix();
        y += 14;
        graphics.text(font, text(monthName(month)), x, y, HINT, false);
        y += LINE + GAP;
        graphics.text(font, text(Lang.t("Meistgehört")), x, y, ACCENT, false);
        y += LINE;
        if (summary.top().isEmpty()) {
            for (FormattedCharSequence line : empty) {
                graphics.text(font, line, x, y, BODY, false);
                y += LINE;
            }
        } else {
            int rank = 1;
            for (Recap.Top song : summary.top()) {
                String plays = Lang.f("%d×", "%d×", song.plays());
                int playsWidth = font.width(text(plays));
                String name = rank++ + ". " + song.title() + (song.artist().isBlank() ? "" : " · " + song.artist());
                graphics.text(font, fit(name, inner - playsWidth - 8), x, y, BODY, false);
                graphics.text(font, text(plays), x + inner - playsWidth, y, TITLE, false);
                y += LINE;
            }
        }
        y += GAP;
        for (String line : stats()) {
            graphics.text(font, fit(line, inner), x, y, BODY, false);
            y += LINE;
        }
        y += GAP;
        for (FormattedCharSequence line : hint) {
            graphics.text(font, line, x, y, HINT, false);
            y += LINE;
        }
    }

    /** The month's counts, one line each, in the player's language. */
    private List<String> stats() {
        List<String> lines = new ArrayList<>(4);
        lines.add(Lang.f("%d Songs gehört, %d-mal gespielt", "%d songs heard, played %d times", summary.songs(),
                summary.plays()));
        lines.add(Lang.f("%d mit Songtext", "%d with lyrics", summary.withLyrics()));
        lines.add(Lang.f("%d Wort für Wort", "%d word by word", summary.wordTimes()));
        lines.add(Lang.f("%d von Hörgenau gelernt", "%d learned by Hörgenau", summary.learned()));
        return lines;
    }

    private FormattedCharSequence fit(String value, int maxWidth) {
        Component component = text(value);
        if (font.width(component) <= maxWidth) {
            return component.getVisualOrderText();
        }
        Component dots = text("…");
        List<FormattedCharSequence> lines = font.split(component, Math.max(10, maxWidth - font.width(dots)));
        return lines.isEmpty() ? component.getVisualOrderText()
                : FormattedCharSequence.composite(lines.get(0), dots.getVisualOrderText());
    }

    /** "Dezember 2026" or "December 2026". */
    static String monthName(YearMonth month) {
        return month.format(DateTimeFormatter.ofPattern("LLLL yyyy", Lang.english() ? Locale.ENGLISH : Locale.GERMAN));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
