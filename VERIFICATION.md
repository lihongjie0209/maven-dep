# 0.1.0 验证记录

## 开源项目

在 Linux x86_64 上以 Java 21 运行时和默认 Profile 验证。先允许使用本地 Maven 缓存和 Central，随后逐文件核对 SHA-256，以导出包作为唯一的本地仓库，使用 --offline 重新解析同一份源码并比较两个有序文件清单。测试脚本为 scripts/verify-project.sh。模块数包括聚合项目，不含未激活的模块和源码树中没有被聚合的测试样例。

| 上游源码 | 项目数 | JAR | POM | 离线专用元数据 |
|---|---:|---:|---:|---:|
| [Spring Boot 2.2.13.RELEASE](https://github.com/spring-projects/spring-boot/tree/v2.2.13.RELEASE) | 89 | 740 | 1309 | 4 |
| [Apache Dubbo 3.3.0](https://github.com/apache/dubbo/tree/dubbo-3.3.0) | 127 | 651 | 1031 | 1 |
| [RuoYi-Vue 3.9.3](https://github.com/Yangzongzhuan/RuoYi-Vue/tree/e7e155063cfd8d6993625835b5bd3910260cc981) | 7 | 144 | 354 | 0 |
| [Spring Data Commons 3.3.0](https://github.com/spring-projects/spring-data-commons/tree/3.3.0) | 1 | 113 | 201 | 0 |
| [Apache Commons Lang 3.17.0](https://github.com/apache/commons-lang/tree/rel/commons-lang-3.17.0) | 1 | 22 | 40 | 0 |

Spring Boot 和 Dubbo 分别排除 5 和 4 条第三方 system 声明，涉及 JDK 8 的 tools.jar 等文件。计数包含父 POM、BOM 以及版本仲裁读取的描述文件。测试验证可重复解析，没有执行目标项目的生命周期，也没有与 Maven 完整构建逐项比对。不同时间的版本范围、平台条件和仓库内容可能改变结果。

## 上传

本地 HTTP 模拟私服使用若依的 498 个文件执行 sync。校验全部文件字节，重复上传应跳过全部文件，然后修改两份远端内容并再次上传，检查进程退出码 4、两条冲突记录及 PUT 次数。没有向真实私服发送数据。

## 打包

Linux 使用 Temurin 21，Windows 使用宿主机 GraalVM CE 25 的 jpackage 和 HotSpot。两个目标均为 x86_64。通过 jdeps 分析模块并保留 TLS、编码和 ZIP 支持，Linux 目录从约 173 MiB 减至 81 MiB。Windows 构建禁用可选 JVMCI 编译器并从运行时排除 jvmcicompiler.dll。单文件内嵌应用目录，首次执行在用户缓存中展开，后续执行复用。程序尚未签名。未验证 macOS。

最终版本的 9 项自动化测试通过。五个开源项目共计 4605 条文件记录，各项目的 SHA-256 校验及离线清单比较均通过。若依的 Windows 与 Linux 清单一致。两端还使用 -Plocal、-Dsdk.version=1.2.3 和 --env SDK_NAME 定位到带空格的本地文件，导出 JAR 与原件逐字节一致。模拟私服的两次重放分别为 498 个一致、496 个一致加 2 个冲突，未覆盖远端文件。
