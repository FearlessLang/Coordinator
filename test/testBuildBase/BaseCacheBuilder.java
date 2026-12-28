package testBuildBase;

import java.nio.file.Path;

import coordinator.Coordinator;
import resources.ResolveResource;
import tools.Fs;
import utils.OneOr;

public final class BaseCacheBuilder{
  public static void main(String[] args){ deployInto(Path.of(args[0])); }
  public static void deployInto(Path appRoot){
    var modsDir= singleDirNamed(appRoot, "mods");
    var stdLib= modsDir.getParent().resolve("stdLib");
    buildInto(modsDir, stdLib, false);
  }
  private static Path singleDirNamed(Path root, String name){
    var found= Fs.walk(root, s -> s.filter(Fs::isDirectory).filter(p -> p.getFileName().toString().equals(name)).toList());
    return OneOr.of("Expected exactly one '"+name+"' dir under "+root, found.stream());
  }
  public static void buildInto(Path modsDir, Path stdLibDir, boolean generatesTests){
    var scratch= stdLibDir.resolve("_baseScratch");
    Fs.ensureDir(scratch);
    try{
      var c= new Coordinator(){
        @Override public Path modsPath(){ return modsDir; }
      };
      c.buildBaseCache(ResolveResource.stLibPath, scratch, stdLibDir.resolve("baseCache"), generatesTests);
    }
    finally{ Fs.rmTree(scratch); }
  }
}
