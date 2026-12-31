package com.coach.he6dlna;
// v1.9 裸DSD流:剥掉DSF/DFF容器,只伺服DSD数据本身,声道逐字节交织(L,R,L,R...),
// 统一MSB-first(DSF数据是LSB-first,逐字节位反转;DFF本就是MSB-first)。
// bit原样不动、不抽取、不转码:DSD512文件推的就是DSD512裸流,256/128同理按原生率。
// 不做512->256/128抽取降级:抽掉bit会把超声噪声混叠进音频带、降音质,违背音质不能降;
// 裸流失败的下一档是DoP原生打包(bit同样原样),PCM只做最后兜底。
public final class RawDsd{
  private static final byte[] REVERSED=new byte[256];
  static{for(int i=0;i<256;i++)REVERSED[i]=(byte)(Integer.reverse(i)>>>24);}
  private RawDsd(){}
  // v2.1降级链(coach实测v2.0 DSD512无声后加长):前五档bit原样不降音质,
  // 4裸流audio/x-dsd -> 5裸流audio/dsd(无DIDL原生率属性) -> 6原DSF/DFF容器
  // -> 3 DoP WAV(audio/wav) -> 7 DoP WAV(audio/x-wav+朴素protocolInfo)
  // -> 2 PCM352.8/384 -> 8 PCM176.4/192 -> 9 PCM88.2/96 -> 10 PCM44.1/48(最后保响)
  // PCM逐档降采样率是因为渲染器DLNA路径上限常低于DAC标称,352k不认不等于176k不认。
  public static final int[] LADDER={4,5,6,3,7,2,8,9,10};
  public static int nextMode(int mode){
    for(int i=0;i<LADDER.length-1;i++)if(LADDER[i]==mode)return LADDER[i+1];
    if(mode==0)return 1;
    if(mode==1)return 2;
    return -1;
  }
  public static boolean isLadderMode(int mode){
    for(int m:LADDER)if(m==mode)return true;return false;}
  // PCM档位抽取比:2=最高档(352.8/384k),8/9/10逐档翻倍抽取到176.4/192、88.2/96、44.1/48k
  public static int pcmRatio(int baseRatio,int mode){
    if(mode==8)return baseRatio*2;
    if(mode==9)return baseRatio*4;
    if(mode==10)return baseRatio*8;
    return baseRatio;
  }
  public static long rawSize(long sampleCountPerChannel,int channels){
    if(sampleCountPerChannel<=0||channels<=0)return -1;
    return (sampleCountPerChannel/8)*channels;
  }
  // chanBytes[c]=该声道从frameStart帧起的连续DSD字节(每帧每声道1字节);
  // validBytesPerChannel=每声道有效字节数,超出(文件尾)填DSD静音图样0x69(MSB序)防爆音。
  public static byte[] interleave(byte[][] chanBytes,boolean dsf,long frameStart,int frames,long validBytesPerChannel){
    int channels=chanBytes.length;
    byte[] out=new byte[frames*channels];int op=0;
    for(int f=0;f<frames;f++){
      for(int c=0;c<channels;c++){
        long abs=frameStart+f;
        byte b;
        if(abs>=validBytesPerChannel||f>=chanBytes[c].length)b=(byte)0x69;
        else{b=chanBytes[c][f];if(dsf)b=REVERSED[b&0xFF];}
        out[op++]=b;
      }
    }
    return out;
  }
}
