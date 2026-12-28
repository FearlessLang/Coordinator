package realSourceOracle;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.net.URI;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import core.TName;
import tools.Fs;
import tools.SourceOracle;
import userMessages.Report;
import utils.OneOr;
import utils.Pos;
import utils.Push;

public record SourceOracleWithAutoload(SourceOracle base, Ref autoload, URI autoloadUri, List<Ref> allFiles)
    implements SourceOracle{
  /** A file the compiler recognized as auto-imported: exactly the diskPath/zipSteps/zipEntry
   * triple base.AssetBytesRead.checkAutoloaded validates a runtime asset read against. */
  public record Triple(String diskPath, String zipSteps, String zipEntry){}
  public record Res(SourceOracle oracle, List<Ref> newRefs, Map<String,Triple> autoloadedAssets){
    public List<Ref> sources(List<Ref> files){ return Push.of(files.stream().filter(f -> f.fearPath().endsWith(".fear")).toList(), newRefs); }
  }
  public static final String autoloadFileSuffix= "/autoloaded_assets.fear";
  static final AutoloadHandler image= new AutoloadHandler(p -> p.endsWith(".png") || p.endsWith(".jpg") || p.endsWith(".jpeg") || p.endsWith(".gif") || p.endsWith(".bmp"), new TName("base.ImageFile", 0, Pos.unknown));
  static final AutoloadHandler svg= new AutoloadHandler(p -> p.endsWith(".svg"), new TName("base.SvgFile", 0, Pos.unknown));
  public static final List<AutoloadHandler> handlers= List.of(
    new AutoloadHandler(p -> p.endsWith(".txt"), new TName("base.TxtFile", 0, Pos.unknown)),
    svg,
    image);
  private record Generated(String text, Map<String,Triple> autoloadedAssets){}
  public static Res of(SourceOracle base, String pkgName, Function<TName,String> names){ return of(base, pkgName, Ref::fearPath, names); }
  public static Res ofBase(SourceOracle stLib){
    return of(stLib, "_base", r -> SourceOracle.root+"_base/"+r.fearPath().substring(SourceOracle.root.length()), TName::simpleName);
  }
  public static Optional<Triple> imageAsset(SourceOracle src, Path stdLibBase, TName type){
    assert type.arity() == 0;
    var pkg= type.pkgName();
    if (pkg.equals("base")){ return baseImage(stdLibBase, type.simpleName()).map(p -> AutoloadHandler.triple(new PathEntry(stdLibBase, stdLibBase.relativize(p)))); }
    return Optional.ofNullable(of(src, "_"+pkg, TName::s).autoloadedAssets().get(type.simpleName()))
      .filter(t -> isIcon(t.zipEntry().isEmpty() ? t.diskPath() : t.zipEntry()));
  }
  private static boolean isIcon(String path){ return image.matches().test(path) || svg.matches().test(path); }
  public static Optional<Path> baseImage(Path dir, String type){
    try (var s= Fs.of(() -> Fs.list(dir))){ return OneOr.opt("Two images of base in "+dir+" for "+type, s.flatMap(p -> baseImage(p, p.getFileName().toString(), type).stream())); }
  }
  private static Optional<Path> baseImage(Path p, String name, String type){
    if (isIcon(name)){ return Optional.of(p).filter(_ -> Fs.capFirst(AutoloadHandler.dropExt(name)).equals(type)); }
    var start= Fs.capFirst(name);
    return type.startsWith(start) && Fs.isDirectory(p) ? baseImage(p, type.substring(start.length())) : Optional.empty();
  }
  private static Res of(SourceOracle base, String pkgName, Function<Ref,String> path, Function<TName,String> names){
    if (suppressed(base, pkgName, path)){ return new Res(base, List.of(), Map.of()); }
    var gen= generate(base, pkgName, path, names);
    if (gen.text().isEmpty()){ return new Res(base, List.of(), Map.of()); }
    var auto= new SyntheticRef(SourceOracle.root+pkgName+autoloadFileSuffix, gen.text());
    var all= Push.of(base.allFiles(), auto);
    return new Res(
      new SourceOracleWithAutoload(base, auto, auto.fearURI().normalize(), all),
      List.of(auto),
      gen.autoloadedAssets()
    );
  }
  @Override public String loadString(URI uri){
    if (uri.normalize().equals(autoloadUri)){ return autoload.loadString(); }
    return base.loadString(uri);
  }
  private static boolean suppressed(SourceOracle base, String pkgName, Function<Ref,String> path){
    return base.allFiles().stream().map(path).anyMatch(n -> n.endsWith(autoloadFileSuffix) && n.contains("/"+pkgName+"/"));
  }
  private static Generated generate(SourceOracle base, String pkgName, Function<Ref,String> path, Function<TName,String> names){
    var sb= new StringBuilder();
    var declaredBy= new LinkedHashMap<String,Ref>();
    var assets= new LinkedHashMap<String,Triple>();
    for (var ref : base.allFiles()){
      var p= path.apply(ref);
      if (!p.contains("/"+pkgName+"/")){ continue; }
      for (var h : handlers){
        if (!h.matches().test(p)){ continue; }
        var type= AutoloadHandler.standardTypeName(pkgName, ref, p);
        var prev= declaredBy.putIfAbsent(type, ref);
        if (prev != null){ throw Report.autoloadedNamesCollide(ref, prev.fearPath(), ref.fearPath(), type); }
        var t= AutoloadHandler.triple(ref);
        sb.append(h.generate(t, pkgName, p, type, names));
        assets.put(type, t);
      }
    }
    return new Generated(sb.toString(), Collections.unmodifiableMap(assets));
  }
  private record SyntheticRef(String fearPath, String text) implements Ref{
    @Override public byte[] loadBytes(){ return text.getBytes(UTF_8); }
    @Override public long lastModified(){ return 0; }
    @Override public String toString(){ return fearPath; }
  }
}
