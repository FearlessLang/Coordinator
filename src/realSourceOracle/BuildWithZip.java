package realSourceOracle;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.UncheckedIOException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

import tools.Fs;
import tools.SourceOracle;
import tools.SourceOracle.Ref;
import tools.SourceOracle.RefParent;
import userMessages.Report;
import userMessages.UserError;

public final class BuildWithZip{
  public static boolean isInvisible(RefParent r){
    return AutoloadHandler.components(r.fearPath()).stream().anyMatch(s -> s.startsWith("."));
  }
  public static Optional<Path> zippedProject(Path folder){
    List<Path> visible;
    try (var s= Fs.of(() -> Files.list(folder))){ visible = s.filter(p -> !p.getFileName().toString().startsWith(".")).toList(); }
    if (visible.size() != 1){ return Optional.empty(); }
    var only= visible.getFirst();
    var isZip= only.getFileName().toString().endsWith(".zip") && Files.isRegularFile(only, LinkOption.NOFOLLOW_LINKS);
    return isZip ? Optional.of(only) : Optional.empty();
  }
  private final Path root;
  private final Since since;
  private final ArrayList<Ref> visibleFiles= new ArrayList<>();
  private final LinkedHashMap<RefParent,LinkedHashSet<RefParent>> visKidsByDir= new LinkedHashMap<>();
  private final LinkedHashMap<RefParent,LinkedHashSet<RefParent>> dotKidsByDir= new LinkedHashMap<>();
  BuildWithZip(Path root, Since since){
    this.root= root.toAbsolutePath().normalize();
    this.since= since;
  }
  List<Ref> build(){
    reqTime(root, Path.of(""));
    try{ reqNoEmptyDirs(); }
    catch (UncheckedIOException e){
      if (e.getCause() instanceof FileSystemException f && f.getFile().endsWith(".")){ checkFolderName(Path.of(f.getFile())); }
      throw e;
    }
    var zip= zippedProject(root);
    Fs.walkV(root, s -> s
      .filter(p -> !p.equals(root) && !zip.equals(Optional.of(p)))
      .filter(p -> !Fs.isDirectory(p))
      .forEach(this::collectFile)
    );
    checkKids();
    zip.ifPresent(this::collectZippedProject);
    return visibleFiles.stream().sorted(Comparator.comparing(Ref::fearPath)).toList();
  }
  private void collectZippedProject(Path zip){
    visKidsByDir.clear();
    dotKidsByDir.clear();
    reqTime(zip, root.relativize(zip));
    collectBodyDiskZip(root.relativize(zip));
    checkKids();
  }
  private void checkKids(){
    visKidsByDir.forEach((_,kids) -> {
      kids.forEach(BuildWithZip::checkIndividualVisibleSegment);
      checkCollectiveVisible(kids);
    });
    dotKidsByDir.forEach((_,kids) -> {
      kids.forEach(BuildWithZip::checkIndividualInvisibleSegment);
      checkCollectiveInvisible(kids);
    });
  }
  private void collectFile(Path abs){
    var rel= root.relativize(abs);
    var pe= new PathEntry(root, rel, since);
    var invisible= isInvisible(pe);
    if (invisible){ hiddenProblem(rel.getFileName().toString()).ifPresent(f -> { throw f.apply(pe); }); }
    if (!Fs.isRegularFile(abs)){ throw invisible
      ? Report.invisibleOnlyRegularFilesAndDirs(abs)
      : Report.onlyRegularFilesAndDirs(abs);
    }
    if (!invisible){ reqTime(abs, rel); }
    if (!invisible && rel.getFileName().toString().endsWith(".zip")){ checkTooLong(pe); reqNoSiblingForZipName(rel); collectBodyDiskZip(rel); return; }
    addKids(pe);
    if (!invisible){ visibleFiles.add(pe); }
  }
  private void reqNoSiblingForZipName(Path rel){
    var siblingRel= Path.of(AutoloadHandler.dropExt(rel.toString()));
    var sibling= root.resolve(siblingRel);
    if (!Fs.exists(sibling)){ return; }
    throw Report.zipNameClashes(new PathEntry(root, rel), new PathEntry(root, siblingRel), Fs.isDirectory(sibling) ? "folder" : "plain file");
  }
  private void reqNoEmptyDirs(){
    var dirs= new LinkedHashSet<Path>();
    var nonEmpty= new LinkedHashSet<Path>();
    dirs.add(Path.of(""));
    Fs.walkV(root, s -> s.filter(p -> !p.equals(root)).forEach(abs -> {
      var rel= root.relativize(abs);
      if (Files.isSymbolicLink(abs)){ throw Fs.onSymbolicLink.apply(abs); }
      nonEmpty.add(rel.resolveSibling(""));
      if (!Fs.isDirectory(abs)){ return; }
      dirs.add(rel);
      if (!isInvisible(new PathEntry(root, rel))){ reqTime(abs, rel); }
    }));
    dirs.removeAll(nonEmpty);
    for (var d : dirs){
      if (!isInvisible(new PathEntry(root, d.resolveSibling("")))){ throw Report.emptyDirectory(d); }
      addKids(new PathEntry(root, d, since));
    }
  }
  /// On Windows, Java enters the folder "a" at the path "a.": when there is no folder "a", a walk ends with an error.
  private void checkFolderName(Path folder){
    var kid= new PathEntry(root, root.relativize(folder).resolve("in")).parent();
    if (isInvisible(kid)){ checkIndividualInvisibleSegment(kid); }
    checkIndividualVisibleSegment(kid);
  }
  private static void reqTime(Path abs, Path rel){
    var t= Fs.lastModified(abs);
    var now= System.currentTimeMillis();
    if (t > now+futureTolerance){ throw Report.dateInTheFuture(rel, Fs.isDirectory(abs), t, now); }
  }
  private void collectBodyDiskZip(Path rel){
    for (var e : since.read(root.resolve(rel), () -> ZipEntry.allEntryPaths(root, rel, since))){
      if (e.expanded()){ checkTooLong(e); continue; }
      addKids(e);
      if (!isInvisible(e)){ visibleFiles.add(e); }
    }
  }
  private void addKids(RefParent leaf){
    for (var p= leaf; p.parent() != p; p = p.parent()){
      var m= isInvisible(p.parent()) ? dotKidsByDir : visKidsByDir;
      m.computeIfAbsent(p.parent(), _ -> new LinkedHashSet<>()).add(p);
    }
  }
  static final long futureTolerance= 5_000;
  static void checkTooLong(RefParent kid){
    var limit= isInvisible(kid) ? 250 : 200;
    if (len(kid.fearPath().substring(SourceOracle.root.length())) > limit){ throw Report.pathTooLong(kid, limit); }
  }
  static int len(String path){ return Fs.isWindows() ? path.length() : path.getBytes(UTF_8).length; }
  public static String foldKey(String name){
    return name.chars().map(c -> 'A'<=c && c<='Z' ? c+('a'-'A') : c).collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString();
  }
  public static void checkIndividualVisibleSegment(RefParent kid){
    checkTooLong(kid);
    var name= Fs.fileNameWithExtension(kid.fearPath());
    var d0= name.indexOf('.');
    if (d0 == 0){ checkIndividualInvisibleSegment(kid); return; }
    var split= d0>0 && kid instanceof Ref;
    checkVisibleAtom(kid, split ? name.substring(0, d0) : name);
    if (split){ checkExt(kid, name.substring(d0 + 1)); return; }
    if (kid instanceof Ref){ throw Report.needsExtension(kid); }
  }
  private static void checkVisibleAtom(RefParent kid, String atom){
    var c0= atom.charAt(0);
    if (c0!='_' && !('a'<=c0 && c0<='z')){ throw Report.visibleMustStartWithLetterOrUnderscore(kid); }
    atom.chars().skip(1).filter(c -> c!='_' && !Fs.isExtSegChar((char)c)).findFirst().ifPresent(c -> { throw Report.visibleInvalidChar(kid, (char)c); });
    if (atom.length() > 191){ throw Report.visibleNameTooLong(kid); }
    if (Fs.winReserved.contains(atom)){ throw Report.windowsReservedName(kid); }
  }
  private static void checkExt(RefParent kid, String tail){
    if (tail.isEmpty()){ throw Report.missingExtension(kid); }
    if (Report.allowedMultiDotExts.contains(tail)){ return; }
    if (tail.indexOf('.') >= 0){ throw Report.multiDotExtNotAllowed(kid); }
    if (tail.length() > Fs.maxExtSeg){ throw Report.extLenMustBe1To16(kid); }
    tail.chars().filter(c -> !Fs.isExtSegChar((char)c)).findFirst().ifPresent(c -> { throw Report.extInvalidChar(kid, (char)c); });
  }
  private static final String winBadChars= "<>:\"/\\|?*";
  private static void checkIndividualInvisibleSegment(RefParent kid){
    assert isInvisible(kid);
    checkTooLong(kid);
    hiddenProblem(Fs.fileNameWithExtension(kid.fearPath())).ifPresent(f -> { throw f.apply(kid); });
  }
  static Optional<Function<RefParent,UserError>> hiddenProblem(String name){
    if (name.endsWith(".") || name.endsWith(" ")){ return Optional.of(k -> Report.invisibleNoTrailingDotOrSpace(k, name)); }
    for (int cp : name.codePoints().toArray()){
      if (cp<32 || cp>126){ return Optional.of(k -> Report.invisibleOnlyAscii(k, cp, name)); }
      if (winBadChars.indexOf(cp) >= 0){ return Optional.of(k -> Report.invisibleNoWindowsBadChars(k, (char)cp, name)); }
    }
    if (reserved(name)){ return Optional.of(k -> Report.invisibleWindowsReservedDeviceName(k, base(name), name)); }
    return Optional.empty();
  }
  static boolean reserved(String name){ return Fs.winReserved.contains(base(name)) || moreReserved.matcher(base(name)).matches(); }
  private static String base(String name){
    var d= name.indexOf('.');
    return foldKey((d<0 ? name : name.substring(0, d)).replaceAll(" +$", ""));
  }
  private static final Pattern moreReserved= Pattern.compile("conin\\$|conout\\$");
  private static void checkCollectiveInvisible(Collection<RefParent> kids){
    var seenKeyToName= new HashMap<String,String>();
    for (var kid : kids){ checkCollectiveInvisibleFocusOn(seenKeyToName, kid); }
  }
  private static void checkCollectiveInvisibleFocusOn(HashMap<String,String> seenKeyToName, RefParent kid){
    var name= Fs.fileNameWithExtension(kid.fearPath());
    var prev= seenKeyToName.putIfAbsent(foldKey(name), name);
    if (prev != null){ throw Report.invisibleSiblingNamesCollide(kid, prev, name); }
  }
  private static void checkCollectiveVisible(Set<RefParent> kids){
    checkCollectiveInvisible(kids.stream().filter(kid -> Fs.fileNameWithExtension(kid.fearPath()).startsWith(".")).toList());
  }
}
