package com.vzlesia.chess;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;

final class UpdateManager {
    static final String BUNDLED = BuildConfig.BUNDLED_VERSION;
    static final String BASE = "https://raw.githubusercontent.com/" + BuildConfig.UPDATES_REPO + "/main/";
    static final long MAX = 24L * 1024 * 1024;
    private final File root;
    private final PublicKey key;
    private volatile boolean cancelled;
    private volatile HttpsURLConnection connection;
    private final long deadline = SystemClock.elapsedRealtime() + 45000;
    interface Status { void show(String text, int percent); }
    volatile String outcome="Проверка завершена";
    static final class Release {
        final String version, filename, hash, signature;
        final long bytes;
        final JSONObject json;
        Release(JSONObject j) throws Exception {
            json=j; version=j.getString("version"); filename=j.getString("filename");
            hash=j.getString("sha256"); signature=j.getString("signature"); bytes=j.getLong("bytes");
            if(j.getInt("schema")!=1 || !"vzlesian-chess".equals(j.getString("game")) || !version.matches("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}") ||
               !filename.equals("Vzlesian_Chess_"+version+"_DEV.html") || !hash.matches("[a-f0-9]{64}") || bytes<1 || bytes>MAX)
                throw new IOException("Invalid manifest");
        }
        byte[] canonical(){return ("VZCHESS-UPDATE-1\n"+version+"\n"+filename+"\n"+bytes+"\n"+hash+"\n").getBytes(StandardCharsets.UTF_8);}
    }
    UpdateManager(Context context) throws Exception {
        root=new File(context.getFilesDir(),"vz-chess-ota");
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("Cannot create update directory");
        try(InputStream in=context.getAssets().open("vz-update-public.txt")) {
            byte[] der=Base64.decode(new String(read(in,8192),StandardCharsets.US_ASCII).trim(),Base64.DEFAULT);
            key=KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        }
    }
    static int compare(String a,String b){String[] x=a.split("\\."),y=b.split("\\.");for(int i=0;i<3;i++){int c=Integer.compare(Integer.parseInt(x[i]),Integer.parseInt(y[i]));if(c!=0)return c;}return 0;}
    void cancel(){cancelled=true; HttpsURLConnection c=connection; if(c!=null)c.disconnect();}
    private void check() throws IOException {if(cancelled||Thread.currentThread().isInterrupted()||SystemClock.elapsedRealtime()>deadline)throw new IOException("Update interrupted");}
    private static byte[] read(InputStream in,int max)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>max)throw new IOException("Too large");out.write(b,0,n);}return out.toByteArray();}
    private Release verify(byte[] bytes) throws Exception {
        Release r=new Release(new JSONObject(new String(bytes,StandardCharsets.UTF_8)));
        Signature s=Signature.getInstance("SHA256withRSA");s.initVerify(key);s.update(r.canonical());
        if(!s.verify(Base64.decode(r.signature,Base64.DEFAULT)))throw new SecurityException("Bad signature");return r;
    }
    private static String hex(byte[] b){StringBuilder s=new StringBuilder();for(byte v:b)s.append(String.format(Locale.ROOT,"%02x",v&255));return s.toString();}
    private boolean valid(File dir){try{
        if(new File(dir,"bad").exists())return false;
        Release r;try(InputStream in=new FileInputStream(new File(dir,"manifest.json"))){r=verify(read(in,16384));}
        if(!dir.getName().equals(r.version)||compare(r.version,BUNDLED)<=0)return false;
        File html=new File(dir,"index.html");if(html.length()!=r.bytes)return false;
        MessageDigest d=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(html)){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1)d.update(b,0,n);}
        return r.hash.equals(hex(d.digest()));
    }catch(Exception e){return false;}}
    List<File> local(){List<File> out=new ArrayList<>();File[] fs=root.listFiles();if(fs!=null)for(File f:fs)if(f.isDirectory()&&valid(f))out.add(f);out.sort((a,b)->compare(b.getName(),a.getName()));return out;}
    void quarantine(File dir){if(dir!=null)try{new File(dir,"bad").createNewFile();}catch(IOException ignored){}}
    private HttpsURLConnection open(String path)throws Exception{
        check(); HttpsURLConnection c=(HttpsURLConnection)new URL(BASE+path).openConnection();connection=c;
        c.setConnectTimeout(10000);c.setReadTimeout(15000);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
        c.setRequestProperty("Cache-Control","no-cache, no-store, max-age=0");c.setRequestProperty("Pragma","no-cache");c.setRequestProperty("Accept-Encoding","identity");
        int code=c.getResponseCode();if(code!=200){c.disconnect();connection=null;throw new IOException("HTTP "+code);}return c;
    }
    private void close(HttpsURLConnection c){if(c!=null)c.disconnect();else if(connection!=null)connection.disconnect();connection=null;}
    private static void remove(File f){File[] children=f.listFiles();if(children!=null)for(File child:children)remove(child);f.delete();}
    List<File> checkAndDownload(Status status) {
        List<File> old=local();
        for(int attempt=1;attempt<=2;attempt++) {
            try{check();return downloadAttempt(status,old,attempt);}catch(Exception e){
                android.util.Log.w("VzlesiaChessOTA","Attempt "+attempt+": "+e.getClass().getSimpleName());
                if(cancelled)break;
                if(e instanceof SecurityException){outcome="Обновление не прошло проверку подписи или целостности";return old;}
                outcome="Не удалось проверить обновления. Используется сохранённая версия.";
                if(attempt<2 && SystemClock.elapsedRealtime()<deadline){status.show("Повторная попытка "+(attempt+1)+" / 2",-1);try{Thread.sleep(750L*attempt);}catch(InterruptedException ignored){Thread.currentThread().interrupt();break;}}
            }
        }
        return old;
    }
    private List<File> downloadAttempt(Status status,List<File> old,int attempt)throws Exception {
        File stage=null; HttpsURLConnection c=null;
        try{
            String installed=old.isEmpty()?BUNDLED:old.get(0).getName();
            status.show("Проверка обновлений · "+attempt+" / 2",-1);
            c=open("manifest.json?t="+System.currentTimeMillis());byte[] manifest;
            try(InputStream in=c.getInputStream()){manifest=read(in,16384);}finally{close(c);c=null;}
            Release r=verify(manifest);check();
            if(compare(r.version,installed)<=0){outcome="Установлена актуальная версия "+installed;return old;}
            File dest=new File(root,r.version);
            if(dest.exists()){if(new File(dest,"bad").exists()){outcome="Обновление ранее не запустилось. Используется рабочая версия.";return old;}if(valid(dest)){outcome="Обновление готово";return local();}remove(dest);if(dest.exists())throw new IOException("Cannot replace damaged bundle");}
            stage=new File(root,"stage-"+UUID.randomUUID());if(!stage.mkdir())throw new IOException("Cannot stage");
            status.show("Загрузка "+r.version,0);
            c=open(r.filename+"?sha="+r.hash+"&t="+System.currentTimeMillis());MessageDigest digest=MessageDigest.getInstance("SHA-256");long total=0;int last=0;
            try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(new File(stage,"index.html"))){byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1){check();total+=n;if(total>r.bytes)throw new IOException("Too large");digest.update(b,0,n);out.write(b,0,n);int pct=(int)(100*total/r.bytes);if(pct!=last){last=pct;status.show("Загрузка "+r.version,pct);}}out.getFD().sync();}finally{close(c);c=null;}
            status.show("Проверка целостности обновления",100);
            if(total!=r.bytes||!r.hash.equals(hex(digest.digest())))throw new SecurityException("Hash mismatch");
            try(FileOutputStream out=new FileOutputStream(new File(stage,"manifest.json"))){out.write(manifest);out.getFD().sync();}
            check();if(!stage.renameTo(dest))throw new IOException("Atomic promotion failed");stage=null;
            if(!valid(dest)){quarantine(dest);throw new IOException("Invalid installed bundle");}
            outcome="Обновление "+r.version+" готово";return local();
        }finally{close(c);if(stage!=null)remove(stage);}
    }
}
