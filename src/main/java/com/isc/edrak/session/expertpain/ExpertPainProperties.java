package com.isc.edrak.session.expertpain;

import com.isc.edrak.common.ArabicFold;
import com.isc.edrak.common.Classification;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Experts' pains offered to customer conversations (owner, 22 October 2026; ADR-077; ADR-079 part 2).
 *
 * @param enabled       EdrakQi offers a customer conversation the pains domain experts brought in areas close to it:
 *                      in {@code edrak.propose_pain}'s answer and as the {@code EXPERT_PAIN_PROBE} move. On unless set
 *                      false ({@code EDRAK_EXPERT_PAINS_ENABLED})
 * @param includeTest   a pain only test sessions brought (purpose or objective marked "integration test") is offered
 *                      only to a test session; true lets it reach any customer conversation, for a staging trial
 *                      ({@code EDRAK_EXPERT_PAINS_INCLUDE_TEST}, default false)
 * @param closeness     the cosine at or above which an area's description is close to what the conversation is about
 *                      now ({@code EDRAK_EXPERT_PAINS_CLOSENESS}, default 0.45)
 * @param candidates    the most pains one judgement shows the conversation model, the weightiest
 *                      ({@code EDRAK_EXPERT_PAINS_CANDIDATES}, default 40)
 * @param minConfidence the least confidence the model must give for a pain to be offered
 *                      ({@code EDRAK_EXPERT_PAINS_MIN_CONFIDENCE}, default 0.6)
 * @param perTopic      the most pains put to a conversation as moves while it stays on one topic
 *                      ({@code EDRAK_EXPERT_PAINS_PER_TOPIC}, default 3)
 * @param perSession    the most pains put to a conversation as moves over all its topics
 *                      ({@code EDRAK_EXPERT_PAINS_PER_SESSION}, default 6)
 * @param rejudgeTurns  how many new turns of the person's, on the same topic, make the model judge again
 *                      ({@code EDRAK_EXPERT_PAINS_REJUDGE_TURNS}, default 4); the areas close to it are worked out
 *                      again at the same pace
 * @param modelTimeout  how long one judgement is waited on before nothing is offered
 *                      ({@code EDRAK_EXPERT_PAINS_MODEL_TIMEOUT}, default PT30S)
 * @param modelCeiling  the most sensitive words the model may be sent, an external provider: the customer's turns and
 *                      the pains' statements alike ({@code EDRAK_EXPERT_PAINS_MODEL_CEILING}, default INTERNAL, as for
 *                      the digest and the unrecorded-words finder)
 * @param stopWords     the words, Arabic and English, that never count as shared between a pain and the customer's
 *                      words when ties are broken ({@code EDRAK_EXPERT_PAINS_STOP_WORDS}, comma-separated; empty means
 *                      {@link #DEFAULT_STOP_WORDS}). Folded as the text is
 */
@ConfigurationProperties(prefix = "edrak.expert-pains")
public record ExpertPainProperties(Boolean enabled, Boolean includeTest, Double closeness, Integer candidates,
                                   Double minConfidence, Integer perTopic, Integer perSession, Integer rejudgeTurns,
                                   Duration modelTimeout, Classification modelCeiling, List<String> stopWords) {

    public static final double DEFAULT_CLOSENESS = 0.45;
    public static final int DEFAULT_CANDIDATES = 40;
    public static final double DEFAULT_MIN_CONFIDENCE = 0.6;
    public static final int DEFAULT_PER_TOPIC = 3;
    public static final int DEFAULT_PER_SESSION = 6;
    public static final int DEFAULT_REJUDGE_TURNS = 4;

    /**
     * Words every Iraqi customer and every expert says, whatever they talk about. On production data (22 October
     * 2026) everything that cleared the old word overlap shared only these: «علي», «الي», «بعد», «يعني», «اللي»,
     * «اذا», «حتي», «غير».
     */
    public static final List<String> DEFAULT_STOP_WORDS = List.of((
            "على علي إلى الي الى من في عن مع بعد قبل بين غير حتى حتي إذا اذا اللي الذي التي الذين يعني هذا هذه هاي "
                    + "هذي هذولة ذلك هو هي انا اني آني أني احنا نحن انت انتو هم همين كان كانت يكون يصير صار تصير عند "
                    + "عدنا عدهم عندي عنده عليه عليها عليهم علينا له لها اله الها بيها بيه بيهم منو شنو شلون وين ليش "
                    + "كل بس مو ما لا اي إي أي اكو أكو ماكو هسه هسة إسه مثل نفس لان لأن لكن او أو ثم تم كما ايضا أيضا "
                    + "جدا شي شوية تقريبا تقريباً مرات أحيانا احيانا والله بالضبط خلي خل هواية كلش اكثر أكثر فقط لو "
                    + "اذن وبعدين بعدين يلا اوكي أوكي تمام زين صح نعم يگول يقول "
                    + "you we they he she not but so because about have has there when what who our his her them then "
                    + "just only some nobody every can all are was were been from that this with for and the").split(" "));

    @ConstructorBinding
    public ExpertPainProperties {
        enabled = enabled == null || enabled;
        includeTest = includeTest != null && includeTest;
        closeness = closeness == null || closeness <= 0 || closeness > 1 ? DEFAULT_CLOSENESS : closeness;
        candidates = candidates == null || candidates < 1 ? DEFAULT_CANDIDATES : candidates;
        minConfidence = minConfidence == null || minConfidence <= 0 || minConfidence > 1
                ? DEFAULT_MIN_CONFIDENCE : minConfidence;
        perTopic = perTopic == null || perTopic < 0 ? DEFAULT_PER_TOPIC : perTopic;
        perSession = perSession == null || perSession < 0 ? DEFAULT_PER_SESSION : perSession;
        rejudgeTurns = rejudgeTurns == null || rejudgeTurns < 1 ? DEFAULT_REJUDGE_TURNS : rejudgeTurns;
        modelTimeout = modelTimeout == null || modelTimeout.isNegative() || modelTimeout.isZero()
                ? Duration.ofSeconds(30) : modelTimeout;
        modelCeiling = modelCeiling == null ? Classification.INTERNAL : modelCeiling;
        var words = stopWords == null ? List.<String>of() : stopWords.stream().filter(Objects::nonNull)
                .map(String::strip).filter(w -> !w.isEmpty()).toList();
        stopWords = words.isEmpty() ? DEFAULT_STOP_WORDS : List.copyOf(words);
    }

    /** The defaults, with the switches stated: as the components' tests build them. */
    public ExpertPainProperties(Boolean enabled, Boolean includeTest, Double closeness) {
        this(enabled, includeTest, closeness, null, null, null, null, null, null, null, null);
    }

    /** The stop words folded as {@code TextSimilarity} folds the text it splits. */
    public Set<String> foldedStopWords() {
        return stopWords.stream().map(w -> ArabicFold.fold(w).toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    }
}
