package realSourceOracle;

import java.nio.file.Path;
import java.util.List;

import tools.Fs;
import tools.SourceOracle;
import userMessages.Report;

public final class RealSourceOracleWithZip implements SourceOracle{
  private final List<Ref> allFiles;
  public RealSourceOracleWithZip(Path root){ this(root, Since.anyTime); }
  public RealSourceOracleWithZip(Path root, Since since){
    if (!Fs.isDirectory(root)){ throw Report.rootNotDirectory(); }
    if (root.toAbsolutePath().getParent() == null){ throw Fs.onSymbolicLink.apply(root); }
    allFiles= new BuildWithZip(root, since).build();
  }
  @Override public List<Ref> allFiles(){ return allFiles; }
}
