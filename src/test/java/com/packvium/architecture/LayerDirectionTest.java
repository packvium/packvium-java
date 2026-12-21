package com.packvium.architecture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Imports between packages only point down the layers of docs/ARCHITECTURE.md. The PHP port's
 * LayerDirectionTest is the model; the .NET and Go ports hold the same line.
 *
 * <p>Every {@code .java} file under {@code src/main/java} is read for its package and its
 * {@code import com.packvium...} lines, and each edge is checked against {@link #LAYER_TABLE}.
 */
final class LayerDirectionTest {
  private static final String ROOT_PACKAGE = "com.packvium";
  private static final Path SOURCE_ROOT = Path.of("src", "main", "java");

  private static final int RANK_UNITS = 0;
  private static final int RANK_DOMAIN = 1;
  private static final int RANK_CORE = 2;
  private static final int RANK_PACKER = 3;
  private static final int RANK_SERIALIZATION = 4;
  private static final int RANK_APPLICATION = 5;
  private static final int RANK_TOOLING = 6;
  private static final int RANK_COMMERCE = 7;

  private static final Pattern PACKAGE_PATTERN = Pattern.compile("^package\\s+([\\w.]+);", Pattern.MULTILINE);
  private static final Pattern IMPORT_PATTERN =
      Pattern.compile(
          "^import\\s+(?:static\\s+)?(" + Pattern.quote("com.packvium") + "[\\w.*]*)\\s*;", Pattern.MULTILINE);

  /** One table places every package in a layer. A package belongs to the longest listed package that covers it. */
  private static final List<Layer> LAYER_TABLE = List.of(
      new Layer("Units", RANK_UNITS, List.of("com.packvium.unit", "com.packvium.support")),
      new Layer("Domain", RANK_DOMAIN, List.of("com.packvium.domain")),
      new Layer(
          "Core",
          RANK_CORE,
          List.of(
              "com.packvium.constraint",
              "com.packvium.algorithm",
              "com.packvium.extension",
              "com.packvium.objective",
              "com.packvium.result",
              "com.packvium.config",
              "com.packvium.sequence",
              "com.packvium.validation",
              "com.packvium.policy",
              "com.packvium.explain",
              "com.packvium.execution")),
      new Layer("Packer", RANK_PACKER, List.of(ROOT_PACKAGE)),
      new Layer("Serialization", RANK_SERIALIZATION, List.of("com.packvium.serialization", "com.packvium.nested")),
      new Layer(
          "Application",
          RANK_APPLICATION,
          List.of(
              "com.packvium.artifacts",
              "com.packvium.revisions",
              "com.packvium.outcomes",
              "com.packvium.pareto",
              "com.packvium.simulation",
              "com.packvium.holdout",
              "com.packvium.recommendations",
              "com.packvium.locks")),
      new Layer("Tooling", RANK_TOOLING, List.of("com.packvium.cli")),
      new Layer("Commerce", RANK_COMMERCE, List.of("com.packvium.commerce")));

  /**
   * Upward edges that exist today, as "file => imported package", each listed with its reason. The
   * test fails on a new edge and on a listed edge that has gone, so the list can only shrink.
   */
  private static final List<String> KNOWN_EXCEPTIONS = List.of(
      // Support is the Units tier, but request admission and the fixed-placement shape are built from
      // Domain, Config and Validation types, and their refusals are Serialization's InvalidRequestException.
      "com/packvium/support/FixedPlacementShape.java => com.packvium.domain",
      "com/packvium/support/FixedPlacementShape.java => com.packvium.validation",
      "com/packvium/support/ObjectRefusal.java => com.packvium.serialization",
      "com/packvium/support/RequestObjects.java => com.packvium.config",
      "com/packvium/support/RequestObjects.java => com.packvium.domain",
      "com/packvium/support/RequestObjects.java => com.packvium.serialization",
      "com/packvium/support/RequestObjects.java => com.packvium.validation",
      "com/packvium/support/RequestRules.java => com.packvium.domain",
      "com/packvium/support/RequestRules.java => com.packvium.serialization",
      // Validation reports refusals through Serialization's InvalidRequestException and reads results
      // through its JsonReader, both of which sit above Core.
      "com/packvium/validation/FixedPlacementException.java => com.packvium.serialization",
      "com/packvium/validation/ResultValidator.java => com.packvium.serialization");

  @Test
  void realTreeImportsPointDownTheLayersExceptTheKnownOnes() throws IOException {
    List<String> violations = violations(readSourceFiles());

    assertEquals(List.of(), violations.stream().filter(edge -> !KNOWN_EXCEPTIONS.contains(edge)).toList());
    assertEquals(List.of(), KNOWN_EXCEPTIONS.stream().filter(edge -> !violations.contains(edge)).toList());
  }

  @Test
  void everyPackageIsPlacedInTheLayerTable() throws IOException {
    assertEquals(List.of(), unplaced(readSourceFiles()));
  }

  @Test
  void flagsUpwardImportsInAFixture() {
    List<SourceFile> files = List.of(
        parse(
            "com/packvium/domain/Item.java",
            "package com.packvium.domain;\nimport com.packvium.algorithm.Solver;\nimport com.packvium.unit.Length;\n"),
        parse("com/packvium/algorithm/Solver.java", "package com.packvium.algorithm;\nimport com.packvium.domain.Item;\n"));

    assertEquals(List.of("com/packvium/domain/Item.java => com.packvium.algorithm"), violations(files));
  }

  @Test
  void flagsCommerceEdgesInBothDirectionsInAFixture() {
    List<SourceFile> files = List.of(
        parse(
            "com/packvium/commerce/Rate.java",
            "package com.packvium.commerce;\nimport com.packvium.domain.Item;\nimport com.packvium.unit.Length;\n"),
        parse("com/packvium/domain/Item.java", "package com.packvium.domain;\nimport com.packvium.commerce.Rate;\n"));

    assertEquals(
        List.of("com/packvium/commerce/Rate.java => com.packvium.domain", "com/packvium/domain/Item.java => com.packvium.commerce"),
        violations(files));
  }

  @Test
  void flagsAnUnplacedPackageInAFixture() {
    List<SourceFile> files = List.of(parse("com/packvium/newarea/File.java", "package com.packvium.newarea;\n"));

    assertEquals(
        List.of("com/packvium/newarea/File.java: package com.packvium.newarea is in no layer of LAYER_TABLE"),
        unplaced(files));
  }

  @Test
  void acceptsDownwardSameLayerAndApplicationImportsInAFixture() {
    List<SourceFile> files = List.of(
        parse(
            "com/packvium/algorithm/Solver.java",
            "package com.packvium.algorithm;\nimport com.packvium.domain.Item;\nimport com.packvium.validation.Check;\n"),
        parse("com/packvium/validation/Check.java", "package com.packvium.validation;\nimport com.packvium.algorithm.Solver;\n"),
        parse("com/packvium/serialization/Encode.java", "package com.packvium.serialization;\nimport com.packvium.Packer;\n"),
        parse("com/packvium/recommendations/Recommend.java", "package com.packvium.recommendations;\nimport com.packvium.commerce.Rate;\n"));

    assertEquals(List.of(), violations(files));
    assertEquals(List.of(), unplaced(files));
  }

  /** Returns "file => package" for each import that points against the direction, sorted. */
  private static List<String> violations(List<SourceFile> files) {
    List<String> found = new ArrayList<>();
    for (SourceFile file : files) {
      Layer from = layerOf(file.packageName());
      if (from == null) {
        continue;
      }
      for (String imported : file.imports()) {
        Layer to = layerOf(imported);
        if (to != null && !allowedEdge(from, to)) {
          found.add(file.relativePath() + " => " + imported);
        }
      }
    }
    found.sort(Comparator.naturalOrder());
    return found;
  }

  /** Returns one message per file whose package, or whose imported package, is in no layer. */
  private static List<String> unplaced(List<SourceFile> files) {
    List<String> problems = new ArrayList<>();
    for (SourceFile file : files) {
      if (layerOf(file.packageName()) == null) {
        problems.add(file.relativePath() + ": package " + file.packageName() + " is in no layer of LAYER_TABLE");
      }
      for (String imported : file.imports()) {
        if (layerOf(imported) == null) {
          problems.add(file.relativePath() + " => " + imported + ": imported package is in no layer of LAYER_TABLE");
        }
      }
    }
    problems.sort(Comparator.naturalOrder());
    return problems;
  }

  /**
   * A package may import its own layer or a lower one. Commerce is a second root: it imports only
   * Units, and only Application and Tooling may import it.
   */
  private static boolean allowedEdge(Layer from, Layer to) {
    if (from.rank() == RANK_COMMERCE) {
      return to.rank() == RANK_COMMERCE || to.rank() == RANK_UNITS;
    }
    if (to.rank() == RANK_COMMERCE) {
      return from.rank() >= RANK_APPLICATION;
    }
    return to.rank() <= from.rank();
  }

  private static Layer layerOf(String packageName) {
    Layer found = null;
    int longest = -1;
    for (Layer layer : LAYER_TABLE) {
      for (String listed : layer.packages()) {
        if (covers(listed, packageName) && listed.length() > longest) {
          found = layer;
          longest = listed.length();
        }
      }
    }
    return found;
  }

  /** The root package covers only itself; every other listed package also covers its subpackages. */
  private static boolean covers(String listed, String packageName) {
    if (listed.equals(ROOT_PACKAGE)) {
      return packageName.equals(ROOT_PACKAGE);
    }
    return packageName.equals(listed) || packageName.startsWith(listed + ".");
  }

  /**
   * Maps an imported name to its package: the leading lowercase segments. Strips a wildcard, and
   * stops at the first class name, so {@code com.packvium.Packer} is the root package.
   */
  private static String packageOf(String importedName) {
    String withoutWildcard = importedName.endsWith(".*") ? importedName.substring(0, importedName.length() - 2) : importedName;
    List<String> segments = new ArrayList<>();
    for (String segment : withoutWildcard.split("\\.")) {
      if (!Character.isLowerCase(segment.charAt(0))) {
        break;
      }
      segments.add(segment);
    }
    return String.join(".", segments);
  }

  private static SourceFile parse(String relativePath, String text) {
    Matcher packageMatcher = PACKAGE_PATTERN.matcher(text);
    if (!packageMatcher.find()) {
      throw new IllegalArgumentException(relativePath + " has no package declaration");
    }
    List<String> imports = new ArrayList<>();
    Matcher importMatcher = IMPORT_PATTERN.matcher(text);
    while (importMatcher.find()) {
      String packageName = packageOf(importMatcher.group(1));
      if (!imports.contains(packageName)) {
        imports.add(packageName);
      }
    }
    imports.sort(Comparator.naturalOrder());
    return new SourceFile(relativePath, packageMatcher.group(1), imports);
  }

  private static List<SourceFile> readSourceFiles() throws IOException {
    if (!Files.isDirectory(SOURCE_ROOT)) {
      throw new IllegalStateException(SOURCE_ROOT.toAbsolutePath() + " not found; run the test from packvium-java");
    }
    List<SourceFile> files = new ArrayList<>();
    try (Stream<Path> paths = Files.walk(SOURCE_ROOT)) {
      List<Path> javaFiles = paths.filter(path -> path.toString().endsWith(".java")).sorted().toList();
      for (Path path : javaFiles) {
        String relativePath = SOURCE_ROOT.relativize(path).toString().replace('\\', '/');
        files.add(parse(relativePath, Files.readString(path)));
      }
    }
    return files;
  }

  private record Layer(String name, int rank, List<String> packages) {}

  private record SourceFile(String relativePath, String packageName, List<String> imports) {}
}
