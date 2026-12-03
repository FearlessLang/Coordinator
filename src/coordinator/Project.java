package coordinator;

import fileSupport.LogFiles;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import coordinator.Coordinator.Packages;
import coordinator.Coordinator.ProjectState;
import core.E.Literal;
import core.OtherPackages;
import core.TName;
import realSourceOracle.RealSourceOracleWithZip;
import realSourceOracle.Since;
import realSourceOracle.SourceOracleWithAutoload;
import realSourceOracle.ZipEntry;
import realSourceOracle.ZipLocator;
import tools.Fs;
import tools.SourceOracle;
import tools.SourceOracle.Ref;
import userMessages.Report;
import userMessages.UserError;
import utils.Join;

/// The Project of the design FearlessProject: the files of a project folder at one moment, and what
/// the Coordinator keeps of them in `.fearless_out`.
final class Project{
  static final String startFile= "compile_start.txt";
  static final String resultFile= "last_compile_result.txt";
  static final String accepted= "Accepted ";
  static final String base= "base";
  private static final Pattern packageFolder= Pattern.compile("_[a-z][a-z0-9_]*");
  record Pkg(String name, int rank, List<Ref> files){}
  record Api(Map<TName,Literal> types, String inputsSnapshot, MainsInfo manifest){}
  /// One visible path of the project folder: a container is a folder or a zip file.
  record Seen(Path path, List<String> segments, boolean container){
    boolean inPackage(String pkg){ return segments.contains("_"+pkg); }
    boolean inAnyPackage(){ return segments.stream().anyMatch(s -> packageFolder.matcher(s).matches()); }
    boolean checked(){ return container || inAnyPackage(); }
    boolean after(long time){ return Fs.lastModified(path) > time; }
  }
  final Coordinator c;
  final Path folder;
  final Path out;
  final SourceOracle o;
  final List<Pkg> ownPackages;
  final Map<String,Map<String,String>> rankMap;
  final Map<String,Ref> rankFiles;
  private Project(Coordinator c, Path folder, SourceOracle o, List<Pkg> ownPackages, Map<String,Map<String,String>> rankMap, Map<String,Ref> rankFiles){
    this.c= c; this.folder= folder; out= folder.resolve(Coordinator.outDir); this.o= o;
    this.ownPackages= ownPackages; this.rankMap= rankMap; this.rankFiles= rankFiles;
  }
  static Project of(Coordinator c, Path folder, Since since){
    var o= c.sourceOracle(folder, since);
    var map= Helper.pkgMap(o);
    var ranks= map.values().stream().map(Helper::okPkgContent).toList();
    var rankMap= Helper.rankMap(o, ranks);
    var own= ranks.stream().map(r -> new Pkg(Helper.pkgName(r), Helper.rankNumber(r), map.get(Helper.pkgName(r))))
      .sorted(Comparator.comparingInt(Pkg::rank).thenComparing(Pkg::name)).toList();
    var rankFiles= ranks.stream().collect(Collectors.toUnmodifiableMap(Helper::pkgName, r -> r));
    return new Project(c, folder, o, own, rankMap, rankFiles);
  }
  static String file(String pkg, String extension){ return "_"+pkg+"."+extension; }
  static String name(Path folder){ return folder.getFileName().toString(); }
  List<Pkg> packages(){ return Stream.concat(Stream.of(new Pkg(base, 0, List.of())), ownPackages.stream()).toList(); }
  Path outFolder(String pkg){ return pkg.equals(base) ? c.baseCachePath().orElseThrow() : out; }
  Optional<Api> optApi(String pkg){ return api(outFolder(pkg).resolve(file(pkg, "info"))); }
  List<Pkg> lowerPackages(Pkg p){ return packages().stream().filter(q -> q.rank() < p.rank()).toList(); }
  /// What an info file records of the maps of its package: the packages of lower rank and the map directives.
  String maps(Pkg p){
    var lower= lowerPackages(p).stream().map(Pkg::name).sorted();
    var directives= rankMap.getOrDefault(p.name(), Map.of()).entrySet().stream().map(e -> e.getKey()+" "+e.getValue().split(" ")[0]).sorted();
    return Join.of(lower, "", "\n", "")+"\n---\n"+Join.of(directives, "", "\n", "", "");
  }
  private static Optional<Api> api(Path info){ return OutputHelper.read(info).map(s -> new LimitedJsonParser(s, info).api()); }
  private static List<Path> infoFiles(Path out){
    if (!Fs.exists(out)){ return List.of(); }
    try (var s= Fs.of(() -> Fs.list(out))){ return s.filter(f -> f.getFileName().toString().matches("_[a-z][a-z0-9_]*\\.info")).sorted().toList(); }
  }
  static MainsInfo manifest(Coordinator c, Path folder){
    var infos= Stream.concat(Stream.of(c.baseCachePath().orElseThrow().resolve(file(base, "info"))), infoFiles(folder.resolve(Coordinator.outDir)).stream());
    return MainsInfo.merge(infos.map(f -> api(f).orElseThrow().manifest()));
  }
  static List<Seen> visible(Path folder){
    var res= new ArrayList<Seen>();
    visible(folder, List.of(), res);
    return res;
  }
  /// A link is no visible path: the compile, not the list of the packages, gives the error of that link.
  private static void visible(Path p, List<String> segments, ArrayList<Seen> res){
    var directory= Fs.isDirectory(p);
    res.add(new Seen(p, segments, directory || p.getFileName().toString().endsWith(".zip")));
    if (!directory){ return; }
    try (var s= Fs.of(() -> Files.list(p))){
      s.filter(f -> !f.getFileName().toString().startsWith(".") && !Fs.isLink(f)).sorted().toList()
        .forEach(f -> visible(f, Stream.concat(segments.stream(), Stream.of(f.getFileName().toString())).toList(), res));
    }
  }
  static long time(Path folder, String name){ return Fs.lastModified(folder.resolve(Coordinator.outDir).resolve(name)); }
  static boolean noPathAfterStart(Path folder){
    var start= time(folder, startFile);
    return visible(folder).stream().filter(Seen::checked).noneMatch(s -> s.after(start));
  }
  static ProjectState state(Path folder, String kind){
    if (time(folder, startFile) < 0){ return ProjectState.notCompiled; }
    if (!noPathAfterStart(folder)){ return ProjectState.changed; }
    if (time(folder, resultFile) <= time(folder, startFile)){ return ProjectState.compileNotEnded; }
    var result= OutputHelper.read(folder.resolve(Coordinator.outDir).resolve(resultFile)).orElseThrow();
    if (!result.startsWith(accepted)){ return ProjectState.notAccepted; }
    return result.equals(accepted+kind) ? ProjectState.upToDate : ProjectState.kindChanged;
  }
  static boolean upToDate(Path out, String pkg, List<Seen> seen){
    var jar= Fs.lastModified(out.resolve(file(pkg, "jar")));
    if (jar < 0 || Fs.exists(out.resolve(file(pkg, "unfinished"))) || !Fs.exists(out.resolve(file(pkg, "info")))){ return false; }
    return seen.stream().filter(s -> s.inPackage(pkg) || (s.container() && !s.inAnyPackage())).noneMatch(s -> s.after(jar));
  }
  /// A zip file that the compile refuses holds no file of the project: the compile, not the list of the packages, gives the error of that zip file.
  private static Stream<String> fearPaths(Path folder, Seen s){
    if (Fs.isDirectory(s.path())){ return Stream.of(); }
    if (!s.container()){ return Stream.of(Join.of(s.segments(), "", "/", "")); }
    try{ return ZipEntry.allEntryPaths(folder, folder.relativize(s.path()), Since.anyTime).stream().map(ZipEntry::fearPath); }
    catch (UserError _){ return Stream.of(); }
  }
  static Packages packages(Path folder, String kind){
    var seen= visible(folder);
    var out= folder.resolve(Coordinator.outDir);
    var folders= seen.stream().flatMap(s -> fearPaths(folder, s)).flatMap(p -> Stream.of(p.substring(0, p.lastIndexOf('/')+1).split("/")));
    var names= folders.filter(s -> packageFolder.matcher(s).matches()).map(s -> s.substring(1));
    var byUpToDate= names.distinct().sorted().collect(Collectors.partitioningBy(p -> upToDate(out, p, seen)));
    return new Packages(state(folder, kind), byUpToDate.get(true), byUpToDate.get(false));
  }
  private List<Path> otherFiles(){
    var kept= Stream.concat(Stream.of(startFile, resultFile),
      ownPackages.stream().flatMap(p -> Stream.of("info", "jar", "html", "txt", "unfinished").map(x -> file(p.name(), x)))).toList();
    try (var s= Fs.of(() -> Fs.list(out))){ return s.filter(f -> !kept.contains(f.getFileName().toString())).sorted().toList(); }
  }
  private static void waitClockAfter(Path out, long time){
    var probe= out.resolve(UUID.randomUUID()+".tmp");
    Fs.writeUtf8(probe, "", time);
    Fs.ofV(() -> Fs.delete(probe));
  }
  static void compile(Coordinator c, Path folder, Path stdLibBase, String kind){
    if (state(folder, kind) == ProjectState.upToDate){ return; }
    var out= folder.resolve(Coordinator.outDir);
    Fs.ensureDir(folder.resolve(LogFiles.runDir).resolve("logs"));
    replace(out.resolve(startFile), "\n");
    var start= Fs.lastModified(out.resolve(startFile));
    waitClockAfter(out, start);
    if (!noPathAfterStart(folder)){ throw Report.pathTimeInTheFuture(name(folder)); }
    var since= new Since(start, name(folder));
    if (kind.equals("code")){ of(c, folder, since).compileCode(stdLibBase); }
    else { c.sourceOracle(folder, since); }
    replace(out.resolve(resultFile), accepted+kind);
  }
  private void compileCode(Path stdLibBase){
    otherFiles().forEach(Fs::rmTree);
    var stLib= RealSourceOracleWithZip.stdLib(stdLibBase);
    var seen= visible(folder);
    for (var p : ownPackages){ if (!upToDate(out, p.name(), seen) || !optApi(p.name()).orElseThrow().inputsSnapshot().equals(maps(p))){ compilePackage(p, stLib, stdLibBase); } }
  }
  private OtherPackages other(Pkg p){
    var lower= lowerPackages(p);
    var res= OtherPackages.start(rankMap, rankFiles, optApi(base).orElseThrow().types(), 0);
    for (var q : lower){ if (!q.name().equals(base)){ res = res.mergeWith(optApi(q.name()).orElseThrow().types(), 0); } }
    return res;
  }
  private void compilePackage(Pkg p, SourceOracle stLib, Path stdLibBase){
    var unfinished= out.resolve(file(p.name(), "unfinished"));
    replace(unfinished, "\n");
    var previous= optApi(p.name()).map(Api::manifest);
    Stream.concat(Stream.of(p), ownPackages.stream().filter(q -> q.rank() > p.rank())).forEach(q -> Fs.ofV(() -> Fs.deleteIfExists(out.resolve(file(q.name(), "jar")))));
    var other= other(p);
    var vres= other.virtualizationMap().getOrDefault(p.name(), Map.of());
    var rich= SourceOracleWithAutoload.of(o, "_"+p.name(), c.names(p.name(), p.files(), o, other, vres));
    var capabilities= new CapabilityEnvironment(rich.autoloadedAssets());
    var writes= new ArrayList<Runnable>();
    var core= c.frontend(p.name(), rich.sources(p.files()), rich.oracle(), other, vres, capabilities, writes::add);
    var manifest= MainsInfo.of(core, o, stLib);
    manifest.mains().forEach((main, m) -> m.icons().forEach(icon -> checkIcon(main, m, icon, stdLibBase)));
    replace(out.resolve(file(p.name(), "info")), OutputHelper.apiJson(core, maps(p), previous.map(manifest::carryChosen).orElse(manifest)));
    writes.forEach(Runnable::run);
    c.backend(p.name(), core, rich.oracle(), other, capabilities);
    waitClockAfter(out, Fs.lastModified(out.resolve(file(p.name(), "jar"))));
    if (!noPathAfterStart(folder)){ throw Report.filesUpdated(name(folder)); }
    Fs.ofV(() -> Fs.delete(unfinished));
  }
  /// Gives an extension to each unchosen claim of the info files of the project: an extension that is not in taken, and that no other claim gets.
  static void chooseExtensions(Path folder, Set<String> taken){
    var used= new HashSet<>(taken);
    for (var info : infoFiles(folder.resolve(Coordinator.outDir))){
      var manifest= api(info).orElseThrow().manifest();
      var chosen= manifest.withExtensions((main, shortcut, claim) -> claim.extension().isEmpty() ? free(name(folder), main, shortcut, claim, used) : claim.extension());
      if (!chosen.equals(manifest)){ replace(info, OutputHelper.withManifest(OutputHelper.read(info).orElseThrow(), chosen)); }
    }
  }
  private static String free(String projectName, String main, boolean shortcut, MainsInfo.Claim claim, Set<String> used){
    var prefix= shortcut ? "fapp" : "ffile";
    var firstNumber= Math.floorMod((projectName+"::"+main+"::"+claim.icon()).hashCode(), 1000);
    return IntStream.range(0, 1000).mapToObj(i -> prefix+String.format(Locale.ROOT, "%03d", (firstNumber+i)%1000)).filter(used::add).findFirst()
      .orElseThrow(() -> Report.noFreeExtension(main, shortcut, claim.icon()));
  }
  private static final byte[] pngHead= {(byte)0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'};
  /// the error of a refused icon names the kind and the claim of the icon as the source writes the claim
  private static UserError refused(String main, MainsInfo.Main m, MainsInfo.Claim icon, String problem){
    var shortcut= m.shortcuts().stream().filter(c -> c.icon().equals(icon.icon())).findFirst().map(c -> Report.iconRefused(main, "Shortcut", c, problem));
    var openWith= m.openWiths().stream().filter(c -> c.icon().equals(icon.icon())).findFirst().map(c -> Report.iconRefused(main, "OpenWith", c, problem));
    return shortcut.or(() -> openWith).orElseThrow();
  }
  static byte[] iconBytes(Path folder, Path stdLibBase, MainsInfo.Claim icon, Since since){
    var inProject= !icon.icon().startsWith(base+".");
    var file= (inProject ? folder : stdLibBase).resolve(icon.diskPath());
    var steps= icon.zipSteps().isEmpty() ? List.<String>of() : List.of(icon.zipSteps().split(";"));
    return (inProject ? since : Since.anyTime).read(file, () -> icon.zipEntry().isEmpty() ? Fs.of(() -> Fs.readAllBytes(file)) : ZipLocator.entryBytes(file, steps, icon.zipEntry()));
  }
  private void checkIcon(String main, MainsInfo.Main m, MainsInfo.Claim icon, Path stdLibBase){
    var bytes= iconBytes(folder, stdLibBase, icon, new Since(time(folder, startFile), name(folder)));
    if (bytes.length < 24 || !Arrays.equals(bytes, 0, 16, pngHead, 0, 16)){ throw refused(main, m, icon, "is not a PNG image"); }
    var w= ByteBuffer.wrap(bytes).getInt(16);
    var h= ByteBuffer.wrap(bytes).getInt(20);
    if (w != h || w < 64 || w > 1024){ throw refused(main, m, icon, "is "+w+"x"+h+" pixels"); }
    if (!decodes(bytes)){ throw refused(main, m, icon, "is not a PNG image"); }
  }
  private static boolean decodes(byte[] bytes){
    try{ return ImageIO.read(new ByteArrayInputStream(bytes)) != null; }
    catch (IOException e){ return false; }
  }
  static void replace(Path file, String text){ replace(file, text.getBytes(StandardCharsets.UTF_8)); }
  static void replace(Path file, byte[] bytes){
    Fs.ensureDir(file.getParent());
    var tmp= file.resolveSibling(UUID.randomUUID()+".tmp");
    Fs.ofV(() -> Fs.write(tmp, bytes));
    Fs.ofV(() -> Fs.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
  }
}
