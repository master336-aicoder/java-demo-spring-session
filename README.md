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

---

# 关于作者

> 源码猿（master336）—— 一个把「踩过的坑」写成「别人脚下的路」的技术作者。

## 一句话介绍

**源码猿（master336）**，现就职于**某公司**，担任**高级技术架构师 / 产品售前专家**（腾讯云开发者社区认证）。长期深耕 Java 后端与分布式架构，近年将主要精力投向 **AI Agent、大模型私有化部署与工程化落地**，坚持用「能跑通、可复现、讲原理」的标准写每一篇文章。

## 身份与平台

| 平台 | 主页 | 身份 / 荣誉 |
| --- | --- | --- |
| CSDN 博客 | [master336.blog.csdn.net](https://master336.blog.csdn.net) | 人工智能领域**新星创作者**，原力等级 **298**，累计获赞 **461** 次、评论 **86** 条 |
| 腾讯云开发者社区 | [cloud.tencent.com/developer/user/1558800](https://cloud.tencent.com/developer/user/1558800) | 认证作者 · 某公司｜高级技术架构师、产品售前专家 |

## 技术视野

作者的写作版图横跨「从底层到应用、从传统工程到 AI 原生」的完整链路：

- **后端与架构**：Java、Spring / SpringBoot / SpringCloud、微服务架构、Maven
- **数据与存储**：MySQL、Redis、PostgreSQL、Greenplum、GaussDB、ETL 与大数据处理
- **运维与基础设施**：Linux、Nginx、操作系统、网络协议（TCP/UDP、HTTP/HTTPS、OSI 七层模型）、RabbitMQ
- **前端与客户端**：JavaScript、CSS、Vue.js、HTML、Android、微信小程序
- **AI 与智能化**：机器学习、NLP、图像处理、数据分析、AIGC
- **AI 工程化（近期主线）**：AI Agent 架构与多智能体协同、Ollama / ComfyUI 私有大模型部署、MCP 协议、Skill 资产化、大模型评测与上下文召回

## 写作风格

不同于「Hello World 式」的速食教程，作者的文章有三个鲜明特点：

1. **讲透原理** —— 不满足于告诉你「怎么做」，更在意解释「为什么这么做」；
2. **给出可落地的工程** —— 完整目录结构、核心代码、硬件选型、避坑清单，拿来就能改；
3. **有数据、有出处** —— 明确区分哪些是实测、哪些是预测、哪些不可横向比较，拒绝拍脑袋结论。

近期在腾讯云开发者社区连续产出《用 CodeArts 把一个自托管云相册真正做完》《Ollama 私有大模型部署与生态配置完全指南》《从零构建 AI Agent：一份写给工程师的深度开发指南》《一次讲透 HTTP 与 HTTPS》等长文，几乎保持日更节奏。

## 联系方式

- CSDN：[https://master336.blog.csdn.net](https://master336.blog.csdn.net)
- 腾讯云开发者社区：[https://cloud.tencent.com/developer/user/1558800](https://cloud.tencent.com/developer/user/1558800)

---

## ☕ 支持作者

看到这里，说明你已经陪我读到了文章的最后。

如果这些文字曾经帮你**少踩一个坑、少熬一个夜、少走一次弯路**，那它就是有价值的。写作这件事，靠的不只是兴趣，还有一台够用的机器、几个付费的实验环境、以及愿意花在查证与实测上的时间。

**你的每一份支持，都会变成下一篇文章里的一个真实实验、一次更深入的拆解。**

> 不用有压力 —— 一杯咖啡的钱，就足够让我开心很久。
> 当然，一个点赞、一条评论、一次转发，同样是最好的鼓励。

### 打赏渠道

<div align="center">

| 微信支付 | 支付宝 |
| :---: | :---: |
| ![微信支付二维码](images/wx.png) | ![支付宝二维码](images/zfb.jpg) |
| *推荐使用微信支付* | *支持信用卡 / 花呗付款* |

</div>

### 不打烊的支持方式

如果不方便打赏，下面这些同样珍贵：

- 👍 **点赞** —— 让更多人看到这篇内容
- ⭐ **收藏** —— 下次要用时能第一时间找到
- 💬 **评论** —— 你的问题常常是下一篇选题的起点
- 🔗 **转发** —— 把有用的东西分享给需要的朋友

感谢每一位读到这里的人。我们下篇文章见。

---

*Made with ❤️ by 源码猿（master336）*
