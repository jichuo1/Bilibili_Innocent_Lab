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
        ClassLoader module = new DexClassLoader(archive.getPath(), context.getCodeCacheDir().getPath(),
                new File(dir, kind).getPath(), framework);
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
            assertNotNull(entry.getDeclaredMethod(m[0], framework.loadClass(api.getName()+"$"+m[1])));
        }
        mark(kind, "xposed_entry_and_callbacks");
        Class<?> jni = module.loadClass("com.Bilibili_Innocent_Lab.xposedmodule.hook.feature.danmakuwire.DanmakuWireNative");
        Object wire = jni.getField("INSTANCE").get(null);
        assertEquals(true, jni.getMethod("isAvailable").invoke(wire));
        Method abi = jni.getDeclaredMethod("nativeAbiVersion"); abi.setAccessible(true);
        assertEquals(1, abi.invoke(wire));
        Method panic = jni.getDeclaredMethod("nativeHasPanicked"); panic.setAccessible(true);
        assertEquals(false, panic.invoke(wire));
        mark(kind, "danmaku_jni");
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
    }

    static void mark(String variant, String check) {
        Bundle out = new Bundle(); out.putString("r8audit", variant+" "+check);
        InstrumentationRegistry.getInstrumentation().sendStatus(0, out);
    }
}
