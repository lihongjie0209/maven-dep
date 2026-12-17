# maven-dep

[下载最新版本](https://github.com/lihongjie0209/maven-dep/releases/latest) · [构建记录](https://github.com/lihongjie0209/maven-dep/actions/workflows/package.yml)

从项目目录或 pom.xml 提取 Maven 依赖，按 Maven 仓库路径导出，再按需同步到可写的私服。目标项目无需编译，不执行它的插件、Wrapper 或扩展。工具本身基于 Java 21、Picocli、Maven Model Builder 和 Resolver。

## 使用

下载对应平台的单文件，Linux 下执行 `chmod +x maven-dep`，Windows 下使用 `.\maven-dep.exe`。首次启动会在当前用户的缓存目录下创建 `maven-dep/<镜像 SHA-256>`。需要可写、允许运行程序的缓存目录。关闭工具后可删除缓存，下次会重新解包。

```bash
maven-dep list ./project
maven-dep export ./project -o ./bundle
maven-dep upload ./bundle -r https://repo.example.com/repository/vendor/
maven-dep sync ./project -o ./new-bundle -r https://repo.example.com/repository/vendor/
```

每次导出使用新目录。重复同步同一批文件可直接重跑 upload。命令的标准输出列出仓库相对路径，诊断输出到标准错误。

- repository/ 保存解析到的外部依赖和解析期间使用的 POM，含父 POM、BOM 和部分冲突仲裁前读取的 POM。按模块解析后取并集，不包含未构建的项目内部模块。
- SHA256SUMS 是上传清单，在 repository/ 内可执行 `sha256sum -c ../SHA256SUMS`。
- unresolved.txt 记录缺失文件和模型错误。解析失败时尽可能提取其余依赖，原始 POM 降级结果可能不完整。
- resolution.txt 记录 JVM、平台、参数名和每个模块激活的 Profile。参数值不单独写入该报告。坐标和错误信息可能包含插值结果，避免传入敏感的项目属性。

## 统一解析配置

list、export、sync 共享以下选项。upload 仅读取已导出的文件，不重新解析项目。

```bash
maven-dep export ./project -o ./bundle-dev --config ./dev.properties \
  -s ~/.m2/settings.xml -P 'dev,!prod' -Drevision=1.0.0 --env REGION
```

dev.properties 使用 UTF-8，按项目需要配置。

```properties
profiles=dev,!prod
property.revision=1.0.0
env.REGION=cn
```

1. 按当前 JVM、操作系统、文件及属性条件执行 Maven 的自动激活规则。跨系统解析结果可能不同。
2. 使用 -s 显式读取 settings.xml 的 activeProfiles、Profile 属性、镜像、服务器用户名和密码、本地仓库及离线设置。默认不加载用户 Maven 配置。
3. --config 中的 profiles 在 settings 的激活列表上增删。-P 最后处理，同一 ID 最后一次指定生效。用 ! 前缀禁用，建议给参数加单引号。指定激活的 Profile 在所有模块均未生效时返回 3。
4. -Dkey=value 覆盖 property.key 和 POM 属性，-Dflag 代表 true。--env NAME 从当前进程传入指定变量，--env NAME=value 直接赋值，覆盖配置的 env.NAME，供 POM 的 `${env.NAME}` 使用。不要把私服上传密码作为 POM 属性传入。
5. --local-repo 优先于 settings 的 localRepository，默认 ~/.m2/repository。--offline 禁止远程下载。默认下载源为 Maven Central，用 --source 指定单个仓库地址，仍应用 settings 镜像规则。建议指定能够代理各依赖来源的仓库组。支持项目依赖声明使用的本地 file 仓库，忽略项目和传递依赖声明的额外网络仓库。不自动执行 .mvn/maven.config 或读取 MAVEN_ARGS。

验证离线解析时保持相同的项目、Profile、属性和环境，替换本地仓库路径。

```bash
maven-dep list ./project --offline --local-repo ./bundle/repository
```

## 本地 JAR

项目或子模块声明的 systemPath 会自动解析。以生效的 Maven 坐标命名，不要求本地文件名带版本号。

```xml
<dependency>
  <groupId>com.example</groupId>
  <artifactId>vendor-sdk</artifactId>
  <version>1.0</version>
  <scope>system</scope>
  <systemPath>${project.basedir}/libs/vendor.jar</systemPath>
</dependency>
```

- 默认允许项目目录内的 JAR 和 file 仓库。可重复传入 `--allow-local-dir /opt/vendor` 授权其他目录。路径按真实文件位置检查。文件缺失、无法打开为 JAR 或相同坐标对应不同内容时报告问题并拦截 sync。
- 普通 systemPath JAR 保留原始字节，若本次没有解析到相同坐标的 POM，生成最小 POM 并在 resolution.txt 标记。不会猜测 JAR 的传递依赖，也不会扫描未在 POM 声明的零散文件。项目原有 systemPath 仍需指向本地文件，上传不会修改源项目的依赖方式。
- 对于带 POM 的本地 Maven 仓库，可在项目 repositories 中指定 `file://${project.basedir}/vendor`。普通依赖会解析传递依赖。若父 POM 或 BOM 也只存在于此目录，使用 `--local-repo ./vendor --offline`。
- 第三方 POM 的 system 声明只在第三方自己的构建机上生效，不向当前项目传递。解析器从外部依赖模型中排除这些声明并记录，导出的原始 POM 不变。

## 上传规则

目标为支持 GET、PUT 的 Maven hosted 仓库。只允许 HTTPS 和本机回环 HTTP。通过环境变量 MAVEN_DEP_USER 和 MAVEN_DEP_PASSWORD 一起提供 Basic 认证，未设置则匿名访问。下载端的 settings.xml 与上传端的认证相互独立。

上传前检查整份本地清单。对每个远端文件 GET 并计算 SHA-256，一致则跳过，不一致则保留远端文件、继续检查并在结束时输出全部冲突路径及双方哈希。只有 404 会触发带 If-None-Match: * 的 PUT，之后回读校验。401、403 和服务器错误均不会被当成缺失。私服应允许读取并启用禁止覆盖策略，避免并发写入时服务器忽略条件请求。同步不具备事务回滚能力，冲突文件以外的缺失文件仍会上传。

退出码为 0 成功、1 操作失败、2 命令参数错误、3 提取不完整、4 存在哈希冲突。sync 遇到提取不完整会停止。确认接受部分结果后可以单独 upload。

当前适用于固定版本依赖搬运，不生成 Maven 部署元数据或签名，不负责时间戳 SNAPSHOT 发布、构建插件或完整离线构建。解析版本范围时将读取到的仓库元数据一并保留在 repository 中，另附 offline.sha256。此类文件只供同仓库 ID 离线复验，不上传。尚未覆盖所有 Maven settings 功能，例如加密密码、代理及 Profile 仓库列表。

## 构建

- JVM 版本需要 JDK 21 和 Maven 3.9。执行 `mvn clean package`，随后执行 `java -jar target/app/maven-dep-0.1.0.jar --help`，保留相邻依赖 JAR。
- 自带运行时的版本另需 Go 1.25 和 Bash。在对应系统上执行 `bash package.sh`。脚本接受 Maven 构建参数，生成 target/dist 下的 jpackage 应用、压缩包和单文件。Windows 使用 Git Bash。Go 只用于生成单文件入口，无第三方 Go 依赖。
- GitHub Actions 在 Linux、Windows 和 macOS 上分别构建，上传 CI 产物。当前不自动发布到公开 Release。单文件需保留执行权限。macOS 尚未签名和公证。
- 可用 `python3 scripts/verify-upload.py 启动器 项目目录 导出目录/repository` 在回环地址测试首次上传、重复上传及两个哈希冲突。测试服务将文件保存在内存中。
