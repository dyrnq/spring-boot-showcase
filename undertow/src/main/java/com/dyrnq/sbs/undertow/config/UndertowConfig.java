package com.dyrnq.sbs.undertow.config;

import io.undertow.UndertowOptions;
import org.springframework.boot.web.embedded.undertow.UndertowBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.xnio.Options;

/**
 * Undertow 特有的配置。
 *
 * <p>转发头（X-Forwarded-*）的处理放在 common 模块的
 * {@code com.dyrnq.sbs.common.config.ForwardedHeaderConfig}，
 * 保证三个容器的行为一致，这里不再重复注册。</p>
 */
@Configuration
public class UndertowConfig {

    @Bean
    public UndertowBuilderCustomizer undertowBuilderCustomizer() {
        return builder -> {
            builder.setSocketOption(Options.KEEP_ALIVE, true);
            builder.setServerOption(UndertowOptions.ALWAYS_SET_DATE, true);
        };
    }
}
