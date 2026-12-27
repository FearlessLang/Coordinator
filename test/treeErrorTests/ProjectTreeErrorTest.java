package treeErrorTests;

import realSourceOracle.Since;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import coordinator.Coordinator;
import tools.SourceOracle;
import userMessages.Report;

/// The project layout errors: no package folder, ambiguous package folder, and the
/// rank file rules. All of them are decided from the file NAMES alone, before anything
/// is read or written, so an in memory SourceOracle is enough to reach every one of
/// them and no temporary folder is needed.
/// mapConflict is the one exception: it needs the rank files to be parsed, so its two
/// files carry real "map .. as .. in ..;" directives.
final class ProjectTreeErrorTest{
  static{ utils.Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  static final Path fakeRoot= Path.of("unused", "project", "root");
  /// Runs the coordinator over an in memory project made of the given
  /// path/content pairs, and returns the message of the error it fails with.
  static String errMsg(String... pathThenContent){
    assert pathThenContent.length % 2 == 0;
    var b= SourceOracle.debugBuilder();
    for (int i= 0; i<pathThenContent.length; i += 2){
      b.putURI(URI.create(SourceOracle.root+pathThenContent[i]), pathThenContent[i+1]);
    }
    var oracle= b.build();
    var c= new Coordinator(){
      @Override public SourceOracle sourceOracle(Path path, Since since){ return oracle; }
    };
    try{ c.checkPackages(fakeRoot); }
    catch (userMessages.UserError e){ return e.getMessage(); }
    return fail("Expected an error, but the project was accepted");
  }
  static void runErr(String expected, String... pathThenContent){
    utils.Err.strCmp(expected, errMsg(pathThenContent));
  }
  @Test void noPackageSegment(){ runErr("""
This file must be placed inside a package.
File:
  "fear:/src/foo.fear"

Each ".fear" file must be under exactly one folder whose name starts with "_".
That folder name, without the leading "_", defines the package name.
[###]
""",
    "src/foo.fear", ""); }
  @Test void ambiguousPackageSegment(){ runErr("""
This path contains more than one folder whose name starts with "_":
  "fear:/src/_shop/_cart/item.fear"

Candidates:
- "_shop"
- "_cart"

Exactly one "_pkg" folder must define the package.
[###]
Is "bar.fear" in package "bla" or in package "beer"?
[###]
""",
    "src/_shop/_cart/item.fear", ""); }
  @Test void aDeviceNameIsNotAPackageName(){
    for (var name : tools.Fs.winReserved){ runErr("""
This folder does not name a valid package.
Folder:
  "fear:/src/_%s"

Package name: "%s"
[###]
""".formatted(name, name),
      "src/_"+name+"/_rank_app999.fear", ""); }
  }
  @Test void aNameHoldingADeviceNameIsAPackageName(){
    for (var name : List.of("con1", "nul_", "com", "com0", "com10", "lpt", "console")){ runErr("""
Missing rank file for a package.

Package:
  "%s"
[###]
""".formatted(name),
      "src/_"+name+"/foo.fear", ""); }
  }
  @Test void emptyPackageName(){ runErr("""
This folder does not name a valid package.
Folder:
  "fear:/src/_"

Package name: ""

A folder whose name starts with "_" defines a package: the name after the "_"
is the package name. It must start with a lowercase letter, then use only
lowercase letters (a-z), digits (0-9) and underscore (_), and must not be a
Windows reserved device name: "con", "prn", "aux", "nul", "com1".."com9",
"lpt1".."lpt9".

Valid examples:
  "_bla" is the package "bla"
  "_my_pkg2" is the package "my_pkg2"
  "_console" is the package "console"
""",
    "src/_/foo.fear", ""); }
  @Test void packageNameStartingWithADigit(){ runErr("""
This folder does not name a valid package.
Folder:
  "fear:/src/_1abc"

Package name: "1abc"
[###]
""",
    "src/_1abc/foo.fear", ""); }
  @Test void missingRankFile(){ runErr("""
Missing rank file for a package.

Package:
  "bla"

Each package folder must contain exactly one file whose name follows this pattern:
  "_rank_<rankName>.fear"
[###]
""",
    "src/_bla/foo.fear", ""); }
  @Test void multipleRankFiles(){ runErr("""
Multiple rank files for the same package.
Package:
  "bla"

Rank files:
  "fear:/src/_bla/_rank_app.fear"
  "fear:/src/_bla/_rank_core.fear"

Each package must contain exactly one rank file.
""",
    "src/_bla/_rank_app.fear", "",
    "src/_bla/_rank_core.fear", ""); }
  @Test void malformedRankFileName(){ runErr("""
Malformed rank file name.
File:
  "fear:/src/_bla/_rank_bogus.fear"

Each package folder must contain exactly one file whose name follows this pattern:
  "_rank_<rankName>.fear"
[###]
""",
    "src/_bla/_rank_bogus.fear", ""); }
  @Test void aMalformedRankFileNameTakesPriorityOverMultipleRankFiles(){ runErr("""
Malformed rank file name.
File:
  "fear:/src/_bla/_rank_bogus.fear"

Each package folder must contain exactly one file whose name follows this pattern:
  "_rank_<rankName>.fear"
[###]
""",
    "src/_bla/_rank_app.fear", "",
    "src/_bla/_rank_bogus.fear", ""); }
  //Two rank files of the SAME rank map the same virtual name to different real
  //packages, so neither can override the other. Reported as a well formedness error.
  @Test void mapConflict(){ runErr("""
Maps of the same rank give package name "a" different folders,
for source code inside folders named "_pkb":
- "map a as _pkb in _pkb;"; written in fear:/_pkd/_rank_app999.fear
- "map a as _pkc in _pkb;"; written in fear:/_pka/_rank_app999.fear

How maps work:
- A rank file can have lines like "map name as _folder in _target;".
- With no map, package name "x" refers to the code inside folders named "_x".
- A map in a rank file of higher rank overrides the maps of lower rank,
  and lists their folders with "instead of".

How to fix it:
- Decide which folder package name "a" refers to,
  for source code inside folders named "_pkb".
- Add one map in a rank file of higher rank
  (typically the rank file of your application),
  with "instead of" listing every folder chosen by the maps of lower rank.
Error 7 WellFormedness
""",
    "_pka/_rank_app999.fear", "map a as _pkc in _pkb;",
    "_pkd/_rank_app999.fear", "map a as _pkb in _pkb;"); }
  @Test void mapConflictListsTwelveMapsAndCountsTheOthers(){ runErr("""
Maps of the same rank give package name "a" different folders,
for source code inside folders named "_pkb":
- "map a as _q10 in _pkb;"; written in fear:/_p10/_rank_app999.fear
- "map a as _q11 in _pkb;"; written in fear:/_p11/_rank_app999.fear
- "map a as _q12 in _pkb;"; written in fear:/_p12/_rank_app999.fear
- "map a as _q13 in _pkb;"; written in fear:/_p13/_rank_app999.fear
- "map a as _q14 in _pkb;"; written in fear:/_p14/_rank_app999.fear
- "map a as _q15 in _pkb;"; written in fear:/_p15/_rank_app999.fear
- "map a as _q16 in _pkb;"; written in fear:/_p16/_rank_app999.fear
- "map a as _q17 in _pkb;"; written in fear:/_p17/_rank_app999.fear
- "map a as _q18 in _pkb;"; written in fear:/_p18/_rank_app999.fear
- "map a as _q19 in _pkb;"; written in fear:/_p19/_rank_app999.fear
- "map a as _q20 in _pkb;"; written in fear:/_p20/_rank_app999.fear
- "map a as _q21 in _pkb;"; written in fear:/_p21/_rank_app999.fear
- ... (2 more)

How maps work:
- A rank file can have lines like "map name as _folder in _target;".
- With no map, package name "x" refers to the code inside folders named "_x".
- A map in a rank file of higher rank overrides the maps of lower rank,
  and lists their folders with "instead of".

How to fix it:
- Decide which folder package name "a" refers to,
  for source code inside folders named "_pkb".
- Add one map in a rank file of higher rank
  (typically the rank file of your application),
  with "instead of" listing every folder chosen by the maps of lower rank.
Error 7 WellFormedness
""", java.util.stream.IntStream.rangeClosed(10, 23)
    .mapToObj(i -> new String[]{"_p"+i+"/_rank_app999.fear", "map a as _q"+i+" in _pkb;"})
    .flatMap(java.util.Arrays::stream).toArray(String[]::new)); }
  @Test void mapToMissingPackage(){ runErr("""
The map refers to the code inside folders named "_bas", but no folder is named "_bas":
- "map a as _bas in _pkb;"; written in fear:/_pka/_rank_app999.fear
Did you mean "_base" ?
Existing folders:
- "_base"
- "_pka"
- "_pkb"
Error 7 WellFormedness
""",
    "_pka/_rank_app999.fear", "map a as _bas in _pkb;",
    "_pkb/_rank_app200.fear", ""); }
  @Test void aPlainResourceFileNamedLikeARankFileIsAlsoAMalformedRankFileName(){
    runErr("""
Malformed rank file name.
File:
  "fear:/src/_bla/_rank_notes.txt"

Each package folder must contain exactly one file whose name follows this pattern:
  "_rank_<rankName>.fear"
[###]
""",
      "src/_bla/_rank_app.fear", "",
      "src/_bla/_rank_notes.txt", "hello"); }
  @Test void basePackageNameIsReserved(){ runErr("""
This folder names a reserved package.
Folder:
  "fear:/src/_base"

Package name: "base"

The package names "base" and "rank" are reserved by Fearless and cannot be used
for a package of a project.

Rename the folder so that the name after the "_" is a different package name.
""",
    "src/_base/foo.fear", ""); }
  @Test void rankPackageNameIsReserved(){ runErr("""
This folder names a reserved package.
Folder:
  "fear:/src/_rank"

Package name: "rank"
[###]
""",
    "src/_rank/foo.fear", ""); }
  @Test void ambiguousPackageSegmentMessageMustNameTheActualCandidates(){
    record FakeRef(String fearPath) implements SourceOracle.Ref{
      @Override public byte[] loadBytes(){ return new byte[0]; }
      @Override public long lastModified(){ return 0; }
      @Override public String toString(){ return fearPath; }
    }
    SourceOracle.Ref file= new FakeRef("fear:/src/x/y/bar.fear"); // deliberately unrelated to the candidates below
    var candidates= List.of("_zzcandidateone", "_zzcandidatetwo");
    var msg= Report.projectAmbiguousPackageSegment(file, candidates).getMessage();
    utils.Err.strCmp("[###]_zzcandidateone[###]", msg);
    utils.Err.strCmp("[###]_zzcandidatetwo[###]", msg);
  }
}
