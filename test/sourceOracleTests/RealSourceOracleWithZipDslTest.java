package sourceOracleTests;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static testHelperFs.FsDsl.runErrIOE;

import java.io.ByteArrayOutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import core.TName;
import realSourceOracle.RealSourceOracleWithZip;
import realSourceOracle.SourceOracleWithAutoload;
import realSourceOracle.Since;
import testHelperFs.FsDsl;
import testHelperFs.LongPath;
import tools.Fs;
import tools.SourceOracle.Ref;
import userMessages.Report;
import userMessages.UserError;
import utils.Join;
import utils.OneOr;
import utils.Pos;

final class RealSourceOracleWithZipDslTest{
  private static final String unit= Fs.isWindows() ? "characters." : "bytes in UTF-8.";
  static{ utils.Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  private void testOk(Path tmp, String in, String out){
    assertEquals(out, FsDsl.runOk(tmp, in));
  }
  private void autoloadErr(Path tmp, String pkgName, String spec, String expected){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, spec);
    var base= new RealSourceOracleWithZip(root);
    var ex= assertThrows(UserError.class, () -> SourceOracleWithAutoload.of(base, pkgName, TName::s));
    utils.Err.strCmp(expected, ex.getMessage());
  }
  //ZipOutputStream refuses to write two entries with the same name (ZipException: duplicate
  //entry), so this fixture is hand assembled instead of going through FsDsl: a zip written by
  //another tool can still contain one.
  @Test void errZipDuplicateEntryName(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.ensureDir(root.resolve("_pkg"));
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), rawDuplicateEntryZip("a.fear", "1", "2")));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"
Entry: "a.fear"

This zip contains more than one entry called "a.fear".
Different tools disagree on which one should be used.
Using it may even mean that different content is seen in different moments.
(Schizophrenic ZIP file)

We check this so that you[###]
""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipSizeAfterContent(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    var out= new ByteArrayOutputStream();
    writeLocalEntry(out, "hello.fearless", "");
    var zip= out.toByteArray();
    zip[6] = 8;
    Fs.ensureDir(root);
    Fs.ofV(() -> Fs.write(root.resolve("hello.zip"), zip));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "hello.zip"

This zip file can not be read.
It holds a file that is not compressed, and the size of that file is written after the content of that file.
Fearless reads a zip file from the start to the end, so it can not know where the content of that file ends.
On macOS, "Compress" in the Finder writes every empty file in this way.

To make a good zip file on macOS, delete this zip file, open the program Terminal, and write:
  cd path/of/my_folder
  zip -r ../my_folder.zip *
""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipFolderOfMacOs(@TempDir Path tmp){ runErrIOE(tmp, """
hello.zip/hello.fearless
iii
x
jjj
hello.zip/__MACOSX/_hello/._a.fear
iii
x
""", """
Root: [###]
Path: "hello.zip"

This zip file holds the folder "__MACOSX".
On macOS, "Compress" in the Finder adds that folder when a file has data that only macOS uses.

To make a good zip file on macOS, delete this zip file, open the program Terminal, and write:
  cd path/of/my_folder
  zip -r ../my_folder.zip *
"""); }
  private static byte[] rawDuplicateEntryZip(String name, String content1, String content2){
    var out= new ByteArrayOutputStream();
    writeLocalEntry(out, name, content1);
    writeLocalEntry(out, name, content2);
    return out.toByteArray();
  }
  private static void writeLocalEntry(ByteArrayOutputStream out, String name, String content){
    var nameBytes= name.getBytes(UTF_8);
    var data= content.getBytes(UTF_8);
    var crc= new CRC32(); crc.update(data);
    writeInt(out, 0x04034b50L);
    writeShort(out, 20); writeShort(out, 0); writeShort(out, 0); writeShort(out, 0); writeShort(out, 0x21);
    writeInt(out, crc.getValue()); writeInt(out, data.length); writeInt(out, data.length);
    writeShort(out, nameBytes.length); writeShort(out, 0);
    out.writeBytes(nameBytes);
    out.writeBytes(data);
  }
  private static void writeShort(ByteArrayOutputStream out, int v){ out.write(v & 0xff); out.write((v>>8) & 0xff); }
  private static void writeInt(ByteArrayOutputStream out, long v){ for (int i= 0; i < 4; i += 1){ out.write((int)((v>>(8*i)) & 0xff)); } }
@Test void errZipDuplicateEntryName2(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.fear
iii
1
jjj
_pkg/z.zip/a.fear/
iii
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "a.fear"

This zip contains more than one entry called "a.fear".
Different tools disagree on which one should be used.
Using it may even mean that different content is seen in different moments.
(Schizophrenic ZIP file)

We check this so that you[###]
""");}
  private static Path dated(Path tmp, String spec, String file, long t){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, spec);
    Fs.ofV(() -> Fs.setLastModifiedTime(root.resolve(file), FileTime.fromMillis(t)));
    return root;
  }
  private static final String aFear= """
_pkg/a.fear
iii
A
""";
  @Test void errFileDatedInTheFuture(@TempDir Path tmp){
    var root= dated(tmp, aFear, "_pkg/a.fear", System.currentTimeMillis()+3_600_000);
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/a.fear"

This file is dated [###],
[###]h [###]m [###]s after the current time of this computer, [###].
Fearless decides what needs compiling by comparing the modification dates of the files and of the folders,
so a file or a folder dated in the future would make the later edits look older than the last compile.
This usually comes from a computer whose clock is wrong, from a shared or network folder
whose clock is ahead, or from unpacking an archive made in another time zone.
Save the file again, or correct the clock of this computer.
""", FsDsl.dumpErr(root, ex));
  }
  @Test void errFolderDatedInTheFuture(@TempDir Path tmp){
    for (var folder : List.of("_pkg", "")){
      var root= dated(tmp.resolve("case"+folder.length()), aFear, folder, System.currentTimeMillis()+3_600_000);
      var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
      utils.Err.strCmp("""
Root: [###]
Path: "[###]"

This folder is dated [###],
[###]h [###]m [###]s after the current time of this computer, [###].
Fearless decides what needs compiling by comparing the modification dates of the files and of the folders,
so a file or a folder dated in the future would make the later edits look older than the last compile.
This usually comes from a computer whose clock is wrong, from a shared or network folder
whose clock is ahead, or from unpacking an archive made in another time zone.
Add and remove a file in the folder, or correct the clock of this computer.
""", FsDsl.dumpErr(root, ex));
    }
  }
  @Test void okInvisibleFolderDatedInTheFuture(@TempDir Path tmp){
    var root= dated(tmp, aFear+"jjj\n_pkg/.cache/b.txt\niii\nB\n", "_pkg/.cache", System.currentTimeMillis()+3_600_000);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void okFileDatedAFewSecondsInTheFuture(@TempDir Path tmp){
    var root= dated(tmp, aFear, "_pkg/a.fear", System.currentTimeMillis()+2_000);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void okInvisibleFileDatedInTheFuture(@TempDir Path tmp){
    var root= dated(tmp, aFear+"jjj\n_pkg/.cache/b.txt\niii\nB\n", "_pkg/.cache/b.txt", System.currentTimeMillis()+3_600_000);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void okFileDatedAtTheStartOf1970(@TempDir Path tmp){
    var root= dated(tmp, aFear, "_pkg/a.fear", 0);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void errZipFileDatedInTheFuture(@TempDir Path tmp){
    var root= dated(tmp, "_pkg/z.zip/a.fear\niii\nA\n", "_pkg/z.zip", System.currentTimeMillis()+3_600_000);
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"

This file is dated [###]""", FsDsl.dumpErr(root, ex));
  }
  private static Path zipWithEntryAt(Path tmp, String entry, long t){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.ensureDir(root.resolve("_pkg"));
    var bytes= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var zip= new ZipOutputStream(bytes)){
        var e= new ZipEntry(entry);
        e.setTime(t);
        zip.putNextEntry(e);
        zip.write("A".getBytes(UTF_8));
        zip.closeEntry();
      }
    });
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), bytes.toByteArray()));
    return root;
  }
  @Test void errZipEntryDatedInTheFuture(@TempDir Path tmp){
    for (var entry : List.of("a.fear", "img/a.txt")){
      var root= zipWithEntryAt(tmp.resolve("c"+entry.length()), entry, System.currentTimeMillis()+3*86_400_000L);
      var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
      utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"
Entry: [###]

This zip entry is dated [###],
[###]h [###]m [###]s after the current time of this computer, [###].
A zip entry dated more than one day in the future usually comes from a computer
whose clock was wrong when the zip was made.
Make the zip again from files with the correct dates, or correct the clock of this computer.
""", FsDsl.dumpErr(root, ex));
    }
  }
  @Test void okZipEntryDatedLessThanOneDayInTheFuture(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis()+3_600_000);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void okZipEntryDatedAtTheStartOf1970(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", 0);
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void errZipCutBeforeTheCentralDirectory(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    var all= Fs.of(() -> Fs.readAllBytes(root.resolve("_pkg/z.zip")));
    var central= java.util.stream.IntStream.range(0, all.length-3).filter(i -> all[i]=='P' && all[i+1]=='K' && all[i+2]==1 && all[i+3]==2).findFirst().getAsInt();
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), java.util.Arrays.copyOf(all, central)));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"

The list of entries at the end of this zip file does not match the entries of this zip file.
[###]""", FsDsl.dumpErr(root, ex));
  }
  private static int centralAt(byte[] all){
    return java.util.stream.IntStream.range(0, all.length-3).filter(i -> all[i]=='P' && all[i+1]=='K' && all[i+2]==1 && all[i+3]==2).findFirst().getAsInt();
  }
  private static void errCentralDirectory(Path root){
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"

The list of entries at the end of this zip file does not match the entries of this zip file.
A zip file holds its entries one after the other, and then a list of all of them.
The list must hold exactly the names of the entries, and must give for each entry
the same compression method, sizes, checksum, date and time that the entry itself gives.
[###]""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipWhoseTwoHeadersOfAnEntryDisagree(@TempDir Path tmp){
    for (var field : List.of(10, 12, 14, 16, 20, 24)){
      var root= zipWithEntryAt(tmp.resolve("c"+field), "a.fear", System.currentTimeMillis());
      var all= Fs.of(() -> Fs.readAllBytes(root.resolve("_pkg/z.zip")));
      all[centralAt(all)+field] ^= 1;
      Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), all));
      errCentralDirectory(root);
    }
  }
  private static byte[] storedZip(java.util.Map<String,byte[]> entries){
    var bytes= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var zip= new ZipOutputStream(bytes)){
        for (var en : entries.entrySet()){
          var e= new ZipEntry(en.getKey());
          var crc= new CRC32();
          crc.update(en.getValue());
          e.setMethod(ZipEntry.STORED);
          e.setSize(en.getValue().length);
          e.setCrc(crc.getValue());
          e.setTime(978_307_200_000L);
          zip.putNextEntry(e);
          zip.write(en.getValue());
        }
      }
    });
    return bytes.toByteArray();
  }
  @Test void errSymbolicLinkInsideAZip(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "note.txt", System.currentTimeMillis());
    var all= Fs.of(() -> Fs.readAllBytes(root.resolve("_pkg/z.zip")));
    var central= centralAt(all);
    var unix= 3;
    var symbolicLink= 0120777;
    all[central+5] = (byte)unix;
    all[central+40] = (byte)symbolicLink;
    all[central+41] = (byte)(symbolicLink>>8);
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), all));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("[###]_pkg/z.zip[###]symbolic link[###]", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipWhoseCentralDirectoryPlacesAnEntryInsideTheContentOfAnotherEntry(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    var header= java.util.Arrays.copyOf(storedZip(java.util.Map.of("a.txt", "x".getBytes(UTF_8))), 35);
    var entries= new java.util.LinkedHashMap<String,byte[]>();
    entries.put("a.txt", "x".getBytes(UTF_8));
    entries.put("b.txt", header);
    var all= storedZip(entries);
    var inside= java.util.stream.IntStream.range(1, all.length-35).filter(i -> java.util.Arrays.equals(all, i, i+35, header, 0, 35)).findFirst().getAsInt();
    java.nio.ByteBuffer.wrap(all).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(centralAt(all)+42, inside);
    all[13] |= (byte)0xFE;
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), all));
    errCentralDirectory(root);
  }
  private static Path zipWithComment(Path tmp, String comment){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    var bytes= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var zip= new ZipOutputStream(bytes)){
        zip.setComment(comment);
        zip.putNextEntry(new ZipEntry("a.fear"));
        zip.write("A".getBytes(UTF_8));
      }
    });
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), bytes.toByteArray()));
    return root;
  }
  @Test void okZipWithACommentHoldingTheSignatureOfTheEndRecord(@TempDir Path tmp){
    var root= zipWithComment(tmp, "PK\5\6"+"x".repeat(30));
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
  }
  @Test void errZipFolderEntryDatedInTheFuture(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    var bytes= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var zip= new ZipOutputStream(bytes)){
        var folder= new ZipEntry("img/");
        folder.setTime(System.currentTimeMillis()+3*86_400_000L);
        zip.putNextEntry(folder);
        zip.putNextEntry(new ZipEntry("img/a.txt"));
        zip.write("A".getBytes(UTF_8));
      }
    });
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), bytes.toByteArray()));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"
Entry: [###]

This zip entry is dated [###]""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipEntryWithDateFieldsInTheFutureAndAnotherTimeInAnExtraField(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    var bytes= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var zip= new ZipOutputStream(bytes)){
        var e= new ZipEntry("a.fear");
        e.setLastModifiedTime(FileTime.fromMillis(992_563_200_000L));
        zip.putNextEntry(e);
        zip.write("A".getBytes(UTF_8));
      }
    });
    var all= bytes.toByteArray();
    all[13] |= (byte)0xFE;
    all[centralAt(all)+15] |= (byte)0xFE;
    Fs.ofV(() -> Fs.write(root.resolve("_pkg/z.zip"), all));
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/z.zip"
Entry: [###]

This zip entry is dated 2107-[###]""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipFileWithMoreThan2147483639Bytes(@TempDir Path tmp){
    var root= zipWithEntryAt(tmp, "a.fear", System.currentTimeMillis());
    Fs.ofV(() -> { try (var f= new java.io.RandomAccessFile(root.resolve("_pkg/z.zip").toFile(), "rw")){ f.setLength(2147483640L); } });
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
[###]
This zip file has more than 2147483639 bytes.
Fearless reads a zip file of at most 2147483639 bytes.
Split the content into more zip files, or store the content as normal files instead.
[###]""", ex.getMessage());
  }
  @Test void okTwoDiskFiles(@TempDir Path tmp){ testOk(tmp, """
_pkg/a.fear
iii
A
jjj
_pkg/b.fear
iii
B
""", """
--- fear:/_pkg/a.fear
A
--- fear:/_pkg/b.fear
B

""");}
  @Test void okDiskAndZipMix(@TempDir Path tmp){ testOk(tmp, """
_pkg/a.fear
iii
A
jjj
_pkg/b.zip/c.fear
iii
C
jjj
_pkg/b.zip/a/b.fear
iii
AB
""", """
--- fear:/_pkg/a.fear
A
--- fear:/_pkg/b/a/b.fear
AB

--- fear:/_pkg/b/c.fear
C
""");}
  @Test void okNestedZip(@TempDir Path tmp){ testOk(tmp, """
_pkg/o.zip/p.zip/q.fear
iii
Q
""", """
--- fear:/_pkg/o/p/q.fear
Q

""");}
  @Test void okZipEntryWithSlashes(@TempDir Path tmp){ testOk(tmp, """
_pkg/z.zip/a/b/c.fear
iii
C
""", """
--- fear:/_pkg/z/a/b/c.fear
C

""");}
  @Test void okTwoSeparateZips(@TempDir Path tmp){ testOk(tmp, """
_pkg/z1.zip/a.fear
iii
1
jjj
_pkg/z2.zip/a.fear
iii
2
""", """
--- fear:/_pkg/z1/a.fear
1
--- fear:/_pkg/z2/a.fear
2

""");}
  @Test void okMultilineContent(@TempDir Path tmp){ testOk(tmp, """
_pkg/a.fear
iii
line1
line2
""", """
--- fear:/_pkg/a.fear
line1
line2

""");}
  @Test void okInvisibleExcluded(@TempDir Path tmp){ testOk(tmp, """
_pkg/.d/a.txt
iii
X
jjj
_pkg/v.fear
iii
V
""", """
--- fear:/_pkg/v.fear
V

""");}
  @Test void okProtectedFolderOfAGitRepositoryMayHoldEmptyDirectories(@TempDir Path tmp){ testOk(tmp, """
.git/refs/tags/
iii
jjj
.git/objects/info/
iii
jjj
.git/config
iii
[core]
jjj
_pkg/a.fear
iii
A
""", """
--- fear:/_pkg/a.fear
A

""");}
  @Test void errEmptyProtectedFolder(@TempDir Path tmp){ runErrIOE(tmp, """
.cache/
iii
jjj
_pkg/a.fear
iii
A
""", """
Root: [###]
Path: ".cache"

This folder is empty.
Different systems handle empty folders differently,
and they may not be supported by compression tools (zip)
or version control systems (git).


We check this so that you[###]
""");}
  @Test void errEmptyProtectedFolderInsideAVisibleFolder(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/.cache/
iii
jjj
_pkg/a.fear
iii
A
""", """
Root: [###]
Path: "_pkg/.cache"

This folder is empty.
Different systems handle empty folders differently,
and they may not be supported by compression tools (zip)
or version control systems (git).


We check this so that you[###]
""");}
  @Test void errEmptyProtectedFolderInsideAZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/e.zip/a.fear
iii
A
jjj
_pkg/e.zip/.cache/
iii
""", """
Root: [###]
Path: "_pkg/e.zip"
Entry: ".cache"

This zip contains a folder entry called ".cache",
but it is empty.
Different systems handle empty folders differently, and they may not be
supported by compression tools (zip) or version control systems (git).

We check this so that you[###]
""");}
  @Test void okHiddenNamesInsideAZip(@TempDir Path tmp){
    var cases= List.of(List.of("z.zip", ".d/a.txt", "z/a.fear"), List.of("z.zip", "sub/.a.txt", "z/a.fear"), List.of("z.zip", ".git/refs/", "z/a.fear"), List.of("z.zip", ".in.zip", "z/a.fear"), List.of("z.zip/in.zip", ".a.txt", "z/in/a.fear"));
    for (var c : cases){
      testOk(tmp.resolve("c"+cases.indexOf(c)), "_pkg/"+c.get(0)+"/a.fear\niii\nA\njjj\n_pkg/"+c.get(0)+"/"+c.get(1)+"\niii\nX", "--- fear:/_pkg/"+c.get(2)+"\nA\n");
    }
  }
  @Test void errHiddenNameInsideAZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.fear
iii
A
jjj
_pkg/z.zip/.d/con.txt
iii
X
""", """
[###]
Path: "_pkg/z/.d/con.txt"

What went wrong
- A protected name segment uses a Windows reserved device name.
[###]
""");}
  private static final String zippedHello= """
@hello.fearless
iii

jjj
@_hello/a.fear
iii
A
jjj
@lib/x.zip/_x/b.fear
iii
B
jjj
@.git/HEAD
iii
head
jjj
@.DS_Store
iii
in
""";
  @Test void okAFolderThatHoldsOnlyAZipIsReadAsThatZip(@TempDir Path tmp){ testOk(tmp, zippedHello.replace("@", "My App (1).zip/")+"""
jjj
.DS_Store
iii
out
jjj
.out/logs/a.log
iii
log
jjj
.git/HEAD
iii
other
""", """
--- fear:/_hello/a.fear
A
--- fear:/hello.fearless

--- fear:/lib/x/_x/b.fear
B
""");}
  @Test void okAZipNextToAnotherVisibleFileIsAFolder(@TempDir Path tmp){ testOk(tmp, zippedHello.replace("@", "z.zip/")+"""
jjj
notes.txt
iii
N
""", """
--- fear:/notes.txt
N

--- fear:/z/_hello/a.fear
A
--- fear:/z/hello.fearless

--- fear:/z/lib/x/_x/b.fear
B
""");}
  @Test void errAFolderThatHoldsOnlyAZipWithABadNameInside(@TempDir Path tmp){ runErrIOE(tmp, """
My App (1).zip/hello.fearless
iii

jjj
My App (1).zip/_hello/Bad.fear
iii
A
""", """
[###]
Path: "_hello/Bad.fear"

What went wrong
- A visible folder/file name starts with an invalid character.
[###]
""");}
  @Test void errAFolderThatHoldsOnlyAFileThatIsNotAZip(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    Fs.ensureDir(root);
    Fs.writeUtf8(root.resolve("My App (1).zip"), "not a zip\n");
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "My App (1).zip"
[###]
""", ex.getMessage());
  }
  @Test void okProtectedFolderMayHoldAnEmptyZip(@TempDir Path tmp){ testOk(tmp, """
.tool_cache/e.zip
iii
jjj
_pkg/a.fear
iii
A
""", """
--- fear:/_pkg/a.fear
A

""");}
  @Test void okProtectedFolderMayHoldAZipNextToAFolderOfTheSameName(@TempDir Path tmp){ testOk(tmp, """
_pkg/.tool_cache/e.zip/x.txt
iii
X
jjj
_pkg/.tool_cache/e/y.txt
iii
Y
jjj
_pkg/a.fear
iii
A
""", """
--- fear:/_pkg/a.fear
A

""");}
  @Test void errEmptyDirectory(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/
iii
""", """
Root: [###]
Path: "_pkg"

This folder is empty.
Different systems handle empty folders differently,
and they may not be supported by compression tools (zip)
or version control systems (git).


We check this so that you[###]
""");}
  @Test void errEmptyExpandedZipEmptyZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/e.zip
iii
""", """
Root: [###]
Path: "_pkg/e.zip"

This zip file contains no entries.
This is most likely a mistake.


We check this so that you[###]
""");}
  @Test void errEmptyExpandedZipDirEntriesOnly(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/e.zip/d/
iii
""", """
Root: [###]
Path: "_pkg/e.zip"
Entry: "d"

This zip contains a folder entry called "d",
but it is empty.
Different systems handle empty folders differently, and they may not be
supported by compression tools (zip) or version control systems (git).

We check this so that you[###]
""");}
  @Test void errEmptyDirectoryInsideANonEmptyZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/e.zip/a.fear
iii
A
jjj
_pkg/e.zip/d/
iii
""", """
Root: [###]
Path: "_pkg/e.zip"
Entry: "d"

This zip contains a folder entry called "d",
but it is empty.
Different systems handle empty folders differently, and they may not be
supported by compression tools (zip) or version control systems (git).

We check this so that you[###]
""");}
  @Test void errEmptyNestedZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/a.fear
iii
A
jjj
_pkg/o.zip/e.zip
iii
jjj
_pkg/o.zip/b.fear
iii
B
""", """
Root: [###]
Path: "_pkg/o.zip"
Entry: "e.zip"

This zip file contains no entries.
This is most likely a mistake.


We check this so that you[###]
""");}
  @Test void errNestedZipThatIsNotAZip(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.createDirectories(root.resolve("_pkg"));
    Fs.writeString(root.resolve("_pkg/a.fear"), "A");
    var bytes= new ByteArrayOutputStream();
    try (var zos= new ZipOutputStream(bytes, UTF_8)){
      zos.putNextEntry(new ZipEntry("notes.zip"));
      zos.write("plain text, not a zip".getBytes(UTF_8));
      zos.closeEntry();
      zos.putNextEntry(new ZipEntry("b.fear"));
      zos.write("B".getBytes(UTF_8));
      zos.closeEntry();
    }
    Fs.write(root.resolve("_pkg/o.zip"), bytes.toByteArray());
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/o.zip"
Entry: "notes.zip"

This file is named as a zip file, but its content is not a zip file.
A zip file starts with its first entry, or with the zip end record if it has no entries.
Other kinds of files renamed to ".zip", files saved from a web page, and self extracting
archives with a program in front of the zip are not zip files.
Fearless expands each zip file into a folder: rename this file if it is not meant to be a zip.


We check this so that you[###]
""", FsDsl.dumpErr(root, ex));
  }
  @Test void errZipEntryNameNotUtf8(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.createDirectories(root.resolve("_pkg"));
    Fs.writeString(root.resolve("_pkg/a.fear"), "A");
    var bytes= new ByteArrayOutputStream();
    try (var zos= new ZipOutputStream(bytes, ISO_8859_1)){
      zos.putNextEntry(new ZipEntry("café.fear"));
      zos.write("B".getBytes(UTF_8));
      zos.closeEntry();
    }
    Fs.write(root.resolve("_pkg/o.zip"), bytes.toByteArray());
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Root: [###]
Path: "_pkg/o.zip"

An entry name of this zip is not UTF-8 text.
Tools read such a name in different encodings, so the same entry may get a different name on each system.


We check this so that you[###]
""", FsDsl.dumpErr(root, ex));
  }
  @Test void errNeedsExtension(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/a
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/a"

What went wrong
- This file has no extension.
  A visible file is named like "name.ext": a name, a dot and an extension.

How to fix
- Rename it to have an extension (example: "foo.txt", "source.fear").
- Or move it into a folder whose name starts with ".", which Fearless ignores.

We check this so that[###]
""");}
  @Test void errExtensionlessFileStartingWithAnUppercaseLetter(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/README
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/README"

What went wrong
- A visible folder/file name starts with an invalid character.
  Visible names must start with a lowercase letter (a-z) or underscore (_).

How to fix
- Rename it to start with a-z or _.
  Examples: "foo", "_tmp", "foo1".

We check this so that you[###]
""");}
  @Test void errVisibleMustStartWithLetterOrUnderscore(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/1a.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/1a.fear"

What went wrong
- A visible folder/file name starts with an invalid character.
  Visible names must start with a lowercase letter (a-z) or underscore (_).

How to fix
- Rename it to start with a-z or _.
  Examples: "foo", "_tmp", "foo1".

We check this so that you[###]
""");}
  @Test void errVisibleInvalidCharUppercase(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/A.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/A.fear"

What went wrong
- A visible folder/file name starts with an invalid character.
  Visible names must start with a lowercase letter (a-z) or underscore (_).

How to fix
- Rename it to start with a-z or _.
  Examples: "foo", "_tmp", "foo1".

We check this so that you[###]
""");}
  @Test void errVisibleInvalidChar(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/fo-o.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/fo-o.fear"

What went wrong
- A visible folder/file name contains an unsupported character: "-".
  Visible names may use only lowercase letters (a-z), digits (0-9), and underscore (_).

How to fix
- Rename it to use only lowercase letters, digits, and underscores.
  Examples: "foo_bar2", "src1", "_cache".

We check this so that you[###]
""");}
  @Test void errVisibleFolderNameWithADot(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/my.dir/a.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/my.dir"

What went wrong
- A visible folder/file name contains an unsupported character: ".".
  Visible names may use only lowercase letters (a-z), digits (0-9), and underscore (_).

How to fix
- Rename it to use only lowercase letters, digits, and underscores.
  Examples: "foo_bar2", "src1", "_cache".

We check this so that you[###]
""");}
  @Test void errVisibleFolderNameWithADotInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/my.dir/a.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/my.dir"

What went wrong
- A visible folder/file name contains an unsupported character: ".".
  Visible names may use only lowercase letters (a-z), digits (0-9), and underscore (_).

How to fix
- Rename it to use only lowercase letters, digits, and underscores.
  Examples: "foo_bar2", "src1", "_cache".

We check this so that you[###]
""");}
  @Test void errVisibleFolderNameEndingWithADotInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/my./a.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/my."

What went wrong
- A visible folder/file name contains an unsupported character: ".".
  Visible names may use only lowercase letters (a-z), digits (0-9), and underscore (_).

How to fix
- Rename it to use only lowercase letters, digits, and underscores.
  Examples: "foo_bar2", "src1", "_cache".

We check this so that you[###]
""");}
  @Test void errMissingExtensionAfterDotInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/a."

What went wrong
- The file name ends with a dot.
  That means the extension is missing.

How to fix
- Rename it to "name.ext" with one dot.
  Example: change "foo." to "foo.txt".

We check this so that you[###]
""");}
  @Test void errExtSegmentTooLongInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.abcdefghijklmnopq
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/a.abcdefghijklmnopq"

What went wrong
- The file extension is too long.
  Extensions must be 1..16 characters.

How to fix
- Use a shorter extension (1..16 characters), using only lowercase letters and digits.

We check this so that[###]
""");}
  @Test void errExtInvalidCharInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.txT
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/a.txT"

What went wrong
- The file extension contains an unsupported character: "T".
  Extensions may use only lowercase letters (a-z) and digits (0-9).

How to fix
- Rename the file to use an extension made only of lowercase letters and digits.
  Examples: ".txt", ".fear", ".md", ".tar.gz".

We check this so that you[###]
""");}
  @Test void errMultiDotExtNotAllowedInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a.aa.bb.cc
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/a.aa.bb.cc"

What went wrong
- This file name has more than one dot in the extension part.
  Most files must use exactly one dot: "name.ext".

How to fix
- Rename it to use a single extension, OR
- Rename it to use a well-known multi-part extension (example: "tar.gz").

We check this so that you[###]
""");}
  @Test void errWindowsReservedVisibleNameInZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/con.fear
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z/con.fear"

What went wrong
- A visible folder/file name is reserved on Windows (device name).
  Even if you add an extension, Windows treats it as the same reserved name.

How to fix
- Rename the folder/file so its base name is not a Windows device name.
  Reserved device name: "con", "prn", "aux", "nul", "com1".."com9", "lpt1".."lpt9".

We check this so that you[###]
""");}
  private static void errHiddenName(Path tmp, String name, String expected){ errName(tmp, "_pkg/.d", name, "", expected); }
  private static void errName(Path tmp, String folder, String name, String inside, String expected){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.writeUtf8(root.resolve("_pkg/a.fear"), "A");
    var made= root.resolve(folder).resolve(Fs.isWindows() ? "made" : name);
    Fs.writeUtf8(made.resolve(inside), "X");
    try{
      if (Fs.isWindows()){ LongPath.move(LongPath.of(made), LongPath.of(made.getParent(), name)); }
      utils.Err.strCmp(expected, FsDsl.dumpErr(root, assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root))));
    }
    finally{
      if (Fs.isWindows()){ Fs.of(() -> new ProcessBuilder("cmd", "/c", "rd", "/s", "/q", "\\\\?\\"+tmp).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()).onExit().join(); }
    }
  }
  @Test void errVisibleFolderTrailingDot(@TempDir Path tmp){ errName(tmp, "_pkg", "sub.", "b.txt", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/sub."

What went wrong
- A visible folder/file name contains an unsupported character: "."[###]
"""); }
  @Test void errInvisibleFolderTrailingDot(@TempDir Path tmp){ errName(tmp, "_pkg/.d", "sub.", "b.txt", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/.d/sub."

What went wrong
- A protected name segment ends with a dot or a space.
  Some systems/tools trim these, which causes collisions.
  Bad segment: "sub."[###]
"""); }
  @Test void errInvisibleTrailingDot(@TempDir Path tmp){ errHiddenName(tmp, "a.", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/.d/a."

What went wrong
- A protected name segment ends with a dot or a space.
  Some systems/tools trim these, which causes collisions.
  Bad segment: "a."

How to fix
- Rename the segment so it does not end with '.' or space.

We check this so that you[###]
""");}
  //Same name, same rule, but the protected path is a zip sitting on disk: BuildWithZip.collectFile
  //makes a protected zip a kid of its folder like any other protected file, so the
  //protected-name checks (characters, reserved device names, case/NFC sibling collisions,
  //path length) see it too. ".a:b.zip" is rejected like ".a:b.txt".
  @Test void errInvisibleDiskZipWindowsBadCharColon(@TempDir Path tmp){
    if (Fs.isWindows()){ assertThrows(java.nio.file.InvalidPathException.class, () -> FsDsl.materialize(tmp, ".a:b.zip/x.txt\niii\nX\n")); return; }
    runErrIOE(tmp, """
.a:b.zip/x.txt
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: ".a:b.zip"

What went wrong
- A protected name segment contains a character that Windows forbids.
  Bad char: `:`
  Segment: ".a:b.zip"

How to fix
- Rename the segment to remove Windows-forbidden characters.
  Forbidden on Windows: < > : " / \\ | ? *

We check this so that you[###]
""");}
  @Test void errInvisibleControlChar(@TempDir Path tmp){
    if (Fs.isWindows()){ assertThrows(java.nio.file.InvalidPathException.class, () -> FsDsl.materialize(tmp, "_pkg/.d/a\u0001b.txt\niii\nX\n")); return; }
    runErrIOE(tmp, """
_pkg/.d/a\u0001b.txt
iii
X
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/.d/a" [Start Of Heading 0x01] "b.txt"

What went wrong
- A protected name segment contains a character that is not printable ASCII.
  Character: [Start Of Heading 0x01]
  Segment: "a" [Start Of Heading 0x01] "b.txt"
  Protected names may use only the characters from space to ~ (U+0020 to U+007E).

How to fix
- Rename the segment to remove the character.

We check this so that you[###]
""");}
  @Test void errInvisibleWindowsReservedDeviceName(@TempDir Path tmp){ errHiddenName(tmp, "con.txt", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/.d/con.txt"

What went wrong
- A protected name segment uses a Windows reserved device name.
  Bad base: "con" in segment: "con.txt"

How to fix
- Rename it so the base name is not a Windows device name.
  Reserved device name: "con", "prn", "aux", "nul", "com1".."com9", "lpt1".."lpt9", "conin$", "conout$".

We check this so that you[###]
""");}
  @Test void errInvisibleReservedDeviceNamesOfTheConsoleAndWithSpaces(@TempDir Path tmp){
    for (var name : List.of("conin$.log", "con .txt")){
      errHiddenName(tmp.resolve("c"+name.length()), name, """
Invalid path in this project folder.

Root: [###]
Path: [###]

What went wrong
- A protected name segment uses a Windows reserved device name.
  Bad base: [###] in segment: [###]

How to fix
- Rename it so the base name is not a Windows device name.
[###]
""");
    }
  }
  @Test void errInvisibleNotAscii(@TempDir Path tmp){
    for (var name : List.of("a\uFFFDb.txt", "\u00E9.txt", "\u017F.txt")){
      runErrIOE(tmp.resolve("c"+(int)name.charAt(0)+name.length()), "_pkg/.d/"+name+"\niii\nX\n", """
Invalid path in this project folder.

Root: [###]
Path: [###]

What went wrong
- A protected name segment contains a character that is not printable ASCII.
[###]
""");
    }
  }
  @Test void errZipFilePathLongerThan200CountsTheZipExtension(@TempDir Path tmp){ runErrIOE(tmp, "aaaaa/"+"b".repeat(191)+".zip/.a\niii\nX\n", """
Invalid path in this project folder.

Root: [###]
Path: [###]

What went wrong
- The path is longer than 200 <unit>
[###]
""".replace("<unit>", unit));}
  @Test void errVisibleNameLongerThan191(@TempDir Path tmp){ runErrIOE(tmp, "a".repeat(192)+".txt\niii\nX\n", """
Invalid path in this project folder.

Root: [###]
Path: [###]

What went wrong
- A visible folder/file name is longer than 191 characters before its extension.

How to fix
- Rename it to a shorter name.

We check this so that you[###]
""");}
  @Test void errHiddenSiblingCaseCollision(@TempDir Path tmp){
    var spec= """
_pkg/.d/a.txt
iii
1
jjj
_pkg/.d/A.txt
iii
2
jjj
_pkg/a.fear
iii
A
""";
    if (!Fs.isLinux()){ testOk(tmp, spec, "--- fear:/_pkg/a.fear\nA\n\n"); return; }
    runErrIOE(tmp, spec, """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/.d/[###].txt"

What went wrong
- Two protected names in the same folder collide.
  Name 1: "[###].txt"
  Name 2: "[###].txt"
  Reason: Names differ only by case.

How to fix
- Rename one of them so they are clearly distinct.
- Avoid differences that are only case changes.

We check this so that you[###]
""");}
  @Test void errZipBadEntryAbsolute(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip//a.fear
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "/a.fear"

There is a zip entry named "/a.fear"
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names[###]
""");}
  @Test void errZipBadEntryDotSegment(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/./a.fear
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "./a.fear"

There is a zip entry named "./a.fear"
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names (based on the exact text of the entry name):[###]
""");}
@Test void errZipBadEntryDotdotSegment(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/../a.fear
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "../a.fear"

There is a zip entry named "../a.fear"
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names[###]
""");}
@Test void errZipBadEntryEndsWithSlashDot(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a/.
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "a/."

There is a zip entry named "a/."
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry[###]
""");}
@Test void errZipBadEntryEndsWithSlashDotdot(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a/..
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "a/.."

There is a zip entry named "a/.."
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names[###]
""");}
  @Test void errZipBadEntryNul(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a\u0000b.fear
iii
X
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry contains non-standard characters.
Shown as: "a" [Null 0x00] "b.fear"

There is a zip entry named "a" [Null 0x00] "b.fear"
This entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names (based on the exact text of the entry name):
- empty name: some tools ignore it, others reject the archive
- name starts with "/" (example: "/a.fear"): dangerous, some tools may unpack it outside the destination (zip slip)
- name contains "//" (example: "a//b.txt"): confusing, there is nothing between the two "/" characters, and tools disagree on the real location
- name is "." or "..", or starts with "./" or "../", or contains "/./" or "/../", or ends with "/." or "/.."
  (examples: "../a", "a/../b", "./a", "a/./b", "a/..", "a/."):
  dangerous, can escape the zip when unpacked (zip slip)
- name contains special or invisible characters: may be changed, hidden, or lost


We check this so that you[###]
""");}
  @Test void errZipFileDirPrefixConflict(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/a
iii
X
jjj
_pkg/z.zip/a/b.txt
iii
Y
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "a"

This zip contains an entry called "a",
and also this other entry nested under it, as if it were a folder:
  "a/b.txt"

An entry cannot be both a file and a folder in the same zip.
Different tools disagree on which one should be used: some show the file and
hide what is nested under it, others expand it as a folder and hide the file.

We check this so that you[###]
""");}
  @Test void errZipFileUsedAsDirectory(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/readme
iii
X
jjj
_pkg/z.zip/readme/b.txt
iii
Y
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "readme"

This zip contains an entry called "readme",
and also this other entry nested under it, as if it were a folder:
  "readme/b.txt"

An entry cannot be both a file and a folder in the same zip.
Different tools disagree on which one should be used: some show the file and
hide what is nested under it, others expand it as a folder and hide the file.

We check this so that you[###]
""");}
  @Test void errRealFolderCollidesWithZipExpandedFolder(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z/foo.fear
iii
X
jjj
_pkg/z.zip/foo.fear
iii
Y
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z.zip"

What went wrong
- A zip file and a folder share the same base name.
  Zip file:
  Root: [###]
  Path: "_pkg/z.zip"

  Folder:
  Root: [###]
  Path: "_pkg/z"

  Fearless expands each zip file into a folder named after it (without the
  ".zip"); that folder would have the exact same name as this folder.

How to fix
- Rename one of them, or move/rename the zip file, so this name is no longer
  produced twice.

We check this so that you[###]
""");}
  @Test void errRealFileClashesWithZipFileSameBaseName(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/readme
iii
X
jjj
_pkg/readme.zip/x.txt
iii
Y
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/readme.zip"

What went wrong
- A zip file and a plain file share the same base name.
  Zip file:
  Root: [###]
  Path: "_pkg/readme.zip"

  Plain file:
  Root: [###]
  Path: "_pkg/readme"

  Fearless expands each zip file into a folder named after it (without the
  ".zip"); that folder would have the exact same name as this plain file.

How to fix
- Rename one of them, or move/rename the zip file, so this name is no longer
  produced twice.

We check this so that you[###]
""");}
  @Test void errRealFolderClashesWithZipFileSameBaseName(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z/foo.fear
iii
A
jjj
_pkg/z.zip/bar.fear
iii
B
""", """
Invalid path in this project folder.

Root: [###]
Path: "_pkg/z.zip"

What went wrong
- A zip file and a folder share the same base name.
  Zip file:
  Root: [###]
  Path: "_pkg/z.zip"

  Folder:
  Root: [###]
  Path: "_pkg/z"

  Fearless expands each zip file into a folder named after it (without the
  ".zip"); that folder would have the exact same name as this folder.

How to fix
- Rename one of them, or move/rename the zip file, so this name is no longer
  produced twice.

We check this so that you[###]
""");}
  @Test void errNestedZipClashesWithFolderSameContent(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/o.zip/z/foo.fear
iii
A
jjj
_pkg/o.zip/z.zip/foo.fear
iii
B
""", """
Root: [###]
Path: "_pkg/o.zip"
Entry: "z.zip"

This zip contains a zip entry called "z.zip",
and also this other entry, in a folder with the same base name:
  "z/foo.fear"

Fearless expands each zip file into a folder named after it (without the
".zip"); the content of the zip entry would be mixed with the content of
that folder.

We check this so that you[###]
""");}
  @Test void errNestedZipClashesWithFolderDisjointContent(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/o.zip/z/foo.fear
iii
A
jjj
_pkg/o.zip/z.zip/bar.fear
iii
B
""", """
Root: [###]
Path: "_pkg/o.zip"
Entry: "z.zip"

This zip contains a zip entry called "z.zip",
and also this other entry, in a folder with the same base name:
  "z/foo.fear"

Fearless expands each zip file into a folder named after it (without the
".zip"); the content of the zip entry would be mixed with the content of
that folder.

We check this so that you[###]
""");}
  @Test void errNestedZipClashesWithFolderInASubFolder(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/o.zip/sub/z.zip/bar.fear
iii
B
jjj
_pkg/o.zip/sub/z/deep/foo.fear
iii
A
""", """
Root: [###]
Path: "_pkg/o.zip"
Entry: "sub/z.zip"

This zip contains a zip entry called "sub/z.zip",
and also this other entry, in a folder with the same base name:
  "sub/z/deep/foo.fear"

Fearless expands each zip file into a folder named after it (without the
".zip"); the content of the zip entry would be mixed with the content of
that folder.

We check this so that you[###]
""");}
  @Test void errNestedZipClashesWithFolderTwoZipsDeep(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/o.zip/p.zip/z/foo.fear
iii
A
jjj
_pkg/o.zip/p.zip/z.zip/bar.fear
iii
B
""", """
Root: [###]
Path: "_pkg/o.zip/p.zip"
Entry: "z.zip"

This zip contains a zip entry called "z.zip",
and also this other entry, in a folder with the same base name:
  "z/foo.fear"

Fearless expands each zip file into a folder named after it (without the
".zip"); the content of the zip entry would be mixed with the content of
that folder.

We check this so that you[###]
""");}
  @Test void errZipFileUsedAsDirectoryViaNestedZip(@TempDir Path tmp){ runErrIOE(tmp, """
_pkg/z.zip/readme
iii
X
jjj
_pkg/z.zip/readme.zip/x.txt
iii
Y
""", """
Root: [###]
Path: "_pkg/z.zip"
Entry: "readme"

This zip contains an entry called "readme",
and also this other entry nested under it, as if it were a folder:
  "readme/x.txt"

An entry cannot be both a file and a folder in the same zip.
Different tools disagree on which one should be used: some show the file and
hide what is nested under it, others expand it as a folder and hide the file.

We check this so that you[###]
""");}
  private static void refusesJunction(Path root, Path link, Path target, String shown) throws Exception{
    if (!Fs.isWindows()){ return; }
    Fs.createDirectories(target);
    var p= new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    assertEquals(0, p.waitFor());
    linkForbidden(root, shown);
    Files.delete(link);
  }
  private static void refusesSymbolicLink(Path root, Path link, Path target, String shown) throws Exception{
    try{ Files.createSymbolicLink(link, target); }
    catch (AccessDeniedException e){
      if (!Fs.isWindows()){ throw e; }
      fail("Agent on Windows: this process cannot create symbolic links, so this test cannot check them. Turn on Developer Mode (Settings, System, For developers), or run the tests with the privilege to create symbolic links.");
    }
    linkForbidden(root, shown);
  }
  private static Path linkRoot(Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.onSymbolicLink = Report::symlinkForbidden;
    return root;
  }
  private static void linkForbidden(Path root, String shown){
    var ex= assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root));
    utils.Err.strCmp("""
Invalid path in this project folder.

Root: [###]
Path: "<root>/%s"

What went wrong
- This path is a symbolic link/junction/mount point.
  Symbolic links/junctions/mount points behave differently across systems and tools,
  so we forbid them.

How to fix
- Replace the symbolic link/junction/mount point with a real file/folder.
- If you need the linked content, copy it into the repository.

We check this so that you[###]
""".formatted(shown), FsDsl.dumpErr(root, ex));
  }
  @Test void errVisibleSymlinkForbidden(@TempDir Path tmp) throws Exception{
    var root= linkRoot(tmp);
    Fs.createDirectories(root.resolve("_pkg"));
    refusesJunction(root, root.resolve("_pkg/link"), tmp.resolve("outside"), "_pkg/link");
    refusesSymbolicLink(root, root.resolve("_pkg/link.fear"), root.resolve("_pkg/missing.fear"), "_pkg/link.fear");
  }
  @Test void errInvisibleSymlinkForbidden(@TempDir Path tmp) throws Exception{
    var root= linkRoot(tmp);
    Fs.createDirectories(root.resolve("_pkg/.d"));
    Fs.writeString(root.resolve("_pkg/a.fear"), "A");
    refusesJunction(root, root.resolve("_pkg/.d/link"), tmp.resolve("outside"), "_pkg/.d/link");
    refusesSymbolicLink(root, root.resolve("_pkg/.d/link"), root.resolve("_pkg/.d/missing"), "_pkg/.d/link");
  }
  @Test void errPathTooLong(@TempDir Path tmp){
    var longName= "a".repeat(200);
    runErrIOE(tmp, ("""
_pkg/%s.fear
iii
X
""").formatted(longName), ("""
Invalid path in this project folder.

Root: [###]
Path: "_pkg/%s.fear"

What went wrong
- The path is longer than 200 <unit>
  Long paths often fail on Windows and in some tools.

How to fix
- Shorten folder/file names, or move this content closer to the project root.

We check this so that you[###]
""").formatted(longName).replace("<unit>", unit));
  }
  // Two assets that generate the same auto-loaded type name must be rejected, naming both
  // real files, instead of silently declaring that type twice in the synthetic
  // .autoloaded_assets.fear file (see realSourceOracle.SourceOracleWithAutoload.of).
  @Test void errAssetAutoloadNameCollision(@TempDir Path tmp){ autoloadErr(tmp, "_assets", """
_assets/foo.txt
iii
hello
jjj
_assets/foo.png
iii
ignored
""", """
Invalid path in this project folder.

Root: [###]
Path: "_assets/foo.txt"

What went wrong
- Auto-loading both of these files would produce two declarations of the same type name.
  Name 1: "fear:/_assets/foo.png"
  Name 2: "fear:/_assets/foo.txt"
  Reason: Both would auto-load as the type "Foo".

How to fix
- Rename one of them so they are clearly distinct.
- Avoid two assets whose folder and file name produce the same auto-loaded type name.

We check this so that you[###]
"""); }
  @Test void errAssetAutoloadNameCollisionSameHandler(@TempDir Path tmp){ autoloadErr(tmp, "_assets", """
_assets/foo.png
iii
1
jjj
_assets/foo.jpg
iii
2
""", """
Invalid path in this project folder.

Root: [###]
Path: "_assets/foo.png"

What went wrong
- Auto-loading both of these files would produce two declarations of the same type name.
  Name 1: "fear:/_assets/foo.jpg"
  Name 2: "fear:/_assets/foo.png"
  Reason: Both would auto-load as the type "Foo".

How to fix
- Rename one of them so they are clearly distinct.
- Avoid two assets whose folder and file name produce the same auto-loaded type name.

We check this so that you[###]
"""); }
  @Test void okAssetAutoloadNoCollisionForDistinctNames(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_assets/foo.txt
iii
hello
jjj
_assets/bar.txt
iii
world
""");
    var base= new RealSourceOracleWithZip(root);
    var res= SourceOracleWithAutoload.of(base, "_assets", TName::s);
    var generated= res.newRefs().getFirst().loadString();
    utils.Err.strCmp("[###]Foo: base.TxtFile{[###]", generated);
    utils.Err.strCmp("[###]Bar: base.TxtFile{[###]", generated);
  }
  @Test void okAssetAutoloadOriginalFileNameIsTheBareFileName(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_assets/foo.txt
iii
hello
jjj
_assets/z.zip/sub/bar.txt
iii
world
""");
    var base= new RealSourceOracleWithZip(root);
    var res= SourceOracleWithAutoload.of(base, "_assets", TName::s);
    var generated= res.newRefs().getFirst().loadString();
    utils.Err.strCmp("[###].originalFileName: base.Str -> \"foo.txt\";[###]", generated);
    utils.Err.strCmp("[###].originalFileName: base.Str -> \"bar.txt\";[###]", generated);
  }
  @Test void anAutoloadedTypeIsInTheGroupOfTheFolderHoldingItsFile(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_assets/foo.txt
iii
hello
jjj
_assets/icons/small/bar.txt
iii
world
jjj
_assets/z.zip/baz.txt
iii
zip
jjj
_assets/z.zip/beer/qux.txt
iii
in a folder of the zip
""");
    var base= new RealSourceOracleWithZip(root);
    var generated= SourceOracleWithAutoload.of(base, "_assets", TName::s).newRefs().getFirst().loadString();
    utils.Err.strCmp("""
Foo: base.TxtFile{[###]
//@Group "small"
IconsSmallBar: base.TxtFile{[###]
//@Group "z"
ZBaz: base.TxtFile{[###]
//@Group "beer"
ZBeerQux: base.TxtFile{[###]""", generated);
  }
  @Test void aFolderNamedPublicOrPrivateIsAGroupLikeAnyOtherAndAPrivateAutoloadedTypeHasNoGroupLine(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_assets/_x/public/k.txt
iii
hello
jjj
_assets/private/key.txt
iii
world
jjj
_assets/public/small/dot.txt
iii
dot
jjj
_assets/z.zip/private/deep.txt
iii
zip
""");
    var base= new RealSourceOracleWithZip(root);
    var generated= SourceOracleWithAutoload.of(base, "_assets", TName::s).newRefs().getFirst().loadString();
    utils.Err.strCmp("""
_XPublicK: base.TxtFile{[###]
  .originalFileName: base.Str -> "k.txt";
}
//@Group "private"
PrivateKey: base.TxtFile{[###]
  .originalFileName: base.Str -> "key.txt";
}
//@Group "small"
PublicSmallDot: base.TxtFile{[###]
  .originalFileName: base.Str -> "dot.txt";
}
//@Group "private"
ZPrivateDeep: base.TxtFile{[###]""", generated);
  }
  @Test void okBaseAssetAutoload(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_rank_base000.fear
iii

jjj
icons/conflict.png
iii
1
jjj
icons/conflict.ico
iii
2
""");
    var base= new RealSourceOracleWithZip(root);
    var res= SourceOracleWithAutoload.ofBase(base);
    utils.Err.strCmp("""
//@Group "icons"
IconsConflict: ImageFile{
  .path: Str -> "fear:/_base/icons/conflict.png";
  .diskPath: Str -> "icons/conflict.png";
  .originalFileName: Str -> "conflict.png";
}
""", res.newRefs().getFirst().loadString());
    assertEquals(List.of("fear:/_rank_base000.fear", "fear:/_base/.autoloaded_assets.fear"), res.sources(base.allFiles()).stream().map(Ref::fearPath).toList());
  }
  @Test void okAllFilesSortedByFearPath(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/a/b.fear
iii
B
jjj
_pkg/a_b.fear
iii
C
jjj
_pkg/a.fear
iii
A
""");
    assertEquals(List.of("fear:/_pkg/a.fear", "fear:/_pkg/a/b.fear", "fear:/_pkg/a_b.fear"), new RealSourceOracleWithZip(root).allFiles().stream().map(Ref::fearPath).toList());
  }
  @Test void okAssetAutoloadKeyedByTypeName(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/a.fear
iii
A
jjj
_pkg/icons/foo.png
iii
1
jjj
_pkg/z.zip/in/bar.png
iii
2
jjj
_pkg/notes.txt
iii
3
""");
    var res= SourceOracleWithAutoload.of(new RealSourceOracleWithZip(root), "_pkg", TName::s);
    utils.Err.strCmp("""
IconsFoo _pkg/icons/foo.png
Notes _pkg/notes.txt
ZInBar _pkg/z.zip//in/bar.png
""", Join.of(res.autoloadedAssets().entrySet().stream().map(e -> e.getKey()+" "+e.getValue()), "", "\n", "\n", ""));
  }
  @Test void okAssetAutoloadOfAZippedProject(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
hello.zip/hello.fearless
iii

jjj
hello.zip/_pkg/a.fear
iii
A
jjj
hello.zip/_pkg/icons/foo.png
iii
1
jjj
hello.zip/_pkg/y.zip/z.zip/in/bar.png
iii
2
""");
    var res= SourceOracleWithAutoload.of(new RealSourceOracleWithZip(root), "_pkg", TName::s);
    utils.Err.strCmp("""
IconsFoo .//_pkg/icons/foo.png
YZInBar .//_pkg/y.zip//z.zip//in/bar.png
""", Join.of(res.autoloadedAssets().entrySet().stream().map(e -> e.getKey()+" "+e.getValue()), "", "\n", "\n", ""));
  }
  @Test void okSvgAutoload(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/a.fear
iii
A
jjj
_pkg/icons/foo_bar.svg
iii
1
""");
    var res= SourceOracleWithAutoload.of(new RealSourceOracleWithZip(root), "_pkg", TName::s);
    utils.Err.strCmp("""
//@Group "icons"
IconsFooBar: base.SvgFile{
  .path: base.Str -> "fear:/_pkg/icons/foo_bar.svg";
  .diskPath: base.Str -> "_pkg/icons/foo_bar.svg";
  .originalFileName: base.Str -> "foo_bar.svg";
}
""", res.newRefs().getFirst().loadString());
  }
  @Test void okImageAssetByTypeName(@TempDir Path tmp){
    var root= tmp.resolve("root");
    var std= tmp.resolve("std");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/a.fear
iii
A
jjj
_a/icons/foo.png
iii
1
jjj
_b/x.zip/y.zip/bar.png
iii
2
jjj
_b/icons/notes.txt
iii
4
""");
    FsDsl.materialize(std, """
_rank_base000.fear
iii

jjj
icons/conflict.png
iii
3
jjj
icons/animal/kiwi_sleeping.svg
iii
5
jjj
icons/animal_kiwi/big.jpg
iii
6
jjj
icons/notes.txt
iii
7
""");
    var src= new RealSourceOracleWithZip(root);
    Fs.ofV(() -> Fs.setLastModifiedTime(std.resolve("icons/conflict.png"), FileTime.fromMillis(System.currentTimeMillis()+3_600_000)));
    Function<String,String> asset= n -> ""+SourceOracleWithAutoload.imageAsset(src, std, new TName(n, 0, Pos.unknown));
    utils.Err.strCmp("""
Optional[_a/icons/foo.png]
Optional[_b/x.zip//y.zip//bar.png]
Optional[icons/conflict.png]
Optional[icons/animal/kiwi_sleeping.svg]
Optional[icons/animal_kiwi/big.jpg]
Optional.empty
Optional.empty
Optional.empty
Optional.empty
Optional.empty
Optional.empty
Optional.empty
""", Join.of(Stream.of("a.IconsFoo", "b.XYBar", "base.IconsConflict", "base.IconsAnimalKiwiSleeping", "base.IconsAnimalKiwiBig", "a.Foo", "a.A", "base.Str", "b.IconsNotes", "base.IconsNotes", "base.IconsAnimal", "base.Conflict").map(asset), "", "\n", "\n", ""));
  }
  // A .fear file with invalid UTF-8 bytes fails loudly (Files.readString is strict) when
  // read directly off disk. The same bytes, read through a zip entry, must fail the same
  // way: FrontendLogicMain.of calls Ref.loadString() on every source file regardless of
  // whether it came from disk or from inside a zip, so silently swallowing the invalid
  // bytes into U+FFFD instead of failing would feed corrupted source text to the parser.
  @Test void errZipEntryInvalidUtf8MatchesDiskEntry(@TempDir Path tmp) throws Exception{
    byte[] bad= {(byte)0xFF, (byte)0xFE, 'X'};
    var diskRoot= tmp.resolve("disk").toAbsolutePath().normalize();
    UserError.root = diskRoot;
    Fs.createDirectories(diskRoot.resolve("_pkg"));
    Fs.write(diskRoot.resolve("_pkg/a.fear"), bad);
    var diskRef= OneOr.of("one fear:/_pkg/a.fear", new RealSourceOracleWithZip(diskRoot).allFiles().stream()
      .filter(r -> r.fearPath().equals("fear:/_pkg/a.fear")));
    utils.Err.strCmp("""
[###]Path: "_pkg/a.fear"

This file is not valid UTF-8 text.
The first invalid byte sequence is on line 1, at byte offset 0 (counting from zero).
[###]""", assertThrows(UserError.class, diskRef::loadString).getMessage());
    var zipRoot= tmp.resolve("zip").toAbsolutePath().normalize();
    UserError.root = zipRoot;
    Fs.createDirectories(zipRoot.resolve("_pkg"));
    var bytes= new ByteArrayOutputStream();
    try (var zos= new ZipOutputStream(bytes)){
      zos.putNextEntry(new ZipEntry("a.fear"));
      zos.write(bad);
      zos.closeEntry();
    }
    Fs.write(zipRoot.resolve("_pkg/z.zip"), bytes.toByteArray());
    var zipRef= OneOr.of("one fear:/_pkg/z/a.fear", new RealSourceOracleWithZip(zipRoot).allFiles().stream()
      .filter(r -> r.fearPath().equals("fear:/_pkg/z/a.fear")));
    utils.Err.strCmp("""
[###]Path: "_pkg/z/a.fear"

This file is not valid UTF-8 text.
The first invalid byte sequence is on line 1, at byte offset 0 (counting from zero).
[###]""", assertThrows(UserError.class, zipRef::loadString).getMessage());
  }
  @Test void aFileNewerThanSinceIsRefusedWhenRead(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/a.fear
iii
A:{}
jjj
_pkg/z.zip/b.fear
iii
B:{}
""");
    var t= System.currentTimeMillis()+60_000;
    var oracle= new RealSourceOracleWithZip(root, new Since(t, "hello"));
    Fs.setLastModifiedTime(root.resolve("_pkg/a.fear"), FileTime.fromMillis(t));
    Fs.setLastModifiedTime(root.resolve("_pkg/z.zip"), FileTime.fromMillis(t));
    for (var r : oracle.allFiles()){ r.loadString(); }
    for (var f : List.of("_pkg/a.fear", "_pkg/z.zip")){ Fs.setLastModifiedTime(root.resolve(f), FileTime.fromMillis(t+1)); }
    for (var r : oracle.allFiles()){
      utils.Err.strCmp("Some files inside the project \"hello\" were updated while the project was compiling.", assertThrows(UserError.class, r::loadString).getMessage());
    }
  }
  @Test void aZipBrokenAfterSinceIsRefusedAsUpdated(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/z.zip/b.fear
iii
B:{}
""");
    var t= System.currentTimeMillis()+60_000;
    var zipRef= OneOr.of("one zip entry", new RealSourceOracleWithZip(root, new Since(t, "hello")).allFiles().stream());
    Fs.writeUtf8(root.resolve("_pkg/z.zip"), "not a zip");
    Fs.setLastModifiedTime(root.resolve("_pkg/z.zip"), FileTime.fromMillis(t+1));
    utils.Err.strCmp("Some files inside the project \"hello\" were updated while the project was compiling.", assertThrows(UserError.class, zipRef::loadString).getMessage());
  }
  @Test void aZipNewerThanSinceIsRefusedWhenListed(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/z.zip/b.fear
iii
B:{}
""");
    var since= new Since(System.currentTimeMillis()-60_000, "hello");
    utils.Err.strCmp("Some files inside the project \"hello\" were updated while the project was compiling.", assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root, since)).getMessage());
  }
  @Test void aFileGoneAfterSinceIsRefusedWhenRead(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    FsDsl.materialize(root, """
_pkg/a.fear
iii
A:{}
""");
    var ref= OneOr.of("one file", new RealSourceOracleWithZip(root, new Since(System.currentTimeMillis()+60_000, "hello")).allFiles().stream());
    Fs.ofV(() -> Fs.delete(root.resolve("_pkg/a.fear")));
    utils.Err.strCmp("Some files inside the project \"hello\" were updated while the project was compiling.", assertThrows(UserError.class, ref::loadString).getMessage());
  }
  @Test void theNameOfAnEmptyFolderInsideAHiddenFolderIsChecked(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.writeUtf8(root.resolve("_pkg").resolve("_rank_app.fear"), "");
    Fs.ensureDir(root.resolve(".x").resolve("a".repeat(240)));
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
    Fs.ensureDir(root.resolve(".x").resolve("b".repeat(250)));
    utils.Err.strCmp("[###]The path is longer than 250 "+unit+"[###]", assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root)).getMessage());
  }
  @Test void aHiddenPathMayHave250Characters(@TempDir Path tmp){
    var root= tmp.resolve("root").toAbsolutePath().normalize();
    UserError.root = root;
    Fs.writeUtf8(root.resolve("_pkg").resolve("_rank_app.fear"), "");
    Fs.writeUtf8(root.resolve(".x").resolve("a".repeat(240)+".txt"), "");
    assertEquals(1, new RealSourceOracleWithZip(root).allFiles().size());
    Fs.writeUtf8(root.resolve(".x").resolve("b".repeat(250)+".txt"), "");
    utils.Err.strCmp("[###]The path is longer than 250 "+unit+"[###]", assertThrows(UserError.class, () -> new RealSourceOracleWithZip(root)).getMessage());
  }
}
