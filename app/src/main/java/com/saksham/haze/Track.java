package com.saksham.haze;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import org.json.JSONObject;

public final class Track {
    public String uri,title,artist,album,format;
    public String composer="",genre="",albumArtist="";
    public int trackNumber=0,discNumber=0;
    public boolean tagsScanned=false, metadataPending=false;
    public long duration;
    public boolean favorite;

    public Track(String u,String t,String ar,String al,String f,long d,boolean fav) {
        uri=u;title=t;artist=ar;album=al;format=f;duration=d;favorite=fav;
    }
    public Uri getUri(){return Uri.parse(uri);}
    public static final class Tags {
        String composer="",genre="",albumArtist="";
        int trackNumber,discNumber;
    }
    private static String metadata(MediaMetadataRetriever retriever,int key){
        try{String value=retriever.extractMetadata(key);return value==null?"":value.trim();}
        catch(Exception e){return "";}
    }
    private static int number(String raw){
        try{return Math.max(0,Integer.parseInt(raw.split("/")[0].trim()));}
        catch(Exception e){return 0;}
    }
    public static Tags readTags(MediaMetadataRetriever retriever){
        Tags t=new Tags();
        t.composer=metadata(retriever,MediaMetadataRetriever.METADATA_KEY_COMPOSER);
        t.genre=metadata(retriever,MediaMetadataRetriever.METADATA_KEY_GENRE);
        t.albumArtist=metadata(retriever,MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST);
        t.trackNumber=number(metadata(retriever,MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
        t.discNumber=number(metadata(retriever,MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER));
        return t;
    }
    public static Tags readTags(Context context,Uri uri){
        MediaMetadataRetriever m=new MediaMetadataRetriever();
        try{m.setDataSource(context,uri);return readTags(m);}
        catch(Exception e){return null;}
        finally{try{m.release();}catch(Exception ignored){}}
    }
    /** Full song details, loaded off the UI thread after the fast import. */
    public static final class Metadata {
        String title="",artist="",album="";
        long duration;
        Tags tags;
    }
    public static Metadata readMetadata(Context context,Uri uri){
        MediaMetadataRetriever m=null;
        try{
            m=new MediaMetadataRetriever();
            if("file".equals(uri.getScheme())&&uri.getPath()!=null)m.setDataSource(uri.getPath());
            else m.setDataSource(context,uri);
            Metadata result=new Metadata();
            result.title=metadata(m,MediaMetadataRetriever.METADATA_KEY_TITLE);
            result.artist=metadata(m,MediaMetadataRetriever.METADATA_KEY_ARTIST);
            result.album=metadata(m,MediaMetadataRetriever.METADATA_KEY_ALBUM);
            try{result.duration=Math.max(0,Long.parseLong(metadata(m,MediaMetadataRetriever.METADATA_KEY_DURATION)));}
            catch(Exception ignored){}
            result.tags=readTags(m);
            return result;
        }catch(Exception e){return null;}
        finally{if(m!=null)try{m.release();}catch(Exception ignored){}}
    }
    public void applyMetadata(Metadata result){
        metadataPending=false;
        if(result!=null){
            if(!result.title.isEmpty())title=result.title;
            if(!result.artist.isEmpty())artist=result.artist;
            if(!result.album.isEmpty())album=result.album;
            if(duration<=0&&result.duration>0)duration=result.duration;
            applyTags(result.tags);
        }else applyTags(null);
    }
    public void applyTags(Tags t){
        tagsScanned=true;
        if(t==null)return;
        composer=t.composer;genre=t.genre;albumArtist=t.albumArtist;
        trackNumber=t.trackNumber;discNumber=t.discNumber;
    }
    public JSONObject json(){
        JSONObject j=new JSONObject();
        try{j.put("uri",uri);j.put("title",title);j.put("artist",artist);j.put("album",album);
            j.put("format",format);j.put("duration",duration);j.put("favorite",favorite);
            j.put("composer",composer);j.put("genre",genre);j.put("albumArtist",albumArtist);
            j.put("trackNumber",trackNumber);j.put("discNumber",discNumber);j.put("tagsScanned",tagsScanned);j.put("metadataPending",metadataPending);
        }catch(Exception ignored){}
        return j;
    }
    public static Track from(JSONObject j){
        Track t=new Track(j.optString("uri"),j.optString("title","Unknown track"),j.optString("artist","Unknown artist"),
                j.optString("album","Local collection"),j.optString("format","Audio"),j.optLong("duration"),j.optBoolean("favorite"));
        t.composer=j.optString("composer","");t.genre=j.optString("genre","");t.albumArtist=j.optString("albumArtist","");
        t.trackNumber=j.optInt("trackNumber",0);t.discNumber=j.optInt("discNumber",0);
        t.tagsScanned=j.optBoolean("tagsScanned",false);
        t.metadataPending=j.optBoolean("metadataPending",false);
        return t;
    }
}
