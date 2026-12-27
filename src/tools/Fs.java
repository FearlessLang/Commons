package tools;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.CopyOption;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.spi.ToolProvider;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import offensiveUtils.Require;
import utils.Bug;
import utils.Join;
import utils.Push;

public final class Fs{
  // ASCII whitelist
  public static final String allowed=
    "0123456789" +
    "abcdefghijklmnopqrstuvwxyz" +
    "ABCDEFGHIJKLMNOPQRSTUVWXYZ" +
    "+-*/=<>,.;:()[]{}" +
    "`'\"!?@#$%^&_|~\\" +
    " \n";
  public static final int maxExtSeg= 16;
  public static boolean isExtSegChar(char c){ return (c>='a' && c<='z') || (c>='0' && c<='9'); }
  public static boolean isExtSeg(String s){
    return !s.isEmpty() && s.length()<=maxExtSeg && s.chars().allMatch(c -> isExtSegChar((char)c));
  }
  public static final Set<String> winReserved= Set.of(
    "con", "prn", "aux", "nul",
    "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
    "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
  );
  private static final Pattern capitals= Pattern.compile("^(_*[a-z])|_([a-z])");
  public static String capFirst(String s){
    return capitals.matcher(s).replaceAll(r -> (r.group(1)==null ? r.group(2) : r.group(1)).toUpperCase(Locale.ROOT));
  }
  private static final Pattern upper= Pattern.compile("[A-Z]");
  public static Optional<String> fileNameOfType(String type){
    var res= upper.matcher(type).replaceAll(r -> "_"+r.group().toLowerCase(Locale.ROOT)).substring(1);
    return Optional.of(res).filter(r -> r.matches("[a-z_][a-z0-9_]*") && capFirst(r).equals(type));
  }
  public static Function<Path,RuntimeException> onSymbolicLink= p -> new IllegalArgumentException(
    "\""+p+"\" is a symbolic link/junction/mount point; Fs does not read, write, copy or delete through symbolic links/junctions/mount points.");
  private static Path noLink(Path p){
    if (isLink(p)){ throw onSymbolicLink.apply(p); }
    return p;
  }
  public static boolean isLink(Path p){
    try{ return isLink(p, Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)); }
    catch (IOException _){ return false; }
  }
  // On Windows a junction or a drive mounted in a folder is a reparse point (isOther) that resolves elsewhere, or nowhere.
  // A OneDrive placeholder is a reparse point too, but it resolves to itself.
  public static boolean isLink(Path p, BasicFileAttributes a){
    if (a.isSymbolicLink()){ return !isJlinkLegalNotice(p); }
    if (!isWindows()){ return a.isDirectory() && isMountPoint(p); }
    if (!a.isOther()){ return false; }
    try{ return !p.toRealPath().equals(p.toAbsolutePath().getParent().toRealPath().resolve(p.getFileName())); }
    catch (IOException _){ return true; }
  }
  private static boolean isMountPoint(Path p){
    var parent= p.toAbsolutePath().getParent();
    if (parent == null || p.getFileSystem() != FileSystems.getDefault()){ return false; }
    if (isMac()){ return !of(() -> Files.getFileStore(p)).equals(of(() -> Files.getFileStore(parent))); }
    var real= of(parent::toRealPath).resolve(p.getFileName());
    return mountInfo().anyMatch(f -> mountPath(f[4]).equals(real));
  }
  public static Stream<String[]> mountInfo(){
    return new String(of(() -> Files.readAllBytes(Path.of("/proc/self/mountinfo"))), StandardCharsets.ISO_8859_1).lines().map(l -> l.split(" "));
  }
  public static Path mountPath(String field){
    var res= new ByteArrayOutputStream();
    for (var i= 0; i<field.length(); i += 1){
      var octal= field.charAt(i)=='\\' && i+3<field.length();
      res.write(octal ? Integer.parseInt(field.substring(i+1, i+4), 8) : field.charAt(i));
      if (octal){ i += 3; }
    }
    return PathBytes.path(res.toByteArray());
  }
  // Whitelisted link: on Linux and macOS jlink writes the legal notices of every module but java.base
  // as links legal/<module>/<name> -> ../java.base/<name>, so runtime images and app images hold them.
  private static boolean isJlinkLegalNotice(Path p){
    return of(() -> Files.readSymbolicLink(p)).equals(Path.of("..", "java.base", p.getFileName().toString()));
  }
  public static boolean exists(Path p){ return Files.exists(noLink(p)); }
  public static boolean notExists(Path p){ return Files.notExists(noLink(p)); }
  public static boolean isDirectory(Path p){ return Files.isDirectory(noLink(p)); }
  public static boolean isRegularFile(Path p){ return Files.isRegularFile(noLink(p)); }
  public static byte[] readAllBytes(Path p) throws IOException{ return Files.readAllBytes(noLink(p)); }
  public static InputStream newInputStream(Path p) throws IOException{ return Files.newInputStream(noLink(p)); }
  public static Path write(Path p, byte[] bytes, OpenOption... os) throws IOException{ return Files.write(noLink(p), bytes, os); }
  public static Path writeString(Path p, CharSequence text, OpenOption... os) throws IOException{ return Files.writeString(noLink(p), text, os); }
  public static Path move(Path from, Path to, CopyOption... os) throws IOException{ return Files.move(noLink(from), noLink(to), os); }
  public static void delete(Path p) throws IOException{ Files.delete(noLink(p)); }
  public static boolean deleteIfExists(Path p) throws IOException{ return Files.deleteIfExists(noLink(p)); }
  public static Path createDirectories(Path p) throws IOException{ return Files.createDirectories(noLink(p)); }
  public static Stream<Path> list(Path p) throws IOException{ return Files.list(noLink(p)).map(Fs::noLink); }
  public static long size(Path p) throws IOException{ return Files.size(noLink(p)); }
  public static FileTime getLastModifiedTime(Path p) throws IOException{ return Files.getLastModifiedTime(noLink(p)); }
  public static Path setLastModifiedTime(Path p, FileTime t) throws IOException{ return Files.setLastModifiedTime(noLink(p), t); }
  public static FileStore getFileStore(Path p) throws IOException{ return Files.getFileStore(noLink(p)); }
  public static FileChannel openChannel(Path p, OpenOption... os) throws IOException{ return FileChannel.open(noLink(p), os); }
  public static WatchKey watch(Path dir, WatchService w, WatchEvent.Kind<?>... kinds) throws IOException{ return noLink(dir).register(w, kinds); }
  public static void ensureDir(Path p){ ofV(() -> createDirectories(p)); }
  public static void cleanDirContents(Path p){
    reqDir(p, "cleaning");
    opened(p);
    var xs= walk(p, s -> s
      .filter(x -> !x.equals(p))
      .sorted(Comparator.reverseOrder())
      .toList()
    );
    xs.forEach(x -> ofV(() -> forceDelete(x)));
  }
  private static void opened(Path folder){
    if (isWindows()){ return; }
    ofV(() -> {
      var all= Files.getPosixFilePermissions(folder, LinkOption.NOFOLLOW_LINKS);
      if (all.addAll(EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE))){ Files.setPosixFilePermissions(folder, all); }
      try (var s= Files.list(folder)){ s.filter(e -> Files.isDirectory(e, LinkOption.NOFOLLOW_LINKS)).forEach(Fs::opened); }
    });
  }
  private static void forceDelete(Path p) throws IOException{
    if (isWindows()){ Files.setAttribute(p, "dos:readonly", false, LinkOption.NOFOLLOW_LINKS); }
    for (int attempt= 0; ; attempt += 1){
      try{ Files.deleteIfExists(p); return; }
      catch (AccessDeniedException e){
        if (!isWindows() || attempt>=9){ throw e; }
        if (attempt == 0){ System.gc(); }
        sleepBriefly();
      }
    }
  }
  private static void sleepBriefly(){
    try{ Thread.sleep(25); }
    catch (InterruptedException _){ Thread.currentThread().interrupt(); }
  }
  public static void writeUtf8(Path file, String content){
    ensureDir(file.toAbsolutePath().getParent());
    ofV(() -> writeString(file, content));
  }
  public static String readUtf8(Path file){ return of(() -> Files.readString(noLink(file))); }
  public static void copyTree(Path from, Path to){
    var srcs= walk(from, Stream::toList);
    srcs.forEach(src -> ofV(() -> copyOne(from, noLink(to), src)));
  }
  private static void copyOne(Path fromRoot, Path toRoot, Path src) throws IOException{
    var rel= fromRoot.relativize(src);
    var dst= noLink(toRoot.resolve(rel));
    if (Files.isDirectory(src)){ Files.createDirectories(dst); return; }
    Files.createDirectories(dst.getParent());
    Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
  }
  public static long lastModified(Path file){
    try{ return getLastModifiedTime(file).toMillis(); }
    catch (NoSuchFileException _){ return -1; }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  // Writes (overwriting if needed) and guarantees mtime > minExclusiveMillis. Returns the actual mtime.
  public static long writeUtf8(Path file, String content, long minExclusiveMillis){
    for (;;){
      writeUtf8(file, content);
      var m= lastModified(file);
      if (m > minExclusiveMillis){ return m; }
      try{ Thread.sleep(10); }
      catch (InterruptedException e){ Thread.currentThread().interrupt(); throw Bug.of(e); }
    }
  }
  public static void reqDir(Path p, String what){ Require.check(isDirectory(p), "Expected a directory for "+what+": "+p); }
  public static void cleanDir(Path p){
    if (!exists(p)){ ensureDir(p); return; }
    cleanDirContents(p);
  }
  public static void rmTree(Path p){
    if (isDirectory(p)){ cleanDirContents(p); }
    ofV(() -> Files.deleteIfExists(p));
  }
  public static void copyFresh(Path from, Path to){
    rmTree(to);
    copyTree(from, to);
  }
  public static String runTool(String tool, List<String> args){
    var tp= ToolProvider.findFirst(tool).orElseThrow();
    var baos= new ByteArrayOutputStream();
    var ps= new PrintStream(baos, true, StandardCharsets.UTF_8);
    var rc= tp.run(ps, ps, args.toArray(String[]::new));
    var out= baos.toString(StandardCharsets.UTF_8);
    checkTool(tool, rc, args, out);
    return out;
  }
  static void checkTool(String tool, int rc, List<String> args, String out){
    Require.check(rc == 0,
      "Tool error: "+tool
      +"\nExit code: "+rc
      +"\nArgs:\n"+Join.of(args, "", "\n", "", "")
      +"\nOutput length: "+out.length()
      +"\nOutput:\n<<<\n"+out+"\n>>>");
  }
  //Platform primitives do what their specification says: /run/systemd/system exists exactly when systemd is the init, and then the user session has a systemd user manager.
  //systemd-run from version 254 can replace ${NAME} and $NAME in the arguments of the command, and newer versions do so unless told not to; older versions never replace and do not know the option.
  private static final class OwnScope{
    static final List<String> prefix= isLinux() && Files.isDirectory(Path.of("/run/systemd/system")) ? of() : List.of();
    private static List<String> of(){
      var version= new String(Fs.of(() -> new ProcessBuilder("systemd-run", "--version").start().getInputStream().readAllBytes()), StandardCharsets.UTF_8);
      var literal= Integer.parseInt(version.split("[^0-9]+")[1]) < 254 ? List.of("--") : List.of("--expand-environment=no", "--");
      return Push.<String>of(List.of("systemd-run", "--user", "--scope", "--quiet", "--collect"), literal);
    }
  }
  public static ProcessBuilder processBuilder(List<String> cmd){
    var pb= new ProcessBuilder(Push.of(OwnScope.prefix, cmd));
    //The launcher marks the process it starts with _JPACKAGE_ variables; a launcher started by
    //that process inherits them, takes itself for that process, and ends with 1.
    pb.environment().keySet().removeIf(k -> k.startsWith("_JPACKAGE_"));
    return pb;
  }
  ///Returns the filename with extension (the substring after the last '/').
  public static String fileNameWithExtension(String s){
    var res= s.substring(lastSlashIndex(s) + 1);
    assert !res.isEmpty();
    return res;
  }
  /// Returns the filename without the extension. Example: "fear:/a/b/c.tar.gz" -> "c"
  public static String fileNameWithoutExtension(String s){
    var slash= lastSlashIndex(s);
    var dot= s.indexOf('.', slash + 1); // first dot after last slash
    assert dot>slash+1 && dot+1<s.length();
    return s.substring(slash + 1, dot);
  }
  public static String removeFileNameAllowTop(String s){
    var i= s.lastIndexOf('/');
    if (i == -1){ return ""; }
    var j= s.indexOf(":/");
    return i==j+1 ? s.substring(0, i + 1) : s.substring(0, i);
  }
  private static int lastSlashIndex(String s){
    var i= s.lastIndexOf('/');
    assert i>=0 && i+1<s.length();
    return i;
  }
  public static boolean isWindows(){ return osName().contains("win"); }
  public static boolean isMac(){ return osName().contains("mac"); }
  public static boolean isLinux(){ return osName().contains("linux"); }
  private static String osName(){ return System.getProperty("os.name").toLowerCase(Locale.ROOT); }
  public interface RunVoid{ void run() throws IOException; }
  public interface Run<T>{ T run() throws IOException; }
  public interface WalkVoid{ void walk(Stream<Path> p) throws IOException; }
  public interface Walk<T>{ T walk(Stream<Path> p) throws IOException; }
  public static void ofV(RunVoid f){
    try{ f.run(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  public static <T> T of(Run<T> f){
    try{ return f.run(); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  private static boolean noLink(Path p, BasicFileAttributes a){
    if (isLink(p, a)){ throw onSymbolicLink.apply(p); }
    return true;
  }
  public static void walkV(Path p, WalkVoid f){
    try (var s= Files.find(p, Integer.MAX_VALUE, Fs::noLink)){ f.walk(s); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  public static <T> T walk(Path p, Walk<T> f){
    try (var s= Files.find(p, Integer.MAX_VALUE, Fs::noLink)){ return f.walk(s); }
    catch (IOException e){ throw new UncheckedIOException(e); }
  }
  public static void copyTreeFlat(Path from, Path to){
    var files= walk(from, s -> s
      .filter(Files::isRegularFile)
      .toList()
    );
    var duplicates= files.stream()
      .collect(Collectors.groupingBy(p -> p.getFileName().toString()))
      .entrySet().stream()
      .filter(e -> e.getValue().size() > 1)
      .toList();
    Require.check(duplicates.isEmpty(), "Expected distinct file names to flatten "+from+" into "+to+", found:\n"+duplicates);
    ensureDir(to);
    files.forEach(src -> ofV(() -> Files.copy(src, noLink(to.resolve(src.getFileName().toString())), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)));
  }
}