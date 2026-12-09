package com.bluegrain.obdscript;

import org.mozilla.javascript.*;
import org.mozilla.javascript.ast.VariableDeclaration;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Serial event-turn host. Android supplies an independent isolated-process watchdog. */
public final class RhinoHost implements AutoCloseable {
    public static final String ENGINE = "1.9.2";
    public static final int MAX_MESSAGE = 32768;
    private final Map<String,String> modules = new HashMap<>();
    private final Map<String,Scriptable> loaded = new HashMap<>();
    private final Set<String> loading = new HashSet<>();
    private final List<Object> actions = new ArrayList<>();
    private ScriptableObject scope;
    private Scriptable entry;
    private Scriptable bridge;
    private boolean closed;
    private long deadline;
    private int outputBytes;
    private final ContextFactory factory = new ContextFactory() {
        @Override protected Context makeContext() {
            Context cx=super.makeContext(); cx.setOptimizationLevel(-1); cx.setLanguageVersion(Context.VERSION_ES6);
            cx.setInstructionObserverThreshold(1000); cx.setMaximumInterpreterStackDepth(128);
            cx.setApplicationClassLoader(RhinoHost.class.getClassLoader());
            // Android Binder worker context loaders may not discover the packaged SPI resource.
            ScriptRuntime.setRegExpProxy(cx,new org.mozilla.javascript.regexp.RegExpLoaderImpl().newProxy());
            cx.setClassShutter(name -> false);
            cx.setWrapFactory(new WrapFactory() {
                @Override public Object wrap(Context c, Scriptable s, Object o, Class<?> type) { throw new SecurityException("Java wrapping disabled"); }
            }); return cx;
        }
        @Override protected boolean hasFeature(Context cx,int feature) {
            return feature==Context.FEATURE_STRICT_MODE || feature==Context.FEATURE_STRICT_VARS
                || feature==Context.FEATURE_STRICT_EVAL || super.hasFeature(cx,feature);
        }
        @Override protected void observeInstructionCount(Context cx,int count) {
            if (Thread.currentThread().isInterrupted() || System.nanoTime()>deadline) throw new ScriptTimeout();
        }
    };
    public static final class ScriptTimeout extends Error { private static final long serialVersionUID=1; }
    public RhinoHost(byte[] payload) {
        Map<String,Object> manifest=Json.map(Json.parse(payload,1024*1024));
        long total=0;
        for(Object item:Json.array(manifest.get("modules"))) {
            Map<String,Object> row=Json.map(item); Json.fields(row,"path","source");
            String path=path(Json.string(row.get("path"))), source=Json.string(row.get("source"));
            int length=source.getBytes(StandardCharsets.UTF_8).length; total+=length;
            if (length>128*1024 || total>512*1024 || modules.put(path,source)!=null || modules.size()>32) throw new IllegalArgumentException("Module limits");
        }
        if (modules.isEmpty()) throw new IllegalArgumentException("No modules");
        deadline=System.nanoTime()+100_000_000L;
        factory.call(cx -> {
            scope=cx.initSafeStandardObjects(null,true);
            deadline=System.nanoTime()+100_000_000L;
            bridge=cx.newObject(scope);
            for(String name:Arrays.asList("open","write","read","configure","timer","cancel","emit","log")) {
                BaseFunction fn=new BaseFunction(scope,ScriptableObject.getFunctionPrototype(scope)) {
                    @Override public Object call(Context c,Scriptable s,Scriptable self,Object[] args) {
                        if (actions.size()>=32) throw new IllegalArgumentException("Action queue limit");
                        Object encoded=NativeJSON.stringify(c,scope,c.newArray(scope,args),null,null);
                        String json=Context.toString(encoded); outputBytes+=json.getBytes(StandardCharsets.UTF_8).length;
                        if (outputBytes>MAX_MESSAGE) throw new IllegalArgumentException("Action byte limit");
                        Map<String,Object> action=new LinkedHashMap<>(); action.put("method",name);
                        action.put("args",Json.parse(json,MAX_MESSAGE)); actions.add(action); return Undefined.instance;
                    }
                };
                ScriptableObject.defineProperty(bridge,name,fn,ScriptableObject.READONLY|ScriptableObject.PERMANENT);
            }
            ((ScriptableObject)bridge).sealObject();
            entry=load(cx,path(Json.string(manifest.get("entry"))));
            for(String name:Arrays.asList("start","submit","onEvent","close"))
                if (!(ScriptableObject.getProperty(entry,name) instanceof Function)) throw new IllegalArgumentException("Missing export: "+name);
            if (!actions.isEmpty()) throw new IllegalArgumentException("I/O during module initialization");
            return null;
        });
    }
    private static String path(String path) {
        if (!path.matches("[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*\\.js") || path.length()>128) throw new IllegalArgumentException("Module path");
        return path;
    }
    private Scriptable load(Context cx,String name) {
        if (loaded.containsKey(name)) return loaded.get(name);
        if (!modules.containsKey(name) || !loading.add(name)) throw new IllegalArgumentException("Unlisted/cyclic module");
        Scriptable module=cx.newObject(scope), exports=cx.newObject(scope); ScriptableObject.putProperty(module,"exports",exports);
        String parent=name.contains("/") ? name.substring(0,name.lastIndexOf('/')+1) : "";
        CompilerEnvirons environment=new CompilerEnvirons(); environment.initFromContext(cx);
        new Parser(environment).parse(modules.get(name),name,1).visit(node -> {
            if (node instanceof VariableDeclaration && (((VariableDeclaration)node).isConst() || ((VariableDeclaration)node).isLet()))
                throw new IllegalArgumentException("Use var declarations in portable bridge v1 (Rhino lexical assignment semantics differ)");
            return true;
        });
        BaseFunction require=new BaseFunction(scope,ScriptableObject.getFunctionPrototype(scope)) {
            @Override public Object call(Context c,Scriptable s,Scriptable self,Object[] args) {
                if (args.length!=1 || !(args[0] instanceof CharSequence)) throw new IllegalArgumentException("require path");
                String requested=args[0].toString(); if (!requested.startsWith("./")) throw new IllegalArgumentException("Use exact ./module.js paths");
                return load(c,path(parent+requested.substring(2)));
            }
        };
        Function wrapper=(Function)cx.evaluateString(scope,"(function(module,exports,require){\"use strict\";\n"+modules.get(name)+"\n})",name,1,null);
        wrapper.call(cx,scope,scope,new Object[]{module,exports,require});
        Object result=ScriptableObject.getProperty(module,"exports");
        if (!(result instanceof Scriptable)) throw new IllegalArgumentException("Module exports must be an object");
        loading.remove(name); loaded.put(name,(Scriptable)result); return (Scriptable)result;
    }
    public synchronized String turn(String method,String input) {
        if (closed || !Arrays.asList("start","submit","onEvent","close").contains(method)) throw new IllegalStateException("Runtime unavailable");
        Json.parse(input,MAX_MESSAGE); actions.clear(); outputBytes=0; deadline=System.nanoTime()+50_000_000L;
        try {
            return factory.call(cx -> {
                Object argument=NativeJSON.parse(cx,scope,input,(c,s,t,args) -> args[1]);
                ((Function)ScriptableObject.getProperty(entry,method)).call(cx,scope,entry,new Object[]{argument,bridge});
                String result=Json.write(actions); if (result.getBytes(StandardCharsets.UTF_8).length>MAX_MESSAGE) throw new IllegalArgumentException("IPC limit"); return result;
            });
        } catch (Throwable error) { closed=true; throw error; }
    }
    @Override public synchronized void close() { closed=true; loaded.clear(); modules.clear(); actions.clear(); }
}
