package com.macrodash.feature.ask;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.FileSystemResource;

import java.io.IOException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 문답의 배포 설정(ADR 0059) — 비우면 기본값이고, 틀린 모델·상한이면 기동하지 않습니다. */
class AskConfigTest {

    /** 스프링이 부르는 생성자(글 그대로). */
    private static AskConfig spring(String model, String limit) {
        return new AskConfig(false, model, limit, false);
    }

    @Test
    @DisplayName("비운 값은 기본값 — 모델 claude-sonnet-5-6, 하루 40회. 스위치 둘은 서로 따로 켜진다")
    void blanksAreDefaults() {
        for (String blank : new String[]{null, "", "   "}) {
            assertThat(spring(blank, blank)).as("'" + blank + "'").isEqualTo(new AskConfig(false, "claude-sonnet-5-6", 40, false));
        }
        assertThat(new AskConfig(false, "", "", true)).satisfies(config -> {
            assertThat(config.enabled()).isFalse();
            assertThat(config.accountCards()).as("문답이 꺼져 있어도 따로 켜짐").isTrue();
        });
    }

    @Test
    @DisplayName("모델은 두 값만 받는다 — 다른 값·다른 판이면 받는 값을 적어 기동을 멈춘다")
    void onlyTwoModels() {
        assertThat(spring(" claude-haiku-5-5 ", "").model()).isEqualTo("claude-haiku-5-5");
        assertThat(spring("claude-sonnet-5-6", "").model()).isEqualTo("claude-sonnet-5-6");
        for (String bad : new String[]{"claude-sonnet-5-5", "claude-opus-5-6", "sonnet", "CLAUDE-SONNET-5-6"}) {
            assertThatThrownBy(() -> spring(bad, "")).as(bad).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("ASK_MODEL").hasMessageContaining("claude-sonnet-5-6 · claude-haiku-5-5").hasMessageContaining(bad);
        }
    }

    @Test
    @DisplayName("하루 상한은 1 이상의 정수 — 0·음수·글자·소수면 기동을 멈춘다")
    void limitIsAPositiveInteger() {
        assertThat(spring("", " 7 ").dailyLimit()).isEqualTo(7);
        for (String bad : new String[]{"0", "-1", "많이", "4.5", "99999999999"}) {
            assertThatThrownBy(() -> spring("", bad)).as(bad).isInstanceOf(IllegalStateException.class).hasMessageContaining("ASK_DAILY_LIMIT");
        }
    }

    /** 배포와 같은 길 — 환경변수를 application.yml이 받아 넘긴 값으로 만든 설정. */
    private static AskConfig bound(Map<String, Object> env) throws IOException {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            var sources = context.getEnvironment().getPropertySources();
            sources.addFirst(new MapPropertySource("시험이 준 환경변수", env));
            new YamlPropertySourceLoader().load("application", new FileSystemResource("src/main/resources/application.yml")).forEach(sources::addLast);
            context.register(AskConfig.class);
            context.refresh();
            return context.getBean(AskConfig.class);
        }
    }

    @Test
    @DisplayName("application.yml이 네 환경변수를 이 설정으로 넘긴다 — compose가 빈 값을 넘겨도 기본값이고, 틀린 모델이면 컨텍스트가 뜨지 않는다")
    void boundFromApplicationYml() throws IOException {
        assertThat(bound(Map.of("ASK_ENABLED", "true", "ASK_MODEL", "claude-haiku-5-5", "ASK_DAILY_LIMIT", "7", "ASK_ACCOUNT_CARDS_ENABLED", "true")))
                .isEqualTo(new AskConfig(true, "claude-haiku-5-5", 7, true));
        assertThat(bound(Map.of("ASK_ENABLED", "false", "ASK_MODEL", "", "ASK_DAILY_LIMIT", "", "ASK_ACCOUNT_CARDS_ENABLED", "false")))
                .isEqualTo(new AskConfig(false, "claude-sonnet-5-6", 40, false));
        assertThatThrownBy(() -> bound(Map.of("ASK_ENABLED", "false", "ASK_MODEL", "claude-opus-5-6", "ASK_DAILY_LIMIT", "",
                "ASK_ACCOUNT_CARDS_ENABLED", "false"))).as("꺼져 있어도 틀린 모델이면 멈춤").hasStackTraceContaining("ASK_MODEL");
    }
}
