package com.coach.he6dlna;
import android.app.*;import android.content.*;import android.database.Cursor;import android.media.*;import android.net.*;import android.net.wifi.*;import android.os.*;import android.provider.OpenableColumns;
import java.io.*;import java.net.*;import java.util.*;import java.util.regex.*;
// v11 原文件直推：本地音乐文件(DSD DSF/DFF、FLAC、WAV等)HTTP原样伺服，耳机自己拉文件解码=真原码流
// (捕获投放上限48kHz/1536kbps；DSD128 11289kbps、192k/24bit 9240kbps只有原文件直推才送得到)
// v1.9 按同事共识:DSD优先剥DSF/DFF容器推裸DSD流(MIME audio/x-dsd,DIDL标原生率
// 如DSD512=22579200Hz/1bit,绕PCM 768k上限,bit原样不降音质);裸流被拒/约7秒未播
// ->DoP原生打包(bit同样原样,载波176.4/352.8/705.6/1411.2kHz)->PCM仅兜底。
// 不做512抽取降256/128:抽bit会混叠超声噪声进音频带、降音质;256/128文件本身即裸流原生推。
// 注意:DSD512的DoP载波1411.2kHz超过HE6标称PCM 768kHz,可能被拒后落PCM兜底;
// 裸流/DoP若被耳机误当PCM播会出噪声,首次试听务必先调低音量。
// v2.2 coach实测v2.0 DSD512直推无声,排查旧降级链为何没落到能响的方式:
//  ①旧判定只看everPlaying:耳机回PLAYING却无声(假活)就永不降级;
//  ②GetTransportInfo查询失败(info=null)时整轮跳过,降级永不触发;
//  ③每档等7秒+监控2秒一轮+位置查询发两次,落到PCM要15秒以上;
//  ④PCM兜底只有352.8/384k一档,渲染器DLNA路径上限若低于此就永远无声;
//  ⑤降级换URI前不发Stop,渲染器卡在旧状态可能忽略新URI。
// v2.2:加长阶梯(裸x-dsd/裸audio-dsd/原容器/DoP/DoP换MIME/PCM352/176/88/44k,
// 前五档bit原样),快速无声判定(未拉流2.6s/只探测3.6s/未确认5.5s/位置未推进9s),
// PLAYING+位置推进+字节在流才判定已响并锁定(同率下一首直达),降级前先Stop,
// 诊断逐步记录每档SetURI/Play返回码、状态、位置、已伺服字节与降级原因。
// v2.3 coach实测v2.2 DSD播放卡顿:播一会停住没声音,过一会才有,要调耳机音量才继续。
// 排查:①DSF按4KB block逐声道小读+逐块分配,SAF/FUSE下吞吐抖动,耳机缓冲耗尽就停;
// ②伺服chunk/缓冲太小(64~128KB)且逐chunk flush,生成一抖socket就断粮;
// ③耳机新旧连接并行拉流抢带宽/CPU,旧残流不关;④WiFi/Wake锁只在首次启动拿,
// 复用切歌不复查;⑤断流后无自动恢复,只能靠调音量唤醒渲染器。
// v2.3:大缓冲(发送缓冲2MB+输出1MB+chunk256KB级)+预缓冲队列(先攒约1.5秒数据再喂
// socket,生成/读盘抖动由队列吸收)+DSF整段bulk读+伺服线程urgent优先级+单活流
// (新GET关旧连接)+推前预热文件缓存+WiFi/Wake锁每推/监控复查+卡顿看门狗自动恢复
// (Play+同音量唤醒→Seek当前位+Play→降一档保响),不靠手动调音量。
public class FileService extends Service{
  static volatile boolean active=false,pausedState=false;
  static volatile String title="",diag="",muteState="";
  static volatile long posMs=0,durMs=0;static volatile int index=0,count=0,uiVol=50;
  static volatile byte[] coverBytes=null;static volatile int coverIndex=-1;static volatile String metaTitle="",metaArtist="";
  static volatile String nativeInfo="原生 —",streamInfo="推流 —"; // 封面栏底部两排小字
  volatile int seekGen=0;final java.util.Map<Integer,byte[]> coverCache=Collections.synchronizedMap(new HashMap<Integer,byte[]>());volatile String lastSoapError="";volatile long rangeReqs=0;volatile String lastRange="";
  String ctrl,rcCtrl,cmCtrl;volatile int pushMode=0;volatile String sinkInfo="";volatile boolean run,paused;int desiredVol=50;volatile int sessionGen=0;final Object dataLock=new Object();
  List<Uri> files=new ArrayList<>();List<String> names=new ArrayList<>();List<Long> sizes=new ArrayList<>();List<Long> durs=new ArrayList<>();List<String> coverUris=new ArrayList<>();
  ServerSocket server;String baseUrl;volatile int cur=0;volatile long playStartAt=0,lastPushAt=0;
  volatile boolean everPlaying=false;volatile long bytesServed=0,rateWinStart=0,rateWinBytes=0;volatile double rateKBs=0;
  // v2.2每档尝试的证据:按pushMode分别记HTTP请求/已伺服字节,旧连接残流不污染新档判定
  final long[] bytesByMode=new long[16];final long[] httpByMode=new long[16];
  volatile long attemptBytesStart=0,attemptHttpStart=0,attemptMaxPos=0,attemptPosAdvanceAt=0,lastFetchAt=0;
  volatile boolean attemptVerified=false,attemptFinalRetried=false,stopBeforePush=false;
  volatile int attemptNo=0;volatile String attemptLog="",lastFetch="";
  static final java.util.Map<String,Integer> verifiedModes=Collections.synchronizedMap(new HashMap<String,Integer>()); // 本次运行内同采样率已验证方式
  WifiManager.WifiLock wifiLock;PowerManager.WakeLock wakeLock;Handler mainHandler=new Handler(Looper.getMainLooper());Runnable pendingVol=null;
  // v2.3单活流+卡顿看门狗
  final Object streamLock=new Object();volatile Socket activeStream=null;volatile int streamGen=0;
  volatile long lastPosSeen=-1,lastPosAdvanceWall=0,lastBytesWall=0,lastBytesSeen=0,lastRecoveryAt=0;
  volatile int stallStep=0,recoveries=0;
  public IBinder onBind(Intent i){return null;}
  public int onStartCommand(Intent i,int f,int id){CrashLog.install(this);try{return onStart0(i);}catch(Throwable e){CrashLog.record(this,"直推服务",e);diag="直推启动失败已记录："+e;active=false;run=false;try{stopForeground(true);}catch(Throwable ignored){}try{stopSelf();}catch(Throwable ignored){}return START_NOT_STICKY;}}
  int onStart0(Intent i){
    String a=i==null?null:i.getAction();
    if("STOP".equals(a)){stopAll();stopSelf();return START_NOT_STICKY;}
    if("PAUSE".equals(a)){paused=true;pausedState=true;new Thread(()->{try{soap("Pause","<InstanceID>0</InstanceID>");}catch(Exception ignored){}}).start();return START_STICKY;}
    if("RESUME".equals(a)){paused=false;pausedState=false;playStartAt=System.currentTimeMillis(); // 恢复播放重置无声判定计时,暂停时长不算无声
      new Thread(()->{try{soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Exception ignored){}}).start();return START_STICKY;}
    if("NEXT".equals(a)){new Thread(this::nextManual).start();return START_STICKY;}
    if("PREV".equals(a)){new Thread(this::prev).start();return START_STICKY;}
    if("SEEK".equals(a)){final int pm=i.getIntExtra("permille",-1);final int gen=++seekGen;new Thread(()->{try{Thread.sleep(350);}catch(Exception ignored){}if(gen==seekGen)seekPermille(pm);}).start();return START_STICKY;} // v14防抖:350ms内多次拖动只执行最后一次
    if("VOLUME".equals(a)){setDesiredVol(i.getIntExtra("vol",50));return START_STICKY;}
    if(i==null||i.getStringExtra("ctrl")==null){diag="直推参数缺失，已取消";stopSelf();return START_NOT_STICKY;}
    ArrayList<String> us=i.getStringArrayListExtra("uris");
    if(us==null||us.isEmpty()){diag="没选文件";stopSelf();return START_NOT_STICKY;}
    // v1.3切歌不再重启服务:已在直推且服务器活着就复用(不关服务器、不发Stop、不清列表给旧线程读),
    // 只换数据并push新曲;旧版stopAll+clear列表+旧monitor/handle线程竞态是崩溃(Connection reset/越界)主因
    boolean reuse=active&&run&&server!=null&&baseUrl!=null;
    ctrl=i.getStringExtra("ctrl");rcCtrl=i.getStringExtra("rc");cmCtrl=i.getStringExtra("cm");desiredVol=i.getIntExtra("vol",50);uiVol=desiredVol;
    ArrayList<String> cs=i.getStringArrayListExtra("covers");
    List<Uri> nf=new ArrayList<>();List<String> nn=new ArrayList<>();List<Long> ns=new ArrayList<>(),nd=new ArrayList<>();List<String> nc=new ArrayList<>();
    for(int k=0;k<us.size();k++){Uri u=Uri.parse(us.get(k));nf.add(u);nn.add(displayName(u));ns.add(fileSize(u));nd.add(durationMs(u));
      nc.add(cs!=null&&k<cs.size()&&cs.get(k)!=null?cs.get(k):"");}
    synchronized(dataLock){files=nf;names=nn;sizes=ns;durs=nd;coverUris=nc;coverCache.clear();}
    count=files.size();
    cur=Math.max(0,Math.min(i.getIntExtra("startIndex",0),count-1));index=cur;
    if(reuse){ensureLocks();paused=false;pausedState=false;active=true;pushMode=0;
      final int target=cur;
      new Thread(()->{try{push(target,"点选切歌");applyVolumeNow(desiredVol);}
        catch(Throwable e){CrashLog.record(this,"切歌直推",e);}}).start();
      return START_STICKY;}
    NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
    nm.createNotificationChannel(new NotificationChannel("filecast","原文件直推",NotificationManager.IMPORTANCE_LOW));
    Notification notif=new Notification.Builder(this,"filecast").setContentTitle("DLNA Music Player 原文件直推 v2.3").setContentText(names.get(cur)).setSmallIcon(android.R.drawable.ic_media_play).build();
    try{if(Build.VERSION.SDK_INT>=29)startForeground(2,notif,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);else startForeground(2,notif);}
    catch(Throwable e){CrashLog.record(this,"直推前台服务",e);diag="前台服务启动失败："+e;stopSelf();return START_NOT_STICKY;}
    ensureLocks(); // v2.3 WiFi低延迟锁+Wake锁,复用/监控也会复查补拿
    run=true;paused=false;pausedState=false;active=true;bytesServed=0;
    muteState="原文件直推：耳机自己解码（真原码流）";
    final int gen=++sessionGen;
    new Thread(()->serve(gen)).start();
    new Thread(()->monitorLoop(gen)).start();
    new Thread(()->{try{Thread.sleep(800);applyVolumeNow(desiredVol);}catch(Exception ignored){}}).start();
    return START_STICKY;
  }
  void ensureLocks(){try{
    if(wifiLock==null){WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
      wifiLock=wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"he6dlna-file");wifiLock.setReferenceCounted(false);}
    if(!wifiLock.isHeld())wifiLock.acquire();}catch(Throwable ignored){}
    try{if(wakeLock==null){PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
      wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"he6dlna:file");wakeLock.setReferenceCounted(false);}
    if(!wakeLock.isHeld())wakeLock.acquire();}catch(Throwable ignored){}}
  // v2.3预缓冲队列:生成线程(读盘/打包/转PCM)先把数据攒进队列,喂socket的线程等攒够
  // 约1.5秒(上限等1.2秒)再开始发;之后读盘/CPU抖动由队列(最多约12MB)吸收,socket不断粮。
  class StreamPipe extends OutputStream{
    final java.util.concurrent.ArrayBlockingQueue<byte[]> q=new java.util.concurrent.ArrayBlockingQueue<byte[]>(48);
    final OutputStream sink;final long target;volatile boolean producerDone=false,aborted=false;
    volatile long queued=0;volatile IOException drainError=null;final Thread drainer;volatile boolean finished=false;
    StreamPipe(OutputStream sink,long target){this.sink=sink;this.target=target;
      drainer=new Thread(()->{try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);}catch(Throwable ignored){}
        try{long t0=System.currentTimeMillis();
          while(queued<target&&!producerDone&&System.currentTimeMillis()-t0<1200)Thread.sleep(20);
          while(true){byte[] chunk=q.take();if(chunk.length==0)break;
            queued-=chunk.length;sink.write(chunk);sink.flush();}
        }catch(IOException e){drainError=e;aborted=true;
          try{while(true){byte[] c=q.take();if(c.length==0)break;}}catch(Throwable ignored){}}
        catch(Throwable ignored){}});
      drainer.setDaemon(true);drainer.start();}
    public void write(int b)throws IOException{write(new byte[]{(byte)b},0,1);}
    public void write(byte[] b,int off,int len)throws IOException{
      while(len>0){if(aborted)throw drainError!=null?drainError:new IOException("stream aborted");
        int n=Math.min(len,262144);byte[] chunk=java.util.Arrays.copyOfRange(b,off,off+n);
        try{while(!q.offer(chunk,200,java.util.concurrent.TimeUnit.MILLISECONDS))
          if(aborted)throw drainError!=null?drainError:new IOException("stream aborted");}
        catch(InterruptedException e){throw new IOException(e);}
        queued+=n;off+=n;len-=n;}}
    public void flush(){}
    public void close(){}
    void finish()throws IOException{if(finished)return;finished=true;producerDone=true;
      try{while(!q.offer(new byte[0],200,java.util.concurrent.TimeUnit.MILLISECONDS))
        if(!drainer.isAlive())break;}catch(InterruptedException ignored){}
      try{drainer.join();}catch(InterruptedException ignored){}
      if(drainError!=null)throw drainError;}
  }
  String displayName(Uri u){try{Cursor c=getContentResolver().query(u,null,null,null,null);
    if(c!=null){int k=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);if(c.moveToFirst()&&k>=0){String n=c.getString(k);c.close();if(n!=null)return n;}c.close();}}catch(Exception ignored){}
    String p=u.getLastPathSegment();return p==null?"未知文件":p;}
  long fileSize(Uri u){try{Cursor c=getContentResolver().query(u,null,null,null,null);
    if(c!=null){int k=c.getColumnIndex(OpenableColumns.SIZE);if(c.moveToFirst()&&k>=0&&!c.isNull(k)){long s=c.getLong(k);c.close();return s;}c.close();}}catch(Exception ignored){}
    try{ParcelFileDescriptor p=getContentResolver().openFileDescriptor(u,"r");if(p!=null){long s=p.getStatSize();p.close();return s;}}catch(Exception ignored){}
    return -1;}
  long durationMs(Uri u){MediaMetadataRetriever m=new MediaMetadataRetriever();
    try{m.setDataSource(this,u);String d=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
      return d==null?0:Long.parseLong(d);}catch(Throwable ignored){return 0;}finally{try{m.release();}catch(Exception ignored){}}}
  String ext(String n){int k=n.lastIndexOf('.');return k<0?"":n.substring(k+1).toLowerCase(Locale.US);}
  String mime(String n){String e=ext(n);
    if(e.equals("dsf"))return "audio/x-dsf";if(e.equals("dff"))return "audio/x-dff";
    if(e.equals("flac"))return "audio/flac";if(e.equals("wav")||e.equals("wave"))return "audio/wav";
    if(e.equals("mp3"))return "audio/mpeg";if(e.equals("m4a")||e.equals("aac"))return "audio/mp4";
    if(e.equals("ogg")||e.equals("opus"))return "audio/ogg";if(e.equals("aif")||e.equals("aiff"))return "audio/aiff";
    if(e.equals("ape"))return "audio/x-ape";if(e.equals("wma"))return "audio/x-ms-wma";
    return "application/octet-stream";}
  String mimeFor(int idx){return mimeForMode(pushMode,idx);}
  String mimeForMode(int mode,int idx){
    if(mode==7)return "audio/x-wav"; // DoP换MIME重试
    if(mode==2||mode==3||mode==8||mode==9||mode==10)return "audio/wav";
    if(mode==5)return "audio/dsd"; // 裸流换MIME
    if(mode==1||mode==4)return "audio/x-dsd"; // 裸DSD流
    if(mode==6)return ext(names.get(idx)).equals("dff")?"audio/x-dff":"audio/x-dsf"; // 原容器
    String e=ext(names.get(idx));
    if(e.equals("dsf")||e.equals("dff")){ // v1.1优先用耳机GetProtocolInfo宣告的DSD MIME
      String[] cand={"audio/x-dsf","audio/x-dff","audio/x-dsd","audio/dsd","audio/x-dsdiff"};
      for(String c:cand)if(sinkInfo!=null&&sinkInfo.toLowerCase(Locale.US).contains(c))return c;}
    return mime(names.get(idx));}
  String fileUrl(int idx){String e=(pushMode==2||pushMode==3||pushMode==7||pushMode==8||pushMode==9||pushMode==10)?"wav":((pushMode==4||pushMode==5)?"dsd":(ext(names.get(idx)).isEmpty()?"bin":ext(names.get(idx))));
    return baseUrl+"/file/"+idx+"."+e+"?m="+pushMode;}
  void serve(int gen){try{
    ServerSocket srv=new ServerSocket(0);srv.setReuseAddress(true);server=srv;
    baseUrl="http://"+localIp()+":"+srv.getLocalPort();
    querySinkProtocol();
    if(gen!=sessionGen)return;
    push(cur,"开始直推");
    while(run&&gen==sessionGen){try{Socket s=srv.accept();new Thread(()->handle(s)).start();}
      catch(IOException e){if(run&&gen==sessionGen){try{Thread.sleep(500);}catch(Exception ignored){}}else break;}}
  }catch(Throwable e){if(gen==sessionGen){CrashLog.record(this,"直推HTTP",e);diag="直推HTTP启动失败："+e;active=false;run=false;}}}
  void handle(Socket s){StreamPipe pipe=null;try{
    try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);}catch(Throwable ignored){}
    s.setTcpNoDelay(true);s.setKeepAlive(true);
    try{s.setSendBufferSize(2097152);}catch(Exception ignored){} // v2.3发送缓冲2MB
    try{s.setTrafficClass(0x18);}catch(Exception ignored){} // IPTOS_LOWDELAY|THROUGHPUT
    s.setSoTimeout(30000);
    InputStream in=s.getInputStream();StringBuilder head=new StringBuilder();int state=0,c;
    while((c=in.read())!=-1){head.append((char)c);if(c=='\r')state++;else if(c=='\n'&&state>=1){if(state>=3)break;state=2;}else if(c!='\r')state=0;if(head.length()>8192)break;}
    String req=head.toString();String[] parts=req.split(" ");String method=parts.length>0?parts[0]:"GET";String path=parts.length>1?parts[1]:"/";
    OutputStream raw=s.getOutputStream();
    Matcher cm=Pattern.compile("/cover/(\\d+)").matcher(path);
    if(cm.find()){int ci=Integer.parseInt(cm.group(1));byte[] cb=(ci==coverIndex)?coverBytes:null;
      if(cb==null||cb.length==0){raw.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes());}
      else{raw.write(("HTTP/1.1 200 OK\r\nContent-Type: "+((cb.length>4&&(cb[0]&0xFF)==0x89&&cb[1]=='P')?"image/png":"image/jpeg")+"\r\nContent-Length: "+cb.length+"\r\nAccept-Ranges: bytes\r\nConnection: keep-alive\r\n\r\n").getBytes());if(!"HEAD".equals(method))raw.write(cb);}
      raw.flush();s.close();return;}
    Matcher pm=Pattern.compile("/file/(\\d+)").matcher(path);int idx=pm.find()?Integer.parseInt(pm.group(1)):-1;
    if(idx<0||idx>=files.size()){raw.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();s.close();return;}
    int reqMode=pushMode;Matcher mm=Pattern.compile("[?&]m=(\\d+)").matcher(path);if(mm.find())reqMode=Integer.parseInt(mm.group(1));
    if(reqMode>=0&&reqMode<16)httpByMode[reqMode]++;lastFetchAt=System.currentTimeMillis();lastFetch=method+" m="+reqMode; // v2.2拉流证据(封面请求已在上面返回,不计)
    if("GET".equals(method)){ // v2.3单活流:新拉流关旧连接,旧残流不再抢带宽/CPU
      synchronized(streamLock){streamGen++;Socket old=activeStream;activeStream=s;
        if(old!=null&&old!=s)try{old.close();}catch(Exception ignored){}}
      long bps=expectedBps(idx);long target=bps>0?Math.max(1048576,Math.min(8388608,bps*3/2)):2097152;
      pipe=new StreamPipe(raw,target);raw=pipe;}
    if(reqMode==4||reqMode==5){serveRawDsd(s,raw,method,req,idx,reqMode);if(pipe!=null)pipe.finish();return;}
    if(reqMode==3||reqMode==7){serveDop(s,raw,method,req,idx,reqMode);if(pipe!=null)pipe.finish();return;}
    if(reqMode==2||reqMode==8||reqMode==9||reqMode==10){serveDsdPcm(s,raw,method,req,idx,reqMode);if(pipe!=null)pipe.finish();return;}
    Uri fileUri;long size;String fileMime;
    synchronized(dataLock){if(idx>=files.size()){raw.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();s.close();return;}
      fileUri=files.get(idx);size=sizes.get(idx);fileMime=mimeFor(idx);}
    if(size<0)size=fileSize(fileUri);
    long start=0,end=size>0?size-1:-1;boolean hasRange=false;
    Matcher rm=Pattern.compile("(?im)^Range:\\s*bytes=(\\d*)-(\\d*)").matcher(req);
    if(rm.find()&&size>0){hasRange=true;rangeReqs++;lastRange=rm.group(0).trim();
      if(!rm.group(1).isEmpty())start=Long.parseLong(rm.group(1));
      if(!rm.group(2).isEmpty())end=Math.min(Long.parseLong(rm.group(2)),size-1);
      if(rm.group(1).isEmpty()&&!rm.group(2).isEmpty()){long suf=Long.parseLong(rm.group(2));start=Math.max(0,size-suf);end=size-1;}}
    if(size>0&&(start>=size||end<start)){raw.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+size+"\r\nContent-Length: 0\r\n\r\n").getBytes());raw.flush();s.close();return;}
    long len=size>0?(end-start+1):-1;
    StringBuilder hb=new StringBuilder();
    hb.append(hasRange?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
    hb.append("Content-Type: ").append(fileMime).append("\r\n");
    if(len>=0)hb.append("Content-Length: ").append(len).append("\r\n");
    if(hasRange&&size>0)hb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(size).append("\r\n");
    hb.append("Accept-Ranges: bytes\r\nConnection: keep-alive\r\nCache-Control: no-cache\r\n");
    hb.append("ETag: \"f").append(idx).append("-").append(size).append("\"\r\n"); // v14本地HTTP Range代理:原文件字节直吐,不转PCM,保无损绕SRC
    hb.append("transferMode.dlna.org: Streaming\r\n");
    hb.append("contentFeatures.dlna.org: DLNA.ORG_OP=11;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n");
    raw.write(hb.toString().getBytes());raw.flush();
    if("HEAD".equals(method)){s.close();return;}
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(fileUri,"r");
    if(pfd==null){s.close();return;}
    FileInputStream fis=new FileInputStream(pfd.getFileDescriptor());
    try{fis.getChannel().position(start);}catch(Exception e){long skipped=0;while(skipped<start){long k=fis.skip(start-skipped);if(k<=0)break;skipped+=k;}}
    BufferedOutputStream o=new BufferedOutputStream(raw,1048576); // v2.3大缓冲
    byte[] buf=new byte[262144];long remain=len;
    while(run&&(remain<0||remain>0)){int want=remain<0?buf.length:(int)Math.min(buf.length,remain);
      int n=fis.read(buf,0,want);if(n<0)break;o.write(buf,0,n);
      addBytes(reqMode,n);if(remain>0)remain-=n;o.flush();}
    o.flush();fis.close();pfd.close();
    if(pipe!=null)pipe.finish();
  }catch(IOException e){/* v1.3:Connection reset/Broken pipe=耳机切歌/停止主动断开,正常现象,不记崩溃、不退出 */}
  catch(Throwable e){if(run)CrashLog.record(this,"直推文件连接",e);}
  finally{if(pipe!=null)try{pipe.finish();}catch(Exception ignored){}
    try{s.close();}catch(Exception ignored){}}}
  // pushMode阶梯见RawDsd.LADDER:4裸x-dsd 5裸audio/dsd 6原容器 3 DoP-WAV 7 DoP-x-wav
  // 2 PCM352/384 8 PCM176/192 9 PCM88/96 10 PCM44/48;0原文件 1旧换MIME
  void addBytes(int mode,long n){bytesServed+=n;rateWinBytes+=n;
    if(mode>=0&&mode<16)bytesByMode[mode]+=n;}
  synchronized void appendAttempt(String step){
    attemptLog=attemptLog.isEmpty()?step:(attemptLog+" | "+step);
    if(attemptLog.length()>900)attemptLog="…"+attemptLog.substring(attemptLog.length()-880);}
  String modeShort(int mode){
    switch(mode){case 4:return "裸x-dsd";case 5:return "裸audio/dsd";case 6:return "原容器";
      case 3:return "DoP-WAV";case 7:return "DoP-x-wav";case 2:return "PCM352/384";
      case 8:return "PCM176/192";case 9:return "PCM88/96";case 10:return "PCM44/48";
      case 1:return "原码x-dsd";default:return "原文件";}}
  int ladderNext(int idx){ // DST压缩无法裸流/DoP/降转,不进阶梯
    if(!isDsd(idx))return -1;DsdInfo d=parseDsd(idx);
    if(d==null||d.dst)return -1;return RawDsd.nextMode(pushMode);}
  synchronized boolean downgrade(int idx,String reason){
    int nm=ladderNext(idx);if(nm<0)return false;
    appendAttempt("✗"+modeShort(pushMode)+" "+reason+"→降"+modeShort(nm));
    pushMode=nm;attemptNo++;stopBeforePush=true; // 先Stop清渲染器旧状态再换URI
    pushInternal(idx,reason+"自动降级");return true;}
  synchronized void push(int idx,String why){
    if(isDsd(idx)){DsdInfo d=parseDsd(idx);
      if(d!=null&&!d.dst&&d.sampleCount>0){
        attemptNo=0;attemptLog="";attemptFinalRetried=false;
        Integer verified=verifiedModes.get(d.sampleRate+"@"+(ctrl==null?0:ctrl.hashCode()));
        if(verified!=null&&RawDsd.isLadderMode(verified)){
          pushMode=verified;pushInternal(idx,why+"·按本次已验证方式起步");return;}
        String sink=sinkInfo==null?"":sinkInfo.toLowerCase(Locale.US);
        // 耳机宣告了哪种DSD MIME就先试哪档(都bit原样),没宣告从裸x-dsd探起
        if(sink.contains("audio/x-dsd"))pushMode=4;
        else if(sink.contains("audio/dsd"))pushMode=5;
        else if(sink.contains("audio/x-dsf")||sink.contains("audio/x-dff"))pushMode=6;
        else pushMode=4;
        warmCache(idx);
        appendAttempt("耳机宣告含x-dsd="+sink.contains("audio/x-dsd")+" audio/dsd="+sink.contains("audio/dsd")
          +" dsf/dff="+(sink.contains("dsf")||sink.contains("dff"))+" wav="+sink.contains("wav"));
        pushInternal(idx,why);return;}
      if(d!=null&&d.dst){pushMode=0;pushInternal(idx,why+"·DST压缩DFF不支持裸流/DoP/降转,试原码");return;}}
    pushMode=0;pushInternal(idx,why);}
  String dsdLabel(DsdInfo d){if(d==null)return "DSD";
    long lvl=d.sampleRate%44100==0?d.sampleRate/44100:(d.sampleRate%48000==0?d.sampleRate/48000:0);
    return lvl>0?"DSD"+lvl:"DSD "+fmtHz(d.sampleRate);}
  int pcmRateFor(DsdInfo d,int mode){return d==null?0:(int)(d.sampleRate/RawDsd.pcmRatio(d.ratio,mode));}
  String modeDesc(int idx){ // 界面明说当前方式
    DsdInfo d=isDsd(idx)?parseDsd(idx):null;
    if(pushMode==4||pushMode==5)
      return "裸DSD流·"+(d==null?"DSD":dsdLabel(d))+"原生解码·"+mimeFor(idx)+"·剥容器不降音质";
    if(pushMode==6)
      return "原"+ext(names.get(idx)).toUpperCase(Locale.US)+"容器·"+(d==null?"DSD":dsdLabel(d))+"原生解码·"+mimeFor(idx)+"·不降音质";
    if(pushMode==3||pushMode==7)
      return d==null?"DoP打包·耳机原生DSD解码"
        :"DoP打包·"+dsdLabel(d)+"原生解码·载波"+fmtHz(d.dopRate)+"/24bit WAV·"+mimeFor(idx);
    if(pushMode==2||pushMode==8||pushMode==9||pushMode==10)
      return "PCM兜底 "+(d==null?"":fmtHz(pcmRateFor(d,pushMode)))+"/24bit WAV(非DSD原码,仅保响)";
    if(pushMode==1)return "DSD原码直推(audio/x-dsd)·耳机原生解码";
    return "原文件直推·耳机原生解码·绕SRC";}
  long expectedBps(int idx){DsdInfo d=isDsd(idx)?parseDsd(idx):null;if(d==null)return 0;
    if(pushMode==3||pushMode==7)return (long)d.dopRate*d.channels*3;
    if(pushMode==2||pushMode==8||pushMode==9||pushMode==10)return (long)pcmRateFor(d,pushMode)*d.channels*3;
    return d.sampleRate/8*d.channels;} // 裸流/原容器
  void warmCache(int idx){try{ // v2.3推前预热:顺序读文件头8MB进页缓存,开播不被SAF冷读卡住
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");if(pfd==null)return;
    try{FileInputStream in=new FileInputStream(pfd.getFileDescriptor());
      byte[] buf=new byte[1048576];long got=0,t0=System.currentTimeMillis();int n;
      while(got<8388608&&(n=in.read(buf))>0){got+=n;
        if(System.currentTimeMillis()-t0>1200)break;}
      appendAttempt("预热缓存"+(got/1048576)+"MB");
    }finally{try{pfd.close();}catch(Exception ignored){}}
  }catch(Throwable ignored){}}
  synchronized void pushInternal(int idx,String why){ensureLocks();if(idx<0||idx>=names.size())return;
    boolean sameTrack=(cur==idx&&title!=null&&title.equals(names.get(idx))&&attemptNo>0);
    cur=idx;index=idx;title=names.get(idx);posMs=0;durMs=durs.get(idx);
    if(!sameTrack){extractCover(idx);
      nativeInfo=nativeInfoFor(this,files.get(idx),names.get(idx),sizes.get(idx),durs.get(idx));}
    streamInfo="推流 — · "+modeDesc(idx);
    everPlaying=false;attemptVerified=false;attemptMaxPos=0;attemptPosAdvanceAt=0;
    lastPosSeen=-1;lastPosAdvanceWall=System.currentTimeMillis();lastBytesWall=lastPosAdvanceWall;
    lastBytesSeen=bytesServed;stallStep=0;
    attemptBytesStart=(pushMode>=0&&pushMode<16)?bytesByMode[pushMode]:0;
    attemptHttpStart=(pushMode>=0&&pushMode<16)?httpByMode[pushMode]:0;
    playStartAt=System.currentTimeMillis();lastPushAt=playStartAt;
    diag="直推 "+(idx+1)+"/"+count+" "+names.get(idx)+"（"+why+"·"+modeDesc(idx)+"）\n"+attemptLog;
    try{
      if(stopBeforePush){stopBeforePush=false;
        try{soapTo(ctrl,"AVTransport","Stop","<InstanceID>0</InstanceID>");}catch(Exception ignored){}
        try{Thread.sleep(300);}catch(Exception ignored){}}
      String url=fileUrl(idx);
      int code=soapTo(ctrl,"AVTransport","SetAVTransportURI","<InstanceID>0</InstanceID><CurrentURI>"+esc(url)+"</CurrentURI><CurrentURIMetaData>"+esc(didl(idx,url))+"</CurrentURIMetaData>");
      String setErr=lastSoapError;
      if(code>=400){appendAttempt("▶"+(attemptNo+1)+"."+modeShort(pushMode)+" MIME="+mimeFor(idx)+" SetURI="+code+" "+setErr);
        if(downgrade(idx,"SetURI被拒"+code+" "+setErr))return;
        diag="耳机拒绝直推 返回"+code+" "+setErr+"\n"+attemptLog;return;}
      int playCode=soapTo(ctrl,"AVTransport","Play","<InstanceID>0</InstanceID><Speed>1</Speed>");
      String playErr=lastSoapError;
      appendAttempt("▶"+(attemptNo+1)+"."+modeShort(pushMode)+" MIME="+mimeFor(idx)+" SetURI="+code+" Play="+playCode
        +(playCode>=400?" "+playErr:""));
      playStartAt=System.currentTimeMillis();lastPushAt=playStartAt; // 无声判定从Play发出起算
      if(playCode>=400&&downgrade(idx,"Play被拒"+playCode+" "+playErr))return;
    }catch(Throwable e){CrashLog.record(this,"直推Play",e);
      appendAttempt("✗"+modeShort(pushMode)+" 异常"+e);
      if(!downgrade(idx,"推送异常"+e))diag="推给耳机失败："+e+"\n"+attemptLog;}}
  void extractCover(int idx){coverIndex=idx;metaTitle="";metaArtist="";
    byte[] cached=coverCache.get(idx);coverBytes=cached;
    MediaMetadataRetriever m=new MediaMetadataRetriever();
    try{m.setDataSource(this,files.get(idx));
      if(coverBytes==null){byte[] pic=null;try{pic=m.getEmbeddedPicture();}catch(Throwable ignored){}
        if(pic!=null&&pic.length>0)coverBytes=pic;} // MP3/M4A等:MediaMetadataRetriever内嵌封面
      String t=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);
      String ar=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);
      if(t!=null)metaTitle=t;if(ar!=null)metaArtist=ar;
    }catch(Throwable ignored){}finally{try{m.release();}catch(Exception ignored){}}
    if(coverBytes==null){try{coverBytes=parseEmbeddedCover(idx);}catch(Throwable ignored){}} // FLAC/DSD(DSF)/WAV内嵌封面解析
    if(coverBytes==null)coverBytes=siblingCover(idx); // v1.0:内嵌没有就用同文件夹cover.jpg/folder.jpg
    if(coverBytes!=null&&coverBytes.length>0)coverCache.put(idx,coverBytes);else coverBytes=null;}
  // 原生文件信息:格式/比特/赫兹/kbps。DSF/FLAC/WAV解析文件头,其余用MediaMetadataRetriever+文件大小/时长
  static String nativeInfoFor(Context ctx,Uri u,String name,long size,long durMs){
    String e="";int k=name==null?-1:name.lastIndexOf('.');if(k>=0)e=name.substring(k+1).toLowerCase(Locale.US);
    long sampleRate=0,bitrate=0;int bits=0,channels=0;
    MediaMetadataRetriever m=new MediaMetadataRetriever();
    try{m.setDataSource(ctx,u);
      String br=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
      if(br!=null)bitrate=Long.parseLong(br);
      if(Build.VERSION.SDK_INT>=31){
        String sr=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE);
        if(sr!=null)sampleRate=Long.parseLong(sr);
        String bp=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE);
        if(bp!=null)bits=Integer.parseInt(bp);}
      if(durMs<=0){String d=m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
        if(d!=null)durMs=Long.parseLong(d);}
    }catch(Throwable ignored){}finally{try{m.release();}catch(Exception ignored){}}
    try{ParcelFileDescriptor pfd=ctx.getContentResolver().openFileDescriptor(u,"r");
      if(pfd!=null){try{FileInputStream in=new FileInputStream(pfd.getFileDescriptor());
        byte[] h=new byte[128];int got=0,n;while(got<h.length&&(n=in.read(h,got,h.length-got))>0)got+=n;
        String magic=got>=4?new String(h,0,4,"ISO-8859-1"):"";
        if(magic.equals("DSD ")&&got>=64){ // DSF fmt:声道52/采样56/比特60(小端)
          channels=(int)le32s(h,52);sampleRate=le32s(h,56);bits=(int)le32s(h,60);}
        else if(magic.equals("fLaC")&&got>=42){ // STREAMINFO在偏移8,采样率/声道/比特打包在18..25
          sampleRate=((h[18]&0xFF)<<12)|((h[19]&0xFF)<<4)|((h[20]&0xF0)>>4);
          channels=((h[20]>>1)&7)+1;bits=(((h[20]&1)<<4)|((h[21]&0xF0)>>4))+1;}
        else if(magic.equals("RIFF")){ // WAV找fmt chunk(头部128内通常够,找不到靠retriever)
          for(int p=12;p+24<=got;p+=2){if(h[p]=='f'&&h[p+1]=='m'&&h[p+2]=='t'&&h[p+3]==' '){
            channels=(h[p+10]&0xFF)|((h[p+11]&0xFF)<<8);sampleRate=le32s(h,p+12);
            long byteRate=le32s(h,p+16);bits=(h[p+22]&0xFF)|((h[p+23]&0xFF)<<8);
            if(byteRate>0)bitrate=byteRate*8;break;}}}
      }finally{try{pfd.close();}catch(Exception ignored){}}}
    }catch(Throwable ignored){}
    if(bitrate<=0&&sampleRate>0&&bits>0&&channels>0)bitrate=sampleRate*bits*channels;
    if(bitrate<=0&&size>0&&durMs>0)bitrate=size*8000/durMs;
    StringBuilder s=new StringBuilder("原生 ").append(e.isEmpty()?"—":e.toUpperCase(Locale.US));
    if(bits>0)s.append(" · ").append(bits).append("bit");
    if(sampleRate>0)s.append(" · ").append(fmtHz(sampleRate));
    if(bitrate>0)s.append(" · ").append(Math.round(bitrate/1000.0)).append("kbps");
    return s.toString();}
  static long le32s(byte[] b,int p){return (b[p]&0xFFL)|((b[p+1]&0xFFL)<<8)|((b[p+2]&0xFFL)<<16)|((b[p+3]&0xFFL)<<24);}
  static String fmtHz(long hz){if(hz>=1000000)return String.format(Locale.US,"%.1fkHz",hz/1000.0);
    if(hz%1000==0)return (hz/1000)+"kHz";
    return String.format(Locale.US,"%.1fkHz",hz/1000.0);}
  byte[] siblingCover(int idx){try{
    if(idx>=coverUris.size())return null;String cu=coverUris.get(idx);
    if(cu==null||cu.isEmpty())return null;
    InputStream in=getContentResolver().openInputStream(Uri.parse(cu));if(in==null)return null;
    ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] buf=new byte[65536];int n;
    while((n=in.read(buf))>0){bos.write(buf,0,n);if(bos.size()>8*1024*1024)break;}
    in.close();byte[] b=bos.toByteArray();return b.length>0?b:null;
  }catch(Throwable e){return null;}}
  // FLAC PICTURE块 / DSF的ID3v2 APIC / WAV的id3 chunk APIC 解析(只读头部,限8MB)
  byte[] parseEmbeddedCover(int idx)throws Exception{
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");
    if(pfd==null)return null;
    try{FileInputStream in=new FileInputStream(pfd.getFileDescriptor());
      byte[] magicB=readN(in,4);if(magicB.length<4)return null;
      String magic=new String(magicB,0,4,"ISO-8859-1");
      if(magic.equals("fLaC")){ // FLAC: "fLaC"后直接是metadata blocks(v14多读8字节导致错位,封面解析不到,已修)
        while(true){byte[] bh=readN(in,4);if(bh.length<4)return null;
          boolean last=(bh[0]&0x80)!=0;int type=bh[0]&0x7F;
          int len=((bh[1]&0xFF)<<16)|((bh[2]&0xFF)<<8)|(bh[3]&0xFF);
          if(len<0||len>16*1024*1024)return null;
          if(type==6){byte[] blk=readN(in,len);return parseFlacPicture(blk);}
          skipN(in,len);if(last)return null;}}
      if(magic.equals("DSD ")){ // DSF: 元数据(ID3v2)偏移在头部20..27小端
        byte[] rest=readN(in,24);if(rest.length<24)return null;
        long metaOff=le64(rest,16); // 4+16=20
        if(metaOff<=0||metaOff>512L*1024*1024)return null;
        try{in.getChannel().position(metaOff);}catch(Exception e){return null;}
        return parseId3Apic(in);}
      if(magic.equals("RIFF")){ // WAV: RIFF+size+WAVE后找 id3 chunk
        byte[] head=readN(in,8);if(head.length<8)return null;
        long riffSize=le32(head,0);long pos=12;
        while(pos<riffSize+8){byte[] ch=readN(in,8);if(ch.length<8)return null;
          String id=new String(ch,0,4,"ISO-8859-1");long sz=le32(ch,4);
          if(sz<0||sz>64L*1024*1024)return null;
          if(id.equalsIgnoreCase("id3 "))return parseId3Apic(in);
          skipN(in,sz+(sz%2));pos+=8+sz+(sz%2);}
        return null;}
      return null;
    }finally{try{pfd.close();}catch(Exception ignored){}}}
  byte[] parseFlacPicture(byte[] b){try{int p=4; // picture type
    int mimeLen=be32(b,p);p+=4+mimeLen;int descLen=be32(b,p);p+=4+descLen;
    p+=16;int dataLen=be32(b,p);p+=4;
    if(dataLen<=0||p+dataLen>b.length)return null;
    return java.util.Arrays.copyOfRange(b,p,p+dataLen);}catch(Exception e){return null;}}
  byte[] parseId3Apic(InputStream in)throws Exception{
    byte[] h=readN(in,10);if(h.length<10||!(h[0]=='I'&&h[1]=='D'&&h[2]=='3'))return null;
    int ver=h[3]&0xFF;int tagSize=((h[6]&0x7F)<<21)|((h[7]&0x7F)<<14)|((h[8]&0x7F)<<7)|(h[9]&0x7F);
    if(tagSize<=0||tagSize>32*1024*1024)return null;
    byte[] tag=readN(in,tagSize);int p=0;
    while(p+10<=tag.length){String id=new String(tag,p,4,"ISO-8859-1");
      if(id.trim().isEmpty()||tag[p]==0)break;
      long fsize=ver>=4?(((tag[p+4]&0x7F)<<21)|((tag[p+5]&0x7F)<<14)|((tag[p+6]&0x7F)<<7)|(tag[p+7]&0x7F)):be32(tag,p+4);
      p+=10;if(fsize<=0||p+fsize>tag.length)break;
      if(id.equals("APIC")){int q=p;int enc=tag[q]&0xFF;q++;
        while(q<p+fsize&&tag[q]!=0)q++;q++; // mime
        q++; // picture type
        if(enc==1||enc==2){while(q+1<p+fsize&&!(tag[q]==0&&tag[q+1]==0))q+=2;q+=2;}
        else{while(q<p+fsize&&tag[q]!=0)q++;q++;}
        int imgLen=(int)(p+fsize-q);
        if(imgLen>0)return java.util.Arrays.copyOfRange(tag,q,q+imgLen);
        return null;}
      p+=fsize;}
    return null;}
  byte[] readN(InputStream in,int n)throws Exception{ByteArrayOutputStream o=new ByteArrayOutputStream();
    byte[] buf=new byte[Math.min(65536,Math.max(1,n))];int remain=n;
    while(remain>0){int r=in.read(buf,0,Math.min(buf.length,remain));if(r<0)break;o.write(buf,0,r);remain-=r;}
    return o.toByteArray();}
  void skipN(InputStream in,long n)throws Exception{long left=n;byte[] buf=new byte[65536];
    while(left>0){long k=in.skip(left);if(k>0){left-=k;continue;}
      int r=in.read(buf,0,(int)Math.min(buf.length,left));if(r<0)break;left-=r;}}
  int be32(byte[] b,int p){return ((b[p]&0xFF)<<24)|((b[p+1]&0xFF)<<16)|((b[p+2]&0xFF)<<8)|(b[p+3]&0xFF);}
  long le32(byte[] b,int p){return (b[p]&0xFFL)|((b[p+1]&0xFFL)<<8)|((b[p+2]&0xFFL)<<16)|((b[p+3]&0xFFL)<<24);}
  long le64(byte[] b,int p){long v=0;for(int i=7;i>=0;i--)v=(v<<8)|(b[p+i]&0xFFL);return v;}
  synchronized void next(String why){if(!run)return; // 自动续推:播完停
    if(cur+1<count)push(cur+1,why);
    else{diag="播放列表播完（共"+count+"首）";paused=true;pausedState=true;}}
  synchronized void nextManual(){if(!run||count<=0)return; // 手动下一首:末尾循环到第一首,不再点不了/无反应
    paused=false;pausedState=false;push((cur+1)%count,"手动下一首");}
  synchronized void prev(){if(!run||count<=0)return; // 手动上一首:直接上一首(首曲循环到末曲),不再先Seek0装无反应
    paused=false;pausedState=false;push((cur-1+count)%count,"手动上一首");}
  void seekPermille(int permille){try{
    if(!run||permille<0)return;
    long dur=durMs>0?durMs:(cur<durs.size()?durs.get(cur):0);
    if(dur<=0)dur=parseTime(soapQuery("GetPositionInfo","<InstanceID>0</InstanceID>","TrackDuration"));
    if(dur<=0){diag="拖进度失败：耳机没给总时长（这首可能不支持Seek）";return;}
    durMs=dur;seekToMs(dur*Math.min(1000,permille)/1000);
  }catch(Throwable e){CrashLog.record(this,"直推Seek",e);diag="拖进度失败已记录："+e;}}
  void seekToMs(long targetMs){try{
    long sec=targetMs/1000;String t=(sec/3600)+":"+String.format("%02d:%02d",(sec%3600)/60,sec%60);
    // v14:ABS_TIME优先,被拒降级REL_TIME
    int code=soapTo(ctrl,"AVTransport","Seek","<InstanceID>0</InstanceID><Unit>ABS_TIME</Unit><Target>"+t+"</Target>");
    String unit="ABS_TIME";
    if(code>=400){String e1=lastSoapError;
      code=soapTo(ctrl,"AVTransport","Seek","<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>"+t+"</Target>");unit="REL_TIME";
      if(code>=400){diag="耳机拒绝拖进度 Seek ABS_TIME/REL_TIME 均失败 返回"+code+" "+e1+" / "+lastSoapError+"（该格式/耳机可能不支持Seek）";return;}}
    posMs=targetMs;playStartAt=System.currentTimeMillis();attemptMaxPos=targetMs; // 乐观更新;拖进度重置无声判定计时,随后GetPositionInfo校验校准
    if(!paused){try{soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Exception ignored){}}
    diag="已拖到 "+t+"（"+unit+"）校验中…";
    try{Thread.sleep(700);}catch(Exception ignored){}
    long actual=parseTime(soapQuery("GetPositionInfo","<InstanceID>0</InstanceID>","RelTime"));
    if(actual>0){posMs=actual;
      diag=Math.abs(actual-targetMs)<=6000?("已拖到 "+t+"（"+unit+"，耳机位置校验通过）")
        :("Seek已发("+unit+"→"+t+")但耳机实际位置 "+(actual/1000)+"秒，相差较大：耳机可能忽略Seek或仍在缓冲");}
    else diag="已拖到 "+t+"（"+unit+"，耳机未返回位置无法校验）";
  }catch(Throwable e){CrashLog.record(this,"直推Seek",e);diag="拖进度失败已记录："+e;}}
  void monitorLoop(int gen){int stoppedStreak=0;rateWinStart=System.currentTimeMillis();
    int tick=0;
    while(run&&gen==sessionGen){try{Thread.sleep(attemptVerified?2000:1000);}catch(Exception ignored){} // v2.3已确认出声后2秒一轮,少打扰耳机;判定中1秒快速判无声
      if(++tick%5==0)ensureLocks(); // v2.3 WiFi/Wake锁定期复查补拿
      if(!run||gen!=sessionGen)break;
      try{long now=System.currentTimeMillis();
      long win=now-rateWinStart;
      if(win>=1000){rateKBs=rateWinBytes*1000.0/win/1024.0;rateWinBytes=0;rateWinStart=now;}
      String[] info=transportAndPosition(); // [state,posMs,durMs];查询失败info=null也不能卡住降级
      String st=info==null?"查询失败":info[0];
      if(info!=null){
        try{long pp=Long.parseLong(info[1]);if(pp>=0)posMs=pp;}catch(Exception ignored){}
        try{long dd=Long.parseLong(info[2]);if(dd>0)durMs=dd;}catch(Exception ignored){}}
      boolean playing=st.contains("PLAYING");
      if(playing)everPlaying=true;
      if(posMs>attemptMaxPos+400){attemptMaxPos=posMs;attemptPosAdvanceAt=now;}
      else if(posMs>attemptMaxPos)attemptMaxPos=posMs;
      if(lastPosSeen<0||posMs>lastPosSeen+200){lastPosAdvanceWall=now;stallStep=0;}
      lastPosSeen=posMs;
      if(bytesServed!=lastBytesSeen){lastBytesSeen=bytesServed;lastBytesWall=now;}
      long elapsed=now-playStartAt;
      long fetched=(pushMode>=0&&pushMode<16)?Math.max(0,bytesByMode[pushMode]-attemptBytesStart):0;
      long reqs=(pushMode>=0&&pushMode<16)?Math.max(0,httpByMode[pushMode]-attemptHttpStart):0;
      long expect=expectedBps(cur);
      DsdInfo curDsd=isDsd(cur)?parseDsd(cur):null;
      boolean dsdLadder=curDsd!=null&&!curDsd.dst&&RawDsd.isLadderMode(pushMode);
      // 判定已响:PLAYING+位置在推进+字节在流,三者齐才锁定;只回PLAYING不算(v2.0假活卡死降级)
      if(dsdLadder&&!attemptVerified&&playing&&elapsed>=3000&&posMs>=2000
          &&attemptPosAdvanceAt>0&&now-attemptPosAdvanceAt<4000
          &&(expect<=0||fetched>=expect*6/5)){
        attemptVerified=true;everPlaying=true;
        DsdInfo d=parseDsd(cur);if(d!=null)verifiedModes.put(d.sampleRate+"@"+(ctrl==null?0:ctrl.hashCode()),pushMode);
        appendAttempt("✓判定已响 "+modeShort(pushMode)+" PLAYING 位置"+(posMs/1000)+"s推进 已伺服"+(fetched/1024)+"KB 锁定此方式");}
      diag="直推 "+(cur+1)+"/"+count+" "+(cur<names.size()?ext(names.get(cur)).toUpperCase(Locale.US):"")
        +" 伺服"+String.format("%.0f",rateKBs)+"KB/s 状态"+st+" 位置"+(posMs/1000)+"s 方式:"+modeDesc(cur)
        +(dsdLadder?(attemptVerified?" ✓已确认出声":" 判定中"+(elapsed/1000)+"s 已拉流"+reqs+"次/"+(fetched/1024)+"KB"):"")
        +(recoveries>0?" 卡顿恢复"+recoveries+"次":"")
        +"\n"+attemptLog;
      streamInfo="推流 "+String.format("%.0f",rateKBs)+"KB/s ("+String.format("%.0f",rateKBs*8)
        +"kbps) · "+modeDesc(cur)+(dsdLadder&&!attemptVerified?" · 判定中":"");
      if(paused)continue;
      // 快速无声判定:任一命中就降下一档,不等满7秒,也不被PLAYING假活/查询失败卡住
      if(dsdLadder&&!attemptVerified){
        boolean nearEnd0=durMs>0&&posMs>=durMs-3000;
        String fail=null;
        if(elapsed>2600&&reqs==0)fail="2.6秒耳机未拉流 state="+st;
        else if(elapsed>3600&&fetched<65536&&!playing)
          fail="3.6秒只探测未拉数据 state="+st+" 已伺服"+(fetched/1024)+"KB";
        else if((st.contains("STOPPED")||st.contains("NO_MEDIA"))&&elapsed>3000&&!nearEnd0){
          if(++stoppedStreak>=2)fail="状态"+st+" 已伺服"+(fetched/1024)+"KB 位置"+(posMs/1000)+"s";}
        else if(elapsed>5500&&!(playing&&posMs>=1500&&(expect<=0||fetched>=expect*6/5)))
          fail="5.5秒未确认出声 state="+st+" 位置"+(posMs/1000)+"s 已伺服"+(fetched/1024)+"KB 拉流"+reqs+"次";
        else if(elapsed>9000)
          fail="9秒位置未推进疑似无声 state="+st+" 位置"+(posMs/1000)+"s 已伺服"+(fetched/1024)+"KB";
        if(!st.contains("STOPPED")&&!st.contains("NO_MEDIA"))stoppedStreak=0;
        if(fail!=null){
          if(downgrade(cur,fail)){stoppedStreak=0;continue;}
          if(!attemptFinalRetried){attemptFinalRetried=true;attemptNo++;stopBeforePush=true;
            appendAttempt("✗最后兜底"+modeShort(pushMode)+" "+fail+"→Stop后重试一次");
            pushInternal(cur,"最后兜底重试");stoppedStreak=0;continue;}
          diag="⚠️最后兜底仍未确认出声:"+fail+" 请查耳机音量/当前连接设备/WiFi\n"+attemptLog;
          continue;}
        continue; // 判定中不走自动续推逻辑
      }
      // v2.3卡顿看门狗:已确认出声后位置停住+断流,自动恢复,不靠手动调音量唤醒
      if(attemptVerified&&!paused&&(playing||st.contains("PAUSED")||st.contains("TRANSITIONING"))
          &&!(durMs>0&&posMs>=durMs-5000)){
        long stallMs=now-lastPosAdvanceWall,quietMs=now-lastBytesWall;
        if(((stallMs>5000&&quietMs>3000)||stallMs>9000)&&now-lastRecoveryAt>6000){
          lastRecoveryAt=now;recoveries++;
          if(stallStep==0){stallStep=1;
            appendAttempt("⚠卡顿恢复1:Play+同音量唤醒 位置"+(posMs/1000)+"s停"+(stallMs/1000)+"s");
            new Thread(()->{try{soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Exception ignored){}
              applyVolumeNow(desiredVol);}).start();}
          else if(stallStep==1){stallStep=2;final long savePos=posMs;
            appendAttempt("⚠卡顿恢复2:Seek当前位"+(savePos/1000)+"s+Play");
            new Thread(()->{try{long sec=savePos/1000;
              String t=(sec/3600)+":"+String.format("%02d:%02d",(sec%3600)/60,sec%60);
              soapTo(ctrl,"AVTransport","Seek","<InstanceID>0</InstanceID><Unit>ABS_TIME</Unit><Target>"+t+"</Target>");
              soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Exception ignored){}
              applyVolumeNow(desiredVol);}).start();}
          else{appendAttempt("⚠卡顿恢复3:多次恢复无效,降一档保响");
            if(downgrade(cur,"卡顿多次恢复无效")){stoppedStreak=0;continue;}
            stallStep=0; // 已是最后一档,回到唤醒阶梯
            new Thread(()->{try{soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Exception ignored){}}).start();}
          continue;}}
      boolean nearEnd=durMs>0&&posMs>=durMs-3000;
      if((attemptVerified||everPlaying)&&now-playStartAt>8000&&(st.contains("STOPPED")||st.contains("NO_MEDIA"))){
        if(++stoppedStreak>=2){stoppedStreak=0;next("上一首播完自动续推");continue;}}
      else if(everPlaying&&nearEnd&&now-playStartAt>8000&&st.contains("STOPPED")){next("播到结尾自动续推");continue;}
      else if(!st.contains("STOPPED"))stoppedStreak=0;
      }catch(Throwable e){/* 监控单轮异常只跳过,不崩进程;列表切换瞬间越界等 */}
    }}
  String[] transportAndPosition(){
    String st=soapQuery("GetTransportInfo","<InstanceID>0</InstanceID>","CurrentTransportState");
    if(st==null)return null;
    String[] pd=soapQueryTwo("GetPositionInfo","<InstanceID>0</InstanceID>","RelTime","TrackDuration"); // 一次查询拿位置+时长,不再发两次
    return new String[]{st,String.valueOf(parseTime(pd[0])),String.valueOf(parseTime(pd[1]))};}
  String[] soapQueryTwo(String action,String body,String tag1,String tag2){try{
    String env="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:"+action+" xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"+body+"</u:"+action+"></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(ctrl).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(2000);c.setReadTimeout(2000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:AVTransport:1#"+action+"\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));
    if(c.getResponseCode()<400){InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))>0)bos.write(b,0,n);
      String xml=bos.toString("UTF-8");String[] out=new String[2];
      Matcher m1=Pattern.compile("<"+tag1+">([^<]+)</"+tag1+">").matcher(xml);if(m1.find())out[0]=m1.group(1);
      Matcher m2=Pattern.compile("<"+tag2+">([^<]+)</"+tag2+">").matcher(xml);if(m2.find())out[1]=m2.group(1);
      return out;}
  }catch(Throwable ignored){}return new String[2];}
  long parseTime(String t){if(t==null)return 0;try{String[] p=t.trim().split(":");
    if(p.length==3)return ((Long.parseLong(p[0])*60+Long.parseLong(p[1]))*60+(long)Double.parseDouble(p[2]))*1000;
    if(p.length==2)return (Long.parseLong(p[0])*60+(long)Double.parseDouble(p[1]))*1000;}catch(Exception ignored){}return 0;}
  String soapQuery(String action,String body,String tag){try{
    String env="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:"+action+" xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">"+body+"</u:"+action+"></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(ctrl).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(2000);c.setReadTimeout(2000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:AVTransport:1#"+action+"\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));
    if(c.getResponseCode()<400){InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))>0)bos.write(b,0,n);
      Matcher m=Pattern.compile("<"+tag+">([^<]+)</"+tag+">").matcher(bos.toString("UTF-8"));
      if(m.find())return m.group(1);}
  }catch(Throwable ignored){}return null;}
  String didl(int idx,String url){
    // v2.2:7/9/10档用朴素protocolInfo(不带DLNA标志)换一种宣告方式重试
    String pi=(pushMode==7||pushMode==9||pushMode==10)
      ?"http-get:*:"+mimeFor(idx)+":*"
      :"http-get:*:"+mimeFor(idx)+":DLNA.ORG_OP=11;DLNA.ORG_CI=0";
    StringBuilder r=new StringBuilder();
    r.append("<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">");
    r.append("<item id=\"").append(idx).append("\" parentID=\"-1\" restricted=\"1\"><dc:title>").append(esc(names.get(idx))).append("</dc:title>");
    r.append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>");
    if(coverBytes!=null&&coverIndex==idx)r.append("<upnp:albumArtURI>").append(esc(baseUrl+"/cover/"+idx+".jpg")).append("</upnp:albumArtURI>");
    if(metaArtist!=null&&!metaArtist.isEmpty())r.append("<upnp:artist>").append(esc(metaArtist)).append("</upnp:artist>");
    r.append("<res protocolInfo=\"").append(pi).append("\"");
    long didlSize=(pushMode==2||pushMode==8||pushMode==9||pushMode==10)?pcmVirtualSize(idx,pushMode):((pushMode==3||pushMode==7)?dopVirtualSize(idx):((pushMode==4||pushMode==5)?rawVirtualSize(idx):sizes.get(idx)));
    if(didlSize>0)r.append(" size=\"").append(didlSize).append("\"");
    if(pushMode==2||pushMode==3||pushMode==7||pushMode==8||pushMode==9||pushMode==10){DsdInfo di=parseDsd(idx);if(di!=null)r.append(" sampleFrequency=\"").append((pushMode==3||pushMode==7)?di.dopRate:pcmRateFor(di,pushMode)).append("\" bitsPerSample=\"24\" nrAudioChannels=\"").append(Math.min(2,di.channels)).append("\"");}
    if(pushMode==4){DsdInfo di=parseDsd(idx);if(di!=null)r.append(" sampleFrequency=\"").append(di.sampleRate).append("\" bitsPerSample=\"1\" nrAudioChannels=\"").append(Math.min(2,di.channels)).append("\" bitrate=\"").append(di.sampleRate*Math.min(2,di.channels)/8).append("\"");} // DIDL标原生DSD率(如512=22579200Hz/1bit);5档故意不标率/比特,换朴素宣告重试
    if(durs.get(idx)>0){long s=durs.get(idx)/1000;r.append(" duration=\"").append(s/3600).append(":").append(String.format("%02d:%02d",(s%3600)/60,s%60)).append("\"");}
    r.append(">").append(esc(url)).append("</res></item></DIDL-Lite>");
    return r.toString();}
  void soap(String action,String body)throws Exception{soapTo(ctrl,"AVTransport",action,body);}
  int soapTo(String url,String svc,String action,String body)throws Exception{
    String env="<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+" xmlns:u=\"urn:schemas-upnp-org:service:"+svc+":1\">"+body+"</u:"+action+"></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(5000);c.setReadTimeout(5000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:"+svc+":1#"+action+"\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));int code=c.getResponseCode();
    try{InputStream in=code<400?c.getInputStream():c.getErrorStream();
      if(in!=null){ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))>0)bos.write(b,0,n);
        if(code>=400){String errBody=bos.toString("UTF-8");
          Matcher em=Pattern.compile("<errorCode>([^<]+)</errorCode>").matcher(errBody);
          Matcher dm=Pattern.compile("<errorDescription>([^<]+)</errorDescription>").matcher(errBody);
          lastSoapError="UPnP错误"+(em.find()?em.group(1):"?")+(dm.find()?" "+dm.group(1):"");}
        else lastSoapError="";}}catch(Exception ignored){}
    return code;}
  void setDesiredVol(int v){desiredVol=Math.max(0,Math.min(100,v));uiVol=desiredVol;
    if(pendingVol!=null)mainHandler.removeCallbacks(pendingVol);
    final int fv=desiredVol;pendingVol=()->applyVolumeNow(fv);mainHandler.postDelayed(pendingVol,250);}
  void applyVolumeNow(final int v){if(rcCtrl==null)return;
    new Thread(()->{try{soapTo(rcCtrl,"RenderingControl","SetVolume","<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>"+v+"</DesiredVolume>");}
      catch(Throwable e){CrashLog.record(this,"直推耳机音量",e);}}).start();}

  boolean isDsd(int idx){String e=ext(names.get(idx));return e.equals("dsf")||e.equals("dff");}
  void querySinkProtocol(){try{if(cmCtrl==null)return;
    String sink=soapQuerySvc(cmCtrl,"ConnectionManager","GetProtocolInfo","","Sink");
    if(sink!=null){sinkInfo=sink;diag="耳机宣告格式含DSD="+(sink.toLowerCase(Locale.US).contains("dsd")||sink.toLowerCase(Locale.US).contains("dsf"));}
  }catch(Throwable ignored){}}
  String soapQuerySvc(String url,String svc,String action,String body,String tag){try{
    String env="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:"+action+" xmlns:u=\"urn:schemas-upnp-org:service:"+svc+":1\">"+body+"</u:"+action+"></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(3000);c.setReadTimeout(3000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:"+svc+":1#"+action+"\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));
    if(c.getResponseCode()<400){InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;while((n=in.read(b))>0)bos.write(b,0,n);
      Matcher m=Pattern.compile("<"+tag+">([^<]+)</"+tag+">").matcher(bos.toString("UTF-8"));
      if(m.find())return m.group(1).replace("&amp;","&");}
  }catch(Throwable ignored){}return null;}
  static class DsdInfo{boolean dsf,dst;int channels;long sampleRate,sampleCount,dataOffset,dataSize;int blockSize,outRate,ratio,dopRate;}
  volatile String dsdCacheKey="";volatile DsdInfo dsdCache=null;
  DsdInfo parseDsd(int idx){try{
    String key=idx<files.size()?files.get(idx).toString():"";
    if(key.equals(dsdCacheKey)&&dsdCache!=null)return dsdCache;
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");if(pfd==null)return null;
    try{java.nio.channels.FileChannel ch=new FileInputStream(pfd.getFileDescriptor()).getChannel();
      byte[] h=readAt(ch,0,128);if(h.length<12)return null;
      String magic=new String(h,0,4,"ISO-8859-1");DsdInfo d=new DsdInfo();
      if(magic.equals("DSD ")){d.dsf=true;d.channels=(int)le32s(h,52);d.sampleRate=le32s(h,56);
        d.sampleCount=le64(h,64);d.blockSize=(int)le32s(h,72);if(d.blockSize<=0)d.blockSize=4096;
        d.dataOffset=92;d.dataSize=Math.max(0,sizes.get(idx)-92);}
      else if(magic.equals("FRM8")){ // DFF:遍历chunk找FS/CHNL/DSD
        long pos=12;long fileSize=sizes.get(idx);
        while(pos+12<=fileSize&&pos<16*1024*1024){byte[] chh=readAt(ch,pos,12);if(chh.length<12)break;
          String id=new String(chh,0,4,"ISO-8859-1");long sz=be64(chh,4);
          if(id.equals("PROP")){byte[] pr=readAt(ch,pos+12,Math.min(4096,(int)Math.max(0,sz)));int q=4;
            while(q+12<=pr.length){String lid=new String(pr,q,4,"ISO-8859-1");long lsz=be64(pr,q+4);
              if(lid.equals("FS  ")&&q+16<=pr.length)d.sampleRate=be32u(pr,q+12);
              if(lid.equals("CHNL")&&q+14<=pr.length)d.channels=((pr[q+12]&0xFF)<<8)|(pr[q+13]&0xFF);
              if(lid.equals("CMPR")&&q+16<=pr.length){String ct=new String(pr,q+12,4,"ISO-8859-1");if(ct.equals("DST "))d.dst=true;}
              if(lsz<0)break;q+=12+lsz+(lsz%2);}}
          if(id.equals("DSD ")){d.dataOffset=pos+12;d.dataSize=sz;break;}
          if(sz<0)break;pos+=12+sz+(sz%2);}
        if(d.channels<=0)d.channels=2;
        if(d.sampleRate>0&&d.dataSize>0)d.sampleCount=d.dataSize*8/d.channels;}
      else return null;
      if(d.sampleRate<=0||d.channels<=0)return null;
      d.channels=Math.min(2,d.channels);
      int r=16;while(d.sampleRate/r>384000&&r<1024)r*=2; // PCM兜底最高352.8/384kHz/24bit
      d.ratio=r;d.outRate=(int)(d.sampleRate/r);
      d.dopRate=d.sampleRate%16==0?(int)(d.sampleRate/16):0; // DoP载波:DSD64=176400/128=352800/256=705600/512=1411200
      if(d.sampleCount<=0&&durs.get(idx)>0)d.sampleCount=d.sampleRate*durs.get(idx)/1000;
      dsdCacheKey=key;dsdCache=d;return d;
    }finally{try{pfd.close();}catch(Exception ignored){}}
  }catch(Throwable e){return null;}}
  long be64(byte[] b,int p){long v=0;for(int i=0;i<8;i++)v=(v<<8)|(b[p+i]&0xFFL);return v;}
  long be32u(byte[] b,int p){return ((b[p]&0xFFL)<<24)|((b[p+1]&0xFFL)<<16)|((b[p+2]&0xFFL)<<8)|(b[p+3]&0xFFL);}
  byte[] readAt(java.nio.channels.FileChannel ch,long pos,int len)throws Exception{
    java.nio.ByteBuffer bb=java.nio.ByteBuffer.allocate(len);int got=0;
    while(got<len){int n=ch.read(bb,pos+got);if(n<0)break;got+=n;}
    byte[] out=new byte[got];bb.flip();bb.get(out);return out;}
  long pcmVirtualSize(int idx,int mode){DsdInfo d=parseDsd(idx);if(d==null||d.sampleCount<=0)return -1;
    return 44+(d.sampleCount/RawDsd.pcmRatio(d.ratio,mode))*d.channels*3;}
  byte[] wavHeader(DsdInfo d,int mode,long dataBytes){return wavHeaderRate(d,pcmRateFor(d,mode),dataBytes);}
  byte[] wavHeaderRate(DsdInfo d,int rate,long dataBytes){ByteArrayOutputStream o=new ByteArrayOutputStream();
    try{o.write("RIFF".getBytes());le32w(o,Math.min(0xFFFFFFFFL,36+dataBytes)); // 超4GB(长曲DoP512)封顶流式WAV写法,不回绕o.write("WAVEfmt ".getBytes());le32w(o,16);
      le16w(o,1);le16w(o,d.channels);le32w(o,rate);le32w(o,(long)rate*d.channels*3);
      le16w(o,d.channels*3);le16w(o,24);o.write("data".getBytes());le32w(o,Math.min(0xFFFFFFFFL,dataBytes));}catch(Exception ignored){}
    return o.toByteArray();}
  void le32w(OutputStream o,long v)throws Exception{for(int i=0;i<4;i++)o.write((int)(v>>(8*i))&0xFF);}
  void le16w(OutputStream o,int v)throws Exception{o.write(v&0xFF);o.write((v>>8)&0xFF);}
  long dopVirtualSize(int idx){DsdInfo d=parseDsd(idx);if(d==null||d.sampleCount<=0)return -1;
    return 44+(d.sampleCount/16)*d.channels*3;}
  long rawVirtualSize(int idx){DsdInfo d=parseDsd(idx);if(d==null)return -1;
    return RawDsd.rawSize(d.sampleCount,d.channels);}
  // v1.9 裸DSD伺服:剥容器,声道逐字节交织MSB-first,Range可拖,bit原样不降音质
  void serveRawDsd(Socket s,OutputStream raw,String method,String req,int idx,int mode)throws Exception{
    DsdInfo d=parseDsd(idx);
    if(d==null||d.dst||d.sampleCount<=0){raw.write("HTTP/1.1 415 Unsupported Media Type\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();return;}
    long total=rawVirtualSize(idx);if(total<=0){raw.write("HTTP/1.1 415 Unsupported Media Type\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();return;}
    long start=0,end=total-1;boolean hasRange=false;
    Matcher rm=Pattern.compile("(?im)^Range:\\s*bytes=(\\d*)-(\\d*)").matcher(req);
    if(rm.find()){hasRange=true;rangeReqs++;lastRange=rm.group(0).trim();
      if(!rm.group(1).isEmpty())start=Long.parseLong(rm.group(1));
      if(!rm.group(2).isEmpty())end=Math.min(Long.parseLong(rm.group(2)),total-1);
      if(rm.group(1).isEmpty()&&!rm.group(2).isEmpty()){start=Math.max(0,total-Long.parseLong(rm.group(2)));end=total-1;}}
    if(start>=total||end<start){raw.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+total+"\r\nContent-Length: 0\r\n\r\n").getBytes());raw.flush();return;}
    long len=end-start+1;StringBuilder hb=new StringBuilder();
    hb.append(hasRange?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
    hb.append("Content-Type: ").append(mimeForMode(mode,idx)).append("\r\nContent-Length: ").append(len).append("\r\n");
    if(hasRange)hb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
    hb.append("Accept-Ranges: bytes\r\nConnection: keep-alive\r\nCache-Control: no-cache\r\n");
    hb.append("ETag: \"raw").append(idx).append("-").append(total).append("\"\r\n");
    hb.append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=11;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n");
    raw.write(hb.toString().getBytes());raw.flush();
    if("HEAD".equals(method))return;
    BufferedOutputStream o=new BufferedOutputStream(raw,1048576);long remain=len; // v2.3大缓冲
    long frameStart=start/d.channels;long skipBytes=start%d.channels;
    long frames=(remain+skipBytes+d.channels-1)/d.channels;
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");if(pfd==null)return;
    try{java.nio.channels.FileChannel ch=new FileInputStream(pfd.getFileDescriptor()).getChannel();
      long validBytes=d.sampleCount/8;long done=0;
      while(run&&done<frames&&remain>0){int chunk=(int)Math.min(131072,frames-done); // v2.3 chunk约256KB
        byte[][] chanBytes=readDsdChannels(ch,d,frameStart+done,chunk);
        byte[] rawDsd=RawDsd.interleave(chanBytes,d.dsf,frameStart+done,chunk,validBytes);
        int off=done==0?(int)skipBytes:0;int n=(int)Math.min(rawDsd.length-off,remain);
        if(n>0){o.write(rawDsd,off,n);addBytes(mode,n);remain-=n;}
        o.flush();done+=chunk;}
      o.flush();
    }finally{try{pfd.close();}catch(Exception ignored){}}}
  // v1.8 DoP伺服:虚拟WAV(载波=DSD率/16,24bit),Range可拖;marker按绝对帧号交替
  void serveDop(Socket s,OutputStream raw,String method,String req,int idx,int mode)throws Exception{
    DsdInfo d=parseDsd(idx);
    if(d==null||d.dopRate<=0||d.dst){raw.write("HTTP/1.1 415 Unsupported Media Type\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();return;}
    long total=dopVirtualSize(idx);if(total<=44){raw.write("HTTP/1.1 415 Unsupported Media Type\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();return;}
    long start=0,end=total-1;boolean hasRange=false;
    Matcher rm=Pattern.compile("(?im)^Range:\\s*bytes=(\\d*)-(\\d*)").matcher(req);
    if(rm.find()){hasRange=true;rangeReqs++;lastRange=rm.group(0).trim();
      if(!rm.group(1).isEmpty())start=Long.parseLong(rm.group(1));
      if(!rm.group(2).isEmpty())end=Math.min(Long.parseLong(rm.group(2)),total-1);
      if(rm.group(1).isEmpty()&&!rm.group(2).isEmpty()){start=Math.max(0,total-Long.parseLong(rm.group(2)));end=total-1;}}
    if(start>=total||end<start){raw.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+total+"\r\nContent-Length: 0\r\n\r\n").getBytes());raw.flush();return;}
    long len=end-start+1;StringBuilder hb=new StringBuilder();
    hb.append(hasRange?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
    hb.append("Content-Type: ").append(mimeForMode(mode,idx)).append("\r\nContent-Length: ").append(len).append("\r\n");
    if(hasRange)hb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
    hb.append("Accept-Ranges: bytes\r\nConnection: keep-alive\r\nCache-Control: no-cache\r\n");
    hb.append("ETag: \"dop").append(idx).append("-").append(total).append("\"\r\n");
    hb.append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=11;DLNA.ORG_CI=1;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n");
    raw.write(hb.toString().getBytes());raw.flush();
    if("HEAD".equals(method))return;
    BufferedOutputStream o=new BufferedOutputStream(raw,1048576);long remain=len; // v2.3大缓冲
    byte[] head=wavHeaderRate(d,d.dopRate,total-44);
    if(start<44){int n=(int)Math.min(44-start,remain);o.write(head,(int)start,n);remain-=n;addBytes(mode,n);}
    int frameBytes=d.channels*3;
    long frameStart=Math.max(0,start-44)/frameBytes;
    long frames=(remain+frameBytes-1)/frameBytes;
    long skipBytes=Math.max(0,start-44)%frameBytes;
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");if(pfd==null)return;
    try{java.nio.channels.FileChannel ch=new FileInputStream(pfd.getFileDescriptor()).getChannel();
      long validBytes=d.sampleCount/8;long done=0;
      while(run&&done<frames&&remain>0){int chunk=(int)Math.min(65536,frames-done); // v2.3 chunk约384KB
        byte[][] chanBytes=readDsdChannels(ch,d,(frameStart+done)*2,chunk*2);
        byte[] dop=DopPacker.pack(chanBytes,d.dsf,frameStart+done,chunk,validBytes);
        int off=done==0?(int)skipBytes:0;int n=(int)Math.min(dop.length-off,remain);
        if(n>0){o.write(dop,off,n);addBytes(mode,n);remain-=n;}
        o.flush();done+=chunk;}
      o.flush();
    }finally{try{pfd.close();}catch(Exception ignored){}}}
  // DSD512等DLNA不认时降转:16bit平均->1.41MHz中间率,双二阶低通80kHz,再抽取到176.4/192kHz/24bit WAV
  void serveDsdPcm(Socket s,OutputStream raw,String method,String req,int idx,int mode)throws Exception{
    DsdInfo d=parseDsd(idx);
    if(d==null){raw.write("HTTP/1.1 415 Unsupported Media Type\r\nContent-Length: 0\r\n\r\n".getBytes());raw.flush();return;}
    long total=pcmVirtualSize(idx,mode);long start=0,end=total-1;boolean hasRange=false;
    Matcher rm=Pattern.compile("(?im)^Range:\\s*bytes=(\\d*)-(\\d*)").matcher(req);
    if(rm.find()){hasRange=true;rangeReqs++;lastRange=rm.group(0).trim();
      if(!rm.group(1).isEmpty())start=Long.parseLong(rm.group(1));
      if(!rm.group(2).isEmpty())end=Math.min(Long.parseLong(rm.group(2)),total-1);
      if(rm.group(1).isEmpty()&&!rm.group(2).isEmpty()){start=Math.max(0,total-Long.parseLong(rm.group(2)));end=total-1;}}
    if(start>=total||end<start){raw.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+total+"\r\nContent-Length: 0\r\n\r\n").getBytes());raw.flush();return;}
    long len=end-start+1;StringBuilder hb=new StringBuilder();
    hb.append(hasRange?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
    hb.append("Content-Type: audio/wav\r\nContent-Length: ").append(len).append("\r\n");
    if(hasRange)hb.append("Content-Range: bytes ").append(start).append("-").append(end).append("/").append(total).append("\r\n");
    hb.append("Accept-Ranges: bytes\r\nConnection: keep-alive\r\nCache-Control: no-cache\r\n");
    hb.append("transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=11;DLNA.ORG_CI=1;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n");
    raw.write(hb.toString().getBytes());raw.flush();
    if("HEAD".equals(method))return;
    BufferedOutputStream o=new BufferedOutputStream(raw,1048576);long remain=len; // v2.3大缓冲
    byte[] head=wavHeader(d,mode,total-44);
    if(start<44){int n=(int)Math.min(44-start,remain);o.write(head,(int)start,n);remain-=n;addBytes(mode,n);}
    int frameBytes=d.channels*3;
    long frameStart=Math.max(0,start-44)/frameBytes;
    long frames=(remain+frameBytes-1)/frameBytes;
    // 若Range落在帧中间,仍从帧头生成并跳过偏移
    long skipBytes=Math.max(0,start-44)%frameBytes;
    ParcelFileDescriptor pfd=getContentResolver().openFileDescriptor(files.get(idx),"r");if(pfd==null)return;
    try{java.nio.channels.FileChannel ch=new FileInputStream(pfd.getFileDescriptor()).getChannel();
      double[][] st=new double[d.channels][8]; // 两级biquad状态
      int ratio=RawDsd.pcmRatio(d.ratio,mode);
      long warm=Math.min(Math.max(512,4096L*d.ratio/ratio),frameStart); // 低采样档预热帧数按抽取比缩,防CPU尖峰
      if(warm>0)genPcm(ch,d,ratio,frameStart-warm,(int)warm,st);
      long done=0;
      while(run&&done<frames&&remain>0){int chunk=(int)Math.min(Math.max(8192,65536L*d.ratio/ratio),frames-done); // v2.3大chunk
        byte[] pcm=genPcm(ch,d,ratio,frameStart+done,chunk,st);
        int off=done==0?(int)skipBytes:0;int n=(int)Math.min(pcm.length-off,remain);
        if(n>0){o.write(pcm,off,n);addBytes(mode,n);remain-=n;}
        o.flush();done+=chunk;}
      o.flush();
    }finally{try{pfd.close();}catch(Exception ignored){}}}
  byte[] genPcm(java.nio.channels.FileChannel ch,DsdInfo d,int ratio,long frameStart,int frames,double[][] st)throws Exception{
    int sub=ratio/16;if(sub<1)sub=1;
    byte[][] chanBytes=readDsdChannels(ch,d,frameStart*ratio/8,frames*ratio/8);
    byte[] out=new byte[frames*d.channels*3];int op=0;
    double fs=d.sampleRate/16.0,fc=Math.min(80000,(d.sampleRate/(double)ratio)*0.45);
    double w=2*Math.PI*fc/fs,alpha=Math.sin(w)/(2*0.7071),cos=Math.cos(w);
    double b0=(1-cos)/2,b1=1-cos,b2=(1-cos)/2,a0=1+alpha,a1=-2*cos,a2=1-alpha;
    b0/=a0;b1/=a0;b2/=a0;a1/=a0;a2/=a0;
    for(int f=0;f<frames;f++){
      for(int c=0;c<d.channels;c++){
        double y=0;
        for(int k=0;k<sub;k++){
          int bytePos=(f*sub+k)*2;int bits=0;
          if(bytePos<chanBytes[c].length)bits+=Integer.bitCount(chanBytes[c][bytePos]&0xFF);
          if(bytePos+1<chanBytes[c].length)bits+=Integer.bitCount(chanBytes[c][bytePos+1]&0xFF);
          double x=(bits/8.0)-1.0; // 16个1bit平均到-1..1
          double[] q=st[c];
          double y1=b0*x+b1*q[0]+b2*q[1]-a1*q[2]-a2*q[3];q[1]=q[0];q[0]=x;q[3]=q[2];q[2]=y1;
          y=b0*y1+b1*q[4]+b2*q[5]-a1*q[6]-a2*q[7];q[5]=q[4];q[4]=y1;q[7]=q[6];q[6]=y;}
        double v=Math.max(-1,Math.min(1,y*1.7));
        int iv=(int)Math.round(v*8388607);
        out[op++]=(byte)(iv&0xFF);out[op++]=(byte)((iv>>8)&0xFF);out[op++]=(byte)((iv>>16)&0xFF);}}
    return out;}
  // v2.3整段bulk读:DSF声道block在文件里相邻排布,一次读完整段再拆声道,
  // 不再每4KB逐声道小读+分配(SAF/FUSE下是吞吐抖动主因);DFF本就整段读。
  byte[][] readDsdChannels(java.nio.channels.FileChannel ch,DsdInfo d,long byteStart,int len)throws Exception{
    byte[][] out=new byte[d.channels][Math.max(0,len)];
    if(len<=0)return out;
    if(d.dsf){long firstBlock=byteStart/d.blockSize;int within=(int)(byteStart%d.blockSize);
      int blocks=(within+len+d.blockSize-1)/d.blockSize;
      long regionPos=d.dataOffset+firstBlock*d.channels*(long)d.blockSize;
      byte[] region=readAt(ch,regionPos,blocks*d.channels*d.blockSize);
      for(int c=0;c<d.channels;c++){int done=0;
        for(int b=0;b<blocks&&done<len;b++){
          int src=b*d.channels*d.blockSize+c*d.blockSize+(b==0?within:0);
          int n=Math.min(len-done,d.blockSize-(b==0?within:0));
          if(src>=region.length)break;n=Math.min(n,region.length-src);if(n<=0)break;
          System.arraycopy(region,src,out[c],done,n);done+=n;}}
      return out;}
    byte[] all=readAt(ch,d.dataOffset+byteStart*d.channels,len*d.channels);
    for(int i=0;i<len;i++)for(int c=0;c<d.channels;c++){
      int p=i*d.channels+c;if(p<all.length)out[c][i]=all[p];}
    return out;}
  String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
  String localIp(){String fallback=null;
    try{for(Enumeration<NetworkInterface> e=NetworkInterface.getNetworkInterfaces();e.hasMoreElements();){NetworkInterface n=e.nextElement();
      if(!n.isUp()||n.isLoopback())continue;
      for(Enumeration<InetAddress> a=n.getInetAddresses();a.hasMoreElements();){InetAddress x=a.nextElement();
        if(!x.isLoopbackAddress()&&x instanceof Inet4Address){
          if(n.getName().startsWith("wlan"))return x.getHostAddress();
          if(fallback==null)fallback=x.getHostAddress();}}}}catch(Exception ignored){}
    return fallback==null?"127.0.0.1":fallback;}
  void stopAll(){try{stopAll0();}catch(Throwable e){CrashLog.record(this,"停止直推",e);}}
  synchronized void stopAll0(){sessionGen++;streamGen++;
    synchronized(streamLock){if(activeStream!=null)try{activeStream.close();}catch(Exception ignored){}activeStream=null;}
    if(!run&&server==null)return;run=false;active=false;pausedState=false;
    new Thread(()->{try{soap("Stop","<InstanceID>0</InstanceID>");}catch(Exception ignored){}}).start();
    try{if(server!=null)server.close();}catch(Exception ignored){}server=null;
    try{if(wifiLock!=null&&wifiLock.isHeld())wifiLock.release();}catch(Exception ignored){}
    try{if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();}catch(Exception ignored){}
    diag="";muteState="";}
  public void onDestroy(){try{stopAll();}catch(Throwable ignored){}super.onDestroy();}
}
