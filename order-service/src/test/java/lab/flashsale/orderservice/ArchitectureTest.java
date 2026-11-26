package lab.flashsale.orderservice;

import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** CLAUDE.md, Layered architecture: dependencies point down only. When this fails, move the code, keep the rule. */
@AnalyzeClasses(packages = "lab.flashsale.orderservice", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule layers = layeredArchitecture().consideringOnlyDependenciesInLayers()
      .layer("Entry").definedBy("..entry..")
      .layer("Config").definedBy("..config..")
      .layer("Service").definedBy("..service..")
      .layer("Port").definedBy("..port..")
      .layer("Adapter").definedBy("..adapter..")
      .whereLayer("Entry").mayNotBeAccessedByAnyLayer()
      .whereLayer("Config").mayNotBeAccessedByAnyLayer()
      .whereLayer("Service").mayOnlyBeAccessedByLayers("Entry", "Config")
      .whereLayer("Port").mayOnlyBeAccessedByLayers("Service", "Adapter")
      .whereLayer("Adapter").mayOnlyBeAccessedByLayers("Config");

  /** Domain values (records every layer may use) depend on no layer above them. */
  @ArchTest
  static final ArchRule domainDependsOnNoLayer = noClasses()
      .that().resideInAPackage("..domain..")
      .should().dependOnClassesThat().resideInAnyPackage("..entry..", "..config..", "..service..", "..port..",
          "..adapter..");

  @ArchTest
  static final ArchRule servicesAndPortsStayFreeOfFrameworks = noClasses()
      .that().resideInAnyPackage("..domain..", "..service..", "..port..")
      .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "io.lettuce..");
}
