package io.github.sssharewave;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.List;

/** Moves what fsend received, which sits in the app's private storage, to where the person can find it. */
final class Saver {

    static final String FOLDER = "Ssshare-wave";   // inside Downloads

    /**
     * Copies every file under dir into the phone's Downloads, in a folder named Ssshare-wave, keeping sub-folders.
     * A link is never followed, so nothing outside the received folder can be copied out by a crafted transfer.
     * If a name is already taken, Android keeps both.
     *
     * @param names gets the name of each file saved, as the person will see it
     */
    static void publish(Context c, File root, File dir, List<String> names) throws IOException {
        File[] all = dir.listFiles();
        if (all == null) return;
        ContentResolver cr = c.getContentResolver();
        for (File f : all) {
            if (Files.isSymbolicLink(f.toPath())) continue;
            if (f.isDirectory()) {
                publish(c, root, f, names);
                continue;
            }
            if (!f.isFile() || f.getName().startsWith(".fsend-")) continue;   // fsend's own working files
            String rel = root.toPath().relativize(dir.toPath()).toString();
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, f.getName());
            v.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/" + FOLDER + (rel.isEmpty() ? "" : "/" + rel));
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri to = cr.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
            if (to == null) throw new IOException("Downloads refused " + f.getName());
            try (InputStream in = new FileInputStream(f); OutputStream out = cr.openOutputStream(to)) {
                if (out == null) throw new IOException("Downloads refused " + f.getName());
                pour(in, out);
            } catch (IOException e) {
                cr.delete(to, null, null);
                throw e;
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(to, v, null, null);
            names.add((rel.isEmpty() ? "" : rel + "/") + f.getName());
        }
    }

    static void pour(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        out.flush();
    }

    private Saver() {
    }
}
