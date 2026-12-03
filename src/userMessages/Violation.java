package userMessages;

import static userMessages.UserError.die;
import static userMessages.UserError.path;

import java.nio.file.Path;
import java.util.List;

/// Violation: Fearless can no longer do its safe job.
/// Not necessarily a bad actor. An operating system that does not offer a service we
/// need, a folder we cannot own, a packaged runtime that fails, and our own generated
/// files changed under us are all the same thing from here: we cannot keep the
/// promise, so we stop rather than continue on an unknown footing.
/// The counterpart is Report, for what the user gave us and can change.
public final class Violation{
  //-- the pieces of text that more than one message needs, written once
  public static String freshCopyThenReport(){ return """
Replace this Fearless folder with a fresh copy.
If this keeps happening, report the problem.
""";
  }
  //-- how this copy of Fearless was started
  public static UserError mustUseLauncher(){ return die(
    "Fearless has been started without using its launcher.",
    "Do not start fearless directly from the Jars."
  );}
  //-- the operating system does not provide a service we need
  public static UserError unsupportedOperatingSystem(){
    return new UserError("""
Fearless does not know this operating system.

Fearless runs on Windows, macOS and Linux.

The operating system reported itself as:
%s""".formatted(path(System.getProperty("os.name", "<not reported>"))));
  }
  //Fearless asks the operating system for English so that the failures it reports back
  //to us are text we can recognise. Without it we cannot tell one failure from another.
  public static UserError couldNotForceEnglish(String what, Throwable cause){
    return new UserError("""
Fearless could not set its own language.

Fearless asks the operating system to report failures in English, so that
it can recognise them and explain them to you. This request failed:
%s

%s""".formatted(path(what), freshCopyThenReport()), cause);
  }
  public static UserError couldNotForceEnglish(String what){ return couldNotForceEnglish(what, null); }
  //-- the packaged runtime, or this copy of Fearless, is damaged
  public static UserError cacheMissingBaseApiFile(Path apiJson){
    return new UserError("""
Fearless could not load the API of its own standard library.

This copy of Fearless should already have this file:
%s

%s""".formatted(
        path(apiJson.toString()),
        freshCopyThenReport()
      ));
  }
}
