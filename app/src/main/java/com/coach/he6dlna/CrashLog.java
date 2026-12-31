package com.coach.he6dlna;
import android.content.*;import java.io.*;import java.text.*;import java.util.*;
// v8 全局崩溃捕获：崩溃写到 filesDir/crash.log + SharedPreferences，界面显示摘要方便 coach 截图反馈
public class CrashLog{
  private static boolean installed=false;
  public static synchronized void install(final Context ctx){
    if(installed)return;installed=true;
    final Context app=ctx.getApplicationContext();
    final Thread.UncaughtExceptionHandler prev=Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler(){
      public void uncaughtException(Thread t,Throwable e){
        try{record(app,"未捕获崩溃 线程="+t.getName(),e);}catch(Throwable ignored){}
        if(prev!=null)prev.uncaughtException(t,e);
      }});
  }
  public static void record(Context ctx,String where,Throwable e){
    try{
      String ts=new SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(new Date());
      StringWriter sw=new StringWriter();if(e!=null)e.printStackTrace(new PrintWriter(sw));
      String line=ts+" ["+where+"] "+(e==null?"":e.toString())+"\n"+sw.toString()+"\n";
      File f=new File(ctx.getFilesDir(),"crash.log");
      FileWriter w=new FileWriter(f,true);w.write(line);w.close();
      String summary=ts+" "+where+": "+(e==null?"":e.toString());
      if(summary.length()>220)summary=summary.substring(0,220);
      ctx.getSharedPreferences("he6",0).edit().putString("lastCrash",summary).apply();
    }catch(Throwable ignored){}
  }
  public static String last(Context ctx){
    try{return ctx.getSharedPreferences("he6",0).getString("lastCrash","");}catch(Throwable e){return "";}
  }
  public static void clear(Context ctx){
    try{ctx.getSharedPreferences("he6",0).edit().remove("lastCrash").apply();
      new File(ctx.getFilesDir(),"crash.log").delete();}catch(Throwable ignored){}
  }
}
