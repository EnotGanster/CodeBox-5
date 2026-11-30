package ru.codebox.app;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Writes the project contents, not an extra enclosing directory. */
public final class CodeBoxProjectZipExporter {
    private CodeBoxProjectZipExporter() {}

    public static final class Result {
        public final int entries;
        public final long bytes;
        public final long largestFile;
        private Result(int entries, long bytes, long largestFile) {
            this.entries = entries; this.bytes = bytes; this.largestFile = largestFile;
        }
        public boolean exceedsOldImportLimits() {
            return entries > 5000 || bytes > 200L * 1024 * 1024
                    || largestFile > 50L * 1024 * 1024;
        }
    }

    private static final class State {
        int entries;
        long bytes, largestFile;
        final byte[] buffer = new byte[64 * 1024];
    }

    /** Destination must be a new temporary file outside the project. */
    public static Result export(File project, File destination) throws IOException {
        if (Files.isSymbolicLink(project.toPath())) throw new IOException("Ссылка вместо проекта");
        File root = project.getCanonicalFile();
        File output = destination.getCanonicalFile();
        if (!root.isDirectory() || output.equals(root)
                || output.getPath().startsWith(root.getPath() + File.separator)) {
            throw new IOException("Недопустимая папка проекта или путь архива");
        }
        if (Files.isSymbolicLink(destination.toPath())) throw new IOException("Недопустимый путь архива");
        State state = new State();
        boolean ok = false;
        try {
            try (ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(output)))) {
                File[] children = children(root);
                for (File child : children) add(root, child, "", zip, state, 0);
                if (state.entries == 0) throw new IOException("Проект пуст");
            }
            verify(output, state);
            ok = true;
            return new Result(state.entries, state.bytes, state.largestFile);
        } finally {
            if (!ok) Files.deleteIfExists(output.toPath());
        }
    }

    private static File[] children(File dir) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Не удалось прочитать папку: " + dir.getName());
        Arrays.sort(files, Comparator.comparing(File::getName));
        return files;
    }

    private static void add(File root, File file, String prefix, ZipOutputStream zip,
                            State state, int depth) throws IOException {
        if (depth > 128 || Files.isSymbolicLink(file.toPath())
                || !file.getCanonicalPath().startsWith(root.getPath() + File.separator)) {
            throw new IOException("Небезопасный путь: " + file.getName());
        }
        String name = file.getName();
        if (name.contains("\\") || name.indexOf('\0') >= 0 || name.trim().isEmpty()
                || (prefix.isEmpty() && name.matches("^[A-Za-z]:.*"))) {
            throw new IOException("Недопустимое имя: " + name);
        }
        String path = prefix + name;
        boolean dir = file.isDirectory();
        if (!dir && !file.isFile()) throw new IOException("Необычный тип файла: " + path);
        ZipEntry entry = new ZipEntry(path + (dir ? "/" : ""));
        entry.setTime(file.lastModified());
        zip.putNextEntry(entry);
        state.entries++;
        if (dir) {
            zip.closeEntry();
            for (File child : children(file)) add(root, child, path + "/", zip, state, depth + 1);
        } else {
            long length = file.length(), modified = file.lastModified(), copied = 0;
            try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
                int n;
                while ((n = in.read(state.buffer)) != -1) {
                    zip.write(state.buffer, 0, n); copied += n;
                }
            }
            if (copied != length || file.length() != length || file.lastModified() != modified) {
                throw new IOException("Файл изменился при экспорте: " + path);
            }
            state.bytes += copied;
            state.largestFile = Math.max(state.largestFile, copied);
            zip.closeEntry();
        }
    }

    private static void verify(File archive, State state) throws IOException {
        int count = 0;
        long total = 0;
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                count++;
                CRC32 crc = new CRC32();
                long size = 0;
                try (InputStream in = zip.getInputStream(entry)) {
                    int n;
                    while ((n = in.read(state.buffer)) != -1) {
                        crc.update(state.buffer, 0, n); size += n;
                    }
                }
                if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                    throw new IOException("Ошибка проверки ZIP: " + entry.getName());
                }
                total += size;
            }
        }
        if (count != state.entries || total != state.bytes) throw new IOException("ZIP неполный");
    }
}
