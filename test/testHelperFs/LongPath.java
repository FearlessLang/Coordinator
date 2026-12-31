package testHelperFs;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_CHAR;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.VarHandle;
import java.nio.file.Path;

@SuppressWarnings("restricted")
public final class LongPath{
  private static final VarHandle lastError= Linker.Option.captureStateLayout().varHandle(MemoryLayout.PathElement.groupElement("GetLastError"));
  private static final MethodHandle moveFile= Linker.nativeLinker().downcallHandle(SymbolLookup.libraryLookup("kernel32.dll", Arena.global()).findOrThrow("MoveFileExW"),
    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT), Linker.Option.captureCallState("GetLastError"));
  public static String of(Path folder, String name){
    var f= folder.toAbsolutePath().toString();
    var start= f.startsWith("\\\\") ? "\\\\?\\UNC\\"+f.substring(2) : "\\\\?\\"+f;
    return start+(f.endsWith("\\") ? "" : "\\")+name.replace('/', '\\');
  }
  public static String of(Path p){ return of(p.getParent(), p.getFileName().toString()); }
  public static void move(String from, String to){
    try (var arena= Arena.ofConfined()){
      var state= arena.allocate(Linker.Option.captureStateLayout());
      if ((int)moveFile.invokeExact(state, wide(arena, from), wide(arena, to), 0) == 0){ throw new Error("Windows error "+(int)lastError.get(state, 0L)+" when moving "+from+" to "+to); }
    }
    catch (Throwable t){ throw new Error(t); }
  }
  private static MemorySegment wide(Arena arena, String s){ return arena.allocateFrom(JAVA_CHAR, (s+"\0").toCharArray()); }
}
