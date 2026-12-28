package dev.vklab.lab;

import android.graphics.*;
import android.media.*;
import android.system.Os;
import android.system.OsConstants;
import dev.vklab.lab.web.WebFailure;
import java.io.*;
import java.nio.ByteBuffer;

/** Short, public, unprotected H.264 MP4 only. Use platform codecs with a local FD.
 * Never provide a network data source, playlist, playback surface or audio output. */
final class WebVideo {
    static final long MAX_MS=20_000;
    private static final int CELL=416;
    interface Frame { Bitmap get(long timeUs)throws IOException; }
    static long[] targets(long durationMs){return new long[]{durationMs/6,durationMs/2,durationMs*5/6};}

    // A single ordered contact sheet also works with providers that only accept PNG.
    static byte[] strip(long durationMs,Frame frames)throws IOException{
        var sheet=Bitmap.createBitmap(CELL*3,CELL,Bitmap.Config.ARGB_8888);
        try{
            sheet.eraseColor(Color.rgb(18,22,30));
            var canvas=new Canvas(sheet);
            var paint=new Paint(Paint.FILTER_BITMAP_FLAG);
            int slot=0;
            for(long time:targets(durationMs)){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                Bitmap frame=frames.get(time*1000);
                if(frame==null)throw WebPreview.invalid();
                try{
                    float scale=(CELL-4f)/Math.max(frame.getWidth(),frame.getHeight());
                    float w=frame.getWidth()*scale,h=frame.getHeight()*scale;
                    float x=slot++*CELL+(CELL-w)/2,y=(CELL-h)/2;
                    canvas.drawBitmap(frame,null,new RectF(x,y,x+w,y+h),paint);
                }finally{frame.recycle();}
            }
            return AiScreenshot.png(sheet);
        }finally{sheet.recycle();}
    }

    static WebPreview preview(FileDescriptor fd,boolean allowClip)throws IOException{
        var extractor=new MediaExtractor();
        try{
            extractor.setDataSource(fd);
            if(extractor.getDrmInitData()!=null||extractor.getPsshInfo()!=null)throw protectedMedia();
            int tracks=extractor.getTrackCount(),video=-1;
            if(tracks<1||tracks>2)throw WebPreview.invalid();
            for(int i=0;i<tracks;i++){
                var f=extractor.getTrackFormat(i);
                String mime=f.getString(MediaFormat.KEY_MIME);
                if(MediaFormat.MIMETYPE_VIDEO_AVC.equals(mime)&&video<0)video=i;
                else if(!MediaFormat.MIMETYPE_AUDIO_AAC.equals(mime))throw WebPreview.invalid();
            }
            if(video<0)throw WebPreview.invalid();
            var format=extractor.getTrackFormat(video);
            int w=format.getInteger(MediaFormat.KEY_WIDTH),h=format.getInteger(MediaFormat.KEY_HEIGHT);
            long us=format.getLong(MediaFormat.KEY_DURATION);
            if(w<1||h<1||Math.max(w,h)>1920||(long)w*h>2_073_600L||us<300_000||us>MAX_MS*1000)
                throw new WebFailure("video_limit",200);
            extractor.selectTrack(video);
            int samples=0;
            while(extractor.getSampleTrackIndex()>=0){
                if((extractor.getSampleFlags()&MediaExtractor.SAMPLE_FLAG_ENCRYPTED)!=0)throw protectedMedia();
                if(++samples>1200||extractor.getSampleSize()<1||extractor.getSampleSize()>AgentDriver.Attachment.LIMIT||
                        extractor.getSampleTime()<0||extractor.getSampleTime()>us+100_000)throw new WebFailure("video_limit",200);
                if(!extractor.advance())break;
            }
            if(samples<3)throw WebPreview.invalid();
            long ms=us/1000;
            byte[] png;
            try(var reader=new MediaMetadataRetriever()){
                reader.setDataSource(fd);
                String duration=reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if(duration==null||Math.abs(Long.parseLong(duration)-ms)>500)throw new WebFailure("video_limit",200);
                png=strip(ms,time->reader.getScaledFrameAtTime(time,MediaMetadataRetriever.OPTION_CLOSEST,CELL,CELL));
            }
            // Remux only a short prefix, never forward the entire source, its audio or container metadata.
            long end=Math.min(ms/2,3000);
            byte[] clip=allowClip?prefix(extractor,format,end*1000):null;
            return new WebPreview(png,"",false,0,false,ms,clip,clip==null?0:end);
        }finally{extractor.release();}
    }
    private static WebFailure protectedMedia(){return new WebFailure("protected_media",200);}

    /** Preview remains usable if a codec, device or sample sequence cannot be remuxed safely. */
    private static byte[] prefix(MediaExtractor extractor,MediaFormat source,long endUs){
        FileDescriptor out=null;
        MediaMuxer muxer=null;
        try{
            out=Os.memfd_create("Studio-preview",0);
            muxer=new MediaMuxer(out,MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            var video=MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                source.getInteger(MediaFormat.KEY_WIDTH),source.getInteger(MediaFormat.KEY_HEIGHT));
            for(String key:new String[]{"csd-0","csd-1"}){
                var data=source.getByteBuffer(key);
                if(data==null||data.remaining()>65536)return null;
                video.setByteBuffer(key,data);
            }
            if(source.containsKey(MediaFormat.KEY_ROTATION))muxer.setOrientationHint(source.getInteger(MediaFormat.KEY_ROTATION));
            int track=muxer.addTrack(video);
            extractor.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            var data=ByteBuffer.allocateDirect(AgentDriver.Attachment.LIMIT);
            var info=new MediaCodec.BufferInfo();
            long last=-1;
            int total=0,count=0;
            muxer.start();
            while(extractor.getSampleTrackIndex()>=0&&extractor.getSampleTime()<endUs){
                int flags=extractor.getSampleFlags();
                boolean sync=(flags&MediaExtractor.SAMPLE_FLAG_SYNC)!=0;
                long time=extractor.getSampleTime();
                if((flags&~MediaExtractor.SAMPLE_FLAG_SYNC)!=0||time<=last||count==0&&(!sync||time!=0))return null;
                int size=extractor.readSampleData(data,0);
                if(size<=0||(total+=size)>AgentDriver.Attachment.LIMIT-32768||++count>180)return null;
                info.set(0,size,time,sync?MediaCodec.BUFFER_FLAG_KEY_FRAME:0);
                muxer.writeSampleData(track,data,info);
                last=time;
                data.clear();
                if(!extractor.advance())return null;
            }
            if(count<3||last<endUs-200_000)return null;
            // Pin the end instead of repeating the previous frame duration on variable-rate inputs.
            info.set(0,0,endUs,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
            muxer.writeSampleData(track,data,info);
            muxer.stop();
            muxer.release();
            muxer=null;
            if(Os.fstat(out).st_size>AgentDriver.Attachment.LIMIT)return null;
            Os.lseek(out,0,OsConstants.SEEK_SET);
            try(var stream=new FileInputStream(out)){
                byte[] bytes=stream.readNBytes(AgentDriver.Attachment.LIMIT+1);
                return bytes.length>=16&&bytes.length<=AgentDriver.Attachment.LIMIT?bytes:null;
            }
        }catch(Exception|LinkageError unsupported){return null;}
        finally{
            if(muxer!=null)try{muxer.release();}catch(RuntimeException ignored){}
            if(out!=null&&out.valid())try{Os.close(out);}catch(Exception ignored){}
        }
    }
}
