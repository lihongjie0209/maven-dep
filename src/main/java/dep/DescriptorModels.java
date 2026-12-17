package dep;

import java.util.*;
import org.apache.maven.model.*;
import org.apache.maven.model.building.*;
import org.apache.maven.model.validation.ModelValidator;

// Only used for external descriptors. A system dependency is local to its declaring project.
// Old JDK 8 descriptors reference tools.jar with unresolved paths on newer JDKs.
final class DescriptorModels extends DefaultModelBuilderFactory {
  private final Set<String> skipped;

  DescriptorModels(Set<String> skipped) {
    this.skipped = skipped;
  }

  @Override
  protected ModelValidator newModelValidator() {
    var delegate = super.newModelValidator();
    return new ModelValidator() {
      public void validateRawModel(
          Model model, ModelBuildingRequest request, ModelProblemCollector problems) {
        delegate.validateRawModel(model, request, problems);
      }

      public void validateEffectiveModel(
          Model model, ModelBuildingRequest request, ModelProblemCollector problems) {
        excludeSystem(model, model.getDependencies());
        if (model.getDependencyManagement() != null)
          excludeSystem(model, model.getDependencyManagement().getDependencies());
        delegate.validateEffectiveModel(model, request, problems);
      }
    };
  }

  private void excludeSystem(Model model, List<Dependency> deps) {
    deps.removeIf(
        d -> {
          if (!"system".equals(d.getScope())) return false;
          skipped.add(model.getId() + " -> " + d.getGroupId() + ":" + d.getArtifactId());
          return true;
        });
  }
}
