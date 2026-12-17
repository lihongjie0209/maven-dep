package dep;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.JarFile;
import org.apache.maven.model.*;
import org.apache.maven.model.io.xpp3.MavenXpp3Writer;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.LocalRepositoryManager;

final class LocalJars {
  private final List<Path> roots = new ArrayList<>();
  private final Map<String, Path> jars = new TreeMap<>();
  private final Map<String, String> poms = new TreeMap<>();
  private final Set<String> conflicts = new TreeSet<>();
  private final LocalRepositoryManager manager;

  LocalJars(Main.Source source, LocalRepositoryManager manager) throws IOException {
    this.manager = manager;
    Path project = source.project.toRealPath();
    roots.add(Files.isDirectory(project) ? project : project.getParent());
    for (Path path : source.allow) {
      if (!Files.isDirectory(path)) throw new IOException("无效的本地依赖目录 " + path);
      roots.add(path.toRealPath());
    }
  }

  Path checked(Path path) throws IOException {
    Path file = path.toRealPath();
    if (roots.stream().noneMatch(file::startsWith))
      throw new IOException("项目外路径需通过 --allow-local-dir 指定 " + path);
    return file;
  }

  private String path(Dependency d, String extension, String classifier) {
    var a =
        new DefaultArtifact(
            d.getGroupId(), d.getArtifactId(), classifier, extension, d.getVersion());
    return manager.getPathForLocalArtifact(a).replace('\\', '/');
  }

  void add(Dependency d, List<String> report) throws IOException {
    if (d.getSystemPath() == null || !"jar".equals(d.getType()))
      throw new IOException("需要 systemPath 和 jar 类型");
    Path file = checked(Path.of(d.getSystemPath()));
    if (!Files.isRegularFile(file) || !file.toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
      throw new IOException("需要普通 JAR 文件 " + file);
    try (JarFile ignored = new JarFile(file.toFile(), false)) {}
    String name = path(d, "jar", d.getClassifier());
    Path previous = jars.putIfAbsent(name, file);
    if (previous != null && Files.mismatch(previous, file) != -1) {
      conflicts.add(name);
      throw new IOException("同坐标本地 JAR 内容不同 " + previous + " 和 " + file);
    }
    var model = new Model();
    model.setModelVersion("4.0.0");
    model.setGroupId(d.getGroupId());
    model.setArtifactId(d.getArtifactId());
    model.setVersion(d.getVersion());
    var xml = new StringWriter();
    new MavenXpp3Writer().write(xml, model);
    poms.put(path(d, "pom", ""), xml.toString());
    report.add("systemPath " + name + " <- " + file);
  }

  Map<String, String> merge(Map<String, Path> artifacts, Set<String> errors, List<String> report)
      throws IOException {
    for (var e : jars.entrySet()) {
      String name = e.getKey();
      Path existing = artifacts.get(name);
      if (existing != null && Files.mismatch(existing, e.getValue()) != -1) {
        errors.add("本地 JAR 与仓库同坐标文件冲突 " + name);
        conflicts.add(name);
      }
      if (conflicts.contains(name)) artifacts.remove(name);
      else artifacts.put(name, e.getValue());
    }
    poms.keySet().removeAll(artifacts.keySet());
    poms.keySet().forEach(name -> report.add("generated POM " + name));
    return poms;
  }
}
