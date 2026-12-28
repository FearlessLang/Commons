package tools;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import utils.Push;

public record ChildJvm(Process p, Thread pump, List<String> cmd){
  public static final String lifelineKey= "fearless.parentLifeline";
  public static final String lifelineValue= "stdin";
  public static final List<String> rootLocale= List.of("-Duser.language=", "-Duser.country=", "-Duser.script=", "-Duser.variant=", "-Dfile.encoding=UTF-8", "-Dstdin.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8");
  public static ChildJvm start(List<String> args, Consumer<String> out){ return start(args, Map.of(), out); }
  public static ChildJvm start(List<String> args, Map<String,String> env, Consumer<String> out){
    var cmd= Push.of(List.of(List.<String>of(Path.of(System.getProperty("java.home"), "bin", Fs.isWindows() ? "java.exe" : "java").toString(), "-ea", "-Xss16m", "-D"+lifelineKey+"="+lifelineValue), rootLocale, args));
    var pb= Fs.processBuilder(cmd);
    pb.environment().keySet().removeAll(List.of("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"));
    pb.environment().putAll(env);
    var p= Fs.of(() -> pb.redirectErrorStream(true).start());
    var pump= new Thread(() -> pumpOutput(p, out), "FearlessJvmOut");
    pump.setDaemon(true);
    pump.start();
    return new ChildJvm(p, pump, cmd);
  }
  public int await() throws InterruptedException{
    var ec= p.waitFor();
    pump.join();
    return ec;
  }
  /// Writes one line on the standard input of the child: the lifeline, which the child also reads.
  public void send(String line){
    try{ p.getOutputStream().write((line+"\n").getBytes(StandardCharsets.UTF_8)); p.getOutputStream().flush(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  public void kill(){
    p.destroy();
    try{ if (!p.waitFor(200, TimeUnit.MILLISECONDS)){ p.destroyForcibly().waitFor(); } }
    catch (InterruptedException e){ throw new Error(e); }
  }
  //Platform primitives do what their specification says: reading the pipe fails only once `kill` has closed the pipe, so the failure is the end of the output.
  private static void pumpOutput(Process p, Consumer<String> out){
    try (var in= p.getInputStream(); var sink= new Utf8Sink(out)){
      var buf= new byte[8192];
      for (int n; (n = in.read(buf)) != -1; ){ sink.write(buf, 0, n); }
    }
    catch (IOException _){}
  }
  public static void watchParent(){
    if (!lifelineValue.equals(System.getProperty(lifelineKey))){ return; }
    var t= new Thread(ChildJvm::readTillEof, "FearlessParentLifeline");
    t.setDaemon(true);
    t.start();
  }
  private static void readTillEof(){
    try{ while (System.in.read() != -1){} }
    catch (IOException _){}
    Runtime.getRuntime().halt(121);
  }
}
