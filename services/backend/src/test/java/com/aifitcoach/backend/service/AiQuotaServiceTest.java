package com.aifitcoach.backend.service;

import com.aifitcoach.backend.config.AppProperties;
import com.aifitcoach.backend.error.RateLimitedException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** 每日 AI 限额的计数规则本身：配成 0 是不限、配成负数启动就失败、到上限抛 429（接口层面的行为见 AiQuotaApiTest） */
class AiQuotaServiceTest {

    @Test
    void zeroMeansUnlimitedAndNeverTouchesTheStore() {
        AppProperties props = new AppProperties();
        props.getAi().setDailyLimit(0);
        DailyQuotaStore store = mock(DailyQuotaStore.class);

        AiQuotaService service = new AiQuotaService(store, props);
        for (int i = 0; i < 50; i++) {
            service.consume(7L);
        }

        verifyNoInteractions(store);
    }

    @Test
    void negativeLimitFailsAtStartup() {
        AppProperties props = new AppProperties();
        props.getAi().setDailyLimit(-1);

        assertThatThrownBy(() -> new AiQuotaService(new InMemoryDailyQuotaStore(), props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APP_AI_DAILY_LIMIT")
                .hasMessageContaining("-1");
    }

    @Test
    void theLimitIsPerUserAndTheRequestThatGoesOverIsTheOneRejected() {
        AppProperties props = new AppProperties();
        props.getAi().setDailyLimit(2);
        AiQuotaService service = new AiQuotaService(new InMemoryDailyQuotaStore(), props);

        assertThatCode(() -> {
            service.consume(1L);
            service.consume(1L);
        }).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.consume(1L)).isInstanceOf(RateLimitedException.class);
        // 另一个用户有自己的额度
        assertThatCode(() -> service.consume(2L)).doesNotThrowAnyException();
    }
}
