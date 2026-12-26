import arc.ApplicationCore;
import arc.Core;
import arc.Events;
import arc.backend.headless.HeadlessApplication;
import arc.util.Log;
import mindustry.Vars;
import mindustry.core.Logic;
import mindustry.maps.Map;
import mindustry.mod.Mods.LoadedMod;
import mindustry.net.Net;

import java.lang.reflect.InvocationTargetException;

import static mindustry.Vars.*;

/**
 * Bootstrap for the headless functional tests.
 * Boots a minimal headless Mindustry with the mod loaded from config/mods/exogenesis.jar,
 * then loads ExoHarness from the mod's own class loader (so it shares the mod's static state).
 */
public class ExoBoot{
    static Map testMap;
    static volatile boolean ready = false;
    static Throwable bootError = null;

    public static void main(String[] args) throws Exception{
        Log.useColors = false;

        ApplicationCore core = new ApplicationCore(){
            @Override
            public void setup(){
                try{
                    // Как в обычном лаунчере: заполняет mindustry.core.Version из version.properties (в т.ч. из classpath jar).
                    mindustry.core.Version.init();
                    net = new Net(null);
                    headless = true;
                    Core.settings.setDataDirectory(Core.files.local("config"));
                    loadLocales = false;
                    Vars.loadSettings();
                    Vars.init();
                    mindustry.core.UI.loadColors();
                    mindustry.ui.Fonts.loadContentIconsHeadless();
                    content.createBaseContent();
                    mods.loadScripts();
                    content.createModContent();
                    content.init();
                    mods.loadModPatches();
                    if(mods.hasContentErrors()){
                        for(LoadedMod mod : mods.list()){
                            if(mod.hasContentErrors()){
                                System.out.println("[BOOT] content errors in " + mod.name + " (" + mod.erroredContent.size + ")");
                                for(var c : mod.erroredContent){
                                    System.out.println("   " + c.minfo.sourceFile.name() + ": " + c.minfo.baseError);
                                }
                            }
                        }
                        throw new RuntimeException("Mod content errors");
                    }
                    bases.load();
                    logic = new Logic();
                    mods.eachClass(mindustry.mod.Mod::init);
                    Events.fire(new mindustry.game.EventType.ServerLoadEvent());
                }catch(Throwable t){
                    bootError = t;
                    t.printStackTrace();
                }
            }

            @Override
            public void init(){
                super.init();
                try{
                    if(bootError == null) testMap = maps.loadInternalMap("default/archipelago");
                }catch(Throwable t){
                    bootError = t;
                    t.printStackTrace();
                }
                Core.app.exit();
                ready = true;
            }
        };

        new HeadlessApplication(core, t -> {
            bootError = t;
            t.printStackTrace();
        });

        long start = System.currentTimeMillis();
        while(!ready && System.currentTimeMillis() - start < 30000){
            Thread.sleep(20);
        }
        if(!ready || bootError != null){
            System.out.println("[HARNESS] boot failed: " + bootError);
            if(bootError != null) bootError.printStackTrace();
            System.exit(2);
        }
        Thread.sleep(250);

        int code = 3;
        try{
            LoadedMod mod = mods.list().first();
            ClassLoader cl = mod.loader;
            Class<?> h = cl.loadClass("ExoHarness");
            h.getField("testMap").set(null, testMap);
            try{
                var m = h.getDeclaredMethod("runTests");
                m.setAccessible(true);
                m.invoke(null);
                int pass = h.getField("passCount").getInt(null);
                int fail = h.getField("failCount").getInt(null);
                System.out.println("==== RESULT: passed=" + pass + " failed=" + fail + " ====");
                code = fail == 0 ? 0 : 1;
            }catch(InvocationTargetException ite){
                System.out.println("[HARNESS] EXCEPTION");
                ite.getCause().printStackTrace(System.out);
                code = 3;
            }
        }catch(Throwable t){
            System.out.println("[HARNESS] load/run failure");
            t.printStackTrace(System.out);
        }
        System.exit(code);
    }
}
