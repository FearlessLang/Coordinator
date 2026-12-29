package realSourceOracle;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

import tools.Fs;
import tools.ReadZip;
import tools.ZipList;
import userMessages.Report;
import utils.Bug;
import utils.Range;

public final class ZipLocator{
  private static Map<String,byte[]> readHere(Path diskZip, List<String> steps, byte[] bytes){
    try{ return readZip(diskZip, steps, bytes); }
    catch (UncheckedIOException e){
      var notUtf8= e.getCause() instanceof ZipException z && z.getCause() instanceof IllegalArgumentException;
      if (notUtf8){ throw Report.zipEntryNameNotUtf8(diskZip, steps); }
      if (e.getCause() instanceof ZipException || e.getCause() instanceof EOFException){ throw Report.zipCanNotBeRead(diskZip, steps, e.getCause().getMessage()); }
      throw e;
    }
  }
  private static List<String> reqHeaders(Path diskZip, List<String> steps, byte[] bytes, List<String> names){
    var heads= ZipList.heads(bytes!=null ? bytes : Fs.of(() -> Fs.readAllBytes(diskZip)), UTF_8).orElseThrow(() -> Report.zipCentralDirectory(diskZip, steps));
    var now= System.currentTimeMillis();
    heads.forEach((n, h) -> {
      if (h.link()){ throw Report.zipSymbolicLink(diskZip, steps, n); }
      if (h.utc() > now+futureTolerance){ throw Report.zipEntryDateInTheFuture(diskZip, steps, n, h.utc(), now); }
    });
    return names;
  }
  private static Map<String,byte[]> readZip(Path diskZip, List<String> steps, byte[] bytes){
    return new ReadZip(
      n -> Report.zipBadEntryName(diskZip, steps, n),
      a -> Report.zipDuplicateEntryName(diskZip, steps, a),
      n -> Report.zipEntryTooBig(diskZip, steps, n),
      n -> Report.zipEmptyDirectoryEntry(diskZip, steps, n),
      (_,_) -> {}
    ).readAll(() -> zipStream(diskZip, bytes));
  }
  public static List<String> entryNames(Path diskZip, List<String> steps){
    if (Fs.of(() -> Fs.size(diskZip)) > ZipList.maxBytes){ throw Report.zipTooBig(diskZip); }
    return fetch(diskZip, steps, bytes -> reqHeaders(diskZip, steps, bytes, reqEntries(diskZip, steps, bytes, List.copyOf(readHere(diskZip, steps, bytes).keySet()))));
  }
  private static List<String> reqEntries(Path diskZip, List<String> steps, byte[] bytes, List<String> names){
    if (!names.isEmpty()){ return names; }
    var head= bytes!=null ? bytes : Fs.of(() -> { try (var in= Fs.newInputStream(diskZip)){ return in.readNBytes(4); } });
    var empty= head.length>=4 && Arrays.equals(head, 0, 4, emptyZipSignature, 0, 4);
    throw empty ? Report.zipNoEntries(diskZip, steps) : Report.zipNotAZip(diskZip, steps);
  }
  private static final byte[] emptyZipSignature= {'P', 'K', 5, 6};
  public static byte[] entryBytes(Path diskZip, List<String> steps, String entryName){
    var res= fetch(diskZip, steps, bytes -> readHere(diskZip, steps, bytes).get(entryName));
    if (res == null){ throw Bug.of("The entry "+entryName+" of "+diskZip+" "+steps+" is gone"); }
    return res;
  }
  static final long futureTolerance= 86_400_000;
  // A time of a zip entry has no time zone: reading it as UTC gives the same result on every machine.
  static long asUtc(long t){ return LocalDateTime.ofInstant(Instant.ofEpochMilli(t), ZoneId.systemDefault()).toInstant(ZoneOffset.UTC).toEpochMilli(); }
  private static ZipInputStream zipStream(Path diskZip, byte[] bytes) throws IOException{
    return bytes==null
      ? new ZipInputStream(Fs.newInputStream(diskZip), UTF_8)
      : new ZipInputStream(new ByteArrayInputStream(bytes), UTF_8);
  }
  private static <T> T fetch(Path diskZip, List<String> steps, Function<byte[],T> onFinal){
    byte[] bytes= null;
    for (int i : Range.of(steps)){
      var upTo= steps.subList(0, i+1);
      bytes = readHere(diskZip, upTo, bytes).get(steps.get(i));
      if (bytes == null){ throw Bug.of("The entry "+steps.get(i)+" of "+diskZip+" "+upTo+" is gone"); }
    }
    return onFinal.apply(bytes);
  }
}
