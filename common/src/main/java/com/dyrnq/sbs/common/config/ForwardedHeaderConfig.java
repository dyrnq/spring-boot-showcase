package com.dyrnq.sbs.common.config;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.ForwardedHeaderFilter;

/**
 * 让三个容器对 {@code X-Forwarded-*} 头保持一致的处理方式。
 *
 * <p>Servlet 栈里处理转发头的组件是 {@link ForwardedHeaderFilter}；WebFlux 用的
 * {@code ForwardedHeaderTransformer} 属于 reactive 栈，在 Servlet 应用中完全不会生效。
 * 放在 {@code common} 模块里，是为了让 tomcat / jetty / undertow 三个模块的行为一致，
 * 否则容器之间的对比就不公平了。</p>
 *
 * <p>注意：Spring 的 {@code ForwardedHeaderFilter} 没有「可信代理列表」这一说，
 * 会无条件信任 {@code X-Forwarded-*} 头，因此任何客户端都能伪造来源 IP。
 * 生产环境请改用容器原生的 remoteip 支持（Tomcat: {@code server.tomcat.remoteip.*}）来限制可信代理。</p>
 */
@Configuration
public class ForwardedHeaderConfig {

    @Bean
    public FilterRegistrationBean<ForwardedHeaderFilter> forwardedHeaderFilter() {
        FilterRegistrationBean<ForwardedHeaderFilter> registration =
                new FilterRegistrationBean<>(new ForwardedHeaderFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
