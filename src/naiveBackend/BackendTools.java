package naiveBackend;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import core.E.Literal;
import core.OtherPackages;

public record BackendTools(String pkgName, List<Literal> decs, OtherPackages other, Map<String,String> autoloadedAssets, Path out, Optional<Path> rt){}
