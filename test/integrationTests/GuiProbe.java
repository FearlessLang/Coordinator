package integrationTests;

import java.awt.EventQueue;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.LongStream;

import javax.management.ObjectName;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;

public final class GuiProbe{
  static final List<Integer> lengths= List.of(10240, 81920);
  static final Pattern row= Pattern.compile("\\s*\\d+:\\s+(\\d+)\\s+\\d+\\s+(\\S+).*");
  public static void premain(String mode){
    var t= new Thread(() -> run(mode), "GuiProbe");
    t.setDaemon(true);
    t.start();
  }
  static void run(String mode){
    CompletableFuture.delayedExecutor(5, TimeUnit.MINUTES).execute(() -> Runtime.getRuntime().halt(3));
    try{
      if (mode.equals("picks")){ picks(Path.of(System.getProperty("probe.tmp"))); return; }
      var frame= frame();
      if (mode.equals("tiles")){ tiles(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("tabs")){ tabs(frame); }
      else if (mode.equals("details")){ details(frame); }
      else if (mode.equals("card")){ card(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("scrolled")){ scrolled(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("ends")){ ends(); }
      else if (mode.equals("compiles")){ compiles(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("pointer")){ pointer(frame); }
      else if (mode.equals("hold")){ dragLeft(frame, 40); }
      else if (mode.equals("flick")){ dragLeft(frame, 0); }
      else if (mode.equals("clipped")){ clipped(frame); }
      else if (mode.equals("divider")){ divider(frame); }
      else if (mode.equals("sideways")){ resized(frame, true); }
      else if (mode.equals("upwards")){ resized(frame, false); }
      else if (mode.equals("presses")){ presses(frame); }
      else if (mode.equals("activated")){ activated(frame); }
      else if (mode.equals("kept")){ kept(frame); }
      else if (mode.equals("half")){ half(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("cut")){ cut(frame, Path.of(System.getProperty("probe.tmp"))); }
      else if (mode.equals("typed")){ key(frame, KeyEvent.VK_X, 'x', 0); texts(frame); }
      else if (mode.equals("selected")){ selected(frame); }
      else if (mode.equals("dropped")){ dropped(frame); }
      else if (mode.equals("boxes")){ boxes(frame); }
      else if (mode.equals("returned")){ returned(frame); }
      else if (mode.equals("menu")){ menu(frame); }
      else if (mode.equals("hovered")){ hovered(frame); }
      else if (mode.equals("titles")){ titles(frame); }
      else if (mode.equals("opened")){ opened(frame); }
      else if (mode.equals("edits")){ editKeys(frame); }
      else{
        Thread.sleep(1000);
        EventQueue.invokeAndWait(() -> measure(mode, frame));
      }
      System.out.flush();
      method(frame, "closeRequest").invoke(frame);
    }
    catch (Throwable t){
      t.printStackTrace();
      Runtime.getRuntime().halt(3);
    }
  }
  static Object frame() throws ReflectiveOperationException, InterruptedException{
    while (true){
      for (var w : Window.getWindows()){
        if (!w.getClass().getName().equals("_base.Stage$Win") || !w.isShowing()){ continue; }
        var owner= get(method(w, "stage").invoke(w), "owner");
        if ((boolean) get(owner, "started")){ return owner; }
      }
      Thread.sleep(100);
    }
  }
  static void measure(String mode, Object frame){
    try{
      var render= MethodHandles.lookup().unreflect(method(frame, "render")).asType(MethodType.methodType(void.class, Object.class));
      if (mode.equals("alloc")){ alloc(render, frame); return; }
      if (mode.equals("icon")){ icon(); return; }
      if (mode.equals("below")){ below(frame); return; }
      if (mode.equals("caret")){ caret(frame); return; }
      if (mode.equals("lines")){ lines(frame); return; }
      type(render, frame);
    }
    catch (Throwable t){ throw new Error(t); }
  }
  static void tiles(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    while (!Files.readString(tmp.resolve("log.txt")).contains("Packages Name(a)\n")){ Thread.sleep(20); }
    click(frame, "b");
    Files.createFile(tmp.resolve("go"));
    drained(frame);
  }
  static void activated(Object frame) throws Exception{
    Thread.sleep(1000);
    drained(frame);
    System.out.println("GuiProbe start");
    var w= (Window) get(get(frame, "stage"), "f");
    var replaced= new WindowEvent(new Window(w), WindowEvent.WINDOW_LOST_FOCUS);
    var lost= new WindowEvent(w, WindowEvent.WINDOW_LOST_FOCUS);
    var gained= new WindowEvent(w, WindowEvent.WINDOW_GAINED_FOCUS);
    EventQueue.invokeAndWait(() -> List.of(lost, gained, gained, replaced, gained, lost, gained).forEach(e -> focus(w, e)));
    drained(frame);
  }
  static void focus(Window w, WindowEvent e){
    for (var l : w.getWindowFocusListeners()){
      if (e.getID() == WindowEvent.WINDOW_LOST_FOCUS){ l.windowLostFocus(e); }
      else{ l.windowGainedFocus(e); }
    }
  }
  static void shown(Object frame, String... texts) throws Exception{
    var seen= new boolean[1];
    while (!seen[0]){
      Thread.sleep(20);
      EventQueue.invokeAndWait(() -> {
        try{
          seen[0] = true;
          for (var t : texts){ seen[0] &= button(get(frame, "top"), t).isPresent(); }
        }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
  }
  static void half(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    outputWhen(frame, a -> ((StringBuilder) get(a, "buf")).toString().endsWith("hello\n"));
    still(frame);
    var at= new Point[1];
    EventQueue.invokeAndWait(() -> {
      try{ at[0] = pressed(frame, "Clear").orElseThrow(); }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    Files.createFile(tmp.resolve("go"));
    activate(frame);
    shown(frame, "code, busy", "Terminate");
    drained(frame);
    EventQueue.invokeAndWait(() -> {
      try{ released(frame, at[0]); }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    outputWhen(frame, a -> ((StringBuilder) get(a, "buf")).isEmpty());
    System.out.println("GuiProbe cleared");
  }
  static void activate(Object frame) throws Exception{
    var w= (Window) get(get(frame, "stage"), "f");
    EventQueue.invokeAndWait(() -> List.of(WindowEvent.WINDOW_LOST_FOCUS, WindowEvent.WINDOW_GAINED_FOCUS).forEach(id -> focus(w, new WindowEvent(w, id))));
  }
  static void card(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    for (var item : List.of("data", "Delete cache", "Forget")){
      shown(frame, "code  \u25BE");
      still(frame);
      click(frame, "code  \u25BE");
      choose(frame, 0, item);
      if (item.equals("Forget")){ choose(frame, 1, "Yes, forget it"); }
      drained(frame);
    }
    var asked= Files.readString(tmp.resolve("log.txt")).lines().filter("RefreshCache"::equals).count();
    activate(frame);
    while (Files.readString(tmp.resolve("log.txt")).lines().filter("RefreshCache"::equals).count() == asked){ Thread.sleep(20); }
  }
  static void choose(Object frame, int menu, String text) throws Exception{
    var done= new boolean[1];
    while (!done[0]){
      Thread.sleep(20);
      EventQueue.invokeAndWait(() -> {
        try{
          var menus= get(frame, "menus");
          var open= (List<?>) get(menus, "open");
          if (open.size() <= menu){ return; }
          var items= (List<?>) get(method(open.get(menu), "menu").invoke(open.get(menu)), "items");
          for (int i= 0; i < items.size(); i += 1){
            if (items.get(i) == null || !get(items.get(i), "text").equals(text)){ continue; }
            method(menus, "choose", int.class, int.class).invoke(menus, menu, i);
            done[0] = true;
            return;
          }
        }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
  }
  static void cut(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    outputWhen(frame, a -> !(boolean) get(frame, "layoutDirty") && ((StringBuilder) get(a, "buf")).toString().endsWith("line 15000\n"));
    view(frame, 95);
    Files.createFile(tmp.resolve("go"));
    outputWhen(frame, a -> !(boolean) get(frame, "layoutDirty") && ((StringBuilder) get(a, "buf")).toString().endsWith("line 21000\n[ended]\n"));
    view(frame, 100);
    outputWhen(frame, a -> { System.out.println("GuiProbe start removed: "+(((StringBuilder) get(a, "buf")).indexOf("line 1\n") < 0)); return true; });
  }
  static void kept(Object frame) throws Exception{
    click(frame, "keep 90");
    drained(frame);
    view(frame, 100);
    view(frame, 50);
    click(frame, "keep 60");
    drained(frame);
    view(frame, 100);
    click(frame, "keep 3");
    drained(frame);
    view(frame, 100);
  }
  static void view(Object frame, int percent) throws Exception{
    outputWhen(frame, a -> {
      if ((boolean) get(frame, "layoutDirty")){ return false; }
      int y= (int) get(a, "scrollY")*percent/100;
      var line= ((List<?>) get(a, "lines")).get((int) method(a, "lineAt", int.class).invoke(a, y));
      if (percent < 100){
        method(a, "moveTo", int.class, boolean.class).invoke(a, method(line, "start").invoke(line), false);
        method(a, "moveTo", int.class, boolean.class).invoke(a, method(line, "end").invoke(line), true);
        method(a, "scrollTo", int.class, int.class).invoke(a, 0, y);
      }
      int start= (int) method(line, "start").invoke(line);
      var buf= (StringBuilder) get(a, "buf");
      int end= buf.indexOf("\n", start);
      System.out.println("GuiProbe top ["+buf.substring(start, end < 0 ? buf.length() : end)+"], above "+(y - (int) method(line, "y").invoke(line))+", below "+((int) method(a, "maxScrollY").invoke(a) - y)
        +", selected ["+buf.substring((int) method(a, "selA").invoke(a), (int) method(a, "selB").invoke(a))+"]");
      return true;
    });
  }
  static void compiles(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    shown(frame, "code, compiling  \u25BE", "Terminate");
    System.out.println("GuiProbe compiling");
    Files.createFile(tmp.resolve("go"));
    shown(frame, "code  \u25BE", "Compile");
    System.out.println("GuiProbe ended");
  }
  static void scrolled(Object frame, Path tmp) throws Exception{
    click(frame, "a");
    outputWhen(frame, a -> {
      var ready= !(boolean) get(frame, "layoutDirty") && ((StringBuilder) get(a, "buf")).toString().endsWith("line 100\n");
      if (ready){ method(a, "scrollTo", int.class, int.class).invoke(a, 0, 0); }
      return ready;
    });
    Files.createFile(tmp.resolve("go"));
    while (Files.readAllLines(tmp.resolve("log.txt")).stream().filter("Packages Name(a)"::equals).count() < 2){ Thread.sleep(20); }
    drained(frame);
    outputWhen(frame, a -> {
      if ((boolean) get(frame, "layoutDirty")){ return false; }
      System.out.println("GuiProbe "+get(a, "scrollY"));
      return true;
    });
  }
  interface Ready{ boolean test(Object area) throws ReflectiveOperationException; }
  static void outputWhen(Object frame, Ready r) throws Exception{
    var done= new boolean[1];
    while (!done[0]){
      Thread.sleep(20);
      EventQueue.invokeAndWait(() -> {
        try{
          var areas= new ArrayList<Object>();
          edits(get(frame, "top"), areas);
          done[0] = !areas.isEmpty() && r.test(areas.getFirst());
        }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
  }
  static void drained(Object frame) throws Exception{
    var done= new CountDownLatch(1);
    var queue= get(get(frame, "guiRun"), "queue");
    var task= Class.forName("_base.MF$7$1", true, queue.getClass().getClassLoader());
    var submit= method(queue, "submit", task);
    submit.invoke(queue, Proxy.newProxyInstance(task.getClassLoader(), new Class<?>[]{ task }, (_, _, _) -> { done.countDown(); return null; }));
    done.await();
  }
  static void pointer(Object frame) throws Exception{
    EventQueue.invokeAndWait(() -> {
      try{
        send(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, 200, 100);
        send(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, 100, 100);
        send(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, -100, 100);
        send(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, 10, 5);
        send(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, 10, 5);
        send(frame, "mouseMoved", MouseEvent.MOUSE_MOVED, 0, 390, 100);
        send(frame, "mouseExited", MouseEvent.MOUSE_EXITED, 0, 420, 110);
      }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    drained(frame);
  }
  static void sendOnEdt(Object frame, String method, int id, int modifiers, int x, int y) throws Exception{
    EventQueue.invokeAndWait(() -> {
      try{ send(frame, method, id, modifiers, x, y); }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    drained(frame);
  }
  static void dragLeft(Object frame, int held) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    var a= areas.getFirst();
    var c= (JComponent) get(a, "component");
    var line= (Rectangle) method(a, "caretRect").invoke(a);
    var at= SwingUtilities.convertPoint(c, line.x, line.y + line.height/2, (JComponent) get(get(frame, "top"), "component"));
    sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y);
    sendOnEdt(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, 2, at.y);
    for (int i= 0; i < held; i += 1){ Thread.sleep(50); drained(frame); }
    sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, 2, at.y);
    System.out.println("GuiProbe "+((StringBuilder) get(a, "buf")).substring((int) method(a, "selA").invoke(a), (int) method(a, "selB").invoke(a)).replace("\n", "/"));
  }
  static void divider(Object frame) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    var c= (JComponent) get(areas.getFirst(), "component");
    var at= SwingUtilities.convertPoint(c, 50, c.getHeight() + 2, (JComponent) get(get(frame, "top"), "component"));
    sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y);
    sendOnEdt(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y + 100);
    sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, at.x, at.y + 100);
    while ((boolean) get(frame, "layoutDirty")){ Thread.sleep(20); }
    EventQueue.invokeAndWait(() -> {
      try{ below(frame); }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
  }
  static void resized(Object frame, boolean sideways) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    var a= areas.getFirst();
    for (int from : List.of(0, 333, 1_000_000)){
      EventQueue.invokeAndWait(() -> {
        try{ method(a, "scrollTo", int.class, int.class).invoke(a, 0, from); }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
      var seen= new ArrayList<>(List.of(lastWord(frame, a)));
      for (int by : List.of(-60, 60)){ drag(frame, a, sideways ? by : 0, sideways ? 0 : by); seen.add(lastWord(frame, a)); }
      System.out.println("GuiProbe "+String.join(" ", seen));
    }
  }
  static void drag(Object frame, Object a, int dx, int dy) throws Exception{
    var c= (JComponent) get(a, "component");
    var at= SwingUtilities.convertPoint(c, dx == 0 ? 50 : c.getWidth() + 2, dy == 0 ? 50 : c.getHeight() + 2, (JComponent) get(get(frame, "top"), "component"));
    sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y);
    for (int i= 1; i <= 20; i += 1){
      sendOnEdt(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, at.x + dx*i/20, at.y + dy*i/20);
      while ((boolean) get(frame, "layoutDirty")){ Thread.sleep(5); }
    }
    sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, at.x + dx, at.y + dy);
  }
  static String lastWord(Object frame, Object a) throws Exception{
    while ((boolean) get(frame, "layoutDirty")){ Thread.sleep(5); }
    var res= new String[1];
    EventQueue.invokeAndWait(() -> {
      try{
        int i= (int) method(a, "lineAt", int.class).invoke(a, (int) get(a, "scrollY") + (int) method(a, "viewH").invoke(a) - 1);
        var line= ((List<?>) get(a, "lines")).get(i);
        var words= ((StringBuilder) get(a, "buf")).substring(0, (int) method(line, "end").invoke(line)).strip().split("\\s+");
        res[0] = words[words.length - 1];
      }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    return res[0];
  }
  static void clipped(Object frame) throws Exception{
    for (int end : List.of(40, 90)){
      sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, 30, 40);
      sendOnEdt(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, 30, end);
      sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, 30, end);
      System.out.println("released at "+end);
    }
  }
  static void presses(Object frame) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    var a= areas.getFirst();
    var c= (JComponent) get(a, "component");
    for (int i= 0; i <= ((StringBuilder) get(a, "buf")).length(); i += 1){
      int offset= i;
      EventQueue.invokeAndWait(() -> {
        try{ method(a, "moveTo", int.class, boolean.class).invoke(a, offset, false); }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
      var drawn= (Rectangle) method(a, "caretRect").invoke(a);
      var at= SwingUtilities.convertPoint(c, drawn.x, drawn.y + drawn.height/2, (JComponent) get(get(frame, "top"), "component"));
      sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y);
      sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, at.x, at.y);
      int far= Math.abs(((Rectangle) method(a, "caretRect").invoke(a)).x - drawn.x);
      if (far > 1){ System.out.println("GuiProbe a press on the caret of offset "+i+" moves the caret to offset "+get(a, "caret")+", "+far+" virtual pixels away"); }
    }
    System.out.println("GuiProbe each offset is pressed");
  }
  static void caret(Object frame) throws ReflectiveOperationException{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    for (var a : areas){
      var c= (Rectangle) method(a, "caretRect").invoke(a);
      System.out.println("GuiProbe "+Math.max(0, c.x + c.width - (int) get(a, "left") - (int) method(a, "viewW").invoke(a)));
    }
  }
  static void lines(Object frame) throws ReflectiveOperationException{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    for (var a : areas){
      int widest= 0;
      for (var l : (List<?>) get(a, "lines")){ widest = Math.max(widest, (int) method(l, "w").invoke(l)); }
      System.out.println("GuiProbe "+Math.max(0, widest - (int) method(a, "viewW").invoke(a)));
    }
  }
  static void send(Object frame, String method, int id, int modifiers, int x, int y) throws ReflectiveOperationException{
    var stage= get(frame, "stage");
    double scale= (double) method(stage, "scale").invoke(stage);
    var offset= (Point) method(stage, "offset", double.class).invoke(stage, scale);
    int px= offset.x + (int) Math.ceil((x + 0.5) * scale - 0.5);
    int py= offset.y + (int) Math.ceil((y + 0.5) * scale - 0.5);
    int button= id == MouseEvent.MOUSE_PRESSED || id == MouseEvent.MOUSE_RELEASED ? MouseEvent.BUTTON1 : MouseEvent.NOBUTTON;
    method(stage, method, MouseEvent.class).invoke(stage, new MouseEvent((JComponent) get(frame, "surface"), id, 0, modifiers, px, py, 1, false, button));
  }
  static void ends(){
    Runtime.getRuntime().addShutdownHook(new Thread(() -> System.out.println("GuiProbe "+Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("main")))));
  }
  static void tabs(Object frame) throws Exception{
    click(frame, "weather");
    for (var tab : List.of("Output", "Attenuators", "no name", "mm")){
      click(frame, tab.equals("mm") ? cutName(get(frame, "top"), tab).orElseThrow() : tab);
      still(frame);
      EventQueue.invokeAndWait(() -> {
        try{ System.out.println("GuiProbe "+tab+": "+outOfReach(get(frame, "top"))); }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
  }
  static Optional<String> cutName(Object w, String start) throws ReflectiveOperationException{
    if (w.getClass().getName().equals("_base._Label") && get(w, "text") instanceof String s && s.startsWith(start)){ return Optional.of(s); }
    for (var k : (List<?>) method(w, "children").invoke(w)){
      var res= cutName(k, start);
      if (res.isPresent()){ return res; }
    }
    return Optional.empty();
  }
  static void still(Object frame) throws Exception{
    drained(frame);
    for (int i= 0; i < 20; i += 1){
      Thread.sleep(20);
      if ((boolean) get(frame, "layoutDirty")){ i = 0; }
    }
  }
  static void details(Object frame) throws Exception{
    for (int i= 0; i < 2; i += 1){
      click(frame, "a");
      click(frame, "Output");
      still(frame);
      var at= new Point[1];
      onEdt(frame, () -> at[0] = place(frame, "a", 200));
      for (var e : List.of("mousePressed", "mouseReleased")){ sendOnEdt(frame, e, e.equals("mousePressed") ? MouseEvent.MOUSE_PRESSED : MouseEvent.MOUSE_RELEASED, InputEvent.BUTTON1_DOWN_MASK, at[0].x, at[0].y); }
      var gone= new boolean[1];
      while (!gone[0]){
        still(frame);
        onEdt(frame, () -> gone[0] = button(get(frame, "top"), "Output").isEmpty());
      }
      System.out.println("GuiProbe closed");
    }
  }
  static List<String> outOfReach(Object w) throws ReflectiveOperationException{
    var res= new ArrayList<String>();
    for (var k : (List<?>) method(w, "children").invoke(w)){
      var hidden= method(w, "hides", Class.forName("_base.AWidget", true, w.getClass().getClassLoader()));
      if (!(boolean) hidden.invoke(w, k)){ res.addAll(outOfReach(k)); }
    }
    var button= w.getClass().getName().equals("_base._Button");
    if ((button || isEdit(w.getClass())) && !inReach(w)){ res.add(button ? (String) get(w, "text") : "the text area"); }
    return res;
  }
  static boolean inReach(Object w) throws ReflectiveOperationException{
    var c= (JComponent) get(w, "component");
    var r= new Rectangle(c.getWidth(), c.getHeight());
    for (var p= method(w, "parent").invoke(w); p != null; p = method(p, "parent").invoke(p)){
      var in= (JComponent) get(p, "component");
      r.translate(c.getX() + (int) get(p, "scrollX"), c.getY() + (int) get(p, "scrollY"));
      var all= new Rectangle(in.getWidth() + (int) method(p, "maxScrollX").invoke(p), in.getHeight() + (int) method(p, "maxScrollY").invoke(p));
      if (!all.contains(r) || r.width > in.getWidth() || r.height > in.getHeight()){ return false; }
      r.setLocation(Math.min(r.x, in.getWidth() - r.width), Math.min(r.y, in.getHeight() - r.height));
      c = in;
    }
    return true;
  }
  static void click(Object frame, String text) throws Exception{
    var clicked= new boolean[1];
    while (!clicked[0]){
      Thread.sleep(20);
      EventQueue.invokeAndWait(() -> {
        try{ clicked[0] = clicked(frame, text); }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
  }
  static boolean clicked(Object frame, String text) throws ReflectiveOperationException{
    var at= pressed(frame, text);
    if (at.isPresent()){ released(frame, at.get()); }
    return at.isPresent();
  }
  static Optional<Point> pressed(Object frame, String text) throws ReflectiveOperationException{
    var top= get(frame, "top");
    var button= button(top, text);
    if (button.isEmpty()){ return Optional.empty(); }
    var surface= (JComponent) get(top, "component");
    var b= (JComponent) get(button.get(), "component");
    var at= SwingUtilities.convertPoint(b, b.getWidth()/2, b.getHeight()/2, surface);
    var mouse= get(frame, "mouse");
    method(mouse, "mousePressed", MouseEvent.class).invoke(mouse, new MouseEvent(surface, MouseEvent.MOUSE_PRESSED, 0, InputEvent.BUTTON1_DOWN_MASK, at.x, at.y, 1, false, MouseEvent.BUTTON1));
    return Optional.of(at);
  }
  static void released(Object frame, Point at) throws ReflectiveOperationException{
    var surface= (JComponent) get(get(frame, "top"), "component");
    var mouse= get(frame, "mouse");
    method(mouse, "mouseReleased", MouseEvent.class).invoke(mouse, new MouseEvent(surface, MouseEvent.MOUSE_RELEASED, 0, 0, at.x, at.y, 1, false, MouseEvent.BUTTON1));
  }
  static Optional<Object> button(Object w, String text) throws ReflectiveOperationException{
    if (List.of("_base._Button", "_base._Label").contains(w.getClass().getName()) && get(w, "text").equals(text)){ return Optional.of(w); }
    for (var k : (List<?>) method(w, "children").invoke(w)){
      var res= button(k, text);
      if (res.isPresent()){ return res; }
    }
    return Optional.empty();
  }
  interface OnEdt{ void run() throws ReflectiveOperationException; }
  static void onEdt(Object frame, OnEdt task) throws Exception{
    drained(frame);
    var done= new boolean[1];
    while (!done[0]){
      Thread.sleep(20);
      EventQueue.invokeAndWait(() -> {
        try{
          if ((boolean) get(frame, "layoutDirty")){ return; }
          method(frame, "render").invoke(frame);
          task.run();
          done[0] = true;
        }
        catch (ReflectiveOperationException e){ throw new Error(e); }
      });
    }
    drained(frame);
  }
  static void key(Object frame, int code, char typed, int modifiers) throws Exception{
    onEdt(frame, () -> {
      var keys= get(frame, "textKeys");
      var surface= (JComponent) get(frame, "surface");
      method(keys, "keyPressed", KeyEvent.class).invoke(keys, new KeyEvent(surface, KeyEvent.KEY_PRESSED, 0, modifiers, code, typed));
      method(keys, "keyTyped", KeyEvent.class).invoke(keys, new KeyEvent(surface, KeyEvent.KEY_TYPED, 0, modifiers, KeyEvent.VK_UNDEFINED, typed));
      method(keys, "keyReleased", KeyEvent.class).invoke(keys, new KeyEvent(surface, KeyEvent.KEY_RELEASED, 0, modifiers, code, typed));
    });
  }
  static ArrayList<Object> texts(Object frame) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    onEdt(frame, () -> { for (var a : areas){ System.out.println("GuiProbe ["+get(a, "buf")+"]"); } });
    return areas;
  }
  static void selected(Object frame) throws Exception{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    var a= areas.getFirst();
    onEdt(frame, () -> System.out.println("GuiProbe anchor "+get(a, "anchor")+", caret "+get(a, "caret")+", scrolled by "+get(a, "scrollY")));
  }
  static String color(Object frame, int x, int y) throws ReflectiveOperationException{
    var stage= get(frame, "stage");
    double scale= (double) method(stage, "scale").invoke(stage);
    var offset= (Point) method(stage, "offset", double.class).invoke(stage, scale);
    var image= (BufferedImage) get(frame, "bimg");
    double pixels= image.getWidth()/(double) ((JComponent) get(frame, "surface")).getWidth();
    return Integer.toHexString(image.getRGB((int) ((offset.x + x*scale)*pixels), (int) ((offset.y + y*scale)*pixels)));
  }
  static void drag(Object frame, int fromX, int fromY, int toX, int toY) throws Exception{
    int steps= 20;
    EventQueue.invokeAndWait(() -> {
      try{
        for (int i= 1; i <= steps; i += 1){ send(frame, "mouseDragged", MouseEvent.MOUSE_DRAGGED, InputEvent.BUTTON1_DOWN_MASK, fromX + (toX - fromX) * i / steps, fromY + (toY - fromY) * i / steps); }
      }
      catch (ReflectiveOperationException e){ throw new Error(e); }
    });
    drained(frame);
  }
  static void dropped(Object frame) throws Exception{
    sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, 10, 10);
    drag(frame, 10, 10, 150, 50);
    onEdt(frame, () -> System.out.println("GuiProbe item "+color(frame, 20, 15)+", copy "+color(frame, 170, 55)+", target "+color(frame, 230, 115)));
    drag(frame, 150, 50, 215, 110);
    onEdt(frame, () -> System.out.println("GuiProbe item "+color(frame, 20, 15)+", copy "+color(frame, 262, 115)+", target "+color(frame, 230, 115)));
    sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, 215, 110);
    onEdt(frame, () -> System.out.println("GuiProbe item "+color(frame, 20, 15)+", copy "+color(frame, 262, 115)+", target "+color(frame, 230, 115)));
  }
  static void returned(Object frame) throws Exception{
    click(frame, "again");
    key(frame, KeyEvent.VK_X, 'x', 0);
    texts(frame);
    click(frame, "out");
    key(frame, KeyEvent.VK_Y, 'y', 0);
    click(frame, "back");
    key(frame, KeyEvent.VK_Z, 'z', 0);
    texts(frame);
  }
  static void boxes(Object frame) throws Exception{
    for (var d : List.of(new Rectangle(10, 10, 90, 30), new Rectangle(150, 10, 140, 15))){
      sendOnEdt(frame, "mousePressed", MouseEvent.MOUSE_PRESSED, InputEvent.BUTTON1_DOWN_MASK, d.x, d.y);
      drag(frame, d.x, d.y, d.width, d.height);
      sendOnEdt(frame, "mouseReleased", MouseEvent.MOUSE_RELEASED, 0, d.width, d.height);
      onEdt(frame, () -> {
        var children= (List<?>) method(get(frame, "top"), "children").invoke(get(frame, "top"));
        var last= (JComponent) get(children.getLast(), "component");
        System.out.println("GuiProbe at "+last.getX()+" "+last.getY()+", overlap "+color(frame, 120, 40));
      });
    }
  }
  static Object menuOf(Object frame) throws ReflectiveOperationException{ return ((List<?>) get(get(frame, "menus"), "open")).getFirst(); }
  static Point place(Object frame, String text, int dx) throws ReflectiveOperationException{
    var c= (JComponent) get(button(get(frame, "top"), text).orElseThrow(), "component");
    return SwingUtilities.convertPoint(c, dx, c.getHeight()/2, (JComponent) get(get(frame, "top"), "component"));
  }
  static int green(Object frame, Point p) throws ReflectiveOperationException{ return Integer.parseInt(color(frame, p.x, p.y).substring(4, 6), 16); }
  static int[] hover(Object frame, String text) throws Exception{
    var res= new int[2];
    sendOnEdt(frame, "mouseMoved", MouseEvent.MOUSE_MOVED, 0, 390, 290);
    onEdt(frame, () -> res[0] = green(frame, place(frame, text, 5)));
    onEdt(frame, () -> { var p= place(frame, text, 20); send(frame, "mouseMoved", MouseEvent.MOUSE_MOVED, 0, p.x, p.y); });
    onEdt(frame, () -> res[1] = green(frame, place(frame, text, 5)));
    return res;
  }
  static void hovered(Object frame) throws Exception{
    for (var text : List.of("light", "dark")){
      var c= hover(frame, text);
      System.out.println("GuiProbe "+text+": "+(c[1] < c[0] ? "darker" : c[1] > c[0] ? "lighter" : "the same"));
    }
  }
  static void titles(Object frame) throws Exception{
    for (var open : List.of("one", "two")){
      click(frame, open);
      var closed= open.equals("one") ? "two" : "one";
      var c= hover(frame, closed);
      var o= hover(frame, open);
      onEdt(frame, () -> {
        int page= green(frame, new Point(200, 200));
        System.out.println("GuiProbe open "+open+": "+(o[0] == page && o[1] == page ? "as the page" : "other")+", "+closed+": "+(c[0] < page ? "darker" : "other")+", under the pointer "+(c[1] < c[0] ? "darker" : "other"));
      });
    }
  }
  static void opened(Object frame) throws Exception{
    for (var text : List.of("wide", "small")){
      var before= new int[1];
      onEdt(frame, () -> before[0] = green(frame, place(frame, text, 5)));
      click(frame, text);
      onEdt(frame, () -> {
        var box= (Rectangle) method(menuOf(frame), "box").invoke(menuOf(frame));
        var c= (JComponent) get(button(get(frame, "top"), text).orElseThrow(), "component");
        var at= SwingUtilities.convertPoint(c, 0, c.getHeight(), (JComponent) get(get(frame, "top"), "component"));
        System.out.println("GuiProbe "+text+" of "+c.getWidth()+": right "+(box.x - at.x)+", below "+(box.y - at.y)+", width "+box.width+", the button is "+(green(frame, place(frame, text, 5)) < before[0] ? "darker" : "the same"));
        method(get(frame, "menus"), "close", int.class).invoke(get(frame, "menus"), 0);
      });
    }
  }
  static void menu(Object frame) throws Exception{
    click(frame, "open");
    drained(frame);
    Thread.sleep(200);
    onEdt(frame, () -> {
      var open= menuOf(frame);
      var box= (Rectangle) method(open, "box").invoke(open);
      int top= box.y + ((int[]) method(open, "tops").invoke(open))[1];
      method(get(frame, "menus"), "moved", Point.class).invoke(get(frame, "menus"), new Point(box.x + 20, top + 5));
      method(frame, "render").invoke(frame);
      System.out.println("GuiProbe background "+color(frame, box.x + box.width - 12, box.y + 12)+", highlight "+color(frame, box.x + box.width - 12, top + 10));
    });
  }
  static void editKeys(Object frame) throws Exception{
    var clipboard= Toolkit.getDefaultToolkit().getSystemClipboard();
    var old= clipboard.getContents(null);
    var mac= System.getProperty("os.name").startsWith("Mac");
    try{
      for (int command : mac ? List.of(InputEvent.CTRL_DOWN_MASK, InputEvent.META_DOWN_MASK) : List.of(InputEvent.CTRL_DOWN_MASK)){
        for (var keys : List.of("ax", "v", "acvv", "z")){
          for (char c : keys.toCharArray()){ key(frame, KeyEvent.getExtendedKeyCodeForChar(c), c, command); }
          texts(frame);
        }
      }
    }
    finally{ clipboard.setContents(old, null); }
  }
  static void picks(Path folder) throws Exception{
    var done= new boolean[1];
    while (!done[0]){
      Thread.sleep(50);
      EventQueue.invokeAndWait(() -> {
        for (var w : Window.getWindows()){
          if (!(w instanceof JDialog d) || !d.isShowing()){ continue; }
          var chooser= (JFileChooser) SwingUtilities.getAncestorOfClass(JFileChooser.class, deepest(d.getContentPane()));
          chooser.setCurrentDirectory(folder.toFile());
          chooser.getUI().getDefaultButton(chooser).doClick();
          done[0] = !d.isShowing();
        }
      });
    }
  }
  static java.awt.Component deepest(java.awt.Container c){ return c.getComponentCount() == 0 ? c : c.getComponent(0) instanceof java.awt.Container k ? deepest(k) : c.getComponent(0); }
  static void alloc(MethodHandle render, Object frame) throws Throwable{
    int n= 200;
    for (int i= 0; i < 1000; i += 1){ render.invokeExact(frame); }
    while (true){
      long gcs= collections();
      var before= histogram();
      for (int i= 0; i < n; i += 1){ render.invokeExact(frame); }
      var after= histogram();
      if (collections() != gcs){ continue; }
      var b= instances(before);
      instances(after).forEach((c, k) -> {
        long perFrame= Math.round((k - b.getOrDefault(c, 0L)) / (double) n);
        if (perFrame > 0){ System.out.println("GuiProbe "+c+" "+perFrame); }
      });
      return;
    }
  }
  static void icon(){
    for (var w : Window.getWindows()){
      for (var i : w.getIconImages()){
        var image= (BufferedImage) i;
        System.out.println("GuiProbe "+image.getWidth()+"x"+image.getHeight()+" "+Integer.toHexString(image.getRGB(image.getWidth()/2, 2))+" "+Integer.toHexString(image.getRGB(image.getWidth()/2, image.getHeight()-3)));
      }
    }
  }
  static void below(Object frame) throws ReflectiveOperationException{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    for (var a : areas){ System.out.println("GuiProbe "+((int) method(a, "maxScrollY").invoke(a) - (int) get(a, "scrollY"))); }
  }
  static long collections(){ return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(g -> g.getCollectionCount()).sum(); }
  static String histogram() throws Exception{
    return (String) ManagementFactory.getPlatformMBeanServer().invoke(new ObjectName("com.sun.management:type=DiagnosticCommand"),
      "gcClassHistogram", new Object[]{ new String[]{ "-all" } }, new String[]{ String[].class.getName() });
  }
  static TreeMap<String,Long> instances(String histogram){
    var res= new TreeMap<String,Long>();
    for (var l : histogram.lines().toList()){
      var m= row.matcher(l);
      if (m.matches()){ res.merge(m.group(2), Long.parseLong(m.group(1)), Long::sum); }
    }
    return res;
  }
  static void type(MethodHandle render, Object frame) throws Throwable{
    var areas= new ArrayList<Object>();
    edits(get(frame, "top"), areas);
    for (var warm : List.of(true, false)){
      for (var length : lengths){
        var text= "word ".repeat(length / 5);
        for (var a : areas){
          method(a, "program", int.class, int.class, String.class, int.class, int.class).invoke(a, 0, ((StringBuilder) get(a, "buf")).length(), text, 0, 0);
          method(a, "layout").invoke(a);
        }
        long r= fastest(10, () -> { render.invokeExact(frame); });
        if (!warm){ System.out.println("GuiProbe render "+length+" "+r); }
        for (int i= 0; i < areas.size(); i += 1){
          var a= areas.get(i);
          var clean= method(a, "clean", int.class, int.class, String.class);
          var edit= method(a, "edit", clean.getReturnType());
          long k= fastest(5, () -> edit.invoke(a, clean.invoke(a, 0, 0, "x")));
          if (!warm){ System.out.println("GuiProbe key "+i+" "+length+" "+k); }
        }
      }
    }
  }
  interface Step{ void run() throws Throwable; }
  static long fastest(int times, Step s) throws Throwable{
    var res= new long[times];
    for (int i= 0; i < times; i += 1){
      long start= System.nanoTime();
      s.run();
      res[i] = System.nanoTime() - start;
    }
    return LongStream.of(res).min().orElseThrow();
  }
  static void edits(Object w, ArrayList<Object> all) throws ReflectiveOperationException{
    if (isEdit(w.getClass())){ all.add(w); }
    for (var k : (List<?>) method(w, "children").invoke(w)){ edits(k, all); }
  }
  static boolean isEdit(Class<?> c){ return c != null && (c.getName().equals("_base.AEditText") || isEdit(c.getSuperclass())); }
  static Method method(Object o, String name, Class<?>... params) throws NoSuchMethodException{ return method(o.getClass(), name, params); }
  static Method method(Class<?> c, String name, Class<?>... params) throws NoSuchMethodException{
    try{
      var m= c.getDeclaredMethod(name, params);
      m.setAccessible(true);
      return m;
    }
    catch (NoSuchMethodException e){
      if (c.getSuperclass() == null){ throw e; }
      return method(c.getSuperclass(), name, params);
    }
  }
  static Object get(Object o, String name) throws ReflectiveOperationException{ return field(o.getClass(), name).get(o); }
  static Field field(Class<?> c, String name) throws NoSuchFieldException{
    try{
      var f= c.getDeclaredField(name);
      f.setAccessible(true);
      return f;
    }
    catch (NoSuchFieldException e){
      if (c.getSuperclass() == null){ throw e; }
      return field(c.getSuperclass(), name);
    }
  }
}
