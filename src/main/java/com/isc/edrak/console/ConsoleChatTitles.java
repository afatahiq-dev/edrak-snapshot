package com.isc.edrak.console;

import com.anthropic.models.messages.MessageParam;
import com.isc.edrak.console.model.ConversationModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * A console chat is named after what it is about, as a chat app names its conversations (the owner, 4 December
 * 2026: "conversations are named after the topic being discussed, not named as 'conversation …'").
 *
 * <p>When the person's first words arrive in a chat nobody has named, the console's model is asked for a short title
 * on a thread of its own, beside the turn; the turn does not wait for it. If no model answers, the first words
 * themselves, cut short, are the title. A name the person gave is never replaced. Once, when the service is ready,
 * the chats already held without a name are named the same way from their first words.
 *
 * <p>The title is the chat's {@code purpose}: a name for the person's list, nothing on the record changes
 * ({@link ConsoleChatService#rename}). It is not said to the model in the conversation.
 */
@Component
public class ConsoleChatTitles {

    private static final Logger log = LoggerFactory.getLogger(ConsoleChatTitles.class);

    static final String SYSTEM = """
            You name a conversation the way a chat app names it in its list: by the topic being discussed.
            You are given the person's opening words. Answer with the title alone: two to six words, in the
            language and script the person wrote in (Arabic stays Arabic), no quotes, no full stop, no emoji.
            Name the topic, not the act of asking: "Weekly warehouse stock counts", not "Question about stock".""";

    /** The longest title kept, in characters. */
    static final int LONGEST = 60;
    /** How much of the first words the model is shown. */
    private static final int SHOWN = 1_500;
    private static final Pattern LEAD = Pattern.compile("^(?i)(title|العنوان)\\s*[:：]\\s*");

    private final ObjectProvider<ConversationModel> model;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final boolean enabled;
    private final int backfill;
    private final Set<String> asked = ConcurrentHashMap.newKeySet();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "console-chat-titles");
        t.setDaemon(true);
        return t;
    });
    private volatile Function<String, ConsoleChatSession> loaded = id -> null;
    private volatile OutboundChatCeiling ceiling;

    public ConsoleChatTitles(ObjectProvider<ConversationModel> model, JdbcTemplate jdbc, ObjectMapper json,
                             @Value("${edrak.console.chat.titles.enabled:true}") boolean enabled,
                             @Value("${edrak.console.chat.titles.backfill:200}") int backfill) {
        this.model = model;
        this.jdbc = jdbc;
        this.json = json;
        this.enabled = enabled;
        this.backfill = Math.max(0, backfill);
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void ceiling(OutboundChatCeiling ceiling) {
        this.ceiling = ceiling;
    }

    /**
     * Whether a chat's words may be shown to the model answering now (F-014). A chat ISC's own model carried stays
     * with ISC: under a model outside it, such a chat is named from its first words, not by the model.
     */
    private boolean mayAsk(String carriedBy) {
        var held = ceiling;
        return held == null || held.now() == null || carriedBy == null || held.isOutside(carriedBy);
    }

    /** The chats the service holds in memory, so a title given here is the one its next save writes. */
    void sessions(Function<String, ConsoleChatSession> loaded) {
        this.loaded = loaded == null ? id -> null : loaded;
    }

    /** Names the chat from the person's first words, on its own thread, unless it already has a name. */
    void nameSoon(ConsoleChatSession session, String words) {
        if (!enabled || session == null || session.getPurpose() != null || words == null || words.isBlank()
                || !asked.add(session.getId())) {
            return;
        }
        var carriedBy = session.getProvenance() == null ? null : session.getProvenance().provider();
        worker.submit(() -> name(session.getId(), session, words, carriedBy));
    }

    /** Once, when the service is up: the chats held without a name, named from their first words. */
    @EventListener(ApplicationReadyEvent.class)
    void nameTheUnnamed() {
        if (!enabled || backfill == 0) {
            return;
        }
        worker.submit(() -> {
            List<String[]> unnamed;
            try {
                unnamed = jdbc.query("""
                        SELECT id, transcript::text AS transcript, model_provider FROM console_chat
                        WHERE (purpose IS NULL OR btrim(purpose) = '') AND statements > 0
                        ORDER BY opened_at DESC LIMIT ?""",
                        (rs, i) -> new String[]{rs.getString("id"), rs.getString("transcript"), rs.getString("model_provider")},
                        backfill);
            } catch (RuntimeException failure) {
                log.warn("Unnamed console chats were not read: {}", failure.getMessage());
                return;
            }
            var named = 0;
            for (var row : unnamed) {
                var words = firstWords(row[1]);
                if (words != null && asked.add(row[0]) && name(row[0], loaded.apply(row[0]), words, row[2])) {
                    named++;
                }
            }
            if (!unnamed.isEmpty()) {
                log.info("Console chats named after their topic: {} of {} held without a name.", named, unnamed.size());
            }
        });
    }

    /** Waits for the titles asked so far; for tests. */
    void awaitIdle() throws InterruptedException {
        var done = new java.util.concurrent.CountDownLatch(1);
        worker.submit(done::countDown);
        done.await(30, TimeUnit.SECONDS);
    }

    private boolean name(String id, ConsoleChatSession session, String words, String carriedBy) {
        var title = mayAsk(carriedBy) ? ask(id, words) : null;
        if (title == null) {
            title = fromWords(words);
        }
        if (title == null) {
            return false;
        }
        if (session != null && !session.nameIfUnnamed(title)) {
            return false; // the person named it meanwhile
        }
        // In memory first, so the service's next save writes it too; then the row, unless named meanwhile.
        var updated = jdbc.update("UPDATE console_chat SET purpose = ? WHERE id = ? AND (purpose IS NULL OR btrim(purpose) = '')",
                title, id);
        return updated > 0 || session != null;
    }

    private String ask(String id, String words) {
        var client = model.getIfAvailable();
        if (client == null || !client.configured()) {
            return null;
        }
        try {
            var shown = words.length() > SHOWN ? words.substring(0, SHOWN) : words;
            var message = client.complete(new ConversationModel.Request(SYSTEM,
                    List.of(MessageParam.builder().role(MessageParam.Role.USER).content(shown).build()),
                    List.of(), 400, "low", false), e -> { });
            var text = new StringBuilder();
            message.content().forEach(b -> b.text().ifPresent(t -> text.append(t.text())));
            return clean(text.toString());
        } catch (RuntimeException failure) {
            log.warn("Console chat {} was not named by the model; its first words name it: {}", id, failure.getMessage());
            return null;
        }
    }

    /** The model's answer as a title: its first line, without quotes, a leading "Title:" or a full stop. */
    static String clean(String answer) {
        if (answer == null) {
            return null;
        }
        var line = answer.strip().lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        line = LEAD.matcher(line).replaceFirst("");
        line = line.replaceAll("^[\\s\"'“”‘’«»*#`]+|[\\s\"'“”‘’«»*`.。]+$", "").strip();
        if (line.isEmpty()) {
            return null;
        }
        return cut(line);
    }

    /** The first words themselves, when no model names the chat: the first line, cut at a word. */
    static String fromWords(String words) {
        if (words == null) {
            return null;
        }
        var line = words.strip().lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        line = line.replaceAll("\\s+", " ");
        return line.isEmpty() ? null : cut(line);
    }

    private static String cut(String line) {
        if (line.length() <= LONGEST) {
            return line;
        }
        var at = line.lastIndexOf(' ', LONGEST - 1);
        return (at > LONGEST / 2 ? line.substring(0, at) : line.substring(0, LONGEST - 1)).strip() + "…";
    }

    /** The person's first words in a stored transcript, or null. */
    String firstWords(String transcript) {
        if (transcript == null || transcript.isBlank()) {
            return null;
        }
        try {
            for (var turn : json.readTree(transcript)) {
                if ("HUMAN".equals(turn.path("speaker").asString()) && !turn.path("text").asString().isBlank()) {
                    return turn.path("text").asString();
                }
            }
        } catch (RuntimeException failure) {
            return null;
        }
        return null;
    }
}
