package com.zygisk_enc.RecorderX;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

// Shared SAF, MediaStore, recording browser, and free-storage helpers
public final class RecordingStorageHelper {

    public static final String DEFAULT_DISPLAY_PATH = "/Movies/RecorderX";

    // Metadata entry for the in-app Recordings Browser and Quick Share sheet
    public static final class RecordingEntry {
        public final Uri uri;
        public final String displayName;
        public final long sizeBytes;
        public final long durationMs;
        public final long modifiedMs;

        public RecordingEntry(Uri uri, String displayName, long sizeBytes, long durationMs, long modifiedMs) {
            this.uri = uri;
            this.displayName = displayName != null ? displayName : "video.mp4";
            this.sizeBytes = Math.max(0L, sizeBytes);
            this.durationMs = Math.max(0L, durationMs);
            this.modifiedMs = Math.max(0L, modifiedMs);
        }
    }

    private RecordingStorageHelper() {}

    @NonNull
    public static String formatTreeDisplayPath(@NonNull Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            if (docId != null && !docId.isEmpty()) {
                int colon = docId.indexOf(':');
                if (colon >= 0) {
                    String volume = docId.substring(0, colon);
                    String rel = docId.substring(colon + 1);
                    while (rel.startsWith("/")) {
                        rel = rel.substring(1);
                    }
                    if ("primary".equalsIgnoreCase(volume)) {
                        return rel.isEmpty() ? "/Internal Storage" : ("/" + rel);
                    }
                    return rel.isEmpty() ? ("/" + volume) : ("/" + volume + "/" + rel);
                }
                return docId.startsWith("/") ? docId : ("/" + docId);
            }
        } catch (Exception ignored) {}
        String segment = treeUri.getLastPathSegment();
        if (segment != null && !segment.isEmpty()) {
            return segment.startsWith("/") ? segment : ("/" + segment);
        }
        return DEFAULT_DISPLAY_PATH;
    }

    public static boolean hasPersistedTreePermission(@NonNull Context context, @Nullable Uri treeUri) {
        if (treeUri == null) return false;
        List<UriPermission> perms = context.getContentResolver().getPersistedUriPermissions();
        for (UriPermission perm : perms) {
            if (perm != null && treeUri.equals(perm.getUri()) && perm.isReadPermission() && perm.isWritePermission()) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    public static String formatSavedInLabel(@NonNull Context context, @NonNull String displayPath) {
        String localized = context.getString(R.string.saved_in_path);
        if (DEFAULT_DISPLAY_PATH.equals(displayPath)) {
            return localized;
        }
        if (localized.contains(DEFAULT_DISPLAY_PATH)) {
            return localized.replace(DEFAULT_DISPLAY_PATH, displayPath);
        }
        return context.getString(R.string.saved_in_path_format, displayPath);
    }

    @NonNull
    public static String formatNotificationSavedText(@NonNull Context context, @NonNull String displayPath) {
        String localized = context.getString(R.string.notification_saved_text);
        if (DEFAULT_DISPLAY_PATH.equals(displayPath)) {
            return localized;
        }
        if (localized.contains(DEFAULT_DISPLAY_PATH)) {
            return localized.replace(DEFAULT_DISPLAY_PATH, displayPath);
        }
        return context.getString(R.string.notification_saved_text_format, displayPath);
    }

    public static boolean deleteOutput(@NonNull Context context, @Nullable Uri uri, @Nullable String filePath) {
        try {
            if (uri != null) {
                ContentResolver cr = context.getContentResolver();
                if (DocumentsContract.isDocumentUri(context, uri)) {
                    return DocumentsContract.deleteDocument(cr, uri);
                }
                return cr.delete(uri, null, null) > 0;
            }
            if (filePath != null) {
                File file = new File(filePath);
                return file.exists() && file.delete();
            }
        } catch (Exception ignored) {}
        return false;
    }

    @NonNull
    public static List<RecordingEntry> listRecentRecordings(
            @NonNull Context context,
            @NonNull SettingsManager settings,
            int maxCount) {
        List<RecordingEntry> results = new ArrayList<>();
        int limit = Math.max(1, maxCount);
        Uri customTree = settings.getCustomSaveTreeUri();
        if (customTree != null) {
            try {
                String treeDocId = DocumentsContract.getTreeDocumentId(customTree);
                Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(customTree, treeDocId);
                String[] proj = {
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                        DocumentsContract.Document.COLUMN_SIZE
                };
                try (Cursor cursor = context.getContentResolver().query(childrenUri, proj, null, null, null)) {
                    if (cursor != null) {
                        int idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                        int nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                        int mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                        int modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                        int sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);
                        while (cursor.moveToNext()) {
                            if (idCol < 0) continue;
                            String docId = cursor.getString(idCol);
                            String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                            String mime = mimeCol >= 0 ? cursor.getString(mimeCol) : null;
                            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime) || !isVideoCandidate(name, mime)) {
                                continue;
                            }
                            long size = (sizeCol >= 0 && !cursor.isNull(sizeCol)) ? cursor.getLong(sizeCol) : 0L;
                            if (size <= 0L) continue;
                            long mod = (modCol >= 0 && !cursor.isNull(modCol)) ? cursor.getLong(modCol) : 0L;
                            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(customTree, docId);
                            results.add(new RecordingEntry(docUri, name, size, 0L, mod));
                        }
                    }
                }
            } catch (Exception ignored) {}
            Collections.sort(results, (a, b) -> Long.compare(b.modifiedMs, a.modifiedMs));
            return results.size() > limit ? new ArrayList<>(results.subList(0, limit)) : results;
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            String[] proj = {
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATE_MODIFIED
            };
            String sel = MediaStore.Video.Media.RELATIVE_PATH + " LIKE ? AND "
                    + MediaStore.Video.Media.IS_PENDING + "=0 AND "
                    + MediaStore.Video.Media.SIZE + ">0";
            try (Cursor cursor = context.getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    proj,
                    sel,
                    new String[]{"%Movies/RecorderX%"},
                    MediaStore.Video.Media.DATE_MODIFIED + " DESC")) {
                if (cursor != null) {
                    int idCol = cursor.getColumnIndex(MediaStore.Video.Media._ID);
                    int nameCol = cursor.getColumnIndex(MediaStore.Video.Media.DISPLAY_NAME);
                    int sizeCol = cursor.getColumnIndex(MediaStore.Video.Media.SIZE);
                    int durCol = cursor.getColumnIndex(MediaStore.Video.Media.DURATION);
                    int modCol = cursor.getColumnIndex(MediaStore.Video.Media.DATE_MODIFIED);
                    while (cursor.moveToNext() && results.size() < limit) {
                        if (idCol < 0) continue;
                        long id = cursor.getLong(idCol);
                        Uri uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                        String name = nameCol >= 0 ? cursor.getString(nameCol) : "RecorderX.mp4";
                        long size = sizeCol >= 0 ? cursor.getLong(sizeCol) : 0L;
                        long dur = durCol >= 0 ? cursor.getLong(durCol) : 0L;
                        long mod = modCol >= 0 ? cursor.getLong(modCol) * 1000L : 0L;
                        results.add(new RecordingEntry(uri, name, size, dur, mod));
                    }
                }
            } catch (Exception ignored) {}
        }
        return results;
    }

    @Nullable
    public static Uri findLatestVideoUri(@NonNull Context context, @NonNull SettingsManager settings) {
        Uri customTree = settings.getCustomSaveTreeUri();
        if (customTree != null) {
            return findLatestVideoUriInTree(context, customTree);
        }
        return findLatestDefaultVideoUri(context);
    }

    @Nullable
    private static Uri findLatestVideoUriInTree(@NonNull Context context, @NonNull Uri treeUri) {
        try {
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId);
            String[] projection = {
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                    DocumentsContract.Document.COLUMN_SIZE
            };
            String bestDocId = null;
            long bestModified = Long.MIN_VALUE;

            try (Cursor cursor = context.getContentResolver().query(childrenUri, projection, null, null, null)) {
                if (cursor == null) return null;
                int idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
                int nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
                int mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE);
                int modCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                int sizeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE);

                while (cursor.moveToNext()) {
                    if (idCol < 0) continue;
                    String docId = cursor.getString(idCol);
                    String name = nameCol >= 0 ? cursor.getString(nameCol) : null;
                    String mime = mimeCol >= 0 ? cursor.getString(mimeCol) : null;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        continue;
                    }
                    if (!isVideoCandidate(name, mime)) continue;
                    if (sizeCol >= 0 && !cursor.isNull(sizeCol) && cursor.getLong(sizeCol) <= 0L) {
                        continue;
                    }
                    long modified = (modCol >= 0 && !cursor.isNull(modCol)) ? cursor.getLong(modCol) : 0L;
                    if (bestDocId == null || modified >= bestModified) {
                        bestModified = modified;
                        bestDocId = docId;
                    }
                }
            }

            if (bestDocId != null) {
                return DocumentsContract.buildDocumentUriUsingTree(treeUri, bestDocId);
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Nullable
    private static Uri findLatestDefaultVideoUri(@NonNull Context context) {
        File folder = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "RecorderX");
        File[] files = (folder.exists() && folder.isDirectory()) ? folder.listFiles((dir, name) -> isVideoExtension(name)) : null;
        if (files != null && files.length > 0) {
            File lastFile = files[0];
            for (int i = 1; i < files.length; i++) {
                if (files[i].lastModified() > lastFile.lastModified()) {
                    lastFile = files[i];
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                String selection = "(" + MediaStore.Video.Media.DATA + "=? OR ("
                        + MediaStore.Video.Media.DISPLAY_NAME + "=? AND "
                        + MediaStore.Video.Media.RELATIVE_PATH + " LIKE ?)) AND "
                        + MediaStore.Video.Media.IS_PENDING + "=0 AND "
                        + MediaStore.Video.Media.SIZE + ">0";
                try (Cursor cursor = context.getContentResolver().query(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        new String[]{MediaStore.Video.Media._ID},
                        selection,
                        new String[]{lastFile.getAbsolutePath(), lastFile.getName(), "%Movies/RecorderX%"},
                        MediaStore.Video.Media._ID + " DESC")) {
                    if (cursor != null && cursor.moveToFirst()) {
                        long id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID));
                        return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                    }
                } catch (Exception ignored) {}
            }
            return FileProvider.getUriForFile(context, context.getPackageName() + ".provider", lastFile);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try (Cursor cursor = context.getContentResolver().query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Video.Media._ID},
                    MediaStore.Video.Media.RELATIVE_PATH + " LIKE ? AND "
                            + MediaStore.Video.Media.IS_PENDING + "=0 AND "
                            + MediaStore.Video.Media.SIZE + ">0",
                    new String[]{"%Movies/RecorderX%"},
                    MediaStore.Video.Media.DATE_MODIFIED + " DESC")) {
                if (cursor != null && cursor.moveToFirst()) {
                    long id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID));
                    return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id);
                }
            } catch (Exception ignored) {}
        }
        return null;
    }

    @androidx.annotation.VisibleForTesting
    static boolean isVideoCandidate(@Nullable String name, @Nullable String mime) {
        if (name != null && name.startsWith(".pending")) {
            return false;
        }
        if (mime != null && mime.toLowerCase(Locale.US).startsWith("video/")) {
            return true;
        }
        return name != null && isVideoExtension(name);
    }

    @androidx.annotation.VisibleForTesting
    static boolean isVideoExtension(@NonNull String name) {
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") || lower.endsWith(".ts");
    }

    public static long getAvailableStorageBytes(@NonNull Context context) {
        try {
            File dir = Environment.getExternalStorageDirectory();
            if (dir == null || !dir.exists()) {
                dir = context.getFilesDir();
            }
            android.os.StatFs stat = new android.os.StatFs(dir.getAbsolutePath());
            return stat.getAvailableBytes();
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }
}
