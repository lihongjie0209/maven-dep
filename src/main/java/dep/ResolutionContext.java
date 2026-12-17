package dep;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.maven.model.Profile;
import org.apache.maven.model.building.ModelBuildingResult;
import org.apache.maven.settings.Settings;
import org.apache.maven.settings.SettingsUtils;

final class ResolutionContext {
  final Properties system = new Properties(), user = new Properties();
  final List<String> active = new ArrayList<>(),
      inactive = new ArrayList<>(),
      report = new ArrayList<>();
  final List<Profile> external = new ArrayList<>();
  private final Set<String> found = new TreeSet<>();
  private final List<String> selected = new ArrayList<>();

  ResolutionContext(Main.Source options) throws IOException {
    system.putAll(System.getProperties());
    if (options.config != null) {
      var config = new Properties();
      try (var reader = Files.newBufferedReader(options.config)) {
        config.load(reader);
      }
      for (String key : config.stringPropertyNames()) {
        String value = config.getProperty(key);
        if (key.equals("profiles")) selected.addAll(Arrays.asList(value.split(",")));
        else if (key.startsWith("property.")) user.setProperty(key.substring(9), value);
        else if (key.startsWith("env.")) system.setProperty(key, value);
        else throw new IOException("未知配置项 " + key);
      }
    }
    selected.addAll(options.profiles);
    for (String d : options.definitions) {
      String[] pair = d.split("=", 2);
      user.setProperty(pair[0], pair.length > 1 ? pair[1] : "true");
    }
    for (String spec : options.env) {
      String[] pair = spec.split("=", 2);
      String value = pair.length > 1 ? pair[1] : System.getenv(pair[0]);
      if (value == null) throw new IOException("环境变量未设置 " + pair[0]);
      system.setProperty("env." + pair[0], value);
    }
    report.add(
        "java="
            + System.getProperty("java.version")
            + " os="
            + System.getProperty("os.name")
            + " arch="
            + System.getProperty("os.arch"));
    report.add("properties=" + new TreeSet<>(user.stringPropertyNames()));
    report.add(
        "environment="
            + system.stringPropertyNames().stream()
                .filter(k -> k.startsWith("env."))
                .sorted()
                .toList());
  }

  void settings(Settings settings) {
    for (var p : settings.getProfiles()) external.add(SettingsUtils.convertFromSettingsProfile(p));
    active.addAll(settings.getActiveProfiles());
    for (String spec : selected) {
      String id = spec.trim();
      boolean off = id.startsWith("!") || id.startsWith("-");
      if (off || id.startsWith("+")) id = id.substring(1);
      if (id.isBlank()) throw new IllegalArgumentException("Profile 名称为空");
      active.remove(id);
      inactive.remove(id);
      (off ? inactive : active).add(id);
    }
    report.add("enabled=" + active + " disabled=" + inactive);
  }

  void record(Path pom, ModelBuildingResult result) {
    Set<String> profiles = new TreeSet<>();
    for (String model : result.getModelIds())
      for (Profile p : result.getActivePomProfiles(model)) profiles.add(p.getId());
    for (Profile p : result.getActiveExternalProfiles()) profiles.add(p.getId());
    found.addAll(profiles);
    report.add(pom + " profiles=" + profiles);
  }

  void checkProfiles(Set<String> errors) {
    for (String id : active) if (!found.contains(id)) errors.add("指定的 Profile 未激活 " + id);
    System.err.println("已激活 Profile " + found);
  }
}
