package com.macrodash.feature.ask;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 문답의 배포 설정({@code dashboard.ask.*}, application.yml — 재기동해야 바뀜). 값이 틀리면 기동하지 않습니다({@code PaperConfig}와 같은 방식).
 *
 * <p>텔레그램 문답의 두 값({@code dashboard.ask.telegram.enabled}·{@code bot-token})은 여기에 두지 않습니다 — record의 {@code toString}에 토큰이 실리지
 * 않게, 그 값을 쓰는 {@code feature.askbot}이 직접 읽습니다.
 *
 * @param enabled      문답을 받는가({@code ASK_ENABLED}, 기본 꺼짐)
 * @param model        답하는 모델({@code ASK_MODEL}) — {@link #MODELS} 가운데 하나
 * @param dailyLimit   하루(KST) 질문 상한({@code ASK_DAILY_LIMIT}) — 1 이상
 * @param accountCards 계좌 카드를 보이는가({@code ASK_ACCOUNT_CARDS_ENABLED}, 기본 꺼짐) — 문답이 꺼져 있어도 따로 켜집니다
 */
@Component
public record AskConfig(boolean enabled, String model, int dailyLimit, boolean accountCards) {

    /** 비워 두면 쓰는 모델. */
    public static final String DEFAULT_MODEL = "claude-sonnet-5-6";
    /** 고를 수 있는 모델 — 다른 값이면 기동하지 않습니다(부를 때마다 실패하는 문답이 조용히 뜨지 않게). */
    public static final List<String> MODELS = List.of(DEFAULT_MODEL, "claude-haiku-5-5");
    /** 비워 두면 쓰는 하루 상한. */
    public static final int DEFAULT_DAILY_LIMIT = 40;

    public AskConfig {
        if (!MODELS.contains(model)) {
            throw new IllegalStateException("dashboard.ask.model(ASK_MODEL)은 " + String.join(" · ", MODELS)
                    + " 가운데 하나여야 합니다(비우면 " + DEFAULT_MODEL + "): " + model);
        }
        if (dailyLimit < 1) {
            throw new IllegalStateException("dashboard.ask.daily-limit(ASK_DAILY_LIMIT)은 1 이상이어야 합니다(문답을 끄려면 ASK_ENABLED=false): "
                    + dailyLimit);
        }
    }

    /** 스프링이 쓰는 생성자. 모델과 상한은 글로 받습니다 — 빈 값은 기본값으로 보고, 형식이 틀리면 무엇을 고칠지 알려 주려고. */
    @Autowired
    public AskConfig(@Value("${dashboard.ask.enabled:false}") boolean enabled,
                     @Value("${dashboard.ask.model:}") String model,
                     @Value("${dashboard.ask.daily-limit:}") String dailyLimit,
                     @Value("${dashboard.ask.account-cards-enabled:false}") boolean accountCards) {
        this(enabled, blank(model) ? DEFAULT_MODEL : model.trim(), parseLimit(dailyLimit), accountCards);
    }

    private static int parseLimit(String text) {
        if (blank(text)) {
            return DEFAULT_DAILY_LIMIT;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("dashboard.ask.daily-limit(ASK_DAILY_LIMIT)은 정수여야 합니다(예: " + DEFAULT_DAILY_LIMIT + "): " + text);
        }
    }

    private static boolean blank(String text) {
        return text == null || text.isBlank();
    }
}
