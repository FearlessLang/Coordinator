module Coordinator{
  requires transitive Commons;
  requires org.junit.jupiter.api;
  requires FearlessFrontend;
  requires java.desktop;
  requires jdk.httpserver;
  requires java.management;
  requires java.compiler;
  exports mainCoordinator;
}
