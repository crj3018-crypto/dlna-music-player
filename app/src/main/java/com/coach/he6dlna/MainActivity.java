package com.coach.he6dlna;
import android.app.*;import android.content.*;import android.media.*;import android.media.projection.*;import android.media.session.*;import android.net.*;import android.net.wifi.*;import android.os.*;import android.provider.Settings;import android.provider.DocumentsContract;import android.content.res.Configuration;import android.view.*;import android.graphics.*;import android.graphics.drawable.*;import android.widget.*;
import java.io.*;import java.net.*;import java.util.*;
public class MainActivity extends Activity{
  TextView connLabel,diag,timeLabel,auth,songLabel,playlistLabel,rateLabel,coverPlaceholder,playlistTitle,nativeInfoLabel,streamInfoLabel;ImageView coverView,bgView;String lastCoverKey="",previewNativeInfo="";java.util.ArrayList<String> pickedUris=new java.util.ArrayList<>();java.util.ArrayList<String> pickedNames=new java.util.ArrayList<>();java.util.ArrayList<String> pickedCovers=new java.util.ArrayList<>();java.util.ArrayList<String> pickedAlbums=new java.util.ArrayList<>();Button playBtn,prevBtn,nextBtn,castBtn;boolean castUiActive=false;LinearLayout plistCard,outerLayout;ListView playlistList;java.util.ArrayList<Object[]> playlistRows=new java.util.ArrayList<>();int pickedIndex=0,lastUiIndex=-1,optimisticIndex=-1;boolean optimisticPending=false;long optimisticAt=0;boolean uiStarted=false,landscape=false;WifiManager.MulticastLock lock;
  SeekBar progress,volume;boolean userSeeking=false,touchingVolume=false;
  static class Dev{String name,loc,ctrl,rc,cm,host,raw;}
  final List<Dev> devs=Collections.synchronizedList(new ArrayList<Dev>());Dev selected;
  volatile int respCount=0,locCount=0;volatile boolean searching=false;
  Handler handler=new Handler(Looper.getMainLooper());
  protected void onCreate(Bundle b){super.onCreate(b);CrashLog.install(this);try{buildUi();}catch(Throwable e){CrashLog.record(this,"界面启动",e);try{TextView tv=new TextView(this);tv.setTextSize(16);tv.setPadding(40,40,40,40);tv.setText("启动出错已记录："+e+"\n请截图发回。点任意处重试。");tv.setOnClickListener(v->recreate());setContentView(tv);}catch(Throwable ignored){}}}  GradientDrawable round(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(radius);return g;}
  GradientDrawable glass(){GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
      new int[]{Color.argb(72,190,215,255),Color.argb(38,120,150,225),Color.argb(55,170,190,255)});
    g.setCornerRadius(40);g.setStroke(2,Color.argb(105,255,255,255));return g;}
  // v1.6:字体整体改小+单行文字自动缩放,长歌名/设备名/参数行完整放进方框不截断
  void fit(TextView tv,int min,int max){tv.setSingleLine(true);
    tv.setAutoSizeTextTypeUniformWithConfiguration(min,max,1,android.util.TypedValue.COMPLEX_UNIT_SP);}
  void fitWrap(TextView tv,int min,int max,int lines){tv.setSingleLine(false);tv.setMaxLines(lines);
    tv.setAutoSizeTextTypeUniformWithConfiguration(min,max,1,android.util.TypedValue.COMPLEX_UNIT_SP);}
  Button styledBtn(String text,int bg){Button b=new Button(this);b.setText(text);b.setTextSize(12);b.setSingleLine(true);b.setIncludeFontPadding(false);
    b.setTextColor(Color.WHITE);b.setBackground(round(bg,28));b.setAllCaps(false);b.setMinHeight(0);b.setMinimumHeight(0);
    b.setPadding(8,0,8,0);
    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,80,1);lp.setMargins(5,5,5,5);b.setLayoutParams(lp);return b;}
  Button iconBtn(String icon,String label,int bg){Button b=new Button(this);
    b.setText(icon+"\n"+label);b.setTextSize(14);b.setIncludeFontPadding(false);b.setMaxLines(2);b.setTextColor(Color.WHITE);
    b.setBackground(round(bg,26));b.setAllCaps(false);b.setMinHeight(0);b.setMinimumHeight(0);
    b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(2,0,2,0);b.setLineSpacing(0,1.05f);
    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);lp.setMargins(5,0,5,0);
    b.setLayoutParams(lp);return b;}
  void updateCastBtn(){if(castBtn==null)return;
    castBtn.setText(castUiActive?"📶\n⏹停止":"📶\n投放"); // v1.6无线连接标志,不用英文字母
    castBtn.setBackground(round(castUiActive?Color.rgb(205,60,60):Color.rgb(52,110,235),26));}
  void buildUi(){
    // v1.6:字体改小自动适配方框、文字显示全,无线标志投放键不用英文字母;v1.5取消「找到 X,点投放开始」提示排,标题下方直接显示当前连接设备(点该行也可切换),去掉底部重复设备条;
    // 保留v1.4顶部小图标键/搜索下拉/DLNA开关与v1.3高亮立即更新/崩溃修复/封面完整/双框同宽
    FrameLayout frame=new FrameLayout(this);
    bgView=new ImageView(this);bgView.setScaleType(ImageView.ScaleType.CENTER_CROP);
    bgView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
      new int[]{Color.rgb(10,16,38),Color.rgb(4,6,14),Color.rgb(16,10,34)}));
    frame.addView(bgView,new FrameLayout.LayoutParams(-1,-1));
    View shade=new View(this);shade.setBackgroundColor(Color.argb(150,3,5,12));
    frame.addView(shade,new FrameLayout.LayoutParams(-1,-1));
    android.util.DisplayMetrics dm=new android.util.DisplayMetrics();getWindowManager().getDefaultDisplay().getRealMetrics(dm);
    landscape=dm.widthPixels>dm.heightPixels;
    outerLayout=new LinearLayout(this);outerLayout.setOrientation(landscape?0:1);
    outerLayout.setPadding(24,20,24,20);outerLayout.setFitsSystemWindows(true);
    frame.addView(outerLayout,new FrameLayout.LayoutParams(-1,-1));
    // ===== 播放器框(玻璃) =====
    LinearLayout player=new LinearLayout(this);player.setOrientation(1);player.setPadding(22,18,22,16);
    player.setBackground(glass());
    outerLayout.addView(player,landscape?new LinearLayout.LayoutParams(0,-1,1f)
      :new LinearLayout.LayoutParams(-1,0,1.55f));
    LinearLayout titleRow=new LinearLayout(this);titleRow.setOrientation(0);titleRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView t=new TextView(this);t.setText("🎧 DLNA Music Player");t.setTextSize(16);t.setTextColor(Color.WHITE);
    t.setTypeface(null,android.graphics.Typeface.BOLD);fit(t,11,16);
    titleRow.addView(t,new LinearLayout.LayoutParams(0,-2,1));
    TextView ver=new TextView(this);ver.setText("v2.3");ver.setTextSize(11);ver.setTextColor(Color.WHITE);ver.setPadding(16,5,16,5);ver.setBackground(round(Color.rgb(52,110,235),30));titleRow.addView(ver);
    // v1.7:问号改TextView(避开Button默认内边距/最小尺寸裁切),按密度定38dp圆圈,字号20居中完整显示
    TextView help=new TextView(this);help.setText("?");help.setTextSize(20);help.setIncludeFontPadding(true);
    help.setTextColor(Color.WHITE);help.setTypeface(null,android.graphics.Typeface.BOLD);
    help.setGravity(Gravity.CENTER);help.setPadding(0,0,0,0);help.setSingleLine(true);
    help.setClickable(true);help.setFocusable(true);help.setContentDescription("帮助");
    GradientDrawable circle=new GradientDrawable();circle.setShape(GradientDrawable.OVAL);
    circle.setColor(Color.argb(90,255,255,255));circle.setStroke(3,Color.argb(200,255,255,255));help.setBackground(circle);
    int helpPx=Math.round(38*getResources().getDisplayMetrics().density);
    LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(helpPx,helpPx);hlp.setMargins(14,0,0,0);help.setLayoutParams(hlp);
    help.setOnClickListener(v->showHelp());titleRow.addView(help);player.addView(titleRow);
    connLabel=new TextView(this);connLabel.setTextSize(11);connLabel.setTextColor(Color.rgb(190,205,235));
    connLabel.setPadding(4,4,4,2);fit(connLabel,8,11);
    connLabel.setContentDescription("当前连接设备,点按切换");
    connLabel.setOnClickListener(v->showDeviceMenu(v));player.addView(connLabel);updateConnLabel();
    // 顶部一排小按键:🔍搜索 / 📶无线投放(第一次投放第二次停止) / 📂选文件夹 / 💿原文件直推 / 📄单选文件
    LinearLayout iconRow=new LinearLayout(this);iconRow.setOrientation(0);iconRow.setGravity(Gravity.CENTER);
    LinearLayout.LayoutParams irp=new LinearLayout.LayoutParams(-1,88);irp.setMargins(0,4,0,6);
    player.addView(iconRow,irp);
    Button searchBtn=iconBtn("🔍","搜索",Color.argb(80,40,55,95));
    searchBtn.setContentDescription("搜索耳机,下拉菜单切换设备");searchBtn.setOnClickListener(v->showDeviceMenu(v));iconRow.addView(searchBtn);
    castBtn=iconBtn("📶","投放",Color.rgb(52,110,235));
    castBtn.setTextSize(14);castBtn.setTypeface(null,android.graphics.Typeface.BOLD);
    castBtn.setContentDescription("无线投放,第一次投放第二次停止");
    castBtn.setOnClickListener(v->toggleCast());iconRow.addView(castBtn);
    Button folderBtn=iconBtn("📂","文件夹",Color.argb(80,40,55,95));
    folderBtn.setContentDescription("选文件夹");folderBtn.setOnClickListener(v->pickFolder());iconRow.addView(folderBtn);
    Button cdBtn=iconBtn("💿","直推",Color.rgb(120,62,200));
    cdBtn.setContentDescription("原文件直推");cdBtn.setOnClickListener(v->startFileCast());iconRow.addView(cdBtn);
    Button fileBtn=iconBtn("📄","文件",Color.argb(80,40,55,95));
    fileBtn.setContentDescription("单选文件");fileBtn.setOnClickListener(v->pickFiles());iconRow.addView(fileBtn);
    castUiActive=CastService.casting||FileService.active;updateCastBtn();
    LinearLayout right=new LinearLayout(this);right.setOrientation(1);
    player.addView(right,new LinearLayout.LayoutParams(-1,0,1));
    FrameLayout coverBox=new FrameLayout(this);
    right.addView(coverBox,new LinearLayout.LayoutParams(-1,0,1));
    coverView=new ImageView(this);
    coverView.setScaleType(ImageView.ScaleType.FIT_CENTER); // v1.3封面完整显示,不裁切
    coverView.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
      new int[]{Color.rgb(38,52,110),Color.rgb(90,40,120),Color.rgb(20,90,110)}));
    coverBox.addView(coverView,new FrameLayout.LayoutParams(-1,-1));
    coverPlaceholder=new TextView(this);coverPlaceholder.setText("🎧");coverPlaceholder.setTextSize(44);
    coverPlaceholder.setGravity(Gravity.CENTER);
    coverBox.addView(coverPlaceholder,new FrameLayout.LayoutParams(-1,-1));
    // 封面栏下面两排小字(放在封面下方,不遮挡封面):原生格式/比特/赫兹/kbps;推流速率/采样播放形式
    LinearLayout infoBox=new LinearLayout(this);infoBox.setOrientation(1);infoBox.setPadding(16,7,16,8);
    infoBox.setBackground(round(Color.argb(165,4,6,14),24));
    LinearLayout.LayoutParams ibp=new LinearLayout.LayoutParams(-1,-2);ibp.setMargins(0,8,0,0);infoBox.setLayoutParams(ibp);
    nativeInfoLabel=new TextView(this);nativeInfoLabel.setTextSize(10);nativeInfoLabel.setTextColor(Color.WHITE);
    fit(nativeInfoLabel,7,10);
    nativeInfoLabel.setText("原生 —");infoBox.addView(nativeInfoLabel);
    streamInfoLabel=new TextView(this);streamInfoLabel.setTextSize(10);streamInfoLabel.setTextColor(Color.rgb(165,195,240));
    fit(streamInfoLabel,7,10);
    streamInfoLabel.setText("推流 —");infoBox.addView(streamInfoLabel);
    right.addView(infoBox);
    songLabel=new TextView(this);songLabel.setText("未播放");songLabel.setTextSize(13);songLabel.setTextColor(Color.WHITE);
    songLabel.setTypeface(null,android.graphics.Typeface.BOLD);songLabel.setGravity(Gravity.CENTER);songLabel.setPadding(6,7,6,0);fitWrap(songLabel,9,13,2);
    right.addView(songLabel);
    rateLabel=new TextView(this);rateLabel.setText("");rateLabel.setTextSize(10);rateLabel.setTextColor(Color.rgb(150,175,220));
    rateLabel.setGravity(Gravity.CENTER);fitWrap(rateLabel,7,10,3);right.addView(rateLabel);
    progress=new SeekBar(this);progress.setMax(1000);progress.setPadding(8,8,8,0);
    progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
      public void onProgressChanged(SeekBar sb,int p,boolean u){if(u&&FileService.active&&FileService.durMs>0)
        timeLabel.setText(fmt(FileService.durMs*p/1000)+" / "+fmt(FileService.durMs));}
      public void onStartTrackingTouch(SeekBar sb){userSeeking=true;}
      public void onStopTrackingTouch(SeekBar sb){userSeeking=false;seekTo(sb.getProgress());}});
    right.addView(progress);
    timeLabel=new TextView(this);timeLabel.setText("--:-- / --:--");timeLabel.setTextSize(11);timeLabel.setTextColor(Color.rgb(180,195,225));
    timeLabel.setGravity(Gravity.CENTER);right.addView(timeLabel);
    LinearLayout trow=new LinearLayout(this);trow.setOrientation(0);trow.setGravity(Gravity.CENTER);
    prevBtn=styledBtn("⏮ 上一首",Color.argb(90,255,255,255));prevBtn.setTextSize(11);fit(prevBtn,9,11);
    prevBtn.setClickable(true);prevBtn.setFocusable(true);
    prevBtn.setOnClickListener(v->skipTrack(-1));trow.addView(prevBtn);
    playBtn=styledBtn("⏸",Color.rgb(52,110,235));playBtn.setTextSize(16);
    playBtn.setOnClickListener(v->togglePlay());trow.addView(playBtn);
    nextBtn=styledBtn("下一首 ⏭",Color.argb(90,255,255,255));nextBtn.setTextSize(11);fit(nextBtn,9,11);
    nextBtn.setClickable(true);nextBtn.setFocusable(true);
    nextBtn.setOnClickListener(v->skipTrack(1));trow.addView(nextBtn);
    right.addView(trow);
    TextView vt=new TextView(this);vt.setText("🔊 耳机音量");vt.setTextSize(10);vt.setTextColor(Color.rgb(170,190,225));right.addView(vt);
    volume=new SeekBar(this);volume.setMax(100);volume.setProgress(50);
    volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
      public void onProgressChanged(SeekBar sb,int p,boolean u){if(u)sendVolume(p);}
      public void onStartTrackingTouch(SeekBar sb){touchingVolume=true;}
      public void onStopTrackingTouch(SeekBar sb){touchingVolume=false;sendVolume(sb.getProgress());}});
    right.addView(volume);
    // ===== 专辑列表框(玻璃,与播放器框同宽/等宽,只隔10px) =====
    plistCard=new LinearLayout(this);plistCard.setOrientation(1);plistCard.setPadding(22,18,22,16);
    plistCard.setBackground(glass());
    LinearLayout.LayoutParams lp2=landscape?new LinearLayout.LayoutParams(0,-1,1f)
      :new LinearLayout.LayoutParams(-1,0,1f);
    if(landscape)lp2.setMargins(10,0,0,0);else lp2.setMargins(0,10,0,0);
    outerLayout.addView(plistCard,lp2);
    playlistTitle=new TextView(this);playlistTitle.setText("🎵 播放列表");playlistTitle.setTextSize(14);fit(playlistTitle,10,14);
    playlistTitle.setTextColor(Color.WHITE);playlistTitle.setTypeface(null,android.graphics.Typeface.BOLD);
    plistCard.addView(playlistTitle);
    playlistLabel=new TextView(this);playlistLabel.setTextSize(10);playlistLabel.setTextColor(Color.rgb(170,190,225));
    fit(playlistLabel,7,10);
    plistCard.addView(playlistLabel);
    playlistList=new ListView(this);playlistList.setDivider(null);playlistList.setDividerHeight(8);
    playlistList.setOnItemClickListener((parent,view,pos,id)->{try{
      if(pos>=0&&pos<playlistRows.size())onPlaylistTap((Integer)playlistRows.get(pos)[1]);
    }catch(Throwable e){CrashLog.record(this,"点播放列表",e);}});
    plistCard.addView(playlistList,new LinearLayout.LayoutParams(-1,0,1));
    auth=new TextView(this);auth.setTextSize(10);fitWrap(auth,8,10,2);auth.setTextColor(Color.rgb(120,140,180));auth.setGravity(Gravity.CENTER);
    updateAuthText();plistCard.addView(auth);
    auth.setOnClickListener(v->{try{startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));}catch(Exception e){Toast.makeText(this,"打不开设置",0).show();}});
    diag=new TextView(this);diag.setTextSize(10);diag.setTextColor(Color.rgb(120,140,180));
    diag.setMaxLines(7);plistCard.addView(diag);
    String lc=CrashLog.last(this);
    if(lc.length()>0){TextView cv=new TextView(this);cv.setTextSize(10);cv.setTextColor(Color.rgb(255,120,120));
      cv.setPadding(0,6,0,0);cv.setMaxLines(3);
      cv.setText("⚠️ 上次崩溃记录:"+lc+"\n(截图发回可定位;点这里清除)");
      cv.setOnClickListener(v->{CrashLog.clear(this);cv.setText("崩溃记录已清除");});plistCard.addView(cv);}
    setContentView(frame);
    refreshPlaylistUi();
    if(!uiStarted){uiStarted=true;
      // v2.2:不再开机打包申请麦克风/通知/本地网络再立刻搜索(权限弹窗与搜索竞态,安卓17上会误报无法连接/搜不到)
      // targetSdk降回36:安卓17对target<=36经INTERNET隐式授予本地网络,不再被ACCESS_LOCAL_NETWORK拦截
      restoreCachedDev();updateDiag("未开始");search();handler.post(ticker);
      try{String fu=getSharedPreferences("dlna",MODE_PRIVATE).getString("folderUri",null);
        if(fu!=null)scanFolder(Uri.parse(fu),false);}catch(Throwable ignored){} // 上次选的文件夹自动恢复播放列表
    }else{ // 横竖屏旋转重建界面:恢复列表/封面/状态,不重复搜索与定时器
      lastCoverKey="";updateConnLabel();refreshPlaylistUi();
      if(FileService.active){updateCoverFromFile();}
      else if(!pickedNames.isEmpty()){
        songLabel.setText(pickedNames.get(Math.min(pickedIndex,pickedNames.size()-1)));
        previewCover(pickedIndex);}
    }
  }
  public void onConfigurationChanged(Configuration c){super.onConfigurationChanged(c);
    try{buildUi();}catch(Throwable e){CrashLog.record(this,"横竖屏切换",e);}}
  // 点放大镜弹出下拉菜单:显示搜索到的设备,点选切换;菜单底部可重新搜索
  void showDeviceMenu(View anchor){try{
    List<Dev> copy;synchronized(devs){copy=new ArrayList<>(devs);}
    copy.sort((a,b)->score(b)-score(a));
    if(copy.isEmpty()){note("还没搜到设备,正在搜索…搜到后再点放大镜切换");search();return;}
    PopupMenu menu=new PopupMenu(this,anchor);
    for(int i=0;i<copy.size();i++){Dev d=copy.get(i);
      menu.getMenu().add(0,i,i,(d==selected?"✓ ":"🎧 ")+d.name);}
    menu.getMenu().add(0,1000,1000,"🔍 重新搜索设备");
    menu.setOnMenuItemClickListener(item->{try{
      if(item.getItemId()==1000){search();return true;}
      Dev d=copy.get(item.getItemId());selected=d;saveCachedDev(d);updateConnLabel();
      boolean busy=CastService.casting||FileService.active;
      if(busy)note("已切换设备 "+d.name+"(正在播放,下次投放/直推生效)");
      Toast.makeText(this,"已选 "+d.name,0).show();return true;
    }catch(Throwable e){CrashLog.record(this,"下拉切换设备",e);return false;}});
    menu.show();
  }catch(Throwable e){CrashLog.record(this,"设备下拉菜单",e);search();}}
  void updateConnLabel(){if(connLabel!=null)connLabel.setText("🎧 当前连接:"+(selected!=null?selected.name:(searching?"搜索中…":"未连接")));}
  // 临时提示不再占用标题下那排:写诊断行+Toast,标题下只显示当前连接设备
  void note(String msg){try{if(diag!=null)diag.setText(msg);Toast.makeText(this,msg,0).show();}catch(Throwable ignored){}}
  void showHelp(){try{
    String txt="【搜不到耳机】\n耳机切 WiFi 模式(不是蓝牙),与手机同一 WiFi 同一路由器节点;关 VPN/代理;路由器关 AP/客户端隔离,允许 UPnP/多播。v2.2已绕开安卓17本地网络权限拦截,不用再开权限;若仍搜不到,点🔍重搜,app会自动连上次耳机。QQ音乐自带投放也搜不到=网络/耳机模式问题。\n\n"
    +"【播放列表】\n点顶部📂选中专辑/音乐文件夹,自动扫描里面(含子文件夹)的 DSD/FLAC/WAV/MP3 等,按专辑文件夹分组生成专辑列表,不用一首首选;点专辑名从该专辑第一首播,点任意一首直接直推,上一首/下一首按列表切换,播完自动下一首。竖屏上播放器下列表,横屏左播放器右列表;播放器顶部一排小按键:🔍搜索(点开下拉菜单显示搜到的设备,可切换不同设备,菜单里也可重新搜索)、📶无线投放(第一次投放第二次停止)、📂选文件夹、💿原文件直推、📄单选文件;封面完整显示不裁切;点歌蓝色高亮立即跳到所点歌曲。标题下方直接显示当前连接的是哪个设备,点该行或放大镜可切换。下次打开自动恢复上次文件夹。也可以点📄多选文件。封面栏底部两排小字显示原生格式/比特/赫兹/kbps 与推流速率/播放形式。\n\n"
    +"【授权】\n原文件直推:不用任何设置,选文件夹/文件→点💿直推,进度/切歌/音量直接用。捕获投放:每次系统必弹录屏授权(安卓强制,无法绕过),点「立即开始」;还要允许麦克风权限(音频捕获要求)。通知使用权是可选的,只为捕获时显示歌名/封面,不开不影响直推;侧载被拒时先尝试开启,再到应用信息右上角 ⋮「允许受限设置」。\n\n"
    +"【进度条】\n直推拖进度走 DLNA Seek(ABS_TIME 优先,被拒降级 REL_TIME),拖完会校验耳机实际位置;诊断行会显示错误码。捕获投放是直播流,本身不能拖,只能拖音乐 app 自己的进度(需可选授权)。\n\n"
    +"【DSD / 高码率】\nDSD卡顿(v2.3):播一会停住没声音不用再调音量,app大缓冲预缓冲伺服,断流自动Play唤醒/Seek当前位/降一档保响,诊断行写卡顿恢复次数。原文件直推绕开安卓 SRC,耳机自己解码。v2.3(DSD卡顿修复:大缓冲+预缓冲+单活流+断流自动恢复,不用调音量唤醒;v2.2搜不到耳机修复;v2.1 coach实测v2.0的DSD512无声后改):DSD按档尝试 裸流audio/x-dsd→裸流audio/dsd→原DSF/DFF容器→DoP WAV→DoP换MIME→PCM352.8/384→176.4/192→88.2/96→44.1/48kHz/24bit,前五档bit原样不降音质,PCM逐档降只为保响。每档快速判定:2.6秒耳机未拉流、3.6秒只探测未拉数据、5.5秒未确认出声(状态/位置/已伺服字节)、9秒位置未推进疑似无声,就自动降下一档,不再只看PLAYING假活;判定已响(PLAYING+位置推进+数据在流)才锁定,同采样率下一首直接用已验证方式起步。诊断行逐步写清每档结果。不做 512 抽取降 256/128,那会降音质。注意 DSD512 的 DoP 载波 1411.2kHz 超过耳机标称 PCM 768kHz;首次试裸流/DoP 先调低音量,若耳机误把流当 PCM 播会出噪声,立刻停止。DST 压缩的 DFF 不支持裸流/DoP。192k/24bit FLAC 等原文件直推原样送达。捕获投放上限 48kHz 无损 1536kbps。封面先取文件内嵌图(FLAC/DSD/WAV/MP3),没有再取同文件夹 cover.jpg/folder.jpg 等封面图,都没有才显示默认图。\n\n"
    +"【音量】\n投放/直推时手机实体音量键和滑条都控制耳机音量,手机本地静音;停止后恢复。\n\n"
    +"【断续】\n优先 5GHz 同一节点,耳机与手机离路由器近些;直推靠耳机自己拉文件缓冲,通常比捕获稳。";
    ScrollView sv=new ScrollView(this);TextView tv=new TextView(this);tv.setText(txt);tv.setTextSize(13);
    tv.setPadding(44,30,44,30);sv.addView(tv);
    new AlertDialog.Builder(this).setTitle("❓ 连接帮助").setView(sv)
      .setPositiveButton("知道了",null)
      .setNeutralButton("通知使用权(可选)",(d,w)->{try{startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));}catch(Exception ignored){}})
      .show();}catch(Throwable e){CrashLog.record(this,"帮助页",e);}}
  void setCoverBitmap(Bitmap bmp,String key){if(key.equals(lastCoverKey))return;lastCoverKey=key;
    if(bmp==null){coverView.setImageBitmap(null);coverPlaceholder.setVisibility(View.VISIBLE);
      bgView.setImageBitmap(null);return;}
    coverView.setImageBitmap(bmp);coverPlaceholder.setVisibility(View.GONE);
    try{Bitmap tiny=Bitmap.createScaledBitmap(bmp,24,24,true); // 缩小再放大=高斯模糊近似
      bgView.setImageBitmap(Bitmap.createScaledBitmap(tiny,240,240,true));}catch(Throwable ignored){}}
  void updateCoverFromFile(){byte[] cb=FileService.coverBytes;
    String key="file:"+FileService.coverIndex+":"+FileService.title+":"+(cb==null?0:cb.length);
    if(key.equals(lastCoverKey))return;
    if(cb==null||cb.length==0){setCoverBitmap(null,key);return;}
    try{BitmapFactory.Options o=new BitmapFactory.Options();o.inSampleSize=2;
      setCoverBitmap(BitmapFactory.decodeByteArray(cb,0,cb.length,o),key);}
    catch(Throwable e){setCoverBitmap(null,key);}}
  void pickFolder(){try{
    Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    startActivityForResult(i,201);
  }catch(Throwable e){CrashLog.record(this,"选文件夹",e);Toast.makeText(this,"打不开文件夹选择器",0).show();}}
  static final java.util.Set<String> AUDIO_EXT=new java.util.HashSet<>(java.util.Arrays.asList(
    "dsf","dff","flac","wav","wave","mp3","m4a","aac","ogg","opus","aif","aiff","ape","wma","alac","mqa"));
  String extOf(String n){int k=n==null?-1:n.lastIndexOf('.');return k<0?"":n.substring(k+1).toLowerCase(Locale.US);}
  boolean isCoverName(String n){String e=extOf(n);if(!(e.equals("jpg")||e.equals("jpeg")||e.equals("png")||e.equals("webp")))return false;
    String base=n.substring(0,n.lastIndexOf('.')).toLowerCase(Locale.US);
    return base.equals("cover")||base.equals("folder")||base.equals("front")||base.equals("album")
      ||base.equals("artwork")||base.equals("albumart")||base.contains("cover")||base.contains("folder");}
  // 递归扫描文件夹(SAF OpenDocumentTree):音乐文件生成播放列表,同目录cover/folder图记为该目录封面
  void scanFolder(final Uri treeUri,final boolean announce){
    if(announce){playlistLabel.setText("扫描中…");}
    new Thread(()->{try{
      java.util.List<String[]> rows=new java.util.ArrayList<>(); // uri,name,coverUri,path,album
      String rootId=DocumentsContract.getTreeDocumentId(treeUri);
      String rootAlbum=rootId;int slash=rootAlbum.lastIndexOf('/');
      if(slash>=0)rootAlbum=rootAlbum.substring(slash+1);
      int colon=rootAlbum.lastIndexOf(':');if(colon>=0)rootAlbum=rootAlbum.substring(colon+1);
      if(rootAlbum.isEmpty())rootAlbum="专辑";
      scanDir(treeUri,rootId,"",0,rows,rootAlbum);
      rows.sort((a,b)->a[3].compareToIgnoreCase(b[3]));
      runOnUiThread(()->{if(isFinishing())return;
        pickedUris.clear();pickedNames.clear();pickedCovers.clear();pickedAlbums.clear();
        for(String[] r:rows){pickedUris.add(r[0]);pickedNames.add(r[1]);pickedCovers.add(r[2]);pickedAlbums.add(r[4]);}
        pickedIndex=0;lastUiIndex=-1;optimisticIndex=pickedNames.isEmpty()?-1:0;optimisticPending=false;refreshPlaylistUi();
        if(pickedNames.isEmpty()){playlistLabel.setText("这个文件夹里没扫到音乐文件");
          note("没扫到音乐:确认选的是存歌的文件夹(DSD/FLAC/WAV/MP3等)");}
        else{playlistLabel.setText("已选文件夹,共 "+pickedNames.size()+" 首");
          songLabel.setText(pickedNames.get(0));previewCover(0);}
      });
    }catch(Throwable e){CrashLog.record(this,"扫描文件夹",e);
      runOnUiThread(()->{note("扫描文件夹失败:"+e);playlistLabel.setText("扫描失败,重新选文件夹试试");});}}).start();}
  void scanDir(Uri treeUri,String docId,String path,int depth,java.util.List<String[]> rows,String album)throws Exception{
    if(depth>8||rows.size()>=2000)return;
    Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,docId);
    java.util.List<String[]> dirs=new java.util.ArrayList<>(),audios=new java.util.ArrayList<>();
    String coverUri="";
    android.database.Cursor c=getContentResolver().query(children,
      new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE},
      null,null,null);
    if(c==null)return;
    try{while(c.moveToNext()){
      String id=c.getString(0),name=c.getString(1),mime=c.getString(2);
      if(id==null||name==null)continue;
      Uri docUri=DocumentsContract.buildDocumentUriUsingTree(treeUri,id);
      if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime))dirs.add(new String[]{id,name});
      else if(AUDIO_EXT.contains(extOf(name)))audios.add(new String[]{docUri.toString(),name});
      else if(coverUri.isEmpty()&&isCoverName(name))coverUri=docUri.toString();
    }}finally{c.close();}
    for(String[] a:audios){if(rows.size()>=2000)break;
      rows.add(new String[]{a[0],a[1],coverUri,path+"/"+a[1],album});}
    for(String[] d:dirs)scanDir(treeUri,d[0],path+"/"+d[1],depth+1,rows,d[1]);
  }
  void refreshPlaylistUi(){try{refreshPlaylistUi0();}catch(Throwable e){CrashLog.record(this,"刷新播放列表",e);}}
  void refreshPlaylistUi0(){if(playlistList==null||playlistTitle==null)return;
    playlistRows.clear();
    int cur=optimisticIndex>=0?optimisticIndex:(FileService.active?FileService.index:pickedIndex);
    if(!pickedNames.isEmpty())cur=Math.max(0,Math.min(cur,pickedNames.size()-1));
    java.util.Set<String> albumSet=new java.util.LinkedHashSet<>();
    for(String a:pickedAlbums)if(a!=null&&!a.isEmpty())albumSet.add(a);
    playlistTitle.setText(albumSet.isEmpty()?"🎵 播放列表"+(pickedNames.isEmpty()?"":" ("+pickedNames.size()+" 首)")
      :"🎵 专辑列表 ("+albumSet.size()+" 张专辑 · "+pickedNames.size()+" 首)");
    if(pickedNames.isEmpty())playlistRows.add(new Object[]{"点顶部📂选中专辑/音乐文件夹,这里显示全部歌曲\n也可以点📄单选/多选文件",0,true});
    String lastAlbum=null;
    for(int i=0;i<pickedNames.size();i++){
      String album=i<pickedAlbums.size()?pickedAlbums.get(i):"";
      if(album!=null&&!album.isEmpty()&&!album.equals(lastAlbum)){lastAlbum=album;
        int cnt=0;for(int k=i;k<pickedNames.size()&&album.equals(pickedAlbums.get(k));k++)cnt++;
        playlistRows.add(new Object[]{"📀 "+album+"  ("+cnt+" 首)",i,true});}
      playlistRows.add(new Object[]{(i==cur?"▶ ":"")+(i+1)+". "+pickedNames.get(i)+"  ["+extOf(pickedNames.get(i)).toUpperCase(Locale.US)+"]",i,false});}
    final int curF=cur;
    playlistList.setAdapter(new BaseAdapter(){
      public int getCount(){return playlistRows.size();}
      public Object getItem(int pos){return playlistRows.get(pos);}
      public long getItemId(int pos){return pos;}
      public View getView(int pos,View convert,ViewGroup parent){
        TextView row=convert instanceof TextView?(TextView)convert:new TextView(MainActivity.this);
        Object[] r=playlistRows.get(pos);boolean head=(Boolean)r[2];int idx=(Integer)r[1];
        row.setText((String)r[0]);row.setSingleLine(false);row.setMaxLines(2);
        row.setTextSize(head?13:12);row.setIncludeFontPadding(false);
        row.setTypeface(null,head?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL);
        row.setTextColor(head?Color.rgb(255,205,120):(idx==curF&&!pickedNames.isEmpty()?Color.WHITE:Color.rgb(195,208,235)));
        row.setPadding(16,head?14:12,16,head?10:12);
        row.setBackground(round(!head&&idx==curF&&!pickedNames.isEmpty()?Color.rgb(52,110,235):Color.argb(45,255,255,255),24));
        return row;}});
    // 当前曲滚到可见
    for(int pos=0;pos<playlistRows.size();pos++)
      if(!(Boolean)playlistRows.get(pos)[2]&&(Integer)playlistRows.get(pos)[1]==cur){playlistList.setSelection(pos);break;}
  }
  void onPlaylistTap(int idx){if(idx<0||idx>=pickedNames.size())return;pickedIndex=idx;optimisticIndex=idx;optimisticPending=true;optimisticAt=System.currentTimeMillis();lastUiIndex=idx;refreshPlaylistUi(); // v1.3第一次点击立即更新蓝色高亮,不等耳机回状态
    songLabel.setText(pickedNames.get(idx));previewCover(idx);
    if(selected==null){Toast.makeText(this,"已选第"+(idx+1)+"首,等耳机搜到后点💿直推",0).show();search();return;}
    startFileCastAt(idx);}
  // 未直推时预览封面:同文件夹cover图优先,其次内嵌图
  void previewCover(final int idx){if(idx<0||idx>=pickedUris.size())return;
    new Thread(()->{Bitmap bmp=null;
      try{previewNativeInfo=FileService.nativeInfoFor(this,Uri.parse(pickedUris.get(idx)),pickedNames.get(idx),-1,0);}catch(Throwable ignored){}
      try{String cu=idx<pickedCovers.size()?pickedCovers.get(idx):"";
        if(cu!=null&&!cu.isEmpty()){InputStream in=getContentResolver().openInputStream(Uri.parse(cu));
          if(in!=null){BitmapFactory.Options op=new BitmapFactory.Options();op.inSampleSize=2;
            bmp=BitmapFactory.decodeStream(in,null,op);in.close();}}
        if(bmp==null){MediaMetadataRetriever m=new MediaMetadataRetriever();
          try{m.setDataSource(this,Uri.parse(pickedUris.get(idx)));
            byte[] pic=m.getEmbeddedPicture();
            if(pic!=null&&pic.length>0)bmp=BitmapFactory.decodeByteArray(pic,0,pic.length);
          }catch(Throwable ignored){}finally{try{m.release();}catch(Exception ignored){}}}
      }catch(Throwable ignored){}
      final Bitmap fb=bmp;
      runOnUiThread(()->{if(!FileService.active)setCoverBitmap(fb,"preview:"+idx+":"+pickedNames.get(idx)+":"+(fb==null?0:fb.getWidth()));});
    }).start();}
  void pickFiles(){try{
    Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);
    i.setType("*/*");i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    startActivityForResult(i,200);
  }catch(Throwable e){CrashLog.record(this,"选文件",e);Toast.makeText(this,"打不开文件选择器",0).show();}}
  void startFileCast(){startFileCastAt(pickedIndex);}
  void startFileCastAt(int startIdx){if(selected==null){Toast.makeText(this,"还没找到耳机，先点搜索",0).show();search();return;}
    if(pickedUris.isEmpty()){Toast.makeText(this,"先点顶部📂选整个音乐文件夹",0).show();pickFolder();return;}
    pickedIndex=Math.max(0,Math.min(startIdx,pickedUris.size()-1));
    if(CastService.casting)startService(new Intent(this,CastService.class).setAction("STOP"));
    Intent i=new Intent(this,FileService.class).setAction("START");
    i.putExtra("ctrl",selected.ctrl);i.putExtra("rc",selected.rc);i.putExtra("cm",selected.cm);i.putExtra("name",selected.name);
    i.putExtra("vol",volume.getProgress());i.putExtra("startIndex",pickedIndex);
    i.putStringArrayListExtra("uris",pickedUris);i.putStringArrayListExtra("covers",pickedCovers);
    if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);
    optimisticIndex=pickedIndex;optimisticPending=true;optimisticAt=System.currentTimeMillis();lastUiIndex=pickedIndex;refreshPlaylistUi();
    }
  String nameOf(Uri u){try{android.database.Cursor c=getContentResolver().query(u,null,null,null,null);
    if(c!=null){int k=c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
    if(c.moveToFirst()&&k>=0){String n=c.getString(k);c.close();if(n!=null)return n;}c.close();}}catch(Exception ignored){}
    String pth=u.getLastPathSegment();return pth==null?u.toString():pth;}
  void skipTrack(int dir){try{
    // v1.0修上下首点不了:直推中发NEXT/PREV并立即给反馈;未直推先在列表里切选中曲目(不再无反应)
    if(FileService.active){
      if(FileService.count<=1){Toast.makeText(this,"列表只有1首,先选文件夹生成播放列表",0).show();return;}
      int base=optimisticPending&&optimisticIndex>=0?optimisticIndex:FileService.index;
      optimisticIndex=(base+dir+FileService.count)%FileService.count;
      optimisticPending=true;optimisticAt=System.currentTimeMillis();
      pickedIndex=optimisticIndex;lastUiIndex=optimisticIndex;refreshPlaylistUi();
      if(optimisticIndex<pickedNames.size()){songLabel.setText(pickedNames.get(optimisticIndex));previewCover(optimisticIndex);}
      startService(new Intent(this,FileService.class).setAction(dir>0?"NEXT":"PREV"));
      return;}
    if(!pickedUris.isEmpty()){
      if(pickedUris.size()<=1){Toast.makeText(this,"列表只有1首,先选文件夹生成播放列表",0).show();return;}
      pickedIndex=(pickedIndex+dir+pickedUris.size())%pickedUris.size();
      optimisticIndex=pickedIndex;optimisticPending=true;optimisticAt=System.currentTimeMillis();lastUiIndex=pickedIndex;refreshPlaylistUi();
      songLabel.setText(pickedNames.get(pickedIndex));previewCover(pickedIndex);
      if(selected!=null)startFileCastAt(pickedIndex);
      return;}
    android.media.session.MediaController mc=controller();
    if(mc!=null){if(dir>0)mc.getTransportControls().skipToNext();else mc.getTransportControls().skipToPrevious();return;}
    Toast.makeText(this,"先选文件夹生成播放列表,再切歌",0).show();pickFolder();
  }catch(Throwable e){CrashLog.record(this,"切歌",e);Toast.makeText(this,"切歌失败已记录:"+e,0).show();}}
  void togglePlay(){try{togglePlay0();}catch(Throwable e){CrashLog.record(this,"播放暂停",e);Toast.makeText(this,"操作失败已记录",0).show();}}void togglePlay0(){
    if(FileService.active){if(FileService.pausedState){startService(new Intent(this,FileService.class).setAction("RESUME"));playBtn.setText("⏸");}
      else{startService(new Intent(this,FileService.class).setAction("PAUSE"));playBtn.setText("▶");}return;}
    android.media.session.MediaController mc=controller();
    boolean playing=mc!=null&&mc.getPlaybackState()!=null&&mc.getPlaybackState().getState()==PlaybackState.STATE_PLAYING;
    if(mc==null)playing=CastService.casting&&!CastService.pausedState;
    if(playing){if(mc!=null)mc.getTransportControls().pause();
      if(CastService.casting)startService(new Intent(this,CastService.class).setAction("PAUSE"));
      playBtn.setText("▶");}
    else{if(mc!=null)mc.getTransportControls().play();
      if(CastService.casting)startService(new Intent(this,CastService.class).setAction("RESUME"));
      if(mc==null&&!CastService.casting)Toast.makeText(this,"先在音乐app播放，或先投放",0).show();
      playBtn.setText("⏸");}}
  protected void onResume(){super.onResume();updateAuthText();}
  // DLNA键开关:第一次按投放,第二次按停止(捕获投放或原文件直推进行中都停),不再分两个键
  void toggleCast(){try{
    if(CastService.casting||FileService.active){
      startService(new Intent(this,CastService.class).setAction("STOP"));
      startService(new Intent(this,FileService.class).setAction("STOP"));
      optimisticPending=false;optimisticIndex=pickedIndex;refreshPlaylistUi();
      castUiActive=false;updateCastBtn();
      note("已停止投放/直推，手机音量已恢复");
    }else startCast();
  }catch(Throwable e){CrashLog.record(this,"DLNA投放开关",e);}}
  void startCast(){try{startCast0();}catch(Throwable e){CrashLog.record(this,"开始投放",e);note("投放启动失败已记录："+e);}}void startCast0(){if(selected==null){Toast.makeText(this,"还没找到耳机，先点搜索",0).show();search();return;}
    if(!hasPerm("android.permission.RECORD_AUDIO")){note("需先允许「麦克风」权限（音频捕获要求），已弹出申请…");
      try{requestPermissions(new String[]{"android.permission.RECORD_AUDIO"},3);}catch(Throwable ignored){}return;}
    if(CastService.casting)startService(new Intent(this,CastService.class).setAction("STOP")); // 旧授权作废
    if(FileService.active)startService(new Intent(this,FileService.class).setAction("STOP"));
    MediaProjectionManager m=(MediaProjectionManager)getSystemService(MEDIA_PROJECTION_SERVICE);
    startActivityForResult(m.createScreenCaptureIntent(),100);} // 安卓14+每次投放必须重新授权,token单次使用不可复用
  void sendVolume(int v){try{startService(new Intent(this,FileService.active?FileService.class:CastService.class).setAction("VOLUME").putExtra("vol",v));}catch(Throwable e){CrashLog.record(this,"音量",e);}}
  void seekTo(int permille){try{seekTo0(permille);}catch(Throwable e){CrashLog.record(this,"拖动进度",e);}}void seekTo0(int permille){
    // v12:原文件直推直接DLNA Seek,不依赖通知使用权;捕获模式有音乐app会话才拖,没有就说清
    if(FileService.active){startService(new Intent(this,FileService.class).setAction("SEEK").putExtra("permille",permille));
      if(FileService.durMs>0)timeLabel.setText(fmt(FileService.durMs*permille/1000)+" / "+fmt(FileService.durMs));return;}
    android.media.session.MediaController mc=controller();
    if(mc!=null&&mc.getMetadata()!=null){progress.setEnabled(true);long dur=mc.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION);
      if(dur>0){mc.getTransportControls().seekTo(dur*permille/1000);return;}}
    Toast.makeText(this,CastService.casting?"捕获投放是直播流不能拖进度；原文件直推可直接拖":"先选文件直推，进度可直接拖，不用授权",1).show();}
  android.media.session.MediaController controller(){try{
    String enabled=Settings.Secure.getString(getContentResolver(),"enabled_notification_listeners");
    if(enabled==null||!enabled.contains(getPackageName()))return null;
    MediaSessionManager msm=(MediaSessionManager)getSystemService(MEDIA_SESSION_SERVICE);
    List<android.media.session.MediaController> list=msm.getActiveSessions(new ComponentName(this,NotifListener.class));
    android.media.session.MediaController best=null;
    for(android.media.session.MediaController c:list){if(c.getMetadata()!=null&&c.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION)>0){
      if(c.getPlaybackState()!=null&&c.getPlaybackState().getState()==PlaybackState.STATE_PLAYING)return c;best=c;}}
    return best;}catch(Throwable e){return null;}}
  Runnable ticker=new Runnable(){public void run(){try{tick();}catch(Throwable e){CrashLog.record(MainActivity.this,"界面刷新",e);}handler.postDelayed(this,1000);}};
  void tick(){updateAuthText();updateConnLabel();
    boolean ca=CastService.casting||FileService.active;
    if(ca!=castUiActive){castUiActive=ca;updateCastBtn();}
    if(nativeInfoLabel!=null){
      if(FileService.active){nativeInfoLabel.setText(FileService.nativeInfo);
        streamInfoLabel.setText(FileService.streamInfo);}
      else if(CastService.casting){nativeInfoLabel.setText("原生 — · 捕获系统混音");
        streamInfoLabel.setText("推流 "+CastService.streamDiag+" · 捕获播放");}
      else if(!pickedNames.isEmpty()){nativeInfoLabel.setText(previewNativeInfo.isEmpty()?"原生 —":previewNativeInfo);
        streamInfoLabel.setText("推流 — · 未开始(DSD优先裸流原生解码/其他原文件直推)");}}
    if(FileService.active){updateCoverFromFile();rateLabel.setText(FileService.diag);
      if(optimisticPending&&FileService.index==optimisticIndex){optimisticPending=false;lastUiIndex=FileService.index;pickedIndex=FileService.index;refreshPlaylistUi();}
      else if(optimisticPending&&System.currentTimeMillis()-optimisticAt>8000){optimisticPending=false;optimisticIndex=FileService.index;lastUiIndex=FileService.index;pickedIndex=FileService.index;refreshPlaylistUi();}
      else if(!optimisticPending&&FileService.index!=lastUiIndex){lastUiIndex=FileService.index;pickedIndex=FileService.index;optimisticIndex=FileService.index;refreshPlaylistUi();}}
    if(FileService.active){progress.setEnabled(true);songLabel.setText((FileService.metaTitle!=null&&!FileService.metaTitle.isEmpty()?FileService.metaTitle:FileService.title)+(FileService.metaArtist!=null&&!FileService.metaArtist.isEmpty()?" - "+FileService.metaArtist:"")+" ("+(FileService.index+1)+"/"+FileService.count+")");
      long dur=FileService.durMs,pos=FileService.posMs;
      if(dur>0&&!userSeeking)progress.setProgress((int)(1000*Math.min(pos,dur)/dur));
      timeLabel.setText(fmt(pos)+" / "+(dur>0?fmt(dur):"--:--"));
      playBtn.setText(FileService.pausedState?"▶":"⏸");
      if(!touchingVolume&&volume.getProgress()!=FileService.uiVol)volume.setProgress(FileService.uiVol);
      diag.setText(FileService.muteState+" 耳机音量"+FileService.uiVol+"\n"+FileService.diag);return;}if(CastService.casting&&!touchingVolume&&volume.getProgress()!=CastService.uiVol)volume.setProgress(CastService.uiVol);
    if(CastService.casting&&CastService.muteState.length()>0)diag.setText(CastService.muteState+" 耳机音量"+CastService.uiVol+"\n"+CastService.streamDiag);
    android.media.session.MediaController mc=controller();
    if(mc!=null&&mc.getMetadata()!=null){long dur=mc.getMetadata().getLong(MediaMetadata.METADATA_KEY_DURATION);
      long pos=0;PlaybackState ps=mc.getPlaybackState();
      if(ps!=null){pos=ps.getPosition();if(ps.getState()==PlaybackState.STATE_PLAYING)pos+=(SystemClock.elapsedRealtime()-ps.getLastPositionUpdateTime())*(long)ps.getPlaybackSpeed();}
      if(dur>0&&!userSeeking)progress.setProgress((int)(1000*Math.min(pos,dur)/dur));
      String title=mc.getMetadata().getString(MediaMetadata.METADATA_KEY_TITLE);
      String artist=mc.getMetadata().getString(MediaMetadata.METADATA_KEY_ARTIST);
      if(CastService.casting||pickedUris.isEmpty())songLabel.setText("🎵 "+(title==null?"未知歌曲":title)+(artist==null?"":" - "+artist));
      if(!FileService.active&&CastService.casting){Bitmap art=null;try{art=mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if(art==null)art=mc.getMetadata().getBitmap(MediaMetadata.METADATA_KEY_ART);}catch(Throwable ignored){}
        setCoverBitmap(art,"session:"+(title==null?"":title)+":"+(art==null?0:art.getWidth()));}
      timeLabel.setText(fmt(pos)+" / "+fmt(dur));
      boolean playing=ps!=null&&ps.getState()==PlaybackState.STATE_PLAYING;
      playBtn.setText(playing?"⏸":"▶");}
    else if(CastService.casting){long el=System.currentTimeMillis()-CastService.castStart;
      progress.setEnabled(false);
      timeLabel.setText("捕获投放中 "+fmt(el)+"（直播流，进度不可拖；直推可拖）");if(!userSeeking)progress.setProgress(0);
      playBtn.setText(CastService.pausedState?"▶":"⏸");}
  }
  String fmt(long ms){long s=ms/1000;return String.format("%d:%02d",s/60,s%60);}
  boolean notifAuthorized(){try{String e=Settings.Secure.getString(getContentResolver(),"enabled_notification_listeners");return e!=null&&e.contains(getPackageName());}catch(Exception ex){return false;}}
  void updateAuthText(){if(auth==null)return;auth.setText(notifAuthorized()?"✅ 捕获歌名显示已开":"可选:捕获显示歌名 ›");}
  // AirPlay式：投放时实体音量键拦截转发耳机，不改变手机本地音量
  public boolean onKeyDown(int keyCode,KeyEvent e){try{return onKeyDown0(keyCode,e);}catch(Throwable ex){CrashLog.record(this,"音量键",ex);return super.onKeyDown(keyCode,e);}}boolean onKeyDown0(int keyCode,KeyEvent e){
    if((CastService.casting||FileService.active)&&(keyCode==KeyEvent.KEYCODE_VOLUME_UP||keyCode==KeyEvent.KEYCODE_VOLUME_DOWN||keyCode==KeyEvent.KEYCODE_VOLUME_MUTE)){
      int v=volume.getProgress();
      if(keyCode==KeyEvent.KEYCODE_VOLUME_UP)v=Math.min(100,v+5);
      else if(keyCode==KeyEvent.KEYCODE_VOLUME_DOWN)v=Math.max(0,v-5);
      else v=0;
      volume.setProgress(v);CastService.uiVol=v;sendVolume(v);
      Toast.makeText(this,"耳机音量 "+v,0).show();
      return true;}
    return super.onKeyDown(keyCode,e);}
  protected void onDestroy(){handler.removeCallbacks(ticker);super.onDestroy();}
  // v2.2:优先wlan私网地址,避开VPN/移动数据(旧版取第一个IPv4,选错接口SSDP就发不出去)
  java.util.List<InetAddress> lanAddrs(){java.util.List<InetAddress> out=new ArrayList<>();java.util.List<InetAddress> other=new ArrayList<>();
    try{for(Enumeration<NetworkInterface> e=NetworkInterface.getNetworkInterfaces();e.hasMoreElements();){NetworkInterface n=e.nextElement();
      if(!n.isUp()||n.isLoopback())continue;String nm=n.getName().toLowerCase();
      if(nm.startsWith("tun")||nm.startsWith("ppp")||nm.startsWith("rmnet")||nm.startsWith("ccmni")||nm.startsWith("dummy"))continue;
      for(Enumeration<InetAddress> a=n.getInetAddresses();a.hasMoreElements();){InetAddress x=a.nextElement();
        if(!(x instanceof Inet4Address)||x.isLoopbackAddress())continue;String ip=x.getHostAddress();
        boolean priv=ip.startsWith("192.168.")||ip.startsWith("10.")||ip.matches("172\\.(1[6-9]|2[0-9]|3[01])\\..*");
        if(priv&&(nm.startsWith("wlan")||nm.startsWith("eth")||nm.startsWith("ap")))out.add(x);
        else if(priv)other.add(x);}}}catch(Exception ignored){}
    out.addAll(other);return out;}
  String localIp(){java.util.List<InetAddress> l=lanAddrs();return l.isEmpty()?"未知":l.get(0).getHostAddress();}
  String wifiInfo(){try{WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);WifiInfo wi=wm.getConnectionInfo();if(wi==null||wi.getNetworkId()==-1)return "未连 WiFi";return "WiFi "+wi.getSSID();}catch(Exception e){return "WiFi 信息读取失败";}}
  void updateDiag(String phase){runOnUiThread(()->diag.setText("诊断："+wifiInfo()+" 本机IP："+localIp()+" "+phase+" 响应："+respCount+" 设备："+devs.size()));}
  boolean hasPerm(String perm){return Build.VERSION.SDK_INT<23||checkSelfPermission(perm)==android.content.pm.PackageManager.PERMISSION_GRANTED;}
  // 只有target>=37才需要ACCESS_LOCAL_NETWORK;v2.2 target36走隐式授予,绝不因该权限拦搜索
  boolean needLocalPerm(){try{return Build.VERSION.SDK_INT>=37&&getApplicationInfo().targetSdkVersion>=37;}catch(Throwable e){return false;}}
  public void onRequestPermissionsResult(int r,String[] perms,int[] res){super.onRequestPermissionsResult(r,perms,res);
    if(r==2){if(!needLocalPerm()||hasPerm("android.permission.ACCESS_LOCAL_NETWORK"))search();
      else note("⚠️ 未授权「本地网络」搜不到耳机:设置→应用→DLNA Music Player→权限→本地网络/附近设备 打开后点🔍重搜");}}
  // v2.2:缓存上次设备,开机先恢复+单播探测描述地址,SSDP多播被路由器拦时也能连上HE6
  void saveCachedDev(Dev d){try{if(d==null||d.loc==null)return;getSharedPreferences("dlna",MODE_PRIVATE).edit()
    .putString("devName",d.name).putString("devLoc",d.loc).putString("devCtrl",d.ctrl)
    .putString("devRc",d.rc).putString("devCm",d.cm).apply();}catch(Throwable ignored){}}
  void restoreCachedDev(){try{android.content.SharedPreferences p=getSharedPreferences("dlna",MODE_PRIVATE);
    String loc=p.getString("devLoc",null);if(loc==null)return;Dev d=new Dev();
    d.name=p.getString("devName","HE6");d.loc=loc;d.ctrl=p.getString("devCtrl",null);
    d.rc=p.getString("devRc",null);d.cm=p.getString("devCm",null);d.host=new URL(loc).getHost();
    if(d.ctrl!=null){selected=d;synchronized(devs){if(devs.isEmpty())devs.add(d);}updateConnLabel();}
    new Thread(()->{Dev f=describe(loc);if(f!=null){addDev(f);pick();updateDiag("已连上次设备");}}).start();
  }catch(Throwable ignored){}}
  void addDev(Dev dev){synchronized(devs){for(int i=0;i<devs.size();i++){Dev o=devs.get(i);
    if((dev.loc!=null&&dev.loc.equals(o.loc))||(dev.ctrl!=null&&dev.ctrl.equals(o.ctrl))){devs.set(i,dev);return;}}devs.add(dev);}}
  void search(){if(searching)return;
    if(needLocalPerm()&&!hasPerm("android.permission.ACCESS_LOCAL_NETWORK")){
      note("安卓17需先允许「本地网络」权限才能搜耳机，已弹出申请…");
      try{requestPermissions(new String[]{"android.permission.ACCESS_LOCAL_NETWORK"},2);}catch(Throwable ignored){}return;}
    searching=true;respCount=0;locCount=0;updateConnLabel();updateDiag("搜索中"); // v2.2不清空已有设备,搜不到也不丢上次连接
    new Thread(()->{java.util.List<MulticastSocket> socks=new ArrayList<>();try{
      WifiManager wm=(WifiManager)getApplicationContext().getSystemService(WIFI_SERVICE);
      lock=wm.createMulticastLock("he6dlna");lock.setReferenceCounted(false);lock.acquire();
      Set<String> seen=Collections.synchronizedSet(new HashSet<String>());
      String[] sts={"urn:schemas-upnp-org:device:MediaRenderer:1","urn:schemas-upnp-org:service:AVTransport:1","ssdp:all","upnp:rootdevice"};
      java.util.List<InetAddress> addrs=lanAddrs();if(addrs.isEmpty())addrs.add(null);
      for(InetAddress a:addrs){try{MulticastSocket s=new MulticastSocket();s.setReuseAddress(true);
        s.setBroadcast(true);s.setTimeToLive(4);s.setSoTimeout(500);
        if(a!=null)try{s.setInterface(a);}catch(Exception ignored){}socks.add(s);}catch(Exception ignored){}}
      if(socks.isEmpty()){MulticastSocket s=new MulticastSocket();s.setBroadcast(true);s.setSoTimeout(500);socks.add(s);}
      InetAddress group=InetAddress.getByName("239.255.255.250");
      long end=System.currentTimeMillis()+12000;int round=0;
      // 每个接口一个接收线程,任一接口收到响应都算
      for(MulticastSocket s:socks){new Thread(()->{while(System.currentTimeMillis()<end&&searching){
        byte[] buf=new byte[8192];DatagramPacket p=new DatagramPacket(buf,buf.length);
        try{s.receive(p);}catch(SocketTimeoutException e){continue;}catch(Exception e){break;}
        respCount++;String r=new String(p.getData(),0,p.getLength(),java.nio.charset.StandardCharsets.UTF_8);
        String loc=null;for(String line:r.split("\r\n"))if(line.toLowerCase().startsWith("location:"))loc=line.substring(9).trim();
        if(loc!=null&&seen.add(loc)){locCount++;final String floc=loc;
          new Thread(()->{Dev dev=describe(floc);if(dev!=null){addDev(dev);pick();}updateDiag("搜索中");}).start();}
        updateDiag("搜索中");}}).start();}
      while(System.currentTimeMillis()<end){
        for(String st:sts){String m="M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "+st+"\r\nUSER-AGENT: Android/UPnP/1.1 HE6DLNA/22\r\n\r\n";byte[] d=m.getBytes("UTF-8");
          for(MulticastSocket s:socks){try{s.send(new DatagramPacket(d,d.length,group,1900));}catch(Exception ignored){}
            try{InetAddress ia=s.getInterface();if(ia!=null){String lip=ia.getHostAddress();
              String bc=lip.substring(0,lip.lastIndexOf('.')+1)+"255";
              s.send(new DatagramPacket(d,d.length,InetAddress.getByName(bc),1900));}}catch(Exception ignored){}}}
        round++;updateDiag("搜索第"+round+"轮");
        // 已搜到HE6就提前结束,不用等满12秒
        boolean foundHe6=false;synchronized(devs){for(Dev dv:devs)if(score(dv)>0)foundHe6=true;}
        if(foundHe6&&round>=2)break;
        Thread.sleep(2000);}
      Thread.sleep(600);pick();searching=false;
      runOnUiThread(()->{updateConnLabel();if(selected==null)note("没找到耳机：确认同WiFi、耳机WiFi模式，再点搜索");});
      updateDiag("搜索完成");
    }catch(Exception e){searching=false;runOnUiThread(()->{updateConnLabel();note("搜索出错："+e);});}
    finally{searching=false;for(MulticastSocket s:socks)try{s.close();}catch(Exception ignored){}
      runOnUiThread(()->updateConnLabel());try{if(lock!=null&&lock.isHeld())lock.release();}catch(Exception ignored){}}}).start();
  }
  void pick(){List<Dev> copy;synchronized(devs){copy=new ArrayList<>(devs);}copy.sort((a,b)->score(b)-score(a));
    if(!copy.isEmpty()){selected=copy.get(0);saveCachedDev(selected);runOnUiThread(()->updateConnLabel());}}
  int score(Dev d){String n=(d.name+" "+(d.raw==null?"":d.raw)).toUpperCase();return(n.contains("HE6")||n.contains("HIFIMAN"))?10:0;}
  Dev describe(String loc){try{
    HttpURLConnection c=(HttpURLConnection)new URL(loc).openConnection();c.setConnectTimeout(2500);c.setReadTimeout(2500);c.setRequestProperty("User-Agent","HE6DLNA/22");
    if(c.getResponseCode()>=400)return null;
    InputStream in=c.getInputStream();ByteArrayOutputStream bos=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=in.read(buf))>0)bos.write(buf,0,n);in.close();
    String xml=bos.toString("UTF-8");if(!xml.contains("AVTransport"))return null;
    Dev d=new Dev();d.loc=loc;d.host=new URL(loc).getHost();d.raw=xml;
    d.name=tag(xml,"friendlyName");if(d.name==null||d.name.isEmpty())d.name=d.host;
    String base=tag(xml,"URLBase");if(base==null||base.isEmpty())base=loc;
    for(String part:xml.split("<service>")){
      if(part.contains("AVTransport")&&d.ctrl==null){String cu=tag(part,"controlURL");if(cu!=null)d.ctrl=cu.startsWith("http")?cu:new URL(new URL(base),cu).toString();}
      if(part.contains("RenderingControl")&&d.rc==null){String cu=tag(part,"controlURL");if(cu!=null)d.rc=cu.startsWith("http")?cu:new URL(new URL(base),cu).toString();}
      if(part.contains("ConnectionManager")&&d.cm==null){String cu=tag(part,"controlURL");if(cu!=null)d.cm=cu.startsWith("http")?cu:new URL(new URL(base),cu).toString();}}
    return d.ctrl==null?null:d;
  }catch(Throwable e){return null;}}
  String tag(String x,String t){java.util.regex.Matcher m=java.util.regex.Pattern.compile("<(?:[a-zA-Z0-9]+:)?"+t+"[^>]*>(.*?)</(?:[a-zA-Z0-9]+:)?"+t+">",java.util.regex.Pattern.DOTALL).matcher(x);return m.find()?m.group(1).trim():null;}
  protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);try{onActivityResult0(req,res,data);}catch(Throwable e){CrashLog.record(this,"投放授权回调",e);note("投放启动失败已记录："+e);}}void onActivityResult0(int req,int res,Intent data){
    if(req==201){if(res==RESULT_OK&&data!=null&&data.getData()!=null){Uri tree=data.getData();
        try{getContentResolver().takePersistableUriPermission(tree,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
        try{getSharedPreferences("dlna",MODE_PRIVATE).edit().putString("folderUri",tree.toString()).apply();}catch(Exception ignored){}
        scanFolder(tree,true);
      }else note("已取消选文件夹");return;}
    if(req==200){if(res==RESULT_OK&&data!=null){pickedUris.clear();pickedNames.clear();pickedCovers.clear();pickedAlbums.clear();
        java.util.List<Uri> list=new java.util.ArrayList<>();
        if(data.getClipData()!=null){for(int k=0;k<data.getClipData().getItemCount();k++)list.add(data.getClipData().getItemAt(k).getUri());}
        else if(data.getData()!=null)list.add(data.getData());
        for(Uri u:list){try{getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
          pickedUris.add(u.toString());pickedNames.add(nameOf(u));pickedCovers.add("");pickedAlbums.add("");}
        pickedIndex=0;lastUiIndex=-1;optimisticIndex=pickedNames.isEmpty()?-1:0;optimisticPending=false;refreshPlaylistUi();
        playlistLabel.setText("已选 "+pickedNames.size()+" 首");
        if(!pickedNames.isEmpty()){songLabel.setText(pickedNames.get(0));previewCover(0);}
      }else note("已取消选文件");return;}
    if(req==100&&res==RESULT_OK&&selected!=null){
      Intent i=new Intent(this,CastService.class).setAction("START");
      i.putExtra("code",res);i.putExtra("data",data);i.putExtra("ctrl",selected.ctrl);i.putExtra("rc",selected.rc);i.putExtra("name",selected.name);i.putExtra("vol",volume.getProgress());
      if(Build.VERSION.SDK_INT>=26)startForegroundService(i);else startService(i);
      note("投放中："+selected.name+"（手机本地静音，实体音量键直接控制耳机）");
    }else note("已取消授权，未投放");
  }
}
