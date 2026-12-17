package dep;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.maven.RepositoryUtils;
import org.apache.maven.model.*;
import org.apache.maven.model.building.*;
import org.apache.maven.model.io.xpp3.MavenXpp3Reader;
import org.apache.maven.model.resolution.*;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.apache.maven.settings.building.*;
import org.eclipse.aether.*;
import org.eclipse.aether.artifact.*;
import org.eclipse.aether.collection.*;
import org.eclipse.aether.connector.basic.BasicRepositoryConnectorFactory;
import org.eclipse.aether.repository.*;
import org.eclipse.aether.resolution.*;
import org.eclipse.aether.spi.connector.RepositoryConnectorFactory;
import org.eclipse.aether.spi.connector.transport.TransporterFactory;
import org.eclipse.aether.transport.file.FileTransporterFactory;
import org.eclipse.aether.transport.http.HttpTransporterFactory;
import org.eclipse.aether.util.repository.*;

final class Extractor implements ModelResolver {
  private final RepositorySystem system;
  private final DefaultRepositorySystemSession session = MavenRepositorySystemUtils.newSession();
  private final List<RemoteRepository> repos;
  private final Map<String, Path> modules = new LinkedHashMap<>();
  private final Map<Path, Model> projects = new LinkedHashMap<>();
  private final Map<String, Path> metadata = new ConcurrentSkipListMap<>();
  private final Map<String, Path> artifacts = new ConcurrentSkipListMap<>();
  private final Set<String> skipped = new ConcurrentSkipListSet<>();
  private final Set<String> errors = new ConcurrentSkipListSet<>();
  private final Main.Source source;
  private final LocalJars localJars;
  private final ResolutionContext context;

  Extractor(Main.Source source) throws Exception {
    this.source = source;
    context = new ResolutionContext(source);
    var locator = MavenRepositorySystemUtils.newServiceLocator();
    locator.setServices(ModelBuilder.class, new DescriptorModels(skipped).newInstance());
    locator.addService(RepositoryConnectorFactory.class, BasicRepositoryConnectorFactory.class);
    locator.addService(TransporterFactory.class, FileTransporterFactory.class);
    locator.addService(TransporterFactory.class, HttpTransporterFactory.class);
    system = Objects.requireNonNull(locator.getService(RepositorySystem.class), "Resolver 初始化失败");
    var settingsRequest =
        new DefaultSettingsBuildingRequest()
            .setSystemProperties(context.system)
            .setUserProperties(context.user);
    if (source.settings != null) {
      if (!Files.isRegularFile(source.settings)) throw new IOException("找不到 " + source.settings);
      settingsRequest.setUserSettingsFile(source.settings.toFile());
    }
    var settings =
        new DefaultSettingsBuilderFactory()
            .newInstance()
            .build(settingsRequest)
            .getEffectiveSettings();
    context.settings(settings);
    var mirrors = new DefaultMirrorSelector();
    for (var m : settings.getMirrors())
      mirrors.add(
          m.getId(),
          m.getUrl(),
          m.getLayout(),
          false,
          m.isBlocked(),
          m.getMirrorOf(),
          m.getMirrorOfLayouts());
    var auth = new DefaultAuthenticationSelector();
    for (var s : settings.getServers())
      auth.add(
          s.getId(),
          new AuthenticationBuilder()
              .addUsername(s.getUsername())
              .addPassword(s.getPassword())
              .build());
    session
        .setAuthenticationSelector(auth)
        .setMirrorSelector(mirrors)
        .setOffline(source.offline || settings.isOffline());
    session.setCache(new DefaultRepositoryCache());

    session.setConfigProperty("aether.connector.basic.threads", 6);
    session.setSystemProperties(context.system).setIgnoreArtifactDescriptorRepositories(true);
    String local = source.local != null ? source.local.toString() : settings.getLocalRepository();
    if (local == null)
      local = Path.of(System.getProperty("user.home"), ".m2", "repository").toString();
    session.setLocalRepositoryManager(
        system.newLocalRepositoryManager(session, new LocalRepository(local)));
    localJars = new LocalJars(source, session.getLocalRepositoryManager());
    session.setConfigProperty("aether.offline.protocols", "file");
    repos =
        system.newResolutionRepositories(
            session,
            List.of(new RemoteRepository.Builder("central", "default", source.url).build()));
    session.setRepositoryListener(
        new AbstractRepositoryListener() {
          @Override
          public void artifactResolved(RepositoryEvent event) {
            var a = event.getArtifact();
            if (event.getException() == null
                && event.getFile() != null
                && a.getExtension().equals("pom")
                && !internal(a)) record(a, event.getFile().toPath());
          }

          @Override
          public void artifactDescriptorMissing(RepositoryEvent e) {
            errors.add("缺少 POM " + e.getArtifact());
          }

          @Override
          public void artifactDescriptorInvalid(RepositoryEvent e) {
            Throwable reason = e.getException();
            while (reason != null && reason.getCause() != null && reason.getCause() != reason)
              reason = reason.getCause();
            errors.add("无效 POM " + e.getArtifact() + " " + reason);
          }

          // Keep resolver-specific version lists for replay. Never deploy cached metadata.
          @Override
          public void metadataResolved(RepositoryEvent e) {
            if (e.getFile() == null || e.getException() != null) return;
            Path file = e.getFile().toPath().toAbsolutePath().normalize();
            Path base =
                session.getLocalRepository().getBasedir().toPath().toAbsolutePath().normalize();
            if (file.startsWith(base)
                && Files.isRegularFile(file)
                && file.getFileName().toString().startsWith("maven-metadata"))
              metadata.put(base.relativize(file).toString().replace('\\', '/'), file);
          }
        });
    session.setWorkspaceReader(
        new WorkspaceReader() {
          private final WorkspaceRepository workspace = new WorkspaceRepository();

          public WorkspaceRepository getRepository() {
            return workspace;
          }

          public File findArtifact(Artifact a) {
            return internal(a) && a.getExtension().equals("pom")
                ? modules.get(key(a)).toFile()
                : null;
          }

          public List<String> findVersions(Artifact a) {
            return internal(a) ? List.of(a.getVersion()) : List.of();
          }
        });
  }

  private static String key(Artifact a) {
    return a.getGroupId() + ":" + a.getArtifactId() + ":" + a.getBaseVersion();
  }

  private boolean internal(Artifact a) {
    return modules.containsKey(key(a));
  }

  private void record(Artifact a, Path file) {
    String path = session.getLocalRepositoryManager().getPathForLocalArtifact(a).replace('\\', '/');
    artifacts.put(path, file);
  }

  // Only use repositories explicitly configured by the caller.
  public void addRepository(Repository repo) {}

  public void addRepository(Repository repo, boolean replace) {}

  public ModelResolver newCopy() {
    return this;
  }

  public ModelSource resolveModel(Parent p) throws UnresolvableModelException {
    return resolveModel(p.getGroupId(), p.getArtifactId(), p.getVersion());
  }

  public ModelSource resolveModel(Dependency d) throws UnresolvableModelException {
    return resolveModel(d.getGroupId(), d.getArtifactId(), d.getVersion());
  }

  public ModelSource resolveModel(String g, String a, String v) throws UnresolvableModelException {
    try {
      var request = new ArtifactRequest(new DefaultArtifact(g, a, "pom", v), repos, null);
      return new FileModelSource(system.resolveArtifact(session, request).getArtifact().getFile());
    } catch (Exception e) {
      throw new UnresolvableModelException(e.getMessage(), g, a, v, e);
    }
  }

  private void index(Path path) {
    Path pom =
        (Files.isDirectory(path) ? path.resolve("pom.xml") : path).toAbsolutePath().normalize();
    if (projects.containsKey(pom)) return;
    try (var in = Files.newInputStream(pom)) {
      Model model = new MavenXpp3Reader().read(in, false);
      if (projects.isEmpty()) {
        for (String k : List.of("revision", "changelist", "sha1"))
          if (model.getProperties().containsKey(k))
            context.user.putIfAbsent(k, model.getProperties().get(k));
        session.setUserProperties(context.user);
      }
      projects.put(pom, model);
      var parent = model.getParent();
      String group = model.getGroupId(), version = model.getVersion();
      if (parent != null) {
        if (group == null) group = parent.getGroupId();
        if (version == null) version = parent.getVersion();
      }
      if (version != null)
        for (String k : context.user.stringPropertyNames())
          version = version.replace("${" + k + "}", context.user.getProperty(k));
      modules.put(group + ":" + model.getArtifactId() + ":" + version, pom);
      for (String child : model.getModules()) index(pom.getParent().resolve(child));
    } catch (Exception e) {
      errors.add(pom + " " + e.getMessage());
    }
  }

  private Model effective(Path pom, Model raw) {
    Model model;
    try {
      var req =
          new DefaultModelBuildingRequest()
              .setPomFile(pom.toFile())
              .setModelResolver(this)
              .setUserProperties(context.user)
              .setProcessPlugins(false)
              .setSystemProperties(context.system)
              .setProfiles(context.external)
              .setActiveProfileIds(context.active)
              .setInactiveProfileIds(context.inactive)
              .setValidationLevel(ModelBuildingRequest.VALIDATION_LEVEL_MINIMAL);
      var result = new DefaultModelBuilderFactory().newInstance().build(req);
      context.record(pom, result);
      model = result.getEffectiveModel();
    } catch (ModelBuildingException e) {
      errors.add(pom + " 降级解析 " + e.getMessage());
      model = raw;
    }
    return model;
  }

  private void resolve(Path pom, Model model) {
    var sources = new ArrayList<RemoteRepository>();
    for (var repo : model.getRepositories()) {
      if (repo.getUrl() == null || !repo.getUrl().startsWith("file:")) continue;
      try {
        String url = repo.getUrl().replace('\\', '/').replace(" ", "%20");
        if (File.separatorChar == '\\')
          url = url.replaceFirst("^file://([A-Za-z]:/)", "file:///$1");
        Path root = localJars.checked(Path.of(java.net.URI.create(url)));
        if (!Files.isDirectory(root)) throw new IOException("仓库目录不存在 " + root);
        sources.add(
            new RemoteRepository.Builder(repo.getId(), "default", root.toUri().toString()).build());
      } catch (Exception e) {
        errors.add(pom + " 本地仓库 " + e.getMessage());
      }
    }
    sources.addAll(repos);
    var collect = new CollectRequest().setRepositories(sources);
    var types = session.getArtifactTypeRegistry();
    if (model.getDependencyManagement() != null)
      for (var d : model.getDependencyManagement().getDependencies())
        if (valid(d) && !"import".equals(d.getScope()))
          collect.addManagedDependency(RepositoryUtils.toDependency(d, types));
    for (var d : model.getDependencies()) {
      if (!valid(d)) {
        errors.add("无法导出 " + d);
        continue;
      }
      if ("system".equals(d.getScope())) {
        try {
          localJars.add(d, context.report);
        } catch (Exception e) {
          errors.add(pom + " " + d + " " + e.getMessage());
        }
        continue;
      }
      collect.addDependency(RepositoryUtils.toDependency(d, types));
    }
    DependencyResult result;
    try {
      result =
          system.resolveDependencies(
              session,
              new DependencyRequest(
                  collect,
                  (node, parents) -> node.getArtifact() == null || !internal(node.getArtifact())));
    } catch (DependencyResolutionException e) {
      errors.add(pom + " " + e.getMessage());
      result = e.getResult();
    }
    for (var r : result.getArtifactResults()) {
      if (r.isResolved()) {
        var a = r.getArtifact();
        record(a, a.getFile().toPath());
      } else errors.add("未解析 " + r.getRequest().getArtifact());
    }
  }

  private static boolean valid(Dependency d) {
    return d.getVersion() != null && !d.getVersion().isBlank() && !d.toString().contains("${");
  }

  int run(Path dir) throws IOException {
    if (dir != null && Files.exists(dir)) throw new IOException("输出目录已存在，请指定新目录 " + dir);
    index(source.project);
    Map<Path, Model> effectiveModels = new LinkedHashMap<>();
    while (effectiveModels.size() < projects.size()) {
      for (Path pom : new ArrayList<>(projects.keySet())) {
        if (effectiveModels.containsKey(pom)) continue;
        Model m = effective(pom, projects.get(pom));
        effectiveModels.put(pom, m);
        modules.put(m.getGroupId() + ":" + m.getArtifactId() + ":" + m.getVersion(), pom);
        for (String child : m.getModules()) index(pom.getParent().resolve(child));
      }
    }
    context.checkProfiles(errors);
    effectiveModels.forEach(
        (pom, model) -> {
          try {
            if (effectiveModels.size() > 1) System.err.println("解析 " + model.getArtifactId());
            resolve(pom, model);
          } catch (RuntimeException e) {
            errors.add(pom + " " + e);
          }
        });
    var generated = localJars.merge(artifacts, errors, context.report);
    var names = new TreeSet<>(artifacts.keySet());
    names.addAll(generated.keySet());
    var manifest = new ArrayList<String>();
    if (dir != null) {
      Files.createDirectories(dir.toAbsolutePath().getParent());
      Files.createDirectory(dir);
      Files.createDirectory(dir.resolve("repository"));
    }
    for (String name : names) {
      System.out.println(name);
      if (dir != null) {
        var dest = Uploader.safe(dir, "repository/" + name);
        Files.createDirectories(dest.getParent());
        if (generated.containsKey(name))
          Files.writeString(dest, generated.get(name), StandardOpenOption.CREATE_NEW);
        else Files.copy(artifacts.get(name), dest);
        manifest.add(Uploader.hash(Files.newInputStream(dest)) + "  " + name);
      }
    }
    if (!skipped.isEmpty()) {
      System.err.println("已排除第三方 POM 的非传递 system 依赖声明 " + skipped.size());
      skipped.forEach(s -> context.report.add("excluded system " + s));
    }
    errors.forEach(System.err::println);
    if (dir != null) {
      var offline = new ArrayList<String>();
      for (var entry : metadata.entrySet()) {
        var dest = Uploader.safe(dir, "repository/" + entry.getKey());
        Files.createDirectories(dest.getParent());
        Files.copy(entry.getValue(), dest);
        offline.add(Uploader.hash(Files.newInputStream(dest)) + "  " + entry.getKey());
      }
      if (!offline.isEmpty()) Files.write(dir.resolve("offline.sha256"), offline);
      Files.write(dir.resolve("resolution.txt"), context.report);
      Files.write(dir.resolve("unresolved.txt"), errors);
      Files.write(dir.resolve("SHA256SUMS"), manifest);
    }
    System.err.printf("项目 %d，依赖文件 %d，问题 %d%n", projects.size(), names.size(), errors.size());
    return errors.isEmpty() ? 0 : 3;
  }
}
