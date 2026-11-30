package fileSupport;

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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import tools.Fs;
import utils.Bug;
import userMessages.Report;
import userMessages.UserError;
import userMessages.Violation;

// Code to be executed at the very beginning of main.
// Java is forced to Locale.ROOT.
// Windows process UI language is forced to en-US.
// Native C/CRT locale is forced to the invariant C locale; on Linux to C.UTF-8, since Fearless reads text as UTF-8.
// No code will set up thread-specific languages.
// Code should fail instead of gracefully degrading.
//
// Native access is the JDK's own java.lang.foreign (FFM) API, granted by the launcher flag
// --enable-native-access=Commons,Coordinator (tools.JavacTool.javaOptions, added by jpackage)
//
// Symbol sources:
// - setlocale: the C runtime. Linker.nativeLinker().defaultLookup() exposes it on
//   every platform (on Windows the default lookup is the Universal C Runtime,
//   ucrtbase.dll; on POSIX it is libc).
// - SetProcessPreferredUILanguages / GetProcessPreferredUILanguages: kernel32.dll,
//   loaded explicitly, Windows only.
// The two kernel32 downcalls capture GetLastError (Linker.Option.captureCallState),
// so a failure reports the Windows error code instead of just "it failed".
public final class NativeLocaleForcer{
  private static final int maxProcessUiLanguageChars= 1_000;
  private static final String enUs= "en-US";
  private static final Linker linker= Linker.nativeLinker();
  //Fearless reads file names as UTF-8 on every system: on Linux the locale of the process decides it.
  public static void requireUtf8FileNames(){
    var names= System.getProperty("sun.jnu.encoding");
    if (Fs.isLinux() && !names.equals("UTF-8")){ throw Report.fileNamesNotUtf8(names); }
  }
  public static void forceEnglish(){
    Locale.setDefault(Locale.ROOT);
    try{
      if (Fs.isWindows()){ forceWindowsUiLanguage(); setCLocale(0, "C"); return; }//WINDOWS_LC_ALL
      if (Fs.isMac()){ setCLocale(0, "C"); return; }//MACOS_LC_ALL
      if (Fs.isLinux()){ setCLocale(6, "C.UTF-8"); return; }//LINUX_LC_ALL
      throw Violation.unsupportedOperatingSystem();
    }
    catch (UserError e){ throw e; }
    catch (Throwable e){ throw Violation.couldNotForceEnglish("The call into the operating system failed.", e); }
  }
  @SuppressWarnings("restricted")
  public static void nonReparenting(){
    if (System.getenv("SWAYSOCK")==null && System.getenv("HYPRLAND_INSTANCE_SIGNATURE")==null){ return; }
    var setenv= linker.downcallHandle(linker.defaultLookup().findOrThrow("setenv"), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));
    try (var arena= Arena.ofConfined()){ int _= (int)setenv.invokeExact(arena.allocateFrom("_JAVA_AWT_WM_NONREPARENTING"), arena.allocateFrom("1"), 1); }
    catch (Throwable e){ throw Bug.of(e); }
  }
  // char* setlocale(int category, const char* locale);
  // Returns NULL when the request is rejected; per the fail-loudly policy NULL is an Error.
  @SuppressWarnings("restricted")
  private static void setCLocale(int lcAll, String name) throws Throwable{
    var setlocale= linker.downcallHandle(
      linker.defaultLookup().findOrThrow("setlocale"),
      FunctionDescriptor.of(ADDRESS, JAVA_INT, ADDRESS));
    try (var arena= Arena.ofConfined()){
      var res= (MemorySegment)setlocale.invokeExact(lcAll, arena.allocateFrom(name));
      if (MemorySegment.NULL.equals(res)){ throw Violation.couldNotForceEnglish("The C runtime rejected setlocale(LC_ALL, \""+name+"\")"); }
    }
  }
  @SuppressWarnings("restricted")
  private static void forceWindowsUiLanguage() throws Throwable{
    var kernel32= SymbolLookup.libraryLookup("kernel32.dll", Arena.global());
    var captureLastError= Linker.Option.captureCallState("GetLastError");
    // With captureCallState the handle takes one extra LEADING MemorySegment
    // parameter: the buffer Windows's error code is captured into.
    // BOOL SetProcessPreferredUILanguages(DWORD flags, PCZZWSTR languages, PULONG count);
    var set= linker.downcallHandle(
      kernel32.findOrThrow("SetProcessPreferredUILanguages"),
      FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS),
      captureLastError);
    // BOOL GetProcessPreferredUILanguages(DWORD flags, PULONG count, PZZWSTR buffer, PULONG bufferChars);
    var get= linker.downcallHandle(
      kernel32.findOrThrow("GetProcessPreferredUILanguages"),
      FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
      captureLastError);
    try (var arena= Arena.ofConfined()){
      var callState= arena.allocate(Linker.Option.captureStateLayout());
      setUiLanguage(set, arena, callState);
      verifyUiLanguage(get, arena, callState);
    }
  }
  private static void setUiLanguage(MethodHandle set, Arena arena, MemorySegment callState) throws Throwable{
    // The languages argument is a double-null-terminated UTF-16 list. Encoding
    // "en-US\0" and letting allocateFrom append the charset terminator produces
    // exactly "en-US\0\0".
    var languages= arena.allocateFrom(enUs+"\0", StandardCharsets.UTF_16LE);
    var count= arena.allocate(JAVA_INT);
    var ok= (int)set.invokeExact(callState, 8/*MUI_LANGUAGE_NAME*/, languages, count);
    if (ok == 0){ throw Violation.couldNotForceEnglish("Windows rejected the process UI language call (GetLastError="+lastError(callState)+")"); }
    if (count.get(JAVA_INT, 0) != 1){ throw Violation.couldNotForceEnglish("Windows accepted process UI language call but did not set exactly one language"); }
  }
  private static void verifyUiLanguage(MethodHandle get, Arena arena, MemorySegment callState) throws Throwable{
    var count= arena.allocate(JAVA_INT);
    var buffer= arena.allocate(JAVA_CHAR, maxProcessUiLanguageChars);
    var bufferChars= arena.allocateFrom(JAVA_INT, maxProcessUiLanguageChars);
    var ok= (int)get.invokeExact(callState, 8/*MUI_LANGUAGE_NAME*/, count, buffer, bufferChars);
    if (ok == 0){
      throw Violation.couldNotForceEnglish("Windows process UI language read failed (GetLastError="+lastError(callState)+")");
    }
    var languages= parseDoubleNullTerminatedUtf16(buffer);
    if (languages.size()==1 && languages.getFirst().equals(enUs)){ return; }
    throw Violation.couldNotForceEnglish("Fearless set the Windows process UI language to en-US, but Windows reported the language as "+languages+" instead");
  }
  private static int lastError(MemorySegment callState){
    return (int)Linker.Option.captureStateLayout().varHandle(MemoryLayout.PathElement.groupElement("GetLastError")).get(callState, 0L);
  }
  private static List<String> parseDoubleNullTerminatedUtf16(MemorySegment wideList){
    var res= new ArrayList<String>();
    var offset= 0L;
    while (true){
      var s= wideList.getString(offset, StandardCharsets.UTF_16LE);//reads up to the next null terminator
      if (s.isEmpty()){ return res; }//the empty string is the list terminator
      res.add(s);
      offset += (s.length()+1)*2L;//chars plus terminator, two bytes each
    }
  }
}
