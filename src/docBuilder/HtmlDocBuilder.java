package docBuilder;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.function.Consumer;

import core.AllLs;
import core.B;
import core.E;
import core.E.Literal;
import core.M;
import core.OtherPackages;
import core.Sig;
import core.Src;
import core.T;
import core.TName;
import main.FrontendLogicMain.TestSource;
import metaParser.Frame;
import metaParser.Message;
import metaParser.Span;
import offensiveUtils.Require;
import realSourceOracle.SourceOracleWithAutoload;
import tools.Fs;
import tools.SourceOracle;
import userMessages.Report;
import utils.Bug;
import utils.DistinctBy;
import utils.Join;
import utils.OneOr;
import utils.Pos;
import utils.Streams;

public final class HtmlDocBuilder{
  final Optional<Path> baseDocLocation;
  final SourceOracle oracle;
  final OtherPackages other;
  final Map<TName,Literal> currentByName;
  final String pkgName;
  final Path htmlPath;
  final boolean generatesTests;
  final ArrayList<TypeDoc> types= new ArrayList<>();
  final IdentityHashMap<Src,TypeDoc> typeBySrc= new IdentityHashMap<>();
  final LinkedHashMap<URI,SourceDocs> sources= new LinkedHashMap<>();
  final HashSet<String> namedLines= new HashSet<>();
  final HashMap<String,List<DocOcc>> methodDocs= new HashMap<>();
  public HtmlDocBuilder(SourceOracle oracle, OtherPackages other, List<Literal> core, Optional<Path> baseDocLocation, String pkgName, Path htmlPath, boolean generatesTests){
    assert Require.nonNull(oracle, other, core, baseDocLocation, pkgName, htmlPath);
    this.oracle= oracle;
    this.other= other;
    this.baseDocLocation= baseDocLocation;
    this.pkgName= pkgName;
    this.htmlPath= htmlPath;
    this.generatesTests= generatesTests;
    currentByName= AllLs.of(core);
    core.forEach(this::addNamedLines);
  }
  public void visitAll(E e){ visitAll(e, Optional.empty()); }
  void addNamedLines(E e){
    if (e instanceof Literal l && !l.infName()){ namedLines.add(lineKey(l.pos())); }
    e.children().forEach(this::addNamedLines);
  }
  static String lineKey(Pos p){ return p.fileName()+":"+p.line(); }
  void visitAll(E e, Optional<Scope> outer){
    if (!(e instanceof Literal l)){ e.children().forEach(c -> visitAll(c, outer)); return; }
    visitLiteral(l, outer);
    l.ms().forEach(m -> m.e().ifPresent(b -> visitAll(b, Optional.of(new Scope(l, Optional.of(m), outer)))));
  }
  void visitLiteral(Literal l, Optional<Scope> outer){
    assert Require.nonNull(l, outer);
    var t= typeBySrc.get(l.src());
    var yields= l.infName() ? namedLines.contains(lineKey(l.pos())) : inClaimingMethod(l.pos(), outer);
    if (t == null){
      t = new TypeDoc(l, outer, yields ? List.of() : docsAt(anchor(l.pos(), outer), l.infName()));
      typeBySrc.put(l.src(), t);
      types.add(t);
    }
    else{ t.addVariant(l); }
    for (var m : l.ms()){
      var p= m.sig().span().pos();
      var from= inheritedMethods(l, m);
      if (m.sig().origin().equals(l.name())){ t.declared(m, () -> methodDocs.computeIfAbsent(lineKey(p)+":"+p.column(), _ -> claims(l, m) ? docsAt(p, false) : List.of()), from); }
      else{ t.imported(written(l, m, from), from); }
    }
  }
  boolean claims(Literal l, M m){
    var muted= l.infName() && namedLines.contains(lineKey(l.pos())) && m.sig().span().pos().line() == l.pos().line();
    return m.sig().origin().equals(l.name()) && !muted;
  }
  boolean inClaimingMethod(Pos p, Optional<Scope> outer){
    return outer.filter(s -> claimsOnLine(s, p) || inClaimingMethod(p, s.outer())).isPresent();
  }
  boolean claimsOnLine(Scope s, Pos p){
    return s.method().filter(m -> lineKey(m.sig().span().pos()).equals(lineKey(p)) && claims(s.owner(), m)).isPresent();
  }
  static Pos anchor(Pos p, Optional<Scope> outer){
    return outer.filter(s -> s.owner().infName() && lineKey(s.owner().pos()).equals(lineKey(p))).map(s -> anchor(s.owner().pos(), s.outer())).orElse(p);
  }
  M written(Literal l, M m, List<MethodRef> from){
    var s= m.sig();
    var ws= OneOr.of("one origin", from.stream().filter(r -> r.provider().name().equals(s.origin())).map(r -> B.xs(r.method().sig().bs())).distinct());
    var xs= B.xs(s.bs());
    if (ws.equals(xs)){ return m; }
    var used= Stream.concat(HtmlDocRenderer.typeNames(s), currentByName.keySet().stream()).map(TName::simpleName);
    if (Stream.concat(B.xs(l.bs()).stream(), used).anyMatch(ws::contains)){ return m; }
    var bs= Streams.zip(s.bs(), ws).map((b, w) -> new B(w, b.rcs())).toList();
    return m.withSig(new Sig(s.rc(), s.m(), bs, s.ts().stream().map(t -> renamed(t, xs, ws)).toList(), renamed(s.ret(), xs, ws), s.origin(), s.abs(), s.span()));
  }
  static T renamed(T t, List<String> xs, List<String> ws){
    return switch (t){
      case T.X x -> xs.contains(x.name()) ? new T.X(ws.get(xs.indexOf(x.name())), x.span()) : x;
      case T.RCX(var rc, var x) -> renamed(x, xs, ws).withRC(rc);
      case T.ReadImmX(var x) -> renamed(x, xs, ws).readImm();
      case T.RCC rcc -> rcc.withTs(rcc.c().ts().stream().map(ti -> renamed(ti, xs, ws)).toList());
    };
  }
  public List<TestSource> complete(Function<TName,String> pkgNames, boolean testable, Consumer<Runnable> writes){
    var resolver= new DocResolver(pkgName, types, other, pkgNames);
    oracle.allFiles().forEach(f -> sources.computeIfAbsent(f.fearURI(), u -> new SourceDocs(u, f.loadString())));
    var orphans= sources.values().stream().flatMap(s -> s.orphanRuns().stream()).map(this::orphan);
    var misplaced= Stream.concat(orphans, sources.values().stream().flatMap(s -> s.ambiguousTrailing().stream()).map(this::ambiguousTrailing)).toList();
    if (!misplaced.isEmpty()){ throw Report.docMisplaced(misplaced); }
    var markup= new ArrayList<String>();
    var problems= new ArrayList<String>();
    types.stream().flatMap(t -> Stream.<DeclarationDoc>concat(Stream.of(t), t.methods.stream())).gather(DistinctBy.of(d -> d.docs)).forEach(d -> checkDeclaration(resolver, d, markup, problems));
    if (!markup.isEmpty()){ throw Report.docBackticks(markup); }
    if (!problems.isEmpty()){ throw Report.docReferences(problems); }
    var groups= checkGroups(resolver);
    if (!groups.isEmpty()){ throw Report.docGroups(groups); }
    var renderer= new HtmlDocRenderer(DocNames.uses(Stream.concat(currentByName.keySet().stream(), other.dom().stream()), pkgNames), resolver, baseDocLocation);
    var html= renderer.render();
    var txt= renderer.renderText();
    writes.accept(() -> { Fs.writeUtf8(htmlPath, html); Fs.writeUtf8(htmlPath.resolveSibling("_"+pkgName+".txt"), txt); });
    if (!generatesTests || !testable){ return List.of(); }
    return tests(renderer, pkgNames);
  }
  List<TestSource> tests(HtmlDocRenderer renderer, Function<TName,String> pkgNames){
    var suites= renderer.suites();
    var declared= types.stream().map(TypeDoc::main).collect(Collectors.toMap(l -> l.name().simpleName(), l -> l, (a,_) -> a));
    if (suites.isEmpty() || declared.containsKey(renderer.topSuiteName())){ return List.of(); }
    suites.stream().map(HtmlDocRenderer.Suite::name).filter(declared::containsKey).findFirst()
      .ifPresent(n -> { throw Report.generatedTestNameReserved(reservedNameProblem(declared.get(n)), renderer.topSuiteName()); });
    return renderer.renderTests(suites, pkgNames);
  }
  String reservedNameProblem(Literal owner){
    var p= owner.pos();
    return message(new Span(p.fileName(), p.line(), p.column(), p.line(), p.column()+owner.name().simpleName().length()-1), "This name is reserved for an auto-generated test suite.");
  }
  String message(Span span, String msg){
    return Message.of(oracle::loadString, List.of(new Frame("the documentation of package "+pkgName, span)), msg);
  }
  void checkDeclaration(DocResolver resolver, DeclarationDoc d, ArrayList<String> markup, ArrayList<String> problems){
    HtmlDocRenderer.runs(d.docs, o -> o.kind().tested() || o.trailing()).stream()
      .map(r -> r.stream().filter(o -> o.kind()==DocKind.Fence).toList())
      .filter(fs -> fs.size()%2==1)
      .findFirst()
      .ifPresent(fs -> markup.add(problem(List.of(fs.getLast()), 0, fs.getLast().text().length()-1, unclosedBlock)));
    HtmlDocRenderer.paragraphs(d.visibleDocs()).forEach(p -> check(resolver, p, d.scope(), markup, problems));
  }
  void check(DocResolver resolver, List<DocOcc> p, Scope scope, ArrayList<String> markup, ArrayList<String> problems){
    var text= HtmlDocRenderer.joined(p);
    DocRefScanner.unclosed(text).forEach(r -> markup.add(problem(p, r.start(), r.end()-1, unclosedSpan)));
    for (var sp : DocRefScanner.refSpans(text)){
      var written= text.substring(sp.start(), sp.end());
      if (written.contains("\n")){ markup.add(problem(p, sp.start()-1, sp.end(), referenceOverLines)); continue; }
      var ref= DocRefScanner.wholeRef(written);
      if (ref.isEmpty()){ problems.add(problem(p, sp.start(), sp.end()-1, notAName)); continue; }
      if (resolver.resolve(ref.get(), scope).isEmpty()){ problems.add(problem(p, sp.start(), sp.end()-1, resolver.unresolved(ref.get(), scope).orElse(noSuchName))); }
    }
  }
  List<String> checkGroups(DocResolver resolver){
    var problems= new ArrayList<String>();
    types.stream().flatMap(t -> t.methods.stream()).flatMap(m -> m.directives().stream()).distinct().forEach(d -> problems.add(line(d, onMethod)));
    var parents= new LinkedHashMap<String,ArrayList<Directive.Under>>();
    var names= new HashMap<String,String>();
    types.forEach(t -> parents.computeIfAbsent(t.main().name().simpleName(), _ -> new ArrayList<>()).addAll(checkType(resolver, t, names, problems)));
    if (!problems.isEmpty()){ return problems; }
    var done= new HashSet<String>();
    parents.keySet().forEach(n -> cycles(n, new ArrayList<>(), done, parents, problems));
    return problems;
  }
  List<Directive.Under> checkType(DocResolver resolver, TypeDoc t, HashMap<String,String> names, ArrayList<String> problems){
    var hidden= groupOnHidden.formatted(t.main().infName() ? "an anonymous literal" : "the private type "+resolver.named(t.main().name()));
    if (!resolver.shown().contains(t.main().name())){ t.directives().forEach(d -> problems.add(line(d, hidden))); return List.of(); }
    t.docs.stream().dropWhile(o -> o.kind()==DocKind.Group).filter(o -> o.kind()==DocKind.Group).findFirst()
      .ifPresent(o -> problems.add(line(o, groupAfterDocs)));
    var ds= t.directives().stream().map(d -> resolver.directive(d, t.scope())).toList();
    ds.forEach(d -> checkDirective(d, names, problems));
    var seen= new HashSet<Object>();
    ds.stream().filter(d -> !seen.add(key(d))).forEach(d -> problems.add(line(d.at(), repeatedGroup)));
    return ds.stream().<Directive.Under>mapMulti((d, out) -> { if (d instanceof Directive.Under u){ out.accept(u); } }).toList();
  }
  static Object key(Directive d){
    return switch (d){
      case Directive.Named n -> "\""+n.group();
      case Directive.Under u -> "`"+u.parent();
      case Directive.Broken b -> b;
    };
  }
  void checkDirective(Directive d, HashMap<String,String> names, ArrayList<String> problems){
    var wrong= switch (d){
      case Directive.Broken b -> Optional.of(b.problem());
      case Directive.Named _ when d.at().file().toString().endsWith(SourceOracleWithAutoload.autoloadFileSuffix) -> Optional.<String>empty();
      case Directive.Named(_, var g) -> Optional.ofNullable(names.putIfAbsent(g.toLowerCase(Locale.ROOT), g)).filter(first -> !first.equals(g)).map(first -> caseOnly.formatted(g, first));
      case Directive.Under _ -> Optional.<String>empty();
    };
    wrong.ifPresent(w -> problems.add(line(d.at(), w)));
  }
  void cycles(String n, ArrayList<String> path, HashSet<String> done, Map<String,ArrayList<Directive.Under>> parents, ArrayList<String> problems){
    if (done.contains(n)){ return; }
    var at= path.indexOf(n);
    if (at >= 0){ problems.add(cycle(path.subList(at, path.size()), parents)); return; }
    path.add(n);
    parents.get(n).forEach(u -> cycles(u.parent(), path, done, parents, problems));
    path.removeLast();
    done.add(n);
  }
  String cycle(List<String> ring, Map<String,ArrayList<Directive.Under>> parents){
    var n= ring.size();
    var steps= IntStream.range(0, n).mapToObj(i -> "  \""+ring.get(i)+"\" is under \""+ring.get((i+1) % n)+"\"");
    var first= parents.get(ring.getFirst()).stream().filter(u -> u.parent().equals(ring.get(1 % n))).findFirst().orElseThrow();
    return line(first.at(), underItself.formatted(ring.getFirst(), Join.of(steps, "", "\n", "")));
  }
  String line(DocOcc d, String msg){
    return message(new Span(d.file(), d.line(), d.column(), d.line(), d.textColumn()+d.text().length()-1), msg);
  }
  String orphan(List<DocOcc> run){
    var first= run.getFirst();
    var last= run.getLast();
    var source= sources.get(last.file());
    var below= source.lines.stream().skip(last.line()).filter(l -> !l.isBlank()).findFirst().orElse("");
    var msg= first.trailing() ? trailingNotAttached : source.declarationBelow(last.line()) ? emptyLineEnds : below.strip().startsWith("//") ? notAttached : nothingDeclaredBelow;
    return message(new Span(first.file(), first.line(), first.column(),
      last.line(), last.textColumn()+last.text().length()), msg);
  }
  String ambiguousTrailing(DocOcc occ){
    return line(occ, ambiguousTrailingDoc);
  }
  static final String notAttached=
    "This documentation is attached to nothing.\n"
   +"A ///, //>, //- or //@ block documents the declaration right below it, and\n"
   +"nothing else may come between them. A line starting with // ends the block, so\n"
   +"check whether one of these was meant to start with /// instead.";
  static final String emptyLineEnds=
    "This documentation is attached to nothing.\n"
   +"A ///, //>, //- or //@ block documents the declaration right below it, and an\n"
   +"empty line ends the block. Delete the empty line below this block, or write ///\n"
   +"on it to keep an empty line in the documentation.";
  static final String nothingDeclaredBelow=
    "This documentation is attached to nothing.\n"
   +"A ///, //>, //- or //@ block documents the declaration right below it, but no\n"
   +"declaration starts right below this block. Move this block right above the\n"
   +"declaration it documents, or turn it into a plain // comment.";
  static final String trailingNotAttached=
    "This documentation is attached to nothing.\n"
   +"A ///, //>, //- or //@ line written after code documents the declaration that\n"
   +"starts earlier on the same line. No declaration starts earlier on this line, so\n"
   +"move this documentation to its own line, right above the declaration it\n"
   +"documents.";
  static final String ambiguousTrailingDoc=
    "This documentation follows more than one declaration on the same line.\n"
   +"Put each declaration on its own line.";
  static final String onMethod=
    "This //@Group line documents a method.\n"
   +"A //@Group line puts a type in a group or under another type, and a method is\n"
   +"neither. Move this line above the declaration of the type.";
  static final String groupOnHidden=
    "This //@Group line documents %s.\n"
   +"The documentation shows the public types: the named types whose name does not start with _.\n"
   +DocResolver.shownPrivate
   +"A //@Group line says where the documentation shows a type, so delete this line.";
  static final String groupAfterDocs=
    "This //@Group line comes after other documentation of the same declaration.\n"
   +"Move every //@Group line above the first ///, //> and //- line of the documentation.";
  static final String repeatedGroup=
    "This //@Group line repeats an earlier //@Group line of the same type.\n"
   +"Delete this line.";
  static final String caseOnly=
    "The group \"%s\" differs from the group \"%s\" only by case.\n"
   +"Write the name of a group the same way every time.";
  static final String underItself=
    "These //@Group lines put \"%s\" under itself:\n"
   +"%s\n"
   +"A type cannot be under itself, not even through other types.\n"
   +"The documentation shows together all the types with the same name, whatever the number of their generic type parameters.";
  static final String notAName=
    "This is written as a reference, but it is not a name.\n"
   +"Use two backticks or more to show it as code instead.";
  static final String noSuchName=
    "This names no type, no method, and nothing in scope where it is written.\n"
   +"Use two backticks or more to show it as code instead.";
  static final String unclosedSpan=
    "This code span is never closed.\n"
   +"Backticks open a code span, and the next run of exactly as many backticks in the\n"
   +"same paragraph closes it. A paragraph ends at an empty doc line, at a //> line\n"
   +"and at a ``` line. To show a backtick as text, put it in a code span opened by\n"
   +"more backticks: `` ` `` shows one backtick.";
  static final String referenceOverLines=
    "This reference does not end on the line where it starts.\n"
   +"A single backtick marks a reference, and a reference is one name on one line.\n"
   +"Use two backticks or more to show code over several lines.";
  static final String unclosedBlock=
    "This code block is never closed.\n"
   +"A doc line starting with ``` opens a code block, and the next such line closes\n"
   +"it, within the same run of /// lines: a //> line, a //- line and the end of the\n"
   +"documentation all end that run. Close this code block with a ``` line before them.";
  String problem(List<DocOcc> p, int from, int to, String msg){
    var a= locate(p, from);
    var b= locate(p, to);
    return message(new Span(a.fileName(), a.line(), a.column(), b.line(), b.column()), msg);
  }
  static Pos locate(List<DocOcc> p, int offset){
    var at= offset;
    for (var o : p){
      if (at<o.text().length()){ return new Pos(o.file(), o.line(), o.textColumn()+at); }
      at -= o.text().length()+1;
    }
    throw Bug.unreachable();
  }
  List<MethodRef> inheritedMethods(Literal owner, M m){
    return owner.cs().stream()
      .flatMap(c -> Stream.ofNullable(currentByName.getOrDefault(c.name(), other.__of(c.name()))).flatMap(sup -> matchingMethods(c, sup, m)))
      .toList();
  }
  Stream<MethodRef> matchingMethods(T.C provider, Literal sup, M m){
    return sup.ms().stream()
      .filter(sm -> sm.sig().rc()==m.sig().rc() && sm.sig().m().equals(m.sig().m()))
      .map(sm -> new MethodRef(provider, sm));
  }
  List<DocOcc> docsAt(Pos p, boolean anonymous){
    if (p.line() == 0){ return List.of(); }
    return sources.computeIfAbsent(p.fileName(), u -> new SourceDocs(u, oracle.loadString(u))).docsAt(p, anonymous);
  }
}
