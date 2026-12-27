package realSourceOracle;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import tools.Fs;
import tools.SourceOracle;
import userMessages.Report;

public final class RealSourceOracleWithZip implements SourceOracle{
  private final List<Ref> allFiles;
  private final Map<URI,Ref> byUri;
  public RealSourceOracleWithZip(Path root){ this(root, Since.anyTime); }
  public RealSourceOracleWithZip(Path root, Since since){
    if (!Fs.isDirectory(root)){ throw Report.rootNotDirectory(); }
    if (root.toAbsolutePath().getParent() == null){ throw Fs.onSymbolicLink.apply(root); }
    allFiles= new BuildWithZip(root, since).build();
    byUri= allFiles.stream().collect(Collectors.toUnmodifiableMap(r -> r.fearURI().normalize(), r -> r));
  }
  @Override public List<Ref> allFiles(){ return allFiles; }
  @Override public String loadString(URI uri){ return byUri.get(uri).loadString(); }
}
