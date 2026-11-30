package coordinator;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import javax.tools.ToolProvider;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opentest4j.AssertionFailedError;

import tools.Fs;
import tools.JavacTool;

final class RunMainsTest{
  static{ utils.Err.setUp(AssertionFailedError.class, Assertions::assertEquals, Assertions::assertTrue); }
  @Test void aProcessEndedBeforeItsMainsFinishedIsReported(@TempDir Path code) throws InterruptedException{
    var src= code.resolve("Main.java");
    Fs.writeUtf8(src, "package _ended; public class Main{ public static void main(String[] a){ System.out.print(\"started\\n\"); Runtime.getRuntime().halt(137); } }");
    Assertions.assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", code.resolve("classes").toString(), src.toString()));
    JavacTool.jar(code.resolve("classes"), code.resolve("jars").resolve("ended.jar"));
    var ended= new AtomicInteger();
    utils.Err.strCmp("""
started
The mains of package "ended" did not finish: the process running them ended with exit code 137.
""", Coordinator.runMains(List.of(), List.of(code.resolve("jars")), "_ended.Main", ended::set));
    Assertions.assertEquals(137, ended.get());
  }
}
