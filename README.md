# Java Demo: Spring Session + JDBC + MySQL

一个可运行的 Spring Session 示例工程，演示如何将 HttpSession 外部化存储到 MySQL，实现会话的跨请求保持、跨进程共享与重启不丢失。

## 技术栈

| 组件 | 版本 |
| --- | --- |
| JDK | 1.8.0_131 |
| Spring Boot | 2.7.18 |
| Spring Session | 2.7.4（BOM 2021.2.3） |
| MySQL Connector/J | 8.0.33 |
| MySQL Server | 8.0.35 |
| Maven | 3.6.3 |
| 连接池 | HikariCP（由 spring-boot-starter-jdbc 引入） |

## 前置准备

本地 MySQL 已运行，账号 `root` / `root`，端口 `3306`。创建演示数据库：

```bash
mysql -uroot -proot -e "CREATE DATABASE IF NOT EXISTS spring_session_demo DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;"
```

> 表 `spring_session` 与 `spring_session_attributes` 由 `spring.session.jdbc.initialize-schema=always` 自动创建，无需手工建表。

## 构建与运行

```bash
mvn clean package -DskipTests
java -jar target/java-demo-spring-session-1.0.0.jar
```

应用监听 `http://127.0.0.1:8080`。

## HTTP 接口

| 接口 | 说明 |
| --- | --- |
| `GET /session/info` | 查看会话 ID、真实实现类、创建/访问时间、过期时间、当前属性 |
| `GET /session/set?key=&value=` | 写入会话属性 |
| `GET /session/get?key=` | 读取会话属性 |
| `GET /session/incr` | 计数器 +1，验证跨请求状态保持 |
| `GET /session/invalidate` | 使当前会话失效 |

## 验证方式

执行 `./verify.sh`（Git Bash），或手工：

```bash
curl -c /tmp/cookies.txt http://127.0.0.1:8080/session/info
curl -b /tmp/cookies.txt "http://127.0.0.1:8080/session/set?key=user&value=zhangsan"
curl -b /tmp/cookies.txt http://127.0.0.1:8080/session/incr
curl -b /tmp/cookies.txt http://127.0.0.1:8080/session/incr
curl -b /tmp/cookies.txt "http://127.0.0.1:8080/session/get?key=user"
```

查看落库数据：

```bash
mysql -uroot -proot -D spring_session_demo -e "SELECT SESSION_ID, EXPIRY_TIME FROM spring_session; SELECT * FROM spring_session_attributes;"
```

## 本地实测结果

- 首次响应 `Set-Cookie: SESSION=...`，会话实现类为 `SessionRepositoryFilter$...$HttpSessionWrapper`，证明 Spring Session 已接管容器会话。
- 连续两次 `/session/incr` 返回 `count=1`、`count=2`，属性成功持久化到 MySQL。
- 停止并重启应用后携带原 Cookie 请求，`sessionId` 不变、`user=zhangsan` 与 `count=2` 保留，计数继续到 `3`，证明会话与 JVM 生命周期解耦。

## 关键配置

```yaml
spring:
  session:
    store-type: jdbc
    timeout: 30m
    jdbc:
      initialize-schema: always
```

详见 `docs/spring-session-deep-dive.md` 技术博客（由浅入深的原理与源码解析）。
