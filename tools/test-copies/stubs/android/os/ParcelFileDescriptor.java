package android.os;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.RandomAccessFile;

public class ParcelFileDescriptor implements Closeable {
    public static final int MODE_READ_ONLY = 0x10000000;
    public static final int MODE_WRITE_ONLY = 0x20000000;
    public static final int MODE_CREATE = 0x08000000;
    public static final int MODE_TRUNCATE = 0x04000000;

    private final RandomAccessFile raf;
    private final File file;
    private final int mode;

    private ParcelFileDescriptor(File file, int mode) throws FileNotFoundException {
        this.file = file;
        this.mode = mode;
        String m = (mode & MODE_WRITE_ONLY) != 0 ? "rw" : "r";
        this.raf = new RandomAccessFile(file, m);
        if ((mode & MODE_TRUNCATE) != 0 && (mode & MODE_WRITE_ONLY) != 0) {
            try {
                this.raf.setLength(0);
            } catch (IOException e) {
                throw new FileNotFoundException(e.getMessage());
            }
        }
    }

    public static ParcelFileDescriptor open(File file, int mode) throws FileNotFoundException {
        if ((mode & MODE_CREATE) == 0 && !file.exists()) {
            throw new FileNotFoundException("Missing: " + file.getPath());
        }
        return new ParcelFileDescriptor(file, mode);
    }

    public void writeBytes(byte[] data) throws IOException {
        raf.write(data);
    }

    public File getFile() {
        return file;
    }

    public int getMode() {
        return mode;
    }

    @Override
    public void close() throws IOException {
        raf.close();
    }
}
