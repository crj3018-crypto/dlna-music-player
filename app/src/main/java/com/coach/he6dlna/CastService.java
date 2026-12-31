package com.coach.he6dlna;
import android.app.*;import android.content.*;import android.media.*;import android.media.projection.*;import android.media.session.*;import android.net.wifi.*;import android.os.*;
import java.io.*;import java.net.*;import java.nio.ByteBuffer;import java.util.concurrent.*;
public class CastService extends Service{
  MediaProjection proj;AudioRecord rec;ServerSocket server;volatile boolean run,paused=false;String ctrl,rcCtrl;
  static final int CHUNK=16384; volatile int sampleRate=48000; // v10无损：捕获采样率按系统原生(通常48k，上限96k)
  static final long BIG_LEN=2147483647L; // 伪大文件长度，代替chunked（很多DLNA渲染器不支持chunked）
  static volatile float gainTrim=1f; static volatile long castStart=0; static volatile boolean casting=false;
  static volatile String muteState=""; static volatile boolean pausedState=false; static volatile int headphoneVol=-1; volatile int desiredVol=50;
  static volatile int uiVol=50;
  static volatile String streamDiag=""; // v7诊断：模式/推流速率/缓冲水位/重连次数
  volatile int streamGen=0; int savedVol=-1; AudioManager am;
  double agcGain=1.0;
  volatile int mutePhase=0; volatile long phaseStart=0; volatile boolean sawSound=false;
  // v10推流：无损WAV/LPCM为主（48k/16bit=1536kbps，远超LDAC 990kbps）；耳机拒收时才回退AAC320保底
  volatile boolean aacMode=false,fallbackDone=false; MediaCodec codec=null; final Object codecLock=new Object(); long ptsUs=0; int aacFailStreak=0;
  static class Chunk{byte[] d;long t;Chunk(byte[] d,long t){this.d=d;this.t=t;}}
  final ArrayBlockingQueue<Chunk> queue=new ArrayBlockingQueue<Chunk>(800);
  volatile long queueBytes=0;
  volatile String streamUrl=null; volatile Socket activeSocket=null; volatile long lastReplay=0,firstPlayAt=0;
  volatile boolean connActive=false,everConnected=false; volatile long connStart=0,bytesThisConn=0,bytesTotal=0;
  volatile int reconnects=0; volatile long rateWindowStart=0,rateWindowBytes=0; volatile double rateKBs=0;
  WifiManager.WifiLock wifiLock;PowerManager.WakeLock wakeLock;
  MediaSession session;VolumeProvider volProvider;
  Handler mainHandler=new Handler(Looper.getMainLooper());Runnable pendingVol=null;
  public IBinder onBind(Intent i){return null;}
  public int onStartCommand(Intent i,int f,int id){CrashLog.install(this);try{return onStartCommand0(i,f,id);}catch(Throwable e){CrashLog.record(this,"投放服务启动",e);streamDiag="启动失败已记录："+e;casting=false;run=false;try{stopForeground(true);}catch(Throwable ignored){}try{stopSelf();}catch(Throwable ignored){}return START_NOT_STICKY;}}int onStartCommand0(Intent i,int f,int id){
    String a=i==null?null:i.getAction();
    if("STOP".equals(a)){stopAll();stopSelf();return START_NOT_STICKY;}
    if("PAUSE".equals(a)){paused=true;pausedState=true;new Thread(()->{try{soap("Pause","<InstanceID>0</InstanceID>");}catch(Exception ignored){}}).start();return START_STICKY;}
    if("RESUME".equals(a)){paused=false;pausedState=false;new Thread(()->{try{soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Throwable e){CrashLog.record(this,"Play指令",e);}}).start();return START_STICKY;}
    if("VOLUME".equals(a)){setDesiredVol(i.getIntExtra("vol",50));return START_STICKY;}
    if(i==null||i.getStringExtra("ctrl")==null||(Build.VERSION.SDK_INT>=33?i.getParcelableExtra("data",Intent.class):i.getParcelableExtra("data"))==null){streamDiag="投放参数缺失，已取消";stopSelf();return START_NOT_STICKY;}if(casting){stopAll();try{Thread.sleep(300);}catch(Throwable ignored){}}ctrl=i.getStringExtra("ctrl");rcCtrl=i.getStringExtra("rc");desiredVol=i.getIntExtra("vol",50);uiVol=desiredVol;
    NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
    nm.createNotificationChannel(new NotificationChannel("cast","投放",NotificationManager.IMPORTANCE_LOW));
    Notification notif=new Notification.Builder(this,"cast").setContentTitle("DLNA Music Player 投放中 v1.3").setContentText(i.getStringExtra("name")+"（音量键控制耳机）").setSmallIcon(android.R.drawable.ic_media_play).build();
    try{if(Build.VERSION.SDK_INT>=29)startForeground(1,notif,android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);else startForeground(1,notif);}
    catch(Throwable e){CrashLog.record(this,"前台服务启动",e);streamDiag="前台服务启动失败："+e;stopSelf();return START_NOT_STICKY;}
    am=(AudioManager)getSystemService(AUDIO_SERVICE);
    try{savedVol=am.getStreamVolume(AudioManager.STREAM_MUSIC);fullMute();}catch(Exception ignored){}
    mutePhase=0;sawSound=false;phaseStart=System.currentTimeMillis();muteState="手机本地已静音，音量键控制耳机；检测捕获电平中";
    try{WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
      wifiLock=wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY,"he6dlna");wifiLock.setReferenceCounted(false);wifiLock.acquire();}catch(Exception ignored){}
    try{PowerManager pm=(PowerManager)getSystemService(POWER_SERVICE);
      wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"he6dlna:cast");wakeLock.setReferenceCounted(false);wakeLock.acquire();}catch(Exception ignored){}
    setupRemoteVolumeSession();
    MediaProjectionManager m=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
    proj=m.getMediaProjection(i.getIntExtra("code",0),(Intent)(Build.VERSION.SDK_INT>=33?i.getParcelableExtra("data",Intent.class):i.getParcelableExtra("data")));if(proj==null){streamDiag="投放授权无效，请重新点投放";stopSelf();return START_NOT_STICKY;}try{proj.registerCallback(new MediaProjection.Callback(){public void onStop(){run=false;casting=false;}},mainHandler);}catch(Throwable e){CrashLog.record(this,"投放回调注册",e);}
    run=true;paused=false;pausedState=false;casting=true;castStart=System.currentTimeMillis();agcGain=1.0;
    queue.clear();queueBytes=0;aacMode=false;fallbackDone=false;aacFailStreak=0;reconnects=0;bytesTotal=0;everConnected=false;connActive=false;firstPlayAt=0;
    streamDiag="预缓冲中…";
    new Thread(this::serve).start();
    new Thread(()->{try{Thread.sleep(800);queryVolume();applyVolumeNow(desiredVol);}catch(Exception ignored){}}).start();
    new Thread(this::enforceLoop).start();new Thread(this::monitorLoop).start();
    return START_STICKY;
  }
  void setupRemoteVolumeSession(){try{
    volProvider=new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE,100,desiredVol){
      public void onSetVolumeTo(int v){try{setDesiredVol(v);}catch(Throwable e){CrashLog.record(CastService.this,"远程音量",e);}}
      public void onAdjustVolume(int dir){try{if(dir!=0)setDesiredVol(desiredVol+dir*5);}catch(Throwable e){CrashLog.record(CastService.this,"远程音量",e);}}
    };
    session=new MediaSession(this,"HE6DLNA");
    session.setCallback(new MediaSession.Callback(){});
    session.setPlaybackToRemote(volProvider);
    session.setPlaybackState(new PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING,0,1f)
      .setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE).build());
    session.setActive(true);
  }catch(Throwable e){CrashLog.record(this,"远程音量会话",e);}}
  void setDesiredVol(int v){desiredVol=Math.max(0,Math.min(100,v));uiVol=desiredVol;
    try{if(volProvider!=null)volProvider.setCurrentVolume(desiredVol);}catch(Exception ignored){}
    if(pendingVol!=null)mainHandler.removeCallbacks(pendingVol);
    final int fv=desiredVol;pendingVol=()->applyVolumeNow(fv);mainHandler.postDelayed(pendingVol,250);}
  boolean initCodec(){try{
    MediaFormat fmt=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,sampleRate,2);
    fmt.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
    fmt.setInteger(MediaFormat.KEY_BIT_RATE,320000);
    fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE,CHUNK*2);
    codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
    codec.configure(fmt,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();ptsUs=0;return true;
  }catch(Throwable e){CrashLog.record(this,"AAC编码器初始化",e);codec=null;return false;}}
  void serve(){try{serve0();}catch(Throwable e){CrashLog.record(this,"推流启动",e);streamDiag="推流启动失败已记录："+e;casting=false;run=false;}}void serve0(){try{
    server=new ServerSocket(0);server.setReuseAddress(true);int port=server.getLocalPort();
    String ip=localIp();
    // 捕获采样率：取系统输出原生采样率(通常48k)，上限96k下限48k。192k源经系统混音后捕获不到原码流
    try{String ns=am==null?null:am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE);
      int n=ns==null?48000:Integer.parseInt(ns);sampleRate=Math.max(48000,Math.min(96000,n));}catch(Throwable ignored){sampleRate=48000;}
    streamUrl="http://"+ip+":"+port+"/stream.wav";
    AudioPlaybackCaptureConfiguration cfg=new AudioPlaybackCaptureConfiguration.Builder(proj)
      .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
    AudioFormat fmt=new AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
    int min=AudioRecord.getMinBufferSize(sampleRate,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT);
    rec=new AudioRecord.Builder().setAudioPlaybackCaptureConfig(cfg).setAudioFormat(fmt).setBufferSizeInBytes(Math.max(min*4,sampleRate*8)).build();
    if(rec.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("AudioRecord未初始化");rec.startRecording();
    Thread cap=new Thread(this::captureLoop);cap.setPriority(Thread.MAX_PRIORITY);cap.start();
    // 预缓冲约3秒再Play：耳机一开播就有缓冲垫底，吸收WiFi抖动（代价延迟+约3秒）
    new Thread(()->{long t0=System.currentTimeMillis();
      while(run&&queueSeconds()<3.0&&System.currentTimeMillis()-t0<7000){try{Thread.sleep(200);}catch(Exception ignored){}}
      if(run){firstPlayAt=System.currentTimeMillis();replay();}}).start();
    while(run){try{Socket s=server.accept();new Thread(()->handleConn(s)).start();}
      catch(Exception e){if(run){try{Thread.sleep(500);}catch(Exception ignored){}}}}
  }catch(Throwable e){CrashLog.record(this,"推流启动",e);streamDiag="启动失败已记录："+e;casting=false;run=false;}}
  double queueSeconds(){return queueBytes/(aacMode?40000.0:sampleRate*4.0);}
  void offerChunk(byte[] d){Chunk c=new Chunk(d,System.currentTimeMillis());
    while(queueSeconds()>8.0){Chunk old=queue.poll();if(old==null)break;queueBytes-=old.d.length;} // 积压超8秒丢最旧，防延迟无限涨
    if(queue.offer(c))queueBytes+=d.length;}
  void captureLoop(){try{captureLoop0();}catch(Throwable e){CrashLog.record(this,"音频捕获",e);streamDiag="捕获异常已记录："+e;}}void captureLoop0(){try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO);}catch(Throwable ignored){}
    while(run){byte[] buf=new byte[CHUNK];int n;
      AudioRecord r=rec;try{n=r==null?-1:r.read(buf,0,buf.length);}catch(Throwable e){n=-1;}
      if(n>0){byte[] out=n==buf.length?buf:java.util.Arrays.copyOf(buf,n);
        if(paused)java.util.Arrays.fill(out,(byte)0);else process(out,out.length);
        if(aacMode){if(!feedEncoder(out)){/*AAC保底也异常则继续发静音保流不崩*/}}
        else offerChunk(out);
      }else{try{Thread.sleep(50);}catch(Exception ignored){}}}}
  boolean feedEncoder(byte[] pcm){synchronized(codecLock){
    if(codec==null||!aacMode)return false;
    try{
    int off=0;long deadline=System.currentTimeMillis()+2000;
    while(off<pcm.length){
      if(System.currentTimeMillis()>deadline){CrashLog.record(this,"AAC编码超时丢帧",new IllegalStateException("encoder stall"));return true;}
      int idx=codec.dequeueInputBuffer(5000);if(idx<0){drainEncoderLocked();continue;}
      ByteBuffer in=codec.getInputBuffer(idx);if(in==null){codec.queueInputBuffer(idx,0,0,ptsUs,0);continue;}in.clear();
      int len=Math.min(in.capacity(),pcm.length-off);len&=~3;
      if(len<=0)len=Math.min(in.capacity(),pcm.length-off);
      in.put(pcm,off,len);
      codec.queueInputBuffer(idx,0,len,ptsUs,0);
      ptsUs+=(len/4)*1000000L/sampleRate;off+=len;
      drainEncoderLocked();
    }
    return true;
  }catch(Throwable e){CrashLog.record(this,"AAC编码",e);return false;}}}
  void drainEncoderLocked(){try{
    MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();int guard=0;
    while(codec!=null&&guard++<64){int idx=codec.dequeueOutputBuffer(info,0);if(idx<0)break;
      try{if(info.size>0){ByteBuffer out=codec.getOutputBuffer(idx);
        if(out!=null&&info.offset+info.size<=out.capacity()){out.position(info.offset);out.limit(info.offset+info.size);
        byte[] frame=new byte[info.size+7];adtsHeader(frame,info.size+7);out.get(frame,7,info.size);
        offerChunk(frame);}}}catch(Throwable e){CrashLog.record(this,"AAC取帧",e);}
      try{codec.releaseOutputBuffer(idx,false);}catch(Throwable ignored){}}
  }catch(Throwable e){CrashLog.record(this,"AAC排空",e);}}
  void adtsHeader(byte[] h,int totalLen){ // AAC-LC保底，采样率索引按实际
    int idx=sampleRate>=96000?0:sampleRate>=64000?2:sampleRate>=48000?3:4;
    h[0]=(byte)0xFF;h[1]=(byte)0xF1;h[2]=(byte)((1<<6)|(idx<<2)|(2>>2));h[3]=(byte)(((2&3)<<6)|(totalLen>>11));
    h[4]=(byte)(totalLen>>3);h[5]=(byte)(((totalLen&7)<<5)|0x1F);h[6]=(byte)0xFC;}
  void handleConn(Socket s){final int gen=++streamGen;long myBytes=0;
    try{
    s.setTcpNoDelay(true);s.setKeepAlive(true);try{s.setSendBufferSize(524288);}catch(Exception ignored){}
    s.setSoTimeout(6000);
    InputStream in=s.getInputStream();StringBuilder head=new StringBuilder();int state=0,c;
    while((c=in.read())!=-1){head.append((char)c);if(c=='\r')state++;else if(c=='\n'&&state>=1){if(state>=3)break;state=2;}else if(c!='\r')state=0;if(head.length()>8192)break;}
    String req=head.toString();String method=req.split(" ")[0];
    long rangeStart=0;boolean hasRange=false;
    java.util.regex.Matcher rm=java.util.regex.Pattern.compile("(?im)^Range:\\s*bytes=(\\d+)-").matcher(req);
    if(rm.find()){hasRange=true;try{rangeStart=Long.parseLong(rm.group(1));}catch(Exception ignored){}}
    OutputStream raw=s.getOutputStream();
    // 不用chunked：伪大文件Content-Length+Range应答，兼容只认文件式HTTP的渲染器
    StringBuilder hb=new StringBuilder();
    hb.append(hasRange&&rangeStart>0?"HTTP/1.1 206 Partial Content\r\n":"HTTP/1.1 200 OK\r\n");
    hb.append("Content-Type: ").append(aacMode?"audio/aac":"audio/wav").append("\r\n");
    hb.append("Content-Length: ").append(BIG_LEN-Math.min(rangeStart,BIG_LEN-1)).append("\r\n");
    if(hasRange&&rangeStart>0)hb.append("Content-Range: bytes ").append(rangeStart).append("-").append(BIG_LEN-1).append("/").append(BIG_LEN).append("\r\n");
    hb.append("Accept-Ranges: bytes\r\nConnection: keep-alive\r\nCache-Control: no-cache\r\n");
    hb.append("transferMode.dlna.org: Streaming\r\n");
    hb.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\r\n\r\n");
    if("HEAD".equals(method)){raw.write(hb.toString().getBytes());raw.flush();s.close();return;}
    activeSocket=s;connActive=true;everConnected=true;connStart=System.currentTimeMillis();bytesThisConn=0;
    s.setSoTimeout(0);
    BufferedOutputStream o=new BufferedOutputStream(raw,131072);
    o.write(hb.toString().getBytes());
    if(!aacMode){byte[] wh=wavHeader();o.write(wh);myBytes+=wh.length;}
    o.flush();
    int sinceFlush=0;
    while(run&&gen==streamGen){
      Chunk ch=queue.poll(500,TimeUnit.MILLISECONDS);
      if(ch==null){o.flush();continue;} // 编码器持续产出（含静音帧），无需插入静音保流
      queueBytes-=ch.d.length;
      long age=System.currentTimeMillis()-ch.t;
      while(age>9000){Chunk newer=queue.poll();if(newer==null)break;queueBytes-=newer.d.length;ch=newer;age=System.currentTimeMillis()-ch.t;}
      o.write(ch.d);myBytes+=ch.d.length;bytesThisConn=myBytes;bytesTotal+=ch.d.length;
      rateWindowBytes+=ch.d.length;
      if(++sinceFlush>=8||queue.isEmpty()){o.flush();sinceFlush=0;}
    }
  }catch(java.io.IOException e){/* Connection reset/Broken pipe=耳机断开,正常,不记崩溃 */}catch(Throwable e){CrashLog.record(this,"推流连接",e);}
  finally{
    if(gen==streamGen){connActive=false;
      long dur=System.currentTimeMillis()-connStart;
      if(run&&!aacMode&&!fallbackDone&&dur<4000&&myBytes<400000){
        if(++aacFailStreak>=2){switchToAac("耳机疑似不接受无损WAV流");}
      }else if(myBytes>=400000)aacFailStreak=0;
      // 断线自动重连：等2.5秒没新连接就重发SetAVTransportURI+Play
      if(run&&!paused)new Thread(()->{try{Thread.sleep(2500);}catch(Exception ignored){}
        if(run&&!paused&&!connActive&&System.currentTimeMillis()-lastReplay>6000){reconnects++;replay();}}).start();
    }
    try{s.close();}catch(Exception ignored){}}}
  void switchToAac(String why){if(fallbackDone||aacMode)return;fallbackDone=true;
    if(!initCodec()){muteState="无损WAV耳机未接受，AAC保底编码器也不可用";return;}
    aacMode=true;queue.clear();queueBytes=0;
    if(streamUrl!=null)streamUrl=streamUrl.replace("/stream.wav","/stream.aac");
    muteState="已回退AAC320保底推流（"+why+"）";
    new Thread(()->{try{Thread.sleep(600);}catch(Exception ignored){}
      if(run){reconnects++;replay();}}).start();}
  void monitorLoop(){try{monitorLoop0();}catch(Throwable e){CrashLog.record(this,"推流监控",e);}}void monitorLoop0(){int stoppedStreak=0;rateWindowStart=System.currentTimeMillis();
    while(run){try{Thread.sleep(2000);}catch(Exception ignored){}
    if(!run)break;long now=System.currentTimeMillis();
    long win=now-rateWindowStart;
    if(win>=2000){rateKBs=rateWindowBytes*1000.0/win/1024.0;rateWindowBytes=0;rateWindowStart=now;}
    streamDiag=(aacMode?"AAC 320kbps保底":"无损WAV/LPCM "+(sampleRate/1000)+"kHz/16bit "+(sampleRate*4*8/1000)+"kbps")+" 推流"+String.format("%.0f",rateKBs)+"KB/s 缓冲"+String.format("%.1f",queueSeconds())+"秒 重连"+reconnects+"次 "+(connActive?"已连接":"未连接");
    if(paused)continue;
    // 无损WAV发了Play却一直没连接：耳机可能拒收，回退AAC保底试一次
    if(!aacMode&&!fallbackDone&&firstPlayAt>0&&!everConnected&&now-firstPlayAt>12000){switchToAac("耳机未连接无损WAV流");continue;}
    if(now-castStart>12000&&now-lastReplay>15000&&!connActive){
      String st=transportState();
      if(st!=null&&(st.contains("STOPPED")||st.contains("NO_MEDIA"))){
        if(++stoppedStreak>=2){stoppedStreak=0;reconnects++;replay();}}
      else stoppedStreak=0;}}}
  void replay(){if(streamUrl==null)return;lastReplay=System.currentTimeMillis();try{
    soap("SetAVTransportURI","<InstanceID>0</InstanceID><CurrentURI>"+esc(streamUrl)+"</CurrentURI><CurrentURIMetaData>"+esc(didl(streamUrl))+"</CurrentURIMetaData>");
    soap("Play","<InstanceID>0</InstanceID><Speed>1</Speed>");}catch(Throwable e){CrashLog.record(this,"Play指令",e);}}
  String transportState(){try{
    String env="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:GetTransportInfo xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\"><InstanceID>0</InstanceID></u:GetTransportInfo></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(ctrl).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(3000);c.setReadTimeout(3000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:AVTransport:1#GetTransportInfo\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));
    if(c.getResponseCode()<400){InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[2048];int n;while((n=in.read(b))>0)bos.write(b,0,n);
      java.util.regex.Matcher m=java.util.regex.Pattern.compile("<CurrentTransportState>([^<]+)</CurrentTransportState>").matcher(bos.toString("UTF-8"));
      if(m.find())return m.group(1);}
  }catch(Throwable e){CrashLog.record(this,"查询播放状态",e);}return null;}
  void process(byte[] d,int n){
    double sum=0;int cnt=0;
    for(int k=0;k+1<n;k+=2){int v=(short)((d[k]&255)|(d[k+1]<<8));sum+=(double)v*v;cnt++;}
    if(cnt==0)return;double rms=Math.sqrt(sum/cnt);muteTick(rms);
    if(mutePhase==4&&rms>30){double want=Math.max(1.0,Math.min(32.0,6000.0/rms));
      if(Math.abs(want-agcGain)/agcGain>0.15){if(want>agcGain)agcGain+=(want-agcGain)*0.01;else agcGain+=(want-agcGain)*0.1;}}
    else if(mutePhase!=4&&agcGain!=1.0)agcGain+=(1.0-agcGain)*0.05;
    double g=agcGain*gainTrim;if(g<1.01&&g>0.99)return;
    for(int k=0;k+1<n;k+=2){int v=(short)((d[k]&255)|(d[k+1]<<8));double x=v*g;
      if(x>30000)x=30000+(x-30000)*0.1;if(x<-30000)x=-30000+(x+30000)*0.1;
      int y=(int)Math.max(-32768,Math.min(32767,x));d[k]=(byte)y;d[k+1]=(byte)(y>>8);}
  }
  byte[] wavHeader(){ByteArrayOutputStream o=new ByteArrayOutputStream();
    // 长度与Content-Length一致的伪大文件头，不再用0xFFFFFFFF（部分渲染器解析溢出/停播）
    try{o.write("RIFF".getBytes());le(o,(int)(BIG_LEN-8));o.write("WAVEfmt ".getBytes());le(o,16);le2(o,1);le2(o,2);le(o,sampleRate);le(o,sampleRate*4);le2(o,4);le2(o,16);o.write("data".getBytes());le(o,(int)(BIG_LEN-44));}catch(Exception ignored){}
    return o.toByteArray();}
  void le(ByteArrayOutputStream o,int v){o.write(v);o.write(v>>8);o.write(v>>16);o.write(v>>24);}
  void le2(ByteArrayOutputStream o,int v){o.write(v);o.write(v>>8);}
  String didl(String url){
    String pi=aacMode?"http-get:*:audio/aac:DLNA.ORG_PN=AAC_ADTS_320;DLNA.ORG_OP=01;DLNA.ORG_CI=0"
                     :"http-get:*:audio/wav:DLNA.ORG_PN=LPCM;DLNA.ORG_OP=01;DLNA.ORG_CI=0";
    return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\"><item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>Phone Audio</dc:title><upnp:class>object.item.audioItem</upnp:class><res protocolInfo=\""+pi+"\" sampleFrequency=\""+sampleRate+"\" bitsPerSample=\"16\" nrAudioChannels=\"2\">"+url+"</res></item></DIDL-Lite>";}
  void soap(String action,String body)throws Exception{soapTo(ctrl,"AVTransport",action,body);}
  int soapTo(String url,String svc,String action,String body)throws Exception{
    String env="<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+" xmlns:u=\"urn:schemas-upnp-org:service:"+svc+":1\">"+body+"</u:"+action+"></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(5000);c.setReadTimeout(5000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:"+svc+":1#"+action+"\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));int code=c.getResponseCode();
    try{InputStream in=code<400?c.getInputStream():c.getErrorStream();if(in!=null){byte[] b=new byte[2048];while(in.read(b)>0){}}}catch(Exception ignored){}
    return code;
  }
  String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;");}
  String localIp(){String fallback=null;
    try{for(java.util.Enumeration<NetworkInterface> e=NetworkInterface.getNetworkInterfaces();e.hasMoreElements();){NetworkInterface n=e.nextElement();
      if(!n.isUp()||n.isLoopback())continue;
      for(java.util.Enumeration<InetAddress> a=n.getInetAddresses();a.hasMoreElements();){InetAddress x=a.nextElement();
        if(!x.isLoopbackAddress()&&x instanceof Inet4Address){
          if(n.getName().startsWith("wlan"))return x.getHostAddress(); // 优先WiFi接口，避开移动数据IP
          if(fallback==null)fallback=x.getHostAddress();}}}}catch(Exception ignored){}
    return fallback==null?"127.0.0.1":fallback;}
  void stopAll(){try{stopAll0();}catch(Throwable e){CrashLog.record(this,"停止投放",e);}}synchronized void stopAll0(){if(!run&&savedVol<0&&rec==null&&server==null)return;run=false;casting=false;streamGen++;streamDiag="";
    new Thread(()->{try{soap("Stop","<InstanceID>0</InstanceID>");}catch(Exception ignored){}}).start();
    try{if(activeSocket!=null)activeSocket.close();}catch(Exception ignored){}
    try{if(rec!=null){rec.stop();rec.release();rec=null;}}catch(Exception ignored){}
    synchronized(codecLock){try{if(codec!=null){codec.stop();codec.release();}}catch(Throwable ignored){}codec=null;}
    try{if(server!=null)server.close();}catch(Exception ignored){}
    try{if(proj!=null)proj.stop();}catch(Exception ignored){}
    try{if(session!=null){session.setActive(false);session.release();session=null;}}catch(Exception ignored){}
    try{if(wifiLock!=null&&wifiLock.isHeld())wifiLock.release();}catch(Exception ignored){}
    try{if(wakeLock!=null&&wakeLock.isHeld())wakeLock.release();}catch(Exception ignored){}
    try{if(am!=null&&savedVol>=0){am.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_UNMUTE,0);am.setStreamVolume(AudioManager.STREAM_MUSIC,savedVol,0);}}catch(Exception ignored){} muteState="";
    savedVol=-1;queue.clear();queueBytes=0;}
  void fullMute(){try{am.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_MUTE,0);}catch(Exception ignored){}
    try{am.setStreamVolume(AudioManager.STREAM_MUSIC,0,0);}catch(Exception ignored){}}
  void lowVol(){try{am.adjustStreamVolume(AudioManager.STREAM_MUSIC,AudioManager.ADJUST_UNMUTE,0);}catch(Exception ignored){}
    try{am.setStreamVolume(AudioManager.STREAM_MUSIC,1,0);}catch(Exception ignored){}}
  void enforceLoop(){try{enforceLoop0();}catch(Throwable e){CrashLog.record(this,"静音保持",e);}}void enforceLoop0(){while(run){try{Thread.sleep(500);}catch(Exception ignored){}
    if(run&&(mutePhase==0||mutePhase==2||mutePhase==3)&&am!=null){
      try{if(am.getStreamVolume(AudioManager.STREAM_MUSIC)>0)fullMute();}catch(Exception ignored){}}}}
  synchronized void muteTick(double rms){
    long now=System.currentTimeMillis();boolean sound=rms>30;
    if(sound)sawSound=true;
    switch(mutePhase){
      case 0:
        if(sound){mutePhase=3;muteState="手机本地静音，耳机正常；音量键/滑条控制耳机";}
        else if(now-phaseStart>6000){lowVol();mutePhase=1;phaseStart=now;sawSound=false;muteState="全静音时捕获无声，升最低档探测中";}
        break;
      case 1:
        if(sound){fullMute();mutePhase=2;phaseStart=now;sawSound=false;muteState="二次全静音复测中";}
        break;
      case 2:
        if(sound){mutePhase=3;muteState="手机本地静音，耳机正常；音量键/滑条控制耳机";}
        else if(now-phaseStart>2000){lowVol();mutePhase=4;muteState="此机全静音会连捕获一起无声，已兜底最低档+增益补偿";}
        break;
      default: break;
    }
  }
  void applyVolumeNow(final int v){
    if(rcCtrl!=null){new Thread(()->{try{
      int code=soapTo(rcCtrl,"RenderingControl","SetVolume","<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>"+v+"</DesiredVolume>");
      if(code<400){gainTrim=1f;headphoneVol=v;}
      else gainTrim=Math.max(0.05f,v/50f);
    }catch(Throwable e){CrashLog.record(this,"耳机音量",e);gainTrim=Math.max(0.05f,v/50f);}}).start();}
    else gainTrim=Math.max(0.05f,v/50f);
  }
  void queryVolume(){if(rcCtrl==null)return;try{
    String env="<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><u:GetVolume xmlns:u=\"urn:schemas-upnp-org:service:RenderingControl:1\"><InstanceID>0</InstanceID><Channel>Master</Channel></u:GetVolume></s:Body></s:Envelope>";
    HttpURLConnection c=(HttpURLConnection)new URL(rcCtrl).openConnection();c.setRequestMethod("POST");c.setDoOutput(true);c.setConnectTimeout(3000);c.setReadTimeout(3000);
    c.setRequestProperty("Content-Type","text/xml; charset=\"utf-8\"");
    c.setRequestProperty("SOAPACTION","\"urn:schemas-upnp-org:service:RenderingControl:1#GetVolume\"");
    c.getOutputStream().write(env.getBytes("UTF-8"));
    if(c.getResponseCode()<400){InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] b=new byte[2048];int n;while((n=in.read(b))>0)bos.write(b,0,n);
      java.util.regex.Matcher m=java.util.regex.Pattern.compile("<CurrentVolume>(\\d+)</CurrentVolume>").matcher(bos.toString("UTF-8"));
      if(m.find())headphoneVol=Integer.parseInt(m.group(1));}
  }catch(Exception ignored){}}
  public void onDestroy(){try{stopAll();}catch(Throwable ignored){}super.onDestroy();}
}
