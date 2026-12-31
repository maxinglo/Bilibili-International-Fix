package local.bili;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import org.jf.dexlib2.*;
import org.jf.dexlib2.builder.*;
import org.jf.dexlib2.builder.instruction.*;
import org.jf.dexlib2.dexbacked.DexBackedDexFile;
import org.jf.dexlib2.iface.*;
import org.jf.dexlib2.iface.instruction.*;
import org.jf.dexlib2.iface.reference.*;
import org.jf.dexlib2.immutable.*;
import org.jf.dexlib2.immutable.reference.ImmutableStringReference;
import org.jf.dexlib2.writer.io.MemoryDataStore;
import org.jf.dexlib2.writer.pool.DexPool;

public final class MobiPatcher {
    // 所有请求共用的 Metadata.mobi_app 和 Device.mobi_app 固定为 android。安装和更新时按代码结构识别，避免绑定 APK 版本和混淆字段名。
    private static final Set<String> MODELS = new LinkedHashSet<>(Arrays.asList(
        "Lcom/bapis/bilibili/metadata/KMetadata;", "Lcom/bapis/bilibili/metadata/device/KDevice;",
        "Lcom/bapis/bilibili/metadata/Metadata;", "Lcom/bapis/bilibili/metadata/device/Device;"));
    private static final ImmutableStringReference ANDROID = new ImmutableStringReference("android");
    private static final List<String> report = new ArrayList<>();
    private static int methodsChanged;

    private static boolean sameField(FieldReference a, FieldReference b) {
        return a.getDefiningClass().equals(b.getDefiningClass()) && a.getName().equals(b.getName()) && a.getType().equals(b.getType());
    }
    private static FieldReference resolveField(ClassDef c) throws IOException {
        for (Method m : c.getMethods()) {
            if (!m.getName().equals("getMobiApp") || !m.getParameterTypes().isEmpty() || !m.getReturnType().equals("Ljava/lang/String;") || m.getImplementation() == null) continue;
            FieldReference found = null;
            for (Instruction i : m.getImplementation().getInstructions()) {
                if (i.getOpcode() == Opcode.IGET_OBJECT && i instanceof ReferenceInstruction) {
                    FieldReference f = (FieldReference)((ReferenceInstruction)i).getReference();
                    if (!f.getDefiningClass().equals(c.getType()) || !f.getType().equals("Ljava/lang/String;")) throw new IOException("Unexpected getter field " + c.getType());
                    if (found != null) throw new IOException("Ambiguous getter " + c.getType());
                    found = f;
                }
            }
            if (found != null) return found;
        }
        throw new IOException("Cannot identify unpatched mobi_app field in " + c.getType());
    }
    private static Method patchMethod(Method m, FieldReference field) throws IOException {
        MethodImplementation impl = m.getImplementation();
        if (impl == null) return m;
        boolean writes = false, getter = m.getName().equals("getMobiApp") && m.getParameterTypes().isEmpty() && m.getReturnType().equals("Ljava/lang/String;");
        for (Instruction i : impl.getInstructions()) {
            if (i.getOpcode() == Opcode.IPUT_OBJECT && i instanceof ReferenceInstruction && sameField((FieldReference)((ReferenceInstruction)i).getReference(),field)) writes = true;
        }
        if (!writes && !getter) return m;
        if (AccessFlags.STATIC.isSet(m.getAccessFlags())) throw new IOException("Unexpected static field writer " + m);
        MutableMethodImplementation mutable = new MutableMethodImplementation(impl);
        if (getter) {
            int changed = 0;
            for (int index = 0; index < mutable.getInstructions().size(); index++) {
                BuilderInstruction i = mutable.getInstructions().get(index);
                if (i.getOpcode() == Opcode.IGET_OBJECT && sameField((FieldReference)((ReferenceInstruction)i).getReference(),field)) {
                    mutable.replaceInstruction(index, new BuilderInstruction21c(Opcode.CONST_STRING, ((TwoRegisterInstruction)i).getRegisterA(), ANDROID));
                    changed++;
                }
            }
            if (changed != 1) throw new IOException("Getter pattern mismatch " + m);
        }
        if (writes) {
            if (!m.getReturnType().equals("V") || impl.getRegisterCount() < 2) throw new IOException("Unsupported field writer " + m);
            int words = 1;
            for (CharSequence p : m.getParameterTypes()) words += (p.toString().equals("J") || p.toString().equals("D")) ? 2 : 1;
            int receiver = impl.getRegisterCount() - words;
            if (receiver < 0 || receiver > 65535) throw new IOException("Invalid receiver register " + m);
            int returns = 0;
            for (int index = mutable.getInstructions().size()-1; index >= 0; index--) {
                if (mutable.getInstructions().get(index).getOpcode() != Opcode.RETURN_VOID) continue;
                // Keep the old return label on the first inserted instruction, including branch targets.
                mutable.replaceInstruction(index, new BuilderInstruction22x(Opcode.MOVE_OBJECT_FROM16, 1, receiver));
                mutable.addInstruction(index+1, new BuilderInstruction21c(Opcode.CONST_STRING, 0, ANDROID));
                mutable.addInstruction(index+2, new BuilderInstruction22c(Opcode.IPUT_OBJECT, 0, 1, field));
                mutable.addInstruction(index+3, new BuilderInstruction10x(Opcode.RETURN_VOID));
                returns++;
            }
            if (returns == 0) throw new IOException("No normal exit in " + m);
        }
        methodsChanged++;
        return new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),mutable);
    }
    private static ClassDef patchClass(ClassDef c) throws IOException {
        FieldReference field = resolveField(c);
        List<Method> methods = new ArrayList<>();
        int before = methodsChanged;
        for (Method m : c.getMethods()) methods.add(patchMethod(m,field));
        if (methodsChanged-before < 3) throw new IOException("Incomplete model coverage " + c.getType());
        report.add(c.getType()+" field="+field.getName()+" methods="+(methodsChanged-before));
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    // 只修复国际版已有的 HTTP 公共参数写入点，按参数组合和 Map.put 的寄存器识别，不增加国内版功能。
    private static int httpCount;
    private static ClassDef patchHttp(ClassDef c) throws IOException {
        Map<Method,Method> changes = new HashMap<>();
        for (Method m : c.getMethods()) {
            if (!m.getName().equals("addCommonParam") || m.getImplementation()==null ||
                !m.getReturnType().equals("V") || m.getParameterTypes().size()!=1 ||
                !m.getParameterTypes().get(0).toString().equals("Ljava/util/Map;")) continue;
            MutableMethodImplementation impl=new MutableMethodImplementation(m.getImplementation());
            List<BuilderInstruction> ins=impl.getInstructions();
            Set<String> keys=new HashSet<>();
            int key=-1;
            for(int i=0;i<ins.size();i++){
                Instruction op=ins.get(i);
                if(op.getOpcode()!=Opcode.CONST_STRING && op.getOpcode()!=Opcode.CONST_STRING_JUMBO) continue;
                String s=((StringReference)((ReferenceInstruction)op).getReference()).getString();
                keys.add(s);
                if(s.equals("mobi_app")) key=key==-1?i:-2;
            }
            if(!keys.containsAll(Arrays.asList("platform","mobi_app","build","channel","c_locale","appkey")))continue;
            if(key<0)throw new IOException("Ambiguous HTTP parameter writer "+m);
            int k=((OneRegisterInstruction)ins.get(key)).getRegisterA();
            int put=key+1;
            if(put+2<ins.size() && ins.get(put).getOpcode()==Opcode.INVOKE_STATIC &&
               ins.get(put+1).getOpcode()==Opcode.MOVE_RESULT_OBJECT)put+=2;
            if(put>=ins.size() || ins.get(put).getOpcode()!=Opcode.INVOKE_INTERFACE)
                throw new IOException("Unsupported HTTP writer "+m);
            BuilderInstruction35c call=(BuilderInstruction35c)ins.get(put);
            MethodReference ref=(MethodReference)call.getReference();
            int v=call.getRegisterE();
            if(!ref.getDefiningClass().equals("Ljava/util/Map;") || !ref.getName().equals("put") ||
               call.getRegisterCount()!=3 || call.getRegisterD()!=k || v==k || v==call.getRegisterC())
                throw new IOException("Unexpected HTTP map "+m);
            int result=put==key+1?key-1:put-1;
            if(result<0 || ins.get(result).getOpcode()!=Opcode.MOVE_RESULT_OBJECT ||
               ((OneRegisterInstruction)ins.get(result)).getRegisterA()!=v)
                throw new IOException("Unrecognized mobi_app value "+m);
            impl.replaceInstruction(result,new BuilderInstruction31c(Opcode.CONST_STRING_JUMBO,v,ANDROID));
            changes.put(m,new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),impl));
            report.add("HTTP "+c.getType()+" addCommonParam mobi_app=android");
            httpCount++;
        }
        if(changes.isEmpty())return c;
        List<Method> methods=new ArrayList<>();
        for(Method m:c.getMethods())methods.add(changes.getOrDefault(m,m));
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    private static final String URI="Landroid/net/Uri;", ROUTE="Llocal/bili/HomeRoute;";
    private static int routes;
    private static ClassDef routerHelper(File patcher) throws IOException {
        try(InputStream in=new FileInputStream(patcher)){
            DexBackedDexFile d=new DexBackedDexFile(null,readAll(in));
            for(ClassDef c:d.getClasses()) if(ROUTE.equals(c.getType()))return ImmutableClassDef.of(c);
        }
        throw new IOException("Missing HomeRoute helper");
    }
    private static int gsonFeeds;
    private static final String GSON_FEED="Lcom/bilibili/pegasus/request/PegasusGsonParser;";
    private static ClassDef patchGson(ClassDef c,boolean standard) throws IOException {
        List<Method> methods=new ArrayList<>();
        for(Method m:c.getMethods()){
            if(!m.getName().equals("read")||m.getImplementation()==null){methods.add(m);continue;}
            MutableMethodImplementation impl=new MutableMethodImplementation(m.getImplementation());
            List<BuilderInstruction> ins=impl.getInstructions();
            int at=-1;
            for(int i=1;i<ins.size()-1;i++){
                if(!(ins.get(i) instanceof ReferenceInstruction))continue;
                Reference ref=((ReferenceInstruction)ins.get(i)).getReference();
                if(ref instanceof StringReference && "card_type".equals(((StringReference)ref).getString())){
                    if(at!=-1)throw new IOException("Ambiguous card type lookup");
                    at=i;
                }
            }
            if(at<0){methods.add(m);continue;}
            if(ins.get(at-1).getOpcode()!=Opcode.MOVE_RESULT_OBJECT ||
               !(ins.get(at) instanceof OneRegisterInstruction) ||
               ins.get(at+1).getOpcode()!=Opcode.INVOKE_VIRTUAL ||
               !m.getReturnType().startsWith("L"))throw new IOException("Unsupported card type lookup");
            int obj=((OneRegisterInstruction)ins.get(at-1)).getRegisterA();
            int tmp=((OneRegisterInstruction)ins.get(at)).getRegisterA();
            BuilderInstruction35c lookup=(BuilderInstruction35c)ins.get(at+1);
            if(tmp==obj || lookup.getRegisterCount()!=2 || lookup.getRegisterC()!=obj || lookup.getRegisterD()!=tmp)
                throw new IOException("Unexpected card registers");
            // 复用即将写入 card_type 的寄存器。返回 null 的卡片由列表解析器丢弃。
            MethodReference helper=new org.jf.dexlib2.immutable.reference.ImmutableMethodReference(ROUTE,standard?"skipOrNormalize":"skipCard",Collections.singletonList("Ljava/lang/Object;"),"Z");
            Label keep=impl.newLabelForIndex(at);
            impl.addInstruction(at,new BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE,obj,1,helper));
            impl.addInstruction(at+1,new BuilderInstruction11x(Opcode.MOVE_RESULT,tmp));
            impl.addInstruction(at+2,new BuilderInstruction21t(Opcode.IF_EQZ,tmp,keep));
            impl.addInstruction(at+3,new BuilderInstruction21s(Opcode.CONST_16,tmp,0));
            impl.addInstruction(at+4,new BuilderInstruction11x(Opcode.RETURN_OBJECT,tmp));
            methods.add(new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),impl));
            gsonFeeds++;
            report.add("Home feed Gson before card conversion "+c.getType());
        }
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    private static int feeds;
    private static final String FEED="Lcom/bilibili/pegasus/api/modelv2/PegasusFeedResponse;";
    private static ClassDef patchFeed(ClassDef c,boolean standard) throws IOException {
        List<Method> methods=new ArrayList<>();
        boolean changed=false;
        for(Method m:c.getMethods()){
            if(!m.getName().equals("convert") || m.getImplementation()==null){methods.add(m);continue;}
            boolean home=false;
            for(Instruction op:m.getImplementation().getInstructions()){
                if(op instanceof ReferenceInstruction){
                    Reference ref=((ReferenceInstruction)op).getReference();
                    if(ref instanceof StringReference && ((StringReference)ref).getString().equals("TMIndexApiParser"))home=true;
                }
            }
            if(!home){methods.add(m);continue;}
            MutableMethodImplementation impl=new MutableMethodImplementation(m.getImplementation());
            List<BuilderInstruction> ins=impl.getInstructions();
            int sites=0;
            for(int i=ins.size()-1;i>=0;i--){
                if(ins.get(i).getOpcode()!=Opcode.IPUT_OBJECT)continue;
                FieldReference f=(FieldReference)((ReferenceInstruction)ins.get(i)).getReference();
                if(!f.getDefiningClass().equals(FEED)||!f.getName().equals("items"))continue;
                if(i<2 || ins.get(i-1).getOpcode()!=Opcode.MOVE_RESULT_OBJECT || ins.get(i-2).getOpcode()!=Opcode.INVOKE_VIRTUAL)
                    throw new IOException("Unsupported home items parser");
                BuilderInstruction35c call=(BuilderInstruction35c)ins.get(i-2);
                MethodReference ref=(MethodReference)call.getReference();
                if(call.getRegisterCount()!=2 || !ref.getParameterTypes().equals(Collections.singletonList("Lcom/alibaba/fastjson/JSONArray;")) ||
                   !ref.getReturnType().equals("Ljava/util/ArrayList;") || ((OneRegisterInstruction)ins.get(i-1)).getRegisterA()!=((TwoRegisterInstruction)ins.get(i)).getRegisterA())
                    throw new IOException("Unexpected home conversion");
                MethodReference helper=new org.jf.dexlib2.immutable.reference.ImmutableMethodReference(ROUTE,standard?"normalize":"filter",Collections.singletonList("Ljava/lang/Object;"),"V");
                impl.replaceInstruction(i-2,new BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE,call.getRegisterD(),1,helper));
                impl.addInstruction(i-1,new BuilderInstruction35c(Opcode.INVOKE_VIRTUAL,2,call.getRegisterC(),call.getRegisterD(),0,0,0,ref));
                sites++;
            }
            if(sites==0){methods.add(m);continue;}
            methods.add(new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),impl));
            report.add("Home feed before conversion "+c.getType()+" sites="+sites);
            changed=true;
            feeds++;
        }
        if(!changed)return c;
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    private static ClassDef patchRoute(ClassDef c) throws IOException {
        Map<Method,Method> changes=new HashMap<>();
        for(Method m:c.getMethods()){
            if(m.getImplementation()==null || !m.getReturnType().equals("Lcom/bilibili/lib/blrouter/RouteResponse;") ||
               !m.getParameterTypes().contains("Lcom/bilibili/pegasus/ext/router/UriType;") ||
               !m.getParameterTypes().contains(URI))continue;
            boolean story=false,click=false;
            int pos=-1,index=0;
            for(Instruction op:m.getImplementation().getInstructions()){
                if(op instanceof ReferenceInstruction){
                    Reference ref=((ReferenceInstruction)op).getReference();
                    if(ref instanceof StringReference){
                        String s=((StringReference)ref).getString();
                        story|=s.equals("from_spmid");
                        click|=s.equals("from_module");
                    }
                    if(ref instanceof MethodReference && op.getOpcode()==Opcode.INVOKE_VIRTUAL){
                        MethodReference r=(MethodReference)ref;
                        if(r.getDefiningClass().equals("Landroid/net/Uri$Builder;") &&
                           r.getName().equals("build") && r.getReturnType().equals(URI)){
                            if(pos!=-1)throw new IOException("Ambiguous router URI builder "+m);
                            pos=index+1;
                        }
                    }
                }
                index++;
            }
            if(!story || !click || pos<0)continue;
            MutableMethodImplementation impl=new MutableMethodImplementation(m.getImplementation());
            BuilderInstruction result=impl.getInstructions().get(pos);
            if(result.getOpcode()!=Opcode.MOVE_RESULT_OBJECT)throw new IOException("No built URI");
            int v=((OneRegisterInstruction)result).getRegisterA();
            MethodReference helper=new org.jf.dexlib2.immutable.reference.ImmutableMethodReference(
                ROUTE,"standard",Collections.singletonList(URI),URI);
            // from_spmid 在最终构造链接时才会补齐。
            impl.addInstruction(pos+1,new BuilderInstruction3rc(Opcode.INVOKE_STATIC_RANGE,v,1,helper));
            impl.addInstruction(pos+2,new BuilderInstruction11x(Opcode.MOVE_RESULT_OBJECT,v));
            changes.put(m,new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),impl));
            report.add("Home recommendation route "+c.getType()+" "+m.getName());
            routes++;
        }
        if(changes.isEmpty())return c;
        List<Method> methods=new ArrayList<>();
        for(Method m:c.getMethods())methods.add(changes.getOrDefault(m,m));
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    // 播放页隐藏独立的竖屏模式按钮，保留旁边的普通全屏按钮和屏幕旋转功能。
    private static final String STORY_BUTTON="Lcom/bilibili/app/gemini/player/widget/story/GeminiPlayerFullStoryWidget;";
    private static int buttons;
    private static ClassDef hideStoryButton(ClassDef c) throws IOException {
        List<Method> methods=new ArrayList<>();
        for(Method m:c.getMethods()){
            if(!m.getName().equals("setVisibility") || !m.getParameterTypes().equals(Collections.singletonList("I"))
                || !m.getReturnType().equals("V") || m.getImplementation()==null || AccessFlags.STATIC.isSet(m.getAccessFlags())){
                methods.add(m);continue;
            }
            MutableMethodImplementation impl=new MutableMethodImplementation(m.getImplementation());
            int arg=impl.getRegisterCount()-1;
            if(arg<1 || arg>255)throw new IOException("Invalid widget register");
            impl.addInstruction(0,new BuilderInstruction21s(Opcode.CONST_16,arg,8));
            methods.add(new ImmutableMethod(m.getDefiningClass(),m.getName(),m.getParameters(),m.getReturnType(),m.getAccessFlags(),m.getAnnotations(),m.getHiddenApiRestrictions(),impl));
            buttons++;
            report.add("Hidden "+c.getType()+" setVisibility");
        }
        return new ImmutableClassDef(c.getType(),c.getAccessFlags(),c.getSuperclass(),c.getInterfaces(),c.getSourceFile(),c.getAnnotations(),c.getFields(),methods);
    }
    private static Map<String,byte[]> patchDex(ZipFile apk, File patcher, boolean standard) throws Exception {
        Map<String,byte[]> replacements = new LinkedHashMap<>();
        Set<String> found = new HashSet<>();
        Enumeration<? extends ZipEntry> entries = apk.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.getName().matches("classes(?:[0-9]+)?\\.dex")) continue;
            byte[] data;
            try (InputStream in = apk.getInputStream(entry)) { data = readAll(in); }
            DexBackedDexFile dex = new DexBackedDexFile(null,data);
            boolean relevant = false;
            for(StringReference str:dex.getStringReferences()) if(str.getString().equals("addCommonParam") || str.getString().equals("from_module") || str.getString().equals("TMIndexApiParser")){relevant=true;break;}
            for (ClassDef c : dex.getClasses()) if (GSON_FEED.equals(c.getType()) || STORY_BUTTON.equals(c.getType()) || MODELS.contains(c.getType())) { relevant = true; break; }
            if (!relevant) continue;
            int changesBefore=gsonFeeds+feeds+buttons+httpCount+methodsChanged, feedsBefore=feeds;
            List<ClassDef> classes = new ArrayList<>();
            for (ClassDef c : dex.getClasses()) {
                if (MODELS.contains(c.getType())) {
                    if (!found.add(c.getType())) throw new IOException("Duplicate model " + c.getType());
                    classes.add(patchClass(c));
                }
                else if(standard && STORY_BUTTON.equals(c.getType())) classes.add(hideStoryButton(c));
                else if(GSON_FEED.equals(c.getType()))classes.add(patchGson(c,standard));
                else classes.add(patchFeed(standard?patchRoute(patchHttp(c)):patchHttp(c),standard));
            }
            if(feeds!=feedsBefore) classes.add(routerHelper(patcher));
            else if(changesBefore==gsonFeeds+feeds+buttons+httpCount+methodsChanged)continue;
            MemoryDataStore store = new MemoryDataStore(data.length+65536);
            DexPool.writeTo(store, new ImmutableDexFile(dex.getOpcodes(),classes));
            replacements.put(entry.getName(),store.getData());
            System.out.println("Rebuilt " + entry.getName());
        }
        boolean kotlin = found.contains("Lcom/bapis/bilibili/metadata/KMetadata;") && found.contains("Lcom/bapis/bilibili/metadata/device/KDevice;");
        boolean proto = found.contains("Lcom/bapis/bilibili/metadata/Metadata;") && found.contains("Lcom/bapis/bilibili/metadata/device/Device;");
        if (!kotlin && !proto) throw new IOException("No complete supported request-model pair");
        for (String prefix : new String[]{"Lcom/bapis/bilibili/metadata/KMetadata;", "Lcom/bapis/bilibili/metadata/device/KDevice;"})
            if (found.contains(prefix) != kotlin) throw new IOException("Incomplete Kotlin pair");
        for (String prefix : new String[]{"Lcom/bapis/bilibili/metadata/Metadata;", "Lcom/bapis/bilibili/metadata/device/Device;"})
            if (found.contains(prefix) != proto) throw new IOException("Incomplete protobuf pair");
        if(httpCount==0) throw new IOException("No compatible HTTP common parameter writer");
        if(standard && buttons!=1)throw new IOException("Expected one story button, found "+buttons);
        if(gsonFeeds!=1)throw new IOException("No supported home Gson parser");
        if(feeds!=1)throw new IOException("Expected one home feed parser, found "+feeds);
        if(standard && routes!=1)throw new IOException("Expected one home router, found "+routes);
        return replacements;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[65536]; int n;
        while ((n=in.read(buffer))!=-1) out.write(buffer,0,n);
        return out.toByteArray();
    }
    private static int u16(byte[] b,int p) { return (b[p]&255)|((b[p+1]&255)<<8); }
    private static long u32(byte[] b,int p) { return (u16(b,p)&65535L)|((long)u16(b,p+2)<<16); }
    private static void put16(byte[] b,int p,int n) { b[p]=(byte)n; b[p+1]=(byte)(n>>>8); }
    private static void put32(byte[] b,int p,long n) { put16(b,p,(int)n); put16(b,p+2,(int)(n>>>16)); }
    private static void copy(RandomAccessFile in,OutputStream out,long count,byte[] buffer) throws IOException {
        while (count>0) { int n=in.read(buffer,0,(int)Math.min(count,buffer.length)); if(n<0)throw new EOFException(); out.write(buffer,0,n); count-=n; }
    }
    // Preserve every other entry's compressed payload, with 4 KiB-independent DEX and 16 KiB native alignment.
    private static void rebuildZip(File source,File dest,Map<String,byte[]> replacements) throws Exception {
        try(RandomAccessFile in=new RandomAccessFile(source,"r"); OutputStream out=new BufferedOutputStream(new FileOutputStream(dest),1024*1024)) {
            int tailSize=(int)Math.min(in.length(),65557);
            byte[] tail=new byte[tailSize]; in.seek(in.length()-tailSize); in.readFully(tail);
            int end=-1;
            for(int i=tail.length-22;i>=0;i--) if(u32(tail,i)==0x06054b50L && i+22+u16(tail,i+20)==tail.length) {end=i;break;}
            if(end<0 || u16(tail,end+4)!=0 || u16(tail,end+6)!=0) throw new IOException("Unsupported ZIP footer");
            int count=u16(tail,end+10); long cd=u32(tail,end+16);
            if(count==65535 || cd==0xffffffffL)throw new IOException("ZIP64 not supported");
            List<byte[]> central=new ArrayList<>();
            in.seek(cd);
            for(int i=0;i<count;i++) {
                byte[] h=new byte[46]; in.readFully(h);
                if(u32(h,0)!=0x02014b50L)throw new IOException("Invalid central entry");
                byte[] e=Arrays.copyOf(h,46+u16(h,28)+u16(h,30)+u16(h,32));
                in.readFully(e,46,e.length-46); central.add(e);
            }
            long position=0; byte[] buffer=new byte[1024*1024];
            for(byte[] c:central) {
                String name=new String(c,46,u16(c,28),StandardCharsets.UTF_8);
                int flags=u16(c,8)&~8, method=u16(c,10);
                if((flags&1)!=0)throw new IOException("Encrypted ZIP entry");
                long oldOffset=u32(c,42), compressed=u32(c,20), size=u32(c,24), crc=u32(c,16);
                byte[] local=new byte[30]; in.seek(oldOffset); in.readFully(local);
                if(u32(local,0)!=0x04034b50L)throw new IOException("Invalid local entry");
                int nameSize=u16(local,26), extraSize=u16(local,28);
                byte[] nameBytes=new byte[nameSize],extra=new byte[extraSize]; in.readFully(nameBytes); in.readFully(extra);
                long dataOffset=in.getFilePointer();
                byte[] replacement=replacements.get(name);
                if(replacement!=null) { method=0; compressed=size=replacement.length; CRC32 h=new CRC32(); h.update(replacement); crc=h.getValue(); }
                if(method==0) {
                    int alignment=(name.startsWith("lib/")&&name.endsWith(".so"))?16384:4;
                    if((position+30+nameSize+extra.length)%alignment!=0) {
                        int pad=(int)((alignment-(position+30+nameSize+extra.length+4)%alignment)%alignment);
                        int oldLength=extra.length; extra=Arrays.copyOf(extra,oldLength+4+pad);
                        put16(extra,oldLength,0xd935); put16(extra,oldLength+2,pad);
                        if(extra.length>65535)throw new IOException("Alignment extra too large");
                    }
                }
                put16(local,6,flags); put16(local,8,method); put32(local,14,crc); put32(local,18,compressed); put32(local,22,size); put16(local,28,extra.length);
                put16(c,8,flags); put16(c,10,method); put32(c,16,crc); put32(c,20,compressed); put32(c,24,size); put32(c,42,position);
                out.write(local); out.write(nameBytes); out.write(extra);
                if(replacement!=null) out.write(replacement); else {in.seek(dataOffset); copy(in,out,compressed,buffer);}
                position+=30+nameBytes.length+extra.length+compressed;
            }
            long centralOffset=position;
            for(byte[] c:central) {out.write(c); position+=c.length;}
            byte[] footer=new byte[22]; put32(footer,0,0x06054b50L); put16(footer,8,count); put16(footer,10,count);
            put32(footer,12,position-centralOffset); put32(footer,16,centralOffset); out.write(footer);
        }
    }
    private static String sha(File file) throws Exception {
        MessageDigest d=MessageDigest.getInstance("SHA-256"); byte[] buffer=new byte[1024*1024];
        try(InputStream in=new FileInputStream(file)) {int n;while((n=in.read(buffer))!=-1)d.update(buffer,0,n);}
        StringBuilder s=new StringBuilder(); for(byte b:d.digest())s.append(String.format(Locale.ROOT,"%02x",b&255)); return s.toString();
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=5)throw new IllegalArgumentException("Usage: MobiPatcher original.apk output.apk state.sh patcher.dex native|standard");
        if(!args[4].equals("standard") && !args[4].equals("native"))throw new IllegalArgumentException("Invalid playback mode");
        File source=new File(args[0]),dest=new File(args[1]),state=new File(args[2]);
        if(source.getCanonicalPath().equals(dest.getCanonicalPath()))throw new IOException("Output would overwrite source");
        String sourceSha=sha(source);
        Map<String,byte[]> replacements;
        try(ZipFile apk=new ZipFile(source)) {replacements=patchDex(apk,new File(args[3]),args[4].equals("standard"));}
        rebuildZip(source,dest,replacements);
        try(ZipFile apk=new ZipFile(dest)) {
            for(String name:replacements.keySet()) {
                try(InputStream in=apk.getInputStream(apk.getEntry(name))) {
                    if(!Arrays.equals(readAll(in),replacements.get(name)))throw new IOException("DEX roundtrip failed");
                }
            }
        }
        try(Writer w=new OutputStreamWriter(new FileOutputStream(state),StandardCharsets.UTF_8)) {
            w.write("ORIGINAL_SHA="+sourceSha+"\nPATCHED_SHA="+sha(dest)+"\n");
        }
        try(Writer w=new OutputStreamWriter(new FileOutputStream(state.getPath()+".report"),StandardCharsets.UTF_8)) {
            for(String line:report)w.write(line+"\n");
        }
        System.out.println("Patched "+(report.size()-httpCount-routes-buttons-feeds-gsonFeeds)+" models, "+httpCount+" HTTP writers, "+methodsChanged+" methods");
    }
}
