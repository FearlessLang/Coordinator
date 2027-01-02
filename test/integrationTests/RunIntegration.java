package integrationTests;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_16LE;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.FieldInstruction;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;
import java.util.Optional;
import java.util.Random;
import java.util.function.Consumer;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.function.IntBinaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.zip.CRC32;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;

import coordinator.Coordinator;
import coordinator.MainsInfo;
import core.E.Literal;
import core.OtherPackages;
import fileSupport.JUnitReport;
import naiveBackend.Backend;
import naiveBackend.BackendTools;
import realSourceOracle.RealSourceOracleWithZip;
import realSourceOracle.SourceOracleWithAutoload;
import resources.ResolveResource;
import testBuildBase.BaseCacheBuilder;
import testHelperFs.FsDsl;
import testHelperFs.LongPath;
import tools.Fs;
import tools.JavacTool;
import tools.PathClassLoader;
import tools.SourceOracle;
import tools.SourceOracle.Ref;
import userMessages.UserError;
import utils.Join;
import utils.OneOr;
import utils.Push;

final class RunIntegration{
  static{ utils.Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  static final Path baseCache= ResolveResource.stLibDebugOut.resolve("baseCache");
  static final Path reportsDir= ResolveResource.coordinatorSrc.getParent().resolve(".out", "junit_xml");
  static final Path reportsFile= reportsDir.resolve("all_auto_tests.xml");
  static final ArrayList<String> suites= new ArrayList<>();
  static final Path stLib= ResolveResource.stLibPath;
  final ArrayList<Integer> exitCodes= new ArrayList<>();
  @BeforeAll static void buildBaseOnce(){
    BaseCacheBuilder.buildInto(ResolveResource.coordinatorJars, ResolveResource.stLibDebugOut, true);
    Fs.rmTree(reportsDir);
  }
  Runnable duringCompile= () -> {};
  Coordinator coordinator(Path project){ return coordinator(project, List.of()); }
  Coordinator coordinator(Path project, List<String> jvmArgs){
    System.setProperty(JavacTool.appDirKey, ResolveResource.stLibPath.getParent()
      .resolve("fearlessArtefact", "fearless", "app").toString());
    return new Coordinator(){
      @Override public Path modsPath(){ return ResolveResource.coordinatorJars; }
      @Override public Optional<Path> baseCachePath(){ return Optional.of(baseCache); }
      @Override public void backend(BackendTools tools){
        duringCompile.run();
        Coordinator.super.backend(tools);
      }
      @Override public String runAllMains(Path p, Path stdLibBase, String pkgName) throws InterruptedException{
        return Coordinator.runMains(Push.of(Coordinator.runData(p, stdLibBase), jvmArgs), Push.of(p.resolve(Coordinator.outDir), sharedClasspath()), "_"+pkgName+".Main", exitCodes::add);
      }
    };
  }
  static void compile(Coordinator c, Path root){
    c.compile(root, stLib, "code");
    c.chooseExtensions(root, Coordinator.claims(c.manifest(root)).map(MainsInfo.Claim::extension).collect(java.util.stream.Collectors.toSet()));
  }
  static MainsInfo mains(Coordinator c, Path root){ return c.manifest(root); }
  boolean compiled(Path root){ return coordinator(root).state(root, "code") == Coordinator.ProjectState.upToDate; }
  static Path freshIntegrationRoot(String name){
    var root= ResolveResource.integrationTests.resolve(name);
    Fs.rmTree(root.resolve(Coordinator.outDir));
    return root;
  }
  String run(String name){ return main(freshIntegrationRoot(name), List.of()); }
  String main(Path project, List<String> jvmArgs){
    try{ return coordinator(project, jvmArgs).main(project, stLib); }
    catch (InterruptedException e){ return fail(e); }
  }
  void testOk(String name){ unitTestsOk(name, freshIntegrationRoot(name), List.of()); }
  void unitTestsOk(String name, Path root, List<String> jvmArgs){
    var marker= "EndOfMain"+new BigInteger(128, new SecureRandom()).toString(36);
    compile(coordinator(root), root);
    var mains= mains(coordinator(root), root).mains().size();
    var out= main(root, Push.of(jvmArgs, "-Dfearless.endMarker="+marker));
    writeJUnitReport(name, root);
    var fails= out.lines().filter(l -> l.startsWith("Test failure ")).toList();
    assertTrue(fails.isEmpty(), () -> Join.of(fails, "Fearless unit tests failed in "+name+":\n", "\n", ""));
    var lines= out.lines().toList();
    var allCompleted= lines.stream().filter(marker::equals).count() == mains && lines.getLast().equals(marker);
    assertTrue(allCompleted, () -> "Not all the "+mains+" mains of "+name+" completed: a main that completes prints the line \""+marker+"\", and the output must end with that line. Output:\n"+out);
  }
  static void writeJUnitReport(String name){ writeJUnitReport(name, ResolveResource.integrationTests.resolve(name)); }
  static void writeJUnitReport(String name, Path root){
    var one= JUnitReport.suite(name, root);
    if (one.isEmpty()){ return; }
    suites.add(one);
    Fs.writeUtf8(reportsFile, JUnitReport.document(Join.of(suites, "", "", "", "")));
  }
  @Test void helloWorld(){
    utils.Err.strCmp("""
hello world 3
[Hi]
[1, 2, 3, 4]
[11, 12, 13, 14]
AAAAh
imm Bar.bar error line: 16 in file _hello/_rank_app.fear
imm Foo.foo error line: 15 in file _hello/_rank_app.fear
imm Hello6.main(_) error line: 14 in file _hello/_rank_app.fear
printU printlnU café
""", run("helloWorld"));
  }
  //testUnitTests is the project that checks the failure report itself, so it must fail
  @Test void testUnitTests(){
    var out= run("testUnitTests");
    writeJUnitReport("testUnitTests");
    utils.Err.strCmp("""
Test failure MyTests at line: 5 in file: _hello/_rank_app.fear
Assertion failure.
Expected: 3
Actual: 1
imm Assert._fail(_) error line: [###]
imm MyTests.tests(_) error line: 5 in file _hello/_rank_app.fear
""", out);
  }
  static Path unitTestsProject(Path tmp, String source){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, "_p/_rank_app.fear\niii\n"+source);
    return root;
  }
  @Test void aFailureTextHoldingTheCdataEndIsEscapedInTheReport(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
MyTests: UnitTests {::
  .check{"]]>".assertEq "x"}
  }
""");
    main(root, List.of());
    utils.Err.strCmp("[###]<actual>]]&gt;</actual>\nAssertion failure.\nExpected: x\nActual: ]]&gt;\n[###]", JUnitReport.suite("p", root));
  }
  @Test void anEmptyActualStrIsAnEmptyActualElementInTheReport(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
MyTests: UnitTests {::
  .check{"".assertEq "x"}
  }
""");
    main(root, List.of());
    utils.Err.strCmp("[###]<expected>x</expected>\n<actual></actual>\n[###]", JUnitReport.suite("p", root));
  }
  @Test void checkNonDetErrAcceptsAFunctionReturningAMutObject(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
use base.Assert as Assert;
use base.EList as EList;
use base.Nat as Nat;
MyTests: UnitTests {::
  .checkNonDetErr({::}, {Assert.msg[mut EList[Nat]] "x"})
  }
""");
    utils.Err.strCmp("", main(root, List.of()));
  }
  @Test void theMutatorOfAReprCannotReachTheRepr(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Repr as Repr;
use base.Var as Var;
use base.Nat as Nat;
Peek: {#(r: mut Repr[Var[Nat]]): Nat -> r.mutate{v -> r.look{w -> w.get}}}
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
[###]
While inspecting parameter "r" > method "base.F[mutH Var[Nat],Nat]#(_)" (line 4) > method "Peek#(_)" (line 4)
Parameter "r" has type "mut Repr[Var[Nat]]".
Parameter "r" can observe mutation;
thus it cannot be captured in the "imm" object literal instance of "base.F[mutH Var[Nat],Nat]" (line 4).
[###]""", ex.getMessage());
  }
  @Test void theMutatorOfAnIsoPodCannotOpenTheIsoPod(@TempDir Path tmp){ isoPodOpenedBy(tmp, "mutate", "mutH", "Mutator"); }
  @Test void theViewerOfAnIsoPodCannotOpenTheIsoPod(@TempDir Path tmp){ isoPodOpenedBy(tmp, "peek", "readH", "Viewer"); }
  private void isoPodOpenedBy(Path tmp, String method, String rc, String function){
    var root= unitTestsProject(tmp, """
use base.IsoPod as IsoPod;
use base.Var as Var;
use base.Nat as Nat;
Attack: {
  #(p: mut IsoPod[Var[Nat]]): Nat -> p.%s{.some x -> this.with(x, p.open); .empty -> 0};
  .with(x: %s Var[Nat], y: Var[Nat]): Nat -> y.get;
  }
""".formatted(method, rc));
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
[###]
While inspecting method "base.Iso%s[Var[Nat],Nat].some(_)" (line 5) > method "Attack#(_)" (line 5)
This call to the "mut" method "IsoPod[_].open" cannot typecheck.
The receiver (the expression before the method name) has capability "read".
This call requires a receiver with capability "mut" or "iso".
Capturing changes the type of parameter "p":
- "mut IsoPod[Var[Nat]]" becomes "read IsoPod[Var[Nat]]" inside the "read" method ".some(_)" (line 5).
[###]""".formatted(function), ex.getMessage());
  }
  @Test void aProgramCannotImplementIsoPod(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.IsoPod as IsoPod;
use base.Var as Var;
use base.Nat as Nat;
Shares: { #(v: mut Var[Nat]): mut IsoPod[Var[Nat]] -> {
  .isClosed -> base.True;
  .peek f -> f.some v;
  .open -> base.Error.msg "open";
  .mutate f -> f.some v;
  } }
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
[###]
Object literal instance of "IsoPod[_]" implements sealed type "IsoPod[_]".
Sealed types can only be implemented in their own package.
[###]""", ex.getMessage());
  }
  @Test void theViewerOfAnIsoPodCannotReturnAMutH(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.IsoPod as IsoPod;
use base.Count as Count;
use base.Nat as Nat;
Eye: { mut .see: Nat }
Eyes: { #(c: read Count[Nat]): mut Eye -> { .see -> c.get } }
Leak: {
  #(p: mut IsoPod[Count[Nat]]): Nat -> this.use(p.look[mutH Eye]{c -> Eyes#c}, p.open);
  .use(e: mutH Eye, c: iso Count[Nat]): Nat -> e.see;
  }
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
[###]
This call to the "read" method "IsoPod[_].look(_)" cannot typecheck.
Generic type argument 1 ("mutH Eye") does not satisfy the bounds
for generic type parameter "R" in the "read" method "IsoPod[_].look(_)".
Here "R" can only use capabilities "imm", "iso", "mut" or "read".
[###]""", ex.getMessage());
  }
  @Test void aTestDeclaredInsideASuiteIsReportedByItsName(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
use base.Test as Test;
MyTests: UnitTests {::
  .test TestCars
  .check{1.assertEq 2}
  }
TestCars: Test {::
  .test TestCarsCanMove: Test {::
    .check{2.assertEq 3}
    .test _Helper: Test {:: .check{3.assertEq 4}}
    }
  .test Test {:: .check{4.assertEq 5}}
  }
""");
    utils.Err.strCmp("""
Test failure TestCarsCanMove at line: 9 in file: _p/_rank_app.fear
[###]
Test failure TestCarsCanMove at line: 10 in file: _p/_rank_app.fear
[###]
Test failure TestCars at line: 12 in file: _p/_rank_app.fear
[###]
Test failure MyTests at line: 5 in file: _p/_rank_app.fear
[###]
""", main(root, List.of()));
  }
  @Test void aProcessArgumentHoldingACharacterOutsideStrIsAnError(@TempDir Path tmp) throws Exception{
    var root= unitTestsProject(tmp, """
use base.InfoMain as InfoMain;
Child: InfoMain{ sys, arg -> arg }
""");
    compile(coordinator(root), root);
    var java= Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var code= Push.of(root.resolve(Coordinator.outDir), coordinator(root).sharedClasspath());
    var cmd= Push.of(List.of(List.of(java, "-ea"), Coordinator.runData(root, stLib), PathClassLoader.codeArgs(code), List.of("-cp", PathClassLoader.jar().toString(), PathClassLoader.class.getName(), "_base._CapSync$5k$0", "p.Child")));
    var pb= new ProcessBuilder(cmd).redirectErrorStream(true);
    if (Fs.isLinux()){ pb.environment().put("LC_ALL", "C.UTF-8"); }
    var p= pb.start();
    p.getOutputStream().write("\"é\"\n".getBytes(UTF_8));
    p.getOutputStream().flush();
    var out= new String(p.getInputStream().readAllBytes(), UTF_8);
    assertEquals(1, p.waitFor(), out);
    utils.Err.strCmp("The argument of the main p.Child holds the character .u`00E9`, which a Str cannot hold.", out.strip());
  }
  @Test void aFailureTextLineStartingWithAPlanLineIsNotAPlanLine(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
use base.Error as Error;
MyTests: UnitTests {::
  .check{Error.msg("x" | "PLAN|DISABLED|a|b|c|1" | "PLAN|RUN|a|b|c|1")}
  }
""");
    main(root, List.of());
    utils.Err.strCmp("""
<testsuite name="p" tests="1" failures="1" errors="0">
[###]PLAN|DISABLED|a|b|c|1
PLAN|RUN|a|b|c|1
[###]""", JUnitReport.suite("p", root));
  }
  @Test void anErrorWhileRegisteringTheChecksIsAFailureInTheReport(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
use base.Nat as Nat;
use base.Error as Error;
MyTests: UnitTests {::
  .check{1.assertEq 1}
  .let[Nat]({Error.msg "let fails"}, {x, t -> t.check{x.assertEq 1}})
  }
""");
    utils.Err.strCmp("""
Test failure MyTests at line: 6 in file: _p/_rank_app.fear
let fails
imm MyTests.tests(_) error line: 6 in file _p/_rank_app.fear
""", main(root, List.of()));
    utils.Err.strCmp("[###]failures=\"1\"[###]let fails[###]", JUnitReport.suite("p", root));
  }
  @Test void mapAToPkc(){ utils.Err.strCmp("CTEXT\n", run("map_a_to_pkc"));}
  @Test void mapBilling(){
    utils.Err.strCmp("""
log2: # billing
log2: # monthly report
log2: == invoice 42 ==
""", run("map_billing"));
  }
  @Test void mapBillingReportsEachChangeOfThePinItOverrides(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    Fs.copyTree(freshIntegrationRoot("map_billing"), root);
    var app= root.resolve("_billing", "_rank_app.fear");
    edit(app, " instead of _log_v1", "");
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map log as _log_v2 in _invoice;"; written in fear:/_billing/_rank_app.fear
These maps of lower rank choose other folders:
- "map log as _log_v1 in _invoice;"; written in fear:/_invoice/_rank_worker200.fear
Expected: "map log as _log_v2 in _invoice instead of _log_v1;".
Error 7 WellFormedness
""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(app, "in _invoice;", "in _invoice instead of _log_v1;");
    edit(root.resolve("_invoice", "_rank_worker200.fear"), "_log_v1", "_log_v2");
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map log as _log_v2 in _invoice instead of _log_v1;"; written in fear:/_billing/_rank_app.fear
No map of lower rank chooses another folder.
Expected: "map log as _log_v2 in _invoice;".
Error 7 WellFormedness
""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(app, " instead of _log_v1", "");
    utils.Err.strCmp("""
log2: # billing
log2: # monthly report
log2: == invoice 42 ==
""", coordinator(root).main(root, stLib));
  }
  // What counts as a main of a package: every type implementing base.Main, declared at
  // the top level or inside a method: base.Main implements base.CaptureFree, so a main
  // captures nothing and the backend gives it an instance.
  @Test void mainInMethod(){
    utils.Err.strCmp("""
capture free main in a method
top level main
""", run("mainInMethod"));
  }
  @Test void testingStandardLibrary(){ testOk("testingStandardLibrary");}
  private void runsInAHeapNeverFreed(Path tmp, String checks){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
use base.List as List;
use base.Nat as Nat;
use base.Block as Block;
use base.Infos as Infos;
use base.OrderHashBy as OrderHashBy;
UpTo: { #(n: Nat): List[Nat] -> (0 =~~= (n - 1)).flow.list }
Cell: { read .x: Nat; read .y: Nat }
Cells: { #(n: Nat): List[Cell] -> UpTo#n .flow.map{i -> this.of(i.getRem 200, i.getTruncDiv 200)}.list; .of(x: Nat, y: Nat): Cell -> { .x -> x; .y -> y } }
ByX: OrderHashBy[Cell,Nat] { # c -> c.x }
ByY: OrderHashBy[Cell,Nat] { # c -> c.y }
MyTests: UnitTests {::
%s  }
""".formatted(checks));
    utils.Err.strCmp("", main(root, List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseEpsilonGC", "-Xmx512m", "-XX:+ExitOnOutOfMemoryError")));
  }
  @Test void flowDistinctAllocatesInProportionToTheElements(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{UpTo#20_000 .flow.distinct{::}.size.assertEq 20_000}
  .check{UpTo#20_000 .flow.distinctMut{::}.size.assertEq 20_000}
"""); }
  @Test void flowMappingAllocatesInProportionToTheElements(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{UpTo#20_000 .flow.mapping({::}, {.key n -> n; .elem n -> n}).size.assertEq 20_000}
"""); }
  @Test void biFlowMappingAllocatesInProportionToThePairs(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{UpTo#20_000 .flow.with(UpTo#20_000 .flow).mapping({::}, {.key k, _ -> k; .elem _, e -> e}).size.assertEq 20_000}
"""); }
  @Test void infosFromStrOfAMapAllocatesInProportionToTheText(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{Infos.fromStr("{" + (UpTo#10_000 .flow.map{n -> `"` + n + `":"v"`}.join ",") + "}").getMap.size.assertEq 10_000}
"""); }
  @Test void theSumOfTwoInfoMapsAllocatesInProportionToTheirKeys(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{Block#
    .let i= {Infos.fromStr("{" + (UpTo#10_000 .flow.map{n -> `"` + n + `":"v"`}.join ",") + "}")}
    .return{(i + i).getMap.size.assertEq 10_000}
    }
"""); }
  @Test void eSetRemoveOfTheCellsOfAGridAllocatesInProportionToTheRemovedCells(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{Block#
    .let s= {Cells#20_000 .flow.eSet({c -> c}, ByX.thenHash ByY)}
    .do{Cells#20_000 .flow.for(s, {cells, c -> cells.remove c .void})}
    .return{s.size.assertEq 0}
    }
"""); }
  @Test void eSetRemoveIfOfTheCellsOfAGridAllocatesInProportionToTheCells(@TempDir Path tmp){ runsInAHeapNeverFreed(tmp, """
  .check{Cells#20_000 .flow.eSet({c -> c}, ByX.thenHash ByY).removeIf{c -> c.x < 100}.size.assertEq 10_000}
"""); }
  //every main runs under base.NoManager, Child and Failing on their own first; every process Parent starts keeps that attenuator and adds its own
  //Failing run as a new process prints nothing: its Info reaches Parent, which prints it
  @Test void testProcessAttenuation(){
    utils.Err.strCmp("""
child starts
child: download ok
child: manager revoked
child ends
the failing main throws
imm Failing.main(_) error line: 48 in file _proc/_rank_app.fear
parent starts
parent: manager revoked
child starts
child: download ok
child: manager revoked
child ends
parent: child ok
child starts
child: download revoked
child: manager revoked
child ends
parent: child ok
parent: failing failed: the failing main throws
parent ends
spin ends
starter starts
child starts
child: download ok
child: manager revoked
child ends
child: null
child again: null
three: [["ab","ab"], [{"line":"a \\"quoted\\" word"},{"line":"a \\"quoted\\" word"}], null]
failing info: the failing info main throws
first of two: the failing main throws
spin now: False
spin and failing: False
whole: True
spin terminated: "stopped"
whole: True
spin again: Opt["stopped"]
whole: True
failing: the failing main throws
starter ends
""", main(freshIntegrationRoot("testProcessAttenuation"), List.of("-DfearlessAttenuators=base.NoManager")));
  }
  @Test void everyAttenuatorOfTheManifestCanBeAppliedByItsName(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.SystemAttenuator as SystemAttenuator;
Made: { #: SystemAttenuator -> {u -> base.NoManager#u} }
App: Main { s -> s.out.println(s.try#(s.iso.self, {t -> t.manager}).run{.ok _ -> "ok"; .info i -> (i.getMap.get "info").getMsg}) }
""");
    compile(coordinator(root), root);
    var name= OneOr.of("Expected one attenuator in p", mains(coordinator(root), root).attenuators().stream().filter(n -> n.startsWith("p.")));
    utils.Err.strCmp("NoManager: System.manager is revoked.\n", main(root, List.of("-DfearlessAttenuators="+name)));
  }
  @Test void aProcessTerminatedRightAfterItsStartLeavesOnlyItsOutput(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.Nat as Nat;
use base.Break as Break;
use base.Continue as Continue;
Writer: InfoMain{sys, arg -> Block#
  .var[Nat] i = {0}
  .loop(i, {c -> Block#(sys.out.print "x", Continue#)})
  .return{ arg }
  }
Stopper: Main{sys -> Block#
  .var[Nat] i = {0}
  .loop(i, {c -> Block#(c.set((c.get) + 1), Block#(sys.sync.terminate(sys.sync.start(Writer, Infos.msg "a", {}), Infos.msg "", base.Duration.milliSeconds 0), (c.get) >= 20 ? {.then -> Break#; .else -> Continue#}))})
  .return{ sys.out.println "terminated" }
  }
""");
    utils.Err.strCmp("terminated\n", main(root, List.of()).replace("x", ""));
  }
  @Test void aProcessWaitsForTheOneThatItStartedAndAStopEndsBoth(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.Nat as Nat;
use base.Lists as Lists;
use base.Void as Void;
use base.Continue as Continue;
Forever: InfoMain{sys, arg -> Block#
  .var[Nat] i = {0}
  .loop(i, {c -> Block#(sys.out.print "x", Continue#)})
  .return{ arg }
  }
Leaver: InfoMain{sys, arg -> Block#
  .let v= {sys.sync.start(Forever, arg, {})}
  .return{ arg }
  }
Waiter: Main{sys -> Block#
  .let w= {sys.sync.start(Leaver, Infos.msg "a", {})}
  .do{ sys.out.println("ended: "+(sys.sync.lockedUpTo(base.Duration.milliSeconds 3000, Lists#(w), {}, {}, {_ -> Void}).isSome.str)) }
  .do{ sys.out.println("whole: "+(sys.sync.terminate(w, Infos.msg "b", base.Duration.milliSeconds 0).str)) }
  .return{ sys.sync.locked(Lists#(w), {}, {}, {is -> sys.out.println(is.get(0).getMsg)}) }
  }
""");
    utils.Err.strCmp("ended: False\nwhole: True\na\n", main(root, List.of()).replace("x", ""));
  }
  @Test void baseGeneratedExamples(@TempDir Path tmp) throws InterruptedException{
    var out= Coordinator.runMains(Coordinator.runData(tmp, ResolveResource.stLibPath), List.of(ResolveResource.coordinatorJars, baseCache), "_base.Main", _ -> {});
    writeJUnitReport("baseGeneratedExamples", tmp);
    utils.Err.strCmp("", out);
  }
  @Test void drawingIsTheDrawingLineOfThisMachine(@TempDir Path tmp) throws InterruptedException{
    var line= main(unitTestsProject(tmp, "Line: base.Main{ sys -> sys.out.printlnU(sys.gui.drawing) }\n"), List.of()).strip();
    utils.Err.strCmp(line.startsWith("CPU: ") ? "CPU: [###]." : "Vulkan on \"[###]\" ([###], Vulkan [###]).", line);
  }
  @Test void testDocs(){
    utils.Err.strCmp("""
Hello world
/// this string must not become documentation
""", run("testDocs"));
  }
  static Path docExamplesProject(Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 2}
  .inc(n: Nat): Nat -> n + 1;
  ///Doubles.
  //> .check{Calc.twice(2) .assertEq 5}
  .twice(n: Nat): Nat -> n * 2;
  }
App:Main{s->Debug#("hi")}
""");
    return root;
  }
  static List<Path> projectFiles(Path root){
    return Fs.walk(root, s -> s.filter(Fs::isRegularFile).filter(f -> !root.relativize(f).getName(0).toString().startsWith(".")).toList());
  }
  Coordinator counting(Path root, ArrayList<String> frontends){
    var base= coordinator(root);
    return new Coordinator(){
      @Override public Path modsPath(){ return base.modsPath(); }
      @Override public Optional<Path> baseCachePath(){ return base.baseCachePath(); }
      @Override public List<Literal> frontend(String pkgName, List<Ref> files, SourceOracle oracle, OtherPackages other, Map<String,String> vres, Path out, boolean testable, Consumer<Runnable> writes){
        frontends.add(pkgName);
        return Coordinator.super.frontend(pkgName, files, oracle, other, vres, out, testable, writes);
      }
    };
  }
  @Test void aProjectWithDocExamplesCompilesOnceAndRunsItsExamples(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= docExamplesProject(tmp);
    var frontends= new ArrayList<String>();
    var c= counting(root, frontends);
    var expected= """
Test failure _Calc_Examples at line: 9 in file: _p/_rank_app.fear
[###]
hi
""";
    utils.Err.strCmp(expected, c.main(root, stLib));
    assertTrue(compiled(root));
    utils.Err.strCmp(expected, c.main(root, stLib));
    utils.Err.strCmp(expected, c.main(root, stLib));
    assertEquals(List.of(root.resolve("_p", "_rank_app.fear")), projectFiles(root));
    assertTrue(compiled(root));
    assertEquals(List.of("p"), frontends);
  }
  @Test void anEditedExampleRunsAsEdited(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= docExamplesProject(tmp);
    var frontends= new ArrayList<String>();
    var c= counting(root, frontends);
    compile(c, root);
    edit(root.resolve("_p", "_rank_app.fear"), "Calc.twice(2) .assertEq 5", "Calc.twice(2) .assertEq 4");
    utils.Err.strCmp("hi\n", c.main(root, stLib));
    assertTrue(compiled(root));
    assertEquals(List.of("p", "p"), frontends);
  }
  @Test void aBrokenExampleIsReportedAtItsDocCommentAtEveryCompile(@TempDir Path tmp) throws IOException{
    var root= docExamplesProject(tmp);
    compile(coordinator(root), root);
    edit(root.resolve("_p", "_rank_app.fear"), "Calc.twice(2)", "Calc.thrice(2)");
    for (var _ : List.of(1, 2)){
      var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
      utils.Err.strCmp("""
In file: fear:/_p/_rank_app.fear

006|   //> .check{Calc.inc(1) .assertEq 2}
   | ... 2 lines ...
009|   //> .check{Calc.thrice(2) .assertEq 5}
   |              ~~~~^^^^^^^~~~------------
[###]Method ".thrice(_)" is not declared on type "Calc".[###]""", ex.getMessage());
    }
  }
  @Test void aUserWrittenAllAutoTestsSuppressesGeneration(@TempDir Path tmp) throws IOException{
    var root= docExamplesProject(tmp);
    edit(root.resolve("_p", "_rank_app.fear"), "App:Main", "AllAutoTests_p: base.UnitTests{t->t}\nApp:Main");
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void aZippedPackageGetsNoGeneratedTests(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
p.fearless
iii

jjj
_p.zip/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Calc:{
  //> .check{Calc.inc(1) .assertEq 5}
  .inc(n: Nat): Nat -> n + 1;
  }
App:Main{s->Debug#("hi")}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
    utils.Err.strCmp("hi\n", main(root, List.of()));
    assertFalse(Fs.exists(root.resolve("_p")));
  }
  @Test void aDocExampleOfATypeRuns(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
///Counts.
//> .check{Calc.inc(1) .assertEq 5}
Calc:{
  .inc(n: Nat): Nat -> n + 1;
  }
App:Main{s->Debug#("hi")}
""");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 5 in file: _p/_rank_app.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void aDocExampleOfAMethodOfAnAnonymousLiteralRuns(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Calc:{
  .make: Calc -> Calc{
    //> .check{2 .assertEq 5}
    .two: Nat -> 2;
    };
  }
App:Main{s->Debug#("hi")}
""");
    utils.Err.strCmp("""
Test failure __ACalc_Examples at line: 6 in file: _p/_rank_app.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void docExamplesOfTwoTypesSharingASimpleNameWithDifferentAritiesRun(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Box:{
  //> .check{Box.one .assertEq 1}
  .one: Nat -> 1;
  }
Box[X:imm]:{
  //> .check{Box.one .assertEq 1}
  .two: Nat -> 2;
  }
App:Main{s->Debug#("hi")}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void docExamplesOfATypeNameEndingWithAPrimeRun(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Box':{
  //> .check{Box'.one .assertEq 1}
  .one: Nat -> 1;
  }
App:Main{s->Debug#("hi")}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  static Path docExamplesInFiles(Path tmp, String calc, String box){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Debug as Debug;
App:Main{s->Debug#("hi")}
jjj
_p/calc.fear
iii
%s
jjj
_p/box.fear
iii
%s
""".formatted(calc, box));
    return root;
  }
  @Test void aFailingExampleOfAFileThatIsNotTheRankFileIsReportedInThatFile(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  //> .check{Calc.one .assertEq 2}
  .one: base.Nat -> 1;
  }""", "Box:{}");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 2 in file: _p/calc.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void aDocInAFileWithNoDeclarationIsAnError(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, "///A stray note.", "Box:{}");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
Misplaced doc comment.

In file: fear:/_p/calc.fear

001| ///A stray note.
   | ^^^^^^^^^^^^^^^^

While inspecting the documentation of package p
This documentation is attached to nothing.
[###]""", ex.getMessage());
  }
  @Test void failingExamplesOfTwoFilesAreEachReportedInTheirOwnFile(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  //> .check{Calc.one .assertEq 2}
  .one: base.Nat -> 1;
  }""", """
///A box.
///
//> .check{Box.two .assertEq 3}
Box:{
  .two: base.Nat -> 2;
  }""");
    utils.Err.strCmp("""
Test failure _Box_Examples at line: 3 in file: _p/box.fear
[###]
imm _Box_Examples.tests(_) error line: 3 in file _p/box.fear
Test failure _Calc_Examples at line: 2 in file: _p/calc.fear
[###]
imm _Calc_Examples.tests(_) error line: 2 in file _p/calc.fear
hi
""", main(root, List.of()));
  }
  @Test void aTypeErrorInAnExampleOfAFileThatIsNotTheRankFileIsReportedAtItsDocComment(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  //> .check{Calc.zz .assertEq 2}
  .one: base.Nat -> 1;
  }""", "Box:{}");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
In file: fear:/_p/calc.fear

002|   //> .check{Calc.zz .assertEq 2}
   |              ~~~~^^^------------

While inspecting method "base.Check#" (line 2) > method "base.Test.tests(_)" (line 2) > method "_Calc_Examples.tests(_)" (line 2)
This call to method ".zz" cannot typecheck.
Method ".zz" is not declared on type "Calc".
[###]""", ex.getMessage());
  }
  @Test void anUnclosedBraceInAnExampleIsReportedAtItsDocComment(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  //> .check{Calc.one .assertEq 1
  .one: base.Nat -> 1;
  }""", "Box:{}");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
In file: fear:/_p/calc.fear

002|   //> .check{Calc.one .assertEq 1
   |       ^

While inspecting groups of parenthesis
File ended while parsing a "{" group.
[###]""", ex.getMessage());
  }
  @Test void aFailingLineOfAnExampleWithProseBetweenItsLinesIsReportedAtThatLine(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 2}
  ///Also for two.
  //> .check{Calc.inc(2) .assertEq 4}
  .inc(n: base.Nat): base.Nat -> n + 1;
  }""", "Box:{}");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 5 in file: _p/calc.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void aFailingTrailingExampleIsReportedAtItsLine(@TempDir Path tmp){
    var root= docExamplesInFiles(tmp, """
Calc:{
  .one: base.Nat -> 1; //> .check{Calc.one .assertEq 2}
  }""", "Box:{}");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 2 in file: _p/calc.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void aDeletedLowerPackageIsNoticedByThePackagesBuiltOnIt(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_lib/_rank_core.fear
iii
Lib:{}
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
App:Main, lib.Lib{s->base.Debug#(`app`)}
""");
    utils.Err.strCmp("app\n", main(root, List.of()));
    Fs.rmTree(root.resolve("_lib"));
    assertFalse(compiled(root));
    var ex= assertThrows(UserError.class, () -> main(root, List.of()));
    utils.Err.strCmp("[###]lib.Lib[###]", ex.getMessage());
    assertFalse(Fs.exists(root.resolve(Coordinator.outDir).resolve("_lib.jar")));
    assertFalse(Fs.exists(root.resolve(Coordinator.outDir).resolve("lib.built")));
  }
  @Test void onlyImmCapture(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    Fs.ensureDir(root.resolve("_oic"));
    Fs.writeUtf8(root.resolve("_oic").resolve("_rank_app.fear"), """
use base.Nat as Nat;
use base.F as F;
use base.MF as MF;
use base.Var as Var;
use base.Vars as Vars;
use base.Block as Block;
use base.CaptureFree as CaptureFree;
Cases:{
  read .val: Nat -> 5;
  .none: F[Nat] -> NoCapture: F[Nat]{ 5 };
  .free: F[Nat] -> Free: F[Nat], CaptureFree{ 5 };
  .immLocal: F[Nat] -> Block#.let x= {5}.return{ ImmLocal: F[Nat]{ x } };
  .readParam(x: read Var[Nat]): read F[Nat] -> read ReadParam: F[Nat]{ x.get };
  .isoParam(x: iso Var[Nat]): mut MF[Nat] -> mut IsoParam: MF[Nat]{ x.get };
  .mutLocal: mut MF[Nat] -> Block#.let[mut Var[Nat]] x= {Vars#[Nat]5}.return{ mut MutLocal: MF[Nat]{ x.get } };
  imm .immThis: F[Nat] -> ImmThis: F[Nat]{ this.val };
  mut .mutThis: mut MF[Nat] -> mut MutThis: MF[Nat]{ this.val };
  .immX[X:imm](x: X): F[X] -> ImmX[X:imm]: F[X]{ x };
  .anyX[X:*](x: X): mut MF[X] -> mut AnyX[X:*]: MF[X]{ x };
  .lambda(x: Nat): F[Nat] -> { x };
}
""");
    var genJava= tmp.resolve("genJava");
    var base= coordinator(root);
    compile(new Coordinator(){
      @Override public Path modsPath(){ return base.modsPath(); }
      @Override public Optional<Path> baseCachePath(){ return base.baseCachePath(); }
      @Override public void backend(BackendTools tools){
        new Backend(genJava, tools).produceJavaCode();
        Fs.writeUtf8(root.resolve(Coordinator.outDir).resolve("_"+tools.pkgName()+".jar"), "");
      }
    }, root);
    var got= Fs.walk(genJava, s -> s.filter(Fs::isRegularFile).sorted().map(p -> p.getFileName()+(Fs.readUtf8(p).contains("_base.OnlyImmCapture") ? " only imm" : "")).toList());
    utils.Err.strCmp("""
AnyX$p$1.java
Cases$1c$0$$$imm$immLocal$0$$$_ACase$1k$0.java only imm
Cases$1c$0$$$imm$immLocal$0$$$_BCase$1k$0.java only imm
Cases$1c$0$$$imm$immLocal$0$$$_CCase$1k$0.java only imm
Cases$1c$0$$$imm$lambda$1$$$_GCase$1k$0.java only imm
Cases$1c$0$$$imm$mutLocal$0$$$_DCase$1k$0.java only imm
Cases$1c$0$$$imm$mutLocal$0$$$_FCase$1k$0.java only imm
Cases$1c$0.java
Free$o$0.java only imm
ImmLocal$b4$0.java only imm
ImmThis$5k$0.java only imm
ImmX$p$1.java only imm
IsoParam$b4$0.java
Main.java
MutLocal$b4$0.java
MutThis$5k$0.java
NoCapture$n4$0.java only imm
ReadParam$ls$0.java
""", Join.of(got, "", "\n", "\n"));
  }
  @Test void twoFileLogsWhoseNamesDifferOnlyByCaseWriteToFilesThatDifferNotOnlyByCase(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.FileLog as FileLog;
AppLog: FileLog{}
Applog: FileLog{}
""");
    var genJava= tmp.resolve("genJava");
    var base= coordinator(root);
    compile(new Coordinator(){
      @Override public Path modsPath(){ return base.modsPath(); }
      @Override public Optional<Path> baseCachePath(){ return base.baseCachePath(); }
      @Override public void backend(BackendTools tools){
        new Backend(genJava, tools).produceJavaCode();
        Fs.writeUtf8(root.resolve(Coordinator.outDir).resolve("_"+tools.pkgName()+".jar"), "");
      }
    }, root);
    var logFiles= Fs.walk(genJava, s -> s.filter(Fs::isRegularFile)
      .flatMap(p -> Fs.readUtf8(p).lines().filter(l -> l.contains("_base.AppLog.open("))).sorted().toList());
    utils.Err.strCmp("""
[###]_base.AppLog.open(java.nio.file.Path.of(".out","logs","_p","app_log.log"), false);[###]
[###]_base.AppLog.open(java.nio.file.Path.of(".out","logs","_p","applog.log"), false);[###]
""", Join.of(logFiles, "", "\n", "\n"));
  }
  @Test void testAssets(){ testOk("testAssets");}
  @Test void aPackageWith3000TextAssetsReadsItsLastOne(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Debug as Debug;
use base.StrCleaners as StrCleaners;
App:Main{s->Debug#(NotesNote2999.readStr(s.assetRead, StrCleaners.utf8))}
""");
    IntStream.range(0, 3000).forEach(i -> Fs.writeUtf8(root.resolve("_p", "notes", "note"+i+".txt"), "text "+i));
    utils.Err.strCmp("text 2999\n", main(root, List.of()));
  }
  private Path theOneLogFile(Path dir, String prefix) throws IOException{
    try (var files= Fs.list(dir)){
      var found= files.filter(p -> p.getFileName().toString().startsWith(prefix)).toList();
      assertEquals(1, found.size(), found.toString());
      return found.getFirst();
    }
  }
  @Test void testLogging() throws InterruptedException, IOException{
    var root= ResolveResource.integrationTests.resolve("testLogging");
    Fs.rmTree(root.resolve(".out"));
    testOk("testLogging");
    var logDir= root.resolve(".out").resolve("logs");
    var content= Fs.readUtf8(theOneLogFile(logDir.resolve("_base"), "log$"));
    utils.Err.strCmp("""
[###] starting logging example
[###] processed item 1
[###] processed item 2
[###] processed item 3
[###] finished
""", content);
    var pkgContent= Fs.readUtf8(theOneLogFile(logDir.resolve("_logging"), "pkg_log$"));
    utils.Err.strCmp("[###] package-specific log entry\n", pkgContent);
  }
  // testingNorms holds no fearless unit tests: a cache hit and a recomputation return
  // the very same value, so nothing about caching can be asserted on results alone.
  // Each cached body there prints one Debug line, so the trace below is the assertion:
  // a line appearing once across several calls is what says the cache actually held.
  @Test void testingNorms(){
    utils.Err.strCmp("""
Summing 1 and 2
3
Summing 3 and 4
7
3
3
7
ToInfo HelloStringInfo
ToInfo AnotherInfo
OutInfo "HelloStringInfo"
OutInfo "AnotherInfo"
"HelloStringInfo""AnotherInfo""HelloStringInfo""HelloStringInfo""AnotherInfo""HelloStringInfo"
6
InReprStr10
!10!
InReprStr20
!20!
InReprStr220
!20 - 10!
!20 - 10!
InReprStr230
!30 - 10!
InReprStr30
!30!
memoCat
naming
cat
cat
cat
Bar.baz called
cleaned
Bar.baz called
memoCat
naming
cat
memoCat
naming
cat
naming
cat
listSizeF
3
3
listSizeF
2
summingList
6
6
summingList
7
sizing
71
71
sizing
71
sizingU
2
2
sizingU
3
zeroF
42
42
zeroMemo
7
7
""", run("testingNorms"));
  }
  static Path probeJar(Path tmp) throws IOException{
    var jar= tmp.resolve("gui_probe.jar");
    var m= new Manifest();
    m.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    m.getMainAttributes().putValue("Premain-Class", GuiProbe.class.getName());
    try (var out= new JarOutputStream(Files.newOutputStream(jar), m)){
      for (var c : List.of(GuiProbe.class, GuiProbe.Step.class, GuiProbe.Ready.class, GuiProbe.OnEdt.class)){
        var name= c.getName().replace('.', '/')+".class";
        out.putNextEntry(new ZipEntry(name));
        try (var in= c.getClassLoader().getResourceAsStream(name)){ in.transferTo(out); }
      }
    }
    return jar;
  }
  List<String> probe(Path tmp, String project, String mode) throws IOException{ return probe(tmp, freshIntegrationRoot(project), mode); }
  List<String> probe(Path tmp, Path root, String mode) throws IOException{
    var out= main(root, List.of("-XX:-DoEscapeAnalysis", "-javaagent:"+probeJar(tmp)+"="+mode));
    return out.lines().filter(l -> l.startsWith("GuiProbe ")).map(l -> l.substring("GuiProbe ".length())).toList();
  }
  void stillFrameAllocates(Path tmp, String project, String expected) throws IOException{
    var title= "The objects of Skija and the strings that a frame of the still window of "+project+" allocates:\n";
    var objects= probe(tmp, project, "alloc").stream().filter(l -> l.startsWith("io.github.humbleui.") || l.startsWith("java.lang.String ")).map(l -> l+"\n");
    utils.Err.strCmp(title+expected, title+objects.collect(Collectors.joining()));
  }
  @Test void theJvmOfAMainWithAWindowEndsWhenItsThreadsEnd(@TempDir Path tmp) throws IOException{
    assertEquals(List.of("false"), probe(tmp, "testGuiStill", "ends"));
  }
  @Test void theJvmOfAMainWithAWindowAndAnErrorEndsWhenItsThreadsEnd(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Error as Error;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Fails: Main{ sys -> Block#(sys.gui.run{f -> f.title "fails" .virtualPixelSpace(WidthNat#400, HeightNat#200).content.pane{::}}, Error.msg "boom") }
""");
    assertEquals(List.of("false"), probe(tmp, root, "ends"));
    assertEquals(List.of(1), exitCodes);
  }
  @Test void theJvmOfAMainStartedWithAnInfoAndWithAWindowEndsWhenItsThreadsEnd(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Child: InfoMain{ sys, arg -> Block#(sys.gui.run{f -> f.title "child" .virtualPixelSpace(WidthNat#400, HeightNat#200).content.pane{::}}, arg) }
Parent: Main{ sys -> sys.sync.locked(base.Lists#(sys.sync.start(Child, Infos.msg "result", {})), {}, {}, {is -> sys.out.println("GuiProbe " + (is.get 0 .getMsg))}) }
""");
    assertEquals(List.of("true", "result"), probe(tmp, root, "ends"));
  }
  @Test void aStillLabelAndButtonAllocateNothingPerFrame(@TempDir Path tmp) throws IOException{
    stillFrameAllocates(tmp, "testGuiStill", "io.github.humbleui.skija.Matrix33 1\n");
  }
  @Test void stillWidgetsAllocateNoSkijaObjectPerFrame(@TempDir Path tmp) throws IOException{
    stillFrameAllocates(tmp, "testGuiStillWidgets", "io.github.humbleui.skija.Matrix33 1\nio.github.humbleui.types.Rect 4\n");
  }
  @Test void stillClippedWidgetsBuildNoWarningPerFrame(@TempDir Path tmp) throws IOException{
    stillFrameAllocates(tmp, "testGuiStillClipped", "io.github.humbleui.skija.Matrix33 1\n");
  }
  @Test void theStillCornerOfAnUndecoratedWindowAllocatesNothingPerFrame(@TempDir Path tmp) throws IOException{
    stillFrameAllocates(tmp, "testGuiStillUndecorated", "io.github.humbleui.skija.Matrix33 1\n");
  }
  @Test void theFilesOfAWindowInTheSharedTemporaryFolderAreReadableByTheOtherUsersOfTheMachine(@TempDir Path tmp) throws IOException{
    if (Fs.isWindows()){ return; }
    var shared= tmp.resolve("shared");
    Fs.ensureDir(shared);
    main(freshIntegrationRoot("testGuiStill"), List.of("-Djava.io.tmpdir="+shared, "-javaagent:"+probeJar(tmp)+"=below"));
    var refused= Fs.walk(shared, s -> s.filter(p -> othersRead(p) != othersRead(shared)).map(p -> shared.relativize(p).toString()).sorted().toList());
    assertEquals(List.of(), refused);
  }
  static boolean othersRead(Path p){ return Fs.of(() -> Files.getPosixFilePermissions(p)).contains(PosixFilePermission.OTHERS_READ); }
  @Test void typingInALongLineTakesTimeProportionalToTheLineAndRenderingItDoesNot(@TempDir Path tmp) throws IOException{
    var nanos= probe(tmp, "testGuiLongLine", "type").stream().collect(Collectors.toMap(l -> l.substring(0, l.lastIndexOf(' ')), l -> Long.parseLong(l.substring(l.lastIndexOf(' ') + 1))));
    var areas= List.of("the text area that does not wrap", "the text area that wraps");
    for (int i= 0; i < areas.size(); i += 1){
      double typing= nanos.get("key "+i+" 81920") / (double) nanos.get("key "+i+" 10240");
      var area= areas.get(i);
      assertTrue(typing < 20, () -> "In testGuiLongLine, typing a character at the start of a line of 81920 characters in "+area+" takes "+typing+" times as long as in a line of 10240 characters.\nTyping takes time proportional to the length of the line: about 8 times as long; the test fails at 20 times.");
    }
    double rendering= nanos.get("render 81920") / (double) nanos.get("render 10240");
    assertTrue(rendering < 2, () -> "Rendering a frame of testGuiLongLine takes "+rendering+" times as long when its text areas hold a line of 81920 characters as when they hold a line of 10240 characters.\nA text area draws only the glyphs it shows: about as long; the test fails at 2 times.");
  }
  @Test void aDragItsReleaseAndAnExitAreGivenThePositionOfThePointerAlsoOverTheFearlessCornerAndOutsideTheWindow(@TempDir Path tmp) throws IOException{
    var out= main(freshIntegrationRoot("testGuiPointer"), List.of("-javaagent:"+probeJar(tmp)+"=pointer")).lines().toList();
    var drag= out.stream().filter(l -> l.startsWith("dragged ") || l.startsWith("released ")).toList();
    assertEquals(List.of("dragged to +100 +100", "dragged to -100 +100", "dragged to +10 +5", "released at +10 +5"), drag);
    assertEquals("exited at +420 +110", out.stream().filter(l -> l.startsWith("exited ")).toList().getLast());
  }
  @Test void aTextAreaWithATextAndThenAnAppendShowsItsLastLine(@TempDir Path tmp) throws IOException{
    var title= "The virtual pixels of the text of the text area of testGuiAppend that are below its view:\n";
    utils.Err.strCmp(title+"0", title+String.join("\n", probe(tmp, "testGuiAppend", "below")));
  }
  Path windowProject(Path tmp, String content){
    return unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Color as Color;
use base.Slots as Slots;
use base.Pane as Pane;
use base.Label as Label;
use base.True as True;
use base.False as False;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Shown: Main{ sys -> Block#
  .let pane= {Slots#[mut Pane]}
  .let label= {Slots#[mut Label]}
  .let field= {Slots#[mut base.TextField]}
  .return{sys.gui.run{f -> f.title "shown" .virtualPixelSpace(WidthNat#400, HeightNat#300).content%s}} }
""".formatted(content));
  }
  @Test void aKeyGoesToTheTextThatHasTheFocusOfTheProgram(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".pane{:: .textField{:: .text \"a\"}.textField{:: .text \"b\" .focus}.textField{:: .text \"c\"}}");
    assertEquals(List.of("[a]", "[bx]", "[c]"), probe(tmp, root, "typed"));
  }
  @Test void theTextThatLosesTheFocusToAnotherTextCommits(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Slots as Slots;
use base.TextField as TextField;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Commits: Main{ sys -> Block#
  .let next= {Slots#[mut TextField]}
  .return{sys.gui.run{f -> f.title "commits" .virtualPixelSpace(WidthNat#400, HeightNat#300).content.pane{::
    .textField{:: .focus .onEdit{_ -> Block#(next!.focus, base.Void)} .onCommit{e -> sys.out.println("GuiProbe commits " + (e.text))}}
    .textField{:: .save next}}}} }
""");
    assertEquals(List.of("commits x", "[x]", "[]"), probe(tmp, root, "typed"));
  }
  @Test void selectSetsTheAnchorAndTheCaretAndShowsTheCaret(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".textArea{:: .text((\"line\" | \"\").repeat 90) .select(13, 8)}");
    assertEquals(List.of("anchor 13, caret 8, scrolled by 0"), probe(tmp, root, "selected"));
  }
  @Test void selectOutsideTheTextIsAnError(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".textArea{:: .text \"ab\" .select(0, 3)}");
    var out= main(root, List.of());
    utils.Err.strCmp("[###]There is no position 3 in this TextArea: the text has 2 unicode scalar values[###]", out);
  }
  Path placeProject(Path tmp, String code){
    return unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Void as Void;
use base.Color as Color;
use base.Slots as Slots;
use base.Opt as Opt;
use base.Opts as Opts;
use base.Pane as Pane;
use base.Int as Int;
use base.XInt as XInt;
use base.YInt as YInt;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Place: {
  #(top: mut Pane, w: mut Pane, x: Int, y: Int): mut Pane -> top.place(w, XInt#x, YInt#y);
  .bare(p: mut Pane): mut Pane -> p.centered(base.False) .topInset 0 .leftInset 0 .widthGap 0 .radius 0;
  }
Shown: Main{ sys -> Block#
  .let top= {Slots#[mut Pane]}
  .let a= {Slots#[mut Pane]}
  .let b= {Slots#[mut Pane]}
  .var fromX= {+0}
  .var fromY= {+0}
%s}
""".formatted(code));
  }
  @Test void aCopyOfAWidgetFollowsThePointerAndIsDroppedOnAnother(@TempDir Path tmp) throws IOException{
    var root= placeProject(tmp, """
  .let copy= {Slots#[mut Pane]}
  .let follow= {mut Follow{x, y -> Block#
    .let at= {top!.placeOf(a!)}
    .return{Block#(Place#(top!, copy!, at.x.get + (x.get) - (fromX.get), at.y.get + (y.get) - (fromY.get)), Void)}}}
  .return{sys.gui.run{f -> f.title "shown" .virtualPixelSpace(WidthNat#400, HeightNat#300).content.pane{p -> Place.bare(p.save top).background(Color.rgb(0, 0, 0))
    .pane{:: .width 60 .height 30 .radius 0 .background(Color.rgb(255, 0, 0)).save a .mouse{::
      .pressed{x, y, _, _, _ -> Block#
        .do{fromX.set(x.get)}
        .do{fromY.set(y.get)}
        .do{Block#(top!.pane{:: .width 60 .height 30 .radius 0 .background(Color.rgb(0, 255, 0)).save copy}, Void)}
        .return{follow#(x, y)}}
      .dragged{x, y, _, _, _ -> follow#(x, y)}
      .released{x, y, _, _, _ -> Block#
        .do{Block#(top!.remove(copy!), Void)}
        .let at= {top!.placeOf(a!)}
        .return{top!.placeOf(b!).contains(XInt#(at.x.get + (x.get)), YInt#(at.y.get + (y.get))) ? { .then -> Block#(b!.background(Color.rgb(255, 255, 255)), Void); .else -> Void }}}}}
    .pane{:: .width 60 .height 30 .radius 0 .background(Color.rgb(0, 0, 255)).save b}
    .style{_ -> Place#(top!, b!, +200, +100)}}}}
  }
Follow: { mut #(x: XInt, y: YInt): Void""");
    assertEquals(List.of("item ffff0000, copy ff00ff00, target ff0000ff", "item ffff0000, copy ff00ff00, target ff00ff00", "item ffff0000, copy ff000000, target ffffffff"), probe(tmp, root, "dropped"));
  }
  @Test void aPlacedBoxFollowsADragAndIsOverTheBoxesPlacedBefore(@TempDir Path tmp) throws IOException{ boxFollows(tmp, "top!"); }
  @Test void aBoxThatIsRemovedAndPlacedAgainStaysInItsDrag(@TempDir Path tmp) throws IOException{ boxFollows(tmp, "top!.remove(held.get!)"); }
  private void boxFollows(Path tmp, String top) throws IOException{
    var root= placeProject(tmp, """
  .var[mut Opt[mut Pane]] held= {{}}
  .return{sys.gui.run{f -> f.title "shown" .virtualPixelSpace(WidthNat#400, HeightNat#300).content.pane{p -> Place.bare(p.save top).background(Color.rgb(0, 0, 0))
    .pane{:: .width 60 .height 60 .radius 0 .background(Color.rgb(255, 0, 0)).save a .mouse{:: .pressed{x, y, _, _, _ -> Block#(held.set(Opts#(a!)), fromX.set(x.get), fromY.set(y.get))}}}
    .pane{:: .width 60 .height 60 .radius 0 .background(Color.rgb(0, 255, 0)).save b .mouse{:: .pressed{x, y, _, _, _ -> Block#(held.set(Opts#(b!)), fromX.set(x.get), fromY.set(y.get))}}}
    .mouse{:: .dragged{x, y, _, _, _ -> Block#(Place#(%s, held.get!, x.get - (fromX.get), y.get - (fromY.get)), Void)}}
    .style{_ -> Block#(Place#(top!, a!, +0, +0), Place#(top!, b!, +100, +0))}}}}""".formatted(top));
    assertEquals(List.of("at 80 20, overlap ffff0000", "at 90 5, overlap ff00ff00"), probe(tmp, root, "boxes"));
  }
  @Test void theFocusEndsWhenTheNextPictureDoesNotShowItsText(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, """
.pane{p -> Block#(p.save pane .textField{:: .width 90 .height 40 .save field}, p
  .button{:: .text "again" .action{Block#(field!.focus, pane!.remove(field!).place(field!, base.XInt#(+10), base.YInt#(+60)), base.Void)}}
  .button{:: .text "out" .action{Block#(field!.focus, pane!.remove(field!), base.Void)}}
  .button{:: .text "back" .action{Block#(pane!.place(field!, base.XInt#(+10), base.YInt#(+60)), base.Void)}})}""");
    assertEquals(List.of("[x]", "[x]"), probe(tmp, root, "returned"));
  }
  @Test void aMenuHasTheColorsOfTheProgram(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, """
.pane{:: .button{b -> b.text "open" .action{b.openMenu{:: .background(Color.rgb(255, 240, 200)).highlight(Color.rgb(200, 80, 60)).foreground(Color.rgb(80, 50, 30))
  .item{:: .text "first"}.item{:: .text "second"}}}}}""");
    assertEquals(List.of("background fffff0c8, highlight ffc8503c"), probe(tmp, root, "menu"));
  }
  @Test void aLightButtonGetsDarkerUnderThePointerAndADarkOneLighter(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".pane{:: .button{:: .text \"light\" .background(Color.rgb(240, 240, 240))}.button{:: .text \"dark\" .background(Color.rgb(40, 60, 90))}}");
    assertEquals(List.of("light: darker", "dark: lighter"), probe(tmp, root, "hovered"));
  }
  @Test void theOpenTabHasTheColorOfItsPageAndTheOthersAreDarker(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".sections{:: .fill.tabs True .background(Color.rgb(250, 250, 250)) .section.label{:: .text \"one\" .width 60}.and.pane{:: .fill}.section.label{:: .text \"two\" .width 60}.and.pane{:: .fill}}");
    assertEquals(List.of("open one: as the page, two: darker, under the pointer darker", "open two: as the page, one: darker, under the pointer darker"), probe(tmp, root, "titles"));
  }
  @Test void aMenuOpensALittleBelowItsWidgetAndIsAtLeastAsWideAndTheWidgetIsDarker(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".pane{:: .maxPerLine 1 .button{b -> b.text \"wide\" .width 220 .action{b.openMenu{:: .item{:: .text \"a\"}}}}.button{b -> b.text \"small\" .width 60 .action{b.openMenu{:: .item{:: .text \"a\"}}}}}");
    assertEquals(List.of("wide of 220: right 0, below 4, width 220, the button is darker", "small of 60: right 0, below 4, width 150, the button is darker"), probe(tmp, root, "opened"));
  }
  @Test void theKeysToSelectCutCopyPasteAndUndoWorkInATextAlsoWithCommandOnMacOS(@TempDir Path tmp) throws IOException{
    var root= windowProject(tmp, ".pane{:: .textField{:: .text \"hello\" .width 200 .focus}}");
    var once= List.of("[]", "[hello]", "[hellohello]", "[hello]");
    var mac= System.getProperty("os.name").startsWith("Mac");
    assertEquals(mac ? Stream.concat(once.stream(), once.stream()).toList() : once, probe(tmp, root, "edits"));
  }
  @Test void theFolderThatTheDialogShowsCanBePicked(@TempDir Path tmp) throws IOException{
    var open= Files.createDirectory(tmp.resolve("open"));
    var root= unitTestsProject(tmp, "use base.Main as Main;\nPicks: Main{ sys -> sys.out.println(sys.nonPortable.desk.pick({})!) }\n");
    var out= main(root, List.of("-Dprobe.tmp="+open, "-javaagent:"+probeJar(tmp)+"=picks"));
    utils.Err.strCmp("[###]"+open.toRealPath().getFileName()+"[###]", out);
  }
  @Test void aRunOfUnitTestsWithNoTestLeavesALog(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, "use base.UnitTests as UnitTests;\nNothing: UnitTests{::}\n");
    main(root, List.of());
    try (var logs= Files.list(root.resolve(".out").resolve("logs").resolve("_base"))){ assertEquals("\n", Files.readString(OneOr.of("Expected one log", logs))); }
  }
  @Test void aTextAreaThatADividerMakesTallerShowsNoEmptySpaceBelowItsText(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Divided: Main{ sys -> sys.gui.run{f -> f.title "divided" .virtualPixelSpace(WidthNat#400, HeightNat#300)
  .content.split.textArea{:: .fill .text(("line" | "").repeat 40) }.and.pane{::}.with{:: .vertical .dividerPositions(base.Lists#100) }
  }}
""");
    var title= "The virtual pixels of the text of a text area that are below its view, after a drag of the divider below it:\n";
    utils.Err.strCmp(title+"0", title+String.join("\n", probe(tmp, root, "divider")));
  }
  void lastWordStays(Path tmp, String mode, String way) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Divided: Main{ sys -> sys.gui.run{f -> f.title "divided" .virtualPixelSpace(WidthNat#400, HeightNat#300)
  .content.split.textArea{:: .fill .text((1 =~~= 400).flow.map{n -> "w" + n}.join " ") }.and.pane{::}.with{:: .%s .dividerPositions(base.Lists#200) }
  }}
""".formatted(way));
    var title= "The last word that a text area shows, at first, after a drag of the divider that makes the text area smaller, and after a drag back:\n";
    var seen= probe(tmp, root, mode);
    utils.Err.strCmp(title+seen.stream().map(l -> (l.split(" ")[0]+" ").repeat(3).strip()).collect(Collectors.joining("\n")), title+String.join("\n", seen));
    assertEquals(3, seen.size());
    assertEquals("w400 w400 w400", seen.getLast());
  }
  @Test void theLastVisibleLineOfATextAreaStaysWhenItsHeightChanges(@TempDir Path tmp) throws IOException{ lastWordStays(tmp, "upwards", "vertical"); }
  @Test void theLastVisibleLineOfATextAreaStaysWhenItsWidthChanges(@TempDir Path tmp) throws IOException{ lastWordStays(tmp, "sideways", "horizontal"); }
  @Test void aDragHeldPastTheLeftEdgeOfATextAreaThatDoesNotWrapSelectsNothingOfTheLineBefore(@TempDir Path tmp) throws IOException{
    assertEquals(List.of("second line"), probe(tmp, "testGuiDragText", "hold"));
  }
  @Test void aDragPastTheLeftEdgeOfATextAreaThatDoesNotWrapSelectsToTheStartOfTheLineAlsoWhenReleasedAtOnce(@TempDir Path tmp) throws IOException{
    assertEquals(List.of("second line"), probe(tmp, "testGuiDragText", "flick"));
  }
  @Test void aButtonDoesNotRunWhenThePointerIsReleasedOverThePartThatItsPaneDoesNotShow(@TempDir Path tmp) throws IOException{
    var out= main(freshIntegrationRoot("testGuiClippedButton"), List.of("-javaagent:"+probeJar(tmp)+"=clipped"));
    assertEquals(List.of("chosen", "released at 40", "released at 90"), out.lines().filter(l -> l.equals("chosen") || l.startsWith("released at ")).toList());
  }
  @Test void theSpacesOfATextAreaThatWrapsGoOnANewLineAsLettersDo(@TempDir Path tmp) throws IOException{
    var title= "The virtual pixels of the widest displayed line of the text area of testGuiSpaces that are past the right edge of its view:\n";
    utils.Err.strCmp(title+"0", title+String.join("\n", probe(tmp, "testGuiSpaces", "lines")));
  }
  @Test void theCaretAfterTheSpacesAtTheEndOfADisplayedLineIsInTheView(@TempDir Path tmp) throws IOException{
    var title= "The virtual pixels of the caret of the text area of testGuiSpaces that are past the right edge of its view:\n";
    utils.Err.strCmp(title+"0", title+String.join("\n", probe(tmp, "testGuiSpaces", "caret")));
  }
  @Test void onActivateRunsEachTimeTheWindowBecomesTheActiveWindow(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
Active: Main{ sys -> sys.gui.run{f -> f.title "active" .onActivate{sys.out.println "GuiProbe active"} .content.pane{::}} }
""");
    var seen= probe(tmp, root, "activated");
    assertEquals(List.of("start", "active", "active"), seen.subList(seen.indexOf("start"), seen.size()));
  }
  @Test void theLinesInViewOfATextAreaStayWhenKeepLastRemovesTheStartOfTheText(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Lists as Lists;
use base.Slots as Slots;
use base.TextArea as TextArea;
use base.WidthNat as WidthNat;
use base.HeightNat as HeightNat;
Kept: Main{ sys -> Block#
  .let a= {Slots#[mut TextArea]}
  .return{sys.gui.run{f -> f.title "kept" .virtualPixelSpace(WidthNat#400, HeightNat#200).content.border{::
    .north.pane{p -> Block#(Lists#(90, 60, 3).flow.for{n -> Block#(p.button{:: .text("keep " + n) .action{Block#(a!.keepLast(n * 9), base.Void)}}, base.Void)}, p.fill)}
    .center.textArea{:: .fill .text((101 =~~= 200).flow.map{n -> "line " + n}.join("" |)) .save a}
    }}}
  }
""");
    var seen= probe(tmp, root, "kept");
    utils.Err.strCmp("top [line [###]], above [###], below 0, selected []", seen.get(0));
    utils.Err.strCmp("top [line [###]], above [###], below [###], selected [line [###]]", seen.get(1));
    assertEquals(seen.get(1), seen.get(2));
    utils.Err.strCmp("top [], above 0, below [###], selected []", seen.get(3));
  }
  @Test void aPressWhereTheCaretOfAnOffsetIsDrawnLeavesTheCaretThereAlsoInALineOfTwoDirections(@TempDir Path tmp) throws IOException{
    assertEquals(List.of("each offset is pressed"), probe(tmp, "testGuiHebrewDigits", "presses"));
  }
  void compileOk(String name){ var project= freshIntegrationRoot(name); compile(coordinator(project), project); }
  @Test void theInteractiveProjectsStillCompile(){
    for (var name : List.of("testGui1", "testGui2", "testGuiImg", "testGuiLive", "testGuiInput", "testGuiText", "testGuiTiles", "testGuiTextLines", "testGuiBusyPaste", "testGuiTabOrder", "testGuiStillFullScreen", "testGuiTranslucent", "testBasketball", "testTicTacToe")){ compileOk(name); }
  }
  // Two assets that generate the same auto-loaded type name (here "foo.txt" and "foo.png",
  // both auto-loading as "Foo") must be rejected end-to-end, before the frontend ever sees
  // the synthetic .autoloaded_assets.fear file, with a message naming the two real files
  // instead of blaming a file the user never wrote.
  @Test void assetAutoloadNameCollision(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii

jjj
_col/foo.txt
iii
hello
jjj
_col/foo.png
iii
ignored
""");
    var ex= assertThrows(UserError.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
Invalid path in this project folder.

Root: [###]
Path: "_col/foo.txt"

What went wrong
- Auto-loading both of these files would produce two declarations of the same type name.
  Name 1: "fear:/_col/foo.png"
  Name 2: "fear:/_col/foo.txt"
  Reason: Both would auto-load as the type "Foo".

How to fix
- Rename one of them so they are clearly distinct.
- Avoid two assets whose folder and file name produce the same auto-loaded type name.

We check this so that you[###]
""", ex.getMessage());
  }
  @Test void mainsAreListedByTheirNames(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("hi")}
jjj
_col/more.fear
iii
Again:Main{s->base.Debug#("again")}
""");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Again": [[], []],
    "col.Hello": [[], []]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
    assertEquals(Set.of("col.Again", "col.Hello"), files(mains(coordinator(root), root)));
  }
  @Test void theConcreteDataReadAndDataEditTypesAreListed(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.DataRead as DataRead;
use base.DataEdit as DataEdit;
Pub: DataRead{}
Archive: Pub{}
Diary: DataEdit{}
Shape: DataRead{ .extra: base.Nat }
""");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {},
  "attenuators": [],
  "dataRead": ["col.Archive", "col.Pub"],
  "dataEdit": ["col.Diary"]
}
""", manifests(root));
  }
  @Test void aCaptureFreeMainDeclaredInAMethodIsListedLikeTheOnesItRuns(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.CaptureFree as CaptureFree;
Top:Main{s->base.Debug#(`top`)}
MkFree:{.mk:Main->Free:Main,CaptureFree{s->base.Debug#(`free`)}}
""");
    utils.Err.strCmp("free\ntop\n", coordinator(root).main(root, stLib));
    assertEquals(Set.of("col.Free", "col.Top"), files(mains(coordinator(root), root)));
  }
  @Test void aMainWithGenericParametersIsRefused(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(`plain`)}
Hello[X]:Main{s->base.Debug#(`generic`)}
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
In file: fear:/_col/_rank_app.fear

003| Hello[X]:Main{s->base.Debug#(`generic`)}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "Hello[_]"
Type declaration "Hello[_]" implements "Main" and has generic type parameters.
A type implementing "Main" must have zero generic type parameters.
Error 7 WellFormedness""", ex.getMessage());
  }
  @Test void aSourceFileThatIsNotUtf8IsAUserError(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(`hi`)}
""");
    Fs.write(root.resolve("_col", "notes.fear"), new byte[]{'/', '/', 'c', 'a', 'f', (byte)0xE9, '\n'});
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
[###]Path: "_col/notes.fear"

This file is not valid UTF-8 text.
The first invalid byte sequence is on line 1, at byte offset 5 (counting from zero).
Fearless reads the source files of a project as UTF-8 text.
Save the file again as UTF-8, or remove it from the project folder.
""", ex.getMessage());
  }
  @Test void aPackageNamedAfterAJavaKeywordRuns(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_int/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(`hi`)}
""");
    utils.Err.strCmp("hi\n", coordinator(root).main(root, stLib));
  }
  @Test void aStackTraceNamesTypesAndMethodsEndingWithPrimes(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
App:Main{s->Box'.go'}
Box':{.go':Void->Bar.bar'}
Bar:{.bar':Void->Error.msg"AAAAh"}
""");
    utils.Err.strCmp("""
AAAAh
imm Bar.bar' error line: 6 in file _p/_rank_app.fear
imm Box'.go' error line: 5 in file _p/_rank_app.fear
imm App.main(_) error line: 4 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aStackTraceNamesTheFramesOfALiteralAfterTheMethodItIsWrittenIn(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
use base.Nat as Nat;
use base.MF as MF;
use base.Lists as Lists;
use base.Block as Block;
use base.CaptureFree as CaptureFree;
use base.Cache as Cache;
Foo:{ .go: Void -> Error.msg "boom"; .goN(n: Nat): Void -> Error.msg (n.str); .nat: Nat -> Error.msg "boomNat" }
Run:{ #(f: mut MF[Void]): Void -> f# }
A:{ .z: Void }
Mk:{ .mk: A -> Bar:A{ .z -> Foo.go } }
Top:MF[Void]{ # -> Foo.go }
CF:CaptureFree{ .go: Void -> Foo.go }
_Priv:{ .go: Void -> Foo.go }
Cap:{ #(n: Nat): Void -> Run#{ Foo.goN n } }
G[X]:{ .go(x: X): Void -> Foo.go }
A01TryRethrow:Main{s -> s.try#{Foo.go}!}
A02InferredLambda:Main{s -> Run#{Foo.go}}
A03NamedLambda:Main{s -> Run#(Go:MF[Void]{ # -> Foo.go })}
A04NamedLiteralInMethod:Main{s -> Mk.mk.z}
A05TopLevelNamed:Main{s -> Run#(Top)}
A06CaptureFree:Main{s -> CF.go}
A07Private:Main{s -> _Priv.go}
A08Capturing:Main{s -> Cap#5}
A09Nested:Main{s -> Run#{ Run#{ Foo.go } }}
A10Flow:Main{s -> Block#(Lists#(1,2).flow.map{x -> Foo.nat}.list, Void)}
A11Generic:Main{s -> G[Nat].go(1)}
A12Block:Main{s -> Block#
  .do{ base.Debug#("one") }
  .do{ Foo.go }
  .do{ base.Debug#("three") }
  .done
  }
A13CacheFunction:Main{s -> Block#(Cache#({Foo.nat}), Void)}
""");
    utils.Err.strCmp("""
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm A01TryRethrow.main(_) error line: 19 in file _p/_rank_app.fear
imm A01TryRethrow.main(_) error line: 19 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm A02InferredLambda.main(_) error line: 20 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm A02InferredLambda.main(_) error line: 20 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
mut Go# error line: 21 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm A03NamedLambda.main(_) error line: 21 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm Bar.z error line: 13 in file _p/_rank_app.fear
imm A04NamedLiteralInMethod.main(_) error line: 22 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
mut Top# error line: 14 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm A05TopLevelNamed.main(_) error line: 23 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm CF.go error line: 15 in file _p/_rank_app.fear
imm A06CaptureFree.main(_) error line: 24 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm _Priv.go error line: 16 in file _p/_rank_app.fear
imm A07Private.main(_) error line: 25 in file _p/_rank_app.fear
5
imm Foo.goN(_) error line: 10 in file _p/_rank_app.fear
imm Cap#(_) error line: 17 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm Cap#(_) error line: 17 in file _p/_rank_app.fear
imm A08Capturing.main(_) error line: 26 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm A09Nested.main(_) error line: 27 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm A09Nested.main(_) error line: 27 in file _p/_rank_app.fear
imm Run#(_) error line: 11 in file _p/_rank_app.fear
imm A09Nested.main(_) error line: 27 in file _p/_rank_app.fear
boomNat
imm Foo.nat error line: 10 in file _p/_rank_app.fear
imm A10Flow.main(_) error line: 28 in file _p/_rank_app.fear
mut Flow[_].map(_) error line: [###] in file datatypes/collections/flows/flow.fear
mut Flow[_].flatMapMut(_) error line: [###] in file datatypes/collections/flows/flow.fear
mut Flow[_].eList error line: [###] in file datatypes/collections/flows/flow.fear
mut Flow[_].list error line: [###] in file datatypes/collections/flows/flow.fear
imm A10Flow.main(_) error line: 28 in file _p/_rank_app.fear
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm G[_].go(_) error line: 18 in file _p/_rank_app.fear
imm A11Generic.main(_) error line: 29 in file _p/_rank_app.fear
one
boom
imm Foo.go error line: 10 in file _p/_rank_app.fear
imm A12Block.main(_) error line: 32 in file _p/_rank_app.fear
boomNat
imm Foo.nat error line: 10 in file _p/_rank_app.fear
imm A13CacheFunction.main(_) error line: 36 in file _p/_rank_app.fear
imm Cache#(_) error line: [###] in file caching.fear
imm A13CacheFunction.main(_) error line: 36 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aStackTraceNamesTheFramesOfALambdaAfterTheMethodOfTheNamedLiteralItIsWrittenIn(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
use base.Nat as Nat;
use base.MF as MF;
Foo:{ .go(n: Nat): Void -> Error.msg "boom" }
Run:{ #(f: mut MF[Void]): Void -> f# }
Job:{ .run(n: Nat): Void }
Capturing:{ .job: Job -> A1:Job{ .run(n) -> Run#{Foo.go(n)} } }
NotCapturing:{ .job: Job -> A2:Job{ .run(n) -> Run#{Foo.go(5)} } }
M1:Main{s -> Capturing.job.run(5)}
M2:Main{s -> NotCapturing.job.run(5)}
""");
    utils.Err.strCmp("""
boom
imm Foo.go(_) error line: 6 in file _p/_rank_app.fear
imm A1.run(_) error line: 9 in file _p/_rank_app.fear
imm Run#(_) error line: 7 in file _p/_rank_app.fear
imm A1.run(_) error line: 9 in file _p/_rank_app.fear
imm M1.main(_) error line: 11 in file _p/_rank_app.fear
boom
imm Foo.go(_) error line: 6 in file _p/_rank_app.fear
imm A2.run(_) error line: 10 in file _p/_rank_app.fear
imm Run#(_) error line: 7 in file _p/_rank_app.fear
imm A2.run(_) error line: 10 in file _p/_rank_app.fear
imm M2.main(_) error line: 12 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aStackTraceNamesTheFramesOfAnInheritedMethodOnlyAfterTheTypeThatDeclaresIt(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
Job:{ .run: Void }
Failing:{ .run: Void -> Error.msg "boom" }
OneParent:Failing{ }
TwoParents:Job,Failing{ }
WithOther:Job,Failing{
  .other: Void -> this.run;
  }
M1:Main{s -> OneParent.run}
M2:Main{s -> TwoParents.run}
M3:Main{s -> WithOther.run}
""");
    utils.Err.strCmp("""
boom
imm Failing.run error line: 5 in file _p/_rank_app.fear
imm M1.main(_) error line: 11 in file _p/_rank_app.fear
boom
imm Failing.run error line: 5 in file _p/_rank_app.fear
imm M2.main(_) error line: 12 in file _p/_rank_app.fear
boom
imm Failing.run error line: 5 in file _p/_rank_app.fear
imm M3.main(_) error line: 13 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aGroupMayDifferOnlyByCaseFromTheNameOfAFolderOfAssets(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
//@Group "Texts"
Door:{}
Hello:Main{s -> base.Debug#("hi")}
jjj
_p/texts/foo.txt
iii
foo
""");
    utils.Err.strCmp("hi\n", coordinator(root).main(root, stLib));
  }
  @Test void aProcessStartedByAMainWritesIntoTheLogOfThatMain(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.Log as Log;
use base.Void as Void;
Child: InfoMain{ sys, arg -> Block#(Log.log "child", arg) }
Parent: Main{ sys -> Block#
  .do{ Log.log "parent before" }
  .do{ sys.sync.locked(base.Lists#(sys.sync.start(Child, Infos.msg "", {})), {}, {}, {_ -> Void}) }
  .return{ Log.log "parent after" }
  }
""");
    utils.Err.strCmp("", coordinator(root).main(root, stLib));
    var logs= Fs.walk(root.resolve(".out").resolve("logs"), s -> s.filter(Fs::isRegularFile).map(Fs::readUtf8).toList());
    var parent= OneOr.of("one log holding the lines of Parent", logs.stream().filter(l -> l.contains("parent before")));
    utils.Err.strCmp("[###] parent before\n[###] child\n[###] parent after\n", parent);
    assertEquals(List.of(), logs.stream().flatMap(String::lines).filter(l -> l.endsWith(" interrupted here")).toList());
  }
  @Test void aMainThatLogsAfterAProcessItStartedWritesIntoTheSameLog(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.Log as Log;
use base.Void as Void;
Child: InfoMain{ sys, arg -> Block#(Log.log "child", arg) }
Parent: Main{ sys -> Block#
  .do{ sys.sync.locked(base.Lists#(sys.sync.start(Child, Infos.msg "", {})), {}, {}, {_ -> Void}) }
  .return{ Log.log "parent after" }
  }
""");
    utils.Err.strCmp("", coordinator(root).main(root, stLib));
    var logs= Fs.walk(root.resolve(".out").resolve("logs"), s -> s.filter(Fs::isRegularFile).map(Fs::readUtf8).toList());
    utils.Err.strCmp("[###] child\n[###] parent after\n", OneOr.of("one log holding the line of Child", logs.stream().filter(l -> l.contains("child"))));
    assertEquals(List.of(), logs.stream().flatMap(String::lines).filter(l -> l.endsWith(" interrupted here")).toList());
  }
  @Test void theLogThatOnlyAStartedProcessWritesIsClosedWhenTheProgramEnds(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Block as Block;
use base.Log as Log;
use base.Void as Void;
Child: InfoMain{ sys, arg -> Block#(Log.log "child", arg) }
Parent: Main{ sys -> sys.sync.locked(base.Lists#(sys.sync.start(Child, Infos.msg "", {})), {}, {}, {_ -> Void}) }
""");
    utils.Err.strCmp("", coordinator(root).main(root, stLib));
    utils.Err.strCmp("", coordinator(root).main(root, stLib));
    var logs= Fs.walk(root.resolve(".out").resolve("logs"), s -> s.filter(Fs::isRegularFile).toList());
    assertEquals(List.of(1L, 1L), logs.stream().map(l -> Fs.readUtf8(l).lines().filter(t -> t.endsWith(" child")).count()).toList());
    assertEquals(List.of(), logs.stream().map(l -> l.getFileName().toString()).filter("log.log"::equals).toList());
  }
  @Test void aProgramThatDoesNotLogLeavesTheLogOfAnInterruptedRunForTheNextProgramThatLogs(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    var program= """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.FileLog as FileLog;
PkgLog: FileLog{}
Quiet: Main{ sys -> Block#(PkgLog, BODY) }
""";
    var logs= root.resolve(".out").resolve("logs").resolve("_p");
    Fs.writeUtf8(logs.resolve("pkg_log.log"), "killed\n");
    FsDsl.materialize(root, program.replace("BODY", "sys.out.println \"quiet\""));
    utils.Err.strCmp("quiet\n", coordinator(root).main(root, stLib));
    assertEquals("killed\n", Fs.readUtf8(logs.resolve("pkg_log.log")));
    FsDsl.materialize(root, program.replace("BODY", "PkgLog.log \"now\""));
    utils.Err.strCmp("", coordinator(root).main(root, stLib));
    var texts= Fs.walk(logs, s -> s.filter(Fs::isRegularFile).sorted().map(Fs::readUtf8).toList());
    assertEquals(2, texts.size());
    utils.Err.strCmp("killed\n\n[###] interrupted here\n", texts.getFirst());
    utils.Err.strCmp("[###] now\n", texts.getLast());
  }
  @Test void anUncaughtErrorShowsAnInfoThatIsNotAMsg(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Infos as Infos;
L:Main{s -> Error!(Infos.list(Infos.msg "first", Infos.msg "second"))}
M:Main{s -> Error!(Infos.map("msg", Infos.msg "a", "code", Infos.msg "seven"))}
""");
    utils.Err.strCmp("""
first
second
imm L.main(_) error line: 4 in file _p/_rank_app.fear
code: "seven"
a
imm M.main(_) error line: 5 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void anUncaughtErrorShowsTheOperatorOfItsFrame(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
Ops:{+-*%/<>=!&|^~?#\\(x: Void): Void -> Error.msg "boom"}
App:Main{s -> Ops +-*%/<>=!&|^~?#\\ Void}
""");
    utils.Err.strCmp("""
boom
imm Ops+-*%/<>=!&|^~?#\\(_) error line: 4 in file _p/_rank_app.fear
imm App.main(_) error line: 5 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aMainEndingWithAnErrorEndsItsProgramWithExitCode1(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
App:Main{s -> Error.msg "boom"}
""");
    coordinator(root).main(root, stLib);
    assertEquals(List.of(1), exitCodes);
  }
  @Test void mainsEndingWithoutErrorsEndTheirProgramWithExitCode0(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Void as Void;
A:Main{s -> Void}
B:Main{s -> Void}
""");
    coordinator(root).main(root, stLib);
    assertEquals(List.of(0), exitCodes);
  }
  @Test void anUncaughtRethrownErrorShowsTheFramesOfItsFirstThrow(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Error as Error;
use base.Void as Void;
Foo:{.go: Void -> Error.msg "boom"}
App:Main{s -> s.try#{Foo.go}!}
""");
    utils.Err.strCmp("""
boom
imm Foo.go error line: 4 in file _p/_rank_app.fear
imm App.main(_) error line: 5 in file _p/_rank_app.fear
imm App.main(_) error line: 5 in file _p/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void aCacheWithNoArgumentsKeepsItsFailure(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Str as Str;
use base.Error as Error;
use base.System as System;
use base.Cache as Cache;
use base.CacheF as CacheF;
Answer:CacheF[Str]{ Block#(Debug#("computing"), Error.msg "boom") }
Ask:{ #(s: mut System): Str -> s.try#{Cache#(Answer)}.run{.ok x -> x; .info i -> (i.getMap.get "info").getMsg} }
Hello:Main{s->Block#
  .do{ Debug#(Ask#(s)) }
  .do{ Debug#(Ask#(s)) }
  .done
  }
""");
    utils.Err.strCmp("""
computing
boom
boom
""", coordinator(root).main(root, stLib));
  }
  @Test void aRememberedFailureStaysTheSameAfterTheCleanersOfTwoFilesThrowIt(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Str as Str;
use base.Nat as Nat;
use base.Info as Info;
use base.Error as Error;
use base.Try as Try;
use base.Cache as Cache;
use base.CacheF as CacheF;
use base.System as System;
use base.TxtFile as TxtFile;
use base.StrFixer as StrFixer;
use base.StrCleaners as StrCleaners;
Letter: CacheF[Nat,Str]{ n -> n.get == 233 ? { .then -> "e"; .else -> Error.msg("no letter for "+(n.get.str)) } }
LetterOf: { #(n: Nat): Str -> Cache#(n.norm, Letter) }
Letters: StrFixer{ _, _, _, rejectedValue -> LetterOf#rejectedValue }
Failure: { #(n: Nat): Info -> Try#{LetterOf#n}.run{ .ok s -> s.info; .info i -> i } }
Read: { #(s: mut System, f: TxtFile): Info -> Try#(s.iso.self, {t -> Block#
  .openIso r = t
  .return{ f.readStr(r.assetRead, StrCleaners.utf8OrElse{Letters}) }
  }).run{ .ok text -> text.info; .info i -> i } }
Hello: Main{s -> Block#
  .do{ Debug#(Failure#8364) }
  .do{ Debug#(Read#(s, First)) }
  .do{ Debug#(Read#(s, Second)) }
  .do{ Debug#(Failure#8364) }
  .done
  }
jjj
_col/first.txt
iii
ab\u20AC
jjj
_col/second.txt
iii
abc
d\u20AC
""");
    utils.Err.strCmp("""
"no letter for 8364"
{"col":"5","line":"1","msg":"no letter for 8364"}
{"col":"4","line":"2","msg":"no letter for 8364"}
"no letter for 8364"
""", main(root, List.of()));
  }
  @Test void aSingletonRunsAZeroArgumentMethodAtEveryCall(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Str as Str;
use base.Nat as Nat;
use base.Cache as Cache;
use base.CacheF as CacheF;
Family:{ .name: Str; .greeting: Str -> Block#(Debug#("greeting "+(this.name)), "hi "+(this.name)) }
FamilyA:Family{ .name -> "a" }
FamilyOf:{ #(n: Str): Family -> {.name -> n} }
OnceF:CacheF[Nat]{ # -> Block#(Debug#("onceF"), 5) }
Hello:Main{s->Block#
  .do{ Debug#(FamilyA.greeting) }
  .do{ Debug#(FamilyA.greeting) }
  .let c= {FamilyOf#"c"}
  .do{ Debug#(c.greeting) }
  .do{ Debug#(c.greeting) }
  .do{ Debug#(Cache.of OnceF) }
  .do{ Cache.flush OnceF }
  .do{ Debug#(Cache.of OnceF) }
  .done
  }
""");
    utils.Err.strCmp("""
greeting a
hi a
greeting a
hi a
greeting c
hi c
greeting c
hi c
onceF
5
onceF
5
""", coordinator(root).main(root, stLib));
  }
  @Test void aFlushReachesAZeroArgumentMethodReturningACachedResult(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Nat as Nat;
use base.Cache as Cache;
use base.CacheF as CacheF;
Answer:{ #: Nat -> Cache#(AnswerF) }
AnswerF:CacheF[Nat]{ Block#(Debug#("computing"), 42) }
Hello:Main{s->Block#
  .do{ Debug#(Answer#) }
  .do{ Cache.flush(AnswerF) }
  .do{ Debug#(Answer#) }
  .done
  }
""");
    utils.Err.strCmp("""
computing
42
computing
42
""", coordinator(root).main(root, stLib));
  }
  @Test void aCaptureFreeObjectIsACacheKey(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Str as Str;
use base.Cache as Cache;
use base.CacheF as CacheF;
use base.CaptureFree as CaptureFree;
Letter:CaptureFree{ .get: Str }
A:Letter{ .get -> "a" }
B:Letter{ .get -> "b" }
Show:CacheF[Letter,Str]{ x -> Block#(Debug#("computing "+(x.get.get)), x.get.get) }
Hello:Main{s->Block#
  .do{ Debug#(Cache#(Cache.normCaptureFree[Letter](A,{::}), Show)) }
  .do{ Debug#(Cache#(Cache.normCaptureFree[Letter](A,{::}), Show)) }
  .do{ Debug#(Cache#(Cache.normCaptureFree[Letter](B,{::}), Show)) }
  .done
  }
""");
    utils.Err.strCmp("""
computing a
a
a
computing b
b
""", coordinator(root).main(root, stLib));
  }
  @Test void bytesPrintedOneByOneReachTheOutputWhenTheMainEnds(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
Hello:Main{s->Block#(s.out.byte(72 .getByte), s.out.byte(105 .getByte))}
""");
    utils.Err.strCmp("Hi", coordinator(root).main(root, stLib));
  }
  @Test void theTypeCaptureFreeItselfIsACacheKey(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Str as Str;
use base.Cache as Cache;
use base.CacheF as CacheF;
use base.CaptureFree as CaptureFree;
Show:CacheF[CaptureFree,Str]{ x -> Block#(Debug#("computing"), "c") }
Hello:Main{s->Block#
  .do{ Debug#(Cache#(Cache.normCaptureFree(CaptureFree{}, {::}), Show)) }
  .do{ Debug#(Cache#(Cache.normCaptureFree(CaptureFree{}, {::}), Show)) }
  .done
  }
""");
    utils.Err.strCmp("""
computing
c
c
""", coordinator(root).main(root, stLib));
  }
  @Test void aCacheReprFIsNotFlushedByCacheFlush(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Cache as Cache;
use base.CacheReprF as CacheReprF;
use base.Var as Var;
use base.Nat as Nat;
use base.Str as Str;
Show: CacheReprF[Var[Nat],Str]{n -> n.get.str}
Hello:Main{s->Cache.flush(Show)}
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("""
In file: fear:/_col/_rank_app.fear

008| Hello:Main{s->Cache.flush(Show)}
   |            ---~~~~~~~~~~~~^^^^~

While inspecting method "Hello.main(_)" (line 8)
This call to method "Cache.flush(_)" cannot typecheck.
Argument 1 has type "iso Show".
That is not a subtype of "base.CacheHandler" (the type required by the method signature).
Error 8 TypeError""", ex.getMessage());
  }
  @Test void anEnumerationFamilyListsItsValuesOnceForEachCachedMethod(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Enum as Enum;
use base.Enums as Enums;
use base.Lists as Lists;
use base.Cache as Cache;
Suit: Enum[Suit]{ read .self->this; .id->{::};
  Suits: Enums[Suit]{Block#(Debug#("listing suits"), Lists#(
    Hearts: Suit{},
    Spades: Suit{}
    ))};
  }
Coin: Enum[Coin]{ read .self->this; .id->{::};
  Coins: Enums[Coin]{Block#(Debug#("listing coins"), Lists#(
    Gold: Coin{},
    Silver: Coin{}
    ))};
  }
Hello:Main{s->Block#
  .do{ Debug#(Hearts.index) }
  .do{ Debug#(Spades.index) }
  .do{ Debug#(Suits.list.size) }
  .do{ Debug#(Suits.list.size) }
  .do{ Debug#(Silver.index) }
  .do{ Debug#(Spades.norm.get.index) }
  .done
  }
""");
    utils.Err.strCmp("""
listing suits
0
1
listing suits
2
2
listing coins
1
1
""", coordinator(root).main(root, stLib));
  }
  @Test void anAssetWhoseNameStartsWithUnderscoreAutoLoadsAsAPrivateType(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(_Notes.path)}
jjj
_col/_notes.txt
iii
hello
""");
    coordinator(root).main(root, stLib);
  }
  @Test void aPackageInsideAFolderOrAZipReadsItsAutoloadedAssets(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
hello.fearless
iii

jjj
libs/_folder_kit/_rank_app.fear
iii
use base.Main as Main;
InFolder:Main{s->base.Debug#(Note.readStr(s.assetRead, base.StrCleaners.utf8))}
jjj
libs/_folder_kit/note.txt
iii
note in a folder
jjj
text_kit.zip/_text_kit/_rank_app.fear
iii
use base.Main as Main;
InZip:Main{s->base.Debug#(Note.readStr(s.assetRead, base.StrCleaners.utf8))}
jjj
text_kit.zip/_text_kit/note.txt
iii
note in a zip
""");
    utils.Err.strCmp("note in a folder\nnote in a zip\n", main(root, List.of()));
  }
  // TxtFile/ImageFile are ordinary public types: any Fearless type can implement one and
  // override .path/.diskPath/.originalFileName with whatever literal it
  // likes. A forged implementer that copies a real asset's .path but points .diskPath at a file
  // the compiler never auto-imported (here a plain .dat file, which no AutoloadHandler ever
  // matches) must be rejected, never read - while a real auto-loaded asset (Note, from note.txt)
  // still works.
  @Test void aForgedAutoloadedAssetCannotReadAFileTheCompilerDidNotAutoImport(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;

Forged: base.TxtFile{
  .path: base.Str -> "fear:/_col/secret.dat";
  .diskPath: base.Str -> "_col/secret.dat";
  .originalFileName: base.Str -> "secret.dat";
  }

ReadsForgedAsset: Main{s->base.Debug#(Forged.readStr(s.assetRead, base.StrCleaners.utf8))}
ReadsLegitAsset: Main{s->base.Debug#(Note.readStr(s.assetRead, base.StrCleaners.utf8))}
jjj
_col/secret.dat
iii
TOP-SECRET-NOT-AN-ASSET
jjj
_col/note.txt
iii
REAL ASSET CONTENT
""");
    var out= coordinator(root).main(root, stLib);
    assertFalse(out.contains("TOP-SECRET-NOT-AN-ASSET"), out);
    utils.Err.strCmp("[###]was not recognized by the compiler as auto-imported[###]", out);
    utils.Err.strCmp("[###]REAL ASSET CONTENT[###]", out);
  }
  void openedFileOk(String name, Path folder){
    var root= folder.resolve("testOpenedFile");
    Fs.copyTree(freshIntegrationRoot("testOpenedFile"), root);
    var pub= folder.resolve("pub");
    Fs.writeUtf8(pub.resolve("data.fearless"), "");
    Fs.of(() -> Fs.write(pub.resolve("cut8.bin"), new byte[]{'a', (byte)0xE2, (byte)0x82}));
    Fs.of(() -> Fs.write(pub.resolve("cut16.bin"), new byte[]{'a', 0, 0x3D, (byte)0xD8}));
    Fs.of(() -> Fs.write(pub.resolve("mixed.bin"), new byte[]{'a', '\r', '\n', 'b', '\r', 'c', (byte)0xE2, (byte)0x80, (byte)0xA8, 'd', (byte)0xEF, (byte)0xBB, (byte)0xBF, 'e', (byte)0xCC, (byte)0x81, (byte)0xFF, '\n'}));
    var file= folder.resolve("not"+(Fs.isWindows() ? "é" : "\t")+"s.txt");
    Fs.writeUtf8(file, "caf\u00e9 time");
    unitTestsOk(name, root, List.of("-DfearlessData.open.Pub="+PathClassLoader.argOf(pub), lock("open.Pub", pub), "-DfearlessInput.file="+PathClassLoader.argOf(file)));
  }
  @Test void testOpenedFile(@TempDir Path tmp){ openedFileOk("testOpenedFile", tmp); }
  static Path notUnicode(Path tmp){
    if (Fs.isLinux()){ return Path.of(URI.create(tmp.toUri()+"caf%E9")); }
    if (Fs.isWindows()){ return tmp.resolve("caf\u00e9 \ud83d\ude00 \u4e2d \ud800"); }
    return tmp.resolve("caf\u00e9 \ud83d\ude00 \u4e2d");
  }
  @Test void aProjectInAFolderWhoseNameIsNotUtf8CompilesAndRuns(@TempDir Path tmp){ openedFileOk("testOpenedFileNotUtf8", notUnicode(tmp)); }
  @Test void testNoOpenedFile(){ testOk("testNoOpenedFile"); }
  @Test void aProjectOfSeveralPackagesInAFolderWhoseNameIsNotUtf8PassesItsTests(@TempDir Path tmp){
    var root= notUnicode(tmp).resolve("testAssets");
    Fs.copyTree(freshIntegrationRoot("testAssets"), root);
    unitTestsOk("testAssetsNotUtf8", root, List.of());
  }
  static Path zipped(Path folder, Path to, String name) throws IOException{
    Fs.ensureDir(to);
    try (var out= new java.util.zip.ZipOutputStream(Files.newOutputStream(to.resolve(name)))){
      for (var f : Fs.walk(folder, s -> s.filter(Fs::isRegularFile).sorted().toList())){
        out.putNextEntry(new java.util.zip.ZipEntry(folder.relativize(f).toString().replace('\\', '/')));
        out.write(Fs.readAllBytes(f));
        out.closeEntry();
      }
    }
    return to;
  }
  @Test void aZippedProjectGetsTheGeneratedTestsOfThatProject(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
hello.zip/hello.fearless
iii

jjj
hello.zip/_p/_rank_app.fear
iii
use base.Nat as Nat;
Calc:{
  //> .check{Calc.inc(1) .assertEq 5}
  .inc(n: Nat): Nat -> n + 1;
  }
""");
    utils.Err.strCmp("Test failure _Calc_Examples at line: 3 in file: _p/_rank_app.fear\n[###]", main(root, List.of()));
  }
  @Test void aZippedProjectPassesItsTests(@TempDir Path tmp) throws IOException{
    var name= Fs.isWindows() ? "My App (1);caf\u00e9.zip" : "My \"App\" (1);\\caf\u00e9.zip";
    unitTestsOk("testAssetsZipped", zipped(freshIntegrationRoot("testAssets"), tmp.resolve("zipped"), name), List.of());
  }
  @Test void aZippedProjectCompilesAsTheSameProjectInAFolder(@TempDir Path tmp) throws Exception{
    var folder= claimsProject(tmp, """
Foo:Main, Shortcut[IconsFoo]{s->base.Debug#(`foo`)}
jjj
.old/_gone/_rank_app.fear
iii
Gone:{}
""");
    var root= zipped(folder, tmp.resolve("zipped"), "My App (1).zip");
    Fs.writeUtf8(root.resolve(".out").resolve("logs").resolve("_base").resolve("log.log"), "");
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("col")), coordinator(root).packages(root, "code"));
    compile(coordinator(folder), folder);
    compile(coordinator(root), root);
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.upToDate, List.of("col"), List.of()), coordinator(root).packages(root, "code"));
    assertEquals(manifests(folder).replace("\"_col/icons/foo.png\"", "\".//_col/icons/foo.png\""), manifests(root));
    var claim= mains(coordinator(root), root).mains().get("col.Foo").shortcuts().getFirst();
    assertArrayEquals(Fs.readAllBytes(folder.resolve("_col").resolve("icons").resolve("foo.png")), Coordinator.iconBytes(root, stLib, claim));
    utils.Err.strCmp("foo\n", coordinator(root).main(root, stLib));
  }
  @Test void testGuiNoScreen(){ unitTestsOk("testGuiNoScreen", freshIntegrationRoot("testGuiNoScreen"), List.of("-Djava.awt.headless=true")); }
  @Test void testMissingOpenedFile(@TempDir Path tmp){ unitTestsOk("testMissingOpenedFile", freshIntegrationRoot("testMissingOpenedFile"), List.of("-DfearlessInput.file="+PathClassLoader.argOf(tmp.resolve("gone.txt")))); }
  static List<String> fearPaths(Path data){ return new RealSourceOracleWithZip(data).allFiles().stream().map(Ref::fearPath).toList(); }
  static String fearFile(Path data, String fearPath){ return OneOr.of(fearPath, new RealSourceOracleWithZip(data).allFiles().stream().filter(r -> r.fearPath().equals(fearPath))).loadString(); }
  @Test void testDataProjects(@TempDir Path tmp) throws IOException{
    var pub= tmp.resolve("pub");
    FsDsl.materialize(pub, """
data.fearless
iii

jjj
readme.txt
iii
hi
jjj
notes/a.txt
iii
first
jjj
.hidden/secret.txt
iii
secret
jjj
pics.zip/one.txt
iii
inside
jjj
pics.zip/deep/two.txt
iii
deeper
jjj
pics.zip/inner.zip/three.txt
iii
nested
jjj
todo/item.txt
iii
milk
""");
    var notes= tmp.resolve("notes");
    FsDsl.materialize(notes, """
data.fearless
iii

jjj
readme.txt
iii
hi
jjj
wz.zip/deep/two.txt
iii
deeper
jjj
wn.zip/inner.zip/three.txt
iii
nested
jjj
wf.zip/one.txt
iii
one
jjj
d1.zip/keep.txt
iii
keep
jjj
d1.zip/inner.zip/three.txt
iii
three
jjj
d2.zip/one.txt
iii
one
jjj
d2.zip/two.txt
iii
two
jjj
d3.zip/one.txt
iii
one
jjj
d4/a.txt
iii
a
jjj
of/keep.txt
iii
keep
jjj
of/sub/a.txt
iii
a
jjj
of/sub/deeper/b.txt
iii
b
jjj
of/sub/.hidden/c.txt
iii
c
jjj
zf.zip/keep.txt
iii
keep
jjj
zf.zip/sub/a.txt
iii
a
jjj
zf.zip/sub/deeper/b.txt
iii
b
jjj
zn.zip/keep.txt
iii
keep
jjj
zn.zip/inner.zip/a.txt
iii
a
jjj
ow/a.txt
iii
a
jjj
ow/sub/b.txt
iii
b
jjj
zw.zip/a.txt
iii
a
jjj
zw.zip/sub/b.txt
iii
b
jjj
op/sub/a.txt
iii
a
jjj
zp.zip/sub/a.txt
iii
a
jjj
mv.zip/one.txt
iii
inside
jjj
todo/item.txt
iii
milk
""");
    var broken= tmp.resolve("broken");
    Fs.writeUtf8(broken.resolve("data.fearless"), "");
    Fs.writeUtf8(broken.resolve("notes").resolve("Bad.txt"), "bad");
    var zippedPub= zipped(pub, tmp.resolve("zipped_pub"), "My Pub (1).zip");
    var zippedNotes= zipped(notes, tmp.resolve("zipped_notes"), "My Notes (1).zip");
    dataProjectsOk("testDataProjects", tmp, pub, notes, broken);
    assertEquals(List.of(true, true, true, true, true, false, false, false, false, false, false, false, false, false, false, false), Stream.of("wz.zip", "wn.zip", "wf.zip", "zf.zip", "zn.zip", "wz", "wn", "wf", "d3.zip", "d4", "ow", "zw.zip", "op", "zp.zip", "of/sub", ".00000000-0000-0000-0000-000000000000.tmp").map(n -> Fs.exists(notes.resolve(n))).toList());
    dataProjectsOk("testDataProjectsZipped", tmp, zippedPub, zippedNotes, broken);
    assertEquals(List.of("My Notes (1).zip"), Fs.list(zippedNotes).map(p -> p.getFileName().toString()).toList());
  }
  private void dataProjectsOk(String name, Path tmp, Path pub, Path notes, Path broken){
    Fs.writeUtf8(notes.resolve(".00000000-0000-0000-0000-000000000000.tmp").resolve("left.txt"), "left");
    var diary= tmp.resolve("diary");
    Fs.writeUtf8(diary.resolve("data.fearless"), "");
    unitTestsOk(name, freshIntegrationRoot("testDataProjects"), List.of(
      "-DfearlessData.data.Pub="+PathClassLoader.argOf(pub), lock("data.Pub", pub),
      "-DfearlessData.data.Notes="+PathClassLoader.argOf(notes), lock("data.Notes", notes),
      "-DfearlessData.data.Diary="+PathClassLoader.argOf(diary), lock("data.Diary", diary),
      "-DfearlessData.data.Broken="+PathClassLoader.argOf(broken), lock("data.Broken", broken),
      "-DfearlessData.data.Gone="+PathClassLoader.argOf(tmp.resolve("gone")), lock("data.Gone", tmp.resolve("gone"))));
    assertEquals(List.of("fear:/ascii.txt", "fear:/d1/keep.txt", "fear:/d2/two.txt", "fear:/data.fearless", "fear:/fresh/deeper/c.txt", "fear:/latin1.txt", "fear:/lk/a.txt", "fear:/mv/one.txt", "fear:/of/keep.txt",
      "fear:/raw.bin", "fear:/readme.txt", "fear:/todo/item.txt", "fear:/u16.txt", "fear:/u32.txt", "fear:/w1/b.txt",
      "fear:/wf/new/five.txt", "fear:/wf/one.txt", "fear:/wn/inner/three.txt", "fear:/wz/deep/four.txt", "fear:/wz/deep/two.txt", "fear:/zf/keep.txt", "fear:/zn/keep.txt"), fearPaths(notes));
  }
  @Test void onlyTheFearlessFileInTheRootFolderOfADataProjectIsHiddenFromAProgram(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Lists as Lists;
Diary: base.DataEdit{}
Show: Main{ sys -> Block#
  .do{ sys.out.println(sys.sync.edit(Diary).paths({}).str{::}) }
  .do{ sys.out.println(sys.sync.edit(Diary).paths(Lists#("sub")).str{::}) }
  .do{ sys.out.println(sys.sync.edit(Diary).paths(Lists#("old", "in")).str{::}) }
  .do{ sys.sync.edit(Diary).writeStrAsciiUtf8Latin1(Lists#("sub", "more.fearless"), "more") }
  .do{ sys.out.println(sys.sync.edit(Diary).read(Lists#("sub", "more.fearless")).readStr(base.StrCleaners.utf8)) }
  .do{ sys.sync.edit(Diary).delete(Lists#("sub", "notes.fearless")) }
  .return{ sys.out.println(sys.sync.edit(Diary).paths(Lists#("sub")).str{::}) }
  }
""");
    var diary= tmp.resolve("diary");
    FsDsl.materialize(diary, """
diary.fearless
iii

jjj
sub/notes.fearless
iii

jjj
sub/notes2.txt
iii
two
jjj
old.zip/in/notes.fearless
iii

jjj
old.zip/in/notes3.txt
iii
three
""");
    assertEquals(List.of("fear:/diary.fearless", "fear:/old/in/notes.fearless", "fear:/old/in/notes3.txt", "fear:/sub/notes.fearless", "fear:/sub/notes2.txt"), fearPaths(diary));
    utils.Err.strCmp("""
[old, sub]
[notes.fearless, notes2.txt]
[notes.fearless, notes3.txt]
more
[more.fearless, notes2.txt]
""", main(root, List.of("-DfearlessData.p.Diary="+PathClassLoader.argOf(diary), lock("p.Diary", diary))));
    coordinator(diary).compile(diary, stLib, "data");
  }
  @Test void aLeftoverThatCanNotBeDeletedMakesADataProjectInvalidAsAnInvalidNameDoes(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Lists as Lists;
Diary: base.DataEdit{}
App: Main{ sys -> Block#
  .do{ sys.out.println(sys.try#(sys.iso.self, {t -> t.sync.edit(Diary).delete(Lists#("photos"))}).run{.ok _ -> "deleted"; .info i -> (i.getMap.get "info").getMsg}) }
  .do{ sys.out.println(sys.try#(sys.iso.self, {t -> t.sync.edit(Diary).writeStrAsciiUtf8Latin1(Lists#("today.txt"), "sunny")}).run{.ok _ -> "written"; .info i -> (i.getMap.get "info").getMsg}) }
  .done
  }
""");
    var diary= tmp.resolve("diary");
    var photo= diary.resolve("photos").resolve("a.txt");
    Fs.writeUtf8(diary.resolve("diary.fearless"), "");
    Fs.writeUtf8(photo, "a");
    var readOnly= Fs.isWindows() ? photo : photo.getParent();
    assertTrue(readOnly.toFile().setReadOnly());
    utils.Err.strCmp("""
The path p.Diary/photos
cannot be changed.
The data project mounted on "p.Diary" is not valid.
Its root folder holds ".[###].tmp", which is left by a write or a delete that did not finish, and which cannot be deleted.
""", main(root, List.of("-DfearlessData.p.Diary="+PathClassLoader.argOf(diary), lock("p.Diary", diary))));
    var c= coordinator(diary);
    utils.Err.strCmp("""
Invalid path in this project folder.

Root: [###]
Path: ".[###].tmp"

What went wrong
- This hidden path is left by a write or a delete of a program that did not finish,
  and it cannot be deleted.

How to fix
- Delete it. Before that, make its files and folders writable,
  and close the programs that have one of its files open.
[###]""", assertThrows(UserError.class, () -> c.compile(diary, stLib, "data")).getMessage());
    var named= tmp.resolve("named");
    Fs.writeUtf8(named.resolve("named.fearless"), "");
    Fs.writeUtf8(named.resolve("fooBar.txt"), "a");
    assertThrows(UserError.class, () -> c.compile(named, stLib, "data"));
    assertEquals(c.state(named, "data"), c.state(diary, "data"));
    var left= Fs.walk(diary, s -> s.filter(p -> p.getFileName().toString().endsWith(".tmp")).toList()).getFirst();
    assertTrue(left.resolve(diary.resolve("photos").relativize(readOnly)).toFile().setWritable(true));
    c.compile(diary, stLib, "data");
    assertEquals(Coordinator.ProjectState.upToDate, c.state(diary, "data"));
    assertFalse(Fs.exists(left));
  }
  @Test void waitingForALockIsNeverReportedAsADeadlock(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.InfoMain as InfoMain;
use base.Infos as Infos;
use base.Duration as Duration;
use base.Block as Block;
use base.Lists as Lists;
use base.Void as Void;
use base.Nat as Nat;
Diary: base.DataEdit{}
Music: base.DataRead{}
GivesUp: InfoMain{ sys, arg -> Block#
  .loop{Block#(sys.sync.lockedUpTo(Duration.milliSeconds 50, {}, {}, Lists#[base.DataEdit](Diary), {_ -> arg}), sys.sync.read(Music).paths({}), base.Continue#)}
  .return{arg}
  }
Book: { #(s: mut base.System, w: base.RunningMain): Void -> s.sync.book(w).match{.ended _ -> Void; .booked -> Void; .notBooked -> Void} }
Start: { #(s: mut base.System): base.RunningMain -> s.sync.start(GivesUp, Infos.msg "", {}) }
Stop: { #(s: mut base.System, w: base.RunningMain): Void -> s.sync.terminate(w, Infos.msg "", Duration.milliSeconds 0).assertEq(base.True) }
Holder: Main{ sys -> sys.sync.locked({}, Lists#[base.DataEdit](Diary), {Block#
  .let ws= {Lists#(Start#sys, Start#sys, Start#sys, Start#sys)}
  .var[Nat] i= {0}
  .loop{i.get == 1500 ? {.then -> base.Break#; .else -> Block#(Book#(sys, ws.get(i.get.aluRem 4)), i.set(i.get + 1), base.Continue#)}}
  .do{Block#(Stop#(sys, ws.get 0), Stop#(sys, ws.get 1), Stop#(sys, ws.get 2), Stop#(sys, ws.get 3))}
  .return{sys.out.println "no deadlock"}
  }) }
""");
    var diary= tmp.resolve("diary");
    Fs.writeUtf8(diary.resolve("diary.fearless"), "");
    var music= tmp.resolve("music");
    Fs.writeUtf8(music.resolve("music.fearless"), "");
    utils.Err.strCmp("no deadlock\n", main(root, List.of("-DfearlessData.p.Diary="+PathClassLoader.argOf(diary), lock("p.Diary", diary), "-DfearlessData.p.Music="+PathClassLoader.argOf(music), lock("p.Music", music))));
  }
  @Test void aWrittenNameThatTheShapeRulesRefuseIsRefused(@TempDir Path tmp){
    var name= "a".repeat(192);
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Lists as Lists;
Diary: base.DataEdit{}
App: Main{ sys -> sys.out.println(sys.try#(sys.iso.self, {t -> t.sync.edit(Diary).writeStrAsciiUtf8Latin1(Lists#("NAME.txt"), "sunny")}).run{.ok _ -> "written"; .info _ -> "refused"}) }
""".replace("NAME", name));
    var diary= tmp.resolve("diary");
    Fs.writeUtf8(diary.resolve("diary.fearless"), "");
    coordinator(diary).compile(diary, stLib, "data");
    var out= main(root, List.of("-DfearlessData.p.Diary="+PathClassLoader.argOf(diary), lock("p.Diary", diary)));
    coordinator(diary).compile(diary, stLib, "data");
    utils.Err.strCmp("refused\n", out);
  }
  @Test void aDataProjectIsWellShapedAfterAMainEndedDuringAnEdit(@TempDir Path tmp){
    var diary= tmp.resolve("diary");
    Fs.writeUtf8(diary.resolve("diary.fearless"), "");
    Fs.ensureDir(diary.resolve(".00000000-0000-0000-0000-000000000000.tmp"));
    var c= coordinator(diary);
    c.compile(diary, stLib, "data");
    assertEquals(Coordinator.ProjectState.upToDate, c.state(diary, "data"));
  }
  static String row(BufferedImage png, int y){ return Join.of(IntStream.range(0, png.getWidth()).mapToObj(x -> "%08x".formatted(png.getRGB(x, y))).toList(), "", " ", ""); }
  static List<Integer> reds(BufferedImage png, int y){ return IntStream.range(0, png.getWidth()).mapToObj(x -> png.getRGB(x, y)>>16 & 255).toList(); }
  static byte[] jpegWith(int w, int h, IntBinaryOperator rgb, int marker, byte[] segment) throws IOException{
    var img= new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    for (int y= 0; y < h; y += 1){ for (int x= 0; x < w; x += 1){ img.setRGB(x, y, rgb.applyAsInt(x, y)); } }
    var jpeg= new ByteArrayOutputStream();
    ImageIO.write(img, "jpg", jpeg);
    var bs= jpeg.toByteArray();
    var res= new ByteArrayOutputStream();
    res.write(bs, 0, 2);
    res.writeBytes(new byte[]{(byte)0xFF, (byte)marker, (byte)((segment.length + 2)>>8), (byte)(segment.length + 2)});
    res.writeBytes(segment);
    res.write(bs, 2, bs.length - 2);
    return res.toByteArray();
  }
  @Test void testResourceReads(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("root");
    Fs.copyTree(freshIntegrationRoot("testResourceReads"), root);
    var pub= tmp.resolve("pub");
    var notes= tmp.resolve("notes");
    Fs.writeUtf8(pub.resolve("data.fearless"), "");
    Fs.writeUtf8(notes.resolve("data.fearless"), "");
    var img= new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
    for (int y= 0; y < 64; y += 1){ for (int x= 0; x < 64; x += 1){ img.setRGB(x, y, x * 4 << 16 | y * 4); } }
    var png= new ByteArrayOutputStream();
    ImageIO.write(img, "png", png);
    Fs.write(pub.resolve("cut.png"), Arrays.copyOf(png.toByteArray(), png.size() / 2));
    Fs.write(pub.resolve("text.png"), "not an image".getBytes(UTF_8));
    Fs.write(pub.resolve("wide.png"), pngHeader(32768, 1));
    Fs.write(pub.resolve("big.png"), pngHeader(20000, 20000));
    var pic= new BufferedImage(2, 3, BufferedImage.TYPE_INT_ARGB);
    pic.setRGB(1, 2, 0xFF336699);
    var picPng= new ByteArrayOutputStream();
    ImageIO.write(pic, "png", picPng);
    Fs.write(pub.resolve("pic.png"), picPng.toByteArray());
    Fs.write(notes.resolve("gone.png"), picPng.toByteArray());
    Fs.writeUtf8(notes.resolve("gone.txt"), "gone");
    byte[] turnedClockwise= {'E', 'x', 'i', 'f', 0, 0, 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0, 0, 0, 0, 0};
    Fs.write(pub.resolve("turned.jpg"), jpegWith(32, 16, (x, _) -> x < 16 ? 0xFFFF0000 : 0xFF0000FF, 0xE1, turnedClockwise));
    var profile= new ByteArrayOutputStream();
    profile.writeBytes("ICC_PROFILE".getBytes(UTF_8));
    profile.writeBytes(new byte[]{0, 1, 1});
    profile.writeBytes(ICC_Profile.getInstance(ColorSpace.CS_LINEAR_RGB).getData());
    Fs.write(pub.resolve("linear.jpg"), jpegWith(2, 2, (_, _) -> 0xFF808080, 0xE2, profile.toByteArray()));
    var in= Fs.write(tmp.resolve("in.png"), "not an image".getBytes(UTF_8));
    Fs.writeUtf8(pub.resolve("in_path.txt"), in.toAbsolutePath().toString());
    var server= startServer(ex -> reply(ex, 200, "not an image".getBytes(UTF_8)));
    try{
      Fs.writeUtf8(pub.resolve("url.txt"), url(server, "/x.png"));
      unitTestsOk("testResourceReads", root, List.of(
        "-DfearlessData.img.Pub="+PathClassLoader.argOf(pub), lock("img.Pub", pub),
        "-DfearlessData.img.Notes="+PathClassLoader.argOf(notes), lock("img.Notes", notes),
        "-DfearlessData.img.Self="+PathClassLoader.argOf(root), lock("img.Self", root),
        "-DfearlessInput.file="+PathClassLoader.argOf(in)));
    }
    finally{ server.stop(0); }
    var copy= ImageIO.read(notes.resolve("copy.png").toFile());
    assertEquals(List.of(2, 3, 0xFF336699, 0), List.of(copy.getWidth(), copy.getHeight(), copy.getRGB(1, 2), copy.getRGB(0, 0)));
    var painted= ImageIO.read(notes.resolve("painted.png").toFile());
    assertEquals(List.of(4, 3, 0xFF0000FF, 0xFFFF0000, 0xFFFF0000, 0xFF0000FF, 0xFF0000FF), List.of(painted.getWidth(), painted.getHeight(), painted.getRGB(0, 0), painted.getRGB(1, 1), painted.getRGB(2, 2), painted.getRGB(3, 1), painted.getRGB(1, 0)));
    utils.Err.strCmp("ff000000 ffffffff ff000000 ffff0000 ff000000", row(ImageIO.read(notes.resolve("same.png").toFile()), 0));
    var thin= reds(ImageIO.read(notes.resolve("thin.png").toFile()), 8);
    assertTrue(thin.stream().allMatch(r -> Math.abs(r - 32) <= 4), () -> "Each pixel covers 128 columns, 16 of them white, so its red is near 32, not "+thin);
    var small= reds(ImageIO.read(notes.resolve("small.png").toFile()), 30);
    assertTrue(small.stream().allMatch(r -> Math.abs(r - 128) <= 12), () -> "Each pixel covers more than 8 columns, half of them white, so its red is near 128, not "+small);
    var upright= ImageIO.read(notes.resolve("upright.png").toFile());
    var column= Join.of(IntStream.range(0, upright.getHeight()).mapToObj(y -> (upright.getRGB(8, y)>>16 & 255) > 128 ? "R" : "B"), "", "", "");
    utils.Err.strCmp("16 x 32 "+"R".repeat(16)+"B".repeat(16), upright.getWidth()+" x "+upright.getHeight()+" "+column);
    var srgb= reds(ImageIO.read(notes.resolve("srgb.png").toFile()), 0);
    assertTrue(srgb.stream().allMatch(r -> Math.abs(r - 188) <= 6), () -> "A linear gray of 128 is the sRGB gray 188, not "+srgb);
  }
  @Test void anImagePaintedPastItsEdgesPrintsNoWarning(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.UnitTests as UnitTests;
MyTests: UnitTests {::
  .check{base.Images#(base.WidthNat#4, base.HeightNat#4, base.Color.rgb(0, 0, 0)).paint{g -> g.position(base.XInt#(-2), base.YInt#(+0)).rect(base.WidthNat#8, base.HeightNat#8)}.width.assertEq(base.WidthNat#4)}
  }
""");
    utils.Err.strCmp("", main(root, List.of()));
  }
  static byte[] pngHeader(int w, int h){
    var res= ByteBuffer.allocate(8+25+12+12).put(new byte[]{(byte)0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
    for (var c : List.of(ByteBuffer.allocate(17).put("IHDR".getBytes(UTF_8)).putInt(w).putInt(h).put(new byte[]{8, 2, 0, 0, 0}).array(), "IDAT".getBytes(UTF_8), "IEND".getBytes(UTF_8))){
      var crc= new CRC32();
      crc.update(c);
      res.putInt(c.length - 4).put(c).putInt((int)crc.getValue());
    }
    return res.array();
  }
  static Set<String> files(MainsInfo info){ return info.mains().keySet(); }
  static String lock(String type, Path data){ return "-DfearlessDataLock."+type+"="+PathClassLoader.argOf(data.toAbsolutePath().resolveSibling(type+".lock")); }
  static Path managerData(Path tmp){
    var pub= tmp.resolve("pub");
    var encoding= Fs.isWindows() ? UTF_16LE : UTF_8;
    Fs.writeUtf8(pub.resolve("data.fearless"), "");
    Fs.of(() -> Fs.write(pub.resolve("path.bin"), tmp.toAbsolutePath().toString().getBytes(encoding)));
    Fs.of(() -> Fs.write(pub.resolve("relative.bin"), "relative".getBytes(encoding)));
    Fs.of(() -> Fs.write(pub.resolve("root.bin"), tmp.toAbsolutePath().getRoot().resolve("..").toString().getBytes(encoding)));
    return pub;
  }
  /// A program that stands for fearlessMessage: it adds its one argument to the file log, and prints an answer.
  static Path fakeMessage(Path tmp, String body){
    var program= tmp.resolve("Message.java");
    Fs.writeUtf8(program, """
import java.nio.file.*;
void main(String[] args) throws Exception{
  if (args.length != 2){ throw new IllegalArgumentException(String.join("|", args)); }
  Files.writeString(Path.of(args[0]), args[1]+"\\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
  var verb= args[1].split(" ")[0];
  var out= new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true, "UTF-8");
"""+body+"""
}
""");
    var java= Path.of(System.getProperty("java.home"), "bin", "java");
    var launcher= tmp.resolve(Fs.isWindows() ? "message.cmd" : "message");
    Fs.writeUtf8(launcher, Fs.isWindows() ? "@\""+java+"\" \""+program+"\" \""+tmp.resolve("log.txt")+"\" %*\n" : "#!/bin/sh\nexec '"+java+"' '"+program+"' '"+tmp.resolve("log.txt")+"' \"$@\"\n");
    assertTrue(launcher.toFile().setExecutable(true));
    return launcher;
  }
  static String messageProgram(Path launcher){ return "-DfearlessMessage.program="+PathClassLoader.argOf(launcher); }
  @Test void testManagerMessages(@TempDir Path tmp){
    var launcher= fakeMessage(tmp, """
  if (args[1].equals("Forget Name(nope)")){ out.print("\\0Refused\\n\\0The manager refuses to forget nope."); return; }
  if (args[1].equals("Forget Name(silent)")){ System.err.print("The Fearless manager is not reachable.\\n"); System.exit(1); }
  if (args[1].equals("Follow Name(ended)")){ out.print("\\0Applied\\n\\0\\0Terminated\\n\\0"); return; }
  if (verb.equals("Terminate") && args[1].endsWith(")")){ return; }
  if (args[1].equals("Follow Name(slow)")){
    out.print("\\0Applied\\n\\0");
    for (var part : new byte[][]{{'a', '\\r'}, {'\\n', 'b', (byte)0xC3}, {(byte)0xA9, 'c'}, {(byte)0xF0, (byte)0x9F}}){
      Thread.sleep(300);
      out.write(part, 0, part.length);
    }
    out.print("\\0Terminated\\n\\0");
    return;
  }
  if (verb.equals("Follow")){ out.print("\\0Applied\\n\\0\\0Run Full(hello Base16:2F78) hello.A NoFile\\n\\0one\\n\\ntwo\\0Terminated\\n\\0\\0Compile Full(hello Base16:2F78)\\n\\0\\0CompileError\\n\\0bad\\n\\0Terminated\\n\\0partial"); System.in.read(); return; }
  if (verb.equals("Changes")){ out.print("\\0Applied\\n\\0\\0Changed\\n\\0\\0Changed\\n\\0"); System.in.read(); return; }
  var info= java.util.List.of("Metadata", "Names", "Packages", "PackageInfo").contains(verb);
  out.print("\\0Applied\\n\\0"+(info ? "\\""+verb+"\\"" : ""));
""");
    var base16= "Base16:"+HexFormat.of().withUpperCase().formatHex(tmp.toAbsolutePath().toString().getBytes(Fs.isWindows() ? UTF_16LE : UTF_8));
    unitTestsOk("testManagerMessages", freshIntegrationRoot("testManagerMessages"), List.of(
      "-DfearlessData.mgr.Pub="+PathClassLoader.argOf(managerData(tmp)), lock("mgr.Pub", managerData(tmp)), messageProgram(launcher)));
    utils.Err.strCmp("""
Register %1$s
EditMetadata %1$s
Forget %1$s
Terminate %1$s
EditMetadata ["a \\"quoted\\" word"]
Metadata
Names
Kind Name(hello) idle
Kind Name(hello) code
Kind Name(hello) data
Mount Name(hello) hello.Notes Name(notes)
Unmount Name(hello) hello.Pub
Attenuate Name(hello) hello.A base.NoManagerQuit hello.NoGui
Attenuate Name(hello) hello.B\s
Compile Name(hello)
Run Name(hello) hello.A NoFile
Run Name(hello) hello.A %1$s
DeleteCache Name(hello)
Packages Name(hello)
PackageInfo Name(hello) base
Open %1$s
RefreshCache
Follow Name(hello)
Follow Name(slow)
Changes
Follow Name(ended)
Forget Name(nope)
Forget Name(silent)
Follow Name(ended)
Run Name(hello) hello.A NoFile
Terminate Name(hello)
""".formatted(base16), Fs.readUtf8(tmp.resolve("log.txt")).replace("\r\n", "\n"));
  }
  @Test void testNoManager(@TempDir Path tmp){
    try{
      named(tmp, "in.", "", 2);
      named(tmp, "sub.", "a", 3);
      Fs.of(() -> Fs.write(tmp.resolve("in"), new byte[]{1}));
      Fs.of(() -> Fs.setLastModifiedTime(tmp.resolve("in"), FileTime.from(Instant.parse("2001-02-03T04:05:06.7Z"))));
      Fs.of(() -> Files.createLink(tmp.resolve("in_again"), tmp.resolve("in")));
      Fs.ensureDir(tmp.resolve("deep").resolve("real"));
      Fs.of(() -> Files.createSymbolicLink(tmp.resolve("deep").resolve("real").resolve("to_in"), Path.of("..", "in")));
      Fs.of(() -> Files.createSymbolicLink(tmp.resolve("to_root"), Path.of(File.separator+"none")));
      folderLink(tmp.resolve("to_real"), tmp.resolve("deep").resolve("real"));
      if (!Fs.isWindows()){ assertEquals(0, Fs.of(() -> new ProcessBuilder("mkfifo", tmp.resolve("pipe").toString()).start()).onExit().join().exitValue()); }
      unitTestsOk("testNoManager", freshIntegrationRoot("testNoManager"), List.of("-DfearlessInput.file="+PathClassLoader.argOf(tmp.resolve("in.")), "-DfearlessData.nomgr.Pub="+PathClassLoader.argOf(managerData(tmp)), lock("nomgr.Pub", managerData(tmp))));
    }
    finally{
      if (Fs.isWindows()){ Fs.of(() -> new ProcessBuilder("cmd", "/c", "rd", "/s", "/q", "\\\\?\\"+tmp).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()).onExit().join(); }
    }
  }
  @Test void aRunningProgramChecksTheListOfAZipAsTheCompiler(){
    var commons= ResolveResource.stLibPath.getParent().resolveSibling("Commons").resolve("src").resolve("tools").resolve("ZipList.java");
    assertEquals(Fs.readUtf8(commons).replace("package tools;", "package _base;"), Fs.readUtf8(ResolveResource.stLibRTPath.resolve("ZipList.java")));
  }
  static byte[] zipOf(String... names){
    var res= new ByteArrayOutputStream();
    Fs.ofV(() -> {
      try (var z= new ZipOutputStream(res)){ for (var n : names){ z.putNextEntry(new ZipEntry(n)); z.write(("content of "+n).getBytes(UTF_8)); } }
    });
    return res.toByteArray();
  }
  static byte[] withLastName(byte[] zip, String from, String to){
    var s= new String(zip, ISO_8859_1);
    return (s.substring(0, s.lastIndexOf(from))+to+s.substring(s.lastIndexOf(from)+from.length())).getBytes(ISO_8859_1);
  }
  @Test void aProgramRefusesTheZipsThatTheCompilerRefuses(@TempDir Path tmp){
    var link= zipOf("a.txt", "link");
    link[new String(link, ISO_8859_1).lastIndexOf("link")-5]= (byte)0xA1;
    var zips= new TreeMap<>(Map.of(
      "both.zip", zipOf("a.txt", "p", "p/b.txt"), "dots.zip", zipOf("a.txt", "../evil.txt"), "good.zip", zipOf("a.txt", "p/b.txt"), "link.zip", link,
      "list.zip", withLastName(zipOf("a.txt", "b.txt"), "b.txt", "c.txt"), "root.zip", zipOf("a.txt", "/evil.txt")));
    Fs.ensureDir(tmp.resolve("zips"));
    zips.forEach((n, b) -> Fs.of(() -> Fs.write(tmp.resolve("zips").resolve(n), b)));
    Fs.writeUtf8(tmp.resolve("zips").resolve("data.fearless"), "");
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Void as Void;
Zips: base.DataRead{}
Show: { #(sys: mut base.System, f: mut base.F[iso base.System, base.Nat]): Void -> sys.try#(sys.iso.self, f).run{
  .ok n -> sys.out.println("read "+(n.str)); .info i -> sys.out.println "refused"
  } }
Read: { #(sys: mut base.System, name: base.Str): Void -> Block#
  .do{ sys.out.println name }
  .do{ Show#(sys, {t -> Block#
    .openIso u = t
    .return{ u.nonPortable.%s.wholeFsAccess.insteadOf.dataRead.readBytes(base.FsPaths.fromStr(`%s`+name+`.zip//a.txt"`)).size }
    }) }
  .return{ Show#(sys, {t -> Block#
    .openIso u = t
    .return{ u.sync.read(Zips).read(base.Lists#(name, "a.txt")).readBytes.size }
    }) }
  }
A: Main{sys -> Block#
%s  .return{Void}
  }
""".formatted(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux", "Str:\""+tmp.resolve("zips")+java.io.File.separator, zips.keySet().stream().map(n -> "  .do{ Read#(sys, \""+n.replace(".zip", "")+"\") }\n").collect(Collectors.joining())));
    utils.Err.strCmp("both\nrefused\nrefused\ndots\nrefused\nrefused\ngood\nread 16\nread 16\nlink\nrefused\nrefused\nlist\nrefused\nrefused\nroot\nrefused\nrefused\n",
      main(root, List.of("-DfearlessData.p.Zips="+PathClassLoader.argOf(tmp.resolve("zips")), lock("p.Zips", tmp.resolve("zips")))));
  }
  /// All the bytes of the file name in zip: of its entry, and of its line in the list, without the place of the entry.
  static String raw(byte[] zip, String name){
    var all= new ArrayList<>(tools.ZipList.heads(tools.ZipList.marked(zip, _ -> false), ISO_8859_1).orElseThrow().values());
    var h= OneOr.of(name, all.stream().filter(e -> e.name().equals(name)));
    var next= all.stream().mapToInt(tools.ZipList.Head::at).filter(at -> at > h.at()).min().orElse(all.stream().mapToInt(tools.ZipList.Head::line).min().orElseThrow());
    var line= Arrays.copyOfRange(zip, h.line(), h.line()+46+name.length()+(zip[h.line()+30] & 0xFF)+(zip[h.line()+32] & 0xFF));
    Arrays.fill(line, 42, 46, (byte)0);
    return new String(zip, h.at(), next-h.at(), ISO_8859_1)+"|"+new String(line, ISO_8859_1);
  }
  @Test void aFileWrittenInAZipLeavesTheOtherFilesAsTheyAre(@TempDir Path tmp) throws IOException{
    var dos= "dos\u0082.txt";
    var old= new ByteArrayOutputStream();
    try (var z= new ZipOutputStream(old)){
      z.setComment("a comment");
      for (var n : List.of("a.txt", "in/run.sh", "dosX.txt", "caf\u00E9.txt")){
        var e= new ZipEntry(n);
        e.setTime(1_000_000_000_000L);
        e.setComment("about "+n);
        z.putNextEntry(e);
        z.write(("content of "+n).getBytes(UTF_8));
      }
    }
    var zip= tools.ZipList.marked(new String(old.toByteArray(), ISO_8859_1).replace("dosX.txt", dos).getBytes(ISO_8859_1), _ -> false);
    var run= tools.ZipList.heads(zip, ISO_8859_1).orElseThrow().get("in/run.sh").line();
    zip[run+5]= 3;
    zip[run+40]= (byte)0xED;
    zip[run+41]= (byte)0x81;
    var zips= tmp.resolve("zips");
    Fs.writeUtf8(zips.resolve("data.fearless"), "");
    Fs.write(zips.resolve("full.zip"), zip);
    Fs.write(zips.resolve("data.zip"), new String(zip, ISO_8859_1).replace(dos, "dosX.txt").replace("caf\u00C3\u00A9.txt", "cafXX.txt").getBytes(ISO_8859_1));
    Files.createLink(tmp.resolve("again.zip"), zips.resolve("full.zip"));
    var data= Fs.readAllBytes(zips.resolve("data.zip"));
    var files= "nonPortable."+(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux")+".wholeFsAccess.insteadOf.dataEdit";
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Lists as L;
Zips: base.DataEdit{}
A: Main{sys -> Block#
  .do{ sys.%1$s.writeBytes(%2$s//a.txt"`, "changed".u.utf8) }
  .do{ sys.%1$s.writeBytes(%2$s//new/b.txt"`, "new".u.utf8) }
  .do{ sys.sync.edit(Zips).writeBytes(L#("data", "new", "b.txt"), "new".u.utf8) }
  .do{ sys.sync.edit(Zips).delete(L#("data", "a.txt")) }
  .return{ sys.out.println "end" }
  }
""".formatted(files, "base.FsPaths.fromStr `Str:\""+zips.resolve("full.zip")));
    utils.Err.strCmp("end\n", main(root, List.of("-DfearlessData.p.Zips="+PathClassLoader.argOf(zips), lock("p.Zips", zips))));
    var newFull= Fs.readAllBytes(zips.resolve("full.zip"));
    assertArrayEquals(newFull, Fs.readAllBytes(tmp.resolve("again.zip")));
    for (var n : List.of("in/run.sh", dos, "caf\u00C3\u00A9.txt")){ assertEquals(raw(zip, n), raw(newFull, n)); }
    var newData= Fs.readAllBytes(zips.resolve("data.zip"));
    for (var n : List.of("in/run.sh", "dosX.txt", "cafXX.txt")){ assertEquals(raw(data, n), raw(newData, n)); }
    var contents= new TreeMap<String,String>();
    try (var z= new java.util.zip.ZipFile(zips.resolve("full.zip").toFile(), ISO_8859_1)){
      for (var e : java.util.Collections.list(z.entries())){ contents.put(e.getName(), new String(z.getInputStream(e).readAllBytes(), UTF_8)); }
    }
    assertEquals(Map.of("a.txt", "changed", "new/b.txt", "new", "in/run.sh", "content of in/run.sh", dos, "content of dosX.txt", "caf\u00C3\u00A9.txt", "content of caf\u00E9.txt"), contents);
  }
  @Test void aMovedLinkIsStillALinkAndTwoNamesOfAFileAreNotReplaced(@TempDir Path tmp) throws IOException{
    var files= tmp.resolve("files");
    Fs.writeUtf8(files.resolve("target").resolve("a.txt"), "content");
    Fs.writeUtf8(files.resolve("one"), "one");
    Files.createLink(files.resolve("two"), files.resolve("one"));
    folderLink(files.resolve("link"), files.resolve("target"));
    var edit= "nonPortable."+(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux")+".wholeFsAccess.insteadOf.dataEdit";
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Void as Void;
P: { #(name: base.Str): base.FsPath -> base.FsPaths.fromStr(`%2$s`+name+`"`) }
A: Main{sys -> Block#
  .do{ sys.%1$s.move(P#"link", P#"%3$s") }
  .return{ sys.try#(sys.iso.self, {t -> Block#
    .openIso u = t
    .return{ u.%1$s.move(P#"one", P#"two") }
    }).run{ .ok _ -> sys.out.println "replaced"; .info i -> sys.out.println "refused" } }
  }
""".formatted(edit, "Str:\""+files+java.io.File.separator, Path.of("new", "moved")));
    utils.Err.strCmp("refused\n", main(root, List.of()));
    var moved= files.resolve("new").resolve("moved");
    assertTrue(Fs.isLink(moved));
    assertEquals("content", Fs.readUtf8(moved.resolve("a.txt")));
    try (var s= Files.list(files)){ assertEquals(List.of("new", "one", "target", "two"), s.map(f -> f.getFileName().toString()).sorted().toList()); }
  }
  @Test void aFileMovedInAZipKeepsEverythingExceptItsName(@TempDir Path tmp) throws IOException{
    var out= new ByteArrayOutputStream();
    try (var z= new ZipOutputStream(out)){
      for (var n : List.of("a.txt", "in/run.sh", "caf\u00E9.txt")){
        var e= new ZipEntry(n);
        e.setTime(1_000_000_000_000L);
        e.setComment("about "+n);
        z.putNextEntry(e);
        z.write(("content of "+n).getBytes(UTF_8));
      }
    }
    var zip= out.toByteArray();
    var run= tools.ZipList.heads(zip, UTF_8).orElseThrow().get("in/run.sh").line();
    zip[run+5]= 3;
    zip[run+40]= (byte)0xED;
    zip[run+41]= (byte)0x81;
    var files= tmp.resolve("files");
    Fs.ensureDir(files);
    Fs.write(files.resolve("one.zip"), zip);
    Files.createLink(files.resolve("again.zip"), files.resolve("one.zip"));
    var edit= "nonPortable."+(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux")+".wholeFsAccess.insteadOf.dataEdit";
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
P: { #(name: base.Str): base.FsPath -> base.FsPaths.fromStr(`%2$s`+name+`"`) }
A: Main{sys -> Block#
  .do{ sys.%1$s.move(P#"one.zip//in/run.sh", P#"one.zip//in/go2.sh") }
  .do{ sys.%1$s.move(P#"one.zip//a.txt", P#"again.zip//b.txt") }
  .return{ sys.out.println "end" }
  }
""".formatted(edit, "Str:\""+files+java.io.File.separator));
    utils.Err.strCmp("end\n", main(root, List.of()));
    var after= tools.ZipList.marked(Fs.readAllBytes(files.resolve("one.zip")), _ -> false);
    var before= tools.ZipList.marked(zip, _ -> false);
    assertEquals(List.of("caf\u00C3\u00A9.txt", "in/go2.sh", "b.txt"), List.copyOf(tools.ZipList.heads(after, ISO_8859_1).orElseThrow().keySet()));
    Map.of("in/run.sh", "in/go2.sh", "a.txt", "b.txt", "caf\u00C3\u00A9.txt", "caf\u00C3\u00A9.txt").forEach((o, n) -> assertEquals(withName(raw(before, o), n), raw(after, n)));
  }
  /// raw, with name in place of the old name of the same length.
  static String withName(String raw, String name){
    var line= raw.lastIndexOf("PK\1\2")+46;
    return raw.substring(0, 30)+name+raw.substring(30+name.length(), line)+name+raw.substring(line+name.length());
  }
  static boolean saysUtf8(byte[] zip, String name){ return (zip[new String(zip, ISO_8859_1).lastIndexOf(name)-46+9] & 8) != 0; }
  @Test void aNameInAZipIsTheBytesOfThatName(@TempDir Path tmp) throws IOException{
    var dos= "dos\u0082.txt";
    var wrong= "bad\u00E9.txt";
    var utf8= "caf\u00C3\u00A9.txt";
    var text= new String(zipOf("a.txt", "dosX.txt", "badX.txt", "caf\u00E9.txt"), ISO_8859_1).replace("dosX.txt", dos).replace("badX.txt", wrong);
    var before= tools.ZipList.marked(text.getBytes(ISO_8859_1), n -> !n.equals(dos));
    assertEquals(List.of(false, true, true), Stream.of(dos, wrong, utf8).map(n -> saysUtf8(before, n)).toList());
    var zips= tmp.resolve("zips");
    Fs.writeUtf8(zips.resolve("data.fearless"), "");
    Fs.write(zips.resolve("odd.zip"), before);
    var path= "base.FsPaths.fromStr `Str:\""+zips.resolve("odd.zip");
    var files= "nonPortable."+(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux")+".wholeFsAccess.insteadOf";
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
Zips: base.DataRead{}
A: Main{sys -> Block#
  .do{ sys.out.println(sys.%1$s.dataRead.readBytes(%2$s//a.txt"`).size) }
  .do{ sys.%1$s.dataRead.list(%2$s"`).flow.map(sys.iso, {t, p -> (p.str.split ":").get 0 + " " + (t.%1$s.dataRead.readBytes(p).size) }).list.flow.for{l -> sys.out.println l} }
  .do{ sys.%1$s.dataEdit.writeBytes(%2$s//new.txt"`, "new".u.utf8) }
  .do{ sys.out.println(sys.%1$s.dataRead.readBytes(%2$s//new.txt"`).size) }
  .return{ sys.try#(sys.iso.self, {t -> Block#
    .openIso u = t
    .return{ u.sync.read(Zips).read(base.Lists#("odd", "a.txt")).readBytes.size }
    }).run{ .ok n -> sys.out.println n; .info i -> sys.out.println "a data project refuses it" } }
  }
""".formatted(files, path));
    utils.Err.strCmp("16\nBase16 19\nBase16 19\nStr 16\nUStr 20\n3\na data project refuses it\n", main(root, List.of("-DfearlessData.p.Zips="+PathClassLoader.argOf(zips), lock("p.Zips", zips))));
    var after= Fs.readAllBytes(zips.resolve("odd.zip"));
    var names= tools.ZipList.heads(tools.ZipList.marked(after, _ -> false), ISO_8859_1).orElseThrow().keySet();
    assertEquals(List.of("a.txt", dos, wrong, utf8, "new.txt"), List.copyOf(names));
    assertEquals(List.of(false, true, true), Stream.of(dos, wrong, utf8).map(n -> saysUtf8(after, n)).toList());
  }
  @Test void theInfoOfAPathWritesTheNameOfTheGroupAsFsPathWritesAPath(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.FsPaths as FsPaths;
A: Main{sys -> Block#
  .let info= { sys.nonPortable.%s.wholeFsAccess.insteadOf.dataRead.info(FsPaths.fromStr `Str:"%s"`) }
  .return{ sys.out.println(info.getMap.opt "group" .match{.some g -> g.getMsg; .empty -> "no group"}) }
  }
""".formatted(Fs.isWindows() ? "windows" : Fs.isMac() ? "macOs" : "linux", Fs.isWindows() ? "C:\\" : "/"));
    utils.Err.strCmp(Fs.isWindows() ? "no group\n" : "UStr:\"Dom\".u\"00E4\"+(\"nen-Benutzer\".u)\n", main(root, everyGroupNamed(tmp, "Dom\u00E4nen-Benutzer")));
  }
  static List<String> everyGroupNamed(Path tmp, String name){
    if (Fs.isWindows()){ return List.of(); }
    var file= "sun/nio/fs/UnixUserPrincipals$User.class";
    var classes= ClassFile.of();
    var original= Fs.of(() -> Object.class.getResourceAsStream("/"+file).readAllBytes());
    var renamed= ClassTransform.transformingMethodBodies(m -> m.methodName().equalsString("getName"), (b, e) -> {
      if (e instanceof FieldInstruction){ b.pop().loadConstant(name); return; }
      b.with(e);
    });
    var patch= tmp.resolve("patch");
    Fs.ensureDir(patch.resolve(file).getParent());
    Fs.of(() -> Fs.write(patch.resolve(file), classes.transformClass(classes.parse(original), renamed)));
    return List.of("--patch-module=java.base="+patch);
  }
  static void folderLink(Path link, Path target){
    if (!Fs.isWindows()){ Fs.of(() -> Files.createSymbolicLink(link, target)); return; }
    assertEquals(0, Fs.of(() -> new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(), target.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()).onExit().join().exitValue());
  }
  static void named(Path folder, String name, String inside, int content){
    var made= folder.resolve(Fs.isWindows() ? "made" : name);
    Fs.ensureDir(made.resolve(inside).getParent());
    Fs.of(() -> Fs.write(made.resolve(inside), new byte[]{(byte)content}));
    if (Fs.isWindows()){ LongPath.move(LongPath.of(made), LongPath.of(folder, name)); }
  }
  String afterAppliedManager(Path tmp, String main){
    var launcher= fakeMessage(tmp, """
  out.print("\\0Applied\\n\\0");
""");
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
"""+main);
    return main(root, List.of(messageProgram(launcher)));
  }
  @Test void quitEndsTheCallingMain(@TempDir Path tmp){
    utils.Err.strCmp("before\n", afterAppliedManager(tmp, """
A: Main{sys -> Block#
  .do{ sys.out.println "before" }
  .do{ sys.manager.quit }
  .return{ sys.out.println "after quit" }
  }
"""));
  }
  @Test void quitInsideATryEndsTheCallingMain(@TempDir Path tmp){
    utils.Err.strCmp("before\n", afterAppliedManager(tmp, """
A: Main{sys -> Block#
  .do{ sys.out.println "before" }
  .do{ sys.try#(sys.iso.self, {s -> s.manager.quit}).run{
    .ok _ -> sys.out.println "quit returned";
    .info _ -> sys.out.println "quit caught";
    }}
  .return{ sys.out.println "after quit" }
  }
"""));
  }
  @Test void aBaseAssetIsReadFromTheStdLibBase(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(base.IconsConflict.path+" "+(base.IconsConflict.readSvg(s.assetRead, base.UStrCleaners.utf8).width.getDataType.str))}
""");
    utils.Err.strCmp("fear:/_base/icons/conflict.svg 48\n", coordinator(root).main(root, stLib));
  }
  static final Path managerGui= ResolveResource.stLibPath.getParent().resolveSibling("ManagerGui").resolve("manager_gui").resolve("_manager_gui");
  String managerGuiWith(Path tmp, String main, List<String> jvmArgs, String code) throws InterruptedException{
    var root= tmp.resolve("manager_gui");
    UserError.root = root;
    Fs.copyTree(managerGui, root.resolve("_manager_gui"));
    Fs.writeUtf8(root.resolve("_manager_gui", "more_mains.fear"), code);
    var c= coordinator(root);
    compile(c, root);
    var out= new StringBuilder();
    for (var m : main.split(" ")){ Coordinator.startMain(root, stLib, "manager_gui."+m, Optional.empty(), Map.of(), Map.of(), List.of(), jvmArgs, c.sharedClasspath(), out::append).await(); }
    return out.toString();
  }
  @Test void theWindowOfTheManagerShowsEachCharacterThatAMainPrints(@TempDir Path tmp) throws InterruptedException{
    var launcher= fakeMessage(tmp, """
  out.print("\\0Applied\\n\\0caf\\u00E9 \\u65E5\\u672C");
  System.in.read();
""");
    utils.Err.strCmp("""
"caf".u"00E9"+(" ".u"65E5 672C")
""", managerGuiWith(tmp, "Shown", List.of(messageProgram(launcher)), """
Shown: Main{sys -> Block#
  .let c= {sys.manager.follow "hello"}
  .do{sys.out.println(Line#(c.await).escape)}
  .return{c.stop}
  }
"""));
  }
  @Test void theWindowOfTheManagerCountsTheUnitTestsOfEverySuiteOfAMain(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("""
3 passed, 0 failed, 0 with no result, 1 disabled
disabled Second at line: 6 in _manager_gui/more_mains.fear
""", managerGuiWith(tmp, "Both Shown", List.of(), """
First: base.UnitTests{::
  .check{"a".assertEq "a"}
  .check{"b".assertEq "b"}
  }
Second: base.UnitTests{::.check{"c".assertEq "c"}
  .disabledCheck{"d".assertEq "d"}
  }
Both: Main{sys -> Block#(First.main sys, Second.main sys)}
Shown: Main{sys -> Block#
  .let log= {LogsOf.newestTests(LogsOf#(sys, `Str:"%s"`))!}
  .return{sys.out.println(TestsText#(LogText#(Files#sys.dataRead.readBytes(log.path))))}
  }
""".formatted(tmp.resolve("manager_gui"))));
  }
  @Test void theWindowOfTheManagerIsQuickWhenALongTextFollowsManyShortOnes(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("106496\n", managerGuiWith(tmp, "Shown", List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseEpsilonGC", "-Xmx512m", "-XX:+ExitOnOutOfMemoryError"), """
Arrives: { #(out: Out, text: UStr, times: Nat): Out -> times == 0 ? {
  .then -> out;
  .else -> this#(Outs.last(Outs#(out.path, out.parts ++ (Lists#text), out.dropped)), text, times - 1);
  } }
Shown: Main{sys -> Block#
  .let[List[UStr]] short= {(1 =~~= 50000).flow.map{_ -> ("." |).u}.list}
  .let out= {Arrives#(Outs#("hello", short, 0), ("x".repeat 8192).u, 13)}
  .return{sys.out.println(Outs.text(out.parts).size)}
  }
"""));
  }
  @Test void afterFixTheCompilerAcceptsEachNameOfTheProject(@TempDir Path tmp) throws Exception{
    var p= tmp.resolve("my_proj");
    Map.of(
      "Hello.fearless", "", "_hello/_rank_app.fear", "Hi:base.Main{s->base.Debug#(\"hi\")}\n",
      "Photo (1).JPG", "x", "README", "x", "2024/con.txt", "x", "A b/C.min.JS", "x", "n".repeat(190)+".x.txt", "x",
      ".notes/con.txt", "x", ".notes/ok", "x", "a", "x"
      ).forEach((name, text) -> Fs.writeUtf8(p.resolve(name), text));
    Files.write(p.resolve("tool"), new byte[]{(byte)0xFF});
    Files.write(p.resolve("bad.zip"), new byte[]{1});
    Files.write(p.resolve("a.zip"), zipOf("ok.txt"));
    try (var z= new ZipOutputStream(Files.newOutputStream(p.resolve("Docs.ZIP")))){
      for (var n : List.of("Q q.txt", "ok/In.txt", "void/")){ z.putNextEntry(new ZipEntry(n)); }
      z.putNextEntry(new ZipEntry("in.zip"));
      z.write(zipOf("B.txt"));
    }
    Files.createDirectories(p.resolve("empty"));
    Fs.writeUtf8(tmp.resolve("else").resolve("X Y.txt"), "x");
    folderLink(p.resolve("shared"), tmp.resolve("else"));
    var deep= zipOf("k.txt");
    for (var i= 0; i < 65; i += 1){
      var res= new ByteArrayOutputStream();
      try (var z= new ZipOutputStream(res)){
        z.putNextEntry(new ZipEntry("k.txt"));
        z.putNextEntry(new ZipEntry("z.zip"));
        z.write(deep);
      }
      deep = res.toByteArray();
    }
    Files.write(p.resolve("deep.zip"), deep);
    utils.Err.strCmp("""
my_proj/.notes/con.txt -> my_proj/.notes/_con.txt
my_proj/2024/con.txt -> my_proj/2024/pcon.txt
my_proj/2024 -> my_proj/p2024
my_proj/A b/C.min.JS -> my_proj/A b/c.min.js
my_proj/A b -> my_proj/a_b
my_proj/Docs.ZIP//Q q.txt -> my_proj/Docs.ZIP//q_q.txt
my_proj/Docs.ZIP//in.zip//B.txt -> my_proj/Docs.ZIP//in.zip//b.txt
my_proj/Docs.ZIP//ok/In.txt -> my_proj/Docs.ZIP//ok/in.txt
my_proj/Docs.ZIP//void -> my_proj_fix/Docs.ZIP//void
my_proj/Docs.ZIP -> my_proj/docs.zip
my_proj/Hello.fearless -> my_proj/hello.fearless
my_proj/Photo (1).JPG -> my_proj/photo_1.jpg
my_proj/README -> my_proj/readme.txt
my_proj/a -> my_proj/a.txt
my_proj/bad.zip -> my_proj_fix/bad.zip
my_proj/deep.zip//[###]//z.zip -> my_proj_fix/deep.zip//[###]//z.zip
my_proj/empty -> my_proj_fix/empty
my_proj/[###]n.x.txt -> my_proj/[###]n_.txt
my_proj/shared -> my_proj_fix/shared
my_proj/tool -> my_proj/tool.bin
failed: 0
left: 0
""", managerGuiWith(tmp, "Shown", List.of(messageProgram(fakeMessage(tmp, "  out.print(\"\\0Applied\\n\\0\");\n"))), """
Shown: Main{sys -> Block#
  .let[Plan] plan= {PlanInfo.of(PlanMain.main(sys, Infos.msg `Str:"%s"`))}
  .do{sys.out.println(plan.moves.flow.map{m -> (plan.shown(m.from) + (" -> ".u) + (plan.shown(m.to))).getStr.replaceSimultaneous(Lists#("\\", "/"))}.join("" |))}
  .do{sys.out.println("failed: " + (MovedInfo.of(plan, MoveMain.main(sys, PlanInfo#plan)).failed.size))}
  .return{sys.out.println("left: " + (Plans#(sys, `Str:"%s"`).moves.size))}
  }
""".formatted(p, p)));
    UserError.root = p;
    utils.Err.strCmp("hi\n", coordinator(p).main(p, stLib));
    utils.Err.strCmp("RefreshCache\n", Fs.readUtf8(tmp.resolve("log.txt")));
    utils.Err.strCmp("x", Fs.readUtf8(tmp.resolve("my_proj_fix").resolve("shared").resolve("X Y.txt")));
  }
  @Test void theWindowOfTheManagerTellsWhatFixMovedAndWhatFixCouldNotMove(@TempDir Path tmp) throws Exception{
    var p= tmp.resolve("p");
    for (var n : List.of("A.txt", "C.txt")){ Fs.writeUtf8(p.resolve(n), n); }
    utils.Err.strCmp("""
moved p/A.txt p/a.txt
moved p/C.txt p/c.txt
failed p/B.txt p/b.txt NoSuchFileException.
""", managerGuiWith(tmp, "Shown", List.of(messageProgram(fakeMessage(tmp, "  out.print(\"\\0Applied\\n\\0\");\n"))), """
Told:{ #(plan: Plan, m: Move): Str -> (plan.shown(m.from) + (" ".u) + (plan.shown(m.to))).getStr.replaceSimultaneous(Lists#("\\", "/")) }
Shown: Main{sys -> Block#
  .let[FsPath] p= {FsPaths.fromStr `Str:"%s"`}
  .let[List[Move]] moves= {Lists#("a", "b", "c").flow.map{n -> Moves#(PicturesOf.inside(p.str, n.upper + ".txt"), PicturesOf.inside(p.str, n + ".txt"), "")}.list}
  .let[Plan] plan= {{ .project -> p; .moves -> moves; }}
  .let[Moved] r= {MovedInfo.of(plan, MovedInfo#(MoveAll.each(sys, plan)))}
  .do{r.done.flow.for(sys, {s, m -> s.out.println("moved " + (Told#(plan, m)))})}
  .return{r.failed.flow.for(sys, {s, f -> s.out.println("failed " + (Told#(plan, f.move)) + " " + (f.reason))})}
  }
""".formatted(p)));
    utils.Err.strCmp("A.txtC.txt", Fs.readUtf8(p.resolve("a.txt"))+Fs.readUtf8(p.resolve("c.txt")));
    utils.Err.strCmp("RefreshCache\n", Fs.readUtf8(tmp.resolve("log.txt")));
  }
  @Test void theWindowOfTheManagerAddsAProjectOnlyWhereItCanStay(@TempDir Path tmp) throws Exception{
    var place= tmp.resolve("place");
    Files.createDirectories(place.resolve("manager_gui"));
    Files.createDirectories(place.resolve("old_app").resolve(".out"));
    Files.createDirectories(place.resolve("full_app").resolve("mine"));
    utils.Err.strCmp("""
The fearless project
Str:"[###]"
already has the name taken.
ok
ok
The fearless project
Str:"[###]"
already has the name taken.
The fearless project in the folder
Str:"[###]"
is running. Nothing was changed: terminate that fearless project, then add it again.
The folder
Str:"[###]"
already exists, and holds more than the file full_app.zip.
""", managerGuiWith(tmp, "Shown", List.of(messageProgram(fakeMessage(tmp, "  out.print(\"\\0Applied\\n\\0\");\n"))), """
Named:{ #(name: Str, path: Str): Proj -> Projs#(name, False, Infos.map("path", Infos.msg path)) }
Told:{ #(sys: mut System, a: Act): Void -> sys.out.println(sys.try#(sys.iso.self, {t -> Block#.openIso s = t .return{a.run s}}).run{ .ok _ -> "ok"; .info e -> ErrText#e }) }
Shown: Main{sys -> Block#
  .let[List[Proj]] all= {Lists#(Named#("manager_gui", `Str:"%3$s"`), Named#("taken", `Str:"%2$s"`), Projs#("runs", True, Infos.map("path", Infos.msg `Str:"%4$s"`)))}
  .let[Str] place= {`Str:"%1$s"`}
  .do{Told#(sys, {s -> Block#(NewProject.run(s, all, "taken"), Void)})}
  .do{Told#(sys, {s -> Block#(NewProject.run(s, all, "fresh"), Void)})}
  .do{Told#(sys, {s -> ImportApp#(s, all, PicturesOf.inside(place, "old_app"), "old", "old_app.zip", {})})}
  .do{Told#(sys, {s -> ImportApp#(s, all, PicturesOf.inside(place, "taken_app"), "taken", "taken_app.zip", {})})}
  .do{Told#(sys, {s -> ImportApp#(s, all, PicturesOf.inside(place, "runs_app"), "runs", "runs_app.zip", {})})}
  .return{Told#(sys, {s -> ImportApp#(s, all, PicturesOf.inside(place, "full_app"), "full", "full_app.zip", {})})}
  }
""".formatted(place, tmp.resolve("else"), place.resolve("manager_gui"), place.resolve("runs_app"))));
    try (var ps= Files.list(place)){ assertEquals(List.of("fresh", "full_app", "manager_gui", "old_app"), ps.map(q -> q.getFileName().toString()).sorted().toList()); }
  }
  @Test void theWindowOfTheManagerConnectsTheEclipseInAFolder(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("r").resolve("caff\u00E8 = #1");
    Files.createDirectories(root.resolve("fearless_projects").resolve("manager_gui"));
    var eclipse= tmp.resolve("unzipped").resolve("eclipse");
    Fs.writeUtf8(eclipse.resolve(".eclipseproduct"), "name=Eclipse Platform\n");
    utils.Err.strCmp("""
No Eclipse is in the folder
Str:"[###]r"
The folder of Eclipse holds the program eclipse and the folder plugins.
Eclipse is connected:
Str:"[###]eclipse"
Start that Eclipse again, then choose Window, Perspective, Open Perspective, Other, Fearless.
Eclipse is connected:
Str:"[###]eclipse"
Start that Eclipse again, then choose Window, Perspective, Open Perspective, Other, Fearless.
""", managerGuiWith(tmp, "Shown", List.of(), """
Told:{ #(sys: mut System, projs: List[Proj], picked: Str): Void -> sys.out.println(sys.try#(sys.iso.self, {t -> Block#.openIso s = t .return{ConnectEclipse.connect(s, projs, FsPaths.fromStr picked)}}).run{ .ok t -> t; .info e -> ErrText#e }) }
Shown: Main{sys -> Block#
  .let[Str] tmp= {`Str:"%1$s"`}
  .let[FsPath] root= {Files#sys.dataRead.list(PicturesOf.inside(tmp, "r")).get 0}
  .let[List[Proj]] all= {Lists#(Projs#("manager_gui", False, Infos.map("path", Infos.msg(PicturesOf.inside(root.str, "fearless_projects/manager_gui").str))))}
  .do{Told#(sys, all, PicturesOf.inside(tmp, "r").str)}
  .do{Told#(sys, all, PicturesOf.inside(tmp, "unzipped").str)}
  .return{Told#(sys, all, PicturesOf.inside(tmp, "unzipped/eclipse").str)}
  }
""".formatted(tmp)));
    var link= new java.util.Properties();
    try (var in= Files.newInputStream(eclipse.resolve("dropins").resolve("fearless.link"))){ link.load(in); }
    assertEquals(Map.of("path", root.resolve("eclipse_plugin").toString()), link);
  }
  @Test void theWindowOfTheManagerKeepsADownloadOnlyIfItIsAZip(@TempDir Path tmp) throws Exception{
    Fs.writeUtf8(tmp.resolve("page"), "<html>kit_lib.zip</html>");
    Files.write(tmp.resolve("zip"), zipOf("a.fearless"));
    utils.Err.strCmp("""
The answer of
https://a.org/kit_lib.zip
is not a zip file. Nothing was changed: a page that shows a zip has a URL of its own, use the URL that downloads the zip.
0
ok
same
""", managerGuiWith(tmp, "Shown", List.of(), """
Shown: Main{sys -> Block#
  .let[FsPath] temp= {PicturesOf.inside(`Str:"%1$s"`, "temp/kit_lib.zip")}
  .let[Act] page= {{s -> DownloadedZip#(s, "https://a.org/kit_lib.zip", temp, Files#s.dataRead.readBytes(PicturesOf.inside(`Str:"%1$s"`, "page")))}}
  .let[Act] zip= {{s -> DownloadedZip#(s, "https://a.org/kit_lib.zip", temp, Files#s.dataRead.readBytes(PicturesOf.inside(`Str:"%1$s"`, "zip")))}}
  .do{Told#(sys, page)}
  .do{sys.out.println(Files#sys.dataRead.readBytes(temp).size)}
  .do{Told#(sys, zip)}
  .return{sys.out.println(Files#sys.dataRead.readBytes(temp).size == (Files#sys.dataRead.readBytes(PicturesOf.inside(`Str:"%1$s"`, "zip")).size) ? { .then -> "same"; .else -> "different" })}
  }
Told:{ #(sys: mut System, a: Act): Void -> sys.out.println(sys.try#(sys.iso.self, {t -> Block#.openIso s = t .return{a.run s}}).run{ .ok _ -> "ok"; .info e -> ErrText#e }) }
""".formatted(tmp)));
  }
  @Test void theWindowOfTheManagerShowsTheLastCharactersOfALongLog(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("""
100000 00E9 007A
3 00E9 0062 007A
""", managerGuiWith(tmp, "Shown", List.of(), """
Shown: Main{sys -> Block#
  .let[UStr] e= {"".u "E9"}
  .let[UStr] long= {LogText.last((1 =~~= 150000).seqFlow.map{_ -> e}.join("".u).utf8 ++ ("z".u.utf8))}
  .let[List[Str]] hex= {long.scalarHex.split " "}
  .do{sys.out.println("" + (hex.size) + " " + (hex.get 0) + " " + (hex.get 99999))}
  .let[UStr] short= {LogText.last((e + ("bz".u)).utf8)}
  .return{sys.out.println("" + (short.size) + " " + (short.scalarHex))}
  }
"""));
  }
  static String infoMsg(String text){ return "\""+text.replace("\\", "\\\\").replace("\"", "\\\"")+"\""; }
  @Test void theWindowOfTheManagerSelectsTheProjectClickedWhileTheAnswerOfTheClickBeforeIsOnItsWay(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    var b= infoMsg("Str:\""+tmp.resolve("b")+"\"");
    Map.of(
      "metadata", "["+Stream.of(a, b).map(p -> "{\"attenuators\":null,\"kind\":\"idle\",\"mounts\":null,\"path\":"+p+"}").collect(Collectors.joining(","))+"]",
      "names", "{\"available\":{\"a\":"+a+",\"b\":"+b+"},\"busy\":null}",
      "packages", "{\"state\":\"notCompiled\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  var tmp= Path.of(args[0]).getParent();
  while (args[1].equals("Packages Name(a)") && Files.exists(tmp) && !Files.exists(tmp.resolve("go"))){ Thread.sleep(20); }
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(tmp.resolve(verb.toLowerCase()+".txt")));
""");
    managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=tiles"), "Nothing:{}\n");
    var asked= Fs.readUtf8(tmp.resolve("log.txt")).lines().filter(l -> l.startsWith("Packages ")).map(l -> l+"\n").collect(Collectors.joining());
    utils.Err.strCmp("Packages Name(a)\nPackages Name(b)\n", asked);
  }
  @Test void aClickBesideTheProjectsClosesTheDetails(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    Map.of(
      "metadata", "[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+a+"}]",
      "names", "{\"available\":{\"a\":"+a+"},\"busy\":null}",
      "packages", "{\"state\":\"upToDate\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(Path.of(args[0]).resolveSibling(verb.toLowerCase()+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-javaagent:"+probeJar(tmp)+"=details"), "Nothing:{}\n");
    assertEquals(List.of("GuiProbe closed", "GuiProbe closed"), out.lines().filter(l -> l.startsWith("GuiProbe ")).toList());
  }
  @Test void theWindowOfTheManagerShowsThatAProjectIsCompilingUntilTheCompileEnds(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    Map.of(
      "metadata", "[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+a+"}]",
      "names", "{\"available\":null,\"busy\":{\"a\":"+a+"}}",
      "names_go", "{\"available\":{\"a\":"+a+"},\"busy\":null}",
      "packages", "{\"state\":\"changed\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  var tmp= Path.of(args[0]).getParent();
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow")){
    out.print("\\0Compile Full(a Base16:00)\\n\\0");
    while (Files.exists(tmp) && !Files.exists(tmp.resolve("go"))){ Thread.sleep(20); }
    out.print("\\0Terminated\\n\\0");
  }
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(tmp.resolve(verb.toLowerCase()+(verb.equals("Names") && Files.exists(tmp.resolve("go")) ? "_go" : "")+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=compiles"), "Nothing:{}\n");
    utils.Err.strCmp("GuiProbe compiling\nGuiProbe ended\n", out.lines().filter(l -> l.startsWith("GuiProbe ")).map(l -> l+"\n").collect(Collectors.joining()));
  }
  @Test void theOutputThatAPersonScrolledStaysWhereItIsWhenAMainOfAnotherProjectEnds(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    var b= infoMsg("Str:\""+tmp.resolve("b")+"\"");
    Map.of(
      "metadata", "["+Stream.of(a, b).map(p -> "{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+p+"}").collect(Collectors.joining(","))+"]",
      "names", "{\"available\":{\"a\":"+a+",\"b\":"+b+"},\"busy\":null}",
      "packages", "{\"state\":\"upToDate\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  var tmp= Path.of(args[0]).getParent();
  out.print("\\0Applied\\n\\0");
  if (args[1].equals("Follow Name(a)")){ for (int i= 1; i <= 100; i += 1){ out.print("line "+i+"\\n"); } }
  if (args[1].equals("Follow Name(b)")){
    while (Files.exists(tmp) && !Files.exists(tmp.resolve("go"))){ Thread.sleep(20); }
    out.print("\\0Terminated\\n\\0");
  }
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(tmp.resolve(verb.toLowerCase()+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=scrolled"), "Nothing:{}\n");
    var title= "The virtual pixels of the output of a that are above its view, after a scroll to its start and the end of a main of b:\n";
    utils.Err.strCmp(title+"0", title+out.lines().filter(l -> l.startsWith("GuiProbe ")).map(l -> l.substring("GuiProbe ".length())).collect(Collectors.joining("\n")));
  }
  @Test void theOutputThatAPersonScrolledStaysWhereItIsWhenItsStartIsRemoved(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    Map.of(
      "metadata", "[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+a+"}]",
      "names", "{\"available\":{\"a\":"+a+"},\"busy\":null}",
      "packages", "{\"state\":\"upToDate\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  var tmp= Path.of(args[0]).getParent();
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow")){
    for (int i= 1; i <= 15000; i += 1){ out.print("line "+i+"\\n"); }
    while (Files.exists(tmp) && !Files.exists(tmp.resolve("go"))){ Thread.sleep(20); }
    for (int i= 15001; i <= 21000; i += 1){ out.print("line "+i+"\\n"); }
    out.print("\\0Terminated\\n\\0");
  }
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(tmp.resolve(verb.toLowerCase()+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=cut"), "Nothing:{}\n");
    var seen= out.lines().filter(l -> l.startsWith("GuiProbe ")).map(l -> l.substring("GuiProbe ".length())).toList();
    assertEquals(3, seen.size(), out);
    utils.Err.strCmp("top [line [###]], above [###], below [###], selected [line [###]]", seen.get(0));
    assertEquals(seen.get(0).replaceFirst("below \\d+", ""), seen.get(1).replaceFirst("below \\d+", ""));
    assertEquals("start removed: true", seen.get(2));
  }
  @Test void aClickThatIsHalfDoneWhenTheWindowOfTheManagerBecomesActiveAndShowsAChangeStillDoesItsAction(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    Map.of(
      "metadata", "[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+a+"}]",
      "names", "{\"available\":{\"a\":"+a+"},\"busy\":null}",
      "names_go", "{\"available\":null,\"busy\":{\"a\":"+a+"}}",
      "packages", "{\"state\":\"changed\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  var tmp= Path.of(args[0]).getParent();
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow")){ out.print("hello\\n"); }
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(tmp.resolve(verb.toLowerCase()+(verb.equals("Names") && Files.exists(tmp.resolve("go")) ? "_go" : "")+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=half"), "Nothing:{}\n");
    assertEquals(List.of("GuiProbe cleared"), out.lines().filter(l -> l.startsWith("GuiProbe ")).toList());
  }
  @Test void theCardOfAProjectChangesTheKindDeletesTheCacheAndForgets(@TempDir Path tmp) throws Exception{
    var a= infoMsg("Str:\""+tmp.resolve("a")+"\"");
    Map.of(
      "metadata", "[{\"attenuators\":null,\"kind\":\"code\",\"mounts\":null,\"path\":"+a+"}]",
      "names", "{\"available\":{\"a\":"+a+"},\"busy\":null}",
      "packages", "{\"state\":\"upToDate\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "", "kind", "", "deletecache", "", "forget", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":null,\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(Path.of(args[0]).resolveSibling(verb.toLowerCase()+".txt")));
""");
    managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-Dprobe.tmp="+tmp, "-javaagent:"+probeJar(tmp)+"=card"), "Nothing:{}\n");
    var asked= Fs.readUtf8(tmp.resolve("log.txt")).lines().filter(l -> Stream.of("Kind", "DeleteCache", "Forget").anyMatch(l::startsWith)).toList();
    assertEquals(List.of("Kind Name(a) data", "DeleteCache Name(a)", "Forget Name(a)"), asked);
  }
  @Test void eachButtonAndTextAreaOfTheManagerIsInReachForALongPathAndManyMains(@TempDir Path tmp) throws Exception{
    var weather= infoMsg("Str:\""+tmp.resolve("university", "second_year", "programming_languages", "assignments", "of_the_first_semester", "weather")+"\"");
    var longName= "m".repeat(175);
    var other= infoMsg("Str:\""+tmp.resolve(longName)+"\"");
    var noName= infoMsg("Str:\""+tmp.resolve("n".repeat(60))+"\"");
    var attenuators= IntStream.rangeClosed(1, 25).mapToObj(i -> "\"weather.Attenuator"+i+"\"").collect(Collectors.joining(","));
    var mains= IntStream.rangeClosed(1, 25).mapToObj(i -> "\"weather.Exercise"+i+"\":null").collect(Collectors.joining(","));
    Map.of(
      "metadata", "["+Stream.of(weather, other, noName).map(p -> "{\"attenuators\":{\"weather.Exercise1\":["+attenuators+"]},\"kind\":\"code\",\"mounts\":null,\"path\":"+p+"}").collect(Collectors.joining(","))+"]",
      "names", "{\"available\":{\""+longName+"\":"+other+",\"weather\":"+weather+"},\"busy\":null}",
      "packages", "{\"state\":\"upToDate\",\"upToDate\":null,\"outOfDate\":null}",
      "refreshcache", "",
      "packageinfo", "{\"manifest\":"+infoMsg("{\"mains\":{"+mains+"},\"attenuators\":null,\"dataRead\":null,\"dataEdit\":null}")+"}"
      ).forEach((verb, info) -> Fs.writeUtf8(tmp.resolve(verb+".txt"), info));
    var launcher= fakeMessage(tmp, """
  out.print("\\0Applied\\n\\0");
  if (verb.equals("Follow") || verb.equals("Changes")){ System.in.read(); }
  out.print(Files.readString(Path.of(args[0]).resolveSibling(verb.toLowerCase()+".txt")));
""");
    var out= managerGuiWith(tmp, "ManagerGui", List.of(messageProgram(launcher), "-javaagent:"+probeJar(tmp)+"=tabs"), "Nothing:{}\n");
    utils.Err.strCmp("GuiProbe Output: []\nGuiProbe Attenuators: []\nGuiProbe no name: []\nGuiProbe mm: []\n", out.lines().filter(l -> l.startsWith("GuiProbe ")).map(l -> l+"\n").collect(Collectors.joining()));
    var slidingIn= "a Border of 610x590 at (0, 0) does not fit in its parent";
    assertEquals(List.of(), out.lines().filter(l -> l.contains("clipped") && !l.contains(slidingIn)).toList());
  }
  static Path claimsProject(Path tmp, String code) throws IOException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.OpenWith as OpenWith;
use base.Shortcut as Shortcut;
"""+code);
    Fs.ensureDir(root.resolve("_col", "icons"));
    Fs.write(root.resolve("_col", "icons", "foo.png"), onePixelPng());
    realIcons(root);
    return root;
  }
  /// The icons of claims are checked by the compiler: every png, also inside a zip, becomes a 64x64 PNG image.
  static void realIcons(Path root) throws IOException{
    var img= new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
    var bout= new ByteArrayOutputStream();
    ImageIO.write(img, "png", bout);
    var png= bout.toByteArray();
    for (var f : Fs.walk(root, s -> s.filter(Fs::isRegularFile).toList())){
      var name= f.getFileName().toString();
      if (name.endsWith(".png")){ Fs.write(f, png); }
      if (!name.endsWith(".zip")){ continue; }
      var zout= new ByteArrayOutputStream();
      try (var in= new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(Fs.readAllBytes(f))); var out= new java.util.zip.ZipOutputStream(zout)){
        for (var e= in.getNextEntry(); e != null; e = in.getNextEntry()){
          var bytes= in.readAllBytes();
          out.putNextEntry(new java.util.zip.ZipEntry(e.getName()));
          out.write(e.getName().endsWith(".png") ? png : bytes);
          out.closeEntry();
        }
      }
      Fs.write(f, zout.toByteArray());
    }
  }
  @Test void mainsClaimingExtensionsRunOnThePortablePath(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo,"foo"], OpenWith[IconsFoo], Shortcut[IconsFoo,`fapp042`], Shortcut[IconsFoo]{s->base.Debug#(`foo`)}
Conflict:lib.Lib, Shortcut[base.IconsConflict]{s->base.Debug#(`conflict`)}
jjj
_lib/_rank_core.fear
iii
Lib:base.Main, base.OpenWith[base.IconsConflict,"fear"]{s->base.Debug#(`lib`)}
""");
    utils.Err.strCmp("conflict\nfoo\n", coordinator(root).main(root, stLib));
  }
  void claimRefused(Path tmp, String code, String expected) throws IOException{
    var root= claimsProject(tmp, code);
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp(expected, ex.getMessage());
  }
  @Test void wellFormedClaimsAreAccepted(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo,"q"], OpenWith[IconsFoo], Shortcut[IconsFoo,"fapp001"], Shortcut[IconsFoo]{s->base.Debug#(`foo`)}
Two:Main, OpenWith[IconsFoo,"q"], OpenWith[base.IconsConflict,"b"]{s->base.Debug#(`two`)}
P:Main, OpenWith[IconsFoo,"q"], Shortcut[IconsFoo]{}
Q:Main, OpenWith[IconsFoo,"q"], Shortcut[IconsFoo]{}
Paths:P, Q{s->base.Debug#(`paths`)}
Again:P, OpenWith[IconsFoo,"q"]{s->base.Debug#(`again`)}
M:Main{}
Inherited:M, Shortcut[IconsFoo,"fapp042"]{s->base.Debug#(`inherited`)}
Exts:Main, OpenWith[IconsFoo,"fear"], Shortcut[IconsFoo,"fapp123"], OpenWith[IconsFoo,`ffile123`], OpenWith[IconsFoo,"abcdefghij012345"], OpenWith[IconsFoo,"doc"], OpenWith[IconsFoo,`htm`]{s->base.Debug#(`exts`)}
Test:{ #: I -> I: Main, Shortcut[IconsFoo]{s->base.Debug#(`i`)} }
""");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Again": [[["col.IconsFoo", "_col/icons/foo.png", "", "fapp0"]], [["col.IconsFoo", "_col/icons/foo.png", "q", "q"]]],
    "col.Exts": [[["col.IconsFoo", "_col/icons/foo.png", "fapp123", "fapp123"]], [["col.IconsFoo", "_col/icons/foo.png", "fear", "fear"], ["col.IconsFoo", "_col/icons/foo.png", "ffile123", "ffile123"], ["col.IconsFoo", "_col/icons/foo.png", "abcdefghij012345", "abcdefghij012345"], ["col.IconsFoo", "_col/icons/foo.png", "doc", "doc"], ["col.IconsFoo", "_col/icons/foo.png", "htm", "htm"]]],
    "col.Foo": [[["col.IconsFoo", "_col/icons/foo.png", "fapp001", "fapp001"], ["col.IconsFoo", "_col/icons/foo.png", "", "fapp1"]], [["col.IconsFoo", "_col/icons/foo.png", "q", "q"], ["col.IconsFoo", "_col/icons/foo.png", "", "ffile0"]]],
    "col.I": [[["col.IconsFoo", "_col/icons/foo.png", "", "fapp2"]], []],
    "col.Inherited": [[["col.IconsFoo", "_col/icons/foo.png", "fapp042", "fapp042"]], []],
    "col.Paths": [[["col.IconsFoo", "_col/icons/foo.png", "", "fapp3"]], [["col.IconsFoo", "_col/icons/foo.png", "q", "q"]]],
    "col.Two": [[], [["col.IconsFoo", "_col/icons/foo.png", "q", "q"], ["base.IconsConflict", "icons/conflict.svg", "b", "b"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void aClaimWithoutMainIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Assoc:OpenWith[IconsFoo,"foo"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| Assoc:OpenWith[IconsFoo,"foo"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "Assoc"
Type declaration "Assoc" implements "OpenWith[_,_]".
Only a main can implement "OpenWith[_,_]":
type declaration "Assoc" must also implement "Main",
directly or through one of its supertypes.
Error 7 WellFormedness"""); }
  @Test void aClaimOnANamedObjectLiteralWithoutMainIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Test:{ #: I -> I: Shortcut[IconsFoo]{} }
""", """
In file: fear:/_col/_rank_app.fear

004| Test:{ #: I -> I: Shortcut[IconsFoo]{} }
   |                ^^^^^^^^^^^^^^^^^^^^^^^

While inspecting object literal "I"
Object literal "I" implements "Shortcut[_]".
Only a main can implement "Shortcut[_]":
object literal "I" must also implement "Main",
directly or through one of its supertypes.
Error 7 WellFormedness"""); }
  @Test void aClaimOnAnAnonymousObjectLiteralWithoutMainIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Test:{ #: Shortcut[IconsFoo] -> { .foo: base.Void -> base.Void } }
""", """
In file: fear:/_col/_rank_app.fear

004| Test:{ #: Shortcut[IconsFoo] -> { .foo: base.Void -> base.Void } }
   |                                 ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting object literal instance of "Shortcut[_]"
Object literal instance of "Shortcut[_]" implements "Shortcut[_]".
Only a main can implement "Shortcut[_]":
object literal instance of "Shortcut[_]" must also implement "Main",
directly or through one of its supertypes.
Error 7 WellFormedness"""); }
  @Test void aClaimWithoutMainBlamesTheDeclarationAddingIt(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
B:A{}
A:OpenWith[IconsFoo,"q"]{}
M:Main,A{}
""", """
In file: fear:/_col/_rank_app.fear

005| A:OpenWith[IconsFoo,"q"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements "OpenWith[_,_]".
Only a main can implement "OpenWith[_,_]":
type declaration "A" must also implement "Main",
directly or through one of its supertypes.
Error 7 WellFormedness"""); }
  @Test void aClaimWithoutMainInALowerRankPackageIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Foo:Main{s->base.Debug#(`foo`)}
jjj
_lib/_rank_core.fear
iii
Lib:base.Shortcut[base.IconsConflict]{}
""", """
In file: fear:/_lib/_rank_core.fear

001| Lib:base.Shortcut[base.IconsConflict]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "Lib"
Type declaration "Lib" implements "base.Shortcut[_]".
Only a main can implement "base.Shortcut[_]":
type declaration "Lib" must also implement "base.Main",
directly or through one of its supertypes.
Error 7 WellFormedness"""); }
  @Test void aClaimWithATypeVariableIconIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A[X:imm]:Main,OpenWith[X,"q"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A[X:imm]:Main,OpenWith[X,"q"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A[_]"
Type declaration "A[_]" implements `OpenWith[X,"q"]`.
"X" is not a valid icon.
Only concrete types with zero generic type arguments are valid icons.
Error 7 WellFormedness"""); }
  @Test void aClaimWithAGenericIconIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Box[X:imm]:{}
A:Main,Shortcut[Box[IconsFoo]]{}
""", """
In file: fear:/_col/_rank_app.fear

005| A:Main,Shortcut[Box[IconsFoo]]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements "Shortcut[Box[IconsFoo]]".
"Box[IconsFoo]" is not a valid icon.
Only concrete types with zero generic type arguments are valid icons.
Error 7 WellFormedness"""); }
  @Test void aClaimWithATypeVariableExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A[X:imm]:Main,OpenWith[IconsFoo,X]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A[X:imm]:Main,OpenWith[IconsFoo,X]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A[_]"
Type declaration "A[_]" implements "OpenWith[IconsFoo,X]".
The extension "X" is not a type name in quotes.
An extension is written as a type name in quotes, like `"ffile347"`, `"xml"` or `"txt"`;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aClaimWithATypeNameExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,IconsFoo]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,IconsFoo]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements "OpenWith[IconsFoo,IconsFoo]".
The extension "IconsFoo" is not a type name in quotes.
An extension is written as a type name in quotes, like `"ffile347"`, `"xml"` or `"txt"`;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aClaimWithANumberExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[IconsFoo,42]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[IconsFoo,42]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements "Shortcut[IconsFoo,42]".
The extension "42" is not a type name in quotes.
An extension is written as a type name in quotes, like `"fapp042"`;
or implement "Shortcut[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void anUppercaseExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,"Txt"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,"Txt"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,"Txt"]`.
"Txt" is not a valid extension.
An extension is 1 to 16 characters,
each a lowercase letter "a"-"z" or a digit "0"-"9", with no dot;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aMultiDotExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,"tar.gz"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,"tar.gz"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,"tar.gz"]`.
"tar.gz" is not a valid extension.
An extension is 1 to 16 characters,
each a lowercase letter "a"-"z" or a digit "0"-"9", with no dot;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aLeadingDotExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,".txt"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,".txt"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,".txt"]`.
".txt" is not a valid extension.
An extension is 1 to 16 characters,
each a lowercase letter "a"-"z" or a digit "0"-"9", with no dot;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void anEmptyExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,""]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,""]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,""]`.
"" is not a valid extension.
An extension is 1 to 16 characters,
each a lowercase letter "a"-"z" or a digit "0"-"9", with no dot;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aTooLongExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,"abcdefghij0123456"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,"abcdefghij0123456"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,"abcdefghij0123456"]`.
"abcdefghij0123456" is not a valid extension.
An extension is 1 to 16 characters,
each a lowercase letter "a"-"z" or a digit "0"-"9", with no dot;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void theFearlessExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,`fearless`]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,`fearless`]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements "OpenWith[IconsFoo,`fearless`]".
"fearless" is not a valid extension.
The extension "fearless" is reserved;
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void anExtensionClaimedTwiceIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[IconsFoo,"fapp042"],Shortcut[base.IconsConflict,"fapp042"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[IconsFoo,"fapp042"],Shortcut[base.IconsConflict,"fapp042"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" claims the extension "fapp042" more than once:
both `Shortcut[IconsFoo,"fapp042"]` and `Shortcut[base.IconsConflict,"fapp042"]` claim it.
A main can claim each extension at most once,
across all its "OpenWith[_,_]" and "Shortcut[_,_]",
since one extension has one icon.
Error 7 WellFormedness"""); }
  @Test void anExtensionClaimedTwiceWithDifferentDelimitersIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,"txt"],OpenWith[IconsFoo,`txt`]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,"txt"],OpenWith[IconsFoo,`txt`]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" claims the extension "txt" more than once:
both `OpenWith[IconsFoo,"txt"]` and "OpenWith[IconsFoo,`txt`]" claim it.
A main can claim each extension at most once,
across all its "OpenWith[_,_]" and "Shortcut[_,_]",
since one extension has one icon.
Error 7 WellFormedness"""); }
  @Test void aShortcutOfAnotherExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[IconsFoo,"bar"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[IconsFoo,"bar"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `Shortcut[IconsFoo,"bar"]`.
"bar" is not a shortcut extension:
a shortcut file only starts its main,
so it must not look like a document of another program or a file of the project.
A shortcut extension is "fapp" followed by digits, like "fapp42";
or implement "Shortcut[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aShortcutOfAFfileExtensionIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[IconsFoo,"ffile042"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[IconsFoo,"ffile042"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `Shortcut[IconsFoo,"ffile042"]`.
"ffile042" is not a shortcut extension:
a shortcut file only starts its main,
so it must not look like a document of another program or a file of the project.
A shortcut extension is "fapp" followed by digits, like "fapp42";
or implement "Shortcut[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aShortcutOfAFappExtensionWithALetterIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[IconsFoo,"fapp042x"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[IconsFoo,"fapp042x"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `Shortcut[IconsFoo,"fapp042x"]`.
"fapp042x" is not a shortcut extension:
a shortcut file only starts its main,
so it must not look like a document of another program or a file of the project.
A shortcut extension is "fapp" followed by digits, like "fapp42";
or implement "Shortcut[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void anOpenWithNeverClaimsAFappExtension(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsFoo,"fapp042"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsFoo,"fapp042"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "A"
Type declaration "A" implements `OpenWith[IconsFoo,"fapp042"]`.
"fapp042" is a shortcut extension:
"fapp" followed by digits names the shortcut files of the Fearless manager.
Use an extension of the form "ffile" followed by digits, like "ffile42",
or a system extension, like "log";
or implement "OpenWith[_]" to let the Fearless manager choose one.
Error 7 WellFormedness"""); }
  @Test void aCompilationFailingAfterTheFrontendKeepsTheOldDocumentation(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, "///The first text.\nA:Main{}\n");
    compile(coordinator(root), root);
    var html= root.resolve(Coordinator.outDir).resolve("_col.html");
    var before= Fs.readUtf8(html);
    assertTrue(before.contains("The first text."));
    var rank= root.resolve("_col").resolve("_rank_app.fear");
    Fs.writeUtf8(rank, Fs.readUtf8(rank).replace("///The first text.\nA:Main{}", "///The second text.\nA:Main,OpenWith[base.Str,\"q\"]{}"));
    assertThrows(UserError.class, () -> compile(coordinator(root), root));
    assertEquals(before, Fs.readUtf8(html));
    assertEquals(Fs.readUtf8(root.resolve(Coordinator.outDir).resolve("_col.txt")).contains("The second text."), false);
  }
  @Test void aClaimWhoseIconIsNotAnImageFileIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[base.Str,"q"]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[base.Str,"q"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements `base.OpenWith[base.Str,"q"]`.
The icon "base.Str" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aClaimWhoseIconIsImageFileItselfIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,Shortcut[base.ImageFile]{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,Shortcut[base.ImageFile]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements "base.Shortcut[base.ImageFile]".
The icon "base.ImageFile" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aClaimWhoseIconIsAPlainDeclarationIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Data:Mid{}
Mid:{}
A:Main,Shortcut[Data]{}
""", """
In file: fear:/_col/_rank_app.fear

006| A:Main,Shortcut[Data]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements "base.Shortcut[col.Data]".
The icon "col.Data" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void anInheritedClaimWithABadIconBlamesTheDeclarationAddingIt(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Data:{}
B:A{}
A:Main,Shortcut[Data]{}
""", """
In file: fear:/_col/_rank_app.fear

006| A:Main,Shortcut[Data]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements "base.Shortcut[col.Data]".
The icon "col.Data" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aClaimOnAnObjectLiteralMainWithABadIconIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Data:{}
Test:{ #: I -> I: Main,OpenWith[Data,"q"]{s->base.Debug#(`i`)} }
""", """
In file: fear:/_col/_rank_app.fear

005| Test:{ #: I -> I: Main,OpenWith[Data,"q"]{s->base.Debug#(`i`)} }
   |                ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting object literal "col.I"
Object literal "col.I" implements `base.OpenWith[col.Data,"q"]`.
The icon "col.Data" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aClaimWhoseIconIsAnAbstractImageFileIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[Icon,"q"]{}
Icon:Img{}
Img:base.ImageFile{}
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[Icon,"q"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements `base.OpenWith[col.Icon,"q"]`.
The icon "col.Icon" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aClaimWhoseIconIsATextAssetIsRefused(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
A:Main,OpenWith[IconsNotes,"q"]{}
jjj
_col/icons/notes.txt
iii
some notes
""", """
In file: fear:/_col/_rank_app.fear

004| A:Main,OpenWith[IconsNotes,"q"]{}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.A"
Type declaration "col.A" implements `base.OpenWith[col.IconsNotes,"q"]`.
The icon "col.IconsNotes" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  @Test void aHandWrittenImageFileIsNotAnIcon(@TempDir Path tmp) throws Exception{ claimRefused(tmp, """
Fake:base.ImageFile{
  .path: base.Str -> "fear:/_col/icons/foo.png";
  .diskPath: base.Str -> "_col/icons/foo.png";
  .originalFileName: base.Str -> "foo.png";
  }
Foo:Main, OpenWith[Fake,"foo"]{s->base.Debug#(`foo`)}
""", """
In file: fear:/_col/_rank_app.fear

009| Foo:Main, OpenWith[Fake,"foo"]{s->base.Debug#(`foo`)}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "col.Foo"
Type declaration "col.Foo" implements `base.OpenWith[col.Fake,"foo"]`.
The icon "col.Fake" is not the type generated for an image file.
An icon is the type generated for an image file,
like "IconsFoo" for "_pkg/icons/foo.png", or "base.IconsConflict"."""); }
  static void edit(Path file, String from, String to){ Fs.writeUtf8(file, Fs.readUtf8(file).replace(from, to)); }
  @Test void aClaimReadBackFromTheInfoFileOfALowerRankPackageIsChecked(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Conflict:lib.Lib, Shortcut[base.IconsConflict]{s->base.Debug#(`conflict`)}
jjj
_lib/_rank_core.fear
iii
Lib:base.Main, base.OpenWith[base.IconsConflict,"fear"]{s->base.Debug#(`lib`)}
""");
    utils.Err.strCmp("conflict\n", coordinator(root).main(root, stLib));
    edit(root.resolve("_col", "_rank_app.fear"), "{s->base.Debug#(`conflict`)}", """
{s->base.Debug#(`conflict`)}
Clash:lib.Lib, OpenWith[IconsFoo,"fear"]{s->base.Debug#(`clash`)}""");
    var ex= assertThrows(UserError.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_col/_rank_app.fear

005| Clash:lib.Lib, OpenWith[IconsFoo,"fear"]{s->base.Debug#(`clash`)}
   | ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

While inspecting type declaration "Clash"
Type declaration "Clash" claims the extension "fear" more than once:
both `OpenWith[IconsFoo,"fear"]` and `OpenWith[base.IconsConflict,"fear"]` claim it.
A main can claim each extension at most once,
across all its "OpenWith[_,_]" and "Shortcut[_,_]",
since one extension has one icon.
Error 7 WellFormedness""", ex.getMessage());
  }
  /// The manifest of every _<pkg>.info of the project, as its Info text.
  static String manifests(Path root){
    var jsons= Fs.walk(root.resolve(Coordinator.outDir), s -> s.filter(p -> p.getFileName().toString().endsWith(".info")).sorted().toList());
    return jsons.stream().map(p -> "--- "+p.getFileName()+"\n"+manifest(Fs.readUtf8(p))).reduce("", String::concat);
  }
  private static String manifest(String json){
    var start= json.indexOf("\"manifest\":\"")+12;
    var res= new StringBuilder();
    for (var i= start; json.charAt(i) != '"'; i += 1){
      var c= json.charAt(i);
      if (c != '\\'){ res.append(c); continue; }
      i += 1;
      res.append(json.charAt(i) == 'n' ? '\n' : json.charAt(i));
    }
    return res.toString();
  }
  @Test void mainsInfoRecordsTheClaimsOfTheTopRankMainsWithTheirIcons(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo,"foo"], OpenWith[lib.IconsLib], Shortcut[base.IconsConflict,`fapp042`], Shortcut[ZInBar]{s->base.Debug#(`foo`)}
jjj
_col/z.zip/in/bar.png
iii
not read by the compiler
jjj
_lib/_rank_core.fear
iii
Lib:base.Main, base.OpenWith[base.IconsConflict,"fear"]{s->base.Debug#(`lib`)}
jjj
_lib/icons/lib.png
iii
not read by the compiler
""");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Foo": [[["base.IconsConflict", "icons/conflict.svg", "fapp042", "fapp042"], ["col.ZInBar", "_col/z.zip//in/bar.png", "", "fapp0"]], [["col.IconsFoo", "_col/icons/foo.png", "foo", "foo"], ["lib.IconsLib", "_lib/icons/lib.png", "", "ffile0"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
--- _lib.info
{
  "mains": {
    "lib.Lib": [[], [["base.IconsConflict", "icons/conflict.svg", "fear", "fear"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void aSecondCompileKeepsTheMainsInfoEntriesOfAnUnchangedPackage(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_app.fear
iii
use base.Main as Main;
use base.OpenWith as OpenWith;
A:Main, OpenWith[IconsA]{s->base.Debug#(`a`)}
jjj
_a/icons/a.png
iii
not read by the compiler
jjj
_b/_rank_app.fear
iii
use base.Main as Main;
B:Main{s->base.Debug#(`b`)}
""");
    realIcons(root);
    compile(coordinator(root), root);
    edit(root.resolve("_b", "_rank_app.fear"), "B:Main", "C:Main{s->base.Debug#(`c`)}\nB:Main");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _a.info
{
  "mains": {
    "a.A": [[], [["a.IconsA", "_a/icons/a.png", "", "ffile0"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
--- _b.info
{
  "mains": {
    "b.B": [[], []],
    "b.C": [[], []]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void aPackageWithNoFileIsNotAPackageOfTheProject(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_lib/_rank_core.fear
iii
Lib:{}
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
App:Main{s->base.Debug#(`app`)}
""");
    compile(coordinator(root), root);
    Fs.rmTree(root.resolve("_lib"));
    var res= coordinator(root).packages(root, "code");
    assertEquals(List.of("app"), Stream.concat(res.upToDate().stream(), res.outOfDate().stream()).toList());
  }
  @Test void aPackageInAZipFileIsAPackageOfTheProjectBeforeItsFirstCompile(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p.zip/_rank_app.fear
iii
use base.Main as Main;
App:Main{s->base.Debug#(`app`)}
jjj
lib.zip/_q/_rank_core.fear
iii
Lib:{}
""");
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("p", "q")), coordinator(root).packages(root, "code"));
  }
  @Test void aHiddenFolderInAZipFileHoldsNoPackage(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
app.fearless
iii

jjj
lib.zip/_q/_rank_core.fear
iii
Lib:{}
jjj
lib.zip/.old/_gone/_rank_core.fear
iii
Gone:{}
""");
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("q")), coordinator(root).packages(root, "code"));
  }
  @Test void aFileNamedAsAZipFileThatIsNotAZipFileHoldsNoPackage(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_app/_rank_app.fear
iii
use base.Main as Main;
App:Main{s->base.Debug#(`app`)}
""");
    Fs.writeUtf8(root.resolve("notes.zip"), "not a zip\n");
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("app")), coordinator(root).packages(root, "code"));
  }
  @Test void aLinkInsideTheProjectHoldsNoPackage(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_app/_rank_app.fear
iii
use base.Main as Main;
App:Main{s->base.Debug#(`app`)}
""");
    var target= Files.createDirectories(tmp.resolve("target"));
    for (var name : List.of("notes", ".notes")){
      if (!Fs.isWindows()){ Files.createSymbolicLink(root.resolve(name), target); continue; }
      assertEquals(0, new ProcessBuilder("cmd", "/c", "mklink", "/J", root.resolve(name).toString(), target.toString()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
    }
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("app")), coordinator(root).packages(root, "code"));
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("[###]This path is a symbolic link/junction/mount point.[###]", ex.getMessage());
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.compileNotEnded, List.of(), List.of("app")), coordinator(root).packages(root, "code"));
  }
  @Test void aDeletedPackageInfoFileForcesARecompile(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo,"foo"]{s->base.Debug#(`foo`)}
""");
    compile(coordinator(root), root);
    var text= manifests(root);
    assertTrue(compiled(root));
    Fs.delete(root.resolve(Coordinator.outDir).resolve("_col.info"));
    assertEquals(List.of("col"), coordinator(root).packages(root, "code").outOfDate());
    touch(root.resolve("_col", "_rank_app.fear"));
    compile(coordinator(root), root);
    utils.Err.strCmp(text, manifests(root));
    assertEquals(Set.of("col.Foo"), files(mains(coordinator(root), root)));
  }
  @Test void everyPackageListsItsMainsAndARemovedPackageLosesItsManifest(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main{s->base.Debug#(`foo`)}
jjj
_lib/_rank_core.fear
iii
Lib:base.Main, base.OpenWith[base.IconsConflict,"fear"]{s->base.Debug#(`lib`)}
""");
    compile(coordinator(root), root);
    assertEquals(Set.of("col.Foo", "lib.Lib"), files(mains(coordinator(root), root)));
    Fs.rmTree(root.resolve("_col"));
    assertFalse(compiled(root));
    utils.Err.strCmp("lib\n", coordinator(root).main(root, stLib));
    assertFalse(Fs.exists(root.resolve(Coordinator.outDir).resolve("_col.info")));
    utils.Err.strCmp("""
--- _lib.info
{
  "mains": {
    "lib.Lib": [[], [["base.IconsConflict", "icons/conflict.svg", "fear", "fear"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void deletedManifestsForceARecompileOfEveryPackage(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main{s->base.Debug#(`foo`)}
jjj
_more/_rank_app.fear
iii
More:base.Main{s->base.Debug#(`more`)}
""");
    compile(coordinator(root), root);
    var text= manifests(root);
    try (var s= Fs.list(root.resolve(Coordinator.outDir))){ for (var p : s.filter(p -> p.toString().endsWith(".info")).toList()){ Fs.delete(p); } }
    assertEquals(List.of("col", "more"), coordinator(root).packages(root, "code").outOfDate());
    touch(root.resolve("_col", "_rank_app.fear"));
    compile(coordinator(root), root);
    utils.Err.strCmp(text, manifests(root));
    assertTrue(compiled(root));
  }
  void aCorruptedCacheFileIsCacheCorrupted(Path tmp, String file, java.util.function.UnaryOperator<byte[]> corrupt, String expected){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
    var out= root.resolve(Coordinator.outDir);
    var cached= out.resolve(file);
    Fs.ofV(() -> Fs.write(cached, corrupt.apply(Fs.readAllBytes(cached))));
    var ex= assertThrows(UserError.class, () -> main(root, List.of()));
    utils.Err.strCmp(expected, ex.getMessage());
    assertTrue(UserError.cacheCorrupted(ex.getMessage()));
    assertTrue(Fs.exists(cached));
    Fs.rmTree(out);
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  static String crashedWithCache(String detail){ return "Fearless crashed: either this project's compilation cache was corrupted, or this is a Fearless bug.\n\nDetails:\n"+detail+"[###]"; }
  @Test void aGarbledRecordOfTheMapsMakesItsPackageBuildAgain(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
jjj
_q/_rank_app999.fear
iii
B:{}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
    var info= root.resolve(Coordinator.outDir).resolve("_p.info");
    var good= Fs.readUtf8(info);
    Fs.writeUtf8(info, good.replaceFirst("\"inputsSnapshot\":\"", "\"inputsSnapshot\":\"garbled"));
    assertTrue(compiled(root));
    touch(root.resolve("_q", "_rank_app999.fear"));
    utils.Err.strCmp("hi\n", main(root, List.of()));
    assertEquals(good, Fs.readUtf8(info));
  }
  @Test void aGarbledManifestIsCacheCorrupted(@TempDir Path tmp){
    aCorruptedCacheFileIsCacheCorrupted(tmp, "_p.info", bs -> new String(bs, UTF_8).replaceFirst("\"manifest\":\"", "\"manifest\":\"[").getBytes(UTF_8), crashedWithCache("utils.Bug"));
  }
  @Test void anInfoFileWithAnUnknownReferenceCapabilityIsCacheCorrupted(@TempDir Path tmp){
    aCorruptedCacheFileIsCacheCorrupted(tmp, "_p.info", bs -> new String(bs, UTF_8).replaceFirst("\"imm\"", "\"imx\"").getBytes(UTF_8), crashedWithCache("java.lang.IllegalArgumentException"));
  }
  @Test void anInfoFileWithATypeOfReferenceCapabilityMutHIsCacheCorrupted(@TempDir Path tmp){
    aCorruptedCacheFileIsCacheCorrupted(tmp, "_p.info", bs -> new String(bs, UTF_8).replaceFirst("\\[\"p.A\",\"mut\"", "[\"p.A\",\"mutH\"").getBytes(UTF_8), crashedWithCache("java.lang.AssertionError"));
  }
  @Test void anInfoFileWithAnIsoMethodIsCacheCorrupted(@TempDir Path tmp){
    aCorruptedCacheFileIsCacheCorrupted(tmp, "_p.info", bs -> new String(bs, UTF_8).replaceFirst("\\[\".main\",\"imm\"", "[\".main\",\"iso\"").getBytes(UTF_8), crashedWithCache("java.lang.AssertionError"));
  }
  @Test void anInfoFileWithARepeatedSupertypeIsCacheCorrupted(@TempDir Path tmp){
    aCorruptedCacheFileIsCacheCorrupted(tmp, "_p.info", bs -> new String(bs, UTF_8).replaceFirst("\\[\"base.Main\"\\]", "[\"base.Main\"],[\"base.Main\"]").getBytes(UTF_8), crashedWithCache("java.lang.AssertionError"));
  }
  @Test void aMapDirectiveEditedInAHigherRankPackageMakesItsTargetPackageNotBuilt(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pkc/_rank_app100.fear
iii
use base.Str as Str;
C:{.text:Str->"c";}
jjj
_pkd/_rank_app100.fear
iii
use base.Str as Str;
C:{.text:Str->"d";}
jjj
_pkb/_rank_app200.fear
iii
use base.Str as Str;
B:{.text:Str->a.C.text;}
jjj
_pka/_rank_app999.fear
iii
use base.Main as Main;
map a as _pkc in _pkb;
A:Main{s->base.Debug#(pkb.B.text)}
""");
    utils.Err.strCmp("c\n", main(root, List.of()));
    edit(root.resolve("_pka", "_rank_app999.fear"), "map a as _pkc", "map a as _pkd");
    assertFalse(compiled(root));
    utils.Err.strCmp("d\n", main(root, List.of()));
  }
  @Test void aMovedIconOfALowerRankPackageIsFollowed(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[lib.IconsLib]{s->base.Debug#(`foo`)}
jjj
_lib/_rank_core.fear
iii
Lib:{}
jjj
_lib/icons/lib.png
iii
not read by the compiler
""");
    compile(coordinator(root), root);
    Fs.move(root.resolve("_lib", "icons", "lib.png"), root.resolve("_lib", "icons", "lib.gif"));
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Foo": [[], [["lib.IconsLib", "_lib/icons/lib.gif", "", "ffile0"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
--- _lib.info
{
  "mains": {},
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void aMovedIconIsFollowedInTheManifestOfAPackageBelowTheTopRank(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main{s->base.Debug#(`foo`)}
jjj
_mid/_rank_driver.fear
iii
Mid:base.Main, base.OpenWith[lib.IconsLib]{s->base.Debug#(`mid`)}
jjj
_lib/_rank_core.fear
iii
Lib:{}
jjj
_lib/icons/lib.png
iii
not read by the compiler
""");
    compile(coordinator(root), root);
    Fs.move(root.resolve("_lib", "icons", "lib.png"), root.resolve("_lib", "icons", "lib.gif"));
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Foo": [[], []]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
--- _lib.info
{
  "mains": {},
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
--- _mid.info
{
  "mains": {
    "mid.Mid": [[], [["lib.IconsLib", "_lib/icons/lib.gif", "", "ffile0"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void aDocUsingTheSelfNameOfAnAnonymousLiteralIsAcceptedAndNotShown(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
Bar:{ .bar: Nat; .twice: Nat }
Foo:{ .make: Bar -> {'self
  .bar -> 1;
  ///Twice `self.bar`, the bar of `self`.
  .twice -> self.bar + (self.bar)
  } }
App:Main{s->base.Debug#(`app`)}
""");
    utils.Err.strCmp("app\n", main(root, List.of()));
    var html= Fs.readUtf8(root.resolve(Coordinator.outDir).resolve("_p.html"));
    assertFalse(html.contains("Twice"));
  }
  @Test void aRemovedPackageMakesTheProjectOutOfDateAndLosesItsMains(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Foo:Main{s->base.Debug#(`foo`)}
jjj
_lib/_rank_core.fear
iii
Lib:base.Main{s->base.Debug#(`lib`)}
""");
    compile(coordinator(root), root);
    Fs.rmTree(root.resolve("_col"));
    assertFalse(compiled(root));
    compile(coordinator(root), root);
    assertEquals(Set.of("lib.Lib"), files(mains(coordinator(root), root)));
  }
  @Test void aPackageGetsTheSameDocsWhetherThePackageBelowItWasCompiledInTheSameBuildOrNot(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_lib/_rank_core.fear
iii
use base.Nat as Nat;
Zorker:{.zork: Nat}
Make:{.make: Zorker -> {5}}
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
///Calls `.zork`.
App:Main{s->base.Debug#(`app`)}
""");
    utils.Err.strCmp("app\n", main(root, List.of()));
    var html= root.resolve(Coordinator.outDir).resolve("_app.html");
    var clean= Fs.readUtf8(html);
    edit(root.resolve("_app", "_rank_app.fear"), "Calls", "Calls");
    utils.Err.strCmp("app\n", main(root, List.of()));
    assertEquals(clean, Fs.readUtf8(html));
  }
  @Test void aDeletedPackageJarIsBuiltAgain(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
    Fs.delete(root.resolve(Coordinator.outDir).resolve("_p.jar"));
    assertEquals(List.of("p"), coordinator(root).packages(root, "code").outOfDate());
    touch(root.resolve("_p", "_rank_app999.fear"));
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void inheritedClaimsAreListedOnce(@TempDir Path tmp) throws Exception{
    var root= claimsProject(tmp, """
Opener:Main, OpenWith[IconsFoo,"foo"], Shortcut[IconsFoo]{}
Other:Main, Shortcut[IconsFoo], OpenWith[IconsFoo]{}
Foo:Opener, Other, Shortcut[base.IconsConflict,"fapp042"], OpenWith[IconsFoo]{s->base.Debug#(`foo`)}
""");
    compile(coordinator(root), root);
    utils.Err.strCmp("""
--- _col.info
{
  "mains": {
    "col.Foo": [[["base.IconsConflict", "icons/conflict.svg", "fapp042", "fapp042"], ["col.IconsFoo", "_col/icons/foo.png", "", "fapp0"]], [["col.IconsFoo", "_col/icons/foo.png", "", "ffile0"], ["col.IconsFoo", "_col/icons/foo.png", "foo", "foo"]]]
  },
  "attenuators": [],
  "dataRead": [],
  "dataEdit": []
}
""", manifests(root));
  }
  @Test void theTypesOfAnInfoFileAreSorted(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
Dog:{} Ant:{} Fox:{} Cat:{} Elk:{} Bee:{}
""");
    compile(coordinator(root), root);
    var types= Pattern.compile("\\[\"col\\.(\\w+)\",\"mut\"").matcher(Fs.readUtf8(root.resolve(".fearless_out", "_col.info"))).results().map(r -> r.group(1)).toList();
    assertEquals(List.of("Ant", "Bee", "Cat", "Dog", "Elk", "Fox"), types);
  }
  @Test void literalTypesInSignaturesCompileRunAndAreReadBackFromTheApiJson(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_lib/_rank_core.fear
iii
Lit:{ .m(x: "a\\"): base.Str -> x; .n(x: `b"c`): base.Str -> x; .k: 5 -> 5; }
jjj
_col/_rank_app.fear
iii
Hello:base.Main{s->base.Debug#((lib.Lit.m("a\\"))+(lib.Lit.n(`b"c`))+(lib.Lit.k.str))}
""");
    utils.Err.strCmp("a\\b\"c5\n", coordinator(root).main(root, stLib));
    edit(root.resolve("_col", "_rank_app.fear"), "(lib.Lit.k.str)", "(lib.Lit.k.str)+`!`");
    utils.Err.strCmp("a\\b\"c5!\n", coordinator(root).main(root, stLib));
  }
  @Test void anAssetWhoseNameForgesNoValidTypeIsReportedAgainstTheRealFile(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("hi")}
jjj
_col/_1.txt
iii
hello
""");
    var ex= assertThrows(UserError.class, () -> coordinator(root).main(root, stLib));
    assertFalse(ex.getMessage().contains(SourceOracleWithAutoload.autoloadFileSuffix), ex.getMessage());
    utils.Err.strCmp("""
Invalid path in this project folder.

Root: [###]
Path: "_col/_1.txt"

What went wrong
- Auto-loading this file would declare a type called "_1".
  That is not a Fearless type name: after any leading underscores, a type name
  must start with an uppercase letter.

How to fix
- Rename the file so that its name starts with a letter.
  Examples: "my_notes.txt" auto-loads as "MyNotes", "_notes.txt" as "_Notes".

We check this so that you[###]
""", ex.getMessage());
  }
  @Test void anApiPreservingEditCompilesAgainTheDependentPackage(@TempDir Path tmp) throws Exception{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core.fear
iii
use base.Str as Str;
Greeting:{ .hi: Str -> "hi" }
jjj
_b/_rank_app.fear
iii
use base.Main as Main;
use a.Greeting as Greeting;
Hello:Main{s->base.Debug#(Greeting.hi)}
""");
    var c= coordinator(root);
    utils.Err.strCmp("hi\n", c.main(root, stLib));
    var out= root.resolve(Coordinator.outDir);
    var aJar= Fs.lastModified(out.resolve("_a.jar"));
    var bJar= Fs.lastModified(out.resolve("_b.jar"));
    edit(root.resolve("_a/_rank_core.fear"), "\"hi\"", "\"ho\"");
    utils.Err.strCmp("ho\n", c.main(root, stLib));
    assertNotEquals(aJar, Fs.lastModified(out.resolve("_a.jar")));
    assertNotEquals(bJar, Fs.lastModified(out.resolve("_b.jar")));
  }
  // Confirms expected behaviour: only the packages at the highest rank number get their Main run.
  @Test void onlyTheHighestRankPackageMainRuns(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("from core")}
jjj
_z/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("from app")}
""");
    var out= coordinator(root).main(root, stLib);
    utils.Err.strCmp("[###]from app[###]", out);
    assertFalse(out.contains("from core"), out);
  }
  // Confirms expected behaviour: packages tied for that highest rank number all run.
  @Test void allPackagesAtTheHighestRankRun(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("from a")}
jjj
_z/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("from z")}
""");
    var out= coordinator(root).main(root, stLib);
    utils.Err.strCmp("[###]from a[###]", out);
    utils.Err.strCmp("[###]from z[###]", out);
  }
  @Test void flowsAreDeterministic(){ testOk("testFlowDeterminism"); }
  // The sequential flow returns 0 without evaluating any other element, so the parallel one must
  // return as well, whatever the elements past the decision do: here they never return.
  @Test void flowFirstDoesNotWaitForDivergingElements() throws InterruptedException{
    var project= freshIntegrationRoot("testFlowTermination");
    var c= coordinator(project);
    compile(c, project);
    var out= new StringBuilder();
    var child= Coordinator.startMain(project, ResolveResource.stLibPath, "term.FirstDoesNotWaitForTheRest", Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), c.sharedClasspath(), out::append);
    var waiter= new Thread(() -> {
      try{ child.await(); }
      catch (InterruptedException _){ child.kill(); }
    });
    waiter.start();
    waiter.join(60_000);
    if (waiter.isAlive()){ child.kill(); fail("first! did not return within 60s while the later elements diverge:\n"+out); }
    utils.Err.strCmp("0\n", out.toString());
  }
  @Test void testForkJoin() throws InterruptedException{ testOk("testForkJoin"); }
  String runForkJoinMain(String main) throws InterruptedException{
    var root= ResolveResource.integrationTests.resolve("testForkJoinTraces");
    compileOk("testForkJoinTraces");
    var out= new StringBuilder();
    Coordinator.startMain(root, ResolveResource.stLibPath, main, Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), coordinator(root).sharedClasspath(), out::append).await();
    return out.toString();
  }
  @Test void anErrorInAParallelArgumentHasTheTraceOfTheSequentialRun() throws InterruptedException{
    utils.Err.strCmp("""
deep
imm Deep#(_) error line: 9 in file _traces/_rank_app.fear
imm True.if(_) error line: [###] in file datatypes/bools.fear
imm Bool?(_) error line: [###] in file datatypes/bools.fear
imm Deep#(_) error line: 8 in file _traces/_rank_app.fear
imm Deep#(_) error line: 12 in file _traces/_rank_app.fear
imm False.if(_) error line: [###] in file datatypes/bools.fear
imm Bool?(_) error line: [###] in file datatypes/bools.fear
imm Deep#(_) error line: 8 in file _traces/_rank_app.fear
imm Direct#(_) error line: 17 in file _traces/_rank_app.fear
imm DeepMain.main(_) error line: 20 in file _traces/_rank_app.fear
""", runForkJoinMain("traces.DeepMain"));
  }
  @Test void anErrorInTheLastArgumentOfForkJoinHasTheTraceOfTheSequentialRun() throws InterruptedException{
    utils.Err.strCmp("""
last
imm Fails#(_) error line: 7 in file _traces/_rank_app.fear
imm LastMain.main(_) error line: 21 in file _traces/_rank_app.fear
imm ForkJoin#(_,_,_) error line: [###] in file fork_join.fear
imm LastMain.main(_) error line: 21 in file _traces/_rank_app.fear
""", runForkJoinMain("traces.LastMain"));
  }
  static boolean recursionCompiled;
  String runRecursionMain(String main) throws InterruptedException{
    var root= ResolveResource.integrationTests.resolve("runRecursion");
    if (!recursionCompiled){ compileOk("runRecursion"); recursionCompiled = true; }
    var out= new StringBuilder();
    Coordinator.startMain(root, ResolveResource.stLibPath, main, Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), coordinator(root).sharedClasspath(), out::append).await();
    return out.toString();
  }
  @Test void aDeepRecursionOverflowsTheStackOfMain() throws InterruptedException{
    utils.Err.strCmp("[###]The program ran out of stack space[###]", runRecursionMain("rec.NaiveSum"));
  }
  @Test void runRecursionOnEveryStepIsDeepAndFast() throws InterruptedException{
    var start= System.nanoTime();
    utils.Err.strCmp("500000500000", runRecursionMain("rec.DeepSum"));
    var millis= (System.nanoTime()-start)/1_000_000;
    assertTrue(millis < 20_000, "one million steps took "+millis+"ms");
  }
  @Test void aFamilyNestingTooManyCallsOnOneThreadOverflows() throws InterruptedException{
    utils.Err.strCmp("[###]The program ran out of stack space[###]", runRecursionMain("rec.CrowdedSum"));
  }
  @Test void aFamilyWithTheSameStackAndALowerDepthFits() throws InterruptedException{
    utils.Err.strCmp("5000050000", runRecursionMain("rec.SpreadSum"));
  }
  @Test void aFamilyNestedInAnotherRunsOnItsOwnThreads() throws InterruptedException{
    utils.Err.strCmp("2100000", runRecursionMain("rec.MixedSum"));
  }
  @Test void aDeeplyNestedStructureIsBuiltAndWalked() throws InterruptedException{
    utils.Err.strCmp("1000000", runRecursionMain("rec.NestSize"));
  }
  @Test void errorsReachTheCallerAcrossThreads() throws InterruptedException{
    utils.Err.strCmp("deep boom", runRecursionMain("rec.ErrorsPropagate"));
  }
  @Test void anErrorAcrossThreadsShowsOneContinuousStackTrace() throws InterruptedException{
    utils.Err.strCmp("""
deep boom
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm True.if(_) error line: [###] in file datatypes/bools.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm _RunRecursion#(_,_) error line: [###] in file run_recursion.fear
imm RunRecursion#(_) error line: [###] in file run_recursion.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm False.if(_) error line: [###] in file datatypes/bools.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm _RunRecursion#(_,_) error line: [###] in file run_recursion.fear
imm RunRecursion#(_) error line: [###] in file run_recursion.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm False.if(_) error line: [###] in file datatypes/bools.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm _RunRecursion#(_,_) error line: [###] in file run_recursion.fear
imm RunRecursion#(_) error line: [###] in file run_recursion.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm False.if(_) error line: [###] in file datatypes/bools.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm _RunRecursion#(_,_) error line: [###] in file run_recursion.fear
imm RunRecursion#(_) error line: [###] in file run_recursion.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm False.if(_) error line: [###] in file datatypes/bools.fear
imm Fail#(_) error line: 18 in file _rec/_rank_app.fear
imm GluedTrace.main(_) error line: 27 in file _rec/_rank_app.fear
""", runRecursionMain("rec.GluedTrace"));
  }
  @Test void aLiteralInheritsTheSameAbstractMutMethodFromTwoSupertypes(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
A:{ mut .m: Nat; .z: Nat }
B:{ mut .m: Nat }
Mk:{ .mk(k: Nat): A -> Bar:A,B{ .z -> k } }
App:Main{s->Debug#(Mk.mk(1).z)}
""");
    utils.Err.strCmp("1\n", coordinator(root).main(root, stLib));
  }
  @Test void aConcreteMethodImplementsTheAbstractMethodOfAnotherSupertypeInALiteralInsideAMethod(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
A:{ .m: Nat -> 1; .z: Nat }
B:{ .m: Nat }
Mk:{ .mk(k: Nat): A -> Bar:A,B{ .z -> k } }
App:Main{s->Debug#(Mk.mk(2).m + (Mk.mk(2).z))}
""");
    utils.Err.strCmp("3\n", coordinator(root).main(root, stLib));
  }
  @Test void aConcreteMethodImplementsTheAbstractMethodOfAnotherSupertype(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
A:{ .m: Nat -> 1 }
B:{ .m: Nat }
C:A,B{}
App:Main{s->Debug#(C.m)}
""");
    utils.Err.strCmp("1\n", coordinator(root).main(root, stLib));
  }
  @Test void aConcreteMethodInheritedByASupertypeImplementsTheAbstractMethodOfAnotherSupertype(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Shape:{ .m: Nat }
Base:{ .m: Nat -> 1 }
Extra1:{}
Extra2:{}
Mid:Base,Extra1,Extra2{}
Both:Shape,Mid{}
Direct:Shape,Base{}
MidDirect:Mid,Direct{}
DirectMid:Direct,Mid{}
BothDirect:Both,Direct{}
Deep:Shape,MidDirect{}
Two:Mid{ .m -> 2 }
ShapeTwo:Shape,Mid,Two{}
Mk:{ .mk(k: Nat): Shape -> Captures:Shape,Mid{ .k: Nat -> k } }
App:Main{s->Debug#(Both.m.str+(MidDirect.m)+(DirectMid.m)+(BothDirect.m)+(Deep.m)+(Mk.mk(3).m)+(ShapeTwo.m))}
""");
    utils.Err.strCmp("1111112\n", main(root, List.of()));
  }
  @Test void aConcreteMethodIsInheritedNextToAnotherOneThatImplementsTheSameAbstractMethod(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Void as Void;
use base.Debug as Debug;
A: { .m: Void; }
B: { .m: Void -> Debug#"B" }
D: A, B { }
O: A, B { .m -> Debug#"O" }
L: D, O { }
K: L { .n: Void -> this.m }
Three: { #(a: Void, b: Void, c: Void): Void -> Void }
App: Main { s -> Three#(D.m, L.m, K.n) }
""");
    utils.Err.strCmp("B\nO\nO\n", main(root, List.of()));
  }
  @Test void aLiteralWithNoSupertypeGoesThroughAGenericMethod(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Void as Void;
use base.Debug as Debug;
P: { .z: Void -> Debug#"z" }
Id: { #[T](x: T): T -> x }
Skip: { #(a: Void, b: Void): Void -> Void }
Go: { .go(p: iso P): Void -> {'self .foo: Void -> Skip#(p.z, Id#(self).bar); .bar: Void -> Debug#"bar" }.foo }
App: Main { s -> Go.go(iso P) }
""");
    utils.Err.strCmp("z\nbar\n", main(root, List.of()));
  }
  @Test void anAbstractTypeInheritsTheNameOfTwoNamedSupertypes(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
A:base.Named{}
B:base.Named{}
C:A,B{ .x: Nat }
D:C{ .x -> 3 }
App:Main{s->Debug#(D.name)}
""");
    utils.Err.strCmp("p.D\n", coordinator(root).main(root, stLib));
  }
  @Test void aLiteralCapturingAVariableHasItsOwnNameUnderTwoNamedSupertypes(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
use base.Named as Named;
A:Named{}
B:Named{}
Mk:{ .mk(k: Nat): Named -> Bar:A,B{ .k: Nat -> k } }
App:Main{s->Debug#(Mk.mk(1).name)}
""");
    utils.Err.strCmp("p.Bar\n", main(root, List.of()));
  }
  @Test void theNameOfNamedImplementsTheAbstractNameOfAnotherSupertype(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Nat as Nat;
use base.Str as Str;
use base.Debug as Debug;
use base.Named as Named;
HasName:{ read .name: Str }
Both:HasName,Named{}
Mk:{ .mk(k: Nat): HasName -> Bar:Named,HasName{ .k: Nat -> k } }
App:Main{s->Debug#(Both.name+" "+(Mk.mk(1).name))}
""");
    utils.Err.strCmp("p.Both p.Bar\n", main(root, List.of()));
  }
  @Test void anAbstractTypeInheritsTheLogOfTwoInMemoryLogSupertypes(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
A:base.InMemoryLog[Nat]{}
B:base.InMemoryLog[Nat]{}
C:A,B{ .x: Nat }
D:C{ .x -> 3 }
App:Main{s->Debug#(D.x)}
""");
    utils.Err.strCmp("3\n", coordinator(root).main(root, stLib));
  }
  @Test void aTypeInheritsTheLogOfAnAbstractTypeWithTwoFileLogSupertypes(@TempDir Path tmp) throws IOException{
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.FileLog as FileLog;
use base.Str as Str;
A:FileLog{}
B:FileLog{}
C:A,B{ .x: Str }
D:C{ .x -> "logged by D" }
App:Main{s->D.log(D.x)}
""");
    main(root, List.of());
    var logs= root.resolve(".out", "logs", "_p");
    assertEquals(theOneLogFile(logs, "d$"), theOneLogFile(logs, ""));
    utils.Err.strCmp("[###] logged by D\n", Fs.readUtf8(theOneLogFile(logs, "d$")));
  }
  @Test void aSubtypeOfAnAbstractTypeWithTwoCacheSupertypesHasACacheOfItsOwn(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Nat as Nat;
use base.Cache as Cache;
use base.CacheF as CacheF;
A:CacheF[Nat]{ # -> Block#(Debug#("a"), 1) }
B:CacheF[Nat]{ # -> Block#(Debug#("b"), 2) }
C:A,B{ # -> Block#(Debug#("c"), this.x); .x: Nat }
D:C{ .x -> 3 }
App:Main{s->Block#
  .do{ Debug#(Cache#(A)) }
  .do{ Debug#(Cache#(D)) }
  .do{ Debug#(Cache#(A)) }
  .do{ Debug#(Cache#(D)) }
  .done
  }
""");
    utils.Err.strCmp("""
a
1
c
3
1
3
""", main(root, List.of()));
  }
  @Test void aTypeCannotImplementTwoCaches(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Nat as Nat;
use base.CacheF as CacheF;
Both:CacheF[Nat],CacheF[Nat,Nat]{ # -> 1; #(a) -> a.get + 1 }
""");
    var ex= assertThrows(UserError.class, () -> compile(coordinator(root), root));
    utils.Err.strCmp("[###]Ambiguous implementation for method \"._uniqueCache\" with 0 parameters.[###]", ex.getMessage());
  }
  @Test void aSubtypeOfACacheHasACacheOfItsOwn(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Block as Block;
use base.Debug as Debug;
use base.Nat as Nat;
use base.Cache as Cache;
use base.CacheF as CacheF;
A:CacheF[Nat]{ # -> Block#(Debug#("a"), 1) }
B:A,CacheF[Nat]{ # -> Block#(Debug#("b"), 2) }
Hello:Main{s->Block#
  .do{ Debug#(Cache#(A)) }
  .do{ Debug#(Cache#(B)) }
  .do{ Debug#(Cache#(A)) }
  .do{ Debug#(Cache#(B)) }
  .done
  }
""");
    utils.Err.strCmp("""
a
1
b
2
1
2
""", coordinator(root).main(root, stLib));
  }
  @Test void aSelfNameEndingWithAPrimeCompiles(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
B2:{ mut .get: Nat; read .n: Nat }
Mk:{ .m(k: Nat): mut B2 -> mut B2{'me'mut .get -> me'.n + k; read .n -> 5 } }
App:Main{s->Debug#(Mk.m(1).get)}
""");
    utils.Err.strCmp("6\n", coordinator(root).main(root, stLib));
  }
  @Test void aStackTraceNamesTheFearlessTypesMethodsAndLines(){
    utils.Err.strCmp("""
AAAAh
imm Bar.bar error line: 8 in file _hello/_rank_app.fear
imm Foo.foo error line: 7 in file _hello/_rank_app.fear
imm Hello.main(_) error line: 6 in file _hello/_rank_app.fear
""", run("helloStackTraces"));
  }
  @Test void aFailingGetShowsNoActionFrames(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_hello/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Void as Void;
Hello:Main{s->Foo.foo}
Foo:{.foo:Void->Bar.bar(7 .getDiv 0)}
Bar:{.bar(n:Nat):Void->{}}
""");
    utils.Err.strCmp("""
Nat.getDiv: d==0
imm Nat.getDiv(_) error line: [###]
imm Foo.foo error line: 5 in file _hello/_rank_app.fear
imm Hello.main(_) error line: 4 in file _hello/_rank_app.fear
""", coordinator(root).main(root, stLib));
  }
  @Test void anUncaughtStackOverflowShowsFearlessFramesAndNoJavaFrames(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Debug as Debug;
Rec:{#(n: Nat): Nat -> (n == 0).if{.then -> 0; .else -> n + (this#(n - 1))}}
App:Main{s -> Debug#(Rec#1_000_000)}
""");
    var out= coordinator(root).main(root, stLib);
    utils.Err.strCmp("""
[###]The program ran out of stack space[###]
imm Rec#(_) error line: 4 in file _p/_rank_app.fear
[###]""", out);
    assertEquals(List.of(), out.lines().filter(l -> l.startsWith("\tat ")).limit(3).toList());
  }
  @Test void aStackOverflowInTheFirstUseOfATypeLeavesTheTypeUsable(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Void as Void;
use base.Str as Str;
use base.Nat as Nat;
use base.F as F;
use base.Debug as Debug;
use base.Block as Block;
use base.CapTry as CapTry;
use base.RunRecursion as RunRecursion;
use base.Lists as Lists;
use base.Sets as Sets;
use base.Maps as Maps;
use base.Cache as Cache;
use base.CacheF as CacheF;
use base.Try as Try;
use base.Error as Error;
Own: { .get: Nat -> 8 }
Five: CacheF[Nat]{ 5 }
Deep: { #(d: Nat, f: F[Nat]): Nat -> d == 0 ?{ .then -> f#; .else -> 0 + (this#(d - 1, f)) } }
Small: { #(d: Nat, f: F[Nat]): Nat -> RunRecursion{ .stackSize -> 600_000 }#{ Deep#(d, f) } }
Deepest: {
  #(t: mut CapTry, low: Nat, high: Nat): Nat -> this.at(t, low, high, (low + high).getTruncDiv 2);
  .at(t: mut CapTry, low: Nat, high: Nat, mid: Nat): Nat -> low == mid ?{ .then -> low; .else ->
    t#{ Small#(mid, { 1 }) }.run{ .ok _ -> this#(t, mid, high); .info _ -> this#(t, low, mid) } } }
FirstUse: {
  #(t: mut CapTry, name: Str, f: F[Nat]): Void -> this.from(t, name, f, Deepest#(t, 0, 50_000) + 3);
  .from(t: mut CapTry, name: Str, f: F[Nat], top: Nat): Void -> Block#
    .do{ (0 =~~= 250).flow.for{ n -> t#{ Small#(top - (n * ((top + 600).getTruncDiv 1250)), f) }.run{ .ok _ -> Void; .info _ -> Void } } }
    .do{ Debug#(name + " " + (f#)) }
    .done }
App: Main{s -> Block#
  .let[mut CapTry] t= {s.try}
  .do{ FirstUse#(t, "own", { Own.get }) }
  .do{ FirstUse#(t, "list", { Lists#(3, 1, 2).flow.sort{::}.size }) }
  .do{ FirstUse#(t, "set", { Sets#({::}, 1, 2).size }) }
  .do{ FirstUse#(t, "map", { Maps#({::}, "k", 2).get "k" }) }
  .do{ FirstUse#(t, "str", { "a b c".split(" ").size }) }
  .do{ FirstUse#(t, "error", { Try#[Nat]{ Error.msg "boom" }.run{ .ok n -> n; .info _ -> 4 } }) }
  .do{ FirstUse#(t, "cache", { Cache#Five }) }
  .done}
""");
    utils.Err.strCmp("""
own 8
list 3
set 2
map 2
str 3
error 4
cache 5
""", main(root, List.of("-XX:MaxJavaStackTraceDepth=16")));
  }
  @Test void aMainEndingWithAnErrorExitsWith1AndTheOtherMainsStillRun(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
A:Main{s->base.Error.msg`boom`}
B:Main{s->base.Debug#(`b`)}
""");
    var c= coordinator(root);
    utils.Err.strCmp("""
boom
imm A.main(_) error line: 2 in file _col/_rank_app.fear
b
""", c.main(root, stLib));
    var cp= Push.of(root.resolve(Coordinator.outDir), c.sharedClasspath());
    var out= new StringBuilder();
    assertEquals(1, Coordinator.startProgram(Coordinator.runData(root, stLib), cp, "_col.Main", out::append).await(), out::toString);
    assertEquals(1, Coordinator.startMain(root, stLib, "col.A", Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), c.sharedClasspath(), out::append).await(), out::toString);
    assertEquals(0, Coordinator.startMain(root, stLib, "col.B", Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), c.sharedClasspath(), out::append).await(), out::toString);
  }
  @Test void aMainEndingWithAJavaErrorExitsWith1() throws InterruptedException{
    var root= ResolveResource.integrationTests.resolve("runRecursion");
    if (!recursionCompiled){ compileOk("runRecursion"); recursionCompiled = true; }
    var out= new StringBuilder();
    assertEquals(1, Coordinator.startMain(root, ResolveResource.stLibPath, "rec.NaiveSum", Optional.empty(), Map.of(), Map.of(), List.of(), List.of(), coordinator(root).sharedClasspath(), out::append).await(), out::toString);
    utils.Err.strCmp("[###]The program ran out of stack space[###]", out.toString());
  }
  @Test void aMapMentionsAPackageThatDoesNotExist(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pka/_rank_app999.fear
iii
use base.Main as Main;
map a as _nonexistentpkg in _pkb;
Hello:Main{s->base.Debug#(pkb.B.text)}
jjj
_pkb/_rank_app200.fear
iii
use base.Str as Str;
B:{.text:Str->a.C.text;}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The map refers to the code inside folders named "_nonexistentpkg", but no folder is named "_nonexistentpkg":
- "map a as _nonexistentpkg in _pkb;"; written in fear:/_pka/_rank_app999.fear
Existing folders:
- "_base"
- "_pka"
- "_pkb"
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void useOfAHigherRankPackageIsReportedAsARankProblem(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core345.fear
iii
use base.Main as Main;
use z.Greeting as Greeting;
Hello:Main{s->base.Debug#(Greeting.hi)}
jjj
_z/_rank_app.fear
iii
use base.Str as Str;
Greeting:{ .hi: Str -> "hi" }
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_a/_rank_core345.fear

002| use z.Greeting as Greeting;
   |     ^^^^^^^^^^

While inspecting package header
"use" directive refers to the code inside folders named "_z",
which has a higher rank than the code inside folders named "_a".
Folders named "_a" have rank "core345" ("_rank_core345.fear")
and folders named "_z" have rank "app999" ("_rank_app.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void qualifiedNameOfAHigherRankPackageIsReportedAsARankProblem(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(z.Greeting.hi)}
jjj
_z/_rank_app.fear
iii
use base.Str as Str;
Greeting:{ .hi: Str -> "hi" }
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_a/_rank_core.fear

002| Hello:Main{s->base.Debug#(z.Greeting.hi)}
   |                           ^^^^^^^^^^

While inspecting a type name
The type name "z.Greeting" refers to the code inside folders named "_z",
which has a higher rank than the code inside folders named "_a".
Folders named "_a" have rank "core999" ("_rank_core.fear")
and folders named "_z" have rank "app999" ("_rank_app.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void qualifiedNameOfASameRankPackageIsReportedAsARankProblem(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(z.Greeting.hi)}
jjj
_z/_rank_core999.fear
iii
use base.Str as Str;
Greeting:{ .hi: Str -> "hi" }
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_a/_rank_core.fear

002| Hello:Main{s->base.Debug#(z.Greeting.hi)}
   |                           ^^^^^^^^^^

While inspecting a type name
The type name "z.Greeting" refers to the code inside folders named "_z",
which has the same rank as the code inside folders named "_a".
Folders named "_a" have rank "core999" ("_rank_core.fear")
and folders named "_z" have rank "core999" ("_rank_core999.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void useOfASameRankPackageIsReportedAsARankProblem(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core.fear
iii
use base.Main as Main;
use z.Greeting as Greeting;
Hello:Main{s->base.Debug#(Greeting.hi)}
jjj
_z/_rank_core999.fear
iii
use base.Str as Str;
Greeting:{ .hi: Str -> "hi" }
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_a/_rank_core.fear

002| use z.Greeting as Greeting;
   |     ^^^^^^^^^^

While inspecting package header
"use" directive refers to the code inside folders named "_z",
which has the same rank as the code inside folders named "_a".
Folders named "_a" have rank "core999" ("_rank_core.fear")
and folders named "_z" have rank "core999" ("_rank_core999.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", ex.getMessage());
  }
  static void versions(Path root){
    FsDsl.materialize(root, """
_webserver_v12/_rank_core100.fear
iii
use base.Str as Str;
Server:{ .version: Str -> "v12" }
jjj
_webserver_v13/_rank_core200.fear
iii
use base.Str as Str;
Server:{ .version: Str -> "v13" }
jjj
_shop/_rank_app100.fear
iii
use base.Str as Str;
map webserver as _webserver_v12 in _shop;
Shop:{ .server: Str -> webserver.Server.version }
jjj
_blog/_rank_app200.fear
iii
use base.Str as Str;
map webserver as _webserver_v13 in _blog;
use webserver.Server as Server;
Blog:{ .server: Str -> Server.version }
jjj
_app/_rank_app999.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#("shop "+(shop.Shop.server)+", blog "+(blog.Blog.server))}
""");
  }
  @Test void twoPackagesUseTwoVersionsOfTheSamePackageThroughTheSamePackageName(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    versions(root);
    utils.Err.strCmp("shop v12, blog v13\n", coordinator(root).main(root, stLib));
  }
  @Test void aHigherRankPackageChoosesTheVersionUsedByALowerRankPackage(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_foo_v4/_rank_core100.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v4" }
jjj
_foo_v5/_rank_core200.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v5" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _lib instead of _foo_v4;
Hello:Main{s->base.Debug#("lib uses "+(lib.Lib.foo))}
""");
    utils.Err.strCmp("lib uses v5\n", coordinator(root).main(root, stLib));
  }
  @Test void aDocReferenceUsesThePackageNameOfTheMap(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_c/_rank_core.fear
iii
use base.Str as Str;
A:{ .name: Str -> "c" }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map a as _c in _app;
///Shows the name of `a.A`.
Show:{ .of(x: a.A): base.Str -> x.name }
App:Main{s->base.Debug#(Show.of(a.A))}
""");
    utils.Err.strCmp("c\n", coordinator(root).main(root, stLib));
  }
  @Test void aDocReferenceByTheFolderNameOfAMapIsBroken(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_c/_rank_core.fear
iii
use base.Str as Str;
A:{ .name: Str -> "c" }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map a as _c in _app;
///Shows the name of `c.A`.
Show:{ .of(x: a.A): base.Str -> x.name }
App:Main{s->base.Debug#(Show.of(a.A))}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
[###]Broken reference in a doc comment.[###]
""", ex.getMessage());
  }
  @Test void anOverrideWithoutInsteadOfIsAnError(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_foo_v4/_rank_core100.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v4" }
jjj
_foo_v5/_rank_core200.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v5" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _lib;
Hello:Main{s->base.Debug#("lib uses "+(lib.Lib.foo))}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
Expected: "map foo as _foo_v5 in _lib instead of _foo_v4;".
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void anInsteadOfWithNothingOverriddenIsAnError(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_foo_v5/_rank_core200.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v5" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _lib instead of _foo_v4;
Hello:Main{s->base.Debug#("lib uses "+(lib.Lib.foo))}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_app/_rank_app.fear
No map of lower rank chooses another folder.
Expected: "map foo as _foo_v5 in _lib;".
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void anOverrideListsOnlyTheFoldersItRejects(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_foo_v4/_rank_core100.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v4" }
jjj
_foo_v5/_rank_core200.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v5" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_libuser1/_rank_worker100.fear
iii
map foo as _foo_v5 in _lib instead of _foo_v4;
User1:{}
jjj
_libuser2/_rank_worker200.fear
iii
map foo as _foo_v4 in _lib;
User2:{}
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _lib instead of _foo_v4;
Hello:Main{s->base.Debug#("lib uses "+(lib.Lib.foo))}
""");
    utils.Err.strCmp("lib uses v5\n", coordinator(root).main(root, stLib));
  }
  @Test void withoutAnOverrideALowerRankPackageKeepsItsOwnVersion(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_foo_v4/_rank_core100.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v4" }
jjj
_foo_v5/_rank_core200.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v5" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _app;
Hello:Main{s->base.Debug#("lib uses "+(lib.Lib.foo)+", app uses "+(foo.Foo.version))}
""");
    utils.Err.strCmp("lib uses v4, app uses v5\n", coordinator(root).main(root, stLib));
  }
  @Test void aVersionFolderNameIsNotAPackageNameWhenAMapNamesIt(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_webserver_v12/_rank_core100.fear
iii
use base.Str as Str;
Server:{ .version: Str -> "v12" }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map webserver as _webserver_v12 in _app;
Hello:Main{s->base.Debug#(webserver_v12.Server.version)}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear

003| Hello:Main{s->base.Debug#(webserver_v12.Server.version)}
   |                           ^^^^^^^^^^^^^^^^^^^^

While inspecting a type name
Source code inside folders named "_app" cannot use package name "webserver_v12".
Did you mean "webserver" ?
Visible package names:
- "base"
- "webserver"
Source code inside folders named "_app" uses package name "webserver"
to refer to the code inside folders named "_webserver_v12",
because of "map webserver as _webserver_v12 in _app", written in fear:/_app/_rank_app.fear.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void aMapOfAnExistingPackage(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_a/_rank_core100.fear
iii
use base.Str as Str;
A:{ .text: Str -> "a" }
jjj
_c/_rank_core200.fear
iii
use base.Str as Str;
A:{ .text: Str -> "c" }
jjj
_b/_rank_app.fear
iii
use base.Main as Main;
map a as _c in _b;
map c as _a in _b;
Hello:Main{s->base.Debug#(a.A.text)}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
A map cannot give package name "a", because folders named "_a" exist:
- "map a as _c in _b;"; written in fear:/_b/_rank_app.fear
With no map, package name "a" refers to the code inside folders named "_a".
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void threePackageNamesForOneFolderAreAnError(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_c/_rank_core.fear
iii
use base.Str as Str;
A:{ .text: Str -> "c" }
jjj
_b/_rank_app.fear
iii
use base.Main as Main;
map a as _c in _b;
map d as _c in _b;
map e as _c in _b;
Hello:Main{s->base.Debug#(a.A.text)}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
Source code inside folders named "_b" can use only one package name
to refer to the code inside folders named "_c":
- "map a as _c in _b;"; written in fear:/_b/_rank_app.fear
- "map d as _c in _b;"; written in fear:/_b/_rank_app.fear
- "map e as _c in _b;"; written in fear:/_b/_rank_app.fear
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void aMapToTheTargetItself(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_b/_rank_app.fear
iii
use base.Main as Main;
map me as _b in _b;
Hello:Main{s->base.Debug#(`b`)}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
A map cannot refer to the code inside folders named "_b"
for source code inside folders named "_b":
- "map me as _b in _b;"; written in fear:/_b/_rank_app.fear
Source code inside folders named "_b" uses the simple names of its own types.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void aMapInAPackageThatDoesNotExist(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pka/_rank_app999.fear
iii
use base.Main as Main;
map a as _pkc in _pkbb;
Hello:Main{s->base.Debug#(pkb.B.text)}
jjj
_pkb/_rank_app200.fear
iii
use base.Str as Str;
B:{.text:Str->a.C.text;}
jjj
_pkc/_rank_app100.fear
iii
use base.Str as Str;
C:{.text:Str->"c";}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The map applies to source code inside folders named "_pkbb", but no folder is named "_pkbb":
- "map a as _pkc in _pkbb;"; written in fear:/_pka/_rank_app999.fear
Did you mean "_pkb" ?
Existing folders:
- "_pka"
- "_pkb"
- "_pkc"
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void aMapInBase(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pka/_rank_app999.fear
iii
use base.Main as Main;
map a as _pka in _base;
Hello:Main{s->base.Debug#(`hi`)}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
A map cannot apply to source code inside folders named "_base":
- "map a as _pka in _base;"; written in fear:/_pka/_rank_app999.fear
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void aMapToAHigherRankPackage(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_pka/_rank_app999.fear
iii
use base.Main as Main;
map a as _pka in _pkb;
Hello:Main{s->base.Debug#(pkb.B.text)}
T:{.text:base.Str->"t";}
jjj
_pkb/_rank_app200.fear
iii
use base.Str as Str;
B:{.text:Str->a.T.text;}
""");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The map refers to the code inside folders named "_pka",
which has a higher rank than the code inside folders named "_pkb":
- "map a as _pka in _pkb;"; written in fear:/_pka/_rank_app999.fear
Folders named "_pkb" have rank "app200" ("_rank_app200.fear")
and folders named "_pka" have rank "app999" ("_rank_app999.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", ex.getMessage());
  }
  static final String foos= Stream.of("3", "4", "5", "6").map(v -> """
_foo_vV/_rank_coreV00.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "vV" }
jjj
""".replace("V", v)).collect(Collectors.joining());
  static String fooLib(String maps){ return "_lib/_rank_driver.fear\niii\nuse base.Str as Str;\n"+maps+"Lib:{ .foo: Str -> foo.Foo.version }\njjj\n"; }
  static String fooUser(String folder, String rank, String maps){ return "_"+folder+"/_rank_"+rank+".fear\niii\n"+maps+"User"+folder+":{}\njjj\n"; }
  static String fooApp(String maps){ return "_app/_rank_app.fear\niii\nuse base.Main as Main;\n"+maps+"Hello:Main{s->base.Debug#(\"lib uses \"+(lib.Lib.foo))}\n"; }
  String mapsRun(Path tmp, String project) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, project);
    return coordinator(root).main(root, stLib);
  }
  String mapsError(Path tmp, String project){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, project);
    return assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage();
  }
  @Test void aMapAgreeingWithALowerRankMapNeedsNoInsteadOf(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v4\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v4 in _lib;\n")));
  }
  @Test void aMapListingItsOwnFolderInInsteadOfIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v4 in _lib instead of _foo_v4;"; written in fear:/_app/_rank_app.fear
No map of lower rank chooses another folder.
Expected: "map foo as _foo_v4 in _lib;".
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v4 in _lib instead of _foo_v4;\n")));
  }
  @Test void anInsteadOfListingAFolderTwiceIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib instead of _foo_v4, _foo_v4;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
Expected: "map foo as _foo_v5 in _lib instead of _foo_v4;".
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4, _foo_v4;\n")));
  }
  @Test void anInsteadOfListingAFolderNoMapChoseIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib instead of _foo_v4, _foo_v3;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
Expected: "map foo as _foo_v5 in _lib instead of _foo_v4;".
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4, _foo_v3;\n")));
  }
  @Test void aLibraryChangingItsPinBreaksTheOverrideOfTheApplication(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4;\n")));
    edit(root.resolve("_lib", "_rank_driver.fear"), "_foo_v4", "_foo_v3");
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v3 in _lib;"; written in fear:/_lib/_rank_driver.fear
Expected: "map foo as _foo_v5 in _lib instead of _foo_v3;".
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void removingAnOverrideGivesTheLibraryItsPinBack(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4;\n")));
    edit(root.resolve("_app", "_rank_app.fear"), "map foo as _foo_v5 in _lib instead of _foo_v4;\n", "");
    utils.Err.strCmp("lib uses v4\n", coordinator(root).main(root, stLib));
  }
  @Test void twoMapsOfTheSameRankChoosingDifferentFoldersConflict(@TempDir Path tmp){
    utils.Err.strCmp("""
Maps of the same rank give package name "foo" different folders,
for source code inside folders named "_lib":
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_w1/_rank_worker.fear
- "map foo as _foo_v6 in _lib instead of _foo_v4;"; written in fear:/_w2/_rank_worker.fear

How maps work:
- A rank file can have lines like "map name as _folder in _target;".
- With no map, package name "x" refers to the code inside folders named "_x".
- A map in a rank file of higher rank overrides the maps of lower rank,
  and lists their folders with "instead of".

How to fix it:
- Decide which folder package name "foo" refers to,
  for source code inside folders named "_lib".
- Add one map in a rank file of higher rank
  (typically the rank file of your application),
  with "instead of" listing every folder chosen by the maps of lower rank.
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("w1", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooUser("w2", "worker", "map foo as _foo_v6 in _lib instead of _foo_v4;\n")
      +fooApp("")));
  }
  @Test void twoMapsOfTheSameRankChoosingTheSameFolderAgree(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("w1", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooUser("w2", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooApp("")));
  }
  @Test void twoMapsOfTheSameRankAgreeingOnTheFolderAreBothChecked(@TempDir Path tmp){
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v5 in _lib;"; written in fear:/_w2/_rank_worker.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
Expected: "map foo as _foo_v5 in _lib instead of _foo_v4;".
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("w1", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooUser("w2", "worker", "map foo as _foo_v5 in _lib;\n")
      +fooApp("")));
  }
  @Test void aHigherRankMapResolvesAConflictOfTheSameRank(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v6\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("w1", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooUser("w2", "worker", "map foo as _foo_v6 in _lib instead of _foo_v4;\n")
      +fooApp("map foo as _foo_v6 in _lib instead of _foo_v4, _foo_v5;\n")));
  }
  @Test void aMapToAFolderOfTheSameRankIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
The map refers to the code inside folders named "_foo",
which has the same rank as the code inside folders named "_lib":
- "map ff as _foo in _lib;"; written in fear:/_app/_rank_app.fear
Folders named "_lib" have rank "driver999" ("_rank_driver.fear")
and folders named "_foo" have rank "driver999" ("_rank_driver999.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", mapsError(tmp, """
_foo/_rank_driver999.fear
iii
Foo:{}
jjj
"""+fooLib("")+fooApp("map ff as _foo in _lib;\n")));
  }
  @Test void aMapCanNotGiveThePackageNameBase(@TempDir Path tmp){
    utils.Err.strCmp("""
A map cannot give package name "base", because folders named "_base" exist:
- "map base as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
With no map, package name "base" refers to the code inside folders named "_base".
Error 7 WellFormedness
""", mapsError(tmp, foos+fooLib("map base as _foo_v4 in _lib;\nmap foo as _foo_v4 in _lib;\n")+fooApp("")));
  }
  @Test void anOverrideMakingTwoPackageNamesReferToOneFolderIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
Source code inside folders named "_lib" can use only one package name
to refer to the code inside folders named "_foo_v5":
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_app/_rank_app.fear
- "map newfoo as _foo_v5 in _lib;"; written in fear:/_lib/_rank_driver.fear
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\nmap newfoo as _foo_v5 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4;\n")));
  }
  @Test void anApplicationOverridesOneLibraryAndLeavesAnotherOnItsPin(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib1 uses v5, lib2 uses v4\n", mapsRun(tmp, foos+"""
_lib1/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib1;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_lib2/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib2;
Lib:{ .foo: Str -> foo.Foo.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map foo as _foo_v5 in _lib1 instead of _foo_v4;
Hello:Main{s->base.Debug#("lib1 uses "+(lib1.Lib.foo)+", lib2 uses "+(lib2.Lib.foo))}
"""));
  }
  static String describeProject(String appMaps){ return foos+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .describe(f: foo.Foo): Str -> f.version }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
"""+appMaps+"""
Hello:Main{s->base.Debug#(lib.Lib.describe(foo.Foo))}
"""; }
  @Test void aLibraryReceivesAFooCreatedByTheApplicationAfterAnOverride(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("v5\n", mapsRun(tmp, describeProject("map foo as _foo_v5 in _app;\nmap foo as _foo_v5 in _lib instead of _foo_v4;\n")));
  }
  @Test void aLibraryOnItsOwnPinRejectsAFooOfAnotherVersion(@TempDir Path tmp){
    var msg= mapsError(tmp, describeProject("map foo as _foo_v5 in _app;\n"));
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear
[###]foo_v4.Foo[###]
Source code inside folders named "_app" uses package name "foo"
to refer to the code inside folders named "_foo_v5",
because of "map foo as _foo_v5 in _app", written in fear:/_app/_rank_app.fear.
[###]""", msg);
  }
  @Test void anOverrideBreakingTheLibraryNamesTheRankFileThatChoseTheVersion(@TempDir Path tmp){
    var msg= mapsError(tmp, foos+"""
_foo_v7/_rank_core700.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v7"; .legacy: Str -> "legacy" }
jjj
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v7 in _lib;
Lib:{ .foo: Str -> foo.Foo.legacy }
jjj
"""+fooApp("map foo as _foo_v5 in _lib instead of _foo_v7;\n"));
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear
[###]
Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v5",
because of "map foo as _foo_v5 in _lib instead of _foo_v7", written in fear:/_app/_rank_app.fear.
[###]""", msg);
  }
  @Test void onlyTheWinningMapIsCheckedForInsteadOf(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v6\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("mid", "worker", "map foo as _foo_v5 in _lib;\n")
      +fooApp("map foo as _foo_v6 in _lib instead of _foo_v4, _foo_v5;\n")));
  }
  @Test void aMapCanNotGiveTheNameOfAnotherVersionFolder(@TempDir Path tmp){
    utils.Err.strCmp("""
A map cannot give package name "foo_v4", because folders named "_foo_v4" exist:
- "map foo_v4 as _foo_v5 in _lib;"; written in fear:/_app/_rank_app.fear
With no map, package name "foo_v4" refers to the code inside folders named "_foo_v4".
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo_v4 as _foo_v5 in _lib;\n")));
  }
  @Test void aZippedLibraryIsOverriddenByTheApplication(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n").replace("_lib/_rank_driver.fear", "_lib.zip/_rank_driver.fear")
      +fooApp("map foo as _foo_v5 in _lib instead of _foo_v4;\n")));
  }
  @Test void aLibraryLeavesTheVersionToTheApplication(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
use foo.Foo as Foo;
Lib:{ .foo: Str -> Foo.version }
jjj
"""+fooApp("map foo as _foo_v5 in _lib;\n")));
  }
  static String insteadOfError(String written, String overridden, String expected){ return """
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "%s;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "%s;"; written in fear:/_lib/_rank_driver.fear
Expected: "%s;".
Error 7 WellFormedness
""".formatted(written, overridden, expected); }
  @Test void anApplicationFollowsALibraryThroughSeveralReleasesOfItsPin(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    var lib= root.resolve("_lib", "_rank_driver.fear");
    var app= root.resolve("_app", "_rank_app.fear");
    utils.Err.strCmp("lib uses v3\n", mapsRun(tmp, foos+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
use foo.Foo as Foo;
Lib:{ .foo: Str -> Foo.version }
jjj
"""+fooApp("map foo as _foo_v3 in _lib;\n")));
    edit(lib, "use foo.Foo as Foo;\n", "map foo as _foo_v4 in _lib;\nuse foo.Foo as Foo;\n");
    utils.Err.strCmp(insteadOfError("map foo as _foo_v3 in _lib", "map foo as _foo_v4 in _lib", "map foo as _foo_v3 in _lib instead of _foo_v4"),
      assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(app, "map foo as _foo_v3 in _lib;", "map foo as _foo_v5 in _lib instead of _foo_v4;");
    utils.Err.strCmp("lib uses v5\n", coordinator(root).main(root, stLib));
    edit(lib, "_foo_v4", "_foo_v6");
    utils.Err.strCmp(insteadOfError("map foo as _foo_v5 in _lib instead of _foo_v4", "map foo as _foo_v6 in _lib", "map foo as _foo_v5 in _lib instead of _foo_v6"),
      assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(app, "instead of _foo_v4", "instead of _foo_v6");
    utils.Err.strCmp("lib uses v5\n", coordinator(root).main(root, stLib));
    edit(app, "map foo as _foo_v5 in _lib instead of _foo_v6;\n", "");
    utils.Err.strCmp("lib uses v6\n", coordinator(root).main(root, stLib));
  }
  static String describeLib(String libMaps){ return "_lib/_rank_driver.fear\niii\nuse base.Str as Str;\n"+libMaps+"use foo.Foo as Foo;\nLib:{ .describe(f: Foo): Str -> f.version }\njjj\n"; }
  static final String describeApp= "_app/_rank_app.fear\niii\nuse base.Main as Main;\nmap foo as _foo_v5 in _app;\nmap foo as _foo_v5 in _lib instead of _foo_v4;\nHello:Main{s->base.Debug#(lib.Lib.describe(foo.Foo))}\n";
  @Test void aNewPinOfTheLibraryBreaksTheApplicationUntilItsInsteadOfFollows(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("v5\n", mapsRun(tmp, foos+describeLib("map foo as _foo_v4 in _lib;\n")+describeApp));
    edit(root.resolve("_lib", "_rank_driver.fear"), "_foo_v4", "_foo_v3");
    utils.Err.strCmp(insteadOfError("map foo as _foo_v5 in _lib instead of _foo_v4", "map foo as _foo_v3 in _lib", "map foo as _foo_v5 in _lib instead of _foo_v3"),
      assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(root.resolve("_app", "_rank_app.fear"), "instead of _foo_v4", "instead of _foo_v3");
    utils.Err.strCmp("v5\n", coordinator(root).main(root, stLib));
  }
  @Test void droppingTheOverrideMakesTheLibraryRejectTheFooOfTheApplication(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("v5\n", mapsRun(tmp, foos+describeLib("map foo as _foo_v4 in _lib;\n")+describeApp));
    edit(root.resolve("_app", "_rank_app.fear"), "map foo as _foo_v5 in _lib instead of _foo_v4;\n", "");
    var msg= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage();
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear
[###]
Source code inside folders named "_app" uses package name "foo"
to refer to the code inside folders named "_foo_v5",
because of "map foo as _foo_v5 in _app", written in fear:/_app/_rank_app.fear.
[###]""", msg);
  }
  @Test void useOfAnOwnTypeInARankFile(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear

002| use app.Helper as H;
   |     ^^^^^^^^^^

While inspecting package header
"use" directive refers to type "Helper" declared inside folders named "_app".
A "use" directive can only refer to types declared in other folders.
Source code inside folders named "_app" uses the simple names of its own types.
Error 7 WellFormedness
""", mapsError(tmp, """
_app/_rank_app.fear
iii
use base.Main as Main;
use app.Helper as H;
Helper:{}
Hello:Main{s->base.Debug#(`hi`)}
"""));
  }
  @Test void useOfAHigherRankPackageThroughAMapName(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

002| use app.Hello as H;
   |     ^^^^^^^^^

While inspecting package header
"use" directive refers to the code inside folders named "_app",
which has a higher rank than the code inside folders named "_lib".
Folders named "_lib" have rank "driver999" ("_rank_driver.fear")
and folders named "_app" have rank "app999" ("_rank_app.fear").
Source code can only refer to code of a lower rank.
Error 7 WellFormedness
""", mapsError(tmp, foos+"""
_lib/_rank_driver.fear
iii
map foo as _foo_v4 in _lib;
use app.Hello as H;
Lib:{}
jjj
"""+fooApp("")));
  }
  @Test void aMapToAMissingVersionListsTheExistingFolders(@TempDir Path tmp){
    utils.Err.strCmp("""
The map refers to the code inside folders named "_foo_v7", but no folder is named "_foo_v7":
- "map foo as _foo_v7 in _lib instead of _foo_v4;"; written in fear:/_app/_rank_app.fear
Existing folders:
- "_app"
- "_base"
- "_foo_v3"
- "_foo_v4"
- "_foo_v5"
- "_foo_v6"
- "_lib"
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v7 in _lib instead of _foo_v4;\n")));
  }
  @Test void aMapInAMissingFolderNamesTheExistingFolders(@TempDir Path tmp){
    utils.Err.strCmp("""
The map applies to source code inside folders named "_libb", but no folder is named "_libb":
- "map foo as _foo_v5 in _libb;"; written in fear:/_app/_rank_app.fear
Did you mean "_lib" ?
Existing folders:
- "_app"
- "_foo_v3"
- "_foo_v4"
- "_foo_v5"
- "_foo_v6"
- "_lib"
Error 7 WellFormedness
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooApp("map foo as _foo_v5 in _libb;\n")));
  }
  @Test void anErrorInsideAMethodBodyOfAPinnedLibraryNamesThePinAndTheAlias(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

004| Lib:{ .foo(f: Foo): Str -> f.legacy }
   |       ---------------------~^^^^^^^

While inspecting method "Lib.foo(_)" (line 4)
This call to method ".legacy" cannot typecheck.
Method ".legacy" is not declared on type "Foo".

Available methods on type "Foo":
-       .version: Str

Name "Foo" stands for "foo.Foo" because of "use foo.Foo as Foo".
Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v4",
because of "map foo as _foo_v4 in _lib", written in fear:/_lib/_rank_driver.fear.
Error 8 TypeError
""", mapsError(tmp, foos+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
use foo.Foo as Foo;
Lib:{ .foo(f: Foo): Str -> f.legacy }
jjj
"""+fooApp("")));
  }
  static final String fooV7= """
_foo_v7/_rank_core700.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v7"; .legacy: Str -> "legacy" }
Legacy:{}
jjj
""";
  static final String fooNote= "Source code inside folders named \"_lib\" uses package name \"foo\"\nto refer to the code inside folders named \"_foo_v5\",\nbecause of \"map foo as _foo_v5 in _lib instead of _foo_v7\", written in fear:/_app/_rank_app.fear.";
  @Test void aMethodErrorInALibraryWithItsOwnPinAndAnOverrideCitesTheApplication(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

004| Lib:{ .foo: Str -> Foo.legacy }
[###]
While inspecting method "Lib.foo" (line 4)
This call to method ".legacy" cannot typecheck.
Method ".legacy" is not declared on type "Foo".

Available methods on type "Foo":
-       .version: Str

Name "Foo" stands for "foo.Foo" because of "use foo.Foo as Foo".
"""+fooNote+"""

Error 8 TypeError
""", mapsError(tmp, foos+fooV7+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v7 in _lib;
use foo.Foo as Foo;
Lib:{ .foo: Str -> Foo.legacy }
jjj
"""+fooApp("map foo as _foo_v5 in _lib instead of _foo_v7;\n")));
  }
  @Test void anUndeclaredTypeInALibraryWithItsOwnPinAndAnOverrideCitesTheApplication(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

004| Lib:{ .foo: Str -> Foo.version; .old(l: foo.Legacy): Str -> "old" }
[###]
While inspecting a type name
Type "Legacy" is not declared in package "foo".
In scope: "Foo".
[###]
Name "Foo" stands for "foo.Foo" because of "use foo.Foo as Foo".
"""+fooNote+"""

Error 7 WellFormedness
""", mapsError(tmp, foos+fooV7+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v7 in _lib;
use foo.Foo as Foo;
Lib:{ .foo: Str -> Foo.version; .old(l: foo.Legacy): Str -> "old" }
jjj
"""+fooApp("map foo as _foo_v5 in _lib instead of _foo_v7;\n")));
  }
  static String httpProject(String appMaps){ return Stream.of("1", "2").map(v -> """
_http_vV/_rank_coreV00.fear
iii
use base.Str as Str;
Request:{ .path: Str }
Response:{ .body: Str }
Handler:{ #(r: Request): Response }
Server:{ .serve(h: Handler, path: Str): Str -> "[httpV] "+(h#(Request{ .path -> path }).body) }
jjj
""".replace("V", v)).collect(Collectors.joining())+"""
_blog/_rank_framework100.fear
iii
use base.Str as Str;
map http as _http_v1 in _blog;
use http.Handler as Handler;
use http.Response as Response;
Blog:{ .home: Str -> http.Server.serve(Handler{ r -> Response{ .body -> "blog at "+(r.path) } }, "/blog") }
jjj
_shop/_rank_framework200.fear
iii
use base.Str as Str;
map http as _http_v2 in _shop;
use http.Server as Web;
Shop:{
  .home: Str -> Web.serve(http.Handler{ r -> http.Response{ .body -> "shop at "+(r.path) } }, "/shop");
  .handle(r: http.Request): Str -> "shop handles "+(r.path);
  }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map web as _http_v2 in _app;
"""+appMaps+"""
Hello:Main{s->base.Debug#((blog.Blog.home)+", "+(shop.Shop.home)+", "+(shop.Shop.handle(web.Request{ .path -> "/cart" })))}
"""; }
  @Test void twoFrameworksOnTwoVersionsOfAWebLibraryRunTogether(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[http1] blog at /blog, [http2] shop at /shop, shop handles /cart\n", mapsRun(tmp, httpProject("")));
  }
  @Test void anApplicationUpgradesTheWebLibraryOfOneFramework(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[http2] blog at /blog, [http2] shop at /shop, shop handles /cart\n", mapsRun(tmp, httpProject("map http as _http_v2 in _blog instead of _http_v1;\n")));
  }
  @Test void anApplicationPassingARequestOfTheOtherVersionNamesBothMaps(@TempDir Path tmp){
    var msg= mapsError(tmp, httpProject("").replace("map web as _http_v2 in _app;", "map web as _http_v1 in _app;"));
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear
[###]
Source code inside folders named "_app" uses package name "web"
to refer to the code inside folders named "_http_v1",
because of "map web as _http_v1 in _app", written in fear:/_app/_rank_app.fear.
[###]""", msg);
  }
  static String jsonLogProject(String appMaps){ return Stream.of("1(:)", "2[:]", "3-:-").map(v -> """
_json_vV/_rank_coreV00.fear
iii
use base.Str as Str;
Json:{ .render(s: Str): Str -> "jVO"+s+"C" }
jjj
_log_vV/_rank_coreV50.fear
iii
use base.Str as Str;
Log:{ .line(s: Str): Str -> "[logV] "+s }
jjj
""".replace("V", v.substring(0, 1)).replace("O", v.substring(1, 2)).replace("C", v.substring(3, 4))).collect(Collectors.joining())+"""
_api/_rank_driver.fear
iii
use base.Str as Str;
map json as _json_v1 in _api;
map log as _log_v2 in _api;
Api:{ .get: Str -> log.Log.line(json.Json.render("api")) }
jjj
_store/_rank_worker.fear
iii
use base.Str as Str;
map json as _json_v2 in _store;
map oldjson as _json_v1 in _store;
map log as _log_v1 in _store;
Store:{ .save: Str -> (log.Log.line(json.Json.render("store")))+" "+(oldjson.Json.render("legacy"))+" "+(api.Api.get) }
jjj
_web/_rank_framework.fear
iii
use base.Str as Str;
map json as _json_v3 in _web;
map logger as _log_v3 in _web;
use logger.Log as Log;
Web:{ .page: Str -> Log.line((json.Json.render("web"))+" "+(store.Store.save)) }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map j as _json_v2 in _app;
"""+appMaps+"""
Hello:Main{s->base.Debug#((web.Web.page)+" | "+(j.Json.render("app")))}
"""; }
  @Test void twoLibrariesInThreeVersionsEachThroughThreeLayers(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[log3] j3-web- [log1] j2[store] j1(legacy) [log2] j1(api) | j2[app]\n", mapsRun(tmp, jsonLogProject("")));
  }
  @Test void theApplicationUpgradesOneLibraryInOneLayerAndTheOtherLibraryInAnotherLayer(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[log3] j3-web- [log1] j3-store- j1(legacy) [log3] j1(api) | j2[app]\n", mapsRun(tmp, jsonLogProject("""
map log as _log_v3 in _api instead of _log_v2;
map json as _json_v3 in _store instead of _json_v2;
""")));
  }
  @Test void theApplicationSwapsTheTwoNamesALayerGivesToTwoVersions(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[log3] j3-web- [log1] j1(store) j2[legacy] [log2] j1(api) | j2[app]\n", mapsRun(tmp, jsonLogProject("""
map json as _json_v1 in _store instead of _json_v2;
map oldjson as _json_v2 in _store instead of _json_v1;
""")));
  }
  static String httpTwoNames(String shopExtra, String blogExtra){ return Stream.of("1", "2").map(v -> """
_http_vV/_rank_coreV00.fear
iii
use base.Str as Str;
Request:{ .path: Str }
Response:{ .body: Str }
Handler:{ #(r: Request): Response }
Server:{ .serve(h: Handler, path: Str): Str -> "[httpV] "+(h#(Request{ .path -> path }).body) }
jjj
""".replace("V", v)).collect(Collectors.joining())+"""
_shop/_rank_framework100.fear
iii
use base.Str as Str;
map web as _http_v2 in _shop;
Shop:{
  .home: Str -> web.Server.serve(web.Handler{ r -> web.Response{ .body -> "shop at "+(r.path) } }, "/shop");
"""+shopExtra+"""
  }
jjj
_blog/_rank_framework200.fear
iii
use base.Str as Str;
map http as _http_v2 in _blog;
Blog:{
  .home: Str -> http.Server.serve(http.Handler{ r -> http.Response{ .body -> "blog at "+(r.path) } }, "/blog");
"""+blogExtra+"""
  }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#((blog.Blog.home)+", "+(shop.Shop.home))}
"""; }
  static final String shopWebNote= "Source code inside folders named \"_shop\" uses package name \"web\"\nto refer to the code inside folders named \"_http_v2\",\nbecause of \"map web as _http_v2 in _shop\", written in fear:/_shop/_rank_framework100.fear.";
  static final String blogHttpNote= "Source code inside folders named \"_blog\" uses package name \"http\"\nto refer to the code inside folders named \"_http_v2\",\nbecause of \"map http as _http_v2 in _blog\", written in fear:/_blog/_rank_framework200.fear.";
  @Test void twoPackagesReachTheSameVersionThroughDifferentNames(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("[http2] blog at /blog, [http2] shop at /shop\n", mapsRun(tmp, httpTwoNames("", "")));
  }
  @Test void aTypeErrorInsideTheShopUsesTheNameOfTheShop(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_shop/_rank_framework100.fear

005|   .bad(r: web.Request): web.Response -> r;
[###]"web.Request"[###]"web.Response"[###]
"""+shopWebNote+"""
[###]Error 8 TypeError
""", mapsError(tmp, httpTwoNames("  .bad(r: web.Request): web.Response -> r;\n", "")));
  }
  @Test void aTypeErrorInsideTheBlogUsesTheNameOfTheBlog(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_blog/_rank_framework200.fear

005|   .bad(r: http.Request): http.Response -> r;
[###]"http.Request"[###]"http.Response"[###]
"""+blogHttpNote+"""
[###]Error 8 TypeError
""", mapsError(tmp, httpTwoNames("", "  .bad(r: http.Request): http.Response -> r;\n")));
  }
  @Test void aHiddenVersionInsideTheShopSuggestsTheNameOfTheShop(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_shop/_rank_framework100.fear

005|   .old(r: http_v2.Request): Str -> r.path;
   |           ^^^^^^^^^^^^^^^

While inspecting a type name
Source code inside folders named "_shop" cannot use package name "http_v2".
Did you mean "web" ?
Visible package names:
- "base"
- "http_v1"
- "web"
"""+shopWebNote+"""

Error 7 WellFormedness
""", mapsError(tmp, httpTwoNames("  .old(r: http_v2.Request): Str -> r.path;\n", "")));
  }
  @Test void aHiddenVersionInsideTheBlogSuggestsTheNameOfTheBlog(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_blog/_rank_framework200.fear

005|   .old(r: http_v2.Request): Str -> r.path;
   |           ^^^^^^^^^^^^^^^

While inspecting a type name
Source code inside folders named "_blog" cannot use package name "http_v2".
Did you mean "http" ?
Visible package names:
- "base"
- "http"
- "http_v1"
- "shop"
"""+blogHttpNote+"""

Error 7 WellFormedness
""", mapsError(tmp, httpTwoNames("", "  .old(r: http_v2.Request): Str -> r.path;\n")));
  }
  @Test void aZippedVersionIsReachedThroughAMap(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("lib uses v9\n", mapsRun(tmp, """
_foo_v9.zip/_rank_core100.fear
iii
use base.Str as Str;
Foo:{ .version: Str -> "v9" }
jjj
"""+fooLib("map foo as _foo_v9 in _lib;\n")+fooApp("")));
  }
  @Test void aPackageRenamingBaseReadsItsAutoloadedAsset(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("REAL NOTE\n", mapsRun(tmp, """
_app/_rank_app.fear
iii
map bb as _base in _app;
App: bb.Main{s->bb.Debug#(Note.readStr(s.assetRead, bb.StrCleaners.utf8))}
jjj
_app/note.txt
iii
REAL NOTE
"""));
  }
  @Test void aPackageWithAliasesForBaseTypesReadsItsAutoloadedAssets(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_app/_rank_app.fear
iii
use base.Main as Main;
use base.Str as Str;
use base.TxtFile as TxtFile;
use base.ImageFile as ImageFile;
App: Main{s->base.Debug#(Note.readStr(s.assetRead, base.StrCleaners.utf8))}
Picture: {.f:ImageFile -> IconsLogo; .t:TxtFile -> Note; .s:Str -> IconsLogo.path}
jjj
_app/note.txt
iii
REAL NOTE
""");
    Fs.ensureDir(root.resolve("_app", "icons"));
    Fs.write(root.resolve("_app", "icons", "logo.png"), onePixelPng());
    utils.Err.strCmp("REAL NOTE\n", coordinator(root).main(root, stLib));
  }
  @Test void aPackageRenamingBaseWithAnImageAssetCompiles(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_app/_rank_app.fear
iii
map bb as _base in _app;
use bb.Str as Str;
App: bb.Main{s->bb.Debug#(IconsLogo.originalFileName)}
""");
    Fs.ensureDir(root.resolve("_app", "icons"));
    Fs.write(root.resolve("_app", "icons", "logo.png"), onePixelPng());
    utils.Err.strCmp("logo.png\n", coordinator(root).main(root, stLib));
  }
  @Test void aLowerRankPackageRenamingBaseHasAnAutoloadedAsset(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("greeting.txt\n", mapsRun(tmp, """
_lib/_rank_core.fear
iii
map bb as _base in _lib;
Lib:{ .name: bb.Str -> Greeting.originalFileName }
jjj
_lib/greeting.txt
iii
hello
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
Hello:Main{s->base.Debug#(lib.Lib.name)}
"""));
  }
  @Test void docExamplesInAPackageRenamingBase(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
map bb as _base in _p;
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 2}
  .inc(n: bb.Nat): bb.Nat -> n + 1;
  }
App:bb.Main{s->bb.Debug#("hi")}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void docExamplesInAPackageWithAliasesForTest(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
use base.Test as Test;
use base.UnitTests as UnitTests;
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 3}
  .inc(n: Nat): Nat -> n + 1;
  }
App:Main{s->base.Debug#("hi")}
""");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 7 in file: _p/_rank_app.fear
[###]
hi
""", main(root, List.of()));
  }
  @Test void aDestructuringParameterInAPackageRenamingBase(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("xy\n", mapsRun(tmp, """
_app/_rank_app.fear
iii
map bb as _base in _app;
use bb.Destruct as D;
P:{ .x:bb.Str -> "x"; .y:bb.Str -> "y" }
Q:{ .m({.x, .y}:P):bb.Str -> x+y }
App:bb.Main{s->bb.Debug#(Q.m(P))}
"""));
  }
  @Test void theMainsOfAnUncompiledProjectWithAHeaderErrorAreUnknown(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_app/_rank_app.fear
iii
map bb as _base in _app;
use base.Str as Str;
App:bb.Main{s->bb.Debug#("hi")}
""");
    assertFalse(compiled(root));
    var ex= assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib));
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear

002| use base.Str as Str;
   |     ^^^^^^^^

While inspecting package header
Source code inside folders named "_app" cannot use package name "base".
Did you mean "bb" ?
Visible package names: "bb".
Source code inside folders named "_app" uses package name "bb"
to refer to the code inside folders named "_base",
because of "map bb as _base in _app", written in fear:/_app/_rank_app.fear.
Error 7 WellFormedness
""", ex.getMessage());
  }
  @Test void movingAPinFromTheLibraryToTheApplicationKeepsTheVersionAndTheNoteCitesTheApplication(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v4\n", mapsRun(tmp, foos+fooLib("map foo as _foo_v4 in _lib;\n")+fooApp("")));
    edit(root.resolve("_lib", "_rank_driver.fear"), "map foo as _foo_v4 in _lib;\n", "");
    edit(root.resolve("_app", "_rank_app.fear"), "use base.Main as Main;\n", "use base.Main as Main;\nmap foo as _foo_v4 in _lib;\n");
    utils.Err.strCmp("lib uses v4\n", coordinator(root).main(root, stLib));
    edit(root.resolve("_lib", "_rank_driver.fear"), "foo.Foo.version", "foo.Foo.legacy");
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear
[###]
Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v4",
because of "map foo as _foo_v4 in _lib", written in fear:/_app/_rank_app.fear.
[###]""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
  }
  @Test void movingAnOverrideFromAMiddleLayerToTheApplicationKeepsTheVersionAndTheNoteCitesTheApplication(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v7\n", mapsRun(tmp, foos+fooV7
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("mid", "worker", "map foo as _foo_v7 in _lib instead of _foo_v4;\n")
      +fooApp("")));
    edit(root.resolve("_mid", "_rank_worker.fear"), "map foo as _foo_v7 in _lib instead of _foo_v4;\n", "");
    edit(root.resolve("_app", "_rank_app.fear"), "use base.Main as Main;\n", "use base.Main as Main;\nmap foo as _foo_v7 in _lib instead of _foo_v4;\n");
    utils.Err.strCmp("lib uses v7\n", coordinator(root).main(root, stLib));
    edit(root.resolve("_lib", "_rank_driver.fear"), "foo.Foo.version", "foo.Foo.missing");
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear
[###]
Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v7",
because of "map foo as _foo_v7 in _lib instead of _foo_v4", written in fear:/_app/_rank_app.fear.
[###]""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
  }
  @Test void reorderingTheInsteadOfListKeepsTheOutputAndAWrongListIsAnErrorUntilFixed(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    var app= root.resolve("_app", "_rank_app.fear");
    utils.Err.strCmp("lib uses v6\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("mid", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooApp("map foo as _foo_v6 in _lib instead of _foo_v4, _foo_v5;\n")));
    edit(app, "instead of _foo_v4, _foo_v5", "instead of _foo_v5, _foo_v4");
    utils.Err.strCmp("lib uses v6\n", coordinator(root).main(root, stLib));
    edit(app, "instead of _foo_v5, _foo_v4", "instead of _foo_v5");
    utils.Err.strCmp("""
The "instead of" list of a map must name exactly
the folders chosen by the maps of lower rank that the map overrides:
- "map foo as _foo_v6 in _lib instead of _foo_v5;"; written in fear:/_app/_rank_app.fear
These maps of lower rank choose other folders:
- "map foo as _foo_v4 in _lib;"; written in fear:/_lib/_rank_driver.fear
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_mid/_rank_worker.fear
Expected: "map foo as _foo_v6 in _lib instead of _foo_v4, _foo_v5;".
Error 7 WellFormedness
""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(app, "instead of _foo_v5", "instead of _foo_v4, _foo_v5");
    utils.Err.strCmp("lib uses v6\n", coordinator(root).main(root, stLib));
  }
  @Test void removingAMapOfTheApplicationMakesItsPackageNameUnknown(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("v5\n", mapsRun(tmp, foos+"""
_app/_rank_app.fear
iii
use base.Main as Main;
map f as _foo_v5 in _app;
Hello:Main{s->base.Debug#(f.Foo.version)}
"""));
    edit(root.resolve("_app", "_rank_app.fear"), "map f as _foo_v5 in _app;\n", "");
    utils.Err.strCmp("""
In file: fear:/_app/_rank_app.fear
[###]
Source code inside folders named "_app" cannot use package name "f".
[###]""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
  }
  @Test void aNewVersionFolderIsUsedOnceAMapChoosesIt(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v4\n", mapsRun(tmp, foos+fooLib("map foo as _foo_v4 in _lib;\n")+fooApp("")));
    Fs.ensureDir(root.resolve("_foo_v7"));
    Fs.writeUtf8(root.resolve("_foo_v7", "_rank_core700.fear"), "use base.Str as Str;\nFoo:{ .version: Str -> \"v7\" }\n");
    utils.Err.strCmp("lib uses v4\n", coordinator(root).main(root, stLib));
    edit(root.resolve("_app", "_rank_app.fear"), "use base.Main as Main;\n", "use base.Main as Main;\nmap foo as _foo_v7 in _lib instead of _foo_v4;\n");
    utils.Err.strCmp("lib uses v7\n", coordinator(root).main(root, stLib));
  }
  @Test void aMapOfTheSameRankAddedOnARebuildConflictsUntilAHigherRankMapDecides(@TempDir Path tmp) throws IOException, InterruptedException{
    var root= tmp.resolve("root");
    utils.Err.strCmp("lib uses v5\n", mapsRun(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\n")
      +fooUser("w1", "worker", "map foo as _foo_v5 in _lib instead of _foo_v4;\n")
      +fooUser("w2", "worker", "")
      +fooApp("")));
    edit(root.resolve("_w2", "_rank_worker.fear"), "Userw2", "map foo as _foo_v6 in _lib instead of _foo_v4;\nUserw2");
    utils.Err.strCmp("""
Maps of the same rank give package name "foo" different folders,
for source code inside folders named "_lib":
- "map foo as _foo_v5 in _lib instead of _foo_v4;"; written in fear:/_w1/_rank_worker.fear
- "map foo as _foo_v6 in _lib instead of _foo_v4;"; written in fear:/_w2/_rank_worker.fear

How maps work:
- A rank file can have lines like "map name as _folder in _target;".
- With no map, package name "x" refers to the code inside folders named "_x".
- A map in a rank file of higher rank overrides the maps of lower rank,
  and lists their folders with "instead of".

How to fix it:
- Decide which folder package name "foo" refers to,
  for source code inside folders named "_lib".
- Add one map in a rank file of higher rank
  (typically the rank file of your application),
  with "instead of" listing every folder chosen by the maps of lower rank.
Error 7 WellFormedness
""", assertThrows(RuntimeException.class, () -> coordinator(root).main(root, stLib)).getMessage());
    edit(root.resolve("_app", "_rank_app.fear"), "use base.Main as Main;\n", "use base.Main as Main;\nmap foo as _foo_v6 in _lib instead of _foo_v4, _foo_v5;\n");
    utils.Err.strCmp("lib uses v6\n", coordinator(root).main(root, stLib));
  }
  @Test void useOfATypeMissingFromThePinnedVersion(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

002| use foo.Legacy as Legacy;
   |     ^^^^^^^^^^

While inspecting package header
"use" directive refers to type "Legacy", which is not declared in package "foo".

Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v4",
because of "map foo as _foo_v4 in _lib", written in fear:/_lib/_rank_driver.fear.
Error 7 WellFormedness
""", mapsError(tmp, foos+fooV7+"""
_lib/_rank_driver.fear
iii
map foo as _foo_v4 in _lib;
use foo.Legacy as Legacy;
Lib:{}
jjj
"""+fooApp("")));
  }
  @Test void useOfASimpleNameInARankFileWithAMap(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

002| use Foo as Foo;
   |     ^^^

While inspecting package header
"use" directive refers to "Foo", which is not a full type name.
A "use" directive refers to a type of another package by its full type name.
Did you mean one of the following?
- "use foo.Foo as Foo;"
- "use foo_v3.Foo as Foo;"
- "use foo_v5.Foo as Foo;"
- "use foo_v6.Foo as Foo;"
Error 7 WellFormedness
""", mapsError(tmp, foos+"""
_lib/_rank_driver.fear
iii
map foo as _foo_v4 in _lib;
use Foo as Foo;
Lib:{}
jjj
"""+fooApp("")));
  }
  @Test void aSimpleNameOfAPinnedVersionSuggestsTheFullTypeName(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

003| Lib:{ .foo: Str -> Foo.version }
   |                    ^^^

While inspecting a type name
Type "Foo" is not declared in package "lib" and is not made visible via "use".
In scope:
- "Lib"
- "Str"
Did you mean one of the following?
- "foo.Foo"
- "foo_v3.Foo"
- "foo_v5.Foo"
- "foo_v6.Foo"
Add a "use" or write the full type name.

Source code inside folders named "_lib" uses package name "foo"
to refer to the code inside folders named "_foo_v4",
because of "map foo as _foo_v4 in _lib", written in fear:/_lib/_rank_driver.fear.
Error 7 WellFormedness
""", mapsError(tmp, foos+"""
_lib/_rank_driver.fear
iii
use base.Str as Str;
map foo as _foo_v4 in _lib;
Lib:{ .foo: Str -> Foo.version }
jjj
"""+fooApp("")));
  }
  @Test void aRepeatedMapInARankFileIsAnError(@TempDir Path tmp){
    utils.Err.strCmp("""
In file: fear:/_lib/_rank_driver.fear

001| use base.Str as Str;
002| map foo as _foo_v4 in _lib;
003| map foo as _foo_v5 in _lib;
   | ----------------------^^^^

While inspecting header element > file header > full file
There is already a map of package name "foo" for source code inside folders named "_lib".
Error 2 UnexpectedToken
""", mapsError(tmp, foos
      +fooLib("map foo as _foo_v4 in _lib;\nmap foo as _foo_v5 in _lib;\n")
      +fooApp("")));
  }
  @Test void docExamplesAndAnAssetInAPackageDeclaringItsOwnTestAndStr(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
use base.Main as Main;
use base.Nat as Nat;
Test:{}
Str:{}
UnitTests:{}
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 3}
  .inc(n: Nat): Nat -> n + 1;
  }
App:Main{s->base.Debug#(Note.originalFileName)}
jjj
_p/note.txt
iii
REAL NOTE
""");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 8 in file: _p/_rank_app.fear
[###]
note.txt
""", main(root, List.of()));
  }
  @Test void docExamplesAndAnAssetInAPackageRenamingBaseWithAnAliasForTest(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app.fear
iii
map bb as _base in _p;
use bb.Test as T;
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 3}
  .inc(n: bb.Nat): bb.Nat -> n + 1;
  }
App:bb.Main{s->bb.Debug#(Note.originalFileName)}
jjj
_p/note.txt
iii
REAL NOTE
""");
    utils.Err.strCmp("""
Test failure _Calc_Examples at line: 5 in file: _p/_rank_app.fear
[###]
note.txt
""", main(root, List.of()));
  }
  @Test void aPackageNamedAsWithDocExamplesReachedThroughAMapNamedIn(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_as/_rank_core.fear
iii
use base.Nat as Nat;
Calc:{
  ///Adds one.
  //> .check{Calc.inc(1) .assertEq 3}
  .inc(n: Nat): Nat -> n + 1;
  }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map in as _as in _app;
App:Main{s->base.Debug#(in.Calc.inc(1).str)}
""");
    utils.Err.strCmp("2\n", main(root, List.of()));
  }
  @Test void aPackageNamedLikeAJavaKeywordReachedThroughAMap(@TempDir Path tmp) throws InterruptedException{
    utils.Err.strCmp("new\n", mapsRun(tmp, """
_new/_rank_core.fear
iii
use base.Str as Str;
Class:{ .name: Str -> "new" }
jjj
_app/_rank_app.fear
iii
use base.Main as Main;
map int as _new in _app;
Hello:Main{s->base.Debug#(int.Class.name)}
"""));
  }
  @Test void twoTypeNamesDifferingOnlyByCaseMustStillBuildOnASecondRun(@TempDir Path tmp) throws InterruptedException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_col/_rank_app.fear
iii
use base.Main as Main;
use base.Void as Void;
Foo:{ .foo:Void->{} }
FOo:{ .fOo:Void->{} }
Hello:Main{s->base.Debug#("hi")}
""");
    var c= coordinator(root);
    c.main(root, stLib);
    c.main(root, stLib);
  }
  // --- CapDownload -------------------------------------------------
  // Each test starts a local HttpServer (no external network needed) and
  // materializes a fresh Fearless project whose source references its port.
  static HttpServer startServer(HttpHandler handler) throws IOException{
    var server= HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", handler);
    server.start();
    return server;
  }
  static String url(HttpServer server, String path){ return "http://127.0.0.1:"+server.getAddress().getPort()+path; }
  static void reply(HttpExchange ex, int status, byte[] body) throws IOException{
    ex.sendResponseHeaders(status, body.length);
    ex.getResponseBody().write(body);
    ex.close();
  }
  static void replyChunked(HttpExchange ex, byte[] body) throws IOException{
    ex.sendResponseHeaders(200, 0);
    ex.getResponseBody().write(body);
    ex.close();
  }
  static void redirect(HttpExchange ex, String location) throws IOException{
    ex.getResponseHeaders().add("Location", location);
    ex.sendResponseHeaders(302, -1);
    ex.close();
  }
  static byte[] onePixelPng() throws IOException{
    var img= new BufferedImage(3, 5, BufferedImage.TYPE_INT_ARGB);
    var bout= new ByteArrayOutputStream();
    ImageIO.write(img, "png", bout);
    return bout.toByteArray();
  }
  @Test void testDownloads(@TempDir Path tmp) throws IOException{
    var png= onePixelPng();
    var accent= ("caf"+new String(Character.toChars(0xE9))).getBytes(UTF_8);
    var server= startServer(ex -> {
      switch (ex.getRequestURI().getPath()){
        case "/ok" -> reply(ex, 200, "hello download".getBytes(UTF_8));
        case "/bytes" -> reply(ex, 200, new byte[]{65, 66, 67});
        case "/big" -> reply(ex, 200, "0123456789".getBytes(UTF_8));
        case "/chunked" -> replyChunked(ex, "0123456789".getBytes(UTF_8));
        case "/start" -> redirect(ex, "/next");
        case "/next" -> redirect(ex, "/final");
        case "/final" -> reply(ex, 200, "landed".getBytes(UTF_8));
        case "/loop" -> redirect(ex, "/loop");
        case "/file" -> redirect(ex, "file:///etc/passwd");
        case "/back" -> redirect(ex, "/missing");
        case "/space" -> redirect(ex, "/a b");
        case "/accentLocation" -> redirect(ex, "/caf"+new String(Character.toChars(0xE9)));
        case "/toAccent" -> redirect(ex, "/caf%C3%A9");
        case "/twoLocations" -> { ex.getResponseHeaders().add("Location", "/ok"); redirect(ex, "/final"); }
        case "/noLocation" -> { ex.sendResponseHeaders(302, -1); ex.close(); }
        case "/agent" -> reply(ex, 200, ex.getRequestHeaders().getFirst("User-Agent").getBytes(UTF_8));
        case "/accent" -> reply(ex, 200, accent);
        case "/img.png" -> reply(ex, 200, png);
        default -> reply(ex, 404, "nope".getBytes(UTF_8));
      }
    });
    try{
      var pub= tmp.resolve("pub");
      Fs.writeUtf8(pub.resolve("data.fearless"), "");
      Fs.writeUtf8(pub.resolve("base.txt"), url(server, ""));
      unitTestsOk("testDownloads", freshIntegrationRoot("testDownloads"), List.of("-DfearlessData.dl.Pub="+PathClassLoader.argOf(pub), lock("dl.Pub", pub)));
    }
    finally{ server.stop(0); }
  }
  static void answerLeaks(ServerSocket server){
    while (true){
      try (var s= server.accept()){
        var in= new BufferedReader(new InputStreamReader(s.getInputStream(), UTF_8));
        var path= in.readLine().split(" ")[1];
        while (!in.readLine().isEmpty()){}
        s.getOutputStream().write(switch (path){
          case "/bad" -> "hello\r\n\r\n".getBytes(UTF_8);
          case "/cut" -> "HTTP/1.1 200 OK\r\nContent-Length: 10\r\n\r\nabc".getBytes(UTF_8);
          default -> "HTTP/1.1 200 OK\r\nContent-Length: abc\r\nConnection: close\r\n\r\nhello".getBytes(UTF_8);
        });
      }
      catch (IOException e){ return; }
    }
  }
  @Test void testJavaLeaks(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("testJavaLeaks");
    Fs.copyTree(freshIntegrationRoot("testJavaLeaks"), root);
    Fs.writeUtf8(root.resolve(".out", "logs", "_leak"), "not a folder");
    int refused; try (var free= new ServerSocket(0)){ refused= free.getLocalPort(); }
    var bytes= new byte[4000];
    new Random(1).nextBytes(bytes);
    var cut= new ByteArrayOutputStream();
    try (var z= new ZipOutputStream(cut)){ z.putNextEntry(new ZipEntry("one.txt")); z.write(bytes); z.closeEntry(); }
    var latin= new ByteArrayOutputStream();
    try (var z= new ZipOutputStream(latin, ISO_8859_1)){ z.putNextEntry(new ZipEntry("caf"+(char)0xE9+".txt")); z.write(bytes); z.closeEntry(); }
    var zips= tmp.resolve("zips");
    Fs.writeUtf8(zips.resolve("data.fearless"), "");
    Fs.write(zips.resolve("bad.zip"), "not a zip".getBytes(UTF_8));
    Fs.write(zips.resolve("cut.zip"), Arrays.copyOf(cut.toByteArray(), 2000));
    Fs.write(zips.resolve("latin.zip"), latin.toByteArray());
    try (var server= new ServerSocket(0, 8, InetAddress.getLoopbackAddress())){
      Thread.startVirtualThread(() -> answerLeaks(server));
      var pub= tmp.resolve("pub");
      Fs.writeUtf8(pub.resolve("data.fearless"), "");
      Fs.writeUtf8(pub.resolve("base.txt"), "http://127.0.0.1:"+server.getLocalPort());
      Fs.writeUtf8(pub.resolve("refused.txt"), "http://127.0.0.1:"+refused);
      unitTestsOk("testJavaLeaks", root, List.of(
        "-DfearlessData.leak.Pub="+PathClassLoader.argOf(pub), lock("leak.Pub", pub),
        "-DfearlessData.leak.Zips="+PathClassLoader.argOf(zips), lock("leak.Zips", zips),
        messageProgram(tmp.resolve("missing_message"))));
    }
  }
  static Path helloProject(Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
""");
    return root;
  }
  static Path out(Path root, String file){ return root.resolve(Coordinator.outDir).resolve(file); }
  static Optional<UserError> compileWith(Coordinator c, Path root){
    try{ c.compile(root, stLib, "code"); return Optional.empty(); }
    catch (UserError e){ return Optional.of(e); }
  }
  static MainsInfo.Main onlyMain(MainsInfo info){ return OneOr.of("one main", info.mains().values().stream()); }
  @Test void aLiteralCapturingNoBindingIsCompiledToOneObject(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
use base.F as F;
use base.Str as Str;
A:Main{s->base.Debug#(B.k(`hi`)#(B.same#(B.c.n)))}
B:{ .same: F[Str,Str] -> {x -> x}; .k(y: Str): F[Str,Str] -> {x -> y}; .c: C -> {.n -> `c`}; }
C:{ mut .m: Str; .n: Str; }
""");
    assertEquals(Optional.empty(), compileWith(coordinator(root), root));
    var singletons= Fs.of(() -> { try (var z= new java.util.zip.ZipFile(out(root, "_p.jar").toFile())){
      return z.stream().map(e -> e.getName()).filter(n -> n.endsWith("$_Instance.class")).sorted().toList();
    }});
    assertEquals(List.of("_p/A$3$0$_Instance.class", "_p/B$3$0$$$imm$c$0$$$_CB$7$0$_Instance.class", "_p/B$3$0$$$imm$same$0$$$_AB$7$0$_Instance.class", "_p/B$3$0$_Instance.class"), singletons);
  }
  @Test void aMethodWith200NestedLetsCompiles(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_p/_rank_app999.fear
iii
use base.Main as Main;
use base.Nat as Nat;
A:Main{s->base.Block#
LETS  .do{base.Debug#(x0 + x199)}
  .done}
""".replace("LETS", IntStream.range(0, 200).mapToObj(i -> "  .let[Nat] x"+i+" = {"+i+"}\n").collect(Collectors.joining())));
    utils.Err.strCmp("199\n", main(root, List.of()));
  }
  @Test void aStringLiteralOf70000CharactersRuns(@TempDir Path tmp){
    var root= unitTestsProject(tmp, """
use base.Main as Main;
use base.Debug as Debug;
App:Main{s->Debug#(`TEXT`.size)}
""".replace("TEXT", "a".repeat(70_000)));
    utils.Err.strCmp("70000\n", main(root, List.of()));
  }
  Coordinator.ProjectState state(Path root){ return coordinator(root).state(root, "code"); }
  static void touch(Path file){ Fs.writeUtf8(file, Fs.readUtf8(file), Fs.lastModified(file.getParent().getParent().resolve(Coordinator.outDir).resolve("compile_start.txt"))); }
  @Test void aCompileLeavesNoUnfinishedFileAndItsPackagesAreUpToDate(@TempDir Path tmp){
    var root= helloProject(tmp);
    var c= coordinator(root);
    assertEquals(Coordinator.ProjectState.notCompiled, state(root));
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("p")), c.packages(root, "code"));
    assertEquals(Optional.empty(), compileWith(c, root));
    assertFalse(Fs.exists(out(root, "_p.unfinished")));
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.upToDate, List.of("p"), List.of()), c.packages(root, "code"));
    assertEquals("Accepted code", Fs.readUtf8(out(root, "last_compile_result.txt")));
  }
  @Test void aCompileWritesItsStartBeforeTheJarsAndItsResultAfter(@TempDir Path tmp){
    var root= helloProject(tmp);
    assertEquals(Optional.empty(), compileWith(coordinator(root), root));
    assertTrue(Fs.lastModified(out(root, "compile_start.txt")) < Fs.lastModified(out(root, "_p.jar")));
    assertTrue(Fs.lastModified(out(root, "_p.jar")) < Fs.lastModified(out(root, "last_compile_result.txt")));
  }
  @Test void aProjectOfAnotherKindIsKindChanged(@TempDir Path tmp){
    var root= helloProject(tmp);
    var c= coordinator(root);
    c.compile(root, stLib, "data");
    assertFalse(Fs.exists(out(root, "_p.jar")));
    assertEquals(Coordinator.ProjectState.upToDate, c.state(root, "data"));
    assertEquals(Coordinator.ProjectState.kindChanged, c.state(root, "code"));
    c.compile(root, stLib, "code");
    assertTrue(compiled(root));
  }
  @Test void aPackageNamedIconsCompiles(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_icons/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
""");
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void aFolderNamedLikeADeviceIsNotAPackageOfTheProject(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_con/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
jjj
lib.zip/_lpt9/_rank_core999.fear
iii
Lib:{}
jjj
_console/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`hi`)}
""");
    var c= coordinator(root);
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.notCompiled, List.of(), List.of("console")), c.packages(root, "code"));
    utils.Err.strCmp("This folder does not name a valid package.[###]", compileWith(c, root).orElseThrow().getMessage());
    Fs.rmTree(root.resolve("_con"));
    utils.Err.strCmp("[###]Package name: \"lpt9\"[###]", compileWith(c, root).orElseThrow().getMessage());
    Fs.delete(root.resolve("lib.zip"));
    utils.Err.strCmp("hi\n", main(root, List.of()));
    assertTrue(compiled(root));
  }
  @Test void packagesNamedLikeTheSpecialFilesKeepTheSpecialFiles(@TempDir Path tmp){
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_compile_start/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`a`)}
jjj
_last_compile_result/_rank_app999.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`b`)}
""");
    var special= List.of("compile_start.txt", "last_compile_result.txt");
    var docs= special.stream().map(s -> "_"+s).toList();
    assertEquals(Optional.empty(), compileWith(coordinator(root), root));
    for (var d : docs){ utils.Err.strCmp("[###]A[###]", Fs.readUtf8(out(root, d))); }
    assertEquals("\n", Fs.readUtf8(out(root, "compile_start.txt")));
    assertEquals("Accepted code", Fs.readUtf8(out(root, "last_compile_result.txt")));
    assertTrue(compiled(root));
    edit(root.resolve("_last_compile_result", "_rank_app999.fear"), "`b`", "Undefined");
    assertTrue(compileWith(coordinator(root), root).isPresent());
    for (var s : special){ assertTrue(Fs.isRegularFile(out(root, s))); }
    utils.Err.strCmp("[###]A[###]", Fs.readUtf8(out(root, "_compile_start.txt")));
    edit(root.resolve("_last_compile_result", "_rank_app999.fear"), "Undefined", "`b`");
    utils.Err.strCmp("a\nb\n", main(root, List.of()));
  }
  @Test void aFileWithATimeInTheFutureIsRefused(@TempDir Path tmp) throws IOException{
    var root= helloProject(tmp);
    Fs.setLastModifiedTime(root.resolve("_p", "_rank_app999.fear"), FileTime.fromMillis(System.currentTimeMillis()+3000));
    utils.Err.strCmp("A folder or a file of a package inside the project \"root\" has a modification time in the future.", compileWith(coordinator(root), root).orElseThrow().getMessage());
  }
  @Test void anOtherFileOfTheCacheLeavesTheProjectUpToDateAndTheNextCompileDeletesIt(@TempDir Path tmp){
    var root= helloProject(tmp);
    compile(coordinator(root), root);
    Fs.writeUtf8(out(root, "junk.txt"), "");
    Fs.writeUtf8(out(root, ".p.html.swp"), "");
    Fs.writeUtf8(out(root, "gen_java").resolve("p.txt"), "");
    assertTrue(compiled(root));
    touch(root.resolve("_p", "_rank_app999.fear"));
    assertEquals(Coordinator.ProjectState.changed, state(root));
    compile(coordinator(root), root);
    for (var gone : List.of("junk.txt", ".p.html.swp", "gen_java")){ assertFalse(Fs.exists(out(root, gone))); }
    assertTrue(compiled(root));
  }
  @Test void aCompileThatDidNotEndCompilesAgainThePackageWithAnUnfinishedFile(@TempDir Path tmp) throws IOException{
    var root= helloProject(tmp);
    compile(coordinator(root), root);
    var jar= out(root, "_p.jar");
    var time= Fs.getLastModifiedTime(jar);
    Fs.write(jar, new byte[]{1, 2, 3});
    Fs.setLastModifiedTime(jar, time);
    assertTrue(compiled(root));
    Fs.writeUtf8(out(root, "_p.unfinished"), "\n");
    Fs.writeUtf8(out(root, "compile_start.txt"), "\n", Fs.lastModified(out(root, "last_compile_result.txt")));
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.compileNotEnded, List.of(), List.of("p")), coordinator(root).packages(root, "code"));
    compile(coordinator(root), root);
    assertFalse(Arrays.equals(new byte[]{1, 2, 3}, Fs.readAllBytes(jar)));
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void theCutJarOfAnUnfinishedPackageDoesNotStopTheCompileOfAnotherPackage(@TempDir Path tmp) throws IOException{
    var root= tmp.resolve("root");
    UserError.root = root;
    FsDsl.materialize(root, """
_aaa/_rank_app.fear
iii
use base.Main as Main;
A:Main{s->base.Debug#(`a`)}
jjj
_zzz/_rank_app.fear
iii
use base.Main as Main;
Z:Main{s->base.Debug#(`z`)}
""");
    compile(coordinator(root), root);
    Fs.write(out(root, "_zzz.jar"), new byte[]{1, 2, 3});
    Fs.writeUtf8(out(root, "_zzz.unfinished"), "\n");
    touch(root.resolve("_aaa", "_rank_app.fear"));
    assertEquals(Optional.empty(), compileWith(coordinator(root), root));
    assertTrue(compiled(root));
  }
  @Test void aFailedCompileDoesNotEndAndAGoodCompileIsAccepted(@TempDir Path tmp){
    var root= helloProject(tmp);
    var file= root.resolve("_p", "_rank_app999.fear");
    var good= Fs.readUtf8(file);
    Fs.writeUtf8(file, good.replace("`hi`", "Undefined"));
    assertTrue(compileWith(coordinator(root), root).isPresent());
    assertEquals(Coordinator.ProjectState.compileNotEnded, state(root));
    assertTrue(Fs.exists(out(root, "_p.unfinished")));
    Fs.writeUtf8(file, good, Fs.lastModified(out(root, "compile_start.txt")));
    assertEquals(Coordinator.ProjectState.changed, state(root));
    compile(coordinator(root), root);
    assertTrue(compiled(root));
  }
  @Test void aCompileWhoseJavacFailsCompilesAgain(@TempDir Path tmp){
    var root= helloProject(tmp);
    var c= coordinator(root);
    var noBaseJar= new Coordinator(){
      @Override public Optional<Path> baseCachePath(){ return c.baseCachePath(); }
      @Override public List<Path> sharedClasspath(){ return List.of(); }
    };
    utils.Err.strCmp("Tool error: javac[###]", assertThrows(IllegalArgumentException.class, () -> compile(noBaseJar, root)).getMessage());
    assertTrue(Fs.exists(out(root, "_p.jar")));
    assertEquals(new Coordinator.Packages(Coordinator.ProjectState.compileNotEnded, List.of(), List.of("p")), c.packages(root, "code"));
    utils.Err.strCmp("hi\n", main(root, List.of()));
  }
  @Test void aProjectThatIsNotWellShapedIsRefusedWithItsProblem(@TempDir Path tmp){
    var root= helloProject(tmp);
    Fs.writeUtf8(root.resolve("top.fear"), "");
    var problem= assertThrows(UserError.class, () -> coordinator(root).checkPackages(root)).getMessage();
    utils.Err.strCmp("[###]top.fear[###]", problem);
    assertEquals(problem, compileWith(coordinator(root), root).orElseThrow().getMessage());
    assertEquals(List.of("p"), coordinator(root).packages(root, "code").outOfDate());
  }
  @Test void aCorruptedInfoFileFoundByACompileIsTheErrorOfTheCompile(@TempDir Path tmp){
    var root= helloProject(tmp);
    compile(coordinator(root), root);
    Fs.writeUtf8(out(root, "_p.info"), "{");
    touch(root.resolve("_p", "_rank_app999.fear"));
    assertTrue(UserError.cacheCorrupted(compileWith(coordinator(root), root).orElseThrow().getMessage()));
  }
  @Test void aProjectWithNoCacheFolderIsNotCompiled(@TempDir Path tmp){
    var root= helloProject(tmp);
    compile(coordinator(root), root);
    Fs.rmTree(root.resolve(Coordinator.outDir));
    assertEquals(Coordinator.ProjectState.notCompiled, state(root));
  }
  @Test void aFileAddedWhileTheProjectCompilesIsRefused(@TempDir Path tmp) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo]{s->base.Debug#(`foo`)}
""");
    duringCompile = () -> Fs.writeUtf8(root.resolve("_col", "extra.fear"), "");
    utils.Err.strCmp("Some files inside the project \"root\" were updated while the project was compiling.", compileWith(coordinator(root), root).orElseThrow().getMessage());
    duringCompile = () -> {};
    assertEquals(Coordinator.ProjectState.changed, state(root));
  }
  @Test void aFileEditedAfterTheCompileReadItIsRefused(@TempDir Path tmp) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo]{s->base.Debug#(`foo`)}
""");
    duringCompile = () -> touch(root.resolve("_col", "_rank_app.fear"));
    utils.Err.strCmp("Some files inside the project \"root\" were updated while the project was compiling.", compileWith(coordinator(root), root).orElseThrow().getMessage());
    duringCompile = () -> {};
    assertEquals(Coordinator.ProjectState.changed, state(root));
  }
  static List<String> extensions(MainsInfo.Main main){ return List.of(main.shortcuts().stream().filter(s -> s.named().isEmpty()).findFirst().orElseThrow().extension(), main.openWiths().getFirst().extension()); }
  @Test void aCompileLeavesAClaimUnchosenAndTheNextCompileKeepsTheChosenExtension(@TempDir Path tmp) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo], Shortcut[IconsFoo], Shortcut[base.IconsConflict,`fapp042`]{s->base.Debug#(`foo`)}
""");
    var c= coordinator(root);
    assertEquals(Optional.empty(), compileWith(c, root));
    assertEquals(List.of("", ""), extensions(onlyMain(mains(c, root))));
    c.chooseExtensions(root, Set.of("fapp0", "fapp1", "fapp3", "ffile1"));
    var chosen= extensions(onlyMain(mains(c, root)));
    assertEquals(List.of("fapp2", "ffile0"), chosen);
    assertTrue(compiled(root));
    touch(root.resolve("_col", "_rank_app.fear"));
    assertEquals(Optional.empty(), compileWith(c, root));
    assertEquals(chosen, extensions(onlyMain(mains(c, root))));
    c.chooseExtensions(root, Set.of());
    assertEquals(chosen, extensions(onlyMain(mains(c, root))));
  }
  @Test void theImageOfAClaimIsReadFromThePathThatTheClaimRecords(@TempDir Path tmp) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsBarX], Shortcut[IconsBarx]{s->base.Debug#(`foo`)}
""");
    Fs.write(root.resolve("_col", "icons", "bar_x.png"), png(64, 64));
    Fs.write(root.resolve("_col", "icons", "barx.png"), png(65, 65));
    var c= coordinator(root);
    compile(c, root);
    var main= onlyMain(mains(c, root));
    assertArrayEquals(png(64, 64), Coordinator.iconBytes(root, stLib, main.openWiths().getFirst()));
    assertArrayEquals(png(65, 65), Coordinator.iconBytes(root, stLib, main.shortcuts().getFirst()));
    assertTrue(compiled(root));
  }
  static byte[] png(int w, int h) throws IOException{
    var bout= new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB), "png", bout);
    return bout.toByteArray();
  }
  static String halfRed(String viewBox){ return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\""+viewBox+"\"><path fill=\"#ff0000\" d=\"M0 0H48V24H0Z\"/></svg>"; }
  static Path svgProject(Path tmp, String svg) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, Shortcut[IconsHalf], OpenWith[base.IconsAnimalKiwiSleeping]{sys->sys.gui.run{f->f.title "Foo" .content.pane{::.label{::.text "foo"}}}}
""");
    Fs.writeUtf8(root.resolve("_col", "icons", "half.svg"), svg);
    return root;
  }
  @Test void aWindowStartsWithTheSvgIconOfItsMain(@TempDir Path tmp) throws IOException{
    assertEquals(List.of("256x256 ffff0000 0"), probe(tmp, svgProject(tmp, halfRed("0 0 48 48")), "icon"));
  }
  @Test void anIconWithABrokenImageCompiles(@TempDir Path tmp) throws IOException{
    var root= claimsProject(tmp, """
Foo:Main, OpenWith[IconsFoo], Shortcut[IconsBar]{s->base.Debug#(`foo`)}
""");
    Fs.writeUtf8(root.resolve("_col", "icons", "foo.png"), "not an image");
    Fs.writeUtf8(root.resolve("_col", "icons", "bar.svg"), "not an image");
    assertEquals(Optional.empty(), compileWith(coordinator(root), root));
  }
}
