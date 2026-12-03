package r8audit;

import android.content.Context;
import android.os.Bundle;
import androidx.test.platform.app.InstrumentationRegistry;
import dalvik.system.DexClassLoader;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipFile;
import java.util.Properties;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.file.Files;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class R8ArtifactsTest {
    @Test public void abi() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String kind = InstrumentationRegistry.getArguments().getString("variant");
        File dir = new File(context.getFilesDir(), "r8-audit");
        File archive = new File(dir, kind + ".jar");
        ClassLoader boot = Object.class.getClassLoader();
        ClassLoader test = getClass().getClassLoader();
        ClassLoader framework = new ClassLoader(boot) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (name.startsWith("io.github.libxposed.api.")) return test.loadClass(name);
                throw new ClassNotFoundException(name);
            }
        };
        String appSo=context.getApplicationInfo().nativeLibraryDir;
        String path=archive.getPath()+"!/lib/arm64-v8a"+File.pathSeparator+new File(dir,kind).getPath()+File.pathSeparator+appSo+
                File.pathSeparator+context.getApplicationInfo().sourceDir+"!/lib/arm64-v8a";
        ClassLoader module = new DexClassLoader(archive.getPath()+File.pathSeparator+new File(dir,"native-helper.jar").getPath(),
                context.getCodeCacheDir().getPath(),path,framework);
        String name;
        try (ZipFile zip = new ZipFile(archive)) {
            name = new String(zip.getInputStream(zip.getEntry("META-INF/xposed/java_init.list")).readAllBytes(), StandardCharsets.UTF_8).trim();
            assertTrue(name.matches("[a-zA-Z_$][\\w$]*(?:\\.[a-zA-Z_$][\\w$]*)*"));
        }
        Class<?> entry = module.loadClass(name);
        assertSame(module, entry.getClassLoader());
        assertTrue(framework.loadClass("io.github.libxposed.api.XposedModule").isAssignableFrom(entry));
        assertNotNull(entry.getDeclaredConstructor().newInstance());
        Class<?> api = framework.loadClass("io.github.libxposed.api.XposedModuleInterface");
        for (String[] m : new String[][]{{"onModuleLoaded","ModuleLoadedParam"},{"onPackageReady","PackageReadyParam"},{"onHotReloading","HotReloadingParam"}}) {
            assertNotNull(entry.getMethod(m[0], framework.loadClass(api.getName()+"$"+m[1])));
        }
        mark(kind, "xposed_entry_and_callbacks");
        if ("native".equals(InstrumentationRegistry.getArguments().getString("part"))) {
        File nativeDir=new File(dir,kind);
        Class<?> diagnostic=module.loadClass("r8isolated.NativeLoader");
        for(String so:new String[]{"libinnocent_danmaku_wire.so","libdexmeguviz.so"}){
            try {
                diagnostic.getMethod("byPath",String.class).invoke(null,new File(nativeDir,so).getAbsolutePath());
                mark(kind,"linked exact "+so);
            } catch(java.lang.reflect.InvocationTargetException e) {
                mark(kind,"native-load "+so+" "+e.getCause());
                try {
                    diagnostic.getMethod("byPath",String.class).invoke(null,archive.getPath()+"!/lib/arm64-v8a/"+so);
                    mark(kind,"linked exact zip "+so);
                } catch(java.lang.reflect.InvocationTargetException again) {
                    e.addSuppressed(again.getCause()); throw e;
                }
            }
        }
        Class<?> jni = module.loadClass("com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.DanmakuWireNative");
        Object wire = jni.getField("INSTANCE").get(null);
        assertEquals(true, jni.getMethod("isAvailable").invoke(wire));
        Method abi = jni.getDeclaredMethod("nativeAbiVersion"); abi.setAccessible(true);
        assertEquals(1, abi.invoke(wire));
        Method panic = jni.getDeclaredMethod("nativeHasPanicked"); panic.setAccessible(true);
        assertEquals(false, panic.invoke(wire));
        Method scan=jni.getDeclaredMethod("nativeScan",byte[].class,int.class,int.class,int.class,int.class,int.class,int.class);
        scan.setAccessible(true);
        int[] result=(int[])scan.invoke(wire,new byte[]{10,2,64,9},1,8,11,10,4,2);
        assertNotNull(result);
        assertEquals(1,result[0]);
        mark(kind, "danmaku_jni");
        Class<?> dexEngine=module.loadClass("io.github.jichuo1.dexmeguviz.NativeEngine");
        Method open=dexEngine.getDeclaredMethod("nativeOpenRawDex",byte[].class,String.class);
        Method info=dexEngine.getDeclaredMethod("nativeSnapshotInfo",long.class);
        Method close=dexEngine.getDeclaredMethod("nativeClose",long.class);
        open.setAccessible(true); info.setAccessible(true); close.setAccessible(true);
        byte[] fixture;
        try(ZipFile pluginDex=new ZipFile(new File(dir,"classifier.jar"))){
            fixture=pluginDex.getInputStream(pluginDex.getEntry("classes.dex")).readAllBytes();
        }
        long handle=(long)open.invoke(null,fixture,"audit");
        assertTrue(handle!=0);
        try {
            Object snapshot=info.invoke(null,handle);
            assertNotNull(snapshot);
            assertSame(module,snapshot.getClass().getClassLoader());
        } finally { close.invoke(null,handle); }
        mark(kind,"dexmeguviz_snapshot");
        return;
        }
        // This separately compiled official plugin links to the module APK's own API and Kotlin runtime.
        ClassLoader plugin = new DexClassLoader(new File(dir,"classifier.jar").getPath(), context.getCodeCacheDir().getPath(), null, module);
        Class<?> cls = plugin.loadClass("com.bilab.plugin.comment.classifier.CommentClassifierPluginEntry");
        assertSame(plugin, cls.getClassLoader());
        Object implementation = cls.getConstructor().newInstance();
        Class<?> spi = module.loadClass("com.bilab.plugin.api.spi.BilPlugin");
        Class<?> host = module.loadClass("com.bilab.plugin.api.spi.PluginHostContext");
        Class<?> sessionType = module.loadClass("com.bilab.plugin.api.spi.PluginSession");
        assertSame(module, spi.getClassLoader());
        assertTrue(spi.isInstance(implementation));
        Object stub = Proxy.newProxyInstance(module, new Class<?>[]{host}, (p,m,a) -> { throw new AssertionError(m.toString()); });
        Object session = spi.getMethod("onLoad", host).invoke(implementation, stub);
        assertEquals("com.bilab.plugin.comment.classifier",sessionType.getMethod("getPluginId").invoke(session));
        assertEquals(true,sessionType.getMethod("isActive").invoke(session));
        spi.getMethod("onUnload",sessionType).invoke(implementation,session);
        assertEquals(false,sessionType.getMethod("isActive").invoke(session));
        mark(kind, "official_classifier_lifecycle");
        crashReceipt(module, dir, kind);
    }

    static void mark(String variant, String check) {
        Bundle out = new Bundle(); out.putString("r8audit", variant+" "+check);
        InstrumentationRegistry.getInstrumentation().sendStatus(0, out);
    }

    @Test public void lateinitGetter() throws Exception {
        Context c=InstrumentationRegistry.getInstrumentation().getTargetContext();
        ClassLoader minified=new DexClassLoader(new File(c.getFilesDir(),"r8-audit/lateinit-benchmark.apk").getPath(),
                c.getCodeCacheDir().getPath(),null,Object.class.getClassLoader());
        for(ClassLoader loader:new ClassLoader[]{getClass().getClassLoader(),minified}){
            String v=loader==minified?"r8":"d8";
            Class<?> cls=loader.loadClass("r8audit.OptimizationFixture");
            assertSame(loader,cls.getClassLoader());
            Object fixture=cls.getConstructor().newInstance();
            Method read=cls.getMethod("getValue");
            String before;
            try { before=read.invoke(fixture)==null?"null":"value"; }
            catch(java.lang.reflect.InvocationTargetException e){before=e.getCause().getClass().getName();}
            Object value=new Object();
            cls.getMethod("setValue",Object.class).invoke(fixture,value);
            assertSame(value,read.invoke(fixture));
            mark(v,"lateinit before="+before+" assigned=identity");
            if(loader!=minified || "true".equals(InstrumentationRegistry.getArguments().getString("fixed")))
                assertEquals("kotlin.UninitializedPropertyAccessException",before);
        }
    }

    static void crashReceipt(ClassLoader module, File dir, String kind) throws Exception {
        boolean r8 = kind.equals("r8");
        String base="com.Bilibili_Innocent_Lab.xposedmodule.runtime.noroot.";
        Properties names=new Properties();
        try (java.io.InputStream in=Files.newInputStream(new File(dir,"r8.properties").toPath())) { names.load(in); }
        String marker=names.getProperty("source");
        assertTrue(marker.matches("r8-map-id-[0-9a-f]{64}"));
        Class<?> handler=module.loadClass(r8?names.getProperty("NPatchCrashHandler"):base+"NPatchCrashHandler");
        Class<?> store=module.loadClass(r8?names.getProperty("NPatchCrashStore"):base+"NPatchCrashStore");
        Method install=handler.getDeclaredMethod(r8?names.getProperty("install"):"install",store);
        install.setAccessible(true);
        Object owner=null;
        if(!Modifier.isStatic(install.getModifiers())){
            Field f=handler.getDeclaredField(r8?names.getProperty("instance"):"INSTANCE"); f.setAccessible(true); owner=f.get(null);
        }
        File path=Files.createTempDirectory(dir.toPath(),"crash-receipt").toFile();
        java.lang.reflect.Constructor<?> create=store.getDeclaredConstructor(File.class);
        create.setAccessible(true);
        Object sink=create.newInstance(path);
        Thread.UncaughtExceptionHandler original=Thread.getDefaultUncaughtExceptionHandler();
        AtomicReference<Throwable> captured=new AtomicReference<>();
        try {
            Thread.setDefaultUncaughtExceptionHandler((t,e)->captured.set(new Throwable()));
            install.invoke(owner,sink);
            Thread.UncaughtExceptionHandler recorder=Thread.getDefaultUncaughtExceptionHandler();
            recorder.uncaughtException(Thread.currentThread(),new IllegalArgumentException());
            StackTraceElement[] actual=Arrays.stream(captured.get().getStackTrace())
                .filter(f->r8 ? marker.equals(f.getFileName()) && !f.getClassName().startsWith("com.Bilibili_Innocent_Lab.") : f.getClassName().startsWith(base))
                .toArray(StackTraceElement[]::new);
            assertTrue("expected a genuine module handler frame",actual.length>0);
            Throwable sample=new IllegalArgumentException();
            sample.setStackTrace(actual);
            recorder.uncaughtException(Thread.currentThread(),sample);
            File latest=new File(path,"crash-0.json");
            String receipt=new String(Files.readAllBytes(latest.toPath()),StandardCharsets.UTF_8);
            boolean detected=new JSONObject(receipt).getJSONArray("crashes").getJSONObject(0).getBoolean("moduleFrame");
            mark(kind,"crash_module="+detected);
            assertFalse(receipt.contains(marker));
            if(r8){
                StackTraceElement f=actual[0];
                for(String foreign:new String[]{null,"r8-map-id-"+(marker.endsWith("0")?marker.substring(10,73)+"1":marker.substring(10,73)+"0")}){
                    sample.setStackTrace(new StackTraceElement[]{new StackTraceElement(f.getClassName(),f.getMethodName(),foreign,9)});
                    recorder.uncaughtException(Thread.currentThread(),sample);
                    String row=new String(Files.readAllBytes(latest.toPath()),StandardCharsets.UTF_8);
                    assertFalse(new JSONObject(row).getJSONArray("crashes").getJSONObject(0).getBoolean("moduleFrame"));
                }
            }
            boolean expected = !r8 || "true".equals(InstrumentationRegistry.getArguments().getString("expectCrash"));
            assertEquals("crash classification",expected,detected);
            mark(kind,"crash_foreign_and_module");
        } finally { Thread.setDefaultUncaughtExceptionHandler(original); }
    }
}
