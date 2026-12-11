package com.example.sessiondemo.controller;

import com.example.sessiondemo.entity.SessionInfo;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import java.time.Instant;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 通过 HTTP 接口直观验证 Spring Session 的行为：
 * 会话 ID、属性读写、计数器、失效等。
 */
@RestController
@RequestMapping("/session")
public class SessionController {

    @GetMapping("/info")
    public SessionInfo info(HttpServletRequest request, HttpSession session) {
        return buildInfo(request, session);
    }

    @GetMapping("/set")
    public SessionInfo set(@RequestParam String key,
                           @RequestParam String value,
                           HttpServletRequest request,
                           HttpSession session) {
        session.setAttribute(key, value);
        return buildInfo(request, session);
    }

    @GetMapping("/get")
    public Map<String, Object> get(@RequestParam String key, HttpSession session) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", key);
        result.put("value", session.getAttribute(key));
        result.put("sessionId", session.getId());
        return result;
    }

    /**
     * 每次调用计数 +1，用于验证多次请求之间 Session 属性被正确持久化。
     */
    @GetMapping("/incr")
    public Map<String, Object> incr(HttpServletRequest request, HttpSession session) {
        Integer count = (Integer) session.getAttribute("count");
        int next = (count == null ? 0 : count) + 1;
        session.setAttribute("count", next);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", next);
        result.put("sessionId", session.getId());
        result.put("sessionClass", session.getClass().getName());
        result.put("requestedSessionId", request.getRequestedSessionId());
        return result;
    }

    @GetMapping("/invalidate")
    public Map<String, Object> invalidate(HttpSession session) {
        String oldId = session.getId();
        session.invalidate();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("invalidatedSessionId", oldId);
        result.put("message", "session invalidated, next request will create a new one");
        return result;
    }

    private SessionInfo buildInfo(HttpServletRequest request, HttpSession session) {
        SessionInfo info = new SessionInfo();
        info.setSessionId(session.getId());
        info.setSessionClass(session.getClass().getName());
        info.setCreationTime(Instant.ofEpochMilli(session.getCreationTime()).toString());
        info.setLastAccessedTime(Instant.ofEpochMilli(session.getLastAccessedTime()).toString());
        info.setMaxInactiveIntervalSeconds(session.getMaxInactiveInterval());
        info.setNew(session.isNew());
        info.setRequestedSessionId(request.getRequestedSessionId());

        Enumeration<String> names = session.getAttributeNames();
        while (names.hasMoreElements()) {
            String name = names.nextElement();
            info.getAttributes().put(name, session.getAttribute(name));
        }
        return info;
    }
}
