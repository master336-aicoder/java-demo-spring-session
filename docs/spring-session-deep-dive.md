# Spring Session 深度解析：从会话丢失到集群会话治理

> 本文所有代码、配置与运行输出均来自本地真实环境验证：JDK 1.8.0_131 + Spring Boot 2.7.18 + Spring Session 2.7.4 + MySQL 8.0.35 + Maven 3.6.3。配套工程：`java-demo-spring-session`。

---

## 一、引言：一个几乎所有 Java Web 项目都会遇到的问题

单机时代，`HttpSession` 是最省心的组件：容器（Tomcat）帮你创建会话、生成 ID、通过 Cookie 回传、管理过期。业务代码只需要 `session.setAttribute("user", user)`。

但当你做以下任何一件事时，这套"省心"就会崩塌：

1. **应用集群化**：用户第一次请求打到实例 A，第二次被负载均衡打到实例 B。B 的本地内存里没有这个 Session，用户被踢回登录页。
2. **重启发布**：每次发版重启，所有在线用户全部掉线。
3. **多端共享**：Web 端和 App 端要共享登录态，但 Cookie 域名/路径不同。
4. **会话审计与管控**：想知道当前在线用户数、强制踢出某个用户——容器内部的 Session 没有统一入口。

**根因**：Servlet 规范中的 `HttpSession` 与**单个 JVM 内存**强绑定。

Spring Session 给出的答案是：**把 Session 的存储从 Web 容器里搬出来，放进一个所有实例都能访问的外部存储**（Redis、JDBC 数据库、MongoDB 等），同时保持标准 `HttpSession` API 不变——业务代码几乎零改造。

这是整篇文章的核心思想，后面所有机制都围绕它展开。

---

## 二、三种集群会话方案对比

| 方案 | 原理 | 优点 | 致命缺点 |
| --- | --- | --- | --- |
| **粘性会话（Sticky Session）** | 负载均衡把同一 IP 固定路由到同一实例 | 零改造 | 实例宕机会话全丢；扩容缩容会打乱路由 |
| **Session 复制** | Tomcat 集群通过组播同步 Session | 无需外部存储 | 节点数增加时网络风暴，内存 O(n²) 增长 |
| **集中存储（Spring Session）** | Session 写入 Redis/MySQL 等共享存储 | 无状态应用、可水平扩容、重启不丢 | 引入外部依赖；需要序列化设计 |

```mermaid
flowchart LR
    C[客户端 Cookie: SESSION=xxx] --> LB[负载均衡]
    LB --> A[应用实例 A]
    LB --> B[应用实例 B]
    A --> R[(共享存储<br/>MySQL / Redis)]
    B --> R
```

关键设计取舍：**应用实例变成无状态节点**，会话状态全部外置。这才是云原生与水平扩容的基石。

---

## 三、由浅入深第一步：15 分钟跑通 Spring Session + JDBC

### 3.1 为什么选 JDBC 作为入门示例

Redis 是生产中最常见的选择，但 JDBC 有一个不可替代的教学价值：**你能直接 `SELECT` 看到 Session 表里的数据**，所有抽象都变成肉眼可见的行与列。理解 JDBC 实现后，切换到 Redis 只是换一个 `SessionRepository` 而已。

### 3.2 依赖配置（含一个高频踩坑）

```xml
<parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>2.7.18</version>
</parent>

<dependencies>
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <!-- 关键：提供 HikariCP 连接池，否则 DataSource 无法创建 -->
    <dependency>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-jdbc</artifactId>
    </dependency>
    <dependency>
        <groupId>org.springframework.session</groupId>
        <artifactId>spring-session-jdbc</artifactId>
    </dependency>
    <dependency>
        <groupId>mysql</groupId>
        <artifactId>mysql-connector-java</artifactId>
        <version>8.0.33</version>
        <scope>runtime</scope>
    </dependency>
</dependencies>
```

> **踩坑实录（真实发生）**：最初只引入了 `spring-session-jdbc` 和 MySQL 驱动，启动直接失败：
>
> ```
> SessionRepositoryUnavailableException:
> No session repository could be auto-configured, check your configuration (session store type is 'jdbc')
> ```
>
> 用 `--debug` 查看自动配置报告，根因一目了然：
>
> ```
> JdbcSessionConfiguration:
>   Did not match:
>      - @ConditionalOnBean (types: javax.sql.DataSource) did not find any beans
> ```
>
> Spring Session JDBC 的自动配置要求容器里存在 `DataSource`。而 `spring-session-jdbc` 只传递了 `spring-jdbc`（API），**没有传递连接池实现**，导致 Boot 的 `DataSourceAutoConfiguration` 无法装配出 DataSource。补上 `spring-boot-starter-jdbc` 后一次通过：
>
> ```
> INFO  com.zaxxer.hikari.HikariDataSource : HikariPool-1 - Start completed.
> INFO  c.e.s.SpringSessionApplication : Started SpringSessionApplication in 4.445 seconds
> ```

### 3.3 核心配置

```yaml
spring:
  datasource:
    driver-class-name: com.mysql.cj.jdbc.Driver
    url: jdbc:mysql://127.0.0.1:3306/spring_session_demo?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true
    username: root
    password: root
  session:
    store-type: jdbc        # 存储后端类型：jdbc / redis / mongodb / none
    timeout: 30m            # 会话最大不活动间隔，对应 MAX_INACTIVE_INTERVAL 字段
    jdbc:
      initialize-schema: always   # 自动建表；默认 embedded 只对内存库生效，MySQL 必须设为 always
```

`initialize-schema` 的三个取值值得记住：

- `always`：每次启动都执行建表脚本（幂等，CREATE TABLE IF NOT EXISTS）
- `embedded`：仅对 H2/Derby 等内嵌库建表（**默认值**，MySQL 用户最容易踩的坑）
- `never`：完全自己管理表结构

### 3.4 验证接口

工程提供了 5 个接口，把抽象的 Session 行为变成可观测的 HTTP 响应：

| 接口 | 作用 |
| --- | --- |
| `GET /session/info` | 返回会话 ID、真实实现类、时间、属性快照 |
| `GET /session/set?key=&value=` | 写属性 |
| `GET /session/get?key=` | 读属性 |
| `GET /session/incr` | 计数器 +1，验证跨请求状态保持 |
| `GET /session/invalidate` | 会话失效 |

### 3.5 真实验证结果

首次请求：

```bash
$ curl -i http://127.0.0.1:8080/session/info
HTTP/1.1 200
Set-Cookie: SESSION=NjBhOWZhYjktNWFhYy00MmYzLTgzMGUtZDlhNzIwZTMwM2Nh; Path=/; HttpOnly; SameSite=Lax

{
  "sessionId": "60a9fab9-5aac-42f3-830e-d9a720e303ca",
  "sessionClass": "org.springframework.session.web.http.SessionRepositoryFilter$SessionRepositoryRequestWrapper$HttpSessionWrapper",
  "creationTime": "2026-12-11T00:24:00.651Z",
  "maxInactiveIntervalSeconds": 1800,
  "requestedSessionId": null,
  "attributes": {},
  "new": true
}
```

**注意 `sessionClass`**：它已经不是 Tomcat 的 `StandardSession`，而是 Spring Session 的 `HttpSessionWrapper`。这是判断 Spring Session 是否真正接管的最可靠依据。

连续两次请求 `/session/incr`，携带同一个 Cookie：

```json
{"count":1,"sessionId":"60a9fab9-5aac-42f3-830e-d9a720e303ca"}
{"count":2,"sessionId":"60a9fab9-5aac-42f3-830e-d9a720e303ca"}
```

查询 MySQL：

```sql
SELECT SESSION_ID, FROM_UNIXTIME(CREATION_TIME/1000) AS created,
       MAX_INACTIVE_INTERVAL, FROM_UNIXTIME(EXPIRY_TIME/1000) AS expires
FROM spring_session;
```

```
SESSION_ID                            created                 MAX_INACTIVE_INTERVAL  expires
60a9fab9-5aac-42f3-830e-d9a720e303ca  2026-12-11 08:24:00     1800                   2026-12-11 08:54:01
```

```sql
SELECT SESSION_PRIMARY_ID, ATTRIBUTE_NAME, LENGTH(ATTRIBUTE_BYTES) AS bytes_len
FROM spring_session_attributes;
```

```
SESSION_PRIMARY_ID                    ATTRIBUTE_NAME  bytes_len
1fb65053-1804-4fbf-8b5a-c3a25b4a2adf  count           81
1fb65053-1804-4fbf-8b5a-c3a25b4a2adf  user            15
```

**最关键的验证——重启应用后携带原 Cookie**：

```bash
$ curl -H "Cookie: SESSION=NjBhOWZhYjktNWFhYy00MmYzLTgzMGUtZDlhNzIwZTMwM2Nh" \
       http://127.0.0.1:8080/session/info
{
  "sessionId": "60a9fab9-5aac-42f3-830e-d9a720e303ca",   # ID 未变
  "attributes": {"count": 2, "user": "zhangsan"},        # 属性完整保留
  "new": false
}

$ curl -H "Cookie: ..." http://127.0.0.1:8080/session/incr
{"count":3, ...}                                          # 计数从 2 延续到 3
```

应用进程经历过一次完整停止与重启，JVM 内存已被清空，会话却完好无损——**会话生命周期与 JVM 彻底解耦**，这就是 Spring Session 存在的意义。

---

## 四、核心原理：一次请求究竟发生了什么

### 4.1 三个核心抽象

理解 Spring Session，只需要抓住三个接口：

| 接口 | 职责 | JDBC 实现 |
| --- | --- | --- |
| `Session` | 会话数据的抽象（ID、属性、过期时间） | `JdbcSession` |
| `SessionRepository` | 会话的增删改查入口 | `JdbcIndexedSessionRepository` |
| `HttpSessionIdResolver` | 从请求中读取 / 向响应中写入会话 ID | `CookieHttpSessionIdResolver`（默认） |

再加一个**过滤器**作为总调度：`SessionRepositoryFilter`。

### 4.2 请求链路

```mermaid
sequenceDiagram
    participant C as 客户端
    participant F as SessionRepositoryFilter
    participant W as HttpSessionWrapper
    participant R as JdbcIndexedSessionRepository
    participant DB as MySQL
    participant Ctrl as Controller

    C->>F: 请求 (Cookie: SESSION=xxx)
    F->>F: 包装 request / response
    F->>F: HttpSessionIdResolver 解析出 sessionId
    F->>Ctrl: filterChain.doFilter(包装后的请求)
    Ctrl->>W: request.getSession() / setAttribute()
    W->>R: findById(sessionId)
    R->>DB: SELECT ... WHERE SESSION_ID = ?
    DB-->>R: 会话行 + 属性行
    R-->>W: JdbcSession
    Ctrl->>W: setAttribute("count", 2)
    W->>W: 记录 Delta（变更项）
    Ctrl-->>F: 返回
    F->>R: commitSession() → save(session)
    R->>DB: UPDATE 变更的属性 + 过期时间
    F->>C: 响应 (Set-Cookie: SESSION=xxx)
```

**四个关键节点**：

1. **包装请求/响应**：`SessionRepositoryFilter` 继承 `OncePerRequestFilter`，用 `SessionRepositoryRequestWrapper` 和 `SessionRepositoryResponseWrapper` 替换原始对象。此后业务代码拿到的 `HttpSession` 全是代理。
2. **解析会话 ID**：默认 `CookieHttpSessionIdResolver` 从 Cookie 中读取 `SESSION` 值并 Base64 解码。
3. **业务执行**：Controller 无感知地调用标准 Servlet API，实际委托给外部存储。
4. **提交会话**：在 `finally` 块中调用 `commitSession()`，把变更写回存储，并把会话 ID 写回响应 Cookie。

这正是**装饰器模式 + 模板方法**的经典组合：业务层零侵入，横切逻辑全部收拢在 Filter 中。

### 4.3 会话 ID 是如何传递的

Cookie 值 `NjBhOWZhYjktNWFhYy00MmYzLTgzMGUtZDlhNzIwZTMwM2Nh` 看起来像乱码，其实是标准 UUID 的 Base64 URL-safe 编码：

```bash
$ echo -n 'NjBhOWZhYjktNWFhYy00MmYzLTgzMGUtZDlhNzIwZTMwM2Nh' | base64 -d
60a9fab9-5aac-42f3-830e-d9a720e303ca
```

默认 Cookie 属性：`Path=/`、`HttpOnly`（防 XSS 窃取）、`SameSite=Lax`（兼顾 CSRF 与跨站跳转）。生产环境若全站 HTTPS，务必开启 `Secure`。

### 4.4 延迟写入与 Delta 更新

如果每次 `setAttribute` 都直接写数据库，性能会惨不忍睹。Spring Session 的做法是：

- **延迟提交**：一次请求内的多次属性修改，在 Filter 的 `finally` 阶段统一 `save()` 一次。
- **脏数据检测**：`HttpSessionWrapper` 内部维护 `delta`，只有真正发生变化（新增/修改/删除）的属性才写入。
- **增量 SQL**：`JdbcIndexedSessionRepository` 只 UPDATE 变更的属性行，未变化的属性不碰。

这意味着一个 Session 有 20 个属性、本次只改了 1 个，数据库只执行 1 行属性更新 + 1 行会话元数据更新。

### 4.5 过期与清理

`EXPIRY_TIME = LAST_ACCESS_TIME + MAX_INACTIVE_INTERVAL`。每次请求都会刷新 `LAST_ACCESS_TIME` 并顺延过期时间——这对应 `httpSession.getLastAccessedTime()` 的语义。

过期数据不会立刻物理删除，而是由后台清理任务定期扫描 `EXPIRY_TIME < now` 的行删除。查询时也会带上过期条件，所以过期会话不会被还原。设计上把"逻辑过期"和"物理清理"解耦，避免高频删除影响在线请求。

---

## 五、源码级解析

### 5.1 `SessionRepositoryFilter.doFilterInternal`（简化）

```java
@Override
protected void doFilterInternal(HttpServletRequest request,
                                HttpServletResponse response,
                                FilterChain filterChain) {
    request.setAttribute(SESSION_REPOSITORY_ATTR, this.sessionRepository);

    // 1. 包装请求与响应
    SessionRepositoryRequestWrapper wrappedRequest =
        new SessionRepositoryRequestWrapper(request, response, this.servletContext);
    SessionRepositoryResponseWrapper wrappedResponse =
        new SessionRepositoryResponseWrapper(wrappedRequest, response);

    // 2. 解析会话 ID，生成策略化的请求对象
    HttpServletRequest strategyRequest =
        this.httpSessionIdResolver.resolveSessionIds(wrappedRequest);
    try {
        // 3. 业务处理
        filterChain.doFilter(strategyRequest, wrappedResponse);
    } finally {
        // 4. 统一提交：保存会话 + 回写 Cookie
        wrappedRequest.commitSession();
    }
}
```

注意 `finally`——即使 Controller 抛异常，会话变更依然会被保存，避免状态丢失。

### 5.2 `HttpSessionWrapper` 的委托逻辑

业务代码调用 `session.setAttribute()` 时，实际执行链是：

```
HttpSessionWrapper.setAttribute()
  → SessionRepositoryFilter$SessionRepositoryRequestWrapper 获取当前 Session
    → JdbcSession.setAttribute() 写入内存中的 attributes Map
      → 标记 delta（changed / removed）
        → 请求结束时由 commitSession() 触发 repository.save()
```

所以 `setAttribute` 本身**不产生数据库 IO**。这解释了为什么在高并发下 Spring Session 仍能保持不错的性能。

### 5.3 `JdbcIndexedSessionRepository` 的表结构巧思

自动创建的两张表（MySQL 8.0 实测）：

```sql
CREATE TABLE spring_session (
    PRIMARY_ID CHAR(36) NOT NULL PRIMARY KEY,
    SESSION_ID CHAR(36) NOT NULL UNIQUE,
    CREATION_TIME BIGINT NOT NULL,
    LAST_ACCESS_TIME BIGINT NOT NULL,
    MAX_INACTIVE_INTERVAL INT NOT NULL,
    EXPIRY_TIME BIGINT NOT NULL,
    PRINCIPAL_NAME VARCHAR(100),
    INDEX SPRING_SESSION_EXPIRY_IDX (EXPIRY_TIME)
);

CREATE TABLE spring_session_attributes (
    SESSION_PRIMARY_ID CHAR(36) NOT NULL,
    ATTRIBUTE_NAME VARCHAR(200) NOT NULL,
    ATTRIBUTE_BYTES BLOB NOT NULL,
    PRIMARY KEY (SESSION_PRIMARY_ID, ATTRIBUTE_NAME)
);
```

**为什么要区分 `PRIMARY_ID` 和 `SESSION_ID`？**

这是整个设计里最精妙的一处。`SESSION_ID` 是暴露给客户端的公开标识，而 `PRIMARY_ID` 是数据库内部主键。当发生会话固定攻击防护（`changeSessionId()`）时，Spring Security 会更换 `SESSION_ID`；此时属性表通过稳定的 `PRIMARY_ID` 关联，**无需改动任何属性行**。如果只有单一 ID 列，换 ID 就得级联更新所有属性，代价高昂且容易不一致。

`EXPIRY_TIME` 上的索引则是为后台清理任务服务的——没有它，清理时会全表扫描。

### 5.4 序列化策略

属性被序列化为 `ATTRIBUTE_BYTES` BLOB。默认使用 JDK 原生序列化，实测 `count=2` 占用 81 字节，`user=zhangsan` 占用 15 字节。

JDK 序列化的代价是：属性类必须实现 `Serializable`，且存在跨版本兼容问题。生产建议替换为 Jackson 或自定义 `SerializationStrategy`——不过要注意，JSON 序列化会丢失类型信息，需要额外处理类型元数据。

---

## 六、存储后端横向对比

| 后端 | 依赖 | 适用场景 | 注意事项 |
| --- | --- | --- | --- |
| **JDBC** | `spring-session-jdbc` | 已有 MySQL/PostgreSQL、需要直接审计 Session 数据 | 性能受数据库限制；需设计清理策略 |
| **Redis** | `spring-session-data-redis` | 高并发、低延迟、生产首选 | 需关注序列化与内存淘汰策略 |
| **MongoDB** | `spring-session-data-mongodb` | 文档型技术栈 | 较低频使用 |
| **Hazelcast** | `spring-session-hazelcast` | 内存网格、已有 Hazelcast 集群 | —— |

切换后端只需改 `spring.session.store-type` 并替换依赖，业务代码完全不动——这正是抽象带来的红利。

注意 Spring Boot 2.x 与 3.x 的配置差异：3.x 中 `spring.session.store-type` 已废弃，改由 classpath 上的实现自动推断。

---

## 七、进阶实战

### 7.1 事件机制：在线用户统计与审计

Spring Session 在创建/销毁会话时发布事件，工程中的 `SessionConfig` 演示了监听方式：

```java
@Bean
public ApplicationListener<SessionCreatedEvent> sessionCreatedListener() {
    return event -> log.info("[SessionEvent] CREATED  sessionId={}", event.getSessionId());
}

@Bean
public ApplicationListener<SessionDestroyedEvent> sessionDestroyedListener() {
    return event -> log.info("[SessionEvent] DESTROYED sessionId={}", event.getSessionId());
}
```

实用场景：在线用户计数（CREATED +1、DESTROYED -1）、登录审计、异常会话告警。

### 7.2 前后端分离：改用 Header 传递会话 ID

App / 小程序场景不适合 Cookie，可以换成请求头：

```java
@Bean
public HttpSessionIdResolver httpSessionIdResolver() {
    return HeaderHttpSessionIdResolver.xAuthToken();  // 默认头：X-Auth-Token
}
```

切换后客户端从 `Cookie: SESSION=xxx` 改为 `X-Auth-Token: xxx`，服务端逻辑完全不变。这就是 `HttpSessionIdResolver` 抽象的价值。

### 7.3 强制下线某个用户

由于 Session 数据集中存储，可以直接操作：

```java
// 按 SESSION_ID 删除，next 请求会创建新会话
sessionRepository.deleteById(sessionId);

// 或通过 PRINCIPAL_NAME 批量查询后删除
```

这在单机内存 Session 时代几乎无法实现。

---

## 八、踩坑记录（本地实战总结）

### 坑 1：启动失败"No session repository could be auto-configured"

**现象**：见 3.2 节。
**根因**：只有 `spring-session-jdbc`，缺连接池，`DataSource` bean 不存在。
**解决**：加 `spring-boot-starter-jdbc`（或自行配置 HikariCP/Druid）。
**排查手法**：`java -jar app.jar --debug`，看 CONDITIONS EVALUATION REPORT，比猜快十倍。

### 坑 2：MySQL 驱动版本缺失

**现象**：

```
'dependencies.dependency.version' for mysql:mysql-connector-java:jar is missing
```

**根因**：Spring Boot 2.7.18 的依赖管理已迁移到 `com.mysql:mysql-connector-j`，旧的 `mysql:mysql-connector-java` 坐标不再被托管。
**解决**：显式写 `<version>8.0.33</version>`，或改用新坐标 `com.mysql:mysql-connector-j`。

### 坑 3：表没自动创建

**现象**：应用启动正常，但查询时报 `Table 'spring_session' doesn't exist`。
**根因**：`initialize-schema` 默认值是 `embedded`，MySQL 不属于内嵌库。
**解决**：显式设置 `spring.session.jdbc.initialize-schema=always`。

### 坑 4：把 Spring Session 和原生 Session 搞混

**判断方法**：打印 `session.getClass().getName()`。若包含 `SessionRepositoryFilter$...HttpSessionWrapper`，说明 Spring Session 已生效；若是 `StandardSession`，说明你的 Filter 没注册或被覆盖。

---

## 九、最佳实践清单

1. **生产环境用 Redis**，JDBC 适合中小规模或已有数据库审计需求的场景。
2. **务必开启 HTTPS 并给 Cookie 加 `Secure`**，`HttpOnly` 默认已开启。
3. **合理设置 `timeout`**，太长浪费存储，太短影响体验；30 分钟是常见起点。
4. **建立定期清理机制**，JDBC 后端尤其要关注 `spring_session` 表膨胀。
5. **敏感数据不要放 Session**，即使外部存储也并非加密的。
6. **属性对象实现 `Serializable`**（JDK 序列化默认方案），或统一替换为 JSON 序列化并处理好类型信息。
7. **多实例部署时保证时钟一致**，`EXPIRY_TIME` 依赖服务器时间。
8. **监控 `SessionCreatedEvent` / `SessionDestroyedEvent`**，异常波动往往是攻击或 Bug 的信号。

---

## 十、总结

Spring Session 的本质是一次**关注点分离**：

- 对业务代码，它保持了 `HttpSession` 的标准 API，零侵入；
- 对基础设施，它把会话状态抽离到共享存储，让应用实例回归无状态；
- 对架构，它用 `SessionRepository` + `HttpSessionIdResolver` 两个抽象，把"存哪里"和"怎么传"变成可插拔的选择。

从 `SessionRepositoryFilter` 的请求包装，到 `HttpSessionWrapper` 的延迟写入，再到 `JdbcIndexedSessionRepository` 的 Delta 更新与双 ID 表设计——每一层都在解决一个具体问题：**如何在不改变开发者习惯的前提下，让会话摆脱对单机内存的依赖**。

一次真实的重启验证，比任何理论都更有说服力：JVM 没了，会话还在。

---

## 附录：完整复现命令

```bash
# 1. 建库
mysql -uroot -proot -e "CREATE DATABASE IF NOT EXISTS spring_session_demo DEFAULT CHARACTER SET utf8mb4;"

# 2. 构建并运行
cd D:/program/java-demo-spring-session
mvn clean package -DskipTests
java -jar target/java-demo-spring-session-1.0.0.jar

# 3. 验证（Git Bash）
./verify.sh

# 4. 观察落库
mysql -uroot -proot -D spring_session_demo -e "SELECT * FROM spring_session; SELECT * FROM spring_session_attributes;"
```
