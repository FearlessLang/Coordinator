package realSourceOracle;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import tools.Fs;
import tools.SourceOracle;
import userMessages.Report;
import utils.Join;
import utils.Pop;
import utils.Push;

//A segment is the 'folder like' single unit
//zips is the full path to the next nested zip.
//example: Zips: a/b/foo.zip;  c/d.zip;  k.txt //all the ones in the middle must have .zip at the end
//     segments: a;b;foo;c;d;k.txt  //for the same example
//     The last keeps the extension, even it is .zip

//Here Both PathEntry and ZipEntry can be used as Ref for a RealSourceOracleWithZip implements SourceOracle
public record ZipEntry(Path root, Path local, List<String> prefix, List<String> segments, List<String> zips, String lastZips, Since since) implements SourceOracle.Ref{
  @Override public String fearPath(){ return Join.of(Push.of(prefix, segments), SourceOracle.root, "/", ""); }
  @Override public byte[] loadBytes(){ return since.read(root.resolve(local), () -> ZipLocator.entryBytes(root.resolve(local), zips, lastZips)); }
  @Override public long lastModified(){ return Fs.lastModified(root.resolve(local)); }
  @Override public RuntimeException notUtf8(long line, int offset){ return Report.notUtf8(this, line, offset); }
  @Override public String toString(){ return fearPath(); }
  public boolean inLibrary(){ return !prefix.isEmpty() || !zips.isEmpty(); }
  boolean expanded(){ return lastZips.endsWith(".zip") && !BuildWithZip.isInvisible(this); }
  static final int maxZipNesting= 64;
  public static List<ZipEntry> allEntryPaths(Path root, Path local, Since since){
    assert root.isAbsolute() && !local.isAbsolute();
    var res= new ArrayList<ZipEntry>();
    var prefix= ZipLocator.zippedProject(root).isPresent() ? List.<String>of() : dropZipExt(PathEntry.localSegments(local));
    reqCollect(root.resolve(local), root, local, prefix, List.of(), since, res);
    reqNoFileUsedAsDirectory(res);
    reqNoFolderForNestedZipName(res);
    return List.copyOf(res);
  }
  private static void reqCollect(Path diskZip, Path root, Path local, List<String> prefix, List<String> steps, Since since, ArrayList<ZipEntry> res){
    if (steps.size() > maxZipNesting){ throw Report.zipNestingTooDeep(diskZip, steps); }
    for (var name : ZipLocator.entryNames(diskZip, steps)){
      var e= new ZipEntry(root, local, prefix, zipsToSegments(steps, name), steps, name, since);
      if (Stream.of(name.split("/")).anyMatch(s -> s.startsWith("."))){ throw Report.zipProtectedEntryName(diskZip, steps, name); }
      res.add(e);
      if (e.expanded()){ reqCollect(diskZip, root, local, prefix, Push.of(steps, name), since, res); }
    }
  }
  private static void reqNoFileUsedAsDirectory(List<ZipEntry> es){
    for (var e : es){
      var nested= es.stream().filter(o -> isProperPrefix(e.segments(), o.segments())).findFirst();
      if (nested.isEmpty()){ continue; }
      var extra= nested.get().segments().subList(e.segments().size(), nested.get().segments().size());
      var nestedDisplay= Join.of(extra, e.lastZips()+"/", "/", "");
      throw Report.zipFileUsedAsDirectory(e.root().resolve(e.local()), e.zips(), e.lastZips(), nestedDisplay);
    }
  }
  private static void reqNoFolderForNestedZipName(List<ZipEntry> es){
    for (var e : es){
      if (!e.expanded()){ continue; }
      var folder= dropZipExt(e.segments());
      es.stream()
        .filter(o -> o.zips().equals(e.zips()))
        .filter(o -> isProperPrefix(folder, o.segments()))
        .findFirst().ifPresent(o -> { throw Report.zipNameClashesWithFolder(e.root().resolve(e.local()), e.zips(), e.lastZips(), o.lastZips()); });
    }
  }
  private static boolean isProperPrefix(List<String> prefix, List<String> full){
    return full.size()>prefix.size() && full.subList(0, prefix.size()).equals(prefix);
  }
  private static List<String> zipsToSegments(List<String> steps, String name){
    assert steps.stream().allMatch(e -> e.endsWith(".zip"));
    return Stream.concat(
      steps.stream().flatMap(e -> dropZipExt(List.of(e.split("/"))).stream()),
      Stream.of(name.split("/"))
    ).toList();
  }
  static List<String> dropZipExt(List<String> segments){
    var last= segments.getLast();
    assert last.endsWith(".zip");
    return Push.of(Pop.right(segments), last.substring(0, last.length()-4));
  }
}
