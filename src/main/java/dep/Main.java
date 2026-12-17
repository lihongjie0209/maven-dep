package dep;

import java.net.URI;
import java.nio.file.*;
import java.util.*;
import picocli.CommandLine;
import picocli.CommandLine.*;

@Command(
    name = "maven-dep",
    mixinStandardHelpOptions = true,
    version = "0.1.0",
    subcommands = {CommandLine.HelpCommand.class})
public class Main {
  static class Source {
    @Parameters(index = "0", defaultValue = ".", description = "项目目录或 pom.xml")
    Path project;

    @Option(
        names = {"-s", "--settings"},
        description = "Maven settings.xml")
    Path settings;

    @Option(names = "--local-repo")
    Path local;

    @Option(names = "--offline")
    boolean offline;

    @Option(
        names = {"-P", "--profiles"},
        split = ",")
    List<String> profiles = new ArrayList<>();

    @Option(names = "--config", description = "UTF-8 解析配置文件")
    Path config;

    @Option(names = "-D", description = "Maven 属性，支持 -Dkey=value 或 -Dflag")
    List<String> definitions = new ArrayList<>();

    @Option(names = "--env", description = "传入环境变量 NAME 或 NAME=value", split = ",")
    List<String> env = new ArrayList<>();

    @Option(names = "--allow-local-dir", description = "允许读取项目目录外的 systemPath JAR 或 file 仓库，可重复")
    List<Path> allow = new ArrayList<>();

    @Option(names = "--source", description = "依赖下载仓库，默认 Maven Central")
    String url = "https://repo.maven.apache.org/maven2/";
  }

  @Command(name = "list", description = "列出解析出的依赖", mixinStandardHelpOptions = true)
  int list(@Mixin Source source) throws Exception {
    return new Extractor(source).run(null);
  }

  @Command(name = "export", description = "导出依赖到新目录", mixinStandardHelpOptions = true)
  int export(
      @Mixin Source source,
      @Option(
              names = {"-o", "--output"},
              defaultValue = "dependencies")
          Path dir)
      throws Exception {
    return new Extractor(source).run(dir);
  }

  @Command(name = "upload", description = "校验并上传已导出的文件", mixinStandardHelpOptions = true)
  int upload(
      @Parameters(defaultValue = "dependencies") Path dir,
      @Option(
              names = {"-r", "--repository"},
              required = true)
          URI repository)
      throws Exception {
    return new Uploader(repository).run(dir);
  }

  @Command(name = "sync", description = "导出成功后上传", mixinStandardHelpOptions = true)
  int sync(
      @Mixin Source source,
      @Option(
              names = {"-o", "--output"},
              defaultValue = "dependencies")
          Path dir,
      @Option(
              names = {"-r", "--repository"},
              required = true)
          URI repository)
      throws Exception {
    var uploader = new Uploader(repository);
    int result = export(source, dir);
    if (result != 0) {
      System.err.println("依赖提取不完整，已停止上传");
      return result;
    }
    return uploader.run(dir);
  }

  public static void main(String[] args) {
    System.exit(
        new CommandLine(new Main())
            .setExecutionExceptionHandler(
                (e, cmd, parsed) -> {
                  System.err.println("失败 " + e.getMessage());
                  return 1;
                })
            .execute(args));
  }
}
