package zip.trev.llc.protovalidatejavalite.android;

import com.android.tools.r8.ArchiveProgramResourceProvider;
import com.android.tools.r8.CompilationFailedException;
import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.Diagnostic;
import com.android.tools.r8.DiagnosticsHandler;
import com.android.tools.r8.JdkClassFileProvider;
import com.android.tools.r8.OutputMode;
import com.android.tools.r8.R8;
import com.android.tools.r8.R8Command;
import com.android.tools.r8.origin.ArchiveEntryOrigin;
import com.android.tools.r8.origin.Origin;
import com.android.tools.r8.origin.PathOrigin;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.codehaus.mojo.animal_sniffer.SignatureChecker;
import org.codehaus.mojo.animal_sniffer.logging.PrintWriterLogger;

/**
 * The tools that the android project checks the runtime with, as an Android app's build would treat it:
 *
 * <ul>
 *   <li>{@code api <signature> <jar>... --dependencies <jar>... --unchecked <prefix>...} checks that the jars
 *       only use the Android APIs of an animal-sniffer signature, apart from the dependencies' references to
 *       {@code sun.misc}, which Guava and protobuf-javalite only make when it is there, their members marked
 *       with their own {@code IgnoreJRERequirement} annotations, and their classes whose paths start with an
 *       unchecked prefix.
 *   <li>{@code dex <min-api> <output-dir> <jar>...} dexes each jar with D8, as an app's build does, in
 *       release mode, with the other jars as its classpath.
 *   <li>{@code r8 <classfile|dex> <min-api> <main-class> <output> <jar>...} shrinks the jars with R8, keeping
 *       {@code main-class}'s main method, and applying the shrinker rules that the jars hold in
 *       {@code META-INF}, as an app's build does. For class files, D8 first desugars the jars for the API
 *       level, as R8 does for dex.
 *   <li>{@code report <output> <runtime-jar> <dex-dir> <app-dex> <baseline-dex> <jar>...} writes a report of
 *       the sizes of the runtime, its dependencies, and what they add to an app.
 * </ul>
 *
 * <p>D8 and R8 fail on any warning, and get the JDK running them as their library: the build has no
 * {@code android.jar}, so the API check is what checks the Android APIs.
 */
public final class Tools {
  private Tools() {}

  public static void main(String[] args) throws Exception {
    List<String> rest = Arrays.asList(args).subList(1, args.length);
    switch (args[0]) {
      case "api":
        api(rest);
        break;
      case "dex":
        dex(rest);
        break;
      case "r8":
        r8(rest);
        break;
      case "report":
        report(rest);
        break;
      default:
        throw new IllegalArgumentException("unknown command: " + args[0]);
    }
  }

  private static void api(List<String> args) throws IOException {
    Path signature = Path.of(args.get(0));
    int split = args.indexOf("--dependencies");
    int uncheckedSplit = args.indexOf("--unchecked");
    List<Path> own = paths(args.subList(1, split));
    List<Path> dependencies = paths(args.subList(split + 1, uncheckedSplit));
    List<String> unchecked = args.subList(uncheckedSplit + 1, args.size());
    List<Path> all = new ArrayList<>(own);
    all.addAll(dependencies);

    // The classes of every jar are there, so references to them are not API references.
    Set<String> classes = new HashSet<>();
    Set<String> annotations = new HashSet<>();
    for (Path jar : all) {
      for (String name : classNames(jar)) {
        classes.add(name);
        if (name.endsWith(".IgnoreJRERequirement")) annotations.add(name);
      }
    }

    boolean broken = check(signature, own, classes, Collections.emptySet());
    Set<String> dependencyClasses = new HashSet<>(classes);
    dependencyClasses.add("sun.misc.*");
    Path filtered = Files.createTempDirectory("api");
    List<Path> checked = new ArrayList<>();
    for (Path jar : dependencies) checked.add(without(jar, unchecked, filtered));
    broken |= check(signature, checked, dependencyClasses, annotations);
    if (broken) {
      throw new IllegalStateException("the runtime or its dependencies use APIs that " + signature.getFileName() + " doesn't have");
    }
  }

  /** {@code jar}, or a copy of it in {@code dir} without the entries that start with one of {@code prefixes}. */
  private static Path without(Path jar, List<String> prefixes, Path dir) throws IOException {
    Path copy = dir.resolve(jar.getFileName());
    boolean skipped = false;
    try (ZipFile zip = new ZipFile(jar.toFile());
        ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(copy))) {
      for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
        ZipEntry entry = entries.nextElement();
        if (prefixes.stream().anyMatch(entry.getName()::startsWith)) {
          skipped = true;
          continue;
        }
        out.putNextEntry(new ZipEntry(entry.getName()));
        try (InputStream in = zip.getInputStream(entry)) {
          in.transferTo(out);
        }
        out.closeEntry();
      }
    }
    return skipped ? copy : jar;
  }

  private static boolean check(Path signature, List<Path> jars, Set<String> ignored, Set<String> annotations)
      throws IOException {
    SignatureChecker checker;
    try (InputStream in = Files.newInputStream(signature)) {
      checker = new SignatureChecker(in, ignored, new PrintWriterLogger(System.out));
    }
    checker.setSourcePath(new ArrayList<>());
    if (!annotations.isEmpty()) {
      Set<String> types = new HashSet<>(annotations);
      types.add(SignatureChecker.ANNOTATION_FQN);
      types.add(SignatureChecker.PREVIOUS_ANNOTATION_FQN);
      checker.setAnnotationTypes(types);
    }
    for (Path jar : jars) checker.process(jar.toFile());
    return checker.isSignatureBroken();
  }

  private static void dex(List<String> args) throws IOException, CompilationFailedException {
    int minApi = Integer.parseInt(args.get(0));
    Path output = Path.of(args.get(1));
    List<Path> jars = paths(args.subList(2, args.size()));
    Files.createDirectories(output);
    Diagnostics diagnostics = new Diagnostics();
    for (Path jar : jars) {
      List<Path> classpath = new ArrayList<>(jars);
      classpath.remove(jar);
      D8.run(
          D8Command.builder(diagnostics)
              .addProgramFiles(jar)
              .addClasspathFiles(classpath)
              .addLibraryResourceProvider(JdkClassFileProvider.fromSystemJdk())
              .setMinApiLevel(minApi)
              .setMode(CompilationMode.RELEASE)
              .setOutput(output.resolve(dexName(jar)), OutputMode.DexIndexed)
              .build());
    }
    diagnostics.check();
  }

  private static void r8(List<String> args) throws IOException, CompilationFailedException {
    boolean dex = args.get(0).equals("dex");
    int minApi = Integer.parseInt(args.get(1));
    String mainClass = args.get(2);
    Path output = Path.of(args.get(3));
    List<Path> jars = paths(args.subList(4, args.size()));
    Files.createDirectories(output.getParent());
    Diagnostics diagnostics = new Diagnostics();
    R8Command.Builder command =
        R8Command.builder(diagnostics)
            .addLibraryResourceProvider(JdkClassFileProvider.fromSystemJdk())
            .addProguardConfiguration(
                List.of("-keep class " + mainClass + " { public static void main(java.lang.String[]); }"), Origin.unknown())
            .setMode(CompilationMode.RELEASE)
            .setProguardMapOutputPath(Path.of(output + ".map"))
            .setOutput(output, dex ? OutputMode.DexIndexed : OutputMode.ClassFile);
    if (dex) {
      command.setMinApiLevel(minApi);
      for (Path jar : jars) command.addProgramResourceProvider(classes(jar));
    } else {
      // R8 doesn't desugar class files, and its class files can then break invokedynamic lambdas, so D8
      // desugars them first, as R8 does when it writes dex.
      Path desugared = Files.createTempDirectory("desugared").resolve("classes.jar");
      D8Command.Builder desugar =
          D8Command.builder(diagnostics)
              .addLibraryResourceProvider(JdkClassFileProvider.fromSystemJdk())
              .setMinApiLevel(minApi)
              .setMode(CompilationMode.RELEASE)
              .setOutput(desugared, OutputMode.ClassFile);
      for (Path jar : jars) desugar.addProgramResourceProvider(classes(jar));
      D8.run(desugar.build());
      command.addProgramFiles(desugared);
    }
    for (Path jar : jars) {
      for (Map.Entry<String, List<String>> rules : embeddedRules(jar).entrySet()) {
        command.addProguardConfiguration(rules.getValue(), new ArchiveEntryOrigin(rules.getKey(), new PathOrigin(jar)));
      }
    }
    R8.run(command.build());
    diagnostics.check();
  }

  /** The classes of {@code jar}: an app's build gives R8 its other files apart. */
  private static ArchiveProgramResourceProvider classes(Path jar) {
    return ArchiveProgramResourceProvider.fromArchive(jar, ArchiveProgramResourceProvider::includeClassFileEntries);
  }

  /**
   * The shrinker rules that {@code jar} holds for R8, as the Android Gradle plugin finds them: those in
   * {@code META-INF/com.android.tools/r8*}, or else those in {@code META-INF/proguard}.
   */
  private static Map<String, List<String>> embeddedRules(Path jar) throws IOException {
    Map<String, List<String>> r8 = new LinkedHashMap<>();
    Map<String, List<String>> proguard = new LinkedHashMap<>();
    try (ZipFile zip = new ZipFile(jar.toFile())) {
      for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
        ZipEntry entry = entries.nextElement();
        String name = entry.getName();
        if (entry.isDirectory()) continue;
        Map<String, List<String>> into =
            name.startsWith("META-INF/com.android.tools/r8") ? r8 : name.startsWith("META-INF/proguard/") ? proguard : null;
        if (into == null) continue;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(zip.getInputStream(entry), StandardCharsets.UTF_8))) {
          into.put(name, reader.lines().collect(Collectors.toList()));
        }
      }
    }
    return r8.isEmpty() ? proguard : r8;
  }

  private static void report(List<String> args) throws IOException {
    Path output = Path.of(args.get(0));
    Path runtimeJar = Path.of(args.get(1));
    Path dexDir = Path.of(args.get(2));
    Path appDex = Path.of(args.get(3));
    Path baselineDex = Path.of(args.get(4));
    List<Path> jars = new ArrayList<>();
    jars.add(runtimeJar);
    jars.addAll(paths(args.subList(5, args.size())));

    StringBuilder report = new StringBuilder();
    report.append("# runtime size\n\n");
    report.append("| artifact | jar | dex |\n| --- | ---: | ---: |\n");
    long jarTotal = 0;
    long dexTotal = 0;
    for (Path jar : jars) {
      long jarSize = Files.size(jar);
      long dexSize = dexSize(dexDir.resolve(dexName(jar)));
      jarTotal += jarSize;
      dexTotal += dexSize;
      report.append(String.format("| %s | %s | %s |%n", jar.getFileName().toString().replaceFirst("\\.jar$", ""), kib(jarSize), kib(dexSize)));
    }
    report.append(String.format("| **total** | **%s** | **%s** |%n%n", kib(jarTotal), kib(dexTotal)));
    long app = dexSize(appDex);
    long baseline = dexSize(baselineDex);
    report.append(
        String.format(
            "The dex is D8's, in release mode. An app that validates a message type with Validator, shrunk by R8, is"
                + " %s of dex, and %s without the validation, so the runtime adds %s to it.%n",
            kib(app), kib(baseline), kib(app - baseline)));
    Files.createDirectories(output.getParent());
    Files.writeString(output, report);
    System.out.print(report);
  }

  /** The uncompressed size of the dex files in the archive {@code dex}. */
  private static long dexSize(Path dex) throws IOException {
    long size = 0;
    try (ZipFile zip = new ZipFile(dex.toFile())) {
      for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
        ZipEntry entry = entries.nextElement();
        if (entry.getName().endsWith(".dex")) size += entry.getSize();
      }
    }
    return size;
  }

  private static String kib(long bytes) {
    return String.format("%,.1f KiB", bytes / 1024.0);
  }

  private static String dexName(Path jar) {
    return jar.getFileName().toString().replaceFirst("\\.jar$", "") + ".dex.zip";
  }

  private static List<String> classNames(Path jar) throws IOException {
    List<String> names = new ArrayList<>();
    try (ZipFile zip = new ZipFile(jar.toFile())) {
      for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements(); ) {
        String name = entries.nextElement().getName();
        if (name.endsWith(".class") && !name.startsWith("META-INF/")) {
          names.add(name.substring(0, name.length() - ".class".length()).replace('/', '.'));
        }
      }
    }
    return names;
  }

  private static List<Path> paths(List<String> args) {
    return args.stream().map(Path::of).collect(Collectors.toList());
  }

  /** Prints D8's and R8's diagnostics, and fails the build on warnings as well as errors. */
  private static final class Diagnostics implements DiagnosticsHandler {
    private int failures;

    @Override
    public void error(Diagnostic diagnostic) {
      failures++;
      DiagnosticsHandler.printDiagnosticToStream(diagnostic, "Error", System.err);
    }

    @Override
    public void warning(Diagnostic diagnostic) {
      failures++;
      DiagnosticsHandler.printDiagnosticToStream(diagnostic, "Warning", System.err);
    }

    @Override
    public void info(Diagnostic diagnostic) {
      // Such as that a dependency's rule matches nothing.
    }

    void check() {
      if (failures > 0) throw new IllegalStateException(failures + " errors and warnings");
    }
  }
}
