package com.example.sessiondemo.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.events.SessionCreatedEvent;
import org.springframework.session.events.SessionDestroyedEvent;

/**
 * 演示 Spring Session 的事件机制。
 * SessionRepository 在创建/销毁会话时会发布对应事件，可用于审计、在线用户统计等场景。
 */
@Configuration
public class SessionConfig {

    private static final Logger log = LoggerFactory.getLogger(SessionConfig.class);

    @Bean
    public ApplicationListener<SessionCreatedEvent> sessionCreatedListener() {
        return event -> log.info("[SessionEvent] CREATED  sessionId={}", event.getSessionId());
    }

    @Bean
    public ApplicationListener<SessionDestroyedEvent> sessionDestroyedListener() {
        return event -> log.info("[SessionEvent] DESTROYED sessionId={}", event.getSessionId());
    }
}
