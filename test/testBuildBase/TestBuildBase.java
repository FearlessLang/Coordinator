package testBuildBase;

import realSourceOracle.Since;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.opentest4j.AssertionFailedError;

import coordinator.Coordinator;
import core.OtherPackages;
import naiveBackend.BackendTools;
import realSourceOracle.SourceOracleWithAutoload;
import resources.ResolveResource;
import utils.Push;

public final class TestBuildBase{
  static{ utils.Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  static Coordinator coordinator(Path base, Path debugOut){ return new Coordinator(){
    @Override public Path modsPath(){  return ResolveResource.coordinatorJars; }
    @Override public String main(Path path, Path stdLibBase) throws InterruptedException{
      var stLib= sourceOracle(stdLibBase, Since.anyTime);
      var pkgName= "base";
      var other= OtherPackages.empty();
      var rich= SourceOracleWithAutoload.ofBase(stLib);
      var core= frontend(pkgName, rich.sources(stLib.allFiles()), rich.oracle(), other, Map.of(), debugOut, true, Runnable::run);
      backend(new BackendTools(pkgName, core, other, rich.autoloadedAssets(), debugOut, Optional.of(ResolveResource.stLibRTPath)));
      var jars= Push.of(debugOut, sharedClasspath());
      return Coordinator.runMains(Coordinator.runData(debugOut.getParent(), base), jars, "_"+pkgName+".Main", _ -> {});
    }
  };}
  public static String run(Path base, Path debugOut){
    var c= coordinator(base, debugOut);
    try{ return c.main(base, base); }
    catch (InterruptedException e){ return fail(e); }
  }
  @Test void test(){ assertEquals("", run(ResolveResource.stLibPath, ResolveResource.stLibDebugOut)); }
}
