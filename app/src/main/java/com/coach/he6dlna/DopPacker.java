package com.coach.he6dlna;
// v1.8 DoP(DSD over PCM)打包:每帧每声道16个DSD bit装进24bit PCM样本低16位,
// 高8位marker逐帧交替0x05/0xFA;载波=DSD采样率/16(DSD64:176.4k,DSD128:352.8k,
// DSD256:705.6k,DSD512:1411.2k)。耳机认marker即按原生DSD解码,不转PCM。
// DSF数据LSB-first,打包前逐字节位反转;DFF为MSB-first,直接打包。
// WAV为小端:样本字节序=[后8bit,先8bit,marker]。
public final class DopPacker{
  private static final byte[] REVERSED=new byte[256];
  static{for(int i=0;i<256;i++)REVERSED[i]=(byte)(Integer.reverse(i)>>>24);}
  private DopPacker(){}
  // chanBytes[c]=该声道连续DSD字节(从frameStart帧起,每帧2字节);validBytes=每声道有效DSD字节总数,
  // 超出部分(文件尾)填DSD静音图样0x69(MSB序),不用0x00以免爆音。
  public static byte[] pack(byte[][] chanBytes,boolean dsf,long frameStart,int frames,long validBytes){
    int channels=chanBytes.length;
    byte[] out=new byte[frames*channels*3];int op=0;
    byte silenceRaw=dsf?REVERSED[0x69]:(byte)0x69;
    for(int f=0;f<frames;f++){
      byte marker=((frameStart+f)&1L)==0?(byte)0x05:(byte)0xFA; // 按绝对帧号交替,Range跳播后仍连续
      for(int c=0;c<channels;c++){
        byte b0=byteAt(chanBytes[c],f*2,frameStart*2+f*2,validBytes,silenceRaw);
        byte b1=byteAt(chanBytes[c],f*2+1,frameStart*2+f*2+1,validBytes,silenceRaw);
        if(dsf){b0=REVERSED[b0&0xFF];b1=REVERSED[b1&0xFF];}
        out[op++]=b1;out[op++]=b0;out[op++]=marker;
      }
    }
    return out;
  }
  private static byte byteAt(byte[] chan,int rel,long abs,long validBytes,byte silenceRaw){
    if(abs>=validBytes||rel>=chan.length)return silenceRaw;
    return chan[rel];
  }
}
