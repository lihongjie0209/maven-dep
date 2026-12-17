package dep;

import static java.net.http.HttpResponse.BodyHandlers;
import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.Duration;
import java.util.*;

final class Uploader {
  private final HttpClient client =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
  private final URI base;
  private final String auth;

  private record Entry(Path file, String name, String hash) {}

  Uploader(URI repo) {
    if (repo.getHost() == null
        || repo.getUserInfo() != null
        || repo.getQuery() != null
        || repo.getFragment() != null
        || !("https".equals(repo.getScheme())
            || ("http".equals(repo.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(repo.getHost()))))
      throw new IllegalArgumentException("请使用 HTTPS 仓库地址，本机测试可用 HTTP，认证信息通过环境变量传入");
    base = URI.create(repo.toString().replaceFirst("/*$", "/"));
    String user = System.getenv("MAVEN_DEP_USER");
    String password = System.getenv("MAVEN_DEP_PASSWORD");
    if ((user == null) != (password == null))
      throw new IllegalArgumentException("需同时设置 MAVEN_DEP_USER 和 MAVEN_DEP_PASSWORD");
    auth =
        user == null
            ? null
            : "Basic "
                + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(UTF_8));
  }

  static String hash(InputStream stream) throws IOException {
    try (stream) {
      var md = MessageDigest.getInstance("SHA-256");
      new DigestInputStream(stream, md).transferTo(OutputStream.nullOutputStream());
      return HexFormat.of().formatHex(md.digest());
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
  }

  static Path safe(Path root, String name) throws IOException {
    Path file = root;
    for (String part : name.split("/", -1)) {
      if (!part.matches("[a-zA-Z0-9_+.-]+") || part.equals(".") || part.equals(".."))
        throw new IOException("非法仓库路径 " + name);
      file = file.resolve(part);
      if (Files.isSymbolicLink(file)) throw new IOException("不允许符号链接 " + file);
    }
    return file;
  }

  private HttpRequest.Builder request(String name) {
    var builder = HttpRequest.newBuilder(base.resolve(name)).timeout(Duration.ofMinutes(5));
    if (auth != null) builder.header("Authorization", auth);
    return builder;
  }

  private String remote(String name) throws Exception {
    var response = client.send(request(name).GET().build(), BodyHandlers.ofInputStream());
    try (var body = response.body()) {
      return switch (response.statusCode()) {
        case 404 -> null;
        case 200 -> hash(body);
        default -> throw new IOException("GET HTTP " + response.statusCode());
      };
    }
  }

  int run(Path dir) throws Exception {
    var entries = new ArrayList<Entry>();
    for (String line : Files.readAllLines(dir.resolve("SHA256SUMS"))) {
      if (!line.matches("[a-f0-9]{64}  .+")) throw new IOException("清单格式错误");
      String name = line.substring(66);
      var file = safe(dir, "repository/" + name);
      if (!Files.isRegularFile(file)
          || !hash(Files.newInputStream(file)).equals(line.substring(0, 64)))
        throw new IOException("本地文件校验失败 " + name);
      entries.add(new Entry(file, name, line.substring(0, 64)));
    }
    var conflicts = new ArrayList<String>();
    int uploaded = 0, same = 0, errors = 0;
    for (var entry : entries) {
      String name = entry.name;
      try {
        String actual = remote(name);
        boolean missing = actual == null;
        if (missing) {
          int status =
              client
                  .send(
                      request(name)
                          .header("If-None-Match", "*")
                          .header("Content-Type", "application/octet-stream")
                          .PUT(HttpRequest.BodyPublishers.ofFile(entry.file))
                          .build(),
                      BodyHandlers.discarding())
                  .statusCode();
          if (status / 100 != 2 && status != 409 && status != 412)
            throw new IOException("PUT HTTP " + status);
          actual = remote(name);
          if (actual == null) throw new IOException("PUT HTTP " + status + "，回读失败");
          missing = status / 100 == 2;
        }
        if (!entry.hash.equals(actual))
          conflicts.add(name + "  本地=" + entry.hash + "  私服=" + actual);
        else if (missing) uploaded++;
        else same++;
      } catch (IOException e) {
        errors++;
        System.err.println(name + " " + e.getMessage());
      }
    }
    System.out.printf("上传 %d，已一致 %d，冲突 %d，失败 %d%n", uploaded, same, conflicts.size(), errors);
    if (!conflicts.isEmpty()) {
      System.err.println("SHA-256 冲突，请核对来源和版本，已有文件不会主动覆盖");
      conflicts.forEach(System.err::println);
      return 4;
    }
    return errors == 0 ? 0 : 1;
  }
}
