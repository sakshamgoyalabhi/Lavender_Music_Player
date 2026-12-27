package com.saksham.haze;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.os.storage.*;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import java.util.concurrent.CancellationException;

/** Local-only folder discovery and track import. No media data is uploaded or copied. */
final class MusicFolderImport {
    static final String EXTERNAL_DOCS="com.android.externalstorage.documents";
    private static final String[] DOCUMENT_COLUMNS={
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };
    private final Context context;
    private final ContentResolver resolver;
    private final String primaryPath;
    private static final Set<String> AUDIO_EXTENSIONS=new HashSet<>(Arrays.asList(
            "mp3","flac","wav","wave","m4a","m4b","aac","ogg","oga","opus","aif","aiff","alac","wma","amr","ape","mp2","mka","ac3","eac3","dsf","dff","wv","tta"));
    MusicFolderImport(Context c){
        context=c.getApplicationContext();resolver=context.getContentResolver();
        File primary=Environment.getExternalStorageDirectory();
        String path=primary.getAbsolutePath();
        try{path=primary.getCanonicalPath();}catch(Exception ignored){}
        primaryPath=path;
    }

    static final class Job {
        volatile boolean cancelled;
        final CancellationSignal signal=new CancellationSignal();
        void cancel(){cancelled=true;signal.cancel();}
        void check(){if(cancelled||Thread.currentThread().isInterrupted())throw new CancellationException();}
    }
    static final class Item {
        final Uri uri;final String name,key;
        Item(Uri u,String n,String k){uri=u;name=n;key=k;}
    }
    static final class Folder {
        final String id,name;
        Folder(String i,String n){id=i;name=n;}
    }
    static final class Location {
        final File root;final String name;
        Location(File r,String n){root=r;name=n;}
    }
    static final class IndexedFolder {
        final String key,label;
        final ArrayList<Item> tracks=new ArrayList<>();
        IndexedFolder(String k,String l){key=k;label=l;}
    }
    static final class Snapshot {
        final String phase,current;
        final int folders,found,processed,added,duplicates,errors;
        final boolean determinate;
        Snapshot(String p,String c,int f,int n,int done,int a,int d,int e,boolean det){
            phase=p;current=c;folders=f;found=n;processed=done;added=a;duplicates=d;errors=e;determinate=det;
        }
    }
    interface Observer {void onProgress(Snapshot value);}
    interface Discovery {void discover(Collector collector)throws Exception;}
    static final class Result {
        final ArrayList<Track> tracks=new ArrayList<>();
        int folders,found,processed,duplicates,errors,metadataPending;
        String reason="";
    }
    final class Collector {
        final Job job;final Observer observer;final Result result;
        final LinkedHashMap<String,Item> candidates=new LinkedHashMap<>();
        final HashSet<String> known=new HashSet<>();
        long lastUpdate=0;
        Collector(Job j,Observer o,Result r,List<Uri> existing){
            job=j;observer=o;result=r;
            emit("Preparing library","Checking existing songs",false,true);
            for(Uri uri:existing){job.check();known.add(key(uri));}
        }
        void visit(String name){job.check();result.folders++;emit("Scanning folders",name,false,false);}
        void error(){result.errors++;emit("Scanning folders","Some entries could not be opened",false,false);}
        void add(Item item){
            job.check();result.found++;
            if(known.contains(item.key)||candidates.containsKey(item.key))result.duplicates++;
            else candidates.put(item.key,item);
            emit("Scanning folders",item.name,false,false);
        }
        void emit(String phase,String current,boolean det,boolean force){
            long now=SystemClock.elapsedRealtime();
            if(!force&&now-lastUpdate<120)return;
            lastUpdate=now;
            observer.onProgress(new Snapshot(phase,current,result.folders,result.found,result.processed,
                    result.tracks.size(),result.duplicates,result.errors,det));
        }
        void parse(){
            // Already-known candidates count as examined. Found is the real denominator.
            result.processed=result.duplicates;
            emit("Adding tracks","Registering audio files",true,true);
            for(Item item:candidates.values()){
                job.check();
                try{
                    Track track=registerTrack(item,job,result);
                    if(track!=null)result.tracks.add(track);else result.errors++;
                }catch(CancellationException e){throw e;}
                catch(Exception e){result.errors++;}
                result.processed++;
                emit("Adding tracks",item.name,true,false);
            }
            emit("Saving library","Finishing import",true,true);
        }
    }
    Result run(Job job,List<Uri> existing,Discovery discovery,Observer observer){
        Result out=new Result();Collector collector=new Collector(job,observer,out,existing);
        try{discovery.discover(collector);}
        catch(CancellationException|OperationCanceledException e){throw new CancellationException();}
        catch(Exception e){out.errors++;out.reason=e instanceof SecurityException?"Storage access denied":"Storage could not be read";}
        job.check();collector.parse();job.check();return out;
    }
    static boolean audio(String name,String mime){
        if(mime!=null&&mime.toLowerCase(Locale.ROOT).startsWith("audio/"))return true;
        if(name==null)return false;
        int dot=name.lastIndexOf('.');
        return dot>=0&&dot+1<name.length()&&AUDIO_EXTENSIONS.contains(name.substring(dot+1).toLowerCase(Locale.ROOT));
    }
    private static boolean directoryMime(String mime){return DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)||"application/x-directory".equals(mime)||"inode/directory".equals(mime);}
    boolean persist(Uri uri){
        try{resolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}
        try{for(UriPermission p:resolver.getPersistedUriPermissions())if(p.isReadPermission()&&p.getUri().equals(uri))return true;}catch(Exception ignored){}
        return false;
    }
    private Cursor queryChildren(Uri tree,String id,Job job){
        job.check();Uri uri=DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
        try{return resolver.query(uri,DOCUMENT_COLUMNS,null,null,null,job.signal);}
        catch(OperationCanceledException|SecurityException e){throw e;}
        catch(RuntimeException unsupported){job.check();return resolver.query(uri,null,null,null,null,job.signal);}
    }
    ArrayList<Folder> treeFolders(Uri tree,String id,Job job)throws IOException{
        ArrayList<Folder> out=new ArrayList<>();
        try(Cursor c=queryChildren(tree,id,job)){
            if(c==null)throw new IOException("Folder provider returned no data");
            int ci=c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                    ni=c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    mi=c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
            if(ci<0)throw new IOException("Folder provider did not return document IDs");
            while(c.moveToNext()){
                job.check();String key=c.getString(ci),name=ni<0?null:c.getString(ni),mime=mi<0?null:c.getString(mi);
                if(key!=null&&directoryMime(mime))out.add(new Folder(key,name==null?"Folder":name));
            }
        }
        Collections.sort(out,(a,b)->a.name.compareToIgnoreCase(b.name));return out;
    }
    void discoverTree(Uri tree,List<String> roots,Collector out){
        ArrayDeque<Folder> pending=new ArrayDeque<>();
        for(String id:roots)pending.add(new Folder(id,id));HashSet<String> seen=new HashSet<>();
        while(!pending.isEmpty()){
            out.job.check();Folder folder=pending.removeFirst();if(!seen.add(folder.id))continue;out.visit(folder.name);
            try(Cursor c=queryChildren(tree,folder.id,out.job)){
                if(c==null){out.error();continue;}
                int ci=c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID),
                        ni=c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                        mi=c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                if(ci<0){out.error();continue;}
                while(c.moveToNext()){
                    out.job.check();String id=c.getString(ci),name=ni<0?null:c.getString(ni),mime=mi<0?null:c.getString(mi);
                    if(id==null){out.error();continue;}
                    if(name==null)name=id.substring(id.lastIndexOf('/')+1);
                    if(directoryMime(mime)){if(!seen.contains(id))pending.add(new Folder(id,name));}
                    else if(audio(name,mime)){
                        Uri file=DocumentsContract.buildDocumentUriUsingTree(tree,id);
                        out.add(new Item(file,name,key(file)));
                    }
                }
            }catch(CancellationException|OperationCanceledException e){throw new CancellationException();}
            catch(Exception e){out.error();}
        }
    }
    ArrayList<Location> locations(){
        LinkedHashMap<String,Location> roots=new LinkedHashMap<>();
        StorageManager manager=(StorageManager)context.getSystemService(Context.STORAGE_SERVICE);
        if(manager!=null&&Build.VERSION.SDK_INT>=30)try{
            for(StorageVolume v:manager.getStorageVolumes()){
                File f=v.getDirectory();String state=v.getState();
                if(f!=null&&(Environment.MEDIA_MOUNTED.equals(state)||Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))){
                    String label=v.isPrimary()?"Internal storage":"SD card / "+v.getDescription(context);
                    addLocation(roots,f,label);
                }
            }
        }catch(Exception ignored){}
        addLocation(roots,Environment.getExternalStorageDirectory(),"Internal storage");
        // Vendor/older Android: derive the shared root from app-specific volumes.
        try{for(File f:context.getExternalFilesDirs(null)){
            if(f==null)continue;File parent=f;
            for(int i=0;i<4&&parent!=null;i++)parent=parent.getParentFile();
            if(parent!=null&&!"Android".equals(parent.getName()))addLocation(roots,parent,Environment.isExternalStorageRemovable(f)?"SD card / "+parent.getName():"Internal storage");
        }}catch(Exception ignored){}
        return new ArrayList<>(roots.values());
    }
    private static void addLocation(Map<String,Location> roots,File file,String name){
        if(file==null)return;
        try{File f=file.getCanonicalFile();if(f.isDirectory())roots.putIfAbsent(f.getPath(),new Location(f,name));}catch(Exception ignored){}
    }
    private static boolean inside(File root,File f)throws IOException{
        String rp=root.getCanonicalPath(),fp=f.getCanonicalPath();return fp.equals(rp)||fp.startsWith(rp+File.separator);
    }
    private static boolean allowedFolder(File f){String n=f.getName();return !n.startsWith(".")&&!n.equalsIgnoreCase("Android")&&!n.equalsIgnoreCase("lost+found");}
    ArrayList<File> subfolders(File root,File dir,Job job)throws IOException{
        job.check();if(!inside(root,dir))throw new IOException("Folder outside selected storage");
        File[] entries=dir.listFiles();if(entries==null)throw new IOException("Folder not readable");
        ArrayList<File> out=new ArrayList<>();
        for(File f:entries){job.check();if(f.isDirectory()&&allowedFolder(f)&&inside(root,f))out.add(f);}
        Collections.sort(out,(a,b)->a.getName().compareToIgnoreCase(b.getName()));return out;
    }
    private static boolean withinPath(String root,String path){return path.equals(root)||path.startsWith(root+File.separator);}
    void discoverFiles(File root,List<File> seeds,Collector out){
        ArrayDeque<File> pending=new ArrayDeque<>(seeds);HashSet<String> seen=new HashSet<>();
        final String rootPath;
        try{rootPath=root.getCanonicalPath();}catch(IOException e){out.error();return;}
        while(!pending.isEmpty()){
            out.job.check();File dir=pending.removeFirst();
            try{
                // Resolve each folder once; only canonicalize actual audio candidates.
                File canonicalDir=dir.getCanonicalFile();
                if(!withinPath(rootPath,canonicalDir.getPath())||!seen.add(canonicalDir.getPath()))continue;
                out.visit(dir.getName());File[] entries=canonicalDir.listFiles();
                if(entries==null){out.error();continue;}
                for(File f:entries){
                    out.job.check();String name=f.getName();
                    if(f.isDirectory()){if(allowedFolder(f))pending.add(f);continue;}
                    if(!audio(name,null)||!f.isFile())continue;
                    File canonical=f.getCanonicalFile();
                    if(!withinPath(rootPath,canonical.getPath())){out.error();continue;}
                    Uri uri=Uri.fromFile(canonical);
                    out.add(new Item(uri,name,fileKeyFromPath(canonical.getPath())));
                }
            }catch(CancellationException e){throw e;}
            catch(Exception e){out.error();}
        }
    }
    ArrayList<IndexedFolder> indexedFolders(Job job)throws IOException{
        LinkedHashMap<String,IndexedFolder> groups=new LinkedHashMap<>();
        Set<String> volumes=Build.VERSION.SDK_INT>=29?MediaStore.getExternalVolumeNames(context):Collections.singleton("external");
        int succeeded=0;
        for(String volume:volumes){
            job.check();Uri base=MediaStore.Audio.Media.getContentUri(volume);
            String[] fields=Build.VERSION.SDK_INT>=29?
                    new String[]{MediaStore.Audio.Media._ID,MediaStore.Audio.Media.DISPLAY_NAME,MediaStore.Audio.Media.RELATIVE_PATH,MediaStore.Audio.Media.MIME_TYPE}:
                    new String[]{MediaStore.Audio.Media._ID,MediaStore.Audio.Media.DISPLAY_NAME,MediaStore.Audio.Media.DATA,MediaStore.Audio.Media.MIME_TYPE};
            try(Cursor c=resolver.query(base,fields,null,null,null,job.signal)){
                if(c==null)continue;
                succeeded++;
                while(c.moveToNext()){
                    job.check();String name=c.getString(1),path=c.getString(2),mime=c.getString(3);
                    if(name==null)name="Audio "+c.getLong(0);
                    if(!audio(name,mime))continue;
                    String label,folderKey,itemKey;
                    if(Build.VERSION.SDK_INT>=29){
                        String rel=path==null?"":path,vol=normalizeVolume(volume);
                        folderKey="storage:"+vol+"/"+stripSlash(rel);
                        label=(vol.equals("primary")?"Internal storage":"SD card "+volume)+" / "+(rel.isEmpty()?"Root":stripSlash(rel));
                        itemKey=storageKey(vol,rel+ (rel.isEmpty()||rel.endsWith("/")?"":"/")+name);
                    }else{
                        File file=path==null?null:new File(path);File folder=file==null?null:file.getParentFile();
                        label=folder==null?"Indexed audio":folder.getAbsolutePath();
                        folderKey=label;itemKey=file==null?ContentUris.withAppendedId(base,c.getLong(0)).toString():fileKey(file);
                    }
                    IndexedFolder f=groups.get(folderKey);
                    if(f==null){f=new IndexedFolder(folderKey,label);groups.put(folderKey,f);}
                    f.tracks.add(new Item(ContentUris.withAppendedId(base,c.getLong(0)),name,itemKey));
                }
            }catch(OperationCanceledException e){throw new CancellationException();}
            catch(Exception ignored){}
        }
        if(succeeded==0)throw new IOException("MediaStore not accessible");
        ArrayList<IndexedFolder> result=new ArrayList<>(groups.values());
        Collections.sort(result,(a,b)->a.label.compareToIgnoreCase(b.label));return result;
    }
    void discoverIndexed(List<IndexedFolder> folders,Collector out){
        for(IndexedFolder f:folders){out.visit(f.label);for(Item item:f.tracks)out.add(item);}
    }
    String key(Uri uri){
        if("file".equals(uri.getScheme())&&uri.getPath()!=null){
            String path=uri.getPath();
            if(path.startsWith(primaryPath+"/")||path.startsWith("/storage/")&&!path.startsWith("/storage/self/")&&!path.startsWith("/storage/emulated/")&&!path.contains("/../")&&!path.contains("/./"))return fileKeyFromPath(path);
            return fileKey(new File(path));
        }
        try{
            if(DocumentsContract.isDocumentUri(context,uri)){
                String id=DocumentsContract.getDocumentId(uri);
                if(EXTERNAL_DOCS.equals(uri.getAuthority())&&id.contains(":")){
                    int colon=id.indexOf(':');return storageKey(id.substring(0,colon),id.substring(colon+1));
                }
                return uri.getAuthority()+"|"+id;
            }
            if("media".equals(uri.getAuthority())){
                if(Build.VERSION.SDK_INT>=29){
                    try(Cursor c=resolver.query(uri,new String[]{MediaStore.Audio.Media.VOLUME_NAME,MediaStore.Audio.Media.RELATIVE_PATH,OpenableColumns.DISPLAY_NAME},null,null,null)){
                        if(c!=null&&c.moveToFirst()){
                            String rel=c.getString(1),name=c.getString(2);if(rel==null)rel="";
                            if(name!=null)return storageKey(c.getString(0),rel+(rel.isEmpty()||rel.endsWith("/")?"":"/")+name);
                        }
                    }
                }else try(Cursor c=resolver.query(uri,new String[]{MediaStore.Audio.Media.DATA},null,null,null)){
                    if(c!=null&&c.moveToFirst()&&c.getString(0)!=null)return fileKey(new File(c.getString(0)));
                }
            }
        }catch(Exception ignored){}
        return uri.toString();
    }
    private static String normalizeVolume(String s){if(s==null)return "";String v=s.toLowerCase(Locale.ROOT);return v.equals("external_primary")||v.equals("primary")?"primary":v;}
    private static String stripSlash(String s){while(s.startsWith("/"))s=s.substring(1);while(s.endsWith("/"))s=s.substring(0,s.length()-1);return s;}
    private static String storageKey(String volume,String path){return "storage:"+normalizeVolume(volume)+"/"+stripSlash(path);}
    private String fileKey(File file){
        String path;try{path=file.getCanonicalPath();}catch(Exception e){path=file.getAbsolutePath();}
        return fileKeyFromPath(path);
    }
    private String fileKeyFromPath(String path){
        if(path.startsWith(primaryPath+"/"))return storageKey("primary",path.substring(primaryPath.length()+1));
        if(path.startsWith("/sdcard/"))return storageKey("primary",path.substring("/sdcard/".length()));
        String[] parts=path.split("/",4);
        if(parts.length==4&&"storage".equals(parts[1])&&!"emulated".equals(parts[2])&&!"self".equals(parts[2]))return storageKey(parts[2],parts[3]);
        return "file:"+path;
    }
    Item picked(Uri uri){
        String name=null;
        try{
            if("file".equals(uri.getScheme())&&uri.getPath()!=null)name=new File(uri.getPath()).getName();
            else try(Cursor c=resolver.query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){if(c!=null&&c.moveToFirst())name=c.getString(0);}
        }catch(Exception ignored){}
        if(name==null)name=uri.getLastPathSegment();if(name==null)name="Unknown track";
        return new Item(uri,name,key(uri));
    }
    /**
     * Fast registration only. Local paths are checked for readability, not decoded.
     * Metadata is hydrated by PlaybackService after the library is available.
     */
    private Track registerTrack(Item item,Job job,Result result)throws IOException{
        job.check();
        String album="Local collection";
        if("file".equals(item.uri.getScheme())&&item.uri.getPath()!=null){
            File file=new File(item.uri.getPath());
            if(!file.canRead())return null;
            File parent=file.getParentFile();
            if(parent!=null&&!parent.getName().isEmpty()&&!parent.getName().equalsIgnoreCase("Music"))album=parent.getName();
        }else{
            // Individual content-provider picks must be openable before registering.
            try(android.content.res.AssetFileDescriptor fd=resolver.openAssetFileDescriptor(item.uri,"r",job.signal)){
                if(fd==null)return null;
            }catch(OperationCanceledException e){throw new CancellationException();}
            catch(Exception assetFailure){
                job.check();try(InputStream input=resolver.openInputStream(item.uri)){if(input==null)return null;}catch(Exception e){return null;}
            }
        }
        String title=item.name,artist="Unknown artist",format="Audio";
        int dot=title.lastIndexOf('.');if(dot>0){format=title.substring(dot+1).toUpperCase(Locale.ROOT);title=title.substring(0,dot);}
        int sep=title.indexOf(" - ");if(sep>0){artist=title.substring(0,sep);title=title.substring(sep+3);}
        if(title.trim().isEmpty())title="Unknown track";
        Track track=new Track(item.uri.toString(),title,artist,album,format,0,false);
        track.metadataPending=true;
        result.metadataPending++;return track;
    }
}
