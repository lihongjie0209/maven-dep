package dep;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class WorkflowTest {
  @TempDir Path tmp;
  final Map<String, byte[]> store = new ConcurrentHashMap<>();
  final AtomicInteger puts = new AtomicInteger();
  HttpServer server;
  String url;
  Path out;

  @BeforeEach
  void setup() throws Exception {
    out = tmp.resolve("out");
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    url = "http://127.0.0.1:" + server.getAddress().getPort() + "/repo/";
    server.createContext(
        "/repo/",
        exchange -> {
          try (exchange) {
            String path = exchange.getRequestURI().getPath();
            if (exchange.getRequestMethod().equals("PUT")) {
              puts.incrementAndGet();
              if (!"*".equals(exchange.getRequestHeaders().getFirst("If-None-Match"))) {
                exchange.sendResponseHeaders(400, -1);
                return;
              }
              store.put(path, exchange.getRequestBody().readAllBytes());
              exchange.sendResponseHeaders(201, -1);
            } else if (path.endsWith("deny")) exchange.sendResponseHeaders(403, -1);
            else if (store.containsKey(path)) {
              byte[] bytes = store.get(path);
              exchange.sendResponseHeaders(200, bytes.length);
              exchange.getResponseBody().write(bytes);
            } else exchange.sendResponseHeaders(404, -1);
          }
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  int run(String... args) {
    return new CommandLine(new Main()).execute(args);
  }

  String dependency(String id) {
    return "<dependencies><dependency><groupId>demo</groupId><artifactId>"
        + id
        + "</artifactId><version>1</version></dependency></dependencies>";
  }

  void pom(Path dir, String id, String more) throws Exception {
    Files.createDirectories(dir);
    Files.writeString(
        dir.resolve("pom.xml"),
        "<project><modelVersion>4.0.0</modelVersion><groupId>demo</groupId><artifactId>"
            + id
            + "</artifactId><version>1</version>"
            + more
            + "</project>");
  }

  void library(String id, String more) throws Exception {
    Path dir = tmp.resolve("local/demo/" + id + "/1");
    pom(dir, id, more);
    Files.move(dir.resolve("pom.xml"), dir.resolve(id + "-1.pom"));
    Files.writeString(dir.resolve(id + "-1.jar"), id);
  }

  int sync() {
    return run(
        "sync",
        tmp.toString(),
        "--offline",
        "--local-repo",
        tmp.resolve("local").toString(),
        "-o",
        out.toString(),
        "-r",
        url);
  }

  @Test
  void repeatedSyncAndConflicts() throws Exception {
    library("a", dependency("b"));
    library("b", "");
    pom(tmp, "app", dependency("a"));
    assertEquals(0, sync());
    assertEquals(4, puts.get());
    assertEquals(0, run("upload", out.toString(), "-r", url));
    for (String id : List.of("a", "b"))
      store.put("/repo/demo/" + id + "/1/" + id + "-1.jar", "conflict".getBytes());
    assertEquals(4, run("upload", out.toString(), "-r", url));
    assertEquals(4, puts.get());
  }

  @Test
  void partialExportStopsSync() throws Exception {
    library("a", dependency("missing"));
    pom(tmp, "app", dependency("a"));
    assertEquals(3, sync());
    assertTrue(Files.exists(out.resolve("repository/demo/a/1/a-1.jar")));
    assertEquals(0, puts.get());
  }

  @Test
  void forbiddenAndTampered() throws Exception {
    Files.createDirectories(out.resolve("repository"));
    Path file = Files.writeString(out.resolve("repository/deny"), "ok");
    Files.writeString(
        out.resolve("SHA256SUMS"), Uploader.hash(Files.newInputStream(file)) + "  deny");
    var uploader = new Uploader(URI.create(url));
    assertEquals(1, uploader.run(out));
    Files.writeString(file, "changed");
    assertThrows(java.io.IOException.class, () -> uploader.run(out));
    assertEquals(0, puts.get());
  }

  @Test
  void layeredProfileSelection() throws Exception {
    library("a", "");
    Path config =
        Files.writeString(
            tmp.resolve("dep.properties"), "profiles=other\nproperty.version=0\nenv.LIB=wrong\n");
    Path settings =
        Files.writeString(
            tmp.resolve("settings.xml"),
            """
<settings><profiles><profile><id>company</id><properties><group>demo</group></properties></profile></profiles>
<activeProfiles><activeProfile>company</activeProfile></activeProfiles></settings>
""");
    pom(
        tmp,
        "app",
        """
<profiles>
  <profile><id>other</id><dependencies><dependency><groupId>demo</groupId><artifactId>missing</artifactId><version>1</version></dependency></dependencies></profile>
  <profile><id>dev</id><dependencies><dependency><groupId>${group}</groupId>
  <artifactId>${env.LIB}</artifactId><version>${version}</version></dependency></dependencies></profile>
  <profile><id>auto</id><activation><property><name>flag</name></property></activation></profile>
</profiles>
""");
    assertEquals(
        0,
        run(
            "export",
            tmp.toString(),
            "--offline",
            "--local-repo",
            tmp.resolve("local").toString(),
            "-s",
            settings.toString(),
            "--config",
            config.toString(),
            "-Pdev,!other",
            "-Dversion=1",
            "-Dflag",
            "--env",
            "LIB=a",
            "-o",
            out.toString()));
    assertTrue(Files.exists(out.resolve("repository/demo/a/1/a-1.jar")));
    assertTrue(
        Files.readString(out.resolve("resolution.txt")).contains("profiles=[auto, company, dev]"));
  }

  @Test
  void unknownProfileBlocksUpload() throws Exception {
    pom(tmp, "app", "");
    assertEquals(3, run("sync", tmp.toString(), "-Pmissing", "-o", out.toString(), "-r", url));
    assertEquals(0, puts.get());
  }

  @Test
  void legacySystemPathsDoNotHideTransitives() throws Exception {
    library("b", "");
    library(
        "a",
        dependency("b")
            .replace(
                "</dependencies>",
                """
<dependency><groupId>com.sun</groupId><artifactId>tools</artifactId><version>1.8</version>
<scope>system</scope><systemPath>${tools.jar}</systemPath></dependency></dependencies>
"""));
    pom(tmp, "app", dependency("a"));
    assertEquals(0, sync());
    assertTrue(Files.exists(out.resolve("repository/demo/b/1/b-1.jar")));
    assertTrue(Files.readString(out.resolve("resolution.txt")).contains("com.sun:tools"));
    assertTrue(
        Files.readString(out.resolve("repository/demo/a/1/a-1.pom")).contains("${tools.jar}"));
  }

  void jar(Path file) throws java.io.IOException {
    Files.createDirectories(file.getParent());
    try (var out = new java.util.jar.JarOutputStream(Files.newOutputStream(file))) {
      out.putNextEntry(new java.util.jar.JarEntry("example.txt"));
      out.write(1);
      out.closeEntry();
    }
  }

  String localJar(String path) {
    return dependency("vendor")
        .replace(
            "</dependency>",
            "<scope>system</scope><systemPath>" + path + "</systemPath></dependency>");
  }

  @Test
  void systemJarGetsCoordinatesAndHashProtection() throws Exception {
    Path file = tmp.resolve("lib/Vendor SDK.jar");
    jar(file);
    pom(tmp, "app", localJar("${project.basedir}/lib/Vendor SDK.jar"));
    assertEquals(0, sync());
    String prefix = "/repo/demo/vendor/1/vendor-1";
    assertArrayEquals(Files.readAllBytes(file), store.get(prefix + ".jar"));
    assertTrue(new String(store.get(prefix + ".pom")).contains("<artifactId>vendor</artifactId>"));
    store.put(prefix + ".jar", new byte[] {1});
    assertEquals(4, run("upload", out.toString(), "-r", url));
    assertEquals(2, puts.get());
  }

  @Test
  void externalFilesRequireExplicitRoot() throws Exception {
    Path lib = tmp.resolve("shared");
    jar(lib.resolve("sdk.jar"));
    Path project = tmp.resolve("project");
    pom(project, "app", localJar("${project.basedir}/../shared/sdk.jar"));
    assertEquals(3, run("list", project.toString(), "--offline"));
    assertEquals(
        0, run("list", project.toString(), "--offline", "--allow-local-dir", lib.toString()));
  }

  @Test
  void projectFileRepoWorksOffline() throws Exception {
    library("a", dependency("b"));
    library("b", "");
    Files.move(tmp.resolve("local"), tmp.resolve("vendor"));
    pom(
        tmp,
        "app",
        "<repositories><repository><id>vendor</id><url>file://${project.basedir}/vendor</url></repository></repositories>"
            + dependency("a"));
    assertEquals(0, sync());
    assertEquals(4, puts.get());
  }
}
