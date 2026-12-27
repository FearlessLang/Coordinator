package naiveBackend;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import tools.Fs;
import tools.JavacTool;

public final class NaiveBackendLogicMain{
  public void of(BackendTools tools, List<Path> extraClasspathDirs){
    var out= tools.rootDir();
    var outPath= out.resolve("java_tmp");
    var fix= new Backend(outPath, tools).produceJavaCode();
    var isBase= tools.pkgName().equals("base");
    if (isBase){ Fs.copyTreeFlat(tools.rtPath(), outPath); }
    assert foldDistinct(outPath);
    var post= isBase ? fix.andThen(classes -> Fs.copyTreeFlat(tools.rtPath().resolveSibling("fonts"), classes.resolve("_base"))) : fix;
    var javacOut= Fs.of(() -> JavacTool.compileTree(outPath, post, out.resolve("_"+tools.pkgName()+".jar"), extraClasspathDirs));
    assert javacOut.isEmpty() : javacOut;
    Fs.rmTree(outPath);//comment out this line to keep the generated .java files for debugging
  }
  private static boolean foldDistinct(Path dir){
    var seen= new HashMap<String,String>();
    return Fs.walk(dir, s -> s.map(p -> p.getFileName().toString()).allMatch(n -> foldFree(seen, n)));
  }
  private static boolean foldFree(HashMap<String,String> seen, String name){
    var prev= seen.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
    assert prev==null || prev.equals(name) :
      "Generated names differ only by case, so they are one file on Windows and macOS: "+prev+" and "+name;
    return true;
  }
}
