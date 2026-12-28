package naiveBackend;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import core.E.Literal;
import core.OtherPackages;
import realSourceOracle.SourceOracleWithAutoload.Triple;

public record BackendTools(String pkgName, List<Literal> decs, OtherPackages other, Map<String,Triple> autoloadedAssets, Path out, Optional<Path> rt){}
