package realSourceOracle;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import tools.Fs;
import tools.ReadZip;
import tools.ReadZip.BadZip;
import tools.ReadZip.Entry;
import userMessages.Report;
import utils.Bug;
import utils.Range;

public final class ZipLocator{
  private interface Reading<T>{ T get() throws BadZip; }
  private static <T> T reading(Path diskZip, List<String> steps, Reading<T> r){
    try{ return r.get(); }
    catch (BadZip e){
      var name= shown(e.name);
      throw switch (e.why){
        case notAZip -> Report.zipNotAZip(diskZip, steps);
        case damaged -> Report.zipCanNotBeRead(diskZip, steps, e.getMessage());
        case list -> Report.zipCentralDirectory(diskZip, steps);
        case name -> Report.zipBadEntryName(diskZip, steps, name);
        case twice -> Report.zipDuplicateEntryName(diskZip, steps, name);
        case fileAsFolder -> Report.zipFileUsedAsDirectory(diskZip, steps, name, shown(e.other));
        case link -> Report.zipSymbolicLink(diskZip, steps, name);
        case tooBig -> Report.zipEntryTooBig(diskZip, steps, name);
      };
    }
  }
  private static String shown(String name){ return ReadZip.text(name).orElse(name); }
  public static List<String> entryNames(Path diskZip, List<String> steps){
    if (Fs.of(() -> Fs.size(diskZip)) > ReadZip.maxBytes){ throw Report.zipTooBig(diskZip); }
    var zip= zip(diskZip, steps);
    var all= reading(diskZip, steps, () -> ReadZip.entries(zip));
    if (all.isEmpty()){ throw Report.zipNoEntries(diskZip, steps); }
    if (all.stream().anyMatch(e -> ReadZip.text(e.name()).isEmpty())){ throw Report.zipEntryNameNotUtf8(diskZip, steps); }
    all.forEach(e -> reading(diskZip, steps, () -> ReadZip.content(zip, e)));
    var res= names(diskZip, steps, all);
    var now= System.currentTimeMillis();
    all.stream().filter(e -> e.utc() > now+futureTolerance).findFirst().ifPresent(e -> { throw Report.zipEntryDateInTheFuture(diskZip, steps, shown(e.name()), e.utc(), now); });
    return res;
  }
  private static List<String> names(Path diskZip, List<String> steps, List<Entry> all){
    var above= all.stream().map(Entry::name).flatMap(ZipLocator::above).collect(Collectors.toSet());
    var res= new ArrayList<String>();
    for (var e : all){
      if (above.contains(e.name())){ continue; }
      var n= shown(e.name());
      var inHidden= ("/"+n.substring(0, n.lastIndexOf('/', n.length()-2)+1)).contains("/.");
      if (e.folder() && !inHidden){ throw Report.zipEmptyDirectoryEntry(diskZip, steps, n.substring(0, n.length()-1)); }
      res.add(n);
    }
    return List.copyOf(res);
  }
  /// The folders that hold name, each with a "/" at its end.
  private static Stream<String> above(String name){
    return IntStream.range(0, name.length()-1).filter(i -> name.charAt(i) == '/').mapToObj(i -> name.substring(0, i+1));
  }
  public static byte[] entryBytes(Path diskZip, List<String> steps, String entryName){ return content(diskZip, steps, zip(diskZip, steps), entryName); }
  private static byte[] zip(Path diskZip, List<String> steps){
    var res= Fs.of(() -> Fs.readAllBytes(diskZip));
    for (int i : Range.of(steps)){ res = content(diskZip, steps.subList(0, i), res, steps.get(i)); }
    return res;
  }
  private static byte[] content(Path diskZip, List<String> steps, byte[] zip, String name){
    return reading(diskZip, steps, () -> ReadZip.file(zip, List.of(), ReadZip.name(name)))
      .orElseThrow(() -> Bug.of("The entry "+name+" of "+diskZip+" "+steps+" is gone"));
  }
  static final long futureTolerance= 86_400_000;
  static long asUtc(long t){ return LocalDateTime.ofInstant(Instant.ofEpochMilli(t), ZoneId.systemDefault()).toInstant(ZoneOffset.UTC).toEpochMilli(); }
}
