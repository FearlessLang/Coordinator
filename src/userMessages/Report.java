package userMessages;

import static userMessages.UserError.disp;
import static userMessages.UserError.path;
import static userMessages.UserError.showRel;
import static userMessages.UserError.showZipRel;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import coordinator.MainsInfo;
import core.E.Literal;
import core.LiteralDeclarations;
import core.T;
import core.TName;
import metaParser.Frame;
import metaParser.Message;
import tools.Fs;
import tools.SourceOracle;
import tools.SourceOracle.Ref;
import tools.SourceOracle.RefParent;
import utils.Join;
import utils.Pop;

/// Report: the user gave us something we cannot accept, and can fix it by changing
/// what they gave us. Their file and folder names, their zips, their project layout,
/// their Fearless source.
/// The counterpart is Violation, for when we can no longer do our safe job.
public final class Report{
  //-- the shape of a project-scan message: what is wrong, how to fix it, then the rules
  private static UserError fail(String rel, String wentWrong, String howToFix){
    return directFail("Invalid path in this project folder.\n\n"+rel, "What went wrong\n"+wentWrong+"\n\nHow to fix\n"+howToFix);
  }
  private static UserError directFail(String rel, String msg){
    return new UserError(rel+"\n"+msg+"\n\n"+rulesWall);
  }
  public static final Set<String> allowedMultiDotExts= """
tar.gz
tar.bz2
tar.xz
tar.zst
tar.lz
tar.lz4
d.ts
d.ts.map
js.map
css.map
min.js
min.css
""".lines().collect(Collectors.toCollection(LinkedHashSet::new));
  private static String tickList(Set<String> xs){ return Join.of(xs.stream().map(x -> "`"+x+"`"), "", ", ", ""); }
  private static final String rulesWall= """
We check this so that you do not get surprises later.
Fearless enforces simple, portable names so the same data/repository works on Windows, Linux, and Mac,
and in common tools such as Git/GitHub and file browsers.

While scanning the project, we reject any path that could cause trouble later, including:

- Folder names and file base names must:
  - use only lowercase letters (a-z), digits (0-9), and underscore (_)
  - start with a letter or underscore
  - not use Windows reserved device names: `con`, `prn`, `aux`, `nul`, `com1`..`com9`, `lpt1`..`lpt9`
- Files must:
  - have a single extension "name.ext" with exactly one dot
  - use an extension made of lowercase letters and digits, length 1..16 characters
  - stay within a reasonable total path length of 200 characters
- Folders must not be empty.
- Reserved names:
  - a package name of `base` or `rank` is reserved and cannot be used
  - inside a package, only its own rank file may start with `_rank_`;
    no other file may use that prefix

Exceptions (explicit allowlists)
- A small set of well-known multi-part extensions are allowed:
  %s

Protected paths
Many tools treat names starting with '.' (for example `.gitignore`) as private tool data.
Fearless respects this convention and ignores those files and folders.
But we still require them to be safe to check out using a relaxed set of checks:
  - only the characters from space to ~ (U+0020 to U+007E)
  - no Windows-forbidden characters like < > : " / \\ | ? *
  - no name ending with '.' or a space
  - not using Windows reserved device names
  - no two items in the same folder that differ only by case
  - a total path length of 250 characters
  - a protected folder is not empty, unless it is inside another protected folder
Nothing else about a protected path is checked: a zip inside it is never opened.
Inside a zip file that Fearless opens, no name starts with '.'.

Other rules (everywhere)
- Symbolic links/junctions/mount points are not allowed.
- Only normal files and folders are allowed.
""".formatted(tickList(allowedMultiDotExts));
  //-- the project folder itself
  public static UserError launchPathNotFound(Path given){ return new UserError("""
Nothing exists at the given path.

Path:
%s

Start Fearless on an existing project folder, or on a file inside one.
""".formatted(path(given.toString())));
  }
  public static String mainsStopped(String mainClass, int exitCode){
    return "The mains of package "+disp(mainClass.substring(1, mainClass.lastIndexOf('.')))+" did not finish: the process running them ended with exit code "+exitCode+".\n";
  }
  public static UserError fileNamesNotUtf8(String encoding){ return new UserError("""
Fearless was started with file names read as %s.

Fearless reads file names as UTF-8. On Linux the locale of a program decides how
it reads them, and the locale of this start is not a UTF-8 one (for example
LANG=C). The launchers Fearless installs set it; from a terminal, start Fearless
with a UTF-8 locale, for example:
  LC_ALL=C.UTF-8 <the command you used>
""".formatted(encoding));
  }
  public static UserError installationNotUtf8(Path folder){ return new UserError("""
Fearless cannot start a program from this installation.

Folder:
%s

A Fearless program reads file names as UTF-8, and it finds the Java runtime
and the code of Fearless through the name of this folder. This system writes
file names in %s, and the bytes naming this folder are not valid UTF-8,
so the program would look for a folder that does not exist.

Move Fearless to a folder whose path uses only ASCII characters.
""".formatted(path(folder.toString()), System.getProperty("sun.jnu.encoding")));
  }
  public static UserError rootNotDirectory(){
    return fail(".",
      "- The project root is not a folder.",
      "- Start Fearless on the Fearless project folder.");
  }
  public static UserError emptyDirectory(Path kid){
    return directFail(showRel(kid), """
This folder is empty.
Different systems handle empty folders differently,
and they may not be supported by compression tools (zip)
or version control systems (git).
""");}
  public static UserError dateInTheFuture(Path kid, boolean folder, long t, long now){
    return new UserError(showRel(kid)+"\nThis "+(folder ? "folder" : "file")+" is dated "+future(t, now)+"""
Fearless decides what needs compiling by comparing the modification dates of the files and of the folders,
so a file or a folder dated in the future would make the later edits look older than the last compile.
This usually comes from a computer whose clock is wrong, from a shared or network folder
whose clock is ahead, or from unpacking an archive made in another time zone.
"""+(folder ? "Add and remove a file in the folder" : "Save the file again")+", or correct the clock of this computer.\n");}
  public static UserError fixLeftNoEntry(Path folder){
    return new UserError(folder+"\n"+"""
This project folder holds no file after Fix.
A project folder with no file can not be repaired.
""");}
  public static UserError notUtf8(Ref kid, long line, int offset){
    return new UserError(showRel(kid)+"\nThis file is not valid UTF-8 text.\nThe first invalid byte sequence is on line "+line+", at byte offset "+offset+" (counting from zero).\n"+"""
Fearless reads the source files of a project as UTF-8 text.
Save the file again as UTF-8, or remove it from the project folder.
""");}
  public static UserError zipEntryDateInTheFuture(Path diskZip, List<String> steps, String entryName, long t, long now){
    return new UserError(showZipRel(diskZip, steps, entryName)+"\nThis zip entry is dated "+future(t, now)+"""
A zip entry dated more than one day in the future usually comes from a computer
whose clock was wrong when the zip was made.
Make the zip again from files with the correct dates, or correct the clock of this computer.
""");}
  public static UserError zipProtectedEntryName(Path diskZip, List<String> steps, String entryName){
    return directFail(showZipRel(diskZip, steps, entryName), """
A segment of the name of this zip entry starts with a dot.
In a folder, Fearless ignores the names starting with a dot.
In a zip file, every entry is part of the project, so no name starts with a dot.
Remove this entry from the zip, or rename it.
""");}
  public static UserError zipCanNotBeRead(Path diskZip, List<String> steps, String reason){
    return directFail(showZip(diskZip, steps), "This zip file can not be read: "+reason+"\n"+"""
Fearless reads a zip file whose entries are stored or deflated, are not encrypted,
and have the content that their checksum declares.
This usually comes from a zip file that was cut short while it was copied or downloaded,
or from a zip file made with an unusual tool or option.
Make the zip again.
""");}
  public static UserError zipCentralDirectory(Path diskZip, List<String> steps){
    return directFail(showZip(diskZip, steps), """
The list of entries at the end of this zip file does not match the entries of this zip file.
A zip file holds its entries one after the other, and then a list of all of them.
The list must hold exactly the names of the entries, and must give for each entry
the same compression method, sizes, checksum, date and time that the entry itself gives.
Some tools read the entries and some tools read the list, so this zip file shows different content in different tools.
This usually comes from a zip file that was cut short while it was copied or downloaded.
Make the zip again.
""");}
  private static String future(long t, long now){
    var ahead= Duration.ofMillis(t-now);
    return dateOf(t)+",\n"+ahead.toHours()+"h "+ahead.toMinutesPart()+"m "+ahead.toSecondsPart()+"s after the current time of this computer, "+dateOf(now)+".\n";
  }
  private static String dateOf(long t){ return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault())); }
  //-- visible names
  public static UserError pathTooLong(RefParent kid, int limit){
    return fail(showRel(kid),
      "- The path is longer than "+limit+(Fs.isWindows() ? " characters.\n" : " bytes in UTF-8.\n")
    +"  Long paths often fail on Windows and in some tools.",
      "- Shorten folder/file names, or move this content closer to the project root."
    );
  }
  public static UserError symlinkForbidden(Path kid){
    return fail(showRel(kid),
      "- This path is a symbolic link/junction/mount point.\n"
    +"  Symbolic links/junctions/mount points behave differently across systems and tools,\n  so we forbid them.",
      "- Replace the symbolic link/junction/mount point with a real file/folder.\n"
    +"- If you need the linked content, copy it into the repository."
    );
  }
  public static UserError onlyRegularFilesAndDirs(Path kid){
    return fail(showRel(kid),
      "- This path is not a normal file or folder.",
      "- Remove it from the project folder.\n"
    +"- Keep only normal files and folders here."
    );
  }
  public static UserError needsExtension(RefParent kid){
    return fail(showRel(kid),
      "- This file has no extension.\n"
    +"  A visible file is named like \"name.ext\": a name, a dot and an extension.",
      "- Rename it to have an extension (example: \"foo.txt\", \"source.fear\").\n"
    +"- Or move it into a folder whose name starts with \".\", which Fearless ignores."
    );
  }
  public static UserError visibleMustStartWithLetterOrUnderscore(RefParent kid){
    return fail(showRel(kid),
      "- A visible folder/file name starts with an invalid character.\n"
    +"  Visible names must start with a lowercase letter (a-z) or underscore (_).",
      "- Rename it to start with a-z or _.\n"
    +"  Examples: \"foo\", \"_tmp\", \"foo1\"."
    );
  }
  public static UserError visibleInvalidChar(RefParent kid, char c){
    return fail(showRel(kid),
      "- A visible folder/file name contains an unsupported character: "+Message.displayChar(c)+".\n"
    +"  Visible names may use only lowercase letters (a-z), digits (0-9), and underscore (_).",
      "- Rename it to use only lowercase letters, digits, and underscores.\n"
    +"  Examples: \"foo_bar2\", \"src1\", \"_cache\"."
    );
  }
  public static UserError visibleNameTooLong(RefParent kid){
    return fail(showRel(kid),
      "- A visible folder/file name is longer than 191 characters before its extension.",
      "- Rename it to a shorter name."
    );
  }
  public static UserError windowsReservedName(RefParent kid){
    return fail(showRel(kid),
      "- A visible folder/file name is reserved on Windows (device name).\n"
    +"  Even if you add an extension, Windows treats it as the same reserved name.",
      "- Rename the folder/file so its base name is not a Windows device name.\n"
    +"  Reserved device name: \"con\", \"prn\", \"aux\", \"nul\", \"com1\"..\"com9\", \"lpt1\"..\"lpt9\"."
    );
  }
  public static UserError missingExtension(RefParent kid){
    return fail(showRel(kid),
      "- The file name ends with a dot.\n"
    +"  That means the extension is missing.",
      "- Rename it to \"name.ext\" with one dot.\n"
    +"  Example: change \"foo.\" to \"foo.txt\"."
    );
  }
  public static UserError multiDotExtNotAllowed(RefParent kid){
    return fail(showRel(kid),
      "- This file name has more than one dot in the extension part.\n"
    +"  Most files must use exactly one dot: \"name.ext\".",
      "- Rename it to use a single extension, OR\n"
    +"- Rename it to use a well-known multi-part extension (example: \"tar.gz\")."
    );
  }
  public static UserError extLenMustBe1To16(RefParent kid){
    return fail(showRel(kid),
      "- The file extension is too long.\n"
    +"  Extensions must be 1..16 characters.",
      "- Use a shorter extension (1..16 characters), using only lowercase letters and digits."
    );
  }
  public static UserError extInvalidChar(RefParent kid, char c){
    return fail(showRel(kid),
      "- The file extension contains an unsupported character: "+Message.displayChar(c)+".\n"
    +"  Extensions may use only lowercase letters (a-z) and digits (0-9).",
      "- Rename the file to use an extension made only of lowercase letters and digits.\n"
    +"  Examples: \".txt\", \".fear\", \".md\", \".tar.gz\"."
    );
  }
  private static String listed(String label, RefParent r){ return "  "+label+":\n  "+showRel(r).replace("\nPath:", "\n  Path:")+"\n"; }
  public static UserError zipNameClashes(RefParent zipKid, RefParent otherKid, String other){
    return fail(showRel(zipKid),
      "- A zip file and a "+other+" share the same base name.\n"
    +listed("Zip file", zipKid)
    +listed(Character.toUpperCase(other.charAt(0))+other.substring(1), otherKid)
    +"  Fearless expands each zip file into a folder named after it (without the\n"
    +"  \".zip\"); that folder would have the exact same name as this "+other+".",
      "- Rename one of them, or move/rename the zip file, so this name is no longer\n"
    +"  produced twice."
    );
  }
  //-- protected ("dot") names: ignored by Fearless, but still checked out by other tools
  public static UserError invisibleOnlyRegularFilesAndDirs(Path kid){
    return fail(showRel(kid),
      "- This protected path is not a normal file or folder.",
      "- Remove it, and keep only normal files and folders."
    );
  }
  public static UserError invisibleNoTrailingDotOrSpace(RefParent kid, String name){
    return fail(showRel(kid),
      "- A protected name segment ends with a dot or a space.\n"
    +"  Some systems/tools trim these, which causes collisions.\n"
    +"  Bad segment: "+disp(name),
      "- Rename the segment so it does not end with '.' or space."
    );
  }
  public static UserError invisibleOnlyAscii(RefParent kid, int cp, String name){
    return fail(showRel(kid),
      "- A protected name segment contains a character that is not printable ASCII.\n"
    +"  Character: "+Message.displayChar(cp)+"\n"
    +"  Segment: "+disp(name)+"\n"
    +"  Protected names may use only the characters from space to ~ (U+0020 to U+007E).",
      "- Rename the segment to remove the character."
    );}
  public static UserError invisibleNoWindowsBadChars(RefParent kid, char bad, String name){
    return fail(showRel(kid),
      "- A protected name segment contains a character that Windows forbids.\n"
    +"  Bad char: `"+bad+"`\n"
    +"  Segment: "+disp(name),
      "- Rename the segment to remove Windows-forbidden characters.\n"
    +"  Forbidden on Windows: < > : \" / \\ | ? *"
    );
  }
  public static UserError invisibleWindowsReservedDeviceName(RefParent kid, String base, String name){
    return fail(showRel(kid),
      "- A protected name segment uses a Windows reserved device name.\n"
    +"  Bad base: "+disp(base)+" in segment: "+disp(name),
      "- Rename it so the base name is not a Windows device name.\n"
    +"  Reserved device name: \"con\", \"prn\", \"aux\", \"nul\", \"com1\"..\"com9\", \"lpt1\"..\"lpt9\", \"conin$\", \"conout$\"."
    );
  }
  public static UserError invisibleSiblingNamesCollide(RefParent kid, String prev, String name){
    return fail(showRel(kid),
      "- Two protected names in the same folder collide.\n"
    +"  Name 1: "+disp(prev)+"\n"
    +"  Name 2: "+disp(name)+"\n"
    +"  Reason: Names differ only by case.",
      "- Rename one of them so they are clearly distinct.\n"
    +"- Avoid differences that are only case changes."
    );
  }
  //-- auto-loaded assets
  public static UserError autoloadedNamesCollide(RefParent kid, String prev, String name, String typeName){
    return fail(showRel(kid),
      "- Auto-loading both of these files would produce two declarations of the same type name.\n"
    +"  Name 1: "+disp(prev)+"\n"
    +"  Name 2: "+disp(name)+"\n"
    +"  Reason: Both would auto-load as the type "+disp(typeName)+".",
      "- Rename one of them so they are clearly distinct.\n"
    +"- Avoid two assets whose folder and file name produce the same auto-loaded type name."
    );
  }
  public static UserError autoloadedNameNotAType(RefParent kid, String typeName){
    return fail(showRel(kid),
      "- Auto-loading this file would declare a type called "+disp(typeName)+".\n"
    +"  That is not a Fearless type name: after any leading underscores, a type name\n"
    +"  must start with an uppercase letter.",
      "- Rename the file so that its name starts with a letter.\n"
    +"  Examples: \"my_notes.txt\" auto-loads as \"MyNotes\", \"_notes.txt\" as \"_Notes\"."
    );
  }
  //-- zips, which we read as if they were folders
  public static UserError zipBadEntryName(Path diskZip, List<String> steps, String entryName){
    return directFail(showZipRel(diskZip, steps, entryName),
"There is a zip entry named "+disp(entryName)+"""
\nThis entry name cannot be handled safely and consistently across systems and tools.

Invalid entry names (based on the exact text of the entry name):
- empty name: some tools ignore it, others reject the archive
- name starts with "/" (example: "/a.fear"): dangerous, some tools may unpack it outside the destination (zip slip)
- name contains "//" (example: "a//b.txt"): confusing, there is nothing between the two "/" characters, and tools disagree on the real location
- name is "." or "..", or starts with "./" or "../", or contains "/./" or "/../", or ends with "/." or "/.."
  (examples: "../a", "a/../b", "./a", "a/./b", "a/..", "a/."):
  dangerous, can escape the zip when unpacked (zip slip)
- name contains special or invisible characters: may be changed, hidden, or lost
""");
  }
  public static UserError zipDuplicateEntryName(Path diskZip, List<String> steps, String entryName){
    return directFail(showZipRel(diskZip, steps, entryName),
      "This zip contains more than one entry called "+disp(entryName)+".\n"
     +"Different tools disagree on which one should be used.\n"
     +"Using it may even mean that different content is seen in different moments.\n(Schizophrenic ZIP file)");
  }
  public static UserError zipFileUsedAsDirectory(Path diskZip, List<String> steps, String entryName, String nestedEntryName){
    return directFail(showZipRel(diskZip, steps, entryName),
      "This zip contains an entry called "+disp(entryName)+",\n"
     +"and also this other entry nested under it, as if it were a folder:\n"
     +"  "+disp(nestedEntryName)+"\n"
     +"\n"
     +"An entry cannot be both a file and a folder in the same zip.\n"
     +"Different tools disagree on which one should be used: some show the file and\n"
     +"hide what is nested under it, others expand it as a folder and hide the file.");
  }
  public static UserError zipNameClashesWithFolder(Path diskZip, List<String> steps, String entryName, String folderEntryName){
    return directFail(showZipRel(diskZip, steps, entryName),
      "This zip contains a zip entry called "+disp(entryName)+",\n"
     +"and also this other entry, in a folder with the same base name:\n"
     +"  "+disp(folderEntryName)+"\n"
     +"\n"
     +"Fearless expands each zip file into a folder named after it (without the\n"
     +"\".zip\"); the content of the zip entry would be mixed with the content of\n"
     +"that folder.");
  }
  public static UserError zipNestingTooDeep(Path diskZip, List<String> steps){
    return directFail(showZip(diskZip, steps), """
Too many layers of nested zips.
We explored %s layers and there was still more.
Different systems handle very nested zips differently; overall if
recursively unzipped, it would clearly go over the OS path length limit.
""".formatted(steps.size()));}
  //Reached when reading THIS ONE entry exhausted the memory of the whole program,
  //so the size we could report is exactly the size we could not measure.
  public static UserError zipEntryTooBig(Path diskZip, List<String> steps, String entryName){
    return directFail(showZipRel(diskZip, steps, entryName), """
This zip entry is too big to read.
Fearless ran out of memory while unpacking this single entry.
A zip entry can be much bigger unpacked than it looks inside the zip,
sometimes thousands of times bigger, and we can only check content we can hold.
Remove this entry from the zip, or store its content as normal files instead.
""");}
  public static UserError zipTooBig(Path diskZip){
    return directFail(showZip(diskZip, List.of()), """
This zip file has more than 2147483639 bytes.
Fearless reads a zip file of at most 2147483639 bytes.
Split the content into more zip files, or store the content as normal files instead.
""");}
  public static UserError zipEntryNameNotUtf8(Path diskZip, List<String> steps){
    return directFail(showZip(diskZip, steps), """
An entry name of this zip is not UTF-8 text.
Tools read such a name in different encodings, so the same entry may get a different name on each system.
""");}
  public static UserError zipNoEntries(Path diskZip, List<String> steps){
    return directFail(showZip(diskZip, steps), """
This zip file contains no entries.
This is most likely a mistake.
""");}
  public static UserError zipNotAZip(Path diskZip, List<String> steps){
    return directFail(showZip(diskZip, steps), """
This file is named as a zip file, but its content is not a zip file.
A zip file starts with its first entry, or with the zip end record if it has no entries.
Other kinds of files renamed to ".zip", files saved from a web page, and self extracting
archives with a program in front of the zip are not zip files.
Fearless expands each zip file into a folder: rename this file if it is not meant to be a zip.
""");}
  private static String showZip(Path diskZip, List<String> steps){
    if (steps.isEmpty()){ return showRel(UserError.root.relativize(diskZip)); }
    return showZipRel(diskZip, Pop.right(steps), steps.getLast());
  }
  public static UserError zipEmptyDirectoryEntry(Path diskZip, List<String> steps, String entryName){
    return directFail(showZipRel(diskZip, steps, entryName),
      "This zip contains a folder entry called "+disp(entryName)+",\nbut it is empty.\n"
     +"Different systems handle empty folders differently, and they may not be\n"
     +"supported by compression tools (zip) or version control systems (git).");
  }
  //-- project layout: which folder defines a package, and the rank file of each package
  public static UserError projectNoPackageSegment(Ref file){ return new UserError("""
This file must be placed inside a package.
File:
  %s

Each ".fear" file must be under exactly one folder whose name starts with "_".
That folder name, without the leading "_", defines the package name.

Valid examples (folders may appear before and after the package folder):
  projectRoot/
      +-- src/
      |   +-- _bla/
      |       +-- baz/
      |           +-- foo.fear
      +-- test/
          +-- _bla/
              +-- bar.fear
Here both "foo.fear" and "bar.fear" are in package "bla".
""".formatted(disp(file.fearPath())));
  }
  public static UserError projectBadPackageName(Ref file, String segment){ return new UserError("""
This folder does not name a valid package.
Folder:
  %s

Package name: %s

A folder whose name starts with "_" defines a package: the name after the "_"
is the package name. It must start with a lowercase letter, then use only
lowercase letters (a-z), digits (0-9) and underscore (_).

Valid examples:
  "_bla" is the package "bla"
  "_my_pkg2" is the package "my_pkg2"
  "_console" is the package "console"
""".formatted(disp(pkgFolder(file, segment)), disp(segment.substring(1))));
  }
  private static String pkgFolder(Ref file, String segment){
    var s= file.fearPath();
    return s.substring(0, s.indexOf("/"+segment+"/")+segment.length()+1);
  }
  public static UserError projectReservedPackageName(Ref file, String segment){ return new UserError("""
This folder names a reserved package.
Folder:
  %s

Package name: %s

The package names "base" and "rank" are reserved by Fearless and cannot be used
for a package of a project.

Rename the folder so that the name after the "_" is a different package name.
""".formatted(disp(pkgFolder(file, segment)), disp(segment.substring(1))));
  }
  public static UserError projectAmbiguousPackageSegment(Ref file, List<String> candidates){ return new UserError("""
This path contains more than one folder whose name starts with "_":
  %s

Candidates:
%s

Exactly one "_pkg" folder must define the package.

Example showing this ambiguity:

  projectRoot/
  +-- src/
      +-- _bla/
          +-- _beer/
              +-- bar.fear

Is "bar.fear" in package "bla" or in package "beer"?

Valid alternatives:

  projectRoot/
  +-- src/
      +-- _bla/
          +-- beer/
              +-- bar.fear

  projectRoot/
  +-- src/
      +-- bla/
          +-- _beer/
              +-- bar.fear
""".formatted(disp(file.fearPath()), Join.of(candidates.stream().map(c -> "- "+UserError.disp(c)), "", "\n", "")));
  }
  private static final String rankFilePattern= """
Each package folder must contain exactly one file whose name follows this pattern:
  "_rank_<rankName>.fear"
or
  "_rank_<rankName><NNN>.fear"

<rankName> is one of:
  base, core, driver, worker, framework, accumulator, tool, app
<NNN> are digits

Examples:
  _rank_app.fear
  _rank_core043.fear
  _rank_worker999.fear

""";
  public static UserError projectMissingRankFile(String pkg){ return new UserError(("""
Missing rank file for a package.

Package:
  %s

"""+rankFilePattern+"""
Example of a valid package folder:
  projectRoot/
  +-- src/
      +-- _%s/
          +-- _rank_app.fear
          +-- foo.fear
          +-- sub/
              +-- bar.fear
""").formatted(disp(pkg), pkg));
  }
  public static UserError projectMultipleRankFiles(String pkg, List<Ref> rankFiles){ return new UserError("""
Multiple rank files for the same package.
Package:
  %s

Rank files:
  %s

Each package must contain exactly one rank file.
""".formatted(disp(pkg), Join.of(rankFiles.stream().map(f -> disp(f.fearPath())), "", "\n  ", "")));
  }
  public static UserError projectMalformedRankFileName(Ref rankFile){ return new UserError("""
Malformed rank file name.
File:
  %s

""".formatted(disp(rankFile.fearPath()))+rankFilePattern);
  }
  //-- the user's Fearless source. The frontend explains these itself, in the language of
  //the language: parse errors, well formedness, types. Here they only become terminal.
  public static UserError sourceError(String rendered){ return new UserError(rendered); }
  private static String owner(Literal l){
    if (l.infName()){ return "object literal instance of "+disp(withArity(l.cs().getFirst().name())); }
    return (l.thisName().equals("this") ? "type declaration " : "object literal ")+disp(withArity(l.name()));
  }
  private static String withArity(TName n){ return n.s()+Join.of(Collections.nCopies(n.arity(), "_"), "[", ",", "]", ""); }
  private static String repr(T.C c){ return c.name().s()+Join.of(c.ts().stream().map(Report::repr), "[", ",", "]", ""); }
  private static String repr(T t){
    if (!(t instanceof T.RCC r)){ return t.toString(); }
    var n= r.c().name();
    var lit= n.pkgName().equals("base") && LiteralDeclarations.isPrimitiveLiteral(n.simpleName());
    return r.rc().toStrSpace()+(lit ? n.simpleName() : repr(r.c()));
  }
  public static UserError pathTimeInTheFuture(String projectName){ return new UserError("A folder or a file of a package inside the project "+disp(projectName)+" has a modification time in the future."); }
  public static UserError filesUpdated(String projectName){ return new UserError("Some files inside the project "+disp(projectName)+" were updated while the project was compiling."); }
  public static UserError noFreeExtension(String main, boolean shortcut, String icon){
    var prefix= shortcut ? "fapp" : "ffile";
    var used= "No free extension is left for "+claim(shortcut ? "Shortcut" : "OpenWith", icon, "")+" of main "+disp(main)+":\nall the 1000 extensions \""+prefix+"000\" to \""+prefix+"999\" are used by the projects of this manager.";
    if (shortcut){ return new UserError(used); }
    var name= main.substring(main.lastIndexOf('.')+1).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    var cut= name.substring(0, Math.min(name.length(), Fs.maxExtSeg));
    var system= !cut.isEmpty() && !cut.matches("fearless|fapp[0-9]{3}|ffile[0-9]{3}");
    return new UserError(used+"\nA system extension can be claimed instead, for example "+claim("OpenWith", icon, system ? cut : "ext")+".");
  }
  private static String claim(String kind, String icon, String ext){ return "\"base."+kind+"["+icon+(ext.isEmpty() ? "" : ",\\\""+ext+"\\\"")+"]\""; }
  public static UserError iconRefused(String main, String kind, MainsInfo.Claim c, String problem){
    var from= disp(Join.of(Stream.of(c.diskPath(), c.zipSteps().replace(';', '/'), c.zipEntry()).filter(x -> !x.isEmpty()), "", "/", ""));
    return new UserError("The icon "+disp(c.icon())+" in "+claim(kind, c.icon(), c.extension())+" of main "+disp(main)+" "+problem+" (from "+from+"):\nan icon must be a square PNG image with a side from 64 to 1024 pixels.");
  }
  public static UserError claimIconNotAsset(SourceOracle src, Literal l, T.C c){
    var owner= owner(l);
    return new UserError(Message.of(src::loadString, List.of(new Frame(owner, l.span().inner)), Character.toUpperCase(owner.charAt(0))+owner.substring(1)+" implements "+disp(repr(c))+".\n"
    +"The icon "+disp(repr(c.ts().getFirst()))+" is not the type generated for an image file.\n"
    +"An icon is the type generated for an image file,\nlike \"IconsFoo\" for \"_pkg/icons/foo.png\", or \"base.IconsConflict\"."));
  }
  public static UserError docMisplaced(List<String> problems){ return new UserError("""
Misplaced doc comment.

%s""".formatted(Join.of(problems, "", "\n\n", ""))); }
  public static UserError docBackticks(List<String> problems){ return new UserError("""
Broken backticks in a doc comment.

%s""".formatted(Join.of(problems, "", "\n\n", ""))); }
  public static UserError docGroups(List<String> problems){ return new UserError("""
Broken group in a doc comment.

%s""".formatted(Join.of(problems, "", "\n\n", ""))); }
  public static UserError docReferences(List<String> problems){ return new UserError("""
Broken reference in a doc comment.

%s

Inside a doc comment, a single backtick marks a reference, and all of it must
be a name. Documentation is generated on every build, so a reference that
names nothing is an error, the same as any other broken name.

A reference is one of:
  `Foo`             a type
  `pkg.Foo`         a type of another package
  `.foo`            a method, on any type that has it
  `Foo.foo`         a method of one type
  `this`            the type being documented
  `x`               a parameter of the method being documented
  `this.foo`        a method of the type being documented
  `x.foo`           a method of the type of the parameter x
  `++`  `Foo++`     an operator method, named like any other method
Add an arity when the name alone matches several declarations:
  `Foo[_,_]`        the two parameter version of the type
  `.foo(_,_)`       the two argument version of the method
  `Foo++(_,_)`      the two argument version of the operator

To show code that is not a name, use two backticks or more:
  ``this.foo(x)``   shown as code, never checked, never a link
""".formatted(Join.of(problems, "", "\n\n", "")));
  }
  public static UserError generatedTestNameReserved(String problem, String topName){ return new UserError("""
A type collides with an auto-generated test suite.

%s

Compiling a package with doc comments also generates a UnitTests suite from that
package's own examples, using two reserved name patterns:
- "_<Type>_Examples", one such suite per documented type ("_<Type>_Examples_<arity>"
  for a generic type, with the primes of the type name at the end). A type of your own using
  this exact pattern is almost certainly an accident - that is the error above.
- "%s", the whole package's own top-level suite. A type of your own using this
  exact name is instead treated as deliberate, and suppresses generation entirely.

Rename this type, or use the second pattern above to opt the whole package out.
""".formatted(problem, topName)); }
}
