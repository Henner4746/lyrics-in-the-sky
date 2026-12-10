package de.henner.lyricsinthesky.lyrics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Translations from <a href="https://mymemory.translated.net">MyMemory</a> (Translated srl), which serves anyone without
 * an account or key up to 5000 characters a day, and allows programs to use its API one sentence at a time. Only the
 * line to translate and the two languages are sent; no e-mail address, so the larger daily amount stays unused.
 */
public final class MyMemoryClient implements Translations.Service {
    private static final String BASE = "https://api.mymemory.translated.net/get?";
    /** MyMemory takes at most 500 bytes per request. */
    static final int MAX_BYTES = 500;

    private final WebText web;

    public MyMemoryClient(String modVersion) {
        this.web = new WebText(modVersion, Duration.ofSeconds(15), "optional translation");
    }

    @Override
    public Optional<String> translate(String text, String from, String to) throws IOException, InterruptedException {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("q", text);
        query.put("langpair", from + "|" + to);
        Optional<String> body = web.get(BASE + WebText.query(query));
        if (body.isEmpty()) {
            return Optional.empty();
        }
        Answer answer = parse(body.get());
        if (answer.quotaFinished()) {
            throw new Translations.DailyLimit("MyMemory's free amount for today is used up");
        }
        if (answer.status() != 200) {
            throw new IOException("MyMemory answered " + answer.status() + ": " + answer.text());
        }
        return Optional.of(answer.text()).filter(translated -> !translated.isBlank());
    }

    /**
     * One answer of MyMemory.
     *
     * @param status        its own status, which also comes as text: 200 when translated, 403 for a language it does
     *                      not know, 429 when the day's amount is used up
     * @param quotaFinished the day's free amount is used up
     */
    record Answer(String text, int status, boolean quotaFinished) {}

    static Answer parse(String body) {
        JsonObject root = JsonParser.parseString(body).getAsJsonObject();
        String text = "";
        if (root.get("responseData") instanceof JsonObject data && data.get("translatedText") != null
                && data.get("translatedText").isJsonPrimitive()) {
            text = data.get("translatedText").getAsString().strip();
        }
        int status = 0;
        JsonElement code = root.get("responseStatus");
        if (code != null && code.isJsonPrimitive()) {
            try {
                status = Integer.parseInt(code.getAsString().strip());
            } catch (NumberFormatException e) {
                status = 0;
            }
        }
        JsonElement quota = root.get("quotaFinished");
        boolean finished = quota != null && quota.isJsonPrimitive() && quota.getAsBoolean()
                || status == 429 || text.startsWith("MYMEMORY WARNING");
        return new Answer(text, status, finished);
    }
}
