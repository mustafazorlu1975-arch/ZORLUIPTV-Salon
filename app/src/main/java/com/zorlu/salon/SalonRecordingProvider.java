package com.zorlu.salon;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

public final class SalonRecordingProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    private File getFile(Uri uri) throws FileNotFoundException {
        if(uri.getPathSegments().size()!=1)throw new FileNotFoundException();
        String name=uri.getLastPathSegment();
        if(name==null||name.contains("/")||name.contains("\\")||!name.endsWith(".mp4"))throw new FileNotFoundException();
        File file=new File(SalonRecording.directory(getContext()),name);
        if(!file.isFile())throw new FileNotFoundException();
        return file;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
        if(!"r".equals(mode))throw new FileNotFoundException();
        return ParcelFileDescriptor.open(getFile(uri),ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri){return "video/mp4";}
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort){
        String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
        MatrixCursor result=new MatrixCursor(columns);
        try{
            File file=getFile(uri);MatrixCursor.RowBuilder row=result.newRow();
            for(String column:columns)row.add(OpenableColumns.DISPLAY_NAME.equals(column)?file.getName()
                :OpenableColumns.SIZE.equals(column)?file.length():null);
        }catch(FileNotFoundException ignored){}
        return result;
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String selection,String[] args){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String selection,String[] args){throw new UnsupportedOperationException();}
}