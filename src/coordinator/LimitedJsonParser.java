package coordinator;

import java.nio.file.Path;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import core.B;
import core.E.Literal;
import core.M;
import core.MName;
import core.RC;
import core.Sig;
import core.Src;
import core.T;
import core.TName;
import core.TSpan;
import fileSupport.Info;
import userMessages.UserError;
import utils.Bug;
import utils.Pos;

final class LimitedJsonParser{
  private final Path forErr;
  LimitedJsonParser(Path forErr){ this.forErr= forErr; }
  Project.Api api(String s){
    try{
      var o= (Info.Obj)Info.parse(s, forErr.toUri());
      var types= asArr(value(o, "types")).stream().map(x -> typeLit(asArr(x))).collect(Collectors.toMap(Literal::name, l -> l, this::dup, LinkedHashMap::new));
      return new Project.Api(Collections.unmodifiableMap(types), asStr(value(o, "inputsSnapshot")), MainsInfo.parse(asStr(value(o, "manifest")), forErr));
    }
    catch (UserError e){ throw Bug.of(e); }
  }
  private static Info value(Info.Obj o, String key){ return o.field(key).orElseThrow().value(); }
  private Literal dup(Literal a, Literal b){ throw err("Duplicate type "+a.name().s()); }
  private Literal typeLit(List<Info> a){
    if (a.size() != 6){ throw err("Bad type record size"); }
    var nameS= asStr(a.get(0));
    var rc= RC.valueOf(asStr(a.get(1)));
    var bs= asArr(a.get(2)).stream().map(x -> bFrom(asArr(x))).toList();
    var tn= new TName(nameS, bs.size(), Pos.unknown);
    var cs= asArr(a.get(3)).stream().map(x -> cFrom(asArr(x))).toList();
    var ms= asArr(a.get(4)).stream().map(x -> mFrom(asArr(x))).toList();
    //Non-public types are kept too: needed for subtyping reasoning.
    return new Literal(rc, tn, bs, cs, asStr(a.get(5)), ms, Src.synthetic, false);
  }
  private M mFrom(List<Info> a){
    if (a.size() != 8){ throw err("Bad M"); }
    var nameS= asStr(a.get(0));
    var rc= RC.valueOf(asStr(a.get(1)));
    var bs= asArr(a.get(2)).stream().map(x -> bFrom(asArr(x))).toList();
    var ts= asArr(a.get(3)).stream().map(x -> tFrom(asArr(x))).toList();
    var ret= tFrom(asArr(a.get(4)));
    var originS= asStr(a.get(5));
    var originA= nat(a.get(6));
    var tag= asStr(a.get(7));
    var abs= tag.equals("abs");
    if (!abs && !tag.equals("concrete")){ throw err("Bad abs/concrete tag"); }
    var xs= IntStream.range(0, ts.size()).mapToObj(j -> "x"+j).toList();
    return new M(new Sig(rc, new MName(nameS, ts.size()), bs, ts, ret, new TName(originS, originA, Pos.unknown), abs, dummySpan()), xs, xs, Optional.empty());
  }
  private int nat(Info o){
    try{ return Integer.parseInt("+"+asStr(o)); }//to reject negatives
    catch (NumberFormatException _){ throw err("Expected unsigned int"); }
  }
  private B bFrom(List<Info> a){
    if (a.size() < 2){ throw err("Bad B"); }
    return new B(asStr(a.get(0)), EnumSet.copyOf(a.stream().skip(1).map(o -> RC.valueOf(asStr(o))).toList()));
  }
  private T.C cFrom(List<Info> a){
    if (a.isEmpty()){ throw err("Bad C"); }
    var nameS= asStr(a.get(0));
    var ts= a.stream().skip(1).map(ai -> tFrom(asArr(ai))).toList();
    return new T.C(new TName(nameS, ts.size(), Pos.unknown), ts);
  }
  private T tFrom(List<Info> a){
    if (a.size() < 2){ throw err("Bad T"); }
    var k= asStr(a.get(0));
    var rc= asStr(a.get(1));
    if (k.equals("c")){
      if (a.size() < 3){ throw err("Bad c T"); }
      return new T.RCC(RC.valueOf(rc), cFrom(a.subList(2, a.size())), dummySpan());
    }
    if (!k.equals("x")){ throw err("Bad T kind"); }
    if (a.size() > 3){ throw err("Bad x T"); }
    var x= new T.X(asStr(a.getLast()), dummySpan());
    if (a.size() == 2){ return x; }
    return rc.equals("read/imm") ? new T.ReadImmX(x) : new T.RCX(RC.valueOf(rc), x);
  }
  private String asStr(Info i){
    if (i instanceof Info.Str(var s, _)){ return s; }
    throw err("Expected string");
  }
  private List<Info> asArr(Info i){
    if (i instanceof Info.Lst(var xs, _)){ return xs; }
    throw err("Expected array");
  }
  private TSpan dummySpan(){ return TSpan.fromPos(Pos.unknown, 1); }
  private RuntimeException err(String msg){ return Bug.of(forErr+": "+msg); }
}
