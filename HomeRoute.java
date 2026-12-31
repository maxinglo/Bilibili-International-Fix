package local.bili;

import android.net.Uri;

public final class HomeRoute {
    // 首页推荐流在生成卡片前移除竖屏标签并改为普通视频，保留其他推荐理由和 UP 主信息。
    private static java.util.Map members(Object element)throws ReflectiveOperationException{
        if(element==null)return null;
        if(element instanceof java.util.Map)return (java.util.Map)element;
        for(java.lang.reflect.Field f:element.getClass().getDeclaredFields()){
            if(!java.lang.reflect.Modifier.isStatic(f.getModifiers()) && java.util.Map.class.isAssignableFrom(f.getType())){
                f.setAccessible(true);
                return (java.util.Map)f.get(element);
            }
        }
        return null;
    }
    private static String value(Object v)throws org.json.JSONException{
        if(v==null || v instanceof String)return (String)v;
        String s=v.toString();
        if(!s.startsWith("\""))return null;
        return (String)new org.json.JSONTokener(s).nextValue();
    }
    private static Object text(Object old,String s)throws ReflectiveOperationException{
        if(old instanceof String)return s;
        return old.getClass().getConstructor(String.class).newInstance(s);
    }
    static String cleanLabel(String label){
        if(label==null||!label.contains("竖屏"))return label;
        StringBuilder out=new StringBuilder();
        boolean found=false;
        for(String segment:label.split("[|｜·丨]")){
            String part=segment.trim();
            if(part.equals("竖屏")){found=true;continue;}
            if(part.isEmpty())continue;
            if(out.length()>0)out.append(" | ");
            out.append(part);
        }
        return found?out.toString():label;
    }
    // 两种播放模式都从首页推荐中移除含 ad_info 键的整张卡片，包括空值和 is_ad=false 的情况。
    public static boolean skipCard(Object entry){
        try{
            java.util.Map card=members(entry);
            return card!=null && card.containsKey("ad_info");
        }catch(ReflectiveOperationException | RuntimeException ignored){
            return false;
        }
    }
    public static boolean skipOrNormalize(Object entry){
        if(skipCard(entry))return true;
        jsonCard(entry);
        return false;
    }
    public static void filter(Object data){filterList(data,false);}
    public static void normalize(Object data){filterList(data,true);}
    private static void filterList(Object data,boolean standard){
        if(!(data instanceof java.util.List))return;
        java.util.Iterator<?> it=((java.util.List<?>)data).iterator();
        while(it.hasNext()){
            Object item=it.next();
            if(skipCard(item))it.remove();
            else if(standard)jsonCard(item);
        }
    }
    @SuppressWarnings({"rawtypes","unchecked"})
    private static void jsonCard(Object entry){
        try{
            java.util.Map card=members(entry);
            if(card==null)return;
            Object raw=card.get("uri");
            String link=value(raw);
            if(link==null||!(link.startsWith("bilibili://story/")||link.startsWith("bilibili://video/")))return;
            Uri u=Uri.parse(link);
            if(u.getEncodedPath()==null || !u.getEncodedPath().matches("/[1-9][0-9]{0,18}/?"))return;
            if("story".equals(u.getAuthority())){
                card.put("uri",text(raw,u.buildUpon().authority("video").build().toString()));
                for(String k:new String[]{"goto","card_goto"}){
                    String v=value(card.get(k));
                    if("story".equals(v)||"vertical_av".equals(v))card.put(k,text(raw,"av"));
                }
                card.remove("story_card_icon");
                card.remove("story_args");
            }
            for(String k:new String[]{"badge_style","rcmd_reason_style","rcmd_reason","sub_rcmd_reason","sub_rcmd_reason_style","badge"}){
                Object tag=card.get(k);
                if(tag==null)continue;
                java.util.Map t=tag instanceof String?null:members(tag);
                Object original=t==null?tag:t.get("text");
                String label=value(original);
                String cleaned=cleanLabel(label);
                if(label==null||label.equals(cleaned))continue;
                if(cleaned.isEmpty())card.remove(k);
                else if(t!=null)t.put("text",text(original,cleaned));
                else card.put(k,text(original,cleaned));
            }
        }catch(ReflectiveOperationException | org.json.JSONException | RuntimeException ignored){
            // 不兼容的单张卡片继续交给客户端解析。
        }
    }

    // 仅把首页推荐的单个竖屏视频送进普通详情页，保留原视频、分 P 和画面比例，其他来源按原逻辑打开。
    public static Uri standard(Uri uri) {
        if (uri == null || !"bilibili".equals(uri.getScheme()) || !"story".equals(uri.getAuthority())) return uri;
        String path = uri.getEncodedPath();
        if (path == null || !path.matches("/[1-9][0-9]{0,18}/?")) return uri;
        if (!"tm.recommend.0.0".equals(uri.getQueryParameter("from_spmid"))) return uri;
        return uri.buildUpon().authority("video").build();
    }
}
