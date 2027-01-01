package com.zorlu.salon;

import android.media.*;
import android.media.projection.MediaProjection;
import android.util.Log;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.concurrent.TimeUnit;

final class SalonRecordingAudio {
    private static final int RATE=48000, CHANNELS=2;
    private final AudioRecord input;
    private final File path;
    private Thread worker;
    private volatile boolean capturing, usable;
    private long began;

    SalonRecordingAudio(MediaProjection projection,File path){
        this.path=path;
        AudioPlaybackCaptureConfiguration config=new AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build();
        AudioFormat format=new AudioFormat.Builder().setSampleRate(RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build();
        int block=AudioRecord.getMinBufferSize(RATE,AudioFormat.CHANNEL_IN_STEREO,AudioFormat.ENCODING_PCM_16BIT);
        input=new AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(Math.max(8192,block*2))
            .setAudioPlaybackCaptureConfig(config).build();
    }
    void start(){
        input.startRecording();
        began=System.nanoTime();capturing=true;
        worker=new Thread(this::encode,"SalonRecordingAudio");worker.start();
    }
    private void encode(){
        MediaCodec codec=null;
        long frames=0;
        boolean ended=false, nonSilent=false;
        try(BufferedOutputStream out=new BufferedOutputStream(new FileOutputStream(path))){
            codec=MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            MediaFormat format=MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC,RATE,CHANNELS);
            format.setInteger(MediaFormat.KEY_AAC_PROFILE,MediaCodecInfo.CodecProfileLevel.AACObjectLC);
            format.setInteger(MediaFormat.KEY_BIT_RATE,128000);
            codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
            codec.start();
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            boolean sentEnd=false;
            long deadline=Long.MAX_VALUE;
            while(!ended&&System.nanoTime()<deadline){
                if(!capturing&&deadline==Long.MAX_VALUE)deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                if(!sentEnd){
                    int index=codec.dequeueInputBuffer(5000);
                    if(index>=0){
                        ByteBuffer buffer=codec.getInputBuffer(index);
                        buffer.clear();
                        int bytes=capturing?input.read(buffer,Math.min(buffer.capacity(),4096),AudioRecord.READ_BLOCKING):0;
                        if(bytes<=0){
                            codec.queueInputBuffer(index,0,0,frames*1000000/RATE,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            sentEnd=true;
                            if(deadline==Long.MAX_VALUE)deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                        }else{
                            for(int i=0;i+1<bytes&&!nonSilent;i+=2)nonSilent=buffer.get(i+1)!=0&&buffer.get(i+1)!=-1;
                            codec.queueInputBuffer(index,0,bytes,frames*1000000/RATE,0);
                            frames+=bytes/(CHANNELS*2);
                        }
                    }
                }
                int index;
                while((index=codec.dequeueOutputBuffer(info,0))>=0){
                    if(info.size>0&&(info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)==0){
                        ByteBuffer packet=codec.getOutputBuffer(index);
                        packet.position(info.offset);packet.limit(info.offset+info.size);
                        int length=info.size+7;
                        out.write(new byte[]{(byte)0xff,(byte)0xf1,0x4c,(byte)(0x80|(length>>11)),
                            (byte)(length>>3),(byte)((length&7)<<5|0x1f),(byte)0xfc});
                        byte[] bytes=new byte[info.size];packet.get(bytes);out.write(bytes);
                    }
                    ended=(info.flags&MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                    codec.releaseOutputBuffer(index,false);
                }
            }
            usable=ended&&nonSilent;
        }catch(Exception e){Log.w("SalonRecording","Playback audio capture failed",e);}
        finally{if(codec!=null)codec.release();}
    }
    boolean stop(){
        capturing=false;
        try{input.stop();}catch(IllegalStateException ignored){}
        if(worker!=null)try{worker.join(4200);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        input.release();
        return usable;
    }
    void cleanup(){path.delete();}
    boolean mux(File video,File output,long videoBegan){
        MediaExtractor pictures=new MediaExtractor(), sound=new MediaExtractor();
        MediaMuxer mux=null;
        boolean complete=false;
        try{
            pictures.setDataSource(video.getAbsolutePath());pictures.selectTrack(0);
            sound.setDataSource(path.getAbsolutePath());sound.selectTrack(0);
            MediaFormat videoFormat=pictures.getTrackFormat(0);
            long duration=videoFormat.containsKey(MediaFormat.KEY_DURATION)?videoFormat.getLong(MediaFormat.KEY_DURATION):Long.MAX_VALUE;
            mux=new MediaMuxer(output.getAbsolutePath(),MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            int imageTrack=mux.addTrack(videoFormat), soundTrack=mux.addTrack(sound.getTrackFormat(0));
            mux.start();
            ByteBuffer buffer=ByteBuffer.allocateDirect(4*1024*1024);
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            long offset=Math.max(0,(began-videoBegan)/1000);
            int audioSamples=0;
            while(true){
                long v=pictures.getSampleTime(), a=sound.getSampleTime();
                if(a>=0){a+=offset;if(a>=duration)a=-1;}
                if(v<0&&a<0)break;
                boolean isAudio=a>=0&&(v<0||a<v);
                MediaExtractor reader=isAudio?sound:pictures;
                buffer.clear();
                int size=reader.readSampleData(buffer,0);
                if(size<0)break;
                info.set(0,size,isAudio?a:v,reader.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_SYNC);
                mux.writeSampleData(isAudio?soundTrack:imageTrack,buffer,info);
                if(isAudio)audioSamples++;
                reader.advance();
            }
            mux.stop();
            complete=audioSamples>0;
            return complete;
        }catch(Exception e){Log.w("SalonRecording","Could not attach playback audio",e);return false;}
        finally{
            pictures.release();sound.release();if(mux!=null)mux.release();
            if(!complete)output.delete();
        }
    }
}