package io.hulotask.plugins.filetransfer;

import java.io.*;
import java.util.List;

/** One side of a transfer. File names are relative to its folder, with {@code /} separators. */
interface Endpoint extends Closeable {
    String TEMPORARY = ".hulotask-part";

    /** Files whose name matches, in a stable order. */
    List<String> list(NamePattern pattern, boolean recursive) throws Exception;
    long size(String file) throws Exception;
    InputStream read(String file) throws Exception;
    /** Writes under a temporary name, then renames: readers never see a partial file. An existing file is replaced. */
    void write(String file, InputStream content, Count count) throws Exception;
    void delete(String file) throws Exception;
    /** Real path of the folder, to detect a source and a destination that overlap. */
    String location();
    /** Folder, written as a {@link #location}, that {@link #list} ignores. */
    void skip(String location);

    /** Bytes read so far from the source. */
    interface Count { long bytes(); }
}
