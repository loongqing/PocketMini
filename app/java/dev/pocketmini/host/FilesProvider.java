package dev.pocketmini.host;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * 极简 ContentProvider：把 filesDir 下的文件以 content:// 暴露给相机 / 分享 / 小程序界面。
 * 不需要 FileProvider（那是 AndroidX 的），也不用申请存储权限。
 */
public class FilesProvider extends ContentProvider {
    public static final String AUTHORITY = "dev.pocketmini.host.files";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return SystemApi.mimeOf(uri.getLastPathSegment());
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        try {
            Context ctx = getContext();
            if (ctx == null) throw new FileNotFoundException("no context");
            File base = ctx.getFilesDir().getCanonicalFile();
            String path = uri.getPath();
            File f = new File(base, path == null ? "" : path).getCanonicalFile();
            if (!f.getPath().startsWith(base.getPath() + File.separator)) {
                throw new FileNotFoundException("越界路径");
            }
            if (!f.exists() && !mode.contains("w")) throw new FileNotFoundException(f.getPath());
            int flags = mode.contains("w")
                    ? ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_TRUNCATE
                    : ParcelFileDescriptor.MODE_READ_ONLY;
            return ParcelFileDescriptor.open(f, flags);
        } catch (FileNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new FileNotFoundException(String.valueOf(e.getMessage()));
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
