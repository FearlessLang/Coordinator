package naiveBackend;

import core.E;
import core.E.Call;
import core.E.Literal;
import core.E.Type;
import core.E.X;
import core.LiteralDeclarations;
import core.M;
import core.T;
import utils.Range;
import utils.Streams;

import java.util.stream.Stream;

record ProduceBody(BytecodeLineFix sb, Backend b, String thisName, M m){
  void emitBody(){
    if (!thisName.equals("_")){ sb.a("    var ").a(b.encodeTrailingPrimes(thisName)).a("$= this;\n"); }
    Streams.zipI(m.xs(), m.sig().ts())
      .filter((_,x,_) -> !x.equals("_"))
      .forEach((i,x,t) -> sb
        .a("    var ").a(b.encodeTrailingPrimes(x))
        .a("$= ").a(optCast(t)).a("p"+i+";\n"));
    sb.a("    return ");
    emitE(m.e().get());
    sb.a(";\n  }\n");
  }
  private String optCast(T t){
    if (!(t instanceof T.RCC rcc)){ return ""; }
    var n= rcc.c().name();
    var lit= n.pkgName().equals("base") && LiteralDeclarations.isPrimitiveLiteral(n.simpleName());
    return "("+b.typeName(lit ? LiteralDeclarations.superLiteral(n) : n)+")";
  }
  void emitE(E e){ switch (e){
    case X x -> sb.a(b.encodeTrailingPrimes(x.name())+"$");
    case Type t -> emitType(t);
    case Call c -> emitCall(c);
    case Literal lit -> emitLit(lit);
  };}
  private void emitType(Type t){
    var n= t.type().c().name();
    var lit= n.pkgName().equals("base") && LiteralDeclarations.isPrimitiveLiteral(n.simpleName());
    if (!lit){ sb.a(b.typeName(n)+".instance"); return; }
    var sl= b.typeName(LiteralDeclarations.superLiteral(n));
    sb.a(sl+"Instance.instance("+LiteralDeclarations.toJavaLiteral(n.simpleName())+")");
  }
  private void emitCall(Call c){
    var cast= castedReceiverExpr(c.e());
    if (!cast.isEmpty()){ sb.a("("+cast); }
    emitE(c.e());
    if (!cast.isEmpty()){ sb.a(")"); }
    sb.a(".").a(b.mangledMethodName(c.rc(), c.name()), c.pos());//Is this the right point? the line with the method name?
    //What exactly counts as 'the line of the method call' in Java? we can have a method call spanning many lines!
    sb.a("(\n");
    for (int i : Range.of(c.es())){
      emitE(c.es().get(i));
      if (i != c.es().size()-1){ sb.a(",\n"); }
    }
    sb.a(")");//CHECK THIS: I think this is enough to make sure that there is never two fearless method calls on the same java line (possibly even overkill?)
  }
  private String castedReceiverExpr(E recv){ return recv instanceof Call c ? optCast(c.expectedRes().inner) : ""; }
  private static Stream<String> freeXs(E e){ return switch (e){
    case X x -> Stream.of(x.name());
    case Literal l -> l.ms().stream().flatMap(mi -> mi.e().stream().flatMap(ProduceBody::freeXs).filter(x -> !x.equals(l.thisName()) && !mi.xs().contains(x)));
    default -> e.children().flatMap(ProduceBody::freeXs);
  };}
  private void emitLit(Literal lit){
    if (LiteralDeclarations.has(lit.cs(), LiteralDeclarations.captureFree)){
      b.generateInterface(lit, false);
      sb.a(b.decTypeName(lit.name())).a(".instance");
      return;
    }
    if (!lit.infName() || lit.onlyImmCapture().inner){ b.generateInterface(lit, true); }
    var single= freeXs(lit).findAny().isEmpty();
    var slot= "Singletons.all["+b.singletons+"]";
    if (single){ b.singletons += 1; sb.a("(("+b.ifaceNameFor(lit)+")("+slot+" != null ? "+slot+" : ("+slot+"= "); }
    sb.a("new ").a(b.ifaceNameFor(lit)).a("(){");
    if (b.isRepr(lit)){
      sb.a("""
volatile java.util.concurrent.ConcurrentHashMap<Object,Entry> _reprCache;
public Object _reprCacheGet(Object k, java.util.function.Supplier<Object> f, long time){
  var m= _reprCache;
  if (m == null){ synchronized(this){ if (_reprCache == null){ _reprCache= new java.util.concurrent.ConcurrentHashMap<>(); } m= _reprCache; } }
  var fresh= new Entry();
  var e= m.putIfAbsent(k,fresh);
  if (e == null){ return fresh.computeNow(f); }
  return e.joinWait(time,f);
}
public void _reprCacheFlush(){ var m= _reprCache; if (m != null){ m.clear(); } }
""");
    }
    sb.a(b.nameMethod(lit, "public"));
    for (var m : lit.ms()){
      if (!m.sig().origin().equals(lit.name()) || m.sig().abs()){ continue; }
      var jName= b.mangledMethodName(m.sig().rc(), m.sig().m());
      sb.a("\n    public Object "+jName+b.paramsSig(m)+"{\n");
      new ProduceBody(sb, b, lit.thisName(), m).emitBody();
    }
    sb.a("\n}");
    if (single){ sb.a(")))"); }
  }
}
